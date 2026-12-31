package com.yellowdking.runnote.sync

import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.synctool.crypto.KeysAndAuth
import com.yellowdking.synctool.envelope.CachedManifestEntry
import com.yellowdking.synctool.envelope.DEFAULT_SEEN_MSG_MAX_ENTRIES
import com.yellowdking.synctool.envelope.DEFAULT_SEEN_MSG_MIN_ENTRIES
import com.yellowdking.synctool.envelope.DEFAULT_SEEN_MSG_RETENTION_DAYS
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.KeyStore
import com.yellowdking.synctool.envelope.LocalMetaCacheCodec
import com.yellowdking.synctool.envelope.RelayProfile
import com.yellowdking.synctool.envelope.SeenMsgEntry
import com.yellowdking.synctool.envelope.TransferCheckpoint
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class PersistedSyncState(
    val masterSeedB64: String? = null,
    val localLabel: String? = null,
    val relayMode: String = "builtin",
    val customRelayUri: String = "",
    val relays: Map<String, RelayProfile> = emptyMap(),
    val devices: Map<String, DeviceCard> = emptyMap(),
    val pendingTokenDeletes: List<String> = emptyList(),
    val seenMsgs: Map<String, SeenMsgEntry> = emptyMap(),
    val replayWatermarkTs: Long = 0L,
    val sealedManifestCache: Map<String, String> = emptyMap(),
    val sealedCheckpoints: Map<String, String> = emptyMap(),
    val deviceLastTransferAt: Map<String, Long> = emptyMap(),
    val deviceLabelUpdatedAt: Map<String, Long> = emptyMap(),
    val deviceTransferInitialized: Boolean = false,
    val peerKnownAssets: Map<String, List<String>> = emptyMap(),
    val webShares: List<WebShareRecord> = emptyList(),
    val sharedSpaces: Map<String, SharedSpaceRecord> = emptyMap(),
    val incomingSpaceInvites: Map<String, IncomingSpaceInvite> = emptyMap(),
)

private val SHA256_HEX_RE = Regex("^[a-f0-9]{64}$")
const val MAX_KNOWN_ASSETS_PER_PEER: Int = 2_000

/**
 * Coroutine-safe KeyStore backed by RunNote's encrypted [VaultManager] (`sync_state` RNVT envelope).
 * Master seed, paired devices, custom relay URI, and replay watermarks are never written in plaintext.
 */
class VaultKeyStore(
    private val vault: VaultManager,
    internal val minSeenMsgEntries: Int = DEFAULT_SEEN_MSG_MIN_ENTRIES,
    internal val maxSeenMsgEntries: Int = DEFAULT_SEEN_MSG_MAX_ENTRIES,
    internal val nowSecProvider: () -> Long = { System.currentTimeMillis() / 1000L },
) : KeyStore {
    private val mutex = Mutex()
    private var loaded = false
    private var loadedEpoch: Long = -1L

    private var masterSeed: ByteArray? = null
    private var localMetaKey: ByteArray? = null
    private var localLabel: String? = null
    private var relayMode: RelayMode = RelayMode.BUILTIN
    private var customRelayUri: String = ""

    private val relays = LinkedHashMap<String, RelayProfile>()
    private val devices = LinkedHashMap<String, DeviceCard>()
    private val pendingTokenDeletes = LinkedHashSet<String>()
    private val seenMsgs = LinkedHashMap<String, SeenMsgEntry>()
    internal var minSeenAtCache: Long? = null
    private var replayWatermarkTs: Long = 0L
    private val sealedManifestCache = LinkedHashMap<String, String>()
    private val sealedCheckpoints = LinkedHashMap<String, String>()
    private val deviceLastTransferAt = LinkedHashMap<String, Long>()
    private val deviceLabelUpdatedAt = LinkedHashMap<String, Long>()
    private val peerKnownAssets = LinkedHashMap<String, LinkedHashSet<String>>()
    private val webShares = ArrayList<WebShareRecord>()
    private val sharedSpaces = LinkedHashMap<String, SharedSpaceRecord>()
    private val incomingSpaceInvites = LinkedHashMap<String, IncomingSpaceInvite>()
    private var deviceTransferInitialized: Boolean = false

    private fun resetInMemoryFields() {
        masterSeed?.let { KeysAndAuth.zeroBytes(it) }
        localMetaKey?.let { KeysAndAuth.zeroBytes(it) }
        masterSeed = null
        localMetaKey = null
        localLabel = null
        relayMode = RelayMode.BUILTIN
        customRelayUri = ""
        relays.clear()
        devices.clear()
        pendingTokenDeletes.clear()
        seenMsgs.clear()
        minSeenAtCache = null
        replayWatermarkTs = 0L
        sealedManifestCache.clear()
        sealedCheckpoints.clear()
        deviceLastTransferAt.clear()
        deviceLabelUpdatedAt.clear()
        peerKnownAssets.clear()
        webShares.clear()
        sharedSpaces.clear()
        incomingSpaceInvites.clear()
        deviceTransferInitialized = false
        loaded = false
        loadedEpoch = -1L
    }

    private fun ensureLoadedLocked() {
        val currentEpoch = vault.stateEpoch
        if (loaded && loadedEpoch == currentEpoch) return
        if (loaded) {
            resetInMemoryFields()
        }
        val raw = runCatching {
            if (vault.isUnlocked) vault.loadSyncState() else vault.bgLoadSyncState()
        }.getOrNull()
        if (raw != null && raw.isNotEmpty()) {
            val state = runCatching {
                RunNoteJson.decodeFromString(
                    PersistedSyncState.serializer(),
                    String(raw, StandardCharsets.UTF_8),
                )
            }.getOrNull()
            if (state != null) {
                if (!state.masterSeedB64.isNullOrBlank()) {
                    val decoded = runCatching { Base64.getDecoder().decode(state.masterSeedB64) }.getOrNull()
                    if (decoded != null && decoded.size == KeysAndAuth.MASTER_SEED_SIZE) {
                        masterSeed = decoded
                        deriveMetaKeyLocked(decoded)
                    }
                }
                localLabel = state.localLabel
                relayMode = when (state.relayMode) {
                    "custom" -> RelayMode.CUSTOM
                    "builtin_cn" -> RelayMode.BUILTIN_CN
                    else -> RelayMode.BUILTIN
                }
                customRelayUri = state.customRelayUri
                relays.clear()
                relays.putAll(state.relays)
                devices.clear()
                devices.putAll(state.devices)
                pendingTokenDeletes.clear()
                pendingTokenDeletes.addAll(state.pendingTokenDeletes)
                seenMsgs.clear()
                minSeenAtCache = null
                seenMsgs.putAll(state.seenMsgs)
                replayWatermarkTs = state.replayWatermarkTs
                sealedManifestCache.clear()
                sealedManifestCache.putAll(state.sealedManifestCache)
                sealedCheckpoints.clear()
                sealedCheckpoints.putAll(state.sealedCheckpoints)
                deviceLastTransferAt.clear()
                state.deviceLastTransferAt.forEach { (k, v) -> deviceLastTransferAt[k.trim().lowercase()] = v }
                deviceLabelUpdatedAt.clear()
                state.deviceLabelUpdatedAt.forEach { (k, v) -> deviceLabelUpdatedAt[k.trim().lowercase()] = v }
                peerKnownAssets.clear()
                state.peerKnownAssets.forEach { (k, list) ->
                    val cleanPeer = k.trim().lowercase()
                    if (cleanPeer.isNotEmpty()) {
                        val valid = list.map { it.trim().lowercase() }
                            .filter { SHA256_HEX_RE.matches(it) }
                            .distinct()
                            .takeLast(MAX_KNOWN_ASSETS_PER_PEER)
                        if (valid.isNotEmpty()) {
                            peerKnownAssets[cleanPeer] = LinkedHashSet(valid)
                        }
                    }
                }
                webShares.clear()
                webShares.addAll(state.webShares.filter { it.id.isNotBlank() })
                sharedSpaces.clear()
                state.sharedSpaces.forEach { (k, v) ->
                    val cid = k.trim().lowercase()
                    if (SharedSpaceCoordinator.isValidSpaceId(cid)) sharedSpaces[cid] = v.copy(id = cid)
                }
                incomingSpaceInvites.clear()
                state.incomingSpaceInvites.forEach { (k, v) ->
                    val cid = k.trim().lowercase()
                    if (SharedSpaceCoordinator.isValidSpaceId(cid)) incomingSpaceInvites[cid] = v.copy(spaceId = cid)
                }
                deviceTransferInitialized = state.deviceTransferInitialized
            }
        }
        loaded = true
        loadedEpoch = currentEpoch
    }

    private fun deriveMetaKeyLocked(seed: ByteArray): ByteArray {
        val dk = KeysAndAuth.deriveDeviceKeys(seed)
        val meta = dk.localMetaKey.copyOf()
        dk.zero()
        localMetaKey = meta
        return meta
    }

    private fun ensureMetaKeyLocked(): ByteArray {
        localMetaKey?.let { return it }
        val seed = masterSeed ?: KeysAndAuth.generateMasterSeed().also {
            masterSeed = it
            persistLocked()
        }
        return deriveMetaKeyLocked(seed)
    }

    private fun persistLocked() {
        val state = PersistedSyncState(
            masterSeedB64 = masterSeed?.let { Base64.getEncoder().encodeToString(it) },
            localLabel = localLabel,
            relayMode = when (relayMode) {
                RelayMode.CUSTOM -> "custom"
                RelayMode.BUILTIN_CN -> "builtin_cn"
                RelayMode.BUILTIN -> "builtin"
            },
            customRelayUri = customRelayUri,
            relays = LinkedHashMap(relays),
            devices = LinkedHashMap(devices),
            pendingTokenDeletes = pendingTokenDeletes.toList(),
            seenMsgs = LinkedHashMap(seenMsgs),
            replayWatermarkTs = replayWatermarkTs,
            sealedManifestCache = LinkedHashMap(sealedManifestCache),
            sealedCheckpoints = LinkedHashMap(sealedCheckpoints),
            deviceLastTransferAt = LinkedHashMap(deviceLastTransferAt),
            deviceLabelUpdatedAt = LinkedHashMap(deviceLabelUpdatedAt),
            deviceTransferInitialized = deviceTransferInitialized,
            peerKnownAssets = peerKnownAssets.mapValues { it.value.toList() },
            webShares = webShares.toList(),
            sharedSpaces = LinkedHashMap(sharedSpaces),
            incomingSpaceInvites = LinkedHashMap(incomingSpaceInvites),
        )
        val jsonBytes = RunNoteJson.encodeToString(state).toByteArray(StandardCharsets.UTF_8)
        try {
            runCatching {
                if (vault.isUnlocked) vault.saveSyncState(jsonBytes) else vault.bgSaveSyncState(jsonBytes)
            }
        } finally {
            KeysAndAuth.zeroBytes(jsonBytes)
        }
    }

    suspend fun getRelaySettings(): Pair<RelayMode, String> = mutex.withLock {
        ensureLoadedLocked()
        relayMode to customRelayUri
    }

    suspend fun setRelaySettings(mode: RelayMode, customUri: String) = mutex.withLock {
        ensureLoadedLocked()
        relayMode = mode
        customRelayUri = customUri
        persistLocked()
    }

    suspend fun persistNow() = mutex.withLock {
        ensureLoadedLocked()
        persistLocked()
    }

    suspend fun clearMemory() = mutex.withLock {
        resetInMemoryFields()
    }

    fun clearMemoryImmediate() {
        if (mutex.tryLock()) {
            try {
                resetInMemoryFields()
            } finally {
                mutex.unlock()
            }
        } else {
            masterSeed?.let { KeysAndAuth.zeroBytes(it) }
            localMetaKey?.let { KeysAndAuth.zeroBytes(it) }
            masterSeed = null
            localMetaKey = null
            loaded = false
            loadedEpoch = -1L
        }
    }

    override suspend fun loadOrCreateMasterSeed(): ByteArray = mutex.withLock {
        ensureLoadedLocked()
        val existing = masterSeed
        if (existing != null) {
            return@withLock existing.copyOf()
        }
        val generated = KeysAndAuth.generateMasterSeed()
        masterSeed = generated.copyOf()
        deriveMetaKeyLocked(generated)
        persistLocked()
        generated
    }

    override suspend fun getLocalLabel(): String? = mutex.withLock {
        ensureLoadedLocked()
        localLabel
    }

    override suspend fun setLocalLabel(label: String) = mutex.withLock {
        ensureLoadedLocked()
        localLabel = label.trim()
        persistLocked()
    }

    override suspend fun getRelayProfile(relayIdOrAlias: String): RelayProfile? = mutex.withLock {
        ensureLoadedLocked()
        relays[relayIdOrAlias]?.let { return@withLock it }
        relays.values.firstOrNull { it.alias.isNotEmpty() && it.alias.equals(relayIdOrAlias, ignoreCase = true) }
    }

    override suspend fun getDefaultRelayProfile(): RelayProfile? = mutex.withLock {
        ensureLoadedLocked()
        relays.values.firstOrNull { it.isDefault } ?: relays.values.minByOrNull { it.relayId }
    }

    override suspend fun listRelayProfiles(): List<RelayProfile> = mutex.withLock {
        ensureLoadedLocked()
        relays.values.sortedBy { it.relayId }
    }

    override suspend fun saveRelayProfile(profile: RelayProfile) = mutex.withLock {
        ensureLoadedLocked()
        val makeDefault = profile.isDefault || relays.isEmpty()
        val updated = if (makeDefault) profile.copy(isDefault = true) else profile
        if (makeDefault) {
            for ((id, existing) in relays.entries.toList()) {
                if (id != updated.relayId && existing.isDefault) {
                    relays[id] = existing.copy(isDefault = false)
                }
            }
        }
        relays[updated.relayId] = updated
        persistLocked()
    }

    override suspend fun listDevices(): List<DeviceCard> = mutex.withLock {
        ensureLoadedLocked()
        devices.values.filter { !it.revoked }.sortedBy { it.pairedAt }
    }

    override suspend fun listAllDevices(): List<DeviceCard> = mutex.withLock {
        ensureLoadedLocked()
        devices.values.sortedBy { it.deviceId }
    }

    override suspend fun getDevice(deviceId: String): DeviceCard? = mutex.withLock {
        ensureLoadedLocked()
        devices[deviceId.trim().lowercase()]
    }

    override suspend fun putDevice(card: DeviceCard) = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = card.deviceId.trim().lowercase()
        devices[cleanId] = card.copy(deviceId = cleanId)
        persistLocked()
    }

    override suspend fun deleteDevice(deviceId: String): Unit = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = deviceId.trim().lowercase()
        devices.remove(cleanId)
        deviceLastTransferAt.remove(cleanId)
        deviceLabelUpdatedAt.remove(cleanId)
        peerKnownAssets.remove(cleanId)
        persistLocked()
    }

    suspend fun getPeerKnownAssets(deviceId: String): Set<String> = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = deviceId.trim().lowercase()
        if (cleanId.isEmpty()) return@withLock emptySet()
        peerKnownAssets[cleanId]?.let { LinkedHashSet(it) } ?: emptySet()
    }

    suspend fun recordPeerKnownAssets(deviceId: String, assetIds: Collection<String>) = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = deviceId.trim().lowercase()
        if (cleanId.isEmpty() || assetIds.isEmpty()) return@withLock
        val valid = assetIds.map { it.trim().lowercase() }.filter { SHA256_HEX_RE.matches(it) }
        if (valid.isEmpty()) return@withLock
        val set = peerKnownAssets.getOrPut(cleanId) { LinkedHashSet() }
        val before = set.toList()
        for (aid in valid) {
            set.remove(aid)
            set.add(aid)
        }
        while (set.size > MAX_KNOWN_ASSETS_PER_PEER) {
            val iter = set.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            } else {
                break
            }
        }
        if (set.toList() != before) {
            persistLocked()
        }
    }

    suspend fun clearPeerKnownAssets(deviceId: String) = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = deviceId.trim().lowercase()
        if (cleanId.isNotEmpty() && peerKnownAssets.remove(cleanId) != null) {
            persistLocked()
        }
    }

    suspend fun recordDeviceTransfer(deviceId: String, tsSec: Long) = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = deviceId.trim().lowercase()
        if (cleanId.isEmpty() || tsSec <= 0L) return@withLock
        val prev = deviceLastTransferAt[cleanId] ?: 0L
        if (tsSec > prev || !deviceTransferInitialized) {
            deviceLastTransferAt[cleanId] = maxOf(prev, tsSec)
            deviceTransferInitialized = true
            persistLocked()
        }
    }

    suspend fun getDeviceLastTransferMap(): Pair<Boolean, Map<String, Long>> = mutex.withLock {
        ensureLoadedLocked()
        deviceTransferInitialized to LinkedHashMap(deviceLastTransferAt)
    }

    suspend fun markDeviceTransferInitialized(initialMap: Map<String, Long>) = mutex.withLock {
        ensureLoadedLocked()
        for ((k, v) in initialMap) {
            val cleanId = k.trim().lowercase()
            if (cleanId.isNotEmpty() && v > 0L) {
                deviceLastTransferAt[cleanId] = maxOf(deviceLastTransferAt[cleanId] ?: 0L, v)
            }
        }
        deviceTransferInitialized = true
        persistLocked()
    }

    suspend fun updatePairedDeviceLabelIfNewer(
        deviceId: String,
        newLabel: String,
        newPlatform: String = "",
        msgTsSec: Long = 0L,
    ): Boolean = mutex.withLock {
        ensureLoadedLocked()
        val cleanId = deviceId.trim().lowercase()
        val cleanLabel = newLabel.trim().take(64)
        if (cleanId.isEmpty() || cleanLabel.isEmpty()) return@withLock false
        val card = devices[cleanId] ?: return@withLock false
        if (card.revoked) return@withLock false

        val prevTs = deviceLabelUpdatedAt[cleanId] ?: 0L
        if (msgTsSec > 0L && prevTs > 0L && msgTsSec < prevTs) {
            return@withLock false
        }
        val nextTs = maxOf(prevTs, msgTsSec.coerceAtLeast(1L))
        val effPlatform = newPlatform.trim().ifEmpty { card.platform }
        val labelChanged = card.label != cleanLabel || card.platform != effPlatform
        if (labelChanged) {
            devices[cleanId] = card.copy(label = cleanLabel, platform = effPlatform)
        }
        if (labelChanged || nextTs != prevTs) {
            deviceLabelUpdatedAt[cleanId] = nextTs
            persistLocked()
        }
        labelChanged
    }

    override suspend fun addPendingTokenDelete(tokenId: String): Unit = mutex.withLock {
        ensureLoadedLocked()
        val clean = tokenId.trim()
        if (clean.isNotEmpty()) {
            pendingTokenDeletes.add(clean)
            persistLocked()
        }
    }

    override suspend fun listPendingTokenDeletes(): List<String> = mutex.withLock {
        ensureLoadedLocked()
        pendingTokenDeletes.toList()
    }

    override suspend fun removePendingTokenDelete(tokenId: String): Unit = mutex.withLock {
        ensureLoadedLocked()
        if (pendingTokenDeletes.remove(tokenId.trim())) {
            persistLocked()
        }
    }

    override suspend fun hasSeenMsgId(msgId: String): Boolean = mutex.withLock {
        ensureLoadedLocked()
        seenMsgs.containsKey(msgId.trim().lowercase())
    }

    override suspend fun markSeenMsgId(msgId: String, createdAt: Long, seenAt: Long) = mutex.withLock {
        ensureLoadedLocked()
        val id = msgId.trim().lowercase()
        val prev = seenMsgs[id]
        seenMsgs[id] = SeenMsgEntry(msgId = id, createdAt = createdAt, seenAt = seenAt)
        val curMin = minSeenAtCache
        if (prev != null && curMin != null && prev.seenAt == curMin && seenAt > curMin) {
            minSeenAtCache = null
        } else if (seenMsgs.size == 1) {
            minSeenAtCache = seenAt
        } else if (curMin != null && seenAt < curMin) {
            minSeenAtCache = seenAt
        }

        if (seenMsgs.size > minSeenMsgEntries) {
            val nowSec = nowSecProvider()
            val cutoff = nowSec - DEFAULT_SEEN_MSG_RETENTION_DAYS * 86_400L
            val overMax = seenMsgs.size - maxSeenMsgEntries
            var handledFastPath = false
            if (overMax <= 0) {
                var m = minSeenAtCache
                if (m == null) {
                    for (e in seenMsgs.values) {
                        if (m == null || e.seenAt < m) m = e.seenAt
                    }
                    minSeenAtCache = m
                }
                if (m != null && m >= cutoff) {
                    handledFastPath = true
                }
            } else if (overMax == 1) {
                val m = minSeenAtCache
                if (m != null && m >= cutoff) {
                    var victim: SeenMsgEntry? = null
                    var secondSeenAt: Long? = null
                    for (e in seenMsgs.values) {
                        val v = victim
                        if (v == null) {
                            victim = e
                            continue
                        }
                        val smaller = when {
                            e.seenAt != v.seenAt -> e.seenAt < v.seenAt
                            e.createdAt != v.createdAt -> e.createdAt < v.createdAt
                            else -> e.msgId < v.msgId
                        }
                        if (smaller) {
                            if (secondSeenAt == null || v.seenAt < secondSeenAt) secondSeenAt = v.seenAt
                            victim = e
                        } else if (secondSeenAt == null || e.seenAt < secondSeenAt) {
                            secondSeenAt = e.seenAt
                        }
                    }
                    if (victim != null) {
                        seenMsgs.remove(victim.msgId)
                        if (victim.createdAt > replayWatermarkTs) {
                            replayWatermarkTs = victim.createdAt
                        }
                    }
                    minSeenAtCache = secondSeenAt
                    handledFastPath = true
                }
            }

            if (!handledFastPath) {
                val sorted = seenMsgs.values.sortedWith(
                    compareBy<SeenMsgEntry>({ it.seenAt }, { it.createdAt }, { it.msgId })
                )
                minSeenAtCache = null
                for (entry in sorted) {
                    val needCapEvict = seenMsgs.size > maxSeenMsgEntries
                    if (!needCapEvict && seenMsgs.size <= minSeenMsgEntries) {
                        minSeenAtCache = entry.seenAt
                        break
                    }
                    if (!needCapEvict && entry.seenAt >= cutoff) {
                        minSeenAtCache = entry.seenAt
                        break
                    }
                    seenMsgs.remove(entry.msgId)
                    if (entry.createdAt > replayWatermarkTs) {
                        replayWatermarkTs = entry.createdAt
                    }
                }
            }
        }
        persistLocked()
    }

    internal suspend fun seenMsgCountForTest(): Int = mutex.withLock {
        ensureLoadedLocked()
        seenMsgs.size
    }

    override suspend fun getReplayWatermark(): Long = mutex.withLock {
        ensureLoadedLocked()
        replayWatermarkTs
    }

    override suspend fun getCachedManifest(itemId: String): CachedManifestEntry? = mutex.withLock {
        ensureLoadedLocked()
        val sealed = sealedManifestCache[itemId] ?: return@withLock null
        val metaKey = ensureMetaKeyLocked()
        val opened = LocalMetaCacheCodec.openCachedManifest(metaKey, itemId, sealed)
        if (opened == null) {
            sealedManifestCache.remove(itemId)
            persistLocked()
        }
        opened
    }

    override suspend fun putCachedManifest(entry: CachedManifestEntry) = mutex.withLock {
        ensureLoadedLocked()
        val metaKey = ensureMetaKeyLocked()
        sealedManifestCache[entry.itemId] = LocalMetaCacheCodec.sealCachedManifest(metaKey, entry)
        persistLocked()
    }

    override suspend fun deleteCachedManifest(itemId: String): Unit = mutex.withLock {
        ensureLoadedLocked()
        if (sealedManifestCache.remove(itemId) != null) {
            persistLocked()
        }
    }

    override suspend fun pruneCachedManifests(activeItemIds: Set<String>) = mutex.withLock {
        ensureLoadedLocked()
        var mutated = false
        val toRemove = sealedManifestCache.keys.filter { it !in activeItemIds }
        if (toRemove.isNotEmpty()) {
            for (id in toRemove) {
                sealedManifestCache.remove(id)
            }
            mutated = true
        }
        if (sealedCheckpoints.isNotEmpty()) {
            val metaKey = ensureMetaKeyLocked()
            val nowSec = nowSecProvider()
            val expiredKeys = ArrayList<String>()
            for ((k, sealed) in sealedCheckpoints) {
                val cp = LocalMetaCacheCodec.openCheckpoint(metaKey, k, sealed)
                if (cp == null || (cp.expiresAt > 0L && cp.expiresAt < nowSec)) {
                    expiredKeys.add(k)
                }
            }
            if (expiredKeys.isNotEmpty()) {
                for (k in expiredKeys) {
                    sealedCheckpoints.remove(k)
                }
                mutated = true
            }
        }
        if (mutated) {
            persistLocked()
        }
    }

    override suspend fun getCheckpoint(direction: String, msgId: String, partId: Int): TransferCheckpoint? = mutex.withLock {
        ensureLoadedLocked()
        val k = TransferCheckpoint.buildKey(direction, msgId, partId)
        val sealed = sealedCheckpoints[k] ?: return@withLock null
        val metaKey = ensureMetaKeyLocked()
        val cp = LocalMetaCacheCodec.openCheckpoint(metaKey, k, sealed)
        val nowSec = nowSecProvider()
        if (cp == null || (cp.expiresAt > 0L && cp.expiresAt < nowSec)) {
            sealedCheckpoints.remove(k)
            persistLocked()
            return@withLock null
        }
        cp
    }

    override suspend fun putCheckpoint(cp: TransferCheckpoint) = mutex.withLock {
        ensureLoadedLocked()
        val k = TransferCheckpoint.buildKey(cp.direction, cp.msgId, cp.partId)
        val metaKey = ensureMetaKeyLocked()
        sealedCheckpoints[k] = LocalMetaCacheCodec.sealCheckpoint(metaKey, cp.copy(key = k))
        persistLocked()
    }

    override suspend fun deleteCheckpoint(direction: String, msgId: String, partId: Int): Unit = mutex.withLock {
        ensureLoadedLocked()
        val k = TransferCheckpoint.buildKey(direction, msgId, partId)
        if (sealedCheckpoints.remove(k) != null) {
            persistLocked()
        }
    }

    suspend fun listWebShares(noteId: String? = null): List<WebShareRecord> = mutex.withLock {
        ensureLoadedLocked()
        val nowSec = nowSecProvider()
        val before = webShares.size
        webShares.removeAll { it.expiresAt in 1L..nowSec }
        if (webShares.size != before) {
            persistLocked()
        }
        val cleanNote = noteId?.trim().orEmpty()
        if (cleanNote.isEmpty()) webShares.toList() else webShares.filter { it.noteId == cleanNote }
    }

    suspend fun saveWebShare(record: WebShareRecord) = mutex.withLock {
        ensureLoadedLocked()
        val nowSec = nowSecProvider()
        webShares.removeAll { it.id == record.id || it.expiresAt in 1L..nowSec }
        webShares.add(0, record)
        while (webShares.size > 100) {
            webShares.removeAt(webShares.lastIndex)
        }
        persistLocked()
    }

    suspend fun deleteWebShare(shareId: String) = mutex.withLock {
        ensureLoadedLocked()
        if (webShares.removeAll { it.id == shareId }) {
            persistLocked()
        }
    }

    suspend fun retainWebShares(activeIds: Set<String>) = mutex.withLock {
        ensureLoadedLocked()
        val nowSec = nowSecProvider()
        val before = webShares.size
        webShares.removeAll { it.id !in activeIds || it.expiresAt in 1L..nowSec }
        if (webShares.size != before) {
            persistLocked()
        }
    }

    suspend fun getSpacesSnapshot(): Pair<Map<String, SharedSpaceRecord>, Map<String, IncomingSpaceInvite>> = mutex.withLock {
        ensureLoadedLocked()
        LinkedHashMap(sharedSpaces) to LinkedHashMap(incomingSpaceInvites)
    }

    suspend fun getSharedSpace(spaceId: String): SharedSpaceRecord? = mutex.withLock {
        ensureLoadedLocked()
        sharedSpaces[spaceId.trim().lowercase()]
    }

    suspend fun putSharedSpace(record: SharedSpaceRecord) = mutex.withLock {
        ensureLoadedLocked()
        val cid = record.id.trim().lowercase()
        if (!SharedSpaceCoordinator.isValidSpaceId(cid)) return@withLock
        sharedSpaces[cid] = record.copy(id = cid)
        persistLocked()
    }

    suspend fun deleteSharedSpace(spaceId: String) = mutex.withLock {
        ensureLoadedLocked()
        if (sharedSpaces.remove(spaceId.trim().lowercase()) != null) {
            persistLocked()
        }
    }

    suspend fun putIncomingSpaceInvite(invite: IncomingSpaceInvite) = mutex.withLock {
        ensureLoadedLocked()
        val cid = invite.spaceId.trim().lowercase()
        if (!SharedSpaceCoordinator.isValidSpaceId(cid)) return@withLock
        incomingSpaceInvites[cid] = invite.copy(spaceId = cid)
        persistLocked()
    }

    suspend fun removeIncomingSpaceInvite(spaceId: String): IncomingSpaceInvite? = mutex.withLock {
        ensureLoadedLocked()
        val removed = incomingSpaceInvites.remove(spaceId.trim().lowercase())
        if (removed != null) persistLocked()
        removed
    }

    suspend fun removeIncomingSpaceInviteIfFrom(spaceId: String, fromDeviceId: String) = mutex.withLock {
        ensureLoadedLocked()
        val cid = spaceId.trim().lowercase()
        val inv = incomingSpaceInvites[cid]
        if (inv != null && inv.fromDeviceId.equals(fromDeviceId, ignoreCase = true)) {
            incomingSpaceInvites.remove(cid)
            persistLocked()
        }
    }

    suspend fun removePeerFromSpaces(peerId: String) = mutex.withLock {
        ensureLoadedLocked()
        val clean = peerId.trim().lowercase()
        if (clean.isEmpty()) return@withLock
        var dirty = false
        for (sid in sharedSpaces.keys.toList()) {
            val sp = sharedSpaces[sid] ?: continue
            if (clean in sp.members) {
                val updated = LinkedHashMap(sp.members)
                updated.remove(clean)
                sharedSpaces[sid] = sp.copy(members = updated)
                dirty = true
            }
        }
        val toDrop = incomingSpaceInvites.values.filter { it.fromDeviceId.equals(clean, ignoreCase = true) }.map { it.spaceId }
        for (sid in toDrop) {
            incomingSpaceInvites.remove(sid)
            dirty = true
        }
        if (dirty) persistLocked()
    }
}
