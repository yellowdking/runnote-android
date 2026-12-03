package com.yellowdking.runnote.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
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
    return scored
        .sortedWith(compareByDescending<Pair<Int, SearchResult>> { it.first }.thenByDescending { it.second.summary.updatedAt })
        .take(50)
        .map { it.second }
}

internal fun pruneUnreferencedAssetFiles(
    notesDir: File,
    historyDir: File,
    assetsDir: File,
    key: ByteArray,
): Int {
    val assetFiles = assetsDir.listFiles { f ->
        f.isFile && f.extension == "rna" && ASSET_ID_REGEX.matches(f.nameWithoutExtension)
    }?.associateBy { it.nameWithoutExtension } ?: return 0
    if (assetFiles.isEmpty()) return 0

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
            return 0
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
                return 0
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

internal fun stageAndValidateBackupZip(
    dataDir: File,
    inputStream: InputStream,
): LinkedHashMap<String, ByteArray> {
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
                    val allowed = name in setOf("vault.json", "config.enc", "index.enc") ||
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
    return staged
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
    val htmlVal = orig["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val mdVal = orig["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
    return buildJsonObject {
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
}

internal fun rewriteNoteContentAssetId(
    content: JsonObject,
    oldAssetId: String,
    newAssetId: String,
    newMime: String,
): JsonObject {
    if (oldAssetId == newAssetId) return content
    val oldMdVal = content["markdown"]?.jsonPrimitive?.contentOrNull
    val oldHtmlVal = content["html"]?.jsonPrimitive?.contentOrNull
    val nextMd = oldMdVal?.replace(
        Regex("asset://${Regex.escape(oldAssetId)}", RegexOption.IGNORE_CASE),
        "asset://$newAssetId",
    )
    val nextHtml = oldHtmlVal
        ?.replace(Regex("asset://${Regex.escape(oldAssetId)}", RegexOption.IGNORE_CASE), "asset://$newAssetId")
        ?.replace(Regex("data-asset-id=([\"'])${Regex.escape(oldAssetId)}\\1", RegexOption.IGNORE_CASE), "data-asset-id=$1$newAssetId$1")
        ?: if (nextMd != null) markdownToHtml(nextMd) else null

    val oldEmbeds = content["embeds"] as? JsonArray
    val seenIds = HashSet<String>()
    val nextEmbeds = buildJsonArray {
        if (oldEmbeds != null) {
            for (el in oldEmbeds) {
                val obj = el as? JsonObject ?: continue
                val curId = obj["assetId"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: continue
                if (curId == oldAssetId) {
                    if (seenIds.add(newAssetId)) {
                        add(buildJsonObject {
                            for ((k, v) in obj) put(k, v)
                            put("assetId", newAssetId)
                            put("mime", newMime)
                        })
                    }
                } else if (seenIds.add(curId)) {
                    add(obj)
                }
            }
        }
        if (newAssetId !in seenIds) {
            add(buildJsonObject {
                put("assetId", newAssetId)
                put("mime", newMime)
                put("name", "image")
            })
        }
    }

    return buildJsonObject {
        for ((k, v) in content) put(k, v)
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
): Pair<Int, Boolean> {
    if (retentionDays <= 0 || nowSec < 1_700_000_000L) return 0 to false
    val thresholdSec = retentionDays.toLong() * 86_400L
    val fallbackIso = formatEpochUtcIso(nowSec)
    var purgedCount = 0
    var mutatedIndex = false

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
            File(notesDir, "${entry.id}.rn").delete()
            File(historyDir, entry.id).deleteRecursively()
            lastSnapshotMeta.remove(entry.id)
            index.remove(entry.id)
            purgedCount++
            mutatedIndex = true
        }
    }
    return purgedCount to mutatedIndex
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
        if (!prevPeer.autoPush) continue

        val updatedPeers = LinkedHashMap(sm.peers)
        updatedPeers[matchedKey] = prevPeer.copy(autoPush = false)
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
    createNoteInternalFn: (Note, String, Boolean) -> Note,
    getNoteFn: (String) -> Note,
    writeHistorySnapshotFn: (Note, String) -> Unit,
    updateNoteOcrTextFn: (String, String) -> Unit,
    recordNoteSyncedFn: (String, String, String, String, String, String, Int) -> NoteSummary,
    persistIndexFn: () -> Unit,
): IncomingMergeResult {
    val ntype = if (incomingNote.type in VALID_NOTE_TYPES) incomingNote.type else "text"
    val normContent = normalizeIncomingTextContent(ntype, incomingNote.content)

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
    val noteFile = File(notesDir, "$cleanId.rn")

    if (!noteFile.isFile) {
        val created = createNoteInternalFn(inc, incOcrText, false)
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
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(finalNote, key, VaultCrypto.KIND_NOTE, cleanId))
        val summary = makeNoteSummary(finalNote, prevOcrText = incOcrText)
        index[cleanId] = summary
        persistIndexFn()
        return IncomingMergeResult(action = "created", note = finalNote, summary = summary)
    }

    val localNote = getNoteFn(cleanId)
    val localSync = normalizeSyncMeta(localNote.syncMeta, localNote)
    val localHash = computeNoteContentHash(localNote)
    val prevPeer = localSync.peers[peerKey]
    val lastSyncedHash = prevPeer?.lastSyncedHash?.ifBlank { null } ?: localSync.baseHash
    val peerLastHash = prevPeer?.peerLastHash.orEmpty()

    if (
        incHash == localHash ||
        incNormHash == localHash ||
        (peerLastHash.isNotEmpty() && incHash == peerLastHash && localHash == lastSyncedHash)
    ) {
        val mergedAids = (localSync.ocrAssetIds + incOcrAids).distinct()
        val updated = localNote.copy(syncMeta = localSync.copy(ocrAssetIds = mergedAids))
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(updated, key, VaultCrypto.KIND_NOTE, cleanId))
        if (incOcrText.isNotEmpty()) updateNoteOcrTextFn(cleanId, incOcrText)
        val summary = recordNoteSyncedFn(
            cleanId, peerKey, senderLabel, senderPlatform, localHash, incHash, maxOf(localSync.rev, incRev),
        )
        return IncomingMergeResult(action = "unchanged", note = getNoteFn(cleanId), summary = summary)
    }

    val localCleanSinceSync = lastSyncedHash.isNotEmpty() && localHash == lastSyncedHash
    val knownCleanBases = setOf(localHash, lastSyncedHash, peerLastHash).filter { it.isNotEmpty() }.toSet()
    val incomingExtendsLocal = incBase.isNotEmpty() &&
        (incBase == localHash || (localCleanSinceSync && incBase in knownCleanBases))
    val isFastForward = incomingExtendsLocal || localCleanSinceSync || (incBase.isEmpty() && lastSyncedHash.isEmpty())

    if (isFastForward) {
        writeHistorySnapshotFn(localNote, "同步前")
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
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(mergedNote, key, VaultCrypto.KIND_NOTE, cleanId))
        index[cleanId] = makeNoteSummary(mergedNote, prevOcrText = mergedOcr)
        persistIndexFn()
        val summary = recordNoteSyncedFn(
            cleanId, peerKey, senderLabel, senderPlatform, savedHash, incHash, mergedRev,
        )
        return IncomingMergeResult(action = "updated", note = getNoteFn(cleanId), summary = summary)
    }

    writeHistorySnapshotFn(localNote, "冲突前")
    val incomingWinsMain = inc.updatedAt >= localNote.updatedAt
    val existingOcr = (index[cleanId]?.ocrText ?: localSync.ocrText).take(4000)

    if (incomingWinsMain) {
        val copyNote = createNoteInternalFn(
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
            existingOcr,
            true,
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
        VaultCrypto.atomicWriteBytes(noteFile, VaultCrypto.encryptJson(mainNote, key, VaultCrypto.KIND_NOTE, cleanId))
        index[cleanId] = makeNoteSummary(mainNote, prevOcrText = mergedMainOcr)
        persistIndexFn()
        val mainSummary = recordNoteSyncedFn(
            cleanId, peerKey, senderLabel, senderPlatform, savedHash, incHash, nextRev,
        )
        return IncomingMergeResult(
            action = "conflict",
            note = getNoteFn(cleanId),
            summary = mainSummary,
            conflictCopy = conflictSummary,
        )
    }

    val copyNote = createNoteInternalFn(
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
        incOcrText,
        true,
    )
    val conflictSummary = index.getValue(copyNote.id)
    val mainSummary = recordNoteSyncedFn(
        cleanId, peerKey, senderLabel, senderPlatform, incHash, incHash, incRev,
    )
    return IncomingMergeResult(
        action = "conflict",
        note = getNoteFn(cleanId),
        summary = mainSummary,
        conflictCopy = conflictSummary,
    )
}
