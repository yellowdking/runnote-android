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
}