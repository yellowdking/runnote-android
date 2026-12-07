package com.yellowdking.runnote.data

import android.content.Context
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

const val DEFAULT_VOICE_PORT: Int = 18630

fun normalizeVoiceMode(@Suppress("UNUSED_PARAMETER") raw: String?): String =
    RelayGateManager.MODE_OFFLINE

@Serializable
data class VoiceConfig(
    val host: String = "",
    val port: Int = 0,
    val mode: String = RelayGateManager.MODE_OFFLINE,
) {
    val configured: Boolean
        get() = true
}

fun VoiceConfig.effectiveEndpoint(): Pair<String, Int> = "" to 0

@Serializable
data class VoiceSegment(
    val assetId: String,
    val mime: String = "audio/mp4",
    val durationMs: Long = 0L,
    val createdAt: String = "",
)

@Serializable
data class TranscriptSegment(
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val text: String = "",
    val speaker: String = "",
) {
    val start: Double get() = startMs / 1000.0
    val end: Double get() = endMs / 1000.0
}

@Serializable
data class VoiceTranslation(
    val targetLang: String = "en",
    val text: String = "",
)

@Serializable
data class VoiceAnnotation(
    val id: String,
    val timestampMs: Long = 0L,
    val text: String = "",
    val createdAt: String = "",
)

@Serializable
data class VoiceClipData(
    val id: String,
    val title: String = "语音片段",
    val segments: List<VoiceSegment> = emptyList(),
    val durationMs: Long = 0L,
    val transcript: String = "",
    val transcriptSegments: List<TranscriptSegment> = emptyList(),
    val translation: VoiceTranslation? = null,
    val annotations: List<VoiceAnnotation> = emptyList(),
    val summaryNote: String = "",
)

data class VoicePingResult(
    val ok: Boolean,
    val latencyMs: Int = 0,
    val statusText: String = "",
    val error: String = "",
    val code: String = "",
)

data class VoiceTranscribeResult(
    val ok: Boolean,
    val text: String = "",
    val segments: List<TranscriptSegment> = emptyList(),
    val durationSec: Double = 0.0,
    val language: String = "zh",
    val elapsedMs: Long = 0L,
    val error: String = "",
    val code: String = "",
)

data class VoiceTranslateResult(
    val ok: Boolean,
    val text: String = "",
    val sourceLang: String = "auto",
    val targetLang: String = "en",
    val error: String = "",
    val code: String = "",
)

val SUPPORTED_TRANSLATE_LANGS: List<Pair<String, String>> = listOf(
    "zh" to "中文",
    "en" to "英语",
    "ja" to "日语",
    "ko" to "韩语",
)

fun formatAudioDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format("%d:%02d:%02d", h, m, s)
    } else {
        String.format("%02d:%02d", m, s)
    }
}

fun parseVoiceNoteContent(content: JsonObject): VoiceClipData {
    val segs = (content["segments"] as? JsonArray)?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (!ASSET_ID_REGEX.matches(aid)) return@mapNotNull null
        val mime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { "audio/mp4" } ?: "audio/mp4"
        val dur = obj["durationMs"]?.jsonPrimitive?.longOrNull
            ?: obj["durationMs"]?.jsonPrimitive?.doubleOrNull?.toLong()
            ?: 0L
        val created = obj["createdAt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        VoiceSegment(assetId = aid, mime = mime, durationMs = dur.coerceAtLeast(0L), createdAt = created)
    }.orEmpty()

    val rawDur = content["durationMs"]?.jsonPrimitive?.longOrNull
        ?: content["durationMs"]?.jsonPrimitive?.doubleOrNull?.toLong()
        ?: 0L
    val totalDur = if (rawDur > 0L) rawDur else segs.sumOf { it.durationMs }

    val transcript = content["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val tSegs = (content["transcriptSegments"] as? JsonArray)?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val txt = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (txt.isEmpty()) return@mapNotNull null
        val st = obj["startMs"]?.jsonPrimitive?.longOrNull
            ?: obj["startMs"]?.jsonPrimitive?.doubleOrNull?.toLong()
            ?: 0L
        val ed = obj["endMs"]?.jsonPrimitive?.longOrNull
            ?: obj["endMs"]?.jsonPrimitive?.doubleOrNull?.toLong()
            ?: st
        val spk = obj["speaker"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        TranscriptSegment(
            startMs = st.coerceAtLeast(0L),
            endMs = ed.coerceAtLeast(st),
            text = txt,
            speaker = spk,
        )
    }.orEmpty()

    val trObj = content["translation"] as? JsonObject
    val translation = trObj?.let {
        val tText = it["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val tLang = it["targetLang"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { "en" } ?: "en"
        if (tText.isNotEmpty()) VoiceTranslation(targetLang = tLang, text = tText) else null
    }

    val anns = (content["annotations"] as? JsonArray)?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val txt = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (txt.isEmpty()) return@mapNotNull null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "ann-${System.nanoTime()}" }
        val ts = obj["timestampMs"]?.jsonPrimitive?.longOrNull
            ?: obj["timestampMs"]?.jsonPrimitive?.doubleOrNull?.toLong()
            ?: 0L
        val created = obj["createdAt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        VoiceAnnotation(id = id, timestampMs = ts.coerceAtLeast(0L), text = txt, createdAt = created)
    }?.sortedBy { it.timestampMs }.orEmpty()

    val summaryNote = content["summaryNote"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val clipId = content["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "voice" }
    val clipTitle = content["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "语音片段" }
    return VoiceClipData(
        id = clipId,
        title = clipTitle,
        segments = segs,
        durationMs = totalDur.coerceAtLeast(0L),
        transcript = transcript,
        transcriptSegments = tSegs,
        translation = translation,
        annotations = anns,
        summaryNote = summaryNote,
    )
}

fun encodeVoiceNoteContent(data: VoiceClipData, includeClipMeta: Boolean = false): JsonObject = buildJsonObject {
    if (includeClipMeta) {
        put("id", data.id)
        if (data.title.isNotBlank()) put("title", data.title)
    }
    put("segments", buildJsonArray {
        data.segments.forEach { seg ->
            add(buildJsonObject {
                put("assetId", seg.assetId.lowercase())
                put("mime", seg.mime)
                put("durationMs", seg.durationMs)
                if (seg.createdAt.isNotEmpty()) put("createdAt", seg.createdAt)
            })
        }
    })
    val dur = if (data.durationMs > 0L) data.durationMs else data.segments.sumOf { it.durationMs }
    put("durationMs", dur)
    put("transcript", data.transcript)
    put("transcriptSegments", buildJsonArray {
        data.transcriptSegments.forEach { ts ->
            add(buildJsonObject {
                put("startMs", ts.startMs)
                put("endMs", ts.endMs)
                put("text", ts.text)
                if (ts.speaker.isNotBlank()) put("speaker", ts.speaker)
            })
        }
    })
    val tr = data.translation
    if (tr != null && tr.text.isNotBlank()) {
        put("translation", buildJsonObject {
            put("targetLang", tr.targetLang)
            put("text", tr.text)
        })
    } else {
        put("translation", JsonNull)
    }
    put("annotations", buildJsonArray {
        data.annotations.sortedBy { it.timestampMs }.forEach { ann ->
            add(buildJsonObject {
                put("id", ann.id)
                put("timestampMs", ann.timestampMs)
                put("text", ann.text)
                if (ann.createdAt.isNotEmpty()) put("createdAt", ann.createdAt)
            })
        }
    })
    put("summaryNote", data.summaryNote)
}

fun parseTextVoiceClips(content: JsonObject): List<VoiceClipData> {
    val arr = content["voiceClips"] as? JsonArray ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty() || !SAFE_ID_REGEX.matches(id)) return@mapNotNull null
        parseVoiceNoteContent(obj).copy(id = id)
    }
}

/**
 * 100% pure on-device client for speech transcription (`zh`) and 4-language translation
 * (`zh` / `en` / `ja` / `ko`) routing directly to [OfflineAiEngine].
 */
object VoiceClient {
    const val MAX_AUDIO_UPLOAD_BYTES: Int = 50 * 1024 * 1024

    suspend fun ping(
        @Suppress("UNUSED_PARAMETER") config: VoiceConfig = VoiceConfig(),
        context: Context? = null,
    ): VoicePingResult = OfflineAiEngine.pingVoice(context)

    suspend fun transcribeAudio(
        audioBytes: ByteArray,
        mime: String = "audio/mp4",
        @Suppress("UNUSED_PARAMETER") config: VoiceConfig = VoiceConfig(),
        lang: String = "zh",
        context: Context? = null,
    ): VoiceTranscribeResult = withContext(Dispatchers.IO) {
        if (audioBytes.isEmpty()) {
            return@withContext VoiceTranscribeResult(ok = false, error = "录音数据为空", code = "ERR_EMPTY")
        }
        if (audioBytes.size > MAX_AUDIO_UPLOAD_BYTES) {
            return@withContext VoiceTranscribeResult(ok = false, error = "单段音频体积超限", code = "ERR_TOO_LARGE")
        }
        OfflineAiEngine.transcribeAudio(
            context = context,
            audioBytes = audioBytes,
            lang = lang,
            mime = mime,
        )
    }

    suspend fun transcribeBytes(
        audioBytes: ByteArray,
        mime: String = "audio/mp4",
        config: VoiceConfig = VoiceConfig(),
        lang: String = "zh",
        context: Context? = null,
    ): VoiceTranscribeResult = transcribeAudio(
        audioBytes = audioBytes,
        mime = mime,
        config = config,
        lang = lang,
        context = context,
    )

    suspend fun translateText(
        text: String,
        targetLang: String,
        sourceLang: String = "auto",
        @Suppress("UNUSED_PARAMETER") config: VoiceConfig = VoiceConfig(),
        context: Context? = null,
    ): VoiceTranslateResult = OfflineAiEngine.translateText(
        text = text,
        targetLang = targetLang,
        sourceLang = sourceLang,
        context = context,
    )
}
