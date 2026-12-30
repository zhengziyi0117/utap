package dev.utap.data

import org.junit.Assert.*
import org.junit.Test

class RequestFilterTest {
    private fun p(host: String="api.bilibili.com",mime: String="application/json",status: Int?=200,method: String="GET",time: Long=1,bytes: Long=10)=Packet(id=time,timestamp=time,app="bilibili",host=host,path="/v1?q=test",method=method,status=status,protocol="HTTP/2",bytes=bytes,pid=1,request="",responseHeaders="content-type: $mime\nx-marker: yes",response="headers\n\n{\"special\":true}")
    @Test fun appFilterMatchesExactPackageAndComposesWithOtherCriteria() {
        val packet = p().copy(packageName = "tv.danmaku.bili")
        val filter = RequestFilter(app = "TV.DANMAKU.BILI")
        assertTrue(filter.matches(packet))
        assertFalse(filter.matches(packet.copy(packageName = "tv.danmaku.bili.beta")))
        assertFalse(filter.matches(packet.copy(packageName = "other", host = "tv.danmaku.bili")))
        assertFalse(filter.copy(statuses = setOf(5)).matches(packet))
        assertEquals(1, filter.count)
        assertEquals(0, filter.copy(app = "").count)
    }

    @Test fun appFilterMatchesExactDisplayLabelCaseInsensitively() {
        val filter = RequestFilter(app = "BiliBili")
        assertTrue(filter.matches(p()))
        assertFalse(filter.matches(p().copy(app = "Bilibili HD")))
        assertFalse(filter.matches(p().copy(app = "Browser", path = "/bilibili")))
        assertTrue(RequestFilter(app = " ").matches(p()))
    }
    @Test fun domainMatchingUsesHostBoundaryAndNormalizesPortCaseAndIdn() {
        val filter=RequestFilter(domains=setOf("bilibili.com"),subdomains=true)
        assertTrue(filter.matches(p("API.Bilibili.com:443")))
        assertTrue(filter.matches(p("bilibili.com.")))
        assertFalse(filter.matches(p("evilbilibili.com")))
        assertFalse(filter.matches(p("bilibili.com.attacker.test")))
        assertFalse(RequestFilter(domains=setOf("bilibili.com")).matches(p()))
        assertEquals("2001:db8::1",RequestFilter.domain("[2001:db8::1]:443"))
        assertEquals(RequestFilter.domain("例子.测试"),RequestFilter.domain("xn--fsqu00a.xn--0zwm56d"))
    }
    @Test fun includeUnionAndExclusionTakePrecedence() {
        val filter=RequestFilter(domains=setOf("bilibili.com","biliapi.net"),excluded=setOf("data.bilibili.com"),subdomains=true)
        assertTrue(filter.matches(p("grpc.biliapi.net")));assertFalse(filter.matches(p("data.bilibili.com")))
        assertFalse(filter.matches(p("a.data.bilibili.com")))
    }
    @Test fun combinesKindsStatusAndMethodWithoutTreatingEmptyRequestsAsBinary() {
        val filter=RequestFilter(kinds=setOf(BodyKind.JSON,BodyKind.XML),statuses=setOf(2,4),methods=setOf("POST"))
        assertTrue(filter.matches(p(status=404,method="POST")))
        assertFalse(filter.matches(p(method="GET")))
        assertFalse(filter.matches(p(mime="image/png",method="POST")))
        assertFalse(RequestFilter(kinds=setOf(BodyKind.BINARY)).matches(p()))
        assertTrue(RequestFilter(statuses=setOf(0)).matches(p(status=null)))
    }
    @Test fun searchScopeAndSortAreIndependent() {
        assertFalse(RequestFilter(query="special").matches(p()))
        assertTrue(RequestFilter(query="special",area=SearchArea.BODY).matches(p()))
        assertTrue(RequestFilter(query="x-marker",area=SearchArea.HEADERS).matches(p()))
        val packets=listOf(p(time=2,bytes=10),p(time=1,bytes=100))
        assertEquals(1L,RequestFilter(order=RequestOrder.SIZE).apply(packets).first().id)
        assertEquals(2L,RequestFilter().apply(packets).first().id)
    }
    @Test fun issuesIncludeTruncationAndDecodeWarnings() {
        val filter=RequestFilter(onlyIssues=true)
        assertFalse(filter.matches(p()));assertTrue(filter.matches(p().copy(truncated=true)))
        assertTrue(filter.matches(p().copy(decodingNote="缺少 HPACK 上下文")))
    }
    @Test fun regexAndCaseSensitivityRespectTheSelectedSearchArea() {
        val packet = p()
        val filter = RequestFilter(query = "^https://API[.]BILI", useRegex = true)
        assertTrue(filter.matches(packet))
        assertFalse(filter.copy(caseSensitive = true).matches(packet))
        assertFalse(filter.copy(area = SearchArea.HEADERS).matches(packet))
        assertTrue(RequestFilter(query = "X-MARKER", area = SearchArea.HEADERS).matches(packet))
        assertFalse(RequestFilter(query = "X-MARKER", area = SearchArea.HEADERS, caseSensitive = true).matches(packet))
        assertTrue(RequestFilter(query = "spec.al", area = SearchArea.BODY, useRegex = true).matches(packet))
        assertTrue(filter.regexError.isEmpty())
        assertEquals(2, filter.copy(caseSensitive = true).count)
    }

    @Test fun invalidRegexDoesNotThrowOrBecomeALiteralSearch() {
        val invalid = RequestFilter(query = "[", useRegex = true)
        assertTrue(invalid.regexError.isNotBlank())
        assertFalse(invalid.matches(p(host = "[literal")))
        assertTrue(invalid.copy(useRegex = false).matches(p(host = "[literal")))
    }

    @Test fun rangesAreInclusiveAndExcludeMissingValuesOnlyWhenConstrained() {
        val filter = RequestFilter(minDurationMs = 10, maxDurationMs = 20, minStatusCode = 201, maxStatusCode = 299)
        assertEquals(4, filter.count)
        assertTrue(filter.matches(p(status = 201).copy(durationMs = 10)))
        assertTrue(filter.matches(p(status = 299).copy(durationMs = 20)))
        assertFalse(filter.matches(p(status = 201).copy(durationMs = 9)))
        assertFalse(filter.matches(p(status = 201).copy(durationMs = 21)))
        assertFalse(filter.matches(p(status = 200).copy(durationMs = 10)))
        assertFalse(filter.matches(p(status = 300).copy(durationMs = 20)))
        assertFalse(RequestFilter(minDurationMs = 0).matches(p()))
        assertFalse(RequestFilter(maxStatusCode = 599).matches(p(status = null)))
        assertTrue(RequestFilter().matches(p(status = null)))
    }

    @Test fun hideUnknownTlsHidesOnlyOpaqueTlsRecordsAndIncrementsCount() {
        val filter = RequestFilter(hideUnknownTls = true)
        assertEquals(1, filter.count)
        assertFalse(filter.matches(p().copy(protocol = "TLS")))
        assertTrue(filter.matches(p().copy(protocol = "HTTP/1.1")))
        assertTrue(filter.matches(p().copy(protocol = "HTTP/2")))
        assertTrue(filter.matches(p().copy(protocol = "WSS")))
        assertTrue(RequestFilter().matches(p().copy(protocol = "TLS")))
    }
}
