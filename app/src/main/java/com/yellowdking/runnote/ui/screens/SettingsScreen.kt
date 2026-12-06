package com.yellowdking.runnote.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.BuildConfig
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.data.AppConfig
import com.yellowdking.runnote.data.DEFAULT_OCR_PORT
import com.yellowdking.runnote.data.DEFAULT_VOICE_PORT
import com.yellowdking.runnote.data.LocalSnapshotInfo
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.ParsedOcrEndpoint
import com.yellowdking.runnote.data.ParsedVoiceEndpoint
import com.yellowdking.runnote.data.RestoreResult
import com.yellowdking.runnote.data.VaultAuthException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VaultStatus
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.normalizeOcrMode
import com.yellowdking.runnote.data.normalizeVoiceMode
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.RelayMode
import com.yellowdking.runnote.sync.RelayPingResult
import com.yellowdking.runnote.sync.RelayStatus
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.components.RelayModeSelectorCard
import com.yellowdking.runnote.ui.sync.RelayDeployGuideCard
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun relayModeKey(mode: RelayMode): String = when (mode) {
    RelayMode.CUSTOM -> RelayGateManager.MODE_CUSTOM
    RelayMode.BUILTIN_CN -> RelayGateManager.MODE_BUILTIN_CN
    RelayMode.BUILTIN -> RelayGateManager.MODE_BUILTIN
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: AppConfig,
    vaultStatus: VaultStatus,
    vault: VaultManager,
    syncEngine: SyncEngine,
    onBack: () -> Unit,
    onConfigUpdated: (AppConfig) -> Unit,
    onVaultStatusUpdated: (VaultStatus) -> Unit,
    onVaultLocked: () -> Unit,
    onBackupRestored: (RestoreResult) -> Unit,
    onRestoreBackupUri: ((Uri) -> Unit)? = null,
    restoreBusy: Boolean = false,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    taskScope: CoroutineScope? = null,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val opScope = taskScope ?: uiScope
    val clipboard = LocalClipboardManager.current

    fun showToast(msg: String) {
        opScope.launch { snackbarHostState.showSnackbar(msg) }
    }

    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var showPasswords by remember { mutableStateOf(false) }
    var passwordBusy by remember { mutableStateOf(false) }
    var showRemovePasswordConfirm by remember { mutableStateOf(false) }

    var ocrMode by remember { mutableStateOf(normalizeOcrMode(config.ocr.mode)) }
    var ocrHost by remember { mutableStateOf(config.ocr.host) }
    var ocrPort by remember { mutableStateOf(config.ocr.port.toString()) }
    var ocrAutoIndex by remember { mutableStateOf(config.ocr.autoIndex) }
    var ocrStatusText by remember {
        mutableStateOf(
            RelayGateManager.statusLabel(
                mode = config.ocr.mode,
                customHost = config.ocr.host,
                customPort = config.ocr.port,
                defaultPort = DEFAULT_OCR_PORT,
            )
        )
    }
    var ocrPingOk by remember { mutableStateOf<Boolean?>(null) }
    var ocrBusy by remember { mutableStateOf(false) }

    var voiceMode by remember { mutableStateOf(normalizeVoiceMode(config.voice.mode)) }
    var voiceHost by remember { mutableStateOf(config.voice.host) }
    var voicePort by remember { mutableStateOf(config.voice.port.toString()) }
    var voiceStatusText by remember {
        mutableStateOf(
            RelayGateManager.statusLabel(
                mode = config.voice.mode,
                customHost = config.voice.host,
                customPort = config.voice.port,
                defaultPort = DEFAULT_VOICE_PORT,
            )
        )
    }
    var voicePingOk by remember { mutableStateOf<Boolean?>(null) }
    var voiceBusy by remember { mutableStateOf(false) }
    var voiceModelsCached by remember { mutableStateOf(true) }

    var relayStatus by remember { mutableStateOf(RelayStatus()) }
    var relayMode by remember { mutableStateOf(RelayMode.BUILTIN) }
    var customRelayUri by remember { mutableStateOf("") }
    var deviceLabel by remember { mutableStateOf(RelayConfig.DEFAULT_DEVICE_LABEL) }
    var relayStatusText by remember { mutableStateOf("官方中继") }
    var relayPingOk by remember { mutableStateOf<Boolean?>(null) }
    var relayBusy by remember { mutableStateOf(false) }

    var backupBusy by remember { mutableStateOf(false) }
    var localSnapshots by remember { mutableStateOf<List<LocalSnapshotInfo>>(emptyList()) }
    var pendingRestoreSnapshot by remember { mutableStateOf<LocalSnapshotInfo?>(null) }
    val isAnyBackupOrPasswordBusy = backupBusy || restoreBusy || passwordBusy

    BackHandler(enabled = isAnyBackupOrPasswordBusy) {}

    fun validateOcrInputs(): Result<ParsedOcrEndpoint> {
        val rawHost = ocrHost.trim()
        val rawPort = ocrPort.trim()
        val explicitPort = when {
            rawPort.isEmpty() -> if ("://" in rawHost || Regex(":\\d+$").containsMatchIn(rawHost)) 0 else DEFAULT_OCR_PORT
            else -> rawPort.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return Result.failure(IllegalArgumentException("端口须为 1–65535"))
        }
        return runCatching {
            val parsed = OcrClient.parseOcrEndpoint(rawHost, explicitPort)
            if (parsed.host.isBlank()) throw IllegalArgumentException("请填写 IP 或域名")
            parsed
        }.recoverCatching { err ->
            throw IllegalArgumentException(err.message ?: "服务地址无效")
        }
    }

    fun validateVoiceInputs(): Result<ParsedVoiceEndpoint> {
        val rawHost = voiceHost.trim()
        val rawPort = voicePort.trim()
        val explicitPort = when {
            rawPort.isEmpty() -> if ("://" in rawHost || Regex(":\\d+$").containsMatchIn(rawHost)) 0 else DEFAULT_VOICE_PORT
            else -> rawPort.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return Result.failure(IllegalArgumentException("端口须为 1–65535"))
        }
        return runCatching {
            val parsed = VoiceClient.parseVoiceEndpoint(rawHost, explicitPort)
            if (parsed.host.isBlank()) throw IllegalArgumentException("请填写 IP 或域名")
            parsed
        }.recoverCatching { err ->
            throw IllegalArgumentException(err.message ?: "服务地址无效")
        }
    }

    LaunchedEffect(Unit) {
        localSnapshots = withContext(Dispatchers.IO) {
            runCatching { vault.listLocalSnapshots() }.getOrDefault(emptyList())
        }
        val st = syncEngine.getRelayStatus()
        relayStatus = st
        relayMode = st.mode
        deviceLabel = st.deviceLabel
        relayStatusText = when {
            st.mode == RelayMode.CUSTOM && st.customUriSet -> "自定义中继"
            st.mode == RelayMode.CUSTOM -> "未配置自定义中继"
            st.mode == RelayMode.BUILTIN_CN -> "真·官方中继"
            else -> "官方中继"
        }

        if (config.ocr.configured) {
            val res = withContext(Dispatchers.IO) { OcrClient.ping(config.ocr) }
            ocrPingOk = res.ok
            if (res.ok) {
                ocrStatusText = when (normalizeOcrMode(config.ocr.mode)) {
                    RelayGateManager.MODE_OFFLINE -> res.statusText.ifBlank { "已就绪" }
                    "builtin_cn" -> "真·官方中继 · 已连通 ${res.latencyMs}ms"
                    else -> "已连通 ${res.latencyMs}ms"
                }
            }
        }
        if (config.voice.configured) {
            if (normalizeVoiceMode(config.voice.mode) == RelayGateManager.MODE_OFFLINE) {
                voiceModelsCached = withContext(Dispatchers.IO) { OfflineAiEngine.areTranslationModelsCached() }
            }
            val vRes = withContext(Dispatchers.IO) { VoiceClient.ping(config.voice, context = context) }
            voicePingOk = vRes.ok
            if (vRes.ok) {
                voiceStatusText = when (normalizeVoiceMode(config.voice.mode)) {
                    RelayGateManager.MODE_OFFLINE -> vRes.statusText.ifBlank { "已就绪" }
                    "builtin_cn" -> "真·官方中继 · 已连通 ${vRes.latencyMs}ms"
                    else -> "已连通 ${vRes.latencyMs}ms"
                }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null || backupBusy) return@rememberLauncherForActivityResult
        opScope.launch {
            backupBusy = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        vault.exportBackup(out)
                    } ?: error("无法写入文件")
                }
            }
            backupBusy = false
            res.onSuccess { count ->
                showToast("已导出 $count 个文件")
            }.onFailure { err ->
                DiagLogger.recordError("VAULT-BACKUP-EXPORT", "导出备份失败", err)
                showToast(err.message ?: "导出失败")
            }
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null || backupBusy || restoreBusy) return@rememberLauncherForActivityResult
        if (onRestoreBackupUri != null) {
            onRestoreBackupUri(uri)
            return@rememberLauncherForActivityResult
        }
        opScope.launch {
            backupBusy = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        vault.restoreBackup(input)
                    } ?: error("无法读取备份")
                }
            }
            backupBusy = false
            res.onSuccess { restored ->
                onBackupRestored(restored)
            }.onFailure { err ->
                DiagLogger.recordError("VAULT-BACKUP-RESTORE", "恢复备份失败", err)
                showToast(err.message ?: "恢复失败")
            }
        }
    }

    Scaffold(
        containerColor = colors.bgApp,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.bgApp,
                    titleContentColor = colors.textPrimary,
                ),
                navigationIcon = {
                    IconButton(
                        enabled = !isAnyBackupOrPasswordBusy,
                        onClick = onBack,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("设置") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (backupBusy || restoreBusy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.accent,
                    trackColor = colors.bgInset,
                )
            }

            // Appearance
            SettingsSection("外观") {
                Text("主题", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                PillToggleGroup(
                    options = listOf("light" to "浅色", "dark" to "深色", "system" to "跟随系统"),
                    selectedKey = config.theme,
                    onSelect = { nextTheme ->
                        opScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.saveConfig { it.copy(theme = nextTheme) } }
                            }
                            res.onSuccess { onConfigUpdated(it) }
                                .onFailure { showToast(it.message ?: "保存失败") }
                        }
                    },
                )
            }

            // Lock & Password
            SettingsSection("锁定与密码") {
                val isLocal = vaultStatus.authMode != "password"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("自动锁定", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    if (isLocal) {
                        Text("需先开启密码", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                    }
                }
                PillToggleGroup(
                    options = listOf("0" to "从不", "5" to "5分钟", "15" to "15分钟", "30" to "30分钟"),
                    selectedKey = if (isLocal) "0" else config.idleLockMin.toString(),
                    onSelect = { mins ->
                        val minutes = mins.toIntOrNull() ?: 0
                        if (isLocal) {
                            if (minutes > 0) showToast("开启密码锁定后可用")
                            return@PillToggleGroup
                        }
                        opScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.saveConfig { it.copy(idleLockMin = minutes) } }
                            }
                            res.onSuccess { onConfigUpdated(it) }
                                .onFailure { showToast(it.message ?: "保存失败") }
                        }
                    },
                )

                Spacer(Modifier.height(4.dp))
                val visTransform = if (showPasswords) VisualTransformation.None else PasswordVisualTransformation()
                val toggleVisibilityIcon: @Composable () -> Unit = {
                    IconButton(onClick = { showPasswords = !showPasswords }, enabled = !passwordBusy) {
                        Icon(
                            imageVector = if (showPasswords) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = null,
                            tint = colors.textMuted,
                        )
                    }
                }

                if (!isLocal) {
                    OutlinedTextField(
                        value = currentPassword,
                        onValueChange = { currentPassword = it },
                        enabled = !passwordBusy,
                        placeholder = { Text("当前密码") },
                        singleLine = true,
                        visualTransformation = visTransform,
                        trailingIcon = toggleVisibilityIcon,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    enabled = !passwordBusy,
                    placeholder = { Text(if (isLocal) "设置主密码" else "新密码") },
                    singleLine = true,
                    visualTransformation = visTransform,
                    trailingIcon = if (isLocal) toggleVisibilityIcon else null,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        enabled = !passwordBusy,
                        onClick = {
                            if (!isLocal && currentPassword.isEmpty()) {
                                showToast("请输入当前密码")
                                return@Button
                            }
                            if (newPassword.length < 4) {
                                showToast("密码至少 4 位")
                                return@Button
                            }
                            opScope.launch {
                                passwordBusy = true
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.setOrChangePassword(
                                            currentPassword = if (isLocal) "" else currentPassword,
                                            newPassword = newPassword,
                                        )
                                    }
                                }
                                passwordBusy = false
                                res.onSuccess { updatedStatus ->
                                    currentPassword = ""
                                    newPassword = ""
                                    onVaultStatusUpdated(updatedStatus)
                                    showToast(if (isLocal) "已开启密码锁定" else "密码已更新")
                                }.onFailure { err ->
                                    DiagLogger.recordError("VAULT-PASSWORD-UPDATE", "密码更新失败", err)
                                    val msg = if (err is VaultAuthException) "当前密码不正确" else (err.message ?: "修改失败")
                                    showToast(msg)
                                }
                            }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isLocal) "开启密码锁定" else "修改密码")
                    }
                    if (!isLocal) {
                        OutlinedButton(
                            enabled = !passwordBusy,
                            onClick = onVaultLocked,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("立即锁定", color = colors.textPrimary)
                        }
                    }
                }
                if (!isLocal) {
                    OutlinedButton(
                        enabled = !passwordBusy,
                        onClick = {
                            if (currentPassword.isEmpty()) {
                                showToast("请输入当前密码")
                                return@OutlinedButton
                            }
                            showRemovePasswordConfirm = true
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("关闭密码锁定", color = colors.danger)
                    }
                }
            }

            // OCR
            SettingsSection("文字识别") {
                RelayModeSelectorCard(
                    mode = ocrMode,
                    statusText = ocrStatusText,
                    pingOk = ocrPingOk,
                    busy = ocrBusy,
                    allowOffline = true,
                    isCnUnlocked = ocrMode == "builtin_cn" || normalizeOcrMode(config.ocr.mode) == "builtin_cn",
                    onSelectOfflineTab = {
                        if (ocrMode != RelayGateManager.MODE_OFFLINE) {
                            ocrMode = RelayGateManager.MODE_OFFLINE
                            ocrPingOk = null
                            ocrStatusText = "本地离线"
                            val preservedPort = ocrPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: config.ocr.port
                            val preservedHost = ocrHost.trim().ifEmpty { config.ocr.host }
                            opScope.launch {
                                val saveRes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveOcrConfig(
                                            host = preservedHost,
                                            port = preservedPort,
                                            autoIndex = ocrAutoIndex,
                                            mode = RelayGateManager.MODE_OFFLINE,
                                        )
                                        vault.getConfig()
                                    }
                                }
                                saveRes.onSuccess { updated ->
                                    onConfigUpdated(updated)
                                    val res = withContext(Dispatchers.IO) { OcrClient.ping(updated.ocr) }
                                    ocrPingOk = res.ok
                                    ocrStatusText = if (res.ok) res.statusText.ifBlank { "已就绪" } else "本地离线"
                                }.onFailure { err ->
                                    showToast(err.message ?: "切换失败")
                                }
                            }
                        }
                    },
                    onSelectBuiltinTab = {
                        val savedMode = normalizeOcrMode(config.ocr.mode)
                        if (ocrMode == "custom" || ocrMode == RelayGateManager.MODE_OFFLINE) {
                            if (savedMode == "custom" || savedMode == RelayGateManager.MODE_OFFLINE) {
                                ocrMode = "builtin"
                                ocrPingOk = null
                                ocrStatusText = "官方中继"
                                val preservedPort = ocrPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: config.ocr.port
                                val preservedHost = ocrHost.trim().ifEmpty { config.ocr.host }
                                opScope.launch {
                                    val saveRes = withContext(Dispatchers.IO) {
                                        runCatching {
                                            vault.saveOcrConfig(
                                                host = preservedHost,
                                                port = preservedPort,
                                                autoIndex = ocrAutoIndex,
                                                mode = "builtin",
                                            )
                                            vault.getConfig()
                                        }
                                    }
                                    saveRes.onSuccess { updated ->
                                        onConfigUpdated(updated)
                                    }.onFailure { err ->
                                        showToast(err.message ?: "切换失败")
                                    }
                                }
                            } else {
                                ocrMode = savedMode
                                ocrPingOk = null
                                ocrStatusText = RelayGateManager.statusLabel(ocrMode)
                            }
                        } else {
                            ocrMode = savedMode
                            ocrStatusText = RelayGateManager.statusLabel(ocrMode)
                        }
                    },
                    onSelectCustomTab = {
                        ocrMode = "custom"
                        val parsedExisting = if (ocrHost.trim().isNotBlank()) validateOcrInputs().getOrNull() else null
                        if (parsedExisting != null) {
                            ocrHost = parsedExisting.host
                            ocrPort = parsedExisting.port.toString()
                            ocrBusy = true
                            ocrPingOk = null
                            ocrStatusText = "测试中..."
                            opScope.launch {
                                val saveRes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveOcrConfig(
                                            host = parsedExisting.host,
                                            port = parsedExisting.port,
                                            autoIndex = ocrAutoIndex,
                                            mode = "custom",
                                        )
                                        vault.getConfig()
                                    }
                                }
                                saveRes.onSuccess { updated ->
                                    onConfigUpdated(updated)
                                    val res = withContext(Dispatchers.IO) { OcrClient.ping(updated.ocr) }
                                    ocrPingOk = res.ok
                                    ocrStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "自定义中继" }
                                }.onFailure {
                                    ocrPingOk = null
                                    ocrStatusText = "自定义中继"
                                }
                                ocrBusy = false
                            }
                        } else {
                            ocrPingOk = null
                            ocrStatusText = "未配置自定义中继"
                        }
                    },
                    onToggleCnMode = { verifiedPass ->
                        val targetMode = if (verifiedPass == null) "builtin" else "builtin_cn"
                        val preservedPort = ocrPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: config.ocr.port
                        val preservedHost = ocrHost.trim().ifEmpty { config.ocr.host }
                        opScope.launch {
                            ocrBusy = true
                            ocrPingOk = null
                            val saveRes = withContext(Dispatchers.IO) {
                                runCatching {
                                    vault.saveOcrConfig(
                                        host = preservedHost,
                                        port = preservedPort,
                                        autoIndex = ocrAutoIndex,
                                        mode = targetMode,
                                    )
                                    vault.getConfig()
                                }
                            }
                            saveRes.onSuccess { updated ->
                                onConfigUpdated(updated)
                                ocrMode = targetMode
                                if (targetMode == "builtin_cn") {
                                    ocrStatusText = "真·官方中继"
                                    showToast("已切换为真·官方中继")
                                    val res = withContext(Dispatchers.IO) { OcrClient.ping(updated.ocr) }
                                    ocrPingOk = res.ok
                                    ocrStatusText = if (res.ok) "真·官方中继 · 已连通 ${res.latencyMs}ms" else "真·官方中继"
                                } else {
                                    ocrStatusText = "官方中继"
                                    showToast("已切换为官方中继")
                                }
                            }.onFailure { err ->
                                showToast(err.message ?: "切换失败")
                            }
                            ocrBusy = false
                        }
                    },
                    onInvalidPasscode = { showToast("口令错误") },
                    onTestClick = {
                        opScope.launch {
                            ocrBusy = true
                            ocrPingOk = null
                            ocrStatusText = "测试中..."
                            val parsedCustom = if (ocrMode == "custom") {
                                val parsed = validateOcrInputs().getOrElse { err ->
                                    ocrBusy = false
                                    ocrPingOk = false
                                    ocrStatusText = err.message ?: "地址无效"
                                    showToast(ocrStatusText)
                                    return@launch
                                }
                                ocrHost = parsed.host
                                ocrPort = parsed.port.toString()
                                parsed
                            } else {
                                null
                            }
                            val targetConfig = if (parsedCustom != null) {
                                OcrConfig(host = parsedCustom.host, port = parsedCustom.port, autoIndex = ocrAutoIndex, mode = "custom")
                            } else {
                                OcrConfig(host = config.ocr.host, port = config.ocr.port, autoIndex = ocrAutoIndex, mode = ocrMode)
                            }
                            val res = withContext(Dispatchers.IO) { OcrClient.ping(targetConfig) }
                            if (res.ok && parsedCustom != null) {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveOcrConfig(
                                            host = parsedCustom.host,
                                            port = parsedCustom.port,
                                            autoIndex = ocrAutoIndex,
                                            mode = "custom",
                                        )
                                        vault.getConfig()
                                    }
                                }.onSuccess { onConfigUpdated(it) }
                            }
                            ocrBusy = false
                            ocrPingOk = res.ok
                            ocrStatusText = if (res.ok) {
                                when (ocrMode) {
                                    RelayGateManager.MODE_OFFLINE -> res.statusText.ifBlank { "已就绪" }
                                    "builtin_cn" -> "真·官方中继 · 已连通 ${res.latencyMs}ms"
                                    else -> "已连通 ${res.latencyMs}ms"
                                }
                            } else {
                                res.error.ifBlank { "连接失败" }
                            }
                        }
                    },
                    customHost = ocrHost,
                    onCustomHostChange = { ocrHost = it },
                    customPort = ocrPort,
                    onCustomPortChange = { ocrPort = it },
                    customPortPlaceholder = DEFAULT_OCR_PORT.toString(),
                    onSaveCustomClick = {
                        opScope.launch {
                            val parsed = validateOcrInputs().getOrElse { err ->
                                val msg = err.message ?: "服务地址无效"
                                ocrPingOk = false
                                ocrStatusText = msg
                                showToast(msg)
                                return@launch
                            }
                            ocrHost = parsed.host
                            ocrPort = parsed.port.toString()
                            ocrBusy = true
                            ocrPingOk = null
                            val saveRes = withContext(Dispatchers.IO) {
                                runCatching {
                                    vault.saveOcrConfig(
                                        host = parsed.host,
                                        port = parsed.port,
                                        autoIndex = ocrAutoIndex,
                                        mode = "custom",
                                    )
                                    vault.getConfig()
                                }
                            }
                            val updated = saveRes.getOrElse { err ->
                                ocrBusy = false
                                val msg = err.message ?: "服务地址无效"
                                ocrPingOk = false
                                ocrStatusText = msg
                                showToast(msg)
                                return@launch
                            }
                            onConfigUpdated(updated)
                            val res = withContext(Dispatchers.IO) { OcrClient.ping(updated.ocr) }
                            ocrBusy = false
                            ocrPingOk = res.ok
                            ocrStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "已保存" }
                            showToast("已保存识别服务")
                        }
                    },
                    middleContent = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("自动索引识图文字", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                            Switch(
                                checked = ocrAutoIndex,
                                enabled = !ocrBusy,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.onAccent,
                                    checkedTrackColor = colors.accent,
                                ),
                                onCheckedChange = { checked ->
                                    ocrAutoIndex = checked
                                    val parsedCustom = if (ocrMode == "custom" && ocrHost.trim().isNotBlank()) {
                                        validateOcrInputs().getOrNull()
                                    } else {
                                        null
                                    }
                                    if (parsedCustom != null) {
                                        ocrHost = parsedCustom.host
                                        ocrPort = parsedCustom.port.toString()
                                    }
                                    val portSnapshot = ocrPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }
                                    val modeSnapshot = ocrMode
                                    opScope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                if (parsedCustom != null) {
                                                    vault.saveOcrConfig(
                                                        host = parsedCustom.host,
                                                        port = parsedCustom.port,
                                                        autoIndex = checked,
                                                        mode = "custom",
                                                    )
                                                    vault.getConfig()
                                                } else {
                                                    vault.saveConfig { cur ->
                                                        val nextMode = when {
                                                            modeSnapshot == RelayGateManager.MODE_OFFLINE -> RelayGateManager.MODE_OFFLINE
                                                            modeSnapshot == "builtin_cn" -> "builtin_cn"
                                                            modeSnapshot == "builtin" -> "builtin"
                                                            modeSnapshot == "custom" && cur.ocr.host.isNotBlank() -> "custom"
                                                            else -> cur.ocr.mode
                                                        }
                                                        cur.copy(
                                                            ocr = cur.ocr.copy(
                                                                autoIndex = checked,
                                                                port = portSnapshot ?: cur.ocr.port,
                                                                mode = nextMode,
                                                            ),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        res.onSuccess { onConfigUpdated(it) }
                                            .onFailure {
                                                ocrAutoIndex = !checked
                                                showToast(it.message ?: "保存失败")
                                            }
                                    }
                                },
                            )
                        }
                    },
                    customExtraContent = {
                        OcrDeployGuideCard(
                            onCopy = {
                                clipboard.setText(AnnotatedString(OcrClient.OCR_DEPLOY_CMD))
                                showToast("已复制命令")
                            },
                        )
                    },
                )
            }

            // Voice & Translation
            SettingsSection("语音与翻译") {
                RelayModeSelectorCard(
                    mode = voiceMode,
                    statusText = voiceStatusText,
                    pingOk = voicePingOk,
                    busy = voiceBusy,
                    allowOffline = true,
                    isCnUnlocked = voiceMode == "builtin_cn" || normalizeVoiceMode(config.voice.mode) == "builtin_cn",
                    trailingStatusAction = if (voiceMode == RelayGateManager.MODE_OFFLINE && !voiceModelsCached) {
                        {
                            OutlinedButton(
                                enabled = !voiceBusy,
                                onClick = {
                                    opScope.launch {
                                        voiceBusy = true
                                        val ok = withContext(Dispatchers.IO) {
                                            OfflineAiEngine.preloadTranslationModels()
                                        }
                                        val cached = withContext(Dispatchers.IO) {
                                            OfflineAiEngine.areTranslationModelsCached()
                                        }
                                        voiceModelsCached = cached
                                        voiceBusy = false
                                        if (ok && cached) {
                                            voicePingOk = true
                                            voiceStatusText = "已就绪"
                                            showToast("已就绪")
                                        } else {
                                            showToast("预载失败")
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp),
                            ) {
                                Text(
                                    text = "预载离线包",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.accent,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    onSelectOfflineTab = {
                        if (voiceMode != RelayGateManager.MODE_OFFLINE) {
                            voiceMode = RelayGateManager.MODE_OFFLINE
                            voicePingOk = null
                            voiceStatusText = "本地离线"
                            val preservedPort = voicePort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: config.voice.port
                            val preservedHost = voiceHost.trim().ifEmpty { config.voice.host }
                            opScope.launch {
                                val saveRes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveVoiceConfig(
                                            host = preservedHost,
                                            port = preservedPort,
                                            mode = RelayGateManager.MODE_OFFLINE,
                                        )
                                        vault.getConfig()
                                    }
                                }
                                saveRes.onSuccess { updated ->
                                    onConfigUpdated(updated)
                                    voiceModelsCached = withContext(Dispatchers.IO) {
                                        OfflineAiEngine.areTranslationModelsCached()
                                    }
                                    val res = withContext(Dispatchers.IO) {
                                        VoiceClient.ping(updated.voice, context = context)
                                    }
                                    voicePingOk = res.ok
                                    voiceStatusText = if (res.ok) res.statusText.ifBlank { "已就绪" } else "本地离线"
                                }.onFailure { err ->
                                    showToast(err.message ?: "切换失败")
                                }
                            }
                        }
                    },
                    onSelectBuiltinTab = {
                        val savedMode = normalizeVoiceMode(config.voice.mode)
                        if (voiceMode == "custom" || voiceMode == RelayGateManager.MODE_OFFLINE) {
                            if (savedMode == "custom" || savedMode == RelayGateManager.MODE_OFFLINE) {
                                voiceMode = "builtin"
                                voicePingOk = null
                                voiceStatusText = "官方中继"
                                val preservedPort = voicePort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: config.voice.port
                                val preservedHost = voiceHost.trim().ifEmpty { config.voice.host }
                                opScope.launch {
                                    val saveRes = withContext(Dispatchers.IO) {
                                        runCatching {
                                            vault.saveVoiceConfig(
                                                host = preservedHost,
                                                port = preservedPort,
                                                mode = "builtin",
                                            )
                                            vault.getConfig()
                                        }
                                    }
                                    saveRes.onSuccess { updated ->
                                        onConfigUpdated(updated)
                                    }.onFailure { err ->
                                        showToast(err.message ?: "切换失败")
                                    }
                                }
                            } else {
                                voiceMode = savedMode
                                voicePingOk = null
                                voiceStatusText = RelayGateManager.statusLabel(voiceMode)
                            }
                        } else {
                            voiceMode = savedMode
                            voiceStatusText = RelayGateManager.statusLabel(voiceMode)
                        }
                    },
                    onSelectCustomTab = {
                        voiceMode = "custom"
                        val parsedExisting = if (voiceHost.trim().isNotBlank()) validateVoiceInputs().getOrNull() else null
                        if (parsedExisting != null) {
                            voiceHost = parsedExisting.host
                            voicePort = parsedExisting.port.toString()
                            voiceBusy = true
                            voicePingOk = null
                            voiceStatusText = "测试中..."
                            opScope.launch {
                                val saveRes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveVoiceConfig(
                                            host = parsedExisting.host,
                                            port = parsedExisting.port,
                                            mode = "custom",
                                        )
                                        vault.getConfig()
                                    }
                                }
                                saveRes.onSuccess { updated ->
                                    onConfigUpdated(updated)
                                    val res = withContext(Dispatchers.IO) { VoiceClient.ping(updated.voice) }
                                    voicePingOk = res.ok
                                    voiceStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "自定义中继" }
                                }.onFailure {
                                    voicePingOk = null
                                    voiceStatusText = "自定义中继"
                                }
                                voiceBusy = false
                            }
                        } else {
                            voicePingOk = null
                            voiceStatusText = "未配置自定义中继"
                        }
                    },
                    onToggleCnMode = { verifiedPass ->
                        val targetMode = if (verifiedPass == null) "builtin" else "builtin_cn"
                        val preservedPort = voicePort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: config.voice.port
                        val preservedHost = voiceHost.trim().ifEmpty { config.voice.host }
                        opScope.launch {
                            voiceBusy = true
                            voicePingOk = null
                            val saveRes = withContext(Dispatchers.IO) {
                                runCatching {
                                    vault.saveVoiceConfig(
                                        host = preservedHost,
                                        port = preservedPort,
                                        mode = targetMode,
                                    )
                                    vault.getConfig()
                                }
                            }
                            saveRes.onSuccess { updated ->
                                onConfigUpdated(updated)
                                voiceMode = targetMode
                                if (targetMode == "builtin_cn") {
                                    voiceStatusText = "真·官方中继"
                                    showToast("已切换为真·官方中继")
                                    val res = withContext(Dispatchers.IO) { VoiceClient.ping(updated.voice) }
                                    voicePingOk = res.ok
                                    voiceStatusText = if (res.ok) "真·官方中继 · 已连通 ${res.latencyMs}ms" else "真·官方中继"
                                } else {
                                    voiceStatusText = "官方中继"
                                    showToast("已切换为官方中继")
                                }
                            }.onFailure { err ->
                                showToast(err.message ?: "切换失败")
                            }
                            voiceBusy = false
                        }
                    },
                    onInvalidPasscode = { showToast("口令错误") },
                    onTestClick = {
                        opScope.launch {
                            voiceBusy = true
                            voicePingOk = null
                            voiceStatusText = "测试中..."
                            val parsedCustom = if (voiceMode == "custom") {
                                val parsed = validateVoiceInputs().getOrElse { err ->
                                    voiceBusy = false
                                    voicePingOk = false
                                    voiceStatusText = err.message ?: "地址无效"
                                    showToast(voiceStatusText)
                                    return@launch
                                }
                                voiceHost = parsed.host
                                voicePort = parsed.port.toString()
                                parsed
                            } else {
                                null
                            }
                            val targetCfg = if (parsedCustom != null) {
                                VoiceConfig(host = parsedCustom.host, port = parsedCustom.port, mode = "custom")
                            } else {
                                VoiceConfig(host = config.voice.host, port = config.voice.port, mode = voiceMode)
                            }
                            if (voiceMode == RelayGateManager.MODE_OFFLINE) {
                                voiceModelsCached = withContext(Dispatchers.IO) {
                                    OfflineAiEngine.areTranslationModelsCached()
                                }
                            }
                            val res = withContext(Dispatchers.IO) { VoiceClient.ping(targetCfg, context = context) }
                            if (res.ok && parsedCustom != null) {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveVoiceConfig(
                                            host = parsedCustom.host,
                                            port = parsedCustom.port,
                                            mode = "custom",
                                        )
                                        vault.getConfig()
                                    }
                                }.onSuccess { onConfigUpdated(it) }
                            }
                            voiceBusy = false
                            voicePingOk = res.ok
                            voiceStatusText = if (res.ok) {
                                when (voiceMode) {
                                    RelayGateManager.MODE_OFFLINE -> res.statusText.ifBlank { "已就绪" }
                                    "builtin_cn" -> "真·官方中继 · 已连通 ${res.latencyMs}ms"
                                    else -> "已连通 ${res.latencyMs}ms"
                                }
                            } else {
                                res.error.ifBlank { "连接失败" }
                            }
                        }
                    },
                    customHost = voiceHost,
                    onCustomHostChange = { voiceHost = it },
                    customPort = voicePort,
                    onCustomPortChange = { voicePort = it },
                    customPortPlaceholder = DEFAULT_VOICE_PORT.toString(),
                    onSaveCustomClick = {
                        opScope.launch {
                            val parsed = validateVoiceInputs().getOrElse { err ->
                                val msg = err.message ?: "服务地址无效"
                                voicePingOk = false
                                voiceStatusText = msg
                                showToast(msg)
                                return@launch
                            }
                            voiceHost = parsed.host
                            voicePort = parsed.port.toString()
                            voiceBusy = true
                            voicePingOk = null
                            val saveRes = withContext(Dispatchers.IO) {
                                runCatching {
                                    vault.saveVoiceConfig(
                                        host = parsed.host,
                                        port = parsed.port,
                                        mode = "custom",
                                    )
                                    vault.getConfig()
                                }
                            }
                            val updated = saveRes.getOrElse { err ->
                                voiceBusy = false
                                val msg = err.message ?: "服务地址无效"
                                voicePingOk = false
                                voiceStatusText = msg
                                showToast(msg)
                                return@launch
                            }
                            onConfigUpdated(updated)
                            val res = withContext(Dispatchers.IO) { VoiceClient.ping(updated.voice) }
                            voiceBusy = false
                            voicePingOk = res.ok
                            voiceStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "已保存" }
                            showToast("已保存")
                        }
                    },
                    customExtraContent = {
                        VoiceDeployGuideCard(
                            onCopy = {
                                clipboard.setText(AnnotatedString(VoiceClient.VOICE_DEPLOY_CMD))
                                showToast("已复制命令")
                            },
                        )
                    },
                )
            }

            // Sync Relay
            SettingsSection("同步中继") {
                RelayModeSelectorCard(
                    mode = relayModeKey(relayMode),
                    statusText = relayStatusText,
                    pingOk = relayPingOk,
                    busy = relayBusy,
                    isCnUnlocked = relayStatus.mode == RelayMode.BUILTIN_CN,
                    onSelectBuiltinTab = {
                        if (relayStatus.mode == RelayMode.CUSTOM) {
                            relayMode = RelayMode.BUILTIN
                            opScope.launch {
                                relayBusy = true
                                relayPingOk = null
                                syncEngine.useDefaultRelay(deviceLabel)
                                relayStatus = syncEngine.getRelayStatus()
                                relayMode = relayStatus.mode
                                relayBusy = false
                                relayPingOk = null
                                relayStatusText = "官方中继"
                                showToast("已切换为官方中继")
                            }
                        } else {
                            val wasCustomTab = relayMode == RelayMode.CUSTOM
                            relayMode = relayStatus.mode
                            if (wasCustomTab && relayMode == RelayMode.BUILTIN) {
                                relayPingOk = null
                            }
                            relayStatusText = if (relayStatus.mode == RelayMode.BUILTIN_CN) "真·官方中继" else "官方中继"
                        }
                    },
                    onSelectCustomTab = {
                        relayMode = RelayMode.CUSTOM
                        relayPingOk = null
                        relayStatusText = if (relayStatus.customUriSet) "自定义中继" else "未配置自定义中继"
                    },
                    onToggleCnMode = { verifiedPass ->
                        if (verifiedPass == null) {
                            opScope.launch {
                                relayBusy = true
                                relayPingOk = null
                                syncEngine.useDefaultRelay(deviceLabel)
                                relayStatus = syncEngine.getRelayStatus()
                                relayMode = relayStatus.mode
                                relayBusy = false
                                relayPingOk = null
                                relayStatusText = "官方中继"
                                showToast("已切换为官方中继")
                            }
                        } else {
                            opScope.launch {
                                relayBusy = true
                                val res = syncEngine.useCnBuiltinRelay(verifiedPass, deviceLabel)
                                relayStatus = syncEngine.getRelayStatus()
                                relayMode = relayStatus.mode
                                relayBusy = false
                                if (res.ok || relayStatus.mode == RelayMode.BUILTIN_CN) {
                                    relayPingOk = res.ok
                                    relayStatusText = if (res.ok) "真·官方中继 · 已连通 ${res.latencyMs}ms" else "真·官方中继"
                                    showToast("已切换为真·官方中继")
                                } else {
                                    showToast(res.error.ifBlank { "口令错误" })
                                }
                            }
                        }
                    },
                    onInvalidPasscode = { showToast("口令错误") },
                    onTestClick = {
                        opScope.launch {
                            relayBusy = true
                            relayPingOk = null
                            relayStatusText = "测试中..."
                            val res = when {
                                relayMode == RelayMode.CUSTOM && customRelayUri.isNotBlank() -> {
                                    syncEngine.pingRelayDraft(customRelayUri)
                                }
                                relayMode == RelayMode.CUSTOM && (relayStatus.mode != RelayMode.CUSTOM || !relayStatus.customUriSet) -> {
                                    RelayPingResult(ok = false, error = "请先保存自定义中继")
                                }
                                else -> syncEngine.ping()
                            }
                            relayBusy = false
                            relayPingOk = res.ok
                            relayStatusText = if (res.ok) {
                                val base = "已连通 ${res.latencyMs}ms"
                                if (relayMode == RelayMode.BUILTIN_CN) "真·官方中继 · $base" else base
                            } else {
                                res.error.ifBlank { "连接失败" }
                            }
                        }
                    },
                    customHost = customRelayUri,
                    onCustomHostChange = { customRelayUri = it },
                    customHostPlaceholder = if (relayStatus.customUriSet) {
                        "已保存自定义中继，粘贴新链接可替换"
                    } else {
                        "粘贴中继链接"
                    },
                    saveButtonLabel = "保存中继",
                    onSaveCustomClick = {
                        opScope.launch {
                            relayBusy = true
                            relayPingOk = null
                            val res = syncEngine.configureCustomRelay(customRelayUri, deviceLabel)
                            relayStatus = syncEngine.getRelayStatus()
                            relayBusy = false
                            relayPingOk = res.ok
                            relayStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "配置失败" }
                            if (res.ok) {
                                customRelayUri = ""
                                showToast("已保存自定义中继")
                            } else {
                                showToast(relayStatusText)
                            }
                        }
                    },
                    middleContent = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = deviceLabel,
                                onValueChange = { deviceLabel = it.take(64) },
                                enabled = !relayBusy,
                                label = { Text("本机名称") },
                                singleLine = true,
                                shape = RoundedCornerShape(RunNoteRadii.sm),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                enabled = !relayBusy && deviceLabel.isNotBlank(),
                                onClick = {
                                    opScope.launch {
                                        relayBusy = true
                                        syncEngine.setDeviceLabel(deviceLabel)
                                        relayStatus = syncEngine.getRelayStatus()
                                        relayBusy = false
                                        showToast("已保存")
                                    }
                                },
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                            ) {
                                Text("保存", color = colors.textPrimary)
                            }
                        }
                    },
                    customExtraContent = {
                        RelayDeployGuideCard(
                            onCopy = {
                                clipboard.setText(AnnotatedString(RelayConfig.RELAY_DEPLOY_CMD))
                                showToast("已复制命令")
                            },
                        )
                    },
                )
            }

            // Local Snapshots
            SettingsLocalSnapshotsSection(
                snapshots = localSnapshots,
                busy = isAnyBackupOrPasswordBusy,
                onCreateSnapshot = {
                    opScope.launch {
                        backupBusy = true
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                vault.createLocalSnapshot()
                                vault.listLocalSnapshots()
                            }
                        }
                        backupBusy = false
                        res.onSuccess { updatedList ->
                            localSnapshots = updatedList
                            showToast("已创建快照")
                        }.onFailure { err ->
                            showToast(err.message ?: "创建失败")
                        }
                    }
                },
                onRestoreSnapshot = { snap ->
                    pendingRestoreSnapshot = snap
                },
                onDeleteSnapshot = { snap ->
                    opScope.launch {
                        backupBusy = true
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                vault.deleteLocalSnapshot(snap.id)
                                vault.listLocalSnapshots()
                            }
                        }
                        backupBusy = false
                        res.onSuccess { updatedList ->
                            localSnapshots = updatedList
                            showToast("已删除")
                        }.onFailure { err ->
                            showToast(err.message ?: "删除失败")
                        }
                    }
                },
            )

            // Backup, Cache & Diagnostics
            SettingsBackupAndDiagSection(
                busy = isAnyBackupOrPasswordBusy,
                versionName = BuildConfig.VERSION_NAME,
                onExportBackup = {
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    exportLauncher.launch("RunNote_Backup_$ts.rnbak")
                },
                onRestoreBackup = { restoreLauncher.launch(arrayOf("*/*")) },
                onPruneCache = {
                    opScope.launch {
                        backupBusy = true
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.pruneOrphanAssets() }
                        }
                        backupBusy = false
                        res.onSuccess { removed ->
                            showToast(if (removed > 0) "已清理 $removed 个无用附件" else "暂无无用附件")
                        }.onFailure { err ->
                            DiagLogger.recordError("VAULT-PRUNE-FAIL", "清理缓存失败", err)
                            showToast(err.message ?: "清理失败")
                        }
                    }
                },
                onShowToast = { showToast(it) },
            )

            Spacer(Modifier.height(16.dp))
        }
    }

    if (showRemovePasswordConfirm) {
        AlertDialog(
            onDismissRequest = { showRemovePasswordConfirm = false },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("关闭密码锁定", color = colors.textPrimary)
            },
            text = { Text("关闭后将取消密码与自动锁定。", color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemovePasswordConfirm = false
                        opScope.launch {
                            passwordBusy = true
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val updatedStatus = vault.removePassword(currentPassword)
                                    val updatedConfig = vault.getConfig()
                                    updatedStatus to updatedConfig
                                }
                            }
                            passwordBusy = false
                            res.onSuccess { (updatedStatus, updatedConfig) ->
                                currentPassword = ""
                                newPassword = ""
                                onVaultStatusUpdated(updatedStatus)
                                onConfigUpdated(updatedConfig)
                                showToast("已关闭密码锁定")
                            }.onFailure { err ->
                                val msg = if (err is VaultAuthException) "当前密码不正确" else (err.message ?: "关闭失败")
                                showToast(msg)
                            }
                        }
                    },
                ) {
                    Text("关闭", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemovePasswordConfirm = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }

    pendingRestoreSnapshot?.let { snap ->
        AlertDialog(
            onDismissRequest = { pendingRestoreSnapshot = null },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("恢复快照", color = colors.textPrimary)
            },
            text = { Text("确定恢复至所选时间点？", color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRestoreSnapshot = null
                        opScope.launch {
                            backupBusy = true
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.restoreLocalSnapshot(snap.id) }
                            }
                            backupBusy = false
                            res.onSuccess { restored ->
                                onBackupRestored(restored)
                            }.onFailure { err ->
                                DiagLogger.recordError("VAULT-SNAP-RESTORE", "恢复本地快照失败", err)
                                showToast(err.message ?: "恢复失败")
                            }
                        }
                    },
                ) {
                    Text("恢复", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreSnapshot = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}
