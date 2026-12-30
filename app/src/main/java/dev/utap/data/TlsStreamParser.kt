package dev.utap.data

import okio.Buffer
import java.io.ByteArrayOutputStream
import java.util.Base64

/** Bounded reassembly keyed by pid + SSL* + SSL lifetime, then HTTP/2 stream ID. */
class TlsStreamParser(private val emit: (Packet) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    companion object {
        const val BODY_LIMIT = 524288
        const val RAW_LIMIT = 65536
        private val PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray()
        private const val FRAME_LIMIT = 4 * 1024 * 1024
    }
    private class Direction {
        var pending = byteArrayOf(); var protocol = 0; var seq = 0L
        val frames = Buffer()
        var maxFrameSize: Int? = null
        // A capture starting mid-connection may have missed a larger negotiated limit.
        fun frameLimit(startSeen: Boolean) = maxFrameSize ?: if (startSeen) 16384 else FRAME_LIMIT
        val decoder = Http2HeaderDecoder(); var known = false
        var block: ByteArrayOutputStream? = null; var blockStream = 0; var blockTarget = 0; var blockPush = false; var blockEnd = false
        var note = ""
        var http1: Http1State? = null

        fun loseContext(reason: String) {
            block = null
            known = false
            decoder.reset()
            note = reason
        }

        fun loseBytes(reason: String) {
            pending = byteArrayOf()
            frames.clear()
            loseContext(reason)
        }
    }
    private class Connection {
        val write = Direction()
        val read = Direction()
        var startSeen = false
        var isHttp2 = false
        var sni = ""
        var peer = ""
        val requests = java.util.ArrayDeque<Http1Message>()
        var webSocketMessage: Http1Message? = null
        var wsWrite: WebSocketStreamDecoder? = null
        var wsRead: WebSocketStreamDecoder? = null
        var opaqueRead: Http1Message? = null
        var opaqueWrite: Http1Message? = null
    }
    private class Http1Message(val initial: Packet, val startTime: Long) {
        var resolvedHost: String = initial.host
        val wsMessages = mutableListOf<WebSocketMessage>()
        var wsTotalBytes = 0
        var isWebSocket = false
        var req=""; var resp=""; val reqBody=ByteArrayOutputStream();val respBody=ByteArrayOutputStream();val raw=ByteArrayOutputStream()
        var bytes=0L;var reqEnd=false;var respEnd=false;var truncated=false;var note="";var status: Int?=null;var durationMs: Int?=null
    }
    private class Http1State(val message: Http1Message,var remaining: Long?,val chunked: Boolean) { var chunkRemaining=-1; var chunkCrlf=false;var trailers=false }
    private val dirtyHttp1=linkedMapOf<Long,Http1Message>()
    private val dirtyHttp2=linkedMapOf<String,Message>()
    @Synchronized fun flush() {
        val pending1=dirtyHttp1.values.toList();dirtyHttp1.clear();pending1.forEach(::publishHttp1)
        val pending2=dirtyHttp2.values.toList();dirtyHttp2.clear();pending2.forEach(::publish)
    }
    private class Message(val initial: Packet, val startTime: Long) {
        var sni = ""
        var peer = ""
        val requestHeaders = linkedMapOf<String, String>(); val responseHeaders = linkedMapOf<String, String>()
        val requestBody = ByteArrayOutputStream(); val responseBody = ByteArrayOutputStream(); val raw = ByteArrayOutputStream()
        var bytes = 0L; var requestEnd = false; var responseEnd = false; var truncated = false; var note = ""; var durationMs: Int? = null

        fun addNote(detail: String) {
            if (detail.isNotBlank() && note.length < 2048 && note.lineSequence().none { it == detail }) {
                note = if (note.isEmpty()) detail else "$note\n$detail"
            }
        }
    }
    private var sequence = System.currentTimeMillis()
    private val connections = LinkedHashMap<String, Connection>(64, 0.75f, true)
    private val messages = LinkedHashMap<String, Message>(64, 0.75f, true)
    @Synchronized fun gap() {
        flush()
        connections.values.forEach { c ->
            c.webSocketMessage?.let { m ->
                loseWebSocketDirection(c, true)
                loseWebSocketDirection(c, false)
                dirtyHttp1.remove(m.initial.id)
                publishHttp1(m)
            }
            listOf(c.read,c.write).forEach { it.http1?.message?.let {m -> m.truncated=true;m.note=AppI18n.tlsCaptureGap();publishHttp1(m)};it.http1=null; it.loseBytes(AppI18n.tlsGapHpackNote()) }
        }
    }
    @Synchronized fun accept(chunk: TlsChunk) {
        val c = connections.getOrPut(chunk.connection) { Connection() }
        if(chunk.sni.isNotBlank()) c.sni = chunk.sni
        if(chunk.peer.isNotBlank()) c.peer = chunk.peer
        val connFallback = c.sni.ifBlank { c.peer }
        if (connFallback.isNotBlank()) {
            listOfNotNull(c.opaqueRead, c.opaqueWrite).forEach { m ->
                if (AppI18n.isUnknownHost(m.resolvedHost)) {
                    m.resolvedHost = connFallback
                    dirtyHttp1[m.initial.id] = m
                }
            }
        }
        if(connections.size > 512) connections.remove(connections.keys.first())
        val d = if(chunk.read) c.read else c.write
        if (d.protocol == 3) {
            if (chunk.sequence != d.seq + 1) loseWebSocketDirection(c, chunk.read)
            d.seq = chunk.sequence
            acceptWebSocket(c, chunk.read, chunk.data)
            if (chunk.original > chunk.data.size) loseWebSocketDirection(c, chunk.read)
            return
        }
        if(chunk.sequence != d.seq+1) {
            d.http1?.message?.let {it.truncated=true;it.note=AppI18n.tlsHttp1GapBodyNote();publishHttp1(it);dirtyHttp1.remove(it.initial.id)}
            d.http1=null
            d.loseBytes(AppI18n.tlsOrderGapHpackReset())
        }
        d.seq = chunk.sequence
        if(chunk.started) c.startSeen=true
        if (chunk.data.isEmpty() && chunk.original > 0) {
            val reason = AppI18n.tlsReadFailed(chunk.original)
            d.http1?.message?.let { m ->
                m.truncated = true
                m.note = reason
                publishHttp1(m)
                dirtyHttp1.remove(m.initial.id)
            }
            d.http1 = null
            val tail = if (d.protocol == 2) d.frames.readByteArray() else d.pending
            recordOpaque(c, chunk, tail, reason)
            d.loseBytes(reason)
            return
        }
        if (d.protocol != 2) d.pending += chunk.data
        if (d.protocol == 0) {
            val matchesPreface = (0 until minOf(d.pending.size, PREFACE.size)).all { d.pending[it] == PREFACE[it] }
            if (matchesPreface && d.pending.size < PREFACE.size) {
                if (chunk.original > chunk.data.size) d.loseBytes(AppI18n.tlsGapPrefaceIncomplete())
                return
            }
            if (matchesPreface) {
                c.startSeen = true
                c.isHttp2 = true
                d.pending = d.pending.copyOfRange(PREFACE.size, d.pending.size)
                promotePeerToHttp2(c, chunk.read)
            }
            if (!c.isHttp2 && d.pending.size < 9) {
                if (chunk.original > chunk.data.size) d.loseBytes(AppI18n.tlsGapStartIncomplete())
                return
            }
            if (!c.isHttp2) {
                val prefacePos = if (!chunk.read) findPrefaceOffset(d.pending) else -1
                if (prefacePos > 0) {
                    recordOpaque(c, chunk, d.pending.copyOfRange(0, prefacePos), AppI18n.http2FrameResync())
                    c.startSeen = true
                    c.isHttp2 = true
                    d.pending = d.pending.copyOfRange(prefacePos + PREFACE.size, d.pending.size)
                    promotePeerToHttp2(c, chunk.read)
                } else {
                    val b = d.pending
                    val type = b[3].toInt() and 255
                    c.isHttp2 = recognizableFrameType(type) && validFrameHeader(u24(b, 0), type,
                        b[4].toInt(), ((b[5].toInt() and 127) shl 24) or u24(b, 6), d.frameLimit(c.startSeen))
                    if (c.isHttp2) promotePeerToHttp2(c, chunk.read)
                }
            }
            d.protocol = if (c.isHttp2) 2 else 1
            if (d.protocol == 2) {
                d.frames.write(d.pending)
                d.pending = byteArrayOf()
            }
        } else if (d.protocol == 2) {
            d.frames.write(chunk.data)
        }
        if (d.protocol == 1) {
            acceptHttp1(d, c, chunk)
            if (d.pending.size > BODY_LIMIT) {
                d.http1?.message?.let { m ->
                    m.truncated = true
                    m.note = AppI18n.http1BufferExceeded()
                    dirtyHttp1[m.initial.id] = m
                }
                d.http1 = null
                recordOpaque(c, chunk, d.pending, AppI18n.http1BufferExceeded())
                d.loseBytes(AppI18n.http1BufferExceeded())
            }
            return
        }
        d.known = c.startSeen && d.note.isBlank()
        val frames = d.frames
        while (frames.size >= 9) {
            if (!chunk.read && startsWithPreface(frames)) {
                frames.skip(PREFACE.size.toLong())
                c.startSeen = true
                d.decoder.reset()
                d.block = null
                d.note = ""
                d.known = true
                promotePeerToHttp2(c, false)
                continue
            }
            fun octet(i: Long) = frames[i].toInt() and 255
            val length = (octet(0) shl 16) or (octet(1) shl 8) or octet(2)
            val type = octet(3)
            val flags = octet(4)
            val stream = ((octet(5) and 127) shl 24) or (octet(6) shl 16) or (octet(7) shl 8) or octet(8)
            if (!validFrameHeader(length, type, flags, stream, d.frameLimit(c.startSeen))) {
                val raw = frames.readByteArray()
                val prefacePos = if (!chunk.read) findPrefaceOffset(raw) else -1
                if (prefacePos > 0) {
                    recordOpaque(c, chunk, raw.copyOfRange(0, prefacePos), AppI18n.http2FrameResync())
                    c.startSeen = true
                    d.decoder.reset()
                    d.block = null
                    d.note = ""
                    d.known = true
                    promotePeerToHttp2(c, false)
                    frames.write(raw, prefacePos + PREFACE.size, raw.size - prefacePos - PREFACE.size)
                    continue
                }
                val resync = findHttp2ResyncOffset(raw, d.frameLimit(c.startSeen))
                if (resync > 0) {
                    d.loseContext(AppI18n.http2FrameResync())
                    recordOpaque(c, chunk, raw.copyOfRange(0, resync), d.note)
                    frames.write(raw, resync, raw.size - resync)
                    continue
                }
                d.loseBytes(AppI18n.http2InvalidFrameHeader())
                recordOpaque(c, chunk, raw, d.note)
                return
            }
            if (frames.size < 9L + length) break
            if (d.block != null && (type != 9 || stream != d.blockStream)) {
                d.loseContext(AppI18n.http2MissingContinuation())
            }
            if (type == 4 && flags and 1 == 0) {
                frames.skip(9)
                applySettings(frames, length, if (chunk.read) c.write else c.read)
                continue
            }
            if (type != 0 && type != 1 && type != 3 && type != 5 && type != 9) {
                frames.skip(9L + length)
                continue
            }
            val raw = frames.readByteArray(9L + length)
            val body = raw.copyOfRange(9, raw.size)
            val padStart=if(flags and 8 != 0) 1 else 0
            val targetStream=if(type==9 && d.block!=null) d.blockTarget else if(type==5 && body.size>=padStart+4) ((body[padStart].toInt() and 127) shl 24) or u24(body,padStart+1) else stream
            val key="${chunk.connection}/$targetStream"
            val m=messages.getOrPut(key) { Message(Packet(id=sequence++, timestamp=now(), app="PID ${chunk.pid}",pid=chunk.pid,uid=chunk.uid,
                host=AppI18n.unknownHost(),path="HTTP/2 stream $targetStream",method="H2",protocol="HTTP/2",bytes=0,request="",connectionId=chunk.connection,streamId=targetStream,threadName=chunk.thread,nativeTimestamp=chunk.nativeTime), now()) }
            if (messages.size > 1024) {
                val eldest = messages.keys.first()
                messages.remove(eldest)
                dirtyHttp2.remove(eldest)?.let(::publish)
            }
            if (c.sni.isNotBlank()) m.sni = c.sni
            if (c.peer.isNotBlank()) m.peer = c.peer
            m.bytes+=raw.size; append(m.raw,raw,RAW_LIMIT); if(chunk.original>chunk.data.size) m.truncated=true
            if (m.note.isBlank()) m.addNote(d.note)
            val padded = flags and 8 != 0
            val padding=if(padded && body.isNotEmpty()) body[0].toInt() and 255 else 0
            val start=if(padded) 1 else 0
            var immediate = true
            when(type) {
                0 -> {
                    if(start<=body.size-padding) {
                        val bytes=body.copyOfRange(start,body.size-padding)
                        val target=if(chunk.read) m.responseBody else m.requestBody
                        if(target.size()+bytes.size>BODY_LIMIT) m.truncated=true
                        append(target,bytes,BODY_LIMIT)
                    } else m.addNote(AppI18n.http2InvalidDataPadding())
                    if(flags and 1 != 0) {
                        if(chunk.read) { m.responseEnd=true; m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt() }
                        else m.requestEnd=true
                    } else {
                        if(chunk.read && m.durationMs==null) m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt()
                        immediate = false
                    }
                }
                1,5 -> {
                    val headerStart=start+(if(flags and 32 != 0 && type==1) 5 else 0)+(if(type==5) 4 else 0)
                    if(headerStart<=body.size-padding && body.size-padding-headerStart<=131072) {
                        d.block=ByteArrayOutputStream().apply { write(body,headerStart,body.size-padding-headerStart) }
                        d.blockStream=stream; d.blockTarget=targetStream; d.blockPush=type==5; d.blockEnd=type==1 && flags and 1 != 0
                        if(flags and 4 != 0) decode(d,m,chunk)
                    } else {
                        d.loseContext(AppI18n.http2InvalidHeadersBlock())
                        m.addNote(d.note)
                    }
                }
                9 -> {
                    if(d.block != null && d.blockStream==stream && d.block!!.size()+body.size<=131072) {
                        d.block!!.write(body)
                        if(flags and 4 != 0) decode(d,m,chunk)
                    } else {
                        d.loseContext(AppI18n.http2ContinuationError())
                        m.addNote(d.note)
                    }
                }
                3 -> { m.addNote(AppI18n.http2RstStream()); if(chunk.read) { m.responseEnd=true; m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt() } else m.requestEnd=true }
            }
            if(immediate) { dirtyHttp2.remove(key); publish(m) } else dirtyHttp2[key]=m
        }
        if(chunk.original>chunk.data.size) {
            val tail = frames.readByteArray()
            d.loseBytes(AppI18n.tlsMissingHpackBytes(chunk.original - chunk.data.size))
            if (tail.isNotEmpty() || chunk.data.isEmpty()) recordOpaque(c, chunk, tail, d.note)
        }
    }
    private fun applySettings(frames: Buffer, length: Int, peer: Direction) {
        repeat(length / 6) {
            val id = frames.readShort().toInt() and 0xffff
            val value = frames.readInt().toLong() and 0xffffffffL
            when (id) {
                1 -> peer.decoder.setTableSizeSetting(value)
                5 -> if (value in 16384..0xffffff) peer.maxFrameSize = minOf(value.toInt(), FRAME_LIMIT)
            }
        }
    }

    private fun recordOpaque(c: Connection, chunk: TlsChunk, raw: ByteArray, note: String) {
        val cached = if (chunk.read) c.opaqueRead else c.opaqueWrite
        val fallbackHost = c.sni.ifBlank { c.peer }
        val m = cached ?: Http1Message(Packet(sequence++, timestamp=now(), app="PID ${chunk.pid}",
            host=fallbackHost.ifBlank { AppI18n.unknownHost() }, path=AppI18n.unknownTlsPath(), method="TLS", protocol="TLS", bytes=0,
            pid=chunk.pid, uid=chunk.uid, request="", direction=if (chunk.read) AppI18n.directionReceive() else AppI18n.directionSend(),
            connectionId=chunk.connection, threadName=chunk.thread,
            nativeTimestamp=chunk.nativeTime), now()).also { if (chunk.read) c.opaqueRead=it else c.opaqueWrite=it }
        if (AppI18n.isUnknownHost(m.resolvedHost) && fallbackHost.isNotBlank()) m.resolvedHost = fallbackHost
        m.note = note
        if (chunk.read) m.resp = AppI18n.tlsPlaintextLabel() else m.req = AppI18n.tlsPlaintextLabel()
        m.bytes += raw.size
        val target = if (chunk.read) m.respBody else m.reqBody
        if (target.size() + raw.size > BODY_LIMIT || chunk.original > chunk.data.size) m.truncated = true
        append(target, raw, BODY_LIMIT)
        append(m.raw, raw, RAW_LIMIT)
        dirtyHttp1[m.initial.id] = m
    }

    private fun loseWebSocketDirection(c: Connection, read: Boolean) {
        val m = c.webSocketMessage ?: return
        if (read) c.wsRead = null else c.wsWrite = null
        m.truncated = true
        m.note = AppI18n.wsCaptureGap()
        dirtyHttp1[m.initial.id] = m
    }

    private fun acceptWebSocket(c: Connection, read: Boolean, data: ByteArray) {
        val m = c.webSocketMessage ?: return
        val decoder = if (read) c.wsRead else c.wsWrite
        m.bytes += data.size
        append(m.raw, data, RAW_LIMIT)
        decoder?.feed(data) { message ->
            m.wsMessages.add(message)
            m.wsTotalBytes += minOf(message.byteCount, WebSocketStreamDecoder.MESSAGE_LIMIT)
            while (m.wsMessages.size > 200 || m.wsTotalBytes > 1024 * 1024) {
                val removed = m.wsMessages.removeAt(0)
                m.wsTotalBytes -= minOf(removed.byteCount, WebSocketStreamDecoder.MESSAGE_LIMIT)
                m.truncated = true
            }
            if (message.truncated) m.truncated = true
        }
        if (decoder?.skippedFrames == true) {
            m.note = AppI18n.wsUnsupportedFrame()
            m.truncated = true
        }
        dirtyHttp1[m.initial.id] = m
    }

    private fun acceptHttp1(d: Direction,c: Connection,chunk: TlsChunk) {
        fun consume(n: Int,m: Http1Message,body: Boolean=false): ByteArray {
            val bytes=d.pending.copyOfRange(0,n);d.pending=d.pending.copyOfRange(n,d.pending.size)
            m.bytes+=n;append(m.raw,bytes,RAW_LIMIT)
            if(body) {val target=if(chunk.read) m.respBody else m.reqBody;if(target.size()+n>BODY_LIMIT) m.truncated=true;append(target,bytes,BODY_LIMIT)}
            dirtyHttp1[m.initial.id]=m
            return bytes
        }
        fun complete(state: Http1State) {if(chunk.read) { state.message.respEnd=true; state.message.durationMs=(now()-state.message.startTime).coerceAtLeast(0).toInt() } else state.message.reqEnd=true;publishHttp1(state.message);dirtyHttp1.remove(state.message.initial.id);d.http1=null}
        var iterations=0
        while(d.pending.isNotEmpty() && iterations++<1024) {
            if(d.http1==null) {
                // Captures from opposite directions can arrive out of order at the upgrade.
                if (!chunk.read && d.pending[0].toInt() !in 'A'.code..'Z'.code &&
                    c.requests.peekLast()?.req?.contains("Upgrade: websocket", true) == true) return
                val text=d.pending.toString(Charsets.ISO_8859_1)
                val boundary=text.indexOf("\r\n\r\n")
                if(boundary<0) {
                    if(d.pending.size>65536 || (d.pending.size>=16 && !Regex("^(HTTP/1\\.[01] |GET |POST |PUT |DELETE |PATCH |HEAD |OPTIONS |CONNECT |TRACE )").containsMatchIn(text))) {
                        val resync = findHttp1Start(text, 1)
                        if (resync > 0) {
                            recordOpaque(c, chunk, d.pending.copyOfRange(0, resync), d.note.ifBlank { AppI18n.http1PrefixResync() })
                            d.pending = d.pending.copyOfRange(resync, d.pending.size)
                            continue
                        }
                        val raw=d.pending;d.pending=byteArrayOf()
                        recordOpaque(c, chunk, raw, d.note.ifBlank { AppI18n.tlsNoProtocolStart() })
                    }
                    return
                }
                val head=text.substring(0,boundary);val first=head.substringBefore("\r\n")
                val request=Regex("^(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|CONNECT|TRACE) (\\S+) HTTP/1\\.[01]").find(first)
                val status=Regex("^HTTP/1\\.[01] (\\d{3})").find(first)?.groupValues?.get(1)?.toIntOrNull()
                if (request == null && status == null) {
                    val resync = findHttp1Start(text, 1)
                    if (resync > 0) {
                        recordOpaque(c, chunk, d.pending.copyOfRange(0, resync), d.note.ifBlank { AppI18n.http1NonStandardPrefixResync() })
                        d.pending = d.pending.copyOfRange(resync, d.pending.size)
                        continue
                    }
                    val raw = d.pending
                    d.pending = byteArrayOf()
                    recordOpaque(c, chunk, raw, d.note.ifBlank { AppI18n.http1NonStandardMessage() })
                    return
                }
                val hm=head.split("\r\n").drop(1).mapNotNull { line -> val i=line.indexOf(':');if(i<1) null else line.substring(0,i).lowercase() to line.substring(i+1).trim() }.toMap()
                val fallbackHost = c.sni.ifBlank { c.peer }
                val m = if (chunk.read) {
                    c.requests.peekFirst() ?: Http1Message(
                        Packet(sequence++, timestamp = now(), app = "PID ${chunk.pid}", host = fallbackHost.ifBlank { AppI18n.unknownHost() },
                            path = AppI18n.http1ResponsePath(), method = "RESP", protocol = "HTTP/1.1", bytes = 0, pid = chunk.pid,
                            uid = chunk.uid, request = "", connectionId = chunk.connection, threadName = chunk.thread,
                            nativeTimestamp = chunk.nativeTime), now()
                    ).also {
                        if (c.sni.isNotBlank()) it.note = AppI18n.hostFromSniNoRequest()
                        else if (c.peer.isNotBlank()) it.note = AppI18n.hostFromPeerNoRequest()
                    }
                } else {
                    val headerHost = hm["host"]?.takeIf { it.isNotBlank() }
                    Http1Message(
                        Packet(sequence++, timestamp = now(), app = "PID ${chunk.pid}", host = headerHost ?: fallbackHost.ifBlank { AppI18n.unknownHost() },
                            path = request?.groupValues?.get(2) ?: "/", method = request?.groupValues?.get(1) ?: "TLS",
                            protocol = "HTTP/1.1", bytes = 0, pid = chunk.pid, uid = chunk.uid, request = "",
                            connectionId = chunk.connection, threadName = chunk.thread, nativeTimestamp = chunk.nativeTime), now()
                    ).also {
                        if (headerHost == null) {
                            if (c.sni.isNotBlank()) it.note = AppI18n.hostFromSniNoHostHeader()
                            else if (c.peer.isNotBlank()) it.note = AppI18n.hostFromPeerNoHostHeader()
                        }
                        c.requests.addLast(it)
                        if (c.requests.size > 128) c.requests.removeFirst()
                    }
                }
                if(chunk.read) {m.resp=head;m.status=status;m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt();if(status==null || status>=200 || status==101) c.requests.pollFirst()} else m.req=head
                consume(boundary+4,m)
                if(status!=null && status in 100..199 && status!=101) {publishHttp1(m);continue}
                if (chunk.read && status == 101 && (hm["upgrade"].equals("websocket", true) ||
                        hm.containsKey("sec-websocket-accept") || m.req.contains("Upgrade: websocket", true))) {
                    m.isWebSocket = true
                    m.respEnd = true
                    c.webSocketMessage = m
                    c.wsWrite = WebSocketStreamDecoder(outgoing = true, now = now)
                    c.wsRead = WebSocketStreamDecoder(outgoing = false, now = now)
                    for (side in listOf(c.write, c.read)) {
                        side.protocol = 3
                        side.http1 = null
                        acceptWebSocket(c, side === c.read, side.pending)
                        side.pending = byteArrayOf()
                    }
                    if (chunk.original > chunk.data.size) loseWebSocketDirection(c, true)
                    publishHttp1(m)
                    dirtyHttp1.remove(m.initial.id)
                    return
                }
                val chunked=hm["transfer-encoding"]?.contains("chunked",true)==true
                val noBody=if(chunk.read) status in listOf(204,304) || m.initial.method=="HEAD" else !chunked && hm["content-length"]==null
                val remaining=if(noBody) 0L else if(chunked) null else hm["content-length"]?.toLongOrNull()?.coerceAtLeast(0)
                d.http1=Http1State(m,remaining,chunked)
                publishHttp1(m);dirtyHttp1.remove(m.initial.id)
                if(remaining==0L) {complete(d.http1!!);continue}
            }
            val state=d.http1 ?: continue;val m=state.message
            if(state.chunked) {
                if(state.trailers) {
                    val text=d.pending.toString(Charsets.ISO_8859_1)
                    val end=if(text.startsWith("\r\n")) 2 else text.indexOf("\r\n\r\n").takeIf {it>=0}?.plus(4) ?: return
                    consume(end,m);complete(state);continue
                }
                if(state.chunkCrlf) {if(d.pending.size<2) return;if(d.pending[0]!=13.toByte() || d.pending[1]!=10.toByte()) {m.note=AppI18n.http1InvalidChunkSeparator();d.pending=byteArrayOf();return};consume(2,m);state.chunkCrlf=false}
                if(state.chunkRemaining<0) {
                    val text=d.pending.toString(Charsets.ISO_8859_1);val end=text.indexOf("\r\n");if(end<0) return
                    val size=text.substring(0,end).substringBefore(';').trim().toLongOrNull(16)
                    if(size==null || size !in 0..16777216) {m.note=AppI18n.http1InvalidChunkLength();d.pending=byteArrayOf();return}
                    consume(end+2,m);state.chunkRemaining=size.toInt()
                    if(size==0L) {state.trailers=true;continue}
                }
                val n=minOf(d.pending.size,state.chunkRemaining);consume(n,m,true);state.chunkRemaining-=n
                if(state.chunkRemaining==0) {state.chunkRemaining=-1;state.chunkCrlf=true}
            } else {
                val n=minOf(d.pending.size.toLong(),state.remaining ?: Long.MAX_VALUE).toInt()
                consume(n,m,true);state.remaining=state.remaining?.minus(n)
                if(state.remaining==0L) complete(state)
            }
            if(chunk.original>chunk.data.size) {m.truncated=true;m.note=AppI18n.http1CallExceeded()}
        }
    }
    private fun publishHttp1(m: Http1Message) {
        val rb=m.reqBody.toByteArray();val sb=m.respBody.toByteArray()
        emit(m.initial.copy(host=m.resolvedHost, protocol=if (m.isWebSocket) "WSS" else m.initial.protocol, webSocketMessages=m.wsMessages.toList(),
            status=m.status,bytes=m.bytes,durationMs=m.durationMs,request=if(m.req.isNotEmpty()) m.req+"\n\n"+BodyInspection.preview(rb,m.req) else "",
            response=if(m.resp.isNotEmpty()) m.resp+"\n\n"+BodyInspection.preview(sb,m.resp) else "",requestHeaders=m.req,responseHeaders=m.resp,
            requestBodyBase64=base64(rb),responseBodyBase64=base64(sb),payloadBase64=base64(m.raw.toByteArray()),requestComplete=m.reqEnd,responseComplete=m.respEnd,truncated=m.truncated,decodingNote=m.note))
    }
    private fun decodeUnknown(d: Direction, m: Message, bytes: ByteArray): Map<String, String> {
        // Perf may deliver server frames before the client preface. Preserve a candidate
        // reader, but never publish its history-dependent indices without a clean start.
        if (d.note.isBlank()) {
            try {
                d.decoder.read(bytes)
            } catch (_: Exception) {
                d.loseContext(AppI18n.hpackHistoryMissing())
            }
        }
        val prefix = d.note.ifBlank { AppI18n.midConnectionPrefix() }
        try {
            val headers = d.decoder.readIndependent(bytes)
            m.addNote(AppI18n.hpackStandaloneNote(prefix))
            return headers
        } catch (_: Exception) {
            val partial = Http2HeaderDecoder.decodePartial(bytes)
            val detail = if (partial.missingDynamicCount > 0)
                AppI18n.hpackPartialMissingDynamic(partial.missingDynamicCount)
            else AppI18n.hpackPartialIncompleteCheck()
            m.addNote("$prefix：$detail")
            return partial.headers
        }
    }

    private fun decode(d: Direction, m: Message, chunk: TlsChunk) {
        val bytes = d.block?.toByteArray() ?: return
        d.block = null
        val headers = try {
            if (d.known) d.decoder.read(bytes) else decodeUnknown(d, m, bytes)
        } catch (error: Exception) {
            d.loseContext(AppI18n.hpackDecodeFailed(error.message))
            val partial = runCatching { Http2HeaderDecoder.decodePartial(bytes) }.getOrNull()
            if (partial != null && partial.headers.isNotEmpty()) {
                val detail = if (partial.missingDynamicCount > 0)
                    AppI18n.hpackPartialMissingDynamic(partial.missingDynamicCount)
                else AppI18n.hpackPartialIncompleteCheck()
                m.addNote("${d.note}：$detail")
                partial.headers
            } else {
                m.addNote(d.note)
                emptyMap()
            }
        }
        (if(chunk.read && !d.blockPush) m.responseHeaders else m.requestHeaders).putAll(headers)
        if(chunk.read && !d.blockPush) m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt()
        if(d.blockPush) {
            m.requestEnd = true
            m.addNote(AppI18n.http2ServerPush())
        }
        if(d.blockEnd) { if(chunk.read) { m.responseEnd=true; m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt() } else m.requestEnd=true }
    }
    private fun promotePeerToHttp2(c: Connection, read: Boolean) {
        val peer = if (read) c.write else c.read
        if (peer.protocol == 2) {
            if (c.startSeen && peer.note.isBlank()) peer.known = true
            return
        }
        if (peer.protocol != 1 || peer.http1 != null || c.requests.isNotEmpty() || c.webSocketMessage != null) return
        peer.protocol = 2
        val hadOpaque = if (read) c.opaqueWrite != null else c.opaqueRead != null
        if (hadOpaque) {
            peer.loseContext(peer.note.ifBlank { AppI18n.hpackHistoryMissing() })
        }
        if (peer.pending.isNotEmpty()) {
            peer.frames.write(peer.pending)
            peer.pending = byteArrayOf()
        }
    }
    private fun startsWithPreface(frames: Buffer): Boolean {
        if (frames.size < PREFACE.size) return false
        for (i in PREFACE.indices) {
            if (frames[i.toLong()] != PREFACE[i]) return false
        }
        return true
    }
    private fun findPrefaceOffset(bytes: ByteArray): Int {
        if (bytes.size < PREFACE.size) return -1
        val limit = bytes.size - PREFACE.size
        outer@ for (pos in 1..limit) {
            for (i in PREFACE.indices) {
                if (bytes[pos + i] != PREFACE[i]) continue@outer
            }
            return pos
        }
        return -1
    }
    private fun publish(m: Message) {
        fun headers(h: Map<String,String>)=h.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        val req=headers(m.requestHeaders); val resp=headers(m.responseHeaders)
        val requestBody=m.requestBody.toByteArray(); val responseBody=m.responseBody.toByteArray()
        val h=m.requestHeaders
        val authority = h[":authority"] ?: h["host"]
        val fallbackHost = m.sni.ifBlank { m.peer }
        val note = if (authority == null && fallbackHost.isNotBlank()) {
            val source = if (m.sni.isNotBlank()) {
                AppI18n.hostFromSniStream()
            } else {
                AppI18n.hostFromPeerStream()
            }
            listOf(m.note, source).filter { it.isNotEmpty() }.joinToString("\n")
        } else m.note
        emit(m.initial.copy(host=authority ?: fallbackHost.ifBlank { m.initial.host },path=h[":path"] ?: m.initial.path,
            method=h[":method"] ?: if(m.responseHeaders.containsKey(":status")) "RESP" else "H2",
            status=m.responseHeaders[":status"]?.toIntOrNull(),bytes=m.bytes,durationMs=m.durationMs,
            request=if(req.isNotBlank() || requestBody.isNotEmpty()) req+"\n\n"+BodyInspection.preview(requestBody,req) else "",
            response=if(resp.isNotBlank() || responseBody.isNotEmpty()) resp+"\n\n"+BodyInspection.preview(responseBody,resp) else "",
            direction=if(m.responseHeaders.isNotEmpty()) AppI18n.directionReceive() else AppI18n.directionSend(),truncated=m.truncated,
            payloadBase64=base64(m.raw.toByteArray()),requestHeaders=req,responseHeaders=resp,
            requestBodyBase64=base64(requestBody),responseBodyBase64=base64(responseBody),requestComplete=m.requestEnd,responseComplete=m.responseEnd,decodingNote=note))
    }
    private fun findHttp1Start(text: String, fromIndex: Int = 1): Int {
        if (fromIndex >= text.length) return -1
        val match = Regex("(?:HTTP/1\\.[01] \\d{3} |(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|CONNECT|TRACE) \\S+ HTTP/1\\.[01]\\r\\n)")
            .find(text, fromIndex)
        return match?.range?.first ?: -1
    }
    private fun validResyncFlags(type: Int, flags: Int): Boolean = when (type) {
        0 -> (flags and 0x09) == flags
        1 -> (flags and 0x2d) == flags
        2, 3, 7, 8 -> flags == 0
        4, 6 -> (flags and 0x01) == flags
        5 -> (flags and 0x0c) == flags
        9 -> (flags and 0x04) == flags
        else -> true
    }
    private fun findHttp2ResyncOffset(bytes: ByteArray, maxFrameSize: Int): Int {
        if (bytes.size < 10) return -1
        val coreTypes = setOf(0, 1, 3, 4, 6, 7, 8)
        val maxResyncStream = 1_000_000
        for (pos in 1..(bytes.size - 9)) {
            if ((bytes[pos + 5].toInt() and 0x80) != 0) continue
            val len = u24(bytes, pos)
            val type = bytes[pos + 3].toInt() and 255
            if (type !in coreTypes) continue
            val flags = bytes[pos + 4].toInt() and 255
            val stream = ((bytes[pos + 5].toInt() and 127) shl 24) or u24(bytes, pos + 6)
            if (stream > maxResyncStream || !validResyncFlags(type, flags) || !validFrameHeader(len, type, flags, stream, maxFrameSize)) continue
            val next = pos + 9 + len
            if (next > bytes.size) continue
            if (next + 9 <= bytes.size) {
                if ((bytes[next + 5].toInt() and 0x80) != 0) continue
                val nextLen = u24(bytes, next)
                val nextType = bytes[next + 3].toInt() and 255
                val nextFlags = bytes[next + 4].toInt() and 255
                val nextStream = ((bytes[next + 5].toInt() and 127) shl 24) or u24(bytes, next + 6)
                if (nextStream <= maxResyncStream && recognizableFrameType(nextType) && validResyncFlags(nextType, nextFlags) &&
                    validFrameHeader(nextLen, nextType, nextFlags, nextStream, maxFrameSize)) {
                    return pos
                }
            } else if (type == 1 && (flags and 4) != 0 && len > 0) {
                var start = pos + 9
                val padding = if ((flags and 8) != 0) bytes[start++].toInt() and 255 else 0
                if ((flags and 32) != 0) start += 5
                val end = pos + 9 + len - padding
                if (start < end) {
                    val block = bytes.copyOfRange(start, end)
                    if (runCatching { Http2HeaderDecoder.decodePartial(block).headers.isNotEmpty() }.getOrDefault(false)) {
                        return pos
                    }
                }
            }
        }
        return -1
    }
    private fun u24(b: ByteArray,i: Int)=((b[i].toInt() and 255) shl 16) or ((b[i+1].toInt() and 255) shl 8) or (b[i+2].toInt() and 255)
    private fun append(out: ByteArrayOutputStream,b: ByteArray,limit: Int) { if(out.size()<limit) out.write(b,0,minOf(b.size,limit-out.size())) }
    private fun base64(b: ByteArray)=Base64.getEncoder().encodeToString(b)
}
