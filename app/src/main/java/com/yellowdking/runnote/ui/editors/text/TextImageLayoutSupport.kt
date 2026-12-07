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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.LinkedDiagramEmbed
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
import com.yellowdking.runnote.data.computePinchLinearImageResizeFloat
import com.yellowdking.runnote.data.encodeDocAttachmentJson
import com.yellowdking.runnote.data.encodeVideoAttachmentJson
import com.yellowdking.runnote.data.encodeVoiceNoteContent
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseGifMeta
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import com.yellowdking.runnote.data.utcNowIso
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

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
        val buf0 = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val buf1 = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val canvas0 = android.graphics.Canvas(buf0)
        val canvas1 = android.graphics.Canvas(buf1)
        val durMs = max(if (movie.duration() > 0) movie.duration() else gifMeta.totalDurationMs, 400)
        val startMs = SystemClock.uptimeMillis()
        var useSecond = false

        while (isActive) {
            val relMs = ((SystemClock.uptimeMillis() - startMs) % durMs.toLong()).toInt()
            val nextBmp = withContext(Dispatchers.Default) {
                val targetBuf = if (useSecond) buf1 else buf0
                val targetCanvas = if (useSecond) canvas1 else canvas0
                targetBuf.eraseColor(android.graphics.Color.TRANSPARENT)
                targetCanvas.save()
                targetCanvas.scale(scale, scale)
                movie.setTime(relMs)
                movie.draw(targetCanvas, 0f, 0f)
                targetCanvas.restore()
                targetBuf.asImageBitmap()
            }
            useSecond = !useSecond
            state = state.copy(bitmap = nextBmp)
            delay(80L)
        }
    }
    return state
}

private fun Modifier.twoFingerLinearPinchResize(
    enabled: Boolean,
    key1: Any,
    wrapMode: String,
    getCurrentPctFloat: () -> Float,
    onPinchStart: () -> Unit,
    onPinchUpdate: (Float) -> Unit,
    onPinchEnd: (Float) -> Unit,
): Modifier {
    if (!enabled) return this
    return this.pointerInput(key1, wrapMode) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pinchActive = false
            var initialSpan = 0f
            var pinchStartPct = 100f
            val maxPct = if (wrapMode == "left" || wrapMode == "right") 65f else 100f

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
                            pinchStartPct = getCurrentPctFloat().coerceIn(20f, maxPct)
                            onPinchStart()
                        }
                    } else if (initialSpan >= 12f && span > 0f) {
                        val nextFloat = computePinchLinearImageResizeFloat(
                            startPct = pinchStartPct,
                            cumulativeScale = span / initialSpan,
                            wrapMode = wrapMode,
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
    widthFraction: Float = 1f,
    wrapMode: String = "none",
    fillContainerWidth: Boolean = false,
    initialWidthPercent: Int = (widthFraction * 100f).roundToInt(),
    onResizeStart: (() -> Unit)? = null,
    onLivePctChange: ((Float, Boolean) -> Unit)? = null,
    onResizeChange: ((Int) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val assetState = rememberVaultAssetState(assetId = assetId, vault = vault, maxDim = 2048)
    val bitmap = assetState.bitmap
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65f else 100f
    val targetPctFloat = if (fillContainerWidth) {
        initialWidthPercent.toFloat().coerceIn(20f, maxPct)
    } else {
        (widthFraction * 100f).coerceIn(20f, maxPct)
    }

    var pinchingResize by remember(assetId) { mutableStateOf(false) }
    var livePctFloat by remember(assetId) { mutableFloatStateOf(targetPctFloat) }
    var lastPinchEndUptimeMs by remember(assetId) { mutableLongStateOf(0L) }
    val latestOnResize by rememberUpdatedState(onResizeChange)
    val latestOnResizeStart by rememberUpdatedState(onResizeStart)
    val latestOnLivePct by rememberUpdatedState(onLivePctChange)
    val latestLivePct by rememberUpdatedState(livePctFloat)

    LaunchedEffect(targetPctFloat, pinchingResize) {
        if (!pinchingResize) {
            livePctFloat = targetPctFloat
        }
    }

    val effFraction = if (fillContainerWidth) 1f else (livePctFloat.coerceIn(20f, 100f) / 100f)

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(
            if (pinchingResize) 1.5.dp else 1.dp,
            if (pinchingResize) colors.accent else colors.borderSubtle,
        ),
        modifier = Modifier
            .fillMaxWidth(effFraction)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .clickable {
                if (!pinchingResize && SystemClock.uptimeMillis() - lastPinchEndUptimeMs > 250L) {
                    onClick()
                }
            }
            .twoFingerLinearPinchResize(
                enabled = onResizeChange != null,
                key1 = assetId,
                wrapMode = wrapMode,
                getCurrentPctFloat = { latestLivePct },
                onPinchStart = {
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
                    lastPinchEndUptimeMs = SystemClock.uptimeMillis()
                    livePctFloat = finalFloat
                    latestOnLivePct?.invoke(finalFloat, false)
                    latestOnResize?.invoke(finalFloat.roundToInt())
                },
            ),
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

            if (pinchingResize) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface.copy(alpha = 0.92f),
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    Text(
                        text = "${livePctFloat.roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun EditorInlineImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    widthPercent: Int = 100,
    wrapMode: String = "none",
    fillContainerWidth: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRecognizeTable: (() -> Unit)? = null,
    onRectify: () -> Unit,
    onRemove: () -> Unit,
    onResizeStart: (() -> Unit)? = null,
    onLivePctChange: ((Float, Boolean) -> Unit)? = null,
    onResizeChange: ((Int) -> Unit)? = null,
    onWrapChange: ((String) -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val assetState = rememberVaultAssetState(assetId = assetId, vault = vault, maxDim = 2048)
    val bitmap = assetState.bitmap
    val maxPct = if (wrapMode == "left" || wrapMode == "right") 65f else 100f
    val clampedTarget = widthPercent.toFloat().coerceIn(20f, maxPct)

    var pinchingResize by remember(assetId) { mutableStateOf(false) }
    var livePctFloat by remember(assetId) { mutableFloatStateOf(clampedTarget) }
    var lastPinchEndUptimeMs by remember(assetId) { mutableLongStateOf(0L) }
    var lastDispatchedPct by remember(assetId) { mutableStateOf(widthPercent) }

    val latestWidthPct by rememberUpdatedState(widthPercent)
    val latestOnResize by rememberUpdatedState(onResizeChange)
    val latestOnResizeStart by rememberUpdatedState(onResizeStart)
    val latestOnLivePct by rememberUpdatedState(onLivePctChange)
    val latestLivePct by rememberUpdatedState(livePctFloat)

    LaunchedEffect(clampedTarget, pinchingResize) {
        if (!pinchingResize) {
            livePctFloat = clampedTarget
            lastDispatchedPct = clampedTarget.roundToInt()
        }
    }

    val effFraction = if (fillContainerWidth) 1f else (livePctFloat.coerceIn(20f, 100f) / 100f)

    Column(
        modifier = Modifier.fillMaxWidth(effFraction),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.card),
            color = colors.bgInset,
            border = BorderStroke(
                if (pinchingResize) 1.5.dp else 1.dp,
                if (pinchingResize) colors.accent else colors.borderSubtle,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(RunNoteRadii.card))
                .clickable {
                    if (!pinchingResize && SystemClock.uptimeMillis() - lastPinchEndUptimeMs > 250L) {
                        onPreview()
                    }
                }
                .twoFingerLinearPinchResize(
                    enabled = onResizeChange != null,
                    key1 = assetId,
                    wrapMode = wrapMode,
                    getCurrentPctFloat = { latestLivePct },
                    onPinchStart = {
                        pinchingResize = true
                        lastDispatchedPct = latestWidthPct
                        latestOnResizeStart?.invoke()
                        latestOnLivePct?.invoke(latestLivePct, true)
                    },
                    onPinchUpdate = { nextFloat ->
                        livePctFloat = nextFloat
                        latestOnLivePct?.invoke(nextFloat, true)
                        val nextInt = nextFloat.roundToInt()
                        if (nextInt != lastDispatchedPct) {
                            lastDispatchedPct = nextInt
                            latestOnResize?.invoke(nextInt)
                        }
                    },
                    onPinchEnd = { finalFloat ->
                        pinchingResize = false
                        lastPinchEndUptimeMs = SystemClock.uptimeMillis()
                        livePctFloat = finalFloat
                        latestOnLivePct?.invoke(finalFloat, false)
                        val finalInt = finalFloat.roundToInt()
                        lastDispatchedPct = finalInt
                        latestOnResize?.invoke(finalInt)
                    },
                ),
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

                if (pinchingResize) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgSurface.copy(alpha = 0.92f),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text(
                            text = "${livePctFloat.roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onWrapChange != null) {
                listOf("none" to "不环绕", "left" to "左环绕", "right" to "右环绕").forEach { (key, lbl) ->
                    val active = wrapMode == key
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = if (active) colors.accentSoft else colors.bgSurface,
                        border = BorderStroke(1.dp, if (active) colors.accent else colors.borderSubtle),
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .clickable { onWrapChange(key) },
                    ) {
                        Text(
                            text = lbl,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) colors.accent else colors.textSecondary,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (onMoveUp != null && canMoveUp) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(onClick = onMoveUp),
                ) {
                    Text("上移", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            if (onMoveDown != null && canMoveDown) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(onClick = onMoveDown),
                ) {
                    Text("下移", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }

            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(enabled = !ocrBusy, onClick = onOcr),
            ) {
                Text(
                    text = if (ocrBusy) "识别中" else "识图",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            if (onRecognizeTable != null && !assetState.isAnimatedGif) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(enabled = !ocrBusy, onClick = onRecognizeTable),
                ) {
                    Text(
                        text = "识表",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            if (!assetState.isAnimatedGif) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(enabled = !ocrBusy, onClick = onRectify),
                ) {
                    Text(
                        text = "区域矫正",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun WrappedImageAndTextSegmentRow(
    imgSeg: EditableNoteSegment.Image,
    wrappedTextSeg: EditableNoteSegment.Text,
    vault: VaultManager,
    ocrBusy: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRecognizeTable: (() -> Unit)? = null,
    onRectify: () -> Unit,
    onRemove: () -> Unit,
    onResizeStart: (() -> Unit)? = null,
    onResizeChange: (Int) -> Unit,
    onWrapChange: (String) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onTextChange: (TextFieldValue) -> Unit,
    onTextFocused: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var livePinching by remember(imgSeg.uid) { mutableStateOf(false) }
    var livePct by remember(imgSeg.uid) { mutableFloatStateOf(imgSeg.widthPercent.coerceIn(20, 65).toFloat()) }
    LaunchedEffect(imgSeg.widthPercent, livePinching) {
        if (!livePinching) {
            livePct = imgSeg.widthPercent.coerceIn(20, 65).toFloat()
        }
    }
    val imgWeight = (livePct.coerceIn(20f, 65f)) / 100f
    val txtWeight = (1f - imgWeight).coerceAtLeast(0.35f)

    @Composable
    fun WrappedImgBox(mod: Modifier) {
        Column(modifier = mod) {
            EditorInlineImageCard(
                assetId = imgSeg.assetId,
                vault = vault,
                ocrBusy = ocrBusy,
                widthPercent = imgSeg.widthPercent,
                wrapMode = imgSeg.wrapMode,
                fillContainerWidth = true,
                canMoveUp = canMoveUp,
                canMoveDown = canMoveDown,
                onPreview = onPreview,
                onOcr = onOcr,
                onRecognizeTable = onRecognizeTable,
                onRectify = onRectify,
                onRemove = onRemove,
                onResizeStart = onResizeStart,
                onLivePctChange = { pct, active ->
                    livePinching = active
                    livePct = pct.coerceIn(20f, 65f)
                },
                onResizeChange = onResizeChange,
                onWrapChange = onWrapChange,
                onMoveUp = onMoveUp,
                onMoveDown = onMoveDown,
            )
        }
    }

    @Composable
    fun WrappedTxtBox(mod: Modifier) {
        BasicTextField(
            value = wrappedTextSeg.field,
            onValueChange = onTextChange,
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = colors.textPrimary,
                lineHeight = 24.sp,
            ),
            cursorBrush = SolidColor(colors.accent),
            decorationBox = { inner ->
                if (wrappedTextSeg.field.text.isEmpty()) {
                    Text("输入环绕文字…", style = MaterialTheme.typography.bodyLarge, color = colors.textMuted)
                }
                inner()
            },
            modifier = mod
                .heightIn(min = 120.dp)
                .onFocusChanged { fs ->
                    if (fs.isFocused) onTextFocused()
                },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (imgSeg.wrapMode == "left") {
            WrappedImgBox(Modifier.weight(imgWeight))
            WrappedTxtBox(Modifier.weight(txtWeight))
        } else {
            WrappedTxtBox(Modifier.weight(txtWeight))
            WrappedImgBox(Modifier.weight(imgWeight))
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
                color = Color.Black.copy(alpha = 0.94f),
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
                color = Color.Black.copy(alpha = 0.94f),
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
    val assetState = rememberVaultAssetState(assetId = item.assetId, vault = vault, maxDim = 4096)
    val bitmap = assetState.bitmap
    val rawBytes = assetState.rawBytes
    val rawMime = assetState.mime
    var scale by remember(item.assetId) { mutableFloatStateOf(1f) }
    var offset by remember(item.assetId) { mutableStateOf(Offset.Zero) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }

    fun clampOffsetForScale(rawOffset: Offset, targetScale: Float): Offset {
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onSizeChanged { stageSize = it }
            .pointerInput(item.assetId) {
                detectTapGestures(
                    onDoubleTap = { tapPos ->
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
                            clampOffsetForScale(focusShift, targetScale)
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
                )
            }
            .pointerInput(item.assetId) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val prevScale = scale
                    val nextScale = (prevScale * zoom).coerceIn(1f, 4f)
                    val actualZoom = if (prevScale > 0f) (nextScale / prevScale) else 1f
                    scale = nextScale
                    if (nextScale > 1f && stageSize.width > 0 && stageSize.height > 0) {
                        val center = Offset(stageSize.width * 0.5f, stageSize.height * 0.5f)
                        val relCentroid = centroid - center - offset
                        val zoomedOffset = offset + pan - relCentroid * (actualZoom - 1f)
                        offset = clampOffsetForScale(zoomedOffset, nextScale)
                    } else {
                        offset = Offset.Zero
                    }
                }
            },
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRectify != null && rawBytes != null && !assetState.isAnimatedGif) {
                    TextButton(
                        onClick = { onRectify(rawBytes, rawMime) },
                    ) {
                        Text("区域矫正", color = Color.White)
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
                    Icon(Icons.Rounded.Download, contentDescription = "保存", tint = Color.White)
                }
                IconButton(onClick = {
                    val bytes = rawBytes ?: return@IconButton
                    val ext = when {
                        rawMime.contains("gif", ignoreCase = true) -> "gif"
                        rawMime.contains("jpeg", ignoreCase = true) || rawMime.contains("jpg", ignoreCase = true) -> "jpg"
                        rawMime.contains("webp", ignoreCase = true) -> "webp"
                        else -> "png"
                    }
                    shareBytesAsFile(context, bytes, rawMime, "runnote_${item.assetId.take(8)}.$ext")
                }) {
                    Icon(Icons.Rounded.Share, contentDescription = "分享", tint = Color.White)
                }
            }
        }
    }
}

private fun saveImageToGallery(context: Context, bytes: ByteArray, mime: String, name: String): Boolean {
    return runCatching {
        val ext = when {
            mime.contains("gif", ignoreCase = true) -> "gif"
            mime.contains("jpeg", ignoreCase = true) || mime.contains("jpg", ignoreCase = true) -> "jpg"
            else -> "png"
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RunNote")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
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

internal fun applyImageLayoutUpdate(
    segments: List<EditableNoteSegment>,
    segIndex: Int,
    nextWidth: Int? = null,
    nextWrap: String? = null,
): List<EditableNoteSegment>? {
    val imgSeg = segments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return null
    val resolvedWrap = nextWrap ?: imgSeg.wrapMode
    val resolvedWidth = when {
        nextWidth != null -> nextWidth.coerceIn(20, 100)
        nextWrap != null && nextWrap != "none" && imgSeg.wrapMode == "none" && imgSeg.widthPercent > 65 -> 45
        else -> imgSeg.widthPercent.coerceIn(20, 100)
    }
    if (resolvedWidth == imgSeg.widthPercent && resolvedWrap == imgSeg.wrapMode) return null
    val mutable = segments.toMutableList()
    mutable[segIndex] = imgSeg.copy(widthPercent = resolvedWidth, wrapMode = resolvedWrap)
    return mutable
}

internal fun moveImageSegmentInList(
    segments: List<EditableNoteSegment>,
    segIndex: Int,
    direction: Int,
): List<EditableNoteSegment>? {
    if (segments.getOrNull(segIndex) !is EditableNoteSegment.Image) return null
    val mutable = segments.toMutableList()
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
        } else if (segIndex - 2 in mutable.indices) {
            val prev2 = mutable.removeAt(segIndex)
            mutable.add(segIndex - 2, prev2)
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
        } else if (segIndex + 2 < mutable.size) {
            val movedImg = mutable.removeAt(segIndex)
            mutable.add((segIndex + 2).coerceAtMost(mutable.size), movedImg)
        }
    }
    return mutable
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
