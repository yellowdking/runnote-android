package com.yellowdking.runnote.ui.editors

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.offline.OfflineVoicePlusEngine
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.data.DEFAULT_VOICE_PORT
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.ParsedVoiceEndpoint
import com.yellowdking.runnote.data.SUPPORTED_TRANSLATE_LANGS
import com.yellowdking.runnote.data.TranscriptSegment
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VoiceAnnotation
import com.yellowdking.runnote.data.VoiceClient
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.VoiceConfig
import com.yellowdking.runnote.data.VoiceSegment
import com.yellowdking.runnote.data.VoiceTranslation
import com.yellowdking.runnote.data.encodeVoiceNoteContent
import com.yellowdking.runnote.data.formatAudioDurationMs
import com.yellowdking.runnote.data.normalizeVoiceMode
import com.yellowdking.runnote.data.parseVoiceNoteContent
import com.yellowdking.runnote.data.utcNowIso
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.ui.components.PillToggleGroup
import com.yellowdking.runnote.ui.components.RelayModeSelectorCard
import com.yellowdking.runnote.ui.theme.LocalNotifyUserActivity
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val MAX_RECORD_SEGMENT_MS = 10L * 60L * 1000L // 10 minutes per encrypted .m4a segment
private val PLAYBACK_SPEEDS = listOf(1.0f, 1.25f, 1.5f, 2.0f)

private fun createPlatformMediaRecorder(context: Context): MediaRecorder {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }
}

internal fun probeAudioDurationMs(file: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()
            ?.coerceAtLeast(0L)
            ?: 0L
    } catch (_: Throwable) {
        0L
    } finally {
        runCatching { retriever.release() }
    }
}

private class SegmentedRecorderController(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var chunkStartedElapsedMs: Long = 0L
    private var accumulatedChunkMs: Long = 0L
    var isRecording: Boolean = false
        private set
    var isPaused: Boolean = false
        private set

    fun startNewChunk(): Boolean {
        releaseQuietly()
        val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
        val out = File(dir, "rec_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.m4a")
        return try {
            val mr = createPlatformMediaRecorder(context).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000)
                setAudioChannels(1)
                setAudioEncodingBitRate(32_000)
                setOutputFile(out.absolutePath)
                prepare()
                start()
            }
            recorder = mr
            currentFile = out
            chunkStartedElapsedMs = SystemClock.elapsedRealtime()
            accumulatedChunkMs = 0L
            isRecording = true
            isPaused = false
            true
        } catch (_: Throwable) {
            runCatching { out.delete() }
            releaseQuietly()
            false
        }
    }

    fun pauseRecording(): Boolean {
        val mr = recorder ?: return false
        if (!isRecording || isPaused) return false
        return try {
            mr.pause()
            accumulatedChunkMs += (SystemClock.elapsedRealtime() - chunkStartedElapsedMs).coerceAtLeast(0L)
            isPaused = true
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun resumeRecording(): Boolean {
        val mr = recorder ?: return false
        if (!isRecording || !isPaused) return false
        return try {
            mr.resume()
            chunkStartedElapsedMs = SystemClock.elapsedRealtime()
            isPaused = false
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun currentChunkElapsedMs(): Long {
        if (!isRecording) return 0L
        return if (isPaused) {
            accumulatedChunkMs
        } else {
            accumulatedChunkMs + (SystemClock.elapsedRealtime() - chunkStartedElapsedMs).coerceAtLeast(0L)
        }
    }

    fun finishCurrentChunk(): Pair<File, Long>? {
        val mr = recorder
        val file = currentFile
        val elapsed = currentChunkElapsedMs()
        recorder = null
        currentFile = null
        isRecording = false
        isPaused = false
        accumulatedChunkMs = 0L
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        if (file == null || !file.isFile || file.length() <= 0L) {
            runCatching { file?.delete() }
            return null
        }
        val probed = probeAudioDurationMs(file)
        val finalDur = if (probed > 0L) probed else elapsed.coerceAtLeast(500L)
        return file to finalDur
    }

    fun releaseQuietly() {
        val mr = recorder
        val file = currentFile
        recorder = null
        currentFile = null
        isRecording = false
        isPaused = false
        accumulatedChunkMs = 0L
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        runCatching { file?.delete() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceNoteEditor(
    note: Note,
    notebooks: List<Notebook>,
    voiceConfig: VoiceConfig,
    vault: VaultManager,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onSaveNote: (Note) -> Unit,
    onDeleteNote: () -> Unit,
    autoStartRecord: Boolean = false,
    onVoiceConfigUpdated: ((VoiceConfig) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    val notifyUserActivity = LocalNotifyUserActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var title by remember(note.id) { mutableStateOf(note.title) }
    var clipData by remember(note.id) { mutableStateOf(parseVoiceNoteContent(note.content)) }
    var currentMetaNote by remember(note.id) { mutableStateOf(note) }
    var saveStatus by remember(note.id) { mutableStateOf("") }
    var hasDirtyChanges by remember(note.id) { mutableStateOf(false) }

    fun buildUpdated(
        nextTitle: String = title,
        nextData: VoiceClipData = clipData,
        base: Note = currentMetaNote,
    ): Note {
        return base.copy(
            title = nextTitle,
            content = encodeVoiceNoteContent(nextData, includeClipMeta = false),
        )
    }

    fun commitSave(
        nextTitle: String = title,
        nextData: VoiceClipData = clipData,
        base: Note = currentMetaNote,
    ) {
        val updated = buildUpdated(nextTitle, nextData, base)
        currentMetaNote = updated
        hasDirtyChanges = false
        onSaveNote(updated)
        saveStatus = "已保存"
    }

    LaunchedEffect(title, clipData) {
        if (hasDirtyChanges) {
            saveStatus = "未保存"
            delay(500)
            commitSave()
        }
    }

    val latestDirty by rememberUpdatedState(hasDirtyChanges)
    val latestTitle by rememberUpdatedState(title)
    val latestData by rememberUpdatedState(clipData)
    val latestMeta by rememberUpdatedState(currentMetaNote)

    fun flushPendingIfDirty() {
        if (latestDirty) {
            commitSave(latestTitle, latestData, latestMeta)
        }
    }

    DisposableEffect(lifecycleOwner, note.id, host.flushRegistry) {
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
        }
    }

    BackHandler {
        host.flushRegistry.finalizeActiveRecordings()
        flushPendingIfDirty()
        onBack()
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
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BasicTextField(
                value = title,
                onValueChange = { next ->
                    if (next != title) {
                        notifyUserActivity()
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
                        Text("标题", style = MaterialTheme.typography.headlineSmall, color = colors.textMuted)
                    }
                    inner()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider(color = colors.borderSubtle)

            VoiceClipCard(
                clip = clipData,
                voiceConfig = voiceConfig,
                vault = vault,
                compact = false,
                readOnly = false,
                autoStartRecord = autoStartRecord,
                onUpdateClip = { updatedClip, immediate ->
                    notifyUserActivity()
                    clipData = updatedClip
                    if (immediate) {
                        commitSave(nextTitle = latestTitle, nextData = updatedClip, base = latestMeta)
                    } else {
                        hasDirtyChanges = true
                        saveStatus = "未保存"
                    }
                },
                onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onVoiceConfigUpdated = onVoiceConfigUpdated,
            )

            // Summary / memo box
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("备注", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    OutlinedTextField(
                        value = clipData.summaryNote,
                        onValueChange = { nextMemo ->
                            notifyUserActivity()
                            clipData = clipData.copy(summaryNote = nextMemo)
                            hasDirtyChanges = true
                            saveStatus = "未保存"
                        },
                        placeholder = { Text("输入会议纪要或补充说明…", color = colors.textMuted) },
                        minLines = 3,
                        maxLines = 10,
                        shape = RoundedCornerShape(RunNoteRadii.sm),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            BacklinksFooterSection(
                noteId = currentMetaNote.id,
                vault = vault,
                onOpenBacklink = { sourceNoteId ->
                    host.flushRegistry.finalizeActiveRecordings()
                    flushPendingIfDirty()
                    host.onOpenNoteById?.invoke(sourceNoteId)
                },
            )

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
internal fun HistoryVoicePreviewPane(
    note: Note,
    vault: VaultManager,
) {
    val clip = remember(note.content) { parseVoiceNoteContent(note.content) }
    val colors = RunNoteTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VoiceClipCard(
            clip = clip,
            voiceConfig = VoiceConfig(),
            vault = vault,
            compact = false,
            readOnly = true,
            onUpdateClip = { _, _ -> },
            onMessage = {},
        )
        if (clip.summaryNote.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.card),
                color = colors.bgSurface,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("备注", style = MaterialTheme.typography.labelLarge, color = colors.textSecondary)
                    Text(clip.summaryNote, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                }
            }
        }
    }
}

@Composable
fun VoiceClipCard(
    clip: VoiceClipData,
    voiceConfig: VoiceConfig,
    vault: VaultManager,
    compact: Boolean = false,
    readOnly: Boolean = false,
    autoStartRecord: Boolean = false,
    onRemoveClip: (() -> Unit)? = null,
    onUpdateClip: (VoiceClipData, Boolean) -> Unit,
    onMessage: (String) -> Unit,
    onVoiceConfigUpdated: ((VoiceConfig) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    val notifyUserActivity = LocalNotifyUserActivity.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val latestClip by rememberUpdatedState(clip)
    val latestOnUpdateClip by rememberUpdatedState(onUpdateClip)
    var localDiscardOnDispose by remember { mutableStateOf(false) }
    var activeVoiceConfig by remember(voiceConfig) { mutableStateOf(voiceConfig) }
    var showVoiceSettingsSheet by remember { mutableStateOf(false) }

    val recorder = remember { SegmentedRecorderController(context) }
    var recActive by remember { mutableStateOf(false) }
    var recPaused by remember { mutableStateOf(false) }
    var recChunkElapsedMs by remember { mutableLongStateOf(0L) }
    var autoStartedOnce by remember { mutableStateOf(false) }

    // Multi-segment player state
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var tempPlayFile by remember { mutableStateOf<File?>(null) }
    var loadedSegIdx by remember { mutableIntStateOf(-1) }
    var isPlaying by remember { mutableStateOf(false) }
    var globalPosMs by remember { mutableLongStateOf(0L) }
    var speedIdx by remember { mutableIntStateOf(0) }

    // Annotation dialogs
    var showAnnotationDialog by remember { mutableStateOf(false) }
    var editingAnnotation by remember { mutableStateOf<VoiceAnnotation?>(null) }
    var annotationTimestampMs by remember { mutableLongStateOf(0L) }
    var annotationDraft by remember { mutableStateOf("") }

    // ASR, Denoise & Translation state
    var asrBusy by remember { mutableStateOf(false) }
    var asrProgressText by remember { mutableStateOf("") }
    var denoiseBusy by remember { mutableStateOf(false) }
    var translateBusy by remember { mutableStateOf(false) }
    var selectedSpeaker by remember(clip.id) { mutableStateOf("") }
    var targetLang by remember(clip.translation?.targetLang) {
        mutableStateOf(clip.translation?.targetLang?.takeIf { it.isNotBlank() } ?: "en")
    }

    val segOffsets = remember(clip.segments) {
        val list = ArrayList<Long>(clip.segments.size + 1)
        var acc = 0L
        for (s in clip.segments) {
            list.add(acc)
            acc += s.durationMs.coerceAtLeast(0L)
        }
        list.add(acc)
        list
    }
    val storedTotalMs = remember(clip.segments, clip.durationMs) {
        val sum = segOffsets.lastOrNull() ?: 0L
        if (sum > 0L) sum else clip.durationMs.coerceAtLeast(0L)
    }
    val displayTotalMs = if (recActive) storedTotalMs + recChunkElapsedMs else storedTotalMs

    fun stopPlayerAndClean() {
        isPlaying = false
        loadedSegIdx = -1
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        tempPlayFile?.let { runCatching { it.delete() } }
        tempPlayFile = null
    }

    suspend fun persistFinishedChunk(chunkPair: Pair<File, Long>?) {
        if (chunkPair == null) return
        val (file, durMs) = chunkPair
        val savedSeg = withContext(Dispatchers.IO) {
            try {
                if (!vault.isUnlocked) return@withContext null
                val bytes = file.readBytes()
                if (bytes.isEmpty()) return@withContext null
                val (aid, resolvedMime) = vault.saveAsset(bytes, "audio/mp4")
                VoiceSegment(
                    assetId = aid,
                    mime = resolvedMime,
                    durationMs = durMs.coerceAtLeast(500L),
                    createdAt = utcNowIso(),
                )
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { file.delete() }
            }
        }
        if (savedSeg != null) {
            val cur = latestClip
            val nextSegs = cur.segments + savedSeg
            val nextDur = nextSegs.sumOf { it.durationMs }
            latestOnUpdateClip(cur.copy(segments = nextSegs, durationMs = nextDur), true)
        }
    }

    fun finalizeAndPersistActiveChunk() {
        if (!recorder.isRecording) return
        if (localDiscardOnDispose || host.flushRegistry.discardOnDispose) {
            recorder.releaseQuietly()
            recActive = false
            recPaused = false
            recChunkElapsedMs = 0L
            return
        }
        val finished = recorder.finishCurrentChunk()
        recActive = false
        recPaused = false
        recChunkElapsedMs = 0L
        if (finished != null) {
            val enqueue = host.enqueueSaveTask
            if (enqueue != null) {
                enqueue { persistFinishedChunk(finished) }
            } else {
                scope.launch { persistFinishedChunk(finished) }
            }
        }
    }

    DisposableEffect(host.flushRegistry) {
        val unregisterRec = host.flushRegistry.registerRecordingFinalizer {
            finalizeAndPersistActiveChunk()
        }
        onDispose {
            unregisterRec()
            if (recorder.isRecording) {
                finalizeAndPersistActiveChunk()
            }
            stopPlayerAndClean()
        }
    }

    // Recording timer & 10-minute automatic segment rotation
    LaunchedEffect(recActive, recPaused) {
        while (recActive) {
            val elapsed = recorder.currentChunkElapsedMs()
            recChunkElapsedMs = elapsed
            if (!recPaused) {
                notifyUserActivity()
            }
            if (!recPaused && elapsed >= MAX_RECORD_SEGMENT_MS) {
                val finished = recorder.finishCurrentChunk()
                val restarted = recorder.startNewChunk()
                recActive = restarted
                recPaused = false
                recChunkElapsedMs = 0L
                persistFinishedChunk(finished)
                if (!restarted) {
                    onMessage("录音分段保存完成")
                    break
                }
            }
            delay(200L)
        }
    }

    // Playback position ticker
    LaunchedEffect(isPlaying, mediaPlayer, loadedSegIdx) {
        while (isPlaying && mediaPlayer != null) {
            val mp = mediaPlayer
            if (mp != null && loadedSegIdx in latestClip.segments.indices) {
                val localPos = runCatching { mp.currentPosition.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                val baseOffset = segOffsets.getOrElse(loadedSegIdx) { 0L }
                globalPosMs = (baseOffset + localPos).coerceAtMost(storedTotalMs.coerceAtLeast(baseOffset + localPos))
            }
            delay(120L)
        }
    }

    fun applySpeedToPlayer(mp: MediaPlayer, speed: Float) {
        runCatching {
            val params = mp.playbackParams ?: PlaybackParams()
            params.speed = speed
            mp.playbackParams = params
        }
    }

    fun playSegmentAt(segIndex: Int, localOffsetMs: Long, autoPlay: Boolean) {
        val segs = latestClip.segments
        if (segIndex !in segs.indices) {
            stopPlayerAndClean()
            globalPosMs = 0L
            return
        }
        val targetSeg = segs[segIndex]
        scope.launch {
            val tempPrepared = withContext(Dispatchers.IO) {
                runCatching {
                    val (bytes, mime) = vault.getAssetBytes(targetSeg.assetId)
                    val ext = ParcelCodec.mimeToExt(mime).takeIf { it != ".bin" } ?: ".m4a"
                    val dir = File(context.cacheDir, "shared_media").apply { mkdirs() }
                    val f = File(dir, "play_${targetSeg.assetId.take(12)}_${System.nanoTime()}$ext")
                    f.writeBytes(bytes)
                    f
                }.getOrNull()
            }
            if (tempPrepared == null) {
                onMessage("无法读取音频片段")
                return@launch
            }
            stopPlayerAndClean()
            try {
                val mp = MediaPlayer()
                mp.setDataSource(tempPrepared.absolutePath)
                mp.prepare()
                if (localOffsetMs > 0L) {
                    mp.seekTo(localOffsetMs.toInt().coerceAtMost(mp.duration.coerceAtLeast(0)))
                }
                val baseOff = segOffsets.getOrElse(segIndex) { 0L }
                loadedSegIdx = segIndex
                tempPlayFile = tempPrepared
                mediaPlayer = mp
                globalPosMs = baseOff + localOffsetMs.coerceAtLeast(0L)
                mp.setOnCompletionListener {
                    val nextIdx = segIndex + 1
                    if (nextIdx < latestClip.segments.size) {
                        playSegmentAt(nextIdx, 0L, autoPlay = true)
                    } else {
                        isPlaying = false
                        globalPosMs = storedTotalMs
                    }
                }
                if (autoPlay) {
                    applySpeedToPlayer(mp, PLAYBACK_SPEEDS[speedIdx])
                    mp.start()
                    isPlaying = true
                } else {
                    isPlaying = false
                }
            } catch (_: Throwable) {
                runCatching { tempPrepared.delete() }
                stopPlayerAndClean()
                onMessage("播放失败")
            }
        }
    }

    fun seekToGlobal(targetMs: Long, autoPlay: Boolean = isPlaying) {
        val segs = latestClip.segments
        if (segs.isEmpty()) return
        val clamped = targetMs.coerceIn(0L, storedTotalMs.coerceAtLeast(0L))
        globalPosMs = clamped
        var targetIdx = segs.lastIndex
        var localMs = 0L
        for (i in segs.indices) {
            val start = segOffsets[i]
            val end = segOffsets[i + 1]
            if (clamped < end || i == segs.lastIndex) {
                targetIdx = i
                localMs = (clamped - start).coerceAtLeast(0L)
                break
            }
        }
        val curMp = mediaPlayer
        if (curMp != null && loadedSegIdx == targetIdx) {
            runCatching {
                curMp.seekTo(localMs.toInt().coerceAtMost(curMp.duration.coerceAtLeast(0)))
                if (autoPlay && !curMp.isPlaying) {
                    applySpeedToPlayer(curMp, PLAYBACK_SPEEDS[speedIdx])
                    curMp.start()
                    isPlaying = true
                }
            }
        } else {
            playSegmentAt(targetIdx, localMs, autoPlay = autoPlay)
        }
    }

    fun togglePlayback() {
        if (recActive || latestClip.segments.isEmpty()) return
        val curMp = mediaPlayer
        if (isPlaying && curMp != null) {
            runCatching { curMp.pause() }
            isPlaying = false
        } else if (curMp != null && loadedSegIdx in latestClip.segments.indices) {
            val atEnd = globalPosMs >= storedTotalMs - 150L && storedTotalMs > 0L
            if (atEnd) {
                seekToGlobal(0L, autoPlay = true)
            } else {
                runCatching {
                    applySpeedToPlayer(curMp, PLAYBACK_SPEEDS[speedIdx])
                    curMp.start()
                    isPlaying = true
                }.onFailure {
                    seekToGlobal(globalPosMs, autoPlay = true)
                }
            }
        } else {
            val startMs = if (globalPosMs >= storedTotalMs - 150L) 0L else globalPosMs
            seekToGlobal(startMs, autoPlay = true)
        }
    }

    fun startRecordingWithPerm() {
        stopPlayerAndClean()
        if (recorder.startNewChunk()) {
            recActive = true
            recPaused = false
            recChunkElapsedMs = 0L
        } else {
            onMessage("无法启动麦克风录音")
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRecordingWithPerm()
        } else {
            onMessage("需要麦克风权限以录音")
        }
    }

    fun requestStartRecording() {
        if (readOnly) return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startRecordingWithPerm()
        } else {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(autoStartRecord) {
        if (autoStartRecord && !autoStartedOnce && !readOnly && clip.segments.isEmpty()) {
            autoStartedOnce = true
            requestStartRecording()
        }
    }

    val audioImportPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null || readOnly) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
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
                    VoiceSegment(
                        assetId = aid,
                        mime = savedMime,
                        durationMs = durMs.coerceAtLeast(1000L),
                        createdAt = utcNowIso(),
                    )
                }
            }
            imported.onSuccess { seg ->
                val cur = latestClip
                val nextSegs = cur.segments + seg
                onUpdateClip(cur.copy(segments = nextSegs, durationMs = nextSegs.sumOf { it.durationMs }), true)
                onMessage("已导入音频")
            }.onFailure { err ->
                onMessage(err.message ?: "导入音频失败")
            }
        }
    }

    fun openAddAnnotation() {
        val currentTs = if (recActive) {
            storedTotalMs + recorder.currentChunkElapsedMs()
        } else {
            globalPosMs
        }
        editingAnnotation = null
        annotationTimestampMs = currentTs.coerceAtLeast(0L)
        annotationDraft = ""
        showAnnotationDialog = true
    }

    fun runTranscribeAll() {
        val segs = latestClip.segments
        if (segs.isEmpty() || asrBusy) return
        if (!activeVoiceConfig.configured) {
            if (normalizeVoiceMode(activeVoiceConfig.mode) == "custom") {
                showVoiceSettingsSheet = true
            } else {
                onMessage("连接失败")
            }
            return
        }
        asrBusy = true
        scope.launch {
            val textParts = ArrayList<String>()
            val allTimed = ArrayList<TranscriptSegment>()
            var cumulativeMs = 0L
            var lastError = ""

            for ((idx, seg) in segs.withIndex()) {
                asrProgressText = if (segs.size > 1) "转写中 (${idx + 1}/${segs.size})…" else "转写中…"
                val payload = withContext(Dispatchers.IO) {
                    runCatching { vault.getAssetBytes(seg.assetId) }.getOrNull()
                }
                if (payload == null) {
                    lastError = "读取录音资源失败"
                    cumulativeMs += seg.durationMs
                    continue
                }
                val res = VoiceClient.transcribeBytes(
                    audioBytes = payload.first,
                    mime = payload.second.ifBlank { seg.mime },
                    config = activeVoiceConfig,
                    lang = "zh",
                    context = context,
                )
                if (res.ok) {
                    if (res.text.isNotBlank()) textParts.add(res.text.trim())
                    for (ts in res.segments) {
                        allTimed.add(
                            TranscriptSegment(
                                startMs = cumulativeMs + ts.startMs,
                                endMs = cumulativeMs + ts.endMs,
                                text = ts.text,
                                speaker = ts.speaker,
                            )
                        )
                    }
                } else if (res.error.isNotBlank()) {
                    lastError = res.error
                }
                val stepMs = if (seg.durationMs > 0L) seg.durationMs else (res.durationSec * 1000.0).toLong()
                cumulativeMs += stepMs.coerceAtLeast(0L)
            }

            asrBusy = false
            asrProgressText = ""
            if (textParts.isNotEmpty()) {
                val joined = textParts.joinToString("\n")
                onUpdateClip(
                    latestClip.copy(
                        transcript = joined,
                        transcriptSegments = allTimed,
                    ),
                    true,
                )
                onMessage("已完成语音转文字")
            } else {
                onMessage(lastError.ifBlank { "未识别到语音内容" })
            }
        }
    }

    fun runDenoiseAll() {
        val segs = latestClip.segments
        if (segs.isEmpty() || denoiseBusy || asrBusy) return
        stopPlayerAndClean()
        denoiseBusy = true
        scope.launch {
            val updatedSegs = ArrayList<VoiceSegment>(segs.size)
            var denoisedCount = 0
            for (seg in segs) {
                val denoisedSeg = withContext(Dispatchers.IO) {
                    runCatching {
                        val (rawBytes, rawMime) = vault.getAssetBytes(seg.assetId)
                        val cleanWav = OfflineVoicePlusEngine.denoiseAudioBytes(
                            context = context,
                            audioBytes = rawBytes,
                            mime = rawMime.ifBlank { seg.mime },
                        ) ?: return@runCatching null
                        val (newAid, savedMime) = vault.saveAsset(cleanWav, "audio/wav")
                        seg.copy(assetId = newAid, mime = savedMime)
                    }.getOrNull()
                }
                if (denoisedSeg != null) {
                    updatedSegs.add(denoisedSeg)
                    denoisedCount++
                } else {
                    updatedSegs.add(seg)
                }
            }
            denoiseBusy = false
            if (denoisedCount > 0) {
                onUpdateClip(
                    latestClip.copy(
                        segments = updatedSegs,
                        durationMs = updatedSegs.sumOf { it.durationMs },
                    ),
                    true,
                )
                onMessage("已降噪")
            } else {
                onMessage("降噪失败")
            }
        }
    }

    fun runTranslateTranscript(lang: String = targetLang) {
        val src = latestClip.transcript.trim()
        if (src.isEmpty() || translateBusy) return
        if (!activeVoiceConfig.configured) {
            if (normalizeVoiceMode(activeVoiceConfig.mode) == "custom") {
                showVoiceSettingsSheet = true
            } else {
                onMessage("连接失败")
            }
            return
        }
        translateBusy = true
        scope.launch {
            val res = VoiceClient.translateText(
                text = src,
                targetLang = lang,
                sourceLang = "auto",
                config = activeVoiceConfig,
            )
            translateBusy = false
            if (res.ok && res.text.isNotBlank()) {
                onUpdateClip(
                    latestClip.copy(translation = VoiceTranslation(targetLang = lang, text = res.text)),
                    true,
                )
            } else {
                onMessage(res.error.ifBlank { "翻译失败" })
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(RunNoteRadii.card),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, if (recActive) colors.danger.copy(alpha = 0.5f) else colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header row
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
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (recActive) colors.danger.copy(alpha = 0.14f) else colors.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (recActive) Icons.Rounded.Mic else Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = if (recActive) colors.danger else colors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                recActive && recPaused -> "录音已暂停"
                                recActive -> "录音中"
                                compact && clip.title.isNotBlank() -> clip.title
                                else -> "语音记录"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (recActive) colors.danger else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (clip.segments.isNotEmpty() || recActive) {
                            Text(
                                text = "${formatAudioDurationMs(displayTotalMs)} · ${clip.segments.size + if (recActive) 1 else 0} 段",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMuted,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!readOnly && (clip.segments.isNotEmpty() || recActive)) {
                        TextButton(
                            onClick = { openAddAnnotation() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(2.dp))
                            Text("批注", color = colors.accent)
                        }
                    }
                    if (!readOnly && !recActive) {
                        IconButton(
                            onClick = { showVoiceSettingsSheet = true },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "服务",
                                tint = colors.textMuted,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                    if (!readOnly && onRemoveClip != null && !recActive) {
                        IconButton(
                            onClick = {
                                localDiscardOnDispose = true
                                if (recorder.isRecording) {
                                    recorder.releaseQuietly()
                                }
                                onRemoveClip()
                            },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "移除语音",
                                tint = colors.textMuted,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }

            // Recording Controls
            if (!readOnly) {
                if (recActive) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (recPaused) {
                                    if (recorder.resumeRecording()) recPaused = false
                                } else {
                                    if (recorder.pauseRecording()) recPaused = true
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = if (recPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (recPaused) "继续" else "暂停")
                        }
                        Button(
                            onClick = {
                                val finished = recorder.finishCurrentChunk()
                                recActive = false
                                recPaused = false
                                recChunkElapsedMs = 0L
                                scope.launch {
                                    persistFinishedChunk(finished)
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.danger,
                                contentColor = colors.onAccent,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("完成")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { requestStartRecording() },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                            ),
                        ) {
                            Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (clip.segments.isEmpty()) "开始录音" else "继续录")
                        }
                        OutlinedButton(
                            onClick = { audioImportPicker.launch("audio/*") },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                            Spacer(Modifier.width(4.dp))
                            Text("导入音频", color = colors.textPrimary)
                        }
                        if (clip.segments.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { runDenoiseAll() },
                                enabled = !denoiseBusy && !asrBusy,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                if (denoiseBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("降噪中…", color = colors.textPrimary)
                                } else {
                                    Text("降噪", color = colors.textPrimary)
                                }
                            }
                            OutlinedButton(
                                onClick = { runTranscribeAll() },
                                enabled = !asrBusy && !denoiseBusy,
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                if (asrBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(asrProgressText.ifBlank { "转写中…" }, color = colors.textPrimary)
                                } else {
                                    Text("转文字", color = colors.textPrimary)
                                }
                            }
                        }
                    }
                }
            }

            // Playback Timeline & Annotation Dots
            if (clip.segments.isNotEmpty() && !recActive) {
                val safeMaxMs = storedTotalMs.coerceAtLeast(1000L)
                var sliderDragging by remember { mutableStateOf(false) }
                var dragPosMs by remember { mutableFloatStateOf(0f) }

                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    color = colors.bgInset,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IconButton(
                                onClick = { togglePlayback() },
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

                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                Slider(
                                    value = if (sliderDragging) dragPosMs else globalPosMs.toFloat().coerceIn(0f, safeMaxMs.toFloat()),
                                    onValueChange = {
                                        sliderDragging = true
                                        dragPosMs = it
                                    },
                                    onValueChangeFinished = {
                                        val target = dragPosMs.toLong()
                                        sliderDragging = false
                                        seekToGlobal(target, autoPlay = isPlaying)
                                    },
                                    valueRange = 0f..safeMaxMs.toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = colors.accent,
                                        activeTrackColor = colors.accent,
                                        inactiveTrackColor = colors.border,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (clip.annotations.isNotEmpty()) {
                                    val dotColor = colors.amber
                                    Canvas(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp)
                                            .height(8.dp),
                                    ) {
                                        val w = size.width
                                        val cy = size.height * 0.5f
                                        for (ann in clip.annotations) {
                                            val frac = (ann.timestampMs.toFloat() / safeMaxMs.toFloat()).coerceIn(0f, 1f)
                                            drawCircle(
                                                color = dotColor,
                                                radius = 3.5.dp.toPx(),
                                                center = Offset(w * frac, cy),
                                            )
                                        }
                                    }
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                color = colors.bgSurface,
                                border = BorderStroke(1.dp, colors.borderSubtle),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                                    .clickable {
                                        val nextIdx = (speedIdx + 1) % PLAYBACK_SPEEDS.size
                                        speedIdx = nextIdx
                                        mediaPlayer?.let { mp ->
                                            if (isPlaying) applySpeedToPlayer(mp, PLAYBACK_SPEEDS[nextIdx])
                                        }
                                    },
                            ) {
                                Text(
                                    text = "${PLAYBACK_SPEEDS[speedIdx]}x",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 44.dp, end = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = formatAudioDurationMs(if (sliderDragging) dragPosMs.toLong() else globalPosMs),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = colors.textSecondary,
                            )
                            Text(
                                text = formatAudioDurationMs(storedTotalMs),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = colors.textMuted,
                            )
                        }
                    }
                }
            }

            // Timestamped Annotations List
            if (clip.annotations.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "时间点批注 (${clip.annotations.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                    for (ann in clip.annotations) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            color = colors.bgInset,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.sm))
                                .clickable(enabled = !recActive && clip.segments.isNotEmpty()) {
                                    seekToGlobal(ann.timestampMs, autoPlay = true)
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = colors.amber.copy(alpha = 0.16f),
                                ) {
                                    Text(
                                        text = formatAudioDurationMs(ann.timestampMs),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.amber,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                                Text(
                                    text = ann.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!readOnly) {
                                    IconButton(
                                        onClick = {
                                            editingAnnotation = ann
                                            annotationTimestampMs = ann.timestampMs
                                            annotationDraft = ann.text
                                            showAnnotationDialog = true
                                        },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = "编辑",
                                            tint = colors.textMuted,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            val nextAnns = latestClip.annotations.filterNot { it.id == ann.id }
                                            onUpdateClip(latestClip.copy(annotations = nextAnns), true)
                                        },
                                        modifier = Modifier.size(26.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "删除",
                                            tint = colors.textMuted,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Transcript & Translation Section
            if (clip.transcript.isNotBlank() || !readOnly && clip.segments.isNotEmpty() && clip.transcriptSegments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("转写内容", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(clip.transcript))
                                    onMessage("已复制")
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("复制", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    if (readOnly) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            color = colors.bgInset,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = clip.transcript,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = clip.transcript,
                            onValueChange = { nextTx ->
                                onUpdateClip(latestClip.copy(transcript = nextTx), false)
                            },
                            minLines = 2,
                            maxLines = if (compact) 6 else 12,
                            shape = RoundedCornerShape(RunNoteRadii.sm),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    val speakerOptions = remember(clip.transcriptSegments) {
                        clip.transcriptSegments
                            .map { it.speaker.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                    }
                    val effectiveSpeaker = if (selectedSpeaker in speakerOptions) selectedSpeaker else ""
                    val visibleTranscriptSegments = remember(clip.transcriptSegments, effectiveSpeaker) {
                        if (effectiveSpeaker.isEmpty()) {
                            clip.transcriptSegments
                        } else {
                            clip.transcriptSegments.filter { it.speaker.trim() == effectiveSpeaker }
                        }
                    }

                    if (speakerOptions.isNotEmpty() && !compact) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val chipItems = listOf("" to "全部") + speakerOptions.map { it to it }
                            for ((key, label) in chipItems) {
                                val selected = effectiveSpeaker == key
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = if (selected) colors.accentSoft else colors.bgInset,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) colors.accent else colors.borderSubtle,
                                    ),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable { selectedSpeaker = key },
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) colors.accent else colors.textSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    if ((clip.transcriptSegments.size > 1 || speakerOptions.isNotEmpty()) && !compact) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (ts in visibleTranscriptSegments.take(36)) {
                                Surface(
                                    shape = RoundedCornerShape(RunNoteRadii.pill),
                                    color = colors.bgInset,
                                    border = BorderStroke(1.dp, colors.borderSubtle),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(RunNoteRadii.pill))
                                        .clickable(enabled = !recActive) {
                                            seekToGlobal(ts.startMs, autoPlay = true)
                                        },
                                ) {
                                    val spkPrefix = if (ts.speaker.isNotBlank()) "${ts.speaker} · " else ""
                                    Text(
                                        text = "${formatAudioDurationMs(ts.startMs)} $spkPrefix${ts.text.take(14)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (!readOnly) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PillToggleGroup(
                                options = SUPPORTED_TRANSLATE_LANGS,
                                selectedKey = targetLang,
                                onSelect = { targetLang = it },
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = { runTranslateTranscript(targetLang) },
                                enabled = !translateBusy && clip.transcript.isNotBlank(),
                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                if (translateBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent,
                                    )
                                } else {
                                    Icon(Icons.Rounded.Translate, contentDescription = null, modifier = Modifier.size(15.dp), tint = colors.accent)
                                    Spacer(Modifier.width(4.dp))
                                    Text("翻译", color = colors.textPrimary)
                                }
                            }
                        }
                    }

                    clip.translation?.takeIf { it.text.isNotBlank() }?.let { tr ->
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
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    val langName = SUPPORTED_TRANSLATE_LANGS.firstOrNull { it.first == tr.targetLang }?.second ?: tr.targetLang
                                    Text("译文 · $langName", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                                    TextButton(
                                        onClick = {
                                            clipboard.setText(AnnotatedString(tr.text))
                                            onMessage("已复制译文")
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text("复制", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                                    }
                                }
                                Text(tr.text, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAnnotationDialog) {
        AlertDialog(
            onDismissRequest = { showAnnotationDialog = false },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text(
                    text = "批注 · ${formatAudioDurationMs(annotationTimestampMs)}",
                    color = colors.textPrimary,
                )
            },
            text = {
                OutlinedTextField(
                    value = annotationDraft,
                    onValueChange = { annotationDraft = it },
                    placeholder = { Text("输入时间点批注…") },
                    minLines = 2,
                    maxLines = 5,
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = annotationDraft.trim()
                        if (clean.isNotEmpty()) {
                            val existing = editingAnnotation
                            val nextAnns = if (existing != null) {
                                latestClip.annotations.map {
                                    if (it.id == existing.id) it.copy(text = clean) else it
                                }
                            } else {
                                latestClip.annotations + VoiceAnnotation(
                                    id = "ann-${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                    timestampMs = annotationTimestampMs,
                                    text = clean,
                                    createdAt = utcNowIso(),
                                )
                            }.sortedBy { it.timestampMs }
                            showAnnotationDialog = false
                            onUpdateClip(latestClip.copy(annotations = nextAnns), true)
                        }
                    },
                    enabled = annotationDraft.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAnnotationDialog = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }

    if (showVoiceSettingsSheet) {
        VoiceInlineSettingsSheet(
            initialConfig = activeVoiceConfig,
            vault = vault,
            onDismiss = { showVoiceSettingsSheet = false },
            onConfigSaved = { updated ->
                activeVoiceConfig = updated
                onVoiceConfigUpdated?.invoke(updated)
            },
            onMessage = onMessage,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceInlineSettingsSheet(
    initialConfig: VoiceConfig,
    vault: VaultManager,
    onDismiss: () -> Unit,
    onConfigSaved: (VoiceConfig) -> Unit,
    onMessage: (String) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savedConfig by remember(initialConfig) { mutableStateOf(initialConfig) }
    var mode by remember(initialConfig) { mutableStateOf(normalizeVoiceMode(initialConfig.mode)) }
    var host by remember(initialConfig) { mutableStateOf(initialConfig.host) }
    var port by remember(initialConfig) { mutableStateOf(initialConfig.port.toString()) }
    var statusText by remember(initialConfig) {
        mutableStateOf(
            RelayGateManager.statusLabel(
                mode = initialConfig.mode,
                customHost = initialConfig.host,
                customPort = initialConfig.port,
                defaultPort = DEFAULT_VOICE_PORT,
            )
        )
    }
    var pingOk by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var modelsCached by remember { mutableStateOf(true) }

    LaunchedEffect(mode) {
        if (mode == RelayGateManager.MODE_OFFLINE) {
            modelsCached = withContext(Dispatchers.IO) { OfflineAiEngine.areTranslationModelsCached() }
            val ping = withContext(Dispatchers.IO) { VoiceClient.ping(VoiceConfig(mode = RelayGateManager.MODE_OFFLINE), context = context) }
            pingOk = ping.ok
            if (ping.ok) {
                statusText = ping.statusText.ifBlank { "已就绪" }
            }
        }
    }

    fun parseCustomEndpoint(): Result<ParsedVoiceEndpoint> {
        val rawHost = host.trim()
        val rawPort = port.trim()
        val explicitPort = when {
            rawPort.isEmpty() -> if ("://" in rawHost || Regex(":\\d+$").containsMatchIn(rawHost)) 0 else DEFAULT_VOICE_PORT
            else -> rawPort.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return Result.failure(IllegalArgumentException("端口须为 1–65535"))
        }
        return runCatching {
            val parsed = VoiceClient.parseVoiceEndpoint(rawHost, explicitPort)
            if (parsed.host.isBlank()) throw IllegalArgumentException("请填写 IP 或域名")
            parsed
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("语音与翻译", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
            RelayModeSelectorCard(
                mode = mode,
                statusText = statusText,
                pingOk = pingOk,
                busy = busy,
                allowOffline = true,
                isCnUnlocked = mode == "builtin_cn" || normalizeVoiceMode(savedConfig.mode) == "builtin_cn",
                trailingStatusAction = if (mode == RelayGateManager.MODE_OFFLINE && !modelsCached) {
                    {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val ok = withContext(Dispatchers.IO) { OfflineAiEngine.preloadTranslationModels() }
                                    val cached = withContext(Dispatchers.IO) { OfflineAiEngine.areTranslationModelsCached() }
                                    modelsCached = cached
                                    busy = false
                                    if (ok && cached) {
                                        pingOk = true
                                        statusText = "已就绪"
                                        onMessage("已就绪")
                                    } else {
                                        onMessage("预载失败")
                                    }
                                }
                            },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text("预载离线包", style = MaterialTheme.typography.labelMedium, color = colors.accent)
                        }
                    }
                } else {
                    null
                },
                onSelectOfflineTab = {
                    if (mode != RelayGateManager.MODE_OFFLINE) {
                        val preservedPort = port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: savedConfig.port
                        val preservedHost = host.trim().ifEmpty { savedConfig.host }
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.saveVoiceConfig(preservedHost, preservedPort, mode = RelayGateManager.MODE_OFFLINE) }
                            }
                            res.onSuccess { updated ->
                                savedConfig = updated
                                mode = RelayGateManager.MODE_OFFLINE
                                pingOk = null
                                statusText = "本地离线"
                                onConfigSaved(updated)
                            }
                        }
                    }
                },
                onSelectBuiltinTab = {
                    val normSaved = normalizeVoiceMode(savedConfig.mode)
                    if (mode == "custom" || mode == RelayGateManager.MODE_OFFLINE) {
                        if (normSaved == "custom" || normSaved == RelayGateManager.MODE_OFFLINE) {
                            val preservedPort = port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: savedConfig.port
                            val preservedHost = host.trim().ifEmpty { savedConfig.host }
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching { vault.saveVoiceConfig(preservedHost, preservedPort, mode = "builtin") }
                                }
                                res.onSuccess { updated ->
                                    savedConfig = updated
                                    mode = "builtin"
                                    pingOk = null
                                    statusText = "官方中继"
                                    onConfigSaved(updated)
                                }
                            }
                        } else {
                            mode = normSaved
                            pingOk = null
                            statusText = RelayGateManager.statusLabel(mode)
                        }
                    } else {
                        mode = normSaved
                        statusText = RelayGateManager.statusLabel(mode)
                    }
                },
                onSelectCustomTab = {
                    mode = "custom"
                    pingOk = null
                    statusText = RelayGateManager.statusLabel("custom", host, port.toIntOrNull() ?: DEFAULT_VOICE_PORT, DEFAULT_VOICE_PORT)
                },
                onToggleCnMode = { verifiedPass ->
                    val targetMode = if (verifiedPass == null) "builtin" else "builtin_cn"
                    val preservedPort = port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: savedConfig.port
                    val preservedHost = host.trim().ifEmpty { savedConfig.host }
                    scope.launch {
                        busy = true
                        pingOk = null
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.saveVoiceConfig(preservedHost, preservedPort, mode = targetMode) }
                        }
                        res.onSuccess { updated ->
                            savedConfig = updated
                            mode = targetMode
                            onConfigSaved(updated)
                            if (targetMode == "builtin_cn") {
                                statusText = "真·官方中继"
                                onMessage("已切换为真·官方中继")
                                val ping = withContext(Dispatchers.IO) { VoiceClient.ping(updated) }
                                pingOk = ping.ok
                                statusText = if (ping.ok) "真·官方中继 · 已连通 ${ping.latencyMs}ms" else "真·官方中继"
                            } else {
                                statusText = "官方中继"
                                onMessage("已切换为官方中继")
                            }
                        }
                        busy = false
                    }
                },
                onInvalidPasscode = { onMessage("口令错误") },
                onTestClick = {
                    scope.launch {
                        busy = true
                        pingOk = null
                        statusText = "测试中..."
                        val customParsed = if (mode == "custom") {
                            val p = parseCustomEndpoint().getOrElse { err ->
                                busy = false
                                pingOk = false
                                statusText = err.message ?: "地址无效"
                                return@launch
                            }
                            host = p.host
                            port = p.port.toString()
                            p
                        } else {
                            null
                        }
                        val targetCfg = if (customParsed != null) {
                            VoiceConfig(host = customParsed.host, port = customParsed.port, mode = "custom")
                        } else {
                            VoiceConfig(host = savedConfig.host, port = savedConfig.port, mode = mode)
                        }
                        if (mode == RelayGateManager.MODE_OFFLINE) {
                            modelsCached = withContext(Dispatchers.IO) { OfflineAiEngine.areTranslationModelsCached() }
                        }
                        val ping = withContext(Dispatchers.IO) { VoiceClient.ping(targetCfg, context = context) }
                        if (ping.ok && customParsed != null) {
                            withContext(Dispatchers.IO) {
                                runCatching { vault.saveVoiceConfig(customParsed.host, customParsed.port, mode = "custom") }
                            }.onSuccess { updated ->
                                savedConfig = updated
                                onConfigSaved(updated)
                            }
                        }
                        busy = false
                        pingOk = ping.ok
                        statusText = if (ping.ok) {
                            when (mode) {
                                RelayGateManager.MODE_OFFLINE -> ping.statusText.ifBlank { "已就绪" }
                                "builtin_cn" -> "真·官方中继 · 已连通 ${ping.latencyMs}ms"
                                else -> "已连通 ${ping.latencyMs}ms"
                            }
                        } else {
                            ping.error.ifBlank { "连接失败" }
                        }
                    }
                },
                customHost = host,
                onCustomHostChange = { host = it },
                customPort = port,
                onCustomPortChange = { port = it },
                customPortPlaceholder = DEFAULT_VOICE_PORT.toString(),
                onSaveCustomClick = {
                    scope.launch {
                        val parsed = parseCustomEndpoint().getOrElse { err ->
                            pingOk = false
                            statusText = err.message ?: "服务地址无效"
                            return@launch
                        }
                        host = parsed.host
                        port = parsed.port.toString()
                        busy = true
                        pingOk = null
                        val saved = withContext(Dispatchers.IO) {
                            runCatching { vault.saveVoiceConfig(parsed.host, parsed.port, mode = "custom") }
                        }
                        val updated = saved.getOrElse { err ->
                            busy = false
                            pingOk = false
                            statusText = err.message ?: "服务地址无效"
                            return@launch
                        }
                        savedConfig = updated
                        onConfigSaved(updated)
                        val ping = withContext(Dispatchers.IO) { VoiceClient.ping(updated) }
                        busy = false
                        pingOk = ping.ok
                        statusText = if (ping.ok) "已连通 ${ping.latencyMs}ms" else ping.error.ifBlank { "已保存" }
                        onMessage("已保存")
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceNotePickerSheet(
    vault: VaultManager,
    onDismiss: () -> Unit,
    onPickVoiceClip: (VoiceClipData) -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()
    var voiceSummaries by remember { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        voiceSummaries = withContext(Dispatchers.IO) {
            runCatching { vault.listNotes(trashed = false, type = "voice") }.getOrDefault(emptyList())
        }
        loading = false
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("插入语音笔记", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(26.dp))
                }
            } else if (voiceSummaries.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                    Text("暂无语音笔记", color = colors.textMuted)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (item in voiceSummaries) {
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = colors.bgInset,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.card))
                                .clickable {
                                    scope.launch {
                                        val loaded = withContext(Dispatchers.IO) {
                                            runCatching { vault.getNote(item.id) }.getOrNull()
                                        }
                                        if (loaded != null) {
                                            val parsed = parseVoiceNoteContent(loaded.content)
                                            val newClipId = "vc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
                                            onPickVoiceClip(
                                                parsed.copy(
                                                    id = newClipId,
                                                    title = loaded.title.ifBlank { "语音片段" },
                                                )
                                            )
                                        }
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = colors.accent)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title.ifBlank { "未命名语音笔记" },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (item.excerpt.isNotBlank()) {
                                        Text(
                                            text = item.excerpt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslateTextSheet(
    initialText: String,
    voiceConfig: VoiceConfig,
    primaryActionLabel: String? = null,
    secondaryActionLabel: String? = null,
    onDismiss: () -> Unit,
    onPrimaryAction: ((String) -> Unit)? = null,
    onSecondaryAction: ((String) -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var sourceText by remember { mutableStateOf(initialText) }
    var targetLang by remember { mutableStateOf("en") }
    var translatedText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    fun triggerTranslate(lang: String = targetLang) {
        val clean = sourceText.trim()
        if (clean.isEmpty() || busy) return
        if (!voiceConfig.configured) {
            errorMsg = if (normalizeVoiceMode(voiceConfig.mode) == "custom") "请先在设置中配置翻译服务" else "连接失败"
            return
        }
        busy = true
        errorMsg = ""
        scope.launch {
            val res = VoiceClient.translateText(
                text = clean,
                targetLang = lang,
                sourceLang = "auto",
                config = voiceConfig,
            )
            busy = false
            if (res.ok && res.text.isNotBlank()) {
                translatedText = res.text
            } else {
                errorMsg = res.error.ifBlank { "翻译失败" }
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
            Text("翻译", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillToggleGroup(
                    options = SUPPORTED_TRANSLATE_LANGS,
                    selectedKey = targetLang,
                    onSelect = { nextLang ->
                        targetLang = nextLang
                        if (sourceText.isNotBlank()) {
                            triggerTranslate(nextLang)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { triggerTranslate(targetLang) },
                    enabled = !busy && sourceText.isNotBlank(),
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = colors.onAccent,
                        )
                    } else {
                        Text("翻译")
                    }
                }
            }

            OutlinedTextField(
                value = sourceText,
                onValueChange = { sourceText = it },
                placeholder = { Text("待翻译文本…") },
                minLines = 3,
                maxLines = 6,
                shape = RoundedCornerShape(RunNoteRadii.sm),
                modifier = Modifier.fillMaxWidth(),
            )

            if (errorMsg.isNotBlank()) {
                Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = colors.danger)
            }

            if (translatedText.isNotBlank()) {
                OutlinedTextField(
                    value = translatedText,
                    onValueChange = { translatedText = it },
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
                            clipboard.setText(AnnotatedString(translatedText))
                            onDismiss()
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("复制", color = colors.textPrimary)
                    }
                    if (secondaryActionLabel != null && onSecondaryAction != null) {
                        OutlinedButton(
                            onClick = { onSecondaryAction(translatedText.trim()) },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(secondaryActionLabel, color = colors.textPrimary)
                        }
                    }
                    if (primaryActionLabel != null && onPrimaryAction != null) {
                        Button(
                            onClick = { onPrimaryAction(translatedText.trim()) },
                            shape = RoundedCornerShape(RunNoteRadii.pill),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(primaryActionLabel)
                        }
                    }
                }
            }
        }
    }
}
