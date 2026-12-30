package com.yellowdking.runnote.data

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

data class ImageAltMeta(
    val alt: String = "图片",
    val widthPercent: Int = 100,
    val wrapMode: String = "none",
    val wrapXPct: Float? = null,
    val wrapYDp: Int? = null,
)

fun formatWrapCoordTenths(value: Float): String {
    val tenths = (value * 10f).roundToInt()
    val sign = if (tenths < 0) "-" else ""
    val absTenths = abs(tenths)
    val whole = absTenths / 10
    val frac = absTenths % 10
    return if (frac == 0) "$sign$whole" else "$sign$whole.$frac"
}

fun parseImageAltMetaFull(rawAlt: String): ImageAltMeta {
    val s = rawAlt.trim()
    val pipeIdx = s.lastIndexOf('|')
    if (pipeIdx < 0) return ImageAltMeta(alt = s.ifBlank { "图片" }, widthPercent = 100, wrapMode = "none")
    val base = s.substring(0, pipeIdx).trim().ifBlank { "图片" }
    val meta = s.substring(pipeIdx + 1)
    var wVal: Int? = null
    var wrapVal = "none"
    var xVal: Float? = null
    var yVal: Int? = null
    var matched = false
    for (part in meta.split(',')) {
        val tok = part.trim().lowercase()
        when {
            tok.startsWith("w=") -> {
                val n = tok.substring(2).toIntOrNull()
                if (n != null) {
                    wVal = n.coerceIn(20, 100)
                    matched = true
                }
            }
            tok.startsWith("wrap=") -> {
                val wr = tok.substring(5)
                if (wr == "none" || wr == "left" || wr == "right" || wr == "around") {
                    wrapVal = if (wr == "around") "left" else wr
                    if (wr == "around" && xVal == null) {
                        xVal = 27.5f
                    }
                    matched = true
                }
            }
            tok.startsWith("x=") -> {
                val xv = tok.substring(2).toFloatOrNull()
                if (xv != null && xv.isFinite() && xv in 0f..85f) {
                    xVal = (xv * 10f).roundToInt() / 10f
                    matched = true
                }
            }
            tok.startsWith("y=") -> {
                val yv = tok.substring(2).toFloatOrNull()
                if (yv != null && yv.isFinite() && yv in 0f..50000f) {
                    yVal = yv.roundToInt().coerceIn(0, 4000)
                    matched = true
                }
            }
        }
    }
    if (!matched) return ImageAltMeta(alt = s.ifBlank { "图片" }, widthPercent = 100, wrapMode = "none")
    val effW = wVal ?: if (wrapVal == "left" || wrapVal == "right") 45 else 100
    if (wrapVal == "none") {
        xVal = null
        yVal = null
    } else if (xVal != null) {
        val maxLeft = (100 - effW).coerceAtLeast(0).toFloat()
        xVal = min(maxLeft, min(85f, xVal!!))
    }
    return ImageAltMeta(
        alt = base,
        widthPercent = effW,
        wrapMode = wrapVal,
        wrapXPct = xVal,
        wrapYDp = yVal,
    )
}

fun parseImageAltMeta(rawAlt: String): Triple<String, Int, String> {
    val parsed = parseImageAltMetaFull(rawAlt)
    return Triple(parsed.alt, parsed.widthPercent, parsed.wrapMode)
}

fun computeLinearImageResizePercent(
    startPct: Int,
    totalDeltaWinPx: Float,
    frozenFullWidthPx: Float,
    wrapMode: String = "none",
): Int {
    val dir = if (wrapMode == "right") -1f else 1f
    val safeFull = frozenFullWidthPx.coerceAtLeast(240f)
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65 else 100
    val clampedStart = startPct.coerceIn(20, maxPct)
    val deltaPct = (((totalDeltaWinPx * dir) / safeFull) * 100f).roundToInt()
    return (clampedStart + deltaPct).coerceIn(20, maxPct)
}

fun computePinchLinearImageResizeFloat(
    startPct: Float,
    cumulativeScale: Float,
    wrapMode: String = "none",
): Float {
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65f else 100f
    val safeStart = startPct.coerceIn(20f, maxPct)
    val safeScale = if (cumulativeScale.isFinite() && cumulativeScale > 0f) cumulativeScale else 1f
    return (safeStart * safeScale).coerceIn(20f, maxPct)
}

fun resolveImageDragWrapMode(relXFraction: Float): String {
    if (!relXFraction.isFinite()) return "none"
    return when {
        relXFraction < 0.34f -> "left"
        relXFraction > 0.66f -> "right"
        else -> "none"
    }
}

fun resolveImageDragWrapModeWithHysteresis(relativeX: Float, currentWrap: String): String {
    val normCurrent = if (currentWrap == "left" || currentWrap == "right") currentWrap else "none"
    if (!relativeX.isFinite()) return normCurrent
    return when (normCurrent) {
        "left" -> when {
            relativeX <= 0.38f -> "left"
            relativeX > 0.68f -> "right"
            else -> "none"
        }
        "right" -> when {
            relativeX >= 0.62f -> "right"
            relativeX < 0.32f -> "left"
            else -> "none"
        }
        else -> when {
            relativeX < 0.32f -> "left"
            relativeX > 0.68f -> "right"
            else -> "none"
        }
    }
}

@JvmOverloads
fun formatImageAltMeta(
    baseAlt: String,
    widthPercent: Int = 100,
    wrapMode: String = "none",
    wrapXPct: Float? = null,
    wrapYDp: Int? = null,
): String {
    val cleanBase = baseAlt.substringBefore('|').replace("]", "").trim().ifBlank { "图片" }
    val w = widthPercent.coerceIn(20, 100)
    val wr = when (wrapMode) {
        "around" -> "left"
        "left", "right" -> wrapMode
        else -> "none"
    }
    val effectiveInputX = if (wrapMode == "around" && wrapXPct == null) {
        ((100f - w) * 0.5f)
    } else {
        wrapXPct
    }
    val parts = ArrayList<String>(4)
    if (w != 100) parts.add("w=$w")
    if (wr != "none") parts.add("wrap=$wr")
    if (wr != "none" && (effectiveInputX != null || (wrapYDp != null && wrapYDp > 0))) {
        val maxLeft = (100 - w).coerceAtLeast(0).toFloat()
        val rawX = if (effectiveInputX != null && effectiveInputX.isFinite()) {
            effectiveInputX
        } else if (wr == "right") {
            maxLeft
        } else {
            0f
        }
        val effX = ((rawX.coerceIn(0f, min(85f, maxLeft)) * 10f).roundToInt() / 10f)
        val effY = (wrapYDp ?: 0).coerceIn(0, 4000)
        val isFlushDefault = effY == 0 && (
            (wr == "left" && effX <= 0.5f) ||
                (wr == "right" && abs(effX - maxLeft) <= 0.5f)
            )
        if (!isFlushDefault) {
            parts.add("x=${formatWrapCoordTenths(effX)}")
            if (effY > 0) {
                parts.add("y=$effY")
            }
        }
    }
    return if (parts.isEmpty()) cleanBase else "$cleanBase|${parts.joinToString(",")}"
}

fun effectiveImageWrapLeftPct(
    widthPercent: Int,
    wrapMode: String,
    wrapXPct: Float?,
): Float {
    val clampedW = widthPercent.coerceIn(20, 100)
    val maxLeft = min(85f, (100 - clampedW).coerceAtLeast(0).toFloat())
    return when {
        wrapMode != "left" && wrapMode != "right" && wrapMode != "around" -> ((100f - clampedW) * 0.5f).coerceAtLeast(0f)
        wrapXPct != null && wrapXPct.isFinite() -> wrapXPct.coerceIn(0f, maxLeft)
        wrapMode == "around" -> ((100f - clampedW) * 0.5f).coerceIn(0f, maxLeft)
        wrapMode == "right" -> maxLeft
        else -> 0f
    }
}

fun resolveImageWrapBadgeKey(
    wrapMode: String,
    widthPercent: Int,
    wrapXPct: Float?,
): String {
    if (wrapMode != "left" && wrapMode != "right" && wrapMode != "around") return "none"
    val effW = widthPercent.coerceIn(20, 65)
    val maxLeft = (100 - effW).coerceAtLeast(0).toFloat()
    val x = effectiveImageWrapLeftPct(effW, wrapMode, wrapXPct)
    return when {
        x <= 0.5f -> "left"
        abs(x - maxLeft) <= 0.5f -> "right"
        else -> "around"
    }
}

const val MOBILE_WRAP_EDGE_MAGNET_DP: Float = 6f
const val MOBILE_WRAP_EXIT_THRESHOLD_DP: Float = 18f
const val DEFAULT_CONTINUOUS_WRAP_AUTO_WIDTH_PCT: Int = 40
const val CONTINUOUS_WRAP_PRESERVE_MAX_WIDTH_PCT: Int = 58

enum class MobileWrapBoundaryAction {
    STAY,
    ENTER_FROM_ABOVE_TEXT,
    ENTER_FROM_BELOW_TEXT,
    MOVE_UP_SEGMENT,
    MOVE_DOWN_SEGMENT,
    EXIT_TO_STANDALONE_TOP,
    EXIT_TO_STANDALONE_BOTTOM,
}

data class ContinuousMobileWrapPlacement(
    val wrapMode: String,
    val widthPercent: Int,
    val wrapXPct: Float?,
    val wrapYDp: Int?,
    val badgeKey: String,
    val badgeLabel: String,
    val boundaryAction: MobileWrapBoundaryAction = MobileWrapBoundaryAction.STAY,
)

fun resolveContinuousWrapEntryWidthPercent(
    currentWidthPercent: Int,
    isCurrentlyWrapped: Boolean,
): Int = if (isCurrentlyWrapped) {
    currentWidthPercent.coerceIn(20, 65)
} else if (currentWidthPercent > CONTINUOUS_WRAP_PRESERVE_MAX_WIDTH_PCT) {
    DEFAULT_CONTINUOUS_WRAP_AUTO_WIDTH_PCT
} else {
    currentWidthPercent.coerceIn(20, CONTINUOUS_WRAP_PRESERVE_MAX_WIDTH_PCT)
}

fun computeContinuousMobileWrapPlacement(
    desiredLeftDp: Float,
    desiredTopDp: Float,
    containerWidthDp: Float,
    currentWidthPercent: Int,
    currentWrapMode: String,
    hasPairedText: Boolean,
    pairedTextHeightDp: Float,
    hasPrevText: Boolean = false,
    hasNextText: Boolean = hasPairedText,
    canMoveUpSegment: Boolean = hasPrevText,
    canMoveDownSegment: Boolean = false,
    edgeMagnetDp: Float = MOBILE_WRAP_EDGE_MAGNET_DP,
    exitThresholdDp: Float = MOBILE_WRAP_EXIT_THRESHOLD_DP,
): ContinuousMobileWrapPlacement {
    val safeContainerW = if (containerWidthDp.isFinite() && containerWidthDp > 60f) containerWidthDp else 360f
    val safeTopDp = if (desiredTopDp.isFinite()) desiredTopDp else 0f
    val isCurrentlyWrapped = currentWrapMode == "left" || currentWrapMode == "right" || currentWrapMode == "around"

    fun badgeTextFor(key: String): String = when (key) {
        "left" -> "左环绕"
        "around" -> "四周环绕"
        "right" -> "右环绕"
        else -> "上下包裹"
    }

    fun computeHorizontalWrap(rawWidthPct: Int): ContinuousMobileWrapPlacement {
        val effW = resolveContinuousWrapEntryWidthPercent(rawWidthPct, isCurrentlyWrapped)
        val cardWidthDp = safeContainerW * (effW / 100f)
        val maxLeftDp = (safeContainerW - cardWidthDp).coerceAtLeast(0f)
        val clampedLeftDp = if (desiredLeftDp.isFinite()) desiredLeftDp.coerceIn(0f, maxLeftDp) else 0f
        val snappedLeftDp = when {
            clampedLeftDp <= edgeMagnetDp -> 0f
            (maxLeftDp - clampedLeftDp) <= edgeMagnetDp -> maxLeftDp
            else -> clampedLeftDp
        }
        val maxLeftPct = min(85f, (100 - effW).coerceAtLeast(0).toFloat())
        val rawXPct = ((snappedLeftDp / safeContainerW) * 100f).coerceIn(0f, maxLeftPct)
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
        val bKey = when {
            isLeftEdge -> "left"
            isRightEdge -> "right"
            else -> "around"
        }
        return ContinuousMobileWrapPlacement(
            wrapMode = wrap,
            widthPercent = effW,
            wrapXPct = finalXPct,
            wrapYDp = 0,
            badgeKey = bKey,
            badgeLabel = badgeTextFor(bKey),
        )
    }

    if (isCurrentlyWrapped && hasPairedText && pairedTextHeightDp > 1f) {
        if (safeTopDp < -exitThresholdDp) {
            return if (canMoveUpSegment) {
                computeHorizontalWrap(currentWidthPercent).copy(
                    wrapYDp = 0,
                    boundaryAction = MobileWrapBoundaryAction.MOVE_UP_SEGMENT,
                )
            } else {
                ContinuousMobileWrapPlacement(
                    wrapMode = "none",
                    widthPercent = currentWidthPercent.coerceIn(20, 100),
                    wrapXPct = null,
                    wrapYDp = null,
                    badgeKey = "none",
                    badgeLabel = "上下包裹",
                    boundaryAction = MobileWrapBoundaryAction.EXIT_TO_STANDALONE_TOP,
                )
            }
        }
        if (safeTopDp > pairedTextHeightDp + exitThresholdDp) {
            return if (canMoveDownSegment) {
                computeHorizontalWrap(currentWidthPercent).copy(
                    wrapYDp = 0,
                    boundaryAction = MobileWrapBoundaryAction.MOVE_DOWN_SEGMENT,
                )
            } else {
                ContinuousMobileWrapPlacement(
                    wrapMode = "none",
                    widthPercent = currentWidthPercent.coerceIn(20, 100),
                    wrapXPct = null,
                    wrapYDp = null,
                    badgeKey = "none",
                    badgeLabel = "上下包裹",
                    boundaryAction = MobileWrapBoundaryAction.EXIT_TO_STANDALONE_BOTTOM,
                )
            }
        }
        val maxYDp = (pairedTextHeightDp - 12f).coerceAtLeast(0f).roundToInt().coerceIn(0, 4000)
        val yDp = safeTopDp.roundToInt().coerceIn(0, maxYDp)
        return computeHorizontalWrap(currentWidthPercent).copy(
            wrapYDp = yDp,
            boundaryAction = MobileWrapBoundaryAction.STAY,
        )
    }

    if (!isCurrentlyWrapped && (hasNextText || hasPrevText)) {
        val action = when {
            hasPrevText && safeTopDp < -8f -> MobileWrapBoundaryAction.ENTER_FROM_ABOVE_TEXT
            hasNextText -> MobileWrapBoundaryAction.ENTER_FROM_BELOW_TEXT
            else -> MobileWrapBoundaryAction.ENTER_FROM_ABOVE_TEXT
        }
        val maxInitY = if (action == MobileWrapBoundaryAction.ENTER_FROM_BELOW_TEXT && pairedTextHeightDp > 1f) {
            (pairedTextHeightDp - 12f).coerceAtLeast(0f).roundToInt().coerceIn(0, 4000)
        } else {
            0
        }
        val initY = if (safeTopDp > 0f && maxInitY > 0) safeTopDp.roundToInt().coerceIn(0, maxInitY) else 0
        return computeHorizontalWrap(currentWidthPercent).copy(
            wrapYDp = initY,
            boundaryAction = action,
        )
    }

    if (isCurrentlyWrapped && !hasPairedText) {
        if (safeTopDp < -exitThresholdDp && !canMoveUpSegment) {
            return ContinuousMobileWrapPlacement(
                wrapMode = "none",
                widthPercent = currentWidthPercent.coerceIn(20, 100),
                wrapXPct = null,
                wrapYDp = null,
                badgeKey = "none",
                badgeLabel = "上下包裹",
                boundaryAction = MobileWrapBoundaryAction.EXIT_TO_STANDALONE_TOP,
            )
        }
        if (safeTopDp > exitThresholdDp * 2f && !canMoveDownSegment) {
            return ContinuousMobileWrapPlacement(
                wrapMode = "none",
                widthPercent = currentWidthPercent.coerceIn(20, 100),
                wrapXPct = null,
                wrapYDp = null,
                badgeKey = "none",
                badgeLabel = "上下包裹",
                boundaryAction = MobileWrapBoundaryAction.EXIT_TO_STANDALONE_BOTTOM,
            )
        }
        return computeHorizontalWrap(currentWidthPercent)
    }

    val centerFrac = run {
        val effW = currentWidthPercent.coerceIn(20, 100)
        val cardW = safeContainerW * (effW / 100f)
        val center = (if (desiredLeftDp.isFinite()) desiredLeftDp else 0f) + cardW * 0.5f
        (center / safeContainerW).coerceIn(0f, 1f)
    }
    val fallbackWrap = resolveImageDragWrapModeWithHysteresis(centerFrac, currentWrapMode)
    return if (fallbackWrap == "left" || fallbackWrap == "right") {
        val effW = if (currentWidthPercent > 65) 45 else currentWidthPercent.coerceIn(20, 65)
        val xPct = if (fallbackWrap == "right") (100 - effW).toFloat() else 0f
        ContinuousMobileWrapPlacement(
            wrapMode = fallbackWrap,
            widthPercent = effW,
            wrapXPct = xPct,
            wrapYDp = 0,
            badgeKey = fallbackWrap,
            badgeLabel = badgeTextFor(fallbackWrap),
        )
    } else {
        ContinuousMobileWrapPlacement(
            wrapMode = "none",
            widthPercent = currentWidthPercent.coerceIn(20, 100),
            wrapXPct = null,
            wrapYDp = null,
            badgeKey = "none",
            badgeLabel = "上下包裹",
        )
    }
}
