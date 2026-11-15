package dev.netguard.data

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

class BodyInspectionTest {
    private fun gzip(b: ByteArray)=ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use {it.write(b)} }.toByteArray()
    @Test fun gzipJsonAndFormPreview() {
        val json=BodyInspection.preview(gzip("{\"ok\":true}".toByteArray()),"content-encoding: gzip")
        assertTrue(json.contains("\"ok\": true"))
        assertEquals("q: 你好\nx: a+b",BodyInspection.preview("q=%E4%BD%A0%E5%A5%BD&x=a%2Bb".toByteArray(),"content-type: application/x-www-form-urlencoded"))
    }
    @Test fun brotliJsonPreview() {
        val compressed=Base64.getDecoder().decode("CwWAeyJvayI6dHJ1ZX0D")
        assertTrue(BodyInspection.preview(compressed,"content-encoding: br").contains("\"ok\": true"))
        assertTrue(runCatching {BodyInspection.transform("Base64 解码","%%%").isEmpty()}.isFailure)
    }
    @Test fun boundsDecompression() {
        val output=BodyInspection.preview(gzip(ByteArray(BodyInspection.LIMIT+1)),"content-encoding: gzip")
        assertTrue(output.contains("超过 256 KB"))
    }
    @Test fun grpcDecodesGzipEnvelopeAndProtobufFields() {
        val payload=gzip(byteArrayOf(8,42,18,2,111,107))
        val frame=byteArrayOf(1,0,0,0,payload.size.toByte())+payload
        val text=BodyInspection.preview(frame,"content-type: application/grpc\ngrpc-encoding: gzip")
        assertTrue(text.contains("字段 1: 42"));assertTrue(text.contains("字段 2: \"ok\""))
        assertTrue(BodyInspection.grpc(frame.copyOfRange(0,6),true).contains("未完整"))
    }
    @Test fun conversionsAndInvalidInputAreExplicit() {
        val encoded=BodyInspection.transform("Base64 编码","测试")
        assertEquals("测试",BodyInspection.transform("Base64 解码",encoded))
        assertEquals("a+b c",BodyInspection.transform("URL 解码","a%2Bb+c"))
        assertTrue(runCatching {BodyInspection.pretty("not json")}.isFailure)
        assertTrue(BodyInspection.hex(byteArrayOf(0,-1,65)).contains("00 ff 41"))
    }
    @Test fun curlEscapesShellQuotesAndOmitsHttp2PseudoHeaders() {
        val p=Packet(id=1,app="test",host="a.test",path="/x?q='",method="POST",bytes=5,pid=1,request="",requestHeaders=":method: POST\nx-test: it's fine",requestBodyBase64=Base64.getEncoder().encodeToString("ok".toByteArray()))
        val curl=PacketActions.curl(p)
        assertFalse(curl.contains("-H ':method"));assertTrue(curl.contains("it'\\''s"));assertTrue(curl.contains("--data-raw 'ok'"))
    }
}
