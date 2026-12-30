package com.yellowdking.runnote.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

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

private fun formatVideoAttachmentExportMarkdown(video: VideoAttachmentData): String {
    val lines = ArrayList<String>()
    val durTag = if (video.durationMs > 0L) "（${formatAudioDurationMs(video.durationMs)}）" else ""
    lines.add("> **[视频]** ${video.fileName.ifBlank { "视频" }}$durTag")
    for (mk in video.markers) {
        if (mk.text.isNotBlank()) {
            lines.add("> - **[${formatAudioDurationMs(mk.timeMs)}]** ${mk.text.trim()}")
        }
    }
    if (video.transcript.isNotBlank()) {
        video.transcript.trim().lines().filter { it.isNotBlank() }.forEach { ln ->
            lines.add("> ${ln.trim()}")
        }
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
            val videos = parseTextVideoAttachments(sanitized)
            val videoById = videos.associateBy { it.id }
            val diagrams = parseLinkedDiagramEmbeds(sanitized)

            val usedDocIds = HashSet<String>()
            val usedVoiceIds = HashSet<String>()
            val usedVideoIds = HashSet<String>()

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
            body = Regex("""!\[([^\]]*)\]\(video://([A-Za-z0-9_-]{1,96})\)""", RegexOption.IGNORE_CASE)
                .replace(body) { m ->
                    val alt = m.groupValues[1].trim()
                    val vid = m.groupValues[2].trim()
                    val matched = videoById[vid] ?: videos.firstOrNull { it.id.equals(vid, ignoreCase = true) }
                    if (matched != null) {
                        usedVideoIds.add(matched.id)
                        formatVideoAttachmentExportMarkdown(matched)
                    } else {
                        "> **[视频]** ${alt.ifBlank { "视频" }}"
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
            for (vd in videos) {
                if (vd.id !in usedVideoIds) {
                    sections.add(formatVideoAttachmentExportMarkdown(vd))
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

private val INLINE_MEDIA_MD_BLOCK_REGEX = Regex("""!\[([^\]]*)\]\((asset|voice|doc|video)://([A-Za-z0-9_-]+)\)""")

sealed interface NoteBodyBlock {
    data class Text(val text: String) : NoteBodyBlock
    data class Image(
        val assetId: String,
        val alt: String = "图片",
        val widthPercent: Int = 100,
        val wrapMode: String = "none",
        val wrapXPct: Float? = null,
        val wrapYDp: Int? = null,
    ) : NoteBodyBlock
    data class Voice(val voiceId: String) : NoteBodyBlock
    data class Doc(val docId: String) : NoteBodyBlock
    data class Video(val videoId: String) : NoteBodyBlock
}

/**
 * Splits note Markdown into alternating [NoteBodyBlock.Text], [NoteBodyBlock.Image], [NoteBodyBlock.Voice], [NoteBodyBlock.Doc], and [NoteBodyBlock.Video] blocks
 * so editors render inline visual media cards with zero raw `![图片](asset://...)` / `![语音](voice://...)` / `![文档](doc://...)` / `![视频](video://...)` syntax exposed,
 * while guaranteeing a [NoteBodyBlock.Text] slot before, between, and after every media block.
 */
@JvmOverloads
fun parseNoteBodyBlocks(
    markdown: String,
    knownAssetIds: List<String> = emptyList(),
    knownVoiceIds: List<String> = emptyList(),
    knownDocIds: List<String> = emptyList(),
    knownVideoIds: List<String> = emptyList(),
): List<NoteBodyBlock> {
    val norm = markdown.replace("\r\n", "\n").replace('\r', '\n')
    val matches = INLINE_MEDIA_MD_BLOCK_REGEX.findAll(norm).toList()
    val referencedIds = HashSet<String>(matches.size)
    val referencedVoiceIds = HashSet<String>(matches.size)
    val referencedDocIds = HashSet<String>(matches.size)
    val referencedVideoIds = HashSet<String>(matches.size)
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
        val videoExtras = knownVideoIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (extras.isEmpty() && voiceExtras.isEmpty() && docExtras.isEmpty() && videoExtras.isEmpty()) {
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
        for (vid in videoExtras) {
            out.add(NoteBodyBlock.Video(videoId = vid))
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
            "video" -> {
                val vid = m.groupValues[3].trim()
                referencedVideoIds.add(vid)
                out.add(NoteBodyBlock.Video(videoId = vid))
            }
            else -> {
                val meta = parseImageAltMetaFull(m.groupValues[1])
                val aid = m.groupValues[3].trim().lowercase()
                referencedIds.add(aid)
                out.add(
                    NoteBodyBlock.Image(
                        assetId = aid,
                        alt = meta.alt,
                        widthPercent = meta.widthPercent,
                        wrapMode = meta.wrapMode,
                        wrapXPct = meta.wrapXPct,
                        wrapYDp = meta.wrapYDp,
                    )
                )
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
    for (rawVid in knownVideoIds) {
        val vid = rawVid.trim()
        if (vid.isNotEmpty() && referencedVideoIds.add(vid)) {
            out.add(NoteBodyBlock.Video(videoId = vid))
            out.add(NoteBodyBlock.Text(""))
        }
    }
    return out
}

fun serializeNoteBodyBlocks(blocks: List<NoteBodyBlock>): String {
    if (blocks.isEmpty()) return ""
    val hasMedia = blocks.any {
        it is NoteBodyBlock.Image || it is NoteBodyBlock.Voice || it is NoteBodyBlock.Doc || it is NoteBodyBlock.Video
    }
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
                    val formattedAlt = formatImageAltMeta(
                        baseAlt = b.alt,
                        widthPercent = b.widthPercent,
                        wrapMode = b.wrapMode,
                        wrapXPct = b.wrapXPct,
                        wrapYDp = b.wrapYDp,
                    )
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
            is NoteBodyBlock.Video -> {
                val cleanVid = b.videoId.trim()
                if (cleanVid.isNotEmpty()) {
                    parts.add("![视频](video://$cleanVid)")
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

