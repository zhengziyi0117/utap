package dev.netguard.data

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** eBPF comm is a thread name. Use root procfs UID + PackageManager for app labels. */
class AppIdentityResolver(private val context: Context) {
    data class Identity(val pid: Int, val uid: Int, val packageName: String, val label: String)
    @Volatile private var processes: Map<Int, Identity> = emptyMap()
    private val labels = java.util.concurrent.ConcurrentHashMap<String, String>()
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val helper = File(context.applicationInfo.nativeLibraryDir, "libapkprobes.so").absolutePath
        val command = "exec '" + helper.replace("'", "'\\''") + "' --inventory"
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        try {
            val output = StringBuilder()
            val reader = Thread { process.inputStream.bufferedReader().useLines { lines -> lines.forEach { if(output.length < 2_000_000) output.appendLine(it) } } }.apply { start() }
            if(!process.waitFor(5, TimeUnit.SECONDS)) { process.destroy(); return@withContext }
            reader.join(1000)
            val data = JSONArray(output.toString())
            val pm = context.packageManager
            val found = mutableMapOf<Int, Identity>()
            for(i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val uid = item.getInt("uid"); if(uid < 10000) continue
                val cmd = item.getString("cmd").substringBefore(':')
                val names = pm.getPackagesForUid(uid).orEmpty()
                val packageName = names.firstOrNull { it == cmd } ?: names.firstOrNull() ?: cmd.takeIf { it.contains('.') && !it.contains('/') } ?: continue
                val label = labels.getOrPut(packageName) {
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString() }.getOrDefault(packageName)
                }
                val pid = item.getInt("pid")
                found[pid] = Identity(pid, uid, packageName, label)
            }
            processes = found
        } finally { process.destroy() }
    }
    fun identify(packet: Packet): Packet {
        val identity = processes[packet.pid] ?: packet.uid?.let { uid ->
            val pkg=context.packageManager.getPackagesForUid(uid)?.firstOrNull() ?: return@let null
            val label=labels.getOrPut(pkg) { runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg,0)).toString() }.getOrDefault(pkg) }
            Identity(packet.pid,uid,pkg,label)
        } ?: return if(packet.packageName.isNotBlank()) packet else packet.copy(app = "未知应用 · PID ${packet.pid}")
        return packet.copy(app = identity.label, uid = identity.uid, packageName = identity.packageName)
    }
}
