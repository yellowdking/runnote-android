package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.MOBILE_WRAP_EDGE_MAGNET_DP
import com.yellowdking.runnote.data.MOBILE_WRAP_EXIT_THRESHOLD_DP
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.effectiveImageWrapLeftPct
import com.yellowdking.runnote.data.resolveContinuousWrapEntryWidthPercent
import com.yellowdking.runnote.data.resolveImageDragWrapModeWithHysteresis
import com.yellowdking.runnote.data.resolveImageWrapBadgeKey
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---- Unified Multi-Image Document Stage Engine (Desktop v4.9.3 Architecture on Android) ----

internal data class UnifiedAnchoredImage(
    val uid: Long,
    val assetId: String,
    val alt: String = "图片",
    val widthPercent: Int = 100,
    val wrapMode: String = "none",
    val wrapXPct: Float? = null,
    val wrapYDp: Int? = null,
    val anchorParagraphIndex: Int = 0,
)

internal data class UnifiedSliceExtraction(
    val paragraphs: List<String>,
    val unifiedText: String,
    val unifiedSelection: TextRange,
    val unifiedComposition: TextRange?,
    val images: List<UnifiedAnchoredImage>,
    val existingTextUids: List<Long>,
)

internal data class UnifiedStageActiveDrag(
    val uid: Long,
    val liveWrapMode: String,
    val liveWidthPct: Int,
    val liveXPct: Float,
    val liveYDp: Float,
    val badgeKey: String,
)

internal data class UnifiedStageImageLayout(
    val uid: Long,
    val assetId: String,
    val alt: String,
    val wrapMode: String,
    val widthPercentFloat: Float,
    val leftPct: Float,
    val topDp: Float,
    val heightDp: Float,
    val exclusionBox: FourSidedExclusionBox?,
)

internal fun extractUnifiedSliceState(
    sliceSegments: List<EditableNoteSegment>,
    focusedSegUid: Long = -1L,
): UnifiedSliceExtraction {
    val paragraphs = ArrayList<String>()
    val images = ArrayList<UnifiedAnchoredImage>()
    val existingTextUids = ArrayList<Long>()
    var currentCharLen = 0
    var resolvedSelection: TextRange? = null
    var resolvedComposition: TextRange? = null

    for (seg in sliceSegments) {
        when (seg) {
            is EditableNoteSegment.Text -> {
                existingTextUids.add(seg.uid)
                val raw = seg.field.text
                if (raw.isNotEmpty()) {
                    val startChar = if (paragraphs.isEmpty()) 0 else currentCharLen + 1
                    val parts = raw.split('\n')
                    paragraphs.addAll(parts)
                    currentCharLen = startChar + raw.length
                    if (seg.uid == focusedSegUid) {
                        val sStart = (startChar + seg.field.selection.start.coerceIn(0, raw.length)).coerceAtLeast(0)
                        val sEnd = (startChar + seg.field.selection.end.coerceIn(0, raw.length)).coerceAtLeast(0)
                        resolvedSelection = TextRange(sStart, sEnd)
                        resolvedComposition = seg.field.composition?.let { comp ->
                            TextRange(
                                (startChar + comp.start.coerceIn(0, raw.length)).coerceAtLeast(0),
                                (startChar + comp.end.coerceIn(0, raw.length)).coerceAtLeast(0),
                            )
                        }
                    }
                } else if (seg.uid == focusedSegUid && resolvedSelection == null) {
                    val boundary = if (paragraphs.isEmpty()) 0 else currentCharLen
                    resolvedSelection = TextRange(boundary, boundary)
                }
            }
            is EditableNoteSegment.Image -> {
                images.add(
                    UnifiedAnchoredImage(
                        uid = seg.uid,
                        assetId = seg.assetId,
                        alt = seg.alt,
                        widthPercent = seg.widthPercent,
                        wrapMode = seg.wrapMode,
                        wrapXPct = seg.wrapXPct,
                        wrapYDp = seg.wrapYDp,
                        anchorParagraphIndex = paragraphs.size,
                    )
                )
            }
            else -> Unit
        }
    }

    val unifiedText = paragraphs.joinToString("\n")
    val finalSelection = resolvedSelection?.let {
        TextRange(it.start.coerceIn(0, unifiedText.length), it.end.coerceIn(0, unifiedText.length))
    } ?: TextRange(unifiedText.length)
    val finalComposition = resolvedComposition?.let {
        val cS = it.start.coerceIn(0, unifiedText.length)
        val cE = it.end.coerceIn(0, unifiedText.length)
        if (cS < cE) TextRange(cS, cE) else null
    }

    return UnifiedSliceExtraction(
        paragraphs = paragraphs,
        unifiedText = unifiedText,
        unifiedSelection = finalSelection,
        unifiedComposition = finalComposition,
        images = images,
        existingTextUids = existingTextUids,
    )
}

internal fun rebuildSliceSegmentsFromUnifiedState(
    paragraphs: List<String>,
    images: List<UnifiedAnchoredImage>,
    unifiedSelection: TextRange = TextRange.Zero,
    unifiedComposition: TextRange? = null,
    existingTextUids: List<Long> = emptyList(),
): Pair<List<EditableNoteSegment>, Long> {
    val paraCount = paragraphs.size
    val sortedImages = images.withIndex()
        .sortedWith(
            compareBy<IndexedValue<UnifiedAnchoredImage>> { it.value.anchorParagraphIndex.coerceIn(0, paraCount) }
                .thenBy { it.index }
        )
        .map { it.value }

    val paraCharStarts = IntArray(paraCount + 1)
    var acc = 0
    for (i in 0 until paraCount) {
        paraCharStarts[i] = acc
        acc += paragraphs[i].length + if (i < paraCount - 1) 1 else 0
    }
    paraCharStarts[paraCount] = acc

    val out = ArrayList<EditableNoteSegment>(sortedImages.size * 2 + 1)
    var textSlotCounter = 0
    fun nextTextUid(): Long =
        if (textSlotCounter < existingTextUids.size) existingTextUids[textSlotCounter++] else allocateSegmentUid()

    var focusedTextUid = -1L
    var lastParaIdx = 0

    fun emitTextSlice(fromPara: Int, toPara: Int, isFinalSlot: Boolean) {
        val uid = nextTextUid()
        val sliceText = if (toPara > fromPara) {
            paragraphs.subList(fromPara, toPara).joinToString("\n")
        } else {
            ""
        }
        val charStart = paraCharStarts[fromPara]
        val charEnd = charStart + sliceText.length
        val selMin = unifiedSelection.min
        val matchesFocus = focusedTextUid < 0L && (
            (sliceText.isNotEmpty() && selMin in charStart..charEnd) ||
                (isFinalSlot && selMin >= charStart)
            )
        val localSel = if (matchesFocus) {
            focusedTextUid = uid
            TextRange(
                (unifiedSelection.start - charStart).coerceIn(0, sliceText.length),
                (unifiedSelection.end - charStart).coerceIn(0, sliceText.length),
            )
        } else {
            TextRange(sliceText.length)
        }
        val localComp = if (matchesFocus && unifiedComposition != null) {
            val cs = (unifiedComposition.start - charStart).coerceIn(0, sliceText.length)
            val ce = (unifiedComposition.end - charStart).coerceIn(0, sliceText.length)
            if (cs < ce) TextRange(cs, ce) else null
        } else {
            null
        }
        out.add(
            EditableNoteSegment.Text(
                uid = uid,
                field = TextFieldValue(
                    text = sliceText,
                    selection = localSel,
                    composition = localComp,
                ),
            )
        )
    }

    for (img in sortedImages) {
        val clampedAnchor = img.anchorParagraphIndex.coerceIn(0, paraCount)
        emitTextSlice(lastParaIdx, clampedAnchor, isFinalSlot = false)
        lastParaIdx = clampedAnchor
        out.add(
            EditableNoteSegment.Image(
                uid = img.uid,
                assetId = img.assetId,
                alt = img.alt,
                widthPercent = img.widthPercent,
                wrapMode = img.wrapMode,
                wrapXPct = img.wrapXPct,
                wrapYDp = img.wrapYDp,
            )
        )
    }
    emitTextSlice(lastParaIdx, paraCount, isFinalSlot = true)
    if (focusedTextUid < 0L) {
        focusedTextUid = out.lastOrNull { it is EditableNoteSegment.Text }?.uid ?: -1L
    }
    return out to focusedTextUid
}

internal fun applyUnifiedTextEditToSliceSegments(
    prevUnifiedText: String,
    prevSelection: TextRange,
    nextField: TextFieldValue,
    currentImages: List<UnifiedAnchoredImage>,
    existingTextUids: List<Long>,
): Pair<List<EditableNoteSegment>, Long> {
    val prevLines = if (prevUnifiedText.isEmpty()) emptyList() else prevUnifiedText.split('\n')
    val nextLines = if (nextField.text.isEmpty()) emptyList() else nextField.text.split('\n')
    val lineDelta = nextLines.size - prevLines.size
    val adjustedImages = if (lineDelta == 0) {
        currentImages.map { it.copy(anchorParagraphIndex = it.anchorParagraphIndex.coerceIn(0, nextLines.size)) }
    } else {
        val editOffset = min(prevSelection.min, nextField.selection.min).coerceIn(0, prevUnifiedText.length)
        val editLineIdx = if (prevUnifiedText.isEmpty()) {
            0
        } else {
            prevUnifiedText.substring(0, editOffset).count { it == '\n' }
        }
        currentImages.map { img ->
            val shifted = if (img.anchorParagraphIndex > editLineIdx) {
                img.anchorParagraphIndex + lineDelta
            } else {
                img.anchorParagraphIndex
            }
            img.copy(anchorParagraphIndex = shifted.coerceIn(0, nextLines.size))
        }
    }
    return rebuildSliceSegmentsFromUnifiedState(
        paragraphs = nextLines,
        images = adjustedImages,
        unifiedSelection = nextField.selection,
        unifiedComposition = nextField.composition,
        existingTextUids = existingTextUids,
    )
}

internal fun estimateFallbackParagraphNaturalBottomsDp(paragraphs: List<String>): List<Float> {
    if (paragraphs.isEmpty()) return emptyList()
    val out = ArrayList<Float>(paragraphs.size)
    var accDp = 0f
    for (p in paragraphs) {
        val estLines = max(1, (p.length + 17) / 18)
        accDp += estLines * 24f
        out.add(accDp)
    }
    return out
}

internal fun computeUnifiedStageImageLayouts(
    paragraphs: List<String>,
    images: List<UnifiedAnchoredImage>,
    paragraphNaturalBottomsDp: List<Float>,
    imageHeightsDpByUid: Map<Long, Float>,
    containerWidthDp: Float,
    densityScale: Float = 1f,
    activeDrag: UnifiedStageActiveDrag? = null,
    activePinch: Pair<Long, Float>? = null,
    frozenNonDraggedTopsDp: Map<Long, Float> = emptyMap(),
): List<UnifiedStageImageLayout> {
    if (images.isEmpty()) return emptyList()
    val safeW = containerWidthDp.coerceAtLeast(120f)
    val safeDensity = densityScale.coerceAtLeast(0.5f)
    val containerWidthPx = safeW * safeDensity
    val gapXPx = FOUR_SIDED_WRAP_GAP_X_DP * safeDensity
    val gapYPx = FOUR_SIDED_WRAP_GAP_Y_DP * safeDensity
    val minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP * safeDensity

    val effectiveBottoms = if (paragraphNaturalBottomsDp.size == paragraphs.size) {
        paragraphNaturalBottomsDp
    } else {
        estimateFallbackParagraphNaturalBottomsDp(paragraphs)
    }
    val paraCount = paragraphs.size
    val anchorCursorYDp = FloatArray(paraCount + 1) { p ->
        if (p == 0) 0f else effectiveBottoms.getOrElse(p - 1) { p * 24f }
    }
    val hasAnyText = paragraphs.isNotEmpty() && paragraphs.any { it.isNotEmpty() }

    val out = ArrayList<UnifiedStageImageLayout>(images.size)
    for (img in images) {
        val imgHDp = (imageHeightsDpByUid[img.uid] ?: 110f).coerceAtLeast(56f)
        val effWrap: String
        val effWidthPct: Float
        val effLeftPct: Float
        val effTopDp: Float

        if (activeDrag != null && activeDrag.uid == img.uid) {
            effWrap = activeDrag.liveWrapMode
            effWidthPct = activeDrag.liveWidthPct.toFloat().coerceIn(20f, if (effWrap == "none") 100f else 65f)
            effLeftPct = activeDrag.liveXPct.coerceIn(0f, (100f - effWidthPct).coerceAtLeast(0f))
            effTopDp = activeDrag.liveYDp.coerceAtLeast(0f)
        } else if (activeDrag != null && frozenNonDraggedTopsDp.containsKey(img.uid)) {
            val isSideWrapped = (img.wrapMode == "left" || img.wrapMode == "right") && hasAnyText
            val maxW = if (isSideWrapped) 65f else 100f
            effWrap = if (isSideWrapped) img.wrapMode else if (hasAnyText) "none" else img.wrapMode
            effWidthPct = img.widthPercent.toFloat().coerceIn(20f, maxW)
            effLeftPct = if (effWrap == "left" || effWrap == "right") {
                effectiveImageWrapLeftPct(effWidthPct.roundToInt(), effWrap, img.wrapXPct)
            } else {
                ((100f - effWidthPct) * 0.5f).coerceAtLeast(0f)
            }
            effTopDp = frozenNonDraggedTopsDp.getValue(img.uid).coerceAtLeast(0f)
        } else {
            val isSideWrapped = (img.wrapMode == "left" || img.wrapMode == "right") && hasAnyText
            val isPinchingThis = activePinch != null && activePinch.first == img.uid
            val maxW = if (isSideWrapped) 65f else 100f
            effWrap = if (isSideWrapped) img.wrapMode else if (hasAnyText) "none" else img.wrapMode
            effWidthPct = if (isPinchingThis) {
                activePinch!!.second.coerceIn(20f, maxW)
            } else {
                img.widthPercent.toFloat().coerceIn(20f, maxW)
            }
            effLeftPct = if (effWrap == "left" || effWrap == "right") {
                if (isPinchingThis && img.wrapXPct != null) {
                    val baseCenter = effectiveImageWrapLeftPct(img.widthPercent, img.wrapMode, img.wrapXPct) +
                        img.widthPercent * 0.5f
                    (baseCenter - effWidthPct * 0.5f).coerceIn(0f, (100f - effWidthPct).coerceAtLeast(0f))
                } else {
                    effectiveImageWrapLeftPct(effWidthPct.roundToInt(), effWrap, img.wrapXPct)
                }
            } else {
                ((100f - effWidthPct) * 0.5f).coerceAtLeast(0f)
            }

            if (isSideWrapped) {
                val wrapAnchor = img.anchorParagraphIndex.coerceIn(0, (paraCount - 1).coerceAtLeast(0))
                val baseY = anchorCursorYDp[wrapAnchor]
                effTopDp = (baseY + (img.wrapYDp ?: 0).coerceIn(0, 4000).toFloat()).coerceAtLeast(0f)
            } else {
                val standAnchor = img.anchorParagraphIndex.coerceIn(0, paraCount)
                val baseY = anchorCursorYDp[standAnchor]
                val top = if (baseY <= 0.5f) 0f else (baseY + FOUR_SIDED_WRAP_GAP_Y_DP)
                anchorCursorYDp[standAnchor] = top + imgHDp + FOUR_SIDED_WRAP_GAP_Y_DP
                effTopDp = top
            }
        }

        val exclusion = if (!hasAnyText) {
            null
        } else if (effWrap == "left" || effWrap == "right") {
            val imgWidthPx = containerWidthPx * (effWidthPct / 100f)
            val imgLeftPx = (containerWidthPx * (effLeftPct / 100f))
                .coerceIn(0f, (containerWidthPx - imgWidthPx).coerceAtLeast(0f))
            val imgTopPx = effTopDp * safeDensity
            val imgHeightPx = imgHDp * safeDensity
            computeFourSidedExclusionBox(
                containerWidthPx = containerWidthPx,
                imgLeftPx = imgLeftPx,
                imgTopPx = imgTopPx,
                imgWidthPx = imgWidthPx,
                imgHeightPx = imgHeightPx,
                gapXPx = gapXPx,
                gapYPx = gapYPx,
                minSideColPx = minSideColPx,
            )
        } else {
            computeFullWidthStandaloneExclusionBox(
                containerWidthPx = containerWidthPx,
                imgTopPx = effTopDp * safeDensity,
                imgHeightPx = imgHDp * safeDensity,
                gapYPx = gapYPx,
            )
        }

        out.add(
            UnifiedStageImageLayout(
                uid = img.uid,
                assetId = img.assetId,
                alt = img.alt,
                wrapMode = effWrap,
                widthPercentFloat = effWidthPct,
                leftPct = effLeftPct,
                topDp = effTopDp,
                heightDp = imgHDp,
                exclusionBox = exclusion,
            )
        )
    }
    return out
}

internal fun computeUnifiedStageLiveDrag(
    img: UnifiedAnchoredImage,
    desiredLeftDp: Float,
    desiredTopDp: Float,
    containerWidthDp: Float,
    hasTextInStage: Boolean,
    textBottomDp: Float,
    maxOtherImagesBottomDp: Float = 0f,
    edgeMagnetDp: Float = MOBILE_WRAP_EDGE_MAGNET_DP,
    exitThresholdDp: Float = MOBILE_WRAP_EXIT_THRESHOLD_DP,
): UnifiedStageActiveDrag {
    val safeW = if (containerWidthDp.isFinite() && containerWidthDp > 60f) containerWidthDp else 320f
    val safeTop = if (desiredTopDp.isFinite()) desiredTopDp else 0f
    val safeTextBot = max(24f, textBottomDp)
    val maxReachableY = max(safeTextBot - 12f, maxOtherImagesBottomDp).coerceIn(0f, 4000f)

    if (!hasTextInStage) {
        val effW = img.widthPercent.coerceIn(20, 100)
        val cardW = safeW * (effW / 100f)
        val centerFrac = (((if (desiredLeftDp.isFinite()) desiredLeftDp else 0f) + cardW * 0.5f) / safeW).coerceIn(0f, 1f)
        val wrap = resolveImageDragWrapModeWithHysteresis(centerFrac, img.wrapMode)
        val adjW = if ((wrap == "left" || wrap == "right") && effW > 58) 40 else if (wrap == "left" || wrap == "right") effW.coerceIn(20, 65) else effW
        val xPct = when (wrap) {
            "left" -> 0f
            "right" -> (100 - adjW).toFloat()
            else -> (100f - adjW) * 0.5f
        }
        return UnifiedStageActiveDrag(
            uid = img.uid,
            liveWrapMode = wrap,
            liveWidthPct = adjW,
            liveXPct = xPct,
            liveYDp = safeTop.coerceIn(0f, (maxOtherImagesBottomDp + 120f).coerceAtMost(4000f)),
            badgeKey = if (wrap == "left" || wrap == "right") wrap else "none",
        )
    }

    if (safeTop < -exitThresholdDp) {
        val standW = img.widthPercent.coerceIn(20, 100)
        return UnifiedStageActiveDrag(
            uid = img.uid,
            liveWrapMode = "none",
            liveWidthPct = standW,
            liveXPct = (100f - standW) * 0.5f,
            liveYDp = 0f,
            badgeKey = "none",
        )
    }

    if (safeTop > max(safeTextBot, maxOtherImagesBottomDp) + exitThresholdDp) {
        val standW = img.widthPercent.coerceIn(20, 100)
        return UnifiedStageActiveDrag(
            uid = img.uid,
            liveWrapMode = "none",
            liveWidthPct = standW,
            liveXPct = (100f - standW) * 0.5f,
            liveYDp = (safeTextBot + FOUR_SIDED_WRAP_GAP_Y_DP).coerceIn(0f, 4000f),
            badgeKey = "none",
        )
    }

    val startedWrapped = img.wrapMode == "left" || img.wrapMode == "right" || img.wrapMode == "around"
    val effW = resolveContinuousWrapEntryWidthPercent(img.widthPercent, startedWrapped)
    val cardWidthDp = safeW * (effW / 100f)
    val maxLeftDp = (safeW - cardWidthDp).coerceAtLeast(0f)
    val clampedLeftDp = if (desiredLeftDp.isFinite()) desiredLeftDp.coerceIn(0f, maxLeftDp) else 0f
    val snappedLeftDp = when {
        clampedLeftDp <= edgeMagnetDp -> 0f
        (maxLeftDp - clampedLeftDp) <= edgeMagnetDp -> maxLeftDp
        else -> clampedLeftDp
    }
    val maxLeftPct = min(85f, (100 - effW).coerceAtLeast(0).toFloat())
    val rawXPct = ((snappedLeftDp / safeW) * 100f).coerceIn(0f, maxLeftPct)
    val roundedXPct = (rawXPct * 10f).roundToInt() / 10f
    val isLeftEdge = snappedLeftDp <= 0.5f || roundedXPct <= 0.5f
    val isRightEdge = (maxLeftDp - snappedLeftDp) <= 0.5f || abs(roundedXPct - maxLeftPct) <= 0.5f
    val finalXPct = when {
        isLeftEdge -> 0f
        isRightEdge -> maxLeftPct
        else -> roundedXPct
    }
    val wrap = when {
        isLeftEdge -> "left"
        isRightEdge -> "right"
        finalXPct + effW * 0.5f <= 50f -> "left"
        else -> "right"
    }
    val badgeKey = when {
        isLeftEdge -> "left"
        isRightEdge -> "right"
        else -> "around"
    }
    val liveY = safeTop.coerceIn(0f, maxReachableY)
    return UnifiedStageActiveDrag(
        uid = img.uid,
        liveWrapMode = wrap,
        liveWidthPct = effW,
        liveXPct = finalXPct,
        liveYDp = liveY,
        badgeKey = badgeKey,
    )
}

internal fun commitUnifiedStageDragDrop(
    paragraphs: List<String>,
    images: List<UnifiedAnchoredImage>,
    finalDrag: UnifiedStageActiveDrag,
    paragraphNaturalBottomsDp: List<Float>,
    currentLayoutsByUid: Map<Long, UnifiedStageImageLayout>,
): List<UnifiedAnchoredImage> {
    if (images.isEmpty()) return emptyList()
    val paraCount = paragraphs.size
    val hasAnyText = paraCount > 0 && paragraphs.any { it.isNotEmpty() }
    val effectiveBottoms = if (paragraphNaturalBottomsDp.size == paraCount) {
        paragraphNaturalBottomsDp
    } else {
        estimateFallbackParagraphNaturalBottomsDp(paragraphs)
    }
    val anchorBaseYDps = FloatArray(paraCount + 1) { p ->
        if (p == 0) 0f else effectiveBottoms.getOrElse(p - 1) { p * 24f }
    }

    data class PendingCommitImage(
        val originalIndex: Int,
        val base: UnifiedAnchoredImage,
        val targetWrap: String,
        val targetWidth: Int,
        val targetXPct: Float?,
        val targetVisualTopDp: Float,
        val heightDp: Float,
        val targetAnchorParagraph: Int,
    )

    val maxWrapAnchor = (paraCount - 1).coerceAtLeast(0)
    val pending = images.mapIndexed { idx, img ->
        val lay = currentLayoutsByUid[img.uid]
        val hDp = (lay?.heightDp ?: 110f).coerceAtLeast(56f)
        if (img.uid == finalDrag.uid) {
            val isWrap = (finalDrag.liveWrapMode == "left" || finalDrag.liveWrapMode == "right") && hasAnyText
            if (isWrap) {
                var bestP = 0
                for (p in 0..maxWrapAnchor) {
                    if (anchorBaseYDps[p] <= finalDrag.liveYDp + 2f) {
                        bestP = p
                    }
                }
                PendingCommitImage(
                    originalIndex = idx,
                    base = img,
                    targetWrap = finalDrag.liveWrapMode,
                    targetWidth = finalDrag.liveWidthPct.coerceIn(20, 65),
                    targetXPct = finalDrag.liveXPct,
                    targetVisualTopDp = finalDrag.liveYDp,
                    heightDp = hDp,
                    targetAnchorParagraph = bestP,
                )
            } else {
                val bestStandP = if (paraCount == 0) {
                    0
                } else if (finalDrag.liveYDp <= 2f) {
                    0
                } else if (finalDrag.liveYDp >= anchorBaseYDps[paraCount] - 4f) {
                    paraCount
                } else {
                    (0..paraCount).minByOrNull { p -> abs(anchorBaseYDps[p] - finalDrag.liveYDp) } ?: paraCount
                }
                PendingCommitImage(
                    originalIndex = idx,
                    base = img,
                    targetWrap = if (hasAnyText) "none" else finalDrag.liveWrapMode,
                    targetWidth = finalDrag.liveWidthPct.coerceIn(20, if (hasAnyText || finalDrag.liveWrapMode == "none") 100 else 65),
                    targetXPct = null,
                    targetVisualTopDp = finalDrag.liveYDp,
                    heightDp = hDp,
                    targetAnchorParagraph = bestStandP,
                )
            }
        } else {
            val isWrap = (img.wrapMode == "left" || img.wrapMode == "right") && hasAnyText
            val visTop = lay?.topDp ?: 0f
            val anchorP = if (isWrap) {
                var bestP = 0
                for (p in 0..maxWrapAnchor) {
                    if (anchorBaseYDps[p] <= visTop + 2f) {
                        bestP = p
                    }
                }
                bestP
            } else {
                img.anchorParagraphIndex.coerceIn(0, paraCount)
            }
            PendingCommitImage(
                originalIndex = idx,
                base = img,
                targetWrap = img.wrapMode,
                targetWidth = img.widthPercent,
                targetXPct = img.wrapXPct,
                targetVisualTopDp = visTop,
                heightDp = hDp,
                targetAnchorParagraph = anchorP,
            )
        }
    }

    val ordered = pending.sortedWith(
        compareBy<PendingCommitImage> { it.targetAnchorParagraph }
            .thenBy { if ((it.targetWrap == "left" || it.targetWrap == "right") && hasAnyText) 1 else 0 }
            .thenBy {
                if (!hasAnyText || (it.targetWrap != "left" && it.targetWrap != "right")) {
                    it.targetVisualTopDp
                } else {
                    it.originalIndex.toFloat()
                }
            }
            .thenBy { it.originalIndex }
    )

    val anchorCursorYDp = anchorBaseYDps.copyOf()
    return ordered.map { item ->
        val p = item.targetAnchorParagraph.coerceIn(0, paraCount)
        val isSideWrapped = (item.targetWrap == "left" || item.targetWrap == "right") && hasAnyText
        if (isSideWrapped) {
            val relY = (item.targetVisualTopDp - anchorCursorYDp[p]).roundToInt().coerceIn(0, 4000)
            val maxLeftPct = min(85f, (100 - item.targetWidth).coerceAtLeast(0).toFloat())
            val cleanX = item.targetXPct?.let { ((it.coerceIn(0f, maxLeftPct) * 10f).roundToInt() / 10f) }
            item.base.copy(
                widthPercent = item.targetWidth.coerceIn(20, 65),
                wrapMode = item.targetWrap,
                wrapXPct = cleanX,
                wrapYDp = relY,
                anchorParagraphIndex = p,
            )
        } else {
            val baseY = anchorCursorYDp[p]
            val top = if (baseY <= 0.5f) 0f else (baseY + FOUR_SIDED_WRAP_GAP_Y_DP)
            anchorCursorYDp[p] = top + item.heightDp + FOUR_SIDED_WRAP_GAP_Y_DP
            item.base.copy(
                widthPercent = item.targetWidth.coerceIn(20, if (item.targetWrap == "none") 100 else 65),
                wrapMode = item.targetWrap,
                wrapXPct = null,
                wrapYDp = null,
                anchorParagraphIndex = p,
            )
        }
    }
}

@Composable
internal fun UnifiedNoteTextAndImagesStage(
    sliceSegments: List<EditableNoteSegment>,
    focusedSegUid: Long,
    pendingFocusUid: Long,
    onPendingFocusConsumed: () -> Unit,
    selectedImageKey: String?,
    onSelectImageKey: (String?) -> Unit,
    embeds: List<TextEmbedItem>,
    vault: VaultManager,
    ocrBusyId: String?,
    minTextHeightDp: Float,
    placeholderText: String,
    onPreviewImage: (TextEmbedItem) -> Unit,
    onOcrImage: (String) -> Unit,
    onRecognizeTableImage: (String) -> Unit,
    onRectifyImage: (String) -> Unit,
    onRemoveImageUid: (Long) -> Unit,
    onPushUndoBeforeMutation: () -> Unit,
    onUpdateSliceFromTyping: (nextSliceSegments: List<EditableNoteSegment>, nextFocusedUid: Long, isComposing: Boolean, typedDoubleBracketAt: Pair<Long, IntRange>?) -> Unit,
    onCommitSliceImageLayout: (nextSliceSegments: List<EditableNoteSegment>, nextFocusedUid: Long) -> Unit,
    onTextFocused: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val stageCoordsHolder = remember { CoordsHolder() }

    val extracted = remember(sliceSegments, focusedSegUid) {
        extractUnifiedSliceState(sliceSegments, focusedSegUid)
    }

    var localField by remember {
        mutableStateOf(
            TextFieldValue(
                text = extracted.unifiedText,
                selection = extracted.unifiedSelection,
                composition = extracted.unifiedComposition,
            )
        )
    }
    var lastInternalEmittedText by remember { mutableStateOf(extracted.unifiedText) }
    var lastInternalEmittedSelection by remember { mutableStateOf(extracted.unifiedSelection) }

    LaunchedEffect(extracted.unifiedText, extracted.unifiedSelection, extracted.images.size) {
        if (extracted.unifiedText != lastInternalEmittedText) {
            localField = TextFieldValue(
                text = extracted.unifiedText,
                selection = extracted.unifiedSelection,
                composition = extracted.unifiedComposition,
            )
            lastInternalEmittedText = extracted.unifiedText
            lastInternalEmittedSelection = extracted.unifiedSelection
        } else if (localField.composition == null && extracted.unifiedSelection != lastInternalEmittedSelection) {
            localField = localField.copy(selection = extracted.unifiedSelection)
            lastInternalEmittedSelection = extracted.unifiedSelection
        }
    }

    val liveParagraphs = remember(localField.text) {
        if (localField.text.isEmpty()) emptyList() else localField.text.split('\n')
    }

    var actualTextHeightDp by remember { mutableFloatStateOf(0f) }
    var measuredParaBottomsDp by remember { mutableStateOf<List<Float>>(emptyList()) }
    val imageHeightsPxByUid = remember { mutableStateMapOf<Long, Int>() }

    // Active drag & pinch state — ZERO editSegments structural mutation while activeDragState != null!
    var activeDragState by remember { mutableStateOf<UnifiedStageActiveDrag?>(null) }
    var frozenNonDraggedTopsDp by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    var activePinchState by remember { mutableStateOf<Pair<Long, Float>?>(null) }
    var lastDragBadgeKey by remember { mutableStateOf<String?>(null) }

    val imageHeightsDpMap = remember(imageHeightsPxByUid.toMap(), density.density) {
        imageHeightsPxByUid.mapValues { (_, px) ->
            if (px > 0) (px / density.density).coerceAtLeast(56f) else 110f
        }
    }

    val requestFocusSignal = remember(pendingFocusUid, extracted.existingTextUids) {
        if (pendingFocusUid > 0L && pendingFocusUid in extracted.existingTextUids) pendingFocusUid else -1L
    }

    val latestExtracted by rememberUpdatedState(extracted)
    val latestLiveParagraphs by rememberUpdatedState(liveParagraphs)
    val latestLocalField by rememberUpdatedState(localField)
    val latestActualTextHeightDp by rememberUpdatedState(actualTextHeightDp)
    val latestParaBottomsDp by rememberUpdatedState(measuredParaBottomsDp)
    val latestActiveDrag by rememberUpdatedState(activeDragState)

    CompositionLocalProvider(LocalUnifiedImageStageCoords provides stageCoordsHolder) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    stageCoordsHolder.coords = coords
                },
        ) {
            val containerMaxWidth = maxWidth
            val containerWidthDp = containerMaxWidth.value.coerceAtLeast(120f)
            val densityScale = density.density

            val stageLayouts = computeUnifiedStageImageLayouts(
                paragraphs = liveParagraphs,
                images = extracted.images,
                paragraphNaturalBottomsDp = measuredParaBottomsDp,
                imageHeightsDpByUid = imageHeightsDpMap,
                containerWidthDp = containerWidthDp,
                densityScale = densityScale,
                activeDrag = activeDragState,
                activePinch = activePinchState,
                frozenNonDraggedTopsDp = frozenNonDraggedTopsDp,
            )
            val layoutsByUid = remember(stageLayouts) { stageLayouts.associateBy { it.uid } }
            val latestLayoutsByUid by rememberUpdatedState(layoutsByUid)

            val exclusionBoxes = remember(stageLayouts) {
                stageLayouts.mapNotNull { it.exclusionBox }
            }
            val maxImagesBottomDp = stageLayouts.maxOfOrNull { it.topDp + it.heightDp + 8f } ?: 0f
            val stageMinHeightDp = maxOf(minTextHeightDp, actualTextHeightDp, maxImagesBottomDp).dp
            val anyImageInSliceSelected = extracted.images.any { selectedImageKey == "seg:${it.uid}" }

            key("unified_stage_text") {
                FourSidedWrappedTextEditor(
                    value = localField,
                    exclusionBoxes = exclusionBoxes,
                    isImageSelected = anyImageInSliceSelected,
                    minHeightDp = stageMinHeightDp,
                    placeholderText = placeholderText,
                    requestFocusKey = requestFocusSignal,
                    onRequestFocusConsumed = onPendingFocusConsumed,
                    onValueChange = { nextVal ->
                        val prevText = latestLocalField.text
                        val prevSel = latestLocalField.selection
                        localField = nextVal
                        lastInternalEmittedText = nextVal.text
                        lastInternalEmittedSelection = nextVal.selection

                        val curExt = latestExtracted
                        val (rebuiltSegs, nextFocusUid) = applyUnifiedTextEditToSliceSegments(
                            prevUnifiedText = prevText,
                            prevSelection = prevSel,
                            nextField = nextVal,
                            currentImages = curExt.images,
                            existingTextUids = curExt.existingTextUids,
                        )

                        val justTypedWiki = nextVal.composition == null &&
                            nextVal.selection.collapsed &&
                            nextVal.text.length > prevText.length &&
                            nextVal.selection.start >= 2 &&
                            nextVal.text.substring(nextVal.selection.start - 2, nextVal.selection.start) == "[[" &&
                            (nextVal.selection.start < 3 || nextVal.text[nextVal.selection.start - 3] != '[')

                        val wikiTarget: Pair<Long, IntRange>? = if (justTypedWiki) {
                            val targetSeg = rebuiltSegs.firstOrNull { it.uid == nextFocusUid } as? EditableNoteSegment.Text
                            val localEnd = targetSeg?.field?.selection?.start ?: -1
                            if (targetSeg != null && localEnd >= 2 &&
                                targetSeg.field.text.substring(localEnd - 2, localEnd) == "[["
                            ) {
                                targetSeg.uid to (localEnd - 2 until localEnd)
                            } else {
                                null
                            }
                        } else {
                            null
                        }

                        onUpdateSliceFromTyping(
                            rebuiltSegs,
                            nextFocusUid,
                            nextVal.composition != null,
                            wikiTarget,
                        )
                    },
                    onFocused = {
                        val defaultFocus = latestExtracted.existingTextUids.firstOrNull { it == focusedSegUid }
                            ?: latestExtracted.existingTextUids.lastOrNull()
                            ?: -1L
                        onTextFocused(defaultFocus)
                    },
                    onActualTextHeightDpChanged = { actualTextHeightDp = it },
                    onParagraphNaturalBottomsDpChanged = { measuredParaBottomsDp = it },
                )
            }

            for (img in extracted.images) {
                val layoutInfo = layoutsByUid[img.uid] ?: continue
                val imgUid = img.uid
                val imgSelectionKey = "seg:$imgUid"
                val isImgSelected = selectedImageKey == imgSelectionKey
                val item = embeds.firstOrNull { it.assetId.equals(img.assetId, ignoreCase = true) }
                    ?: TextEmbedItem(img.assetId, "image/png", "image")

                val cardWidthFraction = (layoutInfo.widthPercentFloat / 100f)
                    .coerceIn(0.20f, if (layoutInfo.wrapMode == "left" || layoutInfo.wrapMode == "right") 0.65f else 1f)
                val cardWidthDp = containerMaxWidth * cardWidthFraction
                val xOffsetDp = (containerMaxWidth * (layoutInfo.leftPct / 100f))
                    .coerceIn(0.dp, (containerMaxWidth - cardWidthDp).coerceAtLeast(0.dp))
                val yOffsetDp = layoutInfo.topDp.dp

                key(imgUid) {
                    Column(
                        modifier = Modifier
                            .offset { IntOffset(xOffsetDp.roundToPx(), yOffsetDp.roundToPx()) }
                            .width(cardWidthDp)
                            .onSizeChanged { sz ->
                                if (sz.height > 0) {
                                    imageHeightsPxByUid[imgUid] = sz.height
                                }
                            },
                        horizontalAlignment = when (layoutInfo.wrapMode) {
                            "left" -> Alignment.Start
                            "right" -> Alignment.End
                            else -> Alignment.CenterHorizontally
                        },
                    ) {
                        EditorInlineImageCard(
                            assetId = img.assetId,
                            vault = vault,
                            ocrBusy = ocrBusyId == img.assetId,
                            instanceKey = imgUid,
                            widthPercent = layoutInfo.widthPercentFloat.roundToInt(),
                            wrapMode = layoutInfo.wrapMode,
                            wrapXPct = layoutInfo.leftPct,
                            fillContainerWidth = true,
                            isSelected = isImgSelected,
                            onSelect = {
                                focusManager.clearFocus()
                                onSelectImageKey(imgSelectionKey)
                            },
                            onPreview = { onPreviewImage(item) },
                            onOcr = { onOcrImage(img.assetId) },
                            onRecognizeTable = { onRecognizeTableImage(img.assetId) },
                            onRectify = { onRectifyImage(img.assetId) },
                            onRemove = { onRemoveImageUid(imgUid) },
                            onDragStart = {
                                val curLayouts = latestLayoutsByUid
                                frozenNonDraggedTopsDp = curLayouts
                                    .filterKeys { it != imgUid }
                                    .mapValues { (_, l) -> l.topDp }
                                lastDragBadgeKey = resolveImageWrapBadgeKey(img.wrapMode, img.widthPercent, img.wrapXPct)
                                onPushUndoBeforeMutation()
                            },
                            onContinuousDragInStage = { fingerInStage, grabRatioX, grabOffsetYPx ->
                                val curExt = latestExtracted
                                val curImg = curExt.images.firstOrNull { it.uid == imgUid } ?: img
                                val startedWrapped = curImg.wrapMode == "left" || curImg.wrapMode == "right"
                                val hasTxt = latestLocalField.text.isNotBlank()
                                val grabWidthPct = if (hasTxt) {
                                    resolveContinuousWrapEntryWidthPercent(curImg.widthPercent, startedWrapped)
                                } else {
                                    curImg.widthPercent.coerceIn(20, 100)
                                }
                                val grabCardWidthPx = (containerWidthDp * densityScale) * (grabWidthPct / 100f)
                                val desiredLeftDp = (fingerInStage.x - grabCardWidthPx * grabRatioX) / densityScale
                                val desiredTopDp = (fingerInStage.y - grabOffsetYPx) / densityScale

                                val estTextBot = if (latestActualTextHeightDp > 1f) {
                                    latestActualTextHeightDp
                                } else {
                                    estimateFallbackParagraphNaturalBottomsDp(latestLiveParagraphs).lastOrNull() ?: 24f
                                }
                                val maxOthersBot = latestLayoutsByUid.values
                                    .filter { it.uid != imgUid }
                                    .maxOfOrNull { it.topDp + it.heightDp } ?: 0f

                                val nextDrag = computeUnifiedStageLiveDrag(
                                    img = curImg,
                                    desiredLeftDp = desiredLeftDp,
                                    desiredTopDp = desiredTopDp,
                                    containerWidthDp = containerWidthDp,
                                    hasTextInStage = hasTxt,
                                    textBottomDp = estTextBot,
                                    maxOtherImagesBottomDp = maxOthersBot,
                                )
                                if (nextDrag.badgeKey != lastDragBadgeKey) {
                                    lastDragBadgeKey = nextDrag.badgeKey
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                activeDragState = nextDrag
                                nextDrag.badgeKey
                            },
                            onDragCommit = {
                                val finalDrag = latestActiveDrag
                                activeDragState = null
                                lastDragBadgeKey = null
                                if (finalDrag != null && finalDrag.uid == imgUid) {
                                    val curExt = latestExtracted
                                    val paras = latestLiveParagraphs
                                    val curLayouts = latestLayoutsByUid
                                    val committedImages = commitUnifiedStageDragDrop(
                                        paragraphs = paras,
                                        images = curExt.images,
                                        finalDrag = finalDrag,
                                        paragraphNaturalBottomsDp = latestParaBottomsDp,
                                        currentLayoutsByUid = curLayouts,
                                    )
                                    frozenNonDraggedTopsDp = emptyMap()
                                    val (rebuiltSegs, nextFocusUid) = rebuildSliceSegmentsFromUnifiedState(
                                        paragraphs = paras,
                                        images = committedImages,
                                        unifiedSelection = latestLocalField.selection,
                                        unifiedComposition = null,
                                        existingTextUids = curExt.existingTextUids,
                                    )
                                    onCommitSliceImageLayout(rebuiltSegs, nextFocusUid)
                                } else {
                                    frozenNonDraggedTopsDp = emptyMap()
                                }
                            },
                            onResizeStart = {
                                onPushUndoBeforeMutation()
                            },
                            onLivePctChange = { pctFloat, active ->
                                activePinchState = if (active) (imgUid to pctFloat) else null
                            },
                            onResizeChange = { finalWidthPct ->
                                activePinchState = null
                                val curExt = latestExtracted
                                val paras = latestLiveParagraphs
                                val updatedImages = curExt.images.map { candidate ->
                                    if (candidate.uid != imgUid) {
                                        candidate
                                    } else {
                                        val isSide = (candidate.wrapMode == "left" || candidate.wrapMode == "right") && paras.any { it.isNotEmpty() }
                                        val clampedW = finalWidthPct.coerceIn(20, if (isSide) 65 else 100)
                                        val anchoredX = if (isSide && candidate.wrapXPct != null) {
                                            val prevCenter = effectiveImageWrapLeftPct(
                                                candidate.widthPercent,
                                                candidate.wrapMode,
                                                candidate.wrapXPct,
                                            ) + candidate.widthPercent * 0.5f
                                            val maxL = min(85f, (100 - clampedW).coerceAtLeast(0).toFloat())
                                            (((prevCenter - clampedW * 0.5f).coerceIn(0f, maxL) * 10f).roundToInt() / 10f)
                                        } else {
                                            candidate.wrapXPct
                                        }
                                        candidate.copy(
                                            widthPercent = clampedW,
                                            wrapXPct = anchoredX,
                                        )
                                    }
                                }
                                val (rebuiltSegs, nextFocusUid) = rebuildSliceSegmentsFromUnifiedState(
                                    paragraphs = paras,
                                    images = updatedImages,
                                    unifiedSelection = latestLocalField.selection,
                                    unifiedComposition = null,
                                    existingTextUids = curExt.existingTextUids,
                                )
                                onCommitSliceImageLayout(rebuiltSegs, nextFocusUid)
                            },
                        )
                    }
                }
            }
        }
    }
}
