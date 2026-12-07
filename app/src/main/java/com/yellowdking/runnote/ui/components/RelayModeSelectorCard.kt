package com.yellowdking.runnote.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.core.relay.SevenTapDetector
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag

@Composable
fun RelayStatusDot(
    ok: Boolean?,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    Box(
        modifier = modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(
                when (ok) {
                    true -> colors.success
                    false -> colors.danger
                    null -> colors.accent
                }
            ),
    )
}

/**
 * Reusable minimalist relay mode selector encapsulating:
 * - Optional "本地离线" + "官方默认" / "自定义中继" segmented pill
 * - 7-tap [SevenTapDetector] + "口令验证" [AlertDialog]
 * - Status dot + status text + optional trailing pill + "测试" button
 * - Custom host/URI (+ optional port) input & save row
 */
@Composable
fun RelayModeSelectorCard(
    mode: String,
    statusText: String,
    pingOk: Boolean?,
    busy: Boolean,
    allowOffline: Boolean = false,
    onSelectOfflineTab: () -> Unit = {},
    onSelectBuiltinTab: () -> Unit,
    onSelectCustomTab: () -> Unit,
    onToggleCnMode: (verifiedPasscode: String?) -> Unit,
    onInvalidPasscode: () -> Unit = {},
    onTestClick: () -> Unit,
    trailingStatusAction: (@Composable () -> Unit)? = null,
    isCnUnlocked: Boolean = RelayGateManager.normalizeMode(mode) == RelayGateManager.MODE_BUILTIN_CN,
    customHost: String = "",
    onCustomHostChange: (String) -> Unit = {},
    customHostPlaceholder: String = "IP 或域名",
    customPort: String? = null,
    onCustomPortChange: ((String) -> Unit)? = null,
    customPortPlaceholder: String = "",
    saveButtonLabel: String = "保存",
    saveEnabled: Boolean = customHost.isNotBlank(),
    onSaveCustomClick: () -> Unit = {},
    middleContent: (@Composable () -> Unit)? = null,
    customExtraContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val normalizedMode = RelayGateManager.normalizeMode(mode)
    val tapDetector = remember { SevenTapDetector() }
    var showPasscodeDialog by remember { mutableStateOf(false) }
    var passcodeDraft by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val pillOptions = if (allowOffline) {
            listOf(
                RelayGateManager.MODE_OFFLINE to "本地离线",
                RelayGateManager.MODE_BUILTIN to "官方默认",
                RelayGateManager.MODE_CUSTOM to "自定义中继",
            )
        } else {
            listOf(
                RelayGateManager.MODE_BUILTIN to "官方默认",
                RelayGateManager.MODE_CUSTOM to "自定义中继",
            )
        }
        val selectedPillKey = when {
            allowOffline && normalizedMode == RelayGateManager.MODE_OFFLINE -> RelayGateManager.MODE_OFFLINE
            normalizedMode == RelayGateManager.MODE_CUSTOM -> RelayGateManager.MODE_CUSTOM
            else -> RelayGateManager.MODE_BUILTIN
        }

        PillToggleGroup(
            options = pillOptions,
            selectedKey = selectedPillKey,
            onSelect = { key ->
                if (busy) return@PillToggleGroup
                when (key) {
                    RelayGateManager.MODE_OFFLINE -> {
                        tapDetector.reset()
                        onSelectOfflineTab()
                    }
                    RelayGateManager.MODE_BUILTIN -> {
                        if (tapDetector.registerTap()) {
                            if (isCnUnlocked) {
                                onToggleCnMode(null)
                            } else {
                                passcodeDraft = ""
                                showPasscodeDialog = true
                            }
                            return@PillToggleGroup
                        }
                        onSelectBuiltinTab()
                    }
                    else -> {
                        tapDetector.reset()
                        onSelectCustomTab()
                    }
                }
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RelayStatusDot(ok = pingOk)
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                trailingStatusAction?.invoke()
                TextButton(
                    enabled = !busy,
                    onClick = onTestClick,
                ) {
                    Text(
                        text = "测试",
                        color = colors.accent,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        middleContent?.invoke()

        if (normalizedMode == RelayGateManager.MODE_CUSTOM) {
            if (customPort != null && onCustomPortChange != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = customHost,
                        onValueChange = onCustomHostChange,
                        enabled = !busy,
                        placeholder = { Text(customHostPlaceholder) },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.weight(2f),
                    )
                    OutlinedTextField(
                        value = customPort,
                        onValueChange = onCustomPortChange,
                        enabled = !busy,
                        placeholder = { Text(customPortPlaceholder) },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                OutlinedTextField(
                    value = customHost,
                    onValueChange = onCustomHostChange,
                    enabled = !busy,
                    placeholder = { Text(customHostPlaceholder) },
                    singleLine = true,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Button(
                enabled = !busy && saveEnabled,
                onClick = onSaveCustomClick,
                shape = RoundedCornerShape(RunNoteRadii.pill),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(saveButtonLabel)
            }

            customExtraContent?.invoke()
        }
    }

    if (showPasscodeDialog) {
        AlertDialog(
            onDismissRequest = { showPasscodeDialog = false },
            title = {
                SyncDialogWindowSecureFlag()
                Text("口令验证")
            },
            text = {
                OutlinedTextField(
                    value = passcodeDraft,
                    onValueChange = { passcodeDraft = it },
                    placeholder = { Text("输入验证口令") },
                    singleLine = true,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val pass = passcodeDraft.trim()
                        showPasscodeDialog = false
                        if (!RelayGateManager.verifyUnlockPasscode(pass)) {
                            onInvalidPasscode()
                        } else {
                            onToggleCnMode(pass)
                        }
                    },
                ) {
                    Text("确认", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPasscodeDialog = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}
