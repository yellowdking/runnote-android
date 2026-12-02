package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteVersion
import com.yellowdking.runnote.data.NoteVersionSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.extractSearchAndExcerpt
import com.yellowdking.runnote.data.stripHtml
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class EditorChromeHost(
    val vault: VaultManager? = null,
    val awaitPendingSave: (suspend () -> Unit)? = null,
    val onFlushPending: (() -> Unit)? = null,
    val onShareText: (() -> Unit)? = null,
    val onNoteRestored: ((Note) -> Unit)? = null,
    val onRestoreFromTrash: (() -> Unit)? = null,
    val onPermanentDelete: (() -> Unit)? = null,
)

val LocalEditorChromeHost = staticCompositionLocalOf { EditorChromeHost() }

@Composable
fun ProvideEditorChromeHost(
    host: EditorChromeHost,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalEditorChromeHost provides host, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorTopBar(
    note: Note,
    notebooks: List<Notebook>,
    saveStatusText: String,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onUpdateNoteMeta: (Note) -> Unit,
    onDeleteNote: () -> Unit,
    vault: VaultManager? = null,
    onShareText: (() -> Unit)? = null,
    onNoteRestored: ((Note) -> Unit)? = null,
    onRestoreFromTrash: (() -> Unit)? = null,
    onPermanentDelete: (() -> Unit)? = null,
    onFlushPending: (() -> Unit)? = null,
    extraActions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    val effVault = vault ?: host.vault
    val effAwaitPendingSave = host.awaitPendingSave
    val effOnFlushPending = onFlushPending ?: host.onFlushPending
    val effOnShareText = onShareText ?: host.onShareText
    val effOnNoteRestored = onNoteRestored ?: host.onNoteRestored
    val effOnRestoreFromTrash = onRestoreFromTrash ?: host.onRestoreFromTrash
    val effOnPermanentDelete = onPermanentDelete ?: host.onPermanentDelete

    var menuExpanded by remember { mutableStateOf(false) }
    var showMetaSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showPermanentDeleteConfirm by remember { mutableStateOf(false) }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.bgApp,
            titleContentColor = colors.textPrimary,
        ),
        navigationIcon = {
            IconButton(
                onClick = {
                    effOnFlushPending?.invoke()
                    onBack()
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.textPrimary,
                )
            }
        },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NoteTypeBadge(note.type)
                if (note.trashed) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.danger.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = "废纸篓",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.danger,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                } else if (saveStatusText.isNotEmpty()) {
                    Text(
                        text = saveStatusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = {
            if (note.trashed) {
                if (effOnRestoreFromTrash != null) {
                    IconButton(onClick = effOnRestoreFromTrash) {
                        Icon(
                            imageVector = Icons.Rounded.RestoreFromTrash,
                            contentDescription = "恢复笔记",
                            tint = colors.accent,
                        )
                    }
                }
                if (effOnPermanentDelete != null) {
                    IconButton(onClick = { showPermanentDeleteConfirm = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "彻底删除",
                            tint = colors.danger,
                        )
                    }
                }
            } else {
                extraActions?.invoke(this)
                IconButton(onClick = {
                    onUpdateNoteMeta(note.copy(pinned = !note.pinned))
                }) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = "置顶",
                        tint = if (note.pinned) colors.accent else colors.textMuted,
                    )
                }
                IconButton(onClick = {
                    onUpdateNoteMeta(note.copy(favorite = !note.favorite))
                }) {
                    Icon(
                        imageVector = if (note.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "星标",
                        tint = if (note.favorite) colors.amber else colors.textMuted,
                    )
                }
                IconButton(
                    onClick = {
                        effOnFlushPending?.invoke()
                        onShare()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "分享",
                        tint = colors.textPrimary,
                    )
                }
            }

            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = colors.textPrimary,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = colors.bgSurface,
            ) {
                if (note.trashed) {
                    if (effOnRestoreFromTrash != null) {
                        DropdownMenuItem(
                            text = { Text("恢复笔记", color = colors.accent) },
                            leadingIcon = {
                                Icon(Icons.Rounded.RestoreFromTrash, contentDescription = null, tint = colors.accent)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnRestoreFromTrash()
                            },
                        )
                    }
                    if (effOnPermanentDelete != null) {
                        DropdownMenuItem(
                            text = { Text("彻底删除", color = colors.danger) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger)
                            },
                            onClick = {
                                menuExpanded = false
                                showPermanentDeleteConfirm = true
                            },
                        )
                    }
                    if (effVault != null) {
                        DropdownMenuItem(
                            text = { Text("版本历史", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.History, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                showHistorySheet = true
                            },
                        )
                    }
                } else {
                    DropdownMenuItem(
                        text = { Text("笔记本与标签", color = colors.textPrimary) },
                        onClick = {
                            menuExpanded = false
                            showMetaSheet = true
                        },
                    )
                    if (effVault != null) {
                        DropdownMenuItem(
                            text = { Text("版本历史", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.History, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                showHistorySheet = true
                            },
                        )
                    }
                    if (effOnShareText != null) {
                        DropdownMenuItem(
                            text = { Text("分享导出", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.IosShare, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                effOnShareText()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("移入废纸篓", color = colors.danger) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger)
                        },
                        onClick = {
                            menuExpanded = false
                            effOnFlushPending?.invoke()
                            onDeleteNote()
                        },
                    )
                }
            }
        },
    )

    if (showMetaSheet) {
        NotebookAndTagsSheet(
            note = note,
            notebooks = notebooks,
            onUpdateNoteMeta = onUpdateNoteMeta,
            onDismiss = { showMetaSheet = false },
        )
    }

    if (showHistorySheet && effVault != null) {
        VersionHistorySheet(
            noteId = note.id,
            vault = effVault,
            awaitPendingSave = effAwaitPendingSave,
            onFlushPending = effOnFlushPending,
            onNoteRestored = { restored ->
                showHistorySheet = false
                effOnNoteRestored?.invoke(restored)
            },
            onDismiss = { showHistorySheet = false },
        )
    }

    if (showPermanentDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showPermanentDeleteConfirm = false },
            containerColor = colors.bgSurface,
            title = { Text("彻底删除", color = colors.textPrimary) },
            text = { Text("删除后无法恢复。", color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPermanentDeleteConfirm = false
                        effOnPermanentDelete?.invoke()
                    },
                ) {
                    Text("删除", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPermanentDeleteConfirm = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotebookAndTagsSheet(
    note: Note,
    notebooks: List<Notebook>,
    onUpdateNoteMeta: (Note) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var newTag by remember { mutableStateOf("") }

    fun commitPendingTags() {
        val parts = newTag.split(Regex("[\\s,，]+"))
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotEmpty() }
        if (parts.isNotEmpty()) {
            val nextTags = (note.tags + parts).distinct()
            if (nextTags != note.tags) {
                onUpdateNoteMeta(note.copy(tags = nextTags))
            }
        }
        newTag = ""
    }

    ModalBottomSheet(
        onDismissRequest = {
            commitPendingTags()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("笔记本与标签", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                TextButton(
                    onClick = {
                        commitPendingTags()
                        onDismiss()
                    },
                ) {
                    Text("完成", color = colors.accent)
                }
            }

            Text("笔记本", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
            val unknownNotebook = note.notebookId != null && notebooks.none { it.id == note.notebookId }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = note.notebookId == null,
                    onClick = { onUpdateNoteMeta(note.copy(notebookId = null)) },
                    label = { Text("未分类") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accent,
                    ),
                )
                if (unknownNotebook) {
                    FilterChip(
                        selected = true,
                        onClick = {},
                        label = { Text("未归属") },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                        ),
                    )
                }
                notebooks.forEach { nb ->
                    FilterChip(
                        selected = note.notebookId == nb.id,
                        onClick = { onUpdateNoteMeta(note.copy(notebookId = nb.id)) },
                        label = { Text(nb.name) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                        ),
                    )
                }
            }

            Text("标签", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
            if (note.tags.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    note.tags.forEach { tag ->
                        TagChip(
                            tag = tag,
                            onRemove = {
                                onUpdateNoteMeta(note.copy(tags = note.tags.filterNot { it == tag }))
                            },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = newTag,
                onValueChange = { newTag = it },
                placeholder = { Text("添加标签", color = colors.textMuted) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { commitPendingTags() }) {
                        Icon(Icons.Rounded.Add, contentDescription = "添加", tint = colors.accent)
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commitPendingTags() }),
                shape = RoundedCornerShape(RunNoteRadii.sm),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.border,
                    focusedContainerColor = colors.bgInset,
                    unfocusedContainerColor = colors.bgInset,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VersionHistorySheet(
    noteId: String,
    vault: VaultManager,
    awaitPendingSave: (suspend () -> Unit)? = null,
    onFlushPending: (() -> Unit)? = null,
    onNoteRestored: (Note) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()

    var versions by remember(noteId) { mutableStateOf<List<NoteVersionSummary>>(emptyList()) }
    var loading by remember(noteId) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selectedVersion by remember(noteId) { mutableStateOf<NoteVersion?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var pendingRestore by remember { mutableStateOf<NoteVersion?>(null) }

    LaunchedEffect(noteId, refreshKey) {
        loading = true
        awaitPendingSave?.invoke()
        val res = withContext(Dispatchers.IO) {
            runCatching { vault.listNoteHistory(noteId) }
        }
        res.onSuccess {
            versions = it
            statusMsg = null
        }.onFailure {
            statusMsg = it.message ?: "加载失败"
        }
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("版本历史", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                OutlinedButton(
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    onClick = {
                        onFlushPending?.invoke()
                        scope.launch {
                            busy = true
                            awaitPendingSave?.invoke()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.createNoteSnapshot(noteId, "手动快照") }
                            }
                            busy = false
                            res.onSuccess {
                                statusMsg = "已保存快照"
                                refreshKey++
                            }.onFailure {
                                statusMsg = it.message ?: "保存失败"
                            }
                        }
                    },
                ) {
                    Text("存为快照", color = colors.accent)
                }
            }

            if (!statusMsg.isNullOrBlank()) {
                Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = colors.accent)
            }

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(26.dp))
                }
            } else if (versions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("暂无历史版本", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(versions, key = { it.versionId }) { ver ->
                        val isSelected = selectedVersion?.versionId == ver.versionId
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = if (isSelected) colors.accentSoft else colors.bgInset,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) colors.accent.copy(alpha = 0.45f) else colors.borderSubtle,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.card))
                                .clickable(enabled = !busy && !previewLoading) {
                                    scope.launch {
                                        previewLoading = true
                                        val loaded = withContext(Dispatchers.IO) {
                                            runCatching { vault.getNoteVersion(noteId, ver.versionId) }.getOrNull()
                                        }
                                        previewLoading = false
                                        if (loaded != null) {
                                            selectedVersion = loaded
                                        } else {
                                            statusMsg = "读取版本失败"
                                        }
                                    }
                                },
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = formatVersionTime(ver.createdAt),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.textPrimary,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        color = colors.bgSurface,
                                    ) {
                                        Text(
                                            text = ver.label.ifBlank { if (ver.auto) "自动" else "手动" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isSelected) colors.accent else colors.textMuted,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = ver.title.ifBlank { "未命名笔记" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (ver.excerpt.isNotBlank()) {
                                    Text(
                                        text = ver.excerpt,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (previewLoading) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            selectedVersion?.let { ver ->
                val previewText = remember(ver.versionId) { buildVersionPreviewText(ver.note) }
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = ver.note.title.ifBlank { "未命名笔记" },
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = previewText.ifBlank { "空白内容" },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 120.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                        Button(
                            onClick = { pendingRestore = ver },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("恢复此版本")
                        }
                    }
                }
            }
        }
    }

    pendingRestore?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            containerColor = colors.bgSurface,
            title = { Text("恢复此版本", color = colors.textPrimary) },
            text = { Text("将替换当前笔记内容，并自动备份当前版本。", color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRestore = null
                        onFlushPending?.invoke()
                        scope.launch {
                            busy = true
                            awaitPendingSave?.invoke()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.restoreNoteVersion(noteId, target.versionId) }
                            }
                            busy = false
                            res.onSuccess { restored ->
                                onNoteRestored(restored)
                            }.onFailure {
                                statusMsg = it.message ?: "恢复失败"
                            }
                        }
                    },
                ) {
                    Text("恢复", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

private fun buildVersionPreviewText(note: Note): String {
    if (note.type == "text") {
        val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (md.isNotEmpty()) return md.take(360)
        val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val stripped = stripHtml(html)
        if (stripped.isNotEmpty()) return stripped.take(360)
    }
    val (searchText, excerpt) = extractSearchAndExcerpt(note)
    return excerpt.ifBlank { searchText }.take(360)
}

private fun formatVersionTime(iso: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val instant = Instant.parse(iso)
        val local = instant.atZone(ZoneId.systemDefault()).toLocalDateTime()
        local.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    }.getOrDefault(iso.take(19))
}
