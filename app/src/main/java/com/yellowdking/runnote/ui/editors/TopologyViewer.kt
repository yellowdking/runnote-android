package com.yellowdking.runnote.ui.editors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.core.links.NoteLinkRef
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
import com.yellowdking.runnote.ui.theme.LocalNotifyUserActivity
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private data class TopologySnapshot(
    val groups: List<TopologyGroup>,
    val nodes: List<TopologyNode>,
    val links: List<TopologyLink>,
    val gridSnap: Boolean,
    val showGrid: Boolean,
    val nodeLinks: Map<String, List<NoteLinkRef>> = emptyMap(),
)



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
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasPendingChanges by remember(note.id) { mutableStateOf(false) }
    var hasViewportChanges by remember(note.id) { mutableStateOf(false) }
    var viewportTick by remember(note.id) { mutableIntStateOf(0) }
    var viewMode by remember(note.id) { mutableStateOf("canvas") }
    var listTab by remember { mutableStateOf("nodes") }

    var gridSnap by remember(note.id) {
        mutableStateOf(note.content["gridSnap"]?.jsonPrimitive?.booleanOrNull ?: true)
    }
    var showGrid by remember(note.id) {
        mutableStateOf(note.content["showGrid"]?.jsonPrimitive?.booleanOrNull ?: true)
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
    val nodeLinksMap = remember(note.id) {
        mutableStateMapOf<String, List<NoteLinkRef>>().apply {
            putAll(NoteLinkGraphEngine.parseNodeLinksMap(note.content))
        }
    }

    val liveLatencies = remember(note.id) { mutableStateMapOf<String, ProbeResult>() }
    val undoStack = remember(note.id) { mutableStateListOf<TopologySnapshot>() }
    val redoStack = remember(note.id) { mutableStateListOf<TopologySnapshot>() }

    val savedViewport = remember(note.id) {
        val vp = note.content["viewport"] as? JsonObject
        val vx = vp?.get("x")?.jsonPrimitive?.doubleOrNull
        val vy = vp?.get("y")?.jsonPrimitive?.doubleOrNull
        val vz = vp?.get("zoom")?.jsonPrimitive?.doubleOrNull
        if (vp != null && vx != null && vy != null && vz != null &&
            (abs(vx) > 0.001 || abs(vy) > 0.001 || abs(vz - 1.0) > 0.001)
        ) {
            Triple(vx.toFloat(), vy.toFloat(), vz.toFloat().coerceIn(0.3f, 2.8f))
        } else {
            null
        }
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var hasInitialFit by remember(note.id) { mutableStateOf(savedViewport != null) }
    var panPx by remember(note.id) {
        mutableStateOf(
            savedViewport?.let { Offset(it.first * density, it.second * density) } ?: Offset.Zero
        )
    }
    var zoom by remember(note.id) { mutableFloatStateOf(savedViewport?.third ?: 1f) }

    var selectedNodeId by remember(note.id) { mutableStateOf<String?>(null) }
    var selectedLinkId by remember(note.id) { mutableStateOf<String?>(null) }
    var selectedGroupId by remember(note.id) { mutableStateOf<String?>(null) }
    var linkingFromNodeId by remember(note.id) { mutableStateOf<String?>(null) }
    var linkingFromPort by remember(note.id) { mutableStateOf("auto") }

    var editingNode by remember { mutableStateOf<TopologyNode?>(null) }
    var editingLink by remember { mutableStateOf<TopologyLink?>(null) }
    var editingGroup by remember { mutableStateOf<TopologyGroup?>(null) }
    var showNewLinkDialog by remember { mutableStateOf(false) }
    var showDevicePicker by remember { mutableStateOf(false) }
    var showScanDialog by remember { mutableStateOf(false) }
    var showTemplateDialog by remember { mutableStateOf(false) }
    var showProbeReport by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var isProbing by remember { mutableStateOf(false) }
    var mountingForNodeId by remember { mutableStateOf<String?>(null) }

    fun captureSnapshot(): TopologySnapshot = TopologySnapshot(
        groups = groups.toList(),
        nodes = nodes.toList(),
        links = links.toList(),
        gridSnap = gridSnap,
        showGrid = showGrid,
        nodeLinks = nodeLinksMap.toMap(),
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
        nodeLinksMap.clear()
        nodeLinksMap.putAll(snap.nodeLinks)
        gridSnap = snap.gridSnap
        showGrid = snap.showGrid
        selectedNodeId = null
        selectedLinkId = null
        selectedGroupId = null
    }

    fun buildTopologyNote(
        base: Note,
        noteTitle: String,
        snapGrid: Boolean,
        visibleGrid: Boolean,
        curPanPx: Offset,
        curZoom: Float,
        groupsSnap: List<TopologyGroup>,
        nodesSnap: List<TopologyNode>,
        linksSnap: List<TopologyLink>,
        nodeLinksSnap: Map<String, List<NoteLinkRef>>,
    ): Note {
        val viewport = buildJsonObject {
            put("x", ((curPanPx.x / density) * 100f).roundToInt() / 100.0)
            put("y", ((curPanPx.y / density) * 100f).roundToInt() / 100.0)
            put("zoom", ((curZoom * 1000f).roundToInt() / 1000.0))
        }
        val groupsJson = buildJsonArray {
            for (g in groupsSnap) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(g)))
            }
        }
        val nodesJson = buildJsonArray {
            for (n in nodesSnap) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(n)))
            }
        }
        val linksJson = buildJsonArray {
            for (l in linksSnap) {
                add(RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(l)))
            }
        }
        val encodedNodeLinks = NoteLinkGraphEngine.encodeNodeLinksJson(nodeLinksSnap)
        val knownKeys = setOf("gridSnap", "showGrid", "viewport", "groups", "nodes", "links", "nodeLinks")
        val newContent = buildJsonObject {
            for ((k, v) in base.content) {
                if (k !in knownKeys) put(k, v)
            }
            put("gridSnap", snapGrid)
            put("showGrid", visibleGrid)
            put("viewport", viewport)
            put("groups", groupsJson)
            put("nodes", nodesJson)
            put("links", linksJson)
            if (encodedNodeLinks.isNotEmpty()) {
                put("nodeLinks", encodedNodeLinks)
            }
        }
        return base.copy(title = noteTitle, content = newContent)
    }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note =
        buildTopologyNote(
            base = base,
            noteTitle = title,
            snapGrid = gridSnap,
            visibleGrid = showGrid,
            curPanPx = panPx,
            curZoom = zoom,
            groupsSnap = groups.toList(),
            nodesSnap = nodes.toList(),
            linksSnap = links.toList(),
            nodeLinksSnap = nodeLinksMap.toMap(),
        )

    fun commitSave(base: Note = currentMetaNote, statusMsg: String = "已保存") {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        hasPendingChanges = false
        hasViewportChanges = false
        onSaveNote(updated)
        saveStatus = statusMsg
    }

    val host = LocalEditorChromeHost.current
    val effVault = host.vault
    val notifyUserActivity = LocalNotifyUserActivity.current

    LaunchedEffect(note.id, effVault?.stateEpoch) {
        val v = effVault ?: return@LaunchedEffect
        host.awaitPendingSave?.invoke()
        val resolvedMounts = withContext(Dispatchers.IO) {
            runCatching { NoteLinkGraphEngine.getRelationsForNote(v, note.id).nodeMounts }
                .getOrNull()
        }
        if (resolvedMounts != null && !hasPendingChanges) {
            nodeLinksMap.clear()
            nodeLinksMap.putAll(resolvedMounts)
        }
    }
    LaunchedEffect(title, hasPendingChanges, hasViewportChanges, viewportTick) {
        val titleChanged = title != currentMetaNote.title
        if (titleChanged || hasPendingChanges || hasViewportChanges) {
            notifyUserActivity()
        }
        when {
            titleChanged || hasPendingChanges -> {
                saveStatus = "未保存"
                delay(600)
            }
            hasViewportChanges -> {
                delay(900)
            }
            else -> {
                if (saveStatus == "未保存") saveStatus = ""
                return@LaunchedEffect
            }
        }
        val baseSnap = currentMetaNote
        val titleSnap = title
        val gridSnapVal = gridSnap
        val showGridVal = showGrid
        val panSnap = panPx
        val zoomSnap = zoom
        val groupsSnap = groups.toList()
        val nodesSnap = nodes.toList()
        val linksSnap = links.toList()
        val nodeLinksSnap = nodeLinksMap.toMap()
        val updated = withContext(Dispatchers.Default) {
            buildTopologyNote(
                base = baseSnap,
                noteTitle = titleSnap,
                snapGrid = gridSnapVal,
                visibleGrid = showGridVal,
                curPanPx = panSnap,
                curZoom = zoomSnap,
                groupsSnap = groupsSnap,
                nodesSnap = nodesSnap,
                linksSnap = linksSnap,
                nodeLinksSnap = nodeLinksSnap,
            )
        }
        currentMetaNote = updated
        hasPendingChanges = false
        hasViewportChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    val latestTitle by rememberUpdatedState(title)
    val latestMeta by rememberUpdatedState(currentMetaNote)
    val latestPending by rememberUpdatedState(hasPendingChanges)
    val latestViewportDirty by rememberUpdatedState(hasViewportChanges)

    fun flushPendingIfNeeded() {
        if (latestPending || latestViewportDirty || latestTitle != latestMeta.title) {
            val updated = buildUpdatedNote(latestMeta).copy(title = latestTitle)
            currentMetaNote = updated
            hasPendingChanges = false
            hasViewportChanges = false
            onSaveNote(updated)
        }
    }

    DisposableEffect(lifecycleOwner, note.id, host.flushRegistry) {
        val unregisterFlush = host.flushRegistry.registerFlush { flushPendingIfNeeded() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushPendingIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            unregisterFlush()
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushPendingIfNeeded()
        }
    }

    BackHandler {
        flushPendingIfNeeded()
        onBack()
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

    fun findFreeNodePosition(startX: Double, startY: Double): Pair<Double, Double> {
        var cx = snapValue(startX)
        var cy = snapValue(startY)
        var attempts = 0
        while (attempts < 48) {
            val collides = nodes.any { n ->
                abs(n.x - cx) < (CARD_W_WORLD + 20f) && abs(n.y - cy) < (CARD_H_WORLD + 20f)
            }
            if (!collides) return cx to cy
            attempts++
            cx = snapValue(startX + (attempts % 3) * 216.0)
            cy = snapValue(startY + (attempts / 3) * 128.0)
        }
        return cx to cy
    }

    fun inferNextSubnetIp(specId: String): String {
        if (specId == "cloud") return ""
        val groupPrefix = groups.firstNotNullOfOrNull { g ->
            val raw = g.subnet.substringBefore('/').trim()
            if (raw.count { it == '.' } == 3) raw.substringBeforeLast('.') else null
        }
        val nodePrefix = nodes.firstNotNullOfOrNull { n ->
            val raw = n.ip.trim()
            if (raw.count { it == '.' } == 3) raw.substringBeforeLast('.') else null
        }
        val prefix = groupPrefix ?: nodePrefix ?: return ""
        val usedIps = nodes.map { it.ip.trim() }.toSet()
        for (host in 10..250) {
            val candidate = "$prefix.$host"
            if (candidate !in usedIps) return candidate
        }
        return ""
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
        val (nx, ny) = findFreeNodePosition(centerWorldX.toDouble(), centerWorldY.toDouble())
        val newNode = TopologyNode(
            id = "dev_${UUID.randomUUID().toString().take(8)}",
            deviceType = spec.id,
            name = "${spec.label} ${idx + 1}",
            ip = inferNextSubnetIp(spec.id),
            role = spec.defaultRole,
            status = "online",
            x = nx,
            y = ny,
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
        // Re-optimize auto ports after layout
        for (i in links.indices) {
            val l = links[i]
            val fromN = nodes.firstOrNull { it.id == l.from }
            val toN = nodes.firstOrNull { it.id == l.to }
            if (fromN != null && toN != null) {
                val (fp, tp) = chooseBestPorts(fromN, toN)
                links[i] = l.copy(fromPort = fp, toPort = tp)
            }
        }
        fitToCanvas()
        commitSave(statusMsg = "已分层整理")
    }

    fun createLinkBetween(
        fromNode: TopologyNode,
        toNode: TopologyNode,
        fromPort: String = "auto",
        toPort: String = "auto",
    ) {
        if (fromNode.id == toNode.id) return
        pushUndo()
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

    fun buildScannedNotes(dev: LanDevice): String =
        listOfNotNull(
            dev.vendor.takeIf { it.isNotBlank() },
            dev.services.takeIf { it.isNotEmpty() }?.take(5)?.joinToString(", "),
        ).joinToString(" · ")

    fun importScannedDevices(subnet: LanSubnetInfo, selected: List<LanDevice>, importMode: String = "merge") {
        if (selected.isEmpty()) return
        pushUndo()
        if (importMode == "replace") {
            groups.clear()
            nodes.clear()
            links.clear()
            liveLatencies.clear()
            selectedNodeId = null
            selectedLinkId = null
            selectedGroupId = null
        }

        val cols = min(3, max(1, selected.size))
        val groupW = max(384.0, cols * 216.0 + 48.0)
        val nonGw = selected.filter { !it.isGateway }
        val rows = 1 + ((nonGw.size + cols - 1) / cols)
        val groupH = max(224.0, rows * 128.0 + 72.0)

        val existingGrpIdx = groups.indexOfFirst { it.subnet == subnet.cidr }
        val baseX: Double
        val baseY: Double
        if (existingGrpIdx < 0) {
            val offsetGroupY = if (groups.isEmpty()) 32.0 else (groups.maxOf { it.y + it.h } + 40.0)
            baseX = 32.0
            baseY = offsetGroupY
            groups.add(
                TopologyGroup(
                    id = "grp_${UUID.randomUUID().toString().take(8)}",
                    title = "局域网",
                    subnet = subnet.cidr,
                    x = baseX,
                    y = baseY,
                    w = groupW,
                    h = groupH,
                    color = "#4B8B78",
                )
            )
        } else {
            val existingGrp = groups[existingGrpIdx]
            baseX = existingGrp.x
            baseY = existingGrp.y
        }

        val gwDev = selected.firstOrNull { it.isGateway } ?: selected.first()
        val gwExistingIdx = nodes.indexOfFirst { it.ip == gwDev.ip }
        val gwDisplayName = gwDev.hostname.takeIf { it.isNotBlank() && gwDev.name.startsWith("设备 ") } ?: gwDev.name
        val gwNotes = buildScannedNotes(gwDev)
        var gwNodeId: String
        if (gwExistingIdx >= 0) {
            val existing = nodes[gwExistingIdx]
            gwNodeId = existing.id
            nodes[gwExistingIdx] = existing.copy(
                mac = existing.mac.ifBlank { gwDev.mac },
                status = "online",
                notes = existing.notes.ifBlank { gwNotes },
            )
        } else {
            gwNodeId = "dev_${UUID.randomUUID().toString().take(8)}"
            val (gx, gy) = findFreeNodePosition(baseX + groupW / 2.0 - CARD_W_WORLD / 2.0, baseY + 48.0)
            nodes.add(
                TopologyNode(
                    id = gwNodeId,
                    deviceType = gwDev.deviceType,
                    name = gwDisplayName,
                    ip = gwDev.ip,
                    mac = gwDev.mac,
                    role = gwDev.role,
                    status = "online",
                    notes = gwNotes,
                    x = gx,
                    y = gy,
                    color = deviceTypeSpec(gwDev.deviceType).defaultColor,
                )
            )
        }
        liveLatencies[gwDev.ip] = ProbeResult(gwDev.ip, true, gwDev.latencyMs, gwDev.openPorts)

        val others = selected.filter { it.ip != gwDev.ip }
        for ((idx, dev) in others.withIndex()) {
            val col = idx % cols
            val row = idx / cols
            val existingIdx = nodes.indexOfFirst { it.ip == dev.ip }
            val devDisplayName = dev.hostname.takeIf { it.isNotBlank() && dev.name.startsWith("设备 ") } ?: dev.name
            val devNotes = buildScannedNotes(dev)
            val nodeId: String
            if (existingIdx >= 0) {
                val existing = nodes[existingIdx]
                nodeId = existing.id
                nodes[existingIdx] = existing.copy(
                    mac = existing.mac.ifBlank { dev.mac },
                    status = "online",
                    notes = existing.notes.ifBlank { devNotes },
                )
            } else {
                nodeId = "dev_${UUID.randomUUID().toString().take(8)}"
                val (nx, ny) = findFreeNodePosition(baseX + 24.0 + col * 216.0, baseY + 176.0 + row * 128.0)
                nodes.add(
                    TopologyNode(
                        id = nodeId,
                        deviceType = dev.deviceType,
                        name = devDisplayName,
                        ip = dev.ip,
                        mac = dev.mac,
                        role = dev.role,
                        status = "online",
                        notes = devNotes,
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
            if (!alreadyLinked && nodeId != gwNodeId) {
                val gwNode = nodes.first { it.id == gwNodeId }
                links.add(
                    TopologyLink(
                        id = "lnk_${UUID.randomUUID().toString().take(8)}",
                        from = gwNodeId,
                        fromPort = "auto",
                        to = nodeId,
                        toPort = "auto",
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
        fitToCanvas()
        commitSave(statusMsg = "已套用模板")
    }

    val selectedNode = nodes.firstOrNull { it.id == selectedNodeId }
    val selectedLink = links.firstOrNull { it.id == selectedLinkId }
    val selectedGroup = groups.firstOrNull { it.id == selectedGroupId }
    val mountedNodeCounts = remember(nodeLinksMap.toMap()) {
        nodeLinksMap.mapValues { it.value.size }.filterValues { it > 0 }
    }

    fun openMountedNoteRef(ref: NoteLinkRef) {
        flushPendingIfNeeded()
        if (ref.noteId.isNotBlank()) {
            host.onOpenNoteById?.invoke(ref.noteId)
        } else if (ref.noteTitle.isNotBlank()) {
            host.onOpenOrCreateWikiLink?.invoke(ref.noteTitle)
        }
    }

    fun performMountNote(targetNodeId: String, existingNoteId: String = "", createTitle: String = "") {
        val v = effVault ?: return
        flushPendingIfNeeded()
        scope.launch {
            host.awaitPendingSave?.invoke()
            val mounted = withContext(Dispatchers.IO) {
                runCatching {
                    NoteLinkGraphEngine.mountNoteOnNode(
                        vault = v,
                        diagramNoteId = currentMetaNote.id,
                        nodeId = targetNodeId,
                        targetNoteId = existingNoteId,
                        createTitle = createTitle,
                    )
                }
            }
            mounted.onSuccess { updatedDiagram ->
                val resolved = withContext(Dispatchers.IO) {
                    runCatching { NoteLinkGraphEngine.getRelationsForNote(v, updatedDiagram.id).nodeMounts }
                        .getOrDefault(NoteLinkGraphEngine.parseNodeLinksMap(updatedDiagram.content))
                }
                nodeLinksMap.clear()
                nodeLinksMap.putAll(resolved)
                currentMetaNote = updatedDiagram
                onSaveNote(updatedDiagram)
                saveStatus = "已保存"
            }
        }
    }

    fun performUnmountNote(targetNodeId: String, unmountingRef: NoteLinkRef) {
        val v = effVault
        val removeKey = unmountingRef.noteId.ifEmpty { unmountingRef.noteTitle }
        if (v != null && removeKey.isNotEmpty()) {
            flushPendingIfNeeded()
            scope.launch {
                host.awaitPendingSave?.invoke()
                val unmounted = withContext(Dispatchers.IO) {
                    runCatching {
                        NoteLinkGraphEngine.unmountNoteFromNode(
                            vault = v,
                            diagramNoteId = currentMetaNote.id,
                            nodeId = targetNodeId,
                            targetNoteId = removeKey,
                        )
                    }
                }
                unmounted.onSuccess { updatedDiagram ->
                    val resolved = withContext(Dispatchers.IO) {
                        runCatching { NoteLinkGraphEngine.getRelationsForNote(v, updatedDiagram.id).nodeMounts }
                            .getOrDefault(NoteLinkGraphEngine.parseNodeLinksMap(updatedDiagram.content))
                    }
                    nodeLinksMap.clear()
                    nodeLinksMap.putAll(resolved)
                    currentMetaNote = updatedDiagram
                    onSaveNote(updatedDiagram)
                    saveStatus = "已保存"
                }
            }
        } else {
            pushUndo()
            val curList = nodeLinksMap[targetNodeId].orEmpty().filterNot {
                (unmountingRef.noteId.isNotEmpty() && it.noteId == unmountingRef.noteId) ||
                    (unmountingRef.noteId.isEmpty() && it.noteTitle == unmountingRef.noteTitle)
            }
            if (curList.isEmpty()) nodeLinksMap.remove(targetNodeId) else nodeLinksMap[targetNodeId] = curList
            commitSave()
        }
    }

    Scaffold(
        containerColor = colors.bgApp,
        topBar = {
            EditorTopBar(
                note = currentMetaNote,
                notebooks = notebooks,
                saveStatusText = saveStatus,
                onBack = {
                    flushPendingIfNeeded()
                    onBack()
                },
                onShare = {
                    flushPendingIfNeeded()
                    onShare()
                },
                onUpdateNoteMeta = { commitSave(it) },
                onDeleteNote = onDeleteNote,
                onFlushPending = { flushPendingIfNeeded() },
            )
        },
        bottomBar = {
            val compactBtnPad = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomEditorSafePadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.sheet),
                    color = colors.bgSurface,
                    shadowElevation = 4.dp,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (viewMode == "canvas" && selectedNode != null && linkingFromNodeId == null) {
                        val selectedMounted = nodeLinksMap[selectedNode.id].orEmpty()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (selectedMounted.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "挂载笔记",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary,
                                    )
                                    for (ref in selectedMounted) {
                                        Surface(
                                            shape = RoundedCornerShape(RunNoteRadii.pill),
                                            color = colors.accentSoft,
                                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.35f)),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                                .clickable { openMountedNoteRef(ref) },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Link,
                                                    contentDescription = null,
                                                    tint = colors.accent,
                                                    modifier = Modifier.size(12.dp),
                                                )
                                                Text(
                                                    text = ref.noteTitle.ifBlank { "未命名笔记" },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.accent,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                TextButton(onClick = { editingNode = selectedNode }, contentPadding = compactBtnPad) {
                                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                                    Spacer(Modifier.width(3.dp))
                                    Text("编辑", color = colors.textPrimary, maxLines = 1)
                                }
                                if (effVault != null) {
                                    TextButton(
                                        onClick = { mountingForNodeId = selectedNode.id },
                                        contentPadding = compactBtnPad,
                                    ) {
                                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                                        Spacer(Modifier.width(3.dp))
                                        Text("挂载笔记", color = colors.textPrimary, maxLines = 1)
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        linkingFromNodeId = selectedNode.id
                                        linkingFromPort = "auto"
                                        selectedNodeId = null
                                    },
                                    contentPadding = compactBtnPad,
                                ) {
                                    Icon(Icons.Rounded.Timeline, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.info)
                                    Spacer(Modifier.width(3.dp))
                                    Text("连线", color = colors.textPrimary, maxLines = 1)
                                }
                                TextButton(
                                    onClick = {
                                        pushUndo()
                                        val (cx, cy) = findFreeNodePosition(selectedNode.x + 32.0, selectedNode.y + 32.0)
                                        val copy = selectedNode.copy(
                                            id = "dev_${UUID.randomUUID().toString().take(8)}",
                                            name = "${selectedNode.name} 副本",
                                            x = cx,
                                            y = cy,
                                        )
                                        nodes.add(copy)
                                        selectedNodeId = copy.id
                                        commitSave()
                                    },
                                    contentPadding = compactBtnPad,
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.textSecondary)
                                    Spacer(Modifier.width(3.dp))
                                    Text("复制", color = colors.textPrimary, maxLines = 1)
                                }
                                TextButton(
                                    onClick = {
                                        pushUndo()
                                        val targetId = selectedNode.id
                                        nodes.removeAll { it.id == targetId }
                                        links.removeAll { it.from == targetId || it.to == targetId }
                                        nodeLinksMap.remove(targetId)
                                        selectedNodeId = null
                                        commitSave()
                                    },
                                    contentPadding = compactBtnPad,
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.danger)
                                    Spacer(Modifier.width(3.dp))
                                    Text("删除", color = colors.danger, maxLines = 1)
                                }
                                IconButton(onClick = { selectedNodeId = null }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.Close, contentDescription = "取消选中", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    } else if (viewMode == "canvas" && selectedLink != null && linkingFromNodeId == null) {
                        val nextStyle = when (selectedLink.style) {
                            "orthogonal" -> "curved"
                            "curved" -> "straight"
                            else -> "orthogonal"
                        }
                        val styleLabel = when (selectedLink.style) {
                            "curved" -> "曲线"
                            "straight" -> "直线"
                            else -> "折线"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(onClick = { editingLink = selectedLink }, contentPadding = compactBtnPad) {
                                Text("编辑", color = colors.accent, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    val idx = links.indexOfFirst { it.id == selectedLink.id }
                                    if (idx >= 0) {
                                        links[idx] = selectedLink.copy(
                                            from = selectedLink.to,
                                            fromPort = selectedLink.toPort,
                                            to = selectedLink.from,
                                            toPort = selectedLink.fromPort,
                                        )
                                        commitSave()
                                    }
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text("调换", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    val idx = links.indexOfFirst { it.id == selectedLink.id }
                                    if (idx >= 0) {
                                        links[idx] = selectedLink.copy(style = nextStyle)
                                        commitSave()
                                    }
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text(styleLabel, color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    val idx = links.indexOfFirst { it.id == selectedLink.id }
                                    if (idx >= 0) {
                                        links[idx] = selectedLink.copy(dashed = !selectedLink.dashed)
                                        commitSave()
                                    }
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text(if (selectedLink.dashed) "实线" else "虚线", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    links.removeAll { it.id == selectedLink.id }
                                    selectedLinkId = null
                                    commitSave()
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text("删除", color = colors.danger, maxLines = 1)
                            }
                            IconButton(onClick = { selectedLinkId = null }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "取消选中", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    } else if (viewMode == "canvas" && selectedGroup != null && linkingFromNodeId == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(onClick = { editingGroup = selectedGroup }, contentPadding = compactBtnPad) {
                                Text("编辑", color = colors.accent, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    val idx = groups.indexOfFirst { it.id == selectedGroup.id }
                                    if (idx >= 0) {
                                        groups[idx] = selectedGroup.copy(
                                            w = (selectedGroup.w + 48.0).coerceAtMost(2000.0),
                                            h = (selectedGroup.h + 32.0).coerceAtMost(2000.0),
                                        )
                                        commitSave()
                                    }
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text("放大", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    val idx = groups.indexOfFirst { it.id == selectedGroup.id }
                                    if (idx >= 0) {
                                        groups[idx] = selectedGroup.copy(
                                            w = (selectedGroup.w - 48.0).coerceAtLeast(160.0),
                                            h = (selectedGroup.h - 32.0).coerceAtLeast(120.0),
                                        )
                                        commitSave()
                                    }
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text("缩小", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    pushUndo()
                                    groups.removeAll { it.id == selectedGroup.id }
                                    selectedGroupId = null
                                    commitSave()
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Text("删除", color = colors.danger, maxLines = 1)
                            }
                            IconButton(onClick = { selectedGroupId = null }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "取消选中", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            TextButton(onClick = { showScanDialog = true }, contentPadding = compactBtnPad) {
                                Icon(Icons.Rounded.Radar, contentDescription = null, tint = colors.accent, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("扫描", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                enabled = !isProbing,
                                onClick = { runOnlineProbe() },
                                contentPadding = compactBtnPad,
                            ) {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, tint = colors.info, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(if (isProbing) "检测中" else "检测", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(onClick = { showDevicePicker = true }, contentPadding = compactBtnPad) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("设备", color = colors.textPrimary, maxLines = 1)
                            }
                            TextButton(
                                onClick = {
                                    if (viewMode == "list") {
                                        showNewLinkDialog = true
                                    } else {
                                        if (linkingFromNodeId != null) {
                                            linkingFromNodeId = null
                                            linkingFromPort = "auto"
                                        } else {
                                            linkingFromNodeId = ""
                                            linkingFromPort = "auto"
                                        }
                                    }
                                },
                                contentPadding = compactBtnPad,
                            ) {
                                Icon(
                                    Icons.Rounded.Timeline,
                                    contentDescription = null,
                                    tint = if (linkingFromNodeId != null) colors.info else colors.textSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(2.dp))
                                Text("连线", color = if (linkingFromNodeId != null) colors.info else colors.textPrimary, maxLines = 1)
                            }
                            Box {
                                TextButton(onClick = { showMoreMenu = true }, contentPadding = compactBtnPad) {
                                    Icon(Icons.Rounded.MoreVert, contentDescription = "更多", tint = colors.textSecondary, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(2.dp))
                                    Text("更多", color = colors.textPrimary, maxLines = 1)
                                }
                                DropdownMenu(
                                    expanded = showMoreMenu,
                                    onDismissRequest = { showMoreMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("新建分组") },
                                        leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                        onClick = {
                                            showMoreMenu = false
                                            addNewGroup()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("分层整理") },
                                        enabled = nodes.isNotEmpty(),
                                        leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                        onClick = {
                                            showMoreMenu = false
                                            autoArrangeHierarchy()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("套用模板") },
                                        leadingIcon = { Icon(Icons.Rounded.Dashboard, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                        onClick = {
                                            showMoreMenu = false
                                            showTemplateDialog = true
                                        },
                                    )
                                    if (viewMode == "list") {
                                        DropdownMenuItem(
                                            text = { Text("撤销") },
                                            enabled = undoStack.isNotEmpty(),
                                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                            onClick = {
                                                showMoreMenu = false
                                                if (undoStack.isNotEmpty()) {
                                                    val prev = undoStack.removeAt(undoStack.lastIndex)
                                                    redoStack.add(captureSnapshot())
                                                    restoreSnapshot(prev)
                                                    commitSave()
                                                }
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("重做") },
                                            enabled = redoStack.isNotEmpty(),
                                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                            onClick = {
                                                showMoreMenu = false
                                                if (redoStack.isNotEmpty()) {
                                                    val next = redoStack.removeAt(redoStack.lastIndex)
                                                    undoStack.add(captureSnapshot())
                                                    restoreSnapshot(next)
                                                    commitSave()
                                                }
                                            },
                                        )
                                    }
                                }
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
                        val changed = it != currentMetaNote.title
                        hasPendingChanges = changed
                        saveStatus = if (changed) "未保存" else if (saveStatus == "未保存") "" else saveStatus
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
                        linkingFromPort = "auto"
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
                            "点击起点设备或端口"
                        } else {
                            val fromName = nodes.firstOrNull { it.id == linkingFromNodeId }?.name ?: "起点"
                            val portSuffix = if (linkingFromPort != "auto") " (${portLabel(linkingFromPort)})" else ""
                            "起点：$fromName$portSuffix · 点击目标设备或端口"
                        }
                        Text(
                            text = prompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.info,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = {
                            linkingFromNodeId = null
                            linkingFromPort = "auto"
                        }) {
                            Text("取消", color = colors.info)
                        }
                    }
                }
            }

            if (viewMode == "canvas") {
                TopologyCanvasStage(
                    groups = groups,
                    nodes = nodes,
                    links = links,
                    liveLatencies = liveLatencies,
                    undoAvailable = undoStack.isNotEmpty(),
                    redoAvailable = redoStack.isNotEmpty(),
                    showGrid = showGrid,
                    gridSnap = gridSnap,
                    canvasSize = canvasSize,
                    panPx = panPx,
                    zoom = zoom,
                    selectedNodeId = selectedNodeId,
                    selectedLinkId = selectedLinkId,
                    selectedGroupId = selectedGroupId,
                    linkingFromNodeId = linkingFromNodeId,
                    linkingFromPort = linkingFromPort,
                    onCanvasSizeChange = { canvasSize = it },
                    onTransformChange = { nextPan, nextZoom ->
                        panPx = nextPan
                        zoom = nextZoom
                        hasViewportChanges = true
                        viewportTick++
                    },
                    onSelectionChange = { nextNode, nextLink, nextGrp ->
                        selectedNodeId = nextNode
                        selectedLinkId = nextLink
                        selectedGroupId = nextGrp
                    },
                    onLinkingChange = { nextFromId, nextPort ->
                        linkingFromNodeId = nextFromId
                        linkingFromPort = nextPort
                    },
                    onPushUndo = { pushUndo() },
                    onUndo = {
                        if (undoStack.isNotEmpty()) {
                            val prev = undoStack.removeAt(undoStack.lastIndex)
                            redoStack.add(captureSnapshot())
                            restoreSnapshot(prev)
                            commitSave()
                        }
                    },
                    onRedo = {
                        if (redoStack.isNotEmpty()) {
                            val next = redoStack.removeAt(redoStack.lastIndex)
                            undoStack.add(captureSnapshot())
                            restoreSnapshot(next)
                            commitSave()
                        }
                    },
                    onFitToCanvas = {
                        fitToCanvas()
                        hasViewportChanges = true
                        viewportTick++
                    },
                    onToggleShowGrid = {
                        pushUndo()
                        showGrid = !showGrid
                        commitSave()
                    },
                    onToggleGridSnap = {
                        pushUndo()
                        gridSnap = !gridSnap
                        commitSave()
                    },
                    onSnapValue = { snapValue(it) },
                    onCommitSave = { commitSave() },
                    onCreateLink = { fNode, tNode, fPort, tPort ->
                        createLinkBetween(fNode, tNode, fPort, tPort)
                    },
                    onEditNode = { editingNode = it },
                    onEditLink = { editingLink = it },
                    onEditGroup = { editingGroup = it },
                    mountedNodeCounts = mountedNodeCounts,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                )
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
                    onAddDevice = { showDevicePicker = true },
                    onAddLink = { showNewLinkDialog = true },
                    onAddGroup = { addNewGroup() },
                    mountedNodeCounts = mountedNodeCounts,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                )
            }

            CompactBacklinksBar(
                noteId = currentMetaNote.id,
                vault = effVault,
                onOpenBacklink = { sourceNoteId ->
                    flushPendingIfNeeded()
                    host.onOpenNoteById?.invoke(sourceNoteId)
                },
            )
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
            onImport = { subnet, selected, importMode ->
                showScanDialog = false
                importScannedDevices(subnet, selected, importMode)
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
            mountedNotes = nodeLinksMap[target.id].orEmpty(),
            canManageMounts = effVault != null,
            onOpenMountedNote = { ref ->
                editingNode = null
                openMountedNoteRef(ref)
            },
            onUnmountNote = { ref -> performUnmountNote(target.id, ref) },
            onAddMountClick = { mountingForNodeId = target.id },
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
                nodeLinksMap.remove(target.id)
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

    mountingForNodeId?.let { targetNodeId ->
        if (effVault != null) {
            val alreadyIds = nodeLinksMap[targetNodeId].orEmpty().mapNotNull { it.noteId.takeIf { s -> s.isNotEmpty() } }.toSet()
            WikiLinkPickerDialog(
                vault = effVault,
                excludeNoteId = currentMetaNote.id,
                excludedIds = alreadyIds,
                dialogTitle = "挂载笔记",
                onDismiss = { mountingForNodeId = null },
                onSelectNote = { selected ->
                    mountingForNodeId = null
                    performMountNote(targetNodeId = targetNodeId, existingNoteId = selected.id)
                },
                onCreateAndLink = { newTitle ->
                    mountingForNodeId = null
                    performMountNote(targetNodeId = targetNodeId, createTitle = newTitle)
                },
            )
        }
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
            onCreate = { fromNode, fromPort, toNode, toPort ->
                createLinkBetween(fromNode, toNode, fromPort, toPort)
                showNewLinkDialog = false
            },
        )
    }
}
