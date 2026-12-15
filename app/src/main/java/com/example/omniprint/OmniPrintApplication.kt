package com.example.omniprint

import android.app.Application
import android.content.Context
import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.conversion.DocumentPageRenderer
import com.example.omniprint.data.OmniPrintDatabase
import com.example.omniprint.data.PrintJobRepository
import com.example.omniprint.data.PrinterRepository
import com.example.omniprint.discovery.ManualPrinterProbe
import com.example.omniprint.discovery.MdnsPrinterDiscoverer
import com.example.omniprint.discovery.PrinterDiscoveryManager
import com.example.omniprint.discovery.UsbPrinterDiscoverer
import com.example.omniprint.encoder.PrintEncoderRegistry
import com.example.omniprint.engine.UniversalPrintEngine
import com.example.omniprint.transport.IppTransport
import com.example.omniprint.transport.LpdTransport
import com.example.omniprint.transport.RawTcpTransport
import com.example.omniprint.transport.UsbTransport

/**
 * Shared Dependency Container initialized once per process and consumed by BOTH
 * MainActivity (Standalone App) and UniversalPrintService (Android System Print Service).
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: OmniPrintDatabase = OmniPrintDatabase.getInstance(appContext)
    val printerRepository: PrinterRepository = PrinterRepository(database.printerDao())
    val jobRepository: PrintJobRepository = PrintJobRepository(database.printJobDao())

    val capabilityDetector: PrinterCapabilityDetector = PrinterCapabilityDetector(appContext)
    val mdnsDiscoverer: MdnsPrinterDiscoverer = MdnsPrinterDiscoverer(appContext)
    val usbDiscoverer: UsbPrinterDiscoverer = UsbPrinterDiscoverer(appContext)
    val manualProbe: ManualPrinterProbe = ManualPrinterProbe(capabilityDetector)

    val discoveryManager: PrinterDiscoveryManager = PrinterDiscoveryManager(
        mdnsDiscoverer = mdnsDiscoverer,
        usbDiscoverer = usbDiscoverer,
        manualProbe = manualProbe,
        capabilityDetector = capabilityDetector,
        printerRepository = printerRepository
    )

    val encoderRegistry: PrintEncoderRegistry = PrintEncoderRegistry()
    val documentRenderer: DocumentPageRenderer = DocumentPageRenderer(appContext)

    val printEngine: UniversalPrintEngine = UniversalPrintEngine(
        context = appContext,
        discoveryManager = discoveryManager,
        encoderRegistry = encoderRegistry,
        documentRenderer = documentRenderer,
        transports = listOf(
            IppTransport(),
            RawTcpTransport(),
            LpdTransport(),
            UsbTransport(appContext)
        ),
        jobRepository = jobRepository
    )
}

class OmniPrintApplication : Application() {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
        sharedContainer = appContainer
    }

    companion object {
        @Volatile
        private var sharedContainer: AppContainer? = null

        fun container(context: Context): AppContainer {
            return sharedContainer ?: synchronized(this) {
                sharedContainer ?: AppContainer(context.applicationContext).also { sharedContainer = it }
            }
        }
    }
}
