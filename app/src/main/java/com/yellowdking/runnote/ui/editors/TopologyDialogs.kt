package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.core.links.NoteLinkRef
import com.yellowdking.runnote.data.LanDevice
import com.yellowdking.runnote.data.LanScanner
import com.yellowdking.runnote.data.LanSubnetInfo
import com.yellowdking.runnote.data.ProbeResult
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.ui.components.MorandiColorRow
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceLibraryDialog(
    onDismiss: () -> Unit,
    onSelectType: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("添加设备", color = colors.textPrimary)
        },
        text = {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = 3,
            ) {
                for (spec in DEVICE_TYPES) {
                    val tint = parseHexColor(spec.defaultColor, colors.accent)
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier
                            .width(86.dp)
                            .clip(RoundedCornerShape(RunNoteRadii.sm))
                            .clickable { onSelectType(spec.id) },
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Canvas(modifier = Modifier.size(24.dp)) {
                                drawDeviceVectorIcon(
                                    deviceType = spec.id,
                                    center = Offset(size.width / 2f, size.height / 2f),
                                    sizePx = size.minDimension * 0.85f,
                                    color = tint,
                                    strokeW = 1.6f * density,
                                )
                            }
                            Text(
                                text = spec.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textPrimary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun LanScanDialog(
    context: android.content.Context,
    onDismiss: () -> Unit,
    onImport: (LanSubnetInfo, List<LanDevice>, String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    var subnet by remember { mutableStateOf<LanSubnetInfo?>(null) }
    var detectedBoundNetwork by remember { mutableStateOf<android.net.Network?>(null) }
    var manualSubnetInput by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(true) }
    var progress by remember { mutableFloatStateOf(0f) }
    var errorMsg by remember { mutableStateOf("") }
    var warningMsg by remember { mutableStateOf("") }
    var importMode by remember { mutableStateOf("merge") } // merge | replace
    val found = remember { mutableStateListOf<LanDevice>() }
    val checkedIps = remember { mutableStateMapOf<String, Boolean>() }

    suspend fun runScanFor(target: LanSubnetInfo) {
        subnet = target
        scanning = true
        progress = 0f
        errorMsg = ""
        warningMsg = ""
        found.clear()
        checkedIps.clear()
        val outcome = LanScanner.scanSubnet(target, context) { done, total ->
            progress = if (total > 0) done.toFloat() / total.toFloat() else 0f
        }
        warningMsg = outcome.warning
        found.addAll(outcome.devices)
        for (d in outcome.devices) {
            checkedIps[d.ip] = true
        }
        scanning = false
    }

    LaunchedEffect(Unit) {
        val detected = LanScanner.detectLocalSubnet(context)
        detectedBoundNetwork = detected?.boundNetwork
        if (detected == null) {
            scanning = false
            errorMsg = "未检测到物理局域网，请手动输入内网段"
        } else {
            manualSubnetInput = detected.cidr
            runScanFor(detected)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text(
                text = "局域网扫描",
                color = colors.textPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = manualSubnetInput,
                        onValueChange = { manualSubnetInput = it },
                        placeholder = { Text("192.168.1.0/24") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        enabled = !scanning,
                        onClick = {
                            scope.launch {
                                val text = manualSubnetInput.trim()
                                val target = if (text.isEmpty()) {
                                    val redetected = LanScanner.detectLocalSubnet(context)
                                    detectedBoundNetwork = redetected?.boundNetwork
                                    if (redetected != null) {
                                        manualSubnetInput = redetected.cidr
                                    }
                                    redetected
                                } else {
                                    LanScanner.parseManualSubnet(text, detectedBoundNetwork)
                                }
                                if (target == null) {
                                    errorMsg = if (text.isEmpty()) {
                                        "未检测到物理局域网，请手动输入内网段"
                                    } else {
                                        "网段格式无效，请输入私网段如 192.168.1.0/24"
                                    }
                                    warningMsg = ""
                                    found.clear()
                                    checkedIps.clear()
                                } else {
                                    runScanFor(target)
                                }
                            }
                        },
                    ) {
                        Text("重新扫描")
                    }
                }

                if (scanning) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accent,
                        trackColor = colors.bgInset,
                    )
                    Text(
                        text = "正在扫描… ${(progress * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                } else {
                    if (warningMsg.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.xs),
                            color = colors.amber.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = warningMsg,
                                color = colors.amber,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (errorMsg.isNotEmpty()) {
                        Text(errorMsg, color = colors.danger, style = MaterialTheme.typography.bodyMedium)
                    } else if (found.isEmpty() && warningMsg.isEmpty()) {
                        Text("未发现可连接设备", color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                    } else if (found.isNotEmpty()) {
                        val allChecked = found.all { checkedIps[it.ip] == true }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "发现 ${found.size} 台设备",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary,
                            )
                            TextButton(
                                onClick = {
                                    val nextVal = !allChecked
                                    for (d in found) {
                                        checkedIps[d.ip] = nextVal
                                    }
                                },
                            ) {
                                Text(if (allChecked) "全不选" else "全选", color = colors.accent)
                            }
                        }
                        PillToggleGroup(
                            options = listOf(
                                "merge" to "合并更新",
                                "replace" to "替换清空",
                            ),
                            selectedKey = importMode,
                            onSelect = { importMode = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(found, key = { it.ip }) { dev ->
                                val isChecked = checkedIps[dev.ip] ?: true
                                val displayName = dev.hostname.takeIf { it.isNotBlank() && dev.name.startsWith("设备 ") }
                                    ?: dev.name
                                val metaLine = listOfNotNull(
                                    dev.ip,
                                    deviceTypeLabel(dev.deviceType),
                                    dev.vendor.takeIf { it.isNotBlank() },
                                    dev.hostname.takeIf { it.isNotBlank() && !it.equals(displayName, ignoreCase = true) },
                                ).joinToString(" · ")
                                val svcTokens = if (dev.services.isNotEmpty()) {
                                    dev.services.take(5)
                                } else {
                                    dev.openPorts.take(5).map { it.toString() }
                                }
                                val detailLine = listOfNotNull(
                                    svcTokens.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                                    dev.mac.takeIf { it.isNotBlank() },
                                ).joinToString(" · ")

                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.xs),
                                    color = colors.bgInset,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(RunNoteRadii.xs))
                                        .clickable { checkedIps[dev.ip] = !isChecked },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Checkbox(
                                            checked = isChecked,
                                            onCheckedChange = { checkedIps[dev.ip] = it },
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Text(
                                                    text = displayName,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (dev.isGateway || dev.isSelf) {
                                                    Surface(
                                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                                        color = colors.accentSoft,
                                                    ) {
                                                        Text(
                                                            text = if (dev.isGateway) "网关" else "本机",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.accent,
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            Text(
                                                text = metaLine,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (detailLine.isNotEmpty()) {
                                                Text(
                                                    text = detailLine,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${dev.latencyMs}ms",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.success,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val activeSubnet = subnet
            val selectedList = found.filter { checkedIps[it.ip] == true }
            Button(
                enabled = !scanning && activeSubnet != null && selectedList.isNotEmpty(),
                onClick = {
                    if (activeSubnet != null) {
                        onImport(activeSubnet, selectedList, importMode)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text(if (importMode == "replace") "替换导入" else "合并导入", color = colors.onAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun ProbeReportDialog(
    nodes: List<TopologyNode>,
    results: Map<String, ProbeResult>,
    probing: Boolean,
    onDismiss: () -> Unit,
    onReprobe: () -> Unit,
    onSelectNode: (TopologyNode) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val ipNodes = nodes.filter { it.ip.trim().isNotEmpty() }
    val onlineCount = ipNodes.count { results[it.ip.trim()]?.online == true }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("状态检测", color = colors.textPrimary)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (probing) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accent,
                        trackColor = colors.bgInset,
                    )
                    Text(
                        text = "正在检测 ${ipNodes.size} 台设备…",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                } else if (ipNodes.isEmpty()) {
                    Text(
                        text = "暂无配置 IP 的设备",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                } else {
                    Text(
                        text = "在线 $onlineCount / ${ipNodes.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (onlineCount == ipNodes.size) colors.success else colors.textSecondary,
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(ipNodes, key = { it.id }) { n ->
                            val ipKey = n.ip.trim()
                            val res = results[ipKey]
                            val effectiveStatus = when {
                                res == null -> n.status
                                !res.online -> "offline"
                                res.latencyMs > 120 -> "warn"
                                else -> "online"
                            }
                            val statusColor = when (effectiveStatus) {
                                "warn" -> colors.amber
                                "offline" -> colors.danger
                                "none" -> colors.textMuted
                                else -> colors.success
                            }
                            val rightLabel = when {
                                res == null -> statusLabel(effectiveStatus)
                                !res.online -> "离线"
                                effectiveStatus == "warn" -> "告警 · ${res.latencyMs}ms"
                                else -> "在线 · ${res.latencyMs}ms"
                            }
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.xs),
                                color = colors.bgInset,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(RunNoteRadii.xs))
                                    .clickable { onSelectNode(n) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .background(statusColor, CircleShape),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = n.name.ifBlank { deviceTypeLabel(n.deviceType) },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = ipKey,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (res != null && res.openPorts.isNotEmpty()) {
                                            val svcs = LanScanner.mapPortsToServices(res.openPorts)
                                            val portDesc = if (svcs.isNotEmpty()) {
                                                svcs.take(5).joinToString(" · ")
                                            } else {
                                                "端口 ${res.openPorts.take(6).joinToString(" · ")}"
                                            }
                                            Text(
                                                text = portDesc,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Text(
                                        text = rightLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = statusColor,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !probing && ipNodes.isNotEmpty(),
                onClick = onReprobe,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("重新检测", color = colors.onAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun TemplatePickerDialog(
    onDismiss: () -> Unit,
    onSelectTemplate: (TopologyTemplate) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val templates = remember { buildTopologyTemplates() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("网络模板", color = colors.textPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (tpl in templates) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(RunNoteRadii.sm))
                            .clickable { onSelectTemplate(tpl) },
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(tpl.title, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                            Spacer(Modifier.height(2.dp))
                            Text(tpl.subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeEditDialog(
    node: TopologyNode,
    context: android.content.Context,
    onDismiss: () -> Unit,
    onStartLink: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onProbeResult: (String, ProbeResult) -> Unit = { _, _ -> },
    mountedNotes: List<NoteLinkRef> = emptyList(),
    canManageMounts: Boolean = false,
    onOpenMountedNote: (NoteLinkRef) -> Unit = {},
    onUnmountNote: (NoteLinkRef) -> Unit = {},
    onAddMountClick: () -> Unit = {},
    onSave: (TopologyNode) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    var name by remember(node.id) { mutableStateOf(node.name) }
    var deviceType by remember(node.id) { mutableStateOf(node.deviceType) }
    var ip by remember(node.id) { mutableStateOf(node.ip) }
    var mac by remember(node.id) { mutableStateOf(node.mac) }
    var role by remember(node.id) { mutableStateOf(node.role) }
    var status by remember(node.id) { mutableStateOf(node.status) }
    var notes by remember(node.id) { mutableStateOf(node.notes) }
    var colorHex by remember(node.id) { mutableStateOf(node.color) }
    var singleProbing by remember(node.id) { mutableStateOf(false) }
    var probeFeedback by remember(node.id) { mutableStateOf("") }
    var probeFeedbackOnline by remember(node.id) { mutableStateOf<Boolean?>(null) }
    var pendingProbeResult by remember(node.id) { mutableStateOf<ProbeResult?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("编辑设备", color = colors.textPrimary)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("设备类型", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (spec in DEVICE_TYPES) {
                        FilterChip(
                            selected = deviceType == spec.id,
                            onClick = { deviceType = spec.id },
                            label = { Text(spec.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accentSoft,
                                selectedLabelColor = colors.accent,
                            ),
                        )
                    }
                }
                OutlinedTextField(
                    value = ip,
                    onValueChange = {
                        ip = it
                        pendingProbeResult = null
                    },
                    label = { Text("IP 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !singleProbing && ip.trim().isNotEmpty(),
                        onClick = {
                            val targetIp = ip.trim()
                            singleProbing = true
                            probeFeedback = "检测中…"
                            probeFeedbackOnline = null
                            pendingProbeResult = null
                            scope.launch {
                                val res = LanScanner.probeSingleDevice(targetIp, context)
                                singleProbing = false
                                probeFeedbackOnline = res.online
                                pendingProbeResult = res
                                val nextStatus = when {
                                    !res.online -> "offline"
                                    res.latencyMs > 120 -> "warn"
                                    else -> "online"
                                }
                                status = nextStatus
                                val svcs = LanScanner.mapPortsToServices(res.openPorts)
                                probeFeedback = if (res.online) {
                                    when {
                                        svcs.isNotEmpty() -> "在线 · ${res.latencyMs}ms · ${svcs.take(4).joinToString(" · ")}"
                                        res.openPorts.isNotEmpty() -> "在线 · ${res.latencyMs}ms · 端口 ${res.openPorts.take(5).joinToString(", ")}"
                                        else -> "在线 · ${res.latencyMs}ms"
                                    }
                                } else {
                                    "离线"
                                }
                            }
                        },
                    ) {
                        Text(if (singleProbing) "检测中…" else "测试连通")
                    }
                    if (probeFeedback.isNotEmpty()) {
                        Text(
                            text = probeFeedback,
                            style = MaterialTheme.typography.bodySmall,
                            color = when (probeFeedbackOnline) {
                                true -> colors.success
                                false -> colors.danger
                                null -> colors.textSecondary
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                OutlinedTextField(
                    value = mac,
                    onValueChange = { mac = it },
                    label = { Text("MAC 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = role,
                    onValueChange = { role = it },
                    label = { Text("角色 / 用途") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("状态", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (st in listOf("online", "warn", "offline", "none")) {
                        FilterChip(
                            selected = status == st,
                            onClick = { status = st },
                            label = { Text(statusLabel(st)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("备注") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                MorandiColorRow(
                    selectedHex = colorHex,
                    onSelectHex = { colorHex = it },
                )
                if (canManageMounts) {
                    NodeMountedNotesSection(
                        mountedNotes = mountedNotes,
                        onOpenNote = onOpenMountedNote,
                        onUnmountNote = onUnmountNote,
                        onAddMountClick = onAddMountClick,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onStartLink, modifier = Modifier.weight(1f)) {
                        Text("发起连线")
                    }
                    OutlinedButton(onClick = onDuplicate, modifier = Modifier.weight(1f)) {
                        Text("复制")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanIp = ip.trim()
                    val pending = pendingProbeResult
                    if (pending != null && cleanIp == pending.ip) {
                        onProbeResult(cleanIp, pending)
                    }
                    onSave(
                        node.copy(
                            name = name.trim().ifBlank { deviceTypeLabel(deviceType) },
                            deviceType = deviceType,
                            ip = cleanIp,
                            mac = mac.trim(),
                            role = role.trim(),
                            status = status,
                            notes = notes.trim(),
                            color = colorHex,
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("保存", color = colors.onAccent)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = colors.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LinkEditDialog(
    link: TopologyLink,
    fromName: String,
    toName: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TopologyLink) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var fromId by remember(link.id) { mutableStateOf(link.from) }
    var toId by remember(link.id) { mutableStateOf(link.to) }
    var fromPort by remember(link.id) { mutableStateOf(link.fromPort.ifBlank { "auto" }) }
    var toPort by remember(link.id) { mutableStateOf(link.toPort.ifBlank { "auto" }) }
    var label by remember(link.id) { mutableStateOf(link.label) }
    var bandwidth by remember(link.id) { mutableStateOf(link.bandwidth) }
    var vlan by remember(link.id) { mutableStateOf(link.vlan) }
    var style by remember(link.id) { mutableStateOf(link.style) }
    var dashed by remember(link.id) { mutableStateOf(link.dashed) }
    var colorHex by remember(link.id) { mutableStateOf(link.color) }

    val displayFrom = if (fromId == link.from) fromName else toName
    val displayTo = if (toId == link.to) toName else fromName

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("编辑连线", color = colors.textPrimary)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "$displayFrom → $displayTo",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val oldFrom = fromId
                            val oldPort = fromPort
                            fromId = toId
                            fromPort = toPort
                            toId = oldFrom
                            toPort = oldPort
                        },
                    ) {
                        Text("调换方向", color = colors.accent)
                    }
                }
                Text("起点端口", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for ((portId, portName) in PORT_OPTIONS) {
                        FilterChip(
                            selected = fromPort == portId,
                            onClick = { fromPort = portId },
                            label = { Text(portName) },
                        )
                    }
                }
                Text("终点端口", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for ((portId, portName) in PORT_OPTIONS) {
                        FilterChip(
                            selected = toPort == portId,
                            onClick = { toPort = portId },
                            label = { Text(portName) },
                        )
                    }
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("标签") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = bandwidth,
                    onValueChange = { bandwidth = it },
                    label = { Text("带宽") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (bw in listOf("1G", "2.5G", "10G")) {
                        FilterChip(
                            selected = bandwidth == bw,
                            onClick = { bandwidth = bw },
                            label = { Text(bw) },
                        )
                    }
                }
                OutlinedTextField(
                    value = vlan,
                    onValueChange = { vlan = it },
                    label = { Text("VLAN") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = style != "straight" && style != "curved",
                        onClick = { style = "orthogonal" },
                        label = { Text("折线") },
                    )
                    FilterChip(
                        selected = style == "curved",
                        onClick = { style = "curved" },
                        label = { Text("曲线") },
                    )
                    FilterChip(
                        selected = style == "straight",
                        onClick = { style = "straight" },
                        label = { Text("直线") },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("虚线", color = colors.textPrimary)
                    Switch(checked = dashed, onCheckedChange = { dashed = it })
                }
                MorandiColorRow(
                    selectedHex = colorHex,
                    onSelectHex = { colorHex = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        link.copy(
                            from = fromId,
                            fromPort = fromPort,
                            to = toId,
                            toPort = toPort,
                            label = label.trim(),
                            bandwidth = bandwidth.trim(),
                            vlan = vlan.trim(),
                            style = style,
                            dashed = dashed,
                            color = colorHex,
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("保存", color = colors.onAccent)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = colors.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        },
    )
}

@Composable
internal fun GroupEditDialog(
    group: TopologyGroup,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (TopologyGroup) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var title by remember(group.id) { mutableStateOf(group.title) }
    var subnet by remember(group.id) { mutableStateOf(group.subnet) }
    var widthStr by remember(group.id) { mutableStateOf(group.w.toInt().toString()) }
    var heightStr by remember(group.id) { mutableStateOf(group.h.toInt().toString()) }
    var colorHex by remember(group.id) { mutableStateOf(group.color) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("编辑分组", color = colors.textPrimary)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("分组名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subnet,
                    onValueChange = { subnet = it },
                    label = { Text("子网 CIDR") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = widthStr,
                        onValueChange = { widthStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("宽") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = heightStr,
                        onValueChange = { heightStr = it.filter { ch -> ch.isDigit() } },
                        label = { Text("高") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                MorandiColorRow(
                    selectedHex = colorHex,
                    onSelectHex = { colorHex = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val w = widthStr.toDoubleOrNull()?.coerceIn(160.0, 2000.0) ?: group.w
                    val h = heightStr.toDoubleOrNull()?.coerceIn(120.0, 2000.0) ?: group.h
                    onSave(
                        group.copy(
                            title = title.trim().ifBlank { "未命名分组" },
                            subnet = subnet.trim(),
                            w = w,
                            h = h,
                            color = colorHex,
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("保存", color = colors.onAccent)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDelete) {
                    Text("删除", color = colors.danger)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewLinkDialog(
    nodes: List<TopologyNode>,
    onDismiss: () -> Unit,
    onCreate: (TopologyNode, String, TopologyNode, String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var fromId by remember { mutableStateOf(nodes.firstOrNull()?.id.orEmpty()) }
    var toId by remember { mutableStateOf(nodes.getOrNull(1)?.id.orEmpty()) }
    var fromPort by remember { mutableStateOf("auto") }
    var toPort by remember { mutableStateOf("auto") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
            Text("新建连线", color = colors.textPrimary)
        },
        text = {
            if (nodes.size < 2) {
                Text("至少需要 2 台设备才能建立连线", color = colors.textSecondary)
            } else {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("起点设备", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (n in nodes) {
                            FilterChip(
                                selected = fromId == n.id,
                                onClick = { fromId = n.id },
                                label = { Text(n.name.ifBlank { n.id }) },
                            )
                        }
                    }
                    Text("起点端口", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for ((pid, pname) in PORT_OPTIONS) {
                            FilterChip(
                                selected = fromPort == pid,
                                onClick = { fromPort = pid },
                                label = { Text(pname) },
                            )
                        }
                    }
                    Text("终点设备", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (n in nodes) {
                            FilterChip(
                                selected = toId == n.id,
                                onClick = { toId = n.id },
                                label = { Text(n.name.ifBlank { n.id }) },
                            )
                        }
                    }
                    Text("终点端口", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for ((pid, pname) in PORT_OPTIONS) {
                            FilterChip(
                                selected = toPort == pid,
                                onClick = { toPort = pid },
                                label = { Text(pname) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val fromNode = nodes.firstOrNull { it.id == fromId }
            val toNode = nodes.firstOrNull { it.id == toId }
            Button(
                enabled = fromNode != null && toNode != null && fromNode.id != toNode.id,
                onClick = {
                    if (fromNode != null && toNode != null) {
                        onCreate(fromNode, fromPort, toNode, toPort)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("创建", color = colors.onAccent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}
