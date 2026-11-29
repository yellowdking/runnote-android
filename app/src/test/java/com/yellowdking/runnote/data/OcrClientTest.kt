package com.yellowdking.runnote.data

import kotlinx.coroutines.test.runTest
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
    }
}