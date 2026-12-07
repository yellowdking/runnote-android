package com.yellowdking.runnote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

internal object PdfZoneStitcher {
    private val BARE_PAGE_NUM_REGEX = Regex(
        """^\s*[-—–_·•]?\s*(?:第\s*\d+\s*页(?:\s*/\s*共?\s*\d+\s*页)?|page\s*\d+(?:\s*of\s*\d+)?|\d+\s*/\s*\d+|\d{1,4}|[ivxlcdmIVXLCDM]{1,8})\s*[-—–_·•]?\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val TERMINAL_PUNCT_CHARS = "。！？；：.!?;:”’）)】』]|"
    private val ORDERED_HEAD_REGEX = Regex("""^\d{1,3}[.)、]\s+.*""")
    private val TRAILING_CITATION_AFTER_PUNCT_REGEX = Regex("""[。！？.!?”’）)】』]\s*(?:\[\d+\]|\(\d+\))\s*$""")
    private val LATIN_HYPHEN_TAIL_REGEX = Regex(""".*[A-Za-z]-$""")

    fun parsePageSelection(spec: String, totalPages: Int): List<Int> {
        require(totalPages >= 1) { "页数无效" }
        val clean = spec.trim()
        if (clean.isEmpty() || clean == "全部" || clean.equals("all", ignoreCase = true)) {
            return (1..totalPages).toList()
        }
        val normalized = clean.replace(Regex("\\s*[-~～–—−]\\s*"), "-")
        val selected = LinkedHashSet<Int>()
        val tokens = normalized.split(Regex("[,_，；;\\s]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) throw IllegalArgumentException("页码范围无效")
        for (tok in tokens) {
            val dash = tok.indexOf('-')
            if (dash < 0) {
                val p = tok.toIntOrNull() ?: throw IllegalArgumentException("页码范围无效")
                if (p !in 1..totalPages) throw IllegalArgumentException("页码超出范围 (1-$totalPages)")
                selected.add(p)
            } else {
                val a = tok.substring(0, dash).trim().toIntOrNull() ?: throw IllegalArgumentException("页码范围无效")
                val b = tok.substring(dash + 1).trim().toIntOrNull() ?: throw IllegalArgumentException("页码范围无效")
                if (a > b || a < 1 || b > totalPages) {
                    throw IllegalArgumentException("页码超出范围 (1-$totalPages)")
                }
                for (p in a..b) selected.add(p)
            }
        }
        if (selected.isEmpty()) throw IllegalArgumentException("页码范围无效")
        return selected.sorted()
    }

    fun formatCompactPageSpec(pages: List<Int>): String {
        if (pages.isEmpty()) return ""
        val sorted = pages.distinct().sorted()
        val parts = ArrayList<String>()
        var rangeStart = sorted[0]
        var prev = sorted[0]
        for (i in 1 until sorted.size) {
            val cur = sorted[i]
            if (cur == prev + 1) {
                prev = cur
            } else {
                parts.add(if (rangeStart == prev) "$rangeStart" else "$rangeStart-$prev")
                rangeStart = cur
                prev = cur
            }
        }
        parts.add(if (rangeStart == prev) "$rangeStart" else "$rangeStart-$prev")
        return parts.joinToString("_")
    }

    private fun visualLineWeight(line: String): Int {
        var w = 0
        for (ch in line) {
            w += if (ch.code > 0x7F) 2 else 1
        }
        return w
    }

    private fun isCjkChar(ch: Char): Boolean = ch.code >= 0x2E80

    fun shouldStitchConsecutivePages(prevText: String, nextText: String): Boolean {
        val prevClean = prevText.trimEnd()
        val nextRawFirst = nextText.trimStart('\r', '\n').lineSequence().firstOrNull() ?: return false
        if (prevClean.isEmpty() || nextRawFirst.isBlank()) return false

        // Do not stitch if next page opens an indented Chinese paragraph or block construct
        if (nextRawFirst.startsWith("　　") || nextRawFirst.startsWith("    ")) return false
        val nextTrim = nextRawFirst.trimStart()
        if (nextTrim.startsWith("#") ||
            nextTrim.startsWith("- ") ||
            nextTrim.startsWith("* ") ||
            nextTrim.startsWith("+ ") ||
            nextTrim.startsWith(">") ||
            nextTrim.startsWith("|") ||
            nextTrim.startsWith("```") ||
            ORDERED_HEAD_REGEX.matches(nextTrim)
        ) {
            return false
        }

        val prevLines = prevClean.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (prevLines.isEmpty()) return false
        val lastLine = prevLines.last()
        val lastChar = lastLine.last()
        if (lastChar in TERMINAL_PUNCT_CHARS || TRAILING_CITATION_AFTER_PUNCT_REGEX.containsMatchIn(lastLine)) {
            return false
        }

        // Guard against short section headings/captions at bottom of page when multi-line context exists
        val allLines = (prevLines + nextText.lines().map { it.trim() }.filter { it.isNotEmpty() })
        if (allLines.size >= 3) {
            val weights = allLines.map(::visualLineWeight).sorted()
            val medianW = weights[weights.size / 2]
            if (medianW >= 20 && visualLineWeight(lastLine) < (medianW * 0.72).toInt()) {
                return false
            }
        }
        return true
    }

    fun joinPageChunks(prevAcc: String, prevEndPage: Int, nextChunk: String, nextStartPage: Int): String {
        val cleanNext = nextChunk.trimStart('\r', '\n').trimEnd()
        if (cleanNext.isBlank()) return prevAcc
        if (prevAcc.isEmpty()) return cleanNext
        if (nextStartPage != prevEndPage + 1 || !shouldStitchConsecutivePages(prevAcc, cleanNext)) {
            return "$prevAcc\n\n$cleanNext"
        }
        val trimmedPrev = prevAcc.trimEnd()
        val trimmedNext = cleanNext.trimStart()
        if (LATIN_HYPHEN_TAIL_REGEX.matches(trimmedPrev.lines().last()) && trimmedNext.first().isLowerCase()) {
            return trimmedPrev.dropLast(1) + trimmedNext
        }
        val joiner = if (isCjkChar(trimmedPrev.last()) || isCjkChar(trimmedNext.first())) "" else " "
        return trimmedPrev + joiner + trimmedNext
    }

    private val CHAPTER_NUM_PREFIX_REGEX = Regex(
        """(?:chapter|chap\.?|section|sec\.?|part|unit|vol\.?|第|卷|篇|章|节)\s*$""",
        RegexOption.IGNORE_CASE,
    )

    private fun normalizeHeaderLine(rawHeader: String, origPage: Int): Pair<String, String> {
        val nonNumLines = rawHeader.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isBarePageNumberLine(it) }
        val collapsed = nonNumLines.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        if (collapsed.isEmpty() || isBarePageNumberLine(collapsed)) return "" to ""
        if (collapsed.startsWith("[P")) return collapsed.lowercase() to collapsed

        val pStr = origPage.toString()
        var disp = collapsed
        val leadMatch = Regex("""^(\d{1,4})\s+(.+)$""").matchEntire(disp)
        if (leadMatch != null && (leadMatch.groupValues[1] == pStr || Regex("""^\s*\d{1,4}\s{2,}.*""").containsMatchIn(rawHeader))) {
            val cand = leadMatch.groupValues[2].trim()
            if (cand.isNotEmpty() && !isBarePageNumberLine(cand)) disp = cand
        }
        val trailMatch = Regex("""^(.+?)\s+(\d{1,4})$""").matchEntire(disp)
        if (trailMatch != null &&
            !CHAPTER_NUM_PREFIX_REGEX.containsMatchIn(trailMatch.groupValues[1]) &&
            (trailMatch.groupValues[2] == pStr || Regex(""".*\s{2,}\d{1,4}\s*$""").containsMatchIn(rawHeader))
        ) {
            val cand = trailMatch.groupValues[1].trim()
            if (cand.isNotEmpty() && !isBarePageNumberLine(cand)) disp = cand
        }
        return disp.lowercase() to disp
    }

    fun isBarePageNumberLine(line: String): Boolean = BARE_PAGE_NUM_REGEX.matches(line.trim())

    fun assembleMultiZonePages(
        pieces: List<PageZonePiece>,
        hasHeaderZone: Boolean,
        hasFooterZone: Boolean,
    ): MultiZoneRecognizeResult {
        val sorted = pieces.sortedBy { it.origPage }
        var mainTxt = ""
        var mainMd = ""
        var lastMainEndPage = -999
        var lastMdEndPage = -999

        data class HeaderRun(val normKey: String, val text: String, val startPage: Int, var endPage: Int)
        val headerRuns = ArrayList<HeaderRun>()
        val footerItems = ArrayList<String>()

        for (p in sorted) {
            if (p.mainText.isNotBlank()) {
                mainTxt = joinPageChunks(mainTxt, lastMainEndPage, p.mainText, p.origPage)
                lastMainEndPage = p.origEndPage
            }
            val mdCand = p.mainMarkdown.ifBlank { p.mainText }
            if (mdCand.isNotBlank()) {
                mainMd = joinPageChunks(mainMd, lastMdEndPage, mdCand, p.origPage)
                lastMdEndPage = p.origEndPage
            }

            if (hasHeaderZone && p.headerText.isNotBlank()) {
                val (normKey, dispH) = normalizeHeaderLine(p.headerText, p.origPage)
                if (normKey.isNotEmpty()) {
                    val prevRun = headerRuns.lastOrNull()
                    if (prevRun != null && prevRun.normKey == normKey && p.origPage <= prevRun.endPage + 1) {
                        prevRun.endPage = max(prevRun.endPage, p.origEndPage)
                    } else {
                        headerRuns.add(HeaderRun(normKey, dispH, p.origPage, p.origEndPage))
                    }
                }
            }

            if (hasFooterZone && p.footerText.isNotBlank()) {
                val keptLines = p.footerText.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !isBarePageNumberLine(it) }
                if (keptLines.isNotEmpty()) {
                    val tag = if (p.origPage == p.origEndPage) "[P${p.origPage}]" else "[P${p.origPage}-${p.origEndPage}]"
                    val joined = keptLines.joinToString(" ")
                    footerItems.add(if (joined.startsWith("[P")) joined else "$tag $joined")
                }
            }
        }

        val headerPlain = headerRuns.joinToString("\n") { run ->
            if (run.text.startsWith("[P")) {
                run.text
            } else {
                val range = if (run.startPage == run.endPage) "P${run.startPage}" else "P${run.startPage}-${run.endPage}"
                "[$range] ${run.text}"
            }
        }
        val headerMergedQuote = headerRuns.joinToString("\n") { run ->
            if (run.text.startsWith(">")) {
                run.text
            } else {
                val clean = run.text.replace(Regex("""^\[P\d+(?:-\d+)?\]\s*"""), "")
                val range = if (run.startPage == run.endPage) "P${run.startPage}" else "P${run.startPage}-${run.endPage}"
                "> $clean（$range）"
            }
        }
        val footerPlain = footerItems.joinToString("\n")

        fun buildMerged(body: String): String {
            val sections = ArrayList<String>()
            if (hasHeaderZone && headerMergedQuote.isNotBlank()) sections.add(headerMergedQuote)
            if (body.isNotBlank()) sections.add(body)
            if (hasFooterZone && footerPlain.isNotBlank()) {
                sections.add(if (sections.isNotEmpty()) "---\n\n$footerPlain" else footerPlain)
            }
            return sections.joinToString("\n\n").trim()
        }

        val effMainMd = mainMd.ifBlank { mainTxt }
        return MultiZoneRecognizeResult(
            ok = mainTxt.isNotBlank() || headerPlain.isNotBlank() || footerPlain.isNotBlank(),
            main = ZoneTextPair(text = mainTxt, markdown = effMainMd),
            header = ZoneTextPair(text = headerPlain, markdown = headerPlain),
            footer = ZoneTextPair(text = footerPlain, markdown = footerPlain),
            merged = ZoneTextPair(text = buildMerged(mainTxt), markdown = buildMerged(effMainMd)),
            processedPages = sorted.size,
            error = if (mainTxt.isBlank() && headerPlain.isBlank() && footerPlain.isBlank()) "未识别到文字" else "",
        )
    }
}

/**
 * Thread-safe, single-page-at-a-time Android PdfRenderer session supporting 100+ MB local PDFs
 * without loading the full file into heap memory.
 */
class PdfPreviewSession private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val tempCacheFile: File?,
    val fileSizeBytes: Long,
) {
    private val mutex = Mutex()
    private var closed = false

    val pageCount: Int = renderer.pageCount

    suspend fun renderPageBitmap(pageIndexZeroBased: Int, maxDim: Int = 1280): Pair<Bitmap, Boolean> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(!closed) { "PDF 会话已关闭" }
                require(pageIndexZeroBased in 0 until pageCount) { "页码越界" }
                renderer.openPage(pageIndexZeroBased).use { page ->
                    val pw = max(1, page.width)
                    val ph = max(1, page.height)
                    val isLandscape = pw > ph * 1.05
                    val longPt = max(pw, ph).toFloat()
                    val scale = (maxDim.toFloat() / longPt).coerceIn(0.5f, 4.0f)
                    val bmpW = max(1, (pw * scale).roundToInt())
                    val bmpH = max(1, (ph * scale).roundToInt())
                    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    // Critical: PdfRenderer leaves transparent background black unless erased to WHITE first!
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp to isLandscape
                }
            }
        }

    suspend fun renderPageCropJpeg(
        pageIndexZeroBased: Int,
        normRect: NormalizedRect? = null,
        maxDim: Int = 2600,
    ): Pair<ByteArray, Boolean> = withContext(Dispatchers.IO) {
        val (fullBmp, isLandscape) = renderPageBitmap(pageIndexZeroBased, maxDim = maxDim)
        try {
            val targetBmp = if (normRect == null) {
                fullBmp
            } else {
                val c = normRect.clamped()
                val x = (c.x * fullBmp.width).roundToInt().coerceIn(0, fullBmp.width - 1)
                val y = (c.y * fullBmp.height).roundToInt().coerceIn(0, fullBmp.height - 1)
                val w = (c.width * fullBmp.width).roundToInt().coerceIn(1, fullBmp.width - x)
                val h = (c.height * fullBmp.height).roundToInt().coerceIn(1, fullBmp.height - y)
                Bitmap.createBitmap(fullBmp, x, y, w, h)
            }
            try {
                val baos = ByteArrayOutputStream()
                targetBmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                baos.toByteArray() to isLandscape
            } finally {
                if (targetBmp !== fullBmp) targetBmp.recycle()
            }
        } finally {
            fullBmp.recycle()
        }
    }

    suspend fun readRawBytesIfUnder(maxBytes: Long): ByteArray? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed || fileSizeBytes <= 0L || fileSizeBytes > maxBytes) return@withLock null
            runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(pfd.dup()).use { it.readBytes() }
            }.getOrNull()
        }
    }

    suspend fun close() = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            if (!closed) {
                closed = true
                runCatching { renderer.close() }
                runCatching { pfd.close() }
                tempCacheFile?.delete()
            }
        }
    }

    companion object {
        private const val STALE_SESSION_CACHE_MS: Long = 2L * 60L * 60L * 1000L // 2 hours
        private const val MAX_STREAM_FALLBACK_BYTES: Long = 250L * 1024L * 1024L // 250 MiB

        suspend fun openUri(context: Context, uri: Uri): PdfPreviewSession = withContext(Dispatchers.IO) {
            val cacheDir = File(context.cacheDir, "ocr_pdf_sessions")
            if (cacheDir.isDirectory) {
                val nowMs = System.currentTimeMillis()
                cacheDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.startsWith("pdf_") && nowMs - f.lastModified() > STALE_SESSION_CACHE_MS) {
                        runCatching { f.delete() }
                    }
                }
            }

            // 1. Try direct seekable ParcelFileDescriptor first (zero disk copy even for 100+ MB books!)
            val directPfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (directPfd != null) {
                try {
                    val statLen = directPfd.statSize
                    val renderer = PdfRenderer(directPfd)
                    if (renderer.pageCount <= 0) {
                        renderer.close()
                        directPfd.close()
                        error("PDF 页数为空")
                    }
                    return@withContext PdfPreviewSession(
                        pfd = directPfd,
                        renderer = renderer,
                        tempCacheFile = null,
                        fileSizeBytes = statLen,
                    )
                } catch (sec: SecurityException) {
                    runCatching { directPfd.close() }
                    throw IllegalStateException("文件已加密", sec)
                } catch (_: Exception) {
                    runCatching { directPfd.close() }
                }
            }

            // 2. Fallback for non-seekable virtual providers: stream to temp cache file (capped <= 250 MiB) and clean on close()
            cacheDir.mkdirs()
            val tmpFile = File(cacheDir, "pdf_${UUID.randomUUID()}.pdf")
            try {
                val input = context.contentResolver.openInputStream(uri) ?: error("无法读取 PDF 文件")
                var totalBytes = 0L
                input.use { ins ->
                    FileOutputStream(tmpFile).use { outs ->
                        val buf = ByteArray(32_768)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = ins.read(buf)
                            if (n <= 0) break
                            totalBytes += n
                            if (totalBytes > MAX_STREAM_FALLBACK_BYTES) {
                                error("文件体积过大")
                            }
                            outs.write(buf, 0, n)
                        }
                    }
                }
                val filePfd = ParcelFileDescriptor.open(tmpFile, ParcelFileDescriptor.MODE_READ_ONLY)
                var ownershipTransferred = false
                try {
                    val renderer = try {
                        PdfRenderer(filePfd)
                    } catch (sec: SecurityException) {
                        throw IllegalStateException("文件已加密", sec)
                    }
                    if (renderer.pageCount <= 0) {
                        runCatching { renderer.close() }
                        error("PDF 页数为空")
                    }
                    ownershipTransferred = true
                    PdfPreviewSession(
                        pfd = filePfd,
                        renderer = renderer,
                        tempCacheFile = tmpFile,
                        fileSizeBytes = tmpFile.length(),
                    )
                } finally {
                    if (!ownershipTransferred) {
                        runCatching { filePfd.close() }
                    }
                }
            } catch (e: Throwable) {
                tmpFile.delete()
                throw e
            }
        }
    }
}
