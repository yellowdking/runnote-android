package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.relay.RelayGateManager
import com.yellowdking.runnote.sync.RelayConfig
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V440PureLocalAiTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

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
    fun brandNewVaultAndLegacyEncryptedConfigLoadPureLocalOutOfTheBox() {
        val vaultDir = tmpDir.newFolder("vault_v440_pure_local")
        val password = "v440-password"
        val vm = VaultManager(dataDir = vaultDir, kdfIterations = 1_000, appVersion = "4.4.0")
        vm.initVault(mode = "password", password = password)

        // 1. Brand-new VaultManager has ocr.configured == true, voice.configured == true, ocr.autoIndex == true out of the box
        val freshCfg = vm.getConfig()
        assertTrue(freshCfg.ocr.configured)
        assertTrue(freshCfg.voice.configured)
        assertTrue(freshCfg.ocr.autoIndex)
        assertEquals("offline", freshCfg.ocr.mode)
        assertEquals("offline", freshCfg.voice.mode)

        // 2. Write a real encrypted legacy config.enc containing "mode":"builtin","host":"1.2.3.4" and "autoIndex":false
        val manifest = RunNoteJson.decodeFromString<VaultManifest>(vm.manifestFile.readText(Charsets.UTF_8))
        val kek = VaultCrypto.deriveKek(password, manifest.kdf!!)
        val dek = try {
            VaultCrypto.unwrapDek(
                wrapped = manifest.wrappedDek,
                kek = kek,
                vaultId = manifest.vaultId,
                authMode = manifest.authMode,
                version = manifest.formatVersion,
            )
        } finally {
            VaultCrypto.zeroBytes(kek)
        }

        try {
            val legacyConfigJson = """
                {
                  "theme": "dark",
                  "idleLockMin": 15,
                  "ocr": {
                    "host": "1.2.3.4",
                    "port": 18620,
                    "autoIndex": false,
                    "mode": "builtin"
                  },
                  "voice": {
                    "host": "1.2.3.4",
                    "port": 18630,
                    "mode": "builtin"
                  }
                }
            """.trimIndent()
            val encryptedLegacy = VaultCrypto.encryptEnvelope(
                plaintext = legacyConfigJson.toByteArray(Charsets.UTF_8),
                dek = dek,
                kind = VaultCrypto.KIND_CONFIG,
                fileId = "config",
                compress = true,
            )
            VaultCrypto.atomicWriteBytes(vm.configFile, encryptedLegacy)
        } finally {
            VaultCrypto.zeroBytes(dek)
        }

        vm.lock()
        assertFalse(vm.isUnlocked)
        vm.unlock(password)

        val migratedCfg = vm.getConfig()
        assertEquals("dark", migratedCfg.theme)
        assertEquals(15, migratedCfg.idleLockMin)
        assertTrue(migratedCfg.ocr.configured)
        assertFalse("Legacy autoIndex=false must be preserved", migratedCfg.ocr.autoIndex)
        assertEquals("offline", migratedCfg.ocr.mode)
        assertEquals("", migratedCfg.ocr.host)
        assertEquals(0, migratedCfg.ocr.port)

        assertTrue(migratedCfg.voice.configured)
        assertEquals("offline", migratedCfg.voice.mode)
        assertEquals("", migratedCfg.voice.host)
        assertEquals(0, migratedCfg.voice.port)

        vm.forceClearMemory()
    }

    @Test
    fun fourLanguageLocalNeuralTranslationWorksDirectlyOnDefaultVoiceConfig() = runBlocking {
        // Default VoiceConfig() without passing mode = "offline"
        val defaultVoice = VoiceConfig()
        assertTrue(defaultVoice.configured)
        assertEquals("offline", defaultVoice.mode)

        // 1. zh -> en
        val zhToEn = VoiceClient.translateText(
            text = "今天下午三点我们开会讨论项目进度。",
            targetLang = "en",
            sourceLang = "zh",
        )
        assertTrue("zh->en failed: ${zhToEn.error}", zhToEn.ok)
        assertTrue(zhToEn.text.any { it in 'a'..'z' || it in 'A'..'Z' })

        // 2. en -> zh
        val enToZh = VoiceClient.translateText(
            text = "Good morning, thank you for your help today.",
            targetLang = "zh",
            sourceLang = "en",
        )
        assertTrue("en->zh failed: ${enToZh.error}", enToZh.ok)
        assertTrue(enToZh.text.any { it.code in 0x4E00..0x9FFF })

        // 3. en -> ja
        val enToJa = VoiceClient.translateText(
            text = "Good morning, the meeting starts tomorrow.",
            targetLang = "ja",
            sourceLang = "en",
        )
        assertTrue("en->ja failed: ${enToJa.error}", enToJa.ok)
        assertTrue(enToJa.text.any { it.code in 0x3040..0x30FF || it.code in 0x4E00..0x9FFF })

        // 4. en -> ko (also passing legacy VoiceConfig("1.2.3.4", 18630, "builtin") to prove 100% local routing)
        val enToKo = VoiceClient.translateText(
            text = "Good morning, thank you very much.",
            targetLang = "ko",
            sourceLang = "en",
            config = VoiceConfig(host = "1.2.3.4", port = 18630, mode = "builtin"),
        )
        assertTrue("en->ko failed: ${enToKo.error}", enToKo.ok)
        assertTrue(enToKo.text.any { it.code in 0xAC00..0xD7A3 })
    }

    @Test
    fun v440SourceInvariantsNoRemoteOcrOrVoiceRelayAndSyncPreserved() {
        val root = resolveProjectRoot()
        assertEquals("4.4.0", File(root, "VERSION").readText(Charsets.UTF_8).trim())

        val gradleSrc = File(root, "app/build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(gradleSrc.contains("versionCode = 36"))
        assertTrue(gradleSrc.contains("""versionName = "4.4.0""""))

        val javaRoot = File(root, "app/src/main/java/com/yellowdking/runnote")
        val settingsSrc = File(javaRoot, "ui/screens/SettingsScreen.kt").readText(Charsets.UTF_8)
        val settingsDiagSrc = File(javaRoot, "ui/screens/settings/SettingsDiagSection.kt").readText(Charsets.UTF_8)
        val voiceEditorSrc = File(javaRoot, "ui/editors/VoiceNoteEditor.kt").readText(Charsets.UTF_8)
        val textEditorSrc = File(javaRoot, "ui/editors/TextNoteEditor.kt").readText(Charsets.UTF_8)
        val sketchEditorSrc = File(javaRoot, "ui/editors/SketchCanvasEditor.kt").readText(Charsets.UTF_8)
        val ocrClientSrc = File(javaRoot, "data/OcrClient.kt").readText(Charsets.UTF_8)
        val voiceClientSrc = File(javaRoot, "data/VoiceClient.kt").readText(Charsets.UTF_8)

        // SettingsScreen & SettingsDiagSection invariants
        assertFalse("SettingsScreen must not have 语音与翻译 section", settingsSrc.contains("语音与翻译"))
        assertFalse("SettingsScreen must not reference OcrDeployGuideCard", settingsSrc.contains("OcrDeployGuideCard"))
        assertFalse("SettingsScreen must not reference VoiceDeployGuideCard", settingsSrc.contains("VoiceDeployGuideCard"))
        assertFalse("SettingsDiagSection must not contain OcrDeployGuideCard", settingsDiagSrc.contains("OcrDeployGuideCard"))
        assertFalse("SettingsDiagSection must not contain VoiceDeployGuideCard", settingsDiagSrc.contains("VoiceDeployGuideCard"))
        assertTrue("SettingsScreen must have 图片识别 section", settingsSrc.contains("""SettingsSection("图片识别")"""))
        assertTrue("SettingsScreen must have 自动索引识图文字 toggle", settingsSrc.contains("自动索引识图文字"))
        assertTrue("SettingsScreen must preserve 多端同步 section", settingsSrc.contains("""SettingsSection("多端同步")"""))

        // VoiceNoteEditor, TextNoteEditor & SketchCanvasEditor invariants
        assertFalse("VoiceNoteEditor must not contain showVoiceSettingsSheet", voiceEditorSrc.contains("showVoiceSettingsSheet"))
        assertFalse("VoiceNoteEditor must not contain VoiceInlineSettingsSheet", voiceEditorSrc.contains("VoiceInlineSettingsSheet"))
        assertFalse("TextNoteEditor must not ask for OCR service address", textEditorSrc.contains("请先在设置中填写识别服务地址"))
        assertFalse("SketchCanvasEditor must not ask for OCR service address", sketchEditorSrc.contains("请先在设置中填写识别服务地址"))

        // OcrClient & VoiceClient pure local invariants
        val forbiddenRemoteTokens = listOf(
            "/v1/ocr",
            "/v1/transcribe",
            "/v1/translate",
            "OHP-v1",
            "VHP-v1",
            "OCR_DEPLOY_CMD",
            "VOICE_DEPLOY_CMD",
            "OkHttpClient",
        )
        for (token in forbiddenRemoteTokens) {
            assertFalse("OcrClient.kt must not contain '$token'", ocrClientSrc.contains(token))
            assertFalse("VoiceClient.kt must not contain '$token'", voiceClientSrc.contains(token))
        }

        // Multi-Device Sync relay + 7-tap 1001xxbox unlock preserved 100%
        val cnCode = charArrayOf('1', '0', '0', '1', 'x', 'x', 'b', 'o', 'x').concatToString()
        assertTrue(RelayConfig.hasBuiltinRelay())
        assertTrue(RelayConfig.verifyCnRelayPasscode(cnCode))
        assertTrue(RelayGateManager.verifyUnlockPasscode(cnCode))
    }
}
