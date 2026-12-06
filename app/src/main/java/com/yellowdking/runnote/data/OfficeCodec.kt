package com.yellowdking.runnote.data

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

@Serializable
data class PdfNormalizedPoint(
    val x: Float,
    val y: Float,
)

@Serializable
data class PdfInkStroke(
    val tool: String = "pen", // "pen" | "highlighter"
    val colorHex: String = "#D94B4B",
    val widthRatio: Float = 0.0038f,
    val alpha: Float = 0.96f,
    val points: List<PdfNormalizedPoint> = emptyList(),
)

@Serializable
data class PdfAnnotationsPayload(
    val version: Int = 1,
    val pages: Map<String, List<PdfInkStroke>> = emptyMap(),
)

@Serializable
data class DocAttachmentData(
    val id: String,
    val assetId: String = "",
    val fileName: String = "未命名文档.docx",
    val mime: String = OfficeCodec.DOCX_MIME,
    val docKind: String = "doc",
    val docType: String = "",
    val pageCount: Int = 0,
    val pdfAnnotationsJson: String = "",
    val sizeBytes: Long = 0L,
    val updatedAt: String = "",
    val summary: String = "",
) {
    val isPdf: Boolean
        get() = docType.equals("pdf", ignoreCase = true) ||
            docKind.equals("pdf", ignoreCase = true) ||
            mime.equals(OfficeCodec.PDF_MIME, ignoreCase = true) ||
            fileName.endsWith(".pdf", ignoreCase = true)
}

data class OfficeDocBlock(
    val type: String, // "p" | "h1" | "h2" | "h3" | "table"
    val text: String = "",
    val rows: List<List<String>> = emptyList(),
)

data class OfficeSheetData(
    val name: String,
    val rows: List<List<String>>,
)

data class OfficeSlideData(
    val title: String,
    val body: String,
)

data class ParsedOfficeDocument(
    val docKind: String, // "doc" | "sheet" | "ppt" | "pdf"
    val format: String,
    val editable: Boolean,
    val docType: String = docKind,
    val pageCount: Int = 0,
    val externalOnly: Boolean = false,
    val fileName: String = "",
    val mime: String = "",
    val sizeBytes: Long = 0L,
    val blocks: List<OfficeDocBlock> = emptyList(),
    val editableText: String = "",
    val sheets: List<OfficeSheetData> = emptyList(),
    val slides: List<OfficeSlideData> = emptyList(),
)

fun parseTextDocAttachments(content: JsonObject): List<DocAttachmentData> {
    val arr = content["docAttachments"] as? JsonArray ?: return emptyList()
    val out = ArrayList<DocAttachmentData>(arr.size)
    for (el in arr) {
        val obj = el as? JsonObject ?: continue
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (id.isEmpty() || aid.isEmpty()) continue
        val fname = obj["fileName"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null } ?: "文档"
        val rawMime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val (normMime, _) = OfficeCodec.normalizeMimeAndExt(fname, rawMime)
        val explicitType = obj["docType"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifEmpty { null }
        val kind = explicitType
            ?: obj["docKind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.ifEmpty { null }
            ?: OfficeCodec.classifyDocKind(fname, normMime)
        val pCount = (obj["pageCount"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        val pdfAnnJson = obj["pdfAnnotationsJson"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val sz = obj["sizeBytes"]?.jsonPrimitive?.longOrNull
            ?: obj["sizeBytes"]?.jsonPrimitive?.intOrNull?.toLong()
            ?: 0L
        val upd = obj["updatedAt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val summary = obj["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        out.add(
            DocAttachmentData(
                id = id,
                assetId = aid,
                fileName = fname,
                mime = if (kind == "pdf") OfficeCodec.PDF_MIME else normMime,
                docKind = kind,
                docType = explicitType ?: kind,
                pageCount = pCount,
                pdfAnnotationsJson = pdfAnnJson,
                sizeBytes = sz,
                updatedAt = upd,
                summary = summary,
            )
        )
    }
    return out
}

fun encodeDocAttachmentJson(doc: DocAttachmentData): JsonObject = buildJsonObject {
    val resolvedKind = if (doc.isPdf) "pdf" else doc.docKind
    val resolvedType = if (doc.isPdf) "pdf" else doc.docType.ifEmpty { doc.docKind }
    put("id", doc.id)
    put("assetId", doc.assetId.lowercase())
    put("fileName", doc.fileName)
    put("mime", if (doc.isPdf) OfficeCodec.PDF_MIME else doc.mime)
    put("docKind", resolvedKind)
    put("docType", resolvedType)
    if (doc.pageCount > 0) put("pageCount", doc.pageCount)
    if (doc.pdfAnnotationsJson.isNotEmpty()) put("pdfAnnotationsJson", doc.pdfAnnotationsJson)
    put("sizeBytes", doc.sizeBytes)
    if (doc.updatedAt.isNotEmpty()) put("updatedAt", doc.updatedAt)
    if (doc.summary.isNotEmpty()) put("summary", doc.summary)
}

object OfficeCodec {
    const val PDF_MIME = "application/pdf"
    const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val PPTX_MIME = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    const val DOC_LEGACY_MIME = "application/msword"
    const val XLS_LEGACY_MIME = "application/vnd.ms-excel"
    const val PPT_LEGACY_MIME = "application/vnd.ms-powerpoint"

    private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val XL_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val P_NS = "http://schemas.openxmlformats.org/presentationml/2006/main"
    private const val REL_DOC_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val REL_PKG_NS = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val XML_DECL = "<" + """?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""

    private const val MAX_OFFICE_RAW_BYTES = 40 * 1024 * 1024
    private const val MAX_XML_ENTRY_BYTES = 24 * 1024 * 1024
    const val MAX_SHEET_ROWS = 2000
    const val MAX_SHEET_COLS = 64

    val DOC_EXT_TO_MIME: Map<String, String> = mapOf(
        ".docx" to DOCX_MIME,
        ".doc" to DOC_LEGACY_MIME,
        ".xlsx" to XLSX_MIME,
        ".xls" to XLS_LEGACY_MIME,
        ".csv" to "text/csv",
        ".tsv" to "text/tab-separated-values",
        ".pptx" to PPTX_MIME,
        ".ppt" to PPT_LEGACY_MIME,
        ".txt" to "text/plain",
        ".md" to "text/markdown",
        ".rtf" to "application/rtf",
        ".pdf" to "application/pdf",
    )

    val DOC_MIME_TO_EXT: Map<String, String> = mapOf(
        DOCX_MIME to ".docx",
        DOC_LEGACY_MIME to ".doc",
        XLSX_MIME to ".xlsx",
        XLS_LEGACY_MIME to ".xls",
        "text/csv" to ".csv",
        "application/csv" to ".csv",
        "text/tab-separated-values" to ".tsv",
        PPTX_MIME to ".pptx",
        PPT_LEGACY_MIME to ".ppt",
        "text/plain" to ".txt",
        "text/markdown" to ".md",
        "application/rtf" to ".rtf",
        "text/rtf" to ".rtf",
        "application/pdf" to ".pdf",
    )

    private val CELL_REF_RE = Regex("^([A-Za-z]+)(\\d+)$")
    private val NUM_RE = Regex("^-?(?:0|[1-9]\\d*)(?:\\.\\d+)?$")

    fun normalizeMimeAndExt(fileName: String, mime: String): Pair<String, String> {
        val dot = fileName.lastIndexOf('.')
        val ext = if (dot >= 0) fileName.substring(dot).lowercase() else ""
        val cleanMime = mime.substringBefore(';').trim().lowercase()
        DOC_EXT_TO_MIME[ext]?.let { return it to ext }
        DOC_MIME_TO_EXT[cleanMime]?.let { return cleanMime to it }
        return (cleanMime.ifEmpty { "application/octet-stream" }) to (ext.ifEmpty { ".bin" })
    }

    fun classifyDocKind(fileName: String, mime: String): String {
        val (normMime, ext) = normalizeMimeAndExt(fileName, mime)
        if (ext == ".pdf" || normMime == "application/pdf") return "pdf"
        if (ext in setOf(".xlsx", ".xls", ".csv", ".tsv") || "spreadsheet" in normMime || "excel" in normMime || normMime == "text/csv" || normMime == "text/tab-separated-values") {
            return "sheet"
        }
        if (ext in setOf(".pptx", ".ppt") || "presentation" in normMime || "powerpoint" in normMime) {
            return "ppt"
        }
        return "doc"
    }

    fun formatDocSize(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${(bytes / 1024L).coerceAtLeast(1L)} KB"
        else -> String.format("%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
    }

    fun colIndexToLetters(index: Int): String {
        var n = index.coerceAtLeast(0) + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.append(('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    private fun colLettersToIndex(letters: String): Int {
        var idx = 0
        for (ch in letters.uppercase()) {
            if (ch in 'A'..'Z') {
                idx = idx * 26 + (ch.code - 'A'.code + 1)
            }
        }
        return (idx - 1).coerceAtLeast(0)
    }

    private fun xmlEscape(value: String): String {
        val sb = StringBuilder(value.length + 16)
        for (ch in value) {
            val c = ch.code
            if (c < 0x20 && ch != '\t' && ch != '\n' && ch != '\r') continue
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun decodeTextAuto(raw: ByteArray): String {
        if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) {
            return String(raw, 3, raw.size - 3, StandardCharsets.UTF_8)
        }
        val utf8 = runCatching {
            val dec = StandardCharsets.UTF_8.newDecoder()
            dec.decode(java.nio.ByteBuffer.wrap(raw)).toString()
        }.getOrNull()
        if (utf8 != null) return utf8
        val gb = runCatching { String(raw, Charset.forName("GB18030")) }.getOrNull()
        return gb ?: String(raw, StandardCharsets.UTF_8)
    }

    private fun shouldExtractOfficeZipEntry(cleanName: String): Boolean {
        val low = cleanName.lowercase()
        if (low.startsWith("media/") || "/media/" in low) return false
        return low.endsWith(".xml") || low.endsWith(".rels")
    }

    private fun unzipEntries(rawBytes: ByteArray): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        val buf = ByteArray(16 * 1024)
        ZipInputStream(ByteArrayInputStream(rawBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val cleanName = entry.name.replace('\\', '/').removePrefix("/")
                    if (shouldExtractOfficeZipEntry(cleanName)) {
                        val out = ByteArrayOutputStream()
                        var read = zis.read(buf)
                        while (read > 0) {
                            total += read
                            if (total > MAX_OFFICE_RAW_BYTES * 2L || out.size() + read > MAX_XML_ENTRY_BYTES) {
                                throw IllegalArgumentException("文档内容超出上限")
                            }
                            out.write(buf, 0, read)
                            read = zis.read(buf)
                        }
                        entries[cleanName] = out.toByteArray()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    private fun parseXmlSafe(xmlBytes: ByteArray): Document {
        val head = String(xmlBytes, 0, minOf(xmlBytes.size, 4096), StandardCharsets.ISO_8859_1).uppercase()
        if (("<" + "!ENTITY") in head || ("<" + "!DOCTYPE") in head) {
            throw IllegalArgumentException("不支持的文档 XML 声明")
        }
        val dbf = DocumentBuilderFactory.newInstance()
        dbf.isNamespaceAware = true
        dbf.isExpandEntityReferences = false
        runCatching { dbf.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        return dbf.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
    }

    private fun localNameOf(node: Node): String =
        node.localName ?: node.nodeName.substringAfterLast(':')

    private fun childElements(parent: Node): List<Element> {
        val list = ArrayList<Element>()
        val nl = parent.childNodes
        for (i in 0 until nl.length) {
            val item = nl.item(i)
            if (item is Element) list.add(item)
        }
        return list
    }

    private fun descendantsByLocal(root: Node, targetLocal: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(n: Node) {
            val nl = n.childNodes
            for (i in 0 until nl.length) {
                val c = nl.item(i)
                if (c is Element) {
                    if (localNameOf(c) == targetLocal) out.add(c)
                    walk(c)
                }
            }
        }
        walk(root)
        return out
    }

    private fun attrByLocal(el: Element, local: String): String {
        val direct = el.getAttribute(local)
        if (direct.isNotEmpty()) return direct
        val attrs = el.attributes ?: return ""
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val ln = a.localName ?: a.nodeName.substringAfterLast(':')
            if (ln == local) return a.nodeValue.orEmpty()
        }
        return ""
    }

    // ---- DOCX ----

    private fun extractDocxParagraph(pEl: Element): Pair<String, String> {
        var styleKind = "p"
        val pPr = childElements(pEl).firstOrNull { localNameOf(it) == "pPr" }
        val pStyle = pPr?.let { childElements(it).firstOrNull { c -> localNameOf(c) == "pStyle" } }
        if (pStyle != null) {
            val sval = attrByLocal(pStyle, "val").lowercase()
            styleKind = when {
                sval in setOf("heading1", "1", "title", "标题1", "标题 1") -> "h1"
                sval in setOf("heading2", "2", "subtitle", "标题2", "标题 2") -> "h2"
                sval.startsWith("heading") -> "h3"
                else -> "p"
            }
        }
        val sb = StringBuilder()
        fun walkRuns(n: Node) {
            val nl = n.childNodes
            for (i in 0 until nl.length) {
                val c = nl.item(i)
                if (c is Element) {
                    when (localNameOf(c)) {
                        "t" -> sb.append(c.textContent.orEmpty())
                        "tab" -> sb.append('\t')
                        "br", "cr" -> sb.append('\n')
                        else -> walkRuns(c)
                    }
                }
            }
        }
        walkRuns(pEl)
        return styleKind to sb.toString()
    }

    private fun parseWordXmlRoot(root: Element, fmt: String = "docx"): ParsedOfficeDocument {
        val body = descendantsByLocal(root, "body").firstOrNull()
            ?: childElements(root).firstOrNull { localNameOf(it) == "body" }
            ?: root

        val blocks = ArrayList<OfficeDocBlock>()
        val editLines = ArrayList<String>()

        for (child in childElements(body)) {
            when (localNameOf(child)) {
                "p" -> {
                    val (skind, txt) = extractDocxParagraph(child)
                    blocks.add(OfficeDocBlock(type = skind, text = txt))
                    when (skind) {
                        "h1" -> editLines.add("# $txt".trimEnd())
                        "h2" -> editLines.add("## $txt".trimEnd())
                        "h3" -> editLines.add("### $txt".trimEnd())
                        else -> editLines.add(txt)
                    }
                }
                "tbl" -> {
                    val rows = ArrayList<List<String>>()
                    for (tr in descendantsByLocal(child, "tr")) {
                        val cells = childElements(tr).filter { localNameOf(it) == "tc" }.map { tc ->
                            childElements(tc)
                                .filter { localNameOf(it) == "p" }
                                .map { extractDocxParagraph(it).second.trim() }
                                .filter { it.isNotEmpty() }
                                .joinToString(" ")
                        }
                        if (cells.isNotEmpty()) rows.add(cells)
                    }
                    if (rows.isNotEmpty()) {
                        val colN = rows.maxOf { it.size }.coerceAtLeast(1)
                        val normRows = rows.map { r -> r + List((colN - r.size).coerceAtLeast(0)) { "" } }
                        blocks.add(OfficeDocBlock(type = "table", rows = normRows))
                        if (editLines.isNotEmpty() && editLines.last().isNotEmpty()) editLines.add("")
                        editLines.add("| " + normRows[0].joinToString(" | ") { it.replace("|", "\\|") } + " |")
                        editLines.add("| " + List(colN) { "---" }.joinToString(" | ") + " |")
                        for (r in normRows.drop(1)) {
                            editLines.add("| " + r.joinToString(" | ") { it.replace("|", "\\|") } + " |")
                        }
                        editLines.add("")
                    }
                }
            }
        }
        return ParsedOfficeDocument(
            docKind = "doc",
            format = fmt,
            editable = true,
            blocks = blocks,
            editableText = editLines.joinToString("\n").trim(),
        )
    }

    private fun parseDocx(rawBytes: ByteArray): ParsedOfficeDocument {
        val zip = unzipEntries(rawBytes)
        val docXml = zip["word/document.xml"] ?: throw IllegalArgumentException("无效的 Word 文档")
        val dom = parseXmlSafe(docXml)
        return parseWordXmlRoot(dom.documentElement, fmt = "docx")
    }

    // ---- Legacy MS-DOC (OLE2 Word 97-2003 / Word 6-95 / RTF / WordXML / HTML) ----

    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
    )

    private val RTF_SKIP_DESTS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
        "header", "footer", "headerl", "headerr", "headerf", "footerl", "footerr", "footerf",
        "ftnsep", "ftnsepc", "aftnsep", "aftnsepc", "shpinst", "themedata",
        "colorschememapping", "latentstyles", "datastore", "xmlopen", "mmathPr",
    )

    private fun u16le(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun i32le(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)

    private fun u32le(buf: ByteArray, off: Int): Long =
        i32le(buf, off).toLong() and 0xFFFFFFFFL

    private fun stripWordFieldsAndControls(rawText: String): String {
        val out = StringBuilder(rawText.length)
        val inResultStack = ArrayList<Boolean>()
        for (ch in rawText) {
            val code = ch.code
            if (code == 0x13) {
                inResultStack.add(false)
                continue
            }
            if (code == 0x14) {
                if (inResultStack.isNotEmpty()) inResultStack[inResultStack.lastIndex] = true
                continue
            }
            if (code == 0x15) {
                if (inResultStack.isNotEmpty()) inResultStack.removeAt(inResultStack.lastIndex)
                continue
            }
            if (inResultStack.isNotEmpty() && !inResultStack.all { it }) {
                continue
            }
            when {
                code == 0x1E -> out.append('-')
                code == 0x0B || code == 0x0C -> out.append('\n')
                code == 0x07 || code == 0x09 || code == 0x0A || code == 0x0D || code >= 0x20 -> {
                    if (code != 0xFFFC && code != 0xFFFD) out.append(ch)
                }
            }
        }
        return out.toString()
    }

    private fun wordRawTextToDocResult(rawText: String, fmt: String = "doc"): ParsedOfficeDocument {
        val cleaned = stripWordFieldsAndControls(rawText).replace("\r\n", "\r").replace('\n', '\r')
        val blocks = ArrayList<OfficeDocBlock>()
        val editLines = ArrayList<String>()

        fun emitParagraph(pStr: String) {
            val s = pStr.trim('\u0000')
            blocks.add(OfficeDocBlock(type = "p", text = s))
            editLines.add(s)
        }

        fun emitTable(rows: List<List<String>>) {
            if (rows.isEmpty()) return
            val colN = rows.maxOf { it.size }.coerceAtLeast(1)
            val normRows = rows.map { r -> r + List((colN - r.size).coerceAtLeast(0)) { "" } }
            blocks.add(OfficeDocBlock(type = "table", rows = normRows))
            if (editLines.isNotEmpty() && editLines.last().isNotEmpty()) editLines.add("")
            editLines.add("| " + normRows[0].joinToString(" | ") { it.replace("|", "\\|") } + " |")
            editLines.add("| " + List(colN) { "---" }.joinToString(" | ") + " |")
            for (r in normRows.drop(1)) {
                editLines.add("| " + r.joinToString(" | ") { it.replace("|", "\\|") } + " |")
            }
            editLines.add("")
        }

        var pos = 0
        val total = cleaned.length
        while (pos < total) {
            val nextCell = cleaned.indexOf('\u0007', pos)
            if (nextCell < 0) {
                for (ln in cleaned.substring(pos).split('\r')) {
                    emitParagraph(ln)
                }
                break
            }
            val lastCr = cleaned.lastIndexOf('\r', nextCell)
            if (lastCr >= pos) {
                for (ln in cleaned.substring(pos, lastCr).split('\r')) {
                    emitParagraph(ln)
                }
                pos = lastCr + 1
            }

            val tblRows = ArrayList<List<String>>()
            while (pos < total) {
                val cIdx = cleaned.indexOf('\u0007', pos)
                if (cIdx < 0) break
                val rIdx = cleaned.indexOf('\r', pos)
                if (rIdx in 0 until cIdx) break
                val rowEnd = cleaned.indexOf("\u0007\u0007", pos)
                if (rowEnd < 0) {
                    val cellVal = cleaned.substring(pos, cIdx).replace('\r', ' ').trim()
                    if (cellVal.isNotEmpty()) tblRows.add(listOf(cellVal))
                    pos = cIdx + 1
                    break
                }
                val rowChunk = cleaned.substring(pos, rowEnd)
                val cells = rowChunk.split('\u0007').map { it.replace('\r', ' ').trim() }
                tblRows.add(cells)
                pos = rowEnd + 2
                while (pos < total && cleaned[pos] == '\r') {
                    val peekC = cleaned.indexOf('\u0007', pos + 1)
                    val peekR = cleaned.indexOf('\r', pos + 1)
                    if (peekC >= 0 && (peekR < 0 || peekC < peekR)) {
                        pos++
                    } else {
                        pos++
                        break
                    }
                }
            }
            if (tblRows.isNotEmpty()) emitTable(tblRows)
        }

        while (blocks.isNotEmpty() && blocks.last().type == "p" && blocks.last().text.isEmpty()) {
            blocks.removeAt(blocks.lastIndex)
        }
        return ParsedOfficeDocument(
            docKind = "doc",
            format = fmt,
            editable = true,
            blocks = blocks,
            editableText = editLines.joinToString("\n").trim(),
        )
    }

    private fun parseRtf(rawBytes: ByteArray): ParsedOfficeDocument {
        val headAscii = String(rawBytes, 0, minOf(rawBytes.size, 1024), StandardCharsets.ISO_8859_1)
        val cpg = Regex("""\\ansicpg(\d+)""").find(headAscii)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 936
        val charsetName = when (cpg) {
            950 -> "Big5"
            932 -> "Shift_JIS"
            949 -> "EUC-KR"
            65001 -> "UTF-8"
            1252 -> "windows-1252"
            else -> "GB18030"
        }
        val primaryCs = runCatching { Charset.forName(charsetName) }.getOrDefault(StandardCharsets.UTF_8)
        val gbCs = runCatching { Charset.forName("GB18030") }.getOrDefault(StandardCharsets.UTF_8)
        val winCs = runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)

        val src = String(rawBytes, StandardCharsets.ISO_8859_1)
        val out = StringBuilder()
        val hexBuf = ByteArrayOutputStream()

        fun flushHex() {
            if (hexBuf.size() == 0) return
            val b = hexBuf.toByteArray()
            hexBuf.reset()
            for (cs in listOf(primaryCs, gbCs, StandardCharsets.UTF_8, winCs)) {
                val decoded = runCatching {
                    cs.newDecoder().decode(ByteBuffer.wrap(b)).toString()
                }.getOrNull()
                if (decoded != null) {
                    out.append(decoded)
                    return
                }
            }
            out.append(String(b, StandardCharsets.ISO_8859_1))
        }

        val ucStack = ArrayList<Int>().apply { add(1) }
        val igStack = ArrayList<Boolean>().apply { add(false) }
        var i = 0
        val n = src.length
        var skipChars = 0

        while (i < n) {
            val ch = src[i]
            if (ch == '{') {
                flushHex()
                ucStack.add(ucStack.last())
                igStack.add(igStack.last())
                i++
                continue
            }
            if (ch == '}') {
                flushHex()
                if (ucStack.size > 1) {
                    ucStack.removeAt(ucStack.lastIndex)
                    igStack.removeAt(igStack.lastIndex)
                }
                i++
                continue
            }
            if (ch == '\r' || ch == '\n') {
                i++
                continue
            }
            val ignoring = igStack.last()
            if (ch == '\\') {
                if (i + 1 >= n) break
                val nxt = src[i + 1]
                if (nxt == '*') {
                    flushHex()
                    igStack[igStack.lastIndex] = true
                    i += 2
                    continue
                }
                if (nxt == '\\' || nxt == '{' || nxt == '}') {
                    flushHex()
                    if (skipChars > 0) skipChars-- else if (!ignoring) out.append(nxt)
                    i += 2
                    continue
                }
                if (nxt == '\'') {
                    if (i + 4 <= n) {
                        val hx = src.substring(i + 2, i + 4)
                        val v = hx.toIntOrNull(16)
                        if (v != null) {
                            if (skipChars > 0) skipChars-- else if (!ignoring) hexBuf.write(v)
                            i += 4
                            continue
                        }
                    }
                    i += 2
                    continue
                }
                if (nxt == '~') {
                    flushHex()
                    if (!ignoring) out.append(' ')
                    i += 2
                    continue
                }
                if (nxt == '-' || nxt == '_') {
                    flushHex()
                    if (!ignoring && nxt == '_') out.append('-')
                    i += 2
                    continue
                }
                var j = i + 1
                while (j < n && src[j].isLetter()) j++
                val word = src.substring(i + 1, j)
                var k = j
                if (k < n && src[k] == '-') k++
                while (k < n && src[k].isDigit()) k++
                val numStr = src.substring(j, k)
                if (k < n && src[k] == ' ') k++

                if (word != "u") flushHex()
                if (word in RTF_SKIP_DESTS) {
                    igStack[igStack.lastIndex] = true
                } else if (word == "uc") {
                    numStr.toIntOrNull()?.let { ucStack[ucStack.lastIndex] = it.coerceAtLeast(0) }
                } else if (word == "u") {
                    flushHex()
                    val numVal = numStr.toIntOrNull()
                    if (numVal != null && !ignoring) {
                        val u16 = if (numVal < 0) numVal + 65536 else numVal
                        if (u16 in 0..0xFFFF) out.append(u16.toChar())
                    }
                    skipChars = ucStack.last()
                } else if (!ignoring) {
                    when (word) {
                        "par", "line", "sect", "page" -> out.append('\r')
                        "tab" -> out.append('\t')
                        "cell", "nestcell", "row", "nestrow" -> out.append('\u0007')
                        "emdash" -> out.append('—')
                        "endash" -> out.append('–')
                        "lquote" -> out.append('‘')
                        "rquote" -> out.append('’')
                        "ldblquote" -> out.append('“')
                        "rdblquote" -> out.append('”')
                        "bullet" -> out.append('•')
                    }
                }
                i = k
                continue
            }
            flushHex()
            if (skipChars > 0) skipChars-- else if (!ignoring) out.append(ch)
            i++
        }
        flushHex()
        return wordRawTextToDocResult(out.toString(), fmt = "rtf")
    }

    private fun extractOle2Streams(raw: ByteArray): Map<String, ByteArray> {
        if (raw.size < 512) throw IllegalArgumentException("不是有效的 OLE2 文档")
        for (k in 0 until 8) {
            if (raw[k] != OLE2_MAGIC[k]) throw IllegalArgumentException("不是有效的 OLE2 文档")
        }
        val sectorShift = u16le(raw, 0x1E)
        val miniShift = u16le(raw, 0x20)
        if (sectorShift !in 7..16 || miniShift !in 4..12) throw IllegalArgumentException("OLE2 扇区参数异常")
        val sectorSize = 1 shl sectorShift
        val miniSectorSize = 1 shl miniShift

        val firstDirSec = i32le(raw, 0x30)
        val miniCutoff = u32le(raw, 0x38).let { if (it <= 0L) 4096L else it }
        val firstMiniFatSec = i32le(raw, 0x3C)
        val numMiniFatSecs = u32le(raw, 0x40).toInt().coerceAtLeast(0)
        val firstDifatSec = i32le(raw, 0x44)
        val numDifatSecs = u32le(raw, 0x48).toInt().coerceAtLeast(0)

        fun secSlice(secId: Int): ByteArray? {
            if (secId < 0) return null
            val offL = (secId.toLong() + 1L) * sectorSize.toLong()
            if (offL < 0L || offL >= raw.size.toLong()) return null
            val off = offL.toInt()
            val end = minOf(raw.size, off + sectorSize)
            return raw.copyOfRange(off, end)
        }

        val difat = ArrayList<Int>()
        for (pos in 0x4C until 0x200 step 4) {
            val sid = i32le(raw, pos)
            if (sid >= 0) difat.add(sid)
        }
        var curDifat = firstDifatSec
        var steps = 0
        val perDifat = (sectorSize / 4) - 1
        while (curDifat >= 0 && steps < minOf(numDifatSecs + 4, 4096)) {
            val blk = secSlice(curDifat) ?: break
            if (blk.size < sectorSize) break
            for (idx in 0 until perDifat) {
                val sid = i32le(blk, idx * 4)
                if (sid >= 0) difat.add(sid)
            }
            curDifat = i32le(blk, perDifat * 4)
            steps++
        }

        val fatList = ArrayList<Int>()
        for (fSid in difat) {
            val blk = secSlice(fSid) ?: continue
            val cnt = blk.size / 4
            for (idx in 0 until cnt) fatList.add(i32le(blk, idx * 4))
            if (fatList.size.toLong() * 4L > MAX_OFFICE_RAW_BYTES * 2L) break
        }

        fun readChain(startSec: Int, maxLen: Int): ByteArray {
            if (startSec < 0 || maxLen <= 0) return ByteArray(0)
            val out = ByteArrayOutputStream(minOf(maxLen, 65536))
            var cur = startSec
            val seen = HashSet<Int>()
            while (cur >= 0 && seen.add(cur) && out.size() < maxLen) {
                val chunk = secSlice(cur) ?: break
                val take = minOf(chunk.size, maxLen - out.size())
                out.write(chunk, 0, take)
                cur = if (cur < fatList.size) fatList[cur] else -2
            }
            return out.toByteArray()
        }

        val dirBytes = readChain(firstDirSec, 8 * 1024 * 1024)
        data class DirEnt(val name: String, val objType: Int, val startSec: Int, val size: Int)
        val entries = ArrayList<DirEnt>()
        var dOff = 0
        while (dOff + 128 <= dirBytes.size) {
            val nameCb = u16le(dirBytes, dOff + 0x40)
            val objType = dirBytes[dOff + 0x42].toInt() and 0xFF
            if (objType != 0 && nameCb >= 2) {
                val rawNameLen = minOf(64, nameCb - 2)
                val name = String(dirBytes, dOff, rawNameLen, StandardCharsets.UTF_16LE).trimEnd('\u0000')
                val startSec = i32le(dirBytes, dOff + 0x74)
                val szLong = if (sectorSize == 4096) {
                    ByteBuffer.wrap(dirBytes, dOff + 0x78, 8).order(ByteOrder.LITTLE_ENDIAN).long
                } else {
                    u32le(dirBytes, dOff + 0x78)
                }
                val capped = szLong.coerceIn(0L, MAX_OFFICE_RAW_BYTES.toLong()).toInt()
                entries.add(DirEnt(name, objType, startSec, capped))
            }
            dOff += 128
        }

        val rootEnt = entries.firstOrNull { it.objType == 5 && it.startSec >= 0 && it.size > 0 }
        val miniStream = if (rootEnt != null) readChain(rootEnt.startSec, rootEnt.size) else ByteArray(0)

        val miniFat = ArrayList<Int>()
        if (firstMiniFatSec >= 0 && numMiniFatSecs > 0) {
            val mfBytes = readChain(firstMiniFatSec, maxOf(sectorSize, numMiniFatSecs * sectorSize))
            for (idx in 0 until (mfBytes.size / 4)) miniFat.add(i32le(mfBytes, idx * 4))
        }

        fun readMiniChain(startMsec: Int, size: Int): ByteArray {
            if (startMsec < 0 || size <= 0 || miniStream.isEmpty()) return ByteArray(0)
            val out = ByteArrayOutputStream(size)
            var cur = startMsec
            val seen = HashSet<Int>()
            while (cur >= 0 && seen.add(cur) && out.size() < size) {
                val off = cur * miniSectorSize
                if (off < 0 || off >= miniStream.size) break
                val take = minOf(miniSectorSize, miniStream.size - off, size - out.size())
                out.write(miniStream, off, take)
                cur = if (cur < miniFat.size) miniFat[cur] else -2
            }
            return out.toByteArray()
        }

        val wanted = setOf("worddocument", "1table", "0table")
        val streams = HashMap<String, ByteArray>()
        for (ent in entries) {
            val low = ent.name.lowercase()
            if (ent.objType == 2 && low in wanted && ent.size > 0) {
                streams[low] = if (ent.size.toLong() < miniCutoff && miniStream.isNotEmpty()) {
                    readMiniChain(ent.startSec, ent.size)
                } else {
                    readChain(ent.startSec, ent.size)
                }
            }
        }
        return streams
    }

    private fun parseMsDocOle2(rawBytes: ByteArray): ParsedOfficeDocument {
        val streams = extractOle2Streams(rawBytes)
        val wordDoc = streams["worddocument"] ?: throw IllegalArgumentException("未找到 WordDocument 正文流")
        if (wordDoc.size < 68) throw IllegalArgumentException("WordDocument 结构不完整")

        val nFib = u16le(wordDoc, 0x02)
        val flags = u16le(wordDoc, 0x0A)
        val tblKey = if ((flags and 0x0200) != 0) "1table" else "0table"
        val tblStream = streams[tblKey] ?: streams["1table"] ?: streams["0table"]
        val winCs = runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)

        var extractedText: String? = null

        if (tblStream != null && wordDoc.size >= 156) {
            runCatching {
                var pos = 32L
                val csw = u16le(wordDoc, pos.toInt()).toLong()
                pos += 2L + csw * 2L
                if (pos + 2L <= wordDoc.size.toLong()) {
                    val cslw = u16le(wordDoc, pos.toInt()).toLong()
                    val lwStart = pos + 2L
                    if (lwStart + 16L <= wordDoc.size.toLong()) {
                        val ccpText = i32le(wordDoc, (lwStart + 12L).toInt()).toLong()
                        pos = lwStart + cslw * 4L
                        if (pos + 2L <= wordDoc.size.toLong()) {
                            val cbFcLcb = u16le(wordDoc, pos.toInt()).toLong()
                            val fcLcbStart = pos + 2L

                            if (cbFcLcb > 33L && fcLcbStart + 34L * 8L <= wordDoc.size.toLong() && ccpText > 0L) {
                                val fcClx = u32le(wordDoc, (fcLcbStart + 33L * 8L).toInt())
                                val lcbClx = u32le(wordDoc, (fcLcbStart + 33L * 8L + 4L).toInt())
                                if (fcClx >= 0L && lcbClx > 0L && fcClx + lcbClx <= tblStream.size.toLong()) {
                                    val clx = tblStream.copyOfRange(fcClx.toInt(), (fcClx + lcbClx).toInt())
                                    var p = 0L
                                    while (p < clx.size.toLong() && (clx[p.toInt()].toInt() and 0xFF) == 0x01) {
                                        if (p + 3L > clx.size.toLong()) break
                                        val cbGrpprl = u16le(clx, (p + 1L).toInt()).toLong()
                                        p += 3L + cbGrpprl
                                    }
                                    if (p + 5L <= clx.size.toLong() && (clx[p.toInt()].toInt() and 0xFF) == 0x02) {
                                        val lcbPcd = u32le(clx, (p + 1L).toInt())
                                        if (lcbPcd >= 16L && p + 5L + lcbPcd <= clx.size.toLong() && (lcbPcd - 4L) % 12L == 0L) {
                                            val plc = clx.copyOfRange((p + 5L).toInt(), (p + 5L + lcbPcd).toInt())
                                            val nPieces = ((lcbPcd - 4L) / 12L).toInt()
                                            val pcdBase = (nPieces.toLong() + 1L) * 4L
                                            val sb = StringBuilder()
                                            for (idx in 0 until nPieces) {
                                                val cp0 = u32le(plc, idx * 4)
                                                var cp1 = u32le(plc, (idx + 1) * 4)
                                                if (cp0 >= ccpText) break
                                                if (cp1 > ccpText) cp1 = ccpText
                                                val charCnt = cp1 - cp0
                                                if (charCnt <= 0L) continue
                                                val fcRaw = u32le(plc, (pcdBase + idx.toLong() * 8L + 2L).toInt())
                                                val isComp = (fcRaw and 0x40000000L) != 0L
                                                val fcVal = fcRaw and 0x3FFFFFFFL
                                                if (isComp) {
                                                    val bOff = fcVal / 2L
                                                    if (bOff in 0L until wordDoc.size.toLong()) {
                                                        val end = minOf(wordDoc.size.toLong(), bOff + charCnt)
                                                        sb.append(String(wordDoc, bOff.toInt(), (end - bOff).toInt(), winCs))
                                                    }
                                                } else {
                                                    val bOff = fcVal
                                                    if (bOff in 0L until wordDoc.size.toLong()) {
                                                        val byteSpan = if (charCnt > wordDoc.size.toLong()) wordDoc.size.toLong() else charCnt * 2L
                                                        val end = minOf(wordDoc.size.toLong(), bOff + byteSpan)
                                                        sb.append(String(wordDoc, bOff.toInt(), (end - bOff).toInt(), StandardCharsets.UTF_16LE))
                                                    }
                                                }
                                            }
                                            extractedText = sb.toString()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (extractedText == null) {
            val fcMin = u32le(wordDoc, 0x18)
            val fcMac = u32le(wordDoc, 0x1C)
            val rawSlice = if (fcMin >= 1L && fcMin < fcMac && fcMac <= wordDoc.size.toLong()) {
                wordDoc.copyOfRange(fcMin.toInt(), fcMac.toInt())
            } else {
                wordDoc.copyOfRange(minOf(512, wordDoc.size), wordDoc.size)
            }
            extractedText = if (nFib >= 0x00C1 && rawSlice.size >= 2 && rawSlice[1].toInt() == 0) {
                String(rawSlice, StandardCharsets.UTF_16LE)
            } else {
                val gbCs = runCatching { Charset.forName("GB18030") }.getOrDefault(StandardCharsets.UTF_8)
                String(rawSlice, gbCs)
            }
        }
        return wordRawTextToDocResult(extractedText.orEmpty(), fmt = "doc")
    }

    private fun parseHtmlDoc(rawBytes: ByteArray): ParsedOfficeDocument {
        var htmlStr = decodeTextAuto(rawBytes)
        Regex("<" + """body[^>]*>([\s\S]*?)</""" + "body>", RegexOption.IGNORE_CASE).find(htmlStr)?.let {
            htmlStr = it.groupValues[1]
        }
        htmlStr = htmlStr.replace(Regex("<(" + "script" + """|style|head|xml)[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE), "")
        htmlStr = htmlStr.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        htmlStr = htmlStr.replace(Regex("""</(p|div|h1|h2|h3|h4|li|tr)>""", RegexOption.IGNORE_CASE), "\r")
        htmlStr = htmlStr.replace(Regex("""</(td|th)>""", RegexOption.IGNORE_CASE), "\t")
        htmlStr = htmlStr.replace(Regex("""<[^>]+>"""), "")
        htmlStr = htmlStr
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
        return wordRawTextToDocResult(htmlStr, fmt = "doc")
    }

    private fun parseDocLegacy(rawBytes: ByteArray): ParsedOfficeDocument {
        if (rawBytes.isEmpty()) {
            return ParsedOfficeDocument(docKind = "doc", format = "doc", editable = true)
        }
        if (rawBytes.size >= 4 &&
            rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte() &&
            rawBytes[2] == 0x03.toByte() && rawBytes[3] == 0x04.toByte()
        ) {
            return parseDocx(rawBytes)
        }
        if (rawBytes.size >= 8 && (0 until 8).all { rawBytes[it] == OLE2_MAGIC[it] }) {
            return parseMsDocOle2(rawBytes)
        }
        var sOff = 0
        while (sOff < rawBytes.size && (rawBytes[sOff].toInt() and 0xFF) <= 0x20) sOff++
        val headAscii = String(rawBytes, sOff, minOf(rawBytes.size - sOff, 2048), StandardCharsets.ISO_8859_1)
        val headLow = headAscii.lowercase()
        if (headLow.startsWith("{\\rtf")) {
            return parseRtf(rawBytes)
        }
        if (headAscii.startsWith("<" + "?xml") || ("<" + "w:worddocument") in headLow || ("<" + "pkg:package") in headLow) {
            val trimmed = rawBytes.copyOfRange(sOff, rawBytes.size)
            val dom = parseXmlSafe(trimmed)
            return parseWordXmlRoot(dom.documentElement, fmt = "doc")
        }
        if (("<" + "html") in headLow || ("<" + "!doctype html") in headLow || headLow.startsWith("mime-version:")) {
            return parseHtmlDoc(rawBytes)
        }
        val txt = decodeTextAuto(rawBytes).replace("\r\n", "\n").replace('\r', '\n')
        val blks = txt.split('\n').map { OfficeDocBlock(type = "p", text = it) }
        return ParsedOfficeDocument(docKind = "doc", format = "doc", editable = true, blocks = blks, editableText = txt)
    }

    fun buildDocxBytes(editableText: String): ByteArray {
        val lines = editableText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val bodyParts = ArrayList<String>()
        var idx = 0

        fun pXml(text: String, style: String = ""): String {
            val ppr = if (style.isNotEmpty()) """<w:pPr><w:pStyle w:val="$style"/></w:pPr>""" else ""
            return if (text.isEmpty()) "<w:p>$ppr</w:p>"
            else """<w:p>$ppr<w:r><w:t xml:space="preserve">${xmlEscape(text)}</w:t></w:r></w:p>"""
        }

        while (idx < lines.size) {
            val line = lines[idx]
            val stripped = line.trim()
            if ('|' in stripped && idx + 1 < lines.size && isGfmTableSeparator(lines[idx + 1])) {
                val tblRows = ArrayList<List<String>>()
                tblRows.add(parseGfmTableCells(stripped) ?: listOf(stripped))
                idx += 2
                while (idx < lines.size && '|' in lines[idx]) {
                    val cells = parseGfmTableCells(lines[idx]) ?: break
                    tblRows.add(cells)
                    idx++
                }
                val colN = tblRows.maxOf { it.size }.coerceAtLeast(1)
                val trXml = tblRows.mapIndexed { rIdx, r ->
                    val padded = r + List((colN - r.size).coerceAtLeast(0)) { "" }
                    val rpr = if (rIdx == 0) "<w:rPr><w:b/></w:rPr>" else ""
                    val tcs = padded.take(colN).joinToString("") { cell ->
                        """<w:tc><w:tcPr><w:tcW w:w="2400" w:type="dxa"/></w:tcPr><w:p><w:r>$rpr<w:t xml:space="preserve">${xmlEscape(cell)}</w:t></w:r></w:p></w:tc>"""
                    }
                    "<w:tr>$tcs</w:tr>"
                }.joinToString("")
                bodyParts.add(
                    """<w:tbl><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="4" w:space="0" w:color="BFBFBF"/><w:left w:val="single" w:sz="4" w:space="0" w:color="BFBFBF"/><w:bottom w:val="single" w:sz="4" w:space="0" w:color="BFBFBF"/><w:right w:val="single" w:sz="4" w:space="0" w:color="BFBFBF"/><w:insideH w:val="single" w:sz="4" w:space="0" w:color="D9D9D9"/><w:insideV w:val="single" w:sz="4" w:space="0" w:color="D9D9D9"/></w:tblBorders></w:tblPr>$trXml</w:tbl>"""
                )
                continue
            }
            when {
                stripped.startsWith("### ") -> bodyParts.add(pXml(stripped.drop(4).trim(), "Heading3"))
                stripped.startsWith("## ") -> bodyParts.add(pXml(stripped.drop(3).trim(), "Heading2"))
                stripped.startsWith("# ") -> bodyParts.add(pXml(stripped.drop(2).trim(), "Heading1"))
                else -> bodyParts.add(pXml(line))
            }
            idx++
        }
        if (bodyParts.isEmpty()) bodyParts.add("<w:p/>")

        val files = linkedMapOf(
            "[Content_Types].xml" to """$XML_DECL<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="$DOCX_MIME.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""",
            "_rels/.rels" to """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/officeDocument" Target="word/document.xml"/></Relationships>""",
            "word/_rels/document.xml.rels" to """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/styles" Target="styles.xml"/></Relationships>""",
            "word/styles.xml" to """$XML_DECL<w:styles xmlns:w="$W_NS"><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="36"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="28"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style></w:styles>""",
            "word/document.xml" to """$XML_DECL<w:document xmlns:w="$W_NS"><w:body>${bodyParts.joinToString("")}<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>""",
        )
        return zipStringEntries(files)
    }

    // ---- XLSX & CSV ----

    private fun parseXlsx(rawBytes: ByteArray): ParsedOfficeDocument {
        val zip = unzipEntries(rawBytes)
        val sharedStrings = ArrayList<String>()
        zip["xl/sharedStrings.xml"]?.let { ssBytes ->
            val ssDom = parseXmlSafe(ssBytes)
            for (si in descendantsByLocal(ssDom.documentElement, "si")) {
                val txt = descendantsByLocal(si, "t").joinToString("") { it.textContent.orEmpty() }
                sharedStrings.add(txt)
            }
        }

        val relsMap = HashMap<String, String>()
        zip["xl/_rels/workbook.xml.rels"]?.let { relBytes ->
            val relDom = parseXmlSafe(relBytes)
            for (rel in childElements(relDom.documentElement)) {
                val id = attrByLocal(rel, "Id")
                var tgt = attrByLocal(rel, "Target").removePrefix("/")
                if (id.isNotEmpty() && tgt.isNotEmpty()) {
                    if (!tgt.startsWith("xl/")) tgt = "xl/${tgt.removePrefix("./")}"
                    relsMap[id] = tgt
                }
            }
        }

        val specs = ArrayList<Pair<String, String>>()
        zip["xl/workbook.xml"]?.let { wbBytes ->
            val wbDom = parseXmlSafe(wbBytes)
            for ((i, sh) in descendantsByLocal(wbDom.documentElement, "sheet").withIndex()) {
                val name = attrByLocal(sh, "name").ifEmpty { "Sheet${i + 1}" }
                val rid = attrByLocal(sh, "id")
                val path = relsMap[rid] ?: "xl/worksheets/sheet${i + 1}.xml"
                specs.add(name to path)
            }
        }
        if (specs.isEmpty()) {
            val wsKeys = zip.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }.sorted()
            wsKeys.forEachIndexed { idx, k -> specs.add("Sheet${idx + 1}" to k) }
        }

        val sheets = ArrayList<OfficeSheetData>()
        var truncated = false
        for ((sName, sPath) in specs) {
            val wsBytes = zip[sPath] ?: continue
            val wsDom = parseXmlSafe(wsBytes)
            val grid = HashMap<Pair<Int, Int>, String>()
            var maxR = -1
            var maxC = -1
            for ((rFallback, rowEl) in descendantsByLocal(wsDom.documentElement, "row").withIndex()) {
                val rAttr = attrByLocal(rowEl, "r").toIntOrNull()
                var rIdx = if (rAttr != null && rAttr >= 1) rAttr - 1 else rFallback
                var cCursor = 0
                for (cEl in childElements(rowEl).filter { localNameOf(it) == "c" }) {
                    val ref = attrByLocal(cEl, "r")
                    val m = CELL_REF_RE.matchEntire(ref)
                    val cIdx = if (m != null) {
                        rIdx = (m.groupValues[2].toIntOrNull() ?: (rIdx + 1)) - 1
                        val ci = colLettersToIndex(m.groupValues[1])
                        cCursor = ci + 1
                        ci
                    } else {
                        cCursor++
                    }
                    if (rIdx < 0 || cIdx < 0) continue
                    val ctype = attrByLocal(cEl, "t")
                    val cellVal = if (ctype == "inlineStr") {
                        descendantsByLocal(cEl, "t").joinToString("") { it.textContent.orEmpty() }
                    } else {
                        val rawV = childElements(cEl).firstOrNull { localNameOf(it) == "v" }?.textContent.orEmpty()
                        when (ctype) {
                            "s" -> rawV.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: rawV
                            "b" -> if (rawV == "1") "TRUE" else "FALSE"
                            else -> rawV
                        }
                    }
                    if (rIdx >= MAX_SHEET_ROWS || cIdx >= MAX_SHEET_COLS) {
                        if (cellVal.isNotEmpty()) {
                            truncated = true
                            if (rIdx >= MAX_SHEET_ROWS) maxR = MAX_SHEET_ROWS - 1
                            if (cIdx >= MAX_SHEET_COLS) maxC = MAX_SHEET_COLS - 1
                        }
                        continue
                    }
                    if (cellVal.isNotEmpty() || (rIdx <= 60 && cIdx <= 20)) {
                        grid[rIdx to cIdx] = cellVal
                        if (cellVal.isNotEmpty()) {
                            if (rIdx > maxR) maxR = rIdx
                            if (cIdx > maxC) maxC = cIdx
                        }
                    }
                }
            }
            val rowCount = (maxR + 1).coerceIn(1, MAX_SHEET_ROWS)
            val colCount = (maxC + 1).coerceIn(1, MAX_SHEET_COLS)
            val rows2d = (0 until rowCount).map { r ->
                (0 until colCount).map { c -> grid[r to c].orEmpty() }
            }
            sheets.add(OfficeSheetData(name = sName, rows = rows2d))
        }
        if (sheets.isEmpty()) sheets.add(OfficeSheetData("Sheet1", listOf(listOf(""))))
        return ParsedOfficeDocument(docKind = "sheet", format = "xlsx", editable = !truncated, sheets = sheets)
    }

    private fun parseDelimited(rawBytes: ByteArray, delimiter: Char, sheetName: String): ParsedOfficeDocument {
        val text = decodeTextAuto(rawBytes).replace("\r\n", "\n").replace('\r', '\n')
        val rows = ArrayList<List<String>>()
        val curRow = ArrayList<String>()
        val curCell = StringBuilder()
        var inQuotes = false
        var truncated = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        curCell.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    curCell.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        if (curRow.size < MAX_SHEET_COLS) {
                            curRow.add(curCell.toString())
                        } else {
                            truncated = true
                        }
                        curCell.setLength(0)
                    }
                    '\n' -> {
                        if (curRow.size < MAX_SHEET_COLS) {
                            curRow.add(curCell.toString())
                        } else {
                            truncated = true
                        }
                        curCell.setLength(0)
                        if (rows.size < MAX_SHEET_ROWS) {
                            rows.add(curRow.toList())
                        } else {
                            truncated = true
                        }
                        curRow.clear()
                        if (rows.size >= MAX_SHEET_ROWS && i + 1 < text.length) {
                            truncated = true
                            break
                        }
                    }
                    else -> curCell.append(ch)
                }
            }
            i++
        }
        if (curCell.isNotEmpty() || curRow.isNotEmpty()) {
            if (curRow.size < MAX_SHEET_COLS) {
                curRow.add(curCell.toString())
            } else {
                truncated = true
            }
            if (rows.size < MAX_SHEET_ROWS) {
                rows.add(curRow.toList())
            } else {
                truncated = true
            }
        }
        if (rows.isEmpty()) rows.add(listOf(""))
        val colN = rows.maxOf { it.size }.coerceIn(1, MAX_SHEET_COLS)
        val normRows = rows.map { r -> r.take(colN) + List((colN - r.size).coerceAtLeast(0)) { "" } }
        return ParsedOfficeDocument(
            docKind = "sheet",
            format = if (delimiter == '\t') "tsv" else "csv",
            editable = !truncated,
            sheets = listOf(OfficeSheetData(sheetName.ifEmpty { "Sheet1" }, normRows)),
        )
    }

    private fun buildDelimitedBytes(sheets: List<OfficeSheetData>, delimiter: Char): ByteArray {
        val rows = sheets.firstOrNull()?.rows ?: listOf(listOf(""))
        val sb = StringBuilder()
        for (row in rows) {
            row.forEachIndexed { idx, cell ->
                if (idx > 0) sb.append(delimiter)
                val needsQuote = cell.contains(delimiter) || cell.contains('"') || cell.contains('\n')
                if (needsQuote) {
                    sb.append('"').append(cell.replace("\"", "\"\"")).append('"')
                } else {
                    sb.append(cell)
                }
            }
            sb.append('\n')
        }
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun buildXlsxBytes(sheets: List<OfficeSheetData>): ByteArray {
        val cleanSheets = sheets.ifEmpty { listOf(OfficeSheetData("Sheet1", listOf(listOf("", ""), listOf("", "")))) }
        val overrides = ArrayList<String>()
        val wbSheets = ArrayList<String>()
        val wbRels = ArrayList<String>()
        val files = LinkedHashMap<String, String>()
        val usedNames = HashSet<String>()

        cleanSheets.forEachIndexed { idx0, sh ->
            val idx = idx0 + 1
            val rawName = sh.name.replace(Regex("[:\\\\/?*\\[\\]]"), "_").trim().take(31).ifEmpty { "Sheet$idx" }
            var safeName = rawName
            var suf = 2
            while (!usedNames.add(safeName.lowercase())) {
                safeName = "${rawName.take(27)}_$suf"
                suf++
            }
            val rid = "rId$idx"
            wbSheets.add("""<sheet name="${xmlEscape(safeName)}" sheetId="$idx" r:id="$rid"/>""")
            wbRels.add("""<Relationship Id="$rid" Type="$REL_DOC_NS/worksheet" Target="worksheets/sheet$idx.xml"/>""")
            overrides.add("""<Override PartName="/xl/worksheets/sheet$idx.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")

            val rowXml = sh.rows.mapIndexedNotNull { rIdx0, row ->
                val rNum = rIdx0 + 1
                val cellsXml = row.mapIndexedNotNull { cIdx0, cell ->
                    if (cell.isEmpty()) null
                    else {
                        val ref = "${colIndexToLetters(cIdx0)}$rNum"
                        if (NUM_RE.matches(cell)) """<c r="$ref"><v>$cell</v></c>"""
                        else """<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${xmlEscape(cell)}</t></is></c>"""
                    }
                }.joinToString("")
                if (cellsXml.isEmpty()) null else """<row r="$rNum">$cellsXml</row>"""
            }.joinToString("")

            files["xl/worksheets/sheet$idx.xml"] = """$XML_DECL<worksheet xmlns="$XL_NS"><sheetData>$rowXml</sheetData></worksheet>"""
        }

        val styleRid = "rId${cleanSheets.size + 1}"
        wbRels.add("""<Relationship Id="$styleRid" Type="$REL_DOC_NS/styles" Target="styles.xml"/>""")
        overrides.add("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")

        val allFiles = LinkedHashMap<String, String>()
        allFiles["[Content_Types].xml"] = """$XML_DECL<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="$XLSX_MIME.main+xml"/>${overrides.joinToString("")}</Types>"""
        allFiles["_rels/.rels"] = """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/officeDocument" Target="xl/workbook.xml"/></Relationships>"""
        allFiles["xl/workbook.xml"] = """$XML_DECL<workbook xmlns="$XL_NS" xmlns:r="$REL_DOC_NS"><sheets>${wbSheets.joinToString("")}</sheets></workbook>"""
        allFiles["xl/_rels/workbook.xml.rels"] = """$XML_DECL<Relationships xmlns="$REL_PKG_NS">${wbRels.joinToString("")}</Relationships>"""
        allFiles["xl/styles.xml"] = """$XML_DECL<styleSheet xmlns="$XL_NS"><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs></styleSheet>"""
        allFiles.putAll(files)
        return zipStringEntries(allFiles)
    }

    // ---- PPTX ----

    private fun parsePptx(rawBytes: ByteArray): ParsedOfficeDocument {
        val zip = unzipEntries(rawBytes)
        val relsMap = HashMap<String, String>()
        zip["ppt/_rels/presentation.xml.rels"]?.let { relBytes ->
            val relDom = parseXmlSafe(relBytes)
            for (rel in childElements(relDom.documentElement)) {
                val id = attrByLocal(rel, "Id")
                var tgt = attrByLocal(rel, "Target").removePrefix("/")
                if (id.isNotEmpty() && tgt.isNotEmpty()) {
                    if (!tgt.startsWith("ppt/")) tgt = "ppt/${tgt.removePrefix("./")}"
                    relsMap[id] = tgt
                }
            }
        }

        val slidePaths = ArrayList<String>()
        zip["ppt/presentation.xml"]?.let { pBytes ->
            val pDom = parseXmlSafe(pBytes)
            for (sldId in descendantsByLocal(pDom.documentElement, "sldId")) {
                val rid = attrByLocal(sldId, "id")
                relsMap[rid]?.let { slidePaths.add(it) }
            }
        }
        if (slidePaths.isEmpty()) {
            val sKeys = zip.keys.filter { Regex("^ppt/slides/slide\\d+\\.xml$").matches(it) }
                .sortedBy { Regex("slide(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 9999 }
            slidePaths.addAll(sKeys)
        }

        val slides = ArrayList<OfficeSlideData>()
        for (sp in slidePaths) {
            val sBytes = zip[sp] ?: continue
            val sDom = parseXmlSafe(sBytes)
            var titleText = ""
            val bodyParas = ArrayList<String>()
            for (spEl in descendantsByLocal(sDom.documentElement, "sp")) {
                val ph = descendantsByLocal(spEl, "ph").firstOrNull()
                val phType = ph?.let { attrByLocal(it, "type").lowercase() }.orEmpty()
                val isTitle = phType == "title" || phType == "ctrtitle"
                val lines = descendantsByLocal(spEl, "p").mapNotNull { ap ->
                    descendantsByLocal(ap, "t").joinToString("") { it.textContent.orEmpty() }.trim().takeIf { it.isNotEmpty() }
                }
                if (lines.isEmpty()) continue
                if (isTitle && titleText.isEmpty()) {
                    titleText = lines.joinToString(" ")
                } else {
                    bodyParas.addAll(lines)
                }
            }
            if (titleText.isEmpty() && bodyParas.isNotEmpty()) {
                titleText = bodyParas.removeAt(0)
            }
            slides.add(OfficeSlideData(title = titleText, body = bodyParas.joinToString("\n")))
        }
        if (slides.isEmpty()) slides.add(OfficeSlideData("", ""))
        return ParsedOfficeDocument(docKind = "ppt", format = "pptx", editable = true, slides = slides)
    }

    fun buildPptxBytes(slides: List<OfficeSlideData>): ByteArray {
        val cleanSlides = slides.ifEmpty { listOf(OfficeSlideData("演示标题", "")) }
        val overrides = mutableListOf(
            """<Override PartName="/ppt/presentation.xml" ContentType="$PPTX_MIME.main+xml"/>""",
            """<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""",
            """<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""",
            """<Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""",
        )
        val presRels = mutableListOf(
            """<Relationship Id="rId1" Type="$REL_DOC_NS/slideMaster" Target="slideMasters/slideMaster1.xml"/>""",
            """<Relationship Id="rId2" Type="$REL_DOC_NS/theme" Target="theme/theme1.xml"/>""",
        )
        val sldIds = ArrayList<String>()
        val slideFiles = LinkedHashMap<String, String>()
        val slideRelXml = """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>"""

        cleanSlides.forEachIndexed { idx0, sld ->
            val idx = idx0 + 1
            val rid = "rId${idx + 2}"
            sldIds.add("""<p:sldId id="${255 + idx}" r:id="$rid"/>""")
            presRels.add("""<Relationship Id="$rid" Type="$REL_DOC_NS/slide" Target="slides/slide$idx.xml"/>""")
            overrides.add("""<Override PartName="/ppt/slides/slide$idx.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")

            val bodyLines = sld.body.replace("\r\n", "\n").split('\n').ifEmpty { listOf("") }
            val bodyPs = bodyLines.joinToString("") { ln ->
                """<a:p><a:r><a:rPr lang="zh-CN" sz="2000" dirty="0"/><a:t>${xmlEscape(ln)}</a:t></a:r></a:p>"""
            }
            slideFiles["ppt/slides/slide$idx.xml"] = """$XML_DECL<p:sld xmlns:a="$A_NS" xmlns:r="$REL_DOC_NS" xmlns:p="$P_NS"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr><p:sp><p:nvSpPr><p:cNvPr id="2" name="Title 1"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x="838200" y="548640"/><a:ext cx="10515600" cy="1143000"/></a:xfrm></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="zh-CN" sz="3200" b="1" dirty="0"/><a:t>${xmlEscape(sld.title)}</a:t></a:r></a:p></p:txBody></p:sp><p:sp><p:nvSpPr><p:cNvPr id="3" name="Content 2"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x="838200" y="1920240"/><a:ext cx="10515600" cy="4343400"/></a:xfrm></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/>$bodyPs</p:txBody></p:sp></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"""
            slideFiles["ppt/slides/_rels/slide$idx.xml.rels"] = slideRelXml
        }

        val allFiles = LinkedHashMap<String, String>()
        allFiles["[Content_Types].xml"] = """$XML_DECL<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>${overrides.joinToString("")}</Types>"""
        allFiles["_rels/.rels"] = """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/officeDocument" Target="ppt/presentation.xml"/></Relationships>"""
        allFiles["ppt/presentation.xml"] = """$XML_DECL<p:presentation xmlns:a="$A_NS" xmlns:r="$REL_DOC_NS" xmlns:p="$P_NS"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>${sldIds.joinToString("")}</p:sldIdLst><p:sldSz cx="12192000" cy="6858000" type="screen16x9"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>"""
        allFiles["ppt/_rels/presentation.xml.rels"] = """$XML_DECL<Relationships xmlns="$REL_PKG_NS">${presRels.joinToString("")}</Relationships>"""
        allFiles["ppt/slideMasters/slideMaster1.xml"] = """$XML_DECL<p:sldMaster xmlns:a="$A_NS" xmlns:r="$REL_DOC_NS" xmlns:p="$P_NS"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>"""
        allFiles["ppt/slideMasters/_rels/slideMaster1.xml.rels"] = """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="$REL_DOC_NS/theme" Target="../theme/theme1.xml"/></Relationships>"""
        allFiles["ppt/slideLayouts/slideLayout1.xml"] = """$XML_DECL<p:sldLayout xmlns:a="$A_NS" xmlns:r="$REL_DOC_NS" xmlns:p="$P_NS" type="titleAndObj" preserve="1"><p:cSld name="Title and Content"><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"""
        allFiles["ppt/slideLayouts/_rels/slideLayout1.xml.rels"] = """$XML_DECL<Relationships xmlns="$REL_PKG_NS"><Relationship Id="rId1" Type="$REL_DOC_NS/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>"""
        allFiles["ppt/theme/theme1.xml"] = """$XML_DECL<a:theme xmlns:a="$A_NS" name="RunNote"><a:themeElements><a:clrScheme name="RunNote"><a:dk1><a:srgbClr val="232B27"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="3D4B44"/></a:dk2><a:lt2><a:srgbClr val="F4F2EC"/></a:lt2><a:accent1><a:srgbClr val="4B8B78"/></a:accent1><a:accent2><a:srgbClr val="3B7DD8"/></a:accent2><a:accent3><a:srgbClr val="E08A2E"/></a:accent3><a:accent4><a:srgbClr val="D94B4B"/></a:accent4><a:accent5><a:srgbClr val="7B61FF"/></a:accent5><a:accent6><a:srgbClr val="2A9D8F"/></a:accent6><a:hlink><a:srgbClr val="3B7DD8"/></a:hlink><a:folHlink><a:srgbClr val="6C757D"/></a:folHlink></a:clrScheme><a:fontScheme name="RunNote"><a:majorFont><a:latin typeface="Calibri"/><a:ea typeface="PingFang SC"/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/><a:ea typeface="PingFang SC"/><a:cs typeface=""/></a:minorFont></a:fontScheme><a:fmtScheme name="RunNote"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
        allFiles.putAll(slideFiles)
        return zipStringEntries(allFiles)
    }

    private fun zipStringEntries(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // ---- PDF Page Count & Ink Annotation Metadata ----

    private val PDF_LEAF_PAGE_RE = Regex("""/Type\s*/Page(?![A-Za-z0-9_])""")
    private val PDF_PAGES_COUNT_RE_1 = Regex("""/Type\s*/Pages(?![A-Za-z0-9_])[^>]{0,320}?/Count\s+(\d+)""")
    private val PDF_PAGES_COUNT_RE_2 = Regex("""/Count\s+(\d+)[^>]{0,320}?/Type\s*/Pages(?![A-Za-z0-9_])""")

    fun isPdfHeader(rawBytes: ByteArray): Boolean {
        if (rawBytes.size < 5) return false
        val probeLen = minOf(rawBytes.size, 1024)
        val head = String(rawBytes, 0, probeLen, StandardCharsets.ISO_8859_1)
        return "%PDF-" in head || head.startsWith("%PDF")
    }

    /**
     * Pure-JVM PDF page count inspector scanning `%PDF` header, `/Type /Page` leaf dictionaries,
     * and `/Type /Pages /Count N` tree nodes. Safe in JVM unit tests without Android framework.
     */
    fun inspectPdfPageCountJvm(rawBytes: ByteArray): Int {
        if (!isPdfHeader(rawBytes)) return 0
        val ascii = String(rawBytes, StandardCharsets.ISO_8859_1)
        val strippedComments = ascii.lineSequence()
            .filterNot { line ->
                val trimmed = line.trimStart()
                trimmed.startsWith("%") && !trimmed.startsWith("%PDF")
            }
            .joinToString("\n")
        val leafCount = PDF_LEAF_PAGE_RE.findAll(strippedComments).count()
        if (leafCount > 0) return leafCount
        val treeCount1 = PDF_PAGES_COUNT_RE_1.findAll(strippedComments)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull() ?: 0
        val treeCount2 = PDF_PAGES_COUNT_RE_2.findAll(strippedComments)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull() ?: 0
        val treeMax = maxOf(treeCount1, treeCount2)
        return if (treeMax > 0) treeMax else 1
    }

    /**
     * Inspects `.pdf` page count safely via Android [PdfRenderer] when running on device,
     * with automatic fallback to [inspectPdfPageCountJvm] on JVM tests or compressed streams.
     */
    fun inspectPdfPageCount(rawBytes: ByteArray): Int {
        if (!isPdfHeader(rawBytes)) return 0
        val androidCount = runCatching {
            val tmpDirPath = System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() } ?: return@runCatching 0
            val tmpFile = File(tmpDirPath, "rn_pdf_probe_${UUID.randomUUID()}.pdf")
            try {
                FileOutputStream(tmpFile).use { it.write(rawBytes) }
                val pfd = ParcelFileDescriptor.open(tmpFile, ParcelFileDescriptor.MODE_READ_ONLY) ?: return@runCatching 0
                pfd.use { desc ->
                    PdfRenderer(desc).use { renderer ->
                        renderer.pageCount
                    }
                }
            } finally {
                runCatching { tmpFile.delete() }
            }
        }.getOrDefault(0)
        return if (androidCount > 0) androidCount else inspectPdfPageCountJvm(rawBytes)
    }

    fun encodePdfAnnotationsJson(pages: Map<Int, List<PdfInkStroke>>): String {
        val cleaned = LinkedHashMap<String, List<PdfInkStroke>>()
        for (pageIdx in pages.keys.sorted()) {
            if (pageIdx < 0) continue
            val validStrokes = pages[pageIdx].orEmpty().mapNotNull { stroke ->
                val validPts = stroke.points.filter { it.x.isFinite() && it.y.isFinite() }.map {
                    PdfNormalizedPoint(
                        x = it.x.coerceIn(0f, 1f),
                        y = it.y.coerceIn(0f, 1f),
                    )
                }
                if (validPts.isEmpty()) {
                    null
                } else {
                    val normTool = if (stroke.tool == "highlighter") "highlighter" else "pen"
                    PdfInkStroke(
                        tool = normTool,
                        colorHex = stroke.colorHex.ifBlank { "#D94B4B" },
                        widthRatio = stroke.widthRatio.takeIf { it.isFinite() }?.coerceIn(0.0005f, 0.08f)
                            ?: if (normTool == "highlighter") 0.018f else 0.0038f,
                        alpha = stroke.alpha.takeIf { it.isFinite() }?.coerceIn(0.05f, 1f)
                            ?: if (normTool == "highlighter") 0.36f else 0.96f,
                        points = validPts,
                    )
                }
            }
            if (validStrokes.isNotEmpty()) {
                cleaned[pageIdx.toString()] = validStrokes
            }
        }
        if (cleaned.isEmpty()) return ""
        return RunNoteJson.encodeToString(PdfAnnotationsPayload(version = 1, pages = cleaned))
    }

    fun decodePdfAnnotationsJson(rawJson: String): Map<Int, List<PdfInkStroke>> {
        if (rawJson.isBlank()) return emptyMap()
        val payload = runCatching {
            RunNoteJson.decodeFromString<PdfAnnotationsPayload>(rawJson)
        }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<Int, List<PdfInkStroke>>()
        val parsedEntries = payload.pages.mapNotNull { (k, list) ->
            val pIdx = k.trim().toIntOrNull()
            if (pIdx == null || pIdx < 0) null else pIdx to list
        }.sortedBy { it.first }
        for ((pIdx, strokes) in parsedEntries) {
            val cleanList = strokes.mapNotNull { stroke ->
                val pts = stroke.points.filter { it.x.isFinite() && it.y.isFinite() }.map {
                    PdfNormalizedPoint(
                        x = it.x.coerceIn(0f, 1f),
                        y = it.y.coerceIn(0f, 1f),
                    )
                }
                if (pts.isEmpty()) {
                    null
                } else {
                    val normTool = if (stroke.tool == "highlighter") "highlighter" else "pen"
                    PdfInkStroke(
                        tool = normTool,
                        colorHex = stroke.colorHex.ifBlank { "#D94B4B" },
                        widthRatio = stroke.widthRatio.takeIf { it.isFinite() }?.coerceIn(0.0005f, 0.08f)
                            ?: if (normTool == "highlighter") 0.018f else 0.0038f,
                        alpha = stroke.alpha.takeIf { it.isFinite() }?.coerceIn(0.05f, 1f)
                            ?: if (normTool == "highlighter") 0.36f else 0.96f,
                        points = pts,
                    )
                }
            }
            if (cleanList.isNotEmpty()) {
                out[pIdx] = cleanList
            }
        }
        return out
    }

    // ---- Unified Dispatchers ----

    fun parseBytes(rawBytes: ByteArray, fileName: String, mime: String): ParsedOfficeDocument {
        if (rawBytes.size > MAX_OFFICE_RAW_BYTES) throw IllegalArgumentException("文档体积超出上限")
        val (normMime, ext) = normalizeMimeAndExt(fileName, mime)
        val isPdfBytes = isPdfHeader(rawBytes)
        val kind = if (isPdfBytes) "pdf" else classifyDocKind(fileName, normMime)
        val base = when {
            kind == "pdf" -> {
                val pages = inspectPdfPageCount(rawBytes).coerceAtLeast(1)
                ParsedOfficeDocument(
                    docKind = "pdf",
                    docType = "pdf",
                    format = "pdf",
                    editable = false,
                    pageCount = pages,
                )
            }
            ext == ".docx" -> parseDocx(rawBytes)
            ext == ".doc" -> parseDocLegacy(rawBytes)
            ext == ".rtf" -> parseRtf(rawBytes)
            ext == ".xlsx" -> parseXlsx(rawBytes)
            ext == ".csv" -> parseDelimited(rawBytes, ',', fileName.substringBeforeLast('.').ifEmpty { "Sheet1" })
            ext == ".tsv" -> parseDelimited(rawBytes, '\t', fileName.substringBeforeLast('.').ifEmpty { "Sheet1" })
            ext == ".pptx" -> parsePptx(rawBytes)
            ext == ".txt" || ext == ".md" -> {
                val txt = decodeTextAuto(rawBytes).replace("\r\n", "\n").replace('\r', '\n')
                val blks = txt.split('\n').map { OfficeDocBlock(type = "p", text = it) }
                ParsedOfficeDocument(docKind = "doc", format = ext.removePrefix("."), editable = true, blocks = blks, editableText = txt)
            }
            else -> ParsedOfficeDocument(docKind = kind, format = ext.removePrefix(".").ifEmpty { "bin" }, editable = false, externalOnly = true)
        }
        val effectiveMime = if (kind == "pdf") PDF_MIME else normMime
        val effectiveExt = if (kind == "pdf") ".pdf" else ext
        return base.copy(
            docType = base.docKind,
            fileName = fileName.ifEmpty { "文档$effectiveExt" },
            mime = effectiveMime,
            sizeBytes = rawBytes.size.toLong(),
        )
    }

    fun buildEditedBytes(
        docKind: String,
        fileName: String,
        mime: String,
        editableText: String = "",
        sheets: List<OfficeSheetData> = emptyList(),
        slides: List<OfficeSlideData> = emptyList(),
    ): Triple<ByteArray, String, String> {
        val (normMime, ext) = normalizeMimeAndExt(fileName, mime)
        if (ext == ".txt" || ext == ".md") {
            return Triple(editableText.toByteArray(StandardCharsets.UTF_8), normMime, fileName.ifEmpty { "文档$ext" })
        }
        if (ext == ".csv") {
            return Triple(buildDelimitedBytes(sheets, ','), "text/csv", fileName.ifEmpty { "表格.csv" })
        }
        if (ext == ".tsv") {
            return Triple(buildDelimitedBytes(sheets, '\t'), "text/tab-separated-values", fileName.ifEmpty { "表格.tsv" })
        }
        if (docKind == "sheet" || ext == ".xlsx") {
            val outName = if (fileName.lowercase().endsWith(".xlsx")) fileName else "${fileName.substringBeforeLast('.').ifEmpty { "未命名表格" }}.xlsx"
            return Triple(buildXlsxBytes(sheets), XLSX_MIME, outName)
        }
        if (docKind == "ppt" || ext == ".pptx") {
            val outName = if (fileName.lowercase().endsWith(".pptx")) fileName else "${fileName.substringBeforeLast('.').ifEmpty { "未命名演示" }}.pptx"
            return Triple(buildPptxBytes(slides), PPTX_MIME, outName)
        }
        val outName = if (fileName.lowercase().endsWith(".docx")) fileName else "${fileName.substringBeforeLast('.').ifEmpty { "未命名文档" }}.docx"
        return Triple(buildDocxBytes(editableText), DOCX_MIME, outName)
    }

    fun createBlank(kind: String): Triple<ByteArray, String, String> = when (kind.lowercase()) {
        "sheet" -> Triple(
            buildXlsxBytes(listOf(OfficeSheetData("Sheet1", listOf(listOf("列 1", "列 2", "列 3"), listOf("", "", ""), listOf("", "", ""))))),
            "未命名表格.xlsx",
            XLSX_MIME,
        )
        "ppt" -> Triple(
            buildPptxBytes(listOf(OfficeSlideData("演示标题", "要点一\n要点二"))),
            "未命名演示.pptx",
            PPTX_MIME,
        )
        else -> Triple(
            buildDocxBytes("# 文档标题\n\n在此输入正文内容"),
            "未命名文档.docx",
            DOCX_MIME,
        )
    }
}
