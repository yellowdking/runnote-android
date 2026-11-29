package com.yellowdking.runnote.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.components.formatRelativeTime
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteListScreen(
    notes: List<NoteSummary>,
    searchResults: List<SearchResult>?,
    notebooks: List<Notebook>,
    searchQuery: String,
    selectedType: String?,
    selectedNotebookId: String?,
    favoriteOnly: Boolean,
    trashedOnly: Boolean,
    inboxCount: Int,
    onSearchQueryChange: (String) -> Unit,
    onSelectType: (String?) -> Unit,
    onSelectNotebook: (String?) -> Unit,
    onToggleFavoriteOnly: () -> Unit,
    onToggleTrashedOnly: () -> Unit,
    onOpenNote: (NoteSummary) -> Unit,
    onCreateNote: (String) -> Unit,
    onShareNote: (NoteSummary) -> Unit,
    onTogglePin: (NoteSummary) -> Unit,
    onToggleFavorite: (NoteSummary) -> Unit,
    onDuplicateNote: (NoteSummary) -> Unit,
    onDeleteNote: (NoteSummary, Boolean) -> Unit,
    onRestoreNote: (NoteSummary) -> Unit,
    onOpenSync: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var showCreateSheet by remember { mutableStateOf(false) }
    var actionNote by remember { mutableStateOf<NoteSummary?>(null) }

    Scaffold(
        containerColor = colors.bgApp,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.bgApp,
                    titleContentColor = colors.textPrimary,
                ),
                title = {
                    Text(
                        text = "润记",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSync) {
                        Box {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = "多端同步",
                                tint = colors.textPrimary,
                            )
                            if (inboxCount > 0) {
                                Surface(
                                    shape = CircleShape,
                                    color = colors.accent,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(16.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = if (inboxCount > 9) "9+" else inboxCount.toString(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.onAccent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "设置",
                            tint = colors.textPrimary,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (!trashedOnly) {
                FloatingActionButton(
                    onClick = { showCreateSheet = true },
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    shape = RoundedCornerShape(RunNoteRadii.card),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "新建笔记",
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text("搜索笔记、标签或识图文字", color = colors.textMuted)
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = colors.textMuted,
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清除",
                                tint = colors.textMuted,
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(RunNoteRadii.pill),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.border,
                    focusedContainerColor = colors.bgSurface,
                    unfocusedContainerColor = colors.bgSurface,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )

            // Type filter pills
            val typeOptions: List<Pair<String?, String>> = listOf(
                null to "全部",
                "text" to "图文",
                "sketch" to "涂鸦",
                "mindmap" to "导图",
                "topology" to "拓扑",
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                typeOptions.forEach { (typeKey, label) ->
                    val selected = selectedType == typeKey
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectType(typeKey) },
                        label = { Text(label) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.bgSurface,
                            labelColor = colors.textSecondary,
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = colors.borderSubtle,
                            selectedBorderColor = colors.accent.copy(alpha = 0.4f),
                        ),
                    )
                }
            }

            // Notebook / Star / Trash chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !favoriteOnly && !trashedOnly && selectedNotebookId == null,
                    onClick = {
                        if (trashedOnly) onToggleTrashedOnly()
                        if (favoriteOnly) onToggleFavoriteOnly()
                        onSelectNotebook(null)
                    },
                    label = { Text("全部笔记本") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.bgInset,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = colors.bgSurface,
                        selectedLabelColor = colors.textPrimary,
                    ),
                )
                FilterChip(
                    selected = favoriteOnly,
                    onClick = onToggleFavoriteOnly,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (favoriteOnly) colors.amber else colors.textMuted,
                        )
                    },
                    label = { Text("星标") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.bgInset,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = colors.amber.copy(alpha = 0.14f),
                        selectedLabelColor = colors.amber,
                    ),
                )
                notebooks.forEach { nb ->
                    val selected = selectedNotebookId == nb.id && !trashedOnly
                    FilterChip(
                        selected = selected,
                        onClick = {
                            if (trashedOnly) onToggleTrashedOnly()
                            onSelectNotebook(if (selected) null else nb.id)
                        },
                        label = { Text(nb.name) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.bgInset,
                            labelColor = colors.textSecondary,
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                        ),
                    )
                }
                FilterChip(
                    selected = trashedOnly,
                    onClick = onToggleTrashedOnly,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (trashedOnly) colors.danger else colors.textMuted,
                        )
                    },
                    label = { Text("废纸篓") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.bgInset,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = colors.danger.copy(alpha = 0.12f),
                        selectedLabelColor = colors.danger,
                    ),
                )
            }

            // Note list
            val displayItems: List<Pair<NoteSummary, String?>> = if (searchResults != null && searchQuery.isNotBlank()) {
                searchResults.map { it.summary to it.snippet.ifBlank { it.summary.excerpt } }
            } else {
                notes.map { it to it.excerpt }
            }

            if (displayItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (trashedOnly) "废纸篓为空" else if (searchQuery.isNotBlank()) "未找到匹配笔记" else "点击右下角 + 新建笔记",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(displayItems, key = { it.first.id }) { (summary, snippet) ->
                        NoteCard(
                            summary = summary,
                            snippet = snippet.orEmpty(),
                            onClick = { onOpenNote(summary) },
                            onLongClick = { actionNote = summary },
                            onQuickShare = { onShareNote(summary) },
                        )
                    }
                }
            }
        }
    }

    if (showCreateSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCreateSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "新建笔记",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                CreateTypeOption(Icons.Rounded.Description, "图文", "文字与图片记录", colors.accent) {
                    showCreateSheet = false
                    onCreateNote("text")
                }
                CreateTypeOption(Icons.Rounded.Brush, "涂鸦", "手写与草图画板", colors.amber) {
                    showCreateSheet = false
                    onCreateNote("sketch")
                }
                CreateTypeOption(Icons.Rounded.AccountTree, "导图", "树状思维导图", colors.info) {
                    showCreateSheet = false
                    onCreateNote("mindmap")
                }
                CreateTypeOption(Icons.Rounded.Hub, "拓扑", "设备与网络拓扑", colors.accent) {
                    showCreateSheet = false
                    onCreateNote("topology")
                }
            }
        }
    }

    actionNote?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { actionNote = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = target.title.ifBlank { "未命名笔记" },
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                if (!target.trashed) {
                    SheetActionRow(Icons.Rounded.Share, "分享与同步", colors.accent) {
                        actionNote = null
                        onShareNote(target)
                    }
                    SheetActionRow(
                        Icons.Rounded.PushPin,
                        if (target.pinned) "取消置顶" else "置顶",
                        colors.textPrimary,
                    ) {
                        actionNote = null
                        onTogglePin(target)
                    }
                    SheetActionRow(
                        if (target.favorite) Icons.Rounded.StarBorder else Icons.Rounded.Star,
                        if (target.favorite) "取消星标" else "加星标",
                        colors.amber,
                    ) {
                        actionNote = null
                        onToggleFavorite(target)
                    }
                    SheetActionRow(Icons.Rounded.ContentCopy, "创建副本", colors.textPrimary) {
                        actionNote = null
                        onDuplicateNote(target)
                    }
                    SheetActionRow(Icons.Rounded.Delete, "移入废纸篓", colors.danger) {
                        actionNote = null
                        onDeleteNote(target, false)
                    }
                } else {
                    SheetActionRow(Icons.Rounded.RestoreFromTrash, "恢复笔记", colors.accent) {
                        actionNote = null
                        onRestoreNote(target)
                    }
                    SheetActionRow(Icons.Rounded.Delete, "永久删除", colors.danger) {
                        actionNote = null
                        onDeleteNote(target, true)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    summary: NoteSummary,
    snippet: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onQuickShare: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NoteTypeBadge(summary.type)
                    if (summary.pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "已置顶",
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (summary.favorite) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = "星标",
                            tint = colors.amber,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (summary.syncBadge != "none") {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(colors.success),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatRelativeTime(summary.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                    if (!summary.trashed) {
                        Spacer(Modifier.width(6.dp))
                        IconButton(
                            onClick = onQuickShare,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "分享",
                                tint = colors.textMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            Text(
                text = summary.title.ifBlank { "未命名笔记" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (snippet.isNotBlank()) {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (summary.tags.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    summary.tags.take(4).forEach { tag ->
                        TagChip(tag = tag)
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateTypeOption(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.sm),
                color = tint.copy(alpha = 0.14f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
            }
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = tint)
        },
        leadingContent = {
            Icon(icon, contentDescription = null, tint = tint)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}