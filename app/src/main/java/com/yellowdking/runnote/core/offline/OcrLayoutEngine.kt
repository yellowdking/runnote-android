package com.yellowdking.runnote.core.offline

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class OcrTextBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val centerX: Double get() = (left + right) * 0.5
    val centerY: Double get() = (top + bottom) * 0.5
}

data class DetectedGridRules(
    val horizontalYs: List<Int> = emptyList(),
    val verticalXs: List<Int> = emptyList(),
)

data class OcrLayoutResult(
    val plainText: String,
    val richMarkdown: String,
    val hasTable: Boolean,
    val tableMarkdown: String,
    val tableHtml: String,
    val formulas: List<String> = emptyList(),
)

/**
 * Pure-Kotlin 2D OCR layout analyzer:
 * 1. Reconstructs multi-row, multi-column aligned bounding boxes (assisted by optional pixel grid rules)
 *    into editable GFM Markdown tables and `<table class="rn-table">` HTML.
 * 2. Recognizes mathematical Unicode expressions (superscripts, subscripts, roots, fractions, integrals,
 *    summations, relations, Greek symbols) and normalizes them into `$...$` / `$$...$$` formulas.
 */
object OcrLayoutEngine {

    private val SUPERSCRIPT_MAP: Map<Char, String> = mapOf(
        '⁰' to "0",
        '¹' to "1",
        '²' to "2",
        '³' to "3",
        '⁴' to "4",
        '⁵' to "5",
        '⁶' to "6",
        '⁷' to "7",
        '⁸' to "8",
        '⁹' to "9",
        '⁺' to "+",
        '⁻' to "-",
        '⁼' to "=",
        'ⁿ' to "n",
        'ⁱ' to "i",
    )

    private val SUBSCRIPT_MAP: Map<Char, String> = mapOf(
        '₀' to "0",
        '₁' to "1",
        '₂' to "2",
        '₃' to "3",
        '₄' to "4",
        '₅' to "5",
        '₆' to "6",
        '₇' to "7",
        '₈' to "8",
        '₉' to "9",
        '₊' to "+",
        '₋' to "-",
        '₌' to "=",
        'ₐ' to "a",
        'ₑ' to "e",
        'ᵢ' to "i",
        'ⱼ' to "j",
        'ₖ' to "k",
        'ₙ' to "n",
        'ₓ' to "x",
    )

    private val MATH_SYMBOL_MAP: Map<Char, String> = mapOf(
        '≤' to "\\le ",
        '≥' to "\\ge ",
        '≠' to "\\ne ",
        '≈' to "\\approx ",
        '≡' to "\\equiv ",
        '±' to "\\pm ",
        '∓' to "\\mp ",
        '×' to "\\times ",
        '÷' to "\\div ",
        '·' to "\\cdot ",
        '∞' to "\\infty ",
        '∑' to "\\sum ",
        '∏' to "\\prod ",
        '∫' to "\\int ",
        '∂' to "\\partial ",
        '∇' to "\\nabla ",
        '∈' to "\\in ",
        '∉' to "\\notin ",
        '⊂' to "\\subset ",
        '⊆' to "\\subseteq ",
        '∪' to "\\cup ",
        '∩' to "\\cap ",
        '→' to "\\to ",
        '⇒' to "\\Rightarrow ",
        '⇔' to "\\Leftrightarrow ",
        'α' to "\\alpha ",
        'β' to "\\beta ",
        'γ' to "\\gamma ",
        'δ' to "\\delta ",
        'ε' to "\\epsilon ",
        'θ' to "\\theta ",
        'λ' to "\\lambda ",
        'μ' to "\\mu ",
        'π' to "\\pi ",
        'ρ' to "\\rho ",
        'σ' to "\\sigma ",
        'τ' to "\\tau ",
        'φ' to "\\phi ",
        'ω' to "\\omega ",
        'Δ' to "\\Delta ",
        'Σ' to "\\Sigma ",
        'Π' to "\\Pi ",
        'Ω' to "\\Omega ",
    )

    private val PAREN_SQRT_REGEX = Regex("""√\s*\(([^()]+)\)""")
    private val TOKEN_SQRT_REGEX = Regex("""√\s*([A-Za-z0-9\\^{}_.]+)""")
    private val CUBE_ROOT_REGEX = Regex("""∛\s*([A-Za-z0-9\\^{}_.]+)""")
    private val PAREN_FRAC_REGEX = Regex("""\(([^()]+)\)\s*/\s*\(([^()]+)\)""")
    private val SIMPLE_ALG_FRAC_REGEX = Regex("""(?<![A-Za-z0-9/:])([A-Za-z0-9]+(?:\^\{[^}]+\})?)\s*/\s*([A-Za-z][A-Za-z0-9]*(?:\^\{[^}]+\})?|[0-9]+)(?![A-Za-z0-9/])""")
    private val EQUATION_HINT_REGEX = Regex("""[A-Za-z0-9)\]}]\s*[=<>≤≥≠≈]\s*[-+√∑∫A-Za-z0-9(\[{]""")

    // ---- Pixel Grid Rule Detection ----

    fun detectGridRulesFromBitmap(bitmap: Bitmap): DetectedGridRules {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 24 || h < 24) return DetectedGridRules()
            val maxSampleSide = 1024
            val scale = if (max(w, h) > maxSampleSide) {
                maxSampleSide.toFloat() / max(w, h).toFloat()
            } else {
                1.0f
            }
            val workBmp = if (scale < 0.99f) {
                val sw = (w * scale).toInt().coerceAtLeast(16)
                val sh = (h * scale).toInt().coerceAtLeast(16)
                Bitmap.createScaledBitmap(bitmap, sw, sh, true) ?: bitmap
            } else {
                bitmap
            }
            try {
                val sw = workBmp.width
                val sh = workBmp.height
                val pixels = IntArray(sw * sh)
                workBmp.getPixels(pixels, 0, sw, 0, 0, sw, sh)
                val rules = detectGridRulesFromArgb(pixels, sw, sh)
                if (scale < 0.99f) {
                    val inv = 1.0f / scale
                    DetectedGridRules(
                        horizontalYs = rules.horizontalYs.map { (it * inv).toInt() },
                        verticalXs = rules.verticalXs.map { (it * inv).toInt() },
                    )
                } else {
                    rules
                }
            } finally {
                if (workBmp !== bitmap) {
                    runCatching { workBmp.recycle() }
                }
            }
        } catch (_: Throwable) {
            DetectedGridRules()
        }
    }

    fun detectGridRulesFromArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): DetectedGridRules {
        if (width < 16 || height < 16 || pixels.size < width * height) {
            return DetectedGridRules()
        }
        // Estimate background luminance from border samples
        var lumSum = 0L
        var lumCnt = 0
        val stepX = max(1, width / 32)
        val stepY = max(1, height / 32)
        for (y in 0 until height step stepY) {
            for (x in 0 until width step stepX) {
                val c = pixels[y * width + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                lumSum += (r * 77 + g * 150 + b * 29) shr 8
                lumCnt++
            }
        }
        val bgLum = if (lumCnt > 0) (lumSum / lumCnt).toInt() else 240
        val isDarkBg = bgLum < 110

        fun isLinePixel(c: Int): Boolean {
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            return if (isDarkBg) lum > bgLum + 42 else lum < bgLum - 36
        }

        val minHorizRun = max(12, (width * 0.35f).toInt())
        val rawHoriz = ArrayList<Int>()
        for (y in 0 until height) {
            var maxRun = 0
            var curRun = 0
            val rowOff = y * width
            for (x in 0 until width) {
                if (isLinePixel(pixels[rowOff + x])) {
                    curRun++
                    if (curRun > maxRun) maxRun = curRun
                } else {
                    curRun = 0
                }
            }
            if (maxRun >= minHorizRun) rawHoriz.add(y)
        }

        val minVertRun = max(12, (height * 0.24f).toInt())
        val rawVert = ArrayList<Int>()
        for (x in 0 until width) {
            var maxRun = 0
            var curRun = 0
            for (y in 0 until height) {
                if (isLinePixel(pixels[y * width + x])) {
                    curRun++
                    if (curRun > maxRun) maxRun = curRun
                } else {
                    curRun = 0
                }
            }
            if (maxRun >= minVertRun) rawVert.add(x)
        }

        return DetectedGridRules(
            horizontalYs = mergeAdjacentCoords(rawHoriz, maxGap = 4),
            verticalXs = mergeAdjacentCoords(rawVert, maxGap = 4),
        )
    }

    private fun mergeAdjacentCoords(sortedCoords: List<Int>, maxGap: Int): List<Int> {
        if (sortedCoords.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        var clusterStart = sortedCoords[0]
        var clusterEnd = sortedCoords[0]
        for (i in 1 until sortedCoords.size) {
            val v = sortedCoords[i]
            if (v - clusterEnd <= maxGap) {
                clusterEnd = v
            } else {
                out.add((clusterStart + clusterEnd) / 2)
                clusterStart = v
                clusterEnd = v
            }
        }
        out.add((clusterStart + clusterEnd) / 2)
        return out
    }

    // ---- Math Detection & LaTeX Normalization ----

    fun hasMathIndicators(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        for (ch in trimmed) {
            if (ch in SUPERSCRIPT_MAP || ch in SUBSCRIPT_MAP || ch in MATH_SYMBOL_MAP || ch == '√' || ch == '∛') {
                return true
            }
        }
        if ('^' in trimmed || "\\frac" in trimmed || "\\sqrt" in trimmed) return true
        if (EQUATION_HINT_REGEX.containsMatchIn(trimmed)) {
            val cjkCount = trimmed.count { it.code in 0x4E00..0x9FFF }
            if (cjkCount * 3 <= trimmed.length) return true
        }
        return false
    }

    /**
     * Converts raw mathematical expression text (such as `x² + y² = r²`, `√(a+b) ≤ c`, `∑ xᵢ`)
     * into clean inner LaTeX notation (`x^{2} + y^{2} = r^{2}`, `\sqrt{a+b} \le c`, `\sum x_{i}`).
     */
    fun normalizeMathExpressionToLatex(expr: String): String {
        val raw = expr.trim()
        if (raw.isEmpty()) return ""

        val sb = StringBuilder(raw.length + 16)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch in SUPERSCRIPT_MAP) {
                val sup = StringBuilder()
                while (i < raw.length && raw[i] in SUPERSCRIPT_MAP) {
                    sup.append(SUPERSCRIPT_MAP[raw[i]])
                    i++
                }
                sb.append("^{").append(sup).append('}')
                continue
            }
            if (ch in SUBSCRIPT_MAP) {
                val sub = StringBuilder()
                while (i < raw.length && raw[i] in SUBSCRIPT_MAP) {
                    sub.append(SUBSCRIPT_MAP[raw[i]])
                    i++
                }
                sb.append("_{").append(sub).append('}')
                continue
            }
            val mapped = MATH_SYMBOL_MAP[ch]
            if (mapped != null) {
                sb.append(mapped)
                i++
                continue
            }
            sb.append(ch)
            i++
        }

        var out = sb.toString()
        out = PAREN_SQRT_REGEX.replace(out) { m -> "\\sqrt{${m.groupValues[1].trim()}}" }
        out = TOKEN_SQRT_REGEX.replace(out) { m -> "\\sqrt{${m.groupValues[1].trim()}}" }
        out = CUBE_ROOT_REGEX.replace(out) { m -> "\\sqrt[3]{${m.groupValues[1].trim()}}" }
        out = PAREN_FRAC_REGEX.replace(out) { m ->
            "\\frac{${m.groupValues[1].trim()}}{${m.groupValues[2].trim()}}"
        }
        if ('=' in out || '\\' in out || '^' in out || '_' in out) {
            out = SIMPLE_ALG_FRAC_REGEX.replace(out) { m ->
                val num = m.groupValues[1]
                val den = m.groupValues[2]
                // Avoid turning plain dates like 2026/12 into \frac
                if (num.length == 4 && num.all(Char::isDigit) && den.all(Char::isDigit)) {
                    m.value
                } else {
                    "\\frac{$num}{$den}"
                }
            }
        }
        return out.replace(Regex("""\s{2,}"""), " ").trim()
    }

    /**
     * Formats a single line into Markdown with `$...$` (inline) or `$$...$$` (standalone equation),
     * returning `(formattedLine, extractedLatexFormulas)`.
     */
    fun formatLineWithMath(line: String, inlineOnly: Boolean = false): Pair<String, List<String>> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return "" to emptyList()
        if (trimmed.startsWith("$") && trimmed.endsWith("$")) {
            val inner = trimmed.trim('$').trim()
            return trimmed to if (inner.isNotEmpty()) listOf(inner) else emptyList()
        }
        if (!hasMathIndicators(trimmed)) {
            return trimmed to emptyList()
        }

        val cjkCount = trimmed.count { it.code in 0x4E00..0x9FFF }
        if (cjkCount == 0) {
            val latex = normalizeMathExpressionToLatex(trimmed)
            val wrapped = if (inlineOnly) "$$latex$" else "$$\n$latex\n$$"
            return wrapped to listOf(latex)
        }

        // Mixed CJK prose + math spans: isolate non-CJK math segments containing math indicators
        val formulas = ArrayList<String>()
        val result = StringBuilder()
        var idx = 0
        while (idx < trimmed.length) {
            val ch = trimmed[idx]
            val isProseChar = ch.code in 0x4E00..0x9FFF ||
                ch in setOf('，', '。', '；', '：', '！', '？', '、', '“', '”', '（', '）')
            if (isProseChar) {
                result.append(ch)
                idx++
            } else {
                val start = idx
                while (idx < trimmed.length) {
                    val c = trimmed[idx]
                    val stop = c.code in 0x4E00..0x9FFF ||
                        c in setOf('，', '。', '；', '：', '！', '？', '、', '“', '”')
                    if (stop) break
                    idx++
                }
                val span = trimmed.substring(start, idx)
                val leadWs = span.takeWhile(Char::isWhitespace)
                val tailWs = span.takeLastWhile(Char::isWhitespace)
                val core = span.trim()
                if (core.isNotEmpty() && hasMathIndicators(core)) {
                    val latex = normalizeMathExpressionToLatex(core)
                    formulas.add(latex)
                    result.append(leadWs).append('$').append(latex).append('$').append(tailWs)
                } else {
                    result.append(span)
                }
            }
        }
        return result.toString() to formulas
    }

    // ---- 2D Bounding-Box Layout & Table Reconstruction ----

    private data class RowCluster(
        val boxes: MutableList<OcrTextBox>,
    ) {
        val top: Int get() = boxes.minOf { it.top }
        val bottom: Int get() = boxes.maxOf { it.bottom }
        val meanCenterY: Double get() = boxes.sumOf { it.centerY } / boxes.size.coerceAtLeast(1).toDouble()
    }

    private data class ColAnchor(
        var minLeft: Int,
        var maxRight: Int,
        var sumCenterX: Double,
        var count: Int,
    ) {
        val centerX: Double get() = sumCenterX / count.coerceAtLeast(1).toDouble()
    }

    private sealed interface LayoutBlock {
        data class Paragraph(val rows: List<RowCluster>) : LayoutBlock
        data class Table(val headers: List<String>, val bodyRows: List<List<String>>) : LayoutBlock
    }

    fun analyzeLayout(
        boxes: List<OcrTextBox>,
        gridRules: DetectedGridRules = DetectedGridRules(),
    ): OcrLayoutResult {
        val cleanBoxes = boxes
            .mapNotNull { b ->
                val txt = b.text.trim()
                if (txt.isEmpty()) null else b.copy(
                    text = txt,
                    right = max(b.left + 1, b.right),
                    bottom = max(b.top + 1, b.bottom),
                )
            }
        if (cleanBoxes.isEmpty()) {
            return OcrLayoutResult(
                plainText = "",
                richMarkdown = "",
                hasTable = false,
                tableMarkdown = "",
                tableHtml = "",
                formulas = emptyList(),
            )
        }

        val heights = cleanBoxes.map { it.height }.sorted()
        val medH = heights[heights.size / 2].coerceAtLeast(10)
        val rowMergeThreshold = max(8.0, medH * 0.62)

        val sortedByY = cleanBoxes.sortedWith(compareBy<OcrTextBox> { it.centerY }.thenBy { it.left })
        val rows = ArrayList<RowCluster>()
        for (box in sortedByY) {
            var matchedRow: RowCluster? = null
            var bestDy = Double.MAX_VALUE
            for (row in rows) {
                val dy = abs(box.centerY - row.meanCenterY)
                if (dy <= rowMergeThreshold && dy < bestDy) {
                    val minMidY = min(box.centerY, row.meanCenterY)
                    val maxMidY = max(box.centerY, row.meanCenterY)
                    val separatedByHorizRule = gridRules.horizontalYs.any { ry ->
                        ry.toDouble() > minMidY + 2.0 && ry.toDouble() < maxMidY - 2.0
                    }
                    if (!separatedByHorizRule) {
                        matchedRow = row
                        bestDy = dy
                    }
                }
            }
            if (matchedRow != null) {
                matchedRow.boxes.add(box)
            } else {
                rows.add(RowCluster(mutableListOf(box)))
            }
        }
        rows.sortBy { it.meanCenterY }
        for (row in rows) {
            row.boxes.sortBy { it.left }
        }

        val blocks = segmentBlocksAndReconstructTables(rows, medH, gridRules)
        val allFormulas = ArrayList<String>()
        val plainParts = ArrayList<String>()
        val mdParts = ArrayList<String>()
        val tableMdParts = ArrayList<String>()
        val tableHtmlParts = ArrayList<String>()

        for (block in blocks) {
            when (block) {
                is LayoutBlock.Paragraph -> {
                    val visualRows = block.rows.map { row ->
                        val sb = StringBuilder()
                        var hasWide = false
                        for ((bIdx, b) in row.boxes.withIndex()) {
                            if (bIdx > 0) {
                                val gap = b.left - row.boxes[bIdx - 1].right
                                val prevTxt = row.boxes[bIdx - 1].text
                                val currTxt = b.text
                                when {
                                    gap >= (medH * 1.8).toInt() -> {
                                        sb.append("  ")
                                        hasWide = true
                                    }
                                    prevTxt.isNotEmpty() && currTxt.isNotEmpty() &&
                                        (OcrPreprocessEngine.isCjkOrFullwidth(prevTxt.last()) || OcrPreprocessEngine.isCjkOrFullwidth(currTxt.first())) -> {
                                        if (gap >= (medH * 1.1).toInt()) sb.append(' ')
                                    }
                                    else -> sb.append(' ')
                                }
                            }
                            sb.append(b.text)
                        }
                        val rowText = sb.toString().trim()
                        val boxHeights = row.boxes.map { it.height }.sorted()
                        val rowH = boxHeights[boxHeights.size / 2].coerceAtLeast(1).toFloat()
                        OcrVisualRow(
                            text = rowText,
                            left = row.boxes.minOf { it.left }.toFloat(),
                            right = row.boxes.maxOf { it.right }.toFloat(),
                            top = row.top.toFloat(),
                            bottom = row.bottom.toFloat(),
                            height = rowH,
                            segmentCount = row.boxes.size,
                            hasWideGap = hasWide,
                        )
                    }
                    val reflowedPara = OcrSmartFormatter.reflowVisualRows(visualRows, proofread = true)
                    if (reflowedPara.isNotBlank()) {
                        plainParts.add(reflowedPara)
                    }
                    val paraLines = ArrayList<String>()
                    for (rawLine in reflowedPara.split('\n')) {
                        val (formatted, extracted) = formatLineWithMath(rawLine, inlineOnly = false)
                        allFormulas.addAll(extracted)
                        if (formatted.isNotBlank()) paraLines.add(formatted)
                    }
                    if (paraLines.isNotEmpty()) {
                        mdParts.add(paraLines.joinToString("\n"))
                    }
                }
                is LayoutBlock.Table -> {
                    val proofHeaders = block.headers.map { OcrSmartFormatter.proofreadText(it) }
                    val proofBody = block.bodyRows.map { r -> r.map { OcrSmartFormatter.proofreadText(it) } }
                    plainParts.add(
                        buildList {
                            add(proofHeaders.joinToString("  "))
                            proofBody.forEach { add(it.joinToString("  ")) }
                        }.joinToString("\n")
                    )
                    val normHeaders = proofHeaders.map { cell ->
                        val (fmt, ex) = formatLineWithMath(cell, inlineOnly = true)
                        allFormulas.addAll(ex)
                        fmt
                    }
                    val normBody = proofBody.map { r ->
                        r.map { cell ->
                            val (fmt, ex) = formatLineWithMath(cell, inlineOnly = true)
                            allFormulas.addAll(ex)
                            fmt
                        }
                    }
                    val tMd = renderGfmTable(normHeaders, normBody)
                    val tHtml = renderHtmlTable(normHeaders, normBody)
                    tableMdParts.add(tMd)
                    tableHtmlParts.add(tHtml)
                    mdParts.add(tMd)
                }
            }
        }

        val plainText = plainParts.joinToString("\n").trim()

        return OcrLayoutResult(
            plainText = plainText,
            richMarkdown = mdParts.joinToString("\n\n").trim(),
            hasTable = tableMdParts.isNotEmpty(),
            tableMarkdown = tableMdParts.joinToString("\n\n").trim(),
            tableHtml = tableHtmlParts.joinToString("\n").trim(),
            formulas = allFormulas.distinct(),
        )
    }

    private fun segmentBlocksAndReconstructTables(
        rows: List<RowCluster>,
        medH: Int,
        gridRules: DetectedGridRules,
    ): List<LayoutBlock> {
        val out = ArrayList<LayoutBlock>()
        var i = 0
        while (i < rows.size) {
            if (rows[i].boxes.size >= 2) {
                val start = i
                var end = i
                var j = i + 1
                while (j < rows.size) {
                    val gapY = rows[j].top - rows[end].bottom
                    if (gapY > medH * 4) break
                    if (rows[j].boxes.size >= 2) {
                        end = j
                        j++
                    } else if (
                        j + 1 < rows.size &&
                        rows[j + 1].boxes.size >= 2 &&
                        (rows[j + 1].top - rows[j].bottom) <= medH * 3
                    ) {
                        // Allow single sparse row inside a table
                        end = j + 1
                        j += 2
                    } else {
                        break
                    }
                }
                val candidateRows = rows.subList(start, end + 1)
                val builtTable = tryBuildTable(candidateRows, medH, gridRules)
                if (builtTable != null) {
                    out.add(builtTable)
                    i = end + 1
                    continue
                }
            }
            val pStart = i
            i++
            while (i < rows.size && rows[i].boxes.size < 2) {
                val gap = rows[i].top - rows[i - 1].bottom
                if (gap > medH * 2) break
                i++
            }
            out.add(LayoutBlock.Paragraph(rows.subList(pStart, i)))
        }
        return out
    }

    private fun tryBuildTable(
        candidateRows: List<RowCluster>,
        medH: Int,
        gridRules: DetectedGridRules,
    ): LayoutBlock.Table? {
        val multiCellRowCount = candidateRows.count { it.boxes.size >= 2 }
        if (candidateRows.size < 2 || multiCellRowCount < 2) return null

        val allTableLeft = candidateRows.minOf { r -> r.boxes.minOf { it.left } }
        val allTableRight = candidateRows.maxOf { r -> r.boxes.maxOf { it.right } }
        val interiorVertRules = gridRules.verticalXs.filter { vx ->
            vx > allTableLeft + 4 && vx < allTableRight - 4
        }.sorted()

        // Build column anchors
        val anchors = ArrayList<ColAnchor>()
        if (interiorVertRules.isNotEmpty()) {
            val boundaries = buildList {
                add(allTableLeft)
                addAll(interiorVertRules)
                add(allTableRight)
            }
            for (k in 0 until boundaries.size - 1) {
                val l = boundaries[k]
                val r = boundaries[k + 1]
                if (r - l >= 6) {
                    anchors.add(ColAnchor(l, r, (l + r) * 0.5, 1))
                }
            }
        }

        if (anchors.size < 2) {
            anchors.clear()
            // Cluster boxes across rows by horizontal alignment (left / center / right / X-overlap)
            val allBoxes = candidateRows.flatMap { it.boxes }.sortedBy { it.centerX }
            val alignTol = max(12.0, medH * 1.45)
            for (b in allBoxes) {
                var bestIdx = -1
                var bestScore = Double.MAX_VALUE
                for ((idx, anc) in anchors.withIndex()) {
                    val overlap = min(b.right, anc.maxRight) - max(b.left, anc.minLeft)
                    val minW = min(b.width, (anc.maxRight - anc.minLeft).coerceAtLeast(1))
                    val hasOverlap = overlap > minW * 0.22
                    val leftDiff = abs(b.left - anc.minLeft).toDouble()
                    val centerDiff = abs(b.centerX - anc.centerX)
                    val rightDiff = abs(b.right - anc.maxRight).toDouble()
                    val aligned = hasOverlap || leftDiff <= alignTol || centerDiff <= alignTol || rightDiff <= alignTol
                    if (aligned) {
                        val score = minOf(leftDiff, centerDiff, rightDiff)
                        if (score < bestScore) {
                            bestScore = score
                            bestIdx = idx
                        }
                    }
                }
                if (bestIdx >= 0) {
                    val anc = anchors[bestIdx]
                    anc.minLeft = min(anc.minLeft, b.left)
                    anc.maxRight = max(anc.maxRight, b.right)
                    anc.sumCenterX += b.centerX
                    anc.count += 1
                } else {
                    anchors.add(ColAnchor(b.left, b.right, b.centerX, 1))
                }
            }
            anchors.sortBy { it.centerX }

            // Split any anchor where a single row has 2 distinct boxes with clear horizontal separation
            var splitOccurred = true
            var guard = 0
            while (splitOccurred && guard < 8) {
                splitOccurred = false
                guard++
                outer@ for (row in candidateRows) {
                    if (row.boxes.size < 2) continue
                    val byCol = LinkedHashMap<Int, MutableList<OcrTextBox>>()
                    for (b in row.boxes) {
                        val cIdx = anchors.indices.minByOrNull { abs(anchors[it].centerX - b.centerX) } ?: 0
                        byCol.getOrPut(cIdx) { mutableListOf() }.add(b)
                    }
                    for ((cIdx, grouped) in byCol) {
                        if (grouped.size >= 2) {
                            val sortedG = grouped.sortedBy { it.left }
                            val b1 = sortedG[0]
                            val b2 = sortedG[1]
                            if (b2.left - b1.right >= max(8, (medH * 0.6).toInt())) {
                                anchors[cIdx] = ColAnchor(b1.left, b1.right, b1.centerX, 1)
                                anchors.add(cIdx + 1, ColAnchor(b2.left, b2.right, b2.centerX, 1))
                                anchors.sortBy { it.centerX }
                                splitOccurred = true
                                break@outer
                            }
                        }
                    }
                }
            }
        }

        val colCount = anchors.size
        if (colCount < 2 || colCount > 16) return null

        val grid = ArrayList<MutableList<String>>(candidateRows.size)
        for (row in candidateRows) {
            val cells = MutableList(colCount) { "" }
            for (b in row.boxes) {
                val colIdx = anchors.indices.minByOrNull { idx ->
                    val anc = anchors[idx]
                    when {
                        b.centerX >= anc.minLeft && b.centerX <= anc.maxRight -> 0.0
                        else -> abs(anc.centerX - b.centerX)
                    }
                } ?: 0
                val prev = cells[colIdx]
                cells[colIdx] = if (prev.isEmpty()) b.text else "$prev ${b.text}"
            }
            grid.add(cells)
        }

        // Drop completely empty columns
        val nonEmptyCols = (0 until colCount).filter { c -> grid.any { it[c].isNotBlank() } }
        if (nonEmptyCols.size < 2) return null

        val compactGrid = grid.map { r -> nonEmptyCols.map { c -> r[c].trim() } }
        val populatedRows = compactGrid.count { r -> r.count(String::isNotBlank) >= 2 }
        if (populatedRows < 2) return null

        return LayoutBlock.Table(
            headers = compactGrid.first(),
            bodyRows = compactGrid.drop(1),
        )
    }

    private fun escapeGfmCell(raw: String): String =
        raw.replace("\r", " ")
            .replace("\n", " ")
            .replace("|", "\\|")
            .trim()

    private fun escapeHtmlCell(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .trim()

    fun renderGfmTable(headers: List<String>, bodyRows: List<List<String>>): String {
        if (headers.isEmpty()) return ""
        val cols = headers.size
        val sb = StringBuilder()
        sb.append("| ").append(headers.joinToString(" | ") { escapeGfmCell(it) }).append(" |\n")
        sb.append("| ").append((0 until cols).joinToString(" | ") { "---" }).append(" |")
        for (row in bodyRows) {
            val padded = (0 until cols).map { idx -> escapeGfmCell(row.getOrElse(idx) { "" }) }
            sb.append("\n| ").append(padded.joinToString(" | ")).append(" |")
        }
        return sb.toString()
    }

    fun renderHtmlTable(headers: List<String>, bodyRows: List<List<String>>): String {
        if (headers.isEmpty()) return ""
        val cols = headers.size
        val sb = StringBuilder()
        sb.append("<table class=\"rn-table\"><thead><tr>")
        for (h in headers) {
            sb.append("<th>").append(escapeHtmlCell(h)).append("</th>")
        }
        sb.append("</tr></thead><tbody>")
        for (row in bodyRows) {
            sb.append("<tr>")
            for (idx in 0 until cols) {
                sb.append("<td>").append(escapeHtmlCell(row.getOrElse(idx) { "" })).append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</tbody></table>")
        return sb.toString()
    }
}
