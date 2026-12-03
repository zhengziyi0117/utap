package dev.utap.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class DomainBlockManagerTest {
    private val rule = BlockRule("ads", "ads.example.com")
    private val public4 = "93.184.216.34"
    private val public6 = "2606:2800:220:1::248"
    private val protectedIps = listOf("127.0.0.1", "127.8.7.6", "::1", "0.0.0.0", "::",
        "192.168.1.10", "10.0.0.1", "172.16.0.1", "172.31.255.255", "169.254.1.1",
        "fe80::1", "febf::1", "fd12::1", "fc00::1", "::ffff:127.0.0.1")

    @Test fun normalizesWildcardAuthorityPortPathAndIdn() {
        assertEquals("ads.example.com", BlockRuleCodec.normalizeDomain("  *.ADS.Example.COM.  "))
        assertEquals("xn--bcher-kva.example", BlockRuleCodec.normalizeDomain("HTTPS://*.Bücher.Example:443/path?q=1"))
        assertTrue(BlockRuleCodec.isValidDomain("https://A-1.example:8443/test"))
        assertTrue(BlockRuleCodec.isValidDomain("*.bücher.example"))
    }

    @Test fun rejectsMalformedLabelsAndShellSyntaxBeforeDiscardingUrlParts() {
        for (raw in listOf("example.com;id", "x.example\nwhoami", "x.example|sh", "x.example'foo", "x.example\$(id)",
            "https://x.example/a;id", "bad host.example", "user@x.example", "example.com:80;id")) {
            assertEquals(raw, "", BlockRuleCodec.normalizeDomain(raw))
            assertFalse(raw, BlockRuleCodec.isValidDomain(raw))
        }
        for (raw in listOf("", "localhost", "localhost.", "*.localhost", "-ads.example", "ads-.example",
            "a..example", "a_b.example", ".example", "a".repeat(64) + ".com", "a.".repeat(127) + "com")) {
            assertFalse(raw, BlockRuleCodec.isValidDomain(raw))
        }
    }

    @Test fun codecRoundTripPreservesOrderTextAndFlags() {
        val rules = listOf(rule.copy(note = "含引号\"和换行\n"), rule.copy(id = "2", domain = "*.Bücher.Example",
            includeSubdomains = false, enabled = false))
        assertEquals(rules, BlockRuleCodec.deserialize(BlockRuleCodec.serialize(rules)))
        assertEquals(listOf(rule), BlockRuleCodec.deserialize("""[{"id":"ads","domain":"ads.example.com"}]"""))
        assertTrue(BlockRuleCodec.deserialize("[]").isEmpty())
    }

    @Test fun dnsLabelLengthsAreHexAndSuffixKeepsEveryConfiguredLabel() {
        assertEquals("|03|ads|07|example|03|com|00|", BlockRuleCodec.encodeDnsQnameHex(rule.domain))
        assertEquals("|07|example|03|com|00|", BlockRuleCodec.encodeDnsQnameHex("*.example.com"))
        assertEquals("|0a|abcdefghij|03|com|00|", BlockRuleCodec.encodeDnsQnameHex("abcdefghij.com"))
        val rules = listOf(rule.copy(includeSubdomains = false), rule.copy(domain = "*.example.com"))
        val script = DomainBlockScriptBuilder.buildApplyScript(rules, emptySet(), emptySet())
        val exact = script.lines().filter { "|03|ads" in it }
        val suffix = script.lines().filter { "'|07|example" in it }
        assertTrue(exact.any { "-p udp" in it && "--from 40 --to 57" in it })
        assertTrue(exact.any { "-p tcp" in it && "--from 54 --to 71" in it })
        assertTrue(exact.all { "--from " in it && "--to " in it })
        assertEquals(4, suffix.size)
        assertTrue(suffix.all { "--from" !in it })
        assertTrue((exact + suffix).all { "--dport 53" in it && it.endsWith("|| true") })
    }

    @Test fun rejectsLocalIpsAndAcceptsPublicAddressesAtPrivateRangeBoundaries() {
        for (ip in protectedIps) assertFalse(ip, DomainBlockManager.isSafeToBlockIp(InetAddress.getByName(ip)))
        for (ip in listOf(public4, public6, "172.15.255.255", "172.32.0.0")) {
            assertTrue(ip, DomainBlockManager.isSafeToBlockIp(InetAddress.getByName(ip)))
        }
    }

    @Test fun clearRemovesGlobalAndPreviouslyScopedJumpsAndOnlyFlushesItsOwnChain() {
        val script = DomainBlockScriptBuilder.buildClearScript()
        for (tool in listOf("iptables", "ip6tables")) {
            assertTrue(script.contains("$tool -w"))
            assertTrue(script.contains("fw_$tool -D OUTPUT -j UTAP_BLOCK"))
            assertTrue(script.contains("fw_$tool -D OUTPUT -m owner --uid-owner"))
            assertTrue(script.contains("fw_$tool -F UTAP_BLOCK"))
            assertTrue(script.contains("fw_$tool -X UTAP_BLOCK"))
        }
        assertTrue(script.lines().filter { " -F " in it || " -X " in it }.all { it.endsWith(" UTAP_BLOCK") })
    }

    @Test fun applyScriptScopesBothFamiliesAndValidatesEveryInterpolatedDestination() {
        val rules = listOf(rule, rule.copy(domain = "off.example", enabled = false), rule.copy(domain = "bad.example;id"))
        val script = DomainBlockScriptBuilder.buildApplyScript(rules,
            protectedIps.toSet() + listOf(public4, "1.2.3.4;id", "0x7f.0.0.1", "0177.0.0.1", "host.example"),
            protectedIps.toSet() + listOf(public6, "::1;id"), 10123)
        assertTrue(script.startsWith(DomainBlockScriptBuilder.buildClearScript()))
        for (tool in listOf("iptables", "ip6tables")) {
            assertTrue(script.contains("fw_$tool -N UTAP_BLOCK"))
            assertTrue(script.contains("fw_$tool -I OUTPUT 1 -m owner --uid-owner 10123 -j UTAP_BLOCK"))
        }
        assertTrue(script.contains("-d $public4 -j REJECT --reject-with icmp-port-unreachable || fw_iptables -A UTAP_BLOCK -d $public4 -j DROP"))
        assertTrue(script.contains("-d $public6 -j REJECT || fw_ip6tables -A UTAP_BLOCK -d $public6 -j DROP"))
        for (ip in protectedIps) assertFalse(ip, script.contains("-d $ip -j REJECT"))
        for (bad in listOf("off|", "bad.example", ";id", "0177.", "host.example", "-F OUTPUT")) assertFalse(bad, bad in script)
        assertTrue(script.indexOf("-d 127.0.0.0/8 -j RETURN") < script.indexOf("--dport 53"))
        val global = DomainBlockScriptBuilder.buildApplyScript(listOf(rule), emptySet(), emptySet())
        assertEquals(2, global.lines().count { it.endsWith("-I OUTPUT 1 -j UTAP_BLOCK") })
    }

    @Test fun managerResolvesOnlyEnabledValidHostsDeduplicatesIpsAndReportsDnsAttempts() = runBlocking {
        val lookups = mutableListOf<String>()
        val scripts = mutableListOf<String>()
        val manager = DomainBlockManager({ host ->
            lookups.add(host)
            if (host == "unknown.example") throw UnknownHostException(host)
            (protectedIps + listOf(public4, public4, public6)).map { InetAddress.getByName(it) }
        }, { scripts.add(it); Result.success("") })
        val result = manager.apply(listOf(rule, rule.copy(id = "dup", domain = "*.ADS.example.com"),
            rule.copy(domain = "unknown.example"), rule.copy(domain = "off.example", enabled = false),
            rule.copy(domain = "bad;id")), 12345).getOrThrow()
        assertEquals(listOf(rule.domain, "unknown.example"), lookups)
        assertEquals(3, result.activeRules)
        assertEquals(2, result.blockedIps)
        assertEquals(2, result.dnsRules)
        assertEquals(12345, result.targetUid)
        assertTrue("1 个域名未解析" in result.summary)
        assertTrue("--uid-owner 12345" in scripts.single())
        assertFalse("-d 127.0.0.1 -j REJECT" in scripts.single())
    }

    @Test fun noActiveRulesAndExplicitClearUseOnlyCleanupAndPropagateFailures() = runBlocking {
        val scripts = mutableListOf<String>()
        val manager = DomainBlockManager({ error("unexpected DNS lookup") }, { scripts.add(it); Result.success("") })
        val result = manager.apply(listOf(rule.copy(enabled = false), rule.copy(domain = "localhost")), 42).getOrThrow()
        assertEquals(BlockApplyResult(0, 0, 0, 42, "无启用的拦截规则，已清理防火墙链"), result)
        manager.clear().getOrThrow()
        assertEquals(List(2) { DomainBlockScriptBuilder.buildClearScript() }, scripts)
        val failure = IllegalStateException("root denied")
        val failing = DomainBlockManager({ emptyList() }, { Result.failure(failure) })
        assertSame(failure, failing.apply(emptyList()).exceptionOrNull())
        assertSame(failure, failing.apply(listOf(rule)).exceptionOrNull())
        assertSame(failure, failing.clear().exceptionOrNull())
    }
}
