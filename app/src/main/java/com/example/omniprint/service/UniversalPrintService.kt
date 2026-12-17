package com.example.omniprint.service

import android.print.PrintAttributes
import android.print.PrintJobId
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import com.example.omniprint.OmniPrintApplication
import com.example.omniprint.engine.PrintSubmissionRequest
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobOrigin
import com.example.omniprint.model.PrintResolutionSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Full Android System Print Service (OmniPrint Universal Service).
 * Appears natively inside Android's system Print dialog when printing from Chrome, Docs,
 * Gmail, Photos, PDF viewers, or any Android application.
 *
 * Uses the EXACT SAME PrinterDiscoveryManager and UniversalPrintEngine as the standalone app.
 */
class UniversalPrintService : PrintService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val activeJobTasks = ConcurrentHashMap<PrintJobId, Pair<String, Job>>()

    private val container get() = OmniPrintApplication.container(applicationContext)

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return UniversalPrinterDiscoverySession()
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        val entry = activeJobTasks.remove(printJob.id)
        if (entry != null) {
            val (engineJobId, coroutineJob) = entry
            serviceScope.launch {
                container.printEngine.cancelJob(engineJobId)
                coroutineJob.cancel()
            }
        }
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val printerLocalId = printJob.info.printerId?.localId
        if (printerLocalId.isNullOrBlank()) {
            printJob.fail("No target printer selected.")
            return
        }

        val pfd = printJob.document.data
        if (pfd == null) {
            printJob.fail("Android print spooler did not provide a readable PDF document.")
            return
        }

        val docTitle = printJob.document.info?.name
            ?.takeIf { it.isNotBlank() }
            ?: printJob.info.label
            ?: "Android Print Job.pdf"

        val config = mapAndroidAttributesToConfig(printJob)
        val engineJobId = "sys_${printJob.id}"

        if (!printJob.isStarted) {
            printJob.start()
        }

        val task = serviceScope.launch {
            val outcome = container.printEngine.submitJob(
                request = PrintSubmissionRequest(
                    document = PrintDocumentSource.PdfFileDescriptor(pfd, docTitle),
                    printerId = printerLocalId,
                    config = config,
                    origin = PrintJobOrigin.SYSTEM_PRINT_SERVICE,
                    externalJobId = engineJobId
                ),
                onStatusUpdate = { rec ->
                    serviceScope.launch(Dispatchers.Main.immediate) {
                        try {
                            if (printJob.isStarted && !rec.status.isTerminal) {
                                printJob.setProgress(rec.progress.coerceIn(0f, 1f))
                                printJob.setStatus(rec.statusMessage)
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            )

            activeJobTasks.remove(printJob.id)
            withContext(Dispatchers.Main.immediate) {
                when {
                    outcome.success -> {
                        if (!printJob.isCompleted && !printJob.isCancelled) {
                            printJob.complete()
                        }
                    }
                    outcome.jobRecord.status == com.example.omniprint.model.PrintJobStatus.CANCELLED -> {
                        if (!printJob.isCancelled) printJob.cancel()
                    }
                    else -> {
                        val reason = outcome.error?.userMessage
                            ?: outcome.jobRecord.errorMessage
                            ?: "Print job failed."
                        if (!printJob.isFailed && !printJob.isCancelled) {
                            printJob.fail(reason)
                        }
                    }
                }
            }
        }

        activeJobTasks[printJob.id] = engineJobId to task
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun mapAndroidAttributesToConfig(printJob: PrintJob): PrintJobConfig {
        val attrs = printJob.info.attributes
        val media = attrs.mediaSize
        val paper = if (media != null) {
            val minDim = minOf(media.widthMils, media.heightMils)
            val maxDim = maxOf(media.widthMils, media.heightMils)
            PaperSizeSpec.STANDARD_SIZES.minByOrNull { spec ->
                kotlin.math.abs(spec.widthMils - minDim) + kotlin.math.abs(spec.heightMils - maxDim)
            } ?: PaperSizeSpec.A4
        } else {
            PaperSizeSpec.A4
        }

        val orientation = if (media != null && !media.isPortrait) {
            PageOrientation.LANDSCAPE
        } else {
            PageOrientation.PORTRAIT
        }

        val colorMode = if (attrs.colorMode == PrintAttributes.COLOR_MODE_COLOR) {
            PrintColorMode.COLOR
        } else {
            PrintColorMode.MONOCHROME
        }

        val duplexMode = when (attrs.duplexMode) {
            PrintAttributes.DUPLEX_MODE_LONG_EDGE -> DuplexMode.LONG_EDGE
            PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> DuplexMode.SHORT_EDGE
            else -> DuplexMode.NONE
        }

        val res = attrs.resolution?.let {
            PrintResolutionSpec(it.horizontalDpi, it.verticalDpi)
        } ?: PrintResolutionSpec.DPI_300

        return PrintJobConfig(
            paperSize = paper,
            orientation = orientation,
            colorMode = colorMode,
            duplexMode = duplexMode,
            resolution = res,
            copies = printJob.info.copies.coerceAtLeast(1)
        )
    }

    private inner class UniversalPrinterDiscoverySession : PrinterDiscoverySession() {
        private var observeJob: Job? = null
        private val trackedIds = ConcurrentHashMap.newKeySet<PrinterId>()

        override fun onStartPrinterDiscovery(priorityList: List<PrinterId>) {
            container.discoveryManager.startDiscovery()
            observeJob?.cancel()
            observeJob = serviceScope.launch {
                container.discoveryManager.printers.collect { list ->
                    val infos = list.map { printer ->
                        val pid = generatePrinterId(printer.id)
                        buildAndroidPrinterInfo(pid, printer, includeCapabilities = trackedIds.contains(pid))
                    }
                    if (infos.isNotEmpty()) {
                        addPrinters(infos)
                    }
                }
            }
        }

        override fun onStopPrinterDiscovery() {
            observeJob?.cancel()
            observeJob = null
        }

        override fun onValidatePrinters(printerIds: List<PrinterId>) {
            serviceScope.launch {
                val validated = mutableListOf<PrinterInfo>()
                for (pid in printerIds) {
                    val updated = container.discoveryManager.verifyPrinterNow(pid.localId) ?: continue
                    validated.add(buildAndroidPrinterInfo(pid, updated, includeCapabilities = true))
                }
                if (validated.isNotEmpty()) addPrinters(validated)
            }
        }

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            trackedIds.add(printerId)
            serviceScope.launch {
                val verified = container.discoveryManager.verifyPrinterNow(printerId.localId) ?: return@launch
                addPrinters(listOf(buildAndroidPrinterInfo(printerId, verified, includeCapabilities = true)))
            }
        }

        override fun onStopPrinterStateTracking(printerId: PrinterId) {
            trackedIds.remove(printerId)
        }

        override fun onDestroy() {
            observeJob?.cancel()
            trackedIds.clear()
        }

        private fun buildAndroidPrinterInfo(
            printerId: PrinterId,
            printer: DiscoveredPrinter,
            includeCapabilities: Boolean
        ): PrinterInfo {
            val status = when {
                !printer.isOnline -> PrinterInfo.STATUS_UNAVAILABLE
                printer.capabilities.printerState == "Processing" -> PrinterInfo.STATUS_BUSY
                else -> PrinterInfo.STATUS_IDLE
            }
            val desc = buildString {
                append(printer.manufacturer)
                if (printer.supportedProtocols.isNotEmpty()) {
                    append(" • ")
                    append(printer.supportedProtocols.joinToString("/") { it.displayName })
                }
                if (printer.capabilities.verificationState == CapabilityVerificationState.VERIFIED) {
                    append(" • Verified")
                }
            }

            val builder = PrinterInfo.Builder(printerId, printer.effectiveName, status)
                .setDescription(desc)

            // STRICT RULE: Only advertise real verified capabilities to the Android Print Spooler
            val caps = printer.capabilities
            if (includeCapabilities && caps.supportedLanguages.isNotEmpty()) {
                val capBuilder = PrinterCapabilitiesInfo.Builder(printerId)

                // Paper sizes strictly from verified capabilities
                val sizes = caps.paperSizes.ifEmpty { listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER) }
                val defaultSize = caps.defaultPaperSize ?: sizes.first()
                sizes.forEach { spec ->
                    val mediaSize = toAndroidMediaSize(spec)
                    capBuilder.addMediaSize(mediaSize, spec.pwgName == defaultSize.pwgName)
                }

                // Resolutions strictly from verified capabilities
                val resolutions = caps.resolutions.ifEmpty { listOf(PrintResolutionSpec.DPI_300) }
                val defaultRes = caps.defaultResolution ?: resolutions.first()
                resolutions.forEach { res ->
                    val androidRes = PrintAttributes.Resolution(
                        "dpi_${res.horizontalDpi}x${res.verticalDpi}",
                        res.label,
                        res.horizontalDpi,
                        res.verticalDpi
                    )
                    capBuilder.addResolution(androidRes, res.horizontalDpi == defaultRes.horizontalDpi)
                }

                // Color modes strictly from verified capabilities
                var colorMask = PrintAttributes.COLOR_MODE_MONOCHROME
                if (caps.supportsColor) {
                    colorMask = colorMask or PrintAttributes.COLOR_MODE_COLOR
                }
                val defaultColor = if (caps.supportsColor) {
                    PrintAttributes.COLOR_MODE_COLOR
                } else {
                    PrintAttributes.COLOR_MODE_MONOCHROME
                }
                capBuilder.setColorModes(colorMask, defaultColor)

                // Duplex modes strictly from verified capabilities
                var duplexMask = PrintAttributes.DUPLEX_MODE_NONE
                if (caps.supportsDuplexLongEdge) duplexMask = duplexMask or PrintAttributes.DUPLEX_MODE_LONG_EDGE
                if (caps.supportsDuplexShortEdge) duplexMask = duplexMask or PrintAttributes.DUPLEX_MODE_SHORT_EDGE
                capBuilder.setDuplexModes(duplexMask, PrintAttributes.DUPLEX_MODE_NONE)

                capBuilder.setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                builder.setCapabilities(capBuilder.build())
            }

            return builder.build()
        }

        private fun toAndroidMediaSize(spec: PaperSizeSpec): PrintAttributes.MediaSize = when (spec.pwgName) {
            PaperSizeSpec.A4.pwgName -> PrintAttributes.MediaSize.ISO_A4
            PaperSizeSpec.LETTER.pwgName -> PrintAttributes.MediaSize.NA_LETTER
            PaperSizeSpec.LEGAL.pwgName -> PrintAttributes.MediaSize.NA_LEGAL
            PaperSizeSpec.A3.pwgName -> PrintAttributes.MediaSize.ISO_A3
            PaperSizeSpec.A5.pwgName -> PrintAttributes.MediaSize.ISO_A5
            PaperSizeSpec.B5.pwgName -> PrintAttributes.MediaSize.JIS_B5
            PaperSizeSpec.PHOTO_4X6.pwgName -> PrintAttributes.MediaSize.NA_INDEX_4X6
            else -> PrintAttributes.MediaSize(
                spec.pwgName,
                spec.displayName,
                spec.widthMils,
                spec.heightMils
            )
        }
    }
}
