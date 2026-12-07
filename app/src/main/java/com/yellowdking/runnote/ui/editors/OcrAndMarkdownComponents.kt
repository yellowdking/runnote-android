package com.yellowdking.runnote.ui.editors

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.MultiZoneRecognizeResult
import com.yellowdking.runnote.data.NormalizedQuad
import com.yellowdking.runnote.data.OcrClient
import com.yellowdking.runnote.data.OcrConfig
import com.yellowdking.runnote.data.OcrRecognizeResult
import com.yellowdking.runnote.data.PdfZonesConfig
import com.yellowdking.runnote.data.Point2D
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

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
    val out = ByteArrayOutputStream()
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
                    val reqFmt = when {
                        nextMode == "markdown" && OcrClient.isLongScreenshot(item.bytes) -> "text"
                        nextMode == "markdown" && !OcrClient.isPdfPayload(item.bytes, item.mime) -> "table"
                        else -> nextMode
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
        SyncDialogWindowSecureFlag()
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
                        options = listOf("text" to "文本", "markdown" to "识表"),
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EmbedPickerThumb(
    index: Int,
    assetId: String,
    vault: VaultManager,
    onClick: () -> Unit,
    onRectify: (() -> Unit)? = null,
    onRecognizeTable: (() -> Unit)? = null,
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
                    onLongClick = if (onRectify != null || onRecognizeTable != null) { { showMenu = true } } else null,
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
        if (onRectify != null || onRecognizeTable != null) {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                if (onRecognizeTable != null) {
                    DropdownMenuItem(
                        text = { Text("识表") },
                        onClick = {
                            showMenu = false
                            onRecognizeTable()
                        },
                    )
                }
                if (onRectify != null) {
                    DropdownMenuItem(
                        text = { Text("区域矫正") },
                        onClick = {
                            showMenu = false
                            onRectify()
                        },
                    )
                }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EmbedImageCard(
    assetId: String,
    vault: VaultManager,
    ocrBusy: Boolean,
    onPreview: () -> Unit,
    onOcr: () -> Unit,
    onRectify: (() -> Unit)? = null,
    onRecognizeTable: (() -> Unit)? = null,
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

        if (onRectify != null || onRecognizeTable != null) {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                if (onRecognizeTable != null) {
                    DropdownMenuItem(
                        text = { Text("识表") },
                        onClick = {
                            showMenu = false
                            onRecognizeTable()
                        },
                    )
                }
                if (onRectify != null) {
                    DropdownMenuItem(
                        text = { Text("区域矫正") },
                        onClick = {
                            showMenu = false
                            onRectify()
                        },
                    )
                }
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
    icon: ImageVector,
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
