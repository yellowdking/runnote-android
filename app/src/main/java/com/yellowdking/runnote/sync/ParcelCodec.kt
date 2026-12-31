package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import com.yellowdking.runnote.data.IncomingMergeResult
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.computeNoteContentHash
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.synctool.envelope.BlobInput
import com.yellowdking.synctool.envelope.ErrorCode
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ParcelInput
import com.yellowdking.synctool.envelope.ReceivedBlob
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SyncError
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class ParcelAssetMeta(
    val assetId: String,
    val sha256: String,
    val mime: String = "application/octet-stream",
    val fileName: String = "",
)

@Serializable
data class NoteParcelInlineMeta(
    val schemaVersion: Int = 2,
    val format: Int = 2,
    val noteId: String = "",
    val title: String = "未命名笔记",
    val noteType: String = "text",
    val rev: Int = 1,
    val contentHash: String = "",
    val localContentHash: String = "",
    val baseHash: String = "",
    val sortOrder: Double = 0.0,
    val originDeviceId: String = "",
    val originPlatform: String = "android",
    val updatedAt: String = "",
    val assetCount: Int = 0,
    val assets: List<ParcelAssetMeta> = emptyList(),
    val allAssetIds: List<String> = emptyList(),
    val reusedAssetIds: List<String> = emptyList(),
    val incremental: Boolean = false,
    val ocrText: String = "",
    val ocrAssetIds: List<String> = emptyList(),
    val pullReqId: String = "",
)

data class EncodedNoteParcel(
    val parcelInput: ParcelInput,
    val inlineMeta: NoteParcelInlineMeta,
)

data class DecodedParcelAsset(
    val rawBytes: ByteArray,
    val mime: String,
    val fileName: String,
)

data class DecodedNoteParcel(
    val note: Note,
    val inlineMeta: NoteParcelInlineMeta,
    val assets: List<DecodedParcelAsset>,
)

data class IncomingNotePreview(
    val title: String,
    val noteType: String,
    val senderLabel: String,
)

object ParcelCodec {
    private val CONTROL_SCHEMAS = setOf(
        RelayConfig.SYNCTOOL_PROFILE_SCHEMA,
        "runnote.peer_meta.v1",
        "runnote.device.v1",
    )

    fun isProfileControlSchema(schema: String?): Boolean {
        val clean = schema?.trim()?.lowercase().orEmpty()
        return clean in CONTROL_SCHEMAS
    }

    fun isSpaceControlSchema(schema: String?): Boolean =
        schema?.trim()?.lowercase() == RelayConfig.SYNCTOOL_SPACE_SCHEMA

    fun isLegacyPullSchema(schema: String?): Boolean =
        schema?.trim()?.lowercase() == "runnote.pull.v1"

    fun encodeProfileUnpairParcel(
        deviceId: String,
        updatedAtSec: Long = System.currentTimeMillis() / 1000L,
    ): ParcelInput {
        val payload = buildJsonObject {
            put("op", "device_unpair")
            put("deviceId", deviceId.trim().lowercase())
            put("updatedAt", updatedAtSec)
        }
        return ParcelInput(
            appId = RelayConfig.SYNCTOOL_APP_ID,
            schema = RelayConfig.SYNCTOOL_PROFILE_SCHEMA,
            inlinePayload = payload,
            blobs = emptyList(),
        )
    }

    fun encodeProfileRenameParcel(
        deviceId: String,
        label: String,
        platform: String = "android",
        updatedAtSec: Long = System.currentTimeMillis() / 1000L,
    ): ParcelInput {
        val cleanLabel = label.trim().take(64)
        val payload = buildJsonObject {
            put("op", "device_rename")
            put("deviceId", deviceId.trim().lowercase())
            put("label", cleanLabel)
            put("platform", platform.trim().ifEmpty { "android" })
            put("updatedAt", updatedAtSec)
        }
        return ParcelInput(
            appId = RelayConfig.SYNCTOOL_APP_ID,
            schema = RelayConfig.SYNCTOOL_PROFILE_SCHEMA,
            inlinePayload = payload,
            blobs = emptyList(),
        )
    }

    fun extractIncomingPreview(manifest: Manifest, resolvedSenderLabel: String? = null): IncomingNotePreview {
        val inline = manifest.inlinePayload
        val title = inline?.get("title")?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null } ?: "同步笔记"
        val noteType = inline?.get("noteType")?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null } ?: "text"
        val sender = resolvedSenderLabel?.trim()?.ifEmpty { null }
            ?: manifest.sender.label.trim().ifEmpty { "对方设备" }
        return IncomingNotePreview(title = title, noteType = noteType, senderLabel = sender)
    }
    private val ASSET_ID_RE = Regex("^[a-f0-9]{64}$", RegexOption.IGNORE_CASE)
    private val HTML_ASSET_RE = Regex("""data-asset-id=["']([a-f0-9]{64})["']""", RegexOption.IGNORE_CASE)
    private val MD_ASSET_RE = Regex("""asset://([a-f0-9]{64})""", RegexOption.IGNORE_CASE)

    private val MIME_TO_EXT = mapOf(
        "image/png" to ".png",
        "image/jpeg" to ".jpg",
        "image/jpg" to ".jpg",
        "image/webp" to ".webp",
        "image/gif" to ".gif",
        "image/svg+xml" to ".svg",
        "application/pdf" to ".pdf",
        "audio/mp4" to ".m4a",
        "audio/x-m4a" to ".m4a",
        "audio/m4a" to ".m4a",
        "audio/aac" to ".aac",
        "audio/webm" to ".webm",
        "audio/ogg" to ".ogg",
        "audio/mpeg" to ".mp3",
        "audio/mp3" to ".mp3",
        "audio/wav" to ".wav",
        "audio/x-wav" to ".wav",
        "video/mp4" to ".mp4",
        "video/webm" to ".webm",
        "video/quicktime" to ".mov",
        "video/3gpp" to ".3gp",
        "video/x-matroska" to ".mkv",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to ".docx",
        "application/msword" to ".doc",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to ".xlsx",
        "application/vnd.ms-excel" to ".xls",
        "text/csv" to ".csv",
        "application/csv" to ".csv",
        "text/tab-separated-values" to ".tsv",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to ".pptx",
        "application/vnd.ms-powerpoint" to ".ppt",
        "text/plain" to ".txt",
        "text/markdown" to ".md",
        "application/rtf" to ".rtf",
    )

    private val EXT_TO_MIME = mapOf(
        ".png" to "image/png",
        ".jpg" to "image/jpeg",
        ".jpeg" to "image/jpeg",
        ".webp" to "image/webp",
        ".gif" to "image/gif",
        ".svg" to "image/svg+xml",
        ".pdf" to "application/pdf",
        ".m4a" to "audio/mp4",
        ".aac" to "audio/aac",
        ".webm" to "audio/webm",
        ".ogg" to "audio/ogg",
        ".mp3" to "audio/mpeg",
        ".wav" to "audio/wav",
        ".mp4" to "video/mp4",
        ".mov" to "video/quicktime",
        ".3gp" to "video/3gpp",
        ".mkv" to "video/x-matroska",
        ".docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ".doc" to "application/msword",
        ".xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        ".xls" to "application/vnd.ms-excel",
        ".csv" to "text/csv",
        ".tsv" to "text/tab-separated-values",
        ".pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        ".ppt" to "application/vnd.ms-powerpoint",
        ".txt" to "text/plain",
        ".md" to "text/markdown",
        ".rtf" to "application/rtf",
    )

    fun mimeToExt(mime: String?): String {
        val clean = mime?.trim()?.lowercase().orEmpty()
        return MIME_TO_EXT[clean] ?: ".bin"
    }

    fun extToMime(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot < 0) return "application/octet-stream"
        val ext = fileName.substring(dot).lowercase()
        return EXT_TO_MIME[ext] ?: "application/octet-stream"
    }

    fun collectNoteAssetIds(note: Note): List<String> {
        val found = LinkedHashSet<String>()
        for (aid in NoteBlockRegistry.extractAssetIds(note)) {
            if (ASSET_ID_RE.matches(aid)) {
                found.add(aid.lowercase())
            }
        }
        fun walk(el: Any?) {
            when (el) {
                is JsonObject -> el.values.forEach { walk(it) }
                is JsonArray -> el.forEach { walk(it) }
                is JsonPrimitive -> {
                    if (el.isString) {
                        val s = el.content
                        if (ASSET_ID_RE.matches(s)) {
                            found.add(s.lowercase())
                        } else {
                            HTML_ASSET_RE.findAll(s).forEach { found.add(it.groupValues[1].lowercase()) }
                            MD_ASSET_RE.findAll(s).forEach { found.add(it.groupValues[1].lowercase()) }
                        }
                    }
                }
            }
        }
        walk(note.content)
        return found.toList()
    }

    fun normalizeNoteForExport(note: Note): Note {
        val normContent = if (note.type == "text") {
            val orig = com.yellowdking.runnote.data.sanitizeTextNoteContent(note.content)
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
            note.content
        }
        return note.copy(
            schemaVersion = 2,
            content = normContent,
            noteLock = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock),
        )
    }

    private const val EAGER_INLINE_BLOB_CAP_BYTES = 256 * 1024

    fun encodeNoteParcel(
        vault: VaultManager,
        noteId: String,
        originDeviceId: String = "",
        knownAssetIds: Set<String> = emptySet(),
    ): EncodedNoteParcel {
        val note = vault.getNote(noteId)
        val isLocked = NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null
        val ocrText = if (isLocked) "" else runCatching { vault.getNoteOcrText(noteId) }.getOrDefault("")
        return encodeNoteParcel(
            note = note,
            ocrText = ocrText,
            originDeviceId = originDeviceId,
            assetMetaProbe = { aid -> vault.resolveExistingAssetMime(aid, note) },
            assetLoader = { aid -> runCatching { vault.getAssetBytes(aid) }.getOrNull() },
            knownAssetIds = knownAssetIds,
        )
    }

    fun encodeNoteParcel(
        note: Note,
        ocrText: String = "",
        originDeviceId: String = "",
        assetMetaProbe: ((String) -> String?)? = null,
        assetLoader: (String) -> Pair<ByteArray, String>? = { null },
        knownAssetIds: Set<String> = emptySet(),
        pullReqId: String = "",
    ): EncodedNoteParcel {
        val exportNote = normalizeNoteForExport(note)
        val noteJsonBytes = RunNoteJson.encodeToString(exportNote).toByteArray(StandardCharsets.UTF_8)

        val blobs = ArrayList<BlobInput>()
        blobs.add(
            BlobInput(
                role = "note",
                name = "note.json",
                mime = "application/json",
                opener = { ByteArrayInputStream(noteJsonBytes) to noteJsonBytes.size.toLong() },
            )
        )

        val normalizedKnown = if (knownAssetIds.isEmpty()) {
            emptySet()
        } else {
            knownAssetIds.map { it.trim().lowercase() }.filter { ASSET_ID_RE.matches(it) }.toSet()
        }

        val assetMetas = ArrayList<ParcelAssetMeta>()
        val allValidAssetIds = ArrayList<String>()
        val reusedList = ArrayList<String>()
        val assetIds = collectNoteAssetIds(exportNote)
        var blobIdx = 0
        for (aid in assetIds) {
            if (aid in normalizedKnown) {
                allValidAssetIds.add(aid)
                reusedList.add(aid)
                continue
            }
            val probedMime = assetMetaProbe?.let { probe -> runCatching { probe(aid) }.getOrNull() }
            val resolvedMime: String
            var smallInlineBytes: ByteArray? = null
            if (probedMime != null) {
                resolvedMime = probedMime.ifBlank { "application/octet-stream" }
            } else {
                val loaded = runCatching { assetLoader(aid) }.getOrNull() ?: continue
                resolvedMime = loaded.second.ifBlank { "application/octet-stream" }
                if (loaded.first.size <= EAGER_INLINE_BLOB_CAP_BYTES) {
                    smallInlineBytes = loaded.first
                }
            }
            allValidAssetIds.add(aid)
            val ext = mimeToExt(resolvedMime)
            val fname = "asset_${blobIdx}_${aid.take(12)}$ext"
            blobIdx++
            val capturedBytes = smallInlineBytes
            blobs.add(
                BlobInput(
                    role = "asset",
                    name = fname,
                    mime = resolvedMime,
                    opener = {
                        val bytes = capturedBytes
                            ?: runCatching { assetLoader(aid) }.getOrNull()?.first
                            ?: throw SyncError(ErrorCode.ERR_STORAGE_IO, rawMessage = "missing vault asset $aid")
                        ByteArrayInputStream(bytes) to bytes.size.toLong()
                    },
                )
            )
            assetMetas.add(
                ParcelAssetMeta(
                    assetId = aid,
                    sha256 = aid,
                    mime = resolvedMime,
                    fileName = fname,
                )
            )
        }

        val localHash = computeNoteContentHash(note)
        val contentHash = computeNoteContentHash(exportNote)
        val rev = note.syncMeta.rev.coerceAtLeast(1)

        val isLocked = NotePrivacyLockEngine.normalizeNoteLock(exportNote.noteLock) != null
        val inlineMeta = NoteParcelInlineMeta(
            schemaVersion = 2,
            format = 2,
            noteId = note.id,
            title = note.title.ifBlank { "未命名笔记" }.take(120),
            noteType = note.type.ifBlank { "text" },
            rev = rev,
            contentHash = contentHash,
            localContentHash = localHash,
            baseHash = note.syncMeta.baseHash,
            sortOrder = note.sortOrder,
            originDeviceId = originDeviceId,
            originPlatform = "android",
            updatedAt = note.updatedAt,
            assetCount = assetMetas.size,
            assets = assetMetas,
            allAssetIds = allValidAssetIds,
            reusedAssetIds = reusedList,
            incremental = reusedList.isNotEmpty(),
            ocrText = if (isLocked) "" else ocrText.take(4000),
            ocrAssetIds = note.syncMeta.ocrAssetIds,
            pullReqId = pullReqId.trim().take(64),
        )

        val inlineObj = RunNoteJson.parseToJsonElement(
            RunNoteJson.encodeToString(inlineMeta)
        ).jsonObject

        return EncodedNoteParcel(
            parcelInput = ParcelInput(
                appId = RelayConfig.SYNCTOOL_APP_ID,
                schema = RelayConfig.SYNCTOOL_SCHEMA,
                inlinePayload = inlineObj,
                blobs = blobs,
            ),
            inlineMeta = inlineMeta,
        )
    }

    private fun parseInlineMetaAndMimes(received: ReceivedParcel): Pair<NoteParcelInlineMeta, Map<String, String>> {
        val inlineObj = received.manifest.inlinePayload
        val inlineMeta = if (inlineObj != null) {
            runCatching {
                RunNoteJson.decodeFromString(
                    NoteParcelInlineMeta.serializer(),
                    RunNoteJson.encodeToString(JsonObject.serializer(), inlineObj),
                )
            }.getOrElse { NoteParcelInlineMeta() }
        } else {
            NoteParcelInlineMeta()
        }

        val mimeByName = LinkedHashMap<String, String>()
        for (am in inlineMeta.assets) {
            if (am.fileName.isNotBlank() && am.mime.isNotBlank()) {
                mimeByName[am.fileName] = am.mime
            }
        }
        for (bm in received.manifest.blobs) {
            if (bm.name.isNotBlank() && bm.mime.isNotBlank()) {
                mimeByName.putIfAbsent(bm.name, bm.mime)
            }
        }
        return inlineMeta to mimeByName
    }

    private fun fallbackNoteFromInline(inlineObj: JsonObject?, inlineMeta: NoteParcelInlineMeta): Note? {
        if (inlineObj == null) return null
        val inlineNoteEl = inlineObj["note"]
        if (inlineNoteEl is JsonObject) {
            return runCatching {
                RunNoteJson.decodeFromString(
                    Note.serializer(),
                    RunNoteJson.encodeToString(JsonObject.serializer(), inlineNoteEl),
                )
            }.getOrNull()
        }
        val textBody = inlineObj["text"]?.jsonPrimitive?.contentOrNull ?: return null
        val firstLine = textBody.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val title = inlineMeta.title.takeIf { it.isNotBlank() && it != "未命名笔记" }
            ?: firstLine.take(36).ifBlank { "同步笔记" }
        return Note(
            id = inlineMeta.noteId.ifBlank { UUID.randomUUID().toString() },
            type = "text",
            title = title,
            content = buildJsonObject {
                put("html", markdownToHtml(textBody))
                put("markdown", textBody)
                put("embeds", buildJsonArray {})
            },
        )
    }

    private fun isCandidateNoteJsonBlob(fname: String): Boolean =
        fname == "note.json" || (fname.startsWith("note_") && fname.endsWith(".json"))

    fun cleanupReceivedParcel(received: ReceivedParcel, rootTempDir: File? = null) {
        val parentDirs = LinkedHashSet<File>()
        val normRoot = runCatching { rootTempDir?.canonicalFile }.getOrNull()
        for (blob in received.blobs) {
            val f = blob.safeFile
            f.parentFile?.let { parentDirs.add(it) }
            runCatching { if (f.exists()) f.delete() }
        }
        for (dir in parentDirs) {
            runCatching {
                val canDir = dir.canonicalFile
                val safeUnderRoot = normRoot == null ||
                    (canDir != normRoot && canDir.path.startsWith(normRoot.path + File.separator))
                if (safeUnderRoot && dir.isDirectory && (dir.list()?.isEmpty() == true)) {
                    dir.delete()
                }
            }
        }
        val msgId = received.manifest.msgId
        if (normRoot != null && msgId.length == 32 && msgId.all { it in '0'..'9' || it in 'a'..'f' }) {
            val msgDir = File(normRoot, msgId)
            runCatching {
                val canMsg = msgDir.canonicalFile
                if (canMsg != normRoot && canMsg.path.startsWith(normRoot.path + File.separator) && msgDir.exists()) {
                    msgDir.deleteRecursively()
                }
            }
        }
    }

    fun decodeReceivedParcel(received: ReceivedParcel): DecodedNoteParcel? {
        if (isProfileControlSchema(received.manifest.schema)) return null
        val (inlineMeta, mimeByName) = parseInlineMetaAndMimes(received)

        var decodedNote: Note? = null
        val assets = ArrayList<DecodedParcelAsset>()

        for (blob in received.blobs) {
            val fname = blob.safeName
            val raw = blob.readBytesVerified()
            if (decodedNote == null && isCandidateNoteJsonBlob(fname)) {
                val parsed = runCatching {
                    RunNoteJson.decodeFromString(Note.serializer(), String(raw, StandardCharsets.UTF_8))
                }.getOrNull()
                if (parsed != null) {
                    decodedNote = parsed
                    continue
                }
            }
            val mime = mimeByName[fname] ?: blob.descriptor.mime.ifBlank { extToMime(fname) }
            assets.add(DecodedParcelAsset(rawBytes = raw, mime = mime, fileName = fname))
        }

        if (decodedNote == null) {
            decodedNote = fallbackNoteFromInline(received.manifest.inlinePayload, inlineMeta)
        }

        val finalNote = decodedNote ?: return null
        return DecodedNoteParcel(
            note = finalNote,
            inlineMeta = inlineMeta,
            assets = assets,
        )
    }

    fun importNoteParcel(
        vault: VaultManager,
        received: ReceivedParcel,
        deleteTempFiles: Boolean = false,
        rootTempDir: File? = null,
    ): IncomingMergeResult? = importReceivedParcel(
        vault = vault,
        received = received,
        deleteTempFiles = deleteTempFiles,
        rootTempDir = rootTempDir,
    )

    fun importReceivedParcel(
        vault: VaultManager,
        received: ReceivedParcel,
        deleteTempFiles: Boolean = false,
        rootTempDir: File? = null,
        senderIsPaired: Boolean = true,
        forceNotebookId: String? = null,
        forceTrashed: Boolean? = null,
        forceSpaceOwnerId: String? = null,
    ): IncomingMergeResult? {
        try {
            if (isProfileControlSchema(received.manifest.schema)) return null
            val (inlineMeta, mimeByName) = parseInlineMetaAndMimes(received)

            var decodedNote: Note? = null
            var consumedNoteBlob: ReceivedBlob? = null
            for (blob in received.blobs) {
                val fname = blob.safeName
                if (isCandidateNoteJsonBlob(fname)) {
                    val raw = blob.readBytesVerified(maxBytes = 16 * 1024 * 1024)
                    val parsed = runCatching {
                        RunNoteJson.decodeFromString(Note.serializer(), String(raw, StandardCharsets.UTF_8))
                    }.getOrNull()
                    if (parsed != null) {
                        decodedNote = parsed
                        consumedNoteBlob = blob
                        if (deleteTempFiles) {
                            runCatching { blob.safeFile.delete() }
                        }
                        break
                    }
                }
            }

            if (decodedNote == null) {
                decodedNote = fallbackNoteFromInline(received.manifest.inlinePayload, inlineMeta)
            }
            val baseNote = decodedNote ?: return null

            val savedAssets = LinkedHashMap<String, Pair<String, String>>()
            for (blob in received.blobs) {
                if (blob === consumedNoteBlob) continue
                val fname = blob.safeName
                val mime = mimeByName[fname] ?: blob.descriptor.mime.ifBlank { extToMime(fname) }
                val raw = blob.readBytesVerified()
                val (aid, resolvedMime) = vault.saveAsset(raw, mime)
                savedAssets[aid] = resolvedMime to fname
                if (deleteTempFiles) {
                    runCatching { blob.safeFile.delete() }
                }
            }

            val baseNormalized = if (baseNote.type == "text") {
                baseNote.copy(content = com.yellowdking.runnote.data.sanitizeTextNoteContent(baseNote.content))
            } else {
                baseNote
            }
            val normalizedNote = baseNormalized.copy(
                notebookId = forceNotebookId?.takeIf { it.isNotBlank() } ?: baseNormalized.notebookId,
                trashed = forceTrashed ?: baseNormalized.trashed,
                spaceOwnerId = forceSpaceOwnerId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: baseNormalized.spaceOwnerId,
            )

            val candidateAssetIds = if (inlineMeta.allAssetIds.isNotEmpty()) {
                inlineMeta.allAssetIds + inlineMeta.reusedAssetIds + collectNoteAssetIds(normalizedNote)
            } else {
                collectNoteAssetIds(normalizedNote) + inlineMeta.reusedAssetIds
            }
            val presentAssetIds = candidateAssetIds
                .map { it.trim().lowercase() }
                .filter { ASSET_ID_RE.matches(it) && vault.hasAsset(it) }
                .distinct()

            val sender = received.manifest.sender
            val senderId = sender.deviceId.ifBlank { inlineMeta.originDeviceId }.trim()
            val senderLabel = sender.label.ifBlank { "已配对设备" }.trim()
            val senderPlatform = sender.platform.orEmpty().ifBlank { inlineMeta.originPlatform }.trim()

            return vault.applyIncomingSyncNote(
                incomingNote = normalizedNote,
                senderId = senderId,
                senderLabel = senderLabel,
                senderPlatform = senderPlatform,
                incomingRev = inlineMeta.rev,
                incomingContentHash = inlineMeta.localContentHash.ifBlank { inlineMeta.contentHash },
                incomingBaseHash = inlineMeta.baseHash,
                incomingOcrText = inlineMeta.ocrText,
                incomingOcrAssetIds = inlineMeta.ocrAssetIds,
                incomingSyncedAssetIds = presentAssetIds,
                recordPeer = senderIsPaired,
            )
        } finally {
            if (deleteTempFiles) {
                cleanupReceivedParcel(received, rootTempDir)
            }
        }
    }
}
