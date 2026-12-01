package com.yellowdking.runnote.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.withLock

@Serializable
private data class IndexEnvelope(
    val version: Int = 2,
    val notes: Map<String, NoteSummary> = emptyMap(),
)

@Serializable
private data class AssetHeaderMeta(
    val mime: String = "image/png",
)

/**
 * Thread-safe encrypted vault storage manager for RunNote Android.
 * Mirrors Windows RunNote's `RunNoteConfig/` encrypted directory layout & 3-way sync merge rules.
 */
class VaultManager(
    val dataDir: File,
    private val kdfIterations: Int = VaultCrypto.DEFAULT_PBKDF2_ITERATIONS,
    private val historyMinIntervalMs: Long = 120_000L,
    private val historyMaxPerNote: Int = 30,
    private val appVersion: String = "1.0.0",
) {
    private val lock = ReentrantLock()
    private val rng = SecureRandom()

    val notesDir: File = File(dataDir, "notes")
    val historyDir: File = File(dataDir, "history")
    val assetsDir: File = File(dataDir, "assets")
    val backupsDir: File = File(dataDir, "backups")
    val manifestFile: File = File(dataDir, "vault.json")
    val configFile: File = File(dataDir, "config.enc")
    val indexFile: File = File(dataDir, "index.enc")
    val syncStateFile: File = File(dataDir, "sync_state.enc")

    private var dek: ByteArray? = null
    private var manifest: VaultManifest? = null
    private var config: AppConfig = AppConfig()
    private val index: MutableMap<String, NoteSummary> = LinkedHashMap()
    private val lastSnapshotMeta: MutableMap<String, Pair<Long, String>> = HashMap()

    init {
        dataDir.mkdirs()
    }

    val isUnlocked: Boolean
        get() = lock.withLock { dek != null }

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
        manifest = newManifest
        dek = freshDek
        config = AppConfig()
        index.clear()
        lastSnapshotMeta.clear()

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
                val salt = VaultCrypto.b64Decode(kdf.salt)
                VaultCrypto.deriveKek(password, salt, iterations = kdf.iterations, keyLen = kdf.keyLen)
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
        dek = unwrapped
        lastSnapshotMeta.clear()

        config = if (configFile.isFile) {
            try {
                VaultCrypto.decryptJson<AppConfig>(configFile.readBytes(), unwrapped, VaultCrypto.KIND_CONFIG, "config")
            } catch (_: VaultCorruptionException) {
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
            } catch (_: VaultCorruptionException) {
                needRebuild = true
            }
        } else {
            needRebuild = true
        }
        if (needRebuild) {
            rebuildIndexFromNotes()
        }
        status()
    }

    private fun rebuildIndexFromNotes() {
        withDek { key ->
            val loaded = mutableListOf<Note>()
            notesDir.listFiles { f -> f.isFile && f.extension == "rn" }?.sortedBy { it.name }?.forEach { file ->
                val nid = file.nameWithoutExtension
                try {
                    val note = VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
                    if (note.id.isNotBlank()) loaded.add(note)
                } catch (_: VaultCorruptionException) {
                    // skip corrupted file
                }
            }
            loaded.sortByDescending { it.updatedAt }
            index.clear()
            loaded.forEachIndexed { idx, note ->
                val savedOcr = normalizeSyncMeta(note.syncMeta, note).ocrText
                index[note.id] = makeNoteSummary(note, prevOcrText = savedOcr, fallbackSortOrder = idx * SORT_STEP)
            }
            persistIndex()
        }
    }

    fun lock(): VaultStatus = lock.withLock {
        val mf = manifest ?: readManifest()
        if (mf?.authMode == "local") {
            throw IllegalStateException("尚未设置密码")
        }
        VaultCrypto.zeroBytes(dek)
        dek = null
        index.clear()
        config = AppConfig()
        lastSnapshotMeta.clear()
        status()
    }

    fun forceClearMemory() = lock.withLock {
        VaultCrypto.zeroBytes(dek)
        dek = null
        index.clear()
        config = AppConfig()
        manifest = null
        lastSnapshotMeta.clear()
    }

    fun setOrChangePassword(currentPassword: String, newPassword: String): VaultStatus = lock.withLock {
        requireUnlocked()
        if (newPassword.length < 4) {
            throw IllegalArgumentException("新密码至少需要 4 位字符")
        }
        val mf = manifest ?: readManifest() ?: throw IllegalStateException("保险库不存在")

        if (mf.authMode == "password") {
            val kdf = mf.kdf ?: throw VaultCorruptionException("缺少密钥参数")
            val curKek = VaultCrypto.deriveKek(
                currentPassword,
                VaultCrypto.b64Decode(kdf.salt),
                iterations = kdf.iterations,
                keyLen = kdf.keyLen,
            )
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
        status()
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
        val curKek = VaultCrypto.deriveKek(
            currentPassword,
            VaultCrypto.b64Decode(kdf.salt),
            iterations = kdf.iterations,
            keyLen = kdf.keyLen,
        )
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
        status()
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
        config = update(config)
        persistConfig()
        config
    }

    fun saveOcrConfig(
        host: String,
        port: Int = DEFAULT_OCR_PORT,
        autoIndex: Boolean = true,
        mode: String = "builtin",
    ): OcrConfig = lock.withLock {
        requireUnlocked()
        val cleanMode = if (mode.trim().lowercase() == "custom") "custom" else "builtin"
        val parsed = if (cleanMode == "builtin") {
            try {
                OcrClient.parseOcrEndpoint(host, port)
            } catch (_: IllegalArgumentException) {
                ParsedOcrEndpoint(
                    host = config.ocr.host,
                    port = config.ocr.port,
                    scheme = "http",
                    baseUrl = "",
                )
            }
        } else {
            OcrClient.parseOcrEndpoint(host, port)
        }
        val next = OcrConfig(
            host = parsed.host,
            port = parsed.port,
            autoIndex = autoIndex,
            mode = cleanMode,
        )
        config = config.copy(ocr = next)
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
            val ntype = if (raw.type in VALID_NOTE_TYPES) raw.type else "text"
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
                createdAt = raw.createdAt.ifBlank { now },
                updatedAt = raw.updatedAt.ifBlank { now },
                sortOrder = sortVal,
            )
            val cleanOcr = prevOcrText.ifEmpty { cleanNote.syncMeta.ocrText }.take(4000)
            val withSync = cleanNote.copy(syncMeta = normalizeSyncMeta(cleanNote.syncMeta, cleanNote).copy(ocrText = cleanOcr))
            val blob = VaultCrypto.encryptJson(withSync, key, VaultCrypto.KIND_NOTE, nid)
            VaultCrypto.atomicWriteBytes(noteFile(nid), blob)
            index[nid] = makeNoteSummary(withSync, prevOcrText = cleanOcr)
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
        val ntype = if (type in VALID_NOTE_TYPES) type else "text"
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

    fun saveNote(note: Note, skipAutoHistory: Boolean = false): NoteSummary = lock.withLock {
        withDek { key ->
            require(note.id.isNotBlank() && SAFE_ID_REGEX.matches(note.id)) { "无效的笔记 ID" }
            val ntype = if (note.type in VALID_NOTE_TYPES) note.type else "text"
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

            val cleanBase = note.copy(
                schemaVersion = 2,
                type = ntype,
                title = note.title.trim().ifEmpty { "未命名笔记" },
                tags = note.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                createdAt = note.createdAt.ifBlank { existingMeta?.createdAt ?: now },
                updatedAt = now,
                sortOrder = sortVal,
                conflictOf = note.conflictOf ?: existingDisk?.conflictOf,
            )

            val prevSync = normalizeSyncMeta(existingDisk?.syncMeta ?: note.syncMeta, existingDisk ?: cleanBase)
            val prevOcr = (existingMeta?.ocrText ?: existingDisk?.syncMeta?.ocrText.orEmpty()).take(4000)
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
            persistIndex()

            if (!skipAutoHistory && !finalNote.trashed) {
                maybeAutoSnapshot(finalNote)
            }
            summary
        }
    }

    fun deleteNote(noteId: String, permanent: Boolean = false) = lock.withLock {
        requireUnlocked()
        val path = noteFile(noteId)
        if (permanent) {
            path.delete()
            noteHistoryDir(noteId).deleteRecursively()
            lastSnapshotMeta.remove(noteId)
            index.remove(noteId)
            persistIndex()
            pruneOrphanAssets()
        } else {
            val cur = getNote(noteId)
            saveNote(cur.copy(trashed = true, pinned = false), skipAutoHistory = true)
        }
    }

    fun restoreNote(noteId: String): NoteSummary = lock.withLock {
        val cur = getNote(noteId)
        saveNote(cur.copy(trashed = false), skipAutoHistory = true)
    }

    fun emptyTrash(): Int = lock.withLock {
        requireUnlocked()
        val trashedIds = index.values.filter { it.trashed }.map { it.id }
        if (trashedIds.isEmpty()) return 0
        for (nid in trashedIds) {
            noteFile(nid).delete()
            noteHistoryDir(nid).deleteRecursively()
            lastSnapshotMeta.remove(nid)
            index.remove(nid)
        }
        persistIndex()
        pruneOrphanAssets()
        trashedIds.size
    }

    fun duplicateNote(noteId: String): Note = lock.withLock {
        val src = getNote(noteId)
        createNote(
            type = src.type,
            title = "${src.title} (副本)",
            notebookId = src.notebookId,
            tags = src.tags,
            content = src.content,
        )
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

    fun searchNotes(query: String): List<SearchResult> = lock.withLock {
        requireUnlocked()
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            return listNotes(trashed = false).take(20).map {
                SearchResult(summary = it, snippet = it.excerpt, matchSource = "content")
            }
        }
        val terms = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val scored = mutableListOf<Pair<Int, SearchResult>>()
        for (entry in index.values) {
            if (entry.trashed) continue
            val titleL = entry.title.lowercase()
            val tagsL = entry.tags.joinToString(" ").lowercase()
            val bodyL = entry.searchText.lowercase()
            val ocrL = entry.ocrText.lowercase()
            val haystack = "$titleL\n$tagsL\n$bodyL\n$ocrL"
            if (!terms.all { it in haystack }) continue

            var score = 0
            val inTitle = terms.any { it in titleL }
            val inTags = terms.any { it in tagsL }
            val inBody = terms.any { it in bodyL }
            val inOcr = terms.any { it in ocrL }
            for (t in terms) {
                if (t in titleL) score += 10
                if (t in tagsL) score += 5
                if (t in bodyL) score += 2
                if (t in ocrL) score += 2
            }

            val firstTerm = terms.first()
            var snippet = entry.excerpt
            val matchSource = when {
                inOcr && !inTitle && !inTags && !inBody -> {
                    val pos = ocrL.indexOf(firstTerm)
                    if (pos >= 0) {
                        val start = (pos - 20).coerceAtLeast(0)
                        val end = (pos + firstTerm.length + 60).coerceAtMost(entry.ocrText.length)
                        snippet = "${if (start > 0) "…" else ""}${entry.ocrText.substring(start, end)}${if (end < entry.ocrText.length) "…" else ""}"
                    }
                    "ocr"
                }
                inTitle -> "title"
                inTags -> "tag"
                else -> {
                    val pos = bodyL.indexOf(firstTerm)
                    if (pos >= 0) {
                        val start = (pos - 24).coerceAtLeast(0)
                        val end = (pos + firstTerm.length + 64).coerceAtMost(entry.searchText.length)
                        snippet = "${if (start > 0) "…" else ""}${entry.searchText.substring(start, end)}${if (end < entry.searchText.length) "…" else ""}"
                    }
                    "content"
                }
            }
            scored.add(score to SearchResult(summary = entry, snippet = snippet, matchSource = matchSource))
        }
        scored
            .sortedWith(compareByDescending<Pair<Int, SearchResult>> { it.first }.thenByDescending { it.second.summary.updatedAt })
            .take(50)
            .map { it.second }
    }

    // ---- OCR Indexing ----

    fun getNoteOcrText(noteId: String): String = lock.withLock {
        requireUnlocked()
        index[noteId]?.ocrText.orEmpty()
    }

    fun updateNoteOcrText(noteId: String, ocrText: String, append: Boolean = true): NoteSummary = lock.withLock {
        withDek { key ->
            val entry = index[noteId] ?: throw NoSuchElementException("找不到该笔记")
            val cleaned = ocrText.replace(Regex("\\s+"), " ").trim()
            val merged = if (append && entry.ocrText.isNotBlank()) {
                if (cleaned.isNotEmpty() && cleaned !in entry.ocrText) "${entry.ocrText} $cleaned".trim() else entry.ocrText
            } else {
                cleaned
            }.take(4000)
            if (merged != entry.ocrText) {
                val file = noteFile(noteId)
                if (file.isFile) {
                    try {
                        val cur = VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, noteId)
                        val sm = normalizeSyncMeta(cur.syncMeta, cur)
                        if (sm.ocrText != merged) {
                            val updatedNote = cur.copy(syncMeta = sm.copy(ocrText = merged))
                            VaultCrypto.atomicWriteBytes(
                                file,
                                VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, noteId),
                            )
                        }
                    } catch (_: VaultCorruptionException) {
                    }
                }
                val updated = entry.copy(ocrText = merged)
                index[noteId] = updated
                persistIndex()
                return@withDek updated
            }
            entry
        }
    }

    fun recordNoteOcrAsset(noteId: String, assetId: String) = lock.withLock {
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
    }

    // ---- Version History ----

    private fun writeHistorySnapshot(note: Note, label: String = "", auto: Boolean = true): NoteVersionSummary {
        return withDek { key ->
            val hdir = noteHistoryDir(note.id)
            hdir.mkdirs()
            val tsMs = System.currentTimeMillis()
            val randHex = ByteArray(4).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
            val vid = "${tsMs}_$randHex"
            val (_, excerpt) = extractSearchAndExcerpt(note)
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
            val files = noteHistoryDir(noteId).listFiles { f -> f.isFile && f.extension == "rnh" }
                ?.sortedByDescending { it.name }
                ?: return@withDek emptyList()
            files.mapNotNull { file ->
                val vid = file.nameWithoutExtension
                try {
                    val rec = VaultCrypto.decryptJson<NoteVersion>(file.readBytes(), key, VaultCrypto.KIND_HISTORY, "hist:$noteId:$vid")
                    NoteVersionSummary(
                        versionId = rec.versionId,
                        createdAt = rec.createdAt,
                        label = rec.label,
                        auto = rec.auto,
                        title = rec.title,
                        excerpt = rec.excerpt,
                    )
                } catch (_: VaultCorruptionException) {
                    null
                }
            }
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

    fun saveSyncState(blob: ByteArray) = lock.withLock {
        withDek { key ->
            val enc = VaultCrypto.encryptEnvelope(blob, key, VaultCrypto.KIND_SYNC_STATE, "sync_state", compress = true)
            VaultCrypto.atomicWriteBytes(syncStateFile, enc)
        }
    }

    fun loadSyncState(): ByteArray? = lock.withLock {
        withDek { key ->
            if (!syncStateFile.isFile) return@withDek null
            VaultCrypto.decryptEnvelope(syncStateFile.readBytes(), key, VaultCrypto.KIND_SYNC_STATE, "sync_state")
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
    ): NoteSummary = lock.withLock {
        withDek { key ->
            val note = getNote(noteId)
            val sm = normalizeSyncMeta(note.syncMeta, note)
            val localHash = computeNoteContentHash(note)
            val curHash = syncedHash?.ifBlank { null } ?: localHash
            val curRev = (syncedRev ?: sm.rev).coerceAtLeast(1)
            val prevPeer = sm.peers[peerId]
            val effPeerHash = peerLastHash?.ifBlank { null }
                ?: prevPeer?.peerLastHash?.ifBlank { null }
                ?: curHash

            val updatedPeers = LinkedHashMap(sm.peers)
            updatedPeers[peerId] = SyncPeerInfo(
                label = peerLabel.ifBlank { prevPeer?.label ?: "已配对设备" }.trim(),
                platform = peerPlatform.ifBlank { prevPeer?.platform.orEmpty() }.trim(),
                lastSyncedRev = curRev,
                lastSyncedHash = curHash,
                peerLastHash = effPeerHash,
                lastSyncedAt = utcNowIso(),
                autoPush = autoPush ?: (prevPeer?.autoPush ?: false),
            )
            val prevOcr = (index[noteId]?.ocrText ?: sm.ocrText).take(4000)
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
            persistIndex()
            summary
        }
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
            val prevOcr = (index[noteId]?.ocrText ?: sm.ocrText).take(4000)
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
    ): IncomingMergeResult = lock.withLock {
        withDek { key ->
            val ntype = if (incomingNote.type in VALID_NOTE_TYPES) incomingNote.type else "text"

            // Normalize text content so both markdown and html exist cleanly
            val normContent = if (ntype == "text") {
                val orig = incomingNote.content
                val htmlVal = orig["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mdVal = orig["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
                buildJsonObject {
                    for ((k, v) in orig) put(k, v)
                    if (htmlVal.isBlank() && mdVal.isNotBlank()) {
                        put("html", markdownToHtml(mdVal))
                    } else if (htmlVal.isBlank()) {
                        put("html", "<p></p>")
                    }
                    if (mdVal.isBlank() && htmlVal.isNotBlank()) {
                        put("markdown", htmlToMarkdown(htmlVal))
                    }
                    if ("embeds" !in orig) {
                        put("embeds", buildJsonArray {})
                    }
                }
            } else {
                incomingNote.content
            }

            val cleanId = if (incomingNote.id.isNotBlank() && SAFE_ID_REGEX.matches(incomingNote.id)) {
                incomingNote.id
            } else {
                UUID.randomUUID().toString()
            }
            val inc = incomingNote.copy(id = cleanId, type = ntype, content = normContent)
            val incNormHash = computeNoteContentHash(inc)
            val incHash = incomingContentHash.ifBlank { incNormHash }
            val incBase = incomingBaseHash.trim()
            val incRev = incomingRev.coerceAtLeast(inc.syncMeta.rev).coerceAtLeast(1)
            val incOcrText = incomingOcrText.trim().take(4000)
            val incOcrAids = (incomingOcrAssetIds + inc.syncMeta.ocrAssetIds)
                .map { it.trim().lowercase() }
                .filter { ASSET_ID_REGEX.matches(it) }
                .distinct()
            val peerKey = senderId.trim().ifEmpty { "peer:${senderLabel.ifBlank { "unknown" }}" }

            // Case 1: New note
            if (!noteFile(cleanId).isFile) {
                val created = createNoteInternal(inc, prevOcrText = incOcrText, persistIdx = false)
                val savedHash = computeNoteContentHash(created)
                val peerRec = SyncPeerInfo(
                    label = senderLabel.ifBlank { "已配对设备" },
                    platform = senderPlatform,
                    lastSyncedRev = incRev,
                    lastSyncedHash = savedHash,
                    peerLastHash = incHash,
                    lastSyncedAt = utcNowIso(),
                    autoPush = false,
                )
                val finalNote = created.copy(
                    syncMeta = SyncMeta(
                        rev = incRev,
                        contentHash = savedHash,
                        baseHash = savedHash,
                        lastModifiedBy = peerKey,
                        ocrAssetIds = incOcrAids,
                        peers = mapOf(peerKey to peerRec),
                        ocrText = incOcrText,
                    )
                )
                VaultCrypto.atomicWriteBytes(noteFile(cleanId), VaultCrypto.encryptJson(finalNote, key, VaultCrypto.KIND_NOTE, cleanId))
                val summary = makeNoteSummary(finalNote, prevOcrText = incOcrText)
                index[cleanId] = summary
                persistIndex()
                return@withDek IncomingMergeResult(action = "created", note = finalNote, summary = summary)
            }

            // Existing note -> 3-way causal check
            val localNote = getNote(cleanId)
            val localSync = normalizeSyncMeta(localNote.syncMeta, localNote)
            val localHash = computeNoteContentHash(localNote)
            val prevPeer = localSync.peers[peerKey]
            val lastSyncedHash = prevPeer?.lastSyncedHash?.ifBlank { null } ?: localSync.baseHash
            val peerLastHash = prevPeer?.peerLastHash.orEmpty()

            // Case 2: Identical content -> idempotent refresh
            if (
                incHash == localHash ||
                incNormHash == localHash ||
                (peerLastHash.isNotEmpty() && incHash == peerLastHash && localHash == lastSyncedHash)
            ) {
                val mergedAids = (localSync.ocrAssetIds + incOcrAids).distinct()
                val updated = localNote.copy(syncMeta = localSync.copy(ocrAssetIds = mergedAids))
                VaultCrypto.atomicWriteBytes(noteFile(cleanId), VaultCrypto.encryptJson(updated, key, VaultCrypto.KIND_NOTE, cleanId))
                if (incOcrText.isNotEmpty()) updateNoteOcrText(cleanId, incOcrText, append = true)
                val summary = recordNoteSynced(
                    noteId = cleanId,
                    peerId = peerKey,
                    peerLabel = senderLabel,
                    peerPlatform = senderPlatform,
                    syncedHash = localHash,
                    peerLastHash = incHash,
                    syncedRev = maxOf(localSync.rev, incRev),
                )
                return@withDek IncomingMergeResult(action = "unchanged", note = getNote(cleanId), summary = summary)
            }

            val localCleanSinceSync = lastSyncedHash.isNotEmpty() && localHash == lastSyncedHash
            val knownCleanBases = setOf(localHash, lastSyncedHash, peerLastHash).filter { it.isNotEmpty() }.toSet()
            val incomingExtendsLocal = incBase.isNotEmpty() &&
                (incBase == localHash || (localCleanSinceSync && incBase in knownCleanBases))
            val isFastForward = incomingExtendsLocal || localCleanSinceSync || (incBase.isEmpty() && lastSyncedHash.isEmpty())

            // Case 3: Clean fast-forward
            if (isFastForward) {
                writeHistorySnapshot(localNote, label = "同步前", auto = true)
                val mergedNoteBase = localNote.copy(
                    title = inc.title.trim().ifEmpty { localNote.title },
                    tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    content = inc.content,
                    updatedAt = inc.updatedAt.ifBlank { utcNowIso() },
                )
                val savedHash = computeNoteContentHash(mergedNoteBase)
                val mergedRev = maxOf(localSync.rev, incRev)
                val prevOcr = (index[cleanId]?.ocrText ?: localSync.ocrText).take(4000)
                val mergedOcr = incOcrText.ifEmpty { prevOcr }
                val mergedNote = mergedNoteBase.copy(
                    syncMeta = localSync.copy(
                        rev = mergedRev,
                        contentHash = savedHash,
                        baseHash = savedHash,
                        lastModifiedBy = peerKey,
                        ocrAssetIds = (localSync.ocrAssetIds + incOcrAids).distinct(),
                        ocrText = mergedOcr,
                    )
                )
                VaultCrypto.atomicWriteBytes(noteFile(cleanId), VaultCrypto.encryptJson(mergedNote, key, VaultCrypto.KIND_NOTE, cleanId))
                index[cleanId] = makeNoteSummary(mergedNote, prevOcrText = mergedOcr)
                persistIndex()
                val summary = recordNoteSynced(
                    noteId = cleanId,
                    peerId = peerKey,
                    peerLabel = senderLabel,
                    peerPlatform = senderPlatform,
                    syncedHash = savedHash,
                    peerLastHash = incHash,
                    syncedRev = mergedRev,
                )
                return@withDek IncomingMergeResult(action = "updated", note = getNote(cleanId), summary = summary)
            }

            // Case 4: True concurrent conflict -> preserve both versions!
            writeHistorySnapshot(localNote, label = "冲突前", auto = true)
            val incomingWinsMain = inc.updatedAt >= localNote.updatedAt
            val existingOcr = (index[cleanId]?.ocrText ?: localSync.ocrText).take(4000)

            if (incomingWinsMain) {
                val copyNote = createNoteInternal(
                    Note(
                        id = UUID.randomUUID().toString(),
                        type = localNote.type,
                        title = "${localNote.title}（冲突副本）",
                        notebookId = localNote.notebookId,
                        tags = localNote.tags,
                        pinned = false,
                        sortOrder = localNote.sortOrder + 1.0,
                        content = localNote.content,
                        conflictOf = cleanId,
                    ),
                    prevOcrText = existingOcr,
                    persistIdx = true,
                )
                val conflictSummary = index.getValue(copyNote.id)

                val mainBase = localNote.copy(
                    title = inc.title.trim().ifEmpty { localNote.title },
                    tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    content = inc.content,
                    updatedAt = inc.updatedAt.ifBlank { utcNowIso() },
                )
                val savedHash = computeNoteContentHash(mainBase)
                val nextRev = maxOf(localSync.rev, incRev) + 1
                val mergedMainOcr = incOcrText.ifEmpty { existingOcr }
                val mainNote = mainBase.copy(
                    syncMeta = localSync.copy(
                        rev = nextRev,
                        contentHash = savedHash,
                        baseHash = savedHash,
                        lastModifiedBy = peerKey,
                        ocrAssetIds = (localSync.ocrAssetIds + incOcrAids).distinct(),
                        ocrText = mergedMainOcr,
                    )
                )
                VaultCrypto.atomicWriteBytes(noteFile(cleanId), VaultCrypto.encryptJson(mainNote, key, VaultCrypto.KIND_NOTE, cleanId))
                index[cleanId] = makeNoteSummary(mainNote, prevOcrText = mergedMainOcr)
                persistIndex()
                val mainSummary = recordNoteSynced(
                    noteId = cleanId,
                    peerId = peerKey,
                    peerLabel = senderLabel,
                    peerPlatform = senderPlatform,
                    syncedHash = savedHash,
                    peerLastHash = incHash,
                    syncedRev = nextRev,
                )
                return@withDek IncomingMergeResult(
                    action = "conflict",
                    note = getNote(cleanId),
                    summary = mainSummary,
                    conflictCopy = conflictSummary,
                )
            }

            // Local is newer -> keep local as main, save incoming as sibling conflict copy
            val copyNote = createNoteInternal(
                Note(
                    id = UUID.randomUUID().toString(),
                    type = inc.type,
                    title = "${inc.title.trim().ifEmpty { localNote.title }}（冲突副本）",
                    notebookId = localNote.notebookId,
                    tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    pinned = false,
                    sortOrder = localNote.sortOrder + 1.0,
                    content = inc.content,
                    conflictOf = cleanId,
                ),
                prevOcrText = incOcrText,
                persistIdx = true,
            )
            val conflictSummary = index.getValue(copyNote.id)
            val mainSummary = recordNoteSynced(
                noteId = cleanId,
                peerId = peerKey,
                peerLabel = senderLabel,
                peerPlatform = senderPlatform,
                syncedHash = incHash,
                peerLastHash = incHash,
                syncedRev = incRev,
            )
            IncomingMergeResult(
                action = "conflict",
                note = getNote(cleanId),
                summary = mainSummary,
                conflictCopy = conflictSummary,
            )
        }
    }

    // ---- Encrypted Assets ----

    fun saveAsset(rawBytes: ByteArray, mime: String = "image/png"): Pair<String, String> = lock.withLock {
        withDek { key ->
            if (rawBytes.isEmpty()) throw IllegalArgumentException("图片数据为空")
            val cleanMime = mime.trim().ifEmpty { "image/png" }
            val assetId = sha256Hex(rawBytes)
            val assetFile = File(assetsDir, "$assetId.rna")
            if (!assetFile.isFile) {
                val metaBytes = RunNoteJson.encodeToString(AssetHeaderMeta(mime = cleanMime)).toByteArray(Charsets.UTF_8)
                val payload = ByteBuffer.allocate(4 + metaBytes.size + rawBytes.size)
                    .order(ByteOrder.BIG_ENDIAN)
                    .putInt(metaBytes.size)
                    .put(metaBytes)
                    .put(rawBytes)
                    .array()
                val blob = VaultCrypto.encryptEnvelope(payload, key, VaultCrypto.KIND_ASSET, assetId, compress = false)
                VaultCrypto.atomicWriteBytes(assetFile, blob)
            }
            assetId to cleanMime
        }
    }

    fun getAssetBytes(assetId: String): Pair<ByteArray, String> = lock.withLock {
        withDek { key ->
            val aid = assetId.trim().lowercase()
            require(ASSET_ID_REGEX.matches(aid)) { "无效的资源 ID" }
            val assetFile = File(assetsDir, "$aid.rna")
            if (!assetFile.isFile) throw NoSuchElementException("找不到加密资源")
            val payload = VaultCrypto.decryptEnvelope(assetFile.readBytes(), key, VaultCrypto.KIND_ASSET, aid)
            if (payload.size < 4) throw VaultCorruptionException("加密资源头损坏")
            val metaLen = ByteBuffer.wrap(payload, 0, 4).order(ByteOrder.BIG_ENDIAN).int
            if (metaLen <= 0 || 4 + metaLen > payload.size) {
                throw VaultCorruptionException("加密资源头损坏")
            }
            val meta = try {
                RunNoteJson.decodeFromString<AssetHeaderMeta>(String(payload, 4, metaLen, Charsets.UTF_8))
            } catch (e: Exception) {
                throw VaultCorruptionException("加密资源头损坏", e)
            }
            val raw = payload.copyOfRange(4 + metaLen, payload.size)
            raw to meta.mime.ifBlank { "image/png" }
        }
    }

    fun pruneOrphanAssets(): Int = lock.withLock {
        withDek { key ->
            val assetFiles = assetsDir.listFiles { f -> f.isFile && f.extension == "rna" && ASSET_ID_REGEX.matches(f.nameWithoutExtension) }
                ?.associateBy { it.nameWithoutExtension }
                ?: return@withDek 0
            if (assetFiles.isEmpty()) return@withDek 0

            val knownIds = assetFiles.keys
            val referenced = HashSet<String>()
            val hexRe = Regex("[a-f0-9]{64}")

            fun collect(el: JsonElement) {
                when (el) {
                    is JsonPrimitive -> {
                        val s = el.contentOrNull ?: return
                        if (s.length == 64 && s in knownIds) {
                            referenced.add(s)
                        } else if (s.length >= 64) {
                            hexRe.findAll(s).forEach { m -> if (m.value in knownIds) referenced.add(m.value) }
                        }
                    }
                    is JsonObject -> el.values.forEach(::collect)
                    is JsonArray -> el.forEach(::collect)
                }
            }

            fun collectSyncAssets(meta: SyncMeta) {
                for (aid in meta.ocrAssetIds) {
                    val clean = aid.trim().lowercase()
                    if (clean in knownIds) referenced.add(clean)
                }
            }

            val noteFiles = notesDir.listFiles { f -> f.isFile && f.extension == "rn" }.orEmpty()
            for (file in noteFiles) {
                val note = try {
                    VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, file.nameWithoutExtension)
                } catch (_: VaultCorruptionException) {
                    return@withDek 0
                }
                collect(note.content)
                collectSyncAssets(note.syncMeta)
            }

            val histDirs = historyDir.listFiles { f -> f.isDirectory && SAFE_ID_REGEX.matches(f.name) }.orEmpty()
            for (dir in histDirs) {
                val histFiles = dir.listFiles { f -> f.isFile && f.extension == "rnh" }.orEmpty()
                for (file in histFiles) {
                    val ver = try {
                        VaultCrypto.decryptJson<NoteVersion>(
                            file.readBytes(),
                            key,
                            VaultCrypto.KIND_HISTORY,
                            "hist:${dir.name}:${file.nameWithoutExtension}",
                        )
                    } catch (_: VaultCorruptionException) {
                        return@withDek 0
                    }
                    collect(ver.note.content)
                    collectSyncAssets(ver.note.syncMeta)
                }
            }

            var removed = 0
            for ((aid, file) in assetFiles) {
                if (aid !in referenced && file.delete()) {
                    removed++
                }
            }
            removed
        }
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
        var count = 0
        val buf = ByteArray(16 * 1024)
        ZipOutputStream(outputStream).use { zos ->
            zos.setLevel(0) // Already encrypted/compressed envelopes
            fun addFile(file: File, arcName: String) {
                if (!file.isFile) return
                zos.putNextEntry(ZipEntry(arcName))
                FileInputStream(file).use { input ->
                    var n = input.read(buf)
                    while (n >= 0) {
                        if (n > 0) zos.write(buf, 0, n)
                        n = input.read(buf)
                    }
                }
                zos.closeEntry()
                count++
            }
            listOf("vault.json", "config.enc", "index.enc", "sync_state.enc").forEach { rel ->
                addFile(File(dataDir, rel), rel)
            }
            notesDir.listFiles { f -> f.isFile && f.extension == "rn" }?.sortedBy { it.name }?.forEach { f ->
                addFile(f, "notes/${f.name}")
            }
            assetsDir.listFiles { f -> f.isFile && f.extension == "rna" }?.sortedBy { it.name }?.forEach { f ->
                addFile(f, "assets/${f.name}")
            }
            historyDir.listFiles { f -> f.isDirectory && SAFE_ID_REGEX.matches(f.name) }?.sortedBy { it.name }?.forEach { d ->
                d.listFiles { f -> f.isFile && f.extension == "rnh" }?.sortedBy { it.name }?.forEach { f ->
                    addFile(f, "history/${d.name}/${f.name}")
                }
            }
        }
        count
    }

    fun restoreBackup(srcFile: File): RestoreResult = lock.withLock {
        if (!srcFile.isFile) throw NoSuchElementException("找不到备份文件")
        FileInputStream(srcFile).use { restoreBackup(it) }
    }

    fun restoreBackup(inputStream: InputStream): RestoreResult = lock.withLock {
        val staged = LinkedHashMap<String, ByteArray>()
        val rootCanonical = dataDir.canonicalFile.toPath()

        try {
            ZipInputStream(inputStream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory) {
                        if ("\\" in name || ":" in name || name.startsWith("/") || ".." in name.split("/")) {
                            throw VaultCorruptionException("备份包包含非法路径")
                        }
                        val parts = name.split("/")
                        val allowed = name in setOf("vault.json", "config.enc", "index.enc", "sync_state.enc") ||
                            (parts.size == 2 && parts[0] == "notes" && parts[1].endsWith(".rn")) ||
                            (parts.size == 2 && parts[0] == "assets" && parts[1].endsWith(".rna")) ||
                            (parts.size == 3 && parts[0] == "history" && SAFE_ID_REGEX.matches(parts[1]) && parts[2].endsWith(".rnh"))
                        if (allowed) {
                            val targetPath = File(dataDir, name).canonicalFile.toPath()
                            if (!targetPath.startsWith(rootCanonical)) {
                                throw VaultCorruptionException("备份包包含越界路径")
                            }
                            val baos = ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            var n = zis.read(buf)
                            while (n >= 0) {
                                if (n > 0) baos.write(buf, 0, n)
                                n = zis.read(buf)
                            }
                            staged[name] = baos.toByteArray()
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: VaultCorruptionException) {
            throw e
        } catch (e: Exception) {
            throw VaultCorruptionException("备份文件已损坏或格式无效", e)
        }

        val vaultBytes = staged["vault.json"] ?: throw VaultCorruptionException("无效的备份包（缺少 vault.json）")
        try {
            val mf = RunNoteJson.decodeFromString<VaultManifest>(vaultBytes.toString(Charsets.UTF_8))
            if (mf.vaultId.isBlank() || mf.wrappedDek.ciphertext.isBlank()) {
                throw VaultCorruptionException("备份包清单结构无效")
            }
        } catch (e: VaultCorruptionException) {
            throw e
        } catch (e: Exception) {
            throw VaultCorruptionException("备份包清单结构无效", e)
        }

        ensureDirs()
        if (exists) {
            val ts = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
            exportBackup(File(backupsDir, "pre_restore_$ts.rnbak"))
        }

        // Replace live data only AFTER full validation succeeded
        listOf(notesDir, assetsDir, historyDir).forEach { dir ->
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
        listOf(configFile, indexFile, manifestFile, syncStateFile).forEach { it.delete() }

        for ((rel, bytes) in staged) {
            VaultCrypto.atomicWriteBytes(File(dataDir, rel), bytes)
        }

        forceClearMemory()
        val st = status()
        if (st.authMode == "local") {
            unlock("")
            RestoreResult(status = status(), needsUnlock = false)
        } else {
            RestoreResult(status = st, needsUnlock = true)
        }
    }
}
