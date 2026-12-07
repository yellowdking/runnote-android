package com.yellowdking.runnote.core.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.yellowdking.runnote.core.diag.DiagLogger
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Neural table structure recognizer powered by `slanet-plus.onnx` (`[1, 3, 488, 488]` BGR ImageNet),
 * reconstructing HTML `<table>` (`colspan`/`rowspan`) and GFM Markdown pipe tables from table crops
 * and OCR text boxes, integrated seamlessly with [OcrLayoutEngine] formula & layout analysis.
 */
object SlanetTableEngine {
    const val TABLE_MODEL_FILENAME: String = "slanet-plus.onnx"
    private const val TABLE_MAX_LEN: Int = 488

    // Exact BGR ImageNet channel constants matching ocr-hub/src/ocr_hub/table_markdown.py lines 56-57 & 599
    private val BGR_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val BGR_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private class LoadedSlanetModel(
        val session: OrtSession,
        val inputName: String,
        val tableChars: List<String>,
        val eosIndex: Int,
    ) {
        val runMutex = Mutex()
    }

    private val loadMutex = Mutex()

    @Volatile
    private var loadedModel: LoadedSlanetModel? = null

    fun hasBundledAsset(context: Context? = null, overrideModelsRootDir: File? = null): Boolean =
        PpOcrV6Engine.hasSpecificAsset(TABLE_MODEL_FILENAME, context, overrideModelsRootDir)

    suspend fun warmUp(context: Context? = null, overrideModelsRootDir: File? = null): Boolean =
        withContext(Dispatchers.IO) {
            try {
                getOrLoadModel(context, overrideModelsRootDir)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                DiagLogger.record("SLANET-WARMUP-ERR", "本地表格模型初始化失败", t.message.orEmpty())
                false
            }
        }

    private suspend fun getOrLoadModel(
        context: Context? = null,
        overrideModelsRootDir: File? = null,
    ): LoadedSlanetModel {
        loadedModel?.let { return it }
        return loadMutex.withLock {
            loadedModel?.let { return@withLock it }
            val modelFile = PpOcrV6Engine.ensureOcrModelFile(
                fileName = TABLE_MODEL_FILENAME,
                context = context,
                overrideRoot = overrideModelsRootDir,
            )
            val env = OrtEnvironment.getEnvironment()
            val created = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                opts.setInterOpNumThreads(1)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                val sess = env.createSession(modelFile.absolutePath, opts)
                try {
                    val inName = sess.inputNames.firstOrNull() ?: "x"
                    val rawMeta = sess.metadata.customMetadata["character"].orEmpty()
                    val chars = rawMeta
                        .split('\n')
                        .map { it.trimEnd('\r') }
                        .filter { it.isNotEmpty() }
                        .toMutableList()
                    if ("<td></td>" !in chars) {
                        chars.add("<td></td>")
                    }
                    chars.remove("<td>")
                    val vocab = ArrayList<String>(chars.size + 2).apply {
                        add("sos")
                        addAll(chars)
                        add("eos")
                    }
                    LoadedSlanetModel(
                        session = sess,
                        inputName = inName,
                        tableChars = vocab,
                        eosIndex = vocab.size - 1,
                    )
                } catch (t: Throwable) {
                    runCatching { sess.close() }
                    throw t
                }
            }
            loadedModel = created
            created
        }
    }

    data class TableReconstruction(
        val markdown: String,
        val html: String,
        val cellCount: Int,
        val matchedIndices: Set<Int>,
        val formulas: List<String>,
    )

    /**
     * Runs `slanet-plus.onnx` on a table region crop [tableCrop] with crop-local [localLines]
     * to reconstruct GFM pipe table Markdown and `<table class="rn-table">` HTML.
     */
    suspend fun reconstructTableCrop(
        tableCrop: ArgbImage,
        localLines: List<OcrLineItem>,
        context: Context? = null,
        overrideModelsRootDir: File? = null,
    ): TableReconstruction? = withContext(Dispatchers.IO) {
        val cw = tableCrop.width
        val ch = tableCrop.height
        if (cw < 12 || ch < 12 || localLines.size < 2) return@withContext null
        if (!hasBundledAsset(context, overrideModelsRootDir)) return@withContext null

        val model = runCatching { getOrLoadModel(context, overrideModelsRootDir) }.getOrNull()
            ?: return@withContext null

        val ratio = TABLE_MAX_LEN.toFloat() / max(cw, ch).toFloat()
        val rw = max(1, (cw * ratio).toInt()).coerceAtMost(TABLE_MAX_LEN)
        val rh = max(1, (ch * ratio).toInt()).coerceAtMost(TABLE_MAX_LEN)
        val resized = OcrPreprocessEngine.resizeAreaOrBicubic(tableCrop, rw, rh)
        val rpx = resized.pixels

        val planeSize = TABLE_MAX_LEN * TABLE_MAX_LEN
        val inputFloats = FloatArray(3 * planeSize) // zero-padded outside [0..rh, 0..rw]
        val bOff = 0
        val gOff = planeSize
        val rOff = 2 * planeSize

        for (y in 0 until rh) {
            val srcRow = y * rw
            val dstRow = y * TABLE_MAX_LEN
            for (x in 0 until rw) {
                val c = rpx[srcRow + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val dstIdx = dstRow + x
                inputFloats[bOff + dstIdx] = ((b / 255f) - BGR_MEAN[0]) / BGR_STD[0]
                inputFloats[gOff + dstIdx] = ((g / 255f) - BGR_MEAN[1]) / BGR_STD[1]
                inputFloats[rOff + dstIdx] = ((r / 255f) - BGR_MEAN[2]) / BGR_STD[2]
            }
        }

        val env = OrtEnvironment.getEnvironment()
        val tokens = ArrayList<String>()
        val rawBboxes = ArrayList<FloatArray>()
        val invScale = TABLE_MAX_LEN.toFloat() / ratio

        model.runMutex.withLock {
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(inputFloats),
                longArrayOf(1L, 3L, TABLE_MAX_LEN.toLong(), TABLE_MAX_LEN.toLong()),
            ).use { inTensor ->
                model.session.run(mapOf(model.inputName to inTensor)).use { result ->
                    val t0 = result.get(0) as OnnxTensor
                    val t1 = result.get(1) as OnnxTensor
                    val (bboxTensor, structTensor) = if (t0.info.shape.last() == 8L) {
                        t0 to t1
                    } else {
                        t1 to t0
                    }

                    val structShape = structTensor.info.shape
                    val steps = structShape[1].toInt()
                    val numClasses = structShape[2].toInt()
                    val bboxFloats = FloatArray(bboxTensor.floatBuffer.remaining())
                    bboxTensor.floatBuffer.get(bboxFloats)

                    val sBuf = structTensor.floatBuffer
                    val stepProbs = FloatArray(numClasses)
                    val chars = model.tableChars
                    val endIdx = model.eosIndex

                    for (stepIdx in 0 until steps) {
                        sBuf.get(stepProbs, 0, numClasses)
                        var bestIdx = 0
                        var bestVal = stepProbs[0]
                        for (c in 1 until numClasses) {
                            if (stepProbs[c] > bestVal) {
                                bestVal = stepProbs[c]
                                bestIdx = c
                            }
                        }
                        if (stepIdx > 0 && bestIdx == endIdx) break
                        if (bestIdx == 0 || bestIdx == endIdx || bestIdx >= chars.size) continue

                        val tok = chars[bestIdx]
                        tokens.add(tok)
                        if (tok == "<td>" || tok == "<td" || tok == "<td></td>") {
                            val bBase = stepIdx * 8
                            if (bBase + 8 <= bboxFloats.size) {
                                val box8 = FloatArray(8)
                                for (k in 0 until 8) {
                                    box8[k] = bboxFloats[bBase + k] * invScale
                                }
                                rawBboxes.add(box8)
                            }
                        }
                    }
                }
            }
        }

        val validCount = rawBboxes.count { b -> b.any { it != 0f } }
        if (rawBboxes.size < 2 || validCount < 2) return@withContext null

        val localBoxesXyxy = localLines.map { ln ->
            if (ln.box.size >= 4) {
                floatArrayOf(
                    ln.box.minOf { it.x },
                    ln.box.minOf { it.y },
                    ln.box.maxOf { it.x },
                    ln.box.maxOf { it.y },
                )
            } else {
                floatArrayOf(ln.left.toFloat(), ln.top.toFloat(), ln.right.toFloat(), ln.bottom.toFloat())
            }
        }

        val (rawHtml, matchedLocal, formulas) = matchCellsWithIndices(
            structureTokens = tokens,
            cellBboxes = rawBboxes,
            ocrBoxesXyxy = localBoxesXyxy,
            ocrLines = localLines,
        )
        if (rawHtml.isEmpty() || matchedLocal.isEmpty()) return@withContext null

        val (md, styledHtml, totalCells) = htmlTableToMarkdownAndStyledHtml(rawHtml)
        if (md.isBlank() || totalCells < 2) return@withContext null

        TableReconstruction(
            markdown = md,
            html = styledHtml,
            cellCount = totalCells,
            matchedIndices = matchedLocal,
            formulas = formulas,
        )
    }

    /**
     * Analyzes full-page layout combining neural `slanet-plus.onnx` table structure recognition
     * (triggered when ruled grid lines OR multi-column table candidates exist) with [OcrLayoutEngine]
     * heuristic fallback and LaTeX math expression normalization.
     */
    suspend fun analyzePageLayoutWithSlanet(
        uprightImage: ArgbImage,
        orderedLines: List<OcrLineItem>,
        plainReadingText: String,
        gridRules: DetectedGridRules,
        context: Context? = null,
        overrideModelsRootDir: File? = null,
    ): OcrLayoutResult {
        val textBoxes = orderedLines.map { it.toTextBox() }
        val heuristic = OcrLayoutEngine.analyzeLayout(textBoxes, gridRules)
        if (orderedLines.size < 2 || !hasBundledAsset(context, overrideModelsRootDir)) {
            return heuristic.copy(plainText = plainReadingText.ifBlank { heuristic.plainText })
        }

        val workImg = OcrPreprocessEngine.maybeInvertDarkMode(uprightImage)
        val hasExplicitGrid = (gridRules.horizontalYs.size >= 2 && gridRules.verticalXs.size >= 2) ||
            hasMorphologicalTableGrid(workImg)

        if (!hasExplicitGrid && !heuristic.hasTable) {
            return heuristic.copy(plainText = plainReadingText.ifBlank { heuristic.plainText })
        }

        // Determine table candidate bounding region(s)
        val candidateRegions = findTableCandidateRegions(
            imgW = workImg.width,
            imgH = workImg.height,
            lines = orderedLines,
            gridRules = gridRules,
            hasExplicitGrid = hasExplicitGrid,
        )
        if (candidateRegions.isEmpty()) {
            return heuristic.copy(plainText = plainReadingText.ifBlank { heuristic.plainText })
        }

        val consumedIndices = HashSet<Int>()
        data class PageBlock(val yTop: Float, val kind: String, val markdown: String, val html: String = "")
        val blocks = ArrayList<PageBlock>()
        val allFormulas = ArrayList<String>(heuristic.formulas)

        for (region in candidateRegions) {
            val rx1 = region[0]
            val ry1 = region[1]
            val rx2 = region[2]
            val ry2 = region[3]
            if (rx2 - rx1 < 24 || ry2 - ry1 < 24) continue

            val memberIndices = ArrayList<Int>()
            for ((idx, ln) in orderedLines.withIndex()) {
                if (idx in consumedIndices) continue
                val cx = 0.5f * (ln.left + ln.right)
                val cy = 0.5f * (ln.top + ln.bottom)
                if (cx in (rx1 - 6f)..(rx2 + 6f) && cy in (ry1 - 6f)..(ry2 + 6f)) {
                    memberIndices.add(idx)
                }
            }
            if (memberIndices.size < 2) continue

            val crop = workImg.crop(rx1, ry1, rx2 - rx1, ry2 - ry1)
            val localLines = memberIndices.map { i ->
                val orig = orderedLines[i]
                val shiftedBox = orig.box.map { pt ->
                    OcrPointF(
                        x = (pt.x - rx1.toFloat()).coerceIn(0f, crop.width.toFloat()),
                        y = (pt.y - ry1.toFloat()).coerceIn(0f, crop.height.toFloat()),
                    )
                }
                orig.copy(
                    box = shiftedBox,
                    left = (orig.left - rx1).coerceIn(0, max(0, crop.width - 1)),
                    top = (orig.top - ry1).coerceIn(0, max(0, crop.height - 1)),
                    right = (orig.right - rx1).coerceIn(1, crop.width),
                    bottom = (orig.bottom - ry1).coerceIn(1, crop.height),
                )
            }

            val slanetRes = reconstructTableCrop(
                tableCrop = crop,
                localLines = localLines,
                context = context,
                overrideModelsRootDir = overrideModelsRootDir,
            )
            if (slanetRes != null && slanetRes.cellCount >= 2 && slanetRes.markdown.isNotBlank()) {
                // Verify SLANet captured a reasonable share of member lines; otherwise prefer heuristic if richer
                if (slanetRes.matchedIndices.size * 2 >= memberIndices.size) {
                    for (locIdx in slanetRes.matchedIndices) {
                        consumedIndices.add(memberIndices[locIdx])
                    }
                    allFormulas.addAll(slanetRes.formulas)
                    blocks.add(
                        PageBlock(
                            yTop = ry1.toFloat(),
                            kind = "table",
                            markdown = slanetRes.markdown,
                            html = slanetRes.html,
                        )
                    )
                }
            }
        }

        if (blocks.isEmpty()) {
            return heuristic.copy(plainText = plainReadingText.ifBlank { heuristic.plainText })
        }

        val remainingLines = orderedLines.filterIndexed { idx, _ -> idx !in consumedIndices }
        if (remainingLines.isNotEmpty()) {
            val tableTops = blocks.map { it.yTop }.sorted()
            val bands = LinkedHashMap<Int, MutableList<OcrLineItem>>()
            for (ln in remainingLines) {
                val cy = 0.5f * (ln.top + ln.bottom)
                val bandIdx = tableTops.count { cy > it }
                bands.getOrPut(bandIdx) { ArrayList() }.add(ln)
            }
            for ((_, bandLines) in bands) {
                val (_, reflowedBandText) = OcrPreprocessEngine.sortLinesReadingOrder(bandLines, enableXyCut = true)
                if (reflowedBandText.isBlank()) continue
                val formattedParagraphs = ArrayList<String>()
                for (para in reflowedBandText.split('\n')) {
                    if (para.isBlank()) continue
                    val (fmtLine, extracted) = OcrLayoutEngine.formatLineWithMath(para, inlineOnly = false)
                    allFormulas.addAll(extracted)
                    if (fmtLine.isNotBlank()) formattedParagraphs.add(fmtLine)
                }
                if (formattedParagraphs.isNotEmpty()) {
                    val yTop = bandLines.minOf { it.top }.toFloat()
                    blocks.add(PageBlock(yTop = yTop, kind = "text", markdown = formattedParagraphs.joinToString("\n")))
                }
            }
        }

        blocks.sortBy { it.yTop }
        val richSb = StringBuilder()
        var prevKind: String? = null
        val tableMds = ArrayList<String>()
        val tableHtmls = ArrayList<String>()

        for (b in blocks) {
            if (b.kind == "table") {
                tableMds.add(b.markdown)
                if (b.html.isNotBlank()) tableHtmls.add(b.html)
            }
            if (richSb.isEmpty()) {
                richSb.append(b.markdown)
            } else if (b.kind == "text" && prevKind == "text") {
                richSb.append('\n').append(b.markdown)
            } else {
                richSb.append("\n\n").append(b.markdown)
            }
            prevKind = b.kind
        }

        return OcrLayoutResult(
            plainText = plainReadingText.ifBlank { heuristic.plainText },
            richMarkdown = richSb.toString().trim(),
            hasTable = tableMds.isNotEmpty(),
            tableMarkdown = tableMds.joinToString("\n\n").trim(),
            tableHtml = tableHtmls.joinToString("\n").trim(),
            formulas = allFormulas.distinct(),
        )
    }

    private fun findTableCandidateRegions(
        imgW: Int,
        imgH: Int,
        lines: List<OcrLineItem>,
        gridRules: DetectedGridRules,
        hasExplicitGrid: Boolean,
    ): List<IntArray> {
        if (gridRules.horizontalYs.size >= 2 && gridRules.verticalXs.size >= 2) {
            val gx1 = (gridRules.verticalXs.first() - 16).coerceIn(0, imgW - 1)
            val gy1 = (gridRules.horizontalYs.first() - 16).coerceIn(0, imgH - 1)
            val gx2 = (gridRules.verticalXs.last() + 16).coerceIn(gx1 + 1, imgW)
            val gy2 = (gridRules.horizontalYs.last() + 16).coerceIn(gy1 + 1, imgH)
            return listOf(intArrayOf(gx1, gy1, gx2, gy2))
        }

        if (hasExplicitGrid) {
            val x1 = (lines.minOf { it.left } - 16).coerceIn(0, imgW - 1)
            val y1 = (lines.minOf { it.top } - 16).coerceIn(0, imgH - 1)
            val x2 = (lines.maxOf { it.right } + 16).coerceIn(x1 + 1, imgW)
            val y2 = (lines.maxOf { it.bottom } + 16).coerceIn(y1 + 1, imgH)
            return listOf(intArrayOf(x1, y1, x2, y2))
        }

        // Group visual rows and locate contiguous multi-cell row bands
        val visualRows = OcrPreprocessEngine.groupVisualLines(lines)
        val heights = lines.map { it.height }.sorted()
        val medH = heights[heights.size / 2].coerceAtLeast(10)
        val regions = ArrayList<IntArray>()
        var i = 0
        while (i < visualRows.size) {
            if (visualRows[i].size >= 2) {
                val start = i
                var end = i
                var j = i + 1
                while (j < visualRows.size) {
                    val gapY = visualRows[j].minOf { it.top } - visualRows[end].maxOf { it.bottom }
                    if (gapY > medH * 4) break
                    if (visualRows[j].size >= 2) {
                        end = j
                        j++
                    } else if (
                        j + 1 < visualRows.size &&
                        visualRows[j + 1].size >= 2 &&
                        (visualRows[j + 1].minOf { it.top } - visualRows[j].maxOf { it.bottom }) <= medH * 3
                    ) {
                        end = j + 1
                        j += 2
                    } else {
                        break
                    }
                }
                if (end - start + 1 >= 2) {
                    val bandBoxes = visualRows.subList(start, end + 1).flatten()
                    val x1 = (bandBoxes.minOf { it.left } - 16).coerceIn(0, imgW - 1)
                    val y1 = (bandBoxes.minOf { it.top } - 16).coerceIn(0, imgH - 1)
                    val x2 = (bandBoxes.maxOf { it.right } + 16).coerceIn(x1 + 1, imgW)
                    val y2 = (bandBoxes.maxOf { it.bottom } + 16).coerceIn(y1 + 1, imgH)
                    regions.add(intArrayOf(x1, y1, x2, y2))
                }
                i = end + 1
            } else {
                i++
            }
        }
        return regions
    }

    /**
     * Pure-Kotlin morphological horizontal + vertical line intersection check matching
     * `_has_explicit_table_grid` in `ocr-hub/src/ocr_hub/table_markdown.py`.
     */
    internal fun hasMorphologicalTableGrid(img: ArgbImage): Boolean {
        val w = img.width
        val h = img.height
        if (w < 64 || h < 64) return false
        val maxSide = 768
        val work = if (max(w, h) > maxSide) {
            val sc = maxSide.toFloat() / max(w, h).toFloat()
            OcrPreprocessEngine.resizeBilinear(img, max(32, (w * sc).toInt()), max(32, (h * sc).toInt()))
        } else {
            img
        }
        val rules = OcrLayoutEngine.detectGridRulesFromArgb(work.pixels, work.width, work.height)
        return rules.horizontalYs.size >= 2 && rules.verticalXs.size >= 2
    }

    private fun matchCellsWithIndices(
        structureTokens: List<String>,
        cellBboxes: List<FloatArray>,
        ocrBoxesXyxy: List<FloatArray>,
        ocrLines: List<OcrLineItem>,
    ): Triple<String, Set<Int>, List<String>> {
        if (cellBboxes.isEmpty() || ocrBoxesXyxy.isEmpty()) {
            return Triple("", emptySet(), emptyList())
        }

        val numCells = cellBboxes.size
        val predRects = Array(numCells) { idx ->
            val b = cellBboxes[idx]
            if (b.size >= 8) {
                val minX = minOf(b[0], b[2], b[4], b[6])
                val minY = minOf(b[1], b[3], b[5], b[7])
                val maxX = maxOf(b[0], b[2], b[4], b[6])
                val maxY = maxOf(b[1], b[3], b[5], b[7])
                floatArrayOf(minX, minY, maxX, maxY)
            } else {
                floatArrayOf(b[0], b[1], b[2], b[3])
            }
        }

        val validCells = BooleanArray(numCells) { i ->
            predRects[i][2] > predRects[i][0] && predRects[i][3] > predRects[i][1]
        }
        if (validCells.none { it }) return Triple("", emptySet(), emptyList())

        var xMinTable = Float.POSITIVE_INFINITY
        var yMinTable = Float.POSITIVE_INFINITY
        var xMaxTable = Float.NEGATIVE_INFINITY
        var yMaxTable = Float.NEGATIVE_INFINITY
        for (i in 0 until numCells) {
            if (!validCells[i]) continue
            val r = predRects[i]
            if (r[0] < xMinTable) xMinTable = r[0]
            if (r[1] < yMinTable) yMinTable = r[1]
            if (r[2] > xMaxTable) xMaxTable = r[2]
            if (r[3] > yMaxTable) yMaxTable = r[3]
        }

        val matched = HashMap<Int, MutableList<Int>>()
        val matchedOcrIndices = LinkedHashSet<Int>()

        for (ocrIdx in ocrBoxesXyxy.indices) {
            val g = ocrBoxesXyxy[ocrIdx]
            val gx1 = g[0]
            val gy1 = g[1]
            val gx2 = g[2]
            val gy2 = g[3]
            if (
                gy2 < yMinTable - 4f ||
                gy1 > yMaxTable + 4f ||
                gx2 < xMinTable - 4f ||
                gx1 > xMaxTable + 4f
            ) {
                continue
            }

            val areaGt = max(0f, gx2 - gx1) * max(0f, gy2 - gy1)
            var bestCell = -1
            var bestIou = 0f
            var bestL1 = Float.POSITIVE_INFINITY

            for (cIdx in 0 until numCells) {
                if (!validCells[cIdx]) continue
                val p = predRects[cIdx]
                val ix1 = max(gx1, p[0])
                val iy1 = max(gy1, p[1])
                val ix2 = min(gx2, p[2])
                val iy2 = min(gy2, p[3])
                val inter = max(0f, ix2 - ix1) * max(0f, iy2 - iy1)
                val areaPred = max(0f, p[2] - p[0]) * max(0f, p[3] - p[1])
                val union = areaGt + areaPred - inter
                val iou = if (union > 0f) inter / max(union, 1e-12f) else 0f

                if (iou > 1e-8f) {
                    val disTl = abs(p[0] - gx1) + abs(p[1] - gy1)
                    val disBr = abs(p[2] - gx2) + abs(p[3] - gy2)
                    val l1 = disTl + disBr + min(disTl, disBr)
                    if (iou > bestIou + 1e-7f || (abs(iou - bestIou) <= 1e-7f && l1 < bestL1)) {
                        bestIou = iou
                        bestL1 = l1
                        bestCell = cIdx
                    }
                }
            }

            if (bestCell < 0) {
                val cx = 0.5f * (gx1 + gx2)
                val cy = 0.5f * (gy1 + gy2)
                if (cx in xMinTable..xMaxTable && cy in yMinTable..yMaxTable) {
                    var minL1 = Float.POSITIVE_INFINITY
                    for (cIdx in 0 until numCells) {
                        if (!validCells[cIdx]) continue
                        val p = predRects[cIdx]
                        val disTl = abs(p[0] - gx1) + abs(p[1] - gy1)
                        val disBr = abs(p[2] - gx2) + abs(p[3] - gy2)
                        val l1 = disTl + disBr + min(disTl, disBr)
                        if (l1 < minL1) {
                            minL1 = l1
                            bestCell = cIdx
                        }
                    }
                }
            }

            if (bestCell >= 0) {
                matched.getOrPut(bestCell) { ArrayList() }.add(ocrIdx)
                matchedOcrIndices.add(ocrIdx)
            }
        }

        val formulas = ArrayList<String>()
        fun cellHtmlText(cellIdx: Int): String {
            val idxs = matched[cellIdx] ?: return ""
            val cellLines = idxs.map { ocrLines[it] }
            val rawTxt = if (cellLines.size == 1) {
                OcrSmartFormatter.proofreadText(cellLines[0].text)
            } else {
                OcrPreprocessEngine.sortLinesReadingOrder(cellLines, enableXyCut = false).second
                    .replace('\n', ' ')
            }
            val (formatted, extracted) = OcrLayoutEngine.formatLineWithMath(rawTxt, inlineOnly = true)
            formulas.addAll(extracted)
            return escapeHtmlText(formatted)
        }

        val parts = StringBuilder("<table>")
        var nextBboxIdx = 0
        var inOpenTd = false
        var openTdIdx = -1

        for (tag in structureTokens) {
            if (tag == "<thead>" || tag == "</thead>" || tag == "<tbody>" || tag == "</tbody>") {
                continue
            }
            when {
                tag == "<td></td>" -> {
                    if (inOpenTd) {
                        parts.append(cellHtmlText(openTdIdx)).append("</td>")
                        inOpenTd = false
                        openTdIdx = -1
                    }
                    val cellIdx = nextBboxIdx++
                    parts.append("<td>").append(cellHtmlText(cellIdx)).append("</td>")
                }
                tag == "<td" || tag == "<td>" -> {
                    if (inOpenTd) {
                        parts.append(cellHtmlText(openTdIdx)).append("</td>")
                    }
                    openTdIdx = nextBboxIdx++
                    inOpenTd = true
                    parts.append(tag)
                }
                "</td>" in tag -> {
                    if (inOpenTd) {
                        parts.append(cellHtmlText(openTdIdx)).append(tag)
                        inOpenTd = false
                        openTdIdx = -1
                    }
                }
                tag == "</tr>" || tag == "</table>" -> {
                    if (inOpenTd) {
                        parts.append(cellHtmlText(openTdIdx)).append("</td>")
                        inOpenTd = false
                        openTdIdx = -1
                    }
                    parts.append(tag)
                }
                else -> parts.append(tag)
            }
        }
        if (inOpenTd) {
            parts.append(cellHtmlText(openTdIdx)).append("</td>")
        }
        parts.append("</table>")
        return Triple(parts.toString(), matchedOcrIndices, formulas)
    }

    /**
     * Pure-Kotlin `<table>` parser honoring `colspan` and `rowspan`, returning
     * `(gfmMarkdown, styledRnTableHtml, totalCellCount)`.
     */
    internal fun htmlTableToMarkdownAndStyledHtml(html: String): Triple<String, String, Int> {
        if (html.isBlank()) return Triple("", "", 0)
        val lower = html.lowercase()
        if ("<td" !in lower && "<th" !in lower) return Triple("", "", 0)

        val grid = ArrayList<MutableList<String>>()
        val occupied = HashSet<Long>()
        var rowIdx = -1
        var colIdx = 0
        var inTd = false
        val tdBuf = StringBuilder()
        var tdColspan = 1
        var tdRowspan = 1

        fun occKey(r: Int, c: Int): Long = (r.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)

        fun ensureCell(r: Int, c: Int) {
            while (grid.size <= r) grid.add(ArrayList())
            while (grid[r].size <= c) grid[r].add("")
        }

        fun flushTd() {
            if (!inTd) return
            if (rowIdx < 0) rowIdx = 0
            while (occKey(rowIdx, colIdx) in occupied) {
                colIdx++
            }
            val unescaped = unescapeHtmlText(tdBuf.toString())
            val collapsed = collapseWhitespace(unescaped)
            val r0 = rowIdx
            val c0 = colIdx
            for (dr in 0 until tdRowspan) {
                for (dc in 0 until tdColspan) {
                    ensureCell(r0 + dr, c0 + dc)
                    occupied.add(occKey(r0 + dr, c0 + dc))
                }
            }
            grid[r0][c0] = collapsed
            colIdx += tdColspan
            inTd = false
            tdBuf.setLength(0)
        }

        var pos = 0
        val len = html.length
        while (pos < len) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) {
                if (inTd) tdBuf.append(html, pos, len)
                break
            }
            if (lt > pos && inTd) {
                tdBuf.append(html, pos, lt)
            }
            val gt = html.indexOf('>', lt + 1)
            if (gt < 0) break

            val rawTag = html.substring(lt + 1, gt).trim()
            pos = gt + 1
            if (rawTag.isEmpty()) continue

            if (rawTag[0] == '/') {
                val endName = rawTag.substring(1).trim().lowercase()
                if (endName == "td" || endName == "th" || endName == "tr" || endName == "table") {
                    flushTd()
                }
            } else {
                val spaceIdx = rawTag.indexOfFirst { it.isWhitespace() || it == '/' }
                val tagName = (if (spaceIdx >= 0) rawTag.substring(0, spaceIdx) else rawTag).lowercase()
                when (tagName) {
                    "tr" -> {
                        flushTd()
                        rowIdx++
                        colIdx = 0
                    }
                    "td", "th" -> {
                        flushTd()
                        if (rowIdx < 0) {
                            rowIdx = 0
                            colIdx = 0
                        }
                        while (occKey(rowIdx, colIdx) in occupied) {
                            colIdx++
                        }
                        tdColspan = extractIntAttr(rawTag, "colspan", defaultVal = 1).coerceIn(1, 64)
                        tdRowspan = extractIntAttr(rawTag, "rowspan", defaultVal = 1).coerceIn(1, 128)
                        inTd = true
                        tdBuf.setLength(0)
                    }
                    "br" -> if (inTd) tdBuf.append(' ')
                }
            }
        }
        flushTd()

        val maxRows = rowIdx + 1
        val trimmed = if (maxRows > 0 && maxRows <= grid.size) grid.subList(0, maxRows) else grid
        val rows = trimmed.filter { it.isNotEmpty() }
        if (rows.isEmpty()) return Triple("", "", 0)

        val nCols = rows.maxOf { it.size }
        val totalCells = rows.size * nCols
        if (nCols < 1 || totalCells < 2) return Triple("", "", totalCells)

        val normalized = rows.map { r ->
            List(nCols) { idx -> r.getOrElse(idx) { "" } }
        }
        val nonEmpty = normalized.sumOf { r -> r.count { it.isNotEmpty() } }
        if (nonEmpty == 0) return Triple("", "", 0)

        val headers = normalized.first()
        val bodyRows = normalized.drop(1)
        val md = OcrLayoutEngine.renderGfmTable(headers, bodyRows)
        val styledHtml = OcrLayoutEngine.renderHtmlTable(headers, bodyRows)
        return Triple(md, styledHtml, totalCells)
    }

    private fun extractIntAttr(rawTag: String, attrName: String, defaultVal: Int): Int {
        val lower = rawTag.lowercase()
        val key = "$attrName="
        val idx = lower.indexOf(key)
        if (idx < 0) return defaultVal
        var p = idx + key.length
        while (p < rawTag.length && rawTag[p].isWhitespace()) p++
        if (p >= rawTag.length) return defaultVal
        val quote = if (rawTag[p] == '"' || rawTag[p] == '\'') rawTag[p++] else '\u0000'
        val start = p
        while (p < rawTag.length) {
            val ch = rawTag[p]
            if (quote != '\u0000') {
                if (ch == quote) break
            } else if (ch.isWhitespace() || ch == '/') {
                break
            }
            p++
        }
        return rawTag.substring(start, p).trim().toIntOrNull() ?: defaultVal
    }

    private fun collapseWhitespace(s: String): String {
        val sb = StringBuilder(s.length)
        var inWs = false
        for (ch in s) {
            if (ch.isWhitespace()) {
                if (!inWs && sb.isNotEmpty()) {
                    sb.append(' ')
                }
                inWs = true
            } else {
                sb.append(ch)
                inWs = false
            }
        }
        return sb.toString().trim()
    }

    private fun escapeHtmlText(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    private fun unescapeHtmlText(raw: String): String =
        raw.replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
}
