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
    fun ocrConfigBuiltinModeEffectiveEndpointAndDeployCmd() = runTest {
        val unsealedBuiltin = OcrClient.unsealBuiltinEndpoint()
        assertTrue(unsealedBuiltin.first.isNotBlank())
        assertEquals(OcrClient.BUILTIN_OCR_PORT, unsealedBuiltin.second)

        // Default OcrConfig ("builtin") is disabled by default (configured = false, zero network packets)
        val defCfg = OcrConfig()
        assertEquals("builtin", defCfg.mode)
        assertFalse(defCfg.configured)
        assertEquals("" to DEFAULT_OCR_PORT, defCfg.effectiveEndpoint())

        val builtinPing = OcrClient.ping(defCfg)
        assertFalse(builtinPing.ok)
        assertEquals("连接失败", builtinPing.error)

        // Even with preserved custom host, mode = "builtin" stays strictly disabled with zero network packets
        val preservedBuiltin = OcrConfig(host = "127.0.0.1", port = server.port, autoIndex = true, mode = "builtin")
        assertFalse(preservedBuiltin.configured)
        assertEquals("" to DEFAULT_OCR_PORT, preservedBuiltin.effectiveEndpoint())
        val tinyImg = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val tinyPdf = "%PDF-1.7\n%%EOF".toByteArray(Charsets.US_ASCII)
        assertEquals("连接失败", OcrClient.ping(preservedBuiltin).error)
        assertEquals("连接失败", OcrClient.recognizeBytes(tinyImg, config = preservedBuiltin).error)
        assertEquals("连接失败", OcrClient.enqueueAutoIndex(tinyImg, config = preservedBuiltin).error)
        assertEquals(
            "连接失败",
            OcrClient.recognizePdfBytesZones(
                pdfBytes = tinyPdf,
                totalPages = 1,
                zones = PdfZonesConfig(main = NormalizedRect.DEFAULT_MAIN, pageRangeSpec = "1"),
                config = preservedBuiltin,
            ).error,
        )
        assertTrue(OcrClient.fetchCapabilities(preservedBuiltin).isEmpty())
        assertEquals(0, server.requestCount)

        // Unlocked official mode ("builtin_cn") unseals official endpoint
        val cnCfg = OcrConfig(mode = "builtin_cn")
        assertEquals("builtin_cn", cnCfg.mode)
        assertTrue(cnCfg.configured)
        assertEquals(unsealedBuiltin, cnCfg.effectiveEndpoint())

        // Backward-compatible deserialization of legacy JSON without "mode" defaults to builtin (disabled)
        val legacy = RunNoteJson.decodeFromString<OcrConfig>("""{"host":"","port":18620,"autoIndex":true}""")
        assertEquals("builtin", legacy.mode)
        assertFalse(legacy.configured)
        assertEquals("" to DEFAULT_OCR_PORT, legacy.effectiveEndpoint())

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

        // VaultManager.saveOcrConfig persists custom, builtin, and builtin_cn modes cleanly
        val tmpDir = java.nio.file.Files.createTempDirectory("runnote_ocr_cfg_").toFile()
        try {
            val vm = VaultManager(dataDir = tmpDir, kdfIterations = 1_000)
            vm.initVault(mode = "local")
            assertEquals("builtin", vm.getConfig().ocr.mode)
            assertFalse(vm.getConfig().ocr.configured)
            val savedCustom = vm.saveOcrConfig("192.168.1.88", 18620, autoIndex = false, mode = "custom")
            assertEquals("custom", savedCustom.mode)
            assertEquals("192.168.1.88", savedCustom.host)
            assertFalse(savedCustom.autoIndex)
            val savedCn = vm.saveOcrConfig("192.168.1.88", 18620, autoIndex = true, mode = "builtin_cn")
            assertEquals("builtin_cn", savedCn.mode)
            assertTrue(savedCn.configured)
            assertEquals(unsealedBuiltin, savedCn.effectiveEndpoint())
            val savedBuiltin = vm.saveOcrConfig("", 18620, autoIndex = true, mode = "builtin")
            assertEquals("builtin", savedBuiltin.mode)
            assertFalse(savedBuiltin.configured)
            assertEquals("" to DEFAULT_OCR_PORT, savedBuiltin.effectiveEndpoint())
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

    @Test
    fun pdfPassthroughPayloadLimitAndLongScreenshotScaling() = runTest {
        // 1. > 15 MiB raw upload rejected before hitting network
        val huge = ByteArray(OcrClient.MAX_RAW_UPLOAD_BYTES + 1)
        val hugeRes = OcrClient.recognizeBytes(huge, mime = "application/pdf", host = "127.0.0.1", port = server.port)
        assertFalse(hugeRes.ok)
        assertEquals("PAYLOAD_TOO_LARGE", hugeRes.code)
        assertEquals("文件体积过大", hugeRes.error)
        assertEquals(0, server.requestCount)

        // 2. application/pdf and %PDF- magic header bypass image decoding cleanly
        val pdfBytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".toByteArray(Charsets.US_ASCII)
        val (out1, mime1) = OcrClient.preprocessImageForOcr(pdfBytes, "application/pdf")
        assertEquals("application/pdf", mime1)
        assertTrue(out1.contentEquals(pdfBytes))

        val (out2, mime2) = OcrClient.preprocessImageForOcr(pdfBytes, "application/octet-stream")
        assertEquals("application/pdf", mime2)
        assertTrue(out2.contentEquals(pdfBytes))
        assertFalse(OcrClient.isLongScreenshot(pdfBytes))

        // 3. Aspect-ratio-aware scaling rules matching ocr-hub v0.5.0
        assertFalse(OcrClient.isLongScreenshotDims(1920, 1080))
        assertEquals(1.0f, OcrClient.computeTargetOcrScale(1920, 1080), 1e-5f)

        assertFalse(OcrClient.isLongScreenshotDims(4000, 3000))
        assertEquals(3840f / 4000f, OcrClient.computeTargetOcrScale(4000, 3000), 1e-5f)

        // 1080x12000 ultra-long screenshot stays 1:1 instead of being crushed to 2048px
        assertTrue(OcrClient.isLongScreenshotDims(1080, 12000))
        assertEquals(1.0f, OcrClient.computeTargetOcrScale(1080, 12000), 1e-5f)

        // Wide ultra-long screenshot caps shortEdge <= 1440
        assertTrue(OcrClient.isLongScreenshotDims(2000, 12000))
        assertEquals(1440f / 2000f, OcrClient.computeTargetOcrScale(2000, 12000), 1e-5f)

        // Extreme height caps longEdge <= 16384
        assertTrue(OcrClient.isLongScreenshotDims(1200, 20000))
        assertEquals(16384f / 20000f, OcrClient.computeTargetOcrScale(1200, 20000), 1e-5f)
    }

    @Test
    fun http429SingleBackoffRetryMarkdownFormatAndAutoIndexMutex() = runTest {
        OcrClient.clearSessionCache()
        val mdAttempts = AtomicInteger(0)
        val persistent429Attempts = AtomicInteger(0)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val nowSec = System.currentTimeMillis() / 1000L
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"protocol":"OHP-v1","ticket":"v1.v050","server_nonce":"00112233445566778899aabbccddeeff","server_time":$nowSec,"expires_in":600}""")
                    }
                    "/v1/ocr?format=markdown" -> {
                        assertEquals("application/pdf", request.getHeader("Content-Type"))
                        val c = mdAttempts.incrementAndGet()
                        if (c == 1) {
                            MockResponse()
                                .setResponseCode(429)
                                .addHeader("Retry-After", "0.15")
                                .setBody("""{"error":"rate_limited"}""")
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/plain; charset=utf-8")
                                .setBody("| 项目 | 金额 |\n| --- | --- |\n| 云主机 | 120 |")
                        }
                    }
                    "/v1/ocr?format=json" -> {
                        persistent429Attempts.incrementAndGet()
                        MockResponse()
                            .setResponseCode(429)
                            .addHeader("Retry-After", "0.1")
                            .setBody("""{"error":"busy"}""")
                    }
                    "/v1/ocr?format=text" -> {
                        val cur = inFlight.incrementAndGet()
                        while (true) {
                            val prev = maxInFlight.get()
                            if (cur <= prev || maxInFlight.compareAndSet(prev, cur)) break
                        }
                        try {
                            Thread.sleep(35)
                        } finally {
                            inFlight.decrementAndGet()
                        }
                        MockResponse().setResponseCode(200).setBody("串行索引文本")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val pdfBytes = "%PDF-1.4\n%%EOF".toByteArray(Charsets.US_ASCII)
        val cfg = OcrConfig(host = "127.0.0.1", port = server.port, autoIndex = true, mode = "custom")

        // Single 429 retries once and succeeds with GFM table output
        val mdRes = OcrClient.recognizeBytes(pdfBytes, mime = "application/pdf", config = cfg, format = "markdown")
        assertTrue(mdRes.ok)
        assertEquals(2, mdAttempts.get())
        assertTrue(mdRes.text.contains("| 项目 | 金额 |"))

        // Persistent 429 stops after 1 retry (2 total attempts)
        val fail429 = OcrClient.recognizeBytes(pdfBytes, mime = "application/pdf", config = cfg, format = "json")
        assertFalse(fail429.ok)
        assertEquals("RATE_LIMITED", fail429.code)
        assertEquals(2, persistent429Attempts.get())

        // enqueueAutoIndex serializes concurrent batch calls 1-at-a-time
        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val batchResults = coroutineScope {
            (1..4).map {
                async(Dispatchers.IO) {
                    OcrClient.enqueueAutoIndex(imageBytes = img, mime = "image/png", config = cfg)
                }
            }.awaitAll()
        }
        assertTrue(batchResults.all { it.ok && it.text == "串行索引文本" })
        assertEquals(1, maxInFlight.get())
    }

    @Test
    fun ocrHubV060CapabilitiesZonesQueryAndMultiBatchStitching() = runTest {
        OcrClient.clearSessionCache()
        val queryPath = OcrClient.buildZonesQueryPath(
            format = "json",
            includeMarkdown = true,
            pagesSpec = "1-10",
            pageMapSpec = null,
            zMain = NormalizedRect.DEFAULT_MAIN,
            zHeader = NormalizedRect.DEFAULT_HEADER,
            zFooter = null,
            mirrorEven = true,
        )
        assertEquals(
            "/v1/ocr?format=json&include_markdown=1&pages=1-10&z_main=0.0500_0.0900_0.9000_0.8100&z_header=0.0500_0.0200_0.9000_0.0700&mirror=1",
            queryPath,
        )

        val batchCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path ?: ""
                return when {
                    p == "/v1/handshake" -> {
                        val nowSec = System.currentTimeMillis() / 1000L
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"protocol":"OHP-v1","ticket":"v1.v060","server_nonce":"00112233445566778899aabbccddeeff","server_time":$nowSec,"expires_in":600}""")
                    }
                    p == "/v1/models" -> {
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"data":[{"id":"ocr-default"}],"capabilities":["zones_v1","pages_v1","dual_markdown"]}""")
                    }
                    p.startsWith("/v1/ocr?format=json&include_markdown=1&pages=1-10") -> {
                        batchCalls.incrementAndGet()
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"text":"跨批次连续句子测试前半部分在第一批末尾未结束","zones":{"main":{"text":"跨批次连续句子测试前半部分在第一批末尾未结束","markdown":"跨批次连续句子测试前半部分在第一批末尾未结束"},"header":{"text":"第一章 系统概览"},"footer":{"text":"10"}}}"""
                            )
                    }
                    p.startsWith("/v1/ocr?format=json&include_markdown=1&pages=11-12") -> {
                        batchCalls.incrementAndGet()
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(
                                """{"text":"紧接着在第二批开头无缝衔接完成。","zones":{"main":{"text":"紧接着在第二批开头无缝衔接完成。","markdown":"紧接着在第二批开头无缝衔接完成。"},"header":{"text":"第一章 系统概览"},"footer":{"text":"注：实验环境为 Linux 6.8。"}}}"""
                            )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val cfg = OcrConfig(host = "127.0.0.1", port = server.port, autoIndex = true, mode = "custom")
        val caps = OcrClient.fetchCapabilities(cfg)
        assertTrue("zones_v1" in caps)
        OcrClient.clearSessionCache()
        assertTrue("zones_v1" in OcrClient.fetchCapabilities(cfg))

        val pdfBytes = "%PDF-1.7\n%%EOF".toByteArray(Charsets.US_ASCII)
        val zones = PdfZonesConfig(
            main = NormalizedRect.DEFAULT_MAIN,
            header = NormalizedRect.DEFAULT_HEADER,
            footer = NormalizedRect.DEFAULT_FOOTER,
            mirrorEven = true,
            pageRangeSpec = "1-12",
        )
        val progressSteps = ArrayList<Pair<Int, Int>>()
        val res = OcrClient.recognizePdfBytesZones(
            pdfBytes = pdfBytes,
            totalPages = 15,
            zones = zones,
            config = cfg,
            onProgress = { d, t -> progressSteps.add(d to t) },
        )
        assertTrue(res.ok)
        assertEquals(2, batchCalls.get())
        assertEquals(12, res.processedPages)
        assertEquals("跨批次连续句子测试前半部分在第一批末尾未结束紧接着在第二批开头无缝衔接完成。", res.main.text)
        assertEquals("[P1-12] 第一章 系统概览", res.header.text)
        assertEquals("[P11-12] 注：实验环境为 Linux 6.8。", res.footer.text)
        assertTrue(res.merged.text.startsWith("> 第一章 系统概览（P1-12）"))
        assertEquals(12 to 12, progressSteps.last())
    }

    @Test
    fun v070Concurrent401SingleFlightFailedTicketRefresh() = runTest {
        OcrClient.clearSessionCache()
        val handshakeCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val n = handshakeCalls.incrementAndGet()
                        Thread.sleep(35)
                        val nowSec = System.currentTimeMillis() / 1000L
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"protocol":"OHP-v1","ticket":"v1.gen.$n","server_nonce":"00112233445566778899aabbccddeeff","server_time":$nowSec,"expires_in":600}""")
                    }
                    "/v1/models" -> MockResponse().setResponseCode(200).setBody("""{"data":[]}""")
                    "/v1/ocr?format=text" -> {
                        val tk = request.getHeader("X-OCR-Ticket")
                        if (tk == "v1.gen.1") {
                            // Server restarted -> all concurrent requests carrying stale v1.gen.1 receive 401
                            MockResponse()
                                .setResponseCode(401)
                                .addHeader("X-OCR-Server-Time", "${System.currentTimeMillis() / 1000L}")
                        } else if (tk == "v1.gen.2") {
                            MockResponse().setResponseCode(200).setBody("单飞刷新成功")
                        } else {
                            MockResponse().setResponseCode(429).setBody("""{"detail":"redundant_handshake"}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val port = server.port
        assertTrue(OcrClient.ping("127.0.0.1", port).ok)
        assertEquals(1, handshakeCalls.get())

        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val batch = coroutineScope {
            (1..6).map {
                async(Dispatchers.IO) {
                    OcrClient.recognizeBytes(img, host = "127.0.0.1", port = port)
                }
            }.awaitAll()
        }
        assertTrue(batch.all { it.ok && it.text == "单飞刷新成功" })
        // 1 initial ping handshake + ONLY 1 single-flight refresh across all 6 concurrent 401s!
        assertEquals(2, handshakeCalls.get())
    }

    @Test
    fun v070ServerTimeHeaderFallbackOn409And401() = runTest {
        OcrClient.clearSessionCache()
        val handshakeCalls = AtomicInteger(0)
        val ocrCalls = AtomicInteger(0)
        val skewedServerSec = System.currentTimeMillis() / 1000L + 900L

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val n = handshakeCalls.incrementAndGet()
                        assertTrue(!request.getHeader("X-OCR-Proof").isNullOrBlank())
                        if (n == 1) {
                            // Return 409 with X-OCR-Server-Time header ONLY (non-JSON body)
                            MockResponse()
                                .setResponseCode(409)
                                .addHeader("X-OCR-Server-Time", skewedServerSec.toString())
                                .setBody("clock_skew")
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"protocol":"OHP-v1","ticket":"v1.hdr.$n","server_nonce":"aabbccddeeff00112233445566778899","expires_in":600}""")
                        }
                    }
                    "/v1/models" -> {
                        val reqTs = request.getHeader("X-OCR-Timestamp")?.toLongOrNull() ?: 0L
                        assertTrue("Expected calibrated timestamp near $skewedServerSec, got $reqTs", kotlin.math.abs(reqTs - skewedServerSec) <= 30L)
                        MockResponse().setResponseCode(200).setBody("""{"data":[]}""")
                    }
                    "/v1/ocr?format=text" -> MockResponse().setResponseCode(200).setBody("ok")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        // First test: 409 header-only calibration on handshake
        val pingOk = OcrClient.ping("127.0.0.1", server.port)
        assertTrue(pingOk.ok)
        assertEquals(2, handshakeCalls.get())

        // Second test: 401 header-only calibration on /v1/ocr followed by re-handshake accepting shifted clock
        val shiftedTarget = skewedServerSec + 600L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val n = handshakeCalls.incrementAndGet()
                        assertTrue(!request.getHeader("X-OCR-Proof").isNullOrBlank())
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"protocol":"OHP-v1","ticket":"v1.hdr.$n","server_nonce":"aabbccddeeff00112233445566778899","expires_in":600}""")
                    }
                    "/v1/ocr?format=text" -> {
                        val c = ocrCalls.incrementAndGet()
                        if (c == 1) {
                            MockResponse()
                                .setResponseCode(401)
                                .addHeader("X-OCR-Server-Time", shiftedTarget.toString())
                        } else {
                            val reqTs = request.getHeader("X-OCR-Timestamp")?.toLongOrNull() ?: 0L
                            assertTrue("Expected calibrated 401 retry ts near $shiftedTarget, got $reqTs", kotlin.math.abs(reqTs - shiftedTarget) <= 30L)
                            MockResponse().setResponseCode(200).setBody("401响应头校时成功")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val recRes = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = server.port)
        assertTrue(recRes.ok)
        assertEquals("401响应头校时成功", recRes.text)
    }

    @Test
    fun v070DualClockExpiryAndAdaptiveRefreshMargin() = runTest {
        OcrClient.clearSessionCache()
        assertEquals(5.0, OcrClient.computeRefreshMarginSec(15.0), 1e-6)
        assertEquals(10.0, OcrClient.computeRefreshMarginSec(50.0), 1e-6)
        assertEquals(60.0, OcrClient.computeRefreshMarginSec(600.0), 1e-6)

        var fakeMono = 1_000.0
        var fakeWall = 1_700_000_000.0
        OcrClient.monoTimeSecProvider = { fakeMono }
        OcrClient.wallTimeSecProvider = { fakeWall }

        val handshakeCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> {
                        val n = handshakeCalls.incrementAndGet()
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"protocol":"OHP-v1","ticket":"v1.clk.$n","server_nonce":"00112233445566778899aabbccddeeff","server_time":${fakeWall.toLong()},"expires_in":100}""")
                    }
                    "/v1/ocr?format=text" -> MockResponse().setResponseCode(200).setBody(request.getHeader("X-OCR-Ticket").orEmpty())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        // expires_in=100s -> adaptive margin = 20s -> fresh while remaining > 20s
        val r1 = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = server.port)
        assertEquals("v1.clk.1", r1.text)
        assertEquals(1, handshakeCalls.get())

        // Simulate Android Doze/suspend: monotonic clock barely advanced (+5s), but wall clock advanced +85s (remaining 15s <= 20s margin!)
        fakeMono += 5.0
        fakeWall += 85.0
        val r2 = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = server.port)
        assertEquals("v1.clk.2", r2.text)
        assertEquals(2, handshakeCalls.get())

        // Simulate wall clock frozen/rolled back (+0s) while monotonic clock advanced +85s -> monotonic expiry ALSO triggers refresh!
        fakeMono += 85.0
        val r3 = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = server.port)
        assertEquals("v1.clk.3", r3.text)
        assertEquals(3, handshakeCalls.get())
    }

    @Test
    fun v070Http3xxRedirectBlockedAndNoHeaderLeak() = runTest {
        OcrClient.clearSessionCache()
        assertFalse(OcrClient.defaultHttpClient.followRedirects)
        assertFalse(OcrClient.defaultHttpClient.followSslRedirects)

        val hitPaths = java.util.Collections.synchronizedList(ArrayList<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                hitPaths.add(p)
                return when (p) {
                    "/v1/handshake" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"protocol":"OHP-v1","ticket":"v1.redir","server_nonce":"00112233445566778899aabbccddeeff","expires_in":600}""")
                    "/v1/ocr?format=text" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "http://127.0.0.1:${server.port}/leaked-target")
                    "/leaked-target" -> MockResponse().setResponseCode(200).setBody("LEAKED")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        // Pass a custom OkHttpClient whose followRedirects is true by default -> OcrClient MUST enforce followRedirects(false)!
        val customRedirectingClient = okhttp3.OkHttpClient.Builder().followRedirects(true).followSslRedirects(true).build()
        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val res = OcrClient.recognizeBytes(
            imageBytes = img,
            host = "127.0.0.1",
            port = server.port,
            httpClient = customRedirectingClient,
        )
        assertFalse(res.ok)
        assertEquals("REDIRECT_BLOCKED", res.code)
        assertEquals("服务重定向已拦截", res.error)
        assertFalse("Must never follow 3xx redirect to /leaked-target: $hitPaths", "/leaked-target" in hitPaths)
    }

    @Test
    fun v070ResponseSizeCap64MiBAndFastApi422DetailFormatting() = runTest {
        OcrClient.clearSessionCache()
        assertEquals(64 * 1024 * 1024, OcrClient.MAX_RESPONSE_BYTES)

        // Direct stream limit check
        try {
            OcrClient.readStreamWithLimit(java.io.ByteArrayInputStream(ByteArray(128)), maxBytes = 64)
            fail("Expected ResponseTooLargeException")
        } catch (_: OcrClient.ResponseTooLargeException) {
            // expected
        }

        // Builtin host redaction check on FastAPI 422 array detail
        val (builtinHost, _) = OcrClient.unsealBuiltinEndpoint()
        val raw422 = """{"detail":[{"loc":["query","pages"],"msg":"页码超出范围 ($builtinHost)"},{"loc":["query","z_main"],"msg":"区域无效"}]}"""
        val parsedDetail = OcrClient.parseErrorDetail(raw422.toByteArray(Charsets.UTF_8))
        assertEquals("query.pages: 页码超出范围 ([已隐藏]); query.z_main: 区域无效", parsedDetail)
        assertFalse(parsedDetail.contains(builtinHost))

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/handshake" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"protocol":"OHP-v1","ticket":"v1.cap","server_nonce":"00112233445566778899aabbccddeeff","expires_in":600}""")
                    "/v1/ocr?format=text" -> MockResponse()
                        .setResponseCode(422)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"detail":[{"loc":["query","pages"],"msg":"页码无效"},{"loc":["body"],"msg":"缺少图像内容"}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val img = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val r422 = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = server.port)
        assertFalse(r422.ok)
        assertEquals("BAD_REQUEST", r422.code)
        assertEquals("query.pages: 页码无效; body: 缺少图像内容", r422.error)

        // Raw HTTP server advertising > 64 MiB Content-Length -> rejected immediately without allocating > 64 MiB
        val rawSock = java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val rawThread = Thread(
            {
                repeat(2) {
                    val s = runCatching { rawSock.accept() }.getOrNull() ?: return@Thread
                    s.use { conn ->
                        val ins = java.io.BufferedInputStream(conn.getInputStream())
                        val hdr = java.io.ByteArrayOutputStream()
                        var st = 0
                        while (st < 4) {
                            val b = ins.read()
                            if (b < 0) break
                            hdr.write(b)
                            st = when {
                                st == 0 && b == '\r'.code -> 1
                                st == 1 && b == '\n'.code -> 2
                                st == 1 && b == '\r'.code -> 1
                                st == 2 && b == '\r'.code -> 3
                                st == 3 && b == '\n'.code -> 4
                                st == 3 && b == '\r'.code -> 1
                                else -> 0
                            }
                        }
                        val reqLine = String(hdr.toByteArray(), Charsets.ISO_8859_1).lineSequence().firstOrNull().orEmpty()
                        val out = conn.getOutputStream()
                        if ("/v1/handshake" in reqLine) {
                            val jb = """{"protocol":"OHP-v1","ticket":"v1.big","server_nonce":"00112233445566778899aabbccddeeff","expires_in":600}""".toByteArray(Charsets.UTF_8)
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${jb.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.write(jb)
                        } else {
                            val overCap = OcrClient.MAX_RESPONSE_BYTES.toLong() + 4096L
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: $overCap\r\nConnection: close\r\n\r\noversized".toByteArray(Charsets.ISO_8859_1))
                        }
                        out.flush()
                    }
                }
            },
            "mock-oversized-ocr",
        ).apply {
            isDaemon = true
            start()
        }
        try {
            val rBig = OcrClient.recognizeBytes(img, host = "127.0.0.1", port = rawSock.localPort)
            assertFalse(rBig.ok)
            assertEquals("RESPONSE_TOO_LARGE", rBig.code)
            assertEquals("响应体积超出上限", rBig.error)
        } finally {
            runCatching { rawSock.close() }
            rawThread.join(1_000L)
        }
    }
}
