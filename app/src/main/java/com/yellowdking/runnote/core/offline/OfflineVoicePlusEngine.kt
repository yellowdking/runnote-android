package com.yellowdking.runnote.core.offline

import android.content.Context
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.data.TranscriptSegment
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SpeakerTurn(
    val startMs: Long,
    val endMs: Long,
    val rawSpeakerId: Int,
)

/**
 * Offline speaker diarization + speech denoising helper built on Sherpa-ONNX v2.0.3,
 * with pure-Kotlin speaker alignment and adaptive spectral/envelope fallback denoising.
 */
object OfflineVoicePlusEngine {
    const val DIARIZATION_ASSET_DIR: String = "offline_diarization"
    const val DIARIZATION_SEG_ASSET: String = "offline_diarization/segmentation.int8.onnx"
    const val DIARIZATION_EMB_ASSET: String = "offline_diarization/embedding.onnx"

    const val DENOISER_ASSET_DIR: String = "offline_denoiser"
    const val DENOISER_MODEL_ASSET: String = "offline_denoiser/gtcrn_simple.onnx"

    private val diarMutex = Mutex()
    private val denoiseMutex = Mutex()

    private var speakerDiarization: OfflineSpeakerDiarization? = null
    private var speechDenoiser: OfflineSpeechDenoiser? = null

    fun hasDiarizationAssets(context: Context?): Boolean {
        val ctx = OfflineAiEngine.resolveContext(context) ?: return false
        return try {
            val names = ctx.assets.list(DIARIZATION_ASSET_DIR)?.toSet().orEmpty()
            "segmentation.int8.onnx" in names && "embedding.onnx" in names
        } catch (_: Throwable) {
            false
        }
    }

    fun hasDenoiserAssets(context: Context?): Boolean {
        val ctx = OfflineAiEngine.resolveContext(context) ?: return false
        return try {
            val names = ctx.assets.list(DENOISER_ASSET_DIR)?.toSet().orEmpty()
            "gtcrn_simple.onnx" in names
        } catch (_: Throwable) {
            false
        }
    }

    private fun getOrCreateDiarizerLocked(ctx: Context): OfflineSpeakerDiarization {
        speakerDiarization?.let { return it }
        val created = OfflineSpeakerDiarization(
            assetManager = ctx.assets,
            config = OfflineSpeakerDiarizationConfig(
                segmentation = OfflineSpeakerSegmentationModelConfig(
                    pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(
                        model = DIARIZATION_SEG_ASSET,
                    ),
                ),
                embedding = SpeakerEmbeddingExtractorConfig(
                    model = DIARIZATION_EMB_ASSET,
                ),
                clustering = FastClusteringConfig(
                    numClusters = -1,
                    threshold = 0.5f,
                ),
                minDurationOn = 0.2f,
                minDurationOff = 0.5f,
            ),
        )
        speakerDiarization = created
        return created
    }

    private fun getOrCreateDenoiserLocked(ctx: Context): OfflineSpeechDenoiser {
        speechDenoiser?.let { return it }
        val created = OfflineSpeechDenoiser(
            assetManager = ctx.assets,
            config = OfflineSpeechDenoiserConfig(
                model = OfflineSpeechDenoiserModelConfig(
                    gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(
                        model = DENOISER_MODEL_ASSET,
                    ),
                ),
            ),
        )
        speechDenoiser = created
        return created
    }

    suspend fun unloadNativeHandles() {
        diarMutex.withLock {
            runCatching { speakerDiarization?.release() }
            speakerDiarization = null
        }
        denoiseMutex.withLock {
            runCatching { speechDenoiser?.release() }
            speechDenoiser = null
        }
    }

    /**
     * Pure-Kotlin speaker turn alignment: maps overlapping diarization turns onto [segments]
     * and normalizes speaker IDs in chronological order of first appearance (`说话人 1`, `说话人 2`, ...).
     */
    fun alignSegmentsWithDiarization(
        segments: List<TranscriptSegment>,
        turns: List<SpeakerTurn>,
    ): List<TranscriptSegment> {
        if (segments.isEmpty() || turns.isEmpty()) return segments
        val validTurns = turns
            .filter { it.endMs >= it.startMs }
            .sortedBy { it.startMs }
        if (validTurns.isEmpty()) return segments

        val assignedRawIds = IntArray(segments.size) { Int.MIN_VALUE }
        for ((idx, seg) in segments.withIndex()) {
            val segStart = seg.startMs
            val segEnd = max(seg.startMs + 1L, seg.endMs)
            val overlapBySpeaker = LinkedHashMap<Int, Long>()
            for (turn in validTurns) {
                val turnEnd = max(turn.startMs + 1L, turn.endMs)
                val overlap = min(segEnd, turnEnd) - max(segStart, turn.startMs)
                if (overlap > 0L) {
                    overlapBySpeaker[turn.rawSpeakerId] =
                        (overlapBySpeaker[turn.rawSpeakerId] ?: 0L) + overlap
                }
            }
            val chosenRaw = if (overlapBySpeaker.isNotEmpty()) {
                overlapBySpeaker.entries.maxByOrNull { it.value }?.key ?: Int.MIN_VALUE
            } else {
                val segMid = (segStart + segEnd) / 2L
                var nearestSpeaker = Int.MIN_VALUE
                var bestDist = Long.MAX_VALUE
                for (turn in validTurns) {
                    val dist = when {
                        segMid < turn.startMs -> turn.startMs - segMid
                        segMid > turn.endMs -> segMid - turn.endMs
                        else -> 0L
                    }
                    if (dist < bestDist && dist <= 2_000L) {
                        bestDist = dist
                        nearestSpeaker = turn.rawSpeakerId
                    }
                }
                nearestSpeaker
            }
            assignedRawIds[idx] = chosenRaw
        }

        val speakerLabelMap = LinkedHashMap<Int, String>()
        for (rawId in assignedRawIds) {
            if (rawId != Int.MIN_VALUE && !speakerLabelMap.containsKey(rawId)) {
                speakerLabelMap[rawId] = "说话人 ${speakerLabelMap.size + 1}"
            }
        }
        if (speakerLabelMap.isEmpty()) return segments

        return segments.mapIndexed { idx, seg ->
            val rawId = assignedRawIds[idx]
            val label = speakerLabelMap[rawId].orEmpty()
            if (label.isNotEmpty()) seg.copy(speaker = label) else seg
        }
    }

    fun formatTranscriptWithSpeakers(
        segments: List<TranscriptSegment>,
        fallbackPlain: String = "",
    ): String {
        if (segments.isEmpty()) return fallbackPlain.trim()
        val distinctSpeakers = segments.map { it.speaker.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinctSpeakers.size < 2) {
            return fallbackPlain.ifBlank { segments.joinToString(" ") { it.text.trim() } }.trim()
        }
        val lines = ArrayList<String>()
        var currentSpeaker = ""
        val currentBuf = StringBuilder()
        for (seg in segments) {
            val txt = seg.text.trim()
            if (txt.isEmpty()) continue
            val spk = seg.speaker.trim()
            if (spk == currentSpeaker && currentBuf.isNotEmpty()) {
                val sep = if (currentBuf.last().code in 0x21..0x7E && txt.first().code in 0x21..0x7E) " " else "，"
                currentBuf.append(sep).append(txt)
            } else {
                if (currentBuf.isNotEmpty()) {
                    val prefix = if (currentSpeaker.isNotEmpty()) "$currentSpeaker：" else ""
                    lines.add(prefix + currentBuf.toString())
                    currentBuf.setLength(0)
                }
                currentSpeaker = spk
                currentBuf.append(txt)
            }
        }
        if (currentBuf.isNotEmpty()) {
            val prefix = if (currentSpeaker.isNotEmpty()) "$currentSpeaker：" else ""
            lines.add(prefix + currentBuf.toString())
        }
        return lines.joinToString("\n").trim()
    }

    suspend fun annotateSpeakersIfAvailable(
        context: Context?,
        samples16k: FloatArray,
        segments: List<TranscriptSegment>,
    ): List<TranscriptSegment> = withContext(Dispatchers.IO) {
        if (segments.isEmpty() || samples16k.size < AudioPcmDecoder.TARGET_SAMPLE_RATE / 2) {
            return@withContext segments
        }
        val ctx = OfflineAiEngine.resolveContext(context) ?: return@withContext segments
        if (!hasDiarizationAssets(ctx)) return@withContext segments

        try {
            val rawTurns = diarMutex.withLock {
                val diarizer = getOrCreateDiarizerLocked(ctx)
                val out = diarizer.process(samples16k)
                out.map { item ->
                    val st = (item.start * 1000.0f).toLong().coerceAtLeast(0L)
                    val ed = (item.end * 1000.0f).toLong().coerceAtLeast(st)
                    SpeakerTurn(startMs = st, endMs = ed, rawSpeakerId = item.speaker)
                }
            }
            if (rawTurns.isEmpty()) segments else alignSegmentsWithDiarization(segments, rawTurns)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-DIAR-ERR", "说话人切分失败", t.message.orEmpty())
            segments
        }
    }

    /**
     * Pure-Kotlin time/envelope Wiener-style noise suppressor & DC high-pass filter.
     * Used as fallback when native GTCRN ONNX assets/JNI are unavailable (including JVM unit tests).
     */
    fun denoisePcmSamplesFallback(
        samples: FloatArray,
        sampleRate: Int = AudioPcmDecoder.TARGET_SAMPLE_RATE,
    ): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        val n = samples.size
        val sr = sampleRate.coerceAtLeast(8000)

        // 1st-order ~80Hz DC/rumble high-pass filter
        val hp = FloatArray(n)
        val alphaHp = 0.969f
        var prevIn = samples[0]
        var prevOut = 0f
        for (i in 0 until n) {
            val x = samples[i].coerceIn(-1f, 1f)
            val y = alphaHp * (prevOut + x - prevIn)
            hp[i] = y.coerceIn(-1f, 1f)
            prevIn = x
            prevOut = y
        }

        // Frame-wise RMS estimation (20ms frames) to estimate background noise floor
        val frameLen = (sr / 50).coerceAtLeast(64)
        val frameCount = (n + frameLen - 1) / frameLen
        val frameRms = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            val st = f * frameLen
            val ed = min(n, st + frameLen)
            var sumSq = 0.0
            for (i in st until ed) {
                val v = hp[i].toDouble()
                sumSq += v * v
            }
            frameRms[f] = sqrt(sumSq / max(1, ed - st).toDouble()).toFloat()
        }

        val sortedRms = frameRms.copyOf().also { it.sort() }
        val floorIdx = ((sortedRms.size - 1) * 0.15f).toInt().coerceIn(0, max(0, sortedRms.size - 1))
        val noiseFloor = if (sortedRms.isNotEmpty()) sortedRms[floorIdx].coerceAtLeast(1e-5f) else 1e-4f
        val threshold = noiseFloor * 1.85f

        val out = FloatArray(n)
        var smoothGain = 1.0f
        for (f in 0 until frameCount) {
            val st = f * frameLen
            val ed = min(n, st + frameLen)
            val rms = frameRms[f]
            val targetGain = when {
                rms <= threshold -> {
                    val ratio = (rms / max(1e-6f, threshold)).coerceIn(0f, 1f)
                    (0.08f + 0.35f * ratio * ratio)
                }
                else -> {
                    val snr = (rms - noiseFloor) / max(1e-5f, rms)
                    snr.coerceIn(0.45f, 1.0f)
                }
            }
            for (i in st until ed) {
                smoothGain = 0.985f * smoothGain + 0.015f * targetGain
                val prev = if (i > 0) hp[i - 1] else hp[i]
                val next = if (i + 1 < n) hp[i + 1] else hp[i]
                // Apply light 3-tap hiss smoothing proportional to noise suppression depth
                val lowPass = 0.25f * prev + 0.50f * hp[i] + 0.25f * next
                val blend = (1.0f - smoothGain).coerceIn(0f, 0.8f)
                val filtered = hp[i] * (1.0f - blend) + lowPass * blend
                out[i] = (filtered * smoothGain).coerceIn(-1.0f, 1.0f)
            }
        }

        var peak = 0f
        for (v in out) {
            val a = abs(v)
            if (a > peak) peak = a
        }
        if (peak in 0.02f..0.65f) {
            val boost = (0.72f / peak).coerceAtMost(2.2f)
            for (i in out.indices) {
                out[i] = (out[i] * boost).coerceIn(-1.0f, 1.0f)
            }
        }
        return out
    }

    /**
     * Decodes [audioBytes] to 16 kHz mono PCM, runs GTCRN neural speech denoising
     * (`gtcrn_simple.onnx`) when bundled on Android (with pure-Kotlin fallback in JVM tests),
     * and encodes clean 16-bit PCM RIFF WAV bytes.
     */
    suspend fun denoiseAudioBytes(
        context: Context?,
        audioBytes: ByteArray,
        mime: String = "audio/mp4",
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (audioBytes.isEmpty()) return@withContext null
        val ctx = OfflineAiEngine.resolveContext(context)
        val rawSamples = try {
            AudioPcmDecoder.decodeBytes(
                audioBytes = audioBytes,
                context = ctx,
                mimeHint = mime,
                targetSampleRate = AudioPcmDecoder.TARGET_SAMPLE_RATE,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-DENOISE-DEC-ERR", "降噪解码失败", t.message.orEmpty())
            return@withContext null
        }
        if (rawSamples.isEmpty()) return@withContext null

        val cleanSamplesAndRate: Pair<FloatArray, Int> = if (ctx != null && hasDenoiserAssets(ctx)) {
            try {
                denoiseMutex.withLock {
                    val denoiser = getOrCreateDenoiserLocked(ctx)
                    val denoised = denoiser.run(rawSamples, AudioPcmDecoder.TARGET_SAMPLE_RATE)
                    if (denoised.samples.isNotEmpty() && denoised.sampleRate > 0) {
                        denoised.samples to denoised.sampleRate
                    } else {
                        denoisePcmSamplesFallback(rawSamples, AudioPcmDecoder.TARGET_SAMPLE_RATE) to AudioPcmDecoder.TARGET_SAMPLE_RATE
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DiagLogger.record("OFFLINE-DENOISE-ERR", "本地语音降噪回退", t.message.orEmpty())
                denoisePcmSamplesFallback(rawSamples, AudioPcmDecoder.TARGET_SAMPLE_RATE) to AudioPcmDecoder.TARGET_SAMPLE_RATE
            }
        } else {
            denoisePcmSamplesFallback(rawSamples, AudioPcmDecoder.TARGET_SAMPLE_RATE) to AudioPcmDecoder.TARGET_SAMPLE_RATE
        }

        AudioPcmDecoder.encodeWavPcm16Mono(
            samples = cleanSamplesAndRate.first,
            sampleRate = cleanSamplesAndRate.second.coerceAtLeast(8000),
        )
    }
}
