package com.yellowdking.runnote

import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import com.yellowdking.runnote.data.ImageAltMeta
import com.yellowdking.runnote.data.MobileWrapBoundaryAction
import com.yellowdking.runnote.data.NoteBodyBlock
import com.yellowdking.runnote.data.computeContinuousMobileWrapPlacement
import com.yellowdking.runnote.data.formatImageAltMeta
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseImageAltMeta
import com.yellowdking.runnote.data.parseImageAltMetaFull
import com.yellowdking.runnote.data.parseNoteBodyBlocks
import com.yellowdking.runnote.data.serializeNoteBodyBlocks
import com.yellowdking.runnote.data.stripHtml
import com.yellowdking.runnote.ui.editors.EditableNoteSegment
import com.yellowdking.runnote.ui.editors.TextEmbedItem
import com.yellowdking.runnote.ui.editors.WrapLineZone
import com.yellowdking.runnote.ui.editors.applyContinuousMobileWrapPlacementToSegments
import com.yellowdking.runnote.ui.editors.buildEditableSegments
import com.yellowdking.runnote.ui.editors.computeFourSidedExclusionBox
import com.yellowdking.runnote.ui.editors.computeFourSidedTextLayout
import com.yellowdking.runnote.ui.editors.imageWrapModeBadgeLabel
import com.yellowdking.runnote.ui.editors.mapOriginalCursorOffsetToVisualPoint
import com.yellowdking.runnote.ui.editors.segmentsToBlocks
import com.yellowdking.runnote.ui.editors.verifyMonotonicCursorOffsetMapping
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V491WordFourSidedImageWrapTest {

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
    fun markdownAndHtml2DWrapCoordsRoundtripBackwardCompatAndStrutStripping() {
        val aid = "a".repeat(64)

        // 1. 100% byte-for-byte backward compatibility for classic flush-left, flush-right, and none
        assertEquals(Triple("图片", 45, "left"), parseImageAltMeta("图片|w=45,wrap=left"))
        assertEquals("图片|w=45,wrap=left", formatImageAltMeta("图片", 45, "left"))
        assertEquals("图片|w=45,wrap=left", formatImageAltMeta("图片", 45, "left", 0f, 0))
        assertEquals("图片|w=45,wrap=left", formatImageAltMeta("图片", 45, "left", 0.4f, 0))
        assertEquals("图片|w=45,wrap=right", formatImageAltMeta("图片", 45, "right", 55f, 0))
        assertEquals("图片|w=45,wrap=right", formatImageAltMeta("图片", 45, "right", 54.6f, 0))
        assertEquals("图片", formatImageAltMeta("图片", 100, "none", 27.5f, 92))
        assertEquals("图片|w=60", formatImageAltMeta("图片", 60, "none", 20f, 40))

        // 2. Continuous 2D interior & vertical offset coordinates parse & format cleanly
        val parsed = parseImageAltMetaFull("示意图|w=40,wrap=left,x=28.5,y=92")
        assertEquals(
            ImageAltMeta(
                alt = "示意图",
                widthPercent = 40,
                wrapMode = "left",
                wrapXPct = 28.5f,
                wrapYDp = 92,
            ),
            parsed,
        )
        assertEquals(
            "示意图|w=40,wrap=left,x=28.5,y=92",
            formatImageAltMeta("示意图", 40, "left", 28.5f, 92),
        )
        assertEquals(
            "示意图|w=40,wrap=left,x=0,y=64",
            formatImageAltMeta("示意图", 40, "left", 0f, 64),
        )

        // 3. Markdown <-> NoteBodyBlock <-> EditableNoteSegment <-> HTML roundtrip
        val mdIn = "第一段导语\n![示意图|w=40,wrap=left,x=28.5,y=92](asset://$aid)\n正文围绕图片四周自然排布"
        val blocks = parseNoteBodyBlocks(mdIn)
        val imgBlock = blocks.filterIsInstance<NoteBodyBlock.Image>().single()
        assertEquals(40, imgBlock.widthPercent)
        assertEquals("left", imgBlock.wrapMode)
        assertEquals(28.5f, imgBlock.wrapXPct!!, 1e-4f)
        assertEquals(92, imgBlock.wrapYDp)
        assertEquals(mdIn, serializeNoteBodyBlocks(blocks))

        val editSegs = buildEditableSegments(mdIn, listOf(TextEmbedItem(aid, "image/png", "image")))
        val imgSeg = editSegs.filterIsInstance<EditableNoteSegment.Image>().single()
        assertEquals(28.5f, imgSeg.wrapXPct!!, 1e-4f)
        assertEquals(92, imgSeg.wrapYDp)
        assertEquals(mdIn, serializeNoteBodyBlocks(segmentsToBlocks(editSegs)))

        val html = markdownToHtml(mdIn)
        assertTrue(html.contains("""data-width="40""""))
        assertTrue(html.contains("""data-wrap="left""""))
        assertTrue(html.contains("""data-x="28.5""""))
        assertTrue(html.contains("""data-y="92""""))

        // 4. Desktop synced HTML with figure.text-image-wrap, data-wrap="around", and transient .rn-wrap-strut spans
        val desktopSyncedHtml = """
            <p>第一段导语</p>
            <figure class="text-image-wrap is-free-wrap" contenteditable="false" data-asset-id="$aid" data-width="40" data-wrap="left" data-x="28.5" data-y="92">
              <img data-asset-id="$aid" alt="示意图" />
            </figure>
            <p>正文<span class="rn-wrap-strut" contenteditable="false" style="width:240px"></span>围绕图片<span class="rn-wrap-strut" style="width:240px"> </span>四周自然排布</p>
        """.trimIndent()
        val mdFromDesktop = htmlToMarkdown(desktopSyncedHtml)
        assertTrue("Expected x=28.5,y=92 preserved, got: $mdFromDesktop", mdFromDesktop.contains("![image|w=40,wrap=left,x=28.5,y=92](asset://$aid)"))
        assertTrue("Expected zero strut corruption in paragraph text, got: $mdFromDesktop", mdFromDesktop.contains("正文围绕图片四周自然排布"))
        assertFalse(mdFromDesktop.contains("rn-wrap-strut"))

        val plainFromDesktop = stripHtml(desktopSyncedHtml)
        assertTrue("stripHtml must strip rn-wrap-strut without injecting mid-word spaces: $plainFromDesktop", plainFromDesktop.contains("正文围绕图片四周自然排布"))

        val aroundHtml = """<figure class="text-image-wrap" data-asset-id="$aid" data-width="40" data-wrap="around"><img data-asset-id="$aid" alt="图" /></figure><p>环绕内容</p>"""
        val mdFromAround = htmlToMarkdown(aroundHtml)
        assertTrue("data-wrap=around must normalize to centered wrap=left,x=30: $mdFromAround", mdFromAround.contains("![image|w=40,wrap=left,x=30](asset://$aid)"))
    }

    @Test
    fun continuous2DPlacementZeroCenterDeadZoneEdgeMagnetismAndTopBottomExit() {
        val containerW = 360f
        val textHeight = 240f

        // 1. Entering wrap from standalone 100% width right in the DEAD CENTER (50% X) auto-shrinks to 40% and wraps!
        val enterCenter = computeContinuousMobileWrapPlacement(
            desiredLeftDp = 108f, // 108 / 360 = 30.0%, center = 30.0% + 20.0% = 50.0%
            desiredTopDp = 36f,
            containerWidthDp = containerW,
            currentWidthPercent = 100,
            currentWrapMode = "none",
            hasPairedText = false,
            pairedTextHeightDp = textHeight,
            hasPrevText = true,
            hasNextText = true,
        )
        assertEquals(40, enterCenter.widthPercent)
        assertEquals("left", enterCenter.wrapMode)
        assertEquals(30.0f, enterCenter.wrapXPct!!, 1e-3f)
        assertEquals(36, enterCenter.wrapYDp)
        assertEquals("around", enterCenter.badgeKey)
        assertEquals("四周环绕", enterCenter.badgeLabel)
        assertEquals(MobileWrapBoundaryAction.ENTER_FROM_BELOW_TEXT, enterCenter.boundaryAction)

        // Preserves existing user width when already <= 58%
        val preserveWidth50 = computeContinuousMobileWrapPlacement(
            desiredLeftDp = 90f,
            desiredTopDp = 20f,
            containerWidthDp = containerW,
            currentWidthPercent = 50,
            currentWrapMode = "none",
            hasPairedText = false,
            pairedTextHeightDp = textHeight,
            hasNextText = true,
        )
        assertEquals(50, preserveWidth50.widthPercent)
        assertEquals(25.0f, preserveWidth50.wrapXPct!!, 1e-3f)
        assertEquals("四周环绕", preserveWidth50.badgeLabel)

        // 2. Sweep horizontally across the entire container (left, magnet-left, mid-left, dead-center, mid-right, magnet-right, right)
        //    proving ZERO snap to "none" anywhere in [0 .. 100 - widthPct]!
        val sweepLeftDps = listOf(0f, 5f, 45f, 99f, 144f, 193f, 198f)
        val sweepResults = sweepLeftDps.map { leftDp ->
            computeContinuousMobileWrapPlacement(
                desiredLeftDp = leftDp,
                desiredTopDp = 88f,
                containerWidthDp = containerW,
                currentWidthPercent = 45, // cardWidth = 162dp, maxLeftDp = 198dp
                currentWrapMode = "left",
                hasPairedText = true,
                pairedTextHeightDp = textHeight,
            )
        }
        for (p in sweepResults) {
            assertTrue("Must NEVER snap to 'none' inside text, got $p", p.wrapMode == "left" || p.wrapMode == "right")
            assertEquals(88, p.wrapYDp)
            assertEquals(MobileWrapBoundaryAction.STAY, p.boundaryAction)
        }
        // Soft 6.dp edge magnetism at left (0dp, 5dp -> 0%) and right (193dp, 198dp -> 55%)
        assertEquals(0f, sweepResults[0].wrapXPct!!, 1e-3f)
        assertEquals("左环绕", sweepResults[0].badgeLabel)
        assertEquals(0f, sweepResults[1].wrapXPct!!, 1e-3f)
        assertEquals("左环绕", sweepResults[1].badgeLabel)

        // Interior continuous 1:1 tracking (45dp -> 12.5%, 99dp -> 27.5% dead center, 144dp -> 40.0%)
        assertEquals(12.5f, sweepResults[2].wrapXPct!!, 1e-3f)
        assertEquals("四周环绕", sweepResults[2].badgeLabel)
        assertEquals(27.5f, sweepResults[3].wrapXPct!!, 1e-3f)
        assertEquals("四周环绕", sweepResults[3].badgeLabel)
        assertEquals(40.0f, sweepResults[4].wrapXPct!!, 1e-3f)
        assertEquals("四周环绕", sweepResults[4].badgeLabel)

        assertEquals(55f, sweepResults[5].wrapXPct!!, 1e-3f)
        assertEquals("右环绕", sweepResults[5].badgeLabel)
        assertEquals(55f, sweepResults[6].wrapXPct!!, 1e-3f)
        assertEquals("右环绕", sweepResults[6].badgeLabel)

        // 3. Smooth continuous vertical yDp tracking across lines inside paired paragraph
        val ySweep = listOf(-10f, 0f, 24f, 72f, 145f, 228f).map { topDp ->
            computeContinuousMobileWrapPlacement(
                desiredLeftDp = 99f,
                desiredTopDp = topDp,
                containerWidthDp = containerW,
                currentWidthPercent = 45,
                currentWrapMode = "left",
                hasPairedText = true,
                pairedTextHeightDp = textHeight,
                canMoveUpSegment = false,
                canMoveDownSegment = false,
            )
        }
        assertEquals(listOf(0, 0, 24, 72, 145, 228), ySweep.map { it.wrapYDp })
        assertTrue(ySweep.all { it.wrapMode != "none" && it.boundaryAction == MobileWrapBoundaryAction.STAY })

        // 4. Top exit (y < -18.dp) and Bottom exit (y > textHeight + 18.dp) + Segment transitions
        val exitTop = computeContinuousMobileWrapPlacement(
            desiredLeftDp = 99f,
            desiredTopDp = -22f,
            containerWidthDp = containerW,
            currentWidthPercent = 45,
            currentWrapMode = "left",
            hasPairedText = true,
            pairedTextHeightDp = textHeight,
            canMoveUpSegment = false,
        )
        assertEquals("none", exitTop.wrapMode)
        assertNull(exitTop.wrapXPct)
        assertNull(exitTop.wrapYDp)
        assertEquals("上下包裹", exitTop.badgeLabel)
        assertEquals(MobileWrapBoundaryAction.EXIT_TO_STANDALONE_TOP, exitTop.boundaryAction)

        val moveUpSeg = computeContinuousMobileWrapPlacement(
            desiredLeftDp = 99f,
            desiredTopDp = -22f,
            containerWidthDp = containerW,
            currentWidthPercent = 45,
            currentWrapMode = "left",
            hasPairedText = true,
            pairedTextHeightDp = textHeight,
            canMoveUpSegment = true,
        )
        assertEquals(MobileWrapBoundaryAction.MOVE_UP_SEGMENT, moveUpSeg.boundaryAction)
        assertEquals("四周环绕", moveUpSeg.badgeLabel)

        val exitBottom = computeContinuousMobileWrapPlacement(
            desiredLeftDp = 99f,
            desiredTopDp = textHeight + 24f,
            containerWidthDp = containerW,
            currentWidthPercent = 45,
            currentWrapMode = "left",
            hasPairedText = true,
            pairedTextHeightDp = textHeight,
            canMoveDownSegment = false,
        )
        assertEquals("none", exitBottom.wrapMode)
        assertEquals("上下包裹", exitBottom.badgeLabel)
        assertEquals(MobileWrapBoundaryAction.EXIT_TO_STANDALONE_BOTTOM, exitBottom.boundaryAction)

        // Verify bottom exit segment mutation places standalone image cleanly BELOW the paragraph while keeping UID
        val aid = "b".repeat(64)
        val segsBeforeBottomExit: List<EditableNoteSegment> = listOf(
            EditableNoteSegment.Text(1L, TextFieldValue("")),
            EditableNoteSegment.Image(99L, aid, "图片", widthPercent = 45, wrapMode = "left", wrapXPct = 27.5f, wrapYDp = 160),
            EditableNoteSegment.Text(2L, TextFieldValue("第一段正文\n第二段正文")),
        )
        val segsAfterBottomExit = applyContinuousMobileWrapPlacementToSegments(
            segments = segsBeforeBottomExit,
            segIndex = 1,
            placement = exitBottom,
        )
        assertNotNull(segsAfterBottomExit)
        assertEquals("第一段正文\n第二段正文", (segsAfterBottomExit!![0] as EditableNoteSegment.Text).field.text)
        val exitedImg = segsAfterBottomExit[1] as EditableNoteSegment.Image
        assertEquals(99L, exitedImg.uid)
        assertEquals("none", exitedImg.wrapMode)
        assertNull(exitedImg.wrapXPct)
        assertNull(exitedImg.wrapYDp)
        assertEquals("", (segsAfterBottomExit[2] as EditableNoteSegment.Text).field.text)
    }

    @Test
    fun fourSidedLineLayoutTopLeftRightBottomZeroOverlapAndCharacterOffsetPreservation() {
        // Container: 360px wide, lineHeight = 24px
        // Centered image: width = 120px, left = 120px (120..240), top = 52px, height = 64px (52..116)
        // With 12px horizontal gap and 4px vertical gap:
        // exLeft = 108px (>= 48px -> active!), exRight = 252px (360 - 252 = 108px >= 48px -> active!)
        // exTop = 48px (lines 0..24 and 24..48 are TOP!), exBottom = 120px (lines >= 120 are BOTTOM!)
        val containerW = 360f
        val lineH = 24f
        val exclusion = computeFourSidedExclusionBox(
            containerWidthPx = containerW,
            imgLeftPx = 120f,
            imgTopPx = 52f,
            imgWidthPx = 120f,
            imgHeightPx = 64f,
            gapXPx = 12f,
            gapYPx = 4f,
            minSideColPx = 48f,
        )
        assertTrue(exclusion.hasLeftColumn)
        assertTrue(exclusion.hasRightColumn)
        assertEquals(108f, exclusion.exLeftPx, 1e-3f)
        assertEquals(252f, exclusion.exRightPx, 1e-3f)
        assertEquals(48f, exclusion.exTopPx, 1e-3f)
        assertEquals(120f, exclusion.exBottomPx, 1e-3f)

        val paragraph = buildString {
            append("润记支持像Word文档那样把图片顺滑拖进文字中间，")
            append("上方段落保持整行满宽排版，左右两侧同时环绕图片，")
            append("支持 mixed English words wrap smoothly around all four sides，")
            append("当文字越过图片底部边界之后立即恢复整行满宽继续自然排布，不会丢失任何字符或光标位置。")
        }
        val advances = FloatArray(paragraph.length) { i ->
            val ch = paragraph[i]
            when {
                ch == '\n' -> 0f
                ch.code < 128 -> 9f
                else -> 16f
            }
        }

        val solution = computeFourSidedTextLayout(
            text = paragraph,
            charAdvancesPx = advances,
            containerWidthPx = containerW,
            lineHeightPx = lineH,
            exclusion = exclusion,
        )

        // 1. All 4 zones (TOP, LEFT, RIGHT, BOTTOM) must be populated!
        val zonesPresent = solution.runs.map { it.zone }.toSet()
        assertTrue("Expected TOP lines above image, got $zonesPresent", WrapLineZone.TOP in zonesPresent)
        assertTrue("Expected LEFT lines beside image, got $zonesPresent", WrapLineZone.LEFT in zonesPresent)
        assertTrue("Expected RIGHT lines beside image, got $zonesPresent", WrapLineZone.RIGHT in zonesPresent)
        assertTrue("Expected BOTTOM lines below image, got $zonesPresent", WrapLineZone.BOTTOM in zonesPresent)

        // Verify scanlines overlapping [48..120] have BOTH LEFT and RIGHT runs on the same visual line!
        val runsByLine = solution.runs.groupBy { it.lineIndex }
        val dualSidedLines = runsByLine.values.count { lineRuns ->
            lineRuns.any { it.zone == WrapLineZone.LEFT } && lineRuns.any { it.zone == WrapLineZone.RIGHT }
        }
        assertTrue("Expected >= 2 scanlines flanking both left & right of centered image, got $dualSidedLines", dualSidedLines >= 2)

        // 2. Zero geometric overlap between ANY placed text run and the image exclusion box!
        for (run in solution.runs) {
            val overlapsY = run.bottomPx > exclusion.exTopPx + 0.5f && run.topPx < exclusion.exBottomPx - 0.5f
            val overlapsX = run.xRightPx > exclusion.exLeftPx + 0.5f && run.xLeftPx < exclusion.exRightPx - 0.5f
            assertFalse(
                "Text run must NEVER overlap image exclusion box: run=$run, exclusion=$exclusion",
                overlapsY && overlapsX,
            )
            // No closing punctuation orphaned at start of any wrapped run
            if (run.endOffset > run.startOffset) {
                val firstChar = paragraph[run.startOffset]
                assertFalse("Closing punctuation '$firstChar' must not start run $run", firstChar == '，' || firstChar == '。')
            }
        }

        // 3. 100% character preservation & monotonic cursor offset mapping across 0..paragraph.length
        val reconstructed = buildString {
            for (run in solution.runs) {
                append(paragraph.substring(run.startOffset, run.endOffset))
                if (run.hasTrailingNewline) append('\n')
            }
        }
        assertEquals(
            paragraph.replace(" ", ""),
            reconstructed.replace(" ", ""),
        )
        assertTrue(verifyMonotonicCursorOffsetMapping(OffsetMapping.Identity, paragraph.length))
        for (offset in 0..paragraph.length) {
            val (cx, cy) = mapOriginalCursorOffsetToVisualPoint(paragraph, advances, solution, offset)
            assertTrue("Cursor X ($cx) at offset $offset out of bounds", cx in 0f..(containerW + 0.5f))
            assertTrue("Cursor Y ($cy) at offset $offset out of bounds", cy in 0f..(solution.totalTextBottomPx + 0.5f))
        }

        // 4. Narrow side column (< 48.dp) collapses cleanly so characters aren't squeezed 1-char-wide
        val nearLeftExclusion = computeFourSidedExclusionBox(
            containerWidthPx = containerW,
            imgLeftPx = 28f, // 28 - 12 = 16px < 48px -> collapses left column to 0!
            imgTopPx = 0f,
            imgWidthPx = 140f,
            imgHeightPx = 80f,
            gapXPx = 12f,
            gapYPx = 4f,
            minSideColPx = 48f,
        )
        assertFalse(nearLeftExclusion.hasLeftColumn)
        assertEquals(0f, nearLeftExclusion.exLeftPx, 1e-3f)
        assertTrue(nearLeftExclusion.hasRightColumn)
    }

    @Test
    fun v491MinimalistBadgesAndVersion491Audit() {
        assertEquals("左环绕", imageWrapModeBadgeLabel("left"))
        assertEquals("四周环绕", imageWrapModeBadgeLabel("around"))
        assertEquals("右环绕", imageWrapModeBadgeLabel("right"))
        assertEquals("上下包裹", imageWrapModeBadgeLabel("none"))

        val root = resolveProjectRoot()
        assertEquals("4.9.10", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 51"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.10""""))

        val imgSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextImageLayoutSupport.kt",
        ).readText(Charsets.UTF_8)
        assertTrue(imgSupportSrc.contains("四周环绕"))
        assertTrue(imgSupportSrc.contains("BoxWithConstraints"))
        assertTrue(imgSupportSrc.contains("FourSidedWrappedTextEditor"))
        assertTrue(imgSupportSrc.contains("computeContinuousMobileWrapPlacement"))
    }
}
