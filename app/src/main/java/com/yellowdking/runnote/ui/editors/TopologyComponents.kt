package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.yellowdking.runnote.data.LanScanner
import com.yellowdking.runnote.data.ProbeResult
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal data class DeviceTypeSpec(
    val id: String,
    val label: String,
    val defaultRole: String,
    val defaultColor: String,
)

internal val DEVICE_TYPES = listOf(
    DeviceTypeSpec("cloud", "外网", "互联网", "#4D7FA8"),
    DeviceTypeSpec("modem", "光猫", "宽带接入", "#6C9A5E"),
    DeviceTypeSpec("router", "路由器", "网关", "#4B8B78"),
    DeviceTypeSpec("switch", "交换机", "核心交换", "#4E7FA8"),
    DeviceTypeSpec("firewall", "防火墙", "安全网关", "#C75D57"),
    DeviceTypeSpec("server", "服务器", "应用服务", "#8772A8"),
    DeviceTypeSpec("nas", "NAS", "存储备份", "#4E7FA8"),
    DeviceTypeSpec("ap", "无线AP", "无线覆盖", "#6C9A5E"),
    DeviceTypeSpec("pc", "电脑", "工作站", "#2B3530"),
    DeviceTypeSpec("phone", "手机", "移动终端", "#C88A52"),
    DeviceTypeSpec("printer", "打印机", "网络打印", "#8F9994"),
    DeviceTypeSpec("iot", "物联网", "智能设备", "#8F9994"),
)

internal fun deviceTypeLabel(type: String): String =
    DEVICE_TYPES.firstOrNull { it.id == type }?.label ?: "设备"

internal fun deviceTypeSpec(type: String): DeviceTypeSpec =
    DEVICE_TYPES.firstOrNull { it.id == type }
        ?: DEVICE_TYPES.firstOrNull { it.id == "pc" }
        ?: DEVICE_TYPES.first()

internal fun statusLabel(status: String): String = when (status) {
    "warn" -> "告警"
    "offline" -> "离线"
    "none" -> "无"
    else -> "在线"
}

internal val PORT_OPTIONS = listOf(
    "auto" to "自动",
    "top" to "上",
    "right" to "右",
    "bottom" to "下",
    "left" to "左",
)

internal fun portLabel(port: String): String =
    PORT_OPTIONS.firstOrNull { it.first == port }?.second ?: "自动"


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
        "modem" -> {
            val boxH = sizePx * 0.44f
            val boxTop = center.y + half * 0.1f
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.85f, boxTop),
                size = Size(sizePx * 0.85f, boxH),
                cornerRadius = CornerRadius(sizePx * 0.14f, sizePx * 0.14f),
                style = st,
            )
            drawLine(color, Offset(center.x + half * 0.45f, boxTop), Offset(center.x + half * 0.45f, center.y - half * 0.65f), strokeW)
            drawCircle(color, radius = strokeW * 0.8f, center = Offset(center.x + half * 0.45f, center.y - half * 0.72f))
            drawCircle(color, radius = strokeW * 0.65f, center = Offset(center.x - half * 0.4f, boxTop + boxH / 2f))
            drawCircle(color, radius = strokeW * 0.65f, center = Offset(center.x - half * 0.05f, boxTop + boxH / 2f))
        }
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
        "printer" -> {
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.52f, center.y - half * 0.88f),
                size = Size(sizePx * 0.52f, sizePx * 0.28f),
                cornerRadius = CornerRadius(sizePx * 0.08f, sizePx * 0.08f),
                style = st,
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.9f, center.y - half * 0.34f),
                size = Size(sizePx * 0.9f, sizePx * 0.44f),
                cornerRadius = CornerRadius(sizePx * 0.12f, sizePx * 0.12f),
                style = st,
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(center.x - half * 0.52f, center.y + half * 0.24f),
                size = Size(sizePx * 0.52f, sizePx * 0.34f),
                cornerRadius = CornerRadius(sizePx * 0.08f, sizePx * 0.08f),
                style = st,
            )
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

private val VALID_PORT_SET = setOf("top", "right", "bottom", "left")

internal data class LinkGeometry(
    val points: List<Offset>,
    val control1: Offset? = null,
    val control2: Offset? = null,
    val isCurved: Boolean = false,
    val midpoint: Offset = Offset.Zero,
)

internal fun hitTestNode(
    nodes: List<TopologyNode>,
    wx: Float,
    wy: Float,
    zoom: Float = 1f,
): TopologyNode? {
    val pad = (6f / zoom.coerceAtLeast(0.35f)).coerceIn(0f, 16f)
    for (i in nodes.indices.reversed()) {
        val n = nodes[i]
        val nx = n.x.toFloat()
        val ny = n.y.toFloat()
        if (wx in (nx - pad)..(nx + CARD_W_WORLD + pad) && wy in (ny - pad)..(ny + CARD_H_WORLD + pad)) {
            return n
        }
    }
    return null
}

internal fun hitTestPort(
    node: TopologyNode,
    wx: Float,
    wy: Float,
    zoom: Float = 1f,
): String? {
    val radius = (14f / zoom.coerceAtLeast(0.35f)).coerceIn(8f, 28f)
    var bestPort: String? = null
    var bestDist = radius
    for (p in listOf("top", "right", "bottom", "left")) {
        val pt = portOffsetWorld(node, p)
        val dist = hypot(wx - pt.x, wy - pt.y)
        if (dist <= bestDist) {
            bestDist = dist
            bestPort = p
        }
    }
    return bestPort
}

internal fun hitTestGroupHeader(
    groups: List<TopologyGroup>,
    wx: Float,
    wy: Float,
    zoom: Float = 1f,
): TopologyGroup? {
    val padY = (6f / zoom.coerceAtLeast(0.35f)).coerceIn(0f, 14f)
    for (i in groups.indices.reversed()) {
        val g = groups[i]
        val gx = g.x.toFloat()
        val gy = g.y.toFloat()
        val gw = g.w.toFloat()
        if (wx in gx..(gx + gw) && wy in (gy - padY * 0.5f)..(gy + GROUP_HEADER_WORLD + padY)) {
            return g
        }
    }
    return null
}

internal fun hitTestGroupResizeHandle(
    g: TopologyGroup,
    wx: Float,
    wy: Float,
    zoom: Float = 1f,
): Boolean {
    val rx = (g.x + g.w).toFloat()
    val ry = (g.y + g.h).toFloat()
    val handleSize = (GROUP_RESIZE_HANDLE_WORLD / zoom.coerceAtLeast(0.45f)).coerceIn(22f, 44f)
    val extraOut = (8f / zoom.coerceAtLeast(0.45f)).coerceIn(8f, 18f)
    return wx in (rx - handleSize)..(rx + extraOut) &&
        wy in (ry - handleSize)..(ry + extraOut)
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

internal fun linkBadgeLabel(link: TopologyLink): String =
    listOfNotNull(
        link.label.takeIf { it.isNotBlank() },
        link.bandwidth.takeIf { it.isNotBlank() },
        link.vlan.takeIf { it.isNotBlank() }?.let { "VLAN $it" },
    ).joinToString(" · ")

internal fun hitTestLink(
    links: List<TopologyLink>,
    nodes: List<TopologyNode>,
    wx: Float,
    wy: Float,
    zoom: Float = 1f,
): TopologyLink? {
    val tapPoint = Offset(wx, wy)
    val threshold = (14f / zoom.coerceAtLeast(0.35f)).coerceIn(9f, 34f)
    for (i in links.indices.reversed()) {
        val link = links[i]
        val fromNode = nodes.firstOrNull { it.id == link.from }
        val toNode = nodes.firstOrNull { it.id == link.to }
        if (fromNode != null && toNode != null) {
            val (fp, tp) = resolveAutoPorts(fromNode, link.fromPort, toNode, link.toPort)
            val p1 = portOffsetWorld(fromNode, fp)
            val p2 = portOffsetWorld(toNode, tp)
            val geom = buildLinkGeometryWorld(p1, fp, p2, tp, link.style)
            val badgeText = linkBadgeLabel(link)
            if (badgeText.isNotEmpty()) {
                val halfW = max(28f, badgeText.length * 4.5f + 10f) + threshold * 0.4f
                val halfH = 12f + threshold * 0.4f
                if (wx in (geom.midpoint.x - halfW)..(geom.midpoint.x + halfW) &&
                    wy in (geom.midpoint.y - halfH)..(geom.midpoint.y + halfH)
                ) {
                    return link
                }
            }
            val pts = geom.points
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

internal fun resolveAutoPorts(
    fromNode: TopologyNode,
    fromPort: String,
    toNode: TopologyNode,
    toPort: String,
): Pair<String, String> {
    val fRaw = fromPort.takeIf { it in VALID_PORT_SET || it == "auto" } ?: "auto"
    val tRaw = toPort.takeIf { it in VALID_PORT_SET || it == "auto" } ?: "auto"
    if (fRaw != "auto" && tRaw != "auto") return fRaw to tRaw
    if (fRaw == "auto" && tRaw == "auto") return chooseBestPorts(fromNode, toNode)
    if (fRaw == "auto") {
        val targetPt = portOffsetWorld(toNode, tRaw)
        val dx = targetPt.x - (fromNode.x.toFloat() + CARD_W_WORLD / 2f)
        val dy = targetPt.y - (fromNode.y.toFloat() + CARD_H_WORLD / 2f)
        val resolvedFrom = if (abs(dx) >= abs(dy)) {
            if (dx >= 0f) "right" else "left"
        } else {
            if (dy >= 0f) "bottom" else "top"
        }
        return resolvedFrom to tRaw
    }
    val sourcePt = portOffsetWorld(fromNode, fRaw)
    val dx = sourcePt.x - (toNode.x.toFloat() + CARD_W_WORLD / 2f)
    val dy = sourcePt.y - (toNode.y.toFloat() + CARD_H_WORLD / 2f)
    val resolvedTo = if (abs(dx) >= abs(dy)) {
        if (dx >= 0f) "right" else "left"
    } else {
        if (dy >= 0f) "bottom" else "top"
    }
    return fRaw to resolvedTo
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

private fun portNormal(port: String): Offset = when (port) {
    "top" -> Offset(0f, -1f)
    "bottom" -> Offset(0f, 1f)
    "left" -> Offset(-1f, 0f)
    else -> Offset(1f, 0f)
}

private fun cleanOrthogonalPoints(rawPts: List<Offset>): List<Offset> {
    val pts = mutableListOf<Offset>()
    for (p in rawPts) {
        if (pts.isEmpty() || hypot(p.x - pts.last().x, p.y - pts.last().y) > 0.5f) {
            pts.add(p)
        }
    }
    var changed = true
    while (changed && pts.size > 2) {
        changed = false
        var i = 1
        while (i < pts.size - 1 && !changed) {
            val a = pts[i - 1]
            val b = pts[i]
            val c = pts[i + 1]
            val sameX = abs(a.x - b.x) < 0.5f && abs(b.x - c.x) < 0.5f
            val sameY = abs(a.y - b.y) < 0.5f && abs(b.y - c.y) < 0.5f
            if (sameX || sameY) {
                pts.removeAt(i)
                changed = true
            } else {
                i++
            }
        }
    }
    return pts
}

internal fun buildOrthogonalWaypoints(
    p1: Offset,
    fp: String,
    p2: Offset,
    tp: String,
): List<Offset> {
    val n1 = portNormal(fp)
    val n2 = portNormal(tp)
    val pad = 26f
    val s1 = Offset(p1.x + n1.x * pad, p1.y + n1.y * pad)
    val s2 = Offset(p2.x + n2.x * pad, p2.y + n2.y * pad)
    val h1 = fp == "left" || fp == "right"
    val h2 = tp == "left" || tp == "right"
    val pts = mutableListOf(p1)

    when {
        h1 && h2 -> {
            val facing = (fp == "right" && tp == "left" && p2.x - p1.x >= pad * 1.4f) ||
                (fp == "left" && tp == "right" && p1.x - p2.x >= pad * 1.4f)
            if (facing) {
                val midX = (p1.x + p2.x) / 2f
                pts.add(Offset(midX, p1.y))
                pts.add(Offset(midX, p2.y))
            } else if (fp == tp) {
                val outerX = if (fp == "right") max(s1.x, s2.x) else min(s1.x, s2.x)
                pts.add(Offset(outerX, p1.y))
                pts.add(Offset(outerX, p2.y))
            } else {
                val midY = if (abs(p1.y - p2.y) < CARD_H_WORLD + 16f) {
                    min(p1.y, p2.y) - CARD_H_WORLD * 0.75f
                } else {
                    (p1.y + p2.y) / 2f
                }
                pts.add(s1)
                pts.add(Offset(s1.x, midY))
                pts.add(Offset(s2.x, midY))
                pts.add(s2)
            }
        }
        !h1 && !h2 -> {
            val facing = (fp == "bottom" && tp == "top" && p2.y - p1.y >= pad * 1.4f) ||
                (fp == "top" && tp == "bottom" && p1.y - p2.y >= pad * 1.4f)
            if (facing) {
                val midY = (p1.y + p2.y) / 2f
                pts.add(Offset(p1.x, midY))
                pts.add(Offset(p2.x, midY))
            } else if (fp == tp) {
                val outerY = if (fp == "bottom") max(s1.y, s2.y) else min(s1.y, s2.y)
                pts.add(Offset(p1.x, outerY))
                pts.add(Offset(p2.x, outerY))
            } else {
                val midX = if (abs(p1.x - p2.x) < CARD_W_WORLD + 16f) {
                    max(p1.x, p2.x) + CARD_W_WORLD * 0.65f
                } else {
                    (p1.x + p2.x) / 2f
                }
                pts.add(s1)
                pts.add(Offset(midX, s1.y))
                pts.add(Offset(midX, s2.y))
                pts.add(s2)
            }
        }
        h1 && !h2 -> {
            val canSimpleL = (p2.x - p1.x) * n1.x >= 18f && (p1.y - p2.y) * n2.y >= 18f
            if (canSimpleL) {
                pts.add(Offset(p2.x, p1.y))
            } else if ((s2.x - p1.x) * n1.x >= pad && (s2.y - p1.y) * n2.y <= 0f) {
                pts.add(Offset(s2.x, p1.y))
                pts.add(s2)
            } else {
                pts.add(s1)
                pts.add(Offset(s1.x, s2.y))
                pts.add(s2)
            }
        }
        else -> {
            val canSimpleL = (p2.y - p1.y) * n1.y >= 18f && (p1.x - p2.x) * n2.x >= 18f
            if (canSimpleL) {
                pts.add(Offset(p1.x, p2.y))
            } else if ((s2.y - p1.y) * n1.y >= pad && (s2.x - p1.x) * n2.x <= 0f) {
                pts.add(Offset(p1.x, s2.y))
                pts.add(s2)
            } else {
                pts.add(s1)
                pts.add(Offset(s2.x, s1.y))
                pts.add(s2)
            }
        }
    }
    pts.add(p2)
    return cleanOrthogonalPoints(pts)
}

internal fun buildLinkGeometryWorld(
    p1: Offset,
    fp: String,
    p2: Offset,
    tp: String,
    style: String,
): LinkGeometry {
    if (style == "straight") {
        return LinkGeometry(
            points = listOf(p1, p2),
            isCurved = false,
            midpoint = Offset((p1.x + p2.x) / 2f, (p1.y + p2.y) / 2f),
        )
    }
    if (style == "curved") {
        val n1 = portNormal(fp)
        val n2 = portNormal(tp)
        val dist = hypot(p2.x - p1.x, p2.y - p1.y)
        val ctrl = (dist * 0.42f).coerceIn(42f, 160f)
        val c1 = Offset(p1.x + n1.x * ctrl, p1.y + n1.y * ctrl)
        val c2 = Offset(p2.x + n2.x * ctrl, p2.y + n2.y * ctrl)
        val steps = 16
        val sampled = ArrayList<Offset>(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps.toFloat()
            val u = 1f - t
            val x = u * u * u * p1.x + 3f * u * u * t * c1.x + 3f * u * t * t * c2.x + t * t * t * p2.x
            val y = u * u * u * p1.y + 3f * u * u * t * c1.y + 3f * u * t * t * c2.y + t * t * t * p2.y
            sampled.add(Offset(x, y))
        }
        val mid = Offset(
            x = 0.125f * p1.x + 0.375f * c1.x + 0.375f * c2.x + 0.125f * p2.x,
            y = 0.125f * p1.y + 0.375f * c1.y + 0.375f * c2.y + 0.125f * p2.y,
        )
        return LinkGeometry(
            points = sampled,
            control1 = c1,
            control2 = c2,
            isCurved = true,
            midpoint = mid,
        )
    }
    val pts = buildOrthogonalWaypoints(p1, fp, p2, tp)
    return LinkGeometry(
        points = pts,
        isCurved = false,
        midpoint = polylineMidpoint(pts),
    )
}

internal fun buildRoundedLinkPath(ptsPx: List<Offset>, radiusPx: Float): Path {
    val path = Path()
    if (ptsPx.isEmpty()) return path
    path.moveTo(ptsPx[0].x, ptsPx[0].y)
    if (ptsPx.size == 2) {
        path.lineTo(ptsPx[1].x, ptsPx[1].y)
        return path
    }
    for (i in 1 until ptsPx.size - 1) {
        val prev = ptsPx[i - 1]
        val curr = ptsPx[i]
        val next = ptsPx[i + 1]
        val v1x = curr.x - prev.x
        val v1y = curr.y - prev.y
        val v2x = next.x - curr.x
        val v2y = next.y - curr.y
        val len1 = hypot(v1x, v1y)
        val len2 = hypot(v2x, v2y)
        if (len1 >= 0.5f && len2 >= 0.5f) {
            val r = min(radiusPx, min(len1 / 2f, len2 / 2f))
            val beforeX = curr.x - (v1x / len1) * r
            val beforeY = curr.y - (v1y / len1) * r
            val afterX = curr.x + (v2x / len2) * r
            val afterY = curr.y + (v2y / len2) * r
            path.lineTo(beforeX, beforeY)
            path.quadraticBezierTo(curr.x, curr.y, afterX, afterY)
        } else {
            path.lineTo(curr.x, curr.y)
        }
    }
    val last = ptsPx.last()
    path.lineTo(last.x, last.y)
    return path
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
    onAddDevice: () -> Unit = {},
    onAddLink: () -> Unit = {},
    onAddGroup: () -> Unit = {},
    mountedNodeCounts: Map<String, Int> = emptyMap(),
    modifier: Modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 12.dp),
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    Column(
        modifier = modifier,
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
                    if (nodes.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.card),
                                color = colors.bgSurface,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("暂无设备", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                                    OutlinedButton(onClick = onAddDevice) {
                                        Text("添加设备")
                                    }
                                }
                            }
                        }
                    } else {
                        items(nodes, key = { it.id }) { n ->
                            val nColor = parseHexColor(n.color, colors.accent)
                            val probe = liveLatencies[n.ip.trim()]
                            val services = probe?.openPorts?.let { LanScanner.mapPortsToServices(it) }.orEmpty()
                            val portSummary = when {
                                services.isNotEmpty() -> services.take(4).joinToString(" · ")
                                probe != null && probe.openPorts.isNotEmpty() -> "端口 ${probe.openPorts.take(4).joinToString(", ")}"
                                else -> null
                            }
                            val extraLine = listOfNotNull(
                                n.mac.takeIf { it.isNotBlank() },
                                portSummary,
                                n.notes.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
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
                                        val sub = listOfNotNull(
                                            deviceTypeLabel(n.deviceType),
                                            n.ip.takeIf { it.isNotBlank() },
                                            n.role.takeIf { it.isNotBlank() },
                                        ).joinToString(" · ")
                                        if (sub.isNotBlank()) {
                                            Text(
                                                text = sub,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (extraLine.isNotEmpty()) {
                                            Text(
                                                text = extraLine,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    val mountCount = mountedNodeCounts[n.id] ?: 0
                                    if (mountCount > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(RunNoteRadii.pill),
                                            color = colors.accentSoft,
                                        ) {
                                            Text(
                                                text = "关联 $mountCount",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.accent,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (probe != null) {
                                        Text(
                                            text = if (probe.online) "${probe.latencyMs}ms" else "离线",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (probe.online) colors.success else colors.danger,
                                        )
                                    }
                                    if (n.status != "none") {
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
                    }
                }
                "links" -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            OutlinedButton(
                                enabled = nodes.size >= 2,
                                onClick = onAddLink,
                            ) {
                                Text("新建连线")
                            }
                        }
                    }
                    if (links.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.card),
                                color = colors.bgSurface,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (nodes.size >= 2) "暂无连线" else "至少 2 台设备可新建连线",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textSecondary,
                                    )
                                }
                            }
                        }
                    } else {
                        items(links, key = { it.id }) { l ->
                            val fromName = nodes.firstOrNull { it.id == l.from }?.name ?: l.from
                            val toName = nodes.firstOrNull { it.id == l.to }?.name ?: l.to
                            val lColor = parseHexColor(l.color, colors.accent)
                            val styleLabel = when (l.style) {
                                "straight" -> "直线"
                                "curved" -> "曲线"
                                else -> "折线"
                            }
                            val portHint = if (l.fromPort != "auto" || l.toPort != "auto") {
                                "${portLabel(l.fromPort)}→${portLabel(l.toPort)}"
                            } else {
                                null
                            }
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
                                            text = "$fromName → $toName",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val meta = listOfNotNull(
                                            l.label.takeIf { it.isNotBlank() },
                                            l.bandwidth.takeIf { it.isNotBlank() },
                                            l.vlan.takeIf { it.isNotBlank() }?.let { "VLAN $it" },
                                            styleLabel,
                                            portHint,
                                        ).joinToString(" · ")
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
                }
                else -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            OutlinedButton(onClick = onAddGroup) {
                                Text("新建分组")
                            }
                        }
                    }
                    if (groups.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.card),
                                color = colors.bgSurface,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("暂无分组", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                                }
                            }
                        }
                    } else {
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
                                        val sub = listOfNotNull(
                                            g.subnet.takeIf { it.isNotBlank() },
                                            "${g.w.toInt()}×${g.h.toInt()}",
                                        ).joinToString(" · ")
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
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

internal fun hierarchyTier(deviceType: String): Int = when (deviceType) {
    "cloud", "modem" -> 0
    "firewall", "router" -> 1
    "switch", "ap" -> 2
    else -> 3
}
