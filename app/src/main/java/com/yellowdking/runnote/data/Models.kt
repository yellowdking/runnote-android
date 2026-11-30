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
import java.time.Instant
import java.time.temporal.ChronoUnit

const val DEFAULT_OCR_PORT: Int = 18620
const val SORT_STEP: Double = 1000.0

val VALID_NOTE_TYPES: Set<String> = setOf("text", "sketch", "mindmap", "topology")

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

@Serializable
data class OcrConfig(
    val host: String = "",
    val port: Int = DEFAULT_OCR_PORT,
    val autoIndex: Boolean = true,
    val mode: String = "builtin",
) {
    val configured: Boolean
        get() = if (mode != "custom") true else host.isNotBlank()
}

fun OcrConfig.effectiveEndpoint(): Pair<String, Int> =
    if (mode != "custom") {
        OcrClient.BUILTIN_OCR_HOST to OcrClient.BUILTIN_OCR_PORT
    } else {
        host to port
    }

@Serializable
data class AppConfig(
    val theme: String = "light",
    val idleLockMin: Int = 15,
    val notebooks: List<Notebook> = defaultNotebooks(),
    val lastNoteId: String? = null,
    val ocr: OcrConfig = OcrConfig(),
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
)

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
    else -> "未命名图文笔记"
}

fun defaultContentForType(type: String): JsonObject = when (type) {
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

private fun appendCanonicalJson(element: JsonElement, sb: StringBuilder) {
    when (element) {
        is JsonNull -> sb.append("null")
        is JsonPrimitive -> sb.append(RunNoteJson.encodeToString(JsonPrimitive.serializer(), element))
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
            val keys = element.keys.sorted()
            keys.forEachIndexed { idx, k ->
                if (idx > 0) sb.append(',')
                sb.append(RunNoteJson.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(k)))
                sb.append(':')
                appendCanonicalJson(element.getValue(k), sb)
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
 * Canonical SHA-256 content hash matching Windows RunNote `compute_note_content_hash` byte-for-byte.
 */
fun computeNoteContentHash(note: Note): String {
    val sortedTags = note.tags
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .sorted()
    val payload = buildJsonObject {
        put("content", note.content)
        put("tags", buildJsonArray { sortedTags.forEach { add(JsonPrimitive(it)) } })
        put("title", note.title.trim())
        put("type", note.type)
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
private val MD_ASSET_IMG_REGEX = Regex("^!\\[([^\\]]*)\\]\\(asset://([a-fA-F0-9]{64})\\)$")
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

    for (rawLine in lines) {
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
            continue
        }
        if (inCode) {
            codeLines.add(rawLine)
            continue
        }
        if (stripped.isEmpty()) {
            closeList()
            continue
        }

        val headingMatch = MD_HEADING_REGEX.matchEntire(stripped)
        if (headingMatch != null) {
            closeList()
            val lvl = headingMatch.groupValues[1].length
            out.add("<h$lvl>${inline(headingMatch.groupValues[2].trim())}</h$lvl>")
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
            continue
        }

        val imgMatch = MD_ASSET_IMG_REGEX.matchEntire(stripped)
        if (imgMatch != null) {
            closeList()
            val altEsc = escapeHtml(imgMatch.groupValues[1])
            val aid = imgMatch.groupValues[2].lowercase()
            out.add(
                """<figure class="rn-image-block" contenteditable="false" data-asset-id="$aid" data-width="100"><img data-asset-id="$aid" alt="$altEsc" /></figure>"""
            )
            continue
        }

        if (stripped.startsWith(">")) {
            closeList()
            out.add("<blockquote>${inline(stripped.trimStart('>').trim())}</blockquote>")
            continue
        }

        closeList()
        out.add("<p>${inline(stripped)}</p>")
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
    var s = htmlText.replace("\r\n", "\n")

    s = Regex("<pre[^>]*><code[^>]*>(.*?)</code></pre>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val inner = unescapeHtml(HTML_TAG_REGEX.replace(m.groupValues[1], ""))
            "\n```\n$inner\n```\n"
        }

    for (lvl in 1..3) {
        val prefix = "#".repeat(lvl)
        s = Regex("<h$lvl[^>]*>(.*?)</h$lvl>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .replace(s) { m -> "\n$prefix ${stripHtml(m.groupValues[1])}\n" }
    }

    s = Regex("<blockquote[^>]*>(.*?)</blockquote>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n> ${stripHtml(m.groupValues[1])}\n" }

    s = Regex("""<li[^>]*data-checked=["']true["'][^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n- [x] ${inlineHtmlToMd(m.groupValues[1])}" }

    s = Regex("""<li[^>]*data-checked=["']false["'][^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n- [ ] ${inlineHtmlToMd(m.groupValues[1])}" }

    s = Regex("<li[^>]*>(.*?)</li>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n- ${inlineHtmlToMd(m.groupValues[1])}" }

    s = Regex("""<figure[^>]*data-asset-id=["']([a-f0-9]{64})["'][^>]*>.*?</figure>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s, "\n![image](asset://$1)\n")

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
    return cleaned.joinToString("\n").trim()
}

fun extractSearchAndExcerpt(note: Note): Pair<String, String> {
    val content = note.content
    val parts = mutableListOf<String>()
    var excerpt = ""

    when (note.type) {
        "text" -> {
            val htmlStr = content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mdStr = content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val plain = stripHtml(htmlStr).ifBlank { mdStr.trim() }
            if (plain.isNotEmpty()) parts.add(plain)
            (content["embeds"] as? JsonArray)?.forEach { item ->
                val title = (item as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull
                if (!title.isNullOrBlank()) parts.add(title)
            }
            excerpt = plain.take(96)
        }
        "mindmap" -> {
            val nodesObj = content["nodes"] as? JsonObject
            val labels = nodesObj?.values
                ?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            parts.addAll(labels)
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
            val texts = shapes?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                if (obj["kind"]?.jsonPrimitive?.contentOrNull == "text") {
                    obj["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                } else null
            }.orEmpty()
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
        createdAt = note.createdAt.ifBlank { now },
        updatedAt = note.updatedAt.ifBlank { now },
        sortOrder = if (note.sortOrder.isNaN()) fallbackSortOrder else note.sortOrder,
        rev = normSync.rev,
        syncBadge = badge,
        syncedPeers = peersList,
        autoPush = autoPush,
        excerpt = excerpt,
        searchText = searchText,
        ocrText = prevOcrText.take(4000),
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
