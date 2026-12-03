package dev.utap.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Lightweight zero-dependency local HTTP server for inspecting captured mobile traffic
 * on a desktop browser (over LAN Wi-Fi or `adb forward`) with per-session token protection.
 */
class WebInspectorServer(
    private val statusProvider: () -> JSONObject,
    private val packetsProvider: () -> List<Packet>,
    private val onClear: () -> Unit,
    private val onExportJson: (List<Packet>) -> String,
    private val bindAddress: String = "0.0.0.0",
    private val onReplay: (suspend (ReplayRequest, ReplayOptions) -> ReplayResult)? = null,
) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var executor: ExecutorService? = null
    @Volatile var port: Int = 0; private set
    @Volatile var token: String = ""; private set
    val running: Boolean get() = server?.let { !it.isClosed } == true

    fun start(preferredPort: Int = 8899): Pair<Int, String> {
        if (running) return port to token
        val sock = runCatching { ServerSocket(preferredPort, 32, java.net.InetAddress.getByName(bindAddress)) }
            .getOrElse { ServerSocket(0, 32, java.net.InetAddress.getByName(bindAddress)) }
        sock.reuseAddress = true
        val tok = generateToken()
        val pool = Executors.newCachedThreadPool()
        server = sock
        port = sock.localPort
        token = tok
        executor = pool
        acceptThread = Thread({
            while (!sock.isClosed) {
                val client = try { sock.accept() } catch (_: Exception) { break }
                pool.execute { handleClient(client) }
            }
        }, "uTap-WebInspector").apply { isDaemon = true; start() }
        return port to tok
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        runCatching { executor?.shutdownNow() }
        executor = null
        acceptThread = null
        port = 0
        token = ""
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()
            val req = readHttpRequest(input) ?: return
            val query = parseQuery(req.query)
            val providedToken = req.headers["x-utap-token"] ?: query["token"].orEmpty()

            if (req.method == "OPTIONS") {
                writeResponse(output, 204, "No Content", "text/plain", byteArrayOf())
                return
            }
            if (req.path == "/health") {
                writeJson(output, 200, JSONObject().put("ok", true).put("app", "uTap").toString())
                return
            }
            if (providedToken.isEmpty() || providedToken != token) {
                if (req.path == "/" || req.path == "/index.html") {
                    writeResponse(output, 401, "Unauthorized", "text/html; charset=utf-8", LOGIN_HTML.toByteArray(Charsets.UTF_8))
                } else {
                    writeJson(output, 401, JSONObject().put("error", "无效或缺失访问口令 (token)").toString())
                }
                return
            }

            when {
                req.path == "/" || req.path == "/index.html" -> {
                    val html = INSPECTOR_HTML.replace("__UTAP_TOKEN__", token)
                    writeResponse(output, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                }
                req.path == "/api/status" -> {
                    writeJson(output, 200, statusProvider().toString())
                }
                req.path == "/api/packets" -> {
                    val limit = query["limit"]?.toIntOrNull()?.coerceIn(1, 2000) ?: 500
                    val all = packetsProvider()
                    val filtered = filterPackets(all, query).take(limit)
                    val arr = JSONArray()
                    filtered.forEach { p ->
                        arr.put(JSONObject().apply {
                            put("id", p.id)
                            put("idText", p.id.toString())
                            put("timestamp", p.timestamp)
                            put("app", p.app)
                            put("packageName", p.packageName)
                            put("host", p.host)
                            put("path", p.path)
                            put("method", p.method)
                            put("status", p.status ?: JSONObject.NULL)
                            put("protocol", p.protocol)
                            put("bytes", p.bytes)
                            put("durationMs", p.durationMs ?: JSONObject.NULL)
                            put("direction", p.direction)
                            put("truncated", p.truncated)
                            put("decodingNote", p.decodingNote)
                            put("streamId", p.streamId ?: JSONObject.NULL)
                            put("kind", RequestFilter.responseKind(p)?.label ?: RequestFilter.requestKind(p)?.label ?: "")
                        })
                    }
                    writeJson(output, 200, JSONObject().put("total", all.size).put("packets", arr).toString())
                }
                req.path == "/api/packet" -> {
                    val id = query["id"]?.toLongOrNull()
                    val p = if (id == null) null else packetsProvider().firstOrNull { it.id == id }
                    if (p == null) {
                        writeJson(output, 404, JSONObject().put("error", "未找到对应报文").toString())
                    } else {
                        val reqBytes = runCatching { Base64.getDecoder().decode(p.requestBodyBase64) }.getOrDefault(byteArrayOf())
                        val respBytes = runCatching { Base64.getDecoder().decode(p.responseBodyBase64) }.getOrDefault(byteArrayOf())
                        val reqPrep = if (reqBytes.isNotEmpty()) BodyPreview.prepare(reqBytes, p.requestHeaders) else null
                        val respPrep = if (respBytes.isNotEmpty()) BodyPreview.prepare(respBytes, p.responseHeaders) else null
                        val reqFormatted = if (reqPrep == null) "" else runCatching { BodyPreview.format(reqPrep, p.requestHeaders, reqPrep.kind) }.getOrDefault(reqPrep.text)
                        val respFormatted = if (respPrep == null) "" else runCatching { BodyPreview.format(respPrep, p.responseHeaders, respPrep.kind) }.getOrDefault(respPrep.text)
                        val obj = JSONObject().apply {
                            put("id", p.id)
                            put("idText", p.id.toString())
                            put("timestamp", p.timestamp)
                            put("app", p.app)
                            put("packageName", p.packageName)
                            put("uid", p.uid ?: JSONObject.NULL)
                            put("pid", p.pid)
                            put("threadName", p.threadName)
                            put("host", p.host)
                            put("path", p.path)
                            put("url", PacketActions.url(p))
                            put("method", p.method)
                            put("status", p.status ?: JSONObject.NULL)
                            put("protocol", p.protocol)
                            put("bytes", p.bytes)
                            put("durationMs", p.durationMs ?: JSONObject.NULL)
                            put("connectionId", p.connectionId)
                            put("streamId", p.streamId ?: JSONObject.NULL)
                            put("requestComplete", p.requestComplete)
                            put("responseComplete", p.responseComplete)
                            put("truncated", p.truncated)
                            put("decodingNote", p.decodingNote)
                            put("requestHeaders", p.requestHeaders)
                            put("responseHeaders", p.responseHeaders)
                            put("requestBody", reqFormatted)
                            put("responseBody", respFormatted)
                            put("requestKind", reqPrep?.kind?.label ?: "")
                            put("responseKind", respPrep?.kind?.label ?: "")
                            put("requestMime", reqPrep?.mime ?: "")
                            put("responseMime", respPrep?.mime ?: "")
                            put("requestSize", reqBytes.size)
                            put("responseSize", respBytes.size)
                            val code = JSONObject()
                            for ((key, language) in codeLanguages) {
                                try {
                                    code.put(key, CodeGenerator.generate(p, language))
                                } catch (e: IllegalArgumentException) {
                                    // A malformed imported body must not hide the packet detail.
                                    code.put(key, JSONObject.NULL)
                                    put("codeError", e.message ?: "无法生成代码")
                                }
                            }
                            put("code", code)
                            put("curl", code.get("curl"))
                            put("cookies", cookiesJson(p))
                            put("webSocketMessages", JSONArray().apply {
                                p.webSocketMessages.forEach { msg ->
                                    put(JSONObject().apply {
                                        put("timestamp", msg.timestamp)
                                        put("outgoing", msg.outgoing)
                                        put("opcode", msg.opcode)
                                        put("opcodeName", msg.opcodeName)
                                        put("textPreview", msg.textPreview)
                                        put("byteCount", msg.byteCount)
                                        put("truncated", msg.truncated)
                                    })
                                }
                            })
                        }
                        writeJson(output, 200, obj.toString())
                    }
                }
                req.path == "/api/har" -> {
                    val har = HarExporter.export(filterPackets(packetsProvider(), query))
                    writeResponse(
                        output, 200, "OK", "application/json; charset=utf-8",
                        har.toByteArray(Charsets.UTF_8),
                        mapOf("Content-Disposition" to "attachment; filename=\"utap-${System.currentTimeMillis()}.har\"")
                    )
                }
                req.path == "/api/json" -> {
                    val body = onExportJson(filterPackets(packetsProvider(), query))
                    writeResponse(
                        output, 200, "OK", "application/json; charset=utf-8",
                        body.toByteArray(Charsets.UTF_8),
                        mapOf("Content-Disposition" to "attachment; filename=\"utap-${System.currentTimeMillis()}.json\"")
                    )
                }
                req.path == "/api/replay" && req.method == "POST" -> replay(req, input, output)
                req.path == "/api/clear" && req.method == "POST" -> {
                    onClear()
                    writeJson(output, 200, JSONObject().put("ok", true).toString())
                }
                else -> writeJson(output, 404, JSONObject().put("error", "Not Found").toString())
            }
        }
    }

    private fun filterPackets(all: List<Packet>, query: Map<String, String>): List<Packet> {
        val keyword = query["q"].orEmpty().trim()
        val host = query["host"].orEmpty().trim()
        val method = query["method"].orEmpty().trim()
        val status = query["status"].orEmpty().trim().lowercase()
        val issues = query["issues"] == "1" || query["issues"].equals("true", true)
        return all.filter { p ->
            (host.isEmpty() || host.equals(p.host, true)) &&
                (method.isEmpty() || method.equals(p.method, true)) &&
                (status.isEmpty() || status == p.status?.toString() ||
                    (p.status != null && p.status in 200..599 && status == "${p.status / 100}xx")) &&
                (!issues || RequestFilter.hasIssue(p)) &&
                (keyword.isEmpty() || "${p.host} ${p.path} ${p.method} ${p.app} ${p.status ?: ""}".contains(keyword, true))
        }
    }

    private fun cookiesJson(packet: Packet): JSONObject {
        val cookies = CookieParser.parse(packet)
        val requests = JSONArray()
        for (c in cookies.request) requests.put(JSONObject().put("name", c.name).put("value", c.value))
        val responses = JSONArray()
        for (c in cookies.response) responses.put(JSONObject()
            .put("name", c.name).put("value", c.value).put("domain", c.domain)
            .put("path", c.path).put("maxAge", c.maxAge).put("expires", c.expires)
            .put("sameSite", c.sameSite).put("httpOnly", c.httpOnly).put("secure", c.secure))
        return JSONObject().put("request", requests).put("response", responses)
    }

    private fun replay(req: HttpRequest, input: BufferedInputStream, output: OutputStream) {
        fun fail(status: Int, message: String) = writeJson(output, status, JSONObject().put("error", message).toString())
        val length = req.headers["content-length"]?.toLongOrNull()
        if ("transfer-encoding" in req.headers || length == null || length <= 0) {
            return fail(400, "Expected a JSON body with Content-Length")
        }
        if (length > 512 * 1024) return fail(413, "Replay body exceeds 512 KiB")
        val request = try {
            val bytes = ByteArray(length.toInt())
            java.io.DataInputStream(input).readFully(bytes)
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            if (json.has("id")) {
                val id = json.get("id").toString().toLongOrNull() ?: return fail(400, "Invalid packet id")
                val packet = packetsProvider().firstOrNull { it.id == id } ?: return fail(404, "Packet not found")
                PacketReplay.fromPacket(packet)
            } else {
                ReplayRequest(json.getString("method"), json.getString("url"),
                    json.optString("headersText"), json.optString("bodyText"))
            }
        } catch (e: Exception) {
            return fail(400, e.message ?: "Invalid replay request")
        }
        val result = try {
            runBlocking {
                val options = ReplayOptions()
                onReplay?.invoke(request, options) ?: PacketReplay.execute(request, options)
            }
        } catch (e: Exception) {
            return fail(500, e.message ?: "Replay failed")
        }
        writeJson(output, 200, JSONObject().apply {
            put("statusCode", result.statusCode)
            put("statusMessage", result.statusMessage)
            put("protocol", result.protocol)
            put("durationMs", result.durationMs)
            put("headersText", result.headersText)
            put("bodyPreview", result.bodyPreview)
            put("finalUrl", result.finalUrl)
            put("error", result.error)
            put("truncated", result.truncated)
        }.toString())
    }

    private data class HttpRequest(val method: String, val path: String, val query: String, val headers: Map<String, String>)

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (buf.size() < 32768) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        if (matched != 4) return null
        val text = buf.toString("ISO-8859-1")
        val lines = text.split("\r\n")
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size < 2) return null
        val method = first[0].uppercase()
        val rawTarget = first[1]
        val path = rawTarget.substringBefore('?')
        val query = rawTarget.substringAfter('?', "")
        val headers = linkedMapOf<String, String>()
        lines.drop(1).forEach { line ->
            val sep = line.indexOf(':')
            if (sep > 0) headers[line.substring(0, sep).trim().lowercase()] = line.substring(sep + 1).trim()
        }
        return HttpRequest(method, path, query, headers)
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { part ->
            if (part.isBlank()) return@mapNotNull null
            val k = runCatching { URLDecoder.decode(part.substringBefore('='), "UTF-8") }.getOrDefault(part.substringBefore('='))
            val v = runCatching { URLDecoder.decode(part.substringAfter('=', ""), "UTF-8") }.getOrDefault(part.substringAfter('=', ""))
            k to v
        }.toMap()
    }

    private fun writeJson(out: OutputStream, status: Int, json: String) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Internal Server Error"
        }
        writeResponse(out, status, reason, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
    }

    private fun writeResponse(
        out: OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        extraHeaders.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    companion object {
        private val codeLanguages = mapOf(
            "curl" to CodeLanguage.CURL, "python" to CodeLanguage.PYTHON,
            "fetch" to CodeLanguage.JAVASCRIPT, "okhttp" to CodeLanguage.KOTLIN_OKHTTP, "raw" to CodeLanguage.RAW_HTTP,
        )
        private val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val rng = SecureRandom()

        fun generateToken(): String = buildString(6) {
            repeat(6) { append(alphabet[rng.nextInt(alphabet.length)]) }
        }

        fun localIpv4Addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { iface ->
                    iface.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                        .map { iface.name to (it.hostAddress ?: "") }
                }
                .filter { it.second.isNotBlank() }
                .sortedWith(compareByDescending<Pair<String, String>> { it.first.startsWith("wlan") || it.first.startsWith("eth") }.thenBy { it.second })
                .map { it.second }
                .distinct()
        }.getOrDefault(emptyList())

        private const val LOGIN_HTML = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>uTap Web Inspector</title>
<style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0f141c;color:#e5eaf3;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}
.card{background:#171e29;border:1px solid #283244;border-radius:16px;padding:28px;width:min(380px,90vw);box-shadow:0 20px 50px rgba(0,0,0,.35)}
h1{margin:0 0 8px;font-size:20px}p{margin:0 0 18px;color:#93a1b8;font-size:13px;line-height:1.5}
input{width:100%;box-sizing:border-box;padding:10px 12px;border-radius:10px;border:1px solid #334157;background:#0f141c;color:#fff;font-size:15px;letter-spacing:2px;text-transform:uppercase;margin-bottom:12px}
button{width:100%;padding:10px;border:0;border-radius:10px;background:#3b82f6;color:#fff;font-size:14px;font-weight:600;cursor:pointer}
button:hover{background:#2563eb}
</style></head><body><div class="card"><h1>uTap 电脑协同面板</h1>
<p>请输入手机端显示的 6 位访问口令以查看实时抓包流量。</p>
<form onsubmit="event.preventDefault();location.href='/?token='+encodeURIComponent(document.getElementById('t').value.trim().toUpperCase())">
<input id="t" placeholder="6 位访问口令" autocomplete="off" autofocus required><button type="submit">进入实时面板</button></form>
</div></body></html>"""

        private const val INSPECTOR_HTML = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>uTap Web Inspector</title>
<style>
:root{--bg:#0d1117;--panel:#151b24;--panel2:#1b2330;--border:#263042;--text:#e6edf7;--muted:#8b9bb4;--blue:#4f8cff;--green:#22c55e;--amber:#f59e0b;--red:#ef4444;--mono:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace}
*{box-sizing:border-box}html,body{height:100%;margin:0;background:var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;font-size:13px}
.app{display:flex;flex-direction:column;height:100%}
header{display:flex;align-items:center;gap:10px;padding:10px 16px;background:var(--panel);border-bottom:1px solid var(--border);flex-wrap:wrap}
.brand{font-weight:700;font-size:15px;display:flex;align-items:center;gap:8px}.dot{width:8px;height:8px;border-radius:50%;background:var(--muted)}.dot.live{background:var(--green);box-shadow:0 0 8px var(--green)}
.spacer{flex:1}
input,select,button{background:var(--panel2);color:var(--text);border:1px solid var(--border);border-radius:8px;padding:6px 10px;font-size:12px}
input:focus,select:focus{outline:none;border-color:var(--blue)}
button{cursor:pointer}button:hover{border-color:#445572}button.primary{background:var(--blue);border-color:var(--blue);color:#fff}
.toolbar{display:flex;gap:8px;padding:8px 16px;background:var(--panel);border-bottom:1px solid var(--border);align-items:center;flex-wrap:wrap}
.toolbar input:not([type=checkbox]){min-width:220px;flex:1;max-width:360px}
.main{display:grid;grid-template-columns:1.15fr 1fr;flex:1;min-height:0}
@media(max-width:960px){.main{grid-template-columns:1fr;grid-template-rows:1fr 1fr}}
.list-pane{overflow:auto;border-right:1px solid var(--border)}
table{width:100%;border-collapse:collapse;table-layout:fixed}
thead th{position:sticky;top:0;background:var(--panel2);text-align:left;padding:7px 10px;color:var(--muted);font-weight:600;border-bottom:1px solid var(--border);font-size:11px}
tbody tr{border-bottom:1px solid #1d2533;cursor:pointer}
tbody tr:hover{background:#18202d}tbody tr.selected{background:#1e2d47}
tbody td{padding:7px 10px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-family:var(--mono);font-size:12px}
.badge{display:inline-block;padding:1px 6px;border-radius:5px;font-size:11px;font-weight:600;font-family:var(--mono)}
.s2{background:rgba(34,197,94,.16);color:#4ade80}.s3{background:rgba(79,140,255,.16);color:#7db0ff}.s4{background:rgba(245,158,11,.16);color:#fbbf24}.s5{background:rgba(239,68,68,.18);color:#f87171}.s0{background:rgba(139,155,180,.15);color:var(--muted)}
.m-get{color:#60a5fa}.m-post{color:#34d399}.m-put,.m-patch{color:#fbbf24}.m-delete{color:#f87171}
.detail-pane{display:flex;flex-direction:column;min-height:0;background:var(--bg)}
.detail-head{padding:10px 14px;background:var(--panel);border-bottom:1px solid var(--border);display:flex;flex-direction:column;gap:8px}
.detail-url{font-family:var(--mono);font-size:12px;word-break:break-all;color:#cbd5e1}
.detail-actions{display:flex;gap:8px;align-items:center;flex-wrap:wrap}
.tabs{display:flex;gap:2px;padding:0 14px;background:var(--panel);border-bottom:1px solid var(--border)}
.tab{padding:8px 12px;cursor:pointer;color:var(--muted);border-bottom:2px solid transparent;font-weight:500}.tab.active{color:var(--blue);border-color:var(--blue)}
.detail-body{flex:1;overflow:auto;padding:12px 14px;display:flex;flex-direction:column;gap:12px}
details summary{cursor:pointer;color:var(--muted);font-weight:600;margin-bottom:6px;user-select:none}
pre{margin:0;padding:12px;background:var(--panel);border:1px solid var(--border);border-radius:10px;font-family:var(--mono);font-size:12px;line-height:1.55;overflow:auto;white-space:pre-wrap;word-break:break-word}
.empty{display:flex;align-items:center;justify-content:center;height:100%;color:var(--muted)}
.meta-grid{display:grid;grid-template-columns:120px 1fr;gap:6px 12px;font-size:12px}.meta-k{color:var(--muted)}
.warn{padding:8px 10px;border-radius:8px;background:rgba(245,158,11,.14);color:#fbbf24;font-size:12px}
</style></head><body>
<div class="app">
<header>
  <div class="brand"><span id="dot" class="dot"></span> uTap Inspector</div>
  <span id="statusText" style="color:var(--muted)">连接中…</span>
  <div class="spacer"></div>
  <button id="pauseBtn" onclick="togglePause()">暂停刷新</button>
  <button onclick="downloadFile('/api/har')">导出 HAR</button>
  <button onclick="downloadFile('/api/json')">导出 JSON</button>
  <button onclick="clearAll()">清空</button>
</header>
<div class="toolbar">
  <input id="q" placeholder="搜索域名、路径、应用、状态码…" oninput="filtersChanged()">
  <input id="hostSel" list="hosts" placeholder="全部域名" oninput="filtersChanged()"><datalist id="hosts"></datalist>
  <select id="methodSel" onchange="filtersChanged()"><option value="">全部方法</option><option>GET</option><option>POST</option><option>PUT</option><option>PATCH</option><option>DELETE</option></select>
  <select id="statusSel" onchange="filtersChanged()"><option value="">全部状态</option><option value="2">2xx</option><option value="3">3xx</option><option value="4">4xx</option><option value="5">5xx</option></select>
  <label><input type="checkbox" id="issues" onchange="filtersChanged()"> 仅异常</label>
  <span id="countText" style="color:var(--muted);margin-left:auto">0 条</span>
</div>
<div class="main">
  <div class="list-pane">
    <table><thead><tr><th style="width:68px">方法</th><th style="width:60px">状态</th><th style="width:32%">域名</th><th>路径</th><th style="width:64px">类型</th><th style="width:74px">大小</th><th style="width:70px">耗时</th></tr></thead><tbody id="tbody"></tbody></table>
  </div>
  <div class="detail-pane" id="detailPane"><div class="empty">点击左侧任意请求查看详情</div></div>
</div>
</div>
<script>
const TOKEN = "__UTAP_TOKEN__";
let packets = [], selectedId = null, selectedDetail = null, activeTab = "resp", paused = false;
const H = () => ({"X-uTap-Token": TOKEN});
function fmtBytes(n){if(n<1024)return n+" B";if(n<1048576)return(n/1024).toFixed(1)+" KB";return(n/1048576).toFixed(2)+" MB";}
function esc(s){return String(s??"").replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));}
function statusCls(s){if(!s)return"s0";if(s<300)return"s2";if(s<400)return"s3";if(s<500)return"s4";return"s5";}
function methodCls(m){const l=String(m||"").toLowerCase();return l==="get"?"m-get":l==="post"?"m-post":(l==="put"||l==="patch")?"m-put":l==="delete"?"m-delete":"";}
let pollVersion=0, filterTimer, language="curl";
const hostOptions=new Set();
function filters(){
  const params=new URLSearchParams();
  for(const [name,id] of [["q","q"],["host","hostSel"],["method","methodSel"]]){
    const value=document.getElementById(id).value.trim();
    if(value) params.set(name,value);
  }
  const status=document.getElementById("statusSel").value;
  if(status) params.set("status",status+"xx");
  if(document.getElementById("issues").checked) params.set("issues","1");
  return params;
}
function filtersChanged(){
  pollVersion++;
  clearTimeout(filterTimer);
  filterTimer=setTimeout(()=>poll(true),150);
}
async function poll(force=false){
  if(paused && !force) return;
  const version=++pollVersion;
  const params=filters();
  params.set("limit","800");
  try{
    const [sr,pr]=await Promise.all([fetch("/api/status",{headers:H()}),fetch("/api/packets?"+params,{headers:H()})]);
    if(!sr.ok||!pr.ok) return;
    const st=await sr.json(), pd=await pr.json();
    if(version!==pollVersion) return;
    const live=st.status==="RUNNING";
    document.getElementById("dot").className="dot"+(live?" live":"");
    document.getElementById("statusText").textContent=(live?"捕获中":"已停止")+(st.targetLabel?" · "+st.targetLabel:" · 全部应用")+" · "+pd.total+" 条 · "+fmtBytes(st.totalBytes||0);
    packets=pd.packets||[];
    packets.forEach(p=>{if(p.host) hostOptions.add(p.host);});
    document.getElementById("hosts").innerHTML=[...hostOptions].sort().map(h=>'<option value="'+esc(h)+'"></option>').join("");
    document.getElementById("countText").textContent=packets.length+" / "+pd.total+" 条";
    renderList();
  }catch(e){document.getElementById("statusText").textContent="连接断开，重试中…";}
}
function renderList(){
  document.getElementById("tbody").innerHTML=packets.map(p=>'<tr class="'+(p.idText===selectedId?'selected':'')+'" data-id="'+esc(p.idText)+'" onclick="selectPacket(this.dataset.id)">'
    +'<td class="'+methodCls(p.method)+'">'+esc(p.method)+'</td>'
    +'<td><span class="badge '+statusCls(p.status)+'">'+esc(p.status??p.direction)+'</span></td>'
    +'<td title="'+esc(p.host)+'">'+esc(p.host)+'</td>'
    +'<td title="'+esc(p.path)+'">'+esc(p.path)+'</td>'
    +'<td style="color:var(--muted)">'+esc(p.kind)+'</td>'
    +'<td style="color:var(--muted)">'+fmtBytes(p.bytes)+'</td>'
    +'<td style="color:var(--muted)">'+(p.durationMs!=null?p.durationMs+'ms':'-')+'</td></tr>').join('');
}
async function selectPacket(id){
  selectedId=id; selectedDetail=null; renderDetail(); renderList();
  const r=await fetch("/api/packet?id="+id,{headers:H()});
  if(!r.ok) return;
  const detail=await r.json();
  if(selectedId!==id) return;
  selectedDetail=detail;
  renderDetail();
}
function renderDetail(){
  const p=selectedDetail, pane=document.getElementById("detailPane");
  if(!p){pane.innerHTML='<div class="empty">点击左侧任意请求查看详情</div>';return;}
  const frames=p.webSocketMessages||[];
  if(activeTab==="ws" && !frames.length) activeTab="resp";
  let body="";
  if(activeTab==="req"){
    body=(p.requestHeaders?'<details open><summary>Request Headers</summary><pre>'+esc(p.requestHeaders)+'</pre></details>':'')
      +'<div><div style="color:var(--muted);margin-bottom:6px">Request Body · '+fmtBytes(p.requestSize||0)+(p.requestMime?' · '+esc(p.requestMime):'')+'</div><pre>'+esc(p.requestBody||'（正文为空）')+'</pre></div>';
  } else if(activeTab==="resp"){
    body=(p.responseHeaders?'<details><summary>Response Headers</summary><pre>'+esc(p.responseHeaders)+'</pre></details>':'')
      +'<div><div style="color:var(--muted);margin-bottom:6px">Response Body · '+fmtBytes(p.responseSize||0)+(p.responseMime?' · '+esc(p.responseMime):'')+'</div><pre>'+esc(p.responseBody||'（正文为空）')+'</pre></div>';
  } else if(activeTab==="ws"){
    body=frames.map(m=>'<details open><summary>'+(m.outgoing?'↑ 发送':'↓ 接收')+' · '+esc(m.opcodeName)
      +' · '+fmtBytes(m.byteCount)+(m.truncated?' · 截断':'')+'</summary><pre>'+esc(m.textPreview)+'</pre></details>').join('');
  } else if(activeTab==="cookies"){
    body=["request","response"].map(key=>'<details open><summary>'+key+' Cookies</summary><pre>'+
      esc(p.cookies[key].length?JSON.stringify(p.cookies[key],null,2):'（无 Cookie）')+'</pre></details>').join('');
  } else if(activeTab==="replay"){
    body='<pre>'+esc(p.replayText||'点击“重发请求”查看响应')+'</pre>';
  } else {
    body='<div class="meta-grid">'
      +'<div class="meta-k">应用</div><div>'+esc(p.app)+' ('+esc(p.packageName)+')</div>'
      +'<div class="meta-k">UID / PID</div><div>'+esc(p.uid)+' / '+esc(p.pid)+'</div>'
      +'<div class="meta-k">协议 / Stream</div><div>'+esc(p.protocol)+(p.streamId!=null?' · stream '+p.streamId:'')+'</div>'
      +'<div class="meta-k">耗时 / 流量</div><div>'+(p.durationMs!=null?p.durationMs+' ms':'-')+' · '+fmtBytes(p.bytes)+'</div>'
      +'<div class="meta-k">连接 ID</div><div style="font-family:var(--mono)">'+esc(p.connectionId)+'</div>'
      +'</div><select aria-label="代码语言" onchange="language=this.value;renderDetail()">'
      +Object.entries({curl:'cURL',python:'Python',fetch:'JS Fetch',okhttp:'Kotlin OkHttp',raw:'Raw'}).map(([key,label])=>
        '<option value="'+key+'" '+(language===key?'selected':'')+'>'+label+'</option>').join('')
      +'</select> <button '+(p.code[language]==null?'disabled':'')+' onclick="copyText(selectedDetail.code[language],this)">复制代码</button><pre>'
      +esc(p.code[language]??p.codeError)+'</pre>';
  }
  pane.innerHTML='<div class="detail-head">'
    +'<div class="detail-actions"><span class="badge '+statusCls(p.status)+'">'+(p.status??'-')+'</span><b class="'+methodCls(p.method)+'">'+esc(p.method)+'</b><span>'+esc(p.protocol)+'</span><div class="spacer"></div>'
    +'<button onclick="copyText(selectedDetail.url,this)">复制 URL</button>'
    +'<button class="primary" onclick="replayPacket()" '+(p.replaying?'disabled':'')+'>重发请求</button>'
    +'<button onclick="copyText(activeTab===\'req\'?selectedDetail.requestBody:selectedDetail.responseBody,this)">复制正文</button></div>'
    +'<div class="detail-url">'+esc(p.url)+'</div></div>'
    +'<div class="tabs">'
    +'<div class="tab '+(activeTab==="resp"?"active":"")+'" onclick="activeTab=\'resp\';renderDetail()">响应</div>'
    +(frames.length?'<div class="tab '+(activeTab==="ws"?"active":"")+'" onclick="activeTab=\'ws\';renderDetail()">WebSocket ('+frames.length+')</div>':'')
    +'<div class="tab '+(activeTab==="req"?"active":"")+'" onclick="activeTab=\'req\';renderDetail()">请求</div>'
    +'<div class="tab '+(activeTab==="info"?"active":"")+'" onclick="activeTab=\'info\';renderDetail()">信息 & 代码</div>'
    +'<div class="tab '+(activeTab==="cookies"?"active":"")+'" onclick="activeTab=\'cookies\';renderDetail()">Cookies</div>'
    +'<div class="tab '+(activeTab==="replay"?"active":"")+'" onclick="activeTab=\'replay\';renderDetail()">重发响应</div>'
    +'</div><div class="detail-body">'
    +(p.truncated?'<div class="warn">提示：该报文已触发截断上限。</div>':'')
    +(p.decodingNote?'<div class="warn">'+esc(p.decodingNote)+'</div>':'')
    +body+'</div>';
}
async function replayPacket(){
  const detail=selectedDetail;
  if(!detail || detail.replaying) return;
  detail.replaying=true; detail.replayText="正在重发…"; activeTab="replay"; renderDetail();
  try{
    const response=await fetch("/api/replay",{method:"POST",headers:{...H(),"Content-Type":"application/json"},
      body:JSON.stringify({id:detail.idText})});
    const r=await response.json();
    if(!response.ok) throw Error(r.error||response.statusText);
    detail.replayText=[r.statusCode?[r.protocol,r.statusCode,r.statusMessage].join(" "):"",r.durationMs+" ms",r.finalUrl,
      r.error,r.truncated?"响应已截断":"",r.headersText,r.bodyPreview].filter(Boolean).join("\n\n");
  }catch(e){detail.replayText="重发失败："+e.message;}
  finally{detail.replaying=false;if(selectedDetail===detail) renderDetail();}
}
async function copyText(t,btn){
  let field;
  try{
    if(navigator.clipboard) await navigator.clipboard.writeText(t||"");
    else{
      field=document.createElement("textarea");field.value=t||"";document.body.append(field);field.select();
      if(!document.execCommand("copy")) throw Error();
    }
    btn.textContent="已复制";
  }catch(e){btn.textContent="复制失败";}
  finally{if(field) field.remove();}
}
function togglePause(){paused=!paused;document.getElementById("pauseBtn").textContent=paused?"恢复刷新":"暂停刷新";}
function downloadFile(ep){const params=filters();params.set("token",TOKEN);location.href=ep+"?"+params;}
async function clearAll(){await fetch("/api/clear",{method:"POST",headers:H()});selectedId=null;selectedDetail=null;renderDetail();hostOptions.clear();poll(true);}
async function refreshLoop(){try{await poll();}finally{setTimeout(refreshLoop,1200);}}
refreshLoop();
</script></body></html>"""
    }
}
