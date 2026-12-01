package com.yellowdking.runnote.data

import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
