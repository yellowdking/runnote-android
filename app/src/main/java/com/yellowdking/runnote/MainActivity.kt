package com.yellowdking.runnote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.yellowdking.runnote.data.AppConfig
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.data.VaultAuthException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.makeNoteSummary
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.editors.MindMapViewer
import com.yellowdking.runnote.ui.editors.SketchCanvasEditor
import com.yellowdking.runnote.ui.editors.TextNoteEditor
import com.yellowdking.runnote.ui.editors.TopologyViewer
import com.yellowdking.runnote.ui.screens.AuthScreen
import com.yellowdking.runnote.ui.screens.NoteListScreen
import com.yellowdking.runnote.ui.screens.SettingsScreen
import com.yellowdking.runnote.ui.sync.ShareSyncSheet
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface AppRoute {
    data object List : AppRoute
    data class Editor(val note: Note) : AppRoute
    data object Settings : AppRoute
}

class MainActivity : ComponentActivity() {
    private lateinit var vault: VaultManager
    private lateinit var syncEngine: SyncEngine
    private var backgroundAtMs: Long = 0L
    private var lockTrigger by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        vault = VaultManager(File(filesDir, "RunNoteConfig"))
        val tempDir = File(cacheDir, "synctool_tmp").apply { mkdirs() }
        syncEngine = SyncEngine(vault, tempDir)

        setContent {
            RunNoteApp(
                vault = vault,
                syncEngine = syncEngine,
                lockTrigger = lockTrigger,
            )
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundAtMs = System.currentTimeMillis()
    }

    override fun onStart() {
        super.onStart()
        val bg = backgroundAtMs
        backgroundAtMs = 0L
        if (bg > 0L && ::vault.isInitialized) {
            val status = runCatching { vault.status() }.getOrNull() ?: return
            if (status.unlocked && status.authMode == "password") {
                val idleMin = runCatching { vault.getConfig().idleLockMin }.getOrDefault(0)
                if (idleMin > 0 && System.currentTimeMillis() - bg >= idleMin * 60_000L) {
                    vault.lock()
                    lockTrigger++
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::syncEngine.isInitialized) {
            syncEngine.close()
        }
        if (::vault.isInitialized) {
            vault.forceClearMemory()
        }
    }
}

@Composable
private fun RunNoteApp(
    vault: VaultManager,
    syncEngine: SyncEngine,
    lockTrigger: Int,
) {
    val scope = rememberCoroutineScope()
    var vaultStatus by remember { mutableStateOf(vault.status()) }
    var initializing by remember { mutableStateOf(true) }
    var config by remember { mutableStateOf(AppConfig()) }
    var authError by remember { mutableStateOf<String?>(null) }
    var authBusy by remember { mutableStateOf(false) }

    var route by remember { mutableStateOf<AppRoute>(AppRoute.List) }
    var notes by remember { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<SearchResult>?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf<String?>(null) }
    var selectedNotebookId by remember { mutableStateOf<String?>(null) }
    var favoriteOnly by remember { mutableStateOf(false) }
    var trashedOnly by remember { mutableStateOf(false) }

    var inboxCount by remember { mutableIntStateOf(0) }
    var showShareSheet by remember { mutableStateOf(false) }
    var shareTargetNote by remember { mutableStateOf<NoteSummary?>(null) }

    suspend fun refreshData() {
        val status = withContext(Dispatchers.IO) { vault.status() }
        vaultStatus = status
        if (!status.unlocked) return
        withContext(Dispatchers.IO) {
            config = vault.getConfig()
            notes = vault.listNotes(
                trashed = trashedOnly,
                type = selectedType,
                notebookId = selectedNotebookId,
                favoriteOnly = favoriteOnly,
            )
            searchResults = if (searchQuery.isNotBlank()) {
                vault.searchNotes(searchQuery)
            } else {
                null
            }
        }
    }

    suspend fun refreshInboxBadge() {
        if (!vaultStatus.unlocked) return
        syncEngine.listInbox().onSuccess { items ->
            inboxCount = items.size
        }
    }

    // Auto-init local mode on first launch, auto-unlock local mode, or handle background lock
    LaunchedEffect(lockTrigger) {
        val st = withContext(Dispatchers.IO) {
            val current = vault.status()
            when {
                !current.exists -> runCatching { vault.initVault("local", "") }.getOrDefault(current)
                !current.unlocked && current.authMode == "local" -> runCatching { vault.unlock("") }.getOrDefault(current)
                else -> current
            }
        }
        vaultStatus = st
        if (!st.unlocked) {
            syncEngine.lock()
            route = AppRoute.List
        } else {
            refreshData()
            refreshInboxBadge()
        }
        initializing = false
    }

    // Refresh list when filters change
    LaunchedEffect(vaultStatus.unlocked, searchQuery, selectedType, selectedNotebookId, favoriteOnly, trashedOnly) {
        if (vaultStatus.unlocked) {
            refreshData()
        }
    }

    RunNoteTheme(themeMode = config.theme) {
        if (initializing && !vaultStatus.unlocked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(RunNoteTheme.colors.bgApp),
            )
            return@RunNoteTheme
        }

        if (!vaultStatus.unlocked) {
            AuthScreen(
                status = vaultStatus,
                errorMessage = authError,
                busy = authBusy,
                onInitPassword = { pw ->
                    scope.launch {
                        authBusy = true
                        authError = null
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.initVault("password", pw) }
                        }
                        authBusy = false
                        res.onSuccess {
                            vaultStatus = it
                            refreshData()
                            refreshInboxBadge()
                        }.onFailure { err ->
                            authError = err.message ?: "初始化失败"
                        }
                    }
                },
                onInitLocal = {
                    scope.launch {
                        authBusy = true
                        authError = null
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.initVault("local", "") }
                        }
                        authBusy = false
                        res.onSuccess {
                            vaultStatus = it
                            refreshData()
                            refreshInboxBadge()
                        }.onFailure { err ->
                            authError = err.message ?: "初始化失败"
                        }
                    }
                },
                onUnlock = { pw ->
                    scope.launch {
                        authBusy = true
                        authError = null
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.unlock(pw) }
                        }
                        authBusy = false
                        res.onSuccess {
                            vaultStatus = it
                            refreshData()
                            refreshInboxBadge()
                        }.onFailure { err ->
                            authError = if (err is VaultAuthException) "密码不正确" else (err.message ?: "解锁失败")
                        }
                    }
                },
            )
            return@RunNoteTheme
        }

        BackHandler(enabled = route !is AppRoute.List) {
            route = AppRoute.List
            scope.launch { refreshData() }
        }

        when (val currentRoute = route) {
            is AppRoute.List -> {
                NoteListScreen(
                    notes = notes,
                    searchResults = searchResults,
                    notebooks = config.notebooks,
                    searchQuery = searchQuery,
                    selectedType = selectedType,
                    selectedNotebookId = selectedNotebookId,
                    favoriteOnly = favoriteOnly,
                    trashedOnly = trashedOnly,
                    inboxCount = inboxCount,
                    onSearchQueryChange = { searchQuery = it },
                    onSelectType = { selectedType = it },
                    onSelectNotebook = { selectedNotebookId = it },
                    onToggleFavoriteOnly = { favoriteOnly = !favoriteOnly },
                    onToggleTrashedOnly = { trashedOnly = !trashedOnly },
                    onOpenNote = { summary ->
                        scope.launch {
                            val full = withContext(Dispatchers.IO) {
                                runCatching { vault.getNote(summary.id) }.getOrNull()
                            }
                            if (full != null) {
                                route = AppRoute.Editor(full)
                            }
                        }
                    },
                    onCreateNote = { type ->
                        scope.launch {
                            val created = withContext(Dispatchers.IO) {
                                vault.createNote(type = type, notebookId = selectedNotebookId)
                            }
                            refreshData()
                            route = AppRoute.Editor(created)
                        }
                    },
                    onShareNote = { summary ->
                        shareTargetNote = summary
                        showShareSheet = true
                    },
                    onTogglePin = { summary ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val note = vault.getNote(summary.id)
                                vault.saveNote(note.copy(pinned = !note.pinned), skipAutoHistory = true)
                            }
                            refreshData()
                        }
                    },
                    onToggleFavorite = { summary ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val note = vault.getNote(summary.id)
                                vault.saveNote(note.copy(favorite = !note.favorite), skipAutoHistory = true)
                            }
                            refreshData()
                        }
                    },
                    onDuplicateNote = { summary ->
                        scope.launch {
                            withContext(Dispatchers.IO) { vault.duplicateNote(summary.id) }
                            refreshData()
                        }
                    },
                    onDeleteNote = { summary, permanent ->
                        scope.launch {
                            withContext(Dispatchers.IO) { vault.deleteNote(summary.id, permanent) }
                            refreshData()
                        }
                    },
                    onRestoreNote = { summary ->
                        scope.launch {
                            withContext(Dispatchers.IO) { vault.restoreNote(summary.id) }
                            refreshData()
                        }
                    },
                    onOpenSync = {
                        shareTargetNote = null
                        showShareSheet = true
                    },
                    onOpenSettings = {
                        route = AppRoute.Settings
                    },
                )
            }

            is AppRoute.Editor -> {
                val activeNote = currentRoute.note
                val onSaveNote: (Note) -> Unit = { updated ->
                    scope.launch {
                        withContext(Dispatchers.IO) { vault.saveNote(updated) }
                        refreshData()
                    }
                }
                val onDeleteActive: () -> Unit = {
                    scope.launch {
                        withContext(Dispatchers.IO) { vault.deleteNote(activeNote.id, permanent = false) }
                        route = AppRoute.List
                        refreshData()
                    }
                }
                val onShareActive: () -> Unit = {
                    shareTargetNote = makeNoteSummary(activeNote)
                    showShareSheet = true
                }
                val onBackToList: () -> Unit = {
                    route = AppRoute.List
                    scope.launch { refreshData() }
                }

                when (activeNote.type) {
                    "sketch" -> SketchCanvasEditor(
                        note = activeNote,
                        notebooks = config.notebooks,
                        onBack = onBackToList,
                        onShare = onShareActive,
                        onSaveNote = onSaveNote,
                        onDeleteNote = onDeleteActive,
                    )
                    "mindmap" -> MindMapViewer(
                        note = activeNote,
                        notebooks = config.notebooks,
                        onBack = onBackToList,
                        onShare = onShareActive,
                        onSaveNote = onSaveNote,
                        onDeleteNote = onDeleteActive,
                    )
                    "topology" -> TopologyViewer(
                        note = activeNote,
                        notebooks = config.notebooks,
                        onBack = onBackToList,
                        onShare = onShareActive,
                        onSaveNote = onSaveNote,
                        onDeleteNote = onDeleteActive,
                    )
                    else -> TextNoteEditor(
                        note = activeNote,
                        notebooks = config.notebooks,
                        ocrConfig = config.ocr,
                        vault = vault,
                        onBack = onBackToList,
                        onShare = onShareActive,
                        onSaveNote = onSaveNote,
                        onDeleteNote = onDeleteActive,
                    )
                }
            }

            is AppRoute.Settings -> {
                SettingsScreen(
                    config = config,
                    vaultStatus = vaultStatus,
                    vault = vault,
                    syncEngine = syncEngine,
                    onBack = { route = AppRoute.List },
                    onConfigUpdated = { config = it },
                    onVaultStatusUpdated = { vaultStatus = it },
                    onVaultLocked = {
                        scope.launch {
                            syncEngine.lock()
                            vault.lock()
                            vaultStatus = vault.status()
                            route = AppRoute.List
                        }
                    },
                    onBackupRestored = { restored ->
                        scope.launch {
                            vaultStatus = restored.status
                            if (!restored.needsUnlock) {
                                refreshData()
                                refreshInboxBadge()
                            } else {
                                route = AppRoute.List
                            }
                        }
                    },
                )
            }
        }

        if (showShareSheet) {
            ShareSyncSheet(
                syncEngine = syncEngine,
                noteToShare = shareTargetNote,
                onNotesChanged = {
                    scope.launch {
                        refreshData()
                        refreshInboxBadge()
                    }
                },
                onDismiss = {
                    showShareSheet = false
                    scope.launch { refreshInboxBadge() }
                },
            )
        }
    }
}
