package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.diag.DiagLogger
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import com.yellowdking.runnote.core.search.DocTextCacheEnvelope
import com.yellowdking.runnote.core.search.FtsSearchEngine
import com.yellowdking.runnote.core.search.SemanticVisionEngine
import com.yellowdking.runnote.core.search.VisualTagsCacheEnvelope
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipInputStream
import kotlin.concurrent.withLock

@Serializable
private data class IndexEnvelope(
    val version: Int = 2,
    val notes: Map<String, NoteSummary> = emptyMap(),
)

@Serializable
internal data class AssetHeaderMeta(
    val mime: String = "image/png",
)

/**
 * Thread-safe encrypted vault storage manager for RunNote Android.
 * Mirrors Windows RunNote's `RunNoteConfig/` encrypted directory layout & 3-way sync merge rules.
 */
class VaultManager internal constructor(
    val dataDir: File,
    private val kdfIterations: Int,
    private val historyMinIntervalMs: Long,
    private val historyMaxPerNote: Int,
    private val appVersion: String,
    private val migrationSealer: MigrationKeySealer,
) {
    constructor(
        dataDir: File,
        kdfIterations: Int = VaultCrypto.DEFAULT_PBKDF2_ITERATIONS,
        historyMinIntervalMs: Long = 120_000L,
        historyMaxPerNote: Int = 30,
        appVersion: String = "3.4.0",
    ) : this(
        dataDir = dataDir,
        kdfIterations = kdfIterations,
        historyMinIntervalMs = historyMinIntervalMs,
        historyMaxPerNote = historyMaxPerNote,
        appVersion = appVersion,
        migrationSealer = AndroidKeyStoreMigrationSealer,
    )

    companion object {
        @Volatile
        var onMutationListener: ((File) -> Unit)? = null

        fun extractSearchAndExcerpt(note: Note): Pair<String, String> =
            NoteBlockRegistry.extractNoteSearchAndExcerpt(note)
    }

    private fun notifyVaultMutated() {
        runCatching { onMutationListener?.invoke(dataDir) }
    }

    private val lock = ReentrantLock()
    private val rng = SecureRandom()

    val notesDir: File = File(dataDir, "notes")
    val historyDir: File = File(dataDir, "history")
    val assetsDir: File = File(dataDir, "assets")
    val backupsDir: File = File(dataDir, "backups")
    val manifestFile: File = File(dataDir, "vault.json")
    val configFile: File = File(dataDir, "config.enc")
    val indexFile: File = File(dataDir, "index.enc")
    val docTextCacheFile: File = File(dataDir, "doc_text_cache.enc")
    val visualTagsCacheFile: File = File(dataDir, "visual_tags_cache.enc")
    val syncStateFile: File = File(dataDir, "sync_state.enc")
    internal val syncMigrationFile: File = File(dataDir, "sync_state.migration.enc")

    @Volatile
    var stateEpoch: Long = 0L
        private set

    private var dek: ByteArray? = null
    private var bgSyncDek: ByteArray? = null
    private var pendingSyncStateMigration: ByteArray? = null
    private var manifest: VaultManifest? = null
    private var config: AppConfig = AppConfig()
    private val index: MutableMap<String, NoteSummary> = LinkedHashMap()
    private val unlockedNoteIds: MutableSet<String> = HashSet()
    private val lastSnapshotMeta: MutableMap<String, Pair<Long, String>> = HashMap()
    private val assetMimeCache = ConcurrentHashMap<String, String>()
    private val docTextCache = ConcurrentHashMap<String, String>()
    private val visualTagsCache = ConcurrentHashMap<String, List<String>>()
    internal val ftsEngine = FtsSearchEngine()

    init {
        dataDir.mkdirs()
        sweepStaleVaultTempFiles(dataDir)
    }

    val isUnlocked: Boolean
        get() = lock.withLock { dek != null }

    val hasBgSyncAccess: Boolean
        get() = lock.withLock { dek != null || bgSyncDek != null }

    private inline fun <T> withBgSyncDek(block: (ByteArray) -> T): T {
        val key = (dek ?: bgSyncDek)?.copyOf() ?: throw VaultLockedException("请先解锁")
        return try {
            block(key)
        } finally {
            VaultCrypto.zeroBytes(key)
        }
    }

    val exists: Boolean
        get() = manifestFile.isFile

    private fun requireUnlocked() {
        if (dek == null) throw VaultLockedException("请先解锁")
    }

    private inline fun <T> withDek(block: (ByteArray) -> T): T {
        val key = dek?.copyOf() ?: throw VaultLockedException("请先解锁")
        return try {
            block(key)
        } finally {
            VaultCrypto.zeroBytes(key)
        }
    }

    private fun ensureDirs() {
        dataDir.mkdirs()
        notesDir.mkdirs()
        historyDir.mkdirs()
        assetsDir.mkdirs()
        backupsDir.mkdirs()
    }

    private fun readManifest(): VaultManifest? {
        if (!manifestFile.isFile) return null
        return try {
            RunNoteJson.decodeFromString(manifestFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            DiagLogger.recordError("VAULT-MANIFEST-CORRUPT", "保险库清单文件损坏: ${manifestFile.absolutePath}", e)
            throw VaultCorruptionException("保险库清单文件已损坏", e)
        }
    }

    private fun persistConfig() {
        withDek { key ->
            val blob = VaultCrypto.encryptJson(config, key, VaultCrypto.KIND_CONFIG, "config")
            VaultCrypto.atomicWriteBytes(configFile, blob)
        }
    }

    private fun persistIndex() {
        withDek { key ->
            val blob = VaultCrypto.encryptJson(IndexEnvelope(version = 2, notes = index.toMap()), key, VaultCrypto.KIND_INDEX, "index")
            VaultCrypto.atomicWriteBytes(indexFile, blob)
        }
        notifyVaultMutated()
    }

    private fun persistDocTextCache(key: ByteArray) {
        val blob = VaultCrypto.encryptJson(
            DocTextCacheEnvelope(version = 1, entries = docTextCache.toMap()),
            key,
            VaultCrypto.KIND_INDEX,
            "doc_text_cache",
        )
        VaultCrypto.atomicWriteBytes(docTextCacheFile, blob)
    }

    private fun persistVisualTagsCache(key: ByteArray) {
        val blob = VaultCrypto.encryptJson(
            VisualTagsCacheEnvelope(version = 1, entries = visualTagsCache.toMap()),
            key,
            VaultCrypto.KIND_INDEX,
            "visual_tags_cache",
        )
        VaultCrypto.atomicWriteBytes(visualTagsCacheFile, blob)
    }

    private fun collectVisualAssetIdsForNote(note: Note?): List<String> {
        if (note == null) return emptyList()
        val ids = LinkedHashSet<String>()
        val embeds = note.content["embeds"] as? JsonArray
        embeds?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val srcId = obj["sourceNoteId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (srcId.isNotEmpty() && !srcId.equals("undefined", ignoreCase = true)) return@forEach
            val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            if (ASSET_ID_REGEX.matches(aid)) ids.add(aid)
        }
        val mdStr = note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val htmlStr = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val inlineImgRe = Regex("""(?:data-asset-id=["']|asset://)([a-f0-9]{64})""", RegexOption.IGNORE_CASE)
        inlineImgRe.findAll("$mdStr\n$htmlStr").forEach { m ->
            ids.add(m.groupValues[1].lowercase())
        }
        for (video in parseTextVideoAttachments(note.content)) {
            if (video.posterAssetId.isNotBlank() && ASSET_ID_REGEX.matches(video.posterAssetId)) {
                ids.add(video.posterAssetId.lowercase())
            }
        }
        val bgAid = note.content["backgroundAssetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (ASSET_ID_REGEX.matches(bgAid)) ids.add(bgAid)
        return ids.toList()
    }

    private fun resolveNoteVisualTagsLocked(note: Note?, key: ByteArray): Pair<String, Boolean> {
        val imgAssetIds = collectVisualAssetIdsForNote(note)
        if (imgAssetIds.isEmpty()) return "" to false
        var mutated = false
        val allTags = LinkedHashSet<String>()
        for (aid in imgAssetIds) {
            val cached = visualTagsCache[aid]
            if (cached != null) {
                allTags.addAll(cached)
            } else {
                val rawPair = runCatching { decodeEncryptedAssetFile(assetsDir, aid, key) }.getOrNull() ?: continue
                if (!rawPair.second.lowercase().startsWith("image/")) continue
                val extracted = SemanticVisionEngine.extractVisualTagsFromBytes(rawPair.first, rawPair.second)
                visualTagsCache[aid] = extracted
                mutated = true
                allTags.addAll(extracted)
            }
        }
        return allTags.joinToString(" ") to mutated
    }

    private fun isNoteLockedEffectiveLocked(noteId: String): Boolean {
        val cleanId = noteId.trim()
        if (cleanId.isEmpty() || cleanId in unlockedNoteIds) return false
        val summary = index[cleanId]
        if (summary != null) {
            return summary.noteLocked
        }
        val key = dek ?: return false
        if (!SAFE_ID_REGEX.matches(cleanId)) return false
        val file = File(notesDir, "$cleanId.rn")
        if (!file.isFile) return false
        val note = runCatching {
            VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, cleanId)
        }.getOrNull() ?: return false
        return NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null
    }

    fun isNoteLockedEffective(noteId: String): Boolean = lock.withLock {
        requireUnlocked()
        isNoteLockedEffectiveLocked(noteId)
    }

    private fun indexNoteIntoFtsLocked(summary: NoteSummary, note: Note?, key: ByteArray) {
        if (summary.trashed) {
            ftsEngine.removeNote(summary.id)
            return
        }
        val lockedEff = summary.noteLocked && summary.id !in unlockedNoteIds
        if (lockedEff) {
            ftsEngine.upsertNote(summary = summary, note = null, isLockedEffective = true)
            return
        }
        var cacheMutated = false
        val (visualText, visualCacheMutated) = resolveNoteVisualTagsLocked(note, key)
        ftsEngine.upsertNote(
            summary = summary,
            note = note,
            isLockedEffective = false,
            visualTagsText = visualText,
        ) { doc ->
            val aid = doc.assetId.trim().lowercase()
            if (!ASSET_ID_REGEX.matches(aid)) return@upsertNote ""
            docTextCache[aid]?.let { return@upsertNote it }
            val rawPair = runCatching { decodeEncryptedAssetFile(assetsDir, aid, key) }.getOrNull()
                ?: return@upsertNote ""
            val extracted = FtsSearchEngine.extractDocumentBytesText(rawPair.first, doc.fileName, doc.mime)
            docTextCache[aid] = extracted
            cacheMutated = true
            extracted
        }
        if (cacheMutated) {
            runCatching { persistDocTextCache(key) }
        }
        if (visualCacheMutated) {
            runCatching { persistVisualTagsCache(key) }
        }
    }

    private fun rebuildFtsIndexLocked(key: ByteArray) {
        ftsEngine.closeAndClear()
        docTextCache.clear()
        visualTagsCache.clear()
        if (docTextCacheFile.isFile) {
            try {
                val loaded = VaultCrypto.decryptJson<DocTextCacheEnvelope>(
                    docTextCacheFile.readBytes(),
                    key,
                    VaultCrypto.KIND_INDEX,
                    "doc_text_cache",
                )
                for ((k, v) in loaded.entries) {
                    val clean = k.trim().lowercase()
                    if (ASSET_ID_REGEX.matches(clean)) {
                        docTextCache[clean] = v
                    }
                }
            } catch (_: VaultCryptoException) {
                runCatching { docTextCacheFile.delete() }
            }
        }
        if (visualTagsCacheFile.isFile) {
            try {
                val loaded = VaultCrypto.decryptJson<VisualTagsCacheEnvelope>(
                    visualTagsCacheFile.readBytes(),
                    key,
                    VaultCrypto.KIND_INDEX,
                    "visual_tags_cache",
                )
                for ((k, v) in loaded.entries) {
                    val clean = k.trim().lowercase()
                    if (ASSET_ID_REGEX.matches(clean)) {
                        visualTagsCache[clean] = v
                    }
                }
            } catch (_: VaultCryptoException) {
                runCatching { visualTagsCacheFile.delete() }
            }
        }
        var cacheMutated = false
        var visualMutated = false
        for (summary in index.values) {
            if (summary.trashed) continue
            val lockedEff = summary.noteLocked && summary.id !in unlockedNoteIds
            if (lockedEff) {
                ftsEngine.upsertNote(summary = summary, note = null, isLockedEffective = true)
                continue
            }
            val nFile = File(notesDir, "${summary.id}.rn")
            val note = if (nFile.isFile) {
                runCatching {
                    VaultCrypto.decryptJson<Note>(nFile.readBytes(), key, VaultCrypto.KIND_NOTE, summary.id)
                }.getOrNull()
            } else {
                null
            }
            val (visualText, noteVisualMutated) = resolveNoteVisualTagsLocked(note, key)
            if (noteVisualMutated) visualMutated = true
            ftsEngine.upsertNote(
                summary = summary,
                note = note,
                isLockedEffective = false,
                visualTagsText = visualText,
            ) { doc ->
                val aid = doc.assetId.trim().lowercase()
                if (!ASSET_ID_REGEX.matches(aid)) return@upsertNote ""
                docTextCache[aid]?.let { return@upsertNote it }
                val rawPair = runCatching { decodeEncryptedAssetFile(assetsDir, aid, key) }.getOrNull()
                    ?: return@upsertNote ""
                val extracted = FtsSearchEngine.extractDocumentBytesText(rawPair.first, doc.fileName, doc.mime)
                docTextCache[aid] = extracted
                cacheMutated = true
                extracted
            }
        }
        if (cacheMutated) {
            runCatching { persistDocTextCache(key) }
        }
        if (visualMutated) {
            runCatching { persistVisualTagsCache(key) }
        }
    }

    private fun maybeAutoCreateLocalSnapshotLocked() {
        if (index.isEmpty()) return
        val latest = listLocalSnapshotFilesNewestFirst(backupsDir).firstOrNull()
        val nowMs = System.currentTimeMillis()
        if (latest == null || (nowMs - latest.lastModified()) >= AUTO_LOCAL_SNAPSHOT_INTERVAL_MS) {
            runCatching { createLocalSnapshot() }
        }
    }

    private fun noteFile(noteId: String): File {
        require(SAFE_ID_REGEX.matches(noteId)) { "无效的笔记 ID" }
        return File(notesDir, "$noteId.rn")
    }

    private fun noteHistoryDir(noteId: String): File {
        require(SAFE_ID_REGEX.matches(noteId)) { "无效的笔记 ID" }
        return File(historyDir, noteId)
    }

    private fun versionFile(noteId: String, versionId: String): File {
        require(SAFE_ID_REGEX.matches(versionId)) { "无效的版本 ID" }
        return File(noteHistoryDir(noteId), "$versionId.rnh")
    }

    private fun nextTopSortOrder(pinned: Boolean): Double {
        val orders = index.values
            .filter { !it.trashed && it.pinned == pinned }
            .map { it.sortOrder }
        return if (orders.isEmpty()) 0.0 else (orders.min() - SORT_STEP)
    }

    // ---- Auth & Lifecycle ----

    fun status(): VaultStatus = lock.withLock {
        var corrupt = false
        val mf = try {
            manifest ?: readManifest()
        } catch (_: VaultCorruptionException) {
            corrupt = true
            null
        }
        VaultStatus(
            exists = mf != null || manifestFile.isFile,
            unlocked = dek != null,
            authMode = mf?.authMode,
            dataDir = dataDir.absolutePath,
            appVersion = appVersion,
            corrupt = corrupt,
        )
    }

    fun initVault(mode: String = "local", password: String = ""): VaultStatus = lock.withLock {
        if (exists) throw IllegalStateException("数据保险库已存在")
        require(mode == "password" || mode == "local") { "无效的认证模式" }
        if (mode == "password" && password.length < 4) {
            throw IllegalArgumentException("密码至少需要 4 位字符")
        }

        ensureDirs()
        val vaultId = UUID.randomUUID().toString()
        val freshDek = VaultCrypto.generateDek()
        val now = utcNowIso()

        val newManifest = if (mode == "password") {
            val salt = VaultCrypto.generateSalt(16)
            val kek = VaultCrypto.deriveKek(password, salt, iterations = kdfIterations)
            val wrapped = VaultCrypto.wrapDek(freshDek, kek, vaultId = vaultId, authMode = "password")
            VaultCrypto.zeroBytes(kek)
            VaultManifest(
                formatVersion = VaultCrypto.FORMAT_VERSION,
                vaultId = vaultId,
                authMode = "password",
                createdAt = now,
                kdf = KdfParams(
                    algorithm = "pbkdf2_sha256",
                    iterations = kdfIterations,
                    keyLen = 32,
                    salt = VaultCrypto.b64Encode(salt),
                ),
                wrappedDek = wrapped,
            )
        } else {
            val localKey = VaultCrypto.generateDek()
            try {
                val wrapped = VaultCrypto.wrapDek(freshDek, localKey, vaultId = vaultId, authMode = "local")
                VaultManifest(
                    formatVersion = VaultCrypto.FORMAT_VERSION,
                    vaultId = vaultId,
                    authMode = "local",
                    createdAt = now,
                    localKey = VaultCrypto.b64Encode(localKey),
                    wrappedDek = wrapped,
                )
            } finally {
                VaultCrypto.zeroBytes(localKey)
            }
        }

        VaultCrypto.atomicWriteBytes(
            manifestFile,
            RunNoteJson.encodeToString(newManifest).toByteArray(Charsets.UTF_8),
        )
        runCatching { syncMigrationFile.delete() }
        migrationSealer.clearKey()
        manifest = newManifest
        VaultCrypto.zeroBytes(bgSyncDek)
        bgSyncDek = null
        dek = freshDek
        stateEpoch++
        config = AppConfig()
        index.clear()
        unlockedNoteIds.clear()
        lastSnapshotMeta.clear()
        assetMimeCache.clear()
        docTextCache.clear()
        visualTagsCache.clear()
        ftsEngine.closeAndClear()

        val seeds = buildSeedNotes()
        var firstId: String? = null
        for (seed in seeds) {
            val created = createNoteInternal(seed, persistIdx = false)
            if (firstId == null) firstId = created.id
        }
        config = config.copy(lastNoteId = firstId)
        persistConfig()
        persistIndex()
        status()
    }

    fun unlock(password: String = ""): VaultStatus = lock.withLock {
        val mf = readManifest() ?: throw IllegalStateException("尚未初始化保险库")
        val kek = when (mf.authMode) {
            "password" -> {
                val kdf = mf.kdf ?: throw VaultCorruptionException("缺少密钥参数")
                VaultCrypto.deriveKek(password, kdf)
            }
            "local" -> {
                val lk = mf.localKey ?: throw VaultCorruptionException("缺少本地密钥")
                VaultCrypto.b64Decode(lk)
            }
            else -> throw VaultCorruptionException("未知的认证模式: ${mf.authMode}")
        }
        val unwrapped = try {
            VaultCrypto.unwrapDek(mf.wrappedDek, kek, vaultId = mf.vaultId, authMode = mf.authMode, version = mf.formatVersion)
        } finally {
            VaultCrypto.zeroBytes(kek)
        }

        ensureDirs()
        manifest = mf
        VaultCrypto.zeroBytes(dek)
        VaultCrypto.zeroBytes(bgSyncDek)
        bgSyncDek = null
        dek = unwrapped
        stateEpoch++
        val migratedPlain: ByteArray? = pendingSyncStateMigration ?: run {
            if (syncMigrationFile.isFile) {
                runCatching { migrationSealer.unseal(syncMigrationFile.readBytes()) }.getOrNull()
            } else {
                null
            }
        }
        if (migratedPlain != null) {
            try {
                val reEncrypted = VaultCrypto.encryptEnvelope(
                    migratedPlain,
                    unwrapped,
                    VaultCrypto.KIND_SYNC_STATE,
                    "sync_state",
                    compress = true,
                )
                VaultCrypto.atomicWriteBytes(syncStateFile, reEncrypted)
                runCatching { syncMigrationFile.delete() }
                migrationSealer.clearKey()
            } finally {
                VaultCrypto.zeroBytes(migratedPlain)
                pendingSyncStateMigration?.let { if (it !== migratedPlain) VaultCrypto.zeroBytes(it) }
                pendingSyncStateMigration = null
            }
        }
        unlockedNoteIds.clear()
        lastSnapshotMeta.clear()
        assetMimeCache.clear()
        docTextCache.clear()
        visualTagsCache.clear()
        ftsEngine.closeAndClear()

        config = if (configFile.isFile) {
            try {
                val loaded = VaultCrypto.decryptJson<AppConfig>(configFile.readBytes(), unwrapped, VaultCrypto.KIND_CONFIG, "config")
                loaded.copy(
                    ocr = loaded.ocr.copy(host = "", port = 0, mode = normalizeOcrMode(loaded.ocr.mode)),
                    voice = loaded.voice.copy(host = "", port = 0, mode = normalizeVoiceMode(loaded.voice.mode)),
                )
            } catch (e: VaultCorruptionException) {
                DiagLogger.recordError("VAULT-CONFIG-CORRUPT", "配置损坏已隔离: ${configFile.absolutePath}", e)
                runCatching {
                    val corruptBak = File(dataDir, "${configFile.name}.corrupt.${System.currentTimeMillis()}")
                    configFile.copyTo(corruptBak, overwrite = true)
                }
                AppConfig().also { persistConfig() }
            }
        } else {
            AppConfig().also { persistConfig() }
        }

        index.clear()
        var needRebuild = false
        if (indexFile.isFile) {
            try {
                val loaded = VaultCrypto.decryptJson<IndexEnvelope>(indexFile.readBytes(), unwrapped, VaultCrypto.KIND_INDEX, "index")
                index.putAll(loaded.notes)
            } catch (e: VaultCorruptionException) {
                DiagLogger.recordError("VAULT-INDEX-REBUILD", "索引损坏触发重建: ${indexFile.absolutePath}", e)
                needRebuild = true
            }
        } else {
            needRebuild = true
        }
        if (needRebuild) {
            rebuildIndexFromNotes()
        }
        runCatching { purgeExpiredTrash(retentionDays = 30) }
        rebuildFtsIndexLocked(unwrapped)
        maybeAutoCreateLocalSnapshotLocked()
        status()
    }

    private fun rebuildIndexFromNotes() {
        withDek { key ->
            val loaded = loadSortedNotesForIndexRebuild(notesDir, key)
            index.clear()
            loaded.forEachIndexed { idx, note ->
                val savedOcr = normalizeSyncMeta(note.syncMeta, note).ocrText
                index[note.id] = makeNoteSummary(note, prevOcrText = savedOcr, fallbackSortOrder = idx * SORT_STEP)
            }
            persistIndex()
        }
    }

    fun reloadIndexFromDisk(): Boolean = lock.withLock {
        if (dek == null) return@withLock false
        withDek { key ->
            if (indexFile.isFile) {
                try {
                    val loaded = VaultCrypto.decryptJson<IndexEnvelope>(indexFile.readBytes(), key, VaultCrypto.KIND_INDEX, "index")
                    index.clear()
                    index.putAll(loaded.notes)
                } catch (_: VaultCorruptionException) {
                    rebuildIndexFromNotes()
                }
            } else {
                rebuildIndexFromNotes()
            }
            rebuildFtsIndexLocked(key)
            true
        }
    }

    fun lock(preserveBgSync: Boolean = false): VaultStatus = lock.withLock {
        val mf = manifest ?: readManifest()
        if (mf?.authMode == "local") {
            throw IllegalStateException("尚未设置密码")
        }
        VaultCrypto.zeroBytes(bgSyncDek)
        bgSyncDek = if (preserveBgSync) dek?.copyOf() else null
        VaultCrypto.zeroBytes(dek)
        dek = null
        VaultCrypto.zeroBytes(pendingSyncStateMigration)
        pendingSyncStateMigration = null
        stateEpoch++
        index.clear()
        unlockedNoteIds.clear()
        config = AppConfig()
        lastSnapshotMeta.clear()
        assetMimeCache.clear()
        docTextCache.clear()
        visualTagsCache.clear()
        ftsEngine.closeAndClear()
        val st = status()
        notifyVaultMutated()
        st
    }

    fun clearBgSyncKey(): Unit = lock.withLock {
        VaultCrypto.zeroBytes(bgSyncDek)
        bgSyncDek = null
    }

    fun forceClearMemory(): Unit = lock.withLock {
        VaultCrypto.zeroBytes(dek)
        dek = null
        VaultCrypto.zeroBytes(bgSyncDek)
        bgSyncDek = null
        VaultCrypto.zeroBytes(pendingSyncStateMigration)
        pendingSyncStateMigration = null
        stateEpoch++
        index.clear()
        unlockedNoteIds.clear()
        config = AppConfig()
        manifest = null
        lastSnapshotMeta.clear()
        assetMimeCache.clear()
        docTextCache.clear()
        visualTagsCache.clear()
        ftsEngine.closeAndClear()
        Unit
    }

    fun setOrChangePassword(currentPassword: String, newPassword: String): VaultStatus = lock.withLock {
        requireUnlocked()
        if (newPassword.length < 4) {
            throw IllegalArgumentException("新密码至少需要 4 位字符")
        }
        val mf = manifest ?: readManifest() ?: throw IllegalStateException("保险库不存在")

        if (mf.authMode == "password") {
            val kdf = mf.kdf ?: throw VaultCorruptionException("缺少密钥参数")
            val curKek = VaultCrypto.deriveKek(currentPassword, kdf)
            try {
                VaultCrypto.unwrapDek(mf.wrappedDek, curKek, vaultId = mf.vaultId, authMode = "password", version = mf.formatVersion)
            } finally {
                VaultCrypto.zeroBytes(curKek)
            }
        }

        ensureDirs()
        if (mf.authMode == "password") {
            val ts = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
            val bak = File(backupsDir, "vault_$ts.json.bak")
            if (manifestFile.isFile) {
                manifestFile.copyTo(bak, overwrite = true)
                pruneManifestBackups(keep = 5)
            }
        } else {
            // Upgrading local -> password: NEVER back up plaintext localKey; scrub any legacy backup with localKey
            backupsDir.listFiles { f -> f.isFile && f.name.endsWith(".json.bak") }?.forEach { bak ->
                try {
                    if (bak.readText(Charsets.UTF_8).contains("\"localKey\"")) {
                        bak.delete()
                    }
                } catch (_: Exception) {
                }
            }
            scrubLocalKeyBackupArchives(backupsDir)
        }

        val newSalt = VaultCrypto.generateSalt(16)
        val newKek = VaultCrypto.deriveKek(newPassword, newSalt, iterations = kdfIterations)
        val newWrapped = try {
            withDek { key ->
                VaultCrypto.wrapDek(key, newKek, vaultId = mf.vaultId, authMode = "password")
            }
        } finally {
            VaultCrypto.zeroBytes(newKek)
        }
        val newManifest = VaultManifest(
            formatVersion = VaultCrypto.FORMAT_VERSION,
            vaultId = mf.vaultId,
            authMode = "password",
            createdAt = mf.createdAt.ifBlank { utcNowIso() },
            updatedAt = utcNowIso(),
            kdf = KdfParams(
                algorithm = "pbkdf2_sha256",
                iterations = kdfIterations,
                keyLen = 32,
                salt = VaultCrypto.b64Encode(newSalt),
            ),
            localKey = null,
            wrappedDek = newWrapped,
        )
        VaultCrypto.atomicWriteBytes(
            manifestFile,
            RunNoteJson.encodeToString(newManifest).toByteArray(Charsets.UTF_8),
        )
        manifest = newManifest
        val st = status()
        notifyVaultMutated()
        st
    }

    fun removePassword(currentPassword: String): VaultStatus = lock.withLock {
        requireUnlocked()
        val mf = manifest ?: readManifest() ?: throw IllegalStateException("保险库不存在")
        if (mf.authMode == "local") {
            if (config.idleLockMin != 0) {
                config = config.copy(idleLockMin = 0)
                persistConfig()
            }
            return status()
        }
        if (mf.authMode != "password") {
            throw VaultCorruptionException("未知的认证模式: ${mf.authMode}")
        }

        val kdf = mf.kdf ?: throw VaultCorruptionException("缺少密钥参数")
        val curKek = VaultCrypto.deriveKek(currentPassword, kdf)
        try {
            VaultCrypto.unwrapDek(
                mf.wrappedDek,
                curKek,
                vaultId = mf.vaultId,
                authMode = "password",
                version = mf.formatVersion,
            )
        } finally {
            VaultCrypto.zeroBytes(curKek)
        }

        ensureDirs()
        val localKey = VaultCrypto.generateDek()
        val encodedLocalKey: String
        val newWrapped: WrappedDek
        try {
            newWrapped = withDek { key ->
                VaultCrypto.wrapDek(key, localKey, vaultId = mf.vaultId, authMode = "local")
            }
            encodedLocalKey = VaultCrypto.b64Encode(localKey)
        } finally {
            VaultCrypto.zeroBytes(localKey)
        }

        val newManifest = VaultManifest(
            formatVersion = VaultCrypto.FORMAT_VERSION,
            vaultId = mf.vaultId,
            authMode = "local",
            createdAt = mf.createdAt.ifBlank { utcNowIso() },
            updatedAt = utcNowIso(),
            kdf = null,
            localKey = encodedLocalKey,
            wrappedDek = newWrapped,
        )
        VaultCrypto.atomicWriteBytes(
            manifestFile,
            RunNoteJson.encodeToString(newManifest).toByteArray(Charsets.UTF_8),
        )
        manifest = newManifest
        config = config.copy(idleLockMin = 0)
        persistConfig()
        val st = status()
        notifyVaultMutated()
        st
    }

    private fun pruneManifestBackups(keep: Int) {
        val baks = backupsDir.listFiles { f -> f.isFile && f.name.startsWith("vault_") && f.name.endsWith(".json.bak") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        baks.drop(keep).forEach { it.delete() }
    }

    // ---- Config & OCR ----

    fun getConfig(): AppConfig = lock.withLock {
        requireUnlocked()
        config
    }

    fun saveConfig(update: (AppConfig) -> AppConfig): AppConfig = lock.withLock {
        requireUnlocked()
        val updated = update(config)
        config = updated.copy(
            ocr = updated.ocr.copy(host = "", port = 0, mode = normalizeOcrMode(updated.ocr.mode)),
            voice = updated.voice.copy(host = "", port = 0, mode = normalizeVoiceMode(updated.voice.mode)),
        )
        persistConfig()
        config
    }

    fun saveOcrConfig(
        @Suppress("UNUSED_PARAMETER") host: String = "",
        @Suppress("UNUSED_PARAMETER") port: Int = 0,
        autoIndex: Boolean = true,
        mode: String = "offline",
    ): OcrConfig = lock.withLock {
        requireUnlocked()
        val next = OcrConfig(
            host = "",
            port = 0,
            autoIndex = autoIndex,
            mode = normalizeOcrMode(mode),
        )
        config = config.copy(ocr = next)
        persistConfig()
        next
    }

    fun saveVoiceConfig(
        @Suppress("UNUSED_PARAMETER") host: String = "",
        @Suppress("UNUSED_PARAMETER") port: Int = 0,
        mode: String = "offline",
    ): VoiceConfig = lock.withLock {
        requireUnlocked()
        val next = VoiceConfig(
            host = "",
            port = 0,
            mode = normalizeVoiceMode(mode),
        )
        config = config.copy(voice = next)
        persistConfig()
        next
    }

    fun addNotebook(name: String, color: String = "#4B8B78"): Notebook = lock.withLock {
        requireUnlocked()
        val cleanName = name.trim().take(40)
        require(cleanName.isNotEmpty()) { "笔记本名称不能为空" }
        val cleanColor = color.trim().ifEmpty { "#4B8B78" }
        var nid: String
        do {
            nid = "nb-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        } while (config.notebooks.any { it.id == nid })
        val created = Notebook(id = nid, name = cleanName, color = cleanColor)
        config = config.copy(notebooks = config.notebooks + created)
        persistConfig()
        created
    }

    fun renameNotebook(notebookId: String, name: String, color: String): List<Notebook> = lock.withLock {
        requireUnlocked()
        val cleanId = notebookId.trim()
        val cleanName = name.trim().take(40)
        require(cleanName.isNotEmpty()) { "笔记本名称不能为空" }
        if (config.notebooks.none { it.id == cleanId }) {
            throw NoSuchElementException("找不到该笔记本")
        }
        val updated = config.notebooks.map { nb ->
            if (nb.id == cleanId) {
                nb.copy(name = cleanName, color = color.trim().ifEmpty { nb.color })
            } else {
                nb
            }
        }
        config = config.copy(notebooks = updated)
        persistConfig()
        updated
    }

    fun deleteNotebook(notebookId: String): List<Notebook> = lock.withLock {
        withDek { key ->
            val cleanId = notebookId.trim()
            if (config.notebooks.none { it.id == cleanId }) {
                throw NoSuchElementException("找不到该笔记本")
            }
            val remaining = config.notebooks.filterNot { it.id == cleanId }
            config = config.copy(notebooks = remaining)
            persistConfig()

            val affectedIds = index.values.filter { it.notebookId == cleanId }.map { it.id }
            if (affectedIds.isNotEmpty()) {
                for (nid in affectedIds) {
                    index[nid]?.let { entry ->
                        index[nid] = entry.copy(notebookId = null)
                    }
                    val file = noteFile(nid)
                    if (file.isFile) {
                        try {
                            val note = VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
                            if (note.notebookId == cleanId) {
                                val updatedNote = note.copy(notebookId = null)
                                VaultCrypto.atomicWriteBytes(
                                    file,
                                    VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, nid),
                                )
                            }
                        } catch (_: VaultCorruptionException) {
                        }
                    }
                }
                persistIndex()
            }
            remaining
        }
    }

    // ---- Notes CRUD & Search ----

    fun listNotes(
        trashed: Boolean = false,
        type: String? = null,
        notebookId: String? = null,
        tag: String? = null,
        favoriteOnly: Boolean = false,
    ): List<NoteSummary> = lock.withLock {
        requireUnlocked()
        index.values
            .filter { entry ->
                entry.trashed == trashed &&
                    (type.isNullOrBlank() || entry.type == type) &&
                    (notebookId.isNullOrBlank() || entry.notebookId == notebookId) &&
                    (tag.isNullOrBlank() || tag in entry.tags) &&
                    (!favoriteOnly || entry.favorite)
            }
            .sortedWith(
                compareBy<NoteSummary> { if (it.pinned) 0 else 1 }
                    .thenBy { it.sortOrder }
                    .thenByDescending { it.updatedAt }
            )
    }

    fun getNote(noteId: String): Note = lock.withLock {
        withDek { key ->
            val file = noteFile(noteId)
            if (!file.isFile) throw NoSuchElementException("找不到该笔记")
            val note = VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, noteId)
            note.copy(syncMeta = normalizeSyncMeta(note.syncMeta, note))
        }
    }

    private fun createNoteInternal(raw: Note, prevOcrText: String = "", persistIdx: Boolean = true): Note {
        return withDek { key ->
            val ntype = if (NoteBlockRegistry.isValidNoteType(raw.type)) raw.type else "text"
            val now = utcNowIso()
            val nid = if (raw.id.isNotBlank() && SAFE_ID_REGEX.matches(raw.id)) raw.id else UUID.randomUUID().toString()
            val sortVal = if (raw.sortOrder == 0.0 && index.isNotEmpty() && raw.createdAt.isBlank()) {
                nextTopSortOrder(raw.pinned)
            } else {
                raw.sortOrder
            }
            val cleanNote = raw.copy(
                schemaVersion = 2,
                id = nid,
                type = ntype,
                title = raw.title.trim().ifEmpty { defaultTitleForType(ntype) },
                tags = raw.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                trashed = false,
                trashedAt = null,
                createdAt = raw.createdAt.ifBlank { now },
                updatedAt = raw.updatedAt.ifBlank { now },
                sortOrder = sortVal,
                noteLock = NotePrivacyLockEngine.normalizeNoteLock(raw.noteLock),
            )
            val cleanOcr = prevOcrText.ifEmpty { cleanNote.syncMeta.ocrText }.take(4000)
            val withSync = cleanNote.copy(syncMeta = normalizeSyncMeta(cleanNote.syncMeta, cleanNote).copy(ocrText = cleanOcr))
            val blob = VaultCrypto.encryptJson(withSync, key, VaultCrypto.KIND_NOTE, nid)
            VaultCrypto.atomicWriteBytes(noteFile(nid), blob)
            val summary = makeNoteSummary(withSync, prevOcrText = cleanOcr)
            index[nid] = summary
            indexNoteIntoFtsLocked(summary, withSync, key)
            if (persistIdx) persistIndex()
            withSync
        }
    }

    fun createNote(
        type: String = "text",
        title: String = "",
        notebookId: String? = null,
        tags: List<String> = emptyList(),
        content: JsonObject? = null,
    ): Note = lock.withLock {
        val ntype = if (NoteBlockRegistry.isValidNoteType(type)) type else "text"
        val nb = notebookId ?: config.notebooks.firstOrNull()?.id
        val note = Note(
            id = UUID.randomUUID().toString(),
            type = ntype,
            title = title.trim().ifEmpty { defaultTitleForType(ntype) },
            notebookId = nb,
            tags = tags,
            sortOrder = nextTopSortOrder(pinned = false),
            content = content ?: defaultContentForType(ntype),
        )
        createNoteInternal(note, persistIdx = true)
    }

    private fun resolveQuickInboxNotebookId(): String? {
        return config.notebooks.firstOrNull { it.id == "nb-inbox" }?.id
            ?: config.notebooks.firstOrNull { it.name == "随手记" }?.id
            ?: config.notebooks.firstOrNull()?.id
    }

    fun captureQuickNote(
        rawText: String,
        extraTags: List<String> = emptyList(),
        imageBytes: ByteArray? = null,
        imageMime: String = "image/png",
        appendToDaily: Boolean = false,
        notebookId: String? = null,
        dateStr: String = QuickCaptureHelper.todayDateString(),
        timeStr: String = QuickCaptureHelper.nowTimeHmString(),
    ): Note = lock.withLock {
        requireUnlocked()
        val parsed = QuickCaptureHelper.parseQuickInput(rawText)
        val mergedTags = (
            parsed.tags + extraTags.map { it.trim().removePrefix("#").trim() }
            ).filter { it.isNotEmpty() }.distinct()
        val hasImage = imageBytes != null && imageBytes.isNotEmpty()
        if (parsed.body.isBlank() && !hasImage && mergedTags.isEmpty()) {
            throw IllegalArgumentException("内容不能为空")
        }

        val savedImageAssetId: String? = if (hasImage) {
            saveAsset(imageBytes!!, imageMime).first
        } else {
            null
        }

        val entryMarkdown = buildString {
            if (parsed.body.isNotBlank()) {
                append(parsed.body)
            } else if (!hasImage && mergedTags.isNotEmpty()) {
                append(mergedTags.joinToString(" ") { "#$it" })
            }
            if (savedImageAssetId != null) {
                if (isNotEmpty()) append("\n\n")
                append("![图片](asset://$savedImageAssetId)")
            }
        }

        val targetNb = notebookId ?: resolveQuickInboxNotebookId()
        if (!appendToDaily) {
            val standaloneTitle = when {
                parsed.body.isNotBlank() -> parsed.suggestedTitle
                savedImageAssetId != null -> "速记图片 ${timeStr.trim()}".trim()
                else -> parsed.suggestedTitle
            }
            return@withLock createNote(
                type = "text",
                title = standaloneTitle,
                notebookId = targetNb,
                tags = mergedTags,
                content = buildJsonObject {
                    put("html", markdownToHtml(entryMarkdown))
                    put("markdown", entryMarkdown)
                    put("embeds", buildJsonArray {})
                },
            )
        }

        val dailyTitle = QuickCaptureHelper.dailySummaryTitle(dateStr)
        val stampedBlock = "**${timeStr.trim()}**\n$entryMarkdown"
        val existingSummary = listNotes(trashed = false, type = "text")
            .firstOrNull { it.title.trim() == dailyTitle && !it.noteLocked }

        if (existingSummary == null) {
            return@withLock createNote(
                type = "text",
                title = dailyTitle,
                notebookId = targetNb,
                tags = mergedTags,
                content = buildJsonObject {
                    put("html", markdownToHtml(stampedBlock))
                    put("markdown", stampedBlock)
                    put("embeds", buildJsonArray {})
                },
            )
        }

        val existingNote = getNote(existingSummary.id)
        val existingMd = stripLegacyDiagramFooterMarkdown(
            existingNote.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        ).trimEnd()
        val nextMd = if (existingMd.isEmpty()) stampedBlock else "$existingMd\n\n$stampedBlock"
        val nextContent = buildJsonObject {
            for ((k, v) in existingNote.content) {
                put(k, v)
            }
            put("markdown", nextMd)
            put("html", markdownToHtml(nextMd))
            if ("embeds" !in existingNote.content) {
                put("embeds", buildJsonArray {})
            }
        }
        val combinedTags = (existingNote.tags + mergedTags).distinct()
        saveNote(existingNote.copy(tags = combinedTags, content = nextContent))
        getNote(existingNote.id)
    }

    fun captureQuickVoice(
        audioBytes: ByteArray,
        durationMs: Long,
        mime: String = "audio/mp4",
        rawNoteText: String = "",
        appendToDaily: Boolean = false,
        notebookId: String? = null,
        dateStr: String = QuickCaptureHelper.todayDateString(),
        timeStr: String = QuickCaptureHelper.nowTimeHmString(),
    ): Note = lock.withLock {
        requireUnlocked()
        require(audioBytes.isNotEmpty()) { "录音为空" }
        val (aid, resolvedMime) = saveAsset(audioBytes, mime)
        val parsed = QuickCaptureHelper.parseQuickInput(rawNoteText)
        val safeDur = durationMs.coerceAtLeast(500L)
        val nowIso = utcNowIso()
        val targetNb = notebookId ?: resolveQuickInboxNotebookId()

        if (!appendToDaily) {
            val voiceTitle = if (parsed.body.isNotBlank()) {
                parsed.suggestedTitle
            } else {
                "录音 ${dateStr.trim()} ${timeStr.trim()}".trim()
            }
            val clipData = VoiceClipData(
                id = "voice",
                title = voiceTitle,
                segments = listOf(
                    VoiceSegment(
                        assetId = aid,
                        mime = resolvedMime,
                        durationMs = safeDur,
                        createdAt = nowIso,
                    )
                ),
                durationMs = safeDur,
                summaryNote = parsed.body,
            )
            return@withLock createNote(
                type = "voice",
                title = voiceTitle,
                notebookId = targetNb,
                tags = parsed.tags,
                content = encodeVoiceNoteContent(clipData, includeClipMeta = false),
            )
        }

        val dailyTitle = QuickCaptureHelper.dailySummaryTitle(dateStr)
        val clipId = "vc-${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val clipTitle = if (parsed.body.isNotBlank()) parsed.suggestedTitle else "录音 ${timeStr.trim()}".trim()
        val newClip = VoiceClipData(
            id = clipId,
            title = clipTitle,
            segments = listOf(
                VoiceSegment(
                    assetId = aid,
                    mime = resolvedMime,
                    durationMs = safeDur,
                    createdAt = nowIso,
                )
            ),
            durationMs = safeDur,
            summaryNote = parsed.body,
        )
        val entryBody = if (parsed.body.isNotBlank()) {
            "${parsed.body}\n![语音](voice://$clipId)"
        } else {
            "![语音](voice://$clipId)"
        }
        val stampedBlock = "**${timeStr.trim()}**\n$entryBody"
        val existingSummary = listNotes(trashed = false, type = "text")
            .firstOrNull { it.title.trim() == dailyTitle && !it.noteLocked }

        if (existingSummary == null) {
            return@withLock createNote(
                type = "text",
                title = dailyTitle,
                notebookId = targetNb,
                tags = parsed.tags,
                content = buildJsonObject {
                    put("html", markdownToHtml(stampedBlock))
                    put("markdown", stampedBlock)
                    put("embeds", buildJsonArray {})
                    put("voiceClips", buildJsonArray {
                        add(encodeVoiceNoteContent(newClip, includeClipMeta = true))
                    })
                },
            )
        }

        val existingNote = getNote(existingSummary.id)
        val existingMd = stripLegacyDiagramFooterMarkdown(
            existingNote.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        ).trimEnd()
        val nextMd = if (existingMd.isEmpty()) stampedBlock else "$existingMd\n\n$stampedBlock"
        val existingClips = parseTextVoiceClips(existingNote.content)
        val allClips = existingClips + newClip
        val nextContent = buildJsonObject {
            for ((k, v) in existingNote.content) {
                put(k, v)
            }
            put("markdown", nextMd)
            put("html", markdownToHtml(nextMd))
            if ("embeds" !in existingNote.content) {
                put("embeds", buildJsonArray {})
            }
            put("voiceClips", buildJsonArray {
                allClips.forEach { vc ->
                    add(encodeVoiceNoteContent(vc, includeClipMeta = true))
                }
            })
        }
        val combinedTags = (existingNote.tags + parsed.tags).distinct()
        saveNote(existingNote.copy(tags = combinedTags, content = nextContent))
        getNote(existingNote.id)
    }

    fun saveNote(note: Note, skipAutoHistory: Boolean = false): NoteSummary = lock.withLock {
        withDek { key ->
            require(note.id.isNotBlank() && SAFE_ID_REGEX.matches(note.id)) { "无效的笔记 ID" }
            val ntype = if (NoteBlockRegistry.isValidNoteType(note.type)) note.type else "text"
            val path = noteFile(note.id)
            val existingDisk: Note? = if (path.isFile) {
                try {
                    VaultCrypto.decryptJson<Note>(path.readBytes(), key, VaultCrypto.KIND_NOTE, note.id)
                } catch (_: VaultCorruptionException) {
                    null
                }
            } else null
            val existingMeta = index[note.id]
            val now = utcNowIso()

            val sortVal = if (existingMeta != null && note.pinned != existingMeta.pinned) {
                nextTopSortOrder(note.pinned)
            } else {
                note.sortOrder
            }

            val resolvedTrashedAt = if (note.trashed) {
                note.trashedAt?.takeIf { it.isNotBlank() }
                    ?: existingDisk?.trashedAt?.takeIf { it.isNotBlank() }
                    ?: existingMeta?.trashedAt?.takeIf { it.isNotBlank() }
                    ?: now
            } else {
                null
            }

            val cleanBase = note.copy(
                schemaVersion = 2,
                type = ntype,
                title = note.title.trim().ifEmpty { "未命名笔记" },
                tags = note.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                trashedAt = resolvedTrashedAt,
                createdAt = note.createdAt.ifBlank { existingMeta?.createdAt ?: now },
                updatedAt = now,
                sortOrder = sortVal,
                conflictOf = note.conflictOf ?: existingDisk?.conflictOf,
                noteLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock),
            )

            val prevSync = normalizeSyncMeta(existingDisk?.syncMeta ?: note.syncMeta, existingDisk ?: cleanBase)
            val prevOcr = (existingMeta?.ocrText?.ifEmpty { null } ?: existingDisk?.syncMeta?.ocrText.orEmpty()).take(4000)
            val newHash = computeNoteContentHash(cleanBase)
            val nextSync = if (existingDisk != null && newHash != prevSync.contentHash) {
                prevSync.copy(rev = prevSync.rev + 1, contentHash = newHash, ocrText = prevOcr)
            } else {
                prevSync.copy(contentHash = newHash, ocrText = prevOcr)
            }
            val finalNote = cleanBase.copy(syncMeta = nextSync)

            VaultCrypto.atomicWriteBytes(path, VaultCrypto.encryptJson(finalNote, key, VaultCrypto.KIND_NOTE, finalNote.id))
            val summary = makeNoteSummary(finalNote, prevOcrText = prevOcr)
            index[finalNote.id] = summary
            indexNoteIntoFtsLocked(summary, finalNote, key)
            persistIndex()

            if (!skipAutoHistory && !finalNote.trashed) {
                maybeAutoSnapshot(finalNote)
            }
            summary
        }
    }

    fun deleteNote(noteId: String, permanent: Boolean = false): Unit = lock.withLock {
        requireUnlocked()
        val path = noteFile(noteId)
        if (permanent) {
            val evictedAssets = withDek { key ->
                collectNoteAndHistoryAssetRefs(listOf(noteId), notesDir, historyDir, key)
            }
            path.delete()
            noteHistoryDir(noteId).deleteRecursively()
            lastSnapshotMeta.remove(noteId)
            unlockedNoteIds.remove(noteId)
            index.remove(noteId)
            ftsEngine.removeNote(noteId)
            persistIndex()
            pruneOrphanAssetsInternal(uncommittedGraceMs = 300_000L, forceCandidateIds = evictedAssets)
        } else {
            val cur = getNote(noteId)
            saveNote(cur.copy(trashed = true, trashedAt = utcNowIso(), pinned = false), skipAutoHistory = true)
        }
        Unit
    }

    fun restoreNote(noteId: String): NoteSummary = lock.withLock {
        val cur = getNote(noteId)
        saveNote(cur.copy(trashed = false, trashedAt = null), skipAutoHistory = true)
    }

    fun purgeExpiredTrash(
        retentionDays: Int = 30,
        nowEpochSec: Long = Instant.now().epochSecond,
    ): Int = lock.withLock {
        withDek { key ->
            val (purged, mutated, evictedAssets) = purgeExpiredTrashEntries(
                notesDir = notesDir,
                historyDir = historyDir,
                index = index,
                lastSnapshotMeta = lastSnapshotMeta,
                key = key,
                retentionDays = retentionDays,
                nowSec = nowEpochSec,
            )
            if (mutated) {
                persistIndex()
            }
            if (purged > 0) {
                pruneOrphanAssetsInternal(
                    uncommittedGraceMs = 300_000L,
                    nowMs = nowEpochSec * 1000L,
                    forceCandidateIds = evictedAssets,
                )
            }
            purged
        }
    }

    fun emptyTrash(): Int = lock.withLock {
        requireUnlocked()
        val trashedIds = index.values.filter { it.trashed }.map { it.id }
        if (trashedIds.isEmpty()) return 0
        val evictedAssets = withDek { key ->
            collectNoteAndHistoryAssetRefs(trashedIds, notesDir, historyDir, key)
        }
        for (nid in trashedIds) {
            noteFile(nid).delete()
            noteHistoryDir(nid).deleteRecursively()
            lastSnapshotMeta.remove(nid)
            unlockedNoteIds.remove(nid)
            index.remove(nid)
            ftsEngine.removeNote(nid)
        }
        persistIndex()
        pruneOrphanAssetsInternal(uncommittedGraceMs = 300_000L, forceCandidateIds = evictedAssets)
        trashedIds.size
    }

    fun duplicateNote(noteId: String): Note = lock.withLock {
        requireUnlocked()
        if (isNoteLockedEffectiveLocked(noteId)) {
            throw VaultLockedException("笔记已加锁")
        }
        val src = getNote(noteId)
        createNote(
            type = src.type,
            title = "${src.title} (副本)",
            notebookId = src.notebookId,
            tags = src.tags,
            content = src.content,
        )
    }

    // ---- Per-Note Secondary Privacy Lock ----

    @JvmOverloads
    fun setNoteLock(
        noteId: String,
        passcode: String,
        biometricAllowed: Boolean = true,
        currentPasscode: String = "",
    ): NoteSummary = lock.withLock {
        requireUnlocked()
        val cleanId = noteId.trim()
        val existing = getNote(cleanId)
        val existingLock = NotePrivacyLockEngine.normalizeNoteLock(existing.noteLock)
        if (existingLock != null) {
            val mustVerify = isNoteLockedEffectiveLocked(cleanId) || currentPasscode.isNotEmpty()
            if (mustVerify && !NotePrivacyLockEngine.verifyNotePasscode(cleanId, currentPasscode, existingLock)) {
                throw VaultAuthException("口令错误")
            }
        }
        val newLock = NotePrivacyLockEngine.createNoteLockInfo(
            noteId = cleanId,
            passcode = passcode,
            biometricAllowed = biometricAllowed,
            nowIso = utcNowIso(),
        )
        unlockedNoteIds.add(cleanId)
        saveNote(existing.copy(noteLock = newLock), skipAutoHistory = true)
    }

    fun unlockNoteWithPasscode(noteId: String, passcode: String): Note = lock.withLock {
        withDek { key ->
            val cleanId = noteId.trim()
            val note = getNote(cleanId)
            val normLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock)
                ?: return@withDek note
            if (!NotePrivacyLockEngine.verifyNotePasscode(cleanId, passcode, normLock)) {
                throw VaultAuthException("口令错误")
            }
            unlockedNoteIds.add(cleanId)
            val summary = index[cleanId] ?: makeNoteSummary(note)
            index[cleanId] = summary
            indexNoteIntoFtsLocked(summary, note, key)
            notifyVaultMutated()
            note
        }
    }

    fun unlockNoteWithBiometrics(noteId: String): Note = lock.withLock {
        withDek { key ->
            val cleanId = noteId.trim()
            val note = getNote(cleanId)
            val normLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock)
                ?: return@withDek note
            if (!normLock.biometricAllowed) {
                throw VaultAuthException("未允许生物识别")
            }
            unlockedNoteIds.add(cleanId)
            val summary = index[cleanId] ?: makeNoteSummary(note)
            index[cleanId] = summary
            indexNoteIntoFtsLocked(summary, note, key)
            notifyVaultMutated()
            note
        }
    }

    fun relockNote(noteId: String): NoteSummary = lock.withLock {
        withDek { key ->
            val cleanId = noteId.trim()
            val note = getNote(cleanId)
            unlockedNoteIds.remove(cleanId)
            val summary = index[cleanId] ?: makeNoteSummary(note)
            index[cleanId] = summary
            indexNoteIntoFtsLocked(summary, note, key)
            notifyVaultMutated()
            summary
        }
    }

    @JvmOverloads
    fun removeNoteLock(
        noteId: String,
        passcode: String = "",
        biometricVerified: Boolean = false,
    ): NoteSummary = lock.withLock {
        requireUnlocked()
        val cleanId = noteId.trim()
        val existing = getNote(cleanId)
        val existingLock = NotePrivacyLockEngine.normalizeNoteLock(existing.noteLock)
        if (existingLock == null) {
            unlockedNoteIds.remove(cleanId)
            return@withLock index[cleanId] ?: makeNoteSummary(existing)
        }
        when {
            passcode.isNotEmpty() -> {
                if (!NotePrivacyLockEngine.verifyNotePasscode(cleanId, passcode, existingLock)) {
                    throw VaultAuthException("口令错误")
                }
            }
            biometricVerified -> {
                if (!existingLock.biometricAllowed) {
                    throw VaultAuthException("未允许生物识别")
                }
            }
            cleanId in unlockedNoteIds -> Unit
            else -> throw VaultAuthException("口令错误")
        }
        unlockedNoteIds.remove(cleanId)
        saveNote(existing.copy(noteLock = null), skipAutoHistory = true)
    }

    fun moveNoteOrder(noteId: String, direction: Int): List<NoteSummary> = lock.withLock {
        withDek { key ->
            val target = index[noteId] ?: throw NoSuchElementException("找不到该笔记")
            if (target.trashed || direction == 0) return@withDek listNotes(trashed = false)

            val group = listNotes(trashed = false).filter { it.pinned == target.pinned }
            val idx = group.indexOfFirst { it.id == noteId }
            if (idx < 0) return@withDek listNotes(trashed = false)
            val targetIdx = if (direction < 0) idx - 1 else idx + 1
            if (targetIdx !in group.indices) return@withDek listNotes(trashed = false)

            val reordered = group.toMutableList()
            val moving = reordered[idx]
            reordered[idx] = reordered[targetIdx]
            reordered[targetIdx] = moving

            val distinctOrders = group.map { it.sortOrder }.filter { it.isFinite() }.distinct()
            val updates = LinkedHashMap<String, Double>()
            if (distinctOrders.size == group.size) {
                val a = group[idx]
                val b = group[targetIdx]
                updates[a.id] = b.sortOrder
                updates[b.id] = a.sortOrder
            } else {
                val baseOrder = group.mapNotNull { it.sortOrder.takeIf { o -> o.isFinite() } }.minOrNull() ?: 0.0
                reordered.forEachIndexed { pos, item ->
                    val desired = baseOrder + pos * SORT_STEP
                    if (!item.sortOrder.isFinite() || item.sortOrder != desired) {
                        updates[item.id] = desired
                    }
                }
            }

            if (updates.isNotEmpty()) {
                for ((nid, newOrder) in updates) {
                    index[nid]?.let { entry ->
                        index[nid] = entry.copy(sortOrder = newOrder)
                    }
                    val file = noteFile(nid)
                    if (file.isFile) {
                        try {
                            val cur = VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
                            if (cur.sortOrder != newOrder) {
                                val updatedNote = cur.copy(sortOrder = newOrder)
                                VaultCrypto.atomicWriteBytes(
                                    file,
                                    VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, nid),
                                )
                            }
                        } catch (_: VaultCorruptionException) {
                        }
                    }
                }
                persistIndex()
            }
            listNotes(trashed = false)
        }
    }

    @JvmOverloads
    fun searchNotes(query: String, scope: String = FtsSearchEngine.SCOPE_ALL): List<SearchResult> = lock.withLock {
        requireUnlocked()
        ftsEngine.search(query = query, scope = scope) { listNotes(trashed = false) }
    }

    // ---- OCR Indexing ----

    fun getNoteOcrText(noteId: String): String = lock.withLock {
        requireUnlocked()
        if (isNoteLockedEffectiveLocked(noteId)) return@withLock ""
        val fromIndex = index[noteId]?.ocrText.orEmpty()
        if (fromIndex.isNotEmpty()) return@withLock fromIndex
        runCatching { getNote(noteId).syncMeta.ocrText }.getOrDefault("")
    }

    fun updateNoteOcrText(noteId: String, ocrText: String, append: Boolean = true): NoteSummary = lock.withLock {
        withDek { key ->
            val entry = index[noteId] ?: throw NoSuchElementException("找不到该笔记")
            val file = noteFile(noteId)
            val diskNote = if (file.isFile) {
                runCatching {
                    VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, noteId)
                }.getOrNull()
            } else {
                null
            }
            val prevOcr = entry.ocrText.ifEmpty { diskNote?.syncMeta?.ocrText.orEmpty() }
            val cleaned = ocrText.replace(Regex("\\s+"), " ").trim()
            val merged = if (append && prevOcr.isNotBlank()) {
                if (cleaned.isNotEmpty() && cleaned !in prevOcr) "$prevOcr $cleaned".trim() else prevOcr
            } else {
                cleaned
            }.take(4000)
            if (merged != prevOcr) {
                if (diskNote != null) {
                    val sm = normalizeSyncMeta(diskNote.syncMeta, diskNote)
                    if (sm.ocrText != merged) {
                        val updatedNote = diskNote.copy(syncMeta = sm.copy(ocrText = merged))
                        VaultCrypto.atomicWriteBytes(
                            file,
                            VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, noteId),
                        )
                    }
                }
                val updated = entry.copy(ocrText = if (entry.noteLocked) "" else merged)
                index[noteId] = updated
                ftsEngine.updateSummaryAndOcr(updated, rawOcrOverride = merged)
                persistIndex()
                return@withDek updated
            }
            entry
        }
    }

    fun recordNoteOcrAsset(noteId: String, assetId: String): Unit = lock.withLock {
        withDek { key ->
            val aid = assetId.trim().lowercase()
            if (!ASSET_ID_REGEX.matches(aid) || noteId !in index) return@withDek
            val note = getNote(noteId)
            val sm = normalizeSyncMeta(note.syncMeta, note)
            if (aid !in sm.ocrAssetIds) {
                val updated = note.copy(syncMeta = sm.copy(ocrAssetIds = sm.ocrAssetIds + aid))
                VaultCrypto.atomicWriteBytes(noteFile(noteId), VaultCrypto.encryptJson(updated, key, VaultCrypto.KIND_NOTE, noteId))
            }
        }
        Unit
    }

    // ---- Version History ----

    private fun writeHistorySnapshot(note: Note, label: String = "", auto: Boolean = true): NoteVersionSummary {
        return withDek { key ->
            val hdir = noteHistoryDir(note.id)
            hdir.mkdirs()
            val tsMs = System.currentTimeMillis()
            val randHex = ByteArray(4).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
            val vid = "${tsMs}_$randHex"
            val (_, rawExcerpt) = extractSearchAndExcerpt(note)
            val excerpt = if (NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null) "已加锁" else rawExcerpt
            val fp = computeNoteContentHash(note)
            val rec = NoteVersion(
                versionId = vid,
                noteId = note.id,
                createdAt = utcNowIso(),
                label = label.trim().take(60),
                auto = auto,
                title = note.title,
                excerpt = excerpt,
                fingerprint = fp,
                note = note,
            )
            val blob = VaultCrypto.encryptJson(rec, key, VaultCrypto.KIND_HISTORY, "hist:${note.id}:$vid")
            VaultCrypto.atomicWriteBytes(versionFile(note.id, vid), blob)
            lastSnapshotMeta[note.id] = System.currentTimeMillis() to fp
            pruneNoteHistory(note.id)
            NoteVersionSummary(
                versionId = rec.versionId,
                createdAt = rec.createdAt,
                label = rec.label,
                auto = rec.auto,
                title = rec.title,
                excerpt = rec.excerpt,
            )
        }
    }

    private fun pruneNoteHistory(noteId: String) {
        val files = noteHistoryDir(noteId).listFiles { f -> f.isFile && f.extension == "rnh" }
            ?.sortedByDescending { it.name }
            ?: return
        files.drop(historyMaxPerNote).forEach { it.delete() }
    }

    private fun maybeAutoSnapshot(note: Note) {
        val fp = computeNoteContentHash(note)
        val nowMs = System.currentTimeMillis()
        val last = lastSnapshotMeta[note.id]
        if (last == null) {
            val latestFile = noteHistoryDir(note.id).listFiles { f -> f.isFile && f.extension == "rnh" }
                ?.maxByOrNull { it.name }
            if (latestFile != null) {
                try {
                    val rec = withDek { key ->
                        VaultCrypto.decryptJson<NoteVersion>(
                            latestFile.readBytes(),
                            key,
                            VaultCrypto.KIND_HISTORY,
                            "hist:${note.id}:${latestFile.nameWithoutExtension}",
                        )
                    }
                    if (rec.fingerprint == fp) {
                        lastSnapshotMeta[note.id] = nowMs to fp
                        return
                    }
                } catch (_: VaultCorruptionException) {
                }
            }
            writeHistorySnapshot(note, label = "", auto = true)
            return
        }
        val (lastTs, lastFp) = last
        if (fp != lastFp && (nowMs - lastTs) >= historyMinIntervalMs) {
            writeHistorySnapshot(note, label = "", auto = true)
        }
    }

    fun listNoteHistory(noteId: String): List<NoteVersionSummary> = lock.withLock {
        withDek { key ->
            listNoteHistorySummaries(noteId, noteHistoryDir(noteId), key)
        }
    }

    fun getNoteVersion(noteId: String, versionId: String): NoteVersion = lock.withLock {
        withDek { key ->
            val file = versionFile(noteId, versionId)
            if (!file.isFile) throw NoSuchElementException("找不到该历史版本")
            VaultCrypto.decryptJson(file.readBytes(), key, VaultCrypto.KIND_HISTORY, "hist:$noteId:$versionId")
        }
    }

    fun createNoteSnapshot(noteId: String, label: String = "手动版本"): NoteVersionSummary = lock.withLock {
        writeHistorySnapshot(getNote(noteId), label = label.ifBlank { "手动版本" }, auto = false)
    }

    fun restoreNoteVersion(noteId: String, versionId: String): Note = lock.withLock {
        val current = getNote(noteId)
        val ver = getNoteVersion(noteId, versionId)
        writeHistorySnapshot(current, label = "恢复前", auto = true)
        val restored = current.copy(
            title = ver.note.title.ifBlank { current.title },
            tags = ver.note.tags,
            content = ver.note.content,
        )
        saveNote(restored, skipAutoHistory = true)
        getNote(noteId)
    }

    // ---- Sync State & Deterministic 3-Way Merge ----

    fun saveSyncState(blob: ByteArray): Unit = lock.withLock {
        withDek { key ->
            val enc = VaultCrypto.encryptEnvelope(blob, key, VaultCrypto.KIND_SYNC_STATE, "sync_state", compress = true)
            VaultCrypto.atomicWriteBytes(syncStateFile, enc)
        }
        Unit
    }

    fun bgSaveSyncState(blob: ByteArray): Unit = lock.withLock {
        withBgSyncDek { key ->
            val enc = VaultCrypto.encryptEnvelope(blob, key, VaultCrypto.KIND_SYNC_STATE, "sync_state", compress = true)
            VaultCrypto.atomicWriteBytes(syncStateFile, enc)
        }
        Unit
    }

    fun loadSyncState(): ByteArray? = lock.withLock {
        withDek { key ->
            loadSyncStateWithKeyLocked(key)
        }
    }

    fun bgLoadSyncState(): ByteArray? = lock.withLock {
        withBgSyncDek { key ->
            loadSyncStateWithKeyLocked(key)
        }
    }

    private fun loadSyncStateWithKeyLocked(key: ByteArray): ByteArray? {
        if (!syncStateFile.isFile) return null
        return try {
            VaultCrypto.decryptEnvelope(syncStateFile.readBytes(), key, VaultCrypto.KIND_SYNC_STATE, "sync_state")
        } catch (e: VaultCryptoException) {
            DiagLogger.recordError("VAULT-SYNCSTATE-QUARANTINE", "同步状态文件损坏已隔离: ${syncStateFile.absolutePath}", e)
            val quarantine = File(dataDir, "sync_state.enc.corrupt.${System.currentTimeMillis()}")
            val moved = runCatching {
                if (syncStateFile.renameTo(quarantine)) {
                    true
                } else {
                    VaultCrypto.atomicMove(syncStateFile, quarantine)
                    true
                }
            }.getOrDefault(false)
            if (!moved) {
                runCatching { syncStateFile.delete() }
            }
            null
        }
    }

    /** Read-only pullable note catalog (strictly excludes trashed and privacy-locked notes; works while UI-locked). */
    fun bgListPullableCatalog(): List<NoteSummary> = lock.withLock {
        withBgSyncDek { key ->
            val entries: Collection<NoteSummary> = if (dek != null && index.isNotEmpty()) {
                index.values
            } else if (indexFile.isFile) {
                runCatching {
                    VaultCrypto.decryptJson<IndexEnvelope>(indexFile.readBytes(), key, VaultCrypto.KIND_INDEX, "index").notes.values
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            entries
                .filter { !it.trashed && !it.noteLocked && SAFE_ID_REGEX.matches(it.id) }
                .sortedByDescending { it.updatedAt }
        }
    }

    /** Read-only single note decrypt for remote peer-pull; hard-rejects trashed or privacy-locked notes. */
    fun bgGetPullableNote(noteId: String): Pair<Note, String> = lock.withLock {
        withBgSyncDek { key ->
            val cleanId = noteId.trim()
            if (cleanId.isEmpty() || !SAFE_ID_REGEX.matches(cleanId)) {
                throw IllegalArgumentException("找不到该笔记")
            }
            val file = File(notesDir, "$cleanId.rn")
            if (!file.isFile) throw IllegalArgumentException("找不到该笔记")
            val note = VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, cleanId)
            if (note.trashed || NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null) {
                throw SecurityException("该笔记受隐私锁保护或不可获取")
            }
            val ocrText = (if (dek != null) index[cleanId]?.ocrText else null)
                ?.ifBlank { null }
                ?: note.syncMeta.ocrText
            note to ocrText.take(4000)
        }
    }

    fun bgGetAssetBytes(assetId: String): Pair<ByteArray, String> = lock.withLock {
        withBgSyncDek { key ->
            val aid = assetId.trim().lowercase()
            decodeEncryptedAssetFile(assetsDir, aid, key)
        }
    }

    fun recordNoteSynced(
        noteId: String,
        peerId: String,
        peerLabel: String = "",
        peerPlatform: String = "",
        syncedHash: String? = null,
        peerLastHash: String? = null,
        syncedRev: Int? = null,
        localDeviceId: String = "",
        autoPush: Boolean? = null,
        syncedAssetIds: List<String>? = null,
    ): NoteSummary = lock.withLock {
        withDek { key ->
            val note = getNote(noteId)
            val sm = normalizeSyncMeta(note.syncMeta, note)
            val localHash = computeNoteContentHash(note)
            val curHash = syncedHash?.ifBlank { null } ?: localHash
            val curRev = (syncedRev ?: sm.rev).coerceAtLeast(1)
            val matchedPeerKey = sm.peers.keys.firstOrNull { it.equals(peerId, ignoreCase = true) } ?: peerId
            val prevPeer = sm.peers[matchedPeerKey]
            val effPeerHash = peerLastHash?.ifBlank { null }
                ?: prevPeer?.peerLastHash?.ifBlank { null }
                ?: curHash
            val mergedSyncedAssets = if (syncedAssetIds != null) {
                (prevPeer?.syncedAssetIds.orEmpty() + syncedAssetIds)
                    .map { it.trim().lowercase() }
                    .filter { ASSET_ID_REGEX.matches(it) }
                    .distinct()
                    .takeLast(2000)
            } else {
                prevPeer?.syncedAssetIds.orEmpty()
            }

            val updatedPeers = LinkedHashMap(sm.peers)
            if (matchedPeerKey != peerId) {
                updatedPeers.remove(matchedPeerKey)
            }
            updatedPeers[peerId] = SyncPeerInfo(
                label = peerLabel.ifBlank { prevPeer?.label ?: "已配对设备" }.trim(),
                platform = peerPlatform.ifBlank { prevPeer?.platform.orEmpty() }.trim(),
                lastSyncedRev = curRev,
                lastSyncedHash = curHash,
                peerLastHash = effPeerHash,
                lastSyncedAt = utcNowIso(),
                autoPush = autoPush ?: (prevPeer?.autoPush ?: false),
                syncedAssetIds = mergedSyncedAssets,
            )
            val prevOcr = (index[noteId]?.ocrText?.ifEmpty { null } ?: sm.ocrText).take(4000)
            val nextSync = sm.copy(
                contentHash = localHash,
                baseHash = curHash,
                lastModifiedBy = localDeviceId.ifBlank { sm.lastModifiedBy },
                peers = updatedPeers,
                ocrText = prevOcr,
            )
            val updatedNote = note.copy(syncMeta = nextSync)
            VaultCrypto.atomicWriteBytes(noteFile(noteId), VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, noteId))
            val summary = makeNoteSummary(updatedNote, prevOcrText = prevOcr)
            index[noteId] = summary
            ftsEngine.updateSummaryAndOcr(summary, rawOcrOverride = prevOcr)
            persistIndex()
            summary
        }
    }

    fun getPeerSyncedAssetIds(noteId: String, peerId: String): Set<String> = lock.withLock {
        requireUnlocked()
        val cleanPeerId = peerId.trim()
        if (cleanPeerId.isEmpty()) return@withLock emptySet()
        val note = runCatching { getNote(noteId) }.getOrNull() ?: return@withLock emptySet()
        note.syncMeta.peers.entries
            .firstOrNull { it.key.equals(cleanPeerId, ignoreCase = true) }
            ?.value?.syncedAssetIds
            ?.toSet()
            .orEmpty()
    }

    fun setNoteAutoPush(noteId: String, peerId: String, enabled: Boolean): NoteSummary = lock.withLock {
        withDek { key ->
            val cleanPeerId = peerId.trim()
            require(cleanPeerId.isNotEmpty()) { "无效的同步设备 ID" }
            val note = getNote(noteId)
            val sm = normalizeSyncMeta(note.syncMeta, note)
            val prevPeer = sm.peers[cleanPeerId]
            val updatedPeers = LinkedHashMap(sm.peers)
            updatedPeers[cleanPeerId] = prevPeer?.copy(autoPush = enabled)
                ?: SyncPeerInfo(label = "已配对设备", autoPush = enabled)
            val prevOcr = (index[noteId]?.ocrText?.ifEmpty { null } ?: sm.ocrText).take(4000)
            val updatedNote = note.copy(syncMeta = sm.copy(peers = updatedPeers, ocrText = prevOcr))
            VaultCrypto.atomicWriteBytes(
                noteFile(noteId),
                VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, noteId),
            )
            val summary = makeNoteSummary(updatedNote, prevOcrText = prevOcr)
            index[noteId] = summary
            persistIndex()
            summary
        }
    }

    fun updatePeerDeviceLabel(peerId: String, newLabel: String, newPlatform: String = ""): Int = lock.withLock {
        withDek { key ->
            val count = updatePeerLabelInVaultNotes(notesDir, index, key, peerId, newLabel, newPlatform)
            if (count > 0) persistIndex()
            count
        }
    }

    fun clearPeerAutoPush(peerId: String): Int = lock.withLock {
        withDek { key ->
            val count = clearPeerAutoPushInVaultNotes(notesDir, index, key, peerId)
            if (count > 0) persistIndex()
            count
        }
    }

    fun maxPeerLastSyncedEpochSec(peerId: String): Long = lock.withLock {
        withDek { key ->
            maxPeerSyncEpochInVaultNotes(notesDir, index, key, peerId)
        }
    }

    fun applyIncomingSyncNote(
        incomingNote: Note,
        senderId: String = "",
        senderLabel: String = "已配对设备",
        senderPlatform: String = "",
        incomingRev: Int = 1,
        incomingContentHash: String = "",
        incomingBaseHash: String = "",
        incomingOcrText: String = "",
        incomingOcrAssetIds: List<String> = emptyList(),
        incomingSyncedAssetIds: List<String> = emptyList(),
        recordPeer: Boolean = true,
    ): IncomingMergeResult = lock.withLock {
        withDek { key ->
            val cleanIncId = incomingNote.id.trim()
            val prevLock = if (cleanIncId.isNotEmpty() && SAFE_ID_REGEX.matches(cleanIncId) && File(notesDir, "$cleanIncId.rn").isFile) {
                runCatching { getNote(cleanIncId).noteLock }.getOrNull()?.let(NotePrivacyLockEngine::normalizeNoteLock)
            } else {
                null
            }
            val res = mergeIncomingSyncNoteInternal(
                notesDir = notesDir,
                index = index,
                key = key,
                incomingNote = incomingNote,
                senderId = senderId,
                senderLabel = senderLabel,
                senderPlatform = senderPlatform,
                incomingRev = incomingRev,
                incomingContentHash = incomingContentHash,
                incomingBaseHash = incomingBaseHash,
                incomingOcrText = incomingOcrText,
                incomingOcrAssetIds = incomingOcrAssetIds,
                incomingSyncedAssetIds = incomingSyncedAssetIds,
                recordPeer = recordPeer,
                createNoteInternalFn = { raw, ocr, persist -> createNoteInternal(raw, ocr, persist) },
                getNoteFn = { nid -> getNote(nid) },
                writeHistorySnapshotFn = { note, label -> writeHistorySnapshot(note, label = label, auto = true) },
                updateNoteOcrTextFn = { nid, ocr -> updateNoteOcrText(nid, ocr, append = true) },
                recordNoteSyncedFn = { nid, pid, plabel, pplat, shash, phash, srev, sassets ->
                    recordNoteSynced(
                        noteId = nid,
                        peerId = pid,
                        peerLabel = plabel,
                        peerPlatform = pplat,
                        syncedHash = shash,
                        peerLastHash = phash,
                        syncedRev = srev,
                        syncedAssetIds = sassets,
                    )
                },
                persistIndexFn = { persistIndex() },
            )
            val nextLock = NotePrivacyLockEngine.normalizeNoteLock(res.note.noteLock)
            if (nextLock == null) {
                unlockedNoteIds.remove(res.note.id)
            } else if (prevLock == null || prevLock.verifier != nextLock.verifier || prevLock.salt != nextLock.salt) {
                unlockedNoteIds.remove(res.note.id)
            }
            indexNoteIntoFtsLocked(res.summary, res.note, key)
            res.conflictCopy?.let { cc ->
                unlockedNoteIds.remove(cc.id)
                val ccNote = runCatching { getNote(cc.id) }.getOrNull()
                indexNoteIntoFtsLocked(cc, ccNote, key)
            }
            res
        }
    }

    // ---- Encrypted Assets ----

    fun hasAsset(assetId: String): Boolean = lock.withLock {
        requireUnlocked()
        val aid = assetId.trim().lowercase()
        ASSET_ID_REGEX.matches(aid) && File(assetsDir, "$aid.rna").isFile
    }

    fun saveAsset(rawBytes: ByteArray, mime: String = "image/png"): Pair<String, String> = lock.withLock {
        withDek { key ->
            encodeEncryptedAssetFileIfMissing(assetsDir, rawBytes, mime, key).also { (aid, resolvedMime) ->
                assetMimeCache[aid.lowercase()] = resolvedMime
            }
        }
    }

    fun getAssetBytes(assetId: String): Pair<ByteArray, String> = lock.withLock {
        withDek { key ->
            val aid = assetId.trim().lowercase()
            decodeEncryptedAssetFile(assetsDir, aid, key).also { (_, resolvedMime) ->
                assetMimeCache[aid] = resolvedMime
            }
        }
    }

    fun resolveExistingAssetMime(assetId: String, note: Note? = null): String? = lock.withLock {
        requireUnlocked()
        val aid = assetId.trim().lowercase()
        if (!ASSET_ID_REGEX.matches(aid)) return@withLock null
        val assetFile = File(assetsDir, "$aid.rna")
        if (!assetFile.isFile) {
            assetMimeCache.remove(aid)
            return@withLock null
        }
        assetMimeCache[aid]?.takeIf { it.isNotEmpty() }?.let { return@withLock it }
        val embeds = note?.content?.get("embeds") as? JsonArray
        if (embeds != null) {
            for (el in embeds) {
                val obj = el as? JsonObject ?: continue
                val eid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                if (eid == aid) {
                    val emime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()
                    if (!emime.isNullOrEmpty()) {
                        assetMimeCache[aid] = emime
                        return@withLock emime
                    }
                }
            }
        }
        val voiceSegs = note?.content?.get("segments") as? JsonArray
        if (voiceSegs != null) {
            for (el in voiceSegs) {
                val obj = el as? JsonObject ?: continue
                val sid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                if (sid == aid) {
                    val smime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()
                    if (!smime.isNullOrEmpty()) {
                        assetMimeCache[aid] = smime
                        return@withLock smime
                    }
                }
            }
        }
        val voiceClips = note?.content?.get("voiceClips") as? JsonArray
        if (voiceClips != null) {
            for (clipEl in voiceClips) {
                val clipObj = clipEl as? JsonObject ?: continue
                val cSegs = clipObj["segments"] as? JsonArray ?: continue
                for (el in cSegs) {
                    val obj = el as? JsonObject ?: continue
                    val sid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                    if (sid == aid) {
                        val smime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()
                        if (!smime.isNullOrEmpty()) {
                            assetMimeCache[aid] = smime
                            return@withLock smime
                        }
                    }
                }
            }
        }
        val docAtts = note?.content?.get("docAttachments") as? JsonArray
        if (docAtts != null) {
            for (el in docAtts) {
                val obj = el as? JsonObject ?: continue
                val did = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                if (did == aid) {
                    val dmime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()
                    if (!dmime.isNullOrEmpty()) {
                        assetMimeCache[aid] = dmime
                        return@withLock dmime
                    }
                }
            }
        }
        val videoAtts = note?.content?.get("videoAttachments") as? JsonArray
        if (videoAtts != null) {
            for (el in videoAtts) {
                val obj = el as? JsonObject ?: continue
                val vid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                if (vid == aid) {
                    val vmime = obj["mime"]?.jsonPrimitive?.contentOrNull?.trim()
                    if (!vmime.isNullOrEmpty()) {
                        assetMimeCache[aid] = vmime
                        return@withLock vmime
                    }
                }
                val pid = obj["posterAssetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
                if (pid == aid) {
                    assetMimeCache[aid] = "image/jpeg"
                    return@withLock "image/jpeg"
                }
            }
        }
        withDek { key -> runCatching { decodeEncryptedAssetFile(assetsDir, aid, key).second }.getOrNull() }
            ?.also { assetMimeCache[aid] = it }
    }

    /**
     * Saves rectified/updated image bytes under a new SHA-256 [newAssetId] (preserving old .rna for history),
     * atomically updates markdown + html + embeds, snapshots history, and optionally marks [newAssetId]
     * in syncMeta.ocrAssetIds so silent autoIndex does not double-run.
     */
    fun replaceNoteAsset(
        noteId: String,
        oldAssetId: String,
        newBytes: ByteArray,
        mime: String = "image/jpeg",
        markOcrIndexed: Boolean = true,
    ): ReplacedAssetResult = lock.withLock {
        val oldAid = oldAssetId.trim().lowercase()
        require(ASSET_ID_REGEX.matches(oldAid)) { "无效的原资源 ID" }
        val (newAid, cleanMime) = saveAsset(newBytes, mime)
        val cur = getNote(noteId)
        if (newAid != oldAid) {
            writeHistorySnapshot(cur, label = "替换原图前", auto = true)
            val nextContent = rewriteNoteContentAssetId(cur.content, oldAid, newAid, cleanMime)
            saveNote(cur.copy(content = nextContent), skipAutoHistory = true)
        }
        if (markOcrIndexed) {
            recordNoteOcrAsset(noteId, newAid)
        }
        val finalNote = getNote(noteId)
        val summary = index[noteId] ?: makeNoteSummary(finalNote)
        ReplacedAssetResult(newAssetId = newAid, mime = cleanMime, note = finalNote, summary = summary)
    }

    fun pruneOrphanAssets(
        uncommittedGraceMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ): Int = lock.withLock {
        pruneOrphanAssetsInternal(uncommittedGraceMs = uncommittedGraceMs, nowMs = nowMs)
    }

    private fun pruneOrphanAssetsInternal(
        uncommittedGraceMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
        forceCandidateIds: Set<String> = emptySet(),
    ): Int {
        return withDek { key ->
            var docCacheMutated = false
            var visualCacheMutated = false
            val removed = pruneUnreferencedAssetFiles(
                notesDir = notesDir,
                historyDir = historyDir,
                assetsDir = assetsDir,
                key = key,
                uncommittedGraceMs = uncommittedGraceMs,
                nowMs = nowMs,
                forceCandidateIds = forceCandidateIds,
                onAssetRemoved = { aid ->
                    assetMimeCache.remove(aid)
                    if (docTextCache.remove(aid) != null) {
                        docCacheMutated = true
                    }
                    if (visualTagsCache.remove(aid) != null) {
                        visualCacheMutated = true
                    }
                },
            )
            if (docCacheMutated) {
                runCatching { persistDocTextCache(key) }
            }
            if (visualCacheMutated) {
                runCatching { persistVisualTagsCache(key) }
            }
            removed
        }
    }

    // ---- Rolling Local Vault Snapshots ----

    fun listLocalSnapshots(): List<LocalSnapshotInfo> = lock.withLock {
        if (!exists) return@withLock emptyList()
        ensureDirs()
        listLocalSnapshotInfos(backupsDir)
    }

    fun createLocalSnapshot(): LocalSnapshotInfo = lock.withLock {
        if (!exists) throw IllegalStateException("尚未初始化保险库")
        ensureDirs()
        val prevMaxMtime = listLocalSnapshotFilesNewestFirst(backupsDir)
            .firstOrNull()?.lastModified() ?: 0L
        val nowInstant = Instant.now()
        val ts = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(ZoneOffset.UTC)
            .format(nowInstant)
        var snapFile: File
        do {
            val rand4 = ByteArray(2).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
            snapFile = File(backupsDir, "snap_${ts}_${rand4}.rnbak")
        } while (snapFile.exists())

        exportBackup(snapFile)
        val monotonicMs = maxOf(System.currentTimeMillis(), prevMaxMtime + 1L)
        runCatching { snapFile.setLastModified(monotonicMs) }
        pruneLocalSnapshots(backupsDir, keep = MAX_LOCAL_SNAPSHOTS)

        LocalSnapshotInfo(
            id = snapFile.name,
            createdAt = DateTimeFormatter.ISO_INSTANT
                .withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(snapFile.lastModified())),
            sizeBytes = snapFile.length(),
        )
    }

    fun restoreLocalSnapshot(snapshotId: String): RestoreResult = lock.withLock {
        val snapFile = resolveSafeSnapshotFile(backupsDir, snapshotId)
        if (!snapFile.isFile) throw NoSuchElementException("找不到该本地快照")
        restoreBackup(snapFile)
    }

    fun deleteLocalSnapshot(snapshotId: String): Boolean = lock.withLock {
        val snapFile = resolveSafeSnapshotFile(backupsDir, snapshotId)
        snapFile.isFile && snapFile.delete()
    }

    // ---- Encrypted .rnbak Backup & Restore ----

    fun exportBackup(destFile: File): Int = lock.withLock {
        if (!exists) throw IllegalStateException("尚未初始化保险库")
        destFile.parentFile?.mkdirs()
        val token = ByteArray(6).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
        val tmp = File(destFile.parentFile, ".${destFile.name}.$token.tmp")
        return try {
            val count = FileOutputStream(tmp).use { exportBackup(it) }
            VaultCrypto.atomicMove(tmp, destFile)
            count
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    fun exportBackup(outputStream: OutputStream): Int = lock.withLock {
        if (!exists) throw IllegalStateException("尚未初始化保险库")
        writeVaultBackupZip(dataDir, notesDir, assetsDir, historyDir, outputStream)
    }

    fun restoreBackup(srcFile: File): RestoreResult = lock.withLock {
        if (!srcFile.isFile) throw NoSuchElementException("找不到备份文件")
        FileInputStream(srcFile).use { restoreBackup(it) }
    }

    fun restoreBackup(inputStream: InputStream): RestoreResult = lock.withLock {
        val staged = stageAndValidateBackupZipToDisk(dataDir, inputStream)
        try {
            ensureDirs()
            if (exists) {
                val ts = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
                exportBackup(File(backupsDir, "pre_restore_$ts.rnbak"))
                prunePreRestoreBackups(backupsDir, keep = 2)
            }

            // Preserve local device sync identity across vault backup restores
            val preservedSyncPlain: ByteArray? = dek?.let { curKey ->
                if (syncStateFile.isFile) {
                    runCatching {
                        VaultCrypto.decryptEnvelope(
                            syncStateFile.readBytes(),
                            curKey,
                            VaultCrypto.KIND_SYNC_STATE,
                            "sync_state",
                        )
                    }.getOrNull()
                } else {
                    if (syncMigrationFile.isFile) {
                        runCatching { migrationSealer.unseal(syncMigrationFile.readBytes()) }.getOrNull()
                    } else {
                        null
                    }
                }
            } ?: run {
                if (syncMigrationFile.isFile) {
                    runCatching { migrationSealer.unseal(syncMigrationFile.readBytes()) }.getOrNull()
                } else {
                    null
                }
            }

            var sealedMigrationOk = false
            if (preservedSyncPlain != null) {
                val sealedMigration = migrationSealer.seal(preservedSyncPlain)
                if (sealedMigration != null) {
                    VaultCrypto.atomicWriteBytes(syncMigrationFile, sealedMigration)
                    sealedMigrationOk = true
                }
            }

            // Replace live data only AFTER full validation succeeded (vault.json moved last)
            listOf(notesDir, assetsDir, historyDir).forEach { dir ->
                dir.listFiles()?.forEach { it.deleteRecursively() }
            }
            listOf(configFile, indexFile, docTextCacheFile, visualTagsCacheFile, manifestFile).forEach { it.delete() }
            if (preservedSyncPlain != null) {
                syncStateFile.delete()
            }

            val orderedRels = staged.relativePaths.filter { it != "vault.json" } + "vault.json"
            for (rel in orderedRels) {
                val src = File(staged.stageDir, rel)
                if (!src.isFile) continue
                val dst = File(dataDir, rel)
                dst.parentFile?.mkdirs()
                VaultCrypto.atomicMove(src, dst)
            }

            assetMimeCache.clear()
            forceClearMemory()
            val st = status()
            return if (st.authMode == "local") {
                pendingSyncStateMigration = preservedSyncPlain
                unlock("")
                notifyVaultMutated()
                RestoreResult(status = status(), needsUnlock = false)
            } else {
                if (sealedMigrationOk && preservedSyncPlain != null) {
                    preservedSyncPlain.fill(0)
                    pendingSyncStateMigration = null
                } else {
                    pendingSyncStateMigration = preservedSyncPlain
                }
                notifyVaultMutated()
                RestoreResult(status = st, needsUnlock = true)
            }
        } finally {
            staged.cleanup()
        }
    }
}
