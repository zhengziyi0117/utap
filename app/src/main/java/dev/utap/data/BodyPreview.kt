package dev.utap.data

import java.nio.charset.Charset
import java.util.Base64

/** A viewer override never changes the retained bytes. */
enum class BodyKind {
    JSON, XML, HTML, IMAGE, FORM, MULTIPART,
    NDJSON, SSE, GRPC, PROTOBUF, TEXT, BINARY;

    val label: String get() = when (this) {
        JSON -> "JSON"
        XML -> "XML"
        HTML -> "HTML"
        IMAGE -> AppI18n.pick("Image", "图片", "圖片", "画像")
        FORM -> AppI18n.pick("Form", "表单", "表單", "フォーム")
        MULTIPART -> "Multipart"
        NDJSON -> "JSON Lines"
        SSE -> "SSE"
        GRPC -> "gRPC"
        PROTOBUF -> "Protobuf"
        TEXT -> AppI18n.pick("Text", "文本", "文字", "テキスト")
        BINARY -> AppI18n.pick("Binary", "二进制", "二進位", "バイナリ")
    }
}
data class PreparedBody(val bytes: ByteArray, val text: String, val kind: BodyKind, val mime: String, val charset: String, val error: String = "")

object BodyPreview {
    fun header(headers: String, name: String): String = headers.lineSequence()
        .firstOrNull { it.startsWith("$name:", true) }?.substringAfter(':')?.trim().orEmpty()
    fun mime(headers: String) = header(headers,"content-type").substringBefore(';').trim().lowercase()
    fun charset(headers: String): Charset {
        val name=Regex("(?i)charset\\s*=\\s*[\"']?([^;\\s\"']+)").find(header(headers,"content-type"))?.groupValues?.get(1)
        return if(name==null) Charsets.UTF_8 else runCatching {Charset.forName(name)}.getOrDefault(Charsets.UTF_8)
    }
    fun text(bytes: ByteArray,headers: String): String {
        val bom = when {
            bytes.size>=3 && bytes.take(3)==listOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte()) -> Charsets.UTF_8 to 3
            bytes.size>=2 && bytes[0]==0xff.toByte() && bytes[1]==0xfe.toByte() -> Charsets.UTF_16LE to 2
            bytes.size>=2 && bytes[0]==0xfe.toByte() && bytes[1]==0xff.toByte() -> Charsets.UTF_16BE to 2
            else -> null
        }
        return if(bom==null) bytes.toString(charset(headers)) else bytes.copyOfRange(bom.second,bytes.size).toString(bom.first)
    }
    fun kind(headers: String, sample: String=""): BodyKind {
        val mime=mime(headers);val start=sample.trimStart()
        return when {
            mime.contains("grpc") -> BodyKind.GRPC
            mime.contains("protobuf") || mime.contains("x-proto") -> BodyKind.PROTOBUF
            mime=="application/x-ndjson" || mime=="application/ndjson" || mime=="application/json-seq" -> BodyKind.NDJSON
            mime=="text/event-stream" -> BodyKind.SSE
            mime=="application/x-www-form-urlencoded" -> BodyKind.FORM
            mime.startsWith("multipart/") -> BodyKind.MULTIPART
            mime.startsWith("image/") -> BodyKind.IMAGE
            mime.contains("json") -> BodyKind.JSON
            mime.contains("html") || start.startsWith("<!doctype html",true) || start.startsWith("<html",true) -> BodyKind.HTML
            mime.contains("xml") || start.startsWith("<?xml") || start.startsWith("<") -> BodyKind.XML
            start.startsWith('{') || start.startsWith('[') -> BodyKind.JSON
            mime.startsWith("text/") || mime.contains("javascript") || mime.contains("yaml") || mime.contains("graphql") -> BodyKind.TEXT
            sample.isNotBlank() && sample.count {it=='\uFFFD' || (it.code<32 && it !in "\n\r\t") }<=sample.length/20 -> BodyKind.TEXT
            else -> BodyKind.BINARY
        }
    }
    fun prepare(raw: ByteArray,headers: String, alreadyDecoded: Boolean = false): PreparedBody {
        val mime=mime(headers)
        val decoded=runCatching { if (alreadyDecoded) raw else BodyInspection.unzip(raw,header(headers,"content-encoding")) }
        val bytes=decoded.getOrDefault(raw)
        val text=text(bytes,headers)
        val signature=when {
            bytes.size>=8 && bytes.take(4)==byteArrayOf(0x89.toByte(),80,78,71).toList() -> "image/png"
            bytes.size>=3 && bytes[0]==0xff.toByte() && bytes[1]==0xd8.toByte() -> "image/jpeg"
            bytes.size>=6 && bytes.copyOfRange(0,3).toString(Charsets.US_ASCII)=="GIF" -> "image/gif"
            bytes.size>=12 && bytes.copyOfRange(0,4).toString(Charsets.US_ASCII)=="RIFF" && bytes.copyOfRange(8,12).toString(Charsets.US_ASCII)=="WEBP" -> "image/webp"
            else -> ""
        }
        return PreparedBody(bytes,text,if(signature.isNotEmpty()) BodyKind.IMAGE else kind(headers,text.take(512)),mime.ifBlank {signature},charset(headers).name(),decoded.exceptionOrNull()?.let { AppI18n.bodyDecompressFailed(it.message) }.orEmpty())
    }
    data class Field(val name: String,val value: String)
    fun parameters(encoded: String, charset: Charset=Charsets.UTF_8): List<Field> = if(encoded.isBlank()) emptyList() else encoded.split('&').take(1000).map {
        fun decode(value: String)=runCatching {java.net.URLDecoder.decode(value,charset.name())}.getOrDefault(value)
        Field(decode(it.substringBefore('=')),decode(it.substringAfter('=',"")))
    }
    fun multipart(body: PreparedBody,headers: String): List<Field> {
        val boundary=Regex("(?i)boundary=(?:\"([^\"]+)\"|([^;\\s]+))").find(header(headers,"content-type"))?.let {it.groupValues[1].ifBlank {it.groupValues[2]}} ?: error(AppI18n.missingMultipartBoundary())
        require(boundary.length<=200) { AppI18n.boundaryTooLong() }
        // ISO-8859-1 preserves a one-to-one byte mapping, including uploaded files.
        return body.bytes.toString(Charsets.ISO_8859_1).split("--$boundary").drop(1).take(100).mapNotNull { part ->
            val end=part.indexOf("\r\n\r\n");if(end<0) return@mapNotNull null
            val head=part.substring(0,end);val raw=part.substring(end+4).removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
            val name=Regex("(?:^|;)\\s*name=\"([^\"]*)\"").find(header(head.trimStart(),"content-disposition"))?.groupValues?.get(1) ?: AppI18n.unnamedField()
            val file=Regex("filename=\"([^\"]*)\"").find(head)?.groupValues?.get(1)
            Field(name,if(file!=null) "$file · ${raw.size} bytes\n${header(head.trimStart(),"content-type")}" else text(raw,head))
        }
    }
    fun xml(text: String): String {
        require(!text.contains("<!DOCTYPE",true) && !text.contains("<!ENTITY",true)) { AppI18n.xmlNoDtd() }
        val factory=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {isNamespaceAware=true;isExpandEntityReferences=false}
        val parser=factory.newDocumentBuilder()
        parser.setErrorHandler(object: org.xml.sax.helpers.DefaultHandler() {override fun fatalError(e: org.xml.sax.SAXParseException) {throw e}})
        val document=parser.parse(org.xml.sax.InputSource(java.io.StringReader(text)))
        val transformer=javax.xml.transform.TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(javax.xml.transform.OutputKeys.INDENT,"yes")
            setOutputProperty(javax.xml.transform.OutputKeys.OMIT_XML_DECLARATION,"yes")
            runCatching {setOutputProperty("{http://xml.apache.org/xslt}indent-amount","2")}
        }
        val result=java.io.StringWriter()
        transformer.transform(javax.xml.transform.dom.DOMSource(document),javax.xml.transform.stream.StreamResult(result))
        return result.toString()
    }
    fun format(body: PreparedBody,headers: String,kind: BodyKind=body.kind): String = when(kind) {
        BodyKind.JSON -> BodyInspection.pretty(body.text)
        BodyKind.XML -> xml(body.text)
        BodyKind.NDJSON -> body.text.replace('\u001e','\n').lineSequence().filter {it.isNotBlank()}.take(1000).mapIndexed {i,line -> "#${i+1}\n"+BodyInspection.pretty(line)}.joinToString("\n\n")
        BodyKind.SSE -> body.text.replace("\r\n","\n").split("\n\n").filter {it.isNotBlank()}.take(500).mapIndexed {i,event ->
            val data=event.lineSequence().filter {it.startsWith("data:")}.joinToString("\n") {it.substringAfter(':').removePrefix(" ")}
            val info=event.lineSequence().filterNot {it.startsWith("data:")}.joinToString("\n")
            "${AppI18n.sseEventTitle(i+1)}\n$info\n"+(if(data.trim()=="[DONE]") data else runCatching {BodyInspection.pretty(data)}.getOrDefault(data))
        }.joinToString("\n\n")
        BodyKind.FORM -> parameters(body.text,charset(headers)).joinToString("\n") {"${it.name}: ${it.value}"}
        BodyKind.MULTIPART -> multipart(body,headers).joinToString("\n\n") {"${it.name}\n${it.value}"}
        BodyKind.GRPC -> BodyInspection.grpc(body.bytes,header(headers,"grpc-encoding").equals("gzip",true))
        BodyKind.PROTOBUF -> BodyInspection.protobuf(body.bytes)
        BodyKind.BINARY,BodyKind.IMAGE -> BodyInspection.hex(body.bytes)
        else -> body.text
    }
    fun base64(bytes: ByteArray)=Base64.getEncoder().encodeToString(bytes)
}
