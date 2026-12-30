package dev.utap.data

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** eBPF comm is a thread name. Use root procfs UID + PackageManager for app labels. */
class AppIdentityResolver(private val context: Context) {
    data class Identity(val pid: Int, val uid: Int, val packageName: String, val label: String)

    companion object {
        internal fun selectInventoryPackage(uid: Int, cmd: String, uidPackages: List<String>): String? {
            if (uid < 1000) return null
            val proc = cmd.substringBefore(':')
            return uidPackages.firstOrNull { it == proc }
                ?: uidPackages.firstOrNull()
                ?: proc.takeIf { uid >= 10000 && it.contains('.') && !it.contains('/') }
        }

        internal fun resolvePacketPackage(
            packetUid: Int?,
            processIdentity: Identity?,
            uidPackages: List<String>,
            preferredPackage: String,
            preferredUid: Int?,
        ): String? {
            if (preferredPackage.isNotBlank() && preferredUid != null && packetUid == preferredUid) {
                if (processIdentity != null && processIdentity.uid == preferredUid && processIdentity.packageName == preferredPackage) {
                    return preferredPackage
                }
                if (preferredPackage in uidPackages) return preferredPackage
                if (processIdentity == null && uidPackages.isEmpty()) return preferredPackage
            }
            return processIdentity?.packageName ?: uidPackages.firstOrNull()
        }
    }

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
                val uid = item.getInt("uid")
                val cmd = item.getString("cmd")
                val names = if (uid >= 1000) pm.getPackagesForUid(uid).orEmpty().toList() else emptyList()
                val packageName = selectInventoryPackage(uid, cmd, names) ?: continue
                val label = labels.getOrPut(packageName) {
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString() }.getOrDefault(packageName)
                }
                val pid = item.getInt("pid")
                found[pid] = Identity(pid, uid, packageName, label)
            }
            processes = found
        } finally { process.destroy() }
    }
    fun identify(
        packet: Packet,
        preferredPackage: String = "",
        preferredUid: Int? = null,
        preferredLabel: String = "",
    ): Packet {
        val pm = context.packageManager
        val procIdentity = processes[packet.pid]
        val resolvedUid = packet.uid ?: procIdentity?.uid
        val uidPackages = resolvedUid?.let { pm.getPackagesForUid(it).orEmpty().toList() }.orEmpty()
        val pkg = resolvePacketPackage(resolvedUid, procIdentity, uidPackages, preferredPackage, preferredUid)
            ?: return if(packet.packageName.isNotBlank()) packet else packet.copy(app = AppI18n.unknownApp(packet.pid))
        val label = labels.getOrPut(pkg) {
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
                .getOrElse { if (pkg == preferredPackage && preferredLabel.isNotBlank()) preferredLabel else pkg }
        }
        return packet.copy(app = label, uid = resolvedUid, packageName = pkg)
    }
}
