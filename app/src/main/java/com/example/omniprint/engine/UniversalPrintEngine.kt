package com.example.omniprint.engine

import android.content.Context
import com.example.omniprint.conversion.DocumentPageRenderer
import com.example.omniprint.data.PrintJobRepository
import com.example.omniprint.discovery.PrinterDiscoveryManager
import com.example.omniprint.encoder.PrintEncoderRegistry
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ExecutionPlan
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobOrigin
import com.example.omniprint.model.PrintJobRecord
import com.example.omniprint.model.PrintJobStatus
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.transport.IppTransport
import com.example.omniprint.transport.PrintTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class PrintSubmissionRequest(
    val document: PrintDocumentSource,
    val printerId: String,
    val config: PrintJobConfig,
    val origin: PrintJobOrigin,
    val externalJobId: String? = null
)

data class PrintExecutionOutcome(
    val jobRecord: PrintJobRecord,
    val success: Boolean,
    val error: PrintError? = null
)

/**
 * Centralized Universal Printing Engine shared identically by BOTH:
 *  - Standalone OmniPrint Android App
 *  - Android System Print Service (UniversalPrintService)
 *
 * Strictly enforces:
 *  1. Real printer capability verification before protocol/PDL selection.
 *  2. Automatic encoder + protocol selection strictly from verified printer capabilities.
 *  3. Zero-conversion PDF direct passthrough whenever supported and possible.
 *  4. Accurate job lifecycle tracking, cancellation, and error reporting.
 */
class UniversalPrintEngine(
    private val context: Context,
    private val discoveryManager: PrinterDiscoveryManager,
    private val encoderRegistry: PrintEncoderRegistry,
    private val documentRenderer: DocumentPageRenderer,
    private val transports: List<PrintTransport>,
    private val jobRepository: PrintJobRepository
) {
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val activeRemoteJobs = ConcurrentHashMap<String, Triple<DiscoveredPrinter, PrinterProtocol, Int>>()

    /**
     * Computes the exact protocol + PDL encoder plan for a printer using ONLY verified capabilities.
     * Returns null if capabilities are not verified or no supported format matches a registered encoder.
     */
    fun planExecution(
        printer: DiscoveredPrinter,
        sourceIsNativePdf: Boolean = true,
        allPagesSelected: Boolean = true
    ): ExecutionPlan? = planExecutionFor(
        printer = printer,
        encoderRegistry = encoderRegistry,
        availableProtocols = transports.flatMap { it.supportedProtocols }.toSet(),
        sourceIsNativePdf = sourceIsNativePdf,
        allPagesSelected = allPagesSelected
    )

    /**
     * Clamps/sanitizes a PrintJobConfig against real verified capabilities so we never
     * send unsupported duplex, color, resolution, or copy count requests.
     */
    fun sanitizeConfigForCapabilities(
        config: PrintJobConfig,
        caps: PrinterCapabilities
    ): PrintJobConfig = sanitizeConfig(config, caps)

    suspend fun submitJob(
        request: PrintSubmissionRequest,
        onStatusUpdate: ((PrintJobRecord) -> Unit)? = null
    ): PrintExecutionOutcome = withContext(Dispatchers.IO) {
        val jobId = request.externalJobId ?: UUID.randomUUID().toString()
        val cancelFlag = AtomicBoolean(false)
        cancelFlags[jobId] = cancelFlag

        var printer = discoveryManager.getPrinter(request.printerId)
            ?: return@withContext failImmediately(
                jobId = jobId,
                request = request,
                printerName = "Unknown Printer",
                error = PrintError.ConnectionFailed(request.printerId, "Selected printer is no longer available."),
                onStatusUpdate = onStatusUpdate
            )

        var record = PrintJobRecord(
            id = jobId,
            documentName = request.document.displayName,
            printerId = printer.id,
            printerName = printer.displayName,
            origin = request.origin,
            status = PrintJobStatus.QUEUED,
            copies = request.config.copies,
            statusMessage = "Queued in OmniPrint Universal Engine"
        )
        persistAndNotify(record, onStatusUpdate)

        var spoolFile: File? = null
        try {
            // Step 1: Ensure real printer capabilities are verified
            if (printer.capabilities.verificationState != CapabilityVerificationState.VERIFIED ||
                printer.capabilities.supportedLanguages.isEmpty()
            ) {
                record = record.copy(
                    status = PrintJobStatus.DETECTING_CAPABILITIES,
                    progress = 0.08f,
                    statusMessage = "Querying real capabilities from ${printer.displayName}…",
                    updatedAtMs = System.currentTimeMillis()
                )
                persistAndNotify(record, onStatusUpdate)

                val refreshed = discoveryManager.verifyPrinterNow(printer.id)
                if (refreshed != null) printer = refreshed
            }

            if (cancelFlag.get()) throw PrintError.Cancelled()

            val caps = printer.capabilities
            if (caps.supportedLanguages.isEmpty()) {
                throw PrintError.CapabilitiesUnavailable(
                    printer.displayName,
                    caps.diagnosticNotes.lastOrNull()
                        ?: "Printer did not report any supported document formats."
                )
            }

            // Step 2: Prepare document & validate page range
            val sanitizedConfig = sanitizeConfigForCapabilities(request.config, caps)
            val preparedDoc = documentRenderer.prepareDocument(request.document, sanitizedConfig)

            preparedDoc.use { doc ->
                val selectedPages = try {
                    documentRenderer.selectedPageIndices(doc, sanitizedConfig)
                } catch (e: IllegalArgumentException) {
                    throw PrintError.DocumentReadError(e.message ?: "Invalid page range.")
                }
                if (selectedPages.isEmpty()) {
                    throw PrintError.DocumentReadError("No pages matched the selected page range.")
                }

                // Step 3: Negotiate optimal protocol & encoder strictly from verified capabilities
                val allPages = selectedPages.size == doc.pageCount &&
                    selectedPages.indices.all { selectedPages[it] == it }
                val plan = planExecution(printer, doc.isNativePdf, allPages)
                    ?: throw PrintError.UnsupportedFormat(
                        printer.displayName,
                        caps.supportedMimeTypes.joinToString(", ").ifBlank { "none detected" }
                    )

                val encoder = encoderRegistry.getEncoder(plan.language)
                    ?: throw PrintError.UnsupportedFormat(printer.displayName, plan.language.displayName)
                val transport = transports.firstOrNull { plan.protocol in it.supportedProtocols }
                    ?: throw PrintError.ProtocolNegotiationFailed(printer.displayName, "No transport for ${plan.protocol}")

                record = record.copy(
                    status = PrintJobStatus.ENCODING,
                    selectedProtocol = plan.protocol,
                    selectedLanguage = plan.language,
                    totalPages = selectedPages.size,
                    copies = sanitizedConfig.copies,
                    progress = 0.15f,
                    statusMessage = plan.reason,
                    updatedAtMs = System.currentTimeMillis()
                )
                persistAndNotify(record, onStatusUpdate)

                // Step 4: Convert only when necessary; stream directly on PDF passthrough
                val payloadToSend: File = if (encoder.supportsDirectPassthrough(doc, selectedPages) && doc.rawPdfFile != null) {
                    doc.rawPdfFile
                } else {
                    val tempSpool = File.createTempFile("omniprint_spool_", ".bin", context.cacheDir)
                    spoolFile = tempSpool
                    FileOutputStream(tempSpool).use { out ->
                        encoder.encode(
                            document = doc,
                            selectedPages = selectedPages,
                            config = sanitizedConfig,
                            capabilities = caps,
                            output = out,
                            isCancelled = { cancelFlag.get() },
                            onProgress = { encProgress ->
                                record = record.copy(
                                    progress = 0.15f + encProgress * 0.40f,
                                    statusMessage = "Encoding ${plan.language.displayName} (${(encProgress * 100).toInt()}%)…",
                                    updatedAtMs = System.currentTimeMillis()
                                )
                                onStatusUpdate?.invoke(record)
                            }
                        )
                    }
                    tempSpool
                }

                if (cancelFlag.get()) throw PrintError.Cancelled()

                val totalBytes = payloadToSend.length()
                record = record.copy(
                    status = PrintJobStatus.SENDING,
                    totalBytes = totalBytes,
                    progress = 0.55f,
                    statusMessage = "Sending ${formatByteSize(totalBytes)} via ${plan.protocol.displayName}…",
                    updatedAtMs = System.currentTimeMillis()
                )
                persistAndNotify(record, onStatusUpdate)

                // Step 5: Transmit over selected real transport protocol
                val transportResult = transport.sendJob(
                    printer = printer,
                    protocol = plan.protocol,
                    payloadFile = payloadToSend,
                    mimeType = plan.mimeType,
                    jobName = request.document.displayName,
                    config = sanitizedConfig,
                    isCancelled = { cancelFlag.get() },
                    onProgress = { sent, total ->
                        val ratio = if (total > 0) sent.toFloat() / total.toFloat() else 1f
                        record = record.copy(
                            bytesTransferred = sent,
                            totalBytes = total,
                            progress = 0.55f + ratio * 0.42f,
                            statusMessage = "Transmitting ${formatByteSize(sent)} / ${formatByteSize(total)} via ${plan.protocol.displayName}",
                            updatedAtMs = System.currentTimeMillis()
                        )
                        onStatusUpdate?.invoke(record)
                    }
                )

                if (transportResult.remoteJobId != null) {
                    activeRemoteJobs[jobId] = Triple(printer, plan.protocol, transportResult.remoteJobId)
                }

                record = record.copy(
                    status = PrintJobStatus.COMPLETED,
                    remoteJobId = transportResult.remoteJobId,
                    bytesTransferred = transportResult.bytesTransferred,
                    totalBytes = totalBytes,
                    progress = 1f,
                    statusMessage = transportResult.detailMessage,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
                persistAndNotify(record, onStatusUpdate)
                PrintExecutionOutcome(record, success = true)
            }
        } catch (e: PrintError.Cancelled) {
            record = record.copy(
                status = PrintJobStatus.CANCELLED,
                statusMessage = "Job cancelled by user",
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            persistAndNotify(record, onStatusUpdate)
            PrintExecutionOutcome(record, success = false, error = e)
        } catch (e: PrintError) {
            record = record.copy(
                status = PrintJobStatus.FAILED,
                statusMessage = "Print failed",
                errorMessage = buildString {
                    append(e.userMessage)
                    if (e.technicalDetail.isNotBlank()) append(" (${e.technicalDetail})")
                },
                updatedAtMs = System.currentTimeMillis()
            )
            persistAndNotify(record, onStatusUpdate)
            PrintExecutionOutcome(record, success = false, error = e)
        } catch (e: Exception) {
            val wrapped = PrintError.TransportInterrupted(
                record.selectedProtocol ?: PrinterProtocol.IPP,
                e.message ?: "Unexpected printing error"
            )
            record = record.copy(
                status = PrintJobStatus.FAILED,
                statusMessage = "Unexpected error",
                errorMessage = wrapped.userMessage + " (${e.message})",
                updatedAtMs = System.currentTimeMillis()
            )
            persistAndNotify(record, onStatusUpdate)
            PrintExecutionOutcome(record, success = false, error = wrapped)
        } finally {
            cancelFlags.remove(jobId)
            try {
                spoolFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun cancelJob(jobId: String) {
        cancelFlags[jobId]?.set(true)
        val remote = activeRemoteJobs.remove(jobId)
        if (remote != null) {
            val (printer, protocol, remoteId) = remote
            val ippTransport = transports.filterIsInstance<IppTransport>().firstOrNull()
            ippTransport?.cancelRemoteJob(printer, protocol, remoteId)
        }
    }

    private suspend fun failImmediately(
        jobId: String,
        request: PrintSubmissionRequest,
        printerName: String,
        error: PrintError,
        onStatusUpdate: ((PrintJobRecord) -> Unit)?
    ): PrintExecutionOutcome {
        val record = PrintJobRecord(
            id = jobId,
            documentName = request.document.displayName,
            printerId = request.printerId,
            printerName = printerName,
            origin = request.origin,
            status = PrintJobStatus.FAILED,
            statusMessage = "Print failed",
            errorMessage = error.userMessage
        )
        persistAndNotify(record, onStatusUpdate)
        return PrintExecutionOutcome(record, success = false, error = error)
    }

    private suspend fun persistAndNotify(
        record: PrintJobRecord,
        onStatusUpdate: ((PrintJobRecord) -> Unit)?
    ) {
        jobRepository.upsertJob(record)
        onStatusUpdate?.invoke(record)
    }

    companion object {
        fun planExecutionFor(
            printer: DiscoveredPrinter,
            encoderRegistry: PrintEncoderRegistry,
            availableProtocols: Set<PrinterProtocol>,
            sourceIsNativePdf: Boolean = true,
            allPagesSelected: Boolean = true
        ): ExecutionPlan? {
            val caps = printer.capabilities
            if (caps.supportedLanguages.isEmpty()) return null

            val orderedProtocols = printer.protocolPorts.keys.sortedBy { it.preferenceRank }
            for (protocol in orderedProtocols) {
                if (protocol !in availableProtocols) continue
                val encoder = encoderRegistry.selectBestEncoder(caps, protocol) ?: continue
                val passthrough = encoder.language == PrinterLanguage.PDF && sourceIsNativePdf && allPagesSelected
                val reason = if (passthrough) {
                    "Direct PDF passthrough over ${protocol.displayName} (no conversion needed)"
                } else {
                    "Auto-selected ${encoder.language.displayName} over ${protocol.displayName} from verified capabilities"
                }
                return ExecutionPlan(
                    protocol = protocol,
                    language = encoder.language,
                    mimeType = encoder.mimeType,
                    conversionRequired = !passthrough,
                    reason = reason
                )
            }
            return null
        }

        fun sanitizeConfig(
            config: PrintJobConfig,
            caps: PrinterCapabilities
        ): PrintJobConfig {
            val validPaper = if (caps.paperSizes.isNotEmpty() && caps.paperSizes.none { it.pwgName == config.paperSize.pwgName }) {
                caps.defaultPaperSize ?: caps.paperSizes.first()
            } else {
                config.paperSize
            }

            val validColor = if (!caps.supportsColor && config.colorMode == PrintColorMode.COLOR) {
                PrintColorMode.MONOCHROME
            } else {
                config.colorMode
            }

            val validDuplex = when (config.duplexMode) {
                DuplexMode.LONG_EDGE -> if (caps.supportsDuplexLongEdge) DuplexMode.LONG_EDGE else DuplexMode.NONE
                DuplexMode.SHORT_EDGE -> if (caps.supportsDuplexShortEdge) DuplexMode.SHORT_EDGE else DuplexMode.NONE
                DuplexMode.NONE -> DuplexMode.NONE
            }

            val validRes = if (caps.resolutions.isNotEmpty() && caps.resolutions.none { it.horizontalDpi == config.resolution.horizontalDpi }) {
                caps.defaultResolution ?: caps.resolutions.first()
            } else {
                config.resolution
            }

            val validCopies = config.copies.coerceIn(1, caps.maxCopies.coerceAtLeast(1))

            return config.copy(
                paperSize = validPaper,
                colorMode = validColor,
                duplexMode = validDuplex,
                resolution = validRes,
                copies = validCopies
            )
        }

        fun formatByteSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
            else -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
