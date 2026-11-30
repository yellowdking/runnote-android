package com.yellowdking.runnote.ui.editors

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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SubdirectoryArrowRight
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.data.MindMapNode
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_HISTORY_SIZE = 40

private data class MindMapSnapshot(
    val layout: String,
    val nodes: Map<String, MindMapNode>,
)

private data class MindMapLayoutNode(
    val node: MindMapNode,
    val depth: Int,
    val side: Int, // 0 = root/down, 1 = right, -1 = left
    val rect: Rect, // world dp coordinates
    val textLayout: TextLayoutResult,
    val hiddenDescendantCount: Int,
    val collapseBadgeRect: Rect?, // world dp coordinates
)

private data class OutlineRow(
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
    val textMeasurer = rememberTextMeasurer()

    var title by remember(note.id) { mutableStateOf(note.title) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var viewMode by remember(note.id) { mutableStateOf("canvas") } // "canvas" | "outline"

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
    var pendingDeleteNode by remember(note.id) { mutableStateOf<MindMapNode?>(null) }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var panOffset by remember(note.id) { mutableStateOf(Offset.Zero) } // screen px relative to canvas center
    var zoom by remember(note.id) { mutableFloatStateOf(1f) }
    var hasAutoFitted by remember(note.id) { mutableStateOf(false) }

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
        buildOutlineRows(rootId, nodesSnapshot)
    }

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
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    // Auto-save debounced title edits & flush on leave
    LaunchedEffect(title) {
        if (title != currentMetaNote.title) {
            saveStatus = "未保存"
            delay(600)
            commitSave()
        }
    }

    val latestTitle by rememberUpdatedState(title)
    val latestMeta by rememberUpdatedState(currentMetaNote)
    DisposableEffect(note.id) {
        onDispose {
            if (latestTitle != latestMeta.title) {
                onSaveNote(buildUpdatedNote(latestMeta).copy(title = latestTitle))
            }
        }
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
                                            onClick = { fitToCanvas() },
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
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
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
                PillToggleGroup(
                    options = listOf("canvas" to "画布", "outline" to "大纲"),
                    selectedKey = viewMode,
                    onSelect = { viewMode = it },
                    modifier = Modifier.width(124.dp),
                )
            }

            if (viewMode == "canvas") {
                MindMapCanvasPane(
                    rootId = rootId,
                    layoutMode = layoutMode,
                    layoutNodes = layoutNodes,
                    selectedNodeId = selectedNodeId,
                    panOffset = panOffset,
                    zoom = zoom,
                    density = density,
                    onCanvasSizeChanged = { canvasSize = it },
                    onTransform = { newPan, newZoom ->
                        panOffset = newPan
                        zoom = newZoom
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
        val latestTarget = nodesMap[target.id] ?: target
        var nodeText by remember(latestTarget.id) { mutableStateOf(latestTarget.text) }
        var nodeColor by remember(latestTarget.id) { mutableStateOf(latestTarget.color) }

        AlertDialog(
            onDismissRequest = { editingNode = null },
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(RunNoteRadii.modal),
            title = { Text("编辑节点", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = nodeText,
                        onValueChange = { nodeText = it },
                        placeholder = { Text("输入节点内容") },
                        maxLines = 3,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MorandiColorRow(
                        selectedHex = nodeColor,
                        onSelectHex = { nodeColor = it },
                        swatchSize = 26.dp,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = nodeText.trim().ifEmpty { "节点" }
                        if (trimmed != latestTarget.text || nodeColor != latestTarget.color) {
                            mutateWithUndo {
                                nodesMap[latestTarget.id] = latestTarget.copy(text = trimmed, color = nodeColor)
                            }
                        }
                        editingNode = null
                    },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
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

    pendingDeleteNode?.let { target ->
        val descCount = countDescendants(target.id, nodesMap)
        AlertDialog(
            onDismissRequest = { pendingDeleteNode = null },
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(RunNoteRadii.modal),
            title = { Text("删除分支", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    text = "将同时删除「${target.text.ifBlank { "节点" }}」及其 $descCount 个子节点。",
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val parentId = target.parentId
                        mutateWithUndo {
                            deleteSubtree(target.id, nodesMap)
                        }
                        selectedNodeId = parentId
                        pendingDeleteNode = null
                    },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = colors.onAccent),
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteNode = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

@Composable
private fun LayoutCycleChip(
    layoutMode: String,
    onSelectLayout: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val modes = listOf("balanced" to "双向", "right" to "向右", "down" to "向下")
    val curIdx = modes.indexOfFirst { it.first == layoutMode }.coerceAtLeast(0)
    val nextMode = modes[(curIdx + 1) % modes.size].first
    val curLabel = modes[curIdx].second

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable { onSelectLayout(nextMode) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AccountTree,
                contentDescription = "布局",
                tint = colors.accent,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = curLabel,
                style = MaterialTheme.typography.labelMedium,
                color = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun ActionPillButton(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val containerColor = when {
        !enabled -> colors.bgInset.copy(alpha = 0.5f)
        highlighted -> colors.accent
        danger -> colors.danger.copy(alpha = 0.12f)
        else -> colors.bgInset
    }
    val contentColor = when {
        !enabled -> colors.textMuted.copy(alpha = 0.45f)
        highlighted -> colors.onAccent
        danger -> colors.danger
        else -> colors.textPrimary
    }
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = containerColor,
        border = if (highlighted || danger) null else BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable(enabled = enabled) { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MindMapCanvasPane(
    rootId: String,
    layoutMode: String,
    layoutNodes: Map<String, MindMapLayoutNode>,
    selectedNodeId: String?,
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
                            var multiTouch = false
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
                                    multiTouch = true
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
                                    if (!moved && (pos - downPos).getDistance() > touchSlop) {
                                        moved = true
                                    }
                                    if (moved && !multiTouch) {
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

                            if (!moved && !multiTouch) {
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

                        // Soft selection outer halo
                        if (isSelected) {
                            val haloPad = 4.5f * density
                            drawRoundRect(
                                color = colors.accent.copy(alpha = if (colors.isDark) 0.28f else 0.18f),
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
                            isSelected -> colors.accent
                            isRoot -> nodeColor
                            item.depth == 1 -> nodeColor.copy(alpha = 0.55f)
                            else -> colors.border
                        }
                        val borderW = (if (isSelected) 2.2f else if (item.depth <= 1) 1.5f else 1.1f) * density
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

                        // Clipped label text (strictly contained within capsule)
                        val padH = (if (isRoot) 14f else 11f) * density
                        val padV = 4f * density
                        val innerLeft = leftPx + padH + dotOffsetPx
                        val innerRight = leftPx + widthPx - padH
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

@Composable
private fun MindMapOutlinePane(
    rootId: String,
    rows: List<OutlineRow>,
    selectedNodeId: String?,
    onSelectNode: (String) -> Unit,
    onEditNode: (MindMapNode) -> Unit,
    onAddChild: (String) -> Unit,
    onToggleCollapse: (String) -> Unit,
    onMoveOrder: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(rows, key = { it.node.id }) { row ->
            val isRoot = row.node.id == rootId
            val isSelected = row.node.id == selectedNodeId
            val nodeColor = resolveMindMapColor(row.node.color, colors.isDark, colors.accent)
            val indentDp = (row.depth.coerceAtMost(5) * 16).dp

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = indentDp)
                    .clip(RoundedCornerShape(RunNoteRadii.md))
                    .clickable {
                        if (isSelected) {
                            onEditNode(row.node)
                        } else {
                            onSelectNode(row.node.id)
                        }
                    },
                shape = RoundedCornerShape(RunNoteRadii.md),
                color = when {
                    isRoot -> nodeColor
                    isSelected -> colors.accentSoft
                    else -> colors.bgSurface
                },
                border = BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = when {
                        isSelected -> colors.accent
                        isRoot -> nodeColor
                        else -> colors.borderSubtle
                    },
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (row.childCount > 0) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable { onToggleCollapse(row.node.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (row.node.collapsed) Icons.Rounded.ChevronRight else Icons.Rounded.ExpandMore,
                                contentDescription = if (row.node.collapsed) "展开" else "折叠",
                                tint = if (isRoot) colors.onAccent else colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier.size(26.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (isRoot) colors.onAccent else nodeColor),
                            )
                        }
                    }

                    Text(
                        text = row.node.text.ifBlank { "节点" },
                        style = if (isRoot) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isRoot || row.depth == 1) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isRoot) colors.onAccent else colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    if (row.node.collapsed && row.hiddenDescendantCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = if (isRoot) colors.onAccent.copy(alpha = 0.2f) else nodeColor.copy(alpha = 0.16f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable { onToggleCollapse(row.node.id) },
                        ) {
                            Text(
                                text = "+${row.hiddenDescendantCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isRoot) colors.onAccent else nodeColor,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }

                    if (!isRoot && row.siblingCount > 1 && isSelected) {
                        if (row.siblingIndex > 0) {
                            IconButton(
                                onClick = { onMoveOrder(row.node.id, -1) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = "上移",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        if (row.siblingIndex < row.siblingCount - 1) {
                            IconButton(
                                onClick = { onMoveOrder(row.node.id, 1) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDownward,
                                    contentDescription = "下移",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { onAddChild(row.node.id) },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "添加子节点",
                            tint = if (isRoot) colors.onAccent else colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

private fun resolveMindMapColor(raw: String?, isDark: Boolean, fallback: Color): Color {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return fallback
    val named = MorandiPalette.firstOrNull { it.id.equals(clean, ignoreCase = true) }
    if (named != null) return named.color(isDark)
    return parseHexColor(clean, fallback)
}

private fun sortedChildren(parentId: String, nodesMap: Map<String, MindMapNode>): List<MindMapNode> {
    return nodesMap.values
        .filter { it.parentId == parentId }
        .sortedWith(compareBy<MindMapNode> { it.order }.thenBy { it.id })
}

private fun countDescendants(nodeId: String, nodesMap: Map<String, MindMapNode>): Int {
    val visited = HashSet<String>()
    fun walk(id: String): Int {
        var total = 0
        for (n in nodesMap.values) {
            if (n.parentId == id && visited.add(n.id)) {
                total += 1 + walk(n.id)
            }
        }
        return total
    }
    visited.add(nodeId)
    return walk(nodeId)
}

private fun deleteSubtree(nodeId: String, nodesMap: MutableMap<String, MindMapNode>) {
    val children = nodesMap.values.filter { it.parentId == nodeId }.map { it.id }
    for (childId in children) {
        deleteSubtree(childId, nodesMap)
    }
    nodesMap.remove(nodeId)
}

private fun buildOutlineRows(rootId: String, nodesMap: Map<String, MindMapNode>): List<OutlineRow> {
    val rows = ArrayList<OutlineRow>()
    val visited = HashSet<String>()

    fun walk(id: String, depth: Int, siblingIndex: Int, siblingCount: Int) {
        if (!visited.add(id)) return
        val node = nodesMap[id] ?: return
        val children = sortedChildren(id, nodesMap)
        val hidden = if (node.collapsed) countDescendants(id, nodesMap) else 0
        rows.add(
            OutlineRow(
                node = node,
                depth = depth,
                childCount = children.size,
                hiddenDescendantCount = hidden,
                siblingIndex = siblingIndex,
                siblingCount = siblingCount,
            ),
        )
        if (!node.collapsed) {
            for (i in children.indices) {
                walk(children[i].id, depth + 1, i, children.size)
            }
        }
    }

    walk(rootId, 0, 0, 1)
    return rows
}

private data class MeasuredNodeBox(
    val node: MindMapNode,
    val depth: Int,
    val widthDp: Float,
    val heightDp: Float,
    val textLayout: TextLayoutResult,
    val hiddenDescendantCount: Int,
)

private fun computeMindMapLayout(
    rootId: String,
    nodesMap: Map<String, MindMapNode>,
    layoutMode: String,
    textMeasurer: TextMeasurer,
    density: Float,
    textPrimary: Color,
    onAccent: Color,
): Map<String, MindMapLayoutNode> {
    val rootNode = nodesMap[rootId] ?: return emptyMap()
    val childrenByParent = HashMap<String, List<MindMapNode>>()
    for (n in nodesMap.values) {
        val pid = n.parentId
        if (pid != null) {
            val list = (childrenByParent[pid] ?: emptyList()) + n
            childrenByParent[pid] = list
        }
    }
    for (k in childrenByParent.keys.toList()) {
        childrenByParent[k] = childrenByParent[k].orEmpty().sortedWith(compareBy<MindMapNode> { it.order }.thenBy { it.id })
    }

    val measured = HashMap<String, MeasuredNodeBox>()
    val visitedMeasure = HashSet<String>()

    fun measureRec(id: String, depth: Int) {
        if (!visitedMeasure.add(id)) return
        val node = nodesMap[id] ?: return
        val isRoot = id == rootId
        val minW = if (isRoot) 104f else 84f
        val maxW = if (isRoot) 190f else 180f
        val padH = if (isRoot) 14f else 11f
        val dotExtra = if (isRoot) 0f else 10f
        val maxTextDp = maxW - padH * 2f - dotExtra
        val maxTextPx = (maxTextDp * density).roundToInt().coerceAtLeast(1)

        val style = TextStyle(
            color = if (isRoot) onAccent else textPrimary,
            fontSize = when {
                isRoot -> 15.sp
                depth == 1 -> 13.5.sp
                else -> 12.5.sp
            },
            fontWeight = when {
                isRoot -> FontWeight.SemiBold
                depth == 1 -> FontWeight.Medium
                else -> FontWeight.Normal
            },
            textAlign = if (isRoot) TextAlign.Center else TextAlign.Start,
            lineHeight = when {
                isRoot -> 20.sp
                depth == 1 -> 18.sp
                else -> 17.sp
            },
        )
        val tl = textMeasurer.measure(
            text = node.text.ifBlank { "节点" },
            style = style,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = maxTextPx),
        )
        val textWDp = tl.size.width / density
        val textHDp = tl.size.height / density
        val padV = when {
            isRoot -> 11f
            depth == 1 -> 9f
            else -> 7f
        }
        val boxW = (textWDp + padH * 2f + dotExtra + 2f).coerceIn(minW, maxW)
        val minH = if (isRoot) 44f else 36f
        val boxH = max(minH, textHDp + padV * 2f)
        val hiddenCount = if (node.collapsed) countDescendants(id, nodesMap) else 0

        measured[id] = MeasuredNodeBox(
            node = node,
            depth = depth,
            widthDp = boxW,
            heightDp = boxH,
            textLayout = tl,
            hiddenDescendantCount = hiddenCount,
        )

        if (!node.collapsed) {
            val kids = childrenByParent[id].orEmpty()
            for (child in kids) {
                measureRec(child.id, depth + 1)
            }
        }
    }

    measureRec(rootNode.id, 0)
    val rootBox = measured[rootNode.id] ?: return emptyMap()
    val result = LinkedHashMap<String, MindMapLayoutNode>()

    fun makeBadgeRect(rect: Rect, side: Int, hiddenCount: Int): Rect? {
        if (hiddenCount <= 0) return null
        val badgeW = if (hiddenCount >= 10) 28f else 22f
        val badgeH = 18f
        return when {
            layoutMode == "down" -> Rect(
                left = rect.center.x - badgeW / 2f,
                top = rect.bottom + 4f,
                right = rect.center.x + badgeW / 2f,
                bottom = rect.bottom + 4f + badgeH,
            )
            side < 0 -> Rect(
                left = rect.left - 4f - badgeW,
                top = rect.center.y - badgeH / 2f,
                right = rect.left - 4f,
                bottom = rect.center.y + badgeH / 2f,
            )
            else -> Rect(
                left = rect.right + 4f,
                top = rect.center.y - badgeH / 2f,
                right = rect.right + 4f + badgeW,
                bottom = rect.center.y + badgeH / 2f,
            )
        }
    }

    if (layoutMode == "down") {
        val hGap = 18f
        val vGap = 44f
        val subWidths = HashMap<String, Float>()
        val visW = HashSet<String>()

        fun calcWidth(id: String): Float {
            if (!visW.add(id)) return 100f
            val box = measured[id] ?: return 100f
            val kids = if (box.node.collapsed) emptyList() else childrenByParent[id].orEmpty().filter { measured.containsKey(it.id) }
            val w = if (kids.isEmpty()) {
                box.widthDp
            } else {
                var sum = 0f
                for (i in kids.indices) {
                    if (i > 0) sum += hGap
                    sum += calcWidth(kids[i].id)
                }
                max(box.widthDp, sum)
            }
            subWidths[id] = w
            return w
        }

        val visPlace = HashSet<String>()
        fun placeDown(id: String, leftX: Float, topY: Float) {
            if (!visPlace.add(id)) return
            val box = measured[id] ?: return
            val subW = subWidths[id] ?: box.widthDp
            val cx = leftX + subW / 2f
            val rect = Rect(
                left = cx - box.widthDp / 2f,
                top = topY,
                right = cx + box.widthDp / 2f,
                bottom = topY + box.heightDp,
            )
            result[id] = MindMapLayoutNode(
                node = box.node,
                depth = box.depth,
                side = 0,
                rect = rect,
                textLayout = box.textLayout,
                hiddenDescendantCount = box.hiddenDescendantCount,
                collapseBadgeRect = makeBadgeRect(rect, 0, box.hiddenDescendantCount),
            )
            if (!box.node.collapsed) {
                val kids = childrenByParent[id].orEmpty().filter { measured.containsKey(it.id) }
                if (kids.isNotEmpty()) {
                    var totalKidsW = 0f
                    for (i in kids.indices) {
                        if (i > 0) totalKidsW += hGap
                        totalKidsW += subWidths[kids[i].id] ?: 100f
                    }
                    var curX = cx - totalKidsW / 2f
                    val childTopY = rect.bottom + vGap
                    for (child in kids) {
                        val cw = subWidths[child.id] ?: 100f
                        placeDown(child.id, curX, childTopY)
                        curX += cw + hGap
                    }
                }
            }
        }

        val totalW = calcWidth(rootId)
        placeDown(rootId, -totalW / 2f, -rootBox.heightDp / 2f)
        return result
    }

    // Horizontal layouts: "right" or "balanced"
    val hGap = 42f
    val vGap = 16f
    val subHeights = HashMap<String, Float>()
    val visH = HashSet<String>()

    fun calcHeight(id: String): Float {
        if (!visH.add(id)) return 44f
        val box = measured[id] ?: return 44f
        val kids = if (box.node.collapsed) emptyList() else childrenByParent[id].orEmpty().filter { measured.containsKey(it.id) }
        val h = if (kids.isEmpty()) {
            box.heightDp
        } else {
            var sum = 0f
            for (i in kids.indices) {
                if (i > 0) sum += vGap
                sum += calcHeight(kids[i].id)
            }
            max(box.heightDp, sum)
        }
        subHeights[id] = h
        return h
    }

    val visPlace = HashSet<String>()
    fun placeHorizontal(id: String, anchorX: Float, topY: Float, side: Int) {
        if (!visPlace.add(id)) return
        val box = measured[id] ?: return
        val subH = subHeights[id] ?: box.heightDp
        val cy = topY + subH / 2f
        val left = if (side < 0) anchorX - box.widthDp else anchorX
        val rect = Rect(
            left = left,
            top = cy - box.heightDp / 2f,
            right = left + box.widthDp,
            bottom = cy + box.heightDp / 2f,
        )
        result[id] = MindMapLayoutNode(
            node = box.node,
            depth = box.depth,
            side = side,
            rect = rect,
            textLayout = box.textLayout,
            hiddenDescendantCount = box.hiddenDescendantCount,
            collapseBadgeRect = makeBadgeRect(rect, side, box.hiddenDescendantCount),
        )
        if (!box.node.collapsed) {
            val kids = childrenByParent[id].orEmpty().filter { measured.containsKey(it.id) }
            if (kids.isNotEmpty()) {
                var totalKidsH = 0f
                for (i in kids.indices) {
                    if (i > 0) totalKidsH += vGap
                    totalKidsH += subHeights[kids[i].id] ?: 44f
                }
                var curY = cy - totalKidsH / 2f
                val nextAnchorX = if (side < 0) rect.left - hGap else rect.right + hGap
                for (child in kids) {
                    val ch = subHeights[child.id] ?: 44f
                    placeHorizontal(child.id, nextAnchorX, curY, side)
                    curY += ch + vGap
                }
            }
        }
    }

    // Place root centered at (0, 0)
    val rootRect = Rect(
        left = -rootBox.widthDp / 2f,
        top = -rootBox.heightDp / 2f,
        right = rootBox.widthDp / 2f,
        bottom = rootBox.heightDp / 2f,
    )
    result[rootId] = MindMapLayoutNode(
        node = rootBox.node,
        depth = 0,
        side = 0,
        rect = rootRect,
        textLayout = rootBox.textLayout,
        hiddenDescendantCount = rootBox.hiddenDescendantCount,
        collapseBadgeRect = makeBadgeRect(rootRect, 1, rootBox.hiddenDescendantCount),
    )

    if (!rootBox.node.collapsed) {
        val rootKids = childrenByParent[rootId].orEmpty().filter { measured.containsKey(it.id) }
        for (child in rootKids) {
            calcHeight(child.id)
        }
        val rightKids = ArrayList<MindMapNode>()
        val leftKids = ArrayList<MindMapNode>()
        if (layoutMode == "balanced" && rootKids.size >= 2) {
            val split = (rootKids.size + 1) / 2
            for (i in rootKids.indices) {
                if (i < split) rightKids.add(rootKids[i]) else leftKids.add(rootKids[i])
            }
        } else {
            rightKids.addAll(rootKids)
        }

        if (rightKids.isNotEmpty()) {
            var totalR = 0f
            for (i in rightKids.indices) {
                if (i > 0) totalR += vGap
                totalR += subHeights[rightKids[i].id] ?: 44f
            }
            var curY = -totalR / 2f
            for (child in rightKids) {
                val ch = subHeights[child.id] ?: 44f
                placeHorizontal(child.id, rootRect.right + hGap, curY, 1)
                curY += ch + vGap
            }
        }

        if (leftKids.isNotEmpty()) {
            var totalL = 0f
            for (i in leftKids.indices) {
                if (i > 0) totalL += vGap
                totalL += subHeights[leftKids[i].id] ?: 44f
            }
            var curY = -totalL / 2f
            for (child in leftKids) {
                val ch = subHeights[child.id] ?: 44f
                placeHorizontal(child.id, rootRect.left - hGap, curY, -1)
                curY += ch + vGap
            }
        }
    }

    return result
}
