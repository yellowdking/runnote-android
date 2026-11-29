package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

@Composable
fun TopologyViewer(
    note: Note,
    notebooks: List<Notebook>,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onSaveNote: (Note) -> Unit,
    onDeleteNote: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val textMeasurer = rememberTextMeasurer()

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember { mutableStateOf("") }

    val groups = remember(note.id) {
        (note.content["groups"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<TopologyGroup>(it) }.getOrNull()
        } ?: emptyList()
    }
    val links = remember(note.id) {
        mutableStateListOf<TopologyLink>().apply {
            (note.content["links"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyLink>(it) }.getOrNull()
            }?.let { addAll(it) }
        }
    }
    val nodes = remember(note.id) {
        mutableStateListOf<TopologyNode>().apply {
            (note.content["nodes"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyNode>(it) }.getOrNull()
            }?.let { addAll(it) }
        }
    }

    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var editingNode by remember { mutableStateOf<TopologyNode?>(null) }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note {
        val gridSnap = base.content["gridSnap"]?.jsonPrimitive?.booleanOrNull ?: true
        val viewport = base.content["viewport"] ?: buildJsonObject {
            put("x", 0); put("y", 0); put("zoom", 1)
        }
        val groupsJson = buildJsonArray {
            groups.forEach { add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(it))) }
        }
        val nodesJson = buildJsonArray {
            nodes.forEach { add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(it))) }
        }
        val linksJson = buildJsonArray {
            links.forEach { add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(it))) }
        }
        val newContent = buildJsonObject {
            put("gridSnap", gridSnap)
            put("viewport", viewport)
            put("groups", groupsJson)
            put("nodes", nodesJson)
            put("links", linksJson)
        }
        return base.copy(title = title, content = newContent)
    }

    fun commitSave(base: Note = currentMetaNote) {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    val nodeWidth = 220f
    val nodeHeight = 96f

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
                onUpdateNoteMeta = { commitSave(it) },
                onDeleteNote = onDeleteNote,
            )
        },
        bottomBar = {
            Surface(
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            panOffset = Offset.Zero
                            zoom = 1f
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.CenterFocusStrong,
                                contentDescription = "重置视图",
                                tint = colors.textSecondary,
                            )
                        }
                        TextButton(onClick = {
                            val idx = nodes.size
                            val newNode = TopologyNode(
                                id = "dev_${UUID.randomUUID().toString().take(8)}",
                                name = "设备 ${idx + 1}",
                                ip = "192.168.1.${10 + idx}",
                                x = 120.0 + (idx % 3) * 260.0,
                                y = 120.0 + (idx / 3) * 150.0,
                            )
                            nodes.add(newNode)
                            commitSave()
                            editingNode = newNode
                        }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("添加设备", color = colors.textPrimary)
                        }
                    }
                    TextButton(onClick = { commitSave() }) {
                        Text("保存", color = colors.accent, fontWeight = FontWeight.Medium)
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
                        Text("拓扑标题", style = MaterialTheme.typography.titleLarge, color = colors.textMuted)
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
                Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, gestureZoom, _ ->
                                    zoom = (zoom * gestureZoom).coerceIn(0.4f, 2.5f)
                                    panOffset += pan
                                }
                            }
                            .pointerInput(nodes.toList(), panOffset, zoom) {
                                detectTapGestures { tap ->
                                    val worldTap = (tap - panOffset) / zoom
                                    val hit = nodes.firstOrNull { node ->
                                        val rect = Rect(
                                            left = node.x.toFloat(),
                                            top = node.y.toFloat(),
                                            right = node.x.toFloat() + nodeWidth,
                                            bottom = node.y.toFloat() + nodeHeight,
                                        )
                                        rect.contains(worldTap)
                                    }
                                    if (hit != null) {
                                        editingNode = hit
                                    }
                                }
                            },
                    ) {
                        fun toScreen(world: Offset) = panOffset + world * zoom
                        val nodeById = nodes.associateBy { it.id }

                        // Groups
                        groups.forEach { g ->
                            val gColor = parseHexColor(g.color, colors.accent)
                            val tl = toScreen(Offset(g.x.toFloat(), g.y.toFloat()))
                            val sz = Size(g.w.toFloat() * zoom, g.h.toFloat() * zoom)
                            drawRoundRect(
                                color = gColor.copy(alpha = 0.08f),
                                topLeft = tl,
                                size = sz,
                                cornerRadius = CornerRadius(14.dp.toPx() * zoom),
                            )
                            drawRoundRect(
                                color = gColor.copy(alpha = 0.45f),
                                topLeft = tl,
                                size = sz,
                                cornerRadius = CornerRadius(14.dp.toPx() * zoom),
                                style = Stroke(
                                    width = 1.5f * zoom,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
                                ),
                            )
                            if (g.title.isNotBlank()) {
                                val labelLayout = textMeasurer.measure(
                                    text = g.title,
                                    style = TextStyle(color = gColor, fontSize = 11.sp * zoom, fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                )
                                drawText(labelLayout, topLeft = tl + Offset(10f * zoom, 8f * zoom))
                            }
                        }

                        // Links
                        links.forEach { link ->
                            val from = nodeById[link.from] ?: return@forEach
                            val to = nodeById[link.to] ?: return@forEach
                            val p1 = toScreen(Offset(from.x.toFloat() + nodeWidth / 2f, from.y.toFloat() + nodeHeight / 2f))
                            val p2 = toScreen(Offset(to.x.toFloat() + nodeWidth / 2f, to.y.toFloat() + nodeHeight / 2f))
                            val lColor = parseHexColor(link.color, colors.accent)
                            drawLine(
                                color = lColor.copy(alpha = 0.7f),
                                start = p1,
                                end = p2,
                                strokeWidth = (2.2f * zoom).coerceAtLeast(1f),
                                pathEffect = if (link.dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null,
                            )
                            if (link.label.isNotBlank()) {
                                val mid = (p1 + p2) / 2f
                                val lbl = textMeasurer.measure(
                                    text = link.label,
                                    style = TextStyle(color = colors.textSecondary, fontSize = 10.sp * zoom),
                                    maxLines = 1,
                                )
                                drawText(lbl, topLeft = mid - Offset(lbl.size.width / 2f, lbl.size.height / 2f))
                            }
                        }

                        // Device nodes
                        nodes.forEach { node ->
                            val nColor = parseHexColor(node.color, colors.accent)
                            val tl = toScreen(Offset(node.x.toFloat(), node.y.toFloat()))
                            val sz = Size(nodeWidth * zoom, nodeHeight * zoom)
                            val cr = CornerRadius(14.dp.toPx() * zoom)

                            drawRoundRect(
                                color = colors.bgInset,
                                topLeft = tl,
                                size = sz,
                                cornerRadius = cr,
                            )
                            drawRoundRect(
                                color = nColor,
                                topLeft = tl,
                                size = sz,
                                cornerRadius = cr,
                                style = Stroke(width = (1.6f * zoom).coerceAtLeast(1f)),
                            )

                            val statusColor = when (node.status) {
                                "offline" -> colors.danger
                                "warn" -> colors.amber
                                else -> colors.success
                            }
                            drawCircle(
                                color = statusColor,
                                radius = 5.dp.toPx() * zoom,
                                center = tl + Offset(16f * zoom, 22f * zoom),
                            )

                            val nameLayout = textMeasurer.measure(
                                text = node.name.ifBlank { "设备" },
                                style = TextStyle(
                                    color = colors.textPrimary,
                                    fontSize = 13.sp * zoom,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            drawText(nameLayout, topLeft = tl + Offset(28f * zoom, 12f * zoom))

                            if (node.ip.isNotBlank()) {
                                val ipLayout = textMeasurer.measure(
                                    text = node.ip,
                                    style = TextStyle(color = colors.textSecondary, fontSize = 11.sp * zoom),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                drawText(ipLayout, topLeft = tl + Offset(14f * zoom, 48f * zoom))
                            }
                        }
                    }

                    if (nodes.isEmpty()) {
                        Text(
                            text = "点击左下角添加设备节点",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }
    }

    editingNode?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        var ip by remember(target.id) { mutableStateOf(target.ip) }
        var status by remember(target.id) { mutableStateOf(target.status) }
        var notesText by remember(target.id) { mutableStateOf(target.notes) }
        var nodeColor by remember(target.id) { mutableStateOf(target.color) }

        AlertDialog(
            onDismissRequest = { editingNode = null },
            containerColor = colors.bgSurface,
            title = { Text("设备信息", color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it },
                        label = { Text("IP 地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PillToggleGroup(
                        options = listOf("online" to "在线", "warn" to "告警", "offline" to "离线"),
                        selectedKey = status,
                        onSelect = { status = it },
                    )
                    OutlinedTextField(
                        value = notesText,
                        onValueChange = { notesText = it },
                        label = { Text("备注") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MorandiColorRow(
                        selectedHex = nodeColor,
                        onSelectHex = { nodeColor = it },
                        swatchSize = 22.dp,
                    )
                    TextButton(
                        onClick = {
                            nodes.removeAll { it.id == target.id }
                            links.removeAll { it.from == target.id || it.to == target.id }
                            commitSave()
                            editingNode = null
                        },
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger, modifier = Modifier.size(16.dp))
                        Text("删除设备", color = colors.danger)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val idx = nodes.indexOfFirst { it.id == target.id }
                        if (idx >= 0) {
                            nodes[idx] = target.copy(
                                name = name,
                                ip = ip,
                                status = status,
                                notes = notesText,
                                color = nodeColor,
                            )
                            commitSave()
                        }
                        editingNode = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingNode = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}