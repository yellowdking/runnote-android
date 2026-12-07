package com.yellowdking.runnote.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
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
import com.yellowdking.runnote.core.links.KnowledgeGraphData
import com.yellowdking.runnote.core.links.KnowledgeGraphNode
import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.ui.theme.RunNoteColors
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val GOLDEN_ANGLE_RAD = 2.3999632f

internal fun computeForceGraphLayout(
    graph: KnowledgeGraphData,
    iterations: Int = 80,
): Map<String, Offset> {
    val nodes = graph.nodes
    if (nodes.isEmpty()) return emptyMap()
    if (nodes.size == 1) return mapOf(nodes[0].id to Offset.Zero)

    val sorted = nodes.sortedWith(
        compareByDescending<KnowledgeGraphNode> { it.degree }
            .thenBy { it.id }
    )
    val n = sorted.size
    val posX = FloatArray(n)
    val posY = FloatArray(n)
    val velX = FloatArray(n)
    val velY = FloatArray(n)
    val idToIdx = HashMap<String, Int>(n * 2)

    for (i in sorted.indices) {
        idToIdx[sorted[i].id] = i
        val radius = if (i == 0 && sorted[0].degree > 0) {
            0f
        } else {
            58f * sqrt((i + 1).toFloat())
        }
        val angle = i * GOLDEN_ANGLE_RAD
        posX[i] = radius * cos(angle)
        posY[i] = radius * sin(angle)
    }

    val edgePairs = ArrayList<Pair<Int, Int>>(graph.edges.size)
    for (e in graph.edges) {
        val u = idToIdx[e.sourceId] ?: continue
        val v = idToIdx[e.targetId] ?: continue
        if (u != v) {
            edgePairs.add(u to v)
        }
    }

    val idealLen = 118f
    val repelStrength = 11_800f
    val springStrength = 0.045f

    for (step in 0 until iterations) {
        val temp = (1f - step.toFloat() / iterations.toFloat().coerceAtLeast(1f)).coerceAtLeast(0.12f)
        val maxStep = 28f * temp

        val fx = FloatArray(n)
        val fy = FloatArray(n)

        for (i in 0 until n) {
            for (j in i + 1 until n) {
                var dx = posX[i] - posX[j]
                var dy = posY[i] - posY[j]
                var distSq = dx * dx + dy * dy
                if (distSq < 16f) {
                    dx = ((i - j) % 5 + 1) * 2f
                    dy = ((i + j) % 5 + 1) * 2f
                    distSq = dx * dx + dy * dy
                }
                val dist = sqrt(distSq)
                val force = (repelStrength / distSq).coerceAtMost(90f)
                val rx = (dx / dist) * force
                val ry = (dy / dist) * force
                fx[i] += rx
                fy[i] += ry
                fx[j] -= rx
                fy[j] -= ry
            }
        }

        for ((u, v) in edgePairs) {
            val dx = posX[v] - posX[u]
            val dy = posY[v] - posY[u]
            val dist = hypot(dx, dy).coerceAtLeast(1f)
            val delta = dist - idealLen
            val force = delta * springStrength
            val sx = (dx / dist) * force
            val sy = (dy / dist) * force
            fx[u] += sx
            fy[u] += sy
            fx[v] -= sx
            fy[v] -= sy
        }

        for (i in 0 until n) {
            val gravity = if (sorted[i].degree == 0) 0.032f else 0.016f
            fx[i] -= posX[i] * gravity
            fy[i] -= posY[i] * gravity

            velX[i] = (velX[i] + fx[i]) * 0.78f
            velY[i] = (velY[i] + fy[i]) * 0.78f
            val speed = hypot(velX[i], velY[i])
            if (speed > maxStep && speed > 0f) {
                velX[i] = (velX[i] / speed) * maxStep
                velY[i] = (velY[i] / speed) * maxStep
            }
            posX[i] += velX[i]
            posY[i] += velY[i]
        }
    }

    val out = LinkedHashMap<String, Offset>(n)
    for (i in 0 until n) {
        out[sorted[i].id] = Offset(posX[i], posY[i])
    }
    return out
}

private fun graphNodeRadiusWorld(degree: Int): Float =
    11.5f + min(degree, 8) * 1.8f

private fun graphNodeColor(type: String, colors: RunNoteColors): Color = when (type) {
    "topology" -> colors.info
    "mindmap" -> parseHexColor("#8772A8", colors.info)
    "sketch" -> colors.amber
    "voice" -> parseHexColor("#6C9A5E", colors.success)
    else -> colors.accent
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnowledgeGraphScreen(
    vault: VaultManager,
    onBack: () -> Unit,
    onOpenNote: (String) -> Unit,
) {
    BackHandler(onBack = onBack)

    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    val textMeasurer = rememberTextMeasurer()

    var loading by remember { mutableStateOf(true) }
    var graphData by remember { mutableStateOf(KnowledgeGraphData()) }
    val nodePositions = remember { mutableStateMapOf<String, Offset>() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var panPx by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var hasInitialFit by remember { mutableStateOf(false) }
    var settleRemaining by remember { mutableIntStateOf(0) }
    var pinnedDragNodeId by remember { mutableStateOf<String?>(null) }

    fun fitGraphToCanvas(size: IntSize = canvasSize) {
        if (size.width <= 0 || size.height <= 0 || nodePositions.isEmpty()) return
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (pos in nodePositions.values) {
            minX = min(minX, pos.x - 36f)
            minY = min(minY, pos.y - 36f)
            maxX = max(maxX, pos.x + 36f)
            maxY = max(maxY, pos.y + 44f)
        }
        val worldW = max(180f, maxX - minX)
        val worldH = max(180f, maxY - minY)
        val padPx = 28f * density
        val availW = max(100f, size.width - padPx * 2f)
        val availH = max(100f, size.height - padPx * 2f)
        val fitZoom = min(availW / (worldW * density), availH / (worldH * density)).coerceIn(0.4f, 1.35f)
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        zoom = fitZoom
        panPx = Offset(
            x = -cx * density * fitZoom,
            y = -cy * density * fitZoom,
        )
    }

    LaunchedEffect(vault.stateEpoch) {
        loading = true
        val (loadedGraph, initialPos) = withContext(Dispatchers.IO) {
            val built = runCatching { NoteLinkGraphEngine.buildKnowledgeGraph(vault) }
                .getOrDefault(KnowledgeGraphData())
            val layout = computeForceGraphLayout(built, iterations = 80)
            built to layout
        }
        graphData = loadedGraph
        nodePositions.clear()
        nodePositions.putAll(initialPos)
        hasInitialFit = false
        settleRemaining = 24
        loading = false
    }

    LaunchedEffect(canvasSize, loading, hasInitialFit) {
        if (!loading && !hasInitialFit && canvasSize.width > 0 && canvasSize.height > 0 && nodePositions.isNotEmpty()) {
            hasInitialFit = true
            fitGraphToCanvas(canvasSize)
        }
    }

    LaunchedEffect(settleRemaining, graphData) {
        while (settleRemaining > 0 && graphData.nodes.size >= 2) {
            withFrameMillis {
                val nodes = graphData.nodes
                val pinnedId = pinnedDragNodeId
                val forces = HashMap<String, Offset>(nodes.size * 2)
                for (i in nodes.indices) {
                    val a = nodes[i]
                    val pa = nodePositions[a.id] ?: continue
                    for (j in i + 1 until nodes.size) {
                        val b = nodes[j]
                        val pb = nodePositions[b.id] ?: continue
                        val dx = pa.x - pb.x
                        val dy = pa.y - pb.y
                        val distSq = (dx * dx + dy * dy).coerceAtLeast(36f)
                        val dist = sqrt(distSq)
                        val repel = (9_600f / distSq).coerceAtMost(40f)
                        val rx = (dx / dist) * repel
                        val ry = (dy / dist) * repel
                        forces[a.id] = (forces[a.id] ?: Offset.Zero) + Offset(rx, ry)
                        forces[b.id] = (forces[b.id] ?: Offset.Zero) - Offset(rx, ry)
                    }
                }
                for (edge in graphData.edges) {
                    val ps = nodePositions[edge.sourceId] ?: continue
                    val pt = nodePositions[edge.targetId] ?: continue
                    val dx = pt.x - ps.x
                    val dy = pt.y - ps.y
                    val dist = hypot(dx, dy).coerceAtLeast(1f)
                    val pull = (dist - 118f) * 0.035f
                    val sx = (dx / dist) * pull
                    val sy = (dy / dist) * pull
                    forces[edge.sourceId] = (forces[edge.sourceId] ?: Offset.Zero) + Offset(sx, sy)
                    forces[edge.targetId] = (forces[edge.targetId] ?: Offset.Zero) - Offset(sx, sy)
                }
                for (node in nodes) {
                    if (node.id == pinnedId) continue
                    val cur = nodePositions[node.id] ?: continue
                    val grav = if (node.degree == 0) 0.025f else 0.012f
                    val f = (forces[node.id] ?: Offset.Zero) - Offset(cur.x * grav, cur.y * grav)
                    val stepLen = hypot(f.x, f.y)
                    val clamped = if (stepLen > 6f && stepLen > 0f) {
                        Offset((f.x / stepLen) * 6f, (f.y / stepLen) * 6f)
                    } else {
                        f * 0.35f
                    }
                    nodePositions[node.id] = cur + clamped
                }
                settleRemaining--
            }
        }
    }

    val latestGraph by rememberUpdatedState(graphData)
    val latestZoom by rememberUpdatedState(zoom)
    val latestPan by rememberUpdatedState(panPx)
    val latestSize by rememberUpdatedState(canvasSize)
    val latestOnOpenNote by rememberUpdatedState(onOpenNote)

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
                        text = "图谱",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                },
                actions = {
                    if (graphData.nodes.isNotEmpty()) {
                        IconButton(onClick = { fitGraphToCanvas() }) {
                            Icon(
                                imageVector = Icons.Rounded.CenterFocusStrong,
                                contentDescription = "适应画布",
                                tint = colors.textSecondary,
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!loading && graphData.nodes.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    listOf(
                        "text" to "图文",
                        "topology" to "拓扑",
                        "mindmap" to "导图",
                        "sketch" to "涂鸦",
                        "voice" to "语音",
                    ).forEach { (typeKey, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(graphNodeColor(typeKey, colors), CircleShape),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
            ) {
                if (loading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                } else if (graphData.nodes.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "暂无笔记",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .onSizeChanged { canvasSize = it },
                    ) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(density) {
                                    val touchSlop = viewConfiguration.touchSlop
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val downPos = down.position
                                        val startZoom = latestZoom
                                        val startPan = latestPan
                                        val center = Offset(latestSize.width / 2f, latestSize.height / 2f)
                                        val origin = center + startPan
                                        val startWorld = Offset(
                                            x = (downPos.x - origin.x) / (density * startZoom),
                                            y = (downPos.y - origin.y) / (density * startZoom),
                                        )

                                        val hitNode = latestGraph.nodes.asReversed().firstOrNull { node ->
                                            val pos = nodePositions[node.id] ?: return@firstOrNull false
                                            val hitR = graphNodeRadiusWorld(node.degree) + (10f / startZoom.coerceAtLeast(0.5f))
                                            hypot(startWorld.x - pos.x, startWorld.y - pos.y) <= hitR
                                        }

                                        var isDragging = false
                                        var wasMultiTouch = false
                                        var inPinch = false
                                        var activePointerId: PointerId = down.id
                                        var lastSinglePos = downPos
                                        var curPan = startPan
                                        var curZoom = startZoom
                                        var draggedNodeId: String? = null

                                        var tracking = true
                                        while (tracking) {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) {
                                                tracking = false
                                            } else if (pressed.size >= 2) {
                                                wasMultiTouch = true
                                                inPinch = true
                                                isDragging = true
                                                pinnedDragNodeId = null
                                                draggedNodeId = null
                                                val zoomChange = event.calculateZoom()
                                                val panChange = event.calculatePan()
                                                val centroid = event.calculateCentroid(useCurrent = true)
                                                val nextZoom = (curZoom * zoomChange).coerceIn(0.3f, 3.0f)
                                                val ratio = if (curZoom > 0f) nextZoom / curZoom else 1f
                                                val curCenter = Offset(latestSize.width / 2f, latestSize.height / 2f)
                                                val curOrigin = curCenter + curPan
                                                val nextOrigin = centroid - (centroid - curOrigin) * ratio + panChange
                                                curZoom = nextZoom
                                                curPan = nextOrigin - curCenter
                                                zoom = curZoom
                                                panPx = curPan
                                                event.changes.forEach { it.consume() }
                                            } else {
                                                val ch = pressed[0]
                                                val curPos = ch.position
                                                if (inPinch || ch.id != activePointerId) {
                                                    inPinch = false
                                                    activePointerId = ch.id
                                                    lastSinglePos = curPos
                                                    pinnedDragNodeId = null
                                                    draggedNodeId = null
                                                } else {
                                                    if (!isDragging && hypot(curPos.x - downPos.x, curPos.y - downPos.y) > touchSlop) {
                                                        isDragging = true
                                                        if (hitNode != null) {
                                                            draggedNodeId = hitNode.id
                                                            pinnedDragNodeId = hitNode.id
                                                        }
                                                    }
                                                    if (isDragging) {
                                                        val deltaPx = curPos - lastSinglePos
                                                        val targetId = draggedNodeId
                                                        if (targetId != null) {
                                                            val prevWorld = nodePositions[targetId]
                                                            if (prevWorld != null) {
                                                                nodePositions[targetId] = prevWorld + Offset(
                                                                    x = deltaPx.x / (density * curZoom),
                                                                    y = deltaPx.y / (density * curZoom),
                                                                )
                                                                if (settleRemaining < 12) settleRemaining = 12
                                                            }
                                                        } else {
                                                            curPan += deltaPx
                                                            panPx = curPan
                                                        }
                                                        ch.consume()
                                                    }
                                                    lastSinglePos = curPos
                                                }
                                            }
                                        }

                                        pinnedDragNodeId = null
                                        if (!isDragging && !wasMultiTouch && hitNode != null) {
                                            latestOnOpenNote(hitNode.id)
                                        }
                                    }
                                },
                        ) {
                            val scale = density * zoom
                            val origin = Offset(size.width / 2f + panPx.x, size.height / 2f + panPx.y)

                            val dotStepPx = (26f * scale).coerceIn(14f, 68f)
                            val dotColor = colors.borderSubtle.copy(alpha = if (colors.isDark) 0.5f else 0.75f)
                            val startX = ((origin.x % dotStepPx) + dotStepPx) % dotStepPx
                            val startY = ((origin.y % dotStepPx) + dotStepPx) % dotStepPx
                            var gx = startX
                            while (gx < size.width) {
                                var gy = startY
                                while (gy < size.height) {
                                    drawCircle(color = dotColor, radius = 1.15f * density, center = Offset(gx, gy))
                                    gy += dotStepPx
                                }
                                gx += dotStepPx
                            }

                            // 1. Edges
                            for (edge in graphData.edges) {
                                val srcW = nodePositions[edge.sourceId] ?: continue
                                val dstW = nodePositions[edge.targetId] ?: continue
                                val p1 = Offset(origin.x + srcW.x * scale, origin.y + srcW.y * scale)
                                val p2 = Offset(origin.x + dstW.x * scale, origin.y + dstW.y * scale)
                                val lineColor = if (edge.viaNodeLabel.isNotEmpty()) {
                                    colors.info.copy(alpha = 0.52f)
                                } else {
                                    colors.accent.copy(alpha = 0.45f)
                                }
                                drawLine(
                                    color = lineColor,
                                    start = p1,
                                    end = p2,
                                    strokeWidth = 1.8f * density,
                                    cap = StrokeCap.Round,
                                )

                                if (zoom >= 0.95f && edge.viaNodeLabel.isNotBlank()) {
                                    val mid = Offset((p1.x + p2.x) * 0.5f, (p1.y + p2.y) * 0.5f)
                                    val edgeLabel = textMeasurer.measure(
                                        text = edge.viaNodeLabel,
                                        style = TextStyle(
                                            color = colors.info,
                                            fontSize = (9f * zoom).coerceIn(8f, 12f).sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        constraints = Constraints(maxWidth = (110f * density).toInt()),
                                    )
                                    val padX = 5f * density
                                    val padY = 2f * density
                                    val bw = edgeLabel.size.width + padX * 2f
                                    val bh = edgeLabel.size.height + padY * 2f
                                    drawRoundRect(
                                        color = colors.bgSurface.copy(alpha = 0.92f),
                                        topLeft = Offset(mid.x - bw / 2f, mid.y - bh / 2f),
                                        size = Size(bw, bh),
                                        cornerRadius = CornerRadius(bh / 2f, bh / 2f),
                                    )
                                    drawText(
                                        edgeLabel,
                                        topLeft = Offset(mid.x - edgeLabel.size.width / 2f, mid.y - edgeLabel.size.height / 2f),
                                    )
                                }
                            }

                            // 2. Nodes & Labels
                            for (node in graphData.nodes) {
                                val worldPos = nodePositions[node.id] ?: continue
                                val centerPx = Offset(origin.x + worldPos.x * scale, origin.y + worldPos.y * scale)
                                val radiusPx = graphNodeRadiusWorld(node.degree) * scale
                                val nodeColor = graphNodeColor(node.type, colors)

                                if (node.degree > 0) {
                                    drawCircle(
                                        color = nodeColor.copy(alpha = 0.16f),
                                        radius = radiusPx + 4.5f * scale,
                                        center = centerPx,
                                    )
                                }
                                drawCircle(
                                    color = nodeColor,
                                    radius = radiusPx,
                                    center = centerPx,
                                )
                                drawCircle(
                                    color = colors.bgSurface,
                                    radius = radiusPx,
                                    center = centerPx,
                                    style = Stroke(width = 1.6f * density),
                                )

                                if (zoom >= 0.48f) {
                                    val titleLayout = textMeasurer.measure(
                                        text = node.title,
                                        style = TextStyle(
                                            color = colors.textPrimary,
                                            fontSize = (11.5f * zoom).coerceIn(9f, 14f).sp,
                                            fontWeight = if (node.degree > 0) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        constraints = Constraints(maxWidth = (148f * density).toInt()),
                                    )
                                    val labelX = centerPx.x - titleLayout.size.width / 2f
                                    val labelY = centerPx.y + radiusPx + 4f * density
                                    drawRoundRect(
                                        color = colors.bgSurface.copy(alpha = 0.84f),
                                        topLeft = Offset(labelX - 4f * density, labelY - 1.5f * density),
                                        size = Size(
                                            titleLayout.size.width + 8f * density,
                                            titleLayout.size.height + 3f * density,
                                        ),
                                        cornerRadius = CornerRadius(4f * density, 4f * density),
                                    )
                                    drawText(titleLayout, topLeft = Offset(labelX, labelY))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
