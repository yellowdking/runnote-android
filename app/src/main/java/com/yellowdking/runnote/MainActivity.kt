package com.yellowdking.runnote

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.AppConfig
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.data.VaultAuthException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.exportNoteAsMarkdown
import com.yellowdking.runnote.data.makeNoteSummary
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.editors.EditorChromeHost
import com.yellowdking.runnote.ui.editors.MindMapViewer
import com.yellowdking.runnote.ui.editors.ProvideEditorChromeHost
import com.yellowdking.runnote.ui.editors.SketchCanvasEditor
import com.yellowdking.runnote.ui.editors.TextNoteEditor
import com.yellowdking.runnote.ui.editors.TopologyViewer
import com.yellowdking.runnote.ui.screens.AuthScreen
import com.yellowdking.runnote.ui.screens.NoteListScreen
import com.yellowdking.runnote.ui.screens.SettingsScreen
import com.yellowdking.runnote.ui.screens.UNASSIGNED_NOTEBOOK_ID
import com.yellowdking.runnote.ui.sync.ShareSyncSheet
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

private sealed interface AppRoute {
    data object List : AppRoute
    data class Editor(val note: Note) : AppRoute
    data object Settings : AppRoute
}

private class SaveCoordinator {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val mutex = Mutex()
    @Volatile var latestJob: Job? = null

    fun enqueue(block: suspend () -> Unit): Job {
        val prev = latestJob
        val job = scope.launch {
            prev?.join()
            block()
        }
        latestJob = job
        return job
    }

    suspend fun awaitIdle() {
        while (true) {
            val job = latestJob ?: break
            job.join()
            if (latestJob === job) break
        }
        mutex.withLock {}
    }

    fun close() {
        scope.cancel()
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var vault: VaultManager
    private lateinit var syncEngine: SyncEngine
    private val saveCoordinator = SaveCoordinator()
    private var backgroundAtElapsedMs: Long = 0L
    private var idleLockPending by mutableStateOf(false)
    private var vaultLockedByIdle by mutableStateOf(false)
    private var lockTrigger by mutableIntStateOf(0)
    private var foregroundTrigger by mutableIntStateOf(0)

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
                saveCoordinator = saveCoordinator,
                idleLockPending = idleLockPending,
                vaultLockedByIdle = vaultLockedByIdle,
                onConsumeIdleLock = { vaultLockedByIdle = false },
                lockTrigger = lockTrigger,
                foregroundTrigger = foregroundTrigger,
            )
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundAtElapsedMs = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        if (idleLockPending) return
        val bg = backgroundAtElapsedMs
        backgroundAtElapsedMs = 0L
        if (bg > 0L && ::vault.isInitialized) {
            val status = runCatching { vault.status() }.getOrNull() ?: return
            if (status.unlocked && status.authMode == "password") {
                val idleMin = runCatching { vault.getConfig().idleLockMin }.getOrDefault(0)
                if (idleMin > 0 && SystemClock.elapsedRealtime() - bg >= idleMin * 60_000L) {
                    idleLockPending = true
                    saveCoordinator.scope.launch(Dispatchers.Main) {
                        try {
                            saveCoordinator.awaitIdle()
                            saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { syncEngine.lock() }
                                    runCatching { vault.lock() }
                                }
                            }
                        } finally {
                            vaultLockedByIdle = true
                            lockTrigger++
                            idleLockPending = false
                        }
                    }
                    return
                }
            }
            if (status.unlocked) {
                foregroundTrigger++
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        saveCoordinator.close()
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
    saveCoordinator: SaveCoordinator,
    idleLockPending: Boolean,
    vaultLockedByIdle: Boolean,
    onConsumeIdleLock: () -> Unit,
    lockTrigger: Int,
    foregroundTrigger: Int,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val latestEditedNotes = remember { mutableStateMapOf<String, Note>() }
    val autoPushJobs = remember { HashMap<String, Job>() }

    var vaultStatus by remember { mutableStateOf(vault.status()) }
    var initializing by remember { mutableStateOf(true) }
    var config by remember { mutableStateOf(AppConfig()) }
    var authError by remember { mutableStateOf<String?>(null) }
    var authBusy by remember { mutableStateOf(false) }

    var route by remember { mutableStateOf<AppRoute>(AppRoute.List) }
    var editorMountToken by remember { mutableIntStateOf(0) }
    var openingNote by remember { mutableStateOf(false) }

    var notes by remember { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<SearchResult>?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf<String?>(null) }
    var selectedNotebookId by remember { mutableStateOf<String?>(null) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var sortOrder by remember { mutableStateOf("default") }
    var favoriteOnly by remember { mutableStateOf(false) }
    var trashedOnly by remember { mutableStateOf(false) }

    var inboxCount by remember { mutableIntStateOf(0) }
    var showShareSheet by remember { mutableStateOf(false) }
    var shareTargetNote by remember { mutableStateOf<NoteSummary?>(null) }
    var lastMaintenanceElapsedMs by remember { mutableStateOf(0L) }

    fun showError(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    fun cancelAllAutoPush() {
        autoPushJobs.values.forEach { it.cancel() }
        autoPushJobs.clear()
    }

    fun clearSessionUiState() {
        cancelAllAutoPush()
        editorMountToken++
        showShareSheet = false
        shareTargetNote = null
        latestEditedNotes.clear()
        openingNote = false
        notes = emptyList()
        searchResults = null
        inboxCount = 0
        searchQuery = ""
        selectedType = null
        selectedNotebookId = null
        selectedTag = null
        sortOrder = "default"
        favoriteOnly = false
        trashedOnly = false
        route = AppRoute.List
    }

    suspend fun refreshData() {
        val status = withContext(Dispatchers.IO) { runCatching { vault.status() }.getOrNull() }
        if (status != null) vaultStatus = status
        if (!vaultStatus.unlocked) return

        val curQuery = searchQuery
        val curType = selectedType
        val curNb = selectedNotebookId
        val curTag = selectedTag
        val curSort = sortOrder
        val curFav = if (trashedOnly) false else favoriteOnly
        val curTrash = trashedOnly

        val res = withContext(Dispatchers.IO) {
            runCatching {
                val curCfg = vault.getConfig()
                val validNbIds = curCfg.notebooks.map { it.id }.toSet()
                val queryNb = if (curNb == UNASSIGNED_NOTEBOOK_ID) null else curNb
                val rawList = vault.listNotes(
                    trashed = curTrash,
                    type = curType,
                    notebookId = queryNb,
                    tag = curTag,
                    favoriteOnly = curFav,
                )
                val filteredList = if (curNb == UNASSIGNED_NOTEBOOK_ID) {
                    rawList.filter { it.notebookId.isNullOrBlank() || it.notebookId !in validNbIds }
                } else {
                    rawList
                }
                val sortedList = applyNoteSortOrder(filteredList, curSort)

                val hits = if (curQuery.isNotBlank()) {
                    if (curTrash) {
                        val terms = curQuery.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
                        sortedList.filter { entry ->
                            val hay = "${entry.title}\n${entry.tags.joinToString(" ")}\n${entry.searchText}\n${entry.ocrText}".lowercase()
                            terms.all { it in hay }
                        }.map { SearchResult(summary = it, snippet = it.excerpt, matchSource = "content") }
                    } else {
                        vault.searchNotes(curQuery).filter { r ->
                            val s = r.summary
                            (curType.isNullOrBlank() || s.type == curType) &&
                                (!curFav || s.favorite) &&
                                (curTag.isNullOrBlank() || curTag in s.tags) &&
                                when (curNb) {
                                    null -> true
                                    UNASSIGNED_NOTEBOOK_ID -> s.notebookId.isNullOrBlank() || s.notebookId !in validNbIds
                                    else -> s.notebookId == curNb
                                }
                        }
                    }
                } else {
                    null
                }
                Triple(curCfg, sortedList, hits)
            }
        }
        res.onSuccess { (curCfg, sortedList, hits) ->
            config = curCfg
            notes = sortedList
            searchResults = hits
        }.onFailure { err ->
            showError(err.message ?: "读取笔记失败")
        }
    }

    suspend fun refreshInboxBadge() {
        if (!vaultStatus.unlocked) return
        syncEngine.listInbox().onSuccess { items ->
            inboxCount = items.size
        }
    }

    fun scheduleAutoPushIfNeeded(summary: NoteSummary) {
        if (!summary.autoPush || summary.syncBadge != "dirty") return
        autoPushJobs.remove(summary.id)?.cancel()
        autoPushJobs[summary.id] = scope.launch {
            delay(5_000L)
            if (!vault.isUnlocked) return@launch
            val pushed = runCatching { syncEngine.pushAutoPeersForNote(summary.id) }.getOrDefault(0)
            if (pushed > 0 && vault.isUnlocked) {
                refreshData()
            }
        }
    }

    suspend fun saveNoteSerialized(updated: Note): NoteSummary? = saveCoordinator.mutex.withLock {
        if (!vault.isUnlocked) return@withLock null
        val res = withContext(Dispatchers.IO) {
            runCatching { vault.saveNote(updated) }
        }
        res.fold(
            onSuccess = { summary ->
                scheduleAutoPushIfNeeded(summary)
                if (route is AppRoute.List) {
                    latestEditedNotes.remove(updated.id)
                    refreshData()
                }
                summary
            },
            onFailure = { err ->
                showError(err.message ?: "保存失败")
                null
            },
        )
    }

    fun shareNoteAsMarkdown(note: Note) {
        scope.launch {
            saveCoordinator.awaitIdle()
            val latest = latestEditedNotes[note.id]
                ?: withContext(Dispatchers.IO) { runCatching { vault.getNote(note.id) }.getOrNull() }
                ?: note
            val mdText = withContext(Dispatchers.Default) { exportNoteAsMarkdown(latest) }
            val safeName = latest.title.trim()
                .ifEmpty { "润记笔记" }
                .replace(Regex("""[\\/:*?"<>|]"""), "_")
                .take(48)
            val fileUri = withContext(Dispatchers.IO) {
                runCatching {
                    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                    val file = File(exportDir, "$safeName.md")
                    file.writeText(mdText, Charsets.UTF_8)
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }.getOrNull()
            }
            val intent = if (fileUri != null) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/markdown"
                    putExtra(Intent.EXTRA_STREAM, fileUri)
                    putExtra(Intent.EXTRA_SUBJECT, latest.title)
                    putExtra(Intent.EXTRA_TEXT, mdText)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, latest.title)
                    putExtra(Intent.EXTRA_TEXT, mdText)
                }
            }
            runCatching {
                context.startActivity(Intent.createChooser(intent, "分享导出"))
            }.onFailure {
                showError("未找到可分享的应用")
            }
        }
    }

    fun restoreFromBackupUri(uri: Uri) {
        if (authBusy) return
        scope.launch {
            authBusy = true
            authError = null
            cancelAllAutoPush()
            saveCoordinator.awaitIdle()
            runCatching { syncEngine.lock() }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        vault.restoreBackup(input)
                    } ?: error("无法读取备份")
                }
            }
            authBusy = false
            res.onSuccess { restored ->
                clearSessionUiState()
                vaultStatus = restored.status
                if (!restored.needsUnlock) {
                    refreshData()
                    refreshInboxBadge()
                }
            }.onFailure { err ->
                authError = err.message ?: "恢复失败"
            }
        }
    }

    // Auto-init local mode on first launch, auto-unlock local mode, or handle background lock
    LaunchedEffect(lockTrigger) {
        val st = withContext(Dispatchers.IO) {
            val current = vault.status()
            when {
                !current.exists && !current.corrupt -> runCatching { vault.initVault("local", "") }.getOrDefault(current)
                !current.unlocked && current.authMode == "local" -> runCatching { vault.unlock("") }.getOrDefault(current)
                else -> current
            }
        }
        vaultStatus = st
        if (!st.unlocked) {
            clearSessionUiState()
            runCatching { syncEngine.lock() }
        } else {
            lastMaintenanceElapsedMs = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) { runCatching { syncEngine.pruneInactiveDevices() } }
            refreshData()
            refreshInboxBadge()
        }
        onConsumeIdleLock()
        initializing = false
    }

    // Refresh list when filters change
    LaunchedEffect(
        vaultStatus.unlocked,
        searchQuery,
        selectedType,
        selectedNotebookId,
        selectedTag,
        sortOrder,
        favoriteOnly,
        trashedOnly,
    ) {
        if (vaultStatus.unlocked) {
            if (trashedOnly) {
                withContext(Dispatchers.IO) { runCatching { vault.purgeExpiredTrash(30) } }
            }
            refreshData()
        }
    }

    // Quietly refresh inbox badge & run 6h throttled maintenance upon returning to foreground
    LaunchedEffect(vaultStatus.unlocked, foregroundTrigger) {
        if (vaultStatus.unlocked && foregroundTrigger > 0) {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed - lastMaintenanceElapsedMs >= 6L * 3_600_000L) {
                lastMaintenanceElapsedMs = nowElapsed
                val purgedTrash = withContext(Dispatchers.IO) {
                    runCatching { syncEngine.pruneInactiveDevices() }
                    runCatching { vault.purgeExpiredTrash(30) }.getOrDefault(0)
                }
                if (purgedTrash > 0) {
                    val cur = route
                    if (cur is AppRoute.Editor) {
                        val stillExists = withContext(Dispatchers.IO) {
                            runCatching { vault.getNote(cur.note.id) }.isSuccess
                        }
                        if (!stillExists) {
                            latestEditedNotes.remove(cur.note.id)
                            route = AppRoute.List
                        }
                    }
                    refreshData()
                }
            }
            refreshInboxBadge()
        }
    }

    // Real-time inbox watch while unlocked
    LaunchedEffect(vaultStatus.unlocked) {
        if (!vaultStatus.unlocked) return@LaunchedEffect
        runCatching {
            syncEngine.watchInbox().collect {
                refreshInboxBadge()
            }
        }
    }

    RunNoteTheme(themeMode = config.theme) {
        if ((initializing && !vaultStatus.unlocked) || idleLockPending || vaultLockedByIdle) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(RunNoteTheme.colors.bgApp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = RunNoteTheme.colors.accent,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp),
                )
            }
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
                onRestoreBackup = { uri -> restoreFromBackupUri(uri) },
            )
            return@RunNoteTheme
        }

        BackHandler(enabled = route !is AppRoute.List) {
            val prevRoute = route
            route = AppRoute.List
            if (prevRoute is AppRoute.Editor) {
                val closingId = prevRoute.note.id
                scope.launch {
                    saveCoordinator.awaitIdle()
                    latestEditedNotes.remove(closingId)
                    refreshData()
                }
            }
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
                    selectedTag = selectedTag,
                    sortOrder = sortOrder,
                    favoriteOnly = favoriteOnly,
                    trashedOnly = trashedOnly,
                    inboxCount = inboxCount,
                    openingNote = openingNote,
                    snackbarHostState = snackbarHostState,
                    onSearchQueryChange = { searchQuery = it },
                    onSelectType = { selectedType = it },
                    onSelectNotebook = {
                        trashedOnly = false
                        selectedNotebookId = it
                    },
                    onSelectTag = { selectedTag = it },
                    onSelectSortOrder = { sortOrder = it },
                    onToggleFavoriteOnly = {
                        trashedOnly = false
                        favoriteOnly = !favoriteOnly
                    },
                    onToggleTrashedOnly = {
                        val entering = !trashedOnly
                        trashedOnly = entering
                        if (entering) {
                            favoriteOnly = false
                            selectedNotebookId = null
                            selectedTag = null
                        }
                    },
                    onAddNotebook = { name, color ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.addNotebook(name, color) }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "创建笔记本失败") }
                        }
                    },
                    onRenameNotebook = { id, name, color ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.renameNotebook(id, name, color) }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "重命名失败") }
                        }
                    },
                    onDeleteNotebook = { id ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.deleteNotebook(id) }
                            }
                            res.onSuccess {
                                if (selectedNotebookId == id) selectedNotebookId = null
                                refreshData()
                            }.onFailure {
                                showError(it.message ?: "删除笔记本失败")
                            }
                        }
                    },
                    onMoveNoteOrder = { noteId, direction ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.moveNoteOrder(noteId, direction) }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "调整顺序失败") }
                        }
                    },
                    onOpenNote = { summary ->
                        if (openingNote) return@NoteListScreen
                        scope.launch {
                            openingNote = true
                            saveCoordinator.awaitIdle()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.getNote(summary.id) }
                            }
                            openingNote = false
                            res.onSuccess { full ->
                                latestEditedNotes[full.id] = full
                                editorMountToken++
                                route = AppRoute.Editor(full)
                            }.onFailure { err ->
                                showError(err.message ?: "打开笔记失败")
                            }
                        }
                    },
                    onCreateNote = { type ->
                        if (openingNote) return@NoteListScreen
                        scope.launch {
                            openingNote = true
                            val targetNb = if (selectedNotebookId == UNASSIGNED_NOTEBOOK_ID) null else selectedNotebookId
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.createNote(type = type, notebookId = targetNb) }
                            }
                            openingNote = false
                            res.onSuccess { created ->
                                latestEditedNotes[created.id] = created
                                editorMountToken++
                                refreshData()
                                route = AppRoute.Editor(created)
                            }.onFailure { err ->
                                showError(err.message ?: "新建笔记失败")
                            }
                        }
                    },
                    onShareNote = { summary ->
                        shareTargetNote = summary
                        showShareSheet = true
                    },
                    onTogglePin = { summary ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val note = vault.getNote(summary.id)
                                    vault.saveNote(note.copy(pinned = !note.pinned), skipAutoHistory = true)
                                }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "操作失败") }
                        }
                    },
                    onToggleFavorite = { summary ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val note = vault.getNote(summary.id)
                                    vault.saveNote(note.copy(favorite = !note.favorite), skipAutoHistory = true)
                                }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "操作失败") }
                        }
                    },
                    onDuplicateNote = { summary ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.duplicateNote(summary.id) }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "创建副本失败") }
                        }
                    },
                    onDeleteNote = { summary, permanent ->
                        autoPushJobs.remove(summary.id)?.cancel()
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.deleteNote(summary.id, permanent) }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "删除失败") }
                        }
                    },
                    onRestoreNote = { summary ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.restoreNote(summary.id) }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "恢复失败") }
                        }
                    },
                    onEmptyTrash = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.emptyTrash() }
                            }
                            res.onSuccess { count ->
                                refreshData()
                                showError(if (count > 0) "已清空 $count 篇笔记" else "废纸篓为空")
                            }.onFailure { err ->
                                showError(err.message ?: "清空失败")
                            }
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
                key(activeNote.id, editorMountToken) {
                    val mountToken = editorMountToken

                    val onSaveNote: (Note) -> Unit = { updated ->
                        if (mountToken == editorMountToken) {
                            latestEditedNotes[updated.id] = updated
                            saveCoordinator.enqueue {
                                if (mountToken == editorMountToken) {
                                    saveNoteSerialized(updated)
                                }
                            }
                        }
                    }

                    val onDeleteActive: () -> Unit = {
                        val nid = activeNote.id
                        autoPushJobs.remove(nid)?.cancel()
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.deleteNote(nid, permanent = false) }
                            }
                            latestEditedNotes.remove(nid)
                            res.onSuccess {
                                route = AppRoute.List
                                refreshData()
                            }.onFailure {
                                showError(it.message ?: "移入废纸篓失败")
                            }
                        }
                    }

                    val onRestoreActiveFromTrash: () -> Unit = {
                        val nid = activeNote.id
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    vault.restoreNote(nid)
                                    vault.getNote(nid)
                                }
                            }
                            res.onSuccess { restored ->
                                latestEditedNotes[nid] = restored
                                editorMountToken++
                                route = AppRoute.Editor(restored)
                                refreshData()
                            }.onFailure {
                                showError(it.message ?: "恢复失败")
                            }
                        }
                    }

                    val onPermanentDeleteActive: () -> Unit = {
                        val nid = activeNote.id
                        autoPushJobs.remove(nid)?.cancel()
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.deleteNote(nid, permanent = true) }
                            }
                            latestEditedNotes.remove(nid)
                            res.onSuccess {
                                route = AppRoute.List
                                refreshData()
                            }.onFailure {
                                showError(it.message ?: "删除失败")
                            }
                        }
                    }

                    val onShareActive: () -> Unit = {
                        val nid = activeNote.id
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val latest = latestEditedNotes[nid]
                                ?: withContext(Dispatchers.IO) { runCatching { vault.getNote(nid) }.getOrNull() }
                                ?: activeNote
                            shareTargetNote = makeNoteSummary(latest)
                            showShareSheet = true
                        }
                    }

                    val onBackToList: () -> Unit = {
                        val nid = activeNote.id
                        route = AppRoute.List
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            latestEditedNotes.remove(nid)
                            refreshData()
                        }
                    }

                    val hostCallbacks = EditorChromeHost(
                        vault = vault,
                        awaitPendingSave = { saveCoordinator.awaitIdle() },
                        onShareText = { shareNoteAsMarkdown(activeNote) },
                        onNoteRestored = { restored ->
                            latestEditedNotes[restored.id] = restored
                            editorMountToken++
                            route = AppRoute.Editor(restored)
                            scheduleAutoPushIfNeeded(makeNoteSummary(restored))
                            scope.launch { refreshData() }
                        },
                        onRestoreFromTrash = onRestoreActiveFromTrash,
                        onPermanentDelete = onPermanentDeleteActive,
                    )

                    ProvideEditorChromeHost(hostCallbacks) {
                        when (activeNote.type) {
                            "sketch" -> SketchCanvasEditor(
                                note = activeNote,
                                notebooks = config.notebooks,
                                onBack = onBackToList,
                                onShare = onShareActive,
                                onSaveNote = onSaveNote,
                                onDeleteNote = onDeleteActive,
                                ocrConfig = config.ocr,
                                vault = vault,
                                onCreateTextNote = { newTitle, mdBody ->
                                    scope.launch {
                                        saveCoordinator.awaitIdle()
                                        val created = withContext(Dispatchers.IO) {
                                            runCatching {
                                                vault.createNote(
                                                    type = "text",
                                                    title = newTitle,
                                                    notebookId = activeNote.notebookId,
                                                    content = buildJsonObject {
                                                        put("html", markdownToHtml(mdBody))
                                                        put("markdown", mdBody)
                                                        put("embeds", buildJsonArray {})
                                                    },
                                                )
                                            }
                                        }
                                        created.onSuccess { savedNote ->
                                            latestEditedNotes[savedNote.id] = savedNote
                                            editorMountToken++
                                            refreshData()
                                            route = AppRoute.Editor(savedNote)
                                        }.onFailure { err ->
                                            showError(err.message ?: "新建笔记失败")
                                        }
                                    }
                                },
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
                                onReplaceNoteAsset = { oldAssetId, newBytes, mime ->
                                    saveCoordinator.awaitIdle()
                                    val replaced = withContext(Dispatchers.IO) {
                                        vault.replaceNoteAsset(
                                            noteId = activeNote.id,
                                            oldAssetId = oldAssetId,
                                            newBytes = newBytes,
                                            mime = mime,
                                            markOcrIndexed = true,
                                        )
                                    }
                                    latestEditedNotes[replaced.note.id] = replaced.note
                                    scheduleAutoPushIfNeeded(replaced.summary)
                                    refreshData()
                                    replaced
                                },
                            )
                        }
                    }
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
                            cancelAllAutoPush()
                            saveCoordinator.awaitIdle()
                            saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { syncEngine.lock() }
                                    runCatching { vault.lock() }
                                }
                            }
                            vaultStatus = vault.status()
                            clearSessionUiState()
                        }
                    },
                    onBackupRestored = { restored ->
                        scope.launch {
                            cancelAllAutoPush()
                            saveCoordinator.awaitIdle()
                            runCatching { syncEngine.lock() }
                            clearSessionUiState()
                            authError = null
                            vaultStatus = restored.status
                            if (!restored.needsUnlock) {
                                refreshData()
                                refreshInboxBadge()
                                showError("已恢复备份")
                            }
                        }
                    },
                    taskScope = scope,
                )
            }
        }

        if (showShareSheet) {
            ShareSyncSheet(
                syncEngine = syncEngine,
                noteToShare = shareTargetNote,
                initialInboxCount = inboxCount,
                onOpenReceivedNote = { noteId ->
                    showShareSheet = false
                    scope.launch {
                        saveCoordinator.awaitIdle()
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.getNote(noteId) }
                        }
                        res.onSuccess { full ->
                            latestEditedNotes[full.id] = full
                            editorMountToken++
                            route = AppRoute.Editor(full)
                        }
                        refreshData()
                        refreshInboxBadge()
                    }
                },
                onNotesChanged = {
                    scope.launch {
                        saveCoordinator.awaitIdle()
                        refreshData()
                        refreshInboxBadge()
                        val cur = route
                        if (cur is AppRoute.Editor) {
                            val nid = cur.note.id
                            val curHash = (latestEditedNotes[nid] ?: cur.note).syncMeta.contentHash
                            val diskNote = withContext(Dispatchers.IO) {
                                runCatching { vault.getNote(nid) }.getOrNull()
                            }
                            if (diskNote == null) {
                                latestEditedNotes.remove(nid)
                                route = AppRoute.List
                            } else if (diskNote.syncMeta.contentHash != curHash) {
                                latestEditedNotes[nid] = diskNote
                                editorMountToken++
                                route = AppRoute.Editor(diskNote)
                            } else {
                                latestEditedNotes[nid] = diskNote
                            }
                        }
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

private fun applyNoteSortOrder(
    list: List<NoteSummary>,
    sortOrder: String,
): List<NoteSummary> = when (sortOrder) {
    "updated" -> list.sortedWith(
        compareBy<NoteSummary> { if (it.pinned) 0 else 1 }
            .thenByDescending { it.updatedAt }
    )
    "title" -> list.sortedWith(
        compareBy<NoteSummary> { if (it.pinned) 0 else 1 }
            .thenBy { it.title.lowercase() }
            .thenByDescending { it.updatedAt }
    )
    else -> list
}
