package com.yellowdking.runnote.ui.editors

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.PdfInkStroke
import com.yellowdking.runnote.data.PdfNormalizedPoint
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.utcNowIso
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import com.yellowdking.runnote.ui.theme.colorToHex
import com.yellowdking.runnote.ui.theme.parseHexColor
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private class LocalPdfRenderHandle(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    val sourceFile: File,
) {
    private val mutex = Mutex()
    private var closed = false

    val pageCount: Int = renderer.pageCount.coerceAtLeast(1)

    suspend fun renderPage(pageIndex: Int, maxDim: Int = 2048): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed || renderer.pageCount <= 0) return@withLock null
            val safeIdx = pageIndex.coerceIn(0, renderer.pageCount - 1)
            renderer.openPage(safeIdx).use { page ->
                val pw = max(1, page.width)
                val ph = max(1, page.height)
                val scale = (maxDim.toFloat() / max(pw, ph).toFloat()).coerceIn(1.0f, 3.2f)
                val w = max(1, (pw * scale).roundToInt())
                val h = max(1, (ph * scale).roundToInt())
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }

    suspend fun compositeToStream(
        annotations: Map<Int, List<PdfInkStroke>>,
        outputStream: OutputStream,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!closed) { "PDF 已关闭" }
            if (annotations.values.all { it.isEmpty() }) {
                sourceFile.inputStream().use { it.copyTo(outputStream) }
                return@withLock
            }
            writeCompositedPdfFromRenderer(renderer, annotations, outputStream)
        }
    }

    suspend fun close() = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock {
            if (!closed) {
                closed = true
                runCatching { renderer.close() }
                runCatching { pfd.close() }
                runCatching { sourceFile.delete() }
            }
        }
    }
}

internal fun compositePdfBytesToFile(
    context: Context,
    rawPdfBytes: ByteArray,
    fileName: String,
    annotationsJson: String,
): File {
    val annotations = OfficeCodec.decodePdfAnnotationsJson(annotationsJson)
    val cleanBase = fileName.substringBeforeLast('.').replace(Regex("""[<>:"/\\|?*\x00-\x1F]"""), "_").trim().ifEmpty { "文档" }
    val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(outDir, "$cleanBase.pdf")
    if (annotations.values.all { it.isEmpty() }) {
        outFile.writeBytes(rawPdfBytes)
        return outFile
    }
    val tmpSrc = File(context.cacheDir, "pdf_comp_src_${UUID.randomUUID()}.pdf")
    try {
        tmpSrc.writeBytes(rawPdfBytes)
        ParcelFileDescriptor.open(tmpSrc, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                FileOutputStream(outFile).use { fos ->
                    writeCompositedPdfFromRenderer(renderer, annotations, fos)
                }
            }
        }
    } finally {
        runCatching { tmpSrc.delete() }
    }
    return outFile
}

private fun writeCompositedPdfFromRenderer(
    renderer: PdfRenderer,
    annotations: Map<Int, List<PdfInkStroke>>,
    outputStream: OutputStream,
) {
    val pdfDoc = PdfDocument()
    val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    try {
        val total = renderer.pageCount
        for (pIdx in 0 until total) {
            renderer.openPage(pIdx).use { srcPage ->
                val pw = max(1, srcPage.width)
                val ph = max(1, srcPage.height)
                val renderScale = (1800f / max(pw, ph).toFloat()).coerceIn(1.5f, 2.5f)
                val bmpW = max(1, (pw * renderScale).roundToInt())
                val bmpH = max(1, (ph * renderScale).roundToInt())
                val pageBmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                pageBmp.eraseColor(android.graphics.Color.WHITE)
                srcPage.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                val outPage = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pw, ph, pIdx + 1).create())
                try {
                    val canvas = outPage.canvas
                    canvas.drawColor(android.graphics.Color.WHITE)
                    canvas.drawBitmap(pageBmp, null, Rect(0, 0, pw, ph), bmpPaint)

                    val strokes = annotations[pIdx].orEmpty()
                    for (st in strokes) {
                        val pts = st.points
                        if (pts.isEmpty()) continue
                        val baseArgb = parseHexColor(st.colorHex, Color(0xFFD94B4B)).toArgb()
                        val alphaInt = (st.alpha.coerceIn(0.05f, 1f) * 255f).roundToInt().coerceIn(12, 255)
                        strokePaint.color = (baseArgb and 0x00FFFFFF) or (alphaInt shl 24)
                        strokePaint.strokeWidth = (st.widthRatio * pw.toFloat()).coerceAtLeast(1.2f)

                        if (pts.size == 1) {
                            strokePaint.style = Paint.Style.FILL
                            canvas.drawCircle(
                                pts[0].x * pw,
                                pts[0].y * ph,
                                strokePaint.strokeWidth * 0.5f,
                                strokePaint,
                            )
                            strokePaint.style = Paint.Style.STROKE
                        } else {
                            val path = android.graphics.Path().apply {
                                moveTo(pts[0].x * pw, pts[0].y * ph)
                                for (i in 1 until pts.size - 1) {
                                    val cx = pts[i].x * pw
                                    val cy = pts[i].y * ph
                                    val mx = (pts[i].x + pts[i + 1].x) * 0.5f * pw
                                    val my = (pts[i].y + pts[i + 1].y) * 0.5f * ph
                                    quadTo(cx, cy, mx, my)
                                }
                                lineTo(pts.last().x * pw, pts.last().y * ph)
                            }
                            canvas.drawPath(path, strokePaint)
                        }
                    }
                } finally {
                    pdfDoc.finishPage(outPage)
                    pageBmp.recycle()
                }
            }
        }
        pdfDoc.writeTo(outputStream)
    } finally {
        runCatching { pdfDoc.close() }
    }
}

private fun distToNormSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 1e-7f) return hypot((px - ax).toDouble(), (py - ay).toDouble()).toFloat()
    val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
    val projX = ax + t * dx
    val projY = ay + t * dy
    return hypot((px - projX).toDouble(), (py - projY).toDouble()).toFloat()
}

@Composable
internal fun PdfAttachmentViewerDialog(
    doc: DocAttachmentData,
    vault: VaultManager,
    readOnly: Boolean = false,
    onSaved: ((DocAttachmentData) -> Unit)? = null,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit = {},
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pdfHandle by remember { mutableStateOf<LocalPdfRenderHandle?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }

    var pageCount by remember { mutableIntStateOf(doc.pageCount.coerceAtLeast(1)) }
    var pageIdx by remember { mutableIntStateOf(0) }
    var pageBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }

    var activeTool by remember { mutableStateOf("none") } // "none" | "pen" | "highlighter" | "eraser"
    var activeColor by remember { mutableStateOf(TEXT_INK_PALETTE[0]) }
    var activeStrokePoints by remember { mutableStateOf<List<PdfNormalizedPoint>>(emptyList()) }
    var hasDirtyInk by remember { mutableStateOf(false) }

    val pageStrokesMap = remember(doc.id) {
        val decoded = OfficeCodec.decodePdfAnnotationsJson(doc.pdfAnnotationsJson)
        mutableStateMapOf<Int, List<PdfInkStroke>>().apply {
            putAll(decoded)
        }
    }
    val currentPageStrokes = remember { mutableStateListOf<PdfInkStroke>() }

    fun syncCurrentPageIntoMap(targetPageIdx: Int = pageIdx) {
        if (currentPageStrokes.isEmpty()) {
            pageStrokesMap.remove(targetPageIdx)
        } else {
            pageStrokesMap[targetPageIdx] = currentPageStrokes.toList()
        }
    }

    fun loadPageStrokesFromMap(targetPageIdx: Int) {
        currentPageStrokes.clear()
        currentPageStrokes.addAll(pageStrokesMap[targetPageIdx].orEmpty())
    }

    LaunchedEffect(doc.id) {
        loadPageStrokesFromMap(0)
    }

    fun buildUpdatedDoc(): DocAttachmentData {
        syncCurrentPageIntoMap(pageIdx)
        val encodedJson = OfficeCodec.encodePdfAnnotationsJson(pageStrokesMap.toMap())
        return doc.copy(
            mime = OfficeCodec.PDF_MIME,
            docKind = "pdf",
            docType = "pdf",
            pageCount = pageCount,
            pdfAnnotationsJson = encodedJson,
            updatedAt = utcNowIso(),
        )
    }

    fun persistAnnotations(notifySaved: Boolean) {
        if (readOnly || onSaved == null) return
        val updated = buildUpdatedDoc()
        hasDirtyInk = false
        onSaved(updated)
        if (notifySaved) {
            onMessage("已保存")
        }
    }

    fun closeViewer() {
        if (hasDirtyInk && !readOnly && onSaved != null) {
            persistAnnotations(notifySaved = false)
        }
        onDismiss()
    }

    DisposableEffect(doc.assetId) {
        onDispose {
            val h = pdfHandle
            pdfHandle = null
            if (h != null) {
                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                    h.close()
                }
            }
        }
    }

    LaunchedEffect(doc.assetId) {
        loading = true
        loadError = null
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                val (raw, _) = vault.getAssetBytes(doc.assetId)
                val cacheDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
                val tmp = File(cacheDir, "pdf_annot_${UUID.randomUUID()}.pdf")
                tmp.writeBytes(raw)
                val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                val renderer = try {
                    PdfRenderer(pfd)
                } catch (t: Throwable) {
                    runCatching { pfd.close() }
                    runCatching { tmp.delete() }
                    throw t
                }
                LocalPdfRenderHandle(pfd = pfd, renderer = renderer, sourceFile = tmp)
            }
        }
        loading = false
        opened.onSuccess { handle ->
            pdfHandle = handle
            pageCount = handle.pageCount
            pageIdx = 0
            zoom = 1f
            pan = Offset.Zero
            loadPageStrokesFromMap(0)
            if (!readOnly && onSaved != null && doc.pageCount != handle.pageCount) {
                onSaved(
                    doc.copy(
                        mime = OfficeCodec.PDF_MIME,
                        docKind = "pdf",
                        docType = "pdf",
                        pageCount = handle.pageCount,
                    )
                )
            }
        }.onFailure { err ->
            loadError = err.message ?: "无法打开 PDF"
        }
    }

    LaunchedEffect(pdfHandle, pageIdx) {
        val handle = pdfHandle ?: return@LaunchedEffect
        val rendered = handle.renderPage(pageIdx, maxDim = 2048)
        pageBitmap = rendered?.asImageBitmap()
    }

    fun switchToPage(nextIdx: Int) {
        val clamped = nextIdx.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        if (clamped == pageIdx) return
        syncCurrentPageIntoMap(pageIdx)
        activeStrokePoints = emptyList()
        pageIdx = clamped
        zoom = 1f
        pan = Offset.Zero
        loadPageStrokesFromMap(clamped)
    }

    fun shareCompositedPdf() {
        val handle = pdfHandle ?: return
        if (exporting) return
        syncCurrentPageIntoMap(pageIdx)
        val snapshotAnnotations = pageStrokesMap.toMap()
        exporting = true
        scope.launch {
            val sharedRes = withContext(Dispatchers.IO) {
                runCatching {
                    val cleanBase = doc.fileName.substringBeforeLast('.')
                        .replace(Regex("""[<>:"/\\|?*\x00-\x1F]"""), "_")
                        .trim()
                        .ifEmpty { "文档" }
                    val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
                    val outFile = File(outDir, "$cleanBase.pdf")
                    FileOutputStream(outFile).use { fos ->
                        handle.compositeToStream(snapshotAnnotations, fos)
                    }
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile) to outFile.name
                }
            }
            exporting = false
            sharedRes.onSuccess { (uri, outName) ->
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = OfficeCodec.PDF_MIME
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri("", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(intent, outName))
                }.onFailure {
                    onMessage("未找到可用分享应用")
                }
            }.onFailure { err ->
                onMessage(err.message ?: "导出失败")
            }
        }
    }

    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(OfficeCodec.PDF_MIME),
    ) { destUri: Uri? ->
        if (destUri == null) return@rememberLauncherForActivityResult
        val handle = pdfHandle ?: return@rememberLauncherForActivityResult
        syncCurrentPageIntoMap(pageIdx)
        val snapshotAnnotations = pageStrokesMap.toMap()
        exporting = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(destUri)?.use { out ->
                        handle.compositeToStream(snapshotAnnotations, out)
                    } ?: error("无法写入目标文件")
                }
            }
            exporting = false
            res.onSuccess {
                if (hasDirtyInk && !readOnly && onSaved != null) {
                    persistAnnotations(notifySaved = false)
                }
                onMessage("已导出 PDF")
            }.onFailure { err ->
                onMessage(err.message ?: "导出失败")
            }
        }
    }

    fun triggerExportPdf() {
        if (exporting || pdfHandle == null) return
        val cleanBase = doc.fileName.substringBeforeLast('.')
            .replace(Regex("""[<>:"/\\|?*\x00-\x1F]"""), "_")
            .trim()
            .ifEmpty { "文档" }
        runCatching {
            createPdfLauncher.launch("$cleanBase.pdf")
        }.onFailure {
            shareCompositedPdf()
        }
    }

    val coralRed = if (colors.isDark) Color(0xFFFF6B61) else Color(0xFFE05248)

    Dialog(
        onDismissRequest = { if (!exporting) closeViewer() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        SyncDialogWindowSecureFlag()
        BackHandler(enabled = !exporting) { closeViewer() }

        Surface(
            color = colors.bgApp,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Header Bar
                Surface(color = colors.bgSurface) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(coralRed.copy(alpha = 0.15f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PictureAsPdf,
                                    contentDescription = null,
                                    tint = coralRed,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "PDF",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = coralRed,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }

                            Text(
                                text = doc.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )

                            if (!readOnly && onSaved != null) {
                                OutlinedButton(
                                    enabled = !exporting && !loading && hasDirtyInk,
                                    onClick = { persistAnnotations(notifySaved = true) },
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = "保存",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }

                            Button(
                                enabled = !exporting && !loading && pdfHandle != null,
                                onClick = { triggerExportPdf() },
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = "导出 PDF",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }

                            IconButton(
                                enabled = !exporting && !loading && pdfHandle != null,
                                onClick = { shareCompositedPdf() },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = "分享",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            IconButton(
                                enabled = !exporting,
                                onClick = { closeViewer() },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "关闭",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        HorizontalDivider(color = colors.borderSubtle)
                    }
                }

                // Page Stage + Interactive Zoom & Ink Overlay
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(colors.bgInset)
                        .clipToBounds()
                        .onSizeChanged { stageSize = it },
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
                        pageBitmap != null -> {
                            val bmp = pageBitmap!!
                            val latestTool by rememberUpdatedState(activeTool)
                            val latestColor by rememberUpdatedState(activeColor)
                            val latestReadOnly by rememberUpdatedState(readOnly)
                            val latestStageSize by rememberUpdatedState(stageSize)
                            val latestZoom by rememberUpdatedState(zoom)
                            val latestPan by rememberUpdatedState(pan)

                            fun computePageBounds(
                                stSize: IntSize,
                                curZoom: Float,
                                curPan: Offset,
                            ): Pair<Offset, Size> {
                                val sw = stSize.width.toFloat().coerceAtLeast(1f)
                                val sh = stSize.height.toFloat().coerceAtLeast(1f)
                                val pad = 20f
                                val fitScale = min(
                                    (sw - pad * 2f).coerceAtLeast(40f) / bmp.width.toFloat().coerceAtLeast(1f),
                                    (sh - pad * 2f).coerceAtLeast(40f) / bmp.height.toFloat().coerceAtLeast(1f),
                                )
                                val dispW = bmp.width * fitScale * curZoom
                                val dispH = bmp.height * fitScale * curZoom
                                val left = (sw - dispW) * 0.5f + curPan.x
                                val top = (sh - dispH) * 0.5f + curPan.y
                                return Offset(left, top) to Size(dispW.coerceAtLeast(1f), dispH.coerceAtLeast(1f))
                            }

                            fun clampPan(nextPan: Offset, nextZoom: Float, stSize: IntSize): Offset {
                                val sw = stSize.width.toFloat().coerceAtLeast(1f)
                                val sh = stSize.height.toFloat().coerceAtLeast(1f)
                                val pad = 20f
                                val fitScale = min(
                                    (sw - pad * 2f).coerceAtLeast(40f) / bmp.width.toFloat().coerceAtLeast(1f),
                                    (sh - pad * 2f).coerceAtLeast(40f) / bmp.height.toFloat().coerceAtLeast(1f),
                                )
                                val dispW = bmp.width * fitScale * nextZoom
                                val dispH = bmp.height * fitScale * nextZoom
                                val maxX = max(0f, (dispW - sw) * 0.5f + 48f)
                                val maxY = max(0f, (dispH - sh) * 0.5f + 48f)
                                return Offset(
                                    x = nextPan.x.coerceIn(-maxX, maxX),
                                    y = nextPan.y.coerceIn(-maxY, maxY),
                                )
                            }

                            fun eraseAtNormalized(nx: Float, ny: Float, dispWidthPx: Float) {
                                val radiusNorm = (26f / dispWidthPx.coerceAtLeast(120f)).coerceIn(0.012f, 0.08f)
                                var removed = false
                                for (i in currentPageStrokes.indices.reversed()) {
                                    val pts = currentPageStrokes[i].points
                                    val hit = if (pts.size == 1) {
                                        hypot((pts[0].x - nx).toDouble(), (pts[0].y - ny).toDouble()) <= radiusNorm
                                    } else {
                                        (1 until pts.size).any { k ->
                                            distToNormSegment(nx, ny, pts[k - 1].x, pts[k - 1].y, pts[k].x, pts[k].y) <= radiusNorm
                                        }
                                    }
                                    if (hit) {
                                        currentPageStrokes.removeAt(i)
                                        removed = true
                                    }
                                }
                                if (removed) {
                                    syncCurrentPageIntoMap(pageIdx)
                                    hasDirtyInk = true
                                }
                            }

                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(pageIdx, bmp) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            val tool = if (latestReadOnly) "none" else latestTool
                                            val colHex = colorToHex(latestColor)
                                            var isMultiTouch = false
                                            var strokePts = ArrayList<PdfNormalizedPoint>()

                                            if (tool != "none") {
                                                val (tl, sz) = computePageBounds(latestStageSize, latestZoom, latestPan)
                                                val nx = (down.position.x - tl.x) / sz.width
                                                val ny = (down.position.y - tl.y) / sz.height
                                                if (nx in -0.02f..1.02f && ny in -0.02f..1.02f) {
                                                    val cnx = nx.coerceIn(0f, 1f)
                                                    val cny = ny.coerceIn(0f, 1f)
                                                    if (tool == "eraser") {
                                                        eraseAtNormalized(cnx, cny, sz.width)
                                                    } else {
                                                        strokePts.add(PdfNormalizedPoint(cnx, cny))
                                                        activeStrokePoints = strokePts.toList()
                                                    }
                                                }
                                            }

                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val pressed = event.changes.filter { it.pressed }
                                                if (pressed.isEmpty()) {
                                                    event.changes.forEach { it.consume() }
                                                    break
                                                }
                                                if (pressed.size >= 2 || tool == "none" || isMultiTouch) {
                                                    if (!isMultiTouch && pressed.size >= 2) {
                                                        isMultiTouch = true
                                                        strokePts.clear()
                                                        activeStrokePoints = emptyList()
                                                    }
                                                    val zChange = if (pressed.size >= 2) event.calculateZoom() else 1f
                                                    val pChange = event.calculatePan()
                                                    val centroid = event.calculateCentroid(useCurrent = false)
                                                    val prevZ = latestZoom
                                                    val nextZ = (prevZ * zChange).coerceIn(1f, 4f)
                                                    val stSz = latestStageSize
                                                    val center = Offset(stSz.width * 0.5f, stSz.height * 0.5f)
                                                    val rawNextPan = if (pressed.size >= 2 && centroid != Offset.Unspecified && zChange != 1f) {
                                                        val factor = nextZ / prevZ
                                                        val rel = centroid - center - latestPan
                                                        latestPan + rel * (1f - factor) + pChange
                                                    } else if (nextZ > 1.01f || pressed.size >= 2) {
                                                        latestPan + pChange
                                                    } else {
                                                        Offset.Zero
                                                    }
                                                    zoom = nextZ
                                                    pan = if (nextZ <= 1.01f) Offset.Zero else clampPan(rawNextPan, nextZ, stSz)
                                                    event.changes.forEach { it.consume() }
                                                } else {
                                                    val change = pressed.first()
                                                    change.consume()
                                                    val (tl, sz) = computePageBounds(latestStageSize, latestZoom, latestPan)
                                                    val nx = ((change.position.x - tl.x) / sz.width).coerceIn(0f, 1f)
                                                    val ny = ((change.position.y - tl.y) / sz.height).coerceIn(0f, 1f)
                                                    if (tool == "eraser") {
                                                        eraseAtNormalized(nx, ny, sz.width)
                                                    } else if (tool == "pen" || tool == "highlighter") {
                                                        val prevPt = strokePts.lastOrNull()
                                                        if (prevPt == null || hypot((nx - prevPt.x).toDouble(), (ny - prevPt.y).toDouble()) >= 0.0012) {
                                                            strokePts.add(PdfNormalizedPoint(nx, ny))
                                                            activeStrokePoints = strokePts.toList()
                                                        }
                                                    }
                                                }
                                            }

                                            if (!isMultiTouch && (tool == "pen" || tool == "highlighter") && strokePts.isNotEmpty()) {
                                                currentPageStrokes.add(
                                                    PdfInkStroke(
                                                        tool = tool,
                                                        colorHex = colHex,
                                                        widthRatio = if (tool == "highlighter") 0.020f else 0.0040f,
                                                        alpha = if (tool == "highlighter") 0.36f else 0.96f,
                                                        points = strokePts.toList(),
                                                    )
                                                )
                                                syncCurrentPageIntoMap(pageIdx)
                                                hasDirtyInk = true
                                            }
                                            activeStrokePoints = emptyList()
                                        }
                                    },
                            ) {
                                val curStSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                                val (topLeft, dispSize) = computePageBounds(curStSize, zoom, pan)

                                drawRect(
                                    color = Color.White,
                                    topLeft = topLeft,
                                    size = dispSize,
                                )
                                drawImage(
                                    image = bmp,
                                    dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                                    dstSize = IntSize(dispSize.width.roundToInt().coerceAtLeast(1), dispSize.height.roundToInt().coerceAtLeast(1)),
                                )

                                fun drawNormStroke(
                                    pts: List<PdfNormalizedPoint>,
                                    color: Color,
                                    widthRatio: Float,
                                    alpha: Float,
                                ) {
                                    if (pts.isEmpty()) return
                                    val wPx = (widthRatio * dispSize.width).coerceAtLeast(1.5f)
                                    if (pts.size == 1) {
                                        drawCircle(
                                            color = color,
                                            radius = wPx * 0.5f,
                                            center = Offset(topLeft.x + pts[0].x * dispSize.width, topLeft.y + pts[0].y * dispSize.height),
                                            alpha = alpha,
                                        )
                                        return
                                    }
                                    val path = Path().apply {
                                        moveTo(topLeft.x + pts[0].x * dispSize.width, topLeft.y + pts[0].y * dispSize.height)
                                        for (i in 1 until pts.size - 1) {
                                            val cx = topLeft.x + pts[i].x * dispSize.width
                                            val cy = topLeft.y + pts[i].y * dispSize.height
                                            val mx = topLeft.x + (pts[i].x + pts[i + 1].x) * 0.5f * dispSize.width
                                            val my = topLeft.y + (pts[i].y + pts[i + 1].y) * 0.5f * dispSize.height
                                            quadraticTo(cx, cy, mx, my)
                                        }
                                        lineTo(topLeft.x + pts.last().x * dispSize.width, topLeft.y + pts.last().y * dispSize.height)
                                    }
                                    drawPath(
                                        path = path,
                                        color = color,
                                        alpha = alpha,
                                        style = Stroke(width = wPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                    )
                                }

                                for (st in currentPageStrokes) {
                                    drawNormStroke(
                                        pts = st.points,
                                        color = parseHexColor(st.colorHex, TEXT_INK_PALETTE[0]),
                                        widthRatio = st.widthRatio,
                                        alpha = st.alpha,
                                    )
                                }

                                if (activeStrokePoints.isNotEmpty() && (activeTool == "pen" || activeTool == "highlighter")) {
                                    drawNormStroke(
                                        pts = activeStrokePoints,
                                        color = activeColor,
                                        widthRatio = if (activeTool == "highlighter") 0.020f else 0.0040f,
                                        alpha = if (activeTool == "highlighter") 0.36f else 0.96f,
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom Controls: Ink Annotator + Zoom + Page Navigation
                Surface(color = colors.bgSurface) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .systemGestureExclusion()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!readOnly) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf(
                                    "pen" to "画笔",
                                    "highlighter" to "荧光笔",
                                    "eraser" to "橡皮",
                                ).forEach { (key, label) ->
                                    val selected = activeTool == key
                                    Surface(
                                        shape = RoundedCornerShape(RunNoteRadii.pill),
                                        color = if (selected) colors.accentSoft else colors.bgInset,
                                        border = BorderStroke(1.dp, if (selected) colors.accent else colors.borderSubtle),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                                            .clickable {
                                                activeTool = if (selected) "none" else key
                                            },
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) colors.accent else colors.textSecondary,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                        )
                                    }
                                }

                                Spacer(Modifier.width(4.dp))

                                TEXT_INK_PALETTE.forEach { c ->
                                    val selected = activeColor == c
                                    Box(
                                        modifier = Modifier
                                            .size(if (selected) 22.dp else 18.dp)
                                            .clip(CircleShape)
                                            .background(c)
                                            .then(if (selected) Modifier.border(2.dp, colors.bgSurface, CircleShape) else Modifier)
                                            .clickable {
                                                activeColor = c
                                                if (activeTool != "pen" && activeTool != "highlighter") {
                                                    activeTool = "pen"
                                                }
                                            },
                                    )
                                }

                                IconButton(
                                    enabled = currentPageStrokes.isNotEmpty(),
                                    onClick = {
                                        if (currentPageStrokes.isNotEmpty()) {
                                            currentPageStrokes.removeAt(currentPageStrokes.lastIndex)
                                            syncCurrentPageIntoMap(pageIdx)
                                            hasDirtyInk = true
                                        }
                                    },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                                        contentDescription = "撤销",
                                        tint = if (currentPageStrokes.isNotEmpty()) colors.textPrimary else colors.textMuted,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { switchToPage(pageIdx - 1) },
                                    enabled = pageIdx > 0,
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("上一页", style = MaterialTheme.typography.labelMedium)
                                }
                                Text(
                                    text = "${pageIdx + 1} / $pageCount",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textSecondary,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                                OutlinedButton(
                                    onClick = { switchToPage(pageIdx + 1) },
                                    enabled = pageIdx < pageCount - 1,
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("下一页", style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                IconButton(
                                    onClick = {
                                        val nextZ = (zoom - 0.25f).coerceIn(1f, 4f)
                                        zoom = nextZ
                                        if (nextZ <= 1.01f) pan = Offset.Zero
                                    },
                                    enabled = zoom > 1.01f,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.HorizontalRule,
                                        contentDescription = "缩小",
                                        tint = if (zoom > 1.01f) colors.textPrimary else colors.textMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Text(
                                    text = "${(zoom * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable {
                                            zoom = 1f
                                            pan = Offset.Zero
                                        }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                                IconButton(
                                    onClick = {
                                        zoom = (zoom + 0.25f).coerceIn(1f, 4f)
                                    },
                                    enabled = zoom < 3.99f,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = "放大",
                                        tint = if (zoom < 3.99f) colors.textPrimary else colors.textMuted,
                                        modifier = Modifier.size(16.dp),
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
