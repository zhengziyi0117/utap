package dev.utap.data

import org.junit.Assert.*
import org.junit.Test

class HighlightRulesTest {
    private val packet = Packet(8, 1, "Demo", "API.test", "/x", "GET", 404, bytes = 0, pid = 6,
        request = "private body", requestHeaders = ":scheme: http")
    private val rule = HighlightRule("r", "api.TEST", HighlightColor.AMBER)

    @Test fun manualOverridesFirstMatchingEnabledRule() {
        val rules = listOf(rule.copy(enabled = false, color = HighlightColor.GRAY), rule,
            rule.copy(keyword = "GET", color = HighlightColor.BLUE))
        assertEquals(HighlightColor.RED, HighlightEngine.resolve(packet, mapOf(8L to HighlightColor.RED), rules))
        assertEquals(HighlightColor.AMBER, HighlightEngine.resolve(packet, emptyMap(), rules))
    }

    @Test fun matchesEachSearchFieldHonorsCaseAndSafelySkipsInvalidRegex() {
        for (text in listOf("http://api.test/x", "api.test", "/x", "get", "demo", "404")) {
            assertEquals(text, rule.color, HighlightEngine.resolve(packet, emptyMap(), listOf(rule.copy(keyword = text))))
        }
        for (r in listOf(rule.copy(caseSensitive = true), rule.copy(keyword = "[", isRegex = true),
            rule.copy(keyword = ""), rule.copy(keyword = "private body"))) {
            assertNull(HighlightEngine.resolve(packet, emptyMap(), listOf(r)))
        }
        val regex = rule.copy(isRegex = true, keyword = "^api\\.test$")
        assertEquals(regex.color, HighlightEngine.resolve(packet, emptyMap(), listOf(rule.copy(keyword = "[", isRegex = true), regex)))
        assertNull(HighlightEngine.resolve(packet, emptyMap(), listOf(regex.copy(caseSensitive = true))))
    }

    @Test fun jsonRoundTripPreservesOrderKeywordsAndFlags() {
        val rules = listOf(rule.copy(keyword = "带引号\"\n换行"), rule.copy(id = "other", enabled = false,
            isRegex = true, caseSensitive = true, color = HighlightColor.GREEN))
        assertEquals(rules, HighlightEngine.deserializeRules(HighlightEngine.serializeRules(rules)))
        assertTrue(HighlightEngine.deserializeRules("[]").isEmpty())
    }
}
