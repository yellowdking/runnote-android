package com.yellowdking.runnote.sync

import com.yellowdking.runnote.data.IncomingMergeResult
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.synctool.client.InboxWatchEvent
import com.yellowdking.synctool.client.PairOptions
import com.yellowdking.synctool.client.ReceiveOptions
import com.yellowdking.synctool.client.SendOptions
import com.yellowdking.synctool.client.SyncClient
import com.yellowdking.synctool.crypto.Handshake
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.SyncError
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

data class RelayStatus(
    val mode: RelayMode = RelayMode.BUILTIN,
    val hasBuiltin: Boolean = false,
    val customUriSet: Boolean = false,
    val deviceLabel: String = RelayConfig.DEFAULT_DEVICE_LABEL,
    val deviceId: String = "",
    val configured: Boolean = false,
)

data class PairedDevice(
    val deviceId: String,
    val label: String,
    val platform: String,
    val pairedAt: Long,
)

data class InboxItem(
    val itemId: String,
    val noteId: String,
    val title: String,
    val noteType: String,
    val senderDeviceId: String,
    val senderLabel: String,
    val senderPlatform: String,
    val totalBytes: Long,
    val createdAt: Long,
    val expiresAt: Long,
    val updatedAt: String,
)

data class SendNoteResult(
    val msgId: String,
    val itemId: String,
    val mode: String,
    val totalBytes: Long,
    val peerLabel: String,
    val summary: NoteSummary? = null,
)

data class PairOfferInfo(
    val roomId: String,
    val displayCode: String,
    val pairUri: String,
    val mode: Int,
    val expiresAt: Long,
)

class SyncEngine(
    private val vault: VaultManager,
    private val tempDir: File,
) : Closeable {
    private val keyStore = VaultKeyStore(vault)
    private val clientMutex = Mutex()
    private var activeClient: SyncClient? = null
    private var activeRelayUri: String = ""

    @Volatile
    private var pendingSasDeferred: CompletableDeferred<Boolean>? = null

    private suspend fun resolveActiveRelayUri(): String {
        val (mode, customUri) = keyStore.getRelaySettings()
        return when (mode) {
            RelayMode.CUSTOM -> customUri.trim()
            RelayMode.BUILTIN -> RelayConfig.unsealBuiltinRelayUri()
        }
    }

    private suspend fun getOrCreateClient(forceRecreate: Boolean = false): SyncClient = clientMutex.withLock {
        val uri = resolveActiveRelayUri()
        if (uri.isBlank()) {
            throw IllegalStateException("未配置中继")
        }
        val existing = activeClient
        if (!forceRecreate && existing != null && activeRelayUri == uri) {
            return@withLock existing
        }
        existing?.close()
        val label = keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
        val client = SyncClient(
            relayUri = uri,
            keyStore = keyStore,
            appId = RelayConfig.SYNCTOOL_APP_ID,
            deviceLabel = label,
            platform = "android",
            tempDir = tempDir,
        )
        activeClient = client
        activeRelayUri = uri
        client
    }

    suspend fun getRelayStatus(): RelayStatus = withContext(Dispatchers.IO) {
        val (mode, customUri) = keyStore.getRelaySettings()
        val hasBuiltin = RelayConfig.hasBuiltinRelay()
        val label = keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
        val activeUri = when (mode) {
            RelayMode.CUSTOM -> customUri.trim()
            RelayMode.BUILTIN -> RelayConfig.unsealBuiltinRelayUri()
        }
        val deviceId = if (activeUri.isNotBlank()) {
            runCatching { getOrCreateClient().getIdentity().deviceId }.getOrDefault("")
        } else {
            ""
        }
        RelayStatus(
            mode = mode,
            hasBuiltin = hasBuiltin,
            customUriSet = customUri.isNotBlank(),
            deviceLabel = label,
            deviceId = deviceId,
            configured = activeUri.isNotBlank(),
        )
    }

    suspend fun useDefaultRelay(deviceLabel: String = ""): RelayPingResult = withContext(Dispatchers.IO) {
        val builtin = RelayConfig.unsealBuiltinRelayUri()
        if (builtin.isBlank()) {
            return@withContext RelayPingResult(ok = false, error = "未内置默认中继")
        }
        if (deviceLabel.isNotBlank()) {
            keyStore.setLocalLabel(deviceLabel.trim())
        }
        keyStore.setRelaySettings(RelayMode.BUILTIN, keyStore.getRelaySettings().second)
        try {
            val client = getOrCreateClient(forceRecreate = true)
            val ping = client.ping()
            runCatching { client.syncMailbox() }
            RelayPingResult(
                ok = true,
                latencyMs = ping.rttMs,
                statusText = "已连通 ${ping.rttMs}ms",
            )
        } catch (e: SyncError) {
            RelayPingResult(ok = false, error = RelayConfig.mapSyncError(e, "中继连接失败"))
        } catch (_: Exception) {
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    suspend fun configureCustomRelay(rawUri: String, deviceLabel: String = ""): RelayPingResult = withContext(Dispatchers.IO) {
        val cleanUri = RelayConfig.extractRelayUri(rawUri)
        if (cleanUri.isBlank() || !RelayConfig.isValidRelayUri(cleanUri)) {
            return@withContext RelayPingResult(ok = false, error = "中继链接格式无效")
        }
        if (deviceLabel.isNotBlank()) {
            keyStore.setLocalLabel(deviceLabel.trim())
        }
        keyStore.setRelaySettings(RelayMode.CUSTOM, cleanUri)
        try {
            val client = getOrCreateClient(forceRecreate = true)
            val ping = client.ping()
            runCatching { client.syncMailbox() }
            RelayPingResult(
                ok = true,
                latencyMs = ping.rttMs,
                statusText = "已连通 ${ping.rttMs}ms",
            )
        } catch (e: SyncError) {
            RelayPingResult(ok = false, error = RelayConfig.mapSyncError(e, "中继连接失败"))
        } catch (_: Exception) {
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    suspend fun setDeviceLabel(label: String) = withContext(Dispatchers.IO) {
        val clean = label.trim()
        if (clean.isNotEmpty()) {
            keyStore.setLocalLabel(clean)
            clientMutex.withLock {
                activeClient?.close()
                activeClient = null
                activeRelayUri = ""
            }
        }
    }

    suspend fun ping(): RelayPingResult = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            val res = client.ping()
            RelayPingResult(
                ok = true,
                latencyMs = res.rttMs,
                statusText = "已连通 ${res.rttMs}ms",
            )
        } catch (e: SyncError) {
            RelayPingResult(ok = false, error = RelayConfig.mapSyncError(e, "中继连接失败"))
        } catch (e: IllegalStateException) {
            RelayPingResult(ok = false, error = e.message ?: "请先配置中继")
        } catch (_: Exception) {
            RelayPingResult(ok = false, error = "中继连接失败")
        }
    }

    fun confirmSas(accepted: Boolean) {
        pendingSasDeferred?.complete(accepted)
        pendingSasDeferred = null
    }

    fun cancelPendingSas() {
        pendingSasDeferred?.complete(false)
        pendingSasDeferred = null
    }

    /**
     * Initiates device pairing. Defaults to [Handshake.MODE_QR_OOB] (1) for QR OOB secret verification.
     */
    suspend fun pairOffer(
        mode: Int = Handshake.MODE_QR_OOB,
        deviceLabel: String = "",
        includeRelay: Boolean = false,
        onOfferReady: suspend (PairOfferInfo) -> Unit,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
    ): Result<PairedDevice> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            val effLabel = deviceLabel.trim().ifBlank {
                keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
            }
            val card = client.initiateDeviceBind(
                PairOptions(
                    mode = mode,
                    label = effLabel,
                    includeRelay = includeRelay,
                    onOfferReady = { info ->
                        onOfferReady(
                            PairOfferInfo(
                                roomId = info.roomId,
                                displayCode = info.displayCode,
                                pairUri = info.pairUri,
                                mode = info.mode,
                                expiresAt = info.expiresAt,
                            )
                        )
                    },
                    onSASConfirm = { sas ->
                        if (onSasRequired != null) {
                            onSasRequired(sas)
                        } else {
                            val deferred = CompletableDeferred<Boolean>()
                            pendingSasDeferred = deferred
                            deferred.await()
                        }
                    },
                )
            )
            Result.success(card.toPairedDevice())
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "配对失败"), e))
        } finally {
            pendingSasDeferred = null
        }
    }

    /**
     * Accepts a pairing offer from a scanned QR URI (`synctool://pair...`) or manual room code.
     */
    suspend fun pairAccept(
        rawPairInput: String,
        deviceLabel: String = "",
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
    ): Result<PairedDevice> = withContext(Dispatchers.IO) {
        val cleanInput = RelayConfig.extractPairInput(rawPairInput)
        if (cleanInput.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请输入配对码或扫描二维码"))
        }
        try {
            val client = getOrCreateClient()
            val effLabel = deviceLabel.trim().ifBlank {
                keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
            }
            val card = client.acceptDeviceBind(
                pairInput = cleanInput,
                options = PairOptions(
                    label = effLabel,
                    onSASConfirm = { sas ->
                        if (onSasRequired != null) {
                            onSasRequired(sas)
                        } else {
                            val deferred = CompletableDeferred<Boolean>()
                            pendingSasDeferred = deferred
                            deferred.await()
                        }
                    },
                ),
            )
            Result.success(card.toPairedDevice())
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "加入配对失败"), e))
        } finally {
            pendingSasDeferred = null
        }
    }

    suspend fun listDevices(): List<PairedDevice> = withContext(Dispatchers.IO) {
        keyStore.listDevices().map { it.toPairedDevice() }
    }

    suspend fun revokeDevice(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            client.revokeDevice(deviceId)
            Result.success(Unit)
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "移除设备失败"), e))
        }
    }

    suspend fun sendNote(deviceId: String, noteId: String): Result<SendNoteResult> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            val identity = client.getIdentity()
            val note = vault.getNote(noteId)
            val ocrText = runCatching { vault.getNoteOcrText(noteId) }.getOrDefault("")
            val encoded = ParcelCodec.encodeNoteParcel(
                note = note,
                ocrText = ocrText,
                originDeviceId = identity.deviceId,
                assetLoader = { aid -> runCatching { vault.getAssetBytes(aid) }.getOrNull() },
            )
            val sendRes = client.sendToDevice(
                targetDeviceId = deviceId,
                parcel = encoded.parcelInput,
                options = SendOptions(),
            )
            val peer = keyStore.getDevice(deviceId)
            val peerLabel = peer?.label?.ifBlank { null } ?: "已配对设备"
            val peerPlatform = peer?.platform.orEmpty()
            val summary = runCatching {
                vault.recordNoteSynced(
                    noteId = noteId,
                    peerId = deviceId,
                    peerLabel = peerLabel,
                    peerPlatform = peerPlatform,
                    syncedHash = encoded.inlineMeta.localContentHash.ifBlank { encoded.inlineMeta.contentHash },
                    peerLastHash = encoded.inlineMeta.contentHash,
                    syncedRev = encoded.inlineMeta.rev,
                    localDeviceId = identity.deviceId,
                )
            }.getOrNull()
            Result.success(
                SendNoteResult(
                    msgId = sendRes.msgId,
                    itemId = sendRes.itemId,
                    mode = sendRes.mode,
                    totalBytes = sendRes.totalBytes,
                    peerLabel = peerLabel,
                    summary = summary,
                )
            )
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "发送失败"), e))
        }
    }

    suspend fun sendOneshot(
        noteId: String,
        mode: Int = Handshake.MODE_QR_OOB,
        includeRelay: Boolean = false,
        onOfferReady: suspend (PairOfferInfo) -> Unit,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
    ): Result<SendNoteResult> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            val identity = client.getIdentity()
            val note = vault.getNote(noteId)
            val ocrText = runCatching { vault.getNoteOcrText(noteId) }.getOrDefault("")
            val encoded = ParcelCodec.encodeNoteParcel(
                note = note,
                ocrText = ocrText,
                originDeviceId = identity.deviceId,
                assetLoader = { aid -> runCatching { vault.getAssetBytes(aid) }.getOrNull() },
            )
            val sendRes = client.startOneShotSend(
                parcel = encoded.parcelInput,
                options = PairOptions(
                    mode = mode,
                    label = identity.label,
                    includeRelay = includeRelay,
                    onOfferReady = { info ->
                        onOfferReady(
                            PairOfferInfo(
                                roomId = info.roomId,
                                displayCode = info.displayCode,
                                pairUri = info.pairUri,
                                mode = info.mode,
                                expiresAt = info.expiresAt,
                            )
                        )
                    },
                    onSASConfirm = { sas ->
                        if (onSasRequired != null) {
                            onSasRequired(sas)
                        } else {
                            val deferred = CompletableDeferred<Boolean>()
                            pendingSasDeferred = deferred
                            deferred.await()
                        }
                    },
                ),
            )
            Result.success(
                SendNoteResult(
                    msgId = sendRes.msgId,
                    itemId = sendRes.itemId,
                    mode = sendRes.mode,
                    totalBytes = sendRes.totalBytes,
                    peerLabel = "临时接收方",
                )
            )
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "发送失败"), e))
        } finally {
            pendingSasDeferred = null
        }
    }

    suspend fun recvOneshot(
        rawPairInput: String,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
    ): Result<IncomingMergeResult> = withContext(Dispatchers.IO) {
        val cleanInput = RelayConfig.extractPairInput(rawPairInput)
        if (cleanInput.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请输入接收码或扫描二维码"))
        }
        try {
            val client = getOrCreateClient()
            val received = client.receiveOneShot(
                pairInput = cleanInput,
                options = ReceiveOptions(
                    onSASConfirm = { sas ->
                        if (onSasRequired != null) {
                            onSasRequired(sas)
                        } else {
                            val deferred = CompletableDeferred<Boolean>()
                            pendingSasDeferred = deferred
                            deferred.await()
                        }
                    },
                    appId = RelayConfig.SYNCTOOL_APP_ID,
                    autoAck = true,
                ),
            )
            val merged = ParcelCodec.importReceivedParcel(vault, received)
                ?: return@withContext Result.failure(IllegalStateException("不支持的包裹格式"))
            Result.success(merged)
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "接收失败"), e))
        } finally {
            pendingSasDeferred = null
        }
    }

    suspend fun listInbox(): Result<List<InboxItem>> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            runCatching { client.syncMailbox() }
            val previews = client.listInbox(filterAppId = RelayConfig.SYNCTOOL_APP_ID)
            val items = previews.map { preview ->
                val inline = preview.manifest.inlinePayload
                val title = inline?.get("title")?.jsonPrimitive?.contentOrNull
                    ?.ifBlank { null } ?: "同步笔记"
                val noteType = inline?.get("noteType")?.jsonPrimitive?.contentOrNull
                    ?.ifBlank { null } ?: "text"
                val noteId = inline?.get("noteId")?.jsonPrimitive?.contentOrNull.orEmpty()
                val updatedAt = inline?.get("updatedAt")?.jsonPrimitive?.contentOrNull.orEmpty()
                InboxItem(
                    itemId = preview.itemId,
                    noteId = noteId,
                    title = title,
                    noteType = noteType,
                    senderDeviceId = preview.manifest.sender.deviceId,
                    senderLabel = preview.manifest.sender.label.ifBlank { "已配对设备" },
                    senderPlatform = preview.manifest.sender.platform.orEmpty(),
                    totalBytes = preview.totalBytes,
                    createdAt = preview.createdAt,
                    expiresAt = preview.expiresAt,
                    updatedAt = updatedAt,
                )
            }
            Result.success(items)
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "获取收件箱失败"), e))
        }
    }

    suspend fun pullInbox(itemId: String): Result<IncomingMergeResult> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            val received = client.fetchParcel(
                itemId = itemId,
                appId = RelayConfig.SYNCTOOL_APP_ID,
                autoAck = false,
            )
            val merged = ParcelCodec.importReceivedParcel(vault, received)
                ?: return@withContext Result.failure(IllegalStateException("不支持的包裹格式"))
            client.ackItem(itemId)
            Result.success(merged)
        } catch (e: Throwable) {
            Result.failure(Exception(RelayConfig.mapSyncError(e, "接收失败"), e))
        }
    }

    suspend fun pullAllInbox(): Result<List<IncomingMergeResult>> = withContext(Dispatchers.IO) {
        val listRes = listInbox()
        if (listRes.isFailure) {
            return@withContext Result.failure(listRes.exceptionOrNull()!!)
        }
        val items = listRes.getOrThrow()
        val results = ArrayList<IncomingMergeResult>(items.size)
        for (item in items) {
            val pullRes = pullInbox(item.itemId)
            if (pullRes.isSuccess) {
                results.add(pullRes.getOrThrow())
            }
        }
        Result.success(results)
    }

    suspend fun watchInbox(): Flow<InboxWatchEvent> {
        return runCatching {
            val client = getOrCreateClient()
            client.syncMailbox()
            client.watchInbox()
        }.getOrDefault(emptyFlow())
    }

    suspend fun lock() {
        cancelPendingSas()
        clientMutex.withLock {
            activeClient?.close()
            activeClient = null
            activeRelayUri = ""
        }
        keyStore.clearMemory()
    }

    override fun close() {
        cancelPendingSas()
        activeClient?.close()
        activeClient = null
        activeRelayUri = ""
    }

    private fun DeviceCard.toPairedDevice(): PairedDevice = PairedDevice(
        deviceId = deviceId,
        label = label.ifBlank { "已配对设备" },
        platform = platform,
        pairedAt = pairedAt,
    )
}