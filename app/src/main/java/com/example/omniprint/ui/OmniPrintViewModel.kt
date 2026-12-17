package com.example.omniprint.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.omniprint.OmniPrintApplication
import com.example.omniprint.diagnostics.DiagnosticsExecutionResult
import com.example.omniprint.discovery.BluetoothPrinterCandidate
import com.example.omniprint.discovery.ManualProbeResult
import com.example.omniprint.discovery.WifiDirectPeerInfo
import com.example.omniprint.engine.PrintSubmissionRequest
import com.example.omniprint.model.BookletPrintConfig
import com.example.omniprint.model.CloudEndpointConfig
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ExecutionPlan
import com.example.omniprint.model.IdCardLayoutOrientation
import com.example.omniprint.model.IdCardPrintConfig
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PageScalingMode
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PhotoPrintConfig
import com.example.omniprint.model.PhotoScaleOption
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobOrigin
import com.example.omniprint.model.PrintJobRecord
import com.example.omniprint.model.PrintLayoutMode
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.model.WatermarkConfig
import com.example.omniprint.model.WatermarkPosition
import com.example.omniprint.model.WatermarkType
import com.example.omniprint.nfc.NfcHardwareStatus
import com.example.omniprint.nfc.NfcParsedPrinterTarget
import com.example.omniprint.nfc.NfcPrinterPairingManager
import com.example.omniprint.scanner.ScanColorMode
import com.example.omniprint.scanner.ScanInputSource
import com.example.omniprint.scanner.ScanOutputFormat
import com.example.omniprint.scanner.ScannedDocumentResult
import com.example.omniprint.scanner.ScannerCapabilitiesInfo
import com.example.omniprint.sharing.PrinterSharingForegroundService
import com.example.omniprint.sharing.PrinterSharingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val idCardFrontUri: Uri? = null,
    val idCardBackUri: Uri? = null,
    val config: PrintJobConfig = PrintJobConfig(),
    val previewBitmap: Bitmap? = null,
    val pageThumbnails: List<Pair<Int, Bitmap>> = emptyList(),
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
    val preferredProtocol: PrinterProtocol? = null,
    val isProbing: Boolean = false,
    val errorMessage: String? = null
)

data class DiagnosticsDialogState(
    val isOpen: Boolean = false,
    val printerId: String? = null,
    val printerName: String = "",
    val isRunning: Boolean = false,
    val result: DiagnosticsExecutionResult? = null,
    val trustFeedback: String? = null
)

data class ScannerUiState(
    val selectedPrinterId: String? = null,
    val capabilities: ScannerCapabilitiesInfo? = null,
    val isDetecting: Boolean = false,
    val isScanning: Boolean = false,
    val selectedDpi: Int = 300,
    val selectedColor: ScanColorMode = ScanColorMode.COLOR,
    val selectedSource: ScanInputSource = ScanInputSource.PLATEN,
    val selectedFormat: ScanOutputFormat = ScanOutputFormat.PDF,
    val lastResult: ScannedDocumentResult? = null,
    val previewBitmap: Bitmap? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

data class CloudUiState(
    val isConnecting: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

class OmniPrintViewModel(application: Application) : AndroidViewModel(application) {
    private val container = OmniPrintApplication.container(application)

    val printers: StateFlow<List<DiscoveredPrinter>> = container.discoveryManager.printers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isScanning: StateFlow<Boolean> = container.discoveryManager.isScanning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val jobs: StateFlow<List<PrintJobRecord>> = container.jobRepository.allJobs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val wifiDirectPeers: StateFlow<List<WifiDirectPeerInfo>> = container.wifiDirectManager.peers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val wifiDirectDiscovering: StateFlow<Boolean> = container.wifiDirectManager.isDiscovering
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val wifiDirectStatus: StateFlow<String?> = container.wifiDirectManager.statusMessage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val bluetoothCandidates: StateFlow<List<BluetoothPrinterCandidate>> = container.bluetoothManager.candidates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bluetoothScanning: StateFlow<Boolean> = container.bluetoothManager.isScanning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val bluetoothStatus: StateFlow<String?> = container.bluetoothManager.statusMessage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val sharingState: StateFlow<PrinterSharingState> = container.sharingServer.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PrinterSharingState())

    val cloudEndpoints: StateFlow<List<CloudEndpointConfig>> = container.cloudPrintManager.endpoints
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _studioState = MutableStateFlow(PrintStudioState())
    val studioState: StateFlow<PrintStudioState> = _studioState.asStateFlow()

    private val _manualDialog = MutableStateFlow(ManualAddDialogState())
    val manualDialog: StateFlow<ManualAddDialogState> = _manualDialog.asStateFlow()

    private val _inspectedPrinterId = MutableStateFlow<String?>(null)
    val inspectedPrinterId: StateFlow<String?> = _inspectedPrinterId.asStateFlow()

    private val _diagnosticsState = MutableStateFlow(DiagnosticsDialogState())
    val diagnosticsState: StateFlow<DiagnosticsDialogState> = _diagnosticsState.asStateFlow()

    private val _scannerState = MutableStateFlow(ScannerUiState())
    val scannerState: StateFlow<ScannerUiState> = _scannerState.asStateFlow()

    private val _cloudState = MutableStateFlow(CloudUiState())
    val cloudState: StateFlow<CloudUiState> = _cloudState.asStateFlow()

    private val _nfcStatusMessage = MutableStateFlow<String?>(null)
    val nfcStatusMessage: StateFlow<String?> = _nfcStatusMessage.asStateFlow()

    private var previewJob: Job? = null
    private var thumbnailsJob: Job? = null

    init {
        startDiscovery()
        if (container.bluetoothManager.hasConnectPermission()) {
            container.bluetoothManager.loadBondedPrinters()
        }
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
                if (_scannerState.value.selectedPrinterId == null) {
                    val mfp = list.firstOrNull { it.supportsScanning } ?: list.firstOrNull { it.host.isNotBlank() && !it.isCloudPrinter }
                    if (mfp != null) {
                        _scannerState.update { it.copy(selectedPrinterId = mfp.id) }
                    }
                }
            }
        }
    }

    // --- Printer Discovery & Management ---

    fun startDiscovery() = container.discoveryManager.startDiscovery()

    fun refreshScan() {
        container.discoveryManager.stopDiscovery()
        container.discoveryManager.startDiscovery()
    }

    fun refreshAllStatuses() {
        container.discoveryManager.refreshAllStatuses()
    }

    fun scanUsbOnly() = container.discoveryManager.scanUsbPrinters()

    fun hasUsbPermission(printer: DiscoveredPrinter): Boolean =
        container.discoveryManager.hasUsbPermission(printer)

    fun requestUsbPermission(printer: DiscoveredPrinter) =
        container.discoveryManager.requestUsbPermission(printer)

    fun inspectPrinter(printerId: String?) {
        _inspectedPrinterId.value = printerId
    }

    fun verifyPrinter(printerId: String) {
        viewModelScope.launch { container.discoveryManager.verifyPrinterNow(printerId) }
    }

    fun setPreferredPrinter(printerId: String) {
        viewModelScope.launch {
            container.discoveryManager.setPreferredPrinter(printerId)
            container.discoveryManager.getPrinter(printerId)?.let { selectPrinterForStudio(it) }
        }
    }

    fun renamePrinter(printerId: String, newAlias: String) {
        viewModelScope.launch { container.discoveryManager.renamePrinter(printerId, newAlias) }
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
        _studioState.update { it.copy(selectedPrinterId = printer.id, config = sanitized) }
        if (_studioState.value.selectedDocument != null) {
            renderPreview()
        }
    }

    // --- Manual IP Setup ---

    fun openManualDialog() {
        _manualDialog.value = ManualAddDialogState(isOpen = true)
    }

    fun dismissManualDialog() {
        _manualDialog.update { it.copy(isOpen = false, isProbing = false, errorMessage = null) }
    }

    fun updateManualHost(value: String) = _manualDialog.update { it.copy(host = value, errorMessage = null) }
    fun updateManualPort(value: String) =
        _manualDialog.update { it.copy(portText = value.filter { ch -> ch.isDigit() }.take(5), errorMessage = null) }
    fun updateManualResourcePath(value: String) =
        _manualDialog.update { it.copy(resourcePath = value, errorMessage = null) }
    fun updateManualLpdQueue(value: String) =
        _manualDialog.update { it.copy(lpdQueue = value, errorMessage = null) }
    fun updateManualPreferredProtocol(protocol: PrinterProtocol?) =
        _manualDialog.update { it.copy(preferredProtocol = protocol, errorMessage = null) }

    fun probeAndAddManualPrinter() {
        val state = _manualDialog.value
        if (state.isProbing) return
        val port = state.portText.toIntOrNull()
        _manualDialog.update { it.copy(isProbing = true, errorMessage = null) }
        viewModelScope.launch {
            when (
                val res = container.discoveryManager.addManualPrinter(
                    hostInput = state.host,
                    customPort = port,
                    resourcePath = state.resourcePath,
                    lpdQueue = state.lpdQueue,
                    preferredProtocol = state.preferredProtocol
                )
            ) {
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

    // --- Wi-Fi Direct, Bluetooth, NFC ---

    fun isWifiDirectSupported(): Boolean = container.wifiDirectManager.isSupported()
    fun hasWifiDirectPermission(): Boolean = container.wifiDirectManager.hasRequiredPermission()
    fun wifiDirectPermissionName(): String = container.wifiDirectManager.requiredPermissionName()
    fun startWifiDirectScan() = container.wifiDirectManager.startDiscovery()
    fun connectWifiDirectPeer(peer: WifiDirectPeerInfo) = container.wifiDirectManager.connectToPeer(peer)
    fun disconnectWifiDirect() = container.wifiDirectManager.disconnect()

    fun isBluetoothAvailable(): Boolean = container.bluetoothManager.isBluetoothAvailable()
    fun isBluetoothEnabled(): Boolean = container.bluetoothManager.isBluetoothEnabled()
    fun hasBluetoothScanPermission(): Boolean = container.bluetoothManager.hasScanPermission()
    fun hasBluetoothConnectPermission(): Boolean = container.bluetoothManager.hasConnectPermission()
    fun bluetoothRequiredPermissions(): Array<String> = container.bluetoothManager.requiredPermissions()
    fun loadBondedBluetooth() = container.bluetoothManager.loadBondedPrinters()
    fun startBluetoothScan() = container.bluetoothManager.startScan()

    fun addBluetoothPrinter(candidate: BluetoothPrinterCandidate, language: PrinterLanguage) {
        viewModelScope.launch {
            val printer = container.bluetoothManager.toDiscoveredPrinter(candidate, language)
            container.discoveryManager.registerExternalPrinter(printer)
            selectPrinterForStudio(printer)
            _inspectedPrinterId.value = printer.id
        }
    }

    fun nfcHardwareStatus(): NfcHardwareStatus = NfcPrinterPairingManager.hardwareStatus(getApplication())

    fun handleNfcIntent(intent: Intent?): Boolean {
        val target = NfcPrinterPairingManager.parseIntent(intent) ?: return false
        viewModelScope.launch {
            when (target) {
                is NfcParsedPrinterTarget.NetworkPrinter -> {
                    _nfcStatusMessage.value = "NFC tag detected network printer ${target.hostOrUrl}. Probing…"
                    when (
                        val res = container.discoveryManager.addManualPrinter(
                            hostInput = target.hostOrUrl,
                            customPort = target.port,
                            resourcePath = target.resourcePath,
                            lpdQueue = "lp"
                        )
                    ) {
                        is ManualProbeResult.Success -> {
                            _nfcStatusMessage.value = "Paired via NFC: ${res.printer.effectiveName}"
                            selectPrinterForStudio(res.printer)
                            _inspectedPrinterId.value = res.printer.id
                        }
                        is ManualProbeResult.Failure -> {
                            _nfcStatusMessage.value = "NFC target ${target.hostOrUrl} failed: ${res.message}"
                        }
                    }
                }
                is NfcParsedPrinterTarget.BluetoothPrinter -> {
                    val candidate = BluetoothPrinterCandidate(
                        name = target.deviceName ?: "NFC Printer (${target.macAddress})",
                        address = target.macAddress,
                        isBonded = false,
                        likelyPrinter = true,
                        suggestedLanguage = PrinterLanguage.ESC_POS
                    )
                    val printer = container.bluetoothManager.toDiscoveredPrinter(candidate)
                    container.discoveryManager.registerExternalPrinter(printer)
                    _nfcStatusMessage.value = "Paired Bluetooth printer via NFC (${target.macAddress})"
                    selectPrinterForStudio(printer)
                }
                is NfcParsedPrinterTarget.WifiDirectPrinter -> {
                    _nfcStatusMessage.value = "NFC Wi-Fi Direct target '${target.ssidOrAddress}' detected. Starting P2P scan…"
                    container.wifiDirectManager.startDiscovery()
                }
            }
        }
        return true
    }

    // --- Printer Sharing ---

    fun togglePrinterSharing(printer: DiscoveredPrinter, enable: Boolean) {
        val app = getApplication<Application>()
        if (enable) {
            container.sharingServer.startSharing(printer)
            val s = container.sharingServer.state.value
            PrinterSharingForegroundService.start(
                app,
                printer.effectiveName,
                "${s.localIpAddress}:${s.listenPort}"
            )
        } else {
            container.sharingServer.stopSharing()
            PrinterSharingForegroundService.stop(app)
        }
    }

    fun regenerateSharingPin() = container.sharingServer.regeneratePin()
    fun setSharingRequirePin(require: Boolean) = container.sharingServer.setRequirePin(require)

    // --- Diagnostics & TLS Pinning ---

    fun runDiagnostics(printer: DiscoveredPrinter) {
        _diagnosticsState.value = DiagnosticsDialogState(
            isOpen = true,
            printerId = printer.id,
            printerName = printer.effectiveName,
            isRunning = true
        )
        viewModelScope.launch {
            val res = container.diagnosticsRunner.runDiagnostics(printer)
            _diagnosticsState.update {
                it.copy(isRunning = false, result = res)
            }
        }
    }

    fun trustPrinterCertificate(printerId: String, sha256: String) {
        viewModelScope.launch {
            val updated = container.discoveryManager.trustPrinterCertificate(printerId, sha256)
            if (updated != null) {
                val rerun = container.diagnosticsRunner.runDiagnostics(updated)
                _diagnosticsState.update {
                    it.copy(
                        result = rerun,
                        trustFeedback = "Certificate fingerprint pinned for ${updated.host}."
                    )
                }
            }
        }
    }

    fun dismissDiagnostics() {
        _diagnosticsState.value = DiagnosticsDialogState()
    }

    // --- Print Studio Document Selection & Layout Config ---

    fun selectPdfUri(uri: Uri) {
        val name = resolveDisplayName(uri) ?: "Document.pdf"
        setDocument(PrintDocumentSource.PdfUri(uri, name))
    }

    fun selectOfficeUri(uri: Uri) {
        val name = resolveDisplayName(uri) ?: "Document.docx"
        val ext = name.substringAfterLast('.', "").lowercase().ifBlank { "docx" }
        setDocument(PrintDocumentSource.OfficeUri(uri, name, ext))
    }

    fun selectImageUri(uri: Uri) {
        val name = resolveDisplayName(uri) ?: "Image.jpg"
        setDocument(PrintDocumentSource.ImageUri(uri, name))
    }

    fun selectIdCardFrontUri(uri: Uri) {
        val back = _studioState.value.idCardBackUri
        _studioState.update {
            it.copy(
                idCardFrontUri = uri,
                config = it.config.copy(layoutMode = PrintLayoutMode.ID_CARD)
            )
        }
        setDocument(PrintDocumentSource.IdCardPair(frontUri = uri, backUri = back))
    }

    fun selectIdCardBackUri(uri: Uri) {
        val front = _studioState.value.idCardFrontUri
        _studioState.update {
            it.copy(
                idCardBackUri = uri,
                config = it.config.copy(layoutMode = PrintLayoutMode.ID_CARD)
            )
        }
        if (front != null) {
            setDocument(PrintDocumentSource.IdCardPair(frontUri = front, backUri = uri))
        }
    }

    fun selectWatermarkImageUri(uri: Uri) {
        updateConfig {
            it.copy(
                watermark = it.watermark.copy(
                    type = WatermarkType.IMAGE,
                    imageUri = uri
                )
            )
        }
    }

    fun generateCalibrationSheet(printer: DiscoveredPrinter? = null) {
        val target = printer ?: selectedPrinter()
        val label = target?.effectiveName ?: "Selected Office Printer"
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
                pageThumbnails = emptyList(),
                feedbackBanner = null,
                isErrorBanner = false
            )
        }
        renderPreview()
        renderThumbnails()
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

    fun toggleThumbnailPageSelection(zeroBasedPage: Int) {
        val total = _studioState.value.previewTotalPages.coerceAtLeast(1)
        val currentInput = _studioState.value.config.pageRangeInput
        val currentSet = runCatching {
            com.example.omniprint.model.PageRangeParser.parseZeroBased(currentInput, total).toMutableSet()
        }.getOrElse { (0 until total).toMutableSet() }

        val oneBased = zeroBasedPage + 1
        if (zeroBasedPage in currentSet) {
            if (currentSet.size > 1) currentSet.remove(zeroBasedPage)
        } else {
            currentSet.add(zeroBasedPage)
        }
        val nextRange = if (currentSet.size == total) {
            ""
        } else {
            currentSet.sorted().joinToString(", ") { (it + 1).toString() }
        }
        _studioState.update {
            it.copy(
                previewPageIndex = zeroBasedPage.coerceIn(0, total - 1),
                config = it.config.copy(pageRangeInput = nextRange)
            )
        }
        renderPreview()
        if (oneBased > 0) Unit
    }

    fun updateLayoutMode(mode: PrintLayoutMode) {
        updateConfig { cfg ->
            when (mode) {
                PrintLayoutMode.PHOTO -> cfg.copy(
                    layoutMode = mode,
                    paperSize = PaperSizeSpec.PHOTO_4X6,
                    colorMode = if (selectedPrinter()?.capabilities?.supportsColor != false) PrintColorMode.COLOR else cfg.colorMode,
                    paperType = cfg.photoConfig.paperType
                )
                PrintLayoutMode.BOOKLET -> cfg.copy(
                    layoutMode = mode,
                    orientation = PageOrientation.LANDSCAPE
                )
                else -> cfg.copy(layoutMode = mode)
            }
        }
    }

    fun updatePaperSize(size: PaperSizeSpec) =
        updateConfig { it.copy(paperSize = size, customWidthMm = null, customHeightMm = null) }

    fun updateCustomPaperSize(widthMm: Float?, heightMm: Float?) =
        updateConfig { it.copy(customWidthMm = widthMm, customHeightMm = heightMm) }

    fun updatePaperTray(tray: String?) = updateConfig(reRender = false) { it.copy(paperTray = tray) }
    fun updatePaperType(type: String?) = updateConfig(reRender = false) { it.copy(paperType = type) }
    fun updateOrientation(orientation: PageOrientation) = updateConfig { it.copy(orientation = orientation) }
    fun updateColorMode(colorMode: PrintColorMode) = updateConfig { it.copy(colorMode = colorMode) }
    fun updateDuplexMode(duplex: DuplexMode) = updateConfig { it.copy(duplexMode = duplex) }
    fun updateResolution(res: PrintResolutionSpec) = updateConfig(reRender = false) { it.copy(resolution = res) }
    fun updateQuality(quality: PrintQuality) = updateConfig(reRender = false) { it.copy(quality = quality) }
    fun updateScalingMode(mode: PageScalingMode) = updateConfig { it.copy(scalingMode = mode) }
    fun updateCustomScalePercent(pct: Int) = updateConfig { it.copy(customScalePercent = pct.coerceIn(25, 250)) }
    fun updateBorderless(borderless: Boolean) =
        updateConfig { it.copy(borderless = borderless, photoConfig = it.photoConfig.copy(borderless = borderless)) }

    fun updatePhotoConfig(transform: (PhotoPrintConfig) -> PhotoPrintConfig) =
        updateConfig { it.copy(photoConfig = transform(it.photoConfig), borderless = transform(it.photoConfig).borderless) }

    fun updateIdCardConfig(transform: (IdCardPrintConfig) -> IdCardPrintConfig) =
        updateConfig { it.copy(idCardConfig = transform(it.idCardConfig)) }

    fun updateBookletConfig(transform: (BookletPrintConfig) -> BookletPrintConfig) =
        updateConfig { it.copy(bookletConfig = transform(it.bookletConfig)) }

    fun updateWatermarkConfig(transform: (WatermarkConfig) -> WatermarkConfig) =
        updateConfig { it.copy(watermark = transform(it.watermark)) }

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
        val isNativePdf = doc !is PrintDocumentSource.ImageUri && !_studioState.value.config.requiresLayoutRasterization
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
                it.copy(feedbackBanner = "Select a PDF, Office doc, photo, ID card, or test sheet first.", isErrorBanner = true)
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

        _studioState.update { it.copy(isSubmitting = true, feedbackBanner = null, isErrorBanner = false) }
        viewModelScope.launch {
            val outcome = container.printEngine.submitJob(
                request = PrintSubmissionRequest(
                    document = doc,
                    printerId = printer.id,
                    config = state.config,
                    origin = if (printer.isCloudPrinter) PrintJobOrigin.CLOUD_RELAY else PrintJobOrigin.STANDALONE_APP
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

    // --- Queue Controls ---

    fun cancelJob(jobId: String) {
        viewModelScope.launch { container.printEngine.cancelJob(jobId) }
    }

    fun pauseJob(jobId: String) {
        viewModelScope.launch { container.printEngine.pauseJob(jobId) }
    }

    fun resumeJob(jobId: String) {
        viewModelScope.launch { container.printEngine.resumeJob(jobId) }
    }

    fun retryJob(jobId: String) {
        viewModelScope.launch { container.printEngine.retryFailedJob(jobId) }
    }

    fun bumpJobPriority(jobId: String, delta: Int) {
        viewModelScope.launch { container.printEngine.bumpJobPriority(jobId, delta) }
    }

    fun refreshRemoteJobState(jobId: String) {
        viewModelScope.launch { container.printEngine.refreshRemoteJobState(jobId) }
    }

    fun clearFinishedJobs() {
        viewModelScope.launch { container.jobRepository.clearFinished() }
    }

    fun dismissBanner() {
        _studioState.update { it.copy(feedbackBanner = null) }
    }

    // --- Scanner Actions ---

    fun selectScannerPrinter(printer: DiscoveredPrinter) {
        _scannerState.update {
            it.copy(selectedPrinterId = printer.id, capabilities = null, statusMessage = null, isError = false)
        }
        detectScanner(printer)
    }

    fun detectScanner(printer: DiscoveredPrinter? = null) {
        val target = printer ?: printers.value.firstOrNull { it.id == _scannerState.value.selectedPrinterId } ?: return
        _scannerState.update { it.copy(isDetecting = true, statusMessage = "Probing eSCL / AirScan on ${target.effectiveName}…", isError = false) }
        viewModelScope.launch {
            val caps = container.scannerClient.detectScannerCapabilities(target)
            _scannerState.update {
                if (caps != null) {
                    it.copy(
                        isDetecting = false,
                        capabilities = caps,
                        selectedDpi = caps.supportedResolutions.firstOrNull { d -> d == 300 } ?: caps.supportedResolutions.first(),
                        selectedColor = caps.supportedColorModes.firstOrNull() ?: ScanColorMode.COLOR,
                        selectedFormat = caps.supportedFormats.firstOrNull() ?: ScanOutputFormat.PDF,
                        statusMessage = "Scanner ready: ${caps.makeAndModel} (${caps.endpointUrl})",
                        isError = false
                    )
                } else {
                    it.copy(
                        isDetecting = false,
                        capabilities = null,
                        statusMessage = "No eSCL / AirScan endpoint found on ${target.effectiveName}. Ensure network scanning is enabled on the MFP.",
                        isError = true
                    )
                }
            }
        }
    }

    fun updateScanDpi(dpi: Int) = _scannerState.update { it.copy(selectedDpi = dpi) }
    fun updateScanColor(color: ScanColorMode) = _scannerState.update { it.copy(selectedColor = color) }
    fun updateScanSource(source: ScanInputSource) = _scannerState.update { it.copy(selectedSource = source) }
    fun updateScanFormat(format: ScanOutputFormat) = _scannerState.update { it.copy(selectedFormat = format) }

    fun runScan() {
        val s = _scannerState.value
        val printer = printers.value.firstOrNull { it.id == s.selectedPrinterId } ?: return
        val caps = s.capabilities ?: return
        _scannerState.update { it.copy(isScanning = true, statusMessage = "Scanning page from ${caps.makeAndModel}…", isError = false) }
        viewModelScope.launch {
            runCatching {
                container.scannerClient.performScan(
                    printer = printer,
                    capabilities = caps,
                    resolutionDpi = s.selectedDpi,
                    colorMode = s.selectedColor,
                    outputFormat = s.selectedFormat,
                    inputSource = s.selectedSource
                )
            }.onSuccess { res ->
                val bmp = withContext(Dispatchers.IO) {
                    if (!res.isPdf) BitmapFactory.decodeFile(res.file.absolutePath)
                    else {
                        val tmpDoc = container.documentRenderer.prepareDocument(
                            PrintDocumentSource.LocalFile(res.file, isPdf = true, displayName = res.file.name),
                            PrintJobConfig()
                        )
                        tmpDoc.use { it.renderPageBitmap(0, 600, 840, PrintColorMode.COLOR) }
                    }
                }
                _scannerState.update {
                    it.copy(
                        isScanning = false,
                        lastResult = res,
                        previewBitmap = bmp,
                        statusMessage = "Scan complete (${res.file.length() / 1024} KB ${res.mimeType}).",
                        isError = false
                    )
                }
            }.onFailure { err ->
                _scannerState.update {
                    it.copy(
                        isScanning = false,
                        statusMessage = err.message ?: "Scan failed.",
                        isError = true
                    )
                }
            }
        }
    }

    fun saveScanToUri(destUri: Uri) {
        val file = _scannerState.value.lastResult?.file ?: return
        viewModelScope.launch {
            val ok = container.scannerClient.saveToSafUri(file, destUri)
            _scannerState.update {
                it.copy(
                    statusMessage = if (ok) "Scanned file saved to device." else "Failed to save scanned file.",
                    isError = !ok
                )
            }
        }
    }

    fun sendScannedDocumentToStudio() {
        val res = _scannerState.value.lastResult ?: return
        setDocument(
            PrintDocumentSource.LocalFile(
                file = res.file,
                isPdf = res.isPdf,
                displayName = "Scanned_${System.currentTimeMillis()}.${if (res.isPdf) "pdf" else "jpg"}"
            )
        )
    }

    // --- Cloud Printing Actions ---

    fun addCloudEndpoint(
        name: String,
        url: String,
        authScheme: String,
        username: String,
        token: String,
        encryptPayloads: Boolean
    ) {
        _cloudState.update { it.copy(isConnecting = true, statusMessage = null, isError = false) }
        viewModelScope.launch {
            val res = container.cloudPrintManager.addOrUpdateEndpoint(
                name = name,
                rawUrl = url,
                authScheme = authScheme,
                username = username,
                secretToken = token,
                encryptPayloads = encryptPayloads
            )
            res.onSuccess { ep ->
                _cloudState.update {
                    it.copy(
                        isConnecting = false,
                        statusMessage = "Connected & synced remote printers from ${ep.name}.",
                        isError = false
                    )
                }
            }.onFailure { err ->
                _cloudState.update {
                    it.copy(
                        isConnecting = false,
                        statusMessage = err.message ?: "Saved endpoint, but remote sync failed.",
                        isError = true
                    )
                }
            }
        }
    }

    fun syncCloudEndpoint(endpointId: String) {
        _cloudState.update { it.copy(isConnecting = true, statusMessage = null, isError = false) }
        viewModelScope.launch {
            val res = container.cloudPrintManager.syncEndpointPrinters(endpointId)
            res.onSuccess { ep ->
                _cloudState.update {
                    it.copy(isConnecting = false, statusMessage = "Synced ${ep.name}.", isError = false)
                }
            }.onFailure { err ->
                _cloudState.update {
                    it.copy(isConnecting = false, statusMessage = err.message ?: "Cloud sync failed.", isError = true)
                }
            }
        }
    }

    fun registerManualCloudPrinter(
        endpointId: String,
        remotePrinterId: String,
        printerName: String,
        supportsColor: Boolean,
        supportsDuplex: Boolean
    ) {
        viewModelScope.launch {
            container.cloudPrintManager.registerManualCloudPrinter(
                endpointId = endpointId,
                remotePrinterId = remotePrinterId,
                printerName = printerName,
                supportsColor = supportsColor,
                supportsDuplex = supportsDuplex
            )
            _cloudState.update {
                it.copy(statusMessage = "Registered cloud printer '$printerName'.", isError = false)
            }
        }
    }

    fun deleteCloudEndpoint(endpointId: String) {
        viewModelScope.launch {
            container.cloudPrintManager.deleteEndpoint(endpointId)
            _cloudState.update { it.copy(statusMessage = "Removed cloud relay and associated printers.", isError = false) }
        }
    }

    // --- Preview & Thumbnails ---

    private fun renderPreview() {
        val state = _studioState.value
        val doc = state.selectedDocument ?: return
        previewJob?.cancel()
        _studioState.update { it.copy(isRenderingPreview = true) }
        previewJob = viewModelScope.launch {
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

    private fun renderThumbnails() {
        val doc = _studioState.value.selectedDocument ?: return
        val cfg = _studioState.value.config
        thumbnailsJob?.cancel()
        thumbnailsJob = viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching {
                    container.documentRenderer.renderPageThumbnails(
                        source = doc,
                        maxThumbnails = 16,
                        thumbWidthPx = 128,
                        config = cfg
                    )
                }.getOrDefault(emptyList())
            }
            _studioState.update { it.copy(pageThumbnails = list) }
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
        container.bluetoothManager.release()
        container.wifiDirectManager.release()
    }
}
