package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.offline.OfflineMtEngine
import com.yellowdking.runnote.core.offline.UnigramSentencePieceTokenizer
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V431TopBarAndDirectOfflineTest {

    private fun resolveProjectRoot(): File {
        val cwd = File(".").canonicalFile
        return if (File(cwd, "app/build.gradle.kts").isFile) {
            cwd
        } else if (File(cwd, "build.gradle.kts").isFile && cwd.name == "app") {
            cwd.parentFile
        } else {
            cwd
        }
    }

    @Test
    fun unigramSentencePieceTokenizerViterbiEncodingAndDetokenization() {
        val pieceScores = mapOf(
            "\u2581今" to -3.4f,
            "天" to -3.1f,
            "\u2581今天" to -1.6f,
            "下" to -3.5f,
            "午" to -3.5f,
            "下午" to -1.8f,
            "\u2581Hello" to -1.7f,
            "\u2581world" to -1.9f,
            "!" to -1.2f,
        )
        val vocab = mapOf(
            "</s>" to 0,
            "<unk>" to 1,
            "\u2581今" to 2,
            "天" to 3,
            "\u2581今天" to 4,
            "下" to 5,
            "午" to 6,
            "下午" to 7,
            "\u2581Hello" to 8,
            "\u2581world" to 9,
            "!" to 10,
            "<pad>" to 64171,
        )
        val idToTarget = vocab.entries.associate { (k, v) -> v to k }
        val tokenizer = UnigramSentencePieceTokenizer(
            pieceScores = pieceScores,
            vocab = vocab,
            idToTargetPiece = idToTarget,
            eosId = 0,
            padId = 64171,
            unkId = 1,
        )

        // 1. Viterbi prefers higher log-likelihood "\u2581今天" + "下午" (-3.4) over single chars (-13.5)
        val zhPieces = tokenizer.encodeToPieces("今天下午")
        assertEquals(listOf("\u2581今天", "下午"), zhPieces)
        assertArrayEquals(longArrayOf(4L, 7L, 0L), tokenizer.encode("今天下午"))
        assertEquals("今天下午", tokenizer.detokenize(listOf(64171, 4, 7, 0)))

        // 2. NFKC full-width normalization + multi-word spacing + punctuation
        val enEncoded = tokenizer.encode("  Ｈｅｌｌｏ   world! ")
        assertArrayEquals(longArrayOf(8L, 9L, 10L, 0L), enEncoded)
        assertEquals("Hello world!", tokenizer.detokenize(listOf(64171, 8, 9, 10, 0)))

        // 3. Unknown character & UTF-16 supplementary surrogate pair fallback without splitting surrogates
        val withUnknownEmoji = tokenizer.encode("今天🚀下午")
        assertArrayEquals(longArrayOf(4L, 1L, 7L, 0L), withUnknownEmoji)
        assertEquals("今天下午", tokenizer.detokenize(withUnknownEmoji.map { it.toInt() }))
    }

    @Test
    fun directBundledOfflineNeuralTranslationEndToEndAcrossFourLanguages() = runBlocking {
        assertTrue(
            "Bundled offline_mt ONNX models must be provisioned in assets/offline_mt",
            OfflineMtEngine.hasBundledAssets(),
        )
        assertTrue("Direct warmUp of all 4 translation pairs must succeed", OfflineMtEngine.warmUp())
        assertTrue("OfflineMtEngine.isReady must report true", OfflineMtEngine.isReady())
        assertTrue("areTranslationModelsCached must return true immediately", OfflineAiEngine.areTranslationModelsCached())

        // 1. zh -> en (mul-en) on default VoiceConfig()
        val zhToEn = VoiceClient.translateText(
            text = "今天下午三点我们开会讨论项目进度。",
            targetLang = "en",
            sourceLang = "zh",
        )
        assertTrue("zh->en failed: ${zhToEn.error}", zhToEn.ok)
        assertEquals("zh", zhToEn.sourceLang)
        assertEquals("en", zhToEn.targetLang)
        assertTrue("Expected non-blank English letters, got: ${zhToEn.text}", zhToEn.text.any { it in 'a'..'z' || it in 'A'..'Z' })

        // 2. en -> zh (en-zh)
        val enToZh = OfflineAiEngine.translateText(
            text = "Good morning, thank you for your help today.",
            targetLang = "zh",
            sourceLang = "en",
        )
        assertTrue("en->zh failed: ${enToZh.error}", enToZh.ok)
        assertEquals("en", enToZh.sourceLang)
        assertEquals("zh", enToZh.targetLang)
        assertTrue("Expected Chinese characters, got: ${enToZh.text}", enToZh.text.any { it.code in 0x4E00..0x9FFF })

        // 3. en -> ja (en-ja)
        val enToJa = OfflineAiEngine.translateText(
            text = "Good morning, the meeting starts tomorrow.",
            targetLang = "ja",
            sourceLang = "en",
        )
        assertTrue("en->ja failed: ${enToJa.error}", enToJa.ok)
        assertEquals("en", enToJa.sourceLang)
        assertEquals("ja", enToJa.targetLang)
        assertTrue(
            "Expected Japanese Kana/Kanji, got: ${enToJa.text}",
            enToJa.text.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF },
        )

        // 4. en -> ko (en-ko)
        val enToKo = OfflineAiEngine.translateText(
            text = "Good morning, thank you very much.",
            targetLang = "ko",
            sourceLang = "en",
        )
        assertTrue("en->ko failed: ${enToKo.error}", enToKo.ok)
        assertEquals("en", enToKo.sourceLang)
        assertEquals("ko", enToKo.targetLang)
        assertTrue(
            "Expected Korean Hangul, got: ${enToKo.text}",
            enToKo.text.any { it.code in 0xAC00..0xD7A3 },
        )

        // 5. zh -> ja (two-hop local pivot: zh -> en -> ja)
        val zhToJa = OfflineAiEngine.translateText(
            text = "早上好，非常感谢你的帮助。",
            targetLang = "ja",
            sourceLang = "auto",
        )
        assertTrue("zh->ja failed: ${zhToJa.error}", zhToJa.ok)
        assertEquals("zh", zhToJa.sourceLang)
        assertEquals("ja", zhToJa.targetLang)
        assertTrue(
            "Expected Japanese output for zh->ja, got: ${zhToJa.text}",
            zhToJa.text.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF },
        )
    }

    @Test
    fun v431NoPreloadCopyMinimalistUiAndTopBarAntiCrowdingInvariants() {
        val root = resolveProjectRoot()
        val versionFile = File(root, "VERSION")
        assertEquals("4.9.11", versionFile.readText(Charsets.UTF_8).trim())

        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))
        assertFalse(gradleSrc.contains("com.google.mlkit:translate"))
        assertTrue(gradleSrc.contains("com.microsoft.onnxruntime:onnxruntime-android:1.20.0"))

        val javaRoot = File(root, "app/src/main/java/com/yellowdking/runnote")
        val settingsSrc = File(javaRoot, "ui/screens/SettingsScreen.kt").readText(Charsets.UTF_8)
        val voiceEditorSrc = File(javaRoot, "ui/editors/VoiceNoteEditor.kt").readText(Charsets.UTF_8)
        val offlineEngineSrc = File(javaRoot, "core/offline/OfflineAiEngine.kt").readText(Charsets.UTF_8)

        for ((name, src) in listOf(
            "SettingsScreen.kt" to settingsSrc,
            "VoiceNoteEditor.kt" to voiceEditorSrc,
            "OfflineAiEngine.kt" to offlineEngineSrc,
        )) {
            assertFalse("$name must not contain 预载离线包", src.contains("预载离线包"))
            assertFalse("$name must not contain 请先预载离线包", src.contains("请先预载离线包"))
            assertFalse("$name must not contain 预载失败", src.contains("预载失败"))
            assertFalse("$name must not contain 未加载", src.contains("未加载"))
        }

        // Direct startup warm-up without idle auto-unloading
        assertTrue(offlineEngineSrc.contains("warmUpLocalModels("))
        assertFalse(offlineEngineSrc.contains("unloadIfIdle("))

        // Top-bar anti-crowding invariants
        val commonSrc = File(javaRoot, "ui/components/CommonComponents.kt").readText(Charsets.UTF_8)
        assertTrue(commonSrc.contains("softWrap = false"))
        assertTrue(commonSrc.contains("horizontal = 8.dp"))

        val relayCardSrc = File(javaRoot, "ui/components/RelayModeSelectorCard.kt").readText(Charsets.UTF_8)
        assertTrue(relayCardSrc.contains("Modifier.weight(1f)"))
        assertTrue(relayCardSrc.contains("TextOverflow.Ellipsis"))

        val noteListSrc = File(javaRoot, "ui/screens/NoteListScreen.kt").readText(Charsets.UTF_8)
        assertTrue(noteListSrc.contains("Modifier.size(36.dp)"))
        assertTrue(noteListSrc.contains("else -> \"排序\""))

        val editorChromeSrc = File(javaRoot, "ui/editors/EditorChrome.kt").readText(Charsets.UTF_8)
        assertTrue(editorChromeSrc.contains("Modifier.size(38.dp)"))
        assertTrue(editorChromeSrc.contains("Modifier.size(14.dp)"))
        assertTrue(editorChromeSrc.contains("""Text("预览""""))
        assertTrue(editorChromeSrc.contains("取消置顶"))
        assertTrue(editorChromeSrc.contains("取消星标"))

        val sketchSrc = File(javaRoot, "ui/editors/SketchCanvasEditor.kt").readText(Charsets.UTF_8)
        assertFalse("SketchCanvasEditor must not inject wide extraActions into EditorTopBar", sketchSrc.contains("extraActions ="))
        assertTrue(sketchSrc.contains("""label = "图形规整""""))
        assertTrue(sketchSrc.contains(""""识别中…" else "手写转文字""""))

        // Ultra-minimalist UI copy check: zero model/framework names in UI string literals
        val uiDir = File(javaRoot, "ui")
        val forbiddenTerms = listOf(
            "ONNX",
            "PP-OCR",
            "SLANet",
            "RapidOCR",
            "Marian",
            "Bergamot",
            "Opus",
            "SenseVoice",
            "SentencePiece",
        )
        uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { ktFile ->
            ktFile.readLines(Charsets.UTF_8).forEachIndexed { lineIdx, rawLine ->
                val trimmed = rawLine.trim()
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && !trimmed.startsWith("import ") && '"' in trimmed) {
                    for (term in forbiddenTerms) {
                        assertFalse(
                            "Forbidden technical term '$term' found in UI file ${ktFile.name}:${lineIdx + 1}: $trimmed",
                            trimmed.contains(term, ignoreCase = true),
                        )
                    }
                }
            }
        }
    }
}
