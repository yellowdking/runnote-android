package com.yellowdking.runnote.data

import android.content.Context
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val DEFAULT_VOICE_PORT: Int = 18630

fun normalizeVoiceMode(raw: String?): String = RelayGateManager.normalizeMode(raw)

@Serializable
data class VoiceConfig(
    val host: String = "",
    val port: Int = DEFAULT_VOICE_PORT,
    val mode: String = "builtin",
) {
    val configured: Boolean
        get() = when (normalizeVoiceMode(mode)) {
            RelayGateManager.MODE_OFFLINE -> true
            "builtin_cn" -> VoiceClient.hasBuiltinVoice()
            "custom" -> host.isNotBlank()
            else -> false
        }
}

fun VoiceConfig.effectiveEndpoint(): Pair<String, Int> =
    when (normalizeVoiceMode(mode)) {
        "builtin_cn" -> VoiceClient.unsealBuiltinEndpoint()
        "custom" -> host to port
        else -> "" to DEFAULT_VOICE_PORT
    }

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

data class ParsedVoiceEndpoint(
    val host: String,
    val port: Int,
    val scheme: String,
    val baseUrl: String,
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

internal data class CachedVhpSession(
    val ticket: String,
    val sessionKey: String,
    val expiresAtMonoSec: Double,
    val expiresAtWallSec: Double,
    val refreshMarginSec: Double,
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
 * Zero-key VHP-v1 client for speech transcription (`zh`) and 4-language translation (`zh`/`en`/`ja`/`ko`).
 */
object VoiceClient {
    const val BUILTIN_VOICE_PORT: Int = DEFAULT_VOICE_PORT
    private val BUILTIN_VOICE_APP_ID: ByteArray = "com.yellowdking.runnote".toByteArray(Charsets.UTF_8)
    private val BUILTIN_VOICE_DOMAIN: ByteArray = "runnote:builtin-voice:v1".toByteArray(Charsets.UTF_8)
    private const val BUILTIN_VOICE_SEALED_HEX: String = "0b72e6ea33ea15bb691cb4e1f9a071108fac6b"

    const val VHP_VERSION: String = "VHP-v1"
    const val VHP_PROTOCOL_KEY_STR: String = "voice-hub-protocol-v1:7d3e9a2c5f1b8046c2e8a4d9f3106b72"
    private val VHP_PROTOCOL_KEY: ByteArray = VHP_PROTOCOL_KEY_STR.toByteArray(Charsets.UTF_8)
    private const val CLIENT_ID: String = "runnote/3.2"
    private const val USER_AGENT: String = "RunNote-Android/3.2"
    private const val MAX_TICKET_REFRESH_MARGIN_SEC: Double = 60.0
    const val MAX_AUDIO_UPLOAD_BYTES: Int = 50 * 1024 * 1024 // 50 MiB per segment
    const val MAX_RESPONSE_BYTES: Int = 16 * 1024 * 1024

    const val VOICE_DEPLOY_CMD: String =
        "# 1. 启动语音与翻译服务（放行 TCP 18630）\n" +
            "docker run -d --name voice-hub --restart unless-stopped -p 18630:18630 -v voice-models:/opt/voice-hub/models ghcr.io/yellowdking/voice-hub:latest\n\n" +
            "# 2. 验证服务状态\n" +
            "curl http://127.0.0.1:18630/health"

    private val HOST_SAFE_REGEX = Regex("^[A-Za-z0-9._:-]+$")
    private val rng = SecureRandom()
    private val sessionCache = ConcurrentHashMap<String, CachedVhpSession>()
    private val clockOffsetsSec = ConcurrentHashMap<String, Double>()
    private val handshakeMutexes = ConcurrentHashMap<String, Mutex>()

    internal val defaultHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun clearSessionCache() {
        sessionCache.clear()
        clockOffsetsSec.clear()
        handshakeMutexes.clear()
    }

    fun unsealBuiltinEndpoint(): Pair<String, Int> {
        val sealedHex = BUILTIN_VOICE_SEALED_HEX.trim()
        if (sealedHex.isEmpty() || sealedHex.length % 2 != 0) return "" to DEFAULT_VOICE_PORT
        return try {
            val raw = ByteArray(sealedHex.length / 2) { idx ->
                val hi = Character.digit(sealedHex[idx * 2], 16)
                val lo = Character.digit(sealedHex[idx * 2 + 1], 16)
                require(hi >= 0 && lo >= 0)
                ((hi shl 4) or lo).toByte()
            }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(BUILTIN_VOICE_APP_ID, "HmacSHA256"))
            val stream = ByteArray(raw.size)
            var offset = 0
            var ctr = 0
            val ctrBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
            while (offset < raw.size) {
                mac.reset()
                mac.update(BUILTIN_VOICE_DOMAIN)
                ctrBuf.clear()
                ctrBuf.putInt(ctr)
                mac.update(ctrBuf.array())
                val block = mac.doFinal()
                val take = minOf(block.size, raw.size - offset)
                System.arraycopy(block, 0, stream, offset, take)
                offset += take
                ctr++
            }
            val plain = ByteArray(raw.size) { i -> (raw[i].toInt() xor stream[i].toInt()).toByte() }
            val unsealed = String(plain, Charsets.UTF_8).trim()
            plain.fill(0)
            stream.fill(0)
            val sep = unsealed.lastIndexOf(':')
            if (sep <= 0) {
                "" to DEFAULT_VOICE_PORT
            } else {
                val h = unsealed.substring(0, sep).trim()
                val p = unsealed.substring(sep + 1).trim().toIntOrNull() ?: DEFAULT_VOICE_PORT
                if (h.isEmpty()) "" to DEFAULT_VOICE_PORT else h to p
            }
        } catch (_: Exception) {
            "" to DEFAULT_VOICE_PORT
        }
    }

    fun hasBuiltinVoice(): Boolean = unsealBuiltinEndpoint().first.isNotEmpty()

    private fun isOfflineMode(config: VoiceConfig): Boolean =
        normalizeVoiceMode(config.mode) == RelayGateManager.MODE_OFFLINE

    private fun isBuiltinModeDisabled(config: VoiceConfig): Boolean =
        RelayGateManager.isOutboundBlocked(config.mode)

    fun redactBuiltinVoice(text: String?): String {
        val raw = text.orEmpty()
        if (raw.isEmpty()) return ""
        val (bHost, bPort) = unsealBuiltinEndpoint()
        if (bHost.isEmpty()) return raw
        var out = raw
        for (tok in listOf(
            "https://$bHost:$bPort",
            "http://$bHost:$bPort",
            "https://$bHost",
            "http://$bHost",
            "$bHost:$bPort",
            bHost,
        )) {
            out = out.replace(tok, "[已隐藏]", ignoreCase = true)
        }
        return out
    }

    fun parseVoiceEndpoint(hostOrUrl: String, port: Int = DEFAULT_VOICE_PORT): ParsedVoiceEndpoint {
        val fallbackPort = if (port == 0) DEFAULT_VOICE_PORT else port
        if (fallbackPort !in 1..65535) throw IllegalArgumentException("服务地址无效")
        var raw = hostOrUrl.trim()
        if (raw.isEmpty()) {
            return ParsedVoiceEndpoint(host = "", port = fallbackPort, scheme = "http", baseUrl = "")
        }
        val lower = raw.lowercase()
        when {
            lower.startsWith("voicehub://") -> raw = "http://" + raw.substring("voicehub://".length)
            lower.startsWith("voicehubs://") -> raw = "https://" + raw.substring("voicehubs://".length)
            "://" !in raw -> {
                raw = if (raw.count { it == ':' } >= 2 && !raw.startsWith("[")) {
                    "http://[$raw]"
                } else {
                    "http://$raw"
                }
            }
        }
        val uri = try {
            URI(raw)
        } catch (e: Exception) {
            throw IllegalArgumentException("服务地址无效", e)
        }
        val scheme = (uri.scheme ?: "http").lowercase()
        if (scheme != "http" && scheme != "https") throw IllegalArgumentException("仅支持 HTTP 或 HTTPS")
        val rawHost = uri.host ?: throw IllegalArgumentException("服务地址无效")
        val cleanHost = rawHost.removePrefix("[").removeSuffix("]").trim()
        if (cleanHost.isEmpty() || !HOST_SAFE_REGEX.matches(cleanHost)) {
            throw IllegalArgumentException("服务地址无效")
        }
        val effPort = if (uri.port in 1..65535) uri.port else fallbackPort
        val hostFmt = if (':' in cleanHost) "[$cleanHost]" else cleanHost
        val baseUrl = "$scheme://$hostFmt:$effPort"
        return ParsedVoiceEndpoint(host = cleanHost, port = effPort, scheme = scheme, baseUrl = baseUrl)
    }

    private fun hmacSha256Hex(keyBytes: ByteArray, msg: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        val digest = mac.doFinal(msg.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun randomHex(byteCount: Int): String {
        val b = ByteArray(byteCount)
        rng.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    fun computeHandshakeProof(ts: Long, clientNonce: String, clientId: String = CLIENT_ID): String {
        val msg = "$VHP_VERSION|handshake|$ts|$clientNonce|$clientId"
        return hmacSha256Hex(VHP_PROTOCOL_KEY, msg)
    }

    fun deriveSessionKey(clientNonce: String, serverNonce: String): String {
        val msg = "$VHP_VERSION|session|$clientNonce|$serverNonce"
        return hmacSha256Hex(VHP_PROTOCOL_KEY, msg)
    }

    fun signRequest(
        sessionKey: String,
        ts: Long,
        nonce: String,
        method: String,
        pathWithQuery: String,
        bodyBytes: ByteArray,
    ): String {
        val bodyHash = sha256Hex(bodyBytes)
        val canonical = "$ts\n$nonce\n${method.uppercase()}\n$pathWithQuery\n$bodyHash"
        return hmacSha256Hex(sessionKey.toByteArray(Charsets.UTF_8), canonical)
    }

    private fun readBounded(bodyStream: java.io.InputStream?, maxBytes: Int = MAX_RESPONSE_BYTES): ByteArray {
        if (bodyStream == null) return ByteArray(0)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16_384)
        var total = 0
        bodyStream.use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw IllegalStateException("响应体积超限")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private suspend fun okhttp3.Call.executeCancellable(): okhttp3.Response =
        suspendCancellableCoroutine { cont ->
            val call = this
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    if (cont.isCancelled) return
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    if (!cont.isActive) {
                        runCatching { response.close() }
                        return
                    }
                    cont.resume(response)
                    if (cont.isCancelled) {
                        runCatching { response.close() }
                    }
                }
            })
        }

    private suspend fun getOrCreateSession(
        baseUrl: String,
        client: OkHttpClient,
        forceRefresh: Boolean = false,
    ): CachedVhpSession {
        val nowMono = System.nanoTime() / 1_000_000_000.0
        val nowWall = System.currentTimeMillis() / 1_000.0
        if (!forceRefresh) {
            sessionCache[baseUrl]?.let { cached ->
                if (
                    nowMono + cached.refreshMarginSec < cached.expiresAtMonoSec &&
                    nowWall + cached.refreshMarginSec < cached.expiresAtWallSec
                ) {
                    return cached
                }
            }
        }
        val mutex = handshakeMutexes.computeIfAbsent(baseUrl) { Mutex() }
        return mutex.withLock {
            val reMono = System.nanoTime() / 1_000_000_000.0
            val reWall = System.currentTimeMillis() / 1_000.0
            if (!forceRefresh) {
                sessionCache[baseUrl]?.let { cached ->
                    if (
                        reMono + cached.refreshMarginSec < cached.expiresAtMonoSec &&
                        reWall + cached.refreshMarginSec < cached.expiresAtWallSec
                    ) {
                        return@withLock cached
                    }
                }
            }
            performHandshake(baseUrl, client, allowClockRetry = true)
        }
    }

    private suspend fun performHandshake(
        baseUrl: String,
        client: OkHttpClient,
        allowClockRetry: Boolean,
    ): CachedVhpSession {
        val offset = clockOffsetsSec[baseUrl] ?: 0.0
        val ts = ((System.currentTimeMillis() / 1_000.0) + offset).toLong()
        val clientNonce = randomHex(16)
        val proof = computeHandshakeProof(ts, clientNonce, CLIENT_ID)
        val payloadStr = RunNoteJson.encodeToString(
            buildJsonObject {
                put("ts", ts)
                put("client_nonce", clientNonce)
                put("client", CLIENT_ID)
            }
        )
        val req = Request.Builder()
            .url("$baseUrl/v1/handshake")
            .header("User-Agent", USER_AGENT)
            .header("X-VHP-Version", VHP_VERSION)
            .header("X-VHP-Proof", proof)
            .post(payloadStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).executeCancellable().use { resp ->
            val rawBytes = readBounded(resp.body?.byteStream())
            val bodyText = String(rawBytes, Charsets.UTF_8)
            if (resp.code == 409 && allowClockRetry) {
                val hdrTime = resp.header("X-VHP-Server-Time")?.trim()?.toDoubleOrNull()
                val jsonTime = runCatching {
                    (RunNoteJson.parseToJsonElement(bodyText) as? JsonObject)
                        ?.get("server_time")?.jsonPrimitive?.doubleOrNull
                }.getOrNull()
                val srvTime = hdrTime ?: jsonTime
                if (srvTime != null && srvTime > 0) {
                    clockOffsetsSec[baseUrl] = srvTime - (System.currentTimeMillis() / 1_000.0)
                    return performHandshake(baseUrl, client, allowClockRetry = false)
                }
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException("服务握手失败 (${resp.code})")
            }
            val obj = RunNoteJson.parseToJsonElement(bodyText) as? JsonObject
                ?: throw IllegalStateException("服务响应异常")
            val ticket = obj["ticket"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val serverNonce = obj["server_nonce"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val expiresIn = (obj["expires_in"]?.jsonPrimitive?.doubleOrNull ?: 600.0).coerceAtLeast(30.0)
            val srvTime = obj["server_time"]?.jsonPrimitive?.doubleOrNull
            if (srvTime != null && srvTime > 0) {
                clockOffsetsSec[baseUrl] = srvTime - (System.currentTimeMillis() / 1_000.0)
            }
            if (ticket.isEmpty() || serverNonce.isEmpty()) {
                throw IllegalStateException("服务握手响应无效")
            }
            val sessionKey = deriveSessionKey(clientNonce, serverNonce)
            val margin = minOf(MAX_TICKET_REFRESH_MARGIN_SEC, expiresIn * 0.2)
            val session = CachedVhpSession(
                ticket = ticket,
                sessionKey = sessionKey,
                expiresAtMonoSec = (System.nanoTime() / 1_000_000_000.0) + expiresIn,
                expiresAtWallSec = (System.currentTimeMillis() / 1_000.0) + expiresIn,
                refreshMarginSec = margin,
            )
            sessionCache[baseUrl] = session
            return session
        }
    }

    private suspend fun executeSigned(
        baseUrl: String,
        method: String,
        pathWithQuery: String,
        bodyBytes: ByteArray,
        contentType: String,
        client: OkHttpClient,
    ): Pair<Int, String> {
        for (attempt in 0..1) {
            val sess = getOrCreateSession(baseUrl, client, forceRefresh = attempt > 0)
            val offset = clockOffsetsSec[baseUrl] ?: 0.0
            val ts = ((System.currentTimeMillis() / 1_000.0) + offset).toLong()
            val nonce = randomHex(12)
            val sig = signRequest(sess.sessionKey, ts, nonce, method, pathWithQuery, bodyBytes)

            val builder = Request.Builder()
                .url("$baseUrl$pathWithQuery")
                .header("User-Agent", USER_AGENT)
                .header("X-VHP-Version", VHP_VERSION)
                .header("X-VHP-Ticket", sess.ticket)
                .header("X-VHP-Timestamp", ts.toString())
                .header("X-VHP-Nonce", nonce)
                .header("X-VHP-Signature", sig)

            if (method.equals("GET", ignoreCase = true)) {
                builder.get()
            } else {
                builder.method(method.uppercase(), bodyBytes.toRequestBody(contentType.toMediaType()))
            }

            val (respCode, text, hdrTime) = client.newCall(builder.build()).executeCancellable().use { resp ->
                val bodyStr = String(readBounded(resp.body?.byteStream()), Charsets.UTF_8)
                val srvHdr = resp.header("X-VHP-Server-Time")?.trim()?.toDoubleOrNull()
                Triple(resp.code, bodyStr, srvHdr)
            }
            if ((respCode == 401 || respCode == 409) && attempt == 0) {
                if (hdrTime != null && hdrTime > 0) {
                    clockOffsetsSec[baseUrl] = hdrTime - (System.currentTimeMillis() / 1_000.0)
                }
                sessionCache.remove(baseUrl)
                continue
            }
            return respCode to text
        }
        return 401 to ""
    }

    suspend fun ping(
        config: VoiceConfig,
        httpClient: OkHttpClient = defaultHttpClient,
        context: Context? = null,
    ): VoicePingResult = withContext(Dispatchers.IO) {
        if (isOfflineMode(config)) {
            return@withContext OfflineAiEngine.pingVoice(context)
        }
        if (isBuiltinModeDisabled(config)) {
            return@withContext VoicePingResult(ok = false, error = "连接失败", code = "ERR_UNREACHABLE")
        }
        val (effHost, effPort) = config.effectiveEndpoint()
        if (effHost.isBlank()) {
            return@withContext VoicePingResult(ok = false, error = "请填写服务地址", code = "ERR_NOT_CONFIGURED")
        }
        val parsed = try {
            parseVoiceEndpoint(effHost, effPort)
        } catch (e: Exception) {
            return@withContext VoicePingResult(ok = false, error = e.message ?: "服务地址无效", code = "ERR_BAD_ENDPOINT")
        }
        val t0 = System.nanoTime()
        try {
            val (code, bodyText) = executeSigned(
                baseUrl = parsed.baseUrl,
                method = "GET",
                pathWithQuery = "/v1/capabilities",
                bodyBytes = ByteArray(0),
                contentType = "application/json",
                client = httpClient,
            )
            val latency = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            if (code in 200..299) {
                VoicePingResult(ok = true, latencyMs = latency, statusText = "已连通 ${latency}ms")
            } else {
                val errMsg = extractServerError(bodyText).ifBlank { "连接失败 ($code)" }
                VoicePingResult(ok = false, error = redactBuiltinVoice(errMsg), code = "ERR_HTTP_$code")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            DiagLogger.record("VOICE-PING-TIMEOUT", "连接超时", parsed.baseUrl)
            VoicePingResult(ok = false, error = "连接超时", code = "ERR_TIMEOUT")
        } catch (e: Exception) {
            val clean = redactBuiltinVoice(e.message).ifBlank { "无法连接服务" }
            DiagLogger.recordError("VOICE-PING-FAIL", clean, e)
            VoicePingResult(ok = false, error = clean, code = "ERR_UNREACHABLE")
        }
    }

    suspend fun transcribeBytes(
        audioBytes: ByteArray,
        mime: String = "audio/mp4",
        config: VoiceConfig = VoiceConfig(),
        lang: String = "zh",
        httpClient: OkHttpClient = defaultHttpClient,
        context: Context? = null,
    ): VoiceTranscribeResult = withContext(Dispatchers.IO) {
        if (isOfflineMode(config)) {
            if (audioBytes.isEmpty()) {
                return@withContext VoiceTranscribeResult(ok = false, error = "录音数据为空", code = "ERR_EMPTY")
            }
            if (audioBytes.size > MAX_AUDIO_UPLOAD_BYTES) {
                return@withContext VoiceTranscribeResult(ok = false, error = "单段音频体积超限", code = "ERR_TOO_LARGE")
            }
            return@withContext OfflineAiEngine.transcribeAudio(
                context = context,
                audioBytes = audioBytes,
                lang = lang,
                mime = mime,
            )
        }
        if (isBuiltinModeDisabled(config)) {
            return@withContext VoiceTranscribeResult(ok = false, error = "连接失败", code = "ERR_UNREACHABLE")
        }
        if (audioBytes.isEmpty()) {
            return@withContext VoiceTranscribeResult(ok = false, error = "录音数据为空", code = "ERR_EMPTY")
        }
        if (audioBytes.size > MAX_AUDIO_UPLOAD_BYTES) {
            return@withContext VoiceTranscribeResult(ok = false, error = "单段音频体积超限", code = "ERR_TOO_LARGE")
        }
        val (effHost, effPort) = config.effectiveEndpoint()
        if (effHost.isBlank()) {
            return@withContext VoiceTranscribeResult(ok = false, error = "请先配置语音服务", code = "ERR_NOT_CONFIGURED")
        }
        val parsed = try {
            parseVoiceEndpoint(effHost, effPort)
        } catch (e: Exception) {
            return@withContext VoiceTranscribeResult(ok = false, error = e.message ?: "服务地址无效", code = "ERR_BAD_ENDPOINT")
        }
        val cleanLang = lang.trim().lowercase().ifBlank { "zh" }
        val cleanMime = mime.trim().ifBlank { "audio/mp4" }
        try {
            val (code, bodyText) = executeSigned(
                baseUrl = parsed.baseUrl,
                method = "POST",
                pathWithQuery = "/v1/transcribe?lang=$cleanLang",
                bodyBytes = audioBytes,
                contentType = cleanMime,
                client = httpClient,
            )
            if (code !in 200..299) {
                val err = extractServerError(bodyText).ifBlank { "转写失败 ($code)" }
                return@withContext VoiceTranscribeResult(ok = false, error = redactBuiltinVoice(err), code = "ERR_HTTP_$code")
            }
            val obj = RunNoteJson.parseToJsonElement(bodyText) as? JsonObject
                ?: return@withContext VoiceTranscribeResult(ok = false, error = "服务返回异常", code = "ERR_PARSE")
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val durSec = obj["duration_sec"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            val segs = (obj["segments"] as? JsonArray)?.mapNotNull { el ->
                val sObj = el as? JsonObject ?: return@mapNotNull null
                val sTxt = sObj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (sTxt.isEmpty()) return@mapNotNull null
                val stSec = sObj["start"]?.jsonPrimitive?.doubleOrNull
                    ?: (sObj["startMs"]?.jsonPrimitive?.doubleOrNull?.div(1000.0))
                    ?: 0.0
                val edSec = sObj["end"]?.jsonPrimitive?.doubleOrNull
                    ?: (sObj["endMs"]?.jsonPrimitive?.doubleOrNull?.div(1000.0))
                    ?: stSec
                val stMs = (stSec * 1000.0).toLong().coerceAtLeast(0L)
                val edMs = (edSec * 1000.0).toLong().coerceAtLeast(stMs)
                val spk = sObj["speaker"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                TranscriptSegment(startMs = stMs, endMs = edMs, text = sTxt, speaker = spk)
            }.orEmpty()
            VoiceTranscribeResult(ok = true, text = text, segments = segs, durationSec = durSec)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            VoiceTranscribeResult(ok = false, error = "转写超时，请稍后重试", code = "ERR_TIMEOUT")
        } catch (e: Exception) {
            VoiceTranscribeResult(
                ok = false,
                error = redactBuiltinVoice(e.message).ifBlank { "转写失败" },
                code = "ERR_NETWORK",
            )
        }
    }

    suspend fun translateText(
        text: String,
        targetLang: String,
        sourceLang: String = "auto",
        config: VoiceConfig = VoiceConfig(),
        httpClient: OkHttpClient = defaultHttpClient,
    ): VoiceTranslateResult = withContext(Dispatchers.IO) {
        if (isOfflineMode(config)) {
            return@withContext OfflineAiEngine.translateText(
                text = text,
                targetLang = targetLang,
                sourceLang = sourceLang,
            )
        }
        if (isBuiltinModeDisabled(config)) {
            return@withContext VoiceTranslateResult(ok = false, error = "连接失败", code = "ERR_UNREACHABLE")
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return@withContext VoiceTranslateResult(ok = false, error = "待翻译内容为空", code = "ERR_EMPTY")
        }
        val cleanTarget = targetLang.trim().lowercase()
        if (cleanTarget !in setOf("zh", "en", "ja", "ko")) {
            return@withContext VoiceTranslateResult(ok = false, error = "不支持的目标语言", code = "ERR_LANG")
        }
        val (effHost, effPort) = config.effectiveEndpoint()
        if (effHost.isBlank()) {
            return@withContext VoiceTranslateResult(ok = false, error = "请先配置翻译服务", code = "ERR_NOT_CONFIGURED")
        }
        val parsed = try {
            parseVoiceEndpoint(effHost, effPort)
        } catch (e: Exception) {
            return@withContext VoiceTranslateResult(ok = false, error = e.message ?: "服务地址无效", code = "ERR_BAD_ENDPOINT")
        }
        val payloadBytes = RunNoteJson.encodeToString(
            buildJsonObject {
                put("text", cleanText)
                put("target_lang", cleanTarget)
                put("source_lang", sourceLang.trim().lowercase().ifBlank { "auto" })
            }
        ).toByteArray(Charsets.UTF_8)

        try {
            val (code, bodyText) = executeSigned(
                baseUrl = parsed.baseUrl,
                method = "POST",
                pathWithQuery = "/v1/translate",
                bodyBytes = payloadBytes,
                contentType = "application/json; charset=utf-8",
                client = httpClient,
            )
            if (code !in 200..299) {
                val err = extractServerError(bodyText).ifBlank { "翻译失败 ($code)" }
                return@withContext VoiceTranslateResult(ok = false, error = redactBuiltinVoice(err), code = "ERR_HTTP_$code")
            }
            val obj = RunNoteJson.parseToJsonElement(bodyText) as? JsonObject
                ?: return@withContext VoiceTranslateResult(ok = false, error = "服务返回异常", code = "ERR_PARSE")
            val translated = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val srcL = obj["source_lang"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { sourceLang }
            val tgtL = obj["target_lang"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { cleanTarget }
            VoiceTranslateResult(ok = true, text = translated, sourceLang = srcL, targetLang = tgtL)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            VoiceTranslateResult(ok = false, error = "翻译超时，请稍后重试", code = "ERR_TIMEOUT")
        } catch (e: Exception) {
            VoiceTranslateResult(
                ok = false,
                error = redactBuiltinVoice(e.message).ifBlank { "翻译失败" },
                code = "ERR_NETWORK",
            )
        }
    }

    private fun extractServerError(bodyText: String): String {
        if (bodyText.isBlank()) return ""
        return runCatching {
            val obj = RunNoteJson.parseToJsonElement(bodyText) as? JsonObject ?: return@runCatching ""
            val errEl = obj["error"]
            when (errEl) {
                is JsonObject -> errEl["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                else -> errEl?.jsonPrimitive?.contentOrNull
                    ?: obj["detail"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }
        }.getOrDefault("")
    }
}
