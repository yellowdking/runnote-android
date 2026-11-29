package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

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
) {
    val colors = RunNoteTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }
    var showMetaSheet by remember { mutableStateOf(false) }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.bgApp,
            titleContentColor = colors.textPrimary,
        ),
        navigationIcon = {
            IconButton(onClick = onBack) {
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
                if (saveStatusText.isNotEmpty()) {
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
            IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "分享",
                    tint = colors.textPrimary,
                )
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
                DropdownMenuItem(
                    text = { Text("笔记本与标签", color = colors.textPrimary) },
                    onClick = {
                        menuExpanded = false
                        showMetaSheet = true
                    },
                )
                DropdownMenuItem(
                    text = { Text("移入废纸篓", color = colors.danger) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger)
                    },
                    onClick = {
                        menuExpanded = false
                        onDeleteNote()
                    },
                )
            }
        },
    )

    if (showMetaSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMetaSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
        ) {
            var newTag by remember { mutableStateOf("") }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("笔记本", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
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

                Text("标签", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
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

                fun addTag() {
                    val clean = newTag.trim().removePrefix("#")
                    if (clean.isNotEmpty() && clean !in note.tags) {
                        onUpdateNoteMeta(note.copy(tags = note.tags + clean))
                    }
                    newTag = ""
                }

                OutlinedTextField(
                    value = newTag,
                    onValueChange = { newTag = it },
                    placeholder = { Text("添加标签", color = colors.textMuted) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { addTag() }) {
                            Icon(Icons.Rounded.Add, contentDescription = "添加", tint = colors.accent)
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addTag() }),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedContainerColor = colors.bgInset,
                        unfocusedContainerColor = colors.bgInset,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}