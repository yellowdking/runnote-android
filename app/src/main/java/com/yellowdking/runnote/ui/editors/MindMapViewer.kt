package com.yellowdking.runnote.ui.editors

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.data.MindMapNode
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val MAX_HISTORY_SIZE = 40

private data class MindMapSnapshot(
    val layout: String,
    val nodes: Map<String, MindMapNode>,
)

internal data class MindMapLayoutNode(
    val node: MindMapNode,
    val depth: Int,
    val side: Int, // 0 = root/down, 1 = right, -1 = left
    val rect: Rect, // world dp coordinates
    val textLayout: TextLayoutResult,
    val hiddenDescendantCount: Int,
    val collapseBadgeRect: Rect?, // world dp coordinates
)

internal data class OutlineRow(
    val node: MindMapNode,
    val depth: Int,
    val childCount: Int,
    val hiddenDescendantCount: Int,
    val siblingIndex: Int,
    val siblingCount: Int,
)

@OptIn(ExperimentalLayoutApi::class)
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
    val densityObj = LocalDensity.current
    val density = densityObj.density
    val lifecycleOwner = LocalLifecycleOwner.current
    val textMeasurer = rememberTextMeasurer()

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasPendingChanges by remember(note.id) { mutableStateOf(false) }
    var hasViewportChanges by remember(note.id) { mutableStateOf(false) }
    var viewMode by remember(note.id) { mutableStateOf("canvas") } // "canvas" | "outline"

    var showSearch by remember(note.id) { mutableStateOf(false) }
    var searchQuery by remember(note.id) { mutableStateOf("") }
    var searchMatchIndex by remember(note.id) { mutableIntStateOf(0) }

    val rootId = remember(note.id) {
        note.content["rootId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "root"
    }
    var layoutMode by remember(note.id) {
        val raw = note.content["layout"]?.jsonPrimitive?.contentOrNull ?: "balanced"
        val normalized = if (raw == "right" || raw == "down") raw else "balanced"
        mutableStateOf(normalized)
    }

    val nodesMap = remember(note.id) {
        mutableStateMapOf<String, MindMapNode>().apply {
            val rawNodes = note.content["nodes"] as? JsonObject
            if (rawNodes != null) {
                for ((k, v) in rawNodes) {
                    val decoded = runCatching { RunNoteJson.decodeFromJsonElement<MindMapNode>(v) }.getOrNull()
                    if (decoded != null) {
                        val safeId = decoded.id.ifBlank { k }
                        put(safeId, decoded.copy(id = safeId))
                    }
                }
            }
            if (!containsKey(rootId)) {
                put(rootId, MindMapNode(id = rootId, parentId = null, text = "中心主题"))
            }
        }
    }

    val undoStack = remember(note.id) { mutableStateListOf<MindMapSnapshot>() }
    val redoStack = remember(note.id) { mutableStateListOf<MindMapSnapshot>() }

    var selectedNodeId by remember(note.id) { mutableStateOf<String?>(null) }
    var editingNode by remember(note.id) { mutableStateOf<MindMapNode?>(null) }
    var reparentTargetNode by remember(note.id) { mutableStateOf<MindMapNode?>(null) }
    var pendingDeleteNode by remember(note.id) { mutableStateOf<MindMapNode?>(null) }

    val savedViewport = remember(note.id) {
        val vp = note.content["viewport"] as? JsonObject
        val vx = vp?.get("x")?.jsonPrimitive?.doubleOrNull
        val vy = vp?.get("y")?.jsonPrimitive?.doubleOrNull
        val vz = vp?.get("zoom")?.jsonPrimitive?.doubleOrNull
        if (vp != null && vx != null && vy != null && vz != null &&
            (abs(vx) > 0.001 || abs(vy) > 0.001 || abs(vz - 1.0) > 0.001)
        ) {
            Triple(vx.toFloat(), vy.toFloat(), vz.toFloat().coerceIn(0.35f, 2.6f))
        } else {
            null
        }
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var panOffset by remember(note.id) {
        mutableStateOf(
            savedViewport?.let { Offset(it.first * density, it.second * density) } ?: Offset.Zero
        )
    }
    var zoom by remember(note.id) { mutableFloatStateOf(savedViewport?.third ?: 1f) }
    var hasAutoFitted by remember(note.id) { mutableStateOf(savedViewport != null) }

    val nodesSnapshot = nodesMap.toMap()

    val layoutNodes = remember(nodesSnapshot, layoutMode, colors.isDark, density) {
        computeMindMapLayout(
            rootId = rootId,
            nodesMap = nodesSnapshot,
            layoutMode = layoutMode,
            textMeasurer = textMeasurer,
            density = density,
            textPrimary = colors.textPrimary,
            onAccent = colors.onAccent,
        )
    }

    val outlineRows = remember(nodesSnapshot, rootId) {
        buildOutlineRows(rootId, nodesSnapshot, ignoreCollapsed = false)
    }
    val allTreeRows = remember(nodesSnapshot, rootId) {
        buildOutlineRows(rootId, nodesSnapshot, ignoreCollapsed = true)
    }

    val matchedNodeIds = remember(searchQuery, allTreeRows) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            emptyList()
        } else {
            allTreeRows.filter { row ->
                row.node.text.contains(q, ignoreCase = true) ||
                    row.node.notes.contains(q, ignoreCase = true)
            }.map { it.node.id }
        }
    }
    val matchedNodeSet = remember(matchedNodeIds) { matchedNodeIds.toSet() }

    fun fitToCanvas(targetLayout: Map<String, MindMapLayoutNode> = layoutNodes) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0 || targetLayout.isEmpty()) return
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (item in targetLayout.values) {
            minX = min(minX, item.rect.left)
            minY = min(minY, item.rect.top)
            maxX = max(maxX, item.rect.right)
            maxY = max(maxY, item.rect.bottom)
            val badge = item.collapseBadgeRect
            if (badge != null) {
                minX = min(minX, badge.left)
                minY = min(minY, badge.top)
                maxX = max(maxX, badge.right)
                maxY = max(maxY, badge.bottom)
            }
        }
        val contentW = max(120f, maxX - minX)
        val contentH = max(80f, maxY - minY)
        val padPx = 28f * density
        val availW = max(80f, canvasSize.width.toFloat() - padPx * 2f)
        val availH = max(80f, canvasSize.height.toFloat() - padPx * 2f)
        val fitZoom = min(availW / (contentW * density), availH / (contentH * density)).coerceIn(0.42f, 1.35f)
        val centerX = (minX + maxX) / 2f
        val centerY = (minY + maxY) / 2f
        zoom = fitZoom
        panOffset = Offset(-centerX * density * fitZoom, -centerY * density * fitZoom)
    }

    LaunchedEffect(canvasSize, hasAutoFitted) {
        if (!hasAutoFitted && canvasSize.width > 0 && canvasSize.height > 0 && layoutNodes.isNotEmpty()) {
            fitToCanvas(layoutNodes)
            hasAutoFitted = true
        }
    }

    fun buildUpdatedNote(base: Note = currentMetaNote): Note {
        val viewport = buildJsonObject {
            put("x", (panOffset.x / density).roundToInt())
            put("y", (panOffset.y / density).roundToInt())
            put("zoom", ((zoom * 100f).roundToInt() / 100.0))
        }
        val nodesJson = buildJsonObject {
            for ((k, node) in nodesMap) {
                put(k, RunNoteJson.parseToJsonElement(RunNoteJson.encodeToString(node)))
            }
        }
        val newContent = buildJsonObject {
            put("layout", layoutMode)
            put("viewport", viewport)
            put("rootId", rootId)
            put("nodes", nodesJson)
        }
        return base.copy(title = title, content = newContent)
    }

    fun commitSave(base: Note = currentMetaNote) {
        val updated = buildUpdatedNote(base)
        currentMetaNote = updated
        hasPendingChanges = false
        hasViewportChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    // Auto-save debounced title edits & flush on leave
    LaunchedEffect(title) {
        if (title != currentMetaNote.title) {
            hasPendingChanges = true
            saveStatus = "未保存"
            delay(600)
            commitSave()
        }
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

    DisposableEffect(lifecycleOwner, note.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushPendingIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushPendingIfNeeded()
        }
    }

    BackHandler {
        flushPendingIfNeeded()
        onBack()
    }

    fun pushUndoSnapshot() {
        undoStack.add(MindMapSnapshot(layout = layoutMode, nodes = nodesMap.toMap()))
        if (undoStack.size > MAX_HISTORY_SIZE) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
    }

    fun mutateWithUndo(action: () -> Unit) {
        pushUndoSnapshot()
        action()
        commitSave()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.add(MindMapSnapshot(layout = layoutMode, nodes = nodesMap.toMap()))
        val prev = undoStack.removeAt(undoStack.lastIndex)
        layoutMode = prev.layout
        nodesMap.clear()
        nodesMap.putAll(prev.nodes)
        if (selectedNodeId != null && !nodesMap.containsKey(selectedNodeId)) {
            selectedNodeId = null
        }
        commitSave()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(MindMapSnapshot(layout = layoutMode, nodes = nodesMap.toMap()))
        val next = redoStack.removeAt(redoStack.lastIndex)
        layoutMode = next.layout
        nodesMap.clear()
        nodesMap.putAll(next.nodes)
        if (selectedNodeId != null && !nodesMap.containsKey(selectedNodeId)) {
            selectedNodeId = null
        }
        commitSave()
    }

    fun pickBranchColorHex(parent: MindMapNode, siblingIndex: Int): String {
        if (parent.id == rootId) {
            val paletteIdx = (siblingIndex % (MorandiPalette.size - 1)) + 1
            return MorandiPalette[paletteIdx].hex(colors.isDark)
        }
        return parent.color.ifBlank { MorandiPalette[1].hex(colors.isDark) }
    }

    fun addChildNode(parentId: String, openEditor: Boolean = true) {
        val parent = nodesMap[parentId] ?: return
        val siblings = sortedChildren(parentId, nodesMap)
        val newOrder = (siblings.maxOfOrNull { it.order } ?: -1) + 1
        val newId = "n_${UUID.randomUUID().toString().take(8)}"
        val childColor = pickBranchColorHex(parent, siblings.size)
        val newNode = MindMapNode(
            id = newId,
            parentId = parentId,
            text = "新分支",
            color = childColor,
            collapsed = false,
            order = newOrder,
        )
        mutateWithUndo {
            if (parent.collapsed) {
                nodesMap[parentId] = parent.copy(collapsed = false)
            }
            nodesMap[newId] = newNode
        }
        selectedNodeId = newId
        if (openEditor) {
            editingNode = newNode
        }
    }

    fun addSiblingNode(targetId: String, openEditor: Boolean = true) {
        val target = nodesMap[targetId] ?: return
        val parentId = target.parentId ?: return
        val parent = nodesMap[parentId] ?: return
        val siblings = sortedChildren(parentId, nodesMap)
        val idx = siblings.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
        val newId = "n_${UUID.randomUUID().toString().take(8)}"
        val colorHex = if (parentId == rootId) {
            pickBranchColorHex(parent, siblings.size)
        } else {
            target.color.ifBlank { parent.color }
        }
        val newNode = MindMapNode(
            id = newId,
            parentId = parentId,
            text = "新分支",
            color = colorHex,
            collapsed = false,
            order = idx + 1,
        )
        mutateWithUndo {
            val reordered = siblings.toMutableList()
            reordered.add(idx + 1, newNode)
            for (i in reordered.indices) {
                val n = reordered[i]
                nodesMap[n.id] = n.copy(order = i)
            }
        }
        selectedNodeId = newId
        if (openEditor) {
            editingNode = nodesMap[newId] ?: newNode
        }
    }

    fun toggleCollapse(nodeId: String) {
        val target = nodesMap[nodeId] ?: return
        val hasKids = nodesMap.values.any { it.parentId == nodeId }
        if (!hasKids) return
        mutateWithUndo {
            nodesMap[nodeId] = target.copy(collapsed = !target.collapsed)
        }
    }

    fun moveSiblingOrder(nodeId: String, delta: Int) {
        val target = nodesMap[nodeId] ?: return
        val parentId = target.parentId ?: return
        val siblings = sortedChildren(parentId, nodesMap)
        val idx = siblings.indexOfFirst { it.id == nodeId }
        val nextIdx = idx + delta
        if (idx < 0 || nextIdx < 0 || nextIdx >= siblings.size) return
        mutateWithUndo {
            val mutable = siblings.toMutableList()
            val item = mutable.removeAt(idx)
            mutable.add(nextIdx, item)
            for (i in mutable.indices) {
                val n = mutable[i]
                nodesMap[n.id] = n.copy(order = i)
            }
        }
    }

    fun reparentNode(nodeId: String, newParentId: String) {
        if (nodeId == rootId || nodeId == newParentId) return
        val target = nodesMap[nodeId] ?: return
        val newParent = nodesMap[newParentId] ?: return
        if (target.parentId == newParentId) return
        val subtree = collectSubtreeIds(nodeId, nodesMap)
        if (newParentId in subtree) return

        val oldParentId = target.parentId
        mutateWithUndo {
            if (newParent.collapsed) {
                nodesMap[newParentId] = newParent.copy(collapsed = false)
            }
            val newSiblings = sortedChildren(newParentId, nodesMap).filter { it.id != nodeId }
            val nextOrder = (newSiblings.maxOfOrNull { it.order } ?: -1) + 1
            nodesMap[nodeId] = target.copy(parentId = newParentId, order = nextOrder)
            if (oldParentId != null) {
                val remaining = sortedChildren(oldParentId, nodesMap)
                for (i in remaining.indices) {
                    val sib = remaining[i]
                    if (sib.order != i) {
                        nodesMap[sib.id] = sib.copy(order = i)
                    }
                }
            }
        }
    }

    fun focusOnNode(nodeId: String) {
        var expandedAny = false
        var curParentId = nodesMap[nodeId]?.parentId
        val visited = HashSet<String>()
        while (curParentId != null && visited.add(curParentId)) {
            val anc = nodesMap[curParentId]
            if (anc != null && anc.collapsed) {
                nodesMap[curParentId] = anc.copy(collapsed = false)
                expandedAny = true
            }
            curParentId = anc?.parentId
        }
        val activeLayout = if (expandedAny) {
            hasPendingChanges = true
            computeMindMapLayout(
                rootId = rootId,
                nodesMap = nodesMap.toMap(),
                layoutMode = layoutMode,
                textMeasurer = textMeasurer,
                density = density,
                textPrimary = colors.textPrimary,
                onAccent = colors.onAccent,
            )
        } else {
            layoutNodes
        }
        selectedNodeId = nodeId
        val targetBox = activeLayout[nodeId]
        if (targetBox != null) {
            val targetZoom = zoom.coerceIn(0.8f, 1.4f)
            zoom = targetZoom
            panOffset = Offset(
                x = -targetBox.rect.center.x * density * targetZoom,
                y = -targetBox.rect.center.y * density * targetZoom,
            )
            hasViewportChanges = true
        }
    }

    LaunchedEffect(matchedNodeIds) {
        if (matchedNodeIds.isNotEmpty()) {
            val safeIdx = searchMatchIndex.coerceIn(0, matchedNodeIds.lastIndex)
            searchMatchIndex = safeIdx
            focusOnNode(matchedNodeIds[safeIdx])
        } else {
            searchMatchIndex = 0
        }
    }

    val activeMatchId = if (matchedNodeIds.isNotEmpty()) {
        matchedNodeIds[searchMatchIndex.coerceIn(0, matchedNodeIds.lastIndex)]
    } else {
        null
    }

    fun requestDeleteNode(nodeId: String) {
        if (nodeId == rootId) return
        val target = nodesMap[nodeId] ?: return
        val descCount = countDescendants(nodeId, nodesMap)
        if (descCount > 0) {
            pendingDeleteNode = target
        } else {
            val parentId = target.parentId
            mutateWithUndo {
                deleteSubtree(nodeId, nodesMap)
            }
            selectedNodeId = parentId
        }
    }

    fun switchLayout(nextLayout: String) {
        if (nextLayout == layoutMode) return
        mutateWithUndo {
            layoutMode = nextLayout
        }
        val nextMap = computeMindMapLayout(
            rootId = rootId,
            nodesMap = nodesMap.toMap(),
            layoutMode = nextLayout,
            textMeasurer = textMeasurer,
            density = density,
            textPrimary = colors.textPrimary,
            onAccent = colors.onAccent,
        )
        fitToCanvas(nextMap)
        hasViewportChanges = true
    }

    val selectedNode = selectedNodeId?.let { nodesMap[it] }
    val selectedHasChildren = selectedNode != null && nodesMap.values.any { it.parentId == selectedNode.id }
    val selectedSiblingInfo = remember(selectedNode, nodesSnapshot) {
        if (selectedNode == null || selectedNode.parentId == null) {
            Pair(-1, 0)
        } else {
            val sibs = sortedChildren(selectedNode.parentId, nodesSnapshot)
            Pair(sibs.indexOfFirst { it.id == selectedNode.id }, sibs.size)
        }
    }

    Scaffold(
        containerColor = colors.bgApp,
        modifier = Modifier.imePadding(),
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(RunNoteRadii.sheet),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.border),
                    shadowElevation = 4.dp,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        if (selectedNode != null) {
                            val isRoot = selectedNode.id == rootId
                            val canMoveUp = !isRoot && selectedSiblingInfo.first > 0
                            val canMoveDown = !isRoot && selectedSiblingInfo.first >= 0 && selectedSiblingInfo.first < selectedSiblingInfo.second - 1
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (selectedNode.notes.isNotBlank()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(RunNoteRadii.xs))
                                            .background(colors.bgInset)
                                            .clickable { editingNode = selectedNode }
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Description,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = selectedNode.notes,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ActionPillButton(
                                        icon = Icons.Rounded.SubdirectoryArrowRight,
                                        label = "子节点",
                                        highlighted = true,
                                        onClick = { addChildNode(selectedNode.id, openEditor = true) },
                                    )
                                    if (!isRoot) {
                                        ActionPillButton(
                                            icon = Icons.Rounded.Add,
                                            label = "同级",
                                            onClick = { addSiblingNode(selectedNode.id, openEditor = true) },
                                        )
                                    }
                                    ActionPillButton(
                                        icon = Icons.Rounded.Edit,
                                        label = "编辑",
                                        onClick = { editingNode = selectedNode },
                                    )
                                    if (!isRoot) {
                                        ActionPillButton(
                                            icon = Icons.Rounded.AccountTree,
                                            label = "移至",
                                            onClick = { reparentTargetNode = selectedNode },
                                        )
                                    }
                                    if (selectedHasChildren) {
                                        ActionPillButton(
                                            icon = if (selectedNode.collapsed) Icons.Rounded.UnfoldMore else Icons.Rounded.UnfoldLess,
                                            label = if (selectedNode.collapsed) "展开" else "折叠",
                                            onClick = { toggleCollapse(selectedNode.id) },
                                        )
                                    }
                                    if (!isRoot && selectedSiblingInfo.second > 1) {
                                        ActionPillButton(
                                            icon = Icons.Rounded.ArrowUpward,
                                            label = "上移",
                                            enabled = canMoveUp,
                                            onClick = { moveSiblingOrder(selectedNode.id, -1) },
                                        )
                                        ActionPillButton(
                                            icon = Icons.Rounded.ArrowDownward,
                                            label = "下移",
                                            enabled = canMoveDown,
                                            onClick = { moveSiblingOrder(selectedNode.id, 1) },
                                        )
                                    }
                                    if (!isRoot) {
                                        ActionPillButton(
                                            icon = Icons.Rounded.Delete,
                                            label = "删除",
                                            danger = true,
                                            onClick = { requestDeleteNode(selectedNode.id) },
                                        )
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = colors.bgInset,
                                        border = BorderStroke(1.dp, colors.borderSubtle),
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { selectedNodeId = null },
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "取消选中",
                                                tint = colors.textMuted,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    IconButton(
                                        onClick = { undo() },
                                        enabled = undoStack.isNotEmpty(),
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                                            contentDescription = "撤销",
                                            tint = if (undoStack.isNotEmpty()) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { redo() },
                                        enabled = redoStack.isNotEmpty(),
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Redo,
                                            contentDescription = "重做",
                                            tint = if (redoStack.isNotEmpty()) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    if (viewMode == "canvas") {
                                        IconButton(
                                            onClick = {
                                                fitToCanvas()
                                                hasViewportChanges = true
                                            },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.CenterFocusStrong,
                                                contentDescription = "适应画布",
                                                tint = colors.textSecondary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        LayoutCycleChip(
                                            layoutMode = layoutMode,
                                            onSelectLayout = { switchLayout(it) },
                                        )
                                    }
                                }
                                ActionPillButton(
                                    icon = Icons.Rounded.Add,
                                    label = "分支",
                                    highlighted = true,
                                    onClick = { addChildNode(rootId, openEditor = true) },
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
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        hasPendingChanges = true
                        saveStatus = "未保存"
                    },
                    textStyle = MaterialTheme.typography.titleLarge.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text("导图标题", style = MaterialTheme.typography.titleLarge, color = colors.textMuted)
                        }
                        inner()
                    },
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        showSearch = !showSearch
                        if (!showSearch) {
                            searchQuery = ""
                        }
                    },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "查找节点",
                        tint = if (showSearch || searchQuery.isNotBlank()) colors.accent else colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                PillToggleGroup(
                    options = listOf("canvas" to "画布", "outline" to "大纲"),
                    selectedKey = viewMode,
                    onSelect = { viewMode = it },
                    modifier = Modifier.width(120.dp),
                )
            }

            if (showSearch) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.textPrimary),
                            cursorBrush = SolidColor(colors.accent),
                            singleLine = true,
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text("查找节点或备注", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                                }
                                inner()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (searchQuery.isNotBlank()) {
                            Text(
                                text = if (matchedNodeIds.isEmpty()) "0" else "${searchMatchIndex + 1}/${matchedNodeIds.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (matchedNodeIds.isEmpty()) colors.danger else colors.accent,
                            )
                            IconButton(
                                enabled = matchedNodeIds.size > 1,
                                onClick = {
                                    if (matchedNodeIds.isNotEmpty()) {
                                        val nextIdx = (searchMatchIndex - 1 + matchedNodeIds.size) % matchedNodeIds.size
                                        searchMatchIndex = nextIdx
                                        focusOnNode(matchedNodeIds[nextIdx])
                                    }
                                },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "上一个", modifier = Modifier.size(16.dp), tint = colors.textSecondary)
                            }
                            IconButton(
                                enabled = matchedNodeIds.size > 1,
                                onClick = {
                                    if (matchedNodeIds.isNotEmpty()) {
                                        val nextIdx = (searchMatchIndex + 1) % matchedNodeIds.size
                                        searchMatchIndex = nextIdx
                                        focusOnNode(matchedNodeIds[nextIdx])
                                    }
                                },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "下一个", modifier = Modifier.size(16.dp), tint = colors.textSecondary)
                            }
                        }
                        IconButton(
                            onClick = {
                                searchQuery = ""
                                showSearch = false
                            },
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "关闭查找", modifier = Modifier.size(16.dp), tint = colors.textMuted)
                        }
                    }
                }
            }

            if (viewMode == "canvas") {
                MindMapCanvasPane(
                    rootId = rootId,
                    layoutMode = layoutMode,
                    layoutNodes = layoutNodes,
                    selectedNodeId = selectedNodeId,
                    matchedNodeIds = matchedNodeSet,
                    activeMatchId = activeMatchId,
                    panOffset = panOffset,
                    zoom = zoom,
                    density = density,
                    onCanvasSizeChanged = { canvasSize = it },
                    onTransform = { newPan, newZoom ->
                        panOffset = newPan
                        zoom = newZoom
                        hasViewportChanges = true
                    },
                    onSelectNode = { selectedNodeId = it },
                    onEditNode = { editingNode = it },
                    onToggleCollapse = { toggleCollapse(it) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 10.dp),
                )
            } else {
                MindMapOutlinePane(
                    rootId = rootId,
                    rows = outlineRows,
                    selectedNodeId = selectedNodeId,
                    matchedNodeIds = matchedNodeSet,
                    activeMatchId = activeMatchId,
                    onSelectNode = { selectedNodeId = it },
                    onEditNode = { editingNode = it },
                    onAddChild = { addChildNode(it, openEditor = true) },
                    onToggleCollapse = { toggleCollapse(it) },
                    onMoveOrder = { id, delta -> moveSiblingOrder(id, delta) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 10.dp),
                )
            }
        }
    }

    editingNode?.let { target ->
        MindMapNodeEditDialog(
            target = target,
            rootId = rootId,
            nodesMap = nodesMap,
            nodesSnapshot = nodesSnapshot,
            allTreeRows = allTreeRows,
            onMutateWithUndo = { mutateWithUndo(it) },
            onDismiss = { editingNode = null },
        )
    }

    reparentTargetNode?.let { target ->
        MindMapReparentDialog(
            target = target,
            nodesMap = nodesMap,
            nodesSnapshot = nodesSnapshot,
            allTreeRows = allTreeRows,
            onReparent = { id, newParentId -> reparentNode(id, newParentId) },
            onDismiss = { reparentTargetNode = null },
        )
    }

    pendingDeleteNode?.let { target ->
        MindMapDeleteConfirmDialog(
            target = target,
            nodesMap = nodesMap,
            onMutateWithUndo = { mutateWithUndo(it) },
            onDeleted = { parentId ->
                selectedNodeId = parentId
                pendingDeleteNode = null
            },
            onDismiss = { pendingDeleteNode = null },
        )
    }
}

@Composable
private fun MindMapCanvasPane(
    rootId: String,
    layoutMode: String,
    layoutNodes: Map<String, MindMapLayoutNode>,
    selectedNodeId: String?,
    matchedNodeIds: Set<String>,
    activeMatchId: String?,
    panOffset: Offset,
    zoom: Float,
    density: Float,
    onCanvasSizeChanged: (IntSize) -> Unit,
    onTransform: (Offset, Float) -> Unit,
    onSelectNode: (String?) -> Unit,
    onEditNode: (MindMapNode) -> Unit,
    onToggleCollapse: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val textMeasurer = rememberTextMeasurer()

    val latestLayoutNodes by rememberUpdatedState(layoutNodes)
    val latestSelectedId by rememberUpdatedState(selectedNodeId)
    val latestPan by rememberUpdatedState(panOffset)
    val latestZoom by rememberUpdatedState(zoom)
    val latestDensity by rememberUpdatedState(density)
    val latestOnTransform by rememberUpdatedState(onTransform)
    val latestOnSelect by rememberUpdatedState(onSelectNode)
    val latestOnEdit by rememberUpdatedState(onEditNode)
    val latestOnToggleCollapse by rememberUpdatedState(onToggleCollapse)

    var localSize by remember { mutableStateOf(IntSize.Zero) }
    val latestSize by rememberUpdatedState(localSize)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged {
                    localSize = it
                    onCanvasSizeChanged(it)
                },
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downPos = down.position
                            var moved = false
                            var wasMultiTouch = false
                            var inPinch = false
                            var activePointerId: PointerId = down.id
                            var lastPos = downPos
                            var curPan = latestPan
                            var curZoom = latestZoom

                            var tracking = true
                            while (tracking) {
                                val event = awaitPointerEvent()
                                val activePointers = event.changes.filter { it.pressed }
                                if (activePointers.isEmpty()) {
                                    tracking = false
                                } else if (activePointers.size >= 2) {
                                    wasMultiTouch = true
                                    inPinch = true
                                    moved = true
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val centroid = event.calculateCentroid(useCurrent = true)
                                    val nextZoom = (curZoom * zoomChange).coerceIn(0.35f, 2.6f)
                                    val actualRatio = if (curZoom > 0f) nextZoom / curZoom else 1f
                                    val center = Offset(latestSize.width / 2f, latestSize.height / 2f)
                                    val origin = center + curPan
                                    val newOrigin = centroid - (centroid - origin) * actualRatio + panChange
                                    curZoom = nextZoom
                                    curPan = newOrigin - center
                                    latestOnTransform(curPan, curZoom)
                                    for (ch in event.changes) {
                                        ch.consume()
                                    }
                                } else {
                                    val ch = activePointers.first()
                                    val pos = ch.position
                                    if (inPinch || ch.id != activePointerId) {
                                        inPinch = false
                                        activePointerId = ch.id
                                        lastPos = pos
                                    } else {
                                        if (!moved && (pos - downPos).getDistance() > touchSlop) {
                                            moved = true
                                        }
                                        if (moved) {
                                            val delta = pos - lastPos
                                            if (delta != Offset.Zero) {
                                                curPan += delta
                                                latestOnTransform(curPan, curZoom)
                                                ch.consume()
                                            }
                                        }
                                        lastPos = pos
                                    }
                                }
                            }

                            if (!moved && !wasMultiTouch) {
                                val d = latestDensity
                                val z = latestZoom
                                val center = Offset(latestSize.width / 2f, latestSize.height / 2f)
                                val origin = center + latestPan
                                val worldTap = Offset(
                                    x = (downPos.x - origin.x) / (d * z),
                                    y = (downPos.y - origin.y) / (d * z),
                                )
                                // 1. Check collapse/expand +N badge hit first
                                val badgeHit = latestLayoutNodes.values.firstOrNull { item ->
                                    val bRect = item.collapseBadgeRect
                                    bRect != null && bRect.inflate(10f / z.coerceAtLeast(0.6f)).contains(worldTap)
                                }
                                if (badgeHit != null) {
                                    latestOnToggleCollapse(badgeHit.node.id)
                                    latestOnSelect(badgeHit.node.id)
                                } else {
                                    // 2. Check node rect hit
                                    val slopDp = (6f / z.coerceAtLeast(0.6f)).coerceAtMost(14f)
                                    val nodeHit = latestLayoutNodes.values.firstOrNull { item ->
                                        item.rect.inflate(slopDp).contains(worldTap)
                                    }
                                    if (nodeHit != null) {
                                        if (latestSelectedId == nodeHit.node.id) {
                                            latestOnEdit(nodeHit.node)
                                        } else {
                                            latestOnSelect(nodeHit.node.id)
                                        }
                                    } else {
                                        latestOnSelect(null)
                                    }
                                }
                            }
                        }
                    },
            ) {
                val origin = Offset(size.width / 2f + panOffset.x, size.height / 2f + panOffset.y)

                // Soft dot-grid background
                val dotStepPx = (24f * density * zoom).coerceIn(14f, 64f)
                val dotColor = colors.borderSubtle.copy(alpha = if (colors.isDark) 0.55f else 0.85f)
                val startX = ((origin.x % dotStepPx) + dotStepPx) % dotStepPx
                val startY = ((origin.y % dotStepPx) + dotStepPx) % dotStepPx
                var gx = startX
                while (gx < size.width) {
                    var gy = startY
                    while (gy < size.height) {
                        drawCircle(color = dotColor, radius = 1.2f * density, center = Offset(gx, gy))
                        gy += dotStepPx
                    }
                    gx += dotStepPx
                }

                withTransform({
                    translate(left = origin.x, top = origin.y)
                    scale(scaleX = zoom, scaleY = zoom, pivot = Offset.Zero)
                }) {
                    // 1. Draw smooth curved Bezier edges
                    for (child in layoutNodes.values) {
                        val parentId = child.node.parentId
                        val parent = if (parentId != null) layoutNodes[parentId] else null
                        if (parent != null) {
                            val branchColor = resolveMindMapColor(child.node.color, colors.isDark, colors.accent)
                            val strokeW = (if (child.depth == 1) 2.4f else 1.8f) * density
                            val path = Path()
                            if (layoutMode == "down") {
                                val start = Offset(parent.rect.center.x * density, parent.rect.bottom * density)
                                val end = Offset(child.rect.center.x * density, child.rect.top * density)
                                val midY = (start.y + end.y) / 2f
                                path.moveTo(start.x, start.y)
                                path.cubicTo(start.x, midY, end.x, midY, end.x, end.y)
                            } else {
                                val isLeft = child.side < 0
                                val startXEdge = if (isLeft) parent.rect.left else parent.rect.right
                                val endXEdge = if (isLeft) child.rect.right else child.rect.left
                                val start = Offset(startXEdge * density, parent.rect.center.y * density)
                                val end = Offset(endXEdge * density, child.rect.center.y * density)
                                val dx = abs(end.x - start.x) * 0.52f
                                val c1x = if (isLeft) start.x - dx else start.x + dx
                                val c2x = if (isLeft) end.x + dx else end.x - dx
                                path.moveTo(start.x, start.y)
                                path.cubicTo(c1x, start.y, c2x, end.y, end.x, end.y)
                            }
                            drawPath(
                                path = path,
                                color = branchColor.copy(alpha = 0.72f),
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                        }
                    }

                    // 2. Draw nodes & collapse badges
                    for (item in layoutNodes.values) {
                        val isRoot = item.node.id == rootId
                        val isSelected = item.node.id == selectedNodeId
                        val isMatched = item.node.id in matchedNodeIds
                        val isActiveMatch = item.node.id == activeMatchId
                        val nodeColor = resolveMindMapColor(item.node.color, colors.isDark, colors.accent)
                        val leftPx = item.rect.left * density
                        val topPx = item.rect.top * density
                        val widthPx = item.rect.width * density
                        val heightPx = item.rect.height * density
                        val cornerDp = when {
                            isRoot -> 16f
                            item.depth == 1 -> 13f
                            else -> 11f
                        }
                        val corner = CornerRadius(cornerDp * density, cornerDp * density)

                        // Soft selection or search match outer halo
                        if (isSelected || isMatched) {
                            val haloPad = (if (isActiveMatch) 5.5f else 4.5f) * density
                            val haloColor = if (isMatched) {
                                colors.amber.copy(alpha = if (isActiveMatch) 0.35f else 0.22f)
                            } else {
                                colors.accent.copy(alpha = if (colors.isDark) 0.28f else 0.18f)
                            }
                            drawRoundRect(
                                color = haloColor,
                                topLeft = Offset(leftPx - haloPad, topPx - haloPad),
                                size = Size(widthPx + haloPad * 2f, heightPx + haloPad * 2f),
                                cornerRadius = CornerRadius((cornerDp + 4f) * density, (cornerDp + 4f) * density),
                            )
                        }

                        // Fill
                        val fillColor = when {
                            isRoot -> nodeColor
                            item.depth == 1 -> colors.bgSurface
                            else -> colors.bgInset
                        }
                        drawRoundRect(
                            color = fillColor,
                            topLeft = Offset(leftPx, topPx),
                            size = Size(widthPx, heightPx),
                            cornerRadius = corner,
                        )

                        // Border
                        val borderColor = when {
                            isActiveMatch -> colors.amber
                            isSelected -> colors.accent
                            isMatched -> colors.amber.copy(alpha = 0.85f)
                            isRoot -> nodeColor
                            item.depth == 1 -> nodeColor.copy(alpha = 0.55f)
                            else -> colors.border
                        }
                        val borderW = (if (isSelected || isActiveMatch) 2.2f else if (item.depth <= 1 || isMatched) 1.5f else 1.1f) * density
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(leftPx, topPx),
                            size = Size(widthPx, heightPx),
                            cornerRadius = corner,
                            style = Stroke(width = borderW),
                        )

                        // Small Morandi color dot for non-root nodes
                        val dotOffsetPx = if (!isRoot) {
                            val dotRadius = 3.2f * density
                            val dotCx = leftPx + 11f * density
                            val dotCy = topPx + heightPx / 2f
                            drawCircle(color = nodeColor, radius = dotRadius, center = Offset(dotCx, dotCy))
                            10f * density
                        } else {
                            0f
                        }

                        // Minimalist note indicator lines when node has notes
                        val hasNote = item.node.notes.isNotBlank()
                        val noteReservePx = if (hasNote) 12f * density else 0f
                        if (hasNote) {
                            val markColor = if (isRoot) colors.onAccent.copy(alpha = 0.8f) else colors.textMuted
                            val markRight = leftPx + widthPx - 9f * density
                            val markLeft = markRight - 7f * density
                            val midY = topPx + heightPx / 2f
                            drawLine(
                                color = markColor,
                                start = Offset(markLeft, midY - 2f * density),
                                end = Offset(markRight, midY - 2f * density),
                                strokeWidth = 1.4f * density,
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                color = markColor,
                                start = Offset(markLeft, midY + 2f * density),
                                end = Offset(markRight - 2.2f * density, midY + 2f * density),
                                strokeWidth = 1.4f * density,
                                cap = StrokeCap.Round,
                            )
                        }

                        // Clipped label text (strictly contained within capsule)
                        val padH = (if (isRoot) 14f else 11f) * density
                        val padV = 4f * density
                        val innerLeft = leftPx + padH + dotOffsetPx
                        val innerRight = leftPx + widthPx - padH - noteReservePx
                        val innerTop = topPx + padV
                        val innerBottom = topPx + heightPx - padV
                        val tl = item.textLayout
                        val availW = max(1f, innerRight - innerLeft)
                        val tx = if (isRoot) {
                            innerLeft + max(0f, (availW - tl.size.width) / 2f)
                        } else {
                            innerLeft
                        }
                        val ty = topPx + (heightPx - tl.size.height) / 2f

                        clipRect(
                            left = innerLeft,
                            top = innerTop,
                            right = max(innerLeft + 1f, innerRight),
                            bottom = max(innerTop + 1f, innerBottom),
                        ) {
                            drawText(textLayoutResult = tl, topLeft = Offset(tx, ty))
                        }

                        // Collapsed +N badge
                        val badgeRect = item.collapseBadgeRect
                        if (badgeRect != null && item.hiddenDescendantCount > 0) {
                            val bLeft = badgeRect.left * density
                            val bTop = badgeRect.top * density
                            val bW = badgeRect.width * density
                            val bH = badgeRect.height * density
                            val bCorner = CornerRadius(bH / 2f, bH / 2f)
                            drawRoundRect(
                                color = nodeColor,
                                topLeft = Offset(bLeft, bTop),
                                size = Size(bW, bH),
                                cornerRadius = bCorner,
                            )
                            val badgeText = "+${item.hiddenDescendantCount}"
                            val badgeTl = textMeasurer.measure(
                                text = badgeText,
                                style = TextStyle(
                                    color = colors.onAccent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                            )
                            drawText(
                                textLayoutResult = badgeTl,
                                topLeft = Offset(
                                    x = bLeft + (bW - badgeTl.size.width) / 2f,
                                    y = bTop + (bH - badgeTl.size.height) / 2f,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
