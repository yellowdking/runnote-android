package com.yellowdking.runnote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.offline.ArgbImage
import com.yellowdking.runnote.core.offline.OcrLayoutEngine
import com.yellowdking.runnote.core.offline.OcrLineItem
import com.yellowdking.runnote.core.offline.OcrPointF
import com.yellowdking.runnote.core.offline.OcrPreprocessEngine
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.offline.PpOcrV6Engine
import com.yellowdking.runnote.core.offline.SlanetTableEngine
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class OcrPingResult(
    val ok: Boolean,
    val latencyMs: Int = 0,
    val statusText: String = "",
    val error: String = "",
    val code: String = "",
)

data class OcrRecognizeResult(
    val ok: Boolean,
    val text: String = "",
    val elapsedMs: Int = 0,
    val error: String = "",
    val code: String = "",
)

/**
 * 100% pure on-device OCR client routing all image, table/formula layout, and PDF multi-zone
 * recognition directly to [OfflineAiEngine] without any remote network requests.
 */
object OcrClient {
    const val MAX_RAW_UPLOAD_BYTES: Int = 15 * 1024 * 1024
    const val MAX_DIRECT_PDF_BATCH_BYTES: Long = 9_961_472L
    const val MAX_PAGES_PER_PDF_BATCH: Int = 10
    const val PDF_ZONES_RENDER_MAX_DIM: Int = 2600

    private val autoIndexMutex = Mutex()

    suspend fun ping(
        @Suppress("UNUSED_PARAMETER") config: OcrConfig = OcrConfig(),
    ): OcrPingResult = OfflineAiEngine.pingOcr()

    suspend fun fetchCapabilities(
        @Suppress("UNUSED_PARAMETER") config: OcrConfig = OcrConfig(),
    ): Set<String> = emptySet()

    internal fun parseZonesJsonBatch(
        decoded: String,
        batchPages: List<Int>,
    ): List<PageZonePiece> = OcrImagePreprocess.parseZonesJsonBatch(decoded, batchPages)

    private suspend fun recognizeAllZonesOnPageBitmap(
        fullBmp: Bitmap,
        zones: PdfZonesConfig,
        pageNum: Int,
        isLandscapeHint: Boolean,
        context: Context? = null,
    ): PageZonePiece {
        val ctx = OfflineAiEngine.resolveContext(context)
        if (PpOcrV6Engine.hasBundledAssets(ctx)) {
            val pageArgb = ArgbImage.fromBitmap(fullBmp)
            val pageRes = PpOcrV6Engine.recognizeArgbImage(
                image = pageArgb,
                autoOrient = true,
                preprocess = true,
                enableSlice = false,
                includeLayout = false,
                pageNum = pageNum,
                context = ctx,
            )
            val upright = pageRes.uprightImage
            val upW = upright.width
            val upH = upright.height
            val effLandscape = if (pageRes.angleApplied == 90 || pageRes.angleApplied == 270) {
                upW > upH * 1.05
            } else {
                isLandscapeHint
            }

            fun resolvePixelBounds(rect: NormalizedRect?): IntArray? {
                if (rect == null) return null
                val c = rect.forDisplayPage(pageNum, zones.mirrorEven, effLandscape).clamped()
                val x1 = (c.x * upW).roundToInt().coerceIn(0, upW - 1)
                val y1 = (c.y * upH).roundToInt().coerceIn(0, upH - 1)
                val x2 = (x1 + (c.width * upW).roundToInt()).coerceIn(x1 + 1, upW)
                val y2 = (y1 + (c.height * upH).roundToInt()).coerceIn(y1 + 1, upH)
                return intArrayOf(x1, y1, x2, y2)
            }

            val rMain = resolvePixelBounds(zones.main)
            val rHdr = resolvePixelBounds(zones.header)
            val rFtr = resolvePixelBounds(zones.footer)

            fun inBounds(b: IntArray?, cx: Float, cy: Float): Boolean =
                b != null && cx >= b[0].toFloat() && cx <= b[2].toFloat() &&
                    cy >= b[1].toFloat() && cy <= b[3].toFloat()

            val bMain = ArrayList<OcrLineItem>()
            val bHdr = ArrayList<OcrLineItem>()
            val bFtr = ArrayList<OcrLineItem>()
            for (ln in pageRes.uprightLines) {
                val cx = 0.5f * (ln.left + ln.right)
                val cy = 0.5f * (ln.top + ln.bottom)
                when {
                    inBounds(rMain, cx, cy) -> bMain.add(ln)
                    inBounds(rHdr, cx, cy) -> bHdr.add(ln)
                    inBounds(rFtr, cx, cy) -> bFtr.add(ln)
                }
            }

            val (ordMain, mText) = OcrPreprocessEngine.sortLinesReadingOrder(bMain)
            val (_, hText) = OcrPreprocessEngine.sortLinesReadingOrder(bHdr, enableXyCut = false)
            val (_, fText) = OcrPreprocessEngine.sortLinesReadingOrder(bFtr, enableXyCut = false)

            val mMd = if (ordMain.isNotEmpty() && rMain != null) {
                val rx1 = rMain[0]
                val ry1 = rMain[1]
                val rw = (rMain[2] - rx1).coerceAtLeast(1)
                val rh = (rMain[3] - ry1).coerceAtLeast(1)
                val mainCrop = upright.crop(rx1, ry1, rw, rh)
                val shiftedMain = ordMain.map { ln ->
                    val sBox = ln.box.map { pt ->
                        OcrPointF(
                            x = (pt.x - rx1.toFloat()).coerceIn(0f, rw.toFloat()),
                            y = (pt.y - ry1.toFloat()).coerceIn(0f, rh.toFloat()),
                        )
                    }
                    ln.copy(
                        box = sBox,
                        left = (ln.left - rx1).coerceIn(0, max(0, rw - 1)),
                        top = (ln.top - ry1).coerceIn(0, max(0, rh - 1)),
                        right = (ln.right - rx1).coerceIn(1, rw),
                        bottom = (ln.bottom - ry1).coerceIn(1, rh),
                    )
                }
                val gridRules = OcrLayoutEngine.detectGridRulesFromArgb(
                    mainCrop.pixels,
                    mainCrop.width,
                    mainCrop.height,
                )
                val layout = SlanetTableEngine.analyzePageLayoutWithSlanet(
                    uprightImage = mainCrop,
                    orderedLines = shiftedMain,
                    plainReadingText = mText,
                    gridRules = gridRules,
                    context = ctx,
                )
                layout.richMarkdown.ifBlank { mText }
            } else {
                mText
            }

            return PageZonePiece(
                origPage = pageNum,
                origEndPage = pageNum,
                mainText = mText,
                mainMarkdown = mMd,
                headerText = hText,
                footerText = fText,
            )
        }

        var mText = ""
        var mMd = ""
        var hText = ""
        var fText = ""
        if (zones.main != null) {
            val (txt, md) = recognizeZoneFromPageBitmap(
                fullBmp = fullBmp,
                zoneRect = zones.main,
                pageNum = pageNum,
                mirrorEven = zones.mirrorEven,
                isLandscape = isLandscapeHint,
                includeMarkdown = true,
            )
            mText = txt
            mMd = md
        }
        if (zones.header != null) {
            val (txt, _) = recognizeZoneFromPageBitmap(
                fullBmp = fullBmp,
                zoneRect = zones.header,
                pageNum = pageNum,
                mirrorEven = zones.mirrorEven,
                isLandscape = isLandscapeHint,
                includeMarkdown = false,
            )
            hText = txt
        }
        if (zones.footer != null) {
            val (txt, _) = recognizeZoneFromPageBitmap(
                fullBmp = fullBmp,
                zoneRect = zones.footer,
                pageNum = pageNum,
                mirrorEven = zones.mirrorEven,
                isLandscape = isLandscapeHint,
                includeMarkdown = false,
            )
            fText = txt
        }
        return PageZonePiece(
            origPage = pageNum,
            origEndPage = pageNum,
            mainText = mText,
            mainMarkdown = mMd,
            headerText = hText,
            footerText = fText,
        )
    }

    private suspend fun recognizeZoneFromPageBitmap(
        fullBmp: Bitmap,
        zoneRect: NormalizedRect,
        pageNum: Int,
        mirrorEven: Boolean,
        isLandscape: Boolean,
        includeMarkdown: Boolean,
    ): Pair<String, String> {
        val c = zoneRect.forDisplayPage(pageNum, mirrorEven, isLandscape).clamped()
        val x = (c.x * fullBmp.width).roundToInt().coerceIn(0, fullBmp.width - 1)
        val y = (c.y * fullBmp.height).roundToInt().coerceIn(0, fullBmp.height - 1)
        val w = (c.width * fullBmp.width).roundToInt().coerceIn(1, fullBmp.width - x)
        val h = (c.height * fullBmp.height).roundToInt().coerceIn(1, fullBmp.height - y)
        val cropBmp: Bitmap? = if (x == 0 && y == 0 && w == fullBmp.width && h == fullBmp.height) {
            fullBmp
        } else {
            Bitmap.createBitmap(fullBmp, x, y, w, h)
        }
        val validCrop = cropBmp ?: return "" to ""
        return try {
            val res = OfflineAiEngine.recognizeImage(validCrop)
            val txt = res.text
            val md = if (includeMarkdown) {
                res.layout?.richMarkdown?.ifBlank { txt } ?: txt
            } else {
                txt
            }
            txt to md
        } finally {
            if (validCrop !== fullBmp) {
                runCatching { validCrop.recycle() }
            }
        }
    }

    /**
     * Recognizes PDF multi-zone text & markdown 100% locally on device from raw [pdfBytes]
     * using Android [PdfRenderer] + [NormalizedRect] cropping + [OfflineAiEngine].
     */
    suspend fun recognizePdfBytesZones(
        pdfBytes: ByteArray,
        totalPages: Int = 0,
        zones: PdfZonesConfig,
        @Suppress("UNUSED_PARAMETER") config: OcrConfig = OcrConfig(),
        onProgress: ((Int, Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
        context: Context? = null,
    ): MultiZoneRecognizeResult = withContext(Dispatchers.IO) {
        if (pdfBytes.isEmpty()) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "文件为空", code = "INVALID_IMAGE")
        }
        if (pdfBytes.size > MAX_RAW_UPLOAD_BYTES) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "文件体积过大", code = "PAYLOAD_TOO_LARGE")
        }
        if (zones.activeZoneCount == 0) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "请至少启用一个识别区域", code = "NO_ZONES")
        }
        if (totalPages > 0) {
            try {
                DocumentCropEngine.parsePageSelection(zones.pageRangeSpec, totalPages)
            } catch (e: IllegalArgumentException) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = e.message ?: "页码范围无效", code = "BAD_PAGES")
            }
        }

        val baseDir = OfflineAiEngine.resolveContext(context)?.cacheDir
            ?: File(System.getProperty("java.io.tmpdir", "."))
        baseDir.mkdirs()
        val tmpPdf = File(baseDir, "rn_pdf_zones_${UUID.randomUUID().toString().replace("-", "")}.pdf")
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null

        try {
            FileOutputStream(tmpPdf).use { it.write(pdfBytes) }
            pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY)
                ?: return@withContext MultiZoneRecognizeResult(
                    ok = false,
                    error = "离线引擎未就绪",
                    code = "OFFLINE_NOT_READY",
                )
            renderer = PdfRenderer(pfd)
            val actualPages = renderer.pageCount
            if (actualPages <= 0) {
                return@withContext MultiZoneRecognizeResult(
                    ok = false,
                    error = "无法读取 PDF",
                    code = "OFFLINE_NOT_READY",
                )
            }

            val selectedPages = try {
                DocumentCropEngine.parsePageSelection(zones.pageRangeSpec, actualPages)
            } catch (e: IllegalArgumentException) {
                return@withContext MultiZoneRecognizeResult(ok = false, error = e.message ?: "页码范围无效", code = "BAD_PAGES")
            }

            val pieces = ArrayList<PageZonePiece>(selectedPages.size)
            onProgress?.invoke(0, selectedPages.size)

            for ((idx, pageNum) in selectedPages.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (isCancelled?.invoke() == true) {
                    return@withContext MultiZoneRecognizeResult(ok = false, error = "已取消", code = "CANCELLED")
                }

                var pageBmp: Bitmap? = null
                var isLandscape = false
                renderer.openPage(pageNum - 1).use { page ->
                    val pw = max(1, page.width)
                    val ph = max(1, page.height)
                    isLandscape = pw > ph * 1.05
                    val scale = (PDF_ZONES_RENDER_MAX_DIM.toFloat() / max(pw, ph).toFloat()).coerceIn(0.5f, 4.0f)
                    val bmpW = max(1, (pw * scale).roundToInt())
                    val bmpH = max(1, (ph * scale).roundToInt())
                    val created: Bitmap? = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    if (created != null) {
                        created.eraseColor(Color.WHITE)
                        page.render(created, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        pageBmp = created
                    }
                }

                val fullBmp = pageBmp ?: return@withContext MultiZoneRecognizeResult(
                    ok = false,
                    error = "离线引擎未就绪",
                    code = "OFFLINE_NOT_READY",
                )

                try {
                    pieces.add(
                        recognizeAllZonesOnPageBitmap(
                            fullBmp = fullBmp,
                            zones = zones,
                            pageNum = pageNum,
                            isLandscapeHint = isLandscape,
                            context = context,
                        )
                    )
                } finally {
                    runCatching { fullBmp.recycle() }
                }
                onProgress?.invoke(idx + 1, selectedPages.size)
            }

            DocumentCropEngine.assembleMultiZonePages(
                pieces = pieces,
                hasHeaderZone = zones.header != null,
                hasFooterZone = zones.footer != null,
            ).copy(processedPages = selectedPages.size)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-PDF-ZONES-ERR", "本地 PDF 分区识图失败", t.message.orEmpty())
            MultiZoneRecognizeResult(ok = false, error = "识别失败", code = "OFFLINE_OCR_ERROR")
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            runCatching { tmpPdf.delete() }
        }
    }

    /**
     * Full local PDF Multi-Zone orchestrator backed by [PdfPreviewSession] (supports 100+ MB local PDFs
     * single-page-at-a-time without loading the full PDF into memory).
     */
    suspend fun recognizePdfZones(
        pdfSession: PdfPreviewSession,
        zones: PdfZonesConfig,
        @Suppress("UNUSED_PARAMETER") config: OcrConfig = OcrConfig(),
        onProgress: ((Int, Int) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): MultiZoneRecognizeResult = withContext(Dispatchers.IO) {
        if (zones.activeZoneCount == 0) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = "请至少启用一个识别区域", code = "NO_ZONES")
        }

        val selectedPages = try {
            DocumentCropEngine.parsePageSelection(zones.pageRangeSpec, pdfSession.pageCount)
        } catch (e: IllegalArgumentException) {
            return@withContext MultiZoneRecognizeResult(ok = false, error = e.message ?: "页码范围无效", code = "BAD_PAGES")
        }

        val pieces = ArrayList<PageZonePiece>(selectedPages.size)
        onProgress?.invoke(0, selectedPages.size)

        try {
            for ((idx, pageNum) in selectedPages.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (isCancelled?.invoke() == true) {
                    return@withContext MultiZoneRecognizeResult(ok = false, error = "已取消", code = "CANCELLED")
                }

                val (fullBmp, isLandscape) = pdfSession.renderPageBitmap(pageNum - 1, maxDim = PDF_ZONES_RENDER_MAX_DIM)
                try {
                    pieces.add(
                        recognizeAllZonesOnPageBitmap(
                            fullBmp = fullBmp,
                            zones = zones,
                            pageNum = pageNum,
                            isLandscapeHint = isLandscape,
                        )
                    )
                } finally {
                    runCatching { fullBmp.recycle() }
                }
                onProgress?.invoke(idx + 1, selectedPages.size)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DiagLogger.record("OFFLINE-PDF-ZONES-ERR", "本地 PDF 分区识图失败", t.message.orEmpty())
            return@withContext MultiZoneRecognizeResult(ok = false, error = "识别失败", code = "OFFLINE_OCR_ERROR")
        }

        DocumentCropEngine.assembleMultiZonePages(
            pieces = pieces,
            hasHeaderZone = zones.header != null,
            hasFooterZone = zones.footer != null,
        ).copy(processedPages = selectedPages.size)
    }

    suspend fun enqueueAutoIndex(
        imageBytes: ByteArray,
        mime: String = "image/png",
        config: OcrConfig = OcrConfig(),
        context: Context? = null,
    ): OcrRecognizeResult = autoIndexMutex.withLock {
        recognizeBytes(
            imageBytes = imageBytes,
            mime = mime,
            config = config,
            format = "text",
            context = context,
        )
    }

    suspend fun recognizeBytes(
        imageBytes: ByteArray,
        mime: String = "image/png",
        @Suppress("UNUSED_PARAMETER") config: OcrConfig = OcrConfig(),
        format: String = "text",
        context: Context? = null,
    ): OcrRecognizeResult {
        if (imageBytes.isEmpty()) {
            return OcrRecognizeResult(ok = false, error = "图片数据无效", code = "INVALID_IMAGE")
        }
        if (imageBytes.size > MAX_RAW_UPLOAD_BYTES) {
            return OcrRecognizeResult(ok = false, error = "文件体积过大", code = "PAYLOAD_TOO_LARGE")
        }
        return OfflineAiEngine.recognizeBytes(
            bytes = imageBytes,
            mime = mime,
            format = format,
            context = context,
        )
    }

    internal fun isPdfPayload(rawBytes: ByteArray, mime: String): Boolean =
        OcrImagePreprocess.isPdfPayload(rawBytes, mime)

    internal fun isRotated90Or270(orientation: Int): Boolean =
        OcrImagePreprocess.isRotated90Or270(orientation)

    internal fun isLongScreenshotDims(width: Int, height: Int): Boolean =
        OcrImagePreprocess.isLongScreenshotDims(width, height)

    internal fun computeTargetOcrScale(orientedW: Int, orientedH: Int): Float =
        OcrImagePreprocess.computeTargetOcrScale(orientedW, orientedH)

    fun isLongScreenshot(rawBytes: ByteArray): Boolean =
        OcrImagePreprocess.isLongScreenshot(rawBytes)

    internal fun preprocessImageForOcr(rawBytes: ByteArray, mime: String): Pair<ByteArray, String> =
        OcrImagePreprocess.preprocessImageForOcr(rawBytes, mime)
}
