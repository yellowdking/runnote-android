package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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

data class ReplacedAssetResult(
    val newAssetId: String,
    val mime: String,
    val note: Note,
    val summary: NoteSummary,
)

internal fun rankVaultSearchResults(
    query: String,
    entries: Collection<NoteSummary>,
    fallbackRecent: () -> List<NoteSummary>,
): List<SearchResult> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) {
        return fallbackRecent().take(20).map {
            SearchResult(summary = it, snippet = it.excerpt, matchSource = "content")
        }
    }
    val terms = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val scored = mutableListOf<Pair<Int, SearchResult>>()
    for (entry in entries) {
        if (entry.trashed) continue
        val titleL = entry.title.lowercase()
        val tagsL = entry.tags.joinToString(" ").lowercase()
        val bodyL = if (entry.noteLocked) "" else entry.searchText.lowercase()
        val ocrL = if (entry.noteLocked) "" else entry.ocrText.lowercase()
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
        val finalSnippet = if (entry.noteLocked) "已加锁" else snippet
        scored.add(score to SearchResult(summary = entry, snippet = finalSnippet, matchSource = matchSource))
    }
    return scored
        .sortedWith(compareByDescending<Pair<Int, SearchResult>> { it.first }.thenByDescending { it.second.summary.updatedAt })
        .take(50)
        .map { it.second }
}

private val HEX_64_REGEX = Regex("[a-fA-F0-9]{64}")

internal fun collectNoteAssetRefsFromModel(note: Note, out: MutableSet<String>) {
    fun collect(el: JsonElement) {
        when (el) {
            is JsonPrimitive -> {
                val s = el.contentOrNull ?: return
                if (s.length == 64) {
                    val low = s.lowercase()
                    if (ASSET_ID_REGEX.matches(low)) out.add(low)
                } else if (s.length > 64) {
                    HEX_64_REGEX.findAll(s).forEach { m -> out.add(m.value.lowercase()) }
                }
            }
            is JsonObject -> el.values.forEach(::collect)
            is JsonArray -> el.forEach(::collect)
        }
    }
    collect(note.content)
    for (aid in NoteBlockRegistry.extractAssetIds(note)) {
        val clean = aid.trim().lowercase()
        if (ASSET_ID_REGEX.matches(clean)) out.add(clean)
    }
    for (aid in note.syncMeta.ocrAssetIds) {
        val clean = aid.trim().lowercase()
        if (ASSET_ID_REGEX.matches(clean)) out.add(clean)
    }
}

internal fun collectNoteAndHistoryAssetRefs(
    noteIds: Collection<String>,
    notesDir: File,
    historyDir: File,
    key: ByteArray,
): Set<String> {
    if (noteIds.isEmpty()) return emptySet()
    val refs = HashSet<String>()
    for (nid in noteIds) {
        if (!SAFE_ID_REGEX.matches(nid)) continue
        val nFile = File(notesDir, "$nid.rn")
        if (nFile.isFile) {
            runCatching {
                VaultCrypto.decryptJson<Note>(nFile.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
            }.getOrNull()?.let { collectNoteAssetRefsFromModel(it, refs) }
        }
        val hDir = File(historyDir, nid)
        if (hDir.isDirectory) {
            hDir.listFiles { f -> f.isFile && f.extension.equals("rnh", ignoreCase = true) }?.forEach { hf ->
                runCatching {
                    VaultCrypto.decryptJson<NoteVersion>(
                        hf.readBytes(),
                        key,
                        VaultCrypto.KIND_HISTORY,
                        "hist:$nid:${hf.nameWithoutExtension}",
                    )
                }.getOrNull()?.let { collectNoteAssetRefsFromModel(it.note, refs) }
            }
        }
    }
    return refs
}

internal fun pruneUnreferencedAssetFiles(
    notesDir: File,
    historyDir: File,
    assetsDir: File,
    key: ByteArray,
    uncommittedGraceMs: Long = 0L,
    nowMs: Long = System.currentTimeMillis(),
    forceCandidateIds: Set<String> = emptySet(),
    onAssetRemoved: ((String) -> Unit)? = null,
): Int {
    val assetFiles = assetsDir.listFiles { f ->
        f.isFile && f.extension.equals("rna", ignoreCase = true) && ASSET_ID_REGEX.matches(f.nameWithoutExtension.lowercase())
    }.orEmpty()
    if (assetFiles.isEmpty()) return 0

    val knownIds = assetFiles.mapTo(HashSet()) { it.nameWithoutExtension.lowercase() }
    val referenced = HashSet<String>()

    fun collect(el: JsonElement) {
        when (el) {
            is JsonPrimitive -> {
                val s = el.contentOrNull ?: return
                if (s.length == 64) {
                    val low = s.lowercase()
                    if (low in knownIds) referenced.add(low)
                } else if (s.length > 64) {
                    HEX_64_REGEX.findAll(s).forEach { m ->
                        val low = m.value.lowercase()
                        if (low in knownIds) referenced.add(low)
                    }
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

    val noteFiles = notesDir.listFiles { f -> f.isFile && f.extension.equals("rn", ignoreCase = true) }.orEmpty()
    for (file in noteFiles) {
        val note = try {
            VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, file.nameWithoutExtension)
        } catch (_: VaultCorruptionException) {
            return 0
        }
        collect(note.content)
        collectSyncAssets(note.syncMeta)
    }

    val histDirs = historyDir.listFiles { f -> f.isDirectory && SAFE_ID_REGEX.matches(f.name) }.orEmpty()
    for (dir in histDirs) {
        val histFiles = dir.listFiles { f -> f.isFile && f.extension.equals("rnh", ignoreCase = true) }.orEmpty()
        for (file in histFiles) {
            val ver = try {
                VaultCrypto.decryptJson<NoteVersion>(
                    file.readBytes(),
                    key,
                    VaultCrypto.KIND_HISTORY,
                    "hist:${dir.name}:${file.nameWithoutExtension}",
                )
            } catch (_: VaultCorruptionException) {
                return 0
            }
            collect(ver.note.content)
            collectSyncAssets(ver.note.syncMeta)
        }
    }

    var removed = 0
    for (file in assetFiles) {
        val aid = file.nameWithoutExtension.lowercase()
        if (aid in referenced) continue
        if (uncommittedGraceMs > 0L && aid !in forceCandidateIds) {
            val ageMs = nowMs - file.lastModified()
            if (ageMs < uncommittedGraceMs) continue
        }
        if (file.delete()) {
            onAssetRemoved?.invoke(aid)
            removed++
        }
    }
    return removed
}

internal fun writeVaultBackupZip(
    dataDir: File,
    notesDir: File,
    assetsDir: File,
    historyDir: File,
    outputStream: OutputStream,
): Int {
    var count = 0
    val buf = ByteArray(16 * 1024)
    val zos = ZipOutputStream(outputStream)
    try {
        zos.setLevel(0) // Already encrypted/compressed envelopes
        fun addFile(file: File, arcName: String) {
            if (!file.isFile) return
            zos.putNextEntry(ZipEntry(arcName))
            val input = FileInputStream(file)
            try {
                var n = input.read(buf)
                while (n >= 0) {
                    if (n > 0) zos.write(buf, 0, n)
                    n = input.read(buf)
                }
            } finally {
                input.close()
            }
            zos.closeEntry()
            count++
        }
        for (rel in listOf("vault.json", "config.enc", "index.enc")) {
            addFile(File(dataDir, rel), rel)
        }
        val noteFiles = notesDir.listFiles { f -> f.isFile && f.extension == "rn" }?.sortedBy { it.name }.orEmpty()
        for (f in noteFiles) {
            addFile(f, "notes/${f.name}")
        }
        val assetFiles = assetsDir.listFiles { f -> f.isFile && f.extension == "rna" }?.sortedBy { it.name }.orEmpty()
        for (f in assetFiles) {
            addFile(f, "assets/${f.name}")
        }
        val histDirs = historyDir.listFiles { f -> f.isDirectory && SAFE_ID_REGEX.matches(f.name) }?.sortedBy { it.name }.orEmpty()
        for (d in histDirs) {
            val histFiles = d.listFiles { f -> f.isFile && f.extension == "rnh" }?.sortedBy { it.name }.orEmpty()
            for (f in histFiles) {
                addFile(f, "history/${d.name}/${f.name}")
            }
        }
    } finally {
        zos.close()
    }
    return count
}

internal data class StagedBackupDir(
    val stageDir: File,
    val relativePaths: List<String>,
) {
    fun cleanup() {
        runCatching { stageDir.deleteRecursively() }
    }
}

internal interface MigrationKeySealer {
    fun seal(plaintext: ByteArray): ByteArray?
    fun unseal(ciphertext: ByteArray): ByteArray?
    fun clearKey()
}

internal object AndroidKeyStoreMigrationSealer : MigrationKeySealer {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "com.yellowdking.runnote.sync_migration.v1"
    private const val GCM_TAG_BITS = 128

    override fun seal(plaintext: ByteArray): ByteArray? = try {
        val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val secretKey = (ks.getKey(KEY_ALIAS, null) as? javax.crypto.SecretKey) ?: run {
            val kgen = javax.crypto.KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE,
            )
            val spec = android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            kgen.init(spec)
            kgen.generateKey()
        }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        if (iv == null || iv.isEmpty() || iv.size > 64) {
            null
        } else {
            val ct = cipher.doFinal(plaintext)
            ByteBuffer.allocate(1 + iv.size + ct.size)
                .put(iv.size.toByte())
                .put(iv)
                .put(ct)
                .array()
        }
    } catch (_: Throwable) {
        null
    }

    override fun unseal(ciphertext: ByteArray): ByteArray? {
        return try {
            if (ciphertext.size < 1 + 12 + 16) return null
            val ivLen = ciphertext[0].toInt() and 0xFF
            if (ivLen !in 12..64 || ciphertext.size <= 1 + ivLen + 16) return null
            val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val secretKey = ks.getKey(KEY_ALIAS, null) as? javax.crypto.SecretKey ?: return null
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            val spec = javax.crypto.spec.GCMParameterSpec(GCM_TAG_BITS, ciphertext, 1, ivLen)
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey, spec)
            cipher.doFinal(ciphertext, 1 + ivLen, ciphertext.size - 1 - ivLen)
        } catch (_: Throwable) {
            null
        }
    }

    override fun clearKey() {
        try {
            val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Throwable) {
        }
    }
}

fun purgeTemporaryExportCache(cacheDir: File, maxAgeMs: Long = 0L): Int {
    val normRoot = runCatching { cacheDir.canonicalFile }.getOrNull() ?: return 0
    val nowMs = System.currentTimeMillis()
    var deleted = 0
    for (sub in listOf("exports", "shared_media")) {
        val dir = File(cacheDir, sub)
        if (!dir.isDirectory) continue
        val canDir = runCatching { dir.canonicalFile }.getOrNull() ?: continue
        if (canDir == normRoot || !canDir.path.startsWith(normRoot.path + File.separator)) continue
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (maxAgeMs <= 0L || (nowMs - f.lastModified()) >= maxAgeMs)) {
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
    }
    return deleted
}

internal fun sweepStaleVaultTempFiles(dataDir: File) {
    runCatching {
        dataDir.listFiles()?.forEach { child ->
            val name = child.name
            if (name.startsWith(".restore_stage_") && child.isDirectory) {
                runCatching { child.deleteRecursively() }
            } else if (name.startsWith(".") && name.endsWith(".tmp") && child.isFile) {
                runCatching { child.delete() }
            }
        }
        for (sub in listOf("notes", "assets", "history", "backups")) {
            File(dataDir, sub).listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith(".") && f.name.endsWith(".tmp")) {
                    runCatching { f.delete() }
                } else if (sub == "history" && f.isDirectory) {
                    f.listFiles()?.forEach { hf ->
                        if (hf.isFile && hf.name.startsWith(".") && hf.name.endsWith(".tmp")) {
                            runCatching { hf.delete() }
                        }
                    }
                }
            }
        }
    }
}

internal fun scrubLocalKeyBackupArchives(backupsDir: File) {
    if (!backupsDir.isDirectory) return
    backupsDir.listFiles { f -> f.isFile && f.name.endsWith(".rnbak") }?.forEach { rnbak ->
        val hasLocalKey = runCatching {
            FileInputStream(rnbak).use { fis ->
                ZipInputStream(fis).use { zis ->
                    var found = false
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name == "vault.json") {
                            val txt = zis.readBytes().toString(Charsets.UTF_8)
                            if ("\"localKey\"" in txt) {
                                found = true
                            }
                            break
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                    found
                }
            }
        }.getOrDefault(false)
        if (hasLocalKey) {
            runCatching { rnbak.delete() }
        }
    }
}

internal fun prunePreRestoreBackups(backupsDir: File, keep: Int = 2) {
    val files = backupsDir.listFiles { f ->
        f.isFile && f.name.startsWith("pre_restore_") && f.name.endsWith(".rnbak")
    }?.sortedByDescending { it.name } ?: return
    files.drop(keep.coerceAtLeast(0)).forEach { runCatching { it.delete() } }
}

internal fun stageAndValidateBackupZipToDisk(
    dataDir: File,
    inputStream: InputStream,
    maxEntryBytes: Long = 128L * 1024L * 1024L,
    maxTotalBytes: Long = 2L * 1024L * 1024L * 1024L,
    maxEntryCount: Int = 50_000,
): StagedBackupDir {
    dataDir.mkdirs()
    val token = UUID.randomUUID().toString().replace("-", "").take(12)
    val stageDir = File(dataDir, ".restore_stage_$token")
    if (!stageDir.mkdirs() && !stageDir.isDirectory) {
        throw VaultCorruptionException("无法创建恢复暂存目录")
    }
    val stageCanonical = stageDir.canonicalFile.toPath()
    val stagedRelPaths = LinkedHashSet<String>()

    try {
        var totalBytes = 0L
        var entryCount = 0
        val buf = ByteArray(16_384)
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (!entry.isDirectory) {
                    entryCount++
                    if (entryCount > maxEntryCount) {
                        throw VaultCorruptionException("备份包条目数量超出安全上限")
                    }
                    if ("\\" in name || ":" in name || name.startsWith("/") || ".." in name.split("/")) {
                        throw VaultCorruptionException("备份包包含非法路径")
                    }
                    val parts = name.split("/")
                    val normalizedRel: String? = when {
                        name in setOf("vault.json", "config.enc", "index.enc") -> name
                        parts.size == 2 && parts[0] == "notes" && parts[1].endsWith(".rn") -> {
                            val stem = parts[1].removeSuffix(".rn")
                            if (SAFE_ID_REGEX.matches(stem)) "notes/$stem.rn" else null
                        }
                        parts.size == 2 && parts[0] == "assets" && parts[1].endsWith(".rna") -> {
                            val stem = parts[1].removeSuffix(".rna").lowercase()
                            if (ASSET_ID_REGEX.matches(stem)) "assets/$stem.rna" else null
                        }
                        parts.size == 3 && parts[0] == "history" && SAFE_ID_REGEX.matches(parts[1]) && parts[2].endsWith(".rnh") -> {
                            val vStem = parts[2].removeSuffix(".rnh")
                            if (SAFE_ID_REGEX.matches(vStem)) "history/${parts[1]}/$vStem.rnh" else null
                        }
                        else -> null
                    }
                    if (normalizedRel != null) {
                        val dstFile = File(stageDir, normalizedRel)
                        val dstCanonical = dstFile.canonicalFile.toPath()
                        if (!dstCanonical.startsWith(stageCanonical)) {
                            throw VaultCorruptionException("备份包包含越界路径")
                        }
                        dstFile.parentFile?.mkdirs()
                        var entryBytes = 0L
                        FileOutputStream(dstFile).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n < 0) break
                                if (n > 0) {
                                    entryBytes += n.toLong()
                                    totalBytes += n.toLong()
                                    if (entryBytes > maxEntryBytes || totalBytes > maxTotalBytes) {
                                        throw VaultCorruptionException("备份包体积超出安全上限")
                                    }
                                    fos.write(buf, 0, n)
                                }
                            }
                            fos.fd.sync()
                        }
                        stagedRelPaths.add(normalizedRel)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val vaultFile = File(stageDir, "vault.json")
        if (!vaultFile.isFile || "vault.json" !in stagedRelPaths) {
            throw VaultCorruptionException("无效的备份包（缺少 vault.json）")
        }
        if (vaultFile.length() > 1024L * 1024L) {
            throw VaultCorruptionException("备份包清单结构无效")
        }
        try {
            val mf = RunNoteJson.decodeFromString<VaultManifest>(vaultFile.readText(Charsets.UTF_8))
            if (mf.vaultId.isBlank() || mf.wrappedDek.ciphertext.isBlank()) {
                throw VaultCorruptionException("备份包清单结构无效")
            }
        } catch (e: VaultCorruptionException) {
            throw e
        } catch (e: Exception) {
            throw VaultCorruptionException("备份包清单结构无效", e)
        }
        return StagedBackupDir(stageDir = stageDir, relativePaths = stagedRelPaths.toList())
    } catch (t: Throwable) {
        runCatching { stageDir.deleteRecursively() }
        if (t is VaultCorruptionException) throw t
        if (t is Exception) throw VaultCorruptionException("备份文件已损坏或格式无效", t)
        throw t
    }
}

internal fun listNoteHistorySummaries(noteId: String, historyDirForNote: File, key: ByteArray): List<NoteVersionSummary> {
    val files = historyDirForNote.listFiles { f -> f.isFile && f.extension == "rnh" }
        ?.sortedByDescending { it.name }
        ?: return emptyList()
    return files.mapNotNull { file ->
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

internal fun encodeEncryptedAssetFileIfMissing(
    assetsDir: File,
    rawBytes: ByteArray,
    mime: String,
    key: ByteArray,
): Pair<String, String> {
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
    return assetId to cleanMime
}

internal fun decodeEncryptedAssetFile(assetsDir: File, assetId: String, key: ByteArray): Pair<ByteArray, String> {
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
    return raw to meta.mime.ifBlank { "image/png" }
}

internal fun normalizeIncomingTextContent(ntype: String, orig: JsonObject): JsonObject {
    if (ntype != "text") return orig
    val cleaned = sanitizeTextNoteContent(orig)
    val htmlVal = cleaned["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val mdVal = cleaned["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
    return buildJsonObject {
        for ((k, v) in cleaned) put(k, v)
        if (htmlVal.isBlank() && mdVal.isNotBlank()) {
            put("html", markdownToHtml(mdVal))
        } else if (htmlVal.isBlank()) {
            put("html", "<p></p>")
        }
        if (mdVal.isBlank() && htmlVal.isNotBlank()) {
            put("markdown", htmlToMarkdown(htmlVal))
        }
        if ("embeds" !in cleaned) {
            put("embeds", buildJsonArray {})
        }
    }
}

internal fun rewriteNoteContentAssetId(
    content: JsonObject,
    oldAssetId: String,
    newAssetId: String,
    newMime: String,
): JsonObject {
    if (oldAssetId == newAssetId) return content
    val cleaned = sanitizeTextNoteContent(content)
    val oldMdVal = cleaned["markdown"]?.jsonPrimitive?.contentOrNull
    val oldHtmlVal = cleaned["html"]?.jsonPrimitive?.contentOrNull
    val nextMd = oldMdVal?.replace(
        Regex("asset://${Regex.escape(oldAssetId)}", RegexOption.IGNORE_CASE),
        "asset://$newAssetId",
    )
    val nextHtml = oldHtmlVal
        ?.replace(Regex("asset://${Regex.escape(oldAssetId)}", RegexOption.IGNORE_CASE), "asset://$newAssetId")
        ?.replace(Regex("data-asset-id=([\"'])${Regex.escape(oldAssetId)}\\1", RegexOption.IGNORE_CASE), "data-asset-id=$1$newAssetId$1")
        ?: if (nextMd != null) markdownToHtml(nextMd) else null

    val oldEmbeds = cleaned["embeds"] as? JsonArray
    val nextEmbeds = buildJsonArray {
        if (oldEmbeds != null) {
            for (el in oldEmbeds) {
                val obj = el as? JsonObject ?: continue
                val curId = obj["assetId"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                val curSnapId = obj["snapshotAssetId"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                if (curId == oldAssetId || curSnapId == oldAssetId) {
                    add(buildJsonObject {
                        for ((k, v) in obj) put(k, v)
                        if (curId == oldAssetId) put("assetId", newAssetId)
                        if (curSnapId == oldAssetId) put("snapshotAssetId", newAssetId)
                        if ("mime" in obj) put("mime", newMime)
                    })
                } else {
                    add(obj)
                }
            }
        }
    }

    return buildJsonObject {
        for ((k, v) in cleaned) put(k, v)
        if (nextMd != null) put("markdown", nextMd)
        if (nextHtml != null) put("html", nextHtml)
        put("embeds", nextEmbeds)
    }
}

internal fun loadSortedNotesForIndexRebuild(notesDir: File, key: ByteArray): List<Note> {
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
    return loaded
}

internal fun parseIsoEpochSeconds(iso: String?): Long? {
    val raw = iso?.trim().orEmpty()
    if (raw.isEmpty()) return null
    return runCatching { Instant.parse(raw).epochSecond }
        .recoverCatching { OffsetDateTime.parse(raw).toInstant().epochSecond }
        .getOrNull()
}

internal fun parseIsoEpochMillis(iso: String?): Long? {
    val raw = iso?.trim().orEmpty()
    if (raw.isEmpty()) return null
    return runCatching { Instant.parse(raw).toEpochMilli() }
        .recoverCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        .getOrNull()
}

private fun formatEpochUtcIso(epochSec: Long): String {
    return DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC).format(Instant.ofEpochSecond(epochSec))
}

internal fun purgeExpiredTrashEntries(
    notesDir: File,
    historyDir: File,
    index: MutableMap<String, NoteSummary>,
    lastSnapshotMeta: MutableMap<String, Pair<Long, String>>,
    key: ByteArray,
    retentionDays: Int = 30,
    nowSec: Long = Instant.now().epochSecond,
): Triple<Int, Boolean, Set<String>> {
    if (retentionDays <= 0 || nowSec < 1_700_000_000L) return Triple(0, false, emptySet())
    val thresholdSec = retentionDays.toLong() * 86_400L
    val fallbackIso = formatEpochUtcIso(nowSec)
    var purgedCount = 0
    var mutatedIndex = false
    val evictedAssetIds = HashSet<String>()

    for (entry in index.values.filter { it.trashed }.toList()) {
        val trashedEpoch = parseIsoEpochSeconds(entry.trashedAt)
        if (trashedEpoch == null) {
            // Legacy trashed note missing trashedAt: stamp fallback nowIso and start 30-day grace period
            val noteFile = File(notesDir, "${entry.id}.rn")
            if (noteFile.isFile) {
                runCatching {
                    val note = VaultCrypto.decryptJson<Note>(noteFile.readBytes(), key, VaultCrypto.KIND_NOTE, entry.id)
                    if (note.trashed && note.trashedAt.isNullOrBlank()) {
                        val stamped = note.copy(trashedAt = fallbackIso)
                        VaultCrypto.atomicWriteBytes(
                            noteFile,
                            VaultCrypto.encryptJson(stamped, key, VaultCrypto.KIND_NOTE, entry.id),
                        )
                    }
                }
            }
            index[entry.id] = entry.copy(trashedAt = fallbackIso)
            mutatedIndex = true
            continue
        }

        val elapsed = nowSec - trashedEpoch
        if (elapsed <= 0L) continue // Clock rollback protection
        if (elapsed >= thresholdSec) {
            evictedAssetIds.addAll(collectNoteAndHistoryAssetRefs(listOf(entry.id), notesDir, historyDir, key))
            File(notesDir, "${entry.id}.rn").delete()
            File(historyDir, entry.id).deleteRecursively()
            lastSnapshotMeta.remove(entry.id)
            index.remove(entry.id)
            purgedCount++
            mutatedIndex = true
        }
    }
    return Triple(purgedCount, mutatedIndex, evictedAssetIds)
}

internal fun updatePeerLabelInVaultNotes(
    notesDir: File,
    index: MutableMap<String, NoteSummary>,
    key: ByteArray,
    peerId: String,
    newLabel: String,
    newPlatform: String = "",
): Int {
    val cleanPeerId = peerId.trim()
    val cleanLabel = newLabel.trim().take(64)
    if (cleanPeerId.isEmpty() || cleanLabel.isEmpty()) return 0
    var updated = 0

    for (nid in index.keys.toList()) {
        val summary = index[nid] ?: continue
        val file = File(notesDir, "$nid.rn")
        if (!file.isFile) continue
        val note = runCatching {
            VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
        }.getOrNull() ?: continue

        val sm = normalizeSyncMeta(note.syncMeta, note)
        val matchedKey = sm.peers.keys.firstOrNull { it.equals(cleanPeerId, ignoreCase = true) } ?: continue
        val prevPeer = sm.peers[matchedKey] ?: continue
        val effPlat = newPlatform.trim().ifEmpty { prevPeer.platform }
        if (prevPeer.label == cleanLabel && prevPeer.platform == effPlat) continue

        val updatedPeers = LinkedHashMap(sm.peers)
        updatedPeers[matchedKey] = prevPeer.copy(label = cleanLabel, platform = effPlat)
        val prevOcr = summary.ocrText.ifEmpty { sm.ocrText }.take(4000)
        val updatedNote = note.copy(syncMeta = sm.copy(peers = updatedPeers, ocrText = prevOcr))
        VaultCrypto.atomicWriteBytes(file, VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, nid))
        index[nid] = makeNoteSummary(updatedNote, prevOcrText = prevOcr)
        updated++
    }
    return updated
}

internal fun clearPeerAutoPushInVaultNotes(
    notesDir: File,
    index: MutableMap<String, NoteSummary>,
    key: ByteArray,
    peerId: String,
): Int {
    val cleanPeerId = peerId.trim()
    if (cleanPeerId.isEmpty()) return 0
    var updated = 0

    for (nid in index.keys.toList()) {
        val summary = index[nid] ?: continue
        val file = File(notesDir, "$nid.rn")
        if (!file.isFile) continue
        val note = runCatching {
            VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
        }.getOrNull() ?: continue

        val sm = normalizeSyncMeta(note.syncMeta, note)
        val matchedKey = sm.peers.keys.firstOrNull { it.equals(cleanPeerId, ignoreCase = true) } ?: continue
        val prevPeer = sm.peers[matchedKey] ?: continue
        if (!prevPeer.autoPush && prevPeer.syncedAssetIds.isEmpty()) continue

        val updatedPeers = LinkedHashMap(sm.peers)
        updatedPeers[matchedKey] = prevPeer.copy(autoPush = false, syncedAssetIds = emptyList())
        val prevOcr = summary.ocrText.ifEmpty { sm.ocrText }.take(4000)
        val updatedNote = note.copy(syncMeta = sm.copy(peers = updatedPeers, ocrText = prevOcr))
        VaultCrypto.atomicWriteBytes(file, VaultCrypto.encryptJson(updatedNote, key, VaultCrypto.KIND_NOTE, nid))
        index[nid] = makeNoteSummary(updatedNote, prevOcrText = prevOcr)
        updated++
    }
    return updated
}

internal fun maxPeerSyncEpochInVaultNotes(
    notesDir: File,
    index: Map<String, NoteSummary>,
    key: ByteArray,
    peerId: String,
): Long {
    val cleanPeerId = peerId.trim()
    if (cleanPeerId.isEmpty()) return 0L
    var maxEpoch = 0L

    for ((nid, summary) in index) {
        for (sp in summary.syncedPeers) {
            if (sp.deviceId.equals(cleanPeerId, ignoreCase = true)) {
                val ts = parseIsoEpochSeconds(sp.lastSyncedAt) ?: 0L
                if (ts > maxEpoch) maxEpoch = ts
            }
        }
        if (summary.syncedPeers.none { it.deviceId.equals(cleanPeerId, ignoreCase = true) }) continue
        val file = File(notesDir, "$nid.rn")
        if (!file.isFile) continue
        val note = runCatching {
            VaultCrypto.decryptJson<Note>(file.readBytes(), key, VaultCrypto.KIND_NOTE, nid)
        }.getOrNull() ?: continue
        for ((k, p) in note.syncMeta.peers) {
            if (k.equals(cleanPeerId, ignoreCase = true)) {
                val ts = parseIsoEpochSeconds(p.lastSyncedAt) ?: 0L
                if (ts > maxEpoch) maxEpoch = ts
            }
        }
    }
    return maxEpoch
}

internal fun mergeIncomingSyncNoteInternal(
    notesDir: File,
    index: MutableMap<String, NoteSummary>,
    key: ByteArray,
    incomingNote: Note,
    senderId: String,
    senderLabel: String,
    senderPlatform: String,
    incomingRev: Int,
    incomingContentHash: String,
    incomingBaseHash: String,
    incomingOcrText: String,
    incomingOcrAssetIds: List<String>,
    incomingSyncedAssetIds: List<String> = emptyList(),
    recordPeer: Boolean = true,
    createNoteInternalFn: (Note, String, Boolean) -> Note,
    getNoteFn: (String) -> Note,
    writeHistorySnapshotFn: (Note, String) -> Unit,
    updateNoteOcrTextFn: (String, String) -> Unit,
    recordNoteSyncedFn: (String, String, String, String, String, String, Int, List<String>) -> NoteSummary,
    persistIndexFn: () -> Unit,
): IncomingMergeResult {
    val ntype = if (incomingNote.type in VALID_NOTE_TYPES) incomingNote.type else "text"
    val normContent = normalizeIncomingTextContent(ntype, incomingNote.content)

    val cleanId = if (incomingNote.id.isNotBlank() && SAFE_ID_REGEX.matches(incomingNote.id)) {
        incomingNote.id
    } else {
        UUID.randomUUID().toString()
    }
    val incLock = NotePrivacyLockEngine.normalizeNoteLock(incomingNote.noteLock)
    val inc = incomingNote.copy(id = cleanId, type = ntype, content = normContent, noteLock = incLock)
    val incNormHash = computeNoteContentHash(inc)
    val incHash = incomingContentHash.ifBlank { incNormHash }
    val incBase = incomingBaseHash.trim()
    val incRev = incomingRev.coerceAtLeast(inc.syncMeta.rev).coerceAtLeast(1)
    val incOcrText = incomingOcrText.trim().ifEmpty { inc.syncMeta.ocrText.trim() }.take(4000)
    val incOcrAids = (incomingOcrAssetIds + inc.syncMeta.ocrAssetIds)
        .map { it.trim().lowercase() }
        .filter { ASSET_ID_REGEX.matches(it) }
        .distinct()
    val cleanSyncedAids = incomingSyncedAssetIds
        .map { it.trim().lowercase() }
        .filter { ASSET_ID_REGEX.matches(it) }
        .distinct()
    val peerKey = senderId.trim().ifEmpty { "peer:${senderLabel.ifBlank { "unknown" }}" }
    val noteFile = File(notesDir, "$cleanId.rn")

    if (!noteFile.isFile) {
        val created = createNoteInternalFn(inc.copy(sortOrder = Double.NaN), incOcrText, false)
        val savedHash = computeNoteContentHash(created)
        val peerRec = SyncPeerInfo(
            label = senderLabel.ifBlank { "已配对设备" },
            platform = senderPlatform,
            lastSyncedRev = incRev,
            lastSyncedHash = savedHash,
            peerLastHash = incHash,
            lastSyncedAt = utcNowIso(),
            autoPush = false,
            syncedAssetIds = cleanSyncedAids,
        )
        val finalNote = created.copy(
            syncMeta = SyncMeta(
                rev = incRev,
                contentHash = savedHash,
                baseHash = savedHash,
                lastModifiedBy = if (recordPeer) peerKey else "",
                ocrAssetIds = incOcrAids,
                peers = if (recordPeer) mapOf(peerKey to peerRec) else emptyMap(),
                ocrText = incOcrText,
            )
        )
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(finalNote, key, VaultCrypto.KIND_NOTE, cleanId))
        val summary = makeNoteSummary(finalNote, prevOcrText = incOcrText)
        index[cleanId] = summary
        persistIndexFn()
        return IncomingMergeResult(action = "created", note = finalNote, summary = summary)
    }

    val localNote = getNoteFn(cleanId)
    val localLock = NotePrivacyLockEngine.normalizeNoteLock(localNote.noteLock)
    val lockChanged = incLock != localLock
    val localSync = normalizeSyncMeta(localNote.syncMeta, localNote)
    val localHash = computeNoteContentHash(localNote)
    val prevPeer = localSync.peers[peerKey]
    val lastSyncedHash = prevPeer?.lastSyncedHash?.ifBlank { null } ?: localSync.baseHash
    val peerLastHash = prevPeer?.peerLastHash.orEmpty()

    // Owner-authoritative direct overwrite for Shared Space notes (single writer -> ZERO conflict copies!)
    val incomingSpaceId = inc.notebookId?.trim()?.lowercase()?.takeIf { it.startsWith("space_") }
    if (incomingSpaceId != null) {
        val incOwner = inc.spaceOwnerId.trim().lowercase().ifBlank { senderId.trim().lowercase() }
        val localOwner = localNote.spaceOwnerId.trim().lowercase()
        if (localOwner.isNotEmpty() && incOwner.isNotEmpty() && localOwner != incOwner) {
            return IncomingMergeResult(
                action = "unchanged",
                note = localNote,
                summary = index[cleanId] ?: makeNoteSummary(localNote),
            )
        }
        val mergedNoteBase = localNote.copy(
            notebookId = incomingSpaceId,
            spaceOwnerId = incOwner.ifEmpty { localOwner },
            title = inc.title.trim().ifEmpty { localNote.title },
            tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            content = inc.content,
            noteLock = null,
            trashed = false,
            trashedAt = null,
            pinned = false,
            updatedAt = inc.updatedAt.ifBlank { utcNowIso() },
        )
        val savedHash = computeNoteContentHash(mergedNoteBase)
        val mergedRev = maxOf(localSync.rev, incRev)
        val prevOcr = (index[cleanId]?.ocrText?.ifEmpty { null } ?: localSync.ocrText).take(4000)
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
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(mergedNote, key, VaultCrypto.KIND_NOTE, cleanId))
        index[cleanId] = makeNoteSummary(mergedNote, prevOcrText = mergedOcr)
        persistIndexFn()
        val summary = if (recordPeer) {
            recordNoteSyncedFn(
                cleanId, peerKey, senderLabel, senderPlatform, savedHash, incHash, mergedRev, cleanSyncedAids,
            )
        } else {
            index.getValue(cleanId)
        }
        return IncomingMergeResult(action = "updated", note = getNoteFn(cleanId), summary = summary)
    }

    if (
        !lockChanged && (
            incHash == localHash ||
                incNormHash == localHash ||
                (peerLastHash.isNotEmpty() && incHash == peerLastHash && localHash == lastSyncedHash)
            )
    ) {
        val mergedAids = (localSync.ocrAssetIds + incOcrAids).distinct()
        val trashedChanged = inc.trashed != localNote.trashed
        val spaceNb = inc.notebookId?.takeIf { it.startsWith("space_") }
        val nbChanged = spaceNb != null && localNote.notebookId != spaceNb
        val resolvedTrashedAt = if (inc.trashed) {
            inc.trashedAt?.takeIf { it.isNotBlank() } ?: localNote.trashedAt?.takeIf { it.isNotBlank() } ?: utcNowIso()
        } else {
            null
        }
        val updated = if (trashedChanged || nbChanged) {
            localNote.copy(
                notebookId = spaceNb ?: localNote.notebookId,
                trashed = inc.trashed,
                trashedAt = resolvedTrashedAt,
                pinned = if (inc.trashed) false else localNote.pinned,
                updatedAt = inc.updatedAt.ifBlank { localNote.updatedAt },
                syncMeta = localSync.copy(ocrAssetIds = mergedAids),
            )
        } else {
            localNote.copy(syncMeta = localSync.copy(ocrAssetIds = mergedAids))
        }
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(updated, key, VaultCrypto.KIND_NOTE, cleanId))
        if (incOcrText.isNotEmpty()) updateNoteOcrTextFn(cleanId, incOcrText)
        val summary = if (recordPeer) {
            recordNoteSyncedFn(
                cleanId, peerKey, senderLabel, senderPlatform, localHash, incHash, maxOf(localSync.rev, incRev), cleanSyncedAids,
            )
        } else {
            val s = makeNoteSummary(updated, prevOcrText = incOcrText.ifEmpty { index[cleanId]?.ocrText.orEmpty() })
            index[cleanId] = s
            persistIndexFn()
            s
        }
        return IncomingMergeResult(
            action = if (trashedChanged || nbChanged) "updated" else "unchanged",
            note = getNoteFn(cleanId),
            summary = summary,
        )
    }

    val localCleanSinceSync = lastSyncedHash.isNotEmpty() && localHash == lastSyncedHash
    val knownCleanBases = setOf(localHash, lastSyncedHash, peerLastHash).filter { it.isNotEmpty() }.toSet()
    val incomingExtendsLocal = incBase.isNotEmpty() &&
        (incBase == localHash || (localCleanSinceSync && incBase in knownCleanBases))
    val isFastForward = incomingExtendsLocal || localCleanSinceSync || (incBase.isEmpty() && lastSyncedHash.isEmpty())

    if (isFastForward) {
        writeHistorySnapshotFn(localNote, "同步前")
        val resolvedTrashedAt = if (inc.trashed) {
            inc.trashedAt?.takeIf { it.isNotBlank() } ?: localNote.trashedAt?.takeIf { it.isNotBlank() } ?: utcNowIso()
        } else {
            null
        }
        val spaceNb = inc.notebookId?.takeIf { it.startsWith("space_") }
        val mergedNoteBase = localNote.copy(
            notebookId = spaceNb ?: localNote.notebookId,
            title = inc.title.trim().ifEmpty { localNote.title },
            tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            content = inc.content,
            noteLock = incLock,
            trashed = inc.trashed,
            trashedAt = resolvedTrashedAt,
            pinned = if (inc.trashed) false else localNote.pinned,
            updatedAt = inc.updatedAt.ifBlank { utcNowIso() },
        )
        val savedHash = computeNoteContentHash(mergedNoteBase)
        val mergedRev = maxOf(localSync.rev, incRev)
        val prevOcr = (index[cleanId]?.ocrText?.ifEmpty { null } ?: localSync.ocrText).take(4000)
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
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(mergedNote, key, VaultCrypto.KIND_NOTE, cleanId))
        index[cleanId] = makeNoteSummary(mergedNote, prevOcrText = mergedOcr)
        persistIndexFn()
        val summary = if (recordPeer) {
            recordNoteSyncedFn(
                cleanId, peerKey, senderLabel, senderPlatform, savedHash, incHash, mergedRev, cleanSyncedAids,
            )
        } else {
            index.getValue(cleanId)
        }
        return IncomingMergeResult(action = "updated", note = getNoteFn(cleanId), summary = summary)
    }

    writeHistorySnapshotFn(localNote, "冲突前")
    val incEpochMs = parseIsoEpochMillis(inc.updatedAt)
    val localEpochMs = parseIsoEpochMillis(localNote.updatedAt)
    val incomingWinsMain = if (incEpochMs != null && localEpochMs != null) {
        incEpochMs >= localEpochMs
    } else {
        inc.updatedAt >= localNote.updatedAt
    }
    val existingOcr = (index[cleanId]?.ocrText?.ifEmpty { null } ?: localSync.ocrText).take(4000)

    val conflictNbId = localNote.notebookId?.takeUnless { it.trim().lowercase().startsWith("space_") }
    fun hasDuplicateConflict(targetHash: String): Boolean =
        targetHash.isNotEmpty() && index.values.any { !it.trashed && it.conflictOf == cleanId && it.contentHash == targetHash }

    if (incomingWinsMain) {
        val conflictSummary = if (!hasDuplicateConflict(localHash)) {
            val copyNote = createNoteInternalFn(
                Note(
                    id = UUID.randomUUID().toString(),
                    type = localNote.type,
                    title = "${localNote.title}（冲突副本）",
                    notebookId = conflictNbId,
                    tags = localNote.tags,
                    pinned = false,
                    sortOrder = localNote.sortOrder + 1.0,
                    content = localNote.content,
                    conflictOf = cleanId,
                    noteLock = localLock,
                ),
                existingOcr,
                true,
            )
            index.getValue(copyNote.id)
        } else {
            null
        }

        val mainBase = localNote.copy(
            title = inc.title.trim().ifEmpty { localNote.title },
            tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            content = inc.content,
            noteLock = incLock,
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
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(mainNote, key, VaultCrypto.KIND_NOTE, cleanId))
        index[cleanId] = makeNoteSummary(mainNote, prevOcrText = mergedMainOcr)
        persistIndexFn()
        val mainSummary = if (recordPeer) {
            recordNoteSyncedFn(
                cleanId, peerKey, senderLabel, senderPlatform, savedHash, incHash, nextRev, cleanSyncedAids,
            )
        } else {
            index.getValue(cleanId)
        }
        return IncomingMergeResult(
            action = "conflict",
            note = getNoteFn(cleanId),
            summary = mainSummary,
            conflictCopy = conflictSummary,
        )
    }

    val conflictSummary = if (!hasDuplicateConflict(incNormHash)) {
        val copyNote = createNoteInternalFn(
            Note(
                id = UUID.randomUUID().toString(),
                type = inc.type,
                title = "${inc.title.trim().ifEmpty { localNote.title }}（冲突副本）",
                notebookId = conflictNbId,
                tags = inc.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                pinned = false,
                sortOrder = localNote.sortOrder + 1.0,
                content = inc.content,
                conflictOf = cleanId,
                noteLock = incLock,
            ),
            incOcrText,
            true,
        )
        index.getValue(copyNote.id)
    } else {
        null
    }
    val mainSummary = if (recordPeer) {
        recordNoteSyncedFn(
            cleanId, peerKey, senderLabel, senderPlatform, localHash, incHash, maxOf(localSync.rev, incRev), cleanSyncedAids,
        )
    } else {
        index.getValue(cleanId)
    }
    return IncomingMergeResult(
        action = "conflict",
        note = getNoteFn(cleanId),
        summary = mainSummary,
        conflictCopy = conflictSummary,
    )
}
