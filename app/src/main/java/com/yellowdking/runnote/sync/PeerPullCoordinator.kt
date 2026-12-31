package com.yellowdking.runnote.sync

import com.yellowdking.runnote.data.IncomingMergeResult
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.synctool.client.DeliveryMode
import com.yellowdking.synctool.client.InboxPreview
import com.yellowdking.synctool.client.SendOptions
import com.yellowdking.synctool.client.SyncClient
import com.yellowdking.synctool.envelope.BlobInput
import com.yellowdking.synctool.envelope.ErrorCode
import com.yellowdking.synctool.envelope.ParcelInput
import com.yellowdking.synctool.envelope.SyncError
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
data class RemoteCatalogItem(
    val id: String = "",
    val title: String = "无标题",
    val type: String = "text",
    val updatedAt: String = "",
    val rev: Int = 1,
    val contentHash: String = "",
    val tags: List<String> = emptyList(),
)

@Serializable
internal data class RemoteCatalogDoc(
    val version: Int = 1,
    val reqId: String = "",
    val deviceId: String = "",
    val deviceLabel: String = "",
    val notes: List<RemoteCatalogItem> = emptyList(),
)

enum class RemoteNoteSyncState { NEW, UPDATED, SYNCED }

data class PeerCatalogEntry(
    val id: String,
    val title: String,
    val type: String,
    val updatedAt: String,
    val contentHash: String,
    val tags: List<String>,
    val syncState: RemoteNoteSyncState,
)

data class PeerCatalogResult(
    val deviceId: String,
    val deviceLabel: String,
    val notes: List<PeerCatalogEntry>,
)

data class PeerPullNotesResult(
    val imported: List<IncomingMergeResult>,
    val skippedCount: Int,
)

private data class PullDoneInfo(
    val senderId: String,
    val sentCount: Int,
    val skippedCount: Int,
)

internal class PeerPullCoordinator(
    private val vault: VaultManager,
    private val keyStore: VaultKeyStore,
    private val tempDir: File,
    private val engine: SyncEngine,
) {
    companion object {
        const val MAX_PULL_BATCH: Int = 50
        const val PULL_REQ_MAX_AGE_SEC: Long = 300L
    }

    private val processingPullIds = ConcurrentHashMap.newKeySet<String>()
    private val catalogWaiters = ConcurrentHashMap<String, CompletableDeferred<RemoteCatalogDoc>>()
    private val catalogTargets = ConcurrentHashMap<String, String>()
    private val activeNotePulls = ConcurrentHashMap<String, String>()
    private val pullDoneMeta = ConcurrentHashMap<String, PullDoneInfo>()
    private val pullImported = ConcurrentHashMap<String, MutableList<IncomingMergeResult>>()
    private val pullSignals = ConcurrentHashMap<String, Channel<Unit>>()

    private fun isTransientSendFailure(err: Throwable?): Boolean {
        if (err is IOException) return true
        if (err is SyncError) {
            return err.code == ErrorCode.ERR_RELAY_UNREACHABLE ||
                err.code == ErrorCode.ERR_PIPE_PEER_TIMEOUT ||
                err.code == ErrorCode.ERR_STREAM_TRUNCATED
        }
        return false
    }

    private suspend fun <T> sendWithTransientRetry(
        targetDeviceId: String,
        block: suspend (SyncClient) -> T,
    ): Result<T> {
        var lastErr: Throwable? = null
        for (attempt in 0..1) {
            val res = runCatching { engine.withClientForDeviceInternal(targetDeviceId, block) }
            if (res.isSuccess) return res
            val err = res.exceptionOrNull()
            lastErr = err
            if (attempt == 0 && isTransientSendFailure(err)) {
                runCatching { engine.resetActiveClientInternal() }
                delay(500L)
                continue
            }
            return res
        }
        return Result.failure(lastErr ?: IllegalStateException("发送失败"))
    }

    internal suspend fun isActivePairedDevice(deviceId: String): Boolean {
        val clean = deviceId.trim().lowercase()
        if (clean.isEmpty()) return false
        val card = keyStore.getDevice(clean) ?: return false
        return !card.revoked
    }

    internal suspend fun sendDeviceUnpairBestEffort(targetDeviceId: String): Boolean {
        val clean = targetDeviceId.trim().lowercase()
        if (clean.isEmpty() || !isActivePairedDevice(clean)) return false
        return runCatching {
            engine.withClientForDeviceInternal(clean) { client ->
                val identity = client.getIdentity()
                val parcel = ParcelCodec.encodeProfileUnpairParcel(identity.deviceId)
                client.sendToDevice(
                    targetDeviceId = clean,
                    parcel = parcel,
                    options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                )
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Inspects inbox previews, handles `device_unpair`, `device_rename`, `runnote.pull.v1`
     * control frames, and any incoming notes belonging to an active `pullReqId`.
     * Returns only regular user-facing inbox previews.
     */
    internal suspend fun processInboxPreviews(
        client: SyncClient,
        previews: List<InboxPreview>,
    ): List<InboxPreview> {
        val userPreviews = ArrayList<InboxPreview>()
        for (preview in previews) {
            val manifest = preview.manifest
            val schema = manifest.schema.trim()
            val senderId = manifest.sender.deviceId.trim().lowercase()
            val inline = manifest.inlinePayload

            // 1. Profile control frames (`device_unpair` / `device_rename`)
            if (ParcelCodec.isProfileControlSchema(schema)) {
                val op = inline?.get("op")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (op == "device_unpair") {
                    val claimedId = inline?.get("deviceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                    if (senderId.isNotEmpty() && (claimedId.isEmpty() || claimedId == senderId)) {
                        burnPreviewBestEffort(client, preview)
                        engine.revokeDevice(senderId, notifyPeer = false)
                    } else {
                        burnPreviewBestEffort(client, preview)
                    }
                    continue
                }
                engine.observeVerifiedSenderManifest(manifest)
                burnPreviewBestEffort(client, preview)
                continue
            }

            // 2. Peer-pull control frames (`runnote.pull.v1`)
            if (ParcelCodec.isPullControlSchema(schema)) {
                if (!processingPullIds.add(preview.itemId)) continue
                try {
                    val op = inline?.get("op")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (manifest.blobs.isEmpty()) {
                        // Zero-blob control frames (`catalog_req`, `note_req`, `pull_done`) already have verified manifest from listInbox!
                        // Dispatch immediately BEFORE ack to cut round-trip latency in half.
                        try {
                            if (senderId.isNotEmpty() && isActivePairedDevice(senderId)) {
                                when (op) {
                                    "catalog_req" -> handleCatalogReq(senderId, inline)
                                    "note_req" -> handleNoteReq(senderId, inline)
                                    "pull_done" -> {
                                        val reqId = inline?.get("reqId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                        val expectedDev = activeNotePulls[reqId]
                                        if (reqId.isNotEmpty() && (expectedDev == null || expectedDev == senderId)) {
                                            pullDoneMeta[reqId] = PullDoneInfo(
                                                senderId = senderId,
                                                sentCount = inline?.get("sentCount")?.jsonPrimitive?.intOrNull ?: 0,
                                                skippedCount = inline?.get("skippedCount")?.jsonPrimitive?.intOrNull ?: 0,
                                            )
                                            pullSignals[reqId]?.trySend(Unit)
                                        }
                                    }
                                }
                            }
                        } finally {
                            burnPreviewBestEffort(client, preview)
                        }
                    } else {
                        val rec = runCatching {
                            client.fetchParcel(
                                itemId = preview.itemId,
                                appId = RelayConfig.SYNCTOOL_APP_ID,
                                autoAck = true,
                            )
                        }.getOrNull() ?: continue
                        try {
                            if (senderId.isEmpty() || !isActivePairedDevice(senderId)) continue
                            when (op) {
                                "catalog_resp" -> {
                                    val reqId = inline?.get("reqId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    val expectedDev = catalogTargets[reqId]
                                    val doc = if (expectedDev == null || expectedDev == senderId) decodeCatalogBlob(rec) else null
                                    if (reqId.isNotEmpty() && doc != null) {
                                        catalogWaiters[reqId]?.complete(doc)
                                    }
                                }
                                "note_batch" -> {
                                    val reqId = inline?.get("reqId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    val expectedDev = activeNotePulls[reqId]
                                    if (reqId.isNotEmpty() && vault.isUnlocked && expectedDev != null && expectedDev == senderId) {
                                        engine.observeVerifiedSenderManifest(rec.manifest)
                                        val batchRes = PeerPullBatchCodec.importNoteBatchParcel(
                                            vault = vault,
                                            received = rec,
                                            senderIsPaired = true,
                                        )
                                        keyStore.recordDeviceTransfer(senderId, System.currentTimeMillis() / 1000L)
                                        if (batchRes.presentAssetIds.isNotEmpty()) {
                                            keyStore.recordPeerKnownAssets(senderId, batchRes.presentAssetIds)
                                        }
                                        val bucket = pullImported.computeIfAbsent(reqId) { ArrayList() }
                                        synchronized(bucket) { bucket.addAll(batchRes.results) }
                                        val isFinal = inline?.get("isFinal")?.jsonPrimitive?.booleanOrNull == true
                                        if (isFinal) {
                                            val totalGot = synchronized(bucket) { bucket.size }
                                            pullDoneMeta[reqId] = PullDoneInfo(
                                                senderId = senderId,
                                                sentCount = inline?.get("sentCount")?.jsonPrimitive?.intOrNull ?: totalGot,
                                                skippedCount = inline?.get("skippedCount")?.jsonPrimitive?.intOrNull ?: 0,
                                            )
                                        }
                                        pullSignals[reqId]?.trySend(Unit)
                                    }
                                }
                            }
                        } finally {
                            ParcelCodec.cleanupReceivedParcel(rec, tempDir)
                        }
                    }
                } finally {
                    processingPullIds.remove(preview.itemId)
                }
                continue
            }

            // 3. Any parcel tagged with `pullReqId` is a peer-pull response and MUST NEVER enter user-facing "待接收"!
            val pullReqId = inline?.get("pullReqId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (pullReqId.isNotEmpty()) {
                if (!processingPullIds.add(preview.itemId)) continue
                try {
                    val expectedPullDev = activeNotePulls[pullReqId]
                    val isActiveMatch = vault.isUnlocked && expectedPullDev != null && (senderId.isEmpty() || expectedPullDev == senderId)
                    if (!isActiveMatch) {
                        burnPreviewBestEffort(client, preview)
                        continue
                    }
                    val rec = runCatching {
                        client.fetchParcel(
                            itemId = preview.itemId,
                            appId = RelayConfig.SYNCTOOL_APP_ID,
                            autoAck = false,
                        )
                    }.getOrNull()
                    if (rec != null) {
                        try {
                            engine.observeVerifiedSenderManifest(rec.manifest)
                            val paired = isActivePairedDevice(senderId)
                            val merged = ParcelCodec.importReceivedParcel(
                                vault = vault,
                                received = rec,
                                deleteTempFiles = true,
                                rootTempDir = tempDir,
                                senderIsPaired = paired,
                            )
                            if (merged != null) {
                                runCatching { client.ackItem(preview.itemId) }
                                if (paired && senderId.isNotEmpty()) {
                                    keyStore.recordDeviceTransfer(senderId, System.currentTimeMillis() / 1000L)
                                }
                                val bucket = pullImported.computeIfAbsent(pullReqId) { ArrayList() }
                                synchronized(bucket) { bucket.add(merged) }
                                pullSignals[pullReqId]?.trySend(Unit)
                            }
                        } finally {
                            ParcelCodec.cleanupReceivedParcel(rec, tempDir)
                        }
                    }
                } finally {
                    processingPullIds.remove(preview.itemId)
                }
                continue
            }

            // 4. Regular user inbox note
            engine.observeVerifiedSenderManifest(manifest)
            userPreviews.add(preview)
        }
        return userPreviews
    }

    private suspend fun burnPreviewBestEffort(client: SyncClient, preview: InboxPreview) {
        runCatching {
            if (preview.manifest.blobs.isEmpty()) {
                keyStore.markSeenMsgId(preview.manifest.msgId, preview.manifest.createdAt, System.currentTimeMillis() / 1000L)
                client.ackItem(preview.itemId)
            } else {
                val rec = client.fetchParcel(
                    itemId = preview.itemId,
                    appId = RelayConfig.SYNCTOOL_APP_ID,
                    autoAck = true,
                )
                ParcelCodec.cleanupReceivedParcel(rec, tempDir)
            }
        }
    }

    private suspend fun handleCatalogReq(senderId: String, inline: kotlinx.serialization.json.JsonObject?) {
        val reqId = inline?.get("reqId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(64)
        if (reqId.isEmpty()) return
        val reqTs = inline?.get("requestedAt")?.jsonPrimitive?.longOrNull ?: 0L
        val nowSec = System.currentTimeMillis() / 1000L
        if (reqTs > 0L && (nowSec - reqTs) > PULL_REQ_MAX_AGE_SEC) return
        if (!vault.hasBgSyncAccess) return

        val notes = runCatching { vault.bgListPullableCatalog() }.getOrNull() ?: return
        val items = notes.map { s ->
            RemoteCatalogItem(
                id = s.id,
                title = s.title.ifBlank { "无标题" }.take(120),
                type = s.type.ifBlank { "text" },
                updatedAt = s.updatedAt,
                rev = s.rev,
                contentHash = s.contentHash,
                tags = s.tags.take(16),
            )
        }

        val sendRes = sendWithTransientRetry(senderId) { targetClient ->
            val identity = targetClient.getIdentity()
            val doc = RemoteCatalogDoc(
                version = 1,
                reqId = reqId,
                deviceId = identity.deviceId,
                deviceLabel = identity.label.ifBlank { RelayConfig.DEFAULT_DEVICE_LABEL },
                notes = items,
            )
            val docBytes = RunNoteJson.encodeToString(doc).toByteArray(StandardCharsets.UTF_8)
            val payload = buildJsonObject {
                put("op", "catalog_resp")
                put("reqId", reqId)
                put("respondedAt", System.currentTimeMillis() / 1000L)
                put("noteCount", items.size)
            }
            val parcel = ParcelInput(
                appId = RelayConfig.SYNCTOOL_APP_ID,
                schema = RelayConfig.SYNCTOOL_PULL_SCHEMA,
                inlinePayload = payload,
                blobs = listOf(
                    BlobInput(
                        role = "catalog",
                        name = "catalog.json",
                        mime = "application/json",
                        opener = { ByteArrayInputStream(docBytes) to docBytes.size.toLong() },
                    )
                ),
            )
            targetClient.sendToDevice(
                targetDeviceId = senderId,
                parcel = parcel,
                options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
            )
        }
        val err = sendRes.exceptionOrNull()
        if (err is SyncError && err.code == ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
            engine.handlePeerTokenRevoked(senderId)
        }
    }

    private suspend fun handleNoteReq(senderId: String, inline: kotlinx.serialization.json.JsonObject?) {
        val reqId = inline?.get("reqId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(64)
        val rawIds = inline?.get("noteIds") as? JsonArray ?: return
        if (reqId.isEmpty()) return
        val reqTs = inline["requestedAt"]?.jsonPrimitive?.longOrNull ?: 0L
        val nowSec = System.currentTimeMillis() / 1000L
        if (reqTs > 0L && (nowSec - reqTs) > PULL_REQ_MAX_AGE_SEC) return
        if (!vault.hasBgSyncAccess) return

        val noteIds = rawIds.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .take(MAX_PULL_BATCH)
        if (noteIds.isEmpty()) return

        val cleanPeerId = senderId.trim().lowercase()
        val knownAssets = keyStore.getPeerKnownAssets(cleanPeerId)
        val plan = PeerPullBatchCodec.buildNoteBatchPlan(
            noteIds = noteIds,
            noteLoader = { nid -> runCatching { vault.bgGetPullableNote(nid) }.getOrNull() },
            assetLoader = { aid -> runCatching { vault.bgGetAssetBytes(aid) }.getOrNull() },
            knownAssetIds = knownAssets,
        )

        if (plan.chunks.isEmpty()) {
            sendWithTransientRetry(cleanPeerId) { targetClient ->
                val donePayload = buildJsonObject {
                    put("op", "pull_done")
                    put("reqId", reqId)
                    put("sentCount", 0)
                    put("skippedCount", plan.skippedCount)
                    put("respondedAt", System.currentTimeMillis() / 1000L)
                }
                targetClient.sendToDevice(
                    targetDeviceId = cleanPeerId,
                    parcel = ParcelInput(
                        appId = RelayConfig.SYNCTOOL_APP_ID,
                        schema = RelayConfig.SYNCTOOL_PULL_SCHEMA,
                        inlinePayload = donePayload,
                        blobs = emptyList(),
                    ),
                    options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                )
            }
            return
        }

        var sentTotal = 0
        var skippedCount = plan.skippedCount
        val batchTotal = plan.chunks.size
        for ((bIdx, chunk) in plan.chunks.withIndex()) {
            if (!isActivePairedDevice(cleanPeerId)) return
            val isFinal = bIdx == (batchTotal - 1)
            val nextSent = sentTotal + chunk.items.size
            val parcel = PeerPullBatchCodec.encodeBatchParcel(
                reqId = reqId,
                chunk = chunk,
                batchIndex = bIdx,
                batchTotal = batchTotal,
                sentCountAfter = nextSent,
                skippedCount = skippedCount,
                isFinal = isFinal,
            )
            val sendRes = sendWithTransientRetry(cleanPeerId) { targetClient ->
                targetClient.sendToDevice(
                    targetDeviceId = cleanPeerId,
                    parcel = parcel,
                    options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                )
            }
            if (sendRes.isSuccess) {
                sentTotal = nextSent
                keyStore.recordDeviceTransfer(cleanPeerId, System.currentTimeMillis() / 1000L)
            } else {
                val err = sendRes.exceptionOrNull()
                if (err is SyncError && err.code == ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
                    engine.handlePeerTokenRevoked(cleanPeerId)
                    return
                }
                skippedCount += chunk.items.size
            }
        }
        if (plan.allAssetIds.isNotEmpty() && sentTotal > 0) {
            keyStore.recordPeerKnownAssets(cleanPeerId, plan.allAssetIds)
        }
    }

    private fun decodeCatalogBlob(rec: com.yellowdking.synctool.envelope.ReceivedParcel): RemoteCatalogDoc? {
        for (blob in rec.blobs) {
            if (blob.safeName.endsWith(".json", ignoreCase = true)) {
                val raw = runCatching { blob.readBytesVerified(maxBytes = 8 * 1024 * 1024) }.getOrNull() ?: continue
                val parsed = runCatching {
                    RunNoteJson.decodeFromString(RemoteCatalogDoc.serializer(), String(raw, StandardCharsets.UTF_8))
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    suspend fun fetchPeerCatalog(
        deviceId: String,
        timeoutMs: Long = 25_000L,
    ): Result<PeerCatalogResult> = withContext(Dispatchers.IO) {
        val cleanId = deviceId.trim().lowercase()
        if (cleanId.isEmpty() || !isActivePairedDevice(cleanId)) {
            return@withContext Result.failure(IllegalStateException("设备未配对或已被移除"))
        }
        val reqId = UUID.randomUUID().toString().replace("-", "").take(24)
        val deferred = CompletableDeferred<RemoteCatalogDoc>()
        catalogWaiters[reqId] = deferred
        catalogTargets[reqId] = cleanId
        try {
            val sendRes = sendWithTransientRetry(cleanId) { client ->
                val payload = buildJsonObject {
                    put("op", "catalog_req")
                    put("reqId", reqId)
                    put("requestedAt", System.currentTimeMillis() / 1000L)
                }
                client.sendToDevice(
                    targetDeviceId = cleanId,
                    parcel = ParcelInput(
                        appId = RelayConfig.SYNCTOOL_APP_ID,
                        schema = RelayConfig.SYNCTOOL_PULL_SCHEMA,
                        inlinePayload = payload,
                        blobs = emptyList(),
                    ),
                    options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                )
            }
            if (sendRes.isFailure) {
                val err = sendRes.exceptionOrNull()
                if (err is SyncError && err.code == ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
                    engine.handlePeerTokenRevoked(cleanId)
                    return@withContext Result.failure(IllegalStateException("对方已解除配对，请重新配对"))
                }
                return@withContext Result.failure(Exception(RelayConfig.mapSyncError(err, "请求对方目录失败"), err))
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            var doc: RemoteCatalogDoc? = null
            while (System.currentTimeMillis() < deadline) {
                doc = withTimeoutOrNull(2_500L) { deferred.await() }
                if (doc != null) break
                if (!vault.isUnlocked) return@withContext Result.failure(IllegalStateException("请先解锁"))
                runCatching { engine.pollInboxControlsOnly() }
                if (deferred.isCompleted) {
                    doc = deferred.await()
                    break
                }
            }
            val finalDoc = doc ?: return@withContext Result.failure(IllegalStateException("对方未在线或未启动润记"))

            val localById = runCatching {
                vault.listNotes().associateBy { it.id }
            }.getOrDefault(emptyMap())

            val entries = finalDoc.notes.map { n ->
                val local = localById[n.id]
                val state = when {
                    local == null -> RemoteNoteSyncState.NEW
                    (n.contentHash.isNotEmpty() && (
                        local.contentHash == n.contentHash ||
                            local.syncedPeers.any { it.lastSyncedHash == n.contentHash || it.peerLastHash == n.contentHash }
                        )) ||
                        (n.updatedAt.isNotEmpty() && local.updatedAt == n.updatedAt && local.rev == n.rev) ->
                        RemoteNoteSyncState.SYNCED
                    else -> RemoteNoteSyncState.UPDATED
                }
                PeerCatalogEntry(
                    id = n.id,
                    title = n.title.ifBlank { "无标题" },
                    type = n.type.ifBlank { "text" },
                    updatedAt = n.updatedAt,
                    contentHash = n.contentHash,
                    tags = n.tags,
                    syncState = state,
                )
            }
            Result.success(
                PeerCatalogResult(
                    deviceId = cleanId,
                    deviceLabel = finalDoc.deviceLabel.ifBlank { keyStore.getDevice(cleanId)?.label ?: "已配对设备" },
                    notes = entries,
                )
            )
        } finally {
            catalogWaiters.remove(reqId)
            catalogTargets.remove(reqId)
        }
    }

    suspend fun pullPeerNotes(
        deviceId: String,
        noteIds: List<String>,
        timeoutMs: Long = 60_000L,
    ): Result<PeerPullNotesResult> = withContext(Dispatchers.IO) {
        val cleanId = deviceId.trim().lowercase()
        val cleanNoteIds = noteIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_PULL_BATCH)
        if (cleanId.isEmpty() || !isActivePairedDevice(cleanId)) {
            return@withContext Result.failure(IllegalStateException("设备未配对或已被移除"))
        }
        if (cleanNoteIds.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("请选择要获取的笔记"))
        }

        val reqId = UUID.randomUUID().toString().replace("-", "").take(24)
        val signal = Channel<Unit>(Channel.CONFLATED)
        activeNotePulls[reqId] = cleanId
        pullImported[reqId] = ArrayList()
        pullSignals[reqId] = signal
        try {
            val sendRes = sendWithTransientRetry(cleanId) { client ->
                val payload = buildJsonObject {
                    put("op", "note_req")
                    put("reqId", reqId)
                    put("noteIds", buildJsonArray { cleanNoteIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    put("requestedAt", System.currentTimeMillis() / 1000L)
                }
                client.sendToDevice(
                    targetDeviceId = cleanId,
                    parcel = ParcelInput(
                        appId = RelayConfig.SYNCTOOL_APP_ID,
                        schema = RelayConfig.SYNCTOOL_PULL_SCHEMA,
                        inlinePayload = payload,
                        blobs = emptyList(),
                    ),
                    options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                )
            }
            if (sendRes.isFailure) {
                val err = sendRes.exceptionOrNull()
                if (err is SyncError && err.code == ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
                    engine.handlePeerTokenRevoked(cleanId)
                    return@withContext Result.failure(IllegalStateException("对方已解除配对，请重新配对"))
                }
                return@withContext Result.failure(Exception(RelayConfig.mapSyncError(err, "获取笔记失败"), err))
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val signaled = withTimeoutOrNull(2_500L) { signal.receive() } != null
                if (!vault.isUnlocked) return@withContext Result.failure(IllegalStateException("请先解锁"))
                val done = pullDoneMeta[reqId]
                val bucket = pullImported[reqId]
                val got = if (bucket != null) synchronized(bucket) { bucket.size } else 0
                if (done != null && got >= done.sentCount) break
                if (!signaled) {
                    runCatching { engine.pollInboxControlsOnly() }
                    val done2 = pullDoneMeta[reqId]
                    val got2 = if (bucket != null) synchronized(bucket) { bucket.size } else 0
                    if (done2 != null && got2 >= done2.sentCount) break
                }
            }

            val bucket = pullImported.remove(reqId)
            val imported = if (bucket != null) synchronized(bucket) { bucket.toList() } else emptyList()
            val done = pullDoneMeta.remove(reqId)
            if (done == null && imported.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("获取超时，对方可能已离线"))
            }
            Result.success(
                PeerPullNotesResult(
                    imported = imported,
                    skippedCount = done?.skippedCount ?: 0,
                )
            )
        } finally {
            activeNotePulls.remove(reqId)
            pullDoneMeta.remove(reqId)
            pullImported.remove(reqId)
            pullSignals.remove(reqId)?.close()
        }
    }
}
