package com.yellowdking.runnote.core.search

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.parseTextDocAttachments
import com.yellowdking.runnote.data.parseTextVideoAttachments
import com.yellowdking.runnote.data.parseTextVoiceClips
import com.yellowdking.runnote.data.parseVoiceNoteContent
import com.yellowdking.runnote.data.sanitizeTextNoteContent
import com.yellowdking.runnote.data.stripHtml
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.zip.Inflater
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.ln
import kotlin.math.sqrt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class DocTextCacheEnvelope(
    val version: Int = 1,
    val entries: Map<String, String> = emptyMap(),
)

/**
 * Zero-plaintext local full-text search engine for RunNote.
 *
 * Security invariants:
 * - NEVER opens or creates any on-disk `.db` / `.sqlite` file (`SQLiteDatabase.create(null)` is strictly `:memory:`).
 * - Maintains both an Android in-memory SQLite FTS5/FTS4 virtual table (when native SQLite is active)
 *   and a mirrored Kotlin inverted token/bigram index so both Android devices and JVM unit tests
 *   execute ranked CJK + Latin searches in `<2ms` with identical scoring.
 * - `closeAndClear()` wipes all in-memory tables and inverted postings immediately on vault lock.
 */
class FtsSearchEngine {

    data class QueryToken(
        val text: String,
        val allowPrefix: Boolean,
    )

    private data class IndexedNoteDoc(
        val summary: NoteSummary,
        val isLockedEffective: Boolean,
        val title: String,
        val tagsText: String,
        val bodyText: String,
        val ocrText: String,
        val attachmentText: String,
        val voiceText: String,
        val visualText: String,
        val titleTokens: Set<String>,
        val tagsTokens: Set<String>,
        val bodyTokens: Set<String>,
        val ocrTokens: Set<String>,
        val attachmentTokens: Set<String>,
        val voiceTokens: Set<String>,
        val visualTokens: Set<String>,
        val allTokens: Set<String>,
    )

    private val rwLock = ReentrantReadWriteLock()
    private val docs = LinkedHashMap<String, IndexedNoteDoc>()
    private val invertedIndex = HashMap<String, MutableSet<String>>()

    private var sqliteDb: SQLiteDatabase? = null
    private var sqliteFtsVersion: Int = 0
    private var sqliteProbedUnavailable: Boolean = false

    companion object {
        const val SCOPE_ALL = "all"
        const val SCOPE_TEXT = "text"
        const val SCOPE_VOICE = "voice"
        const val SCOPE_ATTACHMENT = "attachment"
        const val SCOPE_OCR = "ocr"
        const val SCOPE_IMAGE_SEMANTIC = "image_semantic"

        const val WEIGHT_TITLE = 10
        const val WEIGHT_TAGS = 5
        const val WEIGHT_ATTACHMENT = 3
        const val WEIGHT_VOICE = 3
        const val WEIGHT_BODY = 2
        const val WEIGHT_OCR = 2
        const val WEIGHT_VISUAL = 2

        private const val MAX_EXTRACTED_DOC_CHARS = 24_000
        private const val MAX_PDF_INFLATE_BYTES = 4 * 1024 * 1024
        private val WS_RE = Regex("\\s+")

        fun normalizeScope(raw: String?): String = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            SCOPE_TEXT -> SCOPE_TEXT
            SCOPE_VOICE -> SCOPE_VOICE
            SCOPE_ATTACHMENT -> SCOPE_ATTACHMENT
            SCOPE_OCR -> SCOPE_OCR
            SCOPE_IMAGE_SEMANTIC -> SCOPE_IMAGE_SEMANTIC
            else -> SCOPE_ALL
        }

        private fun isCjkCodePoint(cp: Int): Boolean =
            cp in 0x3040..0x30FF ||
                cp in 0x3400..0x9FFF ||
                cp in 0xAC00..0xD7AF ||
                cp in 0xF900..0xFAFF

        /**
         * Tokenizes text for FTS indexing:
         * - NFC normalizes and lowercases
         * - Extracts ASCII / Latin / Unicode alphanumeric words
         * - Extracts CJK unigrams AND adjacent CJK bigrams (`\u3040-\u30ff`, `\u3400-\u9fff`, `\uac00-\ud7af`)
         */
        fun tokenizeForFts(text: String): List<String> {
            if (text.isBlank()) return emptyList()
            val norm = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            val tokens = LinkedHashSet<String>()
            val wordBuf = StringBuilder()
            val cjkRun = ArrayList<String>()

            fun flushWord() {
                if (wordBuf.isNotEmpty()) {
                    tokens.add(wordBuf.toString())
                    wordBuf.setLength(0)
                }
            }

            fun flushCjk() {
                if (cjkRun.isEmpty()) return
                for (i in cjkRun.indices) {
                    tokens.add(cjkRun[i])
                    if (i + 1 < cjkRun.size) {
                        tokens.add(cjkRun[i] + cjkRun[i + 1])
                    }
                }
                cjkRun.clear()
            }

            var idx = 0
            val len = norm.length
            while (idx < len) {
                val cp = norm.codePointAt(idx)
                val charCount = Character.charCount(cp)
                when {
                    isCjkCodePoint(cp) -> {
                        flushWord()
                        cjkRun.add(String(Character.toChars(cp)))
                    }
                    Character.isLetterOrDigit(cp) -> {
                        flushCjk()
                        wordBuf.appendCodePoint(cp)
                    }
                    else -> {
                        flushWord()
                        flushCjk()
                    }
                }
                idx += charCount
            }
            flushWord()
            flushCjk()
            return tokens.toList()
        }

        /**
         * Tokenizes a user query into required search tokens:
         * - Single CJK char -> unigram
         * - 2+ contiguous CJK chars -> adjacent bigrams (requiring contiguous character order)
         * - Non-CJK alphanumeric words -> word token (allowing prefix match when length >= 2 and contains letters)
         */
        fun tokenizeQuery(query: String): List<QueryToken> {
            if (query.isBlank()) return emptyList()
            val norm = Normalizer.normalize(query, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            val out = LinkedHashMap<String, Boolean>()
            val wordBuf = StringBuilder()
            val cjkRun = ArrayList<String>()

            fun addToken(tok: String, allowPrefix: Boolean) {
                val prev = out[tok]
                out[tok] = (prev ?: false) || allowPrefix
            }

            fun flushWord() {
                if (wordBuf.isNotEmpty()) {
                    val w = wordBuf.toString()
                    val hasLetter = w.any { it.isLetter() }
                    addToken(w, allowPrefix = w.length >= 2 && hasLetter)
                    wordBuf.setLength(0)
                }
            }

            fun flushCjk() {
                if (cjkRun.isEmpty()) return
                if (cjkRun.size == 1) {
                    addToken(cjkRun[0], allowPrefix = false)
                } else {
                    for (i in 0 until cjkRun.size - 1) {
                        addToken(cjkRun[i] + cjkRun[i + 1], allowPrefix = false)
                    }
                }
                cjkRun.clear()
            }

            var idx = 0
            val len = norm.length
            while (idx < len) {
                val cp = norm.codePointAt(idx)
                val charCount = Character.charCount(cp)
                when {
                    isCjkCodePoint(cp) -> {
                        flushWord()
                        cjkRun.add(String(Character.toChars(cp)))
                    }
                    Character.isLetterOrDigit(cp) -> {
                        flushCjk()
                        wordBuf.appendCodePoint(cp)
                    }
                    else -> {
                        flushWord()
                        flushCjk()
                    }
                }
                idx += charCount
            }
            flushWord()
            flushCjk()
            return out.entries.map { (k, v) -> QueryToken(text = k, allowPrefix = v) }
        }

        /**
         * Extracts plain searchable text from an embedded document attachment's raw bytes
         * (`.docx`, `.doc`, `.rtf`, `.xlsx`, `.csv`, `.tsv`, `.pptx`, `.txt`, `.md`, `.pdf`).
         */
        fun extractDocumentBytesText(rawBytes: ByteArray, fileName: String, mime: String): String {
            if (rawBytes.isEmpty()) return ""
            val isPdf = OfficeCodec.isPdfHeader(rawBytes) ||
                fileName.endsWith(".pdf", ignoreCase = true) ||
                mime.equals(OfficeCodec.PDF_MIME, ignoreCase = true)
            if (isPdf) {
                return runCatching { extractPdfEmbeddedText(rawBytes) }.getOrDefault("")
            }
            val parsed = runCatching { OfficeCodec.parseBytes(rawBytes, fileName, mime) }.getOrNull()
                ?: return ""
            val rawText = when (parsed.docKind) {
                "doc" -> {
                    if (parsed.blocks.isNotEmpty()) {
                        parsed.blocks.mapNotNull { blk ->
                            if (blk.type == "table") {
                                blk.rows.flatten()
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" ")
                                    .takeIf { it.isNotEmpty() }
                            } else {
                                blk.text.trim().takeIf { it.isNotEmpty() }
                            }
                        }.joinToString("\n")
                    } else {
                        parsed.editableText
                    }
                }
                "sheet" -> {
                    parsed.sheets.joinToString("\n") { sheet ->
                        val cells = sheet.rows.flatten()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                        if (sheet.name.isNotBlank()) "${sheet.name} $cells".trim() else cells
                    }
                }
                "ppt" -> {
                    parsed.slides.joinToString("\n") { slide ->
                        listOf(slide.title.trim(), slide.body.trim())
                            .filter { it.isNotEmpty() }
                            .joinToString(" ")
                    }
                }
                else -> parsed.editableText
            }
            return rawText.replace(WS_RE, " ").trim().take(MAX_EXTRACTED_DOC_CHARS)
        }

        /**
         * Pure-JVM / zero-temp-file PDF text stream extractor supporting uncompressed and `/FlateDecode`
         * content streams (`BT ... ET`, `Tj`, `TJ`, `'`, `"`, literal `(...)` and UTF-16BE/UTF-8 `<hex>` strings).
         */
        internal fun extractPdfEmbeddedText(rawBytes: ByteArray): String {
            if (!OfficeCodec.isPdfHeader(rawBytes)) return ""
            val iso = String(rawBytes, StandardCharsets.ISO_8859_1)
            val chunks = ArrayList<String>()

            // Extract /Title, /Subject, /Keywords if present as literal/hex strings
            val metaRe = Regex("""/(?:Title|Subject|Keywords)\s*(\((?:\\.|[^\\)])*\)|<[0-9A-Fa-f\s]+>)""")
            for (m in metaRe.findAll(iso)) {
                val decoded = decodePdfStringToken(m.groupValues[1]).trim()
                if (decoded.isNotEmpty()) chunks.add(decoded)
            }

            var searchPos = 0
            while (searchPos < iso.length && chunks.sumOf { it.length } < MAX_EXTRACTED_DOC_CHARS) {
                val streamIdx = iso.indexOf("stream", searchPos)
                if (streamIdx < 0) break
                val beforeOk = streamIdx == 0 || !iso[streamIdx - 1].isLetterOrDigit()
                val afterIdx = streamIdx + 6
                if (!beforeOk || afterIdx >= iso.length || (iso[afterIdx] != '\r' && iso[afterIdx] != '\n')) {
                    searchPos = afterIdx
                    continue
                }
                val dataStart = if (iso[afterIdx] == '\r' && afterIdx + 1 < iso.length && iso[afterIdx + 1] == '\n') {
                    afterIdx + 2
                } else {
                    afterIdx + 1
                }
                val endStreamIdx = iso.indexOf("endstream", dataStart)
                if (endStreamIdx < 0) break
                searchPos = endStreamIdx + 9

                val dictStart = iso.lastIndexOf("<<", streamIdx).coerceAtLeast((streamIdx - 512).coerceAtLeast(0))
                val dictHeader = iso.substring(dictStart, streamIdx)
                if ("/Subtype" in dictHeader && "/Image" in dictHeader) continue
                if ("/Length1" in dictHeader) continue // embedded font program

                var dataEnd = endStreamIdx
                if (dataEnd > dataStart && iso[dataEnd - 1] == '\n') dataEnd--
                if (dataEnd > dataStart && iso[dataEnd - 1] == '\r') dataEnd--
                if (dataEnd <= dataStart) continue

                val streamBytes = rawBytes.copyOfRange(dataStart, dataEnd)
                val decodedStreamBytes: ByteArray? = if ("/FlateDecode" in dictHeader) {
                    if ("/DCTDecode" in dictHeader || "/JPXDecode" in dictHeader) null
                    else inflatePdfStream(streamBytes)
                } else if ("/Filter" !in dictHeader) {
                    streamBytes
                } else {
                    null
                }
                if (decodedStreamBytes == null || decodedStreamBytes.isEmpty()) continue
                val contentStr = String(decodedStreamBytes, StandardCharsets.ISO_8859_1)
                extractPdfTextOperators(contentStr, chunks)
            }

            return chunks.joinToString(" ").replace(WS_RE, " ").trim().take(MAX_EXTRACTED_DOC_CHARS)
        }

        private fun inflatePdfStream(compressed: ByteArray): ByteArray? {
            for (nowrap in booleanArrayOf(false, true)) {
                val inflater = Inflater(nowrap)
                try {
                    inflater.setInput(compressed)
                    val out = ByteArrayOutputStream(minOf(compressed.size * 2, 65_536).coerceAtLeast(128))
                    val buf = ByteArray(8192)
                    var total = 0
                    while (!inflater.finished()) {
                        val n = inflater.inflate(buf)
                        if (n > 0) {
                            total += n
                            if (total > MAX_PDF_INFLATE_BYTES) return out.toByteArray()
                            out.write(buf, 0, n)
                        } else if (inflater.needsInput() || inflater.needsDictionary()) {
                            break
                        }
                    }
                    if (out.size() > 0) return out.toByteArray()
                } catch (_: Exception) {
                    // try next mode
                } finally {
                    inflater.end()
                }
            }
            return null
        }

        private fun extractPdfTextOperators(stream: String, out: MutableList<String>) {
            var pos = 0
            var foundBt = false
            while (pos < stream.length) {
                val bt = stream.indexOf("BT", pos)
                if (bt < 0) break
                val prevOk = bt == 0 || !stream[bt - 1].isLetterOrDigit()
                val nextOk = bt + 2 >= stream.length || !stream[bt + 2].isLetterOrDigit()
                if (!prevOk || !nextOk) {
                    pos = bt + 2
                    continue
                }
                val et = stream.indexOf("ET", bt + 2)
                val blockEnd = if (et >= 0) et else stream.length
                foundBt = true
                parsePdfTextBlockStrings(stream.substring(bt + 2, blockEnd), out)
                pos = if (et >= 0) et + 2 else stream.length
            }
            if (!foundBt && ("Tj" in stream || "TJ" in stream)) {
                parsePdfTextBlockStrings(stream, out)
            }
        }

        private fun parsePdfTextBlockStrings(block: String, out: MutableList<String>) {
            val sb = StringBuilder()
            var i = 0
            val n = block.length
            while (i < n) {
                when (val ch = block[i]) {
                    '(' -> {
                        val (lit, nextIdx) = readPdfLiteralToken(block, i)
                        val decoded = decodePdfLiteralContent(lit)
                        if (decoded.isNotEmpty()) sb.append(decoded)
                        i = nextIdx
                    }
                    '<' -> {
                        if (i + 1 < n && block[i + 1] == '<') {
                            i += 2
                        } else {
                            val close = block.indexOf('>', i + 1)
                            if (close < 0) break
                            val hex = block.substring(i, close + 1)
                            val decoded = decodePdfHexToken(hex)
                            if (decoded.isNotEmpty()) sb.append(decoded)
                            i = close + 1
                        }
                    }
                    '\r', '\n' -> {
                        if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                        i++
                    }
                    else -> {
                        if (ch == 'T' && i + 1 < n && (block[i + 1] == '*' || block[i + 1] == 'd' || block[i + 1] == 'D')) {
                            if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                        }
                        i++
                    }
                }
            }
            val text = sb.toString().replace(WS_RE, " ").trim()
            if (text.isNotEmpty()) out.add(text)
        }

        private fun readPdfLiteralToken(src: String, startParen: Int): Pair<String, Int> {
            val raw = StringBuilder()
            var depth = 0
            var i = startParen
            while (i < src.length) {
                val c = src[i]
                if (c == '\\' && i + 1 < src.length) {
                    raw.append(c).append(src[i + 1])
                    i += 2
                    continue
                }
                if (c == '(') {
                    if (depth > 0) raw.append(c)
                    depth++
                } else if (c == ')') {
                    depth--
                    if (depth <= 0) return raw.toString() to (i + 1)
                    raw.append(c)
                } else {
                    raw.append(c)
                }
                i++
            }
            return raw.toString() to src.length
        }

        private fun decodePdfStringToken(token: String): String =
            if (token.startsWith("(")) {
                decodePdfLiteralContent(token.substring(1, (token.length - 1).coerceAtLeast(1)))
            } else if (token.startsWith("<")) {
                decodePdfHexToken(token)
            } else {
                ""
            }

        private fun decodePdfLiteralContent(inner: String): String {
            val bytes = ByteArrayOutputStream(inner.length)
            var i = 0
            while (i < inner.length) {
                val c = inner[i]
                if (c != '\\') {
                    bytes.write(c.code and 0xFF)
                    i++
                    continue
                }
                if (i + 1 >= inner.length) break
                val nxt = inner[i + 1]
                when {
                    nxt in '0'..'7' -> {
                        var oct = nxt.code - '0'.code
                        var consumed = 2
                        if (i + 2 < inner.length && inner[i + 2] in '0'..'7') {
                            oct = oct * 8 + (inner[i + 2].code - '0'.code)
                            consumed++
                            if (i + 3 < inner.length && inner[i + 3] in '0'..'7') {
                                oct = oct * 8 + (inner[i + 3].code - '0'.code)
                                consumed++
                            }
                        }
                        bytes.write(oct and 0xFF)
                        i += consumed
                    }
                    nxt == 'n' -> {
                        bytes.write('\n'.code)
                        i += 2
                    }
                    nxt == 'r' -> {
                        bytes.write('\r'.code)
                        i += 2
                    }
                    nxt == 't' -> {
                        bytes.write('\t'.code)
                        i += 2
                    }
                    nxt == 'b' || nxt == 'f' -> i += 2
                    nxt == '\r' -> {
                        i += if (i + 2 < inner.length && inner[i + 2] == '\n') 3 else 2
                    }
                    nxt == '\n' -> i += 2
                    else -> {
                        bytes.write(nxt.code and 0xFF)
                        i += 2
                    }
                }
            }
            return decodePdfRawBytes(bytes.toByteArray(), isHex = false)
        }

        private fun decodePdfHexToken(token: String): String {
            val clean = buildString(token.length) {
                for (ch in token) {
                    if (ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F') append(ch)
                }
            }
            if (clean.isEmpty()) return ""
            val padded = if (clean.length % 2 == 1) "${clean}0" else clean
            val raw = ByteArray(padded.length / 2)
            for (k in raw.indices) {
                raw[k] = padded.substring(k * 2, k * 2 + 2).toInt(16).toByte()
            }
            return decodePdfRawBytes(raw, isHex = true)
        }

        private fun decodePdfRawBytes(raw: ByteArray, isHex: Boolean): String {
            if (raw.isEmpty()) return ""
            if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) {
                return String(raw, 2, raw.size - 2, StandardCharsets.UTF_16BE)
            }
            if (isHex && raw.size >= 2 && raw.size % 2 == 0) {
                val allPrintableAscii = raw.all { b ->
                    val v = b.toInt() and 0xFF
                    v in 0x20..0x7E || v == 0x09 || v == 0x0A || v == 0x0D
                }
                if (!allPrintableAscii) {
                    val utf16 = String(raw, StandardCharsets.UTF_16BE)
                    if (utf16.any { it.isLetterOrDigit() || isCjkCodePoint(it.code) }) {
                        return utf16
                    }
                }
            }
            val utf8 = runCatching {
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()
            }.getOrNull()
            return utf8 ?: String(raw, StandardCharsets.ISO_8859_1)
        }
    }

    private fun ensureSqliteOpenLocked() {
        if (sqliteDb != null || sqliteProbedUnavailable) return
        val db = runCatching { SQLiteDatabase.create(null) }.getOrNull()
        if (db == null) {
            sqliteProbedUnavailable = true
            return
        }
        val fts5Ok = runCatching {
            db.execSQL(
                "CREATE VIRTUAL TABLE notes_fts USING fts5(" +
                    "note_id UNINDEXED, title_tok, tags_tok, body_tok, ocr_tok, attach_tok, voice_tok, visual_tok, " +
                    "tokenize='unicode61')"
            )
            db.rawQuery("SELECT count(*) FROM notes_fts", null)?.use { it.moveToFirst() } == true
        }.getOrDefault(false)

        if (fts5Ok) {
            sqliteDb = db
            sqliteFtsVersion = 5
            return
        }

        val fts4Ok = runCatching {
            db.execSQL(
                "CREATE VIRTUAL TABLE notes_fts USING fts4(" +
                    "note_id, title_tok, tags_tok, body_tok, ocr_tok, attach_tok, voice_tok, visual_tok, " +
                    "tokenize=unicode61)"
            )
            db.rawQuery("SELECT count(*) FROM notes_fts", null)?.use { it.moveToFirst() } == true
        }.getOrDefault(false)

        if (fts4Ok) {
            sqliteDb = db
            sqliteFtsVersion = 4
        } else {
            runCatching { db.close() }
            sqliteDb = null
            sqliteFtsVersion = 0
            sqliteProbedUnavailable = true
        }
    }

    @JvmOverloads
    fun upsertNote(
        summary: NoteSummary,
        note: Note?,
        isLockedEffective: Boolean = summary.noteLocked,
        visualTagsText: String = "",
        resolveAttachmentText: (DocAttachmentData) -> String = { "" },
    ) {
        if (summary.trashed || summary.notebookId?.trim()?.lowercase()?.startsWith("space_") == true) {
            removeNote(summary.id)
            return
        }
        val tagsText = summary.tags.joinToString(" ")
        val (bodyText, attachmentText, voiceText) = if (isLockedEffective) {
            Triple("", "", "")
        } else {
            extractStructuredFields(summary, note, resolveAttachmentText)
        }
        val ocrText = if (isLockedEffective) {
            ""
        } else {
            summary.ocrText.ifEmpty { note?.syncMeta?.ocrText.orEmpty() }
        }
        val effVisualText = if (isLockedEffective) {
            ""
        } else {
            visualTagsText.replace(WS_RE, " ").trim()
        }

        val titleTokList = tokenizeForFts(summary.title)
        val tagsTokList = tokenizeForFts(tagsText)
        val bodyTokList = tokenizeForFts(bodyText)
        val ocrTokList = tokenizeForFts(ocrText)
        val attachTokList = tokenizeForFts(attachmentText)
        val voiceTokList = tokenizeForFts(voiceText)
        val visualTokList = tokenizeForFts(effVisualText)

        val titleSet = titleTokList.toSet()
        val tagsSet = tagsTokList.toSet()
        val bodySet = bodyTokList.toSet()
        val ocrSet = ocrTokList.toSet()
        val attachSet = attachTokList.toSet()
        val voiceSet = voiceTokList.toSet()
        val visualSet = visualTokList.toSet()

        val unionSet = HashSet<String>(
            titleSet.size + tagsSet.size + bodySet.size + ocrSet.size + attachSet.size + voiceSet.size + visualSet.size
        ).apply {
            addAll(titleSet)
            addAll(tagsSet)
            addAll(bodySet)
            addAll(ocrSet)
            addAll(attachSet)
            addAll(voiceSet)
            addAll(visualSet)
        }

        val doc = IndexedNoteDoc(
            summary = summary,
            isLockedEffective = isLockedEffective,
            title = summary.title,
            tagsText = tagsText,
            bodyText = bodyText,
            ocrText = ocrText,
            attachmentText = attachmentText,
            voiceText = voiceText,
            visualText = effVisualText,
            titleTokens = titleSet,
            tagsTokens = tagsSet,
            bodyTokens = bodySet,
            ocrTokens = ocrSet,
            attachmentTokens = attachSet,
            voiceTokens = voiceSet,
            visualTokens = visualSet,
            allTokens = unionSet,
        )

        rwLock.write {
            removeFromInvertedLocked(summary.id)
            docs[summary.id] = doc
            for (tok in unionSet) {
                invertedIndex.getOrPut(tok) { HashSet() }.add(summary.id)
            }
            ensureSqliteOpenLocked()
            sqliteDb?.let { db ->
                runCatching {
                    db.delete("notes_fts", "note_id = ?", arrayOf(summary.id))
                    val cv = ContentValues(8).apply {
                        put("note_id", summary.id)
                        put("title_tok", titleTokList.joinToString(" "))
                        put("tags_tok", tagsTokList.joinToString(" "))
                        put("body_tok", bodyTokList.joinToString(" "))
                        put("ocr_tok", ocrTokList.joinToString(" "))
                        put("attach_tok", attachTokList.joinToString(" "))
                        put("voice_tok", voiceTokList.joinToString(" "))
                        put("visual_tok", visualTokList.joinToString(" "))
                    }
                    db.insert("notes_fts", null, cv)
                }
            }
        }
    }

    @JvmOverloads
    fun updateSummaryAndOcr(summary: NoteSummary, rawOcrOverride: String? = null) {
        if (summary.trashed || summary.notebookId?.trim()?.lowercase()?.startsWith("space_") == true) {
            removeNote(summary.id)
            return
        }
        rwLock.write {
            val prev = docs[summary.id]
            if (prev == null) {
                upsertNote(summary = summary, note = null, isLockedEffective = summary.noteLocked)
                return
            }
            removeFromInvertedLocked(summary.id)
            val tagsText = summary.tags.joinToString(" ")
            val titleTokList = tokenizeForFts(summary.title)
            val tagsTokList = tokenizeForFts(tagsText)
            val lockedEff = prev.isLockedEffective || summary.noteLocked
            val effOcrText = if (lockedEff) "" else (rawOcrOverride ?: summary.ocrText.ifEmpty { prev.ocrText })
            val ocrTokList = if (lockedEff) emptyList() else tokenizeForFts(effOcrText)
            val effBodyTokens = if (lockedEff) emptySet() else prev.bodyTokens
            val effAttachTokens = if (lockedEff) emptySet() else prev.attachmentTokens
            val effVoiceTokens = if (lockedEff) emptySet() else prev.voiceTokens
            val effVisualText = if (lockedEff) "" else prev.visualText
            val effVisualTokens = if (lockedEff) emptySet() else prev.visualTokens

            val titleSet = titleTokList.toSet()
            val tagsSet = tagsTokList.toSet()
            val ocrSet = ocrTokList.toSet()
            val unionSet = HashSet<String>().apply {
                addAll(titleSet)
                addAll(tagsSet)
                addAll(effBodyTokens)
                addAll(ocrSet)
                addAll(effAttachTokens)
                addAll(effVoiceTokens)
                addAll(effVisualTokens)
            }
            val nextDoc = prev.copy(
                summary = summary,
                isLockedEffective = lockedEff,
                title = summary.title,
                tagsText = tagsText,
                bodyText = if (lockedEff) "" else prev.bodyText,
                ocrText = effOcrText,
                attachmentText = if (lockedEff) "" else prev.attachmentText,
                voiceText = if (lockedEff) "" else prev.voiceText,
                visualText = effVisualText,
                titleTokens = titleSet,
                tagsTokens = tagsSet,
                bodyTokens = effBodyTokens,
                ocrTokens = ocrSet,
                attachmentTokens = effAttachTokens,
                voiceTokens = effVoiceTokens,
                visualTokens = effVisualTokens,
                allTokens = unionSet,
            )
            docs[summary.id] = nextDoc
            for (tok in unionSet) {
                invertedIndex.getOrPut(tok) { HashSet() }.add(summary.id)
            }
            sqliteDb?.let { db ->
                runCatching {
                    db.delete("notes_fts", "note_id = ?", arrayOf(summary.id))
                    val cv = ContentValues(8).apply {
                        put("note_id", summary.id)
                        put("title_tok", titleTokList.joinToString(" "))
                        put("tags_tok", tagsTokList.joinToString(" "))
                        put("body_tok", effBodyTokens.joinToString(" "))
                        put("ocr_tok", ocrTokList.joinToString(" "))
                        put("attach_tok", effAttachTokens.joinToString(" "))
                        put("voice_tok", effVoiceTokens.joinToString(" "))
                        put("visual_tok", effVisualTokens.joinToString(" "))
                    }
                    db.insert("notes_fts", null, cv)
                }
            }
        }
    }

    fun removeNote(noteId: String) {
        rwLock.write {
            removeFromInvertedLocked(noteId)
            sqliteDb?.let { db ->
                runCatching { db.delete("notes_fts", "note_id = ?", arrayOf(noteId)) }
            }
        }
    }

    private fun removeFromInvertedLocked(noteId: String) {
        val prev = docs.remove(noteId) ?: return
        for (tok in prev.allTokens) {
            val postings = invertedIndex[tok] ?: continue
            postings.remove(noteId)
            if (postings.isEmpty()) {
                invertedIndex.remove(tok)
            }
        }
    }

    fun closeAndClear() {
        rwLock.write {
            docs.clear()
            invertedIndex.clear()
            val db = sqliteDb
            sqliteDb = null
            sqliteFtsVersion = 0
            if (db != null) {
                runCatching { db.execSQL("DELETE FROM notes_fts") }
                runCatching { db.close() }
            }
        }
    }

    val indexedNoteCount: Int
        get() = rwLock.read { docs.size }

    fun search(
        query: String,
        scope: String = SCOPE_ALL,
        fallbackRecent: () -> List<NoteSummary>,
    ): List<SearchResult> {
        val normScope = normalizeScope(scope)
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) {
            val recent = fallbackRecent()
            return recent.filter { summary ->
                when (normScope) {
                    SCOPE_TEXT -> summary.type == "text"
                    SCOPE_VOICE -> summary.type == "voice"
                    SCOPE_IMAGE_SEMANTIC -> rwLock.read {
                        val d = docs[summary.id]
                        d != null && !d.isLockedEffective && d.visualTokens.isNotEmpty()
                    }
                    else -> true
                }
            }.take(20).map {
                val lockedEff = rwLock.read { docs[it.id]?.isLockedEffective ?: it.noteLocked }
                SearchResult(
                    summary = it,
                    snippet = if (lockedEff || it.noteLocked) "已加锁" else it.excerpt,
                    matchSource = if (normScope == SCOPE_IMAGE_SEMANTIC) "image_semantic" else "content",
                )
            }
        }

        val queryTokens = tokenizeQuery(trimmedQuery)
        val rawTerms = Normalizer.normalize(trimmedQuery, Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .split(WS_RE)
            .filter { it.isNotEmpty() }

        return rwLock.read {
            if (docs.isEmpty()) return@read emptyList()
            if (queryTokens.isEmpty()) {
                return@read fallbackSymbolSearchLocked(rawTerms, normScope)
            }

            val candidateIds = collectCandidateIdsLocked(queryTokens)
            if (candidateIds.isEmpty()) return@read emptyList()

            val scored = ArrayList<Pair<Int, SearchResult>>(candidateIds.size)
            for (nid in candidateIds) {
                val doc = docs[nid] ?: continue
                if (doc.summary.trashed) continue
                val hit = scoreDocument(doc, queryTokens, rawTerms, normScope) ?: continue
                scored.add(hit)
            }

            scored
                .sortedWith(
                    compareByDescending<Pair<Int, SearchResult>> { it.first }
                        .thenByDescending { it.second.summary.updatedAt }
                )
                .take(50)
                .map { it.second }
        }
    }

    private fun collectCandidateIdsLocked(queryTokens: List<QueryToken>): Set<String> {
        val sqliteCandidates: Set<String>? = sqliteDb?.let { db ->
            val matchExpr = queryTokens.joinToString(" ") { qt ->
                val escaped = qt.text.replace("\"", "\"\"")
                if (qt.allowPrefix) "${qt.text}*" else "\"$escaped\""
            }
            runCatching {
                val ids = HashSet<String>()
                db.rawQuery("SELECT note_id FROM notes_fts WHERE notes_fts MATCH ?", arrayOf(matchExpr))?.use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getString(0)
                        if (!id.isNullOrEmpty()) ids.add(id)
                    }
                    ids
                }
            }.getOrNull()
        }

        var current: MutableSet<String>? = null
        for (qt in queryTokens) {
            val matchedForToken = HashSet<String>()
            invertedIndex[qt.text]?.let { matchedForToken.addAll(it) }
            if (qt.allowPrefix) {
                for ((tok, postings) in invertedIndex) {
                    if (tok.length > qt.text.length && tok.startsWith(qt.text)) {
                        matchedForToken.addAll(postings)
                    }
                }
            }
            if (matchedForToken.isEmpty()) return emptySet()
            if (current == null) {
                current = matchedForToken
            } else {
                current.retainAll(matchedForToken)
                if (current.isEmpty()) return emptySet()
            }
        }
        val invertedHits = current ?: return emptySet()
        return if (sqliteCandidates != null && sqliteCandidates.isNotEmpty()) {
            invertedHits.apply { addAll(sqliteCandidates.filter { it in docs }) }
        } else {
            invertedHits
        }
    }

    private fun tokenMatchesField(qt: QueryToken, fieldTokens: Set<String>): Pair<Boolean, Boolean> {
        if (qt.text in fieldTokens) return true to true
        if (qt.allowPrefix) {
            val hasPrefix = fieldTokens.any { it.length > qt.text.length && it.startsWith(qt.text) }
            if (hasPrefix) return true to false
        }
        return false to false
    }

    private fun scoreDocument(
        doc: IndexedNoteDoc,
        queryTokens: List<QueryToken>,
        rawTerms: List<String>,
        scope: String,
    ): Pair<Int, SearchResult>? {
        val checkTitle = scope == SCOPE_ALL || scope == SCOPE_TEXT
        val checkTags = scope == SCOPE_ALL || scope == SCOPE_TEXT
        val checkBody = scope == SCOPE_ALL || scope == SCOPE_TEXT
        val checkAttachment = scope == SCOPE_ALL || scope == SCOPE_ATTACHMENT
        val checkVoice = scope == SCOPE_ALL || scope == SCOPE_VOICE
        val checkOcr = scope == SCOPE_ALL || scope == SCOPE_OCR || scope == SCOPE_IMAGE_SEMANTIC
        val checkVisual = scope == SCOPE_ALL || scope == SCOPE_IMAGE_SEMANTIC

        if (scope == SCOPE_IMAGE_SEMANTIC && doc.isLockedEffective) return null

        var score = 0
        var inTitle = false
        var inTags = false
        var inBody = false
        var inAttachment = false
        var inVoice = false
        var inOcr = false
        var inVisual = false

        for (qt in queryTokens) {
            var matchedAnywhereInScope = false

            if (checkTitle) {
                val (m, exact) = tokenMatchesField(qt, doc.titleTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inTitle = true
                    score += if (exact) WEIGHT_TITLE * 2 else WEIGHT_TITLE
                }
            }
            if (checkTags) {
                val (m, exact) = tokenMatchesField(qt, doc.tagsTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inTags = true
                    score += if (exact) WEIGHT_TAGS * 2 else WEIGHT_TAGS
                }
            }
            if (checkAttachment) {
                val (m, exact) = tokenMatchesField(qt, doc.attachmentTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inAttachment = true
                    score += if (exact) WEIGHT_ATTACHMENT * 2 else WEIGHT_ATTACHMENT
                }
            }
            if (checkVoice) {
                val (m, exact) = tokenMatchesField(qt, doc.voiceTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inVoice = true
                    score += if (exact) WEIGHT_VOICE * 2 else WEIGHT_VOICE
                }
            }
            if (checkBody) {
                val (m, exact) = tokenMatchesField(qt, doc.bodyTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inBody = true
                    score += if (exact) WEIGHT_BODY * 2 else WEIGHT_BODY
                }
            }
            if (checkOcr) {
                val (m, exact) = tokenMatchesField(qt, doc.ocrTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inOcr = true
                    score += if (exact) WEIGHT_OCR * 2 else WEIGHT_OCR
                }
            }
            if (checkVisual) {
                val (m, exact) = tokenMatchesField(qt, doc.visualTokens)
                if (m) {
                    matchedAnywhereInScope = true
                    inVisual = true
                    score += if (exact) WEIGHT_VISUAL * 2 else WEIGHT_VISUAL
                }
            }

            if (!matchedAnywhereInScope) return null
        }

        // Exact contiguous phrase boost across raw terms
        val titleLc = doc.title.lowercase(Locale.ROOT)
        val tagsLc = doc.tagsText.lowercase(Locale.ROOT)
        val bodyLc = doc.bodyText.lowercase(Locale.ROOT)
        val attachLc = doc.attachmentText.lowercase(Locale.ROOT)
        val voiceLc = doc.voiceText.lowercase(Locale.ROOT)
        val ocrLc = doc.ocrText.lowercase(Locale.ROOT)
        val visualLc = doc.visualText.lowercase(Locale.ROOT)

        for (rt in rawTerms) {
            if (checkTitle && rt in titleLc) score += WEIGHT_TITLE
            if (checkTags && rt in tagsLc) score += WEIGHT_TAGS
            if (checkAttachment && rt in attachLc) score += WEIGHT_ATTACHMENT
            if (checkVoice && rt in voiceLc) score += WEIGHT_VOICE
            if (checkBody && rt in bodyLc) score += WEIGHT_BODY
            if (checkOcr && rt in ocrLc) score += WEIGHT_OCR
            if (checkVisual && rt in visualLc) score += WEIGHT_VISUAL
        }

        val matchSource: String
        val snippet: String

        when {
            scope == SCOPE_IMAGE_SEMANTIC -> {
                matchSource = "image_semantic"
                snippet = if (inVisual) {
                    buildContextualSnippet(doc.visualText, rawTerms, queryTokens, doc.summary.excerpt)
                } else {
                    buildContextualSnippet(doc.ocrText, rawTerms, queryTokens, doc.summary.excerpt)
                }
            }
            scope == SCOPE_ATTACHMENT -> {
                matchSource = "attachment"
                snippet = buildContextualSnippet(doc.attachmentText, rawTerms, queryTokens, doc.summary.excerpt)
            }
            scope == SCOPE_VOICE -> {
                matchSource = "voice"
                snippet = buildContextualSnippet(doc.voiceText, rawTerms, queryTokens, doc.summary.excerpt)
            }
            scope == SCOPE_OCR -> {
                matchSource = "ocr"
                snippet = buildContextualSnippet(doc.ocrText, rawTerms, queryTokens, doc.summary.excerpt)
            }
            scope == SCOPE_TEXT -> {
                matchSource = when {
                    inTitle -> "title"
                    inTags -> "tag"
                    else -> "content"
                }
                snippet = if (inBody) {
                    buildContextualSnippet(doc.bodyText, rawTerms, queryTokens, doc.summary.excerpt)
                } else {
                    doc.summary.excerpt
                }
            }
            else -> {
                when {
                    inAttachment && !inTitle && !inTags && !inBody -> {
                        matchSource = "attachment"
                        snippet = buildContextualSnippet(doc.attachmentText, rawTerms, queryTokens, doc.summary.excerpt)
                    }
                    inVoice && !inTitle && !inTags && !inBody -> {
                        matchSource = "voice"
                        snippet = buildContextualSnippet(doc.voiceText, rawTerms, queryTokens, doc.summary.excerpt)
                    }
                    inOcr && !inTitle && !inTags && !inBody -> {
                        matchSource = "ocr"
                        snippet = buildContextualSnippet(doc.ocrText, rawTerms, queryTokens, doc.summary.excerpt)
                    }
                    inVisual && !inTitle && !inTags && !inBody && !inAttachment && !inVoice && !inOcr -> {
                        matchSource = "image_semantic"
                        snippet = buildContextualSnippet(doc.visualText, rawTerms, queryTokens, doc.summary.excerpt)
                    }
                    inTitle -> {
                        matchSource = "title"
                        snippet = when {
                            inBody -> buildContextualSnippet(doc.bodyText, rawTerms, queryTokens, doc.summary.excerpt)
                            inAttachment -> buildContextualSnippet(doc.attachmentText, rawTerms, queryTokens, doc.summary.excerpt)
                            inVoice -> buildContextualSnippet(doc.voiceText, rawTerms, queryTokens, doc.summary.excerpt)
                            else -> doc.summary.excerpt
                        }
                    }
                    inTags -> {
                        matchSource = "tag"
                        snippet = doc.summary.excerpt
                    }
                    else -> {
                        matchSource = "content"
                        snippet = buildContextualSnippet(doc.bodyText, rawTerms, queryTokens, doc.summary.excerpt)
                    }
                }
            }
        }

        val finalSnippet = if (doc.isLockedEffective) "已加锁" else snippet
        return score to SearchResult(
            summary = doc.summary,
            snippet = finalSnippet,
            matchSource = matchSource,
        )
    }

    private fun fallbackSymbolSearchLocked(rawTerms: List<String>, scope: String): List<SearchResult> {
        if (rawTerms.isEmpty()) return emptyList()
        val hits = ArrayList<Pair<Int, SearchResult>>()
        for (doc in docs.values) {
            if (doc.summary.trashed) continue
            val candidateFields = when (scope) {
                SCOPE_IMAGE_SEMANTIC -> if (doc.isLockedEffective) {
                    emptyList()
                } else {
                    listOf("image_semantic" to doc.visualText, "image_semantic" to doc.ocrText)
                }
                SCOPE_ATTACHMENT -> listOf("attachment" to doc.attachmentText)
                SCOPE_VOICE -> listOf("voice" to doc.voiceText)
                SCOPE_OCR -> listOf("ocr" to doc.ocrText)
                SCOPE_TEXT -> listOf("title" to doc.title, "tag" to doc.tagsText, "content" to doc.bodyText)
                else -> listOf(
                    "title" to doc.title,
                    "tag" to doc.tagsText,
                    "content" to doc.bodyText,
                    "attachment" to doc.attachmentText,
                    "voice" to doc.voiceText,
                    "ocr" to doc.ocrText,
                    "image_semantic" to doc.visualText,
                )
            }
            val joined = candidateFields.joinToString("\n") { it.second.lowercase(Locale.ROOT) }
            if (!rawTerms.all { it in joined }) continue
            val matchedField = candidateFields.firstOrNull { (_, v) ->
                val lc = v.lowercase(Locale.ROOT)
                rawTerms.any { it in lc }
            } ?: continue
            val snip = if (doc.isLockedEffective) {
                "已加锁"
            } else {
                buildContextualSnippet(matchedField.second, rawTerms, emptyList(), doc.summary.excerpt)
            }
            hits.add(1 to SearchResult(summary = doc.summary, snippet = snip, matchSource = matchedField.first))
        }
        return hits
            .sortedByDescending { it.second.summary.updatedAt }
            .take(50)
            .map { it.second }
    }

    private fun buildContextualSnippet(
        fieldText: String,
        rawTerms: List<String>,
        queryTokens: List<QueryToken>,
        fallbackExcerpt: String,
    ): String {
        val clean = fieldText.replace(WS_RE, " ").trim()
        if (clean.isEmpty()) return fallbackExcerpt
        val cleanLc = clean.lowercase(Locale.ROOT)

        var matchPos = -1
        var matchLen = 0
        for (rt in rawTerms) {
            val idx = cleanLc.indexOf(rt)
            if (idx >= 0) {
                matchPos = idx
                matchLen = rt.length
                break
            }
        }
        if (matchPos < 0) {
            for (qt in queryTokens) {
                val idx = cleanLc.indexOf(qt.text)
                if (idx >= 0) {
                    matchPos = idx
                    matchLen = qt.text.length
                    break
                }
            }
        }
        if (matchPos < 0) return clean.take(96).ifEmpty { fallbackExcerpt }

        val start = (matchPos - 22).coerceAtLeast(0)
        val end = (matchPos + matchLen + 58).coerceAtMost(clean.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < clean.length) "…" else ""
        return "$prefix${clean.substring(start, end).trim()}$suffix"
    }

    private fun extractStructuredFields(
        summary: NoteSummary,
        note: Note?,
        resolveAttachmentText: (DocAttachmentData) -> String,
    ): Triple<String, String, String> {
        if (note == null) {
            return if (summary.type == "voice") {
                Triple("", "", summary.searchText)
            } else {
                Triple(summary.searchText, "", "")
            }
        }

        // 1. Voice text (transcripts, summaryNote, translation, timestamped marker labels)
        val voiceParts = ArrayList<String>()
        if (note.type == "voice") {
            val vd = parseVoiceNoteContent(note.content)
            if (vd.transcript.isNotBlank()) voiceParts.add(vd.transcript)
            for (seg in vd.transcriptSegments) {
                if (seg.text.isNotBlank() && seg.text !in vd.transcript) voiceParts.add(seg.text)
            }
            vd.translation?.text?.takeIf { it.isNotBlank() }?.let(voiceParts::add)
            if (vd.summaryNote.isNotBlank()) voiceParts.add(vd.summaryNote)
            for (ann in vd.annotations) {
                if (ann.text.isNotBlank()) voiceParts.add(ann.text)
            }
        } else {
            val clips = parseTextVoiceClips(note.content)
            for (vc in clips) {
                if (vc.title.isNotBlank()) voiceParts.add(vc.title)
                if (vc.summaryNote.isNotBlank()) voiceParts.add(vc.summaryNote)
                if (vc.transcript.isNotBlank()) voiceParts.add(vc.transcript)
                for (seg in vc.transcriptSegments) {
                    if (seg.text.isNotBlank() && seg.text !in vc.transcript) voiceParts.add(seg.text)
                }
                vc.translation?.text?.takeIf { it.isNotBlank() }?.let(voiceParts::add)
                for (ann in vc.annotations) {
                    if (ann.text.isNotBlank()) voiceParts.add(ann.text)
                }
            }
            val videos = parseTextVideoAttachments(note.content)
            for (video in videos) {
                for (mk in video.markers) {
                    if (mk.text.isNotBlank()) voiceParts.add(mk.text)
                }
                if (video.transcript.isNotBlank()) voiceParts.add(video.transcript)
                for (seg in video.segments) {
                    if (seg.text.isNotBlank() && seg.text !in video.transcript) voiceParts.add(seg.text)
                }
            }
        }
        val voiceText = voiceParts.joinToString(" ").replace(WS_RE, " ").trim()

        // 2. Attachment text (fileName, summary, PDF/video metadata + deep extracted document text)
        val attachParts = ArrayList<String>()
        for (video in parseTextVideoAttachments(note.content)) {
            if (video.fileName.isNotBlank()) attachParts.add(video.fileName)
            for (mk in video.markers) {
                if (mk.text.isNotBlank()) attachParts.add(mk.text)
            }
            if (video.transcript.isNotBlank()) attachParts.add(video.transcript)
            for (seg in video.segments) {
                if (seg.text.isNotBlank() && seg.text !in video.transcript) attachParts.add(seg.text)
            }
        }
        val docs = parseTextDocAttachments(note.content)
        for (doc in docs) {
            if (doc.fileName.isNotBlank()) attachParts.add(doc.fileName)
            if (doc.summary.isNotBlank()) attachParts.add(doc.summary)
            if (doc.isPdf) {
                attachParts.add("PDF")
                if (doc.pageCount > 0) attachParts.add("${doc.pageCount}页")
            }
            val extracted = runCatching { resolveAttachmentText(doc) }.getOrDefault("")
            if (extracted.isNotBlank()) attachParts.add(extracted)
        }
        val attachmentText = attachParts.joinToString(" ").replace(WS_RE, " ").trim()

        // 3. Body text (markdown/plain text, mindmap/topology node titles, todo items, tables, custom blocks)
        val bodyText = when (note.type) {
            "voice" -> ""
            "text" -> {
                val sanitized = sanitizeTextNoteContent(note.content)
                val htmlStr = sanitized["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mdStr = sanitized["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val extractors = NoteBlockRegistry.listInlineExtractors()

                var rawPlain = stripHtml(htmlStr).ifBlank { stripHtml(markdownToHtml(mdStr)) }
                for (ext in extractors) {
                    val pat = ext.stripMarkdownPattern ?: continue
                    rawPlain = pat.replace(rawPlain, " ")
                }
                val plain = rawPlain.replace(WS_RE, " ").trim()
                val bodyParts = ArrayList<String>()
                if (plain.isNotEmpty()) bodyParts.add(plain)

                for (emb in parseLinkedDiagramEmbeds(sanitized)) {
                    if (emb.title.isNotBlank()) bodyParts.add(emb.title)
                }
                for (ext in extractors) {
                    if (ext.kind == "doc" || ext.kind == "voice") continue
                    val res = ext.extract(sanitized, htmlStr, mdStr)
                    for (term in res.searchTerms) {
                        if (term.isNotBlank()) bodyParts.add(term)
                    }
                }
                bodyParts.joinToString(" ").replace(WS_RE, " ").trim()
            }
            else -> summary.searchText.ifEmpty { NoteBlockRegistry.extractNoteSearchAndExcerpt(note).first }
        }

        return Triple(bodyText, attachmentText, voiceText)
    }

    internal fun computeRelatedSummaries(
        targetNoteId: String,
        excludedIds: Set<String>,
        limit: Int,
    ): List<NoteSummary> = rwLock.read {
        val targetDoc = docs[targetNoteId] ?: return@read emptyList()
        if (targetDoc.isLockedEffective || targetDoc.summary.noteLocked || targetDoc.summary.trashed) {
            return@read emptyList()
        }

        val activeDocs = docs.values.filter { d ->
            !d.summary.trashed && !d.isLockedEffective && !d.summary.noteLocked
        }
        if (activeDocs.size <= 1) return@read emptyList()
        val nDocs = activeDocs.size.toDouble()

        fun buildWeightedTf(d: IndexedNoteDoc): Map<String, Double> {
            val weights = HashMap<String, Double>()
            fun addField(tokens: Set<String>, w: Double) {
                for (tok in tokens) {
                    if (tok.length == 1 && !isCjkCodePoint(tok.codePointAt(0))) continue
                    weights[tok] = (weights[tok] ?: 0.0) + w
                }
            }
            addField(d.titleTokens, 3.0)
            addField(d.tagsTokens, 3.5)
            addField(d.visualTokens, 2.6)
            addField(d.bodyTokens, 1.2)
            addField(d.ocrTokens, 1.2)
            addField(d.voiceTokens, 1.2)
            addField(d.attachmentTokens, 1.0)
            return weights
        }

        val targetTf = buildWeightedTf(targetDoc)
        if (targetTf.isEmpty()) return@read emptyList()

        // Compute IDF over corpus using invertedIndex posting sizes
        fun idf(tok: String): Double {
            val df = (invertedIndex[tok]?.size ?: 1).coerceAtLeast(1).toDouble()
            return ln(1.0 + (nDocs + 1.0) / (df + 0.5))
        }

        val targetVec = HashMap<String, Double>(targetTf.size)
        var targetNormSq = 0.0
        for ((tok, tf) in targetTf) {
            val v = tf * idf(tok)
            targetVec[tok] = v
            targetNormSq += v * v
        }
        val targetNorm = sqrt(targetNormSq)
        if (targetNorm <= 1e-9) return@read emptyList()

        val scored = ArrayList<Pair<Double, NoteSummary>>()
        for (cand in activeDocs) {
            if (cand.summary.id in excludedIds) continue
            val candTf = buildWeightedTf(cand)
            if (candTf.isEmpty()) continue
            var dot = 0.0
            var candNormSq = 0.0
            for ((tok, tf) in candTf) {
                val cv = tf * idf(tok)
                candNormSq += cv * cv
                val tv = targetVec[tok]
                if (tv != null) {
                    dot += tv * cv
                }
            }
            if (dot <= 0.0 || candNormSq <= 1e-9) continue
            val cosine = dot / (targetNorm * sqrt(candNormSq))
            if (cosine >= 0.04) {
                scored.add(cosine to cand.summary)
            }
        }

        scored
            .sortedWith(
                compareByDescending<Pair<Double, NoteSummary>> { it.first }
                    .thenByDescending { it.second.updatedAt }
            )
            .take(limit)
            .map { it.second }
    }
}
