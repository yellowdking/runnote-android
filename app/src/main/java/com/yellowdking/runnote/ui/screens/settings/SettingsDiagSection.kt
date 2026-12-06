package com.yellowdking.runnote.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.BuildConfig
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.data.LocalSnapshotInfo
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun shareSanitizedDiagnostics(
    context: Context,
    versionName: String = BuildConfig.VERSION_NAME,
) {
    val json = DiagLogger.exportJson(versionName)
    runCatching {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_TEXT, json)
        }
        context.startActivity(Intent.createChooser(sendIntent, "导出诊断"))
    }
}

private val SNAPSHOT_DISPLAY_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun formatSnapshotTimestamp(iso: String): String =
    runCatching {
        SNAPSHOT_DISPLAY_FMT.withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
    }.getOrDefault(iso)

@Composable
internal fun SettingsLocalSnapshotsSection(
    snapshots: List<LocalSnapshotInfo>,
    busy: Boolean,
    onCreateSnapshot: () -> Unit,
    onRestoreSnapshot: (LocalSnapshotInfo) -> Unit,
    onDeleteSnapshot: (LocalSnapshotInfo) -> Unit,
) {
    val colors = RunNoteTheme.colors
    SettingsSection("本地快照") {
        OutlinedButton(
            enabled = !busy,
            onClick = onCreateSnapshot,
            shape = RoundedCornerShape(RunNoteRadii.pill),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("创建快照", color = colors.textPrimary)
        }
        snapshots.forEach { snap ->
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.sm),
                color = colors.bgInset,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = formatSnapshotTimestamp(snap.createdAt),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        val sizeText = OfficeCodec.formatDocSize(snap.sizeBytes)
                        if (sizeText.isNotEmpty()) {
                            Text(
                                text = sizeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMuted,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            enabled = !busy,
                            onClick = { onRestoreSnapshot(snap) },
                        ) {
                            Text("恢复", color = colors.accent)
                        }
                        TextButton(
                            enabled = !busy,
                            onClick = { onDeleteSnapshot(snap) },
                        ) {
                            Text("删除", color = colors.danger)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsBackupAndDiagSection(
    busy: Boolean,
    versionName: String = BuildConfig.VERSION_NAME,
    onExportBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onPruneCache: () -> Unit,
    onShowToast: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    SettingsSection("备份与缓存") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                enabled = !busy,
                onClick = onExportBackup,
                shape = RoundedCornerShape(RunNoteRadii.pill),
                modifier = Modifier.weight(1f),
            ) {
                Text("导出备份", color = colors.textPrimary)
            }
            OutlinedButton(
                enabled = !busy,
                onClick = onRestoreBackup,
                shape = RoundedCornerShape(RunNoteRadii.pill),
                modifier = Modifier.weight(1f),
            ) {
                Text("恢复备份", color = colors.textPrimary)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                enabled = !busy,
                onClick = onPruneCache,
                shape = RoundedCornerShape(RunNoteRadii.pill),
                modifier = Modifier.weight(1f),
            ) {
                Text("清理缓存", color = colors.textPrimary)
            }
            OutlinedButton(
                enabled = !busy,
                onClick = {
                    val json = DiagLogger.exportJson(versionName)
                    runCatching {
                        clipboard.setText(AnnotatedString(json))
                        onShowToast("已复制诊断信息")
                    }.onFailure {
                        shareSanitizedDiagnostics(context, versionName)
                    }
                },
                shape = RoundedCornerShape(RunNoteRadii.pill),
                modifier = Modifier.weight(1f),
            ) {
                Text("导出诊断", color = colors.textPrimary)
            }
        }
    }
}

@Composable
internal fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            content()
        }
    }
}

@Composable
internal fun OcrDeployGuideCard(
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DeployCommandCard(
        title = "自建识别服务",
        command = OcrClient.OCR_DEPLOY_CMD,
        onCopy = onCopy,
        modifier = modifier,
    )
}

@Composable
internal fun VoiceDeployGuideCard(
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DeployCommandCard(
        title = "自建服务",
        command = VoiceClient.VOICE_DEPLOY_CMD,
        onCopy = onCopy,
        modifier = modifier,
    )
}

@Composable
private fun DeployCommandCard(
    title: String,
    command: String,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCopy) {
                    Text("复制命令", color = colors.accent)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(RunNoteRadii.sm))
                    .background(colors.bgInset)
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(
                    text = command,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    ),
                    color = colors.textPrimary,
                )
            }
        }
    }
}
