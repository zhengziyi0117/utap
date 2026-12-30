package dev.utap.data

import android.content.Context
import dev.utap.proto.EcaptureProtocol
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString

class RootCapture(private val context: Context) {
    companion object {
        const val APEX_SSL_LIBRARY = "/apex/com.android.conscrypt/lib64/libssl.so"
        const val SYSTEM_SSL_LIBRARY = "/system/lib64/libssl.so"

        internal fun defaultTlsLibrary(sdkInt: Int): String =
            if (sdkInt in 1..28) SYSTEM_SSL_LIBRARY else APEX_SSL_LIBRARY

        internal fun resolveLibraryPath(
            configured: String,
            sdkInt: Int,
            pathExists: (String) -> Boolean = { File(it).exists() },
        ): String {
            val trimmed = configured.trim()
            if (trimmed.isEmpty()) return defaultTlsLibrary(sdkInt)
            if (trimmed == APEX_SSL_LIBRARY && sdkInt in 1..28 && !pathExists(APEX_SSL_LIBRARY) && pathExists(SYSTEM_SSL_LIBRARY)) {
                return SYSTEM_SSL_LIBRARY
            }
            return trimmed
        }

        internal fun resolveSslVersion(configured: String, androidRelease: String, sdkInt: Int = 0): String {
            val trimmed = configured.trim()
            if (trimmed.isNotEmpty()) return trimmed
            val parsed = androidRelease.substringBefore('.').trim().toIntOrNull() ?: when {
                sdkInt >= 37 -> 17
                sdkInt == 36 -> 16
                sdkInt == 35 -> 15
                sdkInt == 34 -> 14
                sdkInt in 1..33 -> 13
                else -> 17
            }
            return "boringssl_a_${parsed.coerceIn(13, 17)}"
        }
    }

    @Volatile private var process: Process? = null
    private val pidFile = File(context.filesDir, "ecapture.pid")
    private var nonCore = true
    private val ansi = Regex("\u001B\\[[;\\d]*m")
    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private fun rootProcess(command: String) = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()

    private suspend fun keepCaptureAwake(onLine: (String) -> Unit) = withContext(Dispatchers.IO) {
        val p = rootProcess("cmd deviceidle tempwhitelist -d 300000 ${quote(context.packageName)}")
        try {
            if(!p.waitFor(3, TimeUnit.SECONDS)) { p.destroy(); onLine(AppI18n.rootBatteryExemptTimeout()) }
            else if(p.exitValue() != 0) onLine(AppI18n.rootBatteryExemptFailed(p.inputStream.bufferedReader().readText().take(300)))
        } finally { p.destroy() }
    }

    suspend fun inspect(config: CaptureConfig): String = withContext(Dispatchers.IO) {
        val library = resolveLibraryPath(config.library, android.os.Build.VERSION.SDK_INT)
        require(config.binary.startsWith('/') && library.startsWith('/')) { AppI18n.rootAbsolutePathsRequired() }
        val p = rootProcess("id; uname -r; test -x ${quote(config.binary)} && echo BINARY_OK; test -r ${quote(library)} && echo LIBRARY_OK; test -r /sys/kernel/btf/vmlinux && echo BTF_OK; true")
        val output = StringBuilder()
        val reader = launch { p.inputStream.bufferedReader().useLines { lines -> lines.forEach { if(output.length < 8192) output.appendLine(it) } } }
        try {
            if(!p.waitFor(25, TimeUnit.SECONDS)) error(AppI18n.rootAuthTimeout())
            reader.join()
            check(output.contains("uid=0")) { AppI18n.rootDenied(output.toString()) }
            check(output.contains("BINARY_OK")) { AppI18n.rootBinaryNotExecutable(config.binary) }
            check(output.contains("LIBRARY_OK")) { AppI18n.rootLibraryNotReadable(library) }
            nonCore = !output.contains("BTF_OK")
            AppI18n.rootInspectSummary(output.lineSequence().drop(1).firstOrNull(), nonCore)
        } finally { p.destroy(); reader.cancel() }
    }

    suspend fun run(config: CaptureConfig, onChunk: (TlsChunk) -> Unit, onLine: (String) -> Unit): Int = withContext(Dispatchers.IO) {
        coroutineScope {
            require(config.pid.isBlank() || config.pid.toIntOrNull()?.let { it > 0 } == true) { AppI18n.rootInvalidPid() }
            val library = resolveLibraryPath(config.library, android.os.Build.VERSION.SDK_INT)
            pidFile.writeText("")
            keepCaptureAwake(onLine)
            val keepAlive = launch { while(isActive) { delay(240000); keepCaptureAwake(onLine) } }
            val port = ServerSocket(0).use { it.localPort }
            val sslVersion = resolveSslVersion(config.sslVersion, android.os.Build.VERSION.RELEASE, android.os.Build.VERSION.SDK_INT)
            val targetUid=config.targetPackage.takeIf {it.isNotBlank()}?.let {context.packageManager.getApplicationInfo(it,0).uid}
            val args = listOf(config.binary, "tls", "-m", "text", "--text-source", "hook", "--btf", if(nonCore) "2" else "1", "--mapsize", "256", "--eventaddr", "stdout", "--ecaptureq", "ws://127.0.0.1:$port/", "--libssl", library) +
                listOf("--ssl_version", sslVersion) + (if(targetUid!=null) listOf("--uid",targetUid.toString()) else emptyList()) +
                (if(config.pid.isNotBlank()) listOf("--pid", config.pid) else emptyList())
            val command = "echo \$\$ > ${quote(pidFile.absolutePath)}; exec ${args.joinToString(" ", transform = ::quote)}"
            onLine(AppI18n.rootLaunchingEngine(nonCore, sslVersion, library))
            val p = try { ProcessBuilder("su", "-c", command).start() } catch(e: Exception) { keepAlive.cancel(); throw e }
            process = p
            val discardPlaintext = launch(Dispatchers.IO) { p.inputStream.use { input -> val buffer = ByteArray(8192); while(isActive && input.read(buffer) >= 0) { } } }
            val client = OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
            var apkProcess: Process? = null
            val apkPidFile = File(context.filesDir, "apkprobes.pid").apply { writeText("") }
            val apkAdapter = launch(Dispatchers.IO) {
                var pid: Int? = null
                repeat(60) {
                    if(pid == null) { pid = runCatching { pidFile.readText().trim().toIntOrNull() }.getOrNull(); if(pid == null) delay(50) }
                }
                delay(250)
                val helper = File(context.applicationInfo.nativeLibraryDir, "libapkprobes.so")
                if(helper.canExecute() && pid != null && p.isAlive) {
                    val target = config.targetPackage.takeIf { it.isNotBlank() }?.let { context.packageManager.getApplicationInfo(it, 0) }
                    val extra = " --library " + quote(library) + " --uid " + (target?.uid ?: 0) +
                        " --pid " + (config.pid.toIntOrNull() ?: 0) + " --apks " + quote(target?.let { (listOf(it.sourceDir) + it.splitSourceDirs.orEmpty()).joinToString(":") }.orEmpty()) +
                        (target?.nativeLibraryDir?.let { " --libdir " + quote(it) } ?: "")
                    val adapter = rootProcess("echo \$\$ > ${quote(apkPidFile.absolutePath)}; exec ${quote(helper.absolutePath)} --owner $pid --parent ${android.os.Process.myPid()}$extra")
                    apkProcess = adapter
                    try { adapter.inputStream.bufferedReader().useLines { lines -> lines.forEach { if(it.startsWith("{")) {
                        if(it.contains("\"type\":\"gap\"")) onLine(AppI18n.rootCaptureGapLine())
                        else runCatching { TlsChunk.parse(it)?.let(onChunk) }.onFailure { e -> onLine(AppI18n.rootTlsDecodeError(e.message)) }
                    } else onLine("APK TLS: $it") } }
                        if(isActive && p.isAlive) { onLine(AppI18n.rootCollectorExitedLog()); stop(); error(AppI18n.rootCollectorExitedError()) }
                    } finally { adapter.destroy() }
                }
            }
            var socket: WebSocket? = null
            val subscriber = launch {
                var subscribed = false
                var attempts = 0
                while(isActive && p.isAlive && !subscribed) {
                    val opened = CompletableDeferred<Unit>()
                    val closed = CompletableDeferred<Throwable>()
                    socket = client.newWebSocket(Request.Builder().url("ws://127.0.0.1:$port/").header("Origin", "http://127.0.0.1:$port/").build(), object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            try {
                                EcaptureProtocol.LogEntry.parseFrom(bytes.toByteArray())
                                // The connection-aware native channel supplies TLS bytes; drain upstream events to avoid duplicates.
                            } catch(e: Exception) { closed.complete(e) }
                        }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if(!opened.isCompleted) opened.completeExceptionally(t) else closed.complete(t)
                        }
                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(IllegalStateException(AppI18n.rootEventChannelClosed(code, reason))) }
                    })
                    try { withTimeout(2000) { opened.await() }; subscribed = true }
                    catch(e: CancellationException) { if(!isActive) throw e; socket?.cancel(); delay(200) }
                    catch(e: Exception) { if(attempts++ % 20 == 0) onLine(AppI18n.rootWaitingEventChannel(e.message)); socket?.cancel(); delay(200) }
                    if(subscribed) {
                        onLine("ECAPTURE_CHANNEL_READY")
                        while(isActive && p.isAlive && !closed.isCompleted) delay(100)
                        if(isActive && p.isAlive && closed.isCompleted) {
                            val message = AppI18n.rootEventChannelInterrupted(closed.await().message)
                            onLine(message)
                            withContext(NonCancellable) { stop() }
                            error(message)
                        }
                    }
                }
            }
            try {
                p.errorStream.bufferedReader().useLines { lines -> lines.forEach { onLine(it.replace(ansi, "")) } }
                p.waitFor()
            } finally {
                keepAlive.cancel()
                apkAdapter.cancel()
                val adapterPid = runCatching { apkPidFile.readText().trim().toIntOrNull() }.getOrNull()
                if(adapterPid != null) withContext(NonCancellable) { runCatching { rootProcess("kill -TERM $adapterPid").let { if(!it.waitFor(2, TimeUnit.SECONDS)) it.destroy() } } }
                apkProcess?.destroy()
                apkPidFile.delete()
                subscriber.cancel()
                discardPlaintext.cancel()
                socket?.cancel()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
                if(p.isAlive) withContext(NonCancellable) { stop() }
                process = null
                pidFile.delete()
                p.destroy()
                withContext(NonCancellable) {
                    runCatching { rootProcess("cmd deviceidle tempwhitelist -r ${quote(context.packageName)}").let { if(!it.waitFor(2, TimeUnit.SECONDS)) it.destroy() } }
                }
            }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        val running = process ?: return@withContext
        var targetPid: Int? = null
        repeat(10) {
            if(targetPid == null && running.isAlive) {
                targetPid = runCatching { pidFile.readText().trim().toIntOrNull() }.getOrNull()
                if(targetPid == null) delay(50)
            }
        }
        if(targetPid != null && targetPid!! > 1 && running.isAlive) {
            rootProcess("kill -INT $targetPid").let { if(!it.waitFor(2, TimeUnit.SECONDS)) it.destroy() }
            if(!running.waitFor(3, TimeUnit.SECONDS)) rootProcess("kill -TERM $targetPid").let { if(!it.waitFor(2, TimeUnit.SECONDS)) it.destroy() }
        }
        running.destroy()
    }

    /** Force-stops and relaunches the target app via Root so fresh HTTP/2 connections establish clean HPACK state. */
    suspend fun relaunchApp(packageName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(packageName.matches(Regex("^[a-zA-Z0-9._]+$"))) { AppI18n.rootInvalidPackageName(packageName) }
            val stopProc = rootProcess("am force-stop ${quote(packageName)}")
            try {
                if (!stopProc.waitFor(5, TimeUnit.SECONDS)) error(AppI18n.rootStopAppTimeout())
            } finally { stopProc.destroy() }
            delay(250)
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                context.startActivity(launchIntent)
            } else {
                val startProc = rootProcess("monkey -p ${quote(packageName)} -c android.intent.category.LAUNCHER 1")
                try {
                    if (!startProc.waitFor(5, TimeUnit.SECONDS) || startProc.exitValue() != 0) error(AppI18n.rootStartAppFailed())
                } finally { startProc.destroy() }
            }
        }
    }
}
