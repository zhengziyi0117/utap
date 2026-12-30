package dev.utap.data

import java.util.Base64

enum class DiffOp { EQUAL, DELETE, INSERT }
data class DiffLine(val op: DiffOp, val leftLine: Int?, val rightLine: Int?, val text: String)
data class DiffStats(val added: Int, val removed: Int, val unchanged: Int)
data class DiffResult(val lines: List<DiffLine>, val stats: DiffStats, val truncated: Boolean = false)
data class PacketComparison(
    val summaryDiff: DiffResult, val requestHeadersDiff: DiffResult, val responseHeadersDiff: DiffResult,
    val requestBodyDiff: DiffResult, val responseBodyDiff: DiffResult,
)

object TextDiff {
    private const val EXACT_LIMIT = 600

    fun diffLines(leftText: String, rightText: String, maxLines: Int = 1500): DiffResult {
        require(maxLines >= 0)
        var truncated = false
        fun read(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val lines = mutableListOf<String>()
            for (line in text.lineSequence()) {
                if (lines.size == maxLines) {
                    truncated = true
                    break
                }
                lines.add(line)
            }
            return lines
        }
        val left = read(leftText)
        val right = read(rightText)
        val lines = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        fun emit(op: DiffOp) {
            if (lines.size == maxLines) truncated = true
            else lines.add(DiffLine(op, (i + 1).takeUnless { op == DiffOp.INSERT },
                (j + 1).takeUnless { op == DiffOp.DELETE }, if (op == DiffOp.INSERT) right[j] else left[i]))
            if (op != DiffOp.INSERT) i++
            if (op != DiffOp.DELETE) j++
        }
        while (i < left.size && j < right.size && left[i] == right[j]) emit(DiffOp.EQUAL)
        var endL = left.size
        var endR = right.size
        while (endL > i && endR > j && left[endL - 1] == right[endR - 1]) {
            endL--
            endR--
        }
        val start = i
        val height = endL - start
        val width = endR - start
        if (height in 1..EXACT_LIMIT && width in 1..EXACT_LIMIT) {
            // Each cell holds at most 600. Only the non-identical middle needs a table.
            val lcs = Array(height + 1) { ShortArray(width + 1) }
            for (a in height - 1 downTo 0) for (b in width - 1 downTo 0) {
                lcs[a][b] = if (left[start + a] == right[start + b]) (1 + lcs[a + 1][b + 1]).toShort()
                    else maxOf(lcs[a + 1][b], lcs[a][b + 1])
            }
            while (i < endL && j < endR) {
                val a = i - start
                val b = j - start
                emit(when {
                    left[i] == right[j] -> DiffOp.EQUAL
                    lcs[a + 1][b] >= lcs[a][b + 1] -> DiffOp.DELETE
                    else -> DiffOp.INSERT
                })
            }
        } else {
            while (i < endL && j < endR) {
                if (left[i] == right[j]) emit(DiffOp.EQUAL)
                else {
                    emit(DiffOp.DELETE)
                    emit(DiffOp.INSERT)
                }
            }
        }
        while (i < endL) emit(DiffOp.DELETE)
        while (j < endR) emit(DiffOp.INSERT)
        while (i < left.size) emit(DiffOp.EQUAL)
        val stats = DiffStats(lines.count { it.op == DiffOp.INSERT }, lines.count { it.op == DiffOp.DELETE },
            lines.count { it.op == DiffOp.EQUAL })
        return DiffResult(lines, stats, truncated)
    }

    fun comparePackets(left: Packet, right: Packet): PacketComparison {
        fun summary(p: Packet) = listOf("App: ${p.app}", "Method: ${p.method}", "URL: ${PacketActions.url(p)}",
            "Protocol: ${p.protocol}", "Status: ${p.status ?: ""}", "Bytes: ${p.bytes}",
            "Duration (ms): ${p.durationMs ?: ""}").joinToString("\n")
        fun body(encoded: String, headers: String, decoded: Boolean): String {
            if (encoded.isEmpty()) return ""
            val raw = try {
                Base64.getDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                return AppI18n.invalidBase64BodyDiff(encoded)
            }
            val prepared = BodyPreview.prepare(raw, headers, decoded)
            if (prepared.error.isNotEmpty()) return "${prepared.error}\n${prepared.text}"
            return runCatching { BodyPreview.format(prepared, headers) }.getOrDefault(prepared.text)
        }
        return PacketComparison(diffLines(summary(left), summary(right)),
            diffLines(left.requestHeaders, right.requestHeaders), diffLines(left.responseHeaders, right.responseHeaders),
            diffLines(body(left.requestBodyBase64, left.requestHeaders, left.requestBodyDecoded),
                body(right.requestBodyBase64, right.requestHeaders, right.requestBodyDecoded)),
            diffLines(body(left.responseBodyBase64, left.responseHeaders, left.responseBodyDecoded),
                body(right.responseBodyBase64, right.responseHeaders, right.responseBodyDecoded)))
    }
}
