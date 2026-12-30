package com.yellowdking.runnote.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.sync.PairedDevice
import com.yellowdking.runnote.sync.PeerCatalogEntry
import com.yellowdking.runnote.sync.RemoteNoteSyncState
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.launch

@Composable
fun PeerPullDialog(
    device: PairedDevice,
    syncEngine: SyncEngine,
    onPulled: (Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(true) }
    var pulling by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf<List<PeerCatalogEntry>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun loadCatalog() {
        scope.launch {
            loading = true
            errorMsg = null
            selectedIds = emptySet()
            val res = syncEngine.fetchPeerCatalog(device.deviceId)
            loading = false
            res.onSuccess { cat ->
                notes = cat.notes
            }.onFailure { err ->
                errorMsg = err.message ?: "获取目录失败"
            }
        }
    }

    LaunchedEffect(device.deviceId) {
        loadCatalog()
    }

    val filtered = remember(notes, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) notes else notes.filter { it.title.lowercase().contains(q) }
    }
    val pendingCount = remember(notes) { notes.count { it.syncState != RemoteNoteSyncState.SYNCED } }

    AlertDialog(
        onDismissRequest = { if (!pulling) onDismiss() },
        containerColor = colors.bgSurface,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "获取 · ${device.label}",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { loadCatalog() },
                    enabled = !loading && !pulling,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = colors.textSecondary)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when {
                    loading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = colors.accent)
                                Text("正在获取目录…", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                            }
                        }
                    }
                    !errorMsg.isNullOrBlank() -> {
                        Text(errorMsg!!, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
                    }
                    notes.isEmpty() -> {
                        Text("暂无可获取笔记", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                    }
                    else -> {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("搜索笔记标题", color = colors.textMuted) },
                            singleLine = true,
                            enabled = !pulling,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "共 ${notes.size} 篇" + if (pendingCount > 0) " · 待更新 $pendingCount 篇" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (pendingCount > 0) {
                                    TextButton(
                                        onClick = {
                                            selectedIds = notes
                                                .filter { it.syncState != RemoteNoteSyncState.SYNCED }
                                                .take(50)
                                                .map { it.id }
                                                .toSet()
                                        },
                                        enabled = !pulling,
                                    ) {
                                        Text("选未同步", color = colors.accent)
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        selectedIds = if (selectedIds.isNotEmpty()) {
                                            emptySet()
                                        } else {
                                            filtered.take(50).map { it.id }.toSet()
                                        }
                                    },
                                    enabled = !pulling,
                                ) {
                                    Text(if (selectedIds.isNotEmpty()) "清空" else "全选", color = colors.textSecondary)
                                }
                            }
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(filtered, key = { it.id }) { item ->
                                val checked = item.id in selectedIds
                                val stateLabel = when (item.syncState) {
                                    RemoteNoteSyncState.NEW -> "新增"
                                    RemoteNoteSyncState.UPDATED -> "有更新"
                                    RemoteNoteSyncState.SYNCED -> "已同步"
                                }
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.sm),
                                    color = colors.bgInset,
                                    border = BorderStroke(1.dp, colors.borderSubtle),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !pulling) {
                                            selectedIds = if (checked) {
                                                selectedIds - item.id
                                            } else if (selectedIds.size < 50) {
                                                selectedIds + item.id
                                            } else {
                                                selectedIds
                                            }
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            enabled = !pulling,
                                            onCheckedChange = { on ->
                                                selectedIds = if (!on) {
                                                    selectedIds - item.id
                                                } else if (selectedIds.size < 50) {
                                                    selectedIds + item.id
                                                } else {
                                                    selectedIds
                                                }
                                            },
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        NoteTypeBadge(type = item.type)
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = stateLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (item.syncState == RemoteNoteSyncState.SYNCED) colors.textMuted else colors.accent,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!loading && errorMsg.isNullOrBlank() && notes.isNotEmpty()) {
                Button(
                    onClick = {
                        scope.launch {
                            pulling = true
                            val res = syncEngine.pullPeerNotes(device.deviceId, selectedIds.toList())
                            pulling = false
                            res.onSuccess { out ->
                                onPulled(out.imported.size, out.skippedCount)
                                loadCatalog()
                            }.onFailure { err ->
                                errorMsg = err.message ?: "获取失败"
                            }
                        }
                    },
                    enabled = !pulling && selectedIds.isNotEmpty(),
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text(if (pulling) "获取中…" else "获取 (${selectedIds.size})")
                }
            } else if (!loading && !errorMsg.isNullOrBlank()) {
                TextButton(onClick = { loadCatalog() }) {
                    Text("重试", color = colors.accent)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !pulling) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}
