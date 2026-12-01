package com.yellowdking.runnote.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OcrClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        OcrClient.clearSessionCache()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        OcrClient.clearSessionCache()
        server.shutdown()
    }

    @Test
    fun ohpV1GoldenVectorsMatchSyncSpecByteForByte() {
        // Exact golden vectors from docs/SYNC_SPEC.md Section 6
        val clientNonce = "00112233445566778899aabbccddeeff"
        val serverNonce = "ffeeddccbbaa99887766554433221100"
        val proof = OcrClient.computeHandshakeProof(1700000000L, clientNonce, "runnote/1.2")
        assertEquals(
            "dac6f787c5f5e89430c86b37b1aa21587bea7ea9e36a5cbf444691f29291971c",
            proof,
        )

        val sessionKey = OcrClient.deriveSessionKey(clientNonce, serverNonce)
        assertEquals(
            "e2c8201d893267a686deba9d7ae260b91a47402c1c4627f11af724749067a76e",
            sessionKey,
        )

        val hdrs = OcrClient.buildHmacHeaders(
            sessionKey = sessionKey,
            method = "POST",
            pathWithQuery = "/v1/ocr?format=text",
            body = "OHP-v1-test-body".toByteArray(Charsets.US_ASCII),
            ticket = "v1.1700000600.c.s.m",
            timestamp = 1700000005L,
            nonce = "0123456789abcdef01234567",
        )
        assertEquals(
            "fed7b88e2e291e3bcac8ab25d05159afb9b931805c927091dafe5607dd97a8b7",
            hdrs["X-OCR-Signature"],
        )
        assertEquals("v1.1700000600.c.s.m", hdrs["X-OCR-Ticket"])
    }

    @Test
    fun parseOcrEndpointVariants() {
        val blank = OcrClient.parseOcrEndpoint("", 18620)
        assertEquals("", blank.host)
        assertEquals(18620, blank.port)
        assertEquals("", blank.baseUrl)

        val ep1 = OcrClient.parseOcrEndpoint("192.168.1.50", 18620)
        assertEquals("http://192.168.1.50:18620", ep1.baseUrl)

        val ep2 = OcrClient.parseOcrEndpoint("10.0.0.8:28620", 18620)
        assertEquals("10.0.0.8", ep2.host)
        assertEquals(28620, ep2.port)

        val ep3 = OcrClient.parseOcrEndpoint("http://ocr.local:18620/v1/ocr/", 18620)
        assertEquals("http://ocr.local:18620", ep3.baseUrl)

        val ep4 = OcrClient.parseOcrEndpoint("ocrhub://127.0.0.1:18620#k=ignored", 18620)
        assertEquals("http://127.0.0.1:18620", ep4.baseUrl)

        for ((h, p) in listOf("ftp://example.com" to 18620, "bad host!" to 18620, "127.0.0.1" to 70000)) {
            try {
                OcrClient.parseOcrEndpoint(h, p)
                fail("Expected IllegalArgumentException for $h:$p")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun liveOhpHandshakeTicketCachingAndOcrRecognize() = runTest {
        val handshakeCalls = AtomicInteger(0)
        val ocrCalls = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val n = handshakeCalls.incrementAndGet()
                        val nowSec = System.currentTimeMillis() / 1000L
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"protocol":"OHP-v1","ticket":"v1.t$n","server_nonce":"aabbccddeeff00112233445566778899","server_time":$nowSec,"expires_in":600}"""
                            )
                    }
                    "/v1/models" -> {
                        if (request.getHeader("X-OCR-Ticket").isNullOrBlank() ||
                            request.getHeader("X-OCR-Signature").isNullOrBlank()
                        ) {
                            MockResponse().setResponseCode(401)
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "application/json")
                                .setBody("""{"data":[{"id":"ocr-default"}]}""")
                        }
                    }
                    "/v1/ocr?format=text" -> {
                        val c = ocrCalls.incrementAndGet()
                        if (c == 2 && request.getHeader("X-OCR-Ticket") == "v1.t1") {
                            // Simulate server restart invalidating old ticket -> client must transparently re-handshake
                            MockResponse().setResponseCode(401)
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/plain; charset=utf-8")
                                .setBody("免密识别成功\nOHP-v1 Ready")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val port = server.port
        val pingRes = OcrClient.ping("127.0.0.1", port)
        assertTrue(pingRes.ok)
        assertTrue(pingRes.statusText.startsWith("已连通 "))
        assertEquals(1, handshakeCalls.get())

        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val r1 = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = port)
        assertTrue(r1.ok)
        assertEquals("免密识别成功\nOHP-v1 Ready", r1.text)
        assertEquals(1, handshakeCalls.get()) // reused cached ticket

        // Second call hits 401 -> transparent re-handshake -> succeeds
        val r2 = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = port)
        assertTrue(r2.ok)
        assertEquals(2, handshakeCalls.get())

        // Empty host returns NOT_CONFIGURED
        val emptyPing = OcrClient.ping("", 18620)
        assertFalse(emptyPing.ok)
        assertEquals("NOT_CONFIGURED", emptyPing.code)

        // Convenience overloads with OcrConfig (custom mode pointing to MockWebServer)
        val customCfg = OcrConfig(host = "127.0.0.1", port = port, autoIndex = true, mode = "custom")
        val cfgPing = OcrClient.ping(customCfg)
        assertTrue(cfgPing.ok)
        val cfgRec = OcrClient.recognizeBytes(img, config = customCfg)
        assertTrue(cfgRec.ok)
        assertEquals("免密识别成功\nOHP-v1 Ready", cfgRec.text)
    }

    @Test
    fun ocrConfigBuiltinModeEffectiveEndpointAndDeployCmd() {
        // Default OcrConfig is builtin and ready out of the box
        val unsealedBuiltin = OcrClient.unsealBuiltinEndpoint()
        assertTrue(unsealedBuiltin.first.isNotBlank())
        assertEquals(OcrClient.BUILTIN_OCR_PORT, unsealedBuiltin.second)

        val defCfg = OcrConfig()
        assertEquals("builtin", defCfg.mode)
        assertTrue(defCfg.configured)
        assertEquals(unsealedBuiltin, defCfg.effectiveEndpoint())

        // Backward-compatible deserialization of legacy JSON without "mode" defaults to builtin
        val legacy = RunNoteJson.decodeFromString<OcrConfig>("""{"host":"","port":18620,"autoIndex":true}""")
        assertEquals("builtin", legacy.mode)
        assertTrue(legacy.configured)
        assertEquals(unsealedBuiltin, legacy.effectiveEndpoint())

        // Custom mode uses user host/port and requires non-blank host for configured
        val emptyCustom = OcrConfig(host = "", port = 18620, mode = "custom")
        assertFalse(emptyCustom.configured)
        assertEquals("" to 18620, emptyCustom.effectiveEndpoint())

        val validCustom = OcrConfig(host = "10.0.0.5", port = 28620, mode = "custom")
        assertTrue(validCustom.configured)
        assertEquals("10.0.0.5" to 28620, validCustom.effectiveEndpoint())

        // Self-hosted Docker deployment command guide
        assertTrue(OcrClient.OCR_DEPLOY_CMD.contains("docker run -d --name ocr-hub"))
        assertTrue(OcrClient.OCR_DEPLOY_CMD.contains("bbplin/ocr-hub:latest"))
        assertTrue(OcrClient.OCR_DEPLOY_CMD.contains("18620:18620"))
        assertTrue(OcrClient.OCR_DEPLOY_CMD.contains("curl http://127.0.0.1:18620/health"))

        // VaultManager.saveOcrConfig persists custom & builtin modes cleanly
        val tmpDir = java.nio.file.Files.createTempDirectory("runnote_ocr_cfg_").toFile()
        try {
            val vm = VaultManager(dataDir = tmpDir, kdfIterations = 1_000)
            vm.initVault(mode = "local")
            assertEquals("builtin", vm.getConfig().ocr.mode)
            val savedCustom = vm.saveOcrConfig("192.168.1.88", 18620, autoIndex = false, mode = "custom")
            assertEquals("custom", savedCustom.mode)
            assertEquals("192.168.1.88", savedCustom.host)
            assertFalse(savedCustom.autoIndex)
            val savedBuiltin = vm.saveOcrConfig("", 18620, autoIndex = true, mode = "builtin")
            assertEquals("builtin", savedBuiltin.mode)
            assertTrue(savedBuiltin.configured)
            assertEquals(unsealedBuiltin, savedBuiltin.effectiveEndpoint())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun clockSkewRetryAndMalformedJsonAndFallbackPreprocess() = runTest {
        OcrClient.clearSessionCache()
        val handshakeCount = AtomicInteger(0)
        val localServer = MockWebServer()
        localServer.start()
        val badServer = MockWebServer()
        badServer.start()
        try {
            localServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (request.path) {
                        "/v1/handshake" -> {
                            val n = handshakeCount.incrementAndGet()
                            val srvTime = System.currentTimeMillis() / 1000.0 + 300.0
                            if (n == 1) {
                                MockResponse().setResponseCode(409).setBody("""{"server_time":$srvTime}""")
                            } else {
                                MockResponse().setResponseCode(200).setBody(
                                    """{"ticket":"t_skew","server_nonce":"s_skew","expires_in":600,"server_time":$srvTime}"""
                                )
                            }
                        }
                        "/v1/ocr?format=text" -> MockResponse().setResponseCode(200).setBody("时偏重试成功")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            val (preBytes, preMime) = OcrClient.preprocessImageForOcr(img, "image/png")
            assertEquals("image/png", preMime)
            assertTrue(preBytes.contentEquals(img))

            val res = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = localServer.port)
            assertTrue(res.ok)
            assertEquals("时偏重试成功", res.text)
            assertEquals(2, handshakeCount.get())

            OcrClient.clearSessionCache()
            badServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(200).setBody("not-json")
            }
            val badRes = OcrClient.ping("127.0.0.1", badServer.port)
            assertFalse(badRes.ok)
            assertEquals("SERVER_ERROR", badRes.code)
        } finally {
            localServer.shutdown()
            badServer.shutdown()
        }
    }

    @Test
    fun concurrentRequestsShareSingleHandshakePerBaseUrl() = runTest {
        OcrClient.clearSessionCache()
        val handshakeCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val n = handshakeCalls.incrementAndGet()
                        Thread.sleep(40)
                        val nowSec = System.currentTimeMillis() / 1000L
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"protocol":"OHP-v1","ticket":"v1.shared.$n","server_nonce":"00112233445566778899aabbccddeeff","server_time":$nowSec,"expires_in":600}""")
                    }
                    "/v1/ocr?format=text" -> {
                        if (request.getHeader("X-OCR-Ticket") == "v1.shared.1") {
                            MockResponse().setResponseCode(200).setBody("并发识图成功")
                        } else {
                            MockResponse().setResponseCode(401)
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val port = server.port
        val results = coroutineScope {
            (1..6).map {
                async(Dispatchers.IO) {
                    OcrClient.recognizeBytes(img, host = "127.0.0.1", port = port)
                }
            }.awaitAll()
        }
        assertTrue(results.all { it.ok && it.text == "并发识图成功" })
        assertEquals(1, handshakeCalls.get())
    }
}
