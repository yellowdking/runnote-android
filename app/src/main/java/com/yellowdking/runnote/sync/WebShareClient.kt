package com.yellowdking.runnote.sync

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.htmlToMarkdown
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
data class WebShareRecord(
    val id: String = "",
    val noteId: String = "",
    val title: String = "无标题",
    val url: String = "",
    val deleteToken: String = "",
    val createdAt: Long = 0L,
    val expiresAt: Long = 0L,
    val burnAfterRead: Boolean = false,
)

internal data class WebShareBlobUpload(
    val id: String,
    val mode: String,
    val mime: String,
    val name: String,
    val wireSize: Int,
    val tokenHash: String,
    val raw: ByteArray,
)

internal data class PackedWebShare(
    val manifest: JsonObject,
    val blobs: List<WebShareBlobUpload>,
)

internal object WebShareClient {
    val AAD_BYTES: ByteArray = "runnote.share.v2".toByteArray(StandardCharsets.US_ASCII)
    const val BLOB_AAD_PREFIX: String = "runnote.share.v2.blob:"
    const val E2EE_THRESHOLD_BYTES: Int = 15 * 1024 * 1024
    const val MAX_BLOB_BYTES: Int = 200 * 1024 * 1024
    const val MAX_SHARE_BYTES: Int = 300 * 1024 * 1024
    const val MAX_MANIFEST_BYTES: Int = 2 * 1024 * 1024
    const val CHUNK_BYTES: Int = 8 * 1024 * 1024
    const val MAX_BLOBS: Int = 64

    private val ASSET_HEX64_RE = Regex("^[a-f0-9]{64}$")
    private val INLINE_ASSET_URI_RE = Regex("asset://([a-f0-9]{64})", RegexOption.IGNORE_CASE)
    private val HTML_ASSET_ID_RE = Regex("""data-asset-id=["']([a-f0-9]{64})["']""", RegexOption.IGNORE_CASE)
    private val SAFE_IMAGE_MIME_RE = Regex("^image/(?:png|jpeg|jpg|webp|gif)$", RegexOption.IGNORE_CASE)
    private val MIME_EXT = mapOf(
        "image/png" to ".png",
        "image/jpeg" to ".jpg",
        "image/jpg" to ".jpg",
        "image/webp" to ".webp",
        "image/gif" to ".gif",
        "video/mp4" to ".mp4",
        "video/webm" to ".webm",
        "video/quicktime" to ".mov",
        "audio/mp4" to ".m4a",
        "audio/x-m4a" to ".m4a",
        "audio/mpeg" to ".mp3",
        "audio/wav" to ".wav",
        "audio/webm" to ".webm",
        "audio/ogg" to ".ogg",
        "application/pdf" to ".pdf",
    )

    private val SEAL_MASK = intArrayOf(
        8, 91, 110, 246, 116, 89, 209, 42, 128, 159, 191, 94, 29, 48, 63, 112,
        101, 212, 46, 143, 92, 208, 85, 26, 44, 57, 130, 220, 220, 122, 245, 190,
    )
    private val SEAL_BLOB = intArrayOf(
        115, 121, 27, 212, 78, 123, 185, 94, 244, 239, 204, 100, 50, 31, 77, 5,
        11, 186, 65, 251, 57, 254, 100, 46, 26, 10, 179, 233, 242, 2, 140, 196,
        42, 119, 76, 130, 86, 99, 243, 68, 203, 246, 217, 54, 72, 101, 105, 41,
        52, 227, 92, 184, 111, 180, 23, 42, 70, 107, 241, 171, 138, 78, 128, 138,
        57, 55, 40, 172, 60, 16, 176, 89, 194, 244, 206, 109, 40, 113, 6, 21,
        42, 236, 12, 242,
    )

    internal fun unsealShareService(): Pair<String, String> {
        val raw = ByteArray(SEAL_BLOB.size) { i -> (SEAL_BLOB[i] xor SEAL_MASK[i % SEAL_MASK.size]).toByte() }
        val obj = RunNoteJson.parseToJsonElement(String(raw, StandardCharsets.UTF_8)).jsonObject
        val base = obj["u"]?.jsonPrimitive?.contentOrNull.orEmpty().trimEnd('/')
        val tok = obj["t"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return base to tok
    }

    private fun sha256HexAscii(s: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(StandardCharsets.US_ASCII))
        val sb = StringBuilder(64)
        for (b in digest) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private fun buildMindmapTree(content: JsonObject): JsonObject? {
        val existingRoot = content["root"] as? JsonObject
        if (existingRoot != null) return existingRoot
        val nodes = content["nodes"] as? JsonObject ?: return null
        if (nodes.isEmpty()) return null
        val rootId = (content["rootId"]?.jsonPrimitive?.contentOrNull ?: "root")
            .takeIf { it in nodes } ?: nodes.keys.first()
        val seen = HashSet<String>()

        fun walk(nid: String): JsonObject {
            seen.add(nid)
            val nodeObj = nodes[nid] as? JsonObject
            val label = (nodeObj?.get("text")?.jsonPrimitive?.contentOrNull
                ?: nodeObj?.get("title")?.jsonPrimitive?.contentOrNull
                ?: "节点").trim()
            val childIds = nodes.entries.mapNotNull { (k, v) ->
                val obj = v as? JsonObject ?: return@mapNotNull null
                val cid = obj["id"]?.jsonPrimitive?.contentOrNull ?: k
                val pid = obj["parentId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (pid == nid && cid !in seen) cid to (obj["order"]?.jsonPrimitive?.doubleOrNull ?: 0.0) else null
            }.sortedWith(compareBy<Pair<String, Double>> { it.second }.thenBy { it.first })
            return buildJsonObject {
                put("text", label)
                put("children", buildJsonArray { childIds.forEach { add(walk(it.first)) } })
            }
        }
        return walk(rootId)
    }

    private fun mindmapToMarkdown(node: JsonObject?, depth: Int = 0): List<String> {
        if (node == null) return emptyList()
        val label = (
            node["text"]?.jsonPrimitive?.contentOrNull
                ?: node["title"]?.jsonPrimitive?.contentOrNull
                ?: node["label"]?.jsonPrimitive?.contentOrNull
                ?: ""
            ).trim()
        val lines = ArrayList<String>()
        if (label.isNotEmpty()) lines.add("${"  ".repeat(depth)}- $label")
        (node["children"] as? JsonArray)?.forEach { child ->
            if (child is JsonObject) lines.addAll(mindmapToMarkdown(child, depth + 1))
        }
        return lines
    }

    private fun topologyToMarkdown(content: JsonObject): String {
        val nodes = content["nodes"] as? JsonArray
        val edges = (content["edges"] as? JsonArray) ?: (content["links"] as? JsonArray)
        val idToName = LinkedHashMap<String, String>()
        val lines = ArrayList<String>()
        if (nodes != null && nodes.isNotEmpty()) {
            lines.add("## 节点")
            nodes.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val nid = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = (obj["label"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: nid.ifBlank { "节点" }).trim()
                val ip = obj["ip"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                idToName[nid] = name
                lines.add(if (ip.isNotEmpty()) "- $name (`$ip`)" else "- $name")
            }
        }
        if (edges != null && edges.isNotEmpty()) {
            lines.add("")
            lines.add("## 连接")
            edges.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val sId = obj["source"]?.jsonPrimitive?.contentOrNull ?: obj["from"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tId = obj["target"]?.jsonPrimitive?.contentOrNull ?: obj["to"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val lbl = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val s = idToName[sId] ?: sId
                val t = idToName[tId] ?: tId
                lines.add(if (lbl.isNotEmpty()) "- $s → $t（$lbl）" else "- $s → $t")
            }
        }
        return lines.joinToString("\n").trim()
    }

    private data class BlobSpec(
        val kind: String,
        val ref: String,
        val assetId: String,
        val name: String,
        val mime: String,
        val transcript: String = "",
    )

    private fun extractBlobSpecs(markdown: String, content: JsonObject, ntype: String): List<BlobSpec> {
        val specs = ArrayList<BlobSpec>()
        val seen = HashSet<Triple<String, String, String>>()
        fun addSpec(kind: String, ref: String, assetId: String, name: String, mime: String, tx: String = "") {
            val aid = assetId.trim().lowercase()
            if (!ASSET_HEX64_RE.matches(aid) || specs.size >= MAX_BLOBS) return
            val cleanRef = ref.trim().ifEmpty { aid }
            val key = Triple(kind, cleanRef, aid)
            if (!seen.add(key)) return
            specs.add(BlobSpec(kind, cleanRef, aid, name.trim(), mime.substringBefore(';').trim().lowercase(), tx.trim()))
        }

        val htmlStr = content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        INLINE_ASSET_URI_RE.findAll(markdown).forEach { m ->
            val aid = m.groupValues[1].lowercase()
            addSpec("image", aid, aid, "", "")
        }
        HTML_ASSET_ID_RE.findAll(htmlStr).forEach { m ->
            val aid = m.groupValues[1].lowercase()
            addSpec("image", aid, aid, "", "")
        }

        (content["docAttachments"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val did = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val fn = obj["fileName"]?.jsonPrimitive?.contentOrNull ?: "文档"
            val mm = obj["mime"]?.jsonPrimitive?.contentOrNull.orEmpty()
            addSpec("doc", did, aid, fn, mm)
        }

        (content["videoAttachments"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val aid = obj["assetId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val vid = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val fn = obj["fileName"]?.jsonPrimitive?.contentOrNull
                ?: obj["title"]?.jsonPrimitive?.contentOrNull
                ?: "视频.mp4"
            val mm = obj["mime"]?.jsonPrimitive?.contentOrNull ?: "video/mp4"
            val tx = obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
            addSpec("video", vid, aid, fn, mm, tx)
        }

        (content["voiceClips"] as? JsonArray)?.forEach { el ->
            val clip = el as? JsonObject ?: return@forEach
            val cid = clip["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val clipTitle = clip["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val clipTx = clip["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
            (clip["segments"] as? JsonArray)?.forEachIndexed { idx, sEl ->
                val seg = sEl as? JsonObject ?: return@forEachIndexed
                val aid = seg["assetId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val segTx = seg["text"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { if (idx == 0) clipTx else "" }
                val mm = seg["mime"]?.jsonPrimitive?.contentOrNull ?: "audio/mp4"
                addSpec("audio", cid, aid, clipTitle.ifBlank { "语音_${idx + 1}" }, mm, segTx)
            }
        }

        if (ntype == "voice") {
            (content["segments"] as? JsonArray)?.forEachIndexed { idx, sEl ->
                val seg = sEl as? JsonObject ?: return@forEachIndexed
                val aid = seg["assetId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sid = seg["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mm = seg["mime"]?.jsonPrimitive?.contentOrNull ?: "audio/mp4"
                val tx = seg["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                addSpec("audio", sid, aid, "语音_${idx + 1}", mm, tx)
            }
        }
        return specs
    }

    fun packNoteForWebShare(vault: VaultManager, noteId: String): PackedWebShare {
        val cleanId = noteId.trim()
        if (cleanId.isEmpty()) throw IllegalArgumentException("请选择笔记")
        if (vault.isNoteLockedEffective(cleanId)) {
            throw IllegalStateException("已加锁笔记不支持网页分享")
        }
        val note: Note = vault.getNote(cleanId)
        if (NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null) {
            throw IllegalStateException("已加锁笔记不支持网页分享")
        }

        val ntype = note.type.ifBlank { "text" }
        val content = note.content
        var markdown = ""
        var mindmapRoot: JsonObject? = null
        var sketchObj: JsonObject? = null

        when (ntype) {
            "text" -> {
                val md = content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val html = content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
                markdown = if (md.isNotEmpty()) md else if (html.isNotBlank()) htmlToMarkdown(html).trim() else ""
            }
            "mindmap" -> {
                val tree = buildMindmapTree(content)
                if (tree != null) {
                    mindmapRoot = tree
                    markdown = mindmapToMarkdown(tree).joinToString("\n")
                }
            }
            "sketch" -> {
                val bg = content["bg"]?.jsonPrimitive?.contentOrNull ?: "#ffffff"
                val strokes = content["strokes"] as? JsonArray ?: buildJsonArray {}
                sketchObj = buildJsonObject {
                    put("bg", bg)
                    put("strokes", strokes)
                }
                markdown = (content["markdown"]?.jsonPrimitive?.contentOrNull
                    ?: content["text"]?.jsonPrimitive?.contentOrNull
                    ?: "").trim()
            }
            "topology" -> markdown = topologyToMarkdown(content)
            "voice" -> {
                val segs = content["segments"] as? JsonArray
                val parts = segs?.mapNotNull {
                    (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() }
                }.orEmpty()
                markdown = (content["transcript"]?.jsonPrimitive?.contentOrNull
                    ?: content["markdown"]?.jsonPrimitive?.contentOrNull
                    ?: parts.joinToString("\n\n")).trim()
            }
        }

        val rng = SecureRandom()
        val specs = extractBlobSpecs(markdown, content, ntype)
        val manifestBlobs = LinkedHashMap<String, JsonObject>()
        val uploadBlobs = ArrayList<WebShareBlobUpload>()
        var totalWire = 0L

        for (spec in specs) {
            val loaded = runCatching { vault.getAssetBytes(spec.assetId) }.getOrNull() ?: continue
            val rawBytes = loaded.first
            if (rawBytes.isEmpty()) continue
            val mime = spec.mime.ifBlank { loaded.second.substringBefore(';').trim().lowercase() }
                .ifBlank { "application/octet-stream" }
            if (spec.kind == "image" && !SAFE_IMAGE_MIME_RE.matches(mime)) continue
            if (rawBytes.size > MAX_BLOB_BYTES) {
                throw IllegalStateException("单个附件大小超出限制（最大 200 MB）")
            }
            val mode = if (rawBytes.size <= E2EE_THRESHOLD_BYTES) "e2ee" else "direct"
            val wireSize = if (mode == "e2ee") rawBytes.size + 29 else rawBytes.size
            if (totalWire + wireSize > MAX_SHARE_BYTES) {
                throw IllegalStateException("笔记附件总大小超出限制（最大 300 MB）")
            }
            totalWire += wireSize

            val bid = "b${uploadBlobs.size}"
            val ext = MIME_EXT[mime].orEmpty()
            val name = when {
                spec.name.isBlank() -> "$bid$ext"
                !spec.name.contains('.') && ext.isNotEmpty() -> "${spec.name}$ext"
                else -> spec.name
            }.take(120)

            val tokBytes = ByteArray(16).also { rng.nextBytes(it) }
            val bt = Base64.getUrlEncoder().withoutPadding().encodeToString(tokBytes)
            val btHash = sha256HexAscii(bt)

            manifestBlobs[bid] = buildJsonObject {
                put("kind", spec.kind)
                put("ref", spec.ref)
                put("name", name)
                put("mime", mime)
                put("size", rawBytes.size)
                put("mode", mode)
                put("token", bt)
                if (spec.transcript.isNotEmpty()) put("transcript", spec.transcript.take(4000))
            }
            uploadBlobs.add(WebShareBlobUpload(bid, mode, mime, name, wireSize, btHash, rawBytes))
        }

        val manifest = buildJsonObject {
            put("v", 2)
            put("title", note.title.ifBlank { "无标题" }.take(120))
            put("type", ntype)
            put("updatedAt", note.updatedAt)
            put("tags", buildJsonArray { note.tags.take(16).forEach { add(JsonPrimitive(it)) } })
            put("markdown", markdown)
            put("blobs", buildJsonObject { manifestBlobs.forEach { (k, v) -> put(k, v) } })
            mindmapRoot?.let { put("mindmap", it) }
            sketchObj?.let { put("sketch", it) }
        }
        return PackedWebShare(manifest, uploadBlobs)
    }

    fun encryptManifest(manifest: JsonObject, existingKey: ByteArray? = null): Triple<ByteArray, ByteArray, String> {
        val plain = manifest.toString().toByteArray(StandardCharsets.UTF_8)
        val rng = SecureRandom()
        val key = existingKey ?: ByteArray(32).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(AAD_BYTES)
        val ct = cipher.doFinal(plain)

        val wire = ByteArray(1 + 12 + ct.size)
        wire[0] = 2.toByte()
        System.arraycopy(iv, 0, wire, 1, 12)
        System.arraycopy(ct, 0, wire, 13, ct.size)
        if (wire.size > MAX_MANIFEST_BYTES) {
            throw IllegalStateException("笔记正文过大，超出网页分享限制")
        }
        val keyB64u = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        return Triple(wire, key, keyB64u)
    }

    fun encryptBlob(rawBytes: ByteArray, key: ByteArray, blobId: String): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$BLOB_AAD_PREFIX$blobId".toByteArray(StandardCharsets.US_ASCII))
        val ct = cipher.doFinal(rawBytes)
        val wire = ByteArray(1 + 12 + ct.size)
        wire[0] = 2.toByte()
        System.arraycopy(iv, 0, wire, 1, 12)
        System.arraycopy(ct, 0, wire, 13, ct.size)
        return wire
    }

    fun decryptPayload(wire: ByteArray, keyB64u: String): JsonObject {
        if (wire.size < 29 || wire[0] != 2.toByte()) {
            throw IllegalArgumentException("无效的分享数据")
        }
        val key = Base64.getUrlDecoder().decode(keyB64u)
        val iv = wire.copyOfRange(1, 13)
        val ct = wire.copyOfRange(13, wire.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(AAD_BYTES)
        val plain = cipher.doFinal(ct)
        return RunNoteJson.parseToJsonElement(String(plain, StandardCharsets.UTF_8)).jsonObject
    }

    fun decryptBlob(wire: ByteArray, keyB64u: String, blobId: String): ByteArray {
        if (wire.size < 29 || wire[0] != 2.toByte()) {
            throw IllegalArgumentException("无效的附件数据")
        }
        val key = Base64.getUrlDecoder().decode(keyB64u)
        val iv = wire.copyOfRange(1, 13)
        val ct = wire.copyOfRange(13, wire.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$BLOB_AAD_PREFIX$blobId".toByteArray(StandardCharsets.US_ASCII))
        return cipher.doFinal(ct)
    }

    private fun httpJson(
        urlStr: String,
        method: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        readTimeoutMs: Int = 30_000,
    ): JsonObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = readTimeoutMs
            doOutput = true
            setFixedLengthStreamingMode(body.size)
            setRequestProperty("Content-Type", contentType)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code == 413) throw IllegalStateException("笔记内容过大，超出网页分享限制")
            if (code == 429) throw IllegalStateException("操作过于频繁，请稍后再试")
            if (code == 507) throw IllegalStateException("分享服务器存储空间不足，请稍后重试")
            if (code !in 200..299) throw IllegalStateException("生成链接失败，请稍后重试")
            RunNoteJson.parseToJsonElement(text).jsonObject
        } catch (io: IOException) {
            throw IllegalStateException("网络连接失败，请检查网络后重试", io)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun createWebShare(
        vault: VaultManager,
        keyStore: VaultKeyStore,
        noteId: String,
        ttlSec: Int = 86_400,
        burnAfterRead: Boolean = false,
    ): Result<WebShareRecord> = withContext(Dispatchers.IO) {
        runCatching {
            val packed = packNoteForWebShare(vault, noteId)
            val (manifestWire, key, keyB64u) = encryptManifest(packed.manifest)
            try {
                val (base, tok) = unsealShareService()
                val effTtl = ttlSec.coerceIn(300, 7 * 86_400)
                val maxViews = if (burnAfterRead) 1 else 0

                val initJson = buildJsonObject {
                    put("ttl", effTtl)
                    put("maxViews", maxViews)
                    put(
                        "blobs",
                        buildJsonArray {
                            packed.blobs.forEach { b ->
                                add(
                                    buildJsonObject {
                                        put("id", b.id)
                                        put("size", b.wireSize)
                                        put("mode", b.mode)
                                        put("mime", b.mime)
                                        put("name", b.name)
                                        put("tokenHash", b.tokenHash)
                                    },
                                )
                            }
                        },
                    )
                }.toString().toByteArray(StandardCharsets.UTF_8)

                val initData = httpJson(
                    urlStr = "$base/api/v1/shares/init",
                    method = "POST",
                    body = initJson,
                    contentType = "application/json",
                    headers = mapOf("Authorization" to "Bearer $tok"),
                )
                val sid = initData["id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val uploadId = initData["uploadId"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val delTok = initData["deleteToken"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val nowSec = System.currentTimeMillis() / 1000L
                val expAt = initData["expiresAt"]?.jsonPrimitive?.longOrNull ?: (nowSec + effTtl)

                for (b in packed.blobs) {
                    val payload = if (b.mode == "e2ee") encryptBlob(b.raw, key, b.id) else b.raw
                    var offset = 0
                    while (offset < payload.size) {
                        val end = minOf(offset + CHUNK_BYTES, payload.size)
                        val chunk = if (offset == 0 && end == payload.size) payload else payload.copyOfRange(offset, end)
                        httpJson(
                            urlStr = "$base/api/v1/shares/$sid/blobs/${b.id}?offset=$offset",
                            method = "PUT",
                            body = chunk,
                            contentType = "application/octet-stream",
                            headers = mapOf(
                                "Authorization" to "Bearer $tok",
                                "X-Upload-Id" to uploadId,
                            ),
                            readTimeoutMs = 60_000,
                        )
                        offset = end
                    }
                }

                val commitData = httpJson(
                    urlStr = "$base/api/v1/shares/$sid/commit",
                    method = "POST",
                    body = manifestWire,
                    contentType = "application/octet-stream",
                    headers = mapOf(
                        "Authorization" to "Bearer $tok",
                        "X-Upload-Id" to uploadId,
                    ),
                )
                val baseShareUrl = (commitData["url"]?.jsonPrimitive?.contentOrNull
                    ?: initData["url"]?.jsonPrimitive?.contentOrNull
                    ?: "$base/s/$sid").trimEnd('/')
                val fullUrl = "$baseShareUrl#$keyB64u"
                val title = packed.manifest["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "无标题" }

                val record = WebShareRecord(
                    id = sid,
                    noteId = noteId.trim(),
                    title = title,
                    url = fullUrl,
                    deleteToken = delTok,
                    createdAt = nowSec,
                    expiresAt = commitData["expiresAt"]?.jsonPrimitive?.longOrNull ?: expAt,
                    burnAfterRead = burnAfterRead,
                )
                keyStore.saveWebShare(record)
                record
            } finally {
                key.fill(0)
            }
        }
    }

    private fun fetchRemoteActiveIds(shareIds: List<String>): Set<String>? {
        if (shareIds.isEmpty()) return emptySet()
        return runCatching {
            val (base, tok) = unsealShareService()
            val bodyJson = buildJsonObject {
                put("ids", buildJsonArray { shareIds.take(200).forEach { add(JsonPrimitive(it)) } })
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val conn = (URL("$base/api/v1/shares/status").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 5_000
                doOutput = true
                setFixedLengthStreamingMode(bodyJson.size)
                setRequestProperty("Authorization", "Bearer $tok")
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                conn.outputStream.use { it.write(bodyJson) }
                if (conn.responseCode !in 200..299) return null
                val text = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                val obj = RunNoteJson.parseToJsonElement(text).jsonObject
                val arr = obj["active"] as? JsonArray ?: return null
                arr.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.toSet()
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun listWebShares(
        keyStore: VaultKeyStore,
        noteId: String? = null,
        syncRemote: Boolean = true,
    ): List<WebShareRecord> = withContext(Dispatchers.IO) {
        val allLocal = keyStore.listWebShares(null)
        if (syncRemote && allLocal.isNotEmpty()) {
            val active = fetchRemoteActiveIds(allLocal.map { it.id })
            if (active != null) {
                keyStore.retainWebShares(active)
            }
        }
        keyStore.listWebShares(noteId)
    }

    suspend fun revokeWebShare(
        keyStore: VaultKeyStore,
        shareId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val sid = shareId.trim()
            if (sid.isEmpty()) return@runCatching
            val target = keyStore.listWebShares(null).firstOrNull { it.id == sid } ?: return@runCatching
            if (target.deleteToken.isNotBlank()) {
                val (base, _) = unsealShareService()
                val conn = (URL("$base/api/v1/shares/$sid").openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 12_000
                    readTimeout = 15_000
                    setRequestProperty("X-Delete-Token", target.deleteToken)
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299 && code != 404) {
                        throw IllegalStateException("撤销失败，请稍后重试")
                    }
                } catch (io: IOException) {
                    throw IllegalStateException("网络连接失败，请检查网络后重试", io)
                } finally {
                    conn.disconnect()
                }
            }
            keyStore.deleteWebShare(sid)
        }
    }

    suspend fun revokeAllWebShares(
        keyStore: VaultKeyStore,
        noteId: String? = null,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val targets = keyStore.listWebShares(noteId)
            var count = 0
            for (rec in targets) {
                revokeWebShare(keyStore, rec.id).getOrThrow()
                count++
            }
            count
        }
    }
}
