package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.sync.RelayConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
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
import kotlin.math.max

data class ParsedOcrEndpoint(
    val host: String,
    val port: Int,
    val scheme: String,
    val baseUrl: String,
)

data class OcrPingResult(
    val ok: Boolean,
    val latencyMs: Int = 0,
    val statusText: String = "",
    val error: String = "",
    val code: String = "",
)

data class OcrRecognizeResult(
    val ok: Boolean,
    val text: String = "",
    val elapsedMs: Int = 0,
    val error: String = "",
    val code: String = "",
)

internal data class CachedOhpSession(
    val ticket: String,
    val sessionKey: String,
    val expiresAtMonoSec: Double,
    val expiresAtWallSec: Double,
    val refreshMarginSec: Double,
    val clockOffsetSec: Double,
)

private data class CachedCapabilities(
    val caps: Set<String>,
    val expiresAtMs: Long,
)

/**
 * Zero-key OHP-v1 OCR HTTP client aligned with `ocr-hub v0.7.0`.
 * Requires ONLY host (IP or domain) and port (default 18620). Caps response reads at 64 MiB.
 */
object OcrClient {
    const val BUILTIN_OCR_PORT: Int = 18620
    private val BUILTIN_OCR_APP_ID: ByteArray = "com.yellowdking.runnote".toByteArray(Charsets.UTF_8)
    private val BUILTIN_OCR_DOMAIN: ByteArray = "runnote:builtin-ocr:v1".toByteArray(Charsets.UTF_8)
    private const val BUILTIN_OCR_SEALED_HEX: String = "3ad98c232d070dc6f1166478614fb609d2ddd4"

    fun unsealBuiltinEndpoint(): Pair<String, Int> {
        val sealedHex = BUILTIN_OCR_SEALED_HEX.trim()
        if (sealedHex.isEmpty() || sealedHex.length % 2 != 0) return "" to DEFAULT_OCR_PORT
        return try {
            val raw = ByteArray(sealedHex.length / 2) { idx ->
                val hi = Character.digit(sealedHex[idx * 2], 16)
                val lo = Character.digit(sealedHex[idx * 2 + 1], 16)
                require(hi >= 0 && lo >= 0)
                ((hi shl 4) or lo).toByte()
            }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(BUILTIN_OCR_APP_ID, "HmacSHA256"))
            val stream = ByteArray(raw.size)
            var offset = 0
            var ctr = 0
            val ctrBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
            while (offset < raw.size) {
                mac.reset()
                mac.update(BUILTIN_OCR_DOMAIN)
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
                "" to DEFAULT_OCR_PORT
            } else {
                val h = unsealed.substring(0, sep).trim()
                val p = unsealed.substring(sep + 1).trim().toIntOrNull() ?: DEFAULT_OCR_PORT
                if (h.isEmpty()) "" to DEFAULT_OCR_PORT else h to p
            }
        } catch (_: Exception) {
            "" to DEFAULT_OCR_PORT
        }
    }

    fun hasBuiltinOcr(): Boolean = unsealBuiltinEndpoint().first.isNotEmpty()

    fun verifyCnRelayPasscode(passcode: String?): Boolean =
        RelayConfig.verifyCnRelayPasscode(passcode)

    fun redactBuiltinOcr(text: String?): String {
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
    const val OCR_DEPLOY_CMD: String =
        "# 1. 启动文字识别服务（放行 TCP 18620）\n" +
            "docker run -d --name ocr-hub --restart unless-stopped -p 18620:18620 -v ocr-models:/opt/ocr-hub/models bbplin/ocr-hub:latest\n\n" +
            "# 2. 验证服务状态\n" +
            "curl http://127.0.0.1:18620/health"

    const val OHP_VERSION: String = "OHP-v1"
    const val OHP_PROTOCOL_KEY_STR: String = "ocr-hub-protocol-v1:9f4c2e7a1b8d3065e4a9c7d2f1803b56"
    private val OHP_PROTOCOL_KEY: ByteArray = OHP_PROTOCOL_KEY_STR.toByteArray(Charsets.UTF_8)

    private const val CLIENT_ID: String = "runnote/1.2"
    private const val USER_AGENT: String = "RunNote-Android/1.1"
    private const val MAX_TICKET_REFRESH_MARGIN_SEC: Double = 60.0
    private const val CAPABILITIES_TTL_MS: Long = 10L * 60L * 1000L // 10 min
    private const val EMPTY_CAPABILITIES_TTL_MS: Long = 2L * 60L * 1000L // 2 min
    const val MAX_RESPONSE_BYTES: Int = 64 * 1024 * 1024 // 64 MiB

    private val HOST_SAFE_REGEX = Regex("^[A-Za-z0-9._:-]+$")
    private val KNOWN_SUFFIXES = listOf(
        "/v1/ocr/batch",
        "/v1/ocr",
        "/v1/chat/completions",
        "/v1/handshake",
        "/v1/models",
        "/v1/health",
        "/healthz",
        "/health",
        "/v1",
    )

    private val rng = SecureRandom()
    private val sessionCache = ConcurrentHashMap<String, CachedOhpSession>()
    private val clockOffsetsSec = ConcurrentHashMap<String, Double>()
    private val handshakeMutexes = ConcurrentHashMap<String, Mutex>()
    private val capabilitiesCache = ConcurrentHashMap<String, CachedCapabilities>()

    @Volatile
    internal var monoTimeSecProvider: () -> Double = { System.nanoTime() / 1_000_000_000.0 }

    @Volatile
    internal var wallTimeSecProvider: () -> Double = { System.currentTimeMillis() / 1_000.0 }

    internal val defaultHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun noRedirectClient(client: OkHttpClient): OkHttpClient =
        if (client.followRedirects || client.followSslRedirects) {
            client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        } else {
            client
        }

    const val MAX_RAW_UPLOAD_BYTES: Int = 15 * 1024 * 1024
    const val MAX_DIRECT_PDF_BATCH_BYTES: Long = 9_961_472L // 9.5 MiB
    const val MAX_PAGES_PER_PDF_BATCH: Int = 10

    private val autoIndexMutex = Mutex()

    fun clearSessionCache() {
        sessionCache.clear()
        clockOffsetsSec.clear()
        capabilitiesCache.clear()
        handshakeMutexes.clear()
        monoTimeSecProvider = { System.nanoTime() / 1_000_000_000.0 }
        wallTimeSecProvider = { System.currentTimeMillis() / 1_000.0 }
    }

    fun parseOcrEndpoint(hostOrUrl: String, port: Int = DEFAULT_OCR_PORT): ParsedOcrEndpoint {
        val fallbackPort = if (port == 0) DEFAULT_OCR_PORT else port
        if (fallbackPort !in 1..65535) throw IllegalArgumentException("服务地址无效")

        var raw = hostOrUrl.trim()
        if (raw.isEmpty()) {
            return ParsedOcrEndpoint(host = "", port = fallbackPort, scheme = "http", baseUrl = "")
        }

        var hasExplicitScheme = "://" in raw
        val lower = raw.lowercase()
        when {
            lower.startsWith("ocrhub://") -> {
                raw = "http://" + raw.substring("ocrhub://".length)
                hasExplicitScheme = true
            }
            lower.startsWith("ocrhubs://") -> {
                raw = "https://" + raw.substring("ocrhubs://".length)
                hasExplicitScheme = true
            }
            !hasExplicitScheme -> {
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

        val scheme = (uri.scheme ?: "").lowercase()
        val rawHost = (uri.host ?: "").trim().trimStart('[').trimEnd(']')
        if (scheme !in setOf("http", "https") || rawHost.isEmpty() || rawHost.length > 253 ||
            rawHost.startsWith(".") || ".." in rawHost || !HOST_SAFE_REGEX.matches(rawHost)
        ) {
            throw IllegalArgumentException("服务地址无效")
        }

        val effPort = when {
            uri.port > 0 -> {
                if (uri.port !in 1..65535) throw IllegalArgumentException("服务地址无效")
                uri.port
            }
            hasExplicitScheme && scheme == "https" && port == 0 -> 443
            else -> fallbackPort
        }

        var path = (uri.rawPath ?: "").replace(Regex("/+"), "/").trimEnd('/')
        val pathLower = path.lowercase()
        for (suffix in KNOWN_SUFFIXES) {
            if (pathLower.endsWith(suffix)) {
                path = path.substring(0, path.length - suffix.length).trimEnd('/')
                break
            }
        }

        val netlocHost = if (":" in rawHost) "[$rawHost]" else rawHost
        val netloc = if ((scheme == "http" && effPort == 80 && hasExplicitScheme && uri.port <= 0) ||
            (scheme == "https" && effPort == 443 && uri.port <= 0)
        ) {
            netlocHost
        } else {
            "$netlocHost:$effPort"
        }

        val baseUrl = "$scheme://$netloc$path".trimEnd('/')
        return ParsedOcrEndpoint(host = rawHost.lowercase(), port = effPort, scheme = scheme, baseUrl = baseUrl)
    }

    private fun hmacSha256Hex(key: ByteArray, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val bytes = mac.doFinal(message.toByteArray(Charsets.UTF_8))
        val digits = "0123456789abcdef"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = digits[v ushr 4]
            out[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(out)
    }

    private fun randomHex(byteCount: Int): String {
        val raw = ByteArray(byteCount).also(rng::nextBytes)
        return raw.joinToString("") { "%02x".format(it) }
    }

    fun computeHandshakeProof(ts: Long, clientNonce: String, clientName: String = CLIENT_ID): String =
        hmacSha256Hex(OHP_PROTOCOL_KEY, "$OHP_VERSION|handshake|$ts|$clientNonce|$clientName")

    fun deriveSessionKey(clientNonce: String, serverNonce: String): String =
        hmacSha256Hex(OHP_PROTOCOL_KEY, "$OHP_VERSION|session|$clientNonce|$serverNonce")

    fun buildHmacHeaders(
        sessionKey: String,
        method: String,
        pathWithQuery: String,
        body: ByteArray,
        ticket: String = "",
        timestamp: Long? = null,
        nonce: String? = null,
    ): Map<String, String> {
        val cleanKey = sessionKey.trim()
        if (cleanKey.isEmpty()) return emptyMap()
        val ts = (timestamp ?: (System.currentTimeMillis() / 1000L)).toString()
        val nc = nonce?.trim()?.ifEmpty { null } ?: randomHex(12)
        val normPath = if (pathWithQuery.startsWith("/")) pathWithQuery else "/$pathWithQuery"
        val bodyHash = sha256Hex(body)
        val canonical = "$ts\n$nc\n${method.uppercase()}\n$normPath\n$bodyHash"
        val sig = hmacSha256Hex(cleanKey.toByteArray(Charsets.UTF_8), canonical)
        val headers = LinkedHashMap<String, String>()
        headers["X-OCR-Timestamp"] = ts
        headers["X-OCR-Nonce"] = nc
        headers["X-OCR-Signature"] = sig
        if (ticket.isNotBlank()) headers["X-OCR-Ticket"] = ticket
        return headers
    }

    private class HttpStatusException(val code: Int, val detail: String = "") :
        IOException(if (detail.isNotBlank()) detail else "HTTP $code")

    internal class ResponseTooLargeException : IOException("响应体积超出上限")

    internal fun computeRefreshMarginSec(expiresInSec: Double): Double =
        minOf(MAX_TICKET_REFRESH_MARGIN_SEC, maxOf(5.0, expiresInSec.coerceAtLeast(10.0) * 0.2))

    internal fun isSessionFresh(st: CachedOhpSession?, failedTicket: String? = null): Boolean {
        if (st == null) return false
        if (failedTicket != null && st.ticket == failedTicket) return false
        val nowMono = monoTimeSecProvider()
        val nowWall = wallTimeSecProvider() + st.clockOffsetSec
        return (st.expiresAtMonoSec - nowMono) > st.refreshMarginSec &&
            (st.expiresAtWallSec - nowWall) > st.refreshMarginSec
    }

    internal fun normalizeRequestPath(pathWithQuery: String): String {
        var clean = pathWithQuery.substringBefore('#').trim().ifEmpty { "/" }
        if (!clean.startsWith("/")) clean = "/$clean"
        val qIdx = clean.indexOf('?')
        if (qIdx >= 0) {
            val pathPart = clean.substring(0, qIdx).ifEmpty { "/" }
            val queryPart = clean.substring(qIdx + 1)
            clean = if (queryPart.isNotEmpty()) "$pathPart?$queryPart" else pathPart
        }
        return clean.replace(" ", "%20")
    }

    internal fun parseErrorDetail(rawBytes: ByteArray): String {
        if (rawBytes.isEmpty()) return ""
        return try {
            val obj = RunNoteJson.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)) as? JsonObject ?: return ""
            val detail = obj["detail"] ?: return ""
            val formatted = when (detail) {
                is JsonArray -> {
                    val parts = ArrayList<String>(detail.size)
                    for (item in detail) {
                        when (item) {
                            is JsonObject -> {
                                val msg = (item["msg"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                                val loc = (item["loc"] as? JsonArray)
                                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                                    ?.joinToString(".")
                                    .orEmpty()
                                when {
                                    loc.isNotEmpty() && msg.isNotEmpty() -> parts.add("$loc: $msg")
                                    msg.isNotEmpty() -> parts.add(msg)
                                    else -> parts.add(item.toString())
                                }
                            }
                            is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
                            else -> parts.add(item.toString())
                        }
                    }
                    parts.joinToString("; ")
                }
                is JsonPrimitive -> detail.contentOrNull?.trim().orEmpty()
                else -> detail.toString()
            }
            redactBuiltinOcr(formatted).trim()
        } catch (_: Exception) {
            ""
        }
    }

    private const val MIN_VALID_SERVER_TIME_SEC: Double = 1_577_836_800.0 // 2020-01-01T00:00:00Z
    private const val MAX_VALID_SERVER_TIME_SEC: Double = 4_102_444_800.0 // 2100-01-01T00:00:00Z
    private const val MAX_CLOCK_OFFSET_ABS_SEC: Double = 86_400.0

    private fun isPlausibleServerTime(ts: Double?): Boolean =
        ts != null && ts.isFinite() && ts in MIN_VALID_SERVER_TIME_SEC..MAX_VALID_SERVER_TIME_SEC

    private fun extractServerTimeSec(bodyBytes: ByteArray, resp: okhttp3.Response): Double? {
        if (bodyBytes.isNotEmpty()) {
            val fromBody = runCatching {
                val obj = RunNoteJson.parseToJsonElement(bodyBytes.toString(Charsets.UTF_8)) as? JsonObject
                (obj?.get("server_time") as? JsonPrimitive)?.doubleOrNull
            }.getOrNull()
            if (isPlausibleServerTime(fromBody)) {
                return fromBody
            }
        }
        val fromHdr = resp.header("X-OCR-Server-Time")?.trim()?.toDoubleOrNull()
        return fromHdr?.takeIf(::isPlausibleServerTime)
    }

    private suspend fun okhttp3.Call.executeCancellable(): okhttp3.Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { cancel() }
            }
            enqueue(object : okhttp3.Callback {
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

    private fun readUpToCap(resp: okhttp3.Response, capBytes: Int): ByteArray {
        val body = resp.body ?: return ByteArray(0)
        body.byteStream().use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (total < capBytes) {
                val n = input.read(buf, 0, minOf(buf.size, capBytes - total))
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
            return out.toByteArray()
        }
    }

    internal fun readStreamWithLimit(input: java.io.InputStream?, maxBytes: Int, declaredLength: Long = -1L): ByteArray {
        if (declaredLength > maxBytes.toLong()) {
            throw ResponseTooLargeException()
        }
        if (input == null) return ByteArray(0)
        input.use { ins ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            var total = 0L
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                if (n == 0) continue
                total += n.toLong()
                if (total > maxBytes.toLong()) {
                    throw ResponseTooLargeException()
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun readBoundedWithLimit(resp: okhttp3.Response, maxBytes: Int): ByteArray {
        val body = resp.body ?: return ByteArray(0)
        return readStreamWithLimit(body.byteStream(), maxBytes, body.contentLength())
    }

    private suspend fun performHandshake(
        client: OkHttpClient,
        baseUrl: String,
        clockOffsetOverride: Double? = null,
        allowSkewRetry: Boolean = true,
    ): CachedOhpSession {
        val effClockOffset = clockOffsetOverride ?: (clockOffsetsSec[baseUrl] ?: 0.0)
        val clientNonce = randomHex(16)
        val ts = (wallTimeSecProvider() + effClockOffset).toLong()
        val proof = computeHandshakeProof(ts, clientNonce, CLIENT_ID)
        val payload = """{"client_nonce":"$clientNonce","ts":$ts,"client":"$CLIENT_ID"}"""
        val req = Request.Builder()
            .url("$baseUrl/v1/handshake")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("X-OCR-Proof", proof)
            .build()

        client.newCall(req).executeCancellable().use { resp ->
            if (resp.code in 300..399) {
                throw HttpStatusException(resp.code)
            }
            if (!resp.isSuccessful) {
                val errBytes = readUpToCap(resp, 16_384)
                if ((resp.code == 409 || resp.code == 401) && allowSkewRetry) {
                    val srvTime = extractServerTimeSec(errBytes, resp)
                    if (srvTime != null) {
                        val adjusted = srvTime - wallTimeSecProvider()
                        clockOffsetsSec[baseUrl] = adjusted
                        return performHandshake(
                            client = client,
                            baseUrl = baseUrl,
                            clockOffsetOverride = adjusted,
                            allowSkewRetry = false,
                        )
                    }
                }
                throw HttpStatusException(resp.code, parseErrorDetail(errBytes))
            }
            val bodyBytes = readBoundedWithLimit(resp, MAX_RESPONSE_BYTES)
            val obj = try {
                RunNoteJson.parseToJsonElement(bodyBytes.toString(Charsets.UTF_8)) as? JsonObject
                    ?: throw HttpStatusException(502)
            } catch (e: HttpStatusException) {
                throw e
            } catch (_: Exception) {
                throw HttpStatusException(502)
            }

            val ticket = obj["ticket"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val serverNonce = obj["server_nonce"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val expiresInSec = (obj["expires_in"]?.jsonPrimitive?.doubleOrNull ?: 600.0).coerceAtLeast(10.0)
            val srvTime = extractServerTimeSec(bodyBytes, resp)
            if (ticket.isEmpty() || serverNonce.isEmpty()) {
                throw HttpStatusException(401)
            }
            val nowWall = wallTimeSecProvider()
            val nowMono = monoTimeSecProvider()
            val effOffset = if (srvTime != null) srvTime - nowWall else effClockOffset
            val srvWall = srvTime ?: (nowWall + effOffset)
            val marginSec = computeRefreshMarginSec(expiresInSec)
            val session = CachedOhpSession(
                ticket = ticket,
                sessionKey = deriveSessionKey(clientNonce, serverNonce),
                expiresAtMonoSec = nowMono + expiresInSec,
                expiresAtWallSec = srvWall + expiresInSec,
                refreshMarginSec = marginSec,
                clockOffsetSec = effOffset,
            )
            clockOffsetsSec[baseUrl] = effOffset
            sessionCache[baseUrl] = session
            return session
        }
    }

    private suspend fun ensureSession(
        client: OkHttpClient,
        baseUrl: String,
        failedTicket: String? = null,
        forceRefresh: Boolean = false,
    ): CachedOhpSession {
        if (!forceRefresh) {
            val cached = sessionCache[baseUrl]
            if (isSessionFresh(cached, failedTicket)) {
                return cached!!
            }
        }
        val mutex = handshakeMutexes.computeIfAbsent(baseUrl) { Mutex() }
        return mutex.withLock {
            if (!forceRefresh) {
                val cached = sessionCache[baseUrl]
                if (isSessionFresh(cached, failedTicket)) {
                    return@withLock cached!!
                }
            }
            withContext(Dispatchers.IO) {
                performHandshake(noRedirectClient(client), baseUrl)
            }
        }
    }

    private suspend fun executeOhpRequest(
        client: OkHttpClient,
        baseUrl: String,
        pathWithQuery: String,
        method: String,
        body: ByteArray = ByteArray(0),
        extraHeaders: Map<String, String> = emptyMap(),
        forceHandshake: Boolean = false,
    ): Pair<ByteArray, String> {
        val safeClient = noRedirectClient(client)
        val cleanPath = normalizeRequestPath(pathWithQuery)
        val fullUrl = "$baseUrl$cleanPath"
        val upper = method.uppercase()
        val effBody = if (upper == "GET" || upper == "HEAD") ByteArray(0) else body
        var didRetryAuth = false
        var didRetry429 = false
        var needForceHandshake = forceHandshake
        var failedTicket: String? = null
        while (true) {
            val session = ensureSession(
                client = safeClient,
                baseUrl = baseUrl,
                failedTicket = failedTicket,
                forceRefresh = needForceHandshake,
            )
            needForceHandshake = false
            failedTicket = null
            val usedTicket = session.ticket
            val ts = (wallTimeSecProvider() + session.clockOffsetSec).toLong()
            val hmacHeaders = buildHmacHeaders(
                sessionKey = session.sessionKey,
                method = upper,
                pathWithQuery = cleanPath,
                body = effBody,
                ticket = usedTicket,
                timestamp = ts,
            )
            val reqBuilder = Request.Builder()
                .url(fullUrl)
                .header("User-Agent", USER_AGENT)
            for ((k, v) in extraHeaders) reqBuilder.header(k, v)
            for ((k, v) in hmacHeaders) reqBuilder.header(k, v)

            if (upper == "GET" || upper == "HEAD") {
                reqBuilder.method(upper, null)
            } else {
                val mediaType = (extraHeaders["Content-Type"] ?: "application/octet-stream").toMediaType()
                reqBuilder.method(upper, effBody.toRequestBody(mediaType))
            }

            var retryAuthNow = false
            var retryWaitMs: Long? = null
            val result = safeClient.newCall(reqBuilder.build()).executeCancellable().use { resp ->
                if (resp.code in 300..399) {
                    throw HttpStatusException(resp.code)
                }
                if ((resp.code == 401 || resp.code == 409) && !didRetryAuth) {
                    val errBytes = readUpToCap(resp, 16_384)
                    val srvTime = extractServerTimeSec(errBytes, resp)
                    if (resp.code == 409 && srvTime == null) {
                        throw HttpStatusException(resp.code, parseErrorDetail(errBytes))
                    }
                    if (srvTime != null) {
                        val adjusted = srvTime - wallTimeSecProvider()
                        clockOffsetsSec[baseUrl] = adjusted
                        if (resp.code == 409) {
                            sessionCache.computeIfPresent(baseUrl) { _, cur ->
                                cur.copy(clockOffsetSec = adjusted)
                            }
                        }
                    }
                    didRetryAuth = true
                    if (resp.code == 401) {
                        failedTicket = usedTicket
                    }
                    retryAuthNow = true
                    null
                } else if (resp.code == 429 && !didRetry429) {
                    didRetry429 = true
                    val ra = resp.header("Retry-After")?.trim()?.toDoubleOrNull()
                    retryWaitMs = if (ra != null && ra > 0.0) {
                        (ra * 1000.0).toLong().coerceIn(100L, 5000L)
                    } else {
                        1500L
                    }
                    null
                } else if (!resp.isSuccessful) {
                    val errBytes = readUpToCap(resp, 16_384)
                    throw HttpStatusException(resp.code, parseErrorDetail(errBytes))
                } else {
                    val bytes = readBoundedWithLimit(resp, MAX_RESPONSE_BYTES)
                    val ct = (resp.header("Content-Type") ?: "").lowercase()
                    bytes to ct
                }
            }
            if (retryAuthNow) continue
            if (retryWaitMs != null) {
                delay(retryWaitMs!!)
                continue
            }
            if (result != null) return result
        }
    }

    private fun mapHttpError(e: HttpStatusException): Pair<String, String> = when (e.code) {
        in 300..399 -> "服务重定向已拦截" to "REDIRECT_BLOCKED"
        401 -> "服务握手失败" to "AUTH_FAILED"
        403 -> "访问被拒绝" to "FORBIDDEN"
        404 -> "识别接口不存在" to "NOT_FOUND"
        413 -> "文件体积过大" to "PAYLOAD_TOO_LARGE"
        429 -> "请求过于频繁" to "RATE_LIMITED"
        422 -> (e.detail.ifBlank { "图片格式不支持" }) to "BAD_REQUEST"
        400, 415 -> (e.detail.ifBlank { "图片格式不支持" }) to "BAD_REQUEST"
        in 500..599 -> "识别服务异常" to "SERVER_ERROR"
        else -> "识别请求失败" to "HTTP_ERROR"
    }

    private fun isOfflineMode(config: OcrConfig): Boolean =
        normalizeOcrMode(config.mode) == RelayGateManager.MODE_OFFLINE

    private fun isBuiltinModeDisabled(config: OcrConfig): Boolean =
        RelayGateManager.isOutboundBlocked(config.mode)

    suspend fun ping(
        config: OcrConfig,
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrPingResult {
        if (isOfflineMode(config)) {
            return OfflineAiEngine.pingOcr()
        }
        if (isBuiltinModeDisabled(config)) {
            return OcrPingResult(ok = false, error = "连接失败", code = "CONNECTION_ERROR")
        }
        val (epHost, epPort) = config.effectiveEndpoint()
        return ping(host = epHost, port = epPort, httpClient = httpClient)
    }

    suspend fun ping(
        host: String,
        port: Int = DEFAULT_OCR_PORT,
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrPingResult = withContext(Dispatchers.IO) {
        val ep = try {
            parseOcrEndpoint(host, port)
        } catch (_: IllegalArgumentException) {
            return@withContext OcrPingResult(ok = false, error = "服务地址无效", code = "INVALID_ENDPOINT")
        }
        if (ep.baseUrl.isEmpty()) {
            return@withContext OcrPingResult(ok = false, error = "未配置识别服务", code = "NOT_CONFIGURED")
        }
        capabilitiesCache.remove(ep.baseUrl)
        val t0 = System.nanoTime()
        try {
            val (respBytes, _) = executeOhpRequest(
                client = httpClient,
                baseUrl = ep.baseUrl,
                pathWithQuery = "/v1/models",
                method = "GET",
                extraHeaders = mapOf("Accept" to "application/json"),
                forceHandshake = true,
            )
            parseCapabilitiesFromModelsJson(respBytes)?.let { caps ->
                val ttl = if (caps.isNotEmpty()) CAPABILITIES_TTL_MS else EMPTY_CAPABILITIES_TTL_MS
                capabilitiesCache[ep.baseUrl] = CachedCapabilities(
                    caps = caps,
                    expiresAtMs = System.currentTimeMillis() + ttl,
                )
            }
            val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            OcrPingResult(ok = true, latencyMs = ms, statusText = "已连通 ${ms}ms")
        } catch (e: HttpStatusException) {
            // Fallback to /health for plain non-OHP health checks if /v1/handshake returned 404
            if (e.code == 404) {
                try {
                    val req = Request.Builder().url("${ep.baseUrl}/health").get().header("User-Agent", USER_AGENT).build()
                    noRedirectClient(httpClient).newCall(req).executeCancellable().use { resp ->
                        if (resp.isSuccessful) {
                            val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                            return@withContext OcrPingResult(ok = true, latencyMs = ms, statusText = "已连通 ${ms}ms")
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                }
            }
            val (msg, code) = mapHttpError(e)
            DiagLogger.record("OCR-PING-$code", msg, ep.baseUrl)
            OcrPingResult(ok = false, error = msg, code = code)
        } catch (_: ResponseTooLargeException) {
            DiagLogger.record("OCR-PING-TOO-LARGE", "响应体积超出上限", ep.baseUrl)
            OcrPingResult(ok = false, error = "响应体积超出上限", code = "RESPONSE_TOO_LARGE")
        } catch (_: SocketTimeoutException) {
            DiagLogger.record("OCR-PING-TIMEOUT", "连接超时", ep.baseUrl)
            OcrPingResult(ok = false, error = "连接超时", code = "TIMEOUT")
        } catch (e: IOException) {
            DiagLogger.recordError("OCR-PING-IO", "无法连接识别服务: ${ep.baseUrl}", e)
            OcrPingResult(ok = false, error = "无法连接识别服务", code = "CONNECTION_ERROR")
        }
    }

    private fun parseCapabilitiesFromModelsJson(respBytes: ByteArray): Set<String>? {
        return try {
            val obj = RunNoteJson.parseToJsonElement(respBytes.toString(Charsets.UTF_8)) as? JsonObject
                ?: return null
            val arr = obj["capabilities"] as? JsonArray ?: return emptySet()
            arr.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.toSet()
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchCapabilities(
        config: OcrConfig,
        httpClient: OkHttpClient = defaultHttpClient,
    ): Set<String> = withContext(Dispatchers.IO) {
        if (isBuiltinModeDisabled(config)) return@withContext emptySet()
        val (epHost, epPort) = config.effectiveEndpoint()
        val ep = runCatching { parseOcrEndpoint(epHost, epPort) }.getOrNull() ?: return@withContext emptySet()
        if (ep.baseUrl.isEmpty()) return@withContext emptySet()
        val nowMs = System.currentTimeMillis()
        capabilitiesCache[ep.baseUrl]?.let { cached ->
            if (nowMs < cached.expiresAtMs) return@withContext cached.caps
        }
        return@withContext try {
            val (respBytes, _) = executeOhpRequest(
                client = httpClient,
                baseUrl = ep.baseUrl,
                pathWithQuery = "/v1/models",
                method = "GET",
                extraHeaders = mapOf("Accept" to "application/json"),
            )
            val caps = parseCapabilitiesFromModelsJson(respBytes).orEmpty()
            val ttl = if (caps.isNotEmpty()) CAPABILITIES_TTL_MS else EMPTY_CAPABILITIES_TTL_MS
            capabilitiesCache[ep.baseUrl] = CachedCapabilities(caps = caps, expiresAtMs = nowMs + ttl)
            caps
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptySet()
        }
    }

    internal fun buildZonesQueryPath(
        format: String = "json",
        includeMarkdown: Boolean = true,
        pagesSpec: String? = null,
        pageMapSpec: String? = null,
        zMain: NormalizedRect? = null,
        zHeader: NormalizedRect? = null,
        zFooter: NormalizedRect? = null,
        mirrorEven: Boolean = false,
    ): String {
        val cleanFmt = format.trim().lowercase().takeIf { it in setOf("text", "json", "markdown") } ?: "json"
        val params = ArrayList<String>(8)
        params.add("format=$cleanFmt")
        if (includeMarkdown) params.add("include_markdown=1")
        if (!pagesSpec.isNullOrBlank()) params.add("pages=${pagesSpec.trim()}")
        if (!pageMapSpec.isNullOrBlank()) params.add("page_map=${pageMapSpec.trim()}")
        if (zMain != null) params.add("z_main=${zMain.toWireParam()}")
        if (zHeader != null) params.add("z_header=${zHeader.toWireParam()}")
        if (zFooter != null) params.add("z_footer=${zFooter.toWireParam()}")
        params.add("mirror=${if (mirrorEven) "1" else "0"}")
        return "/v1/ocr?" + params.joinToString("&")
    }

    internal fun parseZonesJsonBatch(
        decoded: String,
        batchPages: List<Int>,
    ): List<PageZonePiece> = OcrImagePreprocess.parseZonesJsonBatch(decoded, batchPages)

    /**
     * Uploads raw PDF bytes (<= 9.5 MiB) to an ocr-hub v0.6.0 endpoint in <= 10-page batches,
     * preserving native PDF vector text layers and cross-batch stitching.
     */
    suspend fun recognizePdfBytesZones(
        pdfBytes: ByteArray,
        totalPages: Int,
        zones: PdfZonesConfig,
        config: OcrConfig,
        onProgress: ((Int, Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
        httpClient: OkHttpClient = defaultHttpClient,
    ): MultiZoneRecognizeResult = withContext(Dispatchers.IO) {
        if (isBuiltinModeDisabled(config)) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "连接失败", code = "CONNECTION_ERROR")
        }
        val (epHost, epPort) = config.effectiveEndpoint()
        val ep = try {
            parseOcrEndpoint(epHost, epPort)
        } catch (_: IllegalArgumentException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "服务地址无效", code = "INVALID_ENDPOINT")
        }
        if (ep.baseUrl.isEmpty()) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "未配置识别服务", code = "NOT_CONFIGURED")
        }
        if (pdfBytes.isEmpty()) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "文件为空", code = "INVALID_IMAGE")
        }
        if (pdfBytes.size > MAX_RAW_UPLOAD_BYTES) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "文件体积过大", code = "PAYLOAD_TOO_LARGE")
        }
        if (zones.activeZoneCount == 0) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "请至少启用一个识别区域", code = "NO_ZONES")
        }

        val selectedPages = try {
            DocumentCropEngine.parsePageSelection(zones.pageRangeSpec, totalPages)
        } catch (e: IllegalArgumentException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = e.message ?: "页码范围无效", code = "BAD_PAGES")
        }

        val batches = selectedPages.chunked(MAX_PAGES_PER_PDF_BATCH)
        val pieces = ArrayList<PageZonePiece>()
        var doneCount = 0
        onProgress?.invoke(0, selectedPages.size)

        try {
            for (batch in batches) {
                currentCoroutineContext().ensureActive()
                if (isCancelled?.invoke() == true) {
                    return@withContext MultiZoneRecognizeResult(ok = false, error = "已取消", code = "CANCELLED")
                }
                val pagesSpec = DocumentCropEngine.formatCompactPageSpec(batch)
                val pathWithQuery = buildZonesQueryPath(
                    format = "json",
                    includeMarkdown = zones.main != null,
                    pagesSpec = pagesSpec,
                    pageMapSpec = null,
                    zMain = zones.main,
                    zHeader = zones.header,
                    zFooter = zones.footer,
                    mirrorEven = zones.mirrorEven,
                )
                val (respBytes, _) = executeOhpRequest(
                    client = httpClient,
                    baseUrl = ep.baseUrl,
                    pathWithQuery = pathWithQuery,
                    method = "POST",
                    body = pdfBytes,
                    extraHeaders = mapOf("Content-Type" to "application/pdf", "Accept" to "application/json"),
                )
                pieces.addAll(parseZonesJsonBatch(respBytes.toString(Charsets.UTF_8), batch))
                doneCount += batch.size
                onProgress?.invoke(doneCount, selectedPages.size)
            }
        } catch (e: HttpStatusException) {
            val (msg, code) = mapHttpError(e)
            return@withContext MultiZoneRecognizeResult(ok = false, error = msg, code = code)
        } catch (_: ResponseTooLargeException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "响应体积超出上限", code = "RESPONSE_TOO_LARGE")
        } catch (_: SocketTimeoutException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "识别服务响应超时", code = "TIMEOUT")
        } catch (_: IOException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "无法连接识别服务", code = "CONNECTION_ERROR")
        }

        DocumentCropEngine.assembleMultiZonePages(
            pieces = pieces,
            hasHeaderZone = zones.header != null,
            hasFooterZone = zones.footer != null,
        ).copy(processedPages = selectedPages.size)
    }

    /**
     * Full Android PDF Multi-Zone orchestrator:
     * 1. <= 9.5 MiB PDF + v0.6.0 server ("zones_v1"): sends lossless PDF in <= 10-page batches.
     * 2. > 9.5 MiB PDF (e.g. 100+ MB scanned book) + v0.6.0 server: renders selected pages via PdfRenderer
     *    at <= 2200px white-backed JPEG and calls v0.6.0 single-pass z_* with page_map=p.
     * 3. Legacy v0.5.0 self-hosted server: renders cropped per-zone JPEGs locally and calls standard /v1/ocr.
     */
    suspend fun recognizePdfZones(
        pdfSession: PdfPreviewSession,
        zones: PdfZonesConfig,
        config: OcrConfig,
        onProgress: ((Int, Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
        httpClient: OkHttpClient = defaultHttpClient,
    ): MultiZoneRecognizeResult = withContext(Dispatchers.IO) {
        val offline = isOfflineMode(config)
        val ep: ParsedOcrEndpoint? = if (offline) {
            null
        } else {
            if (isBuiltinModeDisabled(config)) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "连接失败", code = "CONNECTION_ERROR")
            }
            val (epHost, epPort) = config.effectiveEndpoint()
            val parsed = try {
                parseOcrEndpoint(epHost, epPort)
            } catch (_: IllegalArgumentException) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "服务地址无效", code = "INVALID_ENDPOINT")
            }
            if (parsed.baseUrl.isEmpty()) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "未配置识别服务", code = "NOT_CONFIGURED")
            }
            parsed
        }
        if (zones.activeZoneCount == 0) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "请至少启用一个识别区域", code = "NO_ZONES")
        }

        val selectedPages = try {
            DocumentCropEngine.parsePageSelection(zones.pageRangeSpec, pdfSession.pageCount)
        } catch (e: IllegalArgumentException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = e.message ?: "页码范围无效", code = "BAD_PAGES")
        }

        val caps = if (offline) emptySet() else fetchCapabilities(config, httpClient)
        val hasZonesV1 = !offline && "zones_v1" in caps

        if (hasZonesV1 && ep != null) {
            val rawBytes = pdfSession.readRawBytesIfUnder(MAX_DIRECT_PDF_BATCH_BYTES)
            if (rawBytes != null && rawBytes.isNotEmpty()) {
                return@withContext recognizePdfBytesZones(
                    pdfBytes = rawBytes,
                    totalPages = pdfSession.pageCount,
                    zones = zones,
                    config = config,
                    onProgress = onProgress,
                    isCancelled = isCancelled,
                    httpClient = httpClient,
                )
            }

            // > 9.5 MiB book on v0.6.0 server -> per-page 2200px JPEG + server single-pass z_* with page_map=p
            val pieces = ArrayList<PageZonePiece>(selectedPages.size)
            onProgress?.invoke(0, selectedPages.size)
            try {
                for ((idx, pageNum) in selectedPages.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled?.invoke() == true) {
                        return@withContext MultiZoneRecognizeResult(ok = false, error = "已取消", code = "CANCELLED")
                    }
                    val (jpegBytes, isLandscape) = pdfSession.renderPageCropJpeg(pageNum - 1, normRect = null, maxDim = 2200)
                    val pathWithQuery = buildZonesQueryPath(
                        format = "json",
                        includeMarkdown = zones.main != null,
                        pagesSpec = null,
                        pageMapSpec = "$pageNum",
                        zMain = zones.main,
                        zHeader = zones.header,
                        zFooter = zones.footer,
                        mirrorEven = zones.mirrorEven && !isLandscape,
                    )
                    val (respBytes, _) = executeOhpRequest(
                        client = httpClient,
                        baseUrl = ep.baseUrl,
                        pathWithQuery = pathWithQuery,
                        method = "POST",
                        body = jpegBytes,
                        extraHeaders = mapOf("Content-Type" to "image/jpeg", "Accept" to "application/json"),
                    )
                    pieces.addAll(parseZonesJsonBatch(respBytes.toString(Charsets.UTF_8), listOf(pageNum)))
                    onProgress?.invoke(idx + 1, selectedPages.size)
                }
            } catch (e: HttpStatusException) {
                val (msg, code) = mapHttpError(e)
                return@withContext MultiZoneRecognizeResult(ok = false, error = msg, code = code)
            } catch (_: ResponseTooLargeException) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "响应体积超出上限", code = "RESPONSE_TOO_LARGE")
            } catch (_: SocketTimeoutException) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "识别服务响应超时", code = "TIMEOUT")
            } catch (_: IOException) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "无法连接识别服务", code = "CONNECTION_ERROR")
            }

            return@withContext DocumentCropEngine.assembleMultiZonePages(
                pieces = pieces,
                hasHeaderZone = zones.header != null,
                hasFooterZone = zones.footer != null,
            ).copy(processedPages = selectedPages.size)
        }

        // Legacy v0.5.0 server fallback -> local PdfRenderer cropped JPEGs serialized 1-at-a-time
        val pieces = ArrayList<PageZonePiece>(selectedPages.size)
        onProgress?.invoke(0, selectedPages.size)
        for ((idx, pageNum) in selectedPages.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (isCancelled?.invoke() == true) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = "已取消", code = "CANCELLED")
            }
            val (_, isLandscape) = pdfSession.renderPageCropJpeg(pageNum - 1, normRect = NormalizedRect(0.4, 0.4, 0.2, 0.2), maxDim = 256)
            var mText = ""
            var mMd = ""
            var hText = ""
            var fText = ""

            if (zones.main != null) {
                val box = zones.main.forDisplayPage(pageNum, zones.mirrorEven, isLandscape)
                val (cropBytes, _) = pdfSession.renderPageCropJpeg(pageNum - 1, normRect = box, maxDim = 2200)
                val rTxt = recognizeBytes(cropBytes, mime = "image/jpeg", config = config, format = "text", httpClient = httpClient)
                if (!rTxt.ok && pieces.isEmpty()) {
                    return@withContext MultiZoneRecognizeResult(ok = false, error = rTxt.error, code = rTxt.code)
                }
                mText = rTxt.text
                if (offline) {
                    mMd = mText
                } else {
                    val rMd = recognizeBytes(cropBytes, mime = "image/jpeg", config = config, format = "markdown", httpClient = httpClient)
                    mMd = if (rMd.ok && rMd.text.isNotBlank()) rMd.text else mText
                }
            }
            if (zones.header != null) {
                val box = zones.header.forDisplayPage(pageNum, zones.mirrorEven, isLandscape)
                val (cropBytes, _) = pdfSession.renderPageCropJpeg(pageNum - 1, normRect = box, maxDim = 1800)
                val rH = recognizeBytes(cropBytes, mime = "image/jpeg", config = config, format = "text", httpClient = httpClient)
                if (rH.ok) hText = rH.text
            }
            if (zones.footer != null) {
                val box = zones.footer.forDisplayPage(pageNum, zones.mirrorEven, isLandscape)
                val (cropBytes, _) = pdfSession.renderPageCropJpeg(pageNum - 1, normRect = box, maxDim = 1800)
                val rF = recognizeBytes(cropBytes, mime = "image/jpeg", config = config, format = "text", httpClient = httpClient)
                if (rF.ok) fText = rF.text
            }
            pieces.add(
                PageZonePiece(
                    origPage = pageNum,
                    origEndPage = pageNum,
                    mainText = mText,
                    mainMarkdown = mMd,
                    headerText = hText,
                    footerText = fText,
                )
            )
            onProgress?.invoke(idx + 1, selectedPages.size)
        }

        DocumentCropEngine.assembleMultiZonePages(
            pieces = pieces,
            hasHeaderZone = zones.header != null,
            hasFooterZone = zones.footer != null,
        ).copy(processedPages = selectedPages.size)
    }

    suspend fun enqueueAutoIndex(
        imageBytes: ByteArray,
        mime: String = "image/png",
        config: OcrConfig,
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrRecognizeResult {
        if (!isOfflineMode(config) && isBuiltinModeDisabled(config)) {
            return OcrRecognizeResult(ok = false, error = "连接失败", code = "CONNECTION_ERROR")
        }
        return autoIndexMutex.withLock {
            recognizeBytes(
                imageBytes = imageBytes,
                mime = mime,
                config = config,
                format = "text",
                httpClient = httpClient,
            )
        }
    }

    suspend fun recognizeBytes(
        imageBytes: ByteArray,
        mime: String = "image/png",
        config: OcrConfig,
        format: String = "text",
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrRecognizeResult {
        if (isOfflineMode(config)) {
            if (imageBytes.isEmpty()) {
                return OcrRecognizeResult(ok = false, error = "图片数据无效", code = "INVALID_IMAGE")
            }
            if (imageBytes.size > MAX_RAW_UPLOAD_BYTES) {
                return OcrRecognizeResult(ok = false, error = "文件体积过大", code = "PAYLOAD_TOO_LARGE")
            }
            return OfflineAiEngine.recognizeBytes(
                bytes = imageBytes,
                mime = mime,
                format = format,
            )
        }
        if (isBuiltinModeDisabled(config)) {
            return OcrRecognizeResult(ok = false, error = "连接失败", code = "CONNECTION_ERROR")
        }
        val (epHost, epPort) = config.effectiveEndpoint()
        return recognizeBytes(
            imageBytes = imageBytes,
            mime = mime,
            host = epHost,
            port = epPort,
            format = format,
            httpClient = httpClient,
        )
    }

    suspend fun recognizeBytes(
        imageBytes: ByteArray,
        mime: String = "image/png",
        host: String,
        port: Int = DEFAULT_OCR_PORT,
        format: String = "text",
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrRecognizeResult = withContext(Dispatchers.IO) {
        val ep = try {
            parseOcrEndpoint(host, port)
        } catch (_: IllegalArgumentException) {
            return@withContext OcrRecognizeResult(ok = false, error = "服务地址无效", code = "INVALID_ENDPOINT")
        }
        if (ep.baseUrl.isEmpty()) {
            return@withContext OcrRecognizeResult(ok = false, error = "未配置识别服务", code = "NOT_CONFIGURED")
        }
        if (imageBytes.isEmpty()) {
            return@withContext OcrRecognizeResult(ok = false, error = "图片数据无效", code = "INVALID_IMAGE")
        }
        if (imageBytes.size > MAX_RAW_UPLOAD_BYTES) {
            return@withContext OcrRecognizeResult(ok = false, error = "文件体积过大", code = "PAYLOAD_TOO_LARGE")
        }
        val normalizedFmt = if (format.trim().equals("table", ignoreCase = true)) "markdown" else format.trim().lowercase()
        val cleanFmt = normalizedFmt.takeIf { it in setOf("text", "json", "markdown") } ?: "text"
        val pathWithQuery = "/v1/ocr?format=$cleanFmt"
        val origCt = mime.trim().ifEmpty { "application/octet-stream" }
        val (uploadBytes, ct) = preprocessImageForOcr(imageBytes, origCt)
        if (uploadBytes.size > MAX_RAW_UPLOAD_BYTES) {
            return@withContext OcrRecognizeResult(ok = false, error = "文件体积过大", code = "PAYLOAD_TOO_LARGE")
        }
        val accept = if (cleanFmt == "json") "application/json" else "text/plain"

        val t0 = System.nanoTime()
        try {
            val (respBytes, respCt) = executeOhpRequest(
                client = httpClient,
                baseUrl = ep.baseUrl,
                pathWithQuery = pathWithQuery,
                method = "POST",
                body = uploadBytes,
                extraHeaders = mapOf("Content-Type" to ct, "Accept" to accept),
            )
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            val decoded = respBytes.toString(Charsets.UTF_8)
            if ("application/json" in respCt || cleanFmt == "json") {
                try {
                    val obj = RunNoteJson.parseToJsonElement(decoded) as? JsonObject
                    if (obj != null) {
                        val txt = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
                        return@withContext OcrRecognizeResult(ok = true, text = txt, elapsedMs = elapsedMs)
                    }
                } catch (_: Exception) {
                }
            }
            OcrRecognizeResult(
                ok = true,
                text = decoded.replace("\r\n", "\n").trim(),
                elapsedMs = elapsedMs,
            )
        } catch (e: HttpStatusException) {
            val (msg, code) = mapHttpError(e)
            OcrRecognizeResult(ok = false, error = msg, code = code)
        } catch (_: ResponseTooLargeException) {
            OcrRecognizeResult(ok = false, error = "响应体积超出上限", code = "RESPONSE_TOO_LARGE")
        } catch (_: SocketTimeoutException) {
            OcrRecognizeResult(ok = false, error = "识别服务响应超时", code = "TIMEOUT")
        } catch (_: IOException) {
            OcrRecognizeResult(ok = false, error = "无法连接识别服务", code = "CONNECTION_ERROR")
        }
    }

    internal fun isPdfPayload(rawBytes: ByteArray, mime: String): Boolean =
        OcrImagePreprocess.isPdfPayload(rawBytes, mime)

    internal fun isRotated90Or270(orientation: Int): Boolean =
        OcrImagePreprocess.isRotated90Or270(orientation)

    internal fun isLongScreenshotDims(width: Int, height: Int): Boolean =
        OcrImagePreprocess.isLongScreenshotDims(width, height)

    internal fun computeTargetOcrScale(orientedW: Int, orientedH: Int): Float =
        OcrImagePreprocess.computeTargetOcrScale(orientedW, orientedH)

    fun isLongScreenshot(rawBytes: ByteArray): Boolean =
        OcrImagePreprocess.isLongScreenshot(rawBytes)

    internal fun preprocessImageForOcr(rawBytes: ByteArray, mime: String): Pair<ByteArray, String> =
        OcrImagePreprocess.preprocessImageForOcr(rawBytes, mime)
}
