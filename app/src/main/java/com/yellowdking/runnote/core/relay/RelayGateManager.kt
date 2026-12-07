package com.yellowdking.runnote.core.relay

import android.os.SystemClock
import com.yellowdking.runnote.sync.RelayConfig

/**
 * Deterministic multi-tap detector (default: 7 taps within 2500ms inter-tap window)
 * with injectable [nowMs] clock for unit testing.
 */
class SevenTapDetector(
    val windowMs: Long = 2500L,
    val threshold: Int = 7,
) {
    private var tapCount: Int = 0
    private var lastTapMs: Long = 0L
    private var hasPriorTap: Boolean = false

    @Synchronized
    fun registerTap(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        val withinWindow = hasPriorTap && nowMs >= lastTapMs && (nowMs - lastTapMs) <= windowMs
        tapCount = if (withinWindow) tapCount + 1 else 1
        lastTapMs = nowMs
        hasPriorTap = true
        if (tapCount >= threshold) {
            reset()
            return true
        }
        return false
    }

    @Synchronized
    fun currentCount(): Int = tapCount

    @Synchronized
    fun reset() {
        tapCount = 0
        lastTapMs = 0L
        hasPriorTap = false
    }
}

/**
 * Unified mode & gate helper across ("ocr", "sync", "voice") services.
 */
object RelayGateManager {
    const val MODE_OFFLINE: String = "offline"
    const val MODE_BUILTIN: String = "builtin"
    const val MODE_BUILTIN_CN: String = "builtin_cn"
    const val MODE_CUSTOM: String = "custom"

    val SERVICES: Set<String> = setOf("ocr", "sync", "voice")
    val VALID_MODES: Set<String> = setOf(MODE_OFFLINE, MODE_BUILTIN, MODE_BUILTIN_CN, MODE_CUSTOM)

    fun normalizeService(service: String?): String {
        val clean = service?.trim()?.lowercase().orEmpty()
        return if (clean in SERVICES) clean else "ocr"
    }

    fun normalizeMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MODE_OFFLINE -> MODE_OFFLINE
        MODE_CUSTOM -> MODE_CUSTOM
        MODE_BUILTIN_CN -> MODE_BUILTIN_CN
        MODE_BUILTIN -> MODE_BUILTIN
        else -> MODE_BUILTIN
    }

    fun isDefaultBlocked(mode: String): Boolean =
        normalizeMode(mode) == MODE_BUILTIN

    fun isOutboundBlocked(mode: String): Boolean {
        val norm = normalizeMode(mode)
        return norm == MODE_BUILTIN || norm == MODE_OFFLINE
    }

    fun verifyUnlockPasscode(input: String): Boolean =
        RelayConfig.verifyCnRelayPasscode(input)

    fun statusLabel(
        mode: String,
        customHost: String = "",
        customPort: Int = 0,
        defaultPort: Int = 0,
    ): String = when (normalizeMode(mode)) {
        MODE_OFFLINE -> "本地离线"
        MODE_BUILTIN_CN -> "真·官方中继"
        MODE_CUSTOM -> {
            val cleanHost = customHost.trim()
            if (cleanHost.isEmpty()) {
                "未配置自定义中继"
            } else if (cleanHost.startsWith("synctool://", ignoreCase = true)) {
                "自定义中继"
            } else if ("://" in cleanHost) {
                cleanHost
            } else {
                val effPort = if (customPort in 1..65535) customPort else defaultPort
                if (effPort in 1..65535 && ':' !in cleanHost) {
                    "$cleanHost:$effPort"
                } else {
                    cleanHost
                }
            }
        }
        else -> "官方中继"
    }
}
