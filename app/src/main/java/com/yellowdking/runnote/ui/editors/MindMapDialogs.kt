package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.core.links.NoteLinkRef
import com.yellowdking.runnote.data.MindMapNode
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun MindMapNodeEditDialog(
    target: MindMapNode,
    rootId: String,
    nodesMap: SnapshotStateMap<String, MindMapNode>,
    nodesSnapshot: Map<String, MindMapNode>,
    allTreeRows: List<OutlineRow>,
    onMutateWithUndo: (() -> Unit) -> Unit,
    mountedNotes: List<NoteLinkRef> = emptyList(),
    canManageMounts: Boolean = false,
    onOpenMountedNote: (NoteLinkRef) -> Unit = {},
    onUnmountNote: (NoteLinkRef) -> Unit = {},
    onAddMountClick: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val latestTarget = nodesMap[target.id] ?: target
    val isRoot = latestTarget.id == rootId
    var nodeText by remember(latestTarget.id) { mutableStateOf(latestTarget.text) }
    var nodeNotes by remember(latestTarget.id) { mutableStateOf(latestTarget.notes) }
    var nodeColor by remember(latestTarget.id) { mutableStateOf(latestTarget.color) }
    var nodeParentId by remember(latestTarget.id) { mutableStateOf(latestTarget.parentId) }
    var showParentPicker by remember(latestTarget.id) { mutableStateOf(false) }
    val validParents = remember(latestTarget.id, allTreeRows, nodesSnapshot) {
        if (isRoot) {
            emptyList()
        } else {
            val forbidden = collectSubtreeIds(latestTarget.id, nodesSnapshot)
            allTreeRows.filter { it.node.id !in forbidden }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(RunNoteRadii.modal),
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("编辑节点", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = nodeText,
                    onValueChange = { nodeText = it },
                    label = { Text("内容") },
                    placeholder = { Text("输入节点内容") },
                    maxLines = 3,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = nodeNotes,
                    onValueChange = { nodeNotes = it },
                    label = { Text("备注") },
                    placeholder = { Text("补充说明") },
                    maxLines = 4,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                MorandiColorRow(
                    selectedHex = nodeColor,
                    onSelectHex = { nodeColor = it },
                    swatchSize = 26.dp,
                )
                if (canManageMounts) {
                    NodeMountedNotesSection(
                        mountedNotes = mountedNotes,
                        onOpenNote = onOpenMountedNote,
                        onUnmountNote = onUnmountNote,
                        onAddMountClick = onAddMountClick,
                    )
                }
                if (!isRoot && validParents.isNotEmpty()) {
                    val parentLabel = validParents.firstOrNull { it.node.id == nodeParentId }?.node?.text?.ifBlank { "节点" }
                        ?: "选择父节点"
                    Text("父节点", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(RunNoteRadii.sm))
                            .clickable { showParentPicker = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = parentLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "更改",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.accent,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = nodeText.trim().ifEmpty { "节点" }
                    val trimmedNotes = nodeNotes.trim()
                    val parentChanged = !isRoot && nodeParentId != null && nodeParentId != latestTarget.parentId
                    if (trimmed != latestTarget.text ||
                        trimmedNotes != latestTarget.notes ||
                        nodeColor != latestTarget.color ||
                        parentChanged
                    ) {
                        onMutateWithUndo {
                            var updatedTarget = latestTarget.copy(
                                text = trimmed,
                                notes = trimmedNotes,
                                color = nodeColor,
                            )
                            if (parentChanged && nodeParentId != null) {
                                val newParentId = nodeParentId!!
                                val forbidden = collectSubtreeIds(latestTarget.id, nodesMap)
                                if (newParentId !in forbidden && nodesMap.containsKey(newParentId)) {
                                    val oldParentId = latestTarget.parentId
                                    val newParent = nodesMap[newParentId]
                                    if (newParent != null && newParent.collapsed) {
                                        nodesMap[newParentId] = newParent.copy(collapsed = false)
                                    }
                                    val newSibs = sortedChildren(newParentId, nodesMap).filter { it.id != latestTarget.id }
                                    val nextOrder = (newSibs.maxOfOrNull { it.order } ?: -1) + 1
                                    updatedTarget = updatedTarget.copy(parentId = newParentId, order = nextOrder)
                                    nodesMap[latestTarget.id] = updatedTarget
                                    if (oldParentId != null) {
                                        val oldSibs = sortedChildren(oldParentId, nodesMap)
                                        for (i in oldSibs.indices) {
                                            val s = oldSibs[i]
                                            if (s.order != i) nodesMap[s.id] = s.copy(order = i)
                                        }
                                    }
                                } else {
                                    nodesMap[latestTarget.id] = updatedTarget
                                }
                            } else {
                                nodesMap[latestTarget.id] = updatedTarget
                            }
                        }
                    }
                    onDismiss()
                },
                shape = RoundedCornerShape(RunNoteRadii.pill),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            ) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )

    if (showParentPicker) {
        AlertDialog(
            onDismissRequest = { showParentPicker = false },
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(RunNoteRadii.modal),
            title = {
                com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
                Text("选择父节点", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium)
            },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(validParents, key = { it.node.id }) { cand ->
                        val isCur = cand.node.id == nodeParentId
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            color = if (isCur) colors.accentSoft else colors.bgInset,
                            border = BorderStroke(1.dp, if (isCur) colors.accent else colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (cand.depth.coerceAtMost(5) * 12).dp)
                                .clip(RoundedCornerShape(RunNoteRadii.sm))
                                .clickable {
                                    nodeParentId = cand.node.id
                                    showParentPicker = false
                                },
                        ) {
                            Text(
                                text = cand.node.text.ifBlank { "节点" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCur) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showParentPicker = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

@Composable
internal fun MindMapReparentDialog(
    target: MindMapNode,
    nodesMap: Map<String, MindMapNode>,
    nodesSnapshot: Map<String, MindMapNode>,
    allTreeRows: List<OutlineRow>,
    onReparent: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val latestTarget = nodesMap[target.id] ?: target
    val forbidden = remember(latestTarget.id, nodesSnapshot) {
        collectSubtreeIds(latestTarget.id, nodesSnapshot)
    }
    val candidates = remember(allTreeRows, forbidden) {
        allTreeRows.filter { it.node.id !in forbidden }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(RunNoteRadii.modal),
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("移动至父节点", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium)
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(candidates, key = { it.node.id }) { cand ->
                    val isCurrentParent = cand.node.id == latestTarget.parentId
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = if (isCurrentParent) colors.accentSoft else colors.bgInset,
                        border = BorderStroke(1.dp, if (isCurrentParent) colors.accent else colors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (cand.depth.coerceAtMost(5) * 12).dp)
                            .clip(RoundedCornerShape(RunNoteRadii.sm))
                            .clickable {
                                onReparent(latestTarget.id, cand.node.id)
                                onDismiss()
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = cand.node.text.ifBlank { "节点" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrentParent) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isCurrentParent) {
                                Text(
                                    text = "当前",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun MindMapDeleteConfirmDialog(
    target: MindMapNode,
    nodesMap: SnapshotStateMap<String, MindMapNode>,
    onMutateWithUndo: (() -> Unit) -> Unit,
    onDeleted: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val descCount = countDescendants(target.id, nodesMap)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(RunNoteRadii.modal),
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("删除分支", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium)
        },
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
                    onMutateWithUndo {
                        deleteSubtree(target.id, nodesMap)
                    }
                    onDeleted(parentId)
                },
                shape = RoundedCornerShape(RunNoteRadii.pill),
                colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = colors.onAccent),
            ) {
                Text("删除")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun LayoutCycleChip(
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
internal fun ActionPillButton(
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
internal fun MindMapOutlinePane(
    rootId: String,
    rows: List<OutlineRow>,
    selectedNodeId: String?,
    matchedNodeIds: Set<String>,
    activeMatchId: String?,
    onSelectNode: (String) -> Unit,
    onEditNode: (MindMapNode) -> Unit,
    onAddChild: (String) -> Unit,
    onToggleCollapse: (String) -> Unit,
    onMoveOrder: (String, Int) -> Unit,
    mountedNodeCounts: Map<String, Int> = emptyMap(),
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
            val isMatched = row.node.id in matchedNodeIds
            val isActiveMatch = row.node.id == activeMatchId
            val nodeColor = resolveMindMapColor(row.node.color, colors.accent)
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
                    isActiveMatch -> colors.amber.copy(alpha = 0.16f)
                    isSelected -> colors.accentSoft
                    isMatched -> colors.amber.copy(alpha = 0.08f)
                    else -> colors.bgSurface
                },
                border = BorderStroke(
                    width = if (isSelected || isActiveMatch) 1.5.dp else 1.dp,
                    color = when {
                        isActiveMatch -> colors.amber
                        isSelected -> colors.accent
                        isMatched -> colors.amber.copy(alpha = 0.65f)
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

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = row.node.text.ifBlank { "节点" },
                            style = if (isRoot) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isRoot || row.depth == 1) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isRoot) colors.onAccent else colors.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (row.node.notes.isNotBlank()) {
                            Text(
                                text = row.node.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isRoot) colors.onAccent.copy(alpha = 0.82f) else colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    val mountCnt = mountedNodeCounts[row.node.id] ?: 0
                    if (mountCnt > 0) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = if (isRoot) colors.onAccent.copy(alpha = 0.2f) else colors.accentSoft,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Link,
                                    contentDescription = null,
                                    tint = if (isRoot) colors.onAccent else colors.accent,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = mountCnt.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isRoot) colors.onAccent else colors.accent,
                                )
                            }
                        }
                    }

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

internal fun resolveMindMapColor(raw: String?, fallback: Color): Color {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return fallback
    val named = MorandiPalette.firstOrNull {
        it.id.equals(clean, ignoreCase = true) ||
            it.hex.equals(clean, ignoreCase = true) ||
            it.legacyDarkHex.equals(clean, ignoreCase = true)
    }
    if (named != null) return named.color
    return parseHexColor(clean, fallback)
}

internal fun sortedChildren(parentId: String, nodesMap: Map<String, MindMapNode>): List<MindMapNode> {
    return nodesMap.values
        .filter { it.parentId == parentId }
        .sortedWith(compareBy<MindMapNode> { it.order }.thenBy { it.id })
}

internal fun countDescendants(nodeId: String, nodesMap: Map<String, MindMapNode>): Int {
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

internal fun collectSubtreeIds(nodeId: String, nodesMap: Map<String, MindMapNode>): Set<String> {
    val visited = HashSet<String>()
    fun walk(id: String) {
        if (!visited.add(id)) return
        for (n in nodesMap.values) {
            if (n.parentId == id) {
                walk(n.id)
            }
        }
    }
    walk(nodeId)
    return visited
}

internal fun deleteSubtree(nodeId: String, nodesMap: MutableMap<String, MindMapNode>) {
    val children = nodesMap.values.filter { it.parentId == nodeId }.map { it.id }
    for (childId in children) {
        deleteSubtree(childId, nodesMap)
    }
    nodesMap.remove(nodeId)
}

private fun buildChildrenIndex(nodesMap: Map<String, MindMapNode>): Map<String, List<MindMapNode>> {
    val buckets = HashMap<String, MutableList<MindMapNode>>()
    for (n in nodesMap.values) {
        val pid = n.parentId ?: continue
        buckets.getOrPut(pid) { ArrayList() }.add(n)
    }
    for (list in buckets.values) {
        list.sortWith(compareBy<MindMapNode> { it.order }.thenBy { it.id })
    }
    return buckets
}

private fun computeSubtreeCounts(
    rootId: String,
    childrenByParent: Map<String, List<MindMapNode>>,
): Map<String, Int> {
    val counts = HashMap<String, Int>()
    val visited = HashSet<String>()
    fun walk(id: String): Int {
        if (!visited.add(id)) return 0
        var total = 0
        for (child in childrenByParent[id].orEmpty()) {
            total += 1 + walk(child.id)
        }
        counts[id] = total
        return total
    }
    walk(rootId)
    return counts
}

internal fun buildOutlineRows(
    rootId: String,
    nodesMap: Map<String, MindMapNode>,
    ignoreCollapsed: Boolean = false,
): List<OutlineRow> {
    val rows = ArrayList<OutlineRow>()
    val visited = HashSet<String>()
    val childrenByParent = buildChildrenIndex(nodesMap)
    val subtreeCounts = if (!ignoreCollapsed) computeSubtreeCounts(rootId, childrenByParent) else emptyMap()

    fun walk(id: String, depth: Int, siblingIndex: Int, siblingCount: Int) {
        if (!visited.add(id)) return
        val node = nodesMap[id] ?: return
        val children = childrenByParent[id].orEmpty()
        val hidden = if (!ignoreCollapsed && node.collapsed) subtreeCounts[id] ?: 0 else 0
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
        if (ignoreCollapsed || !node.collapsed) {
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

internal fun computeMindMapLayout(
    rootId: String,
    nodesMap: Map<String, MindMapNode>,
    layoutMode: String,
    textMeasurer: TextMeasurer,
    density: Float,
    textPrimary: Color,
    onAccent: Color,
    mountedNodeCounts: Map<String, Int> = emptyMap(),
): Map<String, MindMapLayoutNode> {
    val rootNode = nodesMap[rootId] ?: return emptyMap()
    val childrenByParent = buildChildrenIndex(nodesMap)
    val subtreeCounts = computeSubtreeCounts(rootId, childrenByParent)

    val measured = HashMap<String, MeasuredNodeBox>()
    val visitedMeasure = HashSet<String>()

    fun measureRec(id: String, depth: Int) {
        if (!visitedMeasure.add(id)) return
        val node = nodesMap[id] ?: return
        val isRoot = id == rootId
        val minW = if (isRoot) 104f else 84f
        val maxW = if (isRoot) 196f else 188f
        val padH = if (isRoot) 14f else 11f
        val dotExtra = if (isRoot) 0f else 10f
        val noteExtra = if (node.notes.isNotBlank()) 12f else 0f
        val mountExtra = if ((mountedNodeCounts[id] ?: 0) > 0) 14f else 0f
        val maxTextDp = maxW - padH * 2f - dotExtra - noteExtra - mountExtra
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
        val boxW = (textWDp + padH * 2f + dotExtra + noteExtra + mountExtra + 2f).coerceIn(minW, maxW)
        val minH = if (isRoot) 44f else 36f
        val boxH = max(minH, textHDp + padV * 2f)
        val hiddenCount = if (node.collapsed) subtreeCounts[id] ?: 0 else 0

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
