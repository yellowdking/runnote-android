package com.yellowdking.runnote.ui.editors

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextWatcher
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val FOUR_SIDED_WRAP_GAP_X_DP: Float = 8f
internal const val FOUR_SIDED_WRAP_GAP_Y_DP: Float = 4f
internal const val FOUR_SIDED_MIN_SIDE_COL_DP: Float = 28f

internal data class FourSidedExclusionBox(
    val exLeftPx: Float,
    val exRightPx: Float,
    val exTopPx: Float,
    val exBottomPx: Float,
    val hasLeftColumn: Boolean,
    val hasRightColumn: Boolean,
)

internal fun computeFourSidedExclusionBox(
    containerWidthPx: Float,
    imgLeftPx: Float,
    imgTopPx: Float,
    imgWidthPx: Float,
    imgHeightPx: Float,
    gapXPx: Float,
    gapYPx: Float,
    minSideColPx: Float,
): FourSidedExclusionBox {
    val safeW = containerWidthPx.coerceAtLeast(1f)
    val clampedImgW = imgWidthPx.coerceIn(1f, safeW)
    val clampedLeft = imgLeftPx.coerceIn(0f, (safeW - clampedImgW).coerceAtLeast(0f))
    val clampedRight = (clampedLeft + clampedImgW).coerceAtMost(safeW)

    val rawExLeft = (clampedLeft - gapXPx).coerceAtLeast(0f)
    val rawExRight = (clampedRight + gapXPx).coerceAtMost(safeW)
    val hasLeft = rawExLeft >= minSideColPx
    val hasRight = (safeW - rawExRight) >= minSideColPx

    val exLeft = if (hasLeft) rawExLeft else 0f
    val exRight = if (hasRight) rawExRight else safeW
    val exTop = if (imgTopPx <= gapYPx) 0f else (imgTopPx - gapYPx)
    val exBottom = imgTopPx.coerceAtLeast(0f) + imgHeightPx.coerceAtLeast(0f) + gapYPx

    return FourSidedExclusionBox(
        exLeftPx = exLeft,
        exRightPx = exRight,
        exTopPx = exTop,
        exBottomPx = exBottom,
        hasLeftColumn = hasLeft,
        hasRightColumn = hasRight,
    )
}

internal fun computeFullWidthStandaloneExclusionBox(
    containerWidthPx: Float,
    imgTopPx: Float,
    imgHeightPx: Float,
    gapYPx: Float,
): FourSidedExclusionBox {
    val safeW = containerWidthPx.coerceAtLeast(1f)
    val exTop = if (imgTopPx <= gapYPx) 0f else (imgTopPx - gapYPx)
    val exBottom = imgTopPx.coerceAtLeast(0f) + imgHeightPx.coerceAtLeast(0f) + gapYPx
    return FourSidedExclusionBox(
        exLeftPx = 0f,
        exRightPx = safeW,
        exTopPx = exTop,
        exBottomPx = exBottom,
        hasLeftColumn = false,
        hasRightColumn = false,
    )
}

internal data class HorizontalTextSlot(
    val leftPx: Float,
    val rightPx: Float,
) {
    val widthPx: Float
        get() = (rightPx - leftPx).coerceAtLeast(0f)
}

internal data class ScanlineAvailableSlots(
    val slots: List<HorizontalTextSlot>,
    val blockingBottomPx: Float,
    val hasAnyOverlappingBox: Boolean,
)

internal fun computeScanlineAvailableTextSlots(
    containerWidthPx: Float,
    scanTopPx: Float,
    scanBottomPx: Float,
    exclusions: List<FourSidedExclusionBox>,
    minSideColPx: Float = 0f,
): ScanlineAvailableSlots {
    val safeW = containerWidthPx.coerceAtLeast(1f)
    if (exclusions.isEmpty()) {
        return ScanlineAvailableSlots(
            slots = listOf(HorizontalTextSlot(0f, safeW)),
            blockingBottomPx = scanBottomPx,
            hasAnyOverlappingBox = false,
        )
    }

    val overlapping = ArrayList<FourSidedExclusionBox>(exclusions.size)
    for (b in exclusions) {
        if (
            b.exBottomPx > b.exTopPx + 1f &&
            scanBottomPx > b.exTopPx + 1f &&
            scanTopPx < b.exBottomPx - 1f
        ) {
            overlapping.add(b)
        }
    }
    if (overlapping.isEmpty()) {
        return ScanlineAvailableSlots(
            slots = listOf(HorizontalTextSlot(0f, safeW)),
            blockingBottomPx = scanBottomPx,
            hasAnyOverlappingBox = false,
        )
    }

    overlapping.sortBy { it.exLeftPx }
    val effMinCol = minSideColPx.coerceAtLeast(1f)

    // Merge overlapping horizontal obstacle intervals and collapse narrow gaps < effMinCol
    val mergedBlocked = ArrayList<Pair<Float, Float>>(overlapping.size)
    for (b in overlapping) {
        val rawL = if (b.hasLeftColumn) b.exLeftPx.coerceIn(0f, safeW) else 0f
        val rawR = if (b.hasRightColumn) b.exRightPx.coerceIn(0f, safeW) else safeW
        val bL = if (rawL < effMinCol) 0f else rawL
        val bR = if (safeW - rawR < effMinCol) safeW else rawR
        if (bR <= bL + 0.5f) continue
        if (mergedBlocked.isEmpty()) {
            mergedBlocked.add(bL to bR)
        } else {
            val (prevL, prevR) = mergedBlocked.last()
            if (bL - prevR < effMinCol) {
                mergedBlocked[mergedBlocked.lastIndex] = prevL to max(prevR, bR)
            } else {
                mergedBlocked.add(bL to bR)
            }
        }
    }

    val slots = ArrayList<HorizontalTextSlot>(mergedBlocked.size + 1)
    var cursorX = 0f
    for ((bL, bR) in mergedBlocked) {
        if (bL - cursorX >= effMinCol) {
            slots.add(HorizontalTextSlot(cursorX, bL))
        }
        cursorX = max(cursorX, bR)
    }
    if (safeW - cursorX >= effMinCol) {
        slots.add(HorizontalTextSlot(cursorX, safeW))
    }

    val earliestReleaseBottom = overlapping.minOf { it.exBottomPx }
    return ScanlineAvailableSlots(
        slots = slots,
        blockingBottomPx = max(scanTopPx + 1f, earliestReleaseBottom),
        hasAnyOverlappingBox = true,
    )
}

internal enum class WrapLineZone {
    TOP,
    LEFT,
    RIGHT,
    BOTTOM,
    FULL,
}

internal data class FourSidedTextRun(
    val startOffset: Int,
    val endOffset: Int,
    val hasTrailingNewline: Boolean,
    val xLeftPx: Float,
    val xRightPx: Float,
    val maxRightPx: Float,
    val topPx: Float,
    val bottomPx: Float,
    val lineIndex: Int,
    val zone: WrapLineZone,
)

internal data class FourSidedGapSpanSpec(
    val startOffset: Int,
    val endOffset: Int,
    val isLeading: Boolean,
    val gapWidthPx: Int,
)

internal data class FourSidedVerticalSkipSpec(
    val anchorOffset: Int,
    val extraHeightPx: Int,
)

internal data class FourSidedWrapSolution(
    val runs: List<FourSidedTextRun>,
    val gapSpans: List<FourSidedGapSpanSpec>,
    val verticalSkips: List<FourSidedVerticalSkipSpec>,
    val totalTextBottomPx: Float,
)

private fun isAsciiWordChar(ch: Char): Boolean =
    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '\'' || ch == '-'

private const val NO_LINE_START_PUNCT: String = "，。！？；：、）》】”’」』.,!?;:)}"

private fun isNoLineStartPunct(ch: Char): Boolean = NO_LINE_START_PUNCT.indexOf(ch) >= 0

internal fun nextClusterEnd(text: String, index: Int): Int {
    if (index >= text.length) return text.length
    return if (
        Character.isHighSurrogate(text[index]) &&
        index + 1 < text.length &&
        Character.isLowSurrogate(text[index + 1])
    ) {
        index + 2
    } else {
        index + 1
    }
}

internal fun prevClusterStart(text: String, index: Int): Int {
    if (index <= 0) return 0
    val prev = index - 1
    return if (
        Character.isLowSurrogate(text[prev]) &&
        prev - 1 >= 0 &&
        Character.isHighSurrogate(text[prev - 1])
    ) {
        prev - 1
    } else {
        prev
    }
}

private data class FittedColumnSlice(
    val endOffset: Int,
    val nextCursor: Int,
    val spanLimitOffset: Int,
    val usedWidthPx: Float,
    val spanEndWidthPx: Float,
    val hitNewline: Boolean,
)

private fun sumAdvances(advances: FloatArray, start: Int, end: Int): Float {
    var acc = 0f
    val safeEnd = min(end, advances.size)
    for (k in max(0, start) until safeEnd) {
        val w = advances[k]
        if (w.isFinite() && w > 0f) acc += w
    }
    return acc
}

private fun fitSingleColumnSlice(
    text: String,
    charAdvancesPx: FloatArray,
    startIdx: Int,
    maxColWidthPx: Float,
    forceAtLeastOneCluster: Boolean,
): FittedColumnSlice {
    if (startIdx >= text.length) {
        return FittedColumnSlice(startIdx, startIdx, startIdx, 0f, 0f, false)
    }
    if (text[startIdx] == '\n') {
        return FittedColumnSlice(startIdx, startIdx + 1, startIdx, 0f, 0f, true)
    }

    val safeMaxW = maxColWidthPx.coerceAtLeast(1f)
    var i = startIdx
    var usedW = 0f

    while (i < text.length && text[i] != '\n') {
        val cEnd = nextClusterEnd(text, i)
        val cw = sumAdvances(charAdvancesPx, i, cEnd)
        if (usedW + cw > safeMaxW + 0.05f) {
            if (i == startIdx) {
                if (forceAtLeastOneCluster) {
                    usedW = cw
                    i = cEnd
                } else {
                    return FittedColumnSlice(startIdx, startIdx, startIdx, 0f, 0f, false)
                }
            }
            break
        }
        usedW += cw
        i = cEnd
    }

    if (i < text.length && text[i] == '\n') {
        return FittedColumnSlice(
            endOffset = i,
            nextCursor = i + 1,
            spanLimitOffset = i,
            usedWidthPx = usedW,
            spanEndWidthPx = usedW,
            hitNewline = true,
        )
    }
    if (i >= text.length) {
        return FittedColumnSlice(
            endOffset = i,
            nextCursor = i,
            spanLimitOffset = i,
            usedWidthPx = usedW,
            spanEndWidthPx = usedW,
            hitNewline = false,
        )
    }

    if (i > startIdx && isAsciiWordChar(text[i - 1]) && isAsciiWordChar(text[i])) {
        var wStart = i
        while (wStart > startIdx && isAsciiWordChar(text[wStart - 1])) {
            wStart--
        }
        if (wStart > startIdx) {
            i = wStart
            usedW = sumAdvances(charAdvancesPx, startIdx, i)
        } else if (!forceAtLeastOneCluster) {
            return FittedColumnSlice(startIdx, startIdx, startIdx, 0f, 0f, false)
        }
    } else if (i > startIdx && isNoLineStartPunct(text[i])) {
        val prev = prevClusterStart(text, i)
        if (prev > startIdx) {
            i = prev
            usedW = sumAdvances(charAdvancesPx, startIdx, i)
        }
    }

    var limit = i
    var limitW = usedW
    while (limit < text.length && text[limit] == ' ') {
        limitW += sumAdvances(charAdvancesPx, limit, limit + 1)
        limit++
    }
    if (limit < text.length && text[limit] == '\n') {
        return FittedColumnSlice(
            endOffset = i,
            nextCursor = limit + 1,
            spanLimitOffset = limit,
            usedWidthPx = usedW,
            spanEndWidthPx = limitW,
            hitNewline = true,
        )
    }
    return FittedColumnSlice(
        endOffset = i,
        nextCursor = limit,
        spanLimitOffset = limit,
        usedWidthPx = usedW,
        spanEndWidthPx = limitW,
        hitNewline = false,
    )
}

internal fun computeFourSidedTextLayout(
    text: String,
    charAdvancesPx: FloatArray,
    containerWidthPx: Float,
    lineHeightPx: Float,
    exclusion: FourSidedExclusionBox?,
): FourSidedWrapSolution = computeMultiImageFourSidedTextLayout(
    text = text,
    charAdvancesPx = charAdvancesPx,
    containerWidthPx = containerWidthPx,
    lineHeightPx = lineHeightPx,
    exclusions = listOfNotNull(exclusion),
    minSideColPx = 1f,
)

internal fun computeMultiImageFourSidedTextLayout(
    text: String,
    charAdvancesPx: FloatArray,
    containerWidthPx: Float,
    lineHeightPx: Float,
    exclusions: List<FourSidedExclusionBox>,
    minSideColPx: Float = 1f,
): FourSidedWrapSolution {
    val safeW = containerWidthPx.coerceAtLeast(1f)
    val safeLineH = lineHeightPx.coerceAtLeast(1f)
    val effMinCol = minSideColPx.coerceAtLeast(1f)
    val validExclusions = exclusions.filter { it.exBottomPx > it.exTopPx + 1f }

    if (text.isEmpty()) {
        var emptyTop = 0f
        var guard = 0
        while (guard++ < validExclusions.size + 4) {
            val scan = computeScanlineAvailableTextSlots(
                containerWidthPx = safeW,
                scanTopPx = emptyTop,
                scanBottomPx = emptyTop + safeLineH,
                exclusions = validExclusions,
                minSideColPx = effMinCol,
            )
            if (scan.slots.isEmpty()) {
                emptyTop = max(emptyTop + 1f, scan.blockingBottomPx)
            } else {
                break
            }
        }
        return FourSidedWrapSolution(
            runs = emptyList(),
            gapSpans = emptyList(),
            verticalSkips = emptyList(),
            totalTextBottomPx = emptyTop + safeLineH,
        )
    }

    val runs = ArrayList<FourSidedTextRun>()
    val gapSpans = ArrayList<FourSidedGapSpanSpec>()
    val verticalSkips = ArrayList<FourSidedVerticalSkipSpec>()

    var cursor = 0
    var topY = 0f
    var lineIdx = 0
    var trailingEmptyLine = false
    var safetyCounter = 0
    val maxLoops = text.length * 4 + validExclusions.size * 8 + 64

    while (cursor < text.length && safetyCounter++ < maxLoops) {
        val bottomY = topY + safeLineH
        val scan = computeScanlineAvailableTextSlots(
            containerWidthPx = safeW,
            scanTopPx = topY,
            scanBottomPx = bottomY,
            exclusions = validExclusions,
            minSideColPx = effMinCol,
        )

        if (!scan.hasAnyOverlappingBox) {
            val zone = when {
                validExclusions.isEmpty() -> WrapLineZone.FULL
                validExclusions.all { bottomY <= it.exTopPx + 1f } -> WrapLineZone.TOP
                else -> WrapLineZone.BOTTOM
            }
            val slice = fitSingleColumnSlice(
                text = text,
                charAdvancesPx = charAdvancesPx,
                startIdx = cursor,
                maxColWidthPx = safeW,
                forceAtLeastOneCluster = true,
            )
            runs.add(
                FourSidedTextRun(
                    startOffset = cursor,
                    endOffset = slice.endOffset,
                    hasTrailingNewline = slice.hitNewline,
                    xLeftPx = 0f,
                    xRightPx = slice.usedWidthPx.coerceAtMost(safeW),
                    maxRightPx = safeW,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = zone,
                )
            )
            trailingEmptyLine = slice.hitNewline && slice.nextCursor == text.length
            cursor = if (slice.nextCursor > cursor) slice.nextCursor else nextClusterEnd(text, cursor)
            topY += safeLineH
            lineIdx++
            continue
        }

        if (scan.slots.isEmpty()) {
            val blockedStartY = topY
            var nextY = max(topY + 1f, scan.blockingBottomPx)
            var skipGuard = 0
            while (skipGuard++ < validExclusions.size + 4) {
                val probeNext = computeScanlineAvailableTextSlots(
                    containerWidthPx = safeW,
                    scanTopPx = nextY,
                    scanBottomPx = nextY + safeLineH,
                    exclusions = validExclusions,
                    minSideColPx = effMinCol,
                )
                if (probeNext.slots.isEmpty()) {
                    nextY = max(nextY + 1f, probeNext.blockingBottomPx)
                } else {
                    break
                }
            }
            val skipPx = (nextY - blockedStartY).roundToInt().coerceAtLeast(1)
            verticalSkips.add(FourSidedVerticalSkipSpec(anchorOffset = cursor, extraHeightPx = skipPx))
            topY = nextY
            continue
        }

        // 1 or more available horizontal slots on this scanline!
        val slots = scan.slots
        var lineCursor = cursor
        var placedAnyOnLine = false
        var prevPlacedSpanPair: Pair<Int, Int>? = null
        var prevSlotEndX = 0f
        var lastPlacedSlotRightPx = safeW
        var stoppedEarlyBeforeRightEdge = false

        for (k in slots.indices) {
            if (lineCursor >= text.length) break
            val slot = slots[k]
            val zone = if (slot.leftPx <= 0.5f) WrapLineZone.LEFT else WrapLineZone.RIGHT
            val hasWiderLaterSlot = (k + 1 until slots.size).any { j -> slots[j].widthPx > slot.widthPx + 0.5f }
            val forceFirstCluster = !placedAnyOnLine && !hasWiderLaterSlot

            val slice = fitSingleColumnSlice(
                text = text,
                charAdvancesPx = charAdvancesPx,
                startIdx = lineCursor,
                maxColWidthPx = slot.widthPx,
                forceAtLeastOneCluster = forceFirstCluster,
            )

            if (slice.hitNewline && slice.endOffset == lineCursor) {
                if (prevPlacedSpanPair != null) {
                    val gapToSlot = (slot.leftPx - prevSlotEndX).roundToInt().coerceAtLeast(1)
                    gapSpans.add(
                        FourSidedGapSpanSpec(
                            startOffset = prevPlacedSpanPair.first,
                            endOffset = prevPlacedSpanPair.second,
                            isLeading = false,
                            gapWidthPx = gapToSlot,
                        )
                    )
                    prevPlacedSpanPair = null
                }
                runs.add(
                    FourSidedTextRun(
                        startOffset = lineCursor,
                        endOffset = lineCursor,
                        hasTrailingNewline = true,
                        xLeftPx = slot.leftPx,
                        xRightPx = slot.leftPx,
                        maxRightPx = slot.rightPx,
                        topPx = topY,
                        bottomPx = bottomY,
                        lineIndex = lineIdx,
                        zone = zone,
                    )
                )
                placedAnyOnLine = true
                lastPlacedSlotRightPx = safeW
                stoppedEarlyBeforeRightEdge = false
                trailingEmptyLine = slice.nextCursor == text.length
                lineCursor = slice.nextCursor
                break
            }

            if (slice.spanLimitOffset == lineCursor) {
                if (!placedAnyOnLine) {
                    continue
                } else {
                    stoppedEarlyBeforeRightEdge = true
                    break
                }
            }

            if (!placedAnyOnLine) {
                if (slot.leftPx > 0.5f && slice.endOffset > lineCursor) {
                    gapSpans.add(
                        FourSidedGapSpanSpec(
                            startOffset = lineCursor,
                            endOffset = nextClusterEnd(text, lineCursor),
                            isLeading = true,
                            gapWidthPx = slot.leftPx.roundToInt().coerceAtLeast(1),
                        )
                    )
                }
            } else if (prevPlacedSpanPair != null) {
                val gapToSlot = (slot.leftPx - prevSlotEndX).roundToInt().coerceAtLeast(1)
                gapSpans.add(
                    FourSidedGapSpanSpec(
                        startOffset = prevPlacedSpanPair.first,
                        endOffset = prevPlacedSpanPair.second,
                        isLeading = false,
                        gapWidthPx = gapToSlot,
                    )
                )
            }

            runs.add(
                FourSidedTextRun(
                    startOffset = lineCursor,
                    endOffset = slice.endOffset,
                    hasTrailingNewline = slice.hitNewline,
                    xLeftPx = slot.leftPx,
                    xRightPx = (slot.leftPx + slice.usedWidthPx).coerceAtMost(slot.rightPx),
                    maxRightPx = slot.rightPx,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = zone,
                )
            )

            placedAnyOnLine = true
            lastPlacedSlotRightPx = slot.rightPx
            val pStart = prevClusterStart(text, slice.spanLimitOffset).coerceAtLeast(lineCursor)
            prevPlacedSpanPair = pStart to slice.spanLimitOffset
            prevSlotEndX = slot.leftPx + slice.spanEndWidthPx
            trailingEmptyLine = slice.hitNewline && slice.nextCursor == text.length
            lineCursor = if (slice.nextCursor > lineCursor) slice.nextCursor else nextClusterEnd(text, lineCursor)

            if (slice.hitNewline || lineCursor >= text.length) {
                prevPlacedSpanPair = null
                stoppedEarlyBeforeRightEdge = false
                break
            }
        }

        if (!placedAnyOnLine) {
            lineCursor = nextClusterEnd(text, cursor)
            trailingEmptyLine = false
        } else if (
            prevPlacedSpanPair != null &&
            lineCursor < text.length &&
            (stoppedEarlyBeforeRightEdge || lastPlacedSlotRightPx < safeW - 0.5f)
        ) {
            val gapToLineEnd = (safeW - 1f - prevSlotEndX).roundToInt().coerceAtLeast(1)
            gapSpans.add(
                FourSidedGapSpanSpec(
                    startOffset = prevPlacedSpanPair.first,
                    endOffset = prevPlacedSpanPair.second,
                    isLeading = false,
                    gapWidthPx = gapToLineEnd,
                )
            )
        }

        cursor = lineCursor
        topY += safeLineH
        lineIdx++
    }

    if (trailingEmptyLine) {
        topY += safeLineH
    }

    return FourSidedWrapSolution(
        runs = runs,
        gapSpans = gapSpans,
        verticalSkips = verticalSkips,
        totalTextBottomPx = topY.coerceAtLeast(safeLineH),
    )
}

internal fun computeParagraphNaturalBottomsPxFromSolution(
    text: String,
    lineHeightPx: Float,
    solution: FourSidedWrapSolution,
): List<Float> {
    if (text.isEmpty()) return emptyList()
    val safeLineH = lineHeightPx.coerceAtLeast(1f)
    val parts = text.split('\n')
    val out = ArrayList<Float>(parts.size)
    var charStart = 0
    for (pIdx in parts.indices) {
        val partLen = parts[pIdx].length
        val charEnd = charStart + partLen
        var matchedBottom = -1f
        for (run in solution.runs) {
            if (run.startOffset in charStart..charEnd) {
                matchedBottom = max(matchedBottom, run.bottomPx)
            }
        }
        if (matchedBottom < 0f) {
            val prevBottom = out.lastOrNull() ?: (solution.runs.lastOrNull()?.bottomPx ?: 0f)
            matchedBottom = prevBottom + safeLineH
        }
        out.add(matchedBottom)
        charStart = charEnd + 1
    }
    return out
}

internal fun verifyMonotonicCursorOffsetMapping(
    mapping: OffsetMapping,
    originalLength: Int,
    transformedLength: Int = originalLength,
): Boolean {
    var prevT = 0
    for (orig in 0..originalLength) {
        val mapped = mapping.originalToTransformed(orig)
        if (mapped < prevT || mapped !in 0..transformedLength) return false
        prevT = mapped
    }
    var prevO = 0
    for (trans in 0..transformedLength) {
        val mapped = mapping.transformedToOriginal(trans)
        if (mapped < prevO || mapped !in 0..originalLength) return false
        prevO = mapped
    }
    return true
}

internal fun mapOriginalCursorOffsetToVisualPoint(
    text: String,
    charAdvancesPx: FloatArray,
    solution: FourSidedWrapSolution,
    offset: Int,
): Pair<Float, Float> {
    val clamped = offset.coerceIn(0, text.length)
    if (solution.runs.isEmpty()) return 0f to 0f
    for (run in solution.runs) {
        if (clamped in run.startOffset..run.endOffset) {
            val dx = sumAdvances(charAdvancesPx, run.startOffset, clamped)
            return (run.xLeftPx + dx).coerceAtMost(run.maxRightPx) to run.topPx
        }
    }
    val last = solution.runs.last()
    return if (last.hasTrailingNewline && clamped > last.endOffset) {
        0f to last.bottomPx
    } else {
        last.xRightPx to last.topPx
    }
}

// ---- Android Native EditText Spans for 60-120fps Zero-Mutation Multi-Image 4-Sided Reflow ----

private interface FourSidedWrapMarkerSpan

private class CombinedGapReplacementSpan(
    val leadingGapPx: Int,
    val trailingGapPx: Int,
) : ReplacementSpan(), FourSidedWrapMarkerSpan {
    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        if (fm != null) {
            paint.getFontMetricsInt(fm)
        }
        val charW = paint.measureText(text, start, end)
        return (leadingGapPx + charW + trailingGapPx).roundToInt().coerceAtLeast(0)
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val isAllSpaces = (start until end).all { text[it] == ' ' }
        if (!isAllSpaces) {
            canvas.drawText(text, start, end, x + leadingGapPx.toFloat(), y.toFloat(), paint)
        }
    }
}

private class PerParagraphFlushLeftMarginSpan(
    val marginLines: Int,
    val marginWidthPx: Int,
) : LeadingMarginSpan.LeadingMarginSpan2, FourSidedWrapMarkerSpan {
    override fun getLeadingMargin(first: Boolean): Int = if (first) marginWidthPx else 0
    override fun getLeadingMarginLineCount(): Int = marginLines
    override fun drawLeadingMargin(
        c: Canvas?,
        p: Paint?,
        x: Int,
        dir: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence?,
        start: Int,
        end: Int,
        first: Boolean,
        layout: Layout?,
    ) = Unit
}

private class VerticalSkipLineHeightSpan(
    val anchorEndOffset: Int,
    val extraDescentPx: Int,
) : LineHeightSpan, FourSidedWrapMarkerSpan {
    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: Paint.FontMetricsInt,
    ) {
        if (anchorEndOffset in (start + 1)..end && extraDescentPx > 0) {
            fm.descent += extraDescentPx
            fm.bottom += extraDescentPx
        }
    }
}

private data class CombinedClusterGapSpec(
    val startOffset: Int,
    val endOffset: Int,
    var leadingGapPx: Int = 0,
    var trailingGapPx: Int = 0,
)

private class FourSidedWrapEditText(context: Context) : EditText(context) {
    private val constructed: Boolean = true
    var suppressCallbacks: Boolean = false
    var onFieldChanged: ((TextFieldValue) -> Unit)? = null
    var onFocusGained: (() -> Unit)? = null
    var onMeasuredTextBottomChanged: ((Int) -> Unit)? = null
    var onParagraphNaturalBottomsChanged: ((List<Int>) -> Unit)? = null

    private var activeExclusions: List<FourSidedExclusionBox> = emptyList()
    private var activeMinSideColPx: Float = 28f
    private var targetLineHeightPx: Float = 0f
    private var lastAppliedSignature: String = ""
    private var lastReportedTextBottomPx: Int = -1
    private var lastReportedParaBottoms: List<Int> = emptyList()

    init {
        background = null
        setPadding(0, 0, 0, 0)
        gravity = Gravity.TOP or Gravity.START
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        includeFontPadding = false
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI

        setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                onFocusGained?.invoke()
            }
        }

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressCallbacks || s == null) return
                refreshWrapSpans(force = false)
                emitCurrentFieldValue()
            }
        })
    }

    fun emitCurrentFieldValue() {
        if (!constructed || suppressCallbacks) return
        val ed = editableText ?: return
        val str = ed.toString()
        val sStart = selectionStart.coerceIn(0, str.length)
        val sEnd = selectionEnd.coerceIn(0, str.length)
        val cStart = BaseInputConnection.getComposingSpanStart(ed)
        val cEnd = BaseInputConnection.getComposingSpanEnd(ed)
        val comp = if (cStart in 0 until cEnd && cEnd <= str.length) {
            TextRange(cStart, cEnd)
        } else {
            null
        }
        onFieldChanged?.invoke(
            TextFieldValue(
                text = str,
                selection = TextRange(sStart, sEnd),
                composition = comp,
            )
        )
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!constructed || suppressCallbacks) return
        emitCurrentFieldValue()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && w > 0) {
            refreshWrapSpans(force = true)
        }
        reportActualLayoutMetrics()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        reportActualLayoutMetrics()
    }

    private fun reportActualLayoutMetrics() {
        val lay = layout ?: return
        val lineCount = lay.lineCount
        val raw = text?.toString().orEmpty()
        val bottomPx = if (raw.isEmpty() || lineCount <= 0) {
            paddingTop
        } else {
            paddingTop + lay.getLineBottom(lineCount - 1)
        }
        if (bottomPx != lastReportedTextBottomPx) {
            lastReportedTextBottomPx = bottomPx
            onMeasuredTextBottomChanged?.invoke(bottomPx)
        }

        val paraBottoms = if (raw.isEmpty() || lineCount <= 0) {
            emptyList()
        } else {
            val baseLineH = (if (targetLineHeightPx > 1f) targetLineHeightPx else lineHeight.toFloat().coerceAtLeast(24f)).roundToInt()
            val parts = raw.split('\n')
            val res = ArrayList<Int>(parts.size)
            var offsetCursor = 0
            for (part in parts) {
                val endOff = (offsetCursor + part.length).coerceIn(0, raw.length)
                val endLine = lay.getLineForOffset(endOff).coerceIn(0, lineCount - 1)
                val natBot = paddingTop + lay.getLineTop(endLine) + baseLineH
                res.add(natBot)
                offsetCursor += part.length + 1
            }
            res
        }
        if (paraBottoms != lastReportedParaBottoms) {
            lastReportedParaBottoms = paraBottoms
            onParagraphNaturalBottomsChanged?.invoke(paraBottoms)
        }
    }

    fun updateTypography(
        fontSizeSp: Float,
        lineHeightPx: Float,
        textColorArgb: Int,
        hintColorArgb: Int,
        accentArgb: Int,
        highlightArgb: Int,
        minSideColPx: Float,
    ) {
        val targetPxSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics)
        if (abs(textSize - targetPxSize) > 0.25f) {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
        }
        val fm = paint.fontMetricsInt
        val naturalLineH = (fm.descent - fm.ascent).coerceAtLeast(1)
        val extraAdd = (lineHeightPx - naturalLineH).coerceAtLeast(0f)
        if (abs(lineSpacingExtra - extraAdd) > 0.5f) {
            setLineSpacing(extraAdd, 1f)
        }
        targetLineHeightPx = max(lineHeightPx, naturalLineH.toFloat())
        activeMinSideColPx = minSideColPx.coerceAtLeast(1f)
        if (currentTextColor != textColorArgb) {
            setTextColor(textColorArgb)
        }
        setHintTextColor(hintColorArgb)
        highlightColor = highlightArgb
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            textCursorDrawable?.mutate()?.setTint(accentArgb)
        }
    }

    fun updateExclusionBoxes(nextExclusions: List<FourSidedExclusionBox>) {
        if (activeExclusions == nextExclusions) return
        activeExclusions = nextExclusions
        refreshWrapSpans(force = false)
    }

    private fun clearAllMarkerSpans(editable: Editable) {
        val existing = editable.getSpans(0, editable.length, FourSidedWrapMarkerSpan::class.java)
        for (sp in existing) {
            editable.removeSpan(sp)
        }
    }

    fun refreshWrapSpans(force: Boolean) {
        val editable = editableText ?: return
        val totalWidthPx = width
        val validExclusions = activeExclusions.filter { it.exBottomPx > it.exTopPx + 1f }
        val lineH = if (targetLineHeightPx > 1f) targetLineHeightPx else lineHeight.toFloat().coerceAtLeast(24f)
        val minColPx = activeMinSideColPx.coerceAtLeast(1f)

        val prevSuppress = suppressCallbacks
        suppressCallbacks = true
        try {
            if (validExclusions.isEmpty() || totalWidthPx <= 40) {
                if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
                    setPadding(0, 0, 0, 0)
                }
                if (lastAppliedSignature.isNotEmpty() || force) {
                    clearAllMarkerSpans(editable)
                    lastAppliedSignature = ""
                }
                post { reportActualLayoutMetrics() }
                return
            }

            // Compute top vertical skip padding if 1 or more full-width obstacles sit right at y == 0
            var topBlockedY = 0f
            var topGuard = 0
            while (topGuard++ < validExclusions.size + 4) {
                val topScan = computeScanlineAvailableTextSlots(
                    containerWidthPx = totalWidthPx.toFloat(),
                    scanTopPx = topBlockedY,
                    scanBottomPx = topBlockedY + lineH,
                    exclusions = validExclusions,
                    minSideColPx = minColPx,
                )
                if (topScan.slots.isEmpty()) {
                    topBlockedY = max(topBlockedY + 1f, topScan.blockingBottomPx)
                } else {
                    break
                }
            }
            val topPadPx = topBlockedY.roundToInt().coerceAtLeast(0)

            if (editable.isEmpty()) {
                val firstOpenScan = computeScanlineAvailableTextSlots(
                    containerWidthPx = totalWidthPx.toFloat(),
                    scanTopPx = topPadPx.toFloat(),
                    scanBottomPx = topPadPx + lineH,
                    exclusions = validExclusions,
                    minSideColPx = minColPx,
                )
                val emptyPadLeft = firstOpenScan.slots.firstOrNull()?.leftPx?.roundToInt()
                    ?.coerceIn(0, (totalWidthPx - minColPx.roundToInt()).coerceAtLeast(0))
                    ?: 0
                if (paddingLeft != emptyPadLeft || paddingTop != topPadPx) {
                    setPadding(emptyPadLeft, topPadPx, 0, 0)
                }
                if (lastAppliedSignature.isNotEmpty() || force) {
                    clearAllMarkerSpans(editable)
                    lastAppliedSignature = ""
                }
                post { reportActualLayoutMetrics() }
                return
            }

            if (paddingLeft != 0 || paddingTop != topPadPx) {
                setPadding(0, topPadPx, 0, 0)
            }

            // Shift remaining exclusions into StaticLayout's local coordinate space (after topPadPx)
            val localExclusions = validExclusions.mapNotNull { b ->
                val shiftedBottom = b.exBottomPx - topPadPx
                if (shiftedBottom <= 1f) {
                    null
                } else {
                    b.copy(
                        exTopPx = (b.exTopPx - topPadPx).coerceAtLeast(0f),
                        exBottomPx = shiftedBottom,
                    )
                }
            }

            if (localExclusions.isEmpty()) {
                if (lastAppliedSignature.isNotEmpty() || force) {
                    clearAllMarkerSpans(editable)
                    lastAppliedSignature = ""
                }
                post { reportActualLayoutMetrics() }
                return
            }

            val raw = editable.toString()

            // Fast native LeadingMarginSpan2 path for single flush-left image at y == 0 with single paragraph
            if (localExclusions.size == 1) {
                val singleEx = localExclusions[0]
                if (
                    singleEx.exTopPx <= 1f &&
                    !singleEx.hasLeftColumn &&
                    singleEx.hasRightColumn &&
                    '\n' !in raw
                ) {
                    val marginLines = ceil(singleEx.exBottomPx / lineH).toInt().coerceAtLeast(1)
                    val marginW = singleEx.exRightPx.roundToInt().coerceAtLeast(1)
                    val sig = "LM2:$topPadPx:$marginLines:$marginW:${raw.length}"
                    if (force || sig != lastAppliedSignature) {
                        clearAllMarkerSpans(editable)
                        editable.setSpan(
                            PerParagraphFlushLeftMarginSpan(marginLines, marginW),
                            0,
                            editable.length,
                            Spanned.SPAN_INCLUSIVE_INCLUSIVE,
                        )
                        lastAppliedSignature = sig
                    }
                    post { reportActualLayoutMetrics() }
                    return
                }
            }

            val combinedGaps = ArrayList<CombinedClusterGapSpec>()
            val verticalSkips = ArrayList<FourSidedVerticalSkipSpec>()
            val appliedSkipAnchors = HashSet<Int>()
            val maxExBottomPx = localExclusions.maxOf { it.exBottomPx }

            val scratch = SpannableStringBuilder(raw)
            fun buildProbeLayout(): StaticLayout =
                StaticLayout.Builder.obtain(scratch, 0, scratch.length, paint, totalWidthPx)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
                    .setIncludePad(includeFontPadding)
                    .build()

            var probe = buildProbeLayout()
            var line = 0
            var guard = 0
            val maxLineProbes = raw.length * 2 + localExclusions.size * 8 + 64

            while (line < probe.lineCount && guard++ < maxLineProbes) {
                val lTop = probe.getLineTop(line).toFloat()
                val lBot = probe.getLineBottom(line).toFloat()
                if (lTop >= maxExBottomPx - 1f) {
                    break
                }
                val scan = computeScanlineAvailableTextSlots(
                    containerWidthPx = totalWidthPx.toFloat(),
                    scanTopPx = lTop,
                    scanBottomPx = lBot,
                    exclusions = localExclusions,
                    minSideColPx = minColPx,
                )
                if (!scan.hasAnyOverlappingBox) {
                    line++
                    continue
                }

                val lStart = probe.getLineStart(line)
                val lEnd = probe.getLineEnd(line)
                val lVisEnd = if (lEnd > lStart && raw[lEnd - 1] == '\n') lEnd - 1 else lEnd

                // 0 available horizontal slots -> jump cleanly below blocking obstacle(s)
                if (scan.slots.isEmpty()) {
                    var unblockedY = max(lTop + 1f, scan.blockingBottomPx)
                    var skipGuard = 0
                    while (skipGuard++ < localExclusions.size + 4) {
                        val nextScan = computeScanlineAvailableTextSlots(
                            containerWidthPx = totalWidthPx.toFloat(),
                            scanTopPx = unblockedY,
                            scanBottomPx = unblockedY + lineH,
                            exclusions = localExclusions,
                            minSideColPx = minColPx,
                        )
                        if (nextScan.slots.isEmpty()) {
                            unblockedY = max(unblockedY + 1f, nextScan.blockingBottomPx)
                        } else {
                            break
                        }
                    }
                    if (lStart > 0 && appliedSkipAnchors.add(lStart)) {
                        val skipPx = (unblockedY - lTop).roundToInt().coerceAtLeast(1)
                        val pStart = prevClusterStart(raw, lStart)
                        verticalSkips.add(FourSidedVerticalSkipSpec(anchorOffset = lStart, extraHeightPx = skipPx))
                        scratch.setSpan(
                            VerticalSkipLineHeightSpan(lStart, skipPx),
                            pStart,
                            lStart,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        probe = buildProbeLayout()
                        // Re-evaluate this same line index at its new unblockedY position!
                        continue
                    } else {
                        line++
                        continue
                    }
                }

                if (lVisEnd <= lStart) {
                    line++
                    continue
                }

                // Fit raw[lStart .. lVisEnd) across 1..K horizontal slots on this scanline!
                val slots = scan.slots
                val lineSpecs = LinkedHashMap<Pair<Int, Int>, CombinedClusterGapSpec>()
                fun getOrCreateSpec(s: Int, e: Int): CombinedClusterGapSpec =
                    lineSpecs.getOrPut(s to e) { CombinedClusterGapSpec(s, e) }

                var curIdx = lStart
                var placedAny = false
                var prevSpanRange: Pair<Int, Int>? = null
                var prevSlotEndX = 0f
                var lastPlacedRightPx = totalWidthPx.toFloat()
                var stoppedEarly = false

                for (k in slots.indices) {
                    if (curIdx >= lVisEnd) break
                    val slot = slots[k]
                    val slotW = slot.widthPx.coerceAtLeast(1f)
                    val hasWiderLater = (k + 1 until slots.size).any { j -> slots[j].widthPx > slotW + 0.5f }
                    val forceOne = !placedAny && !hasWiderLater

                    var splitIdx = curIdx
                    while (splitIdx < lVisEnd) {
                        val cEnd = nextClusterEnd(raw, splitIdx).coerceAtMost(lVisEnd)
                        val adv = paint.measureText(raw, curIdx, cEnd)
                        if (adv > slotW + 0.05f) {
                            break
                        }
                        splitIdx = cEnd
                    }

                    if (splitIdx > curIdx && splitIdx < lVisEnd) {
                        if (isAsciiWordChar(raw[splitIdx - 1]) && isAsciiWordChar(raw[splitIdx])) {
                            var wStart = splitIdx
                            while (wStart > curIdx && isAsciiWordChar(raw[wStart - 1])) {
                                wStart--
                            }
                            if (wStart > curIdx) {
                                splitIdx = wStart
                            } else if (!forceOne) {
                                splitIdx = curIdx
                            }
                        } else if (isNoLineStartPunct(raw[splitIdx])) {
                            val prev = prevClusterStart(raw, splitIdx)
                            if (prev > curIdx) {
                                splitIdx = prev
                            }
                        }
                    }

                    if (splitIdx <= curIdx) {
                        if (forceOne) {
                            splitIdx = nextClusterEnd(raw, curIdx).coerceAtMost(lVisEnd)
                        } else if (!placedAny) {
                            continue
                        } else {
                            stoppedEarly = true
                            break
                        }
                    }

                    if (!placedAny) {
                        if (slot.leftPx > 0.5f) {
                            val firstEnd = nextClusterEnd(raw, curIdx).coerceAtMost(lVisEnd)
                            val leadW = slot.leftPx.roundToInt().coerceAtLeast(1)
                            getOrCreateSpec(curIdx, firstEnd).leadingGapPx += leadW
                        }
                    } else if (prevSpanRange != null) {
                        val bridgeW = (slot.leftPx - prevSlotEndX).roundToInt().coerceAtLeast(1)
                        getOrCreateSpec(prevSpanRange.first, prevSpanRange.second).trailingGapPx += bridgeW
                    }

                    var spanLimit = splitIdx
                    while (spanLimit < lVisEnd && raw[spanLimit] == ' ') {
                        spanLimit++
                    }

                    val usedPlusSpacesW = paint.measureText(raw, curIdx, spanLimit)
                    val pStart = prevClusterStart(raw, spanLimit).coerceAtLeast(curIdx)
                    placedAny = true
                    lastPlacedRightPx = slot.rightPx
                    prevSpanRange = pStart to spanLimit
                    prevSlotEndX = slot.leftPx + usedPlusSpacesW
                    curIdx = spanLimit
                }

                val hasRemainingTextBeforeParagraphEnd =
                    curIdx < lVisEnd || (lEnd < raw.length && raw[lEnd - 1] != '\n')
                if (
                    placedAny &&
                    prevSpanRange != null &&
                    hasRemainingTextBeforeParagraphEnd &&
                    (stoppedEarly || lastPlacedRightPx < totalWidthPx - 0.5f)
                ) {
                    val wrapToEndW = (totalWidthPx - 1f - prevSlotEndX).roundToInt().coerceAtLeast(1)
                    getOrCreateSpec(prevSpanRange.first, prevSpanRange.second).trailingGapPx += wrapToEndW
                }

                if (lineSpecs.isNotEmpty()) {
                    for (spec in lineSpecs.values) {
                        if (spec.startOffset in 0 until spec.endOffset && spec.endOffset <= scratch.length) {
                            combinedGaps.add(spec)
                            scratch.setSpan(
                                CombinedGapReplacementSpan(spec.leadingGapPx, spec.trailingGapPx),
                                spec.startOffset,
                                spec.endOffset,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                    }
                    probe = buildProbeLayout()
                }
                line++
            }

            val sig = buildString {
                append("MG:").append(topPadPx).append(':')
                for (g in combinedGaps) {
                    append(g.startOffset).append('-').append(g.endOffset)
                        .append(':').append(g.leadingGapPx)
                        .append(':').append(g.trailingGapPx).append(';')
                }
                for (v in verticalSkips) {
                    append('V').append(v.anchorOffset).append(':').append(v.extraHeightPx).append(';')
                }
            }

            if (force || sig != lastAppliedSignature) {
                clearAllMarkerSpans(editable)
                for (g in combinedGaps) {
                    if (
                        g.startOffset in 0 until g.endOffset &&
                        g.endOffset <= editable.length &&
                        (g.leadingGapPx > 0 || g.trailingGapPx > 0)
                    ) {
                        editable.setSpan(
                            CombinedGapReplacementSpan(g.leadingGapPx, g.trailingGapPx),
                            g.startOffset,
                            g.endOffset,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                }
                for (v in verticalSkips) {
                    if (v.anchorOffset in 1..editable.length && v.extraHeightPx > 0) {
                        val pStart = prevClusterStart(raw, v.anchorOffset)
                        editable.setSpan(
                            VerticalSkipLineHeightSpan(v.anchorOffset, v.extraHeightPx),
                            pStart,
                            v.anchorOffset,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                }
                lastAppliedSignature = sig
            }
            post { reportActualLayoutMetrics() }
        } finally {
            suppressCallbacks = prevSuppress
        }
    }
}

@Composable
internal fun FourSidedWrappedTextEditor(
    value: TextFieldValue,
    exclusionBox: FourSidedExclusionBox? = null,
    exclusionBoxes: List<FourSidedExclusionBox> = listOfNotNull(exclusionBox),
    isImageSelected: Boolean,
    minHeightDp: Dp,
    placeholderText: String = "输入内容…",
    focusRequester: FocusRequester? = null,
    requestFocusKey: Long = -1L,
    onRequestFocusConsumed: (() -> Unit)? = null,
    onValueChange: (TextFieldValue) -> Unit,
    onFocused: () -> Unit,
    onActualTextHeightDpChanged: (Float) -> Unit,
    onParagraphNaturalBottomsDpChanged: ((List<Float>) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current
    val bodyStyle = MaterialTheme.typography.bodyLarge
    val fontSizeSp = if (bodyStyle.fontSize != TextUnit.Unspecified) bodyStyle.fontSize.value else 16f
    val lineHeightPx = with(density) { 24.sp.toPx() }
    val minSideColPx = with(density) { FOUR_SIDED_MIN_SIDE_COL_DP.toDpIfNeeded(density) }
    val minHeightPx = with(density) { minHeightDp.roundToPx() }
    val textColorArgb = colors.textPrimary.toArgb()
    val hintColorArgb = colors.textMuted.toArgb()
    val accentArgb = colors.accent.toArgb()
    val highlightArgb = colors.accent.copy(alpha = 0.28f).toArgb()

    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnFocused by rememberUpdatedState(onFocused)
    val latestOnTextHeightDp by rememberUpdatedState(onActualTextHeightDpChanged)
    val latestOnParaBottomsDp by rememberUpdatedState(onParagraphNaturalBottomsDpChanged)
    val latestOnFocusConsumed by rememberUpdatedState(onRequestFocusConsumed)

    AndroidView(
        factory = { ctx ->
            FourSidedWrapEditText(ctx).apply {
                hint = placeholderText
                onFieldChanged = { nextField -> latestOnValueChange(nextField) }
                onFocusGained = { latestOnFocused() }
                onMeasuredTextBottomChanged = { bottomPx ->
                    latestOnTextHeightDp(bottomPx / resources.displayMetrics.density)
                }
                onParagraphNaturalBottomsChanged = { bottomsPx ->
                    val d = resources.displayMetrics.density
                    latestOnParaBottomsDp?.invoke(bottomsPx.map { it / d })
                }
            }
        },
        update = { editText ->
            if (editText.hint?.toString() != placeholderText) {
                editText.hint = placeholderText
            }
            editText.onFieldChanged = { nextField -> latestOnValueChange(nextField) }
            editText.onFocusGained = { latestOnFocused() }
            editText.onMeasuredTextBottomChanged = { bottomPx ->
                latestOnTextHeightDp(bottomPx / editText.resources.displayMetrics.density)
            }
            editText.onParagraphNaturalBottomsChanged = { bottomsPx ->
                val d = editText.resources.displayMetrics.density
                latestOnParaBottomsDp?.invoke(bottomsPx.map { it / d })
            }
            editText.updateTypography(
                fontSizeSp = fontSizeSp,
                lineHeightPx = lineHeightPx,
                textColorArgb = textColorArgb,
                hintColorArgb = hintColorArgb,
                accentArgb = accentArgb,
                highlightArgb = highlightArgb,
                minSideColPx = minSideColPx,
            )
            if (editText.minHeight != minHeightPx) {
                editText.minHeight = minHeightPx
            }
            if (isImageSelected && editText.hasFocus()) {
                editText.clearFocus()
            } else if (requestFocusKey > 0L) {
                editText.post {
                    editText.requestFocus()
                }
                latestOnFocusConsumed?.invoke()
            }

            val currentStr = editText.text?.toString().orEmpty()
            if (currentStr != value.text) {
                editText.suppressCallbacks = true
                try {
                    editText.setText(value.text)
                    val sStart = value.selection.start.coerceIn(0, value.text.length)
                    val sEnd = value.selection.end.coerceIn(0, value.text.length)
                    editText.setSelection(sStart, sEnd)
                } finally {
                    editText.suppressCallbacks = false
                }
                editText.refreshWrapSpans(force = true)
            } else if (!editText.hasFocus()) {
                val cStart = BaseInputConnection.getComposingSpanStart(editText.editableText)
                if (cStart < 0) {
                    val sStart = value.selection.start.coerceIn(0, currentStr.length)
                    val sEnd = value.selection.end.coerceIn(0, currentStr.length)
                    if (editText.selectionStart != sStart || editText.selectionEnd != sEnd) {
                        editText.suppressCallbacks = true
                        try {
                            editText.setSelection(sStart, sEnd)
                        } finally {
                            editText.suppressCallbacks = false
                        }
                    }
                }
            }

            editText.updateExclusionBoxes(exclusionBoxes)
        },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeightDp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
    )
}

private fun Float.toDpIfNeeded(density: androidx.compose.ui.unit.Density): Float =
    this * density.density

@Composable
internal fun FourSidedWrappedPreviewText(
    annotatedText: AnnotatedString,
    style: TextStyle,
    textColor: Color,
    containerWidthPx: Float,
    exclusionBox: FourSidedExclusionBox? = null,
    exclusionBoxes: List<FourSidedExclusionBox> = listOfNotNull(exclusionBox),
    minHeightDp: Dp,
    onOpenWikiLink: ((String) -> Unit)?,
    onFallbackClick: (() -> Unit)?,
    onTextBottomDpChanged: ((Float) -> Unit)? = null,
    onParagraphNaturalBottomsDpChanged: ((List<Float>) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val lineHeightPx = with(density) { 24.sp.toPx() }
    val minSideColPx = FOUR_SIDED_MIN_SIDE_COL_DP * density.density
    val effectiveStyle = style.copy(lineHeight = 24.sp)

    val solution = remember(annotatedText, effectiveStyle, containerWidthPx, exclusionBoxes, lineHeightPx, minSideColPx) {
        if (annotatedText.isEmpty() || containerWidthPx <= 40f) {
            computeMultiImageFourSidedTextLayout(
                text = "",
                charAdvancesPx = FloatArray(0),
                containerWidthPx = containerWidthPx.coerceAtLeast(1f),
                lineHeightPx = lineHeightPx,
                exclusions = exclusionBoxes,
                minSideColPx = minSideColPx,
            )
        } else {
            val raw = annotatedText.text
            val singleLineAnnotated = AnnotatedString(
                text = raw.replace('\n', ' '),
                spanStyles = annotatedText.spanStyles,
            )
            val measured = textMeasurer.measure(
                text = singleLineAnnotated,
                style = effectiveStyle,
                softWrap = false,
                maxLines = 1,
            )
            val advances = FloatArray(raw.length) { i ->
                if (raw[i] == '\n') {
                    0f
                } else {
                    measured.getBoundingBox(i).width.coerceAtLeast(0f)
                }
            }
            computeMultiImageFourSidedTextLayout(
                text = raw,
                charAdvancesPx = advances,
                containerWidthPx = containerWidthPx,
                lineHeightPx = lineHeightPx,
                exclusions = exclusionBoxes,
                minSideColPx = minSideColPx,
            )
        }
    }

    val totalTextHeightDp = with(density) { solution.totalTextBottomPx.toDp() }
    val paraBottomsDp = remember(annotatedText.text, lineHeightPx, solution, density.density) {
        val pxList = computeParagraphNaturalBottomsPxFromSolution(annotatedText.text, lineHeightPx, solution)
        pxList.map { it / density.density }
    }
    LaunchedEffect(totalTextHeightDp.value) {
        onTextBottomDpChanged?.invoke(totalTextHeightDp.value)
    }
    LaunchedEffect(paraBottomsDp) {
        onParagraphNaturalBottomsDpChanged?.invoke(paraBottomsDp)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = maxOf(minHeightDp, totalTextHeightDp)),
    ) {
        for (run in solution.runs) {
            if (run.endOffset > run.startOffset) {
                val slice = annotatedText.subSequence(run.startOffset, run.endOffset)
                val bandWidthDp = with(density) { (run.maxRightPx - run.xLeftPx).coerceAtLeast(1f).toDp() }
                WikiLinkAnnotatedText(
                    text = slice,
                    style = effectiveStyle,
                    color = textColor,
                    onOpenWikiLink = onOpenWikiLink,
                    onFallbackClick = onFallbackClick,
                    modifier = Modifier
                        .offset { IntOffset(run.xLeftPx.roundToInt(), run.topPx.roundToInt()) }
                        .width(bandWidthDp),
                )
            }
        }
    }
}
