package com.yellowdking.runnote.ui.components

import android.os.CancellationSignal
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LockedNoteGateScreen(
    noteTitle: String,
    biometricAllowed: Boolean,
    onBack: () -> Unit,
    onUnlockPasscode: suspend (String) -> Result<Unit>,
    onUnlockBiometric: suspend () -> Result<Unit>,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var passcode by remember { mutableStateOf("") }
    var showPasscode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var activeSignal by remember { mutableStateOf<CancellationSignal?>(null) }

    val canUseBiometric = remember(context, biometricAllowed) {
        biometricAllowed && NotePrivacyLockEngine.isBiometricAvailable(context)
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeSignal?.cancel() }
            activeSignal = null
        }
    }

    fun submitPasscode() {
        if (busy || passcode.isEmpty()) return
        scope.launch {
            busy = true
            errorText = null
            val res = onUnlockPasscode(passcode)
            busy = false
            res.onSuccess {
                passcode = ""
            }.onFailure { err ->
                errorText = err.message?.ifBlank { "口令错误" } ?: "口令错误"
            }
        }
    }

    fun triggerBiometric() {
        if (busy || !canUseBiometric) return
        errorText = null
        runCatching { activeSignal?.cancel() }
        activeSignal = NotePrivacyLockEngine.authenticateBiometric(
            context = context,
            title = "解锁",
            onSuccess = {
                activeSignal = null
                scope.launch {
                    busy = true
                    val res = onUnlockBiometric()
                    busy = false
                    res.onFailure { err ->
                        errorText = err.message?.ifBlank { "验证未通过" } ?: "验证未通过"
                    }
                }
            },
            onError = { msg ->
                activeSignal = null
                if (msg.isNotBlank()) {
                    errorText = msg
                }
            },
        )
    }

    Scaffold(
        containerColor = colors.bgApp,
        topBar = {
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
                    Text(
                        text = noteTitle.ifBlank { "未命名笔记" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 380.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colors.accentSoft,
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = "已加锁",
                                tint = colors.accent,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    Text(
                        text = "已加锁",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                    )

                    OutlinedTextField(
                        value = passcode,
                        onValueChange = {
                            passcode = it
                            if (errorText != null) errorText = null
                        },
                        placeholder = { Text("口令", color = colors.textMuted) },
                        singleLine = true,
                        visualTransformation = if (showPasscode) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showPasscode = !showPasscode }) {
                                Icon(
                                    imageVector = if (showPasscode) {
                                        Icons.Rounded.VisibilityOff
                                    } else {
                                        Icons.Rounded.Visibility
                                    },
                                    contentDescription = null,
                                    tint = colors.textMuted,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitPasscode() }),
                        shape = RoundedCornerShape(RunNoteRadii.sm),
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

                    if (!errorText.isNullOrBlank()) {
                        Text(
                            text = errorText!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.danger,
                        )
                    }

                    Button(
                        onClick = { submitPasscode() },
                        enabled = !busy && passcode.isNotEmpty(),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("解锁")
                    }

                    if (canUseBiometric) {
                        OutlinedButton(
                            onClick = { triggerBiometric() },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("生物识别解锁", color = colors.textPrimary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NoteUnlockDialog(
    biometricAllowed: Boolean,
    onDismiss: () -> Unit,
    onUnlockPasscode: suspend (String) -> Result<Unit>,
    onUnlockBiometric: suspend () -> Result<Unit>,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var passcode by remember { mutableStateOf("") }
    var showPasscode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var activeSignal by remember { mutableStateOf<CancellationSignal?>(null) }

    val canUseBiometric = remember(context, biometricAllowed) {
        biometricAllowed && NotePrivacyLockEngine.isBiometricAvailable(context)
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeSignal?.cancel() }
            activeSignal = null
        }
    }

    fun submit() {
        if (busy || passcode.isEmpty()) return
        scope.launch {
            busy = true
            errorText = null
            val res = onUnlockPasscode(passcode)
            busy = false
            res.onSuccess {
                onDismiss()
            }.onFailure { err ->
                errorText = err.message?.ifBlank { "口令错误" } ?: "口令错误"
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.bgSurface,
        title = {
            SyncDialogWindowSecureFlag()
            Text("解锁", color = colors.textPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = passcode,
                    onValueChange = {
                        passcode = it
                        if (errorText != null) errorText = null
                    },
                    placeholder = { Text("口令", color = colors.textMuted) },
                    singleLine = true,
                    visualTransformation = if (showPasscode) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showPasscode = !showPasscode }) {
                            Icon(
                                imageVector = if (showPasscode) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = null,
                                tint = colors.textMuted,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (canUseBiometric) {
                    OutlinedButton(
                        onClick = {
                            if (busy) return@OutlinedButton
                            errorText = null
                            runCatching { activeSignal?.cancel() }
                            activeSignal = NotePrivacyLockEngine.authenticateBiometric(
                                context = context,
                                title = "解锁",
                                onSuccess = {
                                    activeSignal = null
                                    scope.launch {
                                        busy = true
                                        val res = onUnlockBiometric()
                                        busy = false
                                        res.onSuccess { onDismiss() }
                                            .onFailure { err ->
                                                errorText = err.message?.ifBlank { "验证未通过" } ?: "验证未通过"
                                            }
                                    }
                                },
                                onError = { msg ->
                                    activeSignal = null
                                    if (msg.isNotBlank()) errorText = msg
                                },
                            )
                        },
                        enabled = !busy,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("生物识别解锁", color = colors.textPrimary)
                    }
                }
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && passcode.isNotEmpty(),
                onClick = { submit() },
            ) {
                Text("解锁", color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
            ) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@Composable
fun SetNoteLockDialog(
    isModifyingExisting: Boolean = false,
    initialBiometricAllowed: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: suspend (currentPasscode: String, newPasscode: String, biometricAllowed: Boolean) -> Result<Unit>,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()

    var currentPasscode by remember { mutableStateOf("") }
    var newPasscode by remember { mutableStateOf("") }
    var confirmPasscode by remember { mutableStateOf("") }
    var biometricAllowed by remember { mutableStateOf(initialBiometricAllowed) }
    var showPasswords by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (busy) return
        when {
            isModifyingExisting && currentPasscode.isEmpty() -> {
                errorText = "请输入当前口令"
                return
            }
            newPasscode.trim().length < 4 -> {
                errorText = "口令至少 4 位"
                return
            }
            newPasscode != confirmPasscode -> {
                errorText = "两次输入不一致"
                return
            }
        }
        scope.launch {
            busy = true
            errorText = null
            val res = onConfirm(currentPasscode, newPasscode, biometricAllowed)
            busy = false
            res.onSuccess {
                onDismiss()
            }.onFailure { err ->
                errorText = err.message?.ifBlank { "口令错误" } ?: "口令错误"
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.bgSurface,
        title = {
            SyncDialogWindowSecureFlag()
            Text(
                text = if (isModifyingExisting) "修改口令" else "设置口令",
                color = colors.textPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val transformation = if (showPasswords) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                }
                if (isModifyingExisting) {
                    OutlinedTextField(
                        value = currentPasscode,
                        onValueChange = {
                            currentPasscode = it
                            if (errorText != null) errorText = null
                        },
                        placeholder = { Text("当前口令", color = colors.textMuted) },
                        singleLine = true,
                        visualTransformation = transformation,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = newPasscode,
                    onValueChange = {
                        newPasscode = it
                        if (errorText != null) errorText = null
                    },
                    placeholder = { Text("口令", color = colors.textMuted) },
                    singleLine = true,
                    visualTransformation = transformation,
                    trailingIcon = {
                        IconButton(onClick = { showPasswords = !showPasswords }) {
                            Icon(
                                imageVector = if (showPasswords) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = null,
                                tint = colors.textMuted,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next,
                    ),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = confirmPasscode,
                    onValueChange = {
                        confirmPasscode = it
                        if (errorText != null) errorText = null
                    },
                    placeholder = { Text("确认口令", color = colors.textMuted) },
                    singleLine = true,
                    visualTransformation = transformation,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "允许生物识别",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    Switch(
                        checked = biometricAllowed,
                        onCheckedChange = { biometricAllowed = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccent,
                            checkedTrackColor = colors.accent,
                        ),
                    )
                }

                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && newPasscode.isNotEmpty() && confirmPasscode.isNotEmpty(),
                onClick = { submit() },
            ) {
                Text("确定", color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
            ) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageNoteLockSheet(
    onRelockNow: () -> Unit,
    onChangePasscode: () -> Unit,
    onRemoveLock: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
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
                text = "已加锁",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            ListItem(
                headlineContent = { Text("立即锁定", color = colors.textPrimary) },
                leadingContent = {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = colors.accent)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    onRelockNow()
                },
            )
            ListItem(
                headlineContent = { Text("修改口令", color = colors.textPrimary) },
                leadingContent = {
                    Icon(Icons.Rounded.Edit, contentDescription = null, tint = colors.textPrimary)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    onChangePasscode()
                },
            )
            ListItem(
                headlineContent = { Text("移除锁", color = colors.danger) },
                leadingContent = {
                    Icon(Icons.Outlined.LockOpen, contentDescription = null, tint = colors.danger)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    onRemoveLock()
                },
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
fun RemoveNoteLockDialog(
    biometricAllowed: Boolean,
    onDismiss: () -> Unit,
    onConfirmRemove: suspend (passcode: String, biometricVerified: Boolean) -> Result<Unit>,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var passcode by remember { mutableStateOf("") }
    var showPasscode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var activeSignal by remember { mutableStateOf<CancellationSignal?>(null) }

    val canUseBiometric = remember(context, biometricAllowed) {
        biometricAllowed && NotePrivacyLockEngine.isBiometricAvailable(context)
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeSignal?.cancel() }
            activeSignal = null
        }
    }

    fun submitPasscode() {
        if (busy || passcode.isEmpty()) return
        scope.launch {
            busy = true
            errorText = null
            val res = onConfirmRemove(passcode, false)
            busy = false
            res.onSuccess {
                onDismiss()
            }.onFailure { err ->
                errorText = err.message?.ifBlank { "口令错误" } ?: "口令错误"
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.bgSurface,
        title = {
            SyncDialogWindowSecureFlag()
            Text("移除锁", color = colors.textPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = passcode,
                    onValueChange = {
                        passcode = it
                        if (errorText != null) errorText = null
                    },
                    placeholder = { Text("口令", color = colors.textMuted) },
                    singleLine = true,
                    visualTransformation = if (showPasscode) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showPasscode = !showPasscode }) {
                            Icon(
                                imageVector = if (showPasscode) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = null,
                                tint = colors.textMuted,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submitPasscode() }),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (canUseBiometric) {
                    OutlinedButton(
                        onClick = {
                            if (busy) return@OutlinedButton
                            errorText = null
                            runCatching { activeSignal?.cancel() }
                            activeSignal = NotePrivacyLockEngine.authenticateBiometric(
                                context = context,
                                title = "移除锁",
                                onSuccess = {
                                    activeSignal = null
                                    scope.launch {
                                        busy = true
                                        val res = onConfirmRemove("", true)
                                        busy = false
                                        res.onSuccess { onDismiss() }
                                            .onFailure { err ->
                                                errorText = err.message?.ifBlank { "验证未通过" } ?: "验证未通过"
                                            }
                                    }
                                },
                                onError = { msg ->
                                    activeSignal = null
                                    if (msg.isNotBlank()) errorText = msg
                                },
                            )
                        },
                        enabled = !busy,
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("生物识别解锁", color = colors.textPrimary)
                    }
                }

                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && passcode.isNotEmpty(),
                onClick = { submitPasscode() },
            ) {
                Text("确定", color = colors.danger)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
            ) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}
