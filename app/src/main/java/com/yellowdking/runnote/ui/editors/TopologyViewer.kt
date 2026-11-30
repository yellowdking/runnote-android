package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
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
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private data class DeviceTypeSpec(
    val id: String,
    val label: String,
    val shortTag: String,
)

private val DEVICE_TYPES = listOf(
    DeviceTypeSpec("router", "路由器", "RTR"),
    DeviceTypeSpec("switch", "交换机", "SW"),
    DeviceTypeSpec("firewall", "防火墙", "FW"),
    DeviceTypeSpec("server", "服务器", "SRV"),
    DeviceTypeSpec("nas", "NAS", "NAS"),
    DeviceTypeSpec("ap", "无线AP", "AP"),
    DeviceTypeSpec("pc", "电脑", "PC"),
    DeviceTypeSpec("phone", "手机", "PH"),
    DeviceTypeSpec("iot", "物联网", "IOT"),
    DeviceTypeSpec("cloud", "外网", "NET"),
)

private fun deviceTypeLabel(type: String): String =
    DEVICE_TYPES.firstOrNull { it.id == type }?.label ?: "设备"

private fun deviceTypeShortTag(type: String): String =
    DEVICE_TYPES.firstOrNull { it.id == type }?.shortTag ?: "DEV"

private fun statusLabel(status: String): String = when (status) {
    "warn" -> "告警"
    "offline" -> "离线"
    else -> "在线"
}

private data class TopologySnapshot(
    val groups: List<TopologyGroup>,
    val nodes: List<TopologyNode>,
    val links: List<TopologyLink>,
    val gridSnap: Boolean,
)

private sealed class DragTarget {
    data object Canvas : DragTarget()
    data class Node(val id: String) : DragTarget()
    data class Group(val id: String) : DragTarget()
}

private const val CARD_W_WORLD = 168f
private const val CARD_H_WORLD = 78f
private const val GROUP_HEADER_WORLD = 28f
private const val GRID_STEP_WORLD = 16.0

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
    val density = LocalDensity.current.density

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember { mutableStateOf("") }
    var viewMode by remember(note.id) { mutableStateOf("canvas") }
    var listTab by remember { mutableStateOf("nodes") }

    var gridSnap by remember(note.id) {
        mutableStateOf(note.content["gridSnap"]?.jsonPrimitive?.booleanOrNull ?: true)
    }

    val groups = remember(note.id) {
        mutableStateListOf<TopologyGroup>().apply {
            (note.content["groups"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyGroup>(it) }.getOrNull()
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
    val links = remember(note.id) {
        mutableStateListOf<TopologyLink>().apply {
            (note.content["links"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyLink>(it) }.getOrNull()
            }?.let { addAll(it) }
        }
    }

    val undoStack = remember(note.id) { mutableStateListOf<TopologySnapshot>() }
    val redoStack = remember(note.id) { mutableStateListOf<TopologySnapshot>() }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var hasInitialFit by remember(note.id) { mutableStateOf(false) }
    var panPx by remember(note.id) { mutableStateOf(Offset.Zero) }
    var zoom by remember(note.id) { mutableFloatStateOf(1f) }

    var selectedNodeId by remember(note.id) { mutableStateOf<String?>(null) }
    var selectedLinkId by remember(note.id) { mutableStateOf<String?>(null) }
    var selectedGroupId by remember(note.id) { mutableStateOf<String?>(null) }
    var linkingFromNodeId by remember(note.id) { mutableStateOf<String?>(null) }

    var editingNode by remember { mutableStateOf<TopologyNode?>(null) }
    var editingLink by remember { mutableStateOf<TopologyLink?>(null) }
    var editingGroup by remember { mutableStateOf<TopologyGroup?>(null) }
    var showNewLinkDialog by remember { mutableStateOf(false) }

    fun captureSnapshot(): TopologySnapshot = TopologySnapshot(
        groups = groups.toList(),
        nodes = nodes.toList(),
        links = links.toList(),
        gridSnap = gridSnap,
    )

    fun pushUndo() {
        undoStack.add(captureSnapshot())
        if (undoStack.size > 40) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
    }

    fun restoreSnapshot(snap: TopologySnapshot) {
        groups.clear()
        groups.addAll(snap.groups)
        nodes.clear()
        nodes.addAll(snap.nodes)
        links.clear()
        links.addAll(snap.links)
        gridSnap = snap.gridSnap
        selectedNodeId = null
        selectedLinkId = null
        selectedGroupId = null
    }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note {
        val viewport = buildJsonObject {
            put("x", (panPx.x / (density * zoom)).roundToInt())
            put("y", (panPx.y / (density * zoom)).roundToInt())
            put("zoom", zoom.toDouble())
        }
        val groupsJson = buildJsonArray {
            for (g in groups) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(g)))
            }
        }
        val nodesJson = buildJsonArray {
            for (n in nodes) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(n)))
            }
        }
        val linksJson = buildJsonArray {
            for (l in links) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(l)))
            }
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

    fun commitSave(base: Note = currentMetaNote, statusMsg: String = "已保存") {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        onSaveNote(updated)
        saveStatus = statusMsg
    }

    fun snapValue(v: Double): Double {
        if (!gridSnap) return v
        return (v / GRID_STEP_WORLD).roundToInt() * GRID_STEP_WORLD
    }

    fun fitToCanvas(size: IntSize = canvasSize) {
        if (size.width <= 0 || size.height <= 0) return
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (g in groups) {
            minX = min(minX, g.x.toFloat())
            minY = min(minY, g.y.toFloat())
            maxX = max(maxX, (g.x + g.w).toFloat())
            maxY = max(maxY, (g.y + g.h).toFloat())
        }
        for (n in nodes) {
            minX = min(minX, n.x.toFloat())
            minY = min(minY, n.y.toFloat())
            maxX = max(maxX, n.x.toFloat() + CARD_W_WORLD)
            maxY = max(maxY, n.y.toFloat() + CARD_H_WORLD)
        }

        if (!minX.isFinite() || !maxX.isFinite()) {
            minX = 0f
            minY = 0f
            maxX = 320f
            maxY = 200f
        }

        val pad = 28f
        val bboxW = (maxX - minX) + pad * 2f
        val bboxH = (maxY - minY) + pad * 2f
        val availDpW = size.width / density
        val availDpH = size.height / density
        val fitZoom = min(availDpW / bboxW, availDpH / bboxH).coerceIn(0.35f, 1.5f)
        val centerX = (minX + maxX) / 2f
        val centerY = (minY + maxY) / 2f
        zoom = fitZoom
        panPx = Offset(
            x = size.width / 2f - centerX * density * fitZoom,
            y = size.height / 2f - centerY * density * fitZoom,
        )
    }

    LaunchedEffect(canvasSize) {
        if (!hasInitialFit && canvasSize.width > 0 && canvasSize.height > 0) {
            hasInitialFit = true
            fitToCanvas(canvasSize)
        }
    }

    fun addNewNode() {
        pushUndo()
        val idx = nodes.size
        val centerWorldX = if (canvasSize.width > 0) {
            ((canvasSize.width / 2f - panPx.x) / (density * zoom)) - CARD_W_WORLD / 2f
        } else {
            64f + (idx % 2) * 224f
        }
        val centerWorldY = if (canvasSize.height > 0) {
            ((canvasSize.height / 2f - panPx.y) / (density * zoom)) - CARD_H_WORLD / 2f
        } else {
            96f + (idx / 2) * 120f
        }
        val newNode = TopologyNode(
            id = "dev_${UUID.randomUUID().toString().take(8)}",
            deviceType = "pc",
            name = "设备 ${idx + 1}",
            ip = "192.168.1.${10 + idx}",
            status = "online",
            x = snapValue(centerWorldX.toDouble()),
            y = snapValue(centerWorldY.toDouble()),
        )
        nodes.add(newNode)
        selectedNodeId = newNode.id
        selectedLinkId = null
        selectedGroupId = null
        commitSave()
        editingNode = newNode
    }

    fun addNewGroup() {
        pushUndo()
        val idx = groups.size
        val gx = snapValue(32.0 + (idx % 2) * 80.0)
        val gy = snapValue(32.0 + idx * 60.0)
        val newGroup = TopologyGroup(
            id = "grp_${UUID.randomUUID().toString().take(8)}",
            title = "子网分组 ${idx + 1}",
            subnet = "192.168.${idx + 1}.0/24",
            x = gx,
            y = gy,
            w = 360.0,
            h = 208.0,
            color = "#4B8B78",
        )
        groups.add(newGroup)
        selectedGroupId = newGroup.id
        selectedNodeId = null
        selectedLinkId = null
        commitSave()
        editingGroup = newGroup
    }

    fun autoArrangeNodes() {
        if (nodes.isEmpty()) return
        pushUndo()
        val cols = if (nodes.size <= 2) nodes.size else 2
        val startX = 64.0
        val startY = 96.0
        val stepX = 224.0
        val stepY = 128.0
        for (i in nodes.indices) {
            val col = i % cols
            val row = i / cols
            val n = nodes[i]
            nodes[i] = n.copy(
                x = snapValue(startX + col * stepX),
                y = snapValue(startY + row * stepY),
            )
        }
        commitSave()
        fitToCanvas()
    }

    fun createLinkBetween(fromNode: TopologyNode, toNode: TopologyNode) {
        if (fromNode.id == toNode.id) return
        pushUndo()
        val (fromPort, toPort) = chooseBestPorts(fromNode, toNode)
        val newLink = TopologyLink(
            id = "lnk_${UUID.randomUUID().toString().take(8)}",
            from = fromNode.id,
            fromPort = fromPort,
            to = toNode.id,
            toPort = toPort,
            style = "orthogonal",
            bandwidth = "1G",
            color = fromNode.color,
        )
        links.add(newLink)
        selectedLinkId = newLink.id
        selectedNodeId = null
        selectedGroupId = null
        commitSave(statusMsg = "已添加连线")
    }

    val selectedNode = nodes.firstOrNull { it.id == selectedNodeId }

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
                if (viewMode == "canvas" && selectedNode != null && linkingFromNodeId == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(onClick = { editingNode = selectedNode }) {
                            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.accent)
                            Spacer(Modifier.width(4.dp))
                            Text("编辑", color = colors.textPrimary)
                        }
                        TextButton(onClick = {
                            linkingFromNodeId = selectedNode.id
                            selectedNodeId = null
                        }) {
                            Icon(Icons.Rounded.Timeline, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.info)
                            Spacer(Modifier.width(4.dp))
                            Text("连线", color = colors.textPrimary)
                        }
                        TextButton(onClick = {
                            pushUndo()
                            val copy = selectedNode.copy(
                                id = "dev_${UUID.randomUUID().toString().take(8)}",
                                name = "${selectedNode.name} 副本",
                                x = snapValue(selectedNode.x + 32.0),
                                y = snapValue(selectedNode.y + 32.0),
                            )
                            nodes.add(copy)
                            selectedNodeId = copy.id
                            commitSave()
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.textSecondary)
                            Spacer(Modifier.width(4.dp))
                            Text("复制", color = colors.textPrimary)
                        }
                        TextButton(onClick = {
                            pushUndo()
                            val targetId = selectedNode.id
                            nodes.removeAll { it.id == targetId }
                            links.removeAll { it.from == targetId || it.to == targetId }
                            selectedNodeId = null
                            commitSave()
                        }) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.danger)
                            Spacer(Modifier.width(4.dp))
                            Text("删除", color = colors.danger)
                        }
                        IconButton(onClick = { selectedNodeId = null }) {
                            Icon(Icons.Rounded.Close, contentDescription = "取消选中", tint = colors.textMuted)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            enabled = undoStack.isNotEmpty(),
                            onClick = {
                                val prev = undoStack.removeAt(undoStack.lastIndex)
                                redoStack.add(captureSnapshot())
                                restoreSnapshot(prev)
                                commitSave()
                            },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = "撤销",
                                tint = if (undoStack.isNotEmpty()) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                            )
                        }
                        IconButton(
                            enabled = redoStack.isNotEmpty(),
                            onClick = {
                                val next = redoStack.removeAt(redoStack.lastIndex)
                                undoStack.add(captureSnapshot())
                                restoreSnapshot(next)
                                commitSave()
                            },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Redo,
                                contentDescription = "重做",
                                tint = if (redoStack.isNotEmpty()) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                            )
                        }
                        if (viewMode == "canvas") {
                            IconButton(onClick = { fitToCanvas() }) {
                                Icon(Icons.Rounded.CenterFocusStrong, contentDescription = "适应画布", tint = colors.textSecondary)
                            }
                            IconButton(onClick = { autoArrangeNodes() }) {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = "自动整理", tint = colors.textSecondary)
                            }
                            IconButton(onClick = {
                                gridSnap = !gridSnap
                                commitSave()
                            }) {
                                Icon(
                                    Icons.Rounded.GridOn,
                                    contentDescription = "网格吸附",
                                    tint = if (gridSnap) colors.accent else colors.textMuted,
                                )
                            }
                        }
                        TextButton(onClick = { addNewNode() }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(2.dp))
                            Text("设备", color = colors.textPrimary)
                        }
                        TextButton(onClick = {
                            if (viewMode == "list") {
                                showNewLinkDialog = true
                            } else {
                                if (linkingFromNodeId != null) {
                                    linkingFromNodeId = null
                                } else {
                                    linkingFromNodeId = ""
                                }
                            }
                        }) {
                            Icon(
                                Icons.Rounded.Timeline,
                                contentDescription = null,
                                tint = if (linkingFromNodeId != null) colors.info else colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                            Text("连线", color = if (linkingFromNodeId != null) colors.info else colors.textPrimary)
                        }
                        TextButton(onClick = { addNewGroup() }) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(2.dp))
                            Text("分组", color = colors.textPrimary)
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
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        saveStatus = "未保存"
                    },
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text("拓扑标题", style = MaterialTheme.typography.titleMedium, color = colors.textMuted)
                        }
                        inner()
                    },
                    modifier = Modifier.weight(1f),
                )
                PillToggleGroup(
                    options = listOf("canvas" to "画布", "list" to "清单"),
                    selectedKey = viewMode,
                    onSelect = {
                        viewMode = it
                        linkingFromNodeId = null
                    },
                    modifier = Modifier.width(136.dp),
                )
            }

            if (linkingFromNodeId != null && viewMode == "canvas") {
                Surface(
                    color = colors.info.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val prompt = if (linkingFromNodeId.isNullOrEmpty()) {
                            "点击起点设备"
                        } else {
                            val fromName = nodes.firstOrNull { it.id == linkingFromNodeId }?.name ?: "起点"
                            "起点：$fromName · 点击目标设备完成连线"
                        }
                        Text(
                            text = prompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.info,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = { linkingFromNodeId = null }) {
                            Text("取消", color = colors.info)
                        }
                    }
                }
            }

            if (viewMode == "canvas") {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 10.dp),
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(gridSnap, density) {
                                val touchSlop = viewConfiguration.touchSlop
                                awaitPointerEventScope {
                                    while (true) {
                                        val firstDown = awaitPointerEvent(PointerEventPass.Main)
                                        val downChange = firstDown.changes.firstOrNull { it.pressed } ?: continue
                                        val startPos = downChange.position
                                        val startWorld = Offset(
                                            x = (startPos.x - panPx.x) / (density * zoom),
                                            y = (startPos.y - panPx.y) / (density * zoom),
                                        )

                                        var target: DragTarget = DragTarget.Canvas
                                        if (linkingFromNodeId == null) {
                                            val hitNode = hitTestNode(nodes, startWorld.x, startWorld.y)
                                            if (hitNode != null) {
                                                target = DragTarget.Node(hitNode.id)
                                            } else {
                                                val hitGroupHeader = hitTestGroupHeader(groups, startWorld.x, startWorld.y)
                                                if (hitGroupHeader != null) {
                                                    target = DragTarget.Group(hitGroupHeader.id)
                                                }
                                            }
                                        }

                                        var isDragging = false
                                        var multiTouchUsed = false
                                        var undoPushedForDrag = false
                                        var lastCentroid = startPos
                                        var lastSpan = 0f

                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Main)
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) break

                                            if (pressed.size >= 2) {
                                                multiTouchUsed = true
                                                isDragging = true
                                                val p0 = pressed[0].position
                                                val p1 = pressed[1].position
                                                val centroid = Offset((p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)
                                                val span = hypot(p1.x - p0.x, p1.y - p0.y)
                                                if (lastSpan > 0f && span > 0f) {
                                                    val zoomChange = span / lastSpan
                                                    val oldZoom = zoom
                                                    val newZoom = (oldZoom * zoomChange).coerceIn(0.3f, 2.8f)
                                                    val factor = newZoom / oldZoom
                                                    val panDelta = centroid - lastCentroid
                                                    panPx = centroid - (centroid - panPx) * factor + panDelta
                                                    zoom = newZoom
                                                }
                                                lastCentroid = centroid
                                                lastSpan = span
                                                for (c in pressed) {
                                                    if (c.positionChanged()) c.consume()
                                                }
                                            } else if (!multiTouchUsed) {
                                                val ch = pressed[0]
                                                val curPos = ch.position
                                                val totalDist = hypot(curPos.x - startPos.x, curPos.y - startPos.y)
                                                if (!isDragging && totalDist > touchSlop) {
                                                    isDragging = true
                                                }
                                                if (isDragging) {
                                                    val deltaPx = curPos - ch.previousPosition
                                                    when (val t = target) {
                                                        is DragTarget.Node -> {
                                                            if (!undoPushedForDrag) {
                                                                pushUndo()
                                                                undoPushedForDrag = true
                                                                selectedNodeId = t.id
                                                                selectedLinkId = null
                                                                selectedGroupId = null
                                                            }
                                                            val idx = nodes.indexOfFirst { it.id == t.id }
                                                            if (idx >= 0) {
                                                                val n = nodes[idx]
                                                                nodes[idx] = n.copy(
                                                                    x = n.x + deltaPx.x / (density * zoom),
                                                                    y = n.y + deltaPx.y / (density * zoom),
                                                                )
                                                            }
                                                        }
                                                        is DragTarget.Group -> {
                                                            if (!undoPushedForDrag) {
                                                                pushUndo()
                                                                undoPushedForDrag = true
                                                                selectedGroupId = t.id
                                                                selectedNodeId = null
                                                                selectedLinkId = null
                                                            }
                                                            val idx = groups.indexOfFirst { it.id == t.id }
                                                            if (idx >= 0) {
                                                                val g = groups[idx]
                                                                groups[idx] = g.copy(
                                                                    x = g.x + deltaPx.x / (density * zoom),
                                                                    y = g.y + deltaPx.y / (density * zoom),
                                                                )
                                                            }
                                                        }
                                                        DragTarget.Canvas -> {
                                                            panPx += deltaPx
                                                        }
                                                    }
                                                    ch.consume()
                                                }
                                            }
                                        }

                                        if (isDragging) {
                                            if (undoPushedForDrag) {
                                                when (val t = target) {
                                                    is DragTarget.Node -> {
                                                        val idx = nodes.indexOfFirst { it.id == t.id }
                                                        if (idx >= 0) {
                                                            val n = nodes[idx]
                                                            nodes[idx] = n.copy(
                                                                x = snapValue(n.x),
                                                                y = snapValue(n.y),
                                                            )
                                                        }
                                                    }
                                                    is DragTarget.Group -> {
                                                        val idx = groups.indexOfFirst { it.id == t.id }
                                                        if (idx >= 0) {
                                                            val g = groups[idx]
                                                            groups[idx] = g.copy(
                                                                x = snapValue(g.x),
                                                                y = snapValue(g.y),
                                                            )
                                                        }
                                                    }
                                                    DragTarget.Canvas -> Unit
                                                }
                                                commitSave()
                                            }
                                        } else {
                                            // Tap gesture
                                            val hitNode = hitTestNode(nodes, startWorld.x, startWorld.y)
                                            val curLinkFrom = linkingFromNodeId
                                            if (curLinkFrom != null) {
                                                if (hitNode != null) {
                                                    if (curLinkFrom.isEmpty()) {
                                                        linkingFromNodeId = hitNode.id
                                                    } else if (curLinkFrom != hitNode.id) {
                                                        val fromNode = nodes.firstOrNull { it.id == curLinkFrom }
                                                        if (fromNode != null) {
                                                            createLinkBetween(fromNode, hitNode)
                                                        }
                                                        linkingFromNodeId = null
                                                    }
                                                } else {
                                                    linkingFromNodeId = null
                                                }
                                            } else if (hitNode != null) {
                                                if (selectedNodeId == hitNode.id) {
                                                    editingNode = hitNode
                                                } else {
                                                    selectedNodeId = hitNode.id
                                                    selectedLinkId = null
                                                    selectedGroupId = null
                                                }
                                            } else {
                                                val hitLink = hitTestLink(links, nodes, startWorld.x, startWorld.y)
                                                if (hitLink != null) {
                                                    selectedLinkId = hitLink.id
                                                    selectedNodeId = null
                                                    selectedGroupId = null
                                                    editingLink = hitLink
                                                } else {
                                                    val hitGroup = hitTestGroup(groups, startWorld.x, startWorld.y)
                                                    if (hitGroup != null) {
                                                        if (selectedGroupId == hitGroup.id) {
                                                            editingGroup = hitGroup
                                                        } else {
                                                            selectedGroupId = hitGroup.id
                                                            selectedNodeId = null
                                                            selectedLinkId = null
                                                        }
                                                    } else {
                                                        selectedNodeId = null
                                                        selectedLinkId = null
                                                        selectedGroupId = null
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val scale = density * zoom

                            // Subtle dot grid
                            val stepPx = 24f * scale
                            if (stepPx >= 10f) {
                                val dotColor = colors.borderSubtle.copy(alpha = 0.65f)
                                val offsetX = ((panPx.x % stepPx) + stepPx) % stepPx
                                val offsetY = ((panPx.y % stepPx) + stepPx) % stepPx
                                var gx = offsetX
                                while (gx < size.width) {
                                    var gy = offsetY
                                    while (gy < size.height) {
                                        drawCircle(color = dotColor, radius = 1.2f * density, center = Offset(gx, gy))
                                        gy += stepPx
                                    }
                                    gx += stepPx
                                }
                            }

                            // 1. Groups
                            for (g in groups) {
                                val gColor = parseHexColor(g.color, colors.accent)
                                val isSel = g.id == selectedGroupId
                                val gx = g.x.toFloat() * scale + panPx.x
                                val gy = g.y.toFloat() * scale + panPx.y
                                val gw = g.w.toFloat() * scale
                                val gh = g.h.toFloat() * scale

                                drawRoundRect(
                                    color = gColor.copy(alpha = if (isSel) 0.12f else 0.06f),
                                    topLeft = Offset(gx, gy),
                                    size = Size(gw, gh),
                                    cornerRadius = CornerRadius(14f * scale, 14f * scale),
                                )
                                drawRoundRect(
                                    color = if (isSel) gColor else gColor.copy(alpha = 0.45f),
                                    topLeft = Offset(gx, gy),
                                    size = Size(gw, gh),
                                    cornerRadius = CornerRadius(14f * scale, 14f * scale),
                                    style = Stroke(
                                        width = (if (isSel) 2f else 1.2f) * density,
                                        pathEffect = if (isSel) null else PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f),
                                    ),
                                )
                                val groupHeader = listOf(g.title, g.subnet).filter { it.isNotBlank() }.joinToString(" · ")
                                if (groupHeader.isNotBlank()) {
                                    val labelRes = textMeasurer.measure(
                                        text = groupHeader,
                                        style = TextStyle(
                                            color = gColor,
                                            fontSize = (11f * zoom).coerceIn(9f, 15f).sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        constraints = Constraints(maxWidth = max(40, (gw - 16f * scale).toInt())),
                                    )
                                    drawText(labelRes, topLeft = Offset(gx + 10f * scale, gy + 7f * scale))
                                }
                            }

                            // 2. Links
                            for (link in links) {
                                val fromNode = nodes.firstOrNull { it.id == link.from }
                                val toNode = nodes.firstOrNull { it.id == link.to }
                                if (fromNode != null && toNode != null) {
                                    val p1 = portOffsetPx(fromNode, link.fromPort, scale, panPx)
                                    val p2 = portOffsetPx(toNode, link.toPort, scale, panPx)
                                    val lColor = parseHexColor(link.color, colors.accent)
                                    val isSel = link.id == selectedLinkId
                                    val strokeW = (if (isSel) 3.4f else 2.2f) * density
                                    val dash = if (link.dashed) {
                                        PathEffect.dashPathEffect(floatArrayOf(10f * density, 7f * density), 0f)
                                    } else {
                                        null
                                    }

                                    val pts = buildLinkPoints(p1, p2, link.fromPort, link.toPort, link.style)
                                    val path = Path().apply {
                                        moveTo(pts.first().x, pts.first().y)
                                        for (i in 1 until pts.size) {
                                            lineTo(pts[i].x, pts[i].y)
                                        }
                                    }
                                    drawPath(
                                        path = path,
                                        color = lColor,
                                        style = Stroke(width = strokeW, pathEffect = dash),
                                    )
                                    drawCircle(color = lColor, radius = 3.5f * density, center = p1)
                                    drawCircle(color = lColor, radius = 3.5f * density, center = p2)

                                    val badgeText = listOfNotNull(
                                        link.label,
                                        link.bandwidth,
                                        link.vlan.takeIf { it.isNotBlank() }?.let { "VLAN $it" },
                                    ).filter { it.isNotBlank() }.joinToString(" · ")

                                    if (badgeText.isNotBlank()) {
                                        val mid = polylineMidpoint(pts)
                                        val res = textMeasurer.measure(
                                            text = badgeText,
                                            style = TextStyle(
                                                color = lColor,
                                                fontSize = (10f * zoom).coerceIn(8f, 13f).sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val padX = 6f * density
                                        val padY = 2.5f * density
                                        val bw = res.size.width + padX * 2
                                        val bh = res.size.height + padY * 2
                                        drawRoundRect(
                                            color = colors.bgSurface,
                                            topLeft = Offset(mid.x - bw / 2f, mid.y - bh / 2f),
                                            size = Size(bw, bh),
                                            cornerRadius = CornerRadius(6f * density, 6f * density),
                                        )
                                        drawRoundRect(
                                            color = lColor.copy(alpha = 0.45f),
                                            topLeft = Offset(mid.x - bw / 2f, mid.y - bh / 2f),
                                            size = Size(bw, bh),
                                            cornerRadius = CornerRadius(6f * density, 6f * density),
                                            style = Stroke(width = 1f * density),
                                        )
                                        drawText(
                                            res,
                                            topLeft = Offset(mid.x - res.size.width / 2f, mid.y - res.size.height / 2f),
                                        )
                                    }
                                }
                            }

                            // 3. Device Nodes
                            for (n in nodes) {
                                val nColor = parseHexColor(n.color, colors.accent)
                                val isSel = n.id == selectedNodeId || n.id == linkingFromNodeId
                                val nx = n.x.toFloat() * scale + panPx.x
                                val ny = n.y.toFloat() * scale + panPx.y
                                val nw = CARD_W_WORLD * scale
                                val nh = CARD_H_WORLD * scale

                                drawRoundRect(
                                    color = colors.bgSurface,
                                    topLeft = Offset(nx, ny),
                                    size = Size(nw, nh),
                                    cornerRadius = CornerRadius(12f * scale, 12f * scale),
                                )
                                drawRoundRect(
                                    color = if (isSel) nColor else colors.border,
                                    topLeft = Offset(nx, ny),
                                    size = Size(nw, nh),
                                    cornerRadius = CornerRadius(12f * scale, 12f * scale),
                                    style = Stroke(width = (if (isSel) 2.4f else 1.1f) * density),
                                )

                                // Left accent bar
                                drawRoundRect(
                                    color = nColor,
                                    topLeft = Offset(nx + 6f * scale, ny + 10f * scale),
                                    size = Size(3.5f * scale, nh - 20f * scale),
                                    cornerRadius = CornerRadius(2f * scale, 2f * scale),
                                )

                                // Type pill
                                val typeTag = deviceTypeShortTag(n.deviceType)
                                val tagRes = textMeasurer.measure(
                                    text = typeTag,
                                    style = TextStyle(
                                        color = nColor,
                                        fontSize = (9f * zoom).coerceIn(7f, 11f).sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    maxLines = 1,
                                )
                                val tagW = tagRes.size.width + 8f * scale
                                val tagH = tagRes.size.height + 3f * scale
                                drawRoundRect(
                                    color = nColor.copy(alpha = 0.14f),
                                    topLeft = Offset(nx + 15f * scale, ny + 10f * scale),
                                    size = Size(tagW, tagH),
                                    cornerRadius = CornerRadius(5f * scale, 5f * scale),
                                )
                                drawText(
                                    tagRes,
                                    topLeft = Offset(nx + 19f * scale, ny + 11.5f * scale),
                                )

                                // Status dot
                                val statusColor = when (n.status) {
                                    "warn" -> colors.amber
                                    "offline" -> colors.danger
                                    else -> colors.success
                                }
                                drawCircle(
                                    color = statusColor,
                                    radius = 4f * scale,
                                    center = Offset(nx + nw - 14f * scale, ny + 16f * scale),
                                )

                                // Name
                                val textMaxW = max(24, (nw - 30f * scale).toInt())
                                val nameRes = textMeasurer.measure(
                                    text = n.name.ifBlank { deviceTypeLabel(n.deviceType) },
                                    style = TextStyle(
                                        color = colors.textPrimary,
                                        fontSize = (13f * zoom).coerceIn(10f, 16f).sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    constraints = Constraints(maxWidth = textMaxW),
                                )
                                drawText(nameRes, topLeft = Offset(nx + 15f * scale, ny + 30f * scale))

                                // IP / Role subtitle
                                val sub = listOf(n.ip, n.role).filter { it.isNotBlank() }.joinToString(" · ")
                                if (sub.isNotBlank()) {
                                    val subRes = textMeasurer.measure(
                                        text = sub,
                                        style = TextStyle(
                                            color = colors.textSecondary,
                                            fontSize = (10.5f * zoom).coerceIn(8f, 13f).sp,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        constraints = Constraints(maxWidth = textMaxW),
                                    )
                                    drawText(subRes, topLeft = Offset(nx + 15f * scale, ny + 51f * scale))
                                }
                            }
                        }
                    }
                }
            } else {
                // List view: Devices / Links / Groups
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                ) {
                    PillToggleGroup(
                        options = listOf(
                            "nodes" to "设备 (${nodes.size})",
                            "links" to "连线 (${links.size})",
                            "groups" to "分组 (${groups.size})",
                        ),
                        selectedKey = listTab,
                        onSelect = { listTab = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    )

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (listTab) {
                            "nodes" -> {
                                items(nodes, key = { it.id }) { n ->
                                    val nColor = parseHexColor(n.color, colors.accent)
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.card),
                                        color = colors.bgSurface,
                                        border = BorderStroke(1.dp, colors.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(RunNoteRadii.card))
                                            .clickable { editingNode = n },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(RunNoteRadii.xs),
                                                color = nColor.copy(alpha = 0.14f),
                                            ) {
                                                Text(
                                                    text = deviceTypeShortTag(n.deviceType),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = nColor,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = n.name.ifBlank { deviceTypeLabel(n.deviceType) },
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val sub = listOf(deviceTypeLabel(n.deviceType), n.ip, n.role)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" · ")
                                                if (sub.isNotBlank()) {
                                                    Text(
                                                        text = sub,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = colors.textSecondary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .background(
                                                        color = when (n.status) {
                                                            "warn" -> colors.amber
                                                            "offline" -> colors.danger
                                                            else -> colors.success
                                                        },
                                                        shape = CircleShape,
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                            "links" -> {
                                items(links, key = { it.id }) { l ->
                                    val fromName = nodes.firstOrNull { it.id == l.from }?.name ?: l.from
                                    val toName = nodes.firstOrNull { it.id == l.to }?.name ?: l.to
                                    val lColor = parseHexColor(l.color, colors.accent)
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.card),
                                        color = colors.bgSurface,
                                        border = BorderStroke(1.dp, colors.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(RunNoteRadii.card))
                                            .clickable { editingLink = l },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .background(lColor, CircleShape),
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "$fromName ↔ $toName",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                val meta = listOfNotNull(
                                                    l.label,
                                                    l.bandwidth,
                                                    l.vlan.takeIf { it.isNotBlank() }?.let { "VLAN $it" },
                                                    if (l.style == "straight") "直线" else "折线",
                                                ).filter { it.isNotBlank() }.joinToString(" · ")
                                                Text(
                                                    text = meta,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.textSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            else -> {
                                items(groups, key = { it.id }) { g ->
                                    val gColor = parseHexColor(g.color, colors.accent)
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.card),
                                        color = colors.bgSurface,
                                        border = BorderStroke(1.dp, colors.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(RunNoteRadii.card))
                                            .clickable { editingGroup = g },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .background(gColor, CircleShape),
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = g.title.ifBlank { "未命名分组" },
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = colors.textPrimary,
                                                )
                                                val sub = listOf(g.subnet, "${g.w.toInt()}×${g.h.toInt()}")
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" · ")
                                                Text(
                                                    text = sub,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.textSecondary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item { Spacer(Modifier.height(12.dp)) }
                    }
                }
            }
        }
    }

    editingNode?.let { target ->
        NodeEditDialog(
            node = target,
            onDismiss = { editingNode = null },
            onStartLink = {
                editingNode = null
                viewMode = "canvas"
                linkingFromNodeId = target.id
            },
            onDuplicate = {
                pushUndo()
                val copy = target.copy(
                    id = "dev_${UUID.randomUUID().toString().take(8)}",
                    name = "${target.name} 副本",
                    x = snapValue(target.x + 32.0),
                    y = snapValue(target.y + 32.0),
                )
                nodes.add(copy)
                selectedNodeId = copy.id
                editingNode = null
                commitSave()
            },
            onDelete = {
                pushUndo()
                nodes.removeAll { it.id == target.id }
                links.removeAll { it.from == target.id || it.to == target.id }
                if (selectedNodeId == target.id) selectedNodeId = null
                editingNode = null
                commitSave()
            },
            onSave = { updated ->
                pushUndo()
                val idx = nodes.indexOfFirst { it.id == updated.id }
                if (idx >= 0) {
                    nodes[idx] = updated
                }
                editingNode = null
                commitSave()
            },
        )
    }

    editingLink?.let { target ->
        val fromName = nodes.firstOrNull { it.id == target.from }?.name ?: target.from
        val toName = nodes.firstOrNull { it.id == target.to }?.name ?: target.to
        LinkEditDialog(
            link = target,
            fromName = fromName,
            toName = toName,
            onDismiss = { editingLink = null },
            onDelete = {
                pushUndo()
                links.removeAll { it.id == target.id }
                if (selectedLinkId == target.id) selectedLinkId = null
                editingLink = null
                commitSave()
            },
            onSave = { updated ->
                pushUndo()
                val idx = links.indexOfFirst { it.id == updated.id }
                if (idx >= 0) {
                    links[idx] = updated
                }
                editingLink = null
                commitSave()
            },
        )
    }

    editingGroup?.let { target ->
        GroupEditDialog(
            group = target,
            onDismiss = { editingGroup = null },
            onDelete = {
                pushUndo()
                groups.removeAll { it.id == target.id }
                if (selectedGroupId == target.id) selectedGroupId = null
                editingGroup = null
                commitSave()
            },
            onSave = { updated ->
                pushUndo()
                val idx = groups.indexOfFirst { it.id == updated.id }
                if (idx >= 0) {
                    groups[idx] = updated
                }
                editingGroup = null
                commitSave()
            },
        )
    }

    if (showNewLinkDialog) {
        NewLinkDialog(
            nodes = nodes,
            onDismiss = { showNewLinkDialog = false },
            onCreate = { fromNode, toNode ->
                createLinkBetween(fromNode, toNode)
                showNewLinkDialog = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeEditDialog(
    node: TopologyNode,
    onDismiss: () -> Unit,
    onStartLink: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TopologyNode) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var name by remember(node.id) { mutableStateOf(node.name) }
    var deviceType by remember(node.id) { mutableStateOf(node.deviceType) }
    var ip by remember(node.id) { mutableStateOf(node.ip) }
    var mac by remember(node.id) { mutableStateOf(node.mac) }
    var role by remember(node.id) { mutableStateOf(node.role) }
    var status by remember(node.id) { mutableStateOf(node.status) }
    var notes by remember(node.id) { mutableStateOf(node.notes) }
    var colorHex by remember(node.id) { mutableStateOf(node.color) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("编辑设备", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("设备类型", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (spec in DEVICE_TYPES) {
                        FilterChip(
                            selected = deviceType == spec.id,
                            onClick = { deviceType = spec.id },
                            label = { Text(spec.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accentSoft,
                                selectedLabelColor = colors.accent,
                            ),
                        )
                    }
                }
                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it },
                    label = { Text("IP 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = mac,
                    onValueChange = { mac = it },
                    label = { Text("MAC 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = role,
                    onValueChange = { role = it },
                    label = { Text("角色 / 用途") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("状态", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (st in listOf("online", "warn", "offline")) {
                        FilterChip(
                            selected = status == st,
                            onClick = { status = st },
                            label = { Text(statusLabel(st)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("备注") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                MorandiColorRow(
                    selectedHex = colorHex,
                    onSelectHex = { colorHex = it },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onStartLink, modifier = Modifier.weight(1f)) {
                        Text("发起连线")
                    }
                    OutlinedButton(onClick = onDuplicate, modifier = Modifier.weight(1f)) {
                        Text("复制")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        node.copy(
                            name = name.trim().ifBlank { deviceTypeLabel(deviceType) },
                            deviceType = deviceType,
                            ip = ip.trim(),
                            mac = mac.trim(),
                            role = role.trim(),
                            status = status,
                            notes = notes.trim(),
                            color = colorHex,
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("保存", color = colors.onAccent)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = colors.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        },
    )
}

@Composable
private fun LinkEditDialog(
    link: TopologyLink,
    fromName: String,
    toName: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TopologyLink) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var label by remember(link.id) { mutableStateOf(link.label) }
    var bandwidth by remember(link.id) { mutableStateOf(link.bandwidth) }
    var vlan by remember(link.id) { mutableStateOf(link.vlan) }
    var style by remember(link.id) { mutableStateOf(link.style) }
    var dashed by remember(link.id) { mutableStateOf(link.dashed) }
    var colorHex by remember(link.id) { mutableStateOf(link.color) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("编辑连线", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("$fromName ↔ $toName", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("标签") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = bandwidth,
                    onValueChange = { bandwidth = it },
                    label = { Text("带宽") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (bw in listOf("1G", "2.5G", "10G")) {
                        FilterChip(
                            selected = bandwidth == bw,
                            onClick = { bandwidth = bw },
                            label = { Text(bw) },
                        )
                    }
                }
                OutlinedTextField(
                    value = vlan,
                    onValueChange = { vlan = it },
                    label = { Text("VLAN") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = style != "straight",
                        onClick = { style = "orthogonal" },
                        label = { Text("折线") },
                    )
                    FilterChip(
                        selected = style == "straight",
                        onClick = { style = "straight" },
                        label = { Text("直线") },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("虚线", color = colors.textPrimary)
                    Switch(checked = dashed, onCheckedChange = { dashed = it })
                }
                MorandiColorRow(
                    selectedHex = colorHex,
                    onSelectHex = { colorHex = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        link.copy(
                            label = label.trim(),
                            bandwidth = bandwidth.trim(),
                            vlan = vlan.trim(),
                            style = style,
                            dashed = dashed,
                            color = colorHex,
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("保存", color = colors.onAccent)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = colors.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        },
    )
}

@Composable
private fun GroupEditDialog(
    group: TopologyGroup,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TopologyGroup) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var title by remember(group.id) { mutableStateOf(group.title) }
    var subnet by remember(group.id) { mutableStateOf(group.subnet) }
    var widthStr by remember(group.id) { mutableStateOf(group.w.toInt().toString()) }
    var heightStr by remember(group.id) { mutableStateOf(group.h.toInt().toString()) }
    var colorHex by remember(group.id) { mutableStateOf(group.color) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("编辑分组", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("分组名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subnet,
                    onValueChange = { subnet = it },
                    label = { Text("子网 CIDR") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = widthStr,
                        onValueChange = { widthStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("宽") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = heightStr,
                        onValueChange = { heightStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("高") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                MorandiColorRow(
                    selectedHex = colorHex,
                    onSelectHex = { colorHex = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val w = widthStr.toDoubleOrNull()?.coerceIn(160.0, 2000.0) ?: group.w
                    val h = heightStr.toDoubleOrNull()?.coerceIn(120.0, 2000.0) ?: group.h
                    onSave(
                        group.copy(
                            title = title.trim().ifBlank { "未命名分组" },
                            subnet = subnet.trim(),
                            w = w,
                            h = h,
                            color = colorHex,
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("保存", color = colors.onAccent)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = colors.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        },
    )
}

@Composable
private fun NewLinkDialog(
    nodes: List<TopologyNode>,
    onDismiss: () -> Unit,
    onCreate: (TopologyNode, TopologyNode) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var fromId by remember { mutableStateOf(nodes.firstOrNull()?.id.orEmpty()) }
    var toId by remember { mutableStateOf(nodes.getOrNull(1)?.id.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("新建连线", color = colors.textPrimary) },
        text = {
            if (nodes.size < 2) {
                Text("至少需要 2 台设备才能建立连线", color = colors.textSecondary)
            } else {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("起点设备", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (n in nodes) {
                            FilterChip(
                                selected = fromId == n.id,
                                onClick = { fromId = n.id },
                                label = { Text(n.name.ifBlank { n.id }) },
                            )
                        }
                    }
                    Text("终点设备", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (n in nodes) {
                            FilterChip(
                                selected = toId == n.id,
                                onClick = { toId = n.id },
                                label = { Text(n.name.ifBlank { n.id }) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val fromNode = nodes.firstOrNull { it.id == fromId }
            val toNode = nodes.firstOrNull { it.id == toId }
            Button(
                enabled = fromNode != null && toNode != null && fromNode.id != toNode.id,
                onClick = {
                    if (fromNode != null && toNode != null) {
                        onCreate(fromNode, toNode)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("创建", color = colors.onAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

private fun hitTestNode(nodes: List<TopologyNode>, wx: Float, wy: Float): TopologyNode? {
    for (i in nodes.indices.reversed()) {
        val n = nodes[i]
        val nx = n.x.toFloat()
        val ny = n.y.toFloat()
        if (wx in nx..(nx + CARD_W_WORLD) && wy in ny..(ny + CARD_H_WORLD)) {
            return n
        }
    }
    return null
}

private fun hitTestGroupHeader(groups: List<TopologyGroup>, wx: Float, wy: Float): TopologyGroup? {
    for (i in groups.indices.reversed()) {
        val g = groups[i]
        val gx = g.x.toFloat()
        val gy = g.y.toFloat()
        val gw = g.w.toFloat()
        if (wx in gx..(gx + gw) && wy in gy..(gy + GROUP_HEADER_WORLD)) {
            return g
        }
    }
    return null
}

private fun hitTestGroup(groups: List<TopologyGroup>, wx: Float, wy: Float): TopologyGroup? {
    for (i in groups.indices.reversed()) {
        val g = groups[i]
        val gx = g.x.toFloat()
        val gy = g.y.toFloat()
        val gw = g.w.toFloat()
        val gh = g.h.toFloat()
        if (wx in gx..(gx + gw) && wy in gy..(gy + gh)) {
            return g
        }
    }
    return null
}

private fun hitTestLink(
    links: List<TopologyLink>,
    nodes: List<TopologyNode>,
    wx: Float,
    wy: Float,
): TopologyLink? {
    val tapPoint = Offset(wx, wy)
    val threshold = 14f
    for (i in links.indices.reversed()) {
        val link = links[i]
        val fromNode = nodes.firstOrNull { it.id == link.from }
        val toNode = nodes.firstOrNull { it.id == link.to }
        if (fromNode != null && toNode != null) {
            val p1 = portOffsetWorld(fromNode, link.fromPort)
            val p2 = portOffsetWorld(toNode, link.toPort)
            val pts = buildLinkPoints(p1, p2, link.fromPort, link.toPort, link.style)
            for (j in 0 until pts.size - 1) {
                if (pointToSegmentDist(tapPoint, pts[j], pts[j + 1]) <= threshold) {
                    return link
                }
            }
        }
    }
    return null
}

private fun pointToSegmentDist(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 0.0001f) return hypot(p.x - a.x, p.y - a.y)
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * dx
    val projY = a.y + t * dy
    return hypot(p.x - projX, p.y - projY)
}

private fun chooseBestPorts(from: TopologyNode, to: TopologyNode): Pair<String, String> {
    val dx = to.x - from.x
    val dy = to.y - from.y
    return if (abs(dx) >= abs(dy)) {
        if (dx >= 0.0) "right" to "left" else "left" to "right"
    } else {
        if (dy >= 0.0) "bottom" to "top" else "top" to "bottom"
    }
}

private fun portOffsetWorld(node: TopologyNode, port: String): Offset {
    val nx = node.x.toFloat()
    val ny = node.y.toFloat()
    return when (port) {
        "top" -> Offset(nx + CARD_W_WORLD / 2f, ny)
        "bottom" -> Offset(nx + CARD_W_WORLD / 2f, ny + CARD_H_WORLD)
        "left" -> Offset(nx, ny + CARD_H_WORLD / 2f)
        else -> Offset(nx + CARD_W_WORLD, ny + CARD_H_WORLD / 2f)
    }
}

private fun portOffsetPx(node: TopologyNode, port: String, scale: Float, panPx: Offset): Offset {
    val w = portOffsetWorld(node, port)
    return Offset(w.x * scale + panPx.x, w.y * scale + panPx.y)
}

private fun buildLinkPoints(
    p1: Offset,
    p2: Offset,
    fromPort: String,
    toPort: String,
    style: String,
): List<Offset> {
    if (style == "straight") return listOf(p1, p2)
    val fromHoriz = fromPort == "left" || fromPort == "right"
    val toHoriz = toPort == "left" || toPort == "right"
    return when {
        fromHoriz && toHoriz -> {
            val midX = (p1.x + p2.x) / 2f
            listOf(p1, Offset(midX, p1.y), Offset(midX, p2.y), p2)
        }
        !fromHoriz && !toHoriz -> {
            val midY = (p1.y + p2.y) / 2f
            listOf(p1, Offset(p1.x, midY), Offset(p2.x, midY), p2)
        }
        fromHoriz -> listOf(p1, Offset(p2.x, p1.y), p2)
        else -> listOf(p1, Offset(p1.x, p2.y), p2)
    }
}

private fun polylineMidpoint(pts: List<Offset>): Offset {
    if (pts.isEmpty()) return Offset.Zero
    if (pts.size == 1) return pts[0]
    var totalLen = 0f
    for (i in 0 until pts.size - 1) {
        totalLen += hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y)
    }
    var target = totalLen / 2f
    for (i in 0 until pts.size - 1) {
        val segLen = hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y)
        if (segLen >= target && segLen > 0f) {
            val ratio = target / segLen
            return Offset(
                x = pts[i].x + (pts[i + 1].x - pts[i].x) * ratio,
                y = pts[i].y + (pts[i + 1].y - pts[i].y) * ratio,
            )
        }
        target -= segLen
    }
    return pts.last()
}
