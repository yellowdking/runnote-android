package com.yellowdking.runnote

import com.yellowdking.runnote.core.offline.AudioPcmDecoder
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.offline.OfflineMtEngine
import com.yellowdking.runnote.core.offline.OfflineVoicePlusEngine
import com.yellowdking.runnote.core.offline.PpOcrV6Engine
import com.yellowdking.runnote.core.offline.SpeakerTurn
import com.yellowdking.runnote.data.TranscriptSegment
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.ui.editors.FOUR_SIDED_MIN_SIDE_COL_DP
import com.yellowdking.runnote.ui.editors.FOUR_SIDED_WRAP_GAP_X_DP
import com.yellowdking.runnote.ui.editors.FOUR_SIDED_WRAP_GAP_Y_DP
import com.yellowdking.runnote.ui.editors.WrapLineZone
import com.yellowdking.runnote.ui.editors.computeFourSidedExclusionBox
import com.yellowdking.runnote.ui.editors.computeMultiImageFourSidedTextLayout
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V493RemoveTtsAuditTest {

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
    fun ttsEngineUiAndBundledModelsAreCompletelyPurgedInV493() {
        val root = resolveProjectRoot()

        // 1. Version 4.9.3 (versionCode = 51) contract
        assertEquals("4.9.10", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 51"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.10""""))
        assertFalse("Unused Kokoro .fst noCompress entry must be removed", gradleSrc.contains(""""fst""""))

        // 2. OfflineTtsPlayer.kt and TTS asset directories must not exist
        val ttsPlayerFile = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/core/offline/OfflineTtsPlayer.kt",
        )
        assertFalse("OfflineTtsPlayer.kt must be deleted", ttsPlayerFile.exists())
        assertFalse("assets/offline_tts must not exist", File(root, "app/src/main/assets/offline_tts").exists())
        assertFalse("assets/models/tts must not exist", File(root, "app/src/main/assets/models/tts").exists())

        // 3. Zero TTS / read-aloud symbols or UI controls anywhere in app/src/main/java
        val mainJavaDir = File(root, "app/src/main/java")
        val forbiddenSourceTokens = listOf(
            "OfflineTtsPlayer",
            "TtsPlaybackState",
            "FloatingTtsPlaybackBar",
            "extractReadableTextForTts",
            "triggerReadAloud",
            "OfflineTts",
            "OfflineTtsConfig",
            "OfflineTtsKokoroModelConfig",
            "android.speech.tts.TextToSpeech",
            "kokoro",
            "voices.bin",
            "offline_tts",
            "models/tts",
            "停止朗读",
            "朗读",
            "VolumeUp",
        )
        val ktFiles = mainJavaDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected production Kotlin files under app/src/main/java", ktFiles.isNotEmpty())
        for (ktFile in ktFiles) {
            val src = ktFile.readText(Charsets.UTF_8)
            for (token in forbiddenSourceTokens) {
                assertFalse(
                    "Forbidden TTS token '$token' found in ${ktFile.relativeTo(root).path}",
                    src.contains(token),
                )
            }
        }

        // 4. .gitignore & GitHub Actions workflow must not cache or fetch Kokoro TTS models
        val gitignoreSrc = File(root, ".gitignore").readText(Charsets.UTF_8)
        assertFalse(".gitignore must not list offline_tts", gitignoreSrc.contains("offline_tts"))

        val workflowSrc = File(root, ".github/workflows/android.yml").readText(Charsets.UTF_8)
        assertFalse("CI workflow must not fetch kokoro TTS archive", workflowSrc.contains("kokoro"))
        assertFalse("CI workflow must not reference voices.bin", workflowSrc.contains("voices.bin"))
        assertFalse("CI workflow must not reference phone-zh.fst", workflowSrc.contains("phone-zh.fst"))
        assertTrue(
            "CI workflow must explicitly purge any stale TTS directories",
            workflowSrc.contains("rm -rf app/src/main/assets/offline_tts app/src/main/assets/models/tts"),
        )
        assertTrue(
            "CI cache key must be bumped to prevent restoring cached TTS weights",
            workflowSrc.contains("key: android-offline-ai-v203-notts-v5"),
        )
        assertTrue(
            "CI cache restore-keys must use non-TTS prefix",
            workflowSrc.contains("android-offline-ai-v203-notts-"),
        )

        // Ensure remaining offline AI pipelines are still provisioned in CI
        for (keptPath in listOf(
            "app/libs/sherpa-onnx.aar",
            "app/src/main/assets/offline_asr",
            "app/src/main/assets/offline_diarization",
            "app/src/main/assets/offline_denoiser",
            "app/src/main/assets/offline_mt",
            "app/src/main/assets/offline_ocr",
        )) {
            assertTrue("CI workflow must retain $keptPath", workflowSrc.contains(keptPath))
        }
    }

    @Test
    fun voiceAsrTranslationOcrAndV492UnifiedFourSidedWrapRemainIntact() = runBlocking {
        // 1. SenseVoice ASR cleaning, speaker diarization & WAV denoising remain intact
        assertEquals(
            "项目进度一切正常。",
            OfflineAiEngine.cleanSenseVoiceText("<|zh|><|NEUTRAL|><|Speech|><|withitn|>项目进度一切正常。"),
        )
        val aligned = OfflineVoicePlusEngine.alignSegmentsWithDiarization(
            segments = listOf(
                TranscriptSegment(0L, 1_500L, "第一句"),
                TranscriptSegment(1_600L, 3_000L, "第二句"),
            ),
            turns = listOf(
                SpeakerTurn(0L, 1_550L, rawSpeakerId = 4),
                SpeakerTurn(1_580L, 3_100L, rawSpeakerId = 2),
            ),
        )
        assertEquals("说话人 1", aligned[0].speaker)
        assertEquals("说话人 2", aligned[1].speaker)

        val sr = 16_000
        val sampleWav = AudioPcmDecoder.encodeWavPcm16Mono(
            FloatArray(sr / 2) { i -> (0.4 * sin(2.0 * PI * 440.0 * i / sr)).toFloat() },
            sr,
        )
        val denoised = OfflineVoicePlusEngine.denoiseAudioBytes(null, sampleWav, "audio/wav")
        assertNotNull(denoised)
        assertTrue(AudioPcmDecoder.isRiffWav(denoised!!))

        // 2. 4-language offline neural translation & PP-OCRv6 assets remain intact
        assertTrue("Offline MT assets must remain bundled", OfflineMtEngine.hasBundledAssets())
        assertTrue("PP-OCRv6 assets must remain bundled", PpOcrV6Engine.hasBundledAssets())

        val zhToEn = VoiceClient.translateText(
            text = "早上好，今天开始发布新版本。",
            targetLang = "en",
            sourceLang = "zh",
        )
        assertTrue("Offline zh->en translation must succeed: ${zhToEn.error}", zhToEn.ok)
        assertTrue(zhToEn.text.any { it in 'a'..'z' || it in 'A'..'Z' })

        // 3. v4.9.2 unified multi-image 4-sided wrap engine remains intact
        val text = "统一的图文四周环绕引擎在移除朗读模块后依然保持多图并排与双侧流式排版能力。".repeat(4)
        val advances = FloatArray(text.length) { 16f }
        val boxCenter = computeFourSidedExclusionBox(
            containerWidthPx = 320f,
            imgLeftPx = 96f,
            imgTopPx = 48f,
            imgWidthPx = 128f,
            imgHeightPx = 72f,
            gapXPx = FOUR_SIDED_WRAP_GAP_X_DP,
            gapYPx = FOUR_SIDED_WRAP_GAP_Y_DP,
            minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP,
        )
        val solution = computeMultiImageFourSidedTextLayout(
            text = text,
            charAdvancesPx = advances,
            containerWidthPx = 320f,
            lineHeightPx = 24f,
            exclusions = listOf(boxCenter),
            minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP,
        )
        val zones = solution.runs.map { it.zone }.toSet()
        assertTrue("Expected 4-sided wrap runs around image, got $zones", WrapLineZone.LEFT in zones && WrapLineZone.RIGHT in zones)
        assertTrue("Expected multi-line 4-sided wrap layout", solution.runs.size >= 6)
    }
}
