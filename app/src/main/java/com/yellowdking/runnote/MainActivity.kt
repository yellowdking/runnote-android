package com.yellowdking.runnote

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.export.NotePdfImageExporter
import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.offline.OfflineAiEngine
import com.yellowdking.runnote.core.todo.TodoAggregator
import com.yellowdking.runnote.core.todo.TodoItemEntry
import com.yellowdking.runnote.core.todo.TodoReminderScheduler
import com.yellowdking.runnote.data.AppConfig
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.SearchResult
import com.yellowdking.runnote.data.VaultAuthException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VaultStatus
import com.yellowdking.runnote.data.exportNoteAsMarkdown
import com.yellowdking.runnote.data.makeNoteSummary
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.purgeTemporaryExportCache
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.ui.components.LockedNoteGateScreen
import com.yellowdking.runnote.ui.components.ManageNoteLockSheet
import com.yellowdking.runnote.ui.components.RemoveNoteLockDialog
import com.yellowdking.runnote.ui.components.SetNoteLockDialog
import com.yellowdking.runnote.ui.editors.ActiveEditorFlushRegistry
import com.yellowdking.runnote.ui.editors.EditorChromeHost
import com.yellowdking.runnote.ui.editors.MindMapViewer
import com.yellowdking.runnote.ui.editors.ProvideEditorChromeHost
import com.yellowdking.runnote.ui.editors.SketchCanvasEditor
import com.yellowdking.runnote.ui.editors.TextNoteEditor
import com.yellowdking.runnote.ui.editors.TopologyViewer
import com.yellowdking.runnote.ui.editors.VoiceNoteEditor
import com.yellowdking.runnote.ui.quick.QUICK_MODE_TEXT
import com.yellowdking.runnote.ui.quick.QuickCapturePanel
import com.yellowdking.runnote.ui.screens.AuthScreen
import com.yellowdking.runnote.ui.screens.NoteListScreen
import com.yellowdking.runnote.ui.screens.SettingsScreen
import com.yellowdking.runnote.ui.screens.TodoBoardScreen
import com.yellowdking.runnote.ui.screens.UNASSIGNED_NOTEBOOK_ID
import com.yellowdking.runnote.ui.sync.ShareSyncSheet
import com.yellowdking.runnote.ui.theme.RunNoteTheme
import com.yellowdking.runnote.ui.theme.SyncDialogWindowSecureFlag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
    data object TodoBoard : AppRoute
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
    private var isPrivacyShieldVisible by mutableStateOf(false)
    private var lockTrigger by mutableIntStateOf(0)
    private var foregroundTrigger by mutableIntStateOf(0)
    private var openTodoBoardTrigger by mutableIntStateOf(0)
    private var lastUserInteractionElapsedMs by mutableLongStateOf(0L)
    @Volatile private var activePreLockFlush: (() -> Unit)? = null
    @Volatile private var isPasswordModeActive: Boolean = false
    @Volatile private var isPasswordUnlocked: Boolean = false
    @Volatile private var idleLockMinutes: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        OfflineAiEngine.init(applicationContext)

        lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        vault = VaultManager(File(filesDir, "RunNoteConfig"))
        val tempDir = File(cacheDir, "synctool_tmp").apply { mkdirs() }
        syncEngine = SyncEngine(vault, tempDir)
        saveCoordinator.scope.launch(Dispatchers.IO) {
            runCatching { purgeTemporaryExportCache(cacheDir, 15 * 60_000L) }
        }
        if (intent?.getBooleanExtra(TodoReminderScheduler.EXTRA_OPEN_TODO_BOARD, false) == true) {
            intent.removeExtra(TodoReminderScheduler.EXTRA_OPEN_TODO_BOARD)
            openTodoBoardTrigger++
        }

        setContent {
            RunNoteApp(
                vault = vault,
                syncEngine = syncEngine,
                saveCoordinator = saveCoordinator,
                idleLockPending = idleLockPending,
                vaultLockedByIdle = vaultLockedByIdle,
                isPrivacyShieldVisible = isPrivacyShieldVisible,
                lastUserInteractionElapsedMs = lastUserInteractionElapsedMs,
                onUserActivity = {
                    lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
                },
                onRegisterPreLockFlush = { hook ->
                    activePreLockFlush = hook
                },
                onUpdateSecurityState = { passwordMode, unlocked, idleMin, shareSheetOpen ->
                    isPasswordModeActive = passwordMode
                    isPasswordUnlocked = passwordMode && unlocked
                    idleLockMinutes = idleMin
                    if (passwordMode || shareSheetOpen || isPrivacyShieldVisible) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                },
                onConsumeIdleLock = { vaultLockedByIdle = false },
                lockTrigger = lockTrigger,
                foregroundTrigger = foregroundTrigger,
                openTodoBoardTrigger = openTodoBoardTrigger,
                onConsumeOpenTodoBoard = { openTodoBoardTrigger = 0 },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(TodoReminderScheduler.EXTRA_OPEN_TODO_BOARD, false)) {
            intent.removeExtra(TodoReminderScheduler.EXTRA_OPEN_TODO_BOARD)
            openTodoBoardTrigger++
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        backgroundAtElapsedMs = SystemClock.elapsedRealtime()
        if (isPasswordUnlocked) {
            isPrivacyShieldVisible = true
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onStart() {
        super.onStart()
        lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        if (idleLockPending) return
        val bg = backgroundAtElapsedMs
        backgroundAtElapsedMs = 0L
        if (!::vault.isInitialized) {
            isPrivacyShieldVisible = false
            return
        }
        val curUnlocked = vault.isUnlocked
        if (bg > 0L && curUnlocked && isPasswordUnlocked && idleLockMinutes > 0 &&
            SystemClock.elapsedRealtime() - bg >= idleLockMinutes * 60_000L
        ) {
            idleLockPending = true
            isPrivacyShieldVisible = false
            saveCoordinator.scope.launch(Dispatchers.Main) {
                try {
                    runCatching { activePreLockFlush?.invoke() }
                    saveCoordinator.awaitIdle()
                    saveCoordinator.mutex.withLock {
                        withContext(Dispatchers.IO) {
                            val keepBg = runCatching { syncEngine.hasBgSyncTargets() }.getOrDefault(false)
                            runCatching { syncEngine.lock(keepBgWatch = keepBg) }
                            runCatching { vault.lock(preserveBgSync = keepBg) }
                            runCatching { purgeTemporaryExportCache(cacheDir, 0L) }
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
        isPrivacyShieldVisible = false
        if (bg > 0L && curUnlocked) {
            val awayMs = SystemClock.elapsedRealtime() - bg
            if (awayMs >= 8_000L) {
                syncEngine.markResumeReconnectPending()
            }
            foregroundTrigger++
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RunNoteApp(
    vault: VaultManager,
    syncEngine: SyncEngine,
    saveCoordinator: SaveCoordinator,
    idleLockPending: Boolean,
    vaultLockedByIdle: Boolean,
    isPrivacyShieldVisible: Boolean,
    lastUserInteractionElapsedMs: Long,
    onUserActivity: () -> Unit,
    onRegisterPreLockFlush: ((() -> Unit)?) -> Unit,
    onUpdateSecurityState: (passwordMode: Boolean, unlocked: Boolean, idleMin: Int, shareSheetOpen: Boolean) -> Unit,
    onConsumeIdleLock: () -> Unit,
    lockTrigger: Int,
    foregroundTrigger: Int,
    openTodoBoardTrigger: Int = 0,
    onConsumeOpenTodoBoard: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val latestEditedNotes = remember { mutableStateMapOf<String, Note>() }
    val autoPushJobs = remember { HashMap<String, Job>() }

    var vaultStatus by remember { mutableStateOf(VaultStatus(exists = false, unlocked = false)) }
    var initializing by remember { mutableStateOf(true) }
    var config by remember { mutableStateOf(AppConfig()) }
    var authError by remember { mutableStateOf<String?>(null) }
    var authBusy by remember { mutableStateOf(false) }

    var savedRouteKind by rememberSaveable { mutableStateOf("list") }
    var savedNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var returnToTodoFromEditor by rememberSaveable { mutableStateOf(false) }
    val editorBackStack = remember { mutableStateListOf<String>() }
    var route by remember { mutableStateOf<AppRoute>(AppRoute.List) }
    var editorMountToken by remember { mutableIntStateOf(0) }
    var noteLockStateVersion by remember { mutableIntStateOf(0) }
    var openingNote by remember { mutableStateOf(false) }
    var currentEditorFlushRegistry by remember { mutableStateOf<ActiveEditorFlushRegistry?>(null) }

    SideEffect {
        val hook = if (route is AppRoute.Editor) {
            { currentEditorFlushRegistry?.flushAll() ?: Unit }
        } else {
            null
        }
        onRegisterPreLockFlush(hook)
    }

    var notes by remember { mutableStateOf<List<NoteSummary>>(emptyList()) }
    var searchResults by remember { mutableStateOf<List<SearchResult>?>(null) }
    var allTodos by remember { mutableStateOf<List<TodoItemEntry>>(emptyList()) }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchScope by rememberSaveable { mutableStateOf("all") }
    var selectedType by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedNotebookId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var sortOrder by rememberSaveable { mutableStateOf("default") }
    var favoriteOnly by rememberSaveable { mutableStateOf(false) }
    var trashedOnly by rememberSaveable { mutableStateOf(false) }

    var inboxCount by remember { mutableIntStateOf(0) }
    var localDeviceId by remember { mutableStateOf("") }
    var peerLabelMap by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var showQuickCaptureSheet by rememberSaveable { mutableStateOf(false) }
    var quickCaptureToken by remember { mutableIntStateOf(0) }
    var showShareSheet by rememberSaveable { mutableStateOf(false) }
    var shareTargetNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var shareTargetNote by remember { mutableStateOf<NoteSummary?>(null) }
    var shareInitialTab by rememberSaveable { mutableStateOf("") }
    var shareAutoCreateSpace by rememberSaveable { mutableStateOf(false) }
    var pendingExportNote by remember { mutableStateOf<Note?>(null) }
    var lastMaintenanceElapsedMs by remember { mutableStateOf(0L) }

    fun navigateTo(next: AppRoute) {
        route = next
        when (next) {
            is AppRoute.List -> {
                savedRouteKind = "list"
                savedNoteId = null
                returnToTodoFromEditor = false
                editorBackStack.clear()
            }
            is AppRoute.TodoBoard -> {
                savedRouteKind = "todo"
                savedNoteId = null
                editorBackStack.clear()
            }
            is AppRoute.Editor -> {
                savedRouteKind = "editor"
                savedNoteId = next.note.id
            }
            is AppRoute.Settings -> {
                savedRouteKind = "settings"
                savedNoteId = null
                editorBackStack.clear()
            }
        }
    }

    fun openShareSheetFor(
        target: NoteSummary?,
        initialTab: String = "",
        autoCreateSpace: Boolean = false,
    ) {
        if (target != null && vault.isUnlocked && vault.isNoteLockedEffective(target.id)) {
            scope.launch { snackbarHostState.showSnackbar("已加锁") }
            return
        }
        shareTargetNote = target
        shareTargetNoteId = target?.id
        shareInitialTab = initialTab
        shareAutoCreateSpace = autoCreateSpace
        showShareSheet = true
    }

    fun closeShareSheet() {
        showShareSheet = false
        shareTargetNote = null
        shareTargetNoteId = null
        shareInitialTab = ""
        shareAutoCreateSpace = false
    }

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
        noteLockStateVersion++
        showQuickCaptureSheet = false
        closeShareSheet()
        pendingExportNote = null
        latestEditedNotes.clear()
        openingNote = false
        notes = emptyList()
        searchResults = null
        allTodos = emptyList()
        inboxCount = 0
        searchQuery = ""
        searchScope = "all"
        selectedType = null
        selectedNotebookId = null
        selectedTag = null
        sortOrder = "default"
        favoriteOnly = false
        trashedOnly = false
        navigateTo(AppRoute.List)
    }

    suspend fun refreshData() {
        val status = withContext(Dispatchers.IO) { runCatching { vault.status() }.getOrNull() }
        if (status != null) vaultStatus = status
        if (!vaultStatus.unlocked) return

        val curQuery = searchQuery
        val curScope = searchScope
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
                        vault.searchNotes(curQuery, scope = curScope).filter { r ->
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
                val todosNow = TodoAggregator.extractAllTodosFromVault(vault)
                val isPw = runCatching { vault.status().hasPassword }.getOrDefault(true)
                runCatching {
                    TodoReminderScheduler.syncAllReminders(
                        context = context,
                        todos = todosNow,
                        isPasswordProtected = isPw,
                    )
                }
                Pair(Triple(curCfg, sortedList, hits), todosNow)
            }
        }
        res.onSuccess { (triple, todosNow) ->
            val (curCfg, sortedList, hits) = triple
            config = curCfg
            notes = sortedList
            searchResults = hits
            allTodos = todosNow
        }.onFailure { err ->
            showError(err.message ?: "读取笔记失败")
        }
    }

    suspend fun refreshInboxBadge() {
        if (!vaultStatus.unlocked) return
        val inboxRes = syncEngine.listInbox()
        val snap = runCatching { syncEngine.listSpaces() }.getOrNull()
        if (snap != null && snap.localDeviceId.isNotBlank()) {
            localDeviceId = snap.localDeviceId
        }
        val devs = runCatching { syncEngine.listDevices() }.getOrDefault(emptyList())
        if (devs.isNotEmpty()) {
            peerLabelMap = devs.associate { it.deviceId.trim().lowercase() to it.label }
        }
        val inviteCount = snap?.invites?.size ?: 0
        inboxRes.onSuccess { items ->
            inboxCount = items.size + inviteCount
        }.onFailure {
            if (inviteCount > 0) inboxCount = inviteCount
        }
    }

    suspend fun loadCandidateNotesForSpace(spaceId: String): List<NoteSummary> =
        withContext(Dispatchers.IO) {
            if (!vault.isUnlocked) return@withContext emptyList()
            runCatching {
                vault.listNotes(trashed = false).filter { !it.noteLocked }
            }.getOrDefault(emptyList())
        }

    fun shareNoteToSpace(noteId: String, spaceId: String) {
        scope.launch {
            saveCoordinator.awaitIdle()
            val res = syncEngine.shareNoteToSpace(noteId, spaceId)
            res.onSuccess { r ->
                refreshData()
                showError(if (r.updated) "已更新空间" else "已共享到空间")
            }.onFailure { err ->
                showError(err.message ?: "共享失败")
            }
        }
    }

    fun unshareSpaceNote(noteId: String) {
        scope.launch {
            saveCoordinator.awaitIdle()
            val res = syncEngine.unshareSpaceNote(noteId)
            res.onSuccess {
                latestEditedNotes.remove(noteId)
                val curRoute = route
                if (curRoute is AppRoute.Editor && curRoute.note.id == noteId) {
                    navigateTo(AppRoute.List)
                }
                refreshData()
                showError("已取消共享")
            }.onFailure { err ->
                showError(err.message ?: "取消共享失败")
            }
        }
    }

    fun copySpaceNoteToLocal(noteId: String) {
        scope.launch {
            saveCoordinator.awaitIdle()
            val res = syncEngine.copySpaceNoteToLocal(noteId)
            res.onSuccess {
                refreshData()
                showError("已复制到笔记本")
            }.onFailure { err ->
                showError(err.message ?: "复制失败")
            }
        }
    }

    fun batchShareNotesToSpace(spaceId: String, noteIds: List<String>) {
        if (noteIds.isEmpty()) return
        scope.launch {
            saveCoordinator.awaitIdle()
            var shared = 0
            for (nid in noteIds) {
                if (syncEngine.shareNoteToSpace(nid, spaceId).isSuccess) shared++
            }
            if (shared > 0) {
                refreshData()
                showError("已共享 $shared 篇")
            }
        }
    }

    fun scheduleAutoPushIfNeeded(summary: NoteSummary) {
        val isSpaceNote = summary.notebookId?.trim()?.lowercase()?.startsWith("space_") == true && !summary.noteLocked
        val isAutoPeer = summary.autoPush && summary.syncBadge == "dirty"
        if (!isSpaceNote && !isAutoPeer) return
        autoPushJobs.remove(summary.id)?.cancel()
        autoPushJobs[summary.id] = scope.launch {
            delay(if (isSpaceNote) 3_000L else 5_000L)
            if (!vault.isUnlocked) return@launch
            var pushed = 0
            if (isSpaceNote) {
                pushed += runCatching { syncEngine.pushSpaceNote(summary.id) }.getOrDefault(0)
            }
            if (isAutoPeer) {
                pushed += runCatching { syncEngine.pushAutoPeersForNote(summary.id) }.getOrDefault(0)
            }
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
                if (route is AppRoute.List || route is AppRoute.TodoBoard) {
                    latestEditedNotes.remove(updated.id)
                    refreshData()
                } else {
                    val todosNow = withContext(Dispatchers.IO) {
                        runCatching {
                            val extracted = TodoAggregator.extractAllTodosFromVault(vault)
                            TodoReminderScheduler.syncAllReminders(
                                context = context,
                                todos = extracted,
                                isPasswordProtected = vault.status().hasPassword,
                            )
                            extracted
                        }.getOrNull()
                    }
                    if (todosNow != null && vault.isUnlocked) {
                        allTodos = todosNow
                    }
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
        if (vault.isUnlocked && vault.isNoteLockedEffective(note.id)) {
            showError("已加锁")
            return
        }
        currentEditorFlushRegistry?.flushAll()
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

    val createNotePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf"),
    ) { destUri: Uri? ->
        val target = pendingExportNote
        pendingExportNote = null
        if (destUri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = runCatching {
                NotePdfImageExporter.exportPaginatedPdf(context, vault, target, destUri = destUri)
            }
            res.onSuccess {
                showError("已导出 PDF")
            }.onFailure { err ->
                showError(err.message ?: "导出失败")
            }
        }
    }

    val createNoteLongImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png"),
    ) { destUri: Uri? ->
        val target = pendingExportNote
        pendingExportNote = null
        if (destUri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = runCatching {
                NotePdfImageExporter.exportLongImagePng(context, vault, target, destUri = destUri)
            }
            res.onSuccess {
                showError("已导出长图")
            }.onFailure { err ->
                showError(err.message ?: "导出失败")
            }
        }
    }

    fun triggerExportNotePdf(note: Note) {
        if (vault.isUnlocked && vault.isNoteLockedEffective(note.id)) {
            showError("已加锁")
            return
        }
        currentEditorFlushRegistry?.flushAll()
        scope.launch {
            saveCoordinator.awaitIdle()
            val latest = latestEditedNotes[note.id]
                ?: withContext(Dispatchers.IO) { runCatching { vault.getNote(note.id) }.getOrNull() }
                ?: note
            pendingExportNote = latest
            val outName = NotePdfImageExporter.safeExportFileName(latest, ".pdf")
            runCatching {
                createNotePdfLauncher.launch(outName)
            }.onFailure {
                pendingExportNote = null
                runCatching {
                    NotePdfImageExporter.exportPaginatedPdf(context, vault, latest, destUri = null)
                }.onFailure { err ->
                    showError(err.message ?: "导出失败")
                }
            }
        }
    }

    fun triggerExportNoteLongImage(note: Note) {
        if (vault.isUnlocked && vault.isNoteLockedEffective(note.id)) {
            showError("已加锁")
            return
        }
        currentEditorFlushRegistry?.flushAll()
        scope.launch {
            saveCoordinator.awaitIdle()
            val latest = latestEditedNotes[note.id]
                ?: withContext(Dispatchers.IO) { runCatching { vault.getNote(note.id) }.getOrNull() }
                ?: note
            pendingExportNote = latest
            val outName = NotePdfImageExporter.safeExportFileName(latest, ".png")
            runCatching {
                createNoteLongImageLauncher.launch(outName)
            }.onFailure {
                pendingExportNote = null
                runCatching {
                    NotePdfImageExporter.exportLongImagePng(context, vault, latest, destUri = null)
                }.onFailure { err ->
                    showError(err.message ?: "导出失败")
                }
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
            val res = withContext(Dispatchers.IO) {
                runCatching { syncEngine.lock() }
                runCatching { purgeTemporaryExportCache(context.cacheDir, 0L) }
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
                    showError("已恢复备份")
                }
            }.onFailure { err ->
                val msg = err.message ?: "恢复失败"
                if (vaultStatus.unlocked) {
                    showError(msg)
                } else {
                    authError = msg
                }
            }
        }
    }

    val activeEditorHasLock = (route as? AppRoute.Editor)?.let {
        NotePrivacyLockEngine.normalizeNoteLock(it.note.noteLock) != null
    } == true

    LaunchedEffect(
        vaultStatus.exists,
        vaultStatus.authMode,
        vaultStatus.unlocked,
        config.idleLockMin,
        showShareSheet,
        activeEditorHasLock,
    ) {
        onUpdateSecurityState(
            vaultStatus.hasPassword,
            vaultStatus.unlocked,
            config.idleLockMin,
            showShareSheet || activeEditorHasLock,
        )
    }

    LaunchedEffect(idleLockPending) {
        if (idleLockPending) {
            cancelAllAutoPush()
        }
    }

    LaunchedEffect(vaultStatus.unlocked, vaultStatus.authMode, config.idleLockMin, lastUserInteractionElapsedMs) {
        if (vaultStatus.unlocked && vaultStatus.authMode == "password" && config.idleLockMin > 0) {
            val idleMs = config.idleLockMin * 60_000L
            val elapsed = SystemClock.elapsedRealtime() - lastUserInteractionElapsedMs
            if (elapsed < idleMs) {
                delay(idleMs - elapsed)
            }
            if (SystemClock.elapsedRealtime() - lastUserInteractionElapsedMs >= idleMs && vaultStatus.unlocked) {
                cancelAllAutoPush()
                currentEditorFlushRegistry?.flushAll()
                saveCoordinator.awaitIdle()
                val nextStatus = saveCoordinator.mutex.withLock {
                    withContext(Dispatchers.IO) {
                        val keepBg = runCatching { syncEngine.hasBgSyncTargets() }.getOrDefault(false)
                        runCatching { syncEngine.lock(keepBgWatch = keepBg) }
                        runCatching { vault.lock(preserveBgSync = keepBg) }
                        runCatching { purgeTemporaryExportCache(context.cacheDir, 0L) }
                        runCatching { vault.status() }.getOrDefault(vaultStatus.copy(unlocked = false))
                    }
                }
                vaultStatus = nextStatus
                clearSessionUiState()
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
            withContext(Dispatchers.IO) {
                val keepBg = syncEngine.isBgResponderActive && vault.hasBgSyncAccess
                if (!keepBg) {
                    runCatching { syncEngine.lock(keepBgWatch = false) }
                }
                runCatching { purgeTemporaryExportCache(context.cacheDir, 0L) }
            }
        } else {
            lastMaintenanceElapsedMs = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) { runCatching { syncEngine.pruneInactiveDevices() } }
            refreshData()
            withContext(Dispatchers.IO) {
                runCatching { syncEngine.consumeAndReconnectAfterResume() }
                runCatching { syncEngine.reconcileSpaces() }
            }
            refreshInboxBadge()
            if (route is AppRoute.List) {
                when {
                    openTodoBoardTrigger > 0 -> {
                        onConsumeOpenTodoBoard()
                        navigateTo(AppRoute.TodoBoard)
                    }
                    savedRouteKind == "todo" -> navigateTo(AppRoute.TodoBoard)
                    savedRouteKind == "settings" -> navigateTo(AppRoute.Settings)
                    savedRouteKind == "editor" && !savedNoteId.isNullOrBlank() -> {
                        val restoredNote = withContext(Dispatchers.IO) {
                            runCatching { vault.getNote(savedNoteId!!) }.getOrNull()
                        }
                        if (restoredNote != null) {
                            if (!vault.isNoteLockedEffective(restoredNote.id)) {
                                latestEditedNotes[restoredNote.id] = restoredNote
                            } else {
                                latestEditedNotes.remove(restoredNote.id)
                            }
                            editorMountToken++
                            navigateTo(AppRoute.Editor(restoredNote))
                        } else {
                            navigateTo(AppRoute.List)
                        }
                    }
                }
            }
            if (showShareSheet && shareTargetNote == null && !shareTargetNoteId.isNullOrBlank()) {
                val restoredShare = notes.firstOrNull { it.id == shareTargetNoteId }
                    ?: withContext(Dispatchers.IO) {
                        runCatching { makeNoteSummary(vault.getNote(shareTargetNoteId!!)) }.getOrNull()
                    }
                if (restoredShare != null) {
                    shareTargetNote = restoredShare
                } else {
                    closeShareSheet()
                }
            }
        }
        onConsumeIdleLock()
        initializing = false
    }

    // Refresh list when filters change
    LaunchedEffect(
        vaultStatus.unlocked,
        searchQuery,
        searchScope,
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

    // Reload index (catching external widget/tile quick captures), refresh inbox badge & run 6h throttled maintenance upon returning to foreground
    LaunchedEffect(vaultStatus.unlocked, foregroundTrigger) {
        if (vaultStatus.unlocked && foregroundTrigger > 0) {
            saveCoordinator.awaitIdle()
            withContext(Dispatchers.IO) {
                runCatching { vault.reloadIndexFromDisk() }
            }
            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed - lastMaintenanceElapsedMs >= 6L * 3_600_000L) {
                lastMaintenanceElapsedMs = nowElapsed
                withContext(Dispatchers.IO) {
                    runCatching { syncEngine.pruneInactiveDevices() }
                    runCatching { vault.purgeExpiredTrash(30) }
                }
            }
            val cur = route
            if (cur is AppRoute.Editor) {
                val nid = cur.note.id
                val curHash = (latestEditedNotes[nid] ?: cur.note).syncMeta.contentHash
                val diskNote = withContext(Dispatchers.IO) {
                    runCatching { vault.getNote(nid) }.getOrNull()
                }
                if (diskNote == null) {
                    latestEditedNotes.remove(nid)
                    navigateTo(AppRoute.List)
                } else if (vault.isNoteLockedEffective(nid)) {
                    latestEditedNotes.remove(nid)
                    noteLockStateVersion++
                    editorMountToken++
                    navigateTo(AppRoute.Editor(diskNote))
                } else if (diskNote.syncMeta.contentHash != curHash) {
                    latestEditedNotes[nid] = diskNote
                    noteLockStateVersion++
                    editorMountToken++
                    navigateTo(AppRoute.Editor(diskNote))
                }
            }
            refreshData()
            withContext(Dispatchers.IO) {
                runCatching { syncEngine.consumeAndReconnectAfterResume() }
                runCatching { syncEngine.reconcileSpaces() }
            }
            refreshInboxBadge()
        }
    }

    LaunchedEffect(vaultStatus.unlocked, openTodoBoardTrigger) {
        if (vaultStatus.unlocked && openTodoBoardTrigger > 0) {
            onConsumeOpenTodoBoard()
            val prev = route
            if (prev is AppRoute.Editor) {
                currentEditorFlushRegistry?.flushAll()
                saveCoordinator.awaitIdle()
            }
            refreshData()
            navigateTo(AppRoute.TodoBoard)
        }
    }

    // Collect live Shared Space events (incoming invites, member changes, auto-synced notes)
    LaunchedEffect(vaultStatus.unlocked) {
        if (!vaultStatus.unlocked) return@LaunchedEffect
        syncEngine.spaceEvents.collect { ev ->
            refreshData()
            refreshInboxBadge()
            if (ev.kind == "note_unshared") {
                val cur = route
                if (cur is AppRoute.Editor) {
                    val exists = withContext(Dispatchers.IO) { runCatching { vault.getNote(cur.note.id); true }.getOrDefault(false) }
                    if (!exists) {
                        latestEditedNotes.remove(cur.note.id)
                        navigateTo(AppRoute.List)
                    }
                }
            } else if (ev.kind == "invite") {
                showError("收到共享空间邀请")
            }
        }
    }

    // Real-time inbox watch with exponential backoff reconnect; decoupled via conflated Channel so SSE never stalls on heavy pull/inbox I/O
    val syncRelayEpoch by syncEngine.relayEpoch.collectAsState()
    LaunchedEffect(vaultStatus.unlocked, syncEngine.isBgResponderActive, syncRelayEpoch) {
        if (!vaultStatus.unlocked && !syncEngine.isBgResponderActive) return@LaunchedEffect
        val wakeChannel = Channel<Unit>(Channel.CONFLATED)
        val consumerJob = launch(Dispatchers.IO) {
            for (ignored in wakeChannel) {
                runCatching {
                    if (vault.isUnlocked) {
                        refreshInboxBadge()
                    } else if (syncEngine.isBgResponderActive) {
                        syncEngine.pollInboxControlsOnly()
                    }
                }.onFailure { err ->
                    if (err !is kotlinx.coroutines.CancellationException) {
                        DiagLogger.recordError("SYNC-INBOX-WATCH", "收件箱监听处理失败", err)
                    }
                }
            }
        }
        try {
            var backoffMs = 2_000L
            while (vault.isUnlocked || syncEngine.isBgResponderActive) {
                runCatching {
                    wakeChannel.trySend(Unit)
                    syncEngine.watchInbox().collect {
                        backoffMs = 2_000L
                        wakeChannel.trySend(Unit)
                    }
                }
                if (!vault.isUnlocked && !syncEngine.isBgResponderActive) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(30_000L)
            }
        } finally {
            wakeChannel.close()
            consumerJob.cancel()
        }
    }

    RunNoteTheme(
        windowSecure = vaultStatus.hasPassword || activeEditorHasLock,
        onNotifyUserActivity = onUserActivity,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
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
            } else if (!vaultStatus.unlocked) {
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
            } else {

        fun navigateBackFromEditor(closingId: String) {
            if (editorBackStack.isNotEmpty()) {
                val prevId = editorBackStack.removeAt(editorBackStack.lastIndex)
                scope.launch {
                    saveCoordinator.awaitIdle()
                    val prevNote = latestEditedNotes[prevId]
                        ?: withContext(Dispatchers.IO) { runCatching { vault.getNote(prevId) }.getOrNull() }
                    if ((route as? AppRoute.Editor)?.note?.id != closingId) {
                        latestEditedNotes.remove(closingId)
                    }
                    if (prevNote != null && !prevNote.trashed) {
                        if (!vault.isNoteLockedEffective(prevNote.id)) {
                            latestEditedNotes[prevNote.id] = prevNote
                        } else {
                            latestEditedNotes.remove(prevNote.id)
                        }
                        editorMountToken++
                        navigateTo(AppRoute.Editor(prevNote))
                        refreshData()
                    } else {
                        val fallbackDest = if (returnToTodoFromEditor) {
                            returnToTodoFromEditor = false
                            AppRoute.TodoBoard
                        } else {
                            AppRoute.List
                        }
                        latestEditedNotes.remove(closingId)
                        navigateTo(fallbackDest)
                        refreshData()
                    }
                }
                return
            }

            val dest = if (returnToTodoFromEditor) {
                returnToTodoFromEditor = false
                AppRoute.TodoBoard
            } else {
                AppRoute.List
            }
            navigateTo(dest)
            scope.launch {
                saveCoordinator.awaitIdle()
                if ((route as? AppRoute.Editor)?.note?.id != closingId) {
                    latestEditedNotes.remove(closingId)
                }
                refreshData()
            }
        }

        BackHandler(enabled = route !is AppRoute.List) {
            val prevRoute = route
            if (prevRoute is AppRoute.Editor) {
                currentEditorFlushRegistry?.flushAll()
                navigateBackFromEditor(prevRoute.note.id)
            } else {
                navigateTo(AppRoute.List)
            }
        }

        when (val currentRoute = route) {
            is AppRoute.List -> {
                NoteListScreen(
                    notes = notes,
                    searchResults = searchResults,
                    notebooks = config.notebooks,
                    searchQuery = searchQuery,
                    searchScope = searchScope,
                    selectedType = selectedType,
                    selectedNotebookId = selectedNotebookId,
                    selectedTag = selectedTag,
                    sortOrder = sortOrder,
                    favoriteOnly = favoriteOnly,
                    trashedOnly = trashedOnly,
                    inboxCount = inboxCount,
                    pendingTodoCount = allTodos.count { !it.checked },
                    openingNote = openingNote,
                    snackbarHostState = snackbarHostState,
                    onSearchQueryChange = { searchQuery = it },
                    onSelectSearchScope = { searchScope = it },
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
                            searchScope = "all"
                        }
                    },
                    onAddNotebook = { name, color ->
                        val res = saveCoordinator.mutex.withLock {
                            withContext(Dispatchers.IO) {
                                runCatching { vault.addNotebook(name, color) }
                            }
                        }
                        res.fold(
                            onSuccess = {
                                refreshData()
                                true
                            },
                            onFailure = {
                                showError(it.message ?: "创建笔记本失败")
                                false
                            },
                        )
                    },
                    onRenameNotebook = { id, name, color ->
                        val res = saveCoordinator.mutex.withLock {
                            withContext(Dispatchers.IO) {
                                runCatching { vault.renameNotebook(id, name, color) }
                            }
                        }
                        res.fold(
                            onSuccess = {
                                refreshData()
                                true
                            },
                            onFailure = {
                                showError(it.message ?: "重命名失败")
                                false
                            },
                        )
                    },
                    onDeleteNotebook = { id ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.deleteNotebook(id) }
                                }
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
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.moveNoteOrder(noteId, direction) }
                                }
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
                                if (!vault.isNoteLockedEffective(full.id)) {
                                    latestEditedNotes[full.id] = full
                                } else {
                                    latestEditedNotes.remove(full.id)
                                }
                                editorMountToken++
                                navigateTo(AppRoute.Editor(full))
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
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val created = vault.createNote(type = type, notebookId = targetNb)
                                        if (targetNb?.startsWith("space_") == true) {
                                            val ownerId = localDeviceId.ifBlank { runCatching { syncEngine.getLocalDeviceId() }.getOrDefault("") }
                                            if (ownerId.isNotBlank()) {
                                                val owned = created.copy(spaceOwnerId = ownerId)
                                                vault.saveNote(owned, skipAutoHistory = true)
                                                owned
                                            } else {
                                                created
                                            }
                                        } else {
                                            created
                                        }
                                    }
                                }
                            }
                            openingNote = false
                            res.onSuccess { created ->
                                scheduleAutoPushIfNeeded(com.yellowdking.runnote.data.makeNoteSummary(created))
                                latestEditedNotes[created.id] = created
                                editorMountToken++
                                refreshData()
                                navigateTo(AppRoute.Editor(created))
                            }.onFailure { err ->
                                showError(err.message ?: "新建笔记失败")
                            }
                        }
                    },
                    onShareNote = { summary ->
                        openShareSheetFor(summary)
                    },
                    onTogglePin = { summary ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val note = vault.getNote(summary.id)
                                        vault.saveNote(note.copy(pinned = !note.pinned), skipAutoHistory = true)
                                    }
                                }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "操作失败") }
                        }
                    },
                    onToggleFavorite = { summary ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val note = vault.getNote(summary.id)
                                        vault.saveNote(note.copy(favorite = !note.favorite), skipAutoHistory = true)
                                    }
                                }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "操作失败") }
                        }
                    },
                    onDuplicateNote = { summary ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.duplicateNote(summary.id) }
                                }
                            }
                            res.onSuccess { refreshData() }
                                .onFailure { showError(it.message ?: "创建副本失败") }
                        }
                    },
                    onDeleteNote = { summary, permanent ->
                        autoPushJobs.remove(summary.id)?.cancel()
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.deleteNote(summary.id, permanent) }
                                }
                            }
                            res.onSuccess {
                                if (!permanent && summary.notebookId?.trim()?.lowercase()?.startsWith("space_") == true) {
                                    scope.launch(Dispatchers.IO) { runCatching { syncEngine.pushSpaceNote(summary.id) } }
                                }
                                refreshData()
                            }
                                .onFailure { showError(it.message ?: "删除失败") }
                        }
                    },
                    onRestoreNote = { summary ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.restoreNote(summary.id) }
                                }
                            }
                            res.onSuccess {
                                if (summary.notebookId?.trim()?.lowercase()?.startsWith("space_") == true) {
                                    scope.launch(Dispatchers.IO) { runCatching { syncEngine.pushSpaceNote(summary.id) } }
                                }
                                refreshData()
                            }
                                .onFailure { showError(it.message ?: "恢复失败") }
                        }
                    },
                    onEmptyTrash = {
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.emptyTrash() }
                                }
                            }
                            res.onSuccess { count ->
                                refreshData()
                                showError(if (count > 0) "已清空 $count 篇笔记" else "废纸篓为空")
                            }.onFailure { err ->
                                showError(err.message ?: "清空失败")
                            }
                        }
                    },
                    onOpenTodoBoard = {
                        navigateTo(AppRoute.TodoBoard)
                    },
                    localDeviceId = localDeviceId,
                    peerLabelMap = peerLabelMap,
                    onShareNoteToSpace = { nid, sid -> shareNoteToSpace(nid, sid) },
                    onUnshareSpaceNote = { nid -> unshareSpaceNote(nid) },
                    onCopySpaceNoteToLocal = { nid -> copySpaceNoteToLocal(nid) },
                    onBatchAddNotesToSpace = { sid, nids -> batchShareNotesToSpace(sid, nids) },
                    loadCandidateNotesForSpace = { sid -> loadCandidateNotesForSpace(sid) },
                    onOpenSpacesTab = { autoCreate -> openShareSheetFor(null, initialTab = "spaces", autoCreateSpace = autoCreate) },
                    onOpenQuickCapture = {
                        quickCaptureToken++
                        showQuickCaptureSheet = true
                    },
                    onOpenSync = {
                        openShareSheetFor(null)
                    },
                    onOpenSettings = {
                        navigateTo(AppRoute.Settings)
                    },
                )
            }

            is AppRoute.TodoBoard -> {
                TodoBoardScreen(
                    todos = allTodos,
                    snackbarHostState = snackbarHostState,
                    onBack = { navigateTo(AppRoute.List) },
                    onQuickAddTodo = { text, dueAt ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        TodoAggregator.quickAddTodo(vault, text, dueAt)
                                    }
                                }
                            }
                            res.onSuccess { saved ->
                                scheduleAutoPushIfNeeded(makeNoteSummary(saved))
                                refreshData()
                            }.onFailure { err ->
                                showError(err.message ?: "添加失败")
                            }
                        }
                    },
                    onToggleTodo = { item, checked ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val ok = TodoAggregator.toggleTodoInVault(
                                            vault = vault,
                                            noteId = item.noteId,
                                            itemIndex = item.itemIndex,
                                            checked = checked,
                                        )
                                        if (ok) vault.getNote(item.noteId) else null
                                    }
                                }
                            }
                            res.onSuccess { updatedNote ->
                                if (updatedNote != null) {
                                    scheduleAutoPushIfNeeded(makeNoteSummary(updatedNote))
                                }
                                refreshData()
                            }.onFailure { err ->
                                showError(err.message ?: "更新失败")
                            }
                        }
                    },
                    onUpdateTodoDue = { item, dueAt ->
                        scope.launch {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val ok = TodoAggregator.updateTodoDueInVault(
                                            vault = vault,
                                            noteId = item.noteId,
                                            itemIndex = item.itemIndex,
                                            dueAt = dueAt,
                                        )
                                        if (ok) vault.getNote(item.noteId) else null
                                    }
                                }
                            }
                            res.onSuccess { updatedNote ->
                                if (updatedNote != null) {
                                    scheduleAutoPushIfNeeded(makeNoteSummary(updatedNote))
                                }
                                refreshData()
                            }.onFailure { err ->
                                showError(err.message ?: "设置提醒失败")
                            }
                        }
                    },
                    onOpenNote = { noteId ->
                        if (openingNote) return@TodoBoardScreen
                        scope.launch {
                            openingNote = true
                            saveCoordinator.awaitIdle()
                            val res = withContext(Dispatchers.IO) {
                                runCatching { vault.getNote(noteId) }
                            }
                            openingNote = false
                            res.onSuccess { full ->
                                editorBackStack.clear()
                                returnToTodoFromEditor = true
                                if (!vault.isNoteLockedEffective(full.id)) {
                                    latestEditedNotes[full.id] = full
                                } else {
                                    latestEditedNotes.remove(full.id)
                                }
                                editorMountToken++
                                navigateTo(AppRoute.Editor(full))
                            }.onFailure { err ->
                                showError(err.message ?: "打开笔记失败")
                            }
                        }
                    },
                )
            }

            is AppRoute.Editor -> {
                val activeNote = currentRoute.note
                val isEditorNoteLocked = remember(
                    activeNote.id,
                    noteLockStateVersion,
                    editorMountToken,
                    vaultStatus.unlocked,
                ) {
                    vault.isUnlocked && vault.isNoteLockedEffective(activeNote.id)
                }

                if (isEditorNoteLocked) {
                    val gateLockInfo = NotePrivacyLockEngine.normalizeNoteLock(activeNote.noteLock)
                    DisposableEffect(activeNote.id) {
                        currentEditorFlushRegistry = null
                        onDispose {}
                    }
                    LockedNoteGateScreen(
                        noteTitle = activeNote.title,
                        biometricAllowed = gateLockInfo?.biometricAllowed == true,
                        onBack = { navigateBackFromEditor(activeNote.id) },
                        onUnlockPasscode = { passcode ->
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.unlockNoteWithPasscode(activeNote.id, passcode) }
                                }
                            }
                            res.map { unlocked ->
                                latestEditedNotes[unlocked.id] = unlocked
                                noteLockStateVersion++
                                editorMountToken++
                                navigateTo(AppRoute.Editor(unlocked))
                                refreshData()
                            }
                        },
                        onUnlockBiometric = {
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.unlockNoteWithBiometrics(activeNote.id) }
                                }
                            }
                            res.map { unlocked ->
                                latestEditedNotes[unlocked.id] = unlocked
                                noteLockStateVersion++
                                editorMountToken++
                                navigateTo(AppRoute.Editor(unlocked))
                                refreshData()
                            }
                        },
                    )
                } else {
                key(activeNote.id, editorMountToken) {
                    val mountToken = editorMountToken
                    val editorFlushRegistry = remember { ActiveEditorFlushRegistry() }
                    var showSetNoteLockDialog by remember { mutableStateOf(false) }
                    var setLockModifyingExisting by remember { mutableStateOf(false) }
                    var showManageNoteLockSheet by remember { mutableStateOf(false) }
                    var showRemoveNoteLockDialog by remember { mutableStateOf(false) }

                    DisposableEffect(editorFlushRegistry) {
                        currentEditorFlushRegistry = editorFlushRegistry
                        onDispose {
                            if (currentEditorFlushRegistry === editorFlushRegistry) {
                                currentEditorFlushRegistry = null
                            }
                        }
                    }

                    val isActiveSpaceNote = activeNote.notebookId?.startsWith("space_") == true
                    val activeSpaceOwner = activeNote.spaceOwnerId.trim().lowercase()
                    val isReadOnlySpaceNote = isActiveSpaceNote &&
                        activeSpaceOwner.isNotEmpty() &&
                        localDeviceId.isNotBlank() &&
                        activeSpaceOwner != localDeviceId.trim().lowercase()

                    val onSaveNote: (Note) -> Unit = { updated ->
                        onUserActivity()
                        if (!isReadOnlySpaceNote && mountToken == editorMountToken) {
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
                        editorFlushRegistry.discardOnDispose = true
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.deleteNote(nid, permanent = false) }
                                }
                            }
                            res.onSuccess {
                                latestEditedNotes.remove(nid)
                                editorMountToken++
                                navigateTo(AppRoute.List)
                                refreshData()
                            }.onFailure {
                                editorFlushRegistry.discardOnDispose = false
                                showError(it.message ?: "移入废纸篓失败")
                            }
                        }
                    }

                    val onRestoreActiveFromTrash: () -> Unit = {
                        val nid = activeNote.id
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.restoreNote(nid)
                                        vault.getNote(nid)
                                    }
                                }
                            }
                            res.onSuccess { restored ->
                                latestEditedNotes[nid] = restored
                                editorMountToken++
                                navigateTo(AppRoute.Editor(restored))
                                refreshData()
                            }.onFailure {
                                showError(it.message ?: "恢复失败")
                            }
                        }
                    }

                    val onPermanentDeleteActive: () -> Unit = {
                        val nid = activeNote.id
                        autoPushJobs.remove(nid)?.cancel()
                        editorFlushRegistry.discardOnDispose = true
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val res = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching { vault.deleteNote(nid, permanent = true) }
                                }
                            }
                            res.onSuccess {
                                latestEditedNotes.remove(nid)
                                editorMountToken++
                                navigateTo(AppRoute.List)
                                refreshData()
                            }.onFailure {
                                editorFlushRegistry.discardOnDispose = false
                                showError(it.message ?: "删除失败")
                            }
                        }
                    }

                    val onShareActive: () -> Unit = {
                        val nid = activeNote.id
                        editorFlushRegistry.flushAll()
                        scope.launch {
                            saveCoordinator.awaitIdle()
                            val latest = latestEditedNotes[nid]
                                ?: withContext(Dispatchers.IO) { runCatching { vault.getNote(nid) }.getOrNull() }
                                ?: activeNote
                            openShareSheetFor(makeNoteSummary(latest))
                        }
                    }

                    val onBackToList: () -> Unit = {
                        val nid = activeNote.id
                        editorFlushRegistry.flushAll()
                        navigateBackFromEditor(nid)
                    }

                    val openLinkedNoteFromActive: (String) -> Unit = { targetNoteId ->
                        if (!openingNote && targetNoteId.isNotBlank() && targetNoteId != activeNote.id) {
                            editorFlushRegistry.flushAll()
                            scope.launch {
                                openingNote = true
                                saveCoordinator.awaitIdle()
                                val res = withContext(Dispatchers.IO) {
                                    runCatching { vault.getNote(targetNoteId) }
                                }
                                openingNote = false
                                res.onSuccess { target ->
                                    if (editorBackStack.lastOrNull() != activeNote.id) {
                                        editorBackStack.add(activeNote.id)
                                    }
                                    if (!vault.isNoteLockedEffective(target.id)) {
                                        latestEditedNotes[target.id] = target
                                    } else {
                                        latestEditedNotes.remove(target.id)
                                    }
                                    editorMountToken++
                                    navigateTo(AppRoute.Editor(target))
                                }.onFailure {
                                    showError("未找到关联笔记")
                                }
                            }
                        }
                    }

                    val openOrCreateWikiLinkFromActive: (String) -> Unit = { rawTarget ->
                        if (!openingNote && rawTarget.isNotBlank()) {
                            editorFlushRegistry.flushAll()
                            scope.launch {
                                openingNote = true
                                saveCoordinator.awaitIdle()
                                val res = saveCoordinator.mutex.withLock {
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            NoteLinkGraphEngine.resolveOrCreateWikiLink(
                                                vault = vault,
                                                rawTarget = rawTarget,
                                                notebookId = activeNote.notebookId,
                                            )
                                        }
                                    }
                                }
                                openingNote = false
                                res.onSuccess { target ->
                                    if (target.id != activeNote.id) {
                                        if (editorBackStack.lastOrNull() != activeNote.id) {
                                            editorBackStack.add(activeNote.id)
                                        }
                                        if (!vault.isNoteLockedEffective(target.id)) {
                                            latestEditedNotes[target.id] = target
                                        } else {
                                            latestEditedNotes.remove(target.id)
                                        }
                                        editorMountToken++
                                        refreshData()
                                        navigateTo(AppRoute.Editor(target))
                                    }
                                }.onFailure { err ->
                                    showError(err.message ?: "无法打开关联笔记")
                                }
                            }
                        }
                    }

                    val liveEditorNote = latestEditedNotes[activeNote.id] ?: activeNote
                    val activeLockConfig = NotePrivacyLockEngine.normalizeNoteLock(liveEditorNote.noteLock)

                    val hostCallbacks = EditorChromeHost(
                        vault = vault,
                        flushRegistry = editorFlushRegistry,
                        enqueueSaveTask = { block -> saveCoordinator.enqueue(block) },
                        awaitPendingSave = { saveCoordinator.awaitIdle() },
                        onFlushPending = { editorFlushRegistry.flushAll() },
                        onShareText = { shareNoteAsMarkdown(activeNote) },
                        onExportPdf = { triggerExportNotePdf(activeNote) },
                        onExportLongImage = { triggerExportNoteLongImage(activeNote) },
                        onNoteRestored = { restored ->
                            latestEditedNotes[restored.id] = restored
                            editorMountToken++
                            navigateTo(AppRoute.Editor(restored))
                            scheduleAutoPushIfNeeded(makeNoteSummary(restored))
                            scope.launch { refreshData() }
                        },
                        onRestoreFromTrash = onRestoreActiveFromTrash,
                        onPermanentDelete = onPermanentDeleteActive,
                        onOpenNoteById = openLinkedNoteFromActive,
                        onOpenOrCreateWikiLink = openOrCreateWikiLinkFromActive,
                        isNoteLockedConfig = activeLockConfig != null,
                        onLockActionClick = {
                            editorFlushRegistry.flushAll()
                            if (activeLockConfig != null) {
                                showManageNoteLockSheet = true
                            } else {
                                setLockModifyingExisting = false
                                showSetNoteLockDialog = true
                            }
                        },
                        isReadOnlySpaceNote = isReadOnlySpaceNote,
                        spaceOwnerLabel = if (isReadOnlySpaceNote) peerLabelMap[activeSpaceOwner].orEmpty() else "",
                        onShareNoteToSpace = { sid ->
                            editorFlushRegistry.flushAll()
                            shareNoteToSpace(activeNote.id, sid)
                        },
                        onUnshareSpaceNote = {
                            editorFlushRegistry.discardOnDispose = true
                            unshareSpaceNote(activeNote.id)
                        },
                        onCopySpaceNoteToLocal = {
                            copySpaceNoteToLocal(activeNote.id)
                        },
                        onOpenCreateSpace = {
                            editorFlushRegistry.flushAll()
                            openShareSheetFor(null, initialTab = "spaces", autoCreateSpace = true)
                        },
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
                                voiceConfig = config.voice,
                                vault = vault,
                                onCreateTextNote = { newTitle, mdBody ->
                                    editorFlushRegistry.flushAll()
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
                                            navigateTo(AppRoute.Editor(savedNote))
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
                            "voice" -> VoiceNoteEditor(
                                note = activeNote,
                                notebooks = config.notebooks,
                                voiceConfig = config.voice,
                                vault = vault,
                                onBack = onBackToList,
                                onShare = onShareActive,
                                onSaveNote = onSaveNote,
                                onDeleteNote = onDeleteActive,
                            )
                            else -> TextNoteEditor(
                                note = activeNote,
                                notebooks = config.notebooks,
                                ocrConfig = config.ocr,
                                voiceConfig = config.voice,
                                vault = vault,
                                backgroundScope = scope,
                                onBack = onBackToList,
                                onShare = onShareActive,
                                onSaveNote = onSaveNote,
                                onDeleteNote = onDeleteActive,
                                onOpenLinkedNote = { targetNoteId ->
                                    openLinkedNoteFromActive(targetNoteId)
                                },
                                onReplaceNoteAsset = { oldAssetId, newBytes, mime ->
                                    saveCoordinator.awaitIdle()
                                    val replaced = saveCoordinator.mutex.withLock {
                                        withContext(Dispatchers.IO) {
                                            vault.replaceNoteAsset(
                                                noteId = activeNote.id,
                                                oldAssetId = oldAssetId,
                                                newBytes = newBytes,
                                                mime = mime,
                                                markOcrIndexed = true,
                                            )
                                        }
                                    }
                                    latestEditedNotes[replaced.note.id] = replaced.note
                                    scheduleAutoPushIfNeeded(replaced.summary)
                                    refreshData()
                                    replaced
                                },
                            )
                        }

                        if (showSetNoteLockDialog) {
                            SetNoteLockDialog(
                                isModifyingExisting = setLockModifyingExisting,
                                initialBiometricAllowed = activeLockConfig?.biometricAllowed ?: true,
                                onDismiss = { showSetNoteLockDialog = false },
                                onConfirm = { currentPasscode, newPasscode, bioAllowed ->
                                    editorFlushRegistry.flushAll()
                                    saveCoordinator.awaitIdle()
                                    val res = saveCoordinator.mutex.withLock {
                                        withContext(Dispatchers.IO) {
                                            runCatching {
                                                val summary = vault.setNoteLock(
                                                    noteId = activeNote.id,
                                                    passcode = newPasscode,
                                                    biometricAllowed = bioAllowed,
                                                    currentPasscode = currentPasscode,
                                                )
                                                summary to vault.getNote(activeNote.id)
                                            }
                                        }
                                    }
                                    res.map { (summary, freshNote) ->
                                        latestEditedNotes[freshNote.id] = freshNote
                                        noteLockStateVersion++
                                        editorMountToken++
                                        navigateTo(AppRoute.Editor(freshNote))
                                        scheduleAutoPushIfNeeded(summary)
                                        refreshData()
                                    }
                                },
                            )
                        }

                        if (showManageNoteLockSheet) {
                            ManageNoteLockSheet(
                                onRelockNow = {
                                    editorFlushRegistry.flushAll()
                                    scope.launch {
                                        saveCoordinator.awaitIdle()
                                        val res = saveCoordinator.mutex.withLock {
                                            withContext(Dispatchers.IO) {
                                                runCatching {
                                                    vault.relockNote(activeNote.id)
                                                    vault.getNote(activeNote.id)
                                                }
                                            }
                                        }
                                        res.onSuccess { freshNote ->
                                            latestEditedNotes.remove(activeNote.id)
                                            noteLockStateVersion++
                                            editorMountToken++
                                            navigateTo(AppRoute.Editor(freshNote))
                                            refreshData()
                                        }.onFailure { err ->
                                            showError(err.message ?: "操作失败")
                                        }
                                    }
                                },
                                onChangePasscode = {
                                    setLockModifyingExisting = true
                                    showSetNoteLockDialog = true
                                },
                                onRemoveLock = {
                                    showRemoveNoteLockDialog = true
                                },
                                onDismiss = { showManageNoteLockSheet = false },
                            )
                        }

                        if (showRemoveNoteLockDialog) {
                            RemoveNoteLockDialog(
                                biometricAllowed = activeLockConfig?.biometricAllowed == true,
                                onDismiss = { showRemoveNoteLockDialog = false },
                                onConfirmRemove = { passcode, bioVerified ->
                                    editorFlushRegistry.flushAll()
                                    saveCoordinator.awaitIdle()
                                    val res = saveCoordinator.mutex.withLock {
                                        withContext(Dispatchers.IO) {
                                            runCatching {
                                                val summary = vault.removeNoteLock(
                                                    noteId = activeNote.id,
                                                    passcode = passcode,
                                                    biometricVerified = bioVerified,
                                                )
                                                summary to vault.getNote(activeNote.id)
                                            }
                                        }
                                    }
                                    res.map { (summary, freshNote) ->
                                        latestEditedNotes[freshNote.id] = freshNote
                                        noteLockStateVersion++
                                        editorMountToken++
                                        navigateTo(AppRoute.Editor(freshNote))
                                        scheduleAutoPushIfNeeded(summary)
                                        refreshData()
                                    }
                                },
                            )
                        }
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
                    onBack = { navigateTo(AppRoute.List) },
                    onConfigUpdated = { config = it },
                    onVaultStatusUpdated = { updatedStatus ->
                        vaultStatus = updatedStatus
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                TodoReminderScheduler.syncAllReminders(
                                    context = context,
                                    todos = allTodos,
                                    isPasswordProtected = updatedStatus.hasPassword,
                                )
                            }
                        }
                    },
                    onVaultLocked = {
                        currentEditorFlushRegistry?.flushAll()
                        scope.launch {
                            cancelAllAutoPush()
                            saveCoordinator.awaitIdle()
                            val nextStatus = saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    val keepBg = runCatching { syncEngine.hasBgSyncTargets() }.getOrDefault(false)
                                    runCatching { syncEngine.lock(keepBgWatch = keepBg) }
                                    runCatching { vault.lock(preserveBgSync = keepBg) }
                                    runCatching { purgeTemporaryExportCache(context.cacheDir, 0L) }
                                    runCatching { vault.status() }.getOrNull()
                                }
                            }
                            if (nextStatus != null) vaultStatus = nextStatus
                            clearSessionUiState()
                        }
                    },
                    onBackupRestored = { restored ->
                        scope.launch {
                            cancelAllAutoPush()
                            saveCoordinator.awaitIdle()
                            withContext(Dispatchers.IO) {
                                runCatching { syncEngine.lock() }
                                runCatching { purgeTemporaryExportCache(context.cacheDir, 0L) }
                            }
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
                    onRestoreBackupUri = { uri -> restoreFromBackupUri(uri) },
                    restoreBusy = authBusy,
                    snackbarHostState = snackbarHostState,
                    taskScope = scope,
                )
            }
        }

        if (showShareSheet) {
            ShareSyncSheet(
                syncEngine = syncEngine,
                noteToShare = shareTargetNote,
                initialInboxCount = inboxCount,
                initialTab = shareInitialTab,
                autoOpenCreateSpace = shareAutoCreateSpace,
                onMoveNoteToSpace = { nid, sid -> if (sid != null) shareNoteToSpace(nid, sid) },
                onBatchAddNotesToSpace = { sid, nids -> batchShareNotesToSpace(sid, nids) },
                loadCandidateNotesForSpace = { sid -> loadCandidateNotesForSpace(sid) },
                onOpenReceivedNote = { noteId ->
                    closeShareSheet()
                    scope.launch {
                        saveCoordinator.awaitIdle()
                        val res = withContext(Dispatchers.IO) {
                            runCatching { vault.getNote(noteId) }
                        }
                        res.onSuccess { full ->
                            if (!vault.isNoteLockedEffective(full.id)) {
                                latestEditedNotes[full.id] = full
                            } else {
                                latestEditedNotes.remove(full.id)
                            }
                            noteLockStateVersion++
                            editorMountToken++
                            navigateTo(AppRoute.Editor(full))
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
                                navigateTo(AppRoute.List)
                            } else if (vault.isNoteLockedEffective(nid)) {
                                latestEditedNotes.remove(nid)
                                noteLockStateVersion++
                                editorMountToken++
                                navigateTo(AppRoute.Editor(diskNote))
                            } else if (diskNote.syncMeta.contentHash != curHash) {
                                latestEditedNotes[nid] = diskNote
                                noteLockStateVersion++
                                editorMountToken++
                                navigateTo(AppRoute.Editor(diskNote))
                            } else {
                                latestEditedNotes[nid] = diskNote
                            }
                        }
                    }
                },
                onDismiss = {
                    closeShareSheet()
                    scope.launch { refreshInboxBadge() }
                },
            )
        }

        if (showQuickCaptureSheet && vaultStatus.unlocked) {
            val quickSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showQuickCaptureSheet = false },
                sheetState = quickSheetState,
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                dragHandle = null,
            ) {
                SyncDialogWindowSecureFlag()
                Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    QuickCapturePanel(
                        initialMode = QUICK_MODE_TEXT,
                        windowFocused = true,
                        launchToken = quickCaptureToken,
                        requiresPasswordUnlock = false,
                        onUnlockAndSaveText = { _, rawText, imgBytes, imgMime, appendDaily ->
                            val targetNb = selectedNotebookId?.takeIf { it != UNASSIGNED_NOTEBOOK_ID }
                            saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.captureQuickNote(
                                            rawText = rawText,
                                            imageBytes = imgBytes,
                                            imageMime = imgMime,
                                            appendToDaily = appendDaily,
                                            notebookId = targetNb,
                                        )
                                    }
                                }
                            }
                        },
                        onUnlockAndSaveVoice = { _, audioBytes, durationMs, rawText, appendDaily ->
                            val targetNb = selectedNotebookId?.takeIf { it != UNASSIGNED_NOTEBOOK_ID }
                            saveCoordinator.mutex.withLock {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        vault.captureQuickVoice(
                                            audioBytes = audioBytes,
                                            durationMs = durationMs,
                                            rawNoteText = rawText,
                                            appendToDaily = appendDaily,
                                            notebookId = targetNb,
                                        )
                                    }
                                }
                            }
                        },
                        onDismiss = { showQuickCaptureSheet = false },
                        onSaved = { savedNote ->
                            showQuickCaptureSheet = false
                            scheduleAutoPushIfNeeded(makeNoteSummary(savedNote))
                            scope.launch {
                                refreshData()
                                snackbarHostState.showSnackbar("已保存")
                            }
                        },
                    )
                }
            }
        }
            }
            if (isPrivacyShieldVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(RunNoteTheme.colors.bgApp),
                )
            }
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
