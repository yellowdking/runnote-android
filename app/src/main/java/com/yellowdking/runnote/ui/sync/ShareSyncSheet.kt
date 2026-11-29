package com.yellowdking.runnote.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.sync.InboxItem
import com.yellowdking.runnote.sync.PairOfferInfo
import com.yellowdking.runnote.sync.PairedDevice
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.RelayMode
import com.yellowdking.runnote.sync.RelayStatus
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.components.QrCodeImage
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSyncSheet(
    syncEngine: SyncEngine,
    noteToShare: NoteSummary?,
    onNotesChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var relayStatus by remember { mutableStateOf(RelayStatus()) }
    var selectedMode by remember { mutableStateOf(RelayMode.BUILTIN) }
    var deviceLabel by remember { mutableStateOf(RelayConfig.DEFAULT_DEVICE_LABEL) }
    var customUriInput by remember { mutableStateOf("") }
    var pingStatusText by remember { mutableStateOf("官方默认中继") }
    var pingOk by remember { mutableStateOf<Boolean?>(null) }

    var devices by remember { mutableStateOf<List<PairedDevice>>(emptyList()) }
    var inbox by remember { mutableStateOf<List<InboxItem>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    var activeTab by remember {
        mutableStateOf(if (noteToShare != null) "send" else "inbox")
    }

    var activeOffer by remember { mutableStateOf<PairOfferInfo?>(null) }
    var offerIsOneshot by remember { mutableStateOf(false) }
    var pairAcceptInput by remember { mutableStateOf("") }
    var oneshotRecvInput by remember { mutableStateOf("") }
    var scannerTarget by remember { mutableStateOf<String?>(null) }
    var pendingSasCode by remember { mutableStateOf<String?>(null) }
    var sasDeferred by remember { mutableStateOf<kotlinx.coroutines.CompletableDeferred<Boolean>?>(null) }

    suspend fun awaitSasConfirm(sas: String): Boolean {
        val deferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            sasDeferred = deferred
            pendingSasCode = sas
        }
        return try {
            deferred.await()
        } finally {
            withContext(Dispatchers.Main) {
                pendingSasCode = null
                sasDeferred = null
            }
        }
    }

    suspend fun refreshAll() {
        val st = syncEngine.getRelayStatus()
        relayStatus = st
        selectedMode = st.mode
        deviceLabel = st.deviceLabel
        pingStatusText = if (st.mode == RelayMode.CUSTOM) "自定义中继" else "官方默认中继"
        devices = syncEngine.listDevices()
        syncEngine.listInbox().onSuccess { inbox = it }
    }

    LaunchedEffect(Unit) {
        refreshAll()
    }

    fun runPing() {
        scope.launch {
            pingStatusText = "测试中..."
            val res = syncEngine.ping()
            pingOk = res.ok
            pingStatusText = if (res.ok) {
                "已连通 ${res.latencyMs}ms"
            } else {
                res.error.ifBlank { "连接失败" }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            sasDeferred?.complete(false)
            syncEngine.cancelPendingSas()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = if (noteToShare != null) "分享 · ${noteToShare.title.ifBlank { "未命名笔记" }}" else "多端同步",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // Relay toggle + status bar
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgInset,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PillToggleGroup(
                        options = listOf("builtin" to "官方默认", "custom" to "自定义中继"),
                        selectedKey = if (selectedMode == RelayMode.CUSTOM) "custom" else "builtin",
                        onSelect = { key ->
                            val next = if (key == "custom") RelayMode.CUSTOM else RelayMode.BUILTIN
                            selectedMode = next
                            if (next == RelayMode.BUILTIN && relayStatus.mode == RelayMode.CUSTOM) {
                                scope.launch {
                                    val res = syncEngine.useDefaultRelay(deviceLabel)
                                    pingOk = res.ok
                                    pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else "官方默认中继"
                                    statusMessage = "已切换为官方默认中继"
                                    refreshAll()
                                }
                            }
                        },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when (pingOk) {
                                            true -> colors.success
                                            false -> colors.danger
                                            null -> colors.accent
                                        }
                                    ),
                            )
                            Text(
                                text = pingStatusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                        TextButton(onClick = { runPing() }) {
                            Text("测试", color = colors.accent)
                        }
                    }

                    if (selectedMode == RelayMode.CUSTOM) {
                        OutlinedTextField(
                            value = deviceLabel,
                            onValueChange = { deviceLabel = it },
                            label = { Text("本机名称") },
                            singleLine = true,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = customUriInput,
                            onValueChange = { customUriInput = it },
                            placeholder = { Text("粘贴 synctool://relay?... 中继链接", color = colors.textMuted) },
                            singleLine = true,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val res = syncEngine.configureCustomRelay(customUriInput, deviceLabel)
                                    busy = false
                                    pingOk = res.ok
                                    pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "配置失败" }
                                    statusMessage = if (res.ok) "已保存自定义中继" else pingStatusText
                                    refreshAll()
                                }
                            },
                            enabled = !busy && customUriInput.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("保存中继")
                        }
                        RelayDeployGuideCard(
                            onCopy = {
                                clipboard.setText(AnnotatedString(RelayConfig.RELAY_DEPLOY_CMD))
                                statusMessage = "已复制命令"
                            },
                        )
                    }
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.accent,
                )
            }

            // Function tabs
            val tabs = buildList {
                if (noteToShare != null) add("send" to "发送")
                add("inbox" to if (inbox.isNotEmpty()) "收件箱 (${inbox.size})" else "收件箱")
                add("pair" to "设备与配对")
            }
            PillToggleGroup(
                options = tabs,
                selectedKey = activeTab,
                onSelect = { activeTab = it },
            )

            when (activeTab) {
                "send" -> if (noteToShare != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (devices.isNotEmpty()) {
                            Text("已配对设备", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                            devices.forEach { dev ->
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.card),
                                    color = colors.bgInset,
                                    border = BorderStroke(1.dp, colors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dev.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                            if (dev.platform.isNotBlank()) {
                                                Text(dev.platform, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    busy = true
                                                    val res = syncEngine.sendNote(dev.deviceId, noteToShare.id)
                                                    busy = false
                                                    statusMessage = res.fold(
                                                        onSuccess = { "已发送至 ${it.peerLabel}" },
                                                        onFailure = { it.message ?: "发送失败" },
                                                    )
                                                }
                                            },
                                            enabled = !busy,
                                            shape = RoundedCornerShape(RunNoteRadii.pill),
                                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                                        ) {
                                            Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("发送")
                                        }
                                    }
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    offerIsOneshot = true
                                    val res = syncEngine.sendOneshot(
                                        noteId = noteToShare.id,
                                        onOfferReady = { info ->
                                            withContext(Dispatchers.Main) { activeOffer = info }
                                        },
                                        onSasRequired = { sas -> awaitSasConfirm(sas) },
                                    )
                                    busy = false
                                    activeOffer = null
                                    statusMessage = res.fold(
                                        onSuccess = { "临时发送成功" },
                                        onFailure = { it.message ?: "发送失败" },
                                    )
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("临时分享（无需配对）", color = colors.textPrimary)
                        }
                    }
                }

                "inbox" -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("待接收", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                            Row {
                                IconButton(onClick = {
                                    scope.launch {
                                        syncEngine.listInbox().onSuccess { inbox = it }
                                    }
                                }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = colors.textSecondary)
                                }
                                if (inbox.isNotEmpty()) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            busy = true
                                            val res = syncEngine.pullAllInbox()
                                            busy = false
                                            res.onSuccess { list ->
                                                statusMessage = "已接收 ${list.size} 条笔记"
                                                onNotesChanged()
                                                refreshAll()
                                            }.onFailure {
                                                statusMessage = it.message ?: "接收失败"
                                            }
                                        }
                                    }) {
                                        Text("全部接收", color = colors.accent)
                                    }
                                }
                            }
                        }

                        if (inbox.isEmpty()) {
                            Text("暂无待接收笔记", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                        } else {
                            inbox.forEach { item ->
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.card),
                                    color = colors.bgInset,
                                    border = BorderStroke(1.dp, colors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.title, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("来自 ${item.senderLabel}", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                        }
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    busy = true
                                                    val res = syncEngine.pullInbox(item.itemId)
                                                    busy = false
                                                    res.onSuccess {
                                                        statusMessage = "已接收：${it.summary.title}"
                                                        onNotesChanged()
                                                        refreshAll()
                                                    }.onFailure {
                                                        statusMessage = it.message ?: "接收失败"
                                                    }
                                                }
                                            },
                                            enabled = !busy,
                                            shape = RoundedCornerShape(RunNoteRadii.pill),
                                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                                        ) {
                                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("接收")
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                        Text("临时接收", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        OutlinedTextField(
                            value = oneshotRecvInput,
                            onValueChange = { oneshotRecvInput = it },
                            placeholder = { Text("粘贴分享码或扫描二维码", color = colors.textMuted) },
                            singleLine = true,
                            trailingIcon = {
                                IconButton(onClick = { scannerTarget = "oneshot" }) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码", tint = colors.accent)
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val res = syncEngine.recvOneshot(
                                        rawPairInput = oneshotRecvInput,
                                        onSasRequired = { sas -> awaitSasConfirm(sas) },
                                    )
                                    busy = false
                                    res.onSuccess {
                                        oneshotRecvInput = ""
                                        statusMessage = "已接收：${it.summary.title}"
                                        onNotesChanged()
                                    }.onFailure {
                                        statusMessage = it.message ?: "接收失败"
                                    }
                                }
                            },
                            enabled = !busy && oneshotRecvInput.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("接收临时笔记")
                        }
                    }
                }

                "pair" -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("匹配新设备", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    offerIsOneshot = false
                                    val res = syncEngine.pairOffer(
                                        deviceLabel = deviceLabel,
                                        onOfferReady = { info ->
                                            withContext(Dispatchers.Main) { activeOffer = info }
                                        },
                                        onSasRequired = { sas -> awaitSasConfirm(sas) },
                                    )
                                    busy = false
                                    activeOffer = null
                                    res.onSuccess { dev ->
                                        statusMessage = "已配对：${dev.label}"
                                        refreshAll()
                                    }.onFailure {
                                        statusMessage = it.message ?: "配对失败"
                                    }
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("生成配对二维码")
                        }

                        OutlinedTextField(
                            value = pairAcceptInput,
                            onValueChange = { pairAcceptInput = it },
                            placeholder = { Text("粘贴配对码或扫描对方二维码", color = colors.textMuted) },
                            singleLine = true,
                            trailingIcon = {
                                IconButton(onClick = { scannerTarget = "pair" }) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码", tint = colors.accent)
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val res = syncEngine.pairAccept(
                                        rawPairInput = pairAcceptInput,
                                        deviceLabel = deviceLabel,
                                        onSasRequired = { sas -> awaitSasConfirm(sas) },
                                    )
                                    busy = false
                                    res.onSuccess { dev ->
                                        pairAcceptInput = ""
                                        statusMessage = "已配对：${dev.label}"
                                        refreshAll()
                                    }.onFailure {
                                        statusMessage = it.message ?: "加入配对失败"
                                    }
                                }
                            },
                            enabled = !busy && pairAcceptInput.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("加入配对", color = colors.textPrimary)
                        }

                        if (devices.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("已配对设备", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                            devices.forEach { dev ->
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.card),
                                    color = colors.bgInset,
                                    border = BorderStroke(1.dp, colors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dev.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                            if (dev.platform.isNotBlank()) {
                                                Text(dev.platform, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                            }
                                        }
                                        IconButton(onClick = {
                                            scope.launch {
                                                syncEngine.revokeDevice(dev.deviceId)
                                                refreshAll()
                                            }
                                        }) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "移除", tint = colors.danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            activeOffer?.let { offer ->
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = if (offerIsOneshot) "临时分享二维码" else "配对二维码",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                        )
                        QrCodeImage(content = offer.pairUri, sizeDp = 180.dp)
                        Text(
                            text = offer.displayCode,
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = FontFamily.Monospace,
                            color = colors.textPrimary,
                        )
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(offer.pairUri))
                            statusMessage = "已复制链接"
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制链接", color = colors.accent)
                        }
                    }
                }
            }
        }
    }

    scannerTarget?.let { target ->
        QrScannerDialog(
            onScanned = { scanned ->
                scannerTarget = null
                if (target == "pair") {
                    pairAcceptInput = scanned
                } else {
                    oneshotRecvInput = scanned
                }
            },
            onDismiss = { scannerTarget = null },
        )
    }

    pendingSasCode?.let { sas ->
        AlertDialog(
            onDismissRequest = {
                sasDeferred?.complete(false)
                pendingSasCode = null
            },
            containerColor = colors.bgSurface,
            title = { Text("确认验证码", color = colors.textPrimary) },
            text = {
                Text(
                    text = sas,
                    style = MaterialTheme.typography.headlineSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        sasDeferred?.complete(true)
                        pendingSasCode = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text("一致")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    sasDeferred?.complete(false)
                    pendingSasCode = null
                }) {
                    Text("取消", color = colors.danger)
                }
            },
        )
    }
}

@Composable
fun RelayDeployGuideCard(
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
                    text = "自建中转部署命令（Docker，放行 TCP 54843）",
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
