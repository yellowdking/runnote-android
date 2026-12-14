package com.yellowdking.runnote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.editors.SketchElementKind
import com.yellowdking.runnote.ui.editors.SketchHandle
import com.yellowdking.runnote.ui.editors.SketchSelection
import com.yellowdking.runnote.ui.editors.SketchShapeItem
import com.yellowdking.runnote.ui.editors.hitTestElementsInMarquee
import com.yellowdking.runnote.ui.editors.hitTestHandle
import com.yellowdking.runnote.ui.editors.hitTestTopElement
import com.yellowdking.runnote.ui.editors.isClosedStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V4911SketchDragMoveAndMarqueeTest {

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
    fun innerBodyCoreProtectsSmallRectAndTextFromAccidentalCornerResize() {
        val smallRect = SketchShapeItem(
            id = "sh_small_box",
            type = "rect",
            kind = "rect",
            x = 100.0,
            y = 100.0,
            w = 60.0,
            h = 40.0,
        )
        // Center / inner body tap within 24f handleTol must return null so drag moves instead of resizing
        assertNull(hitTestHandle(smallRect, Offset(120f, 118f), 24f))
        assertNull(hitTestHandle(smallRect, Offset(130f, 120f), 24f))
        // Pulling near the outer NW corner must still return NW handle for resizing
        assertEquals(SketchHandle.NW, hitTestHandle(smallRect, Offset(96f, 96f), 24f))

        val smallText = SketchShapeItem(
            id = "sh_small_txt",
            type = "text",
            kind = "text",
            x = 200.0,
            y = 200.0,
            w = 60.0,
            h = 28.0,
            text = "润记",
        )
        assertNull(hitTestHandle(smallText, Offset(230f, 214f), 24f))
        assertEquals(SketchHandle.SE, hitTestHandle(smallText, Offset(266f, 232f), 24f))
    }

    @Test
    fun closedHandDrawnStrokeCanBeSelectedFromInterior() {
        val closedLoop = SketchStroke(
            id = "st_loop",
            tool = "pen",
            points = listOf(
                listOf(100.0, 100.0),
                listOf(220.0, 100.0),
                listOf(220.0, 220.0),
                listOf(100.0, 220.0),
                listOf(103.0, 104.0),
            ),
        )
        assertTrue(isClosedStroke(closedLoop))
        val hit = hitTestTopElement(listOf(closedLoop), emptyList(), Offset(160f, 160f), 1.0f)
        assertEquals(SketchSelection(SketchElementKind.STROKE, "st_loop"), hit)

        val openLine = SketchStroke(
            id = "st_open",
            tool = "pen",
            points = listOf(listOf(0.0, 0.0), listOf(100.0, 0.0), listOf(100.0, 100.0), listOf(0.0, 100.0)),
        )
        assertFalse(isClosedStroke(openLine))
    }

    @Test
    fun marqueeSelectsFourHandDrawnStrokesTogether() {
        val edges = listOf(
            SketchStroke(id = "s1", points = listOf(listOf(100.0, 100.0), listOf(200.0, 100.0))),
            SketchStroke(id = "s2", points = listOf(listOf(200.0, 100.0), listOf(200.0, 180.0))),
            SketchStroke(id = "s3", points = listOf(listOf(200.0, 180.0), listOf(100.0, 180.0))),
            SketchStroke(id = "s4", points = listOf(listOf(100.0, 180.0), listOf(100.0, 100.0))),
        )
        val outside = SketchStroke(id = "s_out", points = listOf(listOf(400.0, 400.0), listOf(450.0, 450.0)))
        val selected = hitTestElementsInMarquee(
            Rect(90f, 90f, 210f, 190f),
            edges + outside,
            emptyList(),
        )
        assertEquals(4, selected.size)
        assertFalse(selected.any { it.id == "s_out" })
    }

    @Test
    fun version4911AndContractsHold() {
        val root = resolveRepoRoot()
        assertEquals("4.9.11", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))

        val editorSrc = File(root, "app/src/main/java/com/yellowdking/runnote/ui/editors/SketchCanvasEditor.kt").readText(Charsets.UTF_8)
        assertTrue(editorSrc.contains("selectedItems"))
        assertTrue(editorSrc.contains("dragMoveDelta"))
        assertTrue(editorSrc.contains("drawSketchMarqueeOverlay"))
        assertTrue(editorSrc.contains("toolRowScrollState.animateScrollTo(0)"))
    }
}
