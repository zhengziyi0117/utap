package dev.utap.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CodeGeneratorTest {
    private val packet = Packet(id = 1, app = "test", host = "example.test", path = "/p?q=1",
        method = "GET", bytes = 0, pid = 1, request = "", protocol = "HTTP/2",
        requestHeaders = ":scheme: https\nHost: example.test\nX-Tag: value")

    @Test fun getInEveryLanguage() {
        assertEquals(PacketActions.curl(packet), CodeGenerator.generate(packet, CodeLanguage.CURL))
        assertEquals("GET /p?q=1 HTTP/2\nHost: example.test\nX-Tag: value\n\n",
            CodeGenerator.generate(packet, CodeLanguage.RAW_HTTP))
        val py = CodeGenerator.generate(packet, CodeLanguage.PYTHON)
        assertTrue(py.contains("url = \"https://example.test/p?q=1\""))
        assertTrue(py.contains("requests.request(\"GET\", url, headers=headers)"))
        val js = CodeGenerator.generate(packet, CodeLanguage.JAVASCRIPT)
        assertTrue(js.contains("fetch(url, {"))
        assertFalse(js.contains("body:"))
        assertTrue(CodeGenerator.generate(packet, CodeLanguage.KOTLIN_OKHTTP).contains(".method(\"GET\", null)"))
    }

    @Test fun postJsonEscapesAndFiltersManagedHeaders() {
        val value = "quoted \"x\" \\ $" + "tag '"
        val body = """{"ok":true,"missing":null}"""
        val p = packet.copy(method = "POST", requestHeaders = ":method: POST\nHOST: example.test\n" +
            "Content-Length: 9\nTransfer-Encoding: chunked\nContent-Type: application/json\nX-Test: $value",
            requestBodyBase64 = BodyPreview.base64(body.toByteArray()))
        val py = CodeGenerator.generate(p, CodeLanguage.PYTHON)
        val js = CodeGenerator.generate(p, CodeLanguage.JAVASCRIPT)
        val kt = CodeGenerator.generate(p, CodeLanguage.KOTLIN_OKHTTP)
        for (code in listOf(py, js, kt)) {
            for (header in listOf(":method", "\"host\"", "content-length", "transfer-encoding"))
                assertFalse(code.contains(header, ignoreCase = true))
        }
        assertTrue(py.contains("json=json.loads("))
        assertTrue(py.contains("quoted \\\"x\\\" \\\\ $" + "tag '"))
        assertTrue(js.contains(JSONObject.quote(value)))
        assertTrue(js.contains("body: ${JSONObject.quote(body)}"))
        assertTrue(kt.contains("quoted \\\"x\\\" \\\\ \\$" + "tag '"))
        assertTrue(kt.contains(".toRequestBody()"))
        val raw = CodeGenerator.generate(p, CodeLanguage.RAW_HTTP)
        assertTrue(raw.endsWith("Content-Length: ${body.length}\n\n$body"))
    }

    @Test fun textAndBinaryBodies() {
        val text = "one\n\"two\"\\three 😀"
        val p = packet.copy(method = "POST", requestBodyBase64 = BodyPreview.base64(text.toByteArray()))
        val py = CodeGenerator.generate(p, CodeLanguage.PYTHON)
        assertTrue(py.contains("data=\"one\\n\\\"two\\\"\\\\three 😀\".encode("))
        val binary = p.copy(requestBodyBase64 = "AP8B")
        assertTrue(CodeGenerator.generate(binary, CodeLanguage.PYTHON).contains("base64.b64decode(\"AP8B\")"))
        assertTrue(CodeGenerator.generate(binary, CodeLanguage.JAVASCRIPT).contains("atob(\"AP8B\")"))
        assertTrue(CodeGenerator.generate(binary, CodeLanguage.KOTLIN_OKHTTP).contains(".decode(\"AP8B\").toRequestBody()"))
        assertTrue(CodeGenerator.generate(binary, CodeLanguage.CURL).contains("--data-binary @-"))
    }
}
