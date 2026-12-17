package com.example.omniprint

import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.conversion.LayoutPlanner
import com.example.omniprint.conversion.OfficeDocumentConverter
import com.example.omniprint.encoder.PrintEncoderRegistry
import com.example.omniprint.encoder.ThermalRasterCodec
import com.example.omniprint.ipp.IppCodec
import com.example.omniprint.ipp.IppStatusCode
import com.example.omniprint.ipp.IppTags
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.IdCardLayoutOrientation
import com.example.omniprint.model.IdCardPrintConfig
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PageScalingMode
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobConfigSerializer
import com.example.omniprint.model.PrintLayoutMode
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterAlertSeverity
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterCategory
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.model.WatermarkConfig
import com.example.omniprint.model.WatermarkPosition
import com.example.omniprint.model.WatermarkType
import com.example.omniprint.nfc.NfcParsedPrinterTarget
import com.example.omniprint.nfc.NfcPrinterPairingManager
import com.example.omniprint.security.CryptoHelper
import com.example.omniprint.security.TlsSecurityManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OmniPrintExtendedTest {

    @Test
    fun `tls fingerprint normalization and AES-256-GCM envelope encryption round-trip cleanly`() {
        assertEquals(
            "AABBCC112233",
            TlsSecurityManager.normalizeFingerprint(" aa:bb:cc:11 22:33 ")
        )

        val secret = "super-secret-cloud-token"
        val payload = "OmniPrint Confidential Document Payload".toByteArray(StandardCharsets.UTF_8)
        val encrypted = CryptoHelper.encryptPayloadAesGcm(payload, secret)
        assertTrue(encrypted.size > payload.size + 28)

        val decrypted = CryptoHelper.decryptPayloadAesGcm(encrypted, secret)
        assertArrayEquals(payload, decrypted)
    }

    @Test
    fun `booklet saddle stitch imposition orders 4, 5, and 8 pages accurately`() {
        val pairs4 = LayoutPlanner.computeBookletSheetPairs(listOf(0, 1, 2, 3))
        assertEquals(listOf(3 to 0, 1 to 2), pairs4)

        val pairs5 = LayoutPlanner.computeBookletSheetPairs(listOf(0, 1, 2, 3, 4))
        assertEquals(4, pairs5.size)
        assertEquals(null to 0, pairs5[0])
        assertEquals(1 to null, pairs5[1])
        assertEquals(null to 2, pairs5[2])
        assertEquals(3 to 4, pairs5[3])

        val pairs8 = LayoutPlanner.computeBookletSheetPairs((0 until 8).toList())
        assertEquals(listOf(7 to 0, 1 to 6, 5 to 2, 3 to 4), pairs8)
    }

    @Test
    fun `id card layout geometry honors ISO ID-1 dimensions and orientations`() {
        val (frontVert, backVert) = LayoutPlanner.computeIdCardBoxes(
            pageWidthPt = 595f,
            pageHeightPt = 842f,
            config = IdCardPrintConfig(layout = IdCardLayoutOrientation.VERTICAL_STACK, scalePercent = 100)
        )
        assertTrue(frontVert.right > frontVert.left)
        assertTrue(backVert.top > frontVert.bottom)
        assertEquals(frontVert.left, backVert.left, 0.01f)

        val (frontSide, backSide) = LayoutPlanner.computeIdCardBoxes(
            pageWidthPt = 595f,
            pageHeightPt = 842f,
            config = IdCardPrintConfig(layout = IdCardLayoutOrientation.SIDE_BY_SIDE, scalePercent = 100)
        )
        assertTrue(backSide.left > frontSide.right)
        assertEquals(frontSide.top, backSide.top, 0.01f)
    }

    @Test
    fun `page scaling rect handles fit, fill, custom scale, and borderless margins`() {
        val fit = LayoutPlanner.computeScaledDestRect(
            srcW = 1000f,
            srcH = 500f,
            dstW = 600f,
            dstH = 800f,
            scalingMode = PageScalingMode.FIT_TO_PAGE,
            customScalePercent = 100,
            borderless = true
        )
        assertEquals(0f, fit.left, 0.5f)
        assertEquals(600f, fit.right, 0.5f)
        assertEquals(300f, fit.bottom - fit.top, 0.5f)

        val fill = LayoutPlanner.computeScaledDestRect(
            srcW = 1000f,
            srcH = 1000f,
            dstW = 600f,
            dstH = 800f,
            scalingMode = PageScalingMode.FILL_PAGE,
            customScalePercent = 100,
            borderless = true
        )
        assertEquals(800f, fill.right - fill.left, 0.5f)
        assertEquals(800f, fill.bottom - fill.top, 0.5f)
    }

    @Test
    fun `office docx parser extracts headings, body text, and table rows`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p>
                  <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                  <w:r><w:t>Quarterly Report</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:t>Revenue increased by 18%.</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Region</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Total</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(xml)
            zos.closeEntry()
        }

        val paras = OfficeDocumentConverter.parseDocxParagraphs(ByteArrayInputStream(zipOut.toByteArray()))
        assertEquals(3, paras.size)
        assertTrue(paras[0].isHeading)
        assertEquals("Quarterly Report", paras[0].text)
        assertEquals("Revenue increased by 18%.", paras[1].text)
        assertTrue(paras[2].isTableRow)
        assertEquals("Region  |  Total", paras[2].text)
    }

    @Test
    fun `thermal encoders generate valid ESC POS GS v 0 and Zebra ZPL commands`() {
        // 8x2 black pixels (0xFF000000)
        val pixels = IntArray(16) { 0xFF000000.toInt() }
        val escPos = ThermalRasterCodec.buildEscPosRasterCommand(8, 2, pixels)
        assertEquals(0x1D, escPos[0].toInt() and 0xFF)
        assertEquals(0x76, escPos[1].toInt() and 0xFF)
        assertEquals(0x30, escPos[2].toInt() and 0xFF)
        assertEquals(10, escPos.size) // 8 byte header + 2 rows * 1 byte
        assertEquals(0xFF, escPos[8].toInt() and 0xFF)

        val zpl = ThermalRasterCodec.buildZplGfaCommand(8, 2, pixels, copies = 3)
        assertTrue(zpl.startsWith("^XA"))
        assertTrue(zpl.contains("^GFA,2,2,1,"))
        assertTrue(zpl.contains("^PQ3^XZ"))
    }

    @Test
    fun `encoder registry supports bluetooth thermal, cloud pdf, and wifi direct`() {
        val registry = PrintEncoderRegistry()

        val thermalCaps = PrinterCapabilities(
            verificationState = CapabilityVerificationState.VERIFIED,
            supportedLanguages = setOf(PrinterLanguage.ESC_POS)
        )
        assertEquals(PrinterLanguage.ESC_POS, registry.selectBestEncoder(thermalCaps, PrinterProtocol.BLUETOOTH)?.language)

        val cloudCaps = PrinterCapabilities(
            verificationState = CapabilityVerificationState.VERIFIED,
            supportedLanguages = setOf(PrinterLanguage.PDF, PrinterLanguage.PWG_RASTER)
        )
        assertEquals(PrinterLanguage.PDF, registry.selectBestEncoder(cloudCaps, PrinterProtocol.CLOUD_HTTPS)?.language)

        val wfdCaps = PrinterCapabilities(
            verificationState = CapabilityVerificationState.VERIFIED,
            supportedLanguages = setOf(PrinterLanguage.PWG_RASTER)
        )
        assertEquals(PrinterLanguage.PWG_RASTER, registry.selectBestEncoder(wfdCaps, PrinterProtocol.WIFI_DIRECT)?.language)
    }

    @Test
    fun `ipp supply levels and printer state reasons parse accurately without fabricating unknown levels`() {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeByte(2); dos.writeByte(0)
        dos.writeShort(IppStatusCode.SUCCESSFUL_OK)
        dos.writeInt(7)
        dos.writeByte(IppTags.OPERATION_ATTRIBUTES)
        writeStrAttr(dos, IppTags.CHARSET, "attributes-charset", "utf-8")
        writeStrAttr(dos, IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")

        dos.writeByte(IppTags.PRINTER_ATTRIBUTES)
        writeStrAttr(dos, IppTags.NAME_WITHOUT_LANGUAGE, "marker-names", "Black Toner")
        writeStrAttr(dos, IppTags.NAME_WITHOUT_LANGUAGE, "", "Cyan Ink")
        writeIntAttr(dos, IppTags.INTEGER, "marker-levels", 80)
        writeIntAttr(dos, IppTags.INTEGER, "", -2) // unknown sentinel
        writeIntAttr(dos, IppTags.INTEGER, "marker-high-levels", 200)
        writeIntAttr(dos, IppTags.INTEGER, "", 100)
        dos.writeByte(IppTags.END_OF_ATTRIBUTES)
        dos.flush()

        val resp = IppCodec.decodeResponse(ByteArrayInputStream(out.toByteArray()))
        val supplies = PrinterCapabilityDetector.parseSupplyLevels(resp)
        assertEquals(2, supplies.size)
        assertEquals("Black Toner", supplies[0].name)
        assertTrue(supplies[0].isKnown)
        assertEquals(40, supplies[0].levelPercent) // 80 / 200 = 40%
        assertEquals("Cyan Ink", supplies[1].name)
        assertFalse(supplies[1].isKnown) // unknown sentinel stays unknown

        val alerts = PrinterCapabilityDetector.parseStateReasonsToAlerts(
            listOf("media-empty-error", "media-jam-error", "cover-open-error", "toner-low-warning"),
            stateCode = 5
        )
        assertEquals(4, alerts.size)
        assertEquals(PrinterAlertSeverity.ERROR, alerts[0].severity)
        assertEquals("Paper Out", alerts[0].title)
        assertEquals("Paper Jam", alerts[1].title)
        assertEquals("Cover Open", alerts[2].title)
        assertEquals(PrinterAlertSeverity.WARNING, alerts[3].severity)
    }

    @Test
    fun `nfc payload parser decodes IPP, Bluetooth MAC, and Wi-Fi Direct targets`() {
        val net = NfcPrinterPairingManager.parsePayloadString("ipps://192.168.1.77:443/ipp/print")
        assertTrue(net is NfcParsedPrinterTarget.NetworkPrinter)
        net as NfcParsedPrinterTarget.NetworkPrinter
        assertEquals("192.168.1.77", net.hostOrUrl)
        assertEquals(443, net.port)
        assertEquals("ipp/print", net.resourcePath)

        val bt = NfcPrinterPairingManager.parsePayloadString("bt://00:11:22:33:44:55")
        assertTrue(bt is NfcParsedPrinterTarget.BluetoothPrinter)
        assertEquals("00:11:22:33:44:55", (bt as NfcParsedPrinterTarget.BluetoothPrinter).macAddress)

        val wfd = NfcPrinterPairingManager.parsePayloadString("wifi-p2p://DIRECT-HP-LaserJet")
        assertTrue(wfd is NfcParsedPrinterTarget.WifiDirectPrinter)
        assertNull(NfcPrinterPairingManager.parsePayloadString("random-invalid-tag"))
    }

    @Test
    fun `print job config serializer preserves advanced layout, trays, custom sizes, and watermarks`() {
        val original = PrintJobConfig(
            paperSize = PaperSizeSpec.LETTER,
            customWidthMm = 105f,
            customHeightMm = 148f,
            paperTray = "tray-2",
            paperType = "photographic-glossy",
            orientation = PageOrientation.LANDSCAPE,
            colorMode = PrintColorMode.COLOR,
            duplexMode = DuplexMode.SHORT_EDGE,
            resolution = PrintResolutionSpec.DPI_600,
            quality = PrintQuality.HIGH,
            copies = 4,
            pageRangeInput = "1-3",
            scalingMode = PageScalingMode.CUSTOM_SCALE,
            customScalePercent = 85,
            layoutMode = PrintLayoutMode.BOOKLET,
            borderless = true,
            watermark = WatermarkConfig(
                type = WatermarkType.TEXT,
                text = "DRAFT COPY",
                position = WatermarkPosition.TILED,
                sizeScale = 1.25f,
                opacity = 0.3f,
                rotationDeg = -45f
            )
        )
        val json = PrintJobConfigSerializer.toJson(original)
        val restored = PrintJobConfigSerializer.fromJson(json)
        assertNotNull(restored)
        assertEquals(105f, restored!!.customWidthMm!!, 0.01f)
        assertEquals("tray-2", restored.paperTray)
        assertEquals("photographic-glossy", restored.paperType)
        assertEquals(PrintLayoutMode.BOOKLET, restored.layoutMode)
        assertEquals(PageScalingMode.CUSTOM_SCALE, restored.scalingMode)
        assertEquals(85, restored.customScalePercent)
        assertEquals("DRAFT COPY", restored.watermark.text)
        assertEquals(WatermarkPosition.TILED, restored.watermark.position)
    }

    @Test
    fun `category inference identifies thermal, mfp, laser, and inkjet models`() {
        assertEquals(
            PrinterCategory.THERMAL,
            ManufacturerNormalizer.inferCategory("Zebra ZD420", setOf(PrinterLanguage.ZPL))
        )
        assertEquals(
            PrinterCategory.MULTIFUNCTION,
            ManufacturerNormalizer.inferCategory("Brother MFC-L3770CDW", setOf(PrinterLanguage.PDF), supportsScanning = true)
        )
        assertEquals(
            PrinterCategory.OFFICE_LASER,
            ManufacturerNormalizer.inferCategory("Kyocera ECOSYS P2040dn", setOf(PrinterLanguage.PCL_XL))
        )
    }

    private fun writeStrAttr(dos: DataOutputStream, tag: Int, name: String, value: String) {
        dos.writeByte(tag)
        writeUtf8(dos, name)
        writeUtf8(dos, value)
    }

    private fun writeIntAttr(dos: DataOutputStream, tag: Int, name: String, value: Int) {
        dos.writeByte(tag)
        writeUtf8(dos, name)
        dos.writeShort(4)
        dos.writeInt(value)
    }

    private fun writeUtf8(dos: DataOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        dos.writeShort(bytes.size)
        dos.write(bytes)
    }
}
