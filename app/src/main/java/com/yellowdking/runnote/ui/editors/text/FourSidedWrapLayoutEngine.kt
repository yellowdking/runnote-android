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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.ui.text.TextRange
import com.yellowdking.runnote.ui.theme.RunNoteTheme

internal const val FOUR_SIDED_WRAP_GAP_X_DP: Float = 12f
internal const val FOUR_SIDED_WRAP_GAP_Y_DP: Float = 4f
internal const val FOUR_SIDED_MIN_SIDE_COL_DP: Float = 48f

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
): FourSidedWrapSolution {
    val safeW = containerWidthPx.coerceAtLeast(1f)
    val safeLineH = lineHeightPx.coerceAtLeast(1f)
    if (text.isEmpty()) {
        val emptyTop = if (
            exclusion != null &&
            !exclusion.hasLeftColumn &&
            !exclusion.hasRightColumn &&
            exclusion.exTopPx <= 1f
        ) {
            exclusion.exBottomPx
        } else {
            0f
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
    val maxLoops = text.length * 4 + 32

    while (cursor < text.length && safetyCounter++ < maxLoops) {
        val bottomY = topY + safeLineH
        val overlapsY = exclusion != null &&
            exclusion.exBottomPx > exclusion.exTopPx + 1f &&
            bottomY > exclusion.exTopPx + 1f &&
            topY < exclusion.exBottomPx - 1f

        if (exclusion == null || !overlapsY) {
            val zone = when {
                exclusion == null -> WrapLineZone.FULL
                bottomY <= exclusion.exTopPx + 1f -> WrapLineZone.TOP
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

        if (!exclusion.hasLeftColumn && !exclusion.hasRightColumn) {
            val skipPx = (exclusion.exBottomPx - topY).roundToInt().coerceAtLeast(1)
            verticalSkips.add(FourSidedVerticalSkipSpec(anchorOffset = cursor, extraHeightPx = skipPx))
            topY = exclusion.exBottomPx
            continue
        }

        if (!exclusion.hasLeftColumn && exclusion.hasRightColumn) {
            val rightW = (safeW - exclusion.exRightPx).coerceAtLeast(1f)
            val slice = fitSingleColumnSlice(
                text = text,
                charAdvancesPx = charAdvancesPx,
                startIdx = cursor,
                maxColWidthPx = rightW,
                forceAtLeastOneCluster = true,
            )
            if (slice.endOffset > cursor) {
                gapSpans.add(
                    FourSidedGapSpanSpec(
                        startOffset = cursor,
                        endOffset = nextClusterEnd(text, cursor),
                        isLeading = true,
                        gapWidthPx = exclusion.exRightPx.roundToInt().coerceAtLeast(1),
                    )
                )
            }
            runs.add(
                FourSidedTextRun(
                    startOffset = cursor,
                    endOffset = slice.endOffset,
                    hasTrailingNewline = slice.hitNewline,
                    xLeftPx = exclusion.exRightPx,
                    xRightPx = (exclusion.exRightPx + slice.usedWidthPx).coerceAtMost(safeW),
                    maxRightPx = safeW,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = WrapLineZone.RIGHT,
                )
            )
            trailingEmptyLine = slice.hitNewline && slice.nextCursor == text.length
            cursor = if (slice.nextCursor > cursor) slice.nextCursor else nextClusterEnd(text, cursor)
            topY += safeLineH
            lineIdx++
            continue
        }

        if (exclusion.hasLeftColumn && !exclusion.hasRightColumn) {
            val leftW = exclusion.exLeftPx.coerceAtLeast(1f)
            val slice = fitSingleColumnSlice(
                text = text,
                charAdvancesPx = charAdvancesPx,
                startIdx = cursor,
                maxColWidthPx = leftW,
                forceAtLeastOneCluster = true,
            )
            if (!slice.hitNewline && slice.nextCursor < text.length && slice.spanLimitOffset > cursor) {
                val pStart = prevClusterStart(text, slice.spanLimitOffset).coerceAtLeast(cursor)
                val gapPx = (safeW - 1f - slice.spanEndWidthPx).roundToInt().coerceAtLeast(1)
                gapSpans.add(
                    FourSidedGapSpanSpec(
                        startOffset = pStart,
                        endOffset = slice.spanLimitOffset,
                        isLeading = false,
                        gapWidthPx = gapPx,
                    )
                )
            }
            runs.add(
                FourSidedTextRun(
                    startOffset = cursor,
                    endOffset = slice.endOffset,
                    hasTrailingNewline = slice.hitNewline,
                    xLeftPx = 0f,
                    xRightPx = slice.usedWidthPx.coerceAtMost(leftW),
                    maxRightPx = leftW,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = WrapLineZone.LEFT,
                )
            )
            trailingEmptyLine = slice.hitNewline && slice.nextCursor == text.length
            cursor = if (slice.nextCursor > cursor) slice.nextCursor else nextClusterEnd(text, cursor)
            topY += safeLineH
            lineIdx++
            continue
        }

        // True 4-sided interior wrap: BOTH left [0 .. exLeft] and right [exRight .. safeW] columns active!
        val leftW = exclusion.exLeftPx.coerceAtLeast(1f)
        val rightW = (safeW - exclusion.exRightPx).coerceAtLeast(1f)
        val leftSlice = fitSingleColumnSlice(
            text = text,
            charAdvancesPx = charAdvancesPx,
            startIdx = cursor,
            maxColWidthPx = leftW,
            forceAtLeastOneCluster = leftW >= rightW,
        )

        if (leftSlice.hitNewline || leftSlice.nextCursor >= text.length) {
            runs.add(
                FourSidedTextRun(
                    startOffset = cursor,
                    endOffset = leftSlice.endOffset,
                    hasTrailingNewline = leftSlice.hitNewline,
                    xLeftPx = 0f,
                    xRightPx = leftSlice.usedWidthPx.coerceAtMost(leftW),
                    maxRightPx = leftW,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = WrapLineZone.LEFT,
                )
            )
            trailingEmptyLine = leftSlice.hitNewline && leftSlice.nextCursor == text.length
            cursor = if (leftSlice.nextCursor > cursor) leftSlice.nextCursor else nextClusterEnd(text, cursor)
            topY += safeLineH
            lineIdx++
            continue
        }

        if (leftSlice.spanLimitOffset == cursor) {
            // First token didn't fit on the left column -> jump directly to exRight on this scanline
            val rightSlice = fitSingleColumnSlice(
                text = text,
                charAdvancesPx = charAdvancesPx,
                startIdx = cursor,
                maxColWidthPx = rightW,
                forceAtLeastOneCluster = true,
            )
            if (rightSlice.endOffset > cursor) {
                gapSpans.add(
                    FourSidedGapSpanSpec(
                        startOffset = cursor,
                        endOffset = nextClusterEnd(text, cursor),
                        isLeading = true,
                        gapWidthPx = exclusion.exRightPx.roundToInt().coerceAtLeast(1),
                    )
                )
            }
            runs.add(
                FourSidedTextRun(
                    startOffset = cursor,
                    endOffset = rightSlice.endOffset,
                    hasTrailingNewline = rightSlice.hitNewline,
                    xLeftPx = exclusion.exRightPx,
                    xRightPx = (exclusion.exRightPx + rightSlice.usedWidthPx).coerceAtMost(safeW),
                    maxRightPx = safeW,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = WrapLineZone.RIGHT,
                )
            )
            trailingEmptyLine = rightSlice.hitNewline && rightSlice.nextCursor == text.length
            cursor = if (rightSlice.nextCursor > cursor) rightSlice.nextCursor else nextClusterEnd(text, cursor)
            topY += safeLineH
            lineIdx++
            continue
        }

        // Left column placed [cursor .. leftSlice.endOffset); now fit right column on the SAME scanline!
        runs.add(
            FourSidedTextRun(
                startOffset = cursor,
                endOffset = leftSlice.endOffset,
                hasTrailingNewline = false,
                xLeftPx = 0f,
                xRightPx = leftSlice.usedWidthPx.coerceAtMost(leftW),
                maxRightPx = leftW,
                topPx = topY,
                bottomPx = bottomY,
                lineIndex = lineIdx,
                zone = WrapLineZone.LEFT,
            )
        )

        val rightStart = leftSlice.nextCursor
        val rightSlice = fitSingleColumnSlice(
            text = text,
            charAdvancesPx = charAdvancesPx,
            startIdx = rightStart,
            maxColWidthPx = rightW,
            forceAtLeastOneCluster = false,
        )
        val pStart = prevClusterStart(text, leftSlice.spanLimitOffset).coerceAtLeast(cursor)

        if (rightSlice.endOffset > rightStart || rightSlice.hitNewline) {
            val gapToRight = (exclusion.exRightPx - leftSlice.spanEndWidthPx).roundToInt().coerceAtLeast(1)
            gapSpans.add(
                FourSidedGapSpanSpec(
                    startOffset = pStart,
                    endOffset = leftSlice.spanLimitOffset,
                    isLeading = false,
                    gapWidthPx = gapToRight,
                )
            )
            runs.add(
                FourSidedTextRun(
                    startOffset = rightStart,
                    endOffset = rightSlice.endOffset,
                    hasTrailingNewline = rightSlice.hitNewline,
                    xLeftPx = exclusion.exRightPx,
                    xRightPx = (exclusion.exRightPx + rightSlice.usedWidthPx).coerceAtMost(safeW),
                    maxRightPx = safeW,
                    topPx = topY,
                    bottomPx = bottomY,
                    lineIndex = lineIdx,
                    zone = WrapLineZone.RIGHT,
                )
            )
            trailingEmptyLine = rightSlice.hitNewline && rightSlice.nextCursor == text.length
            cursor = if (rightSlice.nextCursor > rightStart) rightSlice.nextCursor else nextClusterEnd(text, rightStart)
        } else {
            // Next word exceeds rightW -> wrap it cleanly to the start of the next scanline
            val gapToLineEnd = (safeW - 1f - leftSlice.spanEndWidthPx).roundToInt().coerceAtLeast(1)
            gapSpans.add(
                FourSidedGapSpanSpec(
                    startOffset = pStart,
                    endOffset = leftSlice.spanLimitOffset,
                    isLeading = false,
                    gapWidthPx = gapToLineEnd,
                )
            )
            trailingEmptyLine = false
            cursor = rightStart
        }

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

// ---- Android Native EditText Spans for 60fps Zero-Mutation 4-Sided Reflow ----

private interface FourSidedWrapMarkerSpan

private class LeadingGapReplacementSpan(
    val gapWidthPx: Int,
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
        return (gapWidthPx + charW).roundToInt().coerceAtLeast(0)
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
        canvas.drawText(text, start, end, x + gapWidthPx.toFloat(), y.toFloat(), paint)
    }
}

private class TrailingGapReplacementSpan(
    val gapWidthPx: Int,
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
        return (charW + gapWidthPx).roundToInt().coerceAtLeast(0)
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
            canvas.drawText(text, start, end, x, y.toFloat(), paint)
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

private class FourSidedWrapEditText(context: Context) : EditText(context) {
    private val constructed: Boolean = true
    var suppressCallbacks: Boolean = false
    var onFieldChanged: ((TextFieldValue) -> Unit)? = null
    var onFocusGained: (() -> Unit)? = null
    var onMeasuredTextBottomChanged: ((Int) -> Unit)? = null

    private var activeExclusion: FourSidedExclusionBox? = null
    private var targetLineHeightPx: Float = 0f
    private var lastAppliedSignature: String = ""
    private var lastReportedTextBottomPx: Int = -1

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
        reportActualTextBottom()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        reportActualTextBottom()
    }

    private fun reportActualTextBottom() {
        val lay = layout ?: return
        val lineCount = lay.lineCount
        val bottomPx = if (text.isNullOrEmpty() || lineCount <= 0) {
            0
        } else {
            paddingTop + lay.getLineBottom(lineCount - 1)
        }
        if (bottomPx != lastReportedTextBottomPx) {
            lastReportedTextBottomPx = bottomPx
            onMeasuredTextBottomChanged?.invoke(bottomPx)
        }
    }

    fun updateTypography(
        fontSizeSp: Float,
        lineHeightPx: Float,
        textColorArgb: Int,
        hintColorArgb: Int,
        accentArgb: Int,
        highlightArgb: Int,
    ) {
        if (textSize != TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics)) {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
        }
        val fm = paint.fontMetricsInt
        val naturalLineH = (fm.descent - fm.ascent).coerceAtLeast(1)
        val extraAdd = (lineHeightPx - naturalLineH).coerceAtLeast(0f)
        if (kotlin.math.abs(lineSpacingExtra - extraAdd) > 0.5f) {
            setLineSpacing(extraAdd, 1f)
        }
        targetLineHeightPx = max(lineHeightPx, naturalLineH.toFloat())
        if (currentTextColor != textColorArgb) {
            setTextColor(textColorArgb)
        }
        setHintTextColor(hintColorArgb)
        highlightColor = highlightArgb
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            textCursorDrawable?.mutate()?.setTint(accentArgb)
        }
    }

    fun updateExclusionBox(nextExclusion: FourSidedExclusionBox?) {
        if (activeExclusion == nextExclusion) return
        activeExclusion = nextExclusion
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
        val ex = activeExclusion
        val lineH = if (targetLineHeightPx > 1f) targetLineHeightPx else lineHeight.toFloat().coerceAtLeast(24f)

        val prevSuppress = suppressCallbacks
        suppressCallbacks = true
        try {
            if (ex == null || totalWidthPx <= 40) {
                if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
                    setPadding(0, 0, 0, 0)
                }
                if (lastAppliedSignature.isNotEmpty() || force) {
                    clearAllMarkerSpans(editable)
                    lastAppliedSignature = ""
                }
                post { reportActualTextBottom() }
                return
            }

            if (editable.isEmpty()) {
                val emptyPadLeft = if (ex.exTopPx <= lineH * 0.6f && !ex.hasLeftColumn && ex.hasRightColumn) {
                    ex.exRightPx.roundToInt().coerceAtMost((totalWidthPx - 48).coerceAtLeast(0))
                } else {
                    0
                }
                val emptyPadTop = if (ex.exTopPx <= 1f && !ex.hasLeftColumn && !ex.hasRightColumn) {
                    ex.exBottomPx.roundToInt().coerceAtLeast(0)
                } else {
                    0
                }
                if (paddingLeft != emptyPadLeft || paddingTop != emptyPadTop) {
                    setPadding(emptyPadLeft, emptyPadTop, 0, 0)
                }
                if (lastAppliedSignature.isNotEmpty() || force) {
                    clearAllMarkerSpans(editable)
                    lastAppliedSignature = ""
                }
                post { reportActualTextBottom() }
                return
            }

            val topPadBothCollapsed = if (ex.exTopPx <= 1f && !ex.hasLeftColumn && !ex.hasRightColumn) {
                ex.exBottomPx.roundToInt().coerceAtLeast(0)
            } else {
                0
            }
            if (paddingLeft != 0 || paddingTop != topPadBothCollapsed) {
                setPadding(0, topPadBothCollapsed, 0, 0)
            }

            val raw = editable.toString()
            val effectiveEx = if (topPadBothCollapsed > 0) null else ex

            // Fast native LeadingMarginSpan2 path when flush-left at top (y == 0) with a single paragraph
            if (
                effectiveEx != null &&
                effectiveEx.exTopPx <= 1f &&
                !effectiveEx.hasLeftColumn &&
                effectiveEx.hasRightColumn &&
                '\n' !in raw
            ) {
                val marginLines = ceil(effectiveEx.exBottomPx / lineH).toInt().coerceAtLeast(1)
                val marginW = effectiveEx.exRightPx.roundToInt().coerceAtLeast(1)
                val sig = "LM2:$marginLines:$marginW:${raw.length}"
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
                post { reportActualTextBottom() }
                return
            }

            val gapSpans = ArrayList<FourSidedGapSpanSpec>()
            val verticalSkips = ArrayList<FourSidedVerticalSkipSpec>()

            if (effectiveEx != null) {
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
                val maxLineProbes = raw.length + 32
                while (line < probe.lineCount && guard++ < maxLineProbes) {
                    val lTop = probe.getLineTop(line).toFloat()
                    val lBot = probe.getLineBottom(line).toFloat()
                    if (lTop >= effectiveEx.exBottomPx - 1f) {
                        break
                    }
                    if (lBot <= effectiveEx.exTopPx + 1f) {
                        line++
                        continue
                    }
                    val lStart = probe.getLineStart(line)
                    val lEnd = probe.getLineEnd(line)
                    val lVisEnd = if (lEnd > lStart && raw[lEnd - 1] == '\n') lEnd - 1 else lEnd
                    if (lVisEnd <= lStart) {
                        line++
                        continue
                    }

                    if (!effectiveEx.hasLeftColumn && !effectiveEx.hasRightColumn) {
                        if (lStart > 0) {
                            val skipPx = (effectiveEx.exBottomPx - lTop).roundToInt().coerceAtLeast(1)
                            val pStart = prevClusterStart(raw, lStart)
                            val vSpec = FourSidedVerticalSkipSpec(anchorOffset = lStart, extraHeightPx = skipPx)
                            verticalSkips.add(vSpec)
                            scratch.setSpan(
                                VerticalSkipLineHeightSpan(lStart, skipPx),
                                pStart,
                                lStart,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            probe = buildProbeLayout()
                        }
                        break
                    }

                    if (!effectiveEx.hasLeftColumn && effectiveEx.hasRightColumn) {
                        val cEnd = nextClusterEnd(raw, lStart).coerceAtMost(raw.length)
                        val gapW = effectiveEx.exRightPx.roundToInt().coerceAtLeast(1)
                        gapSpans.add(FourSidedGapSpanSpec(lStart, cEnd, isLeading = true, gapWidthPx = gapW))
                        scratch.setSpan(
                            LeadingGapReplacementSpan(gapW),
                            lStart,
                            cEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        probe = buildProbeLayout()
                        line++
                        continue
                    }

                    // Left column active (either flush-right or 4-sided interior wrap)
                    var splitIdx = lStart
                    while (splitIdx < lVisEnd) {
                        val cEnd = nextClusterEnd(raw, splitIdx).coerceAtMost(lVisEnd)
                        val adv = paint.measureText(raw, lStart, cEnd)
                        if (adv > effectiveEx.exLeftPx + 0.05f) {
                            break
                        }
                        splitIdx = cEnd
                    }

                    if (splitIdx >= lVisEnd) {
                        line++
                        continue
                    }

                    if (splitIdx > lStart && isAsciiWordChar(raw[splitIdx - 1]) && isAsciiWordChar(raw[splitIdx])) {
                        var wStart = splitIdx
                        while (wStart > lStart && isAsciiWordChar(raw[wStart - 1])) {
                            wStart--
                        }
                        if (wStart > lStart) {
                            splitIdx = wStart
                        } else if (effectiveEx.hasRightColumn) {
                            splitIdx = lStart
                        }
                    } else if (splitIdx > lStart && isNoLineStartPunct(raw[splitIdx])) {
                        val prev = prevClusterStart(raw, splitIdx)
                        if (prev > lStart) {
                            splitIdx = prev
                        }
                    }

                    if (splitIdx <= lStart) {
                        if (effectiveEx.hasRightColumn) {
                            val cEnd = nextClusterEnd(raw, lStart).coerceAtMost(raw.length)
                            val gapW = effectiveEx.exRightPx.roundToInt().coerceAtLeast(1)
                            gapSpans.add(FourSidedGapSpanSpec(lStart, cEnd, isLeading = true, gapWidthPx = gapW))
                            scratch.setSpan(
                                LeadingGapReplacementSpan(gapW),
                                lStart,
                                cEnd,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                            probe = buildProbeLayout()
                            line++
                            continue
                        } else {
                            splitIdx = nextClusterEnd(raw, lStart).coerceAtMost(lVisEnd)
                        }
                    }

                    var spanLimit = splitIdx
                    while (spanLimit < lVisEnd && raw[spanLimit] == ' ') {
                        spanLimit++
                    }
                    if (spanLimit >= lVisEnd) {
                        line++
                        continue
                    }

                    val spanEndW = paint.measureText(raw, lStart, spanLimit)
                    val pStart = prevClusterStart(raw, spanLimit).coerceAtLeast(lStart)
                    val targetRight = if (!effectiveEx.hasRightColumn) {
                        totalWidthPx - 1f
                    } else {
                        var rightTokEnd = nextClusterEnd(raw, spanLimit).coerceAtMost(lVisEnd)
                        if (isAsciiWordChar(raw[spanLimit])) {
                            while (rightTokEnd < lVisEnd && isAsciiWordChar(raw[rightTokEnd])) {
                                rightTokEnd++
                            }
                        }
                        val rightTokW = paint.measureText(raw, spanLimit, rightTokEnd)
                        val rightAvail = (totalWidthPx - effectiveEx.exRightPx).coerceAtLeast(1f)
                        if (rightTokW <= rightAvail + 0.5f) effectiveEx.exRightPx else (totalWidthPx - 1f)
                    }
                    val gapW = (targetRight - spanEndW).roundToInt().coerceAtLeast(1)
                    gapSpans.add(FourSidedGapSpanSpec(pStart, spanLimit, isLeading = false, gapWidthPx = gapW))
                    scratch.setSpan(
                        TrailingGapReplacementSpan(gapW),
                        pStart,
                        spanLimit,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    probe = buildProbeLayout()
                    line++
                }
            }

            val sig = buildString {
                append("G:")
                for (g in gapSpans) {
                    append(g.startOffset).append('-').append(g.endOffset)
                        .append(':').append(if (g.isLeading) 'L' else 'T')
                        .append(':').append(g.gapWidthPx).append(';')
                }
                for (v in verticalSkips) {
                    append('V').append(v.anchorOffset).append(':').append(v.extraHeightPx).append(';')
                }
            }

            if (force || sig != lastAppliedSignature) {
                clearAllMarkerSpans(editable)
                for (g in gapSpans) {
                    if (g.startOffset in 0 until g.endOffset && g.endOffset <= editable.length && g.gapWidthPx > 0) {
                        val span: ReplacementSpan = if (g.isLeading) {
                            LeadingGapReplacementSpan(g.gapWidthPx)
                        } else {
                            TrailingGapReplacementSpan(g.gapWidthPx)
                        }
                        editable.setSpan(span, g.startOffset, g.endOffset, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
            post { reportActualTextBottom() }
        } finally {
            suppressCallbacks = prevSuppress
        }
    }
}

@Composable
internal fun FourSidedWrappedTextEditor(
    value: TextFieldValue,
    exclusionBox: FourSidedExclusionBox?,
    isImageSelected: Boolean,
    minHeightDp: Dp,
    onValueChange: (TextFieldValue) -> Unit,
    onFocused: () -> Unit,
    onActualTextHeightDpChanged: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current
    val bodyStyle = MaterialTheme.typography.bodyLarge
    val fontSizeSp = if (bodyStyle.fontSize != TextUnit.Unspecified) bodyStyle.fontSize.value else 16f
    val lineHeightPx = with(density) { 24.sp.toPx() }
    val minHeightPx = with(density) { minHeightDp.roundToPx() }
    val textColorArgb = colors.textPrimary.toArgb()
    val hintColorArgb = colors.textMuted.toArgb()
    val accentArgb = colors.accent.toArgb()
    val highlightArgb = colors.accent.copy(alpha = 0.28f).toArgb()

    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnFocused by rememberUpdatedState(onFocused)
    val latestOnTextHeightDp by rememberUpdatedState(onActualTextHeightDpChanged)

    AndroidView(
        factory = { ctx ->
            FourSidedWrapEditText(ctx).apply {
                hint = "输入环绕文字…"
                onFieldChanged = { nextField -> latestOnValueChange(nextField) }
                onFocusGained = { latestOnFocused() }
                onMeasuredTextBottomChanged = { bottomPx ->
                    latestOnTextHeightDp(bottomPx / resources.displayMetrics.density)
                }
            }
        },
        update = { editText ->
            editText.onFieldChanged = { nextField -> latestOnValueChange(nextField) }
            editText.onFocusGained = { latestOnFocused() }
            editText.onMeasuredTextBottomChanged = { bottomPx ->
                latestOnTextHeightDp(bottomPx / editText.resources.displayMetrics.density)
            }
            editText.updateTypography(
                fontSizeSp = fontSizeSp,
                lineHeightPx = lineHeightPx,
                textColorArgb = textColorArgb,
                hintColorArgb = hintColorArgb,
                accentArgb = accentArgb,
                highlightArgb = highlightArgb,
            )
            if (editText.minHeight != minHeightPx) {
                editText.minHeight = minHeightPx
            }
            if (isImageSelected && editText.hasFocus()) {
                editText.clearFocus()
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

            editText.updateExclusionBox(exclusionBox)
        },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeightDp),
    )
}

@Composable
internal fun FourSidedWrappedPreviewText(
    annotatedText: AnnotatedString,
    style: TextStyle,
    textColor: Color,
    containerWidthPx: Float,
    exclusionBox: FourSidedExclusionBox?,
    minHeightDp: Dp,
    onOpenWikiLink: ((String) -> Unit)?,
    onFallbackClick: (() -> Unit)?,
    onTextBottomDpChanged: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val lineHeightPx = with(density) { 24.sp.toPx() }
    val effectiveStyle = style.copy(lineHeight = 24.sp)

    val solution = remember(annotatedText, effectiveStyle, containerWidthPx, exclusionBox, lineHeightPx) {
        if (annotatedText.isEmpty() || containerWidthPx <= 40f) {
            FourSidedWrapSolution(
                runs = emptyList(),
                gapSpans = emptyList(),
                verticalSkips = emptyList(),
                totalTextBottomPx = lineHeightPx,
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
            computeFourSidedTextLayout(
                text = raw,
                charAdvancesPx = advances,
                containerWidthPx = containerWidthPx,
                lineHeightPx = lineHeightPx,
                exclusion = exclusionBox,
            )
        }
    }

    val totalTextHeightDp = with(density) { solution.totalTextBottomPx.toDp() }
    LaunchedEffect(totalTextHeightDp.value) {
        onTextBottomDpChanged?.invoke(totalTextHeightDp.value)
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
