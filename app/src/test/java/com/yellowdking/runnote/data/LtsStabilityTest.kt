package com.yellowdking.runnote.data

import com.yellowdking.runnote.sync.ParcelCodec
import com.yellowdking.runnote.sync.RelayConfig
import com.yellowdking.runnote.sync.RelayMode
import com.yellowdking.runnote.sync.SyncEngine
import com.yellowdking.runnote.sync.VaultKeyStore
import com.yellowdking.synctool.envelope.BlobDescriptor
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ReceivedBlob
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SenderInfo
import com.yellowdking.synctool.envelope.TransferCheckpoint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertArrayEquals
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

class LtsStabilityTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private class TestAesGcmMigrationSealer : MigrationKeySealer {
        private val rng = SecureRandom()
        var activeKey: ByteArray? = ByteArray(32).also(rng::nextBytes)

        override fun seal(plaintext: ByteArray): ByteArray? {
            val k = activeKey ?: ByteArray(32).also { rng.nextBytes(it); activeKey = it }
            val iv = ByteArray(12).also(rng::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
            val ct = cipher.doFinal(plaintext)
            return ByteBuffer.allocate(1 + iv.size + ct.size)
                .put(iv.size.toByte())
                .put(iv)
                .put(ct)
                .array()
        }

        override fun unseal(ciphertext: ByteArray): ByteArray? {
            val k = activeKey ?: return null
            if (ciphertext.size <= 1 + 12 + 16) return null
            val ivLen = ciphertext[0].toInt() and 0xFF
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, ciphertext, 1, ivLen))
            return cipher.doFinal(ciphertext, 1 + ivLen, ciphertext.size - 1 - ivLen)
        }

        override fun clearKey() {
            activeKey = null
        }
    }

    @Test
    fun v300DefaultVersionAndExportCachePurge() {
        val vm = VaultManager(File(tmpDir.root, "vault_v300"), kdfIterations = 2_000)
        val st = vm.initVault("local")
        assertEquals("3.4.0", st.appVersion)

        val aid = "7bbe294136a0c06097d5a518d976c9db29170617f0ea7643f10a56d2286017bb"
        val polluted = buildJsonObject {
            put("markdown", "![图片](asset://$aid)\n## 关联图示\n\n- [未命名图示](runnote://note/undefined) (undefined)\n")
            put("html", "<p><img data-asset-id=\"$aid\" /></p><h2>关联图示</h2><ul><li>[未命名图示](runnote://note/undefined) (undefined)</li></ul>")
            put("embeds", buildJsonArray {
                add(buildJsonObject {
                    put("assetId", aid)
                    put("mime", "image/jpeg")
                    put("name", "image")
                })
            })
        }
        val cleaned = com.yellowdking.runnote.data.sanitizeTextNoteContent(polluted)
        val cleanMd = cleaned["markdown"]!!.jsonPrimitive.content
        assertFalse("runnote://note/undefined" in cleanMd)
        assertFalse("关联图示" in cleanMd)
        assertTrue("asset://$aid" in cleanMd)
        assertEquals(0, (cleaned["embeds"] as kotlinx.serialization.json.JsonArray).size)

        val cacheDir = File(tmpDir.root, "cache_test").apply { mkdirs() }
        val exportsDir = File(cacheDir, "exports").apply { mkdirs() }
        val mediaDir = File(cacheDir, "shared_media").apply { mkdirs() }
        val otherDir = File(cacheDir, "keep_me").apply { mkdirs() }

        val oldExport = File(exportsDir, "note.md").apply {
            writeText("# secret", Charsets.UTF_8)
            setLastModified(System.currentTimeMillis() - 3_600_000L)
        }
        val freshCapture = File(mediaDir, "capture.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(System.currentTimeMillis())
        }
        val untouched = File(otherDir, "other.bin").apply {
            writeBytes(byteArrayOf(9, 9))
        }

        val removedAged = purgeTemporaryExportCache(cacheDir, maxAgeMs = 15 * 60_000L)
        assertEquals(1, removedAged)
        assertFalse(oldExport.exists())
        assertTrue(freshCapture.exists())
        assertTrue(untouched.exists())

        val removedAll = purgeTemporaryExportCache(cacheDir, maxAgeMs = 0L)
        assertEquals(1, removedAll)
        assertFalse(freshCapture.exists())
        assertTrue(untouched.exists())
    }

    @Test
    fun streamingBackupStagingFiltersInvalidIdsCapsSizeAndPrunesPreRestoreSnapshots() {
        val srcDir = File(tmpDir.root, "src_vault")
        val srcVm = VaultManager(srcDir, kdfIterations = 2_000)
        srcVm.initVault("local")
        val note = srcVm.createNote(type = "text", title = "合法备份笔记")
        val baseBak = File(tmpDir.root, "base.rnbak")
        srcVm.exportBackup(baseBak)

        // Inject invalid basenames alongside valid backup entries
        val mixedZip = ByteArrayOutputStream()
        ZipOutputStream(mixedZip).use { zos ->
            java.util.zip.ZipInputStream(baseBak.inputStream()).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    zos.putNextEntry(ZipEntry(e.name))
                    zis.copyTo(zos)
                    zos.closeEntry()
                    e = zis.nextEntry
                }
            }
            zos.putNextEntry(ZipEntry("notes/bad space id.rn"))
            zos.write("junk".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("assets/not_a_64_char_sha256_hex.rna"))
            zos.write("junk".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("history/${note.id}/bad\$ver.rnh"))
            zos.write("junk".toByteArray())
            zos.closeEntry()
        }

        val dstDir = File(tmpDir.root, "dst_vault")
        val dstVm = VaultManager(dstDir, kdfIterations = 2_000)
        dstVm.initVault("local")

        for (i in 1..4) {
            val res = dstVm.restoreBackup(ByteArrayInputStream(mixedZip.toByteArray()))
            assertFalse(res.needsUnlock)
            if (i < 4) Thread.sleep(5)
        }
        assertEquals("合法备份笔记", dstVm.getNote(note.id).title)
        assertFalse(File(dstVm.notesDir, "bad space id.rn").exists())
        assertFalse(File(dstVm.assetsDir, "not_a_64_char_sha256_hex.rna").exists())
        assertTrue(dstDir.listFiles().orEmpty().none { it.name.startsWith(".restore_stage_") })

        val preRestoreFiles = dstVm.backupsDir.listFiles { f ->
            f.isFile && f.name.startsWith("pre_restore_") && f.name.endsWith(".rnbak")
        }.orEmpty()
        assertTrue("Expected <= 2 pre_restore snapshots, got ${preRestoreFiles.size}", preRestoreFiles.size <= 2)

        // Oversized entry rejected in O(1) streaming stage without touching live data
        val bombZip = ByteArrayOutputStream()
        ZipOutputStream(bombZip).use { zos ->
            zos.putNextEntry(ZipEntry("vault.json"))
            zos.write("""{"vaultId":"v1","wrappedDek":{"nonce":"a","ciphertext":"b"}}""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("notes/huge_entry.rn"))
            zos.write(ByteArray(16_384) { 0x41 })
            zos.closeEntry()
        }
        try {
            stageAndValidateBackupZipToDisk(dstDir, ByteArrayInputStream(bombZip.toByteArray()), maxEntryBytes = 4_096L)
            fail("Expected VaultCorruptionException for oversized entry")
        } catch (_: VaultCorruptionException) {
            // expected
        }
        assertTrue(dstDir.listFiles().orEmpty().none { it.name.startsWith(".restore_stage_") })
        assertEquals("合法备份笔记", dstVm.getNote(note.id).title)
    }

    @Test
    fun syncMigrationPersistsEncryptedAcrossProcessRestartBeforePasswordUnlock() = runBlocking {
        // Prepare a password-protected backup from another vault
        val foreignDir = File(tmpDir.root, "foreign_pw")
        val foreignVm = VaultManager(foreignDir, kdfIterations = 2_000)
        foreignVm.initVault("password", "Secret#300")
        val foreignNote = foreignVm.createNote(type = "text", title = "加密备份中的重要笔记")
        val pwBak = File(tmpDir.root, "pw_backup.rnbak")
        foreignVm.exportBackup(pwBak)
        foreignVm.forceClearMemory()

        // Active local vault with established sync identity & paired device
        val sealer = TestAesGcmMigrationSealer()
        val liveDir = File(tmpDir.root, "live_migration_vault")
        val vm1 = VaultManager(
            dataDir = liveDir,
            kdfIterations = 2_000,
            historyMinIntervalMs = 0L,
            historyMaxPerNote = 30,
            appVersion = "3.4.0",
            migrationSealer = sealer,
        )
        vm1.initVault("local")
        val ks1 = VaultKeyStore(vm1)
        val seedBefore = ks1.loadOrCreateMasterSeed()
        ks1.putDevice(
            DeviceCard(
                deviceId = "abcdef0123456789abcdef0123456789",
                label = "MacBook Pro",
                platform = "macos",
                signPk = "pk_mac",
                kemPk = "kem_mac",
                issuedAt = 1_700_000_000L,
                cardSig = "sig_mac",
                pairedAt = 1_700_000_010L,
            )
        )

        // Restore password backup -> needsUnlock == true
        val restoreRes = vm1.restoreBackup(pwBak)
        assertTrue(restoreRes.needsUnlock)
        assertFalse(vm1.syncStateFile.exists())
        assertTrue(vm1.syncMigrationFile.isFile)
        val rawMigrationText = vm1.syncMigrationFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("Plaintext device label must not appear in sync_state.migration.enc", "MacBook Pro" in rawMigrationText)

        // Simulate app lock + OS process kill BEFORE user enters backup password
        vm1.lock()
        vm1.forceClearMemory()

        val vm2 = VaultManager(
            dataDir = liveDir,
            kdfIterations = 2_000,
            historyMinIntervalMs = 0L,
            historyMaxPerNote = 30,
            appVersion = "3.4.0",
            migrationSealer = sealer,
        )
        val unlocked = vm2.unlock("Secret#300")
        assertTrue(unlocked.unlocked)
        assertFalse(vm2.syncMigrationFile.exists())
        assertNull("Temporary migration key must be cleared after unlock", sealer.activeKey)
        assertTrue(vm2.syncStateFile.isFile)
        assertEquals("加密备份中的重要笔记", vm2.getNote(foreignNote.id).title)

        val ks2 = VaultKeyStore(vm2)
        assertArrayEquals(seedBefore, ks2.loadOrCreateMasterSeed())
        val paired = ks2.listDevices()
        assertEquals(1, paired.size)
        assertEquals("MacBook Pro", paired[0].label)
    }

    @Test
    fun parcelCleanupSweepsPlaintextTempFilesAndLazyEncodeStreamsLargeAssets() = runBlocking {
        val vDir = File(tmpDir.root, "sync_clean_vault")
        val vm = VaultManager(vDir, kdfIterations = 2_000)
        vm.initVault("local")

        val largeJpeg = ByteArray(320 * 1024) { idx -> (idx and 0xFF).toByte() }
        val (aid, _) = vm.saveAsset(largeJpeg, "image/jpeg")
        val note = vm.createNote(
            type = "text",
            title = "大图流式同步",
            content = buildJsonObject {
                put("html", """<p><img data-asset-id="$aid" /></p>""")
                put("markdown", "![photo](asset://$aid)")
                put(
                    "embeds",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("assetId", aid)
                                put("mime", "image/jpeg")
                                put("name", "photo.jpg")
                            }
                        )
                    },
                )
            },
        )

        val loaderCalls = AtomicInteger(0)
        val encoded = ParcelCodec.encodeNoteParcel(
            note = note,
            originDeviceId = "11112222333344445555666677778888",
            assetMetaProbe = { id -> vm.resolveExistingAssetMime(id, note) },
            assetLoader = { id ->
                loaderCalls.incrementAndGet()
                vm.getAssetBytes(id)
            },
        )
        assertEquals("Large asset must NOT be decrypted eagerly during encodeNoteParcel", 0, loaderCalls.get())
        assertEquals(2, encoded.parcelInput.blobs.size)
        val streamedBytes = encoded.parcelInput.blobs[1].openStream().first.use { it.readBytes() }
        assertEquals(1, loaderCalls.get())
        assertArrayEquals(largeJpeg, streamedBytes)

        // Verify SyncEngine startup sweep & ParcelCodec deleteTempFiles cleanup
        val syncTmp = File(tmpDir.root, "synctool_tmp").apply { mkdirs() }
        val staleCrashDir = File(syncTmp, "00112233445566778899aabbccddeeff").apply { mkdirs() }
        val stalePlainFile = File(staleCrashDir, "part_1.verified").apply { writeText("LEAKED_NOTE", Charsets.UTF_8) }
        assertTrue(stalePlainFile.exists())

        val engine = SyncEngine(vm, syncTmp)
        assertFalse("SyncEngine init must sweep stale crash temp directories", staleCrashDir.exists())

        val msgId = "fedcba9876543210fedcba9876543210"
        val msgDir = File(syncTmp, msgId).apply { mkdirs() }
        val receivedBlobs = encoded.parcelInput.blobs.mapIndexed { i, bi ->
            val vf = File(msgDir, "part_${i + 1}.verified")
            vf.writeBytes(bi.openStream().first.use { it.readBytes() })
            ReceivedBlob(
                descriptor = BlobDescriptor(
                    partId = i + 1,
                    role = bi.role,
                    name = bi.name,
                    mime = bi.mime,
                    size = vf.length(),
                    sha256 = "0".repeat(64),
                    key = "A".repeat(43),
                ),
                safeFile = vf,
                safeName = bi.name,
            )
        }
        val peerVm = VaultManager(File(tmpDir.root, "peer_clean_vault"), kdfIterations = 2_000)
        peerVm.initVault("local")
        val receivedParcel = ReceivedParcel(
            itemId = "it_clean",
            manifest = Manifest(
                msgId = msgId,
                appId = com.yellowdking.runnote.sync.RelayConfig.SYNCTOOL_APP_ID,
                schema = com.yellowdking.runnote.sync.RelayConfig.SYNCTOOL_SCHEMA,
                createdAt = 1_700_000_100L,
                sender = SenderInfo("11112222333344445555666677778888", "Desktop", "windows"),
                inlinePayload = encoded.parcelInput.inlinePayload,
                blobs = receivedBlobs.map { it.descriptor },
            ),
            blobs = receivedBlobs,
        )
        val merged = ParcelCodec.importReceivedParcel(
            vault = peerVm,
            received = receivedParcel,
            deleteTempFiles = true,
            rootTempDir = syncTmp,
        )
        assertNotNull(merged)
        assertFalse("Decrypted part_*.verified files and msgDir must be deleted after import", msgDir.exists())
        assertArrayEquals(largeJpeg, peerVm.getAssetBytes(aid).first)

        // Test VaultKeyStore expired checkpoint pruning & pingRelayDraft validation
        var fakeNow = 1_700_000_000L
        val ks = VaultKeyStore(vm, nowSecProvider = { fakeNow })
        ks.putCheckpoint(
            TransferCheckpoint(
                direction = "recv",
                msgId = msgId,
                itemId = "it_old",
                partId = 1,
                nextTxIdx = 2,
                nextBlockIdx = 32L,
                expiresAt = fakeNow + 60L,
            )
        )
        assertNotNull(ks.getCheckpoint("recv", msgId, 1))
        fakeNow += 120L
        ks.pruneCachedManifests(emptySet())
        val reloadedKs = VaultKeyStore(vm, nowSecProvider = { fakeNow - 100L })
        assertNull("Expired checkpoint must be pruned from persisted sync_state.enc", reloadedKs.getCheckpoint("recv", msgId, 1))

        val draftBad = engine.pingRelayDraft("https://not-a-synctool-uri.example.com")
        assertFalse(draftBad.ok)
        assertEquals("中继链接格式无效", draftBad.error)
        assertEquals(RelayMode.BUILTIN, engine.getRelayStatus().mode)

        engine.close()
        peerVm.forceClearMemory()
        vm.forceClearMemory()
    }

    @Test
    fun ocrExecuteCancellableAbortsBlockedSocketAndIgnoresAbsurdServerTime() = runBlocking {
        OcrClient.clearSessionCache()

        // 1. Verify absurd X-OCR-Server-Time (1e30 / -999) does NOT poison clock offset or overflow Long
        val mockSrv = MockWebServer()
        mockSrv.start()
        try {
            val hsCalls = AtomicInteger(0)
            mockSrv.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (request.path) {
                        "/v1/handshake" -> {
                            val c = hsCalls.incrementAndGet()
                            if (c == 1) {
                                MockResponse()
                                    .setResponseCode(409)
                                    .addHeader("X-OCR-Server-Time", "1e30")
                                    .setBody("""{"server_time":1e30}""")
                            } else {
                                val nowSec = System.currentTimeMillis() / 1000L
                                MockResponse()
                                    .setResponseCode(200)
                                    .setBody("""{"ticket":"t_ok","server_nonce":"00112233445566778899aabbccddeeff","server_time":$nowSec,"expires_in":300}""")
                            }
                        }
                        "/v1/models" -> MockResponse().setResponseCode(200).setBody("""{"capabilities":["zones_v1"]}""")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val firstPing = OcrClient.ping("127.0.0.1", mockSrv.port)
            assertFalse("1e30 server_time must be rejected rather than triggering bogus skew retry", firstPing.ok)
            assertEquals(1, hsCalls.get())
            val secondPing = OcrClient.ping("127.0.0.1", mockSrv.port)
            assertTrue(secondPing.ok)
        } finally {
            mockSrv.shutdown()
        }

        // 2. Verify cancelling enqueueAutoIndex aborts a stalled TCP socket in < 1.5s and frees autoIndexMutex
        val acceptedLatch = CountDownLatch(1)
        val releaseSocketLatch = CountDownLatch(1)
        val stalledServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val serverThread = Thread {
            runCatching {
                stalledServer.accept().use { sock ->
                    acceptedLatch.countDown()
                    releaseSocketLatch.await(5, TimeUnit.SECONDS)
                    sock.close()
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val cfg = OcrConfig(host = "127.0.0.1", port = stalledServer.localPort, autoIndex = true, mode = "custom")
            val tinyPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            var caughtCancel = false
            val tStart = System.nanoTime()
            val job = launch(Dispatchers.IO) {
                try {
                    OcrClient.enqueueAutoIndex(tinyPng, "image/png", cfg)
                } catch (_: CancellationException) {
                    caughtCancel = true
                    throw CancellationException("propagated")
                }
            }
            assertTrue("Expected stalled server to accept connection", acceptedLatch.await(3, TimeUnit.SECONDS))
            job.cancel()
            job.join()
            val elapsedMs = (System.nanoTime() - tStart) / 1_000_000L
            assertTrue("Expected CancellationException propagation on cancelled OCR socket", caughtCancel)
            assertTrue("Cancelled OCR socket should abort quickly (< 2000ms), took ${elapsedMs}ms", elapsedMs < 2000L)
        } finally {
            releaseSocketLatch.countDown()
            runCatching { stalledServer.close() }
            serverThread.join(500)
            OcrClient.clearSessionCache()
        }
    }

    @Test
    fun v302InlineBodyBlocksAndClassroomQuadDetection() {
        val aidA = "e988dc8c253f70e6a966586737944376a431bfab19456751fd8ad08702b927fe"
        val aidB = "7bbe294136a0c06097d5a518d976c9db29170617f0ea7643f10a56d2286017bb"

        // 1. Bijective round-trip across single image, interleaved text+images, consecutive images, and blank lines
        val cases = listOf(
            "",
            "纯文本段落\n第二行",
            "![图片](asset://$aidA)",
            "第一段\n![图片](asset://$aidA)",
            "![图片](asset://$aidA)\n第二段",
            "第一段\n![图片](asset://$aidA)\n第二段",
            "第一段\n\n![图片](asset://$aidA)\n\n第二段",
            "![图片](asset://$aidA)\n![图片](asset://$aidB)",
        )
        for (md in cases) {
            val blocks = parseNoteBodyBlocks(md)
            assertTrue("First block must be Text", blocks.first() is NoteBodyBlock.Text)
            assertTrue("Last block must be Text", blocks.last() is NoteBodyBlock.Text)
            for (b in blocks) {
                if (b is NoteBodyBlock.Text) {
                    assertFalse("No raw asset:// URI may remain inside Text block", "asset://" in b.text)
                }
            }
            assertEquals("Round-trip mismatch for: $md", md, serializeNoteBodyBlocks(blocks))
        }

        // Character count ignores 64-hex asset URIs completely
        val imgNoteBlocks = parseNoteBodyBlocks("课堂笔记\n![图片](asset://$aidA)\n重点整理")
        assertEquals(8, countVisibleBodyChars(imgNoteBlocks))

        // 2. Classroom slide surrounded by bright window & dark desk clutter auto-detects skewed trapezoid
        val w = 240
        val h = 180
        val pixels = IntArray(w * h)
        // Expected skewed slide quad in [0..1]
        val expTL = Point2D(0.18, 0.20)
        val expTR = Point2D(0.84, 0.14)
        val expBR = Point2D(0.88, 0.82)
        val expBL = Point2D(0.14, 0.86)
        val slideQuad = listOf(expTL, expTR, expBR, expBL)

        fun insideQuad(nx: Double, ny: Double): Boolean {
            for (i in 0 until 4) {
                val a = slideQuad[i]
                val b = slideQuad[(i + 1) % 4]
                val cross = (b.x - a.x) * (ny - a.y) - (b.y - a.y) * (nx - a.x)
                if (cross < 0.0) return false
            }
            return true
        }

        for (y in 0 until h) {
            val ny = y.toDouble() / (h - 1).toDouble()
            for (x in 0 until w) {
                val nx = x.toDouble() / (w - 1).toDouble()
                val gray = when {
                    insideQuad(nx, ny) -> 236
                    ny < 0.08 && nx < 0.12 -> 250 // corner lamp clutter
                    else -> 42
                }
                pixels[y * w + x] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
            }
        }
        val detected = DocumentCropEngine.detectAutoQuadFromPixels(pixels, w, h)
        assertTrue(detected.isConvex)
        assertTrue("Expected topLeft near (0.18, 0.20), got ${detected.topLeft}", kotlin.math.hypot(detected.topLeft.x - expTL.x, detected.topLeft.y - expTL.y) < 0.06)
        assertTrue("Expected topRight near (0.84, 0.14), got ${detected.topRight}", kotlin.math.hypot(detected.topRight.x - expTR.x, detected.topRight.y - expTR.y) < 0.06)
        assertTrue("Expected bottomRight near (0.88, 0.82), got ${detected.bottomRight}", kotlin.math.hypot(detected.bottomRight.x - expBR.x, detected.bottomRight.y - expBR.y) < 0.06)
        assertTrue("Expected bottomLeft near (0.14, 0.86), got ${detected.bottomLeft}", kotlin.math.hypot(detected.bottomLeft.x - expBL.x, detected.bottomLeft.y - expBL.y) < 0.06)
    }

    @Test
    fun v310RelaySwitchAndImageWrapRoundTrip() {
        val cnHost = listOf("62", "234", "66", "51").joinToString(".")
        val cnCode = charArrayOf('1', '0', '0', '1', 'x', 'x', 'b', 'o', 'x').concatToString()
        val cnUri = RelayConfig.unsealCnBuiltinRelayUri()
        val defUri = RelayConfig.unsealBuiltinRelayUri()
        assertEquals("", defUri)
        assertTrue(RelayConfig.hasBuiltinRelay())
        assertTrue(cnUri.startsWith("synctool://relay?v=1&u=https%3A%2F%2F$cnHost%3A36125"))
        assertFalse(cnHost in RelayConfig.redactSecrets(cnUri))
        assertNotEquals(defUri, cnUri)
        assertTrue(RelayConfig.verifyCnRelayPasscode(cnCode))
        assertFalse(RelayConfig.verifyCnRelayPasscode("wrong"))

        val aid = "b".repeat(64)
        val wrappedMd = "第一段\n![图片|w=45,wrap=left](asset://$aid)\n环绕文字"
        val blocks = parseNoteBodyBlocks(wrappedMd)
        val imgBlk = blocks.filterIsInstance<NoteBodyBlock.Image>().single()
        assertEquals(45, imgBlk.widthPercent)
        assertEquals("left", imgBlk.wrapMode)
        assertEquals(wrappedMd, serializeNoteBodyBlocks(blocks))

        val html = markdownToHtml("![图片|w=45,wrap=right](asset://$aid)")
        assertTrue("""data-width="45"""" in html)
        assertTrue("""data-wrap="right"""" in html)
        assertEquals("![image|w=45,wrap=right](asset://$aid)", htmlToMarkdown(html))
    }

    @Test
    fun v320VoiceNoteClientAndInlineVoiceBlockRoundTrip() = runBlocking {
        val expectedVoiceHost = listOf("43", "155", "231", "14").joinToString(".")
        val (uHost, uPort) = VoiceClient.unsealBuiltinEndpoint()
        assertEquals(expectedVoiceHost, uHost)
        assertEquals(18630, uPort)
        assertFalse(expectedVoiceHost in VoiceClient.redactBuiltinVoice("http://$expectedVoiceHost:18630/v1"))

        val mockServer = MockWebServer()
        val sessions = HashMap<String, String>()
        mockServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: "/"
                val body = request.body.readByteArray()
                if (path == "/v1/handshake") {
                    val obj = RunNoteJson.parseToJsonElement(String(body, Charsets.UTF_8)) as kotlinx.serialization.json.JsonObject
                    val ts = obj["ts"]!!.jsonPrimitive.content.toLong()
                    val cNonce = obj["client_nonce"]!!.jsonPrimitive.content
                    val client = obj["client"]!!.jsonPrimitive.content
                    if (request.getHeader("X-VHP-Proof") != VoiceClient.computeHandshakeProof(ts, cNonce, client)) {
                        return MockResponse().setResponseCode(401)
                    }
                    val sNonce = "00112233445566778899aabbccddeeff"
                    val tkt = "tkt-${cNonce.take(8)}"
                    sessions[tkt] = VoiceClient.deriveSessionKey(cNonce, sNonce)
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ticket":"$tkt","server_nonce":"$sNonce","expires_in":600,"server_time":${System.currentTimeMillis() / 1000}}""")
                }
                val tkt = request.getHeader("X-VHP-Ticket").orEmpty()
                val skey = sessions[tkt] ?: return MockResponse().setResponseCode(401)
                val ts = request.getHeader("X-VHP-Timestamp")?.toLongOrNull() ?: 0L
                val nonce = request.getHeader("X-VHP-Nonce").orEmpty()
                val expectedSig = VoiceClient.signRequest(skey, ts, nonce, request.method ?: "GET", path, body)
                if (request.getHeader("X-VHP-Signature") != expectedSig) {
                    return MockResponse().setResponseCode(401)
                }
                return when {
                    path == "/v1/capabilities" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"asr_langs":["zh"],"translate_langs":["zh","en","ja","ko"]}""")
                    path.startsWith("/v1/transcribe") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"text":"普通话长会议识别结果","segments":[{"start":0.0,"end":3.6,"text":"普通话长会议识别结果"}],"duration_sec":3.6}""")
                    path == "/v1/translate" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"text":"Translated Output","source_lang":"zh","target_lang":"en"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        mockServer.start()
        try {
            VoiceClient.clearSessionCache()
            val cfg = VoiceConfig(host = mockServer.hostName, port = mockServer.port, mode = "custom")
            val pingRes = VoiceClient.ping(cfg)
            assertTrue(pingRes.ok)
            val asrRes = VoiceClient.transcribeBytes(byteArrayOf(1, 2, 3, 4), "audio/mp4", cfg)
            assertTrue(asrRes.ok)
            assertEquals("普通话长会议识别结果", asrRes.text)
            assertEquals(3600L, asrRes.segments.single().endMs)
            val trRes = VoiceClient.translateText("你好", "en", "auto", cfg)
            assertTrue(trRes.ok)
            assertEquals("Translated Output", trRes.text)
        } finally {
            mockServer.shutdown()
        }

        val voiceMd = "前文\n![语音](voice://vc-99)\n后文"
        val parsedBlocks = parseNoteBodyBlocks(voiceMd)
        assertEquals(3, parsedBlocks.size)
        assertEquals("vc-99", (parsedBlocks[1] as NoteBodyBlock.Voice).voiceId)
        assertEquals(voiceMd, serializeNoteBodyBlocks(parsedBlocks))
        val voiceHtml = markdownToHtml(voiceMd)
        assertTrue("""data-voice-id="vc-99"""" in voiceHtml)
        assertEquals("前文\n\n![语音](voice://vc-99)\n\n后文", htmlToMarkdown(voiceHtml))

        val audioAid = "d".repeat(64)
        assertEquals(".m4a", ParcelCodec.mimeToExt("audio/mp4"))
        assertEquals("audio/mp4", ParcelCodec.extToMime("chunk_0.m4a"))
        val voiceNote = Note(
            id = "voice-note-1",
            type = "voice",
            title = "季度复盘会议",
            content = encodeVoiceNoteContent(
                VoiceClipData(
                    id = "voice",
                    title = "季度复盘会议",
                    segments = listOf(VoiceSegment(assetId = audioAid, mime = "audio/mp4", durationMs = 600_000L)),
                    durationMs = 600_000L,
                    transcript = "确定下一阶段目标",
                    annotations = listOf(VoiceAnnotation(id = "ann-1", timestampMs = 42_000L, text = "关键决策点")),
                )
            ),
        )
        assertEquals(listOf(audioAid), ParcelCodec.collectNoteAssetIds(voiceNote))
        val (searchTxt, _) = extractSearchAndExcerpt(voiceNote)
        assertTrue("关键决策点" in searchTxt)
        assertTrue("确定下一阶段目标" in searchTxt)
        val exportedMd = exportNoteAsMarkdown(voiceNote)
        assertTrue("[00:42]" in exportedMd)
    }

    @Test
    fun v330VideoToGifPlanAndStreamingGif89aRoundTrip() {
        val planShort = computeAdaptiveGifPlan(width = 1920, height = 1080, durationMs = 5_000L)
        assertEquals(480, planShort.outWidth)
        assertEquals(270, planShort.outHeight)
        assertEquals(50, planShort.frameCount)

        val plan59s = computeAdaptiveGifPlan(width = 1080, height = 1920, durationMs = 59_000L)
        assertEquals(360, plan59s.outHeight)
        assertTrue(plan59s.frameCount in 2..240)

        val over60 = runCatching { computeAdaptiveGifPlan(1280, 720, 60_000L) }.exceptionOrNull()
        assertNotNull(over60)
        assertTrue(over60!!.message.orEmpty().contains("60"))

        val enc = Gif89aStreamingEncoder(width = 16, height = 12)
        val frame0 = IntArray(16 * 12) { (0xFF shl 24) or ((it * 13) and 0xFFFFFF) }
        val frame1 = frame0.copyOf().also { it[0] = 0xFFFF3366.toInt(); it[42] = 0xFF22CC88.toInt() }
        val frame2 = frame1.copyOf().also { it[100] = 0xFF1188FF.toInt() }
        enc.addArgbPixels(frame0, delayCs = 10)
        enc.addArgbPixels(frame1, delayCs = 10)
        enc.addArgbPixels(frame2, delayCs = 10)
        val gifBytes = enc.finish()

        assertTrue(isGifBytes(gifBytes))
        val meta = parseGifMeta(gifBytes)
        assertTrue(meta.isGif)
        assertTrue(meta.isAnimated)
        assertEquals(16, meta.width)
        assertEquals(12, meta.height)
        assertEquals(3, meta.frameCount)
        assertEquals(300, meta.totalDurationMs)
    }

    @Test
    fun v331LinearImageResizeNoFeedbackCollapse() {
        // Dragging 100px left on a frozen 1000px-wide sheet reduces 100% -> 90% strictly 1:1 linearly,
        // never collapsing to minimum width even across repeated recomposition frames.
        assertEquals(90, computeLinearImageResizePercent(startPct = 100, totalDeltaWinPx = -100f, frozenFullWidthPx = 1000f))
        assertEquals(70, computeLinearImageResizePercent(startPct = 100, totalDeltaWinPx = -300f, frozenFullWidthPx = 1000f))
        assertEquals(45, computeLinearImageResizePercent(startPct = 100, totalDeltaWinPx = -550f, frozenFullWidthPx = 1000f))
        assertEquals(20, computeLinearImageResizePercent(startPct = 100, totalDeltaWinPx = -950f, frozenFullWidthPx = 1000f))
        // Right-wrapped image grows when dragged left (-dx) and shrinks when dragged right (+dx)
        assertEquals(55, computeLinearImageResizePercent(startPct = 45, totalDeltaWinPx = -100f, frozenFullWidthPx = 1000f, wrapMode = "right"))
        assertEquals(35, computeLinearImageResizePercent(startPct = 45, totalDeltaWinPx = 100f, frozenFullWidthPx = 1000f, wrapMode = "right"))
    }

    @Test
    fun v340OfficeCodecAndInlineDocBlocksRoundTrip() {
        val docxBytes = OfficeCodec.buildDocxBytes("# 季度纪要\n\n重点工作说明\n\n| 项目 | 状态 |\n| --- | --- |\n| 润记 | 已完成 |")
        val parsedDocx = OfficeCodec.parseBytes(docxBytes, "季度纪要.docx", OfficeCodec.DOCX_MIME)
        assertTrue(parsedDocx.editable)
        assertEquals("doc", parsedDocx.docKind)
        assertTrue(parsedDocx.blocks.any { it.type == "h1" && it.text == "季度纪要" })
        assertTrue(parsedDocx.blocks.any { it.type == "table" && it.rows[1] == listOf("润记", "已完成") })

        val xlsxBytes = OfficeCodec.buildXlsxBytes(
            listOf(
                OfficeSheetData("预算", listOf(listOf("科目", "预算额"), listOf("服务器", "2800.5"))),
                OfficeSheetData("人员", listOf(listOf("姓名", "角色"), listOf("李明", "研发"))),
            )
        )
        val parsedXlsx = OfficeCodec.parseBytes(xlsxBytes, "预算表.xlsx", OfficeCodec.XLSX_MIME)
        assertEquals("sheet", parsedXlsx.docKind)
        assertEquals(2, parsedXlsx.sheets.size)
        assertEquals(listOf("服务器", "2800.5"), parsedXlsx.sheets[0].rows[1])

        val pptxBytes = OfficeCodec.buildPptxBytes(
            listOf(
                OfficeSlideData("产品路线图", "第一阶段\n第二阶段"),
                OfficeSlideData("总结", "多端加密同步"),
            )
        )
        val parsedPptx = OfficeCodec.parseBytes(pptxBytes, "路线图.pptx", OfficeCodec.PPTX_MIME)
        assertEquals("ppt", parsedPptx.docKind)
        assertEquals(2, parsedPptx.slides.size)
        assertEquals("产品路线图", parsedPptx.slides[0].title)

        val docMd = "前文段落\n![文档](doc://doc-001)\n后文段落"
        val blocks = parseNoteBodyBlocks(docMd)
        assertEquals("doc-001", (blocks[1] as NoteBodyBlock.Doc).docId)
        assertEquals(docMd, serializeNoteBodyBlocks(blocks))
        val html = markdownToHtml(docMd)
        assertTrue("data-doc-id=\"doc-001\"" in html)
        assertTrue("doc://doc-001" in htmlToMarkdown(html))
    }

    private fun buildSyntheticOle2MsDoc(asciiPart: String, unicodePart: String): ByteArray {
        val cp0 = 0
        val cp1 = asciiPart.length
        val cp2 = cp1 + unicodePart.length

        val wordStream = ByteArray(4608)
        fun putU16(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        fun putI32(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
            buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }

        putU16(wordStream, 0x00, 0xA5EC)
        putU16(wordStream, 0x02, 0x00C1)
        putU16(wordStream, 0x0A, 0x0200)
        putU16(wordStream, 0x20, 14)
        putU16(wordStream, 0x3E, 22)
        putI32(wordStream, 0x4C, cp2)
        putU16(wordStream, 0x98, 93)

        val bAscii = asciiPart.toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(bAscii, 0, wordStream, 2048, bAscii.size)
        val bUni = unicodePart.toByteArray(Charsets.UTF_16LE)
        System.arraycopy(bUni, 0, wordStream, 2560, bUni.size)

        val plc = ByteArray(12 + 16)
        putI32(plc, 0, cp0)
        putI32(plc, 4, cp1)
        putI32(plc, 8, cp2)
        putI32(plc, 12 + 2, (2048 * 2) or 0x40000000)
        putI32(plc, 20 + 2, 2560)

        val clx = ByteArray(5 + plc.size)
        clx[0] = 0x02
        putI32(clx, 1, plc.size)
        System.arraycopy(plc, 0, clx, 5, plc.size)

        val tblStream = ByteArray(64 + clx.size)
        System.arraycopy(clx, 0, tblStream, 64, clx.size)
        putI32(wordStream, 0x1A2, 64)
        putI32(wordStream, 0x1A6, clx.size)

        val secSize = 512
        val miniStream = tblStream.copyOf(secSize)
        val nMini = (tblStream.size + 63) / 64
        val miniFat = ByteArray(secSize) { 0xFF.toByte() }
        for (m in 0 until nMini) {
            putI32(miniFat, m * 4, if (m + 1 < nMini) m + 1 else -2)
        }

        val fat = ByteArray(secSize) { 0xFF.toByte() }
        putI32(fat, 0 * 4, -3)
        putI32(fat, 1 * 4, -2)
        putI32(fat, 2 * 4, -2)
        putI32(fat, 3 * 4, -2)
        for (s in 4..12) {
            putI32(fat, s * 4, if (s < 12) s + 1 else -2)
        }

        fun dirEntry(name: String, objType: Int, startSec: Int, size: Int): ByteArray {
            val ent = ByteArray(128)
            val nb = "$name\u0000".toByteArray(Charsets.UTF_16LE)
            System.arraycopy(nb, 0, ent, 0, nb.size)
            putU16(ent, 0x40, nb.size)
            ent[0x42] = objType.toByte()
            ent[0x43] = 1
            putI32(ent, 0x44, -1)
            putI32(ent, 0x48, -1)
            putI32(ent, 0x4C, if (objType == 5) 1 else -1)
            putI32(ent, 0x74, startSec)
            putI32(ent, 0x78, size)
            return ent
        }

        val dirSec = dirEntry("Root Entry", 5, 3, miniStream.size) +
            dirEntry("WordDocument", 2, 4, wordStream.size) +
            dirEntry("1Table", 2, 0, tblStream.size) +
            ByteArray(128)

        val hdr = ByteArray(secSize)
        val magic = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
        System.arraycopy(magic, 0, hdr, 0, 8)
        putU16(hdr, 0x18, 0x003E)
        putU16(hdr, 0x1A, 0x0003)
        putU16(hdr, 0x1C, 0xFFFE)
        putU16(hdr, 0x1E, 9)
        putU16(hdr, 0x20, 6)
        putI32(hdr, 0x2C, 1)
        putI32(hdr, 0x30, 1)
        putI32(hdr, 0x38, 4096)
        putI32(hdr, 0x3C, 2)
        putI32(hdr, 0x40, 1)
        putI32(hdr, 0x44, -2)
        putI32(hdr, 0x48, 0)
        for (k in 0 until 109) {
            putI32(hdr, 0x4C + k * 4, if (k == 0) 0 else -1)
        }
        return hdr + fat + dirSec + miniFat + miniStream + wordStream
    }

    @Test
    fun v341LegacyDocOle2RtfXmlHtmlAndUpgradeRoundTrip() {
        val oleDoc = buildSyntheticOle2MsDoc(
            "Quarterly Summary\r",
            "核心进展：\u0013 HYPERLINK \"https://example.com\" \u0014项目主页\u0015\r端\u0007状态\u0007\u0007安卓\u0007已支持\u0007\u0007末尾结论\r",
        )
        val parsed = OfficeCodec.parseBytes(oleDoc, "旧版报告.doc", OfficeCodec.DOC_LEGACY_MIME)
        assertTrue(parsed.editable)
        assertEquals("doc", parsed.docKind)
        assertTrue(!parsed.externalOnly)
        assertTrue("Quarterly Summary" in parsed.editableText)
        assertTrue("核心进展：项目主页" in parsed.editableText)
        assertTrue("HYPERLINK" !in parsed.editableText)
        assertTrue("末尾结论" in parsed.editableText)
        val tbl = parsed.blocks.first { it.type == "table" }
        assertEquals(listOf(listOf("端", "状态"), listOf("安卓", "已支持")), tbl.rows)

        val (upgraded, outMime, outName) = OfficeCodec.buildEditedBytes(
            docKind = "doc",
            fileName = "旧版报告.doc",
            mime = OfficeCodec.DOC_LEGACY_MIME,
            editableText = parsed.editableText + "\n\n补充说明",
        )
        assertEquals(OfficeCodec.DOCX_MIME, outMime)
        assertEquals("旧版报告.docx", outName)
        assertTrue("补充说明" in OfficeCodec.parseBytes(upgraded, outName, outMime).editableText)

        val rtfBytes = (
            "{\\rtf1\\ansi\\ansicpg936{\\fonttbl{\\f0 SimSun;}}" +
                "\\pard \\'d6\\'d0\\'ce\\'c4\\u27979?\\u35797?\\par Next line\\par}"
            ).toByteArray(Charsets.ISO_8859_1)
        val parsedRtf = OfficeCodec.parseBytes(rtfBytes, "通知.doc", OfficeCodec.DOC_LEGACY_MIME)
        assertTrue(parsedRtf.editable)
        assertTrue("中文测试" in parsedRtf.editableText)
        assertTrue("SimSun" !in parsedRtf.editableText)
    }

    @Test
    fun v342VaultZeroCopyAndExceptionInvariants() {
        val dek = VaultCrypto.generateDek()
        val smallPlain = "hello-zero-copy".toByteArray(Charsets.UTF_8)
        val smallBlob = VaultCrypto.encryptEnvelope(smallPlain, dek, kind = VaultCrypto.KIND_CONFIG, fileId = "meta-1", compress = false)
        assertEquals(0, smallBlob[6].toInt() and VaultCrypto.FLAG_COMPRESSED)
        assertArrayEquals(smallPlain, VaultCrypto.decryptEnvelope(smallBlob, dek, expectedKind = VaultCrypto.KIND_CONFIG, fileId = "meta-1"))

        val largePlain = ("重复段落压缩验证-0123456789\n".repeat(80)).toByteArray(Charsets.UTF_8)
        val largeBlob = VaultCrypto.encryptEnvelope(largePlain, dek, kind = VaultCrypto.KIND_NOTE, fileId = "note-zc-1", compress = true)
        assertTrue((largeBlob[6].toInt() and VaultCrypto.FLAG_COMPRESSED) != 0)
        assertArrayEquals(largePlain, VaultCrypto.decryptEnvelope(largeBlob, dek, expectedKind = VaultCrypto.KIND_NOTE, fileId = "note-zc-1"))

        // Pre-Cipher header validation & AAD/tag tamper -> VaultCorruptionException
        try {
            VaultCrypto.decryptEnvelope(ByteArray(20), dek, expectedKind = VaultCrypto.KIND_NOTE, fileId = "note-zc-1")
            fail("Expected VaultCorruptionException on truncated envelope")
        } catch (_: VaultCorruptionException) {
        }

        try {
            VaultCrypto.decryptEnvelope(largeBlob, dek, expectedKind = VaultCrypto.KIND_ASSET, fileId = "note-zc-1")
            fail("Expected VaultCorruptionException on kind mismatch")
        } catch (_: VaultCorruptionException) {
        }

        try {
            VaultCrypto.decryptEnvelope(largeBlob, dek, expectedKind = VaultCrypto.KIND_NOTE, fileId = "wrong-id")
            fail("Expected VaultCorruptionException on AAD mismatch")
        } catch (_: VaultCorruptionException) {
        }

        val tamperedTag = largeBlob.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0x55).toByte() }
        try {
            VaultCrypto.decryptEnvelope(tamperedTag, dek, expectedKind = VaultCrypto.KIND_NOTE, fileId = "note-zc-1")
            fail("Expected VaultCorruptionException on tampered GCM tag")
        } catch (_: VaultCorruptionException) {
        }

        // unwrapDek preserves VaultAuthException on wrong KEK vs VaultCorruptionException on malformed blob
        val kekA = VaultCrypto.generateDek()
        val kekB = VaultCrypto.generateDek()
        val wrapped = VaultCrypto.wrapDek(dek, kekA, vaultId = "vault-1", authMode = "password")
        assertArrayEquals(dek, VaultCrypto.unwrapDek(wrapped, kekA, vaultId = "vault-1", authMode = "password"))
        try {
            VaultCrypto.unwrapDek(wrapped, kekB, vaultId = "vault-1", authMode = "password")
            fail("Expected VaultAuthException on wrong KEK")
        } catch (_: VaultAuthException) {
        }
        try {
            VaultCrypto.unwrapDek(WrappedDek(nonce = "not-valid-base64!!!", ciphertext = "bad"), kekA, vaultId = "vault-1", authMode = "password")
            fail("Expected VaultCorruptionException on malformed wrapped DEK")
        } catch (_: VaultCorruptionException) {
        }
    }

    @Test
    fun v342SyncStateQuarantineAndOrphanAssetGraceWindow() {
        val dir = tmpDir.newFolder("vault_v342_gc")
        val vm = VaultManager(dir)
        vm.initVault("password", "pass1234")

        // Quarantine corrupted sync_state.enc on loadSyncState()
        val syncFile = File(dir, "sync_state.enc")
        syncFile.writeBytes("corrupted-envelope-bytes".toByteArray(Charsets.UTF_8))
        assertNull(vm.loadSyncState())
        assertFalse(syncFile.exists())
        val quarantined = dir.listFiles()?.filter { it.name.startsWith("sync_state.enc.corrupt.") }.orEmpty()
        assertEquals(1, quarantined.size)

        // Fresh uncommitted orphan asset is protected within 300s grace window, pruned with 0ms default
        val (uncommittedId, savedMime) = vm.saveAsset(byteArrayOf(1, 2, 3, 4, 5), "image/png")
        assertEquals("image/png", savedMime)
        val uncommittedFile = File(File(dir, "assets"), "$uncommittedId.rna")
        assertTrue(uncommittedFile.isFile)
        val nowMs = uncommittedFile.lastModified()
        assertEquals(0, vm.pruneOrphanAssets(uncommittedGraceMs = 300_000L, nowMs = nowMs + 10_000L))
        assertTrue(uncommittedFile.isFile)

        // Committed asset on a permanently deleted note is evicted immediately even with 300s grace active
        val (committedId, _) = vm.saveAsset(byteArrayOf(9, 8, 7, 6), "image/jpeg")
        val committedFile = File(File(dir, "assets"), "$committedId.rna")
        val createdNote = vm.createNote(
            type = "text",
            title = "带图笔记",
            content = buildJsonObject {
                put("markdown", "![图片](asset://$committedId)")
                put("html", "")
            },
        )
        vm.deleteNote(createdNote.id, permanent = true)
        assertFalse(committedFile.exists())
        assertTrue(uncommittedFile.exists())

        // Default pruneOrphanAssets() (uncommittedGraceMs = 0L) cleans remaining orphan immediately
        assertEquals(1, vm.pruneOrphanAssets())
        assertFalse(uncommittedFile.exists())
    }

    @Test
    fun v342CodeAngleBracketMarkdownAndRichExport() {
        val mdSource = buildString {
            appendLine("# 泛型代码测试")
            appendLine()
            appendLine("行内泛型 `Map<String, List<Int>>` 与比较 `a < b && c > d` 保留。")
            appendLine()
            appendLine("```kotlin")
            appendLine("fun parse(items: List<Pair<String, Int>>): Result<Boolean> {")
            appendLine("    return if (items.size < 10 && items.size > 0) Result.success(true) else Result.success(false)")
            appendLine("}")
            appendLine("```")
        }.trim()

        val html = markdownToHtml(mdSource)
        val roundTripped = htmlToMarkdown(html)
        assertTrue("`Map<String, List<Int>>`" in roundTripped)
        assertTrue("`a < b && c > d`" in roundTripped)
        assertTrue("List<Pair<String, Int>>" in roundTripped)
        assertTrue("Result<Boolean>" in roundTripped)
        assertTrue("items.size < 10 && items.size > 0" in roundTripped)

        val clip = VoiceClipData(
            id = "vc-demo",
            title = "架构评审录音",
            durationMs = 65_000L,
            summaryNote = "确认单次分配加密方案",
            annotations = listOf(VoiceAnnotation(id = "a1", timestampMs = 12_000L, text = "重点核对边界")),
            transcript = "这里是转写正文",
            translation = VoiceTranslation(targetLang = "en", text = "Transcript body here"),
        )
        val docInline = DocAttachmentData(
            id = "doc-inline",
            assetId = "a".repeat(64),
            fileName = "季度方案.docx",
            mime = OfficeCodec.DOCX_MIME,
            docKind = "doc",
            summary = "核心里程碑摘要",
        )
        val docExtra = DocAttachmentData(
            id = "doc-extra",
            assetId = "b".repeat(64),
            fileName = "附录预算.xlsx",
            mime = OfficeCodec.XLSX_MIME,
            docKind = "sheet",
        )
        val richNote = Note(
            id = "note-rich-export",
            type = "text",
            title = "评审汇总",
            content = buildJsonObject {
                put("markdown", "开篇说明\n\n![季度方案](doc://doc-inline)\n\n![评审录音](voice://vc-demo)")
                put("html", "")
                put("voiceClips", buildJsonArray { add(encodeVoiceNoteContent(clip, includeClipMeta = true)) })
                put("docAttachments", buildJsonArray {
                    add(encodeDocAttachmentJson(docInline))
                    add(encodeDocAttachmentJson(docExtra))
                })
                put("embeds", buildJsonArray {
                    add(buildJsonObject {
                        put("sourceNoteId", "diag-1")
                        put("type", "mindmap")
                        put("title", "系统导图")
                    })
                })
            },
        )

        val (searchIdx, _) = extractSearchAndExcerpt(richNote)
        assertTrue("确认单次分配加密方案" in searchIdx)

        val exported = exportNoteAsMarkdown(richNote)
        assertTrue("> **[文档]** 季度方案.docx" in exported)
        assertTrue("核心里程碑摘要" in exported)
        assertTrue("> **[语音]** 架构评审录音（01:05）" in exported)
        assertTrue("确认单次分配加密方案" in exported)
        assertTrue("> - **[00:12]** 重点核对边界" in exported)
        assertTrue("这里是转写正文" in exported)
        assertTrue("Transcript body here" in exported)
        assertTrue("> **[文档]** 附录预算.xlsx" in exported)
        assertTrue("## 关联图示" in exported)
        assertTrue("- 系统导图（思维导图）" in exported)
    }

    @Test
    fun v342OfficeMediaSkipAndSheetGridBounds() {
        val baseDocx = OfficeCodec.buildDocxBytes("# 媒体跳过验证\n\n包含大图附件但仅解析正文")
        val docxWithHugeMedia = ByteArrayOutputStream().use { bos ->
            ZipOutputStream(bos).use { zos ->
                ZipInputStream(ByteArrayInputStream(baseDocx)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        zos.putNextEntry(ZipEntry(entry.name))
                        zis.copyTo(zos)
                        zos.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                zos.putNextEntry(ZipEntry("word/media/huge_image.bin"))
                val chunk = ByteArray(64 * 1024)
                repeat(416) { zos.write(chunk) } // > 26 MB uncompressed media entry (> MAX_XML_ENTRY_BYTES)
                zos.closeEntry()
            }
            bos.toByteArray()
        }
        val parsedDocx = OfficeCodec.parseBytes(docxWithHugeMedia, "大图文档.docx", OfficeCodec.DOCX_MIME)
        assertTrue(parsedDocx.editable)
        assertTrue("包含大图附件但仅解析正文" in parsedDocx.editableText)

        val tallCsv = buildString {
            for (r in 1..2005) {
                append("R").append(r).append(",V").append(r).append('\n')
            }
        }.toByteArray(Charsets.UTF_8)
        val parsedTall = OfficeCodec.parseBytes(tallCsv, "超长表.csv", "text/csv")
        assertEquals(OfficeCodec.MAX_SHEET_ROWS, parsedTall.sheets[0].rows.size)
        assertFalse(parsedTall.editable)

        val wideCsv = ((1..70).joinToString(",") { "C$it" } + "\n" + (1..70).joinToString(",") { "$it" })
            .toByteArray(Charsets.UTF_8)
        val parsedWide = OfficeCodec.parseBytes(wideCsv, "超宽表.csv", "text/csv")
        assertEquals(OfficeCodec.MAX_SHEET_COLS, parsedWide.sheets[0].rows[0].size)
        assertFalse(parsedWide.editable)
    }

    @Test
    fun v343DefaultDisabledBuiltinRelaysAndCnUnlock() = runBlocking {
        assertEquals("", RelayConfig.unsealBuiltinRelayUri())
        assertTrue(RelayConfig.unsealCnBuiltinRelayUri().isNotEmpty())
        assertTrue(RelayConfig.hasBuiltinRelay())

        val defaultOcr = OcrConfig(mode = "builtin")
        assertFalse(defaultOcr.configured)
        val ocrPing = OcrClient.ping(defaultOcr)
        assertFalse(ocrPing.ok)
        assertEquals("连接失败", ocrPing.error)

        val cnOcr = OcrConfig(mode = "builtin_cn")
        assertTrue(cnOcr.configured)
        val (ocrHost, ocrPort) = cnOcr.effectiveEndpoint()
        assertTrue(ocrHost.isNotBlank())
        assertEquals(OcrClient.BUILTIN_OCR_PORT, ocrPort)

        // v3.4.4 Voice & Translation default-disabled ("builtin") & "builtin_cn" unlock
        val mockSrv = MockWebServer()
        mockSrv.start()
        try {
            val defaultVoice = VoiceConfig(host = mockSrv.hostName, port = mockSrv.port, mode = "builtin")
            assertFalse(defaultVoice.configured)
            assertEquals("" to DEFAULT_VOICE_PORT, defaultVoice.effectiveEndpoint())
            val voicePing = VoiceClient.ping(defaultVoice)
            assertFalse(voicePing.ok)
            assertEquals("连接失败", voicePing.error)
            val voiceAsr = VoiceClient.transcribeBytes(byteArrayOf(1, 2, 3, 4), "audio/mp4", defaultVoice)
            assertFalse(voiceAsr.ok)
            assertEquals("连接失败", voiceAsr.error)
            val voiceTr = VoiceClient.translateText("测试文本", "en", "auto", defaultVoice)
            assertFalse(voiceTr.ok)
            assertEquals("连接失败", voiceTr.error)
            assertEquals(0, mockSrv.requestCount)
        } finally {
            mockSrv.shutdown()
        }

        assertTrue(VoiceClient.hasBuiltinVoice())
        val cnVoice = VoiceConfig(mode = "builtin_cn")
        assertTrue(cnVoice.configured)
        val (voiceHost, voicePort) = cnVoice.effectiveEndpoint()
        assertTrue(voiceHost.isNotBlank())
        assertEquals(VoiceClient.BUILTIN_VOICE_PORT, voicePort)
        assertEquals(VoiceClient.unsealBuiltinEndpoint(), cnVoice.effectiveEndpoint())

        val vDir = tmpDir.newFolder("vault_v344_voice")
        val vm = VaultManager(vDir, kdfIterations = 1_000)
        vm.initVault("local")
        assertEquals("builtin", vm.getConfig().voice.mode)
        assertFalse(vm.getConfig().voice.configured)
        val savedVoiceCn = vm.saveVoiceConfig("192.168.1.99", 18630, mode = "builtin_cn")
        assertEquals("builtin_cn", savedVoiceCn.mode)
        assertTrue(savedVoiceCn.configured)
        val savedVoiceDef = vm.saveVoiceConfig("", 18630, mode = "builtin")
        assertEquals("builtin", savedVoiceDef.mode)
        assertFalse(savedVoiceDef.configured)
    }
}
