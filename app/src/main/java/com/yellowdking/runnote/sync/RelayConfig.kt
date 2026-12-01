package com.yellowdking.runnote.sync

import com.yellowdking.synctool.client.SyncClient
import com.yellowdking.synctool.crypto.KeysAndAuth
import com.yellowdking.synctool.envelope.ErrorCode
import com.yellowdking.synctool.envelope.RelayProfile
import com.yellowdking.synctool.envelope.SyncError
import com.yellowdking.synctool.envelope.SyncUri
import com.yellowdking.synctool.envelope.TlsMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class RelayMode {
    BUILTIN,
    CUSTOM,
}

data class RelayPingResult(
    val ok: Boolean,
    val latencyMs: Long = 0L,
    val statusText: String = "",
    val error: String = "",
)

object RelayConfig {
    const val SYNCTOOL_APP_ID: String = "com.yellowdking.runnote"
    const val SYNCTOOL_SCHEMA: String = "runnote.note.v2"
    const val DEFAULT_DEVICE_LABEL: String = "润记 Android"

    private val BUILTIN_RELAY_DOMAIN: ByteArray =
        "runnote:builtin-relay:v1".toByteArray(StandardCharsets.UTF_8)

    private const val BUILTIN_RELAY_SEALED_HEX: String =
        "cfedaa5c6277ab54cfead09855a52b7dbcc45216bf7fdf988928a66125594e0c" +
            "bbdb79883aec9abe9efdc876452a7ddf537d06d34f5365aefa3445b08319c140" +
            "5f7755e0f2e62fbd7a5d9fc620173a8076c9a9c15d08d58bfee3a1cf98ca7852" +
            "e16314805413dd191564cadcf16d8ea9a8f7bfedf697e91ae87500cd7bce132f" +
            "7a8088ec4c2ec62290a460d24beeda6b8a7cc2bcb897c41b5178e766e8e11b89" +
            "a880d834432e5e13efdc7996eb"

    const val RELAY_DEPLOY_CMD: String =
        "# 1. 初始化并输出中继链接（将 1.2.3.4 替换为服务器公网 IP）\n" +
            "docker run --rm -e SYNCTOOL_PUBLIC_HOST=1.2.3.4 -v synctool_data:/data bbplin/synctool:latest init\n\n" +
            "# 2. 后台启动中继服务（放行 TCP 54843）\n" +
            "docker run -d --name synctool-relay --restart unless-stopped -p 54843:54843 -e SYNCTOOL_PUBLIC_HOST=1.2.3.4 -v synctool_data:/data bbplin/synctool:latest"

    private val RELAY_URI_EXTRACT_RE = Regex(
        """synctool://relay[^\s"'`<>|;]+""",
        RegexOption.IGNORE_CASE,
    )
    private val PAIR_URI_EXTRACT_RE = Regex(
        """synctool://(?:pair|oneshot)[^\s"'`<>|;]+""",
        RegexOption.IGNORE_CASE,
    )
    private val SECRET_FRAG_RE = Regex(
        """([#?&](?:k|s)=)[^&\s"'<>#]+""",
        RegexOption.IGNORE_CASE,
    )
    private const val URI_TRIM_CHARS = " \t\r\n'\"`<>.,;)]}"
    private const val PAIR_TRIM_CHARS = " \t\r\n'\"`<> "

    /**
     * Unseals the built-in official relay URI strictly in memory.
     * Returns an empty string if unsealing or validation fails.
     */
    fun unsealBuiltinRelayUri(): String {
        val sealedHex = BUILTIN_RELAY_SEALED_HEX.trim()
        if (sealedHex.isEmpty() || sealedHex.length % 2 != 0) return ""
        return try {
            val raw = hexToBytes(sealedHex)
            val keySpec = SecretKeySpec(
                SYNCTOOL_APP_ID.toByteArray(StandardCharsets.UTF_8),
                "HmacSHA256",
            )
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(keySpec)

            val stream = ByteArray(raw.size)
            var offset = 0
            var ctr = 0
            val ctrBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
            while (offset < raw.size) {
                mac.reset()
                mac.update(BUILTIN_RELAY_DOMAIN)
                ctrBuf.clear()
                ctrBuf.putInt(ctr)
                mac.update(ctrBuf.array())
                val block = mac.doFinal()
                val toCopy = minOf(block.size, raw.size - offset)
                System.arraycopy(block, 0, stream, offset, toCopy)
                offset += toCopy
                ctr++
            }

            val plain = ByteArray(raw.size) { i -> (raw[i].toInt() xor stream[i].toInt()).toByte() }
            val uri = String(plain, StandardCharsets.UTF_8).trim()
            plain.fill(0)
            stream.fill(0)
            if (!uri.lowercase().startsWith("synctool://relay")) "" else uri
        } catch (_: Exception) {
            ""
        }
    }

    fun hasBuiltinRelay(): Boolean = unsealBuiltinRelayUri().isNotEmpty()

    /**
     * Extracts a clean `synctool://relay...` URI from pasted quotes, whitespace, or shell commands.
     */
    fun extractRelayUri(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val match = RELAY_URI_EXTRACT_RE.find(text) ?: return ""
        val candidate = match.value.trim { it in URI_TRIM_CHARS }
        return if (candidate.lowercase().startsWith("synctool://relay")) candidate else ""
    }

    /**
     * Extracts a clean `synctool://pair...` URI or pairing code from pasted quotes/shell text.
     */
    fun extractPairInput(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val match = PAIR_URI_EXTRACT_RE.find(text)
        if (match != null) {
            return match.value.trim { it in URI_TRIM_CHARS }
        }
        return text.trim { it in PAIR_TRIM_CHARS }
    }

    fun redactSecrets(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        return SECRET_FRAG_RE.replace(text) { m -> "${m.groupValues[1]}***" }
    }

    fun isValidRelayUri(uri: String): Boolean {
        return try {
            SyncUri.parseRelayUri(uri)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Extracts an embedded [RelayProfile] when a `synctool://pair` (or `oneshot`) URI was generated
     * with `--include-relay` (`u=...` and `#k=...`). Always zeros any OOB secret immediately.
     */
    fun extractEmbeddedRelayProfile(rawPairInput: String?): RelayProfile? {
        val clean = extractPairInput(rawPairInput)
        val lower = clean.lowercase()
        if (!lower.startsWith("synctool://")) return null
        val normalized = if (lower.startsWith("synctool://oneshot")) {
            "synctool://pair" + clean.substring("synctool://oneshot".length)
        } else {
            clean
        }
        return try {
            val offer = SyncUri.parsePairUri(normalized)
            try {
                if (offer.endpoint.isBlank() || offer.accessKey.length < 32) {
                    null
                } else {
                    val canon = KeysAndAuth.canonicalRelayOrigin(offer.endpoint)
                    val tlsMode = if (offer.spkiPins.isNotEmpty()) TlsMode.SPKI_PIN else TlsMode.SYSTEM_CA
                    RelayProfile(
                        relayId = KeysAndAuth.deriveRelayId(canon),
                        endpoint = canon,
                        accessKey = offer.accessKey,
                        tlsMode = tlsMode,
                        spkiPins = offer.spkiPins,
                        legacySpkiSha256 = offer.spkiPin,
                    )
                }
            } finally {
                offer.zeroSecrets()
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun pingRelay(relayUri: String): RelayPingResult = withContext(Dispatchers.IO) {
        val clean = relayUri.trim()
        if (clean.isEmpty()) {
            return@withContext RelayPingResult(ok = false, error = "请先配置中继")
        }
        try {
            SyncClient(
                relayUri = clean,
                appId = SYNCTOOL_APP_ID,
                deviceLabel = DEFAULT_DEVICE_LABEL,
            ).use { client ->
                val res = client.ping()
                RelayPingResult(
                    ok = true,
                    latencyMs = res.rttMs,
                    statusText = "已连通 ${res.rttMs}ms",
                )
            }
        } catch (e: SyncError) {
            RelayPingResult(ok = false, error = mapSyncError(e, "中继连接失败"))
        } catch (_: Exception) {
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    fun mapSyncError(err: Throwable?, fallback: String = "同步操作失败"): String {
        if (err is SyncError) {
            return when (err.code) {
                ErrorCode.ERR_URI_INVALID -> "配对码或链接无效（扫码模式请复制完整链接）"
                ErrorCode.ERR_SAS_MISMATCH -> "验证码不一致，请重新发起"
                ErrorCode.ERR_NOT_FOUND, ErrorCode.ERR_ROOM_BURNED -> "会话已过期或已关闭，请重试"
                ErrorCode.ERR_INVALID_STATE -> "配对与接收模式不匹配，请重试"
                ErrorCode.ERR_AUTH_FAILED -> "中继访问密钥无效"
                ErrorCode.ERR_TLS_PIN_MISMATCH, ErrorCode.ERR_TLS_CERT_INVALID -> "中继证书校验失败"
                ErrorCode.ERR_DEVICE_UNTRUSTED -> "设备未配对或已被移除"
                ErrorCode.ERR_SPOOL_DISABLED -> "中继未开启离线暂存"
                ErrorCode.ERR_OFFLINE_QUOTA_EXCEEDED -> "超出中继离线暂存配额"
                ErrorCode.ERR_CANCELLED -> "已取消"
                ErrorCode.ERR_HANDSHAKE_TIMEOUT, ErrorCode.ERR_PIPE_PEER_TIMEOUT -> "连接超时，请重试"
                ErrorCode.ERR_RELAY_UNREACHABLE -> "无法连接到中继服务"
                else -> redactSecrets(err.cleanMessage).ifBlank { fallback }
            }
        }
        return fallback
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
