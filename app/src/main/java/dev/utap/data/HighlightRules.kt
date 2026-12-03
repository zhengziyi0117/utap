package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.regex.PatternSyntaxException

enum class HighlightColor(val label: String) {
    RED("红色"), AMBER("琥珀"), BLUE("蓝色"), GREEN("绿色"), GRAY("灰色")
}

internal fun compileSearchRegex(pattern: String, caseSensitive: Boolean): Result<Regex> = try {
    Result.success(if (caseSensitive) Regex(pattern) else Regex(pattern, RegexOption.IGNORE_CASE))
} catch (e: PatternSyntaxException) {
    Result.failure(e)
}

data class HighlightRule(
    val id: String,
    val keyword: String,
    val color: HighlightColor,
    val isRegex: Boolean = false,
    val caseSensitive: Boolean = false,
    val enabled: Boolean = true,
) {
    private val regex = if (isRegex && enabled) compileSearchRegex(keyword, caseSensitive).getOrNull() else null

    internal fun matches(fields: List<String>): Boolean = enabled && keyword.isNotBlank() && fields.any {
        if (isRegex) regex?.containsMatchIn(it) == true else it.contains(keyword, ignoreCase = !caseSensitive)
    }
}

object HighlightEngine {
    fun resolve(packet: Packet, manualColors: Map<Long, HighlightColor>, rules: List<HighlightRule>): HighlightColor? {
        manualColors[packet.id]?.let { return it }
        val fields = listOfNotNull(PacketActions.url(packet), packet.host, packet.path, packet.method,
            packet.app, packet.status?.toString())
        return rules.firstOrNull { it.matches(fields) }?.color
    }

    fun serializeRules(rules: List<HighlightRule>) = JSONArray().apply {
        rules.forEach { rule -> put(JSONObject().apply {
            put("id", rule.id)
            put("keyword", rule.keyword)
            put("color", rule.color.name)
            put("isRegex", rule.isRegex)
            put("caseSensitive", rule.caseSensitive)
            put("enabled", rule.enabled)
        }) }
    }.toString()

    fun deserializeRules(json: String): List<HighlightRule> = JSONArray(json).mapObjects {
        HighlightRule(it.getString("id"), it.getString("keyword"), HighlightColor.valueOf(it.getString("color")),
            it.optBoolean("isRegex"), it.optBoolean("caseSensitive"), it.optBoolean("enabled", true))
    }
}
