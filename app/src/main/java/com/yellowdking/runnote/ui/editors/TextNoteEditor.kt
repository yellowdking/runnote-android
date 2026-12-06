package com.yellowdking.runnote.ui.editors

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteBodyBlock
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.PdfPreviewSession
import com.yellowdking.runnote.data.ReplacedAssetResult
import com.yellowdking.runnote.data.encodeDocAttachmentJson
import com.yellowdking.runnote.data.parseTextDocAttachments
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.VoiceSegment
import com.yellowdking.runnote.data.convertVideoUriToGifBytes
import com.yellowdking.runnote.data.countVisibleBodyChars
import com.yellowdking.runnote.data.encodeVoiceNoteContent
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.parseNoteBodyBlocks
import com.yellowdking.runnote.data.parseTextVoiceClips
import com.yellowdking.runnote.data.serializeNoteBodyBlocks
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import com.yellowdking.runnote.data.utcNowIso
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.LocalNotifyUserActivity
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

private const val MAX_TEXT_HISTORY = 50
private const val TEXT_UNDO_COALESCE_MS = 800L
private val MD_INLINE_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")

private data class TextUndoEntry(
    val title: String,
    val body: String,
    val selection: TextRange,
    val embeds: List<TextEmbedItem>,
    val diagrams: List<LinkedDiagramEmbed>,
    val voiceClips: List<VoiceClipData> = emptyList(),
    val docAttachments: List<DocAttachmentData> = emptyList(),
    val focusedBlockIndex: Int = -1,
)

private sealed interface EditableNoteSegment {
    val uid: Long
    data class Text(override val uid: Long, val field: TextFieldValue) : EditableNoteSegment
    data class Image(
        override val uid: Long,
        val assetId: String,
        val alt: String = "图片",
        val widthPercent: Int = 100,
        val wrapMode: String = "none",
    ) : EditableNoteSegment
    data class Voice(
        override val uid: Long,
        val voiceId: String,
    ) : EditableNoteSegment
    data class Doc(
        override val uid: Long,
        val docId: String,
    ) : EditableNoteSegment
}

private var nextEditableSegmentUid: Long = 1L
private fun allocateSegmentUid(): Long = nextEditableSegmentUid++

private fun buildEditableSegments(
    markdown: String,
    embeds: List<TextEmbedItem>,
    voiceClips: List<VoiceClipData> = emptyList(),
    docAttachments: List<DocAttachmentData> = emptyList(),
    targetBlockIndex: Int = -1,
    targetSelection: TextRange? = null,
): List<EditableNoteSegment> {
    val parsed = parseNoteBodyBlocks(
        markdown = markdown,
        knownAssetIds = embeds.map { it.assetId },
        knownVoiceIds = voiceClips.map { it.id },
        knownDocIds = docAttachments.map { it.id },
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
            )
            is NoteBodyBlock.Voice -> EditableNoteSegment.Voice(
                allocateSegmentUid(),
                block.voiceId,
            )
            is NoteBodyBlock.Doc -> EditableNoteSegment.Doc(
                allocateSegmentUid(),
                block.docId,
            )
        }
    }
}

private fun segmentsToBlocks(segments: List<EditableNoteSegment>): List<NoteBodyBlock> = segments.map {
    when (it) {
        is EditableNoteSegment.Text -> NoteBodyBlock.Text(it.field.text)
        is EditableNoteSegment.Image -> NoteBodyBlock.Image(it.assetId, it.alt, it.widthPercent, it.wrapMode)
        is EditableNoteSegment.Voice -> NoteBodyBlock.Voice(it.voiceId)
        is EditableNoteSegment.Doc -> NoteBodyBlock.Doc(it.docId)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextNoteEditor(
    note: Note,
    notebooks: List<Notebook>,
    ocrConfig: OcrConfig,
    voiceConfig: VoiceConfig = VoiceConfig(),
    vault: VaultManager,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onSaveNote: (Note) -> Unit,
    onDeleteNote: () -> Unit,
    onOpenLinkedNote: ((String) -> Unit)? = null,
    onReplaceNoteAsset: (suspend (oldAssetId: String, newBytes: ByteArray, mime: String) -> ReplacedAssetResult)? = null,
    backgroundScope: CoroutineScope? = null,
) {
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    val notifyUserActivity = LocalNotifyUserActivity.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val bgScope = backgroundScope ?: scope
    val snackbarHostState = remember { SnackbarHostState() }
    var isEditorDisposed by remember(note.id) { mutableStateOf(false) }

    val initialBody = remember(note.id) {
        val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull
        val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val raw = if (!md.isNullOrBlank()) md else htmlToMarkdown(html)
        stripLegacyDiagramFooterMarkdown(raw)
    }

    val initialEmbeds = remember(note.id) { parseAllEmbeds(note.content, initialBody) }
    val initialVoiceClips = remember(note.id) { parseTextVoiceClips(note.content) }
    val initialDocAttachments = remember(note.id) { parseTextDocAttachments(note.content) }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var embeds by remember(note.id) { mutableStateOf(initialEmbeds) }
    var voiceClips by remember(note.id) { mutableStateOf(initialVoiceClips) }
    var docAttachments by remember(note.id) { mutableStateOf(initialDocAttachments) }
    var editSegments by remember(note.id) {
        mutableStateOf(buildEditableSegments(initialBody, initialEmbeds, initialVoiceClips, initialDocAttachments))
    }
    var focusedSegUid by remember(note.id) {
        mutableLongStateOf(editSegments.lastOrNull { it is EditableNoteSegment.Text }?.uid ?: -1L)
    }
    var pendingFocusUid by remember(note.id) { mutableLongStateOf(-1L) }
    var bodyRevision by remember(note.id) { mutableIntStateOf(0) }
    var linkedDiagrams by remember(note.id) { mutableStateOf(parseLinkedDiagramEmbeds(note.content)) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasDirtyChanges by remember(note.id) { mutableStateOf(false) }

    val currentBodyBlocks = remember(editSegments) { segmentsToBlocks(editSegments) }
    val serializedMarkdown = remember(currentBodyBlocks) { serializeNoteBodyBlocks(currentBodyBlocks) }
    val visibleCharCount = remember(currentBodyBlocks) { countVisibleBodyChars(currentBodyBlocks) }
    val anySegmentComposing = remember(editSegments) {
        editSegments.any { it is EditableNoteSegment.Text && it.field.composition != null }
    }

    fun activeTextIndex(segs: List<EditableNoteSegment> = editSegments): Int {
        val exact = segs.indexOfFirst { it is EditableNoteSegment.Text && it.uid == focusedSegUid }
        if (exact >= 0) return exact
        return segs.indexOfLast { it is EditableNoteSegment.Text }
    }

    fun activeSelection(segs: List<EditableNoteSegment> = editSegments): TextRange {
        val idx = activeTextIndex(segs)
        return (segs.getOrNull(idx) as? EditableNoteSegment.Text)?.field?.selection ?: TextRange.Zero
    }

    fun replaceSegmentsFromMarkdown(
        markdown: String,
        nextEmbeds: List<TextEmbedItem> = embeds,
        nextVoiceClips: List<VoiceClipData> = voiceClips,
        nextDocAttachments: List<DocAttachmentData> = docAttachments,
        targetBlockIndex: Int = -1,
        targetSelection: TextRange? = null,
    ) {
        val rebuilt = buildEditableSegments(markdown, nextEmbeds, nextVoiceClips, nextDocAttachments, targetBlockIndex, targetSelection)
        editSegments = rebuilt
        val focusTarget = if (targetBlockIndex in rebuilt.indices && rebuilt[targetBlockIndex] is EditableNoteSegment.Text) {
            rebuilt[targetBlockIndex].uid
        } else {
            rebuilt.lastOrNull { it is EditableNoteSegment.Text }?.uid ?: -1L
        }
        focusedSegUid = focusTarget
        bodyRevision++
    }

    var editorMode by remember(note.id) { mutableStateOf("edit") } // "edit" | "preview"
    var ocrBusyId by remember(note.id) { mutableStateOf<String?>(null) }
    var ocrSession by remember { mutableStateOf<OcrSheetSession?>(null) }
    var showOcrPickerSheet by remember { mutableStateOf(false) }
    var previewImageItem by remember { mutableStateOf<TextEmbedItem?>(null) }
    var cropRequest by remember { mutableStateOf<PerspectiveCropRequest?>(null) }
    var activePdfSession by remember { mutableStateOf<PdfPreviewSession?>(null) }
    var showTableDialog by remember { mutableStateOf(false) }
    var showVoiceMenu by remember { mutableStateOf(false) }
    var showDocMenu by remember { mutableStateOf(false) }
    var autoOpenDocId by remember { mutableStateOf<String?>(null) }
    var showVoicePickerSheet by remember { mutableStateOf(false) }
    var showTranslateSheet by remember { mutableStateOf(false) }
    var autoRecordClipId by remember { mutableStateOf<String?>(null) }
    var pendingCameraFilePath by rememberSaveable(note.id) { mutableStateOf<String?>(null) }
    var pendingCameraIsRectify by rememberSaveable(note.id) { mutableStateOf(false) }

    val undoStack = remember(note.id) { mutableStateListOf<TextUndoEntry>() }
    val redoStack = remember(note.id) { mutableStateListOf<TextUndoEntry>() }
    var pendingUndoCheckpoint by remember(note.id) { mutableStateOf<TextUndoEntry?>(null) }
    var lastTypingEditMs by remember(note.id) { mutableLongStateOf(0L) }

    fun pushUndoEntry(entry: TextUndoEntry) {
        val top = undoStack.lastOrNull()
        if (
            top != null &&
            top.title == entry.title &&
            top.body == entry.body &&
            top.embeds == entry.embeds &&
            top.diagrams == entry.diagrams &&
            top.voiceClips == entry.voiceClips &&
            top.docAttachments == entry.docAttachments
        ) return
        undoStack.add(entry)
        if (undoStack.size > MAX_TEXT_HISTORY) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
    }

    fun flushPendingUndoCheckpoint() {
        val pending = pendingUndoCheckpoint ?: return
        pendingUndoCheckpoint = null
        if (
            pending.title != title ||
            pending.body != serializedMarkdown ||
            pending.embeds != embeds ||
            pending.diagrams != linkedDiagrams ||
            pending.voiceClips != voiceClips ||
            pending.docAttachments != docAttachments
        ) {
            pushUndoEntry(pending)
        }
    }

    fun pushUndo(
        prevTitle: String = title,
        prevBody: String = serializedMarkdown,
        prevEmbeds: List<TextEmbedItem> = embeds,
        prevDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
        prevVoiceClips: List<VoiceClipData> = voiceClips,
        prevSelection: TextRange = activeSelection(),
        prevBlockIdx: Int = activeTextIndex(),
        prevDocAttachments: List<DocAttachmentData> = docAttachments,
    ) {
        flushPendingUndoCheckpoint()
        pushUndoEntry(TextUndoEntry(prevTitle, prevBody, prevSelection, prevEmbeds, prevDiagrams, prevVoiceClips, prevDocAttachments, prevBlockIdx))
    }

    fun recordTypingUndo(
        prevTitle: String,
        prevBody: String,
        prevSelection: TextRange,
        prevBlockIdx: Int,
        nextText: String,
        isComposing: Boolean,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (pendingUndoCheckpoint == null) {
            pendingUndoCheckpoint = TextUndoEntry(prevTitle, prevBody, prevSelection, embeds, linkedDiagrams, voiceClips, docAttachments, prevBlockIdx)
            lastTypingEditMs = now
            redoStack.clear()
            return
        }
        if (isComposing) {
            lastTypingEditMs = now
            return
        }
        val lenDiff = kotlin.math.abs(nextText.length - prevBody.length)
        val hasNewline = lenDiff > 0 && nextText.length > prevBody.length && nextText.contains('\n') &&
            nextText.count { it == '\n' } != prevBody.count { it == '\n' }
        if (now - lastTypingEditMs >= TEXT_UNDO_COALESCE_MS || lenDiff > 12 || hasNewline) {
            flushPendingUndoCheckpoint()
            pendingUndoCheckpoint = TextUndoEntry(prevTitle, prevBody, prevSelection, embeds, linkedDiagrams, voiceClips, docAttachments, prevBlockIdx)
        }
        lastTypingEditMs = now
        redoStack.clear()
    }

    fun buildUpdatedNote(
        newTitle: String = title,
        newBody: String = serializedMarkdown,
        newEmbeds: List<TextEmbedItem> = embeds,
        newDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
        newVoiceClips: List<VoiceClipData> = voiceClips,
        newDocAttachments: List<DocAttachmentData> = docAttachments,
        base: Note = currentMetaNote,
    ): Note {
        val inlineIds = MD_INLINE_IMAGE_REGEX.findAll(newBody).map { it.groupValues[2].lowercase() }.toSet()
        val bodyWithAllPhotos = buildString {
            append(newBody)
            for (img in newEmbeds) {
                val cleanAid = img.assetId.trim().lowercase()
                if (cleanAid.isNotEmpty() && cleanAid !in inlineIds) {
                    if (isNotEmpty() && !endsWith("\n")) append("\n")
                    append("![图片](asset://$cleanAid)\n")
                }
            }
        }
        val newContent = buildJsonObject {
            put("html", markdownToHtml(bodyWithAllPhotos))
            put("markdown", bodyWithAllPhotos)
            put("embeds", buildJsonArray {
                for (diag in newDiagrams) {
                    add(buildJsonObject {
                        if (diag.id.isNotEmpty()) put("id", diag.id)
                        put("sourceNoteId", diag.sourceNoteId)
                        put("type", diag.type)
                        put("title", diag.title)
                        put("assetId", diag.assetId)
                        if (diag.updatedAt.isNotEmpty()) put("updatedAt", diag.updatedAt)
                    })
                }
            })
            if (newVoiceClips.isNotEmpty()) {
                put("voiceClips", buildJsonArray {
                    for (vc in newVoiceClips) {
                        add(encodeVoiceNoteContent(vc, includeClipMeta = true))
                    }
                })
            }
            if (newDocAttachments.isNotEmpty()) {
                put("docAttachments", buildJsonArray {
                    for (da in newDocAttachments) {
                        add(encodeDocAttachmentJson(da))
                    }
                })
            }
        }
        return base.copy(title = newTitle, content = newContent)
    }

    fun commitSave(
        newTitle: String = title,
        newBody: String = serializedMarkdown,
        newEmbeds: List<TextEmbedItem> = embeds,
        newDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
        newVoiceClips: List<VoiceClipData> = voiceClips,
        newDocAttachments: List<DocAttachmentData> = docAttachments,
        base: Note = currentMetaNote,
    ) {
        val updated = buildUpdatedNote(
            newTitle = newTitle,
            newBody = newBody,
            newEmbeds = newEmbeds,
            newDiagrams = newDiagrams,
            newVoiceClips = newVoiceClips,
            newDocAttachments = newDocAttachments,
            base = base,
        )
        currentMetaNote = updated
        hasDirtyChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    LaunchedEffect(title, bodyRevision, anySegmentComposing) {
        if (hasDirtyChanges && !anySegmentComposing) {
            saveStatus = "未保存"
            delay(600)
            commitSave()
        }
    }

    val latestDirty by rememberUpdatedState(hasDirtyChanges)
    val latestTitle by rememberUpdatedState(title)
    val latestBody by rememberUpdatedState(serializedMarkdown)
    val latestEmbeds by rememberUpdatedState(embeds)
    val latestDiagrams by rememberUpdatedState(linkedDiagrams)
    val latestVoiceClips by rememberUpdatedState(voiceClips)
    val latestDocAttachments by rememberUpdatedState(docAttachments)
    val latestMeta by rememberUpdatedState(currentMetaNote)

    fun flushPendingIfDirty() {
        if (latestDirty) {
            val updated = buildUpdatedNote(
                newTitle = latestTitle,
                newBody = latestBody,
                newEmbeds = latestEmbeds,
                newDiagrams = latestDiagrams,
                newVoiceClips = latestVoiceClips,
                newDocAttachments = latestDocAttachments,
                base = latestMeta,
            )
            currentMetaNote = updated
            hasDirtyChanges = false
            onSaveNote(updated)
            saveStatus = "已保存"
        }
    }

    DisposableEffect(lifecycleOwner, note.id, host.flushRegistry) {
        isEditorDisposed = false
        val unregisterFlush = host.flushRegistry.registerFlush { flushPendingIfDirty() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushPendingIfDirty()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            unregisterFlush()
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushPendingIfDirty()
            isEditorDisposed = true
        }
    }

    BackHandler {
        host.flushRegistry.finalizeActiveRecordings()
        flushPendingIfDirty()
        onBack()
    }

    fun updateSegmentText(
        segIndex: Int,
        nextField: TextFieldValue,
        discreteAction: Boolean = false,
    ) {
        val currentSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Text ?: return
        focusedSegUid = currentSeg.uid
        if (nextField.text == currentSeg.field.text) {
            if (nextField.selection != currentSeg.field.selection || nextField.composition != currentSeg.field.composition) {
                editSegments = editSegments.toMutableList().also {
                    it[segIndex] = currentSeg.copy(field = nextField)
                }
            }
            return
        }

        val prevMd = serializedMarkdown
        val prevSel = currentSeg.field.selection
        val updatedList = editSegments.toMutableList()
        notifyUserActivity()

        if (nextField.composition == null && MD_INLINE_IMAGE_REGEX.containsMatchIn(nextField.text)) {
            val expanded = parseNoteBodyBlocks(nextField.text)
            val expandedSegs = expanded.map { b ->
                when (b) {
                    is NoteBodyBlock.Text -> EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(b.text, TextRange(b.text.length)))
                    is NoteBodyBlock.Image -> EditableNoteSegment.Image(
                        allocateSegmentUid(),
                        b.assetId,
                        b.alt,
                        b.widthPercent,
                        b.wrapMode,
                    )
                    is NoteBodyBlock.Voice -> EditableNoteSegment.Voice(
                        allocateSegmentUid(),
                        b.voiceId,
                    )
                    is NoteBodyBlock.Doc -> EditableNoteSegment.Doc(
                        allocateSegmentUid(),
                        b.docId,
                    )
                }
            }
            updatedList.removeAt(segIndex)
            updatedList.addAll(segIndex, expandedSegs)
            val addedAssets = expanded.filterIsInstance<NoteBodyBlock.Image>().map { it.assetId }
            var nextEmbeds = embeds
            for (aid in addedAssets) {
                if (nextEmbeds.none { it.assetId.equals(aid, ignoreCase = true) }) {
                    nextEmbeds = nextEmbeds + TextEmbedItem(aid, "image/png", "image")
                }
            }
            embeds = nextEmbeds
            val tailUid = expandedSegs.lastOrNull { it is EditableNoteSegment.Text }?.uid ?: focusedSegUid
            focusedSegUid = tailUid
            pendingFocusUid = tailUid
        } else {
            updatedList[segIndex] = currentSeg.copy(field = nextField)
        }

        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(updatedList))
        if (discreteAction) {
            pushUndo(title, prevMd, embeds, linkedDiagrams, voiceClips, prevSel, segIndex)
        } else {
            recordTypingUndo(
                prevTitle = title,
                prevBody = prevMd,
                prevSelection = prevSel,
                prevBlockIdx = segIndex,
                nextText = nextMd,
                isComposing = nextField.composition != null,
            )
        }
        editSegments = updatedList
        bodyRevision++
        hasDirtyChanges = true
        saveStatus = "未保存"
    }

    fun applyLinePrefix(prefix: String) {
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text ?: return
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
        updateSegmentText(idx, TextFieldValue(nextText, TextRange(nextCursor)), discreteAction = true)
    }

    fun wrapSelection(left: String, right: String, placeholder: String) {
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text ?: return
        val text = seg.field.text
        val start = seg.field.selection.min.coerceIn(0, text.length)
        val end = seg.field.selection.max.coerceIn(0, text.length)
        val selected = text.substring(start, end)
        val insert = if (selected.isNotEmpty()) "$left$selected$right" else "$left$placeholder$right"
        val nextText = text.substring(0, start) + insert + text.substring(end)
        val cursorStart = start + left.length
        val cursorEnd = if (selected.isNotEmpty()) cursorStart + selected.length else cursorStart + placeholder.length
        updateSegmentText(idx, TextFieldValue(nextText, TextRange(cursorStart, cursorEnd)), discreteAction = true)
    }

    fun insertBlockAtCursor(snippet: String) {
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text ?: return
        val text = seg.field.text
        val pos = seg.field.selection.max.coerceIn(0, text.length)
        val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
        val suffix = if (pos < text.length && text[pos] != '\n') "\n" else ""
        val insert = "$prefix$snippet$suffix"
        val nextText = text.substring(0, pos) + insert + text.substring(pos)
        val nextCursor = (pos + insert.length).coerceIn(0, nextText.length)
        updateSegmentText(idx, TextFieldValue(nextText, TextRange(nextCursor)), discreteAction = true)
    }

    fun insertImageSegmentAtCursor(item: TextEmbedItem) {
        val prevMd = serializedMarkdown
        val idx = activeTextIndex()
        val prevSel = activeSelection()
        pushUndo(title, prevMd, embeds, linkedDiagrams, voiceClips, prevSel, idx)

        val nextEmbeds = if (embeds.any { it.assetId.equals(item.assetId, ignoreCase = true) }) embeds else embeds + item
        embeds = nextEmbeds

        val mutable = editSegments.toMutableList()
        val targetSeg = mutable.getOrNull(idx) as? EditableNoteSegment.Text
        val afterUid = allocateSegmentUid()
        if (targetSeg != null) {
            val raw = targetSeg.field.text
            val splitPos = targetSeg.field.selection.max.coerceIn(0, raw.length)
            var before = raw.substring(0, splitPos)
            if (before.endsWith("\n")) before = before.dropLast(1)
            var after = raw.substring(splitPos)
            if (after.startsWith("\n")) after = after.substring(1)
            mutable[idx] = EditableNoteSegment.Text(targetSeg.uid, TextFieldValue(before, TextRange(before.length)))
            mutable.add(idx + 1, EditableNoteSegment.Image(allocateSegmentUid(), item.assetId, "图片"))
            mutable.add(idx + 2, EditableNoteSegment.Text(afterUid, TextFieldValue(after, TextRange(0))))
        } else {
            mutable.add(EditableNoteSegment.Image(allocateSegmentUid(), item.assetId, "图片"))
            mutable.add(EditableNoteSegment.Text(afterUid, TextFieldValue("", TextRange.Zero)))
        }
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd, newEmbeds = nextEmbeds)
    }

    fun updateImageSegmentLayout(segIndex: Int, nextWidth: Int? = null, nextWrap: String? = null) {
        val imgSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return
        val resolvedWrap = nextWrap ?: imgSeg.wrapMode
        val resolvedWidth = when {
            nextWidth != null -> nextWidth.coerceIn(20, 100)
            nextWrap != null && nextWrap != "none" && imgSeg.wrapMode == "none" && imgSeg.widthPercent > 65 -> 45
            else -> imgSeg.widthPercent.coerceIn(20, 100)
        }
        if (resolvedWidth == imgSeg.widthPercent && resolvedWrap == imgSeg.wrapMode) return
        val mutable = editSegments.toMutableList()
        mutable[segIndex] = imgSeg.copy(widthPercent = resolvedWidth, wrapMode = resolvedWrap)
        editSegments = mutable
        bodyRevision++
        hasDirtyChanges = true
        saveStatus = "未保存"
    }

    fun moveImageSegment(segIndex: Int, direction: Int) {
        val imgSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())
        val mutable = editSegments.toMutableList()
        if (direction < 0 && segIndex - 1 in mutable.indices) {
            val prev = mutable[segIndex - 1]
            if (prev is EditableNoteSegment.Text && prev.field.text.isNotEmpty()) {
                val lines = prev.field.text.split('\n')
                val movedLine = lines.last()
                val remain = lines.dropLast(1).joinToString("\n")
                mutable[segIndex - 1] = prev.copy(field = TextFieldValue(remain, TextRange(remain.length)))
                val nextSeg = mutable.getOrNull(segIndex + 1) as? EditableNoteSegment.Text
                if (nextSeg != null) {
                    val joined = if (nextSeg.field.text.isEmpty()) movedLine else "$movedLine\n${nextSeg.field.text}"
                    mutable[segIndex + 1] = nextSeg.copy(field = TextFieldValue(joined, TextRange(0)))
                } else {
                    mutable.add(segIndex + 1, EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(movedLine)))
                }
            } else if (segIndex - 2 in mutable.indices) {
                val prev2 = mutable.removeAt(segIndex)
                mutable.add(segIndex - 2, prev2)
            }
        } else if (direction > 0 && segIndex + 1 in mutable.indices) {
            val next = mutable[segIndex + 1]
            if (next is EditableNoteSegment.Text && next.field.text.isNotEmpty()) {
                val lines = next.field.text.split('\n')
                val movedLine = lines.first()
                val remain = lines.drop(1).joinToString("\n")
                mutable[segIndex + 1] = next.copy(field = TextFieldValue(remain, TextRange(0)))
                val prevSeg = mutable.getOrNull(segIndex - 1) as? EditableNoteSegment.Text
                if (prevSeg != null) {
                    val joined = if (prevSeg.field.text.isEmpty()) movedLine else "${prevSeg.field.text}\n$movedLine"
                    mutable[segIndex - 1] = prevSeg.copy(field = TextFieldValue(joined, TextRange(joined.length)))
                } else {
                    mutable.add(segIndex, EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(movedLine)))
                }
            } else if (segIndex + 2 < mutable.size) {
                val movedImg = mutable.removeAt(segIndex)
                mutable.add((segIndex + 2).coerceAtMost(mutable.size), movedImg)
            }
        }
        editSegments = mutable
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd)
    }

    fun removeImageSegmentAt(segIndex: Int) {
        val imgSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())

        val mutable = editSegments.toMutableList()
        mutable.removeAt(segIndex)

        // Merge neighboring Text segments around the removed image
        if (segIndex - 1 in mutable.indices && segIndex in mutable.indices) {
            val prevText = mutable[segIndex - 1] as? EditableNoteSegment.Text
            val nextText = mutable[segIndex] as? EditableNoteSegment.Text
            if (prevText != null && nextText != null) {
                val mergedStr = when {
                    prevText.field.text.isEmpty() -> nextText.field.text
                    nextText.field.text.isEmpty() -> prevText.field.text
                    else -> "${prevText.field.text}\n${nextText.field.text}"
                }
                val cursor = prevText.field.text.length.coerceIn(0, mergedStr.length)
                mutable[segIndex - 1] = EditableNoteSegment.Text(prevText.uid, TextFieldValue(mergedStr, TextRange(cursor)))
                mutable.removeAt(segIndex)
                focusedSegUid = prevText.uid
            }
        }
        if (mutable.none { it is EditableNoteSegment.Text }) {
            val fallbackUid = allocateSegmentUid()
            mutable.add(EditableNoteSegment.Text(fallbackUid, TextFieldValue("")))
            focusedSegUid = fallbackUid
        }

        val stillReferenced = mutable.any {
            it is EditableNoteSegment.Image && it.assetId.equals(imgSeg.assetId, ignoreCase = true)
        }
        val nextEmbeds = if (stillReferenced) {
            embeds
        } else {
            embeds.filterNot { it.assetId.equals(imgSeg.assetId, ignoreCase = true) }
        }
        embeds = nextEmbeds
        editSegments = mutable
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd, newEmbeds = nextEmbeds)
    }

    fun insertVoiceClipAtCursor(clip: VoiceClipData, autoStart: Boolean = false) {
        val prevMd = serializedMarkdown
        val idx = activeTextIndex()
        val prevSel = activeSelection()
        pushUndo(title, prevMd, embeds, linkedDiagrams, voiceClips, prevSel, idx)

        val nextVoice = voiceClips.filterNot { it.id == clip.id } + clip
        voiceClips = nextVoice
        if (autoStart) autoRecordClipId = clip.id

        val mutable = editSegments.toMutableList()
        val targetSeg = mutable.getOrNull(idx) as? EditableNoteSegment.Text
        val afterUid = allocateSegmentUid()
        if (targetSeg != null) {
            val raw = targetSeg.field.text
            val splitPos = targetSeg.field.selection.max.coerceIn(0, raw.length)
            var before = raw.substring(0, splitPos)
            if (before.endsWith("\n")) before = before.dropLast(1)
            var after = raw.substring(splitPos)
            if (after.startsWith("\n")) after = after.substring(1)
            mutable[idx] = EditableNoteSegment.Text(targetSeg.uid, TextFieldValue(before, TextRange(before.length)))
            mutable.add(idx + 1, EditableNoteSegment.Voice(allocateSegmentUid(), clip.id))
            mutable.add(idx + 2, EditableNoteSegment.Text(afterUid, TextFieldValue(after, TextRange(0))))
        } else {
            mutable.add(EditableNoteSegment.Voice(allocateSegmentUid(), clip.id))
            mutable.add(EditableNoteSegment.Text(afterUid, TextFieldValue("", TextRange.Zero)))
        }
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd, newVoiceClips = nextVoice)
    }

    fun removeVoiceSegmentAt(segIndex: Int) {
        val vSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Voice ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())

        val mutable = editSegments.toMutableList()
        mutable.removeAt(segIndex)
        if (segIndex - 1 in mutable.indices && segIndex in mutable.indices) {
            val prevText = mutable[segIndex - 1] as? EditableNoteSegment.Text
            val nextText = mutable[segIndex] as? EditableNoteSegment.Text
            if (prevText != null && nextText != null) {
                val mergedStr = when {
                    prevText.field.text.isEmpty() -> nextText.field.text
                    nextText.field.text.isEmpty() -> prevText.field.text
                    else -> "${prevText.field.text}\n${nextText.field.text}"
                }
                val cursor = prevText.field.text.length.coerceIn(0, mergedStr.length)
                mutable[segIndex - 1] = EditableNoteSegment.Text(prevText.uid, TextFieldValue(mergedStr, TextRange(cursor)))
                mutable.removeAt(segIndex)
                focusedSegUid = prevText.uid
            }
        }
        if (mutable.none { it is EditableNoteSegment.Text }) {
            val fallbackUid = allocateSegmentUid()
            mutable.add(EditableNoteSegment.Text(fallbackUid, TextFieldValue("")))
            focusedSegUid = fallbackUid
        }
        val stillUsed = mutable.any { it is EditableNoteSegment.Voice && it.voiceId == vSeg.voiceId }
        val nextVoice = if (stillUsed) voiceClips else voiceClips.filterNot { it.id == vSeg.voiceId }
        voiceClips = nextVoice
        editSegments = mutable
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd, newVoiceClips = nextVoice)
    }

    fun insertDocAttachmentAtCursor(doc: DocAttachmentData, openEditorNow: Boolean = false) {
        val prevMd = serializedMarkdown
        val idx = activeTextIndex()
        val prevSel = activeSelection()
        pushUndo(title, prevMd, embeds, linkedDiagrams, voiceClips, prevSel, idx, docAttachments)

        val nextDocs = docAttachments.filterNot { it.id == doc.id } + doc
        docAttachments = nextDocs
        if (openEditorNow) autoOpenDocId = doc.id

        val mutable = editSegments.toMutableList()
        val targetSeg = mutable.getOrNull(idx) as? EditableNoteSegment.Text
        val afterUid = allocateSegmentUid()
        if (targetSeg != null) {
            val raw = targetSeg.field.text
            val splitPos = targetSeg.field.selection.max.coerceIn(0, raw.length)
            var before = raw.substring(0, splitPos)
            if (before.endsWith("\n")) before = before.dropLast(1)
            var after = raw.substring(splitPos)
            if (after.startsWith("\n")) after = after.substring(1)
            mutable[idx] = EditableNoteSegment.Text(targetSeg.uid, TextFieldValue(before, TextRange(before.length)))
            mutable.add(idx + 1, EditableNoteSegment.Doc(allocateSegmentUid(), doc.id))
            mutable.add(idx + 2, EditableNoteSegment.Text(afterUid, TextFieldValue(after, TextRange(0))))
        } else {
            mutable.add(EditableNoteSegment.Doc(allocateSegmentUid(), doc.id))
            mutable.add(EditableNoteSegment.Text(afterUid, TextFieldValue("", TextRange.Zero)))
        }
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd, newDocAttachments = nextDocs)
    }

    fun removeDocSegmentAt(segIndex: Int) {
        val dSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Doc ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex(), docAttachments)

        val mutable = editSegments.toMutableList()
        mutable.removeAt(segIndex)
        if (segIndex - 1 in mutable.indices && segIndex in mutable.indices) {
            val prevText = mutable[segIndex - 1] as? EditableNoteSegment.Text
            val nextText = mutable[segIndex] as? EditableNoteSegment.Text
            if (prevText != null && nextText != null) {
                val mergedStr = when {
                    prevText.field.text.isEmpty() -> nextText.field.text
                    nextText.field.text.isEmpty() -> prevText.field.text
                    else -> "${prevText.field.text}\n${nextText.field.text}"
                }
                val cursor = prevText.field.text.length.coerceIn(0, mergedStr.length)
                mutable[segIndex - 1] = EditableNoteSegment.Text(prevText.uid, TextFieldValue(mergedStr, TextRange(cursor)))
                mutable.removeAt(segIndex)
                focusedSegUid = prevText.uid
            }
        }
        if (mutable.none { it is EditableNoteSegment.Text }) {
            val fallbackUid = allocateSegmentUid()
            mutable.add(EditableNoteSegment.Text(fallbackUid, TextFieldValue("")))
            focusedSegUid = fallbackUid
        }
        val stillUsed = mutable.any { it is EditableNoteSegment.Doc && it.docId == dSeg.docId }
        val nextDocs = if (stillUsed) docAttachments else docAttachments.filterNot { it.id == dSeg.docId }
        docAttachments = nextDocs
        editSegments = mutable
        bodyRevision++
        val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(mutable))
        commitSave(newBody = nextMd, newDocAttachments = nextDocs)
    }

    val inlineDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    var displayName = ""
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val colIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (colIdx >= 0 && !c.isNull(colIdx)) {
                                displayName = c.getString(colIdx).orEmpty().trim()
                            }
                        }
                    }
                    val rawMime = context.contentResolver.getType(uri)?.trim().orEmpty()
                    val (normMime, ext) = OfficeCodec.normalizeMimeAndExt(displayName, rawMime)
                    val finalName = displayName.ifEmpty { "文档$ext" }
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        readStreamBounded(it, 40 * 1024 * 1024)
                    } ?: error("文档体积超出上限")
                    if (bytes.isEmpty()) error("文档内容为空")
                    val (aid, savedMime) = vault.saveAsset(bytes, normMime)
                    val docId = "doc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
                    DocAttachmentData(
                        id = docId,
                        assetId = aid,
                        fileName = finalName,
                        mime = savedMime,
                        docKind = OfficeCodec.classifyDocKind(finalName, savedMime),
                        sizeBytes = bytes.size.toLong(),
                        updatedAt = utcNowIso(),
                    )
                }
            }
            loaded.onSuccess { newDoc ->
                insertDocAttachmentAtCursor(newDoc, openEditorNow = false)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "导入文档失败")
            }
        }
    }

    val inlineAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val rawMime = context.contentResolver.getType(uri)?.trim()?.lowercase().orEmpty()
                    val cleanMime = if (rawMime.startsWith("audio/")) rawMime else "audio/mp4"
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        readStreamBounded(it, VoiceClient.MAX_AUDIO_UPLOAD_BYTES)
                    } ?: error("音频文件过大（单段上限 50MB）")
                    if (bytes.isEmpty()) error("音频文件为空")
                    val ext = ParcelCodec.mimeToExt(cleanMime).takeIf { it != ".bin" } ?: ".m4a"
                    val tmpDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
                    val tmp = File(tmpDir, "probe_${System.nanoTime()}$ext")
                    val durMs = try {
                        tmp.writeBytes(bytes)
                        probeAudioDurationMs(tmp)
                    } finally {
                        runCatching { tmp.delete() }
                    }
                    val (aid, savedMime) = vault.saveAsset(bytes, cleanMime)
                    val clipId = "vc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
                    VoiceClipData(
                        id = clipId,
                        title = "语音片段",
                        segments = listOf(VoiceSegment(assetId = aid, mime = savedMime, durationMs = durMs.coerceAtLeast(1000L), createdAt = utcNowIso())),
                        durationMs = durMs.coerceAtLeast(1000L),
                    )
                }
            }
            loaded.onSuccess { newClip ->
                insertVoiceClipAtCursor(newClip, autoStart = false)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "导入音频失败")
            }
        }
    }

    fun runOcrPayloads(
        busyTag: String,
        payloads: List<OcrSourcePayload>,
        indexToVaultOnSuccess: Boolean = false,
    ) {
        if (payloads.isEmpty()) return
        if (!ocrConfig.configured) {
            scope.launch { snackbarHostState.showSnackbar("请先在设置中填写识别服务地址") }
            return
        }
        if (ocrBusyId != null) return
        ocrBusyId = busyTag
        scope.launch {
            val hasPdf = payloads.any { OcrClient.isPdfPayload(it.bytes, it.mime) }
            val fetchFmt = if (hasPdf) "markdown" else "text"
            val texts = mutableListOf<String>()
            var lastError = ""
            var allLong = payloads.isNotEmpty()
            withContext(Dispatchers.IO) {
                for (item in payloads) {
                    if (!OcrClient.isLongScreenshot(item.bytes)) {
                        allLong = false
                    }
                    val reqFmt = if (fetchFmt == "markdown" && OcrClient.isLongScreenshot(item.bytes)) {
                        "text"
                    } else {
                        fetchFmt
                    }
                    val res = runCatching {
                        OcrClient.recognizeBytes(
                            imageBytes = item.bytes,
                            mime = item.mime,
                            config = ocrConfig,
                            format = reqFmt,
                        )
                    }.getOrElse {
                        OcrRecognizeResult(ok = false, error = it.message ?: "识别失败")
                    }
                    if (res.ok && res.text.isNotBlank()) {
                        texts.add(res.text.trim())
                    } else if (res.error.isNotBlank()) {
                        lastError = res.error
                    }
                }
                if (indexToVaultOnSuccess && texts.isNotEmpty()) {
                    val indexedText = texts.joinToString("\n\n")
                    runCatching {
                        vault.updateNoteOcrText(currentMetaNote.id, indexedText, append = true)
                        for (item in payloads) {
                            item.assetId?.let { vault.recordNoteOcrAsset(currentMetaNote.id, it) }
                        }
                    }
                }
            }
            ocrBusyId = null
            if (texts.isNotEmpty()) {
                val joined = texts.joinToString("\n\n")
                val hasTable = hasPdf && joined.lineSequence().any { isGfmTableSeparator(it) }
                val uiInitFmt = if (hasTable) "markdown" else "text"
                ocrSession = OcrSheetSession(
                    sessionId = System.currentTimeMillis(),
                    payloads = payloads,
                    initialFormat = uiInitFmt,
                    initialTextResult = if (uiInitFmt == "text") joined else null,
                    initialMarkdownResult = if (fetchFmt == "markdown") joined else null,
                    allLongImages = allLong,
                )
            } else {
                snackbarHostState.showSnackbar(lastError.ifBlank { "未识别到文字" })
            }
        }
    }

    fun runOcrForAssets(assetIds: List<String>) {
        if (assetIds.isEmpty() || ocrBusyId != null) return
        if (!ocrConfig.configured) {
            scope.launch { snackbarHostState.showSnackbar("请先在设置中填写识别服务地址") }
            return
        }
        scope.launch {
            val payloads = withContext(Dispatchers.IO) {
                assetIds.mapNotNull { id ->
                    runCatching {
                        val (bytes, mime) = vault.getAssetBytes(id)
                        OcrSourcePayload(bytes = bytes, mime = mime, assetId = id)
                    }.getOrNull()
                }
            }
            if (payloads.isEmpty()) {
                snackbarHostState.showSnackbar("读取图片失败")
            } else {
                runOcrPayloads(busyTag = assetIds.first(), payloads = payloads)
            }
        }
    }

    fun insertImageBytesAndAutoIndex(bytes: ByteArray, mime: String, notifyMessage: String? = null) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val (assetId, resolvedMime) = vault.saveAsset(bytes, mime)
                    TextEmbedItem(assetId = assetId, mime = resolvedMime, name = "image")
                }
            }
            saved.onSuccess { item ->
                insertImageSegmentAtCursor(item)
                if (!notifyMessage.isNullOrBlank()) {
                    snackbarHostState.showSnackbar(notifyMessage)
                }

                if (!item.mime.equals("image/gif", ignoreCase = true) && ocrConfig.autoIndex && ocrConfig.configured) {
                    bgScope.launch(Dispatchers.IO) {
                        runCatching {
                            val res = OcrClient.enqueueAutoIndex(
                                imageBytes = bytes,
                                mime = item.mime,
                                config = ocrConfig,
                            )
                            if (res.ok && res.text.isNotBlank()) {
                                vault.updateNoteOcrText(note.id, res.text.trim(), append = true)
                                vault.recordNoteOcrAsset(note.id, item.assetId)
                            }
                        }
                    }
                }
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "添加图片失败")
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val rawMime = context.contentResolver.getType(uri)?.trim()?.lowercase().orEmpty()
            val pathLc = uri.toString().substringBefore('?').lowercase()
            val isVideo = rawMime.startsWith("video/") ||
                pathLc.endsWith(".mp4") ||
                pathLc.endsWith(".mov") ||
                pathLc.endsWith(".webm") ||
                pathLc.endsWith(".m4v") ||
                pathLc.endsWith(".mkv") ||
                pathLc.endsWith(".avi")
            if (isVideo) {
                saveStatus = "正在转换动图…"
                val gifRes = withContext(Dispatchers.Default) {
                    runCatching { convertVideoUriToGifBytes(context, uri) }
                }
                gifRes.onSuccess { gifBytes ->
                    insertImageBytesAndAutoIndex(gifBytes, "image/gif", notifyMessage = "已插入动图")
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    saveStatus = if (hasDirtyChanges) "未保存" else "已保存"
                    snackbarHostState.showSnackbar(err.message ?: "动图转换失败")
                }
                return@launch
            }
            val readRes = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = rawMime.ifBlank { "image/png" }
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        readStreamBounded(it, OcrClient.MAX_RAW_UPLOAD_BYTES)
                    } ?: error("文件体积过大")
                    bytes to mime
                }
            }
            readRes.onSuccess { (bytes, mime) ->
                insertImageBytesAndAutoIndex(bytes, mime)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "读取图片失败")
            }
        }
    }

    fun openCropForAsset(assetId: String) {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { vault.getAssetBytes(assetId) }
            }
            loaded.onSuccess { (bytes, mime) ->
                cropRequest = PerspectiveCropRequest(
                    requestId = System.currentTimeMillis(),
                    rawBytes = bytes,
                    mime = mime,
                    assetId = assetId,
                    isCameraCapture = false,
                )
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "读取图片失败")
            }
        }
    }

    val ocrFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val crMime = context.contentResolver.getType(uri).orEmpty()
            val headerBytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { ins ->
                        val hdr = ByteArray(8)
                        val n = ins.read(hdr)
                        if (n > 0) hdr.copyOf(n) else ByteArray(0)
                    }
                }.getOrNull() ?: ByteArray(0)
            }
            val isPdf = OcrClient.isPdfPayload(headerBytes, crMime) ||
                uri.toString().substringBefore('?').endsWith(".pdf", ignoreCase = true)

            if (isPdf) {
                // Open PDF via seekable ParcelFileDescriptor (no 15 MiB upfront cap — supports 100+ MB books!)
                runCatching { PdfPreviewSession.openUri(context, uri) }
                    .onSuccess { session -> activePdfSession = session }
                    .onFailure { err -> snackbarHostState.showSnackbar(err.message ?: "无法打开 PDF") }
                return@launch
            }

            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取文件")
                    val bytes = stream.use { readStreamBounded(it, OcrClient.MAX_RAW_UPLOAD_BYTES) }
                        ?: error("文件体积过大")
                    if (bytes.isEmpty()) error("文件为空")
                    OcrSourcePayload(bytes = bytes, mime = crMime.ifBlank { "image/png" }, assetId = null)
                }
            }
            loaded.onSuccess { payload ->
                runOcrPayloads(busyTag = "_external_file_", payloads = listOf(payload))
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "读取文件失败")
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = pendingCameraFilePath?.let { File(it) }
        val shouldRectify = pendingCameraIsRectify
        pendingCameraFilePath = null
        pendingCameraIsRectify = false
        if (!success || file == null || !file.exists()) {
            file?.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { file.readBytes() }.getOrNull().also { file.delete() }
            }
            if (bytes != null && bytes.isNotEmpty()) {
                if (shouldRectify) {
                    cropRequest = PerspectiveCropRequest(
                        requestId = System.currentTimeMillis(),
                        rawBytes = bytes,
                        mime = "image/jpeg",
                        assetId = null,
                        isCameraCapture = true,
                    )
                } else {
                    insertImageBytesAndAutoIndex(bytes, "image/jpeg")
                }
            } else {
                snackbarHostState.showSnackbar("读取照片失败")
            }
        }
    }

    fun launchCameraCapture(rectifyAfterCapture: Boolean = false) {
        runCatching {
            val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            pendingCameraFilePath = file.absolutePath
            pendingCameraIsRectify = rectifyAfterCapture
            takePictureLauncher.launch(uri)
        }.onFailure {
            pendingCameraFilePath = null
            pendingCameraIsRectify = false
            scope.launch { snackbarHostState.showSnackbar("无法启动相机") }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCameraCapture(rectifyAfterCapture = pendingCameraIsRectify)
        } else {
            pendingCameraIsRectify = false
            scope.launch {
                val res = snackbarHostState.showSnackbar(
                    message = "需要相机权限以拍照",
                    actionLabel = "设置",
                    duration = SnackbarDuration.Short,
                )
                if (res == SnackbarResult.ActionPerformed) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        )
                    }
                }
            }
        }
    }

    fun requestCameraAndCapture(rectifyAfterCapture: Boolean = false) {
        pendingCameraIsRectify = rectifyAfterCapture
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            launchCameraCapture(rectifyAfterCapture = rectifyAfterCapture)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        containerColor = colors.bgApp,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            EditorTopBar(
                note = currentMetaNote,
                notebooks = notebooks,
                saveStatusText = saveStatus,
                onBack = {
                    host.flushRegistry.finalizeActiveRecordings()
                    flushPendingIfDirty()
                    onBack()
                },
                onShare = {
                    host.flushRegistry.finalizeActiveRecordings()
                    flushPendingIfDirty()
                    onShare()
                },
                onUpdateNoteMeta = { updatedMeta ->
                    commitSave(base = updatedMeta)
                },
                onDeleteNote = onDeleteNote,
                onFlushPending = {
                    host.flushRegistry.finalizeActiveRecordings()
                    flushPendingIfDirty()
                },
            )
        },
        bottomBar = {
            Surface(
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .bottomEditorSafePadding(),
                ) {
                    if (editorMode == "edit") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .systemGestureExclusion()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val canUndo = undoStack.isNotEmpty() || pendingUndoCheckpoint != null
                            IconButton(
                                onClick = {
                                    flushPendingUndoCheckpoint()
                                    if (undoStack.isNotEmpty()) {
                                        redoStack.add(
                                            TextUndoEntry(
                                                title = title,
                                                body = serializedMarkdown,
                                                selection = activeSelection(),
                                                embeds = embeds,
                                                diagrams = linkedDiagrams,
                                                voiceClips = voiceClips,
                                                docAttachments = docAttachments,
                                                focusedBlockIndex = activeTextIndex(),
                                            )
                                        )
                                        val prev = undoStack.removeAt(undoStack.lastIndex)
                                        title = prev.title
                                        embeds = prev.embeds
                                        linkedDiagrams = prev.diagrams
                                        voiceClips = prev.voiceClips
                                        docAttachments = prev.docAttachments
                                        replaceSegmentsFromMarkdown(prev.body, prev.embeds, prev.voiceClips, prev.docAttachments, prev.focusedBlockIndex, prev.selection)
                                        hasDirtyChanges = true
                                        saveStatus = "未保存"
                                    }
                                },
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
                                onClick = {
                                    flushPendingUndoCheckpoint()
                                    if (redoStack.isNotEmpty()) {
                                        undoStack.add(
                                            TextUndoEntry(
                                                title = title,
                                                body = serializedMarkdown,
                                                selection = activeSelection(),
                                                embeds = embeds,
                                                diagrams = linkedDiagrams,
                                                voiceClips = voiceClips,
                                                docAttachments = docAttachments,
                                                focusedBlockIndex = activeTextIndex(),
                                            )
                                        )
                                        val next = redoStack.removeAt(redoStack.lastIndex)
                                        title = next.title
                                        embeds = next.embeds
                                        linkedDiagrams = next.diagrams
                                        voiceClips = next.voiceClips
                                        docAttachments = next.docAttachments
                                        replaceSegmentsFromMarkdown(next.body, next.embeds, next.voiceClips, next.docAttachments, next.focusedBlockIndex, next.selection)
                                        hasDirtyChanges = true
                                        saveStatus = "未保存"
                                    }
                                },
                                enabled = redoStack.isNotEmpty(),
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Redo,
                                    contentDescription = "重做",
                                    tint = if (redoStack.isNotEmpty()) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            FormatLabelButton("H1") { applyLinePrefix("# ") }
                            FormatLabelButton("H2") { applyLinePrefix("## ") }
                            FormatIconButton(Icons.Rounded.FormatBold, "粗体") { wrapSelection("**", "**", "粗体") }
                            FormatIconButton(Icons.Rounded.FormatItalic, "斜体") { wrapSelection("*", "*", "斜体") }
                            FormatLabelButton("高亮") { wrapSelection("==", "==", "重点") }
                            FormatIconButton(Icons.Rounded.CheckBox, "待办") { applyLinePrefix("- [ ] ") }
                            FormatIconButton(Icons.AutoMirrored.Rounded.FormatListBulleted, "列表") { applyLinePrefix("- ") }
                            FormatLabelButton("1.") { applyLinePrefix("1. ") }
                            FormatIconButton(Icons.Rounded.FormatQuote, "引用") { applyLinePrefix("> ") }
                            FormatIconButton(Icons.Rounded.Code, "代码") { wrapSelection("`", "`", "代码") }
                            FormatLabelButton("代码块") { wrapSelection("\n```\n", "\n```\n", "代码") }
                            FormatLabelButton("表格") { showTableDialog = true }
                            FormatLabelButton("翻译") { showTranslateSheet = true }
                            FormatIconButton(Icons.Rounded.HorizontalRule, "分割线") { insertBlockAtCursor("---") }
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
                            TextButton(onClick = { requestCameraAndCapture() }) {
                                Icon(
                                    imageVector = Icons.Rounded.CameraAlt,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("拍照", color = colors.textPrimary)
                            }
                            TextButton(onClick = { imagePicker.launch(arrayOf("image/*", "video/*")) }) {
                                Icon(
                                    imageVector = Icons.Rounded.AddPhotoAlternate,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("相册", color = colors.textPrimary)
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
                                            inlineDocPicker.launch(
                                                arrayOf(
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
                                            )
                                        },
                                    )
                                    for ((kKey, kLabel) in listOf("doc" to "新建文档", "sheet" to "新建表格", "ppt" to "新建演示")) {
                                        DropdownMenuItem(
                                            text = { Text(kLabel, color = colors.textPrimary) },
                                            onClick = {
                                                showDocMenu = false
                                                scope.launch {
                                                    val created = withContext(Dispatchers.IO) {
                                                        runCatching {
                                                            val (bytes, fname, mime) = OfficeCodec.createBlank(kKey)
                                                            val (aid, savedMime) = vault.saveAsset(bytes, mime)
                                                            val docId = "doc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
                                                            DocAttachmentData(
                                                                id = docId,
                                                                assetId = aid,
                                                                fileName = fname,
                                                                mime = savedMime,
                                                                docKind = kKey,
                                                                sizeBytes = bytes.size.toLong(),
                                                                updatedAt = utcNowIso(),
                                                            )
                                                        }
                                                    }
                                                    created.onSuccess { d ->
                                                        insertDocAttachmentAtCursor(d, openEditorNow = true)
                                                    }.onFailure { err ->
                                                        snackbarHostState.showSnackbar(err.message ?: "创建失败")
                                                    }
                                                }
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
                                            val clipId = "vc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
                                            insertVoiceClipAtCursor(
                                                VoiceClipData(id = clipId, title = "语音片段"),
                                                autoStart = true,
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("插入语音笔记", color = colors.textPrimary) },
                                        onClick = {
                                            showVoiceMenu = false
                                            showVoicePickerSheet = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("导入音频", color = colors.textPrimary) },
                                        onClick = {
                                            showVoiceMenu = false
                                            inlineAudioPicker.launch("audio/*")
                                        },
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    if (!ocrConfig.configured) {
                                        scope.launch { snackbarHostState.showSnackbar("请先在设置中填写识别服务地址") }
                                    } else {
                                        showOcrPickerSheet = true
                                    }
                                },
                                enabled = ocrBusyId == null,
                            ) {
                                if (ocrBusyId != null) {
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
                            TextButton(onClick = { showTranslateSheet = true }) {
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
                            TextButton(onClick = { commitSave() }) {
                                Text("保存", color = colors.accent, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = { next ->
                        if (next != title) {
                            notifyUserActivity()
                            recordTypingUndo(
                                prevTitle = title,
                                prevBody = serializedMarkdown,
                                prevSelection = activeSelection(),
                                prevBlockIdx = activeTextIndex(),
                                nextText = serializedMarkdown,
                                isComposing = false,
                            )
                            title = next
                            hasDirtyChanges = true
                            saveStatus = "未保存"
                        }
                    },
                    textStyle = MaterialTheme.typography.headlineSmall.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text(
                                text = "标题",
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.textMuted,
                            )
                        }
                        inner()
                    },
                    modifier = Modifier.weight(1f),
                )
                PillToggleGroup(
                    options = listOf("edit" to "编辑", "preview" to "预览"),
                    selectedKey = editorMode,
                    onSelect = { nextMode ->
                        if (nextMode != editorMode) {
                            if (editorMode == "edit") {
                                autoRecordClipId = null
                                host.flushRegistry.finalizeActiveRecordings()
                                flushPendingIfDirty()
                            }
                            editorMode = nextMode
                        }
                    },
                    modifier = Modifier.width(120.dp),
                )
            }

            HorizontalDivider(color = colors.borderSubtle)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (editorMode == "edit") {
                    val hasAnyMediaSeg = editSegments.any { it !is EditableNoteSegment.Text }
                    val allTextEmpty = editSegments.all { it !is EditableNoteSegment.Text || it.field.text.isEmpty() }

                    var segIdx = 0
                    while (segIdx < editSegments.size) {
                        val seg = editSegments[segIdx]
                        val nextWrappedText = if (
                            seg is EditableNoteSegment.Image &&
                            (seg.wrapMode == "left" || seg.wrapMode == "right")
                        ) {
                            editSegments.getOrNull(segIdx + 1) as? EditableNoteSegment.Text
                        } else {
                            null
                        }

                        if (seg is EditableNoteSegment.Image && nextWrappedText != null) {
                            val imgIdx = segIdx
                            val txtIdx = segIdx + 1
                            val item = embeds.firstOrNull { it.assetId.equals(seg.assetId, ignoreCase = true) }
                                ?: TextEmbedItem(seg.assetId, "image/png", "image")
                            val imgWeight = (seg.widthPercent.coerceIn(20, 65)) / 100f
                            val txtWeight = (1f - imgWeight).coerceAtLeast(0.35f)
                            key(seg.uid) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    @Composable
                                    fun WrappedImgBox(mod: Modifier) {
                                        Column(modifier = mod) {
                                            EditorInlineImageCard(
                                                assetId = seg.assetId,
                                                vault = vault,
                                                ocrBusy = ocrBusyId == seg.assetId,
                                                widthPercent = seg.widthPercent,
                                                wrapMode = seg.wrapMode,
                                                fillContainerWidth = true,
                                                canMoveUp = imgIdx > 0,
                                                canMoveDown = txtIdx < editSegments.lastIndex || nextWrappedText.field.text.isNotEmpty(),
                                                onPreview = { previewImageItem = item },
                                                onOcr = { runOcrForAssets(listOf(seg.assetId)) },
                                                onRectify = { openCropForAsset(seg.assetId) },
                                                onRemove = { removeImageSegmentAt(imgIdx) },
                                                onResizeChange = { w -> updateImageSegmentLayout(imgIdx, nextWidth = w) },
                                                onWrapChange = { wr -> updateImageSegmentLayout(imgIdx, nextWrap = wr) },
                                                onMoveUp = { moveImageSegment(imgIdx, -1) },
                                                onMoveDown = { moveImageSegment(imgIdx, 1) },
                                            )
                                        }
                                    }

                                    @Composable
                                    fun WrappedTxtBox(mod: Modifier) {
                                        BasicTextField(
                                            value = nextWrappedText.field,
                                            onValueChange = { nextVal -> updateSegmentText(txtIdx, nextVal) },
                                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                                color = colors.textPrimary,
                                                lineHeight = 24.sp,
                                            ),
                                            cursorBrush = SolidColor(colors.accent),
                                            decorationBox = { inner ->
                                                if (nextWrappedText.field.text.isEmpty()) {
                                                    Text("输入环绕文字…", style = MaterialTheme.typography.bodyLarge, color = colors.textMuted)
                                                }
                                                inner()
                                            },
                                            modifier = mod
                                                .heightIn(min = 120.dp)
                                                .onFocusChanged { fs ->
                                                    if (fs.isFocused) focusedSegUid = nextWrappedText.uid
                                                },
                                        )
                                    }

                                    if (seg.wrapMode == "left") {
                                        WrappedImgBox(Modifier.weight(imgWeight))
                                        WrappedTxtBox(Modifier.weight(txtWeight))
                                    } else {
                                        WrappedTxtBox(Modifier.weight(txtWeight))
                                        WrappedImgBox(Modifier.weight(imgWeight))
                                    }
                                }
                            }
                            segIdx += 2
                            continue
                        }

                        val curIdx = segIdx
                        key(seg.uid) {
                            when (seg) {
                                is EditableNoteSegment.Text -> {
                                    val isLastSeg = curIdx == editSegments.lastIndex
                                    val focusReq = remember { FocusRequester() }
                                    LaunchedEffect(pendingFocusUid) {
                                        if (pendingFocusUid == seg.uid) {
                                            pendingFocusUid = -1L
                                            runCatching { focusReq.requestFocus() }
                                        }
                                    }
                                    val minFieldHeight = when {
                                        !hasAnyMediaSeg -> 320.dp
                                        isLastSeg -> 180.dp
                                        else -> 26.dp
                                    }
                                    val bottomPad = if (isLastSeg) {
                                        if (linkedDiagrams.isEmpty()) 48.dp else 16.dp
                                    } else {
                                        0.dp
                                    }
                                    BasicTextField(
                                        value = seg.field,
                                        onValueChange = { nextVal -> updateSegmentText(curIdx, nextVal) },
                                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                                            color = colors.textPrimary,
                                            lineHeight = 24.sp,
                                        ),
                                        cursorBrush = SolidColor(colors.accent),
                                        decorationBox = { inner ->
                                            if (seg.field.text.isEmpty() && isLastSeg && allTextEmpty) {
                                                Text(
                                                    text = if (hasAnyMediaSeg) "输入内容…" else "开始记录…",
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = colors.textMuted,
                                                )
                                            }
                                            inner()
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = minFieldHeight)
                                            .padding(bottom = bottomPad)
                                            .focusRequester(focusReq)
                                            .onFocusChanged { fs ->
                                                if (fs.isFocused) {
                                                    focusedSegUid = seg.uid
                                                }
                                            },
                                    )
                                }
                                is EditableNoteSegment.Image -> {
                                    val item = embeds.firstOrNull { it.assetId.equals(seg.assetId, ignoreCase = true) }
                                        ?: TextEmbedItem(seg.assetId, "image/png", "image")
                                    val canUp = curIdx > 0 && ((editSegments.getOrNull(curIdx - 1) as? EditableNoteSegment.Text)?.field?.text?.isNotEmpty() == true || curIdx >= 2)
                                    val canDown = curIdx < editSegments.lastIndex && ((editSegments.getOrNull(curIdx + 1) as? EditableNoteSegment.Text)?.field?.text?.isNotEmpty() == true || curIdx + 2 < editSegments.size)
                                    EditorInlineImageCard(
                                        assetId = seg.assetId,
                                        vault = vault,
                                        ocrBusy = ocrBusyId == seg.assetId,
                                        widthPercent = seg.widthPercent,
                                        wrapMode = seg.wrapMode,
                                        canMoveUp = canUp,
                                        canMoveDown = canDown,
                                        onPreview = { previewImageItem = item },
                                        onOcr = { runOcrForAssets(listOf(seg.assetId)) },
                                        onRectify = { openCropForAsset(seg.assetId) },
                                        onRemove = { removeImageSegmentAt(curIdx) },
                                        onResizeChange = { w -> updateImageSegmentLayout(curIdx, nextWidth = w) },
                                        onWrapChange = { wr -> updateImageSegmentLayout(curIdx, nextWrap = wr) },
                                        onMoveUp = { moveImageSegment(curIdx, -1) },
                                        onMoveDown = { moveImageSegment(curIdx, 1) },
                                    )
                                }
                                is EditableNoteSegment.Voice -> {
                                    val vClip = voiceClips.firstOrNull { it.id == seg.voiceId }
                                        ?: VoiceClipData(id = seg.voiceId, title = "语音片段")
                                    VoiceClipCard(
                                        clip = vClip,
                                        voiceConfig = voiceConfig,
                                        vault = vault,
                                        compact = true,
                                        readOnly = false,
                                        autoStartRecord = (autoRecordClipId == seg.voiceId),
                                        onRemoveClip = { removeVoiceSegmentAt(curIdx) },
                                        onUpdateClip = { updatedClip, immediate ->
                                            notifyUserActivity()
                                            if (autoRecordClipId == seg.voiceId) autoRecordClipId = null
                                            if (immediate && !isEditorDisposed) {
                                                pushUndo()
                                            }
                                            val nextClips = latestVoiceClips.filterNot { it.id == seg.voiceId } + updatedClip.copy(id = seg.voiceId)
                                            voiceClips = nextClips
                                            bodyRevision++
                                            if (immediate) {
                                                commitSave(
                                                    newTitle = latestTitle,
                                                    newBody = latestBody,
                                                    newEmbeds = latestEmbeds,
                                                    newDiagrams = latestDiagrams,
                                                    newVoiceClips = nextClips,
                                                    newDocAttachments = latestDocAttachments,
                                                    base = latestMeta,
                                                )
                                            } else {
                                                hasDirtyChanges = true
                                                saveStatus = "未保存"
                                            }
                                        },
                                        onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                                    )
                                }
                                is EditableNoteSegment.Doc -> {
                                    val docItem = docAttachments.firstOrNull { it.id == seg.docId }
                                    if (docItem != null) {
                                        InlineDocAttachmentCard(
                                            doc = docItem,
                                            vault = vault,
                                            readOnly = false,
                                            autoOpenEditor = (autoOpenDocId == seg.docId),
                                            onAutoOpenConsumed = {
                                                if (autoOpenDocId == seg.docId) autoOpenDocId = null
                                            },
                                            onUpdateDoc = { updated ->
                                                notifyUserActivity()
                                                pushUndo()
                                                val nextDocs = docAttachments.filterNot { it.id == seg.docId } + updated.copy(id = seg.docId)
                                                docAttachments = nextDocs
                                                bodyRevision++
                                                commitSave(newDocAttachments = nextDocs)
                                            },
                                            onRemoveDoc = { removeDocSegmentAt(curIdx) },
                                            onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                                        )
                                    }
                                }
                            }
                        }
                        segIdx++
                    }
                } else {
                    val inlineReferencedIds = remember(serializedMarkdown) {
                        MD_INLINE_IMAGE_REGEX.findAll(serializedMarkdown).map { it.groupValues[2].lowercase() }.toSet()
                    }
                    val unreferencedEmbeds = remember(embeds, inlineReferencedIds) {
                        embeds.filterNot { it.assetId.lowercase() in inlineReferencedIds }
                    }

                    MarkdownPreviewView(
                        markdown = serializedMarkdown,
                        vault = vault,
                        onPreviewAsset = { assetId ->
                            val target = embeds.firstOrNull { it.assetId == assetId }
                                ?: TextEmbedItem(assetId, "image/png", "image")
                            previewImageItem = target
                        },
                        onToggleTodoLine = { lineIdx ->
                            val lines = serializedMarkdown.split('\n').toMutableList()
                            if (lineIdx in lines.indices) {
                                val line = lines[lineIdx]
                                val toggled = when {
                                    line.trimStart().startsWith("- [ ] ") -> line.replaceFirst("- [ ] ", "- [x] ")
                                    line.trimStart().startsWith("- [x] ", ignoreCase = true) ->
                                        line.replaceFirst(Regex("- \\[[xX]\\] "), "- [ ] ")
                                    else -> line
                                }
                                if (toggled != line) {
                                    lines[lineIdx] = toggled
                                    val nextText = lines.joinToString("\n")
                                    pushUndo(title, serializedMarkdown)
                                    replaceSegmentsFromMarkdown(nextText, embeds)
                                    commitSave(newBody = nextText)
                                }
                            }
                        },
                        voiceClips = voiceClips,
                        docAttachments = docAttachments,
                        onUpdateDoc = { updated ->
                            notifyUserActivity()
                            pushUndo()
                            val nextDocs = docAttachments.filterNot { it.id == updated.id } + updated
                            docAttachments = nextDocs
                            bodyRevision++
                            commitSave(newDocAttachments = nextDocs)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (unreferencedEmbeds.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = if (linkedDiagrams.isEmpty()) 32.dp else 8.dp),
                        ) {
                            for (item in unreferencedEmbeds) {
                                InlineAssetImageBlock(
                                    assetId = item.assetId,
                                    vault = vault,
                                    onClick = { previewImageItem = item },
                                )
                            }
                        }
                    } else if (linkedDiagrams.isEmpty()) {
                        Spacer(Modifier.height(32.dp))
                    }
                }

                if (linkedDiagrams.isNotEmpty()) {
                    LinkedDiagramsSection(
                        diagrams = linkedDiagrams,
                        vault = vault,
                        editable = editorMode == "edit",
                        onOpenDiagram = { targetNoteId ->
                            flushPendingIfDirty()
                            onOpenLinkedNote?.invoke(targetNoteId)
                        },
                        onRemoveDiagram = { removed ->
                            pushUndo(title, serializedMarkdown, embeds, linkedDiagrams)
                            val nextDiagrams = linkedDiagrams.filterNot {
                                (it.id.isNotEmpty() && it.id == removed.id) ||
                                    (it.id.isEmpty() && it.sourceNoteId == removed.sourceNoteId)
                            }
                            linkedDiagrams = nextDiagrams
                            commitSave(newDiagrams = nextDiagrams)
                        },
                        modifier = Modifier.padding(top = 4.dp, bottom = 36.dp),
                    )
                }
            }
        }
    }

    if (showOcrPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showOcrPickerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
        ) {
            SyncDialogWindowSecureFlag()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("识图", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                    if (embeds.isNotEmpty()) {
                        Button(
                            onClick = {
                                showOcrPickerSheet = false
                                runOcrForAssets(embeds.map { it.assetId })
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                            ),
                        ) {
                            Text(if (embeds.size == 1) "识图当前图片" else "全部识图 (${embeds.size})")
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            showOcrPickerSheet = false
                            requestCameraAndCapture(rectifyAfterCapture = true)
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("拍照矫正", color = colors.textPrimary)
                    }
                    OutlinedButton(
                        onClick = {
                            showOcrPickerSheet = false
                            ocrFilePicker.launch(arrayOf("image/*", "application/pdf"))
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("选择文件", color = colors.textPrimary)
                    }
                }
                if (embeds.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        for ((index, item) in embeds.withIndex()) {
                            EmbedPickerThumb(
                                index = index + 1,
                                assetId = item.assetId,
                                vault = vault,
                                onClick = {
                                    showOcrPickerSheet = false
                                    runOcrForAssets(listOf(item.assetId))
                                },
                                onRectify = {
                                    showOcrPickerSheet = false
                                    openCropForAsset(item.assetId)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    ocrSession?.let { activeSession ->
        OcrDualModeResultSheet(
            session = activeSession,
            ocrConfig = ocrConfig,
            voiceConfig = voiceConfig,
            primaryActionLabel = "插入正文",
            onDismiss = { ocrSession = null },
            onCopy = { copied ->
                clipboard.setText(AnnotatedString(copied))
                ocrSession = null
                scope.launch { snackbarHostState.showSnackbar("已复制") }
            },
            onSaveIndexOnly = { textToSave, assetIds ->
                ocrSession = null
                if (textToSave.isNotEmpty()) {
                    val nid = currentMetaNote.id
                    bgScope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                vault.updateNoteOcrText(nid, textToSave, append = true)
                                for (id in assetIds) {
                                    vault.recordNoteOcrAsset(nid, id)
                                }
                            }
                        }
                        runCatching { snackbarHostState.showSnackbar("已存入检索索引") }
                    }
                }
            },
            onRectifySingleImage = { srcPayload ->
                ocrSession = null
                cropRequest = PerspectiveCropRequest(
                    requestId = System.currentTimeMillis(),
                    rawBytes = srcPayload.bytes,
                    mime = srcPayload.mime,
                    assetId = srcPayload.assetId,
                    isCameraCapture = false,
                )
            },
            onPrimaryAction = { textToInsert, assetIds ->
                ocrSession = null
                if (textToInsert.isNotEmpty()) {
                    val nid = currentMetaNote.id
                    bgScope.launch(Dispatchers.IO) {
                        runCatching {
                            vault.updateNoteOcrText(nid, textToInsert, append = true)
                            for (id in assetIds) {
                                vault.recordNoteOcrAsset(nid, id)
                            }
                        }
                    }
                    val idx = activeTextIndex()
                    val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text
                    pushUndo(title, serializedMarkdown, embeds)
                    if (seg != null) {
                        val curText = seg.field.text
                        val appended = if (curText.isBlank()) textToInsert else "$curText\n\n$textToInsert"
                        val nextSegs = editSegments.toMutableList().also {
                            it[idx] = seg.copy(field = TextFieldValue(appended, TextRange(appended.length)))
                        }
                        editSegments = nextSegs
                        bodyRevision++
                        val nextBody = serializeNoteBodyBlocks(segmentsToBlocks(nextSegs))
                        commitSave(newBody = nextBody)
                    } else {
                        val nextBody = if (serializedMarkdown.isBlank()) textToInsert else "$serializedMarkdown\n\n$textToInsert"
                        replaceSegmentsFromMarkdown(nextBody, embeds)
                        commitSave(newBody = nextBody)
                    }
                    scope.launch { snackbarHostState.showSnackbar("已插入正文") }
                }
            },
        )
    }

    if (showTableDialog) {
        InteractiveTableEditorDialog(
            onDismiss = { showTableDialog = false },
            onConfirm = { tableMd ->
                showTableDialog = false
                insertBlockAtCursor(tableMd)
            },
        )
    }

    if (showVoicePickerSheet) {
        VoiceNotePickerSheet(
            vault = vault,
            onDismiss = { showVoicePickerSheet = false },
            onPickVoiceClip = { pickedClip ->
                showVoicePickerSheet = false
                insertVoiceClipAtCursor(pickedClip, autoStart = false)
            },
        )
    }

    if (showTranslateSheet) {
        val activeIdx = activeTextIndex()
        val activeSeg = editSegments.getOrNull(activeIdx) as? EditableNoteSegment.Text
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
            onDismiss = { showTranslateSheet = false },
            onPrimaryAction = { translated ->
                showTranslateSheet = false
                if (translated.isNotBlank()) {
                    insertBlockAtCursor(translated)
                }
            },
            onSecondaryAction = if (hasTextSelection && activeSeg != null) {
                { translated ->
                    showTranslateSheet = false
                    if (translated.isNotBlank()) {
                        val txt = activeSeg.field.text
                        val replaced = txt.substring(0, selMin) + translated + txt.substring(selMax)
                        updateSegmentText(
                            activeIdx,
                            TextFieldValue(replaced, TextRange(selMin, selMin + translated.length)),
                            discreteAction = true,
                        )
                    }
                }
            } else {
                null
            },
        )
    }

    previewImageItem?.let { item ->
        FullscreenImagePreviewDialog(
            item = item,
            vault = vault,
            onDismiss = { previewImageItem = null },
            onRectify = { rawBytes, rawMime ->
                previewImageItem = null
                cropRequest = PerspectiveCropRequest(
                    requestId = System.currentTimeMillis(),
                    rawBytes = rawBytes,
                    mime = rawMime,
                    assetId = item.assetId,
                    isCameraCapture = false,
                )
            },
            onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
        )
    }

    cropRequest?.let { req ->
        PerspectiveCropDialog(
            request = req,
            onDismiss = { cropRequest = null },
            onConfirm = { rectifiedBytes, toggleChecked ->
                cropRequest = null
                scope.launch {
                    if (req.isCameraCapture) {
                        if (toggleChecked) {
                            val saved = withContext(Dispatchers.IO) {
                                runCatching {
                                    val (aid, resolvedMime) = vault.saveAsset(rectifiedBytes, "image/jpeg")
                                    vault.recordNoteOcrAsset(currentMetaNote.id, aid)
                                    TextEmbedItem(assetId = aid, mime = resolvedMime, name = "image")
                                }
                            }
                            saved.onSuccess { newItem ->
                                insertImageSegmentAtCursor(newItem)
                                runOcrPayloads(
                                    busyTag = newItem.assetId,
                                    payloads = listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = newItem.mime, assetId = newItem.assetId)),
                                    indexToVaultOnSuccess = true,
                                )
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: "保存图片失败")
                            }
                        } else {
                            runOcrPayloads(
                                busyTag = "_camera_rectified_",
                                payloads = listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = "image/jpeg", assetId = null)),
                            )
                        }
                    } else if (req.assetId != null) {
                        if (toggleChecked) {
                            // Ensure any pending body edits are persisted before replacing the asset in Vault
                            flushPendingIfDirty()
                            val replaceRes = runCatching {
                                if (onReplaceNoteAsset != null) {
                                    onReplaceNoteAsset(req.assetId, rectifiedBytes, "image/jpeg")
                                } else {
                                    withContext(Dispatchers.IO) {
                                        vault.replaceNoteAsset(
                                            noteId = currentMetaNote.id,
                                            oldAssetId = req.assetId,
                                            newBytes = rectifiedBytes,
                                            mime = "image/jpeg",
                                            markOcrIndexed = true,
                                        )
                                    }
                                }
                            }
                            replaceRes.onSuccess { replaced ->
                                pushUndo(title, serializedMarkdown, embeds)
                                val nextMd = stripLegacyDiagramFooterMarkdown(
                                    replaced.note.content["markdown"]?.jsonPrimitive?.contentOrNull
                                        ?: serializedMarkdown.replace("asset://${req.assetId}", "asset://${replaced.newAssetId}")
                                )
                                val nextEmbeds = parseAllEmbeds(replaced.note.content, nextMd)
                                val nextDiagrams = parseLinkedDiagramEmbeds(replaced.note.content)
                                currentMetaNote = replaced.note
                                embeds = nextEmbeds
                                linkedDiagrams = nextDiagrams
                                replaceSegmentsFromMarkdown(nextMd, nextEmbeds)
                                hasDirtyChanges = false
                                saveStatus = "已保存"
                                runOcrPayloads(
                                    busyTag = replaced.newAssetId,
                                    payloads = listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = replaced.mime, assetId = replaced.newAssetId)),
                                    indexToVaultOnSuccess = true,
                                )
                            }.onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: "替换原图失败")
                            }
                        } else {
                            // Default OFF: OCR-only rectification without mutating note asset
                            runOcrPayloads(
                                busyTag = req.assetId,
                                payloads = listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = "image/jpeg", assetId = req.assetId)),
                            )
                        }
                    } else {
                        runOcrPayloads(
                            busyTag = "_external_rectified_",
                            payloads = listOf(OcrSourcePayload(bytes = rectifiedBytes, mime = "image/jpeg", assetId = null)),
                        )
                    }
                }
            },
        )
    }

    activePdfSession?.let { pdfSess ->
        PdfZoneOcrDialog(
            pdfSession = pdfSess,
            ocrConfig = ocrConfig,
            onDismiss = { activePdfSession = null },
            onCompleted = { multiRes, zonesCfg ->
                activePdfSession = null
                val defaultText = if (zonesCfg.activeZoneCount >= 2) multiRes.merged.text else multiRes.main.text.ifBlank { multiRes.merged.text }
                val defaultMd = if (zonesCfg.activeZoneCount >= 2) multiRes.merged.markdown else multiRes.main.markdown.ifBlank { multiRes.merged.markdown }
                val hasTable = zonesCfg.main != null && multiRes.main.markdown.lineSequence().any { isGfmTableSeparator(it) }
                ocrSession = OcrSheetSession(
                    sessionId = System.currentTimeMillis(),
                    payloads = emptyList(),
                    initialFormat = if (hasTable) "markdown" else "text",
                    initialTextResult = defaultText,
                    initialMarkdownResult = defaultMd,
                    multiZones = multiRes,
                    zonesConfig = zonesCfg,
                )
            },
        )
    }
}
