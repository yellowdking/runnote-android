package com.yellowdking.runnote.sync

import com.yellowdking.runnote.data.IncomingMergeResult
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.computeNoteContentHash
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.synctool.envelope.BlobInput
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ParcelInput
import com.yellowdking.synctool.envelope.ReceivedParcel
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
    val ocrText: String = "",
    val ocrAssetIds: List<String> = emptyList(),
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
    )

    private val EXT_TO_MIME = mapOf(
        ".png" to "image/png",
        ".jpg" to "image/jpeg",
        ".jpeg" to "image/jpeg",
        ".webp" to "image/webp",
        ".gif" to "image/gif",
        ".svg" to "image/svg+xml",
        ".pdf" to "application/pdf",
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
            val orig = note.content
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
        return note.copy(schemaVersion = 2, content = normContent)
    }

    fun encodeNoteParcel(
        note: Note,
        ocrText: String = "",
        originDeviceId: String = "",
        assetLoader: (String) -> Pair<ByteArray, String>? = { null },
    ): EncodedNoteParcel {
        val exportNote = normalizeNoteForExport(note)
        val noteJsonBytes = RunNoteJson.encodeToString(exportNote).toByteArray(StandardCharsets.UTF_8)

        val blobs = ArrayList<BlobInput>()
        blobs.add(
            BlobInput.fromBytes(
                bytes = noteJsonBytes,
                name = "note.json",
                role = "note",
                mime = "application/json",
            )
        )

        val assetMetas = ArrayList<ParcelAssetMeta>()
        val assetIds = collectNoteAssetIds(exportNote)
        for ((idx, aid) in assetIds.withIndex()) {
            val loaded = runCatching { assetLoader(aid) }.getOrNull() ?: continue
            val (rawBytes, mime) = loaded
            val ext = mimeToExt(mime)
            val fname = "asset_${idx}_${aid.take(12)}$ext"
            blobs.add(
                BlobInput.fromBytes(
                    bytes = rawBytes,
                    name = fname,
                    role = "asset",
                    mime = mime.ifBlank { "application/octet-stream" },
                )
            )
            assetMetas.add(
                ParcelAssetMeta(
                    assetId = aid,
                    sha256 = aid,
                    mime = mime.ifBlank { "application/octet-stream" },
                    fileName = fname,
                )
            )
        }

        val localHash = computeNoteContentHash(note)
        val contentHash = computeNoteContentHash(exportNote)
        val rev = note.syncMeta.rev.coerceAtLeast(1)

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
            ocrText = ocrText.take(4000),
            ocrAssetIds = note.syncMeta.ocrAssetIds,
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

    fun decodeReceivedParcel(received: ReceivedParcel): DecodedNoteParcel? {
        if (isProfileControlSchema(received.manifest.schema)) return null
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

        var decodedNote: Note? = null
        val assets = ArrayList<DecodedParcelAsset>()

        for (blob in received.blobs) {
            val fname = blob.safeName
            val raw = blob.readBytesVerified()
            if (decodedNote == null && (fname == "note.json" || (fname.startsWith("note_") && fname.endsWith(".json")))) {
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

        if (decodedNote == null && inlineObj != null) {
            val inlineNoteEl = inlineObj["note"]
            if (inlineNoteEl is JsonObject) {
                decodedNote = runCatching {
                    RunNoteJson.decodeFromString(
                        Note.serializer(),
                        RunNoteJson.encodeToString(JsonObject.serializer(), inlineNoteEl),
                    )
                }.getOrNull()
            } else {
                val textBody = inlineObj["text"]?.jsonPrimitive?.contentOrNull
                if (textBody != null) {
                    val firstLine = textBody.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                    val title = inlineMeta.title.takeIf { it.isNotBlank() && it != "未命名笔记" }
                        ?: firstLine.take(36).ifBlank { "同步笔记" }
                    decodedNote = Note(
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
            }
        }

        val finalNote = decodedNote ?: return null
        return DecodedNoteParcel(
            note = finalNote,
            inlineMeta = inlineMeta,
            assets = assets,
        )
    }

    fun importReceivedParcel(vault: VaultManager, received: ReceivedParcel): IncomingMergeResult? {
        val decoded = decodeReceivedParcel(received) ?: return null
        val savedAssets = LinkedHashMap<String, Pair<String, String>>()
        for (asset in decoded.assets) {
            val (aid, resolvedMime) = vault.saveAsset(asset.rawBytes, asset.mime)
            savedAssets[aid] = resolvedMime to asset.fileName
        }

        val normalizedNote = if (decoded.note.type == "text") {
            backfillTextEmbeds(decoded.note, savedAssets, decoded.inlineMeta.assets)
        } else {
            decoded.note
        }

        val sender = received.manifest.sender
        val senderId = sender.deviceId.ifBlank { decoded.inlineMeta.originDeviceId }.trim()
        val senderLabel = sender.label.ifBlank { "已配对设备" }.trim()
        val senderPlatform = sender.platform.orEmpty().ifBlank { decoded.inlineMeta.originPlatform }.trim()

        return vault.applyIncomingSyncNote(
            incomingNote = normalizedNote,
            senderId = senderId,
            senderLabel = senderLabel,
            senderPlatform = senderPlatform,
            incomingRev = decoded.inlineMeta.rev,
            incomingContentHash = decoded.inlineMeta.contentHash,
            incomingBaseHash = decoded.inlineMeta.baseHash,
            incomingOcrText = decoded.inlineMeta.ocrText,
            incomingOcrAssetIds = decoded.inlineMeta.ocrAssetIds,
        )
    }

    private fun backfillTextEmbeds(
        note: Note,
        savedAssets: Map<String, Pair<String, String>>,
        parcelAssets: List<ParcelAssetMeta>,
    ): Note {
        val referencedIds = collectNoteAssetIds(note)
        if (referencedIds.isEmpty()) return note

        val existingEmbeds = (note.content["embeds"] as? JsonArray)?.toMutableList() ?: mutableListOf()
        val existingIds = HashSet<String>()
        for (el in existingEmbeds) {
            val obj = el as? JsonObject ?: continue
            val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            if (aid.isNotEmpty()) existingIds.add(aid)
        }

        var changed = false
        for (aid in referencedIds) {
            if (aid in existingIds) continue
            val saved = savedAssets[aid]
            val meta = parcelAssets.firstOrNull { it.assetId.equals(aid, ignoreCase = true) }
            val mime = saved?.first ?: meta?.mime ?: "image/png"
            val name = meta?.fileName?.ifBlank { null } ?: saved?.second?.ifBlank { null } ?: "image"
            existingEmbeds.add(
                buildJsonObject {
                    put("assetId", aid)
                    put("mime", mime)
                    put("name", name)
                }
            )
            existingIds.add(aid)
            changed = true
        }
        if (!changed) return note

        val updatedContent = buildJsonObject {
            for ((k, v) in note.content) {
                if (k != "embeds") put(k, v)
            }
            put("embeds", buildJsonArray { existingEmbeds.forEach { add(it) } })
        }
        return note.copy(content = updatedContent)
    }
}
