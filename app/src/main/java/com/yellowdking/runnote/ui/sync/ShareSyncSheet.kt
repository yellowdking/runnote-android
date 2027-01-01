package com.yellowdking.runnote.ui.sync

import android.view.WindowManager

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.sync.InboxItem
import com.yellowdking.runnote.sync.IncomingNotePreview
import com.yellowdking.runnote.sync.PairOfferInfo
import com.yellowdking.runnote.sync.PairedDevice
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.RelayMode
import com.yellowdking.runnote.sync.RelayStatus
import com.yellowdking.runnote.sync.SharedSpaceRecord
import com.yellowdking.runnote.sync.SpacesSnapshot
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.components.QrCodeImage
import com.yellowdking.runnote.ui.components.SyncRelayConfigCard
import com.yellowdking.runnote.ui.theme.LocalWindowSecure
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import com.yellowdking.synctool.crypto.Handshake
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShareSyncSheet(
    syncEngine: SyncEngine,
    noteToShare: NoteSummary?,
    initialInboxCount: Int = 0,
    initialTab: String = "",
    autoOpenCreateSpace: Boolean = false,
    onMoveNoteToSpace: ((noteId: String, spaceId: String?) -> Unit)? = null,
    onBatchAddNotesToSpace: ((spaceId: String, noteIds: List<String>) -> Unit)? = null,
    loadCandidateNotesForSpace: (suspend (spaceId: String) -> List<NoteSummary>)? = null,
    onOpenReceivedNote: ((String) -> Unit)? = null,
    onNotesChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var relayStatus by remember { mutableStateOf(RelayStatus()) }
    var deviceLabel by remember { mutableStateOf(RelayConfig.DEFAULT_DEVICE_LABEL) }
    var customUriInput by remember { mutableStateOf("") }
    var pingStatusText by remember { mutableStateOf("") }
    var pingOk by remember { mutableStateOf<Boolean?>(null) }

    var devices by remember { mutableStateOf<List<PairedDevice>>(emptyList()) }
    var inbox by remember { mutableStateOf<List<InboxItem>>(emptyList()) }
    var spacesSnapshot by remember { mutableStateOf(SpacesSnapshot(emptyList(), emptyList())) }
    var autoPushPeers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var inboxRefreshing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    var activeTab by remember {
        mutableStateOf(
            when {
                initialTab.isNotBlank() -> initialTab
                noteToShare != null -> "send"
                else -> "inbox"
            }
        )
    }
    var localNoteNbId by remember(noteToShare?.id, noteToShare?.notebookId) {
        mutableStateOf(noteToShare?.notebookId)
    }
    var spaceCreateFlag by remember(autoOpenCreateSpace) { mutableStateOf(autoOpenCreateSpace) }
    var batchAddSpace by remember { mutableStateOf<SharedSpaceRecord?>(null) }
    var batchAddCandidates by remember { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var offerMode by remember { mutableIntStateOf(Handshake.MODE_QR_OOB) }

    var activeOffer by remember { mutableStateOf<PairOfferInfo?>(null) }
    var activeOfferSeq by remember { mutableLongStateOf(0L) }
    var offerIsOneshot by remember { mutableStateOf(false) }
    var pairAcceptInput by remember { mutableStateOf("") }
    var oneshotRecvInput by remember { mutableStateOf("") }
    var showScanner by remember { mutableStateOf(false) }

    var liveIncomingPreview by remember { mutableStateOf<IncomingNotePreview?>(null) }
    var lastReceivedSummary by remember { mutableStateOf<NoteSummary?>(null) }
    var showWebShareDialog by remember { mutableStateOf(false) }

    // Responder SAS display (Android displays 6 digits, zero second click needed)
    var displayingSasCode by remember { mutableStateOf<String?>(null) }

    // Initiator SAS input (Peer displays 6 digits, user types on Android)
    var awaitingSasInput by remember { mutableStateOf(false) }
    var sasInputDraft by remember { mutableStateOf("") }
    var sasRetryHint by remember { mutableStateOf("") }
    var sasInputDeferred by remember { mutableStateOf<CompletableDeferred<String>?>(null) }

    fun postStatus(msg: String, isErr: Boolean = false) {
        statusMessage = msg
        statusIsError = isErr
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
        deviceLabel = st.deviceLabel
        if (!preservePing) {
            pingStatusText = ""
            pingOk = null
        }
        devices = syncEngine.listDevices()
        if (noteToShare != null) {
            autoPushPeers = syncEngine.getNoteAutoPushPeers(noteToShare.id)
        }
        syncEngine.listInbox().onSuccess { items ->
            inbox = items
        }
        spacesSnapshot = runCatching { syncEngine.listSpaces() }.getOrDefault(SpacesSnapshot(emptyList(), emptyList()))
        if (initialTab.isBlank() && noteToShare == null && spacesSnapshot.invites.isNotEmpty() && activeTab == "inbox" && inbox.isEmpty()) {
            activeTab = "spaces"
        }
    }

    fun runPing(draftUri: String? = null) {
        scope.launch {
            pingStatusText = "测试中…"
            pingOk = null
            val res = if (!draftUri.isNullOrBlank()) {
                syncEngine.pingRelayDraft(draftUri)
            } else {
                syncEngine.ping()
            }
            pingOk = res.ok
            pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "连接失败" }
        }
    }

    // Strict Receive flow: ONLY one-shot note receive, NEVER implicit pairing!
    fun runStrictRecvOneshot(rawInput: String, clearField: () -> Unit = {}) {
        val clean = rawInput.trim()
        if (clean.isEmpty()) {
            postStatus("请粘贴接收码、链接或扫码", isErr = true)
            return
        }
        scope.launch {
            busy = true
            liveIncomingPreview = null
            lastReceivedSummary = null
            postStatus("正在接收…", isErr = false)
            val res = syncEngine.recvOneshot(
                rawPairInput = clean,
                onSasDisplay = { sas ->
                    scope.launch(Dispatchers.Main) { displayingSasCode = sas }
                },
                onIncomingManifest = { prev ->
                    scope.launch(Dispatchers.Main) {
                        displayingSasCode = null
                        liveIncomingPreview = prev
                        postStatus("正在接收：${prev.title}")
                    }
                },
            )
            displayingSasCode = null
            liveIncomingPreview = null
            busy = false
            res.onSuccess { merged ->
                clearField()
                lastReceivedSummary = merged.summary
                postStatus("已接收：${merged.summary.title}")
                onNotesChanged()
                refreshAll(preservePing = true)
            }.onFailure { err ->
                val cancelled = RelayConfig.isCancelledError(err)
                postStatus(if (cancelled) "已取消" else (err.message ?: "接收失败"), isErr = !cancelled)
            }
        }
    }

    // Strict Pair flow: ONLY mutual device pairing, NEVER one-shot receive!
    fun runStrictPairAccept(rawInput: String, clearField: () -> Unit = {}) {
        val clean = rawInput.trim()
        if (clean.isEmpty()) {
            postStatus("请粘贴配对链接、配对码或扫码", isErr = true)
            return
        }
        scope.launch {
            busy = true
            postStatus("正在配对…", isErr = false)
            val res = syncEngine.pairAccept(
                rawPairInput = clean,
                deviceLabel = deviceLabel,
                onSasDisplay = { sas ->
                    scope.launch(Dispatchers.Main) { displayingSasCode = sas }
                },
            )
            displayingSasCode = null
            busy = false
            res.onSuccess { dev ->
                clearField()
                postStatus("已配对：${dev.label}")
                refreshAll(preservePing = true)
            }.onFailure { err ->
                val cancelled = RelayConfig.isCancelledError(err)
                postStatus(if (cancelled) "已取消" else (err.message ?: "配对失败"), isErr = !cancelled)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshAll()
        if (relayStatus.configured) {
            runPing()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeOfferSeq++
            sasInputDeferred?.completeExceptionally(CancellationException("已取消"))
            syncEngine.cancelPairingOffer()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            activeOfferSeq++
            displayingSasCode = null
            sasInputDeferred?.completeExceptionally(CancellationException("已取消"))
            syncEngine.cancelPairingOffer()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        val windowSecure = LocalWindowSecure.current
        val sheetWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        val protectSheetSecrets = activeOffer != null || displayingSasCode != null
        val latestWindowSecure by rememberUpdatedState(windowSecure)
        val latestProtectSecrets by rememberUpdatedState(protectSheetSecrets)
        DisposableEffect(sheetWindow, windowSecure, protectSheetSecrets) {
            if (sheetWindow != null) {
                if (windowSecure || protectSheetSecrets) {
                    sheetWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else if (!windowSecure && !protectSheetSecrets) {
                    sheetWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            onDispose {
                if (sheetWindow != null && !latestWindowSecure && !latestProtectSecrets) {
                    sheetWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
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
                    Text("扫码")
                }
            }

            // Relay config card (silent 7-tap official unlock, test/config actions, device name, folded self-hosted guide)
            SyncRelayConfigCard(
                mode = relayStatus.mode,
                customUriSet = relayStatus.customUriSet,
                deviceLabel = deviceLabel,
                pingText = pingStatusText,
                pingOk = pingOk,
                busy = busy,
                customUriDraft = customUriInput,
                onCustomUriDraftChange = { customUriInput = it },
                onTestClick = { draftUri -> runPing(draftUri) },
                onSaveCustomRelay = { rawUri ->
                    scope.launch {
                        busy = true
                        val res = syncEngine.configureCustomRelay(rawUri, deviceLabel)
                        busy = false
                        pingOk = res.ok
                        pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else res.error.ifBlank { "配置失败" }
                        postStatus(if (res.ok) "已保存自定义中继" else pingStatusText, isErr = !res.ok)
                        if (res.ok) customUriInput = ""
                        refreshAll(preservePing = true)
                    }
                },
                onClearRelay = {
                    val wasCn = relayStatus.mode == RelayMode.BUILTIN_CN
                    scope.launch {
                        busy = true
                        syncEngine.useDefaultRelay(deviceLabel)
                        busy = false
                        pingOk = null
                        pingStatusText = ""
                        postStatus(if (wasCn) "已取消官方默认中继" else "已清除中继配置")
                        refreshAll(preservePing = false)
                    }
                },
                onUnlockCnRelay = { pass ->
                    scope.launch {
                        busy = true
                        val res = syncEngine.useCnBuiltinRelay(pass, deviceLabel)
                        val st = syncEngine.getRelayStatus()
                        relayStatus = st
                        busy = false
                        if (res.ok || st.mode == RelayMode.BUILTIN_CN) {
                            pingOk = if (res.ok) true else null
                            pingStatusText = if (res.ok) "已连通 ${res.latencyMs}ms" else ""
                            postStatus("已切换为官方默认中继")
                            refreshAll(preservePing = true)
                        } else {
                            postStatus(res.error.ifBlank { "口令错误" }, isErr = true)
                        }
                    }
                },
                onInvalidPasscode = { postStatus("口令错误", isErr = true) },
                onSaveDeviceLabel = { newLabel ->
                    deviceLabel = newLabel
                    scope.launch {
                        busy = true
                        syncEngine.setDeviceLabel(newLabel)
                        busy = false
                        postStatus("已保存")
                        refreshAll(preservePing = true)
                    }
                },
                onCopyDeployCmd = {
                    clipboard.setText(AnnotatedString(RelayConfig.RELAY_DEPLOY_CMD))
                    postStatus("已复制命令")
                },
            )

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) colors.danger else colors.accent,
                )
            }

            // Live Mode A incoming preview or completed card
            liveIncomingPreview?.let { prev ->
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent,
                        )
                        NoteTypeBadge(type = prev.noteType)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "正在接收：${prev.title}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "来自 ${prev.senderLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                            )
                        }
                    }
                }
            }

            lastReceivedSummary?.let { received ->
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            NoteTypeBadge(type = received.type)
                            Text(
                                text = received.title,
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (onOpenReceivedNote != null) {
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = { onOpenReceivedNote(received.id) },
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            ) {
                                Text("打开")
                            }
                        }
                    }
                }
            }

            // Active Offer Panel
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
                                val codeLabel = if (offerIsOneshot) "接收码" else "配对码"
                                postStatus(if (offer.mode == Handshake.MODE_COMMIT_SAS) "已复制$codeLabel" else "已复制链接")
                            }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                val codeLabel = if (offerIsOneshot) "接收码" else "配对码"
                                Text(
                                    text = if (offer.mode == Handshake.MODE_COMMIT_SAS) "复制$codeLabel" else "复制链接",
                                    color = colors.accent,
                                )
                            }
                            TextButton(onClick = {
                                activeOfferSeq++
                                syncEngine.cancelPairingOffer()
                                activeOffer = null
                                sasRetryHint = ""
                                busy = false
                                postStatus("已取消")
                            }) {
                                Text("取消", color = colors.danger)
                            }
                        }
                    }
                }
            }

            // Unified function tabs: 发送 / 接收 / 空间 / 设备
            val tabs = buildList {
                if (noteToShare != null) add("send" to "发送")
                add("inbox" to if (inbox.isNotEmpty()) "接收 (${inbox.size})" else "接收")
                add("spaces" to if (spacesSnapshot.invites.isNotEmpty()) "空间 (${spacesSnapshot.invites.size})" else "空间")
                add("pair" to "设备")
            }
            PillToggleGroup(
                options = tabs,
                selectedKey = activeTab,
                onSelect = { activeTab = it },
            )

            when (activeTab) {
                "spaces" -> {
                    SharedSpaceTabContent(
                        spaces = spacesSnapshot.spaces,
                        invites = spacesSnapshot.invites,
                        devices = devices,
                        localDeviceId = spacesSnapshot.localDeviceId,
                        busy = busy,
                        autoOpenCreate = spaceCreateFlag,
                        onOpenBatchAdd = if (onBatchAddNotesToSpace != null && loadCandidateNotesForSpace != null) {
                            { sp ->
                                scope.launch {
                                    batchAddCandidates = loadCandidateNotesForSpace(sp.id)
                                    batchAddSpace = sp
                                }
                            }
                        } else {
                            null
                        },
                        onCreateSpace = { name, devIds ->
                            scope.launch {
                                busy = true
                                val res = syncEngine.createSpace(name, "#4B8B78", devIds)
                                busy = false
                                res.onSuccess {
                                    spaceCreateFlag = false
                                    postStatus(if (devIds.isNotEmpty()) "已创建并发送邀请" else "已创建")
                                    onNotesChanged()
                                    refreshAll(preservePing = true)
                                }.onFailure { err ->
                                    postStatus(err.message ?: "创建失败", isErr = true)
                                }
                            }
                        },
                        onRespondInvite = { spaceId, accept ->
                            scope.launch {
                                busy = true
                                val res = syncEngine.respondSpaceInvite(spaceId, accept)
                                busy = false
                                res.onSuccess { joined ->
                                    postStatus(if (joined) "已加入" else "已拒绝")
                                    onNotesChanged()
                                    refreshAll(preservePing = true)
                                }.onFailure { err ->
                                    postStatus(err.message ?: "操作失败", isErr = true)
                                }
                            }
                        },
                        onInviteDevices = { spaceId, devIds ->
                            scope.launch {
                                busy = true
                                val res = syncEngine.inviteToSpace(spaceId, devIds)
                                busy = false
                                res.onSuccess {
                                    postStatus("已发送邀请")
                                    refreshAll(preservePing = true)
                                }.onFailure { err ->
                                    postStatus(err.message ?: "邀请失败", isErr = true)
                                }
                            }
                        },
                        onRemoveMember = { spaceId, memberId ->
                            scope.launch {
                                busy = true
                                val res = syncEngine.leaveSpace(spaceId, memberId)
                                busy = false
                                res.onSuccess {
                                    postStatus("已移除")
                                    refreshAll(preservePing = true)
                                }.onFailure { err ->
                                    postStatus(err.message ?: "移除失败", isErr = true)
                                }
                            }
                        },
                        onReconcileSpace = { spaceId ->
                            scope.launch {
                                busy = true
                                syncEngine.reconcileSpaces(spaceId)
                                busy = false
                                postStatus("已同步")
                                onNotesChanged()
                                refreshAll(preservePing = true)
                            }
                        },
                        onLeaveSpace = { spaceId ->
                            scope.launch {
                                busy = true
                                val res = syncEngine.leaveSpace(spaceId)
                                busy = false
                                res.onSuccess {
                                    postStatus("已退出空间")
                                    onNotesChanged()
                                    refreshAll(preservePing = true)
                                }.onFailure { err ->
                                    postStatus(err.message ?: "退出失败", isErr = true)
                                }
                            }
                        },
                    )
                }
                "send" -> if (noteToShare != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val isSpaceNote = noteToShare.notebookId?.startsWith("space_") == true
                        if (onMoveNoteToSpace != null && !isSpaceNote) {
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
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(Icons.Rounded.Groups, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                            Text("共享到空间", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                        }
                                        if (spacesSnapshot.spaces.isNotEmpty()) {
                                            TextButton(
                                                onClick = {
                                                    spaceCreateFlag = false
                                                    activeTab = "spaces"
                                                },
                                            ) {
                                                Text("管理", color = colors.accent)
                                            }
                                        }
                                    }
                                    if (noteToShare.noteLocked) {
                                        Text("已加锁", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                    } else if (spacesSnapshot.spaces.isEmpty()) {
                                        OutlinedButton(
                                            onClick = {
                                                spaceCreateFlag = true
                                                activeTab = "spaces"
                                            },
                                            shape = RoundedCornerShape(RunNoteRadii.pill),
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("新建空间", color = colors.accent)
                                        }
                                    } else {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            spacesSnapshot.spaces.forEach { sp ->
                                                val sharedHere = localNoteNbId == sp.id
                                                FilterChip(
                                                    selected = sharedHere,
                                                    onClick = {
                                                        localNoteNbId = sp.id
                                                        onMoveNoteToSpace(noteToShare.id, sp.id)
                                                        postStatus("已共享到「${sp.name}」")
                                                    },
                                                    leadingIcon = {
                                                        Icon(
                                                            imageVector = if (sharedHere) Icons.Rounded.Check else Icons.Rounded.Groups,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(14.dp),
                                                            tint = if (sharedHere) colors.onAccent else colors.accent,
                                                        )
                                                    },
                                                    label = { Text(sp.name) },
                                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        containerColor = colors.bgSurface,
                                                        labelColor = colors.accent,
                                                        selectedContainerColor = colors.accent,
                                                        selectedLabelColor = colors.onAccent,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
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
                                        Text("配对设备")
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
                        Text("临时分享", style = MaterialTheme.typography.titleSmall, color = colors.textSecondary)
                        PillToggleGroup(
                            options = listOf("qr" to "二维码", "sas" to "8 位码"),
                            selectedKey = if (offerMode == Handshake.MODE_COMMIT_SAS) "sas" else "qr",
                            onSelect = { key ->
                                offerMode = if (key == "sas") Handshake.MODE_COMMIT_SAS else Handshake.MODE_QR_OOB
                            },
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val seq = ++activeOfferSeq
                                    busy = true
                                    offerIsOneshot = true
                                    sasRetryHint = ""
                                    val res = syncEngine.sendOneshot(
                                        noteId = noteToShare.id,
                                        mode = offerMode,
                                        includeRelay = true,
                                        onOfferReady = { info ->
                                            withContext(Dispatchers.Main) {
                                                if (seq == activeOfferSeq) activeOffer = info
                                            }
                                        },
                                        onSasInputRequired = { awaitSasInput() },
                                        onSasRetry = { rem ->
                                            scope.launch(Dispatchers.Main) {
                                                if (seq == activeOfferSeq) {
                                                    sasRetryHint = "核验码有误，请重输（剩余 $rem 次）"
                                                }
                                            }
                                        },
                                    )
                                    if (seq != activeOfferSeq) return@launch
                                    busy = false
                                    activeOffer = null
                                    sasRetryHint = ""
                                    res.onSuccess {
                                        postStatus("已发送")
                                    }.onFailure { err ->
                                        val cancelled = RelayConfig.isCancelledError(err)
                                        postStatus(if (cancelled) "已取消" else (err.message ?: "发送失败"), isErr = !cancelled)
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
                        OutlinedButton(
                            onClick = { showWebShareDialog = true },
                            enabled = !busy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                            Spacer(Modifier.width(6.dp))
                            Text("网页链接", color = colors.textPrimary)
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
                            Text(
                                text = if (inbox.size >= 2) "待接收 ${inbox.size} 篇" else "待接收",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary,
                            )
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
                                            devices = syncEngine.listDevices()
                                            inboxRefreshing = false
                                            res.onSuccess { inbox = it }
                                                .onFailure { postStatus(it.message ?: "获取收件箱失败", isErr = true) }
                                        }
                                    }) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = colors.textSecondary)
                                    }
                                }
                                if (inbox.size >= 2) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            busy = true
                                            val res = syncEngine.pullAllInbox()
                                            busy = false
                                            res.onSuccess { list ->
                                                if (list.size == 1) {
                                                    lastReceivedSummary = list.first().summary
                                                }
                                                postStatus("已接收 ${list.size} 篇")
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
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                NoteTypeBadge(type = item.noteType)
                                                Text(
                                                    text = item.title,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = "来自 ${item.senderLabel}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textMuted,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    busy = true
                                                    val res = syncEngine.pullInbox(item.itemId)
                                                    busy = false
                                                    res.onSuccess {
                                                        lastReceivedSummary = it.summary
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
                            placeholder = { Text("粘贴链接、8 位码或扫码", color = colors.textMuted) },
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
                                runStrictRecvOneshot(oneshotRecvInput) { oneshotRecvInput = "" }
                            },
                            enabled = !busy && oneshotRecvInput.isNotBlank(),
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("接收")
                        }
                    }
                }

                "pair" -> {
                    SyncDeviceTabContent(
                        devices = devices,
                        offerMode = offerMode,
                        pairAcceptInput = pairAcceptInput,
                        busy = busy,
                        onOfferModeChange = { offerMode = it },
                        onGeneratePairOffer = {
                            scope.launch {
                                val seq = ++activeOfferSeq
                                busy = true
                                offerIsOneshot = false
                                sasRetryHint = ""
                                val res = syncEngine.pairOffer(
                                    mode = offerMode,
                                    deviceLabel = deviceLabel,
                                    includeRelay = true,
                                    onOfferReady = { info ->
                                        withContext(Dispatchers.Main) {
                                            if (seq == activeOfferSeq) activeOffer = info
                                        }
                                    },
                                    onSasInputRequired = { awaitSasInput() },
                                    onSasRetry = { rem ->
                                        scope.launch(Dispatchers.Main) {
                                            if (seq == activeOfferSeq) {
                                                sasRetryHint = "核验码有误，请重输（剩余 $rem 次）"
                                            }
                                        }
                                    },
                                )
                                if (seq != activeOfferSeq) return@launch
                                busy = false
                                activeOffer = null
                                sasRetryHint = ""
                                res.onSuccess { dev ->
                                    postStatus("已配对：${dev.label}")
                                    refreshAll(preservePing = true)
                                }.onFailure { err ->
                                    val cancelled = RelayConfig.isCancelledError(err)
                                    postStatus(if (cancelled) "已取消" else (err.message ?: "配对失败"), isErr = !cancelled)
                                }
                            }
                        },
                        onPairAcceptInputChange = { pairAcceptInput = it },
                        onScanPairQr = { showScanner = true },
                        onSubmitPairAccept = {
                            runStrictPairAccept(pairAcceptInput) { pairAcceptInput = "" }
                        },
                        onRevokeDevice = { dev ->
                            scope.launch {
                                syncEngine.revokeDevice(dev.deviceId)
                                onNotesChanged()
                                refreshAll(preservePing = true)
                            }
                        },
                    )
                }
            }
        }
    }

    if (showWebShareDialog && noteToShare != null) {
        WebShareDialog(
            syncEngine = syncEngine,
            note = noteToShare,
            onDismiss = { showWebShareDialog = false },
        )
    }

    batchAddSpace?.let { targetSpace ->
        if (onBatchAddNotesToSpace != null) {
            QuickAddNotesToSpaceSheet(
                spaceName = targetSpace.name,
                candidates = batchAddCandidates,
                onConfirm = { noteIds ->
                    onBatchAddNotesToSpace(targetSpace.id, noteIds)
                    postStatus("已共享 ${noteIds.size} 篇")
                },
                onDismiss = { batchAddSpace = null },
            )
        }
    }

    if (showScanner) {
        QrScannerDialog(
            onScanned = { scanned ->
                showScanner = false
                if (activeTab == "pair") {
                    runStrictPairAccept(scanned)
                } else {
                    runStrictRecvOneshot(scanned)
                }
            },
            onDismiss = { showScanner = false },
        )
    }

    displayingSasCode?.let { sas ->
        SasResponderDisplayDialog(
            sas = sas,
            onCancel = {
                activeOfferSeq++
                displayingSasCode = null
                syncEngine.cancelPairingOffer()
                activeOffer = null
                sasRetryHint = ""
                busy = false
                postStatus("已取消")
            },
        )
    }

    if (awaitingSasInput) {
        SasInitiatorInputDialog(
            draft = sasInputDraft,
            retryHint = sasRetryHint,
            onDraftChange = { sasInputDraft = it },
            onSubmit = {
                if (sasInputDraft.length == 6) {
                    sasInputDeferred?.complete(sasInputDraft)
                    awaitingSasInput = false
                }
            },
            onCancel = {
                sasInputDeferred?.completeExceptionally(CancellationException("已取消"))
                awaitingSasInput = false
                postStatus("已取消", isErr = false)
            },
        )
    }
}
