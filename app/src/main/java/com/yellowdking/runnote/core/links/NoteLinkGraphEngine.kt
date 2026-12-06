package com.yellowdking.runnote.core.links

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.SAFE_ID_REGEX
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.stripHtml
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import com.yellowdking.runnote.data.unescapeHtml
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class NoteLinkRef(
    val noteId: String = "",
    val noteTitle: String = "",
    val noteType: String = "text",
    val exists: Boolean = true,
    val kind: String = NoteLinkGraphEngine.KIND_WIKILINK,
    val viaNodeId: String = "",
    val viaNodeLabel: String = "",
)

@Serializable
data class BacklinkEntry(
    val sourceNoteId: String,
    val sourceNoteTitle: String,
    val sourceNoteType: String = "text",
    val kind: String = NoteLinkGraphEngine.KIND_WIKILINK,
    val viaNodeId: String = "",
    val viaNodeLabel: String = "",
    val snippet: String = "",
)

@Serializable
data class NoteRelations(
    val outgoing: List<NoteLinkRef> = emptyList(),
    val backlinks: List<BacklinkEntry> = emptyList(),
    val nodeMounts: Map<String, List<NoteLinkRef>> = emptyMap(),
)

@Serializable
data class KnowledgeGraphNode(
    val id: String,
    val title: String,
    val type: String = "text",
    val notebookId: String? = null,
    val degree: Int = 0,
    val inDegree: Int = 0,
    val outDegree: Int = 0,
    val pinned: Boolean = false,
    val favorite: Boolean = false,
)

@Serializable
data class KnowledgeGraphEdge(
    val sourceId: String,
    val targetId: String,
    val kind: String = NoteLinkGraphEngine.KIND_WIKILINK,
    val viaNodeId: String = "",
    val viaNodeLabel: String = "",
)

@Serializable
data class KnowledgeGraphData(
    val nodes: List<KnowledgeGraphNode> = emptyList(),
    val edges: List<KnowledgeGraphEdge> = emptyList(),
)

object NoteLinkGraphEngine {
    const val KIND_WIKILINK: String = "wikilink"
    const val KIND_EMBED: String = "embed"
    const val KIND_NODE_MOUNT: String = "node_mount"

    private val MD_WIKILINK_REGEX = Regex("""\[\[([^\[\]\r\n]+?)\]\]""")
    private val MD_INLINE_CODE_REGEX = Regex("""`[^`\r\n]*`""")
    private val HTML_PRE_OR_CODE_REGEX = Regex(
        """<(pre|code)\b[^>]*>.*?</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val HTML_ANCHOR_REGEX = Regex(
        """<a\b([^>]*)>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val HTML_WIKILINK_CLASS_REGEX = Regex(
        """\bclass\s*=\s*["'][^"']*\brn-wikilink\b[^"']*["']""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_DATA_NOTE_ID_REGEX = Regex(
        """\bdata-note-id\s*=\s*["']([^"']*)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_DATA_NOTE_TITLE_REGEX = Regex(
        """\bdata-note-title\s*=\s*["']([^"']*)["']""",
        RegexOption.IGNORE_CASE,
    )

    fun parseSingleWikiLinkTarget(rawTarget: String): Pair<String, String> {
        val unwrapped = rawTarget.trim()
            .let { if (it.startsWith("[[") && it.endsWith("]]") && it.length >= 4) it.substring(2, it.length - 2) else it }
            .trim()
        if (unwrapped.isEmpty()) return "" to ""
        val pipeIdx = unwrapped.indexOf('|')
        if (pipeIdx >= 0) {
            val left = unwrapped.substring(0, pipeIdx).trim()
            val right = unwrapped.substring(pipeIdx + 1).trim()
            val cleanId = if (SAFE_ID_REGEX.matches(left)) left else ""
            val cleanTitle = right.ifEmpty { left }
            return cleanId to cleanTitle
        }
        return "" to unwrapped
    }

    fun formatMarkdownWikiLink(noteTitle: String, noteId: String = "", includeId: Boolean = false): String {
        val cleanTitle = noteTitle.replace("[", "").replace("]", "").replace("|", " ").trim().ifEmpty { "未命名笔记" }
        val cleanId = noteId.trim()
        return if (includeId && cleanId.isNotEmpty() && SAFE_ID_REGEX.matches(cleanId)) {
            "[[$cleanId|$cleanTitle]]"
        } else {
            "[[$cleanTitle]]"
        }
    }

    fun parseWikiLinkTokens(markdown: String, html: String = ""): List<NoteLinkRef> {
        val mdTokens = ArrayList<Pair<String, String>>()
        if (markdown.isNotBlank()) {
            val cleanedMd = stripLegacyDiagramFooterMarkdown(markdown)
            val lines = cleanedMd.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            var inFence = false
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("```")) {
                    inFence = !inFence
                    continue
                }
                if (inFence) continue
                val withoutInlineCode = MD_INLINE_CODE_REGEX.replace(line, " ")
                for (m in MD_WIKILINK_REGEX.findAll(withoutInlineCode)) {
                    val (nid, ntitle) = parseSingleWikiLinkTarget(m.groupValues[1])
                    if (nid.isNotEmpty() || ntitle.isNotEmpty()) {
                        mdTokens.add(nid to ntitle)
                    }
                }
            }
        }

        val htmlTokens = ArrayList<Pair<String, String>>()
        if (html.isNotBlank()) {
            val noCodeHtml = HTML_PRE_OR_CODE_REGEX.replace(html, " ")
            val remainderHtml = HTML_ANCHOR_REGEX.replace(noCodeHtml) { m ->
                val attrs = m.groupValues[1]
                val inner = m.groupValues[2]
                val isWikiAnchor = HTML_WIKILINK_CLASS_REGEX.containsMatchIn(attrs) ||
                    HTML_DATA_NOTE_TITLE_REGEX.containsMatchIn(attrs) ||
                    HTML_DATA_NOTE_ID_REGEX.containsMatchIn(attrs)
                if (!isWikiAnchor) {
                    m.value
                } else {
                    val rawId = HTML_DATA_NOTE_ID_REGEX.find(attrs)?.groupValues?.get(1)
                        ?.let(::unescapeHtml)?.trim().orEmpty()
                    val cleanId = if (SAFE_ID_REGEX.matches(rawId)) rawId else ""
                    val rawTitle = HTML_DATA_NOTE_TITLE_REGEX.find(attrs)?.groupValues?.get(1)
                        ?.let(::unescapeHtml)?.trim().orEmpty()
                    val fallbackInner = stripHtml(inner)
                        .removePrefix("[[")
                        .removeSuffix("]]")
                        .trim()
                    val (_, parsedFallbackTitle) = parseSingleWikiLinkTarget(fallbackInner)
                    val finalTitle = rawTitle.ifEmpty { parsedFallbackTitle.ifEmpty { fallbackInner } }
                    if (cleanId.isNotEmpty() || finalTitle.isNotEmpty()) {
                        htmlTokens.add(cleanId to finalTitle)
                    }
                    " "
                }
            }
            val plainRemainder = stripHtml(remainderHtml)
            for (m in MD_WIKILINK_REGEX.findAll(plainRemainder)) {
                val (nid, ntitle) = parseSingleWikiLinkTarget(m.groupValues[1])
                if (nid.isNotEmpty() || ntitle.isNotEmpty()) {
                    htmlTokens.add(nid to ntitle)
                }
            }
        }

        val htmlIdByTitleLc = HashMap<String, String>()
        for ((hid, htitle) in htmlTokens) {
            if (hid.isNotEmpty() && htitle.isNotEmpty()) {
                htmlIdByTitleLc.putIfAbsent(htitle.lowercase(), hid)
            }
        }

        val combined = ArrayList<Pair<String, String>>(mdTokens.size + htmlTokens.size)
        for ((mid, mtitle) in mdTokens) {
            val upgradedId = if (mid.isEmpty() && mtitle.isNotEmpty()) {
                htmlIdByTitleLc[mtitle.lowercase()].orEmpty()
            } else {
                mid
            }
            combined.add(upgradedId to mtitle)
        }
        combined.addAll(htmlTokens)

        val out = ArrayList<NoteLinkRef>()
        val seenIds = HashSet<String>()
        val seenTitlesLc = HashSet<String>()
        for ((cid, ctitle) in combined) {
            val titleKey = ctitle.trim().lowercase()
            if (cid.isNotEmpty()) {
                if (!seenIds.add(cid)) continue
                if (titleKey.isNotEmpty()) seenTitlesLc.add(titleKey)
            } else {
                if (titleKey.isEmpty() || !seenTitlesLc.add(titleKey)) continue
            }
            out.add(
                NoteLinkRef(
                    noteId = cid,
                    noteTitle = ctitle.ifEmpty { cid },
                    kind = KIND_WIKILINK,
                )
            )
        }
        return out
    }

    fun extractNoteWikiLinkTokens(note: Note): List<NoteLinkRef> {
        if (note.trashed) return emptyList()
        val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val summaryMemo = note.content["summaryNote"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val combinedMd = if (summaryMemo.isNotBlank()) {
            if (md.isNotBlank()) "$md\n$summaryMemo" else summaryMemo
        } else {
            md
        }
        return parseWikiLinkTokens(markdown = combinedMd, html = html)
    }

    fun parseNodeLinksMap(content: JsonObject): Map<String, List<NoteLinkRef>> {
        val nodeLinksObj = content["nodeLinks"] as? JsonObject ?: return emptyMap()
        val result = LinkedHashMap<String, List<NoteLinkRef>>()
        for ((rawNodeId, rawArr) in nodeLinksObj) {
            val nodeId = rawNodeId.trim()
            if (nodeId.isEmpty()) continue
            val arr = rawArr as? JsonArray ?: continue
            val list = ArrayList<NoteLinkRef>()
            val seen = HashSet<String>()
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val rawTargetId = (
                    obj["noteId"]?.jsonPrimitive?.contentOrNull
                        ?: obj["id"]?.jsonPrimitive?.contentOrNull
                    )?.trim().orEmpty()
                val cleanId = if (SAFE_ID_REGEX.matches(rawTargetId)) rawTargetId else ""
                val cleanTitle = (
                    obj["noteTitle"]?.jsonPrimitive?.contentOrNull
                        ?: obj["title"]?.jsonPrimitive?.contentOrNull
                    )?.trim().orEmpty()
                if (cleanId.isEmpty() && cleanTitle.isEmpty()) continue
                val dedupKey = if (cleanId.isNotEmpty()) "id:$cleanId" else "title:${cleanTitle.lowercase()}"
                if (!seen.add(dedupKey)) continue
                list.add(
                    NoteLinkRef(
                        noteId = cleanId,
                        noteTitle = cleanTitle.ifEmpty { cleanId },
                        kind = KIND_NODE_MOUNT,
                        viaNodeId = nodeId,
                    )
                )
            }
            if (list.isNotEmpty()) {
                result[nodeId] = list
            }
        }
        return result
    }

    fun encodeNodeLinksJson(nodeLinks: Map<String, List<NoteLinkRef>>): JsonObject = buildJsonObject {
        for ((rawNodeId, refs) in nodeLinks) {
            val nodeId = rawNodeId.trim()
            if (nodeId.isEmpty() || refs.isEmpty()) continue
            val seen = HashSet<String>()
            val validRefs = refs.filter { ref ->
                val cid = ref.noteId.trim()
                val ctitle = ref.noteTitle.trim()
                if (cid.isEmpty() && ctitle.isEmpty()) {
                    false
                } else {
                    val key = if (cid.isNotEmpty()) "id:$cid" else "title:${ctitle.lowercase()}"
                    seen.add(key)
                }
            }
            if (validRefs.isNotEmpty()) {
                put(
                    nodeId,
                    buildJsonArray {
                        for (ref in validRefs) {
                            add(
                                buildJsonObject {
                                    put("noteId", ref.noteId.trim())
                                    put("noteTitle", ref.noteTitle.trim().ifEmpty { ref.noteId.trim() })
                                }
                            )
                        }
                    },
                )
            }
        }
    }

    fun resolveDiagramNodeLabels(note: Note): Map<String, String> =
        resolveDiagramNodeLabels(note.content)

    fun resolveDiagramNodeLabels(content: JsonObject): Map<String, String> {
        val labels = LinkedHashMap<String, String>()

        fun pickNodeLabel(obj: JsonObject): String {
            for (key in listOf("name", "text", "label", "title")) {
                val v = obj[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (v.isNotEmpty()) return v
            }
            return ""
        }

        fun walkNodeTree(obj: JsonObject) {
            val nid = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val lbl = pickNodeLabel(obj)
            if (nid.isNotEmpty() && lbl.isNotEmpty() && nid !in labels) {
                labels[nid] = lbl
            }
            (obj["children"] as? JsonArray)?.forEach { childEl ->
                (childEl as? JsonObject)?.let(::walkNodeTree)
            }
        }

        when (val rawNodes = content["nodes"]) {
            is JsonArray -> {
                for (el in rawNodes) {
                    val obj = el as? JsonObject ?: continue
                    walkNodeTree(obj)
                }
            }
            is JsonObject -> {
                for ((mapKey, el) in rawNodes) {
                    val obj = el as? JsonObject ?: continue
                    val nid = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: mapKey.trim()
                    val lbl = pickNodeLabel(obj)
                    if (nid.isNotEmpty() && lbl.isNotEmpty()) {
                        labels[nid] = lbl
                    }
                    (obj["children"] as? JsonArray)?.forEach { childEl ->
                        (childEl as? JsonObject)?.let(::walkNodeTree)
                    }
                }
            }
            else -> Unit
        }

        (content["root"] as? JsonObject)?.let(::walkNodeTree)

        (content["groups"] as? JsonArray)?.forEach { gEl ->
            val obj = gEl as? JsonObject ?: return@forEach
            val gid = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val lbl = pickNodeLabel(obj)
            if (gid.isNotEmpty() && lbl.isNotEmpty() && gid !in labels) {
                labels[gid] = lbl
            }
        }

        return labels
    }

    private fun isNotePrivacyLocked(note: Note, unlockedNoteIds: Set<String>): Boolean =
        NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null && note.id !in unlockedNoteIds

    private fun loadActiveNotesAndUnlockedIds(vault: VaultManager): Pair<List<Note>, Set<String>> {
        if (!vault.isUnlocked) return emptyList<Note>() to emptySet()
        val summaries = vault.listNotes(trashed = false)
        val notes = ArrayList<Note>(summaries.size)
        val unlockedIds = HashSet<String>()
        for (summary in summaries) {
            if (!vault.isNoteLockedEffective(summary.id)) {
                unlockedIds.add(summary.id)
            }
            val loaded = runCatching { vault.getNote(summary.id) }.getOrNull() ?: continue
            if (!loaded.trashed) {
                notes.add(loaded)
            }
        }
        return notes to unlockedIds
    }

    fun getRelationsForNote(vault: VaultManager, noteId: String): NoteRelations {
        if (!vault.isUnlocked || noteId.isBlank()) return NoteRelations()
        val (activeNotes, unlockedIds) = loadActiveNotesAndUnlockedIds(vault)
        return getRelationsForNote(activeNotes, noteId.trim(), unlockedIds)
    }

    @JvmOverloads
    fun getRelationsForNote(
        notes: List<Note>,
        noteId: String,
        unlockedNoteIds: Set<String> = emptySet(),
    ): NoteRelations {
        val activeNotes = notes.filter { !it.trashed }
        if (activeNotes.isEmpty() || noteId.isBlank()) return NoteRelations()

        val byId = LinkedHashMap<String, Note>(activeNotes.size)
        val byTitleLc = LinkedHashMap<String, Note>(activeNotes.size)
        for (n in activeNotes) {
            byId[n.id] = n
            val titleKey = n.title.trim().lowercase()
            if (titleKey.isNotEmpty() && titleKey !in byTitleLc) {
                byTitleLc[titleKey] = n
            }
        }

        fun resolveNote(rawId: String, rawTitle: String): Note? {
            val cid = rawId.trim()
            if (cid.isNotEmpty()) {
                byId[cid]?.let { return it }
            }
            val ctitle = rawTitle.trim().lowercase()
            if (ctitle.isNotEmpty()) {
                byTitleLc[ctitle]?.let { return it }
            }
            return null
        }

        val self = byId[noteId]
        val outgoing = ArrayList<NoteLinkRef>()
        val outgoingSeen = HashSet<String>()
        val resolvedNodeMounts = LinkedHashMap<String, List<NoteLinkRef>>()

        fun addOutgoing(ref: NoteLinkRef) {
            if (ref.noteId == noteId) return
            val key = if (ref.noteId.isNotEmpty()) {
                "id:${ref.noteId}"
            } else {
                "title:${ref.noteTitle.trim().lowercase()}"
            }
            if (outgoingSeen.add(key)) {
                outgoing.add(ref)
            }
        }

        if (self != null && !isNotePrivacyLocked(self, unlockedNoteIds)) {
            for (rawTok in extractNoteWikiLinkTokens(self)) {
                val target = resolveNote(rawTok.noteId, rawTok.noteTitle)
                if (target != null) {
                    if (target.id != self.id) {
                        addOutgoing(
                            NoteLinkRef(
                                noteId = target.id,
                                noteTitle = target.title.ifBlank { "未命名笔记" },
                                noteType = target.type,
                                exists = true,
                                kind = KIND_WIKILINK,
                            )
                        )
                    }
                } else if (rawTok.noteTitle.isNotBlank()) {
                    addOutgoing(
                        NoteLinkRef(
                            noteId = "",
                            noteTitle = rawTok.noteTitle.trim(),
                            noteType = "text",
                            exists = false,
                            kind = KIND_WIKILINK,
                        )
                    )
                }
            }

            for (emb in parseLinkedDiagramEmbeds(self.content)) {
                val target = byId[emb.sourceNoteId] ?: continue
                if (target.id == self.id) continue
                addOutgoing(
                    NoteLinkRef(
                        noteId = target.id,
                        noteTitle = target.title.ifBlank { emb.title.ifBlank { "未命名图示" } },
                        noteType = target.type,
                        exists = true,
                        kind = KIND_EMBED,
                    )
                )
            }

            val selfNodeLabels = resolveDiagramNodeLabels(self)
            val rawMounts = parseNodeLinksMap(self.content)
            for ((nId, refs) in rawMounts) {
                val nodeLabel = selfNodeLabels[nId].orEmpty()
                val resolvedList = ArrayList<NoteLinkRef>(refs.size)
                for (ref in refs) {
                    val target = resolveNote(ref.noteId, ref.noteTitle)
                    if (target != null) {
                        val mountedRef = NoteLinkRef(
                            noteId = target.id,
                            noteTitle = target.title.ifBlank { ref.noteTitle.ifBlank { "未命名笔记" } },
                            noteType = target.type,
                            exists = true,
                            kind = KIND_NODE_MOUNT,
                            viaNodeId = nId,
                            viaNodeLabel = nodeLabel,
                        )
                        resolvedList.add(mountedRef)
                        addOutgoing(mountedRef)
                    } else {
                        resolvedList.add(
                            ref.copy(
                                exists = false,
                                kind = KIND_NODE_MOUNT,
                                viaNodeId = nId,
                                viaNodeLabel = nodeLabel,
                            )
                        )
                    }
                }
                if (resolvedList.isNotEmpty()) {
                    resolvedNodeMounts[nId] = resolvedList
                }
            }
        }

        val backlinks = ArrayList<BacklinkEntry>()
        val backlinksSeen = HashSet<String>()

        if (self != null) {
            for (other in activeNotes) {
                if (other.id == self.id) continue
                val srcTitle = other.title.ifBlank { "未命名笔记" }
                val srcLocked = isNotePrivacyLocked(other, unlockedNoteIds)

                val matchedWiki = extractNoteWikiLinkTokens(other).any { tok ->
                    resolveNote(tok.noteId, tok.noteTitle)?.id == self.id
                }
                if (matchedWiki) {
                    val key = "${other.id}:$KIND_WIKILINK:"
                    if (backlinksSeen.add(key)) {
                        backlinks.add(
                            BacklinkEntry(
                                sourceNoteId = other.id,
                                sourceNoteTitle = srcTitle,
                                sourceNoteType = other.type,
                                kind = KIND_WIKILINK,
                                snippet = if (srcLocked) "已加锁" else extractBacklinkSnippet(other, self.id, self.title),
                            )
                        )
                    }
                }

                val matchedEmbed = parseLinkedDiagramEmbeds(other.content).any { emb ->
                    emb.sourceNoteId == self.id
                }
                if (matchedEmbed) {
                    val key = "${other.id}:$KIND_EMBED:"
                    if (backlinksSeen.add(key)) {
                        backlinks.add(
                            BacklinkEntry(
                                sourceNoteId = other.id,
                                sourceNoteTitle = srcTitle,
                                sourceNoteType = other.type,
                                kind = KIND_EMBED,
                                snippet = if (srcLocked) "已加锁" else "",
                            )
                        )
                    }
                }

                val otherLabels = if (srcLocked) emptyMap() else resolveDiagramNodeLabels(other)
                val otherMounts = parseNodeLinksMap(other.content)
                for ((nId, refs) in otherMounts) {
                    val hitsTarget = refs.any { ref ->
                        resolveNote(ref.noteId, ref.noteTitle)?.id == self.id
                    }
                    if (hitsTarget) {
                        val nodeLbl = if (srcLocked) "" else otherLabels[nId].orEmpty()
                        val key = "${other.id}:$KIND_NODE_MOUNT:$nId"
                        if (backlinksSeen.add(key)) {
                            backlinks.add(
                                BacklinkEntry(
                                    sourceNoteId = other.id,
                                    sourceNoteTitle = srcTitle,
                                    sourceNoteType = other.type,
                                    kind = KIND_NODE_MOUNT,
                                    viaNodeId = nId,
                                    viaNodeLabel = nodeLbl,
                                    snippet = if (srcLocked) "已加锁" else nodeLbl,
                                )
                            )
                        }
                    }
                }
            }
        }

        return NoteRelations(
            outgoing = outgoing,
            backlinks = backlinks,
            nodeMounts = resolvedNodeMounts,
        )
    }

    private fun extractBacklinkSnippet(source: Note, targetId: String, targetTitle: String): String {
        val md = source.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val text = if (md.isNotBlank()) md else stripHtml(source.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty())
        if (text.isBlank()) return ""
        val cleanId = targetId.trim()
        val cleanTitle = targetTitle.trim()
        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("```")) continue
            val hitsTarget = (cleanId.isNotEmpty() && trimmed.contains(cleanId, ignoreCase = true)) ||
                (cleanTitle.isNotEmpty() && trimmed.contains(cleanTitle, ignoreCase = true))
            if (hitsTarget) {
                val readable = MD_WIKILINK_REGEX.replace(trimmed) { m ->
                    val (_, displayTitle) = parseSingleWikiLinkTarget(m.groupValues[1])
                    if (displayTitle.isNotEmpty()) "[[$displayTitle]]" else m.value
                }
                if (readable.length <= 120) return readable
                val pos = if (cleanTitle.isNotEmpty()) readable.indexOf(cleanTitle, ignoreCase = true) else -1
                if (pos >= 0) {
                    val start = (pos - 36).coerceAtLeast(0)
                    val end = (pos + cleanTitle.length + 64).coerceAtMost(readable.length)
                    val prefix = if (start > 0) "…" else ""
                    val suffix = if (end < readable.length) "…" else ""
                    return "$prefix${readable.substring(start, end)}$suffix"
                }
                return readable.take(120)
            }
        }
        return ""
    }

    fun resolveOrCreateWikiLink(
        vault: VaultManager,
        rawTarget: String,
        notebookId: String? = null,
    ): Note {
        val (parsedId, parsedTitle) = parseSingleWikiLinkTarget(rawTarget)
        val cleanRaw = rawTarget.trim()
            .let { if (it.startsWith("[[") && it.endsWith("]]") && it.length >= 4) it.substring(2, it.length - 2) else it }
            .trim()
        require(cleanRaw.isNotEmpty()) { "关联标题不能为空" }

        val activeSummaries = vault.listNotes(trashed = false)

        if (parsedId.isNotEmpty()) {
            val byIdSummary = activeSummaries.firstOrNull { it.id == parsedId }
            if (byIdSummary != null) {
                return vault.getNote(byIdSummary.id)
            }
        } else if (SAFE_ID_REGEX.matches(cleanRaw)) {
            val directIdSummary = activeSummaries.firstOrNull { it.id == cleanRaw }
            if (directIdSummary != null) {
                return vault.getNote(directIdSummary.id)
            }
        }

        val searchTitle = parsedTitle.ifEmpty { cleanRaw }.trim()
        val byTitleSummary = activeSummaries.firstOrNull {
            it.title.trim().equals(searchTitle, ignoreCase = true)
        }
        if (byTitleSummary != null) {
            return vault.getNote(byTitleSummary.id)
        }

        return vault.createNote(
            type = "text",
            title = searchTitle,
            notebookId = notebookId,
        )
    }

    fun mountNoteOnNode(
        vault: VaultManager,
        diagramNoteId: String,
        nodeId: String,
        targetNoteId: String = "",
        createTitle: String = "",
    ): Note {
        val cleanDiagramId = diagramNoteId.trim()
        val cleanNodeId = nodeId.trim()
        require(cleanDiagramId.isNotEmpty()) { "图示 ID 不能为空" }
        require(cleanNodeId.isNotEmpty()) { "节点 ID 不能为空" }

        val diagramNote = vault.getNote(cleanDiagramId)
        require(!diagramNote.trashed) { "图示已在废纸篓中" }

        val targetNote: Note = when {
            targetNoteId.isNotBlank() -> {
                val tid = targetNoteId.trim()
                val loaded = runCatching { vault.getNote(tid) }.getOrNull()?.takeIf { !it.trashed }
                when {
                    loaded != null -> loaded
                    createTitle.isNotBlank() -> resolveOrCreateWikiLink(
                        vault = vault,
                        rawTarget = createTitle,
                        notebookId = diagramNote.notebookId,
                    )
                    else -> throw NoSuchElementException("找不到目标笔记")
                }
            }
            createTitle.isNotBlank() -> resolveOrCreateWikiLink(
                vault = vault,
                rawTarget = createTitle,
                notebookId = diagramNote.notebookId,
            )
            else -> throw IllegalArgumentException("未指定挂载笔记")
        }

        require(targetNote.id != diagramNote.id) { "不支持挂载当前笔记自身" }

        val mutableMounts = LinkedHashMap<String, MutableList<NoteLinkRef>>()
        for ((k, v) in parseNodeLinksMap(diagramNote.content)) {
            mutableMounts[k] = v.toMutableList()
        }

        val bucket = mutableMounts.getOrPut(cleanNodeId) { ArrayList() }
        val existingIdx = bucket.indexOfFirst {
            it.noteId == targetNote.id ||
                (it.noteId.isEmpty() && it.noteTitle.equals(targetNote.title.trim(), ignoreCase = true))
        }
        val mountedRef = NoteLinkRef(
            noteId = targetNote.id,
            noteTitle = targetNote.title.ifBlank { "未命名笔记" },
            noteType = targetNote.type,
            exists = true,
            kind = KIND_NODE_MOUNT,
            viaNodeId = cleanNodeId,
        )
        if (existingIdx >= 0) {
            bucket[existingIdx] = mountedRef
        } else {
            bucket.add(mountedRef)
        }

        val encodedMounts = encodeNodeLinksJson(mutableMounts)
        val nextContent = buildJsonObject {
            for ((k, v) in diagramNote.content) {
                if (k != "nodeLinks") put(k, v)
            }
            if (encodedMounts.isNotEmpty()) {
                put("nodeLinks", encodedMounts)
            }
        }
        vault.saveNote(diagramNote.copy(content = nextContent))
        return vault.getNote(diagramNote.id)
    }

    fun unmountNoteFromNode(
        vault: VaultManager,
        diagramNoteId: String,
        nodeId: String,
        targetNoteId: String,
    ): Note {
        val cleanDiagramId = diagramNoteId.trim()
        val cleanNodeId = nodeId.trim()
        val cleanTargetId = targetNoteId.trim()
        require(cleanDiagramId.isNotEmpty()) { "图示 ID 不能为空" }
        require(cleanNodeId.isNotEmpty()) { "节点 ID 不能为空" }

        val diagramNote = vault.getNote(cleanDiagramId)
        val mutableMounts = LinkedHashMap<String, MutableList<NoteLinkRef>>()
        for ((k, v) in parseNodeLinksMap(diagramNote.content)) {
            mutableMounts[k] = v.toMutableList()
        }

        val bucket = mutableMounts[cleanNodeId]
        if (bucket != null && cleanTargetId.isNotEmpty()) {
            bucket.removeAll { ref ->
                ref.noteId == cleanTargetId ||
                    (ref.noteId.isEmpty() && ref.noteTitle.equals(cleanTargetId, ignoreCase = true))
            }
            if (bucket.isEmpty()) {
                mutableMounts.remove(cleanNodeId)
            }
        }

        val encodedMounts = encodeNodeLinksJson(mutableMounts)
        val nextContent = buildJsonObject {
            for ((k, v) in diagramNote.content) {
                if (k != "nodeLinks") put(k, v)
            }
            if (encodedMounts.isNotEmpty()) {
                put("nodeLinks", encodedMounts)
            }
        }
        vault.saveNote(diagramNote.copy(content = nextContent))
        return vault.getNote(diagramNote.id)
    }

    fun buildKnowledgeGraph(vault: VaultManager): KnowledgeGraphData {
        if (!vault.isUnlocked) return KnowledgeGraphData()
        val (activeNotes, unlockedIds) = loadActiveNotesAndUnlockedIds(vault)
        return buildKnowledgeGraph(activeNotes, unlockedIds)
    }

    @JvmOverloads
    fun buildKnowledgeGraph(
        notes: List<Note>,
        unlockedNoteIds: Set<String> = emptySet(),
    ): KnowledgeGraphData {
        val activeNotes = notes.filter { !it.trashed }
        if (activeNotes.isEmpty()) return KnowledgeGraphData()

        val byId = LinkedHashMap<String, Note>(activeNotes.size)
        val byTitleLc = LinkedHashMap<String, Note>(activeNotes.size)
        for (n in activeNotes) {
            byId[n.id] = n
            val titleKey = n.title.trim().lowercase()
            if (titleKey.isNotEmpty() && titleKey !in byTitleLc) {
                byTitleLc[titleKey] = n
            }
        }

        fun resolveNote(rawId: String, rawTitle: String): Note? {
            val cid = rawId.trim()
            if (cid.isNotEmpty()) {
                byId[cid]?.let { return it }
            }
            val ctitle = rawTitle.trim().lowercase()
            if (ctitle.isNotEmpty()) {
                byTitleLc[ctitle]?.let { return it }
            }
            return null
        }

        val edgeMap = LinkedHashMap<String, KnowledgeGraphEdge>()
        fun recordEdge(edge: KnowledgeGraphEdge) {
            if (edge.sourceId == edge.targetId) return
            if (edge.sourceId !in byId || edge.targetId !in byId) return
            val key = "${edge.sourceId}->${edge.targetId}"
            val prev = edgeMap[key]
            if (prev == null || (prev.viaNodeLabel.isEmpty() && edge.viaNodeLabel.isNotEmpty())) {
                edgeMap[key] = edge
            }
        }

        for (source in activeNotes) {
            for (tok in extractNoteWikiLinkTokens(source)) {
                val target = resolveNote(tok.noteId, tok.noteTitle) ?: continue
                recordEdge(
                    KnowledgeGraphEdge(
                        sourceId = source.id,
                        targetId = target.id,
                        kind = KIND_WIKILINK,
                    )
                )
            }

            for (emb in parseLinkedDiagramEmbeds(source.content)) {
                val target = byId[emb.sourceNoteId] ?: continue
                recordEdge(
                    KnowledgeGraphEdge(
                        sourceId = source.id,
                        targetId = target.id,
                        kind = KIND_EMBED,
                    )
                )
            }

            val srcLocked = isNotePrivacyLocked(source, unlockedNoteIds)
            val nodeLabels = if (srcLocked) emptyMap() else resolveDiagramNodeLabels(source)
            val nodeMounts = parseNodeLinksMap(source.content)
            for ((nId, refs) in nodeMounts) {
                val lbl = if (srcLocked) "" else nodeLabels[nId].orEmpty()
                for (ref in refs) {
                    val target = resolveNote(ref.noteId, ref.noteTitle) ?: continue
                    recordEdge(
                        KnowledgeGraphEdge(
                            sourceId = source.id,
                            targetId = target.id,
                            kind = KIND_NODE_MOUNT,
                            viaNodeId = nId,
                            viaNodeLabel = lbl,
                        )
                    )
                }
            }
        }

        val edges = edgeMap.values.toList()
        val inDegrees = HashMap<String, Int>()
        val outDegrees = HashMap<String, Int>()
        for (e in edges) {
            outDegrees[e.sourceId] = (outDegrees[e.sourceId] ?: 0) + 1
            inDegrees[e.targetId] = (inDegrees[e.targetId] ?: 0) + 1
        }

        val graphNodes = activeNotes.map { n ->
            val inDeg = inDegrees[n.id] ?: 0
            val outDeg = outDegrees[n.id] ?: 0
            KnowledgeGraphNode(
                id = n.id,
                title = n.title.ifBlank { "未命名笔记" },
                type = n.type,
                notebookId = n.notebookId,
                degree = inDeg + outDeg,
                inDegree = inDeg,
                outDegree = outDeg,
                pinned = n.pinned,
                favorite = n.favorite,
            )
        }

        return KnowledgeGraphData(
            nodes = graphNodes,
            edges = edges,
        )
    }
}
