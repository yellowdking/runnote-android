package com.yellowdking.runnote.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestorePage
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.VaultStatus
import com.yellowdking.runnote.ui.components.RunNoteBrandMark
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

@Composable
fun AuthScreen(
    status: VaultStatus,
    errorMessage: String?,
    busy: Boolean,
    onInitPassword: (String) -> Unit,
    onInitLocal: () -> Unit,
    onUnlock: (String) -> Unit,
    onRestoreBackup: ((Uri) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var dismissedExternalError by remember(errorMessage) { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }

    val isCorrupt = status.corrupt
    val isFirstSetup = !status.exists && !isCorrupt
    val canUnlockWithPassword = !isFirstSetup && (!isCorrupt || status.authMode == "password")
    val displayError = localError ?: errorMessage?.takeUnless { dismissedExternalError }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !busy) {
            localError = null
            onRestoreBackup?.invoke(uri)
        }
    }

    fun submit() {
        if (busy || !isFirstSetup && !canUnlockWithPassword) return
        localError = null
        dismissedExternalError = false
        if (isFirstSetup) {
            if (password.length < 4) {
                localError = "密码至少 4 位"
                return
            }
            if (password != confirmPassword) {
                localError = "两次密码不一致"
                return
            }
            onInitPassword(password)
        } else {
            if (password.isEmpty()) {
                localError = "请输入主密码"
                return
            }
            onUnlock(password)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgApp)
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(RunNoteRadii.modal),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.border),
            shadowElevation = 2.dp,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (isCorrupt) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.card),
                        color = colors.danger.copy(alpha = 0.14f),
                        modifier = Modifier.size(56.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = colors.danger,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                } else {
                    RunNoteBrandMark(
                        onBadge = true,
                        modifier = Modifier.size(58.dp),
                    )
                }

                Text(
                    text = "润记",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )

                if (isCorrupt) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.danger.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "数据文件损坏，请从备份恢复",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.danger,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

                if (isFirstSetup || canUnlockWithPassword) {
                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedContainerColor = colors.bgInset,
                        unfocusedContainerColor = colors.bgInset,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        cursorColor = colors.accent,
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            localError = null
                            dismissedExternalError = true
                        },
                        enabled = !busy,
                        placeholder = {
                            Text(
                                text = if (isFirstSetup) "设置主密码" else "输入主密码",
                                color = colors.textMuted,
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }, enabled = !busy) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = null,
                                    tint = colors.textMuted,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = if (isFirstSetup) ImeAction.Next else ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submit() },
                        ),
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (isFirstSetup) {
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = {
                                confirmPassword = it
                                localError = null
                                dismissedExternalError = true
                            },
                            enabled = !busy,
                            placeholder = {
                                Text("确认主密码", color = colors.textMuted)
                            },
                            singleLine = true,
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPassword = !showPassword }, enabled = !busy) {
                                    Icon(
                                        imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null,
                                        tint = colors.textMuted,
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { submit() },
                            ),
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (!displayError.isNullOrBlank()) {
                    Text(
                        text = displayError,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(2.dp))

                if (isFirstSetup || canUnlockWithPassword) {
                    Button(
                        onClick = { submit() },
                        enabled = !busy,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.onAccent,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = if (isFirstSetup) "启用密码" else "解锁",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }

                if (isFirstSetup) {
                    TextButton(
                        onClick = { if (!busy) onInitLocal() },
                        enabled = !busy,
                    ) {
                        Text(
                            text = "暂不设密码",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                    }
                }

                if (onRestoreBackup != null) {
                    if (isCorrupt) {
                        OutlinedButton(
                            onClick = { restoreLauncher.launch(arrayOf("*/*")) },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestorePage,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("恢复备份", color = colors.accent)
                        }
                    } else {
                        TextButton(
                            onClick = { restoreLauncher.launch(arrayOf("*/*")) },
                            enabled = !busy,
                        ) {
                            Text(
                                text = "恢复备份",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}
