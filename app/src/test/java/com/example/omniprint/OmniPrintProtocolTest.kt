package com.example.omniprint

import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.encoder.PrintEncoderRegistry
import com.example.omniprint.encoder.PwgRasterEncoder
import com.example.omniprint.ipp.IppCodec
import com.example.omniprint.ipp.IppOperation
import com.example.omniprint.ipp.IppRequestBuilder
import com.example.omniprint.ipp.IppStatusCode
import com.example.omniprint.ipp.IppTags
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PageRangeParser
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OmniPrintProtocolTest {

    @Test
    fun `ipp encoder builds valid Get-Printer-Attributes packet`() {
        val bytes = IppCodec.buildGetPrinterAttributesRequest("ipp://192.168.1.50:631/ipp/print")
        assertTrue(bytes.size > 32)
        // IPP 2.0 header
        assertEquals(2, bytes[0].toInt())
        assertEquals(0, bytes[1].toInt())
        // Operation ID = 0x000B
        assertEquals(0x00, bytes[2].toInt())
        assertEquals(0x0B, bytes[3].toInt())
        // Ends with End-Of-Attributes tag 0x03
        assertEquals(IppTags.END_OF_ATTRIBUTES, bytes.last().toInt() and 0xFF)
    }

    @Test
    fun `ipp decoder parses real printer attributes response accurately`() {
        // Construct a binary IPP 2.0 response packet simulating an HP OfficeJet / LaserJet printer
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.writeByte(2); dos.writeByte(0) // IPP 2.0
        dos.writeShort(IppStatusCode.SUCCESSFUL_OK)
        dos.writeInt(1)
        dos.writeByte(IppTags.OPERATION_ATTRIBUTES)
        writeStrAttr(dos, IppTags.CHARSET, "attributes-charset", "utf-8")
        writeStrAttr(dos, IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")

        dos.writeByte(IppTags.PRINTER_ATTRIBUTES)
        writeStrAttr(dos, IppTags.TEXT_WITHOUT_LANGUAGE, "printer-make-and-model", "Brother HL-L2395DW")
        writeStrAttr(dos, IppTags.MIME_MEDIA_TYPE, "document-format-supported", "application/pdf")
        writeStrAttr(dos, IppTags.MIME_MEDIA_TYPE, "", "image/pwg-raster")
        writeStrAttr(dos, IppTags.MIME_MEDIA_TYPE, "", "image/urf")
        writeStrAttr(dos, IppTags.KEYWORD, "media-supported", "iso_a4_210x297mm")
        writeStrAttr(dos, IppTags.KEYWORD, "", "na_letter_8.5x11in")
        writeStrAttr(dos, IppTags.KEYWORD, "sides-supported", "one-sided")
        writeStrAttr(dos, IppTags.KEYWORD, "", "two-sided-long-edge")

        // color-supported = false
        dos.writeByte(IppTags.BOOLEAN)
        writeUtf8(dos, "color-supported")
        dos.writeShort(1)
        dos.writeByte(0)

        // resolution 600x600 dpi
        dos.writeByte(IppTags.RESOLUTION)
        writeUtf8(dos, "printer-resolution-supported")
        dos.writeShort(9)
        dos.writeInt(600); dos.writeInt(600); dos.writeByte(3)

        // copies-supported 1..99
        dos.writeByte(IppTags.RANGE_OF_INTEGER)
        writeUtf8(dos, "copies-supported")
        dos.writeShort(8)
        dos.writeInt(1); dos.writeInt(99)

        dos.writeByte(IppTags.END_OF_ATTRIBUTES)
        dos.flush()

        val resp = IppCodec.decodeResponse(ByteArrayInputStream(out.toByteArray()))
        assertTrue(resp.isSuccess)
        assertEquals("Brother HL-L2395DW", resp.printerAttr("printer-make-and-model")?.firstText())
        assertEquals(
            listOf("application/pdf", "image/pwg-raster", "image/urf"),
            resp.printerAttr("document-format-supported")?.allTexts()
        )
        assertEquals(false, resp.printerAttr("color-supported")?.firstBool())
        assertEquals(600, resp.printerAttr("printer-resolution-supported")?.allResolutions()?.first()?.horizontalDpi)
        assertEquals(99, resp.printerAttr("copies-supported")?.firstRange()?.upper)
    }

    @Test
    fun `encoder registry strictly selects verified language and never sends unsupported PDL`() {
        val registry = PrintEncoderRegistry()

        // Printer supporting only PWG Raster & URF over IPP
        val mopriaCaps = PrinterCapabilities(
            verificationState = CapabilityVerificationState.VERIFIED,
            supportedLanguages = setOf(PrinterLanguage.PWG_RASTER, PrinterLanguage.APPLE_URF)
        )
        assertEquals(PrinterLanguage.PWG_RASTER, registry.selectBestEncoder(mopriaCaps, PrinterProtocol.IPP)?.language)

        // Legacy JetDirect 9100 printer supporting PCL XL & PCL 5
        val laserCaps = PrinterCapabilities(
            verificationState = CapabilityVerificationState.VERIFIED,
            supportedLanguages = setOf(PrinterLanguage.PCL_XL, PrinterLanguage.PCL_5)
        )
        assertEquals(PrinterLanguage.PCL_XL, registry.selectBestEncoder(laserCaps, PrinterProtocol.RAW_9100)?.language)

        // Epson ESC/P-only USB printer
        val epsonCaps = PrinterCapabilities(
            verificationState = CapabilityVerificationState.VERIFIED,
            supportedLanguages = setOf(PrinterLanguage.ESC_P)
        )
        assertEquals(PrinterLanguage.ESC_P, registry.selectBestEncoder(epsonCaps, PrinterProtocol.USB)?.language)

        // Unverified printer with no supported languages MUST return null (never guess PCL 5!)
        val emptyCaps = PrinterCapabilities(supportedLanguages = emptySet())
        assertNull(registry.selectBestEncoder(emptyCaps, PrinterProtocol.RAW_9100))
    }

    @Test
    fun `ieee 1284 device id parsing extracts multi-brand command sets`() {
        val id = "MFG:KYOCERA;CMD:PCLXL,PostScript Emulation,PCL5E,PDF;MDL:ECOSYS P2040dn;CLS:PRINTER;"
        val langs = PrinterCapabilityDetector.parseIeee1284Languages(id)
        assertTrue(PrinterLanguage.PCL_XL in langs)
        assertTrue(PrinterLanguage.POSTSCRIPT in langs)
        assertTrue(PrinterLanguage.PCL_5 in langs)
        assertTrue(PrinterLanguage.PDF in langs)
        assertFalse(PrinterLanguage.ESC_P in langs)
    }

    @Test
    fun `page range parser parses complex ranges and rejects out of bounds`() {
        assertEquals(listOf(0, 1, 2, 4), PageRangeParser.parseZeroBased("1-3, 5", 6))
        assertEquals(listOf(0, 1, 2), PageRangeParser.parseZeroBased("", 3))
        var threw = false
        try {
            PageRangeParser.parseZeroBased("1-10", 4)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun `manufacturer normalizer recognizes major office printer brands`() {
        assertEquals("HP", ManufacturerNormalizer.detectManufacturer("Hewlett-Packard LaserJet M404dn"))
        assertEquals("Canon", ManufacturerNormalizer.detectManufacturer("Canon imageCLASS MF644Cdw"))
        assertEquals("Epson", ManufacturerNormalizer.detectManufacturer("SEIKO EPSON EcoTank ET-4850"))
        assertEquals("Xerox", ManufacturerNormalizer.detectManufacturer("Xerox VersaLink C405"))
        assertEquals("Ricoh", ManufacturerNormalizer.detectManufacturer("RICOH IM C3000"))
        assertEquals("Kyocera", ManufacturerNormalizer.detectManufacturer("KYOCERA ECOSYS M2640idw"))
        assertEquals("Pantum", ManufacturerNormalizer.detectManufacturer("Pantum P2502W"))
        assertEquals("Lexmark", ManufacturerNormalizer.detectManufacturer("Lexmark MS431dn"))
    }

    @Test
    fun `pwg raster page header conforms to 1796-byte big-endian layout`() {
        val encoder = PwgRasterEncoder()
        val header = encoder.buildPwgPageHeader(
            widthPx = 2480,
            heightPx = 3508,
            dpi = 300,
            isColor = true,
            duplexMode = DuplexMode.LONG_EDGE,
            copies = 2,
            pageWidthPt = 595,
            pageHeightPt = 842
        )
        assertEquals(1796, header.size)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        assertEquals(1, buf.getInt(272))    // Duplex = 1
        assertEquals(300, buf.getInt(276))  // HWResolution X
        assertEquals(2, buf.getInt(320))    // NumCopies
        assertEquals(2480, buf.getInt(372)) // Width
        assertEquals(3508, buf.getInt(376)) // Height
        assertEquals(24, buf.getInt(388))   // BitsPerPixel (sRGB)
        assertEquals(19, buf.getInt(400))   // ColorSpace sRGB = 19
    }

    @Test
    fun `paper size parser handles standard and custom PWG keywords`() {
        assertEquals(PaperSizeSpec.A4, PaperSizeSpec.fromPwgKeyword("iso_a4_210x297mm"))
        assertEquals(PaperSizeSpec.A3, PaperSizeSpec.fromPwgKeyword("iso_a3_297x420mm"))
        assertEquals(PaperSizeSpec.LETTER, PaperSizeSpec.fromPwgKeyword("na_letter_8.5x11in"))
        assertEquals(PaperSizeSpec.LEGAL, PaperSizeSpec.fromPwgKeyword("na_legal_8.5x14in"))
        assertNotNull(PaperSizeSpec.fromPwgKeyword("custom_100x150mm"))
    }

    @Test
    fun `universal print engine selects PDF direct passthrough and clamps unsupported capabilities`() {
        val registry = PrintEncoderRegistry()
        val allProtocols = PrinterProtocol.entries.toSet()

        val monoSimplexPrinter = com.example.omniprint.model.DiscoveredPrinter(
            id = "test_hp",
            displayName = "HP LaserJet Pro M404n",
            manufacturer = "HP",
            model = "LaserJet Pro M404n",
            host = "192.168.1.42",
            protocolPorts = mapOf(
                PrinterProtocol.IPPS to 443,
                PrinterProtocol.IPP to 631,
                PrinterProtocol.RAW_9100 to 9100
            ),
            capabilities = PrinterCapabilities(
                verificationState = CapabilityVerificationState.VERIFIED,
                supportedLanguages = setOf(PrinterLanguage.PDF, PrinterLanguage.PWG_RASTER, PrinterLanguage.PCL_XL),
                paperSizes = listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER),
                defaultPaperSize = PaperSizeSpec.A4,
                supportsColor = false,
                supportsMonochrome = true,
                supportsDuplexLongEdge = false,
                supportsDuplexShortEdge = false,
                maxCopies = 10
            )
        )

        val plan = com.example.omniprint.engine.UniversalPrintEngine.planExecutionFor(
            printer = monoSimplexPrinter,
            encoderRegistry = registry,
            availableProtocols = allProtocols,
            sourceIsNativePdf = true,
            allPagesSelected = true
        )
        assertNotNull(plan)
        assertEquals(PrinterProtocol.IPPS, plan?.protocol)
        assertEquals(PrinterLanguage.PDF, plan?.language)
        assertFalse(plan!!.conversionRequired)

        val sanitized = com.example.omniprint.engine.UniversalPrintEngine.sanitizeConfig(
            config = com.example.omniprint.model.PrintJobConfig(
                paperSize = PaperSizeSpec.A3,
                colorMode = com.example.omniprint.model.PrintColorMode.COLOR,
                duplexMode = DuplexMode.LONG_EDGE,
                copies = 50
            ),
            caps = monoSimplexPrinter.capabilities
        )
        assertEquals(PaperSizeSpec.A4, sanitized.paperSize)
        assertEquals(com.example.omniprint.model.PrintColorMode.MONOCHROME, sanitized.colorMode)
        assertEquals(DuplexMode.NONE, sanitized.duplexMode)
        assertEquals(10, sanitized.copies)
    }

    private fun writeStrAttr(dos: DataOutputStream, tag: Int, name: String, value: String) {
        dos.writeByte(tag)
        writeUtf8(dos, name)
        writeUtf8(dos, value)
    }

    private fun writeUtf8(dos: DataOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        dos.writeShort(bytes.size)
        dos.write(bytes)
    }
}
