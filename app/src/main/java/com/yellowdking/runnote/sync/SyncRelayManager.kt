package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.synctool.envelope.SyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SyncRelayManager(
    private val keyStore: VaultKeyStore,
    private val engine: SyncEngine,
) {
    suspend fun getRelayStatus(): RelayStatus = withContext(Dispatchers.IO) {
        val (mode, customUri) = keyStore.getRelaySettings()
        val hasBuiltin = RelayConfig.hasBuiltinRelay()
        val label = keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
        val activeUri = when (mode) {
            RelayMode.CUSTOM -> customUri.trim()
            RelayMode.BUILTIN_CN -> RelayConfig.unsealCnBuiltinRelayUri()
            RelayMode.BUILTIN -> ""
        }
        val deviceId = if (activeUri.isNotBlank()) {
            runCatching { engine.getOrCreateClientInternal().getIdentity().deviceId }.getOrDefault("")
        } else {
            ""
        }
        RelayStatus(
            mode = mode,
            hasBuiltin = hasBuiltin,
            customUriSet = customUri.isNotBlank(),
            customRelaySummary = if (customUri.isNotBlank()) RelayConfig.redactSecrets(customUri) else "",
            deviceLabel = label,
            deviceId = deviceId,
            configured = activeUri.isNotBlank(),
        )
    }

    suspend fun useDefaultRelay(deviceLabel: String = ""): RelayPingResult = withContext(Dispatchers.IO) {
        val cleanLabel = deviceLabel.trim().take(64)
        if (cleanLabel.isNotEmpty()) {
            keyStore.setLocalLabel(cleanLabel)
        }
        keyStore.setRelaySettings(RelayMode.BUILTIN, keyStore.getRelaySettings().second)
        engine.resetActiveClientInternal()
        engine.bumpRelayEpoch()
        RelayPingResult(
            ok = true,
            latencyMs = 0L,
            statusText = "未配置中继",
        )
    }

    suspend fun useCnBuiltinRelay(passcode: String, deviceLabel: String = ""): RelayPingResult = withContext(Dispatchers.IO) {
        if (!RelayConfig.verifyCnRelayPasscode(passcode)) {
            return@withContext RelayPingResult(ok = false, error = "口令错误")
        }
        val cnUri = RelayConfig.unsealCnBuiltinRelayUri()
        if (cnUri.isBlank()) {
            return@withContext RelayPingResult(ok = false, error = "未内置中继")
        }
        val prevLabel = keyStore.getLocalLabel()?.trim().orEmpty()
        val cleanLabel = deviceLabel.trim().take(64)
        if (cleanLabel.isNotEmpty()) {
            keyStore.setLocalLabel(cleanLabel)
        }
        keyStore.setRelaySettings(RelayMode.BUILTIN_CN, keyStore.getRelaySettings().second)
        try {
            val client = engine.getOrCreateClientInternal(forceRecreate = true)
            val ping = client.ping()
            runCatching { client.syncMailbox() }
            engine.bumpRelayEpoch()
            if (cleanLabel.isNotEmpty() && cleanLabel != prevLabel) {
                engine.bgScopeInternal.launch { engine.broadcastDeviceRenameBestEffort(cleanLabel) }
            }
            RelayPingResult(
                ok = true,
                latencyMs = ping.rttMs,
                statusText = "已连通 ${ping.rttMs}ms",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SyncError) {
            val msg = RelayConfig.mapSyncError(e, "中继连接失败")
            DiagLogger.recordError("SYNC-CN-RELAY-FAIL", msg, e)
            RelayPingResult(ok = false, error = msg)
        } catch (e: Exception) {
            DiagLogger.recordError("SYNC-CN-RELAY-ERR", "中继连接失败", e)
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    suspend fun configureCustomRelay(rawUri: String, deviceLabel: String = ""): RelayPingResult = withContext(Dispatchers.IO) {
        val cleanUri = RelayConfig.extractRelayUri(rawUri)
        if (cleanUri.isBlank() || !RelayConfig.isValidRelayUri(cleanUri)) {
            return@withContext RelayPingResult(ok = false, error = "中继链接格式无效")
        }
        val prevLabel = keyStore.getLocalLabel()?.trim().orEmpty()
        val cleanLabel = deviceLabel.trim().take(64)
        if (cleanLabel.isNotEmpty()) {
            keyStore.setLocalLabel(cleanLabel)
        }
        keyStore.setRelaySettings(RelayMode.CUSTOM, cleanUri)
        try {
            val client = engine.getOrCreateClientInternal(forceRecreate = true)
            val ping = client.ping()
            runCatching { client.syncMailbox() }
            engine.bumpRelayEpoch()
            if (cleanLabel.isNotEmpty() && cleanLabel != prevLabel) {
                engine.bgScopeInternal.launch { engine.broadcastDeviceRenameBestEffort(cleanLabel) }
            }
            RelayPingResult(
                ok = true,
                latencyMs = ping.rttMs,
                statusText = "已连通 ${ping.rttMs}ms",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SyncError) {
            val msg = RelayConfig.mapSyncError(e, "中继连接失败")
            DiagLogger.recordError("SYNC-CUSTOM-RELAY-FAIL", msg, e)
            RelayPingResult(ok = false, error = msg)
        } catch (e: Exception) {
            DiagLogger.recordError("SYNC-CUSTOM-RELAY-ERR", "中继连接失败", e)
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    suspend fun setDeviceLabel(label: String): Boolean = withContext(Dispatchers.IO) {
        val clean = label.trim().take(64)
        if (clean.isEmpty()) return@withContext false
        val prev = keyStore.getLocalLabel()?.trim().orEmpty()
        keyStore.setLocalLabel(clean)
        engine.resetIdleClientForLabelChangeInternal()
        if (clean != prev) {
            engine.bgScopeInternal.launch { engine.broadcastDeviceRenameBestEffort(clean) }
        }
        true
    }

    suspend fun ping(): RelayPingResult = withContext(Dispatchers.IO) {
        try {
            val client = engine.getOrCreateClientInternal()
            val res = client.ping()
            RelayPingResult(
                ok = true,
                latencyMs = res.rttMs,
                statusText = "已连通 ${res.rttMs}ms",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SyncError) {
            RelayPingResult(ok = false, error = RelayConfig.mapSyncError(e, "中继连接失败"))
        } catch (e: IllegalStateException) {
            RelayPingResult(ok = false, error = e.message ?: "连接失败")
        } catch (_: Exception) {
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    suspend fun pingRelayDraft(rawUri: String): RelayPingResult = withContext(Dispatchers.IO) {
        val cleanUri = RelayConfig.extractRelayUri(rawUri)
        if (cleanUri.isBlank() || !RelayConfig.isValidRelayUri(cleanUri)) {
            return@withContext RelayPingResult(ok = false, error = "中继链接格式无效")
        }
        RelayConfig.pingRelay(cleanUri)
    }
}
