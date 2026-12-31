package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.data.IncomingMergeResult
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.computeNoteContentHash
import com.yellowdking.synctool.envelope.BlobInput
import com.yellowdking.synctool.envelope.ErrorCode
import com.yellowdking.synctool.envelope.ParcelInput
import com.yellowdking.synctool.envelope.ReceivedBlob
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SyncError
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class NoteBatchItemMeta(
    val noteId: String = "",
    val title: String = "未命名笔记",
    val noteType: String = "text",
    val rev: Int = 1,
    val contentHash: String = "",
    val localContentHash: String = "",
    val baseHash: String = "",
    val updatedAt: String = "",
    val allAssetIds: List<String> = emptyList(),
    val reusedAssetIds: List<String> = emptyList(),
    val ocrText: String = "",
    val ocrAssetIds: List<String> = emptyList(),
)

@Serializable
data class NoteBatchItem(
    val note: Note,
    val meta: NoteBatchItemMeta = NoteBatchItemMeta(),
)

@Serializable
data class NoteBatchDoc(
    val version: Int = 1,
    val reqId: String = "",
    val items: List<NoteBatchItem> = emptyList(),
    val assets: List<ParcelAssetMeta> = emptyList(),
)

internal data class BuiltNoteBatchChunk(
    val items: List<NoteBatchItem>,
    val assets: Map<String, Pair<ByteArray, String>>,
)

internal data class BuiltNoteBatchPlan(
    val chunks: List<BuiltNoteBatchChunk>,
    val skippedCount: Int,
    val allAssetIds: List<String>,
)

internal data class ImportedNoteBatch(
    val results: List<IncomingMergeResult>,
    val presentAssetIds: List<String>,
)

internal object PeerPullBatchCodec {
    const val MAX_BATCH_NOTES: Int = 10
    const val MAX_BATCH_BYTES: Long = 16L * 1024L * 1024L
    private val ASSET_HEX64_RE = Regex("^[a-f0-9]{64}$")

    fun buildNoteBatchPlan(
        noteIds: List<String>,
        noteLoader: (String) -> Pair<Note, String>?,
        assetLoader: (String) -> Pair<ByteArray, String>?,
        knownAssetIds: Set<String> = emptySet(),
    ): BuiltNoteBatchPlan {
        val knownSet = knownAssetIds.map { it.trim().lowercase() }.filter { ASSET_HEX64_RE.matches(it) }.toSet()
        val chunks = ArrayList<BuiltNoteBatchChunk>()
        var curItems = ArrayList<NoteBatchItem>()
        var curAssets = LinkedHashMap<String, Pair<ByteArray, String>>()
        var curBytes = 0L
        var skipped = 0
        val allAssets = LinkedHashSet<String>()

        for (nid in noteIds) {
            val loadedNote = runCatching { noteLoader(nid) }.getOrNull()
            if (loadedNote == null) {
                skipped++
                continue
            }
            val (note, ocrText) = loadedNote
            val exportNote = ParcelCodec.normalizeNoteForExport(note)
            val cleanAids = ParcelCodec.collectNoteAssetIds(exportNote)
                .map { it.trim().lowercase() }
                .filter { ASSET_HEX64_RE.matches(it) }
                .distinct()

            val reused = ArrayList<String>()
            val noteAssets = LinkedHashMap<String, Pair<ByteArray, String>>()
            var noteAssetBytes = 0L
            for (aid in cleanAids) {
                if (aid in knownSet || aid in curAssets) {
                    if (aid in knownSet) reused.add(aid)
                    continue
                }
                val assetPair = runCatching { assetLoader(aid) }.getOrNull() ?: continue
                noteAssets[aid] = assetPair
                noteAssetBytes += assetPair.first.size.toLong()
            }

            if (curItems.isNotEmpty() && (curItems.size >= MAX_BATCH_NOTES || (curBytes + noteAssetBytes) > MAX_BATCH_BYTES)) {
                chunks.add(BuiltNoteBatchChunk(items = curItems, assets = curAssets))
                curItems = ArrayList()
                curAssets = LinkedHashMap()
                curBytes = 0L
            }

            val isLocked = NotePrivacyLockEngine.normalizeNoteLock(exportNote.noteLock) != null
            val itemMeta = NoteBatchItemMeta(
                noteId = note.id,
                title = note.title.ifBlank { "未命名笔记" }.take(120),
                noteType = note.type.ifBlank { "text" },
                rev = note.syncMeta.rev.coerceAtLeast(1),
                contentHash = computeNoteContentHash(exportNote),
                localContentHash = computeNoteContentHash(note),
                baseHash = note.syncMeta.baseHash,
                updatedAt = note.updatedAt,
                allAssetIds = cleanAids,
                reusedAssetIds = reused,
                ocrText = if (isLocked) "" else ocrText.take(4000),
                ocrAssetIds = note.syncMeta.ocrAssetIds,
            )
            curItems.add(NoteBatchItem(note = exportNote, meta = itemMeta))
            for ((aid, pair) in noteAssets) {
                curAssets[aid] = pair
            }
            curBytes += noteAssetBytes
            allAssets.addAll(cleanAids)
        }

        if (curItems.isNotEmpty()) {
            chunks.add(BuiltNoteBatchChunk(items = curItems, assets = curAssets))
        }
        return BuiltNoteBatchPlan(
            chunks = chunks,
            skippedCount = skipped,
            allAssetIds = allAssets.toList(),
        )
    }

    fun encodeBatchParcel(
        reqId: String,
        chunk: BuiltNoteBatchChunk,
        batchIndex: Int,
        batchTotal: Int,
        sentCountAfter: Int,
        skippedCount: Int,
        isFinal: Boolean,
        respondedAtSec: Long = System.currentTimeMillis() / 1000L,
    ): ParcelInput {
        val assetMetas = ArrayList<ParcelAssetMeta>(chunk.assets.size)
        val assetBlobs = ArrayList<BlobInput>(chunk.assets.size)
        var aIdx = 0
        for ((aid, pair) in chunk.assets) {
            val rawBytes = pair.first
            val cleanMime = pair.second.substringBefore(';').trim().lowercase().ifBlank { "application/octet-stream" }
            val fname = "asset_${aIdx}_${aid.take(12)}${ParcelCodec.mimeToExt(cleanMime)}"
            aIdx++
            assetMetas.add(
                ParcelAssetMeta(
                    assetId = aid,
                    sha256 = aid,
                    mime = cleanMime,
                    fileName = fname,
                )
            )
            assetBlobs.add(
                BlobInput(
                    role = "asset",
                    name = fname,
                    mime = cleanMime,
                    opener = { ByteArrayInputStream(rawBytes) to rawBytes.size.toLong() },
                )
            )
        }

        val doc = NoteBatchDoc(
            version = 1,
            reqId = reqId,
            items = chunk.items,
            assets = assetMetas,
        )
        val batchBytes = RunNoteJson.encodeToString(doc).toByteArray(StandardCharsets.UTF_8)
        val blobs = ArrayList<BlobInput>(assetBlobs.size + 1)
        blobs.add(
            BlobInput(
                role = "batch",
                name = "batch.json",
                mime = "application/json",
                opener = { ByteArrayInputStream(batchBytes) to batchBytes.size.toLong() },
            )
        )
        blobs.addAll(assetBlobs)

        val inlinePayload = buildJsonObject {
            put("op", "note_batch")
            put("reqId", reqId)
            put("batchIndex", batchIndex)
            put("batchTotal", batchTotal)
            put("noteCount", chunk.items.size)
            put("sentCount", sentCountAfter)
            put("skippedCount", skippedCount)
            put("isFinal", isFinal)
            put("respondedAt", respondedAtSec)
        }

        return ParcelInput(
            appId = RelayConfig.SYNCTOOL_APP_ID,
            schema = RelayConfig.SYNCTOOL_PULL_SCHEMA,
            inlinePayload = inlinePayload,
            blobs = blobs,
        )
    }

    fun importNoteBatchParcel(
        vault: VaultManager,
        received: ReceivedParcel,
        senderIsPaired: Boolean = true,
    ): ImportedNoteBatch {
        var batchDoc: NoteBatchDoc? = null
        var consumedBatchBlob: ReceivedBlob? = null
        for (blob in received.blobs) {
            if (blob.safeName.endsWith(".json", ignoreCase = true)) {
                val raw = runCatching { blob.readBytesVerified(maxBytes = 24 * 1024 * 1024) }.getOrNull() ?: continue
                val parsed = runCatching {
                    RunNoteJson.decodeFromString(NoteBatchDoc.serializer(), String(raw, StandardCharsets.UTF_8))
                }.getOrNull()
                if (parsed != null) {
                    batchDoc = parsed
                    consumedBatchBlob = blob
                    break
                }
            }
        }
        val doc = batchDoc ?: return ImportedNoteBatch(emptyList(), emptyList())

        val mimeByName = LinkedHashMap<String, String>()
        for (am in doc.assets) {
            if (am.fileName.isNotBlank() && am.mime.isNotBlank()) {
                mimeByName[am.fileName] = am.mime
            }
        }
        for (bm in received.manifest.blobs) {
            if (bm.name.isNotBlank() && bm.mime.isNotBlank()) {
                mimeByName.putIfAbsent(bm.name, bm.mime)
            }
        }

        for (blob in received.blobs) {
            if (blob === consumedBatchBlob) continue
            val fname = blob.safeName
            val rawMime = mimeByName[fname] ?: blob.descriptor.mime.ifBlank { ParcelCodec.extToMime(fname) }
            val cleanMime = rawMime.substringBefore(';').trim().lowercase().ifBlank { "application/octet-stream" }
            val raw = runCatching { blob.readBytesVerified() }.getOrNull()
                ?: throw SyncError(ErrorCode.ERR_STORAGE_IO, rawMessage = "corrupt batch asset $fname")
            vault.saveAsset(raw, cleanMime)
        }

        val sender = received.manifest.sender
        val senderId = sender.deviceId.trim()
        val senderLabel = sender.label.ifBlank { "已配对设备" }.trim()
        val senderPlatform = sender.platform.orEmpty().trim()

        val imported = ArrayList<IncomingMergeResult>(doc.items.size)
        val allPresentAssets = LinkedHashSet<String>()

        for (entry in doc.items) {
            val baseNote = entry.note
            val meta = entry.meta
            val normalizedNote = if (baseNote.type == "text") {
                baseNote.copy(content = com.yellowdking.runnote.data.sanitizeTextNoteContent(baseNote.content))
            } else {
                baseNote
            }
            val candAids = (meta.allAssetIds + meta.reusedAssetIds + ParcelCodec.collectNoteAssetIds(normalizedNote))
                .map { it.trim().lowercase() }
                .filter { ASSET_HEX64_RE.matches(it) }
                .distinct()
            val presentAids = candAids.filter { vault.hasAsset(it) }
            allPresentAssets.addAll(presentAids)

            val merged = vault.applyIncomingSyncNote(
                incomingNote = normalizedNote,
                senderId = senderId,
                senderLabel = senderLabel,
                senderPlatform = senderPlatform,
                incomingRev = meta.rev.coerceAtLeast(1),
                incomingContentHash = meta.localContentHash.ifBlank { meta.contentHash },
                incomingBaseHash = meta.baseHash,
                incomingOcrText = meta.ocrText,
                incomingOcrAssetIds = meta.ocrAssetIds,
                incomingSyncedAssetIds = presentAids,
                recordPeer = senderIsPaired,
            )
            imported.add(merged)
        }

        return ImportedNoteBatch(
            results = imported,
            presentAssetIds = allPresentAssets.toList(),
        )
    }
}
