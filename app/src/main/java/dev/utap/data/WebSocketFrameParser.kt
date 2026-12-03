package dev.utap.data

import java.io.ByteArrayOutputStream
import java.util.Base64

class WebSocketStreamDecoder(
    private val outgoing: Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    internal companion object {
        const val MESSAGE_LIMIT = 256 * 1024
        private const val FRAME_LIMIT = 16 * 1024 * 1024
    }

    private class Payload(val opcode: Int) {
        val bytes = ByteArrayOutputStream()
        var count = 0
    }

    private val header = ByteArray(14)
    private var headerSize = 0
    private var headerNeeded = 2
    private var remaining = 0L
    private var maskOffset = 0
    private var current: Payload? = null
    private var fragmented: Payload? = null
    private var stopped = false
    internal var skippedFrames = false
        private set

    fun feed(bytes: ByteArray, onMessage: (WebSocketMessage) -> Unit) {
        var pos = 0
        while (pos < bytes.size && !stopped) {
            if (headerSize < headerNeeded) {
                val n = minOf(headerNeeded - headerSize, bytes.size - pos)
                bytes.copyInto(header, headerSize, pos, pos + n)
                headerSize += n
                pos += n
                if (headerSize < headerNeeded) return
                if (headerNeeded == 2) {
                    val extended = when (header[1].toInt() and 127) {
                        126 -> 2
                        127 -> 8
                        else -> 0
                    }
                    headerNeeded += extended + if (header[1] < 0) 4 else 0
                    if (headerSize < headerNeeded) continue
                }
                startFrame()
                if (stopped) return
            }
            val n = minOf(remaining, (bytes.size - pos).toLong()).toInt()
            current?.let { payload ->
                val keep = minOf(n, MESSAGE_LIMIT - payload.bytes.size())
                if (header[1] >= 0) payload.bytes.write(bytes, pos, keep)
                else for (i in 0 until keep) {
                    val key = header[headerNeeded - 4 + ((maskOffset + i) and 3)]
                    payload.bytes.write(bytes[pos + i].toInt() xor key.toInt())
                }
                payload.count = minOf(Int.MAX_VALUE.toLong(), payload.count.toLong() + n).toInt()
            }
            maskOffset = (maskOffset + n) and 3
            pos += n
            remaining -= n
            if (remaining == 0L) {
                if (header[0] < 0) current?.let { onMessage(message(it)) }
                current = null
                headerSize = 0
                headerNeeded = 2
            }
        }
    }

    private fun startFrame() {
        val opcode = header[0].toInt() and 15
        val fin = header[0] < 0
        val lengthCode = header[1].toInt() and 127
        remaining = lengthCode.toLong()
        if (lengthCode >= 126) {
            remaining = 0
            val end = if (lengthCode == 126) 4 else 10
            for (i in 2 until end) remaining = (remaining shl 8) or (header[i].toLong() and 255)
        }
        // A high-bit 64-bit length is invalid and leaves no trustworthy next boundary.
        stopped = remaining < 0
        val supported = remaining in 0L..FRAME_LIMIT.toLong() && header[0].toInt() and 0x70 == 0
        maskOffset = 0
        if (opcode in 1..2 && fragmented != null) skippedFrames = true
        current = when {
            !supported -> null
            opcode == 0 -> fragmented
            opcode in 1..2 -> Payload(opcode)
            opcode in 8..10 && fin && remaining <= 125 -> Payload(opcode)
            else -> null
        }
        if (current == null) skippedFrames = true
        if (opcode in 0..2) fragmented = if (fin) null else current
    }

    private fun message(payload: Payload): WebSocketMessage {
        val bytes = payload.bytes.toByteArray()
        val preview = when {
            payload.opcode == 1 -> bytes.toString(Charsets.UTF_8)
            payload.opcode == 8 && bytes.size >= 2 -> {
                val code = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
                if (bytes.size == 2) code.toString() else "$code " + String(bytes, 2, bytes.size - 2, Charsets.UTF_8)
            }
            else -> ""
        }
        return WebSocketMessage(now(), outgoing, payload.opcode, Base64.getEncoder().encodeToString(bytes),
            preview, payload.count, payload.count > bytes.size)
    }
}
