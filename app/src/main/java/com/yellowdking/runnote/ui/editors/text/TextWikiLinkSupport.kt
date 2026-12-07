package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.core.links.BacklinkEntry
import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.core.links.NoteLinkRef
import com.yellowdking.runnote.core.search.SemanticVisionEngine
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.noteTypeIcon
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val WIKILINK_ANNOTATION_TAG: String = "WIKILINK"

@Composable
internal fun WikiLinkAnnotatedText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    onOpenWikiLink: ((String) -> Unit)? = null,
    onFallbackClick: (() -> Unit)? = null,
) {
    val hasWikiLinks = remember(text) {
        text.getStringAnnotations(WIKILINK_ANNOTATION_TAG, 0, text.length).isNotEmpty()
    }
    if (!hasWikiLinks || onOpenWikiLink == null) {
        Text(
            text = text,
            style = style,
            color = color,
            modifier = if (onFallbackClick != null) modifier.clickable { onFallbackClick() } else modifier,
        )
        return
    }

    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = text,
        style = style,
        color = color,
        onTextLayout = { layoutResult = it },
        modifier = modifier.pointerInput(text, onOpenWikiLink, onFallbackClick) {
            detectTapGestures { tapOffset ->
                val layout = layoutResult
                if (layout != null) {
                    val charOffset = layout.getOffsetForPosition(tapOffset)
                    val hit = text.getStringAnnotations(WIKILINK_ANNOTATION_TAG, charOffset, charOffset)
                        .firstOrNull()
                        ?: text.getStringAnnotations(
                            WIKILINK_ANNOTATION_TAG,
                            (charOffset - 1).coerceAtLeast(0),
                            (charOffset + 1).coerceAtMost(text.length),
                        ).firstOrNull()
                    if (hit != null) {
                        onOpenWikiLink(hit.item)
                        return@detectTapGestures
                    }
                }
                onFallbackClick?.invoke()
            }
        },
    )
}

@Composable
internal fun WikiLinkPickerDialog(
    vault: VaultManager,
    excludeNoteId: String = "",
    excludedIds: Set<String> = emptySet(),
    dialogTitle: String = "关联",
    onDismiss: () -> Unit,
    onSelectNote: (NoteSummary) -> Unit,
    onCreateAndLink: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var query by remember { mutableStateOf("") }
    var candidates by remember(excludeNoteId) { mutableStateOf<List<NoteSummary>>(emptyList()) }

    LaunchedEffect(vault, excludeNoteId, excludedIds) {
        candidates = withContext(Dispatchers.IO) {
            runCatching {
                vault.listNotes(trashed = false).filter { s ->
                    s.id != excludeNoteId && s.id !in excludedIds
                }
            }.getOrDefault(emptyList())
        }
    }

    val trimmedQuery = query.trim()
    val filtered = remember(candidates, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            candidates.take(40)
        } else {
            val qLc = trimmedQuery.lowercase()
            candidates.filter { item ->
                item.title.lowercase().contains(qLc) ||
                    item.tags.any { it.lowercase().contains(qLc) } ||
                    item.excerpt.lowercase().contains(qLc)
            }.take(40)
        }
    }
    val hasExactMatch = remember(candidates, trimmedQuery) {
        trimmedQuery.isNotEmpty() && candidates.any { it.title.trim().equals(trimmedQuery, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(RunNoteRadii.modal),
        title = {
            SyncDialogWindowSecureFlag()
            Text(dialogTitle, color = colors.textPrimary, style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索或输入新标题", color = colors.textMuted) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清除",
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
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

                if (trimmedQuery.isNotEmpty() && !hasExactMatch) {
                    Button(
                        onClick = { onCreateAndLink(trimmedQuery) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentSoft,
                            contentColor = colors.accent,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "新建并关联「$trimmedQuery」",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    Text(
                        text = "暂无匹配笔记",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(filtered, key = { it.id }) { item ->
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.sm),
                                color = colors.bgInset,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(RunNoteRadii.sm))
                                    .clickable { onSelectNote(item) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    NoteTypeBadge(item.type)
                                    Text(
                                        text = item.title.ifBlank { "未命名笔记" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (trimmedQuery.isNotEmpty() && hasExactMatch) {
                TextButton(onClick = { onCreateAndLink(trimmedQuery) }) {
                    Text("新建并关联", color = colors.accent)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OutgoingWikiLinksRow(
    markdown: String,
    onOpenWikiLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = remember(markdown) { NoteLinkGraphEngine.parseWikiLinkTokens(markdown) }
    if (tokens.isEmpty()) return
    val colors = RunNoteTheme.colors
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (tok in tokens) {
            val rawTarget = if (tok.noteId.isNotEmpty()) "${tok.noteId}|${tok.noteTitle}" else tok.noteTitle
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.accentSoft,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.35f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable { onOpenWikiLink(rawTarget) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = tok.noteTitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BacklinksFooterSection(
    noteId: String,
    vault: VaultManager?,
    onOpenBacklink: (String) -> Unit,
    modifier: Modifier = Modifier,
    defaultExpanded: Boolean = true,
) {
    if (vault == null || noteId.isBlank()) return
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    var backlinks by remember(noteId) { mutableStateOf<List<BacklinkEntry>>(emptyList()) }
    var relatedNotes by remember(noteId) { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var expanded by rememberSaveable(noteId) { mutableStateOf(defaultExpanded) }
    var relatedExpanded by rememberSaveable("rel_$noteId") { mutableStateOf(defaultExpanded) }

    LaunchedEffect(noteId, vault.stateEpoch) {
        host.awaitPendingSave?.invoke()
        val (loadedBacklinks, loadedRelated) = withContext(Dispatchers.IO) {
            val bl = runCatching { NoteLinkGraphEngine.getRelationsForNote(vault, noteId).backlinks }
                .getOrDefault(emptyList())
            val rel = runCatching { SemanticVisionEngine.computeRelatedNotes(vault, noteId, limit = 4) }
                .getOrDefault(emptyList())
            bl to rel
        }
        backlinks = loadedBacklinks
        relatedNotes = loadedRelated
    }

    if (backlinks.isEmpty() && relatedNotes.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (backlinks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(RunNoteRadii.xs))
                        .clickable { expanded = !expanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "反向链接 (${backlinks.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                    )
                }
                if (expanded) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (entry in backlinks) {
                            BacklinkChip(entry = entry, onClick = { onOpenBacklink(entry.sourceNoteId) })
                        }
                    }
                }
            }
        }

        if (relatedNotes.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(RunNoteRadii.xs))
                        .clickable { relatedExpanded = !relatedExpanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (relatedExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "相关推荐",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                    )
                }
                if (relatedExpanded) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (item in relatedNotes) {
                            RelatedNoteChip(summary = item, onClick = { onOpenBacklink(item.id) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactBacklinksBar(
    noteId: String,
    vault: VaultManager?,
    onOpenBacklink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (vault == null || noteId.isBlank()) return
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    var backlinks by remember(noteId) { mutableStateOf<List<BacklinkEntry>>(emptyList()) }
    var relatedNotes by remember(noteId) { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var expanded by rememberSaveable(noteId) { mutableStateOf(true) }

    LaunchedEffect(noteId, vault.stateEpoch) {
        host.awaitPendingSave?.invoke()
        val (loadedBl, loadedRel) = withContext(Dispatchers.IO) {
            val bl = runCatching { NoteLinkGraphEngine.getRelationsForNote(vault, noteId).backlinks }
                .getOrDefault(emptyList())
            val rel = runCatching { SemanticVisionEngine.computeRelatedNotes(vault, noteId, limit = 4) }
                .getOrDefault(emptyList())
            bl to rel
        }
        backlinks = loadedBl
        relatedNotes = loadedRel
    }

    if (backlinks.isEmpty() && relatedNotes.isEmpty()) return

    val headerLabel = when {
        backlinks.isNotEmpty() -> "反向链接 ${backlinks.size}"
        else -> "相关推荐"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.pill),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.borderSubtle),
            modifier = Modifier
                .clip(RoundedCornerShape(RunNoteRadii.pill))
                .clickable { expanded = !expanded },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = headerLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
        if (expanded) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (entry in backlinks) {
                    BacklinkChip(entry = entry, onClick = { onOpenBacklink(entry.sourceNoteId) })
                }
                if (backlinks.isNotEmpty() && relatedNotes.isNotEmpty()) {
                    Text("· 相关推荐", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                }
                for (item in relatedNotes) {
                    RelatedNoteChip(summary = item, onClick = { onOpenBacklink(item.id) })
                }
            }
        }
    }
}

@Composable
private fun BacklinkChip(
    entry: BacklinkEntry,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val label = if (entry.viaNodeLabel.isNotBlank()) {
        "${entry.sourceNoteTitle} · ${entry.viaNodeLabel}"
    } else {
        entry.sourceNoteTitle
    }
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = noteTypeIcon(entry.sourceNoteType),
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RelatedNoteChip(
    summary: NoteSummary,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.pill))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = noteTypeIcon(summary.type),
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = summary.title.ifBlank { "未命名笔记" },
                style = MaterialTheme.typography.labelMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun NodeMountedNotesSection(
    mountedNotes: List<NoteLinkRef>,
    onOpenNote: (NoteLinkRef) -> Unit,
    onUnmountNote: (NoteLinkRef) -> Unit,
    onAddMountClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "挂载笔记",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
            )
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.accentSoft,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.35f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable(onClick = onAddMountClick),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "挂载笔记",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.accent,
                    )
                }
            }
        }

        if (mountedNotes.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (ref in mountedNotes) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(RunNoteRadii.sm))
                            .clickable { onOpenNote(ref) },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Link,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = ref.noteTitle.ifBlank { "未命名笔记" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { onUnmountNote(ref) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "移除",
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
