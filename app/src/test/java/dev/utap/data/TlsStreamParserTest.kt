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

    private val preface = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray()
    private val dynamic62 = byteArrayOf(0xbe.toByte())

    private fun setting(id: Int, value: Int) = java.nio.ByteBuffer.allocate(6)
        .putShort(id.toShort()).putInt(value).array()

    @Test fun commonAndUnknownExtensionsPreserveFramingAndDynamicState() {
        for (type in listOf(10, 12, 16)) {
            val packets = linkedMapOf<Long, Packet>()
            val parser = TlsStreamParser({ packets[it.id] = it })
            val ext = frame(type, 0, 0, byteArrayOf(0, 1, 2))
            val insert = frame(1, 4, 1, literal(0x41, "extensions.test"))
            val reuse = frame(1, 5, 3, dynamic62)
            val data = frame(0, 1, 1, byteArrayOf(42))
            val input = ext + insert + ext + data + frame(213, 255, 1, ByteArray(19)) + reuse
            input.toList().chunked(5).forEachIndexed { i, bytes ->
                parser.accept(chunk(bytes.toByteArray(), seq = i + 1L))
            }
            assertEquals(listOf(1, 3), packets.values.map { it.streamId })
            assertTrue(packets.values.all { it.host == "extensions.test" && it.decodingNote.isEmpty() })
            assertArrayEquals(byteArrayOf(42), Base64.getDecoder().decode(packets.values.first().requestBodyBase64))
        }
    }

    @Test fun exactPrefaceImmediatelyEstablishesServerHpackBeforeNextWrite() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        parser.accept(chunk(preface, started = false))
        val response = frame(4, 0, 0, byteArrayOf()) + frame(1, 5, 1, literal(0x48, "201"))
        parser.accept(chunk(response + frame(1, 5, 3, dynamic62), read = true, started = false))
        assertEquals(listOf(201, 201), packets.map { it.status })
        assertTrue(packets.all { it.decodingNote.isEmpty() })
    }

    @Test fun prefaceAfterEarlyServerFramesPromotesOnlyAnIntactReader() {
        for (serverSeq in listOf(1L, 3L)) {
            val packets = mutableListOf<Packet>()
            val parser = TlsStreamParser({ packets += it })
            parser.accept(chunk(frame(1, 5, 1, literal(0x48, "201")), seq = serverSeq, read = true, started = false))
            parser.accept(chunk(preface, started = false))
            parser.accept(chunk(frame(1, 5, 3, dynamic62), seq = serverSeq + 1, read = true, started = false))
            if (serverSeq == 1L) assertEquals(201, packets.last().status)
            else {
                assertNull(packets.last().status)
                assertTrue(packets.last().decodingNote.contains("HPACK"))
            }
        }
    }

    @Test fun oppositeDirectionInheritsHttp2ForAnUnrecognizedFirstExtension() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        parser.accept(chunk(frame(4, 0, 0, byteArrayOf())))
        parser.accept(chunk(frame(241, 0, 0, byteArrayOf(42)) +
            frame(1, 5, 1, byteArrayOf(0x88.toByte())), read = true))
        assertEquals(200, packets.single().status)
    }

    @Test fun settingsChangePeerTableCeilingWithoutDestroyingEntries() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        parser.accept(chunk(frame(1, 5, 1, literal(0x41, "settings.test"))))
        parser.accept(chunk(frame(4, 0, 0, setting(1, 65536)), read = true))
        // 5-bit prefix followed by base-128 encoding of 65536 - 31.
        val update64k = byteArrayOf(0x3f, 0xe1.toByte(), 0xff.toByte(), 0x03)
        parser.accept(chunk(frame(1, 5, 3, update64k + dynamic62), seq = 2))
        parser.accept(chunk(frame(1, 5, 5, dynamic62), seq = 3))
        assertTrue(packets.all { it.host == "settings.test" && it.decodingNote.isEmpty() })

        // Also exercise a negotiated ceiling above the offline reader's default allowance.
        val update512k = byteArrayOf(0x3f, 0xe1.toByte(), 0xff.toByte(), 0x1f)
        parser.accept(chunk(frame(4, 0, 0, setting(1, 524288)), seq = 2, read = true))
        parser.accept(chunk(frame(1, 5, 7, update512k + dynamic62), seq = 4))
        assertEquals("settings.test", packets.last().host)
        parser.accept(chunk(frame(4, 0, 0, setting(1, 4096)), seq = 3, read = true))
        parser.accept(chunk(frame(1, 5, 9, update64k + dynamic62), seq = 5))
        assertEquals("未知目标", packets.last().host)
        assertTrue(packets.last().decodingNote.contains("HPACK"))
    }

    @Test fun negotiatedLargeFrameSpansMoreThanTheBodyRetentionLimit() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        parser.accept(chunk(frame(4, 0, 0, setting(5, 1024 * 1024)), read = true))
        parser.accept(chunk(frame(1, 4, 1, literal(0x41, "large.test"))))
        val payload = ByteArray(600000) { 65 }
        val data = frame(0, 1, 1, payload)
        var seq = 2L
        for (offset in data.indices step 24576) {
            parser.accept(chunk(data.copyOfRange(offset, minOf(data.size, offset + 24576)), seq++))
        }
        val body = packets.last()
        assertTrue(body.truncated)
        assertEquals(TlsStreamParser.BODY_LIMIT, Base64.getDecoder().decode(body.requestBodyBase64).size)
        assertTrue(body.requestComplete)
        parser.accept(chunk(frame(1, 5, 3, dynamic62), seq))
        assertEquals("large.test", packets.last().host)
        assertTrue(packets.last().decodingNote.isEmpty())
    }

    @Test fun accessOrderKeepsActiveConnectionAndStreamThroughChurn() {
        val active = mutableListOf<Packet>()
        val parser = TlsStreamParser({ if (it.connectionId == "main") active += it })
        parser.accept(chunk(frame(1, 4, 1, literal(0x41, "lru.test")), conn = "main"))
        var seq = 2L
        repeat(5) { wave ->
            repeat(240) { i ->
                parser.accept(chunk(frame(1, 5, 1, byteArrayOf(0x82.toByte())), conn = "short-$wave-$i"))
            }
            parser.accept(chunk(frame(0, 0, 1, byteArrayOf(65)), seq++, conn = "main"))
            parser.flush()
        }
        parser.accept(chunk(frame(1, 5, 3, dynamic62), seq, conn = "main"))
        assertEquals("lru.test", active.last().host)
        assertEquals(1, active.filter { it.streamId == 1 }.map { it.id }.distinct().size)
        assertArrayEquals(ByteArray(5) { 65 }, Base64.getDecoder().decode(active[active.lastIndex - 1].requestBodyBase64))
    }

    @Test fun midCaptureRecoversStaticAndLiteralFieldsAroundMissingIndices() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        val block = byteArrayOf(0x82.toByte()) + dynamic62 + literal(4, "/v1/feed")
        parser.accept(chunk(frame(1, 5, 1, block), started = false))
        assertEquals("GET", packets.last().method)
        assertEquals("/v1/feed", packets.last().path)
        assertTrue(packets.last().decodingNote.contains("1 项 HPACK"))
        parser.accept(chunk(frame(1, 5, 1, byteArrayOf(0x88.toByte())), read = true, started = false))
        assertEquals(200, packets.last().status)
        assertTrue(packets.last().decodingNote.contains("1 项 HPACK"))
        parser.accept(chunk(frame(1, 5, 3, dynamic62), seq = 2, started = false))
        assertEquals("未知目标", packets.last().host)
        assertEquals("HTTP/2 stream 3", packets.last().path)
        assertTrue(packets.last().decodingNote.contains("1 项 HPACK"))
    }

    @Test fun partialHpackSkipsDynamicNamesAndReadsHuffmanAndNeverIndexedLiterals() {
        // Never-indexed literal with unknown name 62, then RFC 7541 C.4.1 Huffman authority.
        val huffman = "018cf1e3c2e5f23a6ba0ab90f4ff".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val block = byteArrayOf(0x1f, 47, 2, 65, 66) + huffman + byteArrayOf(0x10, 1, 120, 1, 121)
        val result = Http2HeaderDecoder.decodePartial(block)
        assertEquals(1, result.missingDynamicCount)
        assertEquals(mapOf(":authority" to "www.example.com", "x" to "y"), result.headers)
    }

    @Test fun fallsBackFromAuthorityToHostThenConnectionSni() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        val host = byteArrayOf(0x0f, 23, 9) + "host.test".toByteArray() // Static name index 38.
        parser.accept(chunk(frame(1, 5, 1, host + literal(1, "auth.test")), started = false).copy(sni = "sni.test"))
        parser.accept(chunk(frame(1, 5, 3, host), seq = 2, started = false))
        parser.accept(chunk(frame(1, 5, 5, dynamic62), seq = 3, started = false))
        parser.accept(chunk(frame(1, 5, 1, dynamic62), conn = "10:ssl:nextbirth", started = false))
        assertEquals(listOf("auth.test", "host.test", "sni.test", "未知目标"), packets.map { it.host })
    }

    @Test fun parsesNativeSniWithoutRequiringItOnLegacyEvents() {
        val json = """{"type":"tls","pid":10,"uid":1234,"ssl":"a","generation":2,"seq":1,"read":true,"data":"","original":0,"time":9}"""
        assertEquals("", TlsChunk.parse(json)!!.sni)
        assertEquals("sni.test", TlsChunk.parse(json.dropLast(1) + ""","sni":"sni.test"}""")!!.sni)
    }

    @Test fun malformedBlockClearsBufferedHeadersAndRejectsMisplacedTableUpdates() {
        val decoder = Http2HeaderDecoder()
        decoder.setTableSizeSetting(1024)
        // A table update after an indexed header is illegal even if the size is small.
        assertThrows(java.io.IOException::class.java) { decoder.read(byteArrayOf(0x82.toByte(), 0x20)) }
        assertEquals(mapOf(":status" to "200"), decoder.read(byteArrayOf(0x88.toByte())))
        assertThrows(java.io.IOException::class.java) {
            Http2HeaderDecoder.decodePartial(byteArrayOf(0, 1, 120, 0x81.toByte(), 0xff.toByte()))
        }
    }

    @Test fun failedNativeCopyInvalidatesOnlyThatDirectionAndReportsMissingBytes() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        parser.accept(chunk(frame(1, 5, 1, literal(0x41, "lost.test"))))
        parser.accept(chunk(frame(1, 5, 1, literal(0x48, "201")), read = true))
        parser.accept(chunk(byteArrayOf(), seq = 2).copy(original = 99))
        parser.accept(chunk(frame(1, 5, 3, dynamic62), seq = 3))
        parser.accept(chunk(frame(1, 5, 3, dynamic62), seq = 2, read = true))
        parser.flush()
        val stream = packets.values.single { it.streamId == 3 }
        assertEquals("未知目标", stream.host)
        assertEquals(201, stream.status)
        assertTrue(stream.decodingNote.contains("1 项 HPACK"))
        assertTrue(packets.values.single { it.protocol == "TLS" }.decodingNote.contains("99"))
    }

    @Test fun midCaptureCanProveDynamicNamesInsertedWithinTheSameBlock() {
        val packets = mutableListOf<Packet>()
        val parser = TlsStreamParser({ packets += it })
        val inserted = byteArrayOf(0x40, 1, 120, 1, 97) // x: a, creates index 62.
        val sameName = byteArrayOf(0x0f, 47, 1, 98)     // Name 62, value b.
        parser.accept(chunk(frame(1, 5, 1, inserted + sameName), started = false))
        assertEquals("x: a\nb", packets.last().requestHeaders)
        parser.accept(chunk(frame(1, 5, 3, sameName), seq = 2, started = false))
        assertTrue(packets.last().requestHeaders.isEmpty())
        assertTrue(packets.last().decodingNote.contains("1 项 HPACK"))
    }

    @Test fun nonHttp1PayloadContainingDoubleCrlfIsPreservedAsOpaque() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        val payload = "CUSTOM-PROTO v1\r\nkey: val\r\n\r\npayload".toByteArray()
        parser.accept(chunk(payload, conn = "opaque-crlf", started = false).copy(sni = "custom.test"))
        parser.flush()
        val result = packets.values.single()
        assertEquals("TLS", result.protocol)
        assertEquals("custom.test", result.host)
        assertArrayEquals(payload, Base64.getDecoder().decode(result.requestBodyBase64))
        assertTrue(result.decodingNote.contains("非标准 HTTP/1"))
    }

    @Test fun http1FallsBackToConnectionSniWhenHostMissingOrResponseUnpaired() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        parser.accept(chunk("GET /legacy HTTP/1.0\r\nUser-Agent: test\r\n\r\n".toByteArray(), conn = "h10").copy(sni = "legacy.test"))
        parser.accept(chunk("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray(), read = true, conn = "mid-resp", started = false).copy(sni = "mid.test"))
        parser.accept(chunk("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi".toByteArray(), read = true, conn = "no-sni", started = false))
        parser.flush()
        val byConn = packets.values.associateBy { it.connectionId }

        val req = byConn.getValue("h10")
        assertEquals("legacy.test", req.host)
        assertEquals("/legacy", req.path)
        assertTrue(req.decodingNote.contains("TLS SNI"))

        val resp = byConn.getValue("mid-resp")
        assertEquals("mid.test", resp.host)
        assertEquals(200, resp.status)
        assertEquals("ok", String(Base64.getDecoder().decode(resp.responseBodyBase64)))
        assertTrue(resp.decodingNote.contains("TLS SNI"))

        assertEquals("未知目标", byConn.getValue("no-sni").host)
    }

    @Test fun parsesNativePeerAndFallsBackFromSniToPeer() {
        val json = """{"type":"tls","pid":10,"uid":1234,"ssl":"a","generation":2,"seq":1,"read":true,"data":"","original":0,"time":9}"""
        assertEquals("", TlsChunk.parse(json)!!.peer)
        assertEquals("172.66.147.243:443", TlsChunk.parse(json.dropLast(1) + ""","peer":"172.66.147.243:443"}""")!!.peer)

        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        // HTTP/2 fallback: authority/host -> sni -> peer -> 未知目标
        parser.accept(chunk(frame(1, 5, 1, dynamic62), conn = "h2-peer", started = false).copy(peer = "1.2.3.4:443"))
        // HTTP/1.0 request without Host falls back to peer
        parser.accept(chunk("GET /p HTTP/1.0\r\nUser-Agent: t\r\n\r\n".toByteArray(), conn = "h1-peer").copy(peer = "5.6.7.8:443"))
        // Opaque TLS starts unknown, then learns peer on subsequent chunk
        parser.accept(chunk(ByteArray(20) { 0x42 }, seq = 1, conn = "op-late", started = false))
        parser.accept(chunk(ByteArray(4) { 0x43 }, seq = 2, conn = "op-late", started = false).copy(peer = "9.9.9.9:853"))
        parser.flush()

        val byConn = packets.values.associateBy { it.connectionId }
        val h2 = byConn.getValue("h2-peer")
        assertEquals("1.2.3.4:443", h2.host)
        assertTrue(h2.decodingNote.contains("对端地址"))

        val h1 = byConn.getValue("h1-peer")
        assertEquals("5.6.7.8:443", h1.host)
        assertTrue(h1.decodingNote.contains("对端地址"))

        val op = byConn.getValue("op-late")
        assertEquals("9.9.9.9:853", op.host)
    }

    @Test fun http1ResyncsAfterLeadingNoiseAndParsesFollowingRequest() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        val noise = "GARBAGE-MID-BODY-1234567890"
        val req = "GET /after HTTP/1.1\r\nHost: resync.test\r\n\r\n"
        parser.accept(chunk((noise + req).toByteArray(), conn = "h1-resync", started = false))
        parser.flush()
        val list = packets.values.toList()
        assertEquals(2, list.size)
        val opaque = list.first { it.protocol == "TLS" }
        assertEquals(noise, String(Base64.getDecoder().decode(opaque.requestBodyBase64)))
        val http = list.first { it.protocol == "HTTP/1.1" }
        assertEquals("resync.test", http.host)
        assertEquals("/after", http.path)
        assertTrue(http.requestComplete)
    }

    @Test fun http2ResyncsAfterTruncatedTailAndParsesFollowingFrames() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        // Establish HTTP/2 direction cleanly on stream 1.
        parser.accept(chunk(frame(1, 5, 1, literal(0x41, "before.test")), seq = 1, conn = "h2-resync"))
        // Misaligned garbage bytes followed by a valid chained HEADERS + DATA frame pair on stream 3.
        val garbage = byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x77, 0x00, 0x00, 0x00, 0x00, 0x01, 0xaa.toByte())
        val recovered = frame(1, 4, 3, byteArrayOf(0x82.toByte()) + literal(1, "after.test") + literal(4, "/ok")) +
            frame(0, 1, 3, "recovered".toByteArray())
        parser.accept(chunk(garbage + recovered, seq = 2, conn = "h2-resync"))
        parser.flush()
        val opaque = packets.values.first { it.protocol == "TLS" }
        assertArrayEquals(garbage, Base64.getDecoder().decode(opaque.requestBodyBase64))
        assertTrue(opaque.decodingNote.contains("重同步"))
        val stream3 = packets.values.first { it.streamId == 3 }
        assertEquals("after.test", stream3.host)
        assertEquals("/ok", stream3.path)
        assertEquals("recovered", String(Base64.getDecoder().decode(stream3.requestBodyBase64)))
        assertTrue(stream3.requestComplete)
    }

    @Test fun writeMisclassifiedAsHttp1PromotesToHttp2WhenReadConfirmsHttp2() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        // Client write starts with misaligned non-HTTP/1 bytes (e.g., mid-frame tail) -> classified as HTTP/1 opaque.
        val garbage = ByteArray(20) { (0xa0 + it).toByte() }
        parser.accept(chunk(garbage, seq = 1, read = false, conn = "h2-promote", started = true).copy(sni = "cm.bilibili.com"))
        // Server read confirms HTTP/2 with SETTINGS + gRPC response on stream 1.
        val grpcRespHeaders = byteArrayOf(0x88.toByte(), 0x0f, 16, 16) + "application/grpc".toByteArray() // static index 31 = content-type
        parser.accept(
            chunk(frame(4, 0, 0, byteArrayOf()) + frame(1, 5, 1, grpcRespHeaders), seq = 1, read = true, conn = "h2-promote", started = true)
                .copy(sni = "cm.bilibili.com")
        )
        // Subsequent client write on stream 3 must now parse as HTTP/2 instead of staying locked in HTTP/1 opaque.
        val reqHeaders = byteArrayOf(0x83.toByte()) + literal(1, "cm.bilibili.com") + literal(4, "/bilibili.app.resource.v1.Module/List")
        parser.accept(chunk(frame(1, 4, 3, reqHeaders) + frame(0, 1, 3, byteArrayOf(0, 0, 0, 0, 0)), seq = 2, read = false, conn = "h2-promote", started = true))
        parser.accept(chunk(frame(1, 5, 3, grpcRespHeaders), seq = 2, read = true, conn = "h2-promote", started = true))
        parser.flush()

        val opaque = packets.values.single { it.protocol == "TLS" }
        assertEquals("发送", opaque.direction)
        assertEquals("cm.bilibili.com", opaque.host)

        val stream1 = packets.values.single { it.streamId == 1 }
        assertEquals("HTTP/2 stream 1", stream1.path)
        assertEquals("未捕获路径 · gRPC", AppI18n.displayPacketPath(stream1))
        assertEquals("未捕获路径 · gRPC（HTTP/2 流 #1）", AppI18n.displayPacketPath(stream1, includeStreamId = true))

        val stream3 = packets.values.single { it.streamId == 3 }
        assertEquals("POST", stream3.method)
        assertEquals("cm.bilibili.com", stream3.host)
        assertEquals("/bilibili.app.resource.v1.Module/List", stream3.path)
        assertEquals(200, stream3.status)
        assertTrue(stream3.requestComplete)
        assertTrue(stream3.responseComplete)
    }

    @Test fun writeWithLeadingGarbageBeforePrefaceRecoversCleanHttp2() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        val noise = byteArrayOf(0xde.toByte(), 0xad.toByte(), 0xbe.toByte(), 0xef.toByte(), 0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        val h1 = frame(1, 5, 1, byteArrayOf(0x83.toByte()) + literal(0x41, "preface-resync.test") + literal(4, "/one"))
        val h3 = frame(1, 5, 3, byteArrayOf(0x83.toByte()) + dynamic62 + literal(4, "/two"))
        parser.accept(chunk(noise + preface + frame(4, 0, 0, byteArrayOf()) + h1 + h3, seq = 1, conn = "h2-preface-resync", started = false))
        parser.flush()

        val s1 = packets.values.single { it.streamId == 1 }
        val s3 = packets.values.single { it.streamId == 3 }
        assertEquals("preface-resync.test", s1.host)
        assertEquals("/one", s1.path)
        assertEquals("preface-resync.test", s3.host)
        assertEquals("/two", s3.path)
        assertTrue(s3.decodingNote.isEmpty())
    }

    @Test fun http2ResyncsSingleHeadersFrameFollowedByPartialNextFrame() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        parser.accept(chunk(frame(1, 5, 1, literal(0x41, "first.test")), seq = 1, conn = "h2-partial-tail"))
        val garbage = byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x77, 0x00, 0x00, 0x00, 0x00, 0x01)
        val recoveredHeaders = frame(1, 4, 5, byteArrayOf(0x83.toByte()) + literal(1, "tail.test") + literal(4, "/grpc/call"))
        val partialNextFrame = byteArrayOf(0x00, 0x00, 0x10, 0x00) // only 4 bytes of next DATA frame
        parser.accept(chunk(garbage + recoveredHeaders + partialNextFrame, seq = 2, conn = "h2-partial-tail"))
        parser.flush()

        val stream5 = packets.values.single { it.streamId == 5 }
        assertEquals("POST", stream5.method)
        assertEquals("tail.test", stream5.host)
        assertEquals("/grpc/call", stream5.path)
    }

    @Test fun knownStreamHpackFailureStillRecoversStaticAndLiteralHeaders() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        // Empty dynamic table: index 62 (0xbe) fails full OkHttp HPACK decoding, but static :method=POST and literal :path=/v1/recover must survive.
        val block = byteArrayOf(0x83.toByte()) + dynamic62 + literal(4, "/v1/recover")
        parser.accept(chunk(frame(1, 5, 1, block), seq = 1, conn = "h2-hpack-fallback", started = true).copy(sni = "fallback.test"))
        parser.flush()

        val stream1 = packets.values.single { it.streamId == 1 }
        assertEquals("POST", stream1.method)
        assertEquals("/v1/recover", stream1.path)
        assertEquals("fallback.test", stream1.host)
        assertTrue(stream1.decodingNote.contains("HPACK"))
    }

    @Test fun opaqueReadAndWriteReportDistinctDirections() {
        val packets = linkedMapOf<Long, Packet>()
        val parser = TlsStreamParser({ packets[it.id] = it })
        parser.accept(chunk(ByteArray(24) { 0x41 }, seq = 1, read = false, conn = "opaque-dir", started = false))
        parser.accept(chunk(ByteArray(24) { 0x42 }, seq = 1, read = true, conn = "opaque-dir", started = false))
        parser.flush()

        val list = packets.values.toList()
        assertEquals(2, list.size)
        assertEquals(setOf("发送", "接收"), list.map { it.direction }.toSet())
    }
}
