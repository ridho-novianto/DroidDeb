/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.web

import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.IntegrityChecker
import com.droiddeb.app.core.LogStore
import com.droiddeb.app.core.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

interface WebControlDelegate {
    fun buildStatusJson(): String
    fun buildLogsJson(): String
    fun buildDoctorJson(): String
    suspend fun handleAction(action: String): Pair<Boolean, String>
}

class EmbeddedWebControlServer(
    private val settingsRepository: SettingsRepository,
    private val logStore: LogStore,
    private val delegate: WebControlDelegate
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val failedAttemptsByIp = ConcurrentHashMap<String, Pair<Int, Long>>()

    @Synchronized
    fun start(port: Int = settingsRepository.settings.value.webControlPort): Boolean {
        if (_isRunning.value) {
            logStore.info("WebControl", "Embedded Web Control already listening on port $port")
            return true
        }
        return try {
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port))
            }
            serverSocket = socket
            _isRunning.value = true
            logStore.info("WebControl", "Laptop Web Control server started on 0.0.0.0:$port (Token auth enabled)")

            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    try {
                        val client = socket.accept()
                        launch { handleClient(client) }
                    } catch (_: Exception) {
                        if (socket.isClosed) break
                    }
                }
            }
            true
        } catch (e: Exception) {
            logStore.error("WebControl", "Failed to start Web Control on port $port: ${e.message}")
            _isRunning.value = false
            false
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        if (_isRunning.value) {
            _isRunning.value = false
            logStore.info("WebControl", "Laptop Web Control server stopped")
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 6000
            val remoteIp = client.inetAddress?.hostAddress ?: "unknown"
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val out = client.getOutputStream()

            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeResponse(out, 400, "application/json", """{"error":"Malformed request"}""")
                return
            }

            val method = parts[0].uppercase()
            val rawPath = parts[1]
            val path = rawPath.substringBefore('?')

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 16384) ?: 0
            val bodyChars = CharArray(contentLength)
            if (contentLength > 0) {
                var offset = 0
                while (offset < contentLength) {
                    val read = reader.read(bodyChars, offset, contentLength - offset)
                    if (read <= 0) break
                    offset += read
                }
            }
            val body = String(bodyChars)

            // Serve public login/dashboard HTML page at "/" (API endpoints require token)
            if (method == "GET" && (path == "/" || path == "/index.html")) {
                writeResponse(out, 200, "text/html; charset=utf-8", renderDashboardHtml())
                return
            }

            if (path.startsWith("/api/")) {
                if (isRateLimited(remoteIp)) {
                    writeResponse(out, 429, "application/json", """{"error":"Too many failed authentication attempts. Wait 60 seconds."}""")
                    return
                }
                if (!isAuthorized(headers)) {
                    recordAuthFailure(remoteIp)
                    logStore.warn("WebControl", "Unauthorized API access attempt from $remoteIp to $path")
                    writeResponse(out, 401, "application/json", """{"error":"Invalid or missing DroidDeb token/PIN"}""")
                    return
                }
                failedAttemptsByIp.remove(remoteIp)

                when {
                    method == "GET" && path == "/api/status" -> {
                        writeResponse(out, 200, "application/json", delegate.buildStatusJson())
                    }
                    method == "GET" && path == "/api/logs" -> {
                        writeResponse(out, 200, "application/json", delegate.buildLogsJson())
                    }
                    method == "GET" && path == "/api/doctor" -> {
                        writeResponse(out, 200, "application/json", delegate.buildDoctorJson())
                    }
                    method == "POST" && path == "/api/action" -> {
                        val action = extractJsonField(body, "action")
                        if (action.isBlank()) {
                            writeResponse(out, 400, "application/json", """{"ok":false,"message":"Missing action field"}""")
                        } else {
                            logStore.info("WebControl", "Laptop $remoteIp invoked action: $action")
                            val (ok, msg) = delegate.handleAction(action)
                            val code = if (ok) 200 else 400
                            writeResponse(out, code, "application/json", """{"ok":$ok,"message":"${jsonEscape(msg)}"}""")
                        }
                    }
                    else -> {
                        writeResponse(out, 404, "application/json", """{"error":"Endpoint not found"}""")
                    }
                }
                return
            }

            writeResponse(out, 404, "text/plain; charset=utf-8", "Not Found")
        }
    }

    private fun isAuthorized(headers: Map<String, String>): Boolean {
        val expected = settingsRepository.settings.value.webControlToken
        if (expected.isBlank()) return false

        val bearer = headers["authorization"]
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)
            ?.trim()
        val headerToken = headers["x-droiddeb-token"]?.trim()
        val supplied = bearer ?: headerToken ?: return false
        return IntegrityChecker.constantTimeEquals(supplied, expected)
    }

    private fun isRateLimited(ip: String): Boolean {
        val entry = failedAttemptsByIp[ip] ?: return false
        val (count, lastTs) = entry
        val now = System.currentTimeMillis()
        if (now - lastTs > 60_000L) {
            failedAttemptsByIp.remove(ip)
            return false
        }
        return count >= 8
    }

    private fun recordAuthFailure(ip: String) {
        val now = System.currentTimeMillis()
        val prev = failedAttemptsByIp[ip]
        val nextCount = if (prev != null && now - prev.second <= 60_000L) prev.first + 1 else 1
        failedAttemptsByIp[ip] = nextCount to now
    }

    private fun writeResponse(out: OutputStream, status: Int, contentType: String, body: String) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bodyBytes)
        out.flush()
    }

    private fun renderDashboardHtml(): String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1.0"/>
<title>DroidDeb — Server Console</title>
<style>
  :root {
    --bg: #10090C; --sidebar: #160C10; --card: #1D1016; --elev: #26151D;
    --border: #3B1E2B; --accent: #E11D48; --accent-hi: #F43F5E; --soft: #3B1221;
    --ok: #34D399; --ok-bg: #0E2A22; --warn: #FBBF24; --warn-bg: #2E220D;
    --err: #FB7185; --err-bg: #34121C; --text: #FCE7F3; --muted: #B894A5;
  }
  * { box-sizing: border-box; font-family: ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, sans-serif; }
  body { margin: 0; background: var(--bg); color: var(--text); min-height: 100vh; }
  .shell { display: flex; min-height: 100vh; }
  .sidebar { width: 230px; background: var(--sidebar); border-right: 1px solid var(--border); padding: 18px 14px; display: flex; flex-direction: column; gap: 6px; flex-shrink: 0; }
  .brand-row { display: flex; align-items: center; gap: 10px; padding-bottom: 14px; margin-bottom: 8px; border-bottom: 1px solid var(--border); }
  .logo { width: 34px; height: 34px; border-radius: 8px; background: var(--soft); border: 1px solid var(--accent); display: grid; place-items: center; font-weight: 800; color: var(--accent-hi); font-size: 14px; }
  .nav-btn { width: 100%; text-align: left; background: transparent; border: 1px solid transparent; color: var(--muted); border-radius: 8px; padding: 9px 12px; font-size: 13px; font-weight: 600; cursor: pointer; display: flex; align-items: center; gap: 9px; }
  .nav-btn:hover { background: var(--elev); color: var(--text); }
  .nav-btn.active { background: var(--soft); border-color: var(--accent); color: var(--text); }
  .main { flex: 1; padding: 26px 30px; max-width: 1180px; width: 100%; }
  .page-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }
  .page-title { font-size: 26px; font-weight: 700; margin: 0; letter-spacing: -0.02em; }
  .page-sub { color: var(--muted); font-size: 13px; margin-top: 4px; }
  .banner { display: flex; justify-content: space-between; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 13px 16px; margin-bottom: 16px; flex-wrap: wrap; }
  .banner-left { display: flex; align-items: center; gap: 10px; font-size: 13px; }
  .dot { width: 9px; height: 9px; border-radius: 50%; flex-shrink: 0; }
  .dot.ok { background: var(--ok); } .dot.warn { background: var(--warn); } .dot.err { background: var(--err); }
  .grid-6 { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; margin-bottom: 18px; }
  @media (max-width: 920px) { .grid-6 { grid-template-columns: repeat(2, minmax(0, 1fr)); } .sidebar { display: none; } .main { padding: 16px; } }
  @media (max-width: 560px) { .grid-6 { grid-template-columns: 1fr; } }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 16px; }
  .m-label { font-size: 12px; color: var(--muted); font-weight: 500; display: flex; align-items: center; gap: 6px; }
  .m-val { font-size: 26px; font-weight: 700; margin: 8px 0 10px; letter-spacing: -0.02em; font-variant-numeric: tabular-nums; }
  .m-val span.unit { font-size: 14px; font-weight: 500; color: var(--muted); margin-left: 3px; }
  .m-sub { font-size: 12px; color: var(--muted); margin-top: 8px; }
  .bar-track { width: 100%; height: 6px; border-radius: 8px; background: var(--elev); overflow: hidden; }
  .bar-fill { height: 100%; border-radius: 8px; background: var(--accent-hi); transition: width 0.35s ease; }
  .bar-fill.ok { background: var(--ok); } .bar-fill.warn { background: var(--warn); } .bar-fill.err { background: var(--err); }
  .spark { width: 100%; height: 34px; display: block; }
  .sec-title { font-size: 14px; font-weight: 700; margin: 18px 0 10px; display: flex; justify-content: space-between; align-items: center; }
  .reach-bar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 12px 16px; margin-bottom: 18px; font-size: 13px; color: var(--muted); }
  .chip { background: var(--elev); border: 1px solid var(--border); color: var(--text); border-radius: 8px; padding: 5px 10px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; cursor: pointer; }
  .chip:hover { border-color: var(--accent-hi); }
  .svc-list { display: flex; flex-direction: column; gap: 8px; }
  .svc-row { display: flex; justify-content: space-between; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 13px 16px; flex-wrap: wrap; }
  .svc-meta { display: flex; align-items: center; gap: 12px; min-width: 220px; flex: 1; }
  .svc-name { font-weight: 600; font-size: 14px; }
  .svc-desc { font-size: 12px; color: var(--muted); margin-top: 2px; }
  .pill { border-radius: 8px; padding: 4px 9px; font-size: 11px; font-weight: 700; font-family: ui-monospace, monospace; border: 1px solid var(--border); }
  .pill.ok { background: var(--ok-bg); color: var(--ok); border-color: rgba(52,211,153,0.4); }
  .pill.warn { background: var(--warn-bg); color: var(--warn); border-color: rgba(251,191,36,0.4); }
  .pill.err { background: var(--err-bg); color: var(--err); border-color: rgba(251,113,133,0.4); }
  .btn { background: var(--accent); color: #fff; border: 1px solid var(--accent-hi); border-radius: 8px; padding: 7px 13px; font-size: 12px; font-weight: 600; cursor: pointer; }
  .btn.sec { background: var(--elev); border-color: var(--border); color: var(--text); }
  .btn:hover { opacity: 0.9; }
  .btn:disabled { opacity: 0.45; cursor: not-allowed; }
  .row-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  input { background: var(--elev); color: var(--text); border: 1px solid var(--border); border-radius: 8px; padding: 10px 12px; min-width: 260px; font-size: 13px; }
  pre.logbox { background: var(--sidebar); border: 1px solid var(--border); border-radius: 12px; padding: 14px; overflow: auto; max-height: 360px; font-size: 12px; line-height: 1.5; color: #F9D5E5; margin: 0; }
  .auth-wrap { max-width: 460px; margin: 80px auto; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 24px; }
  .toast { position: fixed; bottom: 18px; right: 18px; background: var(--soft); border: 1px solid var(--accent-hi); color: var(--text); padding: 10px 14px; border-radius: 8px; font-size: 12px; display: none; z-index: 99; }
  .footer { margin-top: auto; padding-top: 14px; border-top: 1px solid var(--border); font-size: 11px; color: var(--muted); }
  .tab-view { display: none; } .tab-view.active { display: block; }
  .mobile-tabs { display: none; gap: 6px; overflow-x: auto; margin-bottom: 14px; }
  @media (max-width: 920px) { .mobile-tabs { display: flex; } }
</style>
</head>
<body>

<div id="authScreen" class="auth-wrap">
  <div style="display:flex;align-items:center;gap:10px;margin-bottom:14px;">
    <div class="logo">DD</div>
    <div>
      <div style="font-weight:700;font-size:17px;">DroidDeb Server Console</div>
      <div class="page-sub" style="margin:0;">Login with your Dashboard Password (default: <code>droiddeb</code>)</div>
    </div>
  </div>
  <div style="display:flex;flex-direction:column;gap:10px;">
    <input id="tokenInput" type="password" placeholder="Enter Dashboard Password (default: droiddeb)" onkeydown="if(event.key==='Enter')connectPanel()" />
    <button class="btn" onclick="connectPanel()">Login to Dashboard</button>
    <div id="authMsg" style="font-size:12px;color:var(--err);"></div>
  </div>
  <div style="margin-top:16px;font-size:11px;color:var(--muted);">
    ${CopyrightInfo.NOTICE_LINE}<br/>Use on trusted LAN or Tailscale mesh VPN.
  </div>
</div>

<div id="appShell" class="shell" style="display:none;">
  <aside class="sidebar">
    <div class="brand-row">
      <div class="logo">DD</div>
      <div>
        <div style="font-weight:700;font-size:15px;">DroidDeb</div>
        <div style="font-size:11px;color:var(--muted);">Debian Console</div>
      </div>
    </div>
    <button class="nav-btn active" onclick="switchTab('overview', this)">Overview</button>
    <button class="nav-btn" onclick="switchTab('services', this)">Services</button>
    <button class="nav-btn" onclick="switchTab('rootfs', this)">Containers &amp; Rootfs</button>
    <button class="nav-btn" onclick="switchTab('network', this)">Network, Tailscale &amp; USB</button>
    <button class="nav-btn" onclick="switchTab('logs', this)">Doctor &amp; Logs</button>
    <button class="nav-btn" onclick="logoutPanel()">Logout</button>
    <div class="footer">
      ${CopyrightInfo.NOTICE_LINE}<br/>
      ${CopyrightInfo.LICENSE_NAME}
    </div>
  </aside>

  <main class="main">
    <div class="mobile-tabs">
      <button class="btn sec" onclick="switchTab('overview')">Overview</button>
      <button class="btn sec" onclick="switchTab('services')">Services</button>
      <button class="btn sec" onclick="switchTab('rootfs')">Debian Rootfs</button>
      <button class="btn sec" onclick="switchTab('network')">Tailscale &amp; USB</button>
      <button class="btn sec" onclick="switchTab('logs')">Doctor &amp; Logs</button>
    </div>

    <!-- OVERVIEW TAB (matches reference layout in Debian Dark Crimson) -->
    <section id="tab-overview" class="tab-view active">
      <div class="page-head">
        <div>
          <h1 class="page-title">Overview</h1>
          <div id="ovDeviceSub" class="page-sub">Connecting to Android host...</div>
        </div>
        <div class="row-actions">
          <span id="ovBackendPill" class="pill ok">BACKEND</span>
          <button class="btn sec" onclick="refreshAll()">Refresh</button>
        </div>
      </div>

      <div class="banner">
        <div class="banner-left">
          <span id="ovBannerDot" class="dot ok"></span>
          <strong id="ovBannerTitle">Checking services...</strong>
          <span id="ovBannerSub" style="color:var(--muted);"></span>
        </div>
        <button class="btn sec" onclick="switchTab('services')">Manage services ↗</button>
      </div>

      <div class="grid-6">
        <div class="card">
          <div class="m-label">CPU load</div>
          <div class="m-val"><span id="mCpu">0</span><span class="unit">%</span></div>
          <svg id="sparkCpu" class="spark" viewBox="0 0 180 34" preserveAspectRatio="none"></svg>
          <div id="mCpuSub" class="m-sub">DroidDeb · cores</div>
        </div>

        <div class="card">
          <div class="m-label">Temperature</div>
          <div class="m-val"><span id="mTemp">--</span><span class="unit">°C</span></div>
          <div class="bar-track"><div id="barTemp" class="bar-fill" style="width:0%"></div></div>
          <div id="mTempSub" class="m-sub">CPU · thermal nominal</div>
        </div>

        <div class="card">
          <div class="m-label">Network</div>
          <div class="m-val"><span id="mNetDown">↓ 0</span><span class="unit">KB/s</span></div>
          <svg id="sparkNet" class="spark" viewBox="0 0 180 34" preserveAspectRatio="none"></svg>
          <div id="mNetSub" class="m-sub">↑ 0 KB/s upload · whole phone</div>
        </div>

        <div class="card">
          <div class="m-label">Battery</div>
          <div class="m-val"><span id="mBat">--</span><span class="unit">%</span></div>
          <div class="bar-track"><div id="barBat" class="bar-fill ok" style="width:0%"></div></div>
          <div id="mBatSub" class="m-sub">Checking battery...</div>
        </div>

        <div class="card">
          <div class="m-label">Memory in use</div>
          <div class="m-val"><span id="mMem">--</span><span class="unit" id="mMemTotal">/ -- GB</span></div>
          <div class="bar-track"><div id="barMem" class="bar-fill ok" style="width:0%"></div></div>
          <div id="mMemSub" class="m-sub">-- GB free</div>
        </div>

        <div class="card">
          <div class="m-label">Storage in use</div>
          <div class="m-val"><span id="mSto">--</span><span class="unit" id="mStoTotal">/ -- GB</span></div>
          <div class="bar-track"><div id="barSto" class="bar-fill ok" style="width:0%"></div></div>
          <div id="mStoSub" class="m-sub">-- GB free</div>
        </div>
      </div>

      <div class="sec-title"><span>Reach this phone</span></div>
      <div id="reachBar" class="reach-bar"></div>

      <div class="sec-title">
        <span id="ovServicesHeader">Services</span>
        <button class="btn sec" onclick="switchTab('rootfs')">Debian 12 / 13 Installer</button>
      </div>
      <div id="ovServicesList" class="svc-list"></div>
    </section>

    <!-- SERVICES TAB -->
    <section id="tab-services" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Services &amp; Passwords</h1>
          <div class="page-sub">Start, stop, install Coding/Desktop stacks, and change SSH / Dashboard passwords</div>
        </div>
        <button class="btn sec" onclick="refreshAll()">Refresh</button>
      </div>
      <div id="fullServicesList" class="svc-list" style="margin-bottom:16px;"></div>

      <div class="card" style="margin-bottom:14px;">
        <div style="font-weight:600;margin-bottom:6px;">1-Click Coding &amp; Desktop Installers</div>
        <div class="page-sub" style="margin:0 0 10px;">Installs packages directly inside Debian (watch live output in Doctor &amp; Logs)</div>
        <div class="row-actions">
          <button class="btn" onclick="sendAction('install_coding')">Install Coding Stack + OpenCode CLI</button>
          <button class="btn sec" onclick="sendAction('install_xfce4')">Install XFCE4 + VNC</button>
          <button class="btn sec" onclick="sendAction('install_lxqt')">Install LXQt + VNC</button>
          <button class="btn sec" onclick="sendAction('install_vscode')">Install VS Code</button>
          <button class="btn sec" onclick="sendAction('repair_ssh')">Repair SSH &amp; Permissions</button>
          <button class="btn sec" onclick="window.open('http://'+location.hostname+':6080/vnc.html?autoconnect=1&resize=scale','_blank')">Open Web Desktop (:6080) ↗</button>
        </div>
      </div>

      <div class="card">
        <div style="font-weight:600;margin-bottom:8px;">Change SSH &amp; Web Dashboard Passwords</div>
        <div class="row-actions" style="margin-bottom:10px;">
          <input id="newSshPass" type="password" placeholder="New SSH Password (root &amp; droiddeb)" />
          <button class="btn" onclick="changePass('ssh')">Save SSH Password</button>
        </div>
        <div class="row-actions">
          <input id="newWebPass" type="password" placeholder="New Web Dashboard Password (min 4 chars)" />
          <button class="btn sec" onclick="changePass('web')">Save Web Password</button>
        </div>
      </div>
    </section>

    <!-- CONTAINERS & ROOTFS TAB -->
    <section id="tab-rootfs" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Containers &amp; Rootfs</h1>
          <div class="page-sub">Manage execution backend, Debian 12 (Bookworm) &amp; Debian 13 (Trixie), and Android compatibility layer</div>
        </div>
      </div>

      <div class="card" style="margin-bottom:14px;">
        <div style="font-weight:600;margin-bottom:8px;">Execution Mode</div>
        <div class="row-actions">
          <button class="btn sec" id="btnModeAuto" onclick="sendAction('mode_auto')">Auto</button>
          <button class="btn sec" id="btnModeRoot" onclick="sendAction('mode_root')">Root (unshare + chroot)</button>
          <button class="btn sec" id="btnModeNonRoot" onclick="sendAction('mode_nonroot')">Non-Root (PRoot)</button>
        </div>
      </div>

      <div class="card" style="margin-bottom:14px;">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px;flex-wrap:wrap;gap:8px;">
          <div>
            <div style="font-weight:600;">Debian 12 (Bookworm) &amp; Debian 13 (Trixie)</div>
            <div class="page-sub" style="margin:2px 0 0;">1-Click official LinuxContainers download + automatic Android Compat Layer</div>
          </div>
          <span id="rootfsStatusPill" class="pill warn">CHECKING</span>
        </div>
        <div id="installProgressBox" style="display:none;margin-bottom:12px;">
          <div id="installStage" style="font-size:12px;color:var(--accent-hi);margin-bottom:4px;"></div>
          <div class="bar-track"><div id="installBar" class="bar-fill" style="width:0%"></div></div>
        </div>
        <div class="row-actions" style="margin-bottom:10px;">
          <button class="btn" onclick="sendAction('install_bookworm')">1-Click Install Debian 12 (Bookworm)</button>
          <button class="btn" onclick="sendAction('install_trixie')">1-Click Install Debian 13 (Trixie)</button>
          <button class="btn sec" onclick="sendAction('suite_bookworm')">Use Debian 12</button>
          <button class="btn sec" onclick="sendAction('suite_trixie')">Use Debian 13</button>
          <button class="btn sec" onclick="sendAction('apply_compat')">Repair Compat Layer</button>
        </div>
        <div id="compatGrid" class="svc-list"></div>
      </div>
    </section>

    <!-- NETWORK, TAILSCALE & USB TAB -->
    <section id="tab-network" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Network, Tailscale &amp; USB Hardware</h1>
          <div class="page-sub">Live Wi-Fi, Tailscale Mesh VPN, USB OTG devices, and Bluetooth status</div>
        </div>
        <button class="btn sec" onclick="refreshAll()">Scan Hardware</button>
      </div>
      <div id="netHardwareCards" class="svc-list"></div>
    </section>

    <!-- DOCTOR & LOGS TAB -->
    <section id="tab-logs" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Doctor &amp; Live Logs</h1>
          <div class="page-sub">System diagnostics, APK integrity, and real-time runtime log stream</div>
        </div>
        <button class="btn" onclick="sendAction('doctor_run')">Run Doctor</button>
      </div>
      <div id="doctorList" class="svc-list" style="margin-bottom:16px;"></div>
      <div class="card">
        <div style="font-weight:600;margin-bottom:8px;">Live Container &amp; Server Logs</div>
        <pre id="logsDump" class="logbox">Loading...</pre>
      </div>
    </section>
  </main>
</div>

<div id="toast" class="toast"></div>

<script>
let activeToken = localStorage.getItem('droiddeb_token') || sessionStorage.getItem('droiddeb_token') || '';
const cpuHist = new Array(20).fill(0);
const downHist = new Array(20).fill(0);
const upHist = new Array(20).fill(0);
let pollTimer = null;

if (activeToken) {
  document.getElementById('tokenInput').value = activeToken;
  connectPanel();
}

function showToast(msg) {
  const t = document.getElementById('toast');
  t.textContent = msg;
  t.style.display = 'block';
  clearTimeout(window._toastT);
  window._toastT = setTimeout(() => { t.style.display = 'none'; }, 3000);
}

function copyText(txt) {
  navigator.clipboard?.writeText(txt);
  showToast('Copied: ' + txt);
}

function switchTab(id, btn) {
  document.querySelectorAll('.tab-view').forEach(el => el.classList.remove('active'));
  document.getElementById('tab-' + id)?.classList.add('active');
  if (btn) {
    document.querySelectorAll('.sidebar .nav-btn').forEach(b => b.classList.remove('active'));
    btn.classList.add('active');
  }
}

async function api(path, opts = {}) {
  const res = await fetch(path, {
    ...opts,
    headers: { 'Authorization': 'Bearer ' + activeToken, 'Content-Type': 'application/json', ...(opts.headers || {}) }
  });
  if (!res.ok) throw new Error('HTTP ' + res.status);
  return res.json();
}

async function connectPanel() {
  activeToken = document.getElementById('tokenInput').value.trim();
  const msg = document.getElementById('authMsg');
  msg.textContent = '';
  try {
    const st = await api('/api/status');
    localStorage.setItem('droiddeb_token', activeToken);
    sessionStorage.setItem('droiddeb_token', activeToken);
    document.getElementById('authScreen').style.display = 'none';
    document.getElementById('appShell').style.display = 'flex';
    renderStatus(st);
    await refreshDoctorAndLogs();
    if (!pollTimer) pollTimer = setInterval(refreshAll, 3500);
  } catch (e) {
    msg.textContent = 'Invalid token or connection error (' + e.message + ')';
  }
}

function renderSparkline(svgId, series, stroke, fill, maxVal) {
  const svg = document.getElementById(svgId);
  if (!svg) return;
  const w = 180, h = 34;
  const top = Math.max(maxVal, ...series, 1);
  const pts = series.map((v, i) => {
    const x = (i / (series.length - 1)) * w;
    const y = h - 2 - ((v / top) * (h - 6));
    return x.toFixed(1) + ',' + y.toFixed(1);
  });
  const area = '0,' + h + ' ' + pts.join(' ') + ' ' + w + ',' + h;
  svg.innerHTML = '<polygon points="' + area + '" fill="' + fill + '"/>' +
    '<polyline points="' + pts.join(' ') + '" fill="none" stroke="' + stroke + '" stroke-width="1.8"/>';
}

function renderServicesInto(elId, st) {
  const host = document.getElementById(elId);
  if (!host) return;
  const rows = [];
  (st.services || []).forEach(svc => {
    const cls = svc.health === 'RUNNING' ? 'ok' : (svc.health === 'WARNING' ? 'warn' : 'err');
    let btns = '';
    if (svc.id === 'sshd') {
      btns = st.sshdRunning
        ? '<button class="btn sec" onclick="sendAction(\'server_stop\')">Stop</button>'
        : '<button class="btn" onclick="sendAction(\'server_start\')">Start</button>';
    } else if (svc.id === 'gui') {
      btns = st.desktopGuiRunning
        ? '<button class="btn sec" onclick="sendAction(\'gui_stop\')">Stop GUI</button>'
        : '<button class="btn sec" onclick="sendAction(\'gui_start_xfce4\')">XFCE4</button><button class="btn sec" onclick="sendAction(\'gui_start_lxqt\')">LXQt</button>';
    }
    rows.push(
      '<div class="svc-row">' +
        '<div class="svc-meta">' +
          '<span class="dot ' + cls + '"></span>' +
          '<div><div class="svc-name">' + svc.name + '</div><div class="svc-desc">' + svc.description + (svc.detail ? ' · ' + svc.detail : '') + '</div></div>' +
        '</div>' +
        '<div class="row-actions"><span class="pill ' + cls + '">' + svc.health + '</span>' + btns + '</div>' +
      '</div>'
    );
  });
  // WakeLock service row
  const wlCls = st.wakeLockHeld ? 'ok' : 'warn';
  rows.push(
    '<div class="svc-row">' +
      '<div class="svc-meta"><span class="dot ' + wlCls + '"></span><div><div class="svc-name">Android WakeLock Guard</div><div class="svc-desc">PARTIAL_WAKE_LOCK keeps SSH alive when screen is off</div></div></div>' +
      '<div class="row-actions"><span class="pill ' + wlCls + '">' + (st.wakeLockHeld ? 'HELD' : (st.wakeLockEnabled ? 'ARMED' : 'OFF')) + '</span>' +
      (st.wakeLockEnabled
        ? '<button class="btn sec" onclick="sendAction(\'wakelock_off\')">Disable</button>'
        : '<button class="btn sec" onclick="sendAction(\'wakelock_on\')">Enable</button>') +
      '</div></div>'
  );
  // Superuser & Auto-Start rows
  const suOn = st.backend === 'root';
  rows.push(
    '<div class="svc-row">' +
      '<div class="svc-meta"><span class="dot ' + (suOn ? 'ok' : 'warn') + '"></span><div><div class="svc-name">Superuser (su Root Backend)</div><div class="svc-desc">Linux namespaces (unshare + chroot) vs Non-Root PRoot</div></div></div>' +
      '<div class="row-actions"><span class="pill ' + (suOn ? 'ok' : 'warn') + '">' + (suOn ? 'ROOT ON' : 'NON-ROOT') + '</span>' +
      (suOn
        ? '<button class="btn sec" onclick="sendAction(\'mode_nonroot\')">Switch to Non-Root</button>'
        : '<button class="btn" onclick="sendAction(\'mode_root\')">Turn ON Root</button>') +
      '</div></div>'
  );
  const asOn = !!st.autoStartOnBoot;
  rows.push(
    '<div class="svc-row">' +
      '<div class="svc-meta"><span class="dot ' + (asOn ? 'ok' : 'warn') + '"></span><div><div class="svc-name">Auto-Start on Launch &amp; Boot</div><div class="svc-desc">Automatically starts SSH Server &amp; Web Dashboard when app opens or phone boots</div></div></div>' +
      '<div class="row-actions"><span class="pill ' + (asOn ? 'ok' : 'warn') + '">' + (asOn ? 'ENABLED' : 'DISABLED') + '</span>' +
      (asOn
        ? '<button class="btn sec" onclick="sendAction(\'autostart_off\')">Disable</button>'
        : '<button class="btn" onclick="sendAction(\'autostart_on\')">Enable</button>') +
      '</div></div>'
  );
  host.innerHTML = rows.join('');
}

function renderStatus(st) {
  document.getElementById('ovDeviceSub').textContent = st.deviceModel + ' · ' + st.androidVersion + ' · ' + st.uptime;
  document.getElementById('ovBackendPill').textContent = st.backend.toUpperCase() + ' · DEBIAN ' + (st.suite === 'trixie' ? '13' : '12');

  const runningCount = (st.services || []).filter(s => s.health === 'RUNNING').length;
  const totalCount = (st.services || []).length;
  const allOk = st.rootfs?.installed && runningCount > 0;
  document.getElementById('ovBannerDot').className = 'dot ' + (allOk ? 'ok' : 'warn');
  document.getElementById('ovBannerTitle').textContent = st.statusBanner || (runningCount + ' of ' + totalCount + ' services running');
  document.getElementById('ovBannerSub').textContent = runningCount + ' of ' + totalCount + ' running · ' + st.uptime;

  // 1. CPU
  const cpu = Number(st.cpuLoadPercent || 0);
  cpuHist.push(cpu); cpuHist.shift();
  document.getElementById('mCpu').textContent = cpu.toFixed(0);
  document.getElementById('mCpuSub').textContent = 'DroidDeb · ' + st.cpuCores + ' cores (' + st.primaryAbi + ')';
  renderSparkline('sparkCpu', cpuHist, '#F43F5E', 'rgba(225,29,72,0.22)', 100);

  // 2. Temp
  const temp = st.temperatureCelsius;
  document.getElementById('mTemp').textContent = temp !== null ? Number(temp).toFixed(1) : 'N/A';
  const tempPct = temp !== null ? Math.min(100, (temp / 80) * 100) : 0;
  const barTemp = document.getElementById('barTemp');
  barTemp.style.width = tempPct + '%';
  barTemp.className = 'bar-fill ' + (temp > 50 ? 'err' : (temp > 42 ? 'warn' : 'ok'));
  document.getElementById('mTempSub').textContent = 'CPU' + (st.batteryTempCelsius ? ' · battery ' + Number(st.batteryTempCelsius).toFixed(1) + ' °C' : '') + (temp > 45 ? ' · warm' : ' · normal');

  // 3. Network
  const down = Number(st.netDownKbPerSec || 0);
  const up = Number(st.netUpKbPerSec || 0);
  downHist.push(down); downHist.shift();
  upHist.push(up); upHist.shift();
  document.getElementById('mNetDown').textContent = '↓ ' + down.toFixed(0);
  document.getElementById('mNetSub').textContent = '↑ ' + up.toFixed(0) + ' KB/s upload · whole phone';
  renderSparkline('sparkNet', downHist, '#34D399', 'rgba(52,211,153,0.18)', 100);

  // 4. Battery
  const bat = Number(st.batteryPercent || 0);
  document.getElementById('mBat').textContent = bat;
  const barBat = document.getElementById('barBat');
  barBat.style.width = bat + '%';
  barBat.className = 'bar-fill ' + (bat < 20 ? 'err' : (bat < 40 ? 'warn' : 'ok'));
  document.getElementById('mBatSub').textContent = st.batteryStatus || 'On battery';

  // 5. Memory
  const memUsedGb = (st.memoryUsedMb / 1024);
  const memTotalGb = (st.memoryTotalMb / 1024);
  const memPct = st.memoryTotalMb > 0 ? (st.memoryUsedMb / st.memoryTotalMb) * 100 : 0;
  document.getElementById('mMem').textContent = memUsedGb.toFixed(1);
  document.getElementById('mMemTotal').textContent = '/ ' + memTotalGb.toFixed(1) + ' GB';
  document.getElementById('barMem').style.width = memPct.toFixed(1) + '%';
  document.getElementById('mMemSub').textContent = Math.max(0, memTotalGb - memUsedGb).toFixed(1) + ' GB free';

  // 6. Storage
  const stoUsed = Number(st.storageUsedGb || 0);
  const stoTotal = Number(st.storageTotalGb || 0);
  const stoPct = stoTotal > 0 ? (stoUsed / stoTotal) * 100 : 0;
  document.getElementById('mSto').textContent = stoUsed.toFixed(1);
  document.getElementById('mStoTotal').textContent = '/ ' + stoTotal.toFixed(1) + ' GB';
  document.getElementById('barSto').style.width = stoPct.toFixed(1) + '%';
  document.getElementById('mStoSub').textContent = Math.max(0, stoTotal - stoUsed).toFixed(1) + ' GB free';

  // Reach this phone
  const chips = [
    '<span class="chip" onclick="copyText(\'' + st.localIp + '\')">' + st.localIp + '</span>',
    '<span class="chip" onclick="copyText(\'' + st.hostname + '\')">' + st.hostname + '</span>'
  ];
  if (st.tailscaleIp) chips.push('<span class="chip" onclick="copyText(\'' + st.tailscaleIp + '\')">' + st.tailscaleIp + ' (Tailscale)</span>');
  if (st.usbTetheringIp) chips.push('<span class="chip" onclick="copyText(\'' + st.usbTetheringIp + '\')">' + st.usbTetheringIp + ' (USB)</span>');
  chips.push('<span>Dashboard on port ' + st.webControlPort + ', SSH on ' + st.sshPort + ' · Tailscale works from your tailnet</span>');
  document.getElementById('reachBar').innerHTML = chips.join('');

  // Services
  document.getElementById('ovServicesHeader').textContent = 'Services · ' + runningCount + ' of ' + totalCount + ' running';
  renderServicesInto('ovServicesList', st);
  renderServicesInto('fullServicesList', st);

  // Rootfs tab
  const rf = st.rootfs || {};
  const pill = document.getElementById('rootfsStatusPill');
  pill.className = 'pill ' + (rf.installed ? 'ok' : 'warn');
  pill.textContent = (rf.installed ? 'INSTALLED · ' : 'MISSING · ') + 'DEBIAN ' + (rf.suite === 'trixie' ? '13' : '12');

  const pBox = document.getElementById('installProgressBox');
  if (rf.installInProgress) {
    pBox.style.display = 'block';
    document.getElementById('installStage').textContent = rf.installStage + ' ' + (rf.installDetail || '');
    document.getElementById('installBar').style.width = Math.round((rf.installProgress || 0) * 100) + '%';
  } else {
    pBox.style.display = 'none';
  }

  const compatItems = [
    ['Debian 12 (Bookworm) Rootfs', rf.bookwormInstalled],
    ['Debian 13 (Trixie) Rootfs', rf.trixieInstalled],
    ['aid_inet (GID 3003 — Internet)', rf.hasAidInet],
    ['aid_net_raw (GID 3004 — Raw Sockets)', rf.hasAidNetRaw],
    ['APT::Sandbox::User "root";', rf.hasAptSandboxFix],
    ['/etc/resolv.conf (1.1.1.1 / 8.8.8.8)', rf.hasResolvConf],
    ['Non-root user (' + st.containerUser + ', UID 1000)', rf.hasDefaultUser]
  ];
  document.getElementById('compatGrid').innerHTML = compatItems.map(([k, ok]) =>
    '<div class="svc-row"><div class="svc-name" style="font-size:13px;">' + k + '</div><span class="pill ' + (ok ? 'ok' : 'warn') + '">' + (ok ? 'OK' : 'MISSING') + '</span></div>'
  ).join('');

  // Network & USB tab
  const usbDevs = (st.usbDevices || []).map(d => d.name + ' (' + (d.granted ? 'granted' : 'pending') + ')').join(', ') || 'None attached';
  const netItems = [
    ['Wi-Fi LAN', st.wifiConnected ? 'CONNECTED' : 'OFF', st.wifiConnected ? 'ok' : 'err', st.wifiIp || 'Not connected'],
    ['Tailscale Mesh VPN', st.tailscaleConnected ? 'CONNECTED' : 'OFF', st.tailscaleConnected ? 'ok' : 'warn', st.tailscaleIp || 'Open Tailscale app on phone to connect'],
    ['USB OTG / Host', st.usbHostSupported ? 'SUPPORTED' : 'N/A', st.usbHostSupported ? 'ok' : 'warn', 'USB Tether: ' + (st.usbTetheringIp || 'Off') + ' · Devices: ' + usbDevs],
    ['Bluetooth', st.bluetoothEnabled ? 'ON' : 'OFF', st.bluetoothEnabled ? 'ok' : 'warn', st.pairedBluetoothCount + ' paired device(s)']
  ];
  document.getElementById('netHardwareCards').innerHTML = netItems.map(([name, badge, cls, desc]) =>
    '<div class="svc-row"><div class="svc-meta"><span class="dot ' + cls + '"></span><div><div class="svc-name">' + name + '</div><div class="svc-desc">' + desc + '</div></div></div><span class="pill ' + cls + '">' + badge + '</span></div>'
  ).join('');
}

async function refreshDoctorAndLogs() {
  const [doc, logs] = await Promise.all([api('/api/doctor'), api('/api/logs')]);
  document.getElementById('doctorList').innerHTML = (doc.checks || []).map(c => {
    const cls = c.severity === 'PASS' ? 'ok' : (c.severity === 'FAIL' ? 'err' : 'warn');
    return '<div class="svc-row"><div class="svc-meta"><span class="dot ' + cls + '"></span><div><div class="svc-name">' + c.title + '</div><div class="svc-desc">' + c.value + '</div></div></div><span class="pill ' + cls + '">' + c.severity + '</span></div>';
  }).join('');
  document.getElementById('logsDump').textContent = (logs.logs || []).map(l => '[' + l.timestamp + '] [' + l.level + '] ' + l.tag + ': ' + l.message).join('\n') || '(no logs yet)';
}

async function refreshAll() {
  if (!activeToken) return;
  try {
    renderStatus(await api('/api/status'));
    await refreshDoctorAndLogs();
  } catch (_) {}
}

async function sendAction(action) {
  showToast('Running ' + action + '...');
  try {
    const r = await api('/api/action', { method: 'POST', body: JSON.stringify({ action }) });
    showToast(r.message);
    await refreshAll();
  } catch (e) {
    showToast('Failed: ' + e.message);
  }
}

async function changePass(kind) {
  if (kind === 'ssh') {
    const pw = document.getElementById('newSshPass').value.trim();
    if (!pw) return showToast('Enter a new SSH password');
    await sendAction('set_ssh_pass:' + pw);
    document.getElementById('newSshPass').value = '';
  } else {
    const pw = document.getElementById('newWebPass').value.trim();
    if (pw.length < 4) return showToast('Web password must be at least 4 characters');
    await sendAction('set_web_pass:' + pw);
    activeToken = pw;
    localStorage.setItem('droiddeb_token', pw);
    sessionStorage.setItem('droiddeb_token', pw);
    document.getElementById('newWebPass').value = '';
  }
}

function logoutPanel() {
  localStorage.removeItem('droiddeb_token');
  sessionStorage.removeItem('droiddeb_token');
  location.reload();
}
</script>
</body>
</html>
    """.trimIndent()

    companion object {
        fun jsonEscape(value: String): String = buildString(value.length + 8) {
            for (c in value) {
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
                }
            }
        }

        fun extractJsonField(json: String, field: String): String {
            val regex = Regex(""""$field"\s*:\s*"([^"]*)"""")
            return regex.find(json)?.groupValues?.getOrNull(1).orEmpty()
        }
    }
}
