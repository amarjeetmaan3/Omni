package com.example.omniprint.engine

import android.content.Context
import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.conversion.DocumentPageRenderer
import com.example.omniprint.data.PrintJobRepository
import com.example.omniprint.discovery.PrinterDiscoveryManager
import com.example.omniprint.encoder.PrintEncoderRegistry
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ExecutionPlan
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobConfigSerializer
import com.example.omniprint.model.PrintJobOrigin
import com.example.omniprint.model.PrintJobRecord
import com.example.omniprint.model.PrintJobStatus
import com.example.omniprint.model.PrintLayoutMode
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.transport.IppTransport
import com.example.omniprint.transport.PrintTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    val externalJobId: String? = null,
    val retryCount: Int = 0,
    val priority: Int = 0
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
 *  4. Full layout compositing (Booklet, ID Card, Photo, Custom Scaling, Watermark).
 *  5. Accurate job lifecycle tracking, pause/resume, priority, cancellation, and retry persistence.
 */
class UniversalPrintEngine(
    private val context: Context,
    private val discoveryManager: PrinterDiscoveryManager,
    private val encoderRegistry: PrintEncoderRegistry,
    private val documentRenderer: DocumentPageRenderer,
    private val transports: List<PrintTransport>,
    private val jobRepository: PrintJobRepository,
    private val capabilityDetector: PrinterCapabilityDetector? = null
) {
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val retryInFlight = ConcurrentHashMap.newKeySet<String>()
    private val activeRemoteJobs = ConcurrentHashMap<String, Triple<DiscoveredPrinter, PrinterProtocol, Int>>()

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
        val pauseFlag = AtomicBoolean(false)
        cancelFlags[jobId] = cancelFlag
        pauseFlags[jobId] = pauseFlag

        var printer = discoveryManager.getPrinter(request.printerId)
            ?: return@withContext failImmediately(
                jobId = jobId,
                request = request,
                printerName = "Unknown Printer",
                error = PrintError.ConnectionFailed(request.printerId, "Selected printer is no longer available."),
                onStatusUpdate = onStatusUpdate
            )

        val serializedConfig = PrintJobConfigSerializer.toJson(request.config)
        var record = PrintJobRecord(
            id = jobId,
            documentName = request.document.displayName,
            printerId = printer.id,
            printerName = printer.effectiveName,
            origin = request.origin,
            status = PrintJobStatus.QUEUED,
            copies = request.config.copies,
            retryCount = request.retryCount,
            priority = request.priority,
            savedConfigSerialized = serializedConfig,
            statusMessage = "Queued in OmniPrint Universal Engine"
        )
        persistAndNotify(record, onStatusUpdate)

        var spoolFile: File? = null
        try {
            // Check pause gate before heavy work
            waitIfPaused(jobId, pauseFlag, cancelFlag, record, onStatusUpdate)

            // Step 1: Ensure real printer capabilities are verified
            if (printer.capabilities.verificationState != CapabilityVerificationState.VERIFIED ||
                printer.capabilities.supportedLanguages.isEmpty()
            ) {
                record = record.copy(
                    status = PrintJobStatus.DETECTING_CAPABILITIES,
                    progress = 0.08f,
                    statusMessage = "Querying real capabilities from ${printer.effectiveName}…",
                    updatedAtMs = System.currentTimeMillis()
                )
                persistAndNotify(record, onStatusUpdate)

                val refreshed = discoveryManager.verifyPrinterNow(printer.id)
                if (refreshed != null) printer = refreshed
            }

            if (cancelFlag.get()) throw PrintError.Cancelled()
            waitIfPaused(jobId, pauseFlag, cancelFlag, record, onStatusUpdate)

            val caps = printer.capabilities
            if (caps.supportedLanguages.isEmpty()) {
                throw PrintError.CapabilitiesUnavailable(
                    printer.effectiveName,
                    caps.diagnosticNotes.lastOrNull()
                        ?: "Printer did not report any supported document formats."
                )
            }

            // Step 2: Prepare document, validate page range, and archive copy for Failed Print Retry
            var sanitizedConfig = sanitizeConfigForCapabilities(request.config, caps)
            if (sanitizedConfig.layoutMode == PrintLayoutMode.BOOKLET) {
                val bookletDuplex = when {
                    sanitizedConfig.bookletConfig.duplexFlipShortEdge && caps.supportsDuplexShortEdge -> DuplexMode.SHORT_EDGE
                    caps.supportsDuplexLongEdge -> DuplexMode.LONG_EDGE
                    else -> sanitizedConfig.duplexMode
                }
                sanitizedConfig = sanitizedConfig.copy(
                    orientation = PageOrientation.LANDSCAPE,
                    duplexMode = bookletDuplex
                )
            }

            val baseDoc = documentRenderer.prepareDocument(request.document, sanitizedConfig)
            val rawPages = try {
                documentRenderer.selectedPageIndices(baseDoc, sanitizedConfig)
            } catch (e: IllegalArgumentException) {
                baseDoc.close()
                throw PrintError.DocumentReadError(e.message ?: "Invalid page range.")
            }
            if (rawPages.isEmpty()) {
                baseDoc.close()
                throw PrintError.DocumentReadError("No pages matched the selected page range.")
            }

            val (effectiveDoc, effectivePages) = documentRenderer.applyLayoutCompositionIfNeeded(
                source = request.document,
                prepared = baseDoc,
                selectedPages = rawPages,
                config = sanitizedConfig
            )

            // Archive prepared document to filesDir for reliable Failed Print Retry
            val archiveExt = if (effectiveDoc.isNativePdf) "pdf" else "png"
            val archiveFile = File(context.filesDir, "job_archive/$jobId.$archiveExt")
            val archived = effectiveDoc.saveArchiveCopy(archiveFile)
            if (archived) {
                record = record.copy(
                    savedDocPath = archiveFile.absolutePath,
                    savedDocType = if (effectiveDoc.isNativePdf) "PDF" else "IMG",
                    savedConfigSerialized = PrintJobConfigSerializer.toJson(sanitizedConfig)
                )
            }

            effectiveDoc.use { doc ->
                // Step 3: Negotiate optimal protocol & encoder strictly from verified capabilities
                val allPages = effectivePages.size == doc.pageCount &&
                    effectivePages.indices.all { effectivePages[it] == it }
                val plan = planExecution(printer, doc.isNativePdf, allPages)
                    ?: throw PrintError.UnsupportedFormat(
                        printer.effectiveName,
                        caps.supportedMimeTypes.joinToString(", ").ifBlank { "none detected" }
                    )

                val encoder = encoderRegistry.getEncoder(plan.language)
                    ?: throw PrintError.UnsupportedFormat(printer.effectiveName, plan.language.displayName)
                val transport = transports.firstOrNull { plan.protocol in it.supportedProtocols }
                    ?: throw PrintError.ProtocolNegotiationFailed(printer.effectiveName, "No transport for ${plan.protocol}")

                record = record.copy(
                    status = PrintJobStatus.ENCODING,
                    selectedProtocol = plan.protocol,
                    selectedLanguage = plan.language,
                    totalPages = effectivePages.size,
                    copies = sanitizedConfig.copies,
                    progress = 0.15f,
                    statusMessage = plan.reason,
                    updatedAtMs = System.currentTimeMillis()
                )
                persistAndNotify(record, onStatusUpdate)

                waitIfPaused(jobId, pauseFlag, cancelFlag, record, onStatusUpdate)

                // Step 4: Convert only when necessary; stream directly on PDF passthrough
                val payloadToSend: File = if (encoder.supportsDirectPassthrough(doc, effectivePages) && doc.rawPdfFile != null) {
                    doc.rawPdfFile
                } else {
                    val tempSpool = File.createTempFile("omniprint_spool_", ".bin", context.cacheDir)
                    spoolFile = tempSpool
                    FileOutputStream(tempSpool).use { out ->
                        encoder.encode(
                            document = doc,
                            selectedPages = effectivePages,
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
                waitIfPaused(jobId, pauseFlag, cancelFlag, record, onStatusUpdate)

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

                var remoteStateStr: String? = null
                if (transportResult.remoteJobId != null) {
                    activeRemoteJobs[jobId] = Triple(printer, plan.protocol, transportResult.remoteJobId)
                    remoteStateStr = capabilityDetector?.queryRemoteJobStatus(printer, plan.protocol, transportResult.remoteJobId)
                }

                record = record.copy(
                    status = PrintJobStatus.COMPLETED,
                    remoteJobId = transportResult.remoteJobId,
                    remoteJobState = remoteStateStr,
                    bytesTransferred = transportResult.bytesTransferred,
                    totalBytes = totalBytes,
                    progress = 1f,
                    isPaused = false,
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
                isPaused = false,
                statusMessage = "Job cancelled by user",
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            persistAndNotify(record, onStatusUpdate)
            PrintExecutionOutcome(record, success = false, error = e)
        } catch (e: PrintError) {
            record = record.copy(
                status = PrintJobStatus.FAILED,
                isPaused = false,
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
                isPaused = false,
                statusMessage = "Unexpected error",
                errorMessage = wrapped.userMessage + " (${e.message})",
                updatedAtMs = System.currentTimeMillis()
            )
            persistAndNotify(record, onStatusUpdate)
            PrintExecutionOutcome(record, success = false, error = wrapped)
        } finally {
            cancelFlags.remove(jobId)
            pauseFlags.remove(jobId)
            runCatching { spoolFile?.delete() }
        }
    }

    suspend fun pauseJob(jobId: String) {
        pauseFlags[jobId]?.set(true)
        val existing = jobRepository.getOnce(jobId)
        val remote = activeRemoteJobs[jobId]
        if (remote != null) {
            val (printer, protocol, remoteId) = remote
            transports.filterIsInstance<IppTransport>().firstOrNull()?.holdRemoteJob(printer, protocol, remoteId)
        }
        if (existing != null && !existing.status.isTerminal) {
            jobRepository.upsertJob(
                existing.copy(
                    status = PrintJobStatus.PAUSED,
                    isPaused = true,
                    statusMessage = "Paused in print queue",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun resumeJob(jobId: String) {
        pauseFlags[jobId]?.set(false)
        val existing = jobRepository.getOnce(jobId) ?: return
        val remote = activeRemoteJobs[jobId]
        if (remote != null) {
            val (printer, protocol, remoteId) = remote
            transports.filterIsInstance<IppTransport>().firstOrNull()?.releaseRemoteJob(printer, protocol, remoteId)
        }
        if (existing.isPaused) {
            jobRepository.upsertJob(
                existing.copy(
                    status = PrintJobStatus.QUEUED,
                    isPaused = false,
                    statusMessage = "Resumed",
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun bumpJobPriority(jobId: String, delta: Int) {
        val existing = jobRepository.getOnce(jobId) ?: return
        jobRepository.updatePriority(jobId, (existing.priority + delta).coerceIn(0, 100))
    }

    suspend fun refreshRemoteJobState(jobId: String) {
        val existing = jobRepository.getOnce(jobId) ?: return
        val remoteId = existing.remoteJobId ?: return
        val printer = discoveryManager.getPrinter(existing.printerId) ?: return
        val proto = existing.selectedProtocol ?: return
        val state = capabilityDetector?.queryRemoteJobStatus(printer, proto, remoteId) ?: return
        jobRepository.updateRemoteState(jobId, state)
    }

    suspend fun retryFailedJob(
        jobId: String,
        onStatusUpdate: ((PrintJobRecord) -> Unit)? = null
    ): PrintExecutionOutcome? = withContext(Dispatchers.IO) {
        if (!retryInFlight.add(jobId)) return@withContext null
        try {
            val existing = jobRepository.getOnce(jobId) ?: return@withContext null
            if (existing.status != PrintJobStatus.FAILED && existing.status != PrintJobStatus.CANCELLED) {
                return@withContext null
            }
            val archivePath = existing.savedDocPath ?: return@withContext null
            val archiveFile = File(archivePath)
            if (!archiveFile.exists()) {
                jobRepository.upsertJob(
                    existing.copy(
                        errorMessage = "Archived job document expired; please select the document in Print Studio to reprint.",
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                return@withContext null
            }
            val config = PrintJobConfigSerializer.fromJson(existing.savedConfigSerialized) ?: PrintJobConfig()
            val isPdf = existing.savedDocType == "PDF"
            submitJob(
                request = PrintSubmissionRequest(
                    document = PrintDocumentSource.LocalFile(
                        file = archiveFile,
                        isPdf = isPdf,
                        displayName = existing.documentName
                    ),
                    printerId = existing.printerId,
                    config = config,
                    origin = existing.origin,
                    externalJobId = existing.id,
                    retryCount = existing.retryCount + 1,
                    priority = existing.priority
                ),
                onStatusUpdate = onStatusUpdate
            )
        } finally {
            retryInFlight.remove(jobId)
        }
    }

    suspend fun cancelJob(jobId: String) {
        cancelFlags[jobId]?.set(true)
        pauseFlags[jobId]?.set(false)
        val remote = activeRemoteJobs.remove(jobId)
        if (remote != null) {
            val (printer, protocol, remoteId) = remote
            val ippTransport = transports.filterIsInstance<IppTransport>().firstOrNull()
            ippTransport?.cancelRemoteJob(printer, protocol, remoteId)
        }
    }

    private suspend fun waitIfPaused(
        jobId: String,
        pauseFlag: AtomicBoolean,
        cancelFlag: AtomicBoolean,
        lastRecord: PrintJobRecord,
        onStatusUpdate: ((PrintJobRecord) -> Unit)?
    ) {
        if (!pauseFlag.get()) return
        persistAndNotify(
            lastRecord.copy(
                status = PrintJobStatus.PAUSED,
                isPaused = true,
                statusMessage = "Paused in queue",
                updatedAtMs = System.currentTimeMillis()
            ),
            onStatusUpdate
        )
        while (pauseFlag.get()) {
            if (cancelFlag.get()) throw PrintError.Cancelled()
            delay(300L)
        }
        persistAndNotify(
            lastRecord.copy(
                status = PrintJobStatus.QUEUED,
                isPaused = false,
                statusMessage = "Resuming…",
                updatedAtMs = System.currentTimeMillis()
            ),
            onStatusUpdate
        )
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
            retryCount = request.retryCount,
            priority = request.priority,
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
            val validPaper = if (config.customWidthMm == null &&
                caps.paperSizes.isNotEmpty() &&
                caps.paperSizes.none { it.pwgName == config.paperSize.pwgName }
            ) {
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
