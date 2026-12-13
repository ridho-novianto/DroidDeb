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
<title>DroidDeb — Laptop Web Control Panel</title>
<style>
  :root {
    --bg: #10090C; --sidebar: #160C10; --card: #1D1016; --elev: #26151D;
    --border: #3B1E2B; --accent: #E11D48; --accent-hi: #F43F5E; --soft: #3B1221;
    --ok: #34D399; --warn: #FBBF24; --err: #FB7185; --text: #FCE7F3; --muted: #C4A1B0;
  }
  * { box-sizing: border-box; font-family: ui-sans-serif, system-ui, -apple-system, sans-serif; }
  body { margin: 0; background: var(--bg); color: var(--text); padding: 20px; }
  .wrap { max-width: 1080px; margin: 0 auto; }
  .top { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 12px;
         background: var(--sidebar); border: 1px solid var(--border); border-radius: 12px; padding: 14px 18px; margin-bottom: 16px; }
  .brand { font-weight: 700; font-size: 18px; color: var(--accent-hi); }
  .badge { background: var(--soft); border: 1px solid var(--border); color: var(--text); border-radius: 8px; padding: 4px 10px; font-size: 12px; }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 16px; margin-bottom: 14px; }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 12px; margin-bottom: 14px; }
  .metric-val { font-size: 24px; font-weight: 700; margin-top: 6px; }
  .muted { color: var(--muted); font-size: 12px; }
  input { background: var(--elev); color: var(--text); border: 1px solid var(--border); border-radius: 8px; padding: 9px 12px; min-width: 240px; }
  button { background: var(--accent); color: #fff; border: 1px solid var(--accent-hi); border-radius: 8px; padding: 9px 14px; font-weight: 600; cursor: pointer; }
  button.sec { background: var(--elev); border-color: var(--border); color: var(--text); }
  button:hover { opacity: 0.92; }
  .actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
  pre { background: var(--sidebar); border: 1px solid var(--border); border-radius: 8px; padding: 12px; overflow: auto; max-height: 260px; font-size: 12px; color: #F9D5E5; }
  .warn-box { background: var(--soft); border: 1px solid var(--accent); border-radius: 8px; padding: 10px 12px; font-size: 12px; margin-bottom: 14px; }
  .footer { text-align: center; color: var(--muted); font-size: 12px; margin-top: 20px; }
</style>
</head>
<body>
<div class="wrap">
  <div class="top">
    <div>
      <div class="brand">DroidDeb • Laptop Web Control</div>
      <div class="muted">Remote telemetry, logs & controlled actions over local Wi-Fi/LAN</div>
    </div>
    <div id="modeBadge" class="badge">Unauthenticated</div>
  </div>

  <div class="warn-box">
    <strong>Network Security Notice:</strong> Use only on trusted local networks (LAN/hotspot). Desktop GUI (XFCE4/LXQt &amp; VS Code ARM64) runs directly on the Android screen via X11—this panel is strictly for laptop monitoring &amp; control.
  </div>

  <div class="card" id="authCard">
    <div style="font-weight:600;margin-bottom:8px;">Authenticate with DroidDeb Token / PIN</div>
    <div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;">
      <input id="tokenInput" type="password" placeholder="Enter token from DroidDeb app" />
      <button onclick="connectPanel()">Unlock Panel</button>
      <span id="authMsg" class="muted"></span>
    </div>
  </div>

  <div id="dashboard" style="display:none;">
    <div class="grid">
      <div class="card"><div class="muted">CPU Load</div><div id="mCpu" class="metric-val">--%</div></div>
      <div class="card"><div class="muted">Temperature</div><div id="mTemp" class="metric-val">-- °C</div></div>
      <div class="card"><div class="muted">Memory in use</div><div id="mMem" class="metric-val">--</div></div>
      <div class="card"><div class="muted">Storage in use</div><div id="mSto" class="metric-val">--</div></div>
    </div>

    <div class="card">
      <div style="font-weight:600;">Controlled Actions</div>
      <div class="actions">
        <button onclick="sendAction('server_start')">Start SSH Server</button>
        <button class="sec" onclick="sendAction('server_stop')">Stop SSH Server</button>
        <button class="sec" onclick="sendAction('gui_start_xfce4')">Start XFCE4 (Android X11)</button>
        <button class="sec" onclick="sendAction('gui_start_lxqt')">Start LXQt (Android X11)</button>
        <button class="sec" onclick="sendAction('gui_stop')">Stop Android GUI</button>
        <button class="sec" onclick="sendAction('doctor_run')">Run Doctor</button>
        <button class="sec" onclick="refreshAll()">Refresh</button>
      </div>
      <div id="actionMsg" class="muted" style="margin-top:8px;"></div>
    </div>

    <div class="card">
      <div style="font-weight:600;margin-bottom:8px;">Services &amp; Reach Info</div>
      <pre id="statusDump">Loading...</pre>
    </div>

    <div class="card">
      <div style="font-weight:600;margin-bottom:8px;">Live Container &amp; Server Logs</div>
      <pre id="logsDump">Loading...</pre>
    </div>
  </div>

  <div class="footer">
    ${CopyrightInfo.NOTICE_LINE}<br/>
    ${CopyrightInfo.LICENSE_NAME} — Unauthorized redistribution, ownership claims, or commercial use prohibited.
  </div>
</div>

<script>
let activeToken = sessionStorage.getItem('droiddeb_token') || '';
if (activeToken) { document.getElementById('tokenInput').value = activeToken; connectPanel(); }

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
  try {
    const st = await api('/api/status');
    sessionStorage.setItem('droiddeb_token', activeToken);
    document.getElementById('authCard').style.display = 'none';
    document.getElementById('dashboard').style.display = 'block';
    renderStatus(st);
    await refreshLogs();
    setInterval(refreshAll, 5000);
  } catch (e) {
    msg.textContent = 'Authentication failed (' + e.message + ')';
  }
}

function renderStatus(st) {
  document.getElementById('modeBadge').textContent = 'Backend: ' + st.backend + ' | SSH :' + st.sshPort;
  document.getElementById('mCpu').textContent = st.cpuLoadPercent.toFixed(1) + '%';
  document.getElementById('mTemp').textContent = st.temperatureCelsius !== null ? st.temperatureCelsius.toFixed(1) + ' °C' : 'N/A';
  document.getElementById('mMem').textContent = st.memoryUsedMb + ' / ' + st.memoryTotalMb + ' MB';
  document.getElementById('mSto').textContent = st.storageUsedGb.toFixed(1) + ' / ' + st.storageTotalGb.toFixed(1) + ' GB';
  document.getElementById('statusDump').textContent = JSON.stringify(st, null, 2);
}

async function refreshLogs() {
  const data = await api('/api/logs');
  document.getElementById('logsDump').textContent = (data.logs || []).map(l => '[' + l.timestamp + '] [' + l.level + '] ' + l.tag + ': ' + l.message).join('\n') || '(no logs yet)';
}

async function refreshAll() {
  if (!activeToken) return;
  try {
    renderStatus(await api('/api/status'));
    await refreshLogs();
  } catch (_) {}
}

async function sendAction(action) {
  const el = document.getElementById('actionMsg');
  el.textContent = 'Running ' + action + '...';
  try {
    const r = await api('/api/action', { method: 'POST', body: JSON.stringify({ action }) });
    el.textContent = r.message;
    await refreshAll();
  } catch (e) {
    el.textContent = 'Action failed: ' + e.message;
  }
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
