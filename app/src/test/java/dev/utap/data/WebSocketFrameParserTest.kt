package dev.utap.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WebSocketFrameParserTest {
    // RFC 6455 section 5.7 example with a known masking key and ciphertext.
    private val maskedHello = byteArrayOf(0x81.toByte(), 0x85.toByte(), 0x37, 0xfa.toByte(),
        0x21, 0x3d, 0x7f, 0x9f.toByte(), 0x4d, 0x51, 0x58)

    private fun frame(opcode: Int, payload: ByteArray, fin: Boolean = true): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeByte(opcode or if (fin) 128 else 0)
            when (payload.size) {
                in 0..125 -> out.writeByte(payload.size)
                in 126..65535 -> {
                    out.writeByte(126)
                    out.writeShort(payload.size)
                }
                else -> {
                    out.writeByte(127)
                    out.writeLong(payload.size.toLong())
                }
            }
            out.write(payload)
        }
        return buffer.toByteArray()
    }

    @Test fun maskedClientTextSurvivesOneByteChunks() {
        val messages = mutableListOf<WebSocketMessage>()
        val decoder = WebSocketStreamDecoder(true) { 123L }
        for (b in maskedHello) decoder.feed(byteArrayOf(b)) { messages.add(it) }
        assertEquals(WebSocketMessage(123L, true, 1, "SGVsbG8=", "Hello", 5), messages.single())
    }

    @Test fun unmaskedServerTextUsesUnsigned16BitLength() {
        val text = "界".repeat(12000)
        val bytes = text.toByteArray()
        val input = frame(1, bytes)
        val messages = mutableListOf<WebSocketMessage>()
        val decoder = WebSocketStreamDecoder(false)
        for (b in input) decoder.feed(byteArrayOf(b)) { messages.add(it) }
        val message = messages.single()
        assertEquals(text, message.textPreview)
        assertEquals(bytes.size, message.byteCount)
        assertFalse(message.outgoing)
        assertArrayEquals(bytes, Base64.getDecoder().decode(message.payloadBase64))
    }

    @Test fun fragmentedTextAllowsInterleavedControlFrames() {
        val text = "a🌍z".toByteArray()
        val input = frame(1, text.copyOfRange(0, 2), fin = false) + frame(9, byteArrayOf(42)) +
            frame(0, byteArrayOf(), fin = false) + frame(10, byteArrayOf()) +
            frame(0, text.copyOfRange(2, text.size)) + frame(8, byteArrayOf(3, 0xe8.toByte()) + "Normal".toByteArray())
        val messages = mutableListOf<WebSocketMessage>()
        WebSocketStreamDecoder(false).feed(input) { messages.add(it) }
        assertEquals(listOf("PING", "PONG", "TEXT", "CLOSE"), messages.map { it.opcodeName })
        assertArrayEquals(byteArrayOf(42), Base64.getDecoder().decode(messages.first().payloadBase64))
        assertEquals("a🌍z", messages[2].textPreview)
        assertEquals("1000 Normal", messages.last().textPreview)
    }

    @Test fun capsFragmentedBinaryPayloadAndConsumesItsEntireWireLength() {
        val first = ByteArray(200000) { it.toByte() }
        val second = ByteArray(100000) { 7 }
        val messages = mutableListOf<WebSocketMessage>()
        val decoder = WebSocketStreamDecoder(false)
        decoder.feed(frame(2, first, fin = false)) { messages.add(it) }
        decoder.feed(frame(0, second) + frame(8, byteArrayOf())) { messages.add(it) }
        assertEquals(listOf(2, 8), messages.map { it.opcode })
        val binary = messages.first()
        assertEquals(300000, binary.byteCount)
        assertTrue(binary.truncated)
        assertArrayEquals((first + second).copyOf(256 * 1024), Base64.getDecoder().decode(binary.payloadBase64))
    }

    @Test fun skipsOversizedFrameUntilItsDeclaredBoundary() {
        val decoder = WebSocketStreamDecoder(false)
        val messages = mutableListOf<WebSocketMessage>()
        // 2^24 + 1 bytes. Its payload intentionally starts with plausible frame headers.
        decoder.feed(byteArrayOf(0x82.toByte(), 127, 0, 0, 0, 0, 1, 0, 0, 1)) { messages.add(it) }
        val block = ByteArray(65536) { if (it % 2 == 0) 0x81.toByte() else 0 }
        repeat(256) { decoder.feed(block) { messages.add(it) } }
        decoder.feed(byteArrayOf(0) + frame(1, "next".toByteArray())) { messages.add(it) }
        assertEquals("next", messages.single().textPreview)
    }

    private val request = "GET /chat HTTP/1.1\r\nHost: chat.test\r\nUpgrade: websocket\r\n\r\n".toByteArray()
    private val response = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: WebSocket\r\n\r\n".toByteArray()
    private fun chunk(data: ByteArray, read: Boolean, seq: Long = 1) =
        TlsChunk("chat", seq, 1, 1234, "worker", read, data)

    @Test fun upgradeDrainsBothDirectionsAndPersistsFramesOnTheHandshake() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it }) { 123L }
        val greeting = frame(1, "welcome".toByteArray())
        parser.accept(chunk(request + maskedHello, false))
        parser.accept(chunk(response + greeting, true))
        parser.accept(chunk(maskedHello, false, 2))
        val close = frame(8, byteArrayOf(3, 0xe8.toByte()))
        parser.accept(chunk(close, true, 2))
        parser.flush()
        val packet = packets.values.single()
        assertEquals("WSS", packet.protocol)
        assertEquals("/chat", packet.path)
        assertEquals(101, packet.status)
        assertTrue(packet.requestComplete && packet.responseComplete)
        assertEquals((request.size + response.size + 2 * maskedHello.size + greeting.size + close.size).toLong(), packet.bytes)
        assertEquals(listOf(true, false, true, false), packet.webSocketMessages.map { it.outgoing })
        assertEquals(listOf("Hello", "welcome", "Hello", "1000"), packet.webSocketMessages.map { it.textPreview })
        val json = JSONObject(PacketJsonCodec.encode(packet).toString())
        assertEquals(packet, PacketJsonCodec.decode(json))
        json.remove("webSocketMessages")
        assertEquals(emptyList<WebSocketMessage>(), PacketJsonCodec.decode(json).webSocketMessages)
    }

    @Test fun sequenceGapStopsOnlyTheAffectedDirection() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        parser.accept(chunk(request, false))
        parser.accept(chunk(response + byteArrayOf(0x81.toByte(), 5, 65), true))
        parser.accept(chunk(frame(1, "after gap".toByteArray()), true, 3))
        parser.accept(chunk(maskedHello, false, 2))
        parser.flush()
        val packet = packets.values.single()
        assertTrue(packet.truncated)
        assertTrue(packet.decodingNote.isNotEmpty())
        assertEquals("Hello", packet.webSocketMessages.single().textPreview)
    }

    @Test fun historyEvictsOldestMessagesByCountAndRetainedBytes() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        parser.accept(chunk(request, false))
        parser.accept(chunk(response, true))
        var seq = 2L
        repeat(201) { parser.accept(chunk(frame(1, it.toString().toByteArray()), true, seq++)) }
        parser.flush()
        val packet = packets.values.single()
        assertEquals(200, packet.webSocketMessages.size)
        assertEquals("1", packet.webSocketMessages.first().textPreview)
        val binary = frame(2, ByteArray(256 * 1024))
        repeat(5) { parser.accept(chunk(binary, true, seq++)) }
        parser.flush()
        assertEquals(listOf(2, 2, 2, 2), packets.values.single().webSocketMessages.map { it.opcode })
        assertTrue(packets.values.single().truncated)
    }
}
