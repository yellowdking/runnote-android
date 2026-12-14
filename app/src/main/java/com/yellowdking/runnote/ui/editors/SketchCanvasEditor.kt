package com.yellowdking.runnote.ui.editors

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Circle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FlipToFront
import androidx.compose.material.icons.rounded.FormatColorFill
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.NearMe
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
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.core.sketch.SketchSmartEngine
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.theme.LocalNotifyUserActivity
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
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
    ocrConfig: OcrConfig = OcrConfig(),
    voiceConfig: VoiceConfig = VoiceConfig(),
    vault: VaultManager? = null,
    onCreateTextNote: ((String, String) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current.density
    val lifecycleOwner = LocalLifecycleOwner.current
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasDirtyChanges by remember(note.id) { mutableStateOf(false) }
    var hasViewportChanges by remember(note.id) { mutableStateOf(false) }
    var contentTick by remember(note.id) { mutableIntStateOf(0) }
    var viewportTick by remember(note.id) { mutableIntStateOf(0) }

    var backgroundMode by remember(note.id) {
        val bg = note.content["background"]?.jsonPrimitive?.contentOrNull
        mutableStateOf(
            when (bg) {
                "grid" -> "grid"
                "plain", "blank" -> "plain"
                else -> "dot"
            }
        )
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
                ?.map { if (it.id.isBlank()) it.copy(id = "st_${UUID.randomUUID().toString().take(8)}") else it }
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

    val activeWorldPoints = remember { ArrayList<Offset>(128) }
    var activePointTick by remember { mutableIntStateOf(0) }
    var activeShapeStart by remember { mutableStateOf<Offset?>(null) }
    var activeShapeEnd by remember { mutableStateOf<Offset?>(null) }

    // Tools: select | pen | highlighter | eraser | line | arrow | rect | circle | text | pan
    var activeTool by remember { mutableStateOf("pen") }
    var activeColorHex by remember { mutableStateOf(MorandiPalette[1].hex) }
    var activeWidth by remember { mutableStateOf(3.5) }

    var selectedItems by remember(note.id) { mutableStateOf<Set<SketchSelection>>(emptySet()) }
    var isDraggingSelection by remember { mutableStateOf(false) }
    var dragMoveDelta by remember { mutableStateOf(Offset.Zero) }
    var dragPreviewShape by remember { mutableStateOf<SketchShapeItem?>(null) }
    var marqueeStartWorld by remember { mutableStateOf<Offset?>(null) }
    var marqueeEndWorld by remember { mutableStateOf<Offset?>(null) }
    var lastTapUpTimeMs by remember { mutableStateOf(0L) }
    var lastTapElementId by remember { mutableStateOf<String?>(null) }
    val toolRowScrollState = rememberScrollState()

    var showClearConfirm by remember { mutableStateOf(false) }
    var pendingTextWorldPos by remember { mutableStateOf<Offset?>(null) }
    var editingTextShapeIdx by remember { mutableIntStateOf(-1) }
    var textInputDraft by remember { mutableStateOf("") }
    var ocrBusy by remember(note.id) { mutableStateOf(false) }
    var ocrSession by remember { mutableStateOf<OcrSheetSession?>(null) }

    fun singleSelected(): SketchSelection? = if (selectedItems.size == 1) selectedItems.first() else null

    fun selectTool(nextTool: String) {
        activeTool = nextTool
        if (nextTool != "select") {
            selectedItems = emptySet()
            dragMoveDelta = Offset.Zero
            dragPreviewShape = null
            marqueeStartWorld = null
            marqueeEndWorld = null
            isDraggingSelection = false
        }
    }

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

    fun buildUpdatedNoteFromSnapshot(
        titleSnap: String,
        strokesSnap: List<SketchStroke>,
        shapesSnap: List<SketchShapeItem>,
        bgSnap: String,
        panSnap: Offset,
        zoomSnap: Float,
        base: Note,
    ): Note {
        val viewportJson = buildJsonObject {
            put("x", (panSnap.x / density).roundToInt())
            put("y", (panSnap.y / density).roundToInt())
            put("zoom", ((zoomSnap * 100f).roundToInt() / 100.0))
        }
        val strokesJson = buildJsonArray {
            strokesSnap.forEach { stroke ->
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(stroke)))
            }
        }
        val shapesJson = buildJsonArray {
            shapesSnap.forEach { shape ->
                val norm = shape.normalizedForSave()
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(norm)))
            }
        }
        val newContent = buildJsonObject {
            put("background", bgSnap)
            put("viewport", viewportJson)
            put("strokes", strokesJson)
            put("shapes", shapesJson)
        }
        return base.copy(title = titleSnap, content = newContent)
    }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note = buildUpdatedNoteFromSnapshot(
        titleSnap = title,
        strokesSnap = strokes.toList(),
        shapesSnap = shapes.toList(),
        bgSnap = backgroundMode,
        panSnap = panOffset,
        zoomSnap = zoom,
        base = base,
    )

    fun commitSave(base: Note = currentMetaNote) {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        hasDirtyChanges = false
        hasViewportChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    // 600ms debounced auto-save (offloaded to Default dispatcher to avoid main-thread JSON serialization jank)
    val host = LocalEditorChromeHost.current
    val notifyUserActivity = LocalNotifyUserActivity.current
    LaunchedEffect(title, strokes.size, shapes.size, contentTick, backgroundMode, hasDirtyChanges, hasViewportChanges, viewportTick) {
        if (hasDirtyChanges || hasViewportChanges) {
            notifyUserActivity()
            if (hasDirtyChanges) {
                saveStatus = "未保存"
            }
            delay(if (hasDirtyChanges) 600L else 900L)
            val titleSnap = title
            val strokesSnap = strokes.toList()
            val shapesSnap = shapes.toList()
            val bgSnap = backgroundMode
            val panSnap = panOffset
            val zoomSnap = zoom
            val baseSnap = currentMetaNote
            val updated = withContext(Dispatchers.Default) {
                buildUpdatedNoteFromSnapshot(titleSnap, strokesSnap, shapesSnap, bgSnap, panSnap, zoomSnap, baseSnap)
            }
            currentMetaNote = updated
            hasDirtyChanges = false
            hasViewportChanges = false
            onSaveNote(updated)
            saveStatus = "已保存"
        }
    }

    val latestDirty by rememberUpdatedState(hasDirtyChanges)
    val latestViewportDirty by rememberUpdatedState(hasViewportChanges)
    val latestTitle by rememberUpdatedState(title)
    val latestMeta by rememberUpdatedState(currentMetaNote)

    fun flushIfDirty() {
        if (latestDirty || latestViewportDirty || latestTitle != latestMeta.title) {
            val updated = buildUpdatedNote(latestMeta)
            currentMetaNote = updated
            hasDirtyChanges = false
            hasViewportChanges = false
            onSaveNote(updated)
            saveStatus = "已保存"
        }
    }

    DisposableEffect(lifecycleOwner, note.id, host.flushRegistry) {
        val unregisterFlush = host.flushRegistry.registerFlush { flushIfDirty() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushIfDirty()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            unregisterFlush()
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
        selectedItems = emptySet()
        dragMoveDelta = Offset.Zero
        dragPreviewShape = null
        marqueeStartWorld = null
        marqueeEndWorld = null
        isDraggingSelection = false
        contentTick++
        hasDirtyChanges = true
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(SketchSnapshot(strokes.toList(), shapes.toList(), backgroundMode))
        val next = redoStack.removeAt(redoStack.lastIndex)
        strokes.clear(); strokes.addAll(next.strokes)
        shapes.clear(); shapes.addAll(next.shapes)
        backgroundMode = next.background
        selectedItems = emptySet()
        dragMoveDelta = Offset.Zero
        dragPreviewShape = null
        marqueeStartWorld = null
        marqueeEndWorld = null
        isDraggingSelection = false
        contentTick++
        hasDirtyChanges = true
    }

    fun currentSelectedColorHex(): String? {
        for (sel in selectedItems) {
            val c = when (sel.kind) {
                SketchElementKind.STROKE -> strokes.firstOrNull { it.id == sel.id }?.color
                SketchElementKind.SHAPE -> shapes.firstOrNull { it.id == sel.id }?.color
            }
            if (!c.isNullOrBlank()) return c
        }
        return null
    }

    fun applyColorToSelection(hex: String) {
        if (selectedItems.isEmpty()) return
        val selIds = selectedItems.map { it.id }.toSet()
        var changed = false
        for (i in strokes.indices) {
            if (strokes[i].id in selIds) {
                if (!changed) { pushUndoSnapshot(); changed = true }
                strokes[i] = strokes[i].copy(color = hex)
            }
        }
        for (i in shapes.indices) {
            if (shapes[i].id in selIds) {
                if (!changed) { pushUndoSnapshot(); changed = true }
                val sh = shapes[i]
                val nextFill = if (sh.fill.isNotBlank()) hex else sh.fill
                shapes[i] = sh.copy(color = hex, fill = nextFill)
            }
        }
        if (changed) {
            contentTick++
            hasDirtyChanges = true
        }
    }

    fun applyWidthToSelection(w: Double) {
        if (selectedItems.isEmpty()) return
        val selIds = selectedItems.map { it.id }.toSet()
        var changed = false
        for (i in strokes.indices) {
            if (strokes[i].id in selIds) {
                if (!changed) { pushUndoSnapshot(); changed = true }
                val st = strokes[i]
                strokes[i] = st.copy(width = if (st.tool == "highlighter") w * 2.5 else w)
            }
        }
        for (i in shapes.indices) {
            if (shapes[i].id in selIds && shapes[i].resolvedType != "text") {
                if (!changed) { pushUndoSnapshot(); changed = true }
                shapes[i] = shapes[i].copy(strokeWidth = w, width = w)
            }
        }
        if (changed) {
            contentTick++
            hasDirtyChanges = true
        }
    }

    fun toggleSelectionFill() {
        val sel = singleSelected() ?: return
        if (sel.kind != SketchElementKind.SHAPE) return
        val idx = shapes.indexOfFirst { it.id == sel.id }
        if (idx < 0) return
        val sh = shapes[idx]
        val t = sh.resolvedType
        if (t != "rect" && t != "circle" && t != "ellipse") return
        pushUndoSnapshot()
        shapes[idx] = sh.copy(fill = if (sh.fill.isNotBlank()) "" else sh.color.ifBlank { activeColorHex })
        contentTick++
        hasDirtyChanges = true
    }

    fun duplicateSelectedElement() {
        if (selectedItems.isEmpty()) return
        val nextSel = LinkedHashSet<SketchSelection>()
        val newStrokes = ArrayList<SketchStroke>()
        val newShapes = ArrayList<SketchShapeItem>()
        for (sel in selectedItems) {
            when (sel.kind) {
                SketchElementKind.STROKE -> strokes.firstOrNull { it.id == sel.id }?.let { st ->
                    val dup = duplicateStroke(st)
                    newStrokes.add(dup)
                    nextSel.add(SketchSelection(SketchElementKind.STROKE, dup.id))
                }
                SketchElementKind.SHAPE -> shapes.firstOrNull { it.id == sel.id }?.let { sh ->
                    val dup = duplicateShape(sh)
                    newShapes.add(dup)
                    nextSel.add(SketchSelection(SketchElementKind.SHAPE, dup.id))
                }
            }
        }
        if (nextSel.isEmpty()) return
        pushUndoSnapshot()
        strokes.addAll(newStrokes)
        shapes.addAll(newShapes)
        selectedItems = nextSel
        contentTick++
        hasDirtyChanges = true
    }

    fun bringSelectionToFront() {
        if (selectedItems.isEmpty()) return
        val selStrokeIds = selectedItems.filter { it.kind == SketchElementKind.STROKE }.map { it.id }.toSet()
        val selShapeIds = selectedItems.filter { it.kind == SketchElementKind.SHAPE }.map { it.id }.toSet()
        val keptStrokes = strokes.filter { it.id !in selStrokeIds }
        val frontStrokes = strokes.filter { it.id in selStrokeIds }
        val keptShapes = shapes.filter { it.id !in selShapeIds }
        val frontShapes = shapes.filter { it.id in selShapeIds }
        val changed =
            frontStrokes.withIndex().any { (i, st) -> strokes.getOrNull(keptStrokes.size + i)?.id != st.id } ||
                frontShapes.withIndex().any { (i, sh) -> shapes.getOrNull(keptShapes.size + i)?.id != sh.id }
        if (!changed) return
        pushUndoSnapshot()
        strokes.clear(); strokes.addAll(keptStrokes); strokes.addAll(frontStrokes)
        shapes.clear(); shapes.addAll(keptShapes); shapes.addAll(frontShapes)
        contentTick++
        hasDirtyChanges = true
    }

    fun deleteSelection() {
        if (selectedItems.isEmpty()) return
        val selStrokeIds = selectedItems.filter { it.kind == SketchElementKind.STROKE }.map { it.id }.toSet()
        val selShapeIds = selectedItems.filter { it.kind == SketchElementKind.SHAPE }.map { it.id }.toSet()
        pushUndoSnapshot()
        strokes.removeAll { it.id in selStrokeIds }
        shapes.removeAll { it.id in selShapeIds }
        selectedItems = emptySet()
        contentTick++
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
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .bottomEditorSafePadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MorandiColorRow(
                        selectedHex = if (activeTool == "select" && selectedItems.isNotEmpty()) {
                            currentSelectedColorHex() ?: activeColorHex
                        } else {
                            activeColorHex
                        },
                        onSelectHex = {
                            activeColorHex = it
                            if (activeTool == "select" && selectedItems.isNotEmpty()) {
                                applyColorToSelection(it)
                            } else if (activeTool == "eraser" || activeTool == "pan") {
                                selectTool("pen")
                            }
                        },
                        swatchSize = 24.dp,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .systemGestureExclusion()
                            .horizontalScroll(toolRowScrollState),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolPill(activeTool == "select", "选择", Icons.Rounded.NearMe) { selectTool("select") }
                        ToolPill(activeTool == "pen", "画笔", Icons.Rounded.Brush) { selectTool("pen") }
                        ToolPill(activeTool == "highlighter", "荧光", Icons.Rounded.Draw) { selectTool("highlighter") }
                        ToolPill(activeTool == "eraser", "橡皮", Icons.Rounded.AutoFixHigh) { selectTool("eraser") }
                        ToolPill(activeTool == "line", "直线", Icons.Rounded.HorizontalRule) { selectTool("line") }
                        ToolPill(activeTool == "arrow", "箭头", Icons.Rounded.NorthEast) { selectTool("arrow") }
                        ToolPill(activeTool == "rect", "矩形", Icons.Rounded.CropSquare) { selectTool("rect") }
                        ToolPill(activeTool == "circle", "圆", Icons.Rounded.Circle) { selectTool("circle") }
                        ToolPill(activeTool == "text", "文字", Icons.Rounded.TextFields) { selectTool("text") }
                        ToolPill(activeTool == "pan", "平移", Icons.Rounded.OpenWith) { selectTool("pan") }
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .width(1.dp)
                                .height(20.dp)
                                .background(colors.borderSubtle),
                        )
                        ToolPill(
                            selected = false,
                            label = "图形规整",
                            icon = Icons.Rounded.AutoFixHigh,
                        ) {
                            if (ocrBusy) return@ToolPill
                            if (strokes.none { it.tool != "eraser" }) {
                                scope.launch { snackbarHostState.showSnackbar("画布为空") }
                                return@ToolPill
                            }
                            val (snappedStrokes, snappedCount) = SketchSmartEngine.beautifyStrokeList(strokes.toList())
                            if (snappedCount > 0) {
                                pushUndoSnapshot()
                                strokes.clear()
                                strokes.addAll(snappedStrokes)
                                contentTick++
                                hasDirtyChanges = true
                                scope.launch { snackbarHostState.showSnackbar("已规整 $snappedCount 处图形") }
                            } else {
                                scope.launch { snackbarHostState.showSnackbar("未检测到可规整图形") }
                            }
                        }
                        ToolPill(
                            selected = ocrBusy,
                            label = if (ocrBusy) "识别中…" else "手写转文字",
                            icon = Icons.Rounded.DocumentScanner,
                        ) {
                            if (ocrBusy) return@ToolPill
                            if (strokes.none { it.tool != "eraser" } && shapes.isEmpty()) {
                                scope.launch { snackbarHostState.showSnackbar("画布为空") }
                                return@ToolPill
                            }
                            flushIfDirty()
                            val strokeSnap = strokes.toList()
                            val shapeSnap = shapes.toList()
                            val contentSnap = buildUpdatedNote().content
                            ocrBusy = true
                            scope.launch {
                                val resPair = withContext(Dispatchers.IO) {
                                    val pngBytes = rasterizeSketchForOcr(strokeSnap, shapeSnap)
                                    val hwText = runCatching {
                                        val hwRes = SketchSmartEngine.recognizeHandwriting(context, contentSnap, ocrConfig)
                                        if (hwRes.ok) hwRes.text else ""
                                    }.getOrDefault("")
                                    if (hwText.isNotBlank() && pngBytes != null && pngBytes.isNotEmpty()) {
                                        pngBytes to OcrRecognizeResult(ok = true, text = hwText)
                                    } else if (pngBytes == null || pngBytes.isEmpty()) {
                                        if (hwText.isNotBlank()) {
                                            ByteArray(0) to OcrRecognizeResult(ok = true, text = hwText)
                                        } else {
                                            null to OcrRecognizeResult(ok = false, error = "画布为空")
                                        }
                                    } else {
                                        pngBytes to runCatching {
                                            OcrClient.recognizeBytes(
                                                imageBytes = pngBytes,
                                                mime = "image/png",
                                                config = ocrConfig,
                                                format = "text",
                                                context = context,
                                            )
                                        }.getOrElse {
                                            OcrRecognizeResult(ok = false, error = it.message ?: "识别失败")
                                        }
                                    }
                                }
                                ocrBusy = false
                                val pngBytes = resPair.first
                                val res = resPair.second
                                if (pngBytes != null && res.ok && res.text.isNotBlank()) {
                                    val clean = res.text.trim()
                                    val payloads = if (pngBytes.isNotEmpty()) {
                                        listOf(OcrSourcePayload(bytes = pngBytes, mime = "image/png"))
                                    } else {
                                        emptyList()
                                    }
                                    ocrSession = OcrSheetSession(
                                        sessionId = System.currentTimeMillis(),
                                        payloads = payloads,
                                        initialFormat = "text",
                                        initialTextResult = clean,
                                        allLongImages = pngBytes.isNotEmpty() && OcrClient.isLongScreenshot(pngBytes),
                                    )
                                } else {
                                    snackbarHostState.showSnackbar(res.error.ifBlank { "未识别到文字" })
                                }
                            }
                        }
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
                                    hasViewportChanges = true
                                    viewportTick++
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
                                        .clickable {
                                            activeWidth = w
                                            if (activeTool == "select" && selectedItems.isNotEmpty()) {
                                                applyWidthToSelection(w)
                                            }
                                        },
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
                                        contentTick++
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
                            hasViewportChanges = true
                            viewportTick++
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 6.dp),
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.border),
            ) {
                val dotColor = colors.textMuted.copy(alpha = 0.28f)
                val gridColor = colors.borderSubtle.copy(alpha = 0.7f)

                Box(modifier = Modifier.fillMaxSize()) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(note.id, density) {
                                awaitEachGesture {
                                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                                    val tool = activeTool
                                    val drawColorHex = activeColorHex
                                    val drawWidth = activeWidth
                                    var isMultiTouch = false
                                    var eraseSnapshotTaken = false
                                    val startScreenPos = firstDown.position
                                    var maxDragDistPx = 0f

                                    var activeResizeOrigShape: SketchShapeItem? = null
                                    var activeResizeHandle: SketchHandle? = null
                                    var isGroupMoveEligible = false
                                    var activeSlopPx = 6f * density
                                    var didPassMoveSlop = false

                                    fun toWorld(screen: Offset): Offset =
                                        (screen - panOffset) / (density * zoom)

                                    val startWorldPos = toWorld(startScreenPos)
                                    if (tool == "select") {
                                        val single = singleSelected()
                                        val singleShape = single
                                            ?.takeIf { it.kind == SketchElementKind.SHAPE }
                                            ?.let { s -> shapes.firstOrNull { it.id == s.id } }
                                        val handleHit = singleShape?.let {
                                            hitTestHandle(it, startWorldPos, 24f / zoom.coerceAtLeast(0.1f))
                                        }
                                        if (handleHit != null && singleShape != null) {
                                            activeResizeOrigShape = singleShape
                                            activeResizeHandle = handleHit
                                            dragPreviewShape = singleShape
                                            isDraggingSelection = true
                                        } else {
                                            val curBounds = getSelectionWorldBounds(selectedItems, strokes, shapes)
                                            val boxPad = 14f / zoom.coerceAtLeast(0.1f)
                                            val insideCurSel = curBounds != null &&
                                                startWorldPos.x in (curBounds.left - boxPad)..(curBounds.right + boxPad) &&
                                                startWorldPos.y in (curBounds.top - boxPad)..(curBounds.bottom + boxPad)
                                            val topHit = if (!insideCurSel) {
                                                hitTestTopElement(strokes, shapes, startWorldPos, zoom)
                                            } else null
                                            if (insideCurSel) {
                                                isGroupMoveEligible = true
                                                activeSlopPx = 4f * density
                                            } else if (topHit != null) {
                                                val wasAlreadySelected = selectedItems.contains(topHit)
                                                if (!wasAlreadySelected) {
                                                    selectedItems = setOf(topHit)
                                                }
                                                isGroupMoveEligible = true
                                                activeSlopPx = if (wasAlreadySelected) 4f * density else 6f * density
                                            } else {
                                                selectedItems = emptySet()
                                                marqueeStartWorld = startWorldPos
                                                marqueeEndWorld = startWorldPos
                                                isDraggingSelection = true
                                            }
                                        }
                                    } else if (tool == "pen" || tool == "highlighter") {
                                        activeWorldPoints.clear()
                                        activeWorldPoints.add(startWorldPos)
                                        activePointTick++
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
                                                activeWorldPoints.clear()
                                                activePointTick++
                                                activeShapeStart = null
                                                activeShapeEnd = null
                                                activeResizeOrigShape = null
                                                activeResizeHandle = null
                                                isGroupMoveEligible = false
                                                didPassMoveSlop = false
                                                dragMoveDelta = Offset.Zero
                                                dragPreviewShape = null
                                                marqueeStartWorld = null
                                                marqueeEndWorld = null
                                                isDraggingSelection = false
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
                                            hasViewportChanges = true
                                            viewportTick++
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
                                                "select" -> {
                                                    if (activeResizeOrigShape != null && activeResizeHandle != null) {
                                                        dragPreviewShape = resizeShape(activeResizeOrigShape!!, activeResizeHandle!!, worldPt)
                                                    } else if (isGroupMoveEligible) {
                                                        if (!didPassMoveSlop && maxDragDistPx >= activeSlopPx) {
                                                            didPassMoveSlop = true
                                                            isDraggingSelection = true
                                                        }
                                                        if (didPassMoveSlop) {
                                                            dragMoveDelta = worldPt - startWorldPos
                                                        }
                                                    } else if (marqueeStartWorld != null) {
                                                        marqueeEndWorld = worldPt
                                                    }
                                                }
                                                "pen", "highlighter" -> {
                                                    activeWorldPoints.add(worldPt)
                                                    activePointTick++
                                                }
                                                "rect", "circle", "line", "arrow" -> {
                                                    activeShapeEnd = worldPt
                                                }
                                                "eraser" -> {
                                                    val tol = 20f / zoom.coerceAtLeast(0.1f)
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
                                                        if (hitStrokeIdx >= 0) {
                                                            val rm = strokes.removeAt(hitStrokeIdx)
                                                            selectedItems = selectedItems.filterNot {
                                                                it.kind == SketchElementKind.STROKE && it.id == rm.id
                                                            }.toSet()
                                                        }
                                                        if (hitShapeIdx >= 0) {
                                                            val rm = shapes.removeAt(hitShapeIdx)
                                                            selectedItems = selectedItems.filterNot {
                                                                it.kind == SketchElementKind.SHAPE && it.id == rm.id
                                                            }.toSet()
                                                        }
                                                        contentTick++
                                                        hasDirtyChanges = true
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (!isMultiTouch) {
                                        if (tool == "select") {
                                            if (activeResizeOrigShape != null && dragPreviewShape != null && maxDragDistPx >= 4f * density) {
                                                val committed = dragPreviewShape!!
                                                val idx = shapes.indexOfFirst { it.id == committed.id }
                                                if (idx >= 0) {
                                                    pushUndoSnapshot()
                                                    shapes[idx] = committed
                                                    contentTick++
                                                    hasDirtyChanges = true
                                                }
                                            } else if (didPassMoveSlop && dragMoveDelta != Offset.Zero) {
                                                val selStrokeIds = selectedItems.filter { it.kind == SketchElementKind.STROKE }.map { it.id }.toSet()
                                                val selShapeIds = selectedItems.filter { it.kind == SketchElementKind.SHAPE }.map { it.id }.toSet()
                                                if (selStrokeIds.isNotEmpty() || selShapeIds.isNotEmpty()) {
                                                    pushUndoSnapshot()
                                                    for (i in strokes.indices) {
                                                        if (strokes[i].id in selStrokeIds) {
                                                            strokes[i] = translateStroke(strokes[i], dragMoveDelta.x, dragMoveDelta.y)
                                                        }
                                                    }
                                                    for (i in shapes.indices) {
                                                        if (shapes[i].id in selShapeIds) {
                                                            shapes[i] = translateShape(shapes[i], dragMoveDelta.x, dragMoveDelta.y)
                                                        }
                                                    }
                                                    contentTick++
                                                    hasDirtyChanges = true
                                                }
                                            } else if (marqueeStartWorld != null && marqueeEndWorld != null) {
                                                val ms = marqueeStartWorld!!
                                                val me = marqueeEndWorld!!
                                                val mRect = Rect(min(ms.x, me.x), min(ms.y, me.y), max(ms.x, me.x), max(ms.y, me.y))
                                                selectedItems = hitTestElementsInMarquee(mRect, strokes, shapes)
                                            } else if (maxDragDistPx < activeSlopPx) {
                                                val nowMs = System.currentTimeMillis()
                                                val curSel = singleSelected()
                                                val isDoubleTap = curSel != null &&
                                                    curSel.kind == SketchElementKind.SHAPE &&
                                                    lastTapElementId == curSel.id &&
                                                    (nowMs - lastTapUpTimeMs) in 30L..360L
                                                if (isDoubleTap) {
                                                    val idx = shapes.indexOfFirst { it.id == curSel!!.id }
                                                    if (idx >= 0 && shapes[idx].resolvedType == "text") {
                                                        editingTextShapeIdx = idx
                                                        textInputDraft = shapes[idx].text
                                                        pendingTextWorldPos = Offset(shapes[idx].x.toFloat(), shapes[idx].y.toFloat())
                                                    }
                                                    lastTapUpTimeMs = 0L
                                                    lastTapElementId = null
                                                } else {
                                                    lastTapUpTimeMs = nowMs
                                                    lastTapElementId = curSel?.id
                                                }
                                            }
                                        } else if (tool == "text" && maxDragDistPx < 24f * density) {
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
                                                    color = drawColorHex,
                                                    width = if (isHighlighter) drawWidth * 2.5 else drawWidth,
                                                    opacity = if (isHighlighter) 0.35 else 1.0,
                                                    points = activeWorldPoints.map { listOf(it.x.toDouble(), it.y.toDouble()) },
                                                )
                                            )
                                            contentTick++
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
                                                        color = drawColorHex,
                                                        strokeWidth = drawWidth,
                                                        width = drawWidth,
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
                                                        color = drawColorHex,
                                                        strokeWidth = drawWidth,
                                                        width = drawWidth,
                                                    )
                                                }
                                                shapes.add(shape)
                                                selectedItems = setOf(SketchSelection(SketchElementKind.SHAPE, shape.id))
                                                activeTool = "select"
                                                scope.launch { toolRowScrollState.animateScrollTo(0) }
                                                contentTick++
                                                hasDirtyChanges = true
                                            }
                                        }
                                    }
                                    dragMoveDelta = Offset.Zero
                                    dragPreviewShape = null
                                    marqueeStartWorld = null
                                    marqueeEndWorld = null
                                    isDraggingSelection = false
                                    activeWorldPoints.clear()
                                    activePointTick++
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

                        // Committed strokes drawn BEFORE shapes (matches desktop/iOS z-order)
                        val moveDelta = dragMoveDelta
                        val selStrokeIds = if (moveDelta != Offset.Zero) {
                            selectedItems.filter { it.kind == SketchElementKind.STROKE }.map { it.id }.toSet()
                        } else emptySet()
                        strokes.forEach { rawStroke ->
                            val stroke = if (rawStroke.id in selStrokeIds) {
                                translateStroke(rawStroke, moveDelta.x, moveDelta.y)
                            } else rawStroke
                            if (stroke.tool != "eraser") {
                                val pts = stroke.points.mapNotNull {
                                    if (it.size >= 2) toScreen(Offset(it[0].toFloat(), it[1].toFloat())) else null
                                }
                                if (pts.isNotEmpty()) {
                                    val drawColor = resolveSketchColor(stroke.color, colors.accent)
                                        .copy(alpha = stroke.opacity.toFloat().coerceIn(0.1f, 1f))
                                    drawStrokePath(pts, drawColor, stroke.width.toFloat() * scale)
                                }
                            }
                        }

                        // Committed shapes
                        val previewSh = dragPreviewShape
                        val selShapeIds = if (moveDelta != Offset.Zero) {
                            selectedItems.filter { it.kind == SketchElementKind.SHAPE }.map { it.id }.toSet()
                        } else emptySet()
                        shapes.forEach { rawShape ->
                            val shape = when {
                                previewSh != null && rawShape.id == previewSh.id -> previewSh
                                rawShape.id in selShapeIds -> translateShape(rawShape, moveDelta.x, moveDelta.y)
                                else -> rawShape
                            }
                            drawSketchShape(shape, ::toScreen, zoom, scale, colors.accent, colors.textPrimary, textMeasurer)
                        }

                        // Active preview stroke (read activePointTick to invalidate on O(1) mutable buffer append)
                        @Suppress("UNUSED_VARIABLE")
                        val pointTick = activePointTick
                        if (activeWorldPoints.isNotEmpty()) {
                            val drawColor = resolveSketchColor(activeColorHex, colors.accent)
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
                                    width = activeWidth,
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
                                    width = activeWidth,
                                )
                            }
                            drawSketchShape(preview, ::toScreen, zoom, scale, colors.accent, colors.textPrimary, textMeasurer)
                        }

                        // Marquee drag box overlay
                        val ms = marqueeStartWorld
                        val me = marqueeEndWorld
                        if (ms != null && me != null) {
                            drawSketchMarqueeOverlay(Rect(ms.x, ms.y, me.x, me.y), ::toScreen, colors.accent)
                        }

                        // Active selection overlay
                        if (activeTool == "select" && selectedItems.isNotEmpty()) {
                            val single = singleSelected()
                            val singlePreviewShape = single
                                ?.takeIf { it.kind == SketchElementKind.SHAPE }
                                ?.let { sel ->
                                    when {
                                        previewSh != null && previewSh.id == sel.id -> previewSh
                                        sel.id in selShapeIds -> shapes.firstOrNull { it.id == sel.id }?.let {
                                            translateShape(it, moveDelta.x, moveDelta.y)
                                        }
                                        else -> shapes.firstOrNull { it.id == sel.id }
                                    }
                                }
                            val overlayBounds = if (singlePreviewShape != null) {
                                getShapeWorldBounds(singlePreviewShape)
                            } else {
                                getSelectionWorldBounds(selectedItems, strokes, shapes)?.let { b ->
                                    if (moveDelta != Offset.Zero) b.translate(moveDelta) else b
                                }
                            }
                            val handles = if (singlePreviewShape != null) getSelectionHandles(singlePreviewShape) else emptyList()
                            if (overlayBounds != null) {
                                drawSketchSelectionOverlay(overlayBounds, handles, ::toScreen, colors.accent, colors.bgSurface)
                            }
                        }
                    }

                    // Contextual Floating Selection Action Pill
                    if (activeTool == "select" && selectedItems.isNotEmpty() && !isDraggingSelection && pendingTextWorldPos == null && canvasSize.width > 0) {
                        val selBoundsWorld = getSelectionWorldBounds(selectedItems, strokes, shapes)
                        val single = singleSelected()
                        val selShape = single?.takeIf { it.kind == SketchElementKind.SHAPE }?.let { sel ->
                            shapes.firstOrNull { it.id == sel.id }
                        }
                        if (selBoundsWorld != null) {
                            val scale = density * zoom
                            val tlX = panOffset.x + selBoundsWorld.left * scale
                            val tlY = panOffset.y + selBoundsWorld.top * scale
                            val brX = panOffset.x + selBoundsWorld.right * scale
                            val brY = panOffset.y + selBoundsWorld.bottom * scale
                            val isText = selShape?.resolvedType == "text"
                            val canFill = selShape?.resolvedType?.let {
                                it == "rect" || it == "circle" || it == "ellipse"
                            } == true
                            val actionCount = 3 + (if (isText) 1 else 0) + (if (canFill) 1 else 0)
                            val estPillW = (actionCount * 54f + 16f) * density
                            val estPillH = 40f * density
                            val padPx = 8f * density
                            val centerX = (tlX + brX) * 0.5f - estPillW * 0.5f
                            val pillX = centerX.coerceIn(padPx, max(padPx, canvasSize.width - estPillW - padPx))
                            val aboveY = tlY - estPillH - 12f * density
                            val belowY = brY + 12f * density
                            val pillY = when {
                                aboveY >= padPx -> aboveY
                                belowY + estPillH <= canvasSize.height - padPx -> belowY
                                else -> padPx
                            }
                            SketchSelectionActionPill(
                                isText = isText,
                                canFill = canFill,
                                isFilled = !selShape?.fill.isNullOrBlank(),
                                modifier = Modifier.offset { IntOffset(pillX.roundToInt(), pillY.roundToInt()) },
                                onEditText = {
                                    val sid = selShape?.id
                                    val idx = if (sid != null) shapes.indexOfFirst { it.id == sid } else -1
                                    if (idx >= 0) {
                                        editingTextShapeIdx = idx
                                        textInputDraft = shapes[idx].text
                                        pendingTextWorldPos = Offset(shapes[idx].x.toFloat(), shapes[idx].y.toFloat())
                                    }
                                },
                                onToggleFill = { toggleSelectionFill() },
                                onDuplicate = { duplicateSelectedElement() },
                                onBringToFront = { bringSelectionToFront() },
                                onDelete = { deleteSelection() },
                            )
                        }
                    }
                }
            }

            CompactBacklinksBar(
                noteId = currentMetaNote.id,
                vault = vault ?: host.vault,
                onOpenBacklink = { sourceNoteId ->
                    flushIfDirty()
                    host.onOpenNoteById?.invoke(sourceNoteId)
                },
            )
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("清空画板？", color = colors.textPrimary)
            },
            text = { Text("可通过撤销恢复", color = colors.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        pushUndoSnapshot()
                        strokes.clear()
                        shapes.clear()
                        selectedItems = emptySet()
                        contentTick++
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
                SyncDialogWindowSecureFlag()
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
                                val rm = shapes.removeAt(editIdx)
                                selectedItems = selectedItems.filterNot {
                                    it.kind == SketchElementKind.SHAPE && it.id == rm.id
                                }.toSet()
                                contentTick++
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
                            val newTextShape = SketchShapeItem(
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
                            shapes.add(newTextShape)
                            selectedItems = setOf(SketchSelection(SketchElementKind.SHAPE, newTextShape.id))
                            activeTool = "select"
                            scope.launch { toolRowScrollState.animateScrollTo(0) }
                        }
                        contentTick++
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

    ocrSession?.let { activeSession ->
        OcrDualModeResultSheet(
            session = activeSession,
            ocrConfig = ocrConfig,
            voiceConfig = voiceConfig,
            primaryActionLabel = if (onCreateTextNote != null) "新建笔记" else "确定",
            onDismiss = { ocrSession = null },
            onCopy = { copied ->
                clipboard.setText(AnnotatedString(copied))
                ocrSession = null
                scope.launch { snackbarHostState.showSnackbar("已复制") }
            },
            onSaveIndexOnly = if (vault != null) {
                { textToSave, _ ->
                    ocrSession = null
                    if (textToSave.isNotEmpty()) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                vault.updateNoteOcrText(currentMetaNote.id, textToSave, append = false)
                            }
                            snackbarHostState.showSnackbar("已存入检索索引")
                        }
                    }
                }
            } else {
                null
            },
            onPrimaryAction = { textBody, _ ->
                ocrSession = null
                if (textBody.isNotEmpty()) {
                    if (vault != null) {
                        scope.launch(Dispatchers.IO) {
                            runCatching { vault.updateNoteOcrText(currentMetaNote.id, textBody, append = false) }
                        }
                    }
                    if (onCreateTextNote != null) {
                        flushIfDirty()
                        onCreateTextNote(title.ifBlank { "涂鸦识图" }, textBody)
                    } else {
                        clipboard.setText(AnnotatedString(textBody))
                        scope.launch { snackbarHostState.showSnackbar("已复制") }
                    }
                }
            },
        )
    }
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
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun SketchSelectionActionPill(
    isText: Boolean,
    canFill: Boolean,
    isFilled: Boolean,
    modifier: Modifier = Modifier,
    onEditText: () -> Unit,
    onToggleFill: () -> Unit,
    onDuplicate: () -> Unit,
    onBringToFront: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        modifier = modifier.shadow(6.dp, RoundedCornerShape(RunNoteRadii.pill)),
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isText) {
                SelectionPillBtn("编辑", Icons.Rounded.Edit, false, colors.textPrimary, onEditText)
            }
            if (canFill) {
                SelectionPillBtn(
                    label = "填充",
                    icon = Icons.Rounded.FormatColorFill,
                    active = isFilled,
                    tint = if (isFilled) colors.accent else colors.textPrimary,
                    onClick = onToggleFill,
                )
            }
            SelectionPillBtn("复制", Icons.Rounded.ContentCopy, false, colors.textPrimary, onDuplicate)
            SelectionPillBtn("置顶", Icons.Rounded.FlipToFront, false, colors.textPrimary, onBringToFront)
            SelectionPillBtn("删除", Icons.Rounded.DeleteOutline, false, colors.danger, onDelete)
        }
    }
}

@Composable
private fun SelectionPillBtn(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .background(if (active) colors.accentSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            softWrap = false,
        )
    }
}
