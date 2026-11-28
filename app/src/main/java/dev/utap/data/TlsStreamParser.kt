package dev.utap.data

import com.google.protobuf.ByteString
import dev.utap.proto.EcaptureProtocol
import java.io.ByteArrayOutputStream
import java.util.Base64

/** Bounded reassembly keyed by pid + SSL* + SSL lifetime, then HTTP/2 stream ID. */
class TlsStreamParser(private val emit: (Packet) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    companion object {
        const val BODY_LIMIT = 524288
        const val RAW_LIMIT = 65536
    }
    private class Direction {
        var pending = byteArrayOf(); var protocol = 0; var seq = 0L
        var decoder = Http2HeaderDecoder(); var known = false
        var block: ByteArrayOutputStream? = null; var blockStream = 0; var blockTarget = 0; var blockPush = false; var blockEnd = false
        var note = ""
        var http1: Http1State? = null
    }
    private class Connection { val write = Direction(); val read = Direction(); var startSeen = false; val requests=java.util.ArrayDeque<Http1Message>();var opaqueRead: Http1Message?=null;var opaqueWrite: Http1Message?=null }
    private class Http1Message(val initial: Packet, val startTime: Long) {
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
        val requestHeaders = linkedMapOf<String, String>(); val responseHeaders = linkedMapOf<String, String>()
        val requestBody = ByteArrayOutputStream(); val responseBody = ByteArrayOutputStream(); val raw = ByteArrayOutputStream()
        var bytes = 0L; var requestEnd = false; var responseEnd = false; var truncated = false; var note = ""; var durationMs: Int? = null
    }
    private var sequence = System.currentTimeMillis()
    private val connections = linkedMapOf<String, Connection>()
    private val messages = linkedMapOf<String, Message>()
    @Synchronized fun gap() {
        flush()
        connections.values.forEach { c -> listOf(c.read,c.write).forEach { it.http1?.message?.let {m -> m.truncated=true;m.note="捕获缺片";publishHttp1(m)};it.http1=null; it.pending=byteArrayOf(); it.block=null; it.decoder=Http2HeaderDecoder(); it.known=false; it.note="捕获丢失：压缩上下文可能不完整" } }
    }
    @Synchronized fun accept(chunk: TlsChunk) {
        val c = connections.getOrPut(chunk.connection) { Connection() }
        if(connections.size > 128) connections.remove(connections.keys.first())
        val d = if(chunk.read) c.read else c.write
        if(chunk.sequence != d.seq+1) {
            d.http1?.message?.let {it.truncated=true;it.note="HTTP/1 捕获缺片，正文可能不完整";publishHttp1(it);dirtyHttp1.remove(it.initial.id)}
            d.http1=null
            d.pending=byteArrayOf(); d.decoder=Http2HeaderDecoder(); d.known=false; d.block=null
            d.note="事件顺序缺失：HTTP/2 压缩上下文已重置"
        }
        d.seq = chunk.sequence
        if(chunk.started) c.startSeen=true
        if(d.pending.size+chunk.data.size > 524288) { d.pending=byteArrayOf(); d.note="帧缓冲超过 512 KB，已重置" }
        d.pending += chunk.data
        if(d.protocol == 0) {
            val preface = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray()
            if(d.pending.size <= preface.size && preface.copyOfRange(0,d.pending.size).contentEquals(d.pending)) return
            if(d.pending.size >= preface.size && d.pending.copyOfRange(0,preface.size).contentEquals(preface)) {
                c.startSeen=true; d.pending=d.pending.copyOfRange(preface.size,d.pending.size); d.protocol=2
            } else if(d.pending.size >= 9) d.protocol=if(validHeader(d.pending)) 2 else 1 else return
            d.known=c.startSeen && d.note.isBlank()
        }
        if(d.protocol == 1) { acceptHttp1(d,c,chunk); return }
        while(d.pending.size >= 9) {
            if(!validHeader(d.pending)) { d.note="帧边界缺失：请在开始抓包后重新打开目标应用"; d.pending=byteArrayOf(); d.decoder=Http2HeaderDecoder(); d.known=false; return }
            val length=u24(d.pending,0)
            if(d.pending.size < 9+length) break
            val raw=d.pending.copyOfRange(0,9+length)
            d.pending=d.pending.copyOfRange(9+length,d.pending.size)
            val type=raw[3].toInt() and 255; val flags=raw[4].toInt() and 255
            val stream=((raw[5].toInt() and 127) shl 24) or u24(raw,6)
            val body=raw.copyOfRange(9,raw.size)
            if(d.block != null && (type!=9 || stream!=d.blockStream)) { d.block=null; d.known=false; d.note="CONTINUATION 缺失，头块无法完整解码" }
            if(stream == 0 || type !in listOf(0,1,3,5,9)) continue
            val padStart=if(flags and 8 != 0) 1 else 0
            val targetStream=if(type==9 && d.block!=null) d.blockTarget else if(type==5 && body.size>=padStart+4) ((body[padStart].toInt() and 127) shl 24) or u24(body,padStart+1) else stream
            val key="${chunk.connection}/$targetStream"
            val m=messages.getOrPut(key) { Message(Packet(id=sequence++, timestamp=now(), app="PID ${chunk.pid}",pid=chunk.pid,uid=chunk.uid,
                host="未知目标",path="HTTP/2 stream $targetStream",method="H2",protocol="HTTP/2",bytes=0,request="",connectionId=chunk.connection,streamId=targetStream,threadName=chunk.thread,nativeTimestamp=chunk.nativeTime), now()) }
            if(messages.size > 512) messages.remove(messages.keys.first())
            m.bytes+=raw.size; append(m.raw,raw,RAW_LIMIT); if(chunk.original>chunk.data.size) m.truncated=true
            if(d.note.isNotBlank()) m.note=d.note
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
                    } else m.note="DATA padding 无效"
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
                        if(flags and 4 != 0) decode(d,c,m,chunk)
                    } else m.note="HEADERS padding / priority 无效"
                }
                9 -> {
                    if(d.block != null && d.blockStream==stream && d.block!!.size()+body.size<=131072) {
                        d.block!!.write(body)
                        if(flags and 4 != 0) decode(d,c,m,chunk)
                    } else { m.note="缺少 HEADERS，无法拼接 CONTINUATION"; d.block=null }
                }
                3 -> { m.note="RST_STREAM：对端取消或重置"; if(chunk.read) { m.responseEnd=true; m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt() } else m.requestEnd=true }
            }
            if(immediate) { dirtyHttp2.remove(key); publish(m) } else dirtyHttp2[key]=m
        }
        if(chunk.original>chunk.data.size) {
            d.pending=byteArrayOf(); d.known=false; d.decoder=Http2HeaderDecoder(); d.block=null
            d.note="TLS 调用超过 192 KB 被截断，后续头块可能缺少上下文"
        }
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
                val text=d.pending.toString(Charsets.ISO_8859_1)
                val boundary=text.indexOf("\r\n\r\n")
                if(boundary<0) {
                    if(d.pending.size>65536 || (d.pending.size>=16 && !Regex("^(HTTP/1\\.[01] |GET |POST |PUT |DELETE |PATCH |HEAD |OPTIONS |CONNECT |TRACE )").containsMatchIn(text))) {
                        val raw=d.pending;d.pending=byteArrayOf()
                        val cached=if(chunk.read) c.opaqueRead else c.opaqueWrite
                        val opaque=cached ?: Http1Message(Packet(sequence++,timestamp=now(),app="PID ${chunk.pid}",host="未知目标",path="未识别 TLS 明文",method="TLS",protocol="TLS",bytes=0,pid=chunk.pid,uid=chunk.uid,request="",connectionId=chunk.connection,threadName=chunk.thread,nativeTimestamp=chunk.nativeTime), now()).also {if(chunk.read) c.opaqueRead=it else c.opaqueWrite=it}
                        opaque.note=d.note.ifBlank {"未取得协议起始位置；内容按连接及方向保留。请在开始抓包后重新建立连接"}
                        if(chunk.read) opaque.resp="TLS 明文" else opaque.req="TLS 明文"
                        opaque.bytes+=raw.size
                        val target=if(chunk.read) opaque.respBody else opaque.reqBody
                        if(target.size()+raw.size>BODY_LIMIT) opaque.truncated=true
                        append(target,raw,BODY_LIMIT);append(opaque.raw,raw,RAW_LIMIT)
                        dirtyHttp1[opaque.initial.id]=opaque

                    }
                    return
                }
                val head=text.substring(0,boundary);val first=head.substringBefore("\r\n")
                val request=Regex("^(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|CONNECT|TRACE) (\\S+) HTTP/1\\.[01]").find(first)
                val status=Regex("^HTTP/1\\.[01] (\\d{3})").find(first)?.groupValues?.get(1)?.toIntOrNull()
                if(request==null && status==null) {d.pending=byteArrayOf();return}
                val hm=head.split("\r\n").drop(1).mapNotNull { line -> val i=line.indexOf(':');if(i<1) null else line.substring(0,i).lowercase() to line.substring(i+1).trim() }.toMap()
                val m=if(chunk.read) c.requests.peekFirst() ?: Http1Message(Packet(sequence++,timestamp=now(),app="PID ${chunk.pid}",host="未知目标",path="HTTP/1 响应",method="RESP",protocol="HTTP/1.1",bytes=0,pid=chunk.pid,uid=chunk.uid,request="",connectionId=chunk.connection,threadName=chunk.thread,nativeTimestamp=chunk.nativeTime), now())
                    else Http1Message(Packet(sequence++,timestamp=now(),app="PID ${chunk.pid}",host=hm["host"] ?: "未知目标",path=request?.groupValues?.get(2) ?: "/",method=request?.groupValues?.get(1) ?: "TLS",protocol="HTTP/1.1",bytes=0,pid=chunk.pid,uid=chunk.uid,request="",connectionId=chunk.connection,threadName=chunk.thread,nativeTimestamp=chunk.nativeTime), now()).also {c.requests.addLast(it);if(c.requests.size>128) c.requests.removeFirst()}
                if(chunk.read) {m.resp=head;m.status=status;m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt();if(status==null || status>=200 || status==101) c.requests.pollFirst()} else m.req=head
                consume(boundary+4,m)
                if(status!=null && status in 100..199 && status!=101) {publishHttp1(m);continue}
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
                if(state.chunkCrlf) {if(d.pending.size<2) return;if(d.pending[0]!=13.toByte() || d.pending[1]!=10.toByte()) {m.note="HTTP/1 chunk 分隔符无效";d.pending=byteArrayOf();return};consume(2,m);state.chunkCrlf=false}
                if(state.chunkRemaining<0) {
                    val text=d.pending.toString(Charsets.ISO_8859_1);val end=text.indexOf("\r\n");if(end<0) return
                    val size=text.substring(0,end).substringBefore(';').trim().toLongOrNull(16)
                    if(size==null || size !in 0..16777216) {m.note="HTTP/1 chunk 长度无效";d.pending=byteArrayOf();return}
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
            if(chunk.original>chunk.data.size) {m.truncated=true;m.note="TLS 调用超过 192 KB，HTTP/1 正文不完整"}
        }
    }
    private fun publishHttp1(m: Http1Message) {
        val rb=m.reqBody.toByteArray();val sb=m.respBody.toByteArray()
        emit(m.initial.copy(status=m.status,bytes=m.bytes,durationMs=m.durationMs,request=if(m.req.isNotEmpty()) m.req+"\n\n"+BodyInspection.preview(rb,m.req) else "",
            response=if(m.resp.isNotEmpty()) m.resp+"\n\n"+BodyInspection.preview(sb,m.resp) else "",requestHeaders=m.req,responseHeaders=m.resp,
            requestBodyBase64=base64(rb),responseBodyBase64=base64(sb),payloadBase64=base64(m.raw.toByteArray()),requestComplete=m.reqEnd,responseComplete=m.respEnd,truncated=m.truncated,decodingNote=m.note))
    }
    private fun decode(d: Direction,c: Connection,m: Message,chunk: TlsChunk) {
        val bytes=d.block?.toByteArray() ?: return; d.block=null
        val known = d.known || (c.startSeen && d.note.isBlank())
        runCatching { if(known) d.decoder.read(bytes) else Http2HeaderDecoder.decode(bytes) }.fold({ headers ->
            (if(chunk.read && !d.blockPush) m.responseHeaders else m.requestHeaders).putAll(headers)
            if(chunk.read && !d.blockPush) m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt()
            if(d.blockPush) {m.requestEnd=true;m.note="HTTP/2 服务端推送"}
            if(!known) m.note="从连接中途捕获：当前头块可独立解码，历史 HPACK 上下文未知"
        }, {
            d.known=false; d.decoder=Http2HeaderDecoder()
            d.note="HPACK 解码失败或历史压缩上下文缺失：${it.message}"
            m.note=d.note
        })
        if(d.blockEnd) { if(chunk.read) { m.responseEnd=true; m.durationMs=(now()-m.startTime).coerceAtLeast(0).toInt() } else m.requestEnd=true }
    }
    private fun publish(m: Message) {
        fun headers(h: Map<String,String>)=h.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        val req=headers(m.requestHeaders); val resp=headers(m.responseHeaders)
        val requestBody=m.requestBody.toByteArray(); val responseBody=m.responseBody.toByteArray()
        val h=m.requestHeaders
        emit(m.initial.copy(host=h[":authority"] ?: m.initial.host,path=h[":path"] ?: m.initial.path,
            method=h[":method"] ?: if(m.responseHeaders.containsKey(":status")) "RESP" else "H2",
            status=m.responseHeaders[":status"]?.toIntOrNull(),bytes=m.bytes,durationMs=m.durationMs,
            request=if(req.isNotBlank() || requestBody.isNotEmpty()) req+"\n\n"+BodyInspection.preview(requestBody,req) else "",
            response=if(resp.isNotBlank() || responseBody.isNotEmpty()) resp+"\n\n"+BodyInspection.preview(responseBody,resp) else "",
            direction=if(m.responseHeaders.isNotEmpty()) "接收" else "发送",truncated=m.truncated,
            payloadBase64=base64(m.raw.toByteArray()),requestHeaders=req,responseHeaders=resp,
            requestBodyBase64=base64(requestBody),responseBodyBase64=base64(responseBody),requestComplete=m.requestEnd,responseComplete=m.responseEnd,decodingNote=m.note))
    }
    private fun validHeader(b: ByteArray): Boolean {
        val length=u24(b,0); val type=b[3].toInt() and 255; val stream=((b[5].toInt() and 127) shl 24) or u24(b,6)
        return type<=9 && length<=262144 && when(type) { 0,1,2,3,5,9 -> stream>0; 4,6,7 -> stream==0; else -> true } && (type!=6 || length==8) && (type!=4 || length%6==0)
    }
    private fun u24(b: ByteArray,i: Int)=((b[i].toInt() and 255) shl 16) or ((b[i+1].toInt() and 255) shl 8) or (b[i+2].toInt() and 255)
    private fun append(out: ByteArrayOutputStream,b: ByteArray,limit: Int) { if(out.size()<limit) out.write(b,0,minOf(b.size,limit-out.size())) }
    private fun base64(b: ByteArray)=Base64.getEncoder().encodeToString(b)
}
