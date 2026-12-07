package com.yellowdking.runnote.core.sketch

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.editors.SketchShapeItem
import com.yellowdking.runnote.ui.editors.rasterizeSketchForOcr
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Pure-Kotlin freehand geometric shape beautifier (`图形规整`) and handwriting recognizer (`手写转文字`).
 */
object SketchSmartEngine {

    private data class Pt(val x: Double, val y: Double)

    /**
     * Beautifies single-stroke freehand geometric shapes (straight lines, arrows, triangles,
     * rectangles, circles/ellipses) inside sketch JSON [content], leaving multi-turn handwriting
     * curves untouched. Returns `(updatedContent, beautifiedStrokeCount)`.
     */
    fun beautifyStrokes(content: JsonObject): Pair<JsonObject, Int> {
        val rawArr = content["strokes"] as? JsonArray ?: return content to 0
        val decoded = rawArr.mapNotNull { el ->
            runCatching { RunNoteJson.decodeFromJsonElement<SketchStroke>(el) }.getOrNull()
        }
        if (decoded.isEmpty()) return content to 0

        val (updatedStrokes, snappedCount) = beautifyStrokeList(decoded)
        if (snappedCount <= 0) return content to 0

        val nextStrokesJson = buildJsonArray {
            for (st in updatedStrokes) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(st)))
            }
        }
        val nextContent = buildJsonObject {
            for ((k, v) in content) {
                if (k == "strokes") put("strokes", nextStrokesJson) else put(k, v)
            }
        }
        return nextContent to snappedCount
    }

    fun beautifyStrokeList(strokes: List<SketchStroke>): Pair<List<SketchStroke>, Int> {
        var snapped = 0
        val result = strokes.map { stroke ->
            if (stroke.tool == "eraser") {
                stroke
            } else {
                val snappedPts = trySnapSingleStroke(stroke.points)
                if (snappedPts != null) {
                    snapped++
                    stroke.copy(points = snappedPts)
                } else {
                    stroke
                }
            }
        }
        return result to snapped
    }

    /**
     * Recognizes handwritten sketch [content] into text using cached ML Kit Digital Ink (if present)
     * or high-contrast white-background rasterization + offline/configured Chinese+English OCR.
     */
    suspend fun recognizeHandwriting(
        context: Context?,
        content: JsonObject,
        ocrConfig: OcrConfig = OcrConfig(mode = "offline"),
    ): OcrRecognizeResult = withContext(Dispatchers.IO) {
        val strokes = (content["strokes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchStroke>(it) }.getOrNull()
        }?.filter { it.tool != "eraser" && it.points.isNotEmpty() }.orEmpty()

        val shapes = (content["shapes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchShapeItem>(it) }.getOrNull()
        }.orEmpty()

        if (strokes.isEmpty() && shapes.isEmpty()) {
            return@withContext OcrRecognizeResult(ok = false, error = "画布为空", code = "EMPTY_SKETCH")
        }

        // 1. Try Digital Ink Recognition if model is already downloaded on device (never blocks on network)
        if (strokes.isNotEmpty() && shapes.isEmpty()) {
            val digitalInkText = tryRecognizeWithCachedDigitalInk(strokes)
            if (!digitalInkText.isNullOrBlank()) {
                return@withContext OcrRecognizeResult(ok = true, text = digitalInkText.trim(), elapsedMs = 12)
            }
        }

        // 2. Rasterize high-contrast black-on-white bitmap and run OfflineAiEngine / OcrClient
        val pngBytes = rasterizeSketchForOcr(strokes, shapes)
            ?: return@withContext OcrRecognizeResult(ok = false, error = "画布为空", code = "EMPTY_SKETCH")

        try {
            if (ocrConfig.mode.equals("offline", ignoreCase = true) || !ocrConfig.configured) {
                OfflineAiEngine.recognizeBytes(
                    bytes = pngBytes,
                    mime = "image/png",
                    format = "text",
                    context = context,
                )
            } else {
                OcrClient.recognizeBytes(
                    imageBytes = pngBytes,
                    mime = "image/png",
                    config = ocrConfig,
                    format = "text",
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            OcrRecognizeResult(ok = false, error = t.message ?: "识别失败", code = "HANDWRITING_ERR")
        }
    }

    private fun tryRecognizeWithCachedDigitalInk(strokes: List<SketchStroke>): String? {
        return try {
            val identifier = DigitalInkRecognitionModelIdentifier.fromLanguageTag("zh-Hans-CN")
                ?: DigitalInkRecognitionModelIdentifier.fromLanguageTag("zh-CN")
                ?: return null
            val model = DigitalInkRecognitionModel.builder(identifier).build()
            val manager = RemoteModelManager.getInstance()
            val downloaded = Tasks.await(manager.isModelDownloaded(model))
            if (!downloaded) return null

            val inkBuilder = Ink.builder()
            var syntheticTimeMs = 0L
            for (st in strokes) {
                val sb = Ink.Stroke.builder()
                for (pt in st.points) {
                    if (pt.size >= 2) {
                        sb.addPoint(Ink.Point.create(pt[0].toFloat(), pt[1].toFloat(), syntheticTimeMs))
                        syntheticTimeMs += 16L
                    }
                }
                inkBuilder.addStroke(sb.build())
                syntheticTimeMs += 120L
            }

            val recognizer = DigitalInkRecognition.getClient(
                DigitalInkRecognizerOptions.builder(model).build()
            )
            try {
                val res = Tasks.await(recognizer.recognize(inkBuilder.build()))
                res?.candidates?.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
            } finally {
                runCatching { recognizer.close() }
            }
        } catch (_: Throwable) {
            null
        }
    }

    // ---- Pure-Kotlin Geometric Recognizer & Snapper ----

    private fun trySnapSingleStroke(rawPoints: List<List<Double>>): List<List<Double>>? {
        if (rawPoints.size < 4) return null

        val pts = ArrayList<Pt>(rawPoints.size)
        for (rp in rawPoints) {
            if (rp.size < 2) continue
            val p = Pt(rp[0], rp[1])
            val prev = pts.lastOrNull()
            if (prev == null || hypot(p.x - prev.x, p.y - prev.y) > 0.25) {
                pts.add(p)
            }
        }
        if (pts.size < 4) return null

        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var pathLen = 0.0
        for (i in pts.indices) {
            val p = pts[i]
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            if (i > 0) {
                pathLen += hypot(p.x - pts[i - 1].x, p.y - pts[i - 1].y)
            }
        }

        val w = maxX - minX
        val h = maxY - minY
        val diag = hypot(w, h)
        if (diag < 18.0 || pathLen < 18.0) return null

        val pStart = pts.first()
        val pEnd = pts.last()
        val endDist = hypot(pEnd.x - pStart.x, pEnd.y - pStart.y)

        // 1. Straight Line Test
        if (endDist / pathLen >= 0.89) {
            val maxDev = maxDistanceToSegment(pts, pStart, pEnd)
            if (maxDev <= max(diag * 0.065, 5.5)) {
                // Skip if already a clean 2-point stroke
                if (pts.size <= 2) return null
                val snappedLine = snapAxisAlignedSegment(pStart, pEnd)
                return snappedLine.map { listOf(round2(it.x), round2(it.y)) }
            }
        }

        // 2. Closed Loop Shapes: Triangle, Rectangle, Circle / Ellipse
        val isClosed = endDist <= max(diag * 0.25, 22.0) &&
            pathLen >= diag * 1.75 &&
            pathLen <= diag * 4.6 &&
            w >= 14.0 &&
            h >= 14.0

        if (isClosed) {
            val closedPoly = if (endDist > 0.5) pts + pStart else pts
            val area = abs(shoelaceArea(closedPoly))
            val perim = pathLen + endDist
            val circularity = if (perim > 1e-3) (4.0 * PI * area) / (perim * perim) else 0.0

            val rdpRaw = ramerDouglasPeucker(pts, epsilon = diag * 0.068)
            val corners = extractClosedPolygonCorners(rdpRaw, diag)

            // 2a. Triangle (3 distinct crisp corners)
            if (corners.size == 3 && circularity >= 0.30) {
                val angles = polygonInteriorAnglesDeg(corners)
                val validAngles = angles.all { it in 20.0..145.0 }
                val edgeFit = maxDistanceToClosedPolygon(pts, corners)
                if (validAngles && edgeFit <= diag * 0.095) {
                    val tri = listOf(corners[0], corners[1], corners[2], corners[0])
                    return tri.map { listOf(round2(it.x), round2(it.y)) }
                }
            }

            // 2b. Rectangle / Quadrilateral (4 distinct near-90° corners)
            if (corners.size == 4 && circularity >= 0.45) {
                val angles = polygonInteriorAnglesDeg(corners)
                val validRightAngles = angles.all { it in 62.0..118.0 }
                val edgeFit = maxDistanceToClosedPolygon(pts, corners)
                if (validRightAngles && edgeFit <= diag * 0.10) {
                    val rectPts = snapRectangleCorners(corners, minX, minY, maxX, maxY)
                    return rectPts.map { listOf(round2(it.x), round2(it.y)) }
                }
            }

            // 2c. Circle / Ellipse (smooth radial fit + high circularity, no sharp acute corners)
            val cx = (minX + maxX) * 0.5
            val cy = (minY + maxY) * 0.5
            var rx = w * 0.5
            var ry = h * 0.5
            if (rx >= 8.0 && ry >= 8.0) {
                var sumNormErr = 0.0
                var maxNormErr = 0.0
                for (p in pts) {
                    val nr = hypot((p.x - cx) / rx, (p.y - cy) / ry)
                    val err = abs(nr - 1.0)
                    sumNormErr += err
                    if (err > maxNormErr) maxNormErr = err
                }
                val meanNormErr = sumNormErr / pts.size.toDouble()
                val aspectDiff = abs(w - h) / max(w, h)
                val hasSharpCorner = corners.size in 3..4 &&
                    polygonInteriorAnglesDeg(corners).any { it < 102.0 }

                if (!hasSharpCorner && circularity >= 0.72 && meanNormErr <= 0.135 && maxNormErr <= 0.30) {
                    if (aspectDiff <= 0.18) {
                        val rAvg = (rx + ry) * 0.5
                        rx = rAvg
                        ry = rAvg
                    }
                    val segments = 36
                    val ovalPts = ArrayList<List<Double>>(segments + 1)
                    for (k in 0..segments) {
                        val theta = (2.0 * PI * k.toDouble()) / segments.toDouble()
                        val px = cx + rx * cos(theta)
                        val py = cy + ry * sin(theta)
                        ovalPts.add(listOf(round2(px), round2(py)))
                    }
                    return ovalPts
                }
            }
        }

        // 3. Single-Stroke Arrow (long straight shaft + acute arrowhead hook at tail)
        if (!isClosed && endDist >= diag * 0.45) {
            val rdp = ramerDouglasPeucker(pts, epsilon = diag * 0.05)
            if (rdp.size == 3) {
                val tail = rdp[0]
                val tip = rdp[1]
                val wing = rdp[2]
                val shaftLen = hypot(tip.x - tail.x, tip.y - tail.y)
                val wingLen = hypot(wing.x - tip.x, wing.y - tip.y)
                if (shaftLen >= pathLen * 0.62 && wingLen in (diag * 0.08)..(diag * 0.38)) {
                    val turnDeg = interiorAngleDeg(tail, tip, wing)
                    if (turnDeg in 18.0..68.0) {
                        val shaftAngle = atan2(tip.y - tail.y, tip.x - tail.x)
                        val headLen = wingLen.coerceIn(12.0, shaftLen * 0.35)
                        val a1 = shaftAngle - PI / 6.0
                        val a2 = shaftAngle + PI / 6.0
                        val w1 = Pt(tip.x - headLen * cos(a1), tip.y - headLen * sin(a1))
                        val w2 = Pt(tip.x - headLen * cos(a2), tip.y - headLen * sin(a2))
                        return listOf(tail, tip, w1, tip, w2).map { listOf(round2(it.x), round2(it.y)) }
                    }
                }
            }
        }

        // Complex multi-turn curves / handwriting remain untouched
        return null
    }

    private fun snapAxisAlignedSegment(a: Pt, b: Pt): List<Pt> {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val angleDeg = abs(atan2(dy, dx) * 180.0 / PI)
        return when {
            angleDeg <= 3.5 || angleDeg >= 176.5 -> {
                val ym = (a.y + b.y) * 0.5
                listOf(Pt(a.x, ym), Pt(b.x, ym))
            }
            abs(angleDeg - 90.0) <= 3.5 -> {
                val xm = (a.x + b.x) * 0.5
                listOf(Pt(xm, a.y), Pt(xm, b.y))
            }
            else -> listOf(a, b)
        }
    }

    private fun snapRectangleCorners(
        corners: List<Pt>,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double,
    ): List<Pt> {
        var nearAxisCount = 0
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            val deg = abs(atan2(b.y - a.y, b.x - a.x) * 180.0 / PI)
            val axisAligned = deg <= 16.0 || deg >= 164.0 || abs(deg - 90.0) <= 16.0
            if (axisAligned) nearAxisCount++
        }
        return if (nearAxisCount >= 3) {
            listOf(
                Pt(minX, minY),
                Pt(maxX, minY),
                Pt(maxX, maxY),
                Pt(minX, maxY),
                Pt(minX, minY),
            )
        } else {
            corners + corners.first()
        }
    }

    private fun ramerDouglasPeucker(points: List<Pt>, epsilon: Double): List<Pt> {
        if (points.size <= 2) return points
        var maxDist = 0.0
        var splitIdx = 0
        val first = points.first()
        val last = points.last()
        for (i in 1 until points.lastIndex) {
            val d = pointToSegmentDist(points[i], first, last)
            if (d > maxDist) {
                maxDist = d
                splitIdx = i
            }
        }
        return if (maxDist > epsilon) {
            val left = ramerDouglasPeucker(points.subList(0, splitIdx + 1), epsilon)
            val right = ramerDouglasPeucker(points.subList(splitIdx, points.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(first, last)
        }
    }

    private fun extractClosedPolygonCorners(rdpPoints: List<Pt>, diag: Double): List<Pt> {
        if (rdpPoints.size < 3) return rdpPoints
        val verts = rdpPoints.toMutableList()
        // Merge closing vertex if near start vertex
        if (verts.size >= 4 && hypot(verts.last().x - verts.first().x, verts.last().y - verts.first().y) <= diag * 0.26) {
            val avg = Pt((verts.first().x + verts.last().x) * 0.5, (verts.first().y + verts.last().y) * 0.5)
            verts[0] = avg
            verts.removeAt(verts.lastIndex)
        }
        // Merge overly close adjacent vertices
        var merged = true
        while (merged && verts.size > 3) {
            merged = false
            for (i in verts.indices) {
                val nextIdx = (i + 1) % verts.size
                if (hypot(verts[nextIdx].x - verts[i].x, verts[nextIdx].y - verts[i].y) < diag * 0.12) {
                    verts[i] = Pt((verts[i].x + verts[nextIdx].x) * 0.5, (verts[i].y + verts[nextIdx].y) * 0.5)
                    verts.removeAt(nextIdx)
                    merged = true
                    break
                }
            }
        }
        // Remove near-collinear interior vertices (interior angle > 152 deg)
        var pruned = true
        while (pruned && verts.size > 3) {
            pruned = false
            for (i in verts.indices) {
                val prev = verts[(i - 1 + verts.size) % verts.size]
                val cur = verts[i]
                val next = verts[(i + 1) % verts.size]
                val ang = interiorAngleDeg(prev, cur, next)
                if (ang > 152.0) {
                    verts.removeAt(i)
                    pruned = true
                    break
                }
            }
        }
        return verts
    }

    private fun polygonInteriorAnglesDeg(corners: List<Pt>): List<Double> {
        if (corners.size < 3) return emptyList()
        return corners.indices.map { i ->
            val prev = corners[(i - 1 + corners.size) % corners.size]
            val cur = corners[i]
            val next = corners[(i + 1) % corners.size]
            interiorAngleDeg(prev, cur, next)
        }
    }

    private fun interiorAngleDeg(a: Pt, vertex: Pt, b: Pt): Double {
        val v1x = a.x - vertex.x
        val v1y = a.y - vertex.y
        val v2x = b.x - vertex.x
        val v2y = b.y - vertex.y
        val n1 = hypot(v1x, v1y)
        val n2 = hypot(v2x, v2y)
        if (n1 <= 1e-6 || n2 <= 1e-6) return 180.0
        val cosTheta = ((v1x * v2x + v1y * v2y) / (n1 * n2)).coerceIn(-1.0, 1.0)
        return acos(cosTheta) * 180.0 / PI
    }

    private fun maxDistanceToSegment(pts: List<Pt>, a: Pt, b: Pt): Double {
        var maxD = 0.0
        for (p in pts) {
            val d = pointToSegmentDist(p, a, b)
            if (d > maxD) maxD = d
        }
        return maxD
    }

    private fun maxDistanceToClosedPolygon(pts: List<Pt>, corners: List<Pt>): Double {
        if (corners.size < 2) return Double.MAX_VALUE
        var maxD = 0.0
        for (p in pts) {
            var minEdgeD = Double.MAX_VALUE
            for (i in corners.indices) {
                val a = corners[i]
                val b = corners[(i + 1) % corners.size]
                val d = pointToSegmentDist(p, a, b)
                if (d < minEdgeD) minEdgeD = d
            }
            if (minEdgeD > maxD) maxD = minEdgeD
        }
        return maxD
    }

    private fun pointToSegmentDist(p: Pt, a: Pt, b: Pt): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-9) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0.0, 1.0)
        val px = a.x + t * dx
        val py = a.y + t * dy
        return hypot(p.x - px, p.y - py)
    }

    private fun shoelaceArea(poly: List<Pt>): Double {
        if (poly.size < 3) return 0.0
        var sum = 0.0
        for (i in 0 until poly.lastIndex) {
            sum += poly[i].x * poly[i + 1].y - poly[i + 1].x * poly[i].y
        }
        return sum * 0.5
    }

    private fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0
}
