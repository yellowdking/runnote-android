package com.yellowdking.runnote.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

private data class CachedOhpSession(
    val ticket: String,
    val sessionKey: String,
    val expiresAtMs: Long,
    val clockOffsetSec: Double,
)

private data class CachedCapabilities(
    val caps: Set<String>,
    val expiresAtMs: Long,
)

/**
 * Zero-key OHP-v1 OCR HTTP client matching Windows `runnote/ocr_client.py` and `SYNC_SPEC.md` Section 6.
 * Requires ONLY host (IP or domain) and port (default 18620). Caps response reads at 4 MiB.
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
    private const val TICKET_REFRESH_MARGIN_MS: Long = 60_000L
    private const val CAPABILITIES_TTL_MS: Long = 10L * 60L * 1000L // 10 min
    private const val EMPTY_CAPABILITIES_TTL_MS: Long = 2L * 60L * 1000L // 2 min
    private const val MAX_RESPONSE_BYTES: Int = 4 * 1024 * 1024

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
    private val handshakeLocks = ConcurrentHashMap<String, Any>()
    private val capabilitiesCache = ConcurrentHashMap<String, CachedCapabilities>()

    private val defaultHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    const val MAX_RAW_UPLOAD_BYTES: Int = 15 * 1024 * 1024
    const val MAX_DIRECT_PDF_BATCH_BYTES: Long = 9_961_472L // 9.5 MiB
    const val MAX_PAGES_PER_PDF_BATCH: Int = 10
    private const val MAX_OCR_UPLOAD_BYTES: Int = 8 * 1024 * 1024
    private const val MAX_STANDARD_LONG_EDGE: Int = 3840
    private const val MAX_SLICE_SHORT_EDGE: Int = 1440
    private const val MAX_SLICE_LONG_EDGE: Int = 16384
    private const val SLICE_MIN_LONG_EDGE: Int = 2560
    private const val SLICE_ASPECT_RATIO: Double = 2.8

    private val autoIndexMutex = Mutex()

    fun clearSessionCache() {
        sessionCache.clear()
        capabilitiesCache.clear()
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

    private class HttpStatusException(val code: Int) : IOException("HTTP $code")

    private fun readBoundedBytes(resp: okhttp3.Response, maxBytes: Int): ByteArray {
        val body = resp.body ?: return ByteArray(0)
        body.byteStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                val toWrite = minOf(n, maxBytes - total)
                if (toWrite > 0) {
                    out.write(buf, 0, toWrite)
                    total += toWrite
                }
                if (total >= maxBytes) break
            }
            return out.toByteArray()
        }
    }

    private fun performHandshake(
        client: OkHttpClient,
        baseUrl: String,
        clockOffsetSec: Double = 0.0,
    ): CachedOhpSession {
        val clientNonce = randomHex(16)
        val ts = (System.currentTimeMillis() / 1000.0 + clockOffsetSec).toLong()
        val proof = computeHandshakeProof(ts, clientNonce, CLIENT_ID)
        val payload = """{"client_nonce":"$clientNonce","ts":$ts,"client":"$CLIENT_ID"}"""
        val req = Request.Builder()
            .url("$baseUrl/v1/handshake")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("X-OCR-Proof", proof)
            .build()

        client.newCall(req).execute().use { resp ->
            val bodyBytes = readBoundedBytes(resp, 16_384)
            if (resp.code == 409 && clockOffsetSec == 0.0) {
                val obj = try {
                    RunNoteJson.parseToJsonElement(bodyBytes.toString(Charsets.UTF_8)) as? JsonObject
                } catch (_: Exception) {
                    null
                }
                val srvTime = obj?.get("server_time")?.jsonPrimitive?.doubleOrNull
                if (srvTime != null) {
                    val adjusted = srvTime - (System.currentTimeMillis() / 1000.0)
                    return performHandshake(client, baseUrl, clockOffsetSec = adjusted)
                }
            }
            if (!resp.isSuccessful) {
                throw HttpStatusException(resp.code)
            }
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
            val expiresInSec = obj["expires_in"]?.jsonPrimitive?.doubleOrNull ?: 600.0
            val srvTime = obj["server_time"]?.jsonPrimitive?.doubleOrNull
            if (ticket.isEmpty() || serverNonce.isEmpty()) {
                throw HttpStatusException(401)
            }
            val effOffset = if (srvTime != null) srvTime - (System.currentTimeMillis() / 1000.0) else clockOffsetSec
            val session = CachedOhpSession(
                ticket = ticket,
                sessionKey = deriveSessionKey(clientNonce, serverNonce),
                expiresAtMs = System.currentTimeMillis() + (expiresInSec.coerceAtLeast(30.0) * 1000.0).toLong(),
                clockOffsetSec = effOffset,
            )
            sessionCache[baseUrl] = session
            return session
        }
    }

    private fun getOrCreateSession(
        client: OkHttpClient,
        baseUrl: String,
        forceRefresh: Boolean,
    ): CachedOhpSession {
        val lock = handshakeLocks.computeIfAbsent(baseUrl) { Any() }
        synchronized(lock) {
            if (!forceRefresh) {
                val cached = sessionCache[baseUrl]
                if (cached != null && (cached.expiresAtMs - System.currentTimeMillis()) > TICKET_REFRESH_MARGIN_MS) {
                    return cached
                }
            }
            return performHandshake(client, baseUrl)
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
        val fullUrl = "$baseUrl$pathWithQuery"
        var didRetryAuth = false
        var didRetry429 = false
        var needForceHandshake = forceHandshake
        while (true) {
            val session = getOrCreateSession(client, baseUrl, forceRefresh = needForceHandshake)
            needForceHandshake = false
            val ts = (System.currentTimeMillis() / 1000.0 + session.clockOffsetSec).toLong()
            val hmacHeaders = buildHmacHeaders(
                sessionKey = session.sessionKey,
                method = method,
                pathWithQuery = pathWithQuery,
                body = body,
                ticket = session.ticket,
                timestamp = ts,
            )
            val reqBuilder = Request.Builder()
                .url(fullUrl)
                .header("User-Agent", USER_AGENT)
            for ((k, v) in extraHeaders) reqBuilder.header(k, v)
            for ((k, v) in hmacHeaders) reqBuilder.header(k, v)

            val upper = method.uppercase()
            if (upper == "GET" || upper == "HEAD") {
                reqBuilder.method(upper, null)
            } else {
                val mediaType = (extraHeaders["Content-Type"] ?: "application/octet-stream").toMediaType()
                reqBuilder.method(upper, body.toRequestBody(mediaType))
            }

            var retryAuthNow = false
            var retryWaitMs: Long? = null
            val result = client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 401 && !didRetryAuth) {
                    sessionCache.remove(baseUrl)
                    didRetryAuth = true
                    needForceHandshake = true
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
                    throw HttpStatusException(resp.code)
                } else {
                    val bytes = readBoundedBytes(resp, MAX_RESPONSE_BYTES)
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

    private fun mapHttpError(code: Int): Pair<String, String> = when (code) {
        401 -> "服务握手失败" to "AUTH_FAILED"
        403 -> "访问被拒绝" to "FORBIDDEN"
        404 -> "识别接口不存在" to "NOT_FOUND"
        413 -> "文件体积过大" to "PAYLOAD_TOO_LARGE"
        429 -> "请求过于频繁" to "RATE_LIMITED"
        400, 415, 422 -> "图片格式不支持" to "BAD_REQUEST"
        in 500..599 -> "识别服务异常" to "SERVER_ERROR"
        else -> "识别请求失败" to "HTTP_ERROR"
    }

    suspend fun ping(
        config: OcrConfig,
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrPingResult {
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
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                            return@withContext OcrPingResult(ok = true, latencyMs = ms, statusText = "已连通 ${ms}ms")
                        }
                    }
                } catch (_: Exception) {
                }
            }
            val (msg, code) = mapHttpError(e.code)
            OcrPingResult(ok = false, error = msg, code = code)
        } catch (_: SocketTimeoutException) {
            OcrPingResult(ok = false, error = "连接超时", code = "TIMEOUT")
        } catch (_: IOException) {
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
    ): List<PageZonePiece> {
        val firstP = batchPages.firstOrNull() ?: 1
        val lastP = batchPages.lastOrNull() ?: firstP
        val obj = runCatching { RunNoteJson.parseToJsonElement(decoded) as? JsonObject }.getOrNull()
            ?: return listOf(PageZonePiece(origPage = firstP, origEndPage = lastP, mainText = decoded.trim(), mainMarkdown = decoded.trim()))

        val topText = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
        val topMd = obj["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
        val zonesObj = obj["zones"] as? JsonObject
        if (zonesObj == null) {
            return listOf(
                PageZonePiece(
                    origPage = firstP,
                    origEndPage = lastP,
                    mainText = topText,
                    mainMarkdown = topMd.ifBlank { topText },
                )
            )
        }

        val mainObj = zonesObj["main"] as? JsonObject
        val headerObj = zonesObj["header"] as? JsonObject
        val footerObj = zonesObj["footer"] as? JsonObject

        val mainBatchTxt = mainObj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim().ifBlank { topText }
        val mainBatchMd = mainObj?.get("markdown")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim().ifBlank { topMd.ifBlank { mainBatchTxt } }
        val headerBatchTxt = headerObj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
        val footerBatchTxt = footerObj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()

        val mainPagesArr = mainObj?.get("pages") as? JsonArray
        if (mainPagesArr != null && mainPagesArr.isNotEmpty()) {
            val headerByPage = HashMap<Int, String>()
            (headerObj?.get("pages") as? JsonArray)?.forEach { el ->
                val pObj = el as? JsonObject ?: return@forEach
                val pn = pObj["page"]?.jsonPrimitive?.intOrNull ?: return@forEach
                headerByPage[pn] = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
            }
            val footerByPage = HashMap<Int, String>()
            (footerObj?.get("pages") as? JsonArray)?.forEach { el ->
                val pObj = el as? JsonObject ?: return@forEach
                val pn = pObj["page"]?.jsonPrimitive?.intOrNull ?: return@forEach
                footerByPage[pn] = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
            }
            val out = ArrayList<PageZonePiece>(mainPagesArr.size)
            for ((idx, el) in mainPagesArr.withIndex()) {
                val pObj = el as? JsonObject ?: continue
                val pNum = pObj["page"]?.jsonPrimitive?.intOrNull ?: batchPages.getOrElse(idx) { firstP + idx }
                val pTxt = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
                val pMd = pObj["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
                out.add(
                    PageZonePiece(
                        origPage = pNum,
                        origEndPage = pNum,
                        mainText = pTxt,
                        mainMarkdown = pMd.ifBlank { pTxt },
                        headerText = headerByPage[pNum] ?: if (idx == 0 && headerByPage.isEmpty()) headerBatchTxt else "",
                        footerText = footerByPage[pNum] ?: if (idx == 0 && footerByPage.isEmpty()) footerBatchTxt else "",
                    )
                )
            }
            if (out.isNotEmpty()) return out
        }

        return listOf(
            PageZonePiece(
                origPage = firstP,
                origEndPage = lastP,
                mainText = mainBatchTxt,
                mainMarkdown = mainBatchMd,
                headerText = headerBatchTxt,
                footerText = footerBatchTxt,
            )
        )
    }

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
            val (msg, code) = mapHttpError(e.code)
            return@withContext MultiZoneRecognizeResult(ok = false, error = msg, code = code)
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
        val (epHost, epPort) = config.effectiveEndpoint()
        val ep = try {
            parseOcrEndpoint(epHost, epPort)
        } catch (_: IllegalArgumentException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "服务地址无效", code = "INVALID_ENDPOINT")
        }
        if (ep.baseUrl.isEmpty()) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "未配置识别服务", code = "NOT_CONFIGURED")
        }
        if (zones.activeZoneCount == 0) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "请至少启用一个识别区域", code = "NO_ZONES")
        }

        val selectedPages = try {
            DocumentCropEngine.parsePageSelection(zones.pageRangeSpec, pdfSession.pageCount)
        } catch (e: IllegalArgumentException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = e.message ?: "页码范围无效", code = "BAD_PAGES")
        }

        val caps = fetchCapabilities(config, httpClient)
        val hasZonesV1 = "zones_v1" in caps

        if (hasZonesV1) {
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
                val (msg, code) = mapHttpError(e.code)
                return@withContext MultiZoneRecognizeResult(ok = false, error = msg, code = code)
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
                val rMd = recognizeBytes(cropBytes, mime = "image/jpeg", config = config, format = "markdown", httpClient = httpClient)
                mMd = if (rMd.ok && rMd.text.isNotBlank()) rMd.text else mText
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
    ): OcrRecognizeResult = autoIndexMutex.withLock {
        recognizeBytes(
            imageBytes = imageBytes,
            mime = mime,
            config = config,
            format = "text",
            httpClient = httpClient,
        )
    }

    suspend fun recognizeBytes(
        imageBytes: ByteArray,
        mime: String = "image/png",
        config: OcrConfig,
        format: String = "text",
        httpClient: OkHttpClient = defaultHttpClient,
    ): OcrRecognizeResult {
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
        val cleanFmt = format.trim().lowercase().takeIf { it in setOf("text", "json", "markdown") } ?: "text"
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
            val (msg, code) = mapHttpError(e.code)
            OcrRecognizeResult(ok = false, error = msg, code = code)
        } catch (_: SocketTimeoutException) {
            OcrRecognizeResult(ok = false, error = "识别服务响应超时", code = "TIMEOUT")
        } catch (_: IOException) {
            OcrRecognizeResult(ok = false, error = "无法连接识别服务", code = "CONNECTION_ERROR")
        }
    }

    internal fun isPdfPayload(rawBytes: ByteArray, mime: String): Boolean {
        if (mime.trim().equals("application/pdf", ignoreCase = true)) return true
        return rawBytes.size >= 5 &&
            rawBytes[0] == '%'.code.toByte() &&
            rawBytes[1] == 'P'.code.toByte() &&
            rawBytes[2] == 'D'.code.toByte() &&
            rawBytes[3] == 'F'.code.toByte() &&
            rawBytes[4] == '-'.code.toByte()
    }

    internal fun isRotated90Or270(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE

    internal fun isLongScreenshotDims(width: Int, height: Int): Boolean {
        val longSide = max(width, height)
        val shortSide = minOf(width, height)
        return shortSide > 0 &&
            longSide > SLICE_MIN_LONG_EDGE &&
            longSide.toDouble() / shortSide.toDouble() >= SLICE_ASPECT_RATIO
    }

    internal fun computeTargetOcrScale(orientedW: Int, orientedH: Int): Float {
        val longSide = max(orientedW, orientedH)
        val shortSide = minOf(orientedW, orientedH)
        if (longSide <= 0 || shortSide <= 0) return 1f
        return if (isLongScreenshotDims(orientedW, orientedH)) {
            minOf(
                1f,
                MAX_SLICE_SHORT_EDGE.toFloat() / shortSide.toFloat(),
                MAX_SLICE_LONG_EDGE.toFloat() / longSide.toFloat(),
            )
        } else {
            minOf(1f, MAX_STANDARD_LONG_EDGE.toFloat() / longSide.toFloat())
        }
    }

    fun isLongScreenshot(rawBytes: ByteArray): Boolean {
        if (rawBytes.isEmpty() || isPdfPayload(rawBytes, "")) return false
        return try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val orientedW = if (isRotated90Or270(orientation)) boundsOpts.outHeight else boundsOpts.outWidth
            val orientedH = if (isRotated90Or270(orientation)) boundsOpts.outWidth else boundsOpts.outHeight
            isLongScreenshotDims(orientedW, orientedH)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Passes PDFs straight through, corrects EXIF orientation, applies aspect-ratio-aware scaling
     * (standard <= 3840px long edge; ultra-long screenshots shortEdge <= 1440px & longEdge <= 16384px),
     * and compresses within 8 MiB. Gracefully falls back to original bytes in JVM unit tests.
     */
    internal fun preprocessImageForOcr(rawBytes: ByteArray, mime: String): Pair<ByteArray, String> {
        if (isPdfPayload(rawBytes, mime)) {
            return rawBytes to "application/pdf"
        }
        return try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) {
                return rawBytes to mime
            }

            val rotated = isRotated90Or270(orientation)
            val orientedW = if (rotated) srcH else srcW
            val orientedH = if (rotated) srcW else srcH
            val targetScale = computeTargetOcrScale(orientedW, orientedH)

            val needsOrient = orientation != ExifInterface.ORIENTATION_NORMAL &&
                orientation != ExifInterface.ORIENTATION_UNDEFINED
            if (!needsOrient && targetScale >= 0.9999f && rawBytes.size <= MAX_OCR_UPLOAD_BYTES) {
                return rawBytes to mime
            }

            val orientedLong = max(orientedW, orientedH)
            val targetLong = max(1, (orientedLong * targetScale).toInt())
            var inSample = 1
            while (orientedLong / (inSample * 2) >= targetLong) {
                inSample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = inSample }
            var bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: return rawBytes to mime

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }
            val bmpOrientedW = if (rotated) bmp.height else bmp.width
            val bmpOrientedH = if (rotated) bmp.width else bmp.height
            val postDecodeScale = computeTargetOcrScale(bmpOrientedW, bmpOrientedH)
            if (postDecodeScale < 0.9999f) {
                matrix.postScale(postDecodeScale, postDecodeScale)
            }
            if (!matrix.isIdentity) {
                val transformed = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                if (transformed !== bmp) {
                    bmp.recycle()
                    bmp = transformed
                }
            }

            val out = ByteArrayOutputStream()
            val isPng = mime.contains("png", ignoreCase = true) && bmp.hasAlpha()
            if (isPng) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (out.size() <= MAX_OCR_UPLOAD_BYTES) {
                    bmp.recycle()
                    return out.toByteArray() to "image/png"
                }
                out.reset()
            }
            var quality = 90
            while (quality >= 50) {
                out.reset()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= MAX_OCR_UPLOAD_BYTES) break
                quality -= 10
            }
            bmp.recycle()
            val finalBytes = out.toByteArray()
            if (finalBytes.isNotEmpty()) finalBytes to "image/jpeg" else rawBytes to mime
        } catch (_: Throwable) {
            rawBytes to mime
        }
    }
}
