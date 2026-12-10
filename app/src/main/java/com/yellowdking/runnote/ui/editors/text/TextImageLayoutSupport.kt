package com.yellowdking.runnote.ui.editors

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.ContinuousMobileWrapPlacement
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.MOBILE_WRAP_EDGE_MAGNET_DP
import com.yellowdking.runnote.data.MOBILE_WRAP_EXIT_THRESHOLD_DP
import com.yellowdking.runnote.data.MobileWrapBoundaryAction
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.PdfPreviewSession
import com.yellowdking.runnote.data.ReplacedAssetResult
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VideoAttachmentData
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceSegment
import com.yellowdking.runnote.data.computeContinuousMobileWrapPlacement
import com.yellowdking.runnote.data.computePinchLinearImageResizeFloat
import com.yellowdking.runnote.data.effectiveImageWrapLeftPct
import com.yellowdking.runnote.data.encodeDocAttachmentJson
import com.yellowdking.runnote.data.encodeVideoAttachmentJson
import com.yellowdking.runnote.data.encodeVoiceNoteContent
import com.yellowdking.runnote.data.formatImageAltMeta
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseGfmTableCells
import com.yellowdking.runnote.data.parseGifMeta
import com.yellowdking.runnote.data.parseImageAltMeta
import com.yellowdking.runnote.data.parseImageAltMetaFull
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.resolveContinuousWrapEntryWidthPercent
import com.yellowdking.runnote.data.resolveImageDragWrapMode
import com.yellowdking.runnote.data.resolveImageDragWrapModeWithHysteresis
import com.yellowdking.runnote.data.resolveImageWrapBadgeKey
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import com.yellowdking.runnote.data.utcNowIso
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val INLINE_IMAGE_LONG_PRESS_MS: Long = 500L
internal const val SELECTED_IMAGE_DRAG_SLOP_DP: Float = 12f

internal enum class ImageTapAction {
    SELECT,
    PREVIEW,
}

internal data class ImageGesturePolicy(
    val allow2DDrag: Boolean,
    val tapAction: ImageTapAction,
    val showDeleteButton: Boolean,
)

internal fun resolveImageTapAndDragPolicy(
    isSelected: Boolean,
    readOnly: Boolean,
): ImageGesturePolicy = when {
    readOnly -> ImageGesturePolicy(
        allow2DDrag = false,
        tapAction = ImageTapAction.PREVIEW,
        showDeleteButton = false,
    )
    isSelected -> ImageGesturePolicy(
        allow2DDrag = true,
        tapAction = ImageTapAction.PREVIEW,
        showDeleteButton = true,
    )
    else -> ImageGesturePolicy(
        allow2DDrag = false,
        tapAction = ImageTapAction.SELECT,
        showDeleteButton = false,
    )
}

internal fun Modifier.clearImageSelectionOnBlankTap(
    enabled: () -> Boolean,
    onClearSelection: () -> Unit,
): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        val firstDown = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        if (!enabled() || firstDown.isConsumed) {
            return@awaitEachGesture
        }
        val startPos = firstDown.position
        val slopPx = viewConfiguration.touchSlop
        var validTap = true

        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Final)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                val up = event.changes.firstOrNull { it.id == firstDown.id } ?: event.changes.firstOrNull()
                if (validTap && up != null && !up.isConsumed && (up.position - startPos).getDistance() < slopPx) {
                    onClearSelection()
                }
                break
            }
            if (pressed.size >= 2 || event.changes.any { it.isConsumed }) {
                validTap = false
            } else {
                val cur = pressed.firstOrNull { it.id == firstDown.id } ?: pressed[0]
                if ((cur.position - startPos).getDistance() >= slopPx) {
                    validTap = false
                }
            }
        }
    }
}

internal class CoordsHolder(var coords: LayoutCoordinates? = null)

internal val LocalUnifiedImageStageCoords = compositionLocalOf<CoordsHolder?> { null }

internal fun mapCardLocalPointerToRoot(
    cardCoordsHolder: CoordsHolder,
    localPointerInCard: Offset,
): Offset {
    val cardCoords = cardCoordsHolder.coords
    return if (cardCoords != null && cardCoords.isAttached) {
        cardCoords.localToRoot(localPointerInCard)
    } else {
        localPointerInCard
    }
}

internal fun mapCardLocalPointerToStage(
    stageCoordsHolder: CoordsHolder?,
    cardCoordsHolder: CoordsHolder,
    localPointerInCard: Offset,
    fallbackFingerInRoot: Offset = Offset.Zero,
): Offset {
    val stageCoords = stageCoordsHolder?.coords
    val cardCoords = cardCoordsHolder.coords
    if (stageCoords != null && stageCoords.isAttached && cardCoords != null && cardCoords.isAttached) {
        return stageCoords.localPositionOf(cardCoords, localPointerInCard)
    }
    if (stageCoords != null && stageCoords.isAttached) {
        return fallbackFingerInRoot - stageCoords.positionInRoot()
    }
    return fallbackFingerInRoot
}

internal fun mapRootPointerToStage(
    stageCoordsHolder: CoordsHolder?,
    fingerInRoot: Offset,
): Offset {
    val stageCoords = stageCoordsHolder?.coords
    return if (stageCoords != null && stageCoords.isAttached) {
        fingerInRoot - stageCoords.positionInRoot()
    } else {
        fingerInRoot
    }
}

/**
 * Pure synchronous layout-coordinate pointer mapping:
 * When the card's `.offset` moves synchronously in the layout pass to `liveCardOffsetInStage`,
 * hit-testing delivers `localPointerInCard = trueFingerInStage - liveCardOffsetInStage`.
 * Querying the live `LayoutCoordinates` reference box (`liveCardOffsetInStage + localPointerInCard`)
 * recovers `trueFingerInStage` with 0.00px 1-frame phase lag on every frame!
 */
internal fun mapMovingCardLocalPointerSynchronouslyToStage(
    liveCardOffsetInStagePx: Offset,
    localPointerInCardPx: Offset,
): Offset = liveCardOffsetInStagePx + localPointerInCardPx

internal data class NoteBodyContainerBounds(
    val leftInRootPx: Float = 0f,
    val widthPx: Float = 0f,
)

internal val LocalNoteBodyContainerBounds = compositionLocalOf { NoteBodyContainerBounds() }

internal class NoteEditorScrollBridge(
    val scrollState: ScrollState,
) {
    var viewportTopInRootPx: Float by mutableFloatStateOf(0f)
    var viewportBottomInRootPx: Float by mutableFloatStateOf(0f)
}

internal val LocalNoteEditorScrollBridge = compositionLocalOf<NoteEditorScrollBridge?> { null }

internal fun imageWrapModeBadgeLabel(wrapMode: String): String = when (wrapMode) {
    "left" -> "左环绕"
    "around" -> "四周环绕"
    "right" -> "右环绕"
    else -> "上下包裹"
}

internal fun computeRelativeContainerXFraction(
    fingerInRootX: Float,
    containerBounds: NoteBodyContainerBounds,
    fallbackLeftPx: Float,
    fallbackWidthPx: Float,
): Float {
    val baseLeft = if (containerBounds.widthPx > 1f) containerBounds.leftInRootPx else fallbackLeftPx
    val baseWidth = if (containerBounds.widthPx > 1f) containerBounds.widthPx else fallbackWidthPx.coerceAtLeast(1f)
    return ((fingerInRootX - baseLeft) / baseWidth).coerceIn(0f, 1f)
}

internal data class VaultRenderedAssetState(
    val bitmap: ImageBitmap? = null,
    val rawBytes: ByteArray? = null,
    val mime: String = "image/png",
    val isAnimatedGif: Boolean = false,
)

@Suppress("DEPRECATION")
@Composable
internal fun rememberVaultAssetState(
    assetId: String,
    vault: VaultManager,
    maxDim: Int,
): VaultRenderedAssetState {
    var state by remember(assetId) { mutableStateOf(VaultRenderedAssetState()) }

    LaunchedEffect(assetId) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, mime) = vault.getAssetBytes(assetId)
                val gifMeta = parseGifMeta(bytes)
                val firstBmp = decodeSampledImageBitmap(bytes, maxDim = maxDim)
                Triple(bytes to mime, gifMeta, firstBmp)
            }.getOrNull()
        } ?: return@LaunchedEffect

        val (bytesAndMime, gifMeta, firstBmp) = loaded
        val (bytes, mime) = bytesAndMime
        val effMime = if (gifMeta.isGif) "image/gif" else mime
        state = VaultRenderedAssetState(
            bitmap = firstBmp,
            rawBytes = bytes,
            mime = effMime,
            isAnimatedGif = gifMeta.isAnimated,
        )
        if (!gifMeta.isAnimated) return@LaunchedEffect

        val movie = withContext(Dispatchers.Default) {
            runCatching { android.graphics.Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        } ?: return@LaunchedEffect
        val mw = movie.width()
        val mh = movie.height()
        if (mw <= 0 || mh <= 0) return@LaunchedEffect

        val animCap = min(maxDim, 840)
        val scale = min(1f, animCap.toFloat() / max(mw, mh).toFloat())
        val cw = max(2, (mw * scale).toInt())
        val ch = max(2, (mh * scale).toInt())
        val buffers = Array(3) { Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888) }
        val canvases = Array(3) { idx -> android.graphics.Canvas(buffers[idx]) }
        val durMs = max(if (movie.duration() > 0) movie.duration() else gifMeta.totalDurationMs, 400)
        val startMs = SystemClock.uptimeMillis()
        var slot = 0

        while (isActive) {
            val relMs = ((SystemClock.uptimeMillis() - startMs) % durMs.toLong()).toInt()
            val curSlot = slot
            val nextBmp = withContext(Dispatchers.Default) {
                val targetBuf = buffers[curSlot]
                val targetCanvas = canvases[curSlot]
                targetBuf.eraseColor(android.graphics.Color.TRANSPARENT)
                targetCanvas.save()
                targetCanvas.scale(scale, scale)
                movie.setTime(relMs)
                movie.draw(targetCanvas, 0f, 0f)
                targetCanvas.restore()
                targetBuf.prepareToDraw()
                targetBuf.asImageBitmap()
            }
            slot = (slot + 1) % 3
            state = state.copy(bitmap = nextBmp)
            delay(80L)
        }
    }
    return state
}

private fun Modifier.inlineImageSingleFingerGestures(
    key1: Any,
    cardCoordsHolder: CoordsHolder,
    stageCoordsHolder: CoordsHolder? = null,
    getCardWidthPx: () -> Float = { 1f },
    anchorRootYRef: FloatArray,
    dragUndoRecordedRef: BooleanArray,
    canTap: () -> Boolean,
    onTap: () -> Unit,
    enable2DDrag: () -> Boolean,
    getCurrentWrapMode: () -> String,
    canWrapDrag: () -> Boolean,
    computeRelXFractionFromRootX: (fingerInRootX: Float) -> Float,
    onContinuousDragInStage: (() -> ((fingerInStage: Offset, grabRatioX: Float, grabOffsetYPx: Float) -> String?)?) = { null },
    onContinuousDragFingerInRoot: (() -> ((fingerInRoot: Offset, grabRatioX: Float, grabOffsetYPx: Float) -> String?)?) = { null },
    onDragVisualUpdate: (active: Boolean, visualOffsetPx: Offset, badgeWrapMode: String?) -> Unit,
    onDragMutationStartOnce: () -> Unit,
    onLiveWrapChange: (String) -> Unit,
    canMoveUp: () -> Boolean,
    onMoveUp: () -> Unit,
    canMoveDown: () -> Boolean,
    onMoveDown: () -> Unit,
    onFingerRootYChanged: (Float) -> Unit,
    onFingerRootStateChanged: (Offset, Float, Float) -> Unit = { _, _, _ -> },
    onDragFinished: () -> Unit,
    enableLongPressOcr: () -> Boolean,
    onLongPressOcr: () -> Unit,
): Modifier = this.pointerInput(key1) {
    awaitEachGesture {
        val firstDown = awaitFirstDown(requireUnconsumed = false)
        if (firstDown.isConsumed) {
            return@awaitEachGesture
        }

        val startCardW = getCardWidthPx().coerceAtLeast(1f)
        val grabRatioX = (firstDown.position.x / startCardW).coerceIn(0.08f, 0.92f)
        val grabOffsetYPx = firstDown.position.y.coerceAtLeast(0f)
        val startFingerRoot = mapCardLocalPointerToRoot(cardCoordsHolder, firstDown.position)
        onFingerRootYChanged(startFingerRoot.y)
        onFingerRootStateChanged(startFingerRoot, grabRatioX, grabOffsetYPx)
        val downAtMs = SystemClock.uptimeMillis()
        val touchSlopPx = viewConfiguration.touchSlop
        val longPressStationarySlopPx = 10.dp.toPx()
        val selectedDragSlopPx = SELECTED_IMAGE_DRAG_SLOP_DP.dp.toPx()
        val verticalStepPx = 44.dp.toPx()
        val maxVisualOffsetPx = 14.dp.toPx()

        var tapCandidate = true
        var longPressCandidate = enableLongPressOcr()
        var posDragCandidate = enable2DDrag()
        var longPressFired = false
        var drag2DActive = false
        var cancelledByScrollOrMulti = false
        var anchorRootX = startFingerRoot.x
        anchorRootYRef[0] = startFingerRoot.y
        dragUndoRecordedRef[0] = false
        var liveWrapMode = getCurrentWrapMode().let { if (it == "left" || it == "right") it else "none" }

        fun recordDragUndoOnce() {
            if (!dragUndoRecordedRef[0]) {
                dragUndoRecordedRef[0] = true
                onDragMutationStartOnce()
            }
        }

        try {
            while (true) {
                val event = if (
                    longPressCandidate &&
                    !longPressFired &&
                    !drag2DActive &&
                    !cancelledByScrollOrMulti
                ) {
                    val elapsed = SystemClock.uptimeMillis() - downAtMs
                    if (elapsed >= INLINE_IMAGE_LONG_PRESS_MS) {
                        longPressFired = true
                        tapCandidate = false
                        posDragCandidate = false
                        onLongPressOcr()
                        awaitPointerEvent()
                    } else {
                        val waitMs = (INLINE_IMAGE_LONG_PRESS_MS - elapsed).coerceAtLeast(1L)
                        val timed = withTimeoutOrNull(waitMs) { awaitPointerEvent() }
                        if (timed == null) {
                            longPressFired = true
                            tapCandidate = false
                            posDragCandidate = false
                            onLongPressOcr()
                            continue
                        }
                        timed
                    }
                } else {
                    awaitPointerEvent()
                }

                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    if (drag2DActive) {
                        drag2DActive = false
                        event.changes.forEach { it.consume() }
                        onDragVisualUpdate(false, Offset.Zero, null)
                        onDragFinished()
                    } else if (longPressFired) {
                        event.changes.forEach { it.consume() }
                    } else if (tapCandidate && !cancelledByScrollOrMulti) {
                        val up = event.changes.firstOrNull { it.id == firstDown.id } ?: event.changes.firstOrNull()
                        if (up != null && !up.isConsumed) {
                            val upRoot = mapCardLocalPointerToRoot(cardCoordsHolder, up.position)
                            if ((upRoot - startFingerRoot).getDistance() < longPressStationarySlopPx) {
                                up.consume()
                                if (canTap()) {
                                    onTap()
                                }
                            }
                        }
                    }
                    break
                }

                if (pressed.size >= 2) {
                    cancelledByScrollOrMulti = true
                    tapCandidate = false
                    longPressCandidate = false
                    posDragCandidate = false
                    if (drag2DActive) {
                        drag2DActive = false
                        onDragVisualUpdate(false, Offset.Zero, null)
                        onDragFinished()
                    }
                    continue
                }

                if (cancelledByScrollOrMulti) {
                    continue
                }

                val primary = pressed.firstOrNull { it.id == firstDown.id } ?: pressed[0]
                val fingerInRoot = mapCardLocalPointerToRoot(cardCoordsHolder, primary.position)
                onFingerRootYChanged(fingerInRoot.y)
                onFingerRootStateChanged(fingerInRoot, grabRatioX, grabOffsetYPx)

                if (drag2DActive) {
                    val stageHandler = onContinuousDragInStage()
                    if (stageHandler != null) {
                        recordDragUndoOnce()
                        val fingerInStage = mapCardLocalPointerToStage(
                            stageCoordsHolder = stageCoordsHolder,
                            cardCoordsHolder = cardCoordsHolder,
                            localPointerInCard = primary.position,
                            fallbackFingerInRoot = fingerInRoot,
                        )
                        val badgeKey = stageHandler(fingerInStage, grabRatioX, grabOffsetYPx)
                        onDragVisualUpdate(true, Offset.Zero, badgeKey)
                        primary.consume()
                        continue
                    }
                    val continuousHandler = onContinuousDragFingerInRoot()
                    if (continuousHandler != null) {
                        recordDragUndoOnce()
                        val badgeKey = continuousHandler(fingerInRoot, grabRatioX, grabOffsetYPx)
                        onDragVisualUpdate(true, Offset.Zero, badgeKey)
                        primary.consume()
                        continue
                    }

                    if (canWrapDrag()) {
                        val relX = computeRelXFractionFromRootX(fingerInRoot.x)
                        val nextWrap = resolveImageDragWrapModeWithHysteresis(relX, liveWrapMode)
                        if (nextWrap != liveWrapMode) {
                            recordDragUndoOnce()
                            liveWrapMode = nextWrap
                            anchorRootX = fingerInRoot.x
                            onLiveWrapChange(nextWrap)
                        }
                    }

                    val dy = fingerInRoot.y - anchorRootYRef[0]
                    if (dy <= -verticalStepPx) {
                        anchorRootYRef[0] = fingerInRoot.y
                        if (canMoveUp()) {
                            recordDragUndoOnce()
                            onMoveUp()
                        }
                    } else if (dy >= verticalStepPx) {
                        anchorRootYRef[0] = fingerInRoot.y
                        if (canMoveDown()) {
                            recordDragUndoOnce()
                            onMoveDown()
                        }
                    }

                    val visDx = ((fingerInRoot.x - anchorRootX) * 0.25f).coerceIn(-maxVisualOffsetPx, maxVisualOffsetPx)
                    val visDy = ((fingerInRoot.y - anchorRootYRef[0]) * 0.32f).coerceIn(-maxVisualOffsetPx, maxVisualOffsetPx)
                    val badgeMode = if (canWrapDrag()) liveWrapMode else null
                    onDragVisualUpdate(true, Offset(visDx, visDy), badgeMode)
                    primary.consume()
                    continue
                }

                if (longPressFired) {
                    primary.consume()
                    continue
                }

                if (primary.isConsumed) {
                    cancelledByScrollOrMulti = true
                    tapCandidate = false
                    longPressCandidate = false
                    posDragCandidate = false
                    continue
                }

                val totalDx = fingerInRoot.x - startFingerRoot.x
                val totalDy = fingerInRoot.y - startFingerRoot.y
                val dist = hypot(totalDx, totalDy)
                if (dist >= longPressStationarySlopPx) {
                    longPressCandidate = false
                    tapCandidate = false
                }

                if (!posDragCandidate) {
                    // Unselected / non-draggable state: ZERO pointer consumption so outer verticalScroll passes through 100%
                    if (dist > touchSlopPx || dist >= longPressStationarySlopPx) {
                        cancelledByScrollOrMulti = true
                        tapCandidate = false
                        longPressCandidate = false
                    }
                } else if (dist >= selectedDragSlopPx) {
                    drag2DActive = true
                    longPressCandidate = false
                    tapCandidate = false
                    anchorRootX = fingerInRoot.x
                    anchorRootYRef[0] = fingerInRoot.y
                    val stageHandler = onContinuousDragInStage()
                    if (stageHandler != null) {
                        recordDragUndoOnce()
                        val fingerInStage = mapCardLocalPointerToStage(
                            stageCoordsHolder = stageCoordsHolder,
                            cardCoordsHolder = cardCoordsHolder,
                            localPointerInCard = primary.position,
                            fallbackFingerInRoot = fingerInRoot,
                        )
                        val badgeKey = stageHandler(fingerInStage, grabRatioX, grabOffsetYPx)
                        onDragVisualUpdate(true, Offset.Zero, badgeKey)
                        primary.consume()
                        continue
                    }
                    val continuousHandler = onContinuousDragFingerInRoot()
                    if (continuousHandler != null) {
                        recordDragUndoOnce()
                        val badgeKey = continuousHandler(fingerInRoot, grabRatioX, grabOffsetYPx)
                        onDragVisualUpdate(true, Offset.Zero, badgeKey)
                        primary.consume()
                        continue
                    }
                    liveWrapMode = getCurrentWrapMode().let { if (it == "left" || it == "right") it else "none" }
                    if (canWrapDrag()) {
                        val relX = computeRelXFractionFromRootX(fingerInRoot.x)
                        val nextWrap = resolveImageDragWrapModeWithHysteresis(relX, liveWrapMode)
                        if (nextWrap != liveWrapMode) {
                            recordDragUndoOnce()
                            liveWrapMode = nextWrap
                            onLiveWrapChange(nextWrap)
                        }
                    }
                    val badgeMode = if (canWrapDrag()) liveWrapMode else null
                    onDragVisualUpdate(true, Offset.Zero, badgeMode)
                    primary.consume()
                } else if (primary.position != primary.previousPosition) {
                    // Selected state: prevent outer verticalScroll (8.dp slop) from hijacking vertical drag before 12.dp
                    primary.consume()
                }
            }
        } finally {
            if (drag2DActive) {
                onDragVisualUpdate(false, Offset.Zero, null)
                onDragFinished()
            }
        }
    }
}

private fun Modifier.twoFingerLinearPinchResize(
    enabled: Boolean,
    key1: Any,
    getWrapMode: () -> String,
    getCurrentPctFloat: () -> Float,
    onPinchStart: () -> Unit,
    onPinchUpdate: (Float) -> Unit,
    onPinchEnd: (Float) -> Unit,
): Modifier {
    if (!enabled) return this
    return this.pointerInput(key1) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pinchActive = false
            var initialSpan = 0f
            var pinchStartPct = 100f
            var activeWrap = getWrapMode()
            var maxPct = if (activeWrap == "left" || activeWrap == "right") 65f else 100f

            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    break
                }
                if (pressed.size >= 2) {
                    val p0 = pressed[0].position
                    val p1 = pressed[1].position
                    val span = (p0 - p1).getDistance()
                    if (!pinchActive) {
                        if (span >= 12f) {
                            pinchActive = true
                            initialSpan = span
                            activeWrap = getWrapMode()
                            maxPct = if (activeWrap == "left" || activeWrap == "right") 65f else 100f
                            pinchStartPct = getCurrentPctFloat().coerceIn(20f, maxPct)
                            onPinchStart()
                        }
                    } else if (initialSpan >= 12f && span > 0f) {
                        val nextFloat = computePinchLinearImageResizeFloat(
                            startPct = pinchStartPct,
                            cumulativeScale = span / initialSpan,
                            wrapMode = activeWrap,
                        )
                        onPinchUpdate(nextFloat)
                    }
                    event.changes.forEach { it.consume() }
                } else if (pinchActive) {
                    event.changes.forEach { it.consume() }
                }
            }

            if (pinchActive) {
                onPinchEnd(getCurrentPctFloat().coerceIn(20f, maxPct))
            }
        }
    }
}

@Composable
internal fun InlineAssetImageBlock(
    assetId: String,
    vault: VaultManager,
    onClick: () -> Unit,
    instanceKey: Any = assetId,
    widthFraction: Float = 1f,
    wrapMode: String = "none",
    wrapXPct: Float? = null,
    fillContainerWidth: Boolean = false,
    initialWidthPercent: Int = (widthFraction * 100f).roundToInt(),
    ocrBusy: Boolean = false,
    isSelected: Boolean = false,
    onSelect: (() -> Unit)? = null,
    readOnly: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onDragStart: (() -> Unit)? = null,
    onDragCommit: (() -> Unit)? = null,
    onResizeStart: (() -> Unit)? = null,
    onLivePctChange: ((Float, Boolean) -> Unit)? = null,
    onResizeChange: ((Int) -> Unit)? = null,
    onWrapChange: ((String) -> Unit)? = null,
    onContinuousDragInStage: ((fingerInStage: Offset, grabRatioX: Float, grabOffsetYPx: Float) -> String?)? = null,
    onContinuousDragFingerInRoot: ((fingerInRoot: Offset, grabRatioX: Float, grabOffsetYPx: Float) -> String?)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    onLongPressOcr: (() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val liftedShadowPx = with(density) { 10.dp.toPx() }
    val containerBounds = LocalNoteBodyContainerBounds.current
    val scrollBridge = LocalNoteEditorScrollBridge.current
    val stageCoordsHolder = LocalUnifiedImageStageCoords.current
    val cardCoordsHolder = remember(instanceKey) { CoordsHolder() }
    val assetState = rememberVaultAssetState(assetId = assetId, vault = vault, maxDim = 2048)
    val bitmap = assetState.bitmap
    val policy = resolveImageTapAndDragPolicy(
        isSelected = isSelected,
        readOnly = readOnly || onSelect == null,
    )
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65f else 100f
    val targetPctFloat = if (fillContainerWidth) {
        initialWidthPercent.toFloat().coerceIn(20f, maxPct)
    } else {
        (widthFraction * 100f).coerceIn(20f, maxPct)
    }

    var pinchingResize by remember(instanceKey) { mutableStateOf(false) }
    var isDragging2D by remember(instanceKey) { mutableStateOf(false) }
    var dragVisualOffset by remember(instanceKey) { mutableStateOf(Offset.Zero) }
    var dragWrapPreview by remember(instanceKey) { mutableStateOf<String?>(null) }
    var livePctFloat by remember(instanceKey) { mutableFloatStateOf(targetPctFloat) }
    var lastGestureEndUptimeMs by remember(instanceKey) { mutableLongStateOf(0L) }
    var cardWidthPx by remember(instanceKey) { mutableFloatStateOf(0f) }
    var dragFingerRootY by remember(instanceKey) { mutableFloatStateOf(0f) }
    var dragFingerRoot by remember(instanceKey) { mutableStateOf(Offset.Zero) }
    var activeGrabRatioX by remember(instanceKey) { mutableFloatStateOf(0.5f) }
    var activeGrabOffsetYPx by remember(instanceKey) { mutableFloatStateOf(0f) }
    val anchorRootYRef = remember(instanceKey) { floatArrayOf(0f) }
    val dragUndoRecordedRef = remember(instanceKey) { booleanArrayOf(false) }

    val latestCardWidthPx by rememberUpdatedState(cardWidthPx)
    val latestPolicy by rememberUpdatedState(policy)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnClick by rememberUpdatedState(onClick)
    val latestOnDragStart by rememberUpdatedState(onDragStart ?: onResizeStart)
    val latestOnDragCommit by rememberUpdatedState(onDragCommit)
    val latestOnResize by rememberUpdatedState(onResizeChange)
    val latestOnResizeStart by rememberUpdatedState(onResizeStart)
    val latestOnLivePct by rememberUpdatedState(onLivePctChange)
    val latestOnWrapChange by rememberUpdatedState(onWrapChange)
    val latestOnContinuousDragInStage by rememberUpdatedState(onContinuousDragInStage)
    val latestOnContinuousDrag by rememberUpdatedState(onContinuousDragFingerInRoot)
    val latestCanMoveUp by rememberUpdatedState(canMoveUp)
    val latestCanMoveDown by rememberUpdatedState(canMoveDown)
    val latestOnMoveUp by rememberUpdatedState(onMoveUp)
    val latestOnMoveDown by rememberUpdatedState(onMoveDown)
    val latestOnLongPressOcr by rememberUpdatedState(onLongPressOcr)
    val latestOcrBusy by rememberUpdatedState(ocrBusy)
    val latestWrapMode by rememberUpdatedState(wrapMode)
    val latestLivePct by rememberUpdatedState(livePctFloat)
    val latestContainerBounds by rememberUpdatedState(containerBounds)

    LaunchedEffect(targetPctFloat, pinchingResize) {
        if (!pinchingResize) {
            livePctFloat = targetPctFloat
        }
    }

    LaunchedEffect(isDragging2D, scrollBridge) {
        if (!isDragging2D || scrollBridge == null) return@LaunchedEffect
        val edgeZonePx = with(density) { 56.dp.toPx() }
        val maxScrollPerFramePx = with(density) { 14.dp.toPx() }
        val moveStepPx = with(density) { 44.dp.toPx() }
        while (isActive) {
            withFrameMillis { }
            val vpTop = scrollBridge.viewportTopInRootPx
            val vpBottom = scrollBridge.viewportBottomInRootPx
            if (vpBottom <= vpTop + edgeZonePx * 2f) continue
            val fy = dragFingerRootY
            val velocityPx = when {
                fy < vpTop + edgeZonePx && scrollBridge.scrollState.canScrollBackward -> {
                    val ratio = ((vpTop + edgeZonePx - fy) / edgeZonePx).coerceIn(0.15f, 1f)
                    -maxScrollPerFramePx * ratio
                }
                fy > vpBottom - edgeZonePx && scrollBridge.scrollState.canScrollForward -> {
                    val ratio = ((fy - (vpBottom - edgeZonePx)) / edgeZonePx).coerceIn(0.15f, 1f)
                    maxScrollPerFramePx * ratio
                }
                else -> 0f
            }
            if (abs(velocityPx) > 0.5f) {
                val consumed = scrollBridge.scrollState.scrollBy(velocityPx)
                if (abs(consumed) > 0.5f) {
                    val stageHandler = latestOnContinuousDragInStage
                    val contHandler = latestOnContinuousDrag
                    if (stageHandler != null) {
                        withFrameMillis { }
                        if (!dragUndoRecordedRef[0]) {
                            dragUndoRecordedRef[0] = true
                            latestOnDragStart?.invoke()
                        }
                        val stagePt = mapRootPointerToStage(stageCoordsHolder, dragFingerRoot)
                        dragWrapPreview = stageHandler(stagePt, activeGrabRatioX, activeGrabOffsetYPx)
                    } else if (contHandler != null) {
                        if (!dragUndoRecordedRef[0]) {
                            dragUndoRecordedRef[0] = true
                            latestOnDragStart?.invoke()
                        }
                        dragWrapPreview = contHandler(dragFingerRoot, activeGrabRatioX, activeGrabOffsetYPx)
                    } else {
                        anchorRootYRef[0] -= consumed
                        val dy = fy - anchorRootYRef[0]
                        if (dy <= -moveStepPx && latestOnMoveUp != null && latestCanMoveUp) {
                            anchorRootYRef[0] = fy
                            if (!dragUndoRecordedRef[0]) {
                                dragUndoRecordedRef[0] = true
                                latestOnDragStart?.invoke()
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnMoveUp?.invoke()
                        } else if (dy >= moveStepPx && latestOnMoveDown != null && latestCanMoveDown) {
                            anchorRootYRef[0] = fy
                            if (!dragUndoRecordedRef[0]) {
                                dragUndoRecordedRef[0] = true
                                latestOnDragStart?.invoke()
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnMoveDown?.invoke()
                        }
                    }
                }
            }
        }
    }

    val effFraction = if (fillContainerWidth) 1f else (livePctFloat.coerceIn(20f, 100f) / 100f)
    val isInteracting = pinchingResize || isDragging2D || dragWrapPreview != null
    val borderWidth = when {
        isInteracting -> 2.dp
        isSelected -> 1.5.dp
        else -> 1.dp
    }
    val borderColor = if (isSelected || isInteracting) colors.accent else colors.borderSubtle
    val cardShape = RoundedCornerShape(RunNoteRadii.card)

    val cardContent: @Composable () -> Unit = {
        Surface(
            shape = cardShape,
            color = colors.bgInset,
            border = BorderStroke(borderWidth, borderColor),
            modifier = Modifier
                .fillMaxWidth(effFraction)
                .heightIn(min = 56.dp)
                .onGloballyPositioned { coords ->
                    cardCoordsHolder.coords = coords
                    cardWidthPx = coords.size.width.toFloat()
                }
                .inlineImageSingleFingerGestures(
                    key1 = instanceKey,
                    cardCoordsHolder = cardCoordsHolder,
                    stageCoordsHolder = stageCoordsHolder,
                    getCardWidthPx = { latestCardWidthPx },
                    anchorRootYRef = anchorRootYRef,
                    dragUndoRecordedRef = dragUndoRecordedRef,
                    canTap = {
                        !pinchingResize &&
                            !isDragging2D &&
                            dragWrapPreview == null &&
                            SystemClock.uptimeMillis() - lastGestureEndUptimeMs > 250L
                    },
                    onTap = {
                        when (latestPolicy.tapAction) {
                            ImageTapAction.SELECT -> {
                                focusManager.clearFocus()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnSelect?.invoke()
                            }
                            ImageTapAction.PREVIEW -> {
                                latestOnClick()
                            }
                        }
                    },
                    enable2DDrag = {
                        latestPolicy.allow2DDrag &&
                            !pinchingResize &&
                            (
                                latestOnContinuousDragInStage != null ||
                                    latestOnContinuousDrag != null ||
                                    latestOnWrapChange != null ||
                                    latestOnMoveUp != null ||
                                    latestOnMoveDown != null
                                )
                    },
                    getCurrentWrapMode = { latestWrapMode },
                    canWrapDrag = {
                        (latestOnWrapChange != null || latestOnContinuousDrag != null || latestOnContinuousDragInStage != null) &&
                            !pinchingResize
                    },
                    computeRelXFractionFromRootX = { fingerRootX ->
                        computeRelativeContainerXFraction(
                            fingerInRootX = fingerRootX,
                            containerBounds = latestContainerBounds,
                            fallbackLeftPx = 0f,
                            fallbackWidthPx = max(cardWidthPx, screenWidthPx),
                        )
                    },
                    onContinuousDragInStage = { latestOnContinuousDragInStage },
                    onContinuousDragFingerInRoot = { latestOnContinuousDrag },
                    onDragVisualUpdate = { active, visOffset, badgeMode ->
                        isDragging2D = active
                        dragVisualOffset = visOffset
                        dragWrapPreview = badgeMode
                    },
                    onDragMutationStartOnce = {
                        latestOnDragStart?.invoke()
                    },
                    onLiveWrapChange = { nextWrap ->
                        if (nextWrap != latestWrapMode) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnWrapChange?.invoke(nextWrap)
                        }
                    },
                    canMoveUp = { latestOnMoveUp != null && latestCanMoveUp },
                    onMoveUp = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnMoveUp?.invoke()
                    },
                    canMoveDown = { latestOnMoveDown != null && latestCanMoveDown },
                    onMoveDown = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnMoveDown?.invoke()
                    },
                    onFingerRootYChanged = { dragFingerRootY = it },
                    onFingerRootStateChanged = { rootPt, gRatioX, gOffY ->
                        dragFingerRoot = rootPt
                        activeGrabRatioX = gRatioX
                        activeGrabOffsetYPx = gOffY
                    },
                    onDragFinished = {
                        isDragging2D = false
                        dragVisualOffset = Offset.Zero
                        dragWrapPreview = null
                        lastGestureEndUptimeMs = SystemClock.uptimeMillis()
                        latestOnDragCommit?.invoke()
                    },
                    enableLongPressOcr = { latestOnLongPressOcr != null && !pinchingResize },
                    onLongPressOcr = {
                        lastGestureEndUptimeMs = SystemClock.uptimeMillis()
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (!latestOcrBusy) {
                            latestOnLongPressOcr?.invoke()
                        }
                    },
                )
                .twoFingerLinearPinchResize(
                    enabled = onResizeChange != null,
                    key1 = instanceKey,
                    getWrapMode = { latestWrapMode },
                    getCurrentPctFloat = { latestLivePct },
                    onPinchStart = {
                        isDragging2D = false
                        dragVisualOffset = Offset.Zero
                        dragWrapPreview = null
                        pinchingResize = true
                        latestOnResizeStart?.invoke()
                        latestOnLivePct?.invoke(latestLivePct, true)
                    },
                    onPinchUpdate = { nextFloat ->
                        livePctFloat = nextFloat
                        latestOnLivePct?.invoke(nextFloat, true)
                    },
                    onPinchEnd = { finalFloat ->
                        pinchingResize = false
                        lastGestureEndUptimeMs = SystemClock.uptimeMillis()
                        livePctFloat = finalFloat
                        latestOnLivePct?.invoke(finalFloat, false)
                        latestOnResize?.invoke(finalFloat.roundToInt())
                    },
                )
                .graphicsLayer {
                    scaleX = if (isDragging2D) 1.02f else 1f
                    scaleY = if (isDragging2D) 1.02f else 1f
                    translationX = if (isDragging2D) dragVisualOffset.x else 0f
                    translationY = if (isDragging2D) dragVisualOffset.y else 0f
                    shadowElevation = if (isDragging2D) liftedShadowPx else 0f
                    shape = cardShape
                    clip = false
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("图片", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                    }
                }

                val badgeText = when {
                    dragWrapPreview != null -> imageWrapModeBadgeLabel(dragWrapPreview!!)
                    isDragging2D -> imageWrapModeBadgeLabel(
                        resolveImageWrapBadgeKey(wrapMode, livePctFloat.roundToInt(), wrapXPct)
                    )
                    pinchingResize -> "${livePctFloat.roundToInt()}%"
                    ocrBusy -> "识别中"
                    else -> null
                }
                if (badgeText != null) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgSurface.copy(alpha = 0.92f),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (dragWrapPreview != null || isDragging2D || pinchingResize) colors.accent else colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }

    if (fillContainerWidth) {
        cardContent()
    } else {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = when (wrapMode) {
                "left" -> Alignment.CenterStart
                "right" -> Alignment.CenterEnd
                else -> Alignment.Center
            },
        ) {
            cardContent()
        }
    }
}

@Composable
internal fun EditorInlineImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    instanceKey: Any = assetId,
    widthPercent: Int = 100,
    wrapMode: String = "none",
    wrapXPct: Float? = null,
    fillContainerWidth: Boolean = false,
    isSelected: Boolean = false,
    onSelect: (() -> Unit)? = null,
    readOnly: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRecognizeTable: (() -> Unit)? = null,
    onRectify: () -> Unit = {},
    onRemove: () -> Unit,
    onDragStart: (() -> Unit)? = null,
    onDragCommit: (() -> Unit)? = null,
    onResizeStart: (() -> Unit)? = null,
    onLivePctChange: ((Float, Boolean) -> Unit)? = null,
    onResizeChange: ((Int) -> Unit)? = null,
    onWrapChange: ((String) -> Unit)? = null,
    onContinuousDragInStage: ((fingerInStage: Offset, grabRatioX: Float, grabOffsetYPx: Float) -> String?)? = null,
    onContinuousDragFingerInRoot: ((fingerInRoot: Offset, grabRatioX: Float, grabOffsetYPx: Float) -> String?)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val liftedShadowPx = with(density) { 10.dp.toPx() }
    val containerBounds = LocalNoteBodyContainerBounds.current
    val scrollBridge = LocalNoteEditorScrollBridge.current
    val stageCoordsHolder = LocalUnifiedImageStageCoords.current
    val cardCoordsHolder = remember(instanceKey) { CoordsHolder() }
    val assetState = rememberVaultAssetState(assetId = assetId, vault = vault, maxDim = 2048)
    val bitmap = assetState.bitmap
    val policy = resolveImageTapAndDragPolicy(
        isSelected = isSelected,
        readOnly = readOnly || onSelect == null,
    )
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65f else 100f
    val clampedTarget = widthPercent.toFloat().coerceIn(20f, maxPct)

    var pinchingResize by remember(instanceKey) { mutableStateOf(false) }
    var isDragging2D by remember(instanceKey) { mutableStateOf(false) }
    var dragVisualOffset by remember(instanceKey) { mutableStateOf(Offset.Zero) }
    var dragWrapPreview by remember(instanceKey) { mutableStateOf<String?>(null) }
    var livePctFloat by remember(instanceKey) { mutableFloatStateOf(clampedTarget) }
    var lastGestureEndUptimeMs by remember(instanceKey) { mutableLongStateOf(0L) }
    var lastDispatchedPct by remember(instanceKey) { mutableIntStateOf(widthPercent) }
    var cardWidthPx by remember(instanceKey) { mutableFloatStateOf(0f) }
    var dragFingerRootY by remember(instanceKey) { mutableFloatStateOf(0f) }
    var dragFingerRoot by remember(instanceKey) { mutableStateOf(Offset.Zero) }
    var activeGrabRatioX by remember(instanceKey) { mutableFloatStateOf(0.5f) }
    var activeGrabOffsetYPx by remember(instanceKey) { mutableFloatStateOf(0f) }
    val anchorRootYRef = remember(instanceKey) { floatArrayOf(0f) }
    val dragUndoRecordedRef = remember(instanceKey) { booleanArrayOf(false) }

    val latestCardWidthPx by rememberUpdatedState(cardWidthPx)
    val latestPolicy by rememberUpdatedState(policy)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestWidthPct by rememberUpdatedState(widthPercent)
    val latestWrapMode by rememberUpdatedState(wrapMode)
    val latestOcrBusy by rememberUpdatedState(ocrBusy)
    val latestCanMoveUp by rememberUpdatedState(canMoveUp)
    val latestCanMoveDown by rememberUpdatedState(canMoveDown)
    val latestOnPreview by rememberUpdatedState(onPreview)
    val latestOnOcr by rememberUpdatedState(onOcr)
    val latestOnDragStart by rememberUpdatedState(onDragStart ?: onResizeStart)
    val latestOnDragCommit by rememberUpdatedState(onDragCommit)
    val latestOnResize by rememberUpdatedState(onResizeChange)
    val latestOnResizeStart by rememberUpdatedState(onResizeStart)
    val latestOnLivePct by rememberUpdatedState(onLivePctChange)
    val latestOnWrapChange by rememberUpdatedState(onWrapChange)
    val latestOnContinuousDragInStage by rememberUpdatedState(onContinuousDragInStage)
    val latestOnContinuousDrag by rememberUpdatedState(onContinuousDragFingerInRoot)
    val latestOnMoveUp by rememberUpdatedState(onMoveUp)
    val latestOnMoveDown by rememberUpdatedState(onMoveDown)
    val latestLivePct by rememberUpdatedState(livePctFloat)
    val latestContainerBounds by rememberUpdatedState(containerBounds)

    LaunchedEffect(clampedTarget, pinchingResize) {
        if (!pinchingResize) {
            livePctFloat = clampedTarget
            lastDispatchedPct = clampedTarget.roundToInt()
        }
    }

    LaunchedEffect(isDragging2D, scrollBridge) {
        if (!isDragging2D || scrollBridge == null) return@LaunchedEffect
        val edgeZonePx = with(density) { 56.dp.toPx() }
        val maxScrollPerFramePx = with(density) { 14.dp.toPx() }
        val moveStepPx = with(density) { 44.dp.toPx() }
        while (isActive) {
            withFrameMillis { }
            val vpTop = scrollBridge.viewportTopInRootPx
            val vpBottom = scrollBridge.viewportBottomInRootPx
            if (vpBottom <= vpTop + edgeZonePx * 2f) continue
            val fy = dragFingerRootY
            val velocityPx = when {
                fy < vpTop + edgeZonePx && scrollBridge.scrollState.canScrollBackward -> {
                    val ratio = ((vpTop + edgeZonePx - fy) / edgeZonePx).coerceIn(0.15f, 1f)
                    -maxScrollPerFramePx * ratio
                }
                fy > vpBottom - edgeZonePx && scrollBridge.scrollState.canScrollForward -> {
                    val ratio = ((fy - (vpBottom - edgeZonePx)) / edgeZonePx).coerceIn(0.15f, 1f)
                    maxScrollPerFramePx * ratio
                }
                else -> 0f
            }
            if (abs(velocityPx) > 0.5f) {
                val consumed = scrollBridge.scrollState.scrollBy(velocityPx)
                if (abs(consumed) > 0.5f) {
                    val stageHandler = latestOnContinuousDragInStage
                    val contHandler = latestOnContinuousDrag
                    if (stageHandler != null) {
                        withFrameMillis { }
                        if (!dragUndoRecordedRef[0]) {
                            dragUndoRecordedRef[0] = true
                            latestOnDragStart?.invoke()
                        }
                        val stagePt = mapRootPointerToStage(stageCoordsHolder, dragFingerRoot)
                        dragWrapPreview = stageHandler(stagePt, activeGrabRatioX, activeGrabOffsetYPx)
                    } else if (contHandler != null) {
                        if (!dragUndoRecordedRef[0]) {
                            dragUndoRecordedRef[0] = true
                            latestOnDragStart?.invoke()
                        }
                        dragWrapPreview = contHandler(dragFingerRoot, activeGrabRatioX, activeGrabOffsetYPx)
                    } else {
                        anchorRootYRef[0] -= consumed
                        val dy = fy - anchorRootYRef[0]
                        if (dy <= -moveStepPx && latestOnMoveUp != null && latestCanMoveUp) {
                            anchorRootYRef[0] = fy
                            if (!dragUndoRecordedRef[0]) {
                                dragUndoRecordedRef[0] = true
                                latestOnDragStart?.invoke()
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnMoveUp?.invoke()
                        } else if (dy >= moveStepPx && latestOnMoveDown != null && latestCanMoveDown) {
                            anchorRootYRef[0] = fy
                            if (!dragUndoRecordedRef[0]) {
                                dragUndoRecordedRef[0] = true
                                latestOnDragStart?.invoke()
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnMoveDown?.invoke()
                        }
                    }
                }
            }
        }
    }

    val effFraction = if (fillContainerWidth) 1f else (livePctFloat.coerceIn(20f, 100f) / 100f)
    val isInteracting = pinchingResize || isDragging2D || dragWrapPreview != null
    val borderWidth = when {
        isInteracting -> 2.dp
        isSelected -> 1.5.dp
        else -> 1.dp
    }
    val borderColor = if (isSelected || isInteracting) colors.accent else colors.borderSubtle
    val cardShape = RoundedCornerShape(RunNoteRadii.card)

    val cardContent: @Composable () -> Unit = {
        Surface(
            shape = cardShape,
            color = colors.bgInset,
            border = BorderStroke(borderWidth, borderColor),
            modifier = Modifier
                .fillMaxWidth(effFraction)
                .onGloballyPositioned { coords ->
                    cardCoordsHolder.coords = coords
                    cardWidthPx = coords.size.width.toFloat()
                }
                .inlineImageSingleFingerGestures(
                    key1 = instanceKey,
                    cardCoordsHolder = cardCoordsHolder,
                    stageCoordsHolder = stageCoordsHolder,
                    getCardWidthPx = { latestCardWidthPx },
                    anchorRootYRef = anchorRootYRef,
                    dragUndoRecordedRef = dragUndoRecordedRef,
                    canTap = {
                        !pinchingResize &&
                            !isDragging2D &&
                            dragWrapPreview == null &&
                            SystemClock.uptimeMillis() - lastGestureEndUptimeMs > 250L
                    },
                    onTap = {
                        when (latestPolicy.tapAction) {
                            ImageTapAction.SELECT -> {
                                focusManager.clearFocus()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnSelect?.invoke()
                            }
                            ImageTapAction.PREVIEW -> {
                                latestOnPreview()
                            }
                        }
                    },
                    enable2DDrag = {
                        latestPolicy.allow2DDrag &&
                            !pinchingResize &&
                            (
                                latestOnContinuousDragInStage != null ||
                                    latestOnContinuousDrag != null ||
                                    latestOnWrapChange != null ||
                                    latestOnMoveUp != null ||
                                    latestOnMoveDown != null
                                )
                    },
                    getCurrentWrapMode = { latestWrapMode },
                    canWrapDrag = {
                        (latestOnWrapChange != null || latestOnContinuousDrag != null || latestOnContinuousDragInStage != null) &&
                            !pinchingResize
                    },
                    computeRelXFractionFromRootX = { fingerRootX ->
                        computeRelativeContainerXFraction(
                            fingerInRootX = fingerRootX,
                            containerBounds = latestContainerBounds,
                            fallbackLeftPx = 0f,
                            fallbackWidthPx = max(cardWidthPx, screenWidthPx),
                        )
                    },
                    onContinuousDragInStage = { latestOnContinuousDragInStage },
                    onContinuousDragFingerInRoot = { latestOnContinuousDrag },
                    onDragVisualUpdate = { active, visOffset, badgeMode ->
                        isDragging2D = active
                        dragVisualOffset = visOffset
                        dragWrapPreview = badgeMode
                    },
                    onDragMutationStartOnce = {
                        latestOnDragStart?.invoke()
                    },
                    onLiveWrapChange = { nextWrap ->
                        if (nextWrap != latestWrapMode) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnWrapChange?.invoke(nextWrap)
                        }
                    },
                    canMoveUp = { latestOnMoveUp != null && latestCanMoveUp },
                    onMoveUp = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnMoveUp?.invoke()
                    },
                    canMoveDown = { latestOnMoveDown != null && latestCanMoveDown },
                    onMoveDown = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnMoveDown?.invoke()
                    },
                    onFingerRootYChanged = { dragFingerRootY = it },
                    onFingerRootStateChanged = { rootPt, gRatioX, gOffY ->
                        dragFingerRoot = rootPt
                        activeGrabRatioX = gRatioX
                        activeGrabOffsetYPx = gOffY
                    },
                    onDragFinished = {
                        isDragging2D = false
                        dragVisualOffset = Offset.Zero
                        dragWrapPreview = null
                        lastGestureEndUptimeMs = SystemClock.uptimeMillis()
                        latestOnDragCommit?.invoke()
                    },
                    enableLongPressOcr = { !pinchingResize },
                    onLongPressOcr = {
                        lastGestureEndUptimeMs = SystemClock.uptimeMillis()
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (!latestOcrBusy) {
                            latestOnOcr()
                        }
                    },
                )
                .twoFingerLinearPinchResize(
                    enabled = onResizeChange != null,
                    key1 = instanceKey,
                    getWrapMode = { latestWrapMode },
                    getCurrentPctFloat = { latestLivePct },
                    onPinchStart = {
                        isDragging2D = false
                        dragVisualOffset = Offset.Zero
                        dragWrapPreview = null
                        pinchingResize = true
                        lastDispatchedPct = latestWidthPct
                        latestOnResizeStart?.invoke()
                        latestOnLivePct?.invoke(latestLivePct, true)
                    },
                    onPinchUpdate = { nextFloat ->
                        livePctFloat = nextFloat
                        latestOnLivePct?.invoke(nextFloat, true)
                    },
                    onPinchEnd = { finalFloat ->
                        pinchingResize = false
                        lastGestureEndUptimeMs = SystemClock.uptimeMillis()
                        livePctFloat = finalFloat
                        latestOnLivePct?.invoke(finalFloat, false)
                        val finalInt = finalFloat.roundToInt()
                        lastDispatchedPct = finalInt
                        latestOnResize?.invoke(finalInt)
                    },
                )
                .graphicsLayer {
                    scaleX = if (isDragging2D) 1.02f else 1f
                    scaleY = if (isDragging2D) 1.02f else 1f
                    translationX = if (isDragging2D) dragVisualOffset.x else 0f
                    translationY = if (isDragging2D) dragVisualOffset.y else 0f
                    shadowElevation = if (isDragging2D) liftedShadowPx else 0f
                    shape = cardShape
                    clip = false
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.Center),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("图片", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                    }
                }

                if (policy.showDeleteButton) {
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(colors.bgSurface.copy(alpha = 0.88f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "移除图片",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }

                val badgeText = when {
                    dragWrapPreview != null -> imageWrapModeBadgeLabel(dragWrapPreview!!)
                    isDragging2D -> imageWrapModeBadgeLabel(
                        resolveImageWrapBadgeKey(wrapMode, livePctFloat.roundToInt(), wrapXPct)
                    )
                    pinchingResize -> "${livePctFloat.roundToInt()}%"
                    ocrBusy -> "识别中"
                    else -> null
                }
                if (badgeText != null) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgSurface.copy(alpha = 0.92f),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (dragWrapPreview != null || isDragging2D || pinchingResize) colors.accent else colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }

    if (fillContainerWidth) {
        cardContent()
    } else {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = when (wrapMode) {
                "left" -> Alignment.CenterStart
                "right" -> Alignment.CenterEnd
                else -> Alignment.Center
            },
        ) {
            cardContent()
        }
    }
}

@Composable
internal fun WrappedImageAndTextSegmentRow(
    imgSeg: EditableNoteSegment.Image,
    wrappedTextSeg: EditableNoteSegment.Text?,
    vault: VaultManager,
    ocrBusy: Boolean,
    isSelected: Boolean = false,
    onSelect: (() -> Unit)? = null,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    hasPrevNonEmptyText: Boolean = false,
    hasNextNonEmptyText: Boolean = wrappedTextSeg?.field?.text?.isNotBlank() == true,
    canCrossDownBeyondPairedText: Boolean = false,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRecognizeTable: (() -> Unit)? = null,
    onRectify: () -> Unit,
    onRemove: () -> Unit,
    onDragStart: (() -> Unit)? = null,
    onResizeStart: (() -> Unit)? = null,
    onResizeChange: (Int) -> Unit,
    onWrapChange: (String) -> Unit,
    onContinuousPlacementChange: ((ContinuousMobileWrapPlacement) -> Unit)? = null,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onTextChange: ((TextFieldValue) -> Unit)? = null,
    onTextFocused: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val stageCoordsHolder = remember(imgSeg.uid) { CoordsHolder() }
    val isSideWrapped = (imgSeg.wrapMode == "left" || imgSeg.wrapMode == "right") && wrappedTextSeg != null
    val maxPct = if (isSideWrapped) 65 else 100
    var livePinching by remember(imgSeg.uid) { mutableStateOf(false) }
    var livePct by remember(imgSeg.uid) { mutableFloatStateOf(imgSeg.widthPercent.coerceIn(20, maxPct).toFloat()) }
    var imgCardHeightPx by remember(imgSeg.uid) { mutableIntStateOf(0) }
    var actualTextHeightDp by remember(imgSeg.uid) { mutableFloatStateOf(0f) }
    var lastBoundaryJumpMs by remember(imgSeg.uid) { mutableLongStateOf(0L) }
    var lastBadgeKey by remember(imgSeg.uid) {
        mutableStateOf(resolveImageWrapBadgeKey(imgSeg.wrapMode, imgSeg.widthPercent, imgSeg.wrapXPct))
    }
    val imgCardHeightDp = with(density) { imgCardHeightPx.toDp() }
    val minImgSlotHeightDp = maxOf(56.dp, imgCardHeightDp)

    LaunchedEffect(imgSeg.widthPercent, maxPct, livePinching) {
        if (!livePinching) {
            livePct = imgSeg.widthPercent.coerceIn(20, maxPct).toFloat()
        }
    }

    val pairedText = if (isSideWrapped) wrappedTextSeg else null
    val estimatedFallbackTextHeightDp = remember(pairedText?.field?.text) {
        val raw = pairedText?.field?.text.orEmpty()
        if (raw.isBlank()) {
            0f
        } else {
            val estLines = raw.split('\n').sumOf { ln -> max(1, (ln.length + 17) / 18) }
            (estLines * 24f).coerceAtLeast(24f)
        }
    }
    val effectivePairedTextHeightDp = if (actualTextHeightDp > 1f) actualTextHeightDp else estimatedFallbackTextHeightDp

    val latestImgSeg by rememberUpdatedState(imgSeg)
    val latestIsSideWrapped by rememberUpdatedState(isSideWrapped)
    val latestPairedNonEmpty by rememberUpdatedState(pairedText?.field?.text?.isNotBlank() == true)
    val latestPairedHeightDp by rememberUpdatedState(effectivePairedTextHeightDp)
    val latestHasPrevText by rememberUpdatedState(hasPrevNonEmptyText)
    val latestHasNextText by rememberUpdatedState(hasNextNonEmptyText)
    val latestCanMoveUp by rememberUpdatedState(canMoveUp)
    val latestCanCrossDown by rememberUpdatedState(canCrossDownBeyondPairedText)
    val latestOnContinuousPlacement by rememberUpdatedState(onContinuousPlacementChange)

    CompositionLocalProvider(LocalUnifiedImageStageCoords provides stageCoordsHolder) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    stageCoordsHolder.coords = coords
                },
        ) {
            val containerMaxWidth = maxWidth
            val containerWidthDp = containerMaxWidth.value.coerceAtLeast(120f)
            val containerWidthPx = with(density) { containerMaxWidth.toPx() }.coerceAtLeast(120f)

            val liveLeftPct = if (isSideWrapped) {
                if (livePinching && imgSeg.wrapXPct != null) {
                    val baseCenter = effectiveImageWrapLeftPct(imgSeg.widthPercent, imgSeg.wrapMode, imgSeg.wrapXPct) +
                        imgSeg.widthPercent * 0.5f
                    (baseCenter - livePct * 0.5f).coerceIn(0f, (100f - livePct).coerceAtLeast(0f))
                } else {
                    effectiveImageWrapLeftPct(livePct.roundToInt(), imgSeg.wrapMode, imgSeg.wrapXPct)
                }
            } else {
                ((100f - livePct) * 0.5f).coerceAtLeast(0f)
            }
            val liveYDp = if (isSideWrapped) (imgSeg.wrapYDp ?: 0).coerceIn(0, 4000) else 0
            val cardWidthFraction = (livePct / 100f).coerceIn(0.20f, if (isSideWrapped) 0.65f else 1f)
            val cardWidthDp = containerMaxWidth * cardWidthFraction
            val xOffsetDp = (containerMaxWidth * (liveLeftPct / 100f))
                .coerceIn(0.dp, (containerMaxWidth - cardWidthDp).coerceAtLeast(0.dp))
            val yOffsetDp = liveYDp.dp
            val minContainerHeightDp = maxOf(minImgSlotHeightDp, yOffsetDp + minImgSlotHeightDp)

            val exclusionBox = if (pairedText != null) {
                val imgWidthPx = containerWidthPx * cardWidthFraction
                val imgLeftPx = (containerWidthPx * (liveLeftPct / 100f))
                    .coerceIn(0f, (containerWidthPx - imgWidthPx).coerceAtLeast(0f))
                val imgTopPx = with(density) { yOffsetDp.toPx() }
                val imgHeightPx = max(imgCardHeightPx.toFloat(), with(density) { 56.dp.toPx() })
                computeFourSidedExclusionBox(
                    containerWidthPx = containerWidthPx,
                    imgLeftPx = imgLeftPx,
                    imgTopPx = imgTopPx,
                    imgWidthPx = imgWidthPx,
                    imgHeightPx = imgHeightPx,
                    gapXPx = with(density) { FOUR_SIDED_WRAP_GAP_X_DP.dp.toPx() },
                    gapYPx = with(density) { FOUR_SIDED_WRAP_GAP_Y_DP.dp.toPx() },
                    minSideColPx = with(density) { FOUR_SIDED_MIN_SIDE_COL_DP.dp.toPx() },
                )
            } else {
                null
            }

            val continuousStageDragCallback: ((Offset, Float, Float) -> String?)? = if (onContinuousPlacementChange != null) {
                { fingerInStage, grabRatioX, grabOffsetYPx ->
                    val curSeg = latestImgSeg
                    val startedWrapped = curSeg.wrapMode == "left" || curSeg.wrapMode == "right"
                    val effWForGrab = resolveContinuousWrapEntryWidthPercent(curSeg.widthPercent, startedWrapped)
                    val wrappedCardWidthPx = containerWidthPx * (effWForGrab / 100f)
                    val desiredLeftPx = fingerInStage.x - wrappedCardWidthPx * grabRatioX
                    val desiredTopPx = fingerInStage.y - grabOffsetYPx
                    val desiredLeftDp = with(density) { desiredLeftPx.toDp().value }
                    val desiredTopDp = with(density) { desiredTopPx.toDp().value }

                    val rawPlacement = computeContinuousMobileWrapPlacement(
                        desiredLeftDp = desiredLeftDp,
                        desiredTopDp = desiredTopDp,
                        containerWidthDp = containerWidthDp,
                        currentWidthPercent = curSeg.widthPercent,
                        currentWrapMode = curSeg.wrapMode,
                        hasPairedText = latestIsSideWrapped && latestPairedNonEmpty,
                        pairedTextHeightDp = latestPairedHeightDp,
                        hasPrevText = latestHasPrevText,
                        hasNextText = latestHasNextText,
                        canMoveUpSegment = latestCanMoveUp,
                        canMoveDownSegment = latestCanCrossDown,
                    )

                    val nowMs = SystemClock.uptimeMillis()
                    val placement = if (
                        rawPlacement.boundaryAction != MobileWrapBoundaryAction.STAY &&
                        nowMs - lastBoundaryJumpMs < 150L
                    ) {
                        rawPlacement.copy(
                            boundaryAction = MobileWrapBoundaryAction.STAY,
                            wrapMode = if (curSeg.wrapMode == "left" || curSeg.wrapMode == "right") curSeg.wrapMode else rawPlacement.wrapMode,
                            wrapYDp = curSeg.wrapYDp ?: 0,
                        )
                    } else {
                        if (rawPlacement.boundaryAction != MobileWrapBoundaryAction.STAY) {
                            lastBoundaryJumpMs = nowMs
                        }
                        rawPlacement
                    }

                    if (placement.badgeKey != lastBadgeKey || placement.boundaryAction != MobileWrapBoundaryAction.STAY) {
                        lastBadgeKey = placement.badgeKey
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    latestOnContinuousPlacement?.invoke(placement)
                    placement.badgeKey
                }
            } else {
                null
            }

            if (pairedText != null) {
                key("txt") {
                    FourSidedWrappedTextEditor(
                        value = pairedText.field,
                        exclusionBox = exclusionBox,
                        isImageSelected = isSelected,
                        minHeightDp = minContainerHeightDp,
                        onValueChange = { nextVal -> onTextChange?.invoke(nextVal) },
                        onFocused = { onTextFocused?.invoke() },
                        onActualTextHeightDpChanged = { actualTextHeightDp = it },
                    )
                }
            } else {
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = minImgSlotHeightDp))
            }

            key("img") {
                Column(
                    modifier = Modifier
                        .offset { IntOffset(xOffsetDp.roundToPx(), yOffsetDp.roundToPx()) }
                        .width(cardWidthDp)
                        .onSizeChanged { imgCardHeightPx = it.height },
                    horizontalAlignment = when (imgSeg.wrapMode) {
                        "left" -> Alignment.Start
                        "right" -> Alignment.End
                        else -> Alignment.CenterHorizontally
                    },
                ) {
                    EditorInlineImageCard(
                        assetId = imgSeg.assetId,
                        vault = vault,
                        ocrBusy = ocrBusy,
                        instanceKey = imgSeg.uid,
                        widthPercent = imgSeg.widthPercent,
                        wrapMode = imgSeg.wrapMode,
                        wrapXPct = imgSeg.wrapXPct,
                        fillContainerWidth = true,
                        isSelected = isSelected,
                        onSelect = onSelect,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        onPreview = onPreview,
                        onOcr = onOcr,
                        onRecognizeTable = onRecognizeTable,
                        onRectify = onRectify,
                        onRemove = onRemove,
                        onDragStart = onDragStart,
                        onResizeStart = onResizeStart,
                        onLivePctChange = { pct, active ->
                            livePinching = active
                            livePct = pct.coerceIn(20f, if (isSideWrapped) 65f else 100f)
                        },
                        onResizeChange = onResizeChange,
                        onWrapChange = onWrapChange,
                        onContinuousDragInStage = continuousStageDragCallback,
                        onMoveUp = onMoveUp,
                        onMoveDown = onMoveDown,
                    )
                }
            }
        }
    }
}

@Composable
internal fun FullscreenImagePreviewDialog(
    item: TextEmbedItem,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onRectify: ((ByteArray, String) -> Unit)? = null,
    onMessage: (String) -> Unit,
    useActivityOverlay: Boolean = true,
) {
    val host = LocalFullscreenOverlayHost.current
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnRectify by rememberUpdatedState(onRectify)
    val latestOnMessage by rememberUpdatedState(onMessage)

    if (useActivityOverlay && host != null) {
        FullscreenOverlayPortal(key = "image_preview_${item.assetId}") {
            BackHandler { latestOnDismiss() }
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color(0xFF081418).copy(alpha = 0.94f),
            ) {
                FullscreenImagePreviewBody(
                    item = item,
                    vault = vault,
                    onDismiss = { latestOnDismiss() },
                    onRectify = latestOnRectify,
                    onMessage = { latestOnMessage(it) },
                )
            }
        }
    } else {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            ConfigureEdgeToEdgeDialogWindow()
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color(0xFF081418).copy(alpha = 0.94f),
            ) {
                FullscreenImagePreviewBody(
                    item = item,
                    vault = vault,
                    onDismiss = onDismiss,
                    onRectify = onRectify,
                    onMessage = onMessage,
                )
            }
        }
    }
}

internal data class PreviewTransformState(
    val scale: Float,
    val offset: Offset,
)

internal fun clampPreviewOffsetForScale(
    rawOffset: Offset,
    targetScale: Float,
    stageSize: IntSize,
): Offset {
    if (targetScale <= 1f || stageSize.width <= 0 || stageSize.height <= 0) {
        return Offset.Zero
    }
    val maxX = stageSize.width * (targetScale - 1f) * 0.5f
    val maxY = stageSize.height * (targetScale - 1f) * 0.5f
    return Offset(
        x = rawOffset.x.coerceIn(-maxX, maxX),
        y = rawOffset.y.coerceIn(-maxY, maxY),
    )
}

internal fun computePreviewPinchTransform(
    currentScale: Float,
    currentOffset: Offset,
    centroid: Offset,
    pan: Offset,
    zoom: Float,
    stageSize: IntSize,
    minScale: Float = 1f,
    maxScale: Float = 5f,
): PreviewTransformState {
    val safePrev = currentScale.coerceIn(minScale, maxScale)
    val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f
    val nextScale = (safePrev * safeZoom).coerceIn(minScale, maxScale)
    if (nextScale <= 1.01f || stageSize.width <= 0 || stageSize.height <= 0) {
        return PreviewTransformState(scale = nextScale, offset = Offset.Zero)
    }
    val actualZoom = nextScale / safePrev
    val center = Offset(stageSize.width * 0.5f, stageSize.height * 0.5f)
    val relCentroid = centroid - center - currentOffset
    val rawOffset = currentOffset + pan - relCentroid * (actualZoom - 1f)
    return PreviewTransformState(
        scale = nextScale,
        offset = clampPreviewOffsetForScale(rawOffset, nextScale, stageSize),
    )
}

internal fun sniffImageMimeAndExt(bytes: ByteArray, declaredMime: String): Pair<String, String> {
    if (bytes.size >= 6) {
        val h6 = String(bytes, 0, 6, Charsets.US_ASCII)
        if (h6 == "GIF87a" || h6 == "GIF89a") {
            return "image/gif" to "gif"
        }
    }
    if (bytes.size >= 8 &&
        bytes[0] == 0x89.toByte() &&
        bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte()
    ) {
        return "image/png" to "png"
    }
    if (bytes.size >= 3 &&
        bytes[0] == 0xFF.toByte() &&
        bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte()
    ) {
        return "image/jpeg" to "jpg"
    }
    if (bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() &&
        bytes[11] == 'P'.code.toByte()
    ) {
        return "image/webp" to "webp"
    }
    val clean = declaredMime.substringBefore(';').trim().lowercase()
    return when {
        clean.contains("gif") -> "image/gif" to "gif"
        clean.contains("jpeg") || clean.contains("jpg") -> "image/jpeg" to "jpg"
        clean.contains("webp") -> "image/webp" to "webp"
        else -> "image/png" to "png"
    }
}

private fun Modifier.fullscreenPreviewGestures(
    key1: Any,
    getScale: () -> Float,
    onSingleTap: () -> Unit,
    onDoubleTap: (Offset) -> Unit,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
): Modifier = this.pointerInput(key1) {
    val touchSlopPx = viewConfiguration.touchSlop
    val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis
    val doubleTapSlopPx = 48.dp.toPx()
    var lastTapUpMs = 0L
    var lastTapPos = Offset.Zero

    awaitEachGesture {
        val firstDown = awaitFirstDown(requireUnconsumed = false)
        if (firstDown.isConsumed) return@awaitEachGesture

        var hadMultiTouch = false
        var didTransform = false
        var pastTouchSlop = false
        var prevCentroid = firstDown.position
        var prevSpan = 0f
        var prevSinglePos = firstDown.position
        var lastUpPos = firstDown.position

        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                val up = event.changes.firstOrNull { it.id == firstDown.id } ?: event.changes.firstOrNull()
                if (up != null) lastUpPos = up.position
                if (!hadMultiTouch && !didTransform && !pastTouchSlop && up != null && !up.isConsumed) {
                    up.consume()
                    val now = SystemClock.uptimeMillis()
                    val isSecondTap =
                        lastTapUpMs > 0L &&
                            (now - lastTapUpMs) <= doubleTapTimeoutMs &&
                            (lastUpPos - lastTapPos).getDistance() <= doubleTapSlopPx
                    if (isSecondTap) {
                        lastTapUpMs = 0L
                        onDoubleTap(lastUpPos)
                    } else {
                        lastTapUpMs = now
                        lastTapPos = lastUpPos
                        onSingleTap()
                    }
                }
                break
            }

            if (pressed.size >= 2) {
                hadMultiTouch = true
                didTransform = true
                var sumX = 0f
                var sumY = 0f
                for (p in pressed) {
                    sumX += p.position.x
                    sumY += p.position.y
                }
                val centroid = Offset(sumX / pressed.size, sumY / pressed.size)
                var spanSum = 0f
                for (p in pressed) {
                    spanSum += (p.position - centroid).getDistance()
                }
                val curSpan = (spanSum / pressed.size) * 2f

                if (prevSpan > 1f && curSpan > 1f) {
                    val zoom = curSpan / prevSpan
                    val pan = centroid - prevCentroid
                    onTransform(centroid, pan, zoom)
                }
                prevCentroid = centroid
                prevSpan = curSpan
                pressed.forEach { it.consume() }
            } else {
                val single = pressed.firstOrNull { it.id == firstDown.id } ?: pressed[0]
                if (!hadMultiTouch) {
                    if (!pastTouchSlop && (single.position - firstDown.position).getDistance() >= touchSlopPx) {
                        pastTouchSlop = true
                    }
                    if (pastTouchSlop) {
                        didTransform = true
                        if (getScale() > 1.02f) {
                            val pan = single.position - prevSinglePos
                            onTransform(single.position, pan, 1f)
                            single.consume()
                        }
                    }
                }
                prevSinglePos = single.position
                prevSpan = 0f
            }
        }
    }
}

@Composable
private fun FullscreenImagePreviewBody(
    item: TextEmbedItem,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onRectify: ((ByteArray, String) -> Unit)?,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val doubleTapWaitMs = androidx.compose.ui.platform.LocalViewConfiguration.current.doubleTapTimeoutMillis
    val assetState = rememberVaultAssetState(assetId = item.assetId, vault = vault, maxDim = 4096)
    val bitmap = assetState.bitmap
    val rawBytes = assetState.rawBytes
    val rawMime = assetState.mime
    var scale by remember(item.assetId) { mutableFloatStateOf(1f) }
    var offset by remember(item.assetId) { mutableStateOf(Offset.Zero) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }
    var pendingSingleTapJob by remember(item.assetId) { mutableStateOf<Job?>(null) }

    DisposableEffect(item.assetId) {
        onDispose {
            pendingSingleTapJob?.cancel()
            pendingSingleTapJob = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onSizeChanged { stageSize = it }
            .fullscreenPreviewGestures(
                key1 = item.assetId,
                getScale = { scale },
                onSingleTap = {
                    pendingSingleTapJob?.cancel()
                    pendingSingleTapJob = scope.launch {
                        delay(doubleTapWaitMs)
                        onDismiss()
                    }
                },
                onDoubleTap = { tapPos ->
                    pendingSingleTapJob?.cancel()
                    pendingSingleTapJob = null
                    val startScale = scale
                    val startOffset = offset
                    val targetScale = if (startScale > 1.08f) 1f else 2.4f
                    val targetOffset = if (targetScale <= 1f || stageSize.width <= 0 || stageSize.height <= 0) {
                        Offset.Zero
                    } else {
                        val cx = stageSize.width * 0.5f
                        val cy = stageSize.height * 0.5f
                        val focusShift = Offset(
                            x = (cx - tapPos.x) * (targetScale - 1f),
                            y = (cy - tapPos.y) * (targetScale - 1f),
                        )
                        clampPreviewOffsetForScale(focusShift, targetScale, stageSize)
                    }
                    scope.launch {
                        val anim = Animatable(0f)
                        anim.animateTo(1f, animationSpec = tween(durationMillis = 190)) {
                            val t = value
                            scale = startScale + (targetScale - startScale) * t
                            offset = Offset(
                                x = startOffset.x + (targetOffset.x - startOffset.x) * t,
                                y = startOffset.y + (targetOffset.y - startOffset.y) * t,
                            )
                        }
                    }
                },
                onTransform = { centroid, pan, zoom ->
                    pendingSingleTapJob?.cancel()
                    pendingSingleTapJob = null
                    val next = computePreviewPinchTransform(
                        currentScale = scale,
                        currentOffset = offset,
                        centroid = centroid,
                        pan = pan,
                        zoom = zoom,
                        stageSize = stageSize,
                    )
                    scale = next.scale
                    offset = next.offset
                },
            ),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
        }
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp),
            shape = RoundedCornerShape(RunNoteRadii.pill),
            color = Color(0xFF10252A).copy(alpha = 0.74f),
            border = BorderStroke(1.dp, Color(0xFF9EE4E4).copy(alpha = 0.24f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRectify != null && rawBytes != null && !assetState.isAnimatedGif) {
                    TextButton(
                        onClick = { onRectify(rawBytes, rawMime) },
                    ) {
                        Text("区域矫正", color = Color(0xFFE6F4F5))
                    }
                }
                IconButton(onClick = {
                    val bytes = rawBytes ?: return@IconButton
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            saveImageToGallery(context, bytes, rawMime, "runnote_${item.assetId.take(8)}")
                        }
                        onMessage(if (ok) "已保存到相册" else "保存失败")
                    }
                }) {
                    Icon(Icons.Rounded.Download, contentDescription = "保存", tint = Color(0xFFE6F4F5))
                }
                IconButton(onClick = {
                    val bytes = rawBytes ?: return@IconButton
                    val (resolvedMime, ext) = sniffImageMimeAndExt(bytes, rawMime)
                    shareBytesAsFile(context, bytes, resolvedMime, "runnote_${item.assetId.take(8)}.$ext")
                }) {
                    Icon(Icons.Rounded.Share, contentDescription = "分享", tint = Color(0xFFE6F4F5))
                }
            }
        }
    }
}

private fun saveImageToGallery(context: Context, bytes: ByteArray, mime: String, name: String): Boolean {
    return runCatching {
        val (resolvedMime, ext) = sniffImageMimeAndExt(bytes, mime)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, resolvedMime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RunNote")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        val wrote = context.contentResolver.openOutputStream(uri)?.use {
            it.write(bytes)
            it.flush()
            true
        } ?: false
        if (!wrote) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
        }
        true
    }.getOrDefault(false)
}

private fun shareBytesAsFile(context: Context, bytes: ByteArray, mime: String, fileName: String) {
    runCatching {
        val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享图片"))
    }
}

// ---- Segment Mutation & Media Import Helpers ----

internal fun splitAndInsertMediaSegment(
    segments: List<EditableNoteSegment>,
    activeIdx: Int,
    mediaSegment: EditableNoteSegment,
): Pair<List<EditableNoteSegment>, Long> {
    val mutable = segments.toMutableList()
    val targetSeg = mutable.getOrNull(activeIdx) as? EditableNoteSegment.Text
    val afterUid = allocateSegmentUid()
    if (targetSeg != null) {
        val raw = targetSeg.field.text
        val splitPos = targetSeg.field.selection.max.coerceIn(0, raw.length)
        var before = raw.substring(0, splitPos)
        if (before.endsWith("\n")) before = before.dropLast(1)
        var after = raw.substring(splitPos)
        if (after.startsWith("\n")) after = after.substring(1)
        mutable[activeIdx] = EditableNoteSegment.Text(targetSeg.uid, TextFieldValue(before, TextRange(before.length)))
        mutable.add(activeIdx + 1, mediaSegment)
        mutable.add(activeIdx + 2, EditableNoteSegment.Text(afterUid, TextFieldValue(after, TextRange(0))))
    } else {
        mutable.add(mediaSegment)
        mutable.add(EditableNoteSegment.Text(afterUid, TextFieldValue("", TextRange.Zero)))
    }
    return mutable to afterUid
}

internal fun removeMediaSegmentAndMergeNeighbors(
    segments: List<EditableNoteSegment>,
    segIndex: Int,
    currentFocusedUid: Long,
): Pair<List<EditableNoteSegment>, Long> {
    val mutable = segments.toMutableList()
    if (segIndex !in mutable.indices) return mutable to currentFocusedUid
    mutable.removeAt(segIndex)
    var nextFocus = currentFocusedUid
    if (segIndex - 1 in mutable.indices && segIndex in mutable.indices) {
        val prevText = mutable[segIndex - 1] as? EditableNoteSegment.Text
        val nextText = mutable[segIndex] as? EditableNoteSegment.Text
        if (prevText != null && nextText != null) {
            val mergedStr = when {
                prevText.field.text.isEmpty() -> nextText.field.text
                nextText.field.text.isEmpty() -> prevText.field.text
                else -> "${prevText.field.text}\n${nextText.field.text}"
            }
            val cursor = prevText.field.text.length.coerceIn(0, mergedStr.length)
            mutable[segIndex - 1] = EditableNoteSegment.Text(prevText.uid, TextFieldValue(mergedStr, TextRange(cursor)))
            mutable.removeAt(segIndex)
            nextFocus = prevText.uid
        }
    }
    if (mutable.none { it is EditableNoteSegment.Text }) {
        val fallbackUid = allocateSegmentUid()
        mutable.add(EditableNoteSegment.Text(fallbackUid, TextFieldValue("")))
        nextFocus = fallbackUid
    }
    return mutable to nextFocus
}

internal fun ensureSegmentTextSlotsAroundMedia(
    segments: List<EditableNoteSegment>,
): List<EditableNoteSegment> {
    val out = ArrayList<EditableNoteSegment>(segments.size + 4)
    for (seg in segments) {
        if (seg is EditableNoteSegment.Text) {
            val prevText = out.lastOrNull() as? EditableNoteSegment.Text
            if (prevText != null) {
                val merged = when {
                    prevText.field.text.isEmpty() -> seg.field.text
                    seg.field.text.isEmpty() -> prevText.field.text
                    else -> "${prevText.field.text}\n${seg.field.text}"
                }
                out[out.lastIndex] = prevText.copy(field = TextFieldValue(merged, TextRange(merged.length)))
            } else {
                out.add(seg)
            }
        } else {
            if (out.isEmpty() || out.last() !is EditableNoteSegment.Text) {
                out.add(EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue("")))
            }
            out.add(seg)
        }
    }
    if (out.isEmpty() || out.last() !is EditableNoteSegment.Text) {
        out.add(EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue("")))
    }
    return out
}

private val STANDALONE_MARKDOWN_IMAGE_LINE_REGEX =
    Regex("""^\s*!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)\s*$""")

private fun computeMarkdownFenceMask(lines: List<String>): BooleanArray {
    val mask = BooleanArray(lines.size)
    var inCode = false
    var inMath = false
    for (i in lines.indices) {
        val t = lines[i].trimStart()
        val exact = t.trim()
        if (t.startsWith("```")) {
            mask[i] = true
            inCode = !inCode
        } else if (inCode) {
            mask[i] = true
        } else if (exact == "$$") {
            mask[i] = true
            inMath = !inMath
        } else if (inMath) {
            mask[i] = true
        }
    }
    return mask
}

private fun resolveStandaloneImageLineIndex(
    lines: List<String>,
    fenceMask: BooleanArray,
    hintLineIndex: Int,
    assetId: String,
): Int {
    if (hintLineIndex in lines.indices && !fenceMask[hintLineIndex]) {
        val m = STANDALONE_MARKDOWN_IMAGE_LINE_REGEX.matchEntire(lines[hintLineIndex])
        if (m != null && (assetId.isBlank() || m.groupValues[2].equals(assetId, ignoreCase = true))) {
            return hintLineIndex
        }
    }
    if (assetId.isBlank()) return -1
    var bestIdx = -1
    var bestDist = Int.MAX_VALUE
    for (i in lines.indices) {
        if (fenceMask[i]) continue
        val m = STANDALONE_MARKDOWN_IMAGE_LINE_REGEX.matchEntire(lines[i]) ?: continue
        if (m.groupValues[2].equals(assetId, ignoreCase = true)) {
            val d = abs(i - hintLineIndex)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
    }
    return bestIdx
}

private fun computeMarkdownImageSwapTargetIndex(
    lines: List<String>,
    fenceMask: BooleanArray,
    imgIdx: Int,
    direction: Int,
): Int {
    if (imgIdx !in lines.indices || fenceMask[imgIdx]) return -1
    if (direction < 0) {
        var targetIdx = imgIdx - 1
        while (targetIdx >= 0 && lines[targetIdx].trim().isEmpty()) {
            targetIdx--
        }
        if (targetIdx < 0 || fenceMask[targetIdx]) return -1
        // If landing on the bottom of a GFM table, step up to its header row so table stays intact
        var probe = targetIdx
        while (probe > 0 && !fenceMask[probe - 1] && lines[probe - 1].trim().isNotEmpty()) {
            if (isGfmTableSeparator(lines[probe]) || (parseGfmTableCells(lines[probe].trim()) != null && isGfmTableSeparator(lines[probe - 1]))) {
                probe--
            } else if (parseGfmTableCells(lines[probe].trim()) != null && parseGfmTableCells(lines[probe - 1].trim()) != null) {
                // Check if this contiguous block is a GFM table with a separator row
                var sepCheck = probe - 1
                var hasSep = false
                while (sepCheck >= 0 && !fenceMask[sepCheck] && lines[sepCheck].trim().isNotEmpty()) {
                    if (isGfmTableSeparator(lines[sepCheck])) {
                        hasSep = true
                        break
                    }
                    sepCheck--
                }
                if (hasSep) probe-- else break
            } else {
                break
            }
        }
        return probe
    } else if (direction > 0) {
        var targetIdx = imgIdx + 1
        while (targetIdx < lines.size && lines[targetIdx].trim().isEmpty()) {
            targetIdx++
        }
        if (targetIdx >= lines.size || fenceMask[targetIdx]) return -1
        // If landing on the header of a GFM table, step past the entire table so table stays intact
        if (targetIdx + 1 < lines.size && !fenceMask[targetIdx + 1] && isGfmTableSeparator(lines[targetIdx + 1])) {
            targetIdx++
            while (
                targetIdx + 1 < lines.size &&
                !fenceMask[targetIdx + 1] &&
                lines[targetIdx + 1].trim().isNotEmpty() &&
                parseGfmTableCells(lines[targetIdx + 1].trim()) != null
            ) {
                targetIdx++
            }
        }
        return targetIdx
    }
    return -1
}

internal fun canMoveMarkdownImageLine(
    lines: List<String>,
    lineIndex: Int,
    assetId: String,
    direction: Int,
): Boolean {
    val fenceMask = computeMarkdownFenceMask(lines)
    val imgIdx = resolveStandaloneImageLineIndex(lines, fenceMask, lineIndex, assetId)
    if (imgIdx < 0) return false
    return computeMarkdownImageSwapTargetIndex(lines, fenceMask, imgIdx, direction) >= 0
}

internal fun computePreviewImageSelectionKeyAtLine(
    markdown: String,
    lineIndex: Int,
    assetId: String,
): String {
    val aidKey = assetId.trim().lowercase()
    if (aidKey.isEmpty()) return "prev:#0"
    val lines = markdown.split('\n')
    val fenceMask = computeMarkdownFenceMask(lines)
    var occ = 0
    for (i in lines.indices) {
        if (fenceMask[i]) continue
        val matches = MD_INLINE_IMAGE_REGEX.findAll(lines[i])
            .filter { it.groupValues[2].equals(aidKey, ignoreCase = true) }
            .toList()
        if (i == lineIndex && matches.isNotEmpty()) {
            return "prev:$aidKey#$occ"
        }
        occ += matches.size
    }
    return "prev:$aidKey#0"
}

internal fun moveMarkdownImageLineTrackingSelectionKey(
    markdown: String,
    lineIndex: Int,
    assetId: String,
    direction: Int,
): Pair<String, String>? {
    val lines = markdown.split('\n').toMutableList()
    val fenceMask = computeMarkdownFenceMask(lines)
    val imgIdx = resolveStandaloneImageLineIndex(lines, fenceMask, lineIndex, assetId)
    if (imgIdx < 0) return null
    val targetIdx = computeMarkdownImageSwapTargetIndex(lines, fenceMask, imgIdx, direction)
    if (targetIdx < 0) return null
    val imgLine = lines.removeAt(imgIdx)
    val insertedIdx = targetIdx.coerceIn(0, lines.size)
    lines.add(insertedIdx, imgLine)
    val next = lines.joinToString("\n")
    if (next == markdown) return null
    val nextKey = computePreviewImageSelectionKeyAtLine(
        markdown = next,
        lineIndex = insertedIdx,
        assetId = assetId,
    )
    return next to nextKey
}

internal fun moveMarkdownImageLine(
    markdown: String,
    lineIndex: Int,
    assetId: String,
    direction: Int,
): String? = moveMarkdownImageLineTrackingSelectionKey(
    markdown = markdown,
    lineIndex = lineIndex,
    assetId = assetId,
    direction = direction,
)?.first

private const val KEEP_WRAP_Y_SENTINEL: Int = Int.MIN_VALUE

internal fun updateMarkdownImageWrapAtLine(
    markdown: String,
    lineIndex: Int,
    assetId: String,
    nextWrapMode: String,
    nextWidthPercent: Int? = null,
    nextWrapXPct: Float? = Float.NaN,
    nextWrapYDp: Int? = KEEP_WRAP_Y_SENTINEL,
): String? {
    val lines = markdown.split('\n').toMutableList()
    val fenceMask = computeMarkdownFenceMask(lines)
    var imgIdx = -1
    if (lineIndex in lines.indices && !fenceMask[lineIndex] && lines[lineIndex].contains("asset://$assetId", ignoreCase = true)) {
        imgIdx = lineIndex
    } else {
        var bestDist = Int.MAX_VALUE
        for (i in lines.indices) {
            if (!fenceMask[i] && lines[i].contains("asset://$assetId", ignoreCase = true)) {
                val d = abs(i - lineIndex)
                if (d < bestDist) {
                    bestDist = d
                    imgIdx = i
                }
            }
        }
    }
    if (imgIdx < 0) return null
    val oldLine = lines[imgIdx]
    val match = MD_INLINE_IMAGE_REGEX.findAll(oldLine)
        .firstOrNull { it.groupValues[2].equals(assetId, ignoreCase = true) }
        ?: return null
    val parsedMeta = parseImageAltMetaFull(match.groupValues[1])
    val baseAlt = parsedMeta.alt
    val curW = parsedMeta.widthPercent
    val curWrap = parsedMeta.wrapMode
    val cleanWrap = when (nextWrapMode) {
        "around" -> "left"
        "left", "right" -> nextWrapMode
        else -> "none"
    }
    val isSideWrap = cleanWrap == "left" || cleanWrap == "right"
    val effPct = when {
        nextWidthPercent != null -> nextWidthPercent.coerceIn(20, if (isSideWrap) 65 else 100)
        isSideWrap && curW > 65 -> 45
        isSideWrap -> curW.coerceIn(20, 65)
        else -> curW.coerceIn(20, 100)
    }
    val effX: Float? = when {
        !isSideWrap -> null
        nextWrapXPct == null -> null
        !nextWrapXPct.isNaN() -> nextWrapXPct.coerceIn(0f, (100 - effPct).toFloat())
        nextWrapMode == "around" -> ((100f - effPct) * 0.5f)
        else -> null
    }
    val effY: Int? = when {
        !isSideWrap -> null
        nextWrapYDp == null -> null
        nextWrapYDp != KEEP_WRAP_Y_SENTINEL -> nextWrapYDp.coerceIn(0, 4000)
        else -> null
    }
    val formattedAlt = formatImageAltMeta(baseAlt, effPct, cleanWrap, effX, effY)
    val replacement = "![$formattedAlt](asset://${match.groupValues[2]})"
    val wasStandalone = STANDALONE_MARKDOWN_IMAGE_LINE_REGEX.matches(oldLine)
    lines[imgIdx] = oldLine.substring(0, match.range.first) + replacement + oldLine.substring(match.range.last + 1)

    if (wasStandalone && curWrap == "none" && isSideWrap) {
        val hasTrailingContent = (imgIdx + 1 until lines.size).any { lines[it].trim().isNotEmpty() }
        if (!hasTrailingContent) {
            var prevIdx = imgIdx - 1
            while (prevIdx >= 0 && lines[prevIdx].trim().isEmpty()) {
                prevIdx--
            }
            if (prevIdx >= 0 && !fenceMask[prevIdx]) {
                val pt = lines[prevIdx].trim()
                val isPlainPrev = pt.isNotEmpty() &&
                    !pt.startsWith("#") &&
                    !pt.startsWith("> ") &&
                    !pt.startsWith("- [ ] ") &&
                    !pt.startsWith("- [x] ", ignoreCase = true) &&
                    !Regex("""^(-{3,}|\*{3,}|_{3,})$""").matches(pt) &&
                    !pt.contains("](asset://") &&
                    !pt.contains("](voice://") &&
                    !pt.contains("](doc://") &&
                    !pt.contains("](video://") &&
                    !isGfmTableSeparator(pt) &&
                    !(prevIdx > 0 && isGfmTableSeparator(lines[prevIdx - 1]))
                if (isPlainPrev) {
                    val pulled = lines.removeAt(prevIdx)
                    lines.add(imgIdx.coerceIn(0, lines.size), pulled)
                }
            }
        }
    }

    val next = lines.joinToString("\n")
    return if (next == markdown) null else next
}

internal fun applyImageLayoutUpdate(
    segments: List<EditableNoteSegment>,
    segIndex: Int,
    nextWidth: Int? = null,
    nextWrap: String? = null,
    nextWrapXPct: Float? = Float.NaN,
    nextWrapYDp: Int? = KEEP_WRAP_Y_SENTINEL,
): List<EditableNoteSegment>? {
    val imgSeg = segments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return null
    val curWrap = if (imgSeg.wrapMode == "left" || imgSeg.wrapMode == "right") imgSeg.wrapMode else "none"
    val rawWrap = nextWrap ?: imgSeg.wrapMode
    val resolvedWrap = when (rawWrap) {
        "around" -> "left"
        "left", "right" -> rawWrap
        else -> "none"
    }
    val isWrapped = resolvedWrap == "left" || resolvedWrap == "right"
    val resolvedWidth = when {
        nextWidth != null -> nextWidth.coerceIn(20, if (isWrapped) 65 else 100)
        isWrapped && imgSeg.widthPercent > 65 -> 45
        isWrapped -> imgSeg.widthPercent.coerceIn(20, 65)
        else -> imgSeg.widthPercent.coerceIn(20, 100)
    }
    val maxLeftPct = (100 - resolvedWidth).coerceAtLeast(0).toFloat()
    val resolvedXPct: Float? = when {
        !isWrapped -> null
        nextWrapXPct == null -> null
        !nextWrapXPct.isNaN() -> nextWrapXPct.coerceIn(0f, min(85f, maxLeftPct))
        rawWrap == "around" -> ((100f - resolvedWidth) * 0.5f).coerceIn(0f, min(85f, maxLeftPct))
        nextWidth != null && imgSeg.wrapXPct != null -> {
            val prevCenter = effectiveImageWrapLeftPct(imgSeg.widthPercent, imgSeg.wrapMode, imgSeg.wrapXPct) +
                imgSeg.widthPercent * 0.5f
            val anchored = ((prevCenter - resolvedWidth * 0.5f) * 10f).roundToInt() / 10f
            anchored.coerceIn(0f, min(85f, maxLeftPct))
        }
        nextWrap != null && nextWrap != imgSeg.wrapMode -> null
        else -> imgSeg.wrapXPct?.coerceIn(0f, min(85f, maxLeftPct))
    }
    val resolvedYDp: Int? = when {
        !isWrapped -> null
        nextWrapYDp == null -> null
        nextWrapYDp != KEEP_WRAP_Y_SENTINEL -> nextWrapYDp.coerceIn(0, 4000)
        nextWrap != null && curWrap == "none" -> null
        else -> imgSeg.wrapYDp?.coerceIn(0, 4000)
    }

    val mutable = segments.toMutableList()
    var targetIdx = segIndex
    var structureAdjusted = false

    mutable[targetIdx] = imgSeg.copy(
        widthPercent = resolvedWidth,
        wrapMode = resolvedWrap,
        wrapXPct = resolvedXPct,
        wrapYDp = resolvedYDp,
    )

    if (targetIdx == 0 || mutable[targetIdx - 1] !is EditableNoteSegment.Text) {
        mutable.add(targetIdx, EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue("")))
        targetIdx++
        structureAdjusted = true
    }
    if (mutable.getOrNull(targetIdx + 1) !is EditableNoteSegment.Text) {
        mutable.add(targetIdx + 1, EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue("")))
        structureAdjusted = true
    }

    // Word-style smart paragraph pairing: when switching from top/bottom ("none") to left/right wrap,
    // if the trailing text slot is blank and the preceding text slot has paragraphs above the image,
    // pull the last non-empty paragraph from idx - 1 into idx + 1 so it immediately wraps beside the image.
    if (curWrap == "none" && isWrapped) {
        val prevTextSeg = mutable.getOrNull(targetIdx - 1) as? EditableNoteSegment.Text
        val nextTextSeg = mutable.getOrNull(targetIdx + 1) as? EditableNoteSegment.Text
        if (prevTextSeg != null && nextTextSeg != null && nextTextSeg.field.text.isBlank() && prevTextSeg.field.text.isNotBlank()) {
            val prevLines = prevTextSeg.field.text.split('\n')
            val lastNonBlankIdx = prevLines.indexOfLast { it.isNotBlank() }
            if (lastNonBlankIdx >= 0 && !prevLines[lastNonBlankIdx].trimStart().startsWith("```")) {
                val pulledParagraph = prevLines[lastNonBlankIdx]
                val remainPrev = prevLines.subList(0, lastNonBlankIdx).joinToString("\n").trimEnd('\n')
                mutable[targetIdx - 1] = prevTextSeg.copy(
                    field = TextFieldValue(remainPrev, TextRange(remainPrev.length)),
                )
                mutable[targetIdx + 1] = nextTextSeg.copy(
                    field = TextFieldValue(pulledParagraph, TextRange(pulledParagraph.length)),
                )
                structureAdjusted = true
            }
        }
    }

    if (
        !structureAdjusted &&
        resolvedWidth == imgSeg.widthPercent &&
        resolvedWrap == imgSeg.wrapMode &&
        resolvedXPct == imgSeg.wrapXPct &&
        resolvedYDp == imgSeg.wrapYDp
    ) {
        return null
    }
    return mutable
}

internal fun applyContinuousMobileWrapPlacementToSegments(
    segments: List<EditableNoteSegment>,
    segIndex: Int,
    placement: ContinuousMobileWrapPlacement,
): List<EditableNoteSegment>? {
    val imgSeg = segments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return null
    val normalized = ensureSegmentTextSlotsAroundMedia(segments)
    val normIdx = normalized.indexOfFirst { it.uid == imgSeg.uid }
    if (normIdx < 0) return null

    return when (placement.boundaryAction) {
        MobileWrapBoundaryAction.STAY,
        MobileWrapBoundaryAction.ENTER_FROM_BELOW_TEXT,
        -> applyImageLayoutUpdate(
            segments = normalized,
            segIndex = normIdx,
            nextWidth = placement.widthPercent,
            nextWrap = placement.wrapMode,
            nextWrapXPct = placement.wrapXPct,
            nextWrapYDp = placement.wrapYDp,
        )

        MobileWrapBoundaryAction.ENTER_FROM_ABOVE_TEXT -> {
            val nextSlot = normalized.getOrNull(normIdx + 1) as? EditableNoteSegment.Text
            val working = if (nextSlot != null && nextSlot.field.text.isNotBlank()) {
                moveImageSegmentInList(normalized, normIdx, direction = -1) ?: normalized
            } else {
                normalized
            }
            val wIdx = working.indexOfFirst { it.uid == imgSeg.uid }
            if (wIdx < 0) null else {
                applyImageLayoutUpdate(
                    segments = working,
                    segIndex = wIdx,
                    nextWidth = placement.widthPercent,
                    nextWrap = placement.wrapMode,
                    nextWrapXPct = placement.wrapXPct,
                    nextWrapYDp = placement.wrapYDp ?: 0,
                ) ?: if (working != segments) working else null
            }
        }

        MobileWrapBoundaryAction.MOVE_UP_SEGMENT -> {
            val moved = moveImageSegmentInList(normalized, normIdx, direction = -1) ?: normalized
            val mIdx = moved.indexOfFirst { it.uid == imgSeg.uid }
            if (mIdx < 0) null else {
                applyImageLayoutUpdate(
                    segments = moved,
                    segIndex = mIdx,
                    nextWidth = placement.widthPercent,
                    nextWrap = placement.wrapMode,
                    nextWrapXPct = placement.wrapXPct,
                    nextWrapYDp = 0,
                ) ?: if (moved != segments) moved else null
            }
        }

        MobileWrapBoundaryAction.MOVE_DOWN_SEGMENT -> {
            val mut = normalized.toMutableList()
            val prevSlot = mut.getOrNull(normIdx - 1) as? EditableNoteSegment.Text
            val pairedSlot = mut.getOrNull(normIdx + 1) as? EditableNoteSegment.Text
            if (prevSlot != null && pairedSlot != null && pairedSlot.field.text.isNotEmpty()) {
                val joinedPrev = if (prevSlot.field.text.isEmpty()) {
                    pairedSlot.field.text
                } else {
                    "${prevSlot.field.text}\n${pairedSlot.field.text}"
                }
                mut[normIdx - 1] = prevSlot.copy(field = TextFieldValue(joinedPrev, TextRange(joinedPrev.length)))
                mut[normIdx + 1] = pairedSlot.copy(field = TextFieldValue("", TextRange.Zero))
            }
            val cleaned = ensureSegmentTextSlotsAroundMedia(mut)
            val cIdx = cleaned.indexOfFirst { it.uid == imgSeg.uid }
            val stepped = if (cIdx >= 0) moveImageSegmentInList(cleaned, cIdx, direction = 1) ?: cleaned else cleaned
            val sIdx = stepped.indexOfFirst { it.uid == imgSeg.uid }
            if (sIdx < 0) null else {
                applyImageLayoutUpdate(
                    segments = stepped,
                    segIndex = sIdx,
                    nextWidth = placement.widthPercent,
                    nextWrap = placement.wrapMode,
                    nextWrapXPct = placement.wrapXPct,
                    nextWrapYDp = 0,
                ) ?: if (stepped != segments) stepped else null
            }
        }

        MobileWrapBoundaryAction.EXIT_TO_STANDALONE_TOP -> {
            applyImageLayoutUpdate(
                segments = normalized,
                segIndex = normIdx,
                nextWidth = placement.widthPercent,
                nextWrap = "none",
                nextWrapXPct = null,
                nextWrapYDp = null,
            )
        }

        MobileWrapBoundaryAction.EXIT_TO_STANDALONE_BOTTOM -> {
            val mut = normalized.toMutableList()
            val prevSlot = mut.getOrNull(normIdx - 1) as? EditableNoteSegment.Text
            val pairedSlot = mut.getOrNull(normIdx + 1) as? EditableNoteSegment.Text
            var movedBelow = false
            if (prevSlot != null && pairedSlot != null && pairedSlot.field.text.isNotEmpty()) {
                val joinedPrev = if (prevSlot.field.text.isEmpty()) {
                    pairedSlot.field.text
                } else {
                    "${prevSlot.field.text}\n${pairedSlot.field.text}"
                }
                mut[normIdx - 1] = prevSlot.copy(field = TextFieldValue(joinedPrev, TextRange(joinedPrev.length)))
                mut[normIdx + 1] = pairedSlot.copy(field = TextFieldValue("", TextRange.Zero))
                movedBelow = true
            }
            val curImg = mut[normIdx] as EditableNoteSegment.Image
            val targetW = placement.widthPercent.coerceIn(20, 100)
            if (!movedBelow && curImg.wrapMode == "none" && curImg.wrapXPct == null && curImg.wrapYDp == null && curImg.widthPercent == targetW) {
                null
            } else {
                mut[normIdx] = curImg.copy(
                    widthPercent = targetW,
                    wrapMode = "none",
                    wrapXPct = null,
                    wrapYDp = null,
                )
                ensureSegmentTextSlotsAroundMedia(mut)
            }
        }
    }
}

internal fun moveImageSegmentInList(
    segments: List<EditableNoteSegment>,
    segIndex: Int,
    direction: Int,
): List<EditableNoteSegment>? {
    if (segments.getOrNull(segIndex) !is EditableNoteSegment.Image) return null
    val mutable = segments.toMutableList()
    var moved = false
    if (direction < 0 && segIndex - 1 in mutable.indices) {
        val prev = mutable[segIndex - 1]
        if (prev is EditableNoteSegment.Text && prev.field.text.isNotEmpty()) {
            val lines = prev.field.text.split('\n')
            val movedLine = lines.last()
            val remain = lines.dropLast(1).joinToString("\n")
            mutable[segIndex - 1] = prev.copy(field = TextFieldValue(remain, TextRange(remain.length)))
            val nextSeg = mutable.getOrNull(segIndex + 1) as? EditableNoteSegment.Text
            if (nextSeg != null) {
                val joined = if (nextSeg.field.text.isEmpty()) movedLine else "$movedLine\n${nextSeg.field.text}"
                mutable[segIndex + 1] = nextSeg.copy(field = TextFieldValue(joined, TextRange(0)))
            } else {
                mutable.add(segIndex + 1, EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(movedLine)))
            }
            moved = true
        } else if (segIndex - 2 in mutable.indices) {
            val movedImg = mutable.removeAt(segIndex)
            mutable.add(segIndex - 2, movedImg)
            moved = true
        }
    } else if (direction > 0 && segIndex + 1 in mutable.indices) {
        val next = mutable[segIndex + 1]
        if (next is EditableNoteSegment.Text && next.field.text.isNotEmpty()) {
            val lines = next.field.text.split('\n')
            val movedLine = lines.first()
            val remain = lines.drop(1).joinToString("\n")
            mutable[segIndex + 1] = next.copy(field = TextFieldValue(remain, TextRange(0)))
            val prevSeg = mutable.getOrNull(segIndex - 1) as? EditableNoteSegment.Text
            if (prevSeg != null) {
                val joined = if (prevSeg.field.text.isEmpty()) movedLine else "${prevSeg.field.text}\n$movedLine"
                mutable[segIndex - 1] = prevSeg.copy(field = TextFieldValue(joined, TextRange(joined.length)))
            } else {
                mutable.add(segIndex, EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(movedLine)))
            }
            moved = true
        } else if (segIndex + 2 < mutable.size) {
            val movedImg = mutable.removeAt(segIndex)
            mutable.add((segIndex + 2).coerceAtMost(mutable.size), movedImg)
            moved = true
        }
    }
    if (!moved) return null
    return ensureSegmentTextSlotsAroundMedia(mutable)
}

internal fun buildSerializedTextNote(
    newTitle: String,
    newBody: String,
    newEmbeds: List<TextEmbedItem>,
    newDiagrams: List<LinkedDiagramEmbed>,
    newVoiceClips: List<VoiceClipData>,
    newDocAttachments: List<DocAttachmentData>,
    newVideoAttachments: List<VideoAttachmentData> = emptyList(),
    base: Note,
): Note {
    val inlineIds = MD_INLINE_IMAGE_REGEX.findAll(newBody).map { it.groupValues[2].lowercase() }.toSet()
    val bodyWithAllPhotos = buildString {
        append(newBody)
        for (img in newEmbeds) {
            val cleanAid = img.assetId.trim().lowercase()
            if (cleanAid.isNotEmpty() && cleanAid !in inlineIds) {
                if (isNotEmpty() && !endsWith("\n")) append("\n")
                append("![图片](asset://$cleanAid)\n")
            }
        }
    }
    val knownKeys = setOf("html", "markdown", "embeds", "voiceClips", "docAttachments", "videoAttachments")
    val newContent = buildJsonObject {
        for ((k, v) in base.content) {
            if (k !in knownKeys) put(k, v)
        }
        put("html", markdownToHtml(bodyWithAllPhotos))
        put("markdown", bodyWithAllPhotos)
        put("embeds", buildJsonArray {
            for (diag in newDiagrams) {
                add(buildJsonObject {
                    if (diag.id.isNotEmpty()) put("id", diag.id)
                    put("sourceNoteId", diag.sourceNoteId)
                    put("type", diag.type)
                    put("title", diag.title)
                    put("assetId", diag.assetId)
                    if (diag.updatedAt.isNotEmpty()) put("updatedAt", diag.updatedAt)
                })
            }
        })
        if (newVoiceClips.isNotEmpty()) {
            put("voiceClips", buildJsonArray {
                for (vc in newVoiceClips) {
                    add(encodeVoiceNoteContent(vc, includeClipMeta = true))
                }
            })
        }
        if (newDocAttachments.isNotEmpty()) {
            put("docAttachments", buildJsonArray {
                for (da in newDocAttachments) {
                    add(encodeDocAttachmentJson(da))
                }
            })
        }
        if (newVideoAttachments.isNotEmpty()) {
            put("videoAttachments", buildJsonArray {
                for (va in newVideoAttachments) {
                    add(encodeVideoAttachmentJson(va))
                }
            })
        }
    }
    return base.copy(title = newTitle, content = newContent)
}

internal fun isVideoDocumentUri(rawMime: String, uri: Uri): Boolean {
    val pathLc = uri.toString().substringBefore('?').lowercase()
    return rawMime.startsWith("video/") ||
        pathLc.endsWith(".mp4") || pathLc.endsWith(".mov") ||
        pathLc.endsWith(".webm") || pathLc.endsWith(".m4v") ||
        pathLc.endsWith(".mkv") || pathLc.endsWith(".avi")
}

internal fun createBlankDocAttachment(
    docKind: String,
    vault: VaultManager,
): DocAttachmentData {
    val (bytes, fname, mime) = OfficeCodec.createBlank(docKind)
    val (aid, savedMime) = vault.saveAsset(bytes, mime)
    val docId = "doc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
    return DocAttachmentData(
        id = docId,
        assetId = aid,
        fileName = fname,
        mime = savedMime,
        docKind = docKind,
        sizeBytes = bytes.size.toLong(),
        updatedAt = utcNowIso(),
    )
}

internal fun importDocAttachmentFromUri(
    context: Context,
    uri: Uri,
    vault: VaultManager,
): DocAttachmentData {
    var displayName = ""
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val colIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (colIdx >= 0 && !c.isNull(colIdx)) {
                displayName = c.getString(colIdx).orEmpty().trim()
            }
        }
    }
    val rawMime = context.contentResolver.getType(uri)?.trim().orEmpty()
    val bytes = context.contentResolver.openInputStream(uri)?.use {
        readStreamBounded(it, 40 * 1024 * 1024)
    } ?: error("文档体积超出上限")
    if (bytes.isEmpty()) error("文档内容为空")

    val isPdfBytes = OfficeCodec.isPdfHeader(bytes)
    val (normMime, ext) = if (isPdfBytes) {
        OfficeCodec.PDF_MIME to ".pdf"
    } else {
        OfficeCodec.normalizeMimeAndExt(displayName, rawMime)
    }
    val finalName = when {
        displayName.isEmpty() -> if (isPdfBytes) "文档.pdf" else "文档$ext"
        isPdfBytes && !displayName.endsWith(".pdf", ignoreCase = true) -> "$displayName.pdf"
        else -> displayName
    }
    val kind = if (isPdfBytes) "pdf" else OfficeCodec.classifyDocKind(finalName, normMime)
    val pageCount = if (kind == "pdf") OfficeCodec.inspectPdfPageCount(bytes).coerceAtLeast(1) else 0
    val (aid, savedMime) = vault.saveAsset(bytes, normMime)
    val docId = "doc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
    return DocAttachmentData(
        id = docId,
        assetId = aid,
        fileName = finalName,
        mime = if (kind == "pdf") OfficeCodec.PDF_MIME else savedMime,
        docKind = kind,
        docType = kind,
        pageCount = pageCount,
        sizeBytes = bytes.size.toLong(),
        updatedAt = utcNowIso(),
    )
}

internal fun importInlineAudioFromUri(
    context: Context,
    uri: Uri,
    vault: VaultManager,
): VoiceClipData {
    val rawMime = context.contentResolver.getType(uri)?.trim()?.lowercase().orEmpty()
    val cleanMime = if (rawMime.startsWith("audio/")) rawMime else "audio/mp4"
    val bytes = context.contentResolver.openInputStream(uri)?.use {
        readStreamBounded(it, VoiceClient.MAX_AUDIO_UPLOAD_BYTES)
    } ?: error("音频文件过大（单段上限 50MB）")
    if (bytes.isEmpty()) error("音频文件为空")
    val ext = ParcelCodec.mimeToExt(cleanMime).takeIf { it != ".bin" } ?: ".m4a"
    val tmpDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
    val tmp = File(tmpDir, "probe_${System.nanoTime()}$ext")
    val durMs = try {
        tmp.writeBytes(bytes)
        probeAudioDurationMs(tmp)
    } finally {
        runCatching { tmp.delete() }
    }
    val (aid, savedMime) = vault.saveAsset(bytes, cleanMime)
    val clipId = "vc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
    return VoiceClipData(
        id = clipId,
        title = "语音片段",
        segments = listOf(
            VoiceSegment(
                assetId = aid,
                mime = savedMime,
                durationMs = durMs.coerceAtLeast(1000L),
                createdAt = utcNowIso(),
            )
        ),
        durationMs = durMs.coerceAtLeast(1000L),
    )
}

internal suspend fun recognizeBatchPayloads(
    payloads: List<OcrSourcePayload>,
    ocrConfig: OcrConfig,
    noteId: String,
    vault: VaultManager,
    indexToVaultOnSuccess: Boolean,
    forceFormat: String? = null,
): Pair<OcrSheetSession?, String> = withContext(Dispatchers.IO) {
    val hasPdf = payloads.any { OcrClient.isPdfPayload(it.bytes, it.mime) }
    val fetchFmt = when {
        !forceFormat.isNullOrBlank() -> forceFormat
        hasPdf -> "markdown"
        else -> "text"
    }
    val texts = ArrayList<String>()
    var lastError = ""
    var allLong = payloads.isNotEmpty()
    for (item in payloads) {
        if (!OcrClient.isLongScreenshot(item.bytes)) {
            allLong = false
        }
        val reqFmt = when {
            (fetchFmt == "markdown" || fetchFmt == "table") && OcrClient.isLongScreenshot(item.bytes) -> "text"
            fetchFmt == "table" && OcrClient.isPdfPayload(item.bytes, item.mime) -> "markdown"
            else -> fetchFmt
        }
        val res = runCatching {
            OcrClient.recognizeBytes(
                imageBytes = item.bytes,
                mime = item.mime,
                config = ocrConfig,
                format = reqFmt,
            )
        }.getOrElse {
            OcrRecognizeResult(ok = false, error = it.message ?: "识别失败")
        }
        if (res.ok && res.text.isNotBlank()) {
            texts.add(res.text.trim())
        } else if (res.error.isNotBlank()) {
            lastError = res.error
        }
    }
    if (indexToVaultOnSuccess && texts.isNotEmpty()) {
        val indexedText = texts.joinToString("\n\n")
        runCatching {
            vault.updateNoteOcrText(noteId, indexedText, append = true)
            for (item in payloads) {
                item.assetId?.let { vault.recordNoteOcrAsset(noteId, it) }
            }
        }
    }
    if (texts.isNotEmpty()) {
        val joined = texts.joinToString("\n\n")
        val wantMarkdownMode = fetchFmt == "table" || fetchFmt == "markdown"
        val hasTable = joined.lineSequence().any { isGfmTableSeparator(it) }
        val uiInitFmt = if (wantMarkdownMode || (hasPdf && hasTable)) "markdown" else "text"
        OcrSheetSession(
            sessionId = System.currentTimeMillis(),
            payloads = payloads,
            initialFormat = uiInitFmt,
            initialTextResult = if (uiInitFmt == "text") joined else null,
            initialMarkdownResult = if (uiInitFmt == "markdown") joined else null,
            allLongImages = allLong,
        ) to ""
    } else {
        null to lastError.ifBlank { "未识别到文字" }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TextOcrSourcePickerSheet(
    embeds: List<TextEmbedItem>,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onOcrAssets: (List<String>) -> Unit,
    onRecognizeTableAssets: ((List<String>) -> Unit)? = null,
    onCaptureRectify: () -> Unit,
    onPickExternalFile: () -> Unit,
    onRectifyAsset: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        SyncDialogWindowSecureFlag()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("识图", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                if (embeds.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onRecognizeTableAssets != null) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onRecognizeTableAssets(embeds.map { it.assetId })
                                },
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                            ) {
                                Text("识表", color = colors.textPrimary)
                            }
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                onOcrAssets(embeds.map { it.assetId })
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                            ),
                        ) {
                            Text(if (embeds.size == 1) "识图当前图片" else "全部识图 (${embeds.size})")
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onCaptureRectify()
                    },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("拍照矫正", color = colors.textPrimary)
                }
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onPickExternalFile()
                    },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("选择文件", color = colors.textPrimary)
                }
            }
            if (embeds.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for ((index, item) in embeds.withIndex()) {
                        EmbedPickerThumb(
                            index = index + 1,
                            assetId = item.assetId,
                            vault = vault,
                            onClick = {
                                onDismiss()
                                onOcrAssets(listOf(item.assetId))
                            },
                            onRectify = {
                                onDismiss()
                                onRectifyAsset(item.assetId)
                            },
                            onRecognizeTable = if (onRecognizeTableAssets != null) {
                                {
                                    onDismiss()
                                    onRecognizeTableAssets(listOf(item.assetId))
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TextEditorImageCropAndPdfOverlays(
    previewImageItem: TextEmbedItem?,
    cropRequest: PerspectiveCropRequest?,
    activePdfSession: PdfPreviewSession?,
    noteId: String,
    serializedMarkdown: String,
    ocrConfig: OcrConfig,
    vault: VaultManager,
    onDismissPreview: () -> Unit,
    onOpenCropRequest: (PerspectiveCropRequest) -> Unit,
    onDismissCrop: () -> Unit,
    onDismissPdf: () -> Unit,
    onFlushBeforeAssetReplace: () -> Unit,
    onReplaceNoteAsset: (suspend (oldAssetId: String, newBytes: ByteArray, mime: String) -> ReplacedAssetResult)?,
    onInsertImageItem: (TextEmbedItem) -> Unit,
    onAssetReplacedInNote: (ReplacedAssetResult, String, List<TextEmbedItem>, List<LinkedDiagramEmbed>) -> Unit,
    onRunOcrPayloads: (busyTag: String, payloads: List<OcrSourcePayload>, indexToVaultOnSuccess: Boolean) -> Unit,
    onPdfZonesCompleted: (OcrSheetSession) -> Unit,
    onMessage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()

    previewImageItem?.let { item ->
        FullscreenImagePreviewDialog(
            item = item,
            vault = vault,
            onDismiss = onDismissPreview,
            onRectify = { rawBytes, rawMime ->
                onDismissPreview()
                onOpenCropRequest(
                    PerspectiveCropRequest(
                        requestId = System.currentTimeMillis(),
                        rawBytes = rawBytes,
                        mime = rawMime,
                        assetId = item.assetId,
                        isCameraCapture = false,
                    )
                )
            },
            onMessage = onMessage,
        )
    }

    cropRequest?.let { req ->
        PerspectiveCropDialog(
            request = req,
            onDismiss = onDismissCrop,
            onConfirm = { rectifiedBytes, toggleChecked ->
                onDismissCrop()
                scope.launch {
                    if (req.isCameraCapture) {
                        if (toggleChecked) {
                            val saved = withContext(Dispatchers.IO) {
                                runCatching {
                                    val (aid, resolvedMime) = vault.saveAsset(rectifiedBytes, "image/jpeg")
                                    vault.recordNoteOcrAsset(noteId, aid)
                                    TextEmbedItem(assetId = aid, mime = resolvedMime, name = "image")
                                }
                            }
                            saved.onSuccess { newItem ->
                                onInsertImageItem(newItem)
                                onRunOcrPayloads(
                                    newItem.assetId,
                                    listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = newItem.mime, assetId = newItem.assetId)),
                                    true,
                                )
                            }.onFailure { err ->
                                onMessage(err.message ?: "保存图片失败")
                            }
                        } else {
                            onRunOcrPayloads(
                                "_camera_rectified_",
                                listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = "image/jpeg", assetId = null)),
                                false,
                            )
                        }
                    } else if (req.assetId != null) {
                        if (toggleChecked) {
                            onFlushBeforeAssetReplace()
                            val replaceRes = runCatching {
                                if (onReplaceNoteAsset != null) {
                                    onReplaceNoteAsset(req.assetId, rectifiedBytes, "image/jpeg")
                                } else {
                                    withContext(Dispatchers.IO) {
                                        vault.replaceNoteAsset(
                                            noteId = noteId,
                                            oldAssetId = req.assetId,
                                            newBytes = rectifiedBytes,
                                            mime = "image/jpeg",
                                            markOcrIndexed = true,
                                        )
                                    }
                                }
                            }
                            replaceRes.onSuccess { replaced ->
                                val nextMd = stripLegacyDiagramFooterMarkdown(
                                    replaced.note.content["markdown"]?.jsonPrimitive?.contentOrNull
                                        ?: serializedMarkdown.replace("asset://${req.assetId}", "asset://${replaced.newAssetId}")
                                )
                                val nextEmbeds = parseAllEmbeds(replaced.note.content, nextMd)
                                val nextDiagrams = parseLinkedDiagramEmbeds(replaced.note.content)
                                onAssetReplacedInNote(replaced, nextMd, nextEmbeds, nextDiagrams)
                                onRunOcrPayloads(
                                    replaced.newAssetId,
                                    listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = replaced.mime, assetId = replaced.newAssetId)),
                                    true,
                                )
                            }.onFailure { err ->
                                onMessage(err.message ?: "替换原图失败")
                            }
                        } else {
                            onRunOcrPayloads(
                                req.assetId,
                                listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = "image/jpeg", assetId = req.assetId)),
                                false,
                            )
                        }
                    } else {
                        onRunOcrPayloads(
                            "_external_rectified_",
                            listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = "image/jpeg", assetId = null)),
                            false,
                        )
                    }
                }
            },
        )
    }

    activePdfSession?.let { pdfSess ->
        PdfZoneOcrDialog(
            pdfSession = pdfSess,
            ocrConfig = ocrConfig,
            onDismiss = onDismissPdf,
            onCompleted = { multiRes, zonesCfg ->
                onDismissPdf()
                val defaultText = if (zonesCfg.activeZoneCount >= 2) multiRes.merged.text else multiRes.main.text.ifBlank { multiRes.merged.text }
                val defaultMd = if (zonesCfg.activeZoneCount >= 2) multiRes.merged.markdown else multiRes.main.markdown.ifBlank { multiRes.merged.markdown }
                val hasTable = zonesCfg.main != null && multiRes.main.markdown.lineSequence().any { isGfmTableSeparator(it) }
                onPdfZonesCompleted(
                    OcrSheetSession(
                        sessionId = System.currentTimeMillis(),
                        payloads = emptyList(),
                        initialFormat = if (hasTable) "markdown" else "text",
                        initialTextResult = defaultText,
                        initialMarkdownResult = defaultMd,
                        multiZones = multiRes,
                        zonesConfig = zonesCfg,
                    )
                )
            },
        )
    }
}
