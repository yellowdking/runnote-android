package com.yellowdking.runnote

import androidx.compose.ui.text.input.TextFieldValue
import com.yellowdking.runnote.core.offline.ArgbImage
import com.yellowdking.runnote.core.offline.OcrPreprocessEngine
import com.yellowdking.runnote.core.offline.OcrSmartFormatter
import com.yellowdking.runnote.core.offline.PpOcrV6Engine
import com.yellowdking.runnote.data.Gif89aStreamingEncoder
import com.yellowdking.runnote.data.parseGifMeta
import com.yellowdking.runnote.data.resolveImageDragWrapMode
import com.yellowdking.runnote.ui.editors.EditableNoteSegment
import com.yellowdking.runnote.ui.editors.INLINE_IMAGE_LONG_PRESS_MS
import com.yellowdking.runnote.ui.editors.applyImageLayoutUpdate
import com.yellowdking.runnote.ui.editors.imageWrapModeBadgeLabel
import com.yellowdking.runnote.ui.editors.moveImageSegmentInList
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V470ImageWrapGifAndOcrAuditTest {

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

    @Test
    fun resolveImageDragWrapModeAndSegmentLayoutGuarantees() {
        // 1. Deterministic 1-finger horizontal drag wrap thresholds (< 0.34 -> left, > 0.66 -> right, else none)
        assertEquals("left", resolveImageDragWrapMode(0.0f))
        assertEquals("left", resolveImageDragWrapMode(0.20f))
        assertEquals("left", resolveImageDragWrapMode(0.339f))
        assertEquals("none", resolveImageDragWrapMode(0.34f))
        assertEquals("none", resolveImageDragWrapMode(0.50f))
        assertEquals("none", resolveImageDragWrapMode(0.66f))
        assertEquals("right", resolveImageDragWrapMode(0.661f))
        assertEquals("right", resolveImageDragWrapMode(0.85f))
        assertEquals("right", resolveImageDragWrapMode(1.0f))
        assertEquals("none", resolveImageDragWrapMode(Float.NaN))

        // Minimalist wrap badge labels
        assertEquals("左环绕", imageWrapModeBadgeLabel("left"))
        assertEquals("上下包裹", imageWrapModeBadgeLabel("none"))
        assertEquals("右环绕", imageWrapModeBadgeLabel("right"))

        // 2. Wrapping left/right auto-clamps width > 65 -> 45 and guarantees an adjacent Text segment after image
        val orphanImgOnly = listOf<EditableNoteSegment>(
            EditableNoteSegment.Image(
                uid = 10L,
                assetId = "a".repeat(64),
                alt = "图片",
                widthPercent = 100,
                wrapMode = "none",
            ),
        )
        val wrappedLeft = applyImageLayoutUpdate(orphanImgOnly, segIndex = 0, nextWrap = "left")
        assertNotNull("Expected layout update when wrapping orphan image left", wrappedLeft)
        val segsLeft = wrappedLeft!!
        assertTrue("Expected upper Text segment before wrapped image", segsLeft[0] is EditableNoteSegment.Text)
        val imgLeft = segsLeft[1] as EditableNoteSegment.Image
        assertEquals("left", imgLeft.wrapMode)
        assertEquals("Width > 65 must auto-clamp to 45 on left/right wrap", 45, imgLeft.widthPercent)
        assertTrue(
            "Wrapped image must never be orphaned without an adjacent trailing Text segment",
            segsLeft[2] is EditableNoteSegment.Text,
        )

        // Switching back to "none" (上下包裹) preserves clean upper & lower Text segments
        val unwrapped = applyImageLayoutUpdate(segsLeft, segIndex = 1, nextWrap = "none")
        assertNotNull(unwrapped)
        val segsNone = unwrapped!!
        assertTrue(segsNone[0] is EditableNoteSegment.Text)
        assertEquals("none", (segsNone[1] as EditableNoteSegment.Image).wrapMode)
        assertTrue(segsNone[2] is EditableNoteSegment.Text)

        // 3. 2D grip vertical reorder across paragraphs and across another image preserves Text slots
        val twoParagraphs = listOf<EditableNoteSegment>(
            EditableNoteSegment.Text(1L, TextFieldValue("第一段\n第二段")),
            EditableNoteSegment.Image(2L, "b".repeat(64), "图片", 45, "right"),
            EditableNoteSegment.Text(3L, TextFieldValue("第三段")),
        )
        val movedUp = moveImageSegmentInList(twoParagraphs, segIndex = 1, direction = -1)
        assertNotNull(movedUp)
        assertEquals("第一段", (movedUp!![0] as EditableNoteSegment.Text).field.text)
        assertEquals("b".repeat(64), (movedUp[1] as EditableNoteSegment.Image).assetId)
        assertEquals("第二段\n第三段", (movedUp[2] as EditableNoteSegment.Text).field.text)
    }

    @Test
    fun nestedQuoteLookaheadDisambiguationVsEnumerationQuotes() {
        // Nested 4-double-quote speech converts inner pair to ‘...’
        assertEquals(
            "他说：“先测试‘嵌套’效果。”",
            OcrSmartFormatter.proofreadText("他说：“先测试“嵌套”效果。”"),
        )
        assertEquals(
            "他说：“先测试‘嵌套’效果。”",
            OcrSmartFormatter.proofreadText("""他说:"先测试"嵌套"效果.""""),
        )
        assertEquals(
            "提示：“请点击‘确定’按钮”。",
            OcrSmartFormatter.proofreadText("提示：“请点击“确定”按钮”。"),
        )

        // Enumeration lists and parallel outer quotes must remain outer “...” pairs
        assertEquals(
            "“第一点”、“第二点”与“第三点”。",
            OcrSmartFormatter.proofreadText("“第一点”、“第二点”与“第三点”。"),
        )
        assertEquals(
            "“第一点”、“第二点”与“第三点”。",
            OcrSmartFormatter.proofreadText("”第一点”、”第二点”与”第三点”."),
        )
        assertEquals(
            "“系统升级”与“离线识图”。",
            OcrSmartFormatter.proofreadText("“系统升级”与“离线识图”。"),
        )
        assertEquals(
            "把“旧词”改为“新词”。",
            OcrSmartFormatter.proofreadText("把“旧词”改为“新词”。"),
        )
    }

    @Test
    fun cjkParenPercentCommaAndSentenceFinalMiddleDotRestoration() {
        // (中文), and 100%, punctuation restoration
        assertEquals("（中文），", OcrSmartFormatter.proofreadText("(中文),"))
        assertEquals(
            "备注（中文），完成度 100%，效果良好。",
            OcrSmartFormatter.proofreadText("备注(中文),完成度 100%,效果良好."),
        )
        assertEquals(
            "当前进度 100%，",
            OcrSmartFormatter.proofreadText("当前进度 100%,"),
        )
        // Thousands separators and version strings remain untouched while CJK commas/periods restore
        assertEquals(
            "样本数 1,000，版本 v4.7.0，校验通过。",
            OcrSmartFormatter.proofreadText("样本数 1,000,版本 v4.7.0,校验通过."),
        )

        // Sentence-final blurred middle-dot [·•] recovery without touching mid-line 卡尔·马克思
        assertEquals(
            "卡尔·马克思提出了重要理论。",
            OcrSmartFormatter.proofreadText("卡尔·马克思提出了重要理论·"),
        )
        assertEquals(
            "他说：“已完成全部识图校验。”",
            OcrSmartFormatter.proofreadText("他说：“已完成全部识图校验·”"),
        )
        assertEquals(
            "第一阶段验证通过。",
            OcrSmartFormatter.proofreadText("第一阶段验证通过•"),
        )
    }

    @Test
    fun computeTextEdgeEnergySelectsSharpestAnimatedGifFrame() {
        val w = 120
        val h = 64
        // Frame 0: completely blank white frame (common in screen-recorded GIFs)
        val blankFrame = ArgbImage.filled(w, h, 0xFFFFFFFF.toInt())

        // Frame 1: faint low-contrast faded transition frame
        val fadedPx = IntArray(w * h) { 0xFFF8F8F8.toInt() }
        for (y in 20 until 44 step 6) {
            for (x in 16 until 104) {
                fadedPx[y * w + x] = 0xFFDCDCDC.toInt()
            }
        }
        val fadedFrame = ArgbImage(w, h, fadedPx)

        // Frame 2: sharp high-contrast dark text stroke pattern on white canvas
        val sharpPx = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        for (y in 16 until 48) {
            for (x in 14 until 106) {
                val stroke = ((x / 3 + y / 3) % 2 == 0) && (y % 7 != 0)
                if (stroke) {
                    sharpPx[y * w + x] = 0xFF141618.toInt()
                }
            }
        }
        val sharpFrame = ArgbImage(w, h, sharpPx)

        val eBlank = OcrPreprocessEngine.computeTextEdgeEnergy(blankFrame)
        val eFaded = OcrPreprocessEngine.computeTextEdgeEnergy(fadedFrame)
        val eSharp = OcrPreprocessEngine.computeTextEdgeEnergy(sharpFrame)

        assertEquals(0f, eBlank, 1e-4f)
        assertTrue("Faded frame must have higher edge energy than blank frame ($eFaded vs $eBlank)", eFaded > eBlank)
        assertTrue("Sharp text frame must have much higher edge energy than faded frame ($eSharp vs $eFaded)", eSharp > eFaded * 3f)

        val frames = listOf(blankFrame, fadedFrame, sharpFrame, fadedFrame)
        assertEquals(2, OcrPreprocessEngine.selectSharpestFrameIndex(frames))

        // Verify streaming GIF encoder produces a multi-frame animated GIF detected by parseGifMeta
        val enc = Gif89aStreamingEncoder(w, h)
        enc.addArgbPixels(blankFrame.pixels, delayCs = 10)
        enc.addArgbPixels(fadedFrame.pixels, delayCs = 10)
        enc.addArgbPixels(sharpFrame.pixels, delayCs = 10)
        val gifBytes = enc.finish()
        val meta = parseGifMeta(gifBytes)
        assertTrue(meta.isGif)
        assertTrue(meta.isAnimated)
        assertEquals(3, meta.frameCount)
    }

    @Test
    fun ppOcrV6ConstantsMinimalistUiAndVersion470Audit() {
        // 1. PpOcrV6Engine constants
        assertEquals(0.98f, PpOcrV6Engine.CLS_ROTATE_THRESH, 1e-6f)
        assertEquals(
            "。，“”‘’\"'、：；？！（）《》【】「」『』·—….,:;?!",
            PpOcrV6Engine.DELICATE_PUNCT_SET,
        )
        assertEquals(500L, INLINE_IMAGE_LONG_PRESS_MS)

        // 2. Version 4.9.4 / versionCode 45 & minimalist UI audit
        val root = resolveProjectRoot()
        assertEquals("4.9.11", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))

        val imgSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextImageLayoutSupport.kt",
        ).readText(Charsets.UTF_8)
        assertFalse("Cluttered bottom option row ('不环绕') must be removed", imgSupportSrc.contains("不环绕"))
        assertTrue("Minimalist wrap badges must be present", imgSupportSrc.contains("左环绕") && imgSupportSrc.contains("右环绕") && imgSupportSrc.contains("上下包裹"))
        assertTrue("Minimalist OCR busy pill '识别中' must be present", imgSupportSrc.contains("识别中"))
        assertFalse("Tiny corner grip '⋮⋮' must be removed in favor of full-card short-press 2D drag", imgSupportSrc.contains("⋮⋮"))
        assertTrue("Long-press haptic feedback must be wired", imgSupportSrc.contains("HapticFeedbackType.LongPress"))

        val previewSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextPreviewInkSupport.kt",
        ).readText(Charsets.UTF_8)
        assertTrue("Preview mode must wire onWrapImageAtLine", previewSupportSrc.contains("onWrapImageAtLine"))
        assertTrue("Preview mode must wire onOcrAsset", previewSupportSrc.contains("onOcrAsset"))

        val preprocessSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/data/OcrImagePreprocess.kt",
        ).readText(Charsets.UTF_8)
        assertTrue("Animated GIF sharpest-frame decodeBestOcrBitmap must be present", preprocessSrc.contains("decodeBestOcrBitmap"))
    }
}
