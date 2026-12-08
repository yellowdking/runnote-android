package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.NoteBodyBlock
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VideoAttachmentData
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.escapeHtml
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseGfmTableAlignments
import com.yellowdking.runnote.data.parseGfmTableCells
import com.yellowdking.runnote.data.parseNoteBodyBlocks
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface EditableNoteSegment {
    val uid: Long
    data class Text(override val uid: Long, val field: TextFieldValue) : EditableNoteSegment
    data class Image(
        override val uid: Long,
        val assetId: String,
        val alt: String = "图片",
        val widthPercent: Int = 100,
        val wrapMode: String = "none",
        val wrapXPct: Float? = null,
        val wrapYDp: Int? = null,
    ) : EditableNoteSegment
    data class Voice(
        override val uid: Long,
        val voiceId: String,
    ) : EditableNoteSegment
    data class Doc(
        override val uid: Long,
        val docId: String,
    ) : EditableNoteSegment
    data class Video(
        override val uid: Long,
        val videoId: String,
    ) : EditableNoteSegment
}

private var nextEditableSegmentUid: Long = 1L
internal fun allocateSegmentUid(): Long = nextEditableSegmentUid++

internal fun buildEditableSegments(
    markdown: String,
    embeds: List<TextEmbedItem>,
    voiceClips: List<VoiceClipData> = emptyList(),
    docAttachments: List<DocAttachmentData> = emptyList(),
    targetBlockIndex: Int = -1,
    targetSelection: TextRange? = null,
    videoAttachments: List<VideoAttachmentData> = emptyList(),
): List<EditableNoteSegment> {
    val parsed = parseNoteBodyBlocks(
        markdown = markdown,
        knownAssetIds = embeds.map { it.assetId },
        knownVoiceIds = voiceClips.map { it.id },
        knownDocIds = docAttachments.map { it.id },
        knownVideoIds = videoAttachments.map { it.id },
    )
    return parsed.mapIndexed { idx, block ->
        when (block) {
            is NoteBodyBlock.Text -> {
                val sel = if (targetSelection != null && (idx == targetBlockIndex || (targetBlockIndex < 0 && idx == parsed.lastIndex))) {
                    TextRange(
                        targetSelection.start.coerceIn(0, block.text.length),
                        targetSelection.end.coerceIn(0, block.text.length),
                    )
                } else {
                    TextRange(block.text.length)
                }
                EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(block.text, sel))
            }
            is NoteBodyBlock.Image -> EditableNoteSegment.Image(
                allocateSegmentUid(),
                block.assetId,
                block.alt,
                block.widthPercent,
                block.wrapMode,
                block.wrapXPct,
                block.wrapYDp,
            )
            is NoteBodyBlock.Voice -> EditableNoteSegment.Voice(
                allocateSegmentUid(),
                block.voiceId,
            )
            is NoteBodyBlock.Doc -> EditableNoteSegment.Doc(
                allocateSegmentUid(),
                block.docId,
            )
            is NoteBodyBlock.Video -> EditableNoteSegment.Video(
                allocateSegmentUid(),
                block.videoId,
            )
        }
    }
}

internal fun segmentsToBlocks(segments: List<EditableNoteSegment>): List<NoteBodyBlock> = segments.map {
    when (it) {
        is EditableNoteSegment.Text -> NoteBodyBlock.Text(it.field.text)
        is EditableNoteSegment.Image -> NoteBodyBlock.Image(
            it.assetId,
            it.alt,
            it.widthPercent,
            it.wrapMode,
            it.wrapXPct,
            it.wrapYDp,
        )
        is EditableNoteSegment.Voice -> NoteBodyBlock.Voice(it.voiceId)
        is EditableNoteSegment.Doc -> NoteBodyBlock.Doc(it.docId)
        is EditableNoteSegment.Video -> NoteBodyBlock.Video(it.videoId)
    }
}

internal fun computeLinePrefixedTextField(seg: EditableNoteSegment.Text, prefix: String): TextFieldValue {
    val text = seg.field.text
    val selStart = seg.field.selection.start.coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', (selStart - 1).coerceAtLeast(0)).let {
        if (selStart == 0 || it < 0) 0 else it + 1
    }
    val lineEnd = text.indexOf('\n', selStart).let { if (it < 0) text.length else it }
    val line = text.substring(lineStart, lineEnd)
    val updatedLine = if (prefix == "- [ ] ") {
        when {
            line.startsWith("- [ ] ") -> "- [x] " + line.removePrefix("- [ ] ")
            line.startsWith("- [x] ", ignoreCase = true) -> line.replaceFirst(Regex("^- \\[[xX]\\] "), "")
            else -> "- [ ] $line"
        }
    } else {
        if (line.startsWith(prefix)) line.removePrefix(prefix) else prefix + line
    }
    val nextText = text.substring(0, lineStart) + updatedLine + text.substring(lineEnd)
    val delta = updatedLine.length - line.length
    val nextCursor = (selStart + delta).coerceIn(0, nextText.length)
    return TextFieldValue(nextText, TextRange(nextCursor))
}

internal fun computeWrappedSelectionTextField(
    seg: EditableNoteSegment.Text,
    left: String,
    right: String,
    placeholder: String,
): TextFieldValue {
    val text = seg.field.text
    val start = seg.field.selection.min.coerceIn(0, text.length)
    val end = seg.field.selection.max.coerceIn(0, text.length)
    val selected = text.substring(start, end)
    val insert = if (selected.isNotEmpty()) "$left$selected$right" else "$left$placeholder$right"
    val nextText = text.substring(0, start) + insert + text.substring(end)
    val cursorStart = start + left.length
    val cursorEnd = if (selected.isNotEmpty()) cursorStart + selected.length else cursorStart + placeholder.length
    return TextFieldValue(nextText, TextRange(cursorStart, cursorEnd))
}

internal fun computeInsertedBlockTextField(
    seg: EditableNoteSegment.Text,
    snippet: String,
): TextFieldValue {
    val text = seg.field.text
    val pos = seg.field.selection.max.coerceIn(0, text.length)
    val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
    val suffix = if (pos < text.length && text[pos] != '\n') "\n" else ""
    val insert = "$prefix$snippet$suffix"
    val nextText = text.substring(0, pos) + insert + text.substring(pos)
    val nextCursor = (pos + insert.length).coerceIn(0, nextText.length)
    return TextFieldValue(nextText, TextRange(nextCursor))
}

internal data class TextTableModel(
    val headers: List<String>,
    val rows: List<List<String>>,
    val alignments: List<String?> = emptyList(),
) {
    val colCount: Int
        get() = headers.size

    fun toGfmMarkdown(): String {
        if (headers.isEmpty()) return ""
        val esc = { s: String -> s.replace("\n", " ").trim().replace("|", "\\|") }
        val hdr = "| " + headers.joinToString(" | ") { esc(it) } + " |"
        val sep = "| " + headers.indices.joinToString(" | ") { c ->
            when (alignments.getOrElse(c) { null }) {
                "left" -> ":---"
                "center" -> ":---:"
                "right" -> "---:"
                else -> "---"
            }
        } + " |"
        val body = rows.map { r ->
            "| " + headers.indices.joinToString(" | ") { c -> esc(r.getOrElse(c) { "" }) } + " |"
        }
        return (listOf(hdr, sep) + body).joinToString("\n")
    }

    fun toHtml(): String {
        if (headers.isEmpty()) return ""
        val thead = "<thead><tr>" + headers.mapIndexed { c, h ->
            val alignAttr = alignments.getOrElse(c) { null }?.let { """ align="$it"""" }.orEmpty()
            "<th$alignAttr>${escapeHtml(h)}</th>"
        }.joinToString("") + "</tr></thead>"
        val tbody = "<tbody>" + rows.joinToString("") { row ->
            "<tr>" + headers.indices.joinToString("") { c ->
                val alignAttr = alignments.getOrElse(c) { null }?.let { """ align="$it"""" }.orEmpty()
                "<td$alignAttr>${escapeHtml(row.getOrElse(c) { "" })}</td>"
            } + "</tr>"
        } + "</tbody>"
        return "<table>$thead$tbody</table>"
    }

    companion object {
        fun parseFromGfmLines(lines: List<String>): TextTableModel? {
            if (lines.size < 2 || !isGfmTableSeparator(lines[1])) return null
            val headers = parseGfmTableCells(lines[0]) ?: return null
            val aligns = parseGfmTableAlignments(lines[1]) ?: return null
            if (headers.isEmpty() || headers.size != aligns.size) return null
            val bodyRows = ArrayList<List<String>>()
            for (i in 2 until lines.size) {
                val cells = parseGfmTableCells(lines[i]) ?: break
                bodyRows.add(headers.indices.map { c -> cells.getOrElse(c) { "" } })
            }
            return TextTableModel(headers = headers, rows = bodyRows, alignments = aligns)
        }

        fun parseFromHtml(tableHtml: String): TextTableModel? {
            val md = htmlToMarkdown(tableHtml)
            if (md.isBlank()) return null
            return parseFromGfmLines(md.lines().filter { it.isNotBlank() })
        }

        fun renderGfmAsHtml(gfm: String): String = markdownToHtml(gfm)
    }
}

private fun displayCellWeight(text: String): Int {
    var total = 0
    for (ch in text) {
        total += if (ch.code > 0x7F) 2 else 1
    }
    return total
}

@Composable
internal fun GfmTablePreviewBlock(
    headers: List<String>,
    rows: List<List<String>>,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
    onOpenWikiLink: ((String) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val colCount = headers.size
    if (colCount == 0) return

    val colWidths = remember(headers, rows) {
        (0 until colCount).map { c ->
            var maxW = displayCellWeight(headers[c])
            for (r in rows) {
                val w = displayCellWeight(r.getOrElse(c) { "" })
                if (w > maxW) maxW = w
            }
            ((maxW * 8) + 28).coerceIn(80, 260).dp
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.sm),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier
                    .background(colors.bgInset)
                    .height(IntrinsicSize.Min),
            ) {
                for (c in 0 until colCount) {
                    Box(
                        modifier = Modifier
                            .width(colWidths[c])
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        WikiLinkAnnotatedText(
                            text = parseInlineMarkdown(headers[c], accent, codeBg, highlightBg),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            onOpenWikiLink = onOpenWikiLink,
                        )
                    }
                    if (c < colCount - 1) {
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(colors.borderSubtle),
                        )
                    }
                }
            }
            for (r in rows) {
                HorizontalDivider(color = colors.borderSubtle)
                Row(
                    modifier = Modifier.height(IntrinsicSize.Min),
                ) {
                    for (c in 0 until colCount) {
                        Box(
                            modifier = Modifier
                                .width(colWidths[c])
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            WikiLinkAnnotatedText(
                                text = parseInlineMarkdown(r.getOrElse(c) { "" }, accent, codeBg, highlightBg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                onOpenWikiLink = onOpenWikiLink,
                            )
                        }
                        if (c < colCount - 1) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(colors.borderSubtle),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InteractiveTableEditorDialog(
    initialRows: List<List<String>> = listOf(listOf("列 1", "列 2", "列 3"), listOf("", "", ""), listOf("", "", "")),
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var colCount by remember { mutableStateOf(initialRows.firstOrNull()?.size?.coerceIn(1, 8) ?: 3) }
    var grid by remember {
        mutableStateOf(
            initialRows.ifEmpty { listOf(List(colCount) { "列 ${it + 1}" }, List(colCount) { "" }) }
                .map { row -> List(colCount) { c -> row.getOrElse(c) { "" } } }
        )
    }

    Dialog(onDismissRequest = onDismiss) {
        SyncDialogWindowSecureFlag()
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.modal),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.borderSubtle),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("表格", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            grid = grid + listOf(List(colCount) { "" })
                        }) { Text("+行", color = colors.accent) }
                        TextButton(
                            enabled = grid.size > 2,
                            onClick = { if (grid.size > 2) grid = grid.dropLast(1) },
                        ) { Text("−行", color = colors.textSecondary) }
                        TextButton(
                            enabled = colCount < 8,
                            onClick = {
                                val nextCols = colCount + 1
                                colCount = nextCols
                                grid = grid.mapIndexed { r, row -> row + (if (r == 0) "列 $nextCols" else "") }
                            },
                        ) { Text("+列", color = colors.accent) }
                        TextButton(
                            enabled = colCount > 1,
                            onClick = {
                                if (colCount > 1) {
                                    colCount -= 1
                                    grid = grid.map { it.dropLast(1) }
                                }
                            },
                        ) { Text("−列", color = colors.textSecondary) }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    grid.forEachIndexed { rIdx, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEachIndexed { cIdx, cellVal ->
                                OutlinedTextField(
                                    value = cellVal,
                                    onValueChange = { next ->
                                        grid = grid.mapIndexed { rr, rList ->
                                            if (rr != rIdx) rList else rList.mapIndexed { cc, v -> if (cc == cIdx) next else v }
                                        }
                                    },
                                    singleLine = true,
                                    placeholder = { Text(if (rIdx == 0) "表头" else "", color = colors.textMuted) },
                                    modifier = Modifier.width(108.dp),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消", color = colors.textSecondary) }
                    Button(
                        onClick = {
                            val model = TextTableModel(
                                headers = grid.first(),
                                rows = grid.drop(1),
                            )
                            onConfirm(model.toGfmMarkdown())
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                    ) {
                        Text("确认")
                    }
                }
            }
        }
    }
}

internal val DOC_PICKER_MIME_TYPES: Array<String> = arrayOf(
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/msword",
    "application/rtf",
    "text/rtf",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.ms-excel",
    "text/csv",
    "text/comma-separated-values",
    "text/tab-separated-values",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/vnd.ms-powerpoint",
    "application/pdf",
    "text/plain",
    "text/markdown",
    "*/*",
)

@Composable
internal fun TextEditorBottomBar(
    isEditMode: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    ocrBusy: Boolean,
    visibleCharCount: Int,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onApplyLinePrefix: (String) -> Unit,
    onWrapSelection: (String, String, String) -> Unit,
    onInsertHorizontalRule: () -> Unit,
    onOpenTableDialog: () -> Unit,
    onOpenTranslateSheet: () -> Unit,
    onCameraCapture: () -> Unit,
    onPickAlbumMedia: () -> Unit,
    onImportDocFile: () -> Unit,
    onCreateBlankDoc: (String) -> Unit,
    onStartInlineVoiceRecord: () -> Unit,
    onOpenVoicePickerSheet: () -> Unit,
    onImportInlineAudio: () -> Unit,
    onImportInlineVideo: () -> Unit = {},
    onOpenOcrSheet: () -> Unit,
    onOpenWikiLinkPicker: () -> Unit = {},
    onSaveClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var showDocMenu by remember { mutableStateOf(false) }
    var showVoiceMenu by remember { mutableStateOf(false) }

    Surface(
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .bottomEditorSafePadding(),
        ) {
            if (isEditMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .systemGestureExclusion()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(
                        onClick = onUndo,
                        enabled = canUndo,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "撤销",
                            tint = if (canUndo) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = canRedo,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Redo,
                            contentDescription = "重做",
                            tint = if (canRedo) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    FormatLabelButton("H1") { onApplyLinePrefix("# ") }
                    FormatLabelButton("H2") { onApplyLinePrefix("## ") }
                    FormatIconButton(Icons.Rounded.FormatBold, "粗体") { onWrapSelection("**", "**", "粗体") }
                    FormatIconButton(Icons.Rounded.FormatItalic, "斜体") { onWrapSelection("*", "*", "斜体") }
                    FormatLabelButton("高亮") { onWrapSelection("==", "==", "重点") }
                    FormatIconButton(Icons.Rounded.CheckBox, "待办") { onApplyLinePrefix("- [ ] ") }
                    FormatIconButton(Icons.AutoMirrored.Rounded.FormatListBulleted, "列表") { onApplyLinePrefix("- ") }
                    FormatLabelButton("1.") { onApplyLinePrefix("1. ") }
                    FormatIconButton(Icons.Rounded.FormatQuote, "引用") { onApplyLinePrefix("> ") }
                    FormatIconButton(Icons.Rounded.Code, "代码") { onWrapSelection("`", "`", "代码") }
                    FormatLabelButton("代码块") { onWrapSelection("\n```\n", "\n```\n", "代码") }
                    FormatLabelButton("表格") { onOpenTableDialog() }
                    FormatLabelButton("关联") { onOpenWikiLinkPicker() }
                    FormatLabelButton("翻译") { onOpenTranslateSheet() }
                    FormatIconButton(Icons.Rounded.HorizontalRule, "分割线") { onInsertHorizontalRule() }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .systemGestureExclusion()
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                ) {
                    TextButton(onClick = onCameraCapture) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("拍照", color = colors.textPrimary)
                    }
                    TextButton(onClick = onPickAlbumMedia) {
                        Icon(
                            imageVector = Icons.Rounded.AddPhotoAlternate,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("相册", color = colors.textPrimary)
                    }
                    TextButton(onClick = onOpenWikiLinkPicker) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("关联", color = colors.textPrimary)
                    }
                    Box {
                        TextButton(onClick = { showDocMenu = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Description,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("文档", color = colors.textPrimary)
                        }
                        DropdownMenu(
                            expanded = showDocMenu,
                            onDismissRequest = { showDocMenu = false },
                            containerColor = colors.bgSurface,
                        ) {
                            DropdownMenuItem(
                                text = { Text("导入文件", color = colors.textPrimary) },
                                onClick = {
                                    showDocMenu = false
                                    onImportDocFile()
                                },
                            )
                            for ((kKey, kLabel) in listOf("doc" to "新建文档", "sheet" to "新建表格", "ppt" to "新建演示")) {
                                DropdownMenuItem(
                                    text = { Text(kLabel, color = colors.textPrimary) },
                                    onClick = {
                                        showDocMenu = false
                                        onCreateBlankDoc(kKey)
                                    },
                                )
                            }
                        }
                    }
                    Box {
                        TextButton(onClick = { showVoiceMenu = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("语音", color = colors.textPrimary)
                        }
                        DropdownMenu(
                            expanded = showVoiceMenu,
                            onDismissRequest = { showVoiceMenu = false },
                            containerColor = colors.bgSurface,
                        ) {
                            DropdownMenuItem(
                                text = { Text("立即录音", color = colors.textPrimary) },
                                onClick = {
                                    showVoiceMenu = false
                                    onStartInlineVoiceRecord()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("插入语音笔记", color = colors.textPrimary) },
                                onClick = {
                                    showVoiceMenu = false
                                    onOpenVoicePickerSheet()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("导入音频", color = colors.textPrimary) },
                                onClick = {
                                    showVoiceMenu = false
                                    onImportInlineAudio()
                                },
                            )
                        }
                    }
                    TextButton(onClick = onImportInlineVideo) {
                        Icon(
                            imageVector = Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("视频", color = colors.textPrimary)
                    }
                    TextButton(
                        onClick = onOpenOcrSheet,
                        enabled = !ocrBusy,
                    ) {
                        if (ocrBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.DocumentScanner,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text("识图", color = colors.textPrimary)
                    }
                    TextButton(onClick = onOpenTranslateSheet) {
                        Icon(
                            imageVector = Icons.Rounded.Translate,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("翻译", color = colors.textPrimary)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "$visibleCharCount 字",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                    TextButton(onClick = onSaveClick) {
                        Text("保存", color = colors.accent, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TextEditorActionSheets(
    showOcrPickerSheet: Boolean,
    ocrSession: OcrSheetSession?,
    showTableDialog: Boolean,
    showVoicePickerSheet: Boolean,
    showTranslateSheet: Boolean,
    embeds: List<TextEmbedItem>,
    editSegments: List<EditableNoteSegment>,
    activeTextIdx: Int,
    noteId: String,
    ocrConfig: OcrConfig,
    voiceConfig: VoiceConfig,
    vault: VaultManager,
    bgScope: CoroutineScope,
    onDismissOcrPicker: () -> Unit,
    onOcrAssets: (List<String>) -> Unit,
    onRecognizeTableAssets: ((List<String>) -> Unit)? = null,
    onCaptureRectify: () -> Unit,
    onPickExternalOcrFile: () -> Unit,
    onRectifyAsset: (String) -> Unit,
    onDismissOcrSession: () -> Unit,
    onOpenCropFromOcr: (OcrSourcePayload) -> Unit,
    onInsertOcrText: (String, List<String>) -> Unit,
    onDismissTableDialog: () -> Unit,
    onInsertTableMarkdown: (String) -> Unit,
    onDismissVoicePicker: () -> Unit,
    onPickVoiceClip: (VoiceClipData) -> Unit,
    onDismissTranslateSheet: () -> Unit,
    onInsertTranslatedBelow: (String) -> Unit,
    onReplaceSelectedWithTranslation: (Int, TextFieldValue) -> Unit,
    onMessage: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current

    if (showOcrPickerSheet) {
        TextOcrSourcePickerSheet(
            embeds = embeds,
            vault = vault,
            onDismiss = onDismissOcrPicker,
            onOcrAssets = onOcrAssets,
            onRecognizeTableAssets = onRecognizeTableAssets,
            onCaptureRectify = onCaptureRectify,
            onPickExternalFile = onPickExternalOcrFile,
            onRectifyAsset = onRectifyAsset,
        )
    }

    ocrSession?.let { activeSession ->
        OcrDualModeResultSheet(
            session = activeSession,
            ocrConfig = ocrConfig,
            voiceConfig = voiceConfig,
            primaryActionLabel = "插入正文",
            onDismiss = onDismissOcrSession,
            onCopy = { copied ->
                clipboard.setText(AnnotatedString(copied))
                onDismissOcrSession()
                onMessage("已复制")
            },
            onSaveIndexOnly = { textToSave, assetIds ->
                onDismissOcrSession()
                if (textToSave.isNotEmpty()) {
                    bgScope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                vault.updateNoteOcrText(noteId, textToSave, append = true)
                                for (id in assetIds) {
                                    vault.recordNoteOcrAsset(noteId, id)
                                }
                            }
                        }
                        onMessage("已存入检索索引")
                    }
                }
            },
            onRectifySingleImage = { srcPayload ->
                onDismissOcrSession()
                onOpenCropFromOcr(srcPayload)
            },
            onPrimaryAction = { textToInsert, assetIds ->
                onDismissOcrSession()
                if (textToInsert.isNotEmpty()) {
                    onInsertOcrText(textToInsert, assetIds)
                }
            },
        )
    }

    if (showTableDialog) {
        InteractiveTableEditorDialog(
            onDismiss = onDismissTableDialog,
            onConfirm = { tableMd ->
                onDismissTableDialog()
                onInsertTableMarkdown(tableMd)
            },
        )
    }

    if (showVoicePickerSheet) {
        VoiceNotePickerSheet(
            vault = vault,
            onDismiss = onDismissVoicePicker,
            onPickVoiceClip = { pickedClip ->
                onDismissVoicePicker()
                onPickVoiceClip(pickedClip)
            },
        )
    }

    if (showTranslateSheet) {
        val activeSeg = editSegments.getOrNull(activeTextIdx) as? EditableNoteSegment.Text
        val selMin = activeSeg?.let { it.field.selection.min.coerceIn(0, it.field.text.length) } ?: 0
        val selMax = activeSeg?.let { it.field.selection.max.coerceIn(0, it.field.text.length) } ?: 0
        val hasTextSelection = activeSeg != null && selMax > selMin
        val initialTranslateSrc = if (hasTextSelection && activeSeg != null) {
            activeSeg.field.text.substring(selMin, selMax)
        } else {
            editSegments.filterIsInstance<EditableNoteSegment.Text>().joinToString("\n") { it.field.text }.trim()
        }
        TranslateTextSheet(
            initialText = initialTranslateSrc,
            voiceConfig = voiceConfig,
            primaryActionLabel = "插入下方",
            secondaryActionLabel = if (hasTextSelection) "替换选中" else null,
            onDismiss = onDismissTranslateSheet,
            onPrimaryAction = { translated ->
                onDismissTranslateSheet()
                if (translated.isNotBlank()) {
                    onInsertTranslatedBelow(translated)
                }
            },
            onSecondaryAction = if (hasTextSelection && activeSeg != null) {
                { translated ->
                    onDismissTranslateSheet()
                    if (translated.isNotBlank()) {
                        val txt = activeSeg.field.text
                        val replaced = txt.substring(0, selMin) + translated + txt.substring(selMax)
                        onReplaceSelectedWithTranslation(
                            activeTextIdx,
                            TextFieldValue(replaced, TextRange(selMin, selMin + translated.length)),
                        )
                    }
                }
            } else {
                null
            },
        )
    }
}
