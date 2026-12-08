package com.yellowdking.runnote.ui.editors

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.data.ContinuousMobileWrapPlacement
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.MobileWrapBoundaryAction
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteBodyBlock
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.PdfPreviewSession
import com.yellowdking.runnote.data.ReplacedAssetResult
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VideoAttachmentData
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.convertVideoUriToGifBytes
import com.yellowdking.runnote.data.countVisibleBodyChars
import com.yellowdking.runnote.data.effectiveImageWrapLeftPct
import com.yellowdking.runnote.data.formatImageAltMeta
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.parseImageAltMetaFull
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.parseNoteBodyBlocks
import com.yellowdking.runnote.data.parseTextDocAttachments
import com.yellowdking.runnote.data.parseTextVideoAttachments
import com.yellowdking.runnote.data.parseTextVoiceClips
import com.yellowdking.runnote.data.serializeNoteBodyBlocks
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.LocalNotifyUserActivity
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

private const val MAX_TEXT_HISTORY = 50
private const val TEXT_UNDO_COALESCE_MS = 800L
internal val MD_INLINE_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")

private data class TextUndoEntry(
    val title: String,
    val body: String,
    val selection: TextRange,
    val embeds: List<TextEmbedItem>,
    val diagrams: List<LinkedDiagramEmbed>,
    val voiceClips: List<VoiceClipData> = emptyList(),
    val docAttachments: List<DocAttachmentData> = emptyList(),
    val focusedBlockIndex: Int = -1,
    val videoAttachments: List<VideoAttachmentData> = emptyList(),
)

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
    val focusManager = LocalFocusManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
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
    val initialVideoAttachments = remember(note.id) { parseTextVideoAttachments(note.content) }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var embeds by remember(note.id) { mutableStateOf(initialEmbeds) }
    var voiceClips by remember(note.id) { mutableStateOf(initialVoiceClips) }
    var docAttachments by remember(note.id) { mutableStateOf(initialDocAttachments) }
    var videoAttachments by remember(note.id) { mutableStateOf(initialVideoAttachments) }
    var editSegments by remember(note.id) {
        mutableStateOf(
            buildEditableSegments(
                markdown = initialBody,
                embeds = initialEmbeds,
                voiceClips = initialVoiceClips,
                docAttachments = initialDocAttachments,
                videoAttachments = initialVideoAttachments,
            )
        )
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
    var selectedImageKey by remember(note.id) { mutableStateOf<String?>(null) }
    val latestSelectedImageKey by rememberUpdatedState(selectedImageKey)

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
        nextVideoAttachments: List<VideoAttachmentData> = videoAttachments,
    ) {
        val rebuilt = buildEditableSegments(
            markdown = markdown,
            embeds = nextEmbeds,
            voiceClips = nextVoiceClips,
            docAttachments = nextDocAttachments,
            targetBlockIndex = targetBlockIndex,
            targetSelection = targetSelection,
            videoAttachments = nextVideoAttachments,
        )
        editSegments = rebuilt
        if (selectedImageKey?.startsWith("seg:") == true) {
            selectedImageKey = null
        }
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
    var autoOpenDocId by remember { mutableStateOf<String?>(null) }
    var showVoicePickerSheet by remember { mutableStateOf(false) }
    var showTranslateSheet by remember { mutableStateOf(false) }
    var showWikiLinkPicker by remember { mutableStateOf(false) }
    var wikiTriggerTarget by remember { mutableStateOf<Pair<Int, IntRange>?>(null) }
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
            top.docAttachments == entry.docAttachments &&
            top.videoAttachments == entry.videoAttachments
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
            pending.docAttachments != docAttachments ||
            pending.videoAttachments != videoAttachments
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
        prevVideoAttachments: List<VideoAttachmentData> = videoAttachments,
    ) {
        flushPendingUndoCheckpoint()
        pushUndoEntry(
            TextUndoEntry(
                title = prevTitle,
                body = prevBody,
                selection = prevSelection,
                embeds = prevEmbeds,
                diagrams = prevDiagrams,
                voiceClips = prevVoiceClips,
                docAttachments = prevDocAttachments,
                focusedBlockIndex = prevBlockIdx,
                videoAttachments = prevVideoAttachments,
            )
        )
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
            pendingUndoCheckpoint = TextUndoEntry(prevTitle, prevBody, prevSelection, embeds, linkedDiagrams, voiceClips, docAttachments, prevBlockIdx, videoAttachments)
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
            pendingUndoCheckpoint = TextUndoEntry(prevTitle, prevBody, prevSelection, embeds, linkedDiagrams, voiceClips, docAttachments, prevBlockIdx, videoAttachments)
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
        newVideoAttachments: List<VideoAttachmentData> = videoAttachments,
        base: Note = currentMetaNote,
    ): Note = buildSerializedTextNote(
        newTitle = newTitle,
        newBody = newBody,
        newEmbeds = newEmbeds,
        newDiagrams = newDiagrams,
        newVoiceClips = newVoiceClips,
        newDocAttachments = newDocAttachments,
        newVideoAttachments = newVideoAttachments,
        base = base,
    )

    fun commitSave(
        newTitle: String = title,
        newBody: String = serializedMarkdown,
        newEmbeds: List<TextEmbedItem> = embeds,
        newDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
        newVoiceClips: List<VoiceClipData> = voiceClips,
        newDocAttachments: List<DocAttachmentData> = docAttachments,
        newVideoAttachments: List<VideoAttachmentData> = videoAttachments,
        base: Note = currentMetaNote,
    ) {
        val updated = buildUpdatedNote(
            newTitle = newTitle,
            newBody = newBody,
            newEmbeds = newEmbeds,
            newDiagrams = newDiagrams,
            newVoiceClips = newVoiceClips,
            newDocAttachments = newDocAttachments,
            newVideoAttachments = newVideoAttachments,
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
    val latestVideoAttachments by rememberUpdatedState(videoAttachments)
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
                newVideoAttachments = latestVideoAttachments,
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
            if (nextField.selection != currentSeg.field.selection && nextField.composition == currentSeg.field.composition) {
                selectedImageKey = null
            }
            if (nextField.selection != currentSeg.field.selection || nextField.composition != currentSeg.field.composition) {
                editSegments = editSegments.toMutableList().also {
                    it[segIndex] = currentSeg.copy(field = nextField)
                }
            }
            return
        }

        selectedImageKey = null
        val prevMd = serializedMarkdown
        val prevSel = currentSeg.field.selection
        val updatedList = editSegments.toMutableList()
        notifyUserActivity()

        val justTypedDoubleBracket = nextField.composition == null &&
            nextField.selection.collapsed &&
            nextField.text.length > currentSeg.field.text.length &&
            nextField.selection.start >= 2 &&
            nextField.text.substring(nextField.selection.start - 2, nextField.selection.start) == "[[" &&
            (nextField.selection.start < 3 || nextField.text[nextField.selection.start - 3] != '[')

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
                        b.wrapXPct,
                        b.wrapYDp,
                    )
                    is NoteBodyBlock.Voice -> EditableNoteSegment.Voice(allocateSegmentUid(), b.voiceId)
                    is NoteBodyBlock.Doc -> EditableNoteSegment.Doc(allocateSegmentUid(), b.docId)
                    is NoteBodyBlock.Video -> EditableNoteSegment.Video(allocateSegmentUid(), b.videoId)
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
        if (justTypedDoubleBracket && updatedList.getOrNull(segIndex) is EditableNoteSegment.Text) {
            wikiTriggerTarget = segIndex to (nextField.selection.start - 2 until nextField.selection.start)
            showWikiLinkPicker = true
        }
    }

    fun insertWikiLinkAtCursor(noteTitle: String, noteId: String = "", includeId: Boolean = false) {
        val token = NoteLinkGraphEngine.formatMarkdownWikiLink(
            noteTitle = noteTitle,
            noteId = noteId,
            includeId = includeId,
        )
        val trigger = wikiTriggerTarget
        wikiTriggerTarget = null
        if (trigger != null) {
            val (tIdx, range) = trigger
            val tSeg = editSegments.getOrNull(tIdx) as? EditableNoteSegment.Text
            if (tSeg != null && range.first >= 0 && range.last < tSeg.field.text.length &&
                tSeg.field.text.substring(range.first, range.last + 1) == "[["
            ) {
                val replaced = tSeg.field.text.substring(0, range.first) +
                    token +
                    tSeg.field.text.substring(range.last + 1)
                val nextCursor = (range.first + token.length).coerceIn(0, replaced.length)
                updateSegmentText(tIdx, TextFieldValue(replaced, TextRange(nextCursor)), discreteAction = true)
                return
            }
        }
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text
        if (seg != null) {
            val raw = seg.field.text
            val start = seg.field.selection.min.coerceIn(0, raw.length)
            val end = seg.field.selection.max.coerceIn(0, raw.length)
            val nextText = raw.substring(0, start) + token + raw.substring(end)
            val nextCursor = (start + token.length).coerceIn(0, nextText.length)
            updateSegmentText(idx, TextFieldValue(nextText, TextRange(nextCursor)), discreteAction = true)
            if (editorMode != "edit") {
                commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(editSegments)))
            }
        } else {
            val nextBody = if (serializedMarkdown.isBlank()) token else "$serializedMarkdown\n$token"
            pushUndo(title, serializedMarkdown, embeds)
            replaceSegmentsFromMarkdown(nextBody, embeds)
            commitSave(newBody = nextBody)
        }
    }

    fun navigateToWikiLinkTarget(rawTarget: String) {
        host.flushRegistry.finalizeActiveRecordings()
        flushPendingIfDirty()
        val hostResolver = host.onOpenOrCreateWikiLink
        if (hostResolver != null) {
            hostResolver(rawTarget)
            return
        }
        scope.launch {
            host.awaitPendingSave?.invoke()
            val resolved = withContext(Dispatchers.IO) {
                runCatching {
                    NoteLinkGraphEngine.resolveOrCreateWikiLink(
                        vault = vault,
                        rawTarget = rawTarget,
                        notebookId = currentMetaNote.notebookId,
                    )
                }
            }
            resolved.onSuccess { targetNote ->
                (onOpenLinkedNote ?: host.onOpenNoteById)?.invoke(targetNote.id)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "无法打开关联笔记")
            }
        }
    }

    fun applyLinePrefix(prefix: String) {
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text ?: return
        updateSegmentText(idx, computeLinePrefixedTextField(seg, prefix), discreteAction = true)
    }

    fun wrapSelection(left: String, right: String, placeholder: String) {
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text ?: return
        updateSegmentText(idx, computeWrappedSelectionTextField(seg, left, right, placeholder), discreteAction = true)
    }

    fun insertBlockAtCursor(snippet: String) {
        val idx = activeTextIndex()
        val seg = editSegments.getOrNull(idx) as? EditableNoteSegment.Text ?: return
        updateSegmentText(idx, computeInsertedBlockTextField(seg, snippet), discreteAction = true)
    }

    fun insertImageSegmentAtCursor(item: TextEmbedItem) {
        selectedImageKey = null
        val idx = activeTextIndex()
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), idx)
        val nextEmbeds = if (embeds.any { it.assetId.equals(item.assetId, ignoreCase = true) }) embeds else embeds + item
        embeds = nextEmbeds
        val (mutable, afterUid) = splitAndInsertMediaSegment(
            segments = editSegments,
            activeIdx = idx,
            mediaSegment = EditableNoteSegment.Image(allocateSegmentUid(), item.assetId, "图片"),
        )
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newEmbeds = nextEmbeds)
    }

    fun updateImageSegmentLayoutByUid(segUid: Long, nextWidth: Int? = null, nextWrap: String? = null) {
        val segIndex = editSegments.indexOfFirst { it.uid == segUid }
        if (segIndex < 0) return
        val updated = applyImageLayoutUpdate(editSegments, segIndex, nextWidth, nextWrap) ?: return
        editSegments = updated
        bodyRevision++
        hasDirtyChanges = true
        saveStatus = "未保存"
    }

    fun updateImageSegmentContinuousPlacementByUid(segUid: Long, placement: ContinuousMobileWrapPlacement) {
        val segIndex = editSegments.indexOfFirst { it.uid == segUid }
        if (segIndex < 0) return
        val updated = applyContinuousMobileWrapPlacementToSegments(editSegments, segIndex, placement) ?: return
        editSegments = updated
        bodyRevision++
        hasDirtyChanges = true
        saveStatus = "未保存"
    }

    fun moveImageSegmentByUid(segUid: Long, direction: Int) {
        val segIndex = editSegments.indexOfFirst { it.uid == segUid }
        if (segIndex < 0 || editSegments.getOrNull(segIndex) !is EditableNoteSegment.Image) return
        notifyUserActivity()
        val updated = moveImageSegmentInList(editSegments, segIndex, direction) ?: return
        editSegments = updated
        bodyRevision++
        hasDirtyChanges = true
        saveStatus = "未保存"
    }

    fun removeImageSegmentByUid(segUid: Long) {
        if (selectedImageKey == "seg:$segUid") {
            selectedImageKey = null
        }
        val segIndex = editSegments.indexOfFirst { it.uid == segUid }
        val imgSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Image ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())
        val (mutable, nextFocus) = removeMediaSegmentAndMergeNeighbors(editSegments, segIndex, focusedSegUid)
        focusedSegUid = nextFocus
        val stillReferenced = mutable.any {
            it is EditableNoteSegment.Image && it.assetId.equals(imgSeg.assetId, ignoreCase = true)
        }
        val nextEmbeds = if (stillReferenced) embeds else embeds.filterNot { it.assetId.equals(imgSeg.assetId, ignoreCase = true) }
        embeds = nextEmbeds
        editSegments = mutable
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newEmbeds = nextEmbeds)
    }

    fun insertVoiceClipAtCursor(clip: VoiceClipData, autoStart: Boolean = false) {
        val idx = activeTextIndex()
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), idx)
        val nextVoice = voiceClips.filterNot { it.id == clip.id } + clip
        voiceClips = nextVoice
        if (autoStart) autoRecordClipId = clip.id
        val (mutable, afterUid) = splitAndInsertMediaSegment(
            segments = editSegments,
            activeIdx = idx,
            mediaSegment = EditableNoteSegment.Voice(allocateSegmentUid(), clip.id),
        )
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newVoiceClips = nextVoice)
    }

    fun removeVoiceSegmentAt(segIndex: Int) {
        val vSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Voice ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())
        val (mutable, nextFocus) = removeMediaSegmentAndMergeNeighbors(editSegments, segIndex, focusedSegUid)
        focusedSegUid = nextFocus
        val stillUsed = mutable.any { it is EditableNoteSegment.Voice && it.voiceId == vSeg.voiceId }
        val nextVoice = if (stillUsed) voiceClips else voiceClips.filterNot { it.id == vSeg.voiceId }
        voiceClips = nextVoice
        editSegments = mutable
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newVoiceClips = nextVoice)
    }

    fun insertDocAttachmentAtCursor(doc: DocAttachmentData, openEditorNow: Boolean = false) {
        val idx = activeTextIndex()
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), idx, docAttachments)
        val nextDocs = docAttachments.filterNot { it.id == doc.id } + doc
        docAttachments = nextDocs
        if (openEditorNow) autoOpenDocId = doc.id
        val (mutable, afterUid) = splitAndInsertMediaSegment(
            segments = editSegments,
            activeIdx = idx,
            mediaSegment = EditableNoteSegment.Doc(allocateSegmentUid(), doc.id),
        )
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newDocAttachments = nextDocs)
    }

    fun removeDocSegmentAt(segIndex: Int) {
        val dSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Doc ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex(), docAttachments, videoAttachments)
        val (mutable, nextFocus) = removeMediaSegmentAndMergeNeighbors(editSegments, segIndex, focusedSegUid)
        focusedSegUid = nextFocus
        val stillUsed = mutable.any { it is EditableNoteSegment.Doc && it.docId == dSeg.docId }
        val nextDocs = if (stillUsed) docAttachments else docAttachments.filterNot { it.id == dSeg.docId }
        docAttachments = nextDocs
        editSegments = mutable
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newDocAttachments = nextDocs)
    }

    fun insertVideoAttachmentAtCursor(video: VideoAttachmentData) {
        val idx = activeTextIndex()
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), idx, docAttachments, videoAttachments)
        val nextVideos = videoAttachments.filterNot { it.id == video.id } + video
        videoAttachments = nextVideos
        val (mutable, afterUid) = splitAndInsertMediaSegment(
            segments = editSegments,
            activeIdx = idx,
            mediaSegment = EditableNoteSegment.Video(allocateSegmentUid(), video.id),
        )
        editSegments = mutable
        focusedSegUid = afterUid
        pendingFocusUid = afterUid
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newVideoAttachments = nextVideos)
    }

    fun removeVideoSegmentAt(segIndex: Int) {
        val vSeg = editSegments.getOrNull(segIndex) as? EditableNoteSegment.Video ?: return
        pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex(), docAttachments, videoAttachments)
        val (mutable, nextFocus) = removeMediaSegmentAndMergeNeighbors(editSegments, segIndex, focusedSegUid)
        focusedSegUid = nextFocus
        val stillUsed = mutable.any { it is EditableNoteSegment.Video && it.videoId == vSeg.videoId }
        val nextVideos = if (stillUsed) videoAttachments else videoAttachments.filterNot { it.id == vSeg.videoId }
        videoAttachments = nextVideos
        editSegments = mutable
        bodyRevision++
        commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(mutable)), newVideoAttachments = nextVideos)
    }

    val inlineDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { importDocAttachmentFromUri(context, uri, vault) }
            }
            loaded.onSuccess { newDoc ->
                insertDocAttachmentAtCursor(newDoc, openEditorNow = false)
            }.onFailure { err ->
                DiagLogger.recordError("DOC-IMPORT-FAIL", "导入文档失败", err)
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
                runCatching { importInlineAudioFromUri(context, uri, vault) }
            }
            loaded.onSuccess { newClip ->
                insertVoiceClipAtCursor(newClip, autoStart = false)
            }.onFailure { err ->
                DiagLogger.recordError("VOICE-IMPORT-FAIL", "导入音频失败", err)
                snackbarHostState.showSnackbar(err.message ?: "导入音频失败")
            }
        }
    }

    val inlineVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { importVideoAttachmentFromUri(context, uri, vault) }
            }
            loaded.onSuccess { newVideo ->
                insertVideoAttachmentAtCursor(newVideo)
            }.onFailure { err ->
                DiagLogger.recordError("VIDEO-IMPORT-FAIL", "导入视频失败", err)
                snackbarHostState.showSnackbar(err.message ?: "导入视频失败")
            }
        }
    }

    fun runOcrPayloads(
        busyTag: String,
        payloads: List<OcrSourcePayload>,
        indexToVaultOnSuccess: Boolean = false,
        forceFormat: String? = null,
    ) {
        if (payloads.isEmpty() || ocrBusyId != null) return
        ocrBusyId = busyTag
        scope.launch {
            val (session, errMsg) = recognizeBatchPayloads(
                payloads = payloads,
                ocrConfig = ocrConfig,
                noteId = currentMetaNote.id,
                vault = vault,
                indexToVaultOnSuccess = indexToVaultOnSuccess,
                forceFormat = forceFormat,
            )
            ocrBusyId = null
            if (session != null) {
                ocrSession = session
            } else {
                snackbarHostState.showSnackbar(errMsg)
            }
        }
    }

    fun runOcrForAssets(assetIds: List<String>, forceFormat: String? = null) {
        if (assetIds.isEmpty() || ocrBusyId != null) return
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
                runOcrPayloads(busyTag = assetIds.first(), payloads = payloads, forceFormat = forceFormat)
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
                if (!item.mime.equals("image/gif", ignoreCase = true) && ocrConfig.autoIndex) {
                    bgScope.launch(Dispatchers.IO) {
                        runCatching {
                            val res = OcrClient.enqueueAutoIndex(
                                imageBytes = bytes,
                                mime = item.mime,
                                config = ocrConfig,
                                context = context,
                            )
                            if (res.ok && res.text.isNotBlank()) {
                                vault.updateNoteOcrText(note.id, res.text.trim(), append = true)
                                vault.recordNoteOcrAsset(note.id, item.assetId)
                            }
                        }
                    }
                }
            }.onFailure { err ->
                DiagLogger.recordError("NOTE-IMG-SAVE", "保存图片资源失败", err)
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
            if (isVideoDocumentUri(rawMime, uri)) {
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
            val loaded = withContext(Dispatchers.IO) { runCatching { vault.getAssetBytes(assetId) } }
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
                runCatching { PdfPreviewSession.openUri(context, uri) }
                    .onSuccess { session -> activePdfSession = session }
                    .onFailure { err -> snackbarHostState.showSnackbar(err.message ?: "无法打开 PDF") }
                return@launch
            }

            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取文件")
                    val bytes = stream.use { readStreamBounded(it, OcrClient.MAX_RAW_UPLOAD_BYTES) } ?: error("文件体积过大")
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
        }.onFailure { err ->
            DiagLogger.recordError("UI-CAMERA-LAUNCH", "无法启动相机", err)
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
                onUpdateNoteMeta = { updatedMeta -> commitSave(base = updatedMeta) },
                onDeleteNote = onDeleteNote,
                onFlushPending = {
                    host.flushRegistry.finalizeActiveRecordings()
                    flushPendingIfDirty()
                },
            )
        },
        bottomBar = {
            TextEditorBottomBar(
                isEditMode = editorMode == "edit",
                canUndo = undoStack.isNotEmpty() || pendingUndoCheckpoint != null,
                canRedo = redoStack.isNotEmpty(),
                ocrBusy = ocrBusyId != null,
                visibleCharCount = visibleCharCount,
                onUndo = {
                    selectedImageKey = null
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
                                videoAttachments = videoAttachments,
                            )
                        )
                        val prev = undoStack.removeAt(undoStack.lastIndex)
                        title = prev.title
                        embeds = prev.embeds
                        linkedDiagrams = prev.diagrams
                        voiceClips = prev.voiceClips
                        docAttachments = prev.docAttachments
                        videoAttachments = prev.videoAttachments
                        replaceSegmentsFromMarkdown(prev.body, prev.embeds, prev.voiceClips, prev.docAttachments, prev.focusedBlockIndex, prev.selection, prev.videoAttachments)
                        hasDirtyChanges = true
                        saveStatus = "未保存"
                    }
                },
                onRedo = {
                    selectedImageKey = null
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
                                videoAttachments = videoAttachments,
                            )
                        )
                        val next = redoStack.removeAt(redoStack.lastIndex)
                        title = next.title
                        embeds = next.embeds
                        linkedDiagrams = next.diagrams
                        voiceClips = next.voiceClips
                        docAttachments = next.docAttachments
                        videoAttachments = next.videoAttachments
                        replaceSegmentsFromMarkdown(next.body, next.embeds, next.voiceClips, next.docAttachments, next.focusedBlockIndex, next.selection, next.videoAttachments)
                        hasDirtyChanges = true
                        saveStatus = "未保存"
                    }
                },
                onApplyLinePrefix = { applyLinePrefix(it) },
                onWrapSelection = { l, r, p -> wrapSelection(l, r, p) },
                onInsertHorizontalRule = { insertBlockAtCursor("---") },
                onOpenTableDialog = { showTableDialog = true },
                onOpenTranslateSheet = { showTranslateSheet = true },
                onCameraCapture = { requestCameraAndCapture() },
                onPickAlbumMedia = { imagePicker.launch(arrayOf("image/*", "video/*")) },
                onImportDocFile = { inlineDocPicker.launch(DOC_PICKER_MIME_TYPES) },
                onCreateBlankDoc = { kKey ->
                    scope.launch {
                        val created = withContext(Dispatchers.IO) {
                            runCatching { createBlankDocAttachment(kKey, vault) }
                        }
                        created.onSuccess { d ->
                            insertDocAttachmentAtCursor(d, openEditorNow = true)
                        }.onFailure { err ->
                            DiagLogger.recordError("DOC-CREATE-FAIL", "新建文档失败", err)
                            snackbarHostState.showSnackbar(err.message ?: "创建失败")
                        }
                    }
                },
                onStartInlineVoiceRecord = {
                    val clipId = "vc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
                    insertVoiceClipAtCursor(VoiceClipData(id = clipId, title = "语音片段"), autoStart = true)
                },
                onOpenVoicePickerSheet = { showVoicePickerSheet = true },
                onImportInlineAudio = { inlineAudioPicker.launch("audio/*") },
                onImportInlineVideo = { inlineVideoPicker.launch("video/*") },
                onOpenOcrSheet = { showOcrPickerSheet = true },
                onOpenWikiLinkPicker = {
                    wikiTriggerTarget = null
                    showWikiLinkPicker = true
                },
                onSaveClick = { commitSave() },
            )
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
                            selectedImageKey = null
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
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { if (it.isFocused) selectedImageKey = null },
                )
                PillToggleGroup(
                    options = listOf("edit" to "编辑", "preview" to "预览"),
                    selectedKey = editorMode,
                    onSelect = { nextMode ->
                        if (nextMode != editorMode) {
                            selectedImageKey = null
                            focusManager.clearFocus()
                            if (editorMode == "edit") {
                                autoRecordClipId = null
                                host.flushRegistry.finalizeActiveRecordings()
                                flushPendingIfDirty()
                            }
                            editorMode = nextMode
                        }
                    },
                    modifier = Modifier.width(128.dp),
                )
            }

            HorizontalDivider(color = colors.borderSubtle)

            val editorScrollState = rememberScrollState()
            val scrollBridge = remember(note.id, editorScrollState) { NoteEditorScrollBridge(editorScrollState) }
            var bodyContainerBounds by remember(note.id) { mutableStateOf(NoteBodyContainerBounds()) }
            CompositionLocalProvider(
                LocalNoteBodyContainerBounds provides bodyContainerBounds,
                LocalNoteEditorScrollBridge provides scrollBridge,
            ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clearImageSelectionOnBlankTap(
                        enabled = { latestSelectedImageKey != null },
                        onClearSelection = { selectedImageKey = null },
                    )
                    .onGloballyPositioned { viewportCoords ->
                        val topY = viewportCoords.positionInRoot().y
                        scrollBridge.viewportTopInRootPx = topY
                        scrollBridge.viewportBottomInRootPx = topY + viewportCoords.size.height.toFloat()
                    }
                    .verticalScroll(editorScrollState)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .onGloballyPositioned { coords ->
                        bodyContainerBounds = NoteBodyContainerBounds(
                            leftInRootPx = coords.positionInRoot().x,
                            widthPx = coords.size.width.toFloat(),
                        )
                    },
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (editorMode == "edit") {
                    val hasAnyMediaSeg = editSegments.any { it !is EditableNoteSegment.Text }
                    val allTextEmpty = editSegments.all { it !is EditableNoteSegment.Text || it.field.text.isEmpty() }

                    var segIdx = 0
                    while (segIdx < editSegments.size) {
                        val seg = editSegments[segIdx]
                        val curIdx = segIdx

                        if (seg is EditableNoteSegment.Text || seg is EditableNoteSegment.Image) {
                            var runEnd = curIdx
                            var hasImageInRun = seg is EditableNoteSegment.Image
                            while (
                                runEnd + 1 < editSegments.size &&
                                (editSegments[runEnd + 1] is EditableNoteSegment.Text || editSegments[runEnd + 1] is EditableNoteSegment.Image)
                            ) {
                                runEnd++
                                if (editSegments[runEnd] is EditableNoteSegment.Image) {
                                    hasImageInRun = true
                                }
                            }

                            if (hasImageInRun) {
                                val runStart = curIdx
                                val sliceSegs = editSegments.subList(runStart, runEnd + 1).toList()
                                val isTailRun = runEnd == editSegments.lastIndex
                                val barrierUid = if (runStart == 0) 0L else editSegments[runStart - 1].uid
                                val minStageTextHeightDp = if (isTailRun) 220f else 56f
                                val bottomPad = if (isTailRun) {
                                    if (linkedDiagrams.isEmpty()) 48.dp else 16.dp
                                } else {
                                    0.dp
                                }

                                key("unified_stage_after_$barrierUid") {
                                    UnifiedNoteTextAndImagesStage(
                                        sliceSegments = sliceSegs,
                                        focusedSegUid = focusedSegUid,
                                        pendingFocusUid = pendingFocusUid,
                                        onPendingFocusConsumed = { pendingFocusUid = -1L },
                                        selectedImageKey = selectedImageKey,
                                        onSelectImageKey = { nextKey ->
                                            notifyUserActivity()
                                            focusManager.clearFocus()
                                            selectedImageKey = nextKey
                                        },
                                        embeds = embeds,
                                        vault = vault,
                                        ocrBusyId = ocrBusyId,
                                        minTextHeightDp = minStageTextHeightDp,
                                        placeholderText = if (runStart == 0 && allTextEmpty) "输入内容…" else "",
                                        onPreviewImage = { item -> previewImageItem = item },
                                        onOcrImage = { aid -> runOcrForAssets(listOf(aid)) },
                                        onRecognizeTableImage = { aid -> runOcrForAssets(listOf(aid), forceFormat = "table") },
                                        onRectifyImage = { aid -> openCropForAsset(aid) },
                                        onRemoveImageUid = { imgUid ->
                                            val imgSelectionKey = "seg:$imgUid"
                                            if (selectedImageKey == imgSelectionKey) {
                                                selectedImageKey = null
                                            }
                                            removeImageSegmentByUid(imgUid)
                                        },
                                        onPushUndoBeforeMutation = {
                                            notifyUserActivity()
                                            pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())
                                        },
                                        onUpdateSliceFromTyping = { nextSliceSegs, nextFocusUid, isComposing, wikiTargetByUid ->
                                            val prevMd = serializedMarkdown
                                            val prevSel = activeSelection()
                                            val prevActiveIdx = activeTextIndex()

                                            val expandedSlice = if (!isComposing && nextSliceSegs.any {
                                                    it is EditableNoteSegment.Text && MD_INLINE_IMAGE_REGEX.containsMatchIn(it.field.text)
                                                }
                                            ) {
                                                val outExpanded = ArrayList<EditableNoteSegment>(nextSliceSegs.size + 4)
                                                var nextEmbeds = embeds
                                                for (s in nextSliceSegs) {
                                                    if (s is EditableNoteSegment.Text && MD_INLINE_IMAGE_REGEX.containsMatchIn(s.field.text)) {
                                                        val parsedBlocks = parseNoteBodyBlocks(s.field.text)
                                                        for (b in parsedBlocks) {
                                                            when (b) {
                                                                is NoteBodyBlock.Text -> outExpanded.add(
                                                                    EditableNoteSegment.Text(allocateSegmentUid(), TextFieldValue(b.text, TextRange(b.text.length)))
                                                                )
                                                                is NoteBodyBlock.Image -> {
                                                                    if (nextEmbeds.none { it.assetId.equals(b.assetId, ignoreCase = true) }) {
                                                                        nextEmbeds = nextEmbeds + TextEmbedItem(b.assetId, "image/png", "image")
                                                                    }
                                                                    outExpanded.add(
                                                                        EditableNoteSegment.Image(
                                                                            allocateSegmentUid(),
                                                                            b.assetId,
                                                                            b.alt,
                                                                            b.widthPercent,
                                                                            b.wrapMode,
                                                                            b.wrapXPct,
                                                                            b.wrapYDp,
                                                                        )
                                                                    )
                                                                }
                                                                is NoteBodyBlock.Voice -> outExpanded.add(EditableNoteSegment.Voice(allocateSegmentUid(), b.voiceId))
                                                                is NoteBodyBlock.Doc -> outExpanded.add(EditableNoteSegment.Doc(allocateSegmentUid(), b.docId))
                                                                is NoteBodyBlock.Video -> outExpanded.add(EditableNoteSegment.Video(allocateSegmentUid(), b.videoId))
                                                            }
                                                        }
                                                    } else {
                                                        outExpanded.add(s)
                                                    }
                                                }
                                                embeds = nextEmbeds
                                                ensureSegmentTextSlotsAroundMedia(outExpanded)
                                            } else {
                                                nextSliceSegs
                                            }

                                            val updatedAll = ArrayList<EditableNoteSegment>(
                                                editSegments.size - (runEnd - runStart + 1) + expandedSlice.size
                                            )
                                            for (i in 0 until runStart) updatedAll.add(editSegments[i])
                                            updatedAll.addAll(expandedSlice)
                                            for (i in (runEnd + 1) until editSegments.size) updatedAll.add(editSegments[i])

                                            val resolvedFocusUid = if (updatedAll.any { it.uid == nextFocusUid }) {
                                                nextFocusUid
                                            } else {
                                                expandedSlice.lastOrNull { it is EditableNoteSegment.Text }?.uid ?: focusedSegUid
                                            }
                                            focusedSegUid = resolvedFocusUid
                                            val nextMd = serializeNoteBodyBlocks(segmentsToBlocks(updatedAll))
                                            if (nextMd == prevMd) {
                                                if (!isComposing) {
                                                    selectedImageKey = null
                                                }
                                                editSegments = updatedAll
                                            } else {
                                                selectedImageKey = null
                                                notifyUserActivity()
                                                recordTypingUndo(
                                                    prevTitle = title,
                                                    prevBody = prevMd,
                                                    prevSelection = prevSel,
                                                    prevBlockIdx = prevActiveIdx,
                                                    nextText = nextMd,
                                                    isComposing = isComposing,
                                                )
                                                editSegments = updatedAll
                                                bodyRevision++
                                                hasDirtyChanges = true
                                                saveStatus = "未保存"
                                                if (wikiTargetByUid != null) {
                                                    val targetIdx = updatedAll.indexOfFirst { it.uid == wikiTargetByUid.first }
                                                    if (targetIdx >= 0 && updatedAll[targetIdx] is EditableNoteSegment.Text) {
                                                        wikiTriggerTarget = targetIdx to wikiTargetByUid.second
                                                        showWikiLinkPicker = true
                                                    }
                                                }
                                            }
                                        },
                                        onCommitSliceImageLayout = { nextSliceSegs, nextFocusUid ->
                                            notifyUserActivity()
                                            val updatedAll = ArrayList<EditableNoteSegment>(
                                                editSegments.size - (runEnd - runStart + 1) + nextSliceSegs.size
                                            )
                                            for (i in 0 until runStart) updatedAll.add(editSegments[i])
                                            updatedAll.addAll(nextSliceSegs)
                                            for (i in (runEnd + 1) until editSegments.size) updatedAll.add(editSegments[i])
                                            if (updatedAll != editSegments) {
                                                editSegments = updatedAll
                                                if (updatedAll.any { it.uid == nextFocusUid }) {
                                                    focusedSegUid = nextFocusUid
                                                }
                                                bodyRevision++
                                                hasDirtyChanges = true
                                                saveStatus = "未保存"
                                            }
                                        },
                                        onTextFocused = { targetTextUid ->
                                            if (targetTextUid > 0L) {
                                                focusedSegUid = targetTextUid
                                            }
                                            selectedImageKey = null
                                        },
                                        modifier = Modifier.padding(bottom = bottomPad),
                                    )
                                }
                                segIdx = runEnd + 1
                                continue
                            }
                        }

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
                                                    selectedImageKey = null
                                                }
                                            },
                                    )
                                }
                                is EditableNoteSegment.Image -> Unit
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
                                is EditableNoteSegment.Video -> {
                                    val videoItem = videoAttachments.firstOrNull { it.id == seg.videoId }
                                    if (videoItem != null) {
                                        InlineVideoAttachmentCard(
                                            video = videoItem,
                                            vault = vault,
                                            voiceConfig = voiceConfig,
                                            readOnly = false,
                                            onUpdateVideo = { updated ->
                                                notifyUserActivity()
                                                pushUndo()
                                                val nextVideos = videoAttachments.filterNot { it.id == seg.videoId } + updated.copy(id = seg.videoId)
                                                videoAttachments = nextVideos
                                                bodyRevision++
                                                commitSave(newVideoAttachments = nextVideos)
                                            },
                                            onRemoveVideo = { removeVideoSegmentAt(curIdx) },
                                            onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                                        )
                                    }
                                }
                            }
                        }
                        segIdx += 1
                    }
                } else {
                    TextLockedPreviewSection(
                        serializedMarkdown = serializedMarkdown,
                        embeds = embeds,
                        hasLinkedDiagrams = linkedDiagrams.isNotEmpty(),
                        vault = vault,
                        voiceClips = voiceClips,
                        docAttachments = docAttachments,
                        videoAttachments = videoAttachments,
                        voiceConfig = voiceConfig,
                        ocrBusyAssetId = ocrBusyId,
                        selectedImageKey = selectedImageKey,
                        onSelectImageKey = { nextKey ->
                            if (nextKey != null) {
                                notifyUserActivity()
                                focusManager.clearFocus()
                            }
                            selectedImageKey = nextKey
                        },
                        onPreviewAssetItem = { previewImageItem = it },
                        onToggleTodoLine = { lineIdx ->
                            selectedImageKey = null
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
                        onUpdateDoc = { updated ->
                            notifyUserActivity()
                            pushUndo()
                            val nextDocs = docAttachments.filterNot { it.id == updated.id } + updated
                            docAttachments = nextDocs
                            bodyRevision++
                            commitSave(newDocAttachments = nextDocs)
                        },
                        onUpdateVideo = { updated ->
                            notifyUserActivity()
                            pushUndo()
                            val nextVideos = videoAttachments.filterNot { it.id == updated.id } + updated
                            videoAttachments = nextVideos
                            bodyRevision++
                            commitSave(newVideoAttachments = nextVideos)
                        },
                        onOpenWikiLink = { rawTarget -> navigateToWikiLinkTarget(rawTarget) },
                        onDragImageStart = {
                            notifyUserActivity()
                            pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())
                        },
                        onResizeImageStart = {
                            notifyUserActivity()
                            pushUndo(title, serializedMarkdown, embeds, linkedDiagrams, voiceClips, activeSelection(), activeTextIndex())
                        },
                        onResizeImageAtLine = { lineIdx, matchRange, baseAlt, assetId, wrapMode, nextPct ->
                            notifyUserActivity()
                            val lines = serializedMarkdown.split('\n').toMutableList()
                            if (lineIdx in lines.indices) {
                                val line = lines[lineIdx]
                                if (matchRange.first >= 0 && matchRange.last < line.length) {
                                    val existingToken = line.substring(matchRange.first, matchRange.last + 1)
                                    val existingAltRaw = MD_INLINE_IMAGE_REGEX.matchEntire(existingToken)?.groupValues?.get(1) ?: baseAlt
                                    val existingMeta = parseImageAltMetaFull(existingAltRaw)
                                    val anchoredX = if (
                                        (wrapMode == "left" || wrapMode == "right") &&
                                        existingMeta.wrapXPct != null
                                    ) {
                                        val prevCenter = effectiveImageWrapLeftPct(
                                            existingMeta.widthPercent,
                                            wrapMode,
                                            existingMeta.wrapXPct,
                                        ) + existingMeta.widthPercent * 0.5f
                                        (prevCenter - nextPct * 0.5f).coerceIn(0f, (100f - nextPct).coerceAtLeast(0f))
                                    } else {
                                        existingMeta.wrapXPct
                                    }
                                    val formattedAlt = formatImageAltMeta(
                                        baseAlt = baseAlt,
                                        widthPercent = nextPct,
                                        wrapMode = wrapMode,
                                        wrapXPct = anchoredX,
                                        wrapYDp = existingMeta.wrapYDp,
                                    )
                                    val replacement = "![$formattedAlt](asset://$assetId)"
                                    lines[lineIdx] = line.substring(0, matchRange.first) +
                                        replacement +
                                        line.substring(matchRange.last + 1)
                                    val nextText = lines.joinToString("\n")
                                    replaceSegmentsFromMarkdown(nextText, embeds)
                                    commitSave(newBody = nextText)
                                }
                            }
                        },
                        onResizeUnreferencedAsset = { assetId, nextPct ->
                            notifyUserActivity()
                            val formattedAlt = formatImageAltMeta("图片", nextPct, "none")
                            val token = "![$formattedAlt](asset://${assetId.trim().lowercase()})"
                            val nextText = if (serializedMarkdown.isBlank()) token else "${serializedMarkdown.trimEnd()}\n$token"
                            replaceSegmentsFromMarkdown(nextText, embeds)
                            commitSave(newBody = nextText)
                        },
                        onWrapImageAtLine = { lineIdx, _, _, assetId, _, nextWrap ->
                            notifyUserActivity()
                            val nextText = updateMarkdownImageWrapAtLine(serializedMarkdown, lineIdx, assetId, nextWrap)
                            if (nextText != null) {
                                replaceSegmentsFromMarkdown(nextText, embeds)
                                hasDirtyChanges = true
                                saveStatus = "未保存"
                            }
                        },
                        onContinuousPlacementImageAtLine = { lineIdx, assetId, placement ->
                            notifyUserActivity()
                            var workingMd = serializedMarkdown
                            var targetLine = lineIdx
                            when (placement.boundaryAction) {
                                MobileWrapBoundaryAction.MOVE_UP_SEGMENT,
                                MobileWrapBoundaryAction.ENTER_FROM_ABOVE_TEXT,
                                -> {
                                    val moved = moveMarkdownImageLineTrackingSelectionKey(workingMd, targetLine, assetId, -1)
                                    if (moved != null) {
                                        workingMd = moved.first
                                        if (selectedImageKey?.startsWith("prev:${assetId.trim().lowercase()}#") == true) {
                                            selectedImageKey = moved.second
                                        }
                                        val newLines = workingMd.split('\n')
                                        val found = newLines.indexOfFirst { it.contains("asset://$assetId", ignoreCase = true) }
                                        if (found >= 0) targetLine = found
                                    }
                                }
                                MobileWrapBoundaryAction.EXIT_TO_STANDALONE_BOTTOM -> {
                                    val curLines = workingMd.split('\n')
                                    val wrappedRange = collectConsecutiveWrappedPreviewParagraphLines(curLines, targetLine)?.first
                                    if (wrappedRange != null) {
                                        val mutLines = curLines.toMutableList()
                                        val imgLn = mutLines.removeAt(targetLine)
                                        val insertAt = wrappedRange.last.coerceIn(0, mutLines.size)
                                        mutLines.add(insertAt, imgLn)
                                        workingMd = mutLines.joinToString("\n")
                                        targetLine = insertAt
                                        if (selectedImageKey?.startsWith("prev:${assetId.trim().lowercase()}#") == true) {
                                            selectedImageKey = computePreviewImageSelectionKeyAtLine(workingMd, targetLine, assetId)
                                        }
                                    }
                                }
                                else -> Unit
                            }
                            val updatedMd = updateMarkdownImageWrapAtLine(
                                markdown = workingMd,
                                lineIndex = targetLine,
                                assetId = assetId,
                                nextWrapMode = placement.wrapMode,
                                nextWidthPercent = placement.widthPercent,
                                nextWrapXPct = placement.wrapXPct,
                                nextWrapYDp = placement.wrapYDp,
                            ) ?: if (workingMd != serializedMarkdown) workingMd else null
                            if (updatedMd != null) {
                                replaceSegmentsFromMarkdown(updatedMd, embeds)
                                hasDirtyChanges = true
                                saveStatus = "未保存"
                            }
                        },
                        onCommitPreviewMarkdown = { nextMd, nextSelectedPreviewKey ->
                            notifyUserActivity()
                            if (nextMd != serializedMarkdown) {
                                replaceSegmentsFromMarkdown(nextMd, embeds)
                                selectedImageKey = nextSelectedPreviewKey
                                hasDirtyChanges = true
                                saveStatus = "未保存"
                            } else if (nextSelectedPreviewKey != selectedImageKey) {
                                selectedImageKey = nextSelectedPreviewKey
                            }
                        },
                        onWrapUnreferencedAsset = { assetId, nextWrap ->
                            notifyUserActivity()
                            val cleanWrap = if (nextWrap == "left" || nextWrap == "right") nextWrap else "none"
                            val effPct = if (cleanWrap == "left" || cleanWrap == "right") 45 else 100
                            val formattedAlt = formatImageAltMeta("图片", effPct, cleanWrap)
                            val token = "![$formattedAlt](asset://${assetId.trim().lowercase()})"
                            val nextText = if (serializedMarkdown.isBlank()) token else "${serializedMarkdown.trimEnd()}\n$token"
                            replaceSegmentsFromMarkdown(nextText, embeds)
                            hasDirtyChanges = true
                            saveStatus = "未保存"
                        },
                        onMoveImageAtLine = { lineIdx, assetId, direction ->
                            notifyUserActivity()
                            val moved = moveMarkdownImageLineTrackingSelectionKey(serializedMarkdown, lineIdx, assetId, direction)
                            if (moved != null) {
                                val (nextText, nextPreviewKey) = moved
                                if (selectedImageKey?.startsWith("prev:${assetId.trim().lowercase()}#") == true) {
                                    selectedImageKey = nextPreviewKey
                                }
                                replaceSegmentsFromMarkdown(nextText, embeds)
                                hasDirtyChanges = true
                                saveStatus = "未保存"
                            }
                        },
                        onOcrAsset = { assetId ->
                            notifyUserActivity()
                            runOcrForAssets(listOf(assetId))
                        },
                    )
                }

                if (editorMode == "edit") {
                    OutgoingWikiLinksRow(
                        markdown = serializedMarkdown,
                        onOpenWikiLink = { rawTarget -> navigateToWikiLinkTarget(rawTarget) },
                    )
                }

                if (linkedDiagrams.isNotEmpty()) {
                    LinkedDiagramsSection(
                        diagrams = linkedDiagrams,
                        vault = vault,
                        editable = editorMode == "edit",
                        onOpenDiagram = { targetNoteId ->
                            flushPendingIfDirty()
                            (onOpenLinkedNote ?: host.onOpenNoteById)?.invoke(targetNoteId)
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
                        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    )
                }

                BacklinksFooterSection(
                    noteId = currentMetaNote.id,
                    vault = vault,
                    onOpenBacklink = { sourceNoteId ->
                        host.flushRegistry.finalizeActiveRecordings()
                        flushPendingIfDirty()
                        (onOpenLinkedNote ?: host.onOpenNoteById)?.invoke(sourceNoteId)
                    },
                    modifier = Modifier.padding(top = 4.dp, bottom = 36.dp),
                )
            }
            }
        }
    }

    if (showWikiLinkPicker) {
        WikiLinkPickerDialog(
            vault = vault,
            excludeNoteId = currentMetaNote.id,
            dialogTitle = "关联",
            onDismiss = {
                showWikiLinkPicker = false
                wikiTriggerTarget = null
            },
            onSelectNote = { selected ->
                showWikiLinkPicker = false
                scope.launch {
                    val hasDuplicateTitle = withContext(Dispatchers.IO) {
                        runCatching {
                            vault.listNotes(trashed = false).count {
                                it.title.trim().equals(selected.title.trim(), ignoreCase = true)
                            } > 1
                        }.getOrDefault(false)
                    }
                    insertWikiLinkAtCursor(
                        noteTitle = selected.title,
                        noteId = selected.id,
                        includeId = hasDuplicateTitle,
                    )
                }
            },
            onCreateAndLink = { newTitle ->
                showWikiLinkPicker = false
                scope.launch {
                    val created = withContext(Dispatchers.IO) {
                        runCatching {
                            NoteLinkGraphEngine.resolveOrCreateWikiLink(
                                vault = vault,
                                rawTarget = newTitle,
                                notebookId = currentMetaNote.notebookId,
                            )
                        }
                    }
                    created.onSuccess { noteCreated ->
                        insertWikiLinkAtCursor(noteTitle = noteCreated.title, noteId = noteCreated.id, includeId = false)
                    }.onFailure { err ->
                        snackbarHostState.showSnackbar(err.message ?: "创建失败")
                    }
                }
            },
        )
    }

    TextEditorActionSheets(
        showOcrPickerSheet = showOcrPickerSheet,
        ocrSession = ocrSession,
        showTableDialog = showTableDialog,
        showVoicePickerSheet = showVoicePickerSheet,
        showTranslateSheet = showTranslateSheet,
        embeds = embeds,
        editSegments = editSegments,
        activeTextIdx = activeTextIndex(),
        noteId = currentMetaNote.id,
        ocrConfig = ocrConfig,
        voiceConfig = voiceConfig,
        vault = vault,
        bgScope = bgScope,
        onDismissOcrPicker = { showOcrPickerSheet = false },
        onOcrAssets = { runOcrForAssets(it) },
        onRecognizeTableAssets = { runOcrForAssets(it, forceFormat = "table") },
        onCaptureRectify = { requestCameraAndCapture(rectifyAfterCapture = true) },
        onPickExternalOcrFile = { ocrFilePicker.launch(arrayOf("image/*", "application/pdf")) },
        onRectifyAsset = { openCropForAsset(it) },
        onDismissOcrSession = { ocrSession = null },
        onOpenCropFromOcr = { srcPayload ->
            cropRequest = PerspectiveCropRequest(
                requestId = System.currentTimeMillis(),
                rawBytes = srcPayload.bytes,
                mime = srcPayload.mime,
                assetId = srcPayload.assetId,
                isCameraCapture = false,
            )
        },
        onInsertOcrText = { textToInsert, assetIds ->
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
                commitSave(newBody = serializeNoteBodyBlocks(segmentsToBlocks(nextSegs)))
            } else {
                val nextBody = if (serializedMarkdown.isBlank()) textToInsert else "$serializedMarkdown\n\n$textToInsert"
                replaceSegmentsFromMarkdown(nextBody, embeds)
                commitSave(newBody = nextBody)
            }
            scope.launch { snackbarHostState.showSnackbar("已插入正文") }
        },
        onDismissTableDialog = { showTableDialog = false },
        onInsertTableMarkdown = { insertBlockAtCursor(it) },
        onDismissVoicePicker = { showVoicePickerSheet = false },
        onPickVoiceClip = { insertVoiceClipAtCursor(it, autoStart = false) },
        onDismissTranslateSheet = { showTranslateSheet = false },
        onInsertTranslatedBelow = { insertBlockAtCursor(it) },
        onReplaceSelectedWithTranslation = { idx, fieldVal ->
            updateSegmentText(idx, fieldVal, discreteAction = true)
        },
        onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
    )

    TextEditorImageCropAndPdfOverlays(
        previewImageItem = previewImageItem,
        cropRequest = cropRequest,
        activePdfSession = activePdfSession,
        noteId = currentMetaNote.id,
        serializedMarkdown = serializedMarkdown,
        ocrConfig = ocrConfig,
        vault = vault,
        onDismissPreview = { previewImageItem = null },
        onOpenCropRequest = { cropRequest = it },
        onDismissCrop = { cropRequest = null },
        onDismissPdf = { activePdfSession = null },
        onFlushBeforeAssetReplace = { flushPendingIfDirty() },
        onReplaceNoteAsset = onReplaceNoteAsset,
        onInsertImageItem = { insertImageSegmentAtCursor(it) },
        onAssetReplacedInNote = { replaced, nextMd, nextEmbeds, nextDiagrams ->
            selectedImageKey = null
            pushUndo(title, serializedMarkdown, embeds)
            currentMetaNote = replaced.note
            embeds = nextEmbeds
            linkedDiagrams = nextDiagrams
            replaceSegmentsFromMarkdown(nextMd, nextEmbeds)
            hasDirtyChanges = false
            saveStatus = "已保存"
        },
        onRunOcrPayloads = { busyTag, payloads, idxToVault ->
            runOcrPayloads(busyTag = busyTag, payloads = payloads, indexToVaultOnSuccess = idxToVault)
        },
        onPdfZonesCompleted = { ocrSession = it },
        onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
    )
}
