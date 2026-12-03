package com.yellowdking.runnote.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
