package com.yellowdking.runnote.core.offline

import com.yellowdking.runnote.data.isGfmTableSeparator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class OcrVisualRow(
    val text: String,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val height: Float = max(1f, bottom - top),
    val segmentCount: Int = 1,
    val hasWideGap: Boolean = text.contains("  "),
)

/**
 * Post-OCR Smart Layout Reflow & Context-Aware Proofreading Engine:
 * 1. Per-column geometric + semantic paragraph reflow ([reflowVisualRows]) that merges soft-wrapped
 *    prose continuation lines while preserving headings, numbered/bulleted lists, key-value rows,
 *    tabular multi-column rows, formulas, and paragraph breaks.
 * 2. Context-aware punctuation restoration & lexical disambiguation ([proofreadText]) that balances
 *    nested CJK double/single quotes (`“...”`, `‘...’`), repairs CJK sentence punctuation (`。`, `，`,
 *    `：`, `；`, `？`, `！`, `（）`, `……`, `——`), fixes multilingual Katakana/fullwidth lookalikes in
 *    Chinese context, and resolves high-certainty numeric & Chinese visual-confusion collocations
 *    without touching versions (`v4.6.0`), decimals (`3.14`), times (`12:30`), URLs, code, or inch marks (`24"`).
 */
object OcrSmartFormatter {

    private val PROTECTED_SPAN_REGEX = Regex(
        """`[^`\n]+`|\$\$[\s\S]+?\$\$|\$[^$\n]{1,120}\$|https?://[^\s)\]>”’]+|\[[^\]]*\]\([^)\n]+\)""",
    )
    private val HEADING_MD_REGEX = Regex("""^#{1,6}\s+\S.*$""")
    private val HEADING_CJK_SECTION_REGEX = Regex(
        """^第[一二三四五六七八九十百千零〇0-9]+[章节篇部分条卷回讲课](?:[\s:：、.．]|$).{0,32}$""",
    )
    private val HEADING_EN_SECTION_REGEX = Regex(
        """^(?:Chapter|Section|Part|Appendix)\s+[0-9IVXLC]+\b.{0,40}$""",
        RegexOption.IGNORE_CASE,
    )
    private val LIST_BULLET_REGEX = Regex("""^(?:[-*+]\s+\S|[•·▪◦▶►✓✔☑☐]\s*\S).*$""")
    private val LIST_NUMBERED_REGEX = Regex("""^\d{1,3}(?:\.(?!\d)\s*\S|[、）)]\s*\S).*$""")
    private val LIST_PAREN_REGEX = Regex("""^[（(]\s*(?:\d{1,3}|[一二三四五六七八九十]{1,3}|[A-Za-z])\s*[）)]\s*\S.*$""")
    private val LIST_CIRCLED_REGEX = Regex("""^[①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳]\s*.*$""")
    private val LIST_CJK_NUM_REGEX = Regex("""^[一二三四五六七八九十]{1,3}[、.．]\s*\S.*$""")
    private val LIST_ALPHA_REGEX = Regex("""^[A-Za-z][.)、]\s+\S.*$""")
    private val KEY_VALUE_SHORT_REGEX = Regex("""^[\u4E00-\u9FFFA-Za-z0-9_]{2,10}\s*[:：]\s*\S.{0,30}$""")
    private val COMPOUND_HYPHEN_PREFIXES = setOf(
        "self", "well", "cross", "multi", "non", "pre", "post", "sub", "anti",
        "semi", "high", "low", "real", "open", "full", "half", "end", "state",
        "two", "three", "four", "co", "re", "ex", "all", "mid", "ultra",
    )

    private const val KATAKANA_YI_PREFIXES = "第统唯单逐之这那每任同合归专不又再某另头初周万百千十"
    private const val KATAKANA_YI_SUFFIXES =
        "个定致些直般起样百千万亿年月日天周时分秒次点项种步部方边面层条份页章篇节段行句词字位名员套批轮番场回遍下会儿体律概向来生世切共并同再二三四五六七八九十两半系瞬开端早晚夜旦度级流线览目如贯"

    private const val CJK_NUMERIC_UNITS =
        "年月日号时分秒点元块角万亿千百个次页章节条项人米克斤吨升度倍折岁天周步层份位名台套张篇行字"

    private val DIGIT_O_DIGIT_REGEX = Regex("""(?<=\d)O(?=\d)""")
    private val LEADING_O_DECIMAL_REGEX = Regex("""(?<![A-Za-z0-9])O(?=\.\d)""")
    private val DIGIT_O_UNIT_REGEX = Regex("""(?<=\d)O(?=[.%‰$CJK_NUMERIC_UNITS]|\d)""")
    private val LETTER_L_PERCENT_REGEX = Regex("""(?<![A-Za-z])[lI](?=\d{2}\s*%)""")
    private val DIGIT_L_DIGIT_REGEX = Regex("""(?<=\d)[lI](?=\d)""")
    private val LETTER_L_ZERO_UNIT_REGEX = Regex("""(?<![A-Za-z])[lI](?=0{1,3}\s*[%‰$CJK_NUMERIC_UNITS])""")
    private val CJK_YEAR_ZERO_REGEX = Regex("""[一二三四五六七八九〇零][一二三四五六七八九〇零口ロ]{1,4}年?""")

    private val TRAILING_QUOTE_O_INSIDE_REGEX = Regex("""([\u4E00-\u9FFF])[oO]([”’])""")
    private val TRAILING_DELIM_O_OUTSIDE_REGEX = Regex("""([\u4E00-\u9FFF][”’）》】」])[oO0](?=$|\s)""")
    private val TRAILING_CLAUSE_O_END_REGEX = Regex("""([\u4E00-\u9FFF]{3,})[oO]$""")
    private val TRAILING_MIDDLE_DOT_BEFORE_END_REGEX = Regex("""(?<=[\u4E00-\u9FFF])[·•](?=[”’）》】」』]*\s*$)""")
    private val TRAILING_MIDDLE_DOT_AFTER_CLOSER_REGEX = Regex("""(?<=[\u4E00-\u9FFF][”’）》】」』])[·•](?=\s*$)""")

    private val PARALLEL_QUOTE_CONNECTORS: Set<String> = setOf(
        "与", "和", "及", "或", "跟", "同", "并", "到", "至",
        "以及", "或者", "还是", "改为", "转为", "变为", "换成", "变成",
    )

    private val COLLOCATION_FIXES: List<Pair<String, String>> = listOf(
        // 已 / 己 visual confusions (longer phrases first)
        "身不由已" to "身不由己",
        "损人利已" to "损人利己",
        "各抒已见" to "各抒己见",
        "迫不得已" to "迫不得已",
        "迫不得己" to "迫不得已",
        "赞叹不己" to "赞叹不已",
        "激动不己" to "激动不已",
        "不得己" to "不得已",
        "己就绪" to "已就绪",
        "己完成" to "已完成",
        "己保存" to "已保存",
        "己连通" to "已连通",
        "己配对" to "已配对",
        "自已" to "自己",
        "知已" to "知己",
        "克已" to "克己",
        "已任" to "己任",
        "己经" to "已经",
        "己有" to "已有",
        "己知" to "已知",
        "己故" to "已故",
        "己往" to "已往",
        "己然" to "已然",
        "己久" to "已久",
        "而己" to "而已",
        "早己" to "早已",
        "业己" to "业已",
        // 未 / 末 visual confusions
        "本未倒置" to "本末倒置",
        "舍本逐未" to "舍本逐末",
        "强弩之未" to "强弩之末",
        "末成年" to "未成年",
        "末完成" to "未完成",
        "末保存" to "未保存",
        "末就绪" to "未就绪",
        "周未" to "周末",
        "未尾" to "末尾",
        "期未" to "期末",
        "岁未" to "岁末",
        "月未" to "月末",
        "年未" to "年末",
        "未端" to "末端",
        "未梢" to "末梢",
        "未页" to "末页",
        "未位" to "末位",
        "未班" to "末班",
        "末来" to "未来",
        "末能" to "未能",
        "末必" to "未必",
        "尚末" to "尚未",
        "从末" to "从未",
        "末曾" to "未曾",
        "末免" to "未免",
        "末知" to "未知",
        // 即 / 既 visual confusions
        "一触既发" to "一触即发",
        "若既若离" to "若即若离",
        "可望不可既" to "可望不可即",
        "一如即往" to "一如既往",
        "既使" to "即使",
        "立既" to "立即",
        "既将" to "即将",
        "既刻" to "即刻",
        "既日" to "即日",
        "既便" to "即便",
        "即然" to "既然",
        "即往" to "既往",
        // 候 / 侯 visual confusions
        "全天侯" to "全天候",
        "时侯" to "时候",
        "等侯" to "等候",
        "气侯" to "气候",
        "问侯" to "问候",
        "侯车" to "候车",
        "侯机" to "候机",
        "侯选" to "候选",
        "侯补" to "候补",
        "症侯" to "症候",
        "火侯" to "火候",
        // 拨 / 拔 visual confusions
        "拔打" to "拨打",
        "调拔" to "调拨",
        "拔款" to "拨款",
        "点拔" to "点拨",
        "挑拔" to "挑拨",
        "分拔" to "分拨",
        "海拨" to "海拔",
        "选拨" to "选拔",
        "提拨" to "提拔",
        "挺拨" to "挺拔",
    )

    fun isHanzi(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0xF900..0xFAFF ||
            ch == '〇'
    }

    private fun isCjkPunct(ch: Char): Boolean =
        ch in "，。、：；？！“”‘’（）《》【】「」『』—…·"

    private fun isCjkClosingDelimiter(ch: Char): Boolean =
        ch in "”’）》】」』"

    // =========================================================================
    // 1. Per-Column Geometric + Semantic Paragraph Reflow
    // =========================================================================

    private enum class RowKind {
        PROSE,
        HEADING,
        LIST_ITEM,
        STANDALONE,
    }

    fun reflowVisualRows(
        rows: List<OcrVisualRow>,
        proofread: Boolean = true,
    ): String {
        val clean = rows.mapNotNull { r ->
            val t = r.text.trim()
            if (t.isEmpty()) null else r.copy(
                text = t,
                right = max(r.left + 1f, r.right),
                bottom = max(r.top + 1f, r.bottom),
                height = max(1f, r.height),
            )
        }
        if (clean.isEmpty()) return ""
        if (clean.size == 1) {
            return if (proofread) proofreadText(clean[0].text) else clean[0].text
        }

        val sortedHeights = clean.map { it.height }.sorted()
        val medHeight = max(8f, percentileSorted(sortedHeights, 0.50f))
        val colLeft = percentileSorted(clean.map { it.left }.sorted(), 0.15f)
        val colRight = percentileSorted(clean.map { it.right }.sorted(), 0.85f)
        val colWidth = max(medHeight * 4f, colRight - colLeft)

        val positiveGaps = ArrayList<Float>(clean.size - 1)
        for (i in 1 until clean.size) {
            val g = clean[i].top - clean[i - 1].bottom
            if (g >= -0.25f * medHeight) {
                positiveGaps.add(max(0f, g))
            }
        }
        positiveGaps.sort()
        val medGap = if (positiveGaps.isNotEmpty()) {
            percentileSorted(positiveGaps, 0.50f)
        } else {
            0.35f * medHeight
        }

        fun classifyRow(row: OcrVisualRow): RowKind {
            val txt = row.text
            if (
                row.hasWideGap ||
                txt.contains("  ") ||
                txt.startsWith("|") ||
                txt.endsWith("|") ||
                isGfmTableSeparator(txt) ||
                txt.startsWith("```") ||
                txt.startsWith("$$") ||
                txt.startsWith("> ") ||
                txt == "---"
            ) {
                return RowKind.STANDALONE
            }
            if (
                HEADING_MD_REGEX.matches(txt) ||
                HEADING_CJK_SECTION_REGEX.matches(txt) ||
                HEADING_EN_SECTION_REGEX.matches(txt)
            ) {
                return RowKind.HEADING
            }
            if (clean.size >= 3 && row.height >= 1.28f * medHeight && txt.length <= 42) {
                return RowKind.HEADING
            }
            val rowW = row.right - row.left
            val leftPad = row.left - colLeft
            val rightPad = colRight - row.right
            if (
                colWidth >= 8f * medHeight &&
                rowW <= 0.68f * colWidth &&
                leftPad >= 1.45f * medHeight &&
                rightPad >= 1.45f * medHeight &&
                abs(leftPad - rightPad) <= 1.2f * medHeight &&
                !endsWithContinuationPunct(txt) &&
                !isListItemStart(txt)
            ) {
                return RowKind.HEADING
            }
            if (isListItemStart(txt)) {
                return RowKind.LIST_ITEM
            }
            // Standalone pure math equation row (no CJK prose)
            if (txt.none { isHanzi(it) } && OcrLayoutEngine.hasMathIndicators(txt) && '=' in txt && rowW < 0.80f * colWidth) {
                return RowKind.STANDALONE
            }
            return RowKind.PROSE
        }

        val kinds = clean.map { classifyRow(it) }
        val outBlocks = ArrayList<Pair<RowKind, String>>()
        var curBuf = StringBuilder(clean[0].text)
        var curKind = kinds[0]
        var prevRow = clean[0]

        for (i in 1 until clean.size) {
            val currRow = clean[i]
            val currKind = kinds[i]
            val prevKind = kinds[i - 1]
            val canMerge = shouldMergeContinuationRow(
                prev = prevRow,
                prevKind = prevKind,
                curr = currRow,
                currKind = currKind,
                runningPara = curBuf.toString(),
                colLeft = colLeft,
                colWidth = colWidth,
                medH = medHeight,
                medGap = medGap,
            )

            if (canMerge) {
                appendSoftWrappedContinuation(curBuf, currRow.text)
            } else {
                outBlocks.add(curKind to curBuf.toString())
                curBuf = StringBuilder(currRow.text)
                curKind = currKind
            }
            prevRow = currRow
        }
        outBlocks.add(curKind to curBuf.toString())

        val sb = StringBuilder()
        for ((idx, pair) in outBlocks.withIndex()) {
            val (kind, rawBlock) = pair
            val formatted = if (proofread) proofreadText(rawBlock) else rawBlock
            if (idx > 0) {
                val prevK = outBlocks[idx - 1].first
                val sep = when {
                    prevK == RowKind.LIST_ITEM && kind == RowKind.LIST_ITEM -> "\n"
                    prevK == RowKind.STANDALONE && kind == RowKind.STANDALONE -> "\n"
                    else -> "\n"
                }
                sb.append(sep)
            }
            sb.append(formatted)
        }
        return sb.toString().trim()
    }

    private fun shouldMergeContinuationRow(
        prev: OcrVisualRow,
        prevKind: RowKind,
        curr: OcrVisualRow,
        currKind: RowKind,
        runningPara: String,
        colLeft: Float,
        colWidth: Float,
        medH: Float,
        medGap: Float,
    ): Boolean {
        if (prevKind == RowKind.HEADING || prevKind == RowKind.STANDALONE) return false
        if (currKind != RowKind.PROSE) return false

        val vGap = max(0f, curr.top - prev.bottom)
        val maxAllowedGap = min(1.25f * medH, max(0.82f * medH, 1.72f * max(4f, medGap)))
        if (vGap > maxAllowedGap) return false

        if (max(prev.height, curr.height) > 1.38f * min(prev.height, curr.height)) return false

        // First-line indent indicates start of a new paragraph unless hanging-indented under prev
        val currIndent = curr.left - colLeft
        val prevIndent = prev.left - colLeft
        val currHasFirstLineIndent = currIndent >= 1.35f * medH &&
            !(prevKind == RowKind.LIST_ITEM && abs(currIndent - prevIndent) <= 0.65f * medH)
        if (currHasFirstLineIndent) return false

        val prevRightReach = ((prev.right - colLeft) / max(1f, colWidth)).coerceIn(0f, 1.25f)

        // Do not absorb short standalone key-value rows ("日期：2026-12-07") unless prev clearly wrapped mid-clause
        val currWidthFrac = (curr.right - curr.left) / max(1f, colWidth)
        if (
            currWidthFrac < 0.68f &&
            KEY_VALUE_SHORT_REGEX.matches(curr.text) &&
            (prevRightReach < 0.84f || KEY_VALUE_SHORT_REGEX.matches(prev.text))
        ) {
            return false
        }

        val endsTerminal = endsWithSentenceTerminal(prev.text)
        val hasUnclosed = hasUnclosedPairedDelimiter(runningPara)
        val endsCont = endsWithContinuationPunct(prev.text)

        if (prevRightReach >= 0.84f) {
            if (!endsTerminal || hasUnclosed) return true
            // Terminal punctuation happened to hit right margin: merge only if line spacing is normal (not extra paragraph gap)
            val isParagraphGap = medGap > 2f && vGap >= max(0.58f * medH, 1.35f * medGap)
            return !isParagraphGap && prevRightReach >= 0.90f
        }
        if (prevRightReach >= 0.74f && (!endsTerminal || hasUnclosed)) {
            return true
        }
        if (hasUnclosed && prevRightReach >= 0.58f) {
            return true
        }
        if (endsCont && prevRightReach >= 0.62f) {
            return true
        }
        return false
    }

    internal fun isListItemStart(text: String): Boolean {
        val t = text.trimStart()
        if (t.isEmpty()) return false
        return LIST_BULLET_REGEX.matches(t) ||
            LIST_NUMBERED_REGEX.matches(t) ||
            LIST_PAREN_REGEX.matches(t) ||
            LIST_CIRCLED_REGEX.matches(t) ||
            LIST_CJK_NUM_REGEX.matches(t) ||
            LIST_ALPHA_REGEX.matches(t)
    }

    private fun endsWithSentenceTerminal(text: String): Boolean {
        var idx = text.length - 1
        while (idx >= 0 && (text[idx].isWhitespace() || isCjkClosingDelimiter(text[idx]) || text[idx] == '"' || text[idx] == '\'' || text[idx] == ')' || text[idx] == ']')) {
            idx--
        }
        if (idx < 0) return false
        val ch = text[idx]
        if (ch in "。！？!?…") return true
        if (ch == '.' || ch == '．') {
            // Avoid treating abbreviation/decimal trailing dot after digit as sentence stop if no letters
            return idx == 0 || !text[idx - 1].isDigit()
        }
        return false
    }

    private fun endsWithContinuationPunct(text: String): Boolean {
        val t = text.trimEnd()
        if (t.isEmpty()) return false
        val last = t.last()
        if (last in "，、,；;：:—-“‘（(《【「") return true
        return false
    }

    private fun hasUnclosedPairedDelimiter(text: String): Boolean {
        var curlyDouble = 0
        var straightDouble = 0
        var parens = 0
        var guillemets = 0
        var brackets = 0
        var cornerQuotes = 0

        for (i in text.indices) {
            when (val ch = text[i]) {
                '“' -> curlyDouble++
                '”' -> if (curlyDouble > 0) curlyDouble-- else straightDouble++
                '"' -> {
                    val prev = if (i > 0) text[i - 1] else '\u0000'
                    if (!prev.isDigit() && prev != '=') straightDouble++
                }
                '（', '(' -> parens++
                '）', ')' -> if (parens > 0) parens--
                '《' -> guillemets++
                '》' -> if (guillemets > 0) guillemets--
                '【' -> brackets++
                '】' -> if (brackets > 0) brackets--
                '「' -> cornerQuotes++
                '」' -> if (cornerQuotes > 0) cornerQuotes--
            }
        }
        return curlyDouble > 0 || (straightDouble % 2 == 1) || parens > 0 || guillemets > 0 || brackets > 0 || cornerQuotes > 0
    }

    private fun appendSoftWrappedContinuation(buf: StringBuilder, nextLine: String) {
        val trimmedNext = nextLine.trimStart()
        if (trimmedNext.isEmpty()) return
        if (buf.isEmpty()) {
            buf.append(trimmedNext)
            return
        }

        // Handle English syllabic hyphenation across soft line break (e.g. "algo-\nrithm" -> "algorithm")
        if (
            buf.length >= 3 &&
            buf.last() == '-' &&
            buf[buf.length - 2] in 'a'..'z' &&
            trimmedNext.first() in 'a'..'z'
        ) {
            var wordStart = buf.length - 2
            while (wordStart > 0 && buf[wordStart - 1].isLetter()) {
                wordStart--
            }
            val prefix = buf.substring(wordStart, buf.length - 1).lowercase()
            if (prefix.length >= 2 && prefix !in COMPOUND_HYPHEN_PREFIXES) {
                buf.setLength(buf.length - 1)
                buf.append(trimmedNext)
                return
            } else {
                buf.append(trimmedNext)
                return
            }
        }

        val lastCh = buf.last()
        val firstCh = trimmedNext.first()
        val noSpace = OcrPreprocessEngine.isCjkOrFullwidth(lastCh) ||
            OcrPreprocessEngine.isCjkOrFullwidth(firstCh) ||
            isCjkPunct(lastCh) ||
            isCjkPunct(firstCh) ||
            lastCh in "([{/“‘" ||
            firstCh in ")]}.,:;?!”’"
        if (!noSpace && !lastCh.isWhitespace()) {
            buf.append(' ')
        }
        buf.append(trimmedNext)
    }

    private fun percentileSorted(sorted: List<Float>, q: Float): Float {
        if (sorted.isEmpty()) return 0f
        if (sorted.size == 1) return sorted[0]
        val pos = q.coerceIn(0f, 1f) * (sorted.size - 1).toFloat()
        val lo = floor(pos.toDouble()).toInt().coerceIn(0, sorted.lastIndex)
        val hi = ceil(pos.toDouble()).toInt().coerceIn(lo, sorted.lastIndex)
        val frac = pos - lo.toFloat()
        return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
    }

    // =========================================================================
    // 2. Context-Aware Punctuation Restoration & Lexical Proofreading
    // =========================================================================

    fun proofreadText(raw: String): String {
        if (raw.isEmpty()) return ""
        val normalizedNewlines = raw.replace("\r\n", "\n").replace('\r', '\n')
        val hasHiragana = normalizedNewlines.any { it.code in 0x3040..0x309F }

        val lines = normalizedNewlines.split('\n')
        val outLines = ArrayList<String>(lines.size)
        var inCodeFence = false
        val proseChunk = ArrayList<String>()

        fun flushProseChunk() {
            if (proseChunk.isEmpty()) return
            val joined = proseChunk.joinToString("\n")
            proseChunk.clear()
            outLines.add(proofreadNonFenceSection(joined, hasHiragana))
        }

        for (line in lines) {
            if (line.trimStart().startsWith("```")) {
                flushProseChunk()
                inCodeFence = !inCodeFence
                outLines.add(line)
            } else if (inCodeFence) {
                outLines.add(line)
            } else {
                proseChunk.add(line)
            }
        }
        flushProseChunk()
        return outLines.joinToString("\n")
    }

    /**
     * Lightweight single-box proofreading used on individual [OcrLineItem] boxes without flipping
     * cross-line opening/closing quote parity prematurely.
     */
    fun proofreadSingleLineBox(raw: String): String {
        if (raw.isBlank()) return raw.trim()
        val hasHiragana = raw.any { it.code in 0x3040..0x309F }
        return proofreadNonFenceSection(raw.trim(), hasHiragana, balanceQuotes = countQuoteCandidates(raw) >= 2)
    }

    private fun countQuoteCandidates(s: String): Int =
        s.count { it == '"' || it == '“' || it == '”' || it == '＂' || it == '″' }

    private fun proofreadNonFenceSection(
        section: String,
        hasHiragana: Boolean,
        balanceQuotes: Boolean = true,
    ): String {
        if (section.isEmpty()) return ""

        // 1. Stash inline code, LaTeX math, URLs, and Markdown links
        val stashes = ArrayList<String>()
        var working = section.replace("\u0000", "")
        working = PROTECTED_SPAN_REGEX.replace(working) { m ->
            val idx = stashes.size
            stashes.add(m.value)
            "\u0000RNP_${idx}\u0000"
        }

        // 2. Normalize fullwidth ASCII alphanumerics, halfwidth CJK punctuation, and Katakana lookalikes
        working = normalizeCharacterLookalikes(working, hasHiragana)

        // 3. Remove spurious single OCR spaces in CJK context (preserving "  " tabular spaces & Markdown prefixes)
        working = working.split('\n').joinToString("\n") { removeSpuriousCjkSpacesOnLine(it) }

        // 4. Normalize double-prime / double-apostrophe quote artifacts, ellipsis, and em-dashes
        working = normalizeMultiCharPunctuation(working)

        // 5. Stack-based paired CJK double quotes “...” & nested single quotes ‘...’
        if (balanceQuotes) {
            working = balancePairedQuotesAcrossSection(working)
        }

        // 6. Precision CJK sentence punctuation restoration (. -> 。, trailing o/O/0, , : ; ? ! ())
        working = working.split('\n').joinToString("\n") { restoreCjkPunctuationOnLine(it) }

        // 7. Contextual numeric & Chinese visual-confusion collocation disambiguation
        working = disambiguateNumericsAndCollocations(working)

        // 8. Final pass for any newly adjacent space before restored CJK punctuation
        working = working.split('\n').joinToString("\n") { removeSpuriousCjkSpacesOnLine(it) }

        // Restore protected spans
        for (idx in stashes.indices) {
            working = working.replace("\u0000RNP_${idx}\u0000", stashes[idx])
        }
        return working
    }

    private fun normalizeCharacterLookalikes(src: String, hasHiragana: Boolean): String {
        val chars = src.toCharArray()
        val n = chars.size
        // Pass 1: Fullwidth ASCII alphanumerics + halfwidth CJK punctuation
        for (i in 0 until n) {
            val ch = chars[i]
            val code = ch.code
            chars[i] = when {
                code in 0xFF10..0xFF19 -> ('0'.code + (code - 0xFF10)).toChar()
                code in 0xFF21..0xFF3A -> ('A'.code + (code - 0xFF21)).toChar()
                code in 0xFF41..0xFF5A -> ('a'.code + (code - 0xFF41)).toChar()
                ch == '｡' -> '。'
                ch == '､' -> '、'
                ch == '･' -> '·'
                ch == '｢' -> '「'
                ch == '｣' -> '」'
                ch == '＂' -> '"'
                ch == '＇' -> '\''
                ch == '\u3000' -> ' '
                else -> ch
            }
        }

        if (hasHiragana) return String(chars)

        // Pass 2: PP-OCRv6 multilingual Katakana lookalikes in Chinese context (no Hiragana present)
        val sb = StringBuilder(n)
        var i = 0
        while (i < n) {
            val ch = chars[i]
            val prev = prevNonSpaceChar(chars, i)
            val next = nextNonSpaceChar(chars, i)

            if (ch == 'ー') {
                if (i + 1 < n && chars[i + 1] == 'ー') {
                    sb.append("——")
                    i += 2
                    continue
                }
                val isYiContext = (prev != '\u0000' && KATAKANA_YI_PREFIXES.indexOf(prev) >= 0) ||
                    (next != '\u0000' && KATAKANA_YI_SUFFIXES.indexOf(next) >= 0) ||
                    (next == '、' && (prev == '\u0000' || prev == '\n' || prev == '（' || prev == '(')) ||
                    ((prev == '（' || prev == '(') && (next == '）' || next == ')')) ||
                    (isHanzi(prev) && isHanzi(next))
                when {
                    isYiContext -> sb.append('一')
                    prev.isDigit() && next.isDigit() -> sb.append('—')
                    isHanzi(prev) || isHanzi(next) -> sb.append('一')
                    else -> sb.append(ch)
                }
                i++
                continue
            }

            val prevIsKata = prev.code in 0x30A1..0x30FA
            val nextIsKata = next.code in 0x30A1..0x30FA
            val cjkNeighbor = isHanzi(prev) || isHanzi(next) ||
                (next == '、' && (prev == '\u0000' || prev == '\n')) ||
                ((prev == '（' || prev == '(') && (next == '）' || next == ')'))

            if (!prevIsKata && !nextIsKata && cjkNeighbor) {
                val mapped = when (ch) {
                    'ニ' -> '二'
                    'ロ' -> if (prev in "一二三四五六七八九〇零" || next in "一二三四五六七八九〇零") '〇' else '口'
                    'ハ' -> '八'
                    'カ' -> '力'
                    'エ' -> '工'
                    'タ' -> '夕'
                    'ト' -> '卜'
                    'チ' -> if (prev in "一二三四五六七八九几数上成百" || next in "万元米克瓦年人百") '千' else ch
                    else -> ch
                }
                sb.append(mapped)
            } else {
                sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    private fun prevNonSpaceChar(chars: CharArray, idx: Int): Char {
        var k = idx - 1
        while (k >= 0 && chars[k] == ' ') k--
        return if (k >= 0) chars[k] else '\u0000'
    }

    private fun nextNonSpaceChar(chars: CharArray, idx: Int): Char {
        var k = idx + 1
        while (k < chars.size && chars[k] == ' ') k++
        return if (k < chars.size) chars[k] else '\u0000'
    }

    private fun removeSpuriousCjkSpacesOnLine(line: String): String {
        if (' ' !in line) return line
        val trimmedStart = line.trimStart(' ')
        val leadSpaces = line.length - trimmedStart.length

        // Preserve Markdown block prefix space ("# ", "- ", "* ", "> ", "1. ", "- [ ] ", "第一章 ")
        var prefixLen = leadSpaces
        val prefixMatch = Regex(
            """^(?:#{1,6}\s+|[-*+>]\s+(?:\[[ xX]\]\s+)?|\d{1,3}\.\s+|第[一二三四五六七八九十百千零〇0-9]+[章节篇部分条卷回讲课]\s+)""",
        ).find(trimmedStart)
        if (prefixMatch != null) {
            prefixLen += prefixMatch.value.length
        }

        val sb = StringBuilder(line.length)
        if (prefixLen > 0) {
            sb.append(line, 0, min(prefixLen, line.length))
        }

        var i = min(prefixLen, line.length)
        while (i < line.length) {
            val ch = line[i]
            if (ch == ' ') {
                var spaceEnd = i + 1
                while (spaceEnd < line.length && line[spaceEnd] == ' ') spaceEnd++
                val spaceCount = spaceEnd - i
                if (spaceCount >= 2) {
                    // Preserve intentional multi-space column/key-value gap
                    sb.append(line, i, spaceEnd)
                    i = spaceEnd
                    continue
                }
                val prev = if (sb.isNotEmpty()) sb.last() else '\u0000'
                val next = if (spaceEnd < line.length) line[spaceEnd] else '\u0000'
                val dropSingleSpace = prev != '|' && next != '|' && (
                    (isHanzi(prev) && isHanzi(next)) ||
                        (isHanzi(prev) && isCjkPunct(next)) ||
                        (isCjkPunct(prev) && isHanzi(next)) ||
                        (isCjkPunct(prev) && isCjkPunct(next)) ||
                        (isCjkPunct(prev) && next != '\u0000' && next != '\u0000') ||
                        (prev != '\u0000' && isCjkPunct(next))
                    )
                if (!dropSingleSpace) {
                    sb.append(' ')
                }
                i = spaceEnd
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun normalizeMultiCharPunctuation(src: String): String {
        var out = src
        // Normalize repeated CJK periods / fullwidth dots to Chinese ellipsis ……
        out = out.replace(Regex("""[。．]{3,}"""), "……")
        // Normalize 3+ ASCII dots adjacent to Hanzi/CJK punctuation to ……
        out = Regex("""\.{3,}""").replace(out) { m ->
            val start = m.range.first
            val end = m.range.last + 1
            val prev = if (start > 0) out[start - 1] else '\u0000'
            val next = if (end < out.length) out[end] else '\u0000'
            if (isHanzi(prev) || isHanzi(next) || isCjkPunct(prev) || isCjkPunct(next)) "……" else m.value
        }
        // Normalize exactly two hyphens "--" (not "---" horizontal rule / GFM table separator) in CJK context to ——
        out = Regex("""(?<!-)--(?!-)""").replace(out) { m ->
            val start = m.range.first
            val end = m.range.last + 1
            val prev = if (start > 0) out[start - 1] else '\u0000'
            val next = if (end < out.length) out[end] else '\u0000'
            if (isHanzi(prev) || isHanzi(next) || isCjkPunct(prev) || isCjkPunct(next)) "——" else m.value
        }
        // Normalize double-apostrophe / prime quote OCR artifacts to double quotes
        out = out.replace("‘‘", "“").replace("’’", "”").replace("〝", "“").replace("〞", "”")
        out = Regex("""''|``""").replace(out) { m ->
            val start = m.range.first
            val end = m.range.last + 1
            val prev = if (start > 0) out[start - 1] else '\u0000'
            val next = if (end < out.length) out[end] else '\u0000'
            val prevBacktick = start > 0 && out[start - 1] == '`'
            val nextBacktick = end < out.length && out[end] == '`'
            if (!prevBacktick && !nextBacktick && (isHanzi(prev) || isHanzi(next) || isCjkPunct(prev) || isCjkPunct(next) || prev == '\u0000' || prev == '\n')) {
                "\""
            } else {
                m.value
            }
        }
        // Double prime ″ -> " unless preceded by arcminute ′ + digits
        out = Regex("""[″‶]""").replace(out) { m ->
            val start = m.range.first
            val before = out.substring(max(0, start - 6), start)
            if (before.contains('′')) m.value else "\""
        }
        return out
    }

    private fun balancePairedQuotesAcrossSection(src: String): String {
        // Split on blank lines (\n\n+) so quote state is scoped per paragraph while spanning soft single-\n breaks
        val paragraphs = ArrayList<String>()
        val seps = ArrayList<String>()
        val paraSplitRegex = Regex("""\n\s*\n+""")
        var lastEnd = 0
        for (m in paraSplitRegex.findAll(src)) {
            paragraphs.add(src.substring(lastEnd, m.range.first))
            seps.add(m.value)
            lastEnd = m.range.last + 1
        }
        paragraphs.add(src.substring(lastEnd))

        val sb = StringBuilder(src.length)
        for (pIdx in paragraphs.indices) {
            if (pIdx > 0) sb.append(seps[pIdx - 1])
            sb.append(balanceQuotesInParagraph(paragraphs[pIdx]))
        }
        return sb.toString()
    }

    private fun balanceQuotesInParagraph(para: String): String {
        if (para.isEmpty()) return para
        val hasCjkContext = para.any { isHanzi(it) || isCjkPunct(it) || it in "“”‘’" }
        if (!hasCjkContext) return para

        // Process table lines cell-by-cell so pipes reset quote pairing cleanly
        if ('|' in para && para.lineSequence().any { isGfmTableSeparator(it) || (it.trim().startsWith("|") && it.trim().endsWith("|")) }) {
            return para.split('\n').joinToString("\n") { line ->
                if (isGfmTableSeparator(line) || '|' !in line) {
                    balanceQuotesInSpan(line)
                } else {
                    line.split('|').joinToString("|") { cell -> balanceQuotesInSpan(cell) }
                }
            }
        }
        return balanceQuotesInSpan(para)
    }

    private fun balanceQuotesInSpan(span: String): String {
        if (span.none { it == '"' || it == '“' || it == '”' || it == '\'' || it == '‘' || it == '’' }) {
            return span
        }
        val hasSpanCjk = span.any { isHanzi(it) || isCjkPunct(it) || it in "“”‘’" }
        if (!hasSpanCjk) return span

        val n = span.length
        // Precompute which '"' belong to code-like attr="val" pairs so parity counting ignores them
        val isAttrQuote = BooleanArray(n)
        var scanIdx = 0
        while (scanIdx < n) {
            if (span[scanIdx] == '"' && scanIdx > 0 && span[scanIdx - 1] == '=') {
                val closeIdx = span.indexOf('"', scanIdx + 1)
                if (closeIdx > scanIdx && '\n' !in span.substring(scanIdx, closeIdx)) {
                    isAttrQuote[scanIdx] = true
                    isAttrQuote[closeIdx] = true
                    scanIdx = closeIdx + 1
                    continue
                }
            }
            scanIdx++
        }

        fun isDoubleQuoteCandidate(idx: Int): Boolean {
            if (isAttrQuote[idx]) return false
            val c = span[idx]
            return c == '"' || c == '“' || c == '”'
        }

        val doubleQuotePositions = ArrayList<Int>()
        for (k in 0 until n) {
            if (isDoubleQuoteCandidate(k)) {
                doubleQuotePositions.add(k)
            }
        }

        // Suffix count of double-quote candidates after index i
        val remDoubleAfter = IntArray(n)
        var runningRem = 0
        for (k in n - 1 downTo 0) {
            remDoubleAfter[k] = runningRem
            if (isDoubleQuoteCandidate(k)) runningRem++
        }

        // Precompute nested inner double-quote pairs (qInnerOpen -> qInnerClose) when an outer quote
        // (preceded by colon/speech verb or wrapping a full sentence ending with 。！？) contains a short
        // 1..16 char inner quoted phrase, while preserving enumeration lists like “第一点”、“第二点”与“第三点”。
        val nestedSingleRole = CharArray(n)
        var qPtr = 0
        while (qPtr + 3 < doubleQuotePositions.size) {
            val q0 = doubleQuotePositions[qPtr]
            val prevBeforeQ0 = run {
                var p = q0 - 1
                while (p >= 0 && span[p] == ' ') p--
                if (p >= 0) span[p] else '\u0000'
            }
            val outerHasColonOrVerb = prevBeforeQ0 == '：' ||
                prevBeforeQ0 == ':' ||
                prevBeforeQ0 in "说道问答写称云曰想喊叫"
            val outerAtLineStart = prevBeforeQ0 == '\u0000' || prevBeforeQ0 == '\n'

            if (!outerHasColonOrVerb && !outerAtLineStart) {
                qPtr++
                continue
            }

            // Scan candidate inner pairs (q_{qPtr+1}, q_{qPtr+2}), ... before a single closing qOuterClose
            var scanInner = qPtr + 1
            val candidatePairs = ArrayList<Pair<Int, Int>>(2)
            var prevAnchor = q0
            while (scanInner + 2 < doubleQuotePositions.size) {
                val qiOpen = doubleQuotePositions[scanInner]
                val qiClose = doubleQuotePositions[scanInner + 1]
                val beforeInner = span.substring(prevAnchor + 1, qiOpen)
                // If outer quote already ended a sentence right before qiOpen, qiOpen is closing q0
                val beforeTrim = beforeInner.trimEnd()
                if (
                    '\n' in beforeInner ||
                    (beforeTrim.isNotEmpty() && beforeTrim.last() in "。！？.!?…")
                ) {
                    break
                }
                val innerRaw = span.substring(qiOpen + 1, qiClose)
                val innerTrim = innerRaw.trim()
                val validInnerPhrase = innerTrim.length in 1..16 &&
                    '\n' !in innerRaw &&
                    innerRaw.none { it in "。！？!?；;：:" } &&
                    innerTrim.first() !in "、，,。！？.!?；;：:" &&
                    innerTrim.last() !in "、，,。！？.!?；;：:" &&
                    innerTrim !in PARALLEL_QUOTE_CONNECTORS
                if (!validInnerPhrase) {
                    break
                }
                candidatePairs.add(qiOpen to qiClose)
                prevAnchor = qiClose

                // Check if the very next double quote is the outer closer
                val qNextClose = doubleQuotePositions[scanInner + 2]
                val tailInside = span.substring(qiClose + 1, qNextClose)
                val tailTrim = tailInside.trimEnd()
                val afterOuterChar = run {
                    var p = qNextClose + 1
                    while (p < n && span[p] == ' ') p++
                    if (p < n) span[p] else '\u0000'
                }
                val tailHasSentenceEndInside = tailTrim.isNotEmpty() && (
                    tailTrim.last() in "。！？.!?…" ||
                        (tailTrim.length >= 2 && tailTrim.last() in "oO0·•" && isHanzi(tailTrim[tailTrim.length - 2]))
                    )
                val tailHasSentenceEndOutside = afterOuterChar in "。！？.!?…·•"
                val tailValid = '\n' !in tailInside &&
                    tailInside.none { it == '：' || it == ':' } &&
                    (if (outerHasColonOrVerb) {
                        tailHasSentenceEndInside || tailHasSentenceEndOutside
                    } else {
                        // Without leading colon/verb, require clear sentence-final punct inside outer quote
                        tailHasSentenceEndInside && tailTrim.firstOrNull() !in listOf('、', null)
                    })

                if (tailValid) {
                    for ((io, ic) in candidatePairs) {
                        nestedSingleRole[io] = '‘'
                        nestedSingleRole[ic] = '’'
                    }
                    qPtr = scanInner + 3
                    candidatePairs.clear()
                    prevAnchor = -1
                    break
                }
                scanInner += 2
            }
            if (prevAnchor != -1) {
                qPtr++
            }
        }

        val sb = StringBuilder(n)
        var doubleOpen = false
        var singleOpen = false

        for (i in 0 until n) {
            val ch = span[i]
            if (isAttrQuote[i]) {
                sb.append('"')
                continue
            }
            if (nestedSingleRole[i] != '\u0000') {
                sb.append(nestedSingleRole[i])
                continue
            }
            val prev = if (i > 0) span[i - 1] else '\u0000'
            val next = if (i + 1 < n) span[i + 1] else '\u0000'

            if (ch == '"' || ch == '“' || ch == '”') {
                // Preserve inch mark like 24" or 15.6" when unpaired (remaining double quotes after this '"' is even)
                if (!doubleOpen && ch == '"' && prev.isDigit() && (remDoubleAfter[i] % 2 == 0)) {
                    sb.append('"')
                    continue
                }
                if (!doubleOpen) {
                    sb.append('“')
                    doubleOpen = true
                } else {
                    if (singleOpen) {
                        // Close any unclosed nested single quote before closing double quote
                        singleOpen = false
                    }
                    sb.append('”')
                    doubleOpen = false
                }
                continue
            }

            if (ch == '\'' || ch == '‘' || ch == '’') {
                // Preserve English contractions & singular possessives: don't, user's, it's, I'm
                if (prev in 'A'..'Z' || prev in 'a'..'z') {
                    if (next in 'A'..'Z' || next in 'a'..'z') {
                        sb.append('\'')
                        continue
                    }
                    // Preserve English plural possessives: students' / users' when not closing an open CJK single quote
                    if (!singleOpen && (prev == 's' || prev == 'S') && (next == '\u0000' || next.isWhitespace() || isCjkPunct(next) || next in ",.;:?!)]}")) {
                        sb.append('\'')
                        continue
                    }
                }
                // Preserve feet/arcminute mark like 5'11" when followed by digits + '"'
                if (!singleOpen && ch == '\'' && prev.isDigit() && next.isDigit()) {
                    sb.append('\'')
                    continue
                }

                if (!singleOpen) {
                    sb.append('‘')
                    singleOpen = true
                } else {
                    sb.append('’')
                    singleOpen = false
                }
                continue
            }

            sb.append(ch)
        }
        return sb.toString()
    }

    private fun restoreCjkPunctuationOnLine(line: String): String {
        if (line.isEmpty()) return line
        // 1. Convert balanced ASCII parentheses (...) -> （...） around CJK first so trailing delimiters match （...）
        var working = convertCjkParentheses(line)

        // 2. Trailing o / O / 0 or sentence-final blurred middle-dot [·•] misread from 。 at CJK boundary
        working = TRAILING_QUOTE_O_INSIDE_REGEX.replace(working) { m -> "${m.groupValues[1]}。${m.groupValues[2]}" }
        working = TRAILING_DELIM_O_OUTSIDE_REGEX.replace(working) { m -> "${m.groupValues[1]}。" }
        working = TRAILING_CLAUSE_O_END_REGEX.replace(working) { m -> "${m.groupValues[1]}。" }
        working = TRAILING_MIDDLE_DOT_BEFORE_END_REGEX.replace(working, "。")
        working = TRAILING_MIDDLE_DOT_AFTER_CLOSER_REGEX.replace(working, "。")

        // 3. Contextual ASCII -> CJK punctuation character-by-character
        val sb = StringBuilder(working.length)
        val n = working.length
        var seenHanziInClause = false

        for (i in 0 until n) {
            val ch = working[i]
            if (isHanzi(ch)) {
                seenHanziInClause = true
                sb.append(ch)
                continue
            }
            val prev = if (sb.isNotEmpty()) sb.last() else '\u0000'
            val next = if (i + 1 < n) working[i + 1] else '\u0000'
            val nextNonSpace = run {
                var k = i + 1
                while (k < n && working[k] == ' ') k++
                if (k < n) working[k] else '\u0000'
            }
            val afterCjkOrCloser = isHanzi(prev) || (isCjkClosingDelimiter(prev) && seenHanziInClause)

            when (ch) {
                '.', '．' -> {
                    val prevDot = i > 0 && (working[i - 1] == '.' || working[i - 1] == '．')
                    val nextDot = next == '.' || next == '．'
                    val nextAsciiAlnum = next in '0'..'9' || next in 'A'..'Z' || next in 'a'..'z' || next == '_'
                    val afterPercentInCjk = prev in "%‰℃°" && seenHanziInClause
                    if (!prevDot && !nextDot && (afterCjkOrCloser || afterPercentInCjk) && !nextAsciiAlnum) {
                        sb.append('。')
                        seenHanziInClause = false
                    } else {
                        sb.append(ch)
                    }
                }
                ',' -> {
                    val cjkComma = afterCjkOrCloser ||
                        ((prev in '0'..'9' || prev in 'A'..'Z' || prev in 'a'..'z' || prev in "%‰℃°)") &&
                            (isHanzi(nextNonSpace) || (nextNonSpace == '\u0000' && seenHanziInClause))) ||
                        (prev in "%‰℃°" && nextNonSpace != '\u0000' && seenHanziInClause)
                    sb.append(if (cjkComma) '，' else ',')
                }
                ':' -> {
                    sb.append(if (afterCjkOrCloser) '：' else ':')
                }
                ';' -> {
                    val isHtmlEntity = prev in 'a'..'z' && sb.lastIndexOf('&').let { amp -> amp >= 0 && sb.length - amp <= 8 }
                    sb.append(if (!isHtmlEntity && (afterCjkOrCloser || isHanzi(next))) '；' else ';')
                }
                '?' -> {
                    sb.append(if (afterCjkOrCloser || isHanzi(next)) '？' else '?')
                }
                '!' -> {
                    val isMdImage = next == '['
                    sb.append(if (!isMdImage && (afterCjkOrCloser)) '！' else '!')
                }
                else -> sb.append(ch)
            }
        }

        return sb.toString()
    }

    private fun convertCjkParentheses(line: String): String {
        if ('(' !in line && ')' !in line) return line
        val chars = line.toCharArray()
        val stack = IntArray(chars.size)
        var top = 0
        for (i in chars.indices) {
            when (chars[i]) {
                '(' -> stack[top++] = i
                ')' -> if (top > 0) {
                    val openIdx = stack[--top]
                    val precededByBracket = openIdx > 0 && chars[openIdx - 1] == ']'
                    if (!precededByBracket) {
                        var innerHasHanzi = false
                        for (k in (openIdx + 1) until i) {
                            if (isHanzi(chars[k])) {
                                innerHasHanzi = true
                                break
                            }
                        }
                        if (innerHasHanzi) {
                            chars[openIdx] = '（'
                            chars[i] = '）'
                        }
                    }
                }
            }
        }
        return String(chars)
    }

    private fun disambiguateNumericsAndCollocations(src: String): String {
        var out = src

        // 1. Numeric / percentage / year / decimal O/l/I lookalikes (iterate to fixed point for e.g. "1OO%" -> "100%")
        out = LEADING_O_DECIMAL_REGEX.replace(out, "0")
        for (pass in 0 until 3) {
            val next = DIGIT_O_UNIT_REGEX.replace(
                DIGIT_O_DIGIT_REGEX.replace(out, "0"),
                "0",
            )
            if (next == out) break
            out = next
        }
        out = LETTER_L_PERCENT_REGEX.replace(out, "1")
        out = LETTER_L_ZERO_UNIT_REGEX.replace(out, "1")
        for (pass in 0 until 2) {
            val next = DIGIT_L_DIGIT_REGEX.replace(out, "1")
            if (next == out) break
            out = next
        }

        // Chinese year numeral zero lookalikes ("二口二六年" -> "二〇二六年")
        out = CJK_YEAR_ZERO_REGEX.replace(out) { m ->
            val v = m.value
            if ('口' in v || 'ロ' in v) {
                val isYear = v.endsWith('年') || v.length == 4
                if (isYear) v.replace('口', '〇').replace('ロ', '〇') else v
            } else {
                v
            }
        }

        // 2. High-certainty Chinese visual-confusion collocations
        for ((wrong, right) in COLLOCATION_FIXES) {
            if (out.contains(wrong)) {
                out = out.replace(wrong, right)
            }
        }
        return out
    }
}
