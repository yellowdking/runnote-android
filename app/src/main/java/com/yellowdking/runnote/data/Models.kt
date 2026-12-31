package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import com.yellowdking.runnote.core.relay.RelayGateManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.time.temporal.ChronoUnit

const val DEFAULT_OCR_PORT: Int = 18620
const val SORT_STEP: Double = 1000.0

val VALID_NOTE_TYPES: Set<String> = setOf("text", "sketch", "mindmap", "topology", "voice")
val VALID_DIAGRAM_EMBED_TYPES: Set<String> = setOf("sketch", "mindmap", "topology")

@Serializable
data class LinkedDiagramEmbed(
    val id: String = "",
    val sourceNoteId: String,
    val type: String = "sketch",
    val title: String = "未命名图示",
    val assetId: String = "",
    val updatedAt: String = "",
)

val RunNoteJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = true
}

@Serializable
data class Notebook(
    val id: String,
    val name: String,
    val color: String = "#4B8B78",
)

fun normalizeOcrMode(@Suppress("UNUSED_PARAMETER") raw: String?): String =
    RelayGateManager.MODE_OFFLINE

@Serializable
data class OcrConfig(
    val host: String = "",
    val port: Int = 0,
    val autoIndex: Boolean = true,
    val mode: String = RelayGateManager.MODE_OFFLINE,
) {
    val configured: Boolean
        get() = true
}

fun OcrConfig.effectiveEndpoint(): Pair<String, Int> = "" to 0

@Serializable
data class AppConfig(
    val theme: String = "light",
    val idleLockMin: Int = 0,
    val notebooks: List<Notebook> = defaultNotebooks(),
    val lastNoteId: String? = null,
    val ocr: OcrConfig = OcrConfig(),
    val voice: VoiceConfig = VoiceConfig(),
)

@Serializable
data class SyncPeerInfo(
    val label: String = "已配对设备",
    val platform: String = "",
    val lastSyncedRev: Int = 0,
    val lastSyncedHash: String = "",
    val peerLastHash: String = "",
    val lastSyncedAt: String = "",
    val autoPush: Boolean = false,
    val syncedAssetIds: List<String> = emptyList(),
)

typealias PeerSyncRecord = SyncPeerInfo

@Serializable
data class SyncMeta(
    val rev: Int = 1,
    val contentHash: String = "",
    val baseHash: String = "",
    val lastModifiedBy: String = "",
    val ocrAssetIds: List<String> = emptyList(),
    val peers: Map<String, SyncPeerInfo> = emptyMap(),
    val ocrText: String = "",
)

@Serializable
data class SyncedPeerSummary(
    val deviceId: String,
    val label: String,
    val platform: String = "",
    val lastSyncedRev: Int = 0,
    val lastSyncedHash: String = "",
    val peerLastHash: String = "",
    val lastSyncedAt: String = "",
    val autoPush: Boolean = false,
)

@Serializable
data class NoteLockInfo(
    val enabled: Boolean = false,
    val salt: String = "",
    val iterations: Int = 120_000,
    val verifier: String = "",
    val biometricAllowed: Boolean = true,
    val updatedAt: String = "",
)

@Serializable
data class Note(
    val schemaVersion: Int = 2,
    val id: String,
    val type: String = "text",
    val title: String = "未命名笔记",
    val notebookId: String? = null,
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val favorite: Boolean = false,
    val trashed: Boolean = false,
    val trashedAt: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
    val sortOrder: Double = 0.0,
    val content: JsonObject = defaultContentForType(type),
    val conflictOf: String? = null,
    val spaceOwnerId: String = "",
    val spaceSourceNoteId: String = "",
    val noteLock: NoteLockInfo? = null,
    val syncMeta: SyncMeta = SyncMeta(),
)

@Serializable
data class NoteSummary(
    val id: String,
    val type: String,
    val title: String,
    val notebookId: String? = null,
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val favorite: Boolean = false,
    val trashed: Boolean = false,
    val trashedAt: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
    val sortOrder: Double = 0.0,
    val rev: Int = 1,
    val contentHash: String = "",
    val syncBadge: String = "none",
    val syncedPeers: List<SyncedPeerSummary> = emptyList(),
    val autoPush: Boolean = false,
    val excerpt: String = "",
    val searchText: String = "",
    val ocrText: String = "",
    val noteLocked: Boolean = false,
    val noteLockBiometric: Boolean = false,
    val conflictOf: String? = null,
    val spaceOwnerId: String = "",
    val spaceSourceNoteId: String = "",
)

@Serializable
data class SearchResult(
    val summary: NoteSummary,
    val snippet: String = "",
    val matchSource: String = "content",
)

typealias SearchResultItem = SearchResult

@Serializable
data class NoteVersionSummary(
    val versionId: String,
    val createdAt: String,
    val label: String = "",
    val auto: Boolean = true,
    val title: String = "",
    val excerpt: String = "",
)

@Serializable
data class NoteVersion(
    val versionId: String,
    val noteId: String,
    val createdAt: String,
    val label: String = "",
    val auto: Boolean = true,
    val title: String = "",
    val excerpt: String = "",
    val fingerprint: String = "",
    val note: Note,
)

@Serializable
data class VaultStatus(
    val exists: Boolean,
    val unlocked: Boolean,
    val authMode: String? = null,
    val dataDir: String = "",
    val appVersion: String = "1.0.0",
    val corrupt: Boolean = false,
) {
    val hasPassword: Boolean
        get() = exists && authMode == "password"
}

@Serializable
data class IncomingMergeResult(
    val action: String,
    val note: Note,
    val summary: NoteSummary,
    val conflictCopy: NoteSummary? = null,
)

@Serializable
data class RestoreResult(
    val status: VaultStatus,
    val needsUnlock: Boolean,
)

// ---- Typed content helpers for mobile editors ----

@Serializable
data class ViewportState(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val zoom: Double = 1.0,
)

@Serializable
data class SketchStroke(
    val id: String,
    val tool: String = "pen",
    val color: String = "#4B8B78",
    val width: Double = 3.5,
    val opacity: Double = 1.0,
    val points: List<List<Double>> = emptyList(),
)

@Serializable
data class MindMapNode(
    val id: String,
    val parentId: String? = null,
    val text: String = "",
    val color: String = "#4B8B78",
    val collapsed: Boolean = false,
    val order: Int = 0,
    val notes: String = "",
)

@Serializable
data class TopologyGroup(
    val id: String,
    val title: String = "",
    val subnet: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val w: Double = 320.0,
    val h: Double = 200.0,
    val color: String = "#4B8B78",
)

@Serializable
data class TopologyNode(
    val id: String,
    val deviceType: String = "pc",
    val name: String = "",
    val ip: String = "",
    val mac: String = "",
    val role: String = "",
    val status: String = "online",
    val notes: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val color: String = "#4B8B78",
)

@Serializable
data class TopologyLink(
    val id: String,
    val from: String,
    val fromPort: String = "right",
    val to: String,
    val toPort: String = "left",
    val style: String = "orthogonal",
    val label: String = "",
    val vlan: String = "",
    val bandwidth: String = "",
    val dashed: Boolean = false,
    val color: String = "#4B8B78",
)

@Serializable
data class VideoMarker(
    val id: String,
    val timeMs: Long,
    val text: String,
)

@Serializable
data class VideoAttachmentData(
    val id: String,
    val assetId: String,
    val posterAssetId: String = "",
    val fileName: String,
    val mime: String = "video/mp4",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val markers: List<VideoMarker> = emptyList(),
    val transcript: String = "",
    val segments: List<TranscriptSegment> = emptyList(),
)

fun parseTextVideoAttachments(content: JsonObject): List<VideoAttachmentData> {
    val arr = content["videoAttachments"] as? JsonArray ?: return emptyList()
    return arr.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (id.isEmpty() || !SAFE_ID_REGEX.matches(id) || !ASSET_ID_REGEX.matches(aid)) return@mapNotNull null
        val posterAid = obj["posterAssetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?.takeIf { ASSET_ID_REGEX.matches(it) }.orEmpty()
        val fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "视频.mp4" }
        val mime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { "video/mp4" } ?: "video/mp4"
        val dur = obj["durationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val sz = obj["sizeBytes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val markers = (obj["markers"] as? JsonArray)?.mapNotNull { mEl ->
            val mObj = mEl as? JsonObject ?: return@mapNotNull null
            val mTxt = mObj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (mTxt.isEmpty()) return@mapNotNull null
            val mId = mObj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifEmpty { "vmk-${System.nanoTime()}" }
            val mTime = mObj["timeMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            VideoMarker(id = mId, timeMs = mTime.coerceAtLeast(0L), text = mTxt)
        }?.sortedBy { it.timeMs }.orEmpty()
        val transcript = obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val segs = (obj["segments"] as? JsonArray)?.mapNotNull { sEl ->
            val sObj = sEl as? JsonObject ?: return@mapNotNull null
            val sTxt = sObj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (sTxt.isEmpty()) return@mapNotNull null
            val st = sObj["startMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            val ed = sObj["endMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: st
            val spk = sObj["speaker"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            TranscriptSegment(
                startMs = st.coerceAtLeast(0L),
                endMs = ed.coerceAtLeast(st),
                text = sTxt,
                speaker = spk,
            )
        }.orEmpty()
        VideoAttachmentData(
            id = id,
            assetId = aid,
            posterAssetId = posterAid,
            fileName = fileName,
            mime = mime,
            durationMs = dur.coerceAtLeast(0L),
            sizeBytes = sz.coerceAtLeast(0L),
            markers = markers,
            transcript = transcript,
            segments = segs,
        )
    }
}

fun encodeVideoAttachmentJson(video: VideoAttachmentData): JsonObject = buildJsonObject {
    put("id", video.id)
    put("assetId", video.assetId.lowercase())
    if (video.posterAssetId.isNotBlank()) put("posterAssetId", video.posterAssetId.lowercase())
    put("fileName", video.fileName)
    put("mime", video.mime.ifBlank { "video/mp4" })
    put("durationMs", video.durationMs.coerceAtLeast(0L))
    put("sizeBytes", video.sizeBytes.coerceAtLeast(0L))
    put("markers", buildJsonArray {
        video.markers.sortedBy { it.timeMs }.forEach { mk ->
            add(buildJsonObject {
                put("id", mk.id)
                put("timeMs", mk.timeMs.coerceAtLeast(0L))
                put("text", mk.text)
            })
        }
    })
    put("transcript", video.transcript)
    put("segments", buildJsonArray {
        video.segments.forEach { ts ->
            add(buildJsonObject {
                put("startMs", ts.startMs)
                put("endMs", ts.endMs)
                put("text", ts.text)
                if (ts.speaker.isNotBlank()) put("speaker", ts.speaker)
            })
        }
    })
}

fun utcNowIso(): String =
    Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

fun defaultNotebooks(): List<Notebook> = listOf(
    Notebook(id = "nb-inbox", name = "随手记", color = "#4B8B78"),
    Notebook(id = "nb-network", name = "网络与设备", color = "#4E7FA8"),
    Notebook(id = "nb-ideas", name = "灵感与规划", color = "#C88A52"),
)

fun defaultTitleForType(type: String): String =
    NoteBlockRegistry.defaultTitleForType(type)

fun defaultContentForType(type: String): JsonObject =
    NoteBlockRegistry.defaultContentForType(type)

fun canonicalJsonString(element: JsonElement): String {
    val sb = StringBuilder()
    appendCanonicalJson(element, sb)
    return sb.toString()
}

private fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

private fun appendCanonicalJson(element: JsonElement, sb: StringBuilder) {
    when (element) {
        is JsonNull -> sb.append("null")
        is JsonPrimitive -> {
            if (element.isString) {
                sb.append(RunNoteJson.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(nfc(element.content))))
            } else {
                val raw = element.content
                val d = raw.toDoubleOrNull()
                if (d != null && d.isFinite() && d == kotlin.math.truncate(d) && d >= Long.MIN_VALUE.toDouble() && d <= Long.MAX_VALUE.toDouble()) {
                    sb.append(d.toLong().toString())
                } else {
                    sb.append(RunNoteJson.encodeToString(JsonPrimitive.serializer(), element))
                }
            }
        }
        is JsonArray -> {
            sb.append('[')
            element.forEachIndexed { idx, child ->
                if (idx > 0) sb.append(',')
                appendCanonicalJson(child, sb)
            }
            sb.append(']')
        }
        is JsonObject -> {
            sb.append('{')
            val normEntries = element.entries
                .map { (k, v) -> nfc(k) to v }
                .sortedBy { it.first }
            normEntries.forEachIndexed { idx, (k, v) ->
                if (idx > 0) sb.append(',')
                sb.append(RunNoteJson.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(k)))
                sb.append(':')
                appendCanonicalJson(v, sb)
            }
            sb.append('}')
        }
    }
}

fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hex = CharArray(digest.size * 2)
    val digits = "0123456789abcdef"
    for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        hex[i * 2] = digits[v ushr 4]
        hex[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(hex)
}

/**
 * Canonical NFC SHA-256 content hash matching Windows/macOS/iOS RunNote byte-for-byte.
 */
fun computeNoteContentHash(note: Note): String {
    val sortedTags = note.tags
        .map { nfc(it.trim()) }
        .filter { it.isNotEmpty() }
        .sorted()
    val normLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock)
    val payload = buildJsonObject {
        put("content", note.content)
        if (normLock != null) {
            put(
                "noteLock",
                buildJsonObject {
                    put("biometricAllowed", JsonPrimitive(normLock.biometricAllowed))
                    put("enabled", JsonPrimitive(true))
                    put("iterations", JsonPrimitive(normLock.iterations))
                    put("salt", JsonPrimitive(nfc(normLock.salt)))
                    put("updatedAt", JsonPrimitive(nfc(normLock.updatedAt)))
                    put("verifier", JsonPrimitive(nfc(normLock.verifier)))
                },
            )
        }
        put("tags", buildJsonArray { sortedTags.forEach { add(JsonPrimitive(it)) } })
        put("title", nfc(note.title.trim()))
        put("type", nfc(note.type))
    }
    return sha256Hex(canonicalJsonString(payload).toByteArray(Charsets.UTF_8))
}

fun normalizeSyncMeta(raw: SyncMeta?, note: Note): SyncMeta {
    val chash = computeNoteContentHash(note)
    val src = raw ?: return SyncMeta(rev = 1, contentHash = chash)
    val cleanPeers = LinkedHashMap<String, SyncPeerInfo>()
    for ((pid, pinfo) in src.peers) {
        if (pid.isBlank()) continue
        val cleanSyncedAssets = pinfo.syncedAssetIds
            .map { it.trim().lowercase() }
            .filter { ASSET_ID_REGEX.matches(it) }
            .distinct()
        cleanPeers[pid] = pinfo.copy(
            label = pinfo.label.ifBlank { "已配对设备" },
            lastSyncedRev = pinfo.lastSyncedRev.coerceAtLeast(0),
            syncedAssetIds = cleanSyncedAssets,
        )
    }
    val dedupAssets = src.ocrAssetIds
        .map { it.trim().lowercase() }
        .filter { ASSET_ID_REGEX.matches(it) }
        .distinct()
    return SyncMeta(
        rev = src.rev.coerceAtLeast(1),
        contentHash = src.contentHash.ifBlank { chash },
        baseHash = src.baseHash,
        lastModifiedBy = src.lastModifiedBy,
        ocrAssetIds = dedupAssets,
        peers = cleanPeers,
        ocrText = src.ocrText.take(4000),
    )
}

fun summarizeSyncMeta(syncMeta: SyncMeta): Triple<String, List<SyncedPeerSummary>, Boolean> {
    if (syncMeta.peers.isEmpty()) return Triple("none", emptyList(), false)
    val chash = syncMeta.contentHash
    var allSynced = true
    var anyAutoPush = false
    val list = mutableListOf<SyncedPeerSummary>()
    for ((pid, info) in syncMeta.peers) {
        if (chash.isBlank() || info.lastSyncedHash != chash) {
            allSynced = false
        }
        if (info.autoPush) anyAutoPush = true
        list.add(
            SyncedPeerSummary(
                deviceId = pid,
                label = info.label.ifBlank { "已配对设备" },
                platform = info.platform,
                lastSyncedRev = info.lastSyncedRev,
                lastSyncedHash = info.lastSyncedHash,
                peerLastHash = info.peerLastHash,
                lastSyncedAt = info.lastSyncedAt,
                autoPush = info.autoPush,
            )
        )
    }
    list.sortByDescending { it.lastSyncedAt }
    val badge = if (allSynced) "synced" else "dirty"
    return Triple(badge, list, anyAutoPush)
}

fun extractSearchAndExcerpt(note: Note): Pair<String, String> =
    NoteBlockRegistry.extractNoteSearchAndExcerpt(note)

fun makeNoteSummary(
    note: Note,
    prevOcrText: String = "",
    fallbackSortOrder: Double = 0.0,
): NoteSummary {
    val normLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock)
    val isLocked = normLock != null
    val (rawSearchText, rawExcerpt) = extractSearchAndExcerpt(note)
    val normSync = normalizeSyncMeta(note.syncMeta, note)
    val (badge, peersList, autoPush) = summarizeSyncMeta(normSync)
    val now = utcNowIso()
    return NoteSummary(
        id = note.id,
        type = note.type,
        title = note.title.ifBlank { "未命名笔记" },
        notebookId = note.notebookId,
        tags = note.tags,
        pinned = note.pinned,
        favorite = note.favorite,
        trashed = note.trashed,
        trashedAt = if (note.trashed) note.trashedAt else null,
        createdAt = note.createdAt.ifBlank { now },
        updatedAt = note.updatedAt.ifBlank { now },
        sortOrder = if (note.sortOrder.isNaN()) fallbackSortOrder else note.sortOrder,
        rev = normSync.rev,
        contentHash = normSync.contentHash,
        syncBadge = badge,
        syncedPeers = peersList,
        autoPush = autoPush,
        excerpt = if (isLocked) "已加锁" else rawExcerpt,
        searchText = if (isLocked) "" else rawSearchText,
        ocrText = if (isLocked) "" else prevOcrText.ifEmpty { normSync.ocrText }.take(4000),
        noteLocked = isLocked,
        noteLockBiometric = normLock?.biometricAllowed ?: false,
        conflictOf = note.conflictOf,
        spaceOwnerId = note.spaceOwnerId.trim().lowercase(),
        spaceSourceNoteId = note.spaceSourceNoteId.trim(),
    )
}

fun buildSeedNotes(): List<Note> {
    val now = utcNowIso()
    val quickMd = "# 润记\n\n支持图文、涂鸦、思维导图与网络拓扑。\n\n- [x] 本地随时记录\n- [ ] 打开「多端同步」与电脑互传笔记"
    return listOf(
        Note(
            id = "seed-quickstart",
            type = "text",
            title = "快速上手",
            notebookId = "nb-inbox",
            tags = listOf("指南"),
            pinned = true,
            favorite = true,
            createdAt = now,
            updatedAt = now,
            sortOrder = 0.0,
            content = buildJsonObject {
                put("html", markdownToHtml(quickMd))
                put("markdown", quickMd)
                put("embeds", buildJsonArray {})
            },
        ),
        Note(
            id = "seed-topology",
            type = "topology",
            title = "家庭网络拓扑",
            notebookId = "nb-network",
            tags = listOf("网络拓扑", "家庭"),
            favorite = true,
            createdAt = now,
            updatedAt = now,
            sortOrder = 1000.0,
            content = buildJsonObject {
                put("gridSnap", true)
                put("viewport", buildJsonObject { put("x", 24); put("y", 24); put("zoom", 0.9) })
                put("groups", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "grp-core")
                        put("title", "核心网络")
                        put("subnet", "192.168.1.0/24")
                        put("x", 32); put("y", 32); put("w", 464); put("h", 208)
                        put("color", "#4B8B78")
                    })
                })
                put("nodes", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "dev-router"); put("deviceType", "router")
                        put("name", "主路由器"); put("ip", "192.168.1.1")
                        put("role", "网关"); put("status", "online")
                        put("x", 64); put("y", 96); put("color", "#4B8B78")
                    })
                    add(buildJsonObject {
                        put("id", "dev-nas"); put("deviceType", "nas")
                        put("name", "家庭 NAS"); put("ip", "192.168.1.10")
                        put("role", "存储与备份"); put("status", "online")
                        put("x", 288); put("y", 96); put("color", "#4E7FA8")
                    })
                })
                put("links", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "lnk-1"); put("from", "dev-router"); put("fromPort", "right")
                        put("to", "dev-nas"); put("toPort", "left")
                        put("style", "orthogonal"); put("bandwidth", "2.5G"); put("color", "#4B8B78")
                    })
                })
            },
        ),
        Note(
            id = "seed-mindmap",
            type = "mindmap",
            title = "灵感与规划",
            notebookId = "nb-ideas",
            tags = listOf("思维导图"),
            createdAt = now,
            updatedAt = now,
            sortOrder = 2000.0,
            content = defaultContentForType("mindmap"),
        ),
        Note(
            id = "seed-sketch",
            type = "sketch",
            title = "随手涂鸦",
            notebookId = "nb-ideas",
            tags = listOf("涂鸦"),
            createdAt = now,
            updatedAt = now,
            sortOrder = 3000.0,
            content = defaultContentForType("sketch"),
        ),
    )
}
