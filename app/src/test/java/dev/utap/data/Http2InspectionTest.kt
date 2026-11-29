package dev.utap.data

import org.junit.Assert.*
import org.junit.Test

class Http2InspectionTest {
    private fun frame(type: Int, flags: Int, stream: Int, body: ByteArray) = byteArrayOf(
        (body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte(), type.toByte(), flags.toByte(),
        (stream shr 24).toByte(), (stream shr 16).toByte(), (stream shr 8).toByte(), stream.toByte()) + body
    private fun literal(index: Int, value: String) = byteArrayOf(index.toByte(), value.length.toByte()) + value.toByteArray()

    @Test fun readsRealHttp2PseudoHeaders() {
        val block = byteArrayOf(0x82.toByte(), 0x87.toByte()) + literal(1, "api.example.com") + literal(4, "/v1/feed")
        val result = Http2Inspection.inspect(frame(1, 5, 1, block))!!
        assertEquals("api.example.com", result.host); assertEquals("/v1/feed", result.path); assertEquals("GET", result.method)
        assertTrue(result.headerText.contains(":authority: api.example.com"))
    }
    @Test fun cannotGuessMissingDynamicHpackState() {
        val result = Http2Inspection.inspect(frame(1, 5, 3, byteArrayOf(0xff.toByte(), 0x01)))!!
        assertNull(result.host); assertNull(result.path)
        assertTrue(result.headerText.contains("压缩上下文"))
    }
    @Test fun refusesHttp1AndIncompleteFrames() {
        assertNull(Http2Inspection.inspect("HTTP/1.1 200 OK\r\n".toByteArray()))
        assertNull(Http2Inspection.inspect(byteArrayOf(0,0,99,1,4,0,0,0,1)))
    }
    @Test fun decodesHeadersAfterConnectionPrefaceAndSettings() {
        val bytes = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray() + frame(4,0,0,byteArrayOf()) + frame(1,5,1,byteArrayOf(0x88.toByte()))
        val result = Http2Inspection.inspect(bytes)!!
        assertEquals(200, result.status)
    }

    @Test fun describesExtensionsAndContinuesThroughTheirPayloads() {
        val frames = frame(10, 0, 1, byteArrayOf(0, 0)) + frame(12, 0, 0, byteArrayOf()) +
            frame(16, 0, 0, byteArrayOf(0, 0, 0, 1)) + frame(222, 0, 0, ByteArray(13)) +
            frame(1, 5, 3, byteArrayOf(0x82.toByte()) + literal(1, "extensions.test"))
        val result = Http2Inspection.inspect(frames)!!
        for (name in listOf("ALTSVC", "ORIGIN", "PRIORITY_UPDATE", "EXTENSION 222")) {
            assertTrue(result.headerText.contains(name))
        }
        assertEquals("extensions.test", result.host)
        assertEquals(3, result.stream)
    }

    @Test fun rejectsInvalidCoreLengthsStreamsAndNonemptySettingsAck() {
        val invalid = listOf(frame(2, 0, 1, ByteArray(4)), frame(3, 0, 1, ByteArray(5)),
            frame(4, 1, 0, ByteArray(6)), frame(6, 0, 0, ByteArray(7)),
            frame(7, 0, 0, ByteArray(4)), frame(8, 0, 0, ByteArray(5)),
            frame(0, 0, 0, byteArrayOf()), frame(9, 4, 0, byteArrayOf()))
        for (bytes in invalid) assertNull(Http2Inspection.inspect(bytes))
    }
}
