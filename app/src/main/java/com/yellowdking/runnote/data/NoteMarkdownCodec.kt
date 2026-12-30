package com.yellowdking.runnote.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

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
private val MD_VIDEO_BLOCK_REGEX = Regex("^!\\[([^\\]]*)\\]\\(video://([A-Za-z0-9_-]{1,96})\\)$")
private val MD_INLINE_VIDEO_REGEX = Regex("!\\[[^\\]]*\\]\\(video://[A-Za-z0-9_-]{1,96}\\)", RegexOption.IGNORE_CASE)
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

private val HTML_WRAP_STRUT_SPAN_REGEX = Regex(
    """<span\b[^>]*\brn-wrap-strut\b[^>]*>.*?</span>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

fun stripHtml(markup: String): String =
    unescapeHtml(HTML_TAG_REGEX.replace(HTML_WRAP_STRUT_SPAN_REGEX.replace(markup, ""), " "))
        .replace(WS_REGEX, " ")
        .trim()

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
        val inlineStashes = ArrayList<String>()
        fun putStash(rendered: String): String {
            val sIdx = inlineStashes.size
            inlineStashes.add(rendered)
            return "\u0000RNINL_${sIdx}\u0000"
        }

        var working = text.replace("\u0000", "")
        working = Regex("`([^`]+)`").replace(working) { m ->
            putStash("<code>${escapeHtml(m.groupValues[1])}</code>")
        }
        working = Regex("""\[\[([^\[\]\r\n]+?)\]\]""").replace(working) { m ->
            val rawInner = m.groupValues[1].trim()
            if (rawInner.isEmpty()) {
                m.value
            } else {
                val pipeIdx = rawInner.indexOf('|')
                val (safeId, linkTitle) = if (pipeIdx >= 0) {
                    val left = rawInner.substring(0, pipeIdx).trim()
                    val right = rawInner.substring(pipeIdx + 1).trim()
                    val cid = if (SAFE_ID_REGEX.matches(left)) left else ""
                    cid to right.ifEmpty { left }
                } else {
                    "" to rawInner
                }
                val escId = escapeHtml(safeId)
                val escTitle = escapeHtml(linkTitle)
                putStash("""<a class="rn-wikilink" data-note-id="$escId" data-note-title="$escTitle">[[$escTitle]]</a>""")
            }
        }

        var esc = escapeHtml(working)
        esc = Regex("\\*\\*([^*]+)\\*\\*").replace(esc, "<strong>$1</strong>")
        esc = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)").replace(esc, "<em>$1</em>")
        esc = Regex("==([^=]+)==").replace(esc, "<mark>$1</mark>")
        for (sIdx in inlineStashes.indices) {
            esc = esc.replace("\u0000RNINL_${sIdx}\u0000", inlineStashes[sIdx])
        }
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

        val videoMatch = MD_VIDEO_BLOCK_REGEX.matchEntire(stripped)
        if (videoMatch != null) {
            closeList()
            val vid = escapeHtml(videoMatch.groupValues[2].trim())
            out.add("""<div class="rn-video-block" contenteditable="false" data-video-id="$vid"></div>""")
            idx++
            continue
        }

        val imgMatch = MD_ASSET_IMG_REGEX.matchEntire(stripped)
        if (imgMatch != null) {
            closeList()
            val meta = parseImageAltMetaFull(imgMatch.groupValues[1])
            val altEsc = escapeHtml(meta.alt)
            val aid = imgMatch.groupValues[2].lowercase()
            val isWrapped = meta.wrapMode == "left" || meta.wrapMode == "right"
            val wrapAttr = if (isWrapped) """ data-wrap="${meta.wrapMode}"""" else ""
            val xAttr = if (isWrapped && meta.wrapXPct != null) {
                """ data-x="${formatWrapCoordTenths(meta.wrapXPct)}""""
            } else {
                ""
            }
            val yAttr = if (isWrapped && meta.wrapYDp != null && meta.wrapYDp > 0) {
                """ data-y="${meta.wrapYDp}""""
            } else {
                ""
            }
            out.add(
                """<figure class="rn-image-block" contenteditable="false" data-asset-id="$aid" data-width="${meta.widthPercent}"$wrapAttr$xAttr$yAttr><img data-asset-id="$aid" alt="$altEsc" /></figure>"""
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

private val HTML_WIKILINK_ANCHOR_MD_REGEX = Regex(
    """<a\b([^>]*)>(.*?)</a>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val HTML_WIKILINK_CLASS_MD_REGEX = Regex(
    """\bclass\s*=\s*["'][^"']*\brn-wikilink\b[^"']*["']""",
    RegexOption.IGNORE_CASE,
)
private val HTML_DATA_NOTE_ID_MD_REGEX = Regex(
    """\bdata-note-id\s*=\s*["']([^"']*)["']""",
    RegexOption.IGNORE_CASE,
)
private val HTML_DATA_NOTE_TITLE_MD_REGEX = Regex(
    """\bdata-note-title\s*=\s*["']([^"']*)["']""",
    RegexOption.IGNORE_CASE,
)

private fun replaceHtmlWikiLinksWithMd(fragment: String): String =
    HTML_WIKILINK_ANCHOR_MD_REGEX.replace(fragment) { m ->
        val attrs = m.groupValues[1]
        val inner = m.groupValues[2]
        val isWikiLink = HTML_WIKILINK_CLASS_MD_REGEX.containsMatchIn(attrs) ||
            HTML_DATA_NOTE_TITLE_MD_REGEX.containsMatchIn(attrs) ||
            HTML_DATA_NOTE_ID_MD_REGEX.containsMatchIn(attrs)
        if (!isWikiLink) {
            m.value
        } else {
            val rawId = HTML_DATA_NOTE_ID_MD_REGEX.find(attrs)?.groupValues?.get(1)
                ?.let(::unescapeHtml)?.trim().orEmpty()
            val safeId = if (SAFE_ID_REGEX.matches(rawId)) rawId else ""
            val attrTitle = HTML_DATA_NOTE_TITLE_MD_REGEX.find(attrs)?.groupValues?.get(1)
                ?.let(::unescapeHtml)?.trim().orEmpty()
            val innerText = unescapeHtml(HTML_TAG_REGEX.replace(inner, ""))
                .trim()
                .removePrefix("[[")
                .removeSuffix("]]")
                .trim()
            val finalTitle = attrTitle.ifEmpty { innerText }
            when {
                safeId.isNotEmpty() && finalTitle.isNotEmpty() && finalTitle != safeId -> "[[$safeId|$finalTitle]]"
                safeId.isNotEmpty() -> "[[$safeId]]"
                finalTitle.isNotEmpty() -> "[[$finalTitle]]"
                else -> innerText
            }
        }
    }

private fun inlineHtmlToMd(fragment: String): String {
    var s = HTML_WRAP_STRUT_SPAN_REGEX.replace(fragment, "")
    s = replaceHtmlWikiLinksWithMd(s)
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

    s = HTML_WRAP_STRUT_SPAN_REGEX.replace(s, "")

    s = Regex("""<div[^>]*data-voice-id=["']([A-Za-z0-9_-]{1,96})["'][^>]*>.*?</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n![语音](voice://${m.groupValues[1].trim()})\n" }

    s = Regex("""<div[^>]*data-doc-id=["']([A-Za-z0-9_-]{1,96})["'][^>]*>.*?</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n![文档](doc://${m.groupValues[1].trim()})\n" }

    s = Regex("""<div[^>]*data-video-id=["']([A-Za-z0-9_-]{1,96})["'][^>]*>.*?</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n![视频](video://${m.groupValues[1].trim()})\n" }

    val figWidthRegex = Regex("""data-width=["'](\d+)["']""", RegexOption.IGNORE_CASE)
    val figWrapRegex = Regex("""data-wrap=["'](none|left|right|around)["']""", RegexOption.IGNORE_CASE)
    val figXRegex = Regex("""data-x=["'](\d+(?:\.\d+)?)["']""", RegexOption.IGNORE_CASE)
    val figYRegex = Regex("""data-y=["'](\d+(?:\.\d+)?)["']""", RegexOption.IGNORE_CASE)
    val figAltRegex = Regex("""<img[^>]*\balt=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    s = Regex("""<figure[^>]*data-asset-id=["']([a-f0-9]{64})["'][^>]*>.*?</figure>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m ->
            val full = m.value
            val aid = m.groupValues[1].lowercase()
            val rawAlt = figAltRegex.find(full)?.groupValues?.get(1)?.let { unescapeHtml(it) } ?: "image"
            val parsedMeta = parseImageAltMetaFull(rawAlt)
            val w = figWidthRegex.find(full)?.groupValues?.get(1)?.toIntOrNull() ?: parsedMeta.widthPercent
            val rawWr = figWrapRegex.find(full)?.groupValues?.get(1)?.lowercase() ?: parsedMeta.wrapMode
            val xAttr = figXRegex.find(full)?.groupValues?.get(1)?.toFloatOrNull()
            val yAttr = figYRegex.find(full)?.groupValues?.get(1)?.toFloatOrNull()?.roundToInt()
            val x = when {
                xAttr != null -> xAttr
                rawWr == "around" -> parsedMeta.wrapXPct ?: ((100f - w.coerceIn(20, 100)) * 0.5f)
                else -> parsedMeta.wrapXPct
            }
            val wr = if (rawWr == "around") "left" else rawWr
            val y = yAttr ?: parsedMeta.wrapYDp
            "\n![${formatImageAltMeta("image", w, wr, x, y)}](asset://$aid)\n"
        }

    s = Regex("""<img[^>]*data-asset-id=["']([a-f0-9]{64})["'][^>]*/?>""", RegexOption.IGNORE_CASE)
        .replace(s, "\n![image](asset://$1)\n")

    s = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        .replace(s) { m -> "\n${inlineHtmlToMd(m.groupValues[1])}\n" }

    s = replaceHtmlWikiLinksWithMd(s)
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
