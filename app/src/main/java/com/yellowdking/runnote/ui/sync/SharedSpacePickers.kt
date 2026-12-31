package com.yellowdking.runnote.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpacePickerSheet(
    spaces: List<Notebook>,
    currentNotebookId: String?,
    onSelectSpace: (String?) -> Unit,
    onCreateSpace: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val inSpace = currentNotebookId?.startsWith("space_") == true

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
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "共享空间",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            spaces.forEach { sp ->
                val selected = currentNotebookId == sp.id
                ListItem(
                    headlineContent = {
                        Text(
                            text = sp.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) colors.accent else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.Groups,
                            contentDescription = null,
                            tint = colors.accent,
                        )
                    },
                    trailingContent = if (selected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.accent,
                            )
                        }
                    } else {
                        null
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSelectSpace(sp.id)
                    },
                )
            }
            if (inSpace) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    color = colors.borderSubtle,
                )
                ListItem(
                    headlineContent = {
                        Text("移出空间", style = MaterialTheme.typography.bodyLarge, color = colors.danger)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onDismiss()
                        onSelectSpace(null)
                    },
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                color = colors.borderSubtle,
            )
            ListItem(
                headlineContent = {
                    Text("新建空间", style = MaterialTheme.typography.bodyLarge, color = colors.accent)
                },
                leadingContent = {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    onCreateSpace()
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddNotesToSpaceSheet(
    spaceName: String,
    candidates: List<NoteSummary>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var selectedIds by remember(candidates) { mutableStateOf<Set<String>>(emptySet()) }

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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Groups, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                    Text(
                        text = "移入「$spaceName」",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }

            if (candidates.isEmpty()) {
                Text(
                    text = "暂无可移入笔记",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier
                        .padding(vertical = 24.dp)
                        .align(Alignment.CenterHorizontally),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(candidates, key = { it.id }) { item ->
                        val checked = item.id in selectedIds
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = if (checked) colors.accentSoft.copy(alpha = 0.55f) else colors.bgInset,
                            border = BorderStroke(
                                1.dp,
                                if (checked) colors.accent.copy(alpha = 0.45f) else colors.borderSubtle,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIds = if (checked) selectedIds - item.id else selectedIds + item.id
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedIds = if (checked) selectedIds - item.id else selectedIds + item.id
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = colors.accent),
                                )
                                Spacer(Modifier.width(6.dp))
                                NoteTypeBadge(item.type)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = item.title.ifBlank { "未命名笔记" },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        val ids = selectedIds.toList()
                        onDismiss()
                        if (ids.isNotEmpty()) onConfirm(ids)
                    },
                    enabled = selectedIds.isNotEmpty(),
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (selectedIds.isEmpty()) "加入" else "加入 (${selectedIds.size})")
                }
            }
        }
    }
}
