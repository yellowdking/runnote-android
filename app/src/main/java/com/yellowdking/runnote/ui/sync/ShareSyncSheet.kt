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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
import com.yellowdking.runnote.sync.SmartAcceptResult
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.components.QrCodeImage
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.synctool.crypto.Handshake
import kotlinx.coroutines.CompletableDeferred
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
    var autoPushPeers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var inboxRefreshing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    var activeTab by remember {
        mutableStateOf(if (noteToShare != null) "send" else "inbox")
    }
    var offerMode by remember { mutableIntStateOf(Handshake.MODE_QR_OOB) }

    var activeOffer by remember { mutableStateOf<PairOfferInfo?>(null) }
    var offerIsOneshot by remember { mutableStateOf(false) }
    var pairAcceptInput by remember { mutableStateOf("") }
    var oneshotRecvInput by remember { mutableStateOf("") }
    var showScanner by remember { mutableStateOf(false) }

    // Responder SAS display (Android shows 6 digits, user enters on peer)
    var pendingSasCode by remember { mutableStateOf<String?>(null) }
    var sasDeferred by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }

    // Initiator SAS input (Peer shows 6 digits, user types on Android)
    var awaitingSasInput by remember { mutableStateOf(false) }
    var sasInputDraft by remember { mutableStateOf("") }
    var sasInputDeferred by remember { mutableStateOf<CompletableDeferred<String>?>(null) }

    fun postStatus(msg: String, isErr: Boolean = false) {
        statusMessage = msg
        statusIsError = isErr
    }

    suspend fun awaitSasConfirm(sas: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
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

    suspend fun awaitSasInput(): String {
        val deferred = CompletableDeferred<String>()
        withContext(Dispatchers.Main) {
            sasInputDraft = ""
            sasInputDeferred = deferred
            awaitingSasInput = true
        }
        return try {
            deferred.await()
        } finally {
            withContext(Dispatchers.Main) {
                awaitingSasInput = false
                sasInputDeferred = null
            }
        }
    }

    suspend fun refreshAll(preservePing: Boolean = false) {
        val st = syncEngine.getRelayStatus()
        relayStatus = st
        selectedMode = st.mode
        deviceLabel = st.deviceLabel
        if (!preservePing || pingOk == null) {
            pingStatusText = if (st.mode == RelayMode.CUSTOM) {
                if (st.customUriSet) "自定义中继" else "自定义中继（未配置）"
            } else {
                "官方默认中继"
            }
        }
        devices = syncEngine.listDevices()
        if (noteToShare != null) {
            autoPushPeers = syncEngine.getNoteAutoPushPeers(noteToShare.id)
        }
        syncEngine.listInbox().onSuccess { inbox = it }
    }

    fun runPing() {
        scope.launch {
            pingStatusText = "测试中…"
            val res = syncEngine.ping()
            pingOk = res.ok
            pingStatusText = if (res.ok) {
                "已连通 ${res.latencyMs}ms"
            } else {
                res.error.ifBlank { "连接失败" }
            }
        }
    }

    fun runSmartJoin(rawInput: String, clearField: () -> Unit = {}) {
        val clean = rawInput.trim()
        if (clean.isEmpty()) {
            postStatus("请粘贴链接、输入配对码或扫码", isErr = true)
            return
        }
        scope.launch {
            busy = true
            postStatus("正在连接…", isErr = false)
            val res = syncEngine.acceptSmartInput(
                rawInput = clean,
                deviceLabel = deviceLabel,
                onSasRequired = { sas -> awaitSasConfirm(sas) },
                onStatusHint = { hint ->
                    withContext(Dispatchers.Main) { postStatus(hint, isErr = false) }
                },
            )
            busy = false
            res.onSuccess { out ->
                clearField()
                when (out) {
                    is SmartAcceptResult.Received -> {
                        postStatus("已接收：${out.merged.summary.title}")
                        onNotesChanged()
                        refreshAll(preservePing = true)
                    }
                    is SmartAcceptResult.Paired -> {
                        if (out.pulledNotes.isNotEmpty()) {
                            val firstTitle = out.pulledNotes.first().summary.title
                            val suffix = if (out.pulledNotes.size > 1) " 等 ${out.pulledNotes.size} 条" else ""
                            postStatus("已配对 ${out.device.label}，并接收：$firstTitle$suffix")
                            onNotesChanged()
                        } else {
                            postStatus("已配对：${out.device.label}")
                        }
                        refreshAll(preservePing = true)
                    }
                }
            }.onFailure { err ->
                postStatus(err.message ?: "连接失败", isErr = true)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshAll()
        runPing()
    }

    ModalBottomSheet(
        onDismissRequest = {
            sasDeferred?.complete(false)
            sasInputDeferred?.completeExceptionally(IllegalStateException("已取消"))
            syncEngine.cancelPairingOffer()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (noteToShare != null) "分享 · ${noteToShare.title.ifBlank { "未命名笔记" }}" else "多端同步",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { showScanner = true },
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("扫码连接 / 接收")
                }
            }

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
                                    busy = true
                                    val res = syncEngine.useDefaultRelay(deviceLabel)
                                    busy = false
                                    pingOk = res.ok
                                    pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else "官方默认中继"
                                    postStatus("已切换为官方默认中继")
                                    refreshAll(preservePing = true)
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
                        TextButton(onClick = { runPing() }, enabled = !busy) {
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
                            placeholder = {
                                Text(
                                    text = if (relayStatus.customUriSet && relayStatus.customRelaySummary.isNotBlank()) {
                                        "已配置：${relayStatus.customRelaySummary}"
                                    } else {
                                        "粘贴 synctool://relay?... 中继链接"
                                    },
                                    color = colors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    if (customUriInput.isBlank() && relayStatus.customUriSet) {
                                        syncEngine.setDeviceLabel(deviceLabel)
                                        val res = syncEngine.ping()
                                        busy = false
                                        pingOk = res.ok
                                        pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "已保存名称" }
                                        postStatus("已保存本机名称")
                                        refreshAll(preservePing = true)
                                    } else {
                                        val res = syncEngine.configureCustomRelay(customUriInput, deviceLabel)
                                        busy = false
                                        pingOk = res.ok
                                        pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "配置失败" }
                                        postStatus(if (res.ok) "已保存自定义中继" else pingStatusText, isErr = !res.ok)
                                        if (res.ok) customUriInput = ""
                                        refreshAll(preservePing = true)
                                    }
                                }
                            },
                            enabled = !busy && (customUriInput.isNotBlank() || relayStatus.customUriSet),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (customUriInput.isBlank() && relayStatus.customUriSet) "保存本机名称" else "保存中继")
                        }
                        RelayDeployGuideCard(
                            onCopy = {
                                clipboard.setText(AnnotatedString(RelayConfig.RELAY_DEPLOY_CMD))
                                postStatus("已复制命令")
                            },
                        )
                    }
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) colors.danger else colors.accent,
                )
            }

            // Active Offer Panel (shown at top of tabs whenever activeOffer != null so user never misses QR/code)
            activeOffer?.let { offer ->
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = when {
                                offer.mode == Handshake.MODE_COMMIT_SAS && offerIsOneshot -> "临时分享码"
                                offer.mode == Handshake.MODE_COMMIT_SAS -> "8 位配对码"
                                offerIsOneshot -> "临时分享二维码"
                                else -> "配对二维码"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                        )
                        if (offer.mode == Handshake.MODE_QR_OOB) {
                            QrCodeImage(content = offer.pairUri, sizeDp = 184.dp)
                        } else {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.sm),
                                color = colors.bgSurface,
                                border = BorderStroke(1.dp, colors.border),
                            ) {
                                Text(
                                    text = offer.displayCode,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.accent,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                )
                            }
                            Text(
                                text = "在电脑端输入此配对码",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = {
                                val textToCopy = if (offer.mode == Handshake.MODE_COMMIT_SAS) {
                                    offer.displayCode
                                } else {
                                    offer.pairUri
                                }
                                clipboard.setText(AnnotatedString(textToCopy))
                                postStatus(if (offer.mode == Handshake.MODE_COMMIT_SAS) "已复制配对码" else "已复制完整链接")
                            }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (offer.mode == Handshake.MODE_COMMIT_SAS) "复制配对码" else "复制链接",
                                    color = colors.accent,
                                )
                            }
                            TextButton(onClick = {
                                syncEngine.cancelPairingOffer()
                                activeOffer = null
                                busy = false
                                postStatus("已取消")
                            }) {
                                Text("取消", color = colors.danger)
                            }
                        }
                    }
                }
            }

            // Function tabs
            val tabs = buildList {
                if (noteToShare != null) add("send" to "发送")
                add("inbox" to if (inbox.isNotEmpty()) "接收 (${inbox.size})" else "接收")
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
                        if (devices.isEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.card),
                                color = colors.bgInset,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("暂无已配对设备", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                                    Button(
                                        onClick = { activeTab = "pair" },
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.accent,
                                            contentColor = colors.onAccent,
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("绑定电脑 / 其他设备")
                                    }
                                }
                            }
                        } else {
                            Text("已配对设备", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                            devices.forEach { dev ->
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.card),
                                    color = colors.bgInset,
                                    border = BorderStroke(1.dp, colors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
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
                                                        res.onSuccess {
                                                            postStatus("已发送至 ${it.peerLabel}")
                                                            onNotesChanged()
                                                        }.onFailure {
                                                            postStatus(it.message ?: "发送失败", isErr = true)
                                                        }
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
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text("自动推送", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                                            Switch(
                                                checked = dev.deviceId in autoPushPeers,
                                                onCheckedChange = { enabled ->
                                                    scope.launch {
                                                        syncEngine.setNoteAutoPush(noteToShare.id, dev.deviceId, enabled)
                                                            .onSuccess {
                                                                autoPushPeers = if (enabled) {
                                                                    autoPushPeers + dev.deviceId
                                                                } else {
                                                                    autoPushPeers - dev.deviceId
                                                                }
                                                                onNotesChanged()
                                                            }
                                                            .onFailure {
                                                                postStatus(it.message ?: "设置失败", isErr = true)
                                                            }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(2.dp))
                        Text("临时分享（无需配对）", style = MaterialTheme.typography.titleSmall, color = colors.textSecondary)
                        PillToggleGroup(
                            options = listOf("qr" to "二维码", "sas" to "配对码（适合电脑）"),
                            selectedKey = if (offerMode == Handshake.MODE_COMMIT_SAS) "sas" else "qr",
                            onSelect = { key ->
                                offerMode = if (key == "sas") Handshake.MODE_COMMIT_SAS else Handshake.MODE_QR_OOB
                            },
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    offerIsOneshot = true
                                    val res = syncEngine.sendOneshot(
                                        noteId = noteToShare.id,
                                        mode = offerMode,
                                        includeRelay = true,
                                        onOfferReady = { info ->
                                            withContext(Dispatchers.Main) { activeOffer = info }
                                        },
                                        onSasRequired = { sas -> awaitSasConfirm(sas) },
                                        onSasInputRequired = { awaitSasInput() },
                                    )
                                    busy = false
                                    activeOffer = null
                                    res.onSuccess {
                                        postStatus("临时发送成功")
                                    }.onFailure {
                                        postStatus(it.message ?: "发送失败", isErr = true)
                                    }
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (offerMode == Handshake.MODE_COMMIT_SAS) "生成 8 位分享码" else "生成分享二维码",
                                color = colors.textPrimary,
                            )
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
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (inboxRefreshing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                } else {
                                    IconButton(onClick = {
                                        scope.launch {
                                            inboxRefreshing = true
                                            val res = syncEngine.listInbox()
                                            inboxRefreshing = false
                                            res.onSuccess { inbox = it }
                                                .onFailure { postStatus(it.message ?: "获取收件箱失败", isErr = true) }
                                        }
                                    }) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = colors.textSecondary)
                                    }
                                }
                                if (inbox.isNotEmpty()) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            busy = true
                                            val res = syncEngine.pullAllInbox()
                                            busy = false
                                            res.onSuccess { list ->
                                                postStatus("已接收 ${list.size} 条笔记")
                                                onNotesChanged()
                                                refreshAll(preservePing = true)
                                            }.onFailure {
                                                postStatus(it.message ?: "接收失败", isErr = true)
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
                                                        postStatus("已接收：${it.summary.title}")
                                                        onNotesChanged()
                                                        refreshAll(preservePing = true)
                                                    }.onFailure {
                                                        postStatus(it.message ?: "接收失败", isErr = true)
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
                        Text("口令 / 链接接收", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        OutlinedTextField(
                            value = oneshotRecvInput,
                            onValueChange = { oneshotRecvInput = it },
                            placeholder = { Text("粘贴链接、配对码或点右侧扫码", color = colors.textMuted) },
                            singleLine = true,
                            trailingIcon = {
                                IconButton(onClick = { showScanner = true }) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码", tint = colors.accent)
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                runSmartJoin(oneshotRecvInput) { oneshotRecvInput = "" }
                            },
                            enabled = !busy && oneshotRecvInput.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("立即连接 / 接收")
                        }
                    }
                }

                "pair" -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("发起绑定", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        PillToggleGroup(
                            options = listOf("qr" to "二维码", "sas" to "配对码（适合连电脑）"),
                            selectedKey = if (offerMode == Handshake.MODE_COMMIT_SAS) "sas" else "qr",
                            onSelect = { key ->
                                offerMode = if (key == "sas") Handshake.MODE_COMMIT_SAS else Handshake.MODE_QR_OOB
                            },
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    offerIsOneshot = false
                                    val res = syncEngine.pairOffer(
                                        mode = offerMode,
                                        deviceLabel = deviceLabel,
                                        includeRelay = true,
                                        onOfferReady = { info ->
                                            withContext(Dispatchers.Main) { activeOffer = info }
                                        },
                                        onSasRequired = { sas -> awaitSasConfirm(sas) },
                                        onSasInputRequired = { awaitSasInput() },
                                    )
                                    busy = false
                                    activeOffer = null
                                    res.onSuccess { dev ->
                                        postStatus("已配对：${dev.label}")
                                        refreshAll(preservePing = true)
                                    }.onFailure {
                                        postStatus(it.message ?: "配对失败", isErr = true)
                                    }
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (offerMode == Handshake.MODE_COMMIT_SAS) "生成 8 位配对码" else "生成配对二维码")
                        }

                        Spacer(Modifier.height(2.dp))
                        Text("加入对方设备", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        OutlinedTextField(
                            value = pairAcceptInput,
                            onValueChange = { pairAcceptInput = it },
                            placeholder = { Text("粘贴链接、8 位配对码或扫码", color = colors.textMuted) },
                            singleLine = true,
                            trailingIcon = {
                                IconButton(onClick = { showScanner = true }) {
                                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = "扫码", tint = colors.accent)
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = {
                                runSmartJoin(pairAcceptInput) { pairAcceptInput = "" }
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
                                                refreshAll(preservePing = true)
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
        }
    }

    if (showScanner) {
        QrScannerDialog(
            onScanned = { scanned ->
                showScanner = false
                runSmartJoin(scanned)
            },
            onDismiss = { showScanner = false },
        )
    }

    // Responder SAS Display Dialog
    pendingSasCode?.let { sas ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = colors.bgSurface,
            title = { Text("核验码", color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = sas,
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent,
                    )
                    Text(
                        text = "在对方设备输入此 6 位码后点完成",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        sasDeferred?.complete(true)
                        pendingSasCode = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text("完成")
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

    // Initiator SAS Input Dialog (when Android initiated mode=2 8-char code)
    if (awaitingSasInput) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = colors.bgSurface,
            title = { Text("输入 6 位核验码", color = colors.textPrimary) },
            text = {
                OutlinedTextField(
                    value = sasInputDraft,
                    onValueChange = { raw -> sasInputDraft = raw.filter { it.isDigit() }.take(6) },
                    placeholder = { Text("对方屏幕显示的 6 位数字", color = colors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = sasInputDraft.length == 6,
                    onClick = {
                        val code = sasInputDraft
                        sasInputDeferred?.complete(code)
                        awaitingSasInput = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text("确认")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    sasInputDeferred?.completeExceptionally(IllegalStateException("已取消"))
                    awaitingSasInput = false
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
