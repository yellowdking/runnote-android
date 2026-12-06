package com.yellowdking.runnote.ui.quick

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.QuickCaptureHelper
import com.yellowdking.runnote.data.VaultAuthException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.formatAudioDurationMs
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val QUICK_MODE_TEXT: String = "text"
const val QUICK_MODE_CLIPBOARD: String = "clipboard"
const val QUICK_MODE_VOICE: String = "voice"

private const val QUICK_PREFS_NAME: String = "runnote_quick_capture_prefs"
private const val PREF_APPEND_DAILY: String = "append_to_daily"
private const val MAX_CLIPBOARD_IMAGE_BYTES: Int = 20 * 1024 * 1024

internal data class ClipboardPayload(
    val text: String = "",
    val imageBytes: ByteArray? = null,
    val imageMime: String = "image/png",
    val previewBitmap: ImageBitmap? = null,
) {
    val isEmpty: Boolean
        get() = text.isBlank() && (imageBytes == null || imageBytes.isEmpty())
}

private fun createQuickMediaRecorder(context: Context): MediaRecorder {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }
}

private fun probeQuickAudioDurationMs(file: File): Long {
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

internal class QuickVoiceRecorderController(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedElapsedMs: Long = 0L
    private var accumulatedMs: Long = 0L

    var isRecording: Boolean = false
        private set
    var isPaused: Boolean = false
        private set

    fun start(): Boolean {
        releaseAndDelete()
        val dir = File(context.cacheDir, "quick_voice").apply { mkdirs() }
        val target = File(dir, "qrec_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.m4a")
        return try {
            val mr = createQuickMediaRecorder(context).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000)
                setAudioChannels(1)
                setAudioEncodingBitRate(32_000)
                setOutputFile(target.absolutePath)
                prepare()
                start()
            }
            recorder = mr
            outputFile = target
            startedElapsedMs = SystemClock.elapsedRealtime()
            accumulatedMs = 0L
            isRecording = true
            isPaused = false
            true
        } catch (_: Throwable) {
            runCatching { target.delete() }
            releaseAndDelete()
            false
        }
    }

    fun pause(): Boolean {
        val mr = recorder ?: return false
        if (!isRecording || isPaused) return false
        return try {
            mr.pause()
            accumulatedMs += (SystemClock.elapsedRealtime() - startedElapsedMs).coerceAtLeast(0L)
            isPaused = true
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun resume(): Boolean {
        val mr = recorder ?: return false
        if (!isRecording || !isPaused) return false
        return try {
            mr.resume()
            startedElapsedMs = SystemClock.elapsedRealtime()
            isPaused = false
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun elapsedMs(): Long {
        if (!isRecording) return 0L
        return if (isPaused) {
            accumulatedMs
        } else {
            accumulatedMs + (SystemClock.elapsedRealtime() - startedElapsedMs).coerceAtLeast(0L)
        }
    }

    fun stopAndReadBytes(): Pair<ByteArray, Long>? {
        val mr = recorder
        val file = outputFile
        val recordedElapsed = elapsedMs()
        recorder = null
        outputFile = null
        isRecording = false
        isPaused = false
        accumulatedMs = 0L
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        if (file == null || !file.isFile || file.length() <= 0L) {
            runCatching { file?.delete() }
            return null
        }
        return try {
            val probed = probeQuickAudioDurationMs(file)
            val duration = if (probed > 0L) probed else recordedElapsed.coerceAtLeast(500L)
            val bytes = file.readBytes()
            if (bytes.isEmpty()) null else (bytes to duration)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { file.delete() }
        }
    }

    fun releaseAndDelete() {
        val mr = recorder
        val file = outputFile
        recorder = null
        outputFile = null
        isRecording = false
        isPaused = false
        accumulatedMs = 0L
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        runCatching { file?.delete() }
    }
}

private fun readBoundedImageUri(context: Context, uri: Uri): Pair<ByteArray, String>? {
    val resolver = context.contentResolver
    val rawMime = resolver.getType(uri)?.trim()?.lowercase().orEmpty()
    val looksLikeImage = rawMime.startsWith("image/") ||
        uri.toString().lowercase().let { u ->
            u.endsWith(".png") || u.endsWith(".jpg") || u.endsWith(".jpeg") || u.endsWith(".webp") || u.endsWith(".gif")
        }
    if (!looksLikeImage) return null
    val bytes = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_CLIPBOARD_IMAGE_BYTES) return@use null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull() ?: return null
    if (bytes.isEmpty()) return null
    val resolvedMime = if (rawMime.startsWith("image/")) rawMime else "image/png"
    return bytes to resolvedMime
}

private fun decodePreviewThumbnail(bytes: ByteArray, maxDim: Int = 320): ImageBitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxSrc = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSrc / (sample * 2) >= maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }.getOrNull()
}

internal suspend fun readClipboardPayload(context: Context): ClipboardPayload = withContext(Dispatchers.IO) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return@withContext ClipboardPayload()
    val clip = runCatching { cm.primaryClip }.getOrNull()
        ?: return@withContext ClipboardPayload()
    if (clip.itemCount <= 0) return@withContext ClipboardPayload()

    val texts = ArrayList<String>()
    var foundImageBytes: ByteArray? = null
    var foundImageMime = "image/png"

    for (i in 0 until clip.itemCount) {
        val item = clip.getItemAt(i) ?: continue
        val directText = item.text?.toString()?.trim().orEmpty()
        if (directText.isNotEmpty()) {
            texts.add(directText)
        }
        val uri = item.uri
        if (uri != null && foundImageBytes == null) {
            val img = readBoundedImageUri(context, uri)
            if (img != null) {
                foundImageBytes = img.first
                foundImageMime = img.second
            } else if (directText.isEmpty()) {
                val coerced = runCatching { item.coerceToText(context)?.toString()?.trim().orEmpty() }.getOrDefault("")
                if (coerced.isNotEmpty() && coerced != uri.toString()) {
                    texts.add(coerced)
                }
            }
        }
    }

    val preview = foundImageBytes?.let { decodePreviewThumbnail(it) }
    ClipboardPayload(
        text = texts.distinct().joinToString("\n"),
        imageBytes = foundImageBytes,
        imageMime = foundImageMime,
        previewBitmap = preview,
    )
}

@Composable
fun QuickCapturePanel(
    initialMode: String,
    initialSharedText: String = "",
    windowFocused: Boolean = true,
    launchToken: Int = 0,
    requiresPasswordUnlock: Boolean,
    onUnlockAndSaveText: suspend (
        password: String?,
        rawText: String,
        imageBytes: ByteArray?,
        imageMime: String,
        appendToDaily: Boolean,
    ) -> Result<Note>,
    onUnlockAndSaveVoice: suspend (
        password: String?,
        audioBytes: ByteArray,
        durationMs: Long,
        rawText: String,
        appendToDaily: Boolean,
    ) -> Result<Note>,
    onDismiss: () -> Unit,
    onSaved: (Note) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) {
        context.getSharedPreferences(QUICK_PREFS_NAME, Context.MODE_PRIVATE)
    }

    val normalizedInitMode = when (initialMode.trim().lowercase()) {
        QUICK_MODE_VOICE -> QUICK_MODE_VOICE
        QUICK_MODE_CLIPBOARD -> QUICK_MODE_CLIPBOARD
        else -> QUICK_MODE_TEXT
    }

    var activeTab by remember(launchToken) {
        mutableStateOf(if (normalizedInitMode == QUICK_MODE_VOICE) QUICK_MODE_VOICE else QUICK_MODE_TEXT)
    }
    var pendingAutoClipboard by remember(launchToken) {
        mutableStateOf(normalizedInitMode == QUICK_MODE_CLIPBOARD)
    }
    var textInput by remember(launchToken) { mutableStateOf(initialSharedText) }
    var attachedImageBytes by remember(launchToken) { mutableStateOf<ByteArray?>(null) }
    var attachedImageMime by remember(launchToken) { mutableStateOf("image/png") }
    var attachedPreview by remember(launchToken) { mutableStateOf<ImageBitmap?>(null) }

    var appendToDaily by remember {
        mutableStateOf(prefs.getBoolean(PREF_APPEND_DAILY, false))
    }
    var passwordInput by remember(launchToken) { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var errorMessage by remember(launchToken) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val textFocusRequester = remember { FocusRequester() }
    val passwordFocusRequester = remember { FocusRequester() }
    val recorder = remember(context) { QuickVoiceRecorderController(context) }

    var isRecording by remember(launchToken) { mutableStateOf(false) }
    var isPaused by remember(launchToken) { mutableStateOf(false) }
    var recordingElapsedMs by remember(launchToken) { mutableLongStateOf(0L) }
    var micPermissionDenied by remember(launchToken) { mutableStateOf(false) }

    DisposableEffect(recorder) {
        onDispose {
            recorder.releaseAndDelete()
        }
    }

    fun startVoiceRecordingNow() {
        errorMessage = null
        val ok = recorder.start()
        isRecording = ok
        isPaused = false
        recordingElapsedMs = 0L
        if (!ok) {
            errorMessage = "录音启动失败"
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            micPermissionDenied = false
            startVoiceRecordingNow()
        } else {
            micPermissionDenied = true
            errorMessage = "需要麦克风权限"
        }
    }

    fun ensureVoiceRecordingStarted() {
        if (recorder.isRecording) return
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            micPermissionDenied = false
            startVoiceRecordingNow()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(activeTab, launchToken) {
        if (activeTab == QUICK_MODE_VOICE) {
            ensureVoiceRecordingStarted()
        } else {
            if (recorder.isRecording) {
                recorder.releaseAndDelete()
                isRecording = false
                isPaused = false
                recordingElapsedMs = 0L
            }
            delay(80L)
            runCatching { textFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(isRecording, isPaused) {
        while (isRecording && !isPaused) {
            recordingElapsedMs = recorder.elapsedMs()
            delay(200L)
        }
        if (isRecording) {
            recordingElapsedMs = recorder.elapsedMs()
        }
    }

    suspend fun applyClipboard(showEmptyHint: Boolean) {
        val payload = readClipboardPayload(context)
        if (payload.isEmpty) {
            if (showEmptyHint) {
                errorMessage = "剪贴板为空"
            }
            return
        }
        errorMessage = null
        if (payload.text.isNotBlank()) {
            textInput = if (textInput.isBlank()) {
                payload.text
            } else if (payload.text in textInput) {
                textInput
            } else {
                "$textInput\n${payload.text}"
            }
        }
        if (payload.imageBytes != null) {
            attachedImageBytes = payload.imageBytes
            attachedImageMime = payload.imageMime
            attachedPreview = payload.previewBitmap
        }
    }

    LaunchedEffect(pendingAutoClipboard, windowFocused) {
        if (pendingAutoClipboard && windowFocused) {
            // Brief settle delay so Android 10+ window focus reaches ClipboardService
            delay(60L)
            applyClipboard(showEmptyHint = true)
            pendingAutoClipboard = false
        }
    }

    val parsedInput = remember(textInput) { QuickCaptureHelper.parseQuickInput(textInput) }
    var cachedVoiceAudio by remember(launchToken) { mutableStateOf<Pair<ByteArray, Long>?>(null) }

    fun triggerSaveSafe() {
        if (saving) return
        val voiceReady = activeTab == QUICK_MODE_VOICE && (isRecording || cachedVoiceAudio != null)
        val textReady = activeTab != QUICK_MODE_VOICE && (textInput.isNotBlank() || attachedImageBytes != null)
        if (!voiceReady && !textReady) return

        if (requiresPasswordUnlock && passwordInput.isEmpty()) {
            errorMessage = "请输入密码"
            runCatching { passwordFocusRequester.requestFocus() }
            return
        }
        errorMessage = null
        saving = true
        scope.launch {
            val pw = if (requiresPasswordUnlock) passwordInput else null
            val result = if (activeTab == QUICK_MODE_VOICE) {
                val audioPair = cachedVoiceAudio ?: recorder.stopAndReadBytes()?.also {
                    cachedVoiceAudio = it
                }
                isRecording = false
                isPaused = false
                if (audioPair == null) {
                    Result.failure(IllegalStateException("录音为空"))
                } else {
                    onUnlockAndSaveVoice(
                        pw,
                        audioPair.first,
                        audioPair.second,
                        textInput,
                        appendToDaily,
                    )
                }
            } else {
                onUnlockAndSaveText(
                    pw,
                    textInput,
                    attachedImageBytes,
                    attachedImageMime,
                    appendToDaily,
                )
            }
            saving = false
            result.onSuccess { savedNote ->
                cachedVoiceAudio = null
                onSaved(savedNote)
            }.onFailure { err ->
                errorMessage = when (err) {
                    is VaultAuthException -> "密码错误"
                    else -> err.message ?: "保存失败"
                }
            }
        }
    }

    val saveEnabled = !saving && (
        (activeTab == QUICK_MODE_VOICE && (isRecording || cachedVoiceAudio != null)) ||
            (activeTab != QUICK_MODE_VOICE && (textInput.isNotBlank() || attachedImageBytes != null))
        )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RunNoteRadii.modal),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        shadowElevation = 12.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Top bar: 速记 / 录音 / 剪贴板 + Close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickModePill(
                    selected = activeTab == QUICK_MODE_TEXT,
                    icon = Icons.Rounded.Edit,
                    label = "速记",
                    onClick = {
                        if (!saving && activeTab != QUICK_MODE_TEXT) {
                            cachedVoiceAudio = null
                            activeTab = QUICK_MODE_TEXT
                            errorMessage = null
                        }
                    },
                )
                QuickModePill(
                    selected = activeTab == QUICK_MODE_VOICE,
                    icon = Icons.Rounded.Mic,
                    label = "录音",
                    onClick = {
                        if (!saving && activeTab != QUICK_MODE_VOICE) {
                            activeTab = QUICK_MODE_VOICE
                            errorMessage = null
                        }
                    },
                )
                if (activeTab == QUICK_MODE_TEXT) {
                    Surface(
                        onClick = {
                            if (!saving) {
                                scope.launch { applyClipboard(showEmptyHint = true) }
                            }
                        },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.bgInset,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = "剪贴板",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "剪贴板",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(
                    onClick = { if (!saving) onDismiss() },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = colors.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (activeTab == QUICK_MODE_VOICE) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.card),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isRecording && !isPaused -> colors.danger
                                        cachedVoiceAudio != null || isPaused -> colors.amber
                                        else -> colors.textMuted
                                    }
                                ),
                        )
                        val shownMs = cachedVoiceAudio?.second ?: recordingElapsedMs
                        Text(
                            text = formatAudioDurationMs(shownMs),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (micPermissionDenied) {
                            TextButton(
                                onClick = {
                                    runCatching {
                                        val intent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(intent)
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("去授权", color = colors.accent)
                            }
                        } else if (isRecording) {
                            IconButton(
                                onClick = {
                                    if (isPaused) {
                                        recorder.resume()
                                    } else {
                                        recorder.pause()
                                    }
                                    isPaused = recorder.isPaused
                                    recordingElapsedMs = recorder.elapsedMs()
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = if (isPaused) "继续" else "暂停",
                                    tint = colors.accent,
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = textInput,
                onValueChange = {
                    textInput = it
                    if (errorMessage != null) errorMessage = null
                },
                placeholder = {
                    Text("随手记…", color = colors.textMuted)
                },
                minLines = if (activeTab == QUICK_MODE_VOICE) 1 else 3,
                maxLines = if (activeTab == QUICK_MODE_VOICE) 2 else 6,
                shape = RoundedCornerShape(RunNoteRadii.card),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderSubtle,
                    focusedContainerColor = colors.bgInset,
                    unfocusedContainerColor = colors.bgInset,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(textFocusRequester),
            )

            if (parsedInput.tags.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    parsedInput.tags.forEach { tag ->
                        TagChip(text = "#$tag")
                    }
                }
            }

            if (attachedImageBytes != null) {
                Surface(
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    color = colors.bgInset,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val bmp = attachedPreview
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "图片",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(RunNoteRadii.xs)),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(RunNoteRadii.xs))
                                    .background(colors.accentSoft),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("图片", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                            }
                        }
                        IconButton(
                            onClick = {
                                attachedImageBytes = null
                                attachedPreview = null
                            },
                            modifier = Modifier.size(26.dp),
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

            if (requiresPasswordUnlock) {
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = {
                        passwordInput = it
                        if (errorMessage != null) errorMessage = null
                    },
                    placeholder = {
                        Text("密码", color = colors.textMuted)
                    },
                    singleLine = true,
                    visualTransformation = if (showPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { triggerSaveSafe() }),
                    shape = RoundedCornerShape(RunNoteRadii.sm),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderSubtle,
                        focusedContainerColor = colors.bgInset,
                        unfocusedContainerColor = colors.bgInset,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        cursorColor = colors.accent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(passwordFocusRequester),
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.danger,
                )
            }

            // Bottom bar: 今日汇总 toggle chip + 保存 button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                FilterChip(
                    selected = appendToDaily,
                    onClick = {
                        val next = !appendToDaily
                        appendToDaily = next
                        prefs.edit().putBoolean(PREF_APPEND_DAILY, next).apply()
                    },
                    leadingIcon = if (appendToDaily) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = colors.accent,
                            )
                        }
                    } else null,
                    label = { Text("今日汇总") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.bgInset,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accent,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = appendToDaily,
                        borderColor = colors.borderSubtle,
                        selectedBorderColor = colors.accent.copy(alpha = 0.4f),
                    ),
                )

                Button(
                    onClick = { triggerSaveSafe() },
                    enabled = saveEnabled,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
                ) {
                    if (saving) {
                        CircularProgressIndicator(
                            color = colors.onAccent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = "保存",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickModePill(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = if (selected) colors.accentSoft else colors.bgInset,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) colors.accent.copy(alpha = 0.4f) else colors.borderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) colors.accent else colors.textSecondary,
            )
        }
    }
}
