package com.yellowdking.runnote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.ui.editors.clampPreviewOffsetForScale
import com.yellowdking.runnote.ui.editors.computePreviewPinchTransform
import com.yellowdking.runnote.ui.editors.sniffImageMimeAndExt
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V494MediaPreviewJadeThemeTest {

    private fun resolveProjectRoot(): File {
        val cwd = File(".").canonicalFile
        return if (File(cwd, "app/build.gradle.kts").isFile) {
            cwd
        } else if (File(cwd, "build.gradle.kts").isFile && cwd.name == "app") {
            cwd.parentFile
        } else {
            cwd
        }
    }

    @Test
    fun sniffImageMimeAndExtDetectsGifPngJpegWebpMagicBytes() {
        val gif89a = "GIF89a".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, 0, 1, 0, 0, 0, 0)
        val gif87a = "GIF87a".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, 0, 1, 0, 0, 0, 0)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val jpgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val webpBytes = "RIFF".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x10, 0, 0, 0) +
            "WEBP".toByteArray(Charsets.US_ASCII)

        assertEquals("image/gif" to "gif", sniffImageMimeAndExt(gif89a, "image/png"))
        assertEquals("image/gif" to "gif", sniffImageMimeAndExt(gif89a, "application/octet-stream"))
        assertEquals("image/gif" to "gif", sniffImageMimeAndExt(gif87a, "application/octet-stream"))
        assertEquals("image/png" to "png", sniffImageMimeAndExt(pngBytes, "application/octet-stream"))
        assertEquals("image/jpeg" to "jpg", sniffImageMimeAndExt(jpgBytes, "application/octet-stream"))
        assertEquals("image/webp" to "webp", sniffImageMimeAndExt(webpBytes, "application/octet-stream"))
    }

    @Test
    fun pinchZoomTransformSupportsTwoFingerZoomClampAndReset() {
        val stage = IntSize(1080, 1920)
        val offCenter = Offset(810f, 1440f)

        val zoomed = computePreviewPinchTransform(
            currentScale = 1f,
            currentOffset = Offset.Zero,
            centroid = offCenter,
            pan = Offset.Zero,
            zoom = 2.0f,
            stageSize = stage,
        )
        assertEquals(2.0f, zoomed.scale, 0.001f)
        assertTrue("Off-center pinch should shift viewport toward focal point", zoomed.offset.x < 0f && zoomed.offset.y < 0f)

        val clampedMax = computePreviewPinchTransform(
            currentScale = zoomed.scale,
            currentOffset = zoomed.offset,
            centroid = Offset(540f, 960f),
            pan = Offset.Zero,
            zoom = 10.0f,
            stageSize = stage,
        )
        assertEquals(5.0f, clampedMax.scale, 0.001f)

        val reset = computePreviewPinchTransform(
            currentScale = 2.0f,
            currentOffset = Offset(-120f, 80f),
            centroid = Offset(540f, 960f),
            pan = Offset.Zero,
            zoom = 0.25f,
            stageSize = stage,
        )
        assertEquals(1.0f, reset.scale, 0.001f)
        assertEquals(Offset.Zero, reset.offset)
        assertEquals(Offset.Zero, clampPreviewOffsetForScale(Offset(100f, 100f), 1f, stage))
    }

    @Test
    fun previewGesturesNoCloseXDownloadAndJadeIceThemeAreWiredInV494() {
        val root = resolveProjectRoot()

        assertEquals("4.9.8", File(root, "VERSION").readText(Charsets.UTF_8).trim())
        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 49"))
        assertTrue(gradleSrc.contains("""versionName = "4.9.8""""))
        assertTrue(gradleSrc.contains("enableV1Signing = true"))
        assertTrue(gradleSrc.contains("enableV2Signing = true"))
        assertTrue(gradleSrc.contains("enableV3Signing = true"))
        val workflowSrc = File(root, ".github/workflows/android.yml").readText(Charsets.UTF_8)
        assertTrue(workflowSrc.contains("--min-sdk-version 21 --verbose --print-certs"))

        val imgSupportSrc = File(
            root,
            "app/src/main/java/com/yellowdking/runnote/ui/editors/text/TextImageLayoutSupport.kt",
        ).readText(Charsets.UTF_8)
        val previewStart = imgSupportSrc.indexOf("private fun FullscreenImagePreviewBody(")
        val previewEnd = imgSupportSrc.indexOf("private fun saveImageToGallery(")
        assertTrue(previewStart > 0 && previewEnd > previewStart)
        val previewBlock = imgSupportSrc.substring(previewStart, previewEnd)

        assertFalse("Fullscreen preview must not show a Close (X) button", previewBlock.contains("Icons.Rounded.Close"))
        assertTrue(previewBlock.contains("fullscreenPreviewGestures"))
        assertTrue(previewBlock.contains("onSingleTap"))
        assertTrue(previewBlock.contains("onDoubleTap"))
        assertTrue(previewBlock.contains("onTransform"))
        assertTrue(previewBlock.contains("Icons.Rounded.Download"))
        assertTrue(previewBlock.contains("saveImageToGallery"))

        val saveStart = previewEnd
        val saveEnd = imgSupportSrc.indexOf("private fun shareBytesAsFile(", saveStart)
        assertTrue(saveEnd > saveStart)
        val saveBlock = imgSupportSrc.substring(saveStart, saveEnd)
        assertTrue(saveBlock.contains("sniffImageMimeAndExt"))
        assertTrue(saveBlock.contains("IS_PENDING"))

        val bgXml = File(root, "app/src/main/res/drawable/ic_launcher_background.xml").readText(Charsets.UTF_8)
        val fgXml = File(root, "app/src/main/res/drawable/ic_launcher_foreground.xml").readText(Charsets.UTF_8)
        val monoXml = File(root, "app/src/main/res/drawable/ic_launcher_monochrome.xml").readText(Charsets.UTF_8)
        assertTrue(bgXml.contains("#7DD0CE") && bgXml.contains("#2E8B8A") && bgXml.contains("#154752"))
        for (xml in listOf(fgXml, monoXml)) {
            assertTrue(xml.contains("44.5") && xml.contains("63.5") && xml.contains("27.5") && xml.contains("80.5"))
        }
        assertTrue(fgXml.contains("#F4FEFE"))

        val themeKt = File(root, "app/src/main/java/com/yellowdking/runnote/ui/theme/RunNoteTheme.kt").readText(Charsets.UTF_8)
        assertTrue(themeKt.contains("0xFFDCE5E6") && themeKt.contains("0xFFE8EFEF") && themeKt.contains("0xFF2E8B8A"))
        assertTrue(themeKt.contains("0xFF0F1A1D") && themeKt.contains("0xFF5CC6C4"))

        val lightThemeXml = File(root, "app/src/main/res/values/themes.xml").readText(Charsets.UTF_8)
        val darkThemeXml = File(root, "app/src/main/res/values-night/themes.xml").readText(Charsets.UTF_8)
        val lightColorsXml = File(root, "app/src/main/res/values/colors.xml").readText(Charsets.UTF_8)
        val darkColorsXml = File(root, "app/src/main/res/values-night/colors.xml").readText(Charsets.UTF_8)
        assertTrue(lightThemeXml.contains("#DCE5E6"))
        assertTrue(darkThemeXml.contains("#0F1A1D"))
        assertTrue(lightColorsXml.contains("#2E8B8A"))
        assertTrue(darkColorsXml.contains("#5CC6C4"))

        val commonComponents = File(root, "app/src/main/java/com/yellowdking/runnote/ui/components/CommonComponents.kt").readText(Charsets.UTF_8)
        val authScreen = File(root, "app/src/main/java/com/yellowdking/runnote/ui/screens/AuthScreen.kt").readText(Charsets.UTF_8)
        val noteListScreen = File(root, "app/src/main/java/com/yellowdking/runnote/ui/screens/NoteListScreen.kt").readText(Charsets.UTF_8)
        assertTrue(commonComponents.contains("fun RunNoteBrandMark("))
        assertTrue(authScreen.contains("RunNoteBrandMark("))
        assertTrue(noteListScreen.contains("RunNoteBrandMark("))

        assertEquals("未配置中继", RelayGateManager.statusLabel("builtin"))
        assertEquals("官方默认中继", RelayGateManager.statusLabel("builtin_cn"))

        val relayCardSrc = File(root, "app/src/main/java/com/yellowdking/runnote/ui/components/RelayModeSelectorCard.kt").readText(Charsets.UTF_8)
        val shareSheetSrc = File(root, "app/src/main/java/com/yellowdking/runnote/ui/sync/ShareSyncSheet.kt").readText(Charsets.UTF_8)
        val settingsSrc = File(root, "app/src/main/java/com/yellowdking/runnote/ui/screens/SettingsScreen.kt").readText(Charsets.UTF_8)

        assertTrue(relayCardSrc.contains("indication = null"))
        for (tok in listOf("连接测试", "配置中继", "修改名称", "自建中继", "未配置中继", "官方默认中继")) {
            assertTrue("Missing '$tok' in RelayModeSelectorCard.kt", relayCardSrc.contains(tok))
        }
        val cnPlain = byteArrayOf(0x31, 0x30, 0x30, 0x31, 0x78, 0x78, 0x62, 0x6f, 0x78).toString(Charsets.US_ASCII)
        assertFalse(relayCardSrc.contains(cnPlain))
        assertFalse(shareSheetSrc.contains(cnPlain))
        assertFalse(settingsSrc.contains(cnPlain))

        assertTrue(shareSheetSrc.contains("SyncRelayConfigCard("))
        assertTrue(settingsSrc.contains("SyncRelayConfigCard("))
        assertFalse(shareSheetSrc.contains("""options = listOf("builtin" to "官方默认""""))
        assertFalse(settingsSrc.contains("RelayModeSelectorCard("))

        assertTrue(themeKt.contains("decorView.setBackgroundColor(colors.bgApp.toArgb())"))
        assertTrue(settingsSrc.contains("onConfigUpdated(config.copy(theme = nextTheme))"))
    }
}
