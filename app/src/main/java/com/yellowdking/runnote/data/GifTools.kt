package com.yellowdking.runnote.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val MAX_VIDEO_GIF_DURATION_MS: Long = 60_000L

data class GifEncodePlan(
    val outWidth: Int,
    val outHeight: Int,
    val frameCount: Int,
    val stepUs: Long,
    val delayCs: Int,
)

data class GifHeaderMeta(
    val isGif: Boolean,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val totalDurationMs: Int,
) {
    val isAnimated: Boolean get() = isGif && frameCount > 1
}

private val BAYER_4X4: Array<IntArray> = arrayOf(
    intArrayOf(-7, 1, -5, 3),
    intArrayOf(5, -3, 7, -1),
    intArrayOf(-4, 4, -6, 2),
    intArrayOf(8, 0, 6, -2),
)

private val GLOBAL_GIF_PALETTE_768: ByteArray by lazy {
    val pal = ByteArray(256 * 3)
    var idx = 0
    for (r in 0 until 6) {
        val rv = ((r * 255.0) / 5.0).roundToInt()
        for (g in 0 until 8) {
            val gv = ((g * 255.0) / 7.0).roundToInt()
            for (b in 0 until 5) {
                val bv = ((b * 255.0) / 4.0).roundToInt()
                pal[idx * 3] = rv.toByte()
                pal[idx * 3 + 1] = gv.toByte()
                pal[idx * 3 + 2] = bv.toByte()
                idx++
            }
        }
    }
    for (i in 0 until 15) {
        val v = (((i + 1) * 255.0) / 16.0).roundToInt()
        pal[idx * 3] = v.toByte()
        pal[idx * 3 + 1] = v.toByte()
        pal[idx * 3 + 2] = v.toByte()
        idx++
    }
    pal[255 * 3] = 0
    pal[255 * 3 + 1] = 0
    pal[255 * 3 + 2] = 0
    pal
}

fun isGifBytes(bytes: ByteArray, mime: String = ""): Boolean {
    if (bytes.size >= 6 &&
        bytes[0] == 0x47.toByte() &&
        bytes[1] == 0x49.toByte() &&
        bytes[2] == 0x46.toByte() &&
        bytes[3] == 0x38.toByte()
    ) {
        return true
    }
    return mime.trim().equals("image/gif", ignoreCase = true) && bytes.isNotEmpty()
}

fun parseGifMeta(bytes: ByteArray): GifHeaderMeta {
    if (bytes.size < 14 || !isGifBytes(bytes)) {
        return GifHeaderMeta(false, 0, 0, 0, 0)
    }
    val width = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
    val height = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
    if (width <= 0 || height <= 0) {
        return GifHeaderMeta(false, 0, 0, 0, 0)
    }
    val packed = bytes[10].toInt() and 0xFF
    var pos = 13
    if ((packed and 0x80) != 0) {
        val gctSize = 3 * (1 shl ((packed and 0x07) + 1))
        pos += gctSize
    }
    var frames = 0
    var totalCs = 0
    var pendingDelayCs = 8

    fun skipSubBlocks(start: Int): Int {
        var p = start
        while (p < bytes.size) {
            val len = bytes[p].toInt() and 0xFF
            p++
            if (len == 0) break
            p += len
        }
        return p
    }

    while (pos < bytes.size && frames < 4096) {
        val marker = bytes[pos].toInt() and 0xFF
        pos++
        when (marker) {
            0x3B -> break
            0x21 -> {
                if (pos >= bytes.size) break
                val label = bytes[pos].toInt() and 0xFF
                pos++
                if (label == 0xF9 && pos + 5 < bytes.size) {
                    val blkSize = bytes[pos].toInt() and 0xFF
                    if (blkSize == 4) {
                        val dLo = bytes[pos + 2].toInt() and 0xFF
                        val dHi = bytes[pos + 3].toInt() and 0xFF
                        val cs = dLo or (dHi shl 8)
                        pendingDelayCs = if (cs >= 2) cs else 8
                    }
                    pos = skipSubBlocks(pos)
                } else {
                    pos = skipSubBlocks(pos)
                }
            }
            0x2C -> {
                if (pos + 9 > bytes.size) break
                val imgPacked = bytes[pos + 8].toInt() and 0xFF
                pos += 9
                if ((imgPacked and 0x80) != 0) {
                    val lctSize = 3 * (1 shl ((imgPacked and 0x07) + 1))
                    pos += lctSize
                }
                if (pos >= bytes.size) break
                pos++ // LZW minimum code size
                pos = skipSubBlocks(pos)
                frames++
                totalCs += pendingDelayCs
                pendingDelayCs = 8
            }
            else -> break
        }
    }
    return GifHeaderMeta(
        isGif = true,
        width = width,
        height = height,
        frameCount = frames,
        totalDurationMs = (totalCs * 10).coerceAtLeast(if (frames > 1) frames * 80 else 0),
    )
}

fun computeAdaptiveGifPlan(width: Int, height: Int, durationMs: Long): GifEncodePlan {
    if (durationMs <= 0L || width <= 0 || height <= 0 || width > 16384 || height > 16384) {
        throw IllegalArgumentException("无法读取视频")
    }
    if (durationMs >= MAX_VIDEO_GIF_DURATION_MS) {
        throw IllegalArgumentException("仅支持低于 60 秒的视频")
    }
    val durSec = durationMs / 1000.0
    val (maxEdge, targetFps) = when {
        durSec <= 10.0 -> 480 to 10
        durSec <= 25.0 -> 420 to 8
        else -> 360 to 5
    }
    val srcW = max(2, width)
    val srcH = max(2, height)
    val scale = min(1.0, maxEdge.toDouble() / max(srcW, srcH).toDouble())
    val outW = max(2, ((srcW * scale) / 2.0).roundToInt() * 2)
    val outH = max(2, ((srcH * scale) / 2.0).roundToInt() * 2)
    val frameCount = (durSec * targetFps).roundToInt().coerceIn(2, 240)
    val stepUs = ((durationMs * 1000L) / frameCount.toLong()).coerceAtLeast(20_000L)
    val delayCs = ((durSec / frameCount.toDouble()) * 100.0).roundToInt().coerceAtLeast(2)
    return GifEncodePlan(
        outWidth = outW,
        outHeight = outH,
        frameCount = frameCount,
        stepUs = stepUs,
        delayCs = delayCs,
    )
}

private fun quantizePixelDithered(r: Int, g: Int, b: Int, x: Int, y: Int): Int {
    val d = BAYER_4X4[y and 3][x and 3]
    val rc = (r + d * 2).coerceIn(0, 255)
    val gc = (g + d * 2).coerceIn(0, 255)
    val bc = (b + d * 2).coerceIn(0, 255)
    if (abs(r - g) <= 4 && abs(g - b) <= 4) {
        val gi = ((gc * 16.0) / 255.0).roundToInt()
        if (gi <= 0) return 0
        if (gi >= 16) return 239
        return 239 + gi
    }
    val ri = ((rc * 5.0) / 255.0).roundToInt()
    val gi = ((gc * 7.0) / 255.0).roundToInt()
    val bi = ((bc * 4.0) / 255.0).roundToInt()
    return ri * 40 + gi * 5 + bi
}

private fun lzwEncodeIndices(indices: ByteArray, out: ByteArrayOutputStream, tableScratch: IntArray) {
    val clearCode = 256
    val eoiCode = 257
    out.write(8)
    tableScratch.fill(-1)

    var codeSize = 9
    var nextCode = 258
    var bitBuf = 0
    var bitCount = 0
    val subBlock = ByteArray(255)
    var subLen = 0

    fun flushSub() {
        if (subLen > 0) {
            out.write(subLen)
            out.write(subBlock, 0, subLen)
            subLen = 0
        }
    }

    fun emit(code: Int) {
        bitBuf = bitBuf or (code shl bitCount)
        bitCount += codeSize
        while (bitCount >= 8) {
            subBlock[subLen++] = (bitBuf and 0xFF).toByte()
            if (subLen == 255) flushSub()
            bitBuf = bitBuf ushr 8
            bitCount -= 8
        }
    }

    emit(clearCode)
    if (indices.isNotEmpty()) {
        var prefix = indices[0].toInt() and 0xFF
        for (i in 1 until indices.size) {
            val k = indices[i].toInt() and 0xFF
            val slot = (prefix shl 8) or k
            val hit = tableScratch[slot]
            if (hit != -1) {
                prefix = hit
            } else {
                emit(prefix)
                if (nextCode < 4096) {
                    tableScratch[slot] = nextCode
                    if (nextCode == (1 shl codeSize) && codeSize < 12) {
                        codeSize++
                    }
                    nextCode++
                } else {
                    emit(clearCode)
                    tableScratch.fill(-1)
                    codeSize = 9
                    nextCode = 258
                }
                prefix = k
            }
        }
        emit(prefix)
    }
    emit(eoiCode)
    if (bitCount > 0) {
        subBlock[subLen++] = (bitBuf and 0xFF).toByte()
    }
    flushSub()
    out.write(0)
}

class Gif89aStreamingEncoder(
    val width: Int,
    val height: Int,
) {
    init {
        require(width in 1..4096 && height in 1..4096 && width.toLong() * height.toLong() <= 4_194_304L) {
            "GIF 尺寸超出限制"
        }
    }

    private val out = ByteArrayOutputStream(64 * 1024)
    private val indicesBuf = ByteArray(width * height)
    private val lzwTable = IntArray(4096 * 256)
    private var prevRgb: ByteArray? = null
    private var frameIdx = 0

    init {
        out.write(byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61)) // GIF89a
        writeU16(width)
        writeU16(height)
        out.write(byteArrayOf(0xF7.toByte(), 0x00, 0x00))
        out.write(GLOBAL_GIF_PALETTE_768)
        // NETSCAPE2.0 infinite loop
        out.write(
            byteArrayOf(
                0x21, 0xFF.toByte(), 0x0B,
                0x4E, 0x45, 0x54, 0x53, 0x43, 0x41, 0x50, 0x45, 0x32, 0x2E, 0x30,
                0x03, 0x01, 0x00, 0x00, 0x00,
            )
        )
    }

    private fun writeU16(v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    fun addArgbPixels(argb: IntArray, delayCs: Int) {
        check(frameIdx < 1000) { "GIF 帧数超出上限" }
        require(argb.size >= width * height) { "像素缓冲尺寸不足" }
        val pal = GLOBAL_GIF_PALETTE_768
        val isFirst = frameIdx == 0 || prevRgb == null
        val prev = prevRgb ?: ByteArray(width * height * 3).also { prevRgb = it }

        var p = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val px = argb[p]
                val a = (px ushr 24) and 0xFF
                val r = if (a < 128) 255 else ((px ushr 16) and 0xFF)
                val g = if (a < 128) 255 else ((px ushr 8) and 0xFF)
                val b = if (a < 128) 255 else (px and 0xFF)
                val off3 = p * 3

                val pr = prev[off3].toInt() and 0xFF
                val pg = prev[off3 + 1].toInt() and 0xFF
                val pb = prev[off3 + 2].toInt() and 0xFF

                if (!isFirst && abs(r - pr) <= 5 && abs(g - pg) <= 5 && abs(b - pb) <= 5) {
                    indicesBuf[p] = 255.toByte()
                } else {
                    val q = quantizePixelDithered(r, g, b, x, y)
                    indicesBuf[p] = q.toByte()
                    prev[off3] = pal[q * 3]
                    prev[off3 + 1] = pal[q * 3 + 1]
                    prev[off3 + 2] = pal[q * 3 + 2]
                }
                p++
            }
        }

        val gcePacked = if (isFirst) 0x04 else 0x05
        val effDelay = delayCs.coerceIn(2, 65535)
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, gcePacked.toByte()))
        writeU16(effDelay)
        out.write(byteArrayOf(0xFF.toByte(), 0x00))

        out.write(0x2C)
        writeU16(0)
        writeU16(0)
        writeU16(width)
        writeU16(height)
        out.write(0x00)

        lzwEncodeIndices(indicesBuf, out, lzwTable)
        frameIdx++
    }

    fun finish(): ByteArray {
        out.write(0x3B)
        return out.toByteArray()
    }
}

suspend fun convertVideoUriToGifBytes(context: Context, uri: Uri): ByteArray {
    val retriever = MediaMetadataRetriever()
    try {
        coroutineContext.ensureActive()
        retriever.setDataSource(context, uri)
        val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        if (rawW <= 0 || rawH <= 0) {
            throw IllegalArgumentException("无法读取视频")
        }
        val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val orientedW = if (rot == 90 || rot == 270) rawH else rawW
        val orientedH = if (rot == 90 || rot == 270) rawW else rawH

        val plan = computeAdaptiveGifPlan(orientedW, orientedH, durMs)
        val encoder = Gif89aStreamingEncoder(plan.outWidth, plan.outHeight)
        val argbBuf = IntArray(plan.outWidth * plan.outHeight)
        var addedFrames = 0

        for (i in 0 until plan.frameCount) {
            coroutineContext.ensureActive()
            val tUs = (i.toLong() * plan.stepUs).coerceAtMost((durMs * 1000L - 10_000L).coerceAtLeast(0L))
            val rawBmp: Bitmap = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, plan.outWidth, plan.outHeight)
                    ?: retriever.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, plan.outWidth, plan.outHeight)
            } else {
                retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }) ?: continue

            val exactBmp = if (rawBmp.width == plan.outWidth && rawBmp.height == plan.outHeight) {
                rawBmp
            } else {
                val scaled = Bitmap.createScaledBitmap(rawBmp, plan.outWidth, plan.outHeight, true)
                if (scaled !== rawBmp) rawBmp.recycle()
                scaled
            }
            try {
                coroutineContext.ensureActive()
                exactBmp.getPixels(argbBuf, 0, plan.outWidth, 0, 0, plan.outWidth, plan.outHeight)
            } finally {
                exactBmp.recycle()
            }
            encoder.addArgbPixels(argbBuf, plan.delayCs)
            addedFrames++
        }

        if (addedFrames == 0) {
            throw IllegalArgumentException("视频解码失败")
        }
        return encoder.finish()
    } finally {
        runCatching { retriever.release() }
    }
}
