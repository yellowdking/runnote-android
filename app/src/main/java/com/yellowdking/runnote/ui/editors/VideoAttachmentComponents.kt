package com.yellowdking.runnote.ui.editors

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VideoAttachmentData
import com.yellowdking.runnote.data.VideoMarker
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.formatAudioDurationMs
import com.yellowdking.runnote.data.normalizeVoiceMode
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_INLINE_VIDEO_BYTES: Int = 120 * 1024 * 1024 // 120 MiB

internal fun importVideoAttachmentFromUri(
    context: Context,
    uri: Uri,
    vault: VaultManager,
): VideoAttachmentData {
    var displayName = ""
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val colIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (colIdx >= 0 && !c.isNull(colIdx)) {
                displayName = c.getString(colIdx).orEmpty().trim()
            }
        }
    }

    val rawMime = context.contentResolver.getType(uri)?.trim()?.lowercase().orEmpty()
    val normMime = when {
        rawMime.startsWith("video/") -> rawMime
        displayName.endsWith(".webm", ignoreCase = true) -> "video/webm"
        displayName.endsWith(".mov", ignoreCase = true) -> "video/quicktime"
        displayName.endsWith(".mkv", ignoreCase = true) -> "video/x-matroska"
        displayName.endsWith(".3gp", ignoreCase = true) -> "video/3gpp"
        else -> "video/mp4"
    }
    val ext = ParcelCodec.mimeToExt(normMime).takeIf { it != ".bin" } ?: ".mp4"
    val finalName = displayName.ifEmpty { "视频$ext" }

    val videoBytes = context.contentResolver.openInputStream(uri)?.use {
        readStreamBounded(it, MAX_INLINE_VIDEO_BYTES)
    } ?: error("视频体积超出上限")
    if (videoBytes.isEmpty()) error("视频内容为空")

    val tmpDir = File(context.cacheDir, "shared_media").apply { mkdirs() }
    val tmpVideo = File(tmpDir, "vid_probe_${System.nanoTime()}$ext")
    var durationMs = 0L
    var posterAid = ""

    try {
        tmpVideo.writeBytes(videoBytes)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(tmpVideo.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            val frameUs = if (durationMs > 0L) min(500_000L, durationMs * 250L) else 0L
            val rawFrame = retriever.getFrameAtTime(frameUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
            if (rawFrame != null) {
                val maxSide = max(rawFrame.width, rawFrame.height).coerceAtLeast(1)
                val scale = min(1.0f, 720f / maxSide.toFloat())
                val posterBmp = if (scale < 0.99f) {
                    Bitmap.createScaledBitmap(
                        rawFrame,
                        max(16, (rawFrame.width * scale).toInt()),
                        max(16, (rawFrame.height * scale).toInt()),
                        true,
                    ) ?: rawFrame
                } else {
                    rawFrame
                }
                val bos = ByteArrayOutputStream()
                if (posterBmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)) {
                    val jpgBytes = bos.toByteArray()
                    if (jpgBytes.isNotEmpty()) {
                        posterAid = vault.saveAsset(jpgBytes, "image/jpeg").first
                    }
                }
                if (posterBmp !== rawFrame) runCatching { posterBmp.recycle() }
                runCatching { rawFrame.recycle() }
            }
        } finally {
            runCatching { retriever.release() }
        }
    } catch (_: Throwable) {
        // Proceed even if poster/duration probe fails on exotic containers
    } finally {
        runCatching { tmpVideo.delete() }
    }

    val (videoAid, savedMime) = vault.saveAsset(videoBytes, normMime)
    val vidId = "vid-${UUID.randomUUID().toString().replace("-", "").take(10)}"
    return VideoAttachmentData(
        id = vidId,
        assetId = videoAid,
        posterAssetId = posterAid,
        fileName = finalName,
        mime = savedMime,
        durationMs = durationMs,
        sizeBytes = videoBytes.size.toLong(),
    )
}

@Composable
internal fun InlineVideoAttachmentCard(
    video: VideoAttachmentData,
    vault: VaultManager,
    voiceConfig: VoiceConfig = VoiceConfig(),
    readOnly: Boolean = false,
    onUpdateVideo: ((VideoAttachmentData) -> Unit)? = null,
    onRemoveVideo: (() -> Unit)? = null,
    onMessage: (String) -> Unit = {},
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val latestVideo by rememberUpdatedState(video)
    val latestOnUpdate by rememberUpdatedState(onUpdateVideo)

    val posterState = if (video.posterAssetId.isNotBlank()) {
        rememberVaultAssetState(assetId = video.posterAssetId, vault = vault, maxDim = 960)
    } else {
        VaultRenderedAssetState()
    }

    var showPlayerDialog by remember { mutableStateOf(false) }
    var initialSeekMs by remember { mutableLongStateOf(0L) }
    var showAddMarkerDialog by remember { mutableStateOf(false) }
    var markerTimeDraftMs by remember { mutableLongStateOf(0L) }
    var markerTextDraft by remember { mutableStateOf("") }
    var subtitleBusy by remember(video.id) { mutableStateOf(false) }

    fun openPlayerAt(seekMs: Long = 0L) {
        initialSeekMs = seekMs.coerceAtLeast(0L)
        showPlayerDialog = true
    }

    fun runExtractSubtitles() {
        if (subtitleBusy) return
        subtitleBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val (rawBytes, rawMime) = vault.getAssetBytes(latestVideo.assetId)
                    val effMime = rawMime.ifBlank { latestVideo.mime }
                    val mode = normalizeVoiceMode(voiceConfig.mode)
                    if (mode == RelayGateManager.MODE_OFFLINE || !voiceConfig.configured) {
                        OfflineAiEngine.transcribeAudio(
                            context = context,
                            audioBytes = rawBytes,
                            lang = "zh",
                            mime = effMime,
                        )
                    } else {
                        VoiceClient.transcribeBytes(
                            audioBytes = rawBytes,
                            mime = effMime,
                            config = voiceConfig,
                            lang = "zh",
                            context = context,
                        )
                    }
                }.getOrNull()
            }
            subtitleBusy = false
            if (result != null && result.ok && result.text.isNotBlank()) {
                val updated = latestVideo.copy(
                    transcript = result.text.trim(),
                    segments = result.segments,
                )
                latestOnUpdate?.invoke(updated)
                onMessage("已提取字幕")
            } else {
                onMessage(result?.error?.ifBlank { "未识别到语音内容" } ?: "字幕提取失败")
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // Poster Thumbnail & Play Overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(176.dp)
                    .background(Color(0xFF161A18))
                    .clickable { openPlayerAt(0L) },
                contentAlignment = Alignment.Center,
            ) {
                if (posterState.bitmap != null) {
                    Image(
                        bitmap = posterState.bitmap,
                        contentDescription = video.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.24f)),
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.62f),
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.85f)),
                    modifier = Modifier.size(52.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }

                if (video.durationMs > 0L) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = Color.Black.copy(alpha = 0.68f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp),
                    ) {
                        Text(
                            text = formatAudioDurationMs(video.durationMs),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                if (!readOnly && onRemoveVideo != null) {
                    IconButton(
                        onClick = onRemoveVideo,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "移除",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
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
                            color = colors.accentSoft,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Videocam,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "视频",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.accent,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = video.fileName.ifBlank { "视频" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sizeTxt = OfficeCodec.formatDocSize(video.sizeBytes)
                            if (sizeTxt.isNotEmpty()) {
                                Text(
                                    text = sizeTxt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                )
                            }
                        }
                    }

                    if (!readOnly && onUpdateVideo != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    markerTimeDraftMs = 0L
                                    markerTextDraft = ""
                                    showAddMarkerDialog = true
                                },
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.accent)
                                Spacer(Modifier.width(2.dp))
                                Text("打点", style = MaterialTheme.typography.labelSmall, color = colors.textPrimary, maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { runExtractSubtitles() },
                                enabled = !subtitleBusy,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                if (subtitleBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                } else {
                                    Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.accent)
                                    Spacer(Modifier.width(3.dp))
                                    Text("提取字幕", style = MaterialTheme.typography.labelSmall, color = colors.textPrimary, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                // Seekable Markers
                if (video.markers.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (mk in video.markers) {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = colors.amber.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                                    .clickable { openPlayerAt(mk.timeMs) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = formatAudioDurationMs(mk.timeMs),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.amber,
                                    )
                                    Text(
                                        text = mk.text,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                    )
                                    if (!readOnly && onUpdateVideo != null) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "删除",
                                            tint = colors.textMuted,
                                            modifier = Modifier
                                                .size(13.dp)
                                                .clickable {
                                                    val nextMarkers = latestVideo.markers.filterNot { it.id == mk.id }
                                                    onUpdateVideo(latestVideo.copy(markers = nextMarkers))
                                                },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Extracted Subtitles
                if (video.transcript.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("字幕", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
                                TextButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(video.transcript))
                                        onMessage("已复制")
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp),
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(12.dp), tint = colors.accent)
                                    Spacer(Modifier.width(3.dp))
                                    Text("复制", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                                }
                            }
                            Text(
                                text = video.transcript,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (video.segments.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    for (seg in video.segments.take(24)) {
                                        Surface(
                                            shape = RoundedCornerShape(RunNoteRadii.pill),
                                            color = colors.bgSurface,
                                            border = BorderStroke(1.dp, colors.borderSubtle),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                                .clickable { openPlayerAt(seg.startMs) },
                                        ) {
                                            val spkPrefix = if (seg.speaker.isNotBlank()) "${seg.speaker} · " else ""
                                            Text(
                                                text = "${formatAudioDurationMs(seg.startMs)} $spkPrefix${seg.text.take(12)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.textSecondary,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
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

    if (showAddMarkerDialog && onUpdateVideo != null) {
        VideoMarkerInputDialog(
            timestampMs = markerTimeDraftMs,
            initialText = markerTextDraft,
            onDismiss = { showAddMarkerDialog = false },
            onSave = { cleanText ->
                showAddMarkerDialog = false
                val newMarker = VideoMarker(
                    id = "vmk-${UUID.randomUUID().toString().replace("-", "").take(10)}",
                    timeMs = markerTimeDraftMs.coerceAtLeast(0L),
                    text = cleanText,
                )
                val nextMarkers = (latestVideo.markers + newMarker).sortedBy { it.timeMs }
                onUpdateVideo(latestVideo.copy(markers = nextMarkers))
            },
        )
    }

    if (showPlayerDialog) {
        VideoPlayerDialog(
            video = video,
            vault = vault,
            initialSeekMs = initialSeekMs,
            readOnly = readOnly || onUpdateVideo == null,
            subtitleBusy = subtitleBusy,
            onExtractSubtitles = { runExtractSubtitles() },
            onAddMarker = { posMs, text ->
                val newMarker = VideoMarker(
                    id = "vmk-${UUID.randomUUID().toString().replace("-", "").take(10)}",
                    timeMs = posMs.coerceAtLeast(0L),
                    text = text,
                )
                val nextMarkers = (latestVideo.markers + newMarker).sortedBy { it.timeMs }
                onUpdateVideo?.invoke(latestVideo.copy(markers = nextMarkers))
            },
            onDeleteMarker = { markerId ->
                val nextMarkers = latestVideo.markers.filterNot { it.id == markerId }
                onUpdateVideo?.invoke(latestVideo.copy(markers = nextMarkers))
            },
            onDismiss = { showPlayerDialog = false },
        )
    }
}

@Composable
private fun VideoMarkerInputDialog(
    timestampMs: Long,
    initialText: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    var draft by remember { mutableStateOf(initialText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.bgSurface,
        title = {
            SyncDialogWindowSecureFlag()
            Text("打点 · ${formatAudioDurationMs(timestampMs)}", color = colors.textPrimary)
        },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { Text("输入时间点内容…") },
                singleLine = true,
                shape = RoundedCornerShape(RunNoteRadii.sm),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = draft.trim()
                    if (clean.isNotEmpty()) onSave(clean)
                },
                enabled = draft.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.textSecondary)
            }
        },
    )
}

@Composable
private fun VideoPlayerDialog(
    video: VideoAttachmentData,
    vault: VaultManager,
    initialSeekMs: Long,
    readOnly: Boolean,
    subtitleBusy: Boolean,
    onExtractSubtitles: () -> Unit,
    onAddMarker: (Long, String) -> Unit,
    onDeleteMarker: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    var tempFile by remember(video.assetId) { mutableStateOf<File?>(null) }
    var loadError by remember(video.assetId) { mutableStateOf("") }
    var videoViewRef by remember { mutableStateOf<VideoView?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(initialSeekMs) }
    var totalDurMs by remember { mutableLongStateOf(video.durationMs.coerceAtLeast(1000L)) }
    var draggingSlider by remember { mutableStateOf(false) }
    var dragPosMs by remember { mutableFloatStateOf(0f) }
    var addingMarkerAtMs by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(video.assetId) {
        val prepared = withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, mime) = vault.getAssetBytes(video.assetId)
                val ext = ParcelCodec.mimeToExt(mime.ifBlank { video.mime }).takeIf { it != ".bin" } ?: ".mp4"
                val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
                val f = File(dir, "vplay_${video.assetId.take(12)}_${System.nanoTime()}$ext")
                f.writeBytes(bytes)
                f
            }
        }
        prepared.onSuccess { f ->
            tempFile = f
        }.onFailure { err ->
            loadError = err.message ?: "无法读取视频"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
            videoViewRef = null
            tempFile?.let { runCatching { it.delete() } }
        }
    }

    LaunchedEffect(isPlaying, videoViewRef) {
        while (isPlaying && videoViewRef != null) {
            val vv = videoViewRef
            if (vv != null) {
                val pos = runCatching { vv.currentPosition.toLong().coerceAtLeast(0L) }.getOrDefault(currentPosMs)
                val dur = runCatching { vv.duration.toLong() }.getOrDefault(0L)
                if (dur > 0L) totalDurMs = dur
                currentPosMs = pos.coerceAtMost(totalDurMs)
            }
            delay(150L)
        }
    }

    fun seekToMs(targetMs: Long, autoStart: Boolean = true) {
        val vv = videoViewRef ?: return
        val clamped = targetMs.coerceIn(0L, totalDurMs.coerceAtLeast(1L))
        currentPosMs = clamped
        runCatching {
            vv.seekTo(clamped.toInt())
            if (autoStart && !vv.isPlaying) {
                vv.start()
                isPlaying = true
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        SyncDialogWindowSecureFlag()
        Surface(
            shape = RoundedCornerShape(RunNoteRadii.modal),
            color = colors.bgSurface,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = video.fileName.ifBlank { "视频" },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = colors.textPrimary)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(RunNoteRadii.card))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    val readyFile = tempFile
                    when {
                        loadError.isNotEmpty() -> {
                            Text(loadError, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        }
                        readyFile == null -> {
                            CircularProgressIndicator(color = colors.accent)
                        }
                        else -> {
                            AndroidView(
                                factory = { ctx ->
                                    VideoView(ctx).apply {
                                        videoViewRef = this
                                        setVideoPath(readyFile.absolutePath)
                                        setOnPreparedListener { mp ->
                                            val dur = mp.duration.toLong()
                                            if (dur > 0L) totalDurMs = dur
                                            if (initialSeekMs > 0L) {
                                                seekTo(initialSeekMs.toInt())
                                                currentPosMs = initialSeekMs
                                            }
                                            start()
                                            isPlaying = true
                                        }
                                        setOnCompletionListener {
                                            isPlaying = false
                                            currentPosMs = totalDurMs
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }

                // Playback controls
                val safeMax = totalDurMs.coerceAtLeast(1000L)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = {
                            val vv = videoViewRef ?: return@IconButton
                            if (isPlaying) {
                                runCatching { vv.pause() }
                                isPlaying = false
                            } else {
                                if (currentPosMs >= totalDurMs - 150L) {
                                    runCatching { vv.seekTo(0) }
                                    currentPosMs = 0L
                                }
                                runCatching { vv.start() }
                                isPlaying = true
                            }
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(colors.accent),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = colors.onAccent,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Slider(
                        value = if (draggingSlider) dragPosMs else currentPosMs.toFloat().coerceIn(0f, safeMax.toFloat()),
                        onValueChange = {
                            draggingSlider = true
                            dragPosMs = it
                        },
                        onValueChangeFinished = {
                            val target = dragPosMs.toLong()
                            draggingSlider = false
                            seekToMs(target, autoStart = isPlaying)
                        },
                        valueRange = 0f..safeMax.toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = colors.border,
                        ),
                        modifier = Modifier.weight(1f),
                    )

                    Text(
                        text = "${formatAudioDurationMs(currentPosMs)} / ${formatAudioDurationMs(totalDurMs)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.textSecondary,
                    )
                }

                if (!readOnly) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                val pos = runCatching { videoViewRef?.currentPosition?.toLong() }.getOrNull() ?: currentPosMs
                                runCatching { videoViewRef?.pause() }
                                isPlaying = false
                                addingMarkerAtMs = pos.coerceAtLeast(0L)
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                            Spacer(Modifier.width(4.dp))
                            Text("打点", color = colors.textPrimary)
                        }
                        OutlinedButton(
                            onClick = onExtractSubtitles,
                            enabled = !subtitleBusy,
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (subtitleBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.accent)
                            } else {
                                Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                                Spacer(Modifier.width(4.dp))
                                Text("提取字幕", color = colors.textPrimary)
                            }
                        }
                    }
                }

                if (video.markers.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (mk in video.markers) {
                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.sm),
                                color = colors.bgInset,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(RunNoteRadii.sm))
                                    .clickable { seekToMs(mk.timeMs, autoStart = true) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = formatAudioDurationMs(mk.timeMs),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.amber,
                                    )
                                    Text(
                                        text = mk.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (!readOnly) {
                                        IconButton(
                                            onClick = { onDeleteMarker(mk.id) },
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Delete,
                                                contentDescription = "删除",
                                                tint = colors.textMuted,
                                                modifier = Modifier.size(14.dp),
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

    addingMarkerAtMs?.let { tsMs ->
        VideoMarkerInputDialog(
            timestampMs = tsMs,
            initialText = "",
            onDismiss = { addingMarkerAtMs = null },
            onSave = { clean ->
                addingMarkerAtMs = null
                onAddMarker(tsMs, clean)
            },
        )
    }
}
