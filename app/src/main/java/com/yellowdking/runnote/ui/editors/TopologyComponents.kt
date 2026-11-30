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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.launch


internal data class DeviceTypeSpec(
    val id: String,
    val label: String,
    val defaultRole: String,
    val defaultColor: String,
)

internal val DEVICE_TYPES = listOf(
    DeviceTypeSpec("router", "路由器", "网关", "#4B8B78"),
    DeviceTypeSpec("switch", "交换机", "核心交换", "#4E7FA8"),
    DeviceTypeSpec("firewall", "防火墙", "安全网关", "#C75D57"),
    DeviceTypeSpec("server", "服务器", "应用服务", "#8772A8"),
    DeviceTypeSpec("nas", "NAS", "存储备份", "#4E7FA8"),
    DeviceTypeSpec("ap", "无线AP", "无线覆盖", "#6C9A5E"),
    DeviceTypeSpec("pc", "电脑", "工作站", "#2B3530"),
    DeviceTypeSpec("phone", "手机", "移动终端", "#C88A52"),
    DeviceTypeSpec("iot", "物联网", "智能设备", "#8F9994"),
    DeviceTypeSpec("cloud", "外网", "互联网", "#4D7FA8"),
)

internal fun deviceTypeLabel(type: String): String =
    DEVICE_TYPES.firstOrNull { it.id == type }?.label ?: "设备"

internal fun deviceTypeSpec(type: String): DeviceTypeSpec =
    DEVICE_TYPES.firstOrNull { it.id == type } ?: DEVICE_TYPES[6]

internal fun statusLabel(status: String): String = when (status) {
    "warn" -> "告警"
    "offline" -> "离线"
    else -> "在线"
}


internal data class TopologyTemplate(
    val id: String,
    val title: String,
    val subtitle: String,
    val groups: List<TopologyGroup>,
    val nodes: List<TopologyNode>,
    val links: List<TopologyLink>,
)


internal const val CARD_W_WORLD = 168f
internal const val CARD_H_WORLD = 78f
internal const val GROUP_HEADER_WORLD = 28f
internal const val GROUP_RESIZE_HANDLE_WORLD = 26f
internal const val GRID_STEP_WORLD = 16.0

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
        title = { Text("添加设备", color = colors.textPrimary) },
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
    onImport: (LanSubnetInfo, List<LanDevice>) -> Unit,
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
        val outcome = LanScanner.scanSubnet(target) { done, total ->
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
            Text(
                text = subnet?.let { "局域网扫描 (${it.cidr})" } ?: "局域网扫描",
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
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(240.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(found, key = { it.ip }) { dev ->
                                val isChecked = checkedIps[dev.ip] ?: true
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
                                            Text(
                                                text = dev.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${dev.ip} · ${deviceTypeLabel(dev.deviceType)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (dev.openPorts.isNotEmpty()) {
                                                Text(
                                                    text = "端口 ${dev.openPorts.take(6).joinToString(" · ")}",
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
                        onImport(activeSubnet, selectedList)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
            ) {
                Text("导入画布", color = colors.onAccent)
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
        title = { Text("状态检测", color = colors.textPrimary) },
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
                                            Text(
                                                text = "端口 ${res.openPorts.take(6).joinToString(" · ")}",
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
        title = { Text("网络模板", color = colors.textPrimary) },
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

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("编辑设备", color = colors.textPrimary) },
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
                    onValueChange = { ip = it },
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
                            scope.launch {
                                val res = LanScanner.probeSingleDevice(targetIp, context)
                                singleProbing = false
                                probeFeedbackOnline = res.online
                                val nextStatus = when {
                                    !res.online -> "offline"
                                    res.latencyMs > 120 -> "warn"
                                    else -> "online"
                                }
                                status = nextStatus
                                onProbeResult(targetIp, res)
                                probeFeedback = if (res.online) {
                                    if (res.openPorts.isNotEmpty()) {
                                        "在线 · ${res.latencyMs}ms · 端口 ${res.openPorts.take(5).joinToString(", ")}"
                                    } else {
                                        "在线 · ${res.latencyMs}ms"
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (st in listOf("online", "warn", "offline")) {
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
                    onSave(
                        node.copy(
                            name = name.trim().ifBlank { deviceTypeLabel(deviceType) },
                            deviceType = deviceType,
                            ip = ip.trim(),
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
    var label by remember(link.id) { mutableStateOf(link.label) }
    var bandwidth by remember(link.id) { mutableStateOf(link.bandwidth) }
    var vlan by remember(link.id) { mutableStateOf(link.vlan) }
    var style by remember(link.id) { mutableStateOf(link.style) }
    var dashed by remember(link.id) { mutableStateOf(link.dashed) }
    var colorHex by remember(link.id) { mutableStateOf(link.color) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("编辑连线", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("$fromName ↔ $toName", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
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
                        selected = style != "straight",
                        onClick = { style = "orthogonal" },
                        label = { Text("折线") },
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
        title = { Text("编辑分组", color = colors.textPrimary) },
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
    onCreate: (TopologyNode, TopologyNode) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var fromId by remember { mutableStateOf(nodes.firstOrNull()?.id.orEmpty()) }
    var toId by remember { mutableStateOf(nodes.getOrNull(1)?.id.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = { Text("新建连线", color = colors.textPrimary) },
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
                        onCreate(fromNode, toNode)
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

internal fun DrawScope.drawDeviceVectorIcon(
    deviceType: String,
    center: Offset,
    sizePx: Float,
    color: Color,
    strokeW: Float,
) {
    val half = sizePx / 2f
    val st = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (deviceType) {
        "router" -> {
            val boxH = sizePx * 0.42f
            val boxTop = center.y + half * 0.15f
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half, boxTop),
                size = Size(sizePx, boxH),
                cornerRadius = CornerRadius(sizePx * 0.14f, sizePx * 0.14f),
                style = st,
            )
            drawLine(color, Offset(center.x - half * 0.45f, boxTop), Offset(center.x - half * 0.65f, center.y - half * 0.8f), strokeW)
            drawLine(color, Offset(center.x + half * 0.45f, boxTop), Offset(center.x + half * 0.65f, center.y - half * 0.8f), strokeW)
            drawCircle(color, radius = strokeW * 0.7f, center = Offset(center.x - half * 0.45f, boxTop + boxH / 2f))
            drawCircle(color, radius = strokeW * 0.7f, center = Offset(center.x, boxTop + boxH / 2f))
        }
        "switch" -> {
            val boxH = sizePx * 0.56f
            val top = center.y - boxH / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half, top),
                size = Size(sizePx, boxH),
                cornerRadius = CornerRadius(sizePx * 0.12f, sizePx * 0.12f),
                style = st,
            )
            val portSize = sizePx * 0.14f
            for (i in -1..1) {
                drawRect(
                    color = color,
                    topLeft = Offset(center.x + i * sizePx * 0.28f - portSize / 2f, center.y - portSize / 2f),
                    size = Size(portSize, portSize),
                )
            }
        }
        "firewall" -> {
            val p = Path().apply {
                moveTo(center.x, center.y - half)
                lineTo(center.x + half * 0.85f, center.y - half * 0.55f)
                lineTo(center.x + half * 0.75f, center.y + half * 0.2f)
                quadraticBezierTo(center.x + half * 0.4f, center.y + half * 0.8f, center.x, center.y + half)
                quadraticBezierTo(center.x - half * 0.4f, center.y + half * 0.8f, center.x - half * 0.75f, center.y + half * 0.2f)
                lineTo(center.x - half * 0.85f, center.y - half * 0.55f)
                close()
            }
            drawPath(p, color = color, style = st)
            drawLine(color, Offset(center.x - half * 0.45f, center.y), Offset(center.x + half * 0.45f, center.y), strokeW)
        }
        "server" -> {
            val unitH = sizePx * 0.36f
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.9f, center.y - half * 0.85f),
                size = Size(sizePx * 0.9f, unitH),
                cornerRadius = CornerRadius(sizePx * 0.1f, sizePx * 0.1f),
                style = st,
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.9f, center.y + half * 0.1f),
                size = Size(sizePx * 0.9f, unitH),
                cornerRadius = CornerRadius(sizePx * 0.1f, sizePx * 0.1f),
                style = st,
            )
            drawCircle(color, radius = strokeW * 0.65f, center = Offset(center.x - half * 0.5f, center.y - half * 0.85f + unitH / 2f))
            drawCircle(color, radius = strokeW * 0.65f, center = Offset(center.x - half * 0.5f, center.y + half * 0.1f + unitH / 2f))
        }
        "nas" -> {
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.75f, center.y - half * 0.85f),
                size = Size(sizePx * 0.75f, sizePx * 0.85f),
                cornerRadius = CornerRadius(sizePx * 0.12f, sizePx * 0.12f),
                style = st,
            )
            drawLine(color, Offset(center.x - half * 0.25f, center.y - half * 0.55f), Offset(center.x - half * 0.25f, center.y + half * 0.45f), strokeW)
            drawLine(color, Offset(center.x + half * 0.25f, center.y - half * 0.55f), Offset(center.x + half * 0.25f, center.y + half * 0.45f), strokeW)
        }
        "ap" -> {
            drawCircle(color, radius = strokeW * 1.1f, center = Offset(center.x, center.y + half * 0.45f))
            drawArc(
                color = color,
                startAngle = 215f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(center.x - half * 0.55f, center.y - half * 0.15f),
                size = Size(sizePx * 0.55f, sizePx * 0.55f),
                style = st,
            )
            drawArc(
                color = color,
                startAngle = 215f,
                sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset(center.x - half * 0.95f, center.y - half * 0.65f),
                size = Size(sizePx * 0.95f, sizePx * 0.95f),
                style = st,
            )
        }
        "phone" -> {
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.55f, center.y - half * 0.9f),
                size = Size(sizePx * 0.55f, sizePx * 0.9f),
                cornerRadius = CornerRadius(sizePx * 0.14f, sizePx * 0.14f),
                style = st,
            )
            drawLine(color, Offset(center.x - half * 0.2f, center.y + half * 0.6f), Offset(center.x + half * 0.2f, center.y + half * 0.6f), strokeW)
        }
        "iot" -> {
            val body = sizePx * 0.56f
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - body / 2f, center.y - body / 2f),
                size = Size(body, body),
                cornerRadius = CornerRadius(sizePx * 0.1f, sizePx * 0.1f),
                style = st,
            )
            drawLine(color, Offset(center.x, center.y - half), Offset(center.x, center.y - body / 2f), strokeW)
            drawLine(color, Offset(center.x, center.y + body / 2f), Offset(center.x, center.y + half), strokeW)
            drawLine(color, Offset(center.x - half, center.y), Offset(center.x - body / 2f, center.y), strokeW)
            drawLine(color, Offset(center.x + body / 2f, center.y), Offset(center.x + half, center.y), strokeW)
        }
        "cloud" -> {
            drawArc(
                color = color,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(center.x - half * 0.5f, center.y - half * 0.6f),
                size = Size(sizePx * 0.5f, sizePx * 0.5f),
                style = st,
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.9f, center.y - half * 0.1f),
                size = Size(sizePx * 0.9f, sizePx * 0.45f),
                cornerRadius = CornerRadius(sizePx * 0.22f, sizePx * 0.22f),
                style = st,
            )
        }
        else -> {
            // pc
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.9f, center.y - half * 0.75f),
                size = Size(sizePx * 0.9f, sizePx * 0.62f),
                cornerRadius = CornerRadius(sizePx * 0.1f, sizePx * 0.1f),
                style = st,
            )
            drawLine(color, Offset(center.x, center.y + half * 0.49f), Offset(center.x, center.y + half * 0.8f), strokeW)
            drawLine(color, Offset(center.x - half * 0.45f, center.y + half * 0.8f), Offset(center.x + half * 0.45f, center.y + half * 0.8f), strokeW)
        }
    }
}

internal fun buildTopologyTemplates(): List<TopologyTemplate> = listOf(
    TopologyTemplate(
        id = "tpl-home",
        title = "家庭网络",
        subtitle = "外网 + 主路由 + 无线AP + NAS + 终端",
        groups = listOf(
            TopologyGroup(id = "grp-home", title = "家庭内网", subnet = "192.168.1.0/24", x = 32.0, y = 176.0, w = 448.0, h = 256.0, color = "#4B8B78"),
        ),
        nodes = listOf(
            TopologyNode(id = "h-wan", deviceType = "cloud", name = "互联网", role = "宽带接入", status = "online", x = 176.0, y = 48.0, color = "#4D7FA8"),
            TopologyNode(id = "h-rtr", deviceType = "router", name = "主路由器", ip = "192.168.1.1", role = "网关", status = "online", x = 176.0, y = 208.0, color = "#4B8B78"),
            TopologyNode(id = "h-ap", deviceType = "ap", name = "客厅 AP", ip = "192.168.1.2", role = "无线覆盖", status = "online", x = 64.0, y = 328.0, color = "#6C9A5E"),
            TopologyNode(id = "h-nas", deviceType = "nas", name = "家庭 NAS", ip = "192.168.1.10", role = "存储备份", status = "online", x = 288.0, y = 328.0, color = "#4E7FA8"),
        ),
        links = listOf(
            TopologyLink(id = "hl-1", from = "h-wan", fromPort = "bottom", to = "h-rtr", toPort = "top", bandwidth = "1G", color = "#4D7FA8"),
            TopologyLink(id = "hl-2", from = "h-rtr", fromPort = "bottom", to = "h-ap", toPort = "top", bandwidth = "1G", color = "#6C9A5E"),
            TopologyLink(id = "hl-3", from = "h-rtr", fromPort = "bottom", to = "h-nas", toPort = "top", bandwidth = "2.5G", color = "#4E7FA8"),
        ),
    ),
    TopologyTemplate(
        id = "tpl-sidecar",
        title = "旁路由架构",
        subtitle = "主路由 + 旁路网关 + 交换机 + NAS",
        groups = listOf(
            TopologyGroup(id = "grp-side", title = "核心网段", subnet = "10.0.0.0/24", x = 32.0, y = 160.0, w = 464.0, h = 272.0, color = "#4E7FA8"),
        ),
        nodes = listOf(
            TopologyNode(id = "s-wan", deviceType = "cloud", name = "外网", role = "光纤", status = "online", x = 176.0, y = 32.0, color = "#4D7FA8"),
            TopologyNode(id = "s-main", deviceType = "router", name = "主路由", ip = "10.0.0.1", role = "拨号", status = "online", x = 64.0, y = 192.0, color = "#4B8B78"),
            TopologyNode(id = "s-side", deviceType = "server", name = "旁路由", ip = "10.0.0.2", role = "旁路网关", status = "online", x = 288.0, y = 192.0, color = "#8772A8"),
            TopologyNode(id = "s-sw", deviceType = "switch", name = "核心交换机", ip = "10.0.0.3", role = "2.5G 交换", status = "online", x = 64.0, y = 320.0, color = "#4E7FA8"),
            TopologyNode(id = "s-nas", deviceType = "nas", name = "NAS 存储", ip = "10.0.0.10", role = "存储", status = "online", x = 288.0, y = 320.0, color = "#4E7FA8"),
        ),
        links = listOf(
            TopologyLink(id = "sl-1", from = "s-wan", fromPort = "bottom", to = "s-main", toPort = "top", bandwidth = "1G", color = "#4D7FA8"),
            TopologyLink(id = "sl-2", from = "s-main", fromPort = "right", to = "s-side", toPort = "left", bandwidth = "2.5G", dashed = true, color = "#8772A8"),
            TopologyLink(id = "sl-3", from = "s-main", fromPort = "bottom", to = "s-sw", toPort = "top", bandwidth = "2.5G", color = "#4B8B78"),
            TopologyLink(id = "sl-4", from = "s-sw", fromPort = "right", to = "s-nas", toPort = "left", bandwidth = "10G", color = "#4E7FA8"),
        ),
    ),
    TopologyTemplate(
        id = "tpl-office",
        title = "小型办公网",
        subtitle = "防火墙 + 交换机 + 服务器 + 无线AP + 终端",
        groups = listOf(
            TopologyGroup(id = "grp-off", title = "办公内网", subnet = "172.16.10.0/24", x = 32.0, y = 160.0, w = 464.0, h = 272.0, color = "#4B8B78"),
        ),
        nodes = listOf(
            TopologyNode(id = "o-fw", deviceType = "firewall", name = "出口防火墙", ip = "172.16.10.1", role = "安全网关", status = "online", x = 176.0, y = 32.0, color = "#C75D57"),
            TopologyNode(id = "o-sw", deviceType = "switch", name = "汇聚交换机", ip = "172.16.10.2", role = "核心交换", status = "online", x = 176.0, y = 192.0, color = "#4E7FA8"),
            TopologyNode(id = "o-srv", deviceType = "server", name = "业务服务器", ip = "172.16.10.20", role = "内网服务", status = "online", x = 64.0, y = 320.0, color = "#8772A8"),
            TopologyNode(id = "o-ap", deviceType = "ap", name = "办公 AP", ip = "172.16.10.30", role = "无线接入", status = "online", x = 288.0, y = 320.0, color = "#6C9A5E"),
        ),
        links = listOf(
            TopologyLink(id = "ol-1", from = "o-fw", fromPort = "bottom", to = "o-sw", toPort = "top", bandwidth = "10G", color = "#C75D57"),
            TopologyLink(id = "ol-2", from = "o-sw", fromPort = "bottom", to = "o-srv", toPort = "top", bandwidth = "10G", color = "#8772A8"),
            TopologyLink(id = "ol-3", from = "o-sw", fromPort = "bottom", to = "o-ap", toPort = "top", bandwidth = "2.5G", color = "#6C9A5E"),
        ),
    ),
)

internal fun hitTestNode(nodes: List<TopologyNode>, wx: Float, wy: Float): TopologyNode? {
    for (i in nodes.indices.reversed()) {
        val n = nodes[i]
        val nx = n.x.toFloat()
        val ny = n.y.toFloat()
        if (wx in nx..(nx + CARD_W_WORLD) && wy in ny..(ny + CARD_H_WORLD)) {
            return n
        }
    }
    return null
}

internal fun hitTestGroupHeader(groups: List<TopologyGroup>, wx: Float, wy: Float): TopologyGroup? {
    for (i in groups.indices.reversed()) {
        val g = groups[i]
        val gx = g.x.toFloat()
        val gy = g.y.toFloat()
        val gw = g.w.toFloat()
        if (wx in gx..(gx + gw) && wy in gy..(gy + GROUP_HEADER_WORLD)) {
            return g
        }
    }
    return null
}

internal fun hitTestGroupResizeHandle(g: TopologyGroup, wx: Float, wy: Float): Boolean {
    val rx = (g.x + g.w).toFloat()
    val ry = (g.y + g.h).toFloat()
    return wx in (rx - GROUP_RESIZE_HANDLE_WORLD)..(rx + 8f) &&
        wy in (ry - GROUP_RESIZE_HANDLE_WORLD)..(ry + 8f)
}

internal fun hitTestGroup(groups: List<TopologyGroup>, wx: Float, wy: Float): TopologyGroup? {
    for (i in groups.indices.reversed()) {
        val g = groups[i]
        val gx = g.x.toFloat()
        val gy = g.y.toFloat()
        val gw = g.w.toFloat()
        val gh = g.h.toFloat()
        if (wx in gx..(gx + gw) && wy in gy..(gy + gh)) {
            return g
        }
    }
    return null
}

internal fun hitTestLink(
    links: List<TopologyLink>,
    nodes: List<TopologyNode>,
    wx: Float,
    wy: Float,
): TopologyLink? {
    val tapPoint = Offset(wx, wy)
    val threshold = 14f
    for (i in links.indices.reversed()) {
        val link = links[i]
        val fromNode = nodes.firstOrNull { it.id == link.from }
        val toNode = nodes.firstOrNull { it.id == link.to }
        if (fromNode != null && toNode != null) {
            val p1 = portOffsetWorld(fromNode, link.fromPort)
            val p2 = portOffsetWorld(toNode, link.toPort)
            val pts = buildLinkPoints(p1, p2, link.fromPort, link.toPort, link.style)
            for (j in 0 until pts.size - 1) {
                if (pointToSegmentDist(tapPoint, pts[j], pts[j + 1]) <= threshold) {
                    return link
                }
            }
        }
    }
    return null
}

internal fun pointToSegmentDist(p: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 0.0001f) return hypot(p.x - a.x, p.y - a.y)
    val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = a.x + t * dx
    val projY = a.y + t * dy
    return hypot(p.x - projX, p.y - projY)
}

internal fun chooseBestPorts(from: TopologyNode, to: TopologyNode): Pair<String, String> {
    val dx = to.x - from.x
    val dy = to.y - from.y
    return if (abs(dx) >= abs(dy)) {
        if (dx >= 0.0) "right" to "left" else "left" to "right"
    } else {
        if (dy >= 0.0) "bottom" to "top" else "top" to "bottom"
    }
}

internal fun portOffsetWorld(node: TopologyNode, port: String): Offset {
    val nx = node.x.toFloat()
    val ny = node.y.toFloat()
    return when (port) {
        "top" -> Offset(nx + CARD_W_WORLD / 2f, ny)
        "bottom" -> Offset(nx + CARD_W_WORLD / 2f, ny + CARD_H_WORLD)
        "left" -> Offset(nx, ny + CARD_H_WORLD / 2f)
        else -> Offset(nx + CARD_W_WORLD, ny + CARD_H_WORLD / 2f)
    }
}

internal fun portOffsetPx(node: TopologyNode, port: String, scale: Float, panPx: Offset): Offset {
    val w = portOffsetWorld(node, port)
    return Offset(w.x * scale + panPx.x, w.y * scale + panPx.y)
}

internal fun buildLinkPoints(
    p1: Offset,
    p2: Offset,
    fromPort: String,
    toPort: String,
    style: String,
): List<Offset> {
    if (style == "straight") return listOf(p1, p2)
    val fromHoriz = fromPort == "left" || fromPort == "right"
    val toHoriz = toPort == "left" || toPort == "right"
    return when {
        fromHoriz && toHoriz -> {
            val midX = (p1.x + p2.x) / 2f
            listOf(p1, Offset(midX, p1.y), Offset(midX, p2.y), p2)
        }
        !fromHoriz && !toHoriz -> {
            val midY = (p1.y + p2.y) / 2f
            listOf(p1, Offset(p1.x, midY), Offset(p2.x, midY), p2)
        }
        fromHoriz -> listOf(p1, Offset(p2.x, p1.y), p2)
        else -> listOf(p1, Offset(p1.x, p2.y), p2)
    }
}

internal fun polylineMidpoint(pts: List<Offset>): Offset {
    if (pts.isEmpty()) return Offset.Zero
    if (pts.size == 1) return pts[0]
    var totalLen = 0f
    for (i in 0 until pts.size - 1) {
        totalLen += hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y)
    }
    var target = totalLen / 2f
    for (i in 0 until pts.size - 1) {
        val segLen = hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y)
        if (segLen >= target && segLen > 0f) {
            val ratio = target / segLen
            return Offset(
                x = pts[i].x + (pts[i + 1].x - pts[i].x) * ratio,
                y = pts[i].y + (pts[i + 1].y - pts[i].y) * ratio,
            )
        }
        target -= segLen
    }
    return pts.last()
}

@Composable
internal fun TopologyListView(
    nodes: List<TopologyNode>,
    links: List<TopologyLink>,
    groups: List<TopologyGroup>,
    liveLatencies: Map<String, ProbeResult>,
    listTab: String,
    onSelectTab: (String) -> Unit,
    onEditNode: (TopologyNode) -> Unit,
    onEditLink: (TopologyLink) -> Unit,
    onEditGroup: (TopologyGroup) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp),
    ) {
        PillToggleGroup(
            options = listOf(
                "nodes" to "设备 (${nodes.size})",
                "links" to "连线 (${links.size})",
                "groups" to "分组 (${groups.size})",
            ),
            selectedKey = listTab,
            onSelect = { onSelectTab(it) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (listTab) {
                "nodes" -> {
                    items(nodes, key = { it.id }) { n ->
                        val nColor = parseHexColor(n.color, colors.accent)
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = colors.bgSurface,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.card))
                                .clickable { onEditNode(n) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .background(nColor.copy(alpha = 0.12f), RoundedCornerShape(RunNoteRadii.xs)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Canvas(modifier = Modifier.size(20.dp)) {
                                        drawDeviceVectorIcon(
                                            deviceType = n.deviceType,
                                            center = Offset(size.width / 2f, size.height / 2f),
                                            sizePx = size.minDimension * 0.8f,
                                            color = nColor,
                                            strokeW = 1.6f * density,
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = n.name.ifBlank { deviceTypeLabel(n.deviceType) },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = listOf(deviceTypeLabel(n.deviceType), n.ip, n.role)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                val probe = liveLatencies[n.ip.trim()]
                                if (probe != null) {
                                    Text(
                                        text = if (probe.online) "${probe.latencyMs}ms" else "离线",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (probe.online) colors.success else colors.danger,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(
                                            color = when (n.status) {
                                                "warn" -> colors.amber
                                                "offline" -> colors.danger
                                                else -> colors.success
                                            },
                                            shape = CircleShape,
                                        ),
                                )
                            }
                        }
                    }
                }
                "links" -> {
                    items(links, key = { it.id }) { l ->
                        val fromName = nodes.firstOrNull { it.id == l.from }?.name ?: l.from
                        val toName = nodes.firstOrNull { it.id == l.to }?.name ?: l.to
                        val lColor = parseHexColor(l.color, colors.accent)
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = colors.bgSurface,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.card))
                                .clickable { onEditLink(l) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(lColor, CircleShape),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "$fromName ↔ $toName",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta = listOfNotNull(
                                        l.label,
                                        l.bandwidth,
                                        l.vlan.takeIf { it.isNotBlank() }?.let { "VLAN $it" },
                                        if (l.style == "straight") "直线" else "折线",
                                    ).filter { it.isNotBlank() }.joinToString(" · ")
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    items(groups, key = { it.id }) { g ->
                        val gColor = parseHexColor(g.color, colors.accent)
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = colors.bgSurface,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.card))
                                .clickable { onEditGroup(g) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(gColor, CircleShape),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = g.title.ifBlank { "未命名分组" },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                    )
                                    val sub = listOf(g.subnet, "${g.w.toInt()}×${g.h.toInt()}")
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · ")
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

internal fun hierarchyTier(deviceType: String): Int = when (deviceType) {
    "cloud" -> 0
    "firewall", "router" -> 1
    "switch", "ap" -> 2
    else -> 3
}
