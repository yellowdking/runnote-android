package com.yellowdking.runnote.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.BuildConfig
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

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
