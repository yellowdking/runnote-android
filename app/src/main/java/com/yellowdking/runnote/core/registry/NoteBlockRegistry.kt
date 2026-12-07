package com.yellowdking.runnote.core.registry

import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.encodeVoiceNoteContent
import com.yellowdking.runnote.data.formatAudioDurationMs
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseGfmTableCells
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.parseTextDocAttachments
import com.yellowdking.runnote.data.parseTextVideoAttachments
import com.yellowdking.runnote.data.parseTextVoiceClips
import com.yellowdking.runnote.data.parseVoiceNoteContent
import com.yellowdking.runnote.data.sanitizeTextNoteContent
import com.yellowdking.runnote.data.stripHtml
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class InlineBlockExtractResult(
    val searchTerms: List<String> = emptyList(),
    val fallbackExcerpt: String = "",
)

data class InlineBlockExtractor(
    val kind: String,
    val priority: Int = 100,
    val stripMarkdownPattern: Regex? = null,
    val extractAssetIds: ((content: JsonObject, html: String, markdown: String) -> List<String>)? = null,
    val extract: (content: JsonObject, html: String, markdown: String) -> InlineBlockExtractResult,
)

data class NoteTypeSpec(
    val type: String,
    val label: String,
    val defaultTitle: String,
    val defaultContent: () -> JsonObject,
    val extractSearchAndExcerpt: (Note) -> Pair<String, String>,
)

/**
 * Pluggable registry for top-level [NoteTypeSpec] ("text", "sketch", "mindmap", "topology", "voice")
 * and rich text [InlineBlockExtractor]s ("doc", "voice", "table", "image", plus custom extensions).
 */
object NoteBlockRegistry {
    private val rwLock = ReentrantReadWriteLock()
    private val noteTypes = LinkedHashMap<String, NoteTypeSpec>()
    private val inlineExtractors = LinkedHashMap<String, InlineBlockExtractor>()

    private val WS_RE = Regex("\\s+")
    private val ASSET_HEX_RE = Regex("^[a-f0-9]{64}$", RegexOption.IGNORE_CASE)
    private val TEXT_ASSET_REF_RE = Regex("""(?:data-asset-id=["']|asset://)([a-f0-9]{64})""", RegexOption.IGNORE_CASE)
    private val MD_INLINE_ASSET_IMG_RE = Regex("!\\[[^\\]]*\\]\\(asset://[a-f0-9]{64}\\)", RegexOption.IGNORE_CASE)
    private val MD_INLINE_VOICE_RE = Regex("!\\[[^\\]]*\\]\\(voice://[A-Za-z0-9_-]{1,96}\\)", RegexOption.IGNORE_CASE)
    private val MD_INLINE_DOC_RE = Regex("!\\[[^\\]]*\\]\\(doc://[A-Za-z0-9_-]{1,96}\\)", RegexOption.IGNORE_CASE)
    private val MD_INLINE_VIDEO_RE = Regex("!\\[[^\\]]*\\]\\(video://[A-Za-z0-9_-]{1,96}\\)", RegexOption.IGNORE_CASE)
    private val HTML_TABLE_CHECK_RE = Regex("<table\\b", RegexOption.IGNORE_CASE)

    init {
        resetDefaults()
    }

    fun registerNoteType(spec: NoteTypeSpec) {
        val key = spec.type.trim().lowercase()
        require(key.isNotEmpty()) { "NoteTypeSpec.type must not be blank" }
        rwLock.write {
            noteTypes[key] = spec.copy(type = key)
        }
    }

    fun unregisterNoteType(type: String) {
        val key = type.trim().lowercase()
        rwLock.write {
            noteTypes.remove(key)
        }
    }

    fun getNoteType(type: String): NoteTypeSpec? = rwLock.read {
        noteTypes[type.trim().lowercase()]
    }

    fun registeredNoteTypes(): Set<String> = rwLock.read {
        LinkedHashSet(noteTypes.keys)
    }

    fun isValidNoteType(type: String): Boolean = rwLock.read {
        type.trim().lowercase() in noteTypes
    }

    fun defaultTitleForType(type: String): String = rwLock.read {
        noteTypes[type.trim().lowercase()]?.defaultTitle
            ?: noteTypes["text"]?.defaultTitle
            ?: "未命名图文笔记"
    }

    fun defaultContentForType(type: String): JsonObject = rwLock.read {
        val spec = noteTypes[type.trim().lowercase()] ?: noteTypes["text"]
        spec?.defaultContent?.invoke() ?: buildJsonObject {
            put("html", "<p></p>")
            put("markdown", "")
            put("embeds", buildJsonArray {})
        }
    }

    fun registerInlineBlock(extractor: InlineBlockExtractor) {
        val key = extractor.kind.trim().lowercase()
        require(key.isNotEmpty()) { "InlineBlockExtractor.kind must not be blank" }
        rwLock.write {
            inlineExtractors[key] = extractor.copy(kind = key)
        }
    }

    fun unregisterInlineBlock(kind: String) {
        val key = kind.trim().lowercase()
        rwLock.write {
            inlineExtractors.remove(key)
        }
    }

    fun listInlineExtractors(): List<InlineBlockExtractor> = rwLock.read {
        inlineExtractors.values.sortedBy { it.priority }
    }

    fun extractNoteSearchAndExcerpt(note: Note): Pair<String, String> {
        val spec = rwLock.read {
            noteTypes[note.type.trim().lowercase()]
        }
        if (spec != null) {
            return spec.extractSearchAndExcerpt(note)
        }
        val rawFallback = stripHtml(note.content.toString()).replace(WS_RE, " ").trim()
        return rawFallback.take(4000) to rawFallback.take(96)
    }

    fun extractIndexableText(note: Note): String =
        extractNoteSearchAndExcerpt(note).first

    fun extractAssetIds(note: Note): List<String> {
        val found = LinkedHashSet<String>()
        val sanitized = if (note.type.equals("text", ignoreCase = true)) {
            sanitizeTextNoteContent(note.content)
        } else {
            note.content
        }
        val htmlStr = sanitized["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val mdStr = sanitized["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        for (ext in listInlineExtractors()) {
            val extractorIds = ext.extractAssetIds?.invoke(sanitized, htmlStr, mdStr).orEmpty()
            for (aid in extractorIds) {
                val clean = aid.trim().lowercase()
                if (ASSET_HEX_RE.matches(clean)) found.add(clean)
            }
        }
        fun walk(el: Any?) {
            when (el) {
                is JsonObject -> el.values.forEach(::walk)
                is JsonArray -> el.forEach(::walk)
                is JsonPrimitive -> {
                    if (el.isString) {
                        val s = el.content
                        if (ASSET_HEX_RE.matches(s)) {
                            found.add(s.lowercase())
                        } else {
                            TEXT_ASSET_REF_RE.findAll(s).forEach { found.add(it.groupValues[1].lowercase()) }
                        }
                    }
                }
            }
        }
        walk(sanitized)
        return found.toList()
    }

    fun resetDefaults() {
        rwLock.write {
            noteTypes.clear()
            inlineExtractors.clear()
            installBuiltinInlineExtractorsLocked()
            installBuiltinNoteTypesLocked()
        }
    }

    private fun installBuiltinInlineExtractorsLocked() {
        inlineExtractors["doc"] = InlineBlockExtractor(
            kind = "doc",
            priority = 10,
            stripMarkdownPattern = MD_INLINE_DOC_RE,
            extractAssetIds = { sanitized, _, _ ->
                parseTextDocAttachments(sanitized).map { it.assetId }
            },
            extract = { sanitized, _, _ ->
                val docs = parseTextDocAttachments(sanitized)
                if (docs.isEmpty()) {
                    InlineBlockExtractResult()
                } else {
                    val terms = ArrayList<String>(docs.size * 3)
                    var allPdf = true
                    for (doc in docs) {
                        if (doc.fileName.isNotBlank()) terms.add(doc.fileName)
                        if (doc.summary.isNotBlank()) terms.add(doc.summary)
                        if (doc.isPdf) {
                            terms.add("PDF")
                            if (doc.pageCount > 0) {
                                terms.add("${doc.pageCount}页")
                            }
                        } else {
                            allPdf = false
                        }
                    }
                    val fallback = if (allPdf) {
                        if (docs.size == 1) {
                            val d = docs[0]
                            val pageTag = if (d.pageCount > 0) " · ${d.pageCount}页" else ""
                            "[PDF$pageTag] ${d.fileName}".trim()
                        } else {
                            "[PDF · ${docs.size}]"
                        }
                    } else {
                        "[文档 · ${docs.size}]"
                    }
                    InlineBlockExtractResult(
                        searchTerms = terms,
                        fallbackExcerpt = fallback,
                    )
                }
            },
        )

        inlineExtractors["video"] = InlineBlockExtractor(
            kind = "video",
            priority = 15,
            stripMarkdownPattern = MD_INLINE_VIDEO_RE,
            extractAssetIds = { sanitized, _, _ ->
                buildList {
                    for (video in parseTextVideoAttachments(sanitized)) {
                        if (video.assetId.isNotBlank()) add(video.assetId)
                        if (video.posterAssetId.isNotBlank()) add(video.posterAssetId)
                    }
                }
            },
            extract = { sanitized, _, _ ->
                val videos = parseTextVideoAttachments(sanitized)
                if (videos.isEmpty()) {
                    InlineBlockExtractResult()
                } else {
                    val terms = ArrayList<String>()
                    for (video in videos) {
                        if (video.fileName.isNotBlank()) terms.add(video.fileName)
                        for (mk in video.markers) {
                            if (mk.text.isNotBlank()) terms.add(mk.text)
                        }
                        if (video.transcript.isNotBlank()) terms.add(video.transcript)
                        for (seg in video.segments) {
                            if (seg.text.isNotBlank() && seg.text !in video.transcript) {
                                terms.add(seg.text)
                            }
                        }
                    }
                    val firstSub = videos.firstNotNullOfOrNull { it.transcript.takeIf(String::isNotBlank) }
                    val fallback = when {
                        firstSub != null -> firstSub.take(96)
                        videos.size == 1 -> {
                            val v = videos[0]
                            val dur = if (v.durationMs > 0L) " · ${formatAudioDurationMs(v.durationMs)}" else ""
                            "[视频$dur] ${v.fileName}".trim()
                        }
                        else -> "[视频 · ${videos.size}]"
                    }
                    InlineBlockExtractResult(
                        searchTerms = terms,
                        fallbackExcerpt = fallback,
                    )
                }
            },
        )

        inlineExtractors["voice"] = InlineBlockExtractor(
            kind = "voice",
            priority = 20,
            stripMarkdownPattern = MD_INLINE_VOICE_RE,
            extractAssetIds = { sanitized, _, _ ->
                parseTextVoiceClips(sanitized).flatMap { vc -> vc.segments.map { it.assetId } }
            },
            extract = { sanitized, _, _ ->
                val clips = parseTextVoiceClips(sanitized)
                if (clips.isEmpty()) {
                    InlineBlockExtractResult()
                } else {
                    val terms = ArrayList<String>()
                    for (vc in clips) {
                        if (vc.title.isNotBlank()) terms.add(vc.title)
                        if (vc.summaryNote.isNotBlank()) terms.add(vc.summaryNote)
                        if (vc.transcript.isNotBlank()) terms.add(vc.transcript)
                        vc.translation?.text?.takeIf { it.isNotBlank() }?.let(terms::add)
                        for (ann in vc.annotations) {
                            if (ann.text.isNotBlank()) terms.add(ann.text)
                        }
                    }
                    val firstTx = clips.firstNotNullOfOrNull { it.transcript.takeIf { t -> t.isNotBlank() } }
                    InlineBlockExtractResult(
                        searchTerms = terms,
                        fallbackExcerpt = firstTx?.take(96) ?: "[语音 · ${clips.size}段]",
                    )
                }
            },
        )

        inlineExtractors["table"] = InlineBlockExtractor(
            kind = "table",
            priority = 25,
            stripMarkdownPattern = null,
            extract = { sanitized, htmlStr, mdStr ->
                val terms = ArrayList<String>()
                val tablesArr = sanitized["tables"] as? JsonArray
                var structuredCount = 0
                tablesArr?.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    structuredCount++
                    obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(terms::add)
                    (obj["rows"] as? JsonArray)?.forEach { rowEl ->
                        (rowEl as? JsonArray)?.forEach { cellEl ->
                            cellEl.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let(terms::add)
                        }
                    }
                }
                var hasGfmTable = false
                if (mdStr.contains('|')) {
                    val lines = mdStr.lines()
                    for (i in 0 until lines.size - 1) {
                        if (isGfmTableSeparator(lines[i + 1]) && parseGfmTableCells(lines[i]) != null) {
                            hasGfmTable = true
                            break
                        }
                    }
                }
                val hasHtmlTable = HTML_TABLE_CHECK_RE.containsMatchIn(htmlStr)
                val fallback = when {
                    structuredCount > 0 -> "[表格 · $structuredCount]"
                    hasGfmTable || hasHtmlTable -> "[表格]"
                    else -> ""
                }
                InlineBlockExtractResult(
                    searchTerms = terms,
                    fallbackExcerpt = fallback,
                )
            },
        )

        inlineExtractors["image"] = InlineBlockExtractor(
            kind = "image",
            priority = 30,
            stripMarkdownPattern = MD_INLINE_ASSET_IMG_RE,
            extractAssetIds = { _, htmlStr, mdStr ->
                TEXT_ASSET_REF_RE
                    .findAll("$htmlStr\n$mdStr")
                    .map { it.groupValues[1].lowercase() }
                    .distinct()
                    .toList()
            },
            extract = { _, htmlStr, mdStr ->
                val imgCount = TEXT_ASSET_REF_RE
                    .findAll("$htmlStr\n$mdStr")
                    .map { it.groupValues[1].lowercase() }
                    .distinct()
                    .count()
                InlineBlockExtractResult(
                    searchTerms = emptyList(),
                    fallbackExcerpt = if (imgCount > 0) "[图片 · ${imgCount}张]" else "",
                )
            },
        )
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

    private fun installBuiltinNoteTypesLocked() {
        noteTypes["text"] = NoteTypeSpec(
            type = "text",
            label = "图文",
            defaultTitle = "未命名图文笔记",
            defaultContent = {
                buildJsonObject {
                    put("html", "<p></p>")
                    put("markdown", "")
                    put("embeds", buildJsonArray {})
                }
            },
            extractSearchAndExcerpt = { note ->
                val sanitized = sanitizeTextNoteContent(note.content)
                val htmlStr = sanitized["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mdStr = sanitized["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val extractors = listInlineExtractors()

                var rawPlain = stripHtml(htmlStr).ifBlank { stripHtml(markdownToHtml(mdStr)) }
                for (ext in extractors) {
                    val pat = ext.stripMarkdownPattern ?: continue
                    rawPlain = pat.replace(rawPlain, " ")
                }
                val plain = rawPlain.replace(WS_RE, " ").trim()

                val parts = ArrayList<String>()
                if (plain.isNotEmpty()) parts.add(plain)

                val diagrams = parseLinkedDiagramEmbeds(sanitized)
                for (emb in diagrams) {
                    if (emb.title.isNotBlank()) parts.add(emb.title)
                }

                var firstBlockFallback = ""
                for (ext in extractors) {
                    val res = ext.extract(sanitized, htmlStr, mdStr)
                    for (term in res.searchTerms) {
                        if (term.isNotBlank()) parts.add(term)
                    }
                    if (firstBlockFallback.isEmpty() && res.fallbackExcerpt.isNotBlank()) {
                        firstBlockFallback = res.fallbackExcerpt
                    }
                }

                val excerpt = when {
                    plain.isNotEmpty() -> plain.take(96)
                    firstBlockFallback.isNotEmpty() -> firstBlockFallback.take(96)
                    diagrams.isNotEmpty() -> "[关联图示 · ${diagrams.size}]"
                    else -> ""
                }
                val searchText = parts.joinToString(" ").replace(WS_RE, " ").trim().take(4000)
                searchText to excerpt
            },
        )

        noteTypes["sketch"] = NoteTypeSpec(
            type = "sketch",
            label = "涂鸦",
            defaultTitle = "未命名涂鸦画板",
            defaultContent = {
                buildJsonObject {
                    put("background", "dot")
                    put("viewport", buildJsonObject {
                        put("x", 0)
                        put("y", 0)
                        put("zoom", 1)
                    })
                    put("strokes", buildJsonArray {})
                    put("shapes", buildJsonArray {})
                }
            },
            extractSearchAndExcerpt = { note ->
                val content = note.content
                val shapes = content["shapes"] as? JsonArray
                val strokes = content["strokes"] as? JsonArray
                val texts = extractSketchShapeTexts(shapes)
                val excerpt = if (texts.isNotEmpty()) {
                    texts.take(4).joinToString(" · ").take(96)
                } else {
                    val sc = strokes?.size ?: 0
                    val shc = shapes?.size ?: 0
                    if (sc > 0 || shc > 0) "$sc 笔手绘 · $shc 个图形" else "空白涂鸦画板"
                }
                val searchText = texts.joinToString(" ").replace(WS_RE, " ").trim().take(4000)
                searchText to excerpt
            },
        )

        noteTypes["mindmap"] = NoteTypeSpec(
            type = "mindmap",
            label = "导图",
            defaultTitle = "未命名思维导图",
            defaultContent = {
                buildJsonObject {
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
            },
            extractSearchAndExcerpt = { note ->
                val nodesObj = note.content["nodes"] as? JsonObject
                val labels = ArrayList<String>()
                val nodeNotes = ArrayList<String>()
                nodesObj?.values?.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val memo = obj["notes"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (text.isNotEmpty()) labels.add(text)
                    if (memo.isNotEmpty()) nodeNotes.add(memo)
                }
                val parts = ArrayList<String>(labels.size + nodeNotes.size)
                parts.addAll(labels)
                parts.addAll(nodeNotes)
                (note.content["nodeLinks"] as? JsonObject)?.values?.forEach { arrEl ->
                    (arrEl as? JsonArray)?.forEach { itemEl ->
                        val itemObj = itemEl as? JsonObject ?: return@forEach
                        itemObj["noteTitle"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
                    }
                }
                val excerpt = labels.take(5).joinToString(" · ").take(96)
                val searchText = parts.joinToString(" ").replace(WS_RE, " ").trim().take(4000)
                searchText to excerpt
            },
        )

        noteTypes["topology"] = NoteTypeSpec(
            type = "topology",
            label = "拓扑",
            defaultTitle = "未命名网络拓扑",
            defaultContent = {
                buildJsonObject {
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
            },
            extractSearchAndExcerpt = { note ->
                val content = note.content
                val parts = ArrayList<String>()
                val groups = content["groups"] as? JsonArray
                groups?.forEach { g ->
                    val obj = g as? JsonObject ?: return@forEach
                    listOf("title", "subnet").forEach { k ->
                        obj[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(parts::add)
                    }
                }
                val nodes = content["nodes"] as? JsonArray
                val deviceNames = ArrayList<String>()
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
                (content["nodeLinks"] as? JsonObject)?.values?.forEach { arrEl ->
                    (arrEl as? JsonArray)?.forEach { itemEl ->
                        val itemObj = itemEl as? JsonObject ?: return@forEach
                        itemObj["noteTitle"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
                    }
                }
                val count = nodes?.size ?: 0
                val excerpt = if (count > 0) {
                    "$count 台设备 · ${deviceNames.take(4).joinToString(" / ")}".take(96)
                } else {
                    "空白网络拓扑"
                }
                val searchText = parts.joinToString(" ").replace(WS_RE, " ").trim().take(4000)
                searchText to excerpt
            },
        )

        noteTypes["voice"] = NoteTypeSpec(
            type = "voice",
            label = "语音",
            defaultTitle = "未命名语音笔记",
            defaultContent = {
                encodeVoiceNoteContent(VoiceClipData(id = "voice", title = "未命名语音笔记"))
            },
            extractSearchAndExcerpt = { note ->
                val vData = parseVoiceNoteContent(note.content)
                val parts = ArrayList<String>()
                if (vData.transcript.isNotBlank()) parts.add(vData.transcript)
                vData.translation?.text?.takeIf { it.isNotBlank() }?.let(parts::add)
                if (vData.summaryNote.isNotBlank()) parts.add(vData.summaryNote)
                vData.annotations.forEach { ann ->
                    if (ann.text.isNotBlank()) parts.add(ann.text)
                }
                val excerpt = when {
                    vData.transcript.isNotBlank() -> vData.transcript.replace(WS_RE, " ").trim().take(96)
                    vData.annotations.isNotEmpty() -> {
                        vData.annotations.take(3).joinToString(" · ") { "[${formatAudioDurationMs(it.timestampMs)}] ${it.text}" }.take(96)
                    }
                    vData.summaryNote.isNotBlank() -> vData.summaryNote.replace(WS_RE, " ").trim().take(96)
                    vData.segments.isNotEmpty() || vData.durationMs > 0L -> "[语音 · ${formatAudioDurationMs(vData.durationMs)}]"
                    else -> "空白语音笔记"
                }
                val searchText = parts.joinToString(" ").replace(WS_RE, " ").trim().take(4000)
                searchText to excerpt
            },
        )
    }
}
