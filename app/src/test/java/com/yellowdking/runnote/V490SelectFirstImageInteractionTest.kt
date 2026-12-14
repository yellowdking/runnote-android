package com.yellowdking.runnote

import androidx.compose.ui.text.input.TextFieldValue
import com.yellowdking.runnote.ui.editors.EditableNoteSegment
import com.yellowdking.runnote.ui.editors.INLINE_IMAGE_LONG_PRESS_MS
import com.yellowdking.runnote.ui.editors.ImageGesturePolicy
import com.yellowdking.runnote.ui.editors.ImageTapAction
import com.yellowdking.runnote.ui.editors.SELECTED_IMAGE_DRAG_SLOP_DP
import com.yellowdking.runnote.ui.editors.applyImageLayoutUpdate
import com.yellowdking.runnote.ui.editors.computePreviewImageSelectionKeyAtLine
import com.yellowdking.runnote.ui.editors.moveImageSegmentInList
import com.yellowdking.runnote.ui.editors.moveMarkdownImageLineTrackingSelectionKey
import com.yellowdking.runnote.ui.editors.resolveImageTapAndDragPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V490SelectFirstImageInteractionTest {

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
    fun selectFirstGesturePolicyAndThresholds() {
        assertEquals(12f, SELECTED_IMAGE_DRAG_SLOP_DP, 1e-6f)
        assertEquals(500L, INLINE_IMAGE_LONG_PRESS_MS)

        // 1. Unselected editable image -> zero 2D drag interception (100% scroll pass-through), tap selects, no delete clutter
        val unselectedEditable = resolveImageTapAndDragPolicy(isSelected = false, readOnly = false)
        assertEquals(
            ImageGesturePolicy(
                allow2DDrag = false,
                tapAction = ImageTapAction.SELECT,
                showDeleteButton = false,
            ),
            unselectedEditable,
        )

        // 2. Selected editable image -> 2D drag enabled, tap previews fullscreen, delete button visible
        val selectedEditable = resolveImageTapAndDragPolicy(isSelected = true, readOnly = false)
        assertEquals(
            ImageGesturePolicy(
                allow2DDrag = true,
                tapAction = ImageTapAction.PREVIEW,
                showDeleteButton = true,
            ),
            selectedEditable,
        )

        // 3. Read-only image (unselected or selected) -> never drags, tap previews directly, never shows delete button
        val readOnlyUnselected = resolveImageTapAndDragPolicy(isSelected = false, readOnly = true)
        val readOnlySelected = resolveImageTapAndDragPolicy(isSelected = true, readOnly = true)
        val expectedReadOnly = ImageGesturePolicy(
            allow2DDrag = false,
            tapAction = ImageTapAction.PREVIEW,
            showDeleteButton = false,
        )
        assertEquals(expectedReadOnly, readOnlyUnselected)
        assertEquals(expectedReadOnly, readOnlySelected)
    }

    @Test
    fun selectionKeyPreservationAcrossEditAndPreviewLiveReflow() {
        val aid = "e".repeat(64)
        val initialUid = 77L
        val selectedEditKey = "seg:$initialUid"

        var segs: List<EditableNoteSegment> = listOf(
            EditableNoteSegment.Text(1L, TextFieldValue("第一段\n第二段")),
            EditableNoteSegment.Image(initialUid, aid, "图片", widthPercent = 100, wrapMode = "none"),
            EditableNoteSegment.Text(2L, TextFieldValue("第三段")),
        )

        // Live wrap left -> right -> vertical reorder up/down preserves exact segment UID so "seg:77" stays selected
        segs = applyImageLayoutUpdate(segs, segIndex = 1, nextWrap = "left")!!
        segs = moveImageSegmentInList(segs, segIndex = 1, direction = -1)!!
        segs = applyImageLayoutUpdate(segs, segIndex = 1, nextWrap = "right")!!
        segs = moveImageSegmentInList(segs, segIndex = 1, direction = 1)!!
        val finalImg = segs.filterIsInstance<EditableNoteSegment.Image>().single()
        assertEquals(selectedEditKey, "seg:${finalImg.uid}")

        // Preview selection key tracking across single & duplicate assetId reordering
        val dupMd = "![图片](asset://$aid)\n中间段落\n![图片|w=45,wrap=left](asset://$aid)"
        assertEquals("prev:$aid#0", computePreviewImageSelectionKeyAtLine(dupMd, 0, aid))
        assertEquals("prev:$aid#1", computePreviewImageSelectionKeyAtLine(dupMd, 2, aid))

        // Dragging second occurrence (#1) up above paragraph -> still #1; dragging up again above first image -> updates to #0
        val step1 = moveMarkdownImageLineTrackingSelectionKey(dupMd, lineIndex = 2, assetId = aid, direction = -1)
        assertNotNull(step1)
        assertEquals("prev:$aid#1", step1!!.second)

        val step2 = moveMarkdownImageLineTrackingSelectionKey(step1.first, lineIndex = 1, assetId = aid, direction = -1)
        assertNotNull(step2)
        assertEquals("prev:$aid#0", step2!!.second)
    }

    @Test
    fun v490SourceContractsSelectFirstFocusClearAutoDeselectAndVersion490() {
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

        // 1. Select-first policy, 12.dp drag threshold, delete button visibility gate, and zero unselected move consumption
        assertTrue(imgSupportSrc.contains("SELECTED_IMAGE_DRAG_SLOP_DP: Float = 12f"))
        assertTrue(imgSupportSrc.contains("resolveImageTapAndDragPolicy"))
        assertTrue(imgSupportSrc.contains("policy.showDeleteButton"))
        assertTrue(imgSupportSrc.contains("focusManager.clearFocus()"))
        assertTrue(imgSupportSrc.contains("clearImageSelectionOnBlankTap"))

        // 2. Editor & Preview selection state, focus clearing, and auto-deselect on text focus/edit/mode switch/blank tap
        assertTrue(editorSrc.contains("selectedImageKey"))
        assertTrue(editorSrc.contains("focusManager.clearFocus()"))
        assertTrue(editorSrc.contains("clearImageSelectionOnBlankTap"))
        assertTrue(editorSrc.contains("selectedImageKey = null"))
        assertTrue(editorSrc.contains("\"seg:\$imgUid\""))
        assertTrue(previewSupportSrc.contains("selectedImageKey"))
        assertTrue(previewSupportSrc.contains("onSelectImageKey"))
        assertTrue(previewSupportSrc.contains("\"prev:\$aidKey#\$occurrence\""))

        // 3. Minimalist UI rule: no verbose explanatory tips added on image cards
        assertFalse(imgSupportSrc.contains("点击选中"))
        assertFalse(imgSupportSrc.contains("再次点击预览"))
        assertFalse(previewSupportSrc.contains("点击选中"))
    }
}
