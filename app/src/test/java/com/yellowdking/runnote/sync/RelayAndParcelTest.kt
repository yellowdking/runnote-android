package com.yellowdking.runnote.sync

import com.yellowdking.runnote.data.VaultManager
import com.yellowdking.runnote.data.computeNoteContentHash
import com.yellowdking.synctool.envelope.BlobDescriptor
import com.yellowdking.synctool.envelope.DeviceCard
import com.yellowdking.synctool.envelope.Manifest
import com.yellowdking.synctool.envelope.ReceivedBlob
import com.yellowdking.synctool.envelope.ReceivedParcel
import com.yellowdking.synctool.envelope.SenderInfo
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RelayAndParcelTest {
    private lateinit var tempDir: File
    private lateinit var vault: VaultManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("runnote_sync_test_").toFile()
        vault = VaultManager(File(tempDir, "vault"))
        vault.initVault("local")
    }

    @After
    fun tearDown() {
        vault.forceClearMemory()
        tempDir.deleteRecursively()
    }

    @Test
    fun officialRelayUnsealsAndValidatesInMemory() = runBlocking {
        assertTrue(RelayConfig.hasBuiltinRelay())
        assertEquals("", RelayConfig.unsealBuiltinRelayUri())
        val cnUri = RelayConfig.unsealCnBuiltinRelayUri()
        assertTrue(cnUri.startsWith("synctool://relay"))
        assertTrue(RelayConfig.isValidRelayUri(cnUri))

        val cnHost = listOf("62", "234", "66", "51").joinToString(".")
        val redactedCn = RelayConfig.redactSecrets(cnUri)
        assertFalse(redactedCn.contains(cnHost))
        assertTrue(redactedCn.contains("#k=***"))

        // Default RelayMode.BUILTIN is disabled by default and fails tests/sync cleanly with "连接失败"
        val engine = SyncEngine(vault, File(tempDir, "sync_default_disabled").apply { mkdirs() })
        try {
            val st = engine.getRelayStatus()
            assertEquals(RelayMode.BUILTIN, st.mode)
            assertFalse(st.configured)
            assertTrue(st.hasBuiltin)

            val pingRes = engine.ping()
            assertFalse(pingRes.ok)
            assertEquals("连接失败", pingRes.error)

            val defSwitch = engine.useDefaultRelay("测试终端")
            assertTrue(defSwitch.ok)
            assertEquals(0L, defSwitch.latencyMs)
            assertEquals("未配置中继", defSwitch.statusText)
            assertEquals("测试终端", engine.getRelayStatus().deviceLabel)
            assertFalse(engine.getRelayStatus().configured)

            val oobB64 = com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(ByteArray(16) { 1 })
            val keyB64 = com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(ByteArray(32) { 2 })
            val embeddedPair = "synctool://pair?v=1&r=ABCD2345&m=1&p=pair&u=https%3A%2F%2Fexample.com%3A54843#s=$oobB64&k=$keyB64"
            val pairRes = engine.pairAccept(embeddedPair)
            assertTrue(pairRes.isFailure)
            assertEquals("连接失败", pairRes.exceptionOrNull()?.message)

            val inboxRes = engine.listInbox()
            assertTrue(inboxRes.isFailure)
            assertEquals("连接失败", inboxRes.exceptionOrNull()?.message)
        } finally {
            engine.close()
        }
    }

    @Test
    fun extractRelayUriAndPairInputHandleQuotesAndNoise() {
        val rawRelay = "  export RELAY='synctool://relay?v=1&u=https%3A%2F%2Fexample.com%3A54843#k=abc123'; "
        assertEquals(
            "synctool://relay?v=1&u=https%3A%2F%2Fexample.com%3A54843#k=abc123",
            RelayConfig.extractRelayUri(rawRelay),
        )
        assertEquals("", RelayConfig.extractRelayUri("https://example.com"))

        val rawPair = "请打开 \"synctool://pair?v=1&r=ABCD1234&m=2&p=pair#s=secret99\"。"
        assertEquals(
            "synctool://pair?v=1&r=ABCD1234&m=2&p=pair#s=secret99",
            RelayConfig.extractPairInput(rawPair),
        )
        assertEquals("ABCD-EFGH", RelayConfig.extractPairInput("  `ABCD-EFGH`  "))
    }

    @Test
    fun redactSecretsMasksKeysAndTokens() {
        val raw = "synctool://relay?v=1&u=https://x#k=supersecretvalue123"
        val redacted = RelayConfig.redactSecrets(raw)
        assertFalse(redacted.contains("supersecretvalue123"))
        assertTrue(redacted.contains("#k=***"))
    }

    @Test
    fun parcelEncodeDecodeAndThreeWayMergeRoundTrip() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val (assetId, _) = vault.saveAsset(pngBytes, "image/png")

        val created = vault.createNote(
            type = "text",
            title = "同步测试笔记",
            tags = listOf("Android", "Windows"),
            content = buildJsonObject {
                put("html", "<p>你好 <strong>世界</strong></p><figure data-asset-id=\"$assetId\"><img data-asset-id=\"$assetId\"/></figure>")
                put("embeds", buildJsonArray {})
            },
        )
        vault.updateNoteOcrText(created.id, "识别文本内容")

        val encoded = ParcelCodec.encodeNoteParcel(
            note = created,
            ocrText = vault.getNoteOcrText(created.id),
            originDeviceId = "0123456789abcdef0123456789abcdef",
            assetLoader = { aid -> vault.getAssetBytes(aid) },
        )

        assertEquals(RelayConfig.SYNCTOOL_APP_ID, encoded.parcelInput.appId)
        assertEquals(RelayConfig.SYNCTOOL_SCHEMA, encoded.parcelInput.schema)
        assertEquals(2, encoded.parcelInput.blobs.size)
        assertEquals("note.json", encoded.parcelInput.blobs[0].name)
        assertTrue(encoded.parcelInput.blobs[1].name.startsWith("asset_0_${assetId.take(12)}"))
        assertEquals(1, encoded.inlineMeta.assetCount)
        assertEquals("识别文本内容", encoded.inlineMeta.ocrText)

        // Verify markdown was populated for cross-platform interoperability
        val noteJsonBytes = encoded.parcelInput.blobs[0].openStream().first.readBytes()
        val exportedNote = com.yellowdking.runnote.data.RunNoteJson.decodeFromString(
            com.yellowdking.runnote.data.Note.serializer(),
            String(noteJsonBytes, Charsets.UTF_8),
        )
        val md = exportedNote.content["markdown"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(md.contains("**世界**"))
        assertEquals(computeNoteContentHash(exportedNote), encoded.inlineMeta.contentHash)

        // Simulate receiving this parcel on another vault
        val peerVault = VaultManager(File(tempDir, "peer_vault"))
        peerVault.initVault("local")
        try {
            val parcelStage = File(tempDir, "recv_stage").apply { mkdirs() }
            val receivedBlobs = encoded.parcelInput.blobs.mapIndexed { idx, blobInput ->
                val f = File(parcelStage, blobInput.name)
                f.writeBytes(blobInput.openStream().first.readBytes())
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
                msgId = "abcdef0123456789abcdef0123456789",
                appId = RelayConfig.SYNCTOOL_APP_ID,
                schema = RelayConfig.SYNCTOOL_SCHEMA,
                createdAt = 1_700_000_000L,
                sender = SenderInfo(
                    deviceId = "0123456789abcdef0123456789abcdef",
                    label = "润记 Windows",
                    platform = "windows",
                ),
                inlinePayload = encoded.parcelInput.inlinePayload,
                blobs = receivedBlobs.map { it.descriptor },
            )
            val receivedParcel = ReceivedParcel(
                itemId = "item_1",
                manifest = manifest,
                blobs = receivedBlobs,
            )

            // 1. New note -> created
            val res1 = ParcelCodec.importReceivedParcel(peerVault, receivedParcel)
            assertNotNull(res1)
            assertEquals("created", res1!!.action)
            assertEquals("同步测试笔记", res1.note.title)
            val (peerAssetBytes, _) = peerVault.getAssetBytes(assetId)
            assertArrayEquals(pngBytes, peerAssetBytes)

            // 2. Identical re-delivery -> unchanged
            val res2 = ParcelCodec.importReceivedParcel(peerVault, receivedParcel)
            assertEquals("unchanged", res2!!.action)

            // 3. Concurrent edit on both sides -> conflict copy preserved
            val peerNote = peerVault.getNote(created.id)
            peerVault.saveNote(
                peerNote.copy(
                    title = "Android 本地修改",
                    updatedAt = "2099-01-01T00:00:00Z",
                    content = buildJsonObject {
                        put("html", "<p>Android 新内容</p>")
                        put("embeds", buildJsonArray {})
                    },
                )
            )
            val res3 = ParcelCodec.importReceivedParcel(
                peerVault,
                receivedParcel.copy(itemId = "item_2"),
            )
            assertEquals("conflict", res3!!.action)
            assertNotNull(res3.conflictCopy)
            assertTrue(res3.conflictCopy!!.title.endsWith("（冲突副本）"))
        } finally {
            peerVault.forceClearMemory()
        }
    }

    @Test
    fun vaultKeyStorePersistsEncryptedStateAcrossReload() = runBlocking {
        val ks1 = VaultKeyStore(vault)
        val seed1 = ks1.loadOrCreateMasterSeed()
        ks1.setLocalLabel("测试手机")
        ks1.setRelaySettings(RelayMode.CUSTOM, "synctool://relay?v=1&u=https%3A%2F%2Fexample.com#k=secret")
        ks1.putDevice(
            DeviceCard(
                deviceId = "0123456789abcdef0123456789abcdef",
                label = "润记 Windows",
                platform = "windows",
                signPk = "pk1",
                kemPk = "kem1",
                issuedAt = 100L,
                cardSig = "sig1",
                pairedAt = 200L,
            )
        )
        ks1.clearMemory()

        val ks2 = VaultKeyStore(vault)
        val seed2 = ks2.loadOrCreateMasterSeed()
        assertArrayEquals(seed1, seed2)
        assertEquals("测试手机", ks2.getLocalLabel())
        val (mode, customUri) = ks2.getRelaySettings()
        assertEquals(RelayMode.CUSTOM, mode)
        assertEquals("synctool://relay?v=1&u=https%3A%2F%2Fexample.com#k=secret", customUri)
        val devices = ks2.listDevices()
        assertEquals(1, devices.size)
        assertEquals("润记 Windows", devices[0].label)
    }

    @Test
    fun importTextParcelBackfillsMissingEmbedsAndSupportsTopology() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 7, 8, 9)
        val (assetId, _) = vault.saveAsset(pngBytes, "image/png")

        // Simulate Windows sending HTML/Markdown referencing inline assetId + 1 real linked diagram embed
        val winNote = com.yellowdking.runnote.data.Note(
            id = "win-text-embeds-test",
            type = "text",
            title = "Windows 内嵌图",
            content = buildJsonObject {
                put("html", "<p>正文</p><figure data-asset-id=\"$assetId\"><img data-asset-id=\"$assetId\" /></figure>")
                put("markdown", "正文\n![image](asset://$assetId)")
                put("embeds", buildJsonArray {
                    add(buildJsonObject {
                        put("id", "emb-diag-1")
                        put("sourceNoteId", "topo-src-01")
                        put("type", "topology")
                        put("title", "核心网络")
                        put("assetId", assetId)
                    })
                })
            },
        )
        val encoded = ParcelCodec.encodeNoteParcel(
            note = winNote,
            originDeviceId = "0123456789abcdef0123456789abcdef",
            assetLoader = { aid -> vault.getAssetBytes(aid) },
        )

        val peerVault = VaultManager(File(tempDir, "peer_embeds_vault"))
        peerVault.initVault("local")
        try {
            val stage = File(tempDir, "stage_embeds").apply { mkdirs() }
            val receivedBlobs = encoded.parcelInput.blobs.mapIndexed { idx, blobInput ->
                val f = File(stage, blobInput.name)
                f.writeBytes(blobInput.openStream().first.readBytes())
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
                msgId = "1234567890abcdef1234567890abcdef",
                appId = RelayConfig.SYNCTOOL_APP_ID,
                schema = RelayConfig.SYNCTOOL_SCHEMA,
                createdAt = 1_700_000_000L,
                sender = SenderInfo("0123456789abcdef0123456789abcdef", "润记 Windows", "windows"),
                inlinePayload = encoded.parcelInput.inlinePayload,
                blobs = receivedBlobs.map { it.descriptor },
            )
            val res = ParcelCodec.importReceivedParcel(peerVault, ReceivedParcel("item_e1", manifest, receivedBlobs))
            assertNotNull(res)
            val embeds = res!!.note.content["embeds"] as? kotlinx.serialization.json.JsonArray
            assertNotNull(embeds)
            assertEquals(1, embeds!!.size)
            val diag = com.yellowdking.runnote.data.parseLinkedDiagramEmbeds(res.note.content)
            assertEquals(1, diag.size)
            assertEquals("topo-src-01", diag[0].sourceNoteId)
            assertEquals("核心网络", diag[0].title)
        } finally {
            peerVault.forceClearMemory()
        }

        // Topology note round-trip
        val topoNote = vault.createNote(
            type = "topology",
            title = "机房拓扑",
            content = buildJsonObject {
                put("gridSnap", true)
                put("nodes", buildJsonArray {})
                put("links", buildJsonArray {})
                put("groups", buildJsonArray {})
            },
        )
        val topoParcel = ParcelCodec.encodeNoteParcel(topoNote)
        assertEquals("topology", topoParcel.inlineMeta.noteType)
        assertEquals(RelayConfig.SYNCTOOL_SCHEMA, topoParcel.parcelInput.schema)
    }

    @Test
    fun synctoolGoldenVectorsAndOneshotEmbeddedRelayParsing() {
        // Golden vector 01_seed_and_keys.json verification
        val seed = com.yellowdking.synctool.crypto.KeysAndAuth.fromHex(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        )
        val devKeys = com.yellowdking.synctool.crypto.KeysAndAuth.deriveDeviceKeys(seed)
        try {
            assertEquals("1cf12ad9271e4f1c067a6758d4a79e12", devKeys.deviceId)
            assertEquals(
                "Fbu9bHQVDW0kPrKBtrR7kcBL9MwhENnTmLDSwjM-rf0",
                com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(devKeys.signPub),
            )
            assertEquals(
                "vYmuNGpWCGZ6zlut0sO3cfm9e-6HSu6VeJr8OlJasHw",
                com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(devKeys.kemPubBytes),
            )
            val relayOrigin = com.yellowdking.synctool.crypto.KeysAndAuth.canonicalRelayOrigin("https://relay.example.com")
            assertEquals("https://relay.example.com:443", relayOrigin)
            val relayId = com.yellowdking.synctool.crypto.KeysAndAuth.deriveRelayId(relayOrigin)
            assertEquals("2188d670c18c6408c59b703fe785a189", relayId)
            val mbx = devKeys.deriveMailboxKeys(relayId)
            try {
                assertEquals("23ac4c8ef70fd04382436e5d1c5d724b", mbx.mailboxId)
                assertEquals(
                    "FdCa_Frew3EnZqFRNlQz9nwgldFYmeYpoo6-MJxzZv8",
                    com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(mbx.authPub),
                )
            } finally {
                mbx.zero()
            }
            val cardSig = com.yellowdking.synctool.crypto.KeysAndAuth.signDeviceCard(
                devKeys.signSeed,
                devKeys.kemPubBytes,
                1764246000L,
            )
            assertEquals(
                "MS8Rn9whr_8Y9oZnRboQavRm6N5cqmPDF34xnDCZw_FSeKpU6TFxaUW5nlu9n0VlD9JTuZe6Doj-MLcMdS98Ag",
                com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(cardSig),
            )
            com.yellowdking.synctool.crypto.KeysAndAuth.verifyDeviceCard(
                devKeys.deviceId,
                devKeys.signPub,
                devKeys.kemPubBytes,
                1764246000L,
                cardSig,
            )
        } finally {
            devKeys.zero()
        }

        // synctool://oneshot & --include-relay embedded profile extraction
        val oobB64 = com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(ByteArray(16) { (it + 1).toByte() })
        val keyB64 = com.yellowdking.synctool.crypto.KeysAndAuth.b64uEncode(ByteArray(32) { (it + 5).toByte() })
        val oneshotUri = "synctool://oneshot?v=1&r=ABCD2345&m=1&p=oneshot&u=https%3A%2F%2Fexample.com%3A54843#s=$oobB64&k=$keyB64"
        assertEquals(oneshotUri, RelayConfig.extractPairInput("  请接收: \"$oneshotUri\" "))

        val embedded = RelayConfig.extractEmbeddedRelayProfile(oneshotUri)
        assertNotNull(embedded)
        assertEquals("https://example.com:54843", embedded!!.endpoint)
        assertEquals(keyB64, embedded.accessKey)

        val (parsedRoom, parsedOob) = parseRoomInputCompat(oneshotUri)
        assertEquals("ABCD2345", parsedRoom)
        assertEquals(16, parsedOob.size)

        val (codeRoom, codeOob) = parseRoomInputCompat("abcd-2345")
        assertEquals("ABCD2345", codeRoom)
        assertEquals(0, codeOob.size)
    }

    @Test
    fun synctoolV041ClientHeaderRelayCapsDeployCmdAndErrorMapping() {
        assertEquals(
            "synctool-kotlin/1.0",
            com.yellowdking.synctool.client.SyncTransport.CLIENT_AGENT_HEADER,
        )

        assertTrue(RelayConfig.RELAY_DEPLOY_CMD.contains("-e SYNCTOOL_SPOOL_EPHEMERAL_WRAP=true"))
        assertTrue(RelayConfig.RELAY_DEPLOY_CMD.contains("bbplin/synctool:latest"))

        val capsJson = """
            {
              "proto_v": 1,
              "server_version": "0.5.0",
              "features": ["pipe_v1", "sse_events", "spool_v1", "spool_ephemeral_wrap"],
              "profile": "standard",
              "spool": {
                "enabled": true,
                "spool_ephemeral_wrap": true
              }
            }
        """.trimIndent()
        val caps = com.yellowdking.synctool.envelope.ManifestCodec.json.decodeFromString(
            com.yellowdking.synctool.client.RelayCaps.serializer(),
            capsJson,
        )
        assertEquals("0.5.0", caps.serverVersion)
        assertTrue(caps.spool.spoolEphemeralWrap)
        assertTrue("spool_ephemeral_wrap" in caps.features)

        val defaultCaps = com.yellowdking.synctool.envelope.ManifestCodec.json.decodeFromString(
            com.yellowdking.synctool.client.RelayCaps.serializer(),
            """{"proto_v":1}""",
        )
        assertFalse(defaultCaps.spool.spoolEphemeralWrap)

        val allCodes = listOf(
            com.yellowdking.synctool.envelope.ErrorCode.ERR_BAD_REQUEST,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_REPLAY_DETECTED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_UNAUTHORIZED_TOKEN,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_SPOOL_DISABLED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_DOWNLOAD_LIMIT_EXCEEDED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_NOT_FOUND,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CLOCK_SKEW,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_ROOM_BUSY,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_INVALID_STATE,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CONFLICT,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_ROOM_BURNED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CHUNK_TOO_LARGE,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_OFFLINE_QUOTA_EXCEEDED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_RATE_LIMITED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_PIPE_PEER_TIMEOUT,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_RELAY_UNREACHABLE,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_TLS_PIN_MISMATCH,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_TLS_CERT_INVALID,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_AUTH_FAILED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_HANDSHAKE_TIMEOUT,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_SAS_MISMATCH,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CRYPTO_HANDSHAKE_FAILED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CRYPTO_DECRYPT_FAILED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CRYPTO_SIGNATURE_INVALID,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_STREAM_TRUNCATED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_MSG_REPLAY_DETECTED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_HASH_MISMATCH,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_MANIFEST_INVALID,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_UNSUPPORTED_VERSION,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_DEVICE_UNTRUSTED,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_INTERRUPTED_RESUMABLE,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_URI_INVALID,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_KEYSTORE_ERROR,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_STORAGE_IO,
            com.yellowdking.synctool.envelope.ErrorCode.ERR_CANCELLED,
        )
        for (code in allCodes) {
            val err = com.yellowdking.synctool.envelope.SyncError(
                code = code,
                rawMessage = "internal english detail #k=secret999",
            )
            val mapped = RelayConfig.mapSyncError(err)
            assertTrue("Expected non-blank mapping for $code", mapped.isNotBlank())
            assertFalse("Raw message leaked for $code: $mapped", mapped.contains("internal english detail"))
            assertFalse("Secret leaked for $code: $mapped", mapped.contains("secret999"))
        }
    }

    @Test
    fun profileRenameControlParcelSyncsLabelUpdatesVaultPeersAndIgnoresStale() = runBlocking {
        val peerId = "0123456789abcdef0123456789abcdef"
        val engine = SyncEngine(vault, File(tempDir, "sync_tmp").apply { mkdirs() })
        try {
            engine.keyStore.putDevice(
                DeviceCard(
                    deviceId = peerId,
                    label = "旧电脑名",
                    platform = "windows",
                    signPk = "pk1",
                    kemPk = "kem1",
                    issuedAt = 1_760_000_000L,
                    cardSig = "sig1",
                    inboundTokenId = "dt_old1",
                    pairedAt = 1_760_000_000L,
                )
            )
            val note = vault.createNote(type = "text", title = "跨端改名联动笔记")
            vault.recordNoteSynced(
                noteId = note.id,
                peerId = peerId,
                peerLabel = "旧电脑名",
                peerPlatform = "windows",
                autoPush = true,
            )

            val controlParcel = ParcelCodec.encodeProfileRenameParcel(
                deviceId = peerId,
                label = "新主力 MacBook",
                platform = "macos",
                updatedAtSec = 1_760_000_500L,
            )
            assertEquals(RelayConfig.SYNCTOOL_APP_ID, controlParcel.appId)
            assertEquals("runnote.profile.v1", controlParcel.schema)
            assertTrue(controlParcel.blobs.isEmpty())
            assertTrue(ParcelCodec.isProfileControlSchema(controlParcel.schema))

            val controlManifest = Manifest(
                msgId = "abcdef0123456789abcdef0123456789",
                appId = controlParcel.appId,
                schema = controlParcel.schema,
                createdAt = 1_760_000_500L,
                sender = SenderInfo(deviceId = peerId, label = "新主力 MacBook", platform = "macos"),
                inlinePayload = controlParcel.inlinePayload,
                blobs = emptyList(),
            )
            // Control parcel must never decode as a note
            assertEquals(null, ParcelCodec.decodeReceivedParcel(ReceivedParcel("ctrl_1", controlManifest, emptyList())))

            engine.observeVerifiedSenderManifest(controlManifest)
            assertEquals("新主力 MacBook", engine.keyStore.getDevice(peerId)?.label)
            assertEquals("macos", engine.keyStore.getDevice(peerId)?.platform)
            assertEquals("新主力 MacBook", vault.getNote(note.id).syncMeta.peers[peerId]?.label)

            // Out-of-order older packet must NOT revert label back to old name
            val staleManifest = Manifest(
                msgId = "11111111222222223333333344444444",
                appId = RelayConfig.SYNCTOOL_APP_ID,
                schema = RelayConfig.SYNCTOOL_SCHEMA,
                createdAt = 1_760_000_200L,
                sender = SenderInfo(deviceId = peerId, label = "旧电脑名", platform = "windows"),
                inlinePayload = null,
                blobs = emptyList(),
            )
            engine.observeVerifiedSenderManifest(staleManifest)
            assertEquals("新主力 MacBook", engine.keyStore.getDevice(peerId)?.label)
        } finally {
            engine.close()
        }
    }

    @Test
    fun pruneInactiveDevicesHonorsMigrationClockSkewInboxProtectionAnd7DayCutoff() = runBlocking {
        val activePeerId = "aaaa1111bbbb2222cccc3333dddd4444"
        val idlePeerId = "555566667777888899990000aaaabbbb"
        val baseTs = 1_765_000_000L

        val engine = SyncEngine(vault, File(tempDir, "sync_tmp2").apply { mkdirs() })
        try {
            engine.keyStore.setRelaySettings(RelayMode.CUSTOM, "")
            engine.keyStore.putDevice(
                DeviceCard(
                    deviceId = activePeerId,
                    label = "活跃设备",
                    platform = "windows",
                    signPk = "pkA",
                    kemPk = "kemA",
                    issuedAt = baseTs - 900_000L,
                    cardSig = "sigA",
                    inboundTokenId = "dt_active",
                    pairedAt = baseTs - 900_000L,
                )
            )
            engine.keyStore.putDevice(
                DeviceCard(
                    deviceId = idlePeerId,
                    label = "闲置设备",
                    platform = "ios",
                    signPk = "pkB",
                    kemPk = "kemB",
                    issuedAt = baseTs - 900_000L,
                    cardSig = "sigB",
                    inboundTokenId = "dt_idle",
                    pairedAt = baseTs - 900_000L,
                )
            )
            val note = vault.createNote(type = "text", title = "自动推送测试")
            vault.setNoteAutoPush(note.id, idlePeerId, true)
            assertTrue(vault.getNote(note.id).syncMeta.peers[idlePeerId]?.autoPush == true)

            // 1. Legacy upgrade first-run migration initializes anchor to baseTs instead of surprise-wiping
            val migratedPruned = engine.pruneInactiveDevices(
                force = true,
                nowEpochSec = baseTs,
                protectedSenderIds = emptySet(),
            )
            assertEquals(0, migratedPruned)
            assertEquals(2, engine.keyStore.listDevices().size)

            // Record recent transfer on activePeerId at baseTs + 5 days
            engine.keyStore.recordDeviceTransfer(activePeerId, baseTs + 5L * 86_400L)

            val after7Days = baseTs + 7L * 86_400L + 60L

            // 2. Clock rollback guard (now <= anchor or invalid clock) never prunes
            assertEquals(0, engine.pruneInactiveDevices(force = true, nowEpochSec = baseTs - 100L, protectedSenderIds = emptySet()))
            assertEquals(0, engine.pruneInactiveDevices(force = true, nowEpochSec = 1_600_000_000L, protectedSenderIds = emptySet()))

            // 3. Pending inbox note from idlePeerId protects it from pruning
            assertEquals(
                0,
                engine.pruneInactiveDevices(
                    force = true,
                    nowEpochSec = after7Days,
                    protectedSenderIds = setOf(idlePeerId),
                ),
            )
            assertEquals(2, engine.keyStore.listDevices().size)

            // 4. Once inbox is clear and >= 7 days elapsed without transfer, idlePeerId is revoked & autoPush cleared
            val pruned = engine.pruneInactiveDevices(
                force = true,
                nowEpochSec = after7Days,
                protectedSenderIds = emptySet(),
            )
            assertEquals(1, pruned)
            val remaining = engine.keyStore.listDevices()
            assertEquals(1, remaining.size)
            assertEquals(activePeerId, remaining[0].deviceId)
            assertTrue("dt_idle" in engine.keyStore.listPendingTokenDeletes())
            assertFalse(vault.getNote(note.id).syncMeta.peers[idlePeerId]?.autoPush == true)
        } finally {
            engine.close()
        }
    }

    @Test
    fun responderZeroClickSasRetryAndCancelClosesRelayRoom() = runBlocking {
        val closeReasons = java.util.Collections.synchronizedList(ArrayList<String>())
        val roomMessages = java.util.Collections.synchronizedList(ArrayList<Pair<Int, String>>())
        val activeSockets = java.util.Collections.synchronizedList(ArrayList<java.net.Socket>())
        var seqCounter = 0

        val serverSocket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptThread = Thread(
            {
                while (!serverSocket.isClosed) {
                    val clientSock = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    activeSockets.add(clientSock)
                    Thread(
                        {
                            try {
                                clientSock.use { sock ->
                                    sock.soTimeout = 10_000
                                    val rawIn = java.io.BufferedInputStream(sock.getInputStream())
                                    val headerBuf = java.io.ByteArrayOutputStream()
                                    var state = 0
                                    while (state < 4) {
                                        val b = rawIn.read()
                                        if (b < 0) return@use
                                        headerBuf.write(b)
                                        state = when {
                                            state == 0 && b == '\r'.code -> 1
                                            state == 1 && b == '\n'.code -> 2
                                            state == 1 && b == '\r'.code -> 1
                                            state == 2 && b == '\r'.code -> 3
                                            state == 3 && b == '\n'.code -> 4
                                            state == 3 && b == '\r'.code -> 1
                                            else -> 0
                                        }
                                    }
                                    val headerLines = String(headerBuf.toByteArray(), Charsets.ISO_8859_1).split("\r\n")
                                    val reqParts = headerLines.firstOrNull().orEmpty().split(" ")
                                    if (reqParts.size < 2) return@use
                                    val reqMethod = reqParts[0]
                                    val rawTarget = reqParts[1]
                                    val qIdx = rawTarget.indexOf('?')
                                    val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                                    val query = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
                                    val headersLower = HashMap<String, String>()
                                    for (i in 1 until headerLines.size) {
                                        val line = headerLines[i]
                                        val cIdx = line.indexOf(':')
                                        if (cIdx > 0) {
                                            headersLower[line.substring(0, cIdx).trim().lowercase()] =
                                                line.substring(cIdx + 1).trim()
                                        }
                                    }
                                    val contentLen = headersLower["content-length"]?.toIntOrNull() ?: 0
                                    val bodyBytes = ByteArray(contentLen)
                                    var readOff = 0
                                    while (readOff < contentLen) {
                                        val n = rawIn.read(bodyBytes, readOff, contentLen - readOff)
                                        if (n < 0) break
                                        readOff += n
                                    }
                                    val reqBody = String(bodyBytes, 0, readOff, Charsets.UTF_8)

                                    fun writeHttpResponse(contentType: String, payload: ByteArray) {
                                        val out = sock.getOutputStream()
                                        val head = (
                                            "HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: $contentType\r\n" +
                                                "Content-Length: ${payload.size}\r\n" +
                                                "Connection: close\r\n\r\n"
                                            ).toByteArray(Charsets.ISO_8859_1)
                                        out.write(head)
                                        out.write(payload)
                                        out.flush()
                                    }

                                    if (path.endsWith("/events") && reqMethod == "GET") {
                                        val since = Regex("since=(\\d+)").find(query)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                                        var unseen: List<String> = emptyList()
                                        for (tick in 0 until 20) {
                                            synchronized(roomMessages) {
                                                unseen = roomMessages.filter { it.first > since }.map { it.second }
                                            }
                                            if (unseen.isNotEmpty()) break
                                            try {
                                                Thread.sleep(25L)
                                            } catch (_: InterruptedException) {
                                                break
                                            }
                                        }
                                        if ("mode=sse" in query) {
                                            val sseBytes = buildString {
                                                for (m in unseen) {
                                                    append("event: message\ndata: ").append(m).append("\n\n")
                                                }
                                                if (unseen.isEmpty()) {
                                                    append("event: reconnect\ndata: {}\n\n")
                                                }
                                            }.toByteArray(Charsets.UTF_8)
                                            runCatching { writeHttpResponse("text/event-stream", sseBytes) }
                                            return@use
                                        }
                                        val pollBytes = """{"state":"active","messages":[${unseen.joinToString(",")}]}""".toByteArray(Charsets.UTF_8)
                                        runCatching { writeHttpResponse("application/json", pollBytes) }
                                        return@use
                                    }

                                    var respJson = "{}"
                                    synchronized(roomMessages) {
                                        when {
                                            path == "/v1/caps" || path == "/v1/capabilities" -> {
                                                respJson = """{"proto_v":1,"server_version":"0.5.0","spool":{"enabled":false},"streaming":{"enabled":true}}"""
                                            }
                                            path == "/v1/rooms" && reqMethod == "POST" -> {
                                                val obj = com.yellowdking.runnote.data.RunNoteJson.parseToJsonElement(reqBody).let { it as kotlinx.serialization.json.JsonObject }
                                                val roomId = obj["room_id"]!!.jsonPrimitive.content
                                                val m1B64 = obj["initial_msg_b64"]!!.jsonPrimitive.content
                                                roomMessages.clear()
                                                seqCounter = 1
                                                roomMessages.add(1 to """{"seq":1,"from":"sender","kind":"handshake","msg_b64":"$m1B64"}""")
                                                respJson = """{"room_id":"$roomId","pipe_id":"p_$roomId","sender_token":"tok_s","seq":1,"expires_at":1999999999}"""
                                            }
                                            path.endsWith("/join") && reqMethod == "POST" -> {
                                                val roomId = path.removePrefix("/v1/rooms/").removeSuffix("/join")
                                                val msgs = roomMessages.joinToString(",") { it.second }
                                                respJson = """{"room_id":"$roomId","pipe_id":"p_$roomId","receiver_token":"tok_r","seq":$seqCounter,"expires_at":1999999999,"messages":[$msgs]}"""
                                            }
                                            path.endsWith("/messages") && reqMethod == "POST" -> {
                                                val tokKey = com.yellowdking.synctool.crypto.KeysAndAuth.HEADER_ROOM_TOKEN.lowercase()
                                                val tokHdr = headersLower[tokKey].orEmpty()
                                                val fromRole = if (tokHdr.contains("tok_s")) "sender" else "receiver"
                                                val obj = com.yellowdking.runnote.data.RunNoteJson.parseToJsonElement(reqBody).let { it as kotlinx.serialization.json.JsonObject }
                                                val kind = obj["kind"]!!.jsonPrimitive.content
                                                val msgB64 = obj["msg_b64"]!!.jsonPrimitive.content
                                                seqCounter++
                                                roomMessages.add(seqCounter to """{"seq":$seqCounter,"from":"$fromRole","kind":"$kind","msg_b64":"$msgB64"}""")
                                                respJson = """{"seq":$seqCounter}"""
                                            }
                                            path.endsWith("/close") && reqMethod == "POST" -> {
                                                val obj = com.yellowdking.runnote.data.RunNoteJson.parseToJsonElement(reqBody).let { it as kotlinx.serialization.json.JsonObject }
                                                closeReasons.add(obj["reason"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                                respJson = """{"closed":true}"""
                                            }
                                        }
                                    }

                                    runCatching { writeHttpResponse("application/json", respJson.toByteArray(Charsets.UTF_8)) }
                                }
                            } finally {
                                activeSockets.remove(clientSock)
                            }
                        },
                        "mock-relay-conn",
                    ).apply {
                        isDaemon = true
                        start()
                    }
                }
            },
            "mock-relay-accept",
        ).apply {
            isDaemon = true
            start()
        }

        val relayProfile = com.yellowdking.synctool.envelope.RelayProfile(
            relayId = "local_test_relay",
            endpoint = "http://127.0.0.1:${serverSocket.localPort}",
            accessKey = "A".repeat(43),
            legacySpkiSha256 = "",
        )
        val clientA = com.yellowdking.synctool.client.SyncClient(
            com.yellowdking.synctool.client.SyncClientConfig(
                relay = relayProfile,
                appId = RelayConfig.SYNCTOOL_APP_ID,
                deviceLabel = "发起端手机",
                platform = "android",
                tempDir = File(tempDir, "cA").apply { mkdirs() },
            )
        )
        val clientB = com.yellowdking.synctool.client.SyncClient(
            com.yellowdking.synctool.client.SyncClientConfig(
                relay = relayProfile,
                appId = RelayConfig.SYNCTOOL_APP_ID,
                deviceLabel = "响应端电脑",
                platform = "windows",
                tempDir = File(tempDir, "cB").apply { mkdirs() },
            )
        )
        try {
            // Part 1: Responder auto-confirms SAS (0 second click), Initiator retries once on typo then succeeds
            val offerCodeDeferred = kotlinx.coroutines.CompletableDeferred<String>()
            val displayedSasDeferred = kotlinx.coroutines.CompletableDeferred<String>()
            val retryCounts = ArrayList<Int>()
            var inputCallCount = 0

            val jobA = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                clientA.initiateDeviceBindCancelSafe(
                    options = com.yellowdking.synctool.client.PairOptions(
                        mode = com.yellowdking.synctool.crypto.Handshake.MODE_COMMIT_SAS,
                        onOfferReady = { info -> offerCodeDeferred.complete(info.displayCode) },
                        onSASInput = {
                            val realSas = displayedSasDeferred.await()
                            inputCallCount++
                            if (inputCallCount == 1) {
                                if (realSas == "000000") "999999" else "000000"
                            } else {
                                realSas
                            }
                        },
                    ),
                    onSasRetry = { rem -> retryCounts.add(rem) },
                )
            }
            val code1 = offerCodeDeferred.await()
            val pairedOnB = clientB.acceptDeviceBindCancelSafe(
                pairInput = code1,
                options = com.yellowdking.synctool.client.PairOptions(
                    onSASDisplay = { sas -> displayedSasDeferred.complete(sas) },
                    onSASConfirm = { true }, // Zero second click!
                ),
            )
            jobA.join()
            assertEquals("发起端手机", pairedOnB.label)
            assertEquals(listOf(2), retryCounts)

            // Part 2: Responder displays SAS, hangs in waitForPeerRoomMessage, user cancels -> closes room with "cancelled"!
            closeReasons.clear()
            val offerCode2 = kotlinx.coroutines.CompletableDeferred<String>()
            val holdSasInput = kotlinx.coroutines.CompletableDeferred<String>()
            val sasShownOnB = kotlinx.coroutines.CompletableDeferred<String>()

            val initJob2 = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    clientA.initiateDeviceBindCancelSafe(
                        com.yellowdking.synctool.client.PairOptions(
                            mode = com.yellowdking.synctool.crypto.Handshake.MODE_COMMIT_SAS,
                            onOfferReady = { info -> offerCode2.complete(info.displayCode) },
                            onSASInput = { holdSasInput.await() },
                        )
                    )
                }
            }
            val respJob2 = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    clientB.acceptDeviceBindCancelSafe(
                        pairInput = offerCode2.await(),
                        options = com.yellowdking.synctool.client.PairOptions(
                            onSASDisplay = { sas -> sasShownOnB.complete(sas) },
                            onSASConfirm = { true },
                        ),
                    )
                }
            }
            assertEquals(6, sasShownOnB.await().length)
            kotlinx.coroutines.delay(120L)
            respJob2.cancel()
            respJob2.join()
            holdSasInput.cancel()
            initJob2.cancel()
            initJob2.join()

            assertTrue("Expected Responder cancellation to send room close reason=cancelled, got $closeReasons", "cancelled" in closeReasons)

            // Part 3: Initiator cancels 6-digit SAS input dialog via CancellationException -> sends reason="cancelled" & maps to "已取消"
            closeReasons.clear()
            val offerCode3 = kotlinx.coroutines.CompletableDeferred<String>()
            val sasInput3 = kotlinx.coroutines.CompletableDeferred<String>()
            var initCancelErr: Throwable? = null

            val initJob3 = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try {
                    clientA.initiateDeviceBind(
                        com.yellowdking.synctool.client.PairOptions(
                            mode = com.yellowdking.synctool.crypto.Handshake.MODE_COMMIT_SAS,
                            onOfferReady = { info -> offerCode3.complete(info.displayCode) },
                            onSASInput = { sasInput3.await() },
                        )
                    )
                } catch (t: Throwable) {
                    initCancelErr = t
                }
            }
            val respJob3 = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    clientB.acceptDeviceBind(
                        pairInput = offerCode3.await(),
                        options = com.yellowdking.synctool.client.PairOptions(
                            onSASDisplay = {
                                sasInput3.completeExceptionally(kotlinx.coroutines.CancellationException("已取消"))
                            },
                            onSASConfirm = { true },
                        ),
                    )
                }
            }
            initJob3.join()
            respJob3.cancel()
            respJob3.join()

            assertTrue("Initiator cancel should be recognized as cancelled", RelayConfig.isCancelledError(initCancelErr))
            assertEquals("已取消", RelayConfig.mapSyncError(initCancelErr))
            assertTrue("Expected Initiator SAS cancel to send room close reason=cancelled, got $closeReasons", "cancelled" in closeReasons)
            assertFalse("Must NOT send rejected on user cancel: $closeReasons", "rejected" in closeReasons)
        } finally {
            clientA.close()
            clientB.close()
            runCatching { serverSocket.close() }
            synchronized(activeSockets) {
                activeSockets.toList()
            }.forEach { runCatching { it.close() } }
            acceptThread.join(1_000L)
        }
    }

    @Test
    fun vaultKeyStoreListAllDevicesAndAmortizedO1SeenMsgEviction() = runBlocking {
        assertEquals(65_536, com.yellowdking.synctool.envelope.DEFAULT_SEEN_MSG_MAX_ENTRIES)
        val defaultKs = VaultKeyStore(vault)
        assertEquals(65_536, defaultKs.maxSeenMsgEntries)

        fun card(id: String, pairedAt: Long, revoked: Boolean) = DeviceCard(
            deviceId = id,
            label = "Dev-$id",
            platform = "windows",
            signPk = "AAAA",
            kemPk = "BBBB",
            issuedAt = pairedAt,
            cardSig = "CCCC",
            pairedAt = pairedAt,
            revoked = revoked,
        )

        defaultKs.putDevice(card("dev_c", pairedAt = 300L, revoked = false))
        defaultKs.putDevice(card("dev_a", pairedAt = 100L, revoked = true))
        defaultKs.putDevice(card("dev_b", pairedAt = 200L, revoked = false))

        // listDevices() filters !revoked sorted by pairedAt; listAllDevices() returns ALL devices sorted by deviceId
        assertEquals(listOf("dev_b", "dev_c"), defaultKs.listDevices().map { it.deviceId })
        assertEquals(listOf("dev_a", "dev_b", "dev_c"), defaultKs.listAllDevices().map { it.deviceId })
        assertTrue(defaultKs.listAllDevices().first().revoked)

        // Reload into a fresh VaultKeyStore instance and verify persistence + minSeenAtCache reset
        var fakeNow = 10_000L
        val ks = VaultKeyStore(
            vault = vault,
            minSeenMsgEntries = 3,
            maxSeenMsgEntries = 5,
            nowSecProvider = { fakeNow },
        )
        assertEquals(listOf("dev_a", "dev_b", "dev_c"), ks.listAllDevices().map { it.deviceId })
        assertEquals(null, ks.minSeenAtCache)

        // Populate 5 fresh seenMsgs -> hits O(1) minSeenAtCache fast path without evicting
        for (i in 1..5) {
            ks.markSeenMsgId("msg_$i", createdAt = 200L + i, seenAt = 100L + i)
        }
        assertEquals(5, ks.seenMsgCountForTest())
        assertEquals(101L, ks.minSeenAtCache)
        assertEquals(0L, ks.getReplayWatermark())

        // 6th entry (overMax == 1) -> O(1) linear victim pass evicts msg_1 (seenAt=101, createdAt=201) & promotes secondSeenAt=102
        ks.markSeenMsgId("msg_6", createdAt = 206L, seenAt = 106L)
        assertEquals(5, ks.seenMsgCountForTest())
        assertFalse(ks.hasSeenMsgId("msg_1"))
        assertTrue(ks.hasSeenMsgId("msg_6"))
        assertEquals(102L, ks.minSeenAtCache)
        assertEquals(201L, ks.getReplayWatermark())

        // Updating current min entry (msg_2) with newer seenAt recomputes minSeenAtCache=103; next insert evicts msg_3 (seenAt=103, createdAt=203)
        ks.markSeenMsgId("msg_2", createdAt = 202L, seenAt = 999L)
        assertEquals(103L, ks.minSeenAtCache)
        ks.markSeenMsgId("msg_7", createdAt = 207L, seenAt = 107L)
        assertEquals(5, ks.seenMsgCountForTest())
        assertFalse(ks.hasSeenMsgId("msg_3"))
        assertEquals(104L, ks.minSeenAtCache)
        assertEquals(203L, ks.getReplayWatermark())

        // Advance clock past 30-day retention -> expired entries older than cutoff evicted down to minSeenMsgEntries (3)
        fakeNow += 31L * 86_400L
        ks.markSeenMsgId("msg_8", createdAt = 500L, seenAt = fakeNow)
        assertEquals(3, ks.seenMsgCountForTest())
        assertTrue(ks.getReplayWatermark() >= 205L)

        // clearMemory() resets minSeenAtCache; reloading from encrypted vault restores surviving entries & watermark
        ks.clearMemory()
        assertEquals(null, ks.minSeenAtCache)
        assertEquals(3, ks.seenMsgCountForTest())
        assertTrue(ks.hasSeenMsgId("msg_8"))
        assertTrue(ks.getReplayWatermark() >= 205L)
    }

    @Test
    fun lockedVaultSilentPullExcludesPrivacyLockedAndTrashedNotesAndStrictPurposeRejectsMismatch() = runBlocking {
        val passDir = File(tempDir, "locked_pull_vault").apply { mkdirs() }
        val passVault = VaultManager(passDir, kdfIterations = 2_000)
        passVault.initVault("password", "Master123!")

        val normalNote = passVault.createNote(type = "text", title = "公开笔记")
        val trashedNote = passVault.createNote(type = "text", title = "回收站笔记")
        passVault.deleteNote(trashedNote.id, permanent = false)
        val lockedNote = passVault.createNote(type = "text", title = "隐私笔记")
        passVault.setNoteLock(lockedNote.id, "Secret99!")

        val eng = SyncEngine(passVault, File(tempDir, "sync_locked_tmp").apply { mkdirs() })
        try {
            // Strict separation: pairAccept rejects oneshot URI, recvOneshot rejects pair URI!
            val badPair = eng.pairAccept("synctool://oneshot?r=ABCD1234&m=1&v=1#s=0123456789abcdefghijkl")
            assertTrue(badPair.isFailure)
            assertTrue(badPair.exceptionOrNull()?.message?.contains("接收页") == true)

            val badRecv = eng.recvOneshot("synctool://pair?r=ABCD1234&m=1&p=pair&v=1#s=0123456789abcdefghijkl")
            assertTrue(badRecv.isFailure)
            assertTrue(badRecv.exceptionOrNull()?.message?.contains("设备页") == true)

            // Unpaired one-shot import (recordPeer = false) MUST NOT record sender in syncMeta.peers!
            val incoming = passVault.applyIncomingSyncNote(
                incomingNote = com.yellowdking.runnote.data.Note(
                    id = "oneshot-android-1",
                    type = "text",
                    title = "临时单次",
                ),
                senderId = "f".repeat(32),
                senderLabel = "陌生设备",
                recordPeer = false,
            )
            assertTrue(incoming.note.syncMeta.peers.isEmpty())

            // Lock vault with preserveBgSync = true: UI vault is locked, bg catalog/note read works & hides locked/trashed!
            passVault.lock(preserveBgSync = true)
            assertFalse(passVault.isUnlocked)
            assertTrue(passVault.hasBgSyncAccess)
            assertTrue(runCatching { passVault.listNotes() }.isFailure)

            val catIds = passVault.bgListPullableCatalog().map { it.id }.toSet()
            assertTrue(normalNote.id in catIds)
            assertFalse(trashedNote.id in catIds)
            assertFalse(lockedNote.id in catIds)

            assertEquals("公开笔记", passVault.bgGetPullableNote(normalNote.id).first.title)
            assertTrue(runCatching { passVault.bgGetPullableNote(lockedNote.id) }.isFailure)
            assertTrue(runCatching { passVault.bgGetPullableNote(trashedNote.id) }.isFailure)

            // forceClearMemory wipes bgSyncDek completely
            passVault.forceClearMemory()
            assertFalse(passVault.hasBgSyncAccess)
            assertTrue(runCatching { passVault.bgListPullableCatalog() }.isFailure)
        } finally {
            eng.close()
        }
    }

    @Test
    fun lockedVaultBgAssetReadAndCatalogContentHashAndPeerLastHashParity() = runBlocking {
        val passDir = File(tempDir, "locked_asset_vault").apply { mkdirs() }
        val passVault = VaultManager(passDir, kdfIterations = 2_000)
        passVault.initVault("password", "Master123!")

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val (aid, _) = passVault.saveAsset(pngBytes, "image/png")
        val merged = passVault.applyIncomingSyncNote(
            incomingNote = com.yellowdking.runnote.data.Note(
                id = "cross-plat-hash-1",
                type = "text",
                title = "跨端哈希与附件",
                updatedAt = "2026-12-30T10:00:00Z",
                content = kotlinx.serialization.json.buildJsonObject {
                    put("markdown", kotlinx.serialization.json.JsonPrimitive("![img](asset://$aid)"))
                },
            ),
            senderId = "a".repeat(32),
            senderLabel = "润记 Windows",
            senderPlatform = "windows",
            incomingRev = 2,
            incomingContentHash = "deadbeef".repeat(8),
            recordPeer = true,
        )
        assertTrue(merged.summary.contentHash.isNotBlank())
        assertEquals("deadbeef".repeat(8), merged.summary.syncedPeers.firstOrNull()?.peerLastHash)

        // Lock preserving bg sync -> bgListPullableCatalog exposes contentHash and bgGetAssetBytes decrypts attachment
        passVault.lock(preserveBgSync = true)
        assertFalse(passVault.isUnlocked)
        val bgCat = passVault.bgListPullableCatalog()
        val entry = bgCat.first { it.id == "cross-plat-hash-1" }
        assertTrue(entry.contentHash.isNotBlank())
        val (rawBytes, mime) = passVault.bgGetAssetBytes(aid)
        assertArrayEquals(pngBytes, rawBytes)
        assertEquals("image/png", mime)

        // Desktop catalog.json wire format decodes cleanly into RemoteCatalogDoc
        val desktopJson = """{"version":1,"reqId":"req_1","deviceId":"${"a".repeat(32)}","deviceLabel":"润记 Windows","notes":[{"id":"cross-plat-hash-1","title":"跨端哈希与附件","type":"text","updatedAt":"2026-12-30T10:00:00Z","rev":2,"contentHash":"${"deadbeef".repeat(8)}","tags":["work"]}]}"""
        val decodedDoc = com.yellowdking.runnote.data.RunNoteJson.decodeFromString(RemoteCatalogDoc.serializer(), desktopJson)
        assertEquals(1, decodedDoc.notes.size)
        assertEquals("deadbeef".repeat(8), decodedDoc.notes[0].contentHash)

        // Relay epoch increments when relay settings change
        passVault.unlock("Master123!")
        val eng = SyncEngine(passVault, File(tempDir, "sync_epoch_tmp").apply { mkdirs() })
        try {
            val e0 = eng.relayEpoch.value
            eng.useDefaultRelay()
            assertTrue(eng.relayEpoch.value > e0)
        } finally {
            eng.close()
        }
    }

    @Test
    fun twoVaultEndToEndLockedPeerPullAttachmentsStateTransitionsAndUnpair() = runBlocking {
        val devA = "a".repeat(32)
        val dirA = File(tempDir, "e2e_vault_a").apply { mkdirs() }
        val dirB = File(tempDir, "e2e_vault_b").apply { mkdirs() }
        val vaultA = VaultManager(dirA, kdfIterations = 2_000).apply { initVault("password", "PassA123!") }
        val vaultB = VaultManager(dirB, kdfIterations = 2_000).apply { initVault("password", "PassB456!") }

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 10, 20, 30, 40, 50)
        val (aid, _) = vaultA.saveAsset(pngBytes, "image/png")
        val openNote = vaultA.createNote(
            type = "text",
            title = "双库端到端笔记",
            content = kotlinx.serialization.json.buildJsonObject {
                put("markdown", kotlinx.serialization.json.JsonPrimitive("初始正文\n\n![img](asset://$aid)"))
            },
        )
        val secretNote = vaultA.createNote(type = "text", title = "绝密笔记")
        vaultA.setNoteLock(secretNote.id, "Lock999!")
        val trashNote = vaultA.createNote(type = "text", title = "回收站笔记")
        vaultA.deleteNote(trashNote.id, permanent = false)

        // 1. Lock Vault A preserving bg read-only sync -> UI blocked, bg catalog hides secret & trashed
        vaultA.lock(preserveBgSync = true)
        assertFalse(vaultA.isUnlocked)
        assertTrue(vaultA.hasBgSyncAccess)
        assertTrue(runCatching { vaultA.listNotes() }.isFailure)
        val cat1 = vaultA.bgListPullableCatalog()
        val cat1Ids = cat1.map { it.id }.toSet()
        assertTrue(openNote.id in cat1Ids)
        assertFalse(secretNote.id in cat1Ids)
        assertFalse(trashNote.id in cat1Ids)
        val cat1Open = cat1.first { it.id == openNote.id }
        assertTrue(cat1Open.contentHash.isNotBlank())

        // Helper to transfer note from locked Vault A to unlocked Vault B using real ParcelCodec
        fun transferNoteFromLockedA(noteId: String, reqId: String, paired: Boolean): com.yellowdking.runnote.data.IncomingMergeResult {
            val (note, ocrText) = vaultA.bgGetPullableNote(noteId)
            val encoded = ParcelCodec.encodeNoteParcel(
                note = note,
                ocrText = ocrText,
                originDeviceId = devA,
                assetLoader = { id -> runCatching { vaultA.bgGetAssetBytes(id) }.getOrNull() },
                pullReqId = reqId,
            )
            assertEquals(reqId, encoded.inlineMeta.pullReqId)
            val stageDir = File(tempDir, "stage_$reqId").apply { mkdirs() }
            val receivedBlobs = encoded.parcelInput.blobs.mapIndexed { idx, bi ->
                val f = File(stageDir, bi.name)
                val raw = bi.openStream().first.use { it.readBytes() }
                f.writeBytes(raw)
                ReceivedBlob(
                    descriptor = BlobDescriptor(
                        partId = idx + 1,
                        role = bi.role,
                        name = bi.name,
                        mime = bi.mime,
                        size = f.length(),
                        sha256 = com.yellowdking.runnote.data.sha256Hex(raw),
                        key = "A".repeat(43),
                    ),
                    safeFile = f,
                    safeName = bi.name,
                )
            }
            val manifest = Manifest(
                msgId = reqId.padEnd(32, '0').take(32),
                appId = encoded.parcelInput.appId,
                schema = encoded.parcelInput.schema,
                createdAt = System.currentTimeMillis() / 1000L,
                sender = SenderInfo(deviceId = devA, label = "润记 Windows", platform = "windows"),
                inlinePayload = encoded.parcelInput.inlinePayload,
                blobs = emptyList(),
            )
            val rec = ReceivedParcel(itemId = "itm_$reqId", manifest = manifest, blobs = receivedBlobs)
            return ParcelCodec.importReceivedParcel(
                vault = vaultB,
                received = rec,
                deleteTempFiles = true,
                rootTempDir = tempDir,
                senderIsPaired = paired,
            )!!
        }

        // 2. Pull openNote + PNG attachment from locked Vault A -> Vault B gets exact bytes, top sortOrder & SYNCED state
        val merged1 = transferNoteFromLockedA(openNote.id, "req_e2e_1", paired = true)
        assertEquals("created", merged1.action)
        val (bPng, bMime) = vaultB.getAssetBytes(aid)
        assertArrayEquals(pngBytes, bPng)
        assertEquals("image/png", bMime)
        val bNotes1 = vaultB.listNotes()
        val bUnpinned1 = bNotes1.filterNot { it.pinned }
        assertEquals(openNote.id, bUnpinned1.first().id)
        val bSum1 = bNotes1.first { it.id == openNote.id }
        assertTrue(
            bSum1.contentHash == cat1Open.contentHash ||
                bSum1.syncedPeers.any { it.lastSyncedHash == cat1Open.contentHash || it.peerLastHash == cat1Open.contentHash }
        )

        // 3. Vault A unlocks, edits openNote, locks again -> catalog hash changes (UPDATED) -> Vault B pulls fast-forward -> SYNCED
        vaultA.unlock("PassA123!")
        val curA = vaultA.getNote(openNote.id)
        vaultA.saveNote(
            curA.copy(
                content = kotlinx.serialization.json.buildJsonObject {
                    put("markdown", kotlinx.serialization.json.JsonPrimitive("更新后正文\n\n![img](asset://$aid)"))
                }
            )
        )
        vaultA.lock(preserveBgSync = true)
        val cat2Open = vaultA.bgListPullableCatalog().first { it.id == openNote.id }
        assertFalse(cat1Open.contentHash == cat2Open.contentHash)
        assertFalse(
            bSum1.contentHash == cat2Open.contentHash ||
                bSum1.syncedPeers.any { it.lastSyncedHash == cat2Open.contentHash || it.peerLastHash == cat2Open.contentHash }
        )

        val merged2 = transferNoteFromLockedA(openNote.id, "req_e2e_2", paired = true)
        assertEquals("updated", merged2.action)
        assertTrue(vaultB.getNote(openNote.id).content.toString().contains("更新后正文"))
        val bSum2 = vaultB.listNotes().first { it.id == openNote.id }
        assertTrue(
            bSum2.contentHash == cat2Open.contentHash ||
                bSum2.syncedPeers.any { it.lastSyncedHash == cat2Open.contentHash || it.peerLastHash == cat2Open.contentHash }
        )

        // 4. Unpaired one-shot transfer NEVER populates syncMeta.peers
        val oneshotNote = vaultA.run {
            unlock("PassA123!")
            createNote(type = "text", title = "单次分享不配对").also { lock(preserveBgSync = true) }
        }
        val mergedOneshot = transferNoteFromLockedA(oneshotNote.id, "req_oneshot_1", paired = false)
        assertTrue(mergedOneshot.note.syncMeta.peers.isEmpty())

        // 5. Mutual unpair clears bg sync key immediately -> locked Vault A rejects all further bg reads
        vaultA.clearBgSyncKey()
        assertFalse(vaultA.hasBgSyncAccess)
        assertTrue(runCatching { vaultA.bgListPullableCatalog() }.isFailure)
        assertTrue(runCatching { vaultA.bgGetPullableNote(openNote.id) }.isFailure)
    }

    @Test
    fun noteBatchMultiNoteDeduplicatesSharedAssetAndMatchesDesktopWireFormat() = runBlocking {
        val devA = "a".repeat(32)
        val dirA = File(tempDir, "batch_vault_a").apply { mkdirs() }
        val dirB = File(tempDir, "batch_vault_b").apply { mkdirs() }
        val vaultA = VaultManager(dirA, kdfIterations = 2_000).apply { initVault("password", "PassA123!") }
        val vaultB = VaultManager(dirB, kdfIterations = 2_000).apply { initVault("password", "PassB456!") }

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5, 6)
        val (aid, _) = vaultA.saveAsset(pngBytes, "image/png")
        val ids = (1..3).map { idx ->
            vaultA.createNote(
                type = "text",
                title = "批量笔记 $idx",
                content = kotlinx.serialization.json.buildJsonObject {
                    put("markdown", kotlinx.serialization.json.JsonPrimitive("第 $idx 篇\n\n![img](asset://$aid)"))
                },
            ).id
        }
        val lockedNote = vaultA.createNote(type = "text", title = "加锁跳过")
        vaultA.setNoteLock(lockedNote.id, "Lock123!")
        vaultA.lock(preserveBgSync = true)

        val plan = PeerPullBatchCodec.buildNoteBatchPlan(
            noteIds = ids + lockedNote.id,
            noteLoader = { nid -> runCatching { vaultA.bgGetPullableNote(nid) }.getOrNull() },
            assetLoader = { id -> runCatching { vaultA.bgGetAssetBytes(id) }.getOrNull() },
            knownAssetIds = emptySet(),
        )
        assertEquals(1, plan.chunks.size)
        assertEquals(3, plan.chunks[0].items.size)
        assertEquals(1, plan.chunks[0].assets.size)
        assertEquals(1, plan.skippedCount)

        val parcel = PeerPullBatchCodec.encodeBatchParcel(
            reqId = "req_batch_1",
            chunk = plan.chunks[0],
            batchIndex = 0,
            batchTotal = 1,
            sentCountAfter = 3,
            skippedCount = plan.skippedCount,
            isFinal = true,
        )
        assertEquals(RelayConfig.SYNCTOOL_PULL_SCHEMA, parcel.schema)
        assertEquals("note_batch", parcel.inlinePayload?.get("op")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        // 1 batch.json + 1 deduplicated asset blob!
        assertEquals(2, parcel.blobs.size)

        val stageDir = File(tempDir, "stage_batch_1").apply { mkdirs() }
        val receivedBlobs = parcel.blobs.mapIndexed { idx, bi ->
            val f = File(stageDir, bi.name)
            val raw = bi.openStream().first.use { it.readBytes() }
            f.writeBytes(raw)
            ReceivedBlob(
                descriptor = BlobDescriptor(
                    partId = idx + 1,
                    role = bi.role,
                    name = bi.name,
                    mime = bi.mime,
                    size = f.length(),
                    sha256 = com.yellowdking.runnote.data.sha256Hex(raw),
                    key = "A".repeat(43),
                ),
                safeFile = f,
                safeName = bi.name,
            )
        }
        val manifest = Manifest(
            msgId = "b".repeat(32),
            appId = parcel.appId,
            schema = parcel.schema,
            createdAt = System.currentTimeMillis() / 1000L,
            sender = SenderInfo(deviceId = devA, label = "润记 Windows", platform = "windows"),
            inlinePayload = parcel.inlinePayload,
            blobs = emptyList(),
        )
        val imported = PeerPullBatchCodec.importNoteBatchParcel(
            vault = vaultB,
            received = ReceivedParcel("itm_b1", manifest, receivedBlobs),
            senderIsPaired = true,
        )
        assertEquals(3, imported.results.size)
        assertEquals(listOf(aid), imported.presentAssetIds)
        val (bPng, bMime) = vaultB.getAssetBytes(aid)
        assertArrayEquals(pngBytes, bPng)
        assertEquals("image/png", bMime)
        for (nid in ids) {
            assertTrue(vaultB.getNote(nid).syncMeta.peers.containsKey(devA))
        }

        // Verify Desktop's exact batch.json wire format decodes cleanly
        val desktopBatchJson = """{"version":1,"reqId":"req_d1","items":[{"note":{"id":"n_desk_1","type":"text","title":"桌面发来","content":{"html":"<p>hi</p>","markdown":"hi","embeds":[]}},"meta":{"noteId":"n_desk_1","title":"桌面发来","noteType":"text","rev":2,"contentHash":"${"ab".repeat(32)}","localContentHash":"${"cd".repeat(32)}","baseHash":"","updatedAt":"2026-12-31T00:00:00Z","allAssetIds":[],"reusedAssetIds":[],"ocrText":"","ocrAssetIds":[]}}],"assets":[]}"""
        val decoded = com.yellowdking.runnote.data.RunNoteJson.decodeFromString(NoteBatchDoc.serializer(), desktopBatchJson)
        assertEquals(1, decoded.items.size)
        assertEquals("n_desk_1", decoded.items[0].note.id)
        assertEquals("cd".repeat(32), decoded.items[0].meta.localContentHash)
    }

    @Test
    fun webShareAesGcmWireFormatParityNoteLockHardGuardAndEncryptedStore() = runBlocking {
        val passDir = File(tempDir, "web_share_vault").apply { mkdirs() }
        val passVault = VaultManager(passDir, kdfIterations = 2_000).apply { initVault("password", "SharePass1!") }
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 9, 8, 7, 6)
        val (aid, _) = passVault.saveAsset(pngBytes, "image/png")
        val openNote = passVault.createNote(
            type = "text",
            title = "网页链接分享测试",
            content = kotlinx.serialization.json.buildJsonObject {
                put("markdown", kotlinx.serialization.json.JsonPrimitive("加密正文\n\n![img](asset://$aid)"))
            },
        )
        val lockedNote = passVault.createNote(type = "text", title = "绝密笔记")
        passVault.setNoteLock(lockedNote.id, "Secret99!")

        // 1. Sealed endpoint unseals cleanly without plaintext in source
        val (svcBase, svcTok) = WebShareClient.unsealShareService()
        assertEquals("https://runnote.146315.xyz", svcBase)
        assertTrue(svcTok.length >= 24)

        // 2. Privacy-locked note is unconditionally rejected
        assertTrue(runCatching { WebShareClient.packNoteForWebShare(passVault, lockedNote.id) }.isFailure)

        // 3. Encrypt + decrypt roundtrip matches Desktop/Web Viewer wire format (v=1, 12B iv, AAD=runnote.share.v1)
        val bundle = WebShareClient.packNoteForWebShare(passVault, openNote.id)
        val (wire, keyB64u) = WebShareClient.encryptBundle(bundle)
        assertEquals(1.toByte(), wire[0])
        assertTrue(keyB64u.length == 43)
        assertFalse(String(wire, StandardCharsets.ISO_8859_1).contains("网页链接分享测试"))

        val decrypted = WebShareClient.decryptPayload(wire, keyB64u)
        assertEquals("网页链接分享测试", (decrypted["title"] as kotlinx.serialization.json.JsonPrimitive).content)
        val assetsObj = decrypted["assets"] as kotlinx.serialization.json.JsonObject
        assertTrue(assetsObj.containsKey(aid))

        // 4. Encrypted VaultKeyStore persists & revokes WebShareRecord cleanly
        val ks = VaultKeyStore(passVault)
        val futureExp = System.currentTimeMillis() / 1000L + 3600L
        ks.saveWebShare(
            WebShareRecord(
                id = "shr_android_1",
                noteId = openNote.id,
                title = openNote.title,
                url = "https://runnote.146315.xyz/s/shr_android_1#$keyB64u",
                deleteToken = "del_secret_1",
                createdAt = System.currentTimeMillis() / 1000L,
                expiresAt = futureExp,
                burnAfterRead = true,
            )
        )
        assertEquals(1, ks.listWebShares(openNote.id).size)
        // Remote status reconciliation retains only active IDs, auto-pruning burned links
        ks.retainWebShares(setOf("shr_android_1"))
        assertEquals(1, ks.listWebShares(openNote.id).size)
        ks.retainWebShares(emptySet())
        assertTrue(ks.listWebShares(openNote.id).isEmpty())
    }

    @Test
    fun resumeReconnectSerializationDoesNotResetActiveClientAndBumpsEpochOnce() = runBlocking {
        val dir = File(tempDir, "resume_reconnect_vault").apply { mkdirs() }
        val v = VaultManager(dir, kdfIterations = 2_000).apply { initVault("local", "") }
        val eng = SyncEngine(v, File(tempDir, "resume_reconnect_tmp").apply { mkdirs() })
        try {
            val e0 = eng.relayEpoch.value
            assertFalse(eng.consumeAndReconnectAfterResume())
            assertEquals(e0, eng.relayEpoch.value)

            eng.markResumeReconnectPending()
            assertTrue(eng.consumeAndReconnectAfterResume())
            assertEquals(e0 + 1, eng.relayEpoch.value)
            // Consumed once -> second call is a clean no-op
            assertFalse(eng.consumeAndReconnectAfterResume())
            assertEquals(e0 + 1, eng.relayEpoch.value)
        } finally {
            eng.close()
        }
    }
}
