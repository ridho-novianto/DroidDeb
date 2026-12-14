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
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

interface WebControlDelegate {
    fun buildStatusJson(): String
    fun buildLogsJson(): String
    fun buildDoctorJson(): String
    suspend fun handleAction(action: String): Pair<Boolean, String>
    suspend fun handleExec(target: String, command: String): String
    suspend fun handleStartDaemon(name: String, command: String): Pair<Boolean, String>
    suspend fun handleUpdateSettings(jsonBody: String): Pair<Boolean, String>
    suspend fun handleListFiles(path: String): String
    suspend fun handleReadFile(path: String): String
    suspend fun handleWriteFile(path: String, content: String): Pair<Boolean, String>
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
            logStore.info("WebControl", "PC Web Control Console listening on 0.0.0.0:$port (Password protected)")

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
            logStore.info("WebControl", "PC Web Control Console stopped")
        }
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 95_000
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
            val rawTarget = parts[1]
            val path = rawTarget.substringBefore('?')
            val queryParams = parseQuery(rawTarget.substringAfter('?', ""))

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 524_288) ?: 0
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

            if (method == "GET" && (path == "/" || path == "/index.html")) {
                writeResponse(out, 200, "text/html; charset=utf-8", renderDashboardHtml())
                return
            }

            if (path.startsWith("/api/")) {
                if (isRateLimited(remoteIp)) {
                    writeResponse(out, 429, "application/json", """{"error":"Too many failed login attempts. Wait 60 seconds."}""")
                    return
                }
                if (!isAuthorized(headers)) {
                    recordAuthFailure(remoteIp)
                    logStore.warn("WebControl", "Unauthorized API access from $remoteIp to $path")
                    writeResponse(out, 401, "application/json", """{"error":"Invalid Dashboard Password"}""")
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
                    method == "GET" && path == "/api/files" -> {
                        val dirPath = queryParams["path"] ?: "/"
                        writeResponse(out, 200, "application/json", delegate.handleListFiles(dirPath))
                    }
                    method == "GET" && path == "/api/file" -> {
                        val filePath = queryParams["path"] ?: ""
                        writeResponse(out, 200, "application/json", delegate.handleReadFile(filePath))
                    }
                    method == "POST" && path == "/api/file" -> {
                        val obj = runCatching { JSONObject(body) }.getOrNull()
                        val filePath = obj?.optString("path", "").orEmpty()
                        val content = obj?.optString("content", "").orEmpty()
                        val (ok, msg) = delegate.handleWriteFile(filePath, content)
                        writeResponse(out, if (ok) 200 else 400, "application/json", """{"ok":$ok,"message":"${jsonEscape(msg)}"}""")
                    }
                    method == "POST" && path == "/api/exec" -> {
                        val obj = runCatching { JSONObject(body) }.getOrNull()
                        val target = obj?.optString("target", "container_root").orEmpty()
                        val command = obj?.optString("command", "").orEmpty()
                        logStore.info("WebTerminal", "PC $remoteIp [$target]: $command")
                        writeResponse(out, 200, "application/json", delegate.handleExec(target, command))
                    }
                    method == "POST" && path == "/api/daemon" -> {
                        val obj = runCatching { JSONObject(body) }.getOrNull()
                        val name = obj?.optString("name", "").orEmpty()
                        val command = obj?.optString("command", "").orEmpty()
                        val (ok, msg) = delegate.handleStartDaemon(name, command)
                        writeResponse(out, if (ok) 200 else 400, "application/json", """{"ok":$ok,"message":"${jsonEscape(msg)}"}""")
                    }
                    method == "POST" && path == "/api/settings" -> {
                        val (ok, msg) = delegate.handleUpdateSettings(body)
                        writeResponse(out, if (ok) 200 else 400, "application/json", """{"ok":$ok,"message":"${jsonEscape(msg)}"}""")
                    }
                    method == "POST" && path == "/api/action" -> {
                        val action = runCatching { JSONObject(body).optString("action", "") }.getOrElse { extractJsonField(body, "action") }
                        if (action.isBlank()) {
                            writeResponse(out, 400, "application/json", """{"ok":false,"message":"Missing action field"}""")
                        } else {
                            logStore.info("WebControl", "PC $remoteIp invoked action: $action")
                            val (ok, msg) = delegate.handleAction(action)
                            writeResponse(out, if (ok) 200 else 400, "application/json", """{"ok":$ok,"message":"${jsonEscape(msg)}"}""")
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

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null else {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                k to v
            }
        }.toMap()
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
        return count >= 10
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
<title>DroidDeb — Full Server Console</title>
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
  .sidebar { width: 236px; background: var(--sidebar); border-right: 1px solid var(--border); padding: 18px 14px; display: flex; flex-direction: column; gap: 5px; flex-shrink: 0; }
  .brand-row { display: flex; align-items: center; gap: 10px; padding-bottom: 14px; margin-bottom: 8px; border-bottom: 1px solid var(--border); }
  .logo { width: 34px; height: 34px; border-radius: 8px; background: var(--soft); border: 1px solid var(--accent); display: grid; place-items: center; font-weight: 800; color: var(--accent-hi); font-size: 14px; }
  .nav-btn { width: 100%; text-align: left; background: transparent; border: 1px solid transparent; color: var(--muted); border-radius: 8px; padding: 9px 12px; font-size: 13px; font-weight: 600; cursor: pointer; display: flex; align-items: center; gap: 9px; }
  .nav-btn:hover { background: var(--elev); color: var(--text); }
  .nav-btn.active { background: var(--soft); border-color: var(--accent); color: var(--text); }
  .main { flex: 1; padding: 24px 28px; max-width: 1240px; width: 100%; }
  .page-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }
  .page-title { font-size: 25px; font-weight: 700; margin: 0; letter-spacing: -0.02em; }
  .page-sub { color: var(--muted); font-size: 13px; margin-top: 4px; }
  .banner { display: flex; justify-content: space-between; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 13px 16px; margin-bottom: 16px; flex-wrap: wrap; }
  .banner-left { display: flex; align-items: center; gap: 10px; font-size: 13px; }
  .dot { width: 9px; height: 9px; border-radius: 50%; flex-shrink: 0; }
  .dot.ok { background: var(--ok); } .dot.warn { background: var(--warn); } .dot.err { background: var(--err); }
  .grid-6 { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; margin-bottom: 18px; }
  .grid-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }
  @media (max-width: 920px) { .grid-6, .grid-2 { grid-template-columns: repeat(2, minmax(0, 1fr)); } .sidebar { display: none; } .main { padding: 14px; } }
  @media (max-width: 560px) { .grid-6, .grid-2 { grid-template-columns: 1fr; } }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 16px; margin-bottom: 14px; }
  .m-label { font-size: 12px; color: var(--muted); font-weight: 500; }
  .m-val { font-size: 26px; font-weight: 700; margin: 8px 0 10px; font-variant-numeric: tabular-nums; }
  .m-val span.unit { font-size: 14px; font-weight: 500; color: var(--muted); margin-left: 3px; }
  .m-sub { font-size: 12px; color: var(--muted); margin-top: 8px; }
  .bar-track { width: 100%; height: 6px; border-radius: 8px; background: var(--elev); overflow: hidden; }
  .bar-fill { height: 100%; border-radius: 8px; background: var(--accent-hi); transition: width 0.35s ease; }
  .bar-fill.ok { background: var(--ok); } .bar-fill.warn { background: var(--warn); } .bar-fill.err { background: var(--err); }
  .spark { width: 100%; height: 34px; display: block; }
  .sec-title { font-size: 14px; font-weight: 700; margin: 16px 0 10px; display: flex; justify-content: space-between; align-items: center; }
  .reach-bar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 12px 16px; margin-bottom: 18px; font-size: 13px; color: var(--muted); }
  .chip { background: var(--elev); border: 1px solid var(--border); color: var(--text); border-radius: 8px; padding: 5px 10px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; cursor: pointer; }
  .chip:hover { border-color: var(--accent-hi); }
  .svc-list { display: flex; flex-direction: column; gap: 8px; }
  .svc-row { display: flex; justify-content: space-between; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 12px 15px; flex-wrap: wrap; }
  .svc-meta { display: flex; align-items: center; gap: 12px; min-width: 200px; flex: 1; }
  .svc-name { font-weight: 600; font-size: 14px; }
  .svc-desc { font-size: 12px; color: var(--muted); margin-top: 2px; }
  .pill { border-radius: 8px; padding: 4px 9px; font-size: 11px; font-weight: 700; font-family: ui-monospace, monospace; border: 1px solid var(--border); }
  .pill.ok { background: var(--ok-bg); color: var(--ok); border-color: rgba(52,211,153,0.4); }
  .pill.warn { background: var(--warn-bg); color: var(--warn); border-color: rgba(251,191,36,0.4); }
  .pill.err { background: var(--err-bg); color: var(--err); border-color: rgba(251,113,133,0.4); }
  .btn { background: var(--accent); color: #fff; border: 1px solid var(--accent-hi); border-radius: 8px; padding: 8px 13px; font-size: 12px; font-weight: 600; cursor: pointer; }
  .btn.sec { background: var(--elev); border-color: var(--border); color: var(--text); }
  .btn:hover { opacity: 0.9; }
  .btn:disabled { opacity: 0.45; cursor: not-allowed; }
  .row-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  input, select, textarea { background: var(--elev); color: var(--text); border: 1px solid var(--border); border-radius: 8px; padding: 9px 11px; font-size: 13px; }
  input.wide, select.wide, textarea.wide { width: 100%; }
  textarea.editor { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; min-height: 320px; line-height: 1.5; }
  pre.term { background: #0B0508; border: 1px solid var(--border); border-radius: 10px; padding: 14px; overflow: auto; height: 380px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12.5px; line-height: 1.5; color: #FCE7F3; margin: 0; white-space: pre-wrap; word-break: break-word; }
  .field-group { display: flex; flex-direction: column; gap: 5px; margin-bottom: 12px; }
  .field-group label { font-size: 12px; color: var(--muted); font-weight: 600; }
  .auth-wrap { max-width: 440px; margin: 80px auto; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 24px; }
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
      <div class="page-sub" style="margin:0;">Full Remote PC Control (Default Password: <code>droiddeb</code>)</div>
    </div>
  </div>
  <div style="display:flex;flex-direction:column;gap:10px;">
    <input id="tokenInput" type="password" class="wide" placeholder="Dashboard Password (default: droiddeb)" onkeydown="if(event.key==='Enter')connectPanel()" />
    <button class="btn" onclick="connectPanel()">Login to Server Console</button>
    <div id="authMsg" style="font-size:12px;color:var(--err);"></div>
  </div>
  <div style="margin-top:16px;font-size:11px;color:var(--muted);">
    ${CopyrightInfo.NOTICE_LINE}<br/>Use on trusted LAN, USB Tethering, or Tailscale Mesh VPN.
  </div>
</div>

<div id="appShell" class="shell" style="display:none;">
  <aside class="sidebar">
    <div class="brand-row">
      <div class="logo">DD</div>
      <div>
        <div style="font-weight:700;font-size:15px;">DroidDeb</div>
        <div style="font-size:11px;color:var(--muted);">Full Server Console</div>
      </div>
    </div>
    <button class="nav-btn active" onclick="switchTab('overview', this)">Overview</button>
    <button class="nav-btn" onclick="switchTab('terminal', this)">Web Terminal</button>
    <button class="nav-btn" onclick="switchTab('services', this)">Services &amp; Daemons</button>
    <button class="nav-btn" onclick="switchTab('rootfs', this)">Containers &amp; Rootfs</button>
    <button class="nav-btn" onclick="switchTab('files', this); loadFiles(currentDir);">File Manager</button>
    <button class="nav-btn" onclick="switchTab('network', this)">Network, Tailscale &amp; USB</button>
    <button class="nav-btn" onclick="switchTab('settings', this)">Full Settings</button>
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
      <button class="btn sec" onclick="switchTab('terminal')">Terminal</button>
      <button class="btn sec" onclick="switchTab('services')">Services</button>
      <button class="btn sec" onclick="switchTab('rootfs')">Rootfs</button>
      <button class="btn sec" onclick="switchTab('files'); loadFiles(currentDir);">Files</button>
      <button class="btn sec" onclick="switchTab('network')">Net/USB</button>
      <button class="btn sec" onclick="switchTab('settings')">Settings</button>
      <button class="btn sec" onclick="switchTab('logs')">Logs</button>
    </div>

    <!-- 1. OVERVIEW TAB -->
    <section id="tab-overview" class="tab-view active">
      <div class="page-head">
        <div>
          <h1 class="page-title">Overview</h1>
          <div id="ovDeviceSub" class="page-sub">Connecting to Android server...</div>
        </div>
        <div class="row-actions">
          <span id="ovBackendPill" class="pill ok">BACKEND</span>
          <button class="btn" onclick="switchTab('terminal')">Open Web Terminal</button>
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
        <div class="card" style="margin:0;">
          <div class="m-label">CPU load</div>
          <div class="m-val"><span id="mCpu">0</span><span class="unit">%</span></div>
          <svg id="sparkCpu" class="spark" viewBox="0 0 180 34" preserveAspectRatio="none"></svg>
          <div id="mCpuSub" class="m-sub">DroidDeb · cores</div>
        </div>
        <div class="card" style="margin:0;">
          <div class="m-label">Temperature</div>
          <div class="m-val"><span id="mTemp">--</span><span class="unit">°C</span></div>
          <div class="bar-track"><div id="barTemp" class="bar-fill" style="width:0%"></div></div>
          <div id="mTempSub" class="m-sub">CPU · thermal nominal</div>
        </div>
        <div class="card" style="margin:0;">
          <div class="m-label">Network</div>
          <div class="m-val"><span id="mNetDown">↓ 0</span><span class="unit">KB/s</span></div>
          <svg id="sparkNet" class="spark" viewBox="0 0 180 34" preserveAspectRatio="none"></svg>
          <div id="mNetSub" class="m-sub">↑ 0 KB/s upload · whole phone</div>
        </div>
        <div class="card" style="margin:0;">
          <div class="m-label">Battery</div>
          <div class="m-val"><span id="mBat">--</span><span class="unit">%</span></div>
          <div class="bar-track"><div id="barBat" class="bar-fill ok" style="width:0%"></div></div>
          <div id="mBatSub" class="m-sub">Checking battery...</div>
        </div>
        <div class="card" style="margin:0;">
          <div class="m-label">Memory in use</div>
          <div class="m-val"><span id="mMem">--</span><span class="unit" id="mMemTotal">/ -- GB</span></div>
          <div class="bar-track"><div id="barMem" class="bar-fill ok" style="width:0%"></div></div>
          <div id="mMemSub" class="m-sub">-- GB free</div>
        </div>
        <div class="card" style="margin:0;">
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
        <div class="row-actions">
          <button class="btn sec" onclick="switchTab('rootfs')">Debian 12 / 13</button>
          <button class="btn sec" onclick="switchTab('settings')">All Settings</button>
        </div>
      </div>
      <div id="ovServicesList" class="svc-list"></div>
    </section>

    <!-- 2. FULL INTERACTIVE WEB TERMINAL TAB -->
    <section id="tab-terminal" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Web Terminal (Full Remote Shell)</h1>
          <div class="page-sub">Execute any command inside Debian (root / droiddeb) or Android Host directly from your PC</div>
        </div>
        <div class="row-actions">
          <select id="termTarget">
            <option value="container_root">Debian (root)</option>
            <option value="container_user">Debian (droiddeb)</option>
            <option value="android_host">Android Host (su/sh)</option>
          </select>
          <button class="btn sec" onclick="document.getElementById('termOut').textContent=''">Clear</button>
        </div>
      </div>

      <div class="card">
        <div class="row-actions" style="margin-bottom:10px;">
          <span class="chip" onclick="runTermPreset('uname -a && cat /etc/os-release | head -n 4')">OS Info</span>
          <span class="chip" onclick="runTermPreset('id')">id</span>
          <span class="chip" onclick="runTermPreset('ip a || hostname -I')">ip a</span>
          <span class="chip" onclick="runTermPreset('free -m && df -h /')">RAM / Disk</span>
          <span class="chip" onclick="runTermPreset('ps aux')">ps aux</span>
          <span class="chip" onclick="runTermPreset('pgrep -a sshd || echo sshd_stopped')">Check SSH</span>
          <span class="chip" onclick="runTermPreset('apt-get update')">apt update</span>
          <span class="chip" onclick="runTermPreset('opencode --version')">OpenCode</span>
        </div>
        <pre id="termOut" class="term">DroidDeb Remote Web Terminal ready. Select target above and run any command below.&#10;</pre>
        <div class="row-actions" style="margin-top:10px;">
          <input id="termCmd" class="wide" style="flex:1;font-family:ui-monospace,monospace;" placeholder="Type command (e.g. apt-get install -y nginx, ls -la, git status) and press Enter" onkeydown="termKeyDown(event)" />
          <button id="termRunBtn" class="btn" onclick="runTermCommand()">Run</button>
        </div>
      </div>
    </section>

    <!-- 3. SERVICES & CUSTOM DAEMONS TAB -->
    <section id="tab-services" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Services &amp; Background Daemons</h1>
          <div class="page-sub">Control core services, run custom background daemons (web/API/DB), and 1-click install tools</div>
        </div>
        <button class="btn sec" onclick="refreshAll()">Refresh</button>
      </div>

      <div id="fullServicesList" class="svc-list" style="margin-bottom:16px;"></div>

      <div class="card">
        <div style="font-weight:600;margin-bottom:6px;">Custom Background Daemon Launcher (Server Mode)</div>
        <div class="page-sub" style="margin:0 0 10px;">Run persistent background servers inside Debian (e.g. Python HTTP/FastAPI, Node.js, Nginx, Cloudflared)</div>
        <div class="row-actions" style="margin-bottom:10px;">
          <input id="daemonName" placeholder="Service name (e.g. webapp)" style="width:180px;" />
          <input id="daemonCmd" placeholder="Command (e.g. python3 -m http.server 8080)" style="flex:1;min-width:240px;font-family:ui-monospace,monospace;" />
          <button class="btn" onclick="startCustomDaemon()">Start Daemon</button>
        </div>
        <div id="customDaemonsList" class="svc-list"></div>
      </div>

      <div class="card">
        <div style="font-weight:600;margin-bottom:6px;">1-Click Container Software Installers</div>
        <div class="page-sub" style="margin:0 0 10px;">Installs directly inside Debian (live logs in Doctor &amp; Logs). Desktop GUI renders directly on the Android phone screen.</div>
        <div class="row-actions">
          <button class="btn" onclick="sendAction('install_coding')">Install Coding Stack + OpenCode CLI</button>
          <button class="btn sec" onclick="sendAction('install_xfce4')">Install XFCE4 (Phone Display)</button>
          <button class="btn sec" onclick="sendAction('install_lxqt')">Install LXQt (Phone Display)</button>
          <button class="btn sec" onclick="sendAction('install_vscode')">Install VS Code</button>
          <button class="btn sec" onclick="sendAction('repair_ssh')">Repair SSH &amp; Permissions</button>
        </div>
      </div>
    </section>

    <!-- 4. CONTAINERS & ROOTFS TAB -->
    <section id="tab-rootfs" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Containers &amp; Rootfs</h1>
          <div class="page-sub">Manage Root/Non-Root backend, Debian 12 (Bookworm) &amp; Debian 13 (Trixie), and Android Compat Layer</div>
        </div>
      </div>
      <div class="card">
        <div style="font-weight:600;margin-bottom:8px;">Execution Mode (Root vs Non-Root PRoot)</div>
        <div class="row-actions">
          <button class="btn sec" onclick="sendAction('mode_auto')">Auto</button>
          <button class="btn sec" onclick="sendAction('mode_root')">Root (unshare + chroot)</button>
          <button class="btn sec" onclick="sendAction('mode_nonroot')">Non-Root (Bundled PRoot)</button>
        </div>
      </div>
      <div class="card">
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
          <button class="btn" onclick="sendAction('install_bookworm')">1-Click Install Debian 12</button>
          <button class="btn" onclick="sendAction('install_trixie')">1-Click Install Debian 13</button>
          <button class="btn sec" onclick="sendAction('suite_bookworm')">Switch to Debian 12</button>
          <button class="btn sec" onclick="sendAction('suite_trixie')">Switch to Debian 13</button>
          <button class="btn sec" onclick="sendAction('apply_compat')">Repair Compat &amp; Permissions</button>
        </div>
        <div id="compatGrid" class="svc-list"></div>
      </div>
    </section>

    <!-- 5. REMOTE FILE MANAGER & CONFIG EDITOR TAB -->
    <section id="tab-files" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Container File Manager &amp; Editor</h1>
          <div class="page-sub">Browse, inspect, edit, and save configuration or code files inside Debian remotely from PC</div>
        </div>
        <div class="row-actions">
          <button class="btn sec" onclick="loadFiles('/home/droiddeb')">/home/droiddeb</button>
          <button class="btn sec" onclick="loadFiles('/root')">/root</button>
          <button class="btn sec" onclick="loadFiles('/etc')">/etc</button>
        </div>
      </div>
      <div class="grid-2">
        <div class="card">
          <div class="row-actions" style="margin-bottom:10px;">
            <input id="fileDirInput" class="wide" style="flex:1;font-family:ui-monospace,monospace;" value="/home/droiddeb" onkeydown="if(event.key==='Enter')loadFiles(this.value)" />
            <button class="btn sec" onclick="goParentDir()">Up</button>
            <button class="btn" onclick="loadFiles(document.getElementById('fileDirInput').value)">Open</button>
          </div>
          <div id="fileList" class="svc-list" style="max-height:420px;overflow:auto;"></div>
        </div>
        <div class="card">
          <div class="row-actions" style="margin-bottom:10px;">
            <input id="editFilePath" class="wide" style="flex:1;font-family:ui-monospace,monospace;" placeholder="/etc/hosts or /home/droiddeb/app.py" />
            <button class="btn" onclick="saveRemoteFile()">Save File</button>
          </div>
          <textarea id="editFileContent" class="wide editor" placeholder="Click a file on the left to inspect/edit, or enter a new file path above and click Save File."></textarea>
        </div>
      </div>
    </section>

    <!-- 6. NETWORK, TAILSCALE & USB TAB -->
    <section id="tab-network" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Network, Tailscale &amp; USB Hardware</h1>
          <div class="page-sub">Wi-Fi, Tailscale Mesh VPN (Android &amp; Container), USB OTG devices, and Bluetooth</div>
        </div>
        <button class="btn sec" onclick="refreshAll()">Scan Hardware</button>
      </div>
      <div id="netHardwareCards" class="svc-list" style="margin-bottom:14px;"></div>
      <div class="card">
        <div style="font-weight:600;margin-bottom:6px;">Start Tailscale Inside Debian Container (Userspace Mode)</div>
        <div class="page-sub" style="margin:0 0 10px;">Optional Auth Key (tskey-auth-...) to connect headless server automatically to your Tailnet</div>
        <div class="row-actions">
          <input id="tsAuthKey" type="password" placeholder="Optional Tailscale Auth Key (tskey-auth-...)" style="flex:1;min-width:240px;" />
          <button class="btn" onclick="startContainerTailscale()">Install &amp; Start Container Tailscale</button>
        </div>
      </div>
    </section>

    <!-- 7. FULL REMOTE SETTINGS TAB -->
    <section id="tab-settings" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Full Remote Settings</h1>
          <div class="page-sub">Configure every DroidDeb server, security, and desktop parameter remotely from PC</div>
        </div>
        <button class="btn" onclick="saveAllSettings()">Save All Settings</button>
      </div>
      <div class="grid-2">
        <div class="card">
          <div style="font-weight:600;margin-bottom:12px;">Container &amp; SSH Server</div>
          <div class="field-group"><label>Execution Mode</label>
            <select id="setMode" class="wide"><option value="auto">Auto</option><option value="root">Root (unshare+chroot)</option><option value="nonroot">Non-Root (PRoot)</option></select>
          </div>
          <div class="field-group"><label>Active Debian Suite</label>
            <select id="setSuite" class="wide"><option value="bookworm">Debian 12 (Bookworm)</option><option value="trixie">Debian 13 (Trixie)</option></select>
          </div>
          <div class="field-group"><label>Root SSH Port</label><input id="setRootSshPort" type="number" class="wide"/></div>
          <div class="field-group"><label>Non-Root SSH Port</label><input id="setNonRootSshPort" type="number" class="wide"/></div>
          <div class="field-group"><label>SSH Password (root &amp; droiddeb)</label><input id="setSshPass" type="password" class="wide" placeholder="Leave blank to keep current"/></div>
          <div class="field-group"><label>Allow Root SSH Login</label>
            <select id="setRootLogin" class="wide"><option value="true">Enabled (PermitRootLogin yes)</option><option value="false">Disabled</option></select>
          </div>
        </div>
        <div class="card">
          <div style="font-weight:600;margin-bottom:12px;">Web Console, Power &amp; Phone Desktop</div>
          <div class="field-group"><label>Web Dashboard Port</label><input id="setWebPort" type="number" class="wide"/></div>
          <div class="field-group"><label>Web Dashboard Password (min 4 chars)</label><input id="setWebPass" type="password" class="wide" placeholder="Leave blank to keep current"/></div>
          <div class="field-group"><label>Auto-Start on App Launch &amp; Boot</label>
            <select id="setAutoStart" class="wide"><option value="true">Enabled</option><option value="false">Disabled</option></select>
          </div>
          <div class="field-group"><label>Android WakeLock (PARTIAL_WAKE_LOCK)</label>
            <select id="setWakeLock" class="wide"><option value="true">Enabled</option><option value="false">Disabled</option></select>
          </div>
          <div class="field-group"><label>Phone Desktop Environment</label>
            <select id="setDe" class="wide"><option value="xfce4">XFCE4 (Lightweight)</option><option value="lxqt">LXQt (Ultra-Light)</option></select>
          </div>
          <div class="field-group"><label>PulseAudio Server</label><input id="setPulse" class="wide"/></div>
        </div>
      </div>
    </section>

    <!-- 8. DOCTOR & LOGS TAB -->
    <section id="tab-logs" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Doctor &amp; Live Logs</h1>
          <div class="page-sub">Full diagnostics, APK integrity, and real-time runtime log stream</div>
        </div>
        <div class="row-actions">
          <button class="btn" onclick="sendAction('doctor_run')">Run Doctor</button>
          <button class="btn sec" onclick="sendAction('clear_logs')">Clear Logs</button>
        </div>
      </div>
      <div id="doctorList" class="svc-list" style="margin-bottom:16px;"></div>
      <div class="card">
        <div style="font-weight:600;margin-bottom:8px;">Live Container &amp; Server Logs</div>
        <pre id="logsDump" class="term" style="height:340px;">Loading...</pre>
      </div>
    </section>
  </main>
</div>

<div id="toast" class="toast"></div>

<script>
let activeToken = localStorage.getItem('droiddeb_token') || sessionStorage.getItem('droiddeb_token') || '';
const cpuHist = new Array(20).fill(0);
const downHist = new Array(20).fill(0);
const cmdHistory = [];
let histIdx = -1;
let currentDir = '/home/droiddeb';
let settingsPopulated = false;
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
  window._toastT = setTimeout(() => { t.style.display = 'none'; }, 3200);
}

function copyText(txt) {
  navigator.clipboard?.writeText(txt);
  showToast('Copied: ' + txt);
}

function escHtml(s) {
  return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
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
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || data.message || ('HTTP ' + res.status));
  return data;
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
    msg.textContent = 'Login failed: ' + e.message;
  }
}

function renderSparkline(svgId, series, stroke, fill, maxVal) {
  const svg = document.getElementById(svgId);
  if (!svg) return;
  const w = 180, h = 34;
  const top = Math.max(maxVal, ...series, 1);
  const pts = series.map((v, i) => ((i / (series.length - 1)) * w).toFixed(1) + ',' + (h - 2 - ((v / top) * (h - 6))).toFixed(1));
  svg.innerHTML = '<polygon points="0,' + h + ' ' + pts.join(' ') + ' ' + w + ',' + h + '" fill="' + fill + '"/>' +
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
        ? '<button class="btn sec" onclick="sendAction(\'server_restart\')">Restart</button><button class="btn sec" onclick="sendAction(\'server_stop\')">Stop</button>'
        : '<button class="btn" onclick="sendAction(\'server_start\')">Start</button>';
    } else if (svc.id === 'gui') {
      btns = st.desktopGuiRunning
        ? '<button class="btn sec" onclick="sendAction(\'gui_stop\')">Stop Phone GUI</button>'
        : '<button class="btn sec" onclick="sendAction(\'gui_start_xfce4\')">XFCE4 (Phone)</button><button class="btn sec" onclick="sendAction(\'gui_start_lxqt\')">LXQt (Phone)</button>';
    }
    rows.push(
      '<div class="svc-row"><div class="svc-meta"><span class="dot ' + cls + '"></span><div><div class="svc-name">' + escHtml(svc.name) + '</div><div class="svc-desc">' + escHtml(svc.description) + (svc.detail ? ' · ' + escHtml(svc.detail) : '') + '</div></div></div>' +
      '<div class="row-actions"><span class="pill ' + cls + '">' + svc.health + '</span>' + btns + '</div></div>'
    );
  });
  const suOn = st.backend === 'root';
  rows.push(
    '<div class="svc-row"><div class="svc-meta"><span class="dot ' + (suOn ? 'ok' : 'warn') + '"></span><div><div class="svc-name">Superuser (su Root Backend)</div><div class="svc-desc">Switch freely between Root (unshare+chroot) and Non-Root (PRoot)</div></div></div>' +
    '<div class="row-actions"><span class="pill ' + (suOn ? 'ok' : 'warn') + '">' + (suOn ? 'ROOT ON' : 'NON-ROOT') + '</span>' +
    (suOn ? '<button class="btn sec" onclick="sendAction(\'mode_nonroot\')">Use Non-Root</button>' : '<button class="btn" onclick="sendAction(\'mode_root\')">Turn ON Root</button>') +
    '</div></div>'
  );
  const wlCls = st.wakeLockHeld ? 'ok' : 'warn';
  rows.push(
    '<div class="svc-row"><div class="svc-meta"><span class="dot ' + wlCls + '"></span><div><div class="svc-name">WakeLock &amp; Auto-Start on Boot</div><div class="svc-desc">Keep headless phone server alive 24/7</div></div></div>' +
    '<div class="row-actions"><span class="pill ' + wlCls + '">' + (st.wakeLockEnabled ? 'WL ON' : 'WL OFF') + '</span>' +
    (st.wakeLockEnabled ? '<button class="btn sec" onclick="sendAction(\'wakelock_off\')">WL Off</button>' : '<button class="btn sec" onclick="sendAction(\'wakelock_on\')">WL On</button>') +
    (st.autoStartOnBoot ? '<button class="btn sec" onclick="sendAction(\'autostart_off\')">Boot Off</button>' : '<button class="btn" onclick="sendAction(\'autostart_on\')">Boot On</button>') +
    '</div></div>'
  );
  host.innerHTML = rows.join('');
}

function renderStatus(st) {
  document.getElementById('ovDeviceSub').textContent = st.deviceModel + ' · ' + st.androidVersion + ' · ' + st.uptime;
  document.getElementById('ovBackendPill').textContent = st.backend.toUpperCase() + ' · DEBIAN ' + (st.suite === 'trixie' ? '13' : '12');

  const runningCount = (st.services || []).filter(s => s.health === 'RUNNING').length;
  const totalCount = (st.services || []).length;
  document.getElementById('ovBannerDot').className = 'dot ' + (st.rootfs?.installed && runningCount > 0 ? 'ok' : 'warn');
  document.getElementById('ovBannerTitle').textContent = st.statusBanner || (runningCount + ' of ' + totalCount + ' services running');
  document.getElementById('ovBannerSub').textContent = runningCount + ' of ' + totalCount + ' running · ' + st.uptime;

  const cpu = Number(st.cpuLoadPercent || 0);
  cpuHist.push(cpu); cpuHist.shift();
  document.getElementById('mCpu').textContent = cpu.toFixed(0);
  document.getElementById('mCpuSub').textContent = 'DroidDeb · ' + st.cpuCores + ' cores (' + st.primaryAbi + ')';
  renderSparkline('sparkCpu', cpuHist, '#F43F5E', 'rgba(225,29,72,0.22)', 100);

  const temp = st.temperatureCelsius;
  document.getElementById('mTemp').textContent = temp !== null ? Number(temp).toFixed(1) : 'N/A';
  const barTemp = document.getElementById('barTemp');
  barTemp.style.width = (temp !== null ? Math.min(100, (temp / 80) * 100) : 0) + '%';
  barTemp.className = 'bar-fill ' + (temp > 50 ? 'err' : (temp > 42 ? 'warn' : 'ok'));
  document.getElementById('mTempSub').textContent = 'CPU' + (st.batteryTempCelsius ? ' · battery ' + Number(st.batteryTempCelsius).toFixed(1) + ' °C' : '') + (temp > 45 ? ' · warm' : ' · normal');

  const down = Number(st.netDownKbPerSec || 0);
  const up = Number(st.netUpKbPerSec || 0);
  downHist.push(down); downHist.shift();
  document.getElementById('mNetDown').textContent = '↓ ' + down.toFixed(0);
  document.getElementById('mNetSub').textContent = '↑ ' + up.toFixed(0) + ' KB/s upload · whole phone';
  renderSparkline('sparkNet', downHist, '#34D399', 'rgba(52,211,153,0.18)', 100);

  const bat = Number(st.batteryPercent || 0);
  document.getElementById('mBat').textContent = bat;
  const barBat = document.getElementById('barBat');
  barBat.style.width = bat + '%';
  barBat.className = 'bar-fill ' + (bat < 20 ? 'err' : (bat < 40 ? 'warn' : 'ok'));
  document.getElementById('mBatSub').textContent = st.batteryStatus || 'On battery';

  const memUsedGb = (st.memoryUsedMb / 1024), memTotalGb = (st.memoryTotalMb / 1024);
  document.getElementById('mMem').textContent = memUsedGb.toFixed(1);
  document.getElementById('mMemTotal').textContent = '/ ' + memTotalGb.toFixed(1) + ' GB';
  document.getElementById('barMem').style.width = (st.memoryTotalMb > 0 ? (st.memoryUsedMb / st.memoryTotalMb) * 100 : 0).toFixed(1) + '%';
  document.getElementById('mMemSub').textContent = Math.max(0, memTotalGb - memUsedGb).toFixed(1) + ' GB free';

  const stoUsed = Number(st.storageUsedGb || 0), stoTotal = Number(st.storageTotalGb || 0);
  document.getElementById('mSto').textContent = stoUsed.toFixed(1);
  document.getElementById('mStoTotal').textContent = '/ ' + stoTotal.toFixed(1) + ' GB';
  document.getElementById('barSto').style.width = (stoTotal > 0 ? (stoUsed / stoTotal) * 100 : 0).toFixed(1) + '%';
  document.getElementById('mStoSub').textContent = Math.max(0, stoTotal - stoUsed).toFixed(1) + ' GB free';

  const chips = [
    '<span class="chip" onclick="copyText(\'' + escHtml(st.localIp) + '\')">' + escHtml(st.localIp) + '</span>',
    '<span class="chip" onclick="copyText(\'' + escHtml(st.hostname) + '\')">' + escHtml(st.hostname) + '</span>'
  ];
  if (st.tailscaleIp) chips.push('<span class="chip" onclick="copyText(\'' + escHtml(st.tailscaleIp) + '\')">' + escHtml(st.tailscaleIp) + ' (Tailscale)</span>');
  if (st.usbTetheringIp) chips.push('<span class="chip" onclick="copyText(\'' + escHtml(st.usbTetheringIp) + '\')">' + escHtml(st.usbTetheringIp) + ' (USB)</span>');
  chips.push('<span>Dashboard on port ' + st.webControlPort + ', SSH on ' + st.sshPort + ' · Full PC remote control enabled</span>');
  document.getElementById('reachBar').innerHTML = chips.join('');

  document.getElementById('ovServicesHeader').textContent = 'Services · ' + runningCount + ' of ' + totalCount + ' running';
  renderServicesInto('ovServicesList', st);
  renderServicesInto('fullServicesList', st);

  // Custom Daemons
  const daemons = st.customDaemons || [];
  document.getElementById('customDaemonsList').innerHTML = daemons.length === 0
    ? '<div class="page-sub" style="margin:0;">No custom daemons running yet. Add one above (e.g. Python/Node/Nginx).</div>'
    : daemons.map(d => {
        const cls = d.running ? 'ok' : 'err';
        return '<div class="svc-row"><div class="svc-meta"><span class="dot ' + cls + '"></span><div><div class="svc-name">' + escHtml(d.name) + (d.pid ? ' (PID ' + d.pid + ')' : '') + '</div><div class="svc-desc" style="font-family:monospace;">' + escHtml(d.command) + '</div></div></div>' +
          '<div class="row-actions"><span class="pill ' + cls + '">' + (d.running ? 'RUNNING' : 'STOPPED') + '</span><button class="btn sec" onclick="sendAction(\'daemon_stop:' + escHtml(d.name) + '\')">Stop</button></div></div>';
      }).join('');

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
    '<div class="svc-row"><div class="svc-name" style="font-size:13px;">' + escHtml(k) + '</div><span class="pill ' + (ok ? 'ok' : 'warn') + '">' + (ok ? 'OK' : 'MISSING') + '</span></div>'
  ).join('');

  // Network & USB
  const usbDevs = (st.usbDevices || []).map(d => d.name + ' (' + (d.granted ? 'granted' : 'pending') + ')').join(', ') || 'None attached';
  const netItems = [
    ['Wi-Fi LAN', st.wifiConnected ? 'CONNECTED' : 'OFF', st.wifiConnected ? 'ok' : 'err', st.wifiIp || 'Not connected'],
    ['Tailscale Mesh VPN', st.tailscaleConnected ? 'CONNECTED' : 'OFF', st.tailscaleConnected ? 'ok' : 'warn', st.tailscaleIp || 'Start Tailscale on phone or container below'],
    ['USB OTG / Host', st.usbHostSupported ? 'SUPPORTED' : 'N/A', st.usbHostSupported ? 'ok' : 'warn', 'USB Tether: ' + (st.usbTetheringIp || 'Off') + ' · Devices: ' + usbDevs],
    ['Bluetooth', st.bluetoothEnabled ? 'ON' : 'OFF', st.bluetoothEnabled ? 'ok' : 'warn', st.pairedBluetoothCount + ' paired device(s)']
  ];
  document.getElementById('netHardwareCards').innerHTML = netItems.map(([name, badge, cls, desc]) =>
    '<div class="svc-row"><div class="svc-meta"><span class="dot ' + cls + '"></span><div><div class="svc-name">' + escHtml(name) + '</div><div class="svc-desc">' + escHtml(desc) + '</div></div></div><span class="pill ' + cls + '">' + badge + '</span></div>'
  ).join('');

  // Populate Full Settings form once
  if (!settingsPopulated) {
    settingsPopulated = true;
    document.getElementById('setMode').value = st.mode || 'auto';
    document.getElementById('setSuite').value = st.suite || 'bookworm';
    document.getElementById('setRootSshPort').value = st.rootSshPort || 22;
    document.getElementById('setNonRootSshPort').value = st.nonRootSshPort || 2222;
    document.getElementById('setRootLogin').value = String(!!st.rootSshLogin);
    document.getElementById('setWebPort').value = st.webControlPort || 8800;
    document.getElementById('setAutoStart').value = String(!!st.autoStartOnBoot);
    document.getElementById('setWakeLock').value = String(!!st.wakeLockEnabled);
    document.getElementById('setDe').value = st.desktopEnvironment || 'xfce4';
    document.getElementById('setPulse').value = st.pulseServer || '127.0.0.1:4713';
  }
}

// --- Web Terminal ---
function termKeyDown(e) {
  const input = document.getElementById('termCmd');
  if (e.key === 'Enter') {
    runTermCommand();
  } else if (e.key === 'ArrowUp' && cmdHistory.length > 0) {
    e.preventDefault();
    histIdx = Math.min(cmdHistory.length - 1, histIdx + 1);
    input.value = cmdHistory[cmdHistory.length - 1 - histIdx];
  } else if (e.key === 'ArrowDown') {
    e.preventDefault();
    histIdx = Math.max(-1, histIdx - 1);
    input.value = histIdx === -1 ? '' : cmdHistory[cmdHistory.length - 1 - histIdx];
  }
}

function runTermPreset(cmd) {
  document.getElementById('termCmd').value = cmd;
  runTermCommand();
}

async function runTermCommand() {
  const input = document.getElementById('termCmd');
  const out = document.getElementById('termOut');
  const btn = document.getElementById('termRunBtn');
  const target = document.getElementById('termTarget').value;
  const cmd = input.value.trim();
  if (!cmd) return;
  cmdHistory.push(cmd);
  histIdx = -1;
  input.value = '';
  if (cmd === 'clear') { out.textContent = ''; return; }
  out.textContent += '\n$ [' + target + '] ' + cmd + '\n';
  out.scrollTop = out.scrollHeight;
  btn.disabled = true;
  try {
    const r = await api('/api/exec', { method: 'POST', body: JSON.stringify({ target, command: cmd }) });
    if (r.stdout) out.textContent += r.stdout + (r.stdout.endsWith('\n') ? '' : '\n');
    if (r.stderr) out.textContent += '[stderr] ' + r.stderr + (r.stderr.endsWith('\n') ? '' : '\n');
    if (r.exitCode !== 0) out.textContent += '[exit ' + r.exitCode + ']\n';
  } catch (e) {
    out.textContent += '[error] ' + e.message + '\n';
  }
  btn.disabled = false;
  out.scrollTop = out.scrollHeight;
  input.focus();
}

// --- Custom Daemons ---
async function startCustomDaemon() {
  const name = document.getElementById('daemonName').value.trim();
  const command = document.getElementById('daemonCmd').value.trim();
  if (!name || !command) return showToast('Enter daemon name and command');
  try {
    const r = await api('/api/daemon', { method: 'POST', body: JSON.stringify({ name, command }) });
    showToast(r.message);
    document.getElementById('daemonName').value = '';
    document.getElementById('daemonCmd').value = '';
    await refreshAll();
  } catch (e) { showToast('Failed: ' + e.message); }
}

// --- File Manager ---
async function loadFiles(dirPath) {
  currentDir = dirPath || '/';
  document.getElementById('fileDirInput').value = currentDir;
  const list = document.getElementById('fileList');
  list.innerHTML = '<div class="page-sub">Loading...</div>';
  try {
    const data = await api('/api/files?path=' + encodeURIComponent(currentDir));
    if (data.error) { list.innerHTML = '<div style="color:var(--err);font-size:12px;">' + escHtml(data.error) + '</div>'; return; }
    list.innerHTML = (data.entries || []).map(e => {
      const icon = e.isDir ? '📁' : '📄';
      const click = e.isDir
        ? 'loadFiles(' + JSON.stringify(e.path) + ')'
        : 'openRemoteFile(' + JSON.stringify(e.path) + ')';
      return '<div class="svc-row" style="cursor:pointer;padding:9px 12px;" onclick=' + JSON.stringify(click) + '>' +
        '<div><strong>' + icon + ' ' + escHtml(e.name) + '</strong><div class="svc-desc">' + escHtml(e.mode) + (e.isDir ? '' : ' · ' + e.sizeBytes + ' B') + '</div></div></div>';
    }).join('') || '<div class="page-sub">(empty directory)</div>';
  } catch (e) {
    list.innerHTML = '<div style="color:var(--err);font-size:12px;">' + escHtml(e.message) + '</div>';
  }
}

function goParentDir() {
  const parts = currentDir.split('/').filter(Boolean);
  parts.pop();
  loadFiles('/' + parts.join('/'));
}

async function openRemoteFile(path) {
  document.getElementById('editFilePath').value = path;
  document.getElementById('editFileContent').value = 'Loading...';
  try {
    const data = await api('/api/file?path=' + encodeURIComponent(path));
    if (data.error) { showToast(data.error); document.getElementById('editFileContent').value = ''; return; }
    document.getElementById('editFileContent').value = data.content || '';
  } catch (e) { showToast('Read failed: ' + e.message); }
}

async function saveRemoteFile() {
  const path = document.getElementById('editFilePath').value.trim();
  const content = document.getElementById('editFileContent').value;
  if (!path) return showToast('Enter a file path first');
  try {
    const r = await api('/api/file', { method: 'POST', body: JSON.stringify({ path, content }) });
    showToast(r.message);
    await loadFiles(currentDir);
  } catch (e) { showToast('Save failed: ' + e.message); }
}

// --- Container Tailscale ---
async function startContainerTailscale() {
  const key = document.getElementById('tsAuthKey').value.trim();
  await sendAction('tailscale_container_up:' + key);
  document.getElementById('tsAuthKey').value = '';
}

// --- Full Remote Settings ---
async function saveAllSettings() {
  const payload = {
    executionMode: document.getElementById('setMode').value,
    debianSuite: document.getElementById('setSuite').value,
    rootSshPort: Number(document.getElementById('setRootSshPort').value),
    nonRootSshPort: Number(document.getElementById('setNonRootSshPort').value),
    sshPassword: document.getElementById('setSshPass').value.trim(),
    rootSshLogin: document.getElementById('setRootLogin').value === 'true',
    webControlPort: Number(document.getElementById('setWebPort').value),
    webControlPassword: document.getElementById('setWebPass').value.trim(),
    autoStartOnBoot: document.getElementById('setAutoStart').value === 'true',
    wakeLockEnabled: document.getElementById('setWakeLock').value === 'true',
    desktopEnvironment: document.getElementById('setDe').value,
    pulseServer: document.getElementById('setPulse').value.trim()
  };
  try {
    const r = await api('/api/settings', { method: 'POST', body: JSON.stringify(payload) });
    if (payload.webControlPassword && payload.webControlPassword.length >= 4) {
      activeToken = payload.webControlPassword;
      localStorage.setItem('droiddeb_token', activeToken);
      sessionStorage.setItem('droiddeb_token', activeToken);
    }
    document.getElementById('setSshPass').value = '';
    document.getElementById('setWebPass').value = '';
    showToast(r.message);
    settingsPopulated = false;
    await refreshAll();
  } catch (e) { showToast('Save failed: ' + e.message); }
}

async function refreshDoctorAndLogs() {
  const [doc, logs] = await Promise.all([api('/api/doctor'), api('/api/logs')]);
  document.getElementById('doctorList').innerHTML = (doc.checks || []).map(c => {
    const cls = c.severity === 'PASS' ? 'ok' : (c.severity === 'FAIL' ? 'err' : 'warn');
    return '<div class="svc-row"><div class="svc-meta"><span class="dot ' + cls + '"></span><div><div class="svc-name">' + escHtml(c.title) + '</div><div class="svc-desc">' + escHtml(c.value) + '</div></div></div><span class="pill ' + cls + '">' + c.severity + '</span></div>';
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
