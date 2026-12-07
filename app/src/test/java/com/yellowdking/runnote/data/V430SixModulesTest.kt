package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.core.offline.AudioPcmDecoder
import com.yellowdking.runnote.core.offline.OcrLayoutEngine
import com.yellowdking.runnote.core.offline.OcrTextBox
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.offline.OfflineTtsPlayer
import com.yellowdking.runnote.core.offline.OfflineVoicePlusEngine
import com.yellowdking.runnote.core.offline.SpeakerTurn
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import com.yellowdking.runnote.core.search.SemanticVisionEngine
import com.yellowdking.runnote.core.sketch.SketchSmartEngine
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.ui.editors.TextTableModel
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V430SixModulesTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 1_000, historyMinIntervalMs = 0L, appVersion = "4.3.0")

    // =========================================================================
    // Module 1: SenseVoice ASR Cleaning, Speaker Diarization & WAV Denoising
    // =========================================================================

    @Test
    fun senseVoiceTagCleanSpeakerDiarizationAlignmentAndWavDenoising() = runBlocking {
        // 1. SenseVoice control token cleanup
        val cleaned = OfflineAiEngine.cleanSenseVoiceText("<|zh|><|NEUTRAL|><|Speech|><|withitn|>今天下午三点开产品评审会。")
        assertEquals("今天下午三点开产品评审会。", cleaned)

        // 2. Chronological speaker label normalization ("说话人 1", "说话人 2", ...)
        val rawSegments = listOf(
            TranscriptSegment(startMs = 0L, endMs = 2_400L, text = "我们先同步一下安卓端进度"),
            TranscriptSegment(startMs = 2_600L, endMs = 5_100L, text = "离线语音和搜图模块已经联调通过"),
            TranscriptSegment(startMs = 5_300L, endMs = 7_800L, text = "好，那今天整理完就开始回归测试"),
        )
        // Raw cluster IDs are arbitrary (e.g. 9 first, then 3, then 9 again)
        val turns = listOf(
            SpeakerTurn(startMs = 0L, endMs = 2_500L, rawSpeakerId = 9),
            SpeakerTurn(startMs = 2_550L, endMs = 5_200L, rawSpeakerId = 3),
            SpeakerTurn(startMs = 5_250L, endMs = 8_000L, rawSpeakerId = 9),
        )
        val aligned = OfflineVoicePlusEngine.alignSegmentsWithDiarization(rawSegments, turns)
        assertEquals(3, aligned.size)
        assertEquals("说话人 1", aligned[0].speaker)
        assertEquals("说话人 2", aligned[1].speaker)
        assertEquals("说话人 1", aligned[2].speaker)

        val formatted = OfflineVoicePlusEngine.formatTranscriptWithSpeakers(aligned)
        assertTrue(formatted.contains("说话人 1：我们先同步一下安卓端进度"))
        assertTrue(formatted.contains("说话人 2：离线语音和搜图模块已经联调通过"))

        // 3. Backward-compatible TranscriptSegment.speaker JSON round-trip
        val clip = VoiceClipData(
            id = "vc-diar-01",
            title = "双人评审录音",
            durationMs = 8_000L,
            transcript = formatted,
            transcriptSegments = aligned,
        )
        val encodedJson = encodeVoiceNoteContent(clip, includeClipMeta = true)
        val decodedClip = parseVoiceNoteContent(encodedJson)
        assertEquals(3, decodedClip.transcriptSegments.size)
        assertEquals("说话人 1", decodedClip.transcriptSegments[0].speaker)
        assertEquals("说话人 2", decodedClip.transcriptSegments[1].speaker)
        assertEquals("", TranscriptSegment(0L, 500L, "默认兼容无说话人字段").speaker)

        // 4. Pure-JVM PCM WAV denoising (quiet hiss frames suppressed, active 440Hz voice burst preserved)
        val sr = 16_000
        val totalSamples = sr // 1.0s
        val noisySamples = FloatArray(totalSamples) { i ->
            val hiss = if (i % 2 == 0) 0.035f else -0.035f
            if (i in (sr / 2) until totalSamples) {
                // Active speech-like 440Hz tone in second half
                (0.55 * sin(2.0 * PI * 440.0 * i.toDouble() / sr.toDouble())).toFloat() + hiss
            } else {
                // Background noise only in first half
                hiss
            }
        }
        val noisyWav = AudioPcmDecoder.encodeWavPcm16Mono(noisySamples, sr)
        val denoisedWav = OfflineVoicePlusEngine.denoiseAudioBytes(
            context = null,
            audioBytes = noisyWav,
            mime = "audio/wav",
        )
        assertNotNull(denoisedWav)
        assertTrue(AudioPcmDecoder.isRiffWav(denoisedWav!!))
        val denoisedSamples = AudioPcmDecoder.decodeWavPcm16(denoisedWav, sr)
        assertEquals(totalSamples, denoisedSamples.size)

        fun rmsRange(arr: FloatArray, start: Int, end: Int): Double {
            var sum = 0.0
            for (k in start until end) sum += arr[k].toDouble() * arr[k].toDouble()
            return sqrt(sum / (end - start).toDouble())
        }
        val noiseBefore = rmsRange(noisySamples, 800, sr / 2 - 400)
        val noiseAfter = rmsRange(denoisedSamples, 800, sr / 2 - 400)
        val voiceAfter = rmsRange(denoisedSamples, sr / 2 + 800, totalSamples - 400)
        assertTrue("Expected noise RMS reduction ($noiseAfter < $noiseBefore)", noiseAfter < noiseBefore * 0.75)
        assertTrue("Expected active voice energy preserved ($voiceAfter)", voiceAfter > 0.20)
    }

    // =========================================================================
    // Module 2: Layout-Aware OCR Table Reconstruction & Math Formula Engine
    // =========================================================================

    @Test
    fun ocrLayoutTableReconstructionAndMathFormulaLatexNormalization() {
        // 1. Synthesize a 360x200 white image with dark 3x3 grid rules
        val w = 360
        val h = 200
        val px = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        val hLines = listOf(20, 70, 125, 180)
        val vLines = listOf(20, 130, 240, 340)
        for (ry in hLines) {
            for (x in 20..340) px[ry * w + x] = 0xFF1E2420.toInt()
        }
        for (vx in vLines) {
            for (y in 20..180) px[y * w + vx] = 0xFF1E2420.toInt()
        }
        val rules = OcrLayoutEngine.detectGridRulesFromArgb(px, w, h)
        assertEquals(4, rules.horizontalYs.size)
        assertEquals(4, rules.verticalXs.size)

        val boxes = listOf(
            OcrTextBox("模块", 34, 34, 92, 56),
            OcrTextBox("耗时", 148, 34, 204, 56),
            OcrTextBox("状态", 258, 34, 314, 56),
            OcrTextBox("语音转写", 34, 86, 114, 108),
            OcrTextBox("38ms", 148, 86, 202, 108),
            OcrTextBox("通过", 258, 86, 306, 108),
            OcrTextBox("搜图索引", 34, 140, 114, 162),
            OcrTextBox("19ms", 148, 140, 202, 162),
            OcrTextBox("通过", 258, 140, 306, 162),
        )
        val layout = OcrLayoutEngine.analyzeLayout(boxes, rules)
        assertTrue(layout.hasTable)
        assertTrue(layout.tableMarkdown.contains("| 模块 | 耗时 | 状态 |"))
        assertTrue(layout.tableMarkdown.contains("| --- | --- | --- |"))
        assertTrue(layout.tableMarkdown.contains("| 语音转写 | 38ms | 通过 |"))
        assertTrue(layout.tableHtml.startsWith("<table class=\"rn-table\"><thead><tr><th>模块</th>"))

        val parsedTable = TextTableModel.parseFromGfmLines(layout.tableMarkdown.lines())
        assertNotNull("Reconstructed GFM table must be directly editable by TextTableModel", parsedTable)
        assertEquals(listOf("模块", "耗时", "状态"), parsedTable!!.headers)
        assertEquals(2, parsedTable.rows.size)

        // 2. Mathematical formula normalization (display $$...$$ and inline $...$)
        val pythagorean = OcrLayoutEngine.normalizeMathExpressionToLatex("x² + y² = r²")
        assertEquals("x^{2} + y^{2} = r^{2}", pythagorean)

        val rootIneq = OcrLayoutEngine.normalizeMathExpressionToLatex("√(a+b) ≤ α + β")
        assertTrue(rootIneq.contains("\\sqrt{a+b}"))
        assertTrue(rootIneq.contains("\\le"))
        assertTrue(rootIneq.contains("\\alpha"))
        assertTrue(rootIneq.contains("\\beta"))

        val calcExpr = OcrLayoutEngine.normalizeMathExpressionToLatex("∑ xᵢ ≥ ∫ f(x)dx")
        assertTrue(calcExpr.contains("\\sum"))
        assertTrue(calcExpr.contains("x_{i}"))
        assertTrue(calcExpr.contains("\\ge"))
        assertTrue(calcExpr.contains("\\int"))

        val (standaloneBlock, blockFormulas) = OcrLayoutEngine.formatLineWithMath("x² + y² = r²")
        assertEquals("$$\nx^{2} + y^{2} = r^{2}\n$$", standaloneBlock)
        assertEquals(listOf("x^{2} + y^{2} = r^{2}"), blockFormulas)

        val (mixedProse, inlineFormulas) = OcrLayoutEngine.formatLineWithMath("圆的标准方程为 x² + y² = r²，满足对称性。")
        assertEquals("圆的标准方程为 \$x^{2} + y^{2} = r^{2}$，满足对称性。", mixedProse)
        assertEquals(1, inlineFormulas.size)
    }

    // =========================================================================
    // Module 3: Local Neural TTS Markdown Sanitizer & Sentence Splitter
    // =========================================================================

    @Test
    fun offlineTtsMarkdownCleanerAndSentenceChunking() {
        assertEquals(listOf(1.0f, 1.25f, 1.5f), OfflineTtsPlayer.SPEEDS)
        val md = """
            # 周会纪要
            关联 [[note-123|产品路线图]]，重点推进以下事项：
            - [x] 完成表格重建
            ![图片](asset://0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef)
            ![视频](video://vid-demo01)
            ```kotlin
            val hiddenCode = 42
            ```
        """.trimIndent()
        val speech = OfflineTtsPlayer.stripMarkdownForSpeech(md)
        assertTrue(speech.contains("周会纪要"))
        assertTrue(speech.contains("产品路线图"))
        assertTrue(speech.contains("完成表格重建"))
        assertFalse(speech.contains("note-123"))
        assertFalse(speech.contains("asset://"))
        assertFalse(speech.contains("video://"))
        assertFalse(speech.contains("hiddenCode"))

        val sentences = OfflineTtsPlayer.splitReadableSentences(md)
        assertTrue(sentences.isNotEmpty())
    }

    // =========================================================================
    // Module 4: Zero-Text Photo Search (`搜图`), Encrypted Cache & `相关推荐`
    // =========================================================================

    @Test
    fun zeroTextPhotoSearchEncryptedVisualCachePrivacyLockAndRelatedNotes() {
        // 1. Synthesize outdoor blue-sky + green-lawn PNG (zero text!)
        val imgW = 64
        val imgH = 64
        val outdoorPixels = IntArray(imgW * imgH) { idx ->
            val y = idx / imgW
            if (y < imgH / 2) {
                0xFF3898EC.toInt() // Crisp sky blue in upper half
            } else {
                0xFF3EA84E.toInt() // Lush green grass in lower half
            }
        }
        val outdoorPng = SemanticVisionEngine.encodeArgbToPng(outdoorPixels, imgW, imgH)
        val outdoorTags = SemanticVisionEngine.extractVisualTagsFromBytes(outdoorPng, "image/png")
        assertTrue("Expected 蓝天 in $outdoorTags", "蓝天" in outdoorTags)
        assertTrue("Expected 草地 in $outdoorTags", "草地" in outdoorTags)
        assertTrue("Expected sky in $outdoorTags", "sky" in outdoorTags)

        // 2. Synthesize dark terminal screenshot PNG with bright syntax-like horizontal strokes
        val codePixels = IntArray(imgW * imgH) { idx ->
            val x = idx % imgW
            val y = idx / imgW
            if (y in 8..54 && y % 5 == 0 && x in 6..52 && x % 3 != 0) {
                0xFF7CE38B.toInt()
            } else {
                0xFF161B22.toInt()
            }
        }
        val codePng = SemanticVisionEngine.encodeArgbToPng(codePixels, imgW, imgH)
        val codeTags = SemanticVisionEngine.extractVisualTagsFromBytes(codePng, "image/png")
        assertTrue("Expected 代码 in $codeTags", "代码" in codeTags)
        assertTrue("Expected screenshot in $codeTags", "screenshot" in codeTags)

        // 3. Vault integration: zero-text photo note searchable via scope = "image_semantic" (`搜图`)
        val vaultDir = File(tmpDir.root, "vault_v430_vision")
        val vm = newVault(vaultDir)
        vm.initVault("password", "Pass#4300")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val (photoAid, _) = vm.saveAsset(outdoorPng, "image/png")
        val photoMd = "![图片](asset://$photoAid)"
        val photoNote = vm.createNote(
            type = "text",
            title = "周末随手拍",
            tags = emptyList(),
            content = buildJsonObject {
                put("markdown", photoMd)
                put("html", markdownToHtml(photoMd))
                put("embeds", buildJsonArray {})
            },
        )

        val semanticHits = vm.searchNotes("蓝天", scope = "image_semantic")
        assertEquals(1, semanticHits.size)
        assertEquals(photoNote.id, semanticHits.first().summary.id)
        assertEquals("image_semantic", semanticHits.first().matchSource)

        val allScopeHits = vm.searchNotes("草地", scope = "all")
        assertEquals(1, allScopeHits.size)
        assertEquals("image_semantic", allScopeHits.first().matchSource)

        // 4. Verify `visual_tags_cache.enc` is encrypted on disk with zero plaintext leakage
        val cacheFile = File(vaultDir, "visual_tags_cache.enc")
        assertTrue("visual_tags_cache.enc must be persisted in vault directory", cacheFile.exists())
        val rawCacheDiskStr = cacheFile.readBytes().toString(Charsets.UTF_8)
        assertFalse("Plaintext visual tag must NEVER appear on disk", rawCacheDiskStr.contains("蓝天"))
        assertFalse("Plaintext English visual tag must NEVER appear on disk", rawCacheDiskStr.contains("landscape"))
        assertFalse("Plaintext assetId must NEVER appear on disk", rawCacheDiskStr.contains(photoAid))

        // Reload across Vault lock() -> unlock()
        vm.lock()
        assertFalse(vm.isUnlocked)
        vm.unlock("Pass#4300")
        assertEquals(1, vm.searchNotes("蓝天", scope = "image_semantic").size)

        // 5. Privacy lock invariant: locked note MUST NOT leak visual tags in `搜图` or `all`
        vm.setNoteLock(photoNote.id, passcode = "PhotoLock#9", biometricAllowed = false)
        vm.relockNote(photoNote.id)
        assertTrue(vm.isNoteLockedEffective(photoNote.id))
        assertTrue("Locked note must not leak visual tags in image_semantic", vm.searchNotes("蓝天", scope = "image_semantic").isEmpty())
        assertTrue("Locked note must not leak visual tags in all scope", vm.searchNotes("草地", scope = "all").isEmpty())

        assertEquals(photoNote.id, vm.unlockNoteWithPasscode(photoNote.id, "PhotoLock#9").id)
        assertFalse(vm.isNoteLockedEffective(photoNote.id))
        assertEquals(1, vm.searchNotes("蓝天", scope = "image_semantic").size)

        // 6. Semantic Related Notes (`相关推荐`) excluding self, already-linked notes, and locked notes
        val anchorNote = vm.createNote(
            type = "text",
            title = "分布式数据库索引设计",
            tags = listOf("存储", "架构"),
            content = buildJsonObject {
                put("markdown", "深入分析倒排索引、B+树存储引擎与向量余弦相似度检索优化")
                put("html", "<p>深入分析倒排索引、B+树存储引擎与向量余弦相似度检索优化</p>")
                put("embeds", buildJsonArray {})
            },
        )
        val relatedCandidate = vm.createNote(
            type = "text",
            title = "搜索引擎倒排索引调优",
            tags = listOf("存储"),
            content = buildJsonObject {
                put("markdown", "倒排索引分词权重与余弦相似度排序策略总结")
                put("html", "<p>倒排索引分词权重与余弦相似度排序策略总结</p>")
                put("embeds", buildJsonArray {})
            },
        )
        val linkedCandidate = vm.createNote(
            type = "text",
            title = "已显式关联的索引文档",
            tags = listOf("存储", "架构"),
            content = buildJsonObject {
                val md = "引用 [[${anchorNote.id}|分布式数据库索引设计]] 的倒排索引与余弦相似度细节"
                put("markdown", md)
                put("html", markdownToHtml(md))
                put("embeds", buildJsonArray {})
            },
        )
        val lockedCandidate = vm.createNote(
            type = "text",
            title = "机密存储引擎备忘",
            tags = listOf("存储", "架构"),
            content = buildJsonObject {
                put("markdown", "倒排索引与B+树存储引擎核心参数机密记录")
                put("html", "<p>倒排索引与B+树存储引擎核心参数机密记录</p>")
                put("embeds", buildJsonArray {})
            },
        )
        vm.setNoteLock(lockedCandidate.id, passcode = "Sec#430", biometricAllowed = false)
        vm.relockNote(lockedCandidate.id)
        assertEquals(1, NoteLinkGraphEngine.getRelationsForNote(vm, anchorNote.id).backlinks.size)

        val related = SemanticVisionEngine.computeRelatedNotes(vm, anchorNote.id, limit = 4)
        val relatedIds = related.map { it.id }
        assertTrue("Expected semantically similar unlinked note in recommendations", relatedCandidate.id in relatedIds)
        assertFalse("Self must never appear in recommendations", anchorNote.id in relatedIds)
        assertFalse("Already-linked note must be excluded from recommendations", linkedCandidate.id in relatedIds)
        assertFalse("Locked note must never leak into recommendations", lockedCandidate.id in relatedIds)

        // Locking the current note itself returns empty recommendations
        vm.setNoteLock(anchorNote.id, passcode = "Anc#430", biometricAllowed = false)
        vm.relockNote(anchorNote.id)
        assertTrue(SemanticVisionEngine.computeRelatedNotes(vm, anchorNote.id).isEmpty())

        vm.forceClearMemory()
    }

    // =========================================================================
    // Module 5: Sketch Freehand Shape Beautification (`图形规整`)
    // =========================================================================

    @Test
    fun sketchSmartEngineBeautifiesShapesAndPreservesHandwritingCurves() {
        // 1. Wobbly horizontal line
        val wobblyLine = SketchStroke(
            id = "s-line",
            points = (0..16).map { i ->
                val x = 20.0 + i * 10.0
                val y = 40.0 + sin(i * 0.9) * 1.6
                listOf(x, y)
            },
        )
        // 2. Wobbly single-stroke arrow: shaft (20,100)->(180,100) + acute wing (150,80)
        val wobblyArrowPts = ArrayList<List<Double>>().apply {
            for (i in 0..16) add(listOf(20.0 + i * 10.0, 100.0 + sin(i.toDouble()) * 1.0))
            for (i in 1..6) add(listOf(180.0 - i * 5.0, 100.0 - i * (20.0 / 6.0)))
        }
        val wobblyArrow = SketchStroke(id = "s-arrow", points = wobblyArrowPts)

        // 3. Wobbly closed triangle: (100,20) -> (180,150) -> (20,150) -> (101,21)
        fun lerpEdge(x0: Double, y0: Double, x1: Double, y1: Double, steps: Int): List<List<Double>> =
            (0 until steps).map { k ->
                val t = k.toDouble() / steps.toDouble()
                val jitter = sin(k * 1.3) * 1.4
                listOf(x0 + (x1 - x0) * t + jitter, y0 + (y1 - y0) * t - jitter)
            }
        val wobblyTriangle = SketchStroke(
            id = "s-tri",
            points = lerpEdge(100.0, 20.0, 180.0, 150.0, 12) +
                lerpEdge(180.0, 150.0, 20.0, 150.0, 12) +
                lerpEdge(20.0, 150.0, 100.0, 20.0, 12) +
                listOf(listOf(101.0, 21.0)),
        )

        // 4. Wobbly closed rectangle: (30,30) -> (170,30) -> (170,120) -> (30,120) -> (31,31)
        val wobblyRect = SketchStroke(
            id = "s-rect",
            points = lerpEdge(30.0, 30.0, 170.0, 30.0, 12) +
                lerpEdge(170.0, 30.0, 170.0, 120.0, 10) +
                lerpEdge(170.0, 120.0, 30.0, 120.0, 12) +
                lerpEdge(30.0, 120.0, 30.0, 30.0, 10) +
                listOf(listOf(31.0, 31.0)),
        )

        // 5. Wobbly closed circle: center (120,120), radius ~55
        val wobblyCircle = SketchStroke(
            id = "s-circle",
            points = (0..40).map { k ->
                val th = 2.0 * PI * k.toDouble() / 40.0
                val r = 55.0 + sin(k * 1.7) * 2.0
                listOf(120.0 + r * cos(th), 120.0 + r * sin(th))
            },
        )

        // 6. Multi-wave cursive handwriting stroke (must NOT be snapped!)
        val handwritingWave = SketchStroke(
            id = "s-handwriting",
            points = (0..48).map { k ->
                val x = 20.0 + k * 4.0
                val y = 200.0 + 28.0 * sin(k * 0.45)
                listOf(x, y)
            },
        )

        val inputContent = buildJsonObject {
            put("background", "dot")
            put(
                "strokes",
                buildJsonArray {
                    for (st in listOf(wobblyLine, wobblyArrow, wobblyTriangle, wobblyRect, wobblyCircle, handwritingWave)) {
                        add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(st)))
                    }
                },
            )
            put("shapes", buildJsonArray {})
        }

        val (beautifiedContent, count) = SketchSmartEngine.beautifyStrokes(inputContent)
        assertEquals("Expected exactly 5 geometric strokes snapped and 1 handwriting curve preserved", 5, count)

        val outStrokes = (beautifiedContent["strokes"] as JsonArray).map {
            RunNoteJson.decodeFromJsonElement<SketchStroke>(it)
        }
        assertEquals(2, outStrokes[0].points.size) // Snapped straight line
        assertEquals(5, outStrokes[1].points.size) // Snapped arrow [tail, tip, w1, tip, w2]
        assertEquals(4, outStrokes[2].points.size) // Closed triangle (3 corners + start)
        assertEquals(5, outStrokes[3].points.size) // Closed axis-aligned rectangle (4 corners + start)
        assertEquals(37, outStrokes[4].points.size) // 36-segment circle + closing vertex
        assertEquals(handwritingWave.points, outStrokes[5].points) // Untouched handwriting stroke
    }

    // =========================================================================
    // Module 6: Inline Video Block (`video://<id>`), Markers, Subtitles, Sync & GC
    // =========================================================================

    @Test
    fun videoAttachmentRegistrySyncAssetRetentionFtsSearchAndPrivacyLock() {
        val vaultDir = File(tmpDir.root, "vault_v430_video")
        val vm = newVault(vaultDir)
        vm.initVault("password", "VideoPass#430")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        // Save synthetic video blob + poster JPEG/PNG blob + 1 unreferenced orphan blob
        val fakeMp4 = ByteArray(128) { (it * 7 + 3).toByte() }
        val posterPixels = IntArray(32 * 32) { 0xFF2B5B84.toInt() }
        val posterPng = SemanticVisionEngine.encodeArgbToPng(posterPixels, 32, 32)
        val orphanBytes = "unreferenced_orphan_asset_v430".toByteArray(Charsets.UTF_8)

        val (videoAid, _) = vm.saveAsset(fakeMp4, "video/mp4")
        val (posterAid, _) = vm.saveAsset(posterPng, "image/png")
        val (orphanAid, _) = vm.saveAsset(orphanBytes, "application/octet-stream")

        val videoAtt = VideoAttachmentData(
            id = "vid-demo01",
            assetId = videoAid,
            posterAssetId = posterAid,
            fileName = "架构演练录屏.mp4",
            mime = "video/mp4",
            durationMs = 95_000L,
            sizeBytes = fakeMp4.size.toLong(),
            markers = listOf(
                VideoMarker(id = "vmk-1", timeMs = 15_000L, text = "关键瓶颈复现点"),
                VideoMarker(id = "vmk-2", timeMs = 62_000L, text = "零拷贝优化方案"),
            ),
            transcript = "通过批量内存映射显著降低视频帧拷贝延迟",
            segments = listOf(
                TranscriptSegment(startMs = 12_000L, endMs = 20_000L, text = "通过批量内存映射显著降低视频帧拷贝延迟", speaker = "说话人 1"),
            ),
        )

        // 1. Markdown <-> HTML <-> NoteBodyBlock round-trip
        val md = "演练记录前文\n![视频](video://vid-demo01)\n结论总结"
        val html = markdownToHtml(md)
        assertTrue(html.contains("""data-video-id="vid-demo01""""))
        assertEquals("演练记录前文\n\n![视频](video://vid-demo01)\n\n结论总结", htmlToMarkdown(html))

        val blocks = parseNoteBodyBlocks(md, knownVideoIds = listOf("vid-demo01"))
        assertEquals(3, blocks.size)
        assertTrue(blocks[1] is NoteBodyBlock.Video)
        assertEquals("vid-demo01", (blocks[1] as NoteBodyBlock.Video).videoId)
        assertEquals(md, serializeNoteBodyBlocks(blocks))

        // 2. Persist note with videoAttachments -> check NoteBlockRegistry, ParcelCodec & Orphan GC
        val videoNote = vm.createNote(
            type = "text",
            title = "性能录屏复盘",
            tags = listOf("性能"),
            content = buildJsonObject {
                put("markdown", md)
                put("html", html)
                put("embeds", buildJsonArray {})
                put("videoAttachments", buildJsonArray { add(encodeVideoAttachmentJson(videoAtt)) })
            },
        )

        val registryAssets = NoteBlockRegistry.extractAssetIds(videoNote)
        assertTrue("Registry must extract video assetId", videoAid in registryAssets)
        assertTrue("Registry must extract video posterAssetId", posterAid in registryAssets)

        val syncAssets = ParcelCodec.collectNoteAssetIds(videoNote)
        assertTrue("ParcelCodec CAS sync must retain video assetId", videoAid in syncAssets)
        assertTrue("ParcelCodec CAS sync must retain video posterAssetId", posterAid in syncAssets)

        val deletedOrphans = vm.pruneOrphanAssets()
        assertEquals("Only orphan asset should be collected", 1, deletedOrphans)
        assertEquals(fakeMp4.size, vm.getAssetBytes(videoAid).first.size)
        assertEquals(posterPng.size, vm.getAssetBytes(posterAid).first.size)
        assertFalse(vm.hasAsset(orphanAid))

        // 3. FTS search indexes video markers (`打点`) and subtitles (`提取字幕`), and masks when locked!
        val markerHits = vm.searchNotes("关键瓶颈复现点", scope = "attachment")
        assertEquals(1, markerHits.size)
        assertEquals(videoNote.id, markerHits.first().summary.id)

        val subtitleHits = vm.searchNotes("内存映射", scope = "all")
        assertEquals(1, subtitleHits.size)
        assertEquals(videoNote.id, subtitleHits.first().summary.id)

        vm.setNoteLock(videoNote.id, passcode = "VidLock#8", biometricAllowed = false)
        vm.relockNote(videoNote.id)
        assertTrue(vm.isNoteLockedEffective(videoNote.id))
        assertTrue("Locked video note must not leak markers", vm.searchNotes("关键瓶颈复现点", scope = "attachment").isEmpty())
        assertTrue("Locked video note must not leak subtitles", vm.searchNotes("内存映射", scope = "all").isEmpty())

        assertEquals(videoNote.id, vm.unlockNoteWithPasscode(videoNote.id, "VidLock#8").id)
        assertFalse(vm.isNoteLockedEffective(videoNote.id))
        assertEquals(1, vm.searchNotes("关键瓶颈复现点", scope = "attachment").size)

        vm.forceClearMemory()
    }
}
