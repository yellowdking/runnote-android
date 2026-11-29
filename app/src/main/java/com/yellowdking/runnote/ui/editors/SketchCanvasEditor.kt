package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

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
    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember { mutableStateOf("") }

    val initialStrokes = remember(note.id) {
        val arr = note.content["strokes"] as? JsonArray
        arr?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchStroke>(it) }.getOrNull()
        } ?: emptyList()
    }
    val strokes = remember(note.id) { mutableStateListOf<SketchStroke>().apply { addAll(initialStrokes) } }
    val redoStack = remember(note.id) { mutableStateListOf<SketchStroke>() }
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }

    var activeTool by remember { mutableStateOf("pen") }
    var activeColorHex by remember { mutableStateOf(MorandiPalette[1].hex(colors.isDark)) }
    var activeWidth by remember { mutableStateOf(4.0) }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note {
        val existingBg = base.content["background"]?.jsonPrimitive?.contentOrNull ?: "dot"
        val existingViewport = base.content["viewport"] ?: buildJsonObject {
            put("x", 0); put("y", 0); put("zoom", 1)
        }
        val existingShapes = base.content["shapes"] ?: buildJsonArray {}
        val strokesJson = buildJsonArray {
            strokes.forEach { stroke ->
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(stroke)))
            }
        }
        val newContent = buildJsonObject {
            put("background", existingBg)
            put("viewport", existingViewport)
            put("strokes", strokesJson)
            put("shapes", existingShapes)
        }
        return base.copy(title = title, content = newContent)
    }

    fun commitSave(base: Note = currentMetaNote) {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    Scaffold(
        containerColor = colors.bgApp,
        topBar = {
            EditorTopBar(
                note = currentMetaNote,
                notebooks = notebooks,
                saveStatusText = saveStatus,
                onBack = {
                    commitSave()
                    onBack()
                },
                onShare = {
                    commitSave()
                    onShare()
                },
                onUpdateNoteMeta = { updatedMeta ->
                    commitSave(updatedMeta)
                },
                onDeleteNote = onDeleteNote,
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
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MorandiColorRow(
                        selectedHex = activeColorHex,
                        onSelectHex = {
                            activeColorHex = it
                            if (activeTool == "eraser") activeTool = "pen"
                        },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToolPill(
                                selected = activeTool == "pen",
                                label = "画笔",
                                icon = Icons.Rounded.Brush,
                                onClick = { activeTool = "pen" },
                            )
                            ToolPill(
                                selected = activeTool == "highlighter",
                                label = "荧光",
                                icon = Icons.Rounded.Draw,
                                onClick = { activeTool = "highlighter" },
                            )
                            ToolPill(
                                selected = activeTool == "eraser",
                                label = "橡皮",
                                icon = Icons.Rounded.AutoFixHigh,
                                onClick = { activeTool = "eraser" },
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            listOf(3.0 to "细", 6.0 to "中", 12.0 to "粗").forEach { (w, label) ->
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
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) colors.accent else colors.textSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row {
                            IconButton(
                                onClick = {
                                    if (strokes.isNotEmpty()) {
                                        redoStack.add(strokes.removeAt(strokes.lastIndex))
                                        saveStatus = "未保存"
                                    }
                                },
                                enabled = strokes.isNotEmpty(),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Undo,
                                    contentDescription = "撤销",
                                    tint = if (strokes.isNotEmpty()) colors.textPrimary else colors.textMuted,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (redoStack.isNotEmpty()) {
                                        strokes.add(redoStack.removeAt(redoStack.lastIndex))
                                        saveStatus = "未保存"
                                    }
                                },
                                enabled = redoStack.isNotEmpty(),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Redo,
                                    contentDescription = "重做",
                                    tint = if (redoStack.isNotEmpty()) colors.textPrimary else colors.textMuted,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (strokes.isNotEmpty()) {
                                        strokes.clear()
                                        redoStack.clear()
                                        saveStatus = "未保存"
                                    }
                                },
                                enabled = strokes.isNotEmpty(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteSweep,
                                    contentDescription = "清空",
                                    tint = if (strokes.isNotEmpty()) colors.danger else colors.textMuted,
                                )
                            }
                        }

                        TextButton(onClick = { commitSave() }) {
                            Text("保存", color = colors.accent, fontWeight = FontWeight.Medium)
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
            BasicTextField(
                value = title,
                onValueChange = {
                    title = it
                    saveStatus = "未保存"
                },
                textStyle = MaterialTheme.typography.titleLarge.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                decorationBox = { inner ->
                    if (title.isEmpty()) {
                        Text("画板标题", style = MaterialTheme.typography.titleLarge, color = colors.textMuted)
                    }
                    inner()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )

            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 10.dp),
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.border),
            ) {
                val dotColor = colors.textMuted.copy(alpha = 0.25f)
                val canvasBg = colors.bgSurface
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(activeTool, activeColorHex, activeWidth) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    activePoints = listOf(start)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    activePoints = activePoints + change.position
                                },
                                onDragEnd = {
                                    if (activePoints.isNotEmpty()) {
                                        val isEraser = activeTool == "eraser"
                                        val isHighlighter = activeTool == "highlighter"
                                        val stroke = SketchStroke(
                                            id = "st_${UUID.randomUUID().toString().take(8)}",
                                            tool = activeTool,
                                            color = if (isEraser) "#FFFFFF" else activeColorHex,
                                            width = when {
                                                isEraser -> activeWidth * 3.0
                                                isHighlighter -> activeWidth * 2.4
                                                else -> activeWidth
                                            },
                                            opacity = if (isHighlighter) 0.35 else 1.0,
                                            points = activePoints.map {
                                                listOf(it.x.toDouble(), it.y.toDouble())
                                            },
                                        )
                                        strokes.add(stroke)
                                        redoStack.clear()
                                        activePoints = emptyList()
                                        saveStatus = "未保存"
                                    }
                                },
                                onDragCancel = {
                                    activePoints = emptyList()
                                },
                            )
                        },
                ) {
                    // Dot grid
                    val step = 28.dp.toPx()
                    var x = step
                    while (x < size.width) {
                        var y = step
                        while (y < size.height) {
                            drawCircle(color = dotColor, radius = 1.4.dp.toPx(), center = Offset(x, y))
                            y += step
                        }
                        x += step
                    }

                    // Committed strokes
                    strokes.forEach { stroke ->
                        val pts = stroke.points.mapNotNull {
                            if (it.size >= 2) Offset(it[0].toFloat(), it[1].toFloat()) else null
                        }
                        if (pts.isNotEmpty()) {
                            val drawColor = if (stroke.tool == "eraser") {
                                canvasBg
                            } else {
                                parseHexColor(stroke.color, colors.accent)
                                    .copy(alpha = stroke.opacity.toFloat().coerceIn(0.1f, 1f))
                            }
                            drawStrokePath(pts, drawColor, stroke.width.toFloat())
                        }
                    }

                    // Active stroke
                    if (activePoints.isNotEmpty()) {
                        val drawColor = if (activeTool == "eraser") {
                            canvasBg
                        } else {
                            parseHexColor(activeColorHex, colors.accent)
                                .copy(alpha = if (activeTool == "highlighter") 0.35f else 1f)
                        }
                        val w = when (activeTool) {
                            "eraser" -> (activeWidth * 3.0).toFloat()
                            "highlighter" -> (activeWidth * 2.4).toFloat()
                            else -> activeWidth.toFloat()
                        }
                        drawStrokePath(activePoints, drawColor, w)
                    }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStrokePath(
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