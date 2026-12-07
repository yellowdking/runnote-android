package com.yellowdking.runnote.ui.editors

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.OfficeSheetData
import com.yellowdking.runnote.data.OfficeSlideData
import com.yellowdking.runnote.data.ParsedOfficeDocument
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.utcNowIso
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun docKindLabel(kind: String): String = when (kind) {
    "sheet" -> "表格"
    "ppt" -> "演示"
    "pdf" -> "PDF"
    else -> "文档"
}

@Composable
private fun DocKindBadge(kind: String) {
    val colors = RunNoteTheme.colors
    val coralRed = if (colors.isDark) Color(0xFFFF6B61) else Color(0xFFE05248)
    val (bg, fg) = when (kind) {
        "sheet" -> colors.accent.copy(alpha = 0.16f) to colors.accent
        "ppt" -> colors.amber.copy(alpha = 0.18f) to colors.amber
        "pdf" -> coralRed.copy(alpha = 0.16f) to coralRed
        else -> Color(0xFF3B7DD8).copy(alpha = 0.16f) to Color(0xFF3B7DD8)
    }
    val iconVec = when (kind) {
        "sheet" -> Icons.Rounded.TableChart
        "ppt" -> Icons.Rounded.Slideshow
        "pdf" -> Icons.Rounded.PictureAsPdf
        else -> Icons.Rounded.Description
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = iconVec,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = docKindLabel(kind),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private suspend fun exportDocToCacheFile(
    context: Context,
    vault: VaultManager,
    assetId: String,
    fileName: String,
): Pair<File, String> = withContext(Dispatchers.IO) {
    val (bytes, storedMime) = vault.getAssetBytes(assetId)
    val (normMime, ext) = OfficeCodec.normalizeMimeAndExt(fileName, storedMime)
    val cleanBase = fileName.replace(Regex("""[<>:"/\\|?*\x00-\x1F]"""), "_").trim().ifEmpty { "文档$ext" }
    val finalName = if ('.' in cleanBase) cleanBase else "$cleanBase$ext"
    val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(outDir, finalName)
    outFile.writeBytes(bytes)
    outFile to normMime
}

private fun launchExternalDocIntent(
    context: Context,
    file: File,
    mime: String,
    shareMode: Boolean,
    onMessage: (String) -> Unit,
) {
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
    if (uri == null) {
        onMessage("导出路径不可用")
        return
    }
    val intent = if (shareMode) {
        Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, file.name))
    }.onFailure {
        onMessage(if (shareMode) "未找到可用分享应用" else "未找到可打开该格式的应用")
    }
}

@Composable
internal fun InlineDocAttachmentCard(
    doc: DocAttachmentData,
    vault: VaultManager,
    readOnly: Boolean = false,
    autoOpenEditor: Boolean = false,
    onAutoOpenConsumed: (() -> Unit)? = null,
    onUpdateDoc: ((DocAttachmentData) -> Unit)? = null,
    onRemoveDoc: (() -> Unit)? = null,
    onMessage: (String) -> Unit = {},
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showModal by remember { mutableStateOf(false) }
    var modalStartInEdit by remember { mutableStateOf(false) }

    LaunchedEffect(autoOpenEditor) {
        if (autoOpenEditor && !readOnly) {
            modalStartInEdit = true
            showModal = true
            onAutoOpenConsumed?.invoke()
        }
    }

    val isPdf = doc.isPdf
    val effKind = if (isPdf) "pdf" else doc.docKind
    var resolvedPdfPages by remember(doc.assetId, doc.pageCount) { mutableIntStateOf(doc.pageCount) }

    LaunchedEffect(doc.assetId, isPdf, doc.pageCount) {
        if (isPdf && doc.pageCount <= 0 && doc.assetId.isNotBlank()) {
            val inspected = withContext(Dispatchers.IO) {
                runCatching {
                    val (raw, _) = vault.getAssetBytes(doc.assetId)
                    OfficeCodec.inspectPdfPageCount(raw)
                }.getOrDefault(0)
            }
            if (inspected > 0) {
                resolvedPdfPages = inspected
            }
        }
    }

    val sizeTxt = remember(doc.sizeBytes) { OfficeCodec.formatDocSize(doc.sizeBytes) }
    val metaSubtitle = remember(isPdf, resolvedPdfPages, sizeTxt) {
        buildList {
            if (isPdf && resolvedPdfPages > 0) add("${resolvedPdfPages} 页")
            if (sizeTxt.isNotEmpty()) add(sizeTxt)
        }.joinToString(" · ")
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RunNoteRadii.card))
            .clickable {
                modalStartInEdit = false
                showModal = true
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DocKindBadge(effKind)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = doc.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (metaSubtitle.isNotEmpty()) {
                    Text(
                        text = metaSubtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                }
            }
            TextButton(
                onClick = {
                    if (doc.assetId.isBlank()) return@TextButton
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                if (isPdf && doc.pdfAnnotationsJson.isNotBlank()) {
                                    val (raw, _) = vault.getAssetBytes(doc.assetId)
                                    compositePdfBytesToFile(context, raw, doc.fileName, doc.pdfAnnotationsJson) to OfficeCodec.PDF_MIME
                                } else {
                                    exportDocToCacheFile(context, vault, doc.assetId, doc.fileName)
                                }
                            }.getOrNull()
                        }
                        if (res != null) {
                            launchExternalDocIntent(context, res.first, res.second, shareMode = true, onMessage = onMessage)
                        } else {
                            onMessage("读取文档失败")
                        }
                    }
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text("导出", style = MaterialTheme.typography.labelMedium, color = colors.accent)
            }
            if (!readOnly && onRemoveDoc != null) {
                TextButton(
                    onClick = onRemoveDoc,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("删除", style = MaterialTheme.typography.labelMedium, color = colors.danger)
                }
            }
        }
    }

    if (showModal) {
        if (isPdf) {
            PdfAttachmentViewerDialog(
                doc = doc,
                vault = vault,
                readOnly = readOnly,
                onSaved = onUpdateDoc,
                onDismiss = {
                    showModal = false
                    modalStartInEdit = false
                },
                onMessage = onMessage,
            )
        } else {
            DocPreviewAndEditDialog(
                doc = doc,
                vault = vault,
                readOnly = readOnly,
                startInEditMode = modalStartInEdit,
                onSaved = { updated ->
                    onUpdateDoc?.invoke(updated)
                },
                onDismiss = {
                    showModal = false
                    modalStartInEdit = false
                },
                onMessage = onMessage,
            )
        }
    }
}

@Composable
internal fun DocPreviewAndEditDialog(
    doc: DocAttachmentData,
    vault: VaultManager,
    readOnly: Boolean,
    startInEditMode: Boolean,
    onSaved: (DocAttachmentData) -> Unit,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeDoc by remember(doc.id) { mutableStateOf(doc) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var parsed by remember { mutableStateOf<ParsedOfficeDocument?>(null) }
    var isEditing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    var draftName by remember { mutableStateOf(doc.fileName) }
    var draftText by remember { mutableStateOf("") }
    val draftSheets = remember { mutableStateListOf<OfficeSheetData>() }
    val draftSlides = remember { mutableStateListOf<OfficeSlideData>() }
    var curSheetIdx by remember { mutableIntStateOf(0) }
    var curSlideIdx by remember { mutableIntStateOf(0) }

    var pdfTempFile by remember { mutableStateOf<File?>(null) }
    var pdfPageCount by remember { mutableIntStateOf(1) }
    var pdfPageIdx by remember { mutableIntStateOf(0) }
    var pdfBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    fun syncDraftFromParsed(p: ParsedOfficeDocument) {
        draftName = activeDoc.fileName
        draftText = p.editableText
        draftSheets.clear()
        draftSheets.addAll(if (p.sheets.isNotEmpty()) p.sheets else listOf(OfficeSheetData("Sheet1", listOf(listOf("")))))
        draftSlides.clear()
        draftSlides.addAll(if (p.slides.isNotEmpty()) p.slides else listOf(OfficeSlideData("", "")))
        curSheetIdx = curSheetIdx.coerceIn(0, (draftSheets.size - 1).coerceAtLeast(0))
        curSlideIdx = curSlideIdx.coerceIn(0, (draftSlides.size - 1).coerceAtLeast(0))
    }

    DisposableEffect(Unit) {
        onDispose {
            pdfTempFile?.let { runCatching { it.delete() } }
        }
    }

    LaunchedEffect(activeDoc.assetId) {
        loading = true
        loadError = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val (raw, storedMime) = vault.getAssetBytes(activeDoc.assetId)
                val p = OfficeCodec.parseBytes(raw, activeDoc.fileName, activeDoc.mime.ifEmpty { storedMime })
                var tmpPdf: File? = null
                var pCount = 1
                if (p.docKind == "pdf") {
                    val f = File(context.cacheDir, "doc_prev_${activeDoc.assetId.take(12)}.pdf")
                    f.writeBytes(raw)
                    ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            pCount = renderer.pageCount.coerceAtLeast(1)
                        }
                    }
                    tmpPdf = f
                }
                Triple(p, tmpPdf, pCount)
            }
        }
        loading = false
        loaded.onSuccess { (p, tmpPdf, pCount) ->
            parsed = p
            pdfTempFile = tmpPdf
            pdfPageCount = pCount
            pdfPageIdx = 0
            syncDraftFromParsed(p)
            if (startInEditMode && p.editable && !readOnly) {
                isEditing = true
            }
        }.onFailure { err ->
            loadError = err.message ?: "无法解析文档"
        }
    }

    LaunchedEffect(pdfTempFile, pdfPageIdx) {
        val f = pdfTempFile ?: return@LaunchedEffect
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val safeIdx = pdfPageIdx.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
                        renderer.openPage(safeIdx).use { page ->
                            val scale = (1440f / maxOf(page.width, page.height).coerceAtLeast(1)).coerceIn(1f, 3f)
                            val w = (page.width * scale).toInt().coerceAtLeast(1)
                            val h = (page.height * scale).toInt().coerceAtLeast(1)
                            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            b.eraseColor(android.graphics.Color.WHITE)
                            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            b.asImageBitmap()
                        }
                    }
                }
            }.getOrNull()
        }
        pdfBitmap = bmp
    }

    Dialog(
        onDismissRequest = {
            if (!saving) {
                if (isEditing) {
                    parsed?.let { syncDraftFromParsed(it) }
                    isEditing = false
                } else {
                    onDismiss()
                }
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        BackHandler(enabled = isEditing || saving) {
            if (!saving) {
                parsed?.let { syncDraftFromParsed(it) }
                isEditing = false
            }
        }
        Surface(
            color = colors.bgApp,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Surface(color = colors.bgSurface) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DocKindBadge(parsed?.docKind ?: activeDoc.docKind)
                            if (isEditing) {
                                BasicTextField(
                                    value = draftName,
                                    onValueChange = { draftName = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = colors.textPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    cursorBrush = SolidColor(colors.accent),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.bgInset)
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            } else {
                                Text(
                                    text = activeDoc.fileName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            if (isEditing) {
                                Button(
                                    enabled = !saving,
                                    onClick = {
                                        val p = parsed ?: return@Button
                                        saving = true
                                        scope.launch {
                                            val saveRes = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    val cleanName = draftName.trim().ifEmpty { activeDoc.fileName }
                                                    val (newBytes, outMime, outName) = OfficeCodec.buildEditedBytes(
                                                        docKind = p.docKind,
                                                        fileName = cleanName,
                                                        mime = activeDoc.mime,
                                                        editableText = draftText,
                                                        sheets = draftSheets.toList(),
                                                        slides = draftSlides.toList(),
                                                    )
                                                    val (newAid, savedMime) = vault.saveAsset(newBytes, outMime)
                                                    val reparsed = OfficeCodec.parseBytes(newBytes, outName, savedMime)
                                                    val nextDoc = activeDoc.copy(
                                                        assetId = newAid,
                                                        fileName = outName,
                                                        mime = savedMime,
                                                        docKind = OfficeCodec.classifyDocKind(outName, savedMime),
                                                        sizeBytes = newBytes.size.toLong(),
                                                        updatedAt = utcNowIso(),
                                                    )
                                                    nextDoc to reparsed
                                                }
                                            }
                                            saving = false
                                            saveRes.onSuccess { (nextDoc, reparsed) ->
                                                activeDoc = nextDoc
                                                parsed = reparsed
                                                syncDraftFromParsed(reparsed)
                                                isEditing = false
                                                onSaved(nextDoc)
                                                onMessage("已保存")
                                            }.onFailure { err ->
                                                onMessage(err.message ?: "保存失败")
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("保存", color = colors.onAccent, maxLines = 1, softWrap = false)
                                }
                                TextButton(
                                    onClick = {
                                        parsed?.let { syncDraftFromParsed(it) }
                                        isEditing = false
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text("取消", color = colors.textSecondary, maxLines = 1, softWrap = false)
                                }
                            } else {
                                if (parsed?.editable == true && !readOnly) {
                                    TextButton(
                                        onClick = {
                                            parsed?.let { syncDraftFromParsed(it) }
                                            isEditing = true
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = "编辑",
                                            color = colors.accent,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val res = runCatching {
                                                exportDocToCacheFile(context, vault, activeDoc.assetId, activeDoc.fileName)
                                            }.getOrNull()
                                            if (res != null) {
                                                launchExternalDocIntent(context, res.first, res.second, shareMode = false, onMessage = onMessage)
                                            } else {
                                                onMessage("打开失败")
                                            }
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text("打开", color = colors.textSecondary, maxLines = 1, softWrap = false)
                                }
                                TextButton(
                                    onClick = onDismiss,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text("关闭", color = colors.textSecondary, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                        HorizontalDivider(color = colors.borderSubtle)
                    }
                }

                // Body
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                ) {
                    when {
                        loading -> {
                            CircularProgressIndicator(
                                color = colors.accent,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                        loadError != null -> {
                            Text(
                                text = loadError.orEmpty(),
                                color = colors.danger,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                        parsed != null -> {
                            val p = parsed!!
                            when {
                                p.externalOnly -> {
                                    Column(
                                        modifier = Modifier.align(Alignment.Center),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Text(activeDoc.fileName, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    val res = runCatching {
                                                        exportDocToCacheFile(context, vault, activeDoc.assetId, activeDoc.fileName)
                                                    }.getOrNull()
                                                    if (res != null) {
                                                        launchExternalDocIntent(context, res.first, res.second, shareMode = false, onMessage = onMessage)
                                                    }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                                        ) {
                                            Text("外部打开", color = colors.onAccent)
                                        }
                                    }
                                }
                                p.docKind == "pdf" -> {
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            OutlinedButton(
                                                onClick = { if (pdfPageIdx > 0) pdfPageIdx-- },
                                                enabled = pdfPageIdx > 0,
                                            ) { Text("上一页") }
                                            Spacer(Modifier.width(12.dp))
                                            Text("${pdfPageIdx + 1} / $pdfPageCount", color = colors.textSecondary)
                                            Spacer(Modifier.width(12.dp))
                                            OutlinedButton(
                                                onClick = { if (pdfPageIdx < pdfPageCount - 1) pdfPageIdx++ },
                                                enabled = pdfPageIdx < pdfPageCount - 1,
                                            ) { Text("下一页") }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .verticalScroll(rememberScrollState()),
                                            contentAlignment = Alignment.TopCenter,
                                        ) {
                                            if (pdfBitmap != null) {
                                                Image(
                                                    bitmap = pdfBitmap!!,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.FillWidth,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .background(Color.White),
                                                )
                                            }
                                        }
                                    }
                                }
                                p.docKind == "sheet" -> {
                                    val sheets = if (isEditing) draftSheets else p.sheets
                                    val safeShIdx = curSheetIdx.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))
                                    val curSheet = sheets.getOrElse(safeShIdx) { OfficeSheetData("Sheet1", listOf(listOf(""))) }
                                    val rows = curSheet.rows.ifEmpty { listOf(listOf("")) }
                                    val colCount = rows.maxOf { it.size }.coerceAtLeast(1)

                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            sheets.forEachIndexed { i, sh ->
                                                val active = i == safeShIdx
                                                Surface(
                                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                                    color = if (active) colors.accent else colors.bgSurface,
                                                    border = BorderStroke(1.dp, if (active) colors.accent else colors.borderSubtle),
                                                    modifier = Modifier.clickable { curSheetIdx = i },
                                                ) {
                                                    Text(
                                                        text = sh.name,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = if (active) colors.onAccent else colors.textPrimary,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                    )
                                                }
                                            }
                                            if (isEditing) {
                                                OutlinedButton(
                                                    onClick = {
                                                        val updatedRows = rows.toMutableList().apply { add(List(colCount) { "" }) }
                                                        draftSheets[safeShIdx] = curSheet.copy(rows = updatedRows)
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                ) { Text("+ 行") }
                                                OutlinedButton(
                                                    onClick = {
                                                        val updatedRows = rows.map { r -> r + List((colCount - r.size).coerceAtLeast(0)) { "" } + "" }
                                                        draftSheets[safeShIdx] = curSheet.copy(rows = updatedRows)
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                ) { Text("+ 列") }
                                                if (p.format == "xlsx") {
                                                    OutlinedButton(
                                                        onClick = {
                                                            draftSheets.add(OfficeSheetData("Sheet${draftSheets.size + 1}", listOf(listOf("", ""), listOf("", ""))))
                                                            curSheetIdx = draftSheets.lastIndex
                                                        },
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    ) { Text("+ 表") }
                                                }
                                            }
                                        }

                                        val hScroll = rememberScrollState()
                                        val gridWidth = 42.dp + 116.dp * colCount
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = colors.bgSurface,
                                            border = BorderStroke(1.dp, colors.borderSubtle),
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .horizontalScroll(hScroll),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .width(gridWidth)
                                                        .background(colors.bgInset),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .width(42.dp)
                                                            .border(0.5.dp, colors.borderSubtle)
                                                            .padding(6.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text("#", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                                                    }
                                                    for (c in 0 until colCount) {
                                                        Box(
                                                            modifier = Modifier
                                                                .width(116.dp)
                                                                .border(0.5.dp, colors.borderSubtle)
                                                                .padding(6.dp),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Text(
                                                                text = OfficeCodec.colIndexToLetters(c),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = colors.textMuted,
                                                            )
                                                        }
                                                    }
                                                }
                                                LazyColumn(
                                                    modifier = Modifier
                                                        .width(gridWidth)
                                                        .weight(1f),
                                                ) {
                                                    itemsIndexed(rows) { rIdx, row ->
                                                        Row(modifier = Modifier.width(gridWidth)) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .width(42.dp)
                                                                    .heightIn(min = 36.dp)
                                                                    .background(colors.bgInset)
                                                                    .border(0.5.dp, colors.borderSubtle)
                                                                    .padding(6.dp),
                                                                contentAlignment = Alignment.Center,
                                                            ) {
                                                                Text("${rIdx + 1}", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                                                            }
                                                            for (cIdx in 0 until colCount) {
                                                                val cellVal = row.getOrElse(cIdx) { "" }
                                                                Box(
                                                                    modifier = Modifier
                                                                        .width(116.dp)
                                                                        .heightIn(min = 36.dp)
                                                                        .border(0.5.dp, colors.borderSubtle)
                                                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                                                    contentAlignment = Alignment.CenterStart,
                                                                ) {
                                                                    if (isEditing) {
                                                                        BasicTextField(
                                                                            value = cellVal,
                                                                            onValueChange = { nextVal ->
                                                                                val mutableRows = rows.toMutableList()
                                                                                val updatedRow = (0 until colCount).map { ci ->
                                                                                    if (ci == cIdx) nextVal else row.getOrElse(ci) { "" }
                                                                                }
                                                                                mutableRows[rIdx] = updatedRow
                                                                                draftSheets[safeShIdx] = curSheet.copy(rows = mutableRows)
                                                                            },
                                                                            textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.textPrimary),
                                                                            cursorBrush = SolidColor(colors.accent),
                                                                            modifier = Modifier.width(100.dp),
                                                                        )
                                                                    } else {
                                                                        Text(
                                                                            text = cellVal,
                                                                            style = MaterialTheme.typography.bodySmall,
                                                                            color = colors.textPrimary,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                p.docKind == "ppt" -> {
                                    val slides = if (isEditing) draftSlides else p.slides
                                    val safeIdx = curSlideIdx.coerceIn(0, (slides.size - 1).coerceAtLeast(0))
                                    val curSlide = slides.getOrElse(safeIdx) { OfficeSlideData("", "") }

                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            slides.forEachIndexed { i, _ ->
                                                val active = i == safeIdx
                                                Surface(
                                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                                    color = if (active) colors.accent else colors.bgSurface,
                                                    border = BorderStroke(1.dp, if (active) colors.accent else colors.borderSubtle),
                                                    modifier = Modifier.clickable { curSlideIdx = i },
                                                ) {
                                                    Text(
                                                        text = "第 ${i + 1} 页",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = if (active) colors.onAccent else colors.textPrimary,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                    )
                                                }
                                            }
                                            if (isEditing) {
                                                OutlinedButton(
                                                    onClick = {
                                                        draftSlides.add(safeIdx + 1, OfficeSlideData("", ""))
                                                        curSlideIdx = safeIdx + 1
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                ) { Text("+ 页") }
                                                if (draftSlides.size > 1) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            draftSlides.removeAt(safeIdx)
                                                            curSlideIdx = (safeIdx - 1).coerceAtLeast(0)
                                                        },
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    ) { Text("删页") }
                                                }
                                            }
                                        }

                                        if (isEditing) {
                                            OutlinedTextField(
                                                value = curSlide.title,
                                                onValueChange = { draftSlides[safeIdx] = curSlide.copy(title = it) },
                                                label = { Text("页标题") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            OutlinedTextField(
                                                value = curSlide.body,
                                                onValueChange = { draftSlides[safeIdx] = curSlide.copy(body = it) },
                                                label = { Text("页内容") },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .weight(1f),
                                            )
                                        } else {
                                            Surface(
                                                shape = RoundedCornerShape(16.dp),
                                                color = colors.bgSurface,
                                                border = BorderStroke(1.dp, colors.borderSubtle),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(16f / 9f),
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(22.dp),
                                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                                ) {
                                                    Text(
                                                        text = curSlide.title.ifEmpty { "第 ${safeIdx + 1} 页" },
                                                        style = MaterialTheme.typography.titleLarge,
                                                        fontWeight = FontWeight.Bold,
                                                        color = colors.textPrimary,
                                                    )
                                                    if (curSlide.body.isNotEmpty()) {
                                                        Text(
                                                            text = curSlide.body,
                                                            style = MaterialTheme.typography.bodyLarge,
                                                            color = colors.textSecondary,
                                                        )
                                                    }
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.Center,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                OutlinedButton(
                                                    onClick = { if (curSlideIdx > 0) curSlideIdx-- },
                                                    enabled = curSlideIdx > 0,
                                                ) { Text("上一页") }
                                                Spacer(Modifier.width(12.dp))
                                                Text("${safeIdx + 1} / ${slides.size}", color = colors.textMuted)
                                                Spacer(Modifier.width(12.dp))
                                                OutlinedButton(
                                                    onClick = { if (curSlideIdx < slides.size - 1) curSlideIdx++ },
                                                    enabled = curSlideIdx < slides.size - 1,
                                                ) { Text("下一页") }
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    // Word / Text
                                    if (isEditing) {
                                        OutlinedTextField(
                                            value = draftText,
                                            onValueChange = { draftText = it },
                                            placeholder = { Text("输入内容…") },
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = colors.bgSurface,
                                            border = BorderStroke(1.dp, colors.borderSubtle),
                                            modifier = Modifier.fillMaxSize(),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .verticalScroll(rememberScrollState())
                                                    .padding(18.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                if (p.blocks.isEmpty()) {
                                                    Text("（空白文档）", color = colors.textMuted)
                                                } else {
                                                    for (blk in p.blocks) {
                                                        when (blk.type) {
                                                            "h1" -> Text(blk.text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                                                            "h2" -> Text(blk.text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                                            "h3" -> Text(blk.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                                                            "table" -> {
                                                                if (blk.rows.isNotEmpty()) {
                                                                    Surface(
                                                                        shape = RoundedCornerShape(8.dp),
                                                                        color = colors.bgInset,
                                                                        border = BorderStroke(1.dp, colors.borderSubtle),
                                                                        modifier = Modifier.fillMaxWidth(),
                                                                    ) {
                                                                        Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                                                            blk.rows.forEachIndexed { rIdx, r ->
                                                                                Row {
                                                                                    r.forEach { cell ->
                                                                                        Box(
                                                                                            modifier = Modifier
                                                                                                .width(128.dp)
                                                                                                .border(0.5.dp, colors.borderSubtle)
                                                                                                .padding(8.dp),
                                                                                        ) {
                                                                                            Text(
                                                                                                text = cell,
                                                                                                style = MaterialTheme.typography.bodySmall,
                                                                                                fontWeight = if (rIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                                                                                color = colors.textPrimary,
                                                                                            )
                                                                                        }
                                                                                    }
                                                                                }
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                            else -> {
                                                                if (blk.text.isNotEmpty()) {
                                                                    Text(blk.text, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                                                } else {
                                                                    Spacer(Modifier.height(4.dp))
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
