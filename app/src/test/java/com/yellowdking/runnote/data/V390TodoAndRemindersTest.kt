package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.todo.TodoAggregator
import com.yellowdking.runnote.core.todo.TodoReminderScheduler
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V390TodoAndRemindersTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 1_000, historyMinIntervalMs = 0L)

    private fun epochAtSystemZone(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    @Test
    fun extractAllTodosParsesMarkdownAndHtmlDeadlinesAndIgnoresTrashedAndCodeBlocks() {
        val nowMs = epochAtSystemZone(2026, 12, 8, 12, 0)

        val mdBody = """
            # 迭代计划
            - [ ] 提交季度总结 @2026-12-08 18:30
            - [ ] 续费域名 @2026-12-07 09:00
            - [x] 备份配置 @2026-12-06 20:00
            ```markdown
            - [ ] 代码块伪待办 @2026-12-09 10:00
            ```
        """.trimIndent()

        val mdNote = Note(
            id = "note-md-1",
            type = "text",
            title = "研发排期",
            trashed = false,
            content = buildJsonObject {
                put("markdown", mdBody)
                put("html", markdownToHtml(mdBody))
                put("embeds", buildJsonArray {})
            },
        )

        val htmlOnlyMarkup = """
            <ul class="checklist">
                <li data-checked="false" data-due="2026-12-10 14:00">核对月度账单</li>
                <li><input type="checkbox" checked="checked" />归档纸质合同</li>
            </ul>
            <ul>
                <li>普通无复选框要点</li>
            </ul>
        """.trimIndent()

        val htmlNote = Note(
            id = "note-html-2",
            type = "text",
            title = "财务跟进",
            trashed = false,
            content = buildJsonObject {
                put("html", htmlOnlyMarkup)
                put("markdown", "")
                put("embeds", buildJsonArray {})
            },
        )

        val trashedNote = Note(
            id = "note-trashed-3",
            type = "text",
            title = "废弃草稿",
            trashed = true,
            content = buildJsonObject {
                put("markdown", "- [ ] 已删除待办 @2026-12-08 15:00")
                put("html", """<ul class="checklist"><li data-checked="false">已删除待办</li></ul>""")
            },
        )

        val allTodos = TodoAggregator.extractAllTodos(
            notes = listOf(mdNote, htmlNote, trashedNote),
            nowMillis = nowMs,
        )
        assertEquals(5, allTodos.size)
        assertFalse(allTodos.any { it.noteId == "note-trashed-3" })
        assertFalse(allTodos.any { "伪待办" in it.text || "普通无复选框" in it.text })

        val overdueItem = allTodos.first { it.text == "续费域名" }
        assertEquals(1, overdueItem.itemIndex)
        assertEquals("研发排期", overdueItem.noteTitle)
        assertFalse(overdueItem.checked)
        assertEquals("2026-12-07 09:00", overdueItem.dueAtIso)
        assertEquals(epochAtSystemZone(2026, 12, 7, 9, 0), overdueItem.dueEpochMillis)
        assertTrue(TodoAggregator.isOverdue(overdueItem, nowMs))

        val todayItem = allTodos.first { it.text == "提交季度总结" }
        assertEquals(0, todayItem.itemIndex)
        assertEquals("2026-12-08 18:30", todayItem.dueAtIso)
        assertTrue(TodoAggregator.isDueToday(todayItem, nowMs))
        assertFalse(TodoAggregator.isOverdue(todayItem, nowMs))

        val htmlDueItem = allTodos.first { it.text == "核对月度账单" }
        assertEquals("note-html-2", htmlDueItem.noteId)
        assertEquals(0, htmlDueItem.itemIndex)
        assertFalse(htmlDueItem.checked)
        assertEquals("2026-12-10 14:00", htmlDueItem.dueAtIso)
        assertEquals(epochAtSystemZone(2026, 12, 10, 14, 0), htmlDueItem.dueEpochMillis)

        val htmlCheckedItem = allTodos.first { it.text == "归档纸质合同" }
        assertEquals("note-html-2", htmlCheckedItem.noteId)
        assertEquals(1, htmlCheckedItem.itemIndex)
        assertTrue(htmlCheckedItem.checked)
        assertEquals("", htmlCheckedItem.dueAtIso)
        assertNull(htmlCheckedItem.dueEpochMillis)

        assertEquals(3, TodoAggregator.filterTodos(allTodos, TodoAggregator.FILTER_PENDING, nowMs).size)
        assertEquals(listOf("提交季度总结"), TodoAggregator.filterTodos(allTodos, TodoAggregator.FILTER_TODAY, nowMs).map { it.text })
        assertEquals(listOf("续费域名"), TodoAggregator.filterTodos(allTodos, TodoAggregator.FILTER_OVERDUE, nowMs).map { it.text })
        assertEquals(2, TodoAggregator.filterTodos(allTodos, TodoAggregator.FILTER_DONE, nowMs).size)

        val upcoming = TodoReminderScheduler.selectUpcomingRemindableTodos(allTodos, nowMs)
        assertEquals(listOf("提交季度总结", "核对月度账单"), upcoming.map { it.text })
    }

    @Test
    fun twoWayWriteBackToggleAndUpdateDuePersistsAcrossMarkdownHtmlAndVaultReload() {
        val vaultDir = File(tmpDir.root, "vault_v390_writeback")
        val vm = newVault(vaultDir)
        vm.initVault("local", "")

        val initialMd = """
            - [ ] 第一项检查网关
            - [ ] 第二项更新证书
            - [x] 第三项已归档
        """.trimIndent()
        val created = vm.createNote(
            type = "text",
            title = "运维巡检单",
            content = buildJsonObject {
                put("markdown", initialMd)
                put("html", markdownToHtml(initialMd))
                put("embeds", buildJsonArray {})
            },
        )

        // 1. Toggle exact itemIndex = 1 to checked without affecting item 0 or item 2
        assertTrue(TodoAggregator.toggleTodoInVault(vm, created.id, itemIndex = 1, checked = true))
        val afterToggle = vm.getNote(created.id)
        val toggleItems = TodoAggregator.extractTodosFromNote(afterToggle)
        assertEquals(listOf(false, true, true), toggleItems.map { it.checked })
        assertTrue(afterToggle.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty().contains("""data-checked="true""""))

        // 2. Set deadline on itemIndex = 0 and verify both Markdown @YYYY-MM-DD HH:mm and HTML data-due
        assertTrue(TodoAggregator.updateTodoDueInVault(vm, created.id, itemIndex = 0, dueAt = "2026-12-12 16:45"))
        val afterSetDue = vm.getNote(created.id)
        val mdAfterDue = afterSetDue.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val htmlAfterDue = afterSetDue.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(mdAfterDue.contains("- [ ] 第一项检查网关 @2026-12-12 16:45"))
        assertTrue(htmlAfterDue.contains("""data-due="2026-12-12 16:45""""))

        val extractedAfterDue = TodoAggregator.extractTodosFromNote(afterSetDue)
        assertEquals("第一项检查网关", extractedAfterDue[0].text)
        assertEquals("2026-12-12 16:45", extractedAfterDue[0].dueAtIso)
        assertNotNull(extractedAfterDue[0].dueEpochMillis)

        // 3. Clear deadline on itemIndex = 0
        assertTrue(TodoAggregator.updateTodoDueInVault(vm, created.id, itemIndex = 0, dueAt = ""))
        val afterClearDue = vm.getNote(created.id)
        val clearedItem0 = TodoAggregator.extractTodosFromNote(afterClearDue)[0]
        assertEquals("第一项检查网关", clearedItem0.text)
        assertEquals("", clearedItem0.dueAtIso)
        assertNull(clearedItem0.dueEpochMillis)
        assertFalse(afterClearDue.content["html"]?.jsonPrimitive?.contentOrNull.orEmpty().contains("data-due="))

        // 4. HTML-only note two-way write-back + reload across a fresh VaultManager instance
        val htmlOnlyNote = vm.createNote(
            type = "text",
            title = "桌面同步清单",
            content = buildJsonObject {
                put("html", """<ul><li><input type="checkbox">测试桌面清单项</li></ul>""")
                put("markdown", "")
                put("embeds", buildJsonArray {})
            },
        )
        assertTrue(TodoAggregator.updateTodoDueInVault(vm, htmlOnlyNote.id, itemIndex = 0, dueAt = "2026-12-20 08:30"))
        assertTrue(TodoAggregator.toggleTodoInVault(vm, htmlOnlyNote.id, itemIndex = 0, checked = true))
        vm.forceClearMemory()

        val reloadVm = newVault(vaultDir)
        reloadVm.unlock("")
        val reloadedHtmlItems = TodoAggregator.extractTodosFromNote(reloadVm.getNote(htmlOnlyNote.id))
        assertEquals(1, reloadedHtmlItems.size)
        assertTrue(reloadedHtmlItems[0].checked)
        assertEquals("测试桌面清单项", reloadedHtmlItems[0].text)
        assertEquals("2026-12-20 08:30", reloadedHtmlItems[0].dueAtIso)

        val reloadedMdItems = TodoAggregator.extractTodosFromNote(reloadVm.getNote(created.id))
        assertEquals(listOf(false, true, true), reloadedMdItems.map { it.checked })
        reloadVm.forceClearMemory()
    }

    @Test
    fun quickAddTodoAppendsToChecklistNoteCalendarGroupingAndPrivacyMasking() {
        val vaultDir = File(tmpDir.root, "vault_v390_quickadd")
        val vm = newVault(vaultDir)
        vm.initVault("local", "")

        val firstNote = TodoAggregator.quickAddTodo(
            vault = vm,
            text = "采购办公耗材",
            dueAt = "2026-12-09 10:30",
        )
        assertEquals("待办清单", firstNote.title)

        val secondNote = TodoAggregator.quickAddTodo(
            vault = vm,
            text = "预约设备巡检",
            dueAt = "2026-12-09 15:00",
        )
        assertEquals(firstNote.id, secondNote.id)

        val thirdNote = TodoAggregator.quickAddTodo(
            vault = vm,
            text = "复盘月度指标 @2026-12-15",
        )
        assertEquals(firstNote.id, thirdNote.id)

        val checklistTodos = TodoAggregator.extractTodosFromNote(thirdNote)
        assertEquals(3, checklistTodos.size)
        assertEquals(listOf(0, 1, 2), checklistTodos.map { it.itemIndex })
        assertEquals(listOf("采购办公耗材", "预约设备巡检", "复盘月度指标"), checklistTodos.map { it.text })
        assertEquals(listOf("2026-12-09 10:30", "2026-12-09 15:00", "2026-12-15"), checklistTodos.map { it.dueAtIso })

        // Calendar YYYY-MM-DD grouping across entire vault (seed undated todo excluded from date map)
        val allVaultTodos = TodoAggregator.extractAllTodosFromVault(vm)
        val groupedByDate = TodoAggregator.groupTodosByDate(allVaultTodos)
        assertEquals(setOf("2026-12-09", "2026-12-15"), groupedByDate.keys)
        assertEquals(
            listOf("采购办公耗材", "预约设备巡检"),
            groupedByDate["2026-12-09"]?.map { it.text },
        )
        assertEquals(
            listOf("复盘月度指标"),
            groupedByDate["2026-12-15"]?.map { it.text },
        )

        // Privacy-safe notification body resolution
        assertEquals(
            "采购办公耗材",
            TodoReminderScheduler.resolveNotificationBody("采购办公耗材", isPasswordProtected = false),
        )
        assertEquals(
            "您有一项待办已到期",
            TodoReminderScheduler.resolveNotificationBody("采购办公耗材", isPasswordProtected = true),
        )

        vm.forceClearMemory()
    }
}
