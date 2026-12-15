package com.example.omniprint.discovery

import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.data.PrinterRepository
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.ManufacturerNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates automatic mDNS network discovery, USB Host printer scanning,
 * manual IP probing, capability verification, and Room persistence.
 * Shared by both the Standalone App and Android System Print Service.
 */
class PrinterDiscoveryManager(
    private val mdnsDiscoverer: MdnsPrinterDiscoverer,
    private val usbDiscoverer: UsbPrinterDiscoverer,
    private val manualProbe: ManualPrinterProbe,
    private val capabilityDetector: PrinterCapabilityDetector,
    private val printerRepository: PrinterRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _printers = MutableStateFlow<List<DiscoveredPrinter>>(emptyList())
    val printers: StateFlow<List<DiscoveredPrinter>> = _printers.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val printerMap = ConcurrentHashMap<String, DiscoveredPrinter>()
    private val verifyingIds = ConcurrentHashMap.newKeySet<String>()
    private var mdnsJob: Job? = null

    init {
        scope.launch {
            val saved = printerRepository.getAllOnce()
            saved.forEach { printerMap[it.id] = it }
            publishSorted()
            scanUsbPrinters()
        }
    }

    fun startDiscovery() {
        scanUsbPrinters()
        if (mdnsJob?.isActive == true) return
        _isScanning.value = true
        mdnsJob = scope.launch {
            try {
                mdnsDiscoverer.discoverPrinters().collect { announcement ->
                    mergeMdnsAnnouncement(announcement)
                }
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun stopDiscovery() {
        mdnsJob?.cancel()
        mdnsJob = null
        _isScanning.value = false
    }

    fun scanUsbPrinters() {
        val usbPrinters = usbDiscoverer.scanAttachedUsbPrinters()
        for (usb in usbPrinters) {
            val existing = printerMap[usb.id]
            val merged = if (existing != null) {
                existing.copy(
                    isOnline = true,
                    lastSeenMs = System.currentTimeMillis(),
                    usbDeviceName = usb.usbDeviceName
                )
            } else {
                usb
            }
            printerMap[merged.id] = merged
            publishSorted()
            if (merged.capabilities.verificationState != CapabilityVerificationState.VERIFIED) {
                verifyPrinterCapabilitiesAsync(merged.id)
            }
        }
    }

    fun hasUsbPermission(printer: DiscoveredPrinter): Boolean {
        val dev = printer.usbDeviceName ?: return true
        return usbDiscoverer.hasPermission(dev)
    }

    fun requestUsbPermission(printer: DiscoveredPrinter) {
        printer.usbDeviceName?.let { usbDiscoverer.requestPermission(it) }
    }

    suspend fun addManualPrinter(
        hostInput: String,
        customPort: Int?,
        resourcePath: String,
        lpdQueue: String
    ): ManualProbeResult {
        val result = manualProbe.probePrinter(hostInput, customPort, resourcePath, lpdQueue)
        if (result is ManualProbeResult.Success) {
            val existingPreferred = printerMap.values.none { it.isPreferred }
            val printer = result.printer.copy(isPreferred = existingPreferred)
            printerMap[printer.id] = printer
            printerRepository.savePrinter(printer)
            publishSorted()
        }
        return result
    }

    suspend fun verifyPrinterNow(printerId: String): DiscoveredPrinter? {
        val current = printerMap[printerId] ?: return null
        val querying = current.copy(
            capabilities = current.capabilities.copy(
                verificationState = CapabilityVerificationState.QUERYING
            )
        )
        printerMap[printerId] = querying
        publishSorted()

        val verifiedCaps = capabilityDetector.detectCapabilities(querying)
        val latest = printerMap[printerId] ?: querying
        val updatedModel = verifiedCaps.makeAndModel?.takeIf { it.isNotBlank() } ?: latest.model
        val updatedMfg = ManufacturerNormalizer.detectManufacturer(
            verifiedCaps.makeAndModel,
            verifiedCaps.deviceIdRaw,
            latest.manufacturer,
            latest.displayName
        )
        val updated = latest.copy(
            manufacturer = updatedMfg,
            model = updatedModel,
            capabilities = verifiedCaps,
            isOnline = verifiedCaps.verificationState != CapabilityVerificationState.FAILED,
            lastSeenMs = System.currentTimeMillis()
        )
        printerMap[printerId] = updated
        printerRepository.savePrinter(updated)
        publishSorted()
        return updated
    }

    fun verifyPrinterCapabilitiesAsync(printerId: String) {
        if (!verifyingIds.add(printerId)) return
        scope.launch {
            try {
                verifyPrinterNow(printerId)
            } finally {
                verifyingIds.remove(printerId)
            }
        }
    }

    suspend fun setPreferredPrinter(printerId: String) {
        printerMap.replaceAll { id, p -> p.copy(isPreferred = id == printerId) }
        printerRepository.setPreferred(printerId)
        publishSorted()
    }

    suspend fun removePrinter(printerId: String) {
        printerMap.remove(printerId)
        printerRepository.deletePrinter(printerId)
        publishSorted()
    }

    fun getPrinter(printerId: String): DiscoveredPrinter? = printerMap[printerId]

    private fun mergeMdnsAnnouncement(ann: RawMdnsPrinterAnnouncement) {
        // Merge multiple protocols announced by the same physical printer (by UUID or host IP)
        val existingEntry = printerMap.values.firstOrNull { existing ->
            (!ann.uuid.isNullOrBlank() && existing.txtRecords["UUID"] == ann.uuid) ||
                (existing.host.equals(ann.host, ignoreCase = true) && existing.host.isNotBlank())
        }

        val id = existingEntry?.id ?: "net_${ann.host.lowercase()}"
        val mergedPorts = (existingEntry?.protocolPorts.orEmpty()) + (ann.protocol to ann.port)
        val mergedSources = (existingEntry?.discoverySources.orEmpty()) + ann.source
        val mergedTxt = (existingEntry?.txtRecords.orEmpty()) + ann.txtRecords
        val rp = if (ann.protocol.name.startsWith("IPP")) ann.resourcePath else existingEntry?.resourcePath ?: ann.resourcePath
        val queue = if (ann.protocol.name == "LPD") ann.lpdQueue else existingEntry?.lpdQueue ?: ann.lpdQueue
        val isFirst = printerMap.isEmpty() && existingEntry == null

        val merged = DiscoveredPrinter(
            id = id,
            displayName = existingEntry?.displayName?.takeIf { !it.startsWith("Printer (") } ?: ann.serviceName,
            manufacturer = if (ann.manufacturer != "Generic") ann.manufacturer else existingEntry?.manufacturer ?: ann.manufacturer,
            model = ann.model.ifBlank { existingEntry?.model ?: ann.serviceName },
            host = ann.host,
            protocolPorts = mergedPorts,
            resourcePath = rp,
            lpdQueue = queue,
            discoverySources = mergedSources,
            txtRecords = mergedTxt,
            capabilities = existingEntry?.capabilities ?: com.example.omniprint.model.PrinterCapabilities(),
            isPreferred = existingEntry?.isPreferred ?: isFirst,
            isManual = existingEntry?.isManual ?: false,
            isOnline = true,
            lastSeenMs = System.currentTimeMillis()
        )

        val shouldVerify = existingEntry == null ||
            mergedPorts.size > existingEntry.protocolPorts.size ||
            merged.capabilities.verificationState == CapabilityVerificationState.UNVERIFIED

        printerMap[id] = merged
        publishSorted()

        if (shouldVerify) {
            verifyPrinterCapabilitiesAsync(id)
        }
    }

    private fun publishSorted() {
        val sorted = printerMap.values.sortedWith(
            compareByDescending<DiscoveredPrinter> { it.isPreferred }
                .thenByDescending { it.isOnline }
                .thenByDescending { it.capabilities.verificationState == CapabilityVerificationState.VERIFIED }
                .thenBy { it.displayName.lowercase() }
        )
        _printers.update { sorted }
    }
}
