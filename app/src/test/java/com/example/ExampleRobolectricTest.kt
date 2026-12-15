package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.omniprint.OmniPrintApplication
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches OmniPrint`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("OmniPrint", context.getString(R.string.app_name))
    }

    @Test
    fun `universal print engine clamps unsupported options and chooses direct PDF passthrough`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = OmniPrintApplication.container(context).printEngine

        val monoSimplexPrinter = DiscoveredPrinter(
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

        val plan = engine.planExecution(monoSimplexPrinter, sourceIsNativePdf = true, allPagesSelected = true)
        assertNotNull(plan)
        assertEquals(PrinterProtocol.IPPS, plan?.protocol)
        assertEquals(PrinterLanguage.PDF, plan?.language)
        assertFalse(plan!!.conversionRequired)

        // Requesting Color, Duplex, A3, and 50 copies must be clamped to verified capabilities
        val requested = PrintJobConfig(
            paperSize = PaperSizeSpec.A3,
            colorMode = PrintColorMode.COLOR,
            duplexMode = DuplexMode.LONG_EDGE,
            copies = 50
        )
        val sanitized = engine.sanitizeConfigForCapabilities(requested, monoSimplexPrinter.capabilities)
        assertEquals(PaperSizeSpec.A4, sanitized.paperSize)
        assertEquals(PrintColorMode.MONOCHROME, sanitized.colorMode)
        assertEquals(DuplexMode.NONE, sanitized.duplexMode)
        assertEquals(10, sanitized.copies)
    }
}
