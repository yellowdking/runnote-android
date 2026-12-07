package com.yellowdking.runnote.ui.editors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yellowdking.runnote.data.MindMapNode
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteVersion
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.parseTextDocAttachments
import com.yellowdking.runnote.data.parseTextVoiceClips
import com.yellowdking.runnote.data.sanitizeTextNoteContent
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import com.yellowdking.runnote.ui.theme.parseHexColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

@Composable
internal fun HistoryPreviewModal(
    version: NoteVersion,
    formattedTime: String,
    vault: VaultManager,
    busy: Boolean,
    onBack: () -> Unit,
    onConfirmRestore: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var showRestoreConfirm by remember(version.versionId) { mutableStateOf(false) }

    val labelTag = remember(version.versionId) {
        version.label.trim().ifEmpty { if (!version.auto) "手动" else "" }
    }
    val headerCenterText = remember(formattedTime, labelTag) {
        if (labelTag.isNotEmpty()) "$formattedTime · $labelTag" else formattedTime
    }

    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        BackHandler(onBack = onBack)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgApp)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Minimalist top bar: 返回 | <时间 · 标签> | 恢复
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgSurface)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    onClick = onBack,
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("返回", color = colors.textPrimary, maxLines = 1, softWrap = false)
                }

                Text(
                    text = headerCenterText,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                )

                Button(
                    onClick = { showRestoreConfirm = true },
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Text("恢复", maxLines = 1, softWrap = false)
                }
            }

            HorizontalDivider(color = colors.borderSubtle)

            // Snapshot read-only title + type + tags bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NoteTypeBadge(type = version.note.type)
                    Text(
                        text = version.note.title.ifBlank { "未命名笔记" },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (version.note.tags.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        version.note.tags.forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = colors.bgInset,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                            ) {
                                Text(
                                    text = "#$tag",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (version.note.type) {
                    "sketch" -> HistorySketchPreviewPane(note = version.note)
                    "mindmap" -> HistoryMindMapPreviewPane(note = version.note)
                    "topology" -> HistoryTopologyPreviewPane(note = version.note)
                    "voice" -> HistoryVoicePreviewPane(note = version.note, vault = vault)
                    else -> HistoryTextPreviewPane(note = version.note, vault = vault)
                }
            }
        }

        if (showRestoreConfirm) {
            AlertDialog(
                onDismissRequest = { showRestoreConfirm = false },
                containerColor = colors.bgSurface,
                title = {
                    SyncDialogWindowSecureFlag()
                    Text("恢复此版本？", color = colors.textPrimary)
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showRestoreConfirm = false
                            onConfirmRestore()
                        },
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                    ) {
                        Text("恢复")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showRestoreConfirm = false }) {
                        Text("取消", color = colors.textSecondary)
                    }
                },
            )
        }
    }
}

@Composable
internal fun HistoryTextPreviewPane(
    note: Note,
    vault: VaultManager,
) {
    val colors = RunNoteTheme.colors
    var previewAssetId by remember(note.id) { mutableStateOf<String?>(null) }

    val sanitizedContent = remember(note.content) {
        sanitizeTextNoteContent(note.content)
    }

    val resolvedMarkdown = remember(sanitizedContent) {
        val md = sanitizedContent["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (md.isNotBlank()) {
            md
        } else {
            val html = sanitizedContent["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
            htmlToMarkdown(html)
        }
    }

    val allEmbeds = remember(sanitizedContent, resolvedMarkdown) {
        parseAllEmbeds(sanitizedContent, resolvedMarkdown)
    }

    val voiceClips = remember(sanitizedContent) {
        parseTextVoiceClips(sanitizedContent)
    }

    val docAttachments = remember(sanitizedContent) {
        parseTextDocAttachments(sanitizedContent)
    }

    val videoAttachments = remember(sanitizedContent) {
        com.yellowdking.runnote.data.parseTextVideoAttachments(sanitizedContent)
    }

    val linkedDiagrams = remember(sanitizedContent) {
        parseLinkedDiagramEmbeds(sanitizedContent)
    }

    val extraEmbeds = remember(allEmbeds, resolvedMarkdown) {
        val inlineIds = ASSET_URI_REGEX.findAll(resolvedMarkdown)
            .map { it.groupValues[1].lowercase() }
            .toSet()
        allEmbeds.filter { it.assetId.lowercase() !in inlineIds }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MarkdownPreviewView(
                markdown = resolvedMarkdown,
                vault = vault,
                onPreviewAsset = { aid -> previewAssetId = aid },
                onToggleTodoLine = {},
                readOnly = true,
                voiceClips = voiceClips,
                docAttachments = docAttachments,
                videoAttachments = videoAttachments,
            )

            extraEmbeds.forEach { embed ->
                InlineAssetImageBlock(
                    assetId = embed.assetId,
                    vault = vault,
                    onClick = { previewAssetId = embed.assetId },
                )
            }

            if (linkedDiagrams.isNotEmpty()) {
                LinkedDiagramsSection(
                    diagrams = linkedDiagrams,
                    vault = vault,
                    editable = false,
                    onOpenDiagram = {},
                    onRemoveDiagram = {},
                )
            }
        }
    }

    previewAssetId?.let { aid ->
        val target = allEmbeds.firstOrNull { it.assetId.equals(aid, ignoreCase = true) }
            ?: TextEmbedItem(aid, "image/png", "image")
        FullscreenImagePreviewDialog(
            item = target,
            vault = vault,
            onDismiss = { previewAssetId = null },
            onRectify = null,
            onMessage = {},
            useActivityOverlay = false,
        )
    }
}

@Composable
internal fun HistorySketchPreviewPane(note: Note) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    val textMeasurer = rememberTextMeasurer()

    val backgroundMode = remember(note.content) {
        note.content["background"]?.jsonPrimitive?.contentOrNull ?: "dot"
    }
    val strokes = remember(note.content) {
        (note.content["strokes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchStroke>(it) }.getOrNull()
        }.orEmpty()
    }
    val shapes = remember(note.content) {
        (note.content["shapes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchShapeItem>(it) }.getOrNull()
        }.orEmpty()
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var hasAutoFitted by remember(note.content) { mutableStateOf(false) }

    fun fitToCanvas() {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return
        val bounds = computeSketchBounds(strokes, shapes)
        if (bounds == null) {
            zoom = 1f
            panOffset = Offset.Zero
            return
        }
        val padWorld = 32f
        val worldW = max(120f, bounds.width + padWorld * 2f)
        val worldH = max(100f, bounds.height + padWorld * 2f)
        val fitZoom = min(
            canvasSize.width.toFloat() / (worldW * density),
            canvasSize.height.toFloat() / (worldH * density),
        ).coerceIn(0.3f, 2.0f)
        val cx = (bounds.left + bounds.right) / 2f
        val cy = (bounds.top + bounds.bottom) / 2f
        zoom = fitZoom
        panOffset = Offset(
            x = canvasSize.width / 2f - cx * density * fitZoom,
            y = canvasSize.height / 2f - cy * density * fitZoom,
        )
    }

    LaunchedEffect(canvasSize, hasAutoFitted) {
        if (!hasAutoFitted && canvasSize.width > 0 && canvasSize.height > 0) {
            fitToCanvas()
            hasAutoFitted = true
        }
    }

    val dotColor = colors.border.copy(alpha = 0.7f)
    val gridColor = colors.borderSubtle

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { canvasSize = it },
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                val zoomChange = if (pressed.size >= 2) event.calculateZoom() else 1f
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val prevZoom = zoom
                                val nextZoom = (prevZoom * zoomChange).coerceIn(0.3f, 3.0f)
                                if (pressed.size >= 2 && centroid != Offset.Unspecified && zoomChange != 1f) {
                                    val factor = nextZoom / prevZoom
                                    panOffset = centroid - (centroid - panOffset) * factor + panChange
                                } else {
                                    panOffset += panChange
                                }
                                zoom = nextZoom
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
            ) {
                val scale = density * zoom
                fun toScreen(world: Offset) = panOffset + world * scale

                if (backgroundMode != "plain") {
                    val stepPx = 28f * scale
                    if (stepPx >= 10f) {
                        val startX = ((panOffset.x % stepPx) + stepPx) % stepPx
                        val startY = ((panOffset.y % stepPx) + stepPx) % stepPx
                        if (backgroundMode == "dot") {
                            var x = startX
                            while (x < size.width) {
                                var y = startY
                                while (y < size.height) {
                                    drawCircle(dotColor, radius = 1.4.dp.toPx(), center = Offset(x, y))
                                    y += stepPx
                                }
                                x += stepPx
                            }
                        } else {
                            var x = startX
                            while (x < size.width) {
                                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                                x += stepPx
                            }
                            var y = startY
                            while (y < size.height) {
                                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                                y += stepPx
                            }
                        }
                    }
                }

                shapes.forEach { shape ->
                    drawSketchShape(shape, ::toScreen, zoom, scale, colors.accent, colors.textPrimary, textMeasurer)
                }

                strokes.forEach { stroke ->
                    if (stroke.tool != "eraser") {
                        val pts = stroke.points.mapNotNull {
                            if (it.size >= 2) toScreen(Offset(it[0].toFloat(), it[1].toFloat())) else null
                        }
                        if (pts.isNotEmpty()) {
                            val drawColor = parseHexColor(stroke.color, colors.accent)
                                .copy(alpha = stroke.opacity.toFloat().coerceIn(0.1f, 1f))
                            drawStrokePath(pts, drawColor, stroke.width.toFloat() * scale)
                        }
                    }
                }
            }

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
                    IconButton(
                        onClick = { fitToCanvas() },
                        modifier = Modifier.size(26.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CenterFocusStrong,
                            contentDescription = "适应画布",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = "${(zoom * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .clickable { fitToCanvas() }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun HistoryMindMapPreviewPane(note: Note) {
    val colors = RunNoteTheme.colors
    val density = LocalDensity.current.density
    val textMeasurer = rememberTextMeasurer()

    val rootId = remember(note.content) {
        note.content["rootId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "root"
    }
    val layoutMode = remember(note.content) {
        val raw = note.content["layout"]?.jsonPrimitive?.contentOrNull ?: "balanced"
        if (raw == "right" || raw == "down") raw else "balanced"
    }
    val nodesMap = remember(note.content) {
        mutableStateMapOf<String, MindMapNode>().apply {
            val rawNodes = note.content["nodes"] as? JsonObject
            if (rawNodes != null) {
                for ((k, v) in rawNodes) {
                    val decoded = runCatching { RunNoteJson.decodeFromJsonElement<MindMapNode>(v) }.getOrNull()
                    if (decoded != null) {
                        val safeId = decoded.id.ifBlank { k }
                        put(safeId, decoded.copy(id = safeId))
                    }
                }
            }
            if (!containsKey(rootId)) {
                put(rootId, MindMapNode(id = rootId, parentId = null, text = "中心主题"))
            }
        }
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var selectedNodeId by remember { mutableStateOf<String?>(null) }
    var hasAutoFitted by remember(note.content) { mutableStateOf(false) }

    val nodesSnapshot = nodesMap.toMap()
    val layoutNodes = remember(nodesSnapshot, layoutMode, colors.isDark, density) {
        computeMindMapLayout(
            rootId = rootId,
            nodesMap = nodesSnapshot,
            layoutMode = layoutMode,
            textMeasurer = textMeasurer,
            density = density,
            textPrimary = colors.textPrimary,
            onAccent = colors.onAccent,
        )
    }

    fun fitToCanvas(targetLayout: Map<String, MindMapLayoutNode> = layoutNodes) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0 || targetLayout.isEmpty()) return
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (item in targetLayout.values) {
            minX = min(minX, item.rect.left)
            minY = min(minY, item.rect.top)
            maxX = max(maxX, item.rect.right)
            maxY = max(maxY, item.rect.bottom)
            item.collapseBadgeRect?.let { b ->
                minX = min(minX, b.left)
                minY = min(minY, b.top)
                maxX = max(maxX, b.right)
                maxY = max(maxY, b.bottom)
            }
        }
        val contentW = max(120f, maxX - minX)
        val contentH = max(80f, maxY - minY)
        val padPx = 28f * density
        val availW = max(80f, canvasSize.width.toFloat() - padPx * 2f)
        val availH = max(80f, canvasSize.height.toFloat() - padPx * 2f)
        val fitZoom = min(availW / (contentW * density), availH / (contentH * density)).coerceIn(0.42f, 1.35f)
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        zoom = fitZoom
        panOffset = Offset(-cx * density * fitZoom, -cy * density * fitZoom)
    }

    LaunchedEffect(canvasSize, hasAutoFitted) {
        if (!hasAutoFitted && canvasSize.width > 0 && canvasSize.height > 0 && layoutNodes.isNotEmpty()) {
            fitToCanvas(layoutNodes)
            hasAutoFitted = true
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        MindMapCanvasPane(
            rootId = rootId,
            layoutMode = layoutMode,
            layoutNodes = layoutNodes,
            selectedNodeId = selectedNodeId,
            matchedNodeIds = emptySet(),
            activeMatchId = null,
            panOffset = panOffset,
            zoom = zoom,
            density = density,
            onCanvasSizeChanged = { canvasSize = it },
            onTransform = { newPan, newZoom ->
                panOffset = newPan
                zoom = newZoom
            },
            onSelectNode = { selectedNodeId = it },
            onEditNode = {},
            onToggleCollapse = { targetId ->
                nodesMap[targetId]?.let { cur ->
                    nodesMap[targetId] = cur.copy(collapsed = !cur.collapsed)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            readOnly = true,
        )

        Surface(
            shape = RoundedCornerShape(RunNoteRadii.pill),
            color = colors.bgSurface.copy(alpha = 0.92f),
            border = BorderStroke(1.dp, colors.borderSubtle),
            shadowElevation = 2.dp,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 20.dp, top = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                IconButton(
                    onClick = { fitToCanvas() },
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CenterFocusStrong,
                        contentDescription = "适应画布",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Text(
                    text = "${(zoom * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                        .clickable { fitToCanvas() }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
internal fun HistoryTopologyPreviewPane(note: Note) {
    val density = LocalDensity.current.density
    var showGrid by remember(note.content) {
        mutableStateOf(note.content["showGrid"]?.jsonPrimitive?.booleanOrNull ?: true)
    }

    val groups = remember(note.content) {
        mutableStateListOf<TopologyGroup>().apply {
            (note.content["groups"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyGroup>(it) }.getOrNull()
            }?.let { addAll(it) }
        }
    }
    val nodes = remember(note.content) {
        mutableStateListOf<TopologyNode>().apply {
            (note.content["nodes"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyNode>(it) }.getOrNull()
            }?.let { addAll(it) }
        }
    }
    val links = remember(note.content) {
        mutableStateListOf<TopologyLink>().apply {
            (note.content["links"] as? JsonArray)?.mapNotNull {
                runCatching { RunNoteJson.decodeFromJsonElement<TopologyLink>(it) }.getOrNull()
            }?.let { addAll(it) }
        }
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var panPx by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var hasAutoFitted by remember(note.content) { mutableStateOf(false) }

    fun fitToCanvas() {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return
        if (nodes.isEmpty() && groups.isEmpty()) {
            zoom = 1f
            panPx = Offset.Zero
            return
        }
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (g in groups) {
            minX = min(minX, g.x.toFloat())
            minY = min(minY, g.y.toFloat())
            maxX = max(maxX, (g.x + g.w).toFloat())
            maxY = max(maxY, (g.y + g.h).toFloat())
        }
        for (n in nodes) {
            minX = min(minX, n.x.toFloat())
            minY = min(minY, n.y.toFloat())
            maxX = max(maxX, n.x.toFloat() + CARD_W_WORLD)
            maxY = max(maxY, n.y.toFloat() + CARD_H_WORLD)
        }
        if (!minX.isFinite() || !minY.isFinite()) return
        val padWorld = 36f
        val worldW = max(200f, maxX - minX + padWorld * 2f)
        val worldH = max(140f, maxY - minY + padWorld * 2f)
        val fitZoom = min(
            canvasSize.width.toFloat() / (worldW * density),
            canvasSize.height.toFloat() / (worldH * density),
        ).coerceIn(0.35f, 1.4f)
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        zoom = fitZoom
        panPx = Offset(
            x = canvasSize.width / 2f - cx * density * fitZoom,
            y = canvasSize.height / 2f - cy * density * fitZoom,
        )
    }

    LaunchedEffect(canvasSize, hasAutoFitted) {
        if (!hasAutoFitted && canvasSize.width > 0 && canvasSize.height > 0) {
            fitToCanvas()
            hasAutoFitted = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 12.dp),
    ) {
        TopologyCanvasStage(
            groups = groups,
            nodes = nodes,
            links = links,
            liveLatencies = emptyMap(),
            undoAvailable = false,
            redoAvailable = false,
            showGrid = showGrid,
            gridSnap = false,
            canvasSize = canvasSize,
            panPx = panPx,
            zoom = zoom,
            selectedNodeId = null,
            selectedLinkId = null,
            selectedGroupId = null,
            linkingFromNodeId = null,
            linkingFromPort = "auto",
            onCanvasSizeChange = { canvasSize = it },
            onTransformChange = { nextPan, nextZoom ->
                panPx = nextPan
                zoom = nextZoom
            },
            onSelectionChange = { _, _, _ -> },
            onLinkingChange = { _, _ -> },
            onPushUndo = {},
            onUndo = {},
            onRedo = {},
            onFitToCanvas = { fitToCanvas() },
            onToggleShowGrid = { showGrid = !showGrid },
            onToggleGridSnap = {},
            onSnapValue = { it },
            onCommitSave = {},
            onCreateLink = { _, _, _, _ -> },
            onEditNode = {},
            onEditLink = {},
            onEditGroup = {},
            readOnly = true,
        )
    }
}

@Composable
internal fun MindMapCanvasPane(
    rootId: String,
    layoutMode: String,
    layoutNodes: Map<String, MindMapLayoutNode>,
    selectedNodeId: String?,
    matchedNodeIds: Set<String>,
    activeMatchId: String?,
    panOffset: Offset,
    zoom: Float,
    density: Float,
    onCanvasSizeChanged: (IntSize) -> Unit,
    onTransform: (Offset, Float) -> Unit,
    onSelectNode: (String?) -> Unit,
    onEditNode: (MindMapNode) -> Unit,
    onToggleCollapse: (String) -> Unit,
    mountedNodeCounts: Map<String, Int> = emptyMap(),
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
) {
    val colors = RunNoteTheme.colors
    val textMeasurer = rememberTextMeasurer()

    val latestLayoutNodes by rememberUpdatedState(layoutNodes)
    val latestSelectedId by rememberUpdatedState(selectedNodeId)
    val latestPan by rememberUpdatedState(panOffset)
    val latestZoom by rememberUpdatedState(zoom)
    val latestDensity by rememberUpdatedState(density)
    val latestOnTransform by rememberUpdatedState(onTransform)
    val latestOnSelect by rememberUpdatedState(onSelectNode)
    val latestOnEdit by rememberUpdatedState(onEditNode)
    val latestOnToggleCollapse by rememberUpdatedState(onToggleCollapse)
    val latestReadOnly by rememberUpdatedState(readOnly)

    var localSize by remember { mutableStateOf(IntSize.Zero) }
    val latestSize by rememberUpdatedState(localSize)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged {
                    localSize = it
                    onCanvasSizeChanged(it)
                },
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downPos = down.position
                            var moved = false
                            var wasMultiTouch = false
                            var inPinch = false
                            var activePointerId: PointerId = down.id
                            var lastPos = downPos
                            var curPan = latestPan
                            var curZoom = latestZoom

                            var tracking = true
                            while (tracking) {
                                val event = awaitPointerEvent()
                                val activePointers = event.changes.filter { it.pressed }
                                if (activePointers.isEmpty()) {
                                    tracking = false
                                } else if (activePointers.size >= 2) {
                                    wasMultiTouch = true
                                    inPinch = true
                                    moved = true
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val centroid = event.calculateCentroid(useCurrent = true)
                                    val nextZoom = (curZoom * zoomChange).coerceIn(0.35f, 2.6f)
                                    val actualRatio = if (curZoom > 0f) nextZoom / curZoom else 1f
                                    val center = Offset(latestSize.width / 2f, latestSize.height / 2f)
                                    val origin = center + curPan
                                    val newOrigin = centroid - (centroid - origin) * actualRatio + panChange
                                    curZoom = nextZoom
                                    curPan = newOrigin - center
                                    latestOnTransform(curPan, curZoom)
                                    for (ch in event.changes) {
                                        ch.consume()
                                    }
                                } else {
                                    val ch = activePointers.first()
                                    val pos = ch.position
                                    if (inPinch || ch.id != activePointerId) {
                                        inPinch = false
                                        activePointerId = ch.id
                                        lastPos = pos
                                    } else {
                                        if (!moved && (pos - downPos).getDistance() > touchSlop) {
                                            moved = true
                                        }
                                        if (moved) {
                                            val delta = pos - lastPos
                                            if (delta != Offset.Zero) {
                                                curPan += delta
                                                latestOnTransform(curPan, curZoom)
                                                ch.consume()
                                            }
                                        }
                                        lastPos = pos
                                    }
                                }
                            }

                            if (!moved && !wasMultiTouch) {
                                val d = latestDensity
                                val z = latestZoom
                                val center = Offset(latestSize.width / 2f, latestSize.height / 2f)
                                val origin = center + latestPan
                                val worldTap = Offset(
                                    x = (downPos.x - origin.x) / (d * z),
                                    y = (downPos.y - origin.y) / (d * z),
                                )
                                val badgeHit = latestLayoutNodes.values.firstOrNull { item ->
                                    val bRect = item.collapseBadgeRect
                                    bRect != null && bRect.inflate(10f / z.coerceAtLeast(0.6f)).contains(worldTap)
                                }
                                if (badgeHit != null) {
                                    latestOnToggleCollapse(badgeHit.node.id)
                                    latestOnSelect(badgeHit.node.id)
                                } else {
                                    val slopDp = (6f / z.coerceAtLeast(0.6f)).coerceAtMost(14f)
                                    val nodeHit = latestLayoutNodes.values.firstOrNull { item ->
                                        item.rect.inflate(slopDp).contains(worldTap)
                                    }
                                    if (nodeHit != null) {
                                        if (!latestReadOnly && latestSelectedId == nodeHit.node.id) {
                                            latestOnEdit(nodeHit.node)
                                        } else {
                                            latestOnSelect(nodeHit.node.id)
                                        }
                                    } else {
                                        latestOnSelect(null)
                                    }
                                }
                            }
                        }
                    },
            ) {
                val origin = Offset(size.width / 2f + panOffset.x, size.height / 2f + panOffset.y)

                val dotStepPx = (24f * density * zoom).coerceIn(14f, 64f)
                val dotColor = colors.borderSubtle.copy(alpha = if (colors.isDark) 0.55f else 0.85f)
                val startX = ((origin.x % dotStepPx) + dotStepPx) % dotStepPx
                val startY = ((origin.y % dotStepPx) + dotStepPx) % dotStepPx
                var gx = startX
                while (gx < size.width) {
                    var gy = startY
                    while (gy < size.height) {
                        drawCircle(color = dotColor, radius = 1.2f * density, center = Offset(gx, gy))
                        gy += dotStepPx
                    }
                    gx += dotStepPx
                }

                withTransform({
                    translate(left = origin.x, top = origin.y)
                    scale(scaleX = zoom, scaleY = zoom, pivot = Offset.Zero)
                }) {
                    for (child in layoutNodes.values) {
                        val parentId = child.node.parentId
                        val parent = if (parentId != null) layoutNodes[parentId] else null
                        if (parent != null) {
                            val branchColor = resolveMindMapColor(child.node.color, colors.isDark, colors.accent)
                            val strokeW = (if (child.depth == 1) 2.4f else 1.8f) * density
                            val path = Path()
                            if (layoutMode == "down") {
                                val start = Offset(parent.rect.center.x * density, parent.rect.bottom * density)
                                val end = Offset(child.rect.center.x * density, child.rect.top * density)
                                val midY = (start.y + end.y) / 2f
                                path.moveTo(start.x, start.y)
                                path.cubicTo(start.x, midY, end.x, midY, end.x, end.y)
                            } else {
                                val isLeft = child.side < 0
                                val startXEdge = if (isLeft) parent.rect.left else parent.rect.right
                                val endXEdge = if (isLeft) child.rect.right else child.rect.left
                                val start = Offset(startXEdge * density, parent.rect.center.y * density)
                                val end = Offset(endXEdge * density, child.rect.center.y * density)
                                val dx = abs(end.x - start.x) * 0.52f
                                val c1x = if (isLeft) start.x - dx else start.x + dx
                                val c2x = if (isLeft) end.x + dx else end.x - dx
                                path.moveTo(start.x, start.y)
                                path.cubicTo(c1x, start.y, c2x, end.y, end.x, end.y)
                            }
                            drawPath(
                                path = path,
                                color = branchColor.copy(alpha = 0.72f),
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                        }
                    }

                    for (item in layoutNodes.values) {
                        val isRoot = item.node.id == rootId
                        val isSelected = item.node.id == selectedNodeId
                        val isMatched = item.node.id in matchedNodeIds
                        val isActiveMatch = item.node.id == activeMatchId
                        val nodeColor = resolveMindMapColor(item.node.color, colors.isDark, colors.accent)
                        val leftPx = item.rect.left * density
                        val topPx = item.rect.top * density
                        val widthPx = item.rect.width * density
                        val heightPx = item.rect.height * density
                        val cornerDp = when {
                            isRoot -> 16f
                            item.depth == 1 -> 13f
                            else -> 11f
                        }
                        val corner = CornerRadius(cornerDp * density, cornerDp * density)

                        if (isSelected || isMatched) {
                            val haloPad = (if (isActiveMatch) 5.5f else 4.5f) * density
                            val haloColor = if (isMatched) {
                                colors.amber.copy(alpha = if (isActiveMatch) 0.35f else 0.22f)
                            } else {
                                colors.accent.copy(alpha = if (colors.isDark) 0.28f else 0.18f)
                            }
                            drawRoundRect(
                                color = haloColor,
                                topLeft = Offset(leftPx - haloPad, topPx - haloPad),
                                size = Size(widthPx + haloPad * 2f, heightPx + haloPad * 2f),
                                cornerRadius = CornerRadius((cornerDp + 4f) * density, (cornerDp + 4f) * density),
                            )
                        }

                        val fillColor = when {
                            isRoot -> nodeColor
                            item.depth == 1 -> colors.bgSurface
                            else -> colors.bgInset
                        }
                        drawRoundRect(
                            color = fillColor,
                            topLeft = Offset(leftPx, topPx),
                            size = Size(widthPx, heightPx),
                            cornerRadius = corner,
                        )

                        val borderColor = when {
                            isActiveMatch -> colors.amber
                            isSelected -> colors.accent
                            isMatched -> colors.amber.copy(alpha = 0.85f)
                            isRoot -> nodeColor
                            item.depth == 1 -> nodeColor.copy(alpha = 0.55f)
                            else -> colors.border
                        }
                        val borderW = (if (isSelected || isActiveMatch) 2.2f else if (item.depth <= 1 || isMatched) 1.5f else 1.1f) * density
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(leftPx, topPx),
                            size = Size(widthPx, heightPx),
                            cornerRadius = corner,
                            style = Stroke(width = borderW),
                        )

                        val dotOffsetPx = if (!isRoot) {
                            val dotRadius = 3.2f * density
                            val dotCx = leftPx + 11f * density
                            val dotCy = topPx + heightPx / 2f
                            drawCircle(color = nodeColor, radius = dotRadius, center = Offset(dotCx, dotCy))
                            10f * density
                        } else {
                            0f
                        }

                        val mountCount = mountedNodeCounts[item.node.id] ?: 0
                        val mountReservePx = if (mountCount > 0) 14f * density else 0f
                        if (mountCount > 0) {
                            val linkBadgeColor = if (isRoot) colors.onAccent else colors.accent
                            val cy = topPx + heightPx / 2f
                            val rightAnchor = leftPx + widthPx - 8f * density
                            val rW = 6.2f * density
                            val rH = 4.6f * density
                            drawRoundRect(
                                color = linkBadgeColor,
                                topLeft = Offset(rightAnchor - rW, cy - rH / 2f - 1.2f * density),
                                size = Size(rW, rH),
                                cornerRadius = CornerRadius(rH / 2f, rH / 2f),
                                style = Stroke(width = 1.35f * density),
                            )
                            drawRoundRect(
                                color = linkBadgeColor,
                                topLeft = Offset(rightAnchor - rW - 3.6f * density, cy - rH / 2f + 1.2f * density),
                                size = Size(rW, rH),
                                cornerRadius = CornerRadius(rH / 2f, rH / 2f),
                                style = Stroke(width = 1.35f * density),
                            )
                        }

                        val hasNote = item.node.notes.isNotBlank()
                        val noteReservePx = if (hasNote) 12f * density else 0f
                        if (hasNote) {
                            val markColor = if (isRoot) colors.onAccent.copy(alpha = 0.8f) else colors.textMuted
                            val markRight = leftPx + widthPx - 9f * density - mountReservePx
                            val markLeft = markRight - 7f * density
                            val midY = topPx + heightPx / 2f
                            drawLine(
                                color = markColor,
                                start = Offset(markLeft, midY - 2f * density),
                                end = Offset(markRight, midY - 2f * density),
                                strokeWidth = 1.4f * density,
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                color = markColor,
                                start = Offset(markLeft, midY + 2f * density),
                                end = Offset(markRight - 2.2f * density, midY + 2f * density),
                                strokeWidth = 1.4f * density,
                                cap = StrokeCap.Round,
                            )
                        }

                        val padH = (if (isRoot) 14f else 11f) * density
                        val padV = 4f * density
                        val innerLeft = leftPx + padH + dotOffsetPx
                        val innerRight = leftPx + widthPx - padH - noteReservePx - mountReservePx
                        val innerTop = topPx + padV
                        val innerBottom = topPx + heightPx - padV
                        val tl = item.textLayout
                        val availW = max(1f, innerRight - innerLeft)
                        val tx = if (isRoot) {
                            innerLeft + max(0f, (availW - tl.size.width) / 2f)
                        } else {
                            innerLeft
                        }
                        val ty = topPx + (heightPx - tl.size.height) / 2f

                        clipRect(
                            left = innerLeft,
                            top = innerTop,
                            right = max(innerLeft + 1f, innerRight),
                            bottom = max(innerTop + 1f, innerBottom),
                        ) {
                            drawText(textLayoutResult = tl, topLeft = Offset(tx, ty))
                        }

                        val badgeRect = item.collapseBadgeRect
                        if (badgeRect != null && item.hiddenDescendantCount > 0) {
                            val bLeft = badgeRect.left * density
                            val bTop = badgeRect.top * density
                            val bW = badgeRect.width * density
                            val bH = badgeRect.height * density
                            val bCorner = CornerRadius(bH / 2f, bH / 2f)
                            drawRoundRect(
                                color = nodeColor,
                                topLeft = Offset(bLeft, bTop),
                                size = Size(bW, bH),
                                cornerRadius = bCorner,
                            )
                            val badgeText = "+${item.hiddenDescendantCount}"
                            val badgeTl = textMeasurer.measure(
                                text = badgeText,
                                style = TextStyle(
                                    color = colors.onAccent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                            )
                            drawText(
                                textLayoutResult = badgeTl,
                                topLeft = Offset(
                                    x = bLeft + (bW - badgeTl.size.width) / 2f,
                                    y = bTop + (bH - badgeTl.size.height) / 2f,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
