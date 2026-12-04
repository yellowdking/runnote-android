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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.PdfPreviewSession
import com.yellowdking.runnote.data.ReplacedAssetResult
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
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

private const val MAX_TEXT_HISTORY = 50
private const val TEXT_UNDO_COALESCE_MS = 800L
private val MD_INLINE_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")

private data class TextUndoEntry(
    val title: String,
    val body: String,
    val selection: TextRange,
    val embeds: List<TextEmbedItem>,
    val diagrams: List<LinkedDiagramEmbed>,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextNoteEditor(
    note: Note,
    notebooks: List<Notebook>,
    ocrConfig: OcrConfig,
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
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val bgScope = backgroundScope ?: scope
    val snackbarHostState = remember { SnackbarHostState() }

    val initialBody = remember(note.id) {
        val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull
        val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val raw = if (!md.isNullOrBlank()) md else htmlToMarkdown(html)
        stripLegacyDiagramFooterMarkdown(raw)
    }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var bodyField by remember(note.id) { mutableStateOf(TextFieldValue(initialBody)) }
    var embeds by remember(note.id) { mutableStateOf(parseAllEmbeds(note.content, initialBody)) }
    var linkedDiagrams by remember(note.id) { mutableStateOf(parseLinkedDiagramEmbeds(note.content)) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasDirtyChanges by remember(note.id) { mutableStateOf(false) }

    var editorMode by remember(note.id) { mutableStateOf("edit") } // "edit" | "preview"
    var ocrBusyId by remember(note.id) { mutableStateOf<String?>(null) }
    var ocrSession by remember { mutableStateOf<OcrSheetSession?>(null) }
    var showOcrPickerSheet by remember { mutableStateOf(false) }
    var previewImageItem by remember { mutableStateOf<TextEmbedItem?>(null) }
    var cropRequest by remember { mutableStateOf<PerspectiveCropRequest?>(null) }
    var activePdfSession by remember { mutableStateOf<PdfPreviewSession?>(null) }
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
            top.diagrams == entry.diagrams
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
            pending.body != bodyField.text ||
            pending.embeds != embeds ||
            pending.diagrams != linkedDiagrams
        ) {
            pushUndoEntry(pending)
        }
    }

    fun pushUndo(
        prevTitle: String = title,
        prevBody: String = bodyField.text,
        prevEmbeds: List<TextEmbedItem> = embeds,
        prevDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
        prevSelection: TextRange = bodyField.selection,
    ) {
        flushPendingUndoCheckpoint()
        pushUndoEntry(TextUndoEntry(prevTitle, prevBody, prevSelection, prevEmbeds, prevDiagrams))
    }

    fun recordTypingUndo(
        prevTitle: String,
        prevBody: String,
        prevSelection: TextRange,
        nextText: String,
        isComposing: Boolean,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (pendingUndoCheckpoint == null) {
            pendingUndoCheckpoint = TextUndoEntry(prevTitle, prevBody, prevSelection, embeds, linkedDiagrams)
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
            pendingUndoCheckpoint = TextUndoEntry(prevTitle, prevBody, prevSelection, embeds, linkedDiagrams)
        }
        lastTypingEditMs = now
        redoStack.clear()
    }

    fun buildUpdatedNote(
        newTitle: String = title,
        newBody: String = bodyField.text,
        newEmbeds: List<TextEmbedItem> = embeds,
        newDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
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
        }
        return base.copy(title = newTitle, content = newContent)
    }

    fun commitSave(
        newTitle: String = title,
        newBody: String = bodyField.text,
        newEmbeds: List<TextEmbedItem> = embeds,
        newDiagrams: List<LinkedDiagramEmbed> = linkedDiagrams,
        base: Note = currentMetaNote,
    ) {
        val updated = buildUpdatedNote(
            newTitle = newTitle,
            newBody = newBody,
            newEmbeds = newEmbeds,
            newDiagrams = newDiagrams,
            base = base,
        )
        currentMetaNote = updated
        hasDirtyChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    LaunchedEffect(title, bodyField.text, bodyField.composition) {
        if (hasDirtyChanges && bodyField.composition == null) {
            saveStatus = "未保存"
            delay(600)
            commitSave()
        }
    }

    val latestDirty by rememberUpdatedState(hasDirtyChanges)
    val latestTitle by rememberUpdatedState(title)
    val latestBody by rememberUpdatedState(bodyField.text)
    val latestEmbeds by rememberUpdatedState(embeds)
    val latestDiagrams by rememberUpdatedState(linkedDiagrams)
    val latestMeta by rememberUpdatedState(currentMetaNote)

    fun flushPendingIfDirty() {
        if (latestDirty) {
            val updated = buildUpdatedNote(
                newTitle = latestTitle,
                newBody = latestBody,
                newEmbeds = latestEmbeds,
                newDiagrams = latestDiagrams,
                base = latestMeta,
            )
            currentMetaNote = updated
            hasDirtyChanges = false
            onSaveNote(updated)
            saveStatus = "已保存"
        }
    }

    DisposableEffect(lifecycleOwner, note.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                flushPendingIfDirty()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushPendingIfDirty()
        }
    }

    BackHandler {
        flushPendingIfDirty()
        onBack()
    }

    fun updateBodyWithUndo(nextField: TextFieldValue, discreteAction: Boolean = false) {
        if (nextField.text != bodyField.text) {
            if (discreteAction) {
                pushUndo(title, bodyField.text, embeds, prevSelection = bodyField.selection)
            } else {
                recordTypingUndo(
                    prevTitle = title,
                    prevBody = bodyField.text,
                    prevSelection = bodyField.selection,
                    nextText = nextField.text,
                    isComposing = nextField.composition != null,
                )
            }
            hasDirtyChanges = true
            saveStatus = "未保存"
        }
        bodyField = nextField
    }

    fun applyLinePrefix(prefix: String) {
        val text = bodyField.text
        val selStart = bodyField.selection.start.coerceIn(0, text.length)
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
        updateBodyWithUndo(TextFieldValue(nextText, TextRange(nextCursor)), discreteAction = true)
    }

    fun wrapSelection(left: String, right: String, placeholder: String) {
        val text = bodyField.text
        val start = bodyField.selection.min.coerceIn(0, text.length)
        val end = bodyField.selection.max.coerceIn(0, text.length)
        val selected = text.substring(start, end)
        val insert = if (selected.isNotEmpty()) "$left$selected$right" else "$left$placeholder$right"
        val nextText = text.substring(0, start) + insert + text.substring(end)
        val cursorStart = start + left.length
        val cursorEnd = if (selected.isNotEmpty()) cursorStart + selected.length else cursorStart + placeholder.length
        updateBodyWithUndo(TextFieldValue(nextText, TextRange(cursorStart, cursorEnd)), discreteAction = true)
    }

    fun insertBlockAtCursor(snippet: String) {
        val text = bodyField.text
        val pos = bodyField.selection.max.coerceIn(0, text.length)
        val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
        val suffix = if (pos < text.length && text[pos] != '\n') "\n" else ""
        val insert = "$prefix$snippet$suffix"
        val nextText = text.substring(0, pos) + insert + text.substring(pos)
        val nextCursor = (pos + insert.length).coerceIn(0, nextText.length)
        updateBodyWithUndo(TextFieldValue(nextText, TextRange(nextCursor)), discreteAction = true)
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

    fun insertImageBytesAndAutoIndex(bytes: ByteArray, mime: String) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val (assetId, resolvedMime) = vault.saveAsset(bytes, mime)
                    TextEmbedItem(assetId = assetId, mime = resolvedMime, name = "image")
                }
            }
            saved.onSuccess { item ->
                val nextEmbeds = if (embeds.any { it.assetId == item.assetId }) embeds else embeds + item
                embeds = nextEmbeds
                val mdTag = "![图片](asset://${item.assetId})"
                val text = bodyField.text
                val pos = bodyField.selection.max.coerceIn(0, text.length)
                val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
                val suffix = "\n"
                val insert = "$prefix$mdTag$suffix"
                val nextBody = text.substring(0, pos) + insert + text.substring(pos)
                pushUndo(title, text)
                bodyField = TextFieldValue(nextBody, TextRange((pos + insert.length).coerceAtMost(nextBody.length)))
                commitSave(newBody = nextBody, newEmbeds = nextEmbeds)

                if (ocrConfig.autoIndex && ocrConfig.configured) {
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
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val readRes = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = context.contentResolver.getType(uri) ?: "image/png"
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
                    flushPendingIfDirty()
                    onBack()
                },
                onShare = {
                    flushPendingIfDirty()
                    onShare()
                },
                onUpdateNoteMeta = { updatedMeta ->
                    commitSave(base = updatedMeta)
                },
                onDeleteNote = onDeleteNote,
                onFlushPending = { flushPendingIfDirty() },
            )
        },
        bottomBar = {
            Surface(
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.imePadding(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (editorMode == "edit") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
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
                                        redoStack.add(TextUndoEntry(title, bodyField.text, bodyField.selection, embeds, linkedDiagrams))
                                        val prev = undoStack.removeAt(undoStack.lastIndex)
                                        title = prev.title
                                        val maxLen = prev.body.length
                                        val restoredSel = TextRange(
                                            prev.selection.start.coerceIn(0, maxLen),
                                            prev.selection.end.coerceIn(0, maxLen),
                                        )
                                        bodyField = TextFieldValue(prev.body, restoredSel)
                                        embeds = prev.embeds
                                        linkedDiagrams = prev.diagrams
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
                                        undoStack.add(TextUndoEntry(title, bodyField.text, bodyField.selection, embeds, linkedDiagrams))
                                        val next = redoStack.removeAt(redoStack.lastIndex)
                                        title = next.title
                                        val maxLen = next.body.length
                                        val restoredSel = TextRange(
                                            next.selection.start.coerceIn(0, maxLen),
                                            next.selection.end.coerceIn(0, maxLen),
                                        )
                                        bodyField = TextFieldValue(next.body, restoredSel)
                                        embeds = next.embeds
                                        linkedDiagrams = next.diagrams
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
                            FormatIconButton(Icons.Rounded.HorizontalRule, "分割线") { insertBlockAtCursor("---") }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
                            TextButton(onClick = { imagePicker.launch("image/*") }) {
                                Icon(
                                    imageVector = Icons.Rounded.AddPhotoAlternate,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("相册", color = colors.textPrimary)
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
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val charCount = bodyField.text.replace(Regex("\\s+"), "").length
                            Text(
                                text = "$charCount 字",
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
                            recordTypingUndo(
                                prevTitle = title,
                                prevBody = bodyField.text,
                                prevSelection = bodyField.selection,
                                nextText = bodyField.text,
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
                    onSelect = { editorMode = it },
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
                if (embeds.isNotEmpty() && editorMode == "edit") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        for (item in embeds) {
                            EmbedImageCard(
                                assetId = item.assetId,
                                vault = vault,
                                ocrBusy = ocrBusyId == item.assetId,
                                onPreview = { previewImageItem = item },
                                onOcr = { runOcrForAssets(listOf(item.assetId)) },
                                onRectify = { openCropForAsset(item.assetId) },
                                onRemove = {
                                    pushUndo(title, bodyField.text, embeds)
                                    val nextEmbeds = embeds.filterNot { it.assetId == item.assetId }
                                    embeds = nextEmbeds
                                    val cleanedBody = bodyField.text
                                        .replace(Regex("""!\[[^\]]*\]\(asset://${Regex.escape(item.assetId)}\)\n?"""), "")
                                    bodyField = TextFieldValue(cleanedBody, TextRange(cleanedBody.length))
                                    commitSave(newBody = cleanedBody, newEmbeds = nextEmbeds)
                                },
                            )
                        }
                    }
                }

                if (editorMode == "edit") {
                    BasicTextField(
                        value = bodyField,
                        onValueChange = { updateBodyWithUndo(it) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = colors.textPrimary,
                            lineHeight = 24.sp,
                        ),
                        cursorBrush = SolidColor(colors.accent),
                        decorationBox = { inner ->
                            if (bodyField.text.isEmpty()) {
                                Text(
                                    text = "开始记录…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textMuted,
                                )
                            }
                            inner()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 320.dp)
                            .padding(bottom = if (linkedDiagrams.isEmpty()) 48.dp else 16.dp),
                    )
                } else {
                    val inlineReferencedIds = remember(bodyField.text) {
                        MD_INLINE_IMAGE_REGEX.findAll(bodyField.text).map { it.groupValues[2].lowercase() }.toSet()
                    }
                    val unreferencedEmbeds = remember(embeds, inlineReferencedIds) {
                        embeds.filterNot { it.assetId.lowercase() in inlineReferencedIds }
                    }

                    MarkdownPreviewView(
                        markdown = bodyField.text,
                        vault = vault,
                        onPreviewAsset = { assetId ->
                            val target = embeds.firstOrNull { it.assetId == assetId }
                                ?: TextEmbedItem(assetId, "image/png", "image")
                            previewImageItem = target
                        },
                        onToggleTodoLine = { lineIdx ->
                            val lines = bodyField.text.split('\n').toMutableList()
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
                                    pushUndo(title, bodyField.text)
                                    bodyField = TextFieldValue(nextText, TextRange(nextText.length))
                                    commitSave(newBody = nextText)
                                }
                            }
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
                            pushUndo(title, bodyField.text, embeds, linkedDiagrams)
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
                    val nextBody = if (bodyField.text.isBlank()) textToInsert else "${bodyField.text}\n\n$textToInsert"
                    pushUndo(title, bodyField.text, embeds)
                    bodyField = TextFieldValue(nextBody, TextRange(nextBody.length))
                    commitSave(newBody = nextBody)
                    scope.launch { snackbarHostState.showSnackbar("已插入正文") }
                }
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
                                pushUndo(title, bodyField.text, embeds)
                                val nextEmbeds = if (embeds.any { it.assetId == newItem.assetId }) embeds else embeds + newItem
                                embeds = nextEmbeds
                                val mdTag = "![图片](asset://${newItem.assetId})"
                                val text = bodyField.text
                                val pos = bodyField.selection.max.coerceIn(0, text.length)
                                val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
                                val insert = "$prefix$mdTag\n"
                                val nextBody = text.substring(0, pos) + insert + text.substring(pos)
                                bodyField = TextFieldValue(nextBody, TextRange((pos + insert.length).coerceAtMost(nextBody.length)))
                                commitSave(newBody = nextBody, newEmbeds = nextEmbeds)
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
                                pushUndo(title, bodyField.text, embeds)
                                val nextMd = stripLegacyDiagramFooterMarkdown(
                                    replaced.note.content["markdown"]?.jsonPrimitive?.contentOrNull
                                        ?: bodyField.text.replace("asset://${req.assetId}", "asset://${replaced.newAssetId}")
                                )
                                val nextEmbeds = parseAllEmbeds(replaced.note.content, nextMd)
                                val nextDiagrams = parseLinkedDiagramEmbeds(replaced.note.content)
                                currentMetaNote = replaced.note
                                embeds = nextEmbeds
                                linkedDiagrams = nextDiagrams
                                bodyField = TextFieldValue(nextMd, TextRange(bodyField.selection.start.coerceIn(0, nextMd.length)))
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
