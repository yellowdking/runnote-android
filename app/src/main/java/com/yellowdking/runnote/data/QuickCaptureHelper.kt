package com.yellowdking.runnote.data

import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ParsedQuickInput(
    val body: String,
    val tags: List<String>,
    val suggestedTitle: String,
)

data class WidgetPreviewState(
    val isPasswordProtected: Boolean,
    val titles: List<String>,
    val statusText: String = "",
)

object QuickCaptureHelper {
    const val DAILY_TITLE_PREFIX: String = "速记 · "

    private val INLINE_TAG_REGEX = Regex(
        """(?:^|(?<=[\s,，;；]))#([\p{L}\p{N}_\-]{1,24})(?=$|[\s,，。！？、；：.!?;:()（）\[\]【】])"""
    )
    private val MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("""[ \t]+([,，。！？、；：.!?;:])""")
    private val MULTI_BLANK_LINES_REGEX = Regex("""\n{3,}""")
    private val TITLE_STRIP_PREFIX_REGEX = Regex("""^(?:[-*+]\s+\[[ xX]\]\s*|#{1,6}\s+|[-*+>]\s+|\d+\.\s+)""")

    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val TIME_HM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun todayDateString(zoneId: ZoneId = ZoneId.systemDefault()): String =
        LocalDate.now(zoneId).format(DATE_FMT)

    fun nowTimeHmString(zoneId: ZoneId = ZoneId.systemDefault()): String =
        LocalTime.now(zoneId).format(TIME_HM_FMT)

    fun dailySummaryTitle(dateStr: String = todayDateString()): String =
        "$DAILY_TITLE_PREFIX${dateStr.trim()}"

    fun parseQuickInput(raw: String): ParsedQuickInput {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.isBlank()) {
            return ParsedQuickInput(
                body = "",
                tags = emptyList(),
                suggestedTitle = "随手记",
            )
        }

        val extractedTags = LinkedHashSet<String>()
        val cleanedLines = ArrayList<String>()

        for (line in normalized.split('\n')) {
            val trimmedStart = line.trimStart()
            val leadingIndent = line.substring(0, line.length - trimmedStart.length)
            val startedWithTag = trimmedStart.startsWith("#") && !trimmedStart.startsWith("# ") && !trimmedStart.startsWith("##")

            var sawMatch = false
            val withoutTags = INLINE_TAG_REGEX.replace(trimmedStart) { match ->
                val tag = match.groupValues[1].trim()
                if (tag.isNotEmpty()) {
                    extractedTags.add(tag)
                    sawMatch = true
                }
                ""
            }

            if (!sawMatch) {
                cleanedLines.add(line.trimEnd())
            } else {
                val collapsed = SPACE_BEFORE_PUNCT_REGEX
                    .replace(MULTI_SPACE_REGEX.replace(withoutTags, " "), "$1")
                    .trimEnd()
                val finalContent = if (startedWithTag) collapsed.trimStart() else collapsed
                if (finalContent.isNotBlank()) {
                    cleanedLines.add(leadingIndent + finalContent.trimStart())
                } else {
                    cleanedLines.add("")
                }
            }
        }

        val cleanBody = MULTI_BLANK_LINES_REGEX
            .replace(cleanedLines.joinToString("\n"), "\n\n")
            .trim('\n', ' ', '\t')

        val tagList = extractedTags.toList()
        val firstMeaningfulLine = cleanBody
            .lineSequence()
            .map { TITLE_STRIP_PREFIX_REGEX.replace(it.trim(), "").trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

        val suggestedTitle = when {
            firstMeaningfulLine.isNotEmpty() -> firstMeaningfulLine.take(36)
            tagList.isNotEmpty() -> "速记 · ${tagList.first()}".take(36)
            else -> "随手记"
        }

        return ParsedQuickInput(
            body = cleanBody,
            tags = tagList,
            suggestedTitle = suggestedTitle,
        )
    }

    fun buildWidgetPreview(vault: VaultManager, maxItems: Int = 3): WidgetPreviewState {
        val status = runCatching { vault.status() }.getOrNull()
            ?: return WidgetPreviewState(
                isPasswordProtected = true,
                titles = emptyList(),
                statusText = "已加密保护",
            )

        if (status.corrupt || (status.exists && status.authMode != "local")) {
            return WidgetPreviewState(
                isPasswordProtected = true,
                titles = emptyList(),
                statusText = "已加密保护",
            )
        }

        if (!status.exists) {
            return WidgetPreviewState(
                isPasswordProtected = false,
                titles = emptyList(),
                statusText = "暂无笔记",
            )
        }

        if (!vault.isUnlocked) {
            val unlocked = runCatching { vault.unlock("") }.getOrNull()
            if (unlocked == null || !unlocked.unlocked) {
                return WidgetPreviewState(
                    isPasswordProtected = true,
                    titles = emptyList(),
                    statusText = "已加密保护",
                )
            }
        }

        val titles = runCatching {
            vault.listNotes(trashed = false)
                .sortedWith(
                    compareByDescending<NoteSummary> { it.updatedAt }
                        .thenBy { if (it.id.startsWith("seed-")) 1 else 0 }
                        .thenBy { it.sortOrder }
                )
                .take(maxItems.coerceAtLeast(1))
                .map { formatWidgetSummaryLabel(it) }
        }.getOrDefault(emptyList())

        return WidgetPreviewState(
            isPasswordProtected = false,
            titles = titles,
            statusText = if (titles.isEmpty()) "暂无笔记" else "",
        )
    }

    fun formatWidgetSummaryLabel(summary: NoteSummary): String =
        if (summary.noteLocked) {
            "已加锁"
        } else {
            summary.title.trim().ifEmpty { defaultTitleForType(summary.type) }
        }

    fun loadWidgetPreviewFromDisk(dataDir: File, maxItems: Int = 3): WidgetPreviewState {
        val tempVault = VaultManager(dataDir = dataDir)
        return try {
            buildWidgetPreview(tempVault, maxItems = maxItems)
        } finally {
            runCatching { tempVault.forceClearMemory() }
        }
    }
}
