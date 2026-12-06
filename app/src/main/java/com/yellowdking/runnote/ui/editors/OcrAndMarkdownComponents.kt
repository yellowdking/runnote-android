package com.yellowdking.runnote.ui.editors

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.MultiZoneRecognizeResult
import com.yellowdking.runnote.data.NormalizedQuad
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.PdfZonesConfig
import com.yellowdking.runnote.data.Point2D
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.computeLinearImageResizePercent
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.parseGfmTableCells
import com.yellowdking.runnote.data.parseGifMeta
import com.yellowdking.runnote.data.parseImageAltMeta
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min

internal val ASSET_URI_REGEX = Regex("""asset://([A-Za-z0-9_-]+)""")
internal val DATA_ASSET_REGEX = Regex("""data-asset-id=["']([A-Za-z0-9_-]+)["']""")

internal data class PerspectiveCropRequest(
    val requestId: Long,
    val rawBytes: ByteArray,
    val mime: String,
    val assetId: String? = null,
    val isCameraCapture: Boolean = false,
)

internal fun fitImageRectInStage(imgW: Int, imgH: Int, stageW: Float, stageH: Float): Rect {
    if (imgW <= 0 || imgH <= 0 || stageW <= 0f || stageH <= 0f) {
        return Rect(0f, 0f, stageW, stageH)
    }
    val scale = min(stageW / imgW.toFloat(), stageH / imgH.toFloat())
    val rw = imgW * scale
    val rh = imgH * scale
    val left = (stageW - rw) * 0.5f
    val top = (stageH - rh) * 0.5f
    return Rect(left, top, left + rw, top + rh)
}

internal fun bilinearQuadPoint(quad: NormalizedQuad, u: Double, v: Double): Point2D {
    val tl = quad.topLeft
    val tr = quad.topRight
    val br = quad.bottomRight
    val bl = quad.bottomLeft
    val x = (1 - u) * (1 - v) * tl.x + u * (1 - v) * tr.x + u * v * br.x + (1 - u) * v * bl.x
    val y = (1 - u) * (1 - v) * tl.y + u * (1 - v) * tr.y + u * v * br.y + (1 - u) * v * bl.y
    return Point2D(x, y)
}

internal data class TextEmbedItem(
    val assetId: String,
    val mime: String,
    val name: String,
)

internal data class OcrSourcePayload(
    val bytes: ByteArray,
    val mime: String,
    val assetId: String? = null,
)

internal data class OcrSheetSession(
    val sessionId: Long,
    val payloads: List<OcrSourcePayload>,
    val initialFormat: String,
    val initialTextResult: String? = null,
    val initialMarkdownResult: String? = null,
    val allLongImages: Boolean = false,
    val multiZones: MultiZoneRecognizeResult? = null,
    val zonesConfig: PdfZonesConfig? = null,
)

internal fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16_384)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/**
 * Decodes [bytes] safely within [maxDim] on its longest oriented edge using power-of-2 [inSampleSize]
 * plus EXIF orientation correction so ultra-tall screenshots (e.g. 16,384px) never exceed GL_MAX_TEXTURE_SIZE.
 */
fun decodeSampledImageBitmap(bytes: ByteArray, maxDim: Int): ImageBitmap? {
    if (bytes.isEmpty() || maxDim <= 0 || OcrClient.isPdfPayload(bytes, "")) return null
    return try {
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        val srcLong = max(srcW, srcH)
        var inSample = 1
        while (srcLong / (inSample * 2) >= maxDim) {
            inSample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = inSample }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null

        val rotated = OcrClient.isRotated90Or270(orientation)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }

        val orientedW = if (rotated) bmp.height else bmp.width
        val orientedH = if (rotated) bmp.width else bmp.height
        val orientedLong = max(orientedW, orientedH)
        if (orientedLong > maxDim) {
            val scale = maxDim.toFloat() / orientedLong.toFloat()
            matrix.postScale(scale, scale)
        }
        if (!matrix.isIdentity) {
            val transformed = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            if (transformed !== bmp) {
                bmp.recycle()
                bmp = transformed
            }
        }
        bmp.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OcrDualModeResultSheet(
    session: OcrSheetSession,
    ocrConfig: OcrConfig,
    voiceConfig: VoiceConfig = VoiceConfig(),
    primaryActionLabel: String,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onSaveIndexOnly: ((String, List<String>) -> Unit)? = null,
    onRectifySingleImage: ((OcrSourcePayload) -> Unit)? = null,
    onPrimaryAction: (String, List<String>) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    var showTranslateSheet by remember(session.sessionId) { mutableStateOf(false) }

    val zoneOptions = remember(session.sessionId) {
        val mz = session.multiZones
        val zc = session.zonesConfig
        if (mz == null || zc == null || zc.activeZoneCount < 2) {
            emptyList()
        } else {
            buildList {
                add("merged" to "合并")
                if (zc.main != null) add("main" to "正文")
                if (zc.header != null) add("header" to "页眉")
                if (zc.footer != null) add("footer" to "页脚")
            }
        }
    }

    val initialZoneKey = remember(session.sessionId) {
        if (zoneOptions.isNotEmpty()) {
            "merged"
        } else if (session.zonesConfig != null) {
            when {
                session.zonesConfig.main != null -> "main"
                session.zonesConfig.header != null -> "header"
                else -> "footer"
            }
        } else {
            "single"
        }
    }

    val multiCache = remember(session.sessionId) {
        mutableStateMapOf<String, String>().apply {
            session.multiZones?.let { mz ->
                put("merged:text", mz.merged.text)
                put("merged:markdown", mz.merged.markdown)
                put("main:text", mz.main.text)
                put("main:markdown", mz.main.markdown)
                put("header:text", mz.header.text)
                put("header:markdown", mz.header.markdown)
                put("footer:text", mz.footer.text)
                put("footer:markdown", mz.footer.markdown)
            }
        }
    }

    var selectedZone by remember(session.sessionId) { mutableStateOf(initialZoneKey) }
    var selectedMode by remember(session.sessionId) { mutableStateOf(session.initialFormat) }
    var cachedText by remember(session.sessionId) { mutableStateOf(session.initialTextResult) }
    var cachedMarkdown by remember(session.sessionId) { mutableStateOf(session.initialMarkdownResult) }
    var editableText by remember(session.sessionId) {
        mutableStateOf(
            if (session.multiZones != null) {
                multiCache["$initialZoneKey:${session.initialFormat}"].orEmpty()
            } else if (session.initialFormat == "markdown") {
                session.initialMarkdownResult.orEmpty()
            } else {
                session.initialTextResult.orEmpty()
            }
        )
    }
    var switchingBusy by remember(session.sessionId) { mutableStateOf(false) }
    var inlineError by remember(session.sessionId) { mutableStateOf("") }

    val assetIds = remember(session.sessionId) {
        session.payloads.mapNotNull { it.assetId }
    }

    val singleImagePayload = remember(session.sessionId) {
        session.payloads.singleOrNull()?.takeIf { !OcrClient.isPdfPayload(it.bytes, it.mime) }
    }

    fun selectZone(nextZone: String) {
        if (nextZone == selectedZone || session.multiZones == null) return
        multiCache["$selectedZone:$selectedMode"] = editableText
        selectedZone = nextZone
        editableText = multiCache["$nextZone:$selectedMode"].orEmpty()
    }

    fun selectMode(nextMode: String) {
        if (nextMode == selectedMode || switchingBusy) return
        if (session.multiZones != null) {
            multiCache["$selectedZone:$selectedMode"] = editableText
            selectedMode = nextMode
            editableText = multiCache["$selectedZone:$nextMode"].orEmpty()
            return
        }
        if (selectedMode == "markdown") {
            cachedMarkdown = editableText
        } else {
            cachedText = editableText
        }
        selectedMode = nextMode
        inlineError = ""

        val hit = if (nextMode == "markdown") cachedMarkdown else cachedText
        if (hit != null) {
            editableText = hit
            return
        }
        if (nextMode == "markdown" && session.allLongImages) {
            val fallback = cachedText.orEmpty()
            cachedMarkdown = fallback
            editableText = fallback
            return
        }
        switchingBusy = true
        scope.launch {
            val parts = mutableListOf<String>()
            var lastErr = ""
            withContext(Dispatchers.IO) {
                for (item in session.payloads) {
                    val reqFmt = if (nextMode == "markdown" && OcrClient.isLongScreenshot(item.bytes)) {
                        "text"
                    } else {
                        nextMode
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
                        parts.add(res.text.trim())
                    } else if (res.error.isNotBlank()) {
                        lastErr = res.error
                    }
                }
            }
            switchingBusy = false
            if (parts.isNotEmpty()) {
                val joined = parts.joinToString("\n\n")
                if (nextMode == "markdown") {
                    cachedMarkdown = joined
                } else {
                    cachedText = joined
                }
                if (selectedMode == nextMode) {
                    editableText = joined
                }
            } else {
                inlineError = lastErr.ifBlank { "未识别到文字" }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.bgSurface,
        shape = RoundedCornerShape(topStart = RunNoteRadii.modal, topEnd = RunNoteRadii.modal),
    ) {
        com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("识图结果", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (editableText.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = colors.bgInset,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable(enabled = !switchingBusy) {
                                    showTranslateSheet = true
                                },
                        ) {
                            Text(
                                text = "翻译",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    if (onRectifySingleImage != null && singleImagePayload != null && session.multiZones == null) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            color = colors.bgInset,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable(enabled = !switchingBusy) {
                                    onRectifySingleImage(singleImagePayload)
                                },
                        ) {
                            Text(
                                text = "区域矫正",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    PillToggleGroup(
                        options = listOf("text" to "文本", "markdown" to "表格"),
                        selectedKey = selectedMode,
                        onSelect = { selectMode(it) },
                        modifier = Modifier.width(124.dp),
                    )
                }
            }

            if (zoneOptions.isNotEmpty()) {
                PillToggleGroup(
                    options = zoneOptions,
                    selectedKey = selectedZone,
                    onSelect = { selectZone(it) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (switchingBusy) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.5.dp,
                        color = colors.accent,
                    )
                }
            } else {
                OutlinedTextField(
                    value = editableText,
                    onValueChange = { editableText = it },
                    minLines = 4,
                    maxLines = 10,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (inlineError.isNotEmpty()) {
                Text(
                    text = inlineError,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.danger,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { onCopy(editableText) },
                    enabled = !switchingBusy && editableText.isNotBlank(),
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(42.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "复制",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onSaveIndexOnly != null) {
                    OutlinedButton(
                        onClick = { onSaveIndexOnly(editableText.trim(), assetIds) },
                        enabled = !switchingBusy && editableText.isNotBlank(),
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.weight(1f).height(42.dp),
                    ) {
                        Text(
                            text = "仅存索引",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Button(
                    onClick = { onPrimaryAction(editableText.trim(), assetIds) },
                    enabled = !switchingBusy && editableText.isNotBlank(),
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                    modifier = Modifier.weight(1f).height(42.dp),
                ) {
                    Text(
                        text = primaryActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (showTranslateSheet) {
        TranslateTextSheet(
            initialText = editableText,
            voiceConfig = voiceConfig,
            primaryActionLabel = "替换结果",
            secondaryActionLabel = "追加下方",
            onDismiss = { showTranslateSheet = false },
            onPrimaryAction = { translated ->
                editableText = translated
                showTranslateSheet = false
            },
            onSecondaryAction = { translated ->
                editableText = if (editableText.isBlank()) translated else "${editableText.trimEnd()}\n\n$translated"
                showTranslateSheet = false
            },
        )
    }
}

private val PREVIEW_INLINE_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_INLINE_VOICE_REGEX = Regex("""!\[([^\]]*)\]\(voice://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_INLINE_DOC_REGEX = Regex("""!\[([^\]]*)\]\(doc://([A-Za-z0-9_-]+)\)""")
private val PREVIEW_ORDERED_LIST_REGEX = Regex("""^(\d+)\.\s+(.*)$""")
private val PREVIEW_HR_LINE_REGEX = Regex("""^(-{3,}|\*{3,}|_{3,})\s*$""")
private val PREVIEW_HEADING_BREAK_REGEX = Regex("""^#{1,3}\s+.*$""")

private fun displayCellWeight(text: String): Int {
    var total = 0
    for (ch in text) {
        total += if (ch.code > 0x7F) 2 else 1
    }
    return total
}

@Composable
private fun GfmTablePreviewBlock(
    headers: List<String>,
    rows: List<List<String>>,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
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
                        Text(
                            text = parseInlineMarkdown(headers[c], accent, codeBg, highlightBg),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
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
                            Text(
                                text = parseInlineMarkdown(r.getOrElse(c) { "" }, accent, codeBg, highlightBg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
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
internal fun MarkdownPreviewView(
    markdown: String,
    vault: VaultManager,
    onPreviewAsset: (String) -> Unit,
    onToggleTodoLine: (Int) -> Unit,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    voiceClips: List<VoiceClipData> = emptyList(),
    docAttachments: List<DocAttachmentData> = emptyList(),
    onUpdateDoc: ((DocAttachmentData) -> Unit)? = null,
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
                    )
                } else {
                    Text(
                        text = parseInlineMarkdown(rawLine.trimEnd(), colors.accent, colors.bgInset, highlightBg),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary,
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
                val lineIdx = idx
                val voiceMatches = PREVIEW_INLINE_VOICE_REGEX.findAll(trimmed).toList()
                val docMatches = PREVIEW_INLINE_DOC_REGEX.findAll(trimmed).toList()
                val imgMatches = PREVIEW_INLINE_IMAGE_REGEX.findAll(trimmed).toList()
                val textWithoutImages = if (imgMatches.isNotEmpty() || voiceMatches.isNotEmpty() || docMatches.isNotEmpty()) {
                    PREVIEW_INLINE_DOC_REGEX.replace(
                        PREVIEW_INLINE_VOICE_REGEX.replace(
                            PREVIEW_INLINE_IMAGE_REGEX.replace(trimmed, ""),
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
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.xs))
                                .then(if (!readOnly) Modifier.clickable { onToggleTodoLine(lineIdx) } else Modifier)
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
                                PREVIEW_INLINE_IMAGE_REGEX.replace(rawLine, "").trimEnd(),
                                colors.accent,
                                colors.bgInset,
                                highlightBg,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textPrimary,
                        )
                    }
                }

                if (textWithoutImages.isEmpty() && imgMatches.size == 1 && idx + 1 < lines.size) {
                    val onlyMatch = imgMatches[0]
                    val (_, imgW, imgWrap) = parseImageAltMeta(onlyMatch.groupValues[1])
                    val onlyAid = onlyMatch.groupValues[2]
                    val nextRaw = lines[idx + 1].trim()
                    if (
                        onlyAid.isNotBlank() &&
                        (imgWrap == "left" || imgWrap == "right") &&
                        nextRaw.isNotEmpty() &&
                        !nextRaw.startsWith("```") &&
                        !PREVIEW_HR_LINE_REGEX.matches(nextRaw) &&
                        !PREVIEW_INLINE_IMAGE_REGEX.containsMatchIn(nextRaw) &&
                        !(idx + 2 < lines.size && isGfmTableSeparator(lines[idx + 2]))
                    ) {
                        val imgFrac = (imgW.coerceIn(20, 65)) / 100f
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            if (imgWrap == "left") {
                                InlineAssetImageBlock(
                                    assetId = onlyAid,
                                    vault = vault,
                                    onClick = { onPreviewAsset(onlyAid) },
                                    widthFraction = imgFrac,
                                )
                                Text(
                                    text = parseInlineMarkdown(nextRaw, colors.accent, colors.bgInset, highlightBg),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Text(
                                    text = parseInlineMarkdown(nextRaw, colors.accent, colors.bgInset, highlightBg),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                InlineAssetImageBlock(
                                    assetId = onlyAid,
                                    vault = vault,
                                    onClick = { onPreviewAsset(onlyAid) },
                                    widthFraction = imgFrac,
                                )
                            }
                        }
                        idx += 2
                        continue
                    }
                }

                for (match in imgMatches) {
                    val (_, imgW, _) = parseImageAltMeta(match.groupValues[1])
                    val assetId = match.groupValues[2]
                    if (assetId.isNotBlank()) {
                        InlineAssetImageBlock(
                            assetId = assetId,
                            vault = vault,
                            onClick = { onPreviewAsset(assetId) },
                            widthFraction = (imgW.coerceIn(20, 100)) / 100f,
                        )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EmbedPickerThumb(
    index: Int,
    assetId: String,
    vault: VaultManager,
    onClick: () -> Unit,
    onRectify: (() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(assetId) { mutableStateOf<ImageBitmap?>(null) }
    var showMenu by remember { mutableStateOf(false) }

    LaunchedEffect(assetId) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = vault.getAssetBytes(assetId)
                decodeSampledImageBitmap(bytes, maxDim = 512)
            }.getOrNull()
        }
    }

    Box {
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.card),
            color = colors.bgInset,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .size(width = 112.dp, height = 96.dp)
                .clip(RoundedCornerShape(RunNoteRadii.card))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (onRectify != null) { { showMenu = true } } else null,
                ),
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
        if (onRectify != null) {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                DropdownMenuItem(
                    text = { Text("区域矫正") },
                    onClick = {
                        showMenu = false
                        onRectify()
                    },
                )
                DropdownMenuItem(
                    text = { Text("识图") },
                    onClick = {
                        showMenu = false
                        onClick()
                    },
                )
            }
        }
    }
}

internal data class VaultRenderedAssetState(
    val bitmap: ImageBitmap? = null,
    val rawBytes: ByteArray? = null,
    val mime: String = "image/png",
    val isAnimatedGif: Boolean = false,
)

@Suppress("DEPRECATION")
@Composable
internal fun rememberVaultAssetState(
    assetId: String,
    vault: VaultManager,
    maxDim: Int,
): VaultRenderedAssetState {
    var state by remember(assetId) { mutableStateOf(VaultRenderedAssetState()) }

    LaunchedEffect(assetId) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, mime) = vault.getAssetBytes(assetId)
                val gifMeta = parseGifMeta(bytes)
                val firstBmp = decodeSampledImageBitmap(bytes, maxDim = maxDim)
                Triple(bytes to mime, gifMeta, firstBmp)
            }.getOrNull()
        } ?: return@LaunchedEffect

        val (bytesAndMime, gifMeta, firstBmp) = loaded
        val (bytes, mime) = bytesAndMime
        val effMime = if (gifMeta.isGif) "image/gif" else mime
        state = VaultRenderedAssetState(
            bitmap = firstBmp,
            rawBytes = bytes,
            mime = effMime,
            isAnimatedGif = gifMeta.isAnimated,
        )
        if (!gifMeta.isAnimated) return@LaunchedEffect

        val movie = withContext(Dispatchers.Default) {
            runCatching { android.graphics.Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        } ?: return@LaunchedEffect
        val mw = movie.width()
        val mh = movie.height()
        if (mw <= 0 || mh <= 0) return@LaunchedEffect

        val animCap = min(maxDim, 840)
        val scale = min(1f, animCap.toFloat() / max(mw, mh).toFloat())
        val cw = max(2, (mw * scale).toInt())
        val ch = max(2, (mh * scale).toInt())
        val buf0 = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val buf1 = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val canvas0 = android.graphics.Canvas(buf0)
        val canvas1 = android.graphics.Canvas(buf1)
        val durMs = max(if (movie.duration() > 0) movie.duration() else gifMeta.totalDurationMs, 400)
        val startMs = SystemClock.uptimeMillis()
        var useSecond = false

        while (isActive) {
            val relMs = ((SystemClock.uptimeMillis() - startMs) % durMs.toLong()).toInt()
            val nextBmp = withContext(Dispatchers.Default) {
                val targetBuf = if (useSecond) buf1 else buf0
                val targetCanvas = if (useSecond) canvas1 else canvas0
                targetBuf.eraseColor(android.graphics.Color.TRANSPARENT)
                targetCanvas.save()
                targetCanvas.scale(scale, scale)
                movie.setTime(relMs)
                movie.draw(targetCanvas, 0f, 0f)
                targetCanvas.restore()
                targetBuf.asImageBitmap()
            }
            useSecond = !useSecond
            state = state.copy(bitmap = nextBmp)
            delay(80L)
        }
    }
    return state
}

@Composable
internal fun InlineAssetImageBlock(
    assetId: String,
    vault: VaultManager,
    onClick: () -> Unit,
    widthFraction: Float = 1f,
) {
    val colors = RunNoteTheme.colors
    val assetState = rememberVaultAssetState(assetId = assetId, vault = vault, maxDim = 2048)
    val bitmap = assetState.bitmap

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgInset,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth(widthFraction.coerceIn(0.20f, 1f))
            .heightIn(min = 72.dp, max = 680.dp)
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
                    .height(110.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("图片", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
        }
    }
}

@Composable
internal fun EditorInlineImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    widthPercent: Int = 100,
    wrapMode: String = "none",
    fillContainerWidth: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRectify: () -> Unit,
    onRemove: () -> Unit,
    onResizeChange: ((Int) -> Unit)? = null,
    onWrapChange: ((String) -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val assetState = rememberVaultAssetState(assetId = assetId, vault = vault, maxDim = 2048)
    val bitmap = assetState.bitmap
    var cardWidthPx by remember { mutableFloatStateOf(0f) }
    var handleWinX by remember { mutableFloatStateOf(0f) }
    var draggingResize by remember { mutableStateOf(false) }
    var dragStartPointerWinX by remember { mutableFloatStateOf(0f) }
    var dragStartFullWidthPx by remember { mutableFloatStateOf(960f) }
    var dragStartPct by remember { mutableStateOf(widthPercent) }
    val latestWidthPct by rememberUpdatedState(widthPercent)
    val latestOnResize by rememberUpdatedState(onResizeChange)

    val effFraction = if (fillContainerWidth) 1f else (widthPercent.coerceIn(20, 100) / 100f)

    Column(
        modifier = Modifier.fillMaxWidth(effFraction),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.card),
            color = colors.bgInset,
            border = BorderStroke(if (draggingResize) 1.5.dp else 1.dp, if (draggingResize) colors.accent else colors.borderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { cardWidthPx = it.width.toFloat() }
                .clip(RoundedCornerShape(RunNoteRadii.card))
                .clickable(onClick = onPreview),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp, max = 680.dp),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.Center),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("图片", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                    }
                }

                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(colors.bgSurface.copy(alpha = 0.88f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "移除图片",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }

                if (draggingResize) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgSurface.copy(alpha = 0.92f),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text(
                            text = "${widthPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                if (onResizeChange != null) {
                    val handleAlign = if (wrapMode == "right") Alignment.BottomStart else Alignment.BottomEnd
                    Box(
                        modifier = Modifier
                            .align(handleAlign)
                            .padding(6.dp)
                            .size(26.dp)
                            .onGloballyPositioned { coords ->
                                handleWinX = coords.positionInWindow().x
                            }
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.accent.copy(alpha = 0.9f))
                            .pointerInput(wrapMode) {
                                detectHorizontalDragGestures(
                                    onDragStart = { startOffset ->
                                        val isWrapped = wrapMode == "left" || wrapMode == "right"
                                        val effectiveStart = latestWidthPct.coerceIn(20, if (isWrapped) 65 else 100)
                                        draggingResize = true
                                        dragStartPct = effectiveStart
                                        dragStartPointerWinX = handleWinX + startOffset.x
                                        dragStartFullWidthPx = if (cardWidthPx > 40f) {
                                            (cardWidthPx / (effectiveStart / 100f)).coerceAtLeast(280f)
                                        } else {
                                            960f
                                        }
                                    },
                                    onDragEnd = { draggingResize = false },
                                    onDragCancel = { draggingResize = false },
                                    onHorizontalDrag = { change, _ ->
                                        change.consume()
                                        val totalDeltaWinX = (handleWinX + change.position.x) - dragStartPointerWinX
                                        val nextPct = computeLinearImageResizePercent(
                                            startPct = dragStartPct,
                                            totalDeltaWinPx = totalDeltaWinX,
                                            frozenFullWidthPx = dragStartFullWidthPx,
                                            wrapMode = wrapMode,
                                        )
                                        latestOnResize?.invoke(nextPct)
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("↔", color = colors.onAccent, fontSize = androidx.compose.ui.unit.TextUnit.Unspecified, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onWrapChange != null) {
                listOf("none" to "不环绕", "left" to "左环绕", "right" to "右环绕").forEach { (key, lbl) ->
                    val active = wrapMode == key
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = if (active) colors.accentSoft else colors.bgSurface,
                        border = BorderStroke(1.dp, if (active) colors.accent else colors.borderSubtle),
                        modifier = Modifier
                            .clip(RoundedCornerShape(RunNoteRadii.pill))
                            .clickable { onWrapChange(key) },
                    ) {
                        Text(
                            text = lbl,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) colors.accent else colors.textSecondary,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (onMoveUp != null && canMoveUp) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(onClick = onMoveUp),
                ) {
                    Text("上移", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            if (onMoveDown != null && canMoveDown) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(onClick = onMoveDown),
                ) {
                    Text("下移", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }

            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(enabled = !ocrBusy, onClick = onOcr),
            ) {
                Text(
                    text = if (ocrBusy) "识别中" else "识图",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            if (!assetState.isAnimatedGif) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    color = colors.bgSurface,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.clip(RoundedCornerShape(RunNoteRadii.pill)).clickable(enabled = !ocrBusy, onClick = onRectify),
                ) {
                    Text(
                        text = "区域矫正",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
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
        com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag()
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
                            val esc = { s: String -> s.replace("\n", " ").trim().replace("|", "\\|") }
                            val hdr = "| " + grid.first().joinToString(" | ") { esc(it) } + " |"
                            val sep = "| " + List(colCount) { "---" }.joinToString(" | ") + " |"
                            val body = grid.drop(1).map { r -> "| " + r.joinToString(" | ") { esc(it) } + " |" }
                            onConfirm((listOf(hdr, sep) + body).joinToString("\n"))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EmbedImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRectify: (() -> Unit)? = null,
    onRemove: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var bitmap by remember(assetId) { mutableStateOf<ImageBitmap?>(null) }
    var showMenu by remember { mutableStateOf(false) }

    LaunchedEffect(assetId) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = vault.getAssetBytes(assetId)
                decodeSampledImageBitmap(bytes, maxDim = 512)
            }.getOrNull()
        }
    }

    Box {
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.card),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .size(width = 148.dp, height = 116.dp)
                .clip(RoundedCornerShape(RunNoteRadii.card))
                .combinedClickable(
                    onClick = onPreview,
                    onLongClick = if (onRectify != null) { { showMenu = true } } else null,
                ),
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

        if (onRectify != null) {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                DropdownMenuItem(
                    text = { Text("区域矫正") },
                    onClick = {
                        showMenu = false
                        onRectify()
                    },
                )
                DropdownMenuItem(
                    text = { Text("识图") },
                    onClick = {
                        showMenu = false
                        onOcr()
                    },
                )
            }
        }
    }
}

@Composable
internal fun FullscreenImagePreviewDialog(
    item: TextEmbedItem,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onRectify: ((ByteArray, String) -> Unit)? = null,
    onMessage: (String) -> Unit,
    useActivityOverlay: Boolean = true,
) {
    val host = LocalFullscreenOverlayHost.current
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnRectify by rememberUpdatedState(onRectify)
    val latestOnMessage by rememberUpdatedState(onMessage)

    if (useActivityOverlay && host != null) {
        FullscreenOverlayPortal(key = "image_preview_${item.assetId}") {
            BackHandler { latestOnDismiss() }
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color.Black.copy(alpha = 0.94f),
            ) {
                FullscreenImagePreviewBody(
                    item = item,
                    vault = vault,
                    onDismiss = { latestOnDismiss() },
                    onRectify = latestOnRectify,
                    onMessage = { latestOnMessage(it) },
                )
            }
        }
    } else {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            ConfigureEdgeToEdgeDialogWindow()
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color.Black.copy(alpha = 0.94f),
            ) {
                FullscreenImagePreviewBody(
                    item = item,
                    vault = vault,
                    onDismiss = onDismiss,
                    onRectify = onRectify,
                    onMessage = onMessage,
                )
            }
        }
    }
}

@Composable
private fun FullscreenImagePreviewBody(
    item: TextEmbedItem,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onRectify: ((ByteArray, String) -> Unit)?,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val assetState = rememberVaultAssetState(assetId = item.assetId, vault = vault, maxDim = 4096)
    val bitmap = assetState.bitmap
    val rawBytes = assetState.rawBytes
    val rawMime = assetState.mime
    var scale by remember(item.assetId) { mutableFloatStateOf(1f) }
    var offset by remember(item.assetId) { mutableStateOf(Offset.Zero) }
    var stageSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onSizeChanged { stageSize = it }
            .pointerInput(item.assetId) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    if (nextScale > 1f && stageSize.width > 0 && stageSize.height > 0) {
                        val maxX = stageSize.width * (nextScale - 1f) * 0.5f
                        val maxY = stageSize.height * (nextScale - 1f) * 0.5f
                        offset = Offset(
                            x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                            y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                        )
                    } else {
                        offset = Offset.Zero
                    }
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
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRectify != null && rawBytes != null && !assetState.isAnimatedGif) {
                    TextButton(
                        onClick = {
                            val b = rawBytes ?: return@TextButton
                            onRectify(b, rawMime)
                        },
                    ) {
                        Text("区域矫正", color = Color.White)
                    }
                }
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
                    val ext = when {
                        rawMime.contains("gif", ignoreCase = true) -> "gif"
                        rawMime.contains("jpeg", ignoreCase = true) || rawMime.contains("jpg", ignoreCase = true) -> "jpg"
                        rawMime.contains("webp", ignoreCase = true) -> "webp"
                        else -> "png"
                    }
                    shareBytesAsFile(context, bytes, rawMime, "runnote_${item.assetId.take(8)}.$ext")
                }) {
                    Icon(Icons.Rounded.Share, contentDescription = "分享", tint = Color.White)
                }
            }
        }
    }
}

private fun saveImageToGallery(context: Context, bytes: ByteArray, mime: String, name: String): Boolean {
    return runCatching {
        val ext = when {
            mime.contains("gif", ignoreCase = true) -> "gif"
            mime.contains("jpeg", ignoreCase = true) || mime.contains("jpg", ignoreCase = true) -> "jpg"
            else -> "png"
        }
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

@Composable
internal fun FormatLabelButton(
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
internal fun FormatIconButton(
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
internal fun LinkedDiagramsSection(
    diagrams: List<LinkedDiagramEmbed>,
    vault: VaultManager,
    editable: Boolean,
    onOpenDiagram: (String) -> Unit,
    onRemoveDiagram: (LinkedDiagramEmbed) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (diagrams.isEmpty()) return
    val colors = RunNoteTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "关联图示 (${diagrams.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.textSecondary,
        )
        for (emb in diagrams) {
            val typeLabel = when (emb.type) {
                "topology" -> "网络拓扑"
                "mindmap" -> "思维导图"
                else -> "涂鸦画板"
            }
            var snapBitmap by remember(emb.assetId) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(emb.assetId) {
                if (emb.assetId.isNotEmpty()) {
                    snapBitmap = withContext(Dispatchers.IO) {
                        runCatching {
                            val (bytes, _) = vault.getAssetBytes(emb.assetId)
                            decodeSampledImageBitmap(bytes, maxDim = 960)
                        }.getOrNull()
                    }
                } else {
                    snapBitmap = null
                }
            }
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.md),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(RunNoteRadii.md))
                    .clickable { onOpenDiagram(emb.sourceNoteId) },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (snapBitmap != null) {
                        Image(
                            bitmap = snapBitmap!!,
                            contentDescription = emb.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(148.dp)
                                .background(colors.bgInset),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(84.dp)
                                .background(colors.bgInset),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = typeLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = colors.accent.copy(alpha = 0.12f),
                            ) {
                                Text(
                                    text = typeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            Text(
                                text = emb.title.ifBlank { typeLabel },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (editable) {
                            IconButton(
                                onClick = { onRemoveDiagram(emb) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "移除",
                                    tint = colors.textMuted,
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

internal fun parseAllEmbeds(content: JsonObject, markdown: String): List<TextEmbedItem> {
    val result = LinkedHashMap<String, TextEmbedItem>()
    val arr = content["embeds"] as? JsonArray
    if (arr != null) {
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val srcNoteId = obj["sourceNoteId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (srcNoteId.isNotEmpty() && !srcNoteId.equals("undefined", ignoreCase = true)) {
                continue
            }
            val id = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: continue
            if (id.isEmpty()) continue
            val mime = obj["mime"]?.jsonPrimitive?.contentOrNull ?: "image/png"
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "image"
            result[id] = TextEmbedItem(id, mime, name)
        }
    }
    val html = content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
    for (match in ASSET_URI_REGEX.findAll("$markdown\n$html")) {
        val id = match.groupValues[1].lowercase()
        if (id.isNotBlank() && !result.containsKey(id)) {
            result[id] = TextEmbedItem(id, "image/png", "image")
        }
    }
    for (match in DATA_ASSET_REGEX.findAll(html)) {
        val id = match.groupValues[1].lowercase()
        if (id.isNotBlank() && !result.containsKey(id)) {
            result[id] = TextEmbedItem(id, "image/png", "image")
        }
    }
    return result.values.toList()
}
