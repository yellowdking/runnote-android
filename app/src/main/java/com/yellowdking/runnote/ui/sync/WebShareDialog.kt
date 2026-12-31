package com.yellowdking.runnote.ui.sync

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.sync.WebShareRecord
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.launch

private fun formatWebShareExpire(expiresAt: Long, burnAfterRead: Boolean): String {
    val diff = (expiresAt - System.currentTimeMillis() / 1000L).coerceAtLeast(0L)
    val timeTxt = when {
        diff >= 86_400L -> "${((diff + 86_399L) / 86_400L)} 天后失效"
        diff >= 3_600L -> "${((diff + 3_599L) / 3_600L)} 小时后失效"
        diff > 0L -> "${((diff + 59L) / 60L).coerceAtLeast(1L)} 分钟后失效"
        else -> "即将失效"
    }
    return if (burnAfterRead) "$timeTxt · 阅后即焚" else timeTxt
}

@Composable
private fun WebShareItemCard(
    item: WebShareRecord,
    showNoteTitle: Boolean,
    busy: Boolean,
    onCopy: () -> Unit,
    onRevoke: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (showNoteTitle) item.title.ifBlank { "无标题" } else item.url,
                style = if (showNoteTitle) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                fontFamily = if (showNoteTitle) null else FontFamily.Monospace,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatWebShareExpire(item.expiresAt, item.burnAfterRead),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onCopy) {
                        Text("复制", color = colors.accent)
                    }
                    TextButton(enabled = !busy, onClick = onRevoke) {
                        Text("撤销", color = colors.danger)
                    }
                }
            }
        }
    }
}

@Composable
fun WebShareDialog(
    syncEngine: SyncEngine,
    note: NoteSummary,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    var ttlSec by remember { mutableIntStateOf(86_400) }
    var burnAfterRead by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusErr by remember { mutableStateOf(false) }
    var latestShare by remember { mutableStateOf<WebShareRecord?>(null) }
    var shares by remember { mutableStateOf<List<WebShareRecord>>(emptyList()) }
    var historyExpanded by remember { mutableStateOf(false) }

    suspend fun refreshList() {
        shares = syncEngine.listWebShares(note.id)
    }

    LaunchedEffect(note.id) {
        refreshList()
    }

    fun shareSystem(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            context.startActivity(Intent.createChooser(intent, "分享链接"))
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.bgSurface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Link, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                Text("网页链接", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = note.title.ifBlank { "无标题" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Text("有效期", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                PillToggleGroup(
                    options = listOf("3600" to "1 小时", "86400" to "24 小时", "604800" to "7 天"),
                    selectedKey = ttlSec.toString(),
                    onSelect = { ttlSec = it.toIntOrNull() ?: 86_400 },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("阅后即焚", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                    Switch(checked = burnAfterRead, onCheckedChange = { burnAfterRead = it })
                }

                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            statusMsg = null
                            val res = syncEngine.createWebShare(note.id, ttlSec, burnAfterRead)
                            busy = false
                            res.onSuccess { rec ->
                                latestShare = rec
                                clipboard.setText(AnnotatedString(rec.url))
                                statusMsg = "已生成并复制链接"
                                statusErr = false
                                refreshList()
                            }.onFailure { err ->
                                statusMsg = err.message ?: "生成失败"
                                statusErr = true
                            }
                        }
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.onAccent)
                        Spacer(Modifier.width(8.dp))
                        Text("生成中…")
                    } else {
                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("生成链接")
                    }
                }

                if (!statusMsg.isNullOrBlank()) {
                    Text(
                        text = statusMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusErr) colors.danger else colors.accent,
                    )
                }

                latestShare?.let { cur ->
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.card),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = cur.url,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatWebShareExpire(cur.expiresAt, cur.burnAfterRead),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMuted,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(cur.url))
                                        statusMsg = "已复制链接"
                                        statusErr = false
                                    },
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("复制")
                                }
                                OutlinedButton(
                                    onClick = { shareSystem(cur.url) },
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("分享")
                                }
                            }
                        }
                    }
                }

                if (shares.isNotEmpty()) {
                    TextButton(
                        onClick = { historyExpanded = !historyExpanded },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "已生成 ${shares.size} 条链接",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                            Icon(
                                imageVector = if (historyExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (historyExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            shares.forEach { item ->
                                WebShareItemCard(
                                    item = item,
                                    showNoteTitle = false,
                                    busy = busy,
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(item.url))
                                        statusMsg = "已复制链接"
                                        statusErr = false
                                    },
                                    onRevoke = {
                                        scope.launch {
                                            busy = true
                                            val res = syncEngine.revokeWebShare(item.id)
                                            busy = false
                                            res.onSuccess {
                                                if (latestShare?.id == item.id) latestShare = null
                                                statusMsg = "已撤销"
                                                statusErr = false
                                                refreshList()
                                            }.onFailure { err ->
                                                statusMsg = err.message ?: "撤销失败"
                                                statusErr = true
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}

@Composable
fun AllWebSharesDialog(
    syncEngine: SyncEngine,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusErr by remember { mutableStateOf(false) }
    var shares by remember { mutableStateOf<List<WebShareRecord>>(emptyList()) }

    suspend fun refreshAll() {
        loading = true
        shares = syncEngine.listWebShares(null)
        loading = false
    }

    LaunchedEffect(Unit) {
        refreshAll()
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.bgSurface,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Link, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                    Text("分享链接", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                }
                if (!loading && shares.size >= 2) {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = syncEngine.revokeAllWebShares(null)
                                busy = false
                                res.onSuccess {
                                    shares = emptyList()
                                    statusMsg = "已全部撤销"
                                    statusErr = false
                                }.onFailure { err ->
                                    statusMsg = err.message ?: "撤销失败"
                                    statusErr = true
                                }
                            }
                        },
                    ) {
                        Text("全部撤销", color = colors.danger)
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!statusMsg.isNullOrBlank()) {
                    Text(
                        text = statusMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusErr) colors.danger else colors.accent,
                    )
                }
                when {
                    loading -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accent)
                            Spacer(Modifier.width(8.dp))
                            Text("正在检查…", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                        }
                    }
                    shares.isEmpty() -> {
                        Text(
                            text = "暂无有效链接",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            modifier = Modifier.padding(vertical = 20.dp),
                        )
                    }
                    else -> {
                        shares.forEach { item ->
                            WebShareItemCard(
                                item = item,
                                showNoteTitle = true,
                                busy = busy,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(item.url))
                                    statusMsg = "已复制链接"
                                    statusErr = false
                                },
                                onRevoke = {
                                    scope.launch {
                                        busy = true
                                        val res = syncEngine.revokeWebShare(item.id)
                                        busy = false
                                        res.onSuccess {
                                            shares = shares.filterNot { it.id == item.id }
                                            statusMsg = "已撤销"
                                            statusErr = false
                                        }.onFailure { err ->
                                            statusMsg = err.message ?: "撤销失败"
                                            statusErr = true
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}
