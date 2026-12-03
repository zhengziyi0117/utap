package dev.utap.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class CaptureHistoryStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "history")
    private val store get() = CaptureHistoryStore(dir)
    private val p = Packet(7, 123, "应用", "local.test", "/a", "GET", bytes = 21, pid = 3, request = "")
    private fun save(name: String, auto: Boolean = false) = store.saveSession(name, "应用", "local.test", listOf(p), auto)

    @Test fun persistsListsUpdatesRenamesAndDeletesAcrossInstances() {
        val a = save("第一")
        val b = save("第二", true)
        assertEquals(listOf(b, a), store.listSessions())
        assertEquals(listOf(p), store.loadSessionPackets(a.id).getOrThrow())
        val edit = store.saveSession("编辑", a.targetLabel, a.targetPackage, listOf(p, p.copy(id = 2)), false, a.id)
        assertEquals(a.createdAtMs, edit.createdAtMs)
        assertEquals(2, edit.packetCount)
        assertEquals(42L, edit.totalBytes)
        assertEquals(edit, store.listSessions().first())
        assertTrue(store.renameSession(a.id, "新名称"))
        assertEquals("新名称", store.listSessions().first().name)
        assertEquals(listOf(7L, 2L), store.loadSessionPackets(a.id).getOrThrow().map { it.id })
        assertTrue(store.deleteSession(a.id))
        assertFalse(store.deleteSession(a.id))
        assertFalse(store.renameSession(a.id, "已删除"))
        assertTrue(store.loadSessionPackets(a.id).isFailure)
        assertEquals(setOf("sessions.json", "session_${b.id}.json"), dir.list()!!.toSet())
        assertEquals(1, JSONObject(File(dir, "sessions.json").readText()).getJSONArray("sessions").length())
    }

    @Test fun interruptedPacketReplacementFinishesBeforeIndexIsRead() {
        val a = save("original")
        val packetFile = File(dir, "session_${a.id}.json")
        // A directory prevents the atomic packet rename after the journal has been published.
        assertTrue(packetFile.delete())
        assertTrue(packetFile.mkdir())
        assertTrue(runCatching { store.saveSession("updated", "", "", emptyList(), false, a.id) }.isFailure)
        assertTrue(packetFile.delete())
        val reopened = store
        val meta = reopened.listSessions().single()
        assertEquals("updated", meta.name)
        assertEquals(0, meta.packetCount)
        assertTrue(reopened.loadSessionPackets(meta.id).getOrThrow().isEmpty())
        assertEquals(setOf("sessions.json", packetFile.name), dir.list()!!.toSet())
    }

    @Test fun concurrentSavesAcrossStoreInstancesKeepEveryIndexEntry() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val ids = pool.invokeAll((1..12).map { i -> Callable { save("save $i").id } }).map { it.get() }.toSet()
            assertEquals(ids, store.listSessions().map { it.id }.toSet())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun retentionUsesLastUpdateAndOnlyExpiresAutomaticSaves() {
        val manual = save("manual")
        val auto = save("auto", true)
        val day = 86400000L
        for (policy in listOf(HistoryRetention.FOREVER, HistoryRetention.MANUAL)) {
            store.pruneExpired(policy, auto.updatedAtMs + 365 * day)
            assertEquals(2, store.listSessions().size)
        }
        store.pruneExpired(HistoryRetention.DAYS_30, auto.updatedAtMs + 29 * day)
        assertEquals(2, store.listSessions().size)
        store.pruneExpired(HistoryRetention.DAYS_7, auto.updatedAtMs + 7 * day - 1)
        assertEquals(2, store.listSessions().size)
        store.pruneExpired(HistoryRetention.DAYS_7, auto.updatedAtMs + 7 * day)
        assertEquals(listOf(manual), store.listSessions())
        val later = save("later", true)
        store.pruneExpired(HistoryRetention.DAYS_30, later.updatedAtMs + 30 * day)
        assertEquals(listOf(manual), store.listSessions())
        assertFalse(File(dir, "session_${later.id}.json").exists())
    }

    @Test fun capacityEvictsOldestAutomaticSessionAndProtectsManualSaves() {
        val manual = save("manual")
        val oldest = save("oldest auto", true)
        repeat(99) { save("auto $it", true) }
        val rows = store.listSessions()
        assertEquals(100, rows.size)
        assertTrue(manual in rows)
        assertFalse(oldest in rows)
        assertFalse(File(dir, "session_${oldest.id}.json").exists())
    }

    @Test fun corruptIndexIsNeverReplacedWithAnEmptyLibrary() {
        val a = save("manual")
        val index = File(dir, "sessions.json")
        index.writeText("{")
        assertTrue(runCatching { save("again") }.isFailure)
        assertEquals("{", index.readText())
        assertTrue(File(dir, "session_${a.id}.json").exists())
    }
}
