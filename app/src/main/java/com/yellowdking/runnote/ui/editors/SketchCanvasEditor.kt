package com.yellowdking.runnote.ui.editors

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Circle
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val MAX_SKETCH_HISTORY = 40

@Serializable
private data class SketchShapeItem(
    val id: String = "",
    val type: String = "",
    val kind: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val w: Double = 0.0,
    val h: Double = 0.0,
    val x1: Double? = null,
    val y1: Double? = null,
    val x2: Double? = null,
    val y2: Double? = null,
    val color: String = "#4B8B78",
    val strokeWidth: Double = 3.0,
    val width: Double? = null,
    val fill: String = "",
    val text: String = "",
) {
    val resolvedType: String
        get() = type.ifBlank { kind }.ifBlank { "rect" }

    fun normalizedForSave(): SketchShapeItem {
        val t = resolvedType
        return copy(type = t, kind = t)
    }
}

private data class SketchSnapshot(
    val strokes: List<SketchStroke>,
    val shapes: List<SketchShapeItem>,
    val background: String,
)

@Composable
fun SketchCanvasEditor(
    note: Note,
    notebooks: List<Notebook>,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onSaveNote: (Note) -> Unit,
    onDeleteNote: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val lifecycleOwner = LocalLifecycleOwner.current
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasDirtyChanges by remember(note.id) { mutableStateOf(false) }

    var backgroundMode by remember(note.id) {
        val bg = note.content["background"]?.jsonPrimitive?.contentOrNull
        mutableStateOf(if (bg == "grid" || bg == "plain") bg else "dot")
    }

    val initialViewport = remember(note.id) {
        val vp = note.content["viewport"]?.let { runCatching { it.jsonObject }.getOrNull() }
        val vx = vp?.get("x")?.jsonPrimitive?.doubleOrNull?.toFloat() ?: 0f
        val vy = vp?.get("y")?.jsonPrimitive?.doubleOrNull?.toFloat() ?: 0f
        val vz = vp?.get("zoom")?.jsonPrimitive?.doubleOrNull?.toFloat()?.coerceIn(0.3f, 3f) ?: 1f
        Triple(vx, vy, vz)
    }
    var panOffset by remember(note.id) { mutableStateOf(Offset(initialViewport.first * density, initialViewport.second * density)) }
    var zoom by remember(note.id) { mutableFloatStateOf(initialViewport.third) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var hasAutoFitted by remember(note.id) { mutableStateOf(false) }

    val strokes = remember(note.id) {
        mutableStateListOf<SketchStroke>().apply {
            val arr = note.content["strokes"] as? JsonArray
            arr?.mapNotNull { runCatching { RunNoteJson.decodeFromJsonElement<SketchStroke>(it) }.getOrNull() }
                ?.let { addAll(it) }
        }
    }
    val shapes = remember(note.id) {
        mutableStateListOf<SketchShapeItem>().apply {
            val arr = note.content["shapes"] as? JsonArray
            arr?.mapNotNull { runCatching { RunNoteJson.decodeFromJsonElement<SketchShapeItem>(it) }.getOrNull() }
                ?.map { it.normalizedForSave() }
                ?.let { addAll(it) }
        }
    }

    val undoStack = remember(note.id) { mutableStateListOf<SketchSnapshot>() }
    val redoStack = remember(note.id) { mutableStateListOf<SketchSnapshot>() }

    var activeWorldPoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var activeShapeStart by remember { mutableStateOf<Offset?>(null) }
    var activeShapeEnd by remember { mutableStateOf<Offset?>(null) }

    // Tools: pen | highlighter | eraser | line | arrow | rect | circle | text | pan
    var activeTool by remember { mutableStateOf("pen") }
    var activeColorHex by remember { mutableStateOf(MorandiPalette[1].hex(colors.isDark)) }
    var activeWidth by remember { mutableStateOf(3.5) }

    var showClearConfirm by remember { mutableStateOf(false) }
    var pendingTextWorldPos by remember { mutableStateOf<Offset?>(null) }
    var editingTextShapeIdx by remember { mutableIntStateOf(-1) }
    var textInputDraft by remember { mutableStateOf("") }

    fun fitToCanvas() {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return
        val bounds = computeSketchBounds(strokes, shapes)
        if (bounds == null) {
            zoom = 1f
            panOffset = Offset.Zero
            return
        }
        val padDp = 28f
        val worldW = max(120f, bounds.width + padDp * 2f)
        val worldH = max(120f, bounds.height + padDp * 2f)
        val fitZoom = min(
            canvasSize.width.toFloat() / (worldW * density),
            canvasSize.height.toFloat() / (worldH * density),
        ).coerceIn(0.3f, 1.35f)
        val centerX = (bounds.left + bounds.right) / 2f
        val centerY = (bounds.top + bounds.bottom) / 2f
        zoom = fitZoom
        panOffset = Offset(
            canvasSize.width / 2f - centerX * density * fitZoom,
            canvasSize.height / 2f - centerY * density * fitZoom,
        )
    }

    // Automatically fit wide/off-screen sketches (e.g. synced from Windows desktop) when opened
    LaunchedEffect(canvasSize, hasAutoFitted) {
        if (!hasAutoFitted && canvasSize.width > 0 && canvasSize.height > 0) {
            hasAutoFitted = true
            val bounds = computeSketchBounds(strokes, shapes)
            if (bounds != null) {
                val scale = density * zoom
                val screenLeft = panOffset.x + bounds.left * scale
                val screenRight = panOffset.x + bounds.right * scale
                val screenTop = panOffset.y + bounds.top * scale
                val screenBottom = panOffset.y + bounds.bottom * scale
                val isOutOfView = screenRight > canvasSize.width * 1.05f ||
                    screenBottom > canvasSize.height * 1.05f ||
                    screenLeft < -canvasSize.width * 0.25f ||
                    screenTop < -canvasSize.height * 0.25f
                if (isOutOfView) {
                    fitToCanvas()
                }
            }
        }
    }

    fun pushUndoSnapshot() {
        undoStack.add(SketchSnapshot(strokes.toList(), shapes.toList(), backgroundMode))
        if (undoStack.size > MAX_SKETCH_HISTORY) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
    }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note {
        val viewportJson = buildJsonObject {
            put("x", (panOffset.x / density).roundToInt())
            put("y", (panOffset.y / density).roundToInt())
            put("zoom", ((zoom * 100f).roundToInt() / 100.0))
        }
        val strokesJson = buildJsonArray {
            strokes.forEach { stroke ->
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(stroke)))
            }
        }
        val shapesJson = buildJsonArray {
            shapes.forEach { shape ->
                val norm = shape.normalizedForSave()
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(norm)))
            }
        }
        val newContent = buildJsonObject {
            put("background", backgroundMode)
            put("viewport", viewportJson)
            put("strokes", strokesJson)
            put("shapes", shapesJson)
        }
        return base.copy(title = title, content = newContent)
    }

    fun commitSave(base: Note = currentMetaNote) {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        hasDirtyChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    // 600ms debounced auto-save
    LaunchedEffect(title, strokes.size, shapes.size, backgroundMode, hasDirtyChanges) {
        if (hasDirtyChanges) {
            saveStatus = "未保存"
            delay(600)
            commitSave()
        }
    }

    val latestDirty by rememberUpdatedState(hasDirtyChanges)
    val latestMeta by rememberUpdatedState(currentMetaNote)

    fun flushIfDirty() {
        if (latestDirty) {
            val updated = buildUpdatedNote(latestMeta)
            currentMetaNote = updated
            hasDirtyChanges = false
            onSaveNote(updated)
            saveStatus = "已保存"
        }
    }

    DisposableEffect(lifecycleOwner, note.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushIfDirty()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushIfDirty()
        }
    }

    BackHandler {
        flushIfDirty()
        onBack()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.add(SketchSnapshot(strokes.toList(), shapes.toList(), backgroundMode))
        val prev = undoStack.removeAt(undoStack.lastIndex)
        strokes.clear(); strokes.addAll(prev.strokes)
        shapes.clear(); shapes.addAll(prev.shapes)
        backgroundMode = prev.background
        hasDirtyChanges = true
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(SketchSnapshot(strokes.toList(), shapes.toList(), backgroundMode))
        val next = redoStack.removeAt(redoStack.lastIndex)
        strokes.clear(); strokes.addAll(next.strokes)
        shapes.clear(); shapes.addAll(next.shapes)
        backgroundMode = next.background
        hasDirtyChanges = true
    }

    Scaffold(
        containerColor = colors.bgApp,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            EditorTopBar(
                note = currentMetaNote,
                notebooks = notebooks,
                saveStatusText = saveStatus,
                onBack = {
                    flushIfDirty()
                    onBack()
                },
                onShare = {
                    flushIfDirty()
                    onShare()
                },
                onUpdateNoteMeta = { updatedMeta ->
                    commitSave(updatedMeta)
                },
                onDeleteNote = onDeleteNote,
                onFlushPending = { flushIfDirty() },
            )
        },
        bottomBar = {
            Surface(
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.imePadding(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MorandiColorRow(
                        selectedHex = activeColorHex,
                        onSelectHex = {
                            activeColorHex = it
                            if (activeTool == "eraser" || activeTool == "pan") activeTool = "pen"
                        },
                        swatchSize = 24.dp,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolPill(activeTool == "pen", "画笔", Icons.Rounded.Brush) { activeTool = "pen" }
                        ToolPill(activeTool == "highlighter", "荧光", Icons.Rounded.Draw) { activeTool = "highlighter" }
                        ToolPill(activeTool == "eraser", "橡皮", Icons.Rounded.AutoFixHigh) { activeTool = "eraser" }
                        ToolPill(activeTool == "line", "直线", Icons.Rounded.HorizontalRule) { activeTool = "line" }
                        ToolPill(activeTool == "arrow", "箭头", Icons.Rounded.NorthEast) { activeTool = "arrow" }
                        ToolPill(activeTool == "rect", "矩形", Icons.Rounded.CropSquare) { activeTool = "rect" }
                        ToolPill(activeTool == "circle", "圆", Icons.Rounded.Circle) { activeTool = "circle" }
                        ToolPill(activeTool == "text", "文字", Icons.Rounded.TextFields) { activeTool = "text" }
                        ToolPill(activeTool == "pan", "平移", Icons.Rounded.OpenWith) { activeTool = "pan" }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { undo() }, enabled = undoStack.isNotEmpty(), modifier = Modifier.size(34.dp)) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Undo,
                                    contentDescription = "撤销",
                                    tint = if (undoStack.isNotEmpty()) colors.textPrimary else colors.textMuted,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            IconButton(onClick = { redo() }, enabled = redoStack.isNotEmpty(), modifier = Modifier.size(34.dp)) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Redo,
                                    contentDescription = "重做",
                                    tint = if (redoStack.isNotEmpty()) colors.textPrimary else colors.textMuted,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    fitToCanvas()
                                    hasDirtyChanges = true
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.CenterFocusStrong,
                                    contentDescription = "适应画布",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            exportSketchAndShare(
                                                context = context,
                                                strokes = strokes.toList(),
                                                shapes = shapes.toList(),
                                                bgColor = colors.bgSurface.toArgb(),
                                                fallbackColor = colors.accent.toArgb(),
                                                textColor = colors.textPrimary.toArgb(),
                                            )
                                        }
                                        if (!ok) {
                                            snackbarHostState.showSnackbar("画板为空")
                                        }
                                    }
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.IosShare,
                                    contentDescription = "导出图片",
                                    tint = colors.accent,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    if (strokes.isNotEmpty() || shapes.isNotEmpty()) {
                                        showClearConfirm = true
                                    }
                                },
                                enabled = strokes.isNotEmpty() || shapes.isNotEmpty(),
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteSweep,
                                    contentDescription = "清空",
                                    tint = if (strokes.isNotEmpty() || shapes.isNotEmpty()) colors.danger else colors.textMuted,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(2.5 to "细", 5.0 to "中", 10.0 to "粗").forEach { (w, label) ->
                                val selected = activeWidth == w
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = if (selected) colors.accentSoft else Color.Transparent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable { activeWidth = w },
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) colors.accent else colors.textSecondary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            val bgLabel = when (backgroundMode) {
                                "grid" -> "网格"
                                "plain" -> "空白"
                                else -> "点阵"
                            }
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = colors.bgInset,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                                    .clickable {
                                        pushUndoSnapshot()
                                        backgroundMode = when (backgroundMode) {
                                            "dot" -> "grid"
                                            "grid" -> "plain"
                                            else -> "dot"
                                        }
                                        hasDirtyChanges = true
                                    },
                            ) {
                                Text(
                                    text = bgLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        hasDirtyChanges = true
                    },
                    textStyle = MaterialTheme.typography.titleLarge.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text("画板标题", style = MaterialTheme.typography.titleLarge, color = colors.textMuted)
                        }
                        inner()
                    },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${(zoom * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                        .clickable {
                            fitToCanvas()
                            hasDirtyChanges = true
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 10.dp),
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.border),
            ) {
                val dotColor = colors.textMuted.copy(alpha = 0.28f)
                val gridColor = colors.borderSubtle.copy(alpha = 0.7f)
                val latestTool by rememberUpdatedState(activeTool)
                val latestColor by rememberUpdatedState(activeColorHex)
                val latestWidth by rememberUpdatedState(activeWidth)

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(density) {
                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                val tool = latestTool
                                var isMultiTouch = false
                                var eraseSnapshotTaken = false
                                val startScreenPos = firstDown.position
                                var maxDragDistPx = 0f

                                fun toWorld(screen: Offset): Offset =
                                    (screen - panOffset) / (density * zoom)

                                val startWorldPos = toWorld(startScreenPos)
                                if (tool == "pen" || tool == "highlighter") {
                                    activeWorldPoints = listOf(startWorldPos)
                                } else if (tool == "rect" || tool == "circle" || tool == "line" || tool == "arrow") {
                                    activeShapeStart = startWorldPos
                                    activeShapeEnd = startWorldPos
                                }

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break

                                    if (pressed.size >= 2) {
                                        if (!isMultiTouch) {
                                            isMultiTouch = true
                                            activeWorldPoints = emptyList()
                                            activeShapeStart = null
                                            activeShapeEnd = null
                                        }
                                    }

                                    // Smoothly handle 2-finger zoom/pan AND 1-finger continuation after lifting a finger!
                                    if (pressed.size >= 2 || tool == "pan" || isMultiTouch) {
                                        val zoomChange = if (pressed.size >= 2) event.calculateZoom() else 1f
                                        val panChange = event.calculatePan()
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        val prevZoom = zoom
                                        val nextZoom = (prevZoom * zoomChange).coerceIn(0.3f, 3.0f)
                                        if (pressed.size >= 2 && centroid != Offset.Unspecified && zoomChange != 1f) {
                                            val scaleFactor = nextZoom / prevZoom
                                            panOffset = centroid - (centroid - panOffset) * scaleFactor + panChange
                                        } else {
                                            panOffset += panChange
                                        }
                                        zoom = nextZoom
                                        hasDirtyChanges = true
                                        event.changes.forEach { it.consume() }
                                    } else {
                                        val ch = pressed.first()
                                        maxDragDistPx = max(
                                            maxDragDistPx,
                                            hypot((ch.position.x - startScreenPos.x).toDouble(), (ch.position.y - startScreenPos.y).toDouble()).toFloat(),
                                        )
                                        ch.consume()
                                        val worldPt = toWorld(ch.position)
                                        when (tool) {
                                            "pen", "highlighter" -> {
                                                activeWorldPoints = activeWorldPoints + worldPt
                                            }
                                            "rect", "circle", "line", "arrow" -> {
                                                activeShapeEnd = worldPt
                                            }
                                            "eraser" -> {
                                                val tol = 16f / zoom
                                                val hitStrokeIdx = strokes.indexOfLast { st ->
                                                    hitTestStroke(st, worldPt, tol)
                                                }
                                                val hitShapeIdx = if (hitStrokeIdx < 0) {
                                                    shapes.indexOfLast { sh -> hitTestShape(sh, worldPt, tol) }
                                                } else -1
                                                if (hitStrokeIdx >= 0 || hitShapeIdx >= 0) {
                                                    if (!eraseSnapshotTaken) {
                                                        pushUndoSnapshot()
                                                        eraseSnapshotTaken = true
                                                    }
                                                    if (hitStrokeIdx >= 0) strokes.removeAt(hitStrokeIdx)
                                                    if (hitShapeIdx >= 0) shapes.removeAt(hitShapeIdx)
                                                    hasDirtyChanges = true
                                                }
                                            }
                                        }
                                    }
                                }

                                if (!isMultiTouch) {
                                    if (tool == "text" && maxDragDistPx < 24f * density) {
                                        val hitIdx = shapes.indexOfLast { sh ->
                                            sh.resolvedType == "text" && hitTestShape(sh, startWorldPos, 20f / zoom)
                                        }
                                        if (hitIdx >= 0) {
                                            editingTextShapeIdx = hitIdx
                                            textInputDraft = shapes[hitIdx].text
                                            pendingTextWorldPos = Offset(shapes[hitIdx].x.toFloat(), shapes[hitIdx].y.toFloat())
                                        } else {
                                            editingTextShapeIdx = -1
                                            textInputDraft = ""
                                            pendingTextWorldPos = startWorldPos
                                        }
                                    } else if ((tool == "pen" || tool == "highlighter") && activeWorldPoints.isNotEmpty()) {
                                        pushUndoSnapshot()
                                        val isHighlighter = tool == "highlighter"
                                        strokes.add(
                                            SketchStroke(
                                                id = "st_${UUID.randomUUID().toString().take(8)}",
                                                tool = tool,
                                                color = latestColor,
                                                width = if (isHighlighter) latestWidth * 2.5 else latestWidth,
                                                opacity = if (isHighlighter) 0.35 else 1.0,
                                                points = activeWorldPoints.map { listOf(it.x.toDouble(), it.y.toDouble()) },
                                            )
                                        )
                                        hasDirtyChanges = true
                                    } else if ((tool == "rect" || tool == "circle" || tool == "line" || tool == "arrow") &&
                                        activeShapeStart != null && activeShapeEnd != null
                                    ) {
                                        val s = activeShapeStart!!
                                        val e = activeShapeEnd!!
                                        if (hypot((e.x - s.x).toDouble(), (e.y - s.y).toDouble()) > 6.0) {
                                            pushUndoSnapshot()
                                            val shape = if (tool == "line" || tool == "arrow") {
                                                SketchShapeItem(
                                                    id = "sh_${UUID.randomUUID().toString().take(8)}",
                                                    type = tool,
                                                    kind = tool,
                                                    x = s.x.toDouble(),
                                                    y = s.y.toDouble(),
                                                    w = (e.x - s.x).toDouble(),
                                                    h = (e.y - s.y).toDouble(),
                                                    x1 = s.x.toDouble(),
                                                    y1 = s.y.toDouble(),
                                                    x2 = e.x.toDouble(),
                                                    y2 = e.y.toDouble(),
                                                    color = latestColor,
                                                    strokeWidth = latestWidth,
                                                )
                                            } else {
                                                SketchShapeItem(
                                                    id = "sh_${UUID.randomUUID().toString().take(8)}",
                                                    type = tool,
                                                    kind = tool,
                                                    x = min(s.x, e.x).toDouble(),
                                                    y = min(s.y, e.y).toDouble(),
                                                    w = abs(e.x - s.x).toDouble(),
                                                    h = abs(e.y - s.y).toDouble(),
                                                    color = latestColor,
                                                    strokeWidth = latestWidth,
                                                )
                                            }
                                            shapes.add(shape)
                                            hasDirtyChanges = true
                                        }
                                    }
                                }
                                activeWorldPoints = emptyList()
                                activeShapeStart = null
                                activeShapeEnd = null
                            }
                        },
                ) {
                    val scale = density * zoom
                    fun toScreen(world: Offset) = panOffset + world * scale

                    // Background pattern
                    if (backgroundMode != "plain") {
                        val stepPx = 28f * scale
                        if (stepPx >= 10f) {
                            val startX = ((panOffset.x % stepPx) + stepPx) % stepPx
                            val startY = ((panOffset.y % stepPx) + stepPx) % stepPx
                            if (backgroundMode == "dot") {
                                var x = startX
                                while (x < size.width) {
                                    var y = startY
                                    while (y < size.height) {
                                        drawCircle(dotColor, radius = 1.4.dp.toPx(), center = Offset(x, y))
                                        y += stepPx
                                    }
                                    x += stepPx
                                }
                            } else {
                                var x = startX
                                while (x < size.width) {
                                    drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                                    x += stepPx
                                }
                                var y = startY
                                while (y < size.height) {
                                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                                    y += stepPx
                                }
                            }
                        }
                    }

                    // Committed shapes
                    shapes.forEach { shape ->
                        drawSketchShape(shape, ::toScreen, zoom, scale, colors.accent, colors.textPrimary, textMeasurer)
                    }

                    // Committed strokes (skip legacy white eraser strokes cleanly)
                    strokes.forEach { stroke ->
                        if (stroke.tool != "eraser") {
                            val pts = stroke.points.mapNotNull {
                                if (it.size >= 2) toScreen(Offset(it[0].toFloat(), it[1].toFloat())) else null
                            }
                            if (pts.isNotEmpty()) {
                                val drawColor = parseHexColor(stroke.color, colors.accent)
                                    .copy(alpha = stroke.opacity.toFloat().coerceIn(0.1f, 1f))
                                drawStrokePath(pts, drawColor, stroke.width.toFloat() * scale)
                            }
                        }
                    }

                    // Active preview stroke
                    if (activeWorldPoints.isNotEmpty()) {
                        val drawColor = parseHexColor(activeColorHex, colors.accent)
                            .copy(alpha = if (activeTool == "highlighter") 0.35f else 1f)
                        val w = if (activeTool == "highlighter") activeWidth.toFloat() * 2.5f else activeWidth.toFloat()
                        drawStrokePath(activeWorldPoints.map(::toScreen), drawColor, w * scale)
                    }

                    // Active preview shape
                    if (activeShapeStart != null && activeShapeEnd != null) {
                        val s = activeShapeStart!!
                        val e = activeShapeEnd!!
                        val preview = if (activeTool == "line" || activeTool == "arrow") {
                            SketchShapeItem(
                                type = activeTool,
                                kind = activeTool,
                                x1 = s.x.toDouble(),
                                y1 = s.y.toDouble(),
                                x2 = e.x.toDouble(),
                                y2 = e.y.toDouble(),
                                color = activeColorHex,
                                strokeWidth = activeWidth,
                            )
                        } else {
                            SketchShapeItem(
                                type = activeTool,
                                kind = activeTool,
                                x = min(s.x, e.x).toDouble(),
                                y = min(s.y, e.y).toDouble(),
                                w = abs(e.x - s.x).toDouble(),
                                h = abs(e.y - s.y).toDouble(),
                                color = activeColorHex,
                                strokeWidth = activeWidth,
                            )
                        }
                        drawSketchShape(preview, ::toScreen, zoom, scale, colors.accent, colors.textPrimary, textMeasurer)
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = colors.bgSurface,
            title = { Text("清空画板？", color = colors.textPrimary) },
            text = { Text("可通过撤销恢复", color = colors.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        pushUndoSnapshot()
                        strokes.clear()
                        shapes.clear()
                        hasDirtyChanges = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = Color.White),
                ) {
                    Text("清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }

    pendingTextWorldPos?.let { targetPos ->
        AlertDialog(
            onDismissRequest = {
                pendingTextWorldPos = null
                editingTextShapeIdx = -1
            },
            containerColor = colors.bgSurface,
            title = {
                Text(
                    text = if (editingTextShapeIdx >= 0) "编辑文字" else "添加文字",
                    color = colors.textPrimary,
                )
            },
            text = {
                OutlinedTextField(
                    value = textInputDraft,
                    onValueChange = { textInputDraft = it },
                    placeholder = { Text("输入标注内容") },
                    maxLines = 4,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = textInputDraft.trim()
                        val editIdx = editingTextShapeIdx
                        pendingTextWorldPos = null
                        editingTextShapeIdx = -1
                        if (clean.isEmpty()) {
                            if (editIdx in shapes.indices) {
                                pushUndoSnapshot()
                                shapes.removeAt(editIdx)
                                hasDirtyChanges = true
                            }
                            return@Button
                        }
                        pushUndoSnapshot()
                        val estW = max(60.0, clean.length * 15.0)
                        val estH = max(24.0, clean.lines().size * 22.0)
                        if (editIdx in shapes.indices) {
                            shapes[editIdx] = shapes[editIdx].copy(
                                type = "text",
                                kind = "text",
                                text = clean,
                                color = activeColorHex,
                                w = estW,
                                h = estH,
                            )
                        } else {
                            shapes.add(
                                SketchShapeItem(
                                    id = "sh_${UUID.randomUUID().toString().take(8)}",
                                    type = "text",
                                    kind = "text",
                                    x = targetPos.x.toDouble(),
                                    y = targetPos.y.toDouble(),
                                    w = estW,
                                    h = estH,
                                    color = activeColorHex,
                                    text = clean,
                                )
                            )
                        }
                        hasDirtyChanges = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingTextWorldPos = null
                        editingTextShapeIdx = -1
                    },
                ) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

private fun computeSketchBounds(
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
): Rect? {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY

    strokes.filter { it.tool != "eraser" }.forEach { st ->
        st.points.forEach { p ->
            if (p.size >= 2) {
                val x = p[0].toFloat()
                val y = p[1].toFloat()
                minX = min(minX, x); minY = min(minY, y)
                maxX = max(maxX, x); maxY = max(maxY, y)
            }
        }
    }
    shapes.forEach { sh ->
        val x1 = (sh.x1 ?: sh.x).toFloat()
        val y1 = (sh.y1 ?: sh.y).toFloat()
        val x2 = (sh.x2 ?: (sh.x + max(24.0, sh.w))).toFloat()
        val y2 = (sh.y2 ?: (sh.y + max(20.0, sh.h))).toFloat()
        minX = min(minX, min(x1, x2)); minY = min(minY, min(y1, y2))
        maxX = max(maxX, max(x1, x2)); maxY = max(maxY, max(y1, y2))
    }

    if (!minX.isFinite() || !minY.isFinite()) return null
    return Rect(minX, minY, max(minX + 1f, maxX), max(minY + 1f, maxY))
}

private fun DrawScope.drawSketchShape(
    shape: SketchShapeItem,
    toScreen: (Offset) -> Offset,
    zoom: Float,
    scale: Float,
    fallbackColor: Color,
    textColor: Color,
    textMeasurer: TextMeasurer,
) {
    val color = parseHexColor(shape.color, fallbackColor)
    val sw = ((shape.width ?: shape.strokeWidth).toFloat() * scale).coerceAtLeast(1.2f)
    when (shape.resolvedType) {
        "rect" -> {
            val tl = toScreen(Offset(shape.x.toFloat(), shape.y.toFloat()))
            val sz = Size(shape.w.toFloat() * scale, shape.h.toFloat() * scale)
            drawRect(color = color, topLeft = tl, size = sz, style = Stroke(width = sw))
        }
        "circle", "ellipse" -> {
            val tl = toScreen(Offset(shape.x.toFloat(), shape.y.toFloat()))
            val sz = Size(shape.w.toFloat() * scale, shape.h.toFloat() * scale)
            drawOval(color = color, topLeft = tl, size = sz, style = Stroke(width = sw))
        }
        "line", "arrow" -> {
            val p1 = toScreen(Offset((shape.x1 ?: shape.x).toFloat(), (shape.y1 ?: shape.y).toFloat()))
            val p2 = toScreen(Offset((shape.x2 ?: (shape.x + shape.w)).toFloat(), (shape.y2 ?: (shape.y + shape.h)).toFloat()))
            drawLine(color = color, start = p1, end = p2, strokeWidth = sw, cap = StrokeCap.Round)
            if (shape.resolvedType == "arrow") {
                val angle = atan2((p2.y - p1.y).toDouble(), (p2.x - p1.x).toDouble())
                val headLen = (12f * scale).coerceIn(10f, 36f)
                val a1 = angle - Math.PI / 6.0
                val a2 = angle + Math.PI / 6.0
                drawLine(
                    color = color,
                    start = p2,
                    end = Offset((p2.x - headLen * cos(a1)).toFloat(), (p2.y - headLen * sin(a1)).toFloat()),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = color,
                    start = p2,
                    end = Offset((p2.x - headLen * cos(a2)).toFloat(), (p2.y - headLen * sin(a2)).toFloat()),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
        }
        "text" -> if (shape.text.isNotBlank()) {
            val tl = toScreen(Offset(shape.x.toFloat(), shape.y.toFloat()))
            val layout = textMeasurer.measure(
                text = shape.text,
                style = TextStyle(
                    color = color.takeIf { shape.color.isNotBlank() } ?: textColor,
                    fontSize = (15f * zoom).coerceIn(8f, 48f).sp,
                ),
            )
            drawText(layout, topLeft = tl)
        }
    }
}

private fun DrawScope.drawStrokePath(
    pts: List<Offset>,
    color: Color,
    strokeWidth: Float,
) {
    if (pts.size == 1) {
        drawCircle(color = color, radius = strokeWidth / 2f, center = pts[0])
        return
    }
    val path = Path().apply {
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            quadraticTo(prev.x, prev.y, (prev.x + cur.x) / 2f, (prev.y + cur.y) / 2f)
        }
        lineTo(pts.last().x, pts.last().y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

private fun hitTestStroke(stroke: SketchStroke, pt: Offset, tol: Float): Boolean {
    val pts = stroke.points.mapNotNull {
        if (it.size >= 2) Offset(it[0].toFloat(), it[1].toFloat()) else null
    }
    if (pts.isEmpty()) return false
    val r = tol + stroke.width.toFloat() / 2f
    if (pts.size == 1) {
        return hypot((pt.x - pts[0].x).toDouble(), (pt.y - pts[0].y).toDouble()) <= r
    }
    for (i in 1 until pts.size) {
        if (distToSegment(pt, pts[i - 1], pts[i]) <= r) return true
    }
    return false
}

private fun hitTestShape(shape: SketchShapeItem, pt: Offset, tol: Float): Boolean {
    return when (shape.resolvedType) {
        "line", "arrow" -> {
            val a = Offset((shape.x1 ?: shape.x).toFloat(), (shape.y1 ?: shape.y).toFloat())
            val b = Offset((shape.x2 ?: (shape.x + shape.w)).toFloat(), (shape.y2 ?: (shape.y + shape.h)).toFloat())
            distToSegment(pt, a, b) <= tol + 4f
        }
        "text" -> {
            val effW = max(60.0, if (shape.w > 0) shape.w else shape.text.length * 15.0).toFloat()
            val effH = max(24.0, if (shape.h > 0) shape.h else 24.0).toFloat()
            pt.x in (shape.x.toFloat() - tol)..(shape.x.toFloat() + effW + tol) &&
                pt.y in (shape.y.toFloat() - tol)..(shape.y.toFloat() + effH + tol)
        }
        else -> {
            val left = shape.x.toFloat() - tol
            val top = shape.y.toFloat() - tol
            val right = (shape.x + shape.w).toFloat() + tol
            val bottom = (shape.y + shape.h).toFloat() + tol
            pt.x in left..right && pt.y in top..bottom
        }
    }
}

private fun distToSegment(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 1e-4f) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble()).toFloat()
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * dx
    val projY = a.y + t * dy
    return hypot((p.x - projX).toDouble(), (p.y - projY).toDouble()).toFloat()
}

private fun exportSketchAndShare(
    context: android.content.Context,
    strokes: List<SketchStroke>,
    shapes: List<SketchShapeItem>,
    bgColor: Int,
    fallbackColor: Int,
    textColor: Int,
): Boolean {
    val bounds = computeSketchBounds(strokes, shapes) ?: return false
    val minX = bounds.left
    val minY = bounds.top
    val maxX = bounds.right
    val maxY = bounds.bottom

    val pad = 40f
    val worldW = max(200f, maxX - minX + pad * 2f)
    val worldH = max(200f, maxY - minY + pad * 2f)
    val scale = 2f
    val bmpW = (worldW * scale).roundToInt().coerceAtMost(2400)
    val bmpH = (worldH * scale).roundToInt().coerceAtMost(2400)
    val effScale = min(bmpW / worldW, bmpH / worldH)

    val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(bgColor)

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun sx(wx: Float) = (wx - minX + pad) * effScale
    fun sy(wy: Float) = (wy - minY + pad) * effScale

    shapes.forEach { sh ->
        val c = parseHexColor(sh.color, Color(fallbackColor)).toArgb()
        paint.color = c
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = ((sh.width ?: sh.strokeWidth).toFloat() * effScale).coerceAtLeast(2f)
        when (sh.resolvedType) {
            "rect" -> canvas.drawRect(sx(sh.x.toFloat()), sy(sh.y.toFloat()), sx((sh.x + sh.w).toFloat()), sy((sh.y + sh.h).toFloat()), paint)
            "circle", "ellipse" -> canvas.drawOval(sx(sh.x.toFloat()), sy(sh.y.toFloat()), sx((sh.x + sh.w).toFloat()), sy((sh.y + sh.h).toFloat()), paint)
            "line", "arrow" -> {
                val x1 = sx((sh.x1 ?: sh.x).toFloat())
                val y1 = sy((sh.y1 ?: sh.y).toFloat())
                val x2 = sx((sh.x2 ?: (sh.x + sh.w)).toFloat())
                val y2 = sy((sh.y2 ?: (sh.y + sh.h)).toFloat())
                canvas.drawLine(x1, y1, x2, y2, paint)
                if (sh.resolvedType == "arrow") {
                    val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                    val headLen = (12f * effScale).coerceIn(10f, 40f)
                    val a1 = angle - Math.PI / 6.0
                    val a2 = angle + Math.PI / 6.0
                    canvas.drawLine(
                        x2,
                        y2,
                        (x2 - headLen * cos(a1)).toFloat(),
                        (y2 - headLen * sin(a1)).toFloat(),
                        paint,
                    )
                    canvas.drawLine(
                        x2,
                        y2,
                        (x2 - headLen * cos(a2)).toFloat(),
                        (y2 - headLen * sin(a2)).toFloat(),
                        paint,
                    )
                }
            }
            "text" -> if (sh.text.isNotBlank()) {
                paint.style = Paint.Style.FILL
                paint.color = if (sh.color.isNotBlank()) c else textColor
                paint.textSize = 15f * effScale
                val baseY = sy(sh.y.toFloat()) - paint.fontMetrics.ascent
                sh.text.lines().forEachIndexed { lineIdx, lineStr ->
                    canvas.drawText(lineStr, sx(sh.x.toFloat()), baseY + lineIdx * (19f * effScale), paint)
                }
            }
        }
    }

    strokes.filter { it.tool != "eraser" }.forEach { st ->
        val pts = st.points.mapNotNull {
            if (it.size >= 2) Offset(sx(it[0].toFloat()), sy(it[1].toFloat())) else null
        }
        if (pts.isEmpty()) return@forEach
        val baseColor = parseHexColor(st.color, Color(fallbackColor))
            .copy(alpha = st.opacity.toFloat().coerceIn(0.1f, 1f))
            .toArgb()
        paint.color = baseColor
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (st.width.toFloat() * effScale).coerceAtLeast(2f)
        if (pts.size == 1) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(pts[0].x, pts[0].y, paint.strokeWidth / 2f, paint)
        } else {
            val p = android.graphics.Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) {
                    val prev = pts[i - 1]
                    val cur = pts[i]
                    quadTo(prev.x, prev.y, (prev.x + cur.x) / 2f, (prev.y + cur.y) / 2f)
                }
                lineTo(pts.last().x, pts.last().y)
            }
            canvas.drawPath(p, paint)
        }
    }

    return runCatching {
        val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
        val file = File(dir, "sketch_${System.currentTimeMillis()}.png")
        file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享涂鸦"))
        true
    }.getOrDefault(false)
}

@Composable
private fun ToolPill(
    selected: Boolean,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = if (selected) colors.accentSoft else colors.bgInset,
        border = BorderStroke(1.dp, if (selected) colors.accent.copy(alpha = 0.4f) else colors.borderSubtle),
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) colors.accent else colors.textSecondary,
            )
        }
    }
}
