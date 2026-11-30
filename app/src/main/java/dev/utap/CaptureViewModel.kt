package dev.utap

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import dev.utap.data.*
import dev.utap.ui.ThemeMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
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
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val logTail: String = "",
    val testResult: String = "",
    val attachedLibs: List<String> = emptyList(),
    val autoLaunchTarget: Boolean = false,
    val webInspectorRunning: Boolean = false,
    val webInspectorPort: Int = 0,
    val webInspectorToken: String = "",
    val webInspectorHosts: List<String> = emptyList(),
) {
    fun packetsForTarget(source: List<Packet> = packets): List<Packet> =
        if (config.targetPackage.isBlank()) source else source.filter { it.packageName == config.targetPackage }
}

class CaptureController(private val app: Application) {
    private val viewModelScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nativeBinary = File(app.applicationInfo.nativeLibraryDir, "libecapture.so").absolutePath
    private val prefs = app.getSharedPreferences("utap", 0)
    private val _state = MutableStateFlow(UiState(
        config = CaptureConfig(
            prefs.getString("binary", null)?.takeUnless { it == "/data/local/tmp/ecapture" || it == "bundled" || (it.startsWith("/data/app/") && it.endsWith("/libecapture.so")) } ?: nativeBinary,
            prefs.getString("library", null) ?: CaptureConfig().library,
            prefs.getString("sslVersion", null)?.takeUnless { it == "boringssl 1.1.1" } ?: "",
            prefs.getString("pid", "") ?: "",
            prefs.getString("targetPackage", "") ?: "",
            prefs.getString("targetLabel", "") ?: "",
        ),
        themeMode = loadThemeMode(),
        dynamicColor = prefs.getBoolean("dynamicColor", true),
        autoLaunchTarget = prefs.getBoolean("autoLaunchTarget", false),
    ))
    val state = _state.asStateFlow()

    private val root = RootCapture(app)
    private val identities = AppIdentityResolver(app)
    private val packetStore = linkedMapOf<Long, Packet>()
    private val storeLock = Any()
    private val packetsDirty = AtomicBoolean(false)
    private val attachedSet = linkedSetOf<String>()
    private var autoLaunchedThisRun = false

    @Volatile private var probeReady = false
    @Volatile private var channelReady = false
    @Volatile private var apkReady = false
    private val logFile = File(app.filesDir, "capture-log.txt")
    private var job: Job? = null
    private var clock: Job? = null
    private var lastNotifiedCount = -1
    private var lastNotifiedBytes = -1L
    private val bytesSinceTick = AtomicLong(0)
    private var stopping = false

    private val webInspector = WebInspectorServer(
        statusProvider = {
            val s = _state.value
            JSONObject().apply {
                put("status", s.status.name)
                put("elapsed", s.elapsed)
                put("targetPackage", s.config.targetPackage)
                put("targetLabel", s.config.targetLabel)
                put("packetCount", s.packets.size)
                put("totalBytes", s.packets.sumOf { it.bytes })
                put("attachedLibs", JSONArray(s.attachedLibs))
            }
        },
        packetsProvider = { _state.value.packets },
        onClear = { clear() },
        onExportJson = { exportJson(it) },
    )

    private fun log(line: String) {
        _state.update { it.copy(logTail = (it.logTail + "\n" + line).takeLast(16000)) }
        synchronized(logFile) {
            if (logFile.exists() && logFile.length() > 64000) logFile.writeText(logFile.readText().takeLast(32000))
            logFile.appendText(line + "\n")
        }
    }

    private fun packetMemorySize(p: Packet): Int =
        p.request.length + p.response.length + p.payloadBase64.length + p.requestBodyBase64.length + p.responseBodyBase64.length

    private fun add(p: Packet) {
        val identified = identities.identify(p)
        val shouldFlushNow: Boolean
        synchronized(storeLock) {
            val old = packetStore[identified.id]
            bytesSinceTick.addAndGet((identified.bytes - (old?.bytes ?: 0L)).coerceAtLeast(0L))
            packetStore[identified.id] = identified
            while (packetStore.size > MAX_PACKETS) {
                packetStore.remove(packetStore.keys.first())
            }
            var totalMem = 0
            val iter = packetStore.entries.toList().asReversed()
            val keepIds = HashSet<Long>(iter.size)
            for ((id, pkt) in iter) {
                totalMem += packetMemorySize(pkt)
                if (totalMem > MAX_MEMORY_BYTES && keepIds.isNotEmpty()) break
                keepIds.add(id)
            }
            if (keepIds.size < packetStore.size) {
                packetStore.keys.retainAll(keepIds)
            }
            shouldFlushNow = packetStore.size <= 24
        }
        if (shouldFlushNow) flushPacketsToUi() else packetsDirty.set(true)
    }

    private fun flushPacketsToUi() {
        packetsDirty.set(false)
        val snapshot = synchronized(storeLock) {
            packetStore.values.toList().asReversed()
        }
        _state.update { it.copy(packets = snapshot) }
    }

    private fun recordAttachedLib(line: String) {
        // Format: "APK TLS: ATTACHED <path> <name> <key> <offset> cpus <count>"
        val rest = line.removePrefix("APK TLS: ATTACHED ").trim()
        val parts = rest.split(' ').filter { it.isNotBlank() }
        if (parts.isEmpty()) return
        val path = parts[0]
        val maybeEntry = parts.getOrNull(1).orEmpty()
        val label = when {
            path.endsWith(".apk") && maybeEntry.endsWith(".so") -> "${path.substringAfterLast('/')}!/${maybeEntry.substringAfterLast('/')}"
            else -> path.substringAfterLast('/')
        }
        val changed = synchronized(attachedSet) { attachedSet.add(label) }
        if (changed) {
            val list = synchronized(attachedSet) { attachedSet.toList() }
            _state.update { it.copy(attachedLibs = list) }
        }
    }

    fun selectApp(packageName: String, label: String) {
        if (_state.value.status in listOf(CaptureState.RUNNING, CaptureState.STARTING)) return
        saveConfig(_state.value.config.copy(targetPackage = packageName, targetLabel = label, pid = ""))
    }

    fun saveConfig(config: CaptureConfig) {
        prefs.edit {
            putString("binary", if (config.binary == nativeBinary) "bundled" else config.binary)
            putString("library", config.library)
            putString("sslVersion", config.sslVersion)
            putString("pid", config.pid)
            putString("targetPackage", config.targetPackage)
            putString("targetLabel", config.targetLabel)
        }
        _state.update { it.copy(config = config) }
    }

    private fun loadThemeMode(): ThemeMode {
        val stored = prefs.getString("themeMode", null)
        if (stored != null) return ThemeMode.entries.firstOrNull { it.name == stored } ?: ThemeMode.SYSTEM
        val mode = if (prefs.getBoolean("dark", false)) ThemeMode.DARK else ThemeMode.SYSTEM
        prefs.edit {
            putString("themeMode", mode.name)
            remove("dark")
        }
        return mode
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit { putString("themeMode", mode.name) }
        _state.update { it.copy(themeMode = mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.edit { putBoolean("dynamicColor", enabled) }
        _state.update { it.copy(dynamicColor = enabled) }
    }

    fun setAutoLaunchTarget(enabled: Boolean) {
        prefs.edit { putBoolean("autoLaunchTarget", enabled) }
        _state.update { it.copy(autoLaunchTarget = enabled) }
    }

    fun dismissMessage() { _state.update { it.copy(message = "") } }

    fun clear() {
        synchronized(storeLock) { packetStore.clear() }
        packetsDirty.set(false)
        bytesSinceTick.set(0)
        _state.update { it.copy(packets = emptyList(), rates = List(40) { 0L }) }
        viewModelScope.launch { updateNotificationIfChanged() }
    }

    fun inspect() = viewModelScope.launch {
        _state.update { it.copy(diagnostic = "正在检查，请处理系统 Root 授权…") }
        val result = runCatching { root.inspect(_state.value.config) }
        _state.update { it.copy(diagnostic = result.getOrElse { e -> e.message ?: "设备检查失败" }) }
    }

    fun relaunchTarget(onResult: (Result<Unit>) -> Unit = {}) {
        val pkg = _state.value.config.targetPackage
        if (pkg.isBlank()) {
            onResult(Result.failure(IllegalStateException("请先选择目标应用")))
            return
        }
        viewModelScope.launch {
            val res = root.relaunchApp(pkg)
            res.onFailure { e -> log("冷重启目标应用失败：${e.message}") }
            res.onSuccess { log("已冷重启并打开目标应用：$pkg") }
            onResult(res)
        }
    }

    fun toggleWebInspector(): Result<String> {
        return if (webInspector.running) {
            webInspector.stop()
            _state.update { it.copy(webInspectorRunning = false, webInspectorPort = 0, webInspectorToken = "", webInspectorHosts = emptyList()) }
            Result.success("已关闭电脑协同面板")
        } else {
            runCatching {
                val (port, token) = webInspector.start()
                val hosts = WebInspectorServer.localIpv4Addresses()
                _state.update { it.copy(webInspectorRunning = true, webInspectorPort = port, webInspectorToken = token, webInspectorHosts = hosts) }
                val primaryHost = hosts.firstOrNull() ?: "127.0.0.1"
                "http://$primaryHost:$port/?token=$token"
            }.onFailure { e ->
                _state.update { it.copy(message = "无法启动电脑协同服务：${e.message}") }
            }
        }
    }

    fun toggle() {
        if (_state.value.status in listOf(CaptureState.RUNNING, CaptureState.STARTING)) stop() else start()
    }

    private fun start() {
        if (job?.isActive == true) return
        stopping = false
        probeReady = false; channelReady = false; apkReady = false
        autoLaunchedThisRun = false
        synchronized(attachedSet) { attachedSet.clear() }
        try { ContextCompat.startForegroundService(app, Intent(app, CaptureService::class.java)) }
        catch (e: Exception) {
            _state.update { it.copy(status = CaptureState.ERROR, message = "无法启动抓包前台服务：${e.message}") }
            return
        }
        _state.update { it.copy(status = CaptureState.STARTING, message = "", logTail = "", attachedLibs = emptyList(), elapsed = 0) }
        job = viewModelScope.launch {
            val parser = TlsStreamParser(::add)
            val flush = launch {
                while (isActive) {
                    delay(100)
                    parser.flush()
                    if (packetsDirty.get()) flushPacketsToUi()
                }
            }
            val logs = ArrayDeque<String>()
            val refreshIdentities = launch {
                while (isActive) {
                    runCatching { identities.refresh() }
                    synchronized(storeLock) {
                        for ((id, pkt) in packetStore.entries.toList()) {
                            packetStore[id] = identities.identify(pkt)
                        }
                    }
                    flushPacketsToUi()
                    delay(3000)
                }
            }
            val startupTimeout = launch {
                delay(30000)
                if (_state.value.status == CaptureState.STARTING) {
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
                    if (line.startsWith("CAPTURE_GAP")) parser.gap()
                    if (line.startsWith("APK TLS: ATTACHED ")) recordAttachedLib(line)
                    log(line)
                    synchronized(logs) { logs.addLast(line.take(1000)); if (logs.size > 15) logs.removeFirst() }
                    if (line.contains("probe started successfully")) probeReady = true
                    if (line == "ECAPTURE_CHANNEL_READY") channelReady = true
                    if (line.startsWith("APK TLS: APK_PROBES_READY")) apkReady = true
                    if (probeReady && channelReady && apkReady) {
                        val wasStarting = _state.value.status == CaptureState.STARTING
                        _state.update { it.copy(status = CaptureState.RUNNING) }
                        viewModelScope.launch { if (clock?.isActive != true) startClock() }
                        if (wasStarting && !autoLaunchedThisRun && _state.value.autoLaunchTarget && _state.value.config.targetPackage.isNotBlank()) {
                            autoLaunchedThisRun = true
                            relaunchTarget()
                        }
                    }
                }
                if (!stopping) error("eCapture 已退出（$code）\n${synchronized(logs) { logs.joinToString("\n") }}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!stopping) _state.update { it.copy(status = CaptureState.ERROR, message = (e.message ?: "启动失败") + "\n" + it.logTail.takeLast(3000)) }
            } finally {
                flush.cancel()
                parser.flush()
                flushPacketsToUi()
                refreshIdentities.cancel()
                startupTimeout.cancel()
                clock?.cancel()
                app.stopService(Intent(app, CaptureService::class.java))
            }
        }
    }

    private fun startClock() {
        clock?.cancel()
        bytesSinceTick.set(0)
        lastNotifiedCount = -1
        lastNotifiedBytes = -1L
        clock = viewModelScope.launch {
            while (isActive) {
                delay(1000)
                val delta = bytesSinceTick.getAndSet(0)
                _state.update { it.copy(elapsed = it.elapsed + 1, rates = (it.rates.drop(1) + delta)) }
                updateNotificationIfChanged()
            }
        }
    }

    private fun updateNotificationIfChanged() {
        val snap = _state.value
        if (stopping || snap.status != CaptureState.RUNNING) return
        val count = snap.packets.size
        val totalBytes = snap.packets.sumOf { it.bytes }
        if (count == lastNotifiedCount && totalBytes == lastNotifiedBytes) return
        val target = snap.config.targetLabel.ifBlank { snap.config.targetPackage }
        if (CaptureService.updateNotification(app, count, totalBytes, target)) {
            lastNotifiedCount = count
            lastNotifiedBytes = totalBytes
        }
    }

    fun stop() {
        if (stopping) return
        if (_state.value.status !in listOf(CaptureState.RUNNING, CaptureState.STARTING)) return
        stopping = true
        clock?.cancel()
        viewModelScope.launch {
            try { root.stop() } catch (e: Exception) { log("停止错误：${e.message}") }
            job?.cancelAndJoin()
            app.stopService(Intent(app, CaptureService::class.java))
            _state.update { it.copy(status = CaptureState.IDLE) }
        }
    }

    fun testRequest() = viewModelScope.launch {
        if (_state.value.status != CaptureState.RUNNING) {
            _state.update { it.copy(testResult = "请先开始抓包，等待引擎就绪") }
            return@launch
        }
        val marker = "utap-" + java.util.UUID.randomUUID().toString()
        _state.update { it.copy(testResult = "正在发送真实 HTTPS 请求：$marker") }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL("https://example.com/?$marker").openConnection() as javax.net.ssl.HttpsURLConnection
                c.connectTimeout = 12000; c.readTimeout = 12000
                c.setRequestProperty("User-Agent", "uTap/${BuildConfig.VERSION_NAME}")
                c.setRequestProperty("Accept-Encoding", "identity")
                try { val code = c.responseCode; c.inputStream.use { it.readBytes() }; code } finally { c.disconnect() }
            }
        }
        _state.update { it.copy(testResult = result.fold({ code -> "HTTPS 返回 $code · $marker · 等待 eBPF 事件" }, { e -> "真实 HTTPS 请求失败：${e.message}" })) }
        delay(1500)
        val matched = _state.value.packets.any { it.request.contains(marker) }
        if (matched) _state.update { it.copy(testResult = "已通过 eBPF 捕获真实请求 · $marker") }
    }

    fun exportHar(packets: List<Packet> = _state.value.packets): String = HarExporter.export(packets, BuildConfig.VERSION_NAME)

    fun exportJson(packets: List<Packet> = _state.value.packets): String = JSONObject().apply {
        put("app", "uTap"); put("version", BuildConfig.VERSION_NAME)
        put("targetPackage", _state.value.config.targetPackage); put("targetLabel", _state.value.config.targetLabel)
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
                put("connectionId", p.connectionId); put("streamId", p.streamId ?: JSONObject.NULL)
                put("requestHeaders", p.requestHeaders); put("responseHeaders", p.responseHeaders)
                put("requestBodyBase64", p.requestBodyBase64); put("responseBodyBase64", p.responseBodyBase64)
                put("requestComplete", p.requestComplete); put("responseComplete", p.responseComplete); put("decodingNote", p.decodingNote)
                put("request", p.request); put("response", p.response)
            }) }
        })
    }.toString(2)

    companion object {
        private const val MAX_PACKETS = 2000
        private const val MAX_MEMORY_BYTES = 48 * 1024 * 1024
    }
}

internal data class PendingExport(val label: String, val contents: String)

class CaptureViewModel(app: Application) : AndroidViewModel(app) {
    // The document picker may outlive the Activity. Keep large exports out of saved instance state.
    internal var pendingExport: PendingExport? = null
    private val controller = (app as UTapApplication).capture
    val state = controller.state
    fun saveConfig(config: CaptureConfig) = controller.saveConfig(config)
    fun selectApp(packageName: String, label: String) = controller.selectApp(packageName, label)
    fun setThemeMode(mode: ThemeMode) = controller.setThemeMode(mode)
    fun setDynamicColor(enabled: Boolean) = controller.setDynamicColor(enabled)
    fun setAutoLaunchTarget(enabled: Boolean) = controller.setAutoLaunchTarget(enabled)
    fun dismissMessage() = controller.dismissMessage()
    fun clear() = controller.clear()
    fun inspect() { controller.inspect() }
    fun relaunchTarget(onResult: (Result<Unit>) -> Unit = {}) = controller.relaunchTarget(onResult)
    fun toggleWebInspector(): Result<String> = controller.toggleWebInspector()
    fun toggle() = controller.toggle()
    fun stop() = controller.stop()
    fun testRequest() { controller.testRequest() }
    fun exportJson(packets: List<Packet>? = null) = if (packets == null) controller.exportJson() else controller.exportJson(packets)
    fun exportHar(packets: List<Packet>? = null) = if (packets == null) controller.exportHar() else controller.exportHar(packets)
}
