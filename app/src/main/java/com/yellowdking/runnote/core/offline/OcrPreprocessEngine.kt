package com.yellowdking.runnote.core.offline

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin packed `0xAARRGGBB` pixel buffer operable identically on Android devices
 * (via [fromBitmap] / [toBitmap]) and in pure-JVM JUnit4 tests without Android framework mocks.
 */
class ArgbImage(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
) {
    init {
        require(width > 0 && height > 0) { "ArgbImage dimensions must be positive: ${width}x$height" }
        require(pixels.size >= width * height) {
            "ArgbImage buffer too small: ${pixels.size} < ${width * height}"
        }
    }

    fun crop(x: Int, y: Int, w: Int, h: Int): ArgbImage {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        val cw = w.coerceIn(1, width - cx)
        val ch = h.coerceIn(1, height - cy)
        if (cx == 0 && cy == 0 && cw == width && ch == height) return this
        val out = IntArray(cw * ch)
        for (row in 0 until ch) {
            System.arraycopy(pixels, (cy + row) * width + cx, out, row * cw, cw)
        }
        return ArgbImage(cw, ch, out)
    }

    fun toBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    companion object {
        fun of(width: Int, height: Int, pixels: IntArray): ArgbImage =
            ArgbImage(width, height, pixels)

        fun filled(width: Int, height: Int, argb: Int = 0xFFFFFFFF.toInt()): ArgbImage {
            val px = IntArray(width * height) { argb }
            return ArgbImage(width, height, px)
        }

        fun fromBitmap(bitmap: Bitmap): ArgbImage {
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            return ArgbImage(w, h, px)
        }
    }
}

data class OcrPointF(
    val x: Float,
    val y: Float,
)

data class OcrLineItem(
    val text: String,
    val score: Float,
    val box: List<OcrPointF>,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val page: Int = 1,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)

    fun toTextBox(): OcrTextBox = OcrTextBox(
        text = text,
        left = left,
        top = top,
        right = max(left + 1, right),
        bottom = max(top + 1, bottom),
    )
}

data class PreparedOcrImage(
    val image: ArgbImage,
    val origWidth: Int,
    val origHeight: Int,
    val cropX: Int,
    val cropY: Int,
    val cropWidth: Int,
    val cropHeight: Int,
    val scaleX: Float,
    val scaleY: Float,
    val padTop: Int,
    val padLeft: Int,
    val deskewRad: Float = 0f,
    val deskewCenterX: Float = 0f,
    val deskewCenterY: Float = 0f,
) {
    /**
     * Maps a 4-point polygon from prepared image coordinates back to original pixel space,
     * returning `(mappedCorners, intArrayOf(left, top, right, bottom))`.
     */
    fun mapBox(rawBox: List<OcrPointF>): Pair<List<OcrPointF>, IntArray> {
        val pts = if (rawBox.size == 4) {
            rawBox
        } else {
            val minX = rawBox.minOfOrNull { it.x } ?: 0f
            val minY = rawBox.minOfOrNull { it.y } ?: 0f
            val maxX = rawBox.maxOfOrNull { it.x } ?: 1f
            val maxY = rawBox.maxOfOrNull { it.y } ?: 1f
            listOf(
                OcrPointF(minX, minY),
                OcrPointF(maxX, minY),
                OcrPointF(maxX, maxY),
                OcrPointF(minX, maxY),
            )
        }

        val hasDeskew = abs(deskewRad) >= 1e-5f
        val cosT = if (hasDeskew) cos(deskewRad.toDouble()).toFloat() else 1f
        val sinT = if (hasDeskew) sin(deskewRad.toDouble()).toFloat() else 0f

        val mapped = ArrayList<OcrPointF>(4)
        var minOx = Float.POSITIVE_INFINITY
        var minOy = Float.POSITIVE_INFINITY
        var maxOx = Float.NEGATIVE_INFINITY
        var maxOy = Float.NEGATIVE_INFINITY

        for (pt in pts) {
            var cx = (pt.x - padLeft.toFloat()) / scaleX
            var cy = (pt.y - padTop.toFloat()) / scaleY
            if (hasDeskew) {
                val dx = cx - deskewCenterX
                val dy = cy - deskewCenterY
                cx = deskewCenterX + dx * cosT - dy * sinT
                cy = deskewCenterY + dx * sinT + dy * cosT
            }
            cx = cx.coerceIn(0f, cropWidth.toFloat())
            cy = cy.coerceIn(0f, cropHeight.toFloat())

            val ox = (cx + cropX.toFloat()).coerceIn(0f, origWidth.toFloat())
            val oy = (cy + cropY.toFloat()).coerceIn(0f, origHeight.toFloat())
            val rx = (ox * 100f).roundToInt() / 100f
            val ry = (oy * 100f).roundToInt() / 100f
            mapped.add(OcrPointF(rx, ry))
            if (rx < minOx) minOx = rx
            if (ry < minOy) minOy = ry
            if (rx > maxOx) maxOx = rx
            if (ry > maxOy) maxOy = ry
        }

        val left = floor(minOx.toDouble()).toInt().coerceIn(0, max(0, origWidth - 1))
        val top = floor(minOy.toDouble()).toInt().coerceIn(0, max(0, origHeight - 1))
        val right = ceil(maxOx.toDouble()).toInt().coerceIn(left + 1, max(1, origWidth))
        val bottom = ceil(maxOy.toDouble()).toInt().coerceIn(top + 1, max(1, origHeight))
        return mapped to intArrayOf(left, top, right, bottom)
    }
}

data class SliceCandidate(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    val box: List<OcrPointF>,
    val text: String,
    val score: Float,
    val edgeDist: Float,
    val sliceIdx: Int,
)

/**
 * Pure-JVM + Android OCR preprocessing, adaptive illumination/contrast enhancement,
 * neural 3-crop orientation tensor preparation, fine-angle deskew, overlapped seam deduplication,
 * skew-projected reading order, CJK-aware joining, and recursive XY-cut multi-column ordering.
 */
object OcrPreprocessEngine {
    const val DEFAULT_PADDING_PX: Int = 16
    const val MIN_TARGET_HEIGHT_PX: Int = 64
    const val MAX_UPSCALE_FACTOR: Float = 2.5f
    const val SLICE_WINDOW_PX: Int = 2048
    const val SLICE_OVERLAP_PX: Int = 256
    const val SLICE_STEP_PX: Int = SLICE_WINDOW_PX - SLICE_OVERLAP_PX
    const val SLICE_MAX_SHORT_SIDE: Int = 1920
    const val SLICE_MAX_LONG_SIDE: Int = 32768
    const val SLICE_TRIGGER_LONG_SIDE: Int = 2560
    const val SLICE_TRIGGER_ASPECT: Float = 2.8f

    private val SKEW_MIN_RAD: Float = Math.toRadians(0.75).toFloat()
    private val SKEW_MAX_RAD: Float = Math.toRadians(20.0).toFloat()
    private val DESKEW_MIN_DEG: Float = 0.8f
    private val DESKEW_MAX_DEG: Float = 18.0f

    private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    // ---- 1. Alpha Compositing & Light-Ink-on-Transparent Auto-Inversion ----

    fun compositeToOpaqueRgb(src: ArgbImage): ArgbImage {
        val totalPx = src.width * src.height
        val px = src.pixels
        var hasAlpha = false
        var opaquePx = 0
        for (i in 0 until totalPx) {
            val a = (px[i] ushr 24) and 0xFF
            if (a < 255) hasAlpha = true
            if (a >= 32) opaquePx++
        }
        if (!hasAlpha) return src

        var invertLightInkOnTransparent = false
        if (totalPx > 0 && opaquePx in 1 until (totalPx * 0.45).toInt()) {
            val hist = IntArray(256)
            var lumSum = 0.0
            var below100 = 0
            for (i in 0 until totalPx) {
                val c = px[i]
                val a = (c ushr 24) and 0xFF
                if (a >= 32) {
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val lum = (0.299f * r + 0.587f * g + 0.114f * b)
                    lumSum += lum.toDouble()
                    if (lum < 100f) below100++
                    hist[lum.roundToInt().coerceIn(0, 255)]++
                }
            }
            val meanLum = (lumSum / opaquePx.toDouble()).toFloat()
            val p02 = percentileFromHistogram(hist, opaquePx, 0.02f)
            val p10 = percentileFromHistogram(hist, opaquePx, 0.10f)
            val darkStrokeFrac = below100.toFloat() / opaquePx.toFloat()
            if (meanLum > 215f && p10 > 190f && darkStrokeFrac < 0.002f && p02 > 150f) {
                invertLightInkOnTransparent = true
            }
        }

        val out = IntArray(totalPx)
        if (invertLightInkOnTransparent) {
            for (i in 0 until totalPx) {
                val c = px[i]
                val a = (c ushr 24) and 0xFF
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val ir = 255 - ((r * a + 127) / 255)
                val ig = 255 - ((g * a + 127) / 255)
                val ib = 255 - ((b * a + 127) / 255)
                out[i] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
            }
        } else {
            for (i in 0 until totalPx) {
                val c = px[i]
                val a = (c ushr 24) and 0xFF
                if (a == 255) {
                    out[i] = c or (0xFF shl 24)
                } else if (a == 0) {
                    out[i] = 0xFFFFFFFF.toInt()
                } else {
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val invA = 255 - a
                    val or = (r * a + 255 * invA + 127) / 255
                    val og = (g * a + 255 * invA + 127) / 255
                    val ob = (b * a + 255 * invA + 127) / 255
                    out[i] = (0xFF shl 24) or (or shl 16) or (og shl 8) or ob
                }
            }
        }
        return ArgbImage(src.width, src.height, out)
    }

    // ---- 2. Dark-Mode UI Screenshot Auto-Inversion ----

    fun maybeInvertDarkMode(src: ArgbImage): ArgbImage {
        val w = src.width
        val h = src.height
        val px = src.pixels
        val step = if (w >= 32 && h >= 32) 4 else 1
        val hist = IntArray(256)
        var count = 0
        var darkCount = 0

        var y = 0
        while (y < h) {
            val rowOff = y * w
            var x = 0
            while (x < w) {
                val c = px[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = (0.299f * r + 0.587f * g + 0.114f * b)
                if (lum < 90f) darkCount++
                hist[lum.roundToInt().coerceIn(0, 255)]++
                count++
                x += step
            }
            y += step
        }
        if (count == 0) return src

        val medianLuma = percentileFromHistogram(hist, count, 0.50f)
        if (medianLuma >= 75f) return src

        val p98Luma = percentileFromHistogram(hist, count, 0.98f)
        if ((p98Luma - medianLuma) <= 65f) return src

        val darkFrac = darkCount.toFloat() / count.toFloat()
        if (darkFrac < 0.55f) return src

        val total = w * h
        val out = IntArray(total)
        for (i in 0 until total) {
            val c = px[i]
            val r = 255 - ((c ushr 16) and 0xFF)
            val g = 255 - ((c ushr 8) and 0xFF)
            val b = 255 - (c and 0xFF)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return ArgbImage(w, h, out)
    }

    // ---- 3. Adaptive Low-Contrast / Shadowed Camera Photo Enhancement ----

    /**
     * Detects grayish low-contrast or unevenly illuminated document photos (non-dark-mode,
     * background median luma `85..222`, dynamic range `p95 - p05 < 115` or uneven block lighting
     * with low color saturation) and applies block illumination normalization + linear contrast
     * stretch + gentle 3x3 unsharp micro-contrast boost, leaving crisp digital UI screenshots untouched.
     */
    fun maybeEnhanceLowContrastDocument(src: ArgbImage): ArgbImage {
        val w = src.width
        val h = src.height
        if (w < 48 || h < 48) return src
        val px = src.pixels

        val sampleStep = max(1, min(w, h) / 128)
        val hist = IntArray(256)
        var sampleCount = 0
        var satSum = 0L
        var nearWhiteCount = 0

        var sy = 0
        while (sy < h) {
            val rowOff = sy * w
            var sx = 0
            while (sx < w) {
                val c = px[rowOff + sx]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = ((r * 77 + g * 150 + b * 29) shr 8).coerceIn(0, 255)
                hist[lum]++
                if (lum >= 245) nearWhiteCount++
                val maxCh = max(r, max(g, b))
                val minCh = min(r, min(g, b))
                satSum += (maxCh - minCh)
                sampleCount++
                sx += sampleStep
            }
            sy += sampleStep
        }
        if (sampleCount < 64) return src

        val medianLuma = percentileFromHistogram(hist, sampleCount, 0.50f)
        // Skip dark mode (<85) and already-bright digital white UI backgrounds (>228)
        if (medianLuma < 85f || medianLuma > 228f) return src

        val nearWhiteFrac = nearWhiteCount.toFloat() / sampleCount.toFloat()
        if (nearWhiteFrac >= 0.35f) return src

        val meanSat = satSum.toFloat() / sampleCount.toFloat()
        if (meanSat >= 38f) return src

        val p05 = percentileFromHistogram(hist, sampleCount, 0.05f)
        val p95 = percentileFromHistogram(hist, sampleCount, 0.95f)
        val dynRange = p95 - p05
        if (dynRange < 10f) return src

        // Build coarse block illumination grid (85th percentile luma per block)
        val blockSize = max(32, min(w, h) / 10)
        val gridW = max(2, (w + blockSize - 1) / blockSize)
        val gridH = max(2, (h + blockSize - 1) / blockSize)
        val rawGrid = FloatArray(gridW * gridH)
        val blockHist = IntArray(256)
        var minBlockBg = 255f
        var maxBlockBg = 0f

        for (gy in 0 until gridH) {
            val y0 = gy * blockSize
            val y1 = min(h, y0 + blockSize)
            val bStepY = max(1, (y1 - y0) / 16)
            for (gx in 0 until gridW) {
                val x0 = gx * blockSize
                val x1 = min(w, x0 + blockSize)
                val bStepX = max(1, (x1 - x0) / 16)
                blockHist.fill(0)
                var bCnt = 0
                var by = y0
                while (by < y1) {
                    val rOff = by * w
                    var bx = x0
                    while (bx < x1) {
                        val c = px[rOff + bx]
                        val r = (c ushr 16) and 0xFF
                        val g = (c ushr 8) and 0xFF
                        val b = c and 0xFF
                        blockHist[((r * 77 + g * 150 + b * 29) shr 8).coerceIn(0, 255)]++
                        bCnt++
                        bx += bStepX
                    }
                    by += bStepY
                }
                val bg85 = if (bCnt > 0) percentileFromHistogram(blockHist, bCnt, 0.85f) else medianLuma
                rawGrid[gy * gridW + gx] = bg85
                if (bg85 < minBlockBg) minBlockBg = bg85
                if (bg85 > maxBlockBg) maxBlockBg = bg85
            }
        }

        val bgSpread = maxBlockBg - minBlockBg
        val isLowContrast = medianLuma <= 222f && dynRange < 115f
        val isShadowed = bgSpread >= 34f && dynRange >= 16f
        if (!isLowContrast && !isShadowed) return src

        // Smooth block illumination grid with 3x3 box filter
        val smoothGrid = FloatArray(gridW * gridH)
        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                var sum = 0f
                var cnt = 0
                for (dy in -1..1) {
                    val ny = (gy + dy).coerceIn(0, gridH - 1)
                    for (dx in -1..1) {
                        val nx = (gx + dx).coerceIn(0, gridW - 1)
                        sum += rawGrid[ny * gridW + nx]
                        cnt++
                    }
                }
                smoothGrid[gy * gridW + gx] = (sum / cnt.toFloat()).coerceAtLeast(60f)
            }
        }

        // Pass 1: Normalize pixel RGB by bilinearly interpolated local background illumination -> target 246
        val total = w * h
        val normPixels = IntArray(total)
        val postHist = IntArray(256)
        var postCount = 0

        for (y in 0 until h) {
            val fy = ((y + 0.5f) / blockSize.toFloat() - 0.5f).coerceIn(0f, (gridH - 1).toFloat())
            val gy0 = floor(fy.toDouble()).toInt().coerceIn(0, gridH - 1)
            val gy1 = min(gridH - 1, gy0 + 1)
            val wy = fy - gy0.toFloat()
            val rowOff = y * w

            for (x in 0 until w) {
                val fx = ((x + 0.5f) / blockSize.toFloat() - 0.5f).coerceIn(0f, (gridW - 1).toFloat())
                val gx0 = floor(fx.toDouble()).toInt().coerceIn(0, gridW - 1)
                val gx1 = min(gridW - 1, gx0 + 1)
                val wx = fx - gx0.toFloat()

                val b00 = smoothGrid[gy0 * gridW + gx0]
                val b10 = smoothGrid[gy0 * gridW + gx1]
                val b01 = smoothGrid[gy1 * gridW + gx0]
                val b11 = smoothGrid[gy1 * gridW + gx1]
                val bgTop = b00 + (b10 - b00) * wx
                val bgBot = b01 + (b11 - b01) * wx
                val localBg = (bgTop + (bgBot - bgTop) * wy).coerceAtLeast(60f)
                val gain = 246f / localBg

                val c = px[rowOff + x]
                val nr = (((c ushr 16) and 0xFF) * gain).roundToInt().coerceIn(0, 255)
                val ng = (((c ushr 8) and 0xFF) * gain).roundToInt().coerceIn(0, 255)
                val nb = ((c and 0xFF) * gain).roundToInt().coerceIn(0, 255)
                normPixels[rowOff + x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb

                if ((x and 1) == 0 && (y and 1) == 0) {
                    val lum = ((nr * 77 + ng * 150 + nb * 29) shr 8).coerceIn(0, 255)
                    postHist[lum]++
                    postCount++
                }
            }
        }

        // Pass 2: Contrast stretch LUT mapping [lo, hi] -> [12, 252]
        // Cap lo <= 110f so sparse pages (< 2% ink pixels) never treat bright paper background as the black point!
        val lo = min(110f, percentileFromHistogram(postHist, max(1, postCount), 0.006f))
        val hi = max(228f, max(lo + 30f, percentileFromHistogram(postHist, max(1, postCount), 0.92f)))
        val lut = IntArray(256)
        val invSpan = 240f / (hi - lo)
        for (v in 0..255) {
            lut[v] = when {
                v.toFloat() <= lo -> 12
                v.toFloat() >= hi -> 252
                else -> (12f + (v.toFloat() - lo) * invSpan).roundToInt().coerceIn(0, 255)
            }
        }

        val stretchedLuma = IntArray(total)
        for (i in 0 until total) {
            val c = normPixels[i]
            val sr = lut[(c ushr 16) and 0xFF]
            val sg = lut[(c ushr 8) and 0xFF]
            val sb = lut[c and 0xFF]
            normPixels[i] = (0xFF shl 24) or (sr shl 16) or (sg shl 8) or sb
            stretchedLuma[i] = (sr * 77 + sg * 150 + sb * 29) shr 8
        }

        // Pass 3: Gentle 3x3 unsharp micro-contrast boost (amount = 0.28f) on interior pixels
        val out = normPixels.copyOf()
        for (y in 1 until h - 1) {
            val rPrev = (y - 1) * w
            val rCur = y * w
            val rNext = (y + 1) * w
            for (x in 1 until w - 1) {
                val blur9 = stretchedLuma[rPrev + x - 1] + stretchedLuma[rPrev + x] + stretchedLuma[rPrev + x + 1] +
                    stretchedLuma[rCur + x - 1] + stretchedLuma[rCur + x] + stretchedLuma[rCur + x + 1] +
                    stretchedLuma[rNext + x - 1] + stretchedLuma[rNext + x] + stretchedLuma[rNext + x + 1]
                val centerLum = stretchedLuma[rCur + x]
                val delta = (((centerLum * 9 - blur9) * 28) / 900)
                if (delta != 0) {
                    val c = normPixels[rCur + x]
                    val ur = (((c ushr 16) and 0xFF) + delta).coerceIn(0, 255)
                    val ug = (((c ushr 8) and 0xFF) + delta).coerceIn(0, 255)
                    val ub = ((c and 0xFF) + delta).coerceIn(0, 255)
                    out[rCur + x] = (0xFF shl 24) or (ur shl 16) or (ug shl 8) or ub
                }
            }
        }
        return ArgbImage(w, h, out)
    }

    // ---- 4. Whole-Page 90°/180°/270° Rotation & 3-Crop Tensor Prep ----

    fun rotateCw90(src: ArgbImage): ArgbImage {
        val w = src.width
        val h = src.height
        val newW = h
        val newH = w
        val out = IntArray(newW * newH)
        val px = src.pixels
        for (yo in 0 until h) {
            val xu = h - 1 - yo
            val rowOff = yo * w
            for (xo in 0 until w) {
                out[xo * newW + xu] = px[rowOff + xo]
            }
        }
        return ArgbImage(newW, newH, out)
    }

    fun rotate180(src: ArgbImage): ArgbImage {
        val w = src.width
        val h = src.height
        val total = w * h
        val out = IntArray(total)
        val px = src.pixels
        for (i in 0 until total) {
            out[total - 1 - i] = px[i]
        }
        return ArgbImage(w, h, out)
    }

    fun rotateCcw90(src: ArgbImage): ArgbImage {
        val w = src.width
        val h = src.height
        val newW = h
        val newH = w
        val out = IntArray(newW * newH)
        val px = src.pixels
        for (yo in 0 until h) {
            val rowOff = yo * w
            for (xo in 0 until w) {
                val yu = w - 1 - xo
                out[yu * newW + yo] = px[rowOff + xo]
            }
        }
        return ArgbImage(newW, newH, out)
    }

    fun mapUprightBoxToOriginal(
        box: List<OcrPointF>,
        angleApplied: Int,
        origW: Int,
        origH: Int,
    ): Pair<List<OcrPointF>, IntArray> {
        val angle = ((angleApplied % 360) + 360) % 360
        val mapped = ArrayList<OcrPointF>(box.size)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (pt in box) {
            val xu = pt.x
            val yu = pt.y
            val (rawXo, rawYo) = when (angle) {
                0 -> xu to yu
                90 -> yu to (origH.toFloat() - xu)
                180 -> (origW.toFloat() - xu) to (origH.toFloat() - yu)
                270 -> (origW.toFloat() - yu) to xu
                else -> xu to yu
            }
            val xo = ((rawXo.coerceIn(0f, origW.toFloat()) * 100f).roundToInt() / 100f)
            val yo = ((rawYo.coerceIn(0f, origH.toFloat()) * 100f).roundToInt() / 100f)
            mapped.add(OcrPointF(xo, yo))
            if (xo < minX) minX = xo
            if (yo < minY) minY = yo
            if (xo > maxX) maxX = xo
            if (yo > maxY) maxY = yo
        }
        val left = floor(minX.toDouble()).toInt().coerceIn(0, max(0, origW - 1))
        val top = floor(minY.toDouble()).toInt().coerceIn(0, max(0, origH - 1))
        val right = ceil(maxX.toDouble()).toInt().coerceIn(left + 1, max(1, origW))
        val bottom = ceil(maxY.toDouble()).toInt().coerceIn(top + 1, max(1, origH))
        return mapped to intArrayOf(left, top, right, bottom)
    }

    /**
     * Extracts 3 SxS square crops along the long axis, resizes each to 256x256, center-crops 224x224,
     * and returns `(batchTensor[3 * 3 * 224 * 224] in RGB ImageNet NCHW, cropStds[3])`.
     */
    fun preprocessOrientationThreeCrops(src: ArgbImage): Pair<FloatArray, FloatArray> {
        val w = src.width
        val h = src.height
        val s = min(w, h)
        val squares = if (w >= h) {
            val xs = intArrayOf(0, max(0, (w - s) / 2), max(0, w - s))
            Array(3) { idx -> src.crop(xs[idx], 0, s, s) }
        } else {
            val ys = intArrayOf(0, max(0, (h - s) / 2), max(0, h - s))
            Array(3) { idx -> src.crop(0, ys[idx], s, s) }
        }

        val planeSize = 224 * 224
        val cropStride = 3 * planeSize
        val batch = FloatArray(3 * cropStride)
        val stds = FloatArray(3)

        for (cIdx in 0 until 3) {
            val sq256 = resizeAreaOrBicubic(squares[cIdx], 256, 256)
            val crop224 = sq256.crop(16, 16, 224, 224)
            val cpx = crop224.pixels

            var sum = 0.0
            var sumSq = 0.0
            val nVals = (planeSize * 3).toDouble()
            val baseOff = cIdx * cropStride
            val rPlane = baseOff
            val gPlane = baseOff + planeSize
            val bPlane = baseOff + 2 * planeSize

            for (i in 0 until planeSize) {
                val c = cpx[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val rf = r.toDouble()
                val gf = g.toDouble()
                val bf = b.toDouble()
                sum += rf + gf + bf
                sumSq += rf * rf + gf * gf + bf * bf

                batch[rPlane + i] = ((r / 255f) - IMAGENET_MEAN[0]) / IMAGENET_STD[0]
                batch[gPlane + i] = ((g / 255f) - IMAGENET_MEAN[1]) / IMAGENET_STD[1]
                batch[bPlane + i] = ((b / 255f) - IMAGENET_MEAN[2]) / IMAGENET_STD[2]
            }
            val mean = sum / nVals
            val variance = max(0.0, (sumSq / nVals) - mean * mean)
            stds[cIdx] = sqrt(variance).toFloat()
        }
        return batch to stds
    }

    // ---- 5. Fine-Angle Baseline Deskew (0.8°..18°) ----

    /**
     * Estimates document baseline tilt angle in radians when a strong horizontal baseline peak
     * exists in `[0.8°, 18°]`; returns `0f` for upright images or graphics without clear tilt.
     */
    fun estimateFineSkewRadians(src: ArgbImage): Float {
        val w = src.width
        val h = src.height
        if (w < 120 || h < 80) return 0f

        val maxSide = 512
        val scale = min(1f, maxSide.toFloat() / max(w, h).toFloat())
        val sw = max(32, (w * scale).roundToInt())
        val sh = max(32, (h * scale).roundToInt())
        val small = if (scale < 0.99f) resizeBilinear(src, sw, sh) else src
        val spx = small.pixels

        val luma = IntArray(sw * sh)
        for (i in 0 until sw * sh) {
            val c = spx[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        // Collect strong vertical-transition baseline edge points
        val edgeXs = IntArray(sw * sh / 2 + 16)
        val edgeYs = IntArray(sw * sh / 2 + 16)
        val edgeWs = IntArray(sw * sh / 2 + 16)
        var nEdges = 0
        val marginX = max(2, sw / 32)
        val marginY = max(2, sh / 32)

        for (y in marginY until sh - marginY) {
            val prevOff = (y - 1) * sw
            val nextOff = (y + 1) * sw
            for (x in marginX until sw - marginX) {
                val gradY = abs(luma[nextOff + x] - luma[prevOff + x])
                if (gradY >= 40 && nEdges < edgeXs.size) {
                    edgeXs[nEdges] = x
                    edgeYs[nEdges] = y
                    edgeWs[nEdges] = gradY
                    nEdges++
                }
            }
        }
        if (nEdges < 120) return 0f

        val diag = ceil(hypot(sw.toDouble(), sh.toDouble())).toInt() + 8
        val histBins = diag * 2 + 4
        val projHist = LongArray(histBins)
        val centerOffset = diag + 2

        fun scoreAngleDeg(deg: Float): Double {
            val rad = Math.toRadians(deg.toDouble())
            val sinA = sin(rad)
            val cosA = cos(rad)
            projHist.fill(0L)
            for (i in 0 until nEdges) {
                // Project onto perpendicular axis of tilted baseline: y * cos(a) - x * sin(a)
                val bin = (edgeYs[i] * cosA - edgeXs[i] * sinA).roundToInt() + centerOffset
                if (bin in 0 until histBins) {
                    projHist[bin] += edgeWs[i].toLong()
                }
            }
            var energy = 0.0
            for (i in 1 until histBins) {
                val diff = (projHist[i] - projHist[i - 1]).toDouble()
                energy += diff * diff
            }
            return energy
        }

        val zeroScore = scoreAngleDeg(0f)
        if (zeroScore <= 1.0) return 0f

        var bestDeg = 0f
        var bestScore = zeroScore
        var deg = -18f
        while (deg <= 18.01f) {
            if (abs(deg) >= 0.75f) {
                val sc = scoreAngleDeg(deg)
                if (sc > bestScore) {
                    bestScore = sc
                    bestDeg = deg
                }
            }
            deg += 1.0f
        }

        if (abs(bestDeg) >= 0.75f) {
            val center = bestDeg
            var fine = max(-DESKEW_MAX_DEG, center - 1.0f)
            val fineMax = min(DESKEW_MAX_DEG, center + 1.0f)
            while (fine <= fineMax + 0.01f) {
                if (abs(fine) >= DESKEW_MIN_DEG) {
                    val sc = scoreAngleDeg(fine)
                    if (sc > bestScore) {
                        bestScore = sc
                        bestDeg = fine
                    }
                }
                fine += 0.2f
            }
        }

        if (abs(bestDeg) < DESKEW_MIN_DEG || abs(bestDeg) > DESKEW_MAX_DEG) return 0f
        // Require decisive projection energy sharpness improvement over 0° so upright images remain untouched
        if (bestScore < zeroScore * 1.32) return 0f

        return Math.toRadians(bestDeg.toDouble()).toFloat()
    }

    /**
     * Rotates [src] by `-skewRad` around its center with bilinear interpolation and white border fill.
     */
    fun deskewByAngle(src: ArgbImage, skewRad: Float): ArgbImage {
        if (abs(skewRad) < 1e-5f) return src
        val w = src.width
        val h = src.height
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        // Inverse mapping from output (xd, yd) to source (xs, ys) rotates by +skewRad
        val cosT = cos(skewRad.toDouble()).toFloat()
        val sinT = sin(skewRad.toDouble()).toFloat()
        val out = IntArray(w * h)
        val px = src.pixels

        for (yd in 0 until h) {
            val dy = yd.toFloat() - cy
            val rowOff = yd * w
            for (xd in 0 until w) {
                val dx = xd.toFloat() - cx
                val xs = cx + dx * cosT - dy * sinT
                val ys = cy + dx * sinT + dy * cosT
                if (xs < 0f || xs > (w - 1).toFloat() || ys < 0f || ys > (h - 1).toFloat()) {
                    out[rowOff + xd] = 0xFFFFFFFF.toInt()
                } else {
                    out[rowOff + xd] = sampleBilinearUnchecked(px, w, h, xs, ys)
                }
            }
        }
        return ArgbImage(w, h, out)
    }

    // ---- 6. Resampling (Area Downscale + Bicubic Upscale + Bilinear) & Padding ----

    fun resizeAreaOrBicubic(src: ArgbImage, dstW: Int, dstH: Int): ArgbImage {
        val tw = dstW.coerceAtLeast(1)
        val th = dstH.coerceAtLeast(1)
        if (tw == src.width && th == src.height) return src
        return if (tw < src.width && th < src.height) {
            resizeAreaAverage(src, tw, th)
        } else if (tw > src.width || th > src.height) {
            resizeBicubic(src, tw, th)
        } else {
            resizeBilinear(src, tw, th)
        }
    }

    fun resizeAreaAverage(src: ArgbImage, dstW: Int, dstH: Int): ArgbImage {
        val sw = src.width
        val sh = src.height
        val tw = dstW.coerceAtLeast(1)
        val th = dstH.coerceAtLeast(1)
        if (tw == sw && th == sh) return src

        val scaleX = sw.toFloat() / tw.toFloat()
        val scaleY = sh.toFloat() / th.toFloat()
        val px = src.pixels
        val out = IntArray(tw * th)

        for (dy in 0 until th) {
            val sy0f = dy * scaleY
            val sy1f = min(sh.toFloat(), (dy + 1) * scaleY)
            val iy0 = floor(sy0f.toDouble()).toInt().coerceIn(0, sh - 1)
            val iy1 = ceil(sy1f.toDouble()).toInt().coerceIn(iy0 + 1, sh)
            val rowOff = dy * tw

            for (dx in 0 until tw) {
                val sx0f = dx * scaleX
                val sx1f = min(sw.toFloat(), (dx + 1) * scaleX)
                val ix0 = floor(sx0f.toDouble()).toInt().coerceIn(0, sw - 1)
                val ix1 = ceil(sx1f.toDouble()).toInt().coerceIn(ix0 + 1, sw)

                var rSum = 0f
                var gSum = 0f
                var bSum = 0f
                var wSum = 0f

                for (sy in iy0 until iy1) {
                    val wy = min(sy + 1f, sy1f) - max(sy.toFloat(), sy0f)
                    if (wy <= 0f) continue
                    val sRow = sy * sw
                    for (sx in ix0 until ix1) {
                        val wx = min(sx + 1f, sx1f) - max(sx.toFloat(), sx0f)
                        if (wx <= 0f) continue
                        val weight = wx * wy
                        val c = px[sRow + sx]
                        rSum += ((c ushr 16) and 0xFF) * weight
                        gSum += ((c ushr 8) and 0xFF) * weight
                        bSum += (c and 0xFF) * weight
                        wSum += weight
                    }
                }
                if (wSum > 0f) {
                    val inv = 1f / wSum
                    val r = (rSum * inv).roundToInt().coerceIn(0, 255)
                    val g = (gSum * inv).roundToInt().coerceIn(0, 255)
                    val b = (bSum * inv).roundToInt().coerceIn(0, 255)
                    out[rowOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    out[rowOff + dx] = px[iy0 * sw + ix0]
                }
            }
        }
        return ArgbImage(tw, th, out)
    }

    private fun cubicWeight(x: Float): Float {
        val ax = abs(x)
        val a = -0.5f
        return when {
            ax <= 1f -> ((a + 2f) * ax - (a + 3f)) * ax * ax + 1f
            ax < 2f -> (((ax - 5f) * ax + 8f) * ax - 4f) * a
            else -> 0f
        }
    }

    fun resizeBicubic(src: ArgbImage, dstW: Int, dstH: Int): ArgbImage {
        val sw = src.width
        val sh = src.height
        val tw = dstW.coerceAtLeast(1)
        val th = dstH.coerceAtLeast(1)
        if (tw == sw && th == sh) return src

        val px = src.pixels
        val out = IntArray(tw * th)
        val scaleX = sw.toFloat() / tw.toFloat()
        val scaleY = sh.toFloat() / th.toFloat()

        val xIdx = IntArray(tw * 4)
        val xWts = FloatArray(tw * 4)
        for (dx in 0 until tw) {
            val fx = ((dx + 0.5f) * scaleX - 0.5f).coerceIn(0f, (sw - 1).toFloat())
            val ix = floor(fx.toDouble()).toInt()
            val frac = fx - ix.toFloat()
            var wSum = 0f
            val base = dx * 4
            for (k in -1..2) {
                xIdx[base + k + 1] = (ix + k).coerceIn(0, sw - 1)
                val w = cubicWeight(k.toFloat() - frac)
                xWts[base + k + 1] = w
                wSum += w
            }
            if (wSum != 0f) {
                for (j in 0..3) xWts[base + j] /= wSum
            }
        }

        val yWts = FloatArray(4)
        val yRows = IntArray(4)

        for (dy in 0 until th) {
            val fy = ((dy + 0.5f) * scaleY - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val iy = floor(fy.toDouble()).toInt()
            val fracY = fy - iy.toFloat()
            var wySum = 0f
            for (k in -1..2) {
                yRows[k + 1] = (iy + k).coerceIn(0, sh - 1) * sw
                val w = cubicWeight(k.toFloat() - fracY)
                yWts[k + 1] = w
                wySum += w
            }
            if (wySum != 0f) {
                for (j in 0..3) yWts[j] /= wySum
            }

            val rowOff = dy * tw
            for (dx in 0 until tw) {
                val xb = dx * 4
                var rAcc = 0f
                var gAcc = 0f
                var bAcc = 0f
                for (ky in 0..3) {
                    val wy = yWts[ky]
                    val sRow = yRows[ky]
                    for (kx in 0..3) {
                        val w = wy * xWts[xb + kx]
                        val c = px[sRow + xIdx[xb + kx]]
                        rAcc += ((c ushr 16) and 0xFF) * w
                        gAcc += ((c ushr 8) and 0xFF) * w
                        bAcc += (c and 0xFF) * w
                    }
                }
                val r = rAcc.roundToInt().coerceIn(0, 255)
                val g = gAcc.roundToInt().coerceIn(0, 255)
                val b = bAcc.roundToInt().coerceIn(0, 255)
                out[rowOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ArgbImage(tw, th, out)
    }

    fun resizeBilinear(src: ArgbImage, dstW: Int, dstH: Int): ArgbImage {
        val sw = src.width
        val sh = src.height
        val tw = dstW.coerceAtLeast(1)
        val th = dstH.coerceAtLeast(1)
        if (tw == sw && th == sh) return src

        val px = src.pixels
        val out = IntArray(tw * th)
        val scaleX = sw.toFloat() / tw.toFloat()
        val scaleY = sh.toFloat() / th.toFloat()

        for (dy in 0 until th) {
            val fy = ((dy + 0.5f) * scaleY - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val y0 = floor(fy.toDouble()).toInt().coerceIn(0, sh - 1)
            val y1 = min(sh - 1, y0 + 1)
            val wy = fy - y0.toFloat()
            val wy0 = 1f - wy
            val r0Off = y0 * sw
            val r1Off = y1 * sw
            val outOff = dy * tw

            for (dx in 0 until tw) {
                val fx = ((dx + 0.5f) * scaleX - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                val x0 = floor(fx.toDouble()).toInt().coerceIn(0, sw - 1)
                val x1 = min(sw - 1, x0 + 1)
                val wx = fx - x0.toFloat()
                val wx0 = 1f - wx

                val c00 = px[r0Off + x0]
                val c10 = px[r0Off + x1]
                val c01 = px[r1Off + x0]
                val c11 = px[r1Off + x1]

                val w00 = wx0 * wy0
                val w10 = wx * wy0
                val w01 = wx0 * wy
                val w11 = wx * wy

                val r = (
                    ((c00 ushr 16) and 0xFF) * w00 +
                        ((c10 ushr 16) and 0xFF) * w10 +
                        ((c01 ushr 16) and 0xFF) * w01 +
                        ((c11 ushr 16) and 0xFF) * w11
                    ).roundToInt().coerceIn(0, 255)
                val g = (
                    ((c00 ushr 8) and 0xFF) * w00 +
                        ((c10 ushr 8) and 0xFF) * w10 +
                        ((c01 ushr 8) and 0xFF) * w01 +
                        ((c11 ushr 8) and 0xFF) * w11
                    ).roundToInt().coerceIn(0, 255)
                val b = (
                    (c00 and 0xFF) * w00 +
                        (c10 and 0xFF) * w10 +
                        (c01 and 0xFF) * w01 +
                        (c11 and 0xFF) * w11
                    ).roundToInt().coerceIn(0, 255)

                out[outOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ArgbImage(tw, th, out)
    }

    internal fun sampleBilinearUnchecked(px: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
        val cx = fx.coerceIn(0f, (w - 1).toFloat())
        val cy = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx.toDouble()).toInt().coerceIn(0, w - 1)
        val y0 = floor(cy.toDouble()).toInt().coerceIn(0, h - 1)
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val wx = cx - x0.toFloat()
        val wy = cy - y0.toFloat()
        val w00 = (1f - wx) * (1f - wy)
        val w10 = wx * (1f - wy)
        val w01 = (1f - wx) * wy
        val w11 = wx * wy

        val c00 = px[y0 * w + x0]
        val c10 = px[y0 * w + x1]
        val c01 = px[y1 * w + x0]
        val c11 = px[y1 * w + x1]

        val r = (
            ((c00 ushr 16) and 0xFF) * w00 +
                ((c10 ushr 16) and 0xFF) * w10 +
                ((c01 ushr 16) and 0xFF) * w01 +
                ((c11 ushr 16) and 0xFF) * w11
            ).roundToInt().coerceIn(0, 255)
        val g = (
            ((c00 ushr 8) and 0xFF) * w00 +
                ((c10 ushr 8) and 0xFF) * w10 +
                ((c01 ushr 8) and 0xFF) * w01 +
                ((c11 ushr 8) and 0xFF) * w11
            ).roundToInt().coerceIn(0, 255)
        val b = (
            (c00 and 0xFF) * w00 +
                (c10 and 0xFF) * w10 +
                (c01 and 0xFF) * w01 +
                (c11 and 0xFF) * w11
            ).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun padWhiteBorder(src: ArgbImage, pad: Int = DEFAULT_PADDING_PX): ArgbImage {
        if (pad <= 0) return src
        val nw = src.width + 2 * pad
        val nh = src.height + 2 * pad
        val out = IntArray(nw * nh) { 0xFFFFFFFF.toInt() }
        val px = src.pixels
        for (y in 0 until src.height) {
            System.arraycopy(px, y * src.width, out, (y + pad) * nw + pad, src.width)
        }
        return ArgbImage(nw, nh, out)
    }

    /**
     * Full single-window adaptive preprocessing pipeline:
     * alpha compositing -> optional ROI crop -> dark-mode auto-inversion -> low-contrast/shadowed
     * document photo enhancement -> fine-angle baseline deskew -> small-crop upscaling (`height < 64`
     * up to `2.5x`) -> `16px` white border padding + exact inverse coordinate transform.
     */
    fun prepareImage(
        src: ArgbImage,
        roi: IntArray? = null,
        preprocess: Boolean = true,
        maxImageSide: Int = 3840,
        invertDark: Boolean = true,
        enhanceLowContrast: Boolean = true,
        enableDeskew: Boolean = true,
    ): PreparedOcrImage {
        val opaque = compositeToOpaqueRgb(src)
        val origW = opaque.width
        val origH = opaque.height

        val (cropped, cropX, cropY) = if (roi != null && roi.size == 4) {
            val rx = roi[0].coerceIn(0, origW - 1)
            val ry = roi[1].coerceIn(0, origH - 1)
            val rw = roi[2].coerceIn(1, origW - rx)
            val rh = roi[3].coerceIn(1, origH - ry)
            Triple(opaque.crop(rx, ry, rw, rh), rx, ry)
        } else {
            Triple(opaque, 0, 0)
        }

        val cropW = cropped.width
        val cropH = cropped.height
        if (!preprocess) {
            return PreparedOcrImage(
                image = cropped,
                origWidth = origW,
                origHeight = origH,
                cropX = cropX,
                cropY = cropY,
                cropWidth = cropW,
                cropHeight = cropH,
                scaleX = 1f,
                scaleY = 1f,
                padTop = 0,
                padLeft = 0,
            )
        }

        var work = if (invertDark) maybeInvertDarkMode(cropped) else cropped
        if (enhanceLowContrast) {
            work = maybeEnhanceLowContrastDocument(work)
        }

        var deskewRad = 0f
        val cx = (cropW - 1) * 0.5f
        val cy = (cropH - 1) * 0.5f
        if (enableDeskew) {
            deskewRad = estimateFineSkewRadians(work)
            if (abs(deskewRad) >= 1e-5f) {
                work = deskewByAngle(work, deskewRad)
            }
        }

        val pad = DEFAULT_PADDING_PX
        val maxPaddedSide = max(96, maxImageSide)
        val maxContentSide = max(32, maxPaddedSide - 2 * pad)

        var scale = 1f
        if (cropH < MIN_TARGET_HEIGHT_PX) {
            scale = min(MAX_UPSCALE_FACTOR, MIN_TARGET_HEIGHT_PX.toFloat() / cropH.toFloat())
        }
        if (max(cropW, cropH).toFloat() * scale > maxContentSide.toFloat()) {
            scale = maxContentSide.toFloat() / max(cropW, cropH).toFloat()
        }

        val resized: ArgbImage
        val scaleX: Float
        val scaleY: Float
        if (abs(scale - 1f) > 1e-5f) {
            val newW = (cropW * scale).roundToInt().coerceIn(1, maxContentSide)
            val newH = (cropH * scale).roundToInt().coerceIn(1, maxContentSide)
            resized = resizeAreaOrBicubic(work, newW, newH)
            scaleX = newW.toFloat() / cropW.toFloat()
            scaleY = newH.toFloat() / cropH.toFloat()
        } else {
            resized = work
            scaleX = 1f
            scaleY = 1f
        }

        val padded = padWhiteBorder(resized, pad)
        return PreparedOcrImage(
            image = padded,
            origWidth = origW,
            origHeight = origH,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropW,
            cropHeight = cropH,
            scaleX = scaleX,
            scaleY = scaleY,
            padTop = pad,
            padLeft = pad,
            deskewRad = deskewRad,
            deskewCenterX = cx,
            deskewCenterY = cy,
        )
    }

    // ---- 7. Overlapped Seam Deduplication (Exact `ocr-hub` `_deduplicate_seam_candidates` Math) ----

    fun shouldSliceLongImage(width: Int, height: Int): Boolean {
        val longSide = max(width, height)
        val shortSide = max(1, min(width, height))
        return longSide > SLICE_TRIGGER_LONG_SIDE &&
            (longSide.toFloat() / shortSide.toFloat()) >= SLICE_TRIGGER_ASPECT
    }

    fun deduplicateSeamCandidates(
        candidates: List<SliceCandidate>,
        cuts: List<Float>,
        vertical: Boolean,
        overlapPx: Int = SLICE_OVERLAP_PX,
    ): List<SliceCandidate> {
        if (candidates.size <= 1 || cuts.isEmpty()) return candidates

        fun inSeam(c: SliceCandidate): Boolean {
            val cAxis = if (vertical) 0.5f * (c.minY + c.maxY) else 0.5f * (c.minX + c.maxX)
            val tol = overlapPx.toFloat()
            for (cut in cuts) {
                if (abs(cAxis - cut) <= tol) return true
            }
            return false
        }

        val ordered = candidates.sortedWith(
            compareByDescending<SliceCandidate> { it.edgeDist }
                .thenByDescending { it.score }
                .thenByDescending { it.text.length },
        )

        val kept = ArrayList<SliceCandidate>(ordered.size)
        for (cand in ordered) {
            val ax1 = cand.minX
            val ay1 = cand.minY
            val ax2 = cand.maxX
            val ay2 = cand.maxY
            val areaA = max(1e-6f, (ax2 - ax1) * (ay2 - ay1))
            val candInSeam = inSeam(cand)
            var duplicate = false

            for (prev in kept) {
                if (prev.sliceIdx == cand.sliceIdx) continue
                if (!candInSeam && !inSeam(prev)) continue

                val bx1 = prev.minX
                val by1 = prev.minY
                val bx2 = prev.maxX
                val by2 = prev.maxY
                val ix1 = max(ax1, bx1)
                val iy1 = max(ay1, by1)
                val ix2 = min(ax2, bx2)
                val iy2 = min(ay2, by2)
                if (ix2 <= ix1 || iy2 <= iy1) continue

                val inter = (ix2 - ix1) * (iy2 - iy1)
                val areaB = max(1e-6f, (bx2 - bx1) * (by2 - by1))
                val iou = inter / (areaA + areaB - inter)
                if (iou > 0.45f) {
                    duplicate = true
                    break
                }

                val cont = inter / min(areaA, areaB)
                if (cont > 0.65f) {
                    val yOv = (iy2 - iy1) / max(1e-6f, min(ay2 - ay1, by2 - by1))
                    val xOv = (ix2 - ix1) / max(1e-6f, min(ax2 - ax1, bx2 - bx1))
                    val spanOv = if (vertical) yOv else xOv
                    if (spanOv > 0.5f || normalizedEditSimilarity(cand.text, prev.text) >= 0.6f) {
                        duplicate = true
                        break
                    }
                }
            }
            if (!duplicate) {
                kept.add(cand)
            }
        }
        return kept
    }

    /**
     * Normalized similarity `1 - levenshtein(a, b) / max(len(a), len(b))` (and LCS ratio max) in `[0, 1]`.
     */
    fun normalizedEditSimilarity(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val n = a.length
        val m = b.length
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..m) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        val dist = prev[m]
        val editRatio = 1f - dist.toFloat() / max(n, m).toFloat()

        // Also compute LCS ratio `2 * lcs / (n + m)` matching Python difflib.SequenceMatcher upper fidelity
        var lcsPrev = IntArray(m + 1)
        var lcsCurr = IntArray(m + 1)
        for (i in 1..n) {
            val ca = a[i - 1]
            for (j in 1..m) {
                lcsCurr[j] = if (ca == b[j - 1]) {
                    lcsPrev[j - 1] + 1
                } else {
                    max(lcsPrev[j], lcsCurr[j - 1])
                }
            }
            val tmp = lcsPrev
            lcsPrev = lcsCurr
            lcsCurr = tmp
            lcsCurr.fill(0)
        }
        val seqRatio = (2f * lcsPrev[m].toFloat()) / (n + m).toFloat()
        return max(editRatio, seqRatio).coerceIn(0f, 1f)
    }

    // ---- 8. Skew-Projected Reading Order, CJK-Aware Joining & Recursive XY-Cut ----

    fun estimateSkewTheta(lines: List<OcrLineItem>): Float {
        val angles = ArrayList<Float>(lines.size)
        for (item in lines) {
            if (item.box.size < 4) continue
            val p0 = item.box[0]
            val p1 = item.box[1]
            val p3 = item.box[3]
            val dx = p1.x - p0.x
            val dy = p1.y - p0.y
            val edgeW = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            val edgeH = max(1e-6f, hypot((p3.x - p0.x).toDouble(), (p3.y - p0.y).toDouble()).toFloat())
            if (edgeW < 2.0f * edgeH) continue
            val theta = atan2(dy.toDouble(), dx.toDouble()).toFloat()
            if (abs(theta) <= SKEW_MAX_RAD) {
                angles.add(theta)
            }
        }
        if (angles.size < 2) return 0f
        angles.sort()
        val med = if (angles.size % 2 == 1) {
            angles[angles.size / 2]
        } else {
            0.5f * (angles[angles.size / 2 - 1] + angles[angles.size / 2])
        }
        return if (abs(med) >= SKEW_MIN_RAD) med else 0f
    }

    private data class ProjectedSpan(
        val xLeft: Float,
        val xRight: Float,
        val yTop: Float,
        val yBottom: Float,
        val height: Float,
    )

    private fun projectedSpan(line: OcrLineItem, theta: Float): ProjectedSpan {
        val corners = if (line.box.size >= 4) {
            line.box.subList(0, 4)
        } else {
            listOf(
                OcrPointF(line.left.toFloat(), line.top.toFloat()),
                OcrPointF(line.right.toFloat(), line.top.toFloat()),
                OcrPointF(line.right.toFloat(), line.bottom.toFloat()),
                OcrPointF(line.left.toFloat(), line.bottom.toFloat()),
            )
        }
        val rotate = abs(theta) >= SKEW_MIN_RAD
        val cosT = if (rotate) cos((-theta).toDouble()).toFloat() else 1f
        val sinT = if (rotate) sin((-theta).toDouble()).toFloat() else 0f

        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (pt in corners) {
            val px = if (rotate) pt.x * cosT - pt.y * sinT else pt.x
            val py = if (rotate) pt.x * sinT + pt.y * cosT else pt.y
            if (px < minX) minX = px
            if (px > maxX) maxX = px
            if (py < minY) minY = py
            if (py > maxY) maxY = py
        }
        return ProjectedSpan(
            xLeft = minX,
            xRight = maxX,
            yTop = minY,
            yBottom = maxY,
            height = max(1e-6f, maxY - minY),
        )
    }

    fun isCjkOrFullwidth(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3000..0x303F ||
            code in 0x3040..0x30FF ||
            code in 0x3400..0x4DBF ||
            code in 0x4E00..0x9FFF ||
            code in 0xAC00..0xD7AF ||
            code in 0xF900..0xFAFF ||
            code in 0xFF00..0xFFEF ||
            code == 0x2014 ||
            code == 0x2026
    }

    fun joinRowSegments(row: List<OcrLineItem>, skewTheta: Float? = null): String {
        if (row.isEmpty()) return ""
        if (row.size == 1) return row[0].text

        val theta = skewTheta ?: estimateSkewTheta(row)
        val spans = row.map { projectedSpan(it, theta) }
        val sortedHeights = spans.map { it.height }.sorted()
        val medianH = max(1f, sortedHeights[sortedHeights.size / 2])

        val sb = StringBuilder(row[0].text)
        for (idx in 1 until row.size) {
            val prevTxt = row[idx - 1].text
            val currTxt = row[idx].text
            if (prevTxt.isEmpty() || currTxt.isEmpty()) {
                sb.append(currTxt)
                continue
            }
            val gap = spans[idx].xLeft - spans[idx - 1].xRight
            val sep = when {
                gap >= 1.8f * medianH -> "  "
                isCjkOrFullwidth(prevTxt.last()) || isCjkOrFullwidth(currTxt.first()) ->
                    if (gap < 1.1f * medianH) "" else " "
                else ->
                    if (gap < -0.15f * medianH) "" else " "
            }
            sb.append(sep).append(currTxt)
        }
        return sb.toString()
    }

    private class VisualGroup(
        var yTop: Float,
        var yBottom: Float,
        var sumTop: Float,
        var sumBottom: Float,
        var mainCount: Int,
        val members: MutableList<Pair<OcrLineItem, Float>>,
    )

    fun groupVisualLines(
        lines: List<OcrLineItem>,
        skewTheta: Float? = null,
    ): List<List<OcrLineItem>> {
        if (lines.isEmpty()) return emptyList()
        val theta = skewTheta ?: estimateSkewTheta(lines)
        val indexed = lines.map { it to projectedSpan(it, theta) }
            .sortedWith(
                compareBy<Pair<OcrLineItem, ProjectedSpan>> { 0.5f * (it.second.yTop + it.second.yBottom) }
                    .thenBy { it.second.xLeft },
            )

        val groups = ArrayList<VisualGroup>()
        for ((item, span) in indexed) {
            var bestIdx = -1
            var bestRatio = 0f
            for ((idx, grp) in groups.withIndex()) {
                val gHeight = max(1e-6f, grp.yBottom - grp.yTop)
                val minH = min(gHeight, span.height)
                if (minH <= 0f) continue

                val normalScale = max(gHeight, span.height) <= 3.0f * minH
                val inlineSmallPunct = span.height >= 0.18f * gHeight && span.height <= gHeight
                val inlineGroupWasPunct = gHeight >= 0.18f * span.height && gHeight < span.height / 3.0f

                if (!normalScale && !inlineSmallPunct && !inlineGroupWasPunct) continue

                val padBand = if (span.height < 0.65f * gHeight || inlineGroupWasPunct) 0.12f * max(gHeight, span.height) else 0f
                val bandTop = grp.yTop - padBand
                val bandBot = grp.yBottom + padBand
                val overlap = max(0f, min(bandBot, span.yBottom) - max(bandTop, span.yTop))
                val ratio = overlap / minH
                val minRequired = if (normalScale && padBand == 0f) 0.50f else 0.55f
                if (ratio >= minRequired && ratio > bestRatio) {
                    bestRatio = ratio
                    bestIdx = idx
                }
            }
            if (bestIdx >= 0) {
                val grp = groups[bestIdx]
                val gHeight = max(1e-6f, grp.yBottom - grp.yTop)
                grp.members.add(item to span.xLeft)
                if (span.height > 1.8f * gHeight && grp.mainCount == 1 && grp.members.size == 2) {
                    // First box was a leading small punctuation mark; adopt main text line's vertical band
                    grp.sumTop = span.yTop
                    grp.sumBottom = span.yBottom
                    grp.mainCount = 1
                    grp.yTop = span.yTop
                    grp.yBottom = span.yBottom
                } else if (span.height >= 0.55f * gHeight) {
                    grp.sumTop += span.yTop
                    grp.sumBottom += span.yBottom
                    grp.mainCount += 1
                    val n = grp.mainCount.toFloat()
                    grp.yTop = grp.sumTop / n
                    grp.yBottom = grp.sumBottom / n
                }
            } else {
                groups.add(
                    VisualGroup(
                        yTop = span.yTop,
                        yBottom = span.yBottom,
                        sumTop = span.yTop,
                        sumBottom = span.yBottom,
                        mainCount = 1,
                        members = mutableListOf(item to span.xLeft),
                    )
                )
            }
        }

        groups.sortBy { it.yTop }
        return groups.map { grp ->
            grp.members.sortBy { it.second }
            grp.members.map { it.first }
        }
    }

    private fun buildVisualRow(row: List<OcrLineItem>, theta: Float): OcrVisualRow {
        val spans = row.map { projectedSpan(it, theta) }
        val heights = spans.map { it.height }.sorted()
        val medRowH = max(1f, heights[heights.size / 2])
        val rowTxt = joinRowSegments(row, skewTheta = theta)
        return OcrVisualRow(
            text = rowTxt,
            left = spans.minOf { it.xLeft },
            right = spans.maxOf { it.xRight },
            top = spans.minOf { it.yTop },
            bottom = spans.maxOf { it.yBottom },
            height = medRowH,
            segmentCount = row.size,
            hasWideGap = rowTxt.contains("  "),
        )
    }

    /**
     * Orders detected lines using Recursive XY-Cut for multi-column prose blocks
     * (Column 1 top-to-bottom, then Column 2 top-to-bottom) while keeping ruled/tabular
     * blocks intact, and produces smart-reflowed, context-proofread text via [OcrSmartFormatter].
     */
    fun sortLinesReadingOrder(
        lines: List<OcrLineItem>,
        gridRules: DetectedGridRules = DetectedGridRules(),
        enableXyCut: Boolean = true,
    ): Pair<List<OcrLineItem>, String> {
        if (lines.isEmpty()) return emptyList<OcrLineItem>() to ""
        val theta = estimateSkewTheta(lines)
        if (!enableXyCut) {
            val grouped = groupVisualLines(lines, skewTheta = theta)
            val ordered = grouped.flatten().map { ln ->
                ln.copy(text = OcrSmartFormatter.proofreadSingleLineBox(ln.text))
            }
            val joined = grouped.joinToString("\n") { joinRowSegments(it, skewTheta = theta) }
            return ordered to OcrSmartFormatter.proofreadText(joined)
        }

        val spans = lines.associateWith { projectedSpan(it, theta) }
        val heights = spans.values.map { it.height }.sorted()
        val medH = max(8f, heights[heights.size / 2])

        val orderedBlocks = ArrayList<List<OcrLineItem>>()
        if (lines.size < 4) {
            orderedBlocks.add(lines)
        } else {
            xyCutRecursive(lines, spans, medH, gridRules, depth = 0, outBlocks = orderedBlocks)
        }

        val allOrdered = ArrayList<OcrLineItem>(lines.size)
        val blockTexts = ArrayList<String>(orderedBlocks.size)
        for (blk in orderedBlocks) {
            val grouped = groupVisualLines(blk, skewTheta = theta)
            val visualRows = ArrayList<OcrVisualRow>(grouped.size)
            for (row in grouped) {
                for (ln in row) {
                    allOrdered.add(ln.copy(text = OcrSmartFormatter.proofreadSingleLineBox(ln.text)))
                }
                val vr = buildVisualRow(row, theta)
                if (vr.text.isNotBlank()) {
                    visualRows.add(vr)
                }
            }
            if (visualRows.isEmpty()) continue

            val bandTop = blk.minOf { it.top }
            val bandBot = blk.maxOf { it.bottom }
            val bandLeft = blk.minOf { it.left }
            val bandRight = blk.maxOf { it.right }
            val inRuledGrid = gridRules.horizontalYs.count { it in (bandTop - 16)..(bandBot + 16) } >= 2 &&
                gridRules.verticalXs.count { it in (bandLeft - 16)..(bandRight + 16) } >= 2

            val blkText = if (inRuledGrid) {
                OcrSmartFormatter.proofreadText(visualRows.joinToString("\n") { it.text })
            } else {
                OcrSmartFormatter.reflowVisualRows(visualRows, proofread = true)
            }
            if (blkText.isNotBlank()) {
                blockTexts.add(blkText)
            }
        }
        return allOrdered to blockTexts.joinToString("\n")
    }

    private fun xyCutRecursive(
        items: List<OcrLineItem>,
        spans: Map<OcrLineItem, ProjectedSpan>,
        medH: Float,
        gridRules: DetectedGridRules,
        depth: Int,
        outBlocks: MutableList<List<OcrLineItem>>,
    ) {
        if (items.size < 4 || depth >= 6) {
            outBlocks.add(items)
            return
        }

        // 1. Try Horizontal Y-Cut on major section gaps (>= 1.85 * medH) first so full-width headers/footers split cleanly
        val byY = items.sortedBy { spans.getValue(it).yTop }
        var bestYCutIdx = -1
        var bestYGap = 0f
        var prefixMaxBottom = spans.getValue(byY[0]).yBottom
        for (i in 0 until byY.size - 1) {
            val curBot = spans.getValue(byY[i]).yBottom
            if (curBot > prefixMaxBottom) prefixMaxBottom = curBot
            val nextTop = spans.getValue(byY[i + 1]).yTop
            val gapY = nextTop - prefixMaxBottom
            if (gapY >= max(16f, 1.85f * medH) && gapY > bestYGap) {
                // Do not split horizontally inside an explicit ruled table band
                val insideGrid = gridRules.horizontalYs.size >= 2 &&
                    gridRules.verticalXs.size >= 2 &&
                    prefixMaxBottom >= gridRules.horizontalYs.first() - medH &&
                    nextTop <= gridRules.horizontalYs.last() + medH
                if (!insideGrid) {
                    bestYGap = gapY
                    bestYCutIdx = i + 1
                }
            }
        }
        if (bestYCutIdx > 0) {
            xyCutRecursive(byY.subList(0, bestYCutIdx), spans, medH, gridRules, depth + 1, outBlocks)
            xyCutRecursive(byY.subList(bestYCutIdx, byY.size), spans, medH, gridRules, depth + 1, outBlocks)
            return
        }

        // 2. Check if this band overlaps an explicit ruled table grid — if so, preserve as a single table block!
        val bandTop = items.minOf { it.top }
        val bandBot = items.maxOf { it.bottom }
        val bandLeft = items.minOf { it.left }
        val bandRight = items.maxOf { it.right }
        val horizRulesInBand = gridRules.horizontalYs.count { it in (bandTop - 16)..(bandBot + 16) }
        val vertRulesInBand = gridRules.verticalXs.count { it in (bandLeft - 16)..(bandRight + 16) }
        if (horizRulesInBand >= 2 && vertRulesInBand >= 2) {
            outBlocks.add(items)
            return
        }

        // 3. Try Vertical X-Cut on a clean vertical whitespace gutter for multi-column prose layouts
        val byX = items.sortedBy { spans.getValue(it).xLeft }
        val totalSpanW = max(1f, items.maxOf { spans.getValue(it).xRight } - items.minOf { spans.getValue(it).xLeft })
        var bestXCutIdx = -1
        var bestXGap = 0f
        var prefixMaxRight = spans.getValue(byX[0]).xRight

        for (i in 0 until byX.size - 1) {
            val curRight = spans.getValue(byX[i]).xRight
            if (curRight > prefixMaxRight) prefixMaxRight = curRight
            val nextLeft = spans.getValue(byX[i + 1]).xLeft
            val gapX = nextLeft - prefixMaxRight
            if (gapX >= max(18f, 1.45f * medH) && gapX > bestXGap) {
                val leftPart = byX.subList(0, i + 1)
                val rightPart = byX.subList(i + 1, byX.size)
                if (leftPart.size >= 2 && rightPart.size >= 2) {
                    val leftW = leftPart.maxOf { spans.getValue(it).xRight } - leftPart.minOf { spans.getValue(it).xLeft }
                    val rightW = rightPart.maxOf { spans.getValue(it).xRight } - rightPart.minOf { spans.getValue(it).xLeft }
                    val widthsSorted = items.map { val s = spans.getValue(it); s.xRight - s.xLeft }.sorted()
                    val medBoxW = widthsSorted[widthsSorted.size / 2]

                    // Distinguish multi-column prose (wide column spans & prose-width lines, >=2 vertical rows per side)
                    // from short narrow cells of an unbordered table
                    val leftRows = groupVisualLines(leftPart, skewTheta = 0f).size
                    val rightRows = groupVisualLines(rightPart, skewTheta = 0f).size
                    if (
                        leftRows >= 2 &&
                        rightRows >= 2 &&
                        leftW >= 0.20f * totalSpanW &&
                        rightW >= 0.20f * totalSpanW &&
                        medBoxW >= 3.0f * medH
                    ) {
                        bestXGap = gapX
                        bestXCutIdx = i + 1
                    }
                }
            }
        }

        if (bestXCutIdx > 0) {
            xyCutRecursive(byX.subList(0, bestXCutIdx), spans, medH, gridRules, depth + 1, outBlocks)
            xyCutRecursive(byX.subList(bestXCutIdx, byX.size), spans, medH, gridRules, depth + 1, outBlocks)
            return
        }

        outBlocks.add(items)
    }

    /**
     * Computes mean 3x3 Sobel gradient text-edge energy on [img] (composited onto opaque white)
     * so animated GIF OCR deterministically selects the sharpest text frame over blank or faded frames.
     */
    fun computeTextEdgeEnergy(img: ArgbImage): Float {
        if (img.width < 3 || img.height < 3) return 0f
        val opaque = compositeToOpaqueRgb(img)
        val maxSide = max(opaque.width, opaque.height)
        val work = if (maxSide > 640) {
            val scale = 640f / maxSide.toFloat()
            val sw = max(3, (opaque.width * scale).roundToInt())
            val sh = max(3, (opaque.height * scale).roundToInt())
            resizeBilinear(opaque, sw, sh)
        } else {
            opaque
        }
        val w = work.width
        val h = work.height
        if (w < 3 || h < 3) return 0f
        val px = work.pixels
        val luma = IntArray(w * h)
        for (i in 0 until w * h) {
            val c = px[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        var energySum = 0.0
        var count = 0
        for (y in 1 until h - 1) {
            val rPrev = (y - 1) * w
            val rCur = y * w
            val rNext = (y + 1) * w
            for (x in 1 until w - 1) {
                val tl = luma[rPrev + x - 1]
                val tm = luma[rPrev + x]
                val tr = luma[rPrev + x + 1]
                val ml = luma[rCur + x - 1]
                val mr = luma[rCur + x + 1]
                val bl = luma[rNext + x - 1]
                val bm = luma[rNext + x]
                val br = luma[rNext + x + 1]
                val gx = (-tl + tr) + ((mr - ml) shl 1) + (-bl + br)
                val gy = (-tl - (tm shl 1) - tr) + (bl + (bm shl 1) + br)
                val mag = abs(gx) + abs(gy)
                if (mag >= 32) {
                    energySum += mag.toDouble()
                }
                count++
            }
        }
        return if (count > 0) (energySum / count.toDouble()).toFloat() else 0f
    }

    fun selectSharpestFrameIndex(frames: List<ArgbImage>): Int {
        if (frames.isEmpty()) return -1
        var bestIdx = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for ((idx, frame) in frames.withIndex()) {
            val score = computeTextEdgeEnergy(frame)
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun percentileFromHistogram(hist: IntArray, totalCount: Int, q: Float): Float {
        if (totalCount <= 0) return 0f
        val target = (q.coerceIn(0f, 1f) * (totalCount - 1).toFloat())
        val loRank = floor(target.toDouble()).toInt()
        val hiRank = ceil(target.toDouble()).toInt()
        val frac = target - loRank.toFloat()

        var acc = 0
        var loVal = -1
        var hiVal = 255
        for (v in 0..255) {
            acc += hist[v]
            if (loVal < 0 && acc > loRank) loVal = v
            if (acc > hiRank) {
                hiVal = v
                break
            }
        }
        if (loVal < 0) loVal = 255
        return loVal.toFloat() + (hiVal - loVal).toFloat() * frac
    }
}
