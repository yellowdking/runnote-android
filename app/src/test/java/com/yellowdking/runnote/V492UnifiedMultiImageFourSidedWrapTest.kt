package com.yellowdking.runnote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.yellowdking.runnote.data.CONTINUOUS_WRAP_PRESERVE_MAX_WIDTH_PCT
import com.yellowdking.runnote.data.DEFAULT_CONTINUOUS_WRAP_AUTO_WIDTH_PCT
import com.yellowdking.runnote.data.MOBILE_WRAP_EDGE_MAGNET_DP
import com.yellowdking.runnote.data.parseNoteBodyBlocks
import com.yellowdking.runnote.data.resolveContinuousWrapEntryWidthPercent
import com.yellowdking.runnote.data.serializeNoteBodyBlocks
import com.yellowdking.runnote.ui.editors.EditableNoteSegment
import com.yellowdking.runnote.ui.editors.FOUR_SIDED_MIN_SIDE_COL_DP
import com.yellowdking.runnote.ui.editors.FOUR_SIDED_WRAP_GAP_X_DP
import com.yellowdking.runnote.ui.editors.FOUR_SIDED_WRAP_GAP_Y_DP
import com.yellowdking.runnote.ui.editors.TextEmbedItem
import com.yellowdking.runnote.ui.editors.UnifiedAnchoredImage
import com.yellowdking.runnote.ui.editors.WrapLineZone
import com.yellowdking.runnote.ui.editors.applyUnifiedTextEditToSliceSegments
import com.yellowdking.runnote.ui.editors.buildEditableSegments
import com.yellowdking.runnote.ui.editors.collectUnifiedPreviewStageSlice
import com.yellowdking.runnote.ui.editors.commitUnifiedStageDragDrop
import com.yellowdking.runnote.ui.editors.computeFourSidedExclusionBox
import com.yellowdking.runnote.ui.editors.computeFullWidthStandaloneExclusionBox
import com.yellowdking.runnote.ui.editors.computeMultiImageFourSidedTextLayout
import com.yellowdking.runnote.ui.editors.computeParagraphNaturalBottomsPxFromSolution
import com.yellowdking.runnote.ui.editors.computeUnifiedStageImageLayouts
import com.yellowdking.runnote.ui.editors.computeUnifiedStageLiveDrag
import com.yellowdking.runnote.ui.editors.extractUnifiedSliceState
import com.yellowdking.runnote.ui.editors.mapMovingCardLocalPointerSynchronouslyToStage
import com.yellowdking.runnote.ui.editors.rebuildSliceSegmentsFromUnifiedState
import com.yellowdking.runnote.ui.editors.segmentsToBlocks
import com.yellowdking.runnote.ui.editors.serializePreviewStageSliceToMarkdownLines
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V492UnifiedMultiImageFourSidedWrapTest {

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

    private fun buildSampleAdvances(text: String): FloatArray = FloatArray(text.length) { i ->
        val ch = text[i]
        when {
            ch == '\n' -> 0f
            ch.code < 128 -> 9f
            else -> 16f
        }
    }

    @Test
    fun phoneWidth320DpContinuous4SidedInteriorDragNeverCollapsesToBinaryLeftOrRight() {
        // Real Android phone container: 360dp screen - 20dp * 2 padding = 320dp!
        assertEquals(8f, FOUR_SIDED_WRAP_GAP_X_DP, 1e-4f)
        assertEquals(4f, FOUR_SIDED_WRAP_GAP_Y_DP, 1e-4f)
        assertEquals(28f, FOUR_SIDED_MIN_SIDE_COL_DP, 1e-4f)
        assertEquals(6f, MOBILE_WRAP_EDGE_MAGNET_DP, 1e-4f)
        assertEquals(40, DEFAULT_CONTINUOUS_WRAP_AUTO_WIDTH_PCT)
        assertEquals(58, CONTINUOUS_WRAP_PRESERVE_MAX_WIDTH_PCT)

        // Wide (>58%) standalone image auto-sizes to 40% when dragged into text wrap; 20%..58% preserved
        assertEquals(40, resolveContinuousWrapEntryWidthPercent(100, isCurrentlyWrapped = false))
        assertEquals(40, resolveContinuousWrapEntryWidthPercent(75, isCurrentlyWrapped = false))
        assertEquals(50, resolveContinuousWrapEntryWidthPercent(50, isCurrentlyWrapped = false))
        assertEquals(62, resolveContinuousWrapEntryWidthPercent(62, isCurrentlyWrapped = true))

        val phoneContainerW = 320f
        val lineH = 24f
        val img = UnifiedAnchoredImage(
            uid = 1L,
            assetId = "a".repeat(64),
            alt = "图片",
            widthPercent = 100,
            wrapMode = "none",
            anchorParagraphIndex = 0,
        )

        val paragraph = buildString {
            repeat(6) {
                append("润记安卓端在窄屏手机上同样支持像Word文档那样顺滑四周环绕排版，图片拖到中间时左右上下四面都有文字自然包裹。")
            }
        }
        val advances = buildSampleAdvances(paragraph)

        // Sweep across xPct = 0% (left), 15%, 25%, 30% (center), 42%, 60% (right) on a 320.dp phone container!
        val targetXPcts = listOf(0f, 15f, 25f, 30f, 42f, 60f)
        for (xPct in targetXPcts) {
            val desiredLeftDp = phoneContainerW * (xPct / 100f)
            val liveDrag = computeUnifiedStageLiveDrag(
                img = img,
                desiredLeftDp = desiredLeftDp,
                desiredTopDp = 48f,
                containerWidthDp = phoneContainerW,
                hasTextInStage = true,
                textBottomDp = 320f,
            )
            assertEquals("Auto-sized width must be 40% (128dp on 320dp phone)", 40, liveDrag.liveWidthPct)
            assertEquals(xPct, liveDrag.liveXPct, 1e-3f)
            assertEquals(48f, liveDrag.liveYDp, 1e-3f)

            val box = computeFourSidedExclusionBox(
                containerWidthPx = phoneContainerW,
                imgLeftPx = phoneContainerW * (liveDrag.liveXPct / 100f),
                imgTopPx = liveDrag.liveYDp,
                imgWidthPx = phoneContainerW * (liveDrag.liveWidthPct / 100f),
                imgHeightPx = 72f,
                gapXPx = FOUR_SIDED_WRAP_GAP_X_DP,
                gapYPx = FOUR_SIDED_WRAP_GAP_Y_DP,
                minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP,
            )
            val solution = computeMultiImageFourSidedTextLayout(
                text = paragraph,
                charAdvancesPx = advances,
                containerWidthPx = phoneContainerW,
                lineHeightPx = lineH,
                exclusions = listOf(box),
                minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP,
            )

            if (xPct in 12f..48f) {
                // Interior positions (15%, 25%, 30%, 42%) MUST produce true 4-sided wrap with BOTH LEFT & RIGHT runs on the same scanline!
                assertEquals("around", liveDrag.badgeKey)
                assertTrue("Expected hasLeftColumn=true at xPct=$xPct on 320dp phone", box.hasLeftColumn)
                assertTrue("Expected hasRightColumn=true at xPct=$xPct on 320dp phone", box.hasRightColumn)

                val zones = solution.runs.map { it.zone }.toSet()
                assertTrue("Expected TOP zone at xPct=$xPct, got $zones", WrapLineZone.TOP in zones)
                assertTrue("Expected LEFT zone at xPct=$xPct, got $zones", WrapLineZone.LEFT in zones)
                assertTrue("Expected RIGHT zone at xPct=$xPct, got $zones", WrapLineZone.RIGHT in zones)
                assertTrue("Expected BOTTOM zone at xPct=$xPct, got $zones", WrapLineZone.BOTTOM in zones)

                val dualSidedScanlines = solution.runs.groupBy { it.lineIndex }.values.count { lineRuns ->
                    lineRuns.any { it.zone == WrapLineZone.LEFT } && lineRuns.any { it.zone == WrapLineZone.RIGHT }
                }
                assertTrue(
                    "Expected >= 2 dual-sided LEFT+RIGHT scanlines at xPct=$xPct on 320dp phone, got $dualSidedScanlines",
                    dualSidedScanlines >= 2,
                )
            } else if (xPct == 0f) {
                assertEquals("left", liveDrag.badgeKey)
                assertFalse(box.hasLeftColumn)
                assertTrue(box.hasRightColumn)
            } else if (xPct == 60f) {
                assertEquals("right", liveDrag.badgeKey)
                assertTrue(box.hasLeftColumn)
                assertFalse(box.hasRightColumn)
            }

            // Zero text-run overlap with image box at every drag stop
            for (run in solution.runs) {
                val overlapsY = run.bottomPx > box.exTopPx + 0.5f && run.topPx < box.exBottomPx - 0.5f
                val overlapsX = run.xRightPx > box.exLeftPx + 0.5f && run.xLeftPx < box.exRightPx - 0.5f
                assertFalse("Text run overlapped image box at xPct=$xPct: run=$run, box=$box", overlapsY && overlapsX)
            }
        }
    }

    @Test
    fun multiImage2And3ImagesSimultaneous4SidedLayoutNonInterferenceAndMarkdownRoundtrip() {
        val aid1 = "1".repeat(64)
        val aid2 = "2".repeat(64)
        val aid3 = "3".repeat(64)
        val phoneW = 320f
        val lineH = 24f

        val paragraphs = listOf(
            "第一段：多图同屏排版测试，移动第二张图片时第一张图片保持绝对静止不会来回抢夺段落或跳动。",
            "第二段：每张图片都在同一个统一文档画布上拥有独立的二维坐标与四面文字环绕禁区。",
            "第三段：支持两张乃至三张图片同时在正文不同高度或同一行左右并排环绕，文字自动穿过中间空隙。",
            "第四段：只有手指松开时才将最终落点锚定回对应段落并一次性提交历史记录与Markdown序列化。",
        )
        val unifiedText = paragraphs.joinToString("\n")
        val advances = buildSampleAdvances(unifiedText)

        val initialImages = listOf(
            UnifiedAnchoredImage(
                uid = 101L,
                assetId = aid1,
                alt = "图一",
                widthPercent = 40,
                wrapMode = "left",
                wrapXPct = 18f,
                wrapYDp = 16,
                anchorParagraphIndex = 0,
            ),
            UnifiedAnchoredImage(
                uid = 102L,
                assetId = aid2,
                alt = "图二",
                widthPercent = 40,
                wrapMode = "right",
                wrapXPct = 46f,
                wrapYDp = 12,
                anchorParagraphIndex = 2,
            ),
            UnifiedAnchoredImage(
                uid = 103L,
                assetId = aid3,
                alt = "图三",
                widthPercent = 80,
                wrapMode = "none",
                anchorParagraphIndex = 3,
            ),
        )
        val heightsByUid = mapOf(101L to 68f, 102L to 68f, 103L to 84f)

        // 1. Resting 3-image layout + 4-sided multi-image text solver
        val baseParaBottoms = listOf(72f, 144f, 216f, 288f)
        val restingLayouts = computeUnifiedStageImageLayouts(
            paragraphs = paragraphs,
            images = initialImages,
            paragraphNaturalBottomsDp = baseParaBottoms,
            imageHeightsDpByUid = heightsByUid,
            containerWidthDp = phoneW,
            densityScale = 1f,
        )
        val img1Before = restingLayouts.first { it.uid == 101L }
        val img3Before = restingLayouts.first { it.uid == 103L }
        assertEquals(18f, img1Before.leftPct, 1e-4f)
        assertEquals(16f, img1Before.topDp, 1e-4f)

        // Snapshot frozen non-dragged positions when starting drag on Image 2 (uid=102L)
        val frozenTops = restingLayouts
            .filter { it.uid != 102L }
            .associate { it.uid to it.topDp }

        // 2. Continuously drag Image 2 across top -> middle -> bottom and left -> center -> right (18 trajectory frames!)
        val dragWaypoints = listOf(
            0f to 8f,
            48f to 20f,
            96f to 36f,
            140f to 64f,
            192f to 110f,
            88f to 156f,
            32f to 204f,
            96f to 96f,
        )
        var lastDragState = computeUnifiedStageLiveDrag(
            img = initialImages[1],
            desiredLeftDp = 96f,
            desiredTopDp = 96f,
            containerWidthDp = phoneW,
            hasTextInStage = true,
            textBottomDp = 340f,
        )

        for ((targetLeftDp, targetTopDp) in dragWaypoints) {
            val dragState = computeUnifiedStageLiveDrag(
                img = initialImages[1],
                desiredLeftDp = targetLeftDp,
                desiredTopDp = targetTopDp,
                containerWidthDp = phoneW,
                hasTextInStage = true,
                textBottomDp = 340f,
                maxOtherImagesBottomDp = img3Before.topDp + img3Before.heightDp,
            )
            lastDragState = dragState

            // Simulate paragraph heights fluctuating dynamically while text reflows around moving Image 2
            val perturbedParaBottoms = listOf(
                72f + (targetTopDp % 24f),
                168f + (targetLeftDp % 24f),
                240f,
                336f,
            )
            val liveLayouts = computeUnifiedStageImageLayouts(
                paragraphs = paragraphs,
                images = initialImages,
                paragraphNaturalBottomsDp = perturbedParaBottoms,
                imageHeightsDpByUid = heightsByUid,
                containerWidthDp = phoneW,
                densityScale = 1f,
                activeDrag = dragState,
                frozenNonDraggedTopsDp = frozenTops,
            )

            val img1During = liveLayouts.first { it.uid == 101L }
            val img3During = liveLayouts.first { it.uid == 103L }

            // ZERO movement (0.0f delta!) on Image 1 and Image 3 while Image 2 moves anywhere!
            assertEquals(0.0f, abs(img1During.leftPct - img1Before.leftPct), 1e-6f)
            assertEquals(0.0f, abs(img1During.topDp - img1Before.topDp), 1e-6f)
            assertEquals(0.0f, abs(img3During.leftPct - img3Before.leftPct), 1e-6f)
            assertEquals(0.0f, abs(img3During.topDp - img3Before.topDp), 1e-6f)

            // Multi-image 4-sided scanline solver wraps text around ALL 3 images simultaneously with 0 overlaps!
            val exclusions = liveLayouts.mapNotNull { it.exclusionBox }
            assertEquals(3, exclusions.size)
            val solution = computeMultiImageFourSidedTextLayout(
                text = unifiedText,
                charAdvancesPx = advances,
                containerWidthPx = phoneW,
                lineHeightPx = lineH,
                exclusions = exclusions,
                minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP,
            )
            for (run in solution.runs) {
                for (box in exclusions) {
                    val overlapsY = run.bottomPx > box.exTopPx + 0.5f && run.topPx < box.exBottomPx - 0.5f
                    val overlapsX = run.xRightPx > box.exLeftPx + 0.5f && run.xLeftPx < box.exRightPx - 0.5f
                    assertFalse(
                        "Multi-image run overlapped exclusion box at waypoint ($targetLeftDp, $targetTopDp): run=$run, box=$box",
                        overlapsY && overlapsX,
                    )
                }
            }
            val reconstructed = buildString {
                for (run in solution.runs) {
                    append(unifiedText.substring(run.startOffset, run.endOffset))
                    if (run.hasTrailingNewline) append('\n')
                }
            }
            assertEquals(unifiedText.replace(" ", ""), reconstructed.replace(" ", ""))
        }

        // 3. Test 2 side-by-side small wrapped images at the SAME Y producing 3 horizontal slots on one visual line!
        val leftSmallBox = computeFourSidedExclusionBox(
            containerWidthPx = 360f,
            imgLeftPx = 48f,
            imgTopPx = 24f,
            imgWidthPx = 72f,
            imgHeightPx = 48f,
            gapXPx = 8f,
            gapYPx = 4f,
            minSideColPx = 28f,
        )
        val rightSmallBox = computeFourSidedExclusionBox(
            containerWidthPx = 360f,
            imgLeftPx = 240f,
            imgTopPx = 24f,
            imgWidthPx = 72f,
            imgHeightPx = 48f,
            gapXPx = 8f,
            gapYPx = 4f,
            minSideColPx = 28f,
        )
        val tripleSlotSolution = computeMultiImageFourSidedTextLayout(
            text = unifiedText,
            charAdvancesPx = advances,
            containerWidthPx = 360f,
            lineHeightPx = 24f,
            exclusions = listOf(leftSmallBox, rightSmallBox),
            minSideColPx = 28f,
        )
        val maxRunsOnSingleScanline = tripleSlotSolution.runs.groupBy { it.lineIndex }.values.maxOf { it.size }
        assertEquals("Expected 3 text runs (left, center-between-images, right) on the same scanline", 3, maxRunsOnSingleScanline)

        // 4. Commit finger release of Image 2 and verify Image 1's post-drop position is STILL 100% unchanged (0.0f delta)
        //    and roundtrips cleanly to/from Markdown in both Edit and Preview stage codecs!
        val finalLiveLayouts = computeUnifiedStageImageLayouts(
            paragraphs = paragraphs,
            images = initialImages,
            paragraphNaturalBottomsDp = baseParaBottoms,
            imageHeightsDpByUid = heightsByUid,
            containerWidthDp = phoneW,
            densityScale = 1f,
            activeDrag = lastDragState,
            frozenNonDraggedTopsDp = frozenTops,
        ).associateBy { it.uid }

        val committedImages = commitUnifiedStageDragDrop(
            paragraphs = paragraphs,
            images = initialImages,
            finalDrag = lastDragState,
            paragraphNaturalBottomsDp = baseParaBottoms,
            currentLayoutsByUid = finalLiveLayouts,
        )
        val postDropLayouts = computeUnifiedStageImageLayouts(
            paragraphs = paragraphs,
            images = committedImages,
            paragraphNaturalBottomsDp = baseParaBottoms,
            imageHeightsDpByUid = heightsByUid,
            containerWidthDp = phoneW,
            densityScale = 1f,
        )
        val img1PostDrop = postDropLayouts.first { it.uid == 101L }
        val img2PostDrop = postDropLayouts.first { it.uid == 102L }
        assertEquals(0.0f, abs(img1PostDrop.leftPct - img1Before.leftPct), 1e-6f)
        assertEquals(0.0f, abs(img1PostDrop.topDp - img1Before.topDp), 1e-6f)
        assertEquals(30.0f, img2PostDrop.leftPct, 1e-3f)
        assertEquals(96f, img2PostDrop.topDp, 1e-3f)

        // Edit Mode <-> Markdown roundtrip
        val (rebuiltSegs, _) = rebuildSliceSegmentsFromUnifiedState(
            paragraphs = paragraphs,
            images = committedImages,
            unifiedSelection = TextRange(10),
        )
        val serializedMd = serializeNoteBodyBlocks(segmentsToBlocks(rebuiltSegs))
        assertTrue(serializedMd.contains("![图一|w=40,wrap=left,x=18,y=16](asset://$aid1)"))
        assertTrue(serializedMd.contains("![图二|w=40,wrap=left,x=30,y=24](asset://$aid2)"))
        assertTrue(serializedMd.contains("![图三|w=80](asset://$aid3)"))

        val reparsedSegs = buildEditableSegments(
            markdown = serializedMd,
            embeds = listOf(
                TextEmbedItem(aid1, "image/png", "image"),
                TextEmbedItem(aid2, "image/png", "image"),
                TextEmbedItem(aid3, "image/png", "image"),
            ),
        )
        val reExtracted = extractUnifiedSliceState(reparsedSegs)
        assertEquals(paragraphs, reExtracted.paragraphs)
        assertEquals(3, reExtracted.images.size)
        assertEquals(serializedMd, serializeNoteBodyBlocks(parseNoteBodyBlocks(serializedMd)))

        // Preview Mode unified stage slice collection & serialization roundtrip
        val previewLines = serializedMd.split('\n')
        val previewSlice = collectUnifiedPreviewStageSlice(previewLines, startIdx = 0, assetOccurrenceCounts = HashMap())
        assertNotNull(previewSlice)
        assertEquals(0..previewLines.lastIndex, previewSlice!!.lineRange)
        assertEquals(paragraphs, previewSlice.paragraphs)
        assertEquals(listOf("prev:$aid1#0", "prev:$aid2#0", "prev:$aid3#0"), previewSlice.images.map { it.selectionKey })
        val (reserializedPreviewLines, _) = serializePreviewStageSliceToMarkdownLines(
            paragraphs = previewSlice.paragraphs,
            committedImages = previewSlice.images.map { it.anchored },
        )
        assertEquals(previewLines, reserializedPreviewLines)

        // Verify typing Enter in unified stage shifts downstream image anchors without losing newlines
        val (afterEnterSegs, _) = applyUnifiedTextEditToSliceSegments(
            prevUnifiedText = unifiedText,
            prevSelection = TextRange(5),
            nextField = TextFieldValue(
                text = unifiedText.substring(0, 5) + "\n" + unifiedText.substring(5),
                selection = TextRange(6),
            ),
            currentImages = reExtracted.images,
            existingTextUids = reExtracted.existingTextUids,
        )
        val afterEnterExtracted = extractUnifiedSliceState(afterEnterSegs)
        assertEquals(paragraphs.size + 1, afterEnterExtracted.paragraphs.size)
        assertEquals(unifiedText.substring(0, 5) + "\n" + unifiedText.substring(5), afterEnterExtracted.unifiedText)
    }

    @Test
    fun zeroCoordinateFeedbackLoopAndStackedStandaloneNonOverlapAndVersion492Audit() {
        // 1. Prove synchronous live LayoutCoordinates mapping has 0.00px phase-lag across a moving card trajectory
        val grabOffsetInCard = Offset(52f, 34f)
        var liveCardOffsetInStage = Offset(20f, 40f)
        val fingerTrajectoryInStage = listOf(
            Offset(72f, 74f),
            Offset(96f, 88f),
            Offset(135f, 124f),
            Offset(168f, 170f),
            Offset(142f, 152f),
            Offset(110f, 95f),
        )
        for (trueFingerInStage in fingerTrajectoryInStage) {
            // Compose hit-testing computes local pointer relative to current live layout offset
            val localPointerInCard = trueFingerInStage - liveCardOffsetInStage
            val mappedFingerInStage = mapMovingCardLocalPointerSynchronouslyToStage(
                liveCardOffsetInStagePx = liveCardOffsetInStage,
                localPointerInCardPx = localPointerInCard,
            )
            assertEquals(trueFingerInStage.x, mappedFingerInStage.x, 1e-5f)
            assertEquals(trueFingerInStage.y, mappedFingerInStage.y, 1e-5f)
            // Card moves immediately on this frame's layout pass
            liveCardOffsetInStage = mappedFingerInStage - grabOffsetInCard
        }

        // 2. Two consecutive standalone images at the same anchor stack cleanly without overlapping and push text below both
        val aidA = "a".repeat(64)
        val aidB = "b".repeat(64)
        val stackedImages = listOf(
            UnifiedAnchoredImage(1L, aidA, "图A", widthPercent = 100, wrapMode = "none", anchorParagraphIndex = 1),
            UnifiedAnchoredImage(2L, aidB, "图B", widthPercent = 100, wrapMode = "none", anchorParagraphIndex = 1),
        )
        val paras = listOf("顶部导语段落", "双图下方正文段落")
        val stackedLayouts = computeUnifiedStageImageLayouts(
            paragraphs = paras,
            images = stackedImages,
            paragraphNaturalBottomsDp = listOf(24f, 48f),
            imageHeightsDpByUid = mapOf(1L to 100f, 2L to 90f),
            containerWidthDp = 320f,
            densityScale = 1f,
        )
        val layA = stackedLayouts[0]
        val layB = stackedLayouts[1]
        assertTrue(
            "Consecutive standalone images must stack without overlapping: layA=$layA, layB=$layB",
            layB.topDp >= layA.topDp + layA.heightDp + FOUR_SIDED_WRAP_GAP_Y_DP - 0.1f,
        )
        val fullText = paras.joinToString("\n")
        val stackedSolution = computeMultiImageFourSidedTextLayout(
            text = fullText,
            charAdvancesPx = buildSampleAdvances(fullText),
            containerWidthPx = 320f,
            lineHeightPx = 24f,
            exclusions = listOf(
                computeFullWidthStandaloneExclusionBox(320f, layA.topDp, layA.heightDp, 4f),
                computeFullWidthStandaloneExclusionBox(320f, layB.topDp, layB.heightDp, 4f),
            ),
            minSideColPx = 28f,
        )
        val natBottoms = computeParagraphNaturalBottomsPxFromSolution(fullText, 24f, stackedSolution)
        assertEquals(24f, natBottoms[0], 1e-3f)
        assertTrue(
            "Second paragraph must jump cleanly below BOTH stacked standalone images: ${natBottoms[1]}",
            natBottoms[1] >= layB.topDp + layB.heightDp + 24f,
        )

        // 3. Source & Version 4.9.3 (versionCode = 52) contract audit
        val root = resolveProjectRoot()
        assertEquals("4.9.11", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 52"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.11""""))

        val engineSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/FourSidedWrapLayoutEngine.kt",
        ).readText(Charsets.UTF_8)
        val imgSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextImageLayoutSupport.kt",
        ).readText(Charsets.UTF_8)
        val editorSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/TextNoteEditor.kt",
        ).readText(Charsets.UTF_8)
        val previewSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextPreviewInkSupport.kt",
        ).readText(Charsets.UTF_8)

        val unifiedStageSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/UnifiedImageDocumentStage.kt",
        ).readText(Charsets.UTF_8)

        assertTrue(engineSrc.contains("computeMultiImageFourSidedTextLayout"))
        assertTrue(engineSrc.contains("FOUR_SIDED_WRAP_GAP_X_DP: Float = 8f"))
        assertTrue(engineSrc.contains("FOUR_SIDED_MIN_SIDE_COL_DP: Float = 28f"))
        assertTrue(imgSupportSrc.contains("class CoordsHolder"))
        assertTrue(imgSupportSrc.contains("LocalUnifiedImageStageCoords"))
        assertTrue(unifiedStageSrc.contains("UnifiedNoteTextAndImagesStage"))
        assertFalse("Moving-card mutableStateOf cardOriginInRoot feedback loop must be eliminated", imgSupportSrc.contains("var cardOriginInRoot by remember"))
        assertTrue(editorSrc.contains("UnifiedNoteTextAndImagesStage"))
        assertTrue(editorSrc.contains("onCommitPreviewMarkdown"))
        assertTrue(previewSrc.contains("UnifiedPreviewTextAndImagesStage"))
    }
}
