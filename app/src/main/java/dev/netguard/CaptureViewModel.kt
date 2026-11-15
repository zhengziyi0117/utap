package dev.netguard

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.core.content.edit
import android.content.Intent
import androidx.core.content.ContextCompat
import java.io.File
import dev.netguard.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

data class UiState(
    val mode: CaptureMode = CaptureMode.ECAPTURE,
    val status: CaptureState = CaptureState.IDLE,
    val packets: List<Packet> = emptyList(),
    val elapsed: Int = 0,
    val rates: List<Long> = List(40) { 0L },
    val message: String = "",
    val diagnostic: String = "",
    val config: CaptureConfig = CaptureConfig(),
    val dark: Boolean = false,
    val logTail: String = "",
    val testResult: String = "",
)

class CaptureController(private val app: Application) {
    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nativeBinary = File(app.applicationInfo.nativeLibraryDir, "libecapture.so").absolutePath
    private val prefs = app.getSharedPreferences("netguard", 0)
    private val _state = MutableStateFlow(UiState(config = CaptureConfig(
        prefs.getString("binary", null)?.takeUnless { it == "/data/local/tmp/ecapture" || it == "bundled" || (it.startsWith("/data/app/") && it.endsWith("/libecapture.so")) } ?: nativeBinary,
        prefs.getString("library", null) ?: CaptureConfig().library,
        prefs.getString("sslVersion", null)?.takeUnless { it == "boringssl 1.1.1" } ?: "",
        prefs.getString("pid", "") ?: "", prefs.getString("targetPackage", "") ?: "", prefs.getString("targetLabel", "") ?: ""), dark = prefs.getBoolean("dark", false)))
    val state = _state.asStateFlow()
    private val root = RootCapture(app)
    private val identities = AppIdentityResolver(app)
    @Volatile private var probeReady = false
    @Volatile private var channelReady = false
    @Volatile private var apkReady = false
    private val logFile = File(app.filesDir, "capture-log.txt")
    private fun log(line: String) {
        _state.update { it.copy(logTail = (it.logTail + "\n" + line).takeLast(16000)) }
        synchronized(logFile) { if(logFile.exists() && logFile.length() > 64000) logFile.writeText(logFile.readText().takeLast(32000)); logFile.appendText(line + "\n") }
    }
    private var job: Job? = null
    private var clock: Job? = null
    private val bytesSinceTick = AtomicLong(0)
    private var stopping = false

    private fun add(p: Packet) {
        val identified=identities.identify(p)
        _state.update { state ->
            val old=state.packets.firstOrNull { it.id==p.id }
            bytesSinceTick.addAndGet((p.bytes-(old?.bytes ?: 0)).coerceAtLeast(0))
            val updated=if(old==null) listOf(identified)+state.packets else state.packets.map { if(it.id==p.id) identified else it }
            var retained=0
            state.copy(packets=updated.take(2000).takeWhile { retained+=it.request.length+it.response.length+it.payloadBase64.length+it.requestBodyBase64.length+it.responseBodyBase64.length; retained<=24*1024*1024 })
        }
    }
    fun selectApp(packageName: String, label: String) {
        if(_state.value.status in listOf(CaptureState.RUNNING,CaptureState.STARTING)) return
        saveConfig(_state.value.config.copy(targetPackage=packageName,targetLabel=label,pid=""))
    }
    fun saveConfig(config: CaptureConfig) {
        prefs.edit { putString("binary", if(config.binary == nativeBinary) "bundled" else config.binary); putString("library", config.library); putString("sslVersion", config.sslVersion); putString("pid", config.pid); putString("targetPackage", config.targetPackage); putString("targetLabel", config.targetLabel) }
        _state.update { it.copy(config = config) }
    }
    fun setDark(dark: Boolean) { prefs.edit { putBoolean("dark", dark) }; _state.update { it.copy(dark = dark) } }
    fun dismissMessage() { _state.update { it.copy(message = "") } }
    fun clear() { _state.update { it.copy(packets = emptyList(), rates = List(40) { 0L }) }; bytesSinceTick.set(0) }
    fun inspect() = viewModelScope.launch {
        _state.update { it.copy(diagnostic = "正在检查，请处理系统 Root 授权…") }
        val result = runCatching { root.inspect(_state.value.config) }
        _state.update { it.copy(diagnostic = result.getOrElse { e -> e.message ?: "设备检查失败" }) }
    }
    fun toggle() {
        if (_state.value.status in listOf(CaptureState.RUNNING, CaptureState.STARTING)) stop() else start()
    }
    private fun start() {
        if (job?.isActive == true) return
        stopping = false
        probeReady = false; channelReady = false; apkReady = false
        try { ContextCompat.startForegroundService(app, Intent(app, CaptureService::class.java)) }
        catch(e: Exception) { _state.update { it.copy(status = CaptureState.ERROR, message = "无法启动抓包前台服务：${e.message}") }; return }
        _state.update { it.copy(status = CaptureState.STARTING, message = "", logTail = "") }
        job = viewModelScope.launch {
            run {
                val parser = TlsStreamParser(::add)
                val flush=launch {while(isActive) {delay(100);parser.flush()}}
                val logs = ArrayDeque<String>()
                val refreshIdentities = launch {
                    while(isActive) {
                        runCatching { identities.refresh() }
                        _state.update { it.copy(packets = it.packets.map(identities::identify)) }
                        delay(3000)
                    }
                }
                val startupTimeout = launch {
                    delay(30000)
                    if(_state.value.status == CaptureState.STARTING) {
                        stopping = true
                        root.stop()
                        _state.update { it.copy(status = CaptureState.ERROR, message = "eCapture 启动超时，未收到探针就绪消息。请检查版本、动态库、内核和 SELinux 错误。") }
                        job?.cancel()
                    }
                }
                try {
                    val diagnostics = root.inspect(_state.value.config)
                    log(diagnostics)
                    _state.update { it.copy(diagnostic = diagnostics) }
                    val code = root.run(_state.value.config, parser::accept) { line ->
                        if(line.startsWith("CAPTURE_GAP")) parser.gap()
                        log(line)
                        synchronized(logs) { logs.addLast(line.take(1000)); if(logs.size > 15) logs.removeFirst() }
                        // Only the upstream ready marker proves that probes were attached.
                        if(line.contains("probe started successfully")) probeReady = true
                        if(line == "ECAPTURE_CHANNEL_READY") channelReady = true
                        if(line.startsWith("APK TLS: APK_PROBES_READY")) apkReady = true
                        if (probeReady && channelReady && apkReady) {
                            _state.update { it.copy(status = CaptureState.RUNNING) }
                            viewModelScope.launch { if(clock?.isActive != true) startClock() }
                        }
                    }
                    if (!stopping) error("eCapture 已退出（$code）\n${synchronized(logs) { logs.joinToString("\n") }}")
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if(!stopping) _state.update { it.copy(status = CaptureState.ERROR, message = (e.message ?: "启动失败") + "\n" + it.logTail.takeLast(3000)) }
                } finally { flush.cancel();parser.flush(); refreshIdentities.cancel(); startupTimeout.cancel(); clock?.cancel(); app.stopService(Intent(app, CaptureService::class.java)) }
            }
        }
    }
    private fun startClock() {
        clock?.cancel()
        bytesSinceTick.set(0)
        clock = viewModelScope.launch {
            while(isActive) {
                delay(1000)
                val delta = bytesSinceTick.getAndSet(0)
                _state.update { it.copy(elapsed = it.elapsed + 1, rates = (it.rates.drop(1) + delta)) }
            }
        }
    }
    fun stop() {
        if(stopping) return
        if (_state.value.status !in listOf(CaptureState.RUNNING, CaptureState.STARTING)) return
        stopping = true
        clock?.cancel()
        viewModelScope.launch {
            try { root.stop() } catch(e: Exception) { log("停止错误：${e.message}") }
            job?.cancelAndJoin()
            app.stopService(Intent(app, CaptureService::class.java))
            _state.update { it.copy(status = CaptureState.IDLE) }
        }
    }
    fun testRequest() = viewModelScope.launch {
        if(_state.value.status != CaptureState.RUNNING) { _state.update { it.copy(testResult = "请先开始抓包，等待引擎就绪") }; return@launch }
        val marker = "netguard-" + java.util.UUID.randomUUID().toString()
        _state.update { it.copy(testResult = "正在发送真实 HTTPS 请求：$marker") }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL("https://example.com/?$marker").openConnection() as javax.net.ssl.HttpsURLConnection
                c.connectTimeout = 12000; c.readTimeout = 12000
                c.setRequestProperty("User-Agent", "NetGuard/0.4.0")
                c.setRequestProperty("Accept-Encoding", "identity")
                try { val code = c.responseCode; c.inputStream.use { it.readBytes() }; code } finally { c.disconnect() }
            }
        }
        _state.update { it.copy(testResult = result.fold({ code -> "HTTPS 返回 $code · $marker · 等待 eBPF 事件" }, { e -> "真实 HTTPS 请求失败：${e.message}" })) }
        delay(1500)
        val matched = _state.value.packets.any { it.request.contains(marker) }
        if(matched) _state.update { it.copy(testResult = "已通过 eBPF 捕获真实请求 · $marker") }
    }
    fun exportJson(packets: List<Packet> = _state.value.packets): String = JSONObject().apply {
        put("app", "NetGuard"); put("version", "0.4.0")
        put("targetPackage",_state.value.config.targetPackage);put("targetLabel",_state.value.config.targetLabel)
        put("mode", _state.value.mode.name); put("exportedAt", System.currentTimeMillis())
        put("events", JSONArray().apply {
            packets.reversed().forEach { p -> put(JSONObject().apply {
                put("id", p.id); put("timestamp", p.timestamp); put("app", p.app); put("pid", p.pid)
                put("host", p.host); put("path", p.path); put("method", p.method)
                put("status", p.status ?: JSONObject.NULL); put("bytes", p.bytes); put("protocol", p.protocol)
                put("durationMs", p.durationMs ?: JSONObject.NULL); put("demo", p.demo); put("direction", p.direction)
                put("truncated", p.truncated)
                put("threadName", p.threadName); put("nativeUuid", p.nativeUuid); put("payloadBase64", p.payloadBase64)
                put("uid", p.uid ?: JSONObject.NULL); put("packageName", p.packageName)
                put("nativeTimestamp", p.nativeTimestamp)
                put("connectionId",p.connectionId); put("streamId",p.streamId ?: JSONObject.NULL)
                put("requestHeaders",p.requestHeaders); put("responseHeaders",p.responseHeaders)
                put("requestBodyBase64",p.requestBodyBase64); put("responseBodyBase64",p.responseBodyBase64)
                put("requestComplete",p.requestComplete); put("responseComplete",p.responseComplete); put("decodingNote",p.decodingNote)
                put("request", p.request); put("response", p.response)
            }) }
        })
    }.toString(2)
}

class CaptureViewModel(app: Application) : AndroidViewModel(app) {
    private val controller = (app as NetGuardApplication).capture
    val state = controller.state
    fun saveConfig(config: CaptureConfig) = controller.saveConfig(config)
    fun selectApp(packageName: String,label: String) = controller.selectApp(packageName,label)
    fun setDark(dark: Boolean) = controller.setDark(dark)
    fun dismissMessage() = controller.dismissMessage()
    fun clear() = controller.clear()
    fun inspect() { controller.inspect() }
    fun toggle() = controller.toggle()
    fun stop() = controller.stop()
    fun testRequest() { controller.testRequest() }
    fun exportJson(packets: List<Packet>?=null) = if(packets==null) controller.exportJson() else controller.exportJson(packets)
}
