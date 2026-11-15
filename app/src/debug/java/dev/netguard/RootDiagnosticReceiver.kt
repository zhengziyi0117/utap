package dev.netguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File
import java.util.concurrent.TimeUnit

/** Debug-only ADB diagnostics; restricted to callers holding the system DUMP permission. */
class RootDiagnosticReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val capture = (context.applicationContext as NetGuardApplication).capture
        when(intent.action) {
            "dev.netguard.PREVIEW_REQUESTS" -> {
                val pending=goAsync()
                Thread {try {PreviewRegression.run(context)} finally {pending.finish()}}.start()
                return
            }
            "dev.netguard.APP_LIST" -> {
                @Suppress("DEPRECATION")
                val packages=context.packageManager.getInstalledPackages(android.content.pm.PackageManager.GET_PERMISSIONS)
                @Suppress("DEPRECATION")
                val apps=context.packageManager.getInstalledApplications(0)
                val target=packages.firstOrNull {it.packageName=="com.bilibili.app.in"}
                File(context.filesDir,"app-list-diagnostic.txt").writeText("packages=${packages.size} apps=${apps.size} internet=${packages.count {it.requestedPermissions?.contains(android.Manifest.permission.INTERNET)==true}}\ntarget=${target?.packageName} applicationInfo=${target?.applicationInfo!=null} permission=${target?.requestedPermissions?.contains(android.Manifest.permission.INTERNET)} direct=${context.packageManager.checkPermission(android.Manifest.permission.INTERNET,"com.bilibili.app.in")}\n")
                return
            }
            "dev.netguard.SELECT_APP" -> { val pkg=intent.getStringExtra("package").orEmpty(); val label=runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg,0)).toString() }.getOrDefault(pkg);capture.selectApp(pkg,label);return }
            "dev.netguard.CLEAR" -> {capture.clear();return}
            "dev.netguard.TEST_REMINDER" -> {
                val tone=android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION,80)
                tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2,800)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({tone.release()},1200)
                val vibrator=context.getSystemService(android.os.Vibrator::class.java)
                vibrator?.vibrate(android.os.VibrationEffect.createOneShot(350,android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                return
            }
            "dev.netguard.START" -> { capture.toggle(); return }
            "dev.netguard.STOP" -> { capture.stop(); return }
            "dev.netguard.TEST_REQUEST" -> { capture.testRequest(); return }
            "dev.netguard.STATE" -> {
                File(context.filesDir, "capture-state.json").writeText(capture.exportJson())
                File(context.filesDir, "capture-status.txt").writeText("${capture.state.value.status}\n${capture.state.value.testResult}\n${capture.state.value.message}\n${capture.state.value.diagnostic}\n${capture.state.value.logTail}")
                return
            }
        }
        val pending = goAsync()
        Thread {
            try {
                val report = File(context.filesDir, "root-diagnostic.txt")
                report.writeText("pid=${android.os.Process.myPid()} native=${context.applicationInfo.nativeLibraryDir}\n")
                val command = if(intent.action == "dev.netguard.BILI_LIBRARIES")
                    "su -c 'for p in \$(pidof com.bilibili.app.in); do echo PID=\$p; cat /proc/\$p/status | head -10; cat /proc/\$p/maps; done'"
                else "id; echo PATH=\$PATH; command -v su; su -c 'id; uname -r; getenforce; ls -l /sys/kernel/btf/vmlinux; zcat /proc/config.gz | grep -E \"CONFIG_(BPF|UPROBE|KPROBE|DEBUG_INFO_BTF)\"'"
                val p = ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true).start()
                val reader = Thread { p.inputStream.bufferedReader().useLines { lines -> lines.forEach { report.appendText(it + "\n") } } }.apply { start() }
                if(!p.waitFor(23, TimeUnit.SECONDS)) { p.destroy(); report.appendText("TIMEOUT\n") }
                reader.join(1000)
            } catch(e: Exception) { File(context.filesDir, "root-diagnostic.txt").appendText(e.toString()) }
            finally { pending.finish() }
        }.start()
    }
}
