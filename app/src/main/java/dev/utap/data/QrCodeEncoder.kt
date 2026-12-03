package dev.utap.data

import kotlin.math.abs

/** Row-major modules, excluding the quiet zone. */
data class QrMatrix(val size: Int, val modules: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

object QrCodeEncoder {
    // Indexed by version. All symbols use error correction level M.
    private val capacity = intArrayOf(0, 16, 28, 44, 64, 86, 108, 124, 154, 182, 216)
    private val blocks = intArrayOf(0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
    private val parity = intArrayOf(0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26)

    fun encode(text: String): Result<QrMatrix> = runCatching {
        require(text.isNotEmpty()) { "QR text is empty" }
        require(text.length <= 213) { "QR text exceeds 213 UTF-8 bytes" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..10).firstOrNull {
            4 + countBits(it) + bytes.size * 8 <= capacity[it] * 8
        } ?: throw IllegalArgumentException("QR text exceeds 213 UTF-8 bytes")
        val words = IntArray(capacity[version])
        var offset = 0
        fun append(value: Int, length: Int) {
            for (bit in length - 1 downTo 0) {
                if (value ushr bit and 1 != 0) {
                    words[offset / 8] = words[offset / 8] or (0x80 ushr (offset % 8))
                }
                offset++
            }
        }
        append(4, 4)
        append(bytes.size, countBits(version))
        bytes.forEach { append(it.toInt(), 8) }
        // The array is zero-filled, including the terminator and byte alignment.
        val firstPad = (minOf(words.size * 8, offset + 4) + 7) / 8
        for (i in firstPad until words.size) words[i] = if ((i - firstPad) % 2 == 0) 0xEC else 0x11
        Symbol(version).encode(interleave(words, blocks[version], parity[version]))
    }

    private fun countBits(version: Int) = if (version < 10) 8 else 16

    private fun multiply(a: Int, b: Int): Int {
        var factor = a
        var product = 0
        for (bit in 0..7) {
            if (b ushr bit and 1 != 0) product = product xor factor
            factor = (factor shl 1) xor (if (factor >= 128) 0x11D else 0)
        }
        return product
    }

    private fun interleave(words: IntArray, count: Int, degree: Int): IntArray {
        // Build the monic generator polynomial with roots alpha^0 through alpha^(degree-1).
        val generator = IntArray(degree + 1)
        generator[0] = 1
        var root = 1
        repeat(degree) { power ->
            for (i in power + 1 downTo 1) generator[i] = generator[i] xor multiply(generator[i - 1], root)
            root = multiply(root, 2)
        }
        var start = 0
        val data = Array(count) { block ->
            val length = words.size / count + if (block >= count - words.size % count) 1 else 0
            words.copyOfRange(start, start + length).also { start += length }
        }
        val ecc = data.map { block ->
            val work = block.copyOf(block.size + degree)
            for (i in block.indices) {
                val lead = work[i]
                for (j in 1..degree) work[i + j] = work[i + j] xor multiply(lead, generator[j])
            }
            work.copyOfRange(block.size, work.size)
        }
        val result = IntArray(words.size + count * degree)
        var pos = 0
        for (column in data.last().indices) for (block in data) {
            if (column < block.size) result[pos++] = block[column]
        }
        for (column in 0 until degree) for (block in ecc) result[pos++] = block[column]
        return result
    }

    private class Symbol(private val version: Int) {
        private val size = 17 + 4 * version
        private val base = BooleanArray(size * size)
        private val reserved = BooleanArray(base.size)

        private fun function(x: Int, y: Int, dark: Boolean) {
            base[y * size + x] = dark
            reserved[y * size + x] = true
        }

        fun encode(words: IntArray): QrMatrix {
            drawPatterns()
            var right = size - 1
            var upwards = true
            var bit = 0
            while (right > 0) {
                if (right == 6) right--
                for (row in 0 until size) {
                    val y = if (upwards) size - 1 - row else row
                    for (x in right downTo right - 1) {
                        val index = y * size + x
                        if (reserved[index]) continue
                        base[index] = bit < words.size * 8 && words[bit / 8] and (0x80 ushr (bit % 8)) != 0
                        bit++
                    }
                }
                upwards = !upwards
                right -= 2
            }
            check(bit / 8 == words.size)
            return (0..7).map { mask ->
                drawFormat(mask)
                QrMatrix(size, BooleanArray(base.size) { i ->
                    base[i] xor (!reserved[i] && maskAt(mask, i % size, i / size))
                })
            }.minBy(::penalty)
        }

        private fun drawPatterns() {
            for (i in 0 until size) {
                function(i, 6, i % 2 == 0)
                function(6, i, i % 2 == 0)
            }
            for ((cx, cy) in listOf(3 to 3, (size - 4) to 3, 3 to (size - 4))) {
                for (dy in -4..4) for (dx in -4..4) {
                    val distance = maxOf(abs(dx), abs(dy))
                    if (cx + dx in 0 until size && cy + dy in 0 until size) {
                        function(cx + dx, cy + dy, distance != 2 && distance != 4)
                    }
                }
            }
            val last = size - 7
            val centers = when (version) {
                1 -> intArrayOf()
                in 2..6 -> intArrayOf(6, last)
                else -> intArrayOf(6, (6 + last) / 2, last)
            }
            for (cy in centers) for (cx in centers) {
                if ((cy == 6 && (cx == 6 || cx == last)) || (cx == 6 && cy == last)) continue
                for (dy in -2..2) for (dx in -2..2) {
                    function(cx + dx, cy + dy, maxOf(abs(dx), abs(dy)) != 1)
                }
            }
            drawFormat(0)
            if (version >= 7) {
                val bits = bch(version, 12, 0x1F25)
                for (i in 0 until 18) {
                    val a = size - 11 + i % 3
                    val b = i / 3
                    val dark = bits ushr i and 1 != 0
                    function(a, b, dark)
                    function(b, a, dark)
                }
            }
        }

        private fun bch(value: Int, degree: Int, polynomial: Int): Int {
            var remainder = value shl degree
            for (bit in 31 downTo degree) {
                if (remainder ushr bit and 1 != 0) remainder = remainder xor (polynomial shl (bit - degree))
            }
            return (value shl degree) or remainder
        }

        private fun drawFormat(mask: Int) {
            val bits = bch(mask, 10, 0x537) xor 0x5412 // Level M has format prefix 00.
            fun dark(i: Int) = bits ushr i and 1 != 0
            for (i in 0..5) function(8, i, dark(i))
            function(8, 7, dark(6))
            function(8, 8, dark(7))
            function(7, 8, dark(8))
            for (i in 9..14) function(14 - i, 8, dark(i))
            for (i in 0..7) function(size - 1 - i, 8, dark(i))
            for (i in 8..14) function(8, size - 15 + i, dark(i))
            function(8, size - 8, true)
        }

        private fun maskAt(mask: Int, x: Int, y: Int): Boolean = when (mask) {
            0 -> (x + y) % 2 == 0
            1 -> y % 2 == 0
            2 -> x % 3 == 0
            3 -> (x + y) % 3 == 0
            4 -> (y / 2 + x / 3) % 2 == 0
            5 -> x * y % 2 + x * y % 3 == 0
            6 -> (x * y % 2 + x * y % 3) % 2 == 0
            else -> ((x + y) % 2 + x * y % 3) % 2 == 0
        }

        private fun penalty(matrix: QrMatrix): Int {
            val dark = matrix.modules.count { it }
            var score = abs(dark * 20 - matrix.modules.size * 10) / matrix.modules.size * 10
            for (y in 1 until size) for (x in 1 until size) {
                val color = matrix[x, y]
                if (matrix[x - 1, y] == color && matrix[x, y - 1] == color && matrix[x - 1, y - 1] == color) score += 3
            }
            for (i in 0 until size) {
                score += linePenalty { matrix[it, i] }
                score += linePenalty { matrix[i, it] }
            }
            return score
        }

        private fun linePenalty(module: (Int) -> Boolean): Int {
            // Alternating light/dark runs, beginning and ending with the light border.
            val runs = IntArray(size + 2)
            var last = 0
            for (i in 0 until size) {
                if (module(i) != (last % 2 == 1)) last++
                runs[last]++
            }
            var score = 0
            for (i in 0..last) if (runs[i] >= 5) score += runs[i] - 2
            if (last % 2 == 1) last++
            runs[0] += size
            runs[last] += size
            for (i in 1 until last - 4 step 2) {
                val unit = runs[i]
                if (runs[i + 1] == unit && runs[i + 2] == 3 * unit &&
                    runs[i + 3] == unit && runs[i + 4] == unit) {
                    val before = runs[i - 1]
                    val after = runs[i + 5]
                    if (before >= 4 * unit && after >= unit) score += 40
                    if (after >= 4 * unit && before >= unit) score += 40
                }
            }
            return score
        }
    }
}
