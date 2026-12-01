package com.yellowdking.runnote.ui.editors

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FormatBold
import androidx.compose.material.icons.rounded.FormatItalic
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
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
private val ASSET_URI_REGEX = Regex("""asset://([A-Za-z0-9_-]+)""")
private val DATA_ASSET_REGEX = Regex("""data-asset-id=["']([A-Za-z0-9_-]+)["']""")
private val MD_INLINE_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")
private val ORDERED_LIST_REGEX = Regex("""^(\d+)\.\s+(.*)$""")
private val HR_LINE_REGEX = Regex("""^(-{3,}|\*{3,}|_{3,})\s*$""")

private data class TextEmbedItem(
    val assetId: String,
    val mime: String,
    val name: String,
)

private data class TextUndoEntry(
    val title: String,
    val body: String,
)

private data class OcrResultDraft(
    val assetIds: List<String>,
    val text: String,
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
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val initialBody = remember(note.id) {
        val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull
        val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (!md.isNullOrBlank()) md else htmlToMarkdown(html)
    }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var bodyField by remember(note.id) { mutableStateOf(TextFieldValue(initialBody)) }
    var embeds by remember(note.id) { mutableStateOf(parseAllEmbeds(note.content, initialBody)) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasDirtyChanges by remember(note.id) { mutableStateOf(false) }

    var editorMode by remember(note.id) { mutableStateOf("edit") } // "edit" | "preview"
    var ocrBusyId by remember(note.id) { mutableStateOf<String?>(null) }
    var ocrDraft by remember { mutableStateOf<OcrResultDraft?>(null) }
    var showOcrPickerSheet by remember { mutableStateOf(false) }
    var previewImageItem by remember { mutableStateOf<TextEmbedItem?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    val undoStack = remember(note.id) { mutableStateListOf<TextUndoEntry>() }
    val redoStack = remember(note.id) { mutableStateListOf<TextUndoEntry>() }

    fun pushUndo(prevTitle: String = title, prevBody: String = bodyField.text) {
        val top = undoStack.lastOrNull()
        if (top != null && top.title == prevTitle && top.body == prevBody) return
        undoStack.add(TextUndoEntry(prevTitle, prevBody))
        if (undoStack.size > MAX_TEXT_HISTORY) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
    }

    fun buildUpdatedNote(
        newTitle: String = title,
        newBody: String = bodyField.text,
        newEmbeds: List<TextEmbedItem> = embeds,
        base: Note = currentMetaNote,
    ): Note {
        val newContent = buildJsonObject {
            put("html", markdownToHtml(newBody))
            put("markdown", newBody)
            put("embeds", buildJsonArray {
                newEmbeds.forEach { item ->
                    add(buildJsonObject {
                        put("assetId", item.assetId)
                        put("mime", item.mime)
                        put("name", item.name)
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
        base: Note = currentMetaNote,
    ) {
        val updated = buildUpdatedNote(
            newTitle = newTitle,
            newBody = newBody,
            newEmbeds = newEmbeds,
            base = base,
        )
        currentMetaNote = updated
        hasDirtyChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    // 600ms debounced auto-save
    LaunchedEffect(title, bodyField.text) {
        if (hasDirtyChanges) {
            saveStatus = "未保存"
            delay(600)
            commitSave()
        }
    }

    val latestDirty by rememberUpdatedState(hasDirtyChanges)
    val latestTitle by rememberUpdatedState(title)
    val latestBody by rememberUpdatedState(bodyField.text)
    val latestEmbeds by rememberUpdatedState(embeds)
    val latestMeta by rememberUpdatedState(currentMetaNote)

    fun flushPendingIfDirty() {
        if (latestDirty) {
            val updated = buildUpdatedNote(
                newTitle = latestTitle,
                newBody = latestBody,
                newEmbeds = latestEmbeds,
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

    fun updateBodyWithUndo(nextField: TextFieldValue) {
        if (nextField.text != bodyField.text) {
            pushUndo(title, bodyField.text)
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
        updateBodyWithUndo(TextFieldValue(nextText, TextRange(nextCursor)))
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
        updateBodyWithUndo(TextFieldValue(nextText, TextRange(cursorStart, cursorEnd)))
    }

    fun insertBlockAtCursor(snippet: String) {
        val text = bodyField.text
        val pos = bodyField.selection.max.coerceIn(0, text.length)
        val prefix = if (pos > 0 && text[pos - 1] != '\n') "\n" else ""
        val suffix = if (pos < text.length && text[pos] != '\n') "\n" else ""
        val insert = "$prefix$snippet$suffix"
        val nextText = text.substring(0, pos) + insert + text.substring(pos)
        val nextCursor = (pos + insert.length).coerceIn(0, nextText.length)
        updateBodyWithUndo(TextFieldValue(nextText, TextRange(nextCursor)))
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
                val suffix = if (pos < text.length && text[pos] != '\n') "\n" else "\n"
                val insert = "$prefix$mdTag$suffix"
                val nextBody = text.substring(0, pos) + insert + text.substring(pos)
                pushUndo(title, text)
                bodyField = TextFieldValue(nextBody, TextRange((pos + insert.length).coerceAtMost(nextBody.length)))
                commitSave(newBody = nextBody, newEmbeds = nextEmbeds)

                // Silent background OCR auto-indexing when enabled
                if (ocrConfig.autoIndex && ocrConfig.configured) {
                    launch(Dispatchers.IO) {
                        runCatching {
                            val res = OcrClient.recognizeBytes(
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
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取图片")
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

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (!success || file == null || !file.exists()) {
            file?.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { file.readBytes() }.getOrNull().also { file.delete() }
            }
            if (bytes != null && bytes.isNotEmpty()) {
                insertImageBytesAndAutoIndex(bytes, "image/jpeg")
            } else {
                snackbarHostState.showSnackbar("读取照片失败")
            }
        }
    }

    fun launchCameraCapture() {
        runCatching {
            val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            pendingCameraFile = file
            takePictureLauncher.launch(uri)
        }.onFailure {
            scope.launch { snackbarHostState.showSnackbar("无法启动相机") }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            scope.launch { snackbarHostState.showSnackbar("需要相机权限以拍照") }
        }
    }

    fun requestCameraAndCapture() {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            launchCameraCapture()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun runOcrForAssets(assetIds: List<String>) {
        if (assetIds.isEmpty()) return
        if (!ocrConfig.configured) {
            scope.launch { snackbarHostState.showSnackbar("请先在设置中填写识别服务地址") }
            return
        }
        if (ocrBusyId != null) return
        ocrBusyId = assetIds.first()
        scope.launch {
            val texts = mutableListOf<String>()
            var lastError = ""
            withContext(Dispatchers.IO) {
                for (id in assetIds) {
                    val res = runCatching {
                        val (bytes, mime) = vault.getAssetBytes(id)
                        OcrClient.recognizeBytes(
                            imageBytes = bytes,
                            mime = mime,
                            config = ocrConfig,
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
            }
            ocrBusyId = null
            if (texts.isNotEmpty()) {
                ocrDraft = OcrResultDraft(assetIds = assetIds, text = texts.joinToString("\n\n"))
            } else {
                snackbarHostState.showSnackbar(lastError.ifBlank { "未识别到文字" })
            }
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
                            IconButton(
                                onClick = {
                                    if (undoStack.isNotEmpty()) {
                                        redoStack.add(TextUndoEntry(title, bodyField.text))
                                        val prev = undoStack.removeAt(undoStack.lastIndex)
                                        title = prev.title
                                        bodyField = TextFieldValue(prev.body, TextRange(prev.body.length))
                                        hasDirtyChanges = true
                                        saveStatus = "未保存"
                                    }
                                },
                                enabled = undoStack.isNotEmpty(),
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Undo,
                                    contentDescription = "撤销",
                                    tint = if (undoStack.isNotEmpty()) colors.textPrimary else colors.textMuted.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (redoStack.isNotEmpty()) {
                                        undoStack.add(TextUndoEntry(title, bodyField.text))
                                        val next = redoStack.removeAt(redoStack.lastIndex)
                                        title = next.title
                                        bodyField = TextFieldValue(next.body, TextRange(next.body.length))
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
                            if (embeds.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        if (embeds.size == 1) {
                                            runOcrForAssets(listOf(embeds.first().assetId))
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
            // Sticky Header: Title + Edit/Preview toggle never scroll away!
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
                            pushUndo(title, bodyField.text)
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

            // Scrollable content pane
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
                        embeds.forEach { item ->
                            EmbedImageCard(
                                assetId = item.assetId,
                                vault = vault,
                                ocrBusy = ocrBusyId == item.assetId,
                                onPreview = { previewImageItem = item },
                                onOcr = { runOcrForAssets(listOf(item.assetId)) },
                                onRemove = {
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
                            .padding(bottom = 48.dp),
                    )
                } else {
                    val inlineReferencedIds = remember(bodyField.text) {
                        MD_INLINE_IMAGE_REGEX.findAll(bodyField.text).map { it.groupValues[2] }.toSet()
                    }
                    val unreferencedEmbeds = remember(embeds, inlineReferencedIds) {
                        embeds.filterNot { it.assetId in inlineReferencedIds }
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
                                .padding(top = 4.dp, bottom = 32.dp),
                        ) {
                            unreferencedEmbeds.forEach { item ->
                                InlineAssetImageBlock(
                                    assetId = item.assetId,
                                    vault = vault,
                                    onClick = { previewImageItem = item },
                                )
                            }
                        }
                    } else {
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
        }
    }

    if (showOcrPickerSheet && embeds.isNotEmpty()) {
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
                    Text("选择图片识图", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                    Button(
                        onClick = {
                            showOcrPickerSheet = false
                            runOcrForAssets(embeds.map { it.assetId })
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                    ) {
                        Text("全部识图 (${embeds.size})")
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    embeds.forEachIndexed { index, item ->
                        EmbedPickerThumb(
                            index = index + 1,
                            assetId = item.assetId,
                            vault = vault,
                            onClick = {
                                showOcrPickerSheet = false
                                runOcrForAssets(listOf(item.assetId))
                            },
                        )
                    }
                }
            }
        }
    }

    ocrDraft?.let { draft ->
        var editableText by remember(draft.assetIds, draft.text) { mutableStateOf(draft.text) }
        ModalBottomSheet(
            onDismissRequest = { ocrDraft = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgSurface,
            shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("识图结果", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                OutlinedTextField(
                    value = editableText,
                    onValueChange = { editableText = it },
                    minLines = 3,
                    maxLines = 8,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(editableText))
                            ocrDraft = null
                            scope.launch { snackbarHostState.showSnackbar("已复制") }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制", color = colors.textPrimary)
                    }
                    OutlinedButton(
                        onClick = {
                            val textToSave = editableText.trim()
                            ocrDraft = null
                            if (textToSave.isNotEmpty()) {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        vault.updateNoteOcrText(currentMetaNote.id, textToSave, append = true)
                                        draft.assetIds.forEach { id -> vault.recordNoteOcrAsset(currentMetaNote.id, id) }
                                    }
                                    snackbarHostState.showSnackbar("已存入检索索引")
                                }
                            }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("仅存索引", color = colors.textPrimary)
                    }
                    Button(
                        onClick = {
                            val textToInsert = editableText.trim()
                            ocrDraft = null
                            if (textToInsert.isNotEmpty()) {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        vault.updateNoteOcrText(currentMetaNote.id, textToInsert, append = true)
                                        draft.assetIds.forEach { id -> vault.recordNoteOcrAsset(currentMetaNote.id, id) }
                                    }
                                    val nextBody = if (bodyField.text.isBlank()) textToInsert else "${bodyField.text}\n\n$textToInsert"
                                    pushUndo(title, bodyField.text)
                                    bodyField = TextFieldValue(nextBody, TextRange(nextBody.length))
                                    commitSave(newBody = nextBody)
                                    snackbarHostState.showSnackbar("已插入正文")
                                }
                            }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("插入正文")
                    }
                }
            }
        }
    }

    previewImageItem?.let { item ->
        FullscreenImagePreviewDialog(
            item = item,
            vault = vault,
            onDismiss = { previewImageItem = null },
            onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
        )
    }
}

@Composable
private fun EmbedPickerThumb(
    index: Int,
    assetId: String,
    vault: VaultManager,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(assetId) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(assetId) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = vault.getAssetBytes(assetId)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .size(width = 112.dp, height = 96.dp)
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface.copy(alpha = 0.88f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp),
            ) {
                Text(
                    text = "图 $index",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun InlineAssetImageBlock(
    assetId: String,
    vault: VaultManager,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(assetId) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(assetId) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = vault.getAssetBytes(assetId)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 120.dp, max = 340.dp)
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .clickable(onClick = onClick),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("图片", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
        }
    }
}

@Composable
private fun FormatLabelButton(
    label: String,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.xs),
        color = colors.bgInset,
        modifier = Modifier
            .clip(RoundedCornerShape(RunNoteRadii.xs))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun FormatIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(34.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = colors.textSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun MarkdownPreviewView(
    markdown: String,
    vault: VaultManager,
    onPreviewAsset: (String) -> Unit,
    onToggleTodoLine: (Int) -> Unit,
    modifier: Modifier = Modifier,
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
    val highlightBg = colors.amber.copy(alpha = 0.28f)
    val lines = remember(markdown) { markdown.split('\n') }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        var inCodeBlock = false
        val codeBuffer = mutableListOf<String>()

        lines.forEachIndexed { idx, rawLine ->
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
            } else if (inCodeBlock) {
                codeBuffer.add(rawLine)
            } else if (HR_LINE_REGEX.matches(trimmed)) {
                HorizontalDivider(
                    color = colors.border,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                // Extract any inline asset images on this line so they render as real images, never raw hash text!
                val imgMatches = MD_INLINE_IMAGE_REGEX.findAll(trimmed).toList()
                val textWithoutImages = if (imgMatches.isNotEmpty()) {
                    MD_INLINE_IMAGE_REGEX.replace(trimmed, "").trim()
                } else {
                    trimmed
                }

                if (textWithoutImages.isNotEmpty()) {
                    val orderedMatch = ORDERED_LIST_REGEX.matchEntire(textWithoutImages)
                    if (textWithoutImages.startsWith("- [ ] ") || textWithoutImages.startsWith("- [x] ", ignoreCase = true)) {
                        val checked = textWithoutImages.startsWith("- [x] ", ignoreCase = true)
                        val label = textWithoutImages.drop(6)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.xs))
                                .clickable { onToggleTodoLine(idx) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                contentDescription = null,
                                tint = if (checked) colors.accent else colors.textMuted,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = parseInlineMarkdown(label, colors.accent, colors.bgInset, highlightBg),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    textDecoration = if (checked) TextDecoration.LineThrough else TextDecoration.None,
                                ),
                                color = if (checked) colors.textMuted else colors.textPrimary,
                            )
                        }
                    } else if (textWithoutImages.startsWith("# ")) {
                        Text(
                            text = parseInlineMarkdown(textWithoutImages.drop(2), colors.accent, colors.bgInset, highlightBg),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                    } else if (textWithoutImages.startsWith("## ")) {
                        Text(
                            text = parseInlineMarkdown(textWithoutImages.drop(3), colors.accent, colors.bgInset, highlightBg),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                    } else if (textWithoutImages.startsWith("### ")) {
                        Text(
                            text = parseInlineMarkdown(textWithoutImages.drop(4), colors.accent, colors.bgInset, highlightBg),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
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
                                Text(
                                    text = parseInlineMarkdown(textWithoutImages.drop(2), colors.accent, colors.bgSurface, highlightBg),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    } else if (textWithoutImages.startsWith("- ") || textWithoutImages.startsWith("* ")) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(start = 4.dp),
                        ) {
                            Text("•", style = MaterialTheme.typography.bodyLarge, color = colors.accent)
                            Text(
                                text = parseInlineMarkdown(textWithoutImages.drop(2), colors.accent, colors.bgInset, highlightBg),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary,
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
                            Text(
                                text = parseInlineMarkdown(itemText, colors.accent, colors.bgInset, highlightBg),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.textPrimary,
                            )
                        }
                    } else {
                        Text(
                            text = parseInlineMarkdown(
                                MD_INLINE_IMAGE_REGEX.replace(rawLine, "").trimEnd(),
                                colors.accent,
                                colors.bgInset,
                                highlightBg,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textPrimary,
                        )
                    }
                }

                imgMatches.forEach { match ->
                    val assetId = match.groupValues[2]
                    if (assetId.isNotBlank()) {
                        InlineAssetImageBlock(
                            assetId = assetId,
                            vault = vault,
                            onClick = { onPreviewAsset(assetId) },
                        )
                    }
                }
            }
        }
    }
}

private fun parseInlineMarkdown(
    text: String,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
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

@Composable
private fun EmbedImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(assetId) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(assetId) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = vault.getAssetBytes(assetId)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .size(width = 148.dp, height = 116.dp)
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .clickable(onClick = onPreview),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.bgInset),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("图片", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                }
            }

            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(colors.bgSurface.copy(alpha = 0.85f)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "移除图片",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }

            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable(enabled = !ocrBusy, onClick = onOcr),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DocumentScanner,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = if (ocrBusy) "识别中" else "识图",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullscreenImagePreviewDialog(
    item: TextEmbedItem,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember(item.assetId) { mutableStateOf<ImageBitmap?>(null) }
    var rawBytes by remember(item.assetId) { mutableStateOf<ByteArray?>(null) }
    var rawMime by remember(item.assetId) { mutableStateOf(item.mime) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(item.assetId) {
        withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, mime) = vault.getAssetBytes(item.assetId)
                rawBytes = bytes
                rawMime = mime
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 4f)
                        offset = if (scale > 1f) offset + pan else Offset.Zero
                    }
                },
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y,
                        ),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(onClick = {
                        val bytes = rawBytes ?: return@IconButton
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                saveImageToGallery(context, bytes, rawMime, "runnote_${item.assetId.take(8)}")
                            }
                            onMessage(if (ok) "已保存到相册" else "保存失败")
                        }
                    }) {
                        Icon(Icons.Rounded.Download, contentDescription = "保存", tint = Color.White)
                    }
                    IconButton(onClick = {
                        val bytes = rawBytes ?: return@IconButton
                        shareBytesAsFile(context, bytes, rawMime, "runnote_${item.assetId.take(8)}.png")
                    }) {
                        Icon(Icons.Rounded.Share, contentDescription = "分享", tint = Color.White)
                    }
                }
            }
        }
    }
}

private fun saveImageToGallery(context: Context, bytes: ByteArray, mime: String, name: String): Boolean {
    return runCatching {
        val ext = if (mime.contains("jpeg") || mime.contains("jpg")) "jpg" else "png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/RunNote")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
        true
    }.getOrDefault(false)
}

private fun shareBytesAsFile(context: Context, bytes: ByteArray, mime: String, fileName: String) {
    runCatching {
        val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享图片"))
    }
}

private fun parseAllEmbeds(content: JsonObject, markdown: String): List<TextEmbedItem> {
    val result = LinkedHashMap<String, TextEmbedItem>()
    val arr = content["embeds"] as? JsonArray
    if (arr != null) {
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val id = obj["assetId"]?.jsonPrimitive?.contentOrNull ?: continue
            val mime = obj["mime"]?.jsonPrimitive?.contentOrNull ?: "image/png"
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "image"
            result[id] = TextEmbedItem(id, mime, name)
        }
    }
    val html = content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
    for (match in ASSET_URI_REGEX.findAll("$markdown\n$html")) {
        val id = match.groupValues[1]
        if (id.isNotBlank() && !result.containsKey(id)) {
            result[id] = TextEmbedItem(id, "image/png", "image")
        }
    }
    for (match in DATA_ASSET_REGEX.findAll(html)) {
        val id = match.groupValues[1]
        if (id.isNotBlank() && !result.containsKey(id)) {
            result[id] = TextEmbedItem(id, "image/png", "image")
        }
    }
    return result.values.toList()
}
