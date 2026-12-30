package dev.utap.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class BlockRule(
    val id: String,
    val domain: String,
    val includeSubdomains: Boolean = true,
    val enabled: Boolean = true,
    val note: String = "",
)

data class BlockApplyResult(
    val activeRules: Int,
    val blockedIps: Int,
    val dnsRules: Int,
    val targetUid: Int?,
    val summary: String,
)

object BlockRuleCodec {
    private val input = Regex("""[\p{L}\p{M}\p{N}./:*?%#=_-]+""")
    private val scheme = Regex("^[a-z][a-z0-9+.-]*://")
    private val hostname = Regex("""[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+""")

    fun normalizeDomain(raw: String): String {
        val value = raw.trim().lowercase()
        if (!input.matches(value)) return ""
        val authority = value.replaceFirst(scheme, "").takeWhile { it !in "/?#" }.removePrefix("*.")
        if (':' in authority && !authority.substringAfter(':').matches(Regex("[0-9]+"))) return ""
        return RequestFilter.domain(authority).takeIf { it.matches(Regex("[a-z0-9.-]+")) }.orEmpty()
    }

    fun isValidDomain(raw: String): Boolean {
        val domain = normalizeDomain(raw)
        return domain.length <= 253 && hostname.matches(domain) && domain.split('.').all { it.length <= 63 }
    }

    fun serialize(rules: List<BlockRule>): String = JSONArray().apply {
        rules.forEach { rule -> put(JSONObject().apply {
            put("id", rule.id)
            put("domain", rule.domain)
            put("includeSubdomains", rule.includeSubdomains)
            put("enabled", rule.enabled)
            put("note", rule.note)
        }) }
    }.toString()

    fun deserialize(json: String): List<BlockRule> = JSONArray(json).mapObjects {
        BlockRule(it.getString("id"), it.getString("domain"), it.optBoolean("includeSubdomains", true),
            it.optBoolean("enabled", true), it.optString("note", ""))
    }

    fun encodeDnsQnameHex(domain: String): String {
        require(isValidDomain(domain)) { AppI18n.invalidDomain() }
        return normalizeDomain(domain).split('.').joinToString("", postfix = "|00|") {
            "|${it.length.toString(16).padStart(2, '0')}|$it"
        }
    }
}

object DomainBlockScriptBuilder {
    private val families = listOf("iptables", "ip6tables")

    fun buildClearScript(): String = buildString {
        appendLine("set -ef")
        for (tool in families) {
            // Probe wait support once. A failed listing without -w is a real error.
            appendLine("waitflag=-w")
            appendLine("$tool -w -S OUTPUT >/dev/null 2>&1 || waitflag=''")
            appendLine("fw_$tool() { $tool \$wait_$tool \"\$@\"; }")
            appendLine("wait_$tool=\$waitflag")
            val fw = "fw_$tool"
            appendLine("rules=\$($fw -S OUTPUT)")
            // Replay only jumps this engine owns, including jumps for a previous UID.
            appendLine("while IFS= read -r rule; do")
            appendLine("  set -- \$rule")
            appendLine("  case \"\$rule\" in")
            appendLine("    '-A OUTPUT -j UTAP_BLOCK') $fw -D OUTPUT -j UTAP_BLOCK ;;")
            appendLine("    '-A OUTPUT -m owner --uid-owner '*'-j UTAP_BLOCK')")
            appendLine("      [ \"\$#\" -eq 8 ] || continue")
            appendLine("      case \"\$6\" in ''|*[!0-9]*) continue ;; esac")
            appendLine("      $fw -D OUTPUT -m owner --uid-owner \"\$6\" -j UTAP_BLOCK ;;")
            appendLine("  esac")
            appendLine("done <<UTAP_RULES")
            appendLine("\$rules")
            appendLine("UTAP_RULES")
            appendLine("chains=\$($fw -S)")
            appendLine("if printf '%s\\n' \"\$chains\" | grep -qx -- '-N UTAP_BLOCK'; then")
            appendLine("  $fw -F UTAP_BLOCK")
            appendLine("  $fw -X UTAP_BLOCK")
            appendLine("fi")
        }
    }

    fun buildApplyScript(domains: List<BlockRule>, ipv4s: Set<String>, ipv6s: Set<String>, targetUid: Int? = null): String {
        require(targetUid == null || targetUid >= 0)
        val valid = domains.filter { it.enabled && BlockRuleCodec.isValidDomain(it.domain) }
        val owner = targetUid?.let { " -m owner --uid-owner $it" }.orEmpty()
        return buildString {
            append(buildClearScript())
            // Remove partially installed rules if a mandatory firewall command fails.
            appendLine("rollback() {")
            for (tool in families) {
                appendLine("  fw_$tool -D OUTPUT$owner -j UTAP_BLOCK 2>/dev/null || true")
                appendLine("  fw_$tool -F UTAP_BLOCK 2>/dev/null || true")
                appendLine("  fw_$tool -X UTAP_BLOCK 2>/dev/null || true")
            }
            appendLine("}")
            appendLine("trap 'rc=\$?; [ \"\$rc\" = 0 ] || rollback; exit \"\$rc\"' EXIT")
            for (tool in families) {
                val v4 = tool == "iptables"
                val fw = "fw_$tool"
                appendLine("$fw -N UTAP_BLOCK")
                val exempt = if (v4) listOf("0.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "10.0.0.0/8",
                    "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/4", "255.255.255.255")
                    else listOf("::/96", "::ffff:0:0/96", "fe80::/10", "fc00::/7", "fec0::/10", "ff00::/8")
                for (net in exempt) appendLine("$fw -A UTAP_BLOCK -d $net -j RETURN")
                for (ip in (if (v4) ipv4s else ipv6s).sorted()) {
                    if (!safeLiteral(ip, v4)) continue
                    val dest = "$fw -A UTAP_BLOCK -d $ip"
                    val reject = if (v4) " --reject-with icmp-port-unreachable" else ""
                    appendLine("$dest -j REJECT$reject || $dest -j DROP")
                }
                for (rule in valid.distinctBy { BlockRuleCodec.normalizeDomain(it.domain) to it.includeSubdomains }) {
                    val domain = BlockRuleCodec.normalizeDomain(rule.domain)
                    val hex = BlockRuleCodec.encodeDnsQnameHex(domain)
                    // xt_string supports at most 128 pattern bytes.
                    if (domain.length + 2 > 128) continue
                    for (proto in listOf("udp", "tcp")) {
                        val base = "$fw -A UTAP_BLOCK -p $proto --dport 53"
                        val pattern = "-m string --algo bm --hex-string '$hex' --icase -j REJECT || true"
                        if (rule.includeSubdomains) {
                            appendLine("$base $pattern")
                        } else {
                            // Anchor to the first question. Handle ordinary IP headers and TCP
                            // with or without timestamps. Other header layouts simply miss.
                            val ipHeader = if (v4) 20 else 40
                            val ipGuard = if (v4) "0>>24&0xff=0x45" else
                                "4>>8&0xff=" + if (proto == "tcp") "6" else "17"
                            for (transport in if (proto == "udp") listOf(8) else listOf(20, 32)) {
                                val tcp = proto == "tcp"
                                val guard = if (tcp) "$ipGuard&&${ipHeader + 12}>>28=${transport / 4}" else ipGuard
                                val start = ipHeader + transport + 12 + if (tcp) 2 else 0
                                appendLine("$base -m u32 --u32 '$guard' -m string --from $start " +
                                    "--to ${start + domain.length + 2} ${pattern.removePrefix("-m string ")}")
                            }
                        }
                    }
                }
            }
            for (tool in families) appendLine("fw_$tool -I OUTPUT 1$owner -j UTAP_BLOCK")
        }
    }

    private fun safeLiteral(ip: String, v4: Boolean): Boolean {
        // getByName must only see numeric literals, never trigger a DNS lookup here.
        if (v4) {
            val octets = ip.split('.')
            if (octets.size != 4 || octets.any {
                    it.toIntOrNull()?.takeIf { n -> n in 0..255 }?.toString() != it
                }) return false
        } else if (':' !in ip || !ip.matches(Regex("[a-fA-F0-9:]+"))) return false
        val addr = try { InetAddress.getByName(ip) } catch (_: UnknownHostException) { return false }
        return (addr is Inet4Address) == v4 && DomainBlockManager.isSafeToBlockIp(addr)
    }
}

class DomainBlockManager(
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val runner: suspend (String) -> Result<String> = ::runRootScript,
) {
    suspend fun apply(rules: List<BlockRule>, targetUid: Int? = null): Result<BlockApplyResult> = withContext(Dispatchers.IO) {
        captureFailure {
            val active = rules.filter { it.enabled && BlockRuleCodec.isValidDomain(it.domain) }
            if (active.isEmpty()) {
                clear().getOrThrow()
                return@captureFailure BlockApplyResult(0, 0, 0, targetUid, AppI18n.blockNoActiveRules())
            }
            val v4 = mutableSetOf<String>()
            val v6 = mutableSetOf<String>()
            var unresolved = 0
            for (domain in active.map { BlockRuleCodec.normalizeDomain(it.domain) }.distinct()) {
                val addresses = try { resolver(domain) } catch (_: UnknownHostException) { emptyList() }
                if (addresses.isEmpty()) unresolved++
                for (addr in addresses.filter(::isSafeToBlockIp)) {
                    val ip = addr.hostAddress ?: continue
                    if (addr is Inet4Address) v4.add(ip) else v6.add(ip.substringBefore('%'))
                }
            }
            val script = DomainBlockScriptBuilder.buildApplyScript(active, v4, v6, targetUid)
            firewallLock.withLock { runner(script).getOrThrow() }
            val ips = v4.size + v6.size
            val dns = active.map { BlockRuleCodec.normalizeDomain(it.domain) to it.includeSubdomains }
                .distinct().count { it.first.length + 2 <= 128 }
            val scope = targetUid?.let { "UID $it" } ?: AppI18n.allApps()
            BlockApplyResult(active.size, ips, dns, targetUid,
                AppI18n.blockApplySummary(scope, active.size, ips, dns, unresolved))
        }
    }

    suspend fun clear(): Result<Unit> = captureFailure {
        firewallLock.withLock { runner(DomainBlockScriptBuilder.buildClearScript()).getOrThrow() }
        Unit
    }

    companion object {
        private val firewallLock = Mutex()

        private inline fun <T> captureFailure(action: () -> T): Result<T> = try {
            Result.success(action())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

        fun isSafeToBlockIp(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress) return false
            val bytes = addr.address
            return if (addr is Inet6Address) {
                !addr.isIPv4CompatibleAddress && (bytes[0].toInt() and 0xfe) != 0xfc &&
                    !(bytes.take(10).all { it == 0.toByte() } && bytes[10] == (-1).toByte() && bytes[11] == (-1).toByte())
            } else bytes[0] != 0.toByte() && !bytes.all { it == (-1).toByte() }
        }

        suspend fun runRootScript(script: String): Result<String> = withContext(Dispatchers.IO) {
            captureFailure {
                // Redirect to a private file so a full pipe cannot stall waitFor.
                val output = File.createTempFile("utap-firewall-", ".log")
                try {
                    val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).redirectOutput(output).start()
                    try {
                        check(process.waitFor(10, TimeUnit.SECONDS)) { AppI18n.blockCommandTimeout() }
                        val message = output.inputStream().use { input ->
                            val buffer = ByteArray(8192)
                            val count = input.read(buffer)
                            if (count > 0) String(buffer, 0, count, Charsets.UTF_8) else ""
                        }
                        check(process.exitValue() == 0) { AppI18n.blockCommandFailed(message) }
                        message
                    } finally { process.destroyForcibly() }
                } finally { output.delete() }
            }
        }
    }
}
