package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.offline.ArgbImage
import com.yellowdking.runnote.core.offline.OcrLayoutEngine
import com.yellowdking.runnote.core.offline.OcrLineItem
import com.yellowdking.runnote.core.offline.OcrPointF
import com.yellowdking.runnote.core.offline.OcrPreprocessEngine
import com.yellowdking.runnote.core.offline.OcrSmartFormatter
import com.yellowdking.runnote.core.offline.OcrTextBox
import com.yellowdking.runnote.core.offline.OcrVisualRow
import com.yellowdking.runnote.core.offline.PpOcrV6Engine
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reflection-backed headless test canvas avoiding compile-time `java.awt.*` references
 * against AGP's `android.jar` bootclasspath.
 */
private class V460HeadlessCanvas(val width: Int, val height: Int, bgArgb: Int) {
    private val bufferedCls: Class<*> = Class.forName("java.awt.image.BufferedImage")
    private val g2dCls: Class<*> = Class.forName("java.awt.Graphics2D")
    private val colorCls: Class<*> = Class.forName("java.awt.Color")
    private val fontCls: Class<*> = Class.forName("java.awt.Font")
    private val hintsCls: Class<*> = Class.forName("java.awt.RenderingHints")
    private val imgObj: Any
    private val gObj: Any

    init {
        System.setProperty("java.awt.headless", "true")
        val typeIntArgb = bufferedCls.getField("TYPE_INT_ARGB").getInt(null)
        imgObj = bufferedCls
            .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance(width, height, typeIntArgb)
        gObj = bufferedCls.getMethod("createGraphics").invoke(imgObj)!!

        val setHint = g2dCls.getMethod("setRenderingHint", Class.forName("java.awt.RenderingHints\$Key"), Any::class.java)
        setHint.invoke(gObj, hintsCls.getField("KEY_ANTIALIASING").get(null), hintsCls.getField("VALUE_ANTIALIAS_ON").get(null))
        setHint.invoke(gObj, hintsCls.getField("KEY_TEXT_ANTIALIASING").get(null), hintsCls.getField("VALUE_TEXT_ANTIALIAS_ON").get(null))
        setHint.invoke(gObj, hintsCls.getField("KEY_RENDERING").get(null), hintsCls.getField("VALUE_RENDER_QUALITY").get(null))

        val a = (bgArgb ushr 24) and 0xFF
        val r = (bgArgb ushr 16) and 0xFF
        val g = (bgArgb ushr 8) and 0xFF
        val b = bgArgb and 0xFF
        setColor(r, g, b, a)
        fillRect(0, 0, width, height)
    }

    fun setColor(r: Int, g: Int, b: Int, a: Int = 255) {
        val c = colorCls
            .getConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            .newInstance(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255), a.coerceIn(0, 255))
        g2dCls.getMethod("setColor", colorCls).invoke(gObj, c)
    }

    fun setBoldSansFont(sizePx: Int) {
        val boldStyle = fontCls.getField("BOLD").getInt(null)
        val font = fontCls
            .getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance("SansSerif", boldStyle, sizePx)
        g2dCls.getMethod("setFont", fontCls).invoke(gObj, font)
    }

    fun trySetCjkFont(sampleChars: String, sizePx: Float): Boolean {
        return try {
            val geCls = Class.forName("java.awt.GraphicsEnvironment")
            val ge = geCls.getMethod("getLocalGraphicsEnvironment").invoke(null)
            val fonts = geCls.getMethod("getAllFonts").invoke(ge) as Array<*>
            val canDisplay = fontCls.getMethod("canDisplay", Char::class.javaPrimitiveType)
            val chosen = fonts.firstOrNull { f ->
                f != null && sampleChars.all { ch -> canDisplay.invoke(f, ch) as Boolean }
            } ?: return false
            val boldStyle = fontCls.getField("BOLD").getInt(null)
            val derived = fontCls
                .getMethod("deriveFont", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                .invoke(chosen, boldStyle, sizePx)
            g2dCls.getMethod("setFont", fontCls).invoke(gObj, derived)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun fillRect(x: Int, y: Int, w: Int, h: Int) {
        g2dCls.getMethod(
            "fillRect",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(gObj, x, y, w, h)
    }

    fun drawString(text: String, x: Int, y: Int) {
        g2dCls.getMethod(
            "drawString",
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(gObj, text, x, y)
    }

    fun finish(): ArgbImage {
        g2dCls.getMethod("dispose").invoke(gObj)
        val px = IntArray(width * height)
        bufferedCls.getMethod(
            "getRGB",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            IntArray::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(imgObj, 0, 0, width, height, px, 0, width)
        return ArgbImage(width, height, px)
    }
}

class V460TouchZoomAndSmartOcrTest {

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

    private fun quadRect(l: Float, t: Float, r: Float, b: Float): List<OcrPointF> = listOf(
        OcrPointF(l, t),
        OcrPointF(r, t),
        OcrPointF(r, b),
        OcrPointF(l, b),
    )

    @Test
    fun touchPinchLinearImageResizeStrictLinearityClampingAndNoResizeButtonInUi() {
        // 1. Strict mathematical linearity: W(span) = W0 * (span / span0) => dW / dSpan = W0 / span0 = constant!
        val startPct = 50f
        val initialSpan = 200f
        val expectedSlopePer10Px = (startPct / initialSpan) * 10f // +2.5% for every +10px spread

        var prevW = computePinchLinearImageResizeFloat(startPct, 100f / initialSpan, wrapMode = "none")
        assertEquals(25f, prevW, 1e-4f)
        for (span in 110..380 step 10) {
            val curW = computePinchLinearImageResizeFloat(startPct, span.toFloat() / initialSpan, wrapMode = "none")
            val delta = curW - prevW
            assertEquals("Every +10px finger spread must produce strictly identical +2.5% width change", expectedSlopePer10Px, delta, 1e-4f)
            prevW = curW
        }

        // 2. Bounds clamping for unwrapped ("none" -> 20..100) and wrapped ("left"/"right" -> 20..65) + NaN/0 safety
        assertEquals(20f, computePinchLinearImageResizeFloat(60f, 0.1f, "none"), 1e-4f)
        assertEquals(100f, computePinchLinearImageResizeFloat(60f, 2.5f, "none"), 1e-4f)
        assertEquals(65f, computePinchLinearImageResizeFloat(45f, 2.0f, "left"), 1e-4f)
        assertEquals(65f, computePinchLinearImageResizeFloat(45f, 2.0f, "right"), 1e-4f)
        assertEquals(20f, computePinchLinearImageResizeFloat(45f, 0.2f, "right"), 1e-4f)
        assertEquals(55f, computePinchLinearImageResizeFloat(55f, Float.NaN, "none"), 1e-4f)
        assertEquals(55f, computePinchLinearImageResizeFloat(55f, -1f, "none"), 1e-4f)

        // 3. UI & Version 4.9.3 (versionCode = 52) source verification
        val root = resolveProjectRoot()
        assertEquals("4.9.11", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))

        val imgSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextImageLayoutSupport.kt",
        ).readText(Charsets.UTF_8)
        assertFalse("Legacy corner ↔ resize button must be removed from EditorInlineImageCard", imgSupportSrc.contains("\"↔\""))
        assertFalse("Legacy single-handle detectHorizontalDragGestures must be removed", imgSupportSrc.contains("detectHorizontalDragGestures"))
        assertFalse("680.dp height cap deadzone must be removed from inline image cards", imgSupportSrc.contains("max = 680.dp"))
        assertTrue("Multi-touch twoFingerLinearPinchResize must be used", imgSupportSrc.contains("twoFingerLinearPinchResize"))
        assertTrue("Fullscreen preview must support smooth double-tap zoom toggle", imgSupportSrc.contains("onDoubleTap"))

        val previewSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextPreviewInkSupport.kt",
        ).readText(Charsets.UTF_8)
        assertTrue("Preview mode must wire onResizeImageAtLine for inline pinch resize", previewSupportSrc.contains("onResizeImageAtLine"))
    }

    @Test
    fun dbNetSatellitePunctuationCoalescingCtcPeakRecoveryAndSparseShadowPreservation(): Unit = runBlocking {
        // 1. Satellite leading quote + trailing period boxes absorbed into main text quad with horizontal breathing margin
        val leadQuote = quadRect(24f, 60f, 36f, 74f)
        val mainLine = quadRect(42f, 60f, 360f, 92f)
        val trailPeriod = quadRect(366f, 76f, 380f, 90f)
        val coalesced = PpOcrV6Engine.coalesceAndPadDetQuads(
            quads = listOf(leadQuote, mainLine, trailPeriod),
            srcW = 500,
            srcH = 160,
        )
        assertEquals("Leading quote and trailing period satellites must coalesce into 1 unified quad", 1, coalesced.size)
        val merged = coalesced[0]
        assertTrue("Merged quad must cover leading quote with breathing pad (< 24f), got ${merged[0].x}", merged[0].x < 24f)
        assertTrue("Merged quad must cover trailing period with breathing pad (> 380f), got ${merged[1].x}", merged[1].x > 380f)

        // Adjacent table cells separated by a column gutter must remain distinct and non-overlapping
        val cellA = quadRect(40f, 60f, 150f, 92f)
        val cellB = quadRect(240f, 60f, 350f, 92f)
        val tableCoalesced = PpOcrV6Engine.coalesceAndPadDetQuads(listOf(cellA, cellB), srcW = 420, srcH = 150)
        assertEquals("Distinct table cells must never merge", 2, tableCoalesced.size)
        assertTrue(
            "Padded table cells must never overlap across gutter",
            tableCoalesced[0].maxOf { it.x } < tableCoalesced[1].minOf { it.x },
        )

        // 2. Punctuation-aware CTC peak recovery when blank slightly outscores delicate punctuation
        assertTrue(
            PpOcrV6Engine.shouldRecoverDelicatePunctuationFromBlank(
                blankProb = 0.62f,
                topNonBlankProb = 0.31f,
                prevSameTokenProb = 0.08f,
                nextSameTokenProb = 0.11f,
                isDelicatePunct = true,
            )
        )
        assertFalse(
            "Non-punctuation characters must not override blank",
            PpOcrV6Engine.shouldRecoverDelicatePunctuationFromBlank(
                blankProb = 0.62f,
                topNonBlankProb = 0.31f,
                prevSameTokenProb = 0.08f,
                nextSameTokenProb = 0.11f,
                isDelicatePunct = false,
            )
        )
        assertFalse(
            "High-confidence blank (>= 0.78) must remain blank",
            PpOcrV6Engine.shouldRecoverDelicatePunctuationFromBlank(
                blankProb = 0.85f,
                topNonBlankProb = 0.12f,
                prevSameTokenProb = 0.04f,
                nextSameTokenProb = 0.03f,
                isDelicatePunct = true,
            )
        )

        // 3. Sparse shadowed page (< 0.4% ink pixels) must NOT blacken paper background noise
        val sparseCanvas = V460HeadlessCanvas(760, 520, bgArgb = 0xFFB4B6B9.toInt())
        for (x in 0 until 760 step 4) {
            val shade = (142 + (x * 62) / 760).coerceIn(130, 210)
            sparseCanvas.setColor(shade, shade, shade)
            sparseCanvas.fillRect(x, 0, 4, 520)
        }
        sparseCanvas.setColor(52, 54, 58)
        sparseCanvas.setBoldSansFont(34)
        sparseCanvas.drawString("Sparse 460.", 56, 260)
        val sparseShadowImg = sparseCanvas.finish()

        val enhancedSparse = OcrPreprocessEngine.maybeEnhanceLowContrastDocument(sparseShadowImg)
        var brightPixels = 0
        for (c in enhancedSparse.pixels) {
            val lum = (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            if (lum >= 220) brightPixels++
        }
        val brightFrac = brightPixels.toFloat() / enhancedSparse.pixels.size.toFloat()
        assertTrue(
            "Sparse shadowed page background must stay bright white (>90% bright pixels), got $brightFrac",
            brightFrac > 0.90f,
        )

        val sparseOcr = PpOcrV6Engine.recognizeArgbImage(sparseShadowImg, autoOrient = false, includeLayout = false)
        assertTrue("Expected '460' in sparse shadowed page OCR: '${sparseOcr.text}'", sparseOcr.text.contains("460"))

        // 4. Real PP-OCRv6 inference on CJK quoted & punctuated sentence when host CJK font is available
        val cjkCanvas = V460HeadlessCanvas(860, 170, bgArgb = 0xFFFFFFFF.toInt())
        val hasCjkFont = cjkCanvas.trySetCjkFont("“第一点”、第二与三。", 36f)
        if (hasCjkFont) {
            cjkCanvas.setColor(16, 18, 22)
            cjkCanvas.drawString("“第一点”、“第二点”与“第三点”。", 36, 102)
            val cjkImg = cjkCanvas.finish()
            val cjkOcr = PpOcrV6Engine.recognizeArgbImage(cjkImg, autoOrient = false, includeLayout = false)
            assertTrue(
                "Expected balanced quotes and trailing 。 in real PP-OCRv6 output, got: '${cjkOcr.text}'",
                cjkOcr.text.contains("“") && cjkOcr.text.contains("”") && cjkOcr.text.endsWith("。"),
            )
        } else {
            cjkCanvas.finish()
            Unit
        }
    }

    @Test
    fun contextAwarePunctuationProofreadingQuotesLookalikesAndProtectedTokens() {
        // 1. Mis-oriented quotes + ASCII trailing period -> balanced “...” and 。
        assertEquals(
            "“第一点”、“第二点”与“第三点”。",
            OcrSmartFormatter.proofreadText("”第一点”、”第二点”与”第三点”."),
        )
        assertEquals(
            "“系统升级”与“离线识图”。",
            OcrSmartFormatter.proofreadText("“系统升级“与''离线识图''0"),
        )

        // 2. Nested single quotes ‘...’ inside double quotes “...” + trailing 'o' period restoration
        assertEquals(
            "“他说‘今天天气真好’，大家都很高兴。”",
            OcrSmartFormatter.proofreadText("”他说’今天天气真好’,大家都很高兴o”"),
        )

        // 3. Preserve 24" inch mark, v4.6.0, 3.14, 192.168.1.1, 12:30, key="val", don't, user's, URLs
        val mixedTech =
            """配备 24" 显示器,版本 v4.6.0,圆周率 3.14,地址 192.168.1.1,时间:12:30,配置 key="val",don't 担心 user's 数据."""
        val proofMixed = OcrSmartFormatter.proofreadText(mixedTech)
        assertTrue("24\" inch mark must be preserved: $proofMixed", proofMixed.contains("24\""))
        assertTrue("Version v4.6.0 must be preserved: $proofMixed", proofMixed.contains("v4.6.0"))
        assertTrue("Decimal 3.14 must be preserved: $proofMixed", proofMixed.contains("3.14"))
        assertTrue("IP 192.168.1.1 must be preserved: $proofMixed", proofMixed.contains("192.168.1.1"))
        assertTrue("CJK colon + 12:30 time must be preserved: $proofMixed", proofMixed.contains("时间：12:30"))
        assertTrue("Attribute key=\"val\" must be preserved: $proofMixed", proofMixed.contains("""key="val""""))
        assertTrue("English contractions don't and user's must be preserved: $proofMixed", proofMixed.contains("don't") && proofMixed.contains("user's"))
        assertTrue("Trailing CJK sentence period must become 。: $proofMixed", proofMixed.endsWith("。"))

        // 4. Katakana lookalikes + numeric O/l lookalikes + high-certainty Chinese collocations
        val rawNoisy =
            "第ー章 2O26年周未,我们自已己经完成了 l00% 的测试(海拨 3O0米,二口二六年立既生效,既使在繁忙时侯也不得己不能本未倒置)o"
        val cleaned = OcrSmartFormatter.proofreadText(rawNoisy)
        assertEquals(
            "第一章 2026年周末，我们自己已经完成了 100% 的测试（海拔 300米，二〇二六年立即生效，即使在繁忙时候也不得已不能本末倒置）。",
            cleaned,
        )
    }

    @Test
    fun smartParagraphReflowCrossLineProofreadingAndStructuralPreservation() {
        // Construct a realistic multi-block page:
        // - Centered large Heading ("第一章 系统说明")
        // - Indented Paragraph 1 across 3 soft-wrapped lines splitting "自\n已", "周\n未", and "”跨行引\n用”"
        // - Indented Paragraph 2 across 2 soft-wrapped lines with English hyphenation "algo-\nrithm"
        // - 2 numbered list items ("1. 第一项任务", "2. 第二项任务")
        // - Wide-gap key-value footer ("负责人：李明  状态：己就绪")
        val rows = listOf(
            OcrVisualRow(text = "第ー章 系统说明", left = 210f, right = 430f, top = 30f, bottom = 72f, height = 42f),
            OcrVisualRow(text = "在这个周", left = 96f, right = 600f, top = 104f, bottom = 132f, height = 28f),
            OcrVisualRow(text = "未，我们自", left = 40f, right = 598f, top = 144f, bottom = 172f, height = 28f),
            OcrVisualRow(text = "已完成了”跨行引", left = 40f, right = 602f, top = 184f, bottom = 212f, height = 28f),
            OcrVisualRow(text = "用”的全部验证.", left = 40f, right = 290f, top = 224f, bottom = 252f, height = 28f),
            OcrVisualRow(text = "第二段采用核心 algo-", left = 96f, right = 596f, top = 292f, bottom = 320f, height = 28f),
            OcrVisualRow(text = "rithm 提升准确率.", left = 40f, right = 320f, top = 332f, bottom = 360f, height = 28f),
            OcrVisualRow(text = "1. 完成图片双指线性缩放", left = 40f, right = 390f, top = 402f, bottom = 430f, height = 28f),
            OcrVisualRow(text = "2. 完成标点与排版智能修复", left = 40f, right = 415f, top = 442f, bottom = 470f, height = 28f),
            OcrVisualRow(text = "负责人:李明  状态:己就绪", left = 40f, right = 460f, top = 512f, bottom = 540f, height = 28f, hasWideGap = true),
        )

        val reflowed = OcrSmartFormatter.reflowVisualRows(rows, proofread = true)
        val outLines = reflowed.split('\n')

        assertEquals(6, outLines.size)
        assertEquals("第一章 系统说明", outLines[0])
        assertEquals("在这个周末，我们自己完成了“跨行引用”的全部验证。", outLines[1])
        assertEquals("第二段采用核心 algorithm 提升准确率。", outLines[2])
        assertEquals("1. 完成图片双指线性缩放", outLines[3])
        assertEquals("2. 完成标点与排版智能修复", outLines[4])
        assertEquals("负责人：李明  状态：已就绪", outLines[5])

        // Also verify OcrPreprocessEngine.sortLinesReadingOrder & OcrLayoutEngine.analyzeLayout wire OcrSmartFormatter
        val lineItems = listOf(
            OcrLineItem("今天周", 0.96f, quadRect(40f, 40f, 520f, 68f), 40, 40, 520, 68),
            OcrLineItem("未自已写笔记.", 0.96f, quadRect(40f, 80f, 260f, 108f), 40, 80, 260, 108),
        )
        val (_, orderedText) = OcrPreprocessEngine.sortLinesReadingOrder(lineItems, enableXyCut = true)
        assertEquals("今天周末自己写笔记。", orderedText)

        val layoutRes = OcrLayoutEngine.analyzeLayout(
            listOf(
                OcrTextBox("今天周", 40, 40, 520, 68),
                OcrTextBox("未自已写笔记.", 40, 80, 260, 108),
            )
        )
        assertEquals("今天周末自己写笔记。", layoutRes.plainText)
        assertEquals("今天周末自己写笔记。", layoutRes.richMarkdown)
    }
}
