package dev.utap.data

import java.security.MessageDigest
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class QrCodeEncoderTest {
    private fun digest(matrix: QrMatrix): String {
        val bytes = ByteArray(matrix.modules.size) { if (matrix.modules[it]) 1 else 0 }
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    @Test fun capacityBoundariesAndReferenceSymbols() {
        // Reference matrices from Kazuhiko Arase's QRCode (byte mode, M), independently
        // scoring its eight completed symbols. Hash one byte (0 or 1) per row-major module.
        val maxima = listOf(14, 26, 42, 62, 84, 106, 122, 152, 180, 213)
        val hashes = listOf(
            "0e2eac164d0d3442310b651a6dbfee244c2c610d23f4961a4176acc82e832b9b",
            "fd61fb04231f4cb62eea81378a2476ed64c37b3acd5aa5c51d157d350701c30c",
            "7b929c4fbef71be144ea4b81e87cc00be589c11381aee1bbc0eaac0081ced01f",
            "3ae69550f96ad682b26a4d0f755e01d545ede4760645454dee5e5b61128b37e8",
            "bb9e9f798638ad46d757ab97deb6031bf83882a37b87e9cf54c414e52313c389",
            "5f0249cabf320fa17aa518a30958fe6172e2076a824f3592db5b59026aa36278",
            "ff238b99270cdf407447ef40e96034ea3adb798a82087853bdb59ca428765098",
            "c31dd29aaa269e297428b204be38772647f351f9a6304f7e8723be49db27fd96",
            "d463d5a080fdcdea437f3883c99e61456dc7f7c94aa842e1c81ec2aab4783835",
            "468f60ed6bdfcb471de5b8f34a516ccd0c26e917944ebd05aa2af8bfd9d18abe",
        )
        maxima.forEachIndexed { index, maximum ->
            val version = index + 1
            val matrix = QrCodeEncoder.encode("a".repeat(maximum)).getOrThrow()
            val size = 17 + 4 * version
            assertEquals(size, matrix.size)
            assertEquals(size * size, matrix.modules.size)
            val minimum = 1 + (maxima.getOrNull(index - 1) ?: 0)
            assertEquals(size, QrCodeEncoder.encode("a".repeat(minimum)).getOrThrow().size)
            for ((left, top) in listOf(0 to 0, (size - 7) to 0, 0 to (size - 7))) {
                for (y in 0..6) for (x in 0..6) {
                    assertEquals(maxOf(abs(x - 3), abs(y - 3)) != 2, matrix[left + x, top + y])
                }
            }
            for (i in 8 until size - 8) {
                assertEquals(i % 2 == 0, matrix[6, i])
                assertEquals(i % 2 == 0, matrix[i, 6])
            }
            assertTrue(matrix[8, 4 * version + 9])
            assertEquals("Version $version", hashes[index], digest(matrix))
        }
    }

    @Test fun urlAndUnicodeMatchReferenceSymbols() {
        val url = "http://192.168.1.100:8899/?token=AB12CD"
        val matrix = QrCodeEncoder.encode(url).getOrThrow()
        assertArrayEquals(matrix.modules, QrCodeEncoder.encode(url).getOrThrow().modules)
        assertEquals("b434118da59d341433e0bc14ca9bf31e31625be5c0a180e846e9f8d567ceb9c0", digest(matrix))
        assertEquals("a07e4d5b97382ca841332735c6c707cab9b3851294bb832430b9e32489a34f4a",
            digest(QrCodeEncoder.encode("你好，世界").getOrThrow()))
    }

    @Test fun rejectsEmptyOrOversizeUtf8() {
        assertTrue(QrCodeEncoder.encode("").isFailure)
        assertTrue(QrCodeEncoder.encode("a".repeat(214)).isFailure)
        assertTrue(QrCodeEncoder.encode("界".repeat(71)).isSuccess)
        assertTrue(QrCodeEncoder.encode("界".repeat(71) + "a").isFailure)
    }
}
