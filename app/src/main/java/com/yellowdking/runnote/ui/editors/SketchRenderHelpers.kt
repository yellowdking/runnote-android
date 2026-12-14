package com.yellowdking.runnote.ui.editors

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

@Serializable
internal data class SketchShapeItem(
    val id: String = "",
    val type: String = "",
    val kind: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val w: Double = 0.0,
    val h: Double = 0.0,
    val x1: Double? = null,
    val y1: Double? = null,
    val x2: Double? = null,
    val y2: Double? = null,
    val color: String = "#4B8B78",
    val strokeWidth: Double = 3.0,
    val width: Double? = null,
    val radius: Double? = null,
    val fontSize: Double? = null,
    val fill: String = "",
    val text: String = "",
) {
    val resolvedType: String
        get() = type.ifBlank { kind }.ifBlank { "rect" }

    fun normalizedForSave(): SketchShapeItem {
        val safeId = id.ifBlank { "sh_${UUID.randomUUID().toString().take(8)}" }
        val t = resolvedType
        val effW = width ?: strokeWidth
        return copy(id = safeId, type = t, kind = t, strokeWidth = effW, width = effW)
    }
}

internal fun computeSketchBounds(
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
): Rect? {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY

    for (st in strokes) {
        if (st.tool == "eraser") continue
        for (p in st.points) {
            if (p.size >= 2) {
                val x = p[0].toFloat()
                val y = p[1].toFloat()
                minX = min(minX, x); minY = min(minY, y)
                maxX = max(maxX, x); maxY = max(maxY, y)
            }
        }
    }
    for (sh in shapes) {
        val x1 = (sh.x1 ?: sh.x).toFloat()
        val y1 = (sh.y1 ?: sh.y).toFloat()
        val x2 = (sh.x2 ?: (sh.x + max(24.0, sh.w))).toFloat()
        val y2 = (sh.y2 ?: (sh.y + max(20.0, sh.h))).toFloat()
        minX = min(minX, min(x1, x2)); minY = min(minY, min(y1, y2))
        maxX = max(maxX, max(x1, x2)); maxY = max(maxY, max(y1, y2))
    }

    if (!minX.isFinite() || !minY.isFinite()) return null
    return Rect(minX, minY, max(minX + 1f, maxX), max(minY + 1f, maxY))
}

internal fun DrawScope.drawSketchShape(
    shape: SketchShapeItem,
    toScreen: (Offset) -> Offset,
    zoom: Float,
    scale: Float,
    fallbackColor: Color,
    textColor: Color,
    textMeasurer: TextMeasurer,
) {
    val color = resolveSketchColor(shape.color, fallbackColor)
    val sw = ((shape.width ?: shape.strokeWidth).toFloat() * scale).coerceAtLeast(1.2f)
    when (shape.resolvedType) {
        "rect" -> {
            val l = min(shape.x, shape.x + shape.w).toFloat()
            val t = min(shape.y, shape.y + shape.h).toFloat()
            val rw = kotlin.math.abs(shape.w).toFloat()
            val rh = kotlin.math.abs(shape.h).toFloat()
            val tl = toScreen(Offset(l, t))
            val sz = Size(rw * scale, rh * scale)
            val radPx = ((shape.radius ?: 0.0).toFloat() * scale).coerceIn(0f, min(sz.width, sz.height) / 2f)
            if (shape.fill.isNotBlank()) {
                val fillCol = resolveSketchColor(shape.fill, color).copy(alpha = 0.14f)
                if (radPx > 0.5f) {
                    drawRoundRect(color = fillCol, topLeft = tl, size = sz, cornerRadius = CornerRadius(radPx, radPx), style = Fill)
                } else {
                    drawRect(color = fillCol, topLeft = tl, size = sz, style = Fill)
                }
            }
            if (radPx > 0.5f) {
                drawRoundRect(color = color, topLeft = tl, size = sz, cornerRadius = CornerRadius(radPx, radPx), style = Stroke(width = sw))
            } else {
                drawRect(color = color, topLeft = tl, size = sz, style = Stroke(width = sw))
            }
        }
        "circle", "ellipse" -> {
            val l = min(shape.x, shape.x + shape.w).toFloat()
            val t = min(shape.y, shape.y + shape.h).toFloat()
            val rw = kotlin.math.abs(shape.w).toFloat()
            val rh = kotlin.math.abs(shape.h).toFloat()
            val tl = toScreen(Offset(l, t))
            val sz = Size(rw * scale, rh * scale)
            if (shape.fill.isNotBlank()) {
                val fillCol = resolveSketchColor(shape.fill, color).copy(alpha = 0.14f)
                drawOval(color = fillCol, topLeft = tl, size = sz, style = Fill)
            }
            drawOval(color = color, topLeft = tl, size = sz, style = Stroke(width = sw))
        }
        "line", "arrow" -> {
            val p1 = toScreen(Offset((shape.x1 ?: shape.x).toFloat(), (shape.y1 ?: shape.y).toFloat()))
            val p2 = toScreen(Offset((shape.x2 ?: (shape.x + shape.w)).toFloat(), (shape.y2 ?: (shape.y + shape.h)).toFloat()))
            drawLine(color = color, start = p1, end = p2, strokeWidth = sw, cap = StrokeCap.Round)
            if (shape.resolvedType == "arrow") {
                val angle = atan2((p2.y - p1.y).toDouble(), (p2.x - p1.x).toDouble())
                val headLen = (12f * scale).coerceIn(10f, 36f)
                val a1 = angle - Math.PI / 6.0
                val a2 = angle + Math.PI / 6.0
                drawLine(
                    color = color,
                    start = p2,
                    end = Offset((p2.x - headLen * cos(a1)).toFloat(), (p2.y - headLen * sin(a1)).toFloat()),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = color,
                    start = p2,
                    end = Offset((p2.x - headLen * cos(a2)).toFloat(), (p2.y - headLen * sin(a2)).toFloat()),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
        }
        "text" -> if (shape.text.isNotBlank()) {
            val tl = toScreen(Offset(shape.x.toFloat(), shape.y.toFloat()))
            val maxW = if (shape.w > 24.0) (shape.w.toFloat() * scale).roundToInt().coerceAtLeast(32) else Constraints.Infinity
            val baseFs = (shape.fontSize ?: 15.0).toFloat()
            val layout = textMeasurer.measure(
                text = shape.text,
                style = TextStyle(
                    color = if (shape.color.isNotBlank()) resolveSketchColor(shape.color, textColor) else textColor,
                    fontSize = (baseFs * zoom).coerceIn(8f, 48f).sp,
                ),
                constraints = Constraints(maxWidth = maxW),
            )
            drawText(layout, topLeft = tl)
        }
    }
}

internal fun DrawScope.drawSketchSelectionOverlay(
    bounds: Rect,
    handles: List<SketchHandlePoint>,
    toScreen: (Offset) -> Offset,
    accentColor: Color,
    surfaceColor: Color,
) {
    val tl = toScreen(Offset(bounds.left, bounds.top))
    val br = toScreen(Offset(bounds.right, bounds.bottom))
    val boxSize = Size(max(4f, br.x - tl.x), max(4f, br.y - tl.y))
    drawRect(
        color = accentColor.copy(alpha = 0.04f),
        topLeft = tl,
        size = boxSize,
        style = Fill,
    )
    drawRect(
        color = accentColor,
        topLeft = tl,
        size = boxSize,
        style = Stroke(
            width = 1.6.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f),
        ),
    )
    val handleR = 6.5.dp.toPx()
    val strokeW = 2.dp.toPx()
    for (hp in handles) {
        val c = toScreen(hp.worldPos)
        drawCircle(color = surfaceColor, radius = handleR, center = c)
        drawCircle(color = accentColor, radius = handleR, center = c, style = Stroke(width = strokeW))
    }
}

internal fun DrawScope.drawSketchMarqueeOverlay(
    marqueeWorld: Rect,
    toScreen: (Offset) -> Offset,
    accentColor: Color,
) {
    val l = min(marqueeWorld.left, marqueeWorld.right)
    val t = min(marqueeWorld.top, marqueeWorld.bottom)
    val r = max(marqueeWorld.left, marqueeWorld.right)
    val b = max(marqueeWorld.top, marqueeWorld.bottom)
    val tl = toScreen(Offset(l, t))
    val br = toScreen(Offset(r, b))
    val sz = Size(max(2f, br.x - tl.x), max(2f, br.y - tl.y))
    drawRect(color = accentColor.copy(alpha = 0.12f), topLeft = tl, size = sz, style = Fill)
    drawRect(color = accentColor, topLeft = tl, size = sz, style = Stroke(width = 1.4.dp.toPx()))
}

internal fun DrawScope.drawStrokePath(
    pts: List<Offset>,
    color: Color,
    strokeWidth: Float,
) {
    if (pts.size == 1) {
        drawCircle(color = color, radius = strokeWidth / 2f, center = pts[0])
        return
    }
    val path = Path().apply {
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            quadraticTo(prev.x, prev.y, (prev.x + cur.x) / 2f, (prev.y + cur.y) / 2f)
        }
        lineTo(pts.last().x, pts.last().y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

internal fun hitTestStroke(stroke: SketchStroke, pt: Offset, tol: Float): Boolean {
    val pts = stroke.points.mapNotNull {
        if (it.size >= 2) Offset(it[0].toFloat(), it[1].toFloat()) else null
    }
    if (pts.isEmpty()) return false
    val r = tol + stroke.width.toFloat() / 2f
    if (pts.size == 1) {
        return hypot((pt.x - pts[0].x).toDouble(), (pt.y - pts[0].y).toDouble()) <= r
    }
    for (i in 1 until pts.size) {
        if (distToSegment(pt, pts[i - 1], pts[i]) <= r) return true
    }
    return false
}

internal fun hitTestShape(shape: SketchShapeItem, pt: Offset, tol: Float): Boolean {
    return when (shape.resolvedType) {
        "line", "arrow" -> {
            val a = Offset((shape.x1 ?: shape.x).toFloat(), (shape.y1 ?: shape.y).toFloat())
            val b = Offset((shape.x2 ?: (shape.x + shape.w)).toFloat(), (shape.y2 ?: (shape.y + shape.h)).toFloat())
            distToSegment(pt, a, b) <= tol + 4f
        }
        "text" -> {
            val effW = max(60.0, if (shape.w > 0) shape.w else shape.text.length * 15.0).toFloat()
            val effH = max(24.0, if (shape.h > 0) shape.h else 24.0).toFloat()
            pt.x in (shape.x.toFloat() - tol)..(shape.x.toFloat() + effW + tol) &&
                pt.y in (shape.y.toFloat() - tol)..(shape.y.toFloat() + effH + tol)
        }
        else -> {
            val left = shape.x.toFloat() - tol
            val top = shape.y.toFloat() - tol
            val right = (shape.x + shape.w).toFloat() + tol
            val bottom = (shape.y + shape.h).toFloat() + tol
            pt.x in left..right && pt.y in top..bottom
        }
    }
}

private fun distToSegment(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 1e-4f) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble()).toFloat()
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * dx
    val projY = a.y + t * dy
    return hypot((p.x - projX).toDouble(), (p.y - projY).toDouble()).toFloat()
}

private fun contrastInkForWhiteBg(argb: Int): Int {
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val lum = 0.299 * r + 0.587 * g + 0.114 * b
    return if (lum > 215.0) 0xFF1A1D1F.toInt() else (argb or (0xFF shl 24))
}

internal fun renderSketchBitmap(
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
    bgColor: Int,
    fallbackColor: Int,
    textColor: Int,
    maxEdge: Int,
    highContrastForOcr: Boolean = false,
): Bitmap? {
    val bounds = computeSketchBounds(strokes, shapes) ?: return null
    val minX = bounds.left
    val minY = bounds.top
    val maxX = bounds.right
    val maxY = bounds.bottom

    val pad = 40f
    val worldW = max(200f, maxX - minX + pad * 2f)
    val worldH = max(200f, maxY - minY + pad * 2f)
    val baseScale = if (highContrastForOcr) 2.5f else 2f
    val bmpW = (worldW * baseScale).roundToInt().coerceIn(1, maxEdge)
    val bmpH = (worldH * baseScale).roundToInt().coerceIn(1, maxEdge)
    val effScale = min(bmpW / worldW, bmpH / worldH)

    val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(bgColor)

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun sx(wx: Float) = (wx - minX + pad) * effScale
    fun sy(wy: Float) = (wy - minY + pad) * effScale

    for (st in strokes) {
        if (st.tool == "eraser") continue
        val pts = st.points.mapNotNull {
            if (it.size >= 2) Offset(sx(it[0].toFloat()), sy(it[1].toFloat())) else null
        }
        if (pts.isEmpty()) continue
        val rawArgb = resolveSketchColor(st.color, Color(fallbackColor))
            .copy(alpha = if (highContrastForOcr) 1f else st.opacity.toFloat().coerceIn(0.1f, 1f))
            .toArgb()
        paint.color = if (highContrastForOcr) contrastInkForWhiteBg(rawArgb) else rawArgb
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (st.width.toFloat() * effScale).coerceAtLeast(2f)
        if (pts.size == 1) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(pts[0].x, pts[0].y, paint.strokeWidth / 2f, paint)
        } else {
            val p = android.graphics.Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) {
                    val prev = pts[i - 1]
                    val cur = pts[i]
                    quadTo(prev.x, prev.y, (prev.x + cur.x) / 2f, (prev.y + cur.y) / 2f)
                }
                lineTo(pts.last().x, pts.last().y)
            }
            canvas.drawPath(p, paint)
        }
    }

    for (sh in shapes) {
        val rawC = resolveSketchColor(sh.color, Color(fallbackColor)).toArgb()
        val c = if (highContrastForOcr) contrastInkForWhiteBg(rawC) else rawC
        val strokeW = ((sh.width ?: sh.strokeWidth).toFloat() * effScale).coerceAtLeast(2f)
        when (sh.resolvedType) {
            "rect" -> {
                val l = sx(min(sh.x, sh.x + sh.w).toFloat())
                val t = sy(min(sh.y, sh.y + sh.h).toFloat())
                val r = sx(max(sh.x, sh.x + sh.w).toFloat())
                val b = sy(max(sh.y, sh.y + sh.h).toFloat())
                val rad = ((sh.radius ?: 0.0).toFloat() * effScale).coerceAtLeast(0f)
                if (!highContrastForOcr && sh.fill.isNotBlank()) {
                    paint.style = Paint.Style.FILL
                    paint.color = resolveSketchColor(sh.fill, Color(rawC)).copy(alpha = 0.14f).toArgb()
                    if (rad > 0.5f) canvas.drawRoundRect(l, t, r, b, rad, rad, paint)
                    else canvas.drawRect(l, t, r, b, paint)
                }
                paint.style = Paint.Style.STROKE
                paint.color = c
                paint.strokeWidth = strokeW
                if (rad > 0.5f) canvas.drawRoundRect(l, t, r, b, rad, rad, paint)
                else canvas.drawRect(l, t, r, b, paint)
            }
            "circle", "ellipse" -> {
                val l = sx(min(sh.x, sh.x + sh.w).toFloat())
                val t = sy(min(sh.y, sh.y + sh.h).toFloat())
                val r = sx(max(sh.x, sh.x + sh.w).toFloat())
                val b = sy(max(sh.y, sh.y + sh.h).toFloat())
                if (!highContrastForOcr && sh.fill.isNotBlank()) {
                    paint.style = Paint.Style.FILL
                    paint.color = resolveSketchColor(sh.fill, Color(rawC)).copy(alpha = 0.14f).toArgb()
                    canvas.drawOval(l, t, r, b, paint)
                }
                paint.style = Paint.Style.STROKE
                paint.color = c
                paint.strokeWidth = strokeW
                canvas.drawOval(l, t, r, b, paint)
            }
            "line", "arrow" -> {
                paint.style = Paint.Style.STROKE
                paint.color = c
                paint.strokeWidth = strokeW
                val x1 = sx((sh.x1 ?: sh.x).toFloat())
                val y1 = sy((sh.y1 ?: sh.y).toFloat())
                val x2 = sx((sh.x2 ?: (sh.x + sh.w)).toFloat())
                val y2 = sy((sh.y2 ?: (sh.y + sh.h)).toFloat())
                canvas.drawLine(x1, y1, x2, y2, paint)
                if (sh.resolvedType == "arrow") {
                    val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                    val headLen = (12f * effScale).coerceIn(10f, 40f)
                    val a1 = angle - Math.PI / 6.0
                    val a2 = angle + Math.PI / 6.0
                    canvas.drawLine(x2, y2, (x2 - headLen * cos(a1)).toFloat(), (y2 - headLen * sin(a1)).toFloat(), paint)
                    canvas.drawLine(x2, y2, (x2 - headLen * cos(a2)).toFloat(), (y2 - headLen * sin(a2)).toFloat(), paint)
                }
            }
            "text" -> if (sh.text.isNotBlank()) {
                paint.style = Paint.Style.FILL
                paint.color = if (sh.color.isNotBlank()) c else textColor
                val fs = (sh.fontSize ?: 15.0).toFloat() * effScale
                paint.textSize = fs
                val baseY = sy(sh.y.toFloat()) - paint.fontMetrics.ascent
                for ((lineIdx, lineStr) in sh.text.lines().withIndex()) {
                    canvas.drawText(lineStr, sx(sh.x.toFloat()), baseY + lineIdx * (fs * 1.3f), paint)
                }
            }
        }
    }
    return bitmap
}

internal fun rasterizeSketchForOcr(
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
): ByteArray? {
    return runCatching {
        val bmp = renderSketchBitmap(
            strokes = strokes,
            shapes = shapes,
            bgColor = 0xFFFFFFFF.toInt(),
            fallbackColor = 0xFF1A1D1F.toInt(),
            textColor = 0xFF1A1D1F.toInt(),
            maxEdge = 3840,
            highContrastForOcr = true,
        ) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        out.toByteArray()
    }.getOrNull()
}

internal fun exportSketchAndShare(
    context: Context,
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
    bgColor: Int,
    fallbackColor: Int,
    textColor: Int,
): Boolean {
    val bitmap = renderSketchBitmap(
        strokes = strokes,
        shapes = shapes,
        bgColor = bgColor,
        fallbackColor = fallbackColor,
        textColor = textColor,
        maxEdge = 2400,
        highContrastForOcr = false,
    ) ?: return false
    return runCatching {
        val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
        val file = File(dir, "sketch_${System.currentTimeMillis()}.png")
        file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bitmap.recycle()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享涂鸦"))
        true
    }.getOrDefault(false)
}
