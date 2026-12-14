package com.yellowdking.runnote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.editors.SketchElementKind
import com.yellowdking.runnote.ui.editors.SketchHandle
import com.yellowdking.runnote.ui.editors.SketchShapeItem
import com.yellowdking.runnote.ui.editors.duplicateShape
import com.yellowdking.runnote.ui.editors.duplicateStroke
import com.yellowdking.runnote.ui.editors.hitTestHandle
import com.yellowdking.runnote.ui.editors.hitTestTopElement
import com.yellowdking.runnote.ui.editors.resizeShape
import com.yellowdking.runnote.ui.editors.resolveSketchColor
import com.yellowdking.runnote.ui.editors.translateShape
import com.yellowdking.runnote.ui.editors.translateStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V4910SketchSelectionAndMoveTest {

    private fun resolveRepoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            if (File(dir, "VERSION").exists() && File(dir, "app/build.gradle.kts").exists()) {
                return dir
            }
            dir = dir.parentFile ?: return dir
        }
        return dir
    }

    @Test
    fun resolveSketchColorHandlesInk() {
        val ink = resolveSketchColor("ink", Color.Red)
        assertEquals(Color(0xFF162A2E), ink)
    }

    @Test
    fun hitTestSelectsUnfilledInteriorAndSmallestNestedShape() {
        val bigRect = SketchShapeItem(
            id = "sh_big",
            type = "rect",
            kind = "rect",
            x = 0.0,
            y = 0.0,
            w = 300.0,
            h = 300.0,
        )
        val smallRect = SketchShapeItem(
            id = "sh_small",
            type = "rect",
            kind = "rect",
            x = 80.0,
            y = 80.0,
            w = 80.0,
            h = 80.0,
        )
        // Center of smallRect is strictly inside BOTH unfilled rects; smallest area wins.
        val hitNested = hitTestTopElement(emptyList(), listOf(bigRect, smallRect), Offset(120f, 120f), 1.0f)
        assertEquals("sh_small", hitNested?.id)
        assertEquals(SketchElementKind.SHAPE, hitNested?.kind)

        // Point inside bigRect away from smallRect still selects bigRect interior!
        val hitBigInterior = hitTestTopElement(emptyList(), listOf(bigRect, smallRect), Offset(240f, 240f), 1.0f)
        assertEquals("sh_big", hitBigInterior?.id)
    }

    @Test
    fun translateStrokePreservesPressureAndMovesCoords() {
        val st = SketchStroke(
            id = "st_1",
            tool = "pen",
            points = listOf(listOf(10.0, 20.0, 0.75), listOf(30.0, 40.0, 0.42)),
        )
        val moved = translateStroke(st, 15f, -5f)
        assertEquals(listOf(25.0, 15.0, 0.75), moved.points[0])
        assertEquals(listOf(45.0, 35.0, 0.42), moved.points[1])
    }

    @Test
    fun resizeShapeUpdatesLineDualCoordsAndTextFontSize() {
        val arrow = SketchShapeItem(
            id = "sh_arr",
            type = "arrow",
            kind = "arrow",
            x = 10.0,
            y = 20.0,
            w = 100.0,
            h = 0.0,
            x1 = 10.0,
            y1 = 20.0,
            x2 = 110.0,
            y2 = 20.0,
        )
        val handle = hitTestHandle(arrow, Offset(114f, 22f), 24f)
        assertEquals(SketchHandle.END, handle)
        val resizedArrow = resizeShape(arrow, SketchHandle.END, Offset(160f, 90f))
        assertEquals(160.0, resizedArrow.x2!!, 0.01)
        assertEquals(90.0, resizedArrow.y2!!, 0.01)
        assertEquals(150.0, resizedArrow.w, 0.01)

        val txt = SketchShapeItem(
            id = "sh_txt",
            type = "text",
            kind = "text",
            x = 0.0,
            y = 0.0,
            w = 120.0,
            h = 30.0,
            fontSize = 15.0,
            text = "润记",
        )
        val resizedText = resizeShape(txt, SketchHandle.SE, Offset(240f, 60f))
        assertEquals(30.0, resizedText.fontSize!!, 0.01)
    }

    @Test
    fun duplicateAndTranslateShapeCreateDistinctIds() {
        val sh = SketchShapeItem(id = "sh_orig", type = "rect", kind = "rect", x = 10.0, y = 10.0, w = 50.0, h = 40.0)
        val moved = translateShape(sh, 20f, 10f)
        assertEquals(30.0, moved.x, 0.01)
        assertEquals(20.0, moved.y, 0.01)

        val dupSh = duplicateShape(sh)
        assertNotEquals(sh.id, dupSh.id)
        assertEquals(28.0, dupSh.x, 0.01)

        val st = SketchStroke(id = "st_orig", points = listOf(listOf(0.0, 0.0)))
        val dupSt = duplicateStroke(st)
        assertNotEquals(st.id, dupSt.id)
        assertEquals(18.0, dupSt.points[0][0], 0.01)
    }

    @Test
    fun version4910AndEditorSelectionContractsHold() {
        val root = resolveRepoRoot()
        assertEquals("4.9.11", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))

        val editorSrc = File(root, "app/src/main/java/com/yellowdking/runnote/ui/editors/SketchCanvasEditor.kt").readText(Charsets.UTF_8)
        assertTrue(editorSrc.contains("""activeTool == "select""""))
        assertTrue(editorSrc.contains("contentTick"))
        assertTrue(editorSrc.contains("pointerInput(note.id, density)"))
        assertTrue(editorSrc.contains("SketchSelectionActionPill"))
        assertTrue(editorSrc.contains("drawSketchSelectionOverlay"))

        val helpersSrc = File(root, "app/src/main/java/com/yellowdking/runnote/ui/editors/SketchRenderHelpers.kt").readText(Charsets.UTF_8)
        assertTrue(helpersSrc.contains("val radius: Double? = null"))
        assertTrue(helpersSrc.contains("val fontSize: Double? = null"))
        assertNotNull(helpersSrc)
    }
}
