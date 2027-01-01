package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteSummary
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
import java.time.Instant
import java.util.UUID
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
import kotlinx.serialization.json.longOrNull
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
    val tombstones: Map<String, Long> = emptyMap(),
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
    val localDeviceId: String = "",
)

data class ShareToSpaceResult(
    val spaceId: String,
    val noteId: String,
    val updated: Boolean,
    val pushedCount: Int,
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
        private const val TOMBSTONE_TTL_SEC = 30L * 86400L
        private const val MAX_TOMBSTONES = 500
        private val COLOR_KEY_TO_HEX = mapOf(
            "jade" to "#4B8B78",
            "slate" to "#5B7C99",
            "amber" to "#B87A56",
            "rose" to "#9B6B7A",
            "plum" to "#7C6FA0",
        )
        private val RNG = SecureRandom()

        fun pruneTombstones(raw: Map<String, Long>, nowSec: Long = System.currentTimeMillis() / 1000L): Map<String, Long> {
            val cutoff = nowSec - TOMBSTONE_TTL_SEC
            return raw.entries
                .filter { it.key.isNotBlank() && it.value >= cutoff }
                .sortedByDescending { it.value }
                .take(MAX_TOMBSTONES)
                .associate { it.key.trim() to it.value }
        }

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
        val clean = peerId.trim().lowercase()
        if (clean.isEmpty()) return
        val myId = localDeviceId()
        val (rawSpaces, _) = keyStore.getSpacesSnapshot()
        val evictedSids = ArrayList<String>()
        val prunedMemberSids = ArrayList<String>()
        for ((sid, sp) in rawSpaces) {
            val owner = sp.ownerDeviceId.trim().lowercase()
            if (owner.isNotEmpty() && owner == clean && (myId.isEmpty() || owner != myId)) {
                keyStore.deleteSharedSpace(sid)
                evictedSids.add(sid)
            } else if (sp.members.keys.any { it.equals(clean, ignoreCase = true) }) {
                prunedMemberSids.add(sid)
            }
        }
        keyStore.removePeerFromSpaces(clean)
        for (sid in evictedSids) {
            cleanupSpaceNotesOnLeave(sid)
        }
        for (sid in prunedMemberSids) {
            cleanupSpaceNotesOnLeave(sid, onlyOwnerId = clean)
        }
        val firstSid = evictedSids.firstOrNull() ?: prunedMemberSids.firstOrNull()
        if (firstSid != null) {
            _spaceEvents.tryEmit(SpaceEvent("member_left", firstSid))
        }
    }

    private suspend fun sweepOrphanSpaces(
        myId: String,
        activeDevices: Map<String, com.yellowdking.synctool.envelope.DeviceCard>,
    ) {
        val (rawSpaces, rawInvites) = keyStore.getSpacesSnapshot()
        for ((sid, sp) in rawSpaces) {
            val owner = sp.ownerDeviceId.trim().lowercase()
            if (owner.isNotEmpty() && myId.isNotEmpty() && owner != myId && owner !in activeDevices) {
                keyStore.deleteSharedSpace(sid)
                cleanupSpaceNotesOnLeave(sid)
                continue
            }
            val staleMembers = sp.members.keys.filter { it.trim().lowercase() !in activeDevices }
            if (staleMembers.isNotEmpty()) {
                val updated = LinkedHashMap(sp.members)
                for (pid in staleMembers) updated.remove(pid)
                keyStore.putSharedSpace(sp.copy(members = updated))
                for (pid in staleMembers) {
                    cleanupSpaceNotesOnLeave(sid, onlyOwnerId = pid.trim().lowercase())
                }
            }
        }
        for ((sid, inv) in rawInvites) {
            val fromId = inv.fromDeviceId.trim().lowercase()
            if (fromId.isNotEmpty() && fromId !in activeDevices) {
                keyStore.removeIncomingSpaceInvite(sid)
            }
        }
    }

    internal suspend fun localDeviceId(): String = runCatching {
        engine.getOrCreateClientInternal().getIdentity().deviceId.trim().lowercase()
    }.getOrDefault("")

    suspend fun listSpaces(): SpacesSnapshot = withContext(Dispatchers.IO) {
        val myId = localDeviceId()
        val activeDevices = keyStore.listDevices().associateBy { it.deviceId.trim().lowercase() }
        sweepOrphanSpaces(myId, activeDevices)
        val (rawSpaces, rawInvites) = keyStore.getSpacesSnapshot()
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
        SpacesSnapshot(enrichedSpaces, enrichedInvites, localDeviceId = myId)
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
        val myId = localDeviceId()
        val owner = rec.ownerDeviceId.trim().lowercase()
        if (owner.isNotEmpty() && myId.isNotEmpty() && owner != myId) {
            return@withContext Result.failure(SecurityException("仅空间创建方可邀请设备"))
        }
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
                    put("ownerDeviceId", myId.ifEmpty { owner })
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
        val myId = localDeviceId()
        val owner = rec.ownerDeviceId.trim().lowercase()
        val isOwner = owner.isEmpty() || myId.isEmpty() || owner == myId
        if (target.isNotEmpty()) {
            if (!isOwner) {
                return@withContext Result.failure(SecurityException("仅空间创建方可移除成员"))
            }
            val members = LinkedHashMap(rec.members)
            members.remove(target)
            keyStore.putSharedSpace(rec.copy(members = members))
            cleanupSpaceNotesOnLeave(sid, onlyOwnerId = target)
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
        val targets = if (isOwner) rec.members.keys.toList() else listOfNotNull(owner.takeIf { it.isNotEmpty() }).ifEmpty { rec.members.keys.toList() }
        for (pid in targets.distinct()) {
            if (isActivePairedDevice(pid)) {
                sendSpaceFrame(
                    pid,
                    buildJsonObject {
                        put("op", "space_leave")
                        put("spaceId", sid)
                        put("removed", isOwner)
                        put("dissolved", isOwner)
                        put("sentAt", now)
                    },
                )
            }
        }
        keyStore.deleteSharedSpace(sid)
        cleanupSpaceNotesOnLeave(sid)
        _spaceEvents.tryEmit(SpaceEvent("space_left", sid))
        Result.success(Unit)
    }

    private suspend fun cleanupSpaceNotesOnLeave(spaceId: String, onlyOwnerId: String = "") {
        if (!vault.isUnlocked) return
        val sid = spaceId.trim().lowercase()
        val myId = localDeviceId()
        val targetOwner = onlyOwnerId.trim().lowercase()
        val entries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)
        for (entry in entries) {
            val owner = entry.spaceOwnerId.trim().lowercase()
            if (targetOwner.isNotEmpty()) {
                if (owner == targetOwner) {
                    runCatching { vault.deleteNote(entry.id, permanent = true) }
                }
                continue
            }
            val isMine = owner.isEmpty() || (myId.isNotEmpty() && owner == myId)
            val hasLiveLocalSource = entry.spaceSourceNoteId.isNotBlank() &&
                runCatching { !vault.getNote(entry.spaceSourceNoteId).trashed }.getOrDefault(false)
            if (isMine && !hasLiveLocalSource) {
                runCatching {
                    val n = vault.getNote(entry.id)
                    vault.saveNote(
                        n.copy(notebookId = null, spaceOwnerId = "", spaceSourceNoteId = ""),
                        skipAutoHistory = true,
                    )
                }
            } else {
                runCatching { vault.deleteNote(entry.id, permanent = true) }
            }
        }
        if (targetOwner.isEmpty()) {
            runCatching { vault.removeSpaceNotebook(sid) }
        }
    }

    suspend fun shareNoteToSpace(noteId: String, spaceId: String): Result<ShareToSpaceResult> = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext Result.failure(IllegalStateException("请先解锁润记"))
        val nid = noteId.trim()
        val sid = spaceId.trim().lowercase()
        if (nid.isEmpty() || !isValidSpaceId(sid)) return@withContext Result.failure(IllegalArgumentException("无效的共享空间"))
        val rec = keyStore.getSharedSpace(sid)
            ?: return@withContext Result.failure(IllegalStateException("找不到该共享空间"))
        val src = runCatching { vault.getNote(nid) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("找不到该笔记"))
        if (src.trashed) return@withContext Result.failure(IllegalStateException("废纸篓笔记不可共享"))
        if (NotePrivacyLockEngine.normalizeNoteLock(src.noteLock) != null) {
            return@withContext Result.failure(SecurityException("已加锁"))
        }
        if (isValidSpaceId(src.notebookId)) {
            return@withContext Result.failure(IllegalStateException("该笔记已在共享空间中"))
        }
        val myId = localDeviceId()
        vault.ensureSpaceNotebook(sid, rec.name, normalizeColorHex(rec.color))
        val existingEntries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)
        val existingCopy = existingEntries.firstOrNull {
            it.spaceSourceNoteId == nid && (it.spaceOwnerId.isEmpty() || myId.isEmpty() || it.spaceOwnerId.equals(myId, ignoreCase = true))
        }
        val srcOcr = runCatching { vault.getNoteOcrText(nid) }.getOrDefault("")
        val spaceNoteId: String
        val updatedExisting: Boolean
        if (existingCopy != null) {
            val prev = vault.getNote(existingCopy.id)
            vault.saveNote(
                prev.copy(
                    title = src.title,
                    tags = src.tags,
                    content = src.content,
                    notebookId = sid,
                    trashed = false,
                    trashedAt = null,
                    pinned = false,
                    spaceOwnerId = myId,
                    spaceSourceNoteId = nid,
                ),
                skipAutoHistory = true,
            )
            if (srcOcr.isNotBlank()) runCatching { vault.updateNoteOcrText(existingCopy.id, srcOcr, append = false) }
            spaceNoteId = existingCopy.id
            updatedExisting = true
        } else {
            val created = vault.createPreparedNote(
                Note(
                    id = UUID.randomUUID().toString(),
                    type = src.type,
                    title = src.title,
                    notebookId = sid,
                    tags = src.tags,
                    content = src.content,
                    spaceOwnerId = myId,
                    spaceSourceNoteId = nid,
                ),
                prevOcrText = srcOcr,
            )
            spaceNoteId = created.id
            updatedExisting = false
        }
        val prunedTombs = pruneTombstones(rec.tombstones)
        if (spaceNoteId in prunedTombs) {
            keyStore.putSharedSpace(rec.copy(tombstones = prunedTombs - spaceNoteId))
        }
        val pushed = pushSpaceNote(spaceNoteId)
        _spaceEvents.tryEmit(SpaceEvent("space_updated", sid))
        Result.success(ShareToSpaceResult(sid, spaceNoteId, updatedExisting, pushed))
    }

    suspend fun syncLinkedSpaceCopies(savedNoteId: String): List<NoteSummary> = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext emptyList()
        val nid = savedNoteId.trim()
        if (nid.isEmpty()) return@withContext emptyList()
        val saved = runCatching { vault.getNote(nid) }.getOrNull() ?: return@withContext emptyList()
        if (saved.trashed || NotePrivacyLockEngine.normalizeNoteLock(saved.noteLock) != null) {
            return@withContext emptyList()
        }
        val myId = localDeviceId()
        val savedHash = saved.syncMeta.contentHash
        val savedOcr = runCatching { vault.getNoteOcrText(nid) }.getOrDefault("")
        val savedSid = saved.notebookId?.trim()?.lowercase().orEmpty()

        if (isValidSpaceId(savedSid)) {
            val owner = saved.spaceOwnerId.trim().lowercase()
            val srcId = saved.spaceSourceNoteId.trim()
            if (srcId.isEmpty() || (owner.isNotEmpty() && myId.isNotEmpty() && owner != myId)) {
                return@withContext emptyList()
            }
            val srcNote = runCatching { vault.getNote(srcId) }.getOrNull() ?: return@withContext emptyList()
            if (!srcNote.trashed && NotePrivacyLockEngine.normalizeNoteLock(srcNote.noteLock) == null && srcNote.syncMeta.contentHash != savedHash) {
                runCatching {
                    vault.saveNote(
                        srcNote.copy(title = saved.title, tags = saved.tags, content = saved.content),
                        skipAutoHistory = true,
                    )
                    if (savedOcr.isNotBlank()) vault.updateNoteOcrText(srcId, savedOcr, append = false)
                }
            }
            return@withContext emptyList()
        }

        val updatedCopies = mutableListOf<NoteSummary>()
        val (rawSpaces, _) = keyStore.getSpacesSnapshot()
        for (sp in rawSpaces.values) {
            val entries = runCatching { vault.listSpaceManifestEntries(sp.id, MAX_MANIFEST_ENTRIES) }.getOrDefault(emptyList())
            for (entry in entries) {
                if (entry.spaceSourceNoteId != nid) continue
                val owner = entry.spaceOwnerId.trim().lowercase()
                if (owner.isNotEmpty() && myId.isNotEmpty() && owner != myId) continue
                val copyNote = runCatching { vault.getNote(entry.id) }.getOrNull() ?: continue
                if (copyNote.trashed || copyNote.syncMeta.contentHash == savedHash) continue
                runCatching {
                    val sum = vault.saveNote(
                        copyNote.copy(title = saved.title, tags = saved.tags, content = saved.content),
                        skipAutoHistory = true,
                    )
                    if (savedOcr.isNotBlank()) vault.updateNoteOcrText(entry.id, savedOcr, append = false)
                    updatedCopies.add(sum)
                }
            }
        }
        updatedCopies
    }

    suspend fun unshareSpaceNote(noteId: String): Result<Int> = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext Result.failure(IllegalStateException("请先解锁润记"))
        val nid = noteId.trim()
        val note = runCatching { vault.getNote(nid) }.getOrNull()
            ?: return@withContext Result.success(0)
        val sid = note.notebookId?.trim()?.lowercase().orEmpty()
        if (!isValidSpaceId(sid)) return@withContext Result.failure(IllegalStateException("该笔记不在共享空间中"))
        val myId = localDeviceId()
        val owner = note.spaceOwnerId.trim().lowercase()
        if (owner.isNotEmpty() && myId.isNotEmpty() && owner != myId) {
            return@withContext Result.failure(SecurityException("仅共享发布方可取消共享"))
        }
        val now = System.currentTimeMillis() / 1000L
        val rec = keyStore.getSharedSpace(sid)
        if (rec != null) {
            val tombs = LinkedHashMap(pruneTombstones(rec.tombstones, now))
            tombs[nid] = now
            keyStore.putSharedSpace(rec.copy(tombstones = tombs))
        }
        vault.deleteNote(nid, permanent = true)
        var notified = 0
        if (rec != null) {
            val payload = buildJsonObject {
                put("op", "space_unshare")
                put("spaceId", sid)
                put("noteId", nid)
                put("ownerDeviceId", myId.ifEmpty { owner })
                put("unsharedAt", now)
            }
            for ((pid, m) in rec.members) {
                val cleanPid = pid.trim().lowercase()
                if (m.status == "active" && isActivePairedDevice(cleanPid)) {
                    if (sendSpaceFrame(cleanPid, payload).isSuccess) notified++
                }
            }
        }
        _spaceEvents.tryEmit(SpaceEvent("note_unshared", sid))
        Result.success(notified)
    }

    suspend fun copySpaceNoteToLocal(noteId: String, targetNotebookId: String? = null): Result<Note> = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext Result.failure(IllegalStateException("请先解锁润记"))
        val nid = noteId.trim()
        val src = runCatching { vault.getNote(nid) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("找不到该笔记"))
        val cleanTarget = targetNotebookId?.trim()?.takeIf { it.isNotEmpty() && !it.lowercase().startsWith("space_") }
        val srcOcr = runCatching { vault.getNoteOcrText(nid) }.getOrDefault("")
        val created = vault.createPreparedNote(
            Note(
                id = UUID.randomUUID().toString(),
                type = src.type,
                title = src.title,
                notebookId = cleanTarget,
                tags = src.tags,
                content = src.content,
            ),
            prevOcrText = srcOcr,
        )
        Result.success(created)
    }

    suspend fun pushSpaceNote(
        noteId: String,
        targetPeerIds: Set<String>? = null,
    ): Int = withContext(Dispatchers.IO) {
        if (!vault.isUnlocked) return@withContext 0
        val note = runCatching { vault.getNote(noteId) }.getOrNull() ?: return@withContext 0
        val sid = note.notebookId?.trim()?.lowercase().orEmpty()
        if (!isValidSpaceId(sid) || note.trashed) return@withContext 0
        if (NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null) return@withContext 0
        val myId = localDeviceId()
        val noteOwner = note.spaceOwnerId.trim().lowercase()
        if (noteOwner.isNotEmpty() && myId.isNotEmpty() && noteOwner != myId) return@withContext 0
        val rec = keyStore.getSharedSpace(sid) ?: return@withContext 0
        val activePeers = rec.members.values
            .filter { it.status == "active" }
            .map { it.deviceId.trim().lowercase() }
            .filter { isActivePairedDevice(it) && (targetPeerIds == null || it in targetPeerIds) }
        if (activePeers.isEmpty()) return@withContext 0

        val ocrText = runCatching { vault.getNoteOcrText(noteId) }.getOrDefault("")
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
                put("ownerDeviceId", myId.ifEmpty { noteOwner })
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
        val myId = localDeviceId()
        for (sid in sids) {
            val rec = spaces[sid] ?: continue
            val peers = rec.members.values
                .filter { it.status == "active" }
                .map { it.deviceId.trim().lowercase() }
                .filter { isActivePairedDevice(it) && (targetPeerIds == null || it in targetPeerIds) }
            if (peers.isEmpty()) continue
            val entries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)
            val tombs = pruneTombstones(rec.tombstones, now)
            val payload = buildJsonObject {
                put("op", "space_manifest")
                put("spaceId", sid)
                put("reply", reply)
                put("sentAt", now)
                put(
                    "tombstones",
                    buildJsonObject {
                        for ((tid, tts) in tombs) put(tid, tts)
                    },
                )
                put(
                    "entries",
                    buildJsonArray {
                        for (e in entries) {
                            add(
                                buildJsonObject {
                                    put("id", e.id)
                                    put("contentHash", e.contentHash)
                                    put("updatedAt", e.updatedAt)
                                    put("ownerDeviceId", e.spaceOwnerId.ifBlank { myId })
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
                val myId = localDeviceId()
                val claimedOwner = inline?.get("ownerDeviceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { senderId }
                if (claimedOwner != senderId || (myId.isNotEmpty() && claimedOwner == myId)) return
                val name = inline?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.take(48)?.ifBlank { null } ?: "共享空间"
                val color = normalizeColorHex(inline?.get("color")?.jsonPrimitive?.contentOrNull)
                val existing = keyStore.getSharedSpace(sid)
                if (existing != null) {
                    if (!existing.ownerDeviceId.equals(senderId, ignoreCase = true)) return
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
                    val myId = localDeviceId()
                    for (e in vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)) {
                        val own = e.spaceOwnerId.trim().lowercase()
                        if (own.isEmpty() || myId.isEmpty() || own == myId) {
                            pushSpaceNote(e.id, targetPeerIds = setOf(senderId))
                        }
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
                val isRemovedOrDissolved = inline?.get("removed")?.jsonPrimitive?.booleanOrNull == true ||
                    inline?.get("dissolved")?.jsonPrimitive?.booleanOrNull == true
                val removedByOwner = isRemovedOrDissolved &&
                    existing.ownerDeviceId.equals(senderId, ignoreCase = true)
                if (removedByOwner) {
                    keyStore.deleteSharedSpace(sid)
                    cleanupSpaceNotesOnLeave(sid)
                } else if (senderId in existing.members) {
                    val members = LinkedHashMap(existing.members)
                    members.remove(senderId)
                    keyStore.putSharedSpace(existing.copy(members = members))
                    cleanupSpaceNotesOnLeave(sid, onlyOwnerId = senderId)
                }
                _spaceEvents.tryEmit(SpaceEvent("member_left", sid))
            }
            "space_unshare" -> {
                if (!vault.isUnlocked) return
                val existing = keyStore.getSharedSpace(sid) ?: return
                if (existing.members[senderId]?.status != "active") return
                val nid = inline?.get("noteId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (nid.isEmpty()) return
                val claimedOwner = inline?.get("ownerDeviceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { senderId }
                if (claimedOwner != senderId) return
                val unsharedAt = inline?.get("unsharedAt")?.jsonPrimitive?.longOrNull ?: now
                val tombs = LinkedHashMap(pruneTombstones(existing.tombstones, now))
                tombs[nid] = maxOf(tombs[nid] ?: 0L, unsharedAt)
                keyStore.putSharedSpace(existing.copy(tombstones = tombs))
                val entry = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES).firstOrNull { it.id == nid }
                if (entry != null) {
                    val noteOwner = entry.spaceOwnerId.trim().lowercase()
                    if (noteOwner.isEmpty() || noteOwner == senderId) {
                        runCatching { vault.deleteNote(nid, permanent = true) }
                        DiagLogger.record("SYNC-SPACE-UNSHARE", "收到取消共享", "space=${sid.take(12)}", level = "INFO")
                        _spaceEvents.tryEmit(SpaceEvent("note_unshared", sid))
                    }
                }
            }
            "space_manifest" -> {
                if (!vault.isUnlocked) return
                val existing = keyStore.getSharedSpace(sid)
                if (existing == null || existing.members[senderId]?.status != "active") {
                    val myId = localDeviceId()
                    val isOwner = existing != null && (existing.ownerDeviceId.isBlank() || existing.ownerDeviceId.equals(myId, ignoreCase = true))
                    sendSpaceFrame(
                        senderId,
                        buildJsonObject {
                            put("op", "space_leave")
                            put("spaceId", sid)
                            put("removed", isOwner)
                            put("dissolved", existing == null)
                            put("sentAt", now)
                        },
                    )
                    return
                }
                val tombs = LinkedHashMap(pruneTombstones(existing.tombstones, now))
                var tombDirty = false
                var deletedAny = false
                val rawTombs = inline?.get("tombstones") as? JsonObject
                if (rawTombs != null) {
                    val currentEntries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES).associateBy { it.id }
                    for ((tid, el) in rawTombs) {
                        val tts = el.jsonPrimitive.longOrNull ?: continue
                        if (tts > (tombs[tid] ?: 0L)) {
                            tombs[tid] = tts
                            tombDirty = true
                        }
                        val localEntry = currentEntries[tid]
                        if (localEntry != null) {
                            val noteOwner = localEntry.spaceOwnerId.trim().lowercase()
                            if (noteOwner.isEmpty() || noteOwner == senderId) {
                                runCatching { vault.deleteNote(tid, permanent = true) }
                                deletedAny = true
                            }
                        }
                    }
                }
                if (tombDirty) {
                    keyStore.putSharedSpace(existing.copy(tombstones = pruneTombstones(tombs, now)))
                }
                if (deletedAny) {
                    _spaceEvents.tryEmit(SpaceEvent("note_unshared", sid))
                }

                val myId = localDeviceId()
                val rawEntries = inline?.get("entries") as? JsonArray ?: return
                val remoteById = LinkedHashMap<String, Triple<String, String, String>>()
                for (el in rawEntries) {
                    val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (id.isEmpty()) continue
                    val h = obj["contentHash"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val u = obj["updatedAt"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val own = obj["ownerDeviceId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { senderId }
                    remoteById[id] = Triple(h, u, own)
                }
                val localEntries = vault.listSpaceManifestEntries(sid, MAX_MANIFEST_ENTRIES)
                val localById = localEntries.associateBy { it.id }

                // Owner-authoritative: ONLY push my own published notes!
                for (loc in localEntries) {
                    if (loc.id in tombs) continue
                    val locOwner = loc.spaceOwnerId.trim().lowercase()
                    if (locOwner.isNotEmpty() && myId.isNotEmpty() && locOwner != myId) continue
                    val rem = remoteById[loc.id]
                    if (rem == null) {
                        pushSpaceNote(loc.id, targetPeerIds = setOf(senderId))
                        continue
                    }
                    val sameHash = loc.contentHash.isNotEmpty() && loc.contentHash == rem.first
                    if (!sameHash && loc.updatedAt > rem.second) {
                        pushSpaceNote(loc.id, targetPeerIds = setOf(senderId))
                    }
                }

                var needReply = false
                for ((remId, rem) in remoteById) {
                    if (remId in tombs || rem.third != senderId) continue
                    val loc = localById[remId]
                    if (loc == null) {
                        needReply = true
                        break
                    }
                    val sameHash = loc.contentHash.isNotEmpty() && loc.contentHash == rem.first
                    if (!sameHash && rem.second > loc.updatedAt) {
                        needReply = true
                        break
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
        val space = keyStore.getSharedSpace(sid)
        if (space == null || space.members[senderId]?.status != "active") {
            val myId = localDeviceId()
            val isOwner = space != null && (space.ownerDeviceId.isBlank() || space.ownerDeviceId.equals(myId, ignoreCase = true))
            sendSpaceFrame(
                senderId,
                buildJsonObject {
                    put("op", "space_leave")
                    put("spaceId", sid)
                    put("removed", isOwner)
                    put("dissolved", space == null)
                    put("sentAt", System.currentTimeMillis() / 1000L)
                },
            )
            return
        }
        val ownerId = inline?.get("ownerDeviceId")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { senderId }
        if (ownerId != senderId) return
        val incomingNoteId = inline?.get("noteId")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val tombs = pruneTombstones(space.tombstones)
        if (incomingNoteId.isNotEmpty() && incomingNoteId in tombs) {
            val updIso = inline?.get("updatedAt")?.jsonPrimitive?.contentOrNull.orEmpty()
            val updSec = runCatching { Instant.parse(updIso).epochSecond }.getOrDefault(0L)
            if (updSec <= (tombs[incomingNoteId] ?: 0L)) return
        }
        vault.ensureSpaceNotebook(sid, space.name, normalizeColorHex(space.color))
        engine.observeVerifiedSenderManifest(rec.manifest)
        val merged = ParcelCodec.importReceivedParcel(
            vault = vault,
            received = rec,
            deleteTempFiles = true,
            rootTempDir = tempDir,
            senderIsPaired = true,
            forceNotebookId = sid,
            forceTrashed = false,
            forceSpaceOwnerId = ownerId,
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
