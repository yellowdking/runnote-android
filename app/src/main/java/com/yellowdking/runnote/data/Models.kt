package com.yellowdking.runnote.data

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
import kotlin.math.roundToInt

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

fun normalizeOcrMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
    "custom" -> "custom"
    "builtin_cn" -> "builtin_cn"
    else -> "builtin"
}

@Serializable
data class OcrConfig(
    val host: String = "",
    val port: Int = DEFAULT_OCR_PORT,
    val autoIndex: Boolean = true,
    val mode: String = "builtin",
) {
    val configured: Boolean
        get() = when (normalizeOcrMode(mode)) {
            "builtin_cn" -> OcrClient.hasBuiltinOcr()
            "custom" -> host.isNotBlank()
            else -> false
        }
}

fun OcrConfig.effectiveEndpoint(): Pair<String, Int> =
    when (normalizeOcrMode(mode)) {
        "builtin_cn" -> OcrClient.unsealBuiltinEndpoint()
        "custom" -> host to port
        else -> "" to DEFAULT_OCR_PORT
    }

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
)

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
    val lastSyncedAt: String = "",
    val autoPush: Boolean = false,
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
    val syncBadge: String = "none",
    val syncedPeers: List<SyncedPeerSummary> = emptyList(),
    val autoPush: Boolean = false,
    val excerpt: String = "",
    val searchText: String = "",
    val ocrText: String = "",
)

@Serializable
data class SearchResult(
    val summary: NoteSummary,
    val snippet: String = "",
    val matchSource: String = "content",
)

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

fun utcNowIso(): String =
    Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

fun defaultNotebooks(): List<Notebook> = listOf(
    Notebook(id = "nb-inbox", name = "随手记", color = "#4B8B78"),
    Notebook(id = "nb-network", name = "网络与设备", color = "#4E7FA8"),
    Notebook(id = "nb-ideas", name = "灵感与规划", color = "#C88A52"),
)

fun defaultTitleForType(type: String): String = when (type) {
    "sketch" -> "未命名涂鸦画板"
    "mindmap" -> "未命名思维导图"
    "topology" -> "未命名网络拓扑"
    "voice" -> "未命名语音笔记"
    else -> "未命名图文笔记"
}

fun defaultContentForType(type: String): JsonObject = when (type) {
    "voice" -> encodeVoiceNoteContent(VoiceClipData(id = "voice", title = "未命名语音笔记"))
    "sketch" -> buildJsonObject {
        put("background", "dot")
        put("viewport", buildJsonObject {
            put("x", 0)
            put("y", 0)
            put("zoom", 1)
        })
        put("strokes", buildJsonArray {})
        put("shapes", buildJsonArray {})
    }
    "mindmap" -> buildJsonObject {
        put("layout", "balanced")
        put("viewport", buildJsonObject {
            put("x", 0)
            put("y", 0)
            put("zoom", 1)
        })
        put("rootId", "root")
        put("nodes", buildJsonObject {
            put("root", buildJsonObject {
                put("id", "root")
                put("parentId", JsonNull)
                put("text", "中心主题")
                put("color", "#4B8B78")
                put("collapsed", false)
                put("order", 0)
            })
            put("n1", buildJsonObject {
                put("id", "n1")
                put("parentId", "root")
                put("text", "分支想法一")
                put("color", "#4E7FA8")
                put("collapsed", false)
                put("order", 0)
            })
            put("n2", buildJsonObject {
                put("id", "n2")
                put("parentId", "root")
                put("text", "分支想法二")
                put("color", "#C88A52")
                put("collapsed", false)
                put("order", 1)
            })
        })
    }
    "topology" -> buildJsonObject {
        put("gridSnap", true)
        put("viewport", buildJsonObject {
            put("x", 0)
            put("y", 0)
            put("zoom", 1)
        })
        put("groups", buildJsonArray {})
        put("nodes", buildJsonArray {})
        put("links", buildJsonArray {})
    }
    else -> buildJsonObject {
        put("html", "<p></p>")
        put("markdown", "")
        put("embeds", buildJsonArray {})
    }
}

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
            val normalized = if (element.isString) JsonPrimitive(nfc(element.content)) else element
            sb.append(RunNoteJson.encodeToString(JsonPrimitive.serializer(), normalized))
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
    val payload = buildJsonObject {
        put("content", note.content)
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
        cleanPeers[pid] = pinfo.copy(
            label = pinfo.label.ifBlank { "已配对设备" },
            lastSyncedRev = pinfo.lastSyncedRev.coerceAtLeast(0),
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
                lastSyncedAt = info.lastSyncedAt,
                autoPush = info.autoPush,
            )
        )
    }
    list.sortByDescending { it.lastSyncedAt }
    val badge = if (allSynced) "synced" else "dirty"
    return Triple(badge, list, anyAutoPush)
}

// ---- HTML <-> Markdown & Search Extraction (aligned with Windows vault.py) ----

private val HTML_TAG_REGEX = Regex("<[^>]+>")
private val WS_REGEX = Regex("\\s+")
internal val ASSET_ID_REGEX = Regex("^[a-f0-9]{64}$")
internal val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,96}$")
private val TEXT_ASSET_REF_REGEX = Regex("""(?:data-asset-id=["']|asset://)([a-f0-9]{64})""", RegexOption.IGNORE_CASE)
private val MD_ASSET_IMG_REGEX = Regex("^!\\[([^\\]]*)\\]\\(asset://([a-fA-F0-9]{64})\\)$")
private val MD_INLINE_ASSET_IMG_REGEX = Regex("!\\[[^\\]]*\\]\\(asset://[a-f0-9]{64}\\)", RegexOption.IGNORE_CASE)
private val MD_VOICE_BLOCK_REGEX = Regex("^!\\[([^\\]]*)\\]\\(voice://([A-Za-z0-9_-]{1,96})\\)$")
private val MD_INLINE_VOICE_REGEX = Regex("!\\[[^\\]]*\\]\\(voice://[A-Za-z0-9_-]{1,96}\\)", RegexOption.IGNORE_CASE)
private val MD_DOC_BLOCK_REGEX = Regex("^!\\[([^\\]]*)\\]\\(doc://([A-Za-z0-9_-]{1,96})\\)$")
private val MD_INLINE_DOC_REGEX = Regex("!\\[[^\\]]*\\]\\(doc://[A-Za-z0-9_-]{1,96}\\)", RegexOption.IGNORE_CASE)
private val MD_LINKED_DIAGRAM_FOOTER_REGEX = Regex(
    "(?:^|\\n+)(?:---\\s*\\n+)?##\\s*关联图示\\s*\\n+(?:-\\s*\\[[^\\]]*\\]\\(runnote://note/[^)]*\\)(?:\\s*\\([^)]*\\))?\\s*\\n*)+",
    RegexOption.MULTILINE,
)
private val HTML_LINKED_DIAGRAM_FOOTER_REGEX = Regex(
    "(?:<hr\\s*/?>\\s*)?<h2[^>]*>\\s*关联图示\\s*</h2>\\s*<ul>(?:\\s*<li[^>]*>.*?runnote://note/.*?\\s*</li>)+\\s*</ul>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

fun stripLegacyDiagramFooterMarkdown(md: String): String =
    if (md.isBlank()) "" else MD_LINKED_DIAGRAM_FOOTER_REGEX.replace(md, "\n").trim()

fun parseLinkedDiagramEmbeds(content: JsonObject): List<LinkedDiagramEmbed> {
    val arr = content["embeds"] as? JsonArray ?: return emptyList()
    val out = ArrayList<LinkedDiagramEmbed>()
    for ((idx, el) in arr.withIndex()) {
        val obj = el as? JsonObject ?: continue
        val srcId = obj["sourceNoteId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (srcId.isEmpty() || srcId.equals("undefined", ignoreCase = true) || !SAFE_ID_REGEX.matches(srcId)) continue
        val rawType = obj["type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val dtype = if (rawType in VALID_DIAGRAM_EMBED_TYPES) rawType else "sketch"
        val eid = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "emb-$idx-$srcId" }
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "未命名图示" }
        val aid = (
            obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["snapshotAssetId"]?.jsonPrimitive?.contentOrNull?.trim()
            ).orEmpty().lowercase().takeIf { ASSET_ID_REGEX.matches(it) }.orEmpty()
        val updatedAt = obj["updatedAt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        out.add(
            LinkedDiagramEmbed(
                id = eid,
                sourceNoteId = srcId,
                type = dtype,
                title = title,
                assetId = aid,
                updatedAt = updatedAt,
            )
        )
    }
    return out
}

fun sanitizeTextNoteContent(content: JsonObject): JsonObject {
    val rawMd = content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rawHtml = content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
    var cleanMd = stripLegacyDiagramFooterMarkdown(rawMd)
    var cleanHtml = if (rawHtml.isNotEmpty()) HTML_LINKED_DIAGRAM_FOOTER_REGEX.replace(rawHtml, "") else ""

    val rawEmbeds = content["embeds"] as? JsonArray
    var hadInvalidEmbed = false
    val validDiagramElements = ArrayList<JsonObject>()
    if (rawEmbeds != null) {
        var combinedLc = "$cleanHtml\n$cleanMd".lowercase()
        for (el in rawEmbeds) {
            val obj = el as? JsonObject
            if (obj == null) {
                hadInvalidEmbed = true
                continue
            }
            val srcId = obj["sourceNoteId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (srcId.isNotEmpty() && !srcId.equals("undefined", ignoreCase = true) && SAFE_ID_REGEX.matches(srcId)) {
                val rawType = obj["type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                val dtype = if (rawType in VALID_DIAGRAM_EMBED_TYPES) rawType else "sketch"
                validDiagramElements.add(
                    if (rawType == dtype && srcId == obj["sourceNoteId"]?.jsonPrimitive?.contentOrNull) {
                        obj
                    } else {
                        buildJsonObject {
                            for ((k, v) in obj) put(k, v)
                            put("sourceNoteId", srcId)
                            put("type", dtype)
                        }
                    }
                )
            } else {
                hadInvalidEmbed = true
                val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                if (ASSET_ID_REGEX.matches(aid) && aid !in combinedLc) {
                    cleanMd = if (cleanMd.isNotEmpty()) "$cleanMd\n\n![图片](asset://$aid)" else "![图片](asset://$aid)"
                    val fig = """<figure class="rn-image-block" contenteditable="false" data-asset-id="$aid" data-width="100"><img data-asset-id="$aid" alt="图片" /></figure>"""
                    cleanHtml = if (cleanHtml.isNotEmpty()) "$cleanHtml$fig" else fig
                    combinedLc += "\n$aid"
                }
            }
        }
    }

    val mdChanged = (rawMd.isNotEmpty() && cleanMd != rawMd.trim()) || (rawMd.isEmpty() && cleanMd.isNotEmpty())
    val htmlChanged = cleanHtml != rawHtml
    if (!hadInvalidEmbed && !mdChanged && !htmlChanged) {
        return content
    }

    return buildJsonObject {
        for ((k, v) in content) put(k, v)
        if (mdChanged) {
            put("markdown", if (rawMd.endsWith("\n") && cleanMd.isNotEmpty()) "$cleanMd\n" else cleanMd)
        }
        if (htmlChanged) {
            put("html", cleanHtml.ifBlank { if (cleanMd.isNotEmpty()) markdownToHtml(cleanMd) else "<p></p>" })
        }
        if (hadInvalidEmbed) {
            put("embeds", buildJsonArray { validDiagramElements.forEach { add(it) } })
        }
    }
}
private val MD_HEADING_REGEX = Regex("^(#{1,3})\\s+(.*)$")
private val MD_CHECKLIST_REGEX = Regex("^[-*]\\s+\\[([ xX])\\]\\s*(.*)$")
private val MD_UL_REGEX = Regex("^[-*+]\\s+(.*)$")
private val MD_OL_REGEX = Regex("^\\d+\\.\\s+(.*)$")

fun escapeHtml(text: String): String = buildString(text.length) {
    for (ch in text) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#x27;")
            else -> append(ch)
        }
    }
}

fun unescapeHtml(text: String): String = text
    .replace("&quot;", "\"")
    .replace("&#x27;", "'")
    .replace("&#39;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&amp;", "&")

fun stripHtml(markup: String): String =
    unescapeHtml(HTML_TAG_REGEX.replace(markup, " ")).replace(WS_REGEX, " ").trim()

private val GFM_SEP_CELL_REGEX = Regex("^:?-+:?$")

internal fun parseGfmTableAlignments(line: String): List<String?>? {
    val trimmed = line.trim()
    if ('|' !in trimmed || '-' !in trimmed || "\\|" in trimmed) return null
    val withoutLead = if (trimmed.startsWith("|")) trimmed.substring(1) else trimmed
    val body = if (withoutLead.endsWith("|")) withoutLead.dropLast(1) else withoutLead
    val parts = body.split('|')
    if (parts.isEmpty()) return null
    val aligns = mutableListOf<String?>()
    for (part in parts) {
        val c = part.trim()
        if (!GFM_SEP_CELL_REGEX.matches(c)) return null
        val left = c.startsWith(":")
        val right = c.endsWith(":")
        aligns.add(
            when {
                left && right -> "center"
                left -> "left"
                right -> "right"
                else -> null
            }
        )
    }
    return aligns
}

internal fun isGfmTableSeparator(line: String): Boolean = parseGfmTableAlignments(line) != null

internal fun parseGfmTableCells(line: String): List<String>? {
    val trimmed = line.trim()
    if ('|' !in trimmed) return null
    val hasOuterPipe = trimmed.startsWith("|") || (trimmed.endsWith("|") && !trimmed.endsWith("\\|"))
    val start = if (trimmed.startsWith("|")) 1 else 0
    val end = if (trimmed.endsWith("|") && !trimmed.endsWith("\\|")) trimmed.length - 1 else trimmed.length
    if (start > end) return null

    val cells = mutableListOf<String>()
    val buf = StringBuilder()
    var inBacktick = false
    var sawUnescapedInnerPipe = false
    var i = start
    while (i < end) {
        val ch = trimmed[i]
        if (ch == '\\' && i + 1 < end && trimmed[i + 1] == '|') {
            buf.append('|')
            i += 2
            continue
        }
        if (ch == '`') {
            inBacktick = !inBacktick
            buf.append(ch)
            i++
            continue
        }
        if (ch == '|' && !inBacktick) {
            sawUnescapedInnerPipe = true
            cells.add(buf.toString().trim())
            buf.setLength(0)
            i++
            continue
        }
        buf.append(ch)
        i++
    }
    if (!hasOuterPipe && !sawUnescapedInnerPipe) return null
    cells.add(buf.toString().trim())
    return cells
}

fun parseImageAltMeta(rawAlt: String): Triple<String, Int, String> {
    val s = rawAlt.trim()
    val pipeIdx = s.lastIndexOf('|')
    if (pipeIdx < 0) return Triple(s.ifBlank { "图片" }, 100, "none")
    val base = s.substring(0, pipeIdx).trim().ifBlank { "图片" }
    val meta = s.substring(pipeIdx + 1)
    var wVal: Int? = null
    var wrapVal = "none"
    var matched = false
    for (part in meta.split(',')) {
        val tok = part.trim().lowercase()
        if (tok.startsWith("w=")) {
            val n = tok.substring(2).toIntOrNull()
            if (n != null) {
                wVal = n.coerceIn(20, 100)
                matched = true
            }
        } else if (tok.startsWith("wrap=")) {
            val wr = tok.substring(5)
            if (wr == "none" || wr == "left" || wr == "right") {
                wrapVal = wr
                matched = true
            }
        }
    }
    if (!matched) return Triple(s.ifBlank { "图片" }, 100, "none")
    val effW = wVal ?: if (wrapVal == "left" || wrapVal == "right") 45 else 100
    return Triple(base, effW, wrapVal)
}

fun computeLinearImageResizePercent(
    startPct: Int,
    totalDeltaWinPx: Float,
    frozenFullWidthPx: Float,
    wrapMode: String = "none",
): Int {
    val dir = if (wrapMode == "right") -1f else 1f
    val safeFull = frozenFullWidthPx.coerceAtLeast(240f)
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65 else 100
    val clampedStart = startPct.coerceIn(20, maxPct)
    val deltaPct = (((totalDeltaWinPx * dir) / safeFull) * 100f).roundToInt()
    return (clampedStart + deltaPct).coerceIn(20, maxPct)
}

fun formatImageAltMeta(baseAlt: String, widthPercent: Int = 100, wrapMode: String = "none"): String {
    val cleanBase = baseAlt.substringBefore('|').replace("]", "").trim().ifBlank { "图片" }
    val w = widthPercent.coerceIn(20, 100)
    val wr = if (wrapMode == "left" || wrapMode == "right") wrapMode else "none"
    val parts = ArrayList<String>(2)
    if (w != 100) parts.add("w=$w")
    if (wr != "none") parts.add("wrap=$wr")
    return if (parts.isEmpty()) cleanBase else "$cleanBase|${parts.joinToString(",")}"
}

fun markdownToHtml(mdText: String): String {
    val lines = mdText.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    val out = mutableListOf<String>()
    var inCode = false
    val codeLines = mutableListOf<String>()
    var listMode: String? = null

    fun closeList() {
        when (listMode) {
            "ol" -> out.add("</ol>")
            "ul", "checklist" -> out.add("</ul>")
        }
        listMode = null
    }

    fun inline(text: String): String {
        var esc = escapeHtml(text)
        esc = Regex("`([^`]+)`").replace(esc, "<code>$1</code>")
        esc = Regex("\\*\\*([^*]+)\\*\\*").replace(esc, "<strong>$1</strong>")
        esc = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)").replace(esc, "<em>$1</em>")
        esc = Regex("==([^=]+)==").replace(esc, "<mark>$1</mark>")
        return esc
    }

    var idx = 0
    while (idx < lines.size) {
        val rawLine = lines[idx]
        val stripped = rawLine.trim()
        if (stripped.startsWith("```")) {
            closeList()
            if (inCode) {
                out.add("<pre><code>${escapeHtml(codeLines.joinToString("\n"))}</code></pre>")
                codeLines.clear()
                inCode = false
            } else {
                inCode = true
            }
            idx++
            continue
        }
        if (inCode) {
            codeLines.add(rawLine)
            idx++
            continue
        }
        if (stripped.isEmpty()) {
            closeList()
            idx++
            continue
        }

        if ('|' in stripped && idx + 1 < lines.size) {
            val aligns = parseGfmTableAlignments(lines[idx + 1])
            val headerCells = if (aligns != null) parseGfmTableCells(stripped) else null
            if (aligns != null && headerCells != null && headerCells.size == aligns.size && headerCells.isNotEmpty()) {
                closeList()
                val colCount = headerCells.size
                val thead = "<thead><tr>" + headerCells.mapIndexed { c, cellVal ->
                    val al = aligns[c]
                    val attr = if (al != null) """ align="$al"""" else ""
                    "<th$attr>${inline(cellVal)}</th>"
                }.joinToString("") + "</tr></thead>"
                idx += 2
                val bodyRows = mutableListOf<String>()
                while (idx < lines.size) {
                    val rowTrimmed = lines[idx].trim()
                    if (rowTrimmed.isEmpty() || rowTrimmed.startsWith("```") || '|' !in rowTrimmed) {
                        break
                    }
                    if (!rowTrimmed.startsWith("|") && (
                            MD_HEADING_REGEX.matches(rowTrimmed) ||
                                rowTrimmed.startsWith(">") ||
                                MD_UL_REGEX.matches(rowTrimmed) ||
                                MD_OL_REGEX.matches(rowTrimmed)
                            )
                    ) {
                        break
                    }
                    val rowCells = parseGfmTableCells(rowTrimmed) ?: break
                    val tr = "<tr>" + (0 until colCount).joinToString("") { c ->
                        val al = aligns[c]
                        val attr = if (al != null) """ align="$al"""" else ""
                        "<td$attr>${inline(rowCells.getOrElse(c) { "" })}</td>"
                    } + "</tr>"
                    bodyRows.add(tr)
                    idx++
                }
                val tbody = "<tbody>" + bodyRows.joinToString("") + "</tbody>"
                out.add("<table>$thead$tbody</table>")
                continue
            }
        }

        val headingMatch = MD_HEADING_REGEX.matchEntire(stripped)
        if (headingMatch != null) {
            closeList()
            val lvl = headingMatch.groupValues[1].length
            out.add("<h$lvl>${inline(headingMatch.groupValues[2].trim())}</h$lvl>")
            idx++
            continue
        }

        val checklistMatch = MD_CHECKLIST_REGEX.matchEntire(stripped)
        if (checklistMatch != null) {
            if (listMode != "checklist") {
                closeList()
                out.add("""<ul class="checklist">""")
                listMode = "checklist"
            }
            val checked = if (checklistMatch.groupValues[1].equals("x", ignoreCase = true)) "true" else "false"
            out.add("""<li data-checked="$checked">${inline(checklistMatch.groupValues[2].trim())}</li>""")
            idx++
            continue
        }

        val ulMatch = MD_UL_REGEX.matchEntire(stripped)
        if (ulMatch != null) {
            if (listMode != "ul") {
                closeList()
                out.add("<ul>")
                listMode = "ul"
            }
            out.add("<li>${inline(ulMatch.groupValues[1].trim())}</li>")
            idx++
            continue
        }

        val olMatch = MD_OL_REGEX.matchEntire(stripped)
        if (olMatch != null) {
            if (listMode != "ol") {
                closeList()
                out.add("<ol>")
                listMode = "ol"
            }
            out.add("<li>${inline(olMatch.groupValues[1].trim())}</li>")
            idx++
            continue
        }

        val voiceMatch = MD_VOICE_BLOCK_REGEX.matchEntire(stripped)
        if (voiceMatch != null) {
            closeList()
            val vid = escapeHtml(voiceMatch.groupValues[2].trim())
            out.add("""<div class="rn-voice-block" contenteditable="false" data-voice-id="$vid"></div>""")
            idx++
            continue
        }

        val docMatch = MD_DOC_BLOCK_REGEX.matchEntire(stripped)
        if (docMatch != null) {
            closeList()
            val did = escapeHtml(docMatch.groupValues[2].trim())
            out.add("""<div class="rn-doc-block" contenteditable="false" data-doc-id="$did"></div>""")
            idx++
            continue
        }

        val imgMatch = MD_ASSET_IMG_REGEX.matchEntire(stripped)
        if (imgMatch != null) {
            closeList()
            val (baseAlt, imgW, imgWrap) = parseImageAltMeta(imgMatch.groupValues[1])
            val altEsc = escapeHtml(baseAlt)
            val aid = imgMatch.groupValues[2].lowercase()
            val wrapAttr = if (imgWrap == "left" || imgWrap == "right") """ data-wrap="$imgWrap"""" else ""
            out.add(
                """<figure class="rn-image-block" contenteditable="false" data-asset-id="$aid" data-width="$imgW"$wrapAttr><img data-asset-id="$aid" alt="$altEsc" /></figure>"""
            )
            idx++
            continue
        }

        if (stripped.startsWith(">")) {
            closeList()
            out.add("<blockquote>${inline(stripped.trimStart('>').trim())}</blockquote>")
            idx++
            continue
        }

        closeList()
        out.add("<p>${inline(stripped)}</p>")
        idx++
    }

    if (inCode) {
        out.add("<pre><code>${escapeHtml(codeLines.joinToString("\n"))}</code></pre>")
    }
    closeList()
    return out.joinToString("").ifEmpty { "<p></p>" }
}

private fun inlineHtmlToMd(fragment: String): String {
    var s = fragment
    s = Regex("<(?:strong|b)[^>]*>(.*?)</(?:strong|b)>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s, "**$1**")
    s = Regex("<(?:em|i)[^>]*>(.*?)</(?:em|i)>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s, "*$1*")
    s = Regex("<code[^>]*>(.*?)</code>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s, "`$1`")
    s = Regex("<mark[^>]*>(.*?)</mark>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s, "==$1==")
    return unescapeHtml(HTML_TAG_REGEX.replace(s, "")).trim()
}

fun htmlToMarkdown(htmlText: String): String {
    if (htmlText.isBlank()) return ""
    var s = htmlText.replace("\u0000", "").replace("\r\n", "\n")

    val codeStashes = ArrayList<String>()
    fun stashCode(renderedMd: String): String {
        val idx = codeStashes.size
        codeStashes.add(renderedMd)
        return "\u0000RNCODE_${idx}\u0000"
    }

    s = Regex("<pre[^>]*><code[^>]*>(.*?)</code></pre>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val inner = unescapeHtml(HTML_TAG_REGEX.replace(m.groupValues[1], ""))
            "\n" + stashCode("```\n$inner\n```") + "\n"
        }

    s = Regex("<code[^>]*>(.*?)</code>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val inner = unescapeHtml(HTML_TAG_REGEX.replace(m.groupValues[1], ""))
            stashCode("`$inner`")
        }

    val trRegex = Regex("<tr[^>]*>(.*?)</tr>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    val cellRegex = Regex("<(th|td)([^>]*)>(.*?)</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    val alignAttrRegex = Regex("""\balign\s*=\s*["']?(left|center|right)["']?""", RegexOption.IGNORE_CASE)
    val textAlignCssRegex = Regex("""text-align\s*:\s*(left|center|right)""", RegexOption.IGNORE_CASE)
    val cellBreakRegex = Regex("(?:</p>|</div>|<br\\s*/?>)", RegexOption.IGNORE_CASE)
    s = Regex("<table[^>]*>(.*?)</table>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val rows = mutableListOf<List<String>>()
            val rowAligns = mutableListOf<List<String?>>()
            for (trMatch in trRegex.findAll(m.groupValues[1])) {
                val vals = mutableListOf<String>()
                val aligns = mutableListOf<String?>()
                for (cMatch in cellRegex.findAll(trMatch.groupValues[1])) {
                    val attrs = cMatch.groupValues[2]
                    val al = (alignAttrRegex.find(attrs) ?: textAlignCssRegex.find(attrs))
                        ?.groupValues?.get(1)?.lowercase()
                    aligns.add(al)
                    val flattened = cellBreakRegex.replace(cMatch.groupValues[3], " ")
                    vals.add(
                        inlineHtmlToMd(flattened)
                            .replace(WS_REGEX, " ")
                            .trim()
                            .replace("|", "\\|")
                    )
                }
                if (vals.isNotEmpty()) {
                    rows.add(vals)
                    rowAligns.add(aligns)
                }
            }
            val colCount = rows.maxOfOrNull { it.size } ?: 0
            if (rows.isEmpty() || colCount == 0) {
                ""
            } else {
                val hdrAligns = rowAligns[0]
                val delims = (0 until colCount).map { c ->
                    when (hdrAligns.getOrElse(c) { null }) {
                        "left" -> ":---"
                        "center" -> ":---:"
                        "right" -> "---:"
                        else -> "---"
                    }
                }
                val mdRows = mutableListOf<String>()
                mdRows.add("| " + (0 until colCount).joinToString(" | ") { rows[0].getOrElse(it) { "" } } + " |")
                mdRows.add("| " + delims.joinToString(" | ") + " |")
                for (r in 1 until rows.size) {
                    mdRows.add("| " + (0 until colCount).joinToString(" | ") { rows[r].getOrElse(it) { "" } } + " |")
                }
                "\n" + mdRows.joinToString("\n") + "\n"
            }
        }

    for (lvl in 1..3) {
        val prefix = "#".repeat(lvl)
        s = Regex("<h$lvl[^>]*>(.*?)</h$lvl>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .replace(s) { m -> "\n$prefix ${inlineHtmlToMd(m.groupValues[1]).replace(WS_REGEX, " ").trim()}\n" }
    }

    s = Regex("<blockquote[^>]*>(.*?)</blockquote>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val withBreaks = Regex("(?:</p>|<div>|</div>|<br\\s*/?>)", RegexOption.IGNORE_CASE)
                .replace(m.groupValues[1], "\n")
            val inner = inlineHtmlToMd(withBreaks)
            val quoted = inner.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n") { "> $it" }
            if (quoted.isEmpty()) "\n" else "\n$quoted\n"
        }

    s = Regex("""<li[^>]*data-checked=["']true["'][^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n- [x] ${inlineHtmlToMd(m.groupValues[1])}" }

    s = Regex("""<li[^>]*data-checked=["']false["'][^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n- [ ] ${inlineHtmlToMd(m.groupValues[1])}" }

    s = Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n- ${inlineHtmlToMd(m.groupValues[1])}" }

    s = Regex("""<div[^>]*data-voice-id=["']([A-Za-z0-9_-]{1,96})["'][^>]*>.*?</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n![语音](voice://${m.groupValues[1].trim()})\n" }

    s = Regex("""<div[^>]*data-doc-id=["']([A-Za-z0-9_-]{1,96})["'][^>]*>.*?</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n![文档](doc://${m.groupValues[1].trim()})\n" }

    val figWidthRegex = Regex("""data-width=["'](\d+)["']""", RegexOption.IGNORE_CASE)
    val figWrapRegex = Regex("""data-wrap=["'](none|left|right)["']""", RegexOption.IGNORE_CASE)
    val figAltRegex = Regex("""<img[^>]*\balt=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    s = Regex("""<figure[^>]*data-asset-id=["']([a-f0-9]{64})["'][^>]*>.*?</figure>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val full = m.value
            val aid = m.groupValues[1].lowercase()
            val rawAlt = figAltRegex.find(full)?.groupValues?.get(1)?.let { unescapeHtml(it) } ?: "image"
            val (_, parsedW, parsedWr) = parseImageAltMeta(rawAlt)
            val w = figWidthRegex.find(full)?.groupValues?.get(1)?.toIntOrNull() ?: parsedW
            val wr = figWrapRegex.find(full)?.groupValues?.get(1)?.lowercase() ?: parsedWr
            "\n![${formatImageAltMeta("image", w, wr)}](asset://$aid)\n"
        }

    s = Regex("""<img[^>]*data-asset-id=["']([a-f0-9]{64})["'][^>]*/?>""", RegexOption.IGNORE_CASE)
        .replace(s, "\n![image](asset://$1)\n")

    s = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n${inlineHtmlToMd(m.groupValues[1])}\n" }

    s = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE).replace(s, "\n")
    s = unescapeHtml(HTML_TAG_REGEX.replace(s, ""))

    val cleaned = mutableListOf<String>()
    var blanks = 0
    for (ln in s.lines().map { it.trimEnd() }) {
        if (ln.isBlank()) {
            blanks++
            if (blanks <= 1 && cleaned.isNotEmpty()) cleaned.add("")
        } else {
            blanks = 0
            cleaned.add(ln)
        }
    }
    var out = cleaned.joinToString("\n").trim()
    for (i in codeStashes.indices) {
        out = out.replace("\u0000RNCODE_${i}\u0000", codeStashes[i])
    }
    return out.trim()
}

private fun extractSketchShapeTexts(shapes: JsonArray?): List<String> =
    shapes?.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val shapeType = (
            obj["type"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["kind"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            )?.trim()?.lowercase()
        if (shapeType == "text") {
            obj["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }.orEmpty()

fun extractSearchAndExcerpt(note: Note): Pair<String, String> {
    val content = note.content
    val parts = mutableListOf<String>()
    var excerpt = ""

    when (note.type) {
        "text" -> {
            val sanitized = sanitizeTextNoteContent(content)
            val htmlStr = sanitized["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mdStr = sanitized["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val rawPlain = stripHtml(htmlStr).ifBlank { stripHtml(markdownToHtml(mdStr)) }
            val plain = MD_INLINE_DOC_REGEX.replace(
                MD_INLINE_VOICE_REGEX.replace(
                    MD_INLINE_ASSET_IMG_REGEX.replace(rawPlain, " "),
                    " ",
                ),
                " ",
            ).replace(WS_REGEX, " ").trim()
            if (plain.isNotEmpty()) parts.add(plain)
            val diagrams = parseLinkedDiagramEmbeds(sanitized)
            diagrams.forEach { emb ->
                if (emb.title.isNotBlank()) parts.add(emb.title)
            }
            val docAttachments = parseTextDocAttachments(sanitized)
            docAttachments.forEach { doc ->
                if (doc.fileName.isNotBlank()) parts.add(doc.fileName)
                if (doc.summary.isNotBlank()) parts.add(doc.summary)
            }
            val voiceClips = parseTextVoiceClips(sanitized)
            voiceClips.forEach { vc ->
                if (vc.title.isNotBlank()) parts.add(vc.title)
                if (vc.summaryNote.isNotBlank()) parts.add(vc.summaryNote)
                if (vc.transcript.isNotBlank()) parts.add(vc.transcript)
                vc.translation?.text?.takeIf { it.isNotBlank() }?.let(parts::add)
                vc.annotations.forEach { ann -> if (ann.text.isNotBlank()) parts.add(ann.text) }
            }
            val imgCount = TEXT_ASSET_REF_REGEX
                .findAll("$htmlStr\n$mdStr")
                .map { it.groupValues[1].lowercase() }
                .distinct()
                .count()
            excerpt = when {
                plain.isNotEmpty() -> plain.take(96)
                docAttachments.isNotEmpty() -> "[文档 · ${docAttachments.size}]"
                voiceClips.isNotEmpty() -> {
                    val firstTx = voiceClips.firstNotNullOfOrNull { it.transcript.takeIf { t -> t.isNotBlank() } }
                    firstTx?.take(96) ?: "[语音 · ${voiceClips.size}段]"
                }
                imgCount > 0 -> "[图片 · ${imgCount}张]"
                diagrams.isNotEmpty() -> "[关联图示 · ${diagrams.size}]"
                else -> ""
            }
        }
        "voice" -> {
            val vData = parseVoiceNoteContent(content)
            if (vData.transcript.isNotBlank()) parts.add(vData.transcript)
            vData.translation?.text?.takeIf { it.isNotBlank() }?.let(parts::add)
            if (vData.summaryNote.isNotBlank()) parts.add(vData.summaryNote)
            vData.annotations.forEach { ann ->
                if (ann.text.isNotBlank()) parts.add(ann.text)
            }
            excerpt = when {
                vData.transcript.isNotBlank() -> vData.transcript.replace(WS_REGEX, " ").trim().take(96)
                vData.annotations.isNotEmpty() -> {
                    vData.annotations.take(3).joinToString(" · ") { "[${formatAudioDurationMs(it.timestampMs)}] ${it.text}" }.take(96)
                }
                vData.summaryNote.isNotBlank() -> vData.summaryNote.replace(WS_REGEX, " ").trim().take(96)
                vData.segments.isNotEmpty() || vData.durationMs > 0L -> "[语音 · ${formatAudioDurationMs(vData.durationMs)}]"
                else -> "空白语音笔记"
            }
        }
        "mindmap" -> {
            val nodesObj = content["nodes"] as? JsonObject
            val labels = mutableListOf<String>()
            val nodeNotes = mutableListOf<String>()
            nodesObj?.values?.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val memo = obj["notes"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (text.isNotEmpty()) labels.add(text)
                if (memo.isNotEmpty()) nodeNotes.add(memo)
            }
            parts.addAll(labels)
            parts.addAll(nodeNotes)
            excerpt = labels.take(5).joinToString(" · ").take(96)
        }
        "topology" -> {
            val groups = content["groups"] as? JsonArray
            groups?.forEach { g ->
                val obj = g as? JsonObject ?: return@forEach
                listOf("title", "subnet").forEach { k ->
                    obj[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(parts::add)
                }
            }
            val nodes = content["nodes"] as? JsonArray
            val deviceNames = mutableListOf<String>()
            nodes?.forEach { n ->
                val obj = n as? JsonObject ?: return@forEach
                obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(deviceNames::add)
                listOf("name", "ip", "mac", "role", "notes", "deviceType").forEach { k ->
                    obj[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(parts::add)
                }
            }
            val links = content["links"] as? JsonArray
            links?.forEach { l ->
                val obj = l as? JsonObject ?: return@forEach
                listOf("label", "vlan", "bandwidth").forEach { k ->
                    obj[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(parts::add)
                }
            }
            val count = nodes?.size ?: 0
            excerpt = if (count > 0) {
                "$count 台设备 · ${deviceNames.take(4).joinToString(" / ")}".take(96)
            } else {
                "空白网络拓扑"
            }
        }
        "sketch" -> {
            val shapes = content["shapes"] as? JsonArray
            val strokes = content["strokes"] as? JsonArray
            val texts = extractSketchShapeTexts(shapes)
            parts.addAll(texts)
            excerpt = if (texts.isNotEmpty()) {
                texts.take(4).joinToString(" · ").take(96)
            } else {
                val sc = strokes?.size ?: 0
                val shc = shapes?.size ?: 0
                if (sc > 0 || shc > 0) "$sc 笔手绘 · $shc 个图形" else "空白涂鸦画板"
            }
        }
    }

    val searchText = parts.joinToString(" ").replace(WS_REGEX, " ").trim().take(4000)
    return searchText to excerpt
}

fun makeNoteSummary(
    note: Note,
    prevOcrText: String = "",
    fallbackSortOrder: Double = 0.0,
): NoteSummary {
    val (searchText, excerpt) = extractSearchAndExcerpt(note)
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
        syncBadge = badge,
        syncedPeers = peersList,
        autoPush = autoPush,
        excerpt = excerpt,
        searchText = searchText,
        ocrText = prevOcrText.ifEmpty { normSync.ocrText }.take(4000),
    )
}

private fun formatDocAttachmentExportMarkdown(doc: DocAttachmentData): String {
    val lines = ArrayList<String>()
    lines.add("> **[文档]** ${doc.fileName.ifBlank { "未命名文档" }}")
    if (doc.summary.isNotBlank()) {
        doc.summary.trim().lines().filter { it.isNotBlank() }.forEach { ln ->
            lines.add("> ${ln.trim()}")
        }
    }
    return lines.joinToString("\n")
}

private fun formatVoiceClipExportMarkdown(vc: VoiceClipData): String {
    val lines = ArrayList<String>()
    lines.add("> **[语音]** ${vc.title.ifBlank { "语音片段" }}（${formatAudioDurationMs(vc.durationMs)}）")
    if (vc.summaryNote.isNotBlank()) {
        vc.summaryNote.trim().lines().filter { it.isNotBlank() }.forEach { ln ->
            lines.add("> ${ln.trim()}")
        }
    }
    for (ann in vc.annotations) {
        if (ann.text.isNotBlank()) {
            lines.add("> - **[${formatAudioDurationMs(ann.timestampMs)}]** ${ann.text.trim()}")
        }
    }
    if (vc.transcript.isNotBlank()) {
        vc.transcript.trim().lines().filter { it.isNotBlank() }.forEach { ln ->
            lines.add("> ${ln.trim()}")
        }
    }
    vc.translation?.takeIf { it.text.isNotBlank() }?.let { tr ->
        lines.add("> **译文 (${tr.targetLang})**：${tr.text.trim()}")
    }
    return lines.joinToString("\n")
}

fun exportNoteAsMarkdown(note: Note): String {
    val sb = StringBuilder()
    val title = note.title.ifBlank { "未命名笔记" }
    sb.append("# ").append(title).append("\n")
    if (note.tags.isNotEmpty()) {
        sb.append("\n标签：").append(note.tags.joinToString(" ") { "#$it" }).append("\n")
    }

    val content = note.content
    when (note.type) {
        "text" -> {
            val sanitized = sanitizeTextNoteContent(content)
            val htmlStr = sanitized["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mdStr = sanitized["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val docs = parseTextDocAttachments(sanitized)
            val docById = docs.associateBy { it.id }
            val voices = parseTextVoiceClips(sanitized)
            val voiceById = voices.associateBy { it.id }
            val diagrams = parseLinkedDiagramEmbeds(sanitized)

            val usedDocIds = HashSet<String>()
            val usedVoiceIds = HashSet<String>()

            var body = mdStr.trim().ifBlank { htmlToMarkdown(htmlStr) }
            body = Regex("""!\[([^\]]*)\]\(doc://([A-Za-z0-9_-]{1,96})\)""", RegexOption.IGNORE_CASE)
                .replace(body) { m ->
                    val alt = m.groupValues[1].trim()
                    val did = m.groupValues[2].trim()
                    val matched = docById[did] ?: docs.firstOrNull { it.id.equals(did, ignoreCase = true) }
                    if (matched != null) {
                        usedDocIds.add(matched.id)
                        formatDocAttachmentExportMarkdown(matched)
                    } else {
                        "> **[文档]** ${alt.ifBlank { did }}"
                    }
                }
            body = Regex("""!\[([^\]]*)\]\(voice://([A-Za-z0-9_-]{1,96})\)""", RegexOption.IGNORE_CASE)
                .replace(body) { m ->
                    val alt = m.groupValues[1].trim()
                    val vid = m.groupValues[2].trim()
                    val matched = voiceById[vid] ?: voices.firstOrNull { it.id.equals(vid, ignoreCase = true) }
                    if (matched != null) {
                        usedVoiceIds.add(matched.id)
                        formatVoiceClipExportMarkdown(matched)
                    } else {
                        "> **[语音]** ${alt.ifBlank { "语音片段" }}"
                    }
                }

            val sections = ArrayList<String>()
            if (body.isNotBlank()) {
                sections.add(body)
            }
            for (doc in docs) {
                if (doc.id !in usedDocIds) {
                    sections.add(formatDocAttachmentExportMarkdown(doc))
                }
            }
            for (vc in voices) {
                if (vc.id !in usedVoiceIds) {
                    sections.add(formatVoiceClipExportMarkdown(vc))
                }
            }
            if (diagrams.isNotEmpty()) {
                val diagLines = ArrayList<String>(diagrams.size + 2)
                diagLines.add("## 关联图示")
                diagLines.add("")
                for (emb in diagrams) {
                    val typeLabel = when (emb.type) {
                        "mindmap" -> "思维导图"
                        "topology" -> "网络拓扑"
                        else -> "涂鸦画板"
                    }
                    diagLines.add("- ${emb.title.ifBlank { "未命名图示" }}（$typeLabel）")
                }
                sections.add(diagLines.joinToString("\n"))
            }
            if (sections.isNotEmpty()) {
                sb.append("\n").append(sections.joinToString("\n\n")).append("\n")
            }
        }
        "mindmap" -> {
            val nodesObj = content["nodes"] as? JsonObject
            if (nodesObj.isNullOrEmpty()) {
                sb.append("\n> 空白思维导图\n")
            } else {
                val rootId = content["rootId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val nodeMap = LinkedHashMap<String, JsonObject>()
                for ((k, v) in nodesObj) {
                    val obj = v as? JsonObject ?: continue
                    val nid = obj["id"]?.jsonPrimitive?.contentOrNull?.ifBlank { k } ?: k
                    nodeMap[nid] = obj
                }
                val childrenByParent = LinkedHashMap<String, MutableList<Pair<String, JsonObject>>>()
                for ((nid, obj) in nodeMap) {
                    val pid = obj["parentId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    childrenByParent.getOrPut(pid) { mutableListOf() }.add(nid to obj)
                }
                for (list in childrenByParent.values) {
                    list.sortWith(
                        compareBy<Pair<String, JsonObject>> {
                            it.second["order"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
                        }.thenBy { it.first }
                    )
                }
                val visited = HashSet<String>()
                sb.append("\n")
                fun emitNode(nid: String, depth: Int) {
                    if (!visited.add(nid)) return
                    val obj = nodeMap[nid] ?: return
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "未命名节点" } ?: "未命名节点"
                    val memo = obj["notes"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (depth == 0) {
                        sb.append("## ").append(text).append("\n")
                        if (memo.isNotEmpty()) {
                            for (line in memo.lines()) {
                                if (line.isNotBlank()) sb.append("> ").append(line.trim()).append("\n")
                            }
                        }
                    } else {
                        val indent = "  ".repeat((depth - 1).coerceAtLeast(0))
                        sb.append(indent).append("- ").append(text).append("\n")
                        if (memo.isNotEmpty()) {
                            for (line in memo.lines()) {
                                if (line.isNotBlank()) sb.append(indent).append("  > ").append(line.trim()).append("\n")
                            }
                        }
                    }
                    val children = childrenByParent[nid].orEmpty()
                    for ((cid, _) in children) {
                        emitNode(cid, depth + 1)
                    }
                }
                if (rootId.isNotEmpty() && rootId in nodeMap) {
                    emitNode(rootId, 0)
                }
                for (nid in nodeMap.keys) {
                    if (nid !in visited) {
                        val pid = nodeMap[nid]?.get("parentId")?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (pid.isEmpty() || pid !in nodeMap) {
                            emitNode(nid, if (rootId.isEmpty()) 0 else 1)
                        }
                    }
                }
                for (nid in nodeMap.keys) {
                    if (nid !in visited) {
                        emitNode(nid, 1)
                    }
                }
            }
        }
        "topology" -> {
            val groups = content["groups"] as? JsonArray
            val nodes = content["nodes"] as? JsonArray
            val links = content["links"] as? JsonArray
            val nodeNames = LinkedHashMap<String, String>()
            if ((groups?.size ?: 0) == 0 && (nodes?.size ?: 0) == 0 && (links?.size ?: 0) == 0) {
                sb.append("\n> 空白网络拓扑\n")
            } else {
                if (!groups.isNullOrEmpty()) {
                    sb.append("\n## 分组\n\n")
                    for (g in groups) {
                        val obj = g as? JsonObject ?: continue
                        val gTitle = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "未命名分组" } ?: "未命名分组"
                        val subnet = obj["subnet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        sb.append("- **").append(gTitle).append("**")
                        if (subnet.isNotEmpty()) sb.append(" (`").append(subnet).append("`)")
                        sb.append("\n")
                    }
                }
                if (!nodes.isNullOrEmpty()) {
                    sb.append("\n## 设备节点\n\n")
                    for (n in nodes) {
                        val obj = n as? JsonObject ?: continue
                        val nid = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "未命名设备" } ?: "未命名设备"
                        if (nid.isNotEmpty()) nodeNames[nid] = name
                        val dtype = obj["deviceType"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val ip = obj["ip"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val mac = obj["mac"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val role = obj["role"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val status = obj["status"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val memo = obj["notes"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val meta = listOfNotNull(
                            dtype.takeIf { it.isNotEmpty() }?.let { "类型: $it" },
                            ip.takeIf { it.isNotEmpty() }?.let { "IP: $it" },
                            mac.takeIf { it.isNotEmpty() }?.let { "MAC: $it" },
                            role.takeIf { it.isNotEmpty() }?.let { "角色: $it" },
                            status.takeIf { it.isNotEmpty() }?.let { "状态: $it" },
                        )
                        sb.append("- **").append(name).append("**")
                        if (meta.isNotEmpty()) sb.append(" — ").append(meta.joinToString(" · "))
                        sb.append("\n")
                        if (memo.isNotEmpty()) {
                            sb.append("  > ").append(memo.replace("\n", " ")).append("\n")
                        }
                    }
                }
                if (!links.isNullOrEmpty()) {
                    sb.append("\n## 连接关系\n\n")
                    for (l in links) {
                        val obj = l as? JsonObject ?: continue
                        val fromId = obj["from"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val toId = obj["to"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val fromName = nodeNames[fromId] ?: fromId.ifEmpty { "?" }
                        val toName = nodeNames[toId] ?: toId.ifEmpty { "?" }
                        val bw = obj["bandwidth"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val vlan = obj["vlan"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val extras = listOfNotNull(
                            bw.takeIf { it.isNotEmpty() },
                            vlan.takeIf { it.isNotEmpty() }?.let { "VLAN $it" },
                            label.takeIf { it.isNotEmpty() },
                        )
                        sb.append("- ").append(fromName).append(" -> ").append(toName)
                        if (extras.isNotEmpty()) sb.append(" (").append(extras.joinToString(" · ")).append(")")
                        sb.append("\n")
                    }
                }
            }
        }
        "sketch" -> {
            val strokes = content["strokes"] as? JsonArray
            val shapes = content["shapes"] as? JsonArray
            val sc = strokes?.size ?: 0
            val shc = shapes?.size ?: 0
            val texts = extractSketchShapeTexts(shapes)
            sb.append("\n")
            if (sc == 0 && shc == 0) {
                sb.append("> 空白涂鸦画板\n")
            } else {
                sb.append("- 画布元素：").append(sc).append(" 笔手绘 · ").append(shc).append(" 个图形\n")
                for (t in texts) {
                    sb.append("- ").append(t).append("\n")
                }
            }
        }
        "voice" -> {
            val vData = parseVoiceNoteContent(content)
            sb.append("\n- 时长：").append(formatAudioDurationMs(vData.durationMs))
                .append("（").append(vData.segments.size).append(" 段录音）\n")
            if (vData.summaryNote.isNotBlank()) {
                sb.append("\n## 备注\n\n").append(vData.summaryNote.trim()).append("\n")
            }
            if (vData.annotations.isNotEmpty()) {
                sb.append("\n## 时间点批注\n\n")
                for (ann in vData.annotations) {
                    sb.append("- **[").append(formatAudioDurationMs(ann.timestampMs)).append("]** ")
                        .append(ann.text).append("\n")
                }
            }
            if (vData.transcript.isNotBlank()) {
                sb.append("\n## 语音转写\n\n").append(vData.transcript.trim()).append("\n")
            }
            vData.translation?.takeIf { it.text.isNotBlank() }?.let { tr ->
                sb.append("\n## 译文 (").append(tr.targetLang).append(")\n\n")
                    .append(tr.text.trim()).append("\n")
            }
        }
        else -> {
            sb.append("\n").append(note.content.toString()).append("\n")
        }
    }
    return sb.toString().trimEnd() + "\n"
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

private val INLINE_MEDIA_MD_BLOCK_REGEX = Regex("""!\[([^\]]*)\]\((asset|voice|doc)://([A-Za-z0-9_-]+)\)""")

sealed interface NoteBodyBlock {
    data class Text(val text: String) : NoteBodyBlock
    data class Image(
        val assetId: String,
        val alt: String = "图片",
        val widthPercent: Int = 100,
        val wrapMode: String = "none",
    ) : NoteBodyBlock
    data class Voice(val voiceId: String) : NoteBodyBlock
    data class Doc(val docId: String) : NoteBodyBlock
}

/**
 * Splits note Markdown into alternating [NoteBodyBlock.Text], [NoteBodyBlock.Image], [NoteBodyBlock.Voice], and [NoteBodyBlock.Doc] blocks
 * so editors render inline visual media cards with zero raw `![图片](asset://...)` / `![语音](voice://...)` / `![文档](doc://...)` syntax exposed,
 * while guaranteeing a [NoteBodyBlock.Text] slot before, between, and after every media block.
 */
fun parseNoteBodyBlocks(
    markdown: String,
    knownAssetIds: List<String> = emptyList(),
    knownVoiceIds: List<String> = emptyList(),
    knownDocIds: List<String> = emptyList(),
): List<NoteBodyBlock> {
    val norm = markdown.replace("\r\n", "\n").replace('\r', '\n')
    val matches = INLINE_MEDIA_MD_BLOCK_REGEX.findAll(norm).toList()
    val referencedIds = HashSet<String>(matches.size)
    val referencedVoiceIds = HashSet<String>(matches.size)
    val referencedDocIds = HashSet<String>(matches.size)
    val out = ArrayList<NoteBodyBlock>(matches.size * 2 + 3)

    if (matches.isEmpty()) {
        val extras = knownAssetIds
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        val voiceExtras = knownVoiceIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val docExtras = knownDocIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (extras.isEmpty() && voiceExtras.isEmpty() && docExtras.isEmpty()) {
            out.add(NoteBodyBlock.Text(norm))
            return out
        }
        val cleanLead = if (norm.endsWith("\n")) norm.dropLast(1) else norm
        out.add(NoteBodyBlock.Text(cleanLead))
        for (aid in extras) {
            out.add(NoteBodyBlock.Image(assetId = aid, alt = "图片"))
            out.add(NoteBodyBlock.Text(""))
        }
        for (vid in voiceExtras) {
            out.add(NoteBodyBlock.Voice(voiceId = vid))
            out.add(NoteBodyBlock.Text(""))
        }
        for (did in docExtras) {
            out.add(NoteBodyBlock.Doc(docId = did))
            out.add(NoteBodyBlock.Text(""))
        }
        return out
    }

    var cursor = 0
    for ((idx, m) in matches.withIndex()) {
        var rawSlice = norm.substring(cursor, m.range.first)
        if (idx > 0 && rawSlice.startsWith("\n")) {
            rawSlice = rawSlice.substring(1)
        }
        if (rawSlice.endsWith("\n")) {
            rawSlice = rawSlice.dropLast(1)
        }
        out.add(NoteBodyBlock.Text(rawSlice))

        val scheme = m.groupValues[2].lowercase()
        when (scheme) {
            "voice" -> {
                val vid = m.groupValues[3].trim()
                referencedVoiceIds.add(vid)
                out.add(NoteBodyBlock.Voice(voiceId = vid))
            }
            "doc" -> {
                val did = m.groupValues[3].trim()
                referencedDocIds.add(did)
                out.add(NoteBodyBlock.Doc(docId = did))
            }
            else -> {
                val (baseAlt, imgW, imgWrap) = parseImageAltMeta(m.groupValues[1])
                val aid = m.groupValues[3].trim().lowercase()
                referencedIds.add(aid)
                out.add(NoteBodyBlock.Image(assetId = aid, alt = baseAlt, widthPercent = imgW, wrapMode = imgWrap))
            }
        }
        cursor = m.range.last + 1
    }

    var tail = norm.substring(cursor)
    if (tail.startsWith("\n")) {
        tail = tail.substring(1)
    }
    out.add(NoteBodyBlock.Text(tail))

    for (rawKnown in knownAssetIds) {
        val aid = rawKnown.trim().lowercase()
        if (aid.isNotEmpty() && referencedIds.add(aid)) {
            out.add(NoteBodyBlock.Image(assetId = aid, alt = "图片"))
            out.add(NoteBodyBlock.Text(""))
        }
    }
    for (rawVid in knownVoiceIds) {
        val vid = rawVid.trim()
        if (vid.isNotEmpty() && referencedVoiceIds.add(vid)) {
            out.add(NoteBodyBlock.Voice(voiceId = vid))
            out.add(NoteBodyBlock.Text(""))
        }
    }
    for (rawDid in knownDocIds) {
        val did = rawDid.trim()
        if (did.isNotEmpty() && referencedDocIds.add(did)) {
            out.add(NoteBodyBlock.Doc(docId = did))
            out.add(NoteBodyBlock.Text(""))
        }
    }
    return out
}

fun serializeNoteBodyBlocks(blocks: List<NoteBodyBlock>): String {
    if (blocks.isEmpty()) return ""
    val hasMedia = blocks.any { it is NoteBodyBlock.Image || it is NoteBodyBlock.Voice || it is NoteBodyBlock.Doc }
    if (!hasMedia) {
        return blocks.filterIsInstance<NoteBodyBlock.Text>().joinToString("\n") { it.text }
    }
    val parts = ArrayList<String>(blocks.size)
    for (b in blocks) {
        when (b) {
            is NoteBodyBlock.Text -> {
                if (b.text.isNotEmpty()) {
                    parts.add(b.text)
                }
            }
            is NoteBodyBlock.Image -> {
                val cleanAid = b.assetId.trim().lowercase()
                if (cleanAid.isNotEmpty()) {
                    val formattedAlt = formatImageAltMeta(b.alt, b.widthPercent, b.wrapMode)
                    parts.add("![$formattedAlt](asset://$cleanAid)")
                }
            }
            is NoteBodyBlock.Voice -> {
                val cleanVid = b.voiceId.trim()
                if (cleanVid.isNotEmpty()) {
                    parts.add("![语音](voice://$cleanVid)")
                }
            }
            is NoteBodyBlock.Doc -> {
                val cleanDid = b.docId.trim()
                if (cleanDid.isNotEmpty()) {
                    parts.add("![文档](doc://$cleanDid)")
                }
            }
        }
    }
    return parts.joinToString("\n")
}

fun countVisibleBodyChars(blocks: List<NoteBodyBlock>): Int {
    var total = 0
    for (b in blocks) {
        if (b is NoteBodyBlock.Text) {
            for (ch in b.text) {
                if (!ch.isWhitespace()) total++
            }
        }
    }
    return total
}

