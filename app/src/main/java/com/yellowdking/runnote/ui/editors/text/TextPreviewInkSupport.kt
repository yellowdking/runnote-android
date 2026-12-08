package com.yellowdking.runnote.ui.editors

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.yellowdking.runnote.data.ContinuousMobileWrapPlacement
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.MobileWrapBoundaryAction
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VideoAttachmentData
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.computeContinuousMobileWrapPlacement
import com.yellowdking.runnote.data.effectiveImageWrapLeftPct
import com.yellowdking.runnote.data.formatImageAltMeta
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.parseGfmTableCells
import com.yellowdking.runnote.data.parseImageAltMeta
import com.yellowdking.runnote.data.parseImageAltMetaFull
import com.yellowdking.runnote.data.resolveContinuousWrapEntryWidthPercent
import com.yellowdking.runnote.data.resolveImageWrapBadgeKey
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

private val STANDALONE_PREVIEW_STAGE_IMAGE_REGEX =
    Regex("""^\s*!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)\s*$""")

private val PREVIEW_INLINE_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_INLINE_VOICE_REGEX = Regex("""!\[([^\]]*)\]\(voice://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_INLINE_DOC_REGEX = Regex("""!\[([^\]]*)\]\(doc://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_INLINE_VIDEO_REGEX = Regex("""!\[([^\]]*)\]\(video://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_ORDERED_LIST_REGEX = Regex("""^(\d+)\.\s+(.*)$""")
private val PREVIEW_HR_LINE_REGEX = Regex("""^(-{3,}|\*{3,}|_{3,})\s*$""")
private val PREVIEW_HEADING_BREAK_REGEX = Regex("""^#{1,3}\s+.*$""")

internal fun isPlainWrappablePreviewLine(lines: List<String>, lineIndex: Int): Boolean {
    if (lineIndex !in lines.indices) return false
    val t = lines[lineIndex].trim()
    if (t.isEmpty()) return false
    if (t.startsWith("```") || t.startsWith("$$")) return false
    if (PREVIEW_HR_LINE_REGEX.matches(t)) return false
    if (PREVIEW_HEADING_BREAK_REGEX.matches(t) || t.startsWith("> ")) return false
    if (t.startsWith("- [ ] ") || t.startsWith("- [x] ", ignoreCase = true)) return false
    if (
        PREVIEW_INLINE_IMAGE_REGEX.containsMatchIn(t) ||
        PREVIEW_INLINE_VOICE_REGEX.containsMatchIn(t) ||
        PREVIEW_INLINE_DOC_REGEX.containsMatchIn(t) ||
        PREVIEW_INLINE_VIDEO_REGEX.containsMatchIn(t)
    ) {
        return false
    }
    if (lineIndex + 1 < lines.size && isGfmTableSeparator(lines[lineIndex + 1])) return false
    return true
}

internal fun isPlainWrappablePreviewStageLine(lines: List<String>, lineIndex: Int): Boolean {
    if (!isPlainWrappablePreviewLine(lines, lineIndex)) return false
    val t = lines[lineIndex].trim()
    if (t.startsWith("- ") || t.startsWith("* ")) return false
    if (PREVIEW_ORDERED_LIST_REGEX.matches(t)) return false
    return true
}

internal data class PreviewStageImageEntry(
    val anchored: UnifiedAnchoredImage,
    val selectionKey: String,
    val lineIndexInDoc: Int,
)

internal data class PreviewStageSliceSpec(
    val lineRange: IntRange,
    val paragraphs: List<String>,
    val images: List<PreviewStageImageEntry>,
)

internal fun collectUnifiedPreviewStageSlice(
    lines: List<String>,
    startIdx: Int,
    assetOccurrenceCounts: MutableMap<String, Int>,
): PreviewStageSliceSpec? {
    if (startIdx !in lines.indices) return null
    val firstTrimmed = lines[startIdx].trim()
    val firstIsImg = STANDALONE_PREVIEW_STAGE_IMAGE_REGEX.matches(lines[startIdx])
    val firstIsPlain = !firstIsImg && firstTrimmed.isNotEmpty() && isPlainWrappablePreviewStageLine(lines, startIdx)
    if (!firstIsImg && !firstIsPlain) return null

    var k = startIdx
    var lastContentIdx = -1
    var sawAnyImage = false
    while (k < lines.size) {
        val ln = lines[k]
        val t = ln.trim()
        when {
            STANDALONE_PREVIEW_STAGE_IMAGE_REGEX.matches(ln) -> {
                val m = STANDALONE_PREVIEW_STAGE_IMAGE_REGEX.matchEntire(ln)
                if (m != null && m.groupValues[2].isNotBlank()) {
                    sawAnyImage = true
                    lastContentIdx = k
                    k++
                } else {
                    break
                }
            }
            t.isEmpty() -> {
                k++
            }
            isPlainWrappablePreviewStageLine(lines, k) -> {
                lastContentIdx = k
                k++
            }
            else -> break
        }
    }

    if (!sawAnyImage || lastContentIdx < startIdx) return null

    val paragraphs = ArrayList<String>()
    val images = ArrayList<PreviewStageImageEntry>()
    var nextUid = 10_000L + startIdx * 100L
    for (lineIdx in startIdx..lastContentIdx) {
        val rawLn = lines[lineIdx]
        val imgMatch = STANDALONE_PREVIEW_STAGE_IMAGE_REGEX.matchEntire(rawLn)
        if (imgMatch != null) {
            val meta = parseImageAltMetaFull(imgMatch.groupValues[1])
            val rawAid = imgMatch.groupValues[2]
            val aidKey = rawAid.lowercase()
            val occurrence = assetOccurrenceCounts.getOrDefault(aidKey, 0)
            assetOccurrenceCounts[aidKey] = occurrence + 1
            val previewSelectionKey = "prev:$aidKey#$occurrence"
            images.add(
                PreviewStageImageEntry(
                    anchored = UnifiedAnchoredImage(
                        uid = nextUid++,
                        assetId = rawAid,
                        alt = meta.alt,
                        widthPercent = meta.widthPercent,
                        wrapMode = meta.wrapMode,
                        wrapXPct = meta.wrapXPct,
                        wrapYDp = meta.wrapYDp,
                        anchorParagraphIndex = paragraphs.size,
                    ),
                    selectionKey = previewSelectionKey,
                    lineIndexInDoc = lineIdx,
                )
            )
        } else {
            paragraphs.add(rawLn.trimEnd())
        }
    }

    return PreviewStageSliceSpec(
        lineRange = startIdx..lastContentIdx,
        paragraphs = paragraphs,
        images = images,
    )
}

internal fun serializePreviewStageSliceToMarkdownLines(
    paragraphs: List<String>,
    committedImages: List<UnifiedAnchoredImage>,
): Pair<List<String>, Map<Long, Int>> {
    val paraCount = paragraphs.size
    val outLines = ArrayList<String>(paraCount + committedImages.size)
    val imageLocalLineIndexByUid = HashMap<Long, Int>(committedImages.size)
    val imagesByAnchor = committedImages.groupBy { it.anchorParagraphIndex.coerceIn(0, paraCount) }
    for (p in 0..paraCount) {
        imagesByAnchor[p]?.forEach { img ->
            val formattedAlt = formatImageAltMeta(
                baseAlt = img.alt,
                widthPercent = img.widthPercent,
                wrapMode = img.wrapMode,
                wrapXPct = img.wrapXPct,
                wrapYDp = img.wrapYDp,
            )
            imageLocalLineIndexByUid[img.uid] = outLines.size
            outLines.add("![$formattedAlt](asset://${img.assetId})")
        }
        if (p < paraCount) {
            outLines.add(paragraphs[p])
        }
    }
    return outLines to imageLocalLineIndexByUid
}

internal fun collectConsecutiveWrappedPreviewParagraphLines(
    lines: List<String>,
    imageLineIdx: Int,
): Pair<IntRange, String>? {
    val pairedStartIdx = when {
        imageLineIdx + 1 < lines.size && lines[imageLineIdx + 1].trim().isNotEmpty() -> imageLineIdx + 1
        imageLineIdx + 2 < lines.size &&
            lines[imageLineIdx + 1].trim().isEmpty() &&
            lines[imageLineIdx + 2].trim().isNotEmpty() -> imageLineIdx + 2
        else -> -1
    }
    if (pairedStartIdx < 0 || !isPlainWrappablePreviewLine(lines, pairedStartIdx)) return null
    var endIdx = pairedStartIdx
    while (endIdx + 1 < lines.size && isPlainWrappablePreviewLine(lines, endIdx + 1)) {
        endIdx++
    }
    val combined = (pairedStartIdx..endIdx).joinToString("\n") { lines[it].trimEnd() }
    return (pairedStartIdx..endIdx) to combined
}

internal data class TextInkStroke(
    val kind: String, // "pen" | "highlighter"
    val color: Color,
    val widthDp: Float,
    val points: List<Offset>,
)

internal data class TextLaserSample(
    val pt: Offset,
    val timeMs: Long,
)

internal val TEXT_INK_PALETTE: List<Color> = listOf(
    Color(0xFFD94B4B),
    Color(0xFFE08A2E),
    Color(0xFF4B8B78),
    Color(0xFF3B7DD8),
    Color(0xFF232B27),
)

@Composable
internal fun InkAnnotationOverlayCanvas(
    activeTool: String, // "browse" | "pen" | "highlighter" | "laser" | "eraser"
    activeColor: Color,
    strokes: SnapshotStateList<TextInkStroke>,
    laserTrail: SnapshotStateList<TextLaserSample>? = null,
    modifier: Modifier = Modifier,
) {
    var activeStrokePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var frameNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val latestTool by rememberUpdatedState(activeTool)
    val latestColor by rememberUpdatedState(activeColor)

    LaunchedEffect(laserTrail?.size ?: 0) {
        val trail = laserTrail ?: return@LaunchedEffect
        if (trail.isEmpty()) return@LaunchedEffect
        while (trail.isNotEmpty()) {
            withFrameMillis {
                val now = System.currentTimeMillis()
                frameNowMs = now
                trail.removeAll { now - it.timeMs > 820L }
            }
        }
    }

    fun eraseNear(pt: Offset) {
        val radiusSq = 56f * 56f
        for (i in strokes.indices.reversed()) {
            val hit = strokes[i].points.any { p ->
                val dx = p.x - pt.x
                val dy = p.y - pt.y
                dx * dx + dy * dy <= radiusSq
            }
            if (hit) strokes.removeAt(i)
        }
    }

    Canvas(
        modifier = modifier.then(
            if (activeTool != "browse") {
                Modifier.pointerInput(activeTool) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val tool = latestTool
                        val col = latestColor
                        var pts = listOf(down.position)
                        when (tool) {
                            "eraser" -> eraseNear(down.position)
                            "laser" -> laserTrail?.add(TextLaserSample(down.position, System.currentTimeMillis()))
                            "pen", "highlighter" -> activeStrokePoints = pts
                        }
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            val pos = change.position
                            when (tool) {
                                "eraser" -> eraseNear(pos)
                                "laser" -> laserTrail?.add(TextLaserSample(pos, System.currentTimeMillis()))
                                "pen", "highlighter" -> {
                                    pts = pts + pos
                                    activeStrokePoints = pts
                                }
                            }
                        }
                        if ((tool == "pen" || tool == "highlighter") && pts.isNotEmpty()) {
                            strokes.add(
                                TextInkStroke(
                                    kind = tool,
                                    color = col,
                                    widthDp = if (tool == "highlighter") 18f else 3.5f,
                                    points = pts,
                                )
                            )
                            activeStrokePoints = emptyList()
                        }
                    }
                }
            } else {
                Modifier
            }
        ),
    ) {
        fun drawSmooth(pts: List<Offset>, color: Color, widthPx: Float, alpha: Float) {
            if (pts.isEmpty()) return
            if (pts.size == 1) {
                drawCircle(color = color, radius = widthPx * 0.5f, center = pts[0], alpha = alpha)
                return
            }
            val path = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size - 1) {
                    val mx = (pts[i].x + pts[i + 1].x) * 0.5f
                    val my = (pts[i].y + pts[i + 1].y) * 0.5f
                    quadraticBezierTo(pts[i].x, pts[i].y, mx, my)
                }
                lineTo(pts.last().x, pts.last().y)
            }
            drawPath(
                path = path,
                color = color,
                alpha = alpha,
                style = Stroke(width = widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        for (s in strokes) {
            drawSmooth(
                pts = s.points,
                color = s.color,
                widthPx = s.widthDp.dp.toPx(),
                alpha = if (s.kind == "highlighter") 0.36f else 0.96f,
            )
        }

        if (activeStrokePoints.isNotEmpty() && (activeTool == "pen" || activeTool == "highlighter")) {
            drawSmooth(
                pts = activeStrokePoints,
                color = activeColor,
                widthPx = (if (activeTool == "highlighter") 18f else 3.5f).dp.toPx(),
                alpha = if (activeTool == "highlighter") 0.36f else 0.96f,
            )
        }

        val trail = laserTrail
        if (trail != null) {
            val now = frameNowMs
            if (trail.size >= 2) {
                for (i in 1 until trail.size) {
                    val p0 = trail[i - 1]
                    val p1 = trail[i]
                    val age = ((now - p1.timeMs).coerceAtLeast(0L)) / 820f
                    val a = (1f - age).coerceIn(0f, 1f)
                    if (a > 0f) {
                        drawLine(
                            color = Color(0xFFFF3B30),
                            start = p0.pt,
                            end = p1.pt,
                            strokeWidth = (5f * (1f - age * 0.4f)).dp.toPx(),
                            cap = StrokeCap.Round,
                            alpha = a * 0.85f,
                        )
                    }
                }
            }
            trail.lastOrNull()?.let { tip ->
                val age = ((now - tip.timeMs).coerceAtLeast(0L)) / 820f
                val a = (1f - age).coerceIn(0f, 1f)
                if (a > 0f) {
                    drawCircle(color = Color(0xFFFF3B30), radius = 6.dp.toPx(), center = tip.pt, alpha = a)
                }
            }
        }
    }
}

@Composable
internal fun TextLockedPreviewSection(
    serializedMarkdown: String,
    embeds: List<TextEmbedItem>,
    hasLinkedDiagrams: Boolean,
    vault: VaultManager,
    voiceClips: List<VoiceClipData>,
    docAttachments: List<DocAttachmentData>,
    videoAttachments: List<VideoAttachmentData> = emptyList(),
    voiceConfig: VoiceConfig = VoiceConfig(),
    ocrBusyAssetId: String? = null,
    selectedImageKey: String? = null,
    onSelectImageKey: ((String?) -> Unit)? = null,
    onPreviewAssetItem: (TextEmbedItem) -> Unit,
    onToggleTodoLine: (Int) -> Unit,
    onUpdateDoc: (DocAttachmentData) -> Unit,
    onUpdateVideo: ((VideoAttachmentData) -> Unit)? = null,
    onOpenWikiLink: ((String) -> Unit)? = null,
    onDragImageStart: (() -> Unit)? = null,
    onResizeImageStart: (() -> Unit)? = null,
    onResizeImageAtLine: ((lineIndex: Int, matchRange: IntRange, baseAlt: String, assetId: String, wrapMode: String, nextWidthPercent: Int) -> Unit)? = null,
    onResizeUnreferencedAsset: ((assetId: String, nextWidthPercent: Int) -> Unit)? = null,
    onWrapImageAtLine: ((lineIndex: Int, matchRange: IntRange, baseAlt: String, assetId: String, currentWidthPercent: Int, nextWrapMode: String) -> Unit)? = null,
    onContinuousPlacementImageAtLine: ((lineIndex: Int, assetId: String, placement: ContinuousMobileWrapPlacement) -> Unit)? = null,
    onCommitPreviewMarkdown: ((nextMarkdown: String, nextSelectedImageKey: String?) -> Unit)? = null,
    onWrapUnreferencedAsset: ((assetId: String, nextWrapMode: String) -> Unit)? = null,
    onMoveImageAtLine: ((lineIndex: Int, assetId: String, direction: Int) -> Unit)? = null,
    onOcrAsset: ((assetId: String) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    var inkTool by remember { mutableStateOf("browse") }
    var inkColor by remember { mutableStateOf(TEXT_INK_PALETTE[0]) }
    val inkStrokes = remember { mutableStateListOf<TextInkStroke>() }

    LaunchedEffect(inkTool) {
        if (inkTool != "browse" && selectedImageKey != null) {
            onSelectImageKey?.invoke(null)
        }
    }

    val inlineReferencedIds = remember(serializedMarkdown) {
        PREVIEW_INLINE_IMAGE_REGEX.findAll(serializedMarkdown).map { it.groupValues[2].lowercase() }.toSet()
    }
    val unreferencedEmbeds = remember(embeds, inlineReferencedIds) {
        embeds.filterNot { it.assetId.lowercase() in inlineReferencedIds }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf(
            "browse" to "阅读",
            "pen" to "画笔",
            "highlighter" to "荧光笔",
            "eraser" to "橡皮",
        ).forEach { (key, label) ->
            val selected = inkTool == key
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = if (selected) colors.accentSoft else colors.bgSurface,
                border = BorderStroke(1.dp, if (selected) colors.accent else colors.borderSubtle),
                modifier = Modifier
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable { inkTool = key },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) colors.accent else colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        if (inkTool == "pen" || inkTool == "highlighter") {
            TEXT_INK_PALETTE.forEach { c ->
                val selected = inkColor == c
                Box(
                    modifier = Modifier
                        .size(if (selected) 20.dp else 16.dp)
                        .clip(CircleShape)
                        .background(c)
                        .then(if (selected) Modifier.border(2.dp, colors.bgSurface, CircleShape) else Modifier)
                        .clickable { inkColor = c },
                )
            }
        }
        if (inkStrokes.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable { inkStrokes.clear() },
            ) {
                Text(
                    text = "清除笔迹",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            MarkdownPreviewView(
                markdown = serializedMarkdown,
                vault = vault,
                onPreviewAsset = { assetId ->
                    val target = embeds.firstOrNull { it.assetId == assetId }
                        ?: TextEmbedItem(assetId, "image/png", "image")
                    onPreviewAssetItem(target)
                },
                onToggleTodoLine = onToggleTodoLine,
                voiceClips = voiceClips,
                docAttachments = docAttachments,
                videoAttachments = videoAttachments,
                voiceConfig = voiceConfig,
                ocrBusyAssetId = ocrBusyAssetId,
                selectedImageKey = if (inkTool == "browse") selectedImageKey else null,
                onSelectImageKey = if (inkTool == "browse") onSelectImageKey else null,
                onUpdateDoc = onUpdateDoc,
                onUpdateVideo = onUpdateVideo,
                onOpenWikiLink = onOpenWikiLink,
                onDragImageStart = if (inkTool == "browse") (onDragImageStart ?: onResizeImageStart) else null,
                onResizeImageStart = if (inkTool == "browse") onResizeImageStart else null,
                onResizeImageAtLine = if (inkTool == "browse") onResizeImageAtLine else null,
                onWrapImageAtLine = if (inkTool == "browse") onWrapImageAtLine else null,
                onContinuousPlacementImageAtLine = if (inkTool == "browse") onContinuousPlacementImageAtLine else null,
                onCommitPreviewMarkdown = if (inkTool == "browse") onCommitPreviewMarkdown else null,
                onMoveImageAtLine = if (inkTool == "browse") onMoveImageAtLine else null,
                onOcrAsset = if (inkTool == "browse") onOcrAsset else null,
                modifier = Modifier.fillMaxWidth(),
            )

            if (unreferencedEmbeds.isNotEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = if (hasLinkedDiagrams) 8.dp else 32.dp),
                ) {
                    for (item in unreferencedEmbeds) {
                        val unrefKey = "prev:${item.assetId.trim().lowercase()}#0"
                        InlineAssetImageBlock(
                            assetId = item.assetId,
                            vault = vault,
                            onClick = { onPreviewAssetItem(item) },
                            ocrBusy = ocrBusyAssetId != null && ocrBusyAssetId.equals(item.assetId, ignoreCase = true),
                            isSelected = inkTool == "browse" && selectedImageKey == unrefKey,
                            onSelect = if (inkTool == "browse" && onSelectImageKey != null) {
                                { onSelectImageKey(unrefKey) }
                            } else {
                                null
                            },
                            readOnly = inkTool != "browse",
                            onDragStart = if (inkTool == "browse") (onDragImageStart ?: onResizeImageStart) else null,
                            onResizeStart = if (inkTool == "browse") onResizeImageStart else null,
                            onResizeChange = if (inkTool == "browse" && onResizeUnreferencedAsset != null) {
                                { nextPct -> onResizeUnreferencedAsset(item.assetId, nextPct) }
                            } else {
                                null
                            },
                            onWrapChange = if (inkTool == "browse" && onWrapUnreferencedAsset != null) {
                                { nextWrap -> onWrapUnreferencedAsset(item.assetId, nextWrap) }
                            } else {
                                null
                            },
                            onLongPressOcr = if (inkTool == "browse" && onOcrAsset != null) {
                                { onOcrAsset(item.assetId) }
                            } else {
                                null
                            },
                        )
                    }
                }
            } else if (!hasLinkedDiagrams) {
                Spacer(Modifier.height(32.dp))
            }
        }

        if (inkTool != "browse" || inkStrokes.isNotEmpty()) {
            InkAnnotationOverlayCanvas(
                activeTool = inkTool,
                activeColor = inkColor,
                strokes = inkStrokes,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

@Composable
internal fun MarkdownPreviewView(
    markdown: String,
    vault: VaultManager,
    onPreviewAsset: (String) -> Unit,
    onToggleTodoLine: (Int) -> Unit,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    voiceClips: List<VoiceClipData> = emptyList(),
    docAttachments: List<DocAttachmentData> = emptyList(),
    videoAttachments: List<VideoAttachmentData> = emptyList(),
    voiceConfig: VoiceConfig = VoiceConfig(),
    ocrBusyAssetId: String? = null,
    selectedImageKey: String? = null,
    onSelectImageKey: ((String?) -> Unit)? = null,
    onUpdateDoc: ((DocAttachmentData) -> Unit)? = null,
    onUpdateVideo: ((VideoAttachmentData) -> Unit)? = null,
    onOpenWikiLink: ((String) -> Unit)? = null,
    onDragImageStart: (() -> Unit)? = null,
    onResizeImageStart: (() -> Unit)? = null,
    onResizeImageAtLine: ((lineIndex: Int, matchRange: IntRange, baseAlt: String, assetId: String, wrapMode: String, nextWidthPercent: Int) -> Unit)? = null,
    onWrapImageAtLine: ((lineIndex: Int, matchRange: IntRange, baseAlt: String, assetId: String, currentWidthPercent: Int, nextWrapMode: String) -> Unit)? = null,
    onContinuousPlacementImageAtLine: ((lineIndex: Int, assetId: String, placement: ContinuousMobileWrapPlacement) -> Unit)? = null,
    onCommitPreviewMarkdown: ((nextMarkdown: String, nextSelectedImageKey: String?) -> Unit)? = null,
    onMoveImageAtLine: ((lineIndex: Int, assetId: String, direction: Int) -> Unit)? = null,
    onOcrAsset: ((assetId: String) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    if (markdown.isBlank()) {
        Text(
            text = "暂无正文",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.textMuted,
            modifier = modifier,
        )
        return
    }
    val parentContainerBounds = LocalNoteBodyContainerBounds.current
    var measuredBounds by remember { mutableStateOf(NoteBodyContainerBounds()) }
    val effectiveBounds = if (parentContainerBounds.widthPx > 1f) parentContainerBounds else measuredBounds
    var internalSelectedPreviewImageKey by remember { mutableStateOf<String?>(null) }
    val effectiveSelectedKey = if (onSelectImageKey != null) selectedImageKey else internalSelectedPreviewImageKey
    val effectiveOnSelectKey: ((String?) -> Unit)? = when {
        readOnly -> null
        onSelectImageKey != null -> onSelectImageKey
        onCommitPreviewMarkdown != null || onWrapImageAtLine != null || onMoveImageAtLine != null || onResizeImageAtLine != null -> { nextKey ->
            internalSelectedPreviewImageKey = nextKey
        }
        else -> null
    }
    val clearSelectionFallback: (() -> Unit)? = if (effectiveSelectedKey != null && effectiveOnSelectKey != null) {
        { effectiveOnSelectKey(null) }
    } else {
        null
    }
    val highlightBg = colors.amber.copy(alpha = 0.28f)
    val lines = remember(markdown) { markdown.split('\n') }
    CompositionLocalProvider(LocalNoteBodyContainerBounds provides effectiveBounds) {
    Column(
        modifier = modifier.onGloballyPositioned { coords ->
            measuredBounds = NoteBodyContainerBounds(
                leftInRootPx = coords.positionInRoot().x,
                widthPx = coords.size.width.toFloat(),
            )
        },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        var inCodeBlock = false
        val codeBuffer = mutableListOf<String>()
        var inMathBlock = false
        val mathBuffer = mutableListOf<String>()
        val assetOccurrenceCounts = HashMap<String, Int>()
        var idx = 0

        while (idx < lines.size) {
            val rawLine = lines[idx]
            val trimmed = rawLine.trimStart()
            if (trimmed.startsWith("```")) {
                if (!inCodeBlock) {
                    inCodeBlock = true
                    codeBuffer.clear()
                } else {
                    inCodeBlock = false
                    val codeText = codeBuffer.joinToString("\n")
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = codeText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            color = colors.textPrimary,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                idx++
            } else if (inCodeBlock) {
                codeBuffer.add(rawLine)
                idx++
            } else if (trimmed.trim() == "$$") {
                if (!inMathBlock) {
                    inMathBlock = true
                    mathBuffer.clear()
                } else {
                    inMathBlock = false
                    val exprText = mathBuffer.joinToString("\n").trim()
                    if (exprText.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            color = colors.bgInset,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = exprText,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Italic,
                                ),
                                color = colors.textPrimary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
                idx++
            } else if (inMathBlock) {
                mathBuffer.add(rawLine)
                idx++
            } else if (trimmed.startsWith("$$") && trimmed.trimEnd().endsWith("$$") && trimmed.trim().length > 4) {
                val singleMath = trimmed.trim().removeSurrounding("$$").trim()
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = singleMath,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                        ),
                        color = colors.textPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
                idx++
            } else if (idx + 1 < lines.size && isGfmTableSeparator(lines[idx + 1])) {
                val headerCells = parseGfmTableCells(trimmed)
                val sepCells = parseGfmTableCells(lines[idx + 1])
                if (headerCells != null && sepCells != null && headerCells.size == sepCells.size) {
                    val colCount = headerCells.size
                    idx += 2
                    val tableRows = mutableListOf<List<String>>()
                    while (idx < lines.size) {
                        val rowTrimmed = lines[idx].trim()
                        if (rowTrimmed.isEmpty() || rowTrimmed.startsWith("```") || PREVIEW_HEADING_BREAK_REGEX.matches(rowTrimmed)) {
                            break
                        }
                        val rowCells = parseGfmTableCells(rowTrimmed) ?: break
                        tableRows.add((0 until colCount).map { c -> rowCells.getOrElse(c) { "" } })
                        idx++
                    }
                    GfmTablePreviewBlock(
                        headers = headerCells,
                        rows = tableRows,
                        accent = colors.accent,
                        codeBg = colors.bgInset,
                        highlightBg = highlightBg,
                        onOpenWikiLink = onOpenWikiLink,
                    )
                } else {
                    WikiLinkAnnotatedText(
                        text = parseInlineMarkdown(rawLine.trimEnd(), colors.accent, colors.bgInset, highlightBg),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary,
                        onOpenWikiLink = onOpenWikiLink,
                        onFallbackClick = clearSelectionFallback,
                    )
                    idx++
                }
            } else if (PREVIEW_HR_LINE_REGEX.matches(trimmed)) {
                HorizontalDivider(
                    color = colors.border,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                idx++
            } else {
                val unifiedStageSlice = collectUnifiedPreviewStageSlice(
                    lines = lines,
                    startIdx = idx,
                    assetOccurrenceCounts = assetOccurrenceCounts,
                )
                if (unifiedStageSlice != null) {
                    key("preview_unified_stage_${unifiedStageSlice.lineRange.first}") {
                        UnifiedPreviewTextAndImagesStage(
                            fullDocumentLines = lines,
                            sliceSpec = unifiedStageSlice,
                            vault = vault,
                            accent = colors.accent,
                            codeBg = colors.bgInset,
                            highlightBg = highlightBg,
                            textColor = colors.textPrimary,
                            ocrBusyAssetId = ocrBusyAssetId,
                            selectedImageKey = if (!readOnly) effectiveSelectedKey else null,
                            onSelectImageKey = effectiveOnSelectKey,
                            readOnly = readOnly,
                            onPreviewAsset = onPreviewAsset,
                            onOpenWikiLink = onOpenWikiLink,
                            onFallbackTextClick = clearSelectionFallback,
                            onDragStart = if (!readOnly) (onDragImageStart ?: onResizeImageStart) else null,
                            onResizeStart = if (!readOnly) onResizeImageStart else null,
                            onCommitPreviewMarkdown = if (!readOnly) onCommitPreviewMarkdown else null,
                            onResizeImageAtLine = if (!readOnly) onResizeImageAtLine else null,
                            onOcrAsset = if (!readOnly) onOcrAsset else null,
                        )
                    }
                    idx = unifiedStageSlice.lineRange.last + 1
                    continue
                }

                val lineIdx = idx
                val voiceMatches = PREVIEW_INLINE_VOICE_REGEX.findAll(trimmed).toList()
                val docMatches = PREVIEW_INLINE_DOC_REGEX.findAll(trimmed).toList()
                val videoMatches = PREVIEW_INLINE_VIDEO_REGEX.findAll(trimmed).toList()
                val imgMatches = PREVIEW_INLINE_IMAGE_REGEX.findAll(trimmed).toList()
                val textWithoutImages = if (
                    imgMatches.isNotEmpty() || voiceMatches.isNotEmpty() || docMatches.isNotEmpty() || videoMatches.isNotEmpty()
                ) {
                    PREVIEW_INLINE_VIDEO_REGEX.replace(
                        PREVIEW_INLINE_DOC_REGEX.replace(
                            PREVIEW_INLINE_VOICE_REGEX.replace(
                                PREVIEW_INLINE_IMAGE_REGEX.replace(trimmed, ""),
                                "",
                            ),
                            "",
                        ),
                        "",
                    ).trim()
                } else {
                    trimmed
                }

                if (textWithoutImages.isNotEmpty()) {
                    val orderedMatch = PREVIEW_ORDERED_LIST_REGEX.matchEntire(textWithoutImages)
                    if (textWithoutImages.startsWith("- [ ] ") || textWithoutImages.startsWith("- [x] ", ignoreCase = true)) {
                        val checked = textWithoutImages.startsWith("- [x] ", ignoreCase = true)
                        val label = textWithoutImages.drop(6)
                        val toggleClick: (() -> Unit)? = if (!readOnly) { { onToggleTodoLine(lineIdx) } } else null
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.xs))
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                contentDescription = null,
                                tint = if (checked) colors.accent else colors.textMuted,
                                modifier = Modifier
                                    .size(20.dp)
                                    .then(if (toggleClick != null) Modifier.clickable(onClick = toggleClick) else Modifier),
                            )
                            WikiLinkAnnotatedText(
                                text = parseInlineMarkdown(label, colors.accent, colors.bgInset, highlightBg),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    textDecoration = if (checked) TextDecoration.LineThrough else TextDecoration.None,
                                ),
                                color = if (checked) colors.textMuted else colors.textPrimary,
                                onOpenWikiLink = onOpenWikiLink,
                                onFallbackClick = toggleClick,
                            )
                        }
                    } else if (textWithoutImages.startsWith("# ")) {
                        WikiLinkAnnotatedText(
                            text = parseInlineMarkdown(textWithoutImages.drop(2), colors.accent, colors.bgInset, highlightBg),
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            onOpenWikiLink = onOpenWikiLink,
                            onFallbackClick = clearSelectionFallback,
                        )
                    } else if (textWithoutImages.startsWith("## ")) {
                        WikiLinkAnnotatedText(
                            text = parseInlineMarkdown(textWithoutImages.drop(3), colors.accent, colors.bgInset, highlightBg),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            onOpenWikiLink = onOpenWikiLink,
                            onFallbackClick = clearSelectionFallback,
                        )
                    } else if (textWithoutImages.startsWith("### ")) {
                        WikiLinkAnnotatedText(
                            text = parseInlineMarkdown(textWithoutImages.drop(4), colors.accent, colors.bgInset, highlightBg),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            onOpenWikiLink = onOpenWikiLink,
                            onFallbackClick = clearSelectionFallback,
                        )
                    } else if (textWithoutImages.startsWith("> ")) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.xs),
                            color = colors.bgInset,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(modifier = Modifier.padding(10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(20.dp)
                                        .background(colors.accent, RoundedCornerShape(999.dp)),
                                )
                                Spacer(Modifier.width(10.dp))
                                WikiLinkAnnotatedText(
                                    text = parseInlineMarkdown(textWithoutImages.drop(2), colors.accent, colors.bgSurface, highlightBg),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textSecondary,
                                    onOpenWikiLink = onOpenWikiLink,
                                    onFallbackClick = clearSelectionFallback,
                                )
                            }
                        }
                    } else if (textWithoutImages.startsWith("- ") || textWithoutImages.startsWith("* ")) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(start = 4.dp),
                        ) {
                            Text("•", style = MaterialTheme.typography.bodyLarge, color = colors.accent)
                            WikiLinkAnnotatedText(
                                text = parseInlineMarkdown(textWithoutImages.drop(2), colors.accent, colors.bgInset, highlightBg),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary,
                                onOpenWikiLink = onOpenWikiLink,
                                onFallbackClick = clearSelectionFallback,
                            )
                        }
                    } else if (orderedMatch != null) {
                        val num = orderedMatch.groupValues[1]
                        val itemText = orderedMatch.groupValues[2]
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(start = 4.dp),
                        ) {
                            Text(
                                text = "$num.",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = colors.accent,
                            )
                            WikiLinkAnnotatedText(
                                text = parseInlineMarkdown(itemText, colors.accent, colors.bgInset, highlightBg),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary,
                                onOpenWikiLink = onOpenWikiLink,
                                onFallbackClick = clearSelectionFallback,
                            )
                        }
                    } else {
                        WikiLinkAnnotatedText(
                            text = parseInlineMarkdown(
                                PREVIEW_INLINE_IMAGE_REGEX.replace(rawLine, "").trimEnd(),
                                colors.accent,
                                colors.bgInset,
                                highlightBg,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textPrimary,
                            onOpenWikiLink = onOpenWikiLink,
                            onFallbackClick = clearSelectionFallback,
                        )
                    }
                }

                if (
                    textWithoutImages.isEmpty() &&
                    imgMatches.size == 1 &&
                    voiceMatches.isEmpty() &&
                    docMatches.isEmpty() &&
                    videoMatches.isEmpty()
                ) {
                    val onlyMatch = imgMatches[0]
                    val imgMeta = parseImageAltMetaFull(onlyMatch.groupValues[1])
                    val baseAlt = imgMeta.alt
                    val imgW = imgMeta.widthPercent
                    val imgWrap = imgMeta.wrapMode
                    val onlyAid = onlyMatch.groupValues[2]
                    if (onlyAid.isNotBlank()) {
                        val aidKey = onlyAid.lowercase()
                        val occurrence = assetOccurrenceCounts.getOrDefault(aidKey, 0)
                        assetOccurrenceCounts[aidKey] = occurrence + 1
                        val previewSelectionKey = "prev:$aidKey#$occurrence"
                        val candidateBelowParagraphs = collectConsecutiveWrappedPreviewParagraphLines(lines, idx)
                        val wrappedParagraphs = if (imgWrap == "left" || imgWrap == "right") {
                            candidateBelowParagraphs
                        } else {
                            null
                        }
                        val hasPrevText = run {
                            var p = idx - 1
                            while (p >= 0 && lines[p].trim().isEmpty()) p--
                            isPlainWrappablePreviewLine(lines, p)
                        }
                        val hasNextText = candidateBelowParagraphs != null
                        val canUp = !readOnly &&
                            onMoveImageAtLine != null &&
                            canMoveMarkdownImageLine(lines, lineIdx, onlyAid, -1)
                        val canDown = !readOnly &&
                            onMoveImageAtLine != null &&
                            canMoveMarkdownImageLine(lines, lineIdx, onlyAid, 1)
                        val isBusy = ocrBusyAssetId != null && ocrBusyAssetId.equals(onlyAid, ignoreCase = true)

                        key("preview_img_${aidKey}_$occurrence") {
                            PreviewImageWithSquareWrapBlock(
                                assetId = onlyAid,
                                imgW = imgW,
                                imgWrap = imgWrap,
                                imgWrapXPct = imgMeta.wrapXPct,
                                imgWrapYDp = imgMeta.wrapYDp,
                                wrappedMarkdownText = wrappedParagraphs?.second,
                                hasPrevPlainText = hasPrevText,
                                hasNextPlainText = hasNextText,
                                vault = vault,
                                accent = colors.accent,
                                codeBg = colors.bgInset,
                                highlightBg = highlightBg,
                                textColor = colors.textPrimary,
                                ocrBusy = isBusy,
                                isSelected = !readOnly && effectiveSelectedKey == previewSelectionKey,
                                onSelect = if (!readOnly && effectiveOnSelectKey != null) {
                                    { effectiveOnSelectKey(previewSelectionKey) }
                                } else {
                                    null
                                },
                                readOnly = readOnly,
                                canMoveUp = canUp,
                                canMoveDown = canDown,
                                onPreviewAsset = { onPreviewAsset(onlyAid) },
                                onOpenWikiLink = onOpenWikiLink,
                                onFallbackTextClick = clearSelectionFallback,
                                onDragStart = if (!readOnly) (onDragImageStart ?: onResizeImageStart) else null,
                                onResizeStart = if (!readOnly) onResizeImageStart else null,
                                onResizeChange = if (!readOnly && onResizeImageAtLine != null) {
                                    { nextPct ->
                                        onResizeImageAtLine(lineIdx, onlyMatch.range, baseAlt, onlyAid, imgWrap, nextPct)
                                    }
                                } else {
                                    null
                                },
                                onWrapChange = if (!readOnly && onWrapImageAtLine != null) {
                                    { nextWrap ->
                                        onWrapImageAtLine(lineIdx, onlyMatch.range, baseAlt, onlyAid, imgW, nextWrap)
                                    }
                                } else {
                                    null
                                },
                                onContinuousPlacementChange = if (!readOnly && onContinuousPlacementImageAtLine != null) {
                                    { placement ->
                                        onContinuousPlacementImageAtLine(lineIdx, onlyAid, placement)
                                    }
                                } else {
                                    null
                                },
                                onMoveUp = if (!readOnly && onMoveImageAtLine != null) {
                                    { onMoveImageAtLine(lineIdx, onlyAid, -1) }
                                } else {
                                    null
                                },
                                onMoveDown = if (!readOnly && onMoveImageAtLine != null) {
                                    { onMoveImageAtLine(lineIdx, onlyAid, 1) }
                                } else {
                                    null
                                },
                                onLongPressOcr = if (!readOnly && onOcrAsset != null) {
                                    { onOcrAsset(onlyAid) }
                                } else {
                                    null
                                },
                            )
                        }

                        idx = if (wrappedParagraphs != null) wrappedParagraphs.first.last + 1 else idx + 1
                        continue
                    }
                }

                for (match in imgMatches) {
                    val (baseAlt, imgW, imgWrap) = parseImageAltMeta(match.groupValues[1])
                    val assetId = match.groupValues[2]
                    if (assetId.isNotBlank()) {
                        val aidKey = assetId.lowercase()
                        val occurrence = assetOccurrenceCounts.getOrDefault(aidKey, 0)
                        assetOccurrenceCounts[aidKey] = occurrence + 1
                        val previewSelectionKey = "prev:$aidKey#$occurrence"
                        val isSideAligned = imgWrap == "left" || imgWrap == "right"
                        val effW = if (isSideAligned) imgW.coerceIn(20, 65) else imgW.coerceIn(20, 100)
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = when (imgWrap) {
                                "left" -> Alignment.CenterStart
                                "right" -> Alignment.CenterEnd
                                else -> Alignment.Center
                            },
                        ) {
                            InlineAssetImageBlock(
                                assetId = assetId,
                                vault = vault,
                                onClick = { onPreviewAsset(assetId) },
                                widthFraction = effW / 100f,
                                wrapMode = if (isSideAligned) imgWrap else "none",
                                ocrBusy = ocrBusyAssetId != null && ocrBusyAssetId.equals(assetId, ignoreCase = true),
                                isSelected = !readOnly && effectiveSelectedKey == previewSelectionKey,
                                onSelect = if (!readOnly && effectiveOnSelectKey != null) {
                                    { effectiveOnSelectKey(previewSelectionKey) }
                                } else {
                                    null
                                },
                                readOnly = readOnly,
                                onDragStart = if (!readOnly) (onDragImageStart ?: onResizeImageStart) else null,
                                onResizeStart = if (!readOnly) onResizeImageStart else null,
                                onResizeChange = if (!readOnly && onResizeImageAtLine != null) {
                                    { nextPct ->
                                        onResizeImageAtLine(lineIdx, match.range, baseAlt, assetId, imgWrap, nextPct)
                                    }
                                } else {
                                    null
                                },
                                onWrapChange = if (!readOnly && onWrapImageAtLine != null) {
                                    { nextWrap ->
                                        onWrapImageAtLine(lineIdx, match.range, baseAlt, assetId, imgW, nextWrap)
                                    }
                                } else {
                                    null
                                },
                                onLongPressOcr = if (!readOnly && onOcrAsset != null) {
                                    { onOcrAsset(assetId) }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
                for (vm in voiceMatches) {
                    val vid = vm.groupValues[2]
                    val targetClip = voiceClips.firstOrNull { it.id == vid }
                    if (targetClip != null) {
                        VoiceClipCard(
                            clip = targetClip,
                            voiceConfig = VoiceConfig(),
                            vault = vault,
                            compact = true,
                            readOnly = true,
                            onUpdateClip = { _, _ -> },
                            onMessage = {},
                        )
                    }
                }
                for (dm in docMatches) {
                    val did = dm.groupValues[2]
                    val targetDoc = docAttachments.firstOrNull { it.id == did }
                    if (targetDoc != null) {
                        InlineDocAttachmentCard(
                            doc = targetDoc,
                            vault = vault,
                            readOnly = readOnly || onUpdateDoc == null,
                            onUpdateDoc = onUpdateDoc,
                        )
                    }
                }
                for (vdm in videoMatches) {
                    val vid = vdm.groupValues[2]
                    val targetVideo = videoAttachments.firstOrNull { it.id == vid }
                    if (targetVideo != null) {
                        InlineVideoAttachmentCard(
                            video = targetVideo,
                            vault = vault,
                            voiceConfig = voiceConfig,
                            readOnly = readOnly || onUpdateVideo == null,
                            onUpdateVideo = onUpdateVideo,
                        )
                    }
                }
                idx++
            }
        }
        if (inCodeBlock && codeBuffer.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.sm),
                color = colors.bgInset,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = codeBuffer.joinToString("\n"),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = colors.textPrimary,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
    }
}

@Composable
private fun UnifiedPreviewTextAndImagesStage(
    fullDocumentLines: List<String>,
    sliceSpec: PreviewStageSliceSpec,
    vault: VaultManager,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
    textColor: Color,
    ocrBusyAssetId: String?,
    selectedImageKey: String?,
    onSelectImageKey: ((String?) -> Unit)?,
    readOnly: Boolean,
    onPreviewAsset: (String) -> Unit,
    onOpenWikiLink: ((String) -> Unit)?,
    onFallbackTextClick: (() -> Unit)?,
    onDragStart: (() -> Unit)?,
    onResizeStart: (() -> Unit)?,
    onCommitPreviewMarkdown: ((nextMarkdown: String, nextSelectedImageKey: String?) -> Unit)?,
    onResizeImageAtLine: ((lineIndex: Int, matchRange: IntRange, baseAlt: String, assetId: String, wrapMode: String, nextWidthPercent: Int) -> Unit)?,
    onOcrAsset: ((assetId: String) -> Unit)?,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val bodyStyle = MaterialTheme.typography.bodyLarge
    val stageCoordsHolder = remember { CoordsHolder() }

    val combinedMarkdownText = remember(sliceSpec.paragraphs) {
        sliceSpec.paragraphs.joinToString("\n")
    }
    val fullAnnotated = remember(combinedMarkdownText, accent, codeBg, highlightBg) {
        if (combinedMarkdownText.isEmpty()) {
            AnnotatedString("")
        } else {
            parseInlineMarkdown(combinedMarkdownText, accent, codeBg, highlightBg)
        }
    }
    val anchoredImages = remember(sliceSpec.images) {
        sliceSpec.images.map { it.anchored }
    }

    var actualTextBottomDp by remember { mutableFloatStateOf(0f) }
    var measuredParaBottomsDp by remember { mutableStateOf<List<Float>>(emptyList()) }
    val imageHeightsPxByUid = remember { mutableStateMapOf<Long, Int>() }

    // Zero Markdown mutation mid-drag; commit once on finger release!
    var activeDragState by remember { mutableStateOf<UnifiedStageActiveDrag?>(null) }
    var frozenNonDraggedTopsDp by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    var activePinchState by remember { mutableStateOf<Pair<Long, Float>?>(null) }
    var lastDragBadgeKey by remember { mutableStateOf<String?>(null) }

    val imageHeightsDpMap = remember(imageHeightsPxByUid.toMap(), density.density) {
        imageHeightsPxByUid.mapValues { (_, px) ->
            if (px > 0) (px / density.density).coerceAtLeast(56f) else 110f
        }
    }

    val latestFullLines by rememberUpdatedState(fullDocumentLines)
    val latestSliceSpec by rememberUpdatedState(sliceSpec)
    val latestAnchoredImages by rememberUpdatedState(anchoredImages)
    val latestTextBottomDp by rememberUpdatedState(actualTextBottomDp)
    val latestParaBottomsDp by rememberUpdatedState(measuredParaBottomsDp)
    val latestActiveDrag by rememberUpdatedState(activeDragState)
    val latestSelectedKey by rememberUpdatedState(selectedImageKey)
    val latestOnCommitMarkdown by rememberUpdatedState(onCommitPreviewMarkdown)
    val latestOnResizeAtLine by rememberUpdatedState(onResizeImageAtLine)

    fun buildReplacedDocumentMarkdown(
        nextSliceLines: List<String>,
        spec: PreviewStageSliceSpec,
        docLines: List<String>,
    ): String {
        val out = ArrayList<String>(docLines.size - (spec.lineRange.last - spec.lineRange.first + 1) + nextSliceLines.size)
        for (i in 0 until spec.lineRange.first.coerceIn(0, docLines.size)) {
            out.add(docLines[i])
        }
        out.addAll(nextSliceLines)
        for (i in (spec.lineRange.last + 1) until docLines.size) {
            out.add(docLines[i])
        }
        return out.joinToString("\n")
    }

    CompositionLocalProvider(LocalUnifiedImageStageCoords provides stageCoordsHolder) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    stageCoordsHolder.coords = coords
                },
        ) {
            val containerMaxWidth = maxWidth
            val containerWidthDp = containerMaxWidth.value.coerceAtLeast(120f)
            val containerWidthPx = with(density) { containerMaxWidth.toPx() }.coerceAtLeast(120f)
            val densityScale = density.density

            val stageLayouts = computeUnifiedStageImageLayouts(
                paragraphs = sliceSpec.paragraphs,
                images = anchoredImages,
                paragraphNaturalBottomsDp = measuredParaBottomsDp,
                imageHeightsDpByUid = imageHeightsDpMap,
                containerWidthDp = containerWidthDp,
                densityScale = densityScale,
                activeDrag = activeDragState,
                activePinch = activePinchState,
                frozenNonDraggedTopsDp = frozenNonDraggedTopsDp,
            )
            val layoutsByUid = remember(stageLayouts) { stageLayouts.associateBy { it.uid } }
            val latestLayoutsByUid by rememberUpdatedState(layoutsByUid)

            val exclusionBoxes = remember(stageLayouts) {
                stageLayouts.mapNotNull { it.exclusionBox }
            }
            val maxImagesBottomDp = stageLayouts.maxOfOrNull { it.topDp + it.heightDp + 8f } ?: 56f
            val minStageHeightDp = maxOf(56.dp, maxImagesBottomDp.dp)

            if (sliceSpec.paragraphs.any { it.isNotEmpty() }) {
                key("preview_unified_txt") {
                    FourSidedWrappedPreviewText(
                        annotatedText = fullAnnotated,
                        style = bodyStyle,
                        textColor = textColor,
                        containerWidthPx = containerWidthPx,
                        exclusionBoxes = exclusionBoxes,
                        minHeightDp = minStageHeightDp,
                        onOpenWikiLink = onOpenWikiLink,
                        onFallbackClick = onFallbackTextClick,
                        onTextBottomDpChanged = { actualTextBottomDp = it },
                        onParagraphNaturalBottomsDpChanged = { measuredParaBottomsDp = it },
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minStageHeightDp),
                    contentAlignment = Alignment.Center,
                ) {}
            }

            for (entry in sliceSpec.images) {
                val img = entry.anchored
                val imgUid = img.uid
                val layoutInfo = layoutsByUid[imgUid] ?: continue
                val selKey = entry.selectionKey
                val isSelected = !readOnly && selectedImageKey == selKey
                val isBusy = ocrBusyAssetId != null && ocrBusyAssetId.equals(img.assetId, ignoreCase = true)
                val isSideAligned = layoutInfo.wrapMode == "left" || layoutInfo.wrapMode == "right"
                val cardWidthFraction = (layoutInfo.widthPercentFloat / 100f)
                    .coerceIn(0.20f, if (isSideAligned) 0.65f else 1f)
                val cardWidthDp = containerMaxWidth * cardWidthFraction
                val xOffsetDp = (containerMaxWidth * (layoutInfo.leftPct / 100f))
                    .coerceIn(0.dp, (containerMaxWidth - cardWidthDp).coerceAtLeast(0.dp))
                val yOffsetDp = layoutInfo.topDp.dp

                key(selKey) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(xOffsetDp.roundToPx(), yOffsetDp.roundToPx()) }
                            .width(cardWidthDp)
                            .onSizeChanged { sz ->
                                if (sz.height > 0) {
                                    imageHeightsPxByUid[imgUid] = sz.height
                                }
                            },
                        contentAlignment = when (layoutInfo.wrapMode) {
                            "left" -> Alignment.CenterStart
                            "right" -> Alignment.CenterEnd
                            else -> Alignment.Center
                        },
                    ) {
                        InlineAssetImageBlock(
                            assetId = img.assetId,
                            vault = vault,
                            onClick = { onPreviewAsset(img.assetId) },
                            instanceKey = selKey,
                            widthFraction = 1f,
                            wrapMode = if (isSideAligned) layoutInfo.wrapMode else "none",
                            wrapXPct = layoutInfo.leftPct,
                            fillContainerWidth = true,
                            initialWidthPercent = layoutInfo.widthPercentFloat.roundToInt(),
                            ocrBusy = isBusy,
                            isSelected = isSelected,
                            onSelect = if (!readOnly && onSelectImageKey != null) {
                                { onSelectImageKey(selKey) }
                            } else {
                                null
                            },
                            readOnly = readOnly,
                            onDragStart = onDragStart,
                            onContinuousDragInStage = if (!readOnly && onCommitPreviewMarkdown != null) {
                                { fingerInStage, grabRatioX, grabOffsetYPx ->
                                    if (activeDragState == null) {
                                        frozenNonDraggedTopsDp = latestLayoutsByUid
                                            .filterKeys { it != imgUid }
                                            .mapValues { (_, l) -> l.topDp }
                                    }
                                    val curImg = latestAnchoredImages.firstOrNull { it.uid == imgUid } ?: img
                                    val hasTxt = latestSliceSpec.paragraphs.any { it.isNotBlank() }
                                    val startedWrapped = curImg.wrapMode == "left" || curImg.wrapMode == "right"
                                    val grabW = if (hasTxt) {
                                        resolveContinuousWrapEntryWidthPercent(curImg.widthPercent, startedWrapped)
                                    } else {
                                        curImg.widthPercent.coerceIn(20, 100)
                                    }
                                    val grabCardWidthPx = containerWidthPx * (grabW / 100f)
                                    val desiredLeftDp = (fingerInStage.x - grabCardWidthPx * grabRatioX) / densityScale
                                    val desiredTopDp = (fingerInStage.y - grabOffsetYPx) / densityScale
                                    val estTextBot = if (latestTextBottomDp > 1f) {
                                        latestTextBottomDp
                                    } else {
                                        estimateFallbackParagraphNaturalBottomsDp(latestSliceSpec.paragraphs).lastOrNull() ?: 24f
                                    }
                                    val maxOthersBot = latestLayoutsByUid.values
                                        .filter { it.uid != imgUid }
                                        .maxOfOrNull { it.topDp + it.heightDp } ?: 0f

                                    val nextDrag = computeUnifiedStageLiveDrag(
                                        img = curImg,
                                        desiredLeftDp = desiredLeftDp,
                                        desiredTopDp = desiredTopDp,
                                        containerWidthDp = containerWidthDp,
                                        hasTextInStage = hasTxt,
                                        textBottomDp = estTextBot,
                                        maxOtherImagesBottomDp = maxOthersBot,
                                    )
                                    if (nextDrag.badgeKey != lastDragBadgeKey) {
                                        lastDragBadgeKey = nextDrag.badgeKey
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    activeDragState = nextDrag
                                    nextDrag.badgeKey
                                }
                            } else {
                                null
                            },
                            onDragCommit = if (!readOnly && onCommitPreviewMarkdown != null) {
                                {
                                    val finalDrag = latestActiveDrag
                                    activeDragState = null
                                    lastDragBadgeKey = null
                                    if (finalDrag != null && finalDrag.uid == imgUid) {
                                        val curSpec = latestSliceSpec
                                        val curLayouts = latestLayoutsByUid
                                        val committed = commitUnifiedStageDragDrop(
                                            paragraphs = curSpec.paragraphs,
                                            images = latestAnchoredImages,
                                            finalDrag = finalDrag,
                                            paragraphNaturalBottomsDp = latestParaBottomsDp,
                                            currentLayoutsByUid = curLayouts,
                                        )
                                        frozenNonDraggedTopsDp = emptyMap()
                                        val (nextSliceLines, localLineByUid) = serializePreviewStageSliceToMarkdownLines(
                                            paragraphs = curSpec.paragraphs,
                                            committedImages = committed,
                                        )
                                        val nextMd = buildReplacedDocumentMarkdown(
                                            nextSliceLines = nextSliceLines,
                                            spec = curSpec,
                                            docLines = latestFullLines,
                                        )
                                        val nextGlobalLine = curSpec.lineRange.first + (localLineByUid[imgUid] ?: 0)
                                        val nextKey = if (latestSelectedKey == selKey) {
                                            computePreviewImageSelectionKeyAtLine(nextMd, nextGlobalLine, img.assetId)
                                        } else {
                                            latestSelectedKey
                                        }
                                        latestOnCommitMarkdown?.invoke(nextMd, nextKey)
                                    } else {
                                        frozenNonDraggedTopsDp = emptyMap()
                                    }
                                }
                            } else {
                                null
                            },
                            onResizeStart = onResizeStart,
                            onLivePctChange = { pctFloat, active ->
                                activePinchState = if (active) (imgUid to pctFloat) else null
                            },
                            onResizeChange = if (!readOnly && (onCommitPreviewMarkdown != null || onResizeImageAtLine != null)) {
                                { finalPct ->
                                    activePinchState = null
                                    val commitCb = latestOnCommitMarkdown
                                    if (commitCb != null) {
                                        val curSpec = latestSliceSpec
                                        val hasTxt = curSpec.paragraphs.any { it.isNotBlank() }
                                        val updated = latestAnchoredImages.map { candidate ->
                                            if (candidate.uid != imgUid) {
                                                candidate
                                            } else {
                                                val isSide = (candidate.wrapMode == "left" || candidate.wrapMode == "right") && hasTxt
                                                val clampedW = finalPct.coerceIn(20, if (isSide) 65 else 100)
                                                val anchoredX = if (isSide && candidate.wrapXPct != null) {
                                                    val prevCenter = effectiveImageWrapLeftPct(
                                                        candidate.widthPercent,
                                                        candidate.wrapMode,
                                                        candidate.wrapXPct,
                                                    ) + candidate.widthPercent * 0.5f
                                                    val maxL = min(85f, (100 - clampedW).coerceAtLeast(0).toFloat())
                                                    (((prevCenter - clampedW * 0.5f).coerceIn(0f, maxL) * 10f).roundToInt() / 10f)
                                                } else {
                                                    candidate.wrapXPct
                                                }
                                                candidate.copy(widthPercent = clampedW, wrapXPct = anchoredX)
                                            }
                                        }
                                        val (nextSliceLines, _) = serializePreviewStageSliceToMarkdownLines(
                                            paragraphs = curSpec.paragraphs,
                                            committedImages = updated,
                                        )
                                        val nextMd = buildReplacedDocumentMarkdown(
                                            nextSliceLines = nextSliceLines,
                                            spec = curSpec,
                                            docLines = latestFullLines,
                                        )
                                        commitCb(nextMd, latestSelectedKey)
                                    } else {
                                        val ln = latestFullLines.getOrNull(entry.lineIndexInDoc).orEmpty()
                                        val m = PREVIEW_INLINE_IMAGE_REGEX.find(ln)
                                        if (m != null) {
                                            latestOnResizeAtLine?.invoke(
                                                entry.lineIndexInDoc,
                                                m.range,
                                                img.alt,
                                                img.assetId,
                                                img.wrapMode,
                                                finalPct,
                                            )
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                            onLongPressOcr = if (!readOnly && onOcrAsset != null) {
                                { onOcrAsset(img.assetId) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewImageWithSquareWrapBlock(
    assetId: String,
    imgW: Int,
    imgWrap: String,
    imgWrapXPct: Float? = null,
    imgWrapYDp: Int? = null,
    wrappedMarkdownText: String?,
    hasPrevPlainText: Boolean = false,
    hasNextPlainText: Boolean = !wrappedMarkdownText.isNullOrEmpty(),
    vault: VaultManager,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
    textColor: Color,
    ocrBusy: Boolean,
    isSelected: Boolean = false,
    onSelect: (() -> Unit)? = null,
    readOnly: Boolean = false,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPreviewAsset: () -> Unit,
    onOpenWikiLink: ((String) -> Unit)?,
    onFallbackTextClick: (() -> Unit)? = null,
    onDragStart: (() -> Unit)?,
    onResizeStart: (() -> Unit)?,
    onResizeChange: ((Int) -> Unit)?,
    onWrapChange: ((String) -> Unit)?,
    onContinuousPlacementChange: ((ContinuousMobileWrapPlacement) -> Unit)? = null,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onLongPressOcr: (() -> Unit)?,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val stageCoordsHolder = remember(assetId) { CoordsHolder() }
    val isSideAligned = imgWrap == "left" || imgWrap == "right"
    val isWrappedWithText = isSideAligned && !wrappedMarkdownText.isNullOrEmpty()
    val maxPct = if (isSideAligned) 65 else 100
    val effW = imgW.coerceIn(20, maxPct)
    @Suppress("UNUSED_VARIABLE")
    val previewMeasurer = rememberTextMeasurer()
    val bodyStyle = MaterialTheme.typography.bodyLarge

    var wrapPinching by remember(assetId) { mutableStateOf(false) }
    var livePct by remember(assetId) { mutableFloatStateOf(effW.toFloat()) }
    var imgHeightPx by remember(assetId) { mutableIntStateOf(0) }
    var actualTextBottomDp by remember(assetId) { mutableFloatStateOf(0f) }
    var lastBoundaryJumpMs by remember(assetId) { mutableLongStateOf(0L) }
    var lastBadgeKey by remember(assetId) {
        mutableStateOf(resolveImageWrapBadgeKey(imgWrap, effW, imgWrapXPct))
    }

    LaunchedEffect(effW, wrapPinching) {
        if (!wrapPinching) {
            livePct = effW.toFloat()
        }
    }

    val fullAnnotated = remember(wrappedMarkdownText, accent, codeBg, highlightBg) {
        if (wrappedMarkdownText.isNullOrEmpty()) {
            AnnotatedString("")
        } else {
            parseInlineMarkdown(wrappedMarkdownText, accent, codeBg, highlightBg)
        }
    }

    val fallbackTextHeightDp = remember(wrappedMarkdownText) {
        val raw = wrappedMarkdownText.orEmpty()
        if (raw.isBlank()) 0f else {
            val estLines = raw.split('\n').sumOf { ln -> max(1, (ln.length + 17) / 18) }
            (estLines * 24f).coerceAtLeast(24f)
        }
    }
    val effectiveTextHeightDp = if (actualTextBottomDp > 1f) actualTextBottomDp else fallbackTextHeightDp

    val latestImgW by rememberUpdatedState(effW)
    val latestImgWrap by rememberUpdatedState(imgWrap)
    val latestImgWrapY by rememberUpdatedState(imgWrapYDp)
    val latestIsWrappedWithText by rememberUpdatedState(isWrappedWithText)
    val latestTextHeightDp by rememberUpdatedState(effectiveTextHeightDp)
    val latestHasPrev by rememberUpdatedState(hasPrevPlainText)
    val latestHasNext by rememberUpdatedState(hasNextPlainText)
    val latestCanUp by rememberUpdatedState(canMoveUp)
    val latestOnContinuous by rememberUpdatedState(onContinuousPlacementChange)

    CompositionLocalProvider(LocalUnifiedImageStageCoords provides stageCoordsHolder) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    stageCoordsHolder.coords = coords
                },
        ) {
            val containerMaxWidth = maxWidth
            val containerWidthDp = containerMaxWidth.value.coerceAtLeast(120f)
            val containerWidthPx = with(density) { containerMaxWidth.toPx() }.coerceAtLeast(120f)
            val imgCardHeightDp = with(density) { imgHeightPx.toDp() }
            val minImgSlotHeightDp = maxOf(56.dp, imgCardHeightDp)

            val liveLeftPct = if (isWrappedWithText) {
                if (wrapPinching && imgWrapXPct != null) {
                    val baseCenter = effectiveImageWrapLeftPct(effW, imgWrap, imgWrapXPct) + effW * 0.5f
                    (baseCenter - livePct * 0.5f).coerceIn(0f, (100f - livePct).coerceAtLeast(0f))
                } else {
                    effectiveImageWrapLeftPct(livePct.roundToInt(), imgWrap, imgWrapXPct)
                }
            } else {
                ((100f - livePct) * 0.5f).coerceAtLeast(0f)
            }
            val liveYDp = if (isWrappedWithText) (imgWrapYDp ?: 0).coerceIn(0, 4000) else 0
            val cardWidthFraction = (livePct / 100f).coerceIn(0.20f, if (isSideAligned) 0.65f else 1f)
            val cardWidthDp = containerMaxWidth * cardWidthFraction
            val xOffsetDp = (containerMaxWidth * (liveLeftPct / 100f))
                .coerceIn(0.dp, (containerMaxWidth - cardWidthDp).coerceAtLeast(0.dp))
            val yOffsetDp = liveYDp.dp
            val minContainerHeightDp = maxOf(minImgSlotHeightDp, yOffsetDp + minImgSlotHeightDp)

            val exclusionBox = if (isWrappedWithText) {
                val imgWidthPx = containerWidthPx * cardWidthFraction
                val imgLeftPx = (containerWidthPx * (liveLeftPct / 100f))
                    .coerceIn(0f, (containerWidthPx - imgWidthPx).coerceAtLeast(0f))
                val imgTopPx = with(density) { yOffsetDp.toPx() }
                val safeImgH = max(imgHeightPx.toFloat(), with(density) { 56.dp.toPx() })
                computeFourSidedExclusionBox(
                    containerWidthPx = containerWidthPx,
                    imgLeftPx = imgLeftPx,
                    imgTopPx = imgTopPx,
                    imgWidthPx = imgWidthPx,
                    imgHeightPx = safeImgH,
                    gapXPx = with(density) { FOUR_SIDED_WRAP_GAP_X_DP.dp.toPx() },
                    gapYPx = with(density) { FOUR_SIDED_WRAP_GAP_Y_DP.dp.toPx() },
                    minSideColPx = with(density) { FOUR_SIDED_MIN_SIDE_COL_DP.dp.toPx() },
                )
            } else {
                null
            }

            val continuousStageDragCallback: ((Offset, Float, Float) -> String?)? = if (!readOnly && onContinuousPlacementChange != null) {
                { fingerInStage, grabRatioX, grabOffsetYPx ->
                    val startedWrapped = latestImgWrap == "left" || latestImgWrap == "right"
                    val effWForGrab = resolveContinuousWrapEntryWidthPercent(latestImgW, startedWrapped)
                    val wrappedCardWidthPx = containerWidthPx * (effWForGrab / 100f)
                    val desiredLeftPx = fingerInStage.x - wrappedCardWidthPx * grabRatioX
                    val desiredTopPx = fingerInStage.y - grabOffsetYPx
                    val desiredLeftDp = with(density) { desiredLeftPx.toDp().value }
                    val desiredTopDp = with(density) { desiredTopPx.toDp().value }

                    val rawPlacement = computeContinuousMobileWrapPlacement(
                        desiredLeftDp = desiredLeftDp,
                        desiredTopDp = desiredTopDp,
                        containerWidthDp = containerWidthDp,
                        currentWidthPercent = latestImgW,
                        currentWrapMode = latestImgWrap,
                        hasPairedText = latestIsWrappedWithText,
                        pairedTextHeightDp = latestTextHeightDp,
                        hasPrevText = latestHasPrev,
                        hasNextText = latestHasNext,
                        canMoveUpSegment = latestCanUp,
                        canMoveDownSegment = false,
                    )

                    val nowMs = SystemClock.uptimeMillis()
                    val placement = if (
                        rawPlacement.boundaryAction != MobileWrapBoundaryAction.STAY &&
                        nowMs - lastBoundaryJumpMs < 150L
                    ) {
                        rawPlacement.copy(
                            boundaryAction = MobileWrapBoundaryAction.STAY,
                            wrapMode = if (latestImgWrap == "left" || latestImgWrap == "right") latestImgWrap else rawPlacement.wrapMode,
                            wrapYDp = latestImgWrapY ?: 0,
                        )
                    } else {
                        if (rawPlacement.boundaryAction != MobileWrapBoundaryAction.STAY) {
                            lastBoundaryJumpMs = nowMs
                        }
                        rawPlacement
                    }

                    if (placement.badgeKey != lastBadgeKey || placement.boundaryAction != MobileWrapBoundaryAction.STAY) {
                        lastBadgeKey = placement.badgeKey
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    latestOnContinuous?.invoke(placement)
                    placement.badgeKey
                }
            } else {
                null
            }

            if (isWrappedWithText) {
                key("side_txt") {
                    FourSidedWrappedPreviewText(
                        annotatedText = fullAnnotated,
                        style = bodyStyle,
                        textColor = textColor,
                        containerWidthPx = containerWidthPx,
                        exclusionBox = exclusionBox,
                        minHeightDp = minContainerHeightDp,
                        onOpenWikiLink = onOpenWikiLink,
                        onFallbackClick = onFallbackTextClick,
                        onTextBottomDpChanged = { actualTextBottomDp = it },
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minImgSlotHeightDp),
                    contentAlignment = Alignment.Center,
                ) {}
            }

            key("img") {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(xOffsetDp.roundToPx(), yOffsetDp.roundToPx()) }
                        .width(cardWidthDp)
                        .onSizeChanged { imgHeightPx = it.height },
                    contentAlignment = when (imgWrap) {
                        "left" -> Alignment.CenterStart
                        "right" -> Alignment.CenterEnd
                        else -> Alignment.Center
                    },
                ) {
                    InlineAssetImageBlock(
                        assetId = assetId,
                        vault = vault,
                        onClick = onPreviewAsset,
                        widthFraction = 1f,
                        wrapMode = if (isSideAligned) imgWrap else "none",
                        wrapXPct = imgWrapXPct,
                        fillContainerWidth = true,
                        initialWidthPercent = effW,
                        ocrBusy = ocrBusy,
                        isSelected = isSelected,
                        onSelect = onSelect,
                        readOnly = readOnly,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        onDragStart = onDragStart,
                        onResizeStart = onResizeStart,
                        onLivePctChange = { pct, active ->
                            wrapPinching = active
                            livePct = pct.coerceIn(20f, if (isSideAligned) 65f else 100f)
                        },
                        onResizeChange = onResizeChange,
                        onWrapChange = onWrapChange,
                        onContinuousDragInStage = continuousStageDragCallback,
                        onMoveUp = onMoveUp,
                        onMoveDown = onMoveDown,
                        onLongPressOcr = onLongPressOcr,
                    )
                }
            }
        }
    }
}

internal fun parseInlineMarkdown(
    text: String,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("[[", i) -> {
                val end = text.indexOf("]]", i + 2)
                val inner = if (end > i + 2) text.substring(i + 2, end).trim() else ""
                if (end > i + 2 && inner.isNotEmpty() && '[' !in inner && ']' !in inner) {
                    val pipeIdx = inner.indexOf('|')
                    val displayTitle = if (pipeIdx >= 0) {
                        inner.substring(pipeIdx + 1).trim().ifEmpty { inner.substring(0, pipeIdx).trim() }
                    } else {
                        inner
                    }
                    pushStringAnnotation(tag = WIKILINK_ANNOTATION_TAG, annotation = inner)
                    withStyle(
                        SpanStyle(
                            color = accent,
                            background = accent.copy(alpha = 0.14f),
                            fontWeight = FontWeight.Medium,
                        )
                    ) {
                        append("[[$displayTitle]]")
                    }
                    pop()
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text.startsWith("==", i) -> {
                val end = text.indexOf("==", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(background = highlightBg)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '$' && i + 1 < text.length && text[i + 1] != '$' && !text[i + 1].isWhitespace() -> {
                val end = text.indexOf('$', i + 1)
                if (end > i + 1 && !text[end - 1].isWhitespace()) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, background = codeBg)) {
                        append(" ${text.substring(i + 1, end)} ")
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = accent)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '*' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}
