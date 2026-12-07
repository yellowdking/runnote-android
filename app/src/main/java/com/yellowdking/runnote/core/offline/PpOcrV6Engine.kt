package com.yellowdking.runnote.core.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.yellowdking.runnote.core.diag.DiagLogger
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PpOcrPageResult(
    val text: String,
    val lines: List<OcrLineItem>,
    val uprightImage: ArgbImage,
    val uprightLines: List<OcrLineItem>,
    val angleApplied: Int,
    val layout: OcrLayoutResult,
    val elapsedMs: Int,
)

/**
 * Pure-JVM + Android ONNX Runtime PP-OCRv6 + RapidOrientation + SLANet-Plus OCR pipeline:
 * 1. Whole-page `0°/90°/180°/270°` orientation classification (`rapid_orientation.onnx`).
 * 2. Adaptive preprocessing (alpha compositing, dark-mode auto-inversion, grayish/shadowed camera
 *    illumination & contrast enhancement, fine-angle baseline deskew, small-crop upscaling, white padding).
 * 3. Overlapped `2048px / 256px` long-screenshot slicing with seam-band IoU/containment/edit-similarity deduplication.
 * 4. PP-OCRv6 DBNet text detection (`PP-OCRv6_det_small.onnx`) with iterative BFS, Monotone-Chain convex hull,
 *    Rotating Calipers oriented boxes, analytical unclip (`1.85`), and oriented bilinear cropping.
 * 5. Text-line `0°/180°` orientation classifier (`ch_PP-LCNet_x0_25_textline_ori_cls_mobile.onnx`).
 * 6. PP-OCRv6 18,710-class multilingual CTC recognition (`PP-OCRv6_rec_small.onnx`).
 * 7. Recursive XY-Cut multi-column reading order, CJK-aware joining, and SLANet-Plus table + LaTeX formula layout.
 */
object PpOcrV6Engine {
    const val OCR_ASSET_ROOT: String = "offline_ocr"
    const val DET_MODEL_FILENAME: String = "PP-OCRv6_det_small.onnx"
    const val CLS_MODEL_FILENAME: String = "ch_PP-LCNet_x0_25_textline_ori_cls_mobile.onnx"
    const val REC_MODEL_FILENAME: String = "PP-OCRv6_rec_small.onnx"
    const val ORI_MODEL_FILENAME: String = "rapid_orientation.onnx"

    val CORE_MODEL_FILES: List<String> = listOf(
        DET_MODEL_FILENAME,
        CLS_MODEL_FILENAME,
        REC_MODEL_FILENAME,
    )
    val ALL_MODEL_FILES: List<String> = listOf(
        DET_MODEL_FILENAME,
        CLS_MODEL_FILENAME,
        REC_MODEL_FILENAME,
        ORI_MODEL_FILENAME,
        SlanetTableEngine.TABLE_MODEL_FILENAME,
    )

    private const val DET_LIMIT_SIDE_LEN: Int = 1920
    private const val DET_BIN_THRESH: Float = 0.22f
    private const val DET_BOX_THRESH: Float = 0.38f
    private const val DET_UNCLIP_RATIO: Float = 1.95f
    private const val DET_MAX_CANDIDATES: Int = 1000
    internal const val DELICATE_PUNCT_SET: String = "。，“”‘’\"'、：；？！（）《》【】「」『』·—….,:;?!"

    private const val CLS_IMG_H: Int = 80
    private const val CLS_IMG_W: Int = 160
    private const val CLS_BATCH_SIZE: Int = 6
    internal const val CLS_ROTATE_THRESH: Float = 0.98f

    private const val REC_IMG_H: Int = 48
    private const val REC_MIN_PAD_W: Int = 320
    private const val REC_BATCH_SIZE: Int = 6
    private const val DEFAULT_MIN_TEXT_SCORE: Float = 0.35f

    private const val ORI_CONF_THRESHOLD: Float = 0.72f
    private val DEFAULT_ORI_LABELS: List<String> = listOf("0", "90", "180", "270")

    // Precomputed LUT for (v / 255f - 0.5f) / 0.5f == 2f * (v / 255f) - 1f
    private val NORM_05_LUT = FloatArray(256) { v -> ((v / 255f) - 0.5f) / 0.5f }

    private class LoadedOcrPipeline(
        val detSession: OrtSession,
        val detInputName: String,
        val clsSession: OrtSession,
        val clsInputName: String,
        val recSession: OrtSession,
        val recInputName: String,
        val recVocab: Array<String>,
        val oriSession: OrtSession?,
        val oriInputName: String,
        val oriLabels: List<String>,
    ) {
        val runMutex = Mutex()
        val delicatePunctMask = BooleanArray(recVocab.size) { idx ->
            val tok = recVocab[idx]
            tok.length == 1 && DELICATE_PUNCT_SET.indexOf(tok[0]) >= 0
        }
    }

    private val loadMutex = Mutex()

    @Volatile
    private var loadedPipeline: LoadedOcrPipeline? = null

    fun hasBundledAssets(context: Context? = null, overrideModelsRootDir: File? = null): Boolean =
        CORE_MODEL_FILES.all { hasSpecificAsset(it, context, overrideModelsRootDir) }

    internal fun hasSpecificAsset(
        fileName: String,
        context: Context? = null,
        overrideModelsRootDir: File? = null,
    ): Boolean {
        resolveLocalRootDir(overrideModelsRootDir)?.let { root ->
            val f = File(root, fileName)
            if (f.isFile && f.length() > 0L) return true
        }
        val ctx = OfflineAiEngine.resolveContext(context) ?: return false
        val cached = File(File(ctx.cacheDir, OCR_ASSET_ROOT), fileName)
        if (cached.isFile && cached.length() > 0L) return true
        return try {
            val names = ctx.assets.list(OCR_ASSET_ROOT)?.toSet().orEmpty()
            fileName in names
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun warmUp(context: Context? = null, overrideModelsRootDir: File? = null): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (!hasBundledAssets(context, overrideModelsRootDir)) return@withContext false
                getOrLoadPipeline(context, overrideModelsRootDir)
                if (SlanetTableEngine.hasBundledAsset(context, overrideModelsRootDir)) {
                    SlanetTableEngine.warmUp(context, overrideModelsRootDir)
                }
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DiagLogger.record("PPOCRV6-WARMUP-ERR", "本地识图模型初始化失败", t.message.orEmpty())
                false
            }
        }

    suspend fun isReady(context: Context? = null, overrideModelsRootDir: File? = null): Boolean =
        if (loadedPipeline != null) true else warmUp(context, overrideModelsRootDir)

    /**
     * Runs the complete PP-OCRv6 + RapidOrientation + SLANet-Plus + OcrLayoutEngine pipeline on [image].
     */
    suspend fun recognizeArgbImage(
        image: ArgbImage,
        roi: IntArray? = null,
        autoOrient: Boolean = true,
        preprocess: Boolean = true,
        enableSlice: Boolean = true,
        includeLayout: Boolean = true,
        minScore: Float = DEFAULT_MIN_TEXT_SCORE,
        pageNum: Int = 1,
        context: Context? = null,
        overrideModelsRootDir: File? = null,
    ): PpOcrPageResult = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val pipeline = getOrLoadPipeline(context, overrideModelsRootDir)

        val opaqueOrig = OcrPreprocessEngine.compositeToOpaqueRgb(image)
        val origW = opaqueOrig.width
        val origH = opaqueOrig.height

        val (croppedOrig, cropX, cropY) = if (roi != null && roi.size == 4) {
            val rx = roi[0].coerceIn(0, origW - 1)
            val ry = roi[1].coerceIn(0, origH - 1)
            val rw = roi[2].coerceIn(1, origW - rx)
            val rh = roi[3].coerceIn(1, origH - ry)
            Triple(opaqueOrig.crop(rx, ry, rw, rh), rx, ry)
        } else {
            Triple(opaqueOrig, 0, 0)
        }
        val cropW = croppedOrig.width
        val cropH = croppedOrig.height

        val (uprightImg, angleApplied) = if (autoOrient && pipeline.oriSession != null) {
            detectAndOrientWholePage(pipeline, croppedOrig)
        } else {
            croppedOrig to 0
        }

        val shouldSlice = preprocess &&
            enableSlice &&
            OcrPreprocessEngine.shouldSliceLongImage(uprightImg.width, uprightImg.height)

        val rawUprightLines = if (shouldSlice) {
            inferSlicedImage(
                pipeline = pipeline,
                workImg = uprightImg,
                minScore = minScore,
                pageNum = pageNum,
            )
        } else {
            val prepared = OcrPreprocessEngine.prepareImage(
                src = uprightImg,
                roi = null,
                preprocess = preprocess,
                maxImageSide = 3840,
                invertDark = true,
                enhanceLowContrast = true,
                enableDeskew = true,
            )
            inferPreparedToLines(
                pipeline = pipeline,
                prepared = prepared,
                minScore = minScore,
                pageNum = pageNum,
            )
        }

        if (rawUprightLines.isEmpty()) {
            val elapsed = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            val emptyLayout = OcrLayoutResult(
                plainText = "",
                richMarkdown = "",
                hasTable = false,
                tableMarkdown = "",
                tableHtml = "",
                formulas = emptyList(),
            )
            return@withContext PpOcrPageResult(
                text = "",
                lines = emptyList(),
                uprightImage = uprightImg,
                uprightLines = emptyList(),
                angleApplied = angleApplied,
                layout = emptyLayout,
                elapsedMs = elapsed,
            )
        }

        val gridRules = if (!shouldSlice && rawUprightLines.size >= 3) {
            val gridImg = OcrPreprocessEngine.maybeInvertDarkMode(uprightImg)
            detectGridRulesScaled(gridImg)
        } else {
            DetectedGridRules()
        }

        val (orderedUpright, pageText) = OcrPreprocessEngine.sortLinesReadingOrder(
            lines = rawUprightLines,
            gridRules = gridRules,
            enableXyCut = true,
        )

        val layoutResult = if (includeLayout && !shouldSlice) {
            SlanetTableEngine.analyzePageLayoutWithSlanet(
                uprightImage = uprightImg,
                orderedLines = orderedUpright,
                plainReadingText = pageText,
                gridRules = gridRules,
                context = context,
                overrideModelsRootDir = overrideModelsRootDir,
            )
        } else {
            val heuristic = OcrLayoutEngine.analyzeLayout(orderedUpright.map { it.toTextBox() }, gridRules)
            heuristic.copy(plainText = pageText.ifBlank { heuristic.plainText })
        }

        val finalMappedLines = if (angleApplied == 0 && cropX == 0 && cropY == 0) {
            orderedUpright
        } else {
            orderedUpright.map { ln ->
                val (rotBox, rotRect) = if (angleApplied != 0) {
                    OcrPreprocessEngine.mapUprightBoxToOriginal(ln.box, angleApplied, cropW, cropH)
                } else {
                    ln.box to intArrayOf(ln.left, ln.top, ln.right, ln.bottom)
                }
                if (cropX == 0 && cropY == 0) {
                    ln.copy(
                        box = rotBox,
                        left = rotRect[0],
                        top = rotRect[1],
                        right = rotRect[2],
                        bottom = rotRect[3],
                    )
                } else {
                    val shifted = rotBox.map { pt ->
                        OcrPointF(
                            x = (pt.x + cropX.toFloat()).coerceIn(0f, origW.toFloat()),
                            y = (pt.y + cropY.toFloat()).coerceIn(0f, origH.toFloat()),
                        )
                    }
                    val l = floor(shifted.minOf { it.x }.toDouble()).toInt().coerceIn(0, max(0, origW - 1))
                    val t = floor(shifted.minOf { it.y }.toDouble()).toInt().coerceIn(0, max(0, origH - 1))
                    val r = ceil(shifted.maxOf { it.x }.toDouble()).toInt().coerceIn(l + 1, max(1, origW))
                    val b = ceil(shifted.maxOf { it.y }.toDouble()).toInt().coerceIn(t + 1, max(1, origH))
                    ln.copy(box = shifted, left = l, top = t, right = r, bottom = b)
                }
            }
        }

        val elapsed = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        PpOcrPageResult(
            text = pageText.trim(),
            lines = finalMappedLines,
            uprightImage = uprightImg,
            uprightLines = orderedUpright,
            angleApplied = angleApplied,
            layout = layoutResult,
            elapsedMs = elapsed,
        )
    }

    private fun detectGridRulesScaled(img: ArgbImage): DetectedGridRules {
        val w = img.width
        val h = img.height
        if (w < 24 || h < 24) return DetectedGridRules()
        val maxSampleSide = 1024
        return if (max(w, h) > maxSampleSide) {
            val scale = maxSampleSide.toFloat() / max(w, h).toFloat()
            val sw = max(16, (w * scale).toInt())
            val sh = max(16, (h * scale).toInt())
            val small = OcrPreprocessEngine.resizeBilinear(img, sw, sh)
            val raw = OcrLayoutEngine.detectGridRulesFromArgb(small.pixels, sw, sh)
            val invX = w.toFloat() / sw.toFloat()
            val invY = h.toFloat() / sh.toFloat()
            DetectedGridRules(
                horizontalYs = raw.horizontalYs.map { (it * invY).roundToInt() },
                verticalXs = raw.verticalXs.map { (it * invX).roundToInt() },
            )
        } else {
            OcrLayoutEngine.detectGridRulesFromArgb(img.pixels, w, h)
        }
    }

    // ---- Stage 1: Whole-Page Neural Orientation (rapid_orientation.onnx) ----

    private suspend fun detectAndOrientWholePage(
        pipeline: LoadedOcrPipeline,
        img: ArgbImage,
    ): Pair<ArgbImage, Int> {
        val oriSess = pipeline.oriSession ?: return img to 0
        val w = img.width
        val h = img.height
        if (min(w, h) < 96 || (max(w, h).toFloat() / min(w, h).toFloat()) > 5.0f) {
            return img to 0
        }

        // Normalize dark-mode before orientation so features match rapid_orientation training distribution
        val probeImg = OcrPreprocessEngine.maybeInvertDarkMode(img)
        val (batchFloats, cropStds) = OcrPreprocessEngine.preprocessOrientationThreeCrops(probeImg)
        val env = OrtEnvironment.getEnvironment()

        val rawOut: FloatArray
        val numClasses: Int
        pipeline.runMutex.withLock {
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(batchFloats),
                longArrayOf(3L, 3L, 224L, 224L),
            ).use { inTensor ->
                oriSess.run(mapOf(pipeline.oriInputName to inTensor)).use { res ->
                    val outTensor = res.get(0) as OnnxTensor
                    val shape = outTensor.info.shape
                    numClasses = shape.last().toInt().coerceAtLeast(1)
                    rawOut = FloatArray(outTensor.floatBuffer.remaining())
                    outTensor.floatBuffer.get(rawOut)
                    Unit
                }
            }
        }
        if (rawOut.size < 3 * numClasses) return img to 0

        val probs = Array(3) { r ->
            val row = FloatArray(numClasses) { c -> rawOut[r * numClasses + c] }
            toProbabilitiesRow(row)
        }

        val informativeRows = ArrayList<FloatArray>(3)
        for (r in 0 until 3) {
            val rowMax = probs[r].maxOrNull() ?: 0f
            if (cropStds[r] >= 8.0f && rowMax >= 0.45f) {
                informativeRows.add(probs[r])
            }
        }
        val active = if (informativeRows.isNotEmpty()) informativeRows else probs.toList()
        val meanProbs = FloatArray(numClasses)
        for (row in active) {
            for (c in 0 until numClasses) {
                meanProbs[c] += row[c]
            }
        }
        for (c in 0 until numClasses) {
            meanProbs[c] /= active.size.toFloat()
        }

        var bestIdx = 0
        var bestProb = meanProbs[0]
        for (c in 1 until numClasses) {
            if (meanProbs[c] > bestProb) {
                bestProb = meanProbs[c]
                bestIdx = c
            }
        }
        val bestLabel = pipeline.oriLabels.getOrElse(bestIdx) { "0" }
        if (!bestProb.isFinite() || bestProb < ORI_CONF_THRESHOLD) {
            return img to 0
        }

        return when (bestLabel) {
            "90" -> OcrPreprocessEngine.rotateCcw90(img) to 270
            "180" -> OcrPreprocessEngine.rotate180(img) to 180
            "270" -> OcrPreprocessEngine.rotateCw90(img) to 90
            else -> img to 0
        }
    }

    private fun toProbabilitiesRow(row: FloatArray): FloatArray {
        var allNonNeg = true
        var allFinite = true
        var sum = 0f
        for (v in row) {
            if (!v.isFinite()) {
                allFinite = false
                break
            }
            if (v < 0f) allNonNeg = false
            sum += v
        }
        if (allFinite && allNonNeg && abs(sum - 1f) <= 1e-2f) {
            return row
        }
        var maxLogit = Float.NEGATIVE_INFINITY
        for (v in row) {
            val fv = if (v.isFinite()) v else -1e9f
            if (fv > maxLogit) maxLogit = fv
        }
        val out = FloatArray(row.size)
        var expSum = 0.0
        for (i in row.indices) {
            val fv = if (row[i].isFinite()) row[i] else -1e9f
            val e = exp((fv - maxLogit).toDouble())
            out[i] = e.toFloat()
            expSum += e
        }
        val denom = if (expSum > 0.0) expSum.toFloat() else 1f
        for (i in out.indices) {
            out[i] /= denom
        }
        return out
    }

    // ---- Stage 2: Overlapped 2048px / 256px Long-Screenshot Slicing ----

    private suspend fun inferSlicedImage(
        pipeline: LoadedOcrPipeline,
        workImg: ArgbImage,
        minScore: Float,
        pageNum: Int,
    ): List<OcrLineItem> {
        val workForOcr = OcrPreprocessEngine.maybeInvertDarkMode(workImg)
        val origW = workForOcr.width
        val origH = workForOcr.height
        val vertical = origH >= origW
        val shortDim = if (vertical) origW else origH
        val longDim = if (vertical) origH else origW

        val scale = minOf(
            1f,
            if (shortDim > OcrPreprocessEngine.SLICE_MAX_SHORT_SIDE) {
                OcrPreprocessEngine.SLICE_MAX_SHORT_SIDE.toFloat() / max(1, shortDim).toFloat()
            } else {
                1f
            },
            if (longDim > OcrPreprocessEngine.SLICE_MAX_LONG_SIDE) {
                OcrPreprocessEngine.SLICE_MAX_LONG_SIDE.toFloat() / max(1, longDim).toFloat()
            } else {
                1f
            },
        )

        val scaled: ArgbImage
        val sx: Float
        val sy: Float
        if (scale < 0.9999f) {
            val sw = max(1, (origW * scale).roundToInt())
            val sh = max(1, (origH * scale).roundToInt())
            scaled = OcrPreprocessEngine.resizeAreaOrBicubic(workForOcr, sw, sh)
            sx = sw.toFloat() / origW.toFloat()
            sy = sh.toFloat() / origH.toFloat()
        } else {
            scaled = workForOcr
            sx = 1f
            sy = 1f
        }

        val axisLen = if (vertical) scaled.height else scaled.width
        val intervals = ArrayList<Pair<Int, Int>>()
        var pos = 0
        while (pos < axisLen) {
            val end = min(axisLen, pos + OcrPreprocessEngine.SLICE_WINDOW_PX)
            intervals.add(pos to end)
            if (end >= axisLen) break
            pos += OcrPreprocessEngine.SLICE_STEP_PX
        }

        val cuts = List(max(0, intervals.size - 1)) { idx ->
            0.5f * (intervals[idx + 1].first + intervals[idx].second).toFloat()
        }

        val candidates = ArrayList<SliceCandidate>()
        for ((sliceIdx, interval) in intervals.withIndex()) {
            val sStart = interval.first
            val sEnd = interval.second
            val sliceImg = if (vertical) {
                scaled.crop(0, sStart, scaled.width, sEnd - sStart)
            } else {
                scaled.crop(sStart, 0, sEnd - sStart, scaled.height)
            }

            val preparedSlice = OcrPreprocessEngine.prepareImage(
                src = sliceImg,
                roi = null,
                preprocess = true,
                maxImageSide = 3840,
                invertDark = false,
                enhanceLowContrast = true,
                enableDeskew = false,
            )
            val sliceLines = inferPreparedToLines(
                pipeline = pipeline,
                prepared = preparedSlice,
                minScore = minScore,
                pageNum = pageNum,
            )

            for (item in sliceLines) {
                val shiftedBox = item.box.map { pt ->
                    if (vertical) {
                        OcrPointF(pt.x, pt.y + sStart.toFloat())
                    } else {
                        OcrPointF(pt.x + sStart.toFloat(), pt.y)
                    }
                }
                val minX = shiftedBox.minOf { it.x }
                val minY = shiftedBox.minOf { it.y }
                val maxX = shiftedBox.maxOf { it.x }
                val maxY = shiftedBox.maxOf { it.y }
                val cAxis = if (vertical) 0.5f * (minY + maxY) else 0.5f * (minX + maxX)
                val dLeft = if (sliceIdx > 0) (cAxis - sStart.toFloat()) else Float.POSITIVE_INFINITY
                val dRight = if (sliceIdx + 1 < intervals.size) (sEnd.toFloat() - cAxis) else Float.POSITIVE_INFINITY
                val edgeDist = min(dLeft, dRight)

                candidates.add(
                    SliceCandidate(
                        minX = minX,
                        minY = minY,
                        maxX = maxX,
                        maxY = maxY,
                        box = shiftedBox,
                        text = item.text,
                        score = item.score,
                        edgeDist = edgeDist,
                        sliceIdx = sliceIdx,
                    )
                )
            }
        }

        val deduped = OcrPreprocessEngine.deduplicateSeamCandidates(
            candidates = candidates,
            cuts = cuts,
            vertical = vertical,
            overlapPx = OcrPreprocessEngine.SLICE_OVERLAP_PX,
        )

        return deduped.map { cand ->
            val origBox = cand.box.map { pt ->
                OcrPointF(
                    x = (((pt.x / sx).coerceIn(0f, origW.toFloat()) * 100f).roundToInt() / 100f),
                    y = (((pt.y / sy).coerceIn(0f, origH.toFloat()) * 100f).roundToInt() / 100f),
                )
            }
            val l = floor(origBox.minOf { it.x }.toDouble()).toInt().coerceIn(0, max(0, origW - 1))
            val t = floor(origBox.minOf { it.y }.toDouble()).toInt().coerceIn(0, max(0, origH - 1))
            val r = ceil(origBox.maxOf { it.x }.toDouble()).toInt().coerceIn(l + 1, max(1, origW))
            val b = ceil(origBox.maxOf { it.y }.toDouble()).toInt().coerceIn(t + 1, max(1, origH))
            OcrLineItem(
                text = cand.text,
                score = cand.score,
                box = origBox,
                left = l,
                top = t,
                right = r,
                bottom = b,
                page = pageNum,
            )
        }
    }

    // ---- Stage 3: Single-Window Det -> Oriented Crop -> Cls -> Rec ----

    private suspend fun inferPreparedToLines(
        pipeline: LoadedOcrPipeline,
        prepared: PreparedOcrImage,
        minScore: Float,
        pageNum: Int,
    ): List<OcrLineItem> {
        val prepImg = prepared.image
        val rawBoxes = detectTextQuads(pipeline, prepImg)
        if (rawBoxes.isEmpty()) return emptyList()

        val coalescedBoxes = coalesceAndPadDetQuads(rawBoxes, prepImg.width, prepImg.height)
        val sortedBoxes = sortDetBoxesTopToBottom(coalescedBoxes)
        val crops = ArrayList<ArgbImage>(sortedBoxes.size)
        val keptBoxes = ArrayList<List<OcrPointF>>(sortedBoxes.size)
        for (quad in sortedBoxes) {
            val crop = extractOrientedCrop(prepImg, quad)
            if (crop != null && crop.width >= 2 && crop.height >= 2) {
                crops.add(crop)
                keptBoxes.add(quad)
            }
        }
        if (crops.isEmpty()) return emptyList()

        val orientedCrops = classifyAndRotateLineCrops(pipeline, crops)
        val recognized = recognizeTextBatch(pipeline, orientedCrops)

        val out = ArrayList<OcrLineItem>(recognized.size)
        for (i in recognized.indices) {
            val (rawText, recScore) = recognized[i]
            if (recScore < minScore) continue
            val cleanText = rawText.trim()
            if (cleanText.isEmpty()) continue
            val (mappedBox, rect) = prepared.mapBox(keptBoxes[i])
            out.add(
                OcrLineItem(
                    text = cleanText,
                    score = ((recScore * 10000f).roundToInt() / 10000f),
                    box = mappedBox,
                    left = rect[0],
                    top = rect[1],
                    right = rect[2],
                    bottom = rect[3],
                    page = pageNum,
                )
            )
        }
        return out
    }

    // ---- DBNet Detection + BFS + Convex Hull + Rotating Calipers + Unclip ----

    private suspend fun detectTextQuads(
        pipeline: LoadedOcrPipeline,
        src: ArgbImage,
    ): List<List<OcrPointF>> {
        val srcW = src.width
        val srcH = src.height
        val maxSide = max(srcW, srcH)
        val ratio = if (maxSide > DET_LIMIT_SIDE_LEN) {
            DET_LIMIT_SIDE_LEN.toFloat() / maxSide.toFloat()
        } else {
            1f
        }
        val resizeW = max(32, ((srcW * ratio) / 32f).roundToInt() * 32)
        val resizeH = max(32, ((srcH * ratio) / 32f).roundToInt() * 32)
        val ratioW = resizeW.toFloat() / srcW.toFloat()
        val ratioH = resizeH.toFloat() / srcH.toFloat()

        val resized = OcrPreprocessEngine.resizeBilinear(src, resizeW, resizeH)
        val rpx = resized.pixels
        val planeSize = resizeW * resizeH
        val inputFloats = FloatArray(3 * planeSize)
        val bOff = 0
        val gOff = planeSize
        val rOff = 2 * planeSize
        val lut = NORM_05_LUT

        for (i in 0 until planeSize) {
            val c = rpx[i]
            inputFloats[bOff + i] = lut[c and 0xFF]
            inputFloats[gOff + i] = lut[(c ushr 8) and 0xFF]
            inputFloats[rOff + i] = lut[(c ushr 16) and 0xFF]
        }

        val env = OrtEnvironment.getEnvironment()
        val probMap: FloatArray
        pipeline.runMutex.withLock {
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(inputFloats),
                longArrayOf(1L, 3L, resizeH.toLong(), resizeW.toLong()),
            ).use { inTensor ->
                pipeline.detSession.run(mapOf(pipeline.detInputName to inTensor)).use { res ->
                    val outTensor = res.get(0) as OnnxTensor
                    probMap = FloatArray(outTensor.floatBuffer.remaining())
                    outTensor.floatBuffer.get(probMap)
                    Unit
                }
            }
        }
        if (probMap.size < planeSize) return emptyList()

        return decodeDbNetProbabilityMap(
            probMap = probMap,
            mapW = resizeW,
            mapH = resizeH,
            srcW = srcW,
            srcH = srcH,
            ratioW = ratioW,
            ratioH = ratioH,
        )
    }

    internal fun decodeDbNetProbabilityMap(
        probMap: FloatArray,
        mapW: Int,
        mapH: Int,
        srcW: Int,
        srcH: Int,
        ratioW: Float,
        ratioH: Float,
    ): List<List<OcrPointF>> {
        val total = mapW * mapH
        val rawMask = ByteArray(total)
        for (i in 0 until total) {
            if (probMap[i] > DET_BIN_THRESH) {
                rawMask[i] = 1
            }
        }

        // 2x2 binary dilation
        val mask = ByteArray(total)
        for (y in 0 until mapH) {
            val curRow = y * mapW
            val prevRow = if (y > 0) (y - 1) * mapW else curRow
            for (x in 0 until mapW) {
                val xm1 = if (x > 0) x - 1 else x
                if (
                    rawMask[curRow + x].toInt() != 0 ||
                    rawMask[curRow + xm1].toInt() != 0 ||
                    rawMask[prevRow + x].toInt() != 0 ||
                    rawMask[prevRow + xm1].toInt() != 0
                ) {
                    mask[curRow + x] = 1
                }
            }
        }

        val visited = ByteArray(total)
        val queue = IntArray(total)
        val boundaryPts = ArrayList<Long>(512)
        val quads = ArrayList<List<OcrPointF>>()

        for (startIdx in 0 until total) {
            if (mask[startIdx].toInt() == 0 || visited[startIdx].toInt() != 0) continue
            if (quads.size >= DET_MAX_CANDIDATES) break

            var head = 0
            var tail = 0
            queue[tail++] = startIdx
            visited[startIdx] = 1
            boundaryPts.clear()

            var minX = mapW
            var maxX = 0
            var minY = mapH
            var maxY = 0

            while (head < tail) {
                val curr = queue[head++]
                val cy = curr / mapW
                val cx = curr - cy * mapW
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                val isBorder = cx == 0 || cx == mapW - 1 || cy == 0 || cy == mapH - 1 ||
                    mask[curr - 1].toInt() == 0 ||
                    mask[curr + 1].toInt() == 0 ||
                    mask[curr - mapW].toInt() == 0 ||
                    mask[curr + mapW].toInt() == 0
                if (isBorder) {
                    boundaryPts.add((cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL))
                }

                val nyStart = if (cy > 0) cy - 1 else 0
                val nyEnd = if (cy + 1 < mapH) cy + 1 else mapH - 1
                val nxStart = if (cx > 0) cx - 1 else 0
                val nxEnd = if (cx + 1 < mapW) cx + 1 else mapW - 1
                for (ny in nyStart..nyEnd) {
                    val nRow = ny * mapW
                    for (nx in nxStart..nxEnd) {
                        val nIdx = nRow + nx
                        if (visited[nIdx].toInt() == 0 && mask[nIdx].toInt() != 0) {
                            visited[nIdx] = 1
                            queue[tail++] = nIdx
                        }
                    }
                }
            }

            if (tail < 4 || (maxX - minX + 1) < 2 || (maxY - minY + 1) < 2) continue
            if (boundaryPts.size < 3) continue

            val hull = monotoneChainConvexHull(boundaryPts)
            if (hull.size < 3) continue

            val rect = minimumAreaOrientedRect(hull)
            if (min(rect.w, rect.h) < 2f) continue

            // Fast mean probability score inside pre-unclipped oriented DB kernel
            val score = meanProbabilityInOrientedRect(probMap, mapW, mapH, rect)
            if (score < DET_BOX_THRESH) continue

            // Analytical DB unclip: d = (w * h * unclipRatio) / (2 * (w + h))
            // Note: subtract 1.0f to account for the +1px 2x2 dilation halo so unclipped boxes remain tight
            val rawD = (rect.w * rect.h * DET_UNCLIP_RATIO) / max(1e-5f, 2f * (rect.w + rect.h))
            val d = max(1.0f, rawD - 0.5f)
            val halfW = 0.5f * (rect.w + 2f * d)
            val halfH = 0.5f * (rect.h + 2f * d)

            // 4 corners in clockwise order around rect.(cx, cy) since (ux, uy) x (vx, vy) = +1 in Y-down coords
            val cwCorners = arrayOf(
                OcrPointF(
                    ((rect.cx - halfW * rect.ux - halfH * rect.vx) / ratioW).coerceIn(0f, srcW.toFloat()),
                    ((rect.cy - halfW * rect.uy - halfH * rect.vy) / ratioH).coerceIn(0f, srcH.toFloat()),
                ),
                OcrPointF(
                    ((rect.cx + halfW * rect.ux - halfH * rect.vx) / ratioW).coerceIn(0f, srcW.toFloat()),
                    ((rect.cy + halfW * rect.uy - halfH * rect.vy) / ratioH).coerceIn(0f, srcH.toFloat()),
                ),
                OcrPointF(
                    ((rect.cx + halfW * rect.ux + halfH * rect.vx) / ratioW).coerceIn(0f, srcW.toFloat()),
                    ((rect.cy + halfW * rect.uy + halfH * rect.vy) / ratioH).coerceIn(0f, srcH.toFloat()),
                ),
                OcrPointF(
                    ((rect.cx - halfW * rect.ux + halfH * rect.vx) / ratioW).coerceIn(0f, srcW.toFloat()),
                    ((rect.cy - halfW * rect.uy + halfH * rect.vy) / ratioH).coerceIn(0f, srcH.toFloat()),
                ),
            )

            // Cyclic shift starting at argmin(x + y) -> canonical [TL, TR, BR, BL]
            var startK = 0
            var minSum = cwCorners[0].x + cwCorners[0].y
            for (k in 1..3) {
                val s = cwCorners[k].x + cwCorners[k].y
                if (s < minSum) {
                    minSum = s
                    startK = k
                }
            }
            val canonical = listOf(
                cwCorners[startK],
                cwCorners[(startK + 1) and 3],
                cwCorners[(startK + 2) and 3],
                cwCorners[(startK + 3) and 3],
            )
            val edge1 = hypot(
                (canonical[1].x - canonical[0].x).toDouble(),
                (canonical[1].y - canonical[0].y).toDouble(),
            ).toFloat()
            val edge2 = hypot(
                (canonical[3].x - canonical[0].x).toDouble(),
                (canonical[3].y - canonical[0].y).toDouble(),
            ).toFloat()
            if (min(edge1, edge2) >= 3f) {
                quads.add(canonical)
            }
        }
        return quads
    }

    private data class OrientedRect(
        val cx: Float,
        val cy: Float,
        val w: Float,
        val h: Float,
        val ux: Float,
        val uy: Float,
        val vx: Float,
        val vy: Float,
    )

    private fun monotoneChainConvexHull(packedPts: MutableList<Long>): List<OcrPointF> {
        packedPts.sort()
        val n = packedPts.size
        val hullX = FloatArray(2 * n)
        val hullY = FloatArray(2 * n)
        var k = 0

        fun cross(ox: Float, oy: Float, ax: Float, ay: Float, bx: Float, by: Float): Float =
            (ax - ox) * (by - oy) - (ay - oy) * (bx - ox)

        for (i in 0 until n) {
            val pk = packedPts[i]
            val px = (pk shr 32).toInt().toFloat()
            val py = pk.toInt().toFloat()
            if (i > 0 && pk == packedPts[i - 1]) continue
            while (k >= 2 && cross(hullX[k - 2], hullY[k - 2], hullX[k - 1], hullY[k - 1], px, py) <= 0f) {
                k--
            }
            hullX[k] = px
            hullY[k] = py
            k++
        }
        val lowerLen = k + 1
        for (i in n - 2 downTo 0) {
            val pk = packedPts[i]
            if (pk == packedPts[i + 1]) continue
            val px = (pk shr 32).toInt().toFloat()
            val py = pk.toInt().toFloat()
            while (k >= lowerLen && cross(hullX[k - 2], hullY[k - 2], hullX[k - 1], hullY[k - 1], px, py) <= 0f) {
                k--
            }
            hullX[k] = px
            hullY[k] = py
            k++
        }
        val count = max(0, k - 1)
        return List(count) { idx -> OcrPointF(hullX[idx], hullY[idx]) }
    }

    private fun minimumAreaOrientedRect(hull: List<OcrPointF>): OrientedRect {
        val hSize = hull.size
        var bestArea = Float.POSITIVE_INFINITY
        var bestUx = 1f
        var bestUy = 0f
        var bestMinU = 0f
        var bestMaxU = 1f
        var bestMinV = 0f
        var bestMaxV = 1f

        val step = if (hSize > 180) (hSize / 120).coerceAtLeast(1) else 1
        var i = 0
        while (i < hSize) {
            val p0 = hull[i]
            val p1 = hull[(i + 1) % hSize]
            val dx = p1.x - p0.x
            val dy = p1.y - p0.y
            val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (len > 1e-5f) {
                val ux = dx / len
                val uy = dy / len
                val vx = -uy
                val vy = ux

                var minU = Float.POSITIVE_INFINITY
                var maxU = Float.NEGATIVE_INFINITY
                var minV = Float.POSITIVE_INFINITY
                var maxV = Float.NEGATIVE_INFINITY
                for (pt in hull) {
                    val u = pt.x * ux + pt.y * uy
                    val v = pt.x * vx + pt.y * vy
                    if (u < minU) minU = u
                    if (u > maxU) maxU = u
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
                val w = max(1f, maxU - minU)
                val h = max(1f, maxV - minV)
                val area = w * h
                if (area < bestArea) {
                    bestArea = area
                    bestUx = ux
                    bestUy = uy
                    bestMinU = minU
                    bestMaxU = maxU
                    bestMinV = minV
                    bestMaxV = maxV
                }
            }
            i += step
        }

        val bestVx = -bestUy
        val bestVy = bestUx
        val midU = 0.5f * (bestMinU + bestMaxU)
        val midV = 0.5f * (bestMinV + bestMaxV)
        val cx = midU * bestUx + midV * bestVx
        val cy = midU * bestUy + midV * bestVy
        val w = max(1f, bestMaxU - bestMinU)
        val h = max(1f, bestMaxV - bestMinV)
        return OrientedRect(cx = cx, cy = cy, w = w, h = h, ux = bestUx, uy = bestUy, vx = bestVx, vy = bestVy)
    }

    private fun meanProbabilityInOrientedRect(
        probMap: FloatArray,
        mapW: Int,
        mapH: Int,
        rect: OrientedRect,
    ): Float {
        val halfW = 0.5f * rect.w
        val halfH = 0.5f * rect.h
        val extX = abs(halfW * rect.ux) + abs(halfH * rect.vx)
        val extY = abs(halfW * rect.uy) + abs(halfH * rect.vy)
        val ix0 = floor((rect.cx - extX).toDouble()).toInt().coerceIn(0, mapW - 1)
        val ix1 = ceil((rect.cx + extX).toDouble()).toInt().coerceIn(ix0, mapW - 1)
        val iy0 = floor((rect.cy - extY).toDouble()).toInt().coerceIn(0, mapH - 1)
        val iy1 = ceil((rect.cy + extY).toDouble()).toInt().coerceIn(iy0, mapH - 1)

        var sum = 0f
        var cnt = 0
        for (py in iy0..iy1) {
            val dy = py.toFloat() - rect.cy
            val rowOff = py * mapW
            for (px in ix0..ix1) {
                val dx = px.toFloat() - rect.cx
                val du = abs(dx * rect.ux + dy * rect.uy)
                if (du <= halfW + 0.5f) {
                    val dv = abs(dx * rect.vx + dy * rect.vy)
                    if (dv <= halfH + 0.5f) {
                        sum += probMap[rowOff + px]
                        cnt++
                    }
                }
            }
        }
        return if (cnt > 0) sum / cnt.toFloat() else 0f
    }

    internal fun coalesceAndPadDetQuads(
        quads: List<List<OcrPointF>>,
        srcW: Int,
        srcH: Int,
    ): List<List<OcrPointF>> {
        val valid = quads.filter { it.size >= 4 }
        if (valid.isEmpty()) return emptyList()
        val fw = srcW.coerceAtLeast(1).toFloat()
        val fh = srcH.coerceAtLeast(1).toFloat()

        fun canonicalQuad(corners: Array<OcrPointF>): List<OcrPointF> {
            val clamped = Array(4) { k ->
                OcrPointF(
                    corners[k].x.coerceIn(0f, fw),
                    corners[k].y.coerceIn(0f, fh),
                )
            }
            var startK = 0
            var minSum = clamped[0].x + clamped[0].y
            for (k in 1..3) {
                val s = clamped[k].x + clamped[k].y
                if (s < minSum) {
                    minSum = s
                    startK = k
                }
            }
            return listOf(
                clamped[startK],
                clamped[(startK + 1) and 3],
                clamped[(startK + 2) and 3],
                clamped[(startK + 3) and 3],
            )
        }

        fun quadDims(q: List<OcrPointF>): FloatArray {
            val dx = 0.5f * ((q[1].x - q[0].x) + (q[2].x - q[3].x))
            val dy = 0.5f * ((q[1].y - q[0].y) + (q[2].y - q[3].y))
            val w = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1e-3f)
            val h = (
                0.5 * (
                    hypot((q[3].x - q[0].x).toDouble(), (q[3].y - q[0].y).toDouble()) +
                        hypot((q[2].x - q[1].x).toDouble(), (q[2].y - q[1].y).toDouble())
                    )
                ).toFloat().coerceAtLeast(1f)
            return floatArrayOf(dx, dy, w, h)
        }

        var working = valid.toMutableList()

        // Step 1: Absorb small same-line satellite punctuation boxes S into adjacent horizontal text-line quad M
        for (pass in 0 until 2) {
            if (working.size <= 1) break
            val absorbed = BooleanArray(working.size)
            var anyMerged = false

            for (sIdx in working.indices) {
                if (absorbed[sIdx]) continue
                val sPts = working[sIdx]
                val sDims = quadDims(sPts)
                val wS = sDims[2]
                val hS = sDims[3]

                var bestMIdx = -1
                var bestAbsGap = Float.POSITIVE_INFINITY
                var bestMerged: List<OcrPointF>? = null

                for (mIdx in working.indices) {
                    if (mIdx == sIdx || absorbed[mIdx]) continue
                    val mPts = working[mIdx]
                    val mDims = quadDims(mPts)
                    val dxM = mDims[0]
                    val dyM = mDims[1]
                    val wM = mDims[2]
                    val hM = mDims[3]

                    if (wM < 1.35f * hM || dxM <= 0f || abs(dyM) > 0.45f * dxM) continue
                    val isSmallSatellite =
                        (wS <= 1.55f * hM && hS <= 0.92f * hM && wS < 0.45f * wM) ||
                            (wS <= 1.05f * hM && hS <= 1.10f * hM && wS < 0.35f * wM)
                    if (!isSmallSatellite) continue

                    val ux = dxM / wM
                    val uy = dyM / wM
                    val vx = -uy
                    val vy = ux

                    var uMinM = Float.POSITIVE_INFINITY
                    var uMaxM = Float.NEGATIVE_INFINITY
                    var vMinM = Float.POSITIVE_INFINITY
                    var vMaxM = Float.NEGATIVE_INFINITY
                    for (pt in mPts) {
                        val u = pt.x * ux + pt.y * uy
                        val v = pt.x * vx + pt.y * vy
                        if (u < uMinM) uMinM = u
                        if (u > uMaxM) uMaxM = u
                        if (v < vMinM) vMinM = v
                        if (v > vMaxM) vMaxM = v
                    }
                    val hProjM = max(1f, vMaxM - vMinM)

                    var uMinS = Float.POSITIVE_INFINITY
                    var uMaxS = Float.NEGATIVE_INFINITY
                    var vMinS = Float.POSITIVE_INFINITY
                    var vMaxS = Float.NEGATIVE_INFINITY
                    for (pt in sPts) {
                        val u = pt.x * ux + pt.y * uy
                        val v = pt.x * vx + pt.y * vy
                        if (u < uMinS) uMinS = u
                        if (u > uMaxS) uMaxS = u
                        if (v < vMinS) vMinS = v
                        if (v > vMaxS) vMaxS = v
                    }
                    val hProjS = max(1f, vMaxS - vMinS)

                    val vOverlap = min(vMaxM + 0.16f * hProjM, vMaxS) - max(vMinM - 0.16f * hProjM, vMinS)
                    if (vOverlap < 0.45f * hProjS) continue

                    val uGap = when {
                        uMaxS < uMinM -> uMinM - uMaxS
                        uMinS > uMaxM -> uMinS - uMaxM
                        else -> -min(uMaxM - uMinS, uMaxS - uMinM)
                    }
                    val maxAllowedGap = if (hS <= 0.92f * hM) 1.05f * hProjM else 0.62f * hProjM
                    if (uGap < -0.45f * hProjM || uGap > maxAllowedGap) continue

                    val absGap = abs(uGap)
                    if (absGap < bestAbsGap) {
                        bestAbsGap = absGap
                        bestMIdx = mIdx
                        val mu0 = min(uMinM, uMinS)
                        val mu1 = max(uMaxM, uMaxS)
                        val mv0 = min(vMinM, vMinS)
                        val mv1 = max(vMaxM, vMaxS)
                        bestMerged = canonicalQuad(
                            arrayOf(
                                OcrPointF(mu0 * ux + mv0 * vx, mu0 * uy + mv0 * vy),
                                OcrPointF(mu1 * ux + mv0 * vx, mu1 * uy + mv0 * vy),
                                OcrPointF(mu1 * ux + mv1 * vx, mu1 * uy + mv1 * vy),
                                OcrPointF(mu0 * ux + mv1 * vx, mu0 * uy + mv1 * vy),
                            )
                        )
                    }
                }

                if (bestMIdx >= 0 && bestMerged != null) {
                    working[bestMIdx] = bestMerged
                    absorbed[sIdx] = true
                    anyMerged = true
                }
            }

            if (!anyMerged) break
            val nextWorking = ArrayList<List<OcrPointF>>(working.size)
            for (idx in working.indices) {
                if (!absorbed[idx]) nextWorking.add(working[idx])
            }
            working = nextWorking
        }

        // Step 2: Add horizontal breathing margin along each horizontal quad's baseline vector u
        val out = ArrayList<List<OcrPointF>>(working.size)
        for (i in working.indices) {
            val q = working[i]
            val dims = quadDims(q)
            val dx = dims[0]
            val dy = dims[1]
            val w = dims[2]
            val h = dims[3]
            val isHoriz = w >= 0.85f * h && dx > 0f && abs(dy) <= 0.45f * dx
            if (!isHoriz) {
                out.add(q)
                continue
            }

            val ux = dx / w
            val uy = dy / w
            val vx = -uy
            val vy = ux

            var uMin = Float.POSITIVE_INFINITY
            var uMax = Float.NEGATIVE_INFINITY
            var vMin = Float.POSITIVE_INFINITY
            var vMax = Float.NEGATIVE_INFINITY
            for (pt in q) {
                val u = pt.x * ux + pt.y * uy
                val v = pt.x * vx + pt.y * vy
                if (u < uMin) uMin = u
                if (u > uMax) uMax = u
                if (v < vMin) vMin = v
                if (v > vMax) vMax = v
            }
            val uMid = 0.5f * (uMin + uMax)

            var freeGapLeft = max(0f, min(q[0].x, q[3].x) / max(0.2f, ux))
            var freeGapRight = max(0f, (fw - max(q[1].x, q[2].x)) / max(0.2f, ux))

            for (j in working.indices) {
                if (j == i) continue
                val other = working[j]
                var ujMin = Float.POSITIVE_INFINITY
                var ujMax = Float.NEGATIVE_INFINITY
                var vjMin = Float.POSITIVE_INFINITY
                var vjMax = Float.NEGATIVE_INFINITY
                for (pt in other) {
                    val u = pt.x * ux + pt.y * uy
                    val v = pt.x * vx + pt.y * vy
                    if (u < ujMin) ujMin = u
                    if (u > ujMax) ujMax = u
                    if (v < vjMin) vjMin = v
                    if (v > vjMax) vjMax = v
                }
                val hj = max(1f, vjMax - vjMin)
                val vOv = min(vMax, vjMax) - max(vMin, vjMin)
                if (vOv > 0.15f * min(h, hj)) {
                    val ujMid = 0.5f * (ujMin + ujMax)
                    if (ujMid < uMid) {
                        val gapL = max(0f, uMin - ujMax)
                        if (gapL < freeGapLeft) freeGapLeft = gapL
                    } else {
                        val gapR = max(0f, ujMin - uMax)
                        if (gapR < freeGapRight) freeGapRight = gapR
                    }
                }
            }

            val padLeft = min(0.24f * h, 0.45f * freeGapLeft)
            val padRight = min(0.34f * h, 0.45f * freeGapRight)
            val padVert = min(0.06f * h, 2.0f)

            val pu0 = uMin - padLeft
            val pu1 = uMax + padRight
            val pv0 = vMin - padVert
            val pv1 = vMax + padVert
            out.add(
                canonicalQuad(
                    arrayOf(
                        OcrPointF(pu0 * ux + pv0 * vx, pu0 * uy + pv0 * vy),
                        OcrPointF(pu1 * ux + pv0 * vx, pu1 * uy + pv0 * vy),
                        OcrPointF(pu1 * ux + pv1 * vx, pu1 * uy + pv1 * vy),
                        OcrPointF(pu0 * ux + pv1 * vx, pu0 * uy + pv1 * vy),
                    )
                )
            )
        }
        return out
    }

    internal fun shouldRecoverDelicatePunctuationFromBlank(
        blankProb: Float,
        topNonBlankProb: Float,
        prevSameTokenProb: Float,
        nextSameTokenProb: Float,
        isDelicatePunct: Boolean,
    ): Boolean =
        blankProb < 0.78f &&
            isDelicatePunct &&
            topNonBlankProb >= 0.22f &&
            topNonBlankProb >= prevSameTokenProb &&
            topNonBlankProb >= nextSameTokenProb

    private fun sortDetBoxesTopToBottom(boxes: List<List<OcrPointF>>): List<List<OcrPointF>> {
        if (boxes.size <= 1) return boxes
        val ordered = boxes.sortedWith(
            compareBy<List<OcrPointF>> { it[0].y }.thenBy { it[0].x }
        ).toMutableList()
        for (i in 0 until ordered.size - 1) {
            for (j in i downTo 0) {
                if (
                    abs(ordered[j + 1][0].y - ordered[j][0].y) < 10f &&
                    ordered[j + 1][0].x < ordered[j][0].x
                ) {
                    val tmp = ordered[j]
                    ordered[j] = ordered[j + 1]
                    ordered[j + 1] = tmp
                } else {
                    break
                }
            }
        }
        return ordered
    }

    internal fun extractOrientedCrop(src: ArgbImage, quad: List<OcrPointF>): ArgbImage? {
        if (quad.size < 4) return null
        val p0 = quad[0]
        val p1 = quad[1]
        val p2 = quad[2]
        val p3 = quad[3]

        val topW = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble())
        val botW = hypot((p2.x - p3.x).toDouble(), (p2.y - p3.y).toDouble())
        val leftH = hypot((p3.x - p0.x).toDouble(), (p3.y - p0.y).toDouble())
        val rightH = hypot((p2.x - p1.x).toDouble(), (p2.y - p1.y).toDouble())

        val cropW = max(topW, botW).roundToInt().coerceAtLeast(1)
        val cropH = max(leftH, rightH).roundToInt().coerceAtLeast(1)

        val outPx = IntArray(cropW * cropH)
        val spx = src.pixels
        val sw = src.width
        val sh = src.height

        val ux = p1.x - p0.x
        val uy = p1.y - p0.y
        val vx = p3.x - p0.x
        val vy = p3.y - p0.y
        val invW = 1f / cropW.toFloat()
        val invH = 1f / cropH.toFloat()

        for (cy in 0 until cropH) {
            val v = (cy + 0.5f) * invH
            val baseX = p0.x + v * vx
            val baseY = p0.y + v * vy
            val rowOff = cy * cropW
            for (cx in 0 until cropW) {
                val u = (cx + 0.5f) * invW
                val sx = baseX + u * ux
                val sy = baseY + u * uy
                outPx[rowOff + cx] = OcrPreprocessEngine.sampleBilinearUnchecked(spx, sw, sh, sx, sy)
            }
        }

        val cropped = ArgbImage(cropW, cropH, outPx)
        return if (cropH.toFloat() >= 1.5f * cropW.toFloat()) {
            OcrPreprocessEngine.rotateCcw90(cropped)
        } else {
            cropped
        }
    }

    // ---- Text-Line 0°/180° Classifier (ch_PP-LCNet_x0_25_textline_ori_cls_mobile.onnx) ----

    private suspend fun classifyAndRotateLineCrops(
        pipeline: LoadedOcrPipeline,
        crops: List<ArgbImage>,
    ): List<ArgbImage> {
        if (crops.isEmpty()) return emptyList()
        val result = crops.toMutableList()
        val env = OrtEnvironment.getEnvironment()
        val planeSize = CLS_IMG_H * CLS_IMG_W
        val sampleStride = 3 * planeSize
        val lut = NORM_05_LUT

        var start = 0
        while (start < crops.size) {
            val end = min(crops.size, start + CLS_BATCH_SIZE)
            val batchCount = end - start
            val batchFloats = FloatArray(batchCount * sampleStride)

            for (b in 0 until batchCount) {
                val crop = result[start + b]
                val ratio = crop.width.toFloat() / max(1, crop.height).toFloat()
                val resizedW = min(CLS_IMG_W, ceil(CLS_IMG_H.toFloat() * ratio).toInt().coerceAtLeast(1))
                val resized = OcrPreprocessEngine.resizeAreaOrBicubic(crop, resizedW, CLS_IMG_H)
                val rpx = resized.pixels
                val base = b * sampleStride
                val bPlane = base
                val gPlane = base + planeSize
                val rPlane = base + 2 * planeSize

                for (y in 0 until CLS_IMG_H) {
                    val srcRow = y * resizedW
                    val dstRow = y * CLS_IMG_W
                    for (x in 0 until resizedW) {
                        val c = rpx[srcRow + x]
                        val dstIdx = dstRow + x
                        batchFloats[bPlane + dstIdx] = lut[c and 0xFF]
                        batchFloats[gPlane + dstIdx] = lut[(c ushr 8) and 0xFF]
                        batchFloats[rPlane + dstIdx] = lut[(c ushr 16) and 0xFF]
                    }
                }
            }

            val probs: FloatArray
            pipeline.runMutex.withLock {
                OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(batchFloats),
                    longArrayOf(batchCount.toLong(), 3L, CLS_IMG_H.toLong(), CLS_IMG_W.toLong()),
                ).use { inTensor ->
                    pipeline.clsSession.run(mapOf(pipeline.clsInputName to inTensor)).use { res ->
                        val outTensor = res.get(0) as OnnxTensor
                        probs = FloatArray(outTensor.floatBuffer.remaining())
                        outTensor.floatBuffer.get(probs)
                        Unit
                    }
                }
            }

            for (b in 0 until batchCount) {
                val p180Idx = b * 2 + 1
                if (p180Idx < probs.size && probs[p180Idx] > CLS_ROTATE_THRESH) {
                    result[start + b] = OcrPreprocessEngine.rotate180(result[start + b])
                }
            }
            start = end
        }
        return result
    }

    // ---- PP-OCRv6 CTC Recognition (PP-OCRv6_rec_small.onnx, 18,710 classes) ----

    private suspend fun recognizeTextBatch(
        pipeline: LoadedOcrPipeline,
        crops: List<ArgbImage>,
    ): List<Pair<String, Float>> {
        if (crops.isEmpty()) return emptyList()
        val nTotal = crops.size
        val indexedOrder = crops.indices.sortedBy { idx ->
            val c = crops[idx]
            c.width.toFloat() / max(1, c.height).toFloat()
        }
        val outputs = Array(nTotal) { "" to 0f }
        val env = OrtEnvironment.getEnvironment()
        val lut = NORM_05_LUT
        val vocab = pipeline.recVocab

        var start = 0
        while (start < nTotal) {
            val end = min(nTotal, start + REC_BATCH_SIZE)
            val batchCount = end - start
            var maxWhRatio = REC_MIN_PAD_W.toFloat() / REC_IMG_H.toFloat()
            for (b in 0 until batchCount) {
                val c = crops[indexedOrder[start + b]]
                val r = c.width.toFloat() / max(1, c.height).toFloat()
                if (r > maxWhRatio) maxWhRatio = r
            }
            val wPad = max(REC_MIN_PAD_W, ceil(REC_IMG_H.toFloat() * maxWhRatio).toInt())
            val planeSize = REC_IMG_H * wPad
            val sampleStride = 3 * planeSize
            val batchFloats = FloatArray(batchCount * sampleStride)

            for (b in 0 until batchCount) {
                val crop = crops[indexedOrder[start + b]]
                val whRatio = crop.width.toFloat() / max(1, crop.height).toFloat()
                val resizedW = min(wPad, ceil(REC_IMG_H.toFloat() * whRatio).toInt().coerceAtLeast(1))
                val resized = OcrPreprocessEngine.resizeAreaOrBicubic(crop, resizedW, REC_IMG_H)
                val rpx = resized.pixels
                val base = b * sampleStride
                val bPlane = base
                val gPlane = base + planeSize
                val rPlane = base + 2 * planeSize

                for (y in 0 until REC_IMG_H) {
                    val srcRow = y * resizedW
                    val dstRow = y * wPad
                    for (x in 0 until resizedW) {
                        val c = rpx[srcRow + x]
                        val dstIdx = dstRow + x
                        batchFloats[bPlane + dstIdx] = lut[c and 0xFF]
                        batchFloats[gPlane + dstIdx] = lut[(c ushr 8) and 0xFF]
                        batchFloats[rPlane + dstIdx] = lut[(c ushr 16) and 0xFF]
                    }
                }
            }

            pipeline.runMutex.withLock {
                OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(batchFloats),
                    longArrayOf(batchCount.toLong(), 3L, REC_IMG_H.toLong(), wPad.toLong()),
                ).use { inTensor ->
                    pipeline.recSession.run(mapOf(pipeline.recInputName to inTensor)).use { res ->
                        val outTensor = res.get(0) as OnnxTensor
                        val shape = outTensor.info.shape
                        val timeSteps = shape[1].toInt()
                        val numClasses = shape[2].toInt()
                        val fb = outTensor.floatBuffer
                        val delicateMask = pipeline.delicatePunctMask
                        var prevProbs = FloatArray(numClasses)
                        var currProbs = FloatArray(numClasses)
                        var nextProbs = FloatArray(numClasses)

                        for (b in 0 until batchCount) {
                            if (timeSteps <= 0) {
                                outputs[indexedOrder[start + b]] = "" to 0f
                                continue
                            }
                            var prevId = -1
                            val sb = StringBuilder()
                            var confSum = 0f
                            var confCnt = 0

                            fb.get(currProbs, 0, numClasses)
                            for (t in 0 until timeSteps) {
                                if (t + 1 < timeSteps) {
                                    fb.get(nextProbs, 0, numClasses)
                                }
                                var bestId = 0
                                var bestProb = currProbs[0]
                                var topNonBlankId = 0
                                var topNonBlankProb = -1f
                                for (c in 1 until numClasses) {
                                    val v = currProbs[c]
                                    if (v > topNonBlankProb) {
                                        topNonBlankProb = v
                                        topNonBlankId = c
                                    }
                                    if (v > bestProb) {
                                        bestProb = v
                                        bestId = c
                                    }
                                }

                                if (
                                    bestId == 0 &&
                                    topNonBlankId in 1 until vocab.size &&
                                    shouldRecoverDelicatePunctuationFromBlank(
                                        blankProb = bestProb,
                                        topNonBlankProb = topNonBlankProb,
                                        prevSameTokenProb = if (t > 0) prevProbs[topNonBlankId] else 0f,
                                        nextSameTokenProb = if (t + 1 < timeSteps) nextProbs[topNonBlankId] else 0f,
                                        isDelicatePunct = delicateMask[topNonBlankId],
                                    )
                                ) {
                                    bestId = topNonBlankId
                                    bestProb = topNonBlankProb
                                }

                                if (bestId != 0 && bestId != prevId && bestId < vocab.size) {
                                    sb.append(vocab[bestId])
                                    confSum += bestProb
                                    confCnt++
                                }
                                prevId = bestId

                                val tmp = prevProbs
                                prevProbs = currProbs
                                currProbs = nextProbs
                                nextProbs = tmp
                            }
                            val meanConf = if (confCnt > 0) (confSum / confCnt.toFloat()) else 0f
                            outputs[indexedOrder[start + b]] = sb.toString() to meanConf
                        }
                    }
                }
            }
            start = end
        }
        return outputs.toList()
    }

    // ---- Model File Extraction & Session Loading ----

    private suspend fun getOrLoadPipeline(
        context: Context? = null,
        overrideModelsRootDir: File? = null,
    ): LoadedOcrPipeline {
        loadedPipeline?.let { return it }
        return loadMutex.withLock {
            loadedPipeline?.let { return@withLock it }
            val detFile = ensureOcrModelFile(DET_MODEL_FILENAME, context, overrideModelsRootDir)
            val clsFile = ensureOcrModelFile(CLS_MODEL_FILENAME, context, overrideModelsRootDir)
            val recFile = ensureOcrModelFile(REC_MODEL_FILENAME, context, overrideModelsRootDir)
            val oriFile = if (hasSpecificAsset(ORI_MODEL_FILENAME, context, overrideModelsRootDir)) {
                runCatching { ensureOcrModelFile(ORI_MODEL_FILENAME, context, overrideModelsRootDir) }.getOrNull()
            } else {
                null
            }

            val env = OrtEnvironment.getEnvironment()
            val created = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                opts.setInterOpNumThreads(1)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)

                val opened = ArrayList<OrtSession>(4)
                try {
                    val detSess = env.createSession(detFile.absolutePath, opts).also { opened.add(it) }
                    val clsSess = env.createSession(clsFile.absolutePath, opts).also { opened.add(it) }
                    val recSess = env.createSession(recFile.absolutePath, opts).also { opened.add(it) }
                    val oriSess = oriFile?.let { f ->
                        runCatching { env.createSession(f.absolutePath, opts) }.getOrNull()?.also { opened.add(it) }
                    }

                    val rawRecDict = recSess.metadata.customMetadata["character"]
                        ?: error("PP-OCRv6 rec model missing embedded character metadata")
                    val rawLines = rawRecDict.split('\n').map { it.trimEnd('\r') }
                    val dictChars = if (rawLines.isNotEmpty() && rawLines.last().isEmpty()) {
                        rawLines.dropLast(1)
                    } else {
                        rawLines
                    }
                    // index 0 = blank, 1..18708 = dictChars, 18709 = " " -> total 18,710 classes
                    val recVocab = Array(dictChars.size + 2) { idx ->
                        when (idx) {
                            0 -> ""
                            dictChars.size + 1 -> " "
                            else -> dictChars[idx - 1]
                        }
                    }

                    val oriLabels = oriSess?.metadata?.customMetadata?.get("character")
                        ?.split('\n')
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.takeIf { it.isNotEmpty() }
                        ?: DEFAULT_ORI_LABELS

                    LoadedOcrPipeline(
                        detSession = detSess,
                        detInputName = detSess.inputNames.firstOrNull() ?: "x",
                        clsSession = clsSess,
                        clsInputName = clsSess.inputNames.firstOrNull() ?: "x",
                        recSession = recSess,
                        recInputName = recSess.inputNames.firstOrNull() ?: "x",
                        recVocab = recVocab,
                        oriSession = oriSess,
                        oriInputName = oriSess?.inputNames?.firstOrNull() ?: "x",
                        oriLabels = oriLabels,
                    )
                } catch (t: Throwable) {
                    opened.forEach { s -> runCatching { s.close() } }
                    throw t
                }
            }
            loadedPipeline = created
            created
        }
    }

    internal fun resolveLocalRootDir(overrideRoot: File?): File? {
        if (overrideRoot != null && overrideRoot.isDirectory) return overrideRoot
        return listOf(
            File("src/main/assets/$OCR_ASSET_ROOT"),
            File("app/src/main/assets/$OCR_ASSET_ROOT"),
        ).firstOrNull { dir ->
            dir.isDirectory && CORE_MODEL_FILES.all { name ->
                File(dir, name).let { f -> f.isFile && f.length() > 0L }
            }
        }
    }

    internal fun ensureOcrModelFile(
        fileName: String,
        context: Context?,
        overrideRoot: File?,
    ): File {
        if (overrideRoot != null) {
            val f = File(overrideRoot, fileName)
            check(f.isFile && f.length() > 0L) { "本地识图模型缺失: $fileName" }
            return f
        }
        resolveLocalRootDir(null)?.let { localRoot ->
            val f = File(localRoot, fileName)
            if (f.isFile && f.length() > 0L) return f
        }

        val ctx = OfflineAiEngine.resolveContext(context) ?: error("离线识图引擎未就绪")
        val cacheRoot = File(ctx.cacheDir, OCR_ASSET_ROOT)
        cacheRoot.mkdirs()
        val dest = File(cacheRoot, fileName)
        val sizeMarker = File(cacheRoot, "$fileName.size")

        val expectedSize = try {
            ctx.assets.openFd("$OCR_ASSET_ROOT/$fileName").use { it.length }
        } catch (_: Throwable) {
            sizeMarker.takeIf { it.isFile }
                ?.let { runCatching { it.readText(Charsets.UTF_8).trim().toLong() }.getOrNull() }
                ?: -1L
        }

        if (dest.isFile && dest.length() > 0L && (expectedSize <= 0L || dest.length() == expectedSize)) {
            return dest
        }

        val tmp = File(cacheRoot, "$fileName.tmp")
        var copiedBytes = 0L
        val buf = ByteArray(65_536)
        ctx.assets.open("$OCR_ASSET_ROOT/$fileName").use { input ->
            FileOutputStream(tmp).use { out ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    copiedBytes += n.toLong()
                }
                out.fd.sync()
            }
        }
        check(copiedBytes > 0L) { "提取离线识图模型为空: $fileName" }
        if (dest.exists()) dest.delete()
        check(tmp.renameTo(dest)) { "提取离线识图模型失败: $fileName" }
        runCatching { sizeMarker.writeText(copiedBytes.toString(), Charsets.UTF_8) }
        return dest
    }
}
