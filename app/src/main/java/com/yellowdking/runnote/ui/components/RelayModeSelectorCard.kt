package com.yellowdking.runnote.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.core.relay.SevenTapDetector
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.RelayMode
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

@Composable
fun SyncRelayConfigCard(
    mode: RelayMode,
    customUriSet: Boolean,
    deviceLabel: String,
    pingText: String,
    pingOk: Boolean?,
    busy: Boolean,
    customUriDraft: String,
    onCustomUriDraftChange: (String) -> Unit,
    onTestClick: (draftUri: String?) -> Unit,
    onSaveCustomRelay: (uri: String) -> Unit,
    onClearRelay: () -> Unit,
    onUnlockCnRelay: (passcode: String) -> Unit,
    onInvalidPasscode: () -> Unit,
    onSaveDeviceLabel: (String) -> Unit,
    onCopyDeployCmd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val tapDetector = remember { SevenTapDetector() }
    val silentInteraction = remember { MutableInteractionSource() }

    var showConfigEditor by remember { mutableStateOf(false) }
    var editingLabel by remember { mutableStateOf(false) }
    var labelDraft by remember(deviceLabel) { mutableStateOf(deviceLabel) }
    var guideExpanded by remember { mutableStateOf(false) }
    var showPasscodeDialog by remember { mutableStateOf(false) }
    var passcodeDraft by remember { mutableStateOf("") }

    val badgeLabel = when (mode) {
        RelayMode.CUSTOM -> if (customUriSet) "自定义中继" else "未配置中继"
        RelayMode.BUILTIN_CN -> "官方默认中继"
        RelayMode.BUILTIN -> "未配置中继"
    }
    val badgeBg = when (mode) {
        RelayMode.BUILTIN_CN -> colors.accentSoft
        else -> colors.bgSurface
    }
    val badgeTextColor = when (mode) {
        RelayMode.BUILTIN_CN -> colors.accent
        RelayMode.CUSTOM -> colors.textPrimary
        RelayMode.BUILTIN -> colors.textSecondary
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.xs),
                        color = badgeBg,
                        border = BorderStroke(
                            1.dp,
                            if (mode == RelayMode.BUILTIN_CN) colors.accent.copy(alpha = 0.35f) else colors.borderSubtle,
                        ),
                        modifier = Modifier.clickable(
                            interactionSource = silentInteraction,
                            indication = null,
                            enabled = !busy,
                        ) {
                            if (tapDetector.registerTap()) {
                                if (mode == RelayMode.BUILTIN_CN) {
                                    onClearRelay()
                                } else {
                                    passcodeDraft = ""
                                    showPasscodeDialog = true
                                }
                            }
                        },
                    ) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                if (pingText.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RelayStatusDot(ok = pingOk)
                        Text(
                            text = pingText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (pingOk == false) colors.danger else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        tapDetector.reset()
                        onTestClick(if (showConfigEditor && customUriDraft.isNotBlank()) customUriDraft else null)
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.xs),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("连接测试", color = colors.textPrimary, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = {
                        tapDetector.reset()
                        showConfigEditor = !showConfigEditor
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.xs),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("配置中继", color = colors.textPrimary, maxLines = 1, softWrap = false)
                }
            }

            if (showConfigEditor) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customUriDraft,
                        onValueChange = onCustomUriDraftChange,
                        enabled = !busy,
                        placeholder = {
                            Text(
                                text = if (customUriSet) "已保存自定义中继，粘贴新链接可替换" else "粘贴中继链接",
                                color = colors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { showConfigEditor = false },
                            enabled = !busy,
                        ) {
                            Text("取消", color = colors.textSecondary)
                        }
                        if (mode == RelayMode.CUSTOM && customUriSet) {
                            TextButton(
                                onClick = {
                                    onClearRelay()
                                    showConfigEditor = false
                                },
                                enabled = !busy,
                            ) {
                                Text("清除配置", color = colors.danger)
                            }
                        }
                        Button(
                            onClick = {
                                onSaveCustomRelay(customUriDraft)
                                showConfigEditor = false
                            },
                            enabled = !busy && customUriDraft.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                            ),
                        ) {
                            Text("保存", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.borderSubtle)

            if (editingLabel) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = labelDraft,
                        onValueChange = { labelDraft = it.take(64) },
                        enabled = !busy,
                        placeholder = { Text("本机名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            labelDraft = deviceLabel
                            editingLabel = false
                        },
                        enabled = !busy,
                    ) {
                        Text("取消", color = colors.textSecondary)
                    }
                    Button(
                        onClick = {
                            val clean = labelDraft.trim().take(64)
                            if (clean.isNotEmpty()) {
                                onSaveDeviceLabel(clean)
                                editingLabel = false
                            }
                        },
                        enabled = !busy && labelDraft.isNotBlank(),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                    ) {
                        Text("保存", maxLines = 1, softWrap = false)
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "本机名称：$deviceLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            labelDraft = deviceLabel
                            editingLabel = true
                        },
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("修改名称", color = colors.accent, maxLines = 1, softWrap = false)
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(RunNoteRadii.xs))
                        .clickable { guideExpanded = !guideExpanded }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (guideExpanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "自建中继",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                }

                if (guideExpanded) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.md),
                        color = colors.bgSurface,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "自建部署命令",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textSecondary,
                                    fontWeight = FontWeight.Medium,
                                )
                                TextButton(
                                    onClick = onCopyDeployCmd,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("复制命令", color = colors.accent, maxLines = 1, softWrap = false)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(RunNoteRadii.xs))
                                    .background(colors.bgInset)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp),
                            ) {
                                Text(
                                    text = RelayConfig.RELAY_DEPLOY_CMD,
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
            }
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
                    visualTransformation = PasswordVisualTransformation(),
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
                            onUnlockCnRelay(pass)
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
