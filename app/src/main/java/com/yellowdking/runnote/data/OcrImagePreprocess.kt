package com.yellowdking.runnote.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

internal object OcrImagePreprocess {
    private const val MAX_OCR_UPLOAD_BYTES: Int = 8 * 1024 * 1024
    private const val MAX_STANDARD_LONG_EDGE: Int = 3840
    private const val MAX_SLICE_SHORT_EDGE: Int = 1440
    private const val MAX_SLICE_LONG_EDGE: Int = 16384
    private const val SLICE_MIN_LONG_EDGE: Int = 2560
    private const val SLICE_ASPECT_RATIO: Double = 2.8

    fun isPdfPayload(rawBytes: ByteArray, mime: String): Boolean {
        if (mime.trim().equals("application/pdf", ignoreCase = true)) return true
        return rawBytes.size >= 5 &&
            rawBytes[0] == '%'.code.toByte() &&
            rawBytes[1] == 'P'.code.toByte() &&
            rawBytes[2] == 'D'.code.toByte() &&
            rawBytes[3] == 'F'.code.toByte() &&
            rawBytes[4] == '-'.code.toByte()
    }

    fun isRotated90Or270(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE

    fun isLongScreenshotDims(width: Int, height: Int): Boolean {
        val longSide = max(width, height)
        val shortSide = minOf(width, height)
        return shortSide > 0 &&
            longSide > SLICE_MIN_LONG_EDGE &&
            longSide.toDouble() / shortSide.toDouble() >= SLICE_ASPECT_RATIO
    }

    fun computeTargetOcrScale(orientedW: Int, orientedH: Int): Float {
        val longSide = max(orientedW, orientedH)
        val shortSide = minOf(orientedW, orientedH)
        if (longSide <= 0 || shortSide <= 0) return 1f
        return if (isLongScreenshotDims(orientedW, orientedH)) {
            minOf(
                1f,
                MAX_SLICE_SHORT_EDGE.toFloat() / shortSide.toFloat(),
                MAX_SLICE_LONG_EDGE.toFloat() / longSide.toFloat(),
            )
        } else {
            minOf(1f, MAX_STANDARD_LONG_EDGE.toFloat() / longSide.toFloat())
        }
    }

    fun isLongScreenshot(rawBytes: ByteArray): Boolean {
        if (rawBytes.isEmpty() || isPdfPayload(rawBytes, "")) return false
        return try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val orientedW = if (isRotated90Or270(orientation)) boundsOpts.outHeight else boundsOpts.outWidth
            val orientedH = if (isRotated90Or270(orientation)) boundsOpts.outWidth else boundsOpts.outHeight
            isLongScreenshotDims(orientedW, orientedH)
        } catch (_: Throwable) {
            false
        }
    }

    fun preprocessImageForOcr(rawBytes: ByteArray, mime: String): Pair<ByteArray, String> {
        if (isPdfPayload(rawBytes, mime)) {
            return rawBytes to "application/pdf"
        }
        return try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) {
                return rawBytes to mime
            }

            val rotated = isRotated90Or270(orientation)
            val orientedW = if (rotated) srcH else srcW
            val orientedH = if (rotated) srcW else srcH
            val targetScale = computeTargetOcrScale(orientedW, orientedH)

            val needsOrient = orientation != ExifInterface.ORIENTATION_NORMAL &&
                orientation != ExifInterface.ORIENTATION_UNDEFINED
            if (!needsOrient && targetScale >= 0.9999f && rawBytes.size <= MAX_OCR_UPLOAD_BYTES) {
                return rawBytes to mime
            }

            val orientedLong = max(orientedW, orientedH)
            val targetLong = max(1, (orientedLong * targetScale).toInt())
            val sampleLimit = max(targetLong, (targetLong * 1.25).toInt())
            var inSample = 1
            while (orientedLong / inSample > sampleLimit) {
                inSample *= 2
            }
            var decoded: Bitmap? = null
            var curSample = inSample
            while (decoded == null) {
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = curSample }
                try {
                    decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                        ?: return rawBytes to mime
                } catch (oom: OutOfMemoryError) {
                    if (orientedLong / curSample <= 512) throw oom
                    curSample *= 2
                }
            }
            var bmp = decoded!!

            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
            }
            val bmpOrientedW = if (rotated) bmp.height else bmp.width
            val bmpOrientedH = if (rotated) bmp.width else bmp.height
            val postDecodeScale = computeTargetOcrScale(bmpOrientedW, bmpOrientedH)
            if (postDecodeScale < 0.9999f) {
                matrix.postScale(postDecodeScale, postDecodeScale)
            }
            if (!matrix.isIdentity) {
                val transformed = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
                if (transformed !== bmp) {
                    bmp.recycle()
                    bmp = transformed
                }
            }

            val out = ByteArrayOutputStream()
            val isPng = mime.contains("png", ignoreCase = true) && bmp.hasAlpha()
            if (isPng) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (out.size() <= MAX_OCR_UPLOAD_BYTES) {
                    bmp.recycle()
                    return out.toByteArray() to "image/png"
                }
                out.reset()
            }
            var quality = 90
            while (quality >= 50) {
                out.reset()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= MAX_OCR_UPLOAD_BYTES) break
                quality -= 10
            }
            bmp.recycle()
            val finalBytes = out.toByteArray()
            if (finalBytes.isNotEmpty()) finalBytes to "image/jpeg" else rawBytes to mime
        } catch (_: Throwable) {
            rawBytes to mime
        }
    }

    fun parseZonesJsonBatch(
        decoded: String,
        batchPages: List<Int>,
    ): List<PageZonePiece> {
        val firstP = batchPages.firstOrNull() ?: 1
        val lastP = batchPages.lastOrNull() ?: firstP
        val obj = runCatching { RunNoteJson.parseToJsonElement(decoded) as? JsonObject }.getOrNull()
            ?: return listOf(PageZonePiece(origPage = firstP, origEndPage = lastP, mainText = decoded.trim(), mainMarkdown = decoded.trim()))

        val topText = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
        val topMd = obj["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
        val zonesObj = obj["zones"] as? JsonObject
        if (zonesObj == null) {
            return listOf(
                PageZonePiece(
                    origPage = firstP,
                    origEndPage = lastP,
                    mainText = topText,
                    mainMarkdown = topMd.ifBlank { topText },
                )
            )
        }

        val mainObj = zonesObj["main"] as? JsonObject
        val headerObj = zonesObj["header"] as? JsonObject
        val footerObj = zonesObj["footer"] as? JsonObject

        val mainBatchTxt = mainObj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim().ifBlank { topText }
        val mainBatchMd = mainObj?.get("markdown")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim().ifBlank { topMd.ifBlank { mainBatchTxt } }
        val headerBatchTxt = headerObj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
        val footerBatchTxt = footerObj?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()

        val mainPagesArr = mainObj?.get("pages") as? JsonArray
        if (mainPagesArr != null && mainPagesArr.isNotEmpty()) {
            val headerByPage = HashMap<Int, String>()
            (headerObj?.get("pages") as? JsonArray)?.forEach { el ->
                val pObj = el as? JsonObject ?: return@forEach
                val pn = pObj["page"]?.jsonPrimitive?.intOrNull ?: return@forEach
                headerByPage[pn] = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
            }
            val footerByPage = HashMap<Int, String>()
            (footerObj?.get("pages") as? JsonArray)?.forEach { el ->
                val pObj = el as? JsonObject ?: return@forEach
                val pn = pObj["page"]?.jsonPrimitive?.intOrNull ?: return@forEach
                footerByPage[pn] = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
            }
            val out = ArrayList<PageZonePiece>(mainPagesArr.size)
            for ((idx, el) in mainPagesArr.withIndex()) {
                val pObj = el as? JsonObject ?: continue
                val pNum = pObj["page"]?.jsonPrimitive?.intOrNull ?: batchPages.getOrElse(idx) { firstP + idx }
                val pTxt = pObj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
                val pMd = pObj["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().replace("\r\n", "\n").trim()
                out.add(
                    PageZonePiece(
                        origPage = pNum,
                        origEndPage = pNum,
                        mainText = pTxt,
                        mainMarkdown = pMd.ifBlank { pTxt },
                        headerText = headerByPage[pNum] ?: if (idx == 0 && headerByPage.isEmpty()) headerBatchTxt else "",
                        footerText = footerByPage[pNum] ?: if (idx == 0 && footerByPage.isEmpty()) footerBatchTxt else "",
                    )
                )
            }
            if (out.isNotEmpty()) return out
        }

        return listOf(
            PageZonePiece(
                origPage = firstP,
                origEndPage = lastP,
                mainText = mainBatchTxt,
                mainMarkdown = mainBatchMd,
                headerText = headerBatchTxt,
                footerText = footerBatchTxt,
            )
        )
    }
}
