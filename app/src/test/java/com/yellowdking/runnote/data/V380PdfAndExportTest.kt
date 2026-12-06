package com.yellowdking.runnote.data

import com.yellowdking.runnote.core.export.NotePdfImageExporter
import com.yellowdking.runnote.core.registry.NoteBlockRegistry
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V380PdfAndExportTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Before
    fun setUp() {
        NoteBlockRegistry.resetDefaults()
    }

    @After
    fun tearDown() {
        NoteBlockRegistry.resetDefaults()
    }

    private fun buildSyntheticPdfBytes(pageCount: Int): ByteArray {
        val sb = StringBuilder()
        sb.append("%PDF-1.7\n")
        sb.append("% Comment mentioning /Type /Page should be ignored\n")
        sb.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R /PageMode /UseOutlines /PageLabels << >> >>\nendobj\n")
        val kids = (0 until pageCount).joinToString(" ") { "${it + 3} 0 R" }
        sb.append("2 0 obj\n<< /Type /Pages /Kids [ $kids ] /Count $pageCount >>\nendobj\n")
        for (i in 0 until pageCount) {
            val objId = i + 3
            sb.append("$objId 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>\nendobj\n")
        }
        sb.append("%%EOF\n")
        return sb.toString().toByteArray(StandardCharsets.ISO_8859_1)
    }

    @Test
    fun pureJvmPdfPageInspectorAndInkStrokeJsonRoundTrip() {
        val pdf3 = buildSyntheticPdfBytes(3)
        assertTrue(OfficeCodec.isPdfHeader(pdf3))
        assertEquals(3, OfficeCodec.inspectPdfPageCountJvm(pdf3))
        assertEquals(3, OfficeCodec.inspectPdfPageCount(pdf3))

        val parsed = OfficeCodec.parseBytes(pdf3, "架构设计稿.pdf", OfficeCodec.PDF_MIME)
        assertEquals("pdf", parsed.docKind)
        assertEquals("pdf", parsed.docType)
        assertEquals("pdf", parsed.format)
        assertFalse(parsed.editable)
        assertEquals(3, parsed.pageCount)

        // Compressed object-stream style PDF where leaf /Type /Page objects are inside streams, leaving /Pages /Count
        val objStreamPdf = (
            "%PDF-1.6\n" +
                "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n" +
                "2 0 obj << /Type /Pages /Count 7 /Kids [ 10 0 R ] >> endobj\n" +
                "%%EOF\n"
            ).toByteArray(StandardCharsets.ISO_8859_1)
        assertEquals(7, OfficeCodec.inspectPdfPageCountJvm(objStreamPdf))

        // Non-PDF payloads must return 0
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertFalse(OfficeCodec.isPdfHeader(fakePng))
        assertEquals(0, OfficeCodec.inspectPdfPageCountJvm(fakePng))
        assertEquals(0, OfficeCodec.inspectPdfPageCount(ByteArray(0)))

        // PDF ink stroke JSON round-trip & coordinate clamping
        val rawPages = mapOf(
            2 to listOf(
                PdfInkStroke(
                    tool = "highlighter",
                    colorHex = "#E08A2E",
                    widthRatio = 0.020f,
                    alpha = 0.36f,
                    points = listOf(
                        PdfNormalizedPoint(0.12f, 0.25f),
                        PdfNormalizedPoint(0.85f, 0.25f),
                    ),
                )
            ),
            0 to listOf(
                PdfInkStroke(
                    tool = "pen",
                    colorHex = "#D94B4B",
                    widthRatio = 0.004f,
                    alpha = 0.96f,
                    points = listOf(
                        PdfNormalizedPoint(-0.15f, 0.10f),
                        PdfNormalizedPoint(0.50f, 1.25f),
                    ),
                )
            ),
        )
        val json = OfficeCodec.encodePdfAnnotationsJson(rawPages)
        assertTrue(json.isNotBlank())

        val decoded = OfficeCodec.decodePdfAnnotationsJson(json)
        assertEquals(listOf(0, 2), decoded.keys.toList())
        assertEquals("pen", decoded[0]!!.single().tool)
        assertEquals(0f, decoded[0]!!.single().points[0].x, 1e-4f)
        assertEquals(1f, decoded[0]!!.single().points[1].y, 1e-4f)
        assertEquals("highlighter", decoded[2]!!.single().tool)
        assertEquals("#E08A2E", decoded[2]!!.single().colorHex)

        assertEquals("", OfficeCodec.encodePdfAnnotationsJson(emptyMap()))
        assertTrue(OfficeCodec.decodePdfAnnotationsJson("").isEmpty())

        // DocAttachmentData JSON encode/parse round-trip
        val docModel = DocAttachmentData(
            id = "doc-pdf-rt",
            assetId = "a".repeat(64),
            fileName = "季度复盘.pdf",
            mime = OfficeCodec.PDF_MIME,
            docKind = "pdf",
            docType = "pdf",
            pageCount = 3,
            pdfAnnotationsJson = json,
            sizeBytes = pdf3.size.toLong(),
        )
        val contentObj = buildJsonObject {
            put("docAttachments", buildJsonArray { add(encodeDocAttachmentJson(docModel)) })
        }
        val reparsed = parseTextDocAttachments(contentObj).single()
        assertTrue(reparsed.isPdf)
        assertEquals("pdf", reparsed.docType)
        assertEquals("pdf", reparsed.docKind)
        assertEquals(3, reparsed.pageCount)
        assertEquals(json, reparsed.pdfAnnotationsJson)
    }

    @Test
    fun smartPageBreakRowFinderAvoidsDarkTextBandsAndNarrowGlyphGaps() {
        val totalH = 3600
        val paperLum = 251
        val inkLum = 42
        val lum = IntArray(totalH) { paperLum }

        // Populate regular 28px dark text lines separated by 20px whitespace gaps
        var lineTop = 80
        while (lineTop + 28 < totalH - 60) {
            for (r in lineTop until (lineTop + 28)) {
                lum[r] = inkLum
            }
            lineTop += 48
        }

        // Force a dark text band right across y = 1570 (spanning 1556..1584) with a 2px internal glyph gap
        for (r in 1532..1555) lum[r] = paperLum // 24px clean inter-line whitespace
        for (r in 1556..1584) lum[r] = inkLum
        lum[1566] = paperLum // 2px internal horizontal stroke gap (e.g., inside '三' or '=')
        lum[1567] = paperLum

        val break1 = NotePdfImageExporter.findCleanBreakRow(
            rowLuminance = lum,
            startY = 0,
            maxSliceHeight = 1570,
        )
        assertTrue("Expected break before dark text band at 1556, got $break1", break1 in 1532..1555)
        assertTrue("Break row must land on clean paper luminance", lum[break1] >= 235)

        val break2 = NotePdfImageExporter.findCleanBreakRow(
            rowLuminance = lum,
            startY = break1,
            maxSliceHeight = 1570,
        )
        assertTrue(break2 > break1 + 700)
        assertTrue("Second page break must also land on clean paper", lum[break2] >= 235)

        val break3 = NotePdfImageExporter.findCleanBreakRow(
            rowLuminance = lum,
            startY = break2,
            maxSliceHeight = 1570,
        )
        assertEquals(totalH, break3)

        // Dense image fallback (no row >= 235): picks the brightest row near idealEnd
        val darkImageLum = IntArray(2200) { 65 }
        darkImageLum[1492] = 198
        val denseBreak = NotePdfImageExporter.findCleanBreakRow(
            rowLuminance = darkImageLum,
            startY = 0,
            maxSliceHeight = 1570,
        )
        assertEquals(1492, denseBreak)

        // Filename sanitization check
        val dummyNote = Note(id = "n1", title = "2026/Q4:架构*纪要?")
        assertEquals("2026_Q4_架构_纪要_.pdf", NotePdfImageExporter.safeExportFileName(dummyNote, ".pdf"))
    }

    @Test
    fun inlinePdfAttachmentBlockVaultSearchAndExcerptIndexing() {
        val vaultDir = File(tmpDir.root, "vault_v380_pdf")
        val vm = VaultManager(dataDir = vaultDir, kdfIterations = 1_000, historyMinIntervalMs = 0L)
        vm.initVault("local", "")

        val pdf4 = buildSyntheticPdfBytes(4)
        val (aid, savedMime) = vm.saveAsset(pdf4, OfficeCodec.PDF_MIME)
        val sampleAnn = OfficeCodec.encodePdfAnnotationsJson(
            mapOf(
                0 to listOf(
                    PdfInkStroke(
                        tool = "pen",
                        colorHex = "#4B8B78",
                        widthRatio = 0.004f,
                        alpha = 0.96f,
                        points = listOf(PdfNormalizedPoint(0.2f, 0.3f), PdfNormalizedPoint(0.6f, 0.4f)),
                    )
                )
            )
        )
        val pdfDoc = DocAttachmentData(
            id = "doc-pdf-01",
            assetId = aid,
            fileName = "零信任网关手册.pdf",
            mime = savedMime,
            docKind = "pdf",
            docType = "pdf",
            pageCount = 4,
            pdfAnnotationsJson = sampleAnn,
            sizeBytes = pdf4.size.toLong(),
            summary = "双向证书轮换细则",
        )

        val created = vm.createNote(
            type = "text",
            title = "安全规范附件",
            content = buildJsonObject {
                put("markdown", "![零信任网关手册.pdf](doc://doc-pdf-01)")
                put("html", "")
                put("embeds", buildJsonArray {})
                put("docAttachments", buildJsonArray { add(encodeDocAttachmentJson(pdfDoc)) })
            },
        )

        val (searchText, excerpt) = VaultManager.extractSearchAndExcerpt(created)
        assertEquals("[PDF · 4页] 零信任网关手册.pdf", excerpt)
        assertTrue("零信任网关手册.pdf" in searchText)
        assertTrue("PDF" in searchText)
        assertTrue("4页" in searchText)
        assertTrue("双向证书轮换细则" in searchText)

        assertEquals(1, vm.searchNotes("零信任网关手册").size)
        assertEquals(1, vm.searchNotes("PDF").size)
        assertEquals(1, vm.searchNotes("4页").size)
        assertEquals(1, vm.searchNotes("证书轮换").size)

        val reloaded = vm.getNote(created.id)
        val reloadedDoc = parseTextDocAttachments(reloaded.content).single()
        assertTrue(reloadedDoc.isPdf)
        assertEquals("pdf", reloadedDoc.docType)
        assertEquals(4, reloadedDoc.pageCount)
        assertEquals(1, OfficeCodec.decodePdfAnnotationsJson(reloadedDoc.pdfAnnotationsJson)[0]?.size)

        vm.forceClearMemory()
    }
}
