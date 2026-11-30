package com.yellowdking.runnote.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.data.AppConfig
import com.yellowdking.runnote.data.DEFAULT_OCR_PORT
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.RestoreResult
import com.yellowdking.runnote.data.VaultAuthException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VaultStatus
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.RelayMode
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.sync.RelayDeployGuideCard
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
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
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current

    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }

    var ocrMode by remember(config.ocr.mode) {
        mutableStateOf(if (config.ocr.mode == "custom") "custom" else "builtin")
    }
    var ocrHost by remember(config.ocr.host) { mutableStateOf(config.ocr.host) }
    var ocrPort by remember(config.ocr.port) { mutableStateOf(config.ocr.port.toString()) }
    var ocrStatusText by remember(config.ocr.mode) {
        mutableStateOf(if (config.ocr.mode == "custom") "自定义中继" else "官方默认中继")
    }

    var relayMode by remember { mutableStateOf(RelayMode.BUILTIN) }
    var customRelayUri by remember { mutableStateOf("") }
    var deviceLabel by remember { mutableStateOf(RelayConfig.DEFAULT_DEVICE_LABEL) }
    var relayStatusText by remember { mutableStateOf("官方默认中继") }

    LaunchedEffect(Unit) {
        val st = syncEngine.getRelayStatus()
        relayMode = st.mode
        deviceLabel = st.deviceLabel
        relayStatusText = if (st.mode == RelayMode.CUSTOM) "自定义中继" else "官方默认中继"
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        vault.exportBackup(out)
                    } ?: error("无法写入文件")
                }
            }
            res.onSuccess { count ->
                snackbarHostState.showSnackbar("已导出 $count 个文件")
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "导出失败")
            }
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        vault.restoreBackup(input)
                    } ?: error("无法读取备份")
                }
            }
            res.onSuccess { restored ->
                snackbarHostState.showSnackbar("备份已恢复")
                onBackupRestored(restored)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "恢复失败")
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
                    IconButton(onClick = onBack) {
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Appearance
            SettingsSection("外观") {
                Text("主题", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                PillToggleGroup(
                    options = listOf("light" to "浅色", "dark" to "深色", "system" to "跟随系统"),
                    selectedKey = config.theme,
                    onSelect = { nextTheme ->
                        scope.launch {
                            val updated = withContext(Dispatchers.IO) {
                                vault.saveConfig { it.copy(theme = nextTheme) }
                            }
                            onConfigUpdated(updated)
                        }
                    },
                )
            }

            // Lock & Password
            SettingsSection("锁定与密码") {
                val isLocal = vaultStatus.authMode != "password"
                Text("自动锁定", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                PillToggleGroup(
                    options = listOf("0" to "从不", "5" to "5分钟", "15" to "15分钟", "30" to "30分钟"),
                    selectedKey = config.idleLockMin.toString(),
                    onSelect = { mins ->
                        val minutes = mins.toIntOrNull() ?: 0
                        scope.launch {
                            val updated = withContext(Dispatchers.IO) {
                                vault.saveConfig { it.copy(idleLockMin = minutes) }
                            }
                            onConfigUpdated(updated)
                            if (isLocal && minutes > 0) {
                                snackbarHostState.showSnackbar("设置密码后生效")
                            }
                        }
                    },
                )

                Spacer(Modifier.height(4.dp))
                if (!isLocal) {
                    OutlinedTextField(
                        value = currentPassword,
                        onValueChange = { currentPassword = it },
                        placeholder = { Text("当前密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = { newPassword = it },
                    placeholder = { Text(if (isLocal) "设置主密码（至少 4 位）" else "新密码（至少 4 位）") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            if (!isLocal && currentPassword.isEmpty()) {
                                scope.launch { snackbarHostState.showSnackbar("请输入当前密码") }
                                return@Button
                            }
                            if (newPassword.length < 4) {
                                scope.launch { snackbarHostState.showSnackbar("密码至少 4 位") }
                                return@Button
                            }
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.setOrChangePassword(
                                            currentPassword = if (isLocal) "" else currentPassword,
                                            newPassword = newPassword,
                                        )
                                    }
                                }
                                res.onSuccess { updatedStatus ->
                                    currentPassword = ""
                                    newPassword = ""
                                    onVaultStatusUpdated(updatedStatus)
                                    snackbarHostState.showSnackbar(if (isLocal) "已开启密码锁定" else "密码已更新")
                                }.onFailure { err ->
                                    val msg = if (err is VaultAuthException) "当前密码不正确" else (err.message ?: "修改失败")
                                    snackbarHostState.showSnackbar(msg)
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
                        onClick = {
                            if (currentPassword.isEmpty()) {
                                scope.launch { snackbarHostState.showSnackbar("请输入当前密码") }
                                return@OutlinedButton
                            }
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val updatedStatus = vault.removePassword(currentPassword)
                                        val updatedConfig = vault.getConfig()
                                        updatedStatus to updatedConfig
                                    }
                                }
                                res.onSuccess { (updatedStatus, updatedConfig) ->
                                    currentPassword = ""
                                    newPassword = ""
                                    onVaultStatusUpdated(updatedStatus)
                                    onConfigUpdated(updatedConfig)
                                    snackbarHostState.showSnackbar("已关闭密码锁定")
                                }.onFailure { err ->
                                    val msg = if (err is VaultAuthException) "当前密码不正确" else (err.message ?: "关闭失败")
                                    snackbarHostState.showSnackbar(msg)
                                }
                            }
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
                PillToggleGroup(
                    options = listOf("builtin" to "官方默认", "custom" to "自定义中继"),
                    selectedKey = ocrMode,
                    onSelect = { nextMode ->
                        ocrMode = nextMode
                        if (nextMode == "builtin") {
                            ocrStatusText = "测试中..."
                            scope.launch {
                                val portInt = ocrPort.toIntOrNull() ?: DEFAULT_OCR_PORT
                                withContext(Dispatchers.IO) {
                                    vault.saveOcrConfig(
                                        host = ocrHost.trim(),
                                        port = portInt,
                                        autoIndex = config.ocr.autoIndex,
                                        mode = "builtin",
                                    )
                                }
                                val updated = withContext(Dispatchers.IO) { vault.getConfig() }
                                onConfigUpdated(updated)
                                val res = withContext(Dispatchers.IO) { OcrClient.ping(updated.ocr) }
                                ocrStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "官方默认中继" }
                            }
                        } else {
                            ocrStatusText = "自定义中继"
                        }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(ocrStatusText, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    TextButton(onClick = {
                        scope.launch {
                            ocrStatusText = "测试中..."
                            val portInt = ocrPort.toIntOrNull() ?: DEFAULT_OCR_PORT
                            val targetConfig = OcrConfig(
                                host = ocrHost.trim(),
                                port = portInt,
                                autoIndex = config.ocr.autoIndex,
                                mode = ocrMode,
                            )
                            val res = withContext(Dispatchers.IO) {
                                OcrClient.ping(targetConfig)
                            }
                            ocrStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "连接失败" }
                        }
                    }) {
                        Text("测试", color = colors.accent)
                    }
                }
                if (ocrMode == "custom") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = ocrHost,
                            onValueChange = { ocrHost = it },
                            placeholder = { Text("IP 或域名") },
                            singleLine = true,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.weight(2f),
                        )
                        OutlinedTextField(
                            value = ocrPort,
                            onValueChange = { ocrPort = it },
                            placeholder = { Text("18620") },
                            singleLine = true,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                val portInt = ocrPort.toIntOrNull() ?: DEFAULT_OCR_PORT
                                val saveRes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.saveOcrConfig(
                                            host = ocrHost.trim(),
                                            port = portInt,
                                            autoIndex = config.ocr.autoIndex,
                                            mode = "custom",
                                        )
                                        vault.getConfig()
                                    }
                                }
                                val updated = saveRes.getOrElse { err ->
                                    val msg = err.message ?: "服务地址无效"
                                    ocrStatusText = msg
                                    snackbarHostState.showSnackbar(msg)
                                    return@launch
                                }
                                onConfigUpdated(updated)
                                val res = withContext(Dispatchers.IO) { OcrClient.ping(updated.ocr) }
                                ocrStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "已保存" }
                                snackbarHostState.showSnackbar("已保存识别服务")
                            }
                        },
                        enabled = ocrHost.isNotBlank(),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("保存")
                    }
                    OcrDeployGuideCard(
                        onCopy = {
                            clipboard.setText(AnnotatedString(OcrClient.OCR_DEPLOY_CMD))
                            scope.launch { snackbarHostState.showSnackbar("已复制命令") }
                        },
                    )
                }
            }

            // Relay
            SettingsSection("同步中继") {
                PillToggleGroup(
                    options = listOf("builtin" to "官方默认", "custom" to "自定义中继"),
                    selectedKey = if (relayMode == RelayMode.CUSTOM) "custom" else "builtin",
                    onSelect = { key ->
                        val next = if (key == "custom") RelayMode.CUSTOM else RelayMode.BUILTIN
                        relayMode = next
                        if (next == RelayMode.BUILTIN) {
                            scope.launch {
                                val res = syncEngine.useDefaultRelay(deviceLabel)
                                relayStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else "官方默认中继"
                            }
                        }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(relayStatusText, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    TextButton(onClick = {
                        scope.launch {
                            relayStatusText = "测试中..."
                            val res = syncEngine.ping()
                            relayStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "连接失败" }
                        }
                    }) {
                        Text("测试", color = colors.accent)
                    }
                }
                if (relayMode == RelayMode.CUSTOM) {
                    OutlinedTextField(
                        value = deviceLabel,
                        onValueChange = { deviceLabel = it },
                        label = { Text("本机名称") },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = customRelayUri,
                        onValueChange = { customRelayUri = it },
                        placeholder = { Text("粘贴 synctool://relay?... 中继链接") },
                        singleLine = true,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val res = syncEngine.configureCustomRelay(customRelayUri, deviceLabel)
                                relayStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "配置失败" }
                            }
                        },
                        enabled = customRelayUri.isNotBlank(),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("保存中继")
                    }
                    RelayDeployGuideCard(
                        onCopy = {
                            clipboard.setText(AnnotatedString(RelayConfig.RELAY_DEPLOY_CMD))
                            scope.launch { snackbarHostState.showSnackbar("已复制命令") }
                        },
                    )
                }
            }

            // Backup
            SettingsSection("备份与恢复") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { exportLauncher.launch("runnote-backup.rnbak") },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("导出备份", color = colors.textPrimary)
                    }
                    OutlinedButton(
                        onClick = { restoreLauncher.launch(arrayOf("*/*")) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("恢复备份", color = colors.textPrimary)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun OcrDeployGuideCard(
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
                    text = "自建识别中继部署命令（Docker，放行 TCP 18620）",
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
                    text = OcrClient.OCR_DEPLOY_CMD,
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

@Composable
private fun SettingsSection(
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
