package com.yellowdking.runnote.ui.editors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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

@Composable
internal fun NotePresentationModal(
    note: Note,
    vault: VaultManager,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var activeTool by remember { mutableStateOf("pen") } // "browse" | "pen" | "highlighter" | "laser" | "eraser"
    var activeColor by remember { mutableStateOf(TEXT_INK_PALETTE[0]) }
    val strokes = remember { mutableStateListOf<TextInkStroke>() }
    val laserTrail = remember { mutableStateListOf<TextLaserSample>() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        BackHandler(onBack = onDismiss)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgApp)
                .statusBarsPadding(),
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
                    Text("退出", color = colors.accent, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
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

                InkAnnotationOverlayCanvas(
                    activeTool = activeTool,
                    activeColor = activeColor,
                    strokes = strokes,
                    laserTrail = laserTrail,
                    modifier = Modifier.fillMaxSize(),
                )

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

                        TEXT_INK_PALETTE.forEach { c ->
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
