package com.yellowdking.runnote.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OcrClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun ocrConfigAlwaysConfiguredLocallyWithZeroOutboundPackets() = runTest {
        val defCfg = OcrConfig()
        assertEquals("offline", defCfg.mode)
        assertTrue(defCfg.configured)
        assertTrue(defCfg.autoIndex)
        assertEquals("" to 0, defCfg.effectiveEndpoint())

        for (legacyMode in listOf("builtin", "builtin_cn", "custom", "offline", "unknown")) {
            val legacyCfg = OcrConfig(
                host = "127.0.0.1",
                port = server.port,
                autoIndex = true,
                mode = legacyMode,
            )
            assertTrue("Mode $legacyMode must report configured=true locally", legacyCfg.configured)
            assertEquals("offline", normalizeOcrMode(legacyCfg.mode))
            assertTrue(OcrClient.fetchCapabilities(legacyCfg).isEmpty())

            val emptyImgRes = OcrClient.recognizeBytes(ByteArray(0), config = legacyCfg)
            assertFalse(emptyImgRes.ok)
            assertEquals("INVALID_IMAGE", emptyImgRes.code)

            val emptyAutoRes = OcrClient.enqueueAutoIndex(ByteArray(0), config = legacyCfg)
            assertFalse(emptyAutoRes.ok)
            assertEquals("INVALID_IMAGE", emptyAutoRes.code)
        }

        // Legacy JSON without "mode" deserializes cleanly and reports configured = true
        val legacyJson = RunNoteJson.decodeFromString<OcrConfig>("""{"host":"10.0.0.5","port":18620,"autoIndex":false}""")
        assertFalse(legacyJson.autoIndex)
        assertTrue(legacyJson.configured)
        assertEquals("offline", normalizeOcrMode(legacyJson.mode))

        // VaultManager normalizes all OCR configurations to pure local "offline" while preserving autoIndex
        val tmpDir = java.nio.file.Files.createTempDirectory("runnote_ocr_cfg_").toFile()
        try {
            val vm = VaultManager(dataDir = tmpDir, kdfIterations = 1_000)
            vm.initVault(mode = "local")
            assertEquals("offline", vm.getConfig().ocr.mode)
            assertTrue(vm.getConfig().ocr.configured)
            assertTrue(vm.getConfig().ocr.autoIndex)

            val savedDisabledIdx = vm.saveOcrConfig("192.168.1.88", 18620, autoIndex = false, mode = "custom")
            assertEquals("offline", savedDisabledIdx.mode)
            assertEquals("", savedDisabledIdx.host)
            assertEquals(0, savedDisabledIdx.port)
            assertFalse(savedDisabledIdx.autoIndex)
            assertTrue(savedDisabledIdx.configured)
            vm.forceClearMemory()
        } finally {
            tmpDir.deleteRecursively()
        }

        assertEquals(0, server.requestCount)
    }

    @Test
    fun pdfPassthroughPayloadLimitAndLongScreenshotScaling() = runTest {
        val huge = ByteArray(OcrClient.MAX_RAW_UPLOAD_BYTES + 1)
        val hugeRes = OcrClient.recognizeBytes(huge, mime = "application/pdf")
        assertFalse(hugeRes.ok)
        assertEquals("PAYLOAD_TOO_LARGE", hugeRes.code)
        assertEquals("文件体积过大", hugeRes.error)

        val pdfBytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".toByteArray(Charsets.US_ASCII)
        val (out1, mime1) = OcrClient.preprocessImageForOcr(pdfBytes, "application/pdf")
        assertEquals("application/pdf", mime1)
        assertTrue(out1.contentEquals(pdfBytes))

        val (out2, mime2) = OcrClient.preprocessImageForOcr(pdfBytes, "application/octet-stream")
        assertEquals("application/pdf", mime2)
        assertTrue(out2.contentEquals(pdfBytes))
        assertFalse(OcrClient.isLongScreenshot(pdfBytes))

        assertFalse(OcrClient.isLongScreenshotDims(1920, 1080))
        assertEquals(1.0f, OcrClient.computeTargetOcrScale(1920, 1080), 1e-5f)

        assertFalse(OcrClient.isLongScreenshotDims(4000, 3000))
        assertEquals(3840f / 4000f, OcrClient.computeTargetOcrScale(4000, 3000), 1e-5f)

        assertTrue(OcrClient.isLongScreenshotDims(1080, 12000))
        assertEquals(1.0f, OcrClient.computeTargetOcrScale(1080, 12000), 1e-5f)

        assertTrue(OcrClient.isLongScreenshotDims(2000, 12000))
        assertEquals(1440f / 2000f, OcrClient.computeTargetOcrScale(2000, 12000), 1e-5f)

        assertTrue(OcrClient.isLongScreenshotDims(1200, 20000))
        assertEquals(16384f / 20000f, OcrClient.computeTargetOcrScale(1200, 20000), 1e-5f)
    }

    @Test
    fun localPdfZonesValidationAndBatchStitching() = runTest {
        val pdfBytes = "%PDF-1.7\n%%EOF".toByteArray(Charsets.US_ASCII)

        val emptyPdf = OcrClient.recognizePdfBytesZones(
            pdfBytes = ByteArray(0),
            totalPages = 1,
            zones = PdfZonesConfig(main = NormalizedRect.DEFAULT_MAIN),
        )
        assertFalse(emptyPdf.ok)
        assertEquals("INVALID_IMAGE", emptyPdf.code)

        val hugePdf = OcrClient.recognizePdfBytesZones(
            pdfBytes = ByteArray(OcrClient.MAX_RAW_UPLOAD_BYTES + 1),
            totalPages = 1,
            zones = PdfZonesConfig(main = NormalizedRect.DEFAULT_MAIN),
        )
        assertFalse(hugePdf.ok)
        assertEquals("PAYLOAD_TOO_LARGE", hugePdf.code)

        val noZones = OcrClient.recognizePdfBytesZones(
            pdfBytes = pdfBytes,
            totalPages = 1,
            zones = PdfZonesConfig(main = null, header = null, footer = null),
        )
        assertFalse(noZones.ok)
        assertEquals("NO_ZONES", noZones.code)

        val badPages = OcrClient.recognizePdfBytesZones(
            pdfBytes = pdfBytes,
            totalPages = 3,
            zones = PdfZonesConfig(main = NormalizedRect.DEFAULT_MAIN, pageRangeSpec = "1-9"),
        )
        assertFalse(badPages.ok)
        assertEquals("BAD_PAGES", badPages.code)

        val pieces = listOf(
            PageZonePiece(
                origPage = 1,
                origEndPage = 10,
                mainText = "跨批次连续句子测试前半部分在第一批末尾未结束",
                mainMarkdown = "跨批次连续句子测试前半部分在第一批末尾未结束",
                headerText = "第一章 系统概览",
                footerText = "10",
            ),
            PageZonePiece(
                origPage = 11,
                origEndPage = 12,
                mainText = "紧接着在第二批开头无缝衔接完成。",
                mainMarkdown = "紧接着在第二批开头无缝衔接完成。",
                headerText = "第一章 系统概览",
                footerText = "注：实验环境为 Linux 6.8。",
            ),
        )
        val assembled = DocumentCropEngine.assembleMultiZonePages(
            pieces = pieces,
            hasHeaderZone = true,
            hasFooterZone = true,
        )
        assertTrue(assembled.ok)
        assertEquals("跨批次连续句子测试前半部分在第一批末尾未结束紧接着在第二批开头无缝衔接完成。", assembled.main.text)
        assertEquals("[P1-12] 第一章 系统概览", assembled.header.text)
        assertEquals("[P11-12] 注：实验环境为 Linux 6.8。", assembled.footer.text)
        assertTrue(assembled.merged.text.startsWith("> 第一章 系统概览（P1-12）"))
    }

    @Test
    fun concurrentAutoIndexMutexSerializesCleanly() = runTest {
        val batchResults = coroutineScope {
            (1..6).map {
                async(Dispatchers.IO) {
                    OcrClient.enqueueAutoIndex(
                        imageBytes = ByteArray(OcrClient.MAX_RAW_UPLOAD_BYTES + 1),
                        mime = "image/png",
                    )
                }
            }.awaitAll()
        }
        assertTrue(batchResults.all { !it.ok && it.code == "PAYLOAD_TOO_LARGE" })
        assertEquals(0, server.requestCount)
    }
}
