package com.yellowdking.runnote.core.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import com.yellowdking.runnote.data.DocAttachmentData
import com.yellowdking.runnote.data.LinkedDiagramEmbed
import com.yellowdking.runnote.data.MindMapNode
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.OfficeCodec
import com.yellowdking.runnote.data.RunNoteJson
import com.yellowdking.runnote.data.SketchStroke
import com.yellowdking.runnote.data.TopologyGroup
import com.yellowdking.runnote.data.TopologyLink
import com.yellowdking.runnote.data.TopologyNode
import com.yellowdking.runnote.data.VaultLockedException
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.VideoAttachmentData
import com.yellowdking.runnote.data.VoiceClipData
import com.yellowdking.runnote.data.formatAudioDurationMs
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.isGfmTableSeparator
import com.yellowdking.runnote.data.parseGfmTableCells
import com.yellowdking.runnote.data.parseImageAltMeta
import com.yellowdking.runnote.data.parseLinkedDiagramEmbeds
import com.yellowdking.runnote.data.parseTextDocAttachments
import com.yellowdking.runnote.data.parseTextVideoAttachments
import com.yellowdking.runnote.data.parseTextVoiceClips
import com.yellowdking.runnote.data.parseVoiceNoteContent
import com.yellowdking.runnote.data.sanitizeTextNoteContent
import com.yellowdking.runnote.ui.editors.SketchShapeItem
import com.yellowdking.runnote.ui.editors.decodeSampledImageBitmap
import com.yellowdking.runnote.ui.editors.renderSketchBitmap
import com.yellowdking.runnote.ui.theme.parseHexColor
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

object NotePdfImageExporter {
    const val CANVAS_WIDTH_PX: Int = 1240
    const val A4_WIDTH_PX: Int = 1240
    const val A4_HEIGHT_PX: Int = 1754
    const val MAX_LONG_IMAGE_HEIGHT_PX: Int = 14_000

    private const val PAGE_PAD_X: Float = 64f
    private const val CONTENT_WIDTH_PX: Int = 1112 // 1240 - 64 * 2
    private const val A4_MARGIN_TOP_PX: Int = 88
    private const val A4_MARGIN_BOTTOM_PX: Int = 96
    private const val A4_SLICE_MAX_HEIGHT_PX: Int = A4_HEIGHT_PX - A4_MARGIN_TOP_PX - A4_MARGIN_BOTTOM_PX // 1570

    private const val COLOR_PAPER_BG: Int = 0xFFE8EFEF.toInt()
    private const val COLOR_CARD_BG: Int = 0xFFDFE9EA.toInt()
    private const val COLOR_TABLE_HEAD_BG: Int = 0xFFD5E1E2.toInt()
    private const val COLOR_BORDER: Int = 0xFFAABEC1.toInt()
    private const val COLOR_TEXT_PRIMARY: Int = 0xFF162A2E.toInt()
    private const val COLOR_TEXT_SECONDARY: Int = 0xFF415B60.toInt()
    private const val COLOR_TEXT_MUTED: Int = 0xFF688287.toInt()
    private const val COLOR_ACCENT: Int = 0xFF2E8B8A.toInt()
    private const val COLOR_ACCENT_SOFT: Int = 0xFFCBE4E3.toInt()
    private const val COLOR_HIGHLIGHT_BG: Int = 0x47C4884E
    private const val COLOR_CODE_BG: Int = 0xFFD1DDDE.toInt()
    private const val COLOR_PDF_BADGE: Int = 0xFFC6585A.toInt()
    private const val COLOR_AMBER: Int = 0xFFC4884E.toInt()
    private const val COLOR_BLUE: Int = 0xFF387CA6.toInt()

    private val INLINE_IMG_RE = Regex("""!\[([^\]]*)\]\(asset://([A-Za-z0-9_-]+)\)""")
    private val INLINE_VOICE_RE = Regex("""!\[([^\]]*)\]\(voice://([A-Za-z0-9_-]+)\)""")
    private val INLINE_DOC_RE = Regex("""!\[([^\]]*)\]\(doc://([A-Za-z0-9_-]+)\)""")
    private val INLINE_VIDEO_RE = Regex("""!\[([^\]]*)\]\(video://([A-Za-z0-9_-]+)\)""")
    private val ORDERED_LIST_RE = Regex("""^(\d+)\.\s+(.*)$""")
    private val HR_LINE_RE = Regex("""^(-{3,}|\*{3,}|_{3,})\s*$""")
    private val HEADING_BREAK_RE = Regex("""^#{1,3}\s+.*$""")

    fun safeExportFileName(note: Note, extWithDot: String): String {
        val base = note.title.trim()
            .ifEmpty { "润记笔记" }
            .replace(Regex("""[<>:"/\\|?*\x00-\x1F]"""), "_")
            .take(48)
            .trim()
            .ifEmpty { "润记笔记" }
        return "$base$extWithDot"
    }

    /**
     * Pure-JVM smart page-break row finder scanning `rowLuminance` (`0..255` per horizontal row)
     * upward from `startY + maxSliceHeight` to locate an inter-line / inter-paragraph whitespace band
     * (`>= whiteThreshold`) without cutting dark text glyphs in half.
     */
    fun findCleanBreakRow(
        rowLuminance: IntArray,
        startY: Int,
        maxSliceHeight: Int,
        minSliceHeight: Int = (maxSliceHeight * 0.45f).toInt().coerceAtLeast(1),
        whiteThreshold: Int = 235,
    ): Int {
        val totalHeight = rowLuminance.size
        val safeStart = startY.coerceAtLeast(0)
        val safeMax = maxSliceHeight.coerceAtLeast(1)
        if (safeStart >= totalHeight) return totalHeight
        if (safeStart + safeMax >= totalHeight) return totalHeight

        val idealEnd = (safeStart + safeMax).coerceAtMost(totalHeight - 1)
        val floorY = (safeStart + minSliceHeight.coerceIn(1, safeMax)).coerceAtMost(idealEnd)

        var fallbackNarrowBreak = -1
        var y = idealEnd
        while (y >= floorY) {
            if (rowLuminance[y] < whiteThreshold) {
                y--
                continue
            }
            val bandBottom = y
            while (y >= floorY && rowLuminance[y] >= whiteThreshold) {
                y--
            }
            val bandTop = y + 1
            val bandHeight = bandBottom - bandTop + 1
            if (bandHeight >= 6) {
                val chosen = min(bandBottom, max(bandTop + 3, (bandTop + bandBottom) / 2))
                return chosen.coerceAtLeast(safeStart + 1)
            }
            if (fallbackNarrowBreak < 0) {
                fallbackNarrowBreak = (bandTop + bandBottom) / 2
            }
        }

        if (fallbackNarrowBreak > safeStart) {
            return fallbackNarrowBreak
        }

        val denseFloor = max(floorY, idealEnd - 180)
        var bestRow = idealEnd
        var bestLum = -1
        for (r in idealEnd downTo denseFloor) {
            val lum = rowLuminance[r]
            if (lum > bestLum) {
                bestLum = lum
                bestRow = r
            }
        }
        return bestRow.coerceAtLeast(safeStart + 1)
    }

    /**
     * Computes per-row brightness scores on [bitmap] and delegates to [findCleanBreakRow]
     * so A4 PDF pagination never slices across text baselines or card headers.
     */
    fun findBestPageBreakY(
        bitmap: Bitmap,
        startY: Int,
        maxSliceHeight: Int = A4_SLICE_MAX_HEIGHT_PX,
        horizontalMarginPx: Int = 48,
    ): Int {
        val totalH = bitmap.height
        if (startY + maxSliceHeight >= totalH) return totalH
        val rowLuminance = computeBitmapRowLuminance(bitmap, horizontalMarginPx)
        return findCleanBreakRow(
            rowLuminance = rowLuminance,
            startY = startY,
            maxSliceHeight = maxSliceHeight,
        )
    }

    internal fun computeBitmapRowLuminance(bitmap: Bitmap, horizontalMarginPx: Int = 48): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        val lumArr = IntArray(h)
        if (w <= 0 || h <= 0) return lumArr

        val xStart = horizontalMarginPx.coerceIn(0, (w - 1).coerceAtLeast(0))
        val xEnd = (w - horizontalMarginPx).coerceIn(xStart + 1, w)
        val rowPixels = IntArray(w)

        for (y in 0 until h) {
            bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
            var minLum = 255
            var secondDarkCount = 0
            var minNonBorderLum = 255
            for (x in xStart until xEnd) {
                val c = rowPixels[x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = (77 * r + 150 * g + 29 * b) ushr 8
                if (lum < minLum) minLum = lum
                if (lum < 215) {
                    secondDarkCount++
                    if (secondDarkCount > 10 && lum < minNonBorderLum) {
                        minNonBorderLum = lum
                    }
                }
            }
            lumArr[y] = if (secondDarkCount <= 10) max(minLum, 240) else min(minLum, minNonBorderLum)
        }
        return lumArr
    }

    private class DrawCommand(
        val top: Float,
        val bottom: Float,
        val draw: (Canvas) -> Unit,
    )

    private class LayoutBuilderContext(
        val vault: VaultManager,
    ) {
        val commands = ArrayList<DrawCommand>()
        var cursorY: Float = 64f

        fun addSpace(px: Float) {
            cursorY += px
        }

        fun emit(height: Float, drawFn: (Canvas, Float) -> Unit) {
            val y0 = cursorY
            val y1 = y0 + max(0f, height)
            commands.add(
                DrawCommand(top = y0, bottom = y1) { canvas ->
                    drawFn(canvas, y0)
                }
            )
            cursorY = y1
        }
    }

    private fun newTextPaint(
        sizePx: Float,
        color: Int = COLOR_TEXT_PRIMARY,
        bold: Boolean = false,
        mono: Boolean = false,
    ): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = sizePx
        this.color = color
        typeface = when {
            mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            mono -> Typeface.MONOSPACE
            bold -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            else -> Typeface.SANS_SERIF
        }
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        widthPx: Int,
        lineMult: Float = 1.38f,
        align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout {
        val safeW = max(40, widthPx)
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, safeW)
            .setAlignment(align)
            .setLineSpacing(0f, lineMult)
            .setIncludePad(false)
            .build()
    }

    private fun buildInlineSpanned(raw: String): CharSequence {
        if (raw.isEmpty()) return ""
        val ssb = SpannableStringBuilder()
        var i = 0
        while (i < raw.length) {
            when {
                raw.startsWith("==", i) -> {
                    val end = raw.indexOf("==", i + 2)
                    if (end > i + 2) {
                        val startOut = ssb.length
                        ssb.append(raw.substring(i + 2, end))
                        ssb.setSpan(BackgroundColorSpan(COLOR_HIGHLIGHT_BG), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 2
                    } else {
                        ssb.append(raw[i])
                        i++
                    }
                }
                raw.startsWith("**", i) -> {
                    val end = raw.indexOf("**", i + 2)
                    if (end > i + 2) {
                        val startOut = ssb.length
                        ssb.append(raw.substring(i + 2, end))
                        ssb.setSpan(StyleSpan(Typeface.BOLD), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 2
                    } else {
                        ssb.append(raw[i])
                        i++
                    }
                }
                raw[i] == '$' && i + 1 < raw.length && raw[i + 1] != '$' && !raw[i + 1].isWhitespace() -> {
                    val end = raw.indexOf('$', i + 1)
                    if (end > i + 1 && !raw[end - 1].isWhitespace()) {
                        val startOut = ssb.length
                        ssb.append(" ${raw.substring(i + 1, end)} ")
                        ssb.setSpan(TypefaceSpan("serif"), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(StyleSpan(Typeface.ITALIC), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(BackgroundColorSpan(COLOR_CODE_BG), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 1
                    } else {
                        ssb.append(raw[i])
                        i++
                    }
                }
                raw[i] == '`' -> {
                    val end = raw.indexOf('`', i + 1)
                    if (end > i + 1) {
                        val startOut = ssb.length
                        ssb.append(" ${raw.substring(i + 1, end)} ")
                        ssb.setSpan(TypefaceSpan("monospace"), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(BackgroundColorSpan(COLOR_CODE_BG), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(ForegroundColorSpan(COLOR_ACCENT), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 1
                    } else {
                        ssb.append(raw[i])
                        i++
                    }
                }
                raw[i] == '*' -> {
                    val end = raw.indexOf('*', i + 1)
                    if (end > i + 1) {
                        val startOut = ssb.length
                        ssb.append(raw.substring(i + 1, end))
                        ssb.setSpan(StyleSpan(Typeface.ITALIC), startOut, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        i = end + 1
                    } else {
                        ssb.append(raw[i])
                        i++
                    }
                }
                else -> {
                    ssb.append(raw[i])
                    i++
                }
            }
        }
        return ssb
    }

    private fun appendHeaderSection(ctx: LayoutBuilderContext, note: Note) {
        val titleStr = note.title.trim().ifEmpty { "未命名笔记" }
        val titlePaint = newTextPaint(sizePx = 44f, color = COLOR_TEXT_PRIMARY, bold = true)
        val titleLayout = buildStaticLayout(titleStr, titlePaint, CONTENT_WIDTH_PX, lineMult = 1.25f)
        ctx.emit(titleLayout.height.toFloat()) { canvas, y0 ->
            canvas.save()
            canvas.translate(PAGE_PAD_X, y0)
            titleLayout.draw(canvas)
            canvas.restore()
        }

        val cleanDate = note.updatedAt.take(16).replace('T', ' ').trim()
        val tags = note.tags.map { it.trim() }.filter { it.isNotEmpty() }
        if (tags.isNotEmpty() || cleanDate.isNotEmpty()) {
            ctx.addSpace(16f)
            val metaText = buildList {
                if (cleanDate.isNotEmpty()) add(cleanDate)
                if (tags.isNotEmpty()) add(tags.joinToString("  ") { "#$it" })
            }.joinToString("   ·   ")
            val metaPaint = newTextPaint(sizePx = 21f, color = COLOR_TEXT_MUTED)
            val metaLayout = buildStaticLayout(metaText, metaPaint, CONTENT_WIDTH_PX, lineMult = 1.3f)
            ctx.emit(metaLayout.height.toFloat()) { canvas, y0 ->
                canvas.save()
                canvas.translate(PAGE_PAD_X, y0)
                metaLayout.draw(canvas)
                canvas.restore()
            }
        }

        ctx.addSpace(24f)
        ctx.emit(2f) { canvas, y0 ->
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_BORDER
                strokeWidth = 2f
            }
            canvas.drawLine(PAGE_PAD_X, y0 + 1f, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + 1f, linePaint)
        }
        ctx.addSpace(28f)
    }

    private fun appendDocCardBlock(ctx: LayoutBuilderContext, doc: DocAttachmentData) {
        val isPdf = doc.isPdf
        val badgeText = when {
            isPdf -> "PDF"
            doc.docKind == "sheet" -> "表格"
            doc.docKind == "ppt" -> "演示"
            else -> "文档"
        }
        val badgeColor = when {
            isPdf -> COLOR_PDF_BADGE
            doc.docKind == "sheet" -> COLOR_ACCENT
            doc.docKind == "ppt" -> COLOR_AMBER
            else -> COLOR_BLUE
        }
        val sizeStr = OfficeCodec.formatDocSize(doc.sizeBytes)
        val effPages = if (isPdf && doc.pageCount <= 0 && doc.assetId.isNotBlank()) {
            runCatching { OfficeCodec.inspectPdfPageCount(ctx.vault.getAssetBytes(doc.assetId).first) }.getOrDefault(0)
        } else {
            doc.pageCount
        }
        val subLine = buildList {
            if (isPdf && effPages > 0) add("${effPages} 页")
            if (sizeStr.isNotEmpty()) add(sizeStr)
        }.joinToString(" · ")

        val cardH = if (subLine.isNotEmpty()) 96f else 78f
        ctx.emit(cardH) { canvas, y0 ->
            val rect = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + cardH)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 2f }
            canvas.drawRoundRect(rect, 22f, 22f, fillPaint)
            canvas.drawRoundRect(rect, 22f, 22f, borderPaint)

            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = (badgeColor and 0x00FFFFFF) or (0x26 shl 24)
                style = Paint.Style.FILL
            }
            val bTxtPaint = newTextPaint(sizePx = 20f, color = badgeColor, bold = true)
            val bw = bTxtPaint.measureText(badgeText) + 28f
            val bh = 40f
            val bx = PAGE_PAD_X + 22f
            val by = y0 + (cardH - bh) * 0.5f
            canvas.drawRoundRect(RectF(bx, by, bx + bw, by + bh), 12f, 12f, badgePaint)
            val textBaseY = by + (bh - (bTxtPaint.descent() - bTxtPaint.ascent())) * 0.5f - bTxtPaint.ascent()
            canvas.drawText(badgeText, bx + 14f, textBaseY, bTxtPaint)

            val nameX = bx + bw + 20f
            val maxNameW = (PAGE_PAD_X + CONTENT_WIDTH_PX - nameX - 24f).coerceAtLeast(100f)
            val namePaint = newTextPaint(sizePx = 25f, color = COLOR_TEXT_PRIMARY, bold = true)
            val ellipsized = android.text.TextUtils.ellipsize(
                doc.fileName.ifBlank { "文档" },
                namePaint,
                maxNameW,
                android.text.TextUtils.TruncateAt.END,
            ).toString()

            if (subLine.isNotEmpty()) {
                canvas.drawText(ellipsized, nameX, y0 + 44f, namePaint)
                val subPaint = newTextPaint(sizePx = 20f, color = COLOR_TEXT_MUTED)
                canvas.drawText(subLine, nameX, y0 + 74f, subPaint)
            } else {
                val cy = y0 + (cardH - (namePaint.descent() - namePaint.ascent())) * 0.5f - namePaint.ascent()
                canvas.drawText(ellipsized, nameX, cy, namePaint)
            }
        }
        ctx.addSpace(18f)
    }

    private fun appendVoiceCardBlock(ctx: LayoutBuilderContext, clip: VoiceClipData) {
        val bodyLines = ArrayList<CharSequence>()
        val headerStr = "${clip.title.ifBlank { "语音片段" }}  ·  ${formatAudioDurationMs(clip.durationMs)}"
        if (clip.summaryNote.isNotBlank()) {
            bodyLines.add(clip.summaryNote.trim())
        }
        for (ann in clip.annotations) {
            if (ann.text.isNotBlank()) {
                val ssb = SpannableStringBuilder("[${formatAudioDurationMs(ann.timestampMs)}] ")
                ssb.setSpan(StyleSpan(Typeface.BOLD), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(COLOR_ACCENT), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.append(ann.text.trim())
                bodyLines.add(ssb)
            }
        }
        if (clip.transcriptSegments.any { it.speaker.isNotBlank() && it.text.isNotBlank() }) {
            for (seg in clip.transcriptSegments) {
                if (seg.text.isBlank()) continue
                if (seg.speaker.isNotBlank()) {
                    val ssb = SpannableStringBuilder("[${seg.speaker}] ")
                    ssb.setSpan(StyleSpan(Typeface.BOLD), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(COLOR_ACCENT), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.append(seg.text.trim())
                    bodyLines.add(ssb)
                } else {
                    bodyLines.add(seg.text.trim())
                }
            }
        } else if (clip.transcript.isNotBlank()) {
            bodyLines.add(clip.transcript.trim())
        }
        clip.translation?.takeIf { it.text.isNotBlank() }?.let { tr ->
            bodyLines.add("译文 (${tr.targetLang})：${tr.text.trim()}")
        }

        val innerW = CONTENT_WIDTH_PX - 48
        val titlePaint = newTextPaint(sizePx = 24f, color = COLOR_ACCENT, bold = true)
        val titleLayout = buildStaticLayout(headerStr, titlePaint, innerW, lineMult = 1.3f)
        val bodyPaint = newTextPaint(sizePx = 23f, color = COLOR_TEXT_PRIMARY)
        val subLayouts = bodyLines.map { buildStaticLayout(it, bodyPaint, innerW, lineMult = 1.38f) }
        val totalInnerH = titleLayout.height + subLayouts.sumOf { it.height + 12 }
        val cardH = totalInnerH + 40f

        ctx.emit(cardH) { canvas, y0 ->
            val rect = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + cardH)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 2f }
            canvas.drawRoundRect(rect, 22f, 22f, fillPaint)
            canvas.drawRoundRect(rect, 22f, 22f, borderPaint)

            var ty = y0 + 20f
            canvas.save()
            canvas.translate(PAGE_PAD_X + 24f, ty)
            titleLayout.draw(canvas)
            canvas.restore()
            ty += titleLayout.height
            for (sl in subLayouts) {
                ty += 12f
                canvas.save()
                canvas.translate(PAGE_PAD_X + 24f, ty)
                sl.draw(canvas)
                canvas.restore()
                ty += sl.height
            }
        }
        ctx.addSpace(18f)
    }

    private fun appendVideoCardBlock(ctx: LayoutBuilderContext, video: VideoAttachmentData) {
        if (video.posterAssetId.isNotBlank()) {
            appendAssetImageBlock(ctx, video.posterAssetId, 100)
        }
        val bodyLines = ArrayList<CharSequence>()
        val headerStr = "视频 · ${video.fileName.ifBlank { "视频" }} · ${formatAudioDurationMs(video.durationMs)}"
        for (mk in video.markers) {
            if (mk.text.isNotBlank()) {
                val ssb = SpannableStringBuilder("[${formatAudioDurationMs(mk.timeMs)}] ")
                ssb.setSpan(StyleSpan(Typeface.BOLD), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(ForegroundColorSpan(COLOR_AMBER), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.append(mk.text.trim())
                bodyLines.add(ssb)
            }
        }
        if (video.transcript.isNotBlank()) {
            bodyLines.add(video.transcript.trim())
        }

        val innerW = CONTENT_WIDTH_PX - 48
        val titlePaint = newTextPaint(sizePx = 24f, color = COLOR_ACCENT, bold = true)
        val titleLayout = buildStaticLayout(headerStr, titlePaint, innerW, lineMult = 1.3f)
        val bodyPaint = newTextPaint(sizePx = 23f, color = COLOR_TEXT_PRIMARY)
        val subLayouts = bodyLines.map { buildStaticLayout(it, bodyPaint, innerW, lineMult = 1.38f) }
        val totalInnerH = titleLayout.height + subLayouts.sumOf { it.height + 12 }
        val cardH = totalInnerH + 40f

        ctx.emit(cardH) { canvas, y0 ->
            val rect = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + cardH)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 2f }
            canvas.drawRoundRect(rect, 22f, 22f, fillPaint)
            canvas.drawRoundRect(rect, 22f, 22f, borderPaint)

            var ty = y0 + 20f
            canvas.save()
            canvas.translate(PAGE_PAD_X + 24f, ty)
            titleLayout.draw(canvas)
            canvas.restore()
            ty += titleLayout.height
            for (sl in subLayouts) {
                ty += 12f
                canvas.save()
                canvas.translate(PAGE_PAD_X + 24f, ty)
                sl.draw(canvas)
                canvas.restore()
                ty += sl.height
            }
        }
        ctx.addSpace(18f)
    }

    private fun appendAssetImageBlock(ctx: LayoutBuilderContext, assetId: String, widthPercent: Int = 100) {
        val raw = runCatching { ctx.vault.getAssetBytes(assetId).first }.getOrNull() ?: return
        val imgBmp = decodeSampledImageBitmap(raw, maxDim = 1800)?.asAndroidBitmap() ?: return
        val targetW = (CONTENT_WIDTH_PX * (widthPercent.coerceIn(25, 100) / 100f)).coerceAtLeast(180f)
        val scale = targetW / imgBmp.width.toFloat().coerceAtLeast(1f)
        val targetH = (imgBmp.height * scale).coerceIn(60f, 1800f)
        val effW = if (imgBmp.height * scale > 1800f) imgBmp.width * (1800f / imgBmp.height.toFloat()) else targetW

        ctx.emit(targetH) { canvas, y0 ->
            val dst = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + effW, y0 + targetH)
            val path = Path().apply { addRoundRect(dst, 18f, 18f, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(path)
            val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(imgBmp, null, dst, p)
            canvas.restore()
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_BORDER
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
            }
            canvas.drawRoundRect(dst, 18f, 18f, borderPaint)
        }
        ctx.addSpace(18f)
    }

    private fun appendGfmTableBlock(
        ctx: LayoutBuilderContext,
        headers: List<String>,
        rows: List<List<String>>,
    ) {
        val colCount = headers.size
        if (colCount <= 0) return
        val colW = (CONTENT_WIDTH_PX / colCount).coerceAtLeast(80)
        val cellPadX = 16
        val cellPadY = 14
        val textW = (colW - cellPadX * 2).coerceAtLeast(40)

        val headPaint = newTextPaint(sizePx = 22f, color = COLOR_TEXT_PRIMARY, bold = true)
        val bodyPaint = newTextPaint(sizePx = 22f, color = COLOR_TEXT_PRIMARY)

        val allRows = listOf(headers) + rows
        val measuredGrid = allRows.mapIndexed { rIdx, r ->
            val p = if (rIdx == 0) headPaint else bodyPaint
            (0 until colCount).map { cIdx ->
                buildStaticLayout(buildInlineSpanned(r.getOrElse(cIdx) { "" }), p, textW, lineMult = 1.3f)
            }
        }
        val rowHeights = measuredGrid.map { rowLayouts ->
            (rowLayouts.maxOfOrNull { it.height } ?: 28) + cellPadY * 2
        }
        val totalTableH = rowHeights.sum().toFloat()

        ctx.emit(totalTableH) { canvas, y0 ->
            val outer = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + colW * colCount, y0 + totalTableH)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_BORDER
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
            }

            var ry = y0
            measuredGrid.forEachIndexed { rIdx, rowLayouts ->
                val rh = rowHeights[rIdx].toFloat()
                if (rIdx == 0) {
                    bgPaint.color = COLOR_TABLE_HEAD_BG
                    canvas.drawRect(PAGE_PAD_X, ry, PAGE_PAD_X + colW * colCount, ry + rh, bgPaint)
                }
                for (cIdx in 0 until colCount) {
                    val cx = PAGE_PAD_X + cIdx * colW
                    if (cIdx > 0) {
                        canvas.drawLine(cx, ry, cx, ry + rh, linePaint)
                    }
                    canvas.save()
                    canvas.translate(cx + cellPadX, ry + cellPadY)
                    rowLayouts[cIdx].draw(canvas)
                    canvas.restore()
                }
                if (rIdx > 0) {
                    canvas.drawLine(PAGE_PAD_X, ry, PAGE_PAD_X + colW * colCount, ry, linePaint)
                }
                ry += rh
            }
            canvas.drawRoundRect(outer, 14f, 14f, linePaint)
        }
        ctx.addSpace(20f)
    }

    private fun appendTextNoteContent(ctx: LayoutBuilderContext, note: Note) {
        val sanitized = sanitizeTextNoteContent(note.content)
        val htmlStr = sanitized["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val mdStr = sanitized["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val resolvedMd = mdStr.ifBlank { htmlToMarkdown(htmlStr) }
        val docs = parseTextDocAttachments(sanitized)
        val voices = parseTextVoiceClips(sanitized)
        val videos = parseTextVideoAttachments(sanitized)
        val diagrams = parseLinkedDiagramEmbeds(sanitized)

        val referencedAssetIds = HashSet<String>()
        val referencedDocIds = HashSet<String>()
        val referencedVoiceIds = HashSet<String>()
        val referencedVideoIds = HashSet<String>()

        val lines = resolvedMd.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var idx = 0
        var inCode = false
        val codeLines = ArrayList<String>()
        var inMath = false
        val mathLines = ArrayList<String>()

        val bodyPaint = newTextPaint(sizePx = 26f, color = COLOR_TEXT_PRIMARY)
        val mutedStrikePaint = newTextPaint(sizePx = 26f, color = COLOR_TEXT_MUTED)
        val h1Paint = newTextPaint(sizePx = 36f, color = COLOR_TEXT_PRIMARY, bold = true)
        val h2Paint = newTextPaint(sizePx = 31f, color = COLOR_TEXT_PRIMARY, bold = true)
        val h3Paint = newTextPaint(sizePx = 27f, color = COLOR_TEXT_PRIMARY, bold = true)
        val quotePaint = newTextPaint(sizePx = 25f, color = COLOR_TEXT_SECONDARY)
        val codePaint = newTextPaint(sizePx = 22f, color = COLOR_TEXT_PRIMARY, mono = true)
        val mathPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = 26f
            color = COLOR_TEXT_PRIMARY
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }

        while (idx < lines.size) {
            val rawLine = lines[idx]
            val trimmed = rawLine.trimStart()

            if (trimmed.startsWith("```")) {
                if (!inCode) {
                    inCode = true
                    codeLines.clear()
                } else {
                    inCode = false
                    val codeStr = codeLines.joinToString("\n")
                    val layout = buildStaticLayout(codeStr, codePaint, CONTENT_WIDTH_PX - 44, lineMult = 1.35f)
                    val boxH = layout.height + 36f
                    ctx.emit(boxH) { canvas, y0 ->
                        val r = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + boxH)
                        val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
                        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 1.5f }
                        canvas.drawRoundRect(r, 16f, 16f, fp)
                        canvas.drawRoundRect(r, 16f, 16f, bp)
                        canvas.save()
                        canvas.translate(PAGE_PAD_X + 22f, y0 + 18f)
                        layout.draw(canvas)
                        canvas.restore()
                    }
                    ctx.addSpace(18f)
                }
                idx++
                continue
            }
            if (inCode) {
                codeLines.add(rawLine)
                idx++
                continue
            }
            if (trimmed.trim() == "$$") {
                if (!inMath) {
                    inMath = true
                    mathLines.clear()
                } else {
                    inMath = false
                    val expr = mathLines.joinToString("\n").trim()
                    if (expr.isNotEmpty()) {
                        val layout = buildStaticLayout(expr, mathPaint, CONTENT_WIDTH_PX - 48, lineMult = 1.35f, align = Layout.Alignment.ALIGN_CENTER)
                        val boxH = layout.height + 32f
                        ctx.emit(boxH) { canvas, y0 ->
                            val r = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + boxH)
                            val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
                            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 1.5f }
                            canvas.drawRoundRect(r, 14f, 14f, fp)
                            canvas.drawRoundRect(r, 14f, 14f, bp)
                            canvas.save()
                            canvas.translate(PAGE_PAD_X + 24f, y0 + 16f)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        ctx.addSpace(16f)
                    }
                }
                idx++
                continue
            }
            if (inMath) {
                mathLines.add(rawLine)
                idx++
                continue
            }
            if (trimmed.startsWith("$$") && trimmed.trimEnd().endsWith("$$") && trimmed.trim().length > 4) {
                val expr = trimmed.trim().removeSurrounding("$$").trim()
                val layout = buildStaticLayout(expr, mathPaint, CONTENT_WIDTH_PX - 48, lineMult = 1.35f, align = Layout.Alignment.ALIGN_CENTER)
                val boxH = layout.height + 32f
                ctx.emit(boxH) { canvas, y0 ->
                    val r = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + boxH)
                    val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
                    val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 1.5f }
                    canvas.drawRoundRect(r, 14f, 14f, fp)
                    canvas.drawRoundRect(r, 14f, 14f, bp)
                    canvas.save()
                    canvas.translate(PAGE_PAD_X + 24f, y0 + 16f)
                    layout.draw(canvas)
                    canvas.restore()
                }
                ctx.addSpace(16f)
                idx++
                continue
            }

            if (idx + 1 < lines.size && isGfmTableSeparator(lines[idx + 1])) {
                val hdr = parseGfmTableCells(trimmed)
                val sep = parseGfmTableCells(lines[idx + 1])
                if (hdr != null && sep != null && hdr.size == sep.size) {
                    val colCount = hdr.size
                    idx += 2
                    val tblRows = ArrayList<List<String>>()
                    while (idx < lines.size) {
                        val rt = lines[idx].trim()
                        if (rt.isEmpty() || rt.startsWith("```") || HEADING_BREAK_RE.matches(rt)) break
                        val rc = parseGfmTableCells(rt) ?: break
                        tblRows.add((0 until colCount).map { c -> rc.getOrElse(c) { "" } })
                        idx++
                    }
                    appendGfmTableBlock(ctx, hdr, tblRows)
                    continue
                }
            }

            if (HR_LINE_RE.matches(trimmed)) {
                ctx.addSpace(10f)
                ctx.emit(4f) { canvas, y0 ->
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; strokeWidth = 2f }
                    canvas.drawLine(PAGE_PAD_X, y0 + 2f, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + 2f, p)
                }
                ctx.addSpace(16f)
                idx++
                continue
            }

            val imgMatches = INLINE_IMG_RE.findAll(trimmed).toList()
            val voiceMatches = INLINE_VOICE_RE.findAll(trimmed).toList()
            val docMatches = INLINE_DOC_RE.findAll(trimmed).toList()
            val videoMatches = INLINE_VIDEO_RE.findAll(trimmed).toList()

            val cleanText = if (
                imgMatches.isNotEmpty() || voiceMatches.isNotEmpty() || docMatches.isNotEmpty() || videoMatches.isNotEmpty()
            ) {
                INLINE_VIDEO_RE.replace(
                    INLINE_DOC_RE.replace(
                        INLINE_VOICE_RE.replace(
                            INLINE_IMG_RE.replace(trimmed, ""),
                            "",
                        ),
                        "",
                    ),
                    "",
                ).trim()
            } else {
                trimmed
            }

            if (cleanText.isEmpty() && imgMatches.isEmpty() && voiceMatches.isEmpty() && docMatches.isEmpty() && videoMatches.isEmpty()) {
                ctx.addSpace(14f)
                idx++
                continue
            }

            if (cleanText.isNotEmpty()) {
                val orderedMatch = ORDERED_LIST_RE.matchEntire(cleanText)
                when {
                    cleanText.startsWith("- [ ] ") || cleanText.startsWith("- [x] ", ignoreCase = true) -> {
                        val checked = cleanText.startsWith("- [x] ", ignoreCase = true)
                        val spanned = SpannableStringBuilder(buildInlineSpanned(cleanText.drop(6)))
                        if (checked) {
                            spanned.setSpan(StrikethroughSpan(), 0, spanned.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        val layout = buildStaticLayout(spanned, if (checked) mutedStrikePaint else bodyPaint, CONTENT_WIDTH_PX - 44)
                        val rowH = max(34f, layout.height.toFloat())
                        ctx.emit(rowH) { canvas, y0 ->
                            val boxRect = RectF(PAGE_PAD_X + 2f, y0 + 5f, PAGE_PAD_X + 28f, y0 + 31f)
                            if (checked) {
                                val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_ACCENT; style = Paint.Style.FILL }
                                canvas.drawRoundRect(boxRect, 7f, 7f, fp)
                                val cp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = android.graphics.Color.WHITE
                                    style = Paint.Style.STROKE
                                    strokeWidth = 3f
                                    strokeCap = Paint.Cap.ROUND
                                    strokeJoin = Paint.Join.ROUND
                                }
                                canvas.drawLine(boxRect.left + 6f, boxRect.centerY(), boxRect.left + 11f, boxRect.bottom - 7f, cp)
                                canvas.drawLine(boxRect.left + 11f, boxRect.bottom - 7f, boxRect.right - 5f, boxRect.top + 7f, cp)
                            } else {
                                val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = COLOR_TEXT_MUTED
                                    style = Paint.Style.STROKE
                                    strokeWidth = 2.4f
                                }
                                canvas.drawRoundRect(boxRect, 7f, 7f, sp)
                            }
                            canvas.save()
                            canvas.translate(PAGE_PAD_X + 42f, y0)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        ctx.addSpace(12f)
                    }
                    cleanText.startsWith("# ") -> {
                        ctx.addSpace(8f)
                        val layout = buildStaticLayout(buildInlineSpanned(cleanText.drop(2)), h1Paint, CONTENT_WIDTH_PX, lineMult = 1.28f)
                        ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                            canvas.save(); canvas.translate(PAGE_PAD_X, y0); layout.draw(canvas); canvas.restore()
                        }
                        ctx.addSpace(16f)
                    }
                    cleanText.startsWith("## ") -> {
                        ctx.addSpace(6f)
                        val layout = buildStaticLayout(buildInlineSpanned(cleanText.drop(3)), h2Paint, CONTENT_WIDTH_PX, lineMult = 1.3f)
                        ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                            canvas.save(); canvas.translate(PAGE_PAD_X, y0); layout.draw(canvas); canvas.restore()
                        }
                        ctx.addSpace(14f)
                    }
                    cleanText.startsWith("### ") -> {
                        ctx.addSpace(4f)
                        val layout = buildStaticLayout(buildInlineSpanned(cleanText.drop(4)), h3Paint, CONTENT_WIDTH_PX, lineMult = 1.32f)
                        ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                            canvas.save(); canvas.translate(PAGE_PAD_X, y0); layout.draw(canvas); canvas.restore()
                        }
                        ctx.addSpace(12f)
                    }
                    cleanText.startsWith("> ") -> {
                        val layout = buildStaticLayout(buildInlineSpanned(cleanText.drop(2)), quotePaint, CONTENT_WIDTH_PX - 48)
                        val boxH = layout.height + 28f
                        ctx.emit(boxH) { canvas, y0 ->
                            val r = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + boxH)
                            val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
                            canvas.drawRoundRect(r, 14f, 14f, fp)
                            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_ACCENT; style = Paint.Style.FILL }
                            canvas.drawRoundRect(RectF(PAGE_PAD_X + 14f, y0 + 12f, PAGE_PAD_X + 20f, y0 + boxH - 12f), 4f, 4f, barPaint)
                            canvas.save()
                            canvas.translate(PAGE_PAD_X + 34f, y0 + 14f)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        ctx.addSpace(14f)
                    }
                    cleanText.startsWith("- ") || cleanText.startsWith("* ") -> {
                        val layout = buildStaticLayout(buildInlineSpanned(cleanText.drop(2)), bodyPaint, CONTENT_WIDTH_PX - 36)
                        ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                            val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_ACCENT; style = Paint.Style.FILL }
                            canvas.drawCircle(PAGE_PAD_X + 12f, y0 + 18f, 5f, dotP)
                            canvas.save()
                            canvas.translate(PAGE_PAD_X + 34f, y0)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        ctx.addSpace(10f)
                    }
                    orderedMatch != null -> {
                        val num = orderedMatch.groupValues[1]
                        val itemBody = orderedMatch.groupValues[2]
                        val layout = buildStaticLayout(buildInlineSpanned(itemBody), bodyPaint, CONTENT_WIDTH_PX - 46)
                        val numPaint = newTextPaint(sizePx = 25f, color = COLOR_ACCENT, bold = true)
                        ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                            canvas.drawText("$num.", PAGE_PAD_X + 2f, y0 - numPaint.ascent(), numPaint)
                            canvas.save()
                            canvas.translate(PAGE_PAD_X + 44f, y0)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        ctx.addSpace(10f)
                    }
                    else -> {
                        val layout = buildStaticLayout(buildInlineSpanned(rawLine.trimEnd()), bodyPaint, CONTENT_WIDTH_PX)
                        ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                            canvas.save()
                            canvas.translate(PAGE_PAD_X, y0)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        ctx.addSpace(14f)
                    }
                }
            }

            for (im in imgMatches) {
                val (_, imgW, _) = parseImageAltMeta(im.groupValues[1])
                val aid = im.groupValues[2].trim().lowercase()
                if (aid.isNotEmpty()) {
                    referencedAssetIds.add(aid)
                    appendAssetImageBlock(ctx, aid, imgW)
                }
            }
            for (vm in voiceMatches) {
                val vid = vm.groupValues[2].trim()
                voices.firstOrNull { it.id == vid }?.let {
                    referencedVoiceIds.add(it.id)
                    appendVoiceCardBlock(ctx, it)
                }
            }
            for (dm in docMatches) {
                val did = dm.groupValues[2].trim()
                docs.firstOrNull { it.id == did }?.let {
                    referencedDocIds.add(it.id)
                    appendDocCardBlock(ctx, it)
                }
            }
            for (vdm in videoMatches) {
                val vid = vdm.groupValues[2].trim()
                videos.firstOrNull { it.id == vid }?.let {
                    referencedVideoIds.add(it.id)
                    appendVideoCardBlock(ctx, it)
                }
            }

            idx++
        }

        if (inCode && codeLines.isNotEmpty()) {
            val layout = buildStaticLayout(codeLines.joinToString("\n"), codePaint, CONTENT_WIDTH_PX - 44, lineMult = 1.35f)
            val boxH = layout.height + 36f
            ctx.emit(boxH) { canvas, y0 ->
                val r = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + boxH)
                val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
                canvas.drawRoundRect(r, 16f, 16f, fp)
                canvas.save(); canvas.translate(PAGE_PAD_X + 22f, y0 + 18f); layout.draw(canvas); canvas.restore()
            }
            ctx.addSpace(18f)
        }

        for (doc in docs) {
            if (doc.id !in referencedDocIds) {
                appendDocCardBlock(ctx, doc)
            }
        }
        for (vc in voices) {
            if (vc.id !in referencedVoiceIds) {
                appendVoiceCardBlock(ctx, vc)
            }
        }
        for (vd in videos) {
            if (vd.id !in referencedVideoIds) {
                appendVideoCardBlock(ctx, vd)
            }
        }
        for (diag in diagrams) {
            appendLinkedDiagramBlock(ctx, diag)
        }
    }

    private fun appendLinkedDiagramBlock(ctx: LayoutBuilderContext, diag: LinkedDiagramEmbed) {
        if (diag.assetId.isNotBlank()) {
            appendAssetImageBlock(ctx, diag.assetId, 100)
            return
        }
        val typeLbl = when (diag.type) {
            "mindmap" -> "思维导图"
            "topology" -> "网络拓扑"
            else -> "涂鸦画板"
        }
        val cardH = 74f
        ctx.emit(cardH) { canvas, y0 ->
            val rect = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + cardH)
            val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 1.5f }
            canvas.drawRoundRect(rect, 18f, 18f, fp)
            canvas.drawRoundRect(rect, 18f, 18f, bp)
            val tp = newTextPaint(sizePx = 24f, color = COLOR_TEXT_PRIMARY, bold = true)
            canvas.drawText("${diag.title.ifBlank { "未命名图示" }} · $typeLbl", PAGE_PAD_X + 24f, y0 + 45f, tp)
        }
        ctx.addSpace(16f)
    }

    private fun appendSketchNoteContent(ctx: LayoutBuilderContext, note: Note) {
        val strokes = (note.content["strokes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchStroke>(it) }.getOrNull()
        }.orEmpty()
        val shapes = (note.content["shapes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<SketchShapeItem>(it) }.getOrNull()
        }.orEmpty()

        val sketchBmp = renderSketchBitmap(
            strokes = strokes,
            shapes = shapes,
            bgColor = COLOR_PAPER_BG,
            fallbackColor = COLOR_ACCENT,
            textColor = COLOR_TEXT_PRIMARY,
            maxEdge = 2400,
            highContrastForOcr = false,
        )
        if (sketchBmp == null) {
            val emptyPaint = newTextPaint(sizePx = 25f, color = COLOR_TEXT_MUTED)
            val layout = buildStaticLayout("空白涂鸦画板", emptyPaint, CONTENT_WIDTH_PX)
            ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                canvas.save(); canvas.translate(PAGE_PAD_X, y0); layout.draw(canvas); canvas.restore()
            }
            return
        }

        val scale = min(1f, CONTENT_WIDTH_PX.toFloat() / sketchBmp.width.toFloat().coerceAtLeast(1f))
        val drawW = sketchBmp.width * scale
        val drawH = (sketchBmp.height * scale).coerceAtMost(4200f)
        val cardH = drawH + 32f
        ctx.emit(cardH) { canvas, y0 ->
            val outer = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + cardH)
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 2f }
            canvas.drawRoundRect(outer, 20f, 20f, bp)
            val left = PAGE_PAD_X + (CONTENT_WIDTH_PX - drawW) * 0.5f
            val dst = RectF(left, y0 + 16f, left + drawW, y0 + 16f + drawH)
            val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(sketchBmp, null, dst, p)
        }
        ctx.addSpace(20f)
    }

    private fun appendMindMapNoteContent(ctx: LayoutBuilderContext, note: Note) {
        val rootId = note.content["rootId"]?.jsonPrimitive?.contentOrNull?.ifBlank { "root" } ?: "root"
        val rawNodes = note.content["nodes"] as? JsonObject
        val nodesMap = LinkedHashMap<String, MindMapNode>()
        rawNodes?.forEach { (k, v) ->
            val parsed = runCatching { RunNoteJson.decodeFromJsonElement<MindMapNode>(v) }.getOrNull()
            if (parsed != null) {
                val nid = parsed.id.ifBlank { k }
                nodesMap[nid] = parsed.copy(id = nid)
            }
        }
        if (nodesMap.isEmpty()) {
            val emptyPaint = newTextPaint(sizePx = 25f, color = COLOR_TEXT_MUTED)
            val layout = buildStaticLayout("空白思维导图", emptyPaint, CONTENT_WIDTH_PX)
            ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                canvas.save(); canvas.translate(PAGE_PAD_X, y0); layout.draw(canvas); canvas.restore()
            }
            return
        }

        val childrenMap = LinkedHashMap<String, MutableList<MindMapNode>>()
        for (n in nodesMap.values) {
            val pid = n.parentId.orEmpty()
            if (pid.isNotEmpty() && pid in nodesMap && pid != n.id) {
                childrenMap.getOrPut(pid) { mutableListOf() }.add(n)
            }
        }
        childrenMap.values.forEach { list ->
            list.sortWith(compareBy<MindMapNode> { it.order }.thenBy { it.id })
        }

        data class PlacedMmNode(
            val node: MindMapNode,
            val depth: Int,
            val layout: StaticLayout,
            val memoLayout: StaticLayout?,
            val w: Float,
            val h: Float,
            var x: Float = 0f,
            var y: Float = 0f,
            val children: List<PlacedMmNode>,
        )

        val visited = HashSet<String>()
        fun buildSubtree(nid: String, depth: Int): PlacedMmNode? {
            if (!visited.add(nid)) return null
            val node = nodesMap[nid] ?: return null
            val isRoot = depth == 0
            val tp = newTextPaint(
                sizePx = if (isRoot) 26f else 22f,
                color = if (isRoot) android.graphics.Color.WHITE else COLOR_TEXT_PRIMARY,
                bold = depth <= 1,
            )
            val labelText = node.text.trim().ifEmpty { "节点" }
            val maxCardTextW = if (isRoot) 280 else 250
            val measuredLineW = min(maxCardTextW, max(96, tp.measureText(labelText).roundToInt() + 8))
            val textLayout = buildStaticLayout(labelText, tp, measuredLineW, lineMult = 1.25f)
            val memoLayout = node.notes.trim().takeIf { it.isNotEmpty() }?.let { memo ->
                val mp = newTextPaint(
                    sizePx = 18f,
                    color = if (isRoot) 0xFFE5F1EC.toInt() else COLOR_TEXT_SECONDARY,
                )
                buildStaticLayout(memo, mp, max(measuredLineW, 180), lineMult = 1.25f)
            }
            val cardW = max(textLayout.width, memoLayout?.width ?: 0) + 36f
            val cardH = textLayout.height + (memoLayout?.let { it.height + 8 } ?: 0) + 28f
            val childPlaced = childrenMap[nid].orEmpty().mapNotNull { ch -> buildSubtree(ch.id, depth + 1) }
            return PlacedMmNode(
                node = node,
                depth = depth,
                layout = textLayout,
                memoLayout = memoLayout,
                w = cardW,
                h = cardH,
                children = childPlaced,
            )
        }

        val roots = ArrayList<PlacedMmNode>()
        if (rootId in nodesMap) {
            buildSubtree(rootId, 0)?.let(roots::add)
        }
        for (id in nodesMap.keys) {
            if (id !in visited) {
                buildSubtree(id, if (roots.isEmpty()) 0 else 1)?.let(roots::add)
            }
        }

        val hGap = 64f
        val vGap = 20f
        var leafCursorY = 0f
        var maxWorldX = 200f

        fun assignPositions(n: PlacedMmNode, xLeft: Float) {
            n.x = xLeft
            maxWorldX = max(maxWorldX, xLeft + n.w)
            if (n.children.isEmpty()) {
                n.y = leafCursorY
                leafCursorY += n.h + vGap
            } else {
                val childX = xLeft + n.w + hGap
                for (ch in n.children) {
                    assignPositions(ch, childX)
                }
                val firstCenter = n.children.first().let { it.y + it.h * 0.5f }
                val lastCenter = n.children.last().let { it.y + it.h * 0.5f }
                val midY = (firstCenter + lastCenter) * 0.5f - n.h * 0.5f
                n.y = midY
                if (n.y + n.h + vGap > leafCursorY) {
                    leafCursorY = n.y + n.h + vGap
                }
            }
        }

        for (r in roots) {
            assignPositions(r, 0f)
            leafCursorY += 16f
        }

        fun collectMinMaxY(n: PlacedMmNode, minMax: FloatArray) {
            minMax[0] = min(minMax[0], n.y)
            minMax[1] = max(minMax[1], n.y + n.h)
            for (ch in n.children) collectMinMaxY(ch, minMax)
        }
        val minMax = floatArrayOf(0f, 120f)
        roots.forEach { collectMinMaxY(it, minMax) }

        val worldW = max(240f, maxWorldX + 48f)
        val worldH = max(140f, (minMax[1] - minMax[0]) + 56f)
        val scale = min(1f, CONTENT_WIDTH_PX.toFloat() / worldW)
        val diagramH = (worldH * scale).coerceIn(160f, 4800f)

        ctx.emit(diagramH) { canvas, y0 ->
            val cardRect = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + diagramH)
            val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
            val bdP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 2f }
            canvas.drawRoundRect(cardRect, 20f, 20f, bgP)
            canvas.drawRoundRect(cardRect, 20f, 20f, bdP)

            canvas.save()
            val offsetX = PAGE_PAD_X + (CONTENT_WIDTH_PX - worldW * scale) * 0.5f + 24f * scale
            val offsetY = y0 + 28f * scale - minMax[0] * scale
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)

            val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f
                strokeCap = Paint.Cap.ROUND
            }
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f }

            fun drawTree(n: PlacedMmNode) {
                val nodeArgb = parseHexColor(n.node.color, Color(COLOR_ACCENT)).toArgb()
                for (ch in n.children) {
                    val chArgb = parseHexColor(ch.node.color, Color(COLOR_ACCENT)).toArgb()
                    linkPaint.color = chArgb
                    val sx = n.x + n.w
                    val sy = n.y + n.h * 0.5f
                    val ex = ch.x
                    val ey = ch.y + ch.h * 0.5f
                    val midX = (sx + ex) * 0.5f
                    val p = Path().apply {
                        moveTo(sx, sy)
                        cubicTo(midX, sy, midX, ey, ex, ey)
                    }
                    canvas.drawPath(p, linkPaint)
                    drawTree(ch)
                }

                val r = RectF(n.x, n.y, n.x + n.w, n.y + n.h)
                if (n.depth == 0) {
                    fillPaint.color = nodeArgb
                    canvas.drawRoundRect(r, 18f, 18f, fillPaint)
                } else {
                    fillPaint.color = COLOR_PAPER_BG
                    strokePaint.color = nodeArgb
                    canvas.drawRoundRect(r, 14f, 14f, fillPaint)
                    canvas.drawRoundRect(r, 14f, 14f, strokePaint)
                }
                canvas.save()
                canvas.translate(n.x + 18f, n.y + 14f)
                n.layout.draw(canvas)
                n.memoLayout?.let { ml ->
                    canvas.translate(0f, n.layout.height + 8f)
                    ml.draw(canvas)
                }
                canvas.restore()
            }

            roots.forEach(::drawTree)
            canvas.restore()
        }
        ctx.addSpace(20f)
    }

    private fun appendTopologyNoteContent(ctx: LayoutBuilderContext, note: Note) {
        val groups = (note.content["groups"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<TopologyGroup>(it) }.getOrNull()
        }.orEmpty()
        val nodes = (note.content["nodes"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<TopologyNode>(it) }.getOrNull()
        }.orEmpty()
        val links = (note.content["links"] as? JsonArray)?.mapNotNull {
            runCatching { RunNoteJson.decodeFromJsonElement<TopologyLink>(it) }.getOrNull()
        }.orEmpty()

        if (groups.isEmpty() && nodes.isEmpty()) {
            val emptyPaint = newTextPaint(sizePx = 25f, color = COLOR_TEXT_MUTED)
            val layout = buildStaticLayout("空白网络拓扑", emptyPaint, CONTENT_WIDTH_PX)
            ctx.emit(layout.height.toFloat()) { canvas, y0 ->
                canvas.save(); canvas.translate(PAGE_PAD_X, y0); layout.draw(canvas); canvas.restore()
            }
            return
        }

        val cardW = 168f
        val cardH = 84f
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (g in groups) {
            minX = min(minX, g.x.toFloat())
            minY = min(minY, g.y.toFloat())
            maxX = max(maxX, (g.x + g.w).toFloat())
            maxY = max(maxY, (g.y + g.h).toFloat())
        }
        for (n in nodes) {
            minX = min(minX, n.x.toFloat())
            minY = min(minY, n.y.toFloat())
            maxX = max(maxX, n.x.toFloat() + cardW)
            maxY = max(maxY, n.y.toFloat() + cardH)
        }
        if (!minX.isFinite() || !minY.isFinite()) {
            minX = 0f; minY = 0f; maxX = 400f; maxY = 240f
        }

        val pad = 40f
        val worldW = max(320f, (maxX - minX) + pad * 2f)
        val worldH = max(200f, (maxY - minY) + pad * 2f)
        val scale = min(1.35f, CONTENT_WIDTH_PX.toFloat() / worldW)
        val stageH = (worldH * scale).coerceIn(220f, 3200f)
        val nodeById = nodes.associateBy { it.id }

        ctx.emit(stageH) { canvas, y0 ->
            val outer = RectF(PAGE_PAD_X, y0, PAGE_PAD_X + CONTENT_WIDTH_PX, y0 + stageH)
            val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CARD_BG; style = Paint.Style.FILL }
            val bdP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 2f }
            canvas.drawRoundRect(outer, 20f, 20f, bgP)
            canvas.drawRoundRect(outer, 20f, 20f, bdP)

            canvas.save()
            val offX = PAGE_PAD_X + (CONTENT_WIDTH_PX - worldW * scale) * 0.5f + (pad - minX) * scale
            val offY = y0 + (stageH - worldH * scale) * 0.5f + (pad - minY) * scale
            canvas.translate(offX, offY)
            canvas.scale(scale, scale)

            for (g in groups) {
                val gc = parseHexColor(g.color, Color(COLOR_ACCENT)).toArgb()
                val gr = RectF(g.x.toFloat(), g.y.toFloat(), (g.x + g.w).toFloat(), (g.y + g.h).toFloat())
                val gFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = (gc and 0x00FFFFFF) or (0x18 shl 24)
                    style = Paint.Style.FILL
                }
                val gStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = (gc and 0x00FFFFFF) or (0x88 shl 24)
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                    pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
                }
                canvas.drawRoundRect(gr, 16f, 16f, gFill)
                canvas.drawRoundRect(gr, 16f, 16f, gStroke)
                val gHeader = listOf(g.title.trim(), g.subnet.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
                if (gHeader.isNotEmpty()) {
                    val gp = newTextPaint(sizePx = 15f, color = gc, bold = true)
                    canvas.drawText(gHeader, gr.left + 14f, gr.top + 24f, gp)
                }
            }

            fun portPoint(node: TopologyNode, port: String): Pair<Float, Float> {
                val nx = node.x.toFloat()
                val ny = node.y.toFloat()
                return when (port) {
                    "top" -> (nx + cardW * 0.5f) to ny
                    "bottom" -> (nx + cardW * 0.5f) to (ny + cardH)
                    "left" -> nx to (ny + cardH * 0.5f)
                    else -> (nx + cardW) to (ny + cardH * 0.5f)
                }
            }

            for (l in links) {
                val fromN = nodeById[l.from] ?: continue
                val toN = nodeById[l.to] ?: continue
                val (x1, y1) = portPoint(fromN, l.fromPort)
                val (x2, y2) = portPoint(toN, l.toPort)
                val lc = parseHexColor(l.color, Color(COLOR_ACCENT)).toArgb()
                val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = lc
                    style = Paint.Style.STROKE
                    strokeWidth = 2.6f
                    if (l.dashed) pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
                }
                val path = Path().apply {
                    moveTo(x1, y1)
                    if (l.style == "orthogonal") {
                        val mx = (x1 + x2) * 0.5f
                        lineTo(mx, y1)
                        lineTo(mx, y2)
                        lineTo(x2, y2)
                    } else {
                        lineTo(x2, y2)
                    }
                }
                canvas.drawPath(path, lp)
                val linkTag = listOf(l.bandwidth.trim(), l.vlan.trim().takeIf { it.isNotEmpty() }?.let { "VLAN $it" }, l.label.trim())
                    .filterNotNull()
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")
                if (linkTag.isNotEmpty()) {
                    val tp = newTextPaint(sizePx = 12f, color = COLOR_TEXT_SECONDARY, bold = true)
                    val tw = tp.measureText(linkTag) + 14f
                    val mx = (x1 + x2) * 0.5f
                    val my = (y1 + y2) * 0.5f
                    val pill = RectF(mx - tw * 0.5f, my - 11f, mx + tw * 0.5f, my + 11f)
                    val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_PAPER_BG; style = Paint.Style.FILL }
                    canvas.drawRoundRect(pill, 8f, 8f, pFill)
                    canvas.drawText(linkTag, pill.left + 7f, my + 4f, tp)
                }
            }

            for (n in nodes) {
                val nc = parseHexColor(n.color, Color(COLOR_ACCENT)).toArgb()
                val nr = RectF(n.x.toFloat(), n.y.toFloat(), n.x.toFloat() + cardW, n.y.toFloat() + cardH)
                val nFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_PAPER_BG; style = Paint.Style.FILL }
                val nBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = nc; style = Paint.Style.STROKE; strokeWidth = 2.2f }
                canvas.drawRoundRect(nr, 14f, 14f, nFill)
                canvas.drawRoundRect(nr, 14f, 14f, nBorder)

                val statusDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (n.status == "offline") COLOR_PDF_BADGE else COLOR_ACCENT
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(nr.right - 14f, nr.top + 16f, 4.5f, statusDotPaint)

                val nameP = newTextPaint(sizePx = 16f, color = COLOR_TEXT_PRIMARY, bold = true)
                val cleanName = android.text.TextUtils.ellipsize(
                    n.name.ifBlank { "设备" },
                    nameP,
                    cardW - 34f,
                    android.text.TextUtils.TruncateAt.END,
                ).toString()
                canvas.drawText(cleanName, nr.left + 12f, nr.top + 28f, nameP)

                val sub1 = n.ip.ifBlank { n.deviceType }
                if (sub1.isNotBlank()) {
                    val subP = newTextPaint(sizePx = 13f, color = COLOR_TEXT_SECONDARY, mono = n.ip.isNotBlank())
                    canvas.drawText(sub1.take(22), nr.left + 12f, nr.top + 50f, subP)
                }
                if (n.role.isNotBlank()) {
                    val roleP = newTextPaint(sizePx = 12f, color = COLOR_TEXT_MUTED)
                    canvas.drawText(n.role.take(18), nr.left + 12f, nr.top + 70f, roleP)
                }
            }

            canvas.restore()
        }
        ctx.addSpace(22f)
    }

    private fun appendVoiceNoteContent(ctx: LayoutBuilderContext, note: Note) {
        val vData = parseVoiceNoteContent(note.content)
        appendVoiceCardBlock(ctx, vData.copy(title = note.title.ifBlank { "语音笔记" }))
    }

    private fun buildLayoutCommands(vault: VaultManager, note: Note): Pair<List<DrawCommand>, Int> {
        val ctx = LayoutBuilderContext(vault)
        appendHeaderSection(ctx, note)
        when (note.type) {
            "sketch" -> appendSketchNoteContent(ctx, note)
            "mindmap" -> appendMindMapNoteContent(ctx, note)
            "topology" -> appendTopologyNoteContent(ctx, note)
            "voice" -> appendVoiceNoteContent(ctx, note)
            else -> appendTextNoteContent(ctx, note)
        }
        ctx.addSpace(64f)
        val naturalHeight = ctx.cursorY.roundToInt().coerceAtLeast(480)
        return ctx.commands to naturalHeight
    }

    suspend fun renderNoteLongBitmap(
        vault: VaultManager,
        note: Note,
        maxHeightPx: Int = MAX_LONG_IMAGE_HEIGHT_PX,
    ): Bitmap = withContext(Dispatchers.Default) {
        if (vault.isNoteLockedEffective(note.id)) {
            throw VaultLockedException("笔记已加锁")
        }
        val (commands, naturalHeight) = buildLayoutCommands(vault, note)
        val safeCap = maxHeightPx.coerceIn(600, MAX_LONG_IMAGE_HEIGHT_PX)
        val targetH = min(naturalHeight, safeCap)
        val bmp = Bitmap.createBitmap(CANVAS_WIDTH_PX, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(COLOR_PAPER_BG)
        for (cmd in commands) {
            if (cmd.top >= targetH) break
            cmd.draw(canvas)
        }
        bmp
    }

    suspend fun writeLongImagePngToStream(
        vault: VaultManager,
        note: Note,
        outputStream: OutputStream,
    ) = withContext(Dispatchers.IO) {
        val bmp = renderNoteLongBitmap(vault, note, maxHeightPx = MAX_LONG_IMAGE_HEIGHT_PX)
        try {
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, outputStream)) {
                error("生成长图失败")
            }
            outputStream.flush()
        } finally {
            bmp.recycle()
        }
    }

    suspend fun buildLongImagePngBytes(vault: VaultManager, note: Note): ByteArray =
        ByteArrayOutputStream().use { bos ->
            writeLongImagePngToStream(vault, note, bos)
            bos.toByteArray()
        }

    suspend fun writePaginatedPdfToStream(
        vault: VaultManager,
        note: Note,
        outputStream: OutputStream,
    ) = withContext(Dispatchers.IO) {
        if (vault.isNoteLockedEffective(note.id)) {
            throw VaultLockedException("笔记已加锁")
        }
        val (commands, naturalHeight) = withContext(Dispatchers.Default) {
            buildLayoutCommands(vault, note)
        }
        val pdfDoc = PdfDocument()
        val footerPaint = newTextPaint(sizePx = 18f, color = COLOR_TEXT_MUTED)
        val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        try {
            if (naturalHeight <= MAX_LONG_IMAGE_HEIGHT_PX) {
                val fullBmp = Bitmap.createBitmap(CANVAS_WIDTH_PX, naturalHeight, Bitmap.Config.ARGB_8888)
                try {
                    val fullCanvas = Canvas(fullBmp)
                    fullCanvas.drawColor(COLOR_PAPER_BG)
                    for (cmd in commands) {
                        cmd.draw(fullCanvas)
                    }
                    val rowLum = computeBitmapRowLuminance(fullBmp)
                    val slices = ArrayList<IntRange>()
                    var startY = 0
                    while (startY < naturalHeight) {
                        val breakY = findCleanBreakRow(
                            rowLuminance = rowLum,
                            startY = startY,
                            maxSliceHeight = A4_SLICE_MAX_HEIGHT_PX,
                        ).coerceIn(startY + 1, naturalHeight)
                        slices.add(startY until breakY)
                        startY = breakY
                    }
                    if (slices.isEmpty()) slices.add(0 until naturalHeight)

                    slices.forEachIndexed { idx, range ->
                        val pageNum = idx + 1
                        val page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(A4_WIDTH_PX, A4_HEIGHT_PX, pageNum).create())
                        try {
                            val pc = page.canvas
                            pc.drawColor(COLOR_PAPER_BG)
                            val sliceH = range.last - range.first + 1
                            val srcRect = Rect(0, range.first, CANVAS_WIDTH_PX, range.last + 1)
                            val dstRect = Rect(0, A4_MARGIN_TOP_PX, A4_WIDTH_PX, A4_MARGIN_TOP_PX + sliceH)
                            pc.drawBitmap(fullBmp, srcRect, dstRect, bmpPaint)

                            if (slices.size > 1) {
                                val pgTxt = "$pageNum / ${slices.size}"
                                val tw = footerPaint.measureText(pgTxt)
                                pc.drawText(pgTxt, (A4_WIDTH_PX - tw) * 0.5f, A4_HEIGHT_PX - 38f, footerPaint)
                            }
                        } finally {
                            pdfDoc.finishPage(page)
                        }
                    }
                } finally {
                    fullBmp.recycle()
                }
            } else {
                // Ultra-tall document fallback: render A4-sized strips on demand so heap stays bounded
                val stripBmp = Bitmap.createBitmap(CANVAS_WIDTH_PX, A4_SLICE_MAX_HEIGHT_PX, Bitmap.Config.ARGB_8888)
                try {
                    val stripCanvas = Canvas(stripBmp)
                    val slices = ArrayList<Pair<Int, Int>>()
                    var startY = 0
                    while (startY < naturalHeight) {
                        val rem = naturalHeight - startY
                        if (rem <= A4_SLICE_MAX_HEIGHT_PX) {
                            slices.add(startY to naturalHeight)
                            break
                        }
                        stripCanvas.drawColor(COLOR_PAPER_BG)
                        stripCanvas.save()
                        stripCanvas.translate(0f, -startY.toFloat())
                        for (cmd in commands) {
                            if (cmd.bottom >= startY && cmd.top <= startY + A4_SLICE_MAX_HEIGHT_PX) {
                                cmd.draw(stripCanvas)
                            }
                        }
                        stripCanvas.restore()
                        val stripLum = computeBitmapRowLuminance(stripBmp)
                        val relBreak = findCleanBreakRow(
                            rowLuminance = stripLum,
                            startY = 0,
                            maxSliceHeight = A4_SLICE_MAX_HEIGHT_PX - 1,
                        ).coerceIn(200, A4_SLICE_MAX_HEIGHT_PX)
                        val nextY = (startY + relBreak).coerceAtMost(naturalHeight)
                        slices.add(startY to nextY)
                        startY = nextY
                    }

                    slices.forEachIndexed { idx, (sTop, sEnd) ->
                        val pageNum = idx + 1
                        val sliceH = (sEnd - sTop).coerceIn(1, A4_SLICE_MAX_HEIGHT_PX)
                        stripCanvas.drawColor(COLOR_PAPER_BG)
                        stripCanvas.save()
                        stripCanvas.translate(0f, -sTop.toFloat())
                        for (cmd in commands) {
                            if (cmd.bottom >= sTop && cmd.top <= sEnd) {
                                cmd.draw(stripCanvas)
                            }
                        }
                        stripCanvas.restore()

                        val page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(A4_WIDTH_PX, A4_HEIGHT_PX, pageNum).create())
                        try {
                            val pc = page.canvas
                            pc.drawColor(COLOR_PAPER_BG)
                            val srcRect = Rect(0, 0, CANVAS_WIDTH_PX, sliceH)
                            val dstRect = Rect(0, A4_MARGIN_TOP_PX, A4_WIDTH_PX, A4_MARGIN_TOP_PX + sliceH)
                            pc.drawBitmap(stripBmp, srcRect, dstRect, bmpPaint)
                            if (slices.size > 1) {
                                val pgTxt = "$pageNum / ${slices.size}"
                                val tw = footerPaint.measureText(pgTxt)
                                pc.drawText(pgTxt, (A4_WIDTH_PX - tw) * 0.5f, A4_HEIGHT_PX - 38f, footerPaint)
                            }
                        } finally {
                            pdfDoc.finishPage(page)
                        }
                    }
                } finally {
                    stripBmp.recycle()
                }
            }
            pdfDoc.writeTo(outputStream)
            outputStream.flush()
        } finally {
            runCatching { pdfDoc.close() }
        }
    }

    suspend fun buildPaginatedPdfBytes(vault: VaultManager, note: Note): ByteArray =
        ByteArrayOutputStream().use { bos ->
            writePaginatedPdfToStream(vault, note, bos)
            bos.toByteArray()
        }

    suspend fun exportLongImagePng(
        context: Context,
        vault: VaultManager,
        note: Note,
        destUri: Uri? = null,
    ): File? = withContext(Dispatchers.IO) {
        if (destUri != null) {
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                writeLongImagePngToStream(vault, note, out)
            } ?: error("无法写入图片文件")
            return@withContext null
        }
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(outDir, safeExportFileName(note, ".png"))
        FileOutputStream(outFile).use { fos ->
            writeLongImagePngToStream(vault, note, fos)
        }
        withContext(Dispatchers.Main) {
            shareExportedFile(context, outFile, "image/png", "导出长图")
        }
        outFile
    }

    suspend fun exportPaginatedPdf(
        context: Context,
        vault: VaultManager,
        note: Note,
        destUri: Uri? = null,
    ): File? = withContext(Dispatchers.IO) {
        if (destUri != null) {
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                writePaginatedPdfToStream(vault, note, out)
            } ?: error("无法写入 PDF 文件")
            return@withContext null
        }
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(outDir, safeExportFileName(note, ".pdf"))
        FileOutputStream(outFile).use { fos ->
            writePaginatedPdfToStream(vault, note, fos)
        }
        withContext(Dispatchers.Main) {
            shareExportedFile(context, outFile, OfficeCodec.PDF_MIME, "导出 PDF")
        }
        outFile
    }

    private fun shareExportedFile(
        context: Context,
        file: File,
        mime: String,
        chooserTitle: String,
    ) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }
}
