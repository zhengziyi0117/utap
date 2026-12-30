package dev.utap.data

import org.json.JSONObject
import java.util.Base64

data class TlsChunk(val connection: String, val sequence: Long, val pid: Int, val uid: Int, val thread: String,
    val read: Boolean, val data: ByteArray, val original: Int = data.size, val started: Boolean = false, val nativeTime: Long = 0,
    val sni: String = "", val peer: String = "") {
    companion object {
        fun parse(line: String): TlsChunk? {
            val j = JSONObject(line)
            if(j.optString("type") != "tls") return null
            return TlsChunk("${j.getInt("pid")}:${j.getString("ssl")}:${j.getLong("generation")}", j.getLong("seq"),
                j.getInt("pid"), j.getInt("uid"), j.optString("comm"), j.getBoolean("read"),
                Base64.getDecoder().decode(j.getString("data")), j.getInt("original"), j.optBoolean("started"), j.getLong("time"),
                j.optString("sni"), j.optString("peer"))
        }
    }
}
