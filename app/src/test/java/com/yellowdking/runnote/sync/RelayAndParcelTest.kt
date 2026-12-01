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
import java.nio.file.Files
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
    fun officialRelayUnsealsAndValidatesInMemory() {
        assertTrue(RelayConfig.hasBuiltinRelay())
        val uri = RelayConfig.unsealBuiltinRelayUri()
        assertTrue(uri.startsWith("synctool://relay"))
        assertTrue(RelayConfig.isValidRelayUri(uri))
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

        // Simulate Windows sending HTML/Markdown referencing assetId without content["embeds"]
        val winNote = com.yellowdking.runnote.data.Note(
            id = "win-text-embeds-test",
            type = "text",
            title = "Windows 内嵌图",
            content = buildJsonObject {
                put("html", "<p>正文</p><figure data-asset-id=\"$assetId\"><img data-asset-id=\"$assetId\" /></figure>")
                put("markdown", "正文\n![image](asset://$assetId)")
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

        val (parsedRoom, parsedOob) = com.yellowdking.synctool.client.parseRoomInput(oneshotUri)
        assertEquals("ABCD2345", parsedRoom)
        assertEquals(16, parsedOob.size)

        val (codeRoom, codeOob) = com.yellowdking.synctool.client.parseRoomInput("abcd-2345")
        assertEquals("ABCD2345", codeRoom)
        assertEquals(0, codeOob.size)
    }

    @Test
    fun synctoolV041ClientHeaderRelayCapsDeployCmdAndErrorMapping() {
        assertEquals(
            "synctool-kotlin/0.4.1",
            com.yellowdking.synctool.client.SyncTransport.CLIENT_AGENT_HEADER,
        )

        assertTrue(RelayConfig.RELAY_DEPLOY_CMD.contains("-e SYNCTOOL_SPOOL_EPHEMERAL_WRAP=true"))
        assertTrue(RelayConfig.RELAY_DEPLOY_CMD.contains("bbplin/synctool:latest"))

        val capsJson = """
            {
              "proto_v": 1,
              "server_version": "0.4.1",
              "features": ["pipe_v1", "sse_events", "spool_v1", "spool_ephemeral_wrap"],
              "profile": "standard",
              "spool_ephemeral_wrap": true
            }
        """.trimIndent()
        val caps = com.yellowdking.synctool.envelope.ManifestCodec.json.decodeFromString(
            com.yellowdking.synctool.client.RelayCaps.serializer(),
            capsJson,
        )
        assertEquals("0.4.1", caps.serverVersion)
        assertTrue(caps.spoolEphemeralWrap)
        assertTrue("spool_ephemeral_wrap" in caps.features)

        val defaultCaps = com.yellowdking.synctool.envelope.ManifestCodec.json.decodeFromString(
            com.yellowdking.synctool.client.RelayCaps.serializer(),
            """{"proto_v":1}""",
        )
        assertFalse(defaultCaps.spoolEphemeralWrap)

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
}
