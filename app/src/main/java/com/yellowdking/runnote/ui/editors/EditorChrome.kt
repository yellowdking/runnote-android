package com.yellowdking.runnote.ui.editors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.offline.OfflineTtsPlayer
import com.yellowdking.runnote.core.offline.TtsPlaybackState
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteVersion
import com.yellowdking.runnote.data.NoteVersionSummary
import com.yellowdking.runnote.data.Notebook
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.extractSearchAndExcerpt
import com.yellowdking.runnote.data.parseVoiceNoteContent
import com.yellowdking.runnote.data.stripHtml
import com.yellowdking.runnote.ui.components.NoteTypeBadge
import com.yellowdking.runnote.ui.components.TagChip
import com.yellowdking.runnote.ui.theme.RunNoteRadii
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class ActiveEditorFlushRegistry {
    @Volatile var discardOnDispose: Boolean = false
    private val flushCallbacks = CopyOnWriteArrayList<() -> Unit>()
    private val recordingFinalizers = CopyOnWriteArrayList<() -> Unit>()

    fun registerFlush(cb: () -> Unit): () -> Unit {
        flushCallbacks.add(cb)
        return { flushCallbacks.remove(cb) }
    }

    fun registerRecordingFinalizer(cb: () -> Unit): () -> Unit {
        recordingFinalizers.add(cb)
        return { recordingFinalizers.remove(cb) }
    }

    fun finalizeActiveRecordings() {
        if (discardOnDispose) return
        for (cb in recordingFinalizers) {
            runCatching { cb() }
        }
    }

    fun flushAll() {
        finalizeActiveRecordings()
        for (cb in flushCallbacks) {
            runCatching { cb() }
        }
    }
}

data class EditorChromeHost(
    val vault: VaultManager? = null,
    val flushRegistry: ActiveEditorFlushRegistry = ActiveEditorFlushRegistry(),
    val enqueueSaveTask: (((suspend () -> Unit)) -> Unit)? = null,
    val awaitPendingSave: (suspend () -> Unit)? = null,
    val onFlushPending: (() -> Unit)? = null,
    val onShareText: (() -> Unit)? = null,
    val onExportPdf: (() -> Unit)? = null,
    val onExportLongImage: (() -> Unit)? = null,
    val onNoteRestored: ((Note) -> Unit)? = null,
    val onRestoreFromTrash: (() -> Unit)? = null,
    val onPermanentDelete: (() -> Unit)? = null,
    val onOpenNoteById: ((String) -> Unit)? = null,
    val onOpenOrCreateWikiLink: ((String) -> Unit)? = null,
    val isNoteLockedConfig: Boolean = false,
    val onLockActionClick: (() -> Unit)? = null,
)

val LocalEditorChromeHost = staticCompositionLocalOf { EditorChromeHost() }

class FullscreenOverlayHostState {
    internal data class Entry(
        val key: Any,
        val content: @Composable () -> Unit,
    )

    internal val entries = mutableStateListOf<Entry>()

    fun setOverlay(key: Any, content: @Composable () -> Unit) {
        val idx = entries.indexOfFirst { it.key == key }
        if (idx >= 0) {
            if (entries[idx].content !== content) {
                entries[idx] = Entry(key, content)
            }
        } else {
            entries.add(Entry(key, content))
        }
    }

    fun removeOverlay(key: Any) {
        entries.removeAll { it.key == key }
    }
}

val LocalFullscreenOverlayHost = staticCompositionLocalOf<FullscreenOverlayHostState?> { null }

@Composable
internal fun FullscreenOverlayPortal(
    key: Any,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val host = LocalFullscreenOverlayHost.current
    if (host == null || !enabled) {
        content()
        return
    }
    SideEffect {
        host.setOverlay(key, content)
    }
    DisposableEffect(host, key) {
        host.setOverlay(key, content)
        onDispose {
            host.removeOverlay(key)
        }
    }
}

@Composable
fun ProvideEditorChromeHost(
    host: EditorChromeHost,
    content: @Composable () -> Unit,
) {
    val overlayHost = remember { FullscreenOverlayHostState() }
    val ttsState by OfflineTtsPlayer.state.collectAsState()
    val context = LocalContext.current

    DisposableEffect(Unit) {
        onDispose {
            OfflineTtsPlayer.stop()
        }
    }

    CompositionLocalProvider(
        LocalEditorChromeHost provides host,
        LocalFullscreenOverlayHost provides overlayHost,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            content()
            if (ttsState.active) {
                FloatingTtsPlaybackBar(
                    state = ttsState,
                    onTogglePlayPause = { OfflineTtsPlayer.pauseOrResume(context) },
                    onCycleSpeed = { OfflineTtsPlayer.cycleSpeed(context) },
                    onStop = { OfflineTtsPlayer.stop() },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 56.dp),
                )
            }
            for (entry in overlayHost.entries) {
                key(entry.key) {
                    entry.content()
                }
            }
        }
    }
}

private fun extractReadableTextForTts(note: Note): String {
    val titlePart = note.title.trim().takeIf { it.isNotEmpty() && !it.startsWith("未命名") }.orEmpty()
    val bodyPart = when (note.type) {
        "text" -> {
            val md = note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val html = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
            md.ifBlank { stripHtml(html) }
        }
        "voice" -> {
            val vc = parseVoiceNoteContent(note.content)
            listOf(vc.transcript.trim(), vc.summaryNote.trim())
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        }
        else -> extractSearchAndExcerpt(note).first
    }
    return listOf(titlePart, bodyPart)
        .filter { it.isNotBlank() }
        .joinToString("\n")
        .trim()
}

@Composable
private fun FloatingTtsPlaybackBar(
    state: TtsPlaybackState,
    onTogglePlayPause: () -> Unit,
    onCycleSpeed: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunNoteTheme.colors
    Surface(
        shape = RoundedCornerShape(RunNoteRadii.pill),
        color = colors.bgSurface,
        border = BorderStroke(1.dp, colors.border),
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = "朗读",
                tint = colors.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = if (state.totalChunks > 1) {
                    "朗读 ${state.currentIndex + 1}/${state.totalChunks}"
                } else {
                    "朗读"
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Surface(
                shape = RoundedCornerShape(RunNoteRadii.pill),
                color = colors.bgInset,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier
                    .clip(RoundedCornerShape(RunNoteRadii.pill))
                    .clickable(onClick = onCycleSpeed),
            ) {
                val speedTxt = if (state.speed == 1.0f) "1.0x" else if (state.speed == 1.25f) "1.25x" else "1.5x"
                Text(
                    text = speedTxt,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            IconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (state.playing) "暂停" else "继续",
                    tint = colors.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = onStop,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = "停止",
                    tint = colors.textMuted,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorTopBar(
    note: Note,
    notebooks: List<Notebook>,
    saveStatusText: String,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onUpdateNoteMeta: (Note) -> Unit,
    onDeleteNote: () -> Unit,
    vault: VaultManager? = null,
    onShareText: (() -> Unit)? = null,
    onExportPdf: (() -> Unit)? = null,
    onExportLongImage: (() -> Unit)? = null,
    onNoteRestored: ((Note) -> Unit)? = null,
    onRestoreFromTrash: (() -> Unit)? = null,
    onPermanentDelete: (() -> Unit)? = null,
    onFlushPending: (() -> Unit)? = null,
    onLockActionClick: (() -> Unit)? = null,
    extraActions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    val colors = RunNoteTheme.colors
    val host = LocalEditorChromeHost.current
    val effVault = vault ?: host.vault
    val effAwaitPendingSave = host.awaitPendingSave
    val effOnFlushPending = onFlushPending ?: host.onFlushPending
    val effOnShareText = onShareText ?: host.onShareText
    val effOnExportPdf = onExportPdf ?: host.onExportPdf
    val effOnExportLongImage = onExportLongImage ?: host.onExportLongImage
    val effOnNoteRestored = onNoteRestored ?: host.onNoteRestored
    val effOnRestoreFromTrash = onRestoreFromTrash ?: host.onRestoreFromTrash
    val effOnPermanentDelete = onPermanentDelete ?: host.onPermanentDelete
    val effOnLockActionClick = onLockActionClick ?: host.onLockActionClick
    val hasNoteLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null || host.isNoteLockedConfig

    var menuExpanded by remember { mutableStateOf(false) }
    var showMetaSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showPermanentDeleteConfirm by remember { mutableStateOf(false) }
    var presentingNote by remember { mutableStateOf<Note?>(null) }
    val topBarScope = rememberCoroutineScope()
    val context = LocalContext.current
    val ttsState by OfflineTtsPlayer.state.collectAsState()

    fun triggerReadAloud() {
        effOnFlushPending?.invoke()
        topBarScope.launch {
            effAwaitPendingSave?.invoke()
            val fresh = withContext(Dispatchers.IO) {
                if (effVault != null) {
                    if (runCatching { effVault.isNoteLockedEffective(note.id) }.getOrDefault(false)) {
                        null
                    } else {
                        runCatching { effVault.getNote(note.id) }.getOrNull() ?: note
                    }
                } else {
                    note
                }
            } ?: return@launch
            val speakText = extractReadableTextForTts(fresh)
            if (speakText.isNotBlank()) {
                OfflineTtsPlayer.toggleSpeak(context, fresh.id, speakText)
            }
        }
    }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.bgApp,
            titleContentColor = colors.textPrimary,
        ),
        navigationIcon = {
            IconButton(
                onClick = {
                    effOnFlushPending?.invoke()
                    onBack()
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = colors.textPrimary,
                )
            }
        },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NoteTypeBadge(note.type)
                if (!note.trashed && hasNoteLock) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.accentSoft,
                        modifier = if (effOnLockActionClick != null) {
                            Modifier
                                .clip(RoundedCornerShape(RunNoteRadii.pill))
                                .clickable {
                                    effOnFlushPending?.invoke()
                                    effOnLockActionClick()
                                }
                        } else {
                            Modifier
                        },
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = "已加锁",
                                tint = colors.accent,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
                if (note.trashed) {
                    Surface(
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        color = colors.danger.copy(alpha = 0.12f),
                    ) {
                        Text(
                            text = "废纸篓",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.danger,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                } else if (saveStatusText.isNotEmpty()) {
                    Text(
                        text = saveStatusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = {
            if (note.trashed) {
                if (effOnRestoreFromTrash != null) {
                    IconButton(
                        onClick = effOnRestoreFromTrash,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestoreFromTrash,
                            contentDescription = "恢复笔记",
                            tint = colors.accent,
                        )
                    }
                }
                if (effOnPermanentDelete != null) {
                    IconButton(
                        onClick = { showPermanentDeleteConfirm = true },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "彻底删除",
                            tint = colors.danger,
                        )
                    }
                }
            } else {
                extraActions?.invoke(this)
                if (extraActions == null) {
                    IconButton(
                        onClick = { triggerReadAloud() },
                        modifier = Modifier.size(38.dp),
                    ) {
                        val isSpeakingThis = ttsState.active && ttsState.noteId == note.id
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "朗读",
                            tint = if (isSpeakingThis) colors.accent else colors.textPrimary,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        onUpdateNoteMeta(note.copy(favorite = !note.favorite))
                    },
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = if (note.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = "星标",
                        tint = if (note.favorite) colors.amber else colors.textMuted,
                    )
                }
                IconButton(
                    onClick = {
                        effOnFlushPending?.invoke()
                        onShare()
                    },
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "分享",
                        tint = colors.textPrimary,
                    )
                }
            }

            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = colors.textPrimary,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = colors.bgSurface,
            ) {
                if (note.trashed) {
                    if (effOnRestoreFromTrash != null) {
                        DropdownMenuItem(
                            text = { Text("恢复笔记", color = colors.accent) },
                            leadingIcon = {
                                Icon(Icons.Rounded.RestoreFromTrash, contentDescription = null, tint = colors.accent)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnRestoreFromTrash()
                            },
                        )
                    }
                    if (effOnPermanentDelete != null) {
                        DropdownMenuItem(
                            text = { Text("彻底删除", color = colors.danger) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger)
                            },
                            onClick = {
                                menuExpanded = false
                                showPermanentDeleteConfirm = true
                            },
                        )
                    }
                    if (effVault != null) {
                        DropdownMenuItem(
                            text = { Text("版本历史", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.History, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                showHistorySheet = true
                            },
                        )
                    }
                } else {
                    val isSpeakingThis = ttsState.active && ttsState.noteId == note.id
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isSpeakingThis) "停止朗读" else "朗读",
                                color = if (isSpeakingThis) colors.accent else colors.textPrimary,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isSpeakingThis) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = null,
                                tint = if (isSpeakingThis) colors.accent else colors.textSecondary,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            if (isSpeakingThis) {
                                OfflineTtsPlayer.stop()
                            } else {
                                triggerReadAloud()
                            }
                        },
                    )
                    if (effVault != null) {
                        DropdownMenuItem(
                            text = { Text("预览", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Slideshow,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                topBarScope.launch {
                                    effAwaitPendingSave?.invoke()
                                    val fresh = withContext(Dispatchers.IO) {
                                        if (runCatching { effVault.isNoteLockedEffective(note.id) }.getOrDefault(false)) {
                                            null
                                        } else {
                                            runCatching { effVault.getNote(note.id) }.getOrNull() ?: note
                                        }
                                    } ?: return@launch
                                    presentingNote = fresh
                                }
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (note.pinned) "取消置顶" else "置顶",
                                color = if (note.pinned) colors.accent else colors.textPrimary,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = if (note.pinned) colors.accent else colors.textSecondary,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onUpdateNoteMeta(note.copy(pinned = !note.pinned))
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (note.favorite) "取消星标" else "星标",
                                color = if (note.favorite) colors.amber else colors.textPrimary,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (note.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = null,
                                tint = if (note.favorite) colors.amber else colors.textSecondary,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onUpdateNoteMeta(note.copy(favorite = !note.favorite))
                        },
                    )
                    if (effOnLockActionClick != null) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (hasNoteLock) "已加锁" else "加锁",
                                    color = if (hasNoteLock) colors.accent else colors.textPrimary,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (hasNoteLock) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                                    contentDescription = null,
                                    tint = if (hasNoteLock) colors.accent else colors.textSecondary,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                effOnLockActionClick()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("笔记本与标签", color = colors.textPrimary) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Folder, contentDescription = null, tint = colors.textSecondary)
                        },
                        onClick = {
                            menuExpanded = false
                            showMetaSheet = true
                        },
                    )
                    if (effVault != null) {
                        DropdownMenuItem(
                            text = { Text("版本历史", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.History, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                showHistorySheet = true
                            },
                        )
                    }
                    if (effOnExportPdf != null) {
                        DropdownMenuItem(
                            text = { Text("导出 PDF", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                effOnExportPdf()
                            },
                        )
                    }
                    if (effOnExportLongImage != null) {
                        DropdownMenuItem(
                            text = { Text("导出长图", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                effOnExportLongImage()
                            },
                        )
                    }
                    if (effOnShareText != null) {
                        DropdownMenuItem(
                            text = { Text("分享导出", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(Icons.Rounded.IosShare, contentDescription = null, tint = colors.textSecondary)
                            },
                            onClick = {
                                menuExpanded = false
                                effOnFlushPending?.invoke()
                                effOnShareText()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("移入废纸篓", color = colors.danger) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger)
                        },
                        onClick = {
                            menuExpanded = false
                            host.flushRegistry.discardOnDispose = true
                            effOnFlushPending?.invoke()
                            onDeleteNote()
                        },
                    )
                }
            }
        },
    )

    if (showMetaSheet) {
        NotebookAndTagsSheet(
            note = note,
            notebooks = notebooks,
            onUpdateNoteMeta = onUpdateNoteMeta,
            onDismiss = { showMetaSheet = false },
        )
    }

    if (showHistorySheet && effVault != null) {
        VersionHistorySheet(
            noteId = note.id,
            vault = effVault,
            awaitPendingSave = effAwaitPendingSave,
            onFlushPending = effOnFlushPending,
            onNoteRestored = { restored ->
                showHistorySheet = false
                effOnNoteRestored?.invoke(restored)
            },
            onDismiss = { showHistorySheet = false },
        )
    }

    presentingNote?.let { targetNote ->
        if (effVault != null) {
            NotePresentationModal(
                note = targetNote,
                vault = effVault,
                onDismiss = { presentingNote = null },
            )
        }
    }

    if (showPermanentDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showPermanentDeleteConfirm = false },
            containerColor = colors.bgSurface,
            title = {
                SyncDialogWindowSecureFlag()
                Text("彻底删除", color = colors.textPrimary)
            },
            text = { Text("删除后无法恢复。", color = colors.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPermanentDeleteConfirm = false
                        host.flushRegistry.discardOnDispose = true
                        effOnPermanentDelete?.invoke()
                    },
                ) {
                    Text("删除", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPermanentDeleteConfirm = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NotebookAndTagsSheet(
    note: Note,
    notebooks: List<Notebook>,
    onUpdateNoteMeta: (Note) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    var newTag by remember { mutableStateOf("") }

    fun commitPendingTags() {
        val parts = newTag.split(Regex("[\\s,，]+"))
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotEmpty() }
        if (parts.isNotEmpty()) {
            val nextTags = (note.tags + parts).distinct()
            if (nextTags != note.tags) {
                onUpdateNoteMeta(note.copy(tags = nextTags))
            }
        }
        newTag = ""
    }

    ModalBottomSheet(
        onDismissRequest = {
            commitPendingTags()
            onDismiss()
        },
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
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("笔记本与标签", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                TextButton(
                    onClick = {
                        commitPendingTags()
                        onDismiss()
                    },
                ) {
                    Text("完成", color = colors.accent)
                }
            }

            Text("笔记本", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
            val unknownNotebook = note.notebookId != null && notebooks.none { it.id == note.notebookId }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = note.notebookId == null,
                    onClick = { onUpdateNoteMeta(note.copy(notebookId = null)) },
                    label = { Text("未分类") },
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentSoft,
                        selectedLabelColor = colors.accent,
                    ),
                )
                if (unknownNotebook) {
                    FilterChip(
                        selected = true,
                        onClick = {},
                        label = { Text("未归属") },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                        ),
                    )
                }
                notebooks.forEach { nb ->
                    FilterChip(
                        selected = note.notebookId == nb.id,
                        onClick = { onUpdateNoteMeta(note.copy(notebookId = nb.id)) },
                        label = { Text(nb.name) },
                        shape = RoundedCornerShape(RunNoteRadii.pill),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentSoft,
                            selectedLabelColor = colors.accent,
                        ),
                    )
                }
            }

            Text("标签", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
            if (note.tags.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    note.tags.forEach { tag ->
                        TagChip(
                            tag = tag,
                            onRemove = {
                                onUpdateNoteMeta(note.copy(tags = note.tags.filterNot { it == tag }))
                            },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = newTag,
                onValueChange = { newTag = it },
                placeholder = { Text("添加标签", color = colors.textMuted) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { commitPendingTags() }) {
                        Icon(Icons.Rounded.Add, contentDescription = "添加", tint = colors.accent)
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commitPendingTags() }),
                shape = RoundedCornerShape(RunNoteRadii.sm),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.border,
                    focusedContainerColor = colors.bgInset,
                    unfocusedContainerColor = colors.bgInset,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VersionHistorySheet(
    noteId: String,
    vault: VaultManager,
    awaitPendingSave: (suspend () -> Unit)? = null,
    onFlushPending: (() -> Unit)? = null,
    onNoteRestored: (Note) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RunNoteTheme.colors
    val scope = rememberCoroutineScope()

    var versions by remember(noteId) { mutableStateOf<List<NoteVersionSummary>>(emptyList()) }
    var loading by remember(noteId) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var previewingVersion by remember(noteId) { mutableStateOf<NoteVersion?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(noteId, refreshKey) {
        loading = true
        awaitPendingSave?.invoke()
        val res = withContext(Dispatchers.IO) {
            runCatching { vault.listNoteHistory(noteId) }
        }
        res.onSuccess {
            versions = it
            statusMsg = null
        }.onFailure {
            statusMsg = it.message ?: "加载失败"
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("历史版本", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                OutlinedButton(
                    enabled = !busy,
                    shape = RoundedCornerShape(RunNoteRadii.pill),
                    onClick = {
                        onFlushPending?.invoke()
                        scope.launch {
                            busy = true
                            awaitPendingSave?.invoke()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.createNoteSnapshot(noteId, "手动") }
                            }
                            busy = false
                            res.onSuccess {
                                statusMsg = "已保存快照"
                                refreshKey++
                            }.onFailure {
                                statusMsg = it.message ?: "保存失败"
                            }
                        }
                    },
                ) {
                    Text("保存快照", color = colors.accent)
                }
            }

            if (!statusMsg.isNullOrBlank()) {
                Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = colors.accent)
            }

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(26.dp))
                }
            } else if (versions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("暂无历史版本", style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(versions, key = { it.versionId }) { ver ->
                        val badgeLabel = ver.label.trim().ifEmpty { if (!ver.auto) "手动" else "" }
                        Surface(
                            shape = RoundedCornerShape(RunNoteRadii.card),
                            color = colors.bgInset,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(RunNoteRadii.card))
                                .clickable(enabled = !busy && !previewLoading) {
                                    scope.launch {
                                        previewLoading = true
                                        val loaded = withContext(Dispatchers.IO) {
                                            runCatching { vault.getNoteVersion(noteId, ver.versionId) }.getOrNull()
                                        }
                                        previewLoading = false
                                        if (loaded != null) {
                                            previewingVersion = loaded
                                        } else {
                                            statusMsg = "读取版本失败"
                                        }
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = formatVersionTime(ver.createdAt),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.textPrimary,
                                        )
                                        if (badgeLabel.isNotEmpty()) {
                                            Surface(
                                                shape = RoundedCornerShape(RunNoteRadii.pill),
                                                color = colors.bgSurface,
                                            ) {
                                                Text(
                                                    text = badgeLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.textMuted,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = ver.title.ifBlank { "未命名笔记" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (ver.excerpt.isNotBlank()) {
                                        Text(
                                            text = ver.excerpt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "›",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textMuted,
                                )
                            }
                        }
                    }
                }
            }

            if (previewLoading) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }

    previewingVersion?.let { target ->
        HistoryPreviewModal(
            version = target,
            formattedTime = formatVersionTime(target.createdAt),
            vault = vault,
            busy = busy,
            onBack = { previewingVersion = null },
            onConfirmRestore = {
                onFlushPending?.invoke()
                scope.launch {
                    busy = true
                    awaitPendingSave?.invoke()
                    val res = withContext(Dispatchers.IO) {
                        runCatching { vault.restoreNoteVersion(noteId, target.versionId) }
                    }
                    busy = false
                    res.onSuccess { restored ->
                        previewingVersion = null
                        onNoteRestored(restored)
                    }.onFailure {
                        statusMsg = it.message ?: "恢复失败"
                    }
                }
            },
        )
    }
}

private fun formatVersionTime(iso: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val instant = Instant.parse(iso)
        val local = instant.atZone(ZoneId.systemDefault()).toLocalDateTime()
        local.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    }.getOrDefault(iso.take(19))
}

/**
 * Keeps bottom toolbars above Android's bottom gesture app-switch strip even when
 * custom ROMs hide the gesture indicator pill (reporting navigationBars.bottom == 0),
 * while sitting flush atop the software keyboard when IME is visible.
 */
@Composable
internal fun Modifier.bottomEditorSafePadding(minGestureClearance: Dp = 26.dp): Modifier {
    val density = LocalDensity.current
    val imeBottom = WindowInsets.ime.getBottom(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val sysGestureBottom = WindowInsets.systemGestures.getBottom(density)
    val tappableBottom = WindowInsets.tappableElement.getBottom(density)
    val minClearPx = with(density) { minGestureClearance.roundToPx() }
    val imeThresholdPx = navBottom + with(density) { 48.dp.roundToPx() }
    val safeBottomPx = if (imeBottom > imeThresholdPx) {
        imeBottom
    } else {
        maxOf(navBottom, sysGestureBottom, tappableBottom, minClearPx)
    }
    return this.padding(bottom = with(density) { safeBottomPx.toDp() })
}
