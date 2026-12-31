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
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class RelayMode {
    BUILTIN,
    BUILTIN_CN,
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
    const val SYNCTOOL_PROFILE_SCHEMA: String = "runnote.profile.v1"
    const val SYNCTOOL_SPACE_SCHEMA: String = "runnote.space.v1"
    const val DEFAULT_DEVICE_LABEL: String = "润记 Android"

    private val BUILTIN_RELAY_DOMAIN: ByteArray =
        "runnote:builtin-relay:v1".toByteArray(StandardCharsets.UTF_8)

    private const val BUILTIN_RELAY_SEALED_HEX: String = ""

    const val RELAY_DEPLOY_CMD: String =
        "# 1. 初始化并输出中继链接（将 1.2.3.4 替换为服务器公网 IP）\n" +
            "docker run --rm -e SYNCTOOL_PUBLIC_HOST=1.2.3.4 -v synctool_data:/data bbplin/synctool:latest init\n\n" +
            "# 2. 后台启动中继服务（放行 TCP 54843）\n" +
            "docker run -d --name synctool-relay --restart unless-stopped -p 54843:54843 -e SYNCTOOL_PUBLIC_HOST=1.2.3.4 -e SYNCTOOL_SPOOL_EPHEMERAL_WRAP=true -v synctool_data:/data bbplin/synctool:latest"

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

    private val BUILTIN_CN_RELAY_DOMAIN: ByteArray =
        "runnote:builtin-relay-cn:v1".toByteArray(StandardCharsets.UTF_8)

    private const val BUILTIN_CN_RELAY_SEALED_HEX: String =
        "a0b3d70855f8a936e8f3f5045d81f100c56d3110c9bb284749f5e7d70e6d67a8" +
            "17689f017a429b8d3ffe94b04beb9d8aade48ab1208b831186d0c32ead4a5f36" +
            "befa298100922ba79ede42f3caa6521eb74486b12d0cc91a659efabedd2bd317" +
            "44e1ce81275be6d38de4a68cde30fee5701f71e6001004e34777dc83f02f3277" +
            "664f48f6ea7a87d003fb55c60e6f54da86314e1040153e6a91e26d9a95ae7b8c" +
            "c1224b3ce412aa472f3afe89"

    private const val CN_RELAY_PASS_SHA256: String =
        "3653351a69ff17d6cc59561cc83999e5e727b8d65a900def8baf079d3a64328a"

    private fun unsealRelayWithDomain(sealedHexRaw: String, domain: ByteArray): String {
        val sealedHex = sealedHexRaw.trim()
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
                mac.update(domain)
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

    /**
     * Unseals the built-in official relay URI strictly in memory.
     * Returns an empty string if unsealing or validation fails.
     */
    fun unsealBuiltinRelayUri(): String =
        unsealRelayWithDomain(BUILTIN_RELAY_SEALED_HEX, BUILTIN_RELAY_DOMAIN)

    fun unsealCnBuiltinRelayUri(): String =
        unsealRelayWithDomain(BUILTIN_CN_RELAY_SEALED_HEX, BUILTIN_CN_RELAY_DOMAIN)

    fun verifyCnRelayPasscode(passcode: String?): Boolean {
        val cand = passcode?.trim().orEmpty()
        if (cand.isEmpty()) return false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("runnote:cn-relay:$cand".toByteArray(StandardCharsets.UTF_8))
            val expected = hexToBytes(CN_RELAY_PASS_SHA256)
            MessageDigest.isEqual(digest, expected)
        } catch (_: Exception) {
            false
        }
    }

    fun hasBuiltinRelay(): Boolean = unsealCnBuiltinRelayUri().isNotEmpty()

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
        var out = SECRET_FRAG_RE.replace(text) { m -> "${m.groupValues[1]}***" }
        val cnUri = unsealCnBuiltinRelayUri()
        if (cnUri.isNotEmpty()) {
            val parsed = runCatching { java.net.URI(SyncUri.parseRelayUri(cnUri).endpoint) }.getOrNull()
            val cnHost = parsed?.host?.trim().orEmpty()
            val cnPort = parsed?.port ?: -1
            if (cnHost.isNotEmpty()) {
                val tokens = buildList {
                    if (cnPort > 0) {
                        add("https://$cnHost:$cnPort")
                        add("http://$cnHost:$cnPort")
                        add("https%3A%2F%2F$cnHost%3A$cnPort")
                        add("http%3A%2F%2F$cnHost%3A$cnPort")
                        add("$cnHost:$cnPort")
                        add("$cnHost%3A$cnPort")
                    }
                    add("https://$cnHost")
                    add("http://$cnHost")
                    add(cnHost)
                }
                for (tok in tokens) {
                    out = out.replace(tok, "[已隐藏]", ignoreCase = true)
                }
            }
        }
        return out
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
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SyncError) {
            RelayPingResult(ok = false, error = mapSyncError(e, "中继连接失败"))
        } catch (_: Exception) {
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    fun isCancelledError(err: Throwable?): Boolean {
        if (err == null) return false
        if (err is CancellationException || err.cause is CancellationException) return true
        if (err is SyncError && err.code == ErrorCode.ERR_CANCELLED) return true
        val cause = err.cause
        if (cause is SyncError && cause.code == ErrorCode.ERR_CANCELLED) return true
        return err.message == "已取消"
    }

    fun mapSyncError(err: Throwable?, fallback: String = "同步操作失败"): String {
        if (isCancelledError(err)) {
            return "已取消"
        }
        if ((err is IllegalStateException && err.message == "连接失败") ||
            (err?.cause is IllegalStateException && err.cause?.message == "连接失败")
        ) {
            return "连接失败"
        }
        if (err is SyncError) {
            return when (err.code) {
                ErrorCode.ERR_URI_INVALID -> "配对码或链接无效（扫码模式请复制完整链接）"
                ErrorCode.ERR_SAS_MISMATCH -> "验证码不一致，请重新发起"
                ErrorCode.ERR_NOT_FOUND, ErrorCode.ERR_ROOM_BURNED -> "会话已过期或已关闭，请重试"
                ErrorCode.ERR_ROOM_BUSY -> "当前配对码已被占用，请重新发起"
                ErrorCode.ERR_INVALID_STATE -> "配对与接收模式不匹配，请重试"
                ErrorCode.ERR_CONFLICT -> "操作冲突，请重试"
                ErrorCode.ERR_BAD_REQUEST -> "请求格式无效"
                ErrorCode.ERR_REPLAY_DETECTED -> "检测到重复请求，请重试"
                ErrorCode.ERR_MSG_REPLAY_DETECTED -> "该包裹已接收，无需重复导入"
                ErrorCode.ERR_UNAUTHORIZED_TOKEN -> "投递凭证无效或已失效"
                ErrorCode.ERR_CLOCK_SKEW -> "设备时间偏差过大，请校准系统时间"
                ErrorCode.ERR_DOWNLOAD_LIMIT_EXCEEDED -> "超出包裹下载次数限制"
                ErrorCode.ERR_CHUNK_TOO_LARGE -> "单笔数据超出中继大小限制"
                ErrorCode.ERR_RATE_LIMITED -> "请求过于频繁，请稍后再试"
                ErrorCode.ERR_AUTH_FAILED -> "中继访问密钥无效"
                ErrorCode.ERR_TLS_PIN_MISMATCH, ErrorCode.ERR_TLS_CERT_INVALID -> "中继证书校验失败"
                ErrorCode.ERR_DEVICE_UNTRUSTED -> "设备未配对或已被移除"
                ErrorCode.ERR_SPOOL_DISABLED -> "中继未开启离线暂存"
                ErrorCode.ERR_OFFLINE_QUOTA_EXCEEDED -> "超出中继离线暂存配额"
                ErrorCode.ERR_CANCELLED -> "已取消"
                ErrorCode.ERR_HANDSHAKE_TIMEOUT, ErrorCode.ERR_PIPE_PEER_TIMEOUT -> "连接超时，请重试"
                ErrorCode.ERR_RELAY_UNREACHABLE -> "无法连接到中继服务"
                ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED -> "连接协商失败，请重试"
                ErrorCode.ERR_CRYPTO_DECRYPT_FAILED -> "数据校验失败，请重发"
                ErrorCode.ERR_CRYPTO_SIGNATURE_INVALID -> "设备身份校验失败"
                ErrorCode.ERR_STREAM_TRUNCATED -> "传输意外中断，请重试"
                ErrorCode.ERR_HASH_MISMATCH -> "数据完整性校验失败，请重发"
                ErrorCode.ERR_MANIFEST_INVALID -> "包裹格式无效"
                ErrorCode.ERR_UNSUPPORTED_VERSION -> "版本不兼容，请升级双端应用"
                ErrorCode.ERR_INTERRUPTED_RESUMABLE -> "传输中断，请重试续传"
                ErrorCode.ERR_KEYSTORE_ERROR -> "本地密钥库读写失败"
                ErrorCode.ERR_STORAGE_IO -> "本地存储读写失败"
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
