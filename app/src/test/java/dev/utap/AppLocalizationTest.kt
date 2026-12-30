package dev.utap

import dev.utap.data.*
import dev.utap.ui.activeFilters
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Locale

class AppLocalizationTest {
    @After
    fun resetLang() {
        AppI18n.current = AppLang.ZH_CN
    }

    @Test
    fun resolvesLocalesCorrectly() {
        assertEquals(AppLang.EN, AppI18n.resolve(Locale.US))
        assertEquals(AppLang.EN, AppI18n.resolve(Locale.FRANCE))
        assertEquals(AppLang.EN, AppI18n.resolve(null))
        assertEquals(AppLang.ZH_CN, AppI18n.resolve(Locale.SIMPLIFIED_CHINESE))
        assertEquals(AppLang.ZH_CN, AppI18n.resolve(Locale.forLanguageTag("zh-Hans-CN")))
        assertEquals(AppLang.ZH_TW, AppI18n.resolve(Locale.TRADITIONAL_CHINESE))
        assertEquals(AppLang.ZH_TW, AppI18n.resolve(Locale.forLanguageTag("zh-HK")))
        assertEquals(AppLang.ZH_TW, AppI18n.resolve(Locale.forLanguageTag("zh-Hant")))
        assertEquals(AppLang.JA, AppI18n.resolve(Locale.JAPAN))
    }

    @Test
    fun appLanguageParsesTagsAndLocales() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.ZH_CN, AppLanguage.fromTag("zh-CN"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-TW"))
        assertEquals(AppLanguage.ZH_TW, AppLanguage.fromTag("zh-Hant-HK"))
        assertEquals(AppLanguage.EN, AppLanguage.fromTag("en"))
        assertEquals(AppLanguage.JA, AppLanguage.fromTag("ja"))
        assertEquals(AppLanguage.EN, AppLanguage.fromLocale(Locale.GERMANY))
        assertEquals(AppLanguage.JA, AppLanguage.fromLocale(Locale.JAPANESE))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLocale(Locale.ROOT))
    }

    @Test
    fun liveIslandChipsFitLimitAcrossAllLocales() {
        val counts = listOf(0, 1, 999, 1000, 999_999, 1_000_000)
        for (lang in AppLang.entries) {
            AppI18n.withLang(lang) {
                val init = CaptureLiveIsland.notificationText(0, 0L, "", starting = true)
                assertTrue("starting chip too long in $lang: ${init.chip}", init.chip.length <= 7)
                assertTrue(init.content.isNotBlank())
                for (count in counts) {
                    val chip = CaptureLiveIsland.shortChipText(count)
                    assertTrue("chip too long for $count in $lang: $chip", chip.length <= 7)
                    val info = CaptureLiveIsland.notificationText(count, count * 128L, "", starting = false)
                    assertTrue(info.title.contains("uTap"))
                    assertEquals(chip, info.chip)
                }
            }
        }
    }

    @Test
    fun bodyInspectionSupportsEnumAndLegacyKeysAndLocalizesOutputs() {
        val encoded = BodyInspection.transform(BodyTransformTool.BASE64_ENCODE, "utap")
        assertEquals("dXRhcA==", encoded)
        assertEquals("utap", BodyInspection.transform("Base64 解码", encoded))
        val formatted = BodyInspection.transform(BodyTransformTool.JSON_FORMAT, "{\"a\":1}")
        assertEquals(BodyInspection.pretty("{\"a\":1}"), formatted)
        assertTrue(formatted.contains("\"a\": 1"))

        val protoBytes = byteArrayOf(0x08, 0x2A) // field 1 = varint 42
        AppI18n.withLang(AppLang.EN) {
            assertEquals("(Empty body)", BodyInspection.preview(byteArrayOf()))
            val grpcEmpty = BodyInspection.grpc(byteArrayOf(), false)
            assertEquals("gRPC body is empty", grpcEmpty)
            val proto = BodyInspection.protobuf(protoBytes)
            assertTrue(proto.contains("Protobuf field numbers"))
            assertTrue(proto.contains("Field 1: 42"))
        }
        AppI18n.withLang(AppLang.JA) {
            assertEquals("（本文なし）", BodyInspection.preview(byteArrayOf()))
            val grpcEmpty = BodyInspection.grpc(byteArrayOf(), false)
            assertEquals("gRPC 本文が空です", grpcEmpty)
            val proto = BodyInspection.protobuf(protoBytes)
            assertTrue(proto.contains("フィールド番号"))
            assertTrue(proto.contains("フィールド 1: 42"))
        }
    }

    @Test
    fun packetActionsRecognizesAllUnknownHostSentinels() {
        val sentinels = listOf("", "未知目标", "未知目標", "Unknown target", "不明なホスト")
        for (host in sentinels) {
            assertTrue("expected unknown host for '$host'", AppI18n.isUnknownHost(host))
            val packet = Packet(id = 1L, host = host, path = "/test", method = "GET", app = "Test", bytes = 0, pid = 1, request = "")
            assertEquals("", PacketActions.url(packet))
        }
        assertFalse(AppI18n.isUnknownHost("example.com"))
    }

    @Test
    fun translatedFilterLabelsDoNotChangeCriteriaOrSplitUnknownHosts() {
        val filter = RequestFilter(onlyIssues = true, protocol = "HTTP/3", order = RequestOrder.SIZE)
        val hosts = AppLang.entries.map { AppI18n.withLang(it) { AppI18n.unknownHost() } }
        val apps = AppLang.entries.map { AppI18n.withLang(it) { AppI18n.unknownApp() } }
        val labels = AppLang.entries.map { lang ->
            AppI18n.withLang(lang) {
                assertEquals(1, hosts.map(RequestFilter::domain).distinct().size)
                assertTrue(apps.all(AppI18n::isUnknownApp))
                assertFalse(AppI18n.isUnknownApp("Example"))
                val chips = filter.activeFilters()
                assertEquals(filter.copy(protocol = ""), chips.single { it.first == "HTTP/3 (QUIC)" }.second)
                chips.single { !it.second.onlyIssues }.first
            }
        }
        assertEquals(4, labels.distinct().size)
    }

    @Test
    fun updateErrorsUseTheActiveLanguageWithoutChangingChannelSelection() {
        val errors = AppLang.entries.map { lang ->
            AppI18n.withLang(lang) {
                assertEquals(UpdateChannel.PREVIEW, UpdateChannel.defaultFor("0.8.0-preview.2"))
                assertEquals(UpdateChannel.STABLE, UpdateChannel.defaultFor("0.8.0"))
                assertThrows(IllegalArgumentException::class.java) { UpdateInstaller.redirect("http://example.org") }.message
            }
        }
        assertEquals(4, errors.distinct().size)
    }

    @Test
    fun parsersAndReplayErrorsLocalizeInEnglishAndJapanese() {
        val invalidDomainErrEn = AppI18n.withLang(AppLang.EN) {
            runCatching { BlockRuleCodec.encodeDnsQnameHex("not a domain!") }.exceptionOrNull()?.message.orEmpty()
        }
        val invalidDomainErrJa = AppI18n.withLang(AppLang.JA) {
            runCatching { BlockRuleCodec.encodeDnsQnameHex("not a domain!") }.exceptionOrNull()?.message.orEmpty()
        }
        assertTrue(invalidDomainErrEn.contains("valid domain", ignoreCase = true))
        assertTrue(invalidDomainErrJa.contains("ドメイン"))

        val replayErrEn = AppI18n.withLang(AppLang.EN) {
            runCatching { PacketReplay.toCurl(ReplayRequest("GET", "ftp://example.com", "", "")) }.exceptionOrNull()?.message.orEmpty()
        }
        val replayErrJa = AppI18n.withLang(AppLang.JA) {
            runCatching { PacketReplay.toCurl(ReplayRequest("GET", "ftp://example.com", "", "")) }.exceptionOrNull()?.message.orEmpty()
        }
        assertTrue(replayErrEn.contains("http://"))
        assertTrue(replayErrJa.contains("HTTP") || replayErrJa.contains("http://"))

        val emittedEn = mutableListOf<Packet>()
        AppI18n.withLang(AppLang.EN) {
            val parser = TlsStreamParser({ emittedEn.add(it) })
            parser.accept(TlsChunk("1:0x1:1", 1L, 1, 1000, "t", false, byteArrayOf(), original = 16))
            parser.flush()
        }
        assertTrue(emittedEn.isNotEmpty())
        assertEquals("Unknown target", emittedEn.first().host)
        assertEquals("Unrecognized TLS plaintext", emittedEn.first().path)
        assertTrue(emittedEn.first().decodingNote.contains("16"))

        val emittedJa = mutableListOf<Packet>()
        AppI18n.withLang(AppLang.JA) {
            val parser = TlsStreamParser({ emittedJa.add(it) })
            parser.accept(TlsChunk("1:0x2:1", 1L, 1, 1000, "t", false, byteArrayOf(), original = 16))
            parser.flush()
        }
        assertTrue(emittedJa.isNotEmpty())
        assertEquals("不明なホスト", emittedJa.first().host)
        assertEquals("未識別 TLS 平文", emittedJa.first().path)
        assertTrue(emittedJa.first().decodingNote.contains("16"))
    }

    @Test
    fun webInspectorServesLocalizedHtmlAndApiErrors() {
        val server = WebInspectorServer(
            statusProvider = { JSONObject().put("status", "IDLE") },
            packetsProvider = { emptyList() },
            onClear = {},
            onExportJson = { "{}" },
            bindAddress = "127.0.0.1",
        )
        val (port, token) = server.start(0)
        try {
            AppI18n.withLang(AppLang.EN) {
                val loginConn = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
                assertEquals(401, loginConn.responseCode)
                val loginHtml = loginConn.errorStream.bufferedReader().readText()
                loginConn.disconnect()
                assertTrue(loginHtml.contains("<html lang=\"en\">"))
                assertTrue(loginHtml.contains("\"en\""))
                assertTrue(loginHtml.contains("\"zh-CN\""))
                assertTrue(loginHtml.contains("\"zh-TW\""))
                assertTrue(loginHtml.contains("\"ja\""))

                val errConn = URL("http://127.0.0.1:$port/api/packets").openConnection() as HttpURLConnection
                assertEquals(401, errConn.responseCode)
                val errJson = JSONObject(errConn.errorStream.bufferedReader().readText())
                errConn.disconnect()
                assertTrue(errJson.getString("error").contains("token", ignoreCase = true))
            }

            AppI18n.withLang(AppLang.JA) {
                val pageConn = URL("http://127.0.0.1:$port/?token=$token").openConnection() as HttpURLConnection
                assertEquals(200, pageConn.responseCode)
                val html = pageConn.inputStream.bufferedReader().readText()
                pageConn.disconnect()
                assertTrue(html.contains("<html lang=\"ja\">"))
                assertTrue(html.contains("\"en\""))
                assertTrue(html.contains("\"zh-CN\""))
                assertTrue(html.contains("\"zh-TW\""))
                assertTrue(html.contains("\"ja\""))
                assertTrue(html.contains("id=\"langSel\""))

                val notFound = URL("http://127.0.0.1:$port/api/packet?id=999&token=$token").openConnection() as HttpURLConnection
                assertEquals(404, notFound.responseCode)
                val nfJson = JSONObject(notFound.errorStream.bufferedReader().readText())
                notFound.disconnect()
                assertTrue(nfJson.getString("error").contains("パケット"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun displayPacketPathLocalizesPlaceholderHttp2Streams() {
        val grpcPacket = Packet(
            id = 1L, app = "bilibili", host = "cm.bilibili.com", path = "HTTP/2 stream 5",
            method = "RESP", status = 200, protocol = "HTTP/2", bytes = 565, pid = 100,
            request = "", responseHeaders = ":status: 200\ncontent-type: application/grpc",
            streamId = 5,
        )
        val barePacket = grpcPacket.copy(id = 2L, path = "HTTP/2 stream 7", responseHeaders = ":status: 200", streamId = 7)
        val normalPacket = grpcPacket.copy(id = 3L, path = "/x/v2/feed", method = "GET")

        AppI18n.withLang(AppLang.EN) {
            assertEquals("Path not captured · gRPC", AppI18n.displayPacketPath(grpcPacket))
            assertEquals("Path not captured · gRPC (HTTP/2 stream #5)", AppI18n.displayPacketPath(grpcPacket, includeStreamId = true))
            assertEquals("Path not captured", AppI18n.displayPacketPath(barePacket))
            assertEquals("/x/v2/feed", AppI18n.displayPacketPath(normalPacket))
        }
        AppI18n.withLang(AppLang.ZH_CN) {
            assertEquals("未捕获路径 · gRPC", AppI18n.displayPacketPath(grpcPacket))
            assertEquals("未捕获路径 · gRPC（HTTP/2 流 #5）", AppI18n.displayPacketPath(grpcPacket, includeStreamId = true))
            assertEquals("未捕获路径", AppI18n.displayPacketPath(barePacket))
        }
        AppI18n.withLang(AppLang.ZH_TW) {
            assertEquals("未擷取路徑 · gRPC", AppI18n.displayPacketPath(grpcPacket))
            assertEquals("未擷取路徑 · gRPC（HTTP/2 串流 #5）", AppI18n.displayPacketPath(grpcPacket, includeStreamId = true))
        }
        AppI18n.withLang(AppLang.JA) {
            assertEquals("パス未取得 · gRPC", AppI18n.displayPacketPath(grpcPacket))
            assertEquals("パス未取得 · gRPC（HTTP/2 ストリーム #5）", AppI18n.displayPacketPath(grpcPacket, includeStreamId = true))
        }
        assertTrue(RequestFilter(query = "未捕获路径").matches(grpcPacket))
        assertTrue(RequestFilter(query = "gRPC").matches(grpcPacket))
    }
}
