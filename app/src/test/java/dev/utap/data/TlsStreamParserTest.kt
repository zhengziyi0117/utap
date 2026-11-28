package dev.utap.data

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class TlsStreamParserTest {
    private fun frame(type: Int,flags: Int,id: Int,body: ByteArray)=byteArrayOf((body.size shr 16).toByte(),(body.size shr 8).toByte(),body.size.toByte(),type.toByte(),flags.toByte(),(id shr 24).toByte(),(id shr 16).toByte(),(id shr 8).toByte(),id.toByte())+body
    private fun literal(index: Int,value: String)=byteArrayOf(index.toByte(),value.length.toByte())+value.toByteArray()
    private fun chunk(data: ByteArray,seq: Long=1,read: Boolean=false,conn: String="10:ssl:birth",started: Boolean=true)=TlsChunk(conn,seq,10,10001,"worker",read,data,started=started)
    @Test fun reassemblesSplitHeadersContinuationAndResponseBody() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it},{123})
        val block=byteArrayOf(0x82.toByte())+literal(1,"api.test")+literal(4,"/feed")
        val first=frame(1,1,1,block.copyOfRange(0,5))
        p.accept(chunk(first.copyOfRange(0,6)))
        assertTrue(packets.isEmpty())
        p.accept(chunk(first.copyOfRange(6,first.size)+frame(9,4,1,block.copyOfRange(5,block.size)),2))
        p.accept(chunk(frame(1,4,1,byteArrayOf(0x88.toByte()))+frame(0,1,1,"{\"ok\":true}".toByteArray()),read=true))
        val result=packets.values.single()
        assertEquals("api.test",result.host);assertEquals("/feed",result.path);assertEquals(200,result.status)
        assertTrue(result.requestComplete);assertTrue(result.responseComplete)
        assertEquals("{\"ok\":true}",String(Base64.getDecoder().decode(result.responseBodyBase64)))
        assertEquals(1,result.streamId);assertEquals(123L,result.timestamp)
    }
    @Test fun maintainsDynamicTableAcrossStreamsButNotConnections() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        // Incremental-indexing authority creates dynamic index 62.
        p.accept(chunk(frame(1,5,1,byteArrayOf(0x82.toByte())+literal(0x41,"dynamic.test"))))
        p.accept(chunk(frame(1,5,3,byteArrayOf(0x82.toByte(),0xbe.toByte())),2))
        assertEquals("dynamic.test",packets.values.first {it.streamId==3}.host)
        p.accept(chunk(frame(1,5,3,byteArrayOf(0x82.toByte(),0xbe.toByte())),conn="other"))
        assertEquals("未知目标",packets.values.last().host)
        assertTrue(packets.values.last().decodingNote.contains("HPACK"))
    }
    @Test fun midConnectionNeverReusesPossiblyWrongDynamicIndex() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        p.accept(chunk(frame(1,5,1,literal(0x41,"inserted.test")),started=false))
        p.accept(chunk(frame(1,5,3,byteArrayOf(0xbe.toByte())),2,started=false))
        assertEquals("未知目标",packets.values.last().host)
        assertTrue(packets.values.last().decodingNote.contains("HPACK"))
    }
    @Test fun sequenceGapInvalidatesHpackAndDoesNotMixStreams() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        p.accept(chunk(frame(1,5,1,literal(0x41,"known.test"))))
        p.accept(chunk(frame(1,5,3,byteArrayOf(0xbe.toByte())),4))
        assertEquals("未知目标",packets.values.last().host)
        assertTrue(packets.values.last().decodingNote.contains("HPACK"))
    }
    @Test fun handlesPrefaceInSeparateFragments() {
        val packets=mutableListOf<Packet>();val p=TlsStreamParser({packets+=it})
        val prefix="PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray()
        p.accept(chunk(prefix.copyOfRange(0,10),started=false));p.accept(chunk(prefix.copyOfRange(10,prefix.size),2,started=false))
        p.accept(chunk(frame(1,5,1,byteArrayOf(0x82.toByte())+literal(0x41,"preface.test")),3,started=false))
        p.accept(chunk(frame(1,5,3,byteArrayOf(0xbe.toByte())),4,started=false))
        assertEquals("preface.test",packets.last().host)
    }

    @Test fun http1SingleByteReadsBecomeOnePairedMessage() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        p.accept(chunk("GET /small HTTP/1.1\r\nHost: example.test\r\n\r\n".toByteArray()))
        val response="HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello".toByteArray()
        response.forEachIndexed {i,b -> p.accept(chunk(byteArrayOf(b),i+1L,read=true)) }
        p.flush()
        val result=packets.values.single()
        assertEquals("example.test",result.host);assertEquals(200,result.status)
        assertEquals("hello",String(Base64.getDecoder().decode(result.responseBodyBase64)))
        assertTrue(result.requestComplete);assertTrue(result.responseComplete)
    }
    @Test fun http1ChunkedBodySurvivesArbitraryReadBoundaries() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        p.accept(chunk("GET / HTTP/1.1\r\nHost: chunk.test\r\n\r\n".toByteArray()))
        val response="HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;ext=x\r\nde\r\n0\r\nx-trailer: ok\r\n\r\n".toByteArray()
        response.toList().chunked(3).forEachIndexed {i,b ->p.accept(chunk(b.toByteArray(),i+1L,read=true))}
        p.flush()
        val result=packets.values.single()
        assertEquals("abcde",String(Base64.getDecoder().decode(result.responseBodyBase64)))
        assertTrue(result.responseComplete)
    }

    @Test fun serverPushUsesPromisedStreamAndKeepsContinuationContext() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        val block=byteArrayOf(0x82.toByte())+literal(0x41,"push.test")+literal(4,"/pushed")
        p.accept(chunk(frame(5,0,1,byteArrayOf(0,0,0,2)+block.copyOfRange(0,3)),read=true))
        p.accept(chunk(frame(9,4,1,block.copyOfRange(3,block.size)),2,read=true))
        p.accept(chunk(frame(1,4,2,byteArrayOf(0x88.toByte()))+frame(0,1,2,"pushed body".toByteArray()),3,read=true))
        val m=packets.values.single()
        assertEquals(2,m.streamId);assertEquals("push.test",m.host);assertEquals(200,m.status)
        assertEquals("pushed body",String(Base64.getDecoder().decode(m.responseBodyBase64)))
    }

    @Test fun unknownFragmentedTlsIsBoundedToOneRecordPerDirection() {
        val packets=linkedMapOf<Long,Packet>();val p=TlsStreamParser({packets[it.id]=it})
        repeat(100) {i ->p.accept(chunk(byteArrayOf(65),i+1L,read=true,started=false))}
        p.flush()
        val result=packets.values.single()
        assertEquals("TLS",result.protocol)
        assertTrue(result.decodingNote.contains("未取得协议起始位置"))
        assertTrue(result.bytes>=96)
    }

    @Test fun recordsDurationAndRetainsLargeBodiesUpTo512KB() {
        var clock = 1000L
        val packets = linkedMapOf<Long, Packet>()
        val p = TlsStreamParser({ packets[it.id] = it }, { clock })
        val reqHeaders = byteArrayOf(0x82.toByte()) + literal(1, "big.test") + literal(4, "/large")
        p.accept(chunk(frame(1, 5, 1, reqHeaders), seq = 1, read = false))
        clock = 1145L
        val largeJson = ("{\"data\":\"" + "a".repeat(120_000) + "\"}").toByteArray()
        // Split into multiple 16 KB HTTP/2 DATA frames
        val respFrames = java.io.ByteArrayOutputStream()
        respFrames.write(frame(1, 4, 1, byteArrayOf(0x88.toByte())))
        val chunkSize = 16384
        var off = 0
        while (off < largeJson.size) {
            val end = minOf(off + chunkSize, largeJson.size)
            val isLast = end == largeJson.size
            respFrames.write(frame(0, if (isLast) 1 else 0, 1, largeJson.copyOfRange(off, end)))
            off = end
        }
        p.accept(chunk(respFrames.toByteArray(), seq = 1, read = true))
        p.flush()
        val result = packets.values.single()
        assertEquals(200, result.status)
        assertEquals(145, result.durationMs)
        assertFalse(result.truncated)
        assertEquals(largeJson.size, Base64.getDecoder().decode(result.responseBodyBase64).size)
    }
}
