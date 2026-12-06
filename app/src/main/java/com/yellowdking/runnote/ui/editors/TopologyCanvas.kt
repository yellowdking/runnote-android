package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yellowdking.runnote.data.LanScanner
import com.yellowdking.runnote.data.ProbeResult
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private sealed class DragTarget {
    data object Canvas : DragTarget()
    data class Node(val id: String) : DragTarget()
    data class Group(val id: String) : DragTarget()
    data class GroupResize(val id: String) : DragTarget()
    data class PortLink(val fromNodeId: String, val fromPort: String) : DragTarget()
}

@Composable
internal fun TopologyCanvasStage(
    groups: SnapshotStateList<TopologyGroup>,
    nodes: SnapshotStateList<TopologyNode>,
    links: SnapshotStateList<TopologyLink>,
    liveLatencies: Map<String, ProbeResult>,
    undoAvailable: Boolean,
    redoAvailable: Boolean,
    showGrid: Boolean,
    gridSnap: Boolean,
    canvasSize: IntSize,
    panPx: Offset,
    zoom: Float,
    selectedNodeId: String?,
    selectedLinkId: String?,
    selectedGroupId: String?,
    linkingFromNodeId: String?,
    linkingFromPort: String,
    onCanvasSizeChange: (IntSize) -> Unit,
    onTransformChange: (Offset, Float) -> Unit,
    onSelectionChange: (String?, String?, String?) -> Unit,
    onLinkingChange: (String?, String) -> Unit,
    onPushUndo: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onFitToCanvas: () -> Unit,
    onToggleShowGrid: () -> Unit,
    onToggleGridSnap: () -> Unit,
    onSnapValue: (Double) -> Double,
    onCommitSave: () -> Unit,
    onCreateLink: (TopologyNode, TopologyNode, String, String) -> Unit,
    onEditNode: (TopologyNode) -> Unit,
    onEditLink: (TopologyLink) -> Unit,
    onEditGroup: (TopologyGroup) -> Unit,
    mountedNodeCounts: Map<String, Int> = emptyMap(),
    modifier: Modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 12.dp),
    readOnly: Boolean = false,
) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    val textMeasurer = rememberTextMeasurer()
    var dragLinkPreview by remember { mutableStateOf<Triple<String, String, Offset>?>(null) }

    val latestNodes by rememberUpdatedState(nodes.toList())
    val latestGroups by rememberUpdatedState(groups.toList())
    val latestLinks by rememberUpdatedState(links.toList())
    val latestGridSnap by rememberUpdatedState(gridSnap)
    val latestLinkingFrom by rememberUpdatedState(linkingFromNodeId)
    val latestLinkingFromPort by rememberUpdatedState(linkingFromPort)
    val latestSelectedNodeId by rememberUpdatedState(selectedNodeId)
    val latestSelectedLinkId by rememberUpdatedState(selectedLinkId)
    val latestSelectedGroupId by rememberUpdatedState(selectedGroupId)
    val latestZoom by rememberUpdatedState(zoom)
    val latestPanPx by rememberUpdatedState(panPx)
    val latestReadOnly by rememberUpdatedState(readOnly)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { onCanvasSizeChange(it) }
                .pointerInput(density) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        val startZoom = latestZoom
                        val startPan = latestPanPx
                        val startWorld = Offset(
                            x = (startPos.x - startPan.x) / (density * startZoom),
                            y = (startPos.y - startPan.y) / (density * startZoom),
                        )

                        var target: DragTarget = DragTarget.Canvas
                        var enclosedNodeIds: Set<String> = emptySet()
                        if (!latestReadOnly && latestLinkingFrom == null) {
                            val selGrp = latestSelectedGroupId?.let { id ->
                                latestGroups.firstOrNull { it.id == id }
                            }
                            if (selGrp != null && hitTestGroupResizeHandle(selGrp, startWorld.x, startWorld.y, startZoom)) {
                                target = DragTarget.GroupResize(selGrp.id)
                            } else {
                                val selNode = latestSelectedNodeId?.let { id ->
                                    latestNodes.firstOrNull { it.id == id }
                                }
                                val portOnSelected = selNode?.let { hitTestPort(it, startWorld.x, startWorld.y, startZoom) }
                                val portOnAny = if (portOnSelected == null && startZoom >= 0.5f) {
                                    latestNodes.asReversed().firstNotNullOfOrNull { n ->
                                        val p = hitTestPort(n, startWorld.x, startWorld.y, startZoom * 1.4f)
                                        if (p != null) n to p else null
                                    }
                                } else {
                                    null
                                }
                                if (selNode != null && portOnSelected != null) {
                                    target = DragTarget.PortLink(selNode.id, portOnSelected)
                                } else if (portOnAny != null) {
                                    target = DragTarget.PortLink(portOnAny.first.id, portOnAny.second)
                                } else {
                                    val hitNode = hitTestNode(latestNodes, startWorld.x, startWorld.y, startZoom)
                                    if (hitNode != null) {
                                        target = DragTarget.Node(hitNode.id)
                                    } else {
                                        val hitGrpHdr = hitTestGroupHeader(latestGroups, startWorld.x, startWorld.y, startZoom)
                                        if (hitGrpHdr != null) {
                                            target = DragTarget.Group(hitGrpHdr.id)
                                            enclosedNodeIds = latestNodes.filter { n ->
                                                val cx = n.x + CARD_W_WORLD / 2.0
                                                val cy = n.y + CARD_H_WORLD / 2.0
                                                cx in hitGrpHdr.x..(hitGrpHdr.x + hitGrpHdr.w) &&
                                                    cy in hitGrpHdr.y..(hitGrpHdr.y + hitGrpHdr.h)
                                            }.map { it.id }.toSet()
                                        }
                                    }
                                }
                            }
                        }

                        var isDragging = false
                        var wasMultiTouch = false
                        var inPinch = false
                        var undoPushedForDrag = false
                        var dragEntityTarget: DragTarget? = null
                        var curPan = latestPanPx
                        var curZoom = latestZoom
                        var activePointerId: PointerId = down.id
                        var lastSinglePos = startPos
                        var lastCentroid = startPos
                        var lastSpan = 0f
                        var tracking = true

                        while (tracking) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                tracking = false
                            } else if (pressed.size >= 2) {
                                inPinch = true
                                wasMultiTouch = true
                                isDragging = true
                                dragLinkPreview = null
                                val p0 = pressed[0].position
                                val p1 = pressed[1].position
                                val centroid = Offset((p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)
                                val span = hypot(p1.x - p0.x, p1.y - p0.y)
                                if (lastSpan > 0f && span > 0f) {
                                    val zoomChange = span / lastSpan
                                    val oldZoom = curZoom
                                    val newZoom = (oldZoom * zoomChange).coerceIn(0.3f, 2.8f)
                                    val factor = newZoom / oldZoom
                                    val panDelta = centroid - lastCentroid
                                    val nextPan = centroid - (centroid - curPan) * factor + panDelta
                                    curPan = nextPan
                                    curZoom = newZoom
                                    onTransformChange(curPan, curZoom)
                                }
                                lastCentroid = centroid
                                lastSpan = span
                                for (c in pressed) {
                                    if (c.positionChanged()) c.consume()
                                }
                            } else {
                                val ch = pressed[0]
                                val curPos = ch.position
                                if (inPinch || ch.id != activePointerId) {
                                    inPinch = false
                                    lastSpan = 0f
                                    activePointerId = ch.id
                                    lastSinglePos = curPos
                                    dragLinkPreview = null
                                    target = DragTarget.Canvas
                                } else {
                                    val totalDist = hypot(curPos.x - startPos.x, curPos.y - startPos.y)
                                    if (!isDragging && totalDist > touchSlop) {
                                        isDragging = true
                                    }
                                    if (isDragging) {
                                        val deltaPx = curPos - lastSinglePos
                                        val z = curZoom
                                        when (val t = target) {
                                            is DragTarget.Node -> {
                                                if (!undoPushedForDrag) {
                                                    onPushUndo()
                                                    undoPushedForDrag = true
                                                    dragEntityTarget = t
                                                    onSelectionChange(t.id, null, null)
                                                }
                                                val idx = nodes.indexOfFirst { it.id == t.id }
                                                if (idx >= 0) {
                                                    val n = nodes[idx]
                                                    nodes[idx] = n.copy(
                                                        x = n.x + deltaPx.x / (density * z),
                                                        y = n.y + deltaPx.y / (density * z),
                                                    )
                                                }
                                            }
                                            is DragTarget.Group -> {
                                                if (!undoPushedForDrag) {
                                                    onPushUndo()
                                                    undoPushedForDrag = true
                                                    dragEntityTarget = t
                                                    onSelectionChange(null, null, t.id)
                                                }
                                                val dxWorld = deltaPx.x / (density * z)
                                                val dyWorld = deltaPx.y / (density * z)
                                                val idx = groups.indexOfFirst { it.id == t.id }
                                                if (idx >= 0) {
                                                    val g = groups[idx]
                                                    groups[idx] = g.copy(x = g.x + dxWorld, y = g.y + dyWorld)
                                                }
                                                if (enclosedNodeIds.isNotEmpty()) {
                                                    for (ni in nodes.indices) {
                                                        val n = nodes[ni]
                                                        if (n.id in enclosedNodeIds) {
                                                            nodes[ni] = n.copy(x = n.x + dxWorld, y = n.y + dyWorld)
                                                        }
                                                    }
                                                }
                                            }
                                            is DragTarget.GroupResize -> {
                                                if (!undoPushedForDrag) {
                                                    onPushUndo()
                                                    undoPushedForDrag = true
                                                    dragEntityTarget = t
                                                }
                                                val idx = groups.indexOfFirst { it.id == t.id }
                                                if (idx >= 0) {
                                                    val g = groups[idx]
                                                    groups[idx] = g.copy(
                                                        w = (g.w + deltaPx.x / (density * z)).coerceIn(160.0, 2000.0),
                                                        h = (g.h + deltaPx.y / (density * z)).coerceIn(120.0, 2000.0),
                                                    )
                                                }
                                            }
                                            is DragTarget.PortLink -> {
                                                val curWorld = Offset(
                                                    x = (curPos.x - curPan.x) / (density * z),
                                                    y = (curPos.y - curPan.y) / (density * z),
                                                )
                                                dragLinkPreview = Triple(t.fromNodeId, t.fromPort, curWorld)
                                            }
                                            DragTarget.Canvas -> {
                                                curPan += deltaPx
                                                onTransformChange(curPan, curZoom)
                                            }
                                        }
                                        ch.consume()
                                    }
                                    lastSinglePos = curPos
                                }
                            }
                        }

                        val endedLinkPreview = dragLinkPreview
                        dragLinkPreview = null

                        if (isDragging) {
                            if (target is DragTarget.PortLink && endedLinkPreview != null) {
                                val ptTarget = target as DragTarget.PortLink
                                val endWorld = endedLinkPreview.third
                                val dropZoom = curZoom
                                val portMatch = latestNodes.asReversed().firstNotNullOfOrNull { n ->
                                    if (n.id == ptTarget.fromNodeId) {
                                        null
                                    } else {
                                        val p = hitTestPort(n, endWorld.x, endWorld.y, dropZoom)
                                        if (p != null) n to p else null
                                    }
                                }
                                val hitNode = portMatch?.first
                                    ?: hitTestNode(latestNodes, endWorld.x, endWorld.y, dropZoom)
                                        ?.takeIf { it.id != ptTarget.fromNodeId }
                                val toPort = portMatch?.second ?: "auto"
                                val fromNode = latestNodes.firstOrNull { it.id == ptTarget.fromNodeId }
                                if (fromNode != null && hitNode != null) {
                                    onCreateLink(fromNode, hitNode, ptTarget.fromPort, toPort)
                                    onLinkingChange(null, "auto")
                                }
                            } else if (undoPushedForDrag) {
                                when (val t = dragEntityTarget) {
                                    is DragTarget.Node -> {
                                        val idx = nodes.indexOfFirst { it.id == t.id }
                                        if (idx >= 0 && latestGridSnap) {
                                            val n = nodes[idx]
                                            nodes[idx] = n.copy(x = onSnapValue(n.x), y = onSnapValue(n.y))
                                        }
                                    }
                                    is DragTarget.Group -> {
                                        val idx = groups.indexOfFirst { it.id == t.id }
                                        if (idx >= 0 && latestGridSnap) {
                                            val g = groups[idx]
                                            val snappedX = onSnapValue(g.x)
                                            val snappedY = onSnapValue(g.y)
                                            val shiftX = snappedX - g.x
                                            val shiftY = snappedY - g.y
                                            groups[idx] = g.copy(x = snappedX, y = snappedY)
                                            if (enclosedNodeIds.isNotEmpty() && (shiftX != 0.0 || shiftY != 0.0)) {
                                                for (ni in nodes.indices) {
                                                    val n = nodes[ni]
                                                    if (n.id in enclosedNodeIds) {
                                                        nodes[ni] = n.copy(x = n.x + shiftX, y = n.y + shiftY)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    is DragTarget.GroupResize -> {
                                        val idx = groups.indexOfFirst { it.id == t.id }
                                        if (idx >= 0 && latestGridSnap) {
                                            val g = groups[idx]
                                            groups[idx] = g.copy(
                                                w = onSnapValue(g.w).coerceAtLeast(160.0),
                                                h = onSnapValue(g.h).coerceAtLeast(120.0),
                                            )
                                        }
                                    }
                                    is DragTarget.PortLink, DragTarget.Canvas, null -> Unit
                                }
                                onCommitSave()
                            }
                        } else if (!wasMultiTouch && !latestReadOnly) {
                            val tapZoom = curZoom
                            val curLinkFrom = latestLinkingFrom
                            if (target is DragTarget.PortLink && curLinkFrom == null) {
                                val ptTarget = target as DragTarget.PortLink
                                onLinkingChange(ptTarget.fromNodeId, ptTarget.fromPort)
                                onSelectionChange(null, null, null)
                            } else if (curLinkFrom != null) {
                                val portMatch = latestNodes.firstNotNullOfOrNull { n ->
                                    val p = hitTestPort(n, startWorld.x, startWorld.y, tapZoom)
                                    if (p != null) n to p else null
                                }
                                val hitNode = portMatch?.first ?: hitTestNode(latestNodes, startWorld.x, startWorld.y, tapZoom)
                                val hitPort = portMatch?.second ?: "auto"
                                if (hitNode != null) {
                                    if (curLinkFrom.isEmpty()) {
                                        onLinkingChange(hitNode.id, hitPort)
                                    } else if (curLinkFrom == hitNode.id && portMatch != null) {
                                        onLinkingChange(curLinkFrom, portMatch.second)
                                    } else if (curLinkFrom != hitNode.id) {
                                        val fromNode = latestNodes.firstOrNull { it.id == curLinkFrom }
                                        if (fromNode != null) {
                                            onCreateLink(fromNode, hitNode, latestLinkingFromPort, hitPort)
                                        }
                                        onLinkingChange(null, "auto")
                                    }
                                } else {
                                    onLinkingChange(null, "auto")
                                }
                            } else {
                                val selNode = latestSelectedNodeId?.let { id -> latestNodes.firstOrNull { it.id == id } }
                                val portOnSelected = selNode?.let { hitTestPort(it, startWorld.x, startWorld.y, tapZoom) }
                                if (selNode != null && portOnSelected != null) {
                                    onLinkingChange(selNode.id, portOnSelected)
                                    onSelectionChange(null, null, null)
                                } else {
                                    val hitNode = hitTestNode(latestNodes, startWorld.x, startWorld.y, tapZoom)
                                    if (hitNode != null) {
                                        if (latestSelectedNodeId == hitNode.id) {
                                            onEditNode(hitNode)
                                        } else {
                                            onSelectionChange(hitNode.id, null, null)
                                        }
                                    } else {
                                        val hitLink = hitTestLink(latestLinks, latestNodes, startWorld.x, startWorld.y, tapZoom)
                                        if (hitLink != null) {
                                            if (latestSelectedLinkId == hitLink.id) {
                                                onEditLink(hitLink)
                                            } else {
                                                onSelectionChange(null, hitLink.id, null)
                                            }
                                        } else {
                                            val hitGroup = hitTestGroup(latestGroups, startWorld.x, startWorld.y)
                                            if (hitGroup != null) {
                                                if (latestSelectedGroupId == hitGroup.id) {
                                                    onEditGroup(hitGroup)
                                                } else {
                                                    onSelectionChange(null, null, hitGroup.id)
                                                }
                                            } else {
                                                onSelectionChange(null, null, null)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val scale = density * zoom

                // Subtle dot grid
                if (showGrid) {
                    val stepPx = 24f * scale
                    if (stepPx >= 10f) {
                        val dotColor = colors.borderSubtle.copy(alpha = 0.65f)
                        val offsetX = ((panPx.x % stepPx) + stepPx) % stepPx
                        val offsetY = ((panPx.y % stepPx) + stepPx) % stepPx
                        var gx = offsetX
                        while (gx < size.width) {
                            var gy = offsetY
                            while (gy < size.height) {
                                drawCircle(color = dotColor, radius = 1.2f * density, center = Offset(gx, gy))
                                gy += stepPx
                            }
                            gx += stepPx
                        }
                    }
                }

                // 1. Groups
                for (g in groups) {
                    val gColor = parseHexColor(g.color, colors.accent)
                    val isSel = g.id == selectedGroupId
                    val gx = g.x.toFloat() * scale + panPx.x
                    val gy = g.y.toFloat() * scale + panPx.y
                    val gw = g.w.toFloat() * scale
                    val gh = g.h.toFloat() * scale

                    drawRoundRect(
                        color = gColor.copy(alpha = if (isSel) 0.12f else 0.06f),
                        topLeft = Offset(gx, gy),
                        size = Size(gw, gh),
                        cornerRadius = CornerRadius(14f * scale, 14f * scale),
                    )
                    drawRoundRect(
                        color = if (isSel) gColor else gColor.copy(alpha = 0.45f),
                        topLeft = Offset(gx, gy),
                        size = Size(gw, gh),
                        cornerRadius = CornerRadius(14f * scale, 14f * scale),
                        style = Stroke(
                            width = (if (isSel) 2f else 1.2f) * density,
                            pathEffect = if (isSel) null else PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f),
                        ),
                    )
                    val groupHeader = listOfNotNull(
                        g.title.takeIf { it.isNotBlank() },
                        g.subnet.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (groupHeader.isNotBlank()) {
                        val labelRes = textMeasurer.measure(
                            text = groupHeader,
                            style = TextStyle(
                                color = gColor,
                                fontSize = (11f * zoom).coerceIn(9f, 15f).sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = max(40, (gw - 16f * scale).toInt())),
                        )
                        drawText(labelRes, topLeft = Offset(gx + 10f * scale, gy + 7f * scale))
                    }

                    if (isSel) {
                        val hSize = 10f * scale
                        drawRoundRect(
                            color = gColor,
                            topLeft = Offset(gx + gw - hSize - 3f * scale, gy + gh - hSize - 3f * scale),
                            size = Size(hSize, hSize),
                            cornerRadius = CornerRadius(3f * scale, 3f * scale),
                        )
                    }
                }

                // 2. Links
                for (link in links) {
                    val fromNode = nodes.firstOrNull { it.id == link.from }
                    val toNode = nodes.firstOrNull { it.id == link.to }
                    if (fromNode != null && toNode != null) {
                        val (fp, tp) = resolveAutoPorts(fromNode, link.fromPort, toNode, link.toPort)
                        val p1w = portOffsetWorld(fromNode, fp)
                        val p2w = portOffsetWorld(toNode, tp)
                        val geom = buildLinkGeometryWorld(p1w, fp, p2w, tp, link.style)
                        val p1 = Offset(p1w.x * scale + panPx.x, p1w.y * scale + panPx.y)
                        val p2 = Offset(p2w.x * scale + panPx.x, p2w.y * scale + panPx.y)
                        val lColor = parseHexColor(link.color, colors.accent)
                        val isSel = link.id == selectedLinkId
                        val strokeW = (if (isSel) 3.4f else 2.2f) * density
                        val dash = if (link.dashed) {
                            PathEffect.dashPathEffect(floatArrayOf(10f * density, 7f * density), 0f)
                        } else {
                            null
                        }

                        val path = if (geom.isCurved && geom.control1 != null && geom.control2 != null) {
                            val c1 = Offset(geom.control1.x * scale + panPx.x, geom.control1.y * scale + panPx.y)
                            val c2 = Offset(geom.control2.x * scale + panPx.x, geom.control2.y * scale + panPx.y)
                            Path().apply {
                                moveTo(p1.x, p1.y)
                                cubicTo(c1.x, c1.y, c2.x, c2.y, p2.x, p2.y)
                            }
                        } else {
                            val ptsPx = geom.points.map { Offset(it.x * scale + panPx.x, it.y * scale + panPx.y) }
                            buildRoundedLinkPath(ptsPx, 10f * scale)
                        }

                        if (isSel) {
                            drawPath(
                                path = path,
                                color = lColor.copy(alpha = 0.22f),
                                style = Stroke(width = strokeW + 5f * density, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                        drawPath(
                            path = path,
                            color = lColor,
                            style = Stroke(width = strokeW, pathEffect = dash, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                        drawCircle(color = lColor, radius = 3.5f * density, center = p1)
                        drawCircle(color = lColor, radius = 3.5f * density, center = p2)

                        val badgeText = linkBadgeLabel(link)
                        if (badgeText.isNotBlank()) {
                            val mid = Offset(geom.midpoint.x * scale + panPx.x, geom.midpoint.y * scale + panPx.y)
                            val res = textMeasurer.measure(
                                text = badgeText,
                                style = TextStyle(
                                    color = lColor,
                                    fontSize = (10f * zoom).coerceIn(8f, 13f).sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val padX = 6f * density
                            val padY = 2.5f * density
                            val bw = res.size.width + padX * 2
                            val bh = res.size.height + padY * 2
                            drawRoundRect(
                                color = colors.bgSurface,
                                topLeft = Offset(mid.x - bw / 2f, mid.y - bh / 2f),
                                size = Size(bw, bh),
                                cornerRadius = CornerRadius(6f * density, 6f * density),
                            )
                            drawRoundRect(
                                color = if (isSel) lColor else lColor.copy(alpha = 0.45f),
                                topLeft = Offset(mid.x - bw / 2f, mid.y - bh / 2f),
                                size = Size(bw, bh),
                                cornerRadius = CornerRadius(6f * density, 6f * density),
                                style = Stroke(width = (if (isSel) 1.8f else 1f) * density),
                            )
                            drawText(
                                res,
                                topLeft = Offset(mid.x - res.size.width / 2f, mid.y - res.size.height / 2f),
                            )
                        }
                    }
                }

                // 3. Device Nodes
                for (n in nodes) {
                    val nColor = parseHexColor(n.color, colors.accent)
                    val isSel = n.id == selectedNodeId || n.id == linkingFromNodeId
                    val nx = n.x.toFloat() * scale + panPx.x
                    val ny = n.y.toFloat() * scale + panPx.y
                    val nw = CARD_W_WORLD * scale
                    val nh = CARD_H_WORLD * scale

                    drawRoundRect(
                        color = colors.bgSurface,
                        topLeft = Offset(nx, ny),
                        size = Size(nw, nh),
                        cornerRadius = CornerRadius(12f * scale, 12f * scale),
                    )
                    drawRoundRect(
                        color = if (isSel) nColor else colors.border,
                        topLeft = Offset(nx, ny),
                        size = Size(nw, nh),
                        cornerRadius = CornerRadius(12f * scale, 12f * scale),
                        style = Stroke(width = (if (isSel) 2.4f else 1.1f) * density),
                    )

                    clipRect(
                        left = nx + 1f,
                        top = ny + 1f,
                        right = nx + nw - 1f,
                        bottom = ny + nh - 1f,
                    ) {
                        // Left accent bar
                        drawRoundRect(
                            color = nColor,
                            topLeft = Offset(nx + 6f * scale, ny + 10f * scale),
                            size = Size(3.5f * scale, nh - 20f * scale),
                            cornerRadius = CornerRadius(2f * scale, 2f * scale),
                        )

                        // Vector device icon badge
                        val iconBoxSize = 20f * scale
                        val iconCx = nx + 24f * scale
                        val iconCy = ny + 19f * scale
                        drawRoundRect(
                            color = nColor.copy(alpha = 0.12f),
                            topLeft = Offset(iconCx - iconBoxSize / 2f, iconCy - iconBoxSize / 2f),
                            size = Size(iconBoxSize, iconBoxSize),
                            cornerRadius = CornerRadius(6f * scale, 6f * scale),
                        )
                        drawDeviceVectorIcon(
                            deviceType = n.deviceType,
                            center = Offset(iconCx, iconCy),
                            sizePx = 13f * scale,
                            color = nColor,
                            strokeW = 1.5f * scale,
                        )

                        // Live latency / status badge
                        val statusColor = when (n.status) {
                            "warn" -> colors.amber
                            "offline" -> colors.danger
                            "none" -> colors.textMuted
                            else -> colors.success
                        }
                        val probe = liveLatencies[n.ip.trim()]
                        var rightReservedPx = 18f * scale
                        if (probe != null) {
                            val latText = if (probe.online) "${probe.latencyMs}ms" else "离线"
                            val latColor = if (!probe.online) colors.danger else if (probe.latencyMs > 120) colors.amber else colors.success
                            val latRes = textMeasurer.measure(
                                text = latText,
                                style = TextStyle(
                                    color = latColor,
                                    fontSize = (8.5f * zoom).coerceIn(7f, 11f).sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                            )
                            val latX = nx + nw - 22f * scale - latRes.size.width
                            rightReservedPx = 26f * scale + latRes.size.width
                            drawText(
                                latRes,
                                topLeft = Offset(latX, ny + 12.5f * scale),
                            )
                        }
                        if (n.status != "none" || probe != null) {
                            drawCircle(
                                color = statusColor,
                                radius = 4f * scale,
                                center = Offset(nx + nw - 13f * scale, ny + 18f * scale),
                            )
                        }

                        // Type label next to icon
                        val typeMaxW = max(16, (nw - 42f * scale - rightReservedPx).toInt())
                        val typeRes = textMeasurer.measure(
                            text = deviceTypeLabel(n.deviceType),
                            style = TextStyle(
                                color = colors.textMuted,
                                fontSize = (9.5f * zoom).coerceIn(7.5f, 12f).sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = typeMaxW),
                        )
                        drawText(typeRes, topLeft = Offset(nx + 38f * scale, ny + 13f * scale))

                        // Name
                        val textMaxW = max(24, (nw - 28f * scale).toInt())
                        val nameRes = textMeasurer.measure(
                            text = n.name.ifBlank { deviceTypeLabel(n.deviceType) },
                            style = TextStyle(
                                color = colors.textPrimary,
                                fontSize = (13f * zoom).coerceIn(9.5f, 16f).sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = textMaxW),
                        )
                        drawText(nameRes, topLeft = Offset(nx + 14f * scale, ny + 33f * scale))

                        // IP / Role / primary service / notes clue
                        val mountCount = mountedNodeCounts[n.id] ?: 0
                        val mountBadgeReservePx = if (mountCount > 0) 28f * scale else 0f
                        val svcs = probe?.openPorts?.let { LanScanner.mapPortsToServices(it) }.orEmpty()
                        val svcClue = when {
                            svcs.isNotEmpty() -> svcs.first()
                            probe != null && probe.openPorts.isNotEmpty() -> ":${probe.openPorts.first()}"
                            else -> null
                        }
                        val sub = listOfNotNull(
                            n.ip.takeIf { it.isNotBlank() },
                            n.role.takeIf { it.isNotBlank() },
                            svcClue,
                            n.notes.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (sub.isNotBlank()) {
                            val subMaxW = max(20, (nw - 28f * scale - mountBadgeReservePx).toInt())
                            val subRes = textMeasurer.measure(
                                text = sub,
                                style = TextStyle(
                                    color = colors.textSecondary,
                                    fontSize = (10.5f * zoom).coerceIn(8f, 13f).sp,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                constraints = Constraints(maxWidth = subMaxW),
                            )
                            drawText(subRes, topLeft = Offset(nx + 14f * scale, ny + 54f * scale))
                        }

                        if (mountCount > 0) {
                            val badgeRes = textMeasurer.measure(
                                text = "关联 $mountCount",
                                style = TextStyle(
                                    color = colors.accent,
                                    fontSize = (8.5f * zoom).coerceIn(7f, 11f).sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                            )
                            val bPadX = 4.5f * scale
                            val bPadY = 2f * scale
                            val bW = badgeRes.size.width + bPadX * 2f
                            val bH = badgeRes.size.height + bPadY * 2f
                            val bLeft = nx + nw - bW - 8f * scale
                            val bTop = ny + nh - bH - 6f * scale
                            drawRoundRect(
                                color = colors.accentSoft,
                                topLeft = Offset(bLeft, bTop),
                                size = Size(bW, bH),
                                cornerRadius = CornerRadius(bH / 2f, bH / 2f),
                            )
                            drawText(
                                badgeRes,
                                topLeft = Offset(bLeft + bPadX, bTop + bPadY),
                            )
                        }
                    }

                    // Connection anchor dots
                    val showFullPorts = isSel || linkingFromNodeId != null || dragLinkPreview != null
                    if (showFullPorts || zoom >= 0.5f) {
                        val portNames = listOf("top", "right", "bottom", "left")
                        for (pName in portNames) {
                            val pt = portOffsetPx(n, pName, scale, panPx)
                            if (showFullPorts) {
                                val isActivePort = (n.id == linkingFromNodeId && linkingFromPort == pName) ||
                                    (dragLinkPreview?.first == n.id && dragLinkPreview?.second == pName)
                                drawCircle(
                                    color = colors.bgSurface,
                                    radius = (if (isActivePort) 6f else 4.5f) * density,
                                    center = pt,
                                )
                                drawCircle(
                                    color = if (isActivePort) colors.info else nColor,
                                    radius = (if (isActivePort) 4.4f else 3.2f) * density,
                                    center = pt,
                                )
                            } else {
                                drawCircle(
                                    color = nColor.copy(alpha = 0.34f),
                                    radius = 2.5f * density,
                                    center = pt,
                                )
                            }
                        }
                    }
                }

                // 4. Live drag-from-port link preview
                val preview = dragLinkPreview
                if (preview != null) {
                    val fromNode = nodes.firstOrNull { it.id == preview.first }
                    if (fromNode != null) {
                        val startWorldPt = portOffsetWorld(fromNode, preview.second)
                        val hoverPortMatch = nodes.asReversed().firstNotNullOfOrNull { n ->
                            if (n.id == fromNode.id) {
                                null
                            } else {
                                val hp = hitTestPort(n, preview.third.x, preview.third.y, zoom)
                                if (hp != null) n to hp else null
                            }
                        }
                        val hoverNode = hoverPortMatch?.first
                            ?: hitTestNode(nodes, preview.third.x, preview.third.y, zoom)?.takeIf { it.id != fromNode.id }
                        val snappedEndWorld = when {
                            hoverPortMatch != null -> portOffsetWorld(hoverPortMatch.first, hoverPortMatch.second)
                            hoverNode != null -> {
                                val (_, autoTp) = resolveAutoPorts(fromNode, preview.second, hoverNode, "auto")
                                portOffsetWorld(hoverNode, autoTp)
                            }
                            else -> preview.third
                        }
                        val p1Px = Offset(startWorldPt.x * scale + panPx.x, startWorldPt.y * scale + panPx.y)
                        val p2Px = Offset(snappedEndWorld.x * scale + panPx.x, snappedEndWorld.y * scale + panPx.y)
                        drawLine(
                            color = colors.info,
                            start = p1Px,
                            end = p2Px,
                            strokeWidth = 2.4f * density,
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f * density, 6f * density), 0f),
                        )
                        if (hoverNode != null) {
                            drawCircle(
                                color = colors.info.copy(alpha = 0.25f),
                                radius = 10f * density,
                                center = p2Px,
                            )
                        }
                        drawCircle(
                            color = colors.info,
                            radius = 4.2f * density,
                            center = p2Px,
                        )
                    }
                }
            }

            // Top-Start lightweight undo / redo / fit capsule
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, colors.borderSubtle),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    if (!readOnly) {
                        IconButton(
                            enabled = undoAvailable,
                            onClick = onUndo,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = "撤销",
                                tint = if (undoAvailable) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            enabled = redoAvailable,
                            onClick = onRedo,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Redo,
                                contentDescription = "重做",
                                tint = if (redoAvailable) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onFitToCanvas,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Rounded.CenterFocusStrong,
                            contentDescription = "适应画布",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Compact canvas viewport & grid overlay controls
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, colors.borderSubtle),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "网格",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (showGrid) colors.accent else colors.textMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .background(if (showGrid) colors.accentSoft else colors.bgInset)
                            .clickable { onToggleShowGrid() }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                    if (!readOnly) {
                        Text(
                            text = "吸附",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gridSnap) colors.accent else colors.textMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .background(if (gridSnap) colors.accentSoft else colors.bgInset)
                                .clickable { onToggleGridSnap() }
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        text = "−",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .clickable {
                            val oldZ = zoom
                            val nextZ = (oldZ / 1.2f).coerceIn(0.3f, 2.8f)
                            val factor = nextZ / oldZ
                            val c = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                            onTransformChange(c - (c - panPx) * factor, nextZ)
                        }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Text(
                        text = "${(zoom * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .clickable { onFitToCanvas() }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    Text(
                        text = "+",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .clickable {
                            val oldZ = zoom
                            val nextZ = (oldZ * 1.2f).coerceIn(0.3f, 2.8f)
                            val factor = nextZ / oldZ
                            val c = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                            onTransformChange(c - (c - panPx) * factor, nextZ)
                        }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}
