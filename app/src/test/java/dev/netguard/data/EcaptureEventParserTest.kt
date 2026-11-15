package dev.netguard.data

import com.google.protobuf.ByteString
import dev.netguard.UiState
import dev.netguard.proto.EcaptureProtocol
import org.junit.Assert.*
import org.junit.Test

class EcaptureEventParserTest {
    private fun event(text: String, direction: String) = EcaptureProtocol.Event.newBuilder()
        .setCaptureFormat(EcaptureProtocol.CaptureFormat.CAPTURE_FORMAT_TEXT)
        .setPayload(ByteString.copyFromUtf8(text)).setPname("real-process").setPid(42)
        .setDirection(direction).setTimestamp(1794749000).build()

    @Test fun realModeStartsEmpty() {
        assertEquals(CaptureMode.ECAPTURE, UiState().mode)
        assertTrue(UiState().packets.isEmpty())
        assertTrue(UiState().rates.all { it == 0L })
    }
    @Test fun decodesOfficialProtobufEnvelopeAndRequestPayload() {
        val captured = mutableListOf<Packet>()
        val original = event("GET /?unique-marker HTTP/1.1\r\nHost: example.com\r\n\r\n", "write")
        val envelope = EcaptureProtocol.LogEntry.newBuilder().setLogType(EcaptureProtocol.LogType.LOG_TYPE_EVENT).setEventPayload(original).build()
        val decoded = EcaptureProtocol.LogEntry.parseFrom(envelope.toByteArray())
        EcaptureEventParser(captured::add, wallTime = { 1794749000000L }).accept(decoded.eventPayload)
        val p = captured.single()
        assertEquals("example.com", p.host); assertEquals("/?unique-marker", p.path)
        assertEquals(42, p.pid); assertEquals(1794749000000L, p.timestamp)
        assertEquals(1794749000L, p.nativeTimestamp)
        assertNull(p.status); assertFalse(p.demo); assertEquals("", p.response)
    }
    @Test fun readEventsKeepResponseAndDoNotInventRequest() {
        val captured = mutableListOf<Packet>()
        EcaptureEventParser(captured::add).accept(event("HTTP/1.1 200 OK\r\n\r\nActual response", "read"))
        assertEquals(200, captured.single().status)
        assertEquals("", captured.single().request)
        assertTrue(captured.single().response.contains("Actual response"))
    }
    @Test fun skipsKeylogsAndBoundsRetainedPayload() {
        val captured = mutableListOf<Packet>()
        val parser = EcaptureEventParser(captured::add)
        parser.accept(event("secret", "read").toBuilder().setCaptureFormat(EcaptureProtocol.CaptureFormat.CAPTURE_FORMAT_KEYLOG).build())
        assertTrue(captured.isEmpty())
        parser.accept(event("a".repeat(20000), "write").toBuilder().setOriginalLength(30000).build())
        assertTrue(captured.single().truncated)
        assertEquals(16384, captured.single().request.length)
        assertEquals(30000L, captured.single().bytes)
    }
}
