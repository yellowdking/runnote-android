package com.yellowdking.runnote.core.offline

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.yellowdking.runnote.core.diag.DiagLogger
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class TtsPlaybackState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val synthesizing: Boolean = false,
    val noteId: String = "",
    val speed: Float = 1.0f,
    val currentIndex: Int = 0,
    val totalChunks: Int = 0,
)

/**
 * Local neural text-to-speech read-aloud player powered by Sherpa-ONNX v2.0.3 Kokoro (`sid = 18`),
 * streaming float PCM via [AudioTrack] with [TextToSpeech] fallback and automatic unload on idle/lock.
 */
object OfflineTtsPlayer {
    const val TTS_ASSET_DIR: String = "offline_tts"
    const val DEFAULT_SPEAKER_ID: Int = 18
    private const val IDLE_UNLOAD_MS: Long = 90_000L
    private const val TTS_SENTENCE_MAX_CHARS: Int = 120
    private const val PCM_WRITE_FRAMES: Int = 2048

    val SPEEDS: List<Float> = listOf(1.0f, 1.25f, 1.5f)

    private val REQUIRED_TTS_FILES: List<String> = listOf(
        "model.int8.onnx",
        "voices.bin",
        "tokens.txt",
        "lexicon-us-en.txt",
        "lexicon-zh.txt",
        "phone-zh.fst",
        "date-zh.fst",
        "number-zh.fst",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ttsMutex = Mutex()

    private val _state = MutableStateFlow(TtsPlaybackState())
    val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

    private var offlineTts: OfflineTts? = null
    private var systemTts: TextToSpeech? = null
    private var playbackJob: Job? = null
    private var idleUnloadJob: Job? = null
    private var lastUsedElapsedMs: Long = 0L

    @Volatile
    private var currentAudioTrack: AudioTrack? = null

    @Volatile
    private var pausedRequested: Boolean = false

    @Volatile
    private var currentSessionSentences: List<String> = emptyList()

    @Volatile
    private var currentSentenceIndex: Int = 0

    fun stripMarkdownForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        // Strip fenced code blocks, inline media markers, HTML tags, wiki-link brackets, and table separator rows
        text = text.replace(Regex("```[\\s\\S]*?```"), " ")
        text = text.replace(Regex("!\\[[^\\]]*]\\([^)]+\\)"), " ")
        text = text.replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        text = text.replace(Regex("\\[\\[([^\\]|]+)(?:\\|([^\\]]+))?]]")) { m ->
            m.groupValues[2].ifBlank { m.groupValues[1] }
        }
        text = text.replace(Regex("<[^>]+>"), " ")
        text = text.replace(Regex("\\$\\$([\\s\\S]*?)\\$\\$"), " $1 ")
        text = text.replace(Regex("\\$([^$\\n]+)\\$"), " $1 ")
        text = text.replace(Regex("(?m)^\\s*\\|?(?:\\s*:?-{2,}:?\\s*\\|)+\\s*:?-{2,}:?\\s*\\|?\\s*$"), " ")
        text = text.replace('|', ' ')
        text = text.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
        text = text.replace(Regex("(?m)^\\s*[-*+]\\s+\\[[ xX]]\\s*"), "")
        text = text.replace(Regex("(?m)^\\s*[-*+>]\\s+"), "")
        text = text.replace(Regex("[*_~`]+"), "")
        text = text.replace(Regex("[ \\t\\u00A0]+"), " ")
        text = text.replace(Regex("\\n{2,}"), "\n")
        return text.trim()
    }

    fun splitReadableSentences(rawText: String): List<String> {
        val cleaned = stripMarkdownForSpeech(rawText)
        if (cleaned.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        for (para in cleaned.split('\n')) {
            val trimmed = para.trim()
            if (trimmed.isEmpty()) continue
            out.addAll(OfflineAiEngine.chunkSentences(trimmed, maxChars = TTS_SENTENCE_MAX_CHARS))
        }
        return out
    }

    fun hasBundledTtsAssets(context: Context?): Boolean {
        val ctx = OfflineAiEngine.resolveContext(context) ?: return false
        return try {
            val names = ctx.assets.list(TTS_ASSET_DIR)?.toSet().orEmpty()
            REQUIRED_TTS_FILES.all { it in names }
        } catch (_: Throwable) {
            false
        }
    }

    private fun prepareDiskTtsDir(ctx: Context): File? {
        if (!hasBundledTtsAssets(ctx)) return null
        val targetDir = File(ctx.filesDir, TTS_ASSET_DIR)
        if (!targetDir.exists() && !targetDir.mkdirs()) return null
        for (fileName in REQUIRED_TTS_FILES) {
            val outFile = File(targetDir, fileName)
            if (!outFile.isFile || outFile.length() <= 0L) {
                val tmpFile = File(targetDir, "$fileName.tmp")
                try {
                    ctx.assets.open("$TTS_ASSET_DIR/$fileName").use { ins ->
                        FileOutputStream(tmpFile).use { outs ->
                            ins.copyTo(outs, bufferSize = 32_768)
                        }
                    }
                    if (outFile.exists()) outFile.delete()
                    if (!tmpFile.renameTo(outFile)) {
                        tmpFile.copyTo(outFile, overwrite = true)
                        tmpFile.delete()
                    }
                } catch (t: Throwable) {
                    runCatching { tmpFile.delete() }
                    DiagLogger.record("OFFLINE-TTS-COPY-ERR", "离线朗读资源准备失败", t.message.orEmpty())
                    return null
                }
            }
        }
        return targetDir
    }

    private fun getOrCreateOfflineTtsLocked(ctx: Context): OfflineTts? {
        offlineTts?.let { return it }
        val dir = prepareDiskTtsDir(ctx) ?: return null
        val ttsPath = dir.absolutePath
        val created = OfflineTts(
            assetManager = null,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = "$ttsPath/model.int8.onnx",
                        voices = "$ttsPath/voices.bin",
                        tokens = "$ttsPath/tokens.txt",
                        lexicon = "$ttsPath/lexicon-us-en.txt,$ttsPath/lexicon-zh.txt",
                    ),
                    numThreads = 2,
                ),
                ruleFsts = "$ttsPath/phone-zh.fst,$ttsPath/date-zh.fst,$ttsPath/number-zh.fst",
                maxNumSentences = 1,
            ),
        )
        offlineTts = created
        return created
    }

    private fun touchIdleTimer() {
        lastUsedElapsedMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        idleUnloadJob?.cancel()
        idleUnloadJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            val now = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
            if (!_state.value.active && now - lastUsedElapsedMs >= IDLE_UNLOAD_MS) {
                stopAndUnload()
            }
        }
    }

    fun toggleSpeak(
        context: Context,
        noteId: String,
        rawText: String,
    ) {
        val cur = _state.value
        if (cur.active && cur.noteId == noteId) {
            pauseOrResume(context)
            return
        }
        val sentences = splitReadableSentences(rawText)
        if (sentences.isEmpty()) return
        startSession(
            context = context.applicationContext ?: context,
            noteId = noteId,
            sentences = sentences,
            startIndex = 0,
            speed = cur.speed,
        )
    }

    fun pauseOrResume(context: Context) {
        val cur = _state.value
        if (!cur.active) return
        if (cur.playing) {
            pausedRequested = true
            runCatching { currentAudioTrack?.pause() }
            runCatching { systemTts?.stop() }
            _state.value = cur.copy(playing = false, synthesizing = false)
        } else {
            pausedRequested = false
            val track = currentAudioTrack
            if (track != null) {
                runCatching { track.play() }
                _state.value = cur.copy(playing = true)
            } else if (currentSessionSentences.isNotEmpty()) {
                startSession(
                    context = context.applicationContext ?: context,
                    noteId = cur.noteId,
                    sentences = currentSessionSentences,
                    startIndex = currentSentenceIndex.coerceIn(0, currentSessionSentences.lastIndex),
                    speed = cur.speed,
                )
            }
        }
    }

    fun cycleSpeed(context: Context) {
        val cur = _state.value
        val curIdx = SPEEDS.indexOfFirst { kotlin.math.abs(it - cur.speed) < 0.02f }
        val nextSpeed = SPEEDS[(curIdx + 1).mod(SPEEDS.size)]
        setSpeed(context, nextSpeed)
    }

    fun setSpeed(context: Context, nextSpeed: Float) {
        val cleanSpeed = nextSpeed.coerceIn(0.75f, 2.0f)
        val cur = _state.value
        _state.value = cur.copy(speed = cleanSpeed)
        if (cur.active && currentSessionSentences.isNotEmpty()) {
            val wasPlaying = cur.playing
            if (wasPlaying) {
                startSession(
                    context = context.applicationContext ?: context,
                    noteId = cur.noteId,
                    sentences = currentSessionSentences,
                    startIndex = currentSentenceIndex.coerceIn(0, currentSessionSentences.lastIndex),
                    speed = cleanSpeed,
                )
            }
        }
    }

    fun stop() {
        pausedRequested = false
        playbackJob?.cancel()
        playbackJob = null
        releaseActiveAudioTrack()
        runCatching { systemTts?.stop() }
        currentSessionSentences = emptyList()
        currentSentenceIndex = 0
        val curSpeed = _state.value.speed
        _state.value = TtsPlaybackState(speed = curSpeed)
        if (offlineTts != null || systemTts != null) {
            touchIdleTimer()
        }
    }

    fun stopAndUnloadAsync() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        stop()
        if (offlineTts != null || systemTts != null) {
            scope.launch { stopAndUnload() }
        }
    }

    suspend fun stopAndUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        stop()
        ttsMutex.withLock {
            runCatching { offlineTts?.release() }
            offlineTts = null
            runCatching { systemTts?.stop() }
            runCatching { systemTts?.shutdown() }
            systemTts = null
        }
    }

    private fun releaseActiveAudioTrack() {
        val track = currentAudioTrack
        currentAudioTrack = null
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun startSession(
        context: Context,
        noteId: String,
        sentences: List<String>,
        startIndex: Int,
        speed: Float,
    ) {
        playbackJob?.cancel()
        releaseActiveAudioTrack()
        runCatching { systemTts?.stop() }
        pausedRequested = false
        currentSessionSentences = sentences
        currentSentenceIndex = startIndex

        _state.value = TtsPlaybackState(
            active = true,
            playing = true,
            synthesizing = true,
            noteId = noteId,
            speed = speed,
            currentIndex = startIndex,
            totalChunks = sentences.size,
        )

        playbackJob = scope.launch {
            try {
                for (idx in startIndex until sentences.size) {
                    if (!isActive) break
                    currentSentenceIndex = idx
                    _state.value = _state.value.copy(
                        currentIndex = idx,
                        synthesizing = true,
                    )

                    val sentence = sentences[idx]
                    val playedNeural = tryPlaySentenceNeural(context, sentence, speed) {
                        isActive
                    }
                    if (!playedNeural && isActive) {
                        playSentenceFallbackSystemTts(context, sentence, speed)
                    }
                }
                if (isActive) {
                    currentSessionSentences = emptyList()
                    currentSentenceIndex = 0
                    _state.value = TtsPlaybackState(speed = _state.value.speed)
                    touchIdleTimer()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DiagLogger.record("OFFLINE-TTS-PLAY-ERR", "朗读中断", t.message.orEmpty())
                _state.value = TtsPlaybackState(speed = _state.value.speed)
            } finally {
                releaseActiveAudioTrack()
            }
        }
    }

    private suspend fun tryPlaySentenceNeural(
        context: Context,
        sentence: String,
        speed: Float,
        isJobActive: () -> Boolean,
    ): Boolean {
        if (!hasBundledTtsAssets(context)) return false
        val generated = try {
            ttsMutex.withLock {
                val engine = getOrCreateOfflineTtsLocked(context) ?: return@withLock null
                touchIdleTimer()
                engine.generate(
                    text = sentence,
                    sid = DEFAULT_SPEAKER_ID,
                    speed = speed,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-TTS-GEN-ERR", "本地语音合成回退", t.message.orEmpty())
            null
        } ?: return false

        val samples = generated.samples
        val sampleRate = generated.sampleRate
        if (samples.isEmpty() || sampleRate <= 0) return false

        _state.value = _state.value.copy(synthesizing = false)

        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        ).coerceAtLeast(sampleRate * 4 / 5)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        currentAudioTrack = track
        try {
            if (!pausedRequested) {
                track.play()
            }
            var offset = 0
            while (offset < samples.size && isJobActive()) {
                while (pausedRequested && isJobActive()) {
                    delay(80L)
                }
                if (!isJobActive()) break
                val count = minOf(PCM_WRITE_FRAMES, samples.size - offset)
                val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }
            return true
        } finally {
            if (currentAudioTrack === track) {
                releaseActiveAudioTrack()
            } else {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    private suspend fun getOrInitSystemTts(context: Context): TextToSpeech? = withContext(Dispatchers.Main) {
        systemTts?.let { return@withContext it }
        suspendCancellableCoroutine<TextToSpeech?> { cont ->
            var holder: TextToSpeech? = null
            holder = TextToSpeech(context) { status ->
                val inst = holder
                if (status == TextToSpeech.SUCCESS && inst != null) {
                    runCatching { inst.language = Locale.CHINA }
                    systemTts = inst
                    if (cont.isActive) cont.resume(inst)
                } else {
                    runCatching { inst?.shutdown() }
                    if (cont.isActive) cont.resume(null)
                }
            }
            cont.invokeOnCancellation {
                runCatching { holder?.shutdown() }
            }
        }
    }

    private suspend fun playSentenceFallbackSystemTts(
        context: Context,
        sentence: String,
        speed: Float,
    ) {
        val tts = getOrInitSystemTts(context) ?: return
        while (pausedRequested) {
            delay(80L)
        }
        _state.value = _state.value.copy(synthesizing = false)
        suspendCancellableCoroutine<Unit> { cont ->
            val uttId = "rn_utt_${UUID.randomUUID().toString().take(8)}"
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                }
            })
            runCatching { tts.setSpeechRate(speed) }
            val langTag = OfflineAiEngine.detectLanguage(sentence)
            runCatching {
                tts.language = when (langTag) {
                    "en" -> Locale.US
                    "ja" -> Locale.JAPAN
                    "ko" -> Locale.KOREA
                    else -> Locale.CHINA
                }
            }
            val code = tts.speak(sentence, TextToSpeech.QUEUE_FLUSH, Bundle(), uttId)
            if (code != TextToSpeech.SUCCESS && cont.isActive) {
                cont.resume(Unit)
            }
            cont.invokeOnCancellation {
                runCatching { tts.stop() }
            }
        }
    }
}
