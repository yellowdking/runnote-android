package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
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
import com.yellowdking.runnote.data.LanDevice
import com.yellowdking.runnote.data.LanScanner
import com.yellowdking.runnote.data.LanSubnetInfo
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.ProbeResult
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put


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
    data class GroupResize(val id: String) : DragTarget()
}


@OptIn(ExperimentalLayoutApi::class)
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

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

    val liveLatencies = remember(note.id) { mutableStateMapOf<String, ProbeResult>() }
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
    var showDevicePicker by remember { mutableStateOf(false) }
    var showScanDialog by remember { mutableStateOf(false) }
    var showTemplateDialog by remember { mutableStateOf(false) }
    var showProbeReport by remember { mutableStateOf(false) }
    var isProbing by remember { mutableStateOf(false) }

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
        val fitZoom = min(availDpW / bboxW, availDpH / bboxH).coerceIn(0.35f, 1.45f)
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

    fun addDeviceOfType(typeId: String) {
        pushUndo()
        val spec = deviceTypeSpec(typeId)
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
        val ipOctet = (10 + idx).coerceAtMost(254)
        val newNode = TopologyNode(
            id = "dev_${UUID.randomUUID().toString().take(8)}",
            deviceType = spec.id,
            name = "${spec.label} ${idx + 1}",
            ip = if (spec.id == "cloud") "" else "192.168.1.$ipOctet",
            role = spec.defaultRole,
            status = "online",
            x = snapValue(centerWorldX.toDouble()),
            y = snapValue(centerWorldY.toDouble()),
            color = spec.defaultColor,
        )
        nodes.add(newNode)
        selectedNodeId = newNode.id
        selectedLinkId = null
        selectedGroupId = null
        commitSave()
    }

    fun addNewGroup() {
        pushUndo()
        val idx = groups.size
        val gx = snapValue(32.0 + (idx % 2) * 64.0)
        val gy = snapValue(32.0 + idx * 64.0)
        val newGroup = TopologyGroup(
            id = "grp_${UUID.randomUUID().toString().take(8)}",
            title = "子网分组 ${idx + 1}",
            subnet = "192.168.${idx + 1}.0/24",
            x = gx,
            y = gy,
            w = 384.0,
            h = 224.0,
            color = "#4B8B78",
        )
        groups.add(newGroup)
        selectedGroupId = newGroup.id
        selectedNodeId = null
        selectedLinkId = null
        commitSave()
        editingGroup = newGroup
    }

    fun autoArrangeHierarchy() {
        if (nodes.isEmpty()) return
        pushUndo()
        val tiers = listOf(0, 1, 2, 3)
        val stepX = 216.0
        val stepY = 128.0
        var curY = 64.0
        for (tier in tiers) {
            val tierIndices = nodes.indices.filter { hierarchyTier(nodes[it].deviceType) == tier }
            if (tierIndices.isNotEmpty()) {
                val cols = min(3, tierIndices.size)
                val totalW = (cols - 1) * stepX + CARD_W_WORLD
                val startX = 240.0 - totalW / 2.0
                for ((pos, nodeIdx) in tierIndices.withIndex()) {
                    val col = pos % cols
                    val row = pos / cols
                    val n = nodes[nodeIdx]
                    nodes[nodeIdx] = n.copy(
                        x = snapValue(startX + col * stepX),
                        y = snapValue(curY + row * stepY),
                    )
                }
                val rowsUsed = (tierIndices.size + cols - 1) / cols
                curY += rowsUsed * stepY
            }
        }
        // Re-optimize link ports after layout
        for (i in links.indices) {
            val l = links[i]
            val fromN = nodes.firstOrNull { it.id == l.from }
            val toN = nodes.firstOrNull { it.id == l.to }
            if (fromN != null && toN != null) {
                val (fp, tp) = chooseBestPorts(fromN, toN)
                links[i] = l.copy(fromPort = fp, toPort = tp)
            }
        }
        commitSave(statusMsg = "已分层整理")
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

    fun runOnlineProbe() {
        val targetIps = nodes.map { it.ip.trim() }.filter { it.isNotEmpty() }.distinct()
        showProbeReport = true
        if (targetIps.isEmpty()) {
            saveStatus = "暂无可检测 IP"
            return
        }
        isProbing = true
        saveStatus = "检测中…"
        scope.launch {
            val results = LanScanner.probeDevices(targetIps, context)
            var onlineCount = 0
            for (i in nodes.indices) {
                val n = nodes[i]
                val ip = n.ip.trim()
                val res = results[ip]
                if (res != null) {
                    liveLatencies[ip] = res
                    val nextStatus = when {
                        !res.online -> "offline"
                        res.latencyMs > 120 -> "warn"
                        else -> "online"
                    }
                    if (res.online) onlineCount++
                    if (n.status != nextStatus) {
                        nodes[i] = n.copy(status = nextStatus)
                    }
                }
            }
            isProbing = false
            commitSave(statusMsg = "在线 $onlineCount/${targetIps.size}")
        }
    }

    fun importScannedDevices(subnet: LanSubnetInfo, selected: List<LanDevice>) {
        if (selected.isEmpty()) return
        pushUndo()
        // Ensure subnet group exists
        val existingGrpIdx = groups.indexOfFirst { it.subnet == subnet.cidr }
        val cols = min(3, max(1, selected.size))
        val groupW = max(384.0, cols * 216.0 + 48.0)
        val nonGw = selected.filter { !it.isGateway }
        val rows = 1 + ((nonGw.size + cols - 1) / cols)
        val groupH = max(224.0, rows * 128.0 + 72.0)

        if (existingGrpIdx < 0) {
            groups.add(
                TopologyGroup(
                    id = "grp_${UUID.randomUUID().toString().take(8)}",
                    title = "局域网",
                    subnet = subnet.cidr,
                    x = 32.0,
                    y = 32.0,
                    w = groupW,
                    h = groupH,
                    color = "#4B8B78",
                )
            )
        }

        val gwDev = selected.firstOrNull { it.isGateway } ?: selected.first()
        var gwNodeId = nodes.firstOrNull { it.ip == gwDev.ip }?.id
        val gwX = snapValue(32.0 + groupW / 2.0 - CARD_W_WORLD / 2.0)
        val gwY = snapValue(80.0)

        if (gwNodeId == null) {
            gwNodeId = "dev_${UUID.randomUUID().toString().take(8)}"
            nodes.add(
                TopologyNode(
                    id = gwNodeId,
                    deviceType = gwDev.deviceType,
                    name = gwDev.name,
                    ip = gwDev.ip,
                    role = gwDev.role,
                    status = "online",
                    x = gwX,
                    y = gwY,
                    color = deviceTypeSpec(gwDev.deviceType).defaultColor,
                )
            )
        }
        liveLatencies[gwDev.ip] = ProbeResult(gwDev.ip, true, gwDev.latencyMs, gwDev.openPorts)

        val others = selected.filter { it.ip != gwDev.ip }
        for ((idx, dev) in others.withIndex()) {
            val col = idx % cols
            val row = idx / cols
            val nx = snapValue(56.0 + col * 216.0)
            val ny = snapValue(208.0 + row * 128.0)
            var nodeId = nodes.firstOrNull { it.ip == dev.ip }?.id
            if (nodeId == null) {
                nodeId = "dev_${UUID.randomUUID().toString().take(8)}"
                nodes.add(
                    TopologyNode(
                        id = nodeId,
                        deviceType = dev.deviceType,
                        name = dev.name,
                        ip = dev.ip,
                        role = dev.role,
                        status = "online",
                        x = nx,
                        y = ny,
                        color = deviceTypeSpec(dev.deviceType).defaultColor,
                    )
                )
            }
            liveLatencies[dev.ip] = ProbeResult(dev.ip, true, dev.latencyMs, dev.openPorts)
            val alreadyLinked = links.any {
                (it.from == gwNodeId && it.to == nodeId) || (it.from == nodeId && it.to == gwNodeId)
            }
            if (!alreadyLinked) {
                val gwNode = nodes.first { it.id == gwNodeId }
                val childNode = nodes.first { it.id == nodeId }
                val (fp, tp) = chooseBestPorts(gwNode, childNode)
                links.add(
                    TopologyLink(
                        id = "lnk_${UUID.randomUUID().toString().take(8)}",
                        from = gwNodeId,
                        fromPort = fp,
                        to = nodeId,
                        toPort = tp,
                        style = "orthogonal",
                        bandwidth = "1G",
                        color = gwNode.color,
                    )
                )
            }
        }
        commitSave(statusMsg = "已导入 ${selected.size} 台")
        fitToCanvas()
    }

    fun applyTemplate(tpl: TopologyTemplate) {
        pushUndo()
        groups.clear()
        groups.addAll(tpl.groups)
        nodes.clear()
        nodes.addAll(tpl.nodes)
        links.clear()
        links.addAll(tpl.links)
        selectedNodeId = null
        selectedLinkId = null
        selectedGroupId = null
        liveLatencies.clear()
        commitSave(statusMsg = "已套用模板")
        fitToCanvas()
    }

    val latestNodes by rememberUpdatedState(nodes.toList())
    val latestGroups by rememberUpdatedState(groups.toList())
    val latestLinks by rememberUpdatedState(links.toList())
    val latestGridSnap by rememberUpdatedState(gridSnap)
    val latestLinkingFrom by rememberUpdatedState(linkingFromNodeId)
    val latestSelectedNodeId by rememberUpdatedState(selectedNodeId)
    val latestSelectedGroupId by rememberUpdatedState(selectedGroupId)
    val latestZoom by rememberUpdatedState(zoom)
    val latestPanPx by rememberUpdatedState(panPx)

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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.sheet),
                    color = colors.bgSurface,
                    shadowElevation = 4.dp,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (viewMode == "canvas" && selectedNode != null && linkingFromNodeId == null) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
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
                                IconButton(onClick = { autoArrangeHierarchy() }) {
                                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = "分层整理", tint = colors.textSecondary)
                                }
                            }
                            TextButton(onClick = { showScanDialog = true }) {
                                Icon(Icons.Rounded.Radar, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("扫描", color = colors.textPrimary)
                            }
                            TextButton(
                                enabled = !isProbing,
                                onClick = { runOnlineProbe() },
                            ) {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, tint = colors.info, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(2.dp))
                                Text(if (isProbing) "检测中" else "检测", color = colors.textPrimary)
                            }
                            TextButton(onClick = { showTemplateDialog = true }) {
                                Icon(Icons.Rounded.Dashboard, contentDescription = null, tint = colors.amber, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("模板", color = colors.textPrimary)
                            }
                            TextButton(onClick = { showDevicePicker = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("设备", color = colors.textPrimary)
                            }
                            TextButton(onClick = {
                                if (viewMode == "list") {
                                    showNewLinkDialog = true
                                } else {
                                    linkingFromNodeId = if (linkingFromNodeId != null) null else ""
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
                        .padding(horizontal = 12.dp),
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(density) {
                                val touchSlop = viewConfiguration.touchSlop
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val startPos = down.position
                                    val curZoom = latestZoom
                                    val curPan = latestPanPx
                                    val startWorld = Offset(
                                        x = (startPos.x - curPan.x) / (density * curZoom),
                                        y = (startPos.y - curPan.y) / (density * curZoom),
                                    )

                                    var target: DragTarget = DragTarget.Canvas
                                    if (latestLinkingFrom == null) {
                                        val selGrp = latestSelectedGroupId?.let { id ->
                                            latestGroups.firstOrNull { it.id == id }
                                        }
                                        if (selGrp != null && hitTestGroupResizeHandle(selGrp, startWorld.x, startWorld.y)) {
                                            target = DragTarget.GroupResize(selGrp.id)
                                        } else {
                                            val hitNode = hitTestNode(latestNodes, startWorld.x, startWorld.y)
                                            if (hitNode != null) {
                                                target = DragTarget.Node(hitNode.id)
                                            } else {
                                                val hitGrpHdr = hitTestGroupHeader(latestGroups, startWorld.x, startWorld.y)
                                                if (hitGrpHdr != null) {
                                                    target = DragTarget.Group(hitGrpHdr.id)
                                                }
                                            }
                                        }
                                    }

                                    var isDragging = false
                                    var multiTouchUsed = false
                                    var undoPushedForDrag = false
                                    var lastCentroid = startPos
                                    var lastSpan = 0f

                                    while (true) {
                                        val event = awaitPointerEvent()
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
                                                val z = zoom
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
                                                                x = n.x + deltaPx.x / (density * z),
                                                                y = n.y + deltaPx.y / (density * z),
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
                                                                x = g.x + deltaPx.x / (density * z),
                                                                y = g.y + deltaPx.y / (density * z),
                                                            )
                                                        }
                                                    }
                                                    is DragTarget.GroupResize -> {
                                                        if (!undoPushedForDrag) {
                                                            pushUndo()
                                                            undoPushedForDrag = true
                                                        }
                                                        val idx = groups.indexOfFirst { it.id == t.id }
                                                        if (idx >= 0) {
                                                            val g = groups[idx]
                                                            groups[idx] = g.copy(
                                                                w = (g.w + deltaPx.x / (density * z)).coerceIn(160.0, 2000.0),
                                                                h = (g.h + deltaPx.y / (density * z)).coerceIn(120.0, 2000.0),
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
                                                    if (idx >= 0 && latestGridSnap) {
                                                        val n = nodes[idx]
                                                        nodes[idx] = n.copy(x = snapValue(n.x), y = snapValue(n.y))
                                                    }
                                                }
                                                is DragTarget.Group -> {
                                                    val idx = groups.indexOfFirst { it.id == t.id }
                                                    if (idx >= 0 && latestGridSnap) {
                                                        val g = groups[idx]
                                                        groups[idx] = g.copy(x = snapValue(g.x), y = snapValue(g.y))
                                                    }
                                                }
                                                is DragTarget.GroupResize -> {
                                                    val idx = groups.indexOfFirst { it.id == t.id }
                                                    if (idx >= 0 && latestGridSnap) {
                                                        val g = groups[idx]
                                                        groups[idx] = g.copy(
                                                            w = snapValue(g.w).coerceAtLeast(160.0),
                                                            h = snapValue(g.h).coerceAtLeast(120.0),
                                                        )
                                                    }
                                                }
                                                DragTarget.Canvas -> Unit
                                            }
                                            commitSave()
                                        }
                                    } else {
                                        val hitNode = hitTestNode(latestNodes, startWorld.x, startWorld.y)
                                        val curLinkFrom = latestLinkingFrom
                                        if (curLinkFrom != null) {
                                            if (hitNode != null) {
                                                if (curLinkFrom.isEmpty()) {
                                                    linkingFromNodeId = hitNode.id
                                                } else if (curLinkFrom != hitNode.id) {
                                                    val fromNode = latestNodes.firstOrNull { it.id == curLinkFrom }
                                                    if (fromNode != null) {
                                                        createLinkBetween(fromNode, hitNode)
                                                    }
                                                    linkingFromNodeId = null
                                                }
                                            } else {
                                                linkingFromNodeId = null
                                            }
                                        } else if (hitNode != null) {
                                            if (latestSelectedNodeId == hitNode.id) {
                                                editingNode = hitNode
                                            } else {
                                                selectedNodeId = hitNode.id
                                                selectedLinkId = null
                                                selectedGroupId = null
                                            }
                                        } else {
                                            val hitLink = hitTestLink(latestLinks, latestNodes, startWorld.x, startWorld.y)
                                            if (hitLink != null) {
                                                selectedLinkId = hitLink.id
                                                selectedNodeId = null
                                                selectedGroupId = null
                                                editingLink = hitLink
                                            } else {
                                                val hitGroup = hitTestGroup(latestGroups, startWorld.x, startWorld.y)
                                                if (hitGroup != null) {
                                                    if (latestSelectedGroupId == hitGroup.id) {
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

                                if (isSel) {
                                    val hSize = 10f * scale
                                    drawRoundRect(
                                        color = gColor,
                                        topLeft = Offset(gx + gw - hSize - 3f * scale, gy + gh - hSize - 3f * scale),
                                        size = Size(hSize, hSize),
                                        cornerRadius = CornerRadius(3f * scale, 3f * scale),
                                    )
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

                                // Vector device icon badge
                                val iconBoxSize = 20f * scale
                                val iconCx = nx + 24f * scale
                                val iconCy = ny + 19f * scale
                                drawRoundRect(
                                    color = nColor.copy(alpha = 0.12f),
                                    topLeft = Offset(iconCx - iconBoxSize / 2f, iconCy - iconBoxSize / 2f),
                                    size = Size(iconBoxSize, iconBoxSize),
                                    cornerRadius = CornerRadius(6f * scale, 6f * scale),
                                )
                                drawDeviceVectorIcon(
                                    deviceType = n.deviceType,
                                    center = Offset(iconCx, iconCy),
                                    sizePx = 13f * scale,
                                    color = nColor,
                                    strokeW = 1.5f * scale,
                                )

                                // Type label next to icon
                                val typeRes = textMeasurer.measure(
                                    text = deviceTypeLabel(n.deviceType),
                                    style = TextStyle(
                                        color = colors.textMuted,
                                        fontSize = (9.5f * zoom).coerceIn(7.5f, 12f).sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                )
                                drawText(typeRes, topLeft = Offset(nx + 38f * scale, ny + 13f * scale))

                                // Live latency / status badge
                                val statusColor = when (n.status) {
                                    "warn" -> colors.amber
                                    "offline" -> colors.danger
                                    else -> colors.success
                                }
                                val probe = liveLatencies[n.ip.trim()]
                                if (probe != null) {
                                    val latText = if (probe.online) "${probe.latencyMs}ms" else "离线"
                                    val latRes = textMeasurer.measure(
                                        text = latText,
                                        style = TextStyle(
                                            color = statusColor,
                                            fontSize = (8.5f * zoom).coerceIn(7f, 11f).sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        maxLines = 1,
                                    )
                                    drawText(
                                        latRes,
                                        topLeft = Offset(nx + nw - 22f * scale - latRes.size.width, ny + 12.5f * scale),
                                    )
                                }
                                drawCircle(
                                    color = statusColor,
                                    radius = 4f * scale,
                                    center = Offset(nx + nw - 13f * scale, ny + 18f * scale),
                                )

                                // Name
                                val textMaxW = max(24, (nw - 28f * scale).toInt())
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
                                drawText(nameRes, topLeft = Offset(nx + 14f * scale, ny + 33f * scale))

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
                                    drawText(subRes, topLeft = Offset(nx + 14f * scale, ny + 54f * scale))
                                }

                                // Connection anchor dots when selected or linking
                                if (isSel || linkingFromNodeId != null) {
                                    val portNames = listOf("top", "right", "bottom", "left")
                                    for (pName in portNames) {
                                        val pt = portOffsetPx(n, pName, scale, panPx)
                                        drawCircle(color = colors.bgSurface, radius = 4.5f * density, center = pt)
                                        drawCircle(color = nColor, radius = 3.2f * density, center = pt)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // List view: Devices / Links / Groups
                TopologyListView(
                    nodes = nodes,
                    links = links,
                    groups = groups,
                    liveLatencies = liveLatencies,
                    listTab = listTab,
                    onSelectTab = { listTab = it },
                    onEditNode = { editingNode = it },
                    onEditLink = { editingLink = it },
                    onEditGroup = { editingGroup = it },
                )
            }
        }
    }

    if (showDevicePicker) {
        DeviceLibraryDialog(
            onDismiss = { showDevicePicker = false },
            onSelectType = { typeId ->
                showDevicePicker = false
                addDeviceOfType(typeId)
            },
        )
    }

    if (showScanDialog) {
        LanScanDialog(
            context = context,
            onDismiss = { showScanDialog = false },
            onImport = { subnet, selected ->
                showScanDialog = false
                importScannedDevices(subnet, selected)
            },
        )
    }

    if (showTemplateDialog) {
        TemplatePickerDialog(
            onDismiss = { showTemplateDialog = false },
            onSelectTemplate = { tpl ->
                showTemplateDialog = false
                applyTemplate(tpl)
            },
        )
    }

    if (showProbeReport) {
        ProbeReportDialog(
            nodes = nodes.toList(),
            results = liveLatencies.toMap(),
            probing = isProbing,
            onDismiss = { showProbeReport = false },
            onReprobe = { runOnlineProbe() },
            onSelectNode = { n ->
                showProbeReport = false
                editingNode = n
            },
        )
    }

    editingNode?.let { target ->
        NodeEditDialog(
            node = target,
            context = context,
            onDismiss = { editingNode = null },
            onProbeResult = { probedIp, res ->
                liveLatencies[probedIp] = res
            },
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
