package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.data.IncomingMergeResult
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.synctool.client.DeliveryMode
import com.yellowdking.synctool.client.InboxWatchEvent
import com.yellowdking.synctool.client.PairOptions
import com.yellowdking.synctool.client.ReceiveOptions
import com.yellowdking.synctool.client.SendOptions
import com.yellowdking.synctool.client.SendResult
import com.yellowdking.synctool.client.SyncClient
import com.yellowdking.synctool.client.SyncClientConfig
import com.yellowdking.synctool.crypto.Handshake
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.SyncError
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class RelayStatus(
    val mode: RelayMode = RelayMode.BUILTIN,
    val hasBuiltin: Boolean = false,
    val customUriSet: Boolean = false,
    val customRelaySummary: String = "",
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
    companion object {
        const val PEER_INACTIVE_RETENTION_SEC: Long = 7L * 86_400L
        private const val MIN_VALID_WALL_CLOCK_SEC: Long = 1_700_000_000L
        private const val PRUNE_DEVICES_THROTTLE_MS: Long = 3_600_000L
    }

    internal val keyStore = VaultKeyStore(vault)
    internal val peerPull = PeerPullCoordinator(vault, keyStore, tempDir, this)
    private val clientMutex = Mutex()
    private val pruneMutex = Mutex()
    private val engineClosed = AtomicBoolean(false)
    @Volatile
    var isBgResponderActive: Boolean = false
        private set
    private var bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var activeClient: SyncClient? = null
    @Volatile
    private var activeRelayUri: String = ""

    @Volatile
    private var lastPruneDevicesAtMs: Long = 0L

    @Volatile
    private var pendingSasDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var pendingSasInputDeferred: CompletableDeferred<String>? = null

    @Volatile
    private var activeOfferJob: Job? = null

    @Volatile
    private var activeAcceptJob: Job? = null

    val hasActivePairingSession: Boolean
        get() = activeOfferJob?.isActive == true || activeAcceptJob?.isActive == true

    init {
        sweepTempDir()
    }

    internal fun sweepTempDir() {
        runCatching {
            val normRoot = tempDir.canonicalFile
            tempDir.listFiles()?.forEach { child ->
                runCatching {
                    val canChild = child.canonicalFile
                    if (canChild != normRoot && canChild.path.startsWith(normRoot.path + File.separator)) {
                        child.deleteRecursively()
                    }
                }
            }
        }
    }

    private suspend fun rethrowIfOuterCancelled(e: Exception) {
        if (e is CancellationException && !currentCoroutineContext().isActive) {
            throw e
        }
    }

    private suspend fun ackControlPreviewBestEffort(client: SyncClient, itemId: String, manifest: Manifest) {
        runCatching {
            if (manifest.blobs.isEmpty()) {
                keyStore.markSeenMsgId(manifest.msgId, manifest.createdAt, System.currentTimeMillis() / 1000L)
                client.ackItem(itemId)
            } else {
                val rec = client.fetchParcel(
                    itemId = itemId,
                    appId = RelayConfig.SYNCTOOL_APP_ID,
                    autoAck = true,
                )
                ParcelCodec.cleanupReceivedParcel(rec, tempDir)
            }
        }
    }

    private suspend fun resolveActiveRelayUri(): String {
        val (mode, customUri) = keyStore.getRelaySettings()
        return when (mode) {
            RelayMode.CUSTOM -> customUri.trim()
            RelayMode.BUILTIN_CN -> RelayConfig.unsealCnBuiltinRelayUri()
            RelayMode.BUILTIN -> ""
        }
    }

    private suspend fun getOrCreateClient(forceRecreate: Boolean = false): SyncClient = clientMutex.withLock {
        if (engineClosed.get()) {
            throw CancellationException("同步引擎已关闭")
        }
        val uri = resolveActiveRelayUri()
        if (uri.isBlank()) {
            throw IllegalStateException("连接失败")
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
        if (engineClosed.get()) {
            runCatching { client.close() }
            throw CancellationException("同步引擎已关闭")
        }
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
            RelayMode.BUILTIN_CN -> RelayConfig.unsealCnBuiltinRelayUri()
            RelayMode.BUILTIN -> ""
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
        clientMutex.withLock {
            runCatching { activeClient?.close() }
            activeClient = null
            activeRelayUri = ""
        }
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
            val client = getOrCreateClient(forceRecreate = true)
            val ping = client.ping()
            runCatching { client.syncMailbox() }
            if (cleanLabel.isNotEmpty() && cleanLabel != prevLabel) {
                bgScope.launch { broadcastDeviceRenameBestEffort(cleanLabel) }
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
            val client = getOrCreateClient(forceRecreate = true)
            val ping = client.ping()
            runCatching { client.syncMailbox() }
            if (cleanLabel.isNotEmpty() && cleanLabel != prevLabel) {
                bgScope.launch { broadcastDeviceRenameBestEffort(cleanLabel) }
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
        clientMutex.withLock {
            if (activeOfferJob?.isActive != true && activeAcceptJob?.isActive != true) {
                activeClient?.close()
                activeClient = null
            }
            activeRelayUri = ""
        }
        if (clean != prev) {
            bgScope.launch { broadcastDeviceRenameBestEffort(clean) }
        }
        true
    }

    internal suspend fun broadcastDeviceRenameBestEffort(newLabel: String) {
        if (!vault.isUnlocked) return
        val client = runCatching { getOrCreateClient() }.getOrNull() ?: return
        val identity = runCatching { client.getIdentity() }.getOrNull() ?: return
        val nowSec = System.currentTimeMillis() / 1000L
        val parcel = ParcelCodec.encodeProfileRenameParcel(
            deviceId = identity.deviceId,
            label = newLabel,
            platform = "android",
            updatedAtSec = nowSec,
        )
        val peers = runCatching { keyStore.listDevices() }.getOrDefault(emptyList())
        for (peer in peers) {
            if (!vault.isUnlocked) break
            if (peer.revoked || peer.mailboxId.isBlank() || peer.outboundDepositToken.isBlank()) continue
            runCatching {
                withClientForDevice(peer.deviceId) { targetClient ->
                    targetClient.sendToDevice(
                        targetDeviceId = peer.deviceId,
                        parcel = parcel,
                        options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                    )
                }
            }
        }
    }

    internal suspend fun observeVerifiedSenderManifest(manifest: Manifest) {
        val senderId = manifest.sender.deviceId.trim().lowercase()
        if (senderId.isEmpty()) return
        val inline = manifest.inlinePayload
        val isControl = ParcelCodec.isProfileControlSchema(manifest.schema)
        if (isControl) {
            val claimedId = inline?.get("deviceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            if (claimedId.isNotEmpty() && claimedId != senderId) return
        }
        val labelCandidate = if (isControl) {
            inline?.get("label")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: manifest.sender.label.trim()
        } else {
            manifest.sender.label.trim()
        }
        if (labelCandidate.isEmpty()) return
        val platformCandidate = inline?.get("platform")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: manifest.sender.platform?.trim().orEmpty()
        val msgTs = inline?.get("updatedAt")?.jsonPrimitive?.longOrNull ?: manifest.createdAt

        val changed = keyStore.updatePairedDeviceLabelIfNewer(
            deviceId = senderId,
            newLabel = labelCandidate,
            newPlatform = platformCandidate,
            msgTsSec = msgTs,
        )
        if (changed && vault.isUnlocked) {
            runCatching { vault.updatePeerDeviceLabel(senderId, labelCandidate, platformCandidate) }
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

    fun confirmSas(accepted: Boolean) {
        pendingSasDeferred?.complete(accepted)
        pendingSasDeferred = null
    }

    fun submitSasInput(sas: String) {
        pendingSasInputDeferred?.complete(sas.trim())
        pendingSasInputDeferred = null
    }

    fun cancelPendingSas() {
        pendingSasDeferred?.complete(false)
        pendingSasDeferred = null
        pendingSasInputDeferred?.completeExceptionally(CancellationException("已取消"))
        pendingSasInputDeferred = null
    }

    fun cancelPairingOffer() {
        cancelPendingSas()
        activeOfferJob?.cancel()
        activeOfferJob = null
        activeAcceptJob?.cancel()
        activeAcceptJob = null
    }

    private suspend fun <T> withClientForPairInput(
        cleanInput: String,
        block: suspend (SyncClient) -> T,
    ): T {
        if (keyStore.getRelaySettings().first == RelayMode.BUILTIN) {
            throw IllegalStateException("连接失败")
        }
        val embedded = RelayConfig.extractEmbeddedRelayProfile(cleanInput)
        val baseClient = runCatching { getOrCreateClient() }.getOrNull()
        if (embedded != null && (baseClient == null || embedded.relayId != baseClient.relayProfile.relayId)) {
            keyStore.saveRelayProfile(embedded.copy(isDefault = baseClient == null))
            val label = keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
            return SyncClient(
                SyncClientConfig(
                    relay = embedded,
                    keyStore = keyStore,
                    appId = RelayConfig.SYNCTOOL_APP_ID,
                    deviceLabel = label,
                    platform = "android",
                    tempDir = tempDir,
                )
            ).use { tmpClient ->
                block(tmpClient)
            }
        }
        val active = baseClient ?: getOrCreateClient()
        return block(active)
    }

    internal suspend fun <T> withClientForDeviceInternal(
        deviceId: String,
        block: suspend (SyncClient) -> T,
    ): T = withClientForDevice(deviceId, block)

    suspend fun hasBgSyncTargets(): Boolean = withContext(Dispatchers.IO) {
        if (!vault.hasBgSyncAccess) return@withContext false
        val uri = runCatching { resolveActiveRelayUri() }.getOrDefault("")
        if (uri.isBlank()) return@withContext false
        runCatching { keyStore.listDevices().isNotEmpty() }.getOrDefault(false)
    }

    suspend fun fetchPeerCatalog(deviceId: String): Result<PeerCatalogResult> =
        peerPull.fetchPeerCatalog(deviceId)

    suspend fun pullPeerNotes(deviceId: String, noteIds: List<String>): Result<PeerPullNotesResult> =
        peerPull.pullPeerNotes(deviceId, noteIds)

    internal suspend fun handlePeerTokenRevoked(deviceId: String) {
        runCatching { revokeDevice(deviceId, notifyPeer = false) }
    }

    suspend fun pollInboxControlsOnly(): Int = withContext(Dispatchers.IO) {
        if (!vault.hasBgSyncAccess) return@withContext 0
        runCatching {
            val client = getOrCreateClient()
            runCatching { client.syncMailbox() }
            val previews = client.listInbox(filterAppId = RelayConfig.SYNCTOOL_APP_ID)
            val remaining = peerPull.processInboxPreviews(client, previews)
            remaining.size
        }.getOrDefault(0)
    }

    private suspend fun <T> withClientForDevice(
        deviceId: String,
        block: suspend (SyncClient) -> T,
    ): T {
        val baseClient = getOrCreateClient()
        val peer = keyStore.getDevice(deviceId)
        if (peer != null && peer.relayId.isNotBlank() && peer.relayId != baseClient.relayProfile.relayId) {
            val peerRelay = keyStore.getRelayProfile(peer.relayId)
            if (peerRelay != null) {
                val label = keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
                return SyncClient(
                    SyncClientConfig(
                        relay = peerRelay,
                        keyStore = keyStore,
                        appId = RelayConfig.SYNCTOOL_APP_ID,
                        deviceLabel = label,
                        platform = "android",
                        tempDir = tempDir,
                    )
                ).use { tmpClient ->
                    block(tmpClient)
                }
            }
        }
        return block(baseClient)
    }

    /**
     * Initiates device pairing. Supports [Handshake.MODE_QR_OOB] (1, QR + full link)
     * and [Handshake.MODE_COMMIT_SAS] (2, 8-char room code + 6-digit SAS input).
     */
    suspend fun pairOffer(
        mode: Int = Handshake.MODE_QR_OOB,
        deviceLabel: String = "",
        includeRelay: Boolean = true,
        onOfferReady: suspend (PairOfferInfo) -> Unit,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
        onSasInputRequired: (suspend () -> String)? = null,
        onSasRetry: ((attemptsRemaining: Int) -> Unit)? = null,
    ): Result<PairedDevice> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            val effLabel = deviceLabel.trim().take(64).ifBlank {
                keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
            }
            var cardResult: DeviceCard? = null
            coroutineScope {
                val job = launch {
                    cardResult = client.initiateDeviceBindCancelSafe(
                        options = PairOptions(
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
                            onSASInput = {
                                if (onSasInputRequired != null) {
                                    onSasInputRequired()
                                } else {
                                    val deferred = CompletableDeferred<String>()
                                    pendingSasInputDeferred = deferred
                                    deferred.await()
                                }
                            },
                            onSASConfirm = { sas ->
                                if (onSasRequired != null) {
                                    onSasRequired(sas)
                                } else {
                                    true
                                }
                            },
                        ),
                        onSasRetry = onSasRetry,
                    )
                }
                activeOfferJob = job
                job.join()
            }
            val card = cardResult ?: throw IllegalStateException("已取消")
            keyStore.recordDeviceTransfer(card.deviceId, System.currentTimeMillis() / 1000L)
            Result.success(card.toPairedDevice())
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
            Result.failure(Exception(RelayConfig.mapSyncError(e, "配对失败"), e))
        } finally {
            activeOfferJob = null
            pendingSasDeferred = null
            pendingSasInputDeferred = null
        }
    }

    /**
     * Accepts a pairing offer from a scanned QR URI (`synctool://pair...`) or manual room code.
     */
    suspend fun pairAccept(
        rawPairInput: String,
        deviceLabel: String = "",
        onSasDisplay: ((sas: String) -> Unit)? = null,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
    ): Result<PairedDevice> = withContext(Dispatchers.IO) {
        val cleanInput = RelayConfig.extractPairInput(rawPairInput)
        if (cleanInput.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请输入配对码或扫描二维码"))
        }
        val lowerIn = cleanInput.lowercase()
        if (lowerIn.startsWith("synctool://oneshot") || (lowerIn.startsWith("synctool://pair") && (lowerIn.contains("p=oneshot") || lowerIn.contains("p=direct")))) {
            return@withContext Result.failure(IllegalStateException("这是笔记接收码，请到接收页接收"))
        }
        try {
            val effLabel = deviceLabel.trim().take(64).ifBlank {
                keyStore.getLocalLabel()?.ifBlank { null } ?: RelayConfig.DEFAULT_DEVICE_LABEL
            }
            var cardResult: DeviceCard? = null
            coroutineScope {
                val job = launch {
                    cardResult = withClientForPairInput(cleanInput) { client ->
                        client.acceptDeviceBindCancelSafe(
                            pairInput = cleanInput,
                            options = PairOptions(
                                label = effLabel,
                                onSASDisplay = onSasDisplay,
                                onSASConfirm = { sas ->
                                    if (onSasRequired != null) {
                                        onSasRequired(sas)
                                    } else {
                                        true
                                    }
                                },
                            ),
                        )
                    }
                }
                activeAcceptJob = job
                job.join()
            }
            val card = cardResult ?: throw IllegalStateException("已取消")
            keyStore.recordDeviceTransfer(card.deviceId, System.currentTimeMillis() / 1000L)
            Result.success(card.toPairedDevice())
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
            if (e is IllegalStateException && !e.message.isNullOrBlank()) {
                return@withContext Result.failure(e)
            }
            Result.failure(Exception(RelayConfig.mapSyncError(e, "加入配对失败"), e))
        } finally {
            activeAcceptJob = null
            pendingSasDeferred = null
        }
    }

    suspend fun pruneInactiveDevices(
        force: Boolean = false,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        protectedSenderIds: Set<String>? = null,
    ): Int = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext 0
        if (nowEpochSec < MIN_VALID_WALL_CLOCK_SEC) return@withContext 0
        if (activeOfferJob?.isActive == true || activeAcceptJob?.isActive == true) return@withContext 0

        pruneMutex.withLock {
            val nowMono = System.currentTimeMillis()
            if (!force && lastPruneDevicesAtMs > 0L && (nowMono - lastPruneDevicesAtMs) < PRUNE_DEVICES_THROTTLE_MS) {
                return@withLock 0
            }
            lastPruneDevicesAtMs = nowMono

            val (initialized, transferMap) = keyStore.getDeviceLastTransferMap()
            val devices = keyStore.listDevices()
            if (!initialized) {
                val initMap = HashMap<String, Long>()
                for (dev in devices) {
                    val noteTs = runCatching { vault.maxPeerLastSyncedEpochSec(dev.deviceId) }.getOrDefault(0L)
                    initMap[dev.deviceId] = maxOf(dev.pairedAt, noteTs, nowEpochSec)
                }
                keyStore.markDeviceTransferInitialized(initMap)
                return@withLock 0
            }
            if (devices.isEmpty()) return@withLock 0

            val expiredCandidates = ArrayList<DeviceCard>()
            for (dev in devices) {
                val maxNoteTs = runCatching { vault.maxPeerLastSyncedEpochSec(dev.deviceId) }.getOrDefault(0L)
                val anchorTs = maxOf(transferMap[dev.deviceId.lowercase()] ?: 0L, dev.pairedAt, maxNoteTs)
                if (anchorTs <= 0L) {
                    keyStore.recordDeviceTransfer(dev.deviceId, nowEpochSec)
                    continue
                }
                if (nowEpochSec <= anchorTs) continue
                if ((nowEpochSec - anchorTs) >= PEER_INACTIVE_RETENTION_SEC) {
                    expiredCandidates.add(dev)
                }
            }
            if (expiredCandidates.isEmpty()) return@withLock 0

            val activeSenders: Set<String> = protectedSenderIds ?: runCatching {
                val client = getOrCreateClient()
                client.listInbox(filterAppId = RelayConfig.SYNCTOOL_APP_ID)
                    .filterNot { ParcelCodec.isProfileControlSchema(it.manifest.schema) }
                    .map { it.manifest.sender.deviceId.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            }.getOrDefault(emptySet())

            var pruned = 0
            for (dev in expiredCandidates) {
                if (dev.deviceId.lowercase() in activeSenders) continue
                revokeDeviceBestEffort(dev)
                runCatching { vault.clearPeerAutoPush(dev.deviceId) }
                pruned++
            }
            pruned
        }
    }

    private suspend fun revokeDeviceBestEffort(card: DeviceCard) {
        val revokedViaClient = runCatching {
            withClientForDevice(card.deviceId) { client ->
                client.revokeDevice(card.deviceId)
            }
            true
        }.getOrDefault(false)
        if (!revokedViaClient) {
            val hasToken = card.inboundTokenId.isNotBlank()
            if (hasToken) {
                keyStore.putDevice(card.copy(revoked = true, pendingTokenDelete = true))
                keyStore.addPendingTokenDelete(card.inboundTokenId)
            } else {
                keyStore.deleteDevice(card.deviceId)
            }
        }
        keyStore.clearPeerKnownAssets(card.deviceId)
    }

    suspend fun listDevices(): List<PairedDevice> = withContext(Dispatchers.IO) {
        runCatching { pruneInactiveDevices() }
        keyStore.listDevices().map { it.toPairedDevice() }
    }

    suspend fun revokeDevice(deviceId: String, notifyPeer: Boolean = true): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val card = keyStore.getDevice(deviceId)
            if (notifyPeer && card != null && !card.revoked) {
                runCatching { peerPull.sendDeviceUnpairBestEffort(card.deviceId) }
            }
            if (card != null) {
                revokeDeviceBestEffort(card)
            } else {
                val client = runCatching { getOrCreateClient() }.getOrNull()
                runCatching { client?.revokeDevice(deviceId) }
                keyStore.clearPeerKnownAssets(deviceId)
            }
            if (vault.isUnlocked) {
                runCatching { vault.clearPeerAutoPush(deviceId) }
            }
            if (!vault.isUnlocked && !hasBgSyncTargets()) {
                isBgResponderActive = false
                lock(keepBgWatch = false)
                vault.clearBgSyncKey()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
            Result.failure(Exception(RelayConfig.mapSyncError(e, "移除设备失败"), e))
        }
    }

    suspend fun sendNote(deviceId: String, noteId: String): Result<SendNoteResult> = withContext(Dispatchers.IO) {
        try {
            withClientForDevice(deviceId) { client ->
                val identity = client.getIdentity()
                val note = vault.getNote(noteId)
                val ocrText = runCatching { vault.getNoteOcrText(noteId) }.getOrDefault("")
                val cleanPeerId = deviceId.trim().lowercase()
                val noteKnownAssets = note.syncMeta.peers.entries
                    .firstOrNull { it.key.equals(cleanPeerId, ignoreCase = true) }
                    ?.value?.syncedAssetIds.orEmpty()
                val storeKnownAssets = keyStore.getPeerKnownAssets(cleanPeerId)
                val knownAssetIds = (noteKnownAssets + storeKnownAssets).toSet()
                val encoded = ParcelCodec.encodeNoteParcel(
                    note = note,
                    ocrText = ocrText,
                    originDeviceId = identity.deviceId,
                    assetMetaProbe = { aid -> vault.resolveExistingAssetMime(aid, note) },
                    assetLoader = { aid -> runCatching { vault.getAssetBytes(aid) }.getOrNull() },
                    knownAssetIds = knownAssetIds,
                )
                val sendRes = client.sendToDevice(
                    targetDeviceId = deviceId,
                    parcel = encoded.parcelInput,
                    options = SendOptions(),
                )
                keyStore.recordDeviceTransfer(deviceId, System.currentTimeMillis() / 1000L)
                val noteAssetIds = encoded.inlineMeta.allAssetIds
                if (noteAssetIds.isNotEmpty()) {
                    keyStore.recordPeerKnownAssets(cleanPeerId, noteAssetIds)
                }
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
                        syncedAssetIds = noteAssetIds,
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
            }
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
            if (e is com.yellowdking.synctool.envelope.SyncError && e.code == com.yellowdking.synctool.envelope.ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
                handlePeerTokenRevoked(deviceId)
                return@withContext Result.failure(IllegalStateException("对方已解除配对，请重新配对"))
            }
            Result.failure(Exception(RelayConfig.mapSyncError(e, "发送失败"), e))
        }
    }

    suspend fun sendOneshot(
        noteId: String,
        mode: Int = Handshake.MODE_QR_OOB,
        includeRelay: Boolean = true,
        onOfferReady: suspend (PairOfferInfo) -> Unit,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
        onSasInputRequired: (suspend () -> String)? = null,
        onSasRetry: ((attemptsRemaining: Int) -> Unit)? = null,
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
                assetMetaProbe = { aid -> vault.resolveExistingAssetMime(aid, note) },
                assetLoader = { aid -> runCatching { vault.getAssetBytes(aid) }.getOrNull() },
                knownAssetIds = emptySet(),
            )
            var sendResBox: SendResult? = null
            coroutineScope {
                val job = launch {
                    sendResBox = client.startOneShotSendCancelSafe(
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
                            onSASInput = {
                                if (onSasInputRequired != null) {
                                    onSasInputRequired()
                                } else {
                                    val deferred = CompletableDeferred<String>()
                                    pendingSasInputDeferred = deferred
                                    deferred.await()
                                }
                            },
                            onSASConfirm = { sas ->
                                if (onSasRequired != null) {
                                    onSasRequired(sas)
                                } else {
                                    true
                                }
                            },
                        ),
                        onSasRetry = onSasRetry,
                    )
                }
                activeOfferJob = job
                job.join()
            }
            val sendRes = sendResBox ?: throw IllegalStateException("已取消")
            Result.success(
                SendNoteResult(
                    msgId = sendRes.msgId,
                    itemId = sendRes.itemId,
                    mode = sendRes.mode,
                    totalBytes = sendRes.totalBytes,
                    peerLabel = "临时接收方",
                )
            )
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
            if (e is com.yellowdking.synctool.envelope.SyncError && e.code == com.yellowdking.synctool.envelope.ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
                handlePeerTokenRevoked(deviceId)
                return@withContext Result.failure(IllegalStateException("对方已解除配对，请重新配对"))
            }
            Result.failure(Exception(RelayConfig.mapSyncError(e, "发送失败"), e))
        } finally {
            activeOfferJob = null
            pendingSasDeferred = null
            pendingSasInputDeferred = null
        }
    }

    suspend fun recvOneshot(
        rawPairInput: String,
        onSasDisplay: ((sas: String) -> Unit)? = null,
        onSasRequired: (suspend (sas: String) -> Boolean)? = null,
        onIncomingManifest: ((IncomingNotePreview) -> Unit)? = null,
    ): Result<IncomingMergeResult> = withContext(Dispatchers.IO) {
        val cleanInput = RelayConfig.extractPairInput(rawPairInput)
        if (cleanInput.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("请输入接收码或扫描二维码"))
        }
        val lowerIn = cleanInput.lowercase()
        if (lowerIn.startsWith("synctool://pair") && lowerIn.contains("p=pair")) {
            return@withContext Result.failure(IllegalStateException("这是设备配对码，请到设备页配对"))
        }
        try {
            var mergedBox: IncomingMergeResult? = null
            coroutineScope {
                val job = launch {
                    val received = withClientForPairInput(cleanInput) { client ->
                        client.receiveOneShotWithPreview(
                            pairInput = cleanInput,
                            options = ReceiveOptions(
                                onSASDisplay = onSasDisplay,
                                onSASConfirm = { sas ->
                                    if (onSasRequired != null) {
                                        onSasRequired(sas)
                                    } else {
                                        true
                                    }
                                },
                                appId = RelayConfig.SYNCTOOL_APP_ID,
                                autoAck = true,
                            ),
                            onManifestReady = { mf ->
                                runCatching { onIncomingManifest?.invoke(ParcelCodec.extractIncomingPreview(mf)) }
                            },
                        )
                    }
                    try {
                        observeVerifiedSenderManifest(received.manifest)
                        val sid = received.manifest.sender.deviceId.trim().lowercase()
                        val isPaired = sid.isNotEmpty() && peerPull.isActivePairedDevice(sid)
                        val merged = ParcelCodec.importReceivedParcel(
                            vault = vault,
                            received = received,
                            deleteTempFiles = true,
                            rootTempDir = tempDir,
                            senderIsPaired = isPaired,
                        ) ?: throw IllegalStateException("不支持的包裹格式")
                        if (isPaired) {
                            keyStore.recordDeviceTransfer(sid, System.currentTimeMillis() / 1000L)
                            val syncedAssets = merged.note.syncMeta.peers.entries
                                .firstOrNull { it.key.equals(sid, ignoreCase = true) }
                                ?.value?.syncedAssetIds.orEmpty()
                            if (syncedAssets.isNotEmpty()) {
                                keyStore.recordPeerKnownAssets(sid, syncedAssets)
                            }
                        }
                        mergedBox = merged
                    } finally {
                        ParcelCodec.cleanupReceivedParcel(received, tempDir)
                    }
                }
                activeAcceptJob = job
                job.join()
            }
            val merged = mergedBox ?: throw IllegalStateException("已取消")
            Result.success(merged)
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
            if (e is IllegalStateException && !e.message.isNullOrBlank()) {
                return@withContext Result.failure(e)
            }
            Result.failure(Exception(RelayConfig.mapSyncError(e, "接收失败"), e))
        } finally {
            activeAcceptJob = null
            pendingSasDeferred = null
        }
    }

    suspend fun listInbox(): Result<List<InboxItem>> = withContext(Dispatchers.IO) {
        try {
            val client = getOrCreateClient()
            runCatching { client.syncMailbox() }
            val rawPreviews = client.listInbox(filterAppId = RelayConfig.SYNCTOOL_APP_ID)
            val previews = peerPull.processInboxPreviews(client, rawPreviews)
            val items = ArrayList<InboxItem>()
            for (preview in previews) {
                val inline = preview.manifest.inlinePayload
                val title = inline?.get("title")?.jsonPrimitive?.contentOrNull
                    ?.ifBlank { null } ?: "同步笔记"
                val noteType = inline?.get("noteType")?.jsonPrimitive?.contentOrNull
                    ?.ifBlank { null } ?: "text"
                val noteId = inline?.get("noteId")?.jsonPrimitive?.contentOrNull.orEmpty()
                val updatedAt = inline?.get("updatedAt")?.jsonPrimitive?.contentOrNull.orEmpty()
                val senderId = preview.manifest.sender.deviceId.trim().lowercase()
                val resolvedSenderLabel = keyStore.getDevice(senderId)?.label?.ifBlank { null }
                    ?: preview.manifest.sender.label.ifBlank { "已配对设备" }
                items.add(
                    InboxItem(
                        itemId = preview.itemId,
                        noteId = noteId,
                        title = title,
                        noteType = noteType,
                        senderDeviceId = preview.manifest.sender.deviceId,
                        senderLabel = resolvedSenderLabel,
                        senderPlatform = preview.manifest.sender.platform.orEmpty(),
                        totalBytes = preview.totalBytes,
                        createdAt = preview.createdAt,
                        expiresAt = preview.expiresAt,
                        updatedAt = updatedAt,
                    )
                )
            }
            val activeSenders = items.map { it.senderDeviceId.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            runCatching { pruneInactiveDevices(protectedSenderIds = activeSenders) }
            Result.success(items)
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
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
            try {
                observeVerifiedSenderManifest(received.manifest)
                if (ParcelCodec.isProfileControlSchema(received.manifest.schema)) {
                    runCatching { client.ackItem(itemId) }
                    return@withContext Result.failure(IllegalStateException("控制帧已同步"))
                }
                val merged = ParcelCodec.importReceivedParcel(
                    vault = vault,
                    received = received,
                    deleteTempFiles = true,
                    rootTempDir = tempDir,
                ) ?: return@withContext Result.failure(IllegalStateException("不支持的包裹格式"))
                client.ackItem(itemId)
                val senderId = received.manifest.sender.deviceId.trim().lowercase()
                if (senderId.isNotEmpty()) {
                    keyStore.recordDeviceTransfer(senderId, System.currentTimeMillis() / 1000L)
                    val syncedAssets = merged.note.syncMeta.peers.entries
                        .firstOrNull { it.key.equals(senderId, ignoreCase = true) }
                        ?.value?.syncedAssetIds.orEmpty()
                    if (syncedAssets.isNotEmpty()) {
                        keyStore.recordPeerKnownAssets(senderId, syncedAssets)
                    }
                }
                Result.success(merged)
            } finally {
                ParcelCodec.cleanupReceivedParcel(received, tempDir)
            }
        } catch (e: Exception) {
            rethrowIfOuterCancelled(e)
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
            currentCoroutineContext().ensureActive()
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

    suspend fun setNoteAutoPush(noteId: String, peerId: String, enabled: Boolean): Result<NoteSummary> =
        withContext(Dispatchers.IO) {
            runCatching { vault.setNoteAutoPush(noteId, peerId, enabled) }
        }

    suspend fun getNoteAutoPushPeers(noteId: String): Set<String> = withContext(Dispatchers.IO) {
        val note = runCatching { vault.getNote(noteId) }.getOrNull() ?: return@withContext emptySet()
        note.syncMeta.peers.filterValues { it.autoPush }.keys
    }

    suspend fun pushAutoPeersForNote(noteId: String): Int = withContext(Dispatchers.IO) {
        val note = runCatching { vault.getNote(noteId) }.getOrNull() ?: return@withContext 0
        val autoPeers = note.syncMeta.peers.filterValues { it.autoPush }.keys.toList()
        if (autoPeers.isEmpty()) return@withContext 0
        val activeDevices = listDevices().map { it.deviceId }.toSet()
        var pushed = 0
        for (peerId in autoPeers) {
            if (peerId in activeDevices) {
                val res = sendNote(peerId, noteId)
                if (res.isSuccess) pushed++
            }
        }
        pushed
    }

    suspend fun lock(keepBgWatch: Boolean = false) {
        cancelPairingOffer()
        lastPruneDevicesAtMs = 0L
        val keepAlive = keepBgWatch && hasBgSyncTargets()
        isBgResponderActive = keepAlive
        if (!keepAlive) {
            bgScope.cancel()
            bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            clientMutex.withLock {
                activeClient?.close()
                activeClient = null
                activeRelayUri = ""
            }
            keyStore.clearMemory()
            sweepTempDir()
        }
    }

    override fun close() {
        if (!engineClosed.compareAndSet(false, true)) return
        isBgResponderActive = false
        cancelPairingOffer()
        bgScope.cancel()
        lastPruneDevicesAtMs = 0L
        val clientToClose = activeClient
        activeClient = null
        activeRelayUri = ""
        runCatching { clientToClose?.close() }
        keyStore.clearMemoryImmediate()
        sweepTempDir()
    }

    private fun DeviceCard.toPairedDevice(): PairedDevice = PairedDevice(
        deviceId = deviceId,
        label = label.ifBlank { "已配对设备" },
        platform = platform,
        pairedAt = pairedAt,
    )
}
