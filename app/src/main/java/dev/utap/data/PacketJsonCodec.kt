package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal fun JSONObject.nullableInt(key: String): Int? = if (isNull(key)) null else getInt(key)

internal fun parseJsonObject(text: String): JSONObject {
    val input = JSONTokener(text.removePrefix("\uFEFF"))
    val value = input.nextValue()
    require(value is JSONObject && input.nextClean() == '\u0000') { AppI18n.jsonMustBeSingleObject() }
    return value
}

internal inline fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T): List<T> =
    List(length()) { transform(getJSONObject(it)) }

/** Shared wire format for native exports, saved sessions and favorites. */
object PacketJsonCodec {
    fun encode(p: Packet) = JSONObject().apply {
        put("id", p.id)
        put("timestamp", p.timestamp)
        put("app", p.app)
        put("host", p.host)
        put("path", p.path)
        put("method", p.method)
        put("status", p.status ?: JSONObject.NULL)
        put("protocol", p.protocol)
        put("bytes", p.bytes)
        put("durationMs", p.durationMs ?: JSONObject.NULL)
        put("pid", p.pid)
        put("request", p.request)
        put("response", p.response)
        put("demo", p.demo)
        put("direction", p.direction)
        put("truncated", p.truncated)
        put("threadName", p.threadName)
        put("nativeUuid", p.nativeUuid)
        put("payloadBase64", p.payloadBase64)
        put("uid", p.uid ?: JSONObject.NULL)
        put("packageName", p.packageName)
        put("nativeTimestamp", p.nativeTimestamp)
        put("connectionId", p.connectionId)
        put("streamId", p.streamId ?: JSONObject.NULL)
        put("requestHeaders", p.requestHeaders)
        put("responseHeaders", p.responseHeaders)
        put("requestBodyBase64", p.requestBodyBase64)
        put("responseBodyBase64", p.responseBodyBase64)
        put("requestComplete", p.requestComplete)
        put("responseComplete", p.responseComplete)
        put("decodingNote", p.decodingNote)
        put("requestBodyDecoded", p.requestBodyDecoded)
        put("responseBodyDecoded", p.responseBodyDecoded)
        put("webSocketMessages", JSONArray().apply {
            for (message in p.webSocketMessages) put(JSONObject().apply {
                put("timestamp", message.timestamp)
                put("outgoing", message.outgoing)
                put("opcode", message.opcode)
                put("payloadBase64", message.payloadBase64)
                put("textPreview", message.textPreview)
                put("byteCount", message.byteCount)
                put("truncated", message.truncated)
            })
        })
    }

    fun decode(json: JSONObject): Packet = with(json) {
        Packet(
            id = getLong("id"), timestamp = getLong("timestamp"), app = getString("app"),
            host = getString("host"), path = getString("path"), method = getString("method"),
            status = nullableInt("status"), protocol = optString("protocol", "HTTPS"),
            bytes = getLong("bytes"), durationMs = nullableInt("durationMs"), pid = getInt("pid"),
            request = optString("request"), response = optString("response"), demo = optBoolean("demo"),
            direction = optString("direction", AppI18n.directionRequest()), truncated = optBoolean("truncated"),
            threadName = optString("threadName"), nativeUuid = optString("nativeUuid"),
            payloadBase64 = optString("payloadBase64"), uid = nullableInt("uid"),
            packageName = optString("packageName"), nativeTimestamp = optLong("nativeTimestamp"),
            connectionId = optString("connectionId"), streamId = nullableInt("streamId"),
            requestHeaders = optString("requestHeaders"), responseHeaders = optString("responseHeaders"),
            requestBodyBase64 = optString("requestBodyBase64"), responseBodyBase64 = optString("responseBodyBase64"),
            requestComplete = optBoolean("requestComplete"), responseComplete = optBoolean("responseComplete"),
            decodingNote = optString("decodingNote"), requestBodyDecoded = optBoolean("requestBodyDecoded"),
            responseBodyDecoded = optBoolean("responseBodyDecoded"),
            webSocketMessages = optJSONArray("webSocketMessages")?.mapObjects {
                WebSocketMessage(it.getLong("timestamp"), it.getBoolean("outgoing"), it.getInt("opcode"),
                    it.getString("payloadBase64"), it.optString("textPreview"), it.optInt("byteCount"),
                    it.optBoolean("truncated"))
            }.orEmpty(),
        )
    }

    fun encodeAll(packets: List<Packet>) = JSONArray().apply { packets.forEach { put(encode(it)) } }

    fun decodeAll(events: JSONArray) = events.mapObjects(::decode)
}
