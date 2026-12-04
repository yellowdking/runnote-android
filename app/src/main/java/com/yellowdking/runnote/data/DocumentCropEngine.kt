package com.yellowdking.runnote.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class Point2D(
    val x: Double,
    val y: Double,
)

enum class AspectPreset(val key: String, val label: String) {
    AUTO("auto", "自动"),
    RATIO_16_9("16:9", "16:9"),
    RATIO_4_3("4:3", "4:3"),
    A4("a4", "A4"),
}

data class NormalizedQuad(
    val topLeft: Point2D,
    val topRight: Point2D,
    val bottomRight: Point2D,
    val bottomLeft: Point2D,
) {
    fun points(): List<Point2D> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun withCorner(index: Int, pt: Point2D): NormalizedQuad {
        val clamped = Point2D(pt.x.coerceIn(0.0, 1.0), pt.y.coerceIn(0.0, 1.0))
        return when (index) {
            0 -> copy(topLeft = clamped)
            1 -> copy(topRight = clamped)
            2 -> copy(bottomRight = clamped)
            3 -> copy(bottomLeft = clamped)
            else -> this
        }
    }

    /**
     * Rotates the normalized quad 90° clockwise in top-left Y-down [0..1] space:
     * (x, y) -> (1 - y, x), permuting corners [BL, TL, TR, BR] -> [TL', TR', BR', BL'].
     */
    fun rotatedClockwise(): NormalizedQuad {
        fun rotCW(p: Point2D) = Point2D(
            x = (1.0 - p.y).coerceIn(0.0, 1.0),
            y = p.x.coerceIn(0.0, 1.0),
        )
        return NormalizedQuad(
            topLeft = rotCW(bottomLeft),
            topRight = rotCW(topLeft),
            bottomRight = rotCW(topRight),
            bottomLeft = rotCW(bottomRight),
        )
    }

    val area: Double
        get() {
            val pts = points()
            var sum = 0.0
            for (i in 0 until 4) {
                val a = pts[i]
                val b = pts[(i + 1) % 4]
                sum += a.x * b.y - b.x * a.y
            }
            return abs(sum) * 0.5
        }

    val isConvex: Boolean
        get() {
            val pts = points()
            for (p in pts) {
                if (!p.x.isFinite() || !p.y.isFinite() || p.x < -1e-6 || p.x > 1.000001 || p.y < -1e-6 || p.y > 1.000001) {
                    return false
                }
            }
            if (area < 0.008) return false
            for (i in 0 until 4) {
                val prev = pts[(i + 3) % 4]
                val cur = pts[i]
                val next = pts[(i + 1) % 4]
                val ux = cur.x - prev.x
                val uy = cur.y - prev.y
                val vx = next.x - cur.x
                val vy = next.y - cur.y
                val cross = ux * vy - uy * vx
                // In top-left Y-down space, clockwise traversal TL->TR->BR->BL has positive cross product
                if (cross <= 1e-5) return false
                val lenU = hypot(ux, uy)
                val lenV = hypot(next.x - cur.x, next.y - cur.y)
                val backUx = prev.x - cur.x
                val backUy = prev.y - cur.y
                val lenBack = hypot(backUx, backUy)
                if (lenBack < 0.02 || lenV < 0.02) return false
                val cosAngle = ((backUx * vx + backUy * vy) / (lenBack * lenV)).coerceIn(-1.0, 1.0)
                val deg = acos(cosAngle) * 180.0 / PI
                if (deg < 22.0 || deg > 162.0) return false
                if (lenU < 0.02) return false
            }
            return true
        }

    companion object {
        val DEFAULT_INSET = NormalizedQuad(
            topLeft = Point2D(0.06, 0.06),
            topRight = Point2D(0.94, 0.06),
            bottomRight = Point2D(0.94, 0.94),
            bottomLeft = Point2D(0.06, 0.94),
        )

        val FULL = NormalizedQuad(
            topLeft = Point2D(0.0, 0.0),
            topRight = Point2D(1.0, 0.0),
            bottomRight = Point2D(1.0, 1.0),
            bottomLeft = Point2D(0.0, 1.0),
        )

        fun canonicalClockwise(rawPts: List<Point2D>): NormalizedQuad {
            require(rawPts.size == 4) { "Expected 4 points" }
            val cx = rawPts.sumOf { it.x } / 4.0
            val cy = rawPts.sumOf { it.y } / 4.0
            val sorted = rawPts.sortedBy { atan2(it.y - cy, it.x - cx) }
            var tlIdx = 0
            var bestScore = Double.POSITIVE_INFINITY
            for (i in 0 until 4) {
                val sc = sorted[i].x + sorted[i].y
                if (sc < bestScore) {
                    bestScore = sc
                    tlIdx = i
                }
            }
            return NormalizedQuad(
                topLeft = sorted[tlIdx],
                topRight = sorted[(tlIdx + 1) % 4],
                bottomRight = sorted[(tlIdx + 2) % 4],
                bottomLeft = sorted[(tlIdx + 3) % 4],
            )
        }
    }
}

data class NormalizedRect(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
) {
    fun clamped(): NormalizedRect {
        val cx = x.coerceIn(0.0, 0.96)
        val cy = y.coerceIn(0.0, 0.96)
        val cw = width.coerceIn(0.04, 1.0 - cx)
        val ch = height.coerceIn(0.03, 1.0 - cy)
        return NormalizedRect(cx, cy, cw, ch)
    }

    fun mirroredHorizontally(): NormalizedRect {
        val c = clamped()
        val mx = (1.0 - c.x - c.width).coerceIn(0.0, 1.0 - c.width)
        return c.copy(x = mx)
    }

    fun toCanonicalOddPage(currentPageOneBased: Int, mirrorEven: Boolean, isLandscapePage: Boolean = false): NormalizedRect {
        val c = clamped()
        return if (mirrorEven && !isLandscapePage && currentPageOneBased % 2 == 0) {
            c.mirroredHorizontally()
        } else {
            c
        }
    }

    fun forDisplayPage(pageOneBased: Int, mirrorEven: Boolean, isLandscapePage: Boolean = false): NormalizedRect {
        val c = clamped()
        return if (mirrorEven && !isLandscapePage && pageOneBased % 2 == 0) {
            c.mirroredHorizontally()
        } else {
            c
        }
    }

    fun toWireParam(): String {
        val c = clamped()
        return String.format(Locale.US, "%.4f_%.4f_%.4f_%.4f", c.x, c.y, c.width, c.height)
    }

    companion object {
        val DEFAULT_MAIN = NormalizedRect(0.05, 0.09, 0.90, 0.81)
        val DEFAULT_HEADER = NormalizedRect(0.05, 0.02, 0.90, 0.07)
        val DEFAULT_FOOTER = NormalizedRect(0.05, 0.90, 0.90, 0.08)
    }
}

data class PdfZonesConfig(
    val main: NormalizedRect? = NormalizedRect.DEFAULT_MAIN,
    val header: NormalizedRect? = null,
    val footer: NormalizedRect? = null,
    val mirrorEven: Boolean = false,
    val pageRangeSpec: String = "",
) {
    val activeZoneCount: Int
        get() = listOfNotNull(main, header, footer).size
}

data class ZoneTextPair(
    val text: String = "",
    val markdown: String = "",
)

data class PageZonePiece(
    val origPage: Int,
    val origEndPage: Int = origPage,
    val mainText: String = "",
    val mainMarkdown: String = "",
    val headerText: String = "",
    val footerText: String = "",
)

data class MultiZoneRecognizeResult(
    val ok: Boolean,
    val main: ZoneTextPair = ZoneTextPair(),
    val header: ZoneTextPair = ZoneTextPair(),
    val footer: ZoneTextPair = ZoneTextPair(),
    val merged: ZoneTextPair = ZoneTextPair(),
    val processedPages: Int = 0,
    val error: String = "",
    val code: String = "",
)

object DocumentCropEngine {
    const val MAX_WARP_OUTPUT_EDGE: Int = 3808
    const val MIN_WARP_OUTPUT_EDGE: Int = 960
    private const val MAX_WARP_SOURCE_DIM: Int = 4096
    private const val MAX_RECTIFIED_BYTES: Int = 8 * 1024 * 1024

    /**
     * Zhang & He (2007) single-view 2-vanishing-point physical aspect-ratio recovery (width / height)
     * with smooth 1-VP / fronto-parallel fallback to default camera focal length f0 = 0.78 * max(W, H).
     */
    fun estimatePhysicalAspectRatio(
        quad: NormalizedQuad,
        imgW: Int,
        imgH: Int,
        focal35mm: Double? = null,
    ): Double {
        val w = max(1, imgW).toDouble()
        val h = max(1, imgH).toDouble()
        val pTL = Point2D(quad.topLeft.x * w, quad.topLeft.y * h)
        val pTR = Point2D(quad.topRight.x * w, quad.topRight.y * h)
        val pBR = Point2D(quad.bottomRight.x * w, quad.bottomRight.y * h)
        val pBL = Point2D(quad.bottomLeft.x * w, quad.bottomLeft.y * h)

        val topLen = hypot(pTR.x - pTL.x, pTR.y - pTL.y)
        val botLen = hypot(pBR.x - pBL.x, pBR.y - pBL.y)
        val leftLen = hypot(pBL.x - pTL.x, pBL.y - pTL.y)
        val rightLen = hypot(pBR.x - pTR.x, pBR.y - pTR.y)
        val euclideanRatio = ((topLen + botLen) / max(1e-6, leftLen + rightLen)).coerceIn(0.2, 5.0)

        val cx = w * 0.5
        val cy = h * 0.5
        // Note: m1 = TL, m2 = TR, m3 = BL, m4 = BR
        val m1 = doubleArrayOf(pTL.x - cx, pTL.y - cy, 1.0)
        val m2 = doubleArrayOf(pTR.x - cx, pTR.y - cy, 1.0)
        val m3 = doubleArrayOf(pBL.x - cx, pBL.y - cy, 1.0)
        val m4 = doubleArrayOf(pBR.x - cx, pBR.y - cy, 1.0)

        fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        )
        fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        val c24 = cross(m2, m4)
        val c34 = cross(m3, m4)
        val denom2 = dot(c24, m3)
        val denom3 = dot(c34, m2)
        if (abs(denom2) < 1e-9 || abs(denom3) < 1e-9) return euclideanRatio

        val c14 = cross(m1, m4)
        val k2 = dot(c14, m3) / denom2
        val k3 = dot(c14, m2) / denom3
        if (!k2.isFinite() || !k3.isFinite() || k2 <= 0.05 || k3 <= 0.05) return euclideanRatio

        val n2x = k2 * m2[0] - m1[0]
        val n2y = k2 * m2[1] - m1[1]
        val n2z = k2 * m2[2] - m1[2]
        val n3x = k3 * m3[0] - m1[0]
        val n3y = k3 * m3[1] - m1[1]
        val n3z = k3 * m3[2] - m1[2]

        val diag = hypot(w, h)
        val sensorAspect = max(w, h) / min(w, h)
        val looksUncroppedSensor = abs(sensorAspect - 4.0 / 3.0) <= 0.05 || abs(sensorAspect - 16.0 / 9.0) <= 0.06
        val f0 = if (focal35mm != null && focal35mm in 12.0..120.0 && looksUncroppedSensor) {
            (focal35mm / 43.27) * diag
        } else {
            0.78 * max(w, h)
        }

        val fSq = if (abs(n2z * n3z) > 1e-6) {
            val fCandSq = -(n2x * n3x + n2y * n3y) / (n2z * n3z)
            if (fCandSq > 0.0) {
                val fCand = sqrt(fCandSq)
                if (fCand in (0.45 * diag)..(2.8 * diag)) fCandSq else f0 * f0
            } else {
                f0 * f0
            }
        } else {
            f0 * f0
        }

        val num = n2x * n2x + n2y * n2y + fSq * n2z * n2z
        val den = n3x * n3x + n3y * n3y + fSq * n3z * n3z
        if (num <= 1e-9 || den <= 1e-9) return euclideanRatio
        val r = sqrt(num / den)
        return if (r.isFinite()) r.coerceIn(0.2, 5.0) else euclideanRatio
    }

    fun resolveTargetDimensions(
        quad: NormalizedQuad,
        srcW: Int,
        srcH: Int,
        preset: AspectPreset,
        focal35mm: Double? = null,
        maxOutputEdge: Int = MAX_WARP_OUTPUT_EDGE,
    ): Pair<Int, Int> {
        val autoRatio = estimatePhysicalAspectRatio(quad, srcW, srcH, focal35mm)
        val ratio = when (preset) {
            AspectPreset.AUTO -> autoRatio
            AspectPreset.RATIO_16_9 -> 16.0 / 9.0
            AspectPreset.RATIO_4_3 -> 4.0 / 3.0
            AspectPreset.A4 -> if (autoRatio <= 1.0) 1.0 / sqrt(2.0) else sqrt(2.0)
        }.coerceIn(0.2, 5.0)

        val w = srcW.toDouble()
        val h = srcH.toDouble()
        val topPx = hypot((quad.topRight.x - quad.topLeft.x) * w, (quad.topRight.y - quad.topLeft.y) * h)
        val botPx = hypot((quad.bottomRight.x - quad.bottomLeft.x) * w, (quad.bottomRight.y - quad.bottomLeft.y) * h)
        val leftPx = hypot((quad.bottomLeft.x - quad.topLeft.x) * w, (quad.bottomLeft.y - quad.topLeft.y) * h)
        val rightPx = hypot((quad.bottomRight.x - quad.topRight.x) * w, (quad.bottomRight.y - quad.topRight.y) * h)
        val maxQuadEdge = max(max(topPx, botPx), max(leftPx, rightPx))
        val effMax = maxOutputEdge.coerceIn(MIN_WARP_OUTPUT_EDGE, MAX_WARP_OUTPUT_EDGE)
        val longEdge = maxQuadEdge.roundToInt().coerceIn(MIN_WARP_OUTPUT_EDGE, effMax)

        return if (ratio >= 1.0) {
            val outW = longEdge
            val outH = max(64, (longEdge / ratio).roundToInt())
            outW to outH
        } else {
            val outH = longEdge
            val outW = max(64, (longEdge * ratio).roundToInt())
            outW to outH
        }
    }

    /**
     * Heckbert (1989) closed-form 3x3 unit-square -> quad homography [a, b, c, d, e, f, g, h, 1.0]:
     * (0,0)->(x0,y0)=TL, (1,0)->(x1,y1)=TR, (1,1)->(x2,y2)=BR, (0,1)->(x3,y3)=BL.
     */
    fun computeHeckbertHomography(
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        x3: Double,
        y3: Double,
    ): DoubleArray {
        val dx1 = x1 - x2
        val dx2 = x3 - x2
        val sx = x0 - x1 + x2 - x3
        val dy1 = y1 - y2
        val dy2 = y3 - y2
        val sy = y0 - y1 + y2 - y3
        val det = dx1 * dy2 - dx2 * dy1
        val g: Double
        val h: Double
        if (abs(det) < 1e-11) {
            g = 0.0
            h = 0.0
        } else {
            g = (sx * dy2 - sy * dx2) / det
            h = (dx1 * sy - dy1 * sx) / det
        }
        val a = x1 - x0 + g * x1
        val b = x3 - x0 + h * x3
        val c = x0
        val d = y1 - y0 + g * y1
        val e = y3 - y0 + h * y3
        val f = y0
        return doubleArrayOf(a, b, c, d, e, f, g, h, 1.0)
    }

    fun warpPixelsBilinear(
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        quad: NormalizedQuad,
        outW: Int,
        outH: Int,
    ): IntArray {
        val wMax = (srcW - 1).coerceAtLeast(0).toDouble()
        val hMax = (srcH - 1).coerceAtLeast(0).toDouble()
        val hom = computeHeckbertHomography(
            x0 = quad.topLeft.x * wMax,
            y0 = quad.topLeft.y * hMax,
            x1 = quad.topRight.x * wMax,
            y1 = quad.topRight.y * hMax,
            x2 = quad.bottomRight.x * wMax,
            y2 = quad.bottomRight.y * hMax,
            x3 = quad.bottomLeft.x * wMax,
            y3 = quad.bottomLeft.y * hMax,
        )
        val a = hom[0]; val b = hom[1]; val c = hom[2]
        val d = hom[3]; val e = hom[4]; val f = hom[5]
        val g = hom[6]; val h = hom[7]

        val out = IntArray(outW * outH)
        val invOutW = 1.0 / outW.toDouble()
        val invOutH = 1.0 / outH.toDouble()
        val maxXIdx = srcW - 1
        val maxYIdx = srcH - 1

        for (j in 0 until outH) {
            val v = (j + 0.5) * invOutH
            var numX = b * v + c + a * (0.5 * invOutW)
            var numY = e * v + f + d * (0.5 * invOutW)
            var denW = h * v + 1.0 + g * (0.5 * invOutW)
            val stepX = a * invOutW
            val stepY = d * invOutW
            val stepW = g * invOutW
            val rowOff = j * outW

            for (i in 0 until outW) {
                val invW = if (abs(denW) > 1e-9) 1.0 / denW else 1.0
                val sx = (numX * invW).coerceIn(0.0, wMax)
                val sy = (numY * invW).coerceIn(0.0, hMax)
                val x0 = sx.toInt().coerceIn(0, maxXIdx)
                val y0 = sy.toInt().coerceIn(0, maxYIdx)
                val x1 = min(x0 + 1, maxXIdx)
                val y1 = min(y0 + 1, maxYIdx)
                val fx = (sx - x0).toFloat()
                val fy = (sy - y0).toFloat()
                val w00 = (1f - fx) * (1f - fy)
                val w10 = fx * (1f - fy)
                val w01 = (1f - fx) * fy
                val w11 = fx * fy

                val c00 = srcPixels[y0 * srcW + x0]
                val c10 = srcPixels[y0 * srcW + x1]
                val c01 = srcPixels[y1 * srcW + x0]
                val c11 = srcPixels[y1 * srcW + x1]

                val r = (
                    ((c00 ushr 16) and 0xFF) * w00 +
                        ((c10 ushr 16) and 0xFF) * w10 +
                        ((c01 ushr 16) and 0xFF) * w01 +
                        ((c11 ushr 16) and 0xFF) * w11
                    ).roundToInt().coerceIn(0, 255)
                val gr = (
                    ((c00 ushr 8) and 0xFF) * w00 +
                        ((c10 ushr 8) and 0xFF) * w10 +
                        ((c01 ushr 8) and 0xFF) * w01 +
                        ((c11 ushr 8) and 0xFF) * w11
                    ).roundToInt().coerceIn(0, 255)
                val bl = (
                    (c00 and 0xFF) * w00 +
                        (c10 and 0xFF) * w10 +
                        (c01 and 0xFF) * w01 +
                        (c11 and 0xFF) * w11
                    ).roundToInt().coerceIn(0, 255)

                out[rowOff + i] = (0xFF shl 24) or (r shl 16) or (gr shl 8) or bl
                numX += stepX
                numY += stepY
                denW += stepW
            }
        }
        return out
    }

    fun rotatePixelsQuarterTurns(pixels: IntArray, w: Int, h: Int, quarterTurnsClockwise: Int): Triple<IntArray, Int, Int> {
        val turns = ((quarterTurnsClockwise % 4) + 4) % 4
        if (turns == 0) return Triple(pixels, w, h)
        return when (turns) {
            1 -> {
                val out = IntArray(w * h)
                val outW = h
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        out[x * outW + (h - 1 - y)] = pixels[y * w + x]
                    }
                }
                Triple(out, h, w)
            }
            2 -> {
                val out = IntArray(w * h)
                val total = w * h
                for (i in 0 until total) {
                    out[total - 1 - i] = pixels[i]
                }
                Triple(out, w, h)
            }
            else -> {
                val out = IntArray(w * h)
                val outW = h
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        out[(w - 1 - x) * outW + y] = pixels[y * w + x]
                    }
                }
                Triple(out, h, w)
            }
        }
    }

    /**
     * Continuous-tone illumination normalization (never hard-binarizes):
     * - Light book/whiteboard (median background >= 125): shadow division + gentle contrast stretch.
     * - Dusty dark blackboard / dark classroom slide (median background < 125): glare suppression + smooth inversion.
     */
    fun applyContinuousToneEnhance(pixels: IntArray, w: Int, h: Int, inPlace: Boolean = false): IntArray {
        if (w <= 0 || h <= 0 || pixels.isEmpty()) return pixels
        val total = w * h

        fun lumaOf(argb: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return (77 * r + 150 * g + 29 * b) ushr 8
        }

        val gw = max(4, w / 16)
        val gh = max(4, h / 16)
        var grid = FloatArray(gw * gh)
        for (gy in 0 until gh) {
            val y0 = gy * h / gh
            val y1 = max(y0 + 1, (gy + 1) * h / gh)
            for (gx in 0 until gw) {
                val x0 = gx * w / gw
                val x1 = max(x0 + 1, (gx + 1) * w / gw)
                var sum = 0L
                var cnt = 0
                var yy = y0
                while (yy < y1) {
                    var xx = x0
                    val row = yy * w
                    while (xx < x1) {
                        sum += lumaOf(pixels[row + xx])
                        cnt++
                        xx += 2
                    }
                    yy += 2
                }
                grid[gy * gw + gx] = if (cnt > 0) sum.toFloat() / cnt else 128f
            }
        }

        repeat(2) {
            val next = FloatArray(gw * gh)
            for (gy in 0 until gh) {
                for (gx in 0 until gw) {
                    var s = 0f
                    var c = 0
                    for (dy in -1..1) {
                        val ny = (gy + dy).coerceIn(0, gh - 1)
                        for (dx in -1..1) {
                            val nx = (gx + dx).coerceIn(0, gw - 1)
                            s += grid[ny * gw + nx]
                            c++
                        }
                    }
                    next[gy * gw + gx] = s / c
                }
            }
            grid = next
        }

        val sortedBg = grid.clone().also { it.sort() }
        val medB = sortedBg[sortedBg.size / 2]
        val out = if (inPlace) pixels else IntArray(total)

        fun sampleBg(px: Int, py: Int): Float {
            val fx = ((px + 0.5f) * gw / w - 0.5f).coerceIn(0f, (gw - 1).toFloat())
            val fy = ((py + 0.5f) * gh / h - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val x0 = fx.toInt().coerceIn(0, gw - 1)
            val y0 = fy.toInt().coerceIn(0, gh - 1)
            val x1 = min(x0 + 1, gw - 1)
            val y1 = min(y0 + 1, gh - 1)
            val tx = fx - x0
            val ty = fy - y0
            val top = grid[y0 * gw + x0] * (1f - tx) + grid[y0 * gw + x1] * tx
            val bot = grid[y1 * gw + x0] * (1f - tx) + grid[y1 * gw + x1] * tx
            return top * (1f - ty) + bot * ty
        }

        if (medB >= 125f) {
            val hist = IntArray(256)
            var histSamples = 0
            var sy = 0
            while (sy < h) {
                val row = sy * w
                var sx = 0
                while (sx < w) {
                    val bg = max(32f, sampleBg(sx, sy))
                    val v = (255f * lumaOf(pixels[row + sx]) / bg).roundToInt().coerceIn(0, 255)
                    hist[v]++
                    histSamples++
                    sx += 2
                }
                sy += 2
            }
            val sampleTotal = max(1, histSamples)
            var acc = 0
            var pLow = 0
            val targetLow = (sampleTotal * 0.02).toInt()
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= targetLow) { pLow = v; break }
            }
            acc = 0
            var pHigh = 255
            val targetHigh = (sampleTotal * 0.985).toInt()
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= targetHigh) { pHigh = max(pLow + 16, v); break }
            }
            val span = (pHigh - pLow).toFloat()
            for (py in 0 until h) {
                val row = py * w
                for (px in 0 until w) {
                    val idx = row + px
                    val c = pixels[idx]
                    val yRaw = lumaOf(c)
                    val bg = max(32f, sampleBg(px, py))
                    val normV = (255f * yRaw / bg).roundToInt().coerceIn(0, 255)
                    val stretched = (((normV - pLow) * 255f) / span).roundToInt().coerceIn(0, 255)
                    val yOrig = max(1, yRaw)
                    val scale = stretched.toFloat() / yOrig.toFloat()
                    val paperBlend = if (stretched > 232) (stretched - 232) / 23f * 0.7f else 0f
                    val rRaw = (((c ushr 16) and 0xFF) * scale).coerceIn(0f, 255f)
                    val gRaw = (((c ushr 8) and 0xFF) * scale).coerceIn(0f, 255f)
                    val bRaw = ((c and 0xFF) * scale).coerceIn(0f, 255f)
                    val r = (rRaw * (1f - paperBlend) + stretched * paperBlend).roundToInt().coerceIn(0, 255)
                    val g = (gRaw * (1f - paperBlend) + stretched * paperBlend).roundToInt().coerceIn(0, 255)
                    val b = (bRaw * (1f - paperBlend) + stretched * paperBlend).roundToInt().coerceIn(0, 255)
                    out[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        } else {
            // Dark chalkboard / ceiling-lit dark PPT slide -> suppress glare > 242 and smoothly invert to dark-on-white
            for (py in 0 until h) {
                val row = py * w
                for (px in 0 until w) {
                    val idx = row + px
                    val yRaw = lumaOf(pixels[idx]).toFloat()
                    val yCapped = if (yRaw > 242f) 242f + (yRaw - 242f) * 0.25f else yRaw
                    val bg = sampleBg(px, py)
                    val delta = (yCapped - bg * 0.88f).coerceAtLeast(0f)
                    val inkStrength = (delta * 1.75f).coerceIn(0f, 255f)
                    val gray = (255f - inkStrength).roundToInt().coerceIn(0, 255)
                    out[idx] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                }
            }
        }
        return out
    }

    /**
     * Dual-cue ~320px luma auto-quad detector (Otsu largest foreground/dark component convex hull 4-gon
     * + Sobel border ray line fit), returning NormalizedQuad.DEFAULT_INSET when confidence is low.
     */
    fun detectAutoQuadFromPixels(pixels: IntArray, width: Int, height: Int): NormalizedQuad {
        if (width < 24 || height < 24 || pixels.size < width * height) return NormalizedQuad.DEFAULT_INSET
        val scale = min(1.0, 320.0 / max(width, height).toDouble())
        val lw = max(24, (width * scale).roundToInt())
        val lh = max(24, (height * scale).roundToInt())
        val rawY = IntArray(lw * lh)
        for (y in 0 until lh) {
            val sy = (y * height / lh).coerceIn(0, height - 1)
            val srcRow = sy * width
            val dstRow = y * lw
            for (x in 0 until lw) {
                val sx = (x * width / lw).coerceIn(0, width - 1)
                val c = pixels[srcRow + sx]
                rawY[dstRow + x] = (77 * ((c ushr 16) and 0xFF) + 150 * ((c ushr 8) and 0xFF) + 29 * (c and 0xFF)) ushr 8
            }
        }

        // Separable [1, 4, 6, 4, 1] / 16 Gaussian blur
        val tmpBlur = IntArray(lw * lh)
        val blurY = IntArray(lw * lh)
        val k = intArrayOf(1, 4, 6, 4, 1)
        for (y in 0 until lh) {
            val row = y * lw
            for (x in 0 until lw) {
                var s = 0
                for (d in -2..2) s += rawY[row + (x + d).coerceIn(0, lw - 1)] * k[d + 2]
                tmpBlur[row + x] = s ushr 4
            }
        }
        for (y in 0 until lh) {
            for (x in 0 until lw) {
                var s = 0
                for (d in -2..2) s += tmpBlur[(y + d).coerceIn(0, lh - 1) * lw + x] * k[d + 2]
                blurY[y * lw + x] = s ushr 4
            }
        }

        // Sobel gradients
        val gxArr = FloatArray(lw * lh)
        val gyArr = FloatArray(lw * lh)
        val magArr = FloatArray(lw * lh)
        for (y in 1 until lh - 1) {
            for (x in 1 until lw - 1) {
                val tl = blurY[(y - 1) * lw + (x - 1)]; val tc = blurY[(y - 1) * lw + x]; val tr = blurY[(y - 1) * lw + (x + 1)]
                val ml = blurY[y * lw + (x - 1)];                                           val mr = blurY[y * lw + (x + 1)]
                val bl = blurY[(y + 1) * lw + (x - 1)]; val bc = blurY[(y + 1) * lw + x]; val br = blurY[(y + 1) * lw + (x + 1)]
                val gx = ((tr + 2 * mr + br) - (tl + 2 * ml + bl)).toFloat()
                val gy = ((bl + 2 * bc + br) - (tl + 2 * tc + tr)).toFloat()
                val idx = y * lw + x
                gxArr[idx] = gx
                gyArr[idx] = gy
                magArr[idx] = hypot(gx, gy)
            }
        }

        fun scoreQuad(q: NormalizedQuad): Double {
            if (!q.isConvex) return -1.0
            val a = q.area
            if (a < 0.12 || a > 0.96) return -1.0
            val pts = q.points()
            var edgeGradSum = 0.0
            var inOutContrast = 0.0
            var samples = 0
            for (e in 0 until 4) {
                val p0 = pts[e]
                val p1 = pts[(e + 1) % 4]
                val ex = (p1.x - p0.x) * (lw - 1)
                val ey = (p1.y - p0.y) * (lh - 1)
                val len = hypot(ex, ey)
                if (len < 8.0) return -1.0
                // Inward normal for clockwise quad in Y-down is (-ey/len, ex/len)
                val nx = -ey / len
                val ny = ex / len
                val steps = max(12, len.toInt() / 2)
                for (s in 1 until steps) {
                    val t = s.toDouble() / steps.toDouble()
                    val px = p0.x * (lw - 1) + ex * t
                    val py = p0.y * (lh - 1) + ey * t
                    val ix = px.roundToInt().coerceIn(1, lw - 2)
                    val iy = py.roundToInt().coerceIn(1, lh - 2)
                    edgeGradSum += magArr[iy * lw + ix]
                    val inX = (px + nx * 3.0).roundToInt().coerceIn(0, lw - 1)
                    val inY = (py + ny * 3.0).roundToInt().coerceIn(0, lh - 1)
                    val outX = (px - nx * 3.0).roundToInt().coerceIn(0, lw - 1)
                    val outY = (py - ny * 3.0).coerceIn(0.0, (lh - 1).toDouble()).roundToInt()
                    inOutContrast += abs(blurY[inY * lw + inX] - blurY[outY * lw + outX])
                    samples++
                }
            }
            if (samples == 0) return -1.0
            val meanGrad = edgeGradSum / samples
            val meanContrast = inOutContrast / samples
            return meanGrad * (1.0 + 0.4 * (meanContrast / 64.0))
        }

        var bestQuad: NormalizedQuad? = null
        var bestScore = 36.0 // Minimum edge gradient confidence floor

        // Cue 1: Otsu threshold (test bright foreground AND dark foreground)
        val otsuT = computeOtsuThreshold(blurY)
        for (brightFg in booleanArrayOf(true, false)) {
            val cand = detectOtsuQuad(blurY, lw, lh, otsuT, brightFg)
            if (cand != null) {
                val sc = scoreQuad(cand)
                if (sc > bestScore) {
                    bestScore = sc
                    bestQuad = cand
                }
            }
        }

        // Cue 2: Center-region-seeded surface mask (captures classroom slides/boards/pages surrounded by clutter)
        val centerSamples = ArrayList<Int>(256)
        val cx0 = (lw * 0.28).toInt(); val cx1 = (lw * 0.72).toInt().coerceAtLeast(cx0 + 1)
        val cy0 = (lh * 0.28).toInt(); val cy1 = (lh * 0.72).toInt().coerceAtLeast(cy0 + 1)
        var cy = cy0
        while (cy < cy1) {
            val row = cy * lw
            var cx = cx0
            while (cx < cx1) {
                centerSamples.add(blurY[row + cx])
                cx += 2
            }
            cy += 2
        }
        if (centerSamples.size >= 16) {
            centerSamples.sort()
            val p15 = centerSamples[(centerSamples.size * 0.15).toInt()]
            val p85 = centerSamples[(centerSamples.size * 0.85).toInt()]
            val tol = ((p85 - p15) * 0.75 + 14.0).roundToInt().coerceIn(16, 48)
            val centerCand = detectBandQuad(blurY, lw, lh, p15 - tol, p85 + tol)
            if (centerCand != null) {
                val sc = scoreQuad(centerCand)
                if (sc > bestScore) {
                    bestScore = sc
                    bestQuad = centerCand
                }
            }
        }

        // Cue 3: Polarity-split Sobel border line intersection
        val sobelCand = detectSobelBorderQuad(gxArr, gyArr, magArr, lw, lh)
        if (sobelCand != null) {
            val sc = scoreQuad(sobelCand)
            if (sc > bestScore) {
                bestScore = sc
                bestQuad = sobelCand
            }
        }

        return bestQuad ?: NormalizedQuad.DEFAULT_INSET
    }

    private fun detectBandQuad(
        blurY: IntArray,
        lw: Int,
        lh: Int,
        minLuma: Int,
        maxLuma: Int,
    ): NormalizedQuad? {
        val total = lw * lh
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var bestComp: IntArray? = null
        var bestCount = 0

        for (start in 0 until total) {
            if (visited[start]) continue
            if (blurY[start] !in minLuma..maxLuma) {
                visited[start] = true
                continue
            }
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var borderTouches = 0
            while (head < tail) {
                val cur = queue[head++]
                val cy = cur / lw
                val cx = cur % lw
                if (cx == 0 || cx == lw - 1 || cy == 0 || cy == lh - 1) borderTouches++
                for (d in 0 until 4) {
                    val nx = cx + (if (d == 0) 1 else if (d == 1) -1 else 0)
                    val ny = cy + (if (d == 2) 1 else if (d == 3) -1 else 0)
                    if (nx in 0 until lw && ny in 0 until lh) {
                        val nIdx = ny * lw + nx
                        if (!visited[nIdx] && blurY[nIdx] in minLuma..maxLuma) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }
            val frac = tail.toDouble() / total.toDouble()
            val perim = 2 * (lw + lh)
            if (frac in 0.10..0.94 && borderTouches < perim * 0.68 && tail > bestCount) {
                bestCount = tail
                bestComp = queue.copyOfRange(0, tail)
            }
        }

        val comp = bestComp ?: return null
        val inComp = BooleanArray(total)
        for (idx in comp) inComp[idx] = true
        val boundary = ArrayList<Point2D>(min(comp.size, 2048))
        for (idx in comp) {
            val cy = idx / lw
            val cx = idx % lw
            val isBnd = cx == 0 || cx == lw - 1 || cy == 0 || cy == lh - 1 ||
                !inComp[idx - 1] || !inComp[idx + 1] || !inComp[idx - lw] || !inComp[idx + lw]
            if (isBnd) {
                boundary.add(Point2D(cx.toDouble() / (lw - 1).toDouble(), cy.toDouble() / (lh - 1).toDouble()))
            }
        }
        if (boundary.size < 12) return null
        val hull = convexHull2D(boundary)
        if (hull.size < 4) return null
        return fitMaxAreaQuadOnHull(hull)
    }

    private fun computeOtsuThreshold(values: IntArray): Int {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val total = values.size.toDouble()
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i]
        var sumB = 0.0
        var wB = 0.0
        var maxVar = -1.0
        var bestT = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB <= 0.0) continue
            val wF = total - wB
            if (wF <= 0.0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                bestT = t
            }
        }
        return bestT
    }

    private fun detectOtsuQuad(
        blurY: IntArray,
        lw: Int,
        lh: Int,
        threshold: Int,
        brightFg: Boolean,
    ): NormalizedQuad? {
        val total = lw * lh
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var bestComp: IntArray? = null
        var bestCount = 0

        for (start in 0 until total) {
            if (visited[start]) continue
            val isFg = if (brightFg) blurY[start] > threshold else blurY[start] < threshold
            if (!isFg) {
                visited[start] = true
                continue
            }
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var borderTouches = 0
            while (head < tail) {
                val cur = queue[head++]
                val cy = cur / lw
                val cx = cur % lw
                if (cx == 0 || cx == lw - 1 || cy == 0 || cy == lh - 1) borderTouches++
                for (d in 0 until 4) {
                    val nx = cx + (if (d == 0) 1 else if (d == 1) -1 else 0)
                    val ny = cy + (if (d == 2) 1 else if (d == 3) -1 else 0)
                    if (nx in 0 until lw && ny in 0 until lh) {
                        val nIdx = ny * lw + nx
                        if (!visited[nIdx]) {
                            val nFg = if (brightFg) blurY[nIdx] > threshold else blurY[nIdx] < threshold
                            if (nFg) {
                                visited[nIdx] = true
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }
            }
            val frac = tail.toDouble() / total.toDouble()
            val perim = 2 * (lw + lh)
            if (frac in 0.10..0.94 && borderTouches < perim * 0.65 && tail > bestCount) {
                bestCount = tail
                bestComp = queue.copyOfRange(0, tail)
            }
        }

        val comp = bestComp ?: return null
        val inComp = BooleanArray(total)
        for (idx in comp) inComp[idx] = true

        // Collect boundary points for monotone-chain convex hull
        val boundary = ArrayList<Point2D>(min(comp.size, 2048))
        for (idx in comp) {
            val cy = idx / lw
            val cx = idx % lw
            val isBnd = cx == 0 || cx == lw - 1 || cy == 0 || cy == lh - 1 ||
                !inComp[idx - 1] || !inComp[idx + 1] || !inComp[idx - lw] || !inComp[idx + lw]
            if (isBnd) {
                boundary.add(Point2D(cx.toDouble() / (lw - 1).toDouble(), cy.toDouble() / (lh - 1).toDouble()))
            }
        }
        if (boundary.size < 12) return null
        val hull = convexHull2D(boundary)
        if (hull.size < 4) return null
        return fitMaxAreaQuadOnHull(hull)
    }

    private fun convexHull2D(pts: List<Point2D>): List<Point2D> {
        val sorted = pts.sortedWith(compareBy<Point2D> { it.x }.thenBy { it.y })
        fun cross(o: Point2D, a: Point2D, b: Point2D) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<Point2D>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0.0) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<Point2D>()
        for (i in sorted.indices.reversed()) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0.0) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    private fun fitMaxAreaQuadOnHull(hull: List<Point2D>): NormalizedQuad? {
        // Subsample hull to <= 36 vertices for fast O(M^3) / extreme-quadrant 4-gon selection
        val step = max(1, hull.size / 36)
        val sub = ArrayList<Point2D>()
        var idx = 0
        while (idx < hull.size) {
            sub.add(hull[idx])
            idx += step
        }
        if (sub.size < 4) return null
        val m = sub.size
        var bestArea = -1.0
        var bestPts: List<Point2D>? = null
        for (i in 0 until m - 3) {
            for (j in i + 1 until m - 2) {
                for (k in j + 1 until m - 1) {
                    var bestL = k + 1
                    var maxTri = -1.0
                    for (l in k + 1 until m) {
                        val tri = abs(
                            (sub[k].x - sub[i].x) * (sub[l].y - sub[i].y) -
                                (sub[k].y - sub[i].y) * (sub[l].x - sub[i].x)
                        )
                        if (tri > maxTri) {
                            maxTri = tri
                            bestL = l
                        }
                    }
                    val cand = NormalizedQuad.canonicalClockwise(listOf(sub[i], sub[j], sub[k], sub[bestL]))
                    val a = cand.area
                    if (a > bestArea && cand.isConvex) {
                        bestArea = a
                        bestPts = cand.points()
                    }
                }
            }
        }
        return bestPts?.let { NormalizedQuad.canonicalClockwise(it) }
    }

    private fun detectSobelBorderQuad(
        gxArr: FloatArray,
        gyArr: FloatArray,
        magArr: FloatArray,
        lw: Int,
        lh: Int,
    ): NormalizedQuad? {
        val sortedMag = magArr.clone().also { it.sort() }
        val magThresh = max(30f, sortedMag[(sortedMag.size * 0.92).toInt().coerceIn(0, sortedMag.size - 1)])

        // Fit dominant line ax + by + c = 0 via weighted Hough voting in normalized [0..1] space
        fun fitDominantLine(isHorizontal: Boolean, firstHalf: Boolean, positivePolarity: Boolean): DoubleArray? {
            val thetaBins = 61 // -38..+38 deg around axis
            val rhoBins = 80
            val votes = FloatArray(thetaBins * rhoBins)
            val baseAngle = if (isHorizontal) PI * 0.5 else 0.0

            val xStart = if (!isHorizontal) (if (firstHalf) 2 else lw / 2) else 2
            val xEnd = if (!isHorizontal) (if (firstHalf) lw / 2 else lw - 2) else lw - 2
            val yStart = if (isHorizontal) (if (firstHalf) 2 else lh / 2) else 2
            val yEnd = if (isHorizontal) (if (firstHalf) lh / 2 else lh - 2) else lh - 2

            for (y in yStart until yEnd) {
                val row = y * lw
                val ny = y.toDouble() / (lh - 1).toDouble()
                for (x in xStart until xEnd) {
                    val idx = row + x
                    val m = magArr[idx]
                    if (m < magThresh) continue
                    val gx = gxArr[idx]
                    val gy = gyArr[idx]
                    if (isHorizontal) {
                        if (abs(gy) < abs(gx) * 0.65f) continue
                        if (positivePolarity && gy < 0f) continue
                        if (!positivePolarity && gy > 0f) continue
                    } else {
                        if (abs(gx) < abs(gy) * 0.65f) continue
                        if (positivePolarity && gx < 0f) continue
                        if (!positivePolarity && gx > 0f) continue
                    }
                    val nx = x.toDouble() / (lw - 1).toDouble()
                    for (tb in 0 until thetaBins) {
                        val deg = (tb - 30) * (38.0 / 30.0)
                        val th = baseAngle + deg * PI / 180.0
                        val rho = nx * cos(th) + ny * sin(th) // in [-0.8..1.5]
                        val rb = (((rho + 0.8) / 2.3) * (rhoBins - 1)).roundToInt()
                        if (rb in 0 until rhoBins) {
                            votes[tb * rhoBins + rb] += m
                        }
                    }
                }
            }
            var bestIdx = -1
            var bestV = 0f
            for (i in votes.indices) {
                if (votes[i] > bestV) {
                    bestV = votes[i]
                    bestIdx = i
                }
            }
            if (bestIdx < 0 || bestV < magThresh * 8f) return null
            val tb = bestIdx / rhoBins
            val rb = bestIdx % rhoBins
            val deg = (tb - 30) * (38.0 / 30.0)
            val th = baseAngle + deg * PI / 180.0
            val rho = (rb.toDouble() / (rhoBins - 1).toDouble()) * 2.3 - 0.8
            return doubleArrayOf(cos(th), sin(th), -rho)
        }

        fun intersect(l1: DoubleArray, l2: DoubleArray): Point2D? {
            val det = l1[0] * l2[1] - l2[0] * l1[1]
            if (abs(det) < 1e-5) return null
            val x = (l1[1] * l2[2] - l2[1] * l1[2]) / det
            val y = (l2[0] * l1[2] - l1[0] * l2[2]) / det
            if (x !in -0.02..1.02 || y !in -0.02..1.02) return null
            return Point2D(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
        }

        // Try bright-interior polarity (top gy>0, bottom gy<0, left gx>0, right gx<0) and dark-interior polarity
        for (brightIn in booleanArrayOf(true, false)) {
            val topL = fitDominantLine(isHorizontal = true, firstHalf = true, positivePolarity = brightIn) ?: continue
            val botL = fitDominantLine(isHorizontal = true, firstHalf = false, positivePolarity = !brightIn) ?: continue
            val leftL = fitDominantLine(isHorizontal = false, firstHalf = true, positivePolarity = brightIn) ?: continue
            val rightL = fitDominantLine(isHorizontal = false, firstHalf = false, positivePolarity = !brightIn) ?: continue
            val tl = intersect(topL, leftL) ?: continue
            val tr = intersect(topL, rightL) ?: continue
            val br = intersect(botL, rightL) ?: continue
            val bl = intersect(botL, leftL) ?: continue
            val q = NormalizedQuad.canonicalClockwise(listOf(tl, tr, br, bl))
            if (q.isConvex && q.area in 0.12..0.96) return q
        }
        return null
    }

    /**
     * Decodes raw image bytes into an EXIF-upright software ARGB_8888 Bitmap bounded by [maxDim]
     * (never Bitmap.Config.HARDWARE, safe for getPixels and software Canvas).
     */
    fun decodeOrientedSoftwareBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        if (bytes.isEmpty() || maxDim <= 0 || OcrClient.isPdfPayload(bytes, "")) return null
        return try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            val srcLong = max(srcW, srcH)
            val sampleLimit = max(maxDim, (maxDim * 1.25).toInt())
            var inSample = 1
            while (srcLong / inSample > sampleLimit) {
                inSample *= 2
            }
            var bmp: Bitmap? = null
            var curSample = inSample
            while (bmp == null) {
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = curSample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                try {
                    bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
                } catch (oom: OutOfMemoryError) {
                    if (srcLong / curSample <= 512) throw oom
                    curSample *= 2
                }
            }
            var decodedBmp = bmp!!
            if (decodedBmp.config != Bitmap.Config.ARGB_8888) {
                val soft = decodedBmp.copy(Bitmap.Config.ARGB_8888, false)
                if (soft != null && soft !== decodedBmp) {
                    decodedBmp.recycle()
                    decodedBmp = soft
                }
            }

            val rotated = OcrClient.isRotated90Or270(orientation)
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }

            val orientedW = if (rotated) decodedBmp.height else decodedBmp.width
            val orientedH = if (rotated) decodedBmp.width else decodedBmp.height
            val orientedLong = max(orientedW, orientedH)
            if (orientedLong > maxDim) {
                val sc = maxDim.toFloat() / orientedLong.toFloat()
                matrix.postScale(sc, sc)
            }
            if (!matrix.isIdentity) {
                val transformed = Bitmap.createBitmap(decodedBmp, 0, 0, decodedBmp.width, decodedBmp.height, matrix, true)
                if (transformed !== decodedBmp) {
                    decodedBmp.recycle()
                    decodedBmp = transformed
                }
            }
            decodedBmp
        } catch (_: Throwable) {
            null
        }
    }

    fun readExifFocal35mm(bytes: ByteArray): Double? = runCatching {
        val v = ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            0,
        )
        v.takeIf { it > 0 }?.toDouble()
    }.getOrNull()

    fun detectAutoQuad(rawBytes: ByteArray): NormalizedQuad {
        val bmp = decodeOrientedSoftwareBitmap(rawBytes, maxDim = 640) ?: return NormalizedQuad.DEFAULT_INSET
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            detectAutoQuadFromPixels(pixels, w, h)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Full perspective rectification pipeline on raw image bytes:
     * 1. Decodes EXIF-upright software ARGB_8888 bitmap (<= 4096px, safe for 48MP photos).
     * 2. Applies [quarterTurnsClockwise] (0..3) so quad coordinates match rotated preview WYSIWYG.
     * 3. Recovers physical aspect ratio (Zhang-He 2-VP or preset) bounded at <= 3808px long edge.
     * 4. Applies Heckbert 3x3 bilinear warp + optional continuous-tone [enhance].
     * 5. Encodes upright sRGB JPEG (q=88, < 8 MiB) so client & server skip secondary resizing.
     */
    fun rectifyImageBytes(
        rawBytes: ByteArray,
        quad: NormalizedQuad,
        quarterTurnsClockwise: Int = 0,
        aspectPreset: AspectPreset = AspectPreset.AUTO,
        enhance: Boolean = false,
        maxOutputEdge: Int = MAX_WARP_OUTPUT_EDGE,
    ): ByteArray {
        val srcBmp = decodeOrientedSoftwareBitmap(rawBytes, maxDim = MAX_WARP_SOURCE_DIM)
            ?: error("无法解码图片")
        val focal35 = readExifFocal35mm(rawBytes)
        var pixels: IntArray?
        var srcW = srcBmp.width
        var srcH = srcBmp.height
        try {
            pixels = IntArray(srcW * srcH).also { srcBmp.getPixels(it, 0, srcW, 0, 0, srcW, srcH) }
        } finally {
            srcBmp.recycle()
        }

        val turns = ((quarterTurnsClockwise % 4) + 4) % 4
        if (turns != 0) {
            val rotated = rotatePixelsQuarterTurns(pixels!!, srcW, srcH, turns)
            pixels = rotated.first
            srcW = rotated.second
            srcH = rotated.third
        }
        val safeQuad = if (quad.isConvex) quad else NormalizedQuad.FULL
        val (outW, outH) = resolveTargetDimensions(
            quad = safeQuad,
            srcW = srcW,
            srcH = srcH,
            preset = aspectPreset,
            focal35mm = focal35,
            maxOutputEdge = maxOutputEdge,
        )
        var warped: IntArray? = warpPixelsBilinear(pixels!!, srcW, srcH, safeQuad, outW, outH)
        pixels = null // release full-res source buffer immediately before enhance & Bitmap allocation
        if (enhance) {
            applyContinuousToneEnhance(warped!!, outW, outH, inPlace = true)
        }

        val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            outBmp.setPixels(warped!!, 0, outW, 0, 0, outW, outH)
            warped = null // release warped pixel buffer before JPEG compression
            val baos = ByteArrayOutputStream()
            var quality = 88
            while (quality >= 60) {
                baos.reset()
                outBmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                if (baos.size() <= MAX_RECTIFIED_BYTES) break
                quality -= 10
            }
            return baos.toByteArray()
        } finally {
            outBmp.recycle()
        }
    }

    // ---- PDF Page Selection & Multi-Zone Cross-Page Stitching ----

    fun parsePageSelection(spec: String, totalPages: Int): List<Int> =
        PdfZoneStitcher.parsePageSelection(spec, totalPages)

    fun formatCompactPageSpec(pages: List<Int>): String =
        PdfZoneStitcher.formatCompactPageSpec(pages)

    internal fun shouldStitchConsecutivePages(prevText: String, nextText: String): Boolean =
        PdfZoneStitcher.shouldStitchConsecutivePages(prevText, nextText)

    internal fun joinPageChunks(prevAcc: String, prevEndPage: Int, nextChunk: String, nextStartPage: Int): String =
        PdfZoneStitcher.joinPageChunks(prevAcc, prevEndPage, nextChunk, nextStartPage)

    fun isBarePageNumberLine(line: String): Boolean =
        PdfZoneStitcher.isBarePageNumberLine(line)

    fun assembleMultiZonePages(
        pieces: List<PageZonePiece>,
        hasHeaderZone: Boolean,
        hasFooterZone: Boolean,
    ): MultiZoneRecognizeResult =
        PdfZoneStitcher.assembleMultiZonePages(pieces, hasHeaderZone, hasFooterZone)
}
