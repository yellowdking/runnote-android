package com.yellowdking.runnote.sync

import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.synctool.client.DeliveryMode
import com.yellowdking.synctool.client.SendOptions
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.Manifest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal class SyncDeviceManager(
    private val vault: VaultManager,
    private val keyStore: VaultKeyStore,
    private val engine: SyncEngine,
) {
    private val pruneMutex = Mutex()
    @Volatile
    private var lastPruneDevicesAtMs: Long = 0L

    fun resetPruneThrottle() {
        lastPruneDevicesAtMs = 0L
    }

    internal suspend fun broadcastDeviceRenameBestEffort(newLabel: String) {
        if (!vault.isUnlocked) return
        val client = runCatching { engine.getOrCreateClientInternal() }.getOrNull() ?: return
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
                engine.withClientForDeviceInternal(peer.deviceId) { targetClient ->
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

    suspend fun pruneInactiveDevices(
        force: Boolean = false,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        protectedSenderIds: Set<String>? = null,
    ): Int = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext 0
        if (nowEpochSec < SyncEngine.MIN_VALID_WALL_CLOCK_SEC) return@withContext 0
        if (engine.hasActivePairingSession) return@withContext 0

        pruneMutex.withLock {
            val nowMono = System.currentTimeMillis()
            if (!force && lastPruneDevicesAtMs > 0L && (nowMono - lastPruneDevicesAtMs) < SyncEngine.PRUNE_DEVICES_THROTTLE_MS) {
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
                if ((nowEpochSec - anchorTs) >= SyncEngine.PEER_INACTIVE_RETENTION_SEC) {
                    expiredCandidates.add(dev)
                }
            }
            if (expiredCandidates.isEmpty()) return@withLock 0

            val activeSenders: Set<String> = protectedSenderIds ?: runCatching {
                val client = engine.getOrCreateClientInternal()
                client.listInbox(filterAppId = RelayConfig.SYNCTOOL_APP_ID)
                    .filterNot { ParcelCodec.isProfileControlSchema(it.manifest.schema) || ParcelCodec.isSpaceControlSchema(it.manifest.schema) || ParcelCodec.isLegacyPullSchema(it.manifest.schema) }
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

    internal suspend fun revokeDeviceBestEffort(card: DeviceCard) {
        val revokedViaClient = runCatching {
            engine.withClientForDeviceInternal(card.deviceId) { client ->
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
        keyStore.listDevices().map { it.toPairedDeviceModel() }
    }

    suspend fun revokeDevice(deviceId: String, notifyPeer: Boolean = true): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val card = keyStore.getDevice(deviceId)
            if (notifyPeer && card != null && !card.revoked) {
                runCatching { engine.sharedSpaces.sendDeviceUnpairBestEffort(card.deviceId) }
            }
            if (card != null) {
                revokeDeviceBestEffort(card)
            } else {
                val client = runCatching { engine.getOrCreateClientInternal() }.getOrNull()
                runCatching { client?.revokeDevice(deviceId) }
                keyStore.clearPeerKnownAssets(deviceId)
            }
            runCatching { engine.sharedSpaces.removePeerFromAllSpaces(deviceId) }
            if (vault.isUnlocked) {
                runCatching { vault.clearPeerAutoPush(deviceId) }
            }
            if (!vault.isUnlocked && !engine.hasBgSyncTargets()) {
                engine.lock(keepBgWatch = false)
                vault.clearBgSyncKey()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            engine.rethrowIfOuterCancelledInternal(e)
            Result.failure(Exception(RelayConfig.mapSyncError(e, "移除设备失败"), e))
        }
    }

    private fun DeviceCard.toPairedDeviceModel(): PairedDevice = PairedDevice(
        deviceId = deviceId,
        label = label.ifBlank { "已配对设备" },
        platform = platform,
        pairedAt = pairedAt,
    )
}
