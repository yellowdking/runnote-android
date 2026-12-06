package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.links.NoteLinkGraphEngine
import com.yellowdking.runnote.core.links.NoteLinkRef
import com.yellowdking.runnote.core.lock.NotePrivacyLockEngine
import com.yellowdking.runnote.core.todo.TodoAggregator
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.ui.quick.RunNoteQuickWidgetProvider
import com.yellowdking.synctool.envelope.BlobDescriptor
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ReceivedBlob
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SenderInfo
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V420NotePrivacyLockTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 1_000, historyMinIntervalMs = 0L, appVersion = "4.2.0")

    private fun materializeReceivedParcel(
        stageDir: File,
        itemId: String,
        msgId: String,
        senderId: String,
        senderLabel: String,
        encoded: com.yellowdking.runnote.sync.EncodedNoteParcel,
    ): ReceivedParcel {
        stageDir.mkdirs()
        val receivedBlobs = encoded.parcelInput.blobs.mapIndexed { idx, blobInput ->
            val f = File(stageDir, "${itemId}_${blobInput.name}")
            f.writeBytes(blobInput.openStream().first.use { it.readBytes() })
            ReceivedBlob(
                descriptor = BlobDescriptor(
                    partId = idx + 1,
                    role = blobInput.role,
                    name = blobInput.name,
                    mime = blobInput.mime,
                    size = f.length(),
                    sha256 = "0".repeat(64),
                    key = "A".repeat(43),
                ),
                safeFile = f,
                safeName = blobInput.name,
            )
        }
        val manifest = Manifest(
            msgId = msgId,
            appId = RelayConfig.SYNCTOOL_APP_ID,
            schema = RelayConfig.SYNCTOOL_SCHEMA,
            createdAt = 1_765_100_000L,
            sender = SenderInfo(
                deviceId = senderId,
                label = senderLabel,
                platform = "windows",
            ),
            inlinePayload = encoded.parcelInput.inlinePayload,
            blobs = receivedBlobs.map { it.descriptor },
        )
        return ReceivedParcel(
            itemId = itemId,
            manifest = manifest,
            blobs = receivedBlobs,
        )
    }

    @Test
    fun deterministicRfc2898Utf8Pbkdf2VerifierVectorsAndCanonicalHashParity() {
        val fixedSalt = ByteArray(16) { it.toByte() }
        val expectedSaltB64 = "AAECAwQFBgcICQoLDA0ODw=="
        assertEquals(expectedSaltB64, Base64.getEncoder().encodeToString(fixedSalt))

        // 1. ASCII passcode golden vector matching Desktop Python hashlib.pbkdf2_hmac + hmac.new
        val asciiLock = NotePrivacyLockEngine.createNoteLockInfo(
            noteId = "note-vec-ascii-01",
            passcode = "Lock#4200",
            biometricAllowed = true,
            nowIso = "2026-12-06T18:00:00Z",
            saltBytes = fixedSalt,
            iterations = 120_000,
        )
        assertTrue(asciiLock.enabled)
        assertEquals(expectedSaltB64, asciiLock.salt)
        assertEquals(120_000, asciiLock.iterations)
        assertEquals("CUXyJhjGMCvd8SaePmCp377ROdRrYe3nNg5k039T+MM=", asciiLock.verifier)
        assertTrue(NotePrivacyLockEngine.verifyNotePasscode("note-vec-ascii-01", "Lock#4200", asciiLock))
        assertFalse(NotePrivacyLockEngine.verifyNotePasscode("note-vec-ascii-01", "Lock#4201", asciiLock))
        // Domain-bound to noteId: transplanting verifier to another noteId MUST fail
        assertFalse(NotePrivacyLockEngine.verifyNotePasscode("other-note-id", "Lock#4200", asciiLock))

        // 2. CJK + Emoji UTF-8 passcode golden vector matching Python 100% bit-for-bit
        val cjkEmojiPasscode = "润记口令🔑2026"
        val cjkDk = NotePrivacyLockEngine.pbkdf2HmacSha256(
            passwordUtf8 = cjkEmojiPasscode.toByteArray(Charsets.UTF_8),
            salt = fixedSalt,
            iterations = 120_000,
            dkLen = 32,
        )
        assertEquals(
            "121c2e9452d72963c34afcb8cd3ab029c3af9cc06eda08780505ad43efac93bb",
            cjkDk.joinToString("") { "%02x".format(it) },
        )
        val cjkLock = NotePrivacyLockEngine.createNoteLockInfo(
            noteId = "note-vec-cjk-02",
            passcode = cjkEmojiPasscode,
            biometricAllowed = true,
            nowIso = "2026-12-06T18:00:00Z",
            saltBytes = fixedSalt,
            iterations = 120_000,
        )
        assertEquals("yAMG86sLK+Tk4v+ug735ANSN9ftR+l+9onLV8uCU05I=", cjkLock.verifier)
        assertTrue(NotePrivacyLockEngine.verifyNotePasscode("note-vec-cjk-02", cjkEmojiPasscode, cjkLock))
        assertFalse(NotePrivacyLockEngine.verifyNotePasscode("note-vec-cjk-02", "润记口令🔑2027", cjkLock))

        // 3. Canonical contentHash includes normalized noteLock and matches Desktop Python SHA-256
        val lockedVecNote = Note(
            id = "note-vec-cjk-02",
            type = "text",
            title = "机密向量测试",
            tags = listOf("跨端", "机密"),
            content = buildJsonObject {
                put("html", "<p>正文</p>")
                put("markdown", "正文")
                put("embeds", buildJsonArray {})
            },
            noteLock = cjkLock,
        )
        assertEquals(
            "a5cfb6a574ec6648ed7ab72283ded43596e559b243f31616faa8ea1f31a7bdb6",
            computeNoteContentHash(lockedVecNote),
        )
        val unlockedVecNote = lockedVecNote.copy(noteLock = null)
        assertNotEquals(computeNoteContentHash(unlockedVecNote), computeNoteContentHash(lockedVecNote))

        // 4. Reject short or blank passcodes (< 4 chars)
        for (shortPw in listOf("", "123", "   ", "  a ")) {
            try {
                NotePrivacyLockEngine.createNoteLockInfo(noteId = "n1", passcode = shortPw)
                fail("Expected IllegalArgumentException for passcode '$shortPw'")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun setLockRelockPrivacyIsolationUnlockAndVaultLockLifecycle() {
        val vaultDir = File(tmpDir.root, "vault_v420_privacy")
        val vm = newVault(vaultDir)
        vm.initVault("password", "VaultRoot#420")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val targetNote = vm.createNote(
            type = "text",
            title = "公开项目总览",
            tags = listOf("架构"),
            content = buildJsonObject {
                put("markdown", "项目公开大纲")
                put("html", "<p>项目公开大纲</p>")
                put("embeds", buildJsonArray {})
            },
        )

        val bodySecret = "PRIVATE_BODY_ALPHA_9981"
        val ocrSecret = "PRIVATE_OCR_BETA_7742"
        val docxSecret = "PRIVATE_DOCX_GAMMA_5531"
        val voiceSecret = "PRIVATE_VOICE_DELTA_3319"
        val todoSecret = "绝密核心收购谈判任务"

        val (docxBytes, docxMime, _) = OfficeCodec.buildEditedBytes(
            docKind = "doc",
            fileName = "保密协议.docx",
            mime = OfficeCodec.DOCX_MIME,
            editableText = "机密条款 $docxSecret",
        )
        val (docxAid, _) = vm.saveAsset(docxBytes, docxMime)
        val docAtt = DocAttachmentData(
            id = "priv-doc-1",
            assetId = docxAid,
            fileName = "保密协议.docx",
            mime = docxMime,
            docKind = "doc",
            sizeBytes = docxBytes.size.toLong(),
        )
        val voiceClip = VoiceClipData(
            id = "priv-vc-1",
            title = "闭门录音",
            durationMs = 6_000L,
            transcript = "录音机密词 $voiceSecret",
        )

        val privateMd = buildString {
            appendLine("机密正文包含 $bodySecret 且关联 [[${targetNote.id}|公开项目总览]] 机密上下文行")
            appendLine("- [ ] $todoSecret @2026-12-20 09:00")
            appendLine("![文档](doc://priv-doc-1)")
            append("![语音](voice://priv-vc-1)")
        }
        val secretNote = vm.createNote(
            type = "text",
            title = "董事会纪要",
            tags = listOf("核心", "内参"),
            content = buildJsonObject {
                put("markdown", privateMd)
                put("html", markdownToHtml(privateMd))
                put("embeds", buildJsonArray {})
                put("docAttachments", buildJsonArray { add(encodeDocAttachmentJson(docAtt)) })
                put("voiceClips", buildJsonArray { add(encodeVoiceNoteContent(voiceClip, includeClipMeta = true)) })
            },
        )
        vm.updateNoteOcrText(secretNote.id, ocrSecret, append = false)

        // Also create a locked mindmap mounting targetNote on a private node label
        val secretDiagram = vm.createNote(
            type = "mindmap",
            title = "秘密战略导图",
            content = buildJsonObject {
                put("rootId", "node-secret-1")
                put(
                    "nodes",
                    buildJsonObject {
                        put(
                            "node-secret-1",
                            buildJsonObject {
                                put("id", "node-secret-1")
                                put("text", "未公开并购节点")
                            },
                        )
                    },
                )
                put(
                    "nodeLinks",
                    NoteLinkGraphEngine.encodeNodeLinksJson(
                        mapOf(
                            "node-secret-1" to listOf(
                                NoteLinkRef(noteId = targetNote.id, noteTitle = targetNote.title)
                            )
                        )
                    ),
                )
            },
        )

        // Before locking: secrets match in FTS, TodoAggregator, and Backlinks
        assertEquals(1, vm.searchNotes(bodySecret).size)
        assertEquals(1, TodoAggregator.extractAllTodosFromVault(vm).size)

        // Set lock on both private notes -> session starts unlocked for author, then relockNote locks them
        val lockedSummary = vm.setNoteLock(
            noteId = secretNote.id,
            passcode = "NotePass#88",
            biometricAllowed = true,
        )
        assertTrue(lockedSummary.noteLocked)
        assertTrue(lockedSummary.noteLockBiometric)
        assertEquals("已加锁", lockedSummary.excerpt)
        assertEquals("", lockedSummary.searchText)
        assertEquals("", lockedSummary.ocrText)
        assertFalse("Author session stays unlocked immediately after setNoteLock", vm.isNoteLockedEffective(secretNote.id))

        vm.setNoteLock(noteId = secretDiagram.id, passcode = "DiagPass#99", biometricAllowed = false)

        val relockedSummary = vm.relockNote(secretNote.id)
        vm.relockNote(secretDiagram.id)
        assertTrue(vm.isNoteLockedEffective(secretNote.id))
        assertTrue(vm.isNoteLockedEffective(secretDiagram.id))
        assertTrue(relockedSummary.noteLocked)
        assertEquals("已加锁", relockedSummary.excerpt)

        // Verify strict privacy isolation while locked:
        // (a) FTS: body, OCR, attachment, and voice terms MUST NOT match in any scope
        assertTrue(vm.searchNotes(bodySecret).isEmpty())
        assertTrue(vm.searchNotes(bodySecret, scope = "text").isEmpty())
        assertTrue(vm.searchNotes(ocrSecret).isEmpty())
        assertTrue(vm.searchNotes(ocrSecret, scope = "ocr").isEmpty())
        assertTrue(vm.searchNotes(docxSecret).isEmpty())
        assertTrue(vm.searchNotes(docxSecret, scope = "attachment").isEmpty())
        assertTrue(vm.searchNotes("保密协议").isEmpty())
        assertTrue(vm.searchNotes(voiceSecret).isEmpty())
        assertTrue(vm.searchNotes(voiceSecret, scope = "voice").isEmpty())
        assertEquals("", vm.getNoteOcrText(secretNote.id))

        // (b) FTS: title & tag searches DO match and force snippet == "已加锁"
        val titleHits = vm.searchNotes("董事会")
        assertEquals(1, titleHits.size)
        assertEquals(secretNote.id, titleHits[0].summary.id)
        assertEquals("已加锁", titleHits[0].snippet)

        val tagHits = vm.searchNotes("内参")
        assertEquals(1, tagHits.size)
        assertEquals(secretNote.id, tagHits[0].summary.id)
        assertEquals("已加锁", tagHits[0].snippet)

        // (c) TodoAggregator: locked note's todos are completely hidden & cannot be toggled
        assertTrue(TodoAggregator.extractAllTodosFromVault(vm).isEmpty())
        assertFalse(TodoAggregator.toggleTodoInVault(vm, secretNote.id, 0, true))

        // (d) NoteLinkGraphEngine: backlinks from locked notes mask snippet to "已加锁" & hide private node labels
        val relWhileLocked = NoteLinkGraphEngine.getRelationsForNote(vm, targetNote.id)
        assertEquals(2, relWhileLocked.backlinks.size)
        for (bl in relWhileLocked.backlinks) {
            assertEquals("已加锁", bl.snippet)
            assertFalse("Backlink must not leak private text", bl.snippet.contains("机密上下文行"))
            assertFalse("Backlink must not leak private node label", bl.viaNodeLabel.contains("未公开并购节点"))
        }

        // (e) Widget preview: locked summaries render "已加锁"
        assertEquals("已加锁", RunNoteQuickWidgetProvider.formatSummaryLabel(relockedSummary))
        assertEquals("公开项目总览", RunNoteQuickWidgetProvider.formatSummaryLabel(vm.listNotes().first { it.id == targetNote.id }))

        // (f) Duplicate while locked is blocked
        try {
            vm.duplicateNote(secretNote.id)
            fail("Expected VaultLockedException when duplicating a locked note")
        } catch (_: VaultLockedException) {
            // expected
        }

        // Unlock with wrong passcode throws VaultAuthException
        try {
            vm.unlockNoteWithPasscode(secretNote.id, "WrongPasscode!")
            fail("Expected VaultAuthException on wrong note passcode")
        } catch (e: VaultAuthException) {
            assertEquals("口令错误", e.message)
        }
        assertTrue(vm.isNoteLockedEffective(secretNote.id))

        // Unlock with right passcode restores session access, full FTS searchability, todos, and backlinks!
        val unlockedNote = vm.unlockNoteWithPasscode(secretNote.id, "NotePass#88")
        assertFalse(vm.isNoteLockedEffective(secretNote.id))
        assertTrue(unlockedNote.content["markdown"].toString().contains(bodySecret))
        assertEquals(1, vm.searchNotes(bodySecret).size)
        assertEquals(1, vm.searchNotes(ocrSecret, scope = "ocr").size)
        assertEquals(1, vm.searchNotes(docxSecret, scope = "attachment").size)
        assertEquals(1, vm.searchNotes(voiceSecret, scope = "voice").size)
        assertEquals(1, TodoAggregator.extractAllTodosFromVault(vm).size)
        assertEquals(todoSecret, TodoAggregator.extractAllTodosFromVault(vm).single().text)

        val relAfterUnlockOne = NoteLinkGraphEngine.getRelationsForNote(vm, targetNote.id)
        val wikiBacklink = relAfterUnlockOne.backlinks.first { it.sourceNoteId == secretNote.id }
        assertTrue(wikiBacklink.snippet.contains("机密上下文行"))
        val diagBacklink = relAfterUnlockOne.backlinks.first { it.sourceNoteId == secretDiagram.id }
        assertEquals("已加锁", diagBacklink.snippet)

        // Vault lock() clears RAM unlockedNoteIds; re-unlocking vault starts all locked notes in locked state!
        vm.lock()
        vm.unlock("VaultRoot#420")
        assertTrue("Note lock must re-engage after vault lock/unlock", vm.isNoteLockedEffective(secretNote.id))
        assertTrue(vm.searchNotes(bodySecret).isEmpty())
        assertTrue(TodoAggregator.extractAllTodosFromVault(vm).isEmpty())

        // Biometric unlock: allowed on secretNote (biometricAllowed = true), rejected on secretDiagram (biometricAllowed = false)
        try {
            vm.unlockNoteWithBiometrics(secretDiagram.id)
            fail("Expected VaultAuthException when biometricAllowed == false")
        } catch (_: VaultAuthException) {
            // expected
        }
        assertTrue(vm.isNoteLockedEffective(secretDiagram.id))

        vm.unlockNoteWithBiometrics(secretNote.id)
        assertFalse(vm.isNoteLockedEffective(secretNote.id))
        assertEquals(1, vm.searchNotes(bodySecret).size)

        // Change passcode requires valid currentPasscode when provided
        try {
            vm.setNoteLock(secretNote.id, passcode = "Rotated#9999", biometricAllowed = false, currentPasscode = "BadOld")
            fail("Expected VaultAuthException on wrong currentPasscode")
        } catch (_: VaultAuthException) {
            // expected
        }
        val rotatedSummary = vm.setNoteLock(
            noteId = secretNote.id,
            passcode = "Rotated#9999",
            biometricAllowed = false,
            currentPasscode = "NotePass#88",
        )
        assertTrue(rotatedSummary.noteLocked)
        assertFalse(rotatedSummary.noteLockBiometric)

        // Remove lock: wrong passcode fails, valid passcode removes lock and restores unmasked summary
        vm.relockNote(secretNote.id)
        try {
            vm.removeNoteLock(secretNote.id, passcode = "NotePass#88")
            fail("Old passcode must no longer remove lock")
        } catch (_: VaultAuthException) {
            // expected
        }
        val unlockedSummary = vm.removeNoteLock(secretNote.id, passcode = "Rotated#9999")
        assertFalse(unlockedSummary.noteLocked)
        assertNotEquals("已加锁", unlockedSummary.excerpt)
        assertNull(vm.getNote(secretNote.id).noteLock)
        assertFalse(vm.isNoteLockedEffective(secretNote.id))
        assertEquals(1, vm.searchNotes(bodySecret).size)

        vm.forceClearMemory()
    }

    @Test
    fun crossDeviceParcelSyncPreservesNoteLockStartsLockedOnReceiverAndSyncsLockChanges() {
        val senderId = "aaaa1111bbbb2222cccc3333dddd4444"
        val senderVault = newVault(File(tmpDir.root, "vault_v420_sender"))
        val receiverVault = newVault(File(tmpDir.root, "vault_v420_receiver"))
        senderVault.initVault("local", "")
        receiverVault.initVault("local", "")

        try {
            val crossPasscode = "跨端隐私口令#420"
            val crossSecret = "CROSS_DEVICE_SECRET_PAYLOAD_420"
            val note = senderVault.createNote(
                type = "text",
                title = "跨端加锁同步笔记",
                tags = listOf("同步"),
                content = buildJsonObject {
                    put("markdown", "机密内容：$crossSecret")
                    put("html", "<p>机密内容：$crossSecret</p>")
                    put("embeds", buildJsonArray {})
                },
            )
            senderVault.setNoteLock(note.id, passcode = crossPasscode, biometricAllowed = true)

            val stageDir = File(tmpDir.root, "sync_stage_v420")
            val encLocked = ParcelCodec.encodeNoteParcel(
                vault = senderVault,
                noteId = note.id,
                originDeviceId = senderId,
            )
            assertEquals("", encLocked.inlineMeta.ocrText)

            val recvParcel1 = materializeReceivedParcel(
                stageDir = stageDir,
                itemId = "it_lock_1",
                msgId = "00112233445566778899aabbccddeeff",
                senderId = senderId,
                senderLabel = "Windows 桌面端",
                encoded = encLocked,
            )
            val import1 = ParcelCodec.importReceivedParcel(receiverVault, recvParcel1)
            assertNotNull(import1)
            assertEquals("created", import1!!.action)
            assertTrue(import1.summary.noteLocked)
            assertEquals("已加锁", import1.summary.excerpt)

            // Receiver MUST start locked!
            assertTrue(receiverVault.isNoteLockedEffective(note.id))
            assertTrue(receiverVault.searchNotes(crossSecret).isEmpty())
            val titleSearchOnReceiver = receiverVault.searchNotes("跨端加锁")
            assertEquals(1, titleSearchOnReceiver.size)
            assertEquals("已加锁", titleSearchOnReceiver[0].snippet)

            // Local widget preview on receiver masks locked note title to "已加锁"
            val widgetPreview = QuickCaptureHelper.buildWidgetPreview(receiverVault, maxItems = 3)
            assertFalse(widgetPreview.isPasswordProtected)
            assertEquals("已加锁", widgetPreview.titles.first())

            // Receiver unlocks with the exact same CJK+ASCII passcode!
            try {
                receiverVault.unlockNoteWithPasscode(note.id, "错误口令")
                fail("Expected VaultAuthException on receiver")
            } catch (_: VaultAuthException) {
                // expected
            }
            val unlockedOnReceiver = receiverVault.unlockNoteWithPasscode(note.id, crossPasscode)
            assertFalse(receiverVault.isNoteLockedEffective(note.id))
            assertTrue(unlockedOnReceiver.content["markdown"].toString().contains(crossSecret))
            assertEquals(1, receiverVault.searchNotes(crossSecret).size)

            // Sender rotates passcode and syncs update -> Receiver re-locks automatically with new verifier!
            val newPasscode = "新跨端口令#2027"
            senderVault.setNoteLock(
                noteId = note.id,
                passcode = newPasscode,
                biometricAllowed = false,
                currentPasscode = crossPasscode,
            )
            val encRotated = ParcelCodec.encodeNoteParcel(
                vault = senderVault,
                noteId = note.id,
                originDeviceId = senderId,
            )
            val recvParcel2 = materializeReceivedParcel(
                stageDir = stageDir,
                itemId = "it_lock_2",
                msgId = "ffeeddccbbaa99887766554433221100",
                senderId = senderId,
                senderLabel = "Windows 桌面端",
                encoded = encRotated,
            )
            val import2 = ParcelCodec.importReceivedParcel(receiverVault, recvParcel2)
            assertNotNull(import2)
            assertEquals("updated", import2!!.action)
            assertTrue("Receiver must re-lock when verifier rotates via sync", receiverVault.isNoteLockedEffective(note.id))
            assertTrue(receiverVault.searchNotes(crossSecret).isEmpty())
            assertFalse(import2.summary.noteLockBiometric)
            receiverVault.unlockNoteWithPasscode(note.id, newPasscode)
            assertFalse(receiverVault.isNoteLockedEffective(note.id))

            // Sender removes lock and syncs -> Receiver clears lock cleanly!
            senderVault.removeNoteLock(note.id, passcode = newPasscode)
            val encUnlocked = ParcelCodec.encodeNoteParcel(
                vault = senderVault,
                noteId = note.id,
                originDeviceId = senderId,
            )
            val recvParcel3 = materializeReceivedParcel(
                stageDir = stageDir,
                itemId = "it_lock_3",
                msgId = "1234567890abcdef1234567890abcdef",
                senderId = senderId,
                senderLabel = "Windows 桌面端",
                encoded = encUnlocked,
            )
            val import3 = ParcelCodec.importReceivedParcel(receiverVault, recvParcel3)
            assertNotNull(import3)
            assertEquals("updated", import3!!.action)
            assertFalse(import3.summary.noteLocked)
            assertFalse(receiverVault.isNoteLockedEffective(note.id))
            assertNull(receiverVault.getNote(note.id).noteLock)
            assertEquals(1, receiverVault.searchNotes(crossSecret).size)
        } finally {
            senderVault.forceClearMemory()
            receiverVault.forceClearMemory()
        }
    }
}
