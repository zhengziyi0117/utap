package dev.netguard.data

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
}
