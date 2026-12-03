package dev.utap.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FavoritesStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "private/favorites.json")
    private val p = Packet(7, 32, "Client", "example.test", "/", "POST", bytes = 19, pid = 55, request = "hello",
        nativeUuid = "capture-uuid", requestBodyBase64 = "AQID")

    @Test fun deduplicatesByPacketIdOrNonblankNativeUuidAndUpdatesRetainedSnapshot() {
        val store = FavoritesStore(file)
        val first = store.addOrUpdate(p, "original", "note")
        assertTrue(store.isFavorited(p.copy(nativeUuid = "")))
        val latest = p.copy(id = 80, status = 201)
        val updated = store.addOrUpdate(latest, note = "changed")
        assertEquals(first.id, updated.id)
        assertEquals("original", updated.name)
        assertEquals(80L, updated.packetId)
        assertEquals(listOf(updated), FavoritesStore(file).list())
        assertTrue(store.updateMeta(first.id, "renamed", "new note"))
        assertEquals(updated.copy(name = "renamed", note = "new note"), store.list().single())
        assertTrue(store.removeByPacket(p))
        assertFalse(store.isFavorited(latest))
        assertFalse(store.removeById(first.id))
    }

    @Test fun blankUuidsRemainDistinctAndListIsNewestFirst() {
        val store = FavoritesStore(file)
        val first = store.addOrUpdate(p.copy(nativeUuid = ""))
        val second = store.addOrUpdate(p.copy(id = 8, nativeUuid = ""))
        assertEquals(listOf(second, first), store.list())
        assertTrue(store.removeById(first.id))
        assertEquals(listOf(second), FavoritesStore(file).list())
    }

    @Test fun exportsAndMergesBackupsWithoutDuplicatesOrPartialWrites() {
        val store = FavoritesStore(file)
        val source = store.addOrUpdate(p, "name", "私人备注")
        val raw = store.exportJson()
        val dest = FavoritesStore(File(temp.root, "copy.json"))
        assertEquals(1, dest.importJson(raw).getOrThrow())
        assertEquals(0, dest.importJson(raw).getOrThrow())
        assertEquals(listOf(source), dest.list())
        assertEquals(listOf(p), HarImporter.import(dest.exportJson()).getOrThrow())
        val malformed = JSONObject(raw).apply { getJSONArray("favorites").put(JSONObject()) }
        assertTrue(dest.importJson(malformed.toString()).isFailure)
        assertTrue(dest.importJson("{}").isFailure)
        assertEquals(listOf(source), dest.list())
    }

    @Test fun resolvesFavoriteIdCollisionWithoutOverwritingAnUnrelatedPacket() {
        val store = FavoritesStore(file)
        val original = store.addOrUpdate(p)
        val backup = JSONObject(store.exportJson())
        val row = backup.getJSONArray("favorites").getJSONObject(0)
        val other = p.copy(id = 20, nativeUuid = "")
        row.put("packetId", other.id).put("packet", PacketJsonCodec.encode(other))
        assertEquals(1, store.importJson(backup.toString()).getOrThrow())
        assertTrue(original in store.list())
        assertEquals(2, store.list().distinctBy { it.id }.size)
    }
}
