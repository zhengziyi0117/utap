package dev.utap.data

object PacketActions {
    fun url(p: Packet): String {
        val scheme = p.requestHeaders.lineSequence().map(String::trim)
            .firstOrNull { it.startsWith(":scheme:", ignoreCase = true) }
            ?.substring(":scheme:".length)?.trim()?.lowercase().orEmpty().ifBlank { if (p.protocol.equals("HTTP", true)) "http" else "https" }
        return when {
            p.path.startsWith("http://", true) || p.path.startsWith("https://", true) -> p.path
            p.host.isBlank() || p.host == "未知目标" -> ""
            else -> "$scheme://${p.host}/${p.path.removePrefix("/")}"
        }
    }

    private fun quote(text: String)="'"+text.replace("'","'\\''")+"'"
    fun curl(p: Packet): String {
        val method=p.method.takeIf {it in listOf("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS")} ?: "GET"
        val url = url(p)
        val headers=p.requestHeaders.lineSequence().filterNot { p.requestBodyDecoded && it.startsWith("content-encoding:", true) }.filter {it.isNotBlank() && !it.startsWith(':') && it.contains(':') && !it.startsWith("content-length:",true) && !it.startsWith("transfer-encoding:",true)}.joinToString("") {" \\\n  -H "+quote(it)}
        val body=runCatching {java.util.Base64.getDecoder().decode(p.requestBodyBase64)}.getOrDefault(byteArrayOf())
        val binary=body.any {(it.toInt() and 255)<9 || it==0.toByte()} || body.toString(Charsets.UTF_8).contains('\uFFFD')
        val data=if(body.isEmpty()) "" else if(binary) " \\\n  --data-binary @-" else " \\\n  --data-raw "+quote(body.toString(Charsets.UTF_8))
        val prefix=if(binary && body.isNotEmpty()) "printf '%s' "+quote(java.util.Base64.getEncoder().encodeToString(body))+" | base64 -d | " else ""
        return prefix+"curl -X $method "+quote(url)+headers+data
    }
}
