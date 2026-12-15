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
    suspend fun handleAiChat(prompt: String): Pair<Boolean, String>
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
                    method == "POST" && path == "/api/ai/chat" -> {
                        val prompt = runCatching { JSONObject(body).optString("prompt", "") }.getOrDefault("")
                        val (ok, reply) = delegate.handleAiChat(prompt)
                        writeResponse(out, if (ok) 200 else 400, "application/json", """{"ok":$ok,"reply":"${jsonEscape(reply)}"}""")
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
<title>DroidDeb — Executive Console</title>
<link rel="icon" type="image/svg+xml" href="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='16 16 76 76'%3E%3Cpath fill='%231D1016' stroke='%233B1E2B' stroke-width='2' d='M24,24 L84,24 Q90,24 90,30 L90,78 Q90,84 84,84 L24,84 Q18,84 18,78 L18,30 Q18,24 24,24 Z'/%3E%3Cpath fill='%23E11D48' d='M54,32 C66.15,32 76,41.85 76,54 C76,63.2 70.3,71.1 62.2,74.4 L59.7,68.2 C65.4,65.9 69.3,60.4 69.3,54 C69.3,45.5 62.5,38.7 54,38.7 C45.5,38.7 38.7,45.5 38.7,54 C38.7,60.1 42.3,65.3 47.4,67.8 L44.4,73.8 C36.9,70.1 32,62.6 32,54 C32,41.85 41.85,32 54,32 Z'/%3E%3Cpath fill='%23F43F5E' d='M54,44 C59.5,44 64,48.5 64,54 C64,57.8 61.9,61.1 58.7,62.8 L56.5,58.6 C58.2,57.7 59.3,56 59.3,54 C59.3,51.1 56.9,48.7 54,48.7 C51.1,48.7 48.7,51.1 48.7,54 C48.7,55.9 49.7,57.5 51.3,58.4 L49.1,62.6 C46,60.9 44,57.7 44,54 C44,48.5 48.5,44 54,44 Z'/%3E%3C/svg%3E"/>
<style>
  :root {
    --bg: #0B0A0C; --sidebar: #111013; --card: #161419; --elev: #1F1C23;
    --border: #28242E; --accent: #D70A53; --accent-hi: #E82369; --soft: #2B121C;
    --ok: #22C55E; --warn: #EAB308; --err: #EF4444;
    --text: #F5F3F7; --sec: #A8A2B3; --muted: #7C7688;
  }
  * { box-sizing: border-box; font-family: -apple-system, BlinkMacSystemFont, "Inter", "Segoe UI", Roboto, sans-serif; }
  body { margin: 0; background: var(--bg); color: var(--text); min-height: 100vh; -webkit-font-smoothing: antialiased; }
  .shell { display: flex; min-height: 100vh; }

  /* Sidebar */
  .sidebar { width: 224px; background: var(--sidebar); border-right: 1px solid var(--border); padding: 20px 12px; display: flex; flex-direction: column; gap: 2px; flex-shrink: 0; }
  .brand-row { display: flex; align-items: center; gap: 10px; padding: 2px 8px 16px; margin-bottom: 10px; border-bottom: 1px solid var(--border); }
  .logo-svg { width: 32px; height: 32px; border-radius: 7px; flex-shrink: 0; display: block; }
  .nav-btn { width: 100%; text-align: left; background: transparent; border: none; color: var(--sec); border-radius: 8px; padding: 9px 10px; font-size: 13px; font-weight: 500; cursor: pointer; display: flex; align-items: center; justify-content: space-between; transition: background 0.12s, color 0.12s; }
  .nav-btn:hover { background: var(--elev); color: var(--text); }
  .nav-btn.active { background: var(--elev); color: var(--text); font-weight: 600; box-shadow: inset 2px 0 0 var(--accent); }
  .nav-sep { height: 1px; background: var(--border); margin: 10px 6px; }
  .footer { margin-top: auto; padding: 14px 8px 0; border-top: 1px solid var(--border); font-size: 11px; line-height: 1.45; color: var(--muted); }

  /* Main canvas — fluid full width on wide monitors */
  .main { flex: 1; min-width: 0; width: 100%; max-width: none; padding: 28px 36px; }
  .page-head { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; margin-bottom: 20px; flex-wrap: wrap; }
  .page-title { font-size: 24px; font-weight: 600; margin: 0; letter-spacing: -0.02em; }
  .page-sub { color: var(--muted); font-size: 13px; margin-top: 3px; }
  .sec-head { display: flex; justify-content: space-between; align-items: center; margin: 22px 0 10px; gap: 10px; flex-wrap: wrap; }
  .sec-title { font-size: 13px; font-weight: 600; color: var(--sec); letter-spacing: 0.01em; }

  /* Flat surfaces & dividers */
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 16px 18px; margin-bottom: 14px; }
  .table-card { background: var(--card); border: 1px solid var(--border); border-radius: 10px; overflow: hidden; margin-bottom: 14px; }
  .table-row { display: flex; justify-content: space-between; align-items: center; gap: 14px; padding: 12px 16px; border-bottom: 1px solid var(--border); flex-wrap: wrap; }
  .table-row:last-child { border-bottom: none; }
  .row-meta { display: flex; align-items: center; gap: 11px; min-width: 210px; flex: 1; }
  .row-title { font-size: 13.5px; font-weight: 500; color: var(--text); }
  .row-sub { font-size: 12px; color: var(--muted); margin-top: 2px; }
  .banner { display: flex; justify-content: space-between; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 11px 16px; margin-bottom: 18px; flex-wrap: wrap; }
  .banner-left { display: flex; align-items: center; gap: 10px; font-size: 13px; }
  .dot { width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; }
  .dot.ok { background: var(--ok); } .dot.warn { background: var(--warn); } .dot.err { background: var(--err); }

  /* KPI Grid */
  .grid-6 { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-bottom: 18px; }
  .grid-2 { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }
  @media (max-width: 920px) { .grid-6, .grid-2 { grid-template-columns: repeat(2, minmax(0, 1fr)); } .sidebar { display: none; } .main { padding: 16px; } }
  @media (max-width: 560px) { .grid-6, .grid-2 { grid-template-columns: 1fr; } }
  .kpi { background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 15px 16px; }
  .m-label { font-size: 12px; color: var(--muted); font-weight: 500; }
  .m-val { font-size: 26px; font-weight: 600; margin: 6px 0 10px; font-variant-numeric: tabular-nums; letter-spacing: -0.02em; }
  .m-val span.unit { font-size: 13px; font-weight: 400; color: var(--muted); margin-left: 3px; }
  .m-sub { font-size: 12px; color: var(--muted); margin-top: 8px; }
  .bar-track { width: 100%; height: 4px; border-radius: 4px; background: var(--elev); overflow: hidden; }
  .bar-fill { height: 100%; border-radius: 4px; background: var(--accent); transition: width 0.3s ease; }
  .bar-fill.ok { background: var(--ok); } .bar-fill.warn { background: var(--warn); } .bar-fill.err { background: var(--err); }
  .spark { width: 100%; height: 42px; display: block; }

  /* Chips, status tags & controls */
  .reach-bar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 11px 14px; font-size: 12.5px; color: var(--muted); }
  .chip { background: var(--elev); border: 1px solid var(--border); color: var(--text); border-radius: 6px; padding: 4px 9px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; cursor: pointer; }
  .chip:hover { border-color: var(--accent); }
  .tag { display: inline-flex; align-items: center; gap: 6px; font-size: 11.5px; font-weight: 500; color: var(--sec); padding: 3px 8px; border-radius: 6px; background: var(--elev); border: 1px solid var(--border); }
  .tag.ok { color: var(--ok); } .tag.warn { color: var(--warn); } .tag.err { color: var(--err); }
  .btn { background: var(--accent); color: #fff; border: 1px solid var(--accent); border-radius: 7px; padding: 7px 13px; font-size: 12.5px; font-weight: 500; cursor: pointer; transition: opacity 0.12s; }
  .btn.sec { background: var(--elev); border-color: var(--border); color: var(--text); }
  .btn.ghost { background: transparent; border-color: transparent; color: var(--sec); padding: 6px 10px; }
  .btn.ghost:hover { color: var(--text); background: var(--elev); }
  .btn:hover { opacity: 0.9; }
  .btn:disabled { opacity: 0.45; cursor: not-allowed; }
  .row-actions { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }

  /* Forms & terminal */
  input, select, textarea { background: var(--elev); color: var(--text); border: 1px solid var(--border); border-radius: 7px; padding: 8px 11px; font-size: 13px; outline: none; }
  input:focus, select:focus, textarea:focus { border-color: var(--accent); }
  input.wide, select.wide, textarea.wide { width: 100%; }
  textarea.editor { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; min-height: 340px; line-height: 1.5; font-size: 12.5px; }
  pre.term { background: #070608; border: 1px solid var(--border); border-radius: 8px; padding: 14px; overflow: auto; height: 400px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12.5px; line-height: 1.55; color: #E8E5EC; margin: 0; white-space: pre-wrap; word-break: break-word; }
  .field-group { display: flex; flex-direction: column; gap: 5px; margin-bottom: 12px; }
  .field-group label { font-size: 12px; color: var(--sec); font-weight: 500; }

  /* Auth & overlays */
  .auth-wrap { max-width: 400px; margin: 96px auto; background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 26px; }
  .toast { position: fixed; bottom: 20px; right: 20px; background: var(--elev); border: 1px solid var(--border); border-left: 3px solid var(--accent); color: var(--text); padding: 10px 14px; border-radius: 8px; font-size: 12.5px; display: none; z-index: 99; }
  .tab-view { display: none; } .tab-view.active { display: block; }
  .mobile-tabs { display: none; gap: 6px; overflow-x: auto; padding-bottom: 12px; margin-bottom: 14px; border-bottom: 1px solid var(--border); }
  @media (max-width: 920px) { .mobile-tabs { display: flex; } }
</style>
</head>
<body>

<div id="authScreen" class="auth-wrap">
  <div style="display:flex;align-items:center;gap:12px;margin-bottom:18px;">
    <svg class="logo-svg" viewBox="16 16 76 76" xmlns="http://www.w3.org/2000/svg"><path fill="#1D1016" stroke="#3B1E2B" stroke-width="2" d="M24,24 L84,24 Q90,24 90,30 L90,78 Q90,84 84,84 L24,84 Q18,84 18,78 L18,30 Q18,24 24,24 Z"/><path fill="#E11D48" d="M54,32 C66.15,32 76,41.85 76,54 C76,63.2 70.3,71.1 62.2,74.4 L59.7,68.2 C65.4,65.9 69.3,60.4 69.3,54 C69.3,45.5 62.5,38.7 54,38.7 C45.5,38.7 38.7,45.5 38.7,54 C38.7,60.1 42.3,65.3 47.4,67.8 L44.4,73.8 C36.9,70.1 32,62.6 32,54 C32,41.85 41.85,32 54,32 Z"/><path fill="#F43F5E" d="M54,44 C59.5,44 64,48.5 64,54 C64,57.8 61.9,61.1 58.7,62.8 L56.5,58.6 C58.2,57.7 59.3,56 59.3,54 C59.3,51.1 56.9,48.7 54,48.7 C51.1,48.7 48.7,51.1 48.7,54 C48.7,55.9 49.7,57.5 51.3,58.4 L49.1,62.6 C46,60.9 44,57.7 44,54 C44,48.5 48.5,44 54,44 Z"/></svg>
    <div>
      <div style="font-weight:600;font-size:16px;">DroidDeb Console</div>
      <div class="page-sub" style="margin:0;">Unrestricted Remote Control (Default: <code>droiddeb</code>)</div>
    </div>
  </div>
  <div style="display:flex;flex-direction:column;gap:10px;">
    <input id="tokenInput" type="password" class="wide" placeholder="Dashboard password" onkeydown="if(event.key==='Enter')connectPanel()" />
    <button class="btn" onclick="connectPanel()">Sign in</button>
    <div id="authMsg" style="font-size:12px;color:var(--err);"></div>
  </div>
  <div style="margin-top:18px;font-size:11px;line-height:1.5;color:var(--muted);">
    ${CopyrightInfo.NOTICE_LINE}<br/>Use on trusted LAN, USB Tethering, or Tailscale.
  </div>
</div>

<div id="appShell" class="shell" style="display:none;">
  <aside class="sidebar">
    <div class="brand-row">
      <svg class="logo-svg" viewBox="16 16 76 76" xmlns="http://www.w3.org/2000/svg"><path fill="#1D1016" stroke="#3B1E2B" stroke-width="2" d="M24,24 L84,24 Q90,24 90,30 L90,78 Q90,84 84,84 L24,84 Q18,84 18,78 L18,30 Q18,24 24,24 Z"/><path fill="#E11D48" d="M54,32 C66.15,32 76,41.85 76,54 C76,63.2 70.3,71.1 62.2,74.4 L59.7,68.2 C65.4,65.9 69.3,60.4 69.3,54 C69.3,45.5 62.5,38.7 54,38.7 C45.5,38.7 38.7,45.5 38.7,54 C38.7,60.1 42.3,65.3 47.4,67.8 L44.4,73.8 C36.9,70.1 32,62.6 32,54 C32,41.85 41.85,32 54,32 Z"/><path fill="#F43F5E" d="M54,44 C59.5,44 64,48.5 64,54 C64,57.8 61.9,61.1 58.7,62.8 L56.5,58.6 C58.2,57.7 59.3,56 59.3,54 C59.3,51.1 56.9,48.7 54,48.7 C51.1,48.7 48.7,51.1 48.7,54 C48.7,55.9 49.7,57.5 51.3,58.4 L49.1,62.6 C46,60.9 44,57.7 44,54 C44,48.5 48.5,44 54,44 Z"/></svg>
      <div>
        <div style="font-weight:600;font-size:14px;">DroidDeb</div>
        <div style="font-size:11px;color:var(--muted);">Executive Console</div>
      </div>
    </div>
    <button class="nav-btn active" data-tab="overview" onclick="switchTab('overview', this)">Overview</button>
    <button class="nav-btn" data-tab="terminal" onclick="switchTab('terminal', this)">Terminal</button>
    <button class="nav-btn" data-tab="services" onclick="switchTab('services', this)">Services</button>
    <button class="nav-btn" data-tab="ai" onclick="switchTab('ai', this)">Local AI</button>
    <button class="nav-btn" data-tab="debian" onclick="switchTab('debian', this); loadFiles(currentDir);">Debian &amp; Files</button>
    <button class="nav-btn" data-tab="network" onclick="switchTab('network', this)">Network &amp; USB</button>
    <button class="nav-btn" data-tab="settings" onclick="switchTab('settings', this)">Settings &amp; Logs</button>
    <div class="nav-sep"></div>
    <button class="nav-btn" onclick="logoutPanel()">Sign out</button>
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
      <button class="btn sec" onclick="switchTab('ai')">Local AI</button>
      <button class="btn sec" onclick="switchTab('debian'); loadFiles(currentDir);">Debian &amp; Files</button>
      <button class="btn sec" onclick="switchTab('network')">Network</button>
      <button class="btn sec" onclick="switchTab('settings')">Settings</button>
    </div>

    <!-- 1. OVERVIEW -->
    <section id="tab-overview" class="tab-view active">
      <div class="page-head">
        <div>
          <h1 class="page-title">Overview</h1>
          <div id="ovDeviceSub" class="page-sub">Connecting to device...</div>
        </div>
        <div class="row-actions">
          <span id="ovBackendPill" class="tag">BACKEND</span>
          <button class="btn sec" onclick="switchTab('terminal')">Terminal</button>
          <button class="btn sec" onclick="refreshAll()">Refresh</button>
        </div>
      </div>

      <div class="banner">
        <div class="banner-left">
          <span id="ovBannerDot" class="dot ok"></span>
          <span id="ovBannerTitle" style="font-weight:500;">Checking services...</span>
          <span id="ovBannerSub" style="color:var(--muted);"></span>
        </div>
        <button class="btn ghost" onclick="switchTab('services')">Manage services →</button>
      </div>

      <div class="grid-6">
        <div class="kpi">
          <div class="m-label">CPU load</div>
          <div class="m-val"><span id="mCpu">0</span><span class="unit">%</span></div>
          <svg id="sparkCpu" class="spark" viewBox="0 0 240 42" preserveAspectRatio="none"></svg>
          <div id="mCpuSub" class="m-sub">DroidDeb</div>
        </div>
        <div class="kpi">
          <div class="m-label">Temperature</div>
          <div class="m-val"><span id="mTemp">--</span><span class="unit">°C</span></div>
          <svg id="sparkTemp" class="spark" viewBox="0 0 240 42" preserveAspectRatio="none"></svg>
          <div id="mTempSub" class="m-sub">Thermal nominal</div>
        </div>
        <div class="kpi">
          <div class="m-label">Network</div>
          <div class="m-val"><span id="mNetDown">↓ 0</span><span class="unit">KB/s</span></div>
          <svg id="sparkNet" class="spark" viewBox="0 0 240 42" preserveAspectRatio="none"></svg>
          <div id="mNetSub" class="m-sub">↑ 0 KB/s upload</div>
        </div>
        <div class="kpi">
          <div class="m-label">Battery</div>
          <div class="m-val"><span id="mBat">--</span><span class="unit">%</span></div>
          <svg id="sparkBat" class="spark" viewBox="0 0 240 42" preserveAspectRatio="none"></svg>
          <div id="mBatSub" class="m-sub">Reading status...</div>
        </div>
        <div class="kpi">
          <div class="m-label">Memory in use</div>
          <div class="m-val"><span id="mMem">--</span><span class="unit" id="mMemTotal">/ -- GB</span></div>
          <svg id="sparkMem" class="spark" viewBox="0 0 240 42" preserveAspectRatio="none"></svg>
          <div id="mMemSub" class="m-sub">-- GB free</div>
        </div>
        <div class="kpi">
          <div class="m-label">Storage in use</div>
          <div class="m-val"><span id="mSto">--</span><span class="unit" id="mStoTotal">/ -- GB</span></div>
          <svg id="sparkSto" class="spark" viewBox="0 0 240 42" preserveAspectRatio="none"></svg>
          <div id="mStoSub" class="m-sub">-- GB free</div>
        </div>
      </div>

      <div class="sec-head"><span class="sec-title">Reach this phone</span></div>
      <div id="reachBar" class="reach-bar"></div>

      <div class="sec-head">
        <span id="ovServicesHeader" class="sec-title">Services</span>
        <div class="row-actions">
          <button class="btn ghost" onclick="switchTab('debian'); loadFiles(currentDir);">Debian &amp; Files</button>
          <button class="btn ghost" onclick="switchTab('settings')">Settings</button>
        </div>
      </div>
      <div id="ovServicesList" class="table-card"></div>
    </section>

    <!-- 2. TERMINAL -->
    <section id="tab-terminal" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Terminal</h1>
          <div class="page-sub">Unrestricted remote shell inside Debian or Android Host</div>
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
          <span class="chip" onclick="runTermPreset('uname -a && cat /etc/os-release | head -n 4')">OS</span>
          <span class="chip" onclick="runTermPreset('id')">id</span>
          <span class="chip" onclick="runTermPreset('ip a || hostname -I')">ip a</span>
          <span class="chip" onclick="runTermPreset('free -m && df -h /')">RAM / Disk</span>
          <span class="chip" onclick="runTermPreset('ps aux')">ps aux</span>
          <span class="chip" onclick="runTermPreset('pgrep -a sshd || echo sshd_stopped')">sshd</span>
          <span class="chip" onclick="runTermPreset('apt-get update')">apt update</span>
          <span class="chip" onclick="runTermPreset('opencode --version || echo not_installed')">OpenCode</span>
        </div>
        <pre id="termOut" class="term">DroidDeb remote shell ready.&#10;</pre>
        <div class="row-actions" style="margin-top:10px;">
          <input id="termCmd" class="wide" style="flex:1;font-family:ui-monospace,monospace;" placeholder="Command (e.g. apt-get install -y nginx, ls -la, git status)" onkeydown="termKeyDown(event)" />
          <button id="termRunBtn" class="btn" onclick="runTermCommand()">Run</button>
        </div>
      </div>
    </section>

    <!-- 3. SERVICES & DAEMONS -->
    <section id="tab-services" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Services</h1>
          <div class="page-sub">Core server services, custom background daemons, and 1-click provisioning</div>
        </div>
        <button class="btn sec" onclick="refreshAll()">Refresh</button>
      </div>

      <div id="fullServicesList" class="table-card"></div>

      <div class="sec-head"><span class="sec-title">Custom Background Daemons</span></div>
      <div class="card">
        <div class="row-actions" style="margin-bottom:12px;">
          <input id="daemonName" placeholder="Name (e.g. api)" style="width:170px;" />
          <input id="daemonCmd" placeholder="Command (e.g. python3 -m http.server 8080)" style="flex:1;min-width:240px;font-family:ui-monospace,monospace;" />
          <button class="btn" onclick="startCustomDaemon()">Start Daemon</button>
        </div>
        <div id="customDaemonsList" class="table-card" style="margin:0;"></div>
      </div>

      <div class="sec-head"><span class="sec-title">Container Provisioning</span></div>
      <div class="card">
        <div class="row-actions">
          <button class="btn" onclick="sendAction('install_coding')">Install Coding Stack + OpenCode</button>
          <button class="btn sec" onclick="sendAction('install_xfce4')">Install XFCE4 (Phone Display)</button>
          <button class="btn sec" onclick="sendAction('install_lxqt')">Install LXQt (Phone Display)</button>
          <button class="btn sec" onclick="sendAction('install_vscode')">Install VS Code</button>
          <button class="btn sec" onclick="sendAction('repair_ssh')">Repair SSH &amp; Permissions</button>
        </div>
      </div>
    </section>

    <!-- 3B. LOCAL AI -->
    <section id="tab-ai" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Local AI (Offline LLM)</h1>
          <div id="aiHwSummary" class="page-sub">Evaluating phone RAM, storage &amp; CPU...</div>
        </div>
        <div class="row-actions">
          <span id="aiStatusTag" class="tag">STOPPED</span>
          <button class="btn sec" onclick="sendAction('ai_stop')">Stop AI</button>
          <button class="btn sec" onclick="sendAction('clean_storage')">Clean Cache (8GB)</button>
        </div>
      </div>

      <div class="card">
        <div class="row-actions" style="justify-content:space-between;margin-bottom:10px;">
          <div style="font-size:13px;font-weight:500;">Offline Chat &amp; OpenAI-Compatible API <span id="aiEndpointChip" class="chip" style="margin-left:8px;"></span></div>
          <button class="btn ghost" onclick="document.getElementById('aiChatLog').textContent=''">Clear Chat</button>
        </div>
        <div id="aiBusyNote" style="display:none;font-size:12px;color:var(--warn);margin-bottom:8px;"></div>
        <div id="aiErrNote" style="display:none;font-size:12px;color:var(--err);margin-bottom:8px;"></div>
        <pre id="aiChatLog" class="term" style="height:240px;">Start any Recommended/Fits model below to chat 100% locally on your Android CPU (works across Unisoc, MediaTek, Snapdragon, Exynos).&#10;</pre>
        <div class="row-actions" style="margin-top:10px;">
          <input id="aiPrompt" class="wide" style="flex:1;" placeholder="Ask your local offline AI..." onkeydown="if(event.key==='Enter')sendAiPrompt()" />
          <button id="aiSendBtn" class="btn" onclick="sendAiPrompt()">Send</button>
        </div>
      </div>

      <div class="sec-head"><span class="sec-title">Compatible GGUF Models for This Device</span></div>
      <div id="aiModelsTable" class="table-card"></div>
    </section>

    <!-- 4. DEBIAN & FILES -->
    <section id="tab-debian" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Debian &amp; Files</h1>
          <div class="page-sub">Manage Debian 12/13 rootfs, execution mode, and edit container files remotely</div>
        </div>
        <span id="rootfsStatusPill" class="tag">CHECKING</span>
      </div>

      <div class="card">
        <div id="installProgressBox" style="display:none;margin-bottom:12px;">
          <div id="installStage" style="font-size:12px;color:var(--accent-hi);margin-bottom:5px;"></div>
          <div class="bar-track"><div id="installBar" class="bar-fill" style="width:0%"></div></div>
        </div>
        <div class="row-actions" style="margin-bottom:10px;">
          <button class="btn" onclick="sendAction('install_bookworm')">Install Debian 12</button>
          <button class="btn" onclick="sendAction('install_trixie')">Install Debian 13</button>
          <button class="btn sec" onclick="sendAction('suite_bookworm')">Use Debian 12</button>
          <button class="btn sec" onclick="sendAction('suite_trixie')">Use Debian 13</button>
          <button class="btn sec" onclick="sendAction('apply_compat')">Repair Compat</button>
          <button class="btn sec" onclick="sendAction('clean_storage')">Clean APT Cache (8GB)</button>
        </div>
        <div class="row-actions">
          <span style="font-size:12px;color:var(--muted);margin-right:4px;">Backend:</span>
          <button class="btn sec" onclick="sendAction('mode_auto')">Auto</button>
          <button class="btn sec" onclick="sendAction('mode_root')">Root</button>
          <button class="btn sec" onclick="sendAction('mode_nonroot')">Non-Root (PRoot)</button>
        </div>
      </div>

      <div id="compatGrid" class="table-card"></div>

      <div class="sec-head">
        <span class="sec-title">Container File Manager &amp; Editor</span>
        <div class="row-actions">
          <button class="btn ghost" onclick="loadFiles('/home/droiddeb')">/home/droiddeb</button>
          <button class="btn ghost" onclick="loadFiles('/root')">/root</button>
          <button class="btn ghost" onclick="loadFiles('/etc')">/etc</button>
        </div>
      </div>
      <div class="grid-2">
        <div class="card">
          <div class="row-actions" style="margin-bottom:10px;">
            <input id="fileDirInput" class="wide" style="flex:1;font-family:ui-monospace,monospace;" value="/home/droiddeb" onkeydown="if(event.key==='Enter')loadFiles(this.value)" />
            <button class="btn sec" onclick="goParentDir()">Up</button>
            <button class="btn" onclick="loadFiles(document.getElementById('fileDirInput').value)">Open</button>
          </div>
          <div id="fileList" class="table-card" style="max-height:380px;overflow:auto;margin:0;"></div>
        </div>
        <div class="card">
          <div class="row-actions" style="margin-bottom:10px;">
            <input id="editFilePath" class="wide" style="flex:1;font-family:ui-monospace,monospace;" placeholder="/etc/hosts or /home/droiddeb/app.py" />
            <button class="btn" onclick="saveRemoteFile()">Save</button>
          </div>
          <textarea id="editFileContent" class="wide editor" placeholder="Select a file on the left to inspect or edit, or enter a path above to create one."></textarea>
        </div>
      </div>
    </section>

    <!-- 5. NETWORK & USB -->
    <section id="tab-network" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Network &amp; USB</h1>
          <div class="page-sub">Wi-Fi LAN, Tailscale Mesh VPN, USB OTG &amp; Tethering, Bluetooth peripherals</div>
        </div>
        <button class="btn sec" onclick="refreshAll()">Scan</button>
      </div>
      <div id="netHardwareCards" class="table-card"></div>
      <div class="card">
        <div style="font-weight:500;font-size:13.5px;margin-bottom:4px;">Container Tailscale (Userspace VPN)</div>
        <div class="page-sub" style="margin:0 0 12px;">Optional Auth Key to join your Tailnet automatically from inside Debian</div>
        <div class="row-actions">
          <input id="tsAuthKey" type="password" placeholder="Optional tskey-auth-..." style="flex:1;min-width:240px;" />
          <button class="btn" onclick="startContainerTailscale()">Start Container Tailscale</button>
        </div>
      </div>
    </section>

    <!-- 6. SETTINGS & LOGS -->
    <section id="tab-settings" class="tab-view">
      <div class="page-head">
        <div>
          <h1 class="page-title">Settings &amp; Logs</h1>
          <div class="page-sub">Full remote device configuration, Doctor diagnostics, and live logs</div>
        </div>
        <div class="row-actions">
          <button class="btn" onclick="saveAllSettings()">Save Settings</button>
          <button class="btn sec" onclick="sendAction('doctor_run')">Run Doctor</button>
          <button class="btn sec" onclick="sendAction('clear_logs')">Clear Logs</button>
        </div>
      </div>

      <div class="grid-2">
        <div class="card">
          <div class="sec-title" style="margin-bottom:12px;">Container &amp; SSH</div>
          <div class="field-group"><label>Execution Mode</label>
            <select id="setMode" class="wide"><option value="auto">Auto</option><option value="root">Root (unshare+chroot)</option><option value="nonroot">Non-Root (PRoot)</option></select>
          </div>
          <div class="field-group"><label>Active Debian Suite</label>
            <select id="setSuite" class="wide"><option value="bookworm">Debian 12 (Bookworm)</option><option value="trixie">Debian 13 (Trixie)</option></select>
          </div>
          <div class="field-group"><label>Root SSH Port</label><input id="setRootSshPort" type="number" class="wide"/></div>
          <div class="field-group"><label>Non-Root SSH Port</label><input id="setNonRootSshPort" type="number" class="wide"/></div>
          <div class="field-group"><label>SSH Password (root &amp; droiddeb)</label><input id="setSshPass" type="password" class="wide" placeholder="Leave blank to keep current"/></div>
          <div class="field-group"><label>Root SSH Login</label>
            <select id="setRootLogin" class="wide"><option value="true">Enabled</option><option value="false">Disabled</option></select>
          </div>
        </div>
        <div class="card">
          <div class="sec-title" style="margin-bottom:12px;">Web Console, Power &amp; Phone Desktop</div>
          <div class="field-group"><label>Web Dashboard Port</label><input id="setWebPort" type="number" class="wide"/></div>
          <div class="field-group"><label>Web Password (min 4 chars)</label><input id="setWebPass" type="password" class="wide" placeholder="Leave blank to keep current"/></div>
          <div class="field-group"><label>Auto-Start on Launch &amp; Boot</label>
            <select id="setAutoStart" class="wide"><option value="true">Enabled</option><option value="false">Disabled</option></select>
          </div>
          <div class="field-group"><label>Android WakeLock</label>
            <select id="setWakeLock" class="wide"><option value="true">Enabled</option><option value="false">Disabled</option></select>
          </div>
          <div class="field-group"><label>Phone Desktop Environment</label>
            <select id="setDe" class="wide"><option value="xfce4">XFCE4</option><option value="lxqt">LXQt</option></select>
          </div>
          <div class="field-group"><label>Phone Display Engine</label>
            <select id="setTermuxX11" class="wide"><option value="false">Built-in Fullscreen Display (Recommended)</option><option value="true">External Termux:X11 Socket</option></select>
          </div>
          <div class="field-group"><label>PulseAudio Server</label><input id="setPulse" class="wide"/></div>
        </div>
      </div>

      <div class="sec-head"><span class="sec-title">Doctor Diagnostics</span></div>
      <div id="doctorList" class="table-card"></div>

      <div class="sec-head"><span class="sec-title">Live Logs</span></div>
      <div class="card">
        <pre id="logsDump" class="term" style="height:300px;">Loading...</pre>
      </div>
    </section>
  </main>
</div>

<div id="toast" class="toast"></div>

<script>
let activeToken = localStorage.getItem('droiddeb_token') || sessionStorage.getItem('droiddeb_token') || '';
const hist = { cpu: [], temp: [], net: [], bat: [], mem: [], sto: [] };
const MAX_HIST = 24;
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
  window._toastT = setTimeout(() => { t.style.display = 'none'; }, 3000);
}

function copyText(txt) {
  navigator.clipboard?.writeText(txt);
  showToast('Copied ' + txt);
}

function escHtml(s) {
  return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
}

function switchTab(id, btn) {
  document.querySelectorAll('.tab-view').forEach(el => el.classList.remove('active'));
  document.getElementById('tab-' + id)?.classList.add('active');
  document.querySelectorAll('.sidebar .nav-btn').forEach(b => {
    b.classList.toggle('active', b === btn || b.dataset.tab === id);
  });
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
    msg.textContent = 'Sign in failed: ' + e.message;
  }
}

function pushHist(key, val) {
  const arr = hist[key];
  const v = Number.isFinite(val) ? val : 0;
  if (arr.length === 0) arr.push(v, v);
  else arr.push(v);
  while (arr.length > MAX_HIST) arr.shift();
  return arr;
}

function renderSparkline(svgId, series, stroke, fillRgb) {
  const svg = document.getElementById(svgId);
  if (!svg || !series.length) return;
  const w = 240, h = 42, pad = 4;
  const minV = Math.min(...series);
  const maxV = Math.max(...series);
  const span = maxV - minV;
  const usable = h - pad * 2;
  const coords = series.map((v, i) => {
    const x = (i / Math.max(1, series.length - 1)) * w;
    const norm = span > 0.001 ? ((v - minV) / span) * 0.76 + 0.14 : 0.5;
    const y = h - pad - norm * usable;
    return [x, y];
  });
  let d = 'M ' + coords[0][0].toFixed(1) + ',' + coords[0][1].toFixed(1);
  for (let i = 1; i < coords.length; i++) {
    const [px, py] = coords[i - 1], [cx, cy] = coords[i];
    const mx = ((px + cx) / 2).toFixed(1);
    d += ' C ' + mx + ',' + py.toFixed(1) + ' ' + mx + ',' + cy.toFixed(1) + ' ' + cx.toFixed(1) + ',' + cy.toFixed(1);
  }
  const area = d + ' L ' + w + ',' + h + ' L 0,' + h + ' Z';
  const last = coords[coords.length - 1];
  const gid = 'g_' + svgId;
  svg.innerHTML =
    '<defs><linearGradient id="' + gid + '" x1="0" y1="0" x2="0" y2="1">' +
    '<stop offset="0%" stop-color="rgba(' + fillRgb + ',0.28)"/>' +
    '<stop offset="100%" stop-color="rgba(' + fillRgb + ',0.0)"/></linearGradient></defs>' +
    '<path d="' + area + '" fill="url(#' + gid + ')"/>' +
    '<path d="' + d + '" fill="none" stroke="' + stroke + '" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>' +
    '<circle cx="' + last[0].toFixed(1) + '" cy="' + last[1].toFixed(1) + '" r="2.8" fill="' + stroke + '"/>';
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
        ? '<button class="btn sec" onclick="sendAction(\'gui_stop\')">Stop GUI</button>'
        : '<button class="btn sec" onclick="sendAction(\'gui_start_xfce4\')">XFCE4</button><button class="btn sec" onclick="sendAction(\'gui_start_lxqt\')">LXQt</button>';
    }
    rows.push(
      '<div class="table-row"><div class="row-meta"><span class="dot ' + cls + '"></span><div><div class="row-title">' + escHtml(svc.name) + '</div><div class="row-sub">' + escHtml(svc.description) + (svc.detail ? ' · ' + escHtml(svc.detail) : '') + '</div></div></div>' +
      '<div class="row-actions"><span class="tag ' + cls + '">' + svc.health + '</span>' + btns + '</div></div>'
    );
  });
  const suOn = st.backend === 'root';
  rows.push(
    '<div class="table-row"><div class="row-meta"><span class="dot ' + (suOn ? 'ok' : 'warn') + '"></span><div><div class="row-title">Superuser Backend</div><div class="row-sub">Switch between Root (unshare+chroot) and Non-Root (PRoot)</div></div></div>' +
    '<div class="row-actions"><span class="tag ' + (suOn ? 'ok' : 'warn') + '">' + (suOn ? 'Root' : 'Non-Root') + '</span>' +
    (suOn ? '<button class="btn sec" onclick="sendAction(\'mode_nonroot\')">Non-Root</button>' : '<button class="btn" onclick="sendAction(\'mode_root\')">Enable Root</button>') +
    '</div></div>'
  );
  const wlCls = st.wakeLockHeld ? 'ok' : 'warn';
  rows.push(
    '<div class="table-row"><div class="row-meta"><span class="dot ' + wlCls + '"></span><div><div class="row-title">Power &amp; Boot Policy</div><div class="row-sub">WakeLock &amp; automatic server startup on phone reboot</div></div></div>' +
    '<div class="row-actions"><span class="tag ' + wlCls + '">' + (st.wakeLockEnabled ? 'WL On' : 'WL Off') + '</span>' +
    (st.wakeLockEnabled ? '<button class="btn sec" onclick="sendAction(\'wakelock_off\')">WL Off</button>' : '<button class="btn sec" onclick="sendAction(\'wakelock_on\')">WL On</button>') +
    (st.autoStartOnBoot ? '<button class="btn sec" onclick="sendAction(\'autostart_off\')">Boot Off</button>' : '<button class="btn" onclick="sendAction(\'autostart_on\')">Boot On</button>') +
    '</div></div>'
  );
  host.innerHTML = rows.join('');
}

function renderStatus(st) {
  document.getElementById('ovDeviceSub').textContent = st.deviceModel + ' · ' + st.androidVersion + ' · ' + st.uptime;
  document.getElementById('ovBackendPill').textContent = st.backend.toUpperCase() + ' · Debian ' + (st.suite === 'trixie' ? '13' : '12');

  const runningCount = (st.services || []).filter(s => s.health === 'RUNNING').length;
  const totalCount = (st.services || []).length;
  document.getElementById('ovBannerDot').className = 'dot ' + (st.rootfs?.installed && runningCount > 0 ? 'ok' : 'warn');
  document.getElementById('ovBannerTitle').textContent = st.statusBanner || (runningCount + ' of ' + totalCount + ' services running');
  document.getElementById('ovBannerSub').textContent = runningCount + '/' + totalCount + ' running · ' + st.uptime;

  const cpu = Number(st.cpuLoadPercent || 0);
  document.getElementById('mCpu').textContent = cpu.toFixed(0);
  document.getElementById('mCpuSub').textContent = st.cpuCores + ' cores · ' + st.primaryAbi;
  renderSparkline('sparkCpu', pushHist('cpu', cpu), '#E11D48', '225,29,72');

  const temp = st.temperatureCelsius !== null ? Number(st.temperatureCelsius) : null;
  document.getElementById('mTemp').textContent = temp !== null ? temp.toFixed(1) : 'N/A';
  const tempStroke = temp !== null && temp > 50 ? '#EF4444' : (temp !== null && temp > 42 ? '#EAB308' : '#22C55E');
  const tempRgb = temp !== null && temp > 50 ? '239,68,68' : (temp !== null && temp > 42 ? '234,179,8' : '34,197,94');
  renderSparkline('sparkTemp', pushHist('temp', temp ?? 0), tempStroke, tempRgb);
  document.getElementById('mTempSub').textContent = 'CPU' + (st.batteryTempCelsius ? ' · battery ' + Number(st.batteryTempCelsius).toFixed(1) + ' °C' : '') + (temp > 45 ? ' · warm' : ' · normal');

  const down = Number(st.netDownKbPerSec || 0);
  const up = Number(st.netUpKbPerSec || 0);
  document.getElementById('mNetDown').textContent = '↓ ' + down.toFixed(0);
  document.getElementById('mNetSub').textContent = '↑ ' + up.toFixed(0) + ' KB/s upload';
  renderSparkline('sparkNet', pushHist('net', down), '#22C55E', '34,197,94');

  const bat = Number(st.batteryPercent || 0);
  document.getElementById('mBat').textContent = bat;
  const batStroke = bat < 20 ? '#EF4444' : (bat < 40 ? '#EAB308' : '#22C55E');
  const batRgb = bat < 20 ? '239,68,68' : (bat < 40 ? '234,179,8' : '34,197,94');
  renderSparkline('sparkBat', pushHist('bat', bat), batStroke, batRgb);
  document.getElementById('mBatSub').textContent = st.batteryStatus || 'On battery';

  const memUsedGb = (st.memoryUsedMb / 1024), memTotalGb = (st.memoryTotalMb / 1024);
  document.getElementById('mMem').textContent = memUsedGb.toFixed(1);
  document.getElementById('mMemTotal').textContent = '/ ' + memTotalGb.toFixed(1) + ' GB';
  renderSparkline('sparkMem', pushHist('mem', memUsedGb), '#38BDF8', '56,189,248');
  document.getElementById('mMemSub').textContent = Math.max(0, memTotalGb - memUsedGb).toFixed(1) + ' GB free';

  const stoUsed = Number(st.storageUsedGb || 0), stoTotal = Number(st.storageTotalGb || 0);
  document.getElementById('mSto').textContent = stoUsed.toFixed(1);
  document.getElementById('mStoTotal').textContent = '/ ' + stoTotal.toFixed(1) + ' GB';
  renderSparkline('sparkSto', pushHist('sto', stoUsed), '#A855F7', '168,85,247');
  document.getElementById('mStoSub').textContent = Math.max(0, stoTotal - stoUsed).toFixed(1) + ' GB free';

  const chips = [
    '<span class="chip" onclick="copyText(\'' + escHtml(st.localIp) + '\')">' + escHtml(st.localIp) + '</span>',
    '<span class="chip" onclick="copyText(\'' + escHtml(st.hostname) + '\')">' + escHtml(st.hostname) + '</span>'
  ];
  if (st.tailscaleIp) chips.push('<span class="chip" onclick="copyText(\'' + escHtml(st.tailscaleIp) + '\')">' + escHtml(st.tailscaleIp) + '</span>');
  if (st.usbTetheringIp) chips.push('<span class="chip" onclick="copyText(\'' + escHtml(st.usbTetheringIp) + '\')">' + escHtml(st.usbTetheringIp) + '</span>');
  chips.push('<span>Console :' + st.webControlPort + ' · SSH :' + st.sshPort + '</span>');
  document.getElementById('reachBar').innerHTML = chips.join('');

  document.getElementById('ovServicesHeader').textContent = 'Services · ' + runningCount + ' of ' + totalCount + ' running';
  renderServicesInto('ovServicesList', st);
  renderServicesInto('fullServicesList', st);

  const daemons = st.customDaemons || [];
  document.getElementById('customDaemonsList').innerHTML = daemons.length === 0
    ? '<div class="table-row"><div class="row-sub">No custom daemons running. Start one above (Python, Node, Nginx, etc.).</div></div>'
    : daemons.map(d => {
        const cls = d.running ? 'ok' : 'err';
        return '<div class="table-row"><div class="row-meta"><span class="dot ' + cls + '"></span><div><div class="row-title">' + escHtml(d.name) + (d.pid ? ' · PID ' + d.pid : '') + '</div><div class="row-sub" style="font-family:monospace;">' + escHtml(d.command) + '</div></div></div>' +
          '<div class="row-actions"><span class="tag ' + cls + '">' + (d.running ? 'Running' : 'Stopped') + '</span><button class="btn sec" onclick="sendAction(\'daemon_stop:' + escHtml(d.name) + '\')">Stop</button></div></div>';
      }).join('');

  const rf = st.rootfs || {};
  const pill = document.getElementById('rootfsStatusPill');
  pill.className = 'tag ' + (rf.installed ? 'ok' : 'warn');
  pill.textContent = (rf.installed ? 'Installed · ' : 'Missing · ') + 'Debian ' + (rf.suite === 'trixie' ? '13' : '12');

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
    ['aid_inet (GID 3003)', rf.hasAidInet],
    ['aid_net_raw (GID 3004)', rf.hasAidNetRaw],
    ['APT::Sandbox::User "root";', rf.hasAptSandboxFix],
    ['/etc/resolv.conf', rf.hasResolvConf],
    ['Non-root user (' + st.containerUser + ')', rf.hasDefaultUser]
  ];
  document.getElementById('compatGrid').innerHTML = compatItems.map(([k, ok]) =>
    '<div class="table-row"><div class="row-title">' + escHtml(k) + '</div><span class="tag ' + (ok ? 'ok' : 'warn') + '">' + (ok ? 'OK' : 'Missing') + '</span></div>'
  ).join('');

  const usbDevs = (st.usbDevices || []).map(d => d.name + ' (' + (d.granted ? 'granted' : 'pending') + ')').join(', ') || 'None';
  const netItems = [
    ['Wi-Fi LAN', st.wifiConnected ? 'Connected' : 'Off', st.wifiConnected ? 'ok' : 'err', st.wifiIp || 'Not connected'],
    ['Tailscale VPN', st.tailscaleConnected ? 'Connected' : 'Off', st.tailscaleConnected ? 'ok' : 'warn', st.tailscaleIp || 'Not connected'],
    ['USB OTG / Host', st.usbHostSupported ? 'Supported' : 'N/A', st.usbHostSupported ? 'ok' : 'warn', 'Tether: ' + (st.usbTetheringIp || 'Off') + ' · Devices: ' + usbDevs],
    ['Bluetooth', st.bluetoothEnabled ? 'On' : 'Off', st.bluetoothEnabled ? 'ok' : 'warn', st.pairedBluetoothCount + ' paired']
  ];
  document.getElementById('netHardwareCards').innerHTML = netItems.map(([name, badge, cls, desc]) =>
    '<div class="table-row"><div class="row-meta"><span class="dot ' + cls + '"></span><div><div class="row-title">' + escHtml(name) + '</div><div class="row-sub">' + escHtml(desc) + '</div></div></div><span class="tag ' + cls + '">' + badge + '</span></div>'
  ).join('');

  // Local AI tab
  document.getElementById('aiHwSummary').textContent = st.localAiHwSummary || '';
  const aiTag = document.getElementById('aiStatusTag');
  aiTag.className = 'tag ' + (st.localAiRunning ? 'ok' : '');
  aiTag.textContent = st.localAiRunning ? ('RUNNING · ' + (st.localAiModelId || 'local')) : 'STOPPED';
  const aiApiUrl = 'http://' + st.localIp + ':' + (st.localAiPort || 8081) + '/v1';
  const epChip = document.getElementById('aiEndpointChip');
  epChip.textContent = aiApiUrl;
  epChip.onclick = () => copyText(aiApiUrl);

  const aiBusy = document.getElementById('aiBusyNote');
  if (st.localAiBusyText) { aiBusy.style.display = 'block'; aiBusy.textContent = st.localAiBusyText; } else { aiBusy.style.display = 'none'; }
  const aiErr = document.getElementById('aiErrNote');
  if (st.localAiError) { aiErr.style.display = 'block'; aiErr.textContent = st.localAiError; } else { aiErr.style.display = 'none'; }

  document.getElementById('aiModelsTable').innerHTML = (st.aiModels || []).map(m => {
    const cls = m.tier === 'RECOMMENDED' ? 'ok' : (m.tier === 'SUPPORTED' ? 'warn' : 'err');
    const active = st.localAiRunning && st.localAiModelId === m.id;
    const btn = active
      ? '<button class="btn sec" onclick="sendAction(\'ai_stop\')">Stop</button>'
      : '<button class="btn' + (m.tier === 'TOO_HEAVY' ? ' sec' : '') + '" onclick="sendAction(\'ai_start:' + escHtml(m.id) + '\')">Run</button>';
    return '<div class="table-row"><div class="row-meta"><span class="dot ' + cls + '"></span><div>' +
      '<div class="row-title">' + escHtml(m.name) + ' <span style="color:var(--muted);font-weight:400;font-size:12px;">' + escHtml(m.params) + ' · ~' + m.sizeMb + ' MB · ' + escHtml(m.category) + '</span></div>' +
      '<div class="row-sub">' + escHtml(m.reason) + ' — ' + escHtml(m.summary) + '</div></div></div>' +
      '<div class="row-actions"><span class="tag ' + cls + '">' + escHtml(m.tierLabel) + '</span>' + btn + '</div></div>';
  }).join('');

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
    document.getElementById('setTermuxX11').value = String(!!st.desktopUseTermuxX11);
    document.getElementById('setPulse').value = st.pulseServer || '127.0.0.1:4713';
  }
}

async function sendAiPrompt() {
  const input = document.getElementById('aiPrompt');
  const log = document.getElementById('aiChatLog');
  const btn = document.getElementById('aiSendBtn');
  const prompt = input.value.trim();
  if (!prompt) return;
  input.value = '';
  log.textContent += '\nYou: ' + prompt + '\n';
  log.scrollTop = log.scrollHeight;
  btn.disabled = true;
  try {
    const r = await api('/api/ai/chat', { method: 'POST', body: JSON.stringify({ prompt }) });
    log.textContent += 'AI: ' + (r.reply || '(empty)') + '\n';
  } catch (e) {
    log.textContent += '[error] ' + e.message + '\n';
  }
  btn.disabled = false;
  log.scrollTop = log.scrollHeight;
  input.focus();
}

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

async function loadFiles(dirPath) {
  currentDir = dirPath || '/';
  document.getElementById('fileDirInput').value = currentDir;
  const list = document.getElementById('fileList');
  list.innerHTML = '<div class="table-row"><div class="row-sub">Loading...</div></div>';
  try {
    const data = await api('/api/files?path=' + encodeURIComponent(currentDir));
    if (data.error) { list.innerHTML = '<div class="table-row"><div style="color:var(--err);font-size:12px;">' + escHtml(data.error) + '</div></div>'; return; }
    list.innerHTML = (data.entries || []).map(e => {
      const prefix = e.isDir ? '[dir] ' : '';
      const click = e.isDir
        ? 'loadFiles(' + JSON.stringify(e.path) + ')'
        : 'openRemoteFile(' + JSON.stringify(e.path) + ')';
      return '<div class="table-row" style="cursor:pointer;padding:9px 12px;" onclick=' + JSON.stringify(click) + '>' +
        '<div><div class="row-title" style="font-family:ui-monospace,monospace;font-size:12.5px;">' + prefix + escHtml(e.name) + '</div><div class="row-sub">' + escHtml(e.mode) + (e.isDir ? '' : ' · ' + e.sizeBytes + ' B') + '</div></div></div>';
    }).join('') || '<div class="table-row"><div class="row-sub">(empty directory)</div></div>';
  } catch (e) {
    list.innerHTML = '<div class="table-row"><div style="color:var(--err);font-size:12px;">' + escHtml(e.message) + '</div></div>';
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

async function startContainerTailscale() {
  const key = document.getElementById('tsAuthKey').value.trim();
  await sendAction('tailscale_container_up:' + key);
  document.getElementById('tsAuthKey').value = '';
}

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
    desktopUseTermuxX11: document.getElementById('setTermuxX11').value === 'true',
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
    return '<div class="table-row"><div class="row-meta"><span class="dot ' + cls + '"></span><div><div class="row-title">' + escHtml(c.title) + '</div><div class="row-sub">' + escHtml(c.value) + '</div></div></div><span class="tag ' + cls + '">' + c.severity + '</span></div>';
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
