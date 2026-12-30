package dev.utap.ui

import androidx.compose.runtime.saveable.SaverScope
import dev.utap.data.BodyKind
import dev.utap.data.Packet
import dev.utap.data.RequestOrder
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

    @Test fun captureGroupsUseLatestTimestampEvenWhenChildrenAreOldestFirst() {
        val packets = listOf(first.copy(timestamp = 10), second.copy(timestamp = 30), third.copy(timestamp = 20))
        val filter = RequestFilter(order = RequestOrder.OLDEST)
        val groups = groupCapturePackets(filter.apply(packets), filter.order)
        assertEquals(listOf("example.org", "other.example"), groups.map { it.domain })
        assertEquals(listOf(1L, 2L), groups.first().rows.map { it.id })
        assertTrue(groups.first().hasIssues)
    }

    @Test fun captureGroupsRankBySumOfVisibleBytesAndOmitFilteredIssues() {
        val packets = listOf(first, second.copy(status = 200, truncated = false), third.copy(bytes = 220, status = 200),
            first.copy(id = 4, bytes = 5000, status = 500))
        val filter = RequestFilter(order = RequestOrder.SIZE, statuses = setOf(2))
        val groups = groupCapturePackets(filter.apply(packets), filter.order)
        assertEquals(listOf("example.org", "other.example"), groups.map { it.domain })
        assertEquals(listOf(260L, 220L), groups.map { it.bytes })
        assertFalse(groups.first().hasIssues)
        assertTrue(groups.last().hasIssues)
    }

    @Test fun emptyAndUnmeasuredCapturesHaveNoAverageLatency() {
        val empty = PacketAnalytics(emptyList())
        assertEquals(0, empty.h2Percent)
        assertNull(empty.latency)
        assertNull(PacketAnalytics(listOf(third)).latency)
    }

    @Test fun activeFilterChipsRemoveOneDimensionAndKeepSearch() {
        val query = RequestFilter(query = "feed")
        assertTrue(query.activeFilters().isEmpty())
        val filter = query.copy(
            domains = setOf("example.org"), excluded = setOf("cdn.example.org"), subdomains = true,
            protocol = "HTTP/2", kinds = setOf(BodyKind.JSON), methods = setOf("GET", "POST"),
            minStatusCode = 400, maxStatusCode = 599, order = RequestOrder.SIZE, onlyIssues = true,
        )
        val chips = filter.activeFilters().toMap()
        assertEquals(8, chips.size)
        assertEquals(filter.copy(protocol = ""), chips["HTTP/2"])
        assertEquals(filter.copy(kinds = emptySet()), chips["JSON"])
        assertEquals(filter.copy(onlyIssues = false), chips["仅看异常"])
        assertEquals(filter.copy(minStatusCode = null, maxStatusCode = null), chips["状态码 400–599"])
        assertTrue(chips.values.contains(filter.copy(domains = emptySet(), excluded = emptySet(), subdomains = false)))
        assertTrue(chips.values.all { it.query == query.query && it != filter })
    }

    @Test fun savedAppFilterRoundTripsAndLegacyFiltersStillRestore() {
        val filter = RequestFilter(
            app = "one.browser", statuses = setOf(2), domains = setOf("example.org"),
            useRegex = true, caseSensitive = true, minDurationMs = 200, maxDurationMs = 1500,
            minStatusCode = 200, maxStatusCode = 299, hideUnknownTls = true,
        )
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(RequestFilterSaver) { scope.save(filter) } as List<*>
        assertEquals(filter, RequestFilterSaver.restore(saved))
        val legacyBase = RequestFilter(app = "", statuses = setOf(2), domains = setOf("example.org"))
        assertEquals(legacyBase, RequestFilterSaver.restore(saved.take(11)))
        assertEquals(legacyBase.copy(app = "one.browser"), RequestFilterSaver.restore(saved.take(12)))
        assertEquals(filter.copy(hideUnknownTls = false), RequestFilterSaver.restore(saved.take(18)))
    }
}
