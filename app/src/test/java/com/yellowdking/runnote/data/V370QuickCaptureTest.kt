package com.yellowdking.runnote.data

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V370QuickCaptureTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 1_000, historyMinIntervalMs = 0L)

    @Test
    fun parseQuickInputExtractsInlineHashtagsWhilePreservingHeadingsAndUrls() {
        val single = QuickCaptureHelper.parseQuickInput("买全麦面包与牛奶 #采购 #日常 #采购")
        assertEquals("买全麦面包与牛奶", single.body)
        assertEquals(listOf("采购", "日常"), single.tags)
        assertEquals("买全麦面包与牛奶", single.suggestedTitle)

        val multiline = QuickCaptureHelper.parseQuickInput(
            "# 周会纪要\n" +
                "- [ ] 对齐桌面组件布局 #桌面 #Android\n" +
                "  - 跟进 https://example.com/spec#tile 细节 #待办\n" +
                "#灵感"
        )
        assertEquals(listOf("桌面", "Android", "待办", "灵感"), multiline.tags)
        assertEquals(
            "# 周会纪要\n" +
                "- [ ] 对齐桌面组件布局\n" +
                "  - 跟进 https://example.com/spec#tile 细节",
            multiline.body,
        )
        assertEquals("周会纪要", multiline.suggestedTitle)

        val punct = QuickCaptureHelper.parseQuickInput("下午三点评审 #会议，带测试机")
        assertEquals("下午三点评审，带测试机", punct.body)
        assertEquals(listOf("会议"), punct.tags)

        val tagsOnly = QuickCaptureHelper.parseQuickInput("#灵感 #速记")
        assertEquals("", tagsOnly.body)
        assertEquals(listOf("灵感", "速记"), tagsOnly.tags)
        assertEquals("速记 · 灵感", tagsOnly.suggestedTitle)
    }

    @Test
    fun standaloneVsIdempotentDailyAppendAndCrossInstanceReload() {
        val vaultDir = File(tmpDir.root, "vault_quick_daily")
        val vm = newVault(vaultDir)
        vm.initVault("local", "")

        // 1. Standalone quick text note + image attachment
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val standalone = vm.captureQuickNote(
            rawText = "记录路由器固件版本 #网络 #运维",
            imageBytes = fakePng,
            imageMime = "image/png",
            appendToDaily = false,
            dateStr = "2026-12-06",
            timeStr = "09:15",
        )
        assertEquals("text", standalone.type)
        assertEquals("记录路由器固件版本", standalone.title)
        assertEquals("nb-inbox", standalone.notebookId)
        assertEquals(listOf("网络", "运维"), standalone.tags)
        val standaloneMd = standalone.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(standaloneMd.contains("记录路由器固件版本"))
        assertTrue(standaloneMd.contains("![图片](asset://"))

        // 2. Daily summary append (idempotent on same date YYYY-MM-DD)
        val dailyFirst = vm.captureQuickNote(
            rawText = "早间待办：整理测试清单 #日常",
            appendToDaily = true,
            dateStr = "2026-12-06",
            timeStr = "09:30",
        )
        assertEquals("速记 · 2026-12-06", dailyFirst.title)
        assertEquals(listOf("日常"), dailyFirst.tags)

        val dailySecond = vm.captureQuickNote(
            rawText = "午后补充：验证小组件刷新 #桌面 #日常",
            appendToDaily = true,
            dateStr = "2026-12-06",
            timeStr = "14:20",
        )
        assertEquals(dailyFirst.id, dailySecond.id)
        assertEquals("速记 · 2026-12-06", dailySecond.title)
        assertEquals(listOf("日常", "桌面"), dailySecond.tags)
        val dailyMd = dailySecond.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(dailyMd.contains("**09:30**\n早间待办：整理测试清单"))
        assertTrue(dailyMd.contains("**14:20**\n午后补充：验证小组件刷新"))

        // 3. Voice append to same daily note vs standalone voice note vs next-day daily note
        val fakeM4a = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70)
        val dailyWithVoice = vm.captureQuickVoice(
            audioBytes = fakeM4a,
            durationMs = 4_200L,
            rawNoteText = "语音口述要点 #语音",
            appendToDaily = true,
            dateStr = "2026-12-06",
            timeStr = "18:05",
        )
        assertEquals(dailyFirst.id, dailyWithVoice.id)
        assertEquals(listOf("日常", "桌面", "语音"), dailyWithVoice.tags)
        assertEquals(1, parseTextVoiceClips(dailyWithVoice.content).size)
        assertTrue(
            dailyWithVoice.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
                .contains("![语音](voice://")
        )

        val standaloneVoice = vm.captureQuickVoice(
            audioBytes = fakeM4a,
            durationMs = 3_500L,
            rawNoteText = "",
            appendToDaily = false,
            dateStr = "2026-12-06",
            timeStr = "19:00",
        )
        assertEquals("voice", standaloneVoice.type)
        assertEquals("录音 2026-12-06 19:00", standaloneVoice.title)
        assertEquals(3_500L, parseVoiceNoteContent(standaloneVoice.content).durationMs)

        val nextDayDaily = vm.captureQuickNote(
            rawText = "次日晨会记录 #日常",
            appendToDaily = true,
            dateStr = "2026-12-07",
            timeStr = "08:45",
        )
        assertNotEquals(dailyFirst.id, nextDayDaily.id)
        assertEquals("速记 · 2026-12-07", nextDayDaily.title)

        // 4. Separate background QuickCaptureActivity VaultManager write picked up by reloadIndexFromDisk
        val externalVm = newVault(vaultDir)
        externalVm.unlock("")
        val extCapture = externalVm.captureQuickNote(
            rawText = "来自下拉磁贴的闪念",
            appendToDaily = false,
            dateStr = "2026-12-07",
            timeStr = "10:00",
        )
        externalVm.forceClearMemory()

        assertTrue(vm.reloadIndexFromDisk())
        assertTrue(vm.listNotes(trashed = false).any { it.id == extCapture.id && it.title == "来自下拉磁贴的闪念" })

        vm.forceClearMemory()
    }

    @Test
    fun widgetPreviewPrivacyGuardShowsRecentTitlesInLocalModeAndMasksInPasswordMode() {
        val mutationCount = AtomicInteger(0)
        val prevListener = VaultManager.onMutationListener
        VaultManager.onMutationListener = { mutationCount.incrementAndGet() }
        try {
            // 1. Uninitialized directory -> not password-protected, empty titles
            val emptyDir = File(tmpDir.root, "vault_uninitialized")
            val emptyPreview = QuickCaptureHelper.loadWidgetPreviewFromDisk(emptyDir, maxItems = 3)
            assertFalse(emptyPreview.isPasswordProtected)
            assertTrue(emptyPreview.titles.isEmpty())
            assertEquals("暂无笔记", emptyPreview.statusText)

            // 2. Local mode -> returns up to 3 recent non-trashed note titles
            val localDir = File(tmpDir.root, "vault_local_widget")
            val localVm = newVault(localDir)
            localVm.initVault("local", "")
            val n1 = localVm.captureQuickNote("第一条速记", appendToDaily = false)
            val n2 = localVm.captureQuickNote("第二条速记", appendToDaily = false)
            val n3 = localVm.captureQuickNote("第三条速记", appendToDaily = false)
            val trashedNote = localVm.captureQuickNote("已删除速记", appendToDaily = false)
            localVm.deleteNote(trashedNote.id, permanent = false)

            val localPreview = QuickCaptureHelper.loadWidgetPreviewFromDisk(localDir, maxItems = 3)
            assertFalse(localPreview.isPasswordProtected)
            assertEquals(listOf(n3.title, n2.title, n1.title), localPreview.titles)
            assertFalse(localPreview.titles.contains("已删除速记"))
            assertTrue("Expected mutation notifications on save/delete", mutationCount.get() >= 5)

            // 3. Upgrade local -> password mode: widget MUST hide titles even while unlocked AND when locked!
            localVm.setOrChangePassword("", "Pass#3700")
            val unlockedPwPreview = QuickCaptureHelper.buildWidgetPreview(localVm, maxItems = 3)
            assertTrue(unlockedPwPreview.isPasswordProtected)
            assertTrue(unlockedPwPreview.titles.isEmpty())
            assertEquals("已加密保护", unlockedPwPreview.statusText)

            localVm.lock()
            val lockedDiskPreview = QuickCaptureHelper.loadWidgetPreviewFromDisk(localDir, maxItems = 3)
            assertTrue(lockedDiskPreview.isPasswordProtected)
            assertTrue(lockedDiskPreview.titles.isEmpty())
            assertEquals("已加密保护", lockedDiskPreview.statusText)

            // 4. Removing password restores local preview capability
            localVm.unlock("Pass#3700")
            localVm.removePassword("Pass#3700")
            val restoredLocalPreview = QuickCaptureHelper.loadWidgetPreviewFromDisk(localDir, maxItems = 3)
            assertFalse(restoredLocalPreview.isPasswordProtected)
            assertEquals(listOf(n3.title, n2.title, n1.title), restoredLocalPreview.titles)

            localVm.forceClearMemory()
        } finally {
            VaultManager.onMutationListener = prevListener
        }
    }
}
