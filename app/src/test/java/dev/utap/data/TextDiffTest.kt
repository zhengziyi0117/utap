package dev.utap.data

import org.junit.Assert.*
import org.junit.Test

class TextDiffTest {
    @Test fun identicalAndEmpty() {
        val same = TextDiff.diffLines("a\r\nb", "a\nb")
        assertEquals(listOf(DiffLine(DiffOp.EQUAL, 1, 1, "a"), DiffLine(DiffOp.EQUAL, 2, 2, "b")), same.lines)
        assertEquals(DiffStats(0, 0, 2), same.stats)
        assertFalse(same.truncated)
        assertTrue(TextDiff.diffLines("", "").lines.isEmpty())
    }

    @Test fun exactMiddleKeepsOneBasedLineNumbers() {
        val diff = TextDiff.diffLines("start\nold\nanchor\nlost\nend", "start\nnew\nextra\nanchor\nend")
        assertEquals(listOf(
            DiffLine(DiffOp.EQUAL, 1, 1, "start"), DiffLine(DiffOp.DELETE, 2, null, "old"),
            DiffLine(DiffOp.INSERT, null, 2, "new"), DiffLine(DiffOp.INSERT, null, 3, "extra"),
            DiffLine(DiffOp.EQUAL, 3, 4, "anchor"), DiffLine(DiffOp.DELETE, 4, null, "lost"),
            DiffLine(DiffOp.EQUAL, 5, 5, "end")), diff.lines)
        assertEquals(DiffStats(2, 2, 3), diff.stats)
    }

    @Test fun sharedEdgesLeaveOnlyASmallExactMiddle() {
        val prefix = "prefix\n".repeat(700)
        val suffix = "\nsuffix".repeat(700)
        val diff = TextDiff.diffLines(prefix + "a\nb\nc" + suffix, prefix + "b\nc\nd" + suffix)
        assertFalse(diff.truncated)
        assertEquals(DiffStats(1, 1, 1402), diff.stats)
        assertEquals(DiffLine(DiffOp.DELETE, 701, null, "a"), diff.lines[700])
        assertEquals(DiffLine(DiffOp.INSERT, null, 703, "d"), diff.lines[703])
    }

    @Test fun comparisonFormatsBothJsonBodies() {
        fun encoded(s: String) = BodyPreview.base64(s.toByteArray())
        val compact = encoded("""{"items":[1,2],"ok":true}""")
        val spaced = encoded("{\n \"items\" : [1, 2], \"ok\": true\n}")
        val p = Packet(id = 1, app = "", host = "example.test", path = "/", method = "GET", pid = 1,
            request = "", bytes = 25, requestBodyBase64 = compact, responseBodyBase64 = spaced)
        val compared = TextDiff.comparePackets(p, p.copy(requestBodyBase64 = spaced, responseBodyBase64 = compact))
        for (diff in listOf(compared.requestBodyDiff, compared.responseBodyDiff)) {
            assertEquals(0, diff.stats.added + diff.stats.removed)
            assertTrue(diff.stats.unchanged > 1)
        }
    }

    @Test fun largeMiddleFallsBackAndCapsOutput() {
        val left = "a\n".repeat(100_000)
        val right = "b\n".repeat(100_000)
        val diff = TextDiff.diffLines(left, right, 750)
        assertTrue(diff.truncated)
        assertEquals(750, diff.lines.size)
        assertEquals(DiffStats(375, 375, 0), diff.stats)
        val one = TextDiff.diffLines("a", "b", 1)
        assertTrue(one.truncated)
        assertEquals(1, one.lines.size)
        assertTrue(TextDiff.diffLines(left, right, 0).truncated)
    }
}
