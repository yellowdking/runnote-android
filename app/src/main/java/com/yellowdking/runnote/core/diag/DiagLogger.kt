package com.yellowdking.runnote.core.diag

import android.os.Build
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.utcNowIso
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class DiagEvent(
    val timestamp: String,
    val code: String,
    val level: String = "ERROR",
    val message: String,
    val detail: String = "",
)

@Serializable
data class DiagExportPayload(
    val appVersion: String,
    val exportedAt: String,
    val sdkInt: Int = 0,
    val eventCount: Int,
    val events: List<DiagEvent>,
)

/**
 * Thread-safe bounded diagnostic ring buffer (max 200 events) with automatic redaction
 * of local file paths, raw IPv4/IPv6 endpoints, and auth/relay tokens.
 */
object DiagLogger {
    const val MAX_EVENTS: Int = 200

    val VALID_PREFIXES: List<String> = listOf(
        "VAULT-",
        "NOTE-",
        "DOC-",
        "VOICE-",
        "OCR-",
        "SYNC-",
        "UI-",
    )

    private val lock = ReentrantLock()
    private val buffer = ArrayDeque<DiagEvent>(MAX_EVENTS)

    private val exportJsonCodec = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    // Query/fragment secrets (#k=..., ?token=..., &ticket=..., &secret=...)
    private val URL_SECRET_PARAM_RE = Regex(
        """([#?&](?:k|s|token|ticket|key|secret|sig|signature|proof)=)[^&\s"'<>#]+""",
        RegexOption.IGNORE_CASE,
    )

    // Header / inline key-value tokens (Bearer ..., X-OCR-Ticket: ..., token=..., etc.)
    private val INLINE_TOKEN_RE = Regex(
        """(?i)\b(bearer\s+|x-(?:ocr|vhp)-(?:ticket|signature|proof|nonce)\s*[:=]\s*|(?:access_?key|session_?key|api_?key|token|ticket|secret)\s*[:=]\s*)([A-Za-z0-9._~+/=-]{4,})""",
    )

    // Windows absolute paths (e.g. C:\Users\foo\bar.rn or D:/vault/index.enc)
    private val WIN_PATH_RE = Regex(
        """\b[A-Za-z]:[\\/](?:[^\s"'<>|*?]+[\\/])*[^\s"'<>|*?]+""",
    )

    // Unix absolute file paths (2+ segments or well-known system roots, avoiding plain API routes like /v1/ocr unless file-like)
    private val UNIX_SYSTEM_PATH_RE = Regex(
        """(?<![A-Za-z0-9_:])/(?:data|storage|sdcard|mnt|Users|home|var|tmp|private|proc|sys|opt|etc)(?:/[^\s"'<>|;:,\)\]]+)+""",
    )

    private val UNIX_FILE_EXT_PATH_RE = Regex(
        """(?<![A-Za-z0-9_:/])/(?:[A-Za-z0-9._-]+/)+[A-Za-z0-9._-]+\.(?:rn|rna|rnh|rnbak|enc|json|bak|tmp|m4a|mp4|jpg|jpeg|png|gif|pdf|docx|xlsx|pptx|doc|xls|ppt|log)\b""",
        RegexOption.IGNORE_CASE,
    )

    // Raw IPv4 address with optional :port (4 octets, never matches 3-part semver like 3.5.0)
    private val IPV4_RE = Regex(
        """(?<!\d)(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?::\d{1,5})?(?!\.\d|\d)""",
    )

    // Raw IPv6 address (compressed with :: or full 8-hextet form, optionally bracketed with :port; avoids HH:MM:SS timestamps)
    private val IPV6_BRACKET_RE = Regex(
        """\[[0-9a-fA-F:]{2,45}\](?::\d{1,5})?""",
    )

    private val IPV6_BARE_RE = Regex(
        """(?<![0-9a-fA-F:])(?:(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{0,4}(?::[0-9a-fA-F]{1,4}){0,5}|::(?:[0-9a-fA-F]{1,4}:){0,6}[0-9a-fA-F]{1,4})(?![0-9a-fA-F:])""",
    )

    fun normalizeCode(rawCode: String): String {
        val cleaned = rawCode.trim().uppercase().replace(Regex("[^A-Z0-9_-]"), "-")
        if (cleaned.isEmpty()) return "UI-UNKNOWN"
        return if (VALID_PREFIXES.any { cleaned.startsWith(it) }) {
            cleaned
        } else {
            "UI-$cleaned"
        }
    }

    fun redact(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var out = raw
        out = URL_SECRET_PARAM_RE.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = INLINE_TOKEN_RE.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = IPV6_BRACKET_RE.replace(out, "[IP]")
        out = IPV4_RE.replace(out, "[IP]")
        out = IPV6_BARE_RE.replace(out, "[IP]")
        out = WIN_PATH_RE.replace(out, "[PATH]")
        out = UNIX_SYSTEM_PATH_RE.replace(out, "[PATH]")
        out = UNIX_FILE_EXT_PATH_RE.replace(out, "[PATH]")
        return out.take(512)
    }

    fun record(
        code: String,
        message: String,
        detail: String = "",
        level: String = "ERROR",
        timestamp: String = utcNowIso(),
    ) {
        val normCode = normalizeCode(code)
        val normLevel = level.trim().uppercase().ifEmpty { "ERROR" }
        val safeMessage = redact(message)
        val safeDetail = redact(detail)
        val event = DiagEvent(
            timestamp = timestamp,
            code = normCode,
            level = normLevel,
            message = safeMessage,
            detail = safeDetail,
        )
        lock.withLock {
            while (buffer.size >= MAX_EVENTS) {
                buffer.removeFirst()
            }
            buffer.addLast(event)
        }
    }

    fun recordError(
        code: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        val detail = throwable?.let { err ->
            val cls = err::class.simpleName ?: "Exception"
            val msg = err.message.orEmpty()
            if (msg.isNotBlank()) "$cls: $msg" else cls
        }.orEmpty()
        record(code = code, message = message, detail = detail, level = "ERROR")
    }

    fun snapshot(): List<DiagEvent> = lock.withLock {
        buffer.toList()
    }

    fun size(): Int = lock.withLock {
        buffer.size
    }

    fun clear(): Unit = lock.withLock {
        buffer.clear()
        Unit
    }

    fun exportJson(versionName: String): String {
        val cleanVersion = versionName.trim().ifEmpty { "3.5.0" }
        val events = snapshot().map { ev ->
            ev.copy(
                message = redact(ev.message),
                detail = redact(ev.detail),
            )
        }
        val sdk = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)
        val payload = DiagExportPayload(
            appVersion = cleanVersion,
            exportedAt = utcNowIso(),
            sdkInt = sdk,
            eventCount = events.size,
            events = events,
        )
        return runCatching {
            exportJsonCodec.encodeToString(payload)
        }.getOrElse {
            RunNoteJson.encodeToString(payload)
        }
    }
}
