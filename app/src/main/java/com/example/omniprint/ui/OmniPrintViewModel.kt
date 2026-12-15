package com.example.omniprint.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.omniprint.OmniPrintApplication
import com.example.omniprint.discovery.ManualProbeResult
import com.example.omniprint.engine.PrintSubmissionRequest
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ExecutionPlan
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobOrigin
import com.example.omniprint.model.PrintJobRecord
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PrintStudioState(
    val selectedPrinterId: String? = null,
    val selectedDocument: PrintDocumentSource? = null,
    val config: PrintJobConfig = PrintJobConfig(),
    val previewBitmap: Bitmap? = null,
    val previewPageIndex: Int = 0,
    val previewTotalPages: Int = 0,
    val isRenderingPreview: Boolean = false,
    val isSubmitting: Boolean = false,
    val activeSubmissionRecord: PrintJobRecord? = null,
    val feedbackBanner: String? = null,
    val isErrorBanner: Boolean = false
)

data class ManualAddDialogState(
    val isOpen: Boolean = false,
    val host: String = "",
    val portText: String = "",
    val resourcePath: String = "ipp/print",
    val lpdQueue: String = "lp",
    val isProbing: Boolean = false,
    val errorMessage: String? = null
)

class OmniPrintViewModel(application: Application) : AndroidViewModel(application) {
    private val container = OmniPrintApplication.container(application)

    val printers: StateFlow<List<DiscoveredPrinter>> = container.discoveryManager.printers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isScanning: StateFlow<Boolean> = container.discoveryManager.isScanning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val jobs: StateFlow<List<PrintJobRecord>> = container.jobRepository.allJobs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _studioState = MutableStateFlow(PrintStudioState())
    val studioState: StateFlow<PrintStudioState> = _studioState.asStateFlow()

    private val _manualDialog = MutableStateFlow(ManualAddDialogState())
    val manualDialog: StateFlow<ManualAddDialogState> = _manualDialog.asStateFlow()

    private val _inspectedPrinterId = MutableStateFlow<String?>(null)
    val inspectedPrinterId: StateFlow<String?> = _inspectedPrinterId.asStateFlow()

    init {
        startDiscovery()
        // Automatically select the preferred or first discovered printer when none is chosen
        viewModelScope.launch {
            printers.collect { list ->
                val currentId = _studioState.value.selectedPrinterId
                val currentPrinter = list.firstOrNull { it.id == currentId }
                val target = currentPrinter ?: list.firstOrNull { it.isPreferred } ?: list.firstOrNull()
                if (target != null && target.id != currentId) {
                    selectPrinterForStudio(target)
                } else if (currentPrinter != null) {
                    val sanitized = container.printEngine.sanitizeConfigForCapabilities(
                        _studioState.value.config,
                        currentPrinter.capabilities
                    )
                    if (sanitized != _studioState.value.config) {
                        _studioState.update { it.copy(config = sanitized) }
                    }
                }
            }
        }
    }

    fun startDiscovery() {
        container.discoveryManager.startDiscovery()
    }

    fun refreshScan() {
        container.discoveryManager.stopDiscovery()
        container.discoveryManager.startDiscovery()
    }

    fun scanUsbOnly() {
        container.discoveryManager.scanUsbPrinters()
    }

    fun hasUsbPermission(printer: DiscoveredPrinter): Boolean =
        container.discoveryManager.hasUsbPermission(printer)

    fun requestUsbPermission(printer: DiscoveredPrinter) {
        container.discoveryManager.requestUsbPermission(printer)
    }

    fun inspectPrinter(printerId: String?) {
        _inspectedPrinterId.value = printerId
    }

    fun verifyPrinter(printerId: String) {
        viewModelScope.launch {
            container.discoveryManager.verifyPrinterNow(printerId)
        }
    }

    fun setPreferredPrinter(printerId: String) {
        viewModelScope.launch {
            container.discoveryManager.setPreferredPrinter(printerId)
            container.discoveryManager.getPrinter(printerId)?.let { selectPrinterForStudio(it) }
        }
    }

    fun removePrinter(printerId: String) {
        viewModelScope.launch {
            container.discoveryManager.removePrinter(printerId)
            if (_inspectedPrinterId.value == printerId) _inspectedPrinterId.value = null
            if (_studioState.value.selectedPrinterId == printerId) {
                _studioState.update { it.copy(selectedPrinterId = null) }
            }
        }
    }

    fun selectPrinterForStudio(printer: DiscoveredPrinter) {
        val sanitized = container.printEngine.sanitizeConfigForCapabilities(
            _studioState.value.config,
            printer.capabilities
        )
        _studioState.update {
            it.copy(
                selectedPrinterId = printer.id,
                config = sanitized
            )
        }
        if (_studioState.value.selectedDocument != null) {
            renderPreview()
        }
    }

    // Manual Add Dialog controls
    fun openManualDialog() {
        _manualDialog.value = ManualAddDialogState(isOpen = true)
    }

    fun dismissManualDialog() {
        _manualDialog.update { it.copy(isOpen = false, isProbing = false, errorMessage = null) }
    }

    fun updateManualHost(value: String) {
        _manualDialog.update { it.copy(host = value, errorMessage = null) }
    }

    fun updateManualPort(value: String) {
        _manualDialog.update { it.copy(portText = value.filter { ch -> ch.isDigit() }.take(5), errorMessage = null) }
    }

    fun updateManualResourcePath(value: String) {
        _manualDialog.update { it.copy(resourcePath = value, errorMessage = null) }
    }

    fun updateManualLpdQueue(value: String) {
        _manualDialog.update { it.copy(lpdQueue = value, errorMessage = null) }
    }

    fun probeAndAddManualPrinter() {
        val state = _manualDialog.value
        if (state.isProbing) return
        val port = state.portText.toIntOrNull()
        _manualDialog.update { it.copy(isProbing = true, errorMessage = null) }
        viewModelScope.launch {
            when (val res = container.discoveryManager.addManualPrinter(
                hostInput = state.host,
                customPort = port,
                resourcePath = state.resourcePath,
                lpdQueue = state.lpdQueue
            )) {
                is ManualProbeResult.Success -> {
                    _manualDialog.value = ManualAddDialogState(isOpen = false)
                    selectPrinterForStudio(res.printer)
                    _inspectedPrinterId.value = res.printer.id
                }
                is ManualProbeResult.Failure -> {
                    _manualDialog.update { it.copy(isProbing = false, errorMessage = res.message) }
                }
            }
        }
    }

    // Document selection & preview
    fun selectPdfUri(uri: Uri) {
        val name = resolveDisplayName(uri) ?: "Document.pdf"
        setDocument(PrintDocumentSource.PdfUri(uri, name))
    }

    fun selectImageUri(uri: Uri) {
        val name = resolveDisplayName(uri) ?: "Image.jpg"
        setDocument(PrintDocumentSource.ImageUri(uri, name))
    }

    fun generateCalibrationSheet(printer: DiscoveredPrinter? = null) {
        val target = printer ?: selectedPrinter()
        val label = target?.displayName ?: "Selected Office Printer"
        val protocols = target?.supportedProtocols?.joinToString(", ") { it.displayName }
            ?.ifBlank { "Auto-negotiated" } ?: "Auto-negotiated"
        val langs = target?.capabilities?.supportedLanguages?.joinToString(", ") { it.displayName }
            ?.ifBlank { "Pending verification" } ?: "Pending verification"
        setDocument(
            PrintDocumentSource.CalibrationTestSheet(
                printerLabel = label,
                protocolSummary = protocols,
                languageSummary = langs
            )
        )
    }

    private fun setDocument(doc: PrintDocumentSource) {
        _studioState.update {
            it.copy(
                selectedDocument = doc,
                previewPageIndex = 0,
                feedbackBanner = null,
                isErrorBanner = false
            )
        }
        renderPreview()
    }

    fun setPreviewPage(index: Int) {
        val total = _studioState.value.previewTotalPages
        if (total <= 0) return
        val clamped = index.coerceIn(0, total - 1)
        if (clamped != _studioState.value.previewPageIndex) {
            _studioState.update { it.copy(previewPageIndex = clamped) }
            renderPreview()
        }
    }

    fun updatePaperSize(size: PaperSizeSpec) = updateConfig { it.copy(paperSize = size) }
    fun updateOrientation(orientation: PageOrientation) = updateConfig { it.copy(orientation = orientation) }
    fun updateColorMode(colorMode: PrintColorMode) = updateConfig { it.copy(colorMode = colorMode) }
    fun updateDuplexMode(duplex: DuplexMode) = updateConfig { it.copy(duplexMode = duplex) }
    fun updateResolution(res: PrintResolutionSpec) = updateConfig { it.copy(resolution = res) }
    fun updateQuality(quality: PrintQuality) = updateConfig { it.copy(quality = quality) }
    fun updateCopies(copies: Int) {
        val max = selectedPrinter()?.capabilities?.maxCopies?.coerceAtLeast(1) ?: 99
        updateConfig(reRender = false) { it.copy(copies = copies.coerceIn(1, max)) }
    }
    fun updatePageRange(range: String) = updateConfig(reRender = false) { it.copy(pageRangeInput = range) }

    private fun updateConfig(reRender: Boolean = true, transform: (PrintJobConfig) -> PrintJobConfig) {
        _studioState.update { it.copy(config = transform(it.config)) }
        if (reRender && _studioState.value.selectedDocument != null) {
            renderPreview()
        }
    }

    fun computeExecutionPlan(): ExecutionPlan? {
        val printer = selectedPrinter() ?: return null
        val doc = _studioState.value.selectedDocument
        val isNativePdf = doc !is PrintDocumentSource.ImageUri
        val allPages = _studioState.value.config.pageRangeInput.trim().let {
            it.isEmpty() || it.equals("all", ignoreCase = true)
        }
        return container.printEngine.planExecution(printer, isNativePdf, allPages)
    }

    fun selectedPrinter(): DiscoveredPrinter? {
        val id = _studioState.value.selectedPrinterId ?: return null
        return printers.value.firstOrNull { it.id == id }
    }

    fun submitPrintJob() {
        val state = _studioState.value
        val doc = state.selectedDocument
        val printer = selectedPrinter()
        if (doc == null) {
            _studioState.update {
                it.copy(feedbackBanner = "Select a PDF, image, or test sheet first.", isErrorBanner = true)
            }
            return
        }
        if (printer == null) {
            _studioState.update {
                it.copy(feedbackBanner = "Select a printer before sending a print job.", isErrorBanner = true)
            }
            return
        }
        if (state.isSubmitting) return

        _studioState.update {
            it.copy(isSubmitting = true, feedbackBanner = null, isErrorBanner = false)
        }

        viewModelScope.launch {
            val outcome = container.printEngine.submitJob(
                request = PrintSubmissionRequest(
                    document = doc,
                    printerId = printer.id,
                    config = state.config,
                    origin = PrintJobOrigin.STANDALONE_APP
                ),
                onStatusUpdate = { rec ->
                    _studioState.update { it.copy(activeSubmissionRecord = rec) }
                }
            )
            _studioState.update {
                it.copy(
                    isSubmitting = false,
                    activeSubmissionRecord = outcome.jobRecord,
                    feedbackBanner = if (outcome.success) {
                        "Printed via ${outcome.jobRecord.selectedLanguage?.displayName ?: "Standard"} over ${outcome.jobRecord.selectedProtocol?.displayName ?: "Network"}"
                    } else {
                        outcome.jobRecord.errorMessage ?: outcome.error?.userMessage ?: "Print job failed."
                    },
                    isErrorBanner = !outcome.success
                )
            }
        }
    }

    fun cancelJob(jobId: String) {
        viewModelScope.launch {
            container.printEngine.cancelJob(jobId)
        }
    }

    fun clearFinishedJobs() {
        viewModelScope.launch {
            container.jobRepository.clearFinished()
        }
    }

    fun dismissBanner() {
        _studioState.update { it.copy(feedbackBanner = null) }
    }

    private fun renderPreview() {
        val state = _studioState.value
        val doc = state.selectedDocument ?: return
        _studioState.update { it.copy(isRenderingPreview = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    container.documentRenderer.renderPreviewPage(
                        source = doc,
                        pageIndex = state.previewPageIndex,
                        maxWidthPx = 720,
                        config = state.config
                    )
                }
            }
            result.onSuccess { (bmp, totalPages) ->
                _studioState.update {
                    it.copy(
                        previewBitmap = bmp,
                        previewTotalPages = totalPages,
                        previewPageIndex = it.previewPageIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0)),
                        isRenderingPreview = false
                    )
                }
            }.onFailure { err ->
                _studioState.update {
                    it.copy(
                        isRenderingPreview = false,
                        feedbackBanner = err.message ?: "Preview rendering failed.",
                        isErrorBanner = true
                    )
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            getApplication<Application>().contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun onCleared() {
        super.onCleared()
        container.discoveryManager.stopDiscovery()
    }
}
