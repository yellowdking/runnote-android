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

internal object WebShareClient {
    val AAD_BYTES: ByteArray = "runnote.share.v1".toByteArray(StandardCharsets.US_ASCII)
    const val MAX_WIRE_BYTES: Int = 20 * 1024 * 1024
    const val MAX_RAW_ASSETS_BYTES: Int = 13 * 1024 * 1024
    private val ASSET_HEX64_RE = Regex("^[a-f0-9]{64}$")
    private val SAFE_IMAGE_MIME_RE = Regex("^image/(?:png|jpeg|jpg|webp|gif|svg\\+xml)$", RegexOption.IGNORE_CASE)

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

    private fun mindmapToMarkdown(node: JsonObject?, depth: Int = 0): List<String> {
        if (node == null) return emptyList()
        val label = (
            node["text"]?.jsonPrimitive?.contentOrNull
                ?: node["title"]?.jsonPrimitive?.contentOrNull
                ?: node["label"]?.jsonPrimitive?.contentOrNull
                ?: ""
            ).trim()
        val lines = ArrayList<String>()
        if (label.isNotEmpty()) {
            lines.add("${"  ".repeat(depth)}- $label")
        }
        val children = node["children"] as? JsonArray
        children?.forEach { child ->
            if (child is JsonObject) {
                lines.addAll(mindmapToMarkdown(child, depth + 1))
            }
        }
        return lines
    }

    private fun topologyToMarkdown(content: JsonObject): String {
        val nodes = content["nodes"] as? JsonArray
        val edges = content["edges"] as? JsonArray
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

    fun packNoteForWebShare(vault: VaultManager, noteId: String): JsonObject {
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
                val root = content["root"] as? JsonObject
                if (root != null) {
                    mindmapRoot = root
                    markdown = mindmapToMarkdown(root).joinToString("\n")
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
            "topology" -> {
                markdown = topologyToMarkdown(content)
            }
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

        val assetsMap = LinkedHashMap<String, Pair<String, String>>()
        var usedBytes = 0
        val candIds = ParcelCodec.collectNoteAssetIds(note)
            .map { it.trim().lowercase() }
            .filter { ASSET_HEX64_RE.matches(it) }
            .distinct()
        for (aid in candIds) {
            val loaded = runCatching { vault.getAssetBytes(aid) }.getOrNull() ?: continue
            val cleanMime = loaded.second.substringBefore(';').trim().lowercase()
            if (!SAFE_IMAGE_MIME_RE.matches(cleanMime)) continue
            if (usedBytes + loaded.first.size > MAX_RAW_ASSETS_BYTES) {
                throw IllegalStateException("笔记图片总大小超出限制（最大 13 MB）")
            }
            usedBytes += loaded.first.size
            assetsMap[aid] = cleanMime to Base64.getEncoder().encodeToString(loaded.first)
        }

        return buildJsonObject {
            put("v", 1)
            put("title", note.title.ifBlank { "无标题" }.take(120))
            put("type", ntype)
            put("updatedAt", note.updatedAt)
            put("tags", buildJsonArray { note.tags.take(16).forEach { add(JsonPrimitive(it)) } })
            put("markdown", markdown)
            put(
                "assets",
                buildJsonObject {
                    assetsMap.forEach { (aid, pair) ->
                        put(
                            aid,
                            buildJsonObject {
                                put("mime", pair.first)
                                put("data", pair.second)
                            },
                        )
                    }
                },
            )
            mindmapRoot?.let { put("mindmap", it) }
            sketchObj?.let { put("sketch", it) }
        }
    }

    fun encryptBundle(bundle: JsonObject): Pair<ByteArray, String> {
        val plain = bundle.toString().toByteArray(StandardCharsets.UTF_8)
        val rng = SecureRandom()
        val key = ByteArray(32).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(AAD_BYTES)
        val ct = cipher.doFinal(plain)

        val wire = ByteArray(1 + 12 + ct.size)
        wire[0] = 1.toByte()
        System.arraycopy(iv, 0, wire, 1, 12)
        System.arraycopy(ct, 0, wire, 13, ct.size)
        if (wire.size > MAX_WIRE_BYTES) {
            throw IllegalStateException("笔记内容过大，超出网页分享限制")
        }
        val keyB64u = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        key.fill(0)
        return wire to keyB64u
    }

    fun decryptPayload(wire: ByteArray, keyB64u: String): JsonObject {
        if (wire.size < 29 || wire[0] != 1.toByte()) {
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

    suspend fun createWebShare(
        vault: VaultManager,
        keyStore: VaultKeyStore,
        noteId: String,
        ttlSec: Int = 86_400,
        burnAfterRead: Boolean = false,
    ): Result<WebShareRecord> = withContext(Dispatchers.IO) {
        runCatching {
            val bundle = packNoteForWebShare(vault, noteId)
            val (wire, keyB64u) = encryptBundle(bundle)
            val (base, tok) = unsealShareService()
            val effTtl = ttlSec.coerceIn(300, 7 * 86_400)
            val maxViews = if (burnAfterRead) 1 else 0

            val conn = (URL("$base/api/v1/shares").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 25_000
                doOutput = true
                setFixedLengthStreamingMode(wire.size)
                setRequestProperty("Authorization", "Bearer $tok")
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("X-Share-TTL", effTtl.toString())
                setRequestProperty("X-Share-Max-Views", maxViews.toString())
            }
            val respCode: Int
            val respBody: String
            try {
                conn.outputStream.use { it.write(wire) }
                respCode = conn.responseCode
                val stream = if (respCode in 200..299) conn.inputStream else conn.errorStream
                respBody = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            } catch (io: IOException) {
                throw IllegalStateException("网络连接失败，请检查网络后重试", io)
            } finally {
                conn.disconnect()
            }

            if (respCode == 413) throw IllegalStateException("笔记内容过大，超出网页分享限制")
            if (respCode == 429) throw IllegalStateException("操作过于频繁，请稍后再试")
            if (respCode !in 200..299) throw IllegalStateException("生成链接失败，请稍后重试")

            val data = RunNoteJson.parseToJsonElement(respBody).jsonObject
            val sid = data["id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val delTok = data["deleteToken"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val nowSec = System.currentTimeMillis() / 1000L
            val expAt = data["expiresAt"]?.jsonPrimitive?.longOrNull ?: (nowSec + effTtl)
            val baseShareUrl = (data["url"]?.jsonPrimitive?.contentOrNull ?: "$base/s/$sid").trimEnd('/')
            val fullUrl = "$baseShareUrl#$keyB64u"
            val title = bundle["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "无标题" }

            val record = WebShareRecord(
                id = sid,
                noteId = noteId.trim(),
                title = title,
                url = fullUrl,
                deleteToken = delTok,
                createdAt = nowSec,
                expiresAt = expAt,
                burnAfterRead = burnAfterRead,
            )
            keyStore.saveWebShare(record)
            record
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
