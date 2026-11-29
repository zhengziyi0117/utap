package dev.utap.ui

import androidx.compose.runtime.saveable.SaverScope
import dev.utap.data.BodyKind
import dev.utap.data.Packet
import dev.utap.data.RequestFilter
import org.junit.Assert.*
import org.junit.Test

class PacketAnalyticsTest {
    private val first = Packet(
        id = 1, app = "Browser", packageName = "one.browser", host = "EXAMPLE.org:443", path = "/",
        method = "POST", status = 200, protocol = "HTTP/2", bytes = 200, pid = 1, durationMs = 20,
        request = "", requestHeaders = "Content-Type: application/json", responseHeaders = "Content-Type: image/png",
    )
    private val second = first.copy(
        id = 2, packageName = "two.browser", host = "example.org", status = 500, protocol = "HTTP/1.1",
        bytes = 60, durationMs = 40, truncated = true, responseHeaders = "",
    )
    private val third = first.copy(
        id = 3, packageName = "", app = "Unknown", host = "other.example", status = null, protocol = "TLS",
        bytes = 20, durationMs = null, requestHeaders = "", responseHeaders = "", decodingNote = "未识别协议",
    )

    @Test fun rankingsAndFiltersUseTheSameDomainAppAndIssueCriteria() {
        val packets = listOf(third, second, first)
        val stats = PacketAnalytics(packets)
        assertEquals(280L, stats.bytes)
        assertEquals(3, stats.count)
        assertEquals(33, stats.h2Percent)
        assertEquals(1, stats.h1)
        assertEquals(mapOf(2 to 1, 5 to 1), stats.statuses)
        assertEquals(30, stats.latency)
        assertEquals(packets.count(RequestFilter(onlyIssues = true)::matches), stats.issues)
        assertEquals(2, stats.issues)

        val domain = stats.domains.first()
        assertEquals(2, stats.domains.size)
        assertEquals(260L, domain.bytes)
        assertEquals(1, domain.issues)
        assertEquals(setOf(first, second), packets.filter(domain.filter::matches).toSet())
        assertEquals(listOf("one.browser", "two.browser", "Unknown"), stats.apps.map { it.key })
        for (row in stats.apps) assertEquals(row.count, packets.count(row.filter::matches))
        assertEquals(1, stats.apps.first().domainCount)

        assertEquals(listOf(BodyKind.IMAGE.name, BodyKind.JSON.name), stats.kinds.map { it.key })
        assertEquals(listOf(1, 1), stats.kinds.map { it.count })
    }

    @Test fun emptyAndUnmeasuredCapturesHaveNoAverageLatency() {
        val empty = PacketAnalytics(emptyList())
        assertEquals(0, empty.h2Percent)
        assertNull(empty.latency)
        assertNull(PacketAnalytics(listOf(third)).latency)
    }

    @Test fun savedAppFilterRoundTripsAndLegacyFiltersStillRestore() {
        val filter = RequestFilter(app = "one.browser", statuses = setOf(2), domains = setOf("example.org"))
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(RequestFilterSaver) { scope.save(filter) } as List<*>
        assertEquals(filter, RequestFilterSaver.restore(saved))
        assertEquals(filter.copy(app = ""), RequestFilterSaver.restore(saved.dropLast(1)))
    }
}
