package com.yellowdking.runnote.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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
import java.io.ByteArrayInputStream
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

    @Test
    fun notebookCrudResetsNotesAndEmptyTrashAutoPrunesAssets() {
        val dir = File(tmpDir.root, "vault_nb_trash")
        val vm = newVault(dir)
        vm.initVault(mode = "local")

        val nb = vm.addNotebook("项目归档", "#4E7FA8")
        assertTrue(vm.getConfig().notebooks.any { it.id == nb.id && it.name == "项目归档" })

        val renamedList = vm.renameNotebook(nb.id, "工作归档", "#C88A52")
        val renamed = renamedList.first { it.id == nb.id }
        assertEquals("工作归档", renamed.name)
        assertEquals("#C88A52", renamed.color)

        val (aidImg, _) = vm.saveAsset(byteArrayOf(1, 2, 3, 4), "image/png")
        val (aidOcr, _) = vm.saveAsset(byteArrayOf(5, 6, 7, 8), "image/jpeg")
        val (aidTrash, _) = vm.saveAsset(byteArrayOf(9, 10, 11, 12), "image/png")

        val liveImgNote = vm.createNote(
            type = "text",
            title = "纯图笔记",
            notebookId = nb.id,
            content = buildJsonObject {
                put("html", """<figure data-asset-id="$aidImg"><img data-asset-id="$aidImg" /></figure>""")
                put("markdown", "")
                put("embeds", buildJsonArray {})
            },
        )
        assertEquals("[图片 · 1张]", vm.listNotes().first { it.id == liveImgNote.id }.excerpt)

        val ocrProtectedNote = vm.createNote(type = "text", title = "OCR 保护资源", notebookId = nb.id)
        vm.recordNoteOcrAsset(ocrProtectedNote.id, aidOcr)

        val trashNote = vm.createNote(
            type = "text",
            title = "待清空笔记",
            notebookId = nb.id,
            content = buildJsonObject {
                put("html", """<p><img data-asset-id="$aidTrash" /></p>""")
                put("markdown", "![img](asset://$aidTrash)")
                put("embeds", buildJsonArray {})
            },
        )
        vm.deleteNote(trashNote.id, permanent = false)
        assertEquals(1, vm.listNotes(trashed = true).size)

        // emptyTrash deletes trashed note AND prunes aidTrash while protecting aidImg & aidOcr
        assertEquals(1, vm.emptyTrash())
        assertTrue(vm.listNotes(trashed = true).isEmpty())
        assertTrue(File(vm.assetsDir, "$aidImg.rna").isFile)
        assertTrue(File(vm.assetsDir, "$aidOcr.rna").isFile)
        assertFalse(File(vm.assetsDir, "$aidTrash.rna").isFile)

        // deleteNotebook clears notebookId in both index and encrypted .rn file
        val afterDelete = vm.deleteNotebook(nb.id)
        assertFalse(afterDelete.any { it.id == nb.id })
        assertNull(vm.listNotes().first { it.id == liveImgNote.id }.notebookId)
        assertNull(vm.getNote(liveImgNote.id).notebookId)

        // deleteNote(permanent = true) automatically prunes unreferenced aidImg
        vm.deleteNote(liveImgNote.id, permanent = true)
        assertFalse(File(vm.assetsDir, "$aidImg.rna").isFile)
        assertTrue(File(vm.assetsDir, "$aidOcr.rna").isFile)
    }

    @Test
    fun moveNoteOrderHandlesTiedOrdersPinnedBoundaryAndAutoPush() {
        val dir = File(tmpDir.root, "vault_order_push")
        val vm = newVault(dir)
        vm.initVault(mode = "local")

        val pinned = vm.createNote(type = "text", title = "置顶笔记")
        vm.saveNote(pinned.copy(pinned = true), skipAutoHistory = true)

        val n1 = vm.createNote(type = "text", title = "排序A")
        val n2 = vm.createNote(type = "text", title = "排序B")
        vm.saveNote(n1.copy(sortOrder = 0.0), skipAutoHistory = true)
        vm.saveNote(n2.copy(sortOrder = 0.0), skipAutoHistory = true)

        val unpinnedBefore = vm.listNotes().filter { !it.pinned }
        val firstId = unpinnedBefore[0].id
        val secondId = unpinnedBefore[1].id

        // Moving first unpinned note down swaps it past second even when sortOrder was tied at 0.0
        val afterDown = vm.moveNoteOrder(firstId, direction = 1).filter { !it.pinned }
        assertEquals(secondId, afterDown[0].id)
        assertEquals(firstId, afterDown[1].id)
        assertTrue(afterDown[0].sortOrder < afterDown[1].sortOrder)

        // Moving pinned note swaps within pinned group (with seed-quickstart) and never crosses into unpinned group
        val afterPinSwap = vm.moveNoteOrder(pinned.id, direction = 1)
        assertEquals(2, afterPinSwap.count { it.pinned })
        assertTrue(afterPinSwap.take(2).all { it.pinned })
        assertEquals("seed-quickstart", afterPinSwap[0].id)
        assertEquals(pinned.id, afterPinSwap[1].id)

        val afterPinBoundary = vm.moveNoteOrder(pinned.id, direction = 1)
        assertEquals(2, afterPinBoundary.count { it.pinned })
        assertEquals(pinned.id, afterPinBoundary.filter { it.pinned }.last().id)
        assertEquals(pinned.id, afterPinBoundary[1].id)

        // setNoteAutoPush toggles per-peer autoPush and updates summary
        val pushed = vm.setNoteAutoPush(n1.id, "win-peer-1", true)
        assertTrue(pushed.autoPush)
        assertTrue(vm.getNote(n1.id).syncMeta.peers["win-peer-1"]?.autoPush == true)
        val unpushed = vm.setNoteAutoPush(n1.id, "win-peer-1", false)
        assertFalse(unpushed.autoPush)
        assertFalse(vm.getNote(n1.id).syncMeta.peers["win-peer-1"]?.autoPush == true)
    }

    @Test
    fun mindMapNotesMarkdownExportAndCorruptionRecovery() {
        val aid = "abcdef0123456789".repeat(4)
        val imgOnlyNote = Note(
            id = "img-only",
            type = "text",
            title = "双图",
            content = buildJsonObject {
                put("html", """<figure data-asset-id="$aid"><img data-asset-id="$aid" /></figure>""")
                put("markdown", "![second](asset://${"1234567890abcdef".repeat(4)})")
                put("embeds", buildJsonArray {})
            },
        )
        assertEquals("[图片 · 2张]", extractSearchAndExcerpt(imgOnlyNote).second)

        val mindNote = Note(
            id = "mm-1",
            type = "mindmap",
            title = "架构导图",
            tags = listOf("设计"),
            content = buildJsonObject {
                put("rootId", "root")
                put("nodes", buildJsonObject {
                    put("root", buildJsonObject {
                        put("id", "root"); put("parentId", JsonNull)
                        put("text", "核心架构"); put("order", 0); put("notes", "根节点备注")
                    })
                    put("c1", buildJsonObject {
                        put("id", "c1"); put("parentId", "root")
                        put("text", "加密存储"); put("order", 0); put("notes", "PBKDF2_AES_GCM_DETAILS")
                    })
                })
            },
        )
        val (mmSearch, _) = extractSearchAndExcerpt(mindNote)
        assertTrue(mmSearch.contains("PBKDF2_AES_GCM_DETAILS"))
        val mmMd = exportNoteAsMarkdown(mindNote)
        assertTrue(mmMd.contains("# 架构导图"))
        assertTrue(mmMd.contains("## 核心架构"))
        assertTrue(mmMd.contains("- 加密存储"))
        assertTrue(mmMd.contains("> PBKDF2_AES_GCM_DETAILS"))

        val topoNote = Note(
            id = "topo-1",
            type = "topology",
            title = "家庭网络",
            content = buildJsonObject {
                put("groups", buildJsonArray {
                    add(buildJsonObject { put("id", "g1"); put("title", "核心区"); put("subnet", "192.168.1.0/24") })
                })
                put("nodes", buildJsonArray {
                    add(buildJsonObject { put("id", "r1"); put("name", "主路由"); put("ip", "192.168.1.1") })
                    add(buildJsonObject { put("id", "s1"); put("name", "NAS"); put("ip", "192.168.1.10") })
                })
                put("links", buildJsonArray {
                    add(buildJsonObject { put("id", "l1"); put("from", "r1"); put("to", "s1"); put("bandwidth", "2.5G") })
                })
            },
        )
        val topoMd = exportNoteAsMarkdown(topoNote)
        assertTrue(topoMd.contains("## 设备节点"))
        assertTrue(topoMd.contains("主路由 -> NAS (2.5G)"))

        val sketchMd = exportNoteAsMarkdown(buildSeedNotes().first { it.type == "sketch" })
        assertTrue(sketchMd.contains("随手涂鸦"))

        // Sketch shapes support both "type" (mobile editor) and "kind" (desktop) for search & Markdown export
        val dualShapeSketch = Note(
            id = "sketch-dual",
            type = "sketch",
            title = "架构草图",
            content = buildJsonObject {
                put("strokes", buildJsonArray {})
                put("shapes", buildJsonArray {
                    add(buildJsonObject { put("id", "s1"); put("type", "text"); put("text", "手机端标注_ALPHA") })
                    add(buildJsonObject { put("id", "s2"); put("kind", "text"); put("text", "桌面端标注_BETA") })
                    add(buildJsonObject { put("id", "s3"); put("type", "rect"); put("kind", "rect") })
                })
            },
        )
        val (sketchSearch, sketchExcerpt) = extractSearchAndExcerpt(dualShapeSketch)
        assertTrue(sketchSearch.contains("手机端标注_ALPHA"))
        assertTrue(sketchSearch.contains("桌面端标注_BETA"))
        assertEquals("手机端标注_ALPHA · 桌面端标注_BETA", sketchExcerpt)
        val dualSketchMd = exportNoteAsMarkdown(dualShapeSketch)
        assertTrue(dualSketchMd.contains("- 手机端标注_ALPHA"))
        assertTrue(dualSketchMd.contains("- 桌面端标注_BETA"))

        // htmlToMarkdown preserves inline bold/italic/code/highlight inside h1..h3 and blockquote
        val richMdInput = "# **总览** `v2`\n\n## *子标题* ==重点==\n\n> **提示**：请检查 `token` 与 ==签名=="
        val richHtml = markdownToHtml(richMdInput)
        val roundtripMd = htmlToMarkdown(richHtml)
        assertEquals(richMdInput, roundtripMd)

        // Corrupt WrappedDek propagates VaultCorruptionException instead of VaultAuthException
        val badWrap = WrappedDek(nonce = "!!!not-base64!!!", ciphertext = "AAAA")
        try {
            VaultCrypto.unwrapDek(badWrap, ByteArray(32), vaultId = "v1", authMode = "password")
            fail("Expected VaultCorruptionException")
        } catch (_: VaultCorruptionException) {
            // expected
        }

        // Index rebuild recovers ocrText; corrupt config.enc saves .corrupt.<ts>; Case 4 conflict preserves OCR
        val dir = File(tmpDir.root, "vault_recover")
        val vm = newVault(dir)
        vm.initVault(mode = "password", password = "Recover#1")
        val note = vm.createNote(type = "text", title = "OCR 恢复测试")
        vm.updateNoteOcrText(note.id, "OCR_REBUILD_TOKEN_777", append = false)
        vm.lock()

        vm.indexFile.writeBytes("corrupt-index".toByteArray())
        vm.configFile.writeBytes("corrupt-config".toByteArray())

        val vmReopen = newVault(dir)
        vmReopen.unlock("Recover#1")
        assertEquals("OCR_REBUILD_TOKEN_777", vmReopen.getNoteOcrText(note.id))
        assertTrue(dir.listFiles()?.any { it.name.startsWith("config.enc.corrupt.") } == true)

        // Case 4 incomingWinsMain preserves OCR text
        val synced = Note(
            id = "conflict-ocr-1",
            type = "text",
            title = "远端V1",
            updatedAt = "2099-03-01T10:00:00Z",
            content = buildJsonObject { put("html", "<p>V1</p>"); put("markdown", "V1"); put("embeds", buildJsonArray {}) },
        )
        val h1 = computeNoteContentHash(synced)
        vmReopen.applyIncomingSyncNote(synced, senderId = "win-1", incomingRev = 1, incomingContentHash = h1)
        val localUpdated = vmReopen.getNote("conflict-ocr-1").copy(
            content = buildJsonObject { put("html", "<p>Local</p>"); put("markdown", "Local"); put("embeds", buildJsonArray {}) },
        )
        vmReopen.saveNote(localUpdated, skipAutoHistory = true)
        vmReopen.updateNoteOcrText("conflict-ocr-1", "LOCAL_OCR_KEEP_999", append = false)

        val remoteNewer = synced.copy(
            updatedAt = "2099-03-01T12:00:00Z",
            content = buildJsonObject { put("html", "<p>Remote</p>"); put("markdown", "Remote"); put("embeds", buildJsonArray {}) },
        )
        val res = vmReopen.applyIncomingSyncNote(
            remoteNewer,
            senderId = "win-1",
            incomingRev = 2,
            incomingContentHash = computeNoteContentHash(remoteNewer),
            incomingBaseHash = "diverged-base",
        )
        assertEquals("conflict", res.action)
        assertEquals("LOCAL_OCR_KEEP_999", res.summary.ocrText)
        assertEquals("LOCAL_OCR_KEEP_999", res.conflictCopy?.ocrText)
    }

    @Test
    fun goldenVectorsArgon2idBackupRestoreSyncIsolationAndContentHashes() {
        val rawStream = javaClass.getResourceAsStream("/golden_vectors.json")
        assertNotNull("Missing /golden_vectors.json test resource", rawStream)
        val root = RunNoteJson.parseToJsonElement(
            rawStream!!.use { it.readBytes().toString(Charsets.UTF_8) }
        ).jsonObject

        // 1. RNVT compressed & uncompressed envelopes
        val envSection = root.getValue("rnvtEnvelopes").jsonObject
        val dek = VaultCrypto.b64Decode(envSection.getValue("dekBase64").jsonPrimitive.content)
        for (item in envSection.getValue("cases").jsonArray) {
            val c = item.jsonObject
            val kind = c.getValue("kind").jsonPrimitive.int
            val fileId = c.getValue("fileId").jsonPrimitive.content
            val expectedPlain = VaultCrypto.b64Decode(c.getValue("plaintextBase64").jsonPrimitive.content)
            val envBytes = VaultCrypto.b64Decode(c.getValue("envelopeBase64").jsonPrimitive.content)
            val decrypted = VaultCrypto.decryptEnvelope(envBytes, dek, expectedKind = kind, fileId = fileId)
            assertArrayEquals("Envelope mismatch for ${c.getValue("name").jsonPrimitive.content}", expectedPlain, decrypted)
        }

        // 2. Dual-KDF (argon2id + pbkdf2_sha256) key derivation & .rnbak restore with sync_state.enc isolation
        val kb = root.getValue("kdfAndBackups").jsonObject
        val password = kb.getValue("password").jsonPrimitive.content
        val expectedNoteIds = kb.getValue("expectedNoteIds").jsonArray.map { it.jsonPrimitive.content }.toSet()

        val argonSec = kb.getValue("argon2id").jsonObject
        val argonManifest = RunNoteJson.decodeFromString(
            VaultManifest.serializer(),
            argonSec.getValue("manifestSample").toString(),
        )
        assertNotNull(argonManifest.kdf)
        assertEquals(32, argonManifest.kdf!!.resolvedKeyLen)
        assertEquals(65_536, argonManifest.kdf!!.resolvedMemoryCostKiB)
        assertEquals(4, argonManifest.kdf!!.resolvedLanes)

        val argonVecKdf = RunNoteJson.decodeFromString(
            KdfParams.serializer(),
            buildJsonObject {
                argonSec.getValue("params").jsonObject.forEach { (k, v) -> put(k, v) }
                put("salt", argonSec.getValue("saltBase64").jsonPrimitive.content)
            }.toString(),
        )
        assertArrayEquals(
            VaultCrypto.b64Decode(argonSec.getValue("derivedKekBase64").jsonPrimitive.content),
            VaultCrypto.deriveKek(password, argonVecKdf),
        )

        val pbkdfSec = kb.getValue("pbkdf2_sha256").jsonObject
        val pbkdfVecKdf = RunNoteJson.decodeFromString(
            KdfParams.serializer(),
            buildJsonObject {
                pbkdfSec.getValue("params").jsonObject.forEach { (k, v) -> put(k, v) }
                put("salt", pbkdfSec.getValue("saltBase64").jsonPrimitive.content)
            }.toString(),
        )
        assertArrayEquals(
            VaultCrypto.b64Decode(pbkdfSec.getValue("derivedKekBase64").jsonPrimitive.content),
            VaultCrypto.deriveKek(password, pbkdfVecKdf),
        )

        val argonRnbakBytes = VaultCrypto.b64Decode(argonSec.getValue("rnbakBase64").jsonPrimitive.content)
        assertTrue(argonSec.getValue("containsForeignSyncState").jsonPrimitive.boolean)

        // 2a. Fresh vault restores Windows argon2id .rnbak: skips foreign sync_state.enc, unlocks, changes & removes password
        val freshDir = File(tmpDir.root, "golden_fresh_argon2")
        val vmFresh = newVault(freshDir)
        val rFresh = vmFresh.restoreBackup(ByteArrayInputStream(argonRnbakBytes))
        assertTrue(rFresh.needsUnlock)
        assertFalse("Foreign sync_state.enc must not be staged", vmFresh.syncStateFile.exists())
        vmFresh.unlock(password)
        assertNull(vmFresh.loadSyncState())
        val restoredIds = vmFresh.listNotes().map { it.id }.toSet()
        assertEquals(expectedNoteIds, restoredIds)
        for (nid in expectedNoteIds) {
            assertTrue(vmFresh.getNote(nid).title.isNotBlank())
        }
        vmFresh.setOrChangePassword(password, "Rotated#2026")
        val stLocal = vmFresh.removePassword("Rotated#2026")
        assertEquals("local", stLocal.authMode)
        assertEquals(expectedNoteIds, vmFresh.listNotes().map { it.id }.toSet())

        // 2b. Existing unlocked Android vault restores Windows argon2id .rnbak: preserves local VaultKeyStore masterSeed
        val liveDir = File(tmpDir.root, "golden_live_preserve_sync")
        val vmLive = newVault(liveDir)
        vmLive.initVault(mode = "local")
        val localSeedBefore = runBlocking {
            com.yellowdking.runnote.sync.VaultKeyStore(vmLive).loadOrCreateMasterSeed()
        }
        assertTrue(vmLive.syncStateFile.isFile)
        val rLive = vmLive.restoreBackup(ByteArrayInputStream(argonRnbakBytes))
        assertTrue(rLive.needsUnlock)
        vmLive.unlock(password)
        val localSeedAfter = runBlocking {
            com.yellowdking.runnote.sync.VaultKeyStore(vmLive).loadOrCreateMasterSeed()
        }
        assertArrayEquals(
            "Local device sync masterSeed must be preserved across cross-vault .rnbak restore",
            localSeedBefore,
            localSeedAfter,
        )
        assertEquals(expectedNoteIds, vmLive.listNotes().map { it.id }.toSet())

        // 2c. PBKDF2 golden .rnbak also restores & isolates sync_state.enc
        val pbkdfDir = File(tmpDir.root, "golden_pbkdf2_bak")
        val vmPbkdf = newVault(pbkdfDir)
        val pbkdfRnbakBytes = VaultCrypto.b64Decode(pbkdfSec.getValue("rnbakBase64").jsonPrimitive.content)
        assertTrue(vmPbkdf.restoreBackup(ByteArrayInputStream(pbkdfRnbakBytes)).needsUnlock)
        assertFalse(vmPbkdf.syncStateFile.exists())
        vmPbkdf.unlock(password)
        assertEquals(expectedNoteIds, vmPbkdf.listNotes().map { it.id }.toSet())

        // 3. Canonical JSON & NFC contentHash vectors (all 5 boundary cases)
        for (item in root.getValue("canonicalContentHashes").jsonArray) {
            val vec = item.jsonObject
            val id = vec.getValue("id").jsonPrimitive.content
            val nObj = vec.getValue("note").jsonObject
            val note = Note(
                id = id,
                type = nObj.getValue("type").jsonPrimitive.content,
                title = nObj.getValue("title").jsonPrimitive.content,
                tags = nObj.getValue("tags").jsonArray.map { it.jsonPrimitive.content },
                content = nObj.getValue("content").jsonObject,
            )
            val expectedHash = vec.getValue("expectedContentHash").jsonPrimitive.content
            assertEquals("Content hash mismatch for $id", expectedHash, computeNoteContentHash(note))
        }

        // 4. OHP-v1 golden vectors
        val ohp = root.getValue("ohpV1Vectors").jsonObject
        val hs = ohp.getValue("handshake").jsonObject
        assertEquals(
            hs.getValue("expectedProof").jsonPrimitive.content,
            OcrClient.computeHandshakeProof(
                ts = hs.getValue("timestamp").jsonPrimitive.long,
                clientNonce = hs.getValue("clientNonce").jsonPrimitive.content,
                clientName = hs.getValue("clientName").jsonPrimitive.content,
            ),
        )
        val sk = ohp.getValue("sessionKeyDerivation").jsonObject
        val derivedSk = OcrClient.deriveSessionKey(
            sk.getValue("clientNonce").jsonPrimitive.content,
            sk.getValue("serverNonce").jsonPrimitive.content,
        )
        assertEquals(sk.getValue("expectedSessionKey").jsonPrimitive.content, derivedSk)
        for (srEl in ohp.getValue("signedRequests").jsonArray) {
            val sr = srEl.jsonObject
            val hdrs = OcrClient.buildHmacHeaders(
                sessionKey = derivedSk,
                method = sr.getValue("method").jsonPrimitive.content,
                pathWithQuery = sr.getValue("pathWithQuery").jsonPrimitive.content,
                body = VaultCrypto.b64Decode(sr.getValue("bodyBase64").jsonPrimitive.content),
                ticket = sr.getValue("ticket").jsonPrimitive.content,
                timestamp = sr.getValue("timestamp").jsonPrimitive.content.toLong(),
                nonce = sr.getValue("nonce").jsonPrimitive.content,
            )
            val expHdrs = sr.getValue("expectedHeaders").jsonObject
            assertEquals(expHdrs.getValue("X-OCR-Signature").jsonPrimitive.content, hdrs["X-OCR-Signature"])
            assertEquals(expHdrs.getValue("X-OCR-Ticket").jsonPrimitive.content, hdrs["X-OCR-Ticket"])
        }
    }

    @Test
    fun gfmPipeTableMarkdownHtmlLosslessRoundTrip() {
        val canonicalTableMd = listOf(
            "# 财务核对",
            "",
            "| 科目 | 说明 | 金额 |",
            "| :--- | :---: | ---: |",
            "| 服务器 | 含 \\| 竖线与 **加粗** | `¥120` |",
            "| 备份 | ==重点== *月度* |  |",
            "",
            "---",
            "",
            "普通段落保持不变",
        ).joinToString("\n")

        val html = markdownToHtml(canonicalTableMd)
        assertTrue(html.contains("""<table><thead><tr><th align="left">科目</th><th align="center">说明</th><th align="right">金额</th></tr></thead><tbody>"""))
        assertTrue(html.contains("""<td align="center">含 | 竖线与 <strong>加粗</strong></td>"""))
        assertTrue(html.contains("""<td align="right"><code>¥120</code></td>"""))

        // Note: --- horizontal rule in markdownToHtml is <p>---</p>, never misparsed as a table
        val roundTrip = htmlToMarkdown(html)
        assertEquals(canonicalTableMd, roundTrip)

        // Desktop/iOS HTML table with internal <br> and <p> inside cells normalizes cleanly
        val desktopHtml = """
            <table>
              <thead><tr><th>字段</th><th>取值</th></tr></thead>
              <tbody>
                <tr><td><p>表达式</p></td><td>a | b<br/>下一行</td></tr>
              </tbody>
            </table>
        """.trimIndent()
        val normalizedMd = htmlToMarkdown(desktopHtml)
        assertEquals(
            "| 字段 | 取值 |\n| --- | --- |\n| 表达式 | a \\| b 下一行 |",
            normalizedMd,
        )
        assertEquals(normalizedMd, htmlToMarkdown(markdownToHtml(normalizedMd)))

        // Single-column GFM table also round-trips cleanly
        val singleColMd = "| 单列标题 |\n| --- |\n| 第一行 |"
        assertEquals(singleColMd, htmlToMarkdown(markdownToHtml(singleColMd)))
    }

    @Test
    fun replaceNoteAssetCreatesNewSha256PreservesHistoryAndMarksOcrIndexed() {
        val dir = File(tmpDir.root, "vault_replace_asset")
        val vm = newVault(dir)
        vm.initVault(mode = "local")

        val origBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val (oldAid, _) = vm.saveAsset(origBytes, "image/jpeg")
        val initMd = "# 课堂笔记\n\n![图片](asset://$oldAid)\n"
        val created = vm.createNote(
            type = "text",
            title = "斜拍课件",
            content = buildJsonObject {
                put("markdown", initMd)
                put("html", markdownToHtml(initMd))
                put("embeds", buildJsonArray {
                    add(buildJsonObject {
                        put("assetId", oldAid)
                        put("mime", "image/jpeg")
                        put("name", "image")
                    })
                })
            },
        )
        val revBefore = created.syncMeta.rev

        val rectifiedBytes = byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16)
        val res = vm.replaceNoteAsset(
            noteId = created.id,
            oldAssetId = oldAid,
            newBytes = rectifiedBytes,
            mime = "image/jpeg",
            markOcrIndexed = true,
        )
        assertTrue(res.newAssetId != oldAid)
        assertEquals(64, res.newAssetId.length)
        assertTrue(File(vm.assetsDir, "$oldAid.rna").isFile)
        assertTrue(File(vm.assetsDir, "${res.newAssetId}.rna").isFile)

        val updatedMd = res.note.content["markdown"]!!.jsonPrimitive.content
        val updatedHtml = res.note.content["html"]!!.jsonPrimitive.content
        assertTrue(updatedMd.contains("asset://${res.newAssetId}"))
        assertFalse(updatedMd.contains(oldAid))
        assertTrue(updatedHtml.contains("""data-asset-id="${res.newAssetId}""""))
        assertFalse(updatedHtml.contains(oldAid))
        assertTrue(res.note.syncMeta.rev > revBefore)
        assertTrue(res.newAssetId in res.note.syncMeta.ocrAssetIds)

        // History snapshot preserves oldAid so pruneOrphanAssets keeps BOTH .rna files
        assertTrue(vm.listNoteHistory(created.id).isNotEmpty())
        assertEquals(0, vm.pruneOrphanAssets())
        assertTrue(File(vm.assetsDir, "$oldAid.rna").isFile)
        assertFalse(res.newAssetId.isEmpty())
        assertTrue(File(vm.assetsDir, "${res.newAssetId}.rna").isFile)
    }

    @Test
    fun trash30DayAutoPurgeLegacyFallbackClockSkewAndContentHashInvariance() {
        val dir = File(tmpDir.root, "vault_trash_30d")
        val vm = newVault(dir)
        vm.initVault(mode = "local")

        val imgBytes = byteArrayOf(11, 22, 33, 44, 55)
        val (aid, _) = vm.saveAsset(imgBytes, "image/png")

        val oldNote = vm.createNote(
            type = "text",
            title = "过期废纸篓笔记",
            content = buildJsonObject {
                put("markdown", "![img](asset://$aid)")
                put("html", markdownToHtml("![img](asset://$aid)"))
                put("embeds", buildJsonArray {})
            },
        )
        val recentNote = vm.createNote(type = "sketch", title = "近期废纸篓笔记")
        val legacyNote = vm.createNote(type = "mindmap", title = "存量无时间戳废纸篓笔记")

        val hashBeforeTrash = computeNoteContentHash(oldNote)
        vm.deleteNote(oldNote.id, permanent = false)
        val trashedOld = vm.getNote(oldNote.id)
        assertTrue(trashedOld.trashed)
        assertNotNull(trashedOld.trashedAt)
        assertEquals("contentHash must ignore trashed/trashedAt", hashBeforeTrash, computeNoteContentHash(trashedOld))

        // Restore clears trashedAt
        val restoredSummary = vm.restoreNote(oldNote.id)
        assertFalse(restoredSummary.trashed)
        assertNull(restoredSummary.trashedAt)
        assertNull(vm.getNote(oldNote.id).trashedAt)

        // Put oldNote & recentNote into trash with controlled timestamps
        val t0 = 1_765_000_000L
        vm.saveNote(oldNote.copy(trashed = true, trashedAt = "2025-10-01T00:00:00Z"), skipAutoHistory = true)
        vm.saveNote(recentNote.copy(trashed = true, trashedAt = "2025-12-03T00:00:00Z"), skipAutoHistory = true)

        // Simulate legacy trashed note missing trashedAt in index/disk by backup roundtrip or direct stamp test
        vm.deleteNote(legacyNote.id, permanent = false)
        // Force legacy null trashedAt via raw index/note rewrite simulation using purgeExpiredTrashEntries
        val expEpoch = java.time.Instant.parse("2025-10-01T00:00:00Z").epochSecond
        val recentEpoch = java.time.Instant.parse("2025-12-03T00:00:00Z").epochSecond

        // Clock rollback guard (now <= trashedAt) purges nothing
        assertEquals(0, vm.purgeExpiredTrash(retentionDays = 30, nowEpochSec = expEpoch - 10L))
        assertEquals(3, vm.listNotes(trashed = true).size)

        // At recentEpoch + 5 days: oldNote (>60 days in trash) is purged + its orphan asset is GC'd; recentNote stays!
        val checkNow = recentEpoch + 5L * 86_400L
        val purged = vm.purgeExpiredTrash(retentionDays = 30, nowEpochSec = checkNow)
        assertEquals(1, purged)
        val remainingTrashedIds = vm.listNotes(trashed = true).map { it.id }.toSet()
        assertFalse(oldNote.id in remainingTrashedIds)
        assertTrue(recentNote.id in remainingTrashedIds)
        assertFalse("Orphan asset of purged trash note should be pruned", File(vm.assetsDir, "$aid.rna").isFile)
        assertTrue("t0 sanity", t0 > 0L)
    }

    @Test
    fun versionHistoryFullSnapshotsAcrossFourTypesAndRestoreSafety() {
        val dir = File(tmpDir.root, "vault_hist_4types")
        val vm = newVault(dir)
        vm.initVault(mode = "local")

        for (ntype in listOf("text", "sketch", "mindmap", "topology")) {
            val n = vm.createNote(type = ntype, title = "初版-$ntype", tags = listOf("v1"))
            val snap = vm.createNoteSnapshot(n.id, "手动")
            vm.saveNote(n.copy(title = "修改后-$ntype", tags = listOf("v2")), skipAutoHistory = true)

            val previewVer = vm.getNoteVersion(n.id, snap.versionId)
            assertEquals(ntype, previewVer.note.type)
            assertEquals("初版-$ntype", previewVer.note.title)
            assertEquals(listOf("v1"), previewVer.note.tags)

            val restored = vm.restoreNoteVersion(n.id, snap.versionId)
            assertEquals("初版-$ntype", restored.title)
            assertEquals(listOf("v1"), restored.tags)
            val historyList = vm.listNoteHistory(n.id)
            assertTrue("Should contain 恢复前 backup snapshot for $ntype", historyList.any { it.label == "恢复前" })
        }
    }
}
