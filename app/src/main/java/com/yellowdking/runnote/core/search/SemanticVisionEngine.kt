package com.yellowdking.runnote.core.search

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.core.offline.OcrLayoutEngine
import com.yellowdking.runnote.data.NoteSummary
import com.yellowdking.runnote.data.VaultManager
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable

@Serializable
data class VisualTagsCacheEnvelope(
    val version: Int = 1,
    val entries: Map<String, List<String>> = emptyMap(),
)

/**
 * Multimodal zero-text image semantic tagger & related-note recommender:
 * 1. Combines bundled Google ML Kit Image Labeling (mapped to bilingual Chinese + English tags)
 *    with a pure-Kotlin ARGB scene/color/contrast/edge/grid visual analyzer.
 * 2. Includes a pure-Kotlin PNG + BMP pixel decoder & encoder so visual tag extraction works
 *    identically in Android runtime and pure-JVM unit tests without native Bitmap JNI.
 * 3. Computes privacy-preserving TF-IDF + tag + visual cosine similarity for `相关推荐`.
 */
object SemanticVisionEngine {

    private const val MAX_SAMPLE_DIM: Int = 96

    data class DecodedArgbGrid(
        val width: Int,
        val height: Int,
        val pixels: IntArray,
    )

    private val MLKIT_BILINGUAL_MAP: Map<String, List<String>> = mapOf(
        "cat" to listOf("猫", "猫咪", "宠物", "动物", "cat", "pet", "animal"),
        "dog" to listOf("狗", "小狗", "宠物", "动物", "dog", "pet", "animal"),
        "pet" to listOf("宠物", "动物", "pet", "animal"),
        "animal" to listOf("动物", "生物", "animal"),
        "bird" to listOf("鸟", "飞鸟", "动物", "bird", "animal"),
        "fish" to listOf("鱼", "水族", "fish"),
        "horse" to listOf("马", "动物", "horse"),
        "food" to listOf("美食", "食物", "餐饮", "food", "meal"),
        "dish" to listOf("美食", "菜肴", "食物", "dish", "food"),
        "cuisine" to listOf("美食", "料理", "餐饮", "cuisine", "food"),
        "dessert" to listOf("甜点", "蛋糕", "美食", "dessert", "cake"),
        "fruit" to listOf("水果", "生鲜", "食物", "fruit", "food"),
        "vegetable" to listOf("蔬菜", "食材", "食物", "vegetable", "food"),
        "coffee" to listOf("咖啡", "饮品", "下午茶", "coffee", "drink"),
        "drink" to listOf("饮品", "饮料", "杯子", "drink", "beverage"),
        "tableware" to listOf("餐具", "餐饮", "美食", "tableware", "food"),
        "car" to listOf("汽车", "车辆", "交通", "出行", "car", "vehicle"),
        "vehicle" to listOf("车辆", "汽车", "交通", "vehicle", "transport"),
        "bicycle" to listOf("自行车", "骑行", "交通", "bicycle", "bike"),
        "motorcycle" to listOf("摩托车", "骑行", "交通", "motorcycle"),
        "bus" to listOf("公交", "巴士", "交通", "bus", "transport"),
        "train" to listOf("火车", "高铁", "地铁", "交通", "train", "railway"),
        "airplane" to listOf("飞机", "航空", "旅行", "airplane", "flight"),
        "boat" to listOf("船", "船只", "水域", "boat", "ship"),
        "building" to listOf("建筑", "大楼", "城市", "building", "architecture"),
        "architecture" to listOf("建筑", "设计", "楼宇", "architecture", "building"),
        "skyscraper" to listOf("高楼", "摩天大楼", "城市", "建筑", "skyscraper", "city"),
        "house" to listOf("房屋", "住宅", "建筑", "house", "home"),
        "bridge" to listOf("桥梁", "建筑", "风景", "bridge"),
        "road" to listOf("道路", "街道", "马路", "户外", "road", "street"),
        "street" to listOf("街道", "城市", "街景", "street", "city"),
        "room" to listOf("室内", "房间", "家居", "room", "indoor"),
        "furniture" to listOf("家具", "室内", "家居", "furniture", "indoor"),
        "chair" to listOf("椅子", "座椅", "办公", "家具", "chair", "furniture"),
        "desk" to listOf("书桌", "办公桌", "桌面", "办公", "desk", "office"),
        "table" to listOf("桌子", "桌面", "家具", "table", "desk"),
        "computer" to listOf("电脑", "计算机", "办公", "电子设备", "computer", "pc"),
        "laptop" to listOf("笔记本电脑", "电脑", "办公", "laptop", "computer"),
        "monitor" to listOf("显示器", "屏幕", "电脑", "monitor", "screen"),
        "display" to listOf("屏幕", "显示器", "截图", "screen", "display"),
        "screen" to listOf("屏幕", "截图", "显示器", "screen", "screenshot"),
        "screenshot" to listOf("截图", "屏幕", "界面", "screenshot", "screen"),
        "keyboard" to listOf("键盘", "电脑", "办公", "keyboard", "computer"),
        "mobile phone" to listOf("手机", "数码", "电子设备", "phone", "mobile"),
        "telephone" to listOf("手机", "电话", "电子设备", "phone"),
        "electronics" to listOf("数码", "电子设备", "硬件", "electronics", "gadget"),
        "paper" to listOf("纸张", "文档", "笔记", "paper", "document"),
        "document" to listOf("文档", "资料", "文件", "票据", "document", "file"),
        "receipt" to listOf("小票", "票据", "发票", "单据", "receipt", "invoice"),
        "invoice" to listOf("发票", "票据", "账单", "invoice", "receipt"),
        "book" to listOf("书籍", "书本", "阅读", "笔记", "book", "reading"),
        "notebook" to listOf("笔记本", "手账", "纸张", "notebook", "notes"),
        "text" to listOf("文字", "文档", "截图", "text", "document"),
        "font" to listOf("文字", "排版", "文档", "text", "document"),
        "handwriting" to listOf("手写", "笔迹", "笔记", "白板", "handwriting", "notes"),
        "whiteboard" to listOf("白板", "板书", "会议", "笔记", "whiteboard", "meeting"),
        "blackboard" to listOf("黑板", "板书", "课堂", "blackboard"),
        "poster" to listOf("海报", "宣传单", "设计", "poster", "design"),
        "diagram" to listOf("图表", "示意图", "架构图", "流程图", "diagram", "chart"),
        "chart" to listOf("图表", "统计图", "报表", "数据", "chart", "graph"),
        "map" to listOf("地图", "路线", "导航", "map", "route"),
        "sky" to listOf("天空", "蓝天", "户外", "风景", "sky", "outdoor"),
        "cloud" to listOf("云朵", "天空", "天气", "户外", "cloud", "sky"),
        "sunset" to listOf("日落", "晚霞", "黄昏", "风景", "sunset", "dusk"),
        "sunrise" to listOf("日出", "晨光", "风景", "sunrise"),
        "mountain" to listOf("山脉", "山峰", "户外", "风景", "mountain", "landscape"),
        "landscape" to listOf("风景", "自然", "户外", "landscape", "scenery"),
        "nature" to listOf("自然", "户外", "风景", "nature", "outdoor"),
        "plant" to listOf("植物", "绿植", "自然", "绿叶", "plant", "green"),
        "tree" to listOf("树木", "树林", "植物", "自然", "tree", "forest"),
        "forest" to listOf("森林", "树林", "自然", "风景", "forest", "nature"),
        "flower" to listOf("花朵", "鲜花", "植物", "自然", "flower", "blossom"),
        "grass" to listOf("草地", "草坪", "绿色", "户外", "grass", "lawn"),
        "water" to listOf("水面", "湖泊", "海洋", "风景", "water", "lake"),
        "sea" to listOf("大海", "海洋", "海边", "风景", "sea", "ocean"),
        "ocean" to listOf("海洋", "大海", "风景", "ocean", "sea"),
        "beach" to listOf("海滩", "沙滩", "海边", "旅行", "beach", "coast"),
        "snow" to listOf("雪景", "冬天", "冰雪", "风景", "snow", "winter"),
        "night" to listOf("夜景", "夜晚", "暗色", "night", "evening"),
        "person" to listOf("人物", "人像", "合影", "person", "portrait"),
        "selfie" to listOf("自拍", "人像", "人物", "selfie", "portrait"),
        "smile" to listOf("人物", "笑脸", "人像", "portrait", "smile"),
        "crowd" to listOf("人群", "活动", "聚会", "crowd", "event"),
        "clothing" to listOf("穿搭", "服装", "衣物", "clothing", "fashion"),
        "shoe" to listOf("鞋子", "运动鞋", "穿搭", "shoe", "footwear"),
        "bag" to listOf("包袋", "背包", "物品", "bag", "backpack"),
        "art" to listOf("艺术", "插画", "绘画", "绘画作品", "art", "illustration"),
        "painting" to listOf("绘画", "插画", "画作", "艺术", "painting", "art"),
    )

    // ---- Public Extraction & Recommendation Entrypoints ----

    fun extractVisualTagsFromBytes(
        imageBytes: ByteArray,
        mime: String = "image/png",
    ): List<String> {
        if (imageBytes.size < 24) return emptyList()
        if (mime.isNotBlank() && !mime.lowercase(Locale.ROOT).startsWith("image/")) {
            return emptyList()
        }

        val combined = LinkedHashSet<String>()

        // 1. Decode ARGB grid via pure-Kotlin PNG/BMP fast-path (works in JVM unit tests + Android)
        //    with Android BitmapFactory fallback for JPEG/WebP/HEIC
        val decodedPair = decodeSampledGridAndOptionalBitmap(imageBytes)
        val grid = decodedPair.first
        val androidBmp = decodedPair.second

        try {
            if (grid != null) {
                combined.addAll(analyzeArgbPixels(grid.pixels, grid.width, grid.height))
            }
            if (androidBmp != null) {
                combined.addAll(extractMlKitLabelsSafe(androidBmp))
            }
        } finally {
            if (androidBmp != null) {
                runCatching { androidBmp.recycle() }
            }
        }

        return combined.toList()
    }

    fun extractVisualTagsFromArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): List<String> = analyzeArgbPixels(pixels, width, height)

    /**
     * Computes up to [limit] semantically related notes for [noteId] using TF-IDF + tag + visual token
     * cosine similarity, strictly excluding [noteId], trashed notes, already-linked notes, and locked notes.
     */
    @JvmOverloads
    fun computeRelatedNotes(
        vault: VaultManager,
        noteId: String,
        limit: Int = 4,
    ): List<NoteSummary> {
        val cleanId = noteId.trim()
        if (cleanId.isEmpty() || limit <= 0 || !vault.isUnlocked) return emptyList()
        if (runCatching { vault.isNoteLockedEffective(cleanId) }.getOrDefault(true)) {
            return emptyList()
        }

        val relations = runCatching { NoteLinkGraphEngine.getRelationsForNote(vault, cleanId) }.getOrNull()
        val excluded = HashSet<String>().apply {
            add(cleanId)
            relations?.outgoing?.forEach { if (it.noteId.isNotBlank()) add(it.noteId) }
            relations?.backlinks?.forEach { if (it.sourceNoteId.isNotBlank()) add(it.sourceNoteId) }
        }

        return vault.ftsEngine.computeRelatedSummaries(
            targetNoteId = cleanId,
            excludedIds = excluded,
            limit = limit,
        )
    }

    // ---- Pure-Kotlin ARGB Visual Scene / Color / Contrast / Layout Analyzer ----

    fun analyzeArgbPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): List<String> {
        if (width < 4 || height < 4 || pixels.size < width * height) {
            return emptyList()
        }

        val total = width * height
        var brightLowSatCount = 0
        var darkCount = 0
        var skyBlueTopCount = 0
        var topHalfTotal = 0
        var greenFoliageCount = 0
        var warmSunsetCount = 0
        var redAccentCount = 0
        var waterCyanBlueCount = 0
        var midGrayCount = 0

        val hueBuckets = IntArray(12)
        var saturatedPixelCount = 0

        val topLimitY = max(1, height / 2)
        for (y in 0 until height) {
            val rowOff = y * width
            val inTopHalf = y < topLimitY
            for (x in 0 until width) {
                val argb = pixels[rowOff + x]
                val a = (argb ushr 24) and 0xFF
                val r = if (a < 32) 255 else (argb ushr 16) and 0xFF
                val g = if (a < 32) 255 else (argb ushr 8) and 0xFF
                val b = if (a < 32) 255 else argb and 0xFF

                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val delta = maxC - minC
                val lum = (r * 77 + g * 150 + b * 29) shr 8
                val sat = if (maxC == 0) 0f else delta.toFloat() / maxC.toFloat()
                val value = maxC / 255.0f

                val hue = when {
                    delta == 0 -> 0f
                    maxC == r -> 60f * (((g - b).toFloat() / delta.toFloat()).mod(6f))
                    maxC == g -> 60f * (((b - r).toFloat() / delta.toFloat()) + 2f)
                    else -> 60f * (((r - g).toFloat() / delta.toFloat()) + 4f)
                }

                if (lum >= 218 && sat <= 0.14f) brightLowSatCount++
                if (lum <= 58) darkCount++
                if (lum in 80..200 && sat <= 0.12f) midGrayCount++

                if (inTopHalf) {
                    topHalfTotal++
                    if (hue in 185f..242f && sat >= 0.24f && value >= 0.45f) {
                        skyBlueTopCount++
                    }
                }

                if (hue in 72f..166f && sat >= 0.22f && value >= 0.18f) {
                    greenFoliageCount++
                }
                if (hue in 8f..46f && sat >= 0.36f && value >= 0.45f) {
                    warmSunsetCount++
                }
                if ((hue <= 14f || hue >= 344f) && sat >= 0.45f && value >= 0.32f) {
                    redAccentCount++
                }
                if (hue in 175f..235f && sat >= 0.28f && value >= 0.28f) {
                    waterCyanBlueCount++
                }

                if (sat >= 0.32f && value >= 0.22f) {
                    saturatedPixelCount++
                    val bucket = ((hue / 30f).toInt()).coerceIn(0, 11)
                    hueBuckets[bucket]++
                }
            }
        }

        // Sharp local contrast / stroke edge density
        var edgeCount = 0
        var edgeChecks = 0
        for (y in 0 until height - 1) {
            val rowOff = y * width
            val nextRowOff = (y + 1) * width
            for (x in 0 until width - 1) {
                val c = pixels[rowOff + x]
                val cx = pixels[rowOff + x + 1]
                val cy = pixels[nextRowOff + x]
                val lum = (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                val lumX = (((cx ushr 16) and 0xFF) * 77 + ((cx ushr 8) and 0xFF) * 150 + (cx and 0xFF) * 29) shr 8
                val lumY = (((cy ushr 16) and 0xFF) * 77 + ((cy ushr 8) and 0xFF) * 150 + (cy and 0xFF) * 29) shr 8
                if (abs(lum - lumX) >= 48 || abs(lum - lumY) >= 48) {
                    edgeCount++
                }
                edgeChecks++
            }
        }

        val brightRatio = brightLowSatCount.toFloat() / total.toFloat()
        val darkRatio = darkCount.toFloat() / total.toFloat()
        val edgeRatio = if (edgeChecks > 0) edgeCount.toFloat() / edgeChecks.toFloat() else 0f
        val skyRatio = if (topHalfTotal > 0) skyBlueTopCount.toFloat() / topHalfTotal.toFloat() else 0f
        val greenRatio = greenFoliageCount.toFloat() / total.toFloat()
        val warmRatio = warmSunsetCount.toFloat() / total.toFloat()
        val redRatio = redAccentCount.toFloat() / total.toFloat()
        val waterRatio = waterCyanBlueCount.toFloat() / total.toFloat()
        val satRatio = saturatedPixelCount.toFloat() / total.toFloat()
        val activeHueBuckets = hueBuckets.count { it >= max(2, total / 45) }

        val gridRules = if (width >= 16 && height >= 16) {
            OcrLayoutEngine.detectGridRulesFromArgb(pixels, width, height)
        } else {
            null
        }
        val hasGridTable = gridRules != null &&
            gridRules.horizontalYs.size >= 3 &&
            gridRules.verticalXs.size >= 2

        val tags = LinkedHashSet<String>()

        if (hasGridTable) {
            tags.addAll(listOf("表格", "网格", "报表", "单据", "table", "spreadsheet", "grid"))
        }

        // White/paper background with strokes, text, or diagrams -> whiteboard / document / paper
        if (brightRatio >= 0.58f && edgeRatio >= 0.012f) {
            tags.addAll(listOf("白板", "文档", "纸张", "手稿", "截图", "whiteboard", "document", "paper"))
            if (redRatio in 0.008f..0.25f) {
                tags.addAll(listOf("印章", "红章", "票据", "合同", "stamp", "seal", "receipt"))
            }
            if (activeHueBuckets >= 3) {
                tags.addAll(listOf("图表", "示意图", "统计图", "彩色", "chart", "diagram"))
            }
        } else if (brightRatio >= 0.78f) {
            tags.addAll(listOf("白板", "浅色", "空白页", "whiteboard", "light"))
        }

        // Dark background with crisp syntax/UI edges -> code / terminal / dark screenshot
        if (darkRatio >= 0.55f && edgeRatio >= 0.018f) {
            tags.addAll(listOf("代码", "终端", "深色", "屏幕", "截图", "code", "terminal", "screenshot", "dark"))
        } else if (darkRatio >= 0.65f) {
            tags.addAll(listOf("夜景", "夜晚", "暗色", "深色", "night", "dark"))
        }

        // Outdoor sky / landscape / greenery / water / sunset
        if (skyRatio >= 0.22f) {
            tags.addAll(listOf("蓝天", "天空", "户外", "风景", "蓝色", "sky", "blue", "outdoor", "landscape"))
        }
        if (greenRatio >= 0.18f) {
            tags.addAll(listOf("植物", "绿叶", "草地", "自然", "绿色", "风景", "plant", "green", "nature", "landscape"))
        }
        if (waterRatio >= 0.30f && skyRatio < 0.22f) {
            tags.addAll(listOf("大海", "水面", "蓝色", "风景", "water", "sea", "blue"))
        }
        if (warmRatio >= 0.22f) {
            tags.addAll(listOf("暖色", "日落", "黄昏", "美食", "橙色", "sunset", "warm", "food"))
        }
        if (redRatio >= 0.22f) {
            tags.addAll(listOf("红色", "鲜艳", "red"))
        }
        if (satRatio <= 0.05f && midGrayCount.toFloat() / total.toFloat() >= 0.35f) {
            tags.addAll(listOf("黑白", "灰度", "素描", "monochrome", "grayscale"))
        }

        return tags.toList()
    }

    // ---- Bundled Google ML Kit ImageLabeling Integration ----

    private fun extractMlKitLabelsSafe(bitmap: Bitmap): List<String> {
        return try {
            if (bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
            val opts = ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.55f)
                .build()
            val labeler = ImageLabeling.getClient(opts)
            try {
                val labels = Tasks.await(labeler.process(InputImage.fromBitmap(bitmap, 0)))
                val mapped = LinkedHashSet<String>()
                for (item in labels) {
                    val raw = item.text.trim().lowercase(Locale.ROOT)
                    if (raw.isEmpty()) continue
                    mapped.add(raw)
                    MLKIT_BILINGUAL_MAP[raw]?.let { mapped.addAll(it) }
                    for (word in raw.split(' ')) {
                        if (word.length >= 3) {
                            MLKIT_BILINGUAL_MAP[word]?.let { mapped.addAll(it) }
                        }
                    }
                }
                mapped.toList()
            } finally {
                runCatching { labeler.close() }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ---- Pure-Kotlin PNG / BMP Decoder + Encoder & Android BitmapFactory Fallback ----

    private fun decodeSampledGridAndOptionalBitmap(bytes: ByteArray): Pair<DecodedArgbGrid?, Bitmap?> {
        val pureGrid = when {
            isPngMagic(bytes) -> runCatching { decodePngSampled(bytes, MAX_SAMPLE_DIM) }.getOrNull()
            isBmpMagic(bytes) -> runCatching { decodeBmpSampled(bytes, MAX_SAMPLE_DIM) }.getOrNull()
            else -> null
        }

        val androidBmp = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                var sample = 1
                val longest = max(bounds.outWidth, bounds.outHeight)
                while (longest / (sample * 2) >= 224) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            } else {
                null
            }
        }.getOrNull()

        if (pureGrid != null) {
            return pureGrid to androidBmp
        }

        if (androidBmp != null) {
            val fromBmp = runCatching {
                val bw = androidBmp.width
                val bh = androidBmp.height
                if (bw > 0 && bh > 0) {
                    val scale = min(1.0f, MAX_SAMPLE_DIM.toFloat() / max(bw, bh).toFloat())
                    val sw = max(4, (bw * scale).toInt())
                    val sh = max(4, (bh * scale).toInt())
                    val scaled = if (sw != bw || sh != bh) {
                        Bitmap.createScaledBitmap(androidBmp, sw, sh, true) ?: androidBmp
                    } else {
                        androidBmp
                    }
                    try {
                        val px = IntArray(scaled.width * scaled.height)
                        scaled.getPixels(px, 0, scaled.width, 0, 0, scaled.width, scaled.height)
                        // Guard against JVM default-value zeroed pixel array
                        if (px.any { it != 0 }) DecodedArgbGrid(scaled.width, scaled.height, px) else null
                    } finally {
                        if (scaled !== androidBmp) {
                            runCatching { scaled.recycle() }
                        }
                    }
                } else {
                    null
                }
            }.getOrNull()
            return fromBmp to androidBmp
        }

        return null to null
    }

    private fun isPngMagic(bytes: ByteArray): Boolean =
        bytes.size >= 33 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()

    private fun isBmpMagic(bytes: ByteArray): Boolean =
        bytes.size >= 54 &&
            bytes[0] == 'B'.code.toByte() &&
            bytes[1] == 'M'.code.toByte()

    internal fun decodePngSampled(bytes: ByteArray, maxDim: Int = MAX_SAMPLE_DIM): DecodedArgbGrid? {
        if (!isPngMagic(bytes)) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        var pos = 8
        var width = 0
        var height = 0
        var bitDepth = 0
        var colorType = -1
        var interlace = 0
        var palette: ByteArray? = null
        val idatOut = ByteArrayOutputStream()

        while (pos + 12 <= bytes.size) {
            val len = buf.getInt(pos)
            if (len < 0 || pos + 12L + len.toLong() > bytes.size.toLong()) break
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val dataStart = pos + 8
            when (type) {
                "IHDR" -> {
                    if (len < 13) return null
                    width = buf.getInt(dataStart)
                    height = buf.getInt(dataStart + 4)
                    bitDepth = bytes[dataStart + 8].toInt() and 0xFF
                    colorType = bytes[dataStart + 9].toInt() and 0xFF
                    interlace = bytes[dataStart + 12].toInt() and 0xFF
                }
                "PLTE" -> {
                    palette = bytes.copyOfRange(dataStart, dataStart + len)
                }
                "IDAT" -> {
                    idatOut.write(bytes, dataStart, len)
                }
                "IEND" -> break
            }
            pos += 12 + len
        }

        if (width <= 0 || height <= 0 || width > 8192 || height > 8192 || interlace != 0) return null
        if (bitDepth != 8 || idatOut.size() == 0) return null
        val bpp = when (colorType) {
            0 -> 1 // Grayscale
            2 -> 3 // Truecolor RGB
            3 -> 1 // Indexed-color
            4 -> 2 // Grayscale + Alpha
            6 -> 4 // Truecolor RGBA
            else -> return null
        }
        val stride = width * bpp
        val expectedRawBytes = height * (1 + stride)
        if (expectedRawBytes > 64 * 1024 * 1024) return null

        val rawScanlines = ByteArray(expectedRawBytes)
        val inflater = Inflater()
        try {
            inflater.setInput(idatOut.toByteArray())
            var offset = 0
            while (offset < expectedRawBytes && !inflater.finished()) {
                val n = inflater.inflate(rawScanlines, offset, expectedRawBytes - offset)
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    offset += n
                }
            }
            if (offset < expectedRawBytes) return null
        } finally {
            inflater.end()
        }

        val step = max(1, max(width, height) / maxDim.coerceAtLeast(8))
        val outW = max(1, (width + step - 1) / step)
        val outH = max(1, (height + step - 1) / step)
        val outPixels = IntArray(outW * outH)

        var prevRow = ByteArray(stride)
        var curRow = ByteArray(stride)

        for (y in 0 until height) {
            val scanBase = y * (1 + stride)
            val filterType = rawScanlines[scanBase].toInt() and 0xFF
            val rowStart = scanBase + 1
            for (i in 0 until stride) {
                val xByte = rawScanlines[rowStart + i].toInt() and 0xFF
                val a = if (i >= bpp) curRow[i - bpp].toInt() and 0xFF else 0
                val b = prevRow[i].toInt() and 0xFF
                val c = if (i >= bpp) prevRow[i - bpp].toInt() and 0xFF else 0
                val recon = when (filterType) {
                    0 -> xByte
                    1 -> (xByte + a) and 0xFF
                    2 -> (xByte + b) and 0xFF
                    3 -> (xByte + ((a + b) ushr 1)) and 0xFF
                    4 -> (xByte + paethPredictor(a, b, c)) and 0xFF
                    else -> return null
                }
                curRow[i] = recon.toByte()
            }

            if (y % step == 0) {
                val oy = y / step
                if (oy < outH) {
                    var ox = 0
                    var x = 0
                    while (x < width && ox < outW) {
                        val pOff = x * bpp
                        val argb = when (colorType) {
                            0 -> {
                                val g = curRow[pOff].toInt() and 0xFF
                                (0xFF shl 24) or (g shl 16) or (g shl 8) or g
                            }
                            2 -> {
                                val r = curRow[pOff].toInt() and 0xFF
                                val g = curRow[pOff + 1].toInt() and 0xFF
                                val bl = curRow[pOff + 2].toInt() and 0xFF
                                (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                            }
                            3 -> {
                                val pal = palette
                                val idx3 = (curRow[pOff].toInt() and 0xFF) * 3
                                if (pal != null && idx3 + 2 < pal.size) {
                                    val r = pal[idx3].toInt() and 0xFF
                                    val g = pal[idx3 + 1].toInt() and 0xFF
                                    val bl = pal[idx3 + 2].toInt() and 0xFF
                                    (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                                } else {
                                    0xFF000000.toInt()
                                }
                            }
                            4 -> {
                                val g = curRow[pOff].toInt() and 0xFF
                                val al = curRow[pOff + 1].toInt() and 0xFF
                                (al shl 24) or (g shl 16) or (g shl 8) or g
                            }
                            else -> {
                                val r = curRow[pOff].toInt() and 0xFF
                                val g = curRow[pOff + 1].toInt() and 0xFF
                                val bl = curRow[pOff + 2].toInt() and 0xFF
                                val al = curRow[pOff + 3].toInt() and 0xFF
                                (al shl 24) or (r shl 16) or (g shl 8) or bl
                            }
                        }
                        outPixels[oy * outW + ox] = argb
                        ox++
                        x += step
                    }
                }
            }
            val tmp = prevRow
            prevRow = curRow
            curRow = tmp
        }

        return DecodedArgbGrid(outW, outH, outPixels)
    }

    private fun paethPredictor(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = abs(p - a)
        val pb = abs(p - b)
        val pc = abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    internal fun decodeBmpSampled(bytes: ByteArray, maxDim: Int = MAX_SAMPLE_DIM): DecodedArgbGrid? {
        if (!isBmpMagic(bytes)) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val pixelOffset = buf.getInt(10)
        val dibSize = buf.getInt(14)
        if (dibSize < 40 || pixelOffset < 54 || pixelOffset >= bytes.size) return null
        val width = buf.getInt(18)
        val rawHeight = buf.getInt(22)
        val topDown = rawHeight < 0
        val height = abs(rawHeight)
        val bpp = buf.getShort(28).toInt() and 0xFFFF
        val compression = buf.getInt(30)
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) return null
        if ((bpp != 24 && bpp != 32) || (compression != 0 && compression != 3)) return null

        val bytesPerPixel = bpp / 8
        val rowStride = ((width * bytesPerPixel + 3) / 4) * 4
        if (pixelOffset.toLong() + rowStride.toLong() * height.toLong() > bytes.size.toLong()) return null

        val step = max(1, max(width, height) / maxDim.coerceAtLeast(8))
        val outW = max(1, (width + step - 1) / step)
        val outH = max(1, (height + step - 1) / step)
        val outPixels = IntArray(outW * outH)

        var oy = 0
        var y = 0
        while (y < height && oy < outH) {
            val srcRow = if (topDown) y else (height - 1 - y)
            val rowBase = pixelOffset + srcRow * rowStride
            var ox = 0
            var x = 0
            while (x < width && ox < outW) {
                val p = rowBase + x * bytesPerPixel
                val bl = bytes[p].toInt() and 0xFF
                val g = bytes[p + 1].toInt() and 0xFF
                val r = bytes[p + 2].toInt() and 0xFF
                val al = if (bytesPerPixel == 4) (bytes[p + 3].toInt() and 0xFF) else 0xFF
                outPixels[oy * outW + ox] = (al shl 24) or (r shl 16) or (g shl 8) or bl
                ox++
                x += step
            }
            oy++
            y += step
        }

        return DecodedArgbGrid(outW, outH, outPixels)
    }

    /**
     * Pure-Kotlin lossless RGBA PNG encoder (works in both Android and pure-JVM unit tests).
     */
    fun encodeArgbToPng(pixels: IntArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0 && pixels.size >= width * height) { "Invalid ARGB dimensions" }
        val rawScanlines = ByteArray(height * (1 + width * 4))
        for (y in 0 until height) {
            val rowStart = y * (1 + width * 4)
            rawScanlines[rowStart] = 0 // Filter type 0 (None)
            var pOut = rowStart + 1
            val srcOff = y * width
            for (x in 0 until width) {
                val argb = pixels[srcOff + x]
                rawScanlines[pOut++] = ((argb ushr 16) and 0xFF).toByte()
                rawScanlines[pOut++] = ((argb ushr 8) and 0xFF).toByte()
                rawScanlines[pOut++] = (argb and 0xFF).toByte()
                rawScanlines[pOut++] = ((argb ushr 24) and 0xFF).toByte()
            }
        }

        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        val compressed = try {
            deflater.setInput(rawScanlines)
            deflater.finish()
            val bos = ByteArrayOutputStream(rawScanlines.size / 2 + 64)
            val tmp = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(tmp)
                if (n > 0) bos.write(tmp, 0, n) else break
            }
            bos.toByteArray()
        } finally {
            deflater.end()
        }

        val out = ByteArrayOutputStream(compressed.size + 64)
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        fun writeChunk(type: String, data: ByteArray) {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            val lenBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array()
            out.write(lenBytes)
            out.write(typeBytes)
            out.write(data)
            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data)
            val crcBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(crc.value.toInt()).array()
            out.write(crcBytes)
        }

        val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(width)
            putInt(height)
            put(8.toByte()) // bit depth 8
            put(6.toByte()) // RGBA
            put(0.toByte())
            put(0.toByte())
            put(0.toByte())
        }.array()

        writeChunk("IHDR", ihdr)
        writeChunk("IDAT", compressed)
        writeChunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
