package com.yellowdking.runnote.ui.editors

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.theme.parseHexColor
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal enum class SketchElementKind {
    STROKE,
    SHAPE,
}

internal data class SketchSelection(
    val kind: SketchElementKind,
    val id: String,
)

internal enum class SketchHandle {
    NW,
    NE,
    SE,
    SW,
    START,
    END,
}

internal data class SketchHandlePoint(
    val handle: SketchHandle,
    val worldPos: Offset,
)

internal fun resolveSketchColor(
    rawColor: String?,
    fallback: Color,
    inkColor: Color = Color(0xFF162A2E),
): Color {
    val clean = rawColor?.trim().orEmpty()
    if (clean.isEmpty()) return fallback
    if (clean.equals("ink", ignoreCase = true)) return inkColor
    return parseHexColor(clean, fallback)
}

internal fun getStrokeWorldBounds(stroke: SketchStroke): Rect? {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    for (pt in stroke.points) {
        if (pt.size >= 2) {
            val x = pt[0].toFloat()
            val y = pt[1].toFloat()
            minX = min(minX, x)
            minY = min(minY, y)
            maxX = max(maxX, x)
            maxY = max(maxY, y)
        }
    }
    if (!minX.isFinite() || !minY.isFinite()) return null
    val pad = (stroke.width.toFloat() / 2f).coerceAtLeast(3f)
    return Rect(minX - pad, minY - pad, max(minX + pad, maxX + pad), max(minY + pad, maxY + pad))
}

internal fun getShapeWorldBounds(shape: SketchShapeItem): Rect {
    return when (shape.resolvedType) {
        "line", "arrow" -> {
            val ax = (shape.x1 ?: shape.x).toFloat()
            val ay = (shape.y1 ?: shape.y).toFloat()
            val bx = (shape.x2 ?: (shape.x + shape.w)).toFloat()
            val by = (shape.y2 ?: (shape.y + shape.h)).toFloat()
            val l = min(ax, bx)
            val t = min(ay, by)
            val r = max(l + 4f, max(ax, bx))
            val b = max(t + 4f, max(ay, by))
            Rect(l, t, r, b)
        }
        "text" -> {
            val fs = (shape.fontSize ?: 15.0).coerceIn(10.0, 48.0)
            val estW = max(60.0, if (shape.w > 0.0) shape.w else shape.text.length * fs * 0.9)
            val lineCount = max(1, shape.text.lines().size)
            val estH = max(24.0, if (shape.h > 0.0) shape.h else lineCount * fs * 1.45)
            val l = shape.x.toFloat()
            val t = shape.y.toFloat()
            Rect(l, t, l + estW.toFloat(), t + estH.toFloat())
        }
        else -> {
            val l = min(shape.x, shape.x + shape.w).toFloat()
            val t = min(shape.y, shape.y + shape.h).toFloat()
            val r = max(l + 4f, max(shape.x, shape.x + shape.w).toFloat())
            val b = max(t + 4f, max(shape.y, shape.y + shape.h).toFloat())
            Rect(l, t, r, b)
        }
    }
}

internal fun getSelectionHandles(shape: SketchShapeItem): List<SketchHandlePoint> {
    return when (shape.resolvedType) {
        "line", "arrow" -> listOf(
            SketchHandlePoint(
                SketchHandle.START,
                Offset((shape.x1 ?: shape.x).toFloat(), (shape.y1 ?: shape.y).toFloat()),
            ),
            SketchHandlePoint(
                SketchHandle.END,
                Offset((shape.x2 ?: (shape.x + shape.w)).toFloat(), (shape.y2 ?: (shape.y + shape.h)).toFloat()),
            ),
        )
        else -> {
            val b = getShapeWorldBounds(shape)
            listOf(
                SketchHandlePoint(SketchHandle.NW, Offset(b.left, b.top)),
                SketchHandlePoint(SketchHandle.NE, Offset(b.right, b.top)),
                SketchHandlePoint(SketchHandle.SE, Offset(b.right, b.bottom)),
                SketchHandlePoint(SketchHandle.SW, Offset(b.left, b.bottom)),
            )
        }
    }
}

internal fun hitTestHandle(
    shape: SketchShapeItem,
    worldPt: Offset,
    handleTol: Float,
): SketchHandle? {
    val t = shape.resolvedType
    if (t == "line" || t == "arrow") {
        val ax = (shape.x1 ?: shape.x).toFloat()
        val ay = (shape.y1 ?: shape.y).toFloat()
        val bx = (shape.x2 ?: (shape.x + shape.w)).toFloat()
        val by = (shape.y2 ?: (shape.y + shape.h)).toFloat()
        val len = hypot((bx - ax).toDouble(), (by - ay).toDouble()).toFloat()
        val midX = (ax + bx) * 0.5f
        val midY = (ay + by) * 0.5f
        val distMid = hypot((worldPt.x - midX).toDouble(), (worldPt.y - midY).toDouble()).toFloat()
        val effTol = if (distMid < max(12f, len * 0.25f)) min(handleTol, len * 0.32f) else handleTol
        var bestHandle: SketchHandle? = null
        var bestDist = effTol
        for (hp in getSelectionHandles(shape)) {
            val d = hypot((worldPt.x - hp.worldPos.x).toDouble(), (worldPt.y - hp.worldPos.y).toDouble()).toFloat()
            if (d <= bestDist) {
                bestDist = d
                bestHandle = hp.handle
            }
        }
        return bestHandle
    }

    val b = getShapeWorldBounds(shape)
    val coreInsetX = min(b.width * 0.25f, handleTol * 0.65f)
    val coreInsetY = min(b.height * 0.25f, handleTol * 0.65f)
    if (
        worldPt.x > b.left + coreInsetX &&
        worldPt.x < b.right - coreInsetX &&
        worldPt.y > b.top + coreInsetY &&
        worldPt.y < b.bottom - coreInsetY
    ) {
        return null
    }
    val insideBox = worldPt.x in b.left..b.right && worldPt.y in b.top..b.bottom
    val effTol = if (insideBox) min(handleTol, max(8f, min(b.width, b.height) * 0.26f)) else handleTol

    var bestHandle: SketchHandle? = null
    var bestDist = effTol
    for (hp in getSelectionHandles(shape)) {
        val d = hypot((worldPt.x - hp.worldPos.x).toDouble(), (worldPt.y - hp.worldPos.y).toDouble()).toFloat()
        if (d <= bestDist) {
            bestDist = d
            bestHandle = hp.handle
        }
    }
    return bestHandle
}

internal fun isClosedStroke(stroke: SketchStroke): Boolean {
    if (stroke.tool == "eraser" || stroke.points.size < 4) return false
    val b = getStrokeWorldBounds(stroke) ?: return false
    if (b.width < 16f || b.height < 16f) return false
    val first = stroke.points.firstOrNull { it.size >= 2 } ?: return false
    val last = stroke.points.lastOrNull { it.size >= 2 } ?: return false
    val closeDist = hypot(first[0] - last[0], first[1] - last[1]).toFloat()
    return closeDist <= max(28f, max(b.width, b.height) * 0.38f)
}

internal fun pointInStrokePolygon(pt: Offset, stroke: SketchStroke): Boolean {
    val pts = stroke.points.filter { it.size >= 2 }
    if (pts.size < 3) return false
    val wx = pt.x.toDouble()
    val wy = pt.y.toDouble()
    var inside = false
    var j = pts.lastIndex
    for (i in pts.indices) {
        val xi = pts[i][0]
        val yi = pts[i][1]
        val xj = pts[j][0]
        val yj = pts[j][1]
        val denom = if (abs(yj - yi) < 1e-9) 1e-9 else (yj - yi)
        val intersects = ((yi > wy) != (yj > wy)) && (wx < (xj - xi) * (wy - yi) / denom + xi)
        if (intersects) inside = !inside
        j = i
    }
    return inside
}

internal fun hitTestShapeBorder(
    shape: SketchShapeItem,
    pt: Offset,
    strokeTol: Float,
): Boolean {
    val halfSw = ((shape.width ?: shape.strokeWidth).toFloat() / 2f).coerceAtLeast(1f)
    val tol = strokeTol + halfSw
    return when (shape.resolvedType) {
        "line", "arrow" -> {
            val a = Offset((shape.x1 ?: shape.x).toFloat(), (shape.y1 ?: shape.y).toFloat())
            val b = Offset((shape.x2 ?: (shape.x + shape.w)).toFloat(), (shape.y2 ?: (shape.y + shape.h)).toFloat())
            distToWorldSegment(pt, a, b) <= tol
        }
        "text" -> {
            val b = getShapeWorldBounds(shape)
            pt.x in (b.left - strokeTol)..(b.right + strokeTol) &&
                pt.y in (b.top - strokeTol)..(b.bottom + strokeTol)
        }
        "circle", "ellipse" -> {
            val b = getShapeWorldBounds(shape)
            val rx = max(2f, b.width / 2f)
            val ry = max(2f, b.height / 2f)
            val cx = b.center.x
            val cy = b.center.y
            val normR = hypot(((pt.x - cx) / rx).toDouble(), ((pt.y - cy) / ry).toDouble()).toFloat()
            if (shape.fill.isNotBlank() && normR <= 1f) return true
            val minR = min(rx, ry)
            abs(normR - 1f) * minR <= tol
        }
        else -> {
            val b = getShapeWorldBounds(shape)
            val inOuter = pt.x in (b.left - tol)..(b.right + tol) && pt.y in (b.top - tol)..(b.bottom + tol)
            if (!inOuter) return false
            if (shape.fill.isNotBlank()) return true
            val edges = listOf(
                Offset(b.left, b.top) to Offset(b.right, b.top),
                Offset(b.right, b.top) to Offset(b.right, b.bottom),
                Offset(b.right, b.bottom) to Offset(b.left, b.bottom),
                Offset(b.left, b.bottom) to Offset(b.left, b.top),
            )
            edges.any { (a, e) -> distToWorldSegment(pt, a, e) <= tol }
        }
    }
}

internal fun hitTestShapeInterior(
    shape: SketchShapeItem,
    pt: Offset,
    boxPad: Float,
): Boolean {
    return when (shape.resolvedType) {
        "circle", "ellipse" -> {
            val b = getShapeWorldBounds(shape)
            val rx = max(2f, b.width / 2f) + boxPad
            val ry = max(2f, b.height / 2f) + boxPad
            val normR = hypot(((pt.x - b.center.x) / rx).toDouble(), ((pt.y - b.center.y) / ry).toDouble())
            normR <= 1.0
        }
        "rect" -> {
            val b = getShapeWorldBounds(shape)
            pt.x in (b.left - boxPad)..(b.right + boxPad) &&
                pt.y in (b.top - boxPad)..(b.bottom + boxPad)
        }
        else -> false
    }
}

internal fun hitTestTopElement(
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
    worldPt: Offset,
    zoom: Float,
): SketchSelection? {
    val safeZoom = zoom.coerceAtLeast(0.1f)
    val strokeTol = 20f / safeZoom
    val boxPad = 14f / safeZoom

    // 1. Topmost text box (box + boxPad)
    for (sh in shapes.asReversed()) {
        if (sh.id.isNotBlank() && sh.resolvedType == "text" && hitTestShapeBorder(sh, worldPt, boxPad)) {
            return SketchSelection(SketchElementKind.SHAPE, sh.id)
        }
    }

    // 2. Topmost non-text shape border (or filled interior)
    for (sh in shapes.asReversed()) {
        if (sh.id.isNotBlank() && sh.resolvedType != "text" && hitTestShapeBorder(sh, worldPt, strokeTol)) {
            return SketchSelection(SketchElementKind.SHAPE, sh.id)
        }
    }

    // 3. Topmost non-eraser stroke
    for (st in strokes.asReversed()) {
        if (st.id.isNotBlank() && st.tool != "eraser" && hitTestStroke(st, worldPt, strokeTol)) {
            return SketchSelection(SketchElementKind.STROKE, st.id)
        }
    }

    // 4. Interior fallback for unfilled shapes OR closed hand-drawn strokes — smallest area wins
    var bestSel: SketchSelection? = null
    var bestArea = Float.POSITIVE_INFINITY
    for (sh in shapes.asReversed()) {
        if (sh.id.isBlank()) continue
        if (hitTestShapeInterior(sh, worldPt, boxPad)) {
            val b = getShapeWorldBounds(sh)
            val area = max(1f, b.width) * max(1f, b.height)
            if (area < bestArea) {
                bestArea = area
                bestSel = SketchSelection(SketchElementKind.SHAPE, sh.id)
            }
        }
    }
    for (st in strokes.asReversed()) {
        if (st.id.isBlank() || !isClosedStroke(st)) continue
        val b = getStrokeWorldBounds(st) ?: continue
        if (pointInStrokePolygon(worldPt, st)) {
            val area = max(1f, b.width) * max(1f, b.height)
            if (area < bestArea) {
                bestArea = area
                bestSel = SketchSelection(SketchElementKind.STROKE, st.id)
            }
        }
    }
    return bestSel
}

internal fun getSelectionWorldBounds(
    selection: Set<SketchSelection>,
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
): Rect? {
    if (selection.isEmpty()) return null
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    for (sel in selection) {
        val b = when (sel.kind) {
            SketchElementKind.STROKE -> strokes.firstOrNull { it.id == sel.id }?.let { getStrokeWorldBounds(it) }
            SketchElementKind.SHAPE -> shapes.firstOrNull { it.id == sel.id }?.let { getShapeWorldBounds(it) }
        } ?: continue
        minX = min(minX, b.left)
        minY = min(minY, b.top)
        maxX = max(maxX, b.right)
        maxY = max(maxY, b.bottom)
    }
    if (!minX.isFinite() || !minY.isFinite()) return null
    return Rect(minX, minY, max(minX + 1f, maxX), max(minY + 1f, maxY))
}

internal fun hitTestElementsInMarquee(
    marqueeWorld: Rect,
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
): Set<SketchSelection> {
    val norm = Rect(
        min(marqueeWorld.left, marqueeWorld.right),
        min(marqueeWorld.top, marqueeWorld.bottom),
        max(marqueeWorld.left, marqueeWorld.right),
        max(marqueeWorld.top, marqueeWorld.bottom),
    )
    if (norm.width < 4f && norm.height < 4f) return emptySet()
    val hits = LinkedHashSet<SketchSelection>()
    for (st in strokes) {
        if (st.id.isBlank() || st.tool == "eraser") continue
        val b = getStrokeWorldBounds(st) ?: continue
        if (b.overlaps(norm)) {
            hits.add(SketchSelection(SketchElementKind.STROKE, st.id))
        }
    }
    for (sh in shapes) {
        if (sh.id.isBlank()) continue
        val b = getShapeWorldBounds(sh)
        if (b.overlaps(norm)) {
            hits.add(SketchSelection(SketchElementKind.SHAPE, sh.id))
        }
    }
    return hits
}

internal fun translateStroke(stroke: SketchStroke, dx: Float, dy: Float): SketchStroke {
    val dxd = dx.toDouble()
    val dyd = dy.toDouble()
    val movedPts = stroke.points.map { pt ->
        if (pt.size >= 2) {
            listOf(pt[0] + dxd, pt[1] + dyd) + pt.drop(2)
        } else {
            pt
        }
    }
    return stroke.copy(points = movedPts)
}

internal fun translateShape(shape: SketchShapeItem, dx: Float, dy: Float): SketchShapeItem {
    val dxd = dx.toDouble()
    val dyd = dy.toDouble()
    return shape.copy(
        x = shape.x + dxd,
        y = shape.y + dyd,
        x1 = shape.x1?.plus(dxd),
        y1 = shape.y1?.plus(dyd),
        x2 = shape.x2?.plus(dxd),
        y2 = shape.y2?.plus(dyd),
    )
}

internal fun resizeShape(
    orig: SketchShapeItem,
    handle: SketchHandle,
    curWorld: Offset,
): SketchShapeItem {
    val t = orig.resolvedType
    if (t == "line" || t == "arrow") {
        var nx1 = orig.x1 ?: orig.x
        var ny1 = orig.y1 ?: orig.y
        var nx2 = orig.x2 ?: (orig.x + orig.w)
        var ny2 = orig.y2 ?: (orig.y + orig.h)
        when (handle) {
            SketchHandle.START -> {
                nx1 = curWorld.x.toDouble()
                ny1 = curWorld.y.toDouble()
            }
            SketchHandle.END -> {
                nx2 = curWorld.x.toDouble()
                ny2 = curWorld.y.toDouble()
            }
            else -> {}
        }
        return orig.copy(
            x = nx1,
            y = ny1,
            w = nx2 - nx1,
            h = ny2 - ny1,
            x1 = nx1,
            y1 = ny1,
            x2 = nx2,
            y2 = ny2,
        )
    }

    val origBounds = getShapeWorldBounds(orig)
    var left = origBounds.left.toDouble()
    var top = origBounds.top.toDouble()
    var right = origBounds.right.toDouble()
    var bottom = origBounds.bottom.toDouble()

    val minW = if (t == "text") 48.0 else 16.0
    val minH = if (t == "text") 20.0 else 16.0

    when (handle) {
        SketchHandle.NW -> {
            left = min(curWorld.x.toDouble(), right - minW)
            top = min(curWorld.y.toDouble(), bottom - minH)
        }
        SketchHandle.NE -> {
            right = max(curWorld.x.toDouble(), left + minW)
            top = min(curWorld.y.toDouble(), bottom - minH)
        }
        SketchHandle.SE -> {
            right = max(curWorld.x.toDouble(), left + minW)
            bottom = max(curWorld.y.toDouble(), top + minH)
        }
        SketchHandle.SW -> {
            left = min(curWorld.x.toDouble(), right - minW)
            bottom = max(curWorld.y.toDouble(), top + minH)
        }
        else -> {}
    }

    val newW = max(minW, right - left)
    val newH = max(minH, bottom - top)
    val newFontSize = if (t == "text") {
        val baseH = max(20.0, origBounds.height.toDouble())
        val baseFs = orig.fontSize ?: 15.0
        (baseFs * (newH / baseH)).coerceIn(12.0, 48.0)
    } else {
        orig.fontSize
    }
    return orig.copy(
        x = left,
        y = top,
        w = newW,
        h = newH,
        fontSize = newFontSize,
    )
}

internal fun duplicateStroke(
    stroke: SketchStroke,
    offsetWorld: Double = 18.0,
): SketchStroke {
    val moved = translateStroke(stroke, offsetWorld.toFloat(), offsetWorld.toFloat())
    return moved.copy(id = "st_${UUID.randomUUID().toString().take(8)}")
}

internal fun duplicateShape(
    shape: SketchShapeItem,
    offsetWorld: Double = 18.0,
): SketchShapeItem {
    val moved = translateShape(shape, offsetWorld.toFloat(), offsetWorld.toFloat())
    return moved.copy(id = "sh_${UUID.randomUUID().toString().take(8)}")
}

internal fun distToWorldSegment(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 1e-4f) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble()).toFloat()
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * dx
    val projY = a.y + t * dy
    return hypot((p.x - projX).toDouble(), (p.y - projY).toDouble()).toFloat()
}
