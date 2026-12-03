package com.yellowdking.runnote.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class DocumentCropEngineTest {

    private fun projectPlanarRect(
        physW: Double,
        physH: Double,
        yawDeg: Double,
        pitchDeg: Double,
        imgW: Int = 4000,
        imgH: Int = 3000,
        focalPx: Double = 0.78 * 4000.0,
        distZ: Double = 3.2,
    ): NormalizedQuad {
        val yaw = yawDeg * PI / 180.0
        val pitch = pitchDeg * PI / 180.0
        val cy = cos(yaw); val sy = sin(yaw)
        val cp = cos(pitch); val sp = sin(pitch)

        // 3D corners in object plane: TL, TR, BR, BL (Y-down camera coordinates)
        val hw = physW * 0.5
        val hh = physH * 0.5
        val corners3D = listOf(
            doubleArrayOf(-hw, -hh, 0.0),
            doubleArrayOf(hw, -hh, 0.0),
            doubleArrayOf(hw, hh, 0.0),
            doubleArrayOf(-hw, hh, 0.0),
        )
        val cx = imgW * 0.5
        val cyPx = imgH * 0.5
        val projected = corners3D.map { p ->
            // Yaw around Y, then Pitch around X
            val x1 = cy * p[0] + sy * p[2]
            val y1 = p[1]
            val z1 = -sy * p[0] + cy * p[2]

            val x2 = x1
            val y2 = cp * y1 - sp * z1
            val z2 = sp * y1 + cp * z1 + distZ

            val u = (cx + focalPx * (x2 / z2)) / imgW.toDouble()
            val v = (cyPx + focalPx * (y2 / z2)) / imgH.toDouble()
            Point2D(u, v)
        }
        return NormalizedQuad.canonicalClockwise(projected)
    }

    @Test
    fun zhangHeAspectRatioRecoversSkewedClassroomSlide() {
        // 42 deg yaw + 18 deg pitch classroom 16:9 slide
        val trueRatio = 16.0 / 9.0
        val skewedQuad = projectPlanarRect(physW = 1.6, physH = 0.9, yawDeg = 42.0, pitchDeg = 18.0)
        assertTrue(skewedQuad.isConvex)

        // Naive 2D edge average is badly squashed (< 1.55)
        val w = 4000.0; val h = 3000.0
        val top2D = hypot((skewedQuad.topRight.x - skewedQuad.topLeft.x) * w, (skewedQuad.topRight.y - skewedQuad.topLeft.y) * h)
        val bot2D = hypot((skewedQuad.bottomRight.x - skewedQuad.bottomLeft.x) * w, (skewedQuad.bottomRight.y - skewedQuad.bottomLeft.y) * h)
        val left2D = hypot((skewedQuad.bottomLeft.x - skewedQuad.topLeft.x) * w, (skewedQuad.bottomLeft.y - skewedQuad.topLeft.y) * h)
        val right2D = hypot((skewedQuad.bottomRight.x - skewedQuad.topRight.x) * w, (skewedQuad.bottomRight.y - skewedQuad.topRight.y) * h)
        val naive2D = (top2D + bot2D) / (left2D + right2D)
        assertTrue("Expected naive 2D squash, got $naive2D", abs(naive2D - trueRatio) > 0.18)

        // Zhang-He 2-VP recovery restores true 16:9 within 1%
        val recovered = DocumentCropEngine.estimatePhysicalAspectRatio(skewedQuad, 4000, 3000)
        assertEquals(trueRatio, recovered, 0.025)

        // 1-VP 35 deg pitch keystone fallback + A4 portrait recovery
        val keystone1VP = projectPlanarRect(physW = 1.6, physH = 0.9, yawDeg = 0.0, pitchDeg = 35.0)
        val rec1VP = DocumentCropEngine.estimatePhysicalAspectRatio(keystone1VP, 4000, 3000)
        assertEquals(trueRatio, rec1VP, 0.04)

        val a4Quad = projectPlanarRect(physW = 0.210 * 5, physH = 0.297 * 5, yawDeg = 25.0, pitchDeg = 20.0)
        val recA4 = DocumentCropEngine.estimatePhysicalAspectRatio(a4Quad, 4000, 3000)
        assertEquals(1.0 / sqrt(2.0), recA4, 0.025)

        // Target output dimension strictly respects <= 3808px server zero-resample ceiling
        val (outW, outH) = DocumentCropEngine.resolveTargetDimensions(
            quad = NormalizedQuad.FULL,
            srcW = 6000,
            srcH = 4000,
            preset = AspectPreset.RATIO_16_9,
        )
        assertEquals(3808, outW)
        assertEquals(2142, outH)
    }

    @Test
    fun heckbertHomographyAndBilinearWarpExactCornerMapping() {
        val hom = DocumentCropEngine.computeHeckbertHomography(
            x0 = 20.0, y0 = 15.0,
            x1 = 170.0, y1 = 25.0,
            x2 = 185.0, y2 = 130.0,
            x3 = 12.0, y3 = 120.0,
        )
        fun eval(u: Double, v: Double): Pair<Double, Double> {
            val w = hom[6] * u + hom[7] * v + 1.0
            val x = (hom[0] * u + hom[1] * v + hom[2]) / w
            val y = (hom[3] * u + hom[4] * v + hom[5]) / w
            return x to y
        }
        val (tlx, tly) = eval(0.0, 0.0)
        assertEquals(20.0, tlx, 1e-9); assertEquals(15.0, tly, 1e-9)
        val (trx, tryy) = eval(1.0, 0.0)
        assertEquals(170.0, trx, 1e-9); assertEquals(25.0, tryy, 1e-9)
        val (brx, bry) = eval(1.0, 1.0)
        assertEquals(185.0, brx, 1e-9); assertEquals(130.0, bry, 1e-9)
        val (blx, bly) = eval(0.0, 1.0)
        assertEquals(12.0, blx, 1e-9); assertEquals(120.0, bly, 1e-9)

        // Bilinear pixel warp maps exact quad corners onto output buffer corners
        val srcW = 100; val srcH = 80
        val src = IntArray(srcW * srcH)
        val quad = NormalizedQuad(
            topLeft = Point2D(0.2, 0.2),
            topRight = Point2D(0.8, 0.25),
            bottomRight = Point2D(0.85, 0.8),
            bottomLeft = Point2D(0.15, 0.75),
        )
        // Fill quadrants around each quad corner with distinct colors
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                src[y * srcW + x] = when {
                    x < 50 && y < 40 -> 0xFFFF0000.toInt() // TL red
                    x >= 50 && y < 40 -> 0xFF00FF00.toInt() // TR green
                    x >= 50 && y >= 40 -> 0xFF0000FF.toInt() // BR blue
                    else -> 0xFFFFFF00.toInt() // BL yellow
                }
            }
        }
        val outW = 60; val outH = 40
        val warped = DocumentCropEngine.warpPixelsBilinear(src, srcW, srcH, quad, outW, outH)
        assertEquals(0xFFFF0000.toInt(), warped[0])
        assertEquals(0xFF00FF00.toInt(), warped[outW - 1])
        assertEquals(0xFF0000FF.toInt(), warped[(outH - 1) * outW + (outW - 1)])
        assertEquals(0xFFFFFF00.toInt(), warped[(outH - 1) * outW])
    }

    @Test
    fun autoQuadDetectsProjectorScreenAndEnhanceInvertsDustyChalkboard() {
        val w = 320; val h = 240
        val pixels = IntArray(w * h) { 0xFF1A1A1A.toInt() }
        val trueQuad = NormalizedQuad(
            topLeft = Point2D(0.18, 0.16),
            topRight = Point2D(0.84, 0.22),
            bottomRight = Point2D(0.80, 0.82),
            bottomLeft = Point2D(0.14, 0.78),
        )
        val qPts = trueQuad.points()
        fun inside(nx: Double, ny: Double): Boolean {
            for (i in 0 until 4) {
                val a = qPts[i]; val b = qPts[(i + 1) % 4]
                if ((b.x - a.x) * (ny - a.y) - (b.y - a.y) * (nx - a.x) < 0.0) return false
            }
            return true
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (inside(x.toDouble() / (w - 1), y.toDouble() / (h - 1))) {
                    pixels[y * w + x] = 0xFFEBEBEB.toInt()
                }
            }
        }

        val detected = DocumentCropEngine.detectAutoQuadFromPixels(pixels, w, h)
        assertTrue(detected.isConvex)
        assertEquals(trueQuad.topLeft.x, detected.topLeft.x, 0.045)
        assertEquals(trueQuad.topLeft.y, detected.topLeft.y, 0.045)
        assertEquals(trueQuad.bottomRight.x, detected.bottomRight.x, 0.045)
        assertEquals(trueQuad.bottomRight.y, detected.bottomRight.y, 0.045)

        // Dusty chalkboard (luma ~95, inside server 75..115 blind spot) with white chalk strokes (230)
        val board = IntArray(128 * 96) { 0xFF5F5F5F.toInt() }
        for (x in 20..100) {
            board[48 * 128 + x] = 0xFFE6E6E6.toInt()
        }
        val enhanced = DocumentCropEngine.applyContinuousToneEnhance(board, 128, 96)
        val bgGray = enhanced[10 * 128 + 10] and 0xFF
        val strokeGray = enhanced[48 * 128 + 60] and 0xFF
        assertTrue("Expected bright inverted background, got $bgGray", bgGray > 215)
        assertTrue("Expected dark inverted chalk stroke, got $strokeGray", strokeGray < 90)
    }

    @Test
    fun pageSelectionOddPageMirrorAndCrossPageStitching() {
        assertEquals(listOf(1, 2, 3, 5, 8, 9, 10), DocumentCropEngine.parsePageSelection("1-3, 5, 8-10", 12))
        assertEquals(listOf(2, 3, 4, 6, 7, 8, 10, 11), DocumentCropEngine.parsePageSelection("2~4, 6–8, 10 — 11", 12))
        assertEquals("1-3_5_8-10", DocumentCropEngine.formatCompactPageSpec(listOf(10, 1, 2, 3, 8, 5, 9)))

        // Manual quad 90° clockwise rotation preserves corners in [TL', TR', BR', BL'] = [(1-y, x) of BL, TL, TR, BR]
        val manualQ = NormalizedQuad(
            topLeft = Point2D(0.10, 0.20),
            topRight = Point2D(0.80, 0.20),
            bottomRight = Point2D(0.80, 0.70),
            bottomLeft = Point2D(0.10, 0.70),
        )
        val rotQ = manualQ.rotatedClockwise()
        assertTrue(rotQ.isConvex)
        assertEquals(0.30, rotQ.topLeft.x, 1e-6)
        assertEquals(0.10, rotQ.topLeft.y, 1e-6)
        assertEquals(0.80, rotQ.topRight.x, 1e-6)
        assertEquals(0.10, rotQ.topRight.y, 1e-6)
        assertEquals(0.80, rotQ.bottomRight.x, 1e-6)
        assertEquals(0.80, rotQ.bottomRight.y, 1e-6)
        assertEquals(0.30, rotQ.bottomLeft.x, 1e-6)
        assertEquals(0.80, rotQ.bottomLeft.y, 1e-6)
        try {
            DocumentCropEngine.parsePageSelection("1-25", 20)
            fail("Expected out-of-range IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Odd-page canonicalization for 奇偶镜像
        val draggedOnEven = NormalizedRect(x = 0.12, y = 0.10, width = 0.80, height = 0.80)
        val canonicalOdd = draggedOnEven.toCanonicalOddPage(currentPageOneBased = 2, mirrorEven = true)
        assertEquals(0.08, canonicalOdd.x, 1e-6)
        assertEquals(0.12, canonicalOdd.forDisplayPage(pageOneBased = 2, mirrorEven = true).x, 1e-6)
        assertEquals(0.08, canonicalOdd.forDisplayPage(pageOneBased = 3, mirrorEven = true).x, 1e-6)
        // Landscape foldout skips mirroring
        assertEquals(0.08, canonicalOdd.forDisplayPage(pageOneBased = 2, mirrorEven = true, isLandscapePage = true).x, 1e-6)

        // Cross-page stitching + header dedup + bare footer page-number filtering
        val pieces = listOf(
            PageZonePiece(
                origPage = 1,
                mainText = "在现代计算机网络体系结构中，拥塞控制算法需要兼顾吞吐量与低延迟特性。\n尤其在跨洋高带宽时延积链路场景下，传统的基于丢包反馈的拥塞协",
                headerText = "第 3 章 传输层协议",
                footerText = "- 1 -",
            ),
            PageZonePiece(
                origPage = 2,
                mainText = "议往往会导致瓶颈队列周期性膨胀，因此基于带宽与往返传播时间估计的 trans-",
                headerText = "2  第 3 章 传输层协议",
                footerText = "2\n参见 RFC 9002 第 7 节说明。",
            ),
            PageZonePiece(
                origPage = 3,
                mainText = "port 机制逐渐成为主流方案。",
                headerText = "第 3 章 传输层协议  3",
                footerText = "第 3 页",
            ),
            // Non-consecutive jump (P3 -> P6) and indented paragraph must NOT stitch
            PageZonePiece(
                origPage = 6,
                mainText = "　　新章节独立自然段。",
                headerText = "第 4 章 网络层",
                footerText = "iv",
            ),
        )
        val assembled = DocumentCropEngine.assembleMultiZonePages(
            pieces = pieces,
            hasHeaderZone = true,
            hasFooterZone = true,
        )
        assertTrue(assembled.ok)
        assertTrue(assembled.main.text.contains("传统的基于丢包反馈的拥塞协议往往会导致"))
        assertTrue(assembled.main.text.contains("估计的 transport 机制逐渐成为主流方案。"))
        assertTrue(assembled.main.text.contains("主流方案。\n\n　　新章节独立自然段。"))
        assertEquals("[P1-3] 第 3 章 传输层协议\n[P6] 第 4 章 网络层", assembled.header.text)
        assertEquals("[P2] 参见 RFC 9002 第 7 节说明。", assembled.footer.text)
        assertTrue(assembled.merged.text.startsWith("> 第 3 章 传输层协议（P1-3）"))
        assertTrue(assembled.merged.text.contains("---\n\n[P2] 参见 RFC 9002 第 7 节说明。"))

        // Chapter 3 vs Chapter 4 must never false-merge even on consecutive pages 3 and 4
        val chapCheck = DocumentCropEngine.assembleMultiZonePages(
            pieces = listOf(
                PageZonePiece(origPage = 3, mainText = "A.", headerText = "Chapter 3"),
                PageZonePiece(origPage = 4, mainText = "B.", headerText = "Chapter 4"),
            ),
            hasHeaderZone = true,
            hasFooterZone = false,
        )
        assertEquals("[P3] Chapter 3\n[P4] Chapter 4", chapCheck.header.text)
    }
}
