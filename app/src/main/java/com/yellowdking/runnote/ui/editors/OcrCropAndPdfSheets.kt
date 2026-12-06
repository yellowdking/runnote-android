package com.yellowdking.runnote.ui.editors

import android.graphics.Bitmap
import android.os.Build
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.yellowdking.runnote.data.AspectPreset
import com.yellowdking.runnote.data.DocumentCropEngine
import com.yellowdking.runnote.data.MultiZoneRecognizeResult
import com.yellowdking.runnote.data.NormalizedQuad
import com.yellowdking.runnote.data.NormalizedRect
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.PdfPreviewSession
import com.yellowdking.runnote.data.PdfZonesConfig
import com.yellowdking.runnote.data.Point2D
import com.yellowdking.runnote.ui.theme.LocalWindowSecure
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private val STAGE_BG = Color(0xFF121615)
private val STAGE_SURFACE = Color(0xFF1B201F)
private val STAGE_BORDER = Color(0xFF2C3432)
private val ZONE_MAIN_COLOR = Color(0xFF4B8B78)
private val ZONE_HEADER_COLOR = Color(0xFF4E7FA8)
private val ZONE_FOOTER_COLOR = Color(0xFFC88A52)

@Composable
internal fun ConfigureEdgeToEdgeDialogWindow() {
    val view = LocalView.current
    val windowSecure = LocalWindowSecure.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (windowSecure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }
}

@Composable
internal fun PerspectiveCropDialog(
    request: PerspectiveCropRequest,
    onDismiss: () -> Unit,
    onConfirm: (rectifiedJpegBytes: ByteArray, actionToggleChecked: Boolean) -> Unit,
) {
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnConfirm by rememberUpdatedState(onConfirm)
    FullscreenOverlayPortal(key = "perspective_crop_${request.requestId}") {
        PerspectiveCropOverlayContent(
            request = request,
            onDismiss = { latestOnDismiss() },
            onConfirm = { bytes, checked -> latestOnConfirm(bytes, checked) },
        )
    }
}

@Composable
private fun PerspectiveCropOverlayContent(
    request: PerspectiveCropRequest,
    onDismiss: () -> Unit,
    onConfirm: (rectifiedJpegBytes: ByteArray, actionToggleChecked: Boolean) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(request.requestId) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    var basePixels by remember(request.requestId) { mutableStateOf<IntArray?>(null) }
    var baseW by remember(request.requestId) { mutableIntStateOf(0) }
    var baseH by remember(request.requestId) { mutableIntStateOf(0) }
    var decodeFailed by remember(request.requestId) { mutableStateOf(false) }
    var cropError by remember(request.requestId) { mutableStateOf("") }

    var quarterTurns by remember(request.requestId) { mutableIntStateOf(0) }
    var enhance by remember(request.requestId) { mutableStateOf(false) }
    var aspectPreset by remember(request.requestId) { mutableStateOf(AspectPreset.AUTO) }
    var quad by remember(request.requestId) { mutableStateOf(NormalizedQuad.DEFAULT_INSET) }
    var autoDetectedQuad by remember(request.requestId) { mutableStateOf(NormalizedQuad.DEFAULT_INSET) }
    var hasManualQuadEdit by remember(request.requestId) { mutableStateOf(false) }

    val showToggle = request.assetId != null || request.isCameraCapture
    val toggleLabel = if (request.isCameraCapture) "插入笔记" else "替换原图"
    var actionChecked by remember(request.requestId) { mutableStateOf(request.isCameraCapture) }
    var warpingBusy by remember(request.requestId) { mutableStateOf(false) }

    var rotatedData by remember(request.requestId) { mutableStateOf<Triple<IntArray, Int, Int>?>(null) }
    var displayBitmap by remember(request.requestId) { mutableStateOf<ImageBitmap?>(null) }
    var rotW by remember(request.requestId) { mutableIntStateOf(0) }
    var rotH by remember(request.requestId) { mutableIntStateOf(0) }

    // Drag state for fingertip magnifier loupe
    var activeHandle by remember { mutableIntStateOf(-1) } // 0..3 corners, 4..7 mid-edges
    var fingerScreenPos by remember { mutableStateOf(Offset.Zero) }
    var focusNormPt by remember { mutableStateOf(Point2D(0.5, 0.5)) }

    LaunchedEffect(request.requestId) {
        decodeFailed = false
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = DocumentCropEngine.decodeOrientedSoftwareBitmap(request.rawBytes, maxDim = 1600)
                    ?: return@runCatching null
                val w = bmp.width
                val h = bmp.height
                val px = IntArray(w * h)
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                bmp.recycle()
                Triple(px, w, h)
            }.getOrNull()
        }
        if (decoded != null) {
            basePixels = decoded.first
            baseW = decoded.second
            baseH = decoded.third
        } else {
            decodeFailed = true
        }
    }

    LaunchedEffect(basePixels, quarterTurns) {
        val px = basePixels ?: return@LaunchedEffect
        if (baseW <= 0 || baseH <= 0) return@LaunchedEffect
        val (rotatedTriple, q) = withContext(Dispatchers.Default) {
            val rotated = DocumentCropEngine.rotatePixelsQuarterTurns(px, baseW, baseH, quarterTurns)
            val detectedQuad = DocumentCropEngine.detectAutoQuadFromPixels(rotated.first, rotated.second, rotated.third)
            rotated to detectedQuad
        }
        rotatedData = rotatedTriple
        rotW = rotatedTriple.second
        rotH = rotatedTriple.third
        autoDetectedQuad = q
        if (!hasManualQuadEdit) {
            quad = q
        }
    }

    LaunchedEffect(rotatedData, enhance) {
        val (rPx, rw, rh) = rotatedData ?: return@LaunchedEffect
        if (rw <= 0 || rh <= 0) return@LaunchedEffect
        val imgBmp = withContext(Dispatchers.Default) {
            val visPx = if (enhance) DocumentCropEngine.applyContinuousToneEnhance(rPx, rw, rh) else rPx
            val b = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888)
            b.setPixels(visPx, 0, rw, 0, 0, rw, rh)
            b.asImageBitmap()
        }
        displayBitmap = imgBmp
    }

    val latestQuad by rememberUpdatedState(quad)

    BackHandler(enabled = !warpingBusy) {
        onDismiss()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = STAGE_BG,
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = STAGE_BG,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                Surface(color = STAGE_SURFACE) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                            )
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            enabled = !warpingBusy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "取消",
                                color = Color.White.copy(alpha = 0.85f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }

                        Text(
                            text = "区域矫正",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    if (hasManualQuadEdit) {
                                        quad = quad.rotatedClockwise()
                                    }
                                    quarterTurns = (quarterTurns + 1) % 4
                                },
                                enabled = !warpingBusy && displayBitmap != null,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RotateRight,
                                    contentDescription = "旋转",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = "旋转",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = if (enhance) colors.accent else Color.White.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                                    .clickable(enabled = !warpingBusy) { enhance = !enhance },
                            ) {
                                Text(
                                    text = "增强",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (enhance) colors.onAccent else Color.White,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            },
            bottomBar = {
                Surface(color = STAGE_SURFACE) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bottomEditorSafePadding(),
                    ) {
                        // Aspect Preset Strip: 自动 | 16:9 | 4:3 | A4
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(STAGE_BG)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            for (preset in AspectPreset.entries) {
                                val selected = aspectPreset == preset
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = if (selected) colors.accent else STAGE_SURFACE,
                                    border = BorderStroke(1.dp, if (selected) colors.accent else STAGE_BORDER),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable(enabled = !warpingBusy) { aspectPreset = preset },
                                ) {
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) colors.onAccent else Color.White.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }

                        if (cropError.isNotEmpty()) {
                            Text(
                                text = cropError,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.danger,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(STAGE_BG)
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }

                        // Bottom Bar: 重置 | 铺满 | 替换原图 [默认关] | 确认
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .systemGestureExclusion()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = Color.White.copy(alpha = 0.08f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable(enabled = !warpingBusy) {
                                            quad = autoDetectedQuad
                                            hasManualQuadEdit = false
                                        },
                                ) {
                                    Text(
                                        text = "重置",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Color.White.copy(alpha = 0.92f),
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = Color.White.copy(alpha = 0.08f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable(enabled = !warpingBusy) {
                                            quad = NormalizedQuad.FULL
                                            hasManualQuadEdit = true
                                        },
                                ) {
                                    Text(
                                        text = "铺满",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Color.White.copy(alpha = 0.92f),
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    )
                                }
                                if (showToggle) {
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        color = if (actionChecked) colors.accent.copy(alpha = 0.24f) else Color.Transparent,
                                        border = BorderStroke(1.dp, if (actionChecked) colors.accent else STAGE_BORDER),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                                            .clickable(enabled = !warpingBusy) { actionChecked = !actionChecked },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (actionChecked) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = colors.accent,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                            Text(
                                                text = toggleLabel,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (actionChecked) colors.accent else Color.White.copy(alpha = 0.78f),
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.width(8.dp))

                            Button(
                                onClick = {
                                    if (warpingBusy) return@Button
                                    warpingBusy = true
                                    cropError = ""
                                    val qSnap = quad
                                    val turnsSnap = quarterTurns
                                    val presetSnap = aspectPreset
                                    val enhanceSnap = enhance
                                    val checkSnap = actionChecked
                                    scope.launch {
                                        val res = withContext(Dispatchers.Default) {
                                            runCatching {
                                                DocumentCropEngine.rectifyImageBytes(
                                                    rawBytes = request.rawBytes,
                                                    quad = qSnap,
                                                    quarterTurnsClockwise = turnsSnap,
                                                    aspectPreset = presetSnap,
                                                    enhance = enhanceSnap,
                                                )
                                            }
                                        }
                                        warpingBusy = false
                                        res.onSuccess { jpegBytes ->
                                            onConfirm(jpegBytes, checkSnap)
                                        }.onFailure { err ->
                                            cropError = err.message ?: "矫正失败"
                                        }
                                    }
                                },
                                enabled = !warpingBusy && displayBitmap != null,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent,
                                ),
                            ) {
                                if (warpingBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.onAccent,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text("确认", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            // Interactive Quad Canvas + 2.5x Fingertip Magnifier Loupe
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val stageW = constraints.maxWidth.toFloat()
                val stageH = constraints.maxHeight.toFloat()
                val bmp = displayBitmap

                if (decodeFailed) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "无法解析图片",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.danger,
                        )
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            border = BorderStroke(1.dp, STAGE_BORDER),
                        ) {
                            Text("关闭", color = Color.White)
                        }
                    }
                } else if (bmp == null || rotW <= 0 || rotH <= 0) {
                    CircularProgressIndicator(color = colors.accent)
                } else {
                    val imgRect = remember(rotW, rotH, stageW, stageH) {
                        fitImageRectInStage(rotW, rotH, stageW, stageH)
                    }
                    val hitRadiusPx = with(density) { 36.dp.toPx() }
                    val loupeSizeDp = 96.dp
                    val loupeSizePx = with(density) { loupeSizeDp.toPx() }
                    val loupeOffsetAbovePx = with(density) { 72.dp.toPx() }
                    val topFlipThresholdPx = with(density) { 110.dp.toPx() }

                    Box(modifier = Modifier.fillMaxSize()) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(imgRect) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val curQ = latestQuad
                                        val corners = curQ.points()
                                        fun toScreen(pt: Point2D) = Offset(
                                            x = imgRect.left + (pt.x * imgRect.width).toFloat(),
                                            y = imgRect.top + (pt.y * imgRect.height).toFloat(),
                                        )
                                        val screenCorners = corners.map(::toScreen)
                                        val screenMids = (0 until 4).map { e ->
                                            val a = screenCorners[e]
                                            val b = screenCorners[(e + 1) % 4]
                                            Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                                        }

                                        var picked = -1
                                        var bestDist = hitRadiusPx
                                        for (i in 0 until 4) {
                                            val d = hypot(down.position.x - screenCorners[i].x, down.position.y - screenCorners[i].y)
                                            if (d < bestDist) {
                                                bestDist = d
                                                picked = i
                                            }
                                        }
                                        if (picked == -1) {
                                            for (e in 0 until 4) {
                                                val d = hypot(down.position.x - screenMids[e].x, down.position.y - screenMids[e].y)
                                                if (d < bestDist) {
                                                    bestDist = d
                                                    picked = 4 + e
                                                }
                                            }
                                        }
                                        if (picked == -1) return@awaitEachGesture

                                        down.consume()
                                        activeHandle = picked
                                        fingerScreenPos = down.position
                                        focusNormPt = if (picked < 4) {
                                            corners[picked]
                                        } else {
                                            val e = picked - 4
                                            val a = corners[e]; val b = corners[(e + 1) % 4]
                                            Point2D((a.x + b.x) * 0.5, (a.y + b.y) * 0.5)
                                        }
                                        var prevPos = down.position

                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!ch.pressed) {
                                                ch.consume()
                                                break
                                            }
                                            val delta = ch.position - prevPos
                                            prevPos = ch.position
                                            fingerScreenPos = ch.position
                                            ch.consume()

                                            val dxNorm = (delta.x / imgRect.width.coerceAtLeast(1f)).toDouble()
                                            val dyNorm = (delta.y / imgRect.height.coerceAtLeast(1f)).toDouble()
                                            val qNow = latestQuad
                                            val candidate = if (picked < 4) {
                                                val orig = qNow.points()[picked]
                                                qNow.withCorner(picked, Point2D(orig.x + dxNorm, orig.y + dyNorm))
                                            } else {
                                                val e = picked - 4
                                                val i1 = e
                                                val i2 = (e + 1) % 4
                                                val p1 = qNow.points()[i1]
                                                val p2 = qNow.points()[i2]
                                                qNow.withCorner(i1, Point2D(p1.x + dxNorm, p1.y + dyNorm))
                                                    .withCorner(i2, Point2D(p2.x + dxNorm, p2.y + dyNorm))
                                            }
                                            if (candidate.isConvex) {
                                                quad = candidate
                                                hasManualQuadEdit = true
                                                focusNormPt = if (picked < 4) {
                                                    candidate.points()[picked]
                                                } else {
                                                    val e = picked - 4
                                                    val a = candidate.points()[e]; val b = candidate.points()[(e + 1) % 4]
                                                    Point2D((a.x + b.x) * 0.5, (a.y + b.y) * 0.5)
                                                }
                                            }
                                        }
                                        activeHandle = -1
                                    }
                                },
                        ) {
                            drawImage(
                                image = bmp,
                                dstOffset = IntOffset(imgRect.left.roundToInt(), imgRect.top.roundToInt()),
                                dstSize = IntSize(imgRect.width.roundToInt().coerceAtLeast(1), imgRect.height.roundToInt().coerceAtLeast(1)),
                            )

                            fun toCanvas(pt: Point2D) = Offset(
                                x = imgRect.left + (pt.x * imgRect.width).toFloat(),
                                y = imgRect.top + (pt.y * imgRect.height).toFloat(),
                            )

                            val cPts = quad.points().map(::toCanvas)

                            // Outside-quad dimmed scrim
                            val scrimPath = Path().apply {
                                fillType = PathFillType.EvenOdd
                                addRect(imgRect)
                                moveTo(cPts[0].x, cPts[0].y)
                                lineTo(cPts[1].x, cPts[1].y)
                                lineTo(cPts[2].x, cPts[2].y)
                                lineTo(cPts[3].x, cPts[3].y)
                                close()
                            }
                            drawPath(scrimPath, Color.Black.copy(alpha = 0.52f))

                            // 3x3 perspective helper gridlines
                            val gridColor = Color.White.copy(alpha = 0.36f)
                            for (step in 1..2) {
                                val t = step / 3.0
                                val h0 = toCanvas(bilinearQuadPoint(quad, 0.0, t))
                                val h1 = toCanvas(bilinearQuadPoint(quad, 1.0, t))
                                drawLine(gridColor, h0, h1, strokeWidth = 1.dp.toPx())
                                val v0 = toCanvas(bilinearQuadPoint(quad, t, 0.0))
                                val v1 = toCanvas(bilinearQuadPoint(quad, t, 1.0))
                                drawLine(gridColor, v0, v1, strokeWidth = 1.dp.toPx())
                            }

                            // Quad border
                            val borderPath = Path().apply {
                                moveTo(cPts[0].x, cPts[0].y)
                                lineTo(cPts[1].x, cPts[1].y)
                                lineTo(cPts[2].x, cPts[2].y)
                                lineTo(cPts[3].x, cPts[3].y)
                                close()
                            }
                            drawPath(borderPath, color = colors.accent, style = Stroke(width = 2.2.dp.toPx()))

                            // 4 mid-edge handles
                            for (e in 0 until 4) {
                                val a = cPts[e]
                                val b = cPts[(e + 1) % 4]
                                val mid = Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                                drawCircle(color = Color.White, radius = 5.5.dp.toPx(), center = mid)
                                drawCircle(color = colors.accent, radius = 4.dp.toPx(), center = mid)
                            }

                            // 4 corner handles
                            for (p in cPts) {
                                drawCircle(color = Color.White, radius = 10.dp.toPx(), center = p)
                                drawCircle(color = colors.accent, radius = 7.5.dp.toPx(), center = p)
                            }
                        }

                        // 96.dp circular 2.5x fingertip magnifier loupe (72.dp above finger, flips near top)
                        if (activeHandle != -1) {
                            val flipDown = fingerScreenPos.y < topFlipThresholdPx
                            val centerY = if (flipDown) {
                                fingerScreenPos.y + loupeOffsetAbovePx + loupeSizePx * 0.2f
                            } else {
                                fingerScreenPos.y - loupeOffsetAbovePx
                            }
                            val loupeLeft = (fingerScreenPos.x - loupeSizePx * 0.5f)
                                .coerceIn(4f, (stageW - loupeSizePx - 4f).coerceAtLeast(4f))
                            val loupeTop = (centerY - loupeSizePx * 0.5f)
                                .coerceIn(4f, (stageH - loupeSizePx - 4f).coerceAtLeast(4f))

                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(loupeLeft.roundToInt(), loupeTop.roundToInt()) }
                                    .size(loupeSizeDp)
                                    .clip(CircleShape)
                                    .background(STAGE_BG)
                                    .border(2.dp, Color.White, CircleShape),
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val zoom = 2.5f
                                    val patchW = (bmp.width / (zoom * 4f)).roundToInt().coerceIn(16, bmp.width)
                                    val patchH = patchW.coerceAtMost(bmp.height)
                                    val cxPx = (focusNormPt.x * bmp.width).roundToInt()
                                    val cyPx = (focusNormPt.y * bmp.height).roundToInt()
                                    val srcLeft = (cxPx - patchW / 2).coerceIn(0, (bmp.width - patchW).coerceAtLeast(0))
                                    val srcTop = (cyPx - patchH / 2).coerceIn(0, (bmp.height - patchH).coerceAtLeast(0))
                                    drawImage(
                                        image = bmp,
                                        srcOffset = IntOffset(srcLeft, srcTop),
                                        srcSize = IntSize(patchW, patchH),
                                        dstOffset = IntOffset.Zero,
                                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                    )
                                    val c = Offset(size.width * 0.5f, size.height * 0.5f)
                                    val arm = 10.dp.toPx()
                                    drawLine(colors.accent, Offset(c.x - arm, c.y), Offset(c.x + arm, c.y), strokeWidth = 1.5.dp.toPx())
                                    drawLine(colors.accent, Offset(c.x, c.y - arm), Offset(c.x, c.y + arm), strokeWidth = 1.5.dp.toPx())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PdfZoneOcrDialog(
    pdfSession: PdfPreviewSession,
    ocrConfig: OcrConfig,
    onDismiss: () -> Unit,
    onCompleted: (MultiZoneRecognizeResult, PdfZonesConfig) -> Unit,
) {
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnCompleted by rememberUpdatedState(onCompleted)
    FullscreenOverlayPortal(key = "pdf_zone_${System.identityHashCode(pdfSession)}") {
        PdfZoneOcrOverlayContent(
            pdfSession = pdfSession,
            ocrConfig = ocrConfig,
            onDismiss = { latestOnDismiss() },
            onCompleted = { res, cfg -> latestOnCompleted(res, cfg) },
        )
    }
}

@Composable
private fun PdfZoneOcrOverlayContent(
    pdfSession: PdfPreviewSession,
    ocrConfig: OcrConfig,
    onDismiss: () -> Unit,
    onCompleted: (MultiZoneRecognizeResult, PdfZonesConfig) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(pdfSession) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    val totalPages = pdfSession.pageCount.coerceAtLeast(1)
    var currentPage by remember(pdfSession) { mutableIntStateOf(1) }
    var pageBitmap by remember(pdfSession) { mutableStateOf<ImageBitmap?>(null) }
    var pageW by remember(pdfSession) { mutableIntStateOf(0) }
    var pageH by remember(pdfSession) { mutableIntStateOf(0) }
    var isLandscapePage by remember(pdfSession) { mutableStateOf(false) }

    // Canonical odd-page normalized zone coordinates
    var mainEnabled by remember(pdfSession) { mutableStateOf(true) }
    var headerEnabled by remember(pdfSession) { mutableStateOf(false) }
    var footerEnabled by remember(pdfSession) { mutableStateOf(false) }

    var mainCanonical by remember(pdfSession) { mutableStateOf(NormalizedRect.DEFAULT_MAIN) }
    var headerCanonical by remember(pdfSession) { mutableStateOf(NormalizedRect.DEFAULT_HEADER) }
    var footerCanonical by remember(pdfSession) { mutableStateOf(NormalizedRect.DEFAULT_FOOTER) }

    var mirrorEven by remember(pdfSession) { mutableStateOf(false) }
    var pageRangeText by remember(pdfSession) { mutableStateOf("") }

    var runningJob by remember { mutableStateOf<Job?>(null) }
    var cancelFlag by remember { mutableStateOf<AtomicBoolean?>(null) }
    var donePages by remember { mutableIntStateOf(0) }
    var totalSelected by remember { mutableIntStateOf(0) }
    var errorText by remember { mutableStateOf("") }

    val isRunning = runningJob != null

    DisposableEffect(pdfSession) {
        onDispose {
            cancelFlag?.set(true)
            runningJob?.cancel()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                pdfSession.close()
            }
        }
    }

    LaunchedEffect(pdfSession, currentPage) {
        runCatching {
            val (bmp, landscape) = pdfSession.renderPageBitmap(currentPage - 1, maxDim = 1280)
            pageW = bmp.width
            pageH = bmp.height
            isLandscapePage = landscape
            pageBitmap = bmp.asImageBitmap()
        }.onFailure { err ->
            errorText = err.message ?: "渲染页面失败"
        }
    }

    val dispMain = mainCanonical.forDisplayPage(currentPage, mirrorEven, isLandscapePage)
    val dispHeader = headerCanonical.forDisplayPage(currentPage, mirrorEven, isLandscapePage)
    val dispFooter = footerCanonical.forDisplayPage(currentPage, mirrorEven, isLandscapePage)

    val latestDispMain by rememberUpdatedState(dispMain)
    val latestDispHeader by rememberUpdatedState(dispHeader)
    val latestDispFooter by rememberUpdatedState(dispFooter)
    val latestMainOn by rememberUpdatedState(mainEnabled)
    val latestHeaderOn by rememberUpdatedState(headerEnabled)
    val latestFooterOn by rememberUpdatedState(footerEnabled)
    val latestPage by rememberUpdatedState(currentPage)
    val latestMirror by rememberUpdatedState(mirrorEven)
    val latestLandscape by rememberUpdatedState(isLandscapePage)

    BackHandler(enabled = !isRunning) {
        onDismiss()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = STAGE_BG,
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = STAGE_BG,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        ),
                ) {
                    // Top Bar: 取消 | PDF 识图 | ‹ 第 X/N 页 ›
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(STAGE_SURFACE)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(
                            onClick = {
                                cancelFlag?.set(true)
                                runningJob?.cancel()
                                onDismiss()
                            },
                        ) {
                            Text("取消", color = Color.White.copy(alpha = 0.85f))
                        }

                        Text(
                            text = "PDF 识图",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { if (currentPage > 1) currentPage-- },
                                enabled = currentPage > 1 && !isRunning,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                    contentDescription = "上一页",
                                    tint = if (currentPage > 1 && !isRunning) Color.White else Color.White.copy(alpha = 0.3f),
                                )
                            }
                            Text(
                                text = "第 $currentPage/$totalPages 页",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                            IconButton(
                                onClick = { if (currentPage < totalPages) currentPage++ },
                                enabled = currentPage < totalPages && !isRunning,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = "下一页",
                                    tint = if (currentPage < totalPages && !isRunning) Color.White else Color.White.copy(alpha = 0.3f),
                                )
                            }
                        }
                    }

                    // Zone Toggles: 正文 | 页眉 | 页脚 + 奇偶镜像
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(STAGE_BG)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ZoneToggleChip("正文", ZONE_MAIN_COLOR, mainEnabled, enabled = !isRunning) {
                            mainEnabled = !mainEnabled
                        }
                        ZoneToggleChip("页眉", ZONE_HEADER_COLOR, headerEnabled, enabled = !isRunning) {
                            headerEnabled = !headerEnabled
                        }
                        ZoneToggleChip("页脚", ZONE_FOOTER_COLOR, footerEnabled, enabled = !isRunning) {
                            footerEnabled = !footerEnabled
                        }
                        Spacer(Modifier.width(4.dp))
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = if (mirrorEven) colors.accent.copy(alpha = 0.25f) else STAGE_SURFACE,
                            border = BorderStroke(1.dp, if (mirrorEven) colors.accent else STAGE_BORDER),
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable(enabled = !isRunning) { mirrorEven = !mirrorEven },
                        ) {
                            Text(
                                text = "奇偶镜像",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (mirrorEven) colors.accent else Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            },
            bottomBar = {
                Surface(color = STAGE_SURFACE) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                            )
                            .bottomEditorSafePadding()
                            .systemGestureExclusion()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (errorText.isNotEmpty()) {
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.danger,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = pageRangeText,
                                onValueChange = {
                                    pageRangeText = it
                                    errorText = ""
                                },
                                enabled = !isRunning,
                                singleLine = true,
                                placeholder = {
                                    Text("页码（如 1-15）", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.45f))
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = STAGE_BORDER,
                                ),
                                shape = RoundedCornerShape(RunNoteRadii.sm),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    pageRangeText = "$currentPage"
                                    errorText = ""
                                },
                                enabled = !isRunning,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                border = BorderStroke(1.dp, STAGE_BORDER),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text("当前页", style = MaterialTheme.typography.labelMedium, color = Color.White)
                            }
                            OutlinedButton(
                                onClick = {
                                    pageRangeText = ""
                                    errorText = ""
                                },
                                enabled = !isRunning,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                border = BorderStroke(1.dp, STAGE_BORDER),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text("全部", style = MaterialTheme.typography.labelMedium, color = Color.White)
                            }
                        }

                        Button(
                            onClick = {
                                if (isRunning) {
                                    cancelFlag?.set(true)
                                    runningJob?.cancel()
                                    runningJob = null
                                    return@Button
                                }
                                val cfgSnap = PdfZonesConfig(
                                    main = if (mainEnabled) mainCanonical else null,
                                    header = if (headerEnabled) headerCanonical else null,
                                    footer = if (footerEnabled) footerCanonical else null,
                                    mirrorEven = mirrorEven,
                                    pageRangeSpec = pageRangeText.trim(),
                                )
                                if (cfgSnap.activeZoneCount == 0) {
                                    errorText = "请至少启用一个识别区域"
                                    return@Button
                                }
                                val selCount = try {
                                    DocumentCropEngine.parsePageSelection(cfgSnap.pageRangeSpec, totalPages).size
                                } catch (e: IllegalArgumentException) {
                                    errorText = e.message ?: "页码范围无效"
                                    return@Button
                                }

                                errorText = ""
                                donePages = 0
                                totalSelected = selCount
                                val flag = AtomicBoolean(false)
                                cancelFlag = flag

                                runningJob = scope.launch {
                                    val res = OcrClient.recognizePdfZones(
                                        pdfSession = pdfSession,
                                        zones = cfgSnap,
                                        config = ocrConfig,
                                        onProgress = { done, total ->
                                            donePages = done
                                            totalSelected = total
                                        },
                                        isCancelled = { flag.get() },
                                    )
                                    runningJob = null
                                    if (flag.get() || res.code == "CANCELLED") return@launch
                                    if (res.ok) {
                                        onCompleted(res, cfgSnap)
                                    } else {
                                        errorText = res.error.ifBlank { "未识别到文字" }
                                    }
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isRunning) colors.danger else colors.accent,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("识别中 $donePages/$totalSelected")
                            } else {
                                Text("开始识图")
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            // PDF Page Preview + Interactive Draggable Zone Overlays
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                val stageW = constraints.maxWidth.toFloat()
                val stageH = constraints.maxHeight.toFloat()
                val bmp = pageBitmap

                if (bmp == null || pageW <= 0 || pageH <= 0) {
                    CircularProgressIndicator(color = colors.accent)
                } else {
                    val pageRect = remember(pageW, pageH, stageW, stageH) {
                        fitImageRectInStage(pageW, pageH, stageW, stageH)
                    }
                    val handleRadiusPx = with(density) { 26.dp.toPx() }

                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(pageRect) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    if (isRunning) return@awaitEachGesture

                                    // Hit-test corners/edges of enabled zones: (zoneKey: 0=header, 1=footer, 2=main; edgeMask: 1=L, 2=T, 4=R, 8=B, 15=move)
                                    data class ZoneTarget(val id: Int, val rect: NormalizedRect)
                                    val activeZones = ArrayList<ZoneTarget>(3)
                                    if (latestHeaderOn) activeZones.add(ZoneTarget(0, latestDispHeader))
                                    if (latestFooterOn) activeZones.add(ZoneTarget(1, latestDispFooter))
                                    if (latestMainOn) activeZones.add(ZoneTarget(2, latestDispMain))

                                    var hitZone = -1
                                    var hitMask = 0
                                    var bestDist = handleRadiusPx

                                    for (zt in activeZones) {
                                        val r = zt.rect
                                        val leftPx = pageRect.left + (r.x * pageRect.width).toFloat()
                                        val topPx = pageRect.top + (r.y * pageRect.height).toFloat()
                                        val rightPx = pageRect.left + ((r.x + r.width) * pageRect.width).toFloat()
                                        val botPx = pageRect.top + ((r.y + r.height) * pageRect.height).toFloat()

                                        val corners = listOf(
                                            Offset(leftPx, topPx) to (1 or 2),
                                            Offset(rightPx, topPx) to (4 or 2),
                                            Offset(rightPx, botPx) to (4 or 8),
                                            Offset(leftPx, botPx) to (1 or 8),
                                            Offset((leftPx + rightPx) * 0.5f, topPx) to 2,
                                            Offset((leftPx + rightPx) * 0.5f, botPx) to 8,
                                            Offset(leftPx, (topPx + botPx) * 0.5f) to 1,
                                            Offset(rightPx, (topPx + botPx) * 0.5f) to 4,
                                        )
                                        for ((pt, mask) in corners) {
                                            val d = hypot(down.position.x - pt.x, down.position.y - pt.y)
                                            if (d < bestDist) {
                                                bestDist = d
                                                hitZone = zt.id
                                                hitMask = mask
                                            }
                                        }
                                    }

                                    if (hitZone == -1) {
                                        for (zt in activeZones) {
                                            val r = zt.rect
                                            val leftPx = pageRect.left + (r.x * pageRect.width).toFloat()
                                            val topPx = pageRect.top + (r.y * pageRect.height).toFloat()
                                            val rightPx = pageRect.left + ((r.x + r.width) * pageRect.width).toFloat()
                                            val botPx = pageRect.top + ((r.y + r.height) * pageRect.height).toFloat()
                                            if (down.position.x in leftPx..rightPx && down.position.y in topPx..botPx) {
                                                hitZone = zt.id
                                                hitMask = 15
                                                break
                                            }
                                        }
                                    }
                                    if (hitZone == -1) return@awaitEachGesture
                                    down.consume()
                                    var prevPos = down.position

                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) {
                                            ch.consume()
                                            break
                                        }
                                        val delta = ch.position - prevPos
                                        prevPos = ch.position
                                        ch.consume()

                                        val dx = (delta.x / pageRect.width.coerceAtLeast(1f)).toDouble()
                                        val dy = (delta.y / pageRect.height.coerceAtLeast(1f)).toDouble()

                                        val curDisp = when (hitZone) {
                                            0 -> latestDispHeader
                                            1 -> latestDispFooter
                                            else -> latestDispMain
                                        }
                                        val updatedDisp = if (hitMask == 15) {
                                            val nx = (curDisp.x + dx).coerceIn(0.0, (1.0 - curDisp.width).coerceAtLeast(0.0))
                                            val ny = (curDisp.y + dy).coerceIn(0.0, (1.0 - curDisp.height).coerceAtLeast(0.0))
                                            NormalizedRect(nx, ny, curDisp.width, curDisp.height).clamped()
                                        } else {
                                            var x1 = curDisp.x
                                            var y1 = curDisp.y
                                            var x2 = curDisp.x + curDisp.width
                                            var y2 = curDisp.y + curDisp.height
                                            if ((hitMask and 1) != 0) x1 = (x1 + dx).coerceIn(0.0, x2 - 0.06)
                                            if ((hitMask and 4) != 0) x2 = (x2 + dx).coerceIn(x1 + 0.06, 1.0)
                                            if ((hitMask and 2) != 0) y1 = (y1 + dy).coerceIn(0.0, y2 - 0.03)
                                            if ((hitMask and 8) != 0) y2 = (y2 + dy).coerceIn(y1 + 0.03, 1.0)
                                            NormalizedRect(x1, y1, x2 - x1, y2 - y1).clamped()
                                        }
                                        val canonical = updatedDisp.toCanonicalOddPage(latestPage, latestMirror, latestLandscape)
                                        when (hitZone) {
                                            0 -> headerCanonical = canonical
                                            1 -> footerCanonical = canonical
                                            else -> mainCanonical = canonical
                                        }
                                    }
                                }
                            },
                    ) {
                        drawImage(
                            image = bmp,
                            dstOffset = IntOffset(pageRect.left.roundToInt(), pageRect.top.roundToInt()),
                            dstSize = IntSize(pageRect.width.roundToInt().coerceAtLeast(1), pageRect.height.roundToInt().coerceAtLeast(1)),
                        )

                        fun drawZoneOverlay(rect: NormalizedRect, color: Color) {
                            val tl = Offset(
                                pageRect.left + (rect.x * pageRect.width).toFloat(),
                                pageRect.top + (rect.y * pageRect.height).toFloat(),
                            )
                            val sz = Size(
                                (rect.width * pageRect.width).toFloat(),
                                (rect.height * pageRect.height).toFloat(),
                            )
                            drawRect(color = color.copy(alpha = 0.16f), topLeft = tl, size = sz)
                            drawRect(color = color, topLeft = tl, size = sz, style = Stroke(width = 2.dp.toPx()))
                            val handles = listOf(
                                tl,
                                Offset(tl.x + sz.width, tl.y),
                                Offset(tl.x + sz.width, tl.y + sz.height),
                                Offset(tl.x, tl.y + sz.height),
                                Offset(tl.x + sz.width * 0.5f, tl.y),
                                Offset(tl.x + sz.width * 0.5f, tl.y + sz.height),
                                Offset(tl.x, tl.y + sz.height * 0.5f),
                                Offset(tl.x + sz.width, tl.y + sz.height * 0.5f),
                            )
                            for (h in handles) {
                                drawCircle(Color.White, radius = 5.5.dp.toPx(), center = h)
                                drawCircle(color, radius = 4.dp.toPx(), center = h)
                            }
                        }

                        if (mainEnabled) drawZoneOverlay(dispMain, ZONE_MAIN_COLOR)
                        if (headerEnabled) drawZoneOverlay(dispHeader, ZONE_HEADER_COLOR)
                        if (footerEnabled) drawZoneOverlay(dispFooter, ZONE_FOOTER_COLOR)
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoneToggleChip(
    label: String,
    zoneColor: Color,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = if (active) zoneColor.copy(alpha = 0.25f) else STAGE_SURFACE,
        border = BorderStroke(1.dp, if (active) zoneColor else STAGE_BORDER),
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (active) zoneColor else Color.White.copy(alpha = 0.35f)),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) Color.White else Color.White.copy(alpha = 0.65f),
            )
        }
    }
}
