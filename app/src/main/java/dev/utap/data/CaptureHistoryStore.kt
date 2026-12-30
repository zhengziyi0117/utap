package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

enum class HistoryRetention(val days: Int) {
    MANUAL(0), DAYS_7(7), DAYS_30(30), FOREVER(-1);

    val label: String get() = when (this) {
        MANUAL -> AppI18n.pick("Manual only", "手动保存", "手動儲存", "手動保存")
        DAYS_7 -> AppI18n.pick("Keep 7 days", "自动保留 7 天", "自動保留 7 天", "7 日間保持")
        DAYS_30 -> AppI18n.pick("Keep 30 days", "自动保留 30 天", "自動保留 30 天", "30 日間保持")
        FOREVER -> AppI18n.pick("Keep forever", "自动永久保留", "自動永久保留", "無期限保持")
    }
}

data class CaptureSessionMeta(
    val id: String, val name: String, val createdAtMs: Long, val updatedAtMs: Long,
    val targetLabel: String, val targetPackage: String, val packetCount: Int,
    val totalBytes: Long, val autoSaved: Boolean,
)

private fun File.replaceWith(source: File) {
    Files.move(source.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

internal fun File.writeAtomically(block: Writer.() -> Unit) {
    val parent = absoluteFile.parentFile!!
    Files.createDirectories(parent.toPath())
    val tmp = File.createTempFile(".utap-", ".tmp", parent)
    try {
        tmp.outputStream().use { stream ->
            val writer = stream.bufferedWriter()
            writer.block()
            writer.flush()
            stream.fd.sync()
        }
        replaceWith(tmp)
    } finally {
        tmp.delete()
    }
}

class CaptureHistoryStore(private val baseDir: File) {
    private val index = File(baseDir, "sessions.json")
    private val transaction = File(baseDir, ".pending.json")
    private val stagedPackets = File(baseDir, ".pending-packets")

    private fun packetFile(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9_-]+"))) { AppI18n.historyInvalidId() }
        return File(baseDir, "session_$id.json")
    }

    private fun CaptureSessionMeta.json() = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("createdAtMs", createdAtMs)
        put("updatedAtMs", updatedAtMs)
        put("targetLabel", targetLabel)
        put("targetPackage", targetPackage)
        put("packetCount", packetCount)
        put("totalBytes", totalBytes)
        put("autoSaved", autoSaved)
    }

    // Once this journal is published, reopening the store finishes BOTH file replacements.
    // Until then the old index and packet file remain readable.
    private fun finishTransaction() {
        if (!transaction.exists()) return
        val pending = parseJsonObject(transaction.readText())
        if (pending.has("packetId") && stagedPackets.exists()) {
            packetFile(pending.getString("packetId")).replaceWith(stagedPackets)
        }
        index.writeAtomically { write(pending.getJSONObject("index").toString()) }
        val removed = pending.getJSONArray("removed")
        for (i in 0 until removed.length()) Files.deleteIfExists(packetFile(removed.getString(i)).toPath())
        Files.delete(transaction.toPath())
    }

    private fun commit(sessions: List<CaptureSessionMeta>, removed: List<String> = emptyList(), packetId: String? = null) {
        val pending = JSONObject().apply {
            put("index", JSONObject().put("sessions", JSONArray().apply { sessions.forEach { put(it.json()) } }))
            put("removed", JSONArray(removed))
            put("packetId", packetId)
        }
        transaction.writeAtomically { write(pending.toString()) }
        finishTransaction()
    }

    private fun readIndex(): List<CaptureSessionMeta> {
        finishTransaction()
        if (!index.exists()) return emptyList()
        return parseJsonObject(index.readText()).getJSONArray("sessions").mapObjects {
            CaptureSessionMeta(it.getString("id"), it.getString("name"), it.getLong("createdAtMs"), it.getLong("updatedAtMs"),
                it.getString("targetLabel"), it.getString("targetPackage"), it.getInt("packetCount"),
                it.getLong("totalBytes"), it.getBoolean("autoSaved"))
        }.sortedByDescending { it.updatedAtMs }
    }

    fun listSessions(): List<CaptureSessionMeta> = synchronized(lock) { readIndex() }

    fun saveSession(
        name: String, targetLabel: String, targetPackage: String, packets: List<Packet>,
        autoSaved: Boolean, existingId: String? = null,
    ): CaptureSessionMeta = synchronized(lock) {
        val sessions = readIndex()
        val old = existingId?.let { id -> sessions.firstOrNull { it.id == id } ?: error(AppI18n.historyNotFound()) }
        val now = System.currentTimeMillis()
        val meta = CaptureSessionMeta(old?.id ?: UUID.randomUUID().toString(), name, old?.createdAtMs ?: now, now,
            targetLabel, targetPackage, packets.size, packets.sumOf { it.bytes }, autoSaved)
        val others = sessions.filterNot { it.id == meta.id }
        val removed = if (others.size >= MAX_SESSIONS) {
            listOf(others.lastOrNull { it.autoSaved }?.id ?: error(AppI18n.historyFull()))
        } else emptyList()
        packetFile(meta.id) // Validate before publishing the transaction.
        stagedPackets.writeAtomically {
            write("{\"events\":[")
            packets.forEachIndexed { i, packet ->
                if (i > 0) write(",")
                write(PacketJsonCodec.encode(packet).toString())
            }
            write("]}")
        }
        commit(listOf(meta) + others.filterNot { it.id in removed }, removed, meta.id)
        meta
    }

    fun loadSessionPackets(id: String): Result<List<Packet>> = runCatching {
        synchronized(lock) {
            check(readIndex().any { it.id == id }) { AppI18n.historyNotFound() }
            PacketJsonCodec.decodeAll(parseJsonObject(packetFile(id).readText()).getJSONArray("events"))
        }
    }

    fun renameSession(id: String, newName: String): Boolean = synchronized(lock) {
        val sessions = readIndex()
        val old = sessions.find { it.id == id } ?: return false
        if (newName.isBlank()) return false
        commit(listOf(old.copy(name = newName, updatedAtMs = System.currentTimeMillis())) + sessions.filterNot { it == old })
        true
    }

    fun deleteSession(id: String): Boolean = synchronized(lock) {
        val sessions = readIndex()
        if (sessions.none { it.id == id }) return false
        commit(sessions.filterNot { it.id == id }, listOf(id))
        true
    }

    fun pruneExpired(retention: HistoryRetention, nowMs: Long = System.currentTimeMillis()) {
        if (retention.days <= 0) return
        synchronized(lock) {
            val cutoff = nowMs - retention.days * 86_400_000L
            val (expired, keep) = readIndex().partition { it.autoSaved && it.updatedAtMs <= cutoff }
            if (expired.isNotEmpty()) commit(keep, expired.map { it.id })
        }
    }

    private companion object {
        const val MAX_SESSIONS = 100
        val lock = Any()
    }
}
