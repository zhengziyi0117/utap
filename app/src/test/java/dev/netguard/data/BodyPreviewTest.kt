package dev.netguard.data

import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset
import java.util.Base64

class BodyPreviewTest {
    private fun body(text: String,mime: String)=BodyPreview.prepare(text.toByteArray(),"content-type: $mime")
    @Test fun detectsStructuredTypesAndManualOverridePreservesBytes() {
        val cases=mapOf("application/problem+json" to BodyKind.JSON,"application/xml" to BodyKind.XML,"text/html" to BodyKind.HTML,"image/svg+xml" to BodyKind.IMAGE,"text/event-stream" to BodyKind.SSE,"application/x-ndjson" to BodyKind.NDJSON,"application/grpc+proto" to BodyKind.GRPC,"application/x-protobuf" to BodyKind.PROTOBUF,"multipart/form-data; boundary=a" to BodyKind.MULTIPART)
        cases.forEach {(mime,kind)->assertEquals(mime,kind,BodyPreview.kind("Content-Type: $mime"))}
        val input=body("{\"ok\":true}","text/plain")
        assertTrue(BodyPreview.format(input,"",BodyKind.JSON).contains("\"ok\": true"))
        assertEquals("{\"ok\":true}",input.bytes.toString(Charsets.UTF_8))
    }
    @Test fun respectsCharsetAndUtf16Bom() {
        val bytes="中文".toByteArray(Charset.forName("GB18030"))
        assertEquals("中文",BodyPreview.prepare(bytes,"content-type: text/plain; charset=\"GB18030\"").text)
        assertEquals("hi",BodyPreview.text(byteArrayOf(0xff.toByte(),0xfe.toByte(),104,0,105,0),""))
    }
    @Test fun formKeepsRepeatedAndEmptyValues() {
        val fields=BodyPreview.parameters("a=1&a=2&q=%E4%BD%A0%E5%A5%BD&empty=&flag&plus=a%2Bb+c")
        assertEquals(listOf("a","a","q","empty","flag","plus"),fields.map {it.name})
        assertEquals(listOf("1","2","你好","","","a+b c"),fields.map {it.value})
    }
    @Test fun multipartShowsFilesAsMetadataWithoutRenderingBinaryAsText() {
        val raw="--abc\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\nhello\r\n--abc\r\nContent-Disposition: form-data; name=\"upload\"; filename=\"a.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n\u0000\u0001\r\n--abc--\r\n"
        val headers="content-type: multipart/form-data; boundary=\"abc\""
        val rows=BodyPreview.multipart(BodyPreview.prepare(raw.toByteArray(),headers),headers)
        assertEquals(2,rows.size);assertEquals("title",rows[0].name);assertEquals("hello",rows[0].value)
        assertTrue(rows[1].value.contains("a.bin · 2 bytes"))
    }
    @Test fun jsonLinesAndSseAreReadableWithoutMergingMessages() {
        assertTrue(BodyPreview.format(body("{\"n\":1}\n{\"n\":2}","application/x-ndjson"),"").contains("#2"))
        val result=BodyPreview.format(body("id: 1\nevent: update\ndata: {\"ok\":true}\n\ndata: [DONE]\n\n","text/event-stream"),"")
        assertTrue(result.contains("事件 2"));assertTrue(result.contains("\"ok\": true"));assertTrue(result.contains("[DONE]"))
    }
    @Test fun xmlFormatsAndRejectsExternalEntities() {
        assertTrue(BodyPreview.xml("<root><item id=\"1\">x</item></root>").contains("\n"))
        assertTrue(runCatching {BodyPreview.xml("<!DOCTYPE root [<!ENTITY ext SYSTEM 'file:///etc/passwd'>]><root>&ext;</root>")}.isFailure)
        assertTrue(runCatching {BodyPreview.xml("<root>")}.isFailure)
    }
    @Test fun imageSignatureAndCompressionErrorsAreExplicit() {
        val png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aWoAAAAAASUVORK5CYII=")
        assertEquals(BodyKind.IMAGE,BodyPreview.prepare(png,"").kind)
        assertEquals("image/png",BodyPreview.prepare(png,"").mime)
        assertTrue(BodyPreview.prepare(byteArrayOf(1,2,3),"content-encoding: gzip").error.isNotBlank())
    }
}
