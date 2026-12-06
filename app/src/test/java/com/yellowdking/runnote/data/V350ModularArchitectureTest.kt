package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.registry.InlineBlockExtractResult
import com.yellowdking.runnote.core.registry.InlineBlockExtractor
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import com.yellowdking.runnote.core.registry.NoteTypeSpec
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.core.relay.SevenTapDetector
import com.yellowdking.runnote.ui.editors.TextTableModel
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V350ModularArchitectureTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Before
    fun setUp() {
        DiagLogger.clear()
        NoteBlockRegistry.resetDefaults()
    }

    @After
    fun tearDown() {
        DiagLogger.clear()
        NoteBlockRegistry.resetDefaults()
    }

    @Test
    fun sevenTapDetectorTriggersAtSevenTapsAndResetsAfterWindowTimeout() {
        val detector = SevenTapDetector(windowMs = 2500L, threshold = 7)

        // 6 taps within 2500ms should not trigger yet
        for (i in 0 until 6) {
            assertFalse("Tap ${i + 1} must not trigger early", detector.registerTap(nowMs = 1_000L + i * 300L))
        }
        assertEquals(6, detector.currentCount())

        // 7th tap within 2500ms triggers and resets counter
        assertTrue("7th tap within window must trigger", detector.registerTap(nowMs = 2_800L))
        assertEquals(0, detector.currentCount())

        // Partial sequence followed by > 2500ms gap resets to tap 1
        for (i in 0 until 5) {
            assertFalse(detector.registerTap(nowMs = 10_000L + i * 200L))
        }
        assertEquals(5, detector.currentCount())

        // Wait 2501ms after last tap (10_800L + 2_501L = 13_301L) -> resets to 1
        assertFalse(detector.registerTap(nowMs = 13_301L))
        assertEquals(1, detector.currentCount())

        // Subsequent 5 taps bring count to 6 (still false), 6th additional tap (7th total) triggers
        for (i in 1..5) {
            assertFalse(detector.registerTap(nowMs = 13_301L + i * 250L))
        }
        assertTrue(detector.registerTap(nowMs = 13_301L + 6 * 250L))
    }

    @Test
    fun relayGateManagerNormalizesModesBlocksDefaultsAndVerifiesPasscode() {
        assertEquals(setOf("ocr", "sync", "voice"), RelayGateManager.SERVICES)

        assertEquals("offline", RelayGateManager.normalizeMode(" OFFLINE "))
        assertEquals("builtin", RelayGateManager.normalizeMode("builtin"))
        assertEquals("builtin_cn", RelayGateManager.normalizeMode("BUILTIN_CN"))
        assertEquals("custom", RelayGateManager.normalizeMode("Custom"))
        assertEquals("builtin", RelayGateManager.normalizeMode(null))
        assertEquals("builtin", RelayGateManager.normalizeMode("unexpected_mode"))

        assertTrue(RelayGateManager.isDefaultBlocked("builtin"))
        assertTrue(RelayGateManager.isDefaultBlocked(""))
        assertFalse(RelayGateManager.isDefaultBlocked("offline"))
        assertFalse(RelayGateManager.isDefaultBlocked("builtin_cn"))
        assertFalse(RelayGateManager.isDefaultBlocked("custom"))

        assertTrue(RelayGateManager.isOutboundBlocked("builtin"))
        assertTrue(RelayGateManager.isOutboundBlocked("offline"))
        assertFalse(RelayGateManager.isOutboundBlocked("builtin_cn"))
        assertFalse(RelayGateManager.isOutboundBlocked("custom"))

        assertEquals("本地离线", RelayGateManager.statusLabel("offline", "", 0, 18620))
        assertEquals("官方中继", RelayGateManager.statusLabel("builtin", "", 0, 18620))
        assertEquals("真·官方中继", RelayGateManager.statusLabel("builtin_cn", "", 0, 18620))
        assertEquals("未配置自定义中继", RelayGateManager.statusLabel("custom", "", 0, 18620))
        assertEquals("ocr.example.internal:18620", RelayGateManager.statusLabel("custom", "ocr.example.internal", 0, 18620))

        val validCode = byteArrayOf(0x31, 0x30, 0x30, 0x31, 0x78, 0x78, 0x62, 0x6f, 0x78).toString(Charsets.US_ASCII)
        assertTrue(RelayGateManager.verifyUnlockPasscode(validCode))
        assertFalse(RelayGateManager.verifyUnlockPasscode("wrong-passcode"))
        assertFalse(RelayGateManager.verifyUnlockPasscode(""))
    }

    @Test
    fun diagLoggerCapsAt200EntriesAndRedactsIpsPathsAndTokensInExportJson() {
        for (i in 1..245) {
            DiagLogger.record(
                code = "VAULT-SEQ-$i",
                message = "Event #$i",
                detail = "idx=$i",
            )
        }
        assertEquals(DiagLogger.MAX_EVENTS, DiagLogger.size())
        val snap = DiagLogger.snapshot()
        assertEquals(200, snap.size)
        assertEquals("VAULT-SEQ-46", snap.first().code)
        assertEquals("VAULT-SEQ-245", snap.last().code)

        DiagLogger.clear()
        val testIpv4 = "198.51.100.88:18620"
        val testIpv6 = "[2001:db8::cafe]:54843"
        val unixPath = "/data/user/0/com.yellowdking.runnote/files/RunNoteConfig/notes/secret_note.rn"
        val winPath = "C:\\Users\\demo\\AppData\\Local\\RunNoteConfig\\vault.json"
        val relaySecret = "synctool://relay?v=1&u=https%3A%2F%2Frelay.example.com#k=SuperSecretRelayKey999"

        DiagLogger.record(
            code = "OCR-CONN-ERR",
            message = "Failed endpoint http://$testIpv4 and $testIpv6 reading $unixPath",
            detail = "win=$winPath uri=$relaySecret Bearer TopSecretJwtTokenAbc123",
        )

        val exported = DiagLogger.exportJson("3.5.0")
        assertFalse("Raw IPv4 must be redacted", testIpv4 in exported)
        assertFalse("198.51.100.88" in exported)
        assertFalse("Raw IPv6 must be redacted", "2001:db8::cafe" in exported)
        assertFalse("Unix path must be redacted", unixPath in exported)
        assertFalse("secret_note.rn" in exported)
        assertFalse("Windows path must be redacted", "AppData" in exported)
        assertFalse("Relay key fragment must be redacted", "SuperSecretRelayKey999" in exported)
        assertFalse("Bearer token must be redacted", "TopSecretJwtTokenAbc123" in exported)

        val parsed = RunNoteJson.parseToJsonElement(exported).jsonObject
        assertEquals("3.5.0", parsed["appVersion"]?.jsonPrimitive?.content)
        assertEquals(1, parsed["eventCount"]?.jsonPrimitive?.int)
        val firstEvent = parsed["events"]!!.jsonArray.single().jsonObject
        assertEquals("OCR-CONN-ERR", firstEvent["code"]?.jsonPrimitive?.content)
        assertTrue("[IP]" in firstEvent["message"]!!.jsonPrimitive.content)
        assertTrue("[PATH]" in firstEvent["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun noteBlockRegistryCustomInlineBlockAndVaultSearchRoundTrip() {
        val customInlineRegex = Regex("""!\[[^\]]*\]\(checklist://[A-Za-z0-9_-]+\)""", RegexOption.IGNORE_CASE)
        NoteBlockRegistry.registerInlineBlock(
            InlineBlockExtractor(
                kind = "checklist_card",
                priority = 5,
                stripMarkdownPattern = customInlineRegex,
                extract = { content, _, _ ->
                    val cards = content["checklistCards"] as? JsonArray ?: return@InlineBlockExtractor InlineBlockExtractResult()
                    val terms = cards.mapNotNull { el ->
                        (el as? JsonObject)?.get("keyword")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    }
                    if (terms.isEmpty()) {
                        InlineBlockExtractResult()
                    } else {
                        InlineBlockExtractResult(
                            searchTerms = terms,
                            fallbackExcerpt = "[清单卡 · ${terms.size}]",
                        )
                    }
                },
            )
        )

        NoteBlockRegistry.registerNoteType(
            NoteTypeSpec(
                type = "kanban",
                label = "看板",
                defaultTitle = "未命名看板",
                defaultContent = {
                    buildJsonObject {
                        put("columns", buildJsonArray {})
                    }
                },
                extractSearchAndExcerpt = { note ->
                    val cols = (note.content["columns"] as? JsonArray)?.mapNotNull {
                        (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                    }.orEmpty()
                    cols.joinToString(" ") to if (cols.isNotEmpty()) "[看板 · ${cols.first()}]" else "空白看板"
                },
            )
        )

        val vaultDir = File(tmpDir.root, "vault_v350_registry")
        val vm = VaultManager(vaultDir, kdfIterations = 1_000)
        vm.initVault("local")

        val customInlineNote = vm.createNote(
            type = "text",
            title = "模块化扩展验证",
            content = buildJsonObject {
                put("markdown", "![任务](checklist://chk-01)")
                put("html", "")
                put("checklistCards", buildJsonArray {
                    add(buildJsonObject { put("keyword", "量子拓扑里程碑") })
                })
            },
        )

        val (directSearch, directExcerpt) = VaultManager.extractSearchAndExcerpt(customInlineNote)
        assertTrue("量子拓扑里程碑" in directSearch)
        assertEquals("[清单卡 · 1]", directExcerpt)

        val hits = vm.searchNotes("量子拓扑里程碑")
        assertEquals(1, hits.size)
        assertEquals(customInlineNote.id, hits.single().summary.id)
        assertEquals("[清单卡 · 1]", hits.single().summary.excerpt)

        val kanbanNote = vm.createNote(
            type = "kanban",
            content = buildJsonObject {
                put("columns", buildJsonArray {
                    add(buildJsonObject { put("name", "待发布队列") })
                })
            },
        )
        assertEquals("未命名看板", kanbanNote.title)
        val kanbanHits = vm.searchNotes("待发布队列")
        assertEquals(1, kanbanHits.size)
        assertEquals("[看板 · 待发布队列]", kanbanHits.single().summary.excerpt)

        // Also verify TextTableModel GFM <-> HTML round-trip
        val tbl = TextTableModel(
            headers = listOf("模块", "状态"),
            rows = listOf(listOf("核心网关", "已完成")),
            alignments = listOf("left", "center"),
        )
        val html = tbl.toHtml()
        val parsedFromHtml = TextTableModel.parseFromHtml(html)
        assertNotNull(parsedFromHtml)
        assertEquals(listOf("模块", "状态"), parsedFromHtml!!.headers)
        assertEquals(listOf(listOf("核心网关", "已完成")), parsedFromHtml.rows)
        assertEquals(listOf("left", "center"), parsedFromHtml.alignments)

        vm.forceClearMemory()
    }
}
