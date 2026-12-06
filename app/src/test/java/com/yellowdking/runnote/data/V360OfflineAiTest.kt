package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.offline.AudioPcmDecoder
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V360OfflineAiTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun buildStereoPcm16WavWithOddJunkChunk(
        sampleRate: Int,
        leftSamples: FloatArray,
        rightSamples: FloatArray,
    ): ByteArray {
        require(leftSamples.size == rightSamples.size)
        val frames = leftSamples.size
        val junkPayload = byteArrayOf(1, 2, 3, 4, 5) // odd chunk size -> requires 1 pad byte
        val dataBytes = frames * 4 // 2 channels * 2 bytes
        val riffPayloadSize = 4 + (8 + 16) + (8 + junkPayload.size + 1) + (8 + dataBytes)

        val out = ByteArrayOutputStream(8 + riffPayloadSize)
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeLe32(v: Int) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            out.write(b)
        }
        fun writeLe16(v: Int) {
            val b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
            out.write(b)
        }

        writeAscii("RIFF")
        writeLe32(riffPayloadSize)
        writeAscii("WAVE")

        // Odd-sized JUNK chunk before fmt to verify RIFF word-alignment skipping
        writeAscii("JUNK")
        writeLe32(junkPayload.size)
        out.write(junkPayload)
        out.write(0) // pad byte

        // fmt chunk (PCM 16-bit stereo)
        writeAscii("fmt ")
        writeLe32(16)
        writeLe16(1) // PCM
        writeLe16(2) // Stereo
        writeLe32(sampleRate)
        writeLe32(sampleRate * 4)
        writeLe16(4)
        writeLe16(16)

        // data chunk
        writeAscii("data")
        writeLe32(dataBytes)
        val pcmBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val l = (leftSamples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            val r = (rightSamples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            pcmBuf.putShort(l)
            pcmBuf.putShort(r)
        }
        out.write(pcmBuf.array())
        return out.toByteArray()
    }

    @Test
    fun wavPcm16DecodeDownmixAndLinearResampleTo16kHzMono() {
        // 1. Mono 16kHz encode -> decode round-trip
        val src16k = FloatArray(1600) { i ->
            (0.6f * sin(2.0 * PI * 440.0 * i.toDouble() / 16000.0)).toFloat()
        }
        val wav16k = AudioPcmDecoder.encodeWavPcm16Mono(src16k, 16000)
        assertTrue(AudioPcmDecoder.isRiffWav(wav16k))
        val decoded16k = AudioPcmDecoder.decodeWavPcm16(wav16k, 16000)
        assertEquals(1600, decoded16k.size)
        for (i in src16k.indices) {
            assertEquals(src16k[i], decoded16k[i], 0.001f)
        }

        // 2. Stereo 48kHz WAV with odd JUNK chunk -> downmixes L(0.8) + R(0.2) = 0.5 and resamples 4800 -> 1600 samples
        val frames48k = 4800 // 0.1s at 48kHz
        val left48k = FloatArray(frames48k) { i ->
            (0.8f * sin(2.0 * PI * 440.0 * i.toDouble() / 48000.0)).toFloat()
        }
        val right48k = FloatArray(frames48k) { i ->
            (0.2f * sin(2.0 * PI * 440.0 * i.toDouble() / 48000.0)).toFloat()
        }
        val stereoWav48k = buildStereoPcm16WavWithOddJunkChunk(48000, left48k, right48k)
        val resampledFromStereo = AudioPcmDecoder.decodeBytes(stereoWav48k, context = null, mimeHint = "audio/wav")
        assertEquals(1600, resampledFromStereo.size)
        var maxErr = 0f
        for (i in 0 until 1590) {
            val expected = (0.5f * sin(2.0 * PI * 440.0 * i.toDouble() / 16000.0)).toFloat()
            val err = abs(expected - resampledFromStereo[i])
            if (err > maxErr) maxErr = err
            assertTrue("Sample must stay normalized in [-1, 1]", resampledFromStereo[i] in -1.0f..1.0f)
        }
        assertTrue("Expected low stereo downmix + 48k->16k error, got $maxErr", maxErr < 0.005f)

        // 3. Direct 44.1kHz -> 16kHz linear resampler
        val mono44k = FloatArray(4410) { i ->
            (0.75f * sin(2.0 * PI * 300.0 * i.toDouble() / 44100.0)).toFloat()
        }
        val mono16k = AudioPcmDecoder.resampleMonoLinear(mono44k, srcRate = 44100, dstRate = 16000)
        assertEquals(1600, mono16k.size)
        for (i in 0 until 1590) {
            val expected = (0.75f * sin(2.0 * PI * 300.0 * i.toDouble() / 16000.0)).toFloat()
            assertEquals(expected, mono16k[i], 0.01f)
        }
    }

    @Test
    fun offlineAiLanguageDetectionSentenceChunkingAndFallbackAudioChunking() {
        // Auto script detection across zh / en / ja / ko
        assertEquals("zh", OfflineAiEngine.detectLanguage("今天下午三点在会议室讨论本地离线语音方案。"))
        assertEquals("zh", OfflineAiEngine.detectLanguage("使用 Paraformer 模型实现本地离线转写"))
        assertEquals("en", OfflineAiEngine.detectLanguage("Offline neural translation runs completely on device."))
        assertEquals("ja", OfflineAiEngine.detectLanguage("明日の会議は午後三時から始まります。"))
        assertEquals("ja", OfflineAiEngine.detectLanguage("オフライン音声認識エンジン"))
        assertEquals("ko", OfflineAiEngine.detectLanguage("오프라인 음성 인식 및 번역 엔진이 준비되었습니다."))

        assertEquals("zh", OfflineAiEngine.mapMlKitLanguage("zh"))
        assertEquals("en", OfflineAiEngine.mapMlKitLanguage("EN"))
        assertEquals("ja", OfflineAiEngine.mapMlKitLanguage("ja"))
        assertEquals("ko", OfflineAiEngine.mapMlKitLanguage("ko"))
        assertNull(OfflineAiEngine.mapMlKitLanguage("fr"))

        // Sentence boundary chunking under cap
        val paragraph = "第一句用于验证离线分句逻辑。第二句包含引号“保持闭合标点完整”！第三句测试问号切分？第四句作为结尾。"
        val chunks = OfflineAiEngine.chunkSentences(paragraph, maxChars = 36)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 36 })
        assertEquals(paragraph, chunks.joinToString(""))

        // Oversized unpunctuated clause fallback
        val longClause = "甲乙丙丁戊己庚辛壬癸，子丑寅卯辰巳午未申酉戌亥，一二三四五六七八九十百千万亿"
        val splitClauses = OfflineAiEngine.chunkSentences(longClause, maxChars = 32)
        assertTrue(splitClauses.size >= 2)
        assertTrue(splitClauses.all { it.length <= 32 })

        // 15s fallback audio chunker (35s @ 16kHz = 560,000 samples -> 240k + 240k + 80k)
        val thirtyFiveSec = FloatArray(35 * 16000) { 0.1f }
        val audioSegs = OfflineAiEngine.chunkFixedAudioSegments(thirtyFiveSec, sampleRate = 16000, chunkSeconds = 15)
        assertEquals(3, audioSegs.size)
        assertEquals(0, audioSegs[0].first)
        assertEquals(240_000, audioSegs[0].second.size)
        assertEquals(240_000, audioSegs[1].first)
        assertEquals(240_000, audioSegs[1].second.size)
        assertEquals(480_000, audioSegs[2].first)
        assertEquals(80_000, audioSegs[2].second.size)
    }

    @Test
    fun offlineModeGateOutboundBlockingAndVaultPersistenceRoundTrip() = runBlocking {
        assertEquals("offline", RelayGateManager.normalizeMode("offline"))
        assertEquals("本地离线", RelayGateManager.statusLabel("offline", "custom.local", 18620, 18620))

        // Keep "builtin" blocked by default while "offline" is active locally yet outbound-blocked for HTTP relays
        assertTrue(RelayGateManager.isDefaultBlocked("builtin"))
        assertFalse(RelayGateManager.isDefaultBlocked("offline"))
        assertTrue(RelayGateManager.isOutboundBlocked("builtin"))
        assertTrue(RelayGateManager.isOutboundBlocked("offline"))

        val offlineOcr = OcrConfig(host = "192.0.2.10", port = 18620, autoIndex = true, mode = "offline")
        assertTrue(offlineOcr.configured)
        assertEquals("" to DEFAULT_OCR_PORT, offlineOcr.effectiveEndpoint())
        assertTrue(OcrClient.fetchCapabilities(offlineOcr).isEmpty())
        val rawPdfUploadAttempt = OcrClient.recognizePdfBytesZones(
            pdfBytes = "%PDF-1.4 mock".toByteArray(Charsets.UTF_8),
            totalPages = 1,
            zones = PdfZonesConfig(main = NormalizedRect(0.0, 0.0, 1.0, 1.0)),
            config = offlineOcr,
        )
        assertFalse(rawPdfUploadAttempt.ok)

        val offlineVoice = VoiceConfig(host = "192.0.2.20", port = 18630, mode = "offline")
        assertTrue(offlineVoice.configured)
        assertEquals("" to DEFAULT_VOICE_PORT, offlineVoice.effectiveEndpoint())

        // VaultManager encrypted persistence round-trip for ocr.mode = "offline" & voice.mode = "offline"
        val vaultDir = File(tmpDir.root, "vault_v360_offline")
        val vm = VaultManager(vaultDir, kdfIterations = 1_000)
        vm.initVault("password", "pass3600")

        val savedOcr = vm.saveOcrConfig(
            host = "ocr.internal.local",
            port = 28620,
            autoIndex = true,
            mode = "offline",
        )
        assertEquals("offline", savedOcr.mode)
        assertTrue(savedOcr.configured)
        assertEquals("ocr.internal.local", savedOcr.host)
        assertEquals(28620, savedOcr.port)

        val savedVoice = vm.saveVoiceConfig(
            host = "voice.internal.local",
            port = 28630,
            mode = "offline",
        )
        assertEquals("offline", savedVoice.mode)
        assertTrue(savedVoice.configured)
        assertEquals("voice.internal.local", savedVoice.host)
        assertEquals(28630, savedVoice.port)

        vm.lock()
        assertFalse(vm.isUnlocked)
        vm.unlock("pass3600")

        val reloaded = vm.getConfig()
        assertEquals("offline", reloaded.ocr.mode)
        assertTrue(reloaded.ocr.configured)
        assertEquals("ocr.internal.local", reloaded.ocr.host)
        assertEquals(28620, reloaded.ocr.port)

        assertEquals("offline", reloaded.voice.mode)
        assertTrue(reloaded.voice.configured)
        assertEquals("voice.internal.local", reloaded.voice.host)
        assertEquals(28630, reloaded.voice.port)

        vm.forceClearMemory()
    }
}
