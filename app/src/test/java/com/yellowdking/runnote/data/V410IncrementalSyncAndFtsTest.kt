package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.search.FtsSearchEngine
import com.yellowdking.runnote.sync.MAX_KNOWN_ASSETS_PER_PEER
import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.VaultKeyStore
import com.yellowdking.synctool.envelope.BlobDescriptor
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ReceivedBlob
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SenderInfo
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V410IncrementalSyncAndFtsTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(dir: File): VaultManager =
        VaultManager(dataDir = dir, kdfIterations = 1_000, historyMinIntervalMs = 0L, appVersion = "4.1.0")

    private fun buildMinimalSearchablePdf(text: String): ByteArray {
        val streamBody = "BT /F1 12 Tf 72 720 Td (${text.replace("(", "\\(").replace(")", "\\)")}) Tj ET"
        val pdf = """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /Contents 4 0 R >> endobj
            4 0 obj << /Length ${streamBody.length} >>
            stream
            $streamBody
            endstream
            endobj
            %%EOF
        """.trimIndent()
        return pdf.toByteArray(StandardCharsets.ISO_8859_1)
    }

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
            createdAt = 1_765_000_000L,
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
    fun cjkTokenizationWeightedRankingDeepAttachmentIndexingAndScopes() {
        val tokens = FtsSearchEngine.tokenizeForFts("量子拓扑 Gateway2026 東京")
        assertTrue("量" in tokens)
        assertTrue("子" in tokens)
        assertTrue("量子" in tokens)
        assertTrue("子拓" in tokens)
        assertTrue("拓扑" in tokens)
        assertTrue("gateway2026" in tokens)
        assertTrue("東" in tokens)
        assertTrue("東京" in tokens)

        val vm = newVault(File(tmpDir.root, "vault_v410_fts"))
        vm.initVault("local", "")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val sharedTerm = "星河矩阵"

        // 1. Body match (weight 2)
        val bodyNote = vm.createNote(
            type = "text",
            title = "普通正文记录",
            content = buildJsonObject {
                put("markdown", "前面若干描述文字，核心采用${sharedTerm}架构支撑高并发调度。")
                put("html", markdownToHtml("前面若干描述文字，核心采用${sharedTerm}架构支撑高并发调度。"))
                put("embeds", buildJsonArray {})
            },
        )

        // 2. OCR match (weight 2)
        val imgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 9, 8, 7, 6)
        val (imgAid, _) = vm.saveAsset(imgBytes, "image/png")
        val ocrNote = vm.createNote(
            type = "text",
            title = "白板拍照",
            content = buildJsonObject {
                put("markdown", "![白板](asset://$imgAid)")
                put("html", markdownToHtml("![白板](asset://$imgAid)"))
                put("embeds", buildJsonArray {})
            },
        )
        vm.updateNoteOcrText(ocrNote.id, "扫描结果包含 ${sharedTerm} 与 OCR-ONLY-8821", append = false)

        // 3. Embedded .docx + .xlsx + .pdf deep attachment match (weight 3)
        val (docxBytes, docxMime, _) = OfficeCodec.buildEditedBytes(
            docKind = "doc",
            fileName = "技术白皮书.docx",
            mime = OfficeCodec.DOCX_MIME,
            editableText = "# 第一章\n\n深入剖析${sharedTerm}共识机制与 DOCX_DEEP_CLAUSE_2026。",
        )
        val (docxAid, _) = vm.saveAsset(docxBytes, docxMime)
        val docxAtt = DocAttachmentData(
            id = "doc-1",
            assetId = docxAid,
            fileName = "技术白皮书.docx",
            mime = docxMime,
            docKind = "doc",
            sizeBytes = docxBytes.size.toLong(),
        )

        val xlsxBytes = OfficeCodec.buildXlsxBytes(
            listOf(OfficeSheetData("预算表", listOf(listOf("科目", "编码"), listOf("云节点", "XLSX_BUDGET_7711"))))
        )
        val (xlsxAid, _) = vm.saveAsset(xlsxBytes, OfficeCodec.XLSX_MIME)
        val xlsxAtt = DocAttachmentData(
            id = "doc-2",
            assetId = xlsxAid,
            fileName = "年度预算.xlsx",
            mime = OfficeCodec.XLSX_MIME,
            docKind = "sheet",
            sizeBytes = xlsxBytes.size.toLong(),
        )

        val pdfBytes = buildMinimalSearchablePdf("PDF_STREAM_TOKEN_9090 Architecture")
        val (pdfAid, _) = vm.saveAsset(pdfBytes, OfficeCodec.PDF_MIME)
        val pdfAtt = DocAttachmentData(
            id = "doc-3",
            assetId = pdfAid,
            fileName = "规范附录.pdf",
            mime = OfficeCodec.PDF_MIME,
            docKind = "pdf",
            docType = "pdf",
            pageCount = 1,
            sizeBytes = pdfBytes.size.toLong(),
        )

        val attachNote = vm.createNote(
            type = "text",
            title = "归档资料包",
            content = buildJsonObject {
                put("markdown", "![文档](doc://doc-1)\n\n![表格](doc://doc-2)\n\n![附录](doc://doc-3)")
                put("html", "")
                put("embeds", buildJsonArray {})
                put(
                    "docAttachments",
                    buildJsonArray {
                        add(encodeDocAttachmentJson(docxAtt))
                        add(encodeDocAttachmentJson(xlsxAtt))
                        add(encodeDocAttachmentJson(pdfAtt))
                    },
                )
            },
        )
        assertTrue("Encrypted doc_text_cache.enc must exist", vm.docTextCacheFile.isFile)

        // 4. Voice transcript & marker match (weight 3)
        val audioBytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70)
        val (audioAid, _) = vm.saveAsset(audioBytes, "audio/mp4")
        val voiceData = VoiceClipData(
            id = "voice",
            title = "架构评审录音",
            segments = listOf(VoiceSegment(assetId = audioAid, mime = "audio/mp4", durationMs = 12_000L)),
            durationMs = 12_000L,
            transcript = "今天评审${sharedTerm}同步管线",
            summaryNote = "语音纪要备注 VOICE_SUMMARY_3310",
            annotations = listOf(
                VoiceAnnotation(id = "m1", timestampMs = 5_000L, text = "重点标记下周灰度里程碑"),
            ),
        )
        val voiceNote = vm.createNote(
            type = "voice",
            title = "评审录音纪要",
            content = encodeVoiceNoteContent(voiceData),
        )

        // 5. Tag match (weight 5)
        val tagNote = vm.createNote(
            type = "text",
            title = "标签归类笔记",
            tags = listOf(sharedTerm, "核心"),
            content = buildJsonObject {
                put("markdown", "仅标签包含关键词")
                put("html", "<p>仅标签包含关键词</p>")
                put("embeds", buildJsonArray {})
            },
        )

        // 6. Title match (weight 10)
        val titleNote = vm.createNote(
            type = "text",
            title = "${sharedTerm}总体设计",
            content = buildJsonObject {
                put("markdown", "标题权重最高验证")
                put("html", "<p>标题权重最高验证</p>")
                put("embeds", buildJsonArray {})
            },
        )

        // Ranked search across all 6 weighted fields
        val allHits = vm.searchNotes(sharedTerm)
        assertEquals(6, allHits.size)
        assertEquals(titleNote.id, allHits[0].summary.id)
        assertEquals("title", allHits[0].matchSource)
        assertEquals(tagNote.id, allHits[1].summary.id)
        assertEquals("tag", allHits[1].matchSource)

        val midTwoIds = setOf(allHits[2].summary.id, allHits[3].summary.id)
        assertEquals(setOf(attachNote.id, voiceNote.id), midTwoIds)
        val lowTwoIds = setOf(allHits[4].summary.id, allHits[5].summary.id)
        assertEquals(setOf(bodyNote.id, ocrNote.id), lowTwoIds)

        val attachHit = allHits.first { it.summary.id == attachNote.id }
        assertEquals("attachment", attachHit.matchSource)
        assertTrue(attachHit.snippet.contains(sharedTerm))

        val voiceHit = allHits.first { it.summary.id == voiceNote.id }
        assertEquals("voice", voiceHit.matchSource)
        assertTrue(voiceHit.snippet.contains(sharedTerm))

        val ocrHit = allHits.first { it.summary.id == ocrNote.id }
        assertEquals("ocr", ocrHit.matchSource)
        assertTrue(ocrHit.snippet.contains(sharedTerm))

        // Deep attachment formats (.docx / .xlsx / .pdf) + scope isolation
        val docxScopeHits = vm.searchNotes("DOCX_DEEP_CLAUSE_2026", scope = "attachment")
        assertEquals(1, docxScopeHits.size)
        assertEquals(attachNote.id, docxScopeHits[0].summary.id)
        assertEquals("attachment", docxScopeHits[0].matchSource)
        assertEquals(0, vm.searchNotes("DOCX_DEEP_CLAUSE_2026", scope = "voice").size)
        assertEquals(0, vm.searchNotes("DOCX_DEEP_CLAUSE_2026", scope = "ocr").size)
        assertEquals(0, vm.searchNotes("DOCX_DEEP_CLAUSE_2026", scope = "text").size)

        assertEquals(1, vm.searchNotes("XLSX_BUDGET_7711", scope = "attachment").size)
        assertEquals(1, vm.searchNotes("PDF_STREAM_TOKEN_9090", scope = "attachment").size)

        // Voice marker & summaryNote search + scope isolation
        val markerHits = vm.searchNotes("灰度里程碑", scope = "voice")
        assertEquals(1, markerHits.size)
        assertEquals(voiceNote.id, markerHits[0].summary.id)
        assertEquals("voice", markerHits[0].matchSource)
        assertEquals(1, vm.searchNotes("VOICE_SUMMARY_3310", scope = "voice").size)
        assertEquals(0, vm.searchNotes("灰度里程碑", scope = "attachment").size)

        // OCR scope isolation
        val ocrOnlyHits = vm.searchNotes("OCR-ONLY-8821", scope = "ocr")
        assertEquals(1, ocrOnlyHits.size)
        assertEquals(ocrNote.id, ocrOnlyHits[0].summary.id)
        assertEquals("ocr", ocrOnlyHits[0].matchSource)
        assertEquals(0, vm.searchNotes("OCR-ONLY-8821", scope = "text").size)

        // Single-char CJK unigram search works
        assertTrue(vm.searchNotes("量").isEmpty())
        assertTrue(vm.searchNotes("星").size >= 6)

        vm.forceClearMemory()
    }

    @Test
    fun passwordModeZeroPlaintextAndZeroSqliteFilesOnDiskAfterIndexSearchAndLock() {
        val dataDir = File(tmpDir.root, "vault_v410_zero_plaintext")
        val vm = newVault(dataDir)
        vm.initVault("password", "ZeroPlain#410")

        val bodySecret = "TOP_SECRET_BODY_SENTINEL_41099"
        val docxSecret = "TOP_SECRET_DOCX_SENTINEL_88721"
        val voiceSecret = "TOP_SECRET_VOICE_MARKER_66532"
        val ocrSecret = "TOP_SECRET_OCR_SCAN_55419"

        val (docxBytes, docxMime, _) = OfficeCodec.buildEditedBytes(
            docKind = "doc",
            fileName = "绝密合同.docx",
            mime = OfficeCodec.DOCX_MIME,
            editableText = "本协议保密代号为 $docxSecret，严禁明文落盘。",
        )
        val (docxAid, _) = vm.saveAsset(docxBytes, docxMime)
        val docAtt = DocAttachmentData(
            id = "sec-doc-1",
            assetId = docxAid,
            fileName = "绝密合同.docx",
            mime = docxMime,
            docKind = "doc",
            sizeBytes = docxBytes.size.toLong(),
        )
        val voiceClip = VoiceClipData(
            id = "vc-sec-1",
            title = "密谈片段",
            durationMs = 5_000L,
            transcript = "口令确认 $voiceSecret",
            annotations = listOf(VoiceAnnotation(id = "a1", timestampMs = 1000L, text = voiceSecret)),
        )

        val note = vm.createNote(
            type = "text",
            title = "机密项目档案",
            tags = listOf("机密"),
            content = buildJsonObject {
                put("markdown", "$bodySecret\n\n![文档](doc://sec-doc-1)\n\n![语音](voice://vc-sec-1)")
                put("html", "")
                put("embeds", buildJsonArray {})
                put("docAttachments", buildJsonArray { add(encodeDocAttachmentJson(docAtt)) })
                put("voiceClips", buildJsonArray { add(encodeVoiceNoteContent(voiceClip, includeClipMeta = true)) })
            },
        )
        vm.updateNoteOcrText(note.id, ocrSecret, append = false)

        // Execute searches so FTS & doc_text_cache.enc are fully exercised
        assertEquals(1, vm.searchNotes(bodySecret).size)
        assertEquals(1, vm.searchNotes(docxSecret, scope = "attachment").size)
        assertEquals(1, vm.searchNotes(voiceSecret, scope = "voice").size)
        assertEquals(1, vm.searchNotes(ocrSecret, scope = "ocr").size)

        // Lock vault: must wipe in-memory FTS & DEK
        vm.lock()
        assertFalse(vm.isUnlocked)
        assertEquals(0, vm.ftsEngine.indexedNoteCount)

        val forbiddenSecrets = listOf(bodySecret, docxSecret, voiceSecret, ocrSecret, "绝密合同")
        val forbiddenExtensions = setOf("db", "sqlite", "sqlite3", "db-journal", "db-wal", "db-shm")

        val allFiles = dataDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(allFiles.isNotEmpty())
        for (f in allFiles) {
            val ext = f.extension.lowercase()
            assertFalse("Plaintext SQLite file forbidden: ${f.absolutePath}", ext in forbiddenExtensions)
            assertFalse(
                "SQLite header forbidden in ${f.name}",
                f.readBytes().let { bytes ->
                    bytes.size >= 16 && String(bytes, 0, 15, StandardCharsets.US_ASCII) == "SQLite format 3"
                },
            )
            val rawBytes = f.readBytes()
            val asIso = String(rawBytes, StandardCharsets.ISO_8859_1)
            val asUtf8 = String(rawBytes, StandardCharsets.UTF_8)
            val asUtf16Le = String(rawBytes, StandardCharsets.UTF_16LE)
            for (secret in forbiddenSecrets) {
                assertFalse("Leaked '$secret' (ISO) in ${f.relativeTo(dataDir)}", secret in asIso)
                assertFalse("Leaked '$secret' (UTF-8) in ${f.relativeTo(dataDir)}", secret in asUtf8)
                assertFalse("Leaked '$secret' (UTF-16LE) in ${f.relativeTo(dataDir)}", secret in asUtf16Le)
            }
        }

        // Re-unlocking restores encrypted doc_text_cache.enc & FTS index seamlessly
        val vmReloaded = newVault(dataDir)
        vmReloaded.unlock("ZeroPlain#410")
        val reloadedHits = vmReloaded.searchNotes(docxSecret, scope = "attachment")
        assertEquals(1, reloadedHits.size)
        assertEquals(note.id, reloadedHits[0].summary.id)
        vmReloaded.forceClearMemory()
    }

    @Test
    fun attachmentIncrementalParcelEncodingAndKeyStoreCap() = runBlocking {
        val vm = newVault(File(tmpDir.root, "vault_v410_inc_encode"))
        vm.initVault("local", "")

        val asset1Bytes = "PNG_ASSET_ONE_PAYLOAD_410".toByteArray(StandardCharsets.UTF_8)
        val asset2Bytes = "PNG_ASSET_TWO_PAYLOAD_410".toByteArray(StandardCharsets.UTF_8)
        val asset3Bytes = "PNG_ASSET_THREE_PAYLOAD_410".toByteArray(StandardCharsets.UTF_8)
        val (aid1, _) = vm.saveAsset(asset1Bytes, "image/png")
        val (aid2, _) = vm.saveAsset(asset2Bytes, "image/jpeg")

        val peerA = "aaaa1111bbbb2222cccc3333dddd4444"
        val note = vm.createNote(
            type = "text",
            title = "增量附件笔记",
            content = buildJsonObject {
                put("markdown", "初版文字\n\n![图1](asset://$aid1)\n\n![图2](asset://$aid2)")
                put("html", "")
                put("embeds", buildJsonArray {})
            },
        )

        // 1st send to peerA: peer has 0 known assets -> attaches 2 asset blobs
        val enc1 = ParcelCodec.encodeNoteParcel(
            vault = vm,
            noteId = note.id,
            originDeviceId = "00001111222233334444555566667777",
            knownAssetIds = vm.getPeerSyncedAssetIds(note.id, peerA),
        )
        assertEquals(2, enc1.parcelInput.blobs.count { it.role == "asset" })
        assertTrue(enc1.inlineMeta.reusedAssetIds.isEmpty())
        assertEquals(listOf(aid1, aid2), enc1.inlineMeta.allAssetIds)
        assertFalse(enc1.inlineMeta.incremental)

        // Mark synced with peerA
        vm.recordNoteSynced(
            noteId = note.id,
            peerId = peerA,
            peerLabel = "桌面端 A",
            peerPlatform = "windows",
            syncedAssetIds = enc1.inlineMeta.allAssetIds,
        )
        assertEquals(setOf(aid1, aid2), vm.getPeerSyncedAssetIds(note.id, peerA))

        // Edit text only -> 2nd send to peerA attaches 0 asset blobs!
        val cur1 = vm.getNote(note.id)
        vm.saveNote(
            cur1.copy(
                content = buildJsonObject {
                    put("markdown", "二版修订文字（图片未变）\n\n![图1](asset://$aid1)\n\n![图2](asset://$aid2)")
                    put("html", "")
                    put("embeds", buildJsonArray {})
                }
            )
        )
        val enc2 = ParcelCodec.encodeNoteParcel(
            vault = vm,
            noteId = note.id,
            originDeviceId = "00001111222233334444555566667777",
            knownAssetIds = vm.getPeerSyncedAssetIds(note.id, peerA),
        )
        assertEquals(0, enc2.parcelInput.blobs.count { it.role == "asset" })
        assertEquals(1, enc2.parcelInput.blobs.size) // note.json only
        assertEquals(2, enc2.inlineMeta.reusedAssetIds.size)
        assertEquals(listOf(aid1, aid2), enc2.inlineMeta.allAssetIds)
        assertTrue(enc2.inlineMeta.incremental)

        // Add 3rd asset -> 3rd send to peerA attaches ONLY 1 asset blob (aid3)!
        val (aid3, _) = vm.saveAsset(asset3Bytes, "image/webp")
        val cur2 = vm.getNote(note.id)
        vm.saveNote(
            cur2.copy(
                content = buildJsonObject {
                    put("markdown", "三版新增第3张图\n\n![图1](asset://$aid1)\n\n![图2](asset://$aid2)\n\n![图3](asset://$aid3)")
                    put("html", "")
                    put("embeds", buildJsonArray {})
                }
            )
        )
        val enc3 = ParcelCodec.encodeNoteParcel(
            vault = vm,
            noteId = note.id,
            originDeviceId = "00001111222233334444555566667777",
            knownAssetIds = vm.getPeerSyncedAssetIds(note.id, peerA),
        )
        assertEquals(1, enc3.parcelInput.blobs.count { it.role == "asset" })
        assertEquals(listOf(aid1, aid2), enc3.inlineMeta.reusedAssetIds)
        assertEquals(listOf(aid1, aid2, aid3), enc3.inlineMeta.allAssetIds)
        assertEquals(aid3, enc3.inlineMeta.assets.single().assetId)
        assertTrue(enc3.inlineMeta.incremental)

        // Oneshot send (knownAssetIds = emptySet()) ALWAYS attaches all 3 asset blobs!
        val encOneshot = ParcelCodec.encodeNoteParcel(
            vault = vm,
            noteId = note.id,
            originDeviceId = "00001111222233334444555566667777",
            knownAssetIds = emptySet(),
        )
        assertEquals(3, encOneshot.parcelInput.blobs.count { it.role == "asset" })
        assertTrue(encOneshot.inlineMeta.reusedAssetIds.isEmpty())
        assertFalse(encOneshot.inlineMeta.incremental)

        // Verify VaultKeyStore peerKnownAssets cap (2000) & revoke cleanup
        val ks = VaultKeyStore(vm)
        val syntheticDigests = (1..2_050).map { idx -> "%064x".format(idx) }
        ks.recordPeerKnownAssets(peerA, syntheticDigests)
        val storedKnown = ks.getPeerKnownAssets(peerA)
        assertEquals(MAX_KNOWN_ASSETS_PER_PEER, storedKnown.size)
        assertFalse("%064x".format(1) in storedKnown)
        assertTrue("%064x".format(2_050) in storedKnown)

        ks.deleteDevice(peerA)
        assertTrue(ks.getPeerKnownAssets(peerA).isEmpty())

        vm.forceClearMemory()
    }

    @Test
    fun receiverImportRecordsSyncedAssetIdsAndReverseSyncSkipsReuploadingSharedAssets() {
        val senderId = "11112222333344445555666677778888"
        val receiverId = "9999aaaabbbbccccddddeeeeffff0000"
        val senderVault = newVault(File(tmpDir.root, "vault_sender"))
        val receiverVault = newVault(File(tmpDir.root, "vault_receiver"))
        senderVault.initVault("local", "")
        receiverVault.initVault("local", "")

        try {
            val (aid1, _) = senderVault.saveAsset("SHARED_IMG_A".toByteArray(), "image/png")
            val (aid2, _) = senderVault.saveAsset("SHARED_IMG_B".toByteArray(), "image/jpeg")

            val senderNote = senderVault.createNote(
                type = "text",
                title = "双向增量同步测试",
                content = buildJsonObject {
                    put("markdown", "发送方初稿\n\n![A](asset://$aid1)\n\n![B](asset://$aid2)")
                    put("html", "")
                    put("embeds", buildJsonArray {})
                },
            )

            // Sender -> Receiver initial full sync
            val initialEncoded = ParcelCodec.encodeNoteParcel(
                vault = senderVault,
                noteId = senderNote.id,
                originDeviceId = senderId,
                knownAssetIds = emptySet(),
            )
            assertEquals(2, initialEncoded.parcelInput.blobs.count { it.role == "asset" })
            senderVault.recordNoteSynced(
                noteId = senderNote.id,
                peerId = receiverId,
                peerLabel = "Android 接收端",
                peerPlatform = "android",
                syncedHash = initialEncoded.inlineMeta.localContentHash,
                peerLastHash = initialEncoded.inlineMeta.contentHash,
                syncedRev = initialEncoded.inlineMeta.rev,
                localDeviceId = senderId,
                syncedAssetIds = initialEncoded.inlineMeta.allAssetIds,
            )

            val stageDir = File(tmpDir.root, "parcel_stage")
            val recvParcel = materializeReceivedParcel(
                stageDir = stageDir,
                itemId = "it_initial",
                msgId = "0123456789abcdef0123456789abcdef",
                senderId = senderId,
                senderLabel = "Windows 桌面端",
                encoded = initialEncoded,
            )
            val importRes = ParcelCodec.importNoteParcel(receiverVault, recvParcel)
            assertNotNull(importRes)
            assertEquals("created", importRes!!.action)

            // Receiver must have recorded syncedAssetIds for senderId!
            val receiverKnownForSender = receiverVault.getPeerSyncedAssetIds(senderNote.id, senderId)
            assertEquals(setOf(aid1, aid2), receiverKnownForSender)

            // Receiver edits text (keeping aid1 & aid2) and syncs back to Sender
            val receiverNote = receiverVault.getNote(senderNote.id)
            receiverVault.saveNote(
                receiverNote.copy(
                    content = buildJsonObject {
                        put("markdown", "接收方补充批注\n\n![A](asset://$aid1)\n\n![B](asset://$aid2)")
                        put("html", "")
                        put("embeds", buildJsonArray {})
                    }
                )
            )
            val reverseEncoded = ParcelCodec.encodeNoteParcel(
                vault = receiverVault,
                noteId = senderNote.id,
                originDeviceId = receiverId,
                knownAssetIds = receiverVault.getPeerSyncedAssetIds(senderNote.id, senderId),
            )
            // Reverse sync attaches 0 asset blobs!
            assertEquals(0, reverseEncoded.parcelInput.blobs.count { it.role == "asset" })
            assertEquals(setOf(aid1, aid2), reverseEncoded.inlineMeta.reusedAssetIds.toSet())
            assertTrue(reverseEncoded.inlineMeta.incremental)

            // Sender imports the 0-blob incremental parcel and fast-forwards cleanly!
            val reverseParcel = materializeReceivedParcel(
                stageDir = stageDir,
                itemId = "it_reverse",
                msgId = "fedcba9876543210fedcba9876543210",
                senderId = receiverId,
                senderLabel = "Android 接收端",
                encoded = reverseEncoded,
            )
            val reverseMerge = ParcelCodec.importNoteParcel(senderVault, reverseParcel)
            assertNotNull(reverseMerge)
            assertEquals("updated", reverseMerge!!.action)
            assertTrue(reverseMerge.summary.searchText.contains("接收方补充批注"))
            assertEquals(setOf(aid1, aid2), senderVault.getPeerSyncedAssetIds(senderNote.id, receiverId))
        } finally {
            senderVault.forceClearMemory()
            receiverVault.forceClearMemory()
        }
    }

    @Test
    fun rollingLocalSnapshotsPrunesToLatestFiveRestoresDeletesAndGuardsPathTraversal() {
        val dir = File(tmpDir.root, "vault_v410_snapshots")
        val vm = newVault(dir)
        vm.initVault("local", "")
        vm.listNotes(trashed = false).forEach { vm.deleteNote(it.id, permanent = true) }

        val createdSnaps = ArrayList<LocalSnapshotInfo>()
        var milestoneNoteId = ""
        for (i in 1..7) {
            val n = vm.createNote(type = "text", title = "快照阶段笔记 #$i")
            if (i == 4) milestoneNoteId = n.id
            createdSnaps.add(vm.createLocalSnapshot())
        }

        // Retains latest 5 snapshots (3..7), newest first (7 down to 3)
        val listed = vm.listLocalSnapshots()
        assertEquals(5, listed.size)
        assertEquals(
            createdSnaps.takeLast(5).reversed().map { it.id },
            listed.map { it.id },
        )
        assertTrue(listed.all { it.sizeBytes > 0L && it.id.startsWith("snap_") && it.id.endsWith(".rnbak") })

        // Delete milestoneNoteId in live vault, then restore snapshot #4 -> #1..#4 exist, #5..#7 absent
        vm.deleteNote(milestoneNoteId, permanent = true)
        val snap4 = createdSnaps[3]
        val restoreRes = vm.restoreLocalSnapshot(snap4.id)
        assertFalse(restoreRes.needsUnlock)
        assertEquals("快照阶段笔记 #4", vm.getNote(milestoneNoteId).title)
        assertEquals(4, vm.listNotes(trashed = false).size)

        // Delete a snapshot
        val targetDeleteId = createdSnaps.last().id
        assertTrue(vm.deleteLocalSnapshot(targetDeleteId))
        assertFalse(vm.deleteLocalSnapshot(targetDeleteId))
        assertFalse(vm.listLocalSnapshots().any { it.id == targetDeleteId })

        // Path traversal & non-snapshot filename rejection
        val maliciousIds = listOf(
            "../vault.json",
            "..\\vault.json",
            "snap_20261206_120000_abcd/../../vault.json",
            "pre_restore_20261206_120000.rnbak",
            "vault.json",
            "",
        )
        for (badId in maliciousIds) {
            try {
                vm.restoreLocalSnapshot(badId)
                fail("Expected IllegalArgumentException for restoreLocalSnapshot('$badId')")
            } catch (_: IllegalArgumentException) {
            }
            try {
                vm.deleteLocalSnapshot(badId)
                fail("Expected IllegalArgumentException for deleteLocalSnapshot('$badId')")
            } catch (_: IllegalArgumentException) {
            }
        }

        // Auto-snapshot on unlock when >= 24h since last snap_*.rnbak
        vm.listLocalSnapshots().forEach { vm.deleteLocalSnapshot(it.id) }
        assertEquals(0, vm.listLocalSnapshots().size)
        val vmReopen = newVault(dir)
        vmReopen.unlock("")
        assertEquals("Auto-snapshot must be created on unlock when none exists", 1, vmReopen.listLocalSnapshots().size)

        vm.forceClearMemory()
        vmReopen.forceClearMemory()
    }
}
