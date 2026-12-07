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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.components.formatRelativeTime
import com.yellowdking.runnote.ui.theme.MorandiPalette
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import com.yellowdking.runnote.ui.theme.parseHexColor

const val UNASSIGNED_NOTEBOOK_ID: String = "__unassigned__"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NoteListScreen(
    notes: List<NoteSummary>,
    searchResults: List<SearchResult>?,
    notebooks: List<Notebook>,
    searchQuery: String,
    searchScope: String = "all",
    selectedType: String?,
    selectedNotebookId: String?,
    selectedTag: String? = null,
    sortOrder: String = "default",
    favoriteOnly: Boolean,
    trashedOnly: Boolean,
    inboxCount: Int,
    pendingTodoCount: Int = 0,
    openingNote: Boolean = false,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onSearchQueryChange: (String) -> Unit,
    onSelectSearchScope: (String) -> Unit = {},
    onSelectType: (String?) -> Unit,
    onSelectNotebook: (String?) -> Unit,
    onSelectTag: (String?) -> Unit = {},
    onSelectSortOrder: (String) -> Unit = {},
    onToggleFavoriteOnly: () -> Unit,
    onToggleTrashedOnly: () -> Unit,
    onAddNotebook: suspend (name: String, color: String) -> Boolean = { _, _ -> true },
    onRenameNotebook: suspend (id: String, name: String, color: String) -> Boolean = { _, _, _ -> true },
    onDeleteNotebook: (id: String) -> Unit = {},
    onMoveNoteOrder: (noteId: String, direction: Int) -> Unit = { _, _ -> },
    onOpenNote: (NoteSummary) -> Unit,
    onCreateNote: (String) -> Unit,
    onShareNote: (NoteSummary) -> Unit,
    onTogglePin: (NoteSummary) -> Unit,
    onToggleFavorite: (NoteSummary) -> Unit,
    onDuplicateNote: (NoteSummary) -> Unit,
    onDeleteNote: (NoteSummary, Boolean) -> Unit,
    onRestoreNote: (NoteSummary) -> Unit,
    onEmptyTrash: () -> Unit = {},
    onOpenTodoBoard: () -> Unit = {},
    onOpenKnowledgeGraph: () -> Unit = {},
    onOpenQuickCapture: () -> Unit = {},
    onOpenSync: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var showCreateSheet by remember { mutableStateOf(false) }
    var showNotebookManage by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var searchBarFocused by remember { mutableStateOf(false) }
    var actionNote by remember { mutableStateOf<NoteSummary?>(null) }
    var pendingPurgeNote by remember { mutableStateOf<NoteSummary?>(null) }
    var showEmptyTrashConfirm by remember { mutableStateOf(false) }

    val displayItems: List<Triple<NoteSummary, String, String?>> = if (searchResults != null && searchQuery.isNotBlank()) {
        searchResults.map { Triple(it.summary, it.snippet.ifBlank { it.summary.excerpt }, it.matchSource) }
    } else {
        notes.map { Triple(it, it.excerpt, null) }
    }

    Scaffold(
        containerColor = colors.bgApp,
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
                    Surface(
                        onClick = onOpenTodoBoard,
                        enabled = !openingNote,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgSurface,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckBox,
                                contentDescription = "待办",
                                tint = colors.accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "待办",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (pendingTodoCount > 0) {
                                Surface(
                                    shape = CircleShape,
                                    color = colors.accentSoft,
                                ) {
                                    Text(
                                        text = if (pendingTodoCount > 99) "99+" else pendingTodoCount.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.accent,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        onClick = onOpenKnowledgeGraph,
                        enabled = !openingNote,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgSurface,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Hub,
                                contentDescription = "图谱",
                                tint = colors.info,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "图谱",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    Surface(
                        onClick = onOpenQuickCapture,
                        enabled = !openingNote,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.accentSoft,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.32f)),
                        modifier = Modifier.padding(end = 2.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "速记",
                                tint = colors.accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "速记",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showSortMenu = true },
                            enabled = !openingNote,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapVert,
                                contentDescription = "排序",
                                tint = colors.textPrimary,
                            )
                        }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false },
                            containerColor = colors.bgSurface,
                        ) {
                            listOf(
                                "default" to "默认排序",
                                "updated" to "最近更新",
                                "title" to "按标题",
                            ).forEach { (key, label) ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = label,
                                            color = if (sortOrder == key) colors.accent else colors.textPrimary,
                                        )
                                    },
                                    trailingIcon = if (sortOrder == key) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        showSortMenu = false
                                        onSelectSortOrder(key)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onOpenSync,
                        enabled = !openingNote,
                        modifier = Modifier.size(38.dp),
                    ) {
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
                    IconButton(
                        onClick = onOpenSettings,
                        enabled = !openingNote,
                        modifier = Modifier.size(38.dp),
                    ) {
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
                    onClick = { if (!openingNote) showCreateSheet = true },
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
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            if (openingNote) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = colors.accent,
                    trackColor = colors.bgInset,
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text("搜索笔记", color = colors.textMuted)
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
                        IconButton(
                            onClick = {
                                onSearchQueryChange("")
                                onSelectSearchScope("all")
                            }
                        ) {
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
                    .onFocusChanged { searchBarFocused = it.isFocused }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )

            if ((searchBarFocused || searchQuery.isNotBlank() || searchScope != "all") && !trashedOnly) {
                val scopeOptions = listOf(
                    "all" to "全部",
                    "text" to "图文",
                    "voice" to "语音",
                    "attachment" to "附件",
                    "ocr" to "图片",
                    "image_semantic" to "搜图",
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    scopeOptions.forEach { (scopeKey, scopeLabel) ->
                        val selected = searchScope == scopeKey
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectSearchScope(scopeKey) },
                            label = { Text(scopeLabel) },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = colors.bgInset,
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
            }

            // Type filter pills
            val typeOptions: List<Pair<String?, String>> = listOf(
                null to "全部",
                "text" to "图文",
                "voice" to "语音",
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
                    selected = favoriteOnly && !trashedOnly,
                    onClick = {
                        if (trashedOnly) onToggleTrashedOnly()
                        onToggleFavoriteOnly()
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (favoriteOnly && !trashedOnly) colors.amber else colors.textMuted,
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
                FilterChip(
                    selected = !trashedOnly && selectedNotebookId == UNASSIGNED_NOTEBOOK_ID,
                    onClick = {
                        if (trashedOnly) onToggleTrashedOnly()
                        onSelectNotebook(
                            if (selectedNotebookId == UNASSIGNED_NOTEBOOK_ID) null else UNASSIGNED_NOTEBOOK_ID
                        )
                    },
                    label = { Text("未分类") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.bgInset,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accent,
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
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(parseHexColor(nb.color, colors.accent)),
                            )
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
                    selected = false,
                    onClick = { showNotebookManage = true },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = colors.textMuted,
                        )
                    },
                    label = { Text("管理") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.bgInset,
                        labelColor = colors.textSecondary,
                    ),
                )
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

            if (!selectedTag.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "标签筛选",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                    TagChip(
                        tag = selectedTag,
                        selected = true,
                        onRemove = { onSelectTag(null) },
                        onClick = { onSelectTag(null) },
                    )
                }
            }

            if (trashedOnly) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (displayItems.isNotEmpty()) {
                            "30 天后自动清除 · 共 ${displayItems.size} 篇"
                        } else {
                            "30 天后自动清除"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                    if (displayItems.isNotEmpty()) {
                        TextButton(onClick = { showEmptyTrashConfirm = true }) {
                            Text("清空废纸篓", color = colors.danger)
                        }
                    }
                }
            }

            if (displayItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (trashedOnly) "废纸篓为空" else if (searchQuery.isNotBlank()) "未找到匹配笔记" else "暂无笔记",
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
                    items(displayItems, key = { it.first.id }) { (summary, snippet, matchSource) ->
                        NoteCard(
                            summary = summary,
                            snippet = snippet,
                            matchSource = matchSource,
                            selectedTag = selectedTag,
                            onTagClick = { clickedTag ->
                                onSelectTag(if (clickedTag == selectedTag) null else clickedTag)
                            },
                            onClick = { if (!openingNote) onOpenNote(summary) },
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
            SyncDialogWindowSecureFlag()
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
                CreateTypeOption(Icons.Rounded.Description, "图文", colors.accent) {
                    showCreateSheet = false
                    onCreateNote("text")
                }
                CreateTypeOption(Icons.Rounded.GraphicEq, "语音", colors.accent) {
                    showCreateSheet = false
                    onCreateNote("voice")
                }
                CreateTypeOption(Icons.Rounded.Brush, "涂鸦", colors.amber) {
                    showCreateSheet = false
                    onCreateNote("sketch")
                }
                CreateTypeOption(Icons.Rounded.AccountTree, "导图", colors.info) {
                    showCreateSheet = false
                    onCreateNote("mindmap")
                }
                CreateTypeOption(Icons.Rounded.Hub, "拓扑", colors.accent) {
                    showCreateSheet = false
                    onCreateNote("topology")
                }
            }
        }
    }

    actionNote?.let { target ->
        val canMoveOrder = !target.trashed &&
            sortOrder == "default" &&
            searchQuery.isBlank() &&
            selectedTag.isNullOrBlank() &&
            selectedType == null &&
            selectedNotebookId == null &&
            !favoriteOnly
        val samePinnedList = if (canMoveOrder) notes.filter { it.pinned == target.pinned } else emptyList()
        val posInGroup = samePinnedList.indexOfFirst { it.id == target.id }
        val canMoveUp = canMoveOrder && posInGroup > 0
        val canMoveDown = canMoveOrder && posInGroup >= 0 && posInGroup < samePinnedList.size - 1
        ModalBottomSheet(
            onDismissRequest = { actionNote = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
        ) {
            SyncDialogWindowSecureFlag()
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
                    if (!target.noteLocked) {
                        SheetActionRow(Icons.Rounded.Share, "分享与同步", colors.accent) {
                            actionNote = null
                            onShareNote(target)
                        }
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
                    if (canMoveUp) {
                        SheetActionRow(Icons.Rounded.ArrowUpward, "上移", colors.textPrimary) {
                            actionNote = null
                            onMoveNoteOrder(target.id, -1)
                        }
                    }
                    if (canMoveDown) {
                        SheetActionRow(Icons.Rounded.ArrowDownward, "下移", colors.textPrimary) {
                            actionNote = null
                            onMoveNoteOrder(target.id, 1)
                        }
                    }
                    if (!target.noteLocked) {
                        SheetActionRow(Icons.Rounded.ContentCopy, "创建副本", colors.textPrimary) {
                            actionNote = null
                            onDuplicateNote(target)
                        }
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
                    SheetActionRow(Icons.Rounded.Delete, "彻底删除", colors.danger) {
                        actionNote = null
                        pendingPurgeNote = target
                    }
                }
            }
        }
    }

    pendingPurgeNote?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingPurgeNote = null },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("彻底删除", color = colors.textPrimary)
            },
            text = {
                Text(
                    text = "确定彻底删除「${target.title.ifBlank { "未命名笔记" }}」？删除后无法恢复。",
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingPurgeNote = null
                        onDeleteNote(target, true)
                    },
                ) {
                    Text("删除", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPurgeNote = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }

    if (showEmptyTrashConfirm) {
        AlertDialog(
            onDismissRequest = { showEmptyTrashConfirm = false },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("清空废纸篓", color = colors.textPrimary)
            },
            text = {
                Text(
                    text = "确定永久删除废纸篓中的全部 ${displayItems.size} 篇笔记？删除后无法恢复。",
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyTrashConfirm = false
                        onEmptyTrash()
                    },
                ) {
                    Text("清空", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyTrashConfirm = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }

    if (showNotebookManage) {
        NotebookManageSheet(
            notebooks = notebooks,
            onAddNotebook = onAddNotebook,
            onRenameNotebook = onRenameNotebook,
            onDeleteNotebook = onDeleteNotebook,
            onDismiss = { showNotebookManage = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotebookManageSheet(
    notebooks: List<Notebook>,
    onAddNotebook: suspend (String, String) -> Boolean,
    onRenameNotebook: suspend (String, String, String) -> Boolean,
    onDeleteNotebook: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    var newName by remember { mutableStateOf("") }
    var newColor by remember { mutableStateOf(MorandiPalette[1].hex(colors.isDark)) }
    var editingNotebook by remember { mutableStateOf<Notebook?>(null) }
    var pendingDelete by remember { mutableStateOf<Notebook?>(null) }
    var busy by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        SyncDialogWindowSecureFlag()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("笔记本管理", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                notebooks.forEach { nb ->
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.card),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(parseHexColor(nb.color, colors.accent)),
                                )
                                Text(
                                    text = nb.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row {
                                IconButton(onClick = { editingNotebook = nb }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "编辑",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(onClick = { pendingDelete = nb }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "删除",
                                        tint = colors.danger,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Text("新建笔记本", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                placeholder = { Text("笔记本名称", color = colors.textMuted) },
                singleLine = true,
                shape = RoundedCornerShape(RunNoteRadii.sm),
                modifier = Modifier.fillMaxWidth(),
            )
            MorandiColorRow(
                selectedHex = newColor,
                onSelectHex = { newColor = it },
            )
            Button(
                onClick = {
                    val clean = newName.trim()
                    if (clean.isNotEmpty() && !busy) {
                        scope.launch {
                            busy = true
                            val ok = onAddNotebook(clean, newColor)
                            busy = false
                            if (ok) {
                                newName = ""
                            }
                        }
                    }
                },
                enabled = !busy && newName.isNotBlank(),
                shape = RoundedCornerShape(RunNoteRadii.pill),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("创建")
            }
        }
    }

    editingNotebook?.let { target ->
        var editName by remember(target.id) { mutableStateOf(target.name) }
        var editColor by remember(target.id) { mutableStateOf(target.color) }
        AlertDialog(
            onDismissRequest = { editingNotebook = null },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("编辑笔记本", color = colors.textPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        placeholder = { Text("笔记本名称", color = colors.textMuted) },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MorandiColorRow(
                        selectedHex = editColor,
                        onSelectHex = { editColor = it },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && editName.isNotBlank(),
                    onClick = {
                        val clean = editName.trim()
                        if (clean.isNotEmpty() && !busy) {
                            scope.launch {
                                busy = true
                                val ok = onRenameNotebook(target.id, clean, editColor)
                                busy = false
                                if (ok) {
                                    editingNotebook = null
                                }
                            }
                        }
                    },
                ) {
                    Text("保存", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingNotebook = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("删除笔记本", color = colors.textPrimary)
            },
            text = { Text("删除「${target.name}」后，笔记将保留在未分类中。", color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteNotebook(target.id)
                    },
                ) {
                    Text("删除", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    summary: NoteSummary,
    snippet: String,
    matchSource: String? = null,
    selectedTag: String? = null,
    onTagClick: (String) -> Unit = {},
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
                    val matchBadgeText = when (matchSource) {
                        "attachment" -> "附件"
                        "ocr" -> "图片"
                        "image_semantic" -> "画面"
                        "voice" -> "语音"
                        else -> null
                    }
                    if (matchBadgeText != null) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = colors.info.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = matchBadgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.info,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (summary.noteLocked) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = "已加锁",
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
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
                        val dotColor = if (summary.syncBadge == "dirty") colors.amber else colors.success
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatRelativeTime(summary.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                    if (!summary.trashed && !summary.noteLocked) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    summary.tags.take(4).forEach { tag ->
                        TagChip(
                            tag = tag,
                            selected = tag == selectedTag,
                            onClick = { onTagClick(tag) },
                        )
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
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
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
