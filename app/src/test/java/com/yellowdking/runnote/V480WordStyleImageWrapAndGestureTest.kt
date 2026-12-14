package com.yellowdking.runnote

import androidx.compose.ui.text.input.TextFieldValue
import com.yellowdking.runnote.data.resolveImageDragWrapMode
import com.yellowdking.runnote.data.resolveImageDragWrapModeWithHysteresis
import com.yellowdking.runnote.data.serializeNoteBodyBlocks
import com.yellowdking.runnote.ui.editors.EditableNoteSegment
import com.yellowdking.runnote.ui.editors.INLINE_IMAGE_LONG_PRESS_MS
import com.yellowdking.runnote.ui.editors.applyImageLayoutUpdate
import com.yellowdking.runnote.ui.editors.collectConsecutiveWrappedPreviewParagraphLines
import com.yellowdking.runnote.ui.editors.moveImageSegmentInList
import com.yellowdking.runnote.ui.editors.moveMarkdownImageLine
import com.yellowdking.runnote.ui.editors.segmentsToBlocks
import com.yellowdking.runnote.ui.editors.updateMarkdownImageWrapAtLine
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V480WordStyleImageWrapAndGestureTest {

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
    fun hysteresisWrapResolutionStabilityAndBackwardCompatibility() {
        // 1-arg backward compatibility (< 0.34 -> left, > 0.66 -> right, else none)
        assertEquals("left", resolveImageDragWrapMode(0.33f))
        assertEquals("none", resolveImageDragWrapMode(0.34f))
        assertEquals("none", resolveImageDragWrapMode(0.66f))
        assertEquals("right", resolveImageDragWrapMode(0.67f))

        // Hysteresis from "none": switches only at < 0.32 or > 0.68
        assertEquals("left", resolveImageDragWrapModeWithHysteresis(0.319f, "none"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.32f, "none"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.35f, "none"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.65f, "none"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.68f, "none"))
        assertEquals("right", resolveImageDragWrapModeWithHysteresis(0.681f, "none"))

        // Hysteresis from "left": stays "left" up to 0.38 without flickering in 0.32..0.38 deadband
        assertEquals("left", resolveImageDragWrapModeWithHysteresis(0.20f, "left"))
        assertEquals("left", resolveImageDragWrapModeWithHysteresis(0.34f, "left"))
        assertEquals("left", resolveImageDragWrapModeWithHysteresis(0.38f, "left"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.381f, "left"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.68f, "left"))
        assertEquals("right", resolveImageDragWrapModeWithHysteresis(0.69f, "left"))

        // Hysteresis from "right": stays "right" down to 0.62 without flickering in 0.62..0.68 deadband
        assertEquals("right", resolveImageDragWrapModeWithHysteresis(0.85f, "right"))
        assertEquals("right", resolveImageDragWrapModeWithHysteresis(0.65f, "right"))
        assertEquals("right", resolveImageDragWrapModeWithHysteresis(0.62f, "right"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.619f, "right"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(0.32f, "right"))
        assertEquals("left", resolveImageDragWrapModeWithHysteresis(0.31f, "right"))

        // NaN safety preserves normalized current wrap mode
        assertEquals("left", resolveImageDragWrapModeWithHysteresis(Float.NaN, "left"))
        assertEquals("right", resolveImageDragWrapModeWithHysteresis(Float.NaN, "right"))
        assertEquals("none", resolveImageDragWrapModeWithHysteresis(Float.NaN, "none"))
    }

    @Test
    fun applyImageLayoutUpdateSmartParagraphPairingAndOrphanPreservation() {
        val aid = "a".repeat(64)

        // 1. Orphan image behavior preserved 100% ([Image] -> [Text(""), Image(w=45, wrap="left"), Text("")])
        val orphan = listOf<EditableNoteSegment>(
            EditableNoteSegment.Image(uid = 1L, assetId = aid, alt = "图片", widthPercent = 100, wrapMode = "none"),
        )
        val orphanWrapped = applyImageLayoutUpdate(orphan, segIndex = 0, nextWrap = "left")
        assertNotNull(orphanWrapped)
        assertEquals(3, orphanWrapped!!.size)
        assertEquals("", (orphanWrapped[0] as EditableNoteSegment.Text).field.text)
        assertEquals("left", (orphanWrapped[1] as EditableNoteSegment.Image).wrapMode)
        assertEquals(45, (orphanWrapped[1] as EditableNoteSegment.Image).widthPercent)
        assertEquals("", (orphanWrapped[2] as EditableNoteSegment.Text).field.text)

        // 2. Paragraphs above image + empty trailing text: wrapping left/right auto-pulls last paragraph beside image
        val paragraphsAbove = listOf<EditableNoteSegment>(
            EditableNoteSegment.Text(10L, TextFieldValue("第一段\n第二段")),
            EditableNoteSegment.Image(11L, aid, "图片", widthPercent = 100, wrapMode = "none"),
            EditableNoteSegment.Text(12L, TextFieldValue("")),
        )
        val pairedLeft = applyImageLayoutUpdate(paragraphsAbove, segIndex = 1, nextWrap = "left")
        assertNotNull(pairedLeft)
        assertEquals(3, pairedLeft!!.size)
        assertEquals("第一段", (pairedLeft[0] as EditableNoteSegment.Text).field.text)
        val pairedImg = pairedLeft[1] as EditableNoteSegment.Image
        assertEquals("left", pairedImg.wrapMode)
        assertEquals(45, pairedImg.widthPercent)
        assertEquals("第二段", (pairedLeft[2] as EditableNoteSegment.Text).field.text)

        // 3. Single paragraph above image + trailing newline: pulls cleanly leaving empty upper Text slot
        val singleAbove = listOf<EditableNoteSegment>(
            EditableNoteSegment.Text(20L, TextFieldValue("唯一段落\n")),
            EditableNoteSegment.Image(21L, aid, "图片", widthPercent = 80, wrapMode = "none"),
            EditableNoteSegment.Text(22L, TextFieldValue("")),
        )
        val pairedRight = applyImageLayoutUpdate(singleAbove, segIndex = 1, nextWrap = "right")
        assertNotNull(pairedRight)
        assertEquals("", (pairedRight!![0] as EditableNoteSegment.Text).field.text)
        assertEquals("right", (pairedRight[1] as EditableNoteSegment.Image).wrapMode)
        assertEquals(45, (pairedRight[1] as EditableNoteSegment.Image).widthPercent)
        assertEquals("唯一段落", (pairedRight[2] as EditableNoteSegment.Text).field.text)

        // 4. Existing non-empty trailing text is kept as the wrapped paragraph without pulling from above
        val alreadyHasBelow = listOf<EditableNoteSegment>(
            EditableNoteSegment.Text(30L, TextFieldValue("上方段落")),
            EditableNoteSegment.Image(31L, aid, "图片", widthPercent = 100, wrapMode = "none"),
            EditableNoteSegment.Text(32L, TextFieldValue("下方现成环绕段落")),
        )
        val keptBelow = applyImageLayoutUpdate(alreadyHasBelow, segIndex = 1, nextWrap = "left")!!
        assertEquals("上方段落", (keptBelow[0] as EditableNoteSegment.Text).field.text)
        assertEquals("下方现成环绕段落", (keptBelow[2] as EditableNoteSegment.Text).field.text)
    }

    @Test
    fun multiStep2DDragAndLiveWrapTransitionsPreserveAllParagraphsWithoutDuplicateTextSegments() {
        val aid = "c".repeat(64)
        var segs: List<EditableNoteSegment> = listOf(
            EditableNoteSegment.Text(1L, TextFieldValue("第一段\n第二段\n第三段")),
            EditableNoteSegment.Image(2L, aid, "图片", widthPercent = 100, wrapMode = "none"),
            EditableNoteSegment.Text(3L, TextFieldValue("")),
        )

        fun assertAlternatingInvariantAndAllParagraphs(current: List<EditableNoteSegment>) {
            for (i in 0 until current.size - 1) {
                assertFalse(
                    "Must never create adjacent duplicate Text segments at $i and ${i + 1}",
                    current[i] is EditableNoteSegment.Text && current[i + 1] is EditableNoteSegment.Text,
                )
            }
            assertTrue(current.first() is EditableNoteSegment.Text)
            assertTrue(current.last() is EditableNoteSegment.Text)
            val allLines = current
                .filterIsInstance<EditableNoteSegment.Text>()
                .flatMap { it.field.text.split('\n') }
                .filter { it.isNotBlank() }
            assertEquals(listOf("第一段", "第二段", "第三段"), allLines)
        }

        // Step 1: Drag left -> auto-pulls "第三段" beside image
        segs = applyImageLayoutUpdate(segs, segIndex = 1, nextWrap = "left")!!
        assertAlternatingInvariantAndAllParagraphs(segs)
        assertEquals("第三段", (segs[2] as EditableNoteSegment.Text).field.text)

        // Step 2: Drag up 1 paragraph -> "第二段\n第三段" now below/beside image, "第一段" above
        segs = moveImageSegmentInList(segs, segIndex = 1, direction = -1)!!
        assertAlternatingInvariantAndAllParagraphs(segs)
        assertEquals("第一段", (segs[0] as EditableNoteSegment.Text).field.text)
        assertEquals("第二段\n第三段", (segs[2] as EditableNoteSegment.Text).field.text)

        // Step 3: Drag across center ("none") then to "right" live during same gesture
        segs = applyImageLayoutUpdate(segs, segIndex = 1, nextWrap = "none")!!
        assertAlternatingInvariantAndAllParagraphs(segs)
        segs = applyImageLayoutUpdate(segs, segIndex = 1, nextWrap = "right")!!
        assertAlternatingInvariantAndAllParagraphs(segs)
        assertEquals("第一段", (segs[0] as EditableNoteSegment.Text).field.text)
        assertEquals("right", (segs[1] as EditableNoteSegment.Image).wrapMode)
        assertEquals("第二段\n第三段", (segs[2] as EditableNoteSegment.Text).field.text)

        // Step 4: Drag up to top, then down 2 steps
        segs = moveImageSegmentInList(segs, segIndex = 1, direction = -1)!!
        assertAlternatingInvariantAndAllParagraphs(segs)
        assertEquals("", (segs[0] as EditableNoteSegment.Text).field.text)
        assertNull("Cannot move above top boundary", moveImageSegmentInList(segs, segIndex = 1, direction = -1))

        segs = moveImageSegmentInList(segs, segIndex = 1, direction = 1)!!
        segs = moveImageSegmentInList(segs, segIndex = 1, direction = 1)!!
        assertAlternatingInvariantAndAllParagraphs(segs)
        assertEquals("第一段\n第二段", (segs[0] as EditableNoteSegment.Text).field.text)
        assertEquals("第三段", (segs[2] as EditableNoteSegment.Text).field.text)

        val md = serializeNoteBodyBlocks(segmentsToBlocks(segs))
        assertTrue(md.contains("wrap=right"))
    }

    @Test
    fun previewMultiLineSquareWrapCollectionAndPreviewLineMovement() {
        val aid = "d".repeat(64)
        val previewLines = listOf(
            "![图片|w=45,wrap=left](asset://$aid)",
            "环绕第一行文字",
            "环绕第二行文字",
            "环绕第三行文字",
            "```kotlin",
            "val x = 1",
            "```",
        )
        val collected = collectConsecutiveWrappedPreviewParagraphLines(previewLines, imageLineIdx = 0)
        assertNotNull(collected)
        assertEquals(1..3, collected!!.first)
        assertEquals("环绕第一行文字\n环绕第二行文字\n环绕第三行文字", collected.second)

        // Stops at blank line, thematic break, or GFM table
        val beforeTable = listOf(
            "![图片|w=45,wrap=right](asset://$aid)",
            "表格前环绕说明",
            "| 列A | 列B |",
            "| --- | --- |",
            "| 1 | 2 |",
        )
        val collectedBeforeTable = collectConsecutiveWrappedPreviewParagraphLines(beforeTable, imageLineIdx = 0)
        assertNotNull(collectedBeforeTable)
        assertEquals(1..1, collectedBeforeTable!!.first)
        assertEquals("表格前环绕说明", collectedBeforeTable.second)

        // Preview vertical line movement swaps across paragraphs but refuses to enter code fences
        val md0 = "第一段\n第二段\n![图片](asset://$aid)"
        val wrappedMd = updateMarkdownImageWrapAtLine(md0, lineIndex = 2, assetId = aid, nextWrapMode = "left")
        assertNotNull(wrappedMd)
        assertEquals("第一段\n![图片|w=45,wrap=left](asset://$aid)\n第二段", wrappedMd)

        val movedUpMd = moveMarkdownImageLine(wrappedMd!!, lineIndex = 1, assetId = aid, direction = -1)
        assertEquals("![图片|w=45,wrap=left](asset://$aid)\n第一段\n第二段", movedUpMd)

        val fencedMd = "```txt\ncode\n```\n![图片](asset://$aid)\n底部段落"
        assertNull("Image must not move into fenced code block", moveMarkdownImageLine(fencedMd, 3, aid, -1))
        val movedBelowParagraph = moveMarkdownImageLine(fencedMd, 3, aid, 1)
        assertEquals("```txt\ncode\n```\n底部段落\n![图片](asset://$aid)", movedBelowParagraph)
    }

    @Test
    fun v480SourceContractsNoGripClutterCenteredWrapLongPressOcrAndVersion480() {
        assertEquals(500L, INLINE_IMAGE_LONG_PRESS_MS)

        val root = resolveProjectRoot()
        assertEquals("4.9.11", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))

        val imgSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextImageLayoutSupport.kt",
        ).readText(Charsets.UTF_8)
        val previewSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextPreviewInkSupport.kt",
        ).readText(Charsets.UTF_8)
        val editorSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/TextNoteEditor.kt",
        ).readText(Charsets.UTF_8)

        // 1. Cluttered top-left '⋮⋮' grip removed
        assertFalse("Top-left '⋮⋮' grip must be removed", imgSupportSrc.contains("⋮⋮"))

        // 2. Centered wrapMode == "none" alignment in both Edit & Preview modes
        assertTrue(imgSupportSrc.contains("Alignment.Center"))
        assertTrue(imgSupportSrc.contains("Alignment.CenterHorizontally"))
        assertTrue(previewSupportSrc.contains("Alignment.Center"))

        // 3. Long-press OCR + 2D short-press drag + 2-finger linear pinch zoom + viewport scroll bridge
        assertTrue(imgSupportSrc.contains("HapticFeedbackType.LongPress"))
        assertTrue(imgSupportSrc.contains("resolveImageDragWrapModeWithHysteresis"))
        assertTrue(imgSupportSrc.contains("twoFingerLinearPinchResize"))
        assertTrue(imgSupportSrc.contains("LocalNoteEditorScrollBridge"))
        assertTrue(editorSrc.contains("LocalNoteEditorScrollBridge"))
        assertTrue(editorSrc.contains("onMoveImageAtLine"))

        // 4. L-shaped Word Square Wrap text measurement in Preview & dynamic height alignment in Edit
        assertTrue(previewSupportSrc.contains("rememberTextMeasurer"))
        assertTrue(previewSupportSrc.contains("onMoveImageAtLine"))
        assertTrue(imgSupportSrc.contains("maxOf(56.dp, imgCardHeightDp)"))
    }
}
