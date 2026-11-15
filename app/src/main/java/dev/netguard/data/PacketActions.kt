package dev.netguard.data

object PacketActions {
    private fun quote(text: String)="'"+text.replace("'","'\\''")+"'"
    fun curl(p: Packet): String {
        val method=p.method.takeIf {it in listOf("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS")} ?: "GET"
        val url="https://${p.host}${p.path}"
        val headers=p.requestHeaders.lineSequence().filter {it.isNotBlank() && !it.startsWith(':') && it.contains(':') && !it.startsWith("content-length:",true) && !it.startsWith("transfer-encoding:",true)}.joinToString("") {" \\\n  -H "+quote(it)}
        val body=runCatching {java.util.Base64.getDecoder().decode(p.requestBodyBase64)}.getOrDefault(byteArrayOf())
        val binary=body.any {(it.toInt() and 255)<9 || it==0.toByte()} || body.toString(Charsets.UTF_8).contains('\uFFFD')
        val data=if(body.isEmpty()) "" else if(binary) " \\\n  --data-binary @-" else " \\\n  --data-raw "+quote(body.toString(Charsets.UTF_8))
        val prefix=if(binary && body.isNotEmpty()) "printf '%s' "+quote(java.util.Base64.getEncoder().encodeToString(body))+" | base64 -d | " else ""
        return prefix+"curl -X $method "+quote(url)+headers+data
    }
}
