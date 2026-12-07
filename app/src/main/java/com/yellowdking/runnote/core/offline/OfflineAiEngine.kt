package com.yellowdking.runnote.core.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.data.OcrPingResult
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.TranscriptSegment
import com.yellowdking.runnote.data.VoicePingResult
import com.yellowdking.runnote.data.VoiceTranscribeResult
import com.yellowdking.runnote.data.VoiceTranslateResult
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class OfflineOcrResult(
    val text: String,
    val lines: List<String>,
    val elapsedMs: Int,
    val layout: OcrLayoutResult? = null,
)

/**
 * Built-in 100% on-device AI engine for RunNote Android:
 * 1. Bundled offline Chinese + English OCR.
 * 2. Direct-loaded bundled offline speech recognition + timestamps.
 * 3. Direct-loaded bundled offline 4-language neural translation (`zh`, `en`, `ja`, `ko`).
 */
object OfflineAiEngine {
    const val ASR_ASSET_DIR: String = "offline_asr"
    const val ASR_MODEL_ASSET: String = "offline_asr/model.int8.onnx"
    const val ASR_TOKENS_ASSET: String = "offline_asr/tokens.txt"
    const val VAD_MODEL_ASSET: String = "offline_asr/silero_vad.int8.onnx"

    const val SAMPLE_RATE: Int = AudioPcmDecoder.TARGET_SAMPLE_RATE
    const val FALLBACK_CHUNK_SEC: Int = 15
    private const val VAD_WINDOW_SAMPLES: Int = 512
    private const val MAX_DIRECT_PDF_OCR_PAGES: Int = 30
    const val PDF_OCR_RENDER_MAX_DIM: Int = 2600
    private const val MAX_SENTENCE_CHUNK_CHARS: Int = 360

    val SUPPORTED_TRANSLATE_CODES: Set<String> = setOf("zh", "en", "ja", "ko")

    private val SENTENCE_TERMINATORS: Set<Char> = setOf('。', '！', '？', '.', '!', '?', '；', ';')
    private val TRAILING_CLOSERS: Set<Char> = setOf('”', '’', '）', ')', '】', '』', '」', '"', '\'', ']')
    private val CLAUSE_SEPARATORS: Set<Char> = setOf('，', ',', '、', '：', ':', ' ')
    private val SENSE_VOICE_TAG_REGEX = Regex("""<\|[^|>]+\|>""")

    fun cleanSenseVoiceText(raw: String): String =
        SENSE_VOICE_TAG_REGEX.replace(raw, "").trim()

    @Volatile
    private var appContext: Context? = null

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ocrMutex = Mutex()
    private val asrMutex = Mutex()
    private val translateMutex = Mutex()

    private var ocrRecognizer: TextRecognizer? = null
    private var asrRecognizer: OfflineRecognizer? = null
    private var sileroVad: Vad? = null

    fun init(context: Context) {
        val resolved = context.applicationContext ?: context
        appContext = resolved
        bgScope.launch {
            warmUpLocalModels(resolved)
        }
    }

    suspend fun warmUpLocalModels(context: Context? = appContext): Unit = withContext(Dispatchers.IO) {
        val ctx = resolveContext(context)
        runCatching { PpOcrV6Engine.warmUp(ctx) }
        if (ctx != null && hasBundledAsrAssets(ctx)) {
            asrMutex.withLock {
                runCatching { ensureAsrEnginesLocked(ctx) }
            }
        }
        runCatching { OfflineMtEngine.warmUp(ctx) }
        Unit
    }

    internal fun resolveContext(explicit: Context? = null): Context? {
        val candidate = explicit?.applicationContext ?: explicit
        if (candidate != null && appContext == null) {
            appContext = candidate
        }
        return candidate ?: appContext
    }

    // ---- Pure-JVM Language Detection & Text Chunking ----

    fun detectLanguage(text: String): String {
        var kanaCount = 0
        var hangulCount = 0
        var cjkCount = 0
        var latinCount = 0

        for (ch in text) {
            val code = ch.code
            when {
                code in 0x3040..0x309F ||
                    code in 0x30A0..0x30FF ||
                    code in 0x31F0..0x31FF ||
                    code in 0xFF66..0xFF9D -> kanaCount++
                code in 0xAC00..0xD7A3 ||
                    code in 0x1100..0x11FF ||
                    code in 0x3130..0x318F -> hangulCount++
                code in 0x4E00..0x9FFF ||
                    code in 0x3400..0x4DBF -> cjkCount++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latinCount++
            }
        }

        if (kanaCount > 0 && kanaCount >= hangulCount && (cjkCount == 0 || kanaCount * 4 >= cjkCount)) {
            return "ja"
        }
        if (hangulCount > 0 && hangulCount >= kanaCount && (cjkCount == 0 || hangulCount * 2 >= cjkCount)) {
            return "ko"
        }
        if (cjkCount > 0) {
            return "zh"
        }
        if (kanaCount > 0) return "ja"
        if (hangulCount > 0) return "ko"
        if (latinCount > 0) return "en"
        return "zh"
    }

    fun mapMlKitLanguage(langCode: String): String? = OfflineMtEngine.normalizeLang(langCode)

    fun chunkSentences(
        paragraph: String,
        maxChars: Int = MAX_SENTENCE_CHUNK_CHARS,
    ): List<String> {
        val clean = paragraph.trim()
        if (clean.isEmpty()) return emptyList()
        val cap = maxChars.coerceAtLeast(32)
        if (clean.length <= cap) return listOf(clean)

        val rawSentences = ArrayList<String>()
        var start = 0
        var idx = 0
        while (idx < clean.length) {
            val ch = clean[idx]
            if (ch in SENTENCE_TERMINATORS) {
                var end = idx + 1
                while (end < clean.length && clean[end] in TRAILING_CLOSERS) {
                    end++
                }
                val seg = clean.substring(start, end).trim()
                if (seg.isNotEmpty()) rawSentences.add(seg)
                start = end
                idx = end
                continue
            }
            idx++
        }
        if (start < clean.length) {
            val tail = clean.substring(start).trim()
            if (tail.isNotEmpty()) rawSentences.add(tail)
        }

        val expanded = ArrayList<String>(rawSentences.size)
        for (sent in rawSentences) {
            if (sent.length <= cap) {
                expanded.add(sent)
            } else {
                expanded.addAll(splitOversizedSentence(sent, cap))
            }
        }

        val packed = ArrayList<String>()
        val cur = StringBuilder()
        for (piece in expanded) {
            if (cur.isEmpty()) {
                cur.append(piece)
            } else {
                val sep = if (needsSpaceJoin(cur.last(), piece.first())) " " else ""
                if (cur.length + sep.length + piece.length <= cap) {
                    cur.append(sep).append(piece)
                } else {
                    packed.add(cur.toString())
                    cur.setLength(0)
                    cur.append(piece)
                }
            }
        }
        if (cur.isNotEmpty()) {
            packed.add(cur.toString())
        }
        return packed
    }

    private fun splitOversizedSentence(text: String, cap: Int): List<String> {
        val out = ArrayList<String>()
        var offset = 0
        while (offset < text.length) {
            val remaining = text.length - offset
            if (remaining <= cap) {
                val tail = text.substring(offset).trim()
                if (tail.isNotEmpty()) out.add(tail)
                break
            }
            val limit = offset + cap
            var cut = -1
            for (k in (limit - 1) downTo (offset + cap / 3)) {
                if (text[k] in CLAUSE_SEPARATORS) {
                    cut = k + 1
                    break
                }
            }
            if (cut <= offset) cut = limit
            val sub = text.substring(offset, cut).trim()
            if (sub.isNotEmpty()) out.add(sub)
            offset = cut
        }
        return out
    }

    private fun needsSpaceJoin(prevLast: Char, nextFirst: Char): Boolean {
        val prevAscii = prevLast.code in 0x21..0x7E
        val nextAscii = nextFirst.code in 0x21..0x7E
        return prevAscii && nextAscii
    }

    fun chunkFixedAudioSegments(
        samples: FloatArray,
        sampleRate: Int = SAMPLE_RATE,
        chunkSeconds: Int = FALLBACK_CHUNK_SEC,
    ): List<Pair<Int, FloatArray>> {
        if (samples.isEmpty()) return emptyList()
        val chunkLen = (sampleRate.coerceAtLeast(1) * chunkSeconds.coerceAtLeast(1))
        val out = ArrayList<Pair<Int, FloatArray>>((samples.size + chunkLen - 1) / chunkLen)
        var start = 0
        while (start < samples.size) {
            val end = minOf(start + chunkLen, samples.size)
            out.add(start to samples.copyOfRange(start, end))
            start = end
        }
        return out
    }

    // ---- Offline OCR (PP-OCRv6 + RapidOrientation + SLANet-Plus ONNX Primary, ML Kit Fallback) ----

    private fun getOrCreateOcrRecognizerLocked(): TextRecognizer {
        ocrRecognizer?.let { return it }
        val created = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        ocrRecognizer = created
        return created
    }

    suspend fun pingOcr(context: Context? = appContext): OcrPingResult = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        try {
            val ctx = resolveContext(context)
            if (PpOcrV6Engine.hasBundledAssets(ctx)) {
                if (PpOcrV6Engine.isReady(ctx)) {
                    val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                    return@withContext OcrPingResult(ok = true, latencyMs = ms, statusText = "已就绪")
                }
            }
            ocrMutex.withLock {
                getOrCreateOcrRecognizerLocked()
                Unit
            }
            val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            OcrPingResult(ok = true, latencyMs = ms, statusText = "已就绪")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-OCR-PING-ERR", "离线识图初始化失败", t.message.orEmpty())
            OcrPingResult(ok = false, error = "未就绪", code = "OFFLINE_NOT_READY")
        }
    }

    suspend fun recognizeArgbImage(
        image: ArgbImage,
        includeLayout: Boolean = true,
        context: Context? = appContext,
    ): OfflineOcrResult = withContext(Dispatchers.IO) {
        val ctx = resolveContext(context)
        val res = PpOcrV6Engine.recognizeArgbImage(
            image = image,
            includeLayout = includeLayout,
            context = ctx,
        )
        OfflineOcrResult(
            text = res.text,
            lines = res.lines.map { it.text },
            elapsedMs = res.elapsedMs,
            layout = res.layout,
        )
    }

    private fun collectVisionBoxes(
        visionText: com.google.mlkit.vision.text.Text,
        yOffset: Int,
        allLinesOut: MutableList<String>,
        paragraphsOut: MutableList<String>,
        boxesOut: MutableList<OcrTextBox>,
    ) {
        val sortedBlocks = visionText.textBlocks.sortedWith(
            compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 })
        )
        for (block in sortedBlocks) {
            val blockLines = ArrayList<String>()
            val sortedLines = block.lines.sortedBy { it.boundingBox?.top ?: 0 }
            for (line in sortedLines) {
                val lineText = line.text.trim()
                if (lineText.isEmpty()) continue
                blockLines.add(lineText)
                val lBox = line.boundingBox
                val elems = line.elements.filter { it.text.isNotBlank() && it.boundingBox != null }
                    .sortedBy { it.boundingBox?.left ?: 0 }
                if (elems.size >= 2) {
                    val elemHeights = elems.map { (it.boundingBox!!.bottom - it.boundingBox!!.top).coerceAtLeast(8) }.sorted()
                    val medElemH = elemHeights[elemHeights.size / 2]
                    val splitGapPx = (medElemH * 1.65f).roundToInt().coerceAtLeast(18)
                    var curTexts = StringBuilder()
                    var curL = elems[0].boundingBox!!.left
                    var curT = elems[0].boundingBox!!.top
                    var curR = elems[0].boundingBox!!.right
                    var curB = elems[0].boundingBox!!.bottom
                    curTexts.append(elems[0].text.trim())

                    for (k in 1 until elems.size) {
                        val eb = elems[k].boundingBox!!
                        val gap = eb.left - curR
                        if (gap >= splitGapPx) {
                            boxesOut.add(
                                OcrTextBox(
                                    text = curTexts.toString().trim(),
                                    left = curL,
                                    top = curT + yOffset,
                                    right = curR,
                                    bottom = curB + yOffset,
                                )
                            )
                            curTexts = StringBuilder(elems[k].text.trim())
                            curL = eb.left
                            curT = eb.top
                            curR = eb.right
                            curB = eb.bottom
                        } else {
                            val prevLast = curTexts.lastOrNull()
                            val nextFirst = elems[k].text.trim().firstOrNull()
                            if (prevLast != null && nextFirst != null && needsSpaceJoin(prevLast, nextFirst)) {
                                curTexts.append(' ')
                            }
                            curTexts.append(elems[k].text.trim())
                            curL = minOf(curL, eb.left)
                            curT = minOf(curT, eb.top)
                            curR = maxOf(curR, eb.right)
                            curB = maxOf(curB, eb.bottom)
                        }
                    }
                    if (curTexts.isNotEmpty()) {
                        boxesOut.add(
                            OcrTextBox(
                                text = curTexts.toString().trim(),
                                left = curL,
                                top = curT + yOffset,
                                right = curR,
                                bottom = curB + yOffset,
                            )
                        )
                    }
                } else if (lBox != null) {
                    boxesOut.add(
                        OcrTextBox(
                            text = lineText,
                            left = lBox.left,
                            top = lBox.top + yOffset,
                            right = lBox.right,
                            bottom = lBox.bottom + yOffset,
                        )
                    )
                }
            }
            if (blockLines.isNotEmpty()) {
                allLinesOut.addAll(blockLines)
                paragraphsOut.add(blockLines.joinToString("\n"))
            }
        }
    }

    suspend fun recognizeImage(bitmap: Bitmap): OfflineOcrResult = withContext(Dispatchers.IO) {
        val ctx = resolveContext(appContext)
        if (PpOcrV6Engine.hasBundledAssets(ctx)) {
            val argb = ArgbImage.fromBitmap(bitmap)
            return@withContext recognizeArgbImage(
                image = argb,
                includeLayout = true,
                context = ctx,
            )
        }

        val t0 = System.nanoTime()
        val allLines = ArrayList<String>()
        val paragraphs = ArrayList<String>()
        val collectedBoxes = ArrayList<OcrTextBox>()

        ocrMutex.withLock {
            val recognizer = getOrCreateOcrRecognizerLocked()
            val shouldSlice = OcrPreprocessEngine.shouldSliceLongImage(bitmap.width, bitmap.height)
            if (!shouldSlice) {
                val visionText = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
                collectVisionBoxes(visionText, 0, allLines, paragraphs, collectedBoxes)
            } else {
                val intervals = ArrayList<Pair<Int, Int>>()
                var pos = 0
                while (pos < bitmap.height) {
                    val end = minOf(bitmap.height, pos + OcrPreprocessEngine.SLICE_WINDOW_PX)
                    intervals.add(pos to end)
                    if (end >= bitmap.height) break
                    pos += OcrPreprocessEngine.SLICE_STEP_PX
                }
                val cuts = List(max(0, intervals.size - 1)) { idx ->
                    0.5f * (intervals[idx + 1].first + intervals[idx].second).toFloat()
                }
                val candidates = ArrayList<SliceCandidate>()
                for ((sliceIdx, interval) in intervals.withIndex()) {
                    val sStart = interval.first
                    val sEnd = interval.second
                    val stripH = (sEnd - sStart).coerceAtLeast(1)
                    val stripBmp = Bitmap.createBitmap(bitmap, 0, sStart, bitmap.width, stripH)
                    try {
                        val visionText = Tasks.await(recognizer.process(InputImage.fromBitmap(stripBmp, 0)))
                        val sliceBoxes = ArrayList<OcrTextBox>()
                        collectVisionBoxes(
                            visionText = visionText,
                            yOffset = sStart,
                            allLinesOut = ArrayList(),
                            paragraphsOut = ArrayList(),
                            boxesOut = sliceBoxes,
                        )
                        for (b in sliceBoxes) {
                            val cy = 0.5f * (b.top + b.bottom)
                            val dTop = if (sliceIdx > 0) (cy - sStart.toFloat()) else Float.POSITIVE_INFINITY
                            val dBot = if (sliceIdx + 1 < intervals.size) (sEnd.toFloat() - cy) else Float.POSITIVE_INFINITY
                            val quad = listOf(
                                OcrPointF(b.left.toFloat(), b.top.toFloat()),
                                OcrPointF(b.right.toFloat(), b.top.toFloat()),
                                OcrPointF(b.right.toFloat(), b.bottom.toFloat()),
                                OcrPointF(b.left.toFloat(), b.bottom.toFloat()),
                            )
                            candidates.add(
                                SliceCandidate(
                                    minX = b.left.toFloat(),
                                    minY = b.top.toFloat(),
                                    maxX = b.right.toFloat(),
                                    maxY = b.bottom.toFloat(),
                                    box = quad,
                                    text = b.text,
                                    score = 0.9f,
                                    edgeDist = minOf(dTop, dBot),
                                    sliceIdx = sliceIdx,
                                )
                            )
                        }
                    } finally {
                        if (stripBmp !== bitmap) {
                            runCatching { stripBmp.recycle() }
                        }
                    }
                }
                val deduped = OcrPreprocessEngine.deduplicateSeamCandidates(
                    candidates = candidates,
                    cuts = cuts,
                    vertical = true,
                    overlapPx = OcrPreprocessEngine.SLICE_OVERLAP_PX,
                )
                val lineItems = deduped.map { c ->
                    OcrLineItem(
                        text = c.text,
                        score = c.score,
                        box = c.box,
                        left = c.minX.toInt(),
                        top = c.minY.toInt(),
                        right = c.maxX.toInt().coerceAtLeast(c.minX.toInt() + 1),
                        bottom = c.maxY.toInt().coerceAtLeast(c.minY.toInt() + 1),
                    )
                }
                val (ordered, joinedTxt) = OcrPreprocessEngine.sortLinesReadingOrder(lineItems)
                for (ln in ordered) {
                    allLines.add(ln.text)
                    collectedBoxes.add(ln.toTextBox())
                }
                if (joinedTxt.isNotEmpty()) {
                    paragraphs.add(joinedTxt)
                }
            }
        }

        val gridRules = if (collectedBoxes.size >= 4) {
            OcrLayoutEngine.detectGridRulesFromBitmap(bitmap)
        } else {
            DetectedGridRules()
        }
        val layoutResult = if (collectedBoxes.isNotEmpty()) {
            OcrLayoutEngine.analyzeLayout(collectedBoxes, gridRules)
        } else {
            null
        }

        val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        val joined = paragraphs.joinToString("\n\n").trim()
        OfflineOcrResult(
            text = joined,
            lines = allLines,
            elapsedMs = elapsedMs,
            layout = layoutResult,
        )
    }

    suspend fun recognizeBytes(
        bytes: ByteArray,
        mime: String = "image/png",
        format: String = "text",
        context: Context? = appContext,
    ): OcrRecognizeResult = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) {
            return@withContext OcrRecognizeResult(ok = false, error = "图片数据无效", code = "INVALID_IMAGE")
        }
        val isPdf = mime.trim().equals("application/pdf", ignoreCase = true) ||
            (bytes.size >= 5 &&
                bytes[0] == '%'.code.toByte() &&
                bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'D'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[4] == '-'.code.toByte())

        if (isPdf) {
            return@withContext recognizePdfBytesOffline(bytes, context, format)
        }

        var decoded: Bitmap? = null
        try {
            decoded = decodeOrientedBitmap(bytes)
                ?: return@withContext OcrRecognizeResult(ok = false, error = "图片格式不支持", code = "BAD_REQUEST")
            val res = recognizeImage(decoded)
            val normFmt = format.trim().lowercase()
            val formatted = when (normFmt) {
                "table" -> res.layout?.tableMarkdown?.ifBlank {
                    res.layout.richMarkdown.ifBlank { res.text }
                } ?: res.text
                "markdown" -> res.layout?.richMarkdown?.ifBlank { res.text } ?: res.text
                else -> res.text
            }
            OcrRecognizeResult(ok = true, text = formatted, elapsedMs = res.elapsedMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-OCR-ERR", "离线识图失败", t.message.orEmpty())
            OcrRecognizeResult(ok = false, error = "识别失败", code = "OFFLINE_OCR_ERROR")
        } finally {
            decoded?.let { runCatching { it.recycle() } }
        }
    }

    private suspend fun recognizePdfBytesOffline(
        pdfBytes: ByteArray,
        context: Context?,
        format: String = "text",
    ): OcrRecognizeResult {
        val t0 = System.nanoTime()
        val normFmt = format.trim().lowercase()
        val baseDir = resolveContext(context)?.cacheDir ?: File(System.getProperty("java.io.tmpdir", "."))
        baseDir.mkdirs()
        val tmpPdf = File(baseDir, "rn_ocr_${UUID.randomUUID().toString().replace("-", "")}.pdf")
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        return try {
            FileOutputStream(tmpPdf).use { it.write(pdfBytes) }
            pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val totalPages = renderer.pageCount.coerceAtMost(MAX_DIRECT_PDF_OCR_PAGES)
            val pageTexts = ArrayList<String>(totalPages)
            for (pageIdx in 0 until totalPages) {
                var pageBmp: Bitmap? = null
                val pageText = renderer.openPage(pageIdx).use { page ->
                    val maxDim = PDF_OCR_RENDER_MAX_DIM
                    val srcLong = max(page.width, page.height).coerceAtLeast(1)
                    val scale = if (srcLong < maxDim) {
                        (maxDim.toFloat() / srcLong.toFloat()).coerceAtMost(4.0f)
                    } else {
                        maxDim.toFloat() / srcLong.toFloat()
                    }
                    val targetW = (page.width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (page.height * scale).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    pageBmp = bmp
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val res = recognizeImage(bmp)
                    when (normFmt) {
                        "table" -> res.layout?.tableMarkdown?.ifBlank {
                            res.layout.richMarkdown.ifBlank { res.text }
                        } ?: res.text
                        "markdown" -> res.layout?.richMarkdown?.ifBlank { res.text } ?: res.text
                        else -> res.text
                    }
                }
                pageBmp?.let { runCatching { it.recycle() } }
                if (pageText.isNotBlank()) {
                    pageTexts.add(pageText.trim())
                }
            }
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            OcrRecognizeResult(
                ok = true,
                text = pageTexts.joinToString("\n\n"),
                elapsedMs = elapsedMs,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-PDF-OCR-ERR", "离线 PDF 识图失败", t.message.orEmpty())
            OcrRecognizeResult(ok = false, error = "识别失败", code = "OFFLINE_OCR_ERROR")
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            runCatching { tmpPdf.delete() }
        }
    }

    private fun decodeOrientedBitmap(rawBytes: ByteArray): Bitmap? {
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val longEdge = max(bounds.outWidth, bounds.outHeight)
        val isLongStrip = OcrPreprocessEngine.shouldSliceLongImage(bounds.outWidth, bounds.outHeight)
        val maxTargetLong = if (isLongStrip) OcrPreprocessEngine.SLICE_MAX_LONG_SIDE else 3840
        var inSample = 1
        while (
            longEdge / inSample > maxTargetLong ||
            (bounds.outWidth.toLong() / inSample) * (bounds.outHeight.toLong() / inSample) > 36_000_000L
        ) {
            inSample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = inSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val rawBmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return rawBmp
        }
        val rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true)
        if (rotated !== rawBmp) {
            runCatching { rawBmp.recycle() }
        }
        return rotated
    }

    // ---- Offline Mandarin ASR (Sherpa-ONNX v2.0.3 Paraformer + Silero VAD) ----

    fun hasBundledAsrAssets(context: Context? = appContext): Boolean {
        val ctx = resolveContext(context) ?: return false
        return try {
            val names = ctx.assets.list(ASR_ASSET_DIR)?.toSet().orEmpty()
            "model.int8.onnx" in names &&
                "tokens.txt" in names &&
                "silero_vad.int8.onnx" in names
        } catch (_: Throwable) {
            false
        }
    }

    private fun ensureAsrEnginesLocked(ctx: Context): Pair<OfflineRecognizer, Vad> {
        val existingRec = asrRecognizer
        val existingVad = sileroVad
        if (existingRec != null && existingVad != null) {
            return existingRec to existingVad
        }
        val recognizer = existingRec ?: OfflineRecognizer(
            assetManager = ctx.assets,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = ASR_MODEL_ASSET,
                        language = "",
                        useInverseTextNormalization = true,
                    ),
                    tokens = ASR_TOKENS_ASSET,
                    numThreads = 2,
                    provider = "cpu",
                ),
            ),
        )
        asrRecognizer = recognizer

        val vad = existingVad ?: Vad(
            assetManager = ctx.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = VAD_MODEL_ASSET,
                    minSilenceDuration = 0.35f,
                    minSpeechDuration = 0.25f,
                    maxSpeechDuration = 12.0f,
                ),
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
            ),
        )
        sileroVad = vad
        return recognizer to vad
    }

    suspend fun pingVoice(context: Context? = appContext): VoicePingResult = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val ctx = resolveContext(context)
            ?: return@withContext VoicePingResult(ok = false, error = "未就绪", code = "ERR_NO_CONTEXT")
        if (!hasBundledAsrAssets(ctx)) {
            return@withContext VoicePingResult(ok = false, error = "未就绪", code = "ERR_OFFLINE_ASSETS")
        }
        val asrReady = asrMutex.withLock {
            runCatching { ensureAsrEnginesLocked(ctx) }.isSuccess
        }
        val mtReady = OfflineMtEngine.isReady(ctx)
        if (!asrReady || !mtReady) {
            return@withContext VoicePingResult(ok = false, error = "未就绪", code = "ERR_OFFLINE_ASSETS")
        }
        val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        VoicePingResult(ok = true, latencyMs = ms, statusText = "已就绪")
    }

    suspend fun transcribeAudio(
        context: Context? = appContext,
        audioBytes: ByteArray,
        lang: String = "zh",
        mime: String = "audio/mp4",
    ): VoiceTranscribeResult = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val cleanLang = lang.trim().lowercase().ifBlank { "zh" }
        if (audioBytes.isEmpty()) {
            return@withContext VoiceTranscribeResult(
                ok = false,
                language = cleanLang,
                error = "录音数据为空",
                code = "ERR_EMPTY",
            )
        }
        val ctx = resolveContext(context)
            ?: return@withContext VoiceTranscribeResult(
                ok = false,
                language = cleanLang,
                error = "离线引擎未就绪",
                code = "ERR_NO_CONTEXT",
            )
        if (!hasBundledAsrAssets(ctx)) {
            return@withContext VoiceTranscribeResult(
                ok = false,
                language = cleanLang,
                error = "离线语音包未就绪",
                code = "ERR_OFFLINE_ASSETS",
            )
        }

        val samples = try {
            AudioPcmDecoder.decodeBytes(
                audioBytes = audioBytes,
                context = ctx,
                mimeHint = mime,
                targetSampleRate = SAMPLE_RATE,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-ASR-DEC-ERR", "本地音频解码失败", t.message.orEmpty())
            return@withContext VoiceTranscribeResult(
                ok = false,
                language = cleanLang,
                error = "音频格式不支持",
                code = "ERR_DECODE",
            )
        }

        if (samples.isEmpty()) {
            return@withContext VoiceTranscribeResult(
                ok = false,
                language = cleanLang,
                error = "未识别到语音内容",
                code = "ERR_EMPTY_AUDIO",
            )
        }

        val durationSec = samples.size.toDouble() / SAMPLE_RATE.toDouble()

        try {
            asrMutex.withLock {
                val (recognizer, vad) = ensureAsrEnginesLocked(ctx)

                vad.reset()
                vad.clear()

                val detectedChunks = ArrayList<Pair<Int, FloatArray>>()
                var offset = 0
                while (offset < samples.size) {
                    val end = minOf(offset + VAD_WINDOW_SAMPLES, samples.size)
                    val window = if (end - offset == VAD_WINDOW_SAMPLES) {
                        samples.copyOfRange(offset, end)
                    } else {
                        FloatArray(VAD_WINDOW_SAMPLES).also { padded ->
                            System.arraycopy(samples, offset, padded, 0, end - offset)
                        }
                    }
                    vad.acceptWaveform(window)
                    while (!vad.empty()) {
                        val seg = vad.front()
                        vad.pop()
                        if (seg.samples.isNotEmpty()) {
                            detectedChunks.add(seg.start.toInt() to seg.samples)
                        }
                    }
                    offset = end
                }
                vad.flush()
                while (!vad.empty()) {
                    val seg = vad.front()
                    vad.pop()
                    if (seg.samples.isNotEmpty()) {
                        detectedChunks.add(seg.start.toInt() to seg.samples)
                    }
                }
                vad.reset()
                vad.clear()

                val chunks = if (detectedChunks.isNotEmpty()) {
                    detectedChunks
                } else {
                    chunkFixedAudioSegments(samples, SAMPLE_RATE, FALLBACK_CHUNK_SEC)
                }

                val segments = ArrayList<TranscriptSegment>(chunks.size)
                val fullParts = ArrayList<String>(chunks.size)

                for ((startSample, segSamples) in chunks) {
                    if (segSamples.isEmpty()) continue
                    val stream = recognizer.createStream()
                    val segText = try {
                        stream.acceptWaveform(segSamples, SAMPLE_RATE)
                        recognizer.decode(stream)
                        cleanSenseVoiceText(recognizer.getResult(stream).text)
                    } finally {
                        runCatching { stream.release() }
                    }
                    if (segText.isNotEmpty()) {
                        val startSec = (startSample.toDouble() / SAMPLE_RATE.toDouble())
                            .coerceIn(0.0, durationSec)
                        val endSec = ((startSample + segSamples.size).toDouble() / SAMPLE_RATE.toDouble())
                            .coerceIn(startSec, maxOf(startSec, durationSec))
                        val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
                        val endMs = (endSec * 1000.0).toLong().coerceAtLeast(startMs)
                        segments.add(
                            TranscriptSegment(
                                startMs = startMs,
                                endMs = endMs,
                                text = segText,
                            )
                        )
                        fullParts.add(segText)
                    }
                }

                val annotatedSegments = OfflineVoicePlusEngine.annotateSpeakersIfAvailable(
                    context = ctx,
                    samples16k = samples,
                    segments = segments,
                )
                val formattedText = OfflineVoicePlusEngine.formatTranscriptWithSpeakers(
                    segments = annotatedSegments,
                    fallbackPlain = fullParts.joinToString(" ").trim(),
                )

                val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                VoiceTranscribeResult(
                    ok = true,
                    text = formattedText,
                    segments = annotatedSegments,
                    durationSec = durationSec,
                    language = cleanLang,
                    elapsedMs = elapsedMs,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-ASR-ERR", "离线转写失败", t.message.orEmpty())
            VoiceTranscribeResult(
                ok = false,
                durationSec = durationSec,
                language = cleanLang,
                error = "转写失败",
                code = "ERR_OFFLINE_ASR",
            )
        }
    }

    // ---- Direct-Loaded Bundled 4-Language Neural Translation ----

    suspend fun areTranslationModelsCached(): Boolean = true

    suspend fun preloadTranslationModels(
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): Boolean {
        onProgress?.invoke(1, 1)
        return true
    }

    suspend fun preloadAllModels(
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): Boolean = preloadTranslationModels(onProgress)

    suspend fun translateText(
        text: String,
        targetLang: String,
        sourceLang: String = "auto",
        context: Context? = appContext,
        overrideModelsRootDir: File? = null,
    ): VoiceTranslateResult = withContext(Dispatchers.IO) {
        val normalizedInput = text.replace("\r\n", "\n").replace('\r', '\n')
        if (normalizedInput.isBlank()) {
            return@withContext VoiceTranslateResult(
                ok = false,
                error = "待翻译内容为空",
                code = "ERR_EMPTY",
            )
        }

        val cleanTarget = mapMlKitLanguage(targetLang)
            ?: return@withContext VoiceTranslateResult(
                ok = false,
                error = "不支持的目标语言",
                code = "ERR_LANG",
            )

        val cleanSourceRaw = sourceLang.trim().lowercase().ifBlank { "auto" }
        val detectedOrMapped = if (cleanSourceRaw == "auto") {
            detectLanguage(normalizedInput)
        } else {
            mapMlKitLanguage(cleanSourceRaw) ?: detectLanguage(normalizedInput)
        }
        val resolvedSource = mapMlKitLanguage(detectedOrMapped) ?: "zh"

        if (resolvedSource == cleanTarget) {
            return@withContext VoiceTranslateResult(
                ok = true,
                text = normalizedInput.trim(),
                sourceLang = resolvedSource,
                targetLang = cleanTarget,
            )
        }

        try {
            val ctx = resolveContext(context)
            val lines = normalizedInput.split('\n')
            val outLines = ArrayList<String>(lines.size)
            val chunkJoiner = if (cleanTarget == "en" || cleanTarget == "ko") " " else ""

            translateMutex.withLock {
                for (rawLine in lines) {
                    if (rawLine.isBlank()) {
                        outLines.add("")
                        continue
                    }
                    val leadingWs = rawLine.takeWhile { it == ' ' || it == '\t' || it == '\u3000' }
                    val chunks = chunkSentences(rawLine.trim(), MAX_SENTENCE_CHUNK_CHARS)
                    if (chunks.isEmpty()) {
                        outLines.add("")
                        continue
                    }
                    val translatedChunks = ArrayList<String>(chunks.size)
                    for (chunk in chunks) {
                        val tr = OfflineMtEngine.translateSentence(
                            context = ctx,
                            text = chunk,
                            sourceLang = resolvedSource,
                            targetLang = cleanTarget,
                            overrideModelsRootDir = overrideModelsRootDir,
                        ).trim()
                        if (tr.isNotEmpty()) {
                            translatedChunks.add(tr)
                        }
                    }
                    outLines.add(leadingWs + translatedChunks.joinToString(chunkJoiner))
                }
            }

            val finalOut = outLines.joinToString("\n").trim()
            if (finalOut.isEmpty()) {
                VoiceTranslateResult(
                    ok = false,
                    sourceLang = resolvedSource,
                    targetLang = cleanTarget,
                    error = "翻译失败",
                    code = "ERR_OFFLINE_TRANSLATE",
                )
            } else {
                VoiceTranslateResult(
                    ok = true,
                    text = finalOut,
                    sourceLang = resolvedSource,
                    targetLang = cleanTarget,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-TR-ERR", "离线翻译失败", t.message.orEmpty())
            VoiceTranslateResult(
                ok = false,
                sourceLang = resolvedSource,
                targetLang = cleanTarget,
                error = "翻译失败",
                code = "ERR_OFFLINE_TRANSLATE",
            )
        }
    }
}
