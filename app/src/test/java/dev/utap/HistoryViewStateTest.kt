package dev.utap

import dev.utap.data.CaptureSessionMeta
import dev.utap.data.Packet
import org.junit.Assert.*
import org.junit.Test

class HistoryViewStateTest {
    @Test fun viewingAnEmptyOrOverlappingHistoryDoesNotReplaceLivePackets() {
        val live = Packet(1, 1, "Live", "live.example", "/", "GET", pid = 1, bytes = 0, request = "")
        val meta = CaptureSessionMeta("session", "import", 0, 0, "", "", 1, 0, false)
        val history = live.copy(host = "history.example")
        val viewing = UiState(packets = listOf(live), activeHistorySession = meta, historyPackets = listOf(history))
        assertEquals(listOf(live), viewing.packets)
        assertEquals(listOf(history), viewing.activePackets())
        val flushed = viewing.copy(packets = listOf(live, live.copy(id = 2)), historyPackets = emptyList())
        assertTrue(flushed.activePackets().isEmpty())
        assertEquals(flushed.packets, flushed.copy(activeHistorySession = null).activePackets())
    }
}
