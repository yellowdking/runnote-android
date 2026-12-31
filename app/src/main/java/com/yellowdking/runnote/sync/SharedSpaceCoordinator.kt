package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.synctool.client.DeliveryMode
import com.yellowdking.synctool.client.InboxPreview
import com.yellowdking.synctool.client.SendOptions
import com.yellowdking.synctool.client.SyncClient
import com.yellowdking.synctool.envelope.ErrorCode
import com.yellowdking.synctool.envelope.ParcelInput
import com.yellowdking.synctool.envelope.SyncError
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class SharedSpaceMember(
    val deviceId: String = "",
    val label: String = "已配对设备",
    val platform: String = "",
    val status: String = "pending", // "pending" | "active"
    val updatedAt: Long = 0L,
)

@Serializable
data class SharedSpaceRecord(
    val id: String = "",
    val name: String = "共享空间",
    val color: String = "#4B8B78",
    val ownerDeviceId: String = "",
    val createdAt: Long = 0L,
    val members: Map<String, SharedSpaceMember> = emptyMap(),
)

@Serializable
data class IncomingSpaceInvite(
    val spaceId: String = "",
    val name: String = "共享空间",
    val color: String = "#4B8B78",
    val fromDeviceId: String = "",
    val fromLabel: String = "已配对设备",
    val fromPlatform: String = "",
    val receivedAt: Long = 0L,
)

data class SpaceEvent(
    val kind: String,
    val spaceId: String = "",
)

data class SpacesSnapshot(
    val spaces: List<SharedSpaceRecord>,
    val invites: List<IncomingSpaceInvite>,
)

internal class SharedSpaceCoordinator(
    private val vault: VaultManager,
    private val keyStore: VaultKeyStore,
    private val tempDir: File,
    private val engine: SyncEngine,
) {
    companion object {
        const val SPACE_ID_PREFIX: String = "space_"
        private val SPACE_ID_RE = Regex("^space_[a-f0-9]{12,32}$")
        private const val MAX_MANIFEST_ENTRIES = 500
        private val COLOR_KEY_TO_HEX = mapOf(
            "jade" to "#4B8B78",
            "slate" to "#5B7C99",
            "amber" to "#B87A56",
            "rose" to "#9B6B7A",
            "plum" to "#7C6FA0",
        )
        private val RNG = SecureRandom()

        fun isValidSpaceId(raw: String?): Boolean =
            SPACE_ID_RE.matches(raw?.trim()?.lowercase().orEmpty())

        fun normalizeColorHex(raw: String?): String {
            val v = raw?.trim().orEmpty()
            if (v.isEmpty()) return "#4B8B78"
            COLOR_KEY_TO_HEX[v.lowercase()]?.let { return it }
            return if (v.startsWith("#") && (v.length == 7 || v.length == 4)) v else "#4B8B78"
        }

        private fun newSpaceId(): String {
            val bytes = ByteArray(8)
            RNG.nextBytes(bytes)
            return SPACE_ID_PREFIX + bytes.joinToString("") { "%02x".format(it) }
        }
    }

    private val processingIds = ConcurrentHashMap.newKeySet<String>()
    private val _spaceEvents = MutableSharedFlow<SpaceEvent>(extraBufferCapacity = 32)
    val spaceEvents: SharedFlow<SpaceEvent> = _spaceEvents.asSharedFlow()

    private fun isTransient(err: Throwable?): Boolean {
        if (err is IOException) return true
        if (err is SyncError) {
            return err.code == ErrorCode.ERR_RELAY_UNREACHABLE ||
                err.code == ErrorCode.ERR_PIPE_PEER_TIMEOUT ||
                err.code == ErrorCode.ERR_STREAM_TRUNCATED
        }
        return false
    }

    private suspend fun <T> sendWithRetry(
        targetDeviceId: String,
        block: suspend (SyncClient) -> T,
    ): Result<T> {
        var lastErr: Throwable? = null
        for (attempt in 0..1) {
            val res = runCatching { engine.withClientForDeviceInternal(targetDeviceId, block) }
            if (res.isSuccess) return res
            val err = res.exceptionOrNull()
            lastErr = err
            if (err is SyncError && err.code == ErrorCode.ERR_UNAUTHORIZED_TOKEN) {
                engine.handlePeerTokenRevoked(targetDeviceId)
                return res
            }
            if (attempt == 0 && isTransient(err)) {
                engine.evictIdleClientConnectionsInternal()
                delay(500L)
                continue
            }
            return res
        }
        return Result.failure(lastErr ?: IllegalStateException("发送失败"))
    }

    private suspend fun sendSpaceFrame(
        targetDeviceId: String,
        payload: JsonObject,
    ): Result<Unit> = sendWithRetry(targetDeviceId) { client ->
        client.sendToDevice(
            targetDeviceId = targetDeviceId,
            parcel = ParcelInput(
                appId = RelayConfig.SYNCTOOL_APP_ID,
                schema = RelayConfig.SYNCTOOL_SPACE_SCHEMA,
                inlinePayload = payload,
                blobs = emptyList(),
            ),
            options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
        )
        Unit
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

    internal suspend fun removePeerFromAllSpaces(peerId: String) {
        keyStore.removePeerFromSpaces(peerId)
    }

    private suspend fun localDeviceId(): String = runCatching {
        engine.getOrCreateClientInternal().getIdentity().deviceId.trim().lowercase()
    }.getOrDefault("")

    suspend fun listSpaces(): SpacesSnapshot = withContext(Dispatchers.IO) {
        val (rawSpaces, rawInvites) = keyStore.getSpacesSnapshot()
        val activeDevices = keyStore.listDevices().associateBy { it.deviceId.trim().lowercase() }
        val enrichedSpaces = rawSpaces.values.map { sp ->
            if (vault.isUnlocked) {
                runCatching { vault.ensureSpaceNotebook(sp.id, sp.name, normalizeColorHex(sp.color)) }
            }
            val cleanMembers = LinkedHashMap<String, SharedSpaceMember>()
            for ((pid, m) in sp.members) {
                val cleanPid = pid.trim().lowercase()
                val card = activeDevices[cleanPid] ?: continue
                cleanMembers[cleanPid] = m.copy(
                    deviceId = cleanPid,
                    label = card.label.ifBlank { m.label },
                    platform = card.platform.ifBlank { m.platform },
                )
            }
            sp.copy(color = normalizeColorHex(sp.color), members = cleanMembers)
        }.sortedByDescending { it.createdAt }

        val enrichedInvites = rawInvites.values.mapNotNull { inv ->
            val fromId = inv.fromDeviceId.trim().lowercase()
            val card = activeDevices[fromId] ?: return@mapNotNull null
            inv.copy(
                color = normalizeColorHex(inv.color),
                fromDeviceId = fromId,
                fromLabel = card.label.ifBlank { inv.fromLabel },
                fromPlatform = card.platform.ifBlank { inv.fromPlatform },
            )
        }.sortedByDescending { it.receivedAt }
        SpacesSnapshot(enrichedSpaces, enrichedInvites)
    }

    suspend fun createSpace(
        name: String,
        color: String = "#4B8B78",
        deviceIds: List<String> = emptyList(),
    ): Result<SharedSpaceRecord> = withContext(Dispatchers.IO) {
        val cleanName = name.trim().take(48)
        if (cleanName.isEmpty()) return@withContext Result.failure(IllegalArgumentException("请输入空间名称"))
        val sid = newSpaceId()
        val hexColor = normalizeColorHex(color)
        val now = System.currentTimeMillis() / 1000L
        val ownerId = localDeviceId()
        val rec = SharedSpaceRecord(
            id = sid,
            name = cleanName,
            color = hexColor,
            ownerDeviceId = ownerId,
            createdAt = now,
            members = emptyMap(),
        )
        if (vault.isUnlocked) {
            vault.ensureSpaceNotebook(sid, cleanName, hexColor)
        }
        keyStore.putSharedSpace(rec)
        if (deviceIds.isNotEmpty()) {
            inviteToSpace(sid, deviceIds)
        }
        val latest = keyStore.getSharedSpace(sid) ?: rec
        _spaceEvents.tryEmit(SpaceEvent("space_updated", sid))
        Result.success(latest)
    }

    suspend fun inviteToSpace(spaceId: String, deviceIds: List<String>): Result<Int> = withContext(Dispatchers.IO) {
        val sid = spaceId.trim().lowercase()
        val rec = keyStore.getSharedSpace(sid)
            ?: return@withContext Result.failure(IllegalStateException("找不到该共享空间"))
        val members = LinkedHashMap(rec.members)
        val now = System.currentTimeMillis() / 1000L
        var invited = 0
        var lastErr: Throwable? = null
        for (rawDid in deviceIds.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()) {
            if (!isActivePairedDevice(rawDid)) continue
            if (members[rawDid]?.status == "active") continue
            val res = sendSpaceFrame(
                rawDid,
                buildJsonObject {
                    put("op", "space_invite")
                    put("spaceId", sid)
                    put("name", rec.name)
                    put("color", normalizeColorHex(rec.color))
                    put("sentAt", now)
                },
            )
            if (res.isSuccess) {
                val card = keyStore.getDevice(rawDid)
                members[rawDid] = SharedSpaceMember(
                    deviceId = rawDid,
                    label = card?.label?.ifBlank { null } ?: "已配对设备",
                    platform = card?.platform.orEmpty(),
                    status = "pending",
                    updatedAt = now,
                )
                invited++
            } else {
                lastErr = res.exceptionOrNull()
            }
        }
        keyStore.putSharedSpace(rec.copy(members = members))
        if (invited == 0 && lastErr != null) {
            return@withContext Result.failure(Exception(RelayConfig.mapSyncError(lastErr, "发送邀请失败"), lastErr))
        }
        _spaceEvents.tryEmit(SpaceEvent("space_updated", sid))
        Result.success(invited)
    }

    suspend fun respondSpaceInvite(spaceId: String, accept: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val sid = spaceId.trim().lowercase()
        val inv = keyStore.removeIncomingSpaceInvite(sid)
            ?: return@withContext Result.failure(IllegalStateException("邀请已失效"))
        val fromId = inv.fromDeviceId.trim().lowercase()
        if (!isActivePairedDevice(fromId)) {
            return@withContext Result.failure(IllegalStateException("对方设备未配对或已移除"))
        }
        val now = System.currentTimeMillis() / 1000L
        if (!accept) {
            sendSpaceFrame(
                fromId,
                buildJsonObject {
                    put("op", "space_decline")
                    put("spaceId", sid)
                    put("sentAt", now)
                },
            )
            _spaceEvents.tryEmit(SpaceEvent("space_updated", sid))
            return@withContext Result.success(false)
        }
        val sendRes = sendSpaceFrame(
            fromId,
            buildJsonObject {
                put("op", "space_accept")
                put("spaceId", sid)
                put("sentAt", now)
            },
        )
        if (sendRes.isFailure) {
            keyStore.putIncomingSpaceInvite(inv)
            val err = sendRes.exceptionOrNull()
            return@withContext Result.failure(Exception(RelayConfig.mapSyncError(err, "同意加入失败"), err))
        }
        val hexColor = normalizeColorHex(inv.color)
        val card = keyStore.getDevice(fromId)
        val existing = keyStore.getSharedSpace(sid)
        val members = LinkedHashMap(existing?.members.orEmpty())
        members[fromId] = SharedSpaceMember(
            deviceId = fromId,
            label = card?.label?.ifBlank { null } ?: inv.fromLabel,
            platform = card?.platform?.ifBlank { null } ?: inv.fromPlatform,
            status = "active",
            updatedAt = now,
        )
        val rec = (existing ?: SharedSpaceRecord(
            id = sid,
            name = inv.name.take(48).ifBlank { "共享空间" },
            color = hexColor,
            ownerDeviceId = fromId,
            createdAt = now,
        )).copy(members = members)
        if (vault.isUnlocked) {
            vault.ensureSpaceNotebook(sid, rec.name, hexColor)
        }
        keyStore.putSharedSpace(rec)
        _spaceEvents.tryEmit(SpaceEvent("space_joined", sid))
        reconcileSpaces(spaceId = sid)
        Result.success(true)
    }

    suspend fun leaveSpace(spaceId: String, targetDeviceId: String = ""): Result<Unit> = withContext(Dispatchers.IO) {
        val sid = spaceId.trim().lowercase()
        val rec = keyStore.getSharedSpace(sid) ?: return@withContext Result.success(Unit)
        val now = System.currentTimeMillis() / 1000L
        val target = targetDeviceId.trim().lowercase()
        if (target.isNotEmpty()) {
            val members = LinkedHashMap(rec.members)
            members.remove(target)
            keyStore.putSharedSpace(rec.copy(members = members))
            if (isActivePairedDevice(target)) {
                sendSpaceFrame(
                    target,
                    buildJsonObject {
                        put("op", "space_leave")
                        put("spaceId", sid)
                        put("removed", true)
                        put("sentAt", now)
                    },
                )
            }
            _spaceEvents.tryEmit(SpaceEvent("space_updated", sid))
            return@withContext Result.success(Unit)
        }
        for (pid in rec.members.keys) {
            if (isActivePairedDevice(pid)) {
                sendSpaceFrame(
                    pid,
                    buildJsonObject {
                        put("op", "space_leave")
                        put("spaceId", sid)
                        put("removed", false)
                        put("sentAt", now)
                    },
                )
            }
        }
        keyStore.deleteSharedSpace(sid)
        _spaceEvents.tryEmit(SpaceEvent("space_left", sid))
        Result.success(Unit)
    }

    suspend fun pushSpaceNote(
        noteId: String,
        targetPeerIds: Set<String>? = null,
    ): Int = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext 0
        val note = runCatching { vault.getNote(noteId) }.getOrNull() ?: return@withContext 0
        val sid = note.notebookId?.trim()?.lowercase().orEmpty()
        if (!isValidSpaceId(sid)) return@withContext 0
        if (NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null) return@withContext 0
        val rec = keyStore.getSharedSpace(sid) ?: return@withContext 0
        val activePeers = rec.members.values
            .filter { it.status == "active" }
            .map { it.deviceId.trim().lowercase() }
            .filter { isActivePairedDevice(it) && (targetPeerIds == null || it in targetPeerIds) }
        if (activePeers.isEmpty()) return@withContext 0

        val ocrText = runCatching { vault.getNoteOcrText(noteId) }.getOrDefault("")
        val myId = localDeviceId()
        var pushed = 0
        for (pid in activePeers) {
            val knownAssets = keyStore.getPeerKnownAssets(pid)
            val encoded = ParcelCodec.encodeNoteParcel(
                note = note,
                ocrText = ocrText,
                originDeviceId = myId,
                assetMetaProbe = { aid -> vault.resolveExistingAssetMime(aid, note) },
                assetLoader = { aid -> runCatching { vault.getAssetBytes(aid) }.getOrNull() },
                knownAssetIds = knownAssets,
            )
            val baseInline = encoded.parcelInput.inlinePayload ?: buildJsonObject {}
            val spaceInline = buildJsonObject {
                for ((k, v) in baseInline) put(k, v)
                put("op", "space_note")
                put("spaceId", sid)
                put("trashed", note.trashed)
            }
            val spaceParcel = encoded.parcelInput.copy(
                schema = RelayConfig.SYNCTOOL_SPACE_SCHEMA,
                inlinePayload = spaceInline,
            )
            val res = sendWithRetry(pid) { targetClient ->
                targetClient.sendToDevice(
                    targetDeviceId = pid,
                    parcel = spaceParcel,
                    options = SendOptions(deliveryMode = DeliveryMode.SPOOL),
                )
            }
            if (res.isSuccess) {
                pushed++
                keyStore.recordDeviceTransfer(pid, System.currentTimeMillis() / 1000L)
                val noteAssets = encoded.inlineMeta.allAssetIds
                if (noteAssets.isNotEmpty()) {
                    keyStore.recordPeerKnownAssets(pid, noteAssets)
                }
                val card = keyStore.getDevice(pid)
                runCatching {
                    vault.recordNoteSynced(
                        noteId = noteId,
                        peerId = pid,
                        peerLabel = card?.label?.ifBlank { null } ?: "已配对设备",
                        peerPlatform = card?.platform.orEmpty(),
                        syncedHash = encoded.inlineMeta.localContentHash.ifBlank { encoded.inlineMeta.contentHash },
                        peerLastHash = encoded.inlineMeta.contentHash,
                        syncedRev = encoded.inlineMeta.rev,
                        localDeviceId = myId,
                        syncedAssetIds = noteAssets,
                    )
                }
            } else {
                DiagLogger.recordError("SYNC-SPACE-PUSH", "空间推送失败 space=${sid.take(12)}", res.exceptionOrNull())
            }
        }
        pushed
    }

    suspend fun reconcileSpaces(
        spaceId: String? = null,
        targetPeerIds: Set<String>? = null,
        reply: Boolean = false,
    ): Int = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext 0
        val (spaces, _) = keyStore.getSpacesSnapshot()
        val sids = if (!spaceId.isNullOrBlank()) listOf(spaceId.trim().lowercase()) else spaces.keys.toList()
        var sent = 0
        val now = System.currentTimeMillis() / 1000L
        for (sid in sids) {
            val rec = spaces[sid] ?: continue
            val peers = rec.members.values
                .filter { it.status == "active" }
                .map { it.deviceId.trim().lowercase() }
                .filter { isActivePairedDevice(it) && (targetPeerIds == null || it in targetPeerIds) }
            if (peers.isEmpty()) continue
            val entries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)
            val payload = buildJsonObject {
                put("op", "space_manifest")
                put("spaceId", sid)
                put("reply", reply)
                put("sentAt", now)
                put(
                    "entries",
                    buildJsonArray {
                        for (e in entries) {
                            add(
                                buildJsonObject {
                                    put("id", e.id)
                                    put("contentHash", e.contentHash)
                                    put("updatedAt", e.updatedAt)
                                    put("trashed", e.trashed)
                                }
                            )
                        }
                    },
                )
            }
            for (pid in peers) {
                if (sendSpaceFrame(pid, payload).isSuccess) sent++
            }
        }
        sent
    }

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

            // 1. Profile control frames
            if (ParcelCodec.isProfileControlSchema(schema)) {
                val op = inline?.get("op")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (op == "device_unpair") {
                    val claimedId = inline?.get("deviceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                    burnPreviewBestEffort(client, preview)
                    if (senderId.isNotEmpty() && (claimedId.isEmpty() || claimedId == senderId)) {
                        engine.revokeDevice(senderId, notifyPeer = false)
                    }
                    continue
                }
                engine.observeVerifiedSenderManifest(manifest)
                burnPreviewBestEffort(client, preview)
                continue
            }

            // 2. Shared Space frames (`runnote.space.v1`)
            if (ParcelCodec.isSpaceControlSchema(schema)) {
                if (!vault.isUnlocked) continue
                if (!processingIds.add(preview.itemId)) continue
                val op = inline?.get("op")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (manifest.blobs.isEmpty()) {
                    engine.bgScopeInternal.launch {
                        try {
                            if (senderId.isNotEmpty() && isActivePairedDevice(senderId)) {
                                handleZeroBlobSpaceOp(op, senderId, manifest.sender.label, manifest.sender.platform.orEmpty(), inline)
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            DiagLogger.recordError("SYNC-SPACE-OP", "处理 $op 失败", t)
                        } finally {
                            withContext(NonCancellable) { burnPreviewBestEffort(client, preview) }
                            processingIds.remove(preview.itemId)
                        }
                    }
                } else {
                    try {
                        val rec = runCatching {
                            client.fetchParcel(
                                itemId = preview.itemId,
                                appId = RelayConfig.SYNCTOOL_APP_ID,
                                autoAck = true,
                            )
                        }.onFailure { DiagLogger.recordError("SYNC-SPACE-FETCH", "拉取空间笔记失败", it) }.getOrNull() ?: continue
                        try {
                            if (senderId.isNotEmpty() && isActivePairedDevice(senderId) && op == "space_note") {
                                handleIncomingSpaceNote(senderId, rec, inline)
                            }
                        } finally {
                            ParcelCodec.cleanupReceivedParcel(rec, tempDir)
                        }
                    } finally {
                        processingIds.remove(preview.itemId)
                    }
                }
                continue
            }

            // 3. Silently burn stale legacy peer-pull items so they never pollute inbox
            if (ParcelCodec.isLegacyPullSchema(schema) || !inline?.get("pullReqId")?.jsonPrimitive?.contentOrNull.isNullOrBlank()) {
                burnPreviewBestEffort(client, preview)
                continue
            }

            // 4. Regular user inbox note
            engine.observeVerifiedSenderManifest(manifest)
            userPreviews.add(preview)
        }
        return userPreviews
    }

    private suspend fun handleZeroBlobSpaceOp(
        op: String,
        senderId: String,
        senderLabel: String,
        senderPlatform: String,
        inline: JsonObject?,
    ) {
        val sid = inline?.get("spaceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (!isValidSpaceId(sid)) return
        val now = System.currentTimeMillis() / 1000L
        when (op) {
            "space_invite" -> {
                val name = inline?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.take(48)?.ifBlank { null } ?: "共享空间"
                val color = normalizeColorHex(inline?.get("color")?.jsonPrimitive?.contentOrNull)
                val existing = keyStore.getSharedSpace(sid)
                if (existing != null) {
                    val members = LinkedHashMap(existing.members)
                    members[senderId] = SharedSpaceMember(senderId, senderLabel.ifBlank { "已配对设备" }, senderPlatform, "active", now)
                    keyStore.putSharedSpace(existing.copy(members = members))
                    sendSpaceFrame(senderId, buildJsonObject { put("op", "space_accept"); put("spaceId", sid); put("sentAt", now) })
                    _spaceEvents.tryEmit(SpaceEvent("member_joined", sid))
                } else {
                    keyStore.putIncomingSpaceInvite(
                        IncomingSpaceInvite(sid, name, color, senderId, senderLabel.ifBlank { "已配对设备" }, senderPlatform, now)
                    )
                    DiagLogger.record("SYNC-SPACE-INVITE", "收到空间邀请", "space=${sid.take(12)}", level = "INFO")
                    _spaceEvents.tryEmit(SpaceEvent("invite", sid))
                }
            }
            "space_accept" -> {
                val existing = keyStore.getSharedSpace(sid) ?: return
                val members = LinkedHashMap(existing.members)
                members[senderId] = SharedSpaceMember(senderId, senderLabel.ifBlank { "已配对设备" }, senderPlatform, "active", now)
                keyStore.putSharedSpace(existing.copy(members = members))
                _spaceEvents.tryEmit(SpaceEvent("member_joined", sid))
                if (vault.isUnlocked) {
                    for (e in vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)) {
                        if (!e.trashed) pushSpaceNote(e.id, targetPeerIds = setOf(senderId))
                    }
                    reconcileSpaces(spaceId = sid, targetPeerIds = setOf(senderId), reply = true)
                }
            }
            "space_decline" -> {
                val existing = keyStore.getSharedSpace(sid) ?: return
                if (senderId in existing.members) {
                    val members = LinkedHashMap(existing.members)
                    members.remove(senderId)
                    keyStore.putSharedSpace(existing.copy(members = members))
                    _spaceEvents.tryEmit(SpaceEvent("space_updated", sid))
                }
            }
            "space_leave" -> {
                keyStore.removeIncomingSpaceInviteIfFrom(sid, senderId)
                val existing = keyStore.getSharedSpace(sid) ?: return
                val removedByOwner = inline?.get("removed")?.jsonPrimitive?.booleanOrNull == true &&
                    existing.ownerDeviceId.equals(senderId, ignoreCase = true)
                if (removedByOwner) {
                    keyStore.deleteSharedSpace(sid)
                } else if (senderId in existing.members) {
                    val members = LinkedHashMap(existing.members)
                    members.remove(senderId)
                    keyStore.putSharedSpace(existing.copy(members = members))
                }
                _spaceEvents.tryEmit(SpaceEvent("member_left", sid))
            }
            "space_manifest" -> {
                if (!vault.isUnlocked) return
                val existing = keyStore.getSharedSpace(sid) ?: return
                if (existing.members[senderId]?.status != "active") return
                val rawEntries = inline?.get("entries") as? JsonArray ?: return
                val remoteById = LinkedHashMap<String, Triple<String, String, Boolean>>()
                for (el in rawEntries) {
                    val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (id.isEmpty()) continue
                    val h = obj["contentHash"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val u = obj["updatedAt"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val tr = obj["trashed"]?.jsonPrimitive?.booleanOrNull == true
                    remoteById[id] = Triple(h, u, tr)
                }
                val localEntries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)
                val localIds = HashSet<String>(localEntries.size)
                var needReply = false
                for (loc in localEntries) {
                    localIds.add(loc.id)
                    val rem = remoteById[loc.id]
                    if (rem == null) {
                        if (!loc.trashed) pushSpaceNote(loc.id, targetPeerIds = setOf(senderId))
                        continue
                    }
                    val sameHash = loc.contentHash.isNotEmpty() && loc.contentHash == rem.first
                    val sameTrash = loc.trashed == rem.third
                    if (sameHash && sameTrash) continue
                    if (loc.updatedAt >= rem.second) {
                        pushSpaceNote(loc.id, targetPeerIds = setOf(senderId))
                    } else {
                        needReply = true
                    }
                }
                if (!needReply) {
                    for ((remId, rem) in remoteById) {
                        if (remId !in localIds && !rem.third) {
                            needReply = true
                            break
                        }
                    }
                }
                val isReply = inline?.get("reply")?.jsonPrimitive?.booleanOrNull == true
                if (needReply && !isReply) {
                    reconcileSpaces(spaceId = sid, targetPeerIds = setOf(senderId), reply = true)
                }
            }
        }
    }

    private suspend fun handleIncomingSpaceNote(
        senderId: String,
        rec: com.yellowdking.synctool.envelope.ReceivedParcel,
        inline: JsonObject?,
    ) {
        val sid = inline?.get("spaceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (!isValidSpaceId(sid) || !vault.isUnlocked) return
        val space = keyStore.getSharedSpace(sid) ?: return
        if (space.members[senderId]?.status != "active") return
        vault.ensureSpaceNotebook(sid, space.name, normalizeColorHex(space.color))
        engine.observeVerifiedSenderManifest(rec.manifest)
        val forceTrashed = inline?.get("trashed")?.jsonPrimitive?.booleanOrNull
        val merged = ParcelCodec.importReceivedParcel(
            vault = vault,
            received = rec,
            deleteTempFiles = true,
            rootTempDir = tempDir,
            senderIsPaired = true,
            forceNotebookId = sid,
            forceTrashed = forceTrashed,
        )
        if (merged != null) {
            keyStore.recordDeviceTransfer(senderId, System.currentTimeMillis() / 1000L)
            val syncedAssets = merged.note.syncMeta.peers.entries
                .firstOrNull { it.key.equals(senderId, ignoreCase = true) }
                ?.value?.syncedAssetIds.orEmpty()
            if (syncedAssets.isNotEmpty()) {
                keyStore.recordPeerKnownAssets(senderId, syncedAssets)
            }
            DiagLogger.record("SYNC-SPACE-NOTE", "收到空间笔记", "space=${sid.take(12)} action=${merged.action}", level = "INFO")
            _spaceEvents.tryEmit(SpaceEvent("note_synced", sid))
        }
    }

    private suspend fun burnPreviewBestEffort(client: SyncClient, preview: InboxPreview) {
        runCatching {
            if (preview.manifest.blobs.isEmpty()) {
                val acked = runCatching { client.ackItem(preview.itemId); true }.getOrElse {
                    runCatching { engine.getOrCreateClientInternal().ackItem(preview.itemId); true }.getOrDefault(false)
                }
                if (acked) {
                    keyStore.markSeenMsgId(preview.manifest.msgId, preview.manifest.createdAt, System.currentTimeMillis() / 1000L)
                }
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
}
