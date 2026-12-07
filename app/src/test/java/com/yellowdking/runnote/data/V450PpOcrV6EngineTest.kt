package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.offline.ArgbImage
import com.yellowdking.runnote.core.offline.OcrPreprocessEngine
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.offline.PpOcrV6Engine
import com.yellowdking.runnote.core.offline.SlanetTableEngine
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V450PpOcrV6EngineTest {

    private fun resolveProjectRoot(): File {
        val cwd = File(".").canonicalFile
        return if (File(cwd, "app/build.gradle.kts").isFile) {
            cwd
        } else if (File(cwd, "build.gradle.kts").isFile && cwd.name == "app") {
            cwd.parentFile
        } else {
            cwd
        }
    }

    private fun bufferedToArgb(img: BufferedImage): ArgbImage {
        val w = img.width
        val h = img.height
        val px = IntArray(w * h)
        img.getRGB(0, 0, w, h, px, 0, w)
        return ArgbImage(w, h, px)
    }

    private inline fun renderSyntheticImage(
        width: Int,
        height: Int,
        bgArgb: Int = 0xFFFFFFFF.toInt(),
        draw: (Graphics2D) -> Unit,
    ): ArgbImage {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            val a = (bgArgb ushr 24) and 0xFF
            val r = (bgArgb ushr 16) and 0xFF
            val gr = (bgArgb ushr 8) and 0xFF
            val b = bgArgb and 0xFF
            g.color = Color(r, gr, b, a)
            g.fillRect(0, 0, width, height)
            draw(g)
        } finally {
            g.dispose()
        }
        return bufferedToArgb(img)
    }

    @Test
    fun englishNumericMixedLowContrastAndOptionalCjkRecognitionViaRealPpOcrV6() = runBlocking {
        assertTrue("PP-OCRv6 core ONNX assets must be present", PpOcrV6Engine.hasBundledAssets())
        assertTrue("SLANet-Plus ONNX asset must be present", SlanetTableEngine.hasBundledAsset())
        assertTrue("PP-OCRv6 + SLANet warmUp must succeed", PpOcrV6Engine.warmUp())

        val ping = OfflineAiEngine.pingOcr()
        assertTrue("OfflineAiEngine.pingOcr must succeed via PP-OCRv6", ping.ok)
        assertEquals("已就绪", ping.statusText)

        // 1. Crisp English + numeric + mixed recognition
        val crispImg = renderSyntheticImage(720, 220) { g ->
            g.color = Color(18, 20, 24)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            g.drawString("RunNote 2026 Version 450", 36, 82)
            g.drawString("Invoice Total 9842 USD", 36, 156)
        }
        val crispRes = PpOcrV6Engine.recognizeArgbImage(crispImg, autoOrient = false)
        val lower = crispRes.text.lowercase()
        assertTrue("Expected 'runnote' in '${crispRes.text}'", lower.contains("runnote"))
        assertTrue("Expected '2026' in '${crispRes.text}'", lower.contains("2026"))
        assertTrue("Expected '450' in '${crispRes.text}'", lower.contains("450"))
        assertTrue("Expected 'invoice' in '${crispRes.text}'", lower.contains("invoice"))
        assertTrue("Expected '9842' in '${crispRes.text}'", lower.contains("9842"))
        assertTrue("Expected 'usd' in '${crispRes.text}'", lower.contains("usd"))

        // 2. Grayish low-contrast shadowed camera photo enhancement
        val shadowedImg = renderSyntheticImage(680, 180, bgArgb = 0xFFB0B2B5.toInt()) { g ->
            // Simulate uneven camera lighting gradient across background
            for (x in 0 until 680 step 4) {
                val shade = (145 + (x * 55) / 680).coerceIn(130, 205)
                g.color = Color(shade, shade, shade)
                g.fillRect(x, 0, 4, 180)
            }
            // Low-contrast faded gray ink
            g.color = Color(86, 88, 90)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            g.drawString("Shadow Photo 7391", 40, 106)
        }
        val enhanced = OcrPreprocessEngine.maybeEnhanceLowContrastDocument(shadowedImg)
        assertFalse("Low-contrast shadowed photo should trigger adaptive enhancement", enhanced === shadowedImg)
        val shadowRes = PpOcrV6Engine.recognizeArgbImage(shadowedImg, autoOrient = false)
        assertTrue(
            "Expected '7391' from shadowed low-contrast photo, got '${shadowRes.text}'",
            shadowRes.text.contains("7391"),
        )

        // 3. Optional CJK Chinese recognition when a CJK font is installed on the host JVM
        val cjkFont = runCatching {
            GraphicsEnvironment.getLocalGraphicsEnvironment().allFonts.firstOrNull { f ->
                f.canDisplay('润') && f.canDisplay('记') && f.canDisplay('识') && f.canDisplay('图')
            }
        }.getOrNull()
        if (cjkFont != null) {
            val cjkImg = renderSyntheticImage(680, 160) { g ->
                g.color = Color(16, 18, 22)
                g.font = cjkFont.deriveFont(Font.BOLD, 38f)
                g.drawString("润记识图 2026", 40, 98)
            }
            val cjkRes = PpOcrV6Engine.recognizeArgbImage(cjkImg, autoOrient = false)
            assertTrue(
                "Expected Chinese characters and '2026' in '${cjkRes.text}'",
                cjkRes.text.contains("2026") &&
                    cjkRes.text.any { it == '润' || it == '记' || it == '识' || it == '图' },
            )
        }
    }

    @Test
    fun darkModeScreenshotAndTransparentWhiteInkAutoInversion() = runBlocking {
        // 1. Dark-mode screenshot (#121418 background with #F2F4F8 light text)
        val darkImg = renderSyntheticImage(720, 220, bgArgb = 0xFF121418.toInt()) { g ->
            g.color = Color(0xF2, 0xF4, 0xF8)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            g.drawString("Dark Mode Terminal 8080", 36, 84)
            g.drawString("Night Capture Ready 37", 36, 158)
        }
        val darkRes = OfflineAiEngine.recognizeArgbImage(darkImg)
        val darkLower = darkRes.text.lowercase()
        assertTrue("Expected 'dark' in '${darkRes.text}'", darkLower.contains("dark"))
        assertTrue("Expected 'terminal' in '${darkRes.text}'", darkLower.contains("terminal"))
        assertTrue("Expected '8080' in '${darkRes.text}'", darkLower.contains("8080"))
        assertTrue("Expected 'ready' in '${darkRes.text}'", darkLower.contains("ready"))
        assertTrue("Expected '37' in '${darkRes.text}'", darkLower.contains("37"))

        // 2. White ink drawn on transparent dark-mode sketch canvas
        val transparentWhiteInk = renderSyntheticImage(560, 150, bgArgb = 0x00000000) { g ->
            g.color = Color(248, 250, 252, 255)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 36)
            g.drawString("Sketch Ink 512", 40, 92)
        }
        val sketchRes = PpOcrV6Engine.recognizeArgbImage(transparentWhiteInk, autoOrient = false)
        assertTrue(
            "Expected '512' from white-ink-on-transparent canvas, got '${sketchRes.text}'",
            sketchRes.text.contains("512"),
        )
    }

    @Test
    fun rotated90And180ImagesAutoOrientUprightViaRapidOrientationOnnx() = runBlocking {
        val uprightPage = renderSyntheticImage(640, 480) { g ->
            g.color = Color(20, 22, 26)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 27)
            val lines = listOf(
                "DOCUMENT CHAPTER ONE",
                "System Architecture Overview 2026",
                "Local Neural Engine Pipeline Ready",
                "Performance Latency 18 Milliseconds",
                "Section Summary And Verification",
                "Page Footer Reference Number 450",
            )
            for ((idx, line) in lines.withIndex()) {
                g.drawString(line, 44, 74 + idx * 64)
            }
        }

        // Rotate 90° CW -> rapid_orientation detects "90" and restores upright via 270° CW (90° CCW)
        val rotated90Cw = OcrPreprocessEngine.rotateCw90(uprightPage)
        val res90 = PpOcrV6Engine.recognizeArgbImage(rotated90Cw, autoOrient = true)
        assertEquals("Expected 270° CW restoration for 90° CW input", 270, res90.angleApplied)
        val txt90 = res90.text.lowercase()
        assertTrue("Expected 'chapter' in 90°-rotated OCR: '${res90.text}'", txt90.contains("chapter"))
        assertTrue("Expected '2026' in 90°-rotated OCR: '${res90.text}'", txt90.contains("2026"))
        assertTrue("Expected '450' in 90°-rotated OCR: '${res90.text}'", txt90.contains("450"))

        // Rotate 180° -> rapid_orientation detects "180" and restores upright via 180°
        val rotated180 = OcrPreprocessEngine.rotate180(uprightPage)
        val res180 = PpOcrV6Engine.recognizeArgbImage(rotated180, autoOrient = true)
        assertEquals("Expected 180° restoration for 180° input", 180, res180.angleApplied)
        val txt180 = res180.text.lowercase()
        assertTrue("Expected 'chapter' in 180°-rotated OCR: '${res180.text}'", txt180.contains("chapter"))
        assertTrue("Expected '2026' in 180°-rotated OCR: '${res180.text}'", txt180.contains("2026"))
        assertTrue("Expected '450' in 180°-rotated OCR: '${res180.text}'", txt180.contains("450"))
    }

    @Test
    fun tall4500pxLongScreenshotSeamCrossingAtY2048RecognizedOnceWithoutDuplication() = runBlocking {
        // 800 x 4500 triggers overlapped 2048px window / 256px overlap slicing:
        // Slice 0 = [0, 2048], Slice 1 = [1792, 3840], Slice 2 = [3584, 4500]
        val tallImg = renderSyntheticImage(800, 4500) { g ->
            g.color = Color(18, 20, 24)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            g.drawString("Top Banner Alpha 1001", 60, 260)
            // Baseline at y = 2058 straddles y = 2048 directly (glyphs span y ~ 2026..2064)
            g.drawString("Seam Crossing Token 2048", 60, 2058)
            g.drawString("Bottom Footer Omega 9009", 60, 4180)
        }

        val res = PpOcrV6Engine.recognizeArgbImage(
            image = tallImg,
            autoOrient = false,
            enableSlice = true,
            includeLayout = false,
        )
        val fullLower = res.text.lowercase()
        assertTrue("Expected top token '1001' in '${res.text}'", fullLower.contains("1001"))
        assertTrue("Expected seam-crossing token '2048' in '${res.text}'", fullLower.contains("2048"))
        assertTrue("Expected bottom token '9009' in '${res.text}'", fullLower.contains("9009"))

        val seamMatches = res.lines.count { it.text.contains("2048") }
        assertEquals(
            "Seam-crossing line at y=2048 must be recognized exactly once without duplication, got lines=${res.lines.map { it.text }}",
            1,
            seamMatches,
        )
    }

    @Test
    fun twoColumnXyCutReadingOrderAndBorderedTableSlanetMarkdownReconstruction() = runBlocking {
        // Part A: Two-column XY-cut reading order (Column 1 top-to-bottom, then Column 2 top-to-bottom)
        val twoColImg = renderSyntheticImage(900, 420) { g ->
            g.color = Color(18, 20, 24)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 28)
            // Left column (x = 40..390)
            g.drawString("Left Column Line 11", 40, 100)
            g.drawString("Left Column Line 12", 40, 190)
            g.drawString("Left Column Line 13", 40, 280)
            // Right column (x = 500..860) with clean vertical gutter x = 390..500
            g.drawString("Right Column Line 21", 500, 100)
            g.drawString("Right Column Line 22", 500, 190)
            g.drawString("Right Column Line 23", 500, 280)
        }

        val twoColRes = PpOcrV6Engine.recognizeArgbImage(twoColImg, autoOrient = false, includeLayout = false)
        val orderedTxt = twoColRes.text
        val i11 = orderedTxt.indexOf("11")
        val i12 = orderedTxt.indexOf("12")
        val i13 = orderedTxt.indexOf("13")
        val i21 = orderedTxt.indexOf("21")
        val i22 = orderedTxt.indexOf("22")
        val i23 = orderedTxt.indexOf("23")
        assertTrue("All 6 column lines must be recognized, got:\n$orderedTxt", minOf(i11, i12, i13, i21, i22, i23) >= 0)
        assertTrue(
            "XY-Cut must order all Left Column lines (11,12,13) before Right Column lines (21,22,23), got:\n$orderedTxt",
            i11 < i12 && i12 < i13 && i13 < i21 && i21 < i22 && i22 < i23,
        )

        // Part B: Bordered 3x3 table Markdown reconstruction via PP-OCRv6 + SlanetTableEngine (slanet-plus.onnx)
        val xs = intArrayOf(24, 224, 424, 624)
        val ys = intArrayOf(24, 114, 204, 294)
        val cells = arrayOf(
            arrayOf("Item", "Qty", "Price"),
            arrayOf("Apple", "12", "36"),
            arrayOf("Book", "5", "125"),
        )
        val tableImg = renderSyntheticImage(660, 324) { g ->
            g.color = Color(25, 25, 25)
            g.stroke = BasicStroke(2.2f)
            for (x in xs) g.drawLine(x, ys.first(), x, ys.last())
            for (y in ys) g.drawLine(xs.first(), y, xs.last(), y)

            g.font = Font(Font.SANS_SERIF, Font.BOLD, 28)
            for (r in 0..2) {
                for (c in 0..2) {
                    g.drawString(cells[r][c], xs[c] + 24, ys[r] + 56)
                }
            }
        }

        val tableRes = PpOcrV6Engine.recognizeArgbImage(tableImg, autoOrient = false, includeLayout = true)
        assertTrue("Expected table detection on bordered grid, plain='${tableRes.text}'", tableRes.layout.hasTable)
        val md = tableRes.layout.tableMarkdown
        assertTrue("Expected GFM pipe table syntax in:\n$md", md.contains("|") && md.contains("---"))
        assertTrue("Expected 'Item' and 'Price' headers in:\n$md", md.contains("Item") && md.contains("Price"))
        assertTrue("Expected 'Apple' and '36' in:\n$md", md.contains("Apple") && md.contains("36"))
        assertTrue("Expected 'Book' and '125' in:\n$md", md.contains("Book") && md.contains("125"))

        val directSlanet = SlanetTableEngine.reconstructTableCrop(tableImg, tableRes.uprightLines)
        assertNotNull("Direct SlanetTableEngine.reconstructTableCrop must succeed on bordered table", directSlanet)
        assertTrue("Expected >= 6 reconstructed table cells, got ${directSlanet!!.cellCount}", directSlanet.cellCount >= 6)
        assertTrue(directSlanet.markdown.contains("|") && directSlanet.markdown.contains("---"))
    }

    @Test
    fun v450VersionCode37GitignoreAndCiWorkflowOfflineOcrProvisioningInvariants() {
        val root = resolveProjectRoot()
        assertEquals("4.5.0", File(root, "VERSION").readText(Charsets.UTF_8).trim())

        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 37"))
        assertTrue(gradleSrc.contains("""versionName = "4.5.0""""))

        val gitignoreSrc = File(root, ".gitignore").readText(Charsets.UTF_8)
        for (pattern in listOf(
            "app/src/main/assets/offline_ocr/*.onnx",
            "app/src/main/assets/offline_mt/**",
            "app/src/main/assets/offline_diarization/**",
            "app/src/main/assets/offline_denoiser/**",
            "app/src/main/assets/offline_tts/**",
        )) {
            assertTrue(".gitignore must ignore $pattern", gitignoreSrc.contains(pattern))
        }

        val workflowSrc = File(root, ".github/workflows/android.yml").readText(Charsets.UTF_8)
        assertTrue(workflowSrc.contains("app/src/main/assets/offline_ocr"))
        assertTrue(workflowSrc.contains("key: android-offline-ai-v203-v4"))
        assertTrue(workflowSrc.contains("restore-keys:"))
        assertTrue(workflowSrc.contains("android-offline-ai-v203-"))
        for (onnxName in listOf(
            "PP-OCRv6_det_small.onnx",
            "PP-OCRv6_rec_small.onnx",
            "ch_PP-LCNet_x0_25_textline_ori_cls_mobile.onnx",
            "rapid_orientation.onnx",
            "slanet-plus.onnx",
            "090f04abcd9d9a7498bc4ebf677e4cb9bdce1fe4197ddb7e529f1ef44e1ff94f",
            "6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884",
            "54379ae5174d026780215fc748a7f31910dee36818e63d49e17dc598ecc82df7",
            "2f62c9bfb830a0b417241269fde7ef2d0ad5446c0ed2b8af33b1f6543545e8e2",
            "d57a942af6a2f57d6a4a0372573c696a2379bf5857c45e2ac69993f3b334514b",
        )) {
            assertTrue("android.yml must provision & verify $onnxName", workflowSrc.contains(onnxName))
        }

        assertEquals(2600, OfflineAiEngine.PDF_OCR_RENDER_MAX_DIM)
        assertEquals(2600, OcrClient.PDF_ZONES_RENDER_MAX_DIM)
    }
}
