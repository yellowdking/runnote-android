package com.yellowdking.runnote.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.RunNoteBrandMark
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.components.formatRelativeTime
import com.yellowdking.runnote.ui.sync.QuickAddNotesToSpaceSheet
import com.yellowdking.runnote.ui.sync.SpacePickerSheet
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
    onOpenQuickCapture: () -> Unit = {},
    localDeviceId: String = "",
    peerLabelMap: Map<String, String> = emptyMap(),
    onShareNoteToSpace: (noteId: String, spaceId: String) -> Unit = { _, _ -> },
    onUnshareSpaceNote: (noteId: String) -> Unit = {},
    onCopySpaceNoteToLocal: (noteId: String) -> Unit = {},
    onBatchAddNotesToSpace: (spaceId: String, noteIds: List<String>) -> Unit = { _, _ -> },
    loadCandidateNotesForSpace: (suspend (spaceId: String) -> List<NoteSummary>)? = null,
    onOpenSpacesTab: (autoCreate: Boolean) -> Unit = {},
    onOpenSync: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    var showCreateSheet by remember { mutableStateOf(false) }
    var showNotebookManage by remember { mutableStateOf(false) }
    var showTypeMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var searchBarFocused by remember { mutableStateOf(false) }
    var actionNote by remember { mutableStateOf<NoteSummary?>(null) }
    var spacePickerNote by remember { mutableStateOf<NoteSummary?>(null) }
    var batchAddSpaceTarget by remember { mutableStateOf<Notebook?>(null) }
    var batchAddCandidates by remember { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var pendingPurgeNote by remember { mutableStateOf<NoteSummary?>(null) }
    var showEmptyTrashConfirm by remember { mutableStateOf(false) }

    val localNotebooks = notebooks.filterNot { it.id.startsWith("space_") }
    val spaceNotebooks = notebooks.filter { it.id.startsWith("space_") }
    val spaceNameById = spaceNotebooks.associate { it.id to it.name }
    val activeSpaceFilter = if (!trashedOnly && selectedNotebookId?.startsWith("space_") == true) {
        spaceNotebooks.firstOrNull { it.id == selectedNotebookId }
    } else {
        null
    }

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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RunNoteBrandMark(
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "润记",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenQuickCapture,
                        enabled = !openingNote,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "速记",
                            tint = colors.accent,
                        )
                    }

                    IconButton(
                        onClick = onOpenSync,
                        enabled = !openingNote,
                        modifier = Modifier.size(36.dp),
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
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        enabled = !openingNote,
                        modifier = Modifier.size(36.dp),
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
        val typeOptions: List<Triple<String?, String, ImageVector?>> = listOf(
            Triple(null, "全部", Icons.Rounded.Folder),
            Triple("text", "图文", Icons.Rounded.Description),
            Triple("voice", "语音", Icons.Rounded.GraphicEq),
            Triple("sketch", "涂鸦", Icons.Rounded.Brush),
            Triple("mindmap", "导图", Icons.Rounded.AccountTree),
            Triple("topology", "拓扑", Icons.Rounded.Hub),
        )
        var contentRootPos by remember { mutableStateOf(Offset.Zero) }
        var contentRootWidthPx by remember { mutableStateOf(0) }
        var typeAnchorLeftPx by remember { mutableStateOf(0f) }
        var typeAnchorBottomPx by remember { mutableStateOf(0f) }
        val density = LocalDensity.current

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .onGloballyPositioned { coords ->
                    contentRootPos = coords.positionInRoot()
                    contentRootWidthPx = coords.size.width
                },
        ) {
        Column(
            modifier = Modifier.fillMaxSize(),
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

            // Row 1: Compact controls (All, Type dropdown, Star, Sort, Trash)
            val activeTypeOpt = typeOptions.firstOrNull { it.first == selectedType }
            val isTypeFiltered = selectedType != null
            val isAllSelected = !favoriteOnly && !trashedOnly && selectedNotebookId == null
            val isCustomSort = sortOrder != "default"
            val sortChipLabel = when (sortOrder) {
                "updated" -> "最近更新"
                "title" -> "按标题"
                else -> "排序"
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactFilterPill(
                    label = "全部",
                    selected = isAllSelected,
                    containerColor = if (isAllSelected) colors.accentSoft else colors.bgInset,
                    contentColor = if (isAllSelected) colors.accent else colors.textSecondary,
                    onClick = {
                        showTypeMenu = false
                        if (isAllSelected && selectedType != null) {
                            onSelectType(null)
                        }
                        if (trashedOnly) onToggleTrashedOnly()
                        if (favoriteOnly) onToggleFavoriteOnly()
                        onSelectNotebook(null)
                    },
                )

                Box(
                    modifier = Modifier.onGloballyPositioned { coords ->
                        val pos = coords.positionInRoot()
                        typeAnchorLeftPx = pos.x - contentRootPos.x
                        typeAnchorBottomPx = pos.y - contentRootPos.y + coords.size.height
                    },
                ) {
                    CompactFilterPill(
                        label = if (isTypeFiltered) (activeTypeOpt?.second ?: "类型") else "类型",
                        selected = isTypeFiltered || showTypeMenu,
                        leadingIcon = if (isTypeFiltered) activeTypeOpt?.third else null,
                        trailingIcon = if (showTypeMenu) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        containerColor = if (isTypeFiltered) colors.accentSoft else colors.bgSurface,
                        contentColor = if (isTypeFiltered || showTypeMenu) colors.accent else colors.textSecondary,
                        borderColor = if (isTypeFiltered || showTypeMenu) colors.accent.copy(alpha = 0.4f) else colors.borderSubtle,
                        onClick = { if (!openingNote) showTypeMenu = !showTypeMenu },
                    )
                }

                CompactFilterPill(
                    label = "星标",
                    selected = favoriteOnly && !trashedOnly,
                    leadingIcon = Icons.Rounded.Star,
                    leadingTint = if (favoriteOnly && !trashedOnly) colors.amber else colors.textMuted,
                    containerColor = if (favoriteOnly && !trashedOnly) colors.amber.copy(alpha = 0.14f) else colors.bgInset,
                    contentColor = if (favoriteOnly && !trashedOnly) colors.amber else colors.textSecondary,
                    onClick = {
                        showTypeMenu = false
                        if (trashedOnly) onToggleTrashedOnly()
                        if (!favoriteOnly && selectedNotebookId?.startsWith("space_") == true) {
                            onSelectNotebook(null)
                        }
                        onToggleFavoriteOnly()
                    },
                )

                Box {
                    CompactFilterPill(
                        label = sortChipLabel,
                        selected = isCustomSort,
                        leadingIcon = Icons.Rounded.SwapVert,
                        leadingTint = if (isCustomSort) colors.accent else colors.textMuted,
                        containerColor = if (isCustomSort) colors.accentSoft else colors.bgInset,
                        contentColor = if (isCustomSort) colors.accent else colors.textSecondary,
                        onClick = {
                            showTypeMenu = false
                            if (!openingNote) showSortMenu = true
                        },
                    )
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

                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = if (trashedOnly) colors.danger.copy(alpha = 0.14f) else colors.bgInset,
                    modifier = Modifier
                        .height(32.dp)
                        .width(34.dp)
                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                        .clickable {
                            showTypeMenu = false
                            onToggleTrashedOnly()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "废纸篓",
                            modifier = Modifier.size(15.dp),
                            tint = if (trashedOnly) colors.danger else colors.textMuted,
                        )
                    }
                }
            }

            // Row 2: Destinations (Shared Spaces FIRST, then local notebooks, Unassigned, Manage)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (spaceNotebooks.isNotEmpty()) {
                    spaceNotebooks.forEach { sp ->
                        val selected = selectedNotebookId == sp.id && !trashedOnly
                        CompactFilterPill(
                            label = sp.name,
                            selected = selected,
                            leadingIcon = Icons.Rounded.Groups,
                            leadingTint = if (selected) colors.onAccent else colors.accent,
                            containerColor = if (selected) colors.accent else colors.accentSoft,
                            contentColor = if (selected) colors.onAccent else colors.accent,
                            borderColor = if (selected) colors.accent else colors.accent.copy(alpha = 0.32f),
                            onClick = {
                                if (trashedOnly) onToggleTrashedOnly()
                                if (favoriteOnly) onToggleFavoriteOnly()
                                onSelectNotebook(if (selected) null else sp.id)
                            },
                        )
                    }
                    if (localNotebooks.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .width(1.dp)
                                .height(14.dp)
                                .background(colors.borderSubtle),
                        )
                    }
                }

                localNotebooks.forEach { nb ->
                    val selected = selectedNotebookId == nb.id && !trashedOnly
                    CompactFilterPill(
                        label = nb.name,
                        selected = selected,
                        dotColor = parseHexColor(nb.color, colors.accent),
                        containerColor = if (selected) colors.accentSoft else colors.bgInset,
                        contentColor = if (selected) colors.accent else colors.textSecondary,
                        onClick = {
                            if (trashedOnly) onToggleTrashedOnly()
                            onSelectNotebook(if (selected) null else nb.id)
                        },
                    )
                }

                CompactFilterPill(
                    label = "未分类",
                    selected = !trashedOnly && selectedNotebookId == UNASSIGNED_NOTEBOOK_ID,
                    containerColor = if (!trashedOnly && selectedNotebookId == UNASSIGNED_NOTEBOOK_ID) colors.accentSoft else colors.bgInset,
                    contentColor = if (!trashedOnly && selectedNotebookId == UNASSIGNED_NOTEBOOK_ID) colors.accent else colors.textSecondary,
                    onClick = {
                        if (trashedOnly) onToggleTrashedOnly()
                        onSelectNotebook(
                            if (selectedNotebookId == UNASSIGNED_NOTEBOOK_ID) null else UNASSIGNED_NOTEBOOK_ID
                        )
                    },
                )

                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgInset,
                    modifier = Modifier
                        .height(32.dp)
                        .width(34.dp)
                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                        .clickable { showNotebookManage = true },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = "管理笔记本",
                            modifier = Modifier.size(15.dp),
                            tint = colors.textMuted,
                        )
                    }
                }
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
                    if (activeSpaceFilter != null && searchQuery.isBlank()) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Groups,
                                contentDescription = null,
                                tint = colors.accent.copy(alpha = 0.72f),
                                modifier = Modifier.size(30.dp),
                            )
                            Text(
                                text = "暂无笔记",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textMuted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { showCreateSheet = true },
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent,
                                        contentColor = colors.onAccent,
                                    ),
                                ) {
                                    Text("新建")
                                }
                                if (loadCandidateNotesForSpace != null) {
                                    OutlinedButton(
                                        onClick = {
                                            val sp = activeSpaceFilter
                                            scope.launch {
                                                batchAddCandidates = loadCandidateNotesForSpace(sp.id)
                                                batchAddSpaceTarget = sp
                                            }
                                        },
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                                    ) {
                                        Text("共享笔记", color = colors.accent)
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = if (trashedOnly) "废纸篓为空" else if (searchQuery.isNotBlank()) "未找到匹配笔记" else "暂无笔记",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(displayItems, key = { it.first.id }) { (summary, snippet, matchSource) ->
                        val inSpace = !summary.trashed && summary.notebookId?.startsWith("space_") == true
                        val ownerId = summary.spaceOwnerId.trim().lowercase()
                        val isMine = !inSpace || ownerId.isEmpty() || localDeviceId.isBlank() || ownerId == localDeviceId.trim().lowercase()
                        val ownerBadge = if (inSpace) {
                            if (isMine) "我共享" else peerLabelMap[ownerId]?.let { "来自 $it" } ?: "只读"
                        } else {
                            null
                        }
                        NoteCard(
                            summary = summary,
                            snippet = snippet,
                            matchSource = matchSource,
                            spaceBadge = ownerBadge,
                            inSpace = inSpace,
                            selectedTag = selectedTag,
                            onTagClick = { clickedTag ->
                                onSelectTag(if (clickedTag == selectedTag) null else clickedTag)
                            },
                            onClick = { if (!openingNote) onOpenNote(summary) },
                            onLongClick = { actionNote = summary },
                            onQuickShare = {
                                if (inSpace) onCopySpaceNoteToLocal(summary.id) else onShareNote(summary)
                            },
                        )
                    }
                }
            }
        }

            if (showTypeMenu) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { showTypeMenu = false }
                        },
                )
                val menuWidthDp = 172.dp
                val menuWidthPx = with(density) { menuWidthDp.toPx() }
                val edgeMarginPx = with(density) { 12.dp.toPx() }
                val gapPx = with(density) { 6.dp.toPx() }
                val maxLeftPx = (contentRootWidthPx - menuWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
                val clampedX = typeAnchorLeftPx.coerceIn(edgeMarginPx, maxLeftPx).roundToInt()
                val offsetY = (typeAnchorBottomPx + gapPx).roundToInt()

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.bgSurface,
                    shadowElevation = 10.dp,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier
                        .offset { IntOffset(clampedX, offsetY) }
                        .width(menuWidthDp),
                ) {
                    Column(
                        modifier = Modifier.padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        typeOptions.forEach { (typeKey, label, icon) ->
                            val active = selectedType == typeKey
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) colors.accentSoft else Color.Transparent)
                                    .clickable {
                                        showTypeMenu = false
                                        onSelectType(typeKey)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                val leadIcon = if (active) Icons.Rounded.Check else icon
                                if (leadIcon != null) {
                                    Icon(
                                        imageVector = leadIcon,
                                        contentDescription = null,
                                        tint = if (active) colors.accent else colors.textSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Spacer(Modifier.size(16.dp))
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (active) colors.accent else colors.textPrimary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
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
                val targetInSpace = !target.trashed && target.notebookId?.startsWith("space_") == true
                val targetOwner = target.spaceOwnerId.trim().lowercase()
                val targetIsMine = !targetInSpace || targetOwner.isEmpty() || localDeviceId.isBlank() || targetOwner == localDeviceId.trim().lowercase()
                if (targetInSpace) {
                    SheetActionRow(Icons.Rounded.ContentCopy, "复制到笔记本", colors.accent) {
                        actionNote = null
                        onCopySpaceNoteToLocal(target.id)
                    }
                    if (targetIsMine) {
                        SheetActionRow(Icons.Rounded.Close, "取消共享", colors.danger) {
                            actionNote = null
                            onUnshareSpaceNote(target.id)
                        }
                    }
                } else if (!target.trashed) {
                    if (!target.noteLocked) {
                        ListItem(
                            headlineContent = {
                                Text("共享到空间", style = MaterialTheme.typography.bodyLarge, color = colors.accent)
                            },
                            leadingContent = {
                                Icon(Icons.Rounded.Groups, contentDescription = null, tint = colors.accent)
                            },
                            trailingContent = if (spaceNotebooks.size == 1) {
                                {
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        color = colors.accentSoft,
                                    ) {
                                        Text(
                                            text = spaceNotebooks[0].name,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.accent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                                .widthIn(max = 96.dp),
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                actionNote = null
                                when {
                                    spaceNotebooks.isEmpty() -> onOpenSpacesTab(true)
                                    spaceNotebooks.size == 1 -> onShareNoteToSpace(target.id, spaceNotebooks[0].id)
                                    else -> spacePickerNote = target
                                }
                            },
                        )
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

    spacePickerNote?.let { target ->
        SpacePickerSheet(
            spaces = spaceNotebooks,
            currentNotebookId = target.notebookId,
            onSelectSpace = { sid -> if (sid != null) onShareNoteToSpace(target.id, sid) },
            onCreateSpace = { onOpenSpacesTab(true) },
            onDismiss = { spacePickerNote = null },
        )
    }

    batchAddSpaceTarget?.let { sp ->
        QuickAddNotesToSpaceSheet(
            spaceName = sp.name,
            candidates = batchAddCandidates,
            onConfirm = { noteIds -> onBatchAddNotesToSpace(sp.id, noteIds) },
            onDismiss = { batchAddSpaceTarget = null },
        )
    }

    if (showNotebookManage) {
        NotebookManageSheet(
            notebooks = localNotebooks,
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
    var newColor by remember { mutableStateOf(MorandiPalette[1].hex) }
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
    spaceBadge: String? = null,
    inSpace: Boolean = false,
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
            )
            .drawWithContent {
                drawContent()
                if (inSpace) {
                    val barW = 3.dp.toPx()
                    val insetY = 10.dp.toPx()
                    val barH = (size.height - insetY * 2f).coerceAtLeast(12.dp.toPx())
                    drawRoundRect(
                        color = colors.accent,
                        topLeft = Offset(0f, insetY),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW, barW),
                    )
                }
            },
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, if (inSpace) colors.accent.copy(alpha = 0.25f) else colors.borderSubtle),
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
                    if (inSpace && !spaceBadge.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = colors.accentSoft,
                            border = BorderStroke(0.5.dp, colors.accent.copy(alpha = 0.28f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Groups,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(11.dp),
                                )
                                Text(
                                    text = spaceBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 96.dp),
                                )
                            }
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
                    if (!inSpace && summary.pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "已置顶",
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (!inSpace && summary.favorite) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = "星标",
                            tint = colors.amber,
                            modifier = Modifier.size(14.dp),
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
                                imageVector = if (inSpace) Icons.Rounded.ContentCopy else Icons.Rounded.Share,
                                contentDescription = if (inSpace) "复制到笔记本" else "分享",
                                tint = if (inSpace) colors.accent else colors.textMuted,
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
private fun CompactFilterPill(
    label: String,
    selected: Boolean,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color? = null,
    leadingIcon: ImageVector? = null,
    leadingTint: Color = contentColor,
    dotColor: Color? = null,
    trailingIcon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = containerColor,
        border = borderColor?.let { BorderStroke(1.dp, it) },
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            } else if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = leadingTint,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
            if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(15.dp),
                )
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
