package com.yellowdking.runnote.core.todo

import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.data.Note
import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.escapeHtml
import com.yellowdking.runnote.data.htmlToMarkdown
import com.yellowdking.runnote.data.markdownToHtml
import com.yellowdking.runnote.data.stripHtml
import com.yellowdking.runnote.data.stripLegacyDiagramFooterMarkdown
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class TodoItemEntry(
    val id: String,
    val noteId: String,
    val noteTitle: String,
    val itemIndex: Int,
    val text: String,
    val checked: Boolean,
    val dueAtIso: String = "",
    val dueEpochMillis: Long? = null,
) {
    val dueDateKey: String
        get() = if (dueAtIso.length >= 10 && DATE_KEY_REGEX.matches(dueAtIso.substring(0, 10))) {
            dueAtIso.substring(0, 10)
        } else {
            ""
        }
}

private val DATE_KEY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")

object TodoAggregator {
    const val QUICK_TODO_NOTE_TITLE: String = "待办清单"

    const val FILTER_PENDING: String = "pending"
    const val FILTER_TODAY: String = "today"
    const val FILTER_OVERDUE: String = "overdue"
    const val FILTER_DONE: String = "done"
    const val FILTER_CALENDAR: String = "calendar"

    private val MD_TASK_LINE_REGEX = Regex("""^(\s*[-*+]\s+\[)([ xX])(\]\s*)(.*)$""")
    private val LEADING_MD_TASK_PREFIX_REGEX = Regex("""^\s*[-*+]\s+\[[ xX]\]\s*""")
    private val INLINE_DUE_TOKEN_REGEX = Regex(
        """(?<![A-Za-z0-9._%+-])@(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2})(?::\d{2})?)?(?![0-9])"""
    )
    private val STANDALONE_DUE_REGEX = Regex(
        """^@?(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2})(?::\d{2})?)?$"""
    )

    private val HTML_LI_REGEX = Regex(
        """<li\b([^>]*)>(.*?)</li>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val HTML_DATA_CHECKED_REGEX = Regex(
        """\bdata-checked\s*=\s*["']?(true|false)["']?""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_DATA_DUE_REGEX = Regex(
        """\bdata-due\s*=\s*["']([^"']*)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_INPUT_CHECKBOX_REGEX = Regex(
        """<input\b([^>]*\btype\s*=\s*["']?checkbox["']?[^>]*)>""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_INPUT_CHECKED_ATTR_REGEX = Regex(
        """\bchecked(?:\s*=\s*["']?(true|checked|false|)["']?)?(?=\s|/|>|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")
    private val MD_BOLD_REGEX = Regex("""\*\*([^*]+)\*\*""")
    private val MD_HIGHLIGHT_REGEX = Regex("""==([^=]+)==""")
    private val MD_CODE_REGEX = Regex("""`([^`]+)`""")

    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    private data class ParsedDueInfo(
        val normalizedIso: String,
        val epochMillis: Long,
        val date: LocalDate,
        val time: LocalTime?,
    )

    private data class RawHtmlTaskItem(
        val fullRange: IntRange,
        val openAttrs: String,
        val innerHtml: String,
        val checked: Boolean,
        val dataDue: String,
    )

    fun parseDueComponents(raw: String): Pair<LocalDate, LocalTime?>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val match = STANDALONE_DUE_REGEX.matchEntire(trimmed) ?: return null
        val date = runCatching { LocalDate.parse(match.groupValues[1], DATE_FMT) }.getOrNull() ?: return null
        val timeRaw = match.groupValues[2]
        val time = if (timeRaw.isNotEmpty()) {
            runCatching { LocalTime.parse(timeRaw, TIME_FMT) }.getOrNull() ?: return null
        } else {
            null
        }
        return date to time
    }

    fun normalizeDueAt(
        raw: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Pair<String, Long?>? {
        val parsed = parseDueInfo(raw, zoneId) ?: return null
        return parsed.normalizedIso to parsed.epochMillis
    }

    private fun parseDueInfo(
        raw: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): ParsedDueInfo? {
        val (date, time) = parseDueComponents(raw) ?: return null
        val normalizedIso = if (time != null) {
            "${date.format(DATE_FMT)} ${time.format(TIME_FMT)}"
        } else {
            date.format(DATE_FMT)
        }
        val effectiveDateTime = if (time != null) {
            LocalDateTime.of(date, time)
        } else {
            date.atTime(9, 0)
        }
        val millis = effectiveDateTime.atZone(zoneId).toInstant().toEpochMilli()
        return ParsedDueInfo(
            normalizedIso = normalizedIso,
            epochMillis = millis,
            date = date,
            time = time,
        )
    }

    private fun extractCleanTextAndDue(
        rawTaskText: String,
        fallbackDueRaw: String = "",
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Triple<String, String, Long?> {
        var matchedDue: ParsedDueInfo? = null
        var matchedRange: IntRange? = null
        for (m in INLINE_DUE_TOKEN_REGEX.findAll(rawTaskText)) {
            val candidate = if (m.groupValues[2].isNotEmpty()) {
                "${m.groupValues[1]} ${m.groupValues[2]}"
            } else {
                m.groupValues[1]
            }
            val info = parseDueInfo(candidate, zoneId)
            if (info != null) {
                matchedDue = info
                matchedRange = m.range
            }
        }

        val rawCleaned = if (matchedRange != null) {
            val withoutToken = rawTaskText.removeRange(matchedRange)
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            withoutToken.ifEmpty { rawTaskText.trim() }
        } else {
            rawTaskText.trim()
        }
        val cleanedText = rawCleaned
            .let { MD_BOLD_REGEX.replace(it, "$1") }
            .let { MD_HIGHLIGHT_REGEX.replace(it, "$1") }
            .let { MD_CODE_REGEX.replace(it, "$1") }
            .trim()
            .ifEmpty { rawCleaned }

        val finalDue = matchedDue ?: parseDueInfo(fallbackDueRaw, zoneId)
        return Triple(
            cleanedText,
            finalDue?.normalizedIso.orEmpty(),
            finalDue?.epochMillis,
        )
    }

    private fun findHtmlChecklistItems(html: String): List<RawHtmlTaskItem> {
        if (html.isBlank()) return emptyList()
        val out = ArrayList<RawHtmlTaskItem>()
        for (m in HTML_LI_REGEX.findAll(html)) {
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val dataCheckedMatch = HTML_DATA_CHECKED_REGEX.find(attrs)
            val checkboxMatch = HTML_INPUT_CHECKBOX_REGEX.find(inner)
            if (dataCheckedMatch == null && checkboxMatch == null) continue

            val isChecked = if (dataCheckedMatch != null) {
                dataCheckedMatch.groupValues[1].equals("true", ignoreCase = true)
            } else {
                val inputAttrs = checkboxMatch?.groupValues?.get(1).orEmpty()
                val checkedAttr = HTML_INPUT_CHECKED_ATTR_REGEX.find(inputAttrs)
                checkedAttr != null && !checkedAttr.groupValues[1].equals("false", ignoreCase = true)
            }

            val dueFromLi = HTML_DATA_DUE_REGEX.find(attrs)?.groupValues?.get(1)?.trim().orEmpty()
            val dueFromInput = if (dueFromLi.isEmpty() && checkboxMatch != null) {
                HTML_DATA_DUE_REGEX.find(checkboxMatch.groupValues[1])?.groupValues?.get(1)?.trim().orEmpty()
            } else {
                ""
            }
            out.add(
                RawHtmlTaskItem(
                    fullRange = m.range,
                    openAttrs = attrs,
                    innerHtml = inner,
                    checked = isChecked,
                    dataDue = dueFromLi.ifEmpty { dueFromInput },
                )
            )
        }
        return out
    }

    fun extractTodosFromNote(
        note: Note,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<TodoItemEntry> {
        if (note.trashed) return emptyList()
        val rawMd = stripLegacyDiagramFooterMarkdown(
            note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )
        val rawHtml = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (rawMd.isBlank() && rawHtml.isBlank()) return emptyList()

        val noteTitle = note.title.trim().ifEmpty { "未命名笔记" }
        val htmlTasks = findHtmlChecklistItems(rawHtml)

        if (rawMd.isNotBlank()) {
            val mdEntries = ArrayList<TodoItemEntry>()
            val lines = rawMd.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            var inCodeFence = false
            var itemIdx = 0
            for (line in lines) {
                val stripped = line.trim()
                if (stripped.startsWith("```")) {
                    inCodeFence = !inCodeFence
                    continue
                }
                if (inCodeFence) continue
                val m = MD_TASK_LINE_REGEX.matchEntire(line) ?: continue
                val isChecked = m.groupValues[2].equals("x", ignoreCase = true)
                val rawBody = m.groupValues[4].trim()
                val fallbackHtmlDue = htmlTasks.getOrNull(itemIdx)?.dataDue.orEmpty()
                val (cleanText, dueIso, dueMillis) = extractCleanTextAndDue(rawBody, fallbackHtmlDue, zoneId)
                mdEntries.add(
                    TodoItemEntry(
                        id = "${note.id}:$itemIdx",
                        noteId = note.id,
                        noteTitle = noteTitle,
                        itemIndex = itemIdx,
                        text = cleanText,
                        checked = isChecked,
                        dueAtIso = dueIso,
                        dueEpochMillis = dueMillis,
                    )
                )
                itemIdx++
            }
            if (mdEntries.isNotEmpty()) {
                return mdEntries
            }
        }

        if (htmlTasks.isEmpty()) return emptyList()
        return htmlTasks.mapIndexed { itemIdx, hItem ->
            val withoutCheckbox = HTML_INPUT_CHECKBOX_REGEX.replace(hItem.innerHtml, " ")
            val plainText = stripHtml(withoutCheckbox)
            val (cleanText, dueIso, dueMillis) = extractCleanTextAndDue(plainText, hItem.dataDue, zoneId)
            TodoItemEntry(
                id = "${note.id}:$itemIdx",
                noteId = note.id,
                noteTitle = noteTitle,
                itemIndex = itemIdx,
                text = cleanText,
                checked = hItem.checked,
                dueAtIso = dueIso,
                dueEpochMillis = dueMillis,
            )
        }
    }

    @JvmOverloads
    fun extractAllTodos(
        notes: List<Note>,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        unlockedNoteIds: Set<String> = emptySet(),
    ): List<TodoItemEntry> {
        val extracted = ArrayList<TodoItemEntry>()
        for (note in notes) {
            if (note.trashed) continue
            if (NotePrivacyLockEngine.normalizeNoteLock(note.noteLock) != null && note.id !in unlockedNoteIds) {
                continue
            }
            extracted.addAll(extractTodosFromNote(note, zoneId))
        }
        return extracted.sortedWith(
            compareBy<TodoItemEntry> { if (it.checked) 1 else 0 }
                .thenBy { item ->
                    when {
                        item.checked -> 2
                        isOverdue(item, nowMillis, zoneId) -> 0
                        item.dueEpochMillis != null -> 1
                        else -> 2
                    }
                }
                .thenBy { it.dueEpochMillis ?: Long.MAX_VALUE }
        )
    }

    fun extractAllTodosFromVault(
        vault: VaultManager,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<TodoItemEntry> {
        if (!vault.isUnlocked) return emptyList()
        val summaries = vault.listNotes(trashed = false)
        val notes = ArrayList<Note>(summaries.size)
        val unlockedIds = HashSet<String>()
        for (summary in summaries) {
            if (vault.isNoteLockedEffective(summary.id)) continue
            val loaded = runCatching { vault.getNote(summary.id) }.getOrNull() ?: continue
            if (!loaded.trashed) {
                notes.add(loaded)
                unlockedIds.add(loaded.id)
            }
        }
        return extractAllTodos(notes, nowMillis, zoneId, unlockedIds)
    }

    fun isOverdue(
        item: TodoItemEntry,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (item.checked || item.dueAtIso.isBlank()) return false
        if (item.dueAtIso.length == 10 && DATE_KEY_REGEX.matches(item.dueAtIso)) {
            val dueDate = runCatching { LocalDate.parse(item.dueAtIso, DATE_FMT) }.getOrNull() ?: return false
            val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
            return dueDate.isBefore(today)
        }
        val millis = item.dueEpochMillis ?: return false
        return millis < nowMillis
    }

    fun isDueToday(
        item: TodoItemEntry,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        val dateKey = item.dueDateKey
        if (dateKey.isEmpty()) return false
        val todayKey = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate().format(DATE_FMT)
        return dateKey == todayKey
    }

    fun filterTodos(
        items: List<TodoItemEntry>,
        filter: String,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<TodoItemEntry> = when (filter) {
        FILTER_PENDING -> items.filter { !it.checked }
        FILTER_TODAY -> items.filter { !it.checked && isDueToday(it, nowMillis, zoneId) }
        FILTER_OVERDUE -> items.filter { isOverdue(it, nowMillis, zoneId) }
        FILTER_DONE -> items.filter { it.checked }
        else -> items
    }

    fun groupTodosByDate(items: List<TodoItemEntry>): Map<String, List<TodoItemEntry>> {
        val grouped = LinkedHashMap<String, MutableList<TodoItemEntry>>()
        for (item in items) {
            val key = item.dueDateKey
            if (key.isNotEmpty()) {
                grouped.getOrPut(key) { ArrayList() }.add(item)
            }
        }
        return grouped
    }

    internal fun renderMarkdownWithChecklistDue(
        markdown: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val baseHtml = markdownToHtml(markdown)
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val dueByTaskIdx = HashMap<Int, String>()
        var inCodeFence = false
        var taskIdx = 0
        for (line in lines) {
            val stripped = line.trim()
            if (stripped.startsWith("```")) {
                inCodeFence = !inCodeFence
                continue
            }
            if (inCodeFence) continue
            val m = MD_TASK_LINE_REGEX.matchEntire(line) ?: continue
            val (_, dueIso, _) = extractCleanTextAndDue(m.groupValues[4].trim(), "", zoneId)
            if (dueIso.isNotEmpty()) {
                dueByTaskIdx[taskIdx] = dueIso
            }
            taskIdx++
        }
        if (dueByTaskIdx.isEmpty()) return baseHtml

        val htmlTasks = findHtmlChecklistItems(baseHtml)
        if (htmlTasks.isEmpty()) return baseHtml
        val sb = StringBuilder(baseHtml.length + dueByTaskIdx.size * 28)
        var cursor = 0
        htmlTasks.forEachIndexed { idx, hTask ->
            sb.append(baseHtml, cursor, hTask.fullRange.first)
            val due = dueByTaskIdx[idx]
            if (due != null) {
                val cleanedAttrs = HTML_DATA_DUE_REGEX.replace(hTask.openAttrs, "").trimEnd()
                sb.append("<li")
                if (cleanedAttrs.isNotEmpty()) {
                    if (!cleanedAttrs.startsWith(" ")) sb.append(' ')
                    sb.append(cleanedAttrs)
                }
                sb.append(""" data-due="${escapeHtml(due)}">""")
                sb.append(hTask.innerHtml)
                sb.append("</li>")
            } else {
                sb.append(baseHtml, hTask.fullRange.first, hTask.fullRange.last + 1)
            }
            cursor = hTask.fullRange.last + 1
        }
        sb.append(baseHtml, cursor, baseHtml.length)
        return sb.toString()
    }

    private fun replaceInlineDueOnTaskBody(rawBody: String, normalizedDue: String): String {
        val stripped = INLINE_DUE_TOKEN_REGEX.replace(rawBody, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return when {
            normalizedDue.isEmpty() -> stripped
            stripped.isEmpty() -> "@$normalizedDue"
            else -> "$stripped @$normalizedDue"
        }
    }

    private fun mutateHtmlChecklistItem(
        html: String,
        itemIndex: Int,
        newChecked: Boolean?,
        newNormalizedDue: String?,
    ): String? {
        val tasks = findHtmlChecklistItems(html)
        val target = tasks.getOrNull(itemIndex) ?: return null
        val effectiveChecked = newChecked ?: target.checked

        var updatedAttrs = HTML_DATA_CHECKED_REGEX.replace(target.openAttrs, "")
        if (newNormalizedDue != null) {
            updatedAttrs = HTML_DATA_DUE_REGEX.replace(updatedAttrs, "")
        }
        updatedAttrs = updatedAttrs.trim()

        val attrBuilder = StringBuilder()
        attrBuilder.append(""" data-checked="${if (effectiveChecked) "true" else "false"}"""")
        val effectiveDue = newNormalizedDue ?: target.dataDue
        if (effectiveDue.isNotEmpty()) {
            attrBuilder.append(""" data-due="${escapeHtml(effectiveDue)}"""")
        }
        if (updatedAttrs.isNotEmpty()) {
            attrBuilder.append(' ').append(updatedAttrs)
        }

        var updatedInner = HTML_INPUT_CHECKBOX_REGEX.replace(target.innerHtml) { match ->
            val rawInputAttrs = HTML_INPUT_CHECKED_ATTR_REGEX.replace(match.groupValues[1], "").trim()
            val selfClose = rawInputAttrs.endsWith("/")
            val coreAttrs = if (selfClose) rawInputAttrs.dropLast(1).trim() else rawInputAttrs
            val checkedFragment = if (effectiveChecked) " checked" else ""
            if (selfClose) "<input $coreAttrs$checkedFragment />" else "<input $coreAttrs$checkedFragment>"
        }

        if (newNormalizedDue != null) {
            updatedInner = INLINE_DUE_TOKEN_REGEX.replace(updatedInner, "").trim()
            if (newNormalizedDue.isNotEmpty()) {
                updatedInner = if (updatedInner.isEmpty()) {
                    "@${escapeHtml(newNormalizedDue)}"
                } else {
                    "$updatedInner @${escapeHtml(newNormalizedDue)}"
                }
            }
        }

        val replacement = "<li$attrBuilder>$updatedInner</li>"
        return buildString(html.length + 32) {
            append(html, 0, target.fullRange.first)
            append(replacement)
            append(html, target.fullRange.last + 1, html.length)
        }
    }

    private fun htmlWithCheckboxesToMarkdown(html: String): String {
        val tasks = findHtmlChecklistItems(html)
        if (tasks.isEmpty()) return htmlToMarkdown(html)
        val sb = StringBuilder(html.length + tasks.size * 24)
        var cursor = 0
        for (t in tasks) {
            sb.append(html, cursor, t.fullRange.first)
            val innerNoInput = HTML_INPUT_CHECKBOX_REGEX.replace(t.innerHtml, " ").trim()
            val hasInlineDue = INLINE_DUE_TOKEN_REGEX.containsMatchIn(stripHtml(innerNoInput))
            val innerWithDue = if (!hasInlineDue && t.dataDue.isNotBlank()) {
                if (innerNoInput.isEmpty()) "@${escapeHtml(t.dataDue)}" else "$innerNoInput @${escapeHtml(t.dataDue)}"
            } else {
                innerNoInput
            }
            sb.append("""<li data-checked="${if (t.checked) "true" else "false"}">$innerWithDue</li>""")
            cursor = t.fullRange.last + 1
        }
        sb.append(html, cursor, html.length)
        return htmlToMarkdown(sb.toString())
    }

    fun toggleTodoInVault(
        vault: VaultManager,
        noteId: String,
        itemIndex: Int,
        checked: Boolean,
    ): Boolean {
        if (itemIndex < 0 || !vault.isUnlocked || vault.isNoteLockedEffective(noteId)) return false
        val note = runCatching { vault.getNote(noteId) }.getOrNull() ?: return false
        if (note.trashed) return false

        val rawMd = stripLegacyDiagramFooterMarkdown(
            note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )
        val rawHtml = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val htmlTasks = findHtmlChecklistItems(rawHtml)

        if (rawMd.isNotBlank()) {
            val lines = rawMd.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
            var inCodeFence = false
            var curIdx = 0
            var mutatedMd = false
            for (i in lines.indices) {
                val stripped = lines[i].trim()
                if (stripped.startsWith("```")) {
                    inCodeFence = !inCodeFence
                    continue
                }
                if (inCodeFence) continue
                val m = MD_TASK_LINE_REGEX.matchEntire(lines[i]) ?: continue
                if (curIdx == itemIndex) {
                    val mark = if (checked) "x" else " "
                    var body = m.groupValues[4]
                    val fallbackDue = htmlTasks.getOrNull(curIdx)?.dataDue.orEmpty()
                    if (fallbackDue.isNotBlank() && !INLINE_DUE_TOKEN_REGEX.containsMatchIn(body)) {
                        val normDue = normalizeDueAt(fallbackDue)?.first.orEmpty()
                        if (normDue.isNotEmpty()) {
                            body = replaceInlineDueOnTaskBody(body, normDue)
                        }
                    }
                    lines[i] = "${m.groupValues[1]}$mark${m.groupValues[3]}$body"
                    mutatedMd = true
                    break
                }
                curIdx++
            }
            if (mutatedMd) {
                val nextMd = lines.joinToString("\n")
                val nextHtml = renderMarkdownWithChecklistDue(nextMd)
                val nextContent = buildJsonObject {
                    for ((k, v) in note.content) put(k, v)
                    put("markdown", nextMd)
                    put("html", nextHtml)
                }
                return runCatching {
                    vault.saveNote(note.copy(content = nextContent))
                    true
                }.getOrDefault(false)
            }
        }

        val nextHtml = mutateHtmlChecklistItem(
            html = rawHtml,
            itemIndex = itemIndex,
            newChecked = checked,
            newNormalizedDue = null,
        ) ?: return false
        val syncedMd = htmlWithCheckboxesToMarkdown(nextHtml)
        val nextContent = buildJsonObject {
            for ((k, v) in note.content) put(k, v)
            put("html", nextHtml)
            put("markdown", syncedMd)
        }
        return runCatching {
            vault.saveNote(note.copy(content = nextContent))
            true
        }.getOrDefault(false)
    }

    fun updateTodoDueInVault(
        vault: VaultManager,
        noteId: String,
        itemIndex: Int,
        dueAt: String,
    ): Boolean {
        if (itemIndex < 0 || !vault.isUnlocked || vault.isNoteLockedEffective(noteId)) return false
        val normalizedDue = if (dueAt.isBlank()) {
            ""
        } else {
            normalizeDueAt(dueAt)?.first ?: return false
        }

        val note = runCatching { vault.getNote(noteId) }.getOrNull() ?: return false
        if (note.trashed) return false

        val rawMd = stripLegacyDiagramFooterMarkdown(
            note.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )
        val rawHtml = note.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()

        if (rawMd.isNotBlank()) {
            val lines = rawMd.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
            var inCodeFence = false
            var curIdx = 0
            var mutatedMd = false
            for (i in lines.indices) {
                val stripped = lines[i].trim()
                if (stripped.startsWith("```")) {
                    inCodeFence = !inCodeFence
                    continue
                }
                if (inCodeFence) continue
                val m = MD_TASK_LINE_REGEX.matchEntire(lines[i]) ?: continue
                if (curIdx == itemIndex) {
                    val updatedBody = replaceInlineDueOnTaskBody(m.groupValues[4], normalizedDue)
                    lines[i] = "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}$updatedBody"
                    mutatedMd = true
                    break
                }
                curIdx++
            }
            if (mutatedMd) {
                val nextMd = lines.joinToString("\n")
                val nextHtml = renderMarkdownWithChecklistDue(nextMd)
                val nextContent = buildJsonObject {
                    for ((k, v) in note.content) put(k, v)
                    put("markdown", nextMd)
                    put("html", nextHtml)
                }
                return runCatching {
                    vault.saveNote(note.copy(content = nextContent))
                    true
                }.getOrDefault(false)
            }
        }

        val nextHtml = mutateHtmlChecklistItem(
            html = rawHtml,
            itemIndex = itemIndex,
            newChecked = null,
            newNormalizedDue = normalizedDue,
        ) ?: return false
        val syncedMd = htmlWithCheckboxesToMarkdown(nextHtml)
        val nextContent = buildJsonObject {
            for ((k, v) in note.content) put(k, v)
            put("html", nextHtml)
            put("markdown", syncedMd)
        }
        return runCatching {
            vault.saveNote(note.copy(content = nextContent))
            true
        }.getOrDefault(false)
    }

    fun quickAddTodo(
        vault: VaultManager,
        text: String,
        dueAt: String = "",
    ): Note {
        val singleLine = text.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
            .let { LEADING_MD_TASK_PREFIX_REGEX.replace(it, "") }
            .trim()
        require(singleLine.isNotEmpty()) { "待办内容不能为空" }

        val explicitDue = if (dueAt.isNotBlank()) {
            normalizeDueAt(dueAt)?.first ?: throw IllegalArgumentException("无效的提醒时间")
        } else {
            ""
        }

        val formattedBody = if (explicitDue.isNotEmpty()) {
            replaceInlineDueOnTaskBody(singleLine, explicitDue)
        } else {
            val (cleanText, inlineDue, _) = extractCleanTextAndDue(singleLine)
            if (inlineDue.isNotEmpty()) replaceInlineDueOnTaskBody(cleanText, inlineDue) else singleLine
        }
        val todoLine = "- [ ] $formattedBody"

        val cfg = vault.getConfig()
        val targetNotebookId = cfg.notebooks.firstOrNull { it.id == "nb-inbox" }?.id
            ?: cfg.notebooks.firstOrNull { it.name == "随手记" }?.id
            ?: cfg.notebooks.firstOrNull()?.id

        val existingSummary = vault.listNotes(trashed = false, type = "text")
            .firstOrNull { it.title.trim() == QUICK_TODO_NOTE_TITLE && !it.noteLocked }

        if (existingSummary == null) {
            return vault.createNote(
                type = "text",
                title = QUICK_TODO_NOTE_TITLE,
                notebookId = targetNotebookId,
                content = buildJsonObject {
                    put("markdown", todoLine)
                    put("html", renderMarkdownWithChecklistDue(todoLine))
                    put("embeds", buildJsonArray {})
                },
            )
        }

        val existingNote = vault.getNote(existingSummary.id)
        val rawMd = stripLegacyDiagramFooterMarkdown(
            existingNote.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )
        val baseMd = if (rawMd.isNotBlank()) {
            rawMd.trimEnd()
        } else {
            htmlWithCheckboxesToMarkdown(
                existingNote.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
            ).trimEnd()
        }
        val nextMd = if (baseMd.isEmpty()) todoLine else "$baseMd\n$todoLine"
        val nextContent = buildJsonObject {
            for ((k, v) in existingNote.content) put(k, v)
            put("markdown", nextMd)
            put("html", renderMarkdownWithChecklistDue(nextMd))
            if ("embeds" !in existingNote.content) {
                put("embeds", buildJsonArray {})
            }
        }
        vault.saveNote(existingNote.copy(content = nextContent))
        return vault.getNote(existingNote.id)
    }
}
