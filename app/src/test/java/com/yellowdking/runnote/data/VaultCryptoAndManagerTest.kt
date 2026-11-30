package com.yellowdking.runnote.data

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VaultCryptoAndManagerTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File = File(tmpDir.root, "RunNoteConfig")): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 2_000, historyMinIntervalMs = 0L)

    @Test
    fun envelopeRoundtripAndAadBinding() {
        val dek = VaultCrypto.generateDek()
        val secret = "润记 Android 加密信封测试".toByteArray(Charsets.UTF_8)
        val blob = VaultCrypto.encryptEnvelope(secret, dek, kind = VaultCrypto.KIND_NOTE, fileId = "note-1")
        assertArrayEquals(VaultCrypto.MAGIC, blob.copyOfRange(0, 4))

        val plain = VaultCrypto.decryptEnvelope(blob, dek, expectedKind = VaultCrypto.KIND_NOTE, fileId = "note-1")
        assertArrayEquals(secret, plain)

        // Wrong fileId fails AAD verification
        try {
            VaultCrypto.decryptEnvelope(blob, dek, expectedKind = VaultCrypto.KIND_NOTE, fileId = "note-2")
            fail("Expected VaultCorruptionException for mismatched fileId")
        } catch (_: VaultCorruptionException) {
            // expected
        }

        // Wrong kind fails header verification
        try {
            VaultCrypto.decryptEnvelope(blob, dek, expectedKind = VaultCrypto.KIND_CONFIG, fileId = "note-1")
            fail("Expected VaultCorruptionException for mismatched kind")
        } catch (_: VaultCorruptionException) {
            // expected
        }
    }

    @Test
    fun passwordVaultInitLockUnlockAndZeroPlaintextOnDisk() {
        val dir = File(tmpDir.root, "vault_pw")
        val vm = newVault(dir)
        assertFalse(vm.exists)

        val st = vm.initVault(mode = "password", password = "RunNote#2026")
        assertTrue(st.exists)
        assertTrue(st.unlocked)
        assertEquals("password", st.authMode)
        assertEquals(4, vm.listNotes().size)

        val sentinel = "TOP_SECRET_SENTINEL_ANDROID_98765"
        val created = vm.createNote(
            type = "text",
            title = "机密笔记",
            tags = listOf("隐私", "测试"),
            content = buildJsonObject {
                put("html", "<p>$sentinel</p>")
                put("markdown", sentinel)
                put("embeds", buildJsonArray {})
            },
        )

        // Verify zero plaintext leakage across all files in RunNoteConfig
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rawText = f.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("Plaintext leaked in ${f.name}", sentinel in rawText)
        }

        vm.lock()
        assertFalse(vm.isUnlocked)

        // Wrong password rejected
        try {
            vm.unlock("WrongPass!")
            fail("Expected VaultAuthException")
        } catch (_: VaultAuthException) {
            // expected
        }

        // Re-open with fresh VaultManager instance
        val vm2 = newVault(dir)
        val unlocked = vm2.unlock("RunNote#2026")
        assertTrue(unlocked.unlocked)
        assertEquals(5, vm2.listNotes().size)
        val loaded = vm2.getNote(created.id)
        assertTrue(loaded.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty().contains(sentinel))
    }

    @Test
    fun localModeUpgradeToPasswordDoesNotLeakLocalKeyBackup() {
        val dir = File(tmpDir.root, "vault_local")
        val vm = newVault(dir)
        vm.initVault(mode = "local")
        assertEquals("local", vm.status().authMode)

        // Plant a stale backup containing localKey to verify upgrade scrubs it
        val staleBak = File(vm.backupsDir, "vault_20250101_000000.json.bak")
        staleBak.writeText("""{"authMode":"local","localKey":"LEAKED"}""", Charsets.UTF_8)

        val st = vm.setOrChangePassword("", "NewStrong#99")
        assertEquals("password", st.authMode)
        assertFalse(staleBak.exists())
        vm.backupsDir.listFiles()?.filter { it.name.endsWith(".bak") }?.forEach { bak ->
            assertFalse(bak.readText(Charsets.UTF_8).contains("localKey"))
        }

        // Password -> Password change DOES create a backup without localKey
        vm.setOrChangePassword("NewStrong#99", "NewStrong#100")
        val baks = vm.backupsDir.listFiles { f -> f.name.endsWith(".json.bak") }.orEmpty()
        assertEquals(1, baks.size)
        assertFalse(baks[0].readText(Charsets.UTF_8).contains("localKey"))
    }

    @Test
    fun assetsOcrSearchHistoryAndSyncStateRoundtrip() {
        val vm = newVault(File(tmpDir.root, "vault_feat"))
        vm.initVault(mode = "local")

        val fakeImg = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val (aid, mime) = vm.saveAsset(fakeImg, "image/png")
        assertEquals("image/png", mime)
        val (loadedBytes, loadedMime) = vm.getAssetBytes(aid)
        assertArrayEquals(fakeImg, loadedBytes)
        assertEquals("image/png", loadedMime)

        val orphanImg = byteArrayOf(9, 8, 7, 6, 5, 4)
        val (orphanId, _) = vm.saveAsset(orphanImg, "image/jpeg")

        val note = vm.createNote(
            type = "text",
            title = "发票扫描",
            content = buildJsonObject {
                put("html", """<figure data-asset-id="$aid"><img data-asset-id="$aid" /></figure>""")
                put("markdown", "![image](asset://$aid)")
                put("embeds", buildJsonArray {})
            },
        )
        vm.updateNoteOcrText(note.id, "专票编号 INV-2026-8888", append = false)
        vm.recordNoteOcrAsset(note.id, aid)

        val hits = vm.searchNotes("INV-2026-8888")
        assertEquals(1, hits.size)
        assertEquals("ocr", hits[0].matchSource)
        assertEquals(note.id, hits[0].summary.id)

        // Snapshot & restore version
        val snap = vm.createNoteSnapshot(note.id, "初版")
        vm.saveNote(note.copy(title = "改后的标题"), skipAutoHistory = true)
        assertEquals("改后的标题", vm.getNote(note.id).title)
        val restored = vm.restoreNoteVersion(note.id, snap.versionId)
        assertEquals("发票扫描", restored.title)
        assertTrue(vm.listNoteHistory(note.id).size >= 2)

        // Orphan GC keeps live asset and removes unreferenced orphan
        val removed = vm.pruneOrphanAssets()
        assertEquals(1, removed)
        assertTrue(File(vm.assetsDir, "$aid.rna").isFile)
        assertFalse(File(vm.assetsDir, "$orphanId.rna").isFile)

        // Encrypted sync_state.enc roundtrip
        assertNull(vm.loadSyncState())
        val stateBlob = """{"relayMode":"builtin"}""".toByteArray(Charsets.UTF_8)
        vm.saveSyncState(stateBlob)
        assertArrayEquals(stateBlob, vm.loadSyncState())
    }

    @Test
    fun threeWaySyncMergeAndMarkdownAssetRoundtrip() {
        val aid = "0123456789abcdef".repeat(4)
        val rendered = markdownToHtml("""![拓扑图 "v1"](asset://$aid)""" + "\n\n正文")
        assertTrue(rendered.contains("""class="rn-image-block""""))
        assertTrue(rendered.contains("""data-asset-id="$aid""""))
        assertTrue(rendered.contains("""alt="拓扑图 &quot;v1&quot;""""))
        assertTrue(htmlToMarkdown(rendered).contains("![image](asset://$aid)"))

        val vm = newVault(File(tmpDir.root, "vault_merge"))
        vm.initVault(mode = "local")

        val winV1 = Note(
            id = "sync-note-1",
            type = "text",
            title = "跨端笔记",
            tags = listOf("同步"),
            updatedAt = "2099-03-01T10:00:00Z",
            content = buildJsonObject {
                put("html", "<p>电脑第一版</p>")
                put("markdown", "电脑第一版")
                put("embeds", buildJsonArray {})
            },
        )
        val h1 = computeNoteContentHash(winV1)
        val r1 = vm.applyIncomingSyncNote(
            incomingNote = winV1,
            senderId = "dev-win-1",
            senderLabel = "润记 Windows",
            senderPlatform = "windows",
            incomingRev = 1,
            incomingContentHash = h1,
        )
        assertEquals("created", r1.action)
        assertEquals("synced", r1.summary.syncBadge)

        // Idempotent duplicate delivery
        val rDup = vm.applyIncomingSyncNote(
            incomingNote = winV1,
            senderId = "dev-win-1",
            senderLabel = "润记 Windows",
            senderPlatform = "windows",
            incomingRev = 1,
            incomingContentHash = h1,
        )
        assertEquals("unchanged", rDup.action)

        // Windows edits v1 -> v2 while Android untouched -> clean fast-forward (ZERO conflict copy)
        val winV2 = winV1.copy(
            updatedAt = "2099-03-01T10:05:00Z",
            content = buildJsonObject {
                put("html", "<p>电脑第二版</p>")
                put("markdown", "电脑第二版")
                put("embeds", buildJsonArray {})
            },
        )
        val h2 = computeNoteContentHash(winV2)
        val r2 = vm.applyIncomingSyncNote(
            incomingNote = winV2,
            senderId = "dev-win-1",
            senderLabel = "润记 Windows",
            senderPlatform = "windows",
            incomingRev = 2,
            incomingContentHash = h2,
            incomingBaseHash = h1,
        )
        assertEquals("updated", r2.action)
        assertNull(r2.conflictCopy)
        assertEquals("synced", r2.summary.syncBadge)

        // True concurrent conflict: Android edits locally + Windows edits from h2 -> preserves conflict copy
        val localEdit = vm.getNote("sync-note-1").copy(
            content = buildJsonObject {
                put("html", "<p>手机离线修改</p>")
                put("markdown", "手机离线修改")
                put("embeds", buildJsonArray {})
            }
        )
        vm.saveNote(localEdit, skipAutoHistory = true)

        val winV3 = winV2.copy(
            updatedAt = "2099-03-01T10:15:00Z",
            content = buildJsonObject {
                put("html", "<p>电脑离线并发修改</p>")
                put("markdown", "电脑离线并发修改")
                put("embeds", buildJsonArray {})
            },
        )
        val r3 = vm.applyIncomingSyncNote(
            incomingNote = winV3,
            senderId = "dev-win-1",
            senderLabel = "润记 Windows",
            senderPlatform = "windows",
            incomingRev = 3,
            incomingContentHash = computeNoteContentHash(winV3),
            incomingBaseHash = h2,
        )
        assertEquals("conflict", r3.action)
        assertNotNull(r3.conflictCopy)
        assertTrue(r3.conflictCopy!!.title.contains("冲突副本"))
    }

    @Test
    fun backupExportRestoreAndRejectCorruptOrZipSlipWithoutWipingLiveVault() {
        val dir = File(tmpDir.root, "vault_bak")
        val vm = newVault(dir)
        vm.initVault(mode = "password", password = "BackupPass#1")
        val kept = vm.createNote(type = "text", title = "重要笔记")

        val bakFile = File(tmpDir.root, "backup.rnbak")
        val exportedCount = vm.exportBackup(bakFile)
        assertTrue(exportedCount >= 4)

        // Corrupt backup must throw VaultCorruptionException WITHOUT wiping live notes
        val badBak = File(tmpDir.root, "corrupt.rnbak").apply { writeBytes("not a zip".toByteArray()) }
        try {
            vm.restoreBackup(badBak)
            fail("Expected VaultCorruptionException")
        } catch (_: VaultCorruptionException) {
            // expected
        }
        assertEquals("重要笔记", vm.getNote(kept.id).title)

        // Zip-slip backup must throw VaultCorruptionException WITHOUT wiping live notes
        val slipBak = File(tmpDir.root, "slip.rnbak")
        ZipOutputStream(FileOutputStream(slipBak)).use { zos ->
            zos.putNextEntry(ZipEntry("vault.json"))
            zos.write("""{"vaultId":"v1","wrappedDek":{"nonce":"a","ciphertext":"b"}}""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("notes/../evil.rn"))
            zos.write("evil".toByteArray())
            zos.closeEntry()
        }
        try {
            vm.restoreBackup(slipBak)
            fail("Expected VaultCorruptionException for zip slip")
        } catch (_: VaultCorruptionException) {
            // expected
        }
        assertEquals("重要笔记", vm.getNote(kept.id).title)

        // Delete note, then restore valid backup -> note comes back after unlock
        vm.deleteNote(kept.id, permanent = true)
        val res = vm.restoreBackup(bakFile)
        assertTrue(res.needsUnlock)
        vm.unlock("BackupPass#1")
        assertEquals("重要笔记", vm.getNote(kept.id).title)
    }

    @Test
    fun defaultLocalModeNeverLocksAndRemovePasswordFlow() {
        assertEquals(0, AppConfig().idleLockMin)

        val dir = File(tmpDir.root, "vault_default_local")
        val vm = newVault(dir)
        val st0 = vm.initVault()
        assertTrue(st0.exists)
        assertTrue(st0.unlocked)
        assertEquals("local", st0.authMode)
        assertEquals(0, vm.getConfig().idleLockMin)

        val kept = vm.createNote(type = "text", title = "免密笔记")

        // Upgrade local -> password and set auto-lock
        val stPw = vm.setOrChangePassword("", "Pass#1234")
        assertEquals("password", stPw.authMode)
        vm.saveConfig { it.copy(idleLockMin = 15) }
        assertEquals(15, vm.getConfig().idleLockMin)

        // Wrong password must fail removePassword with VaultAuthException
        try {
            vm.removePassword("WrongPass!")
            fail("Expected VaultAuthException")
        } catch (_: VaultAuthException) {
            // expected
        }
        assertEquals("password", vm.status().authMode)

        // Correct password switches back to local mode and resets idleLockMin to 0
        val stRemoved = vm.removePassword("Pass#1234")
        assertEquals("local", stRemoved.authMode)
        assertTrue(stRemoved.unlocked)
        assertEquals(0, vm.getConfig().idleLockMin)

        // Re-opening fresh VaultManager unlocks without password and preserves notes
        val vm2 = newVault(dir)
        val stReopen = vm2.unlock("")
        assertTrue(stReopen.unlocked)
        assertEquals("local", stReopen.authMode)
        assertEquals(0, vm2.getConfig().idleLockMin)
        assertEquals("免密笔记", vm2.getNote(kept.id).title)
    }
}
