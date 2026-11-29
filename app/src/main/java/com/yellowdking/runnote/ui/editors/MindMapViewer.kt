package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import com.yellowdking.runnote.data.MindMapNode
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

private data class MindMapLayoutNode(
    val node: MindMapNode,
    val center: Offset,
    val rect: Rect,
)

@Composable
fun MindMapViewer(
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

    val rootId = remember(note.id) {
        note.content["rootId"]?.jsonPrimitive?.contentOrNull ?: "root"
    }
    val nodesMap = remember(note.id) {
        mutableStateMapOf<String, MindMapNode>().apply {
            val rawNodes = note.content["nodes"] as? JsonObject
            rawNodes?.forEach { (k, v) ->
                runCatching { RunNoteJson.decodeFromJsonElement<MindMapNode>(v) }.getOrNull()?.let {
                    put(k, it)
                }
            }
            if (!containsKey(rootId)) {
                put(rootId, MindMapNode(id = rootId, parentId = null, text = "中心主题"))
            }
        }
    }

    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var editingNode by remember { mutableStateOf<MindMapNode?>(null) }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note {
        val layout = base.content["layout"]?.jsonPrimitive?.contentOrNull ?: "balanced"
        val viewport = base.content["viewport"] ?: buildJsonObject {
            put("x", 0); put("y", 0); put("zoom", 1)
        }
        val nodesJson = buildJsonObject {
            nodesMap.forEach { (k, node) ->
                put(k, RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(node)))
            }
        }
        val newContent = buildJsonObject {
            put("layout", layout)
            put("viewport", viewport)
            put("rootId", rootId)
            put("nodes", nodesJson)
        }
        return base.copy(title = title, content = newContent)
    }

    fun commitSave(base: Note = currentMetaNote) {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    // Compute simple horizontal tree layout
    val layoutNodes = remember(nodesMap.toMap()) {
        computeMindMapLayout(rootId, nodesMap)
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
                        Text(
                            text = "点按节点编辑 · 双指缩放",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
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
                        Text("导图标题", style = MaterialTheme.typography.titleLarge, color = colors.textMuted)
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
                                    zoom = (zoom * gestureZoom).coerceIn(0.45f, 2.5f)
                                    panOffset += pan
                                }
                            }
                            .pointerInput(layoutNodes, panOffset, zoom) {
                                detectTapGestures { tap ->
                                    val centerOrigin = Offset(size.width * 0.2f, size.height * 0.5f)
                                    val worldTap = (tap - centerOrigin - panOffset) / zoom
                                    val hit = layoutNodes.values.firstOrNull { it.rect.contains(worldTap) }
                                    if (hit != null) {
                                        editingNode = hit.node
                                    }
                                }
                            },
                    ) {
                        val origin = Offset(size.width * 0.2f, size.height * 0.5f) + panOffset
                        fun toScreen(world: Offset) = origin + world * zoom

                        // Draw edges
                        layoutNodes.values.forEach { child ->
                            val parent = child.node.parentId?.let { layoutNodes[it] } ?: return@forEach
                            val start = toScreen(Offset(parent.rect.right, parent.center.y))
                            val end = toScreen(Offset(child.rect.left, child.center.y))
                            val midX = (start.x + end.x) / 2f
                            val path = Path().apply {
                                moveTo(start.x, start.y)
                                cubicTo(midX, start.y, midX, end.y, end.x, end.y)
                            }
                            drawPath(
                                path = path,
                                color = parseHexColor(child.node.color, colors.accent).copy(alpha = 0.65f),
                                style = Stroke(width = (2.5f * zoom).coerceAtLeast(1.2f)),
                            )
                        }

                        // Draw nodes
                        layoutNodes.values.forEach { item ->
                            val nodeColor = parseHexColor(item.node.color, colors.accent)
                            val isRoot = item.node.id == rootId
                            val topLeft = toScreen(item.rect.topLeft)
                            val rectSize = Size(item.rect.width * zoom, item.rect.height * zoom)
                            val corner = CornerRadius(14.dp.toPx() * zoom, 14.dp.toPx() * zoom)

                            drawRoundRect(
                                color = if (isRoot) nodeColor else colors.bgInset,
                                topLeft = topLeft,
                                size = rectSize,
                                cornerRadius = corner,
                            )
                            drawRoundRect(
                                color = nodeColor,
                                topLeft = topLeft,
                                size = rectSize,
                                cornerRadius = corner,
                                style = Stroke(width = (1.5f * zoom).coerceAtLeast(1f)),
                            )

                            val textLayout = textMeasurer.measure(
                                text = item.node.text.ifBlank { "节点" },
                                style = TextStyle(
                                    color = if (isRoot) colors.onAccent else colors.textPrimary,
                                    fontSize = (13.sp * zoom),
                                    fontWeight = if (isRoot) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val tx = topLeft.x + (rectSize.width - textLayout.size.width) / 2f
                            val ty = topLeft.y + (rectSize.height - textLayout.size.height) / 2f
                            drawText(textLayout, topLeft = Offset(tx, ty))
                        }
                    }
                }
            }
        }
    }

    editingNode?.let { target ->
        var nodeText by remember(target.id) { mutableStateOf(target.text) }
        var nodeColor by remember(target.id) { mutableStateOf(target.color) }

        AlertDialog(
            onDismissRequest = { editingNode = null },
            containerColor = colors.bgSurface,
            title = { Text("编辑节点", color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = nodeText,
                        onValueChange = { nodeText = it },
                        placeholder = { Text("节点内容") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MorandiColorRow(
                        selectedHex = nodeColor,
                        onSelectHex = { nodeColor = it },
                        swatchSize = 24.dp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(onClick = {
                            nodesMap[target.id] = target.copy(text = nodeText, color = nodeColor)
                            val newId = "n_${UUID.randomUUID().toString().take(8)}"
                            val siblingCount = nodesMap.values.count { it.parentId == target.id }
                            val child = MindMapNode(
                                id = newId,
                                parentId = target.id,
                                text = "新分支",
                                color = nodeColor,
                                order = siblingCount,
                            )
                            nodesMap[newId] = child
                            commitSave()
                            editingNode = child
                        }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text("添加子节点")
                        }
                        if (target.id != rootId) {
                            TextButton(onClick = {
                                deleteSubtree(target.id, nodesMap)
                                commitSave()
                                editingNode = null
                            }) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = null,
                                    tint = colors.danger,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text("删除", color = colors.danger)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        nodesMap[target.id] = target.copy(text = nodeText, color = nodeColor)
                        commitSave()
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

private fun deleteSubtree(nodeId: String, nodesMap: MutableMap<String, MindMapNode>) {
    val children = nodesMap.values.filter { it.parentId == nodeId }.map { it.id }
    children.forEach { deleteSubtree(it, nodesMap) }
    nodesMap.remove(nodeId)
}

private fun computeMindMapLayout(
    rootId: String,
    nodesMap: Map<String, MindMapNode>,
): Map<String, MindMapLayoutNode> {
    val result = LinkedHashMap<String, MindMapLayoutNode>()
    val childrenByParent = nodesMap.values.groupBy { it.parentId }
        .mapValues { (_, list) -> list.sortedBy { it.order } }

    val nodeWidth = 240f
    val nodeHeight = 84f
    val hGap = 110f
    val vGap = 28f

    fun subtreeHeight(id: String): Float {
        val children = childrenByParent[id].orEmpty()
        if (children.isEmpty()) return nodeHeight + vGap
        return children.sumOf { subtreeHeight(it.id).toDouble() }.toFloat()
    }

    fun place(id: String, depth: Int, topY: Float) {
        val node = nodesMap[id] ?: return
        val h = subtreeHeight(id)
        val centerY = topY + h / 2f
        val x = depth * (nodeWidth + hGap)
        val rect = Rect(
            left = x,
            top = centerY - nodeHeight / 2f,
            right = x + nodeWidth,
            bottom = centerY + nodeHeight / 2f,
        )
        result[id] = MindMapLayoutNode(node = node, center = Offset(x + nodeWidth / 2f, centerY), rect = rect)

        var curY = topY
        childrenByParent[id].orEmpty().forEach { child ->
            val ch = subtreeHeight(child.id)
            place(child.id, depth + 1, curY)
            curY += ch
        }
    }

    val totalH = subtreeHeight(rootId)
    place(rootId, 0, -totalH / 2f)
    return result
}