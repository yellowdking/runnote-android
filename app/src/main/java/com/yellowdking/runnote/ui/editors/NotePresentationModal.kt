package com.yellowdking.runnote.ui.editors

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme

private data class PresenterInkStroke(
    val kind: String, // "pen" | "highlighter"
    val color: Color,
    val widthDp: Float,
    val points: List<Offset>,
)

private data class PresenterLaserSample(
    val pt: Offset,
    val timeMs: Long,
)

private val PRESENTER_COLORS = listOf(
    Color(0xFFD94B4B),
    Color(0xFFE08A2E),
    Color(0xFF4B8B78),
    Color(0xFF3B7DD8),
    Color(0xFF232B27),
)

@Composable
internal fun NotePresentationModal(
    note: Note,
    vault: VaultManager,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var activeTool by remember { mutableStateOf("pen") } // "browse" | "pen" | "highlighter" | "laser" | "eraser"
    var activeColor by remember { mutableStateOf(PRESENTER_COLORS[0]) }
    val strokes = remember { mutableStateListOf<PresenterInkStroke>() }
    var activeStrokePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val laserTrail = remember { mutableStateListOf<PresenterLaserSample>() }
    var frameNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val latestTool by rememberUpdatedState(activeTool)
    val latestColor by rememberUpdatedState(activeColor)

    LaunchedEffect(laserTrail.size) {
        if (laserTrail.isEmpty()) return@LaunchedEffect
        while (laserTrail.isNotEmpty()) {
            withFrameMillis {
                val now = System.currentTimeMillis()
                frameNowMs = now
                laserTrail.removeAll { now - it.timeMs > 820L }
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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(onBack = onDismiss)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgApp)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgSurface)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    NoteTypeBadge(note.type)
                    Text(
                        text = note.title.ifBlank { "未命名笔记" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("退出", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            }

            HorizontalDivider(color = colors.borderSubtle)

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (note.type) {
                    "sketch" -> HistorySketchPreviewPane(note = note)
                    "mindmap" -> HistoryMindMapPreviewPane(note = note)
                    "topology" -> HistoryTopologyPreviewPane(note = note)
                    "voice" -> HistoryVoicePreviewPane(note = note, vault = vault)
                    else -> HistoryTextPreviewPane(note = note, vault = vault)
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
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
                                            "laser" -> laserTrail.add(PresenterLaserSample(down.position, System.currentTimeMillis()))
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
                                                "laser" -> laserTrail.add(PresenterLaserSample(pos, System.currentTimeMillis()))
                                                "pen", "highlighter" -> {
                                                    pts = pts + pos
                                                    activeStrokePoints = pts
                                                }
                                            }
                                        }
                                        if ((tool == "pen" || tool == "highlighter") && pts.isNotEmpty()) {
                                            strokes.add(
                                                PresenterInkStroke(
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

                    val now = frameNowMs
                    if (laserTrail.size >= 2) {
                        for (i in 1 until laserTrail.size) {
                            val p0 = laserTrail[i - 1]
                            val p1 = laserTrail[i]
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
                    laserTrail.lastOrNull()?.let { tip ->
                        val age = ((now - tip.timeMs).coerceAtLeast(0L)) / 820f
                        val a = (1f - age).coerceIn(0f, 1f)
                        if (a > 0f) {
                            drawCircle(color = Color(0xFFFF3B30), radius = 6.dp.toPx(), center = tip.pt, alpha = a)
                        }
                    }
                }

                // Floating minimalist bottom dock
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .bottomEditorSafePadding()
                        .systemGestureExclusion()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "browse" to "浏览",
                            "pen" to "画笔",
                            "highlighter" to "荧光笔",
                            "laser" to "激光笔",
                            "eraser" to "橡皮",
                        ).forEach { (key, lbl) ->
                            val selected = activeTool == key
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = if (selected) colors.accentSoft else Color.Transparent,
                                border = if (selected) BorderStroke(1.dp, colors.accent) else null,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                                    .clickable { activeTool = key },
                            ) {
                                Text(
                                    text = lbl,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) colors.accent else colors.textSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }

                        PRESENTER_COLORS.forEach { c ->
                            val selected = activeColor == c
                            Box(
                                modifier = Modifier
                                    .size(if (selected) 22.dp else 18.dp)
                                    .clip(CircleShape)
                                    .background(c)
                                    .then(
                                        if (selected) Modifier.border(2.dp, colors.bgSurface, CircleShape) else Modifier
                                    )
                                    .clickable {
                                        activeColor = c
                                        if (activeTool != "pen" && activeTool != "highlighter") {
                                            activeTool = "pen"
                                        }
                                    },
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = Color.Transparent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable(enabled = strokes.isNotEmpty()) {
                                    if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
                                },
                        ) {
                            Text(
                                text = "撤销",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (strokes.isNotEmpty()) colors.textPrimary else colors.textMuted,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = Color.Transparent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable {
                                    strokes.clear()
                                    laserTrail.clear()
                                },
                        ) {
                            Text(
                                text = "清屏",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
