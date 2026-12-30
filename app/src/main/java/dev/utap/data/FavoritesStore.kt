package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class FavoriteItem(
    val id: String, val packetId: Long, val name: String, val note: String, val savedAtMs: Long, val packet: Packet,
)

class FavoritesStore(private val file: File) {
    private fun FavoriteItem.matches(p: Packet) = packetId == p.id || packet.id == p.id ||
        (p.nativeUuid.isNotBlank() && packet.nativeUuid == p.nativeUuid)

    private fun encode(items: List<FavoriteItem>): String = JSONObject().apply {
        put("favorites", JSONArray().apply {
            items.forEach { item -> put(JSONObject().apply {
                put("id", item.id)
                put("packetId", item.packetId)
                put("name", item.name)
                put("note", item.note)
                put("savedAtMs", item.savedAtMs)
                put("packet", PacketJsonCodec.encode(item.packet))
            }) }
        })
    }.toString()

    private fun decode(raw: String) = parseJsonObject(raw).getJSONArray("favorites").mapObjects {
        val packet = PacketJsonCodec.decode(it.getJSONObject("packet"))
        FavoriteItem(it.getString("id"), it.optLong("packetId", packet.id), it.getString("name"),
            it.optString("note"), it.getLong("savedAtMs"), packet)
    }

    private fun read() = if (file.exists()) decode(file.readText()).sortedByDescending { it.savedAtMs } else emptyList()
    private fun write(items: List<FavoriteItem>) = file.writeAtomically { write(encode(items)) }
    fun list(): List<FavoriteItem> = synchronized(lock) { read() }

    fun addOrUpdate(packet: Packet, name: String? = null, note: String = ""): FavoriteItem = synchronized(lock) {
        val items = read()
        val old = items.find { it.matches(packet) }
        val item = FavoriteItem(old?.id ?: UUID.randomUUID().toString(), packet.id,
            name ?: old?.name ?: "${packet.method} ${packet.host}${packet.path}", note, System.currentTimeMillis(), packet)
        write(listOf(item) + items.filterNot { it.matches(packet) })
        item
    }

    fun updateMeta(id: String, name: String, note: String): Boolean = synchronized(lock) {
        val items = read()
        if (items.none { it.id == id }) return false
        write(items.map { if (it.id == id) it.copy(name = name, note = note) else it })
        true
    }

    fun removeById(id: String): Boolean = remove { it.id == id }
    fun removeByPacket(packet: Packet): Boolean = remove { it.matches(packet) }
    private fun remove(match: (FavoriteItem) -> Boolean): Boolean = synchronized(lock) {
        val items = read()
        val keep = items.filterNot(match)
        if (keep.size == items.size) return false
        write(keep)
        true
    }

    fun isFavorited(packet: Packet): Boolean = synchronized(lock) { read().any { it.matches(packet) } }
    fun exportJson(): String = synchronized(lock) { encode(read()) }

    /** Merges a complete backup in one write. The count is the number of new favorites. */
    fun importJson(raw: String): Result<Int> = runCatching {
        val incoming = decode(raw)
        synchronized(lock) {
            val items = read().toMutableList()
            var added = 0
            for (item in incoming) {
                val index = items.indexOfFirst { it.matches(item.packet) }
                if (index >= 0) {
                    items[index] = item.copy(id = items[index].id)
                } else {
                    val id = item.id.takeUnless { id -> id.isBlank() || items.any { it.id == id } } ?: UUID.randomUUID().toString()
                    items.add(item.copy(id = id))
                    added++
                }
            }
            write(items)
            added
        }
    }.recoverCatching { throw IllegalArgumentException(AppI18n.favoritesImportFailed(it.message), it) }

    private companion object { val lock = Any() }
}
