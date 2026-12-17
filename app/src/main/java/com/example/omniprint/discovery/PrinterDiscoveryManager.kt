package com.example.omniprint.discovery

import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.data.PrinterRepository
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PrinterProtocol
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
 * Coordinates automatic mDNS network discovery, USB Host printer scanning + OTG hotplug,
 * manual IP probing, Wi-Fi Direct, Bluetooth, NFC, Cloud printers, renaming, TLS pinning, and Room persistence.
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
        usbDiscoverer.registerUsbEventsReceiver { grantedDevice ->
            scanUsbPrinters()
            if (grantedDevice != null) {
                printerMap.values
                    .filter { it.usbDeviceName == grantedDevice.deviceName }
                    .forEach { verifyPrinterCapabilitiesAsync(it.id) }
            }
        }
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
        val attachedIds = usbPrinters.map { it.id }.toSet()

        // Mark detached USB printers offline
        printerMap.values.filter { PrinterProtocol.USB in it.protocolPorts && it.id !in attachedIds }.forEach { detached ->
            if (detached.isOnline) {
                printerMap[detached.id] = detached.copy(isOnline = false)
            }
        }

        for (usb in usbPrinters) {
            val existing = printerMap[usb.id]
            val merged = if (existing != null) {
                existing.copy(
                    isOnline = true,
                    lastSeenMs = System.currentTimeMillis(),
                    usbDeviceName = usb.usbDeviceName
                )
            } else {
                usb.copy(isPreferred = printerMap.values.none { it.isPreferred })
            }
            printerMap[merged.id] = merged
            if (merged.capabilities.verificationState != CapabilityVerificationState.VERIFIED) {
                verifyPrinterCapabilitiesAsync(merged.id)
            }
        }
        publishSorted()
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
        lpdQueue: String,
        preferredProtocol: PrinterProtocol? = null
    ): ManualProbeResult {
        val result = manualProbe.probePrinter(hostInput, customPort, resourcePath, lpdQueue, preferredProtocol)
        if (result is ManualProbeResult.Success) {
            registerExternalPrinter(result.printer)
        }
        return result
    }

    suspend fun registerExternalPrinter(printer: DiscoveredPrinter) {
        val existing = printerMap[printer.id]
        val makePreferred = existing?.isPreferred ?: printerMap.values.none { it.isPreferred }
        val merged = printer.copy(
            customAlias = existing?.customAlias ?: printer.customAlias,
            tlsTrustedSha256 = printer.tlsTrustedSha256 ?: existing?.tlsTrustedSha256,
            isPreferred = makePreferred,
            lastSeenMs = System.currentTimeMillis()
        )
        printerMap[merged.id] = merged
        printerRepository.savePrinter(merged)
        publishSorted()
    }

    suspend fun renamePrinter(printerId: String, newAlias: String?) {
        val clean = newAlias?.trim()?.takeIf { it.isNotBlank() }
        val existing = printerMap[printerId] ?: return
        val updated = existing.copy(customAlias = clean)
        printerMap[printerId] = updated
        printerRepository.updateAlias(printerId, clean)
        publishSorted()
    }

    suspend fun trustPrinterCertificate(printerId: String, sha256Fingerprint: String): DiscoveredPrinter? {
        val existing = printerMap[printerId] ?: return null
        val updated = existing.copy(tlsTrustedSha256 = sha256Fingerprint)
        printerMap[printerId] = updated
        printerRepository.updateTlsPin(printerId, sha256Fingerprint)
        publishSorted()
        return verifyPrinterNow(printerId)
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
            latest.effectiveName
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

    fun refreshAllStatuses() {
        scanUsbPrinters()
        printerMap.keys.forEach { id -> verifyPrinterCapabilitiesAsync(id) }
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
        val existingEntry = printerMap.values.firstOrNull { existing ->
            (!ann.uuid.isNullOrBlank() && existing.txtRecords["UUID"] == ann.uuid) ||
                (existing.host.equals(ann.host, ignoreCase = true) && existing.host.isNotBlank())
        }

        val id = existingEntry?.id ?: "net_${ann.host.lowercase()}"
        val mergedPorts = if (ann.isScannerService) {
            existingEntry?.protocolPorts.orEmpty()
        } else {
            (existingEntry?.protocolPorts.orEmpty()) + (ann.protocol to ann.port)
        }
        val mergedSources = (existingEntry?.discoverySources.orEmpty()) + ann.source
        val mergedTxt = (existingEntry?.txtRecords.orEmpty()) + ann.txtRecords
        val rp = if (!ann.isScannerService && ann.protocol.name.startsWith("IPP")) ann.resourcePath else existingEntry?.resourcePath ?: ann.resourcePath
        val queue = if (!ann.isScannerService && ann.protocol == PrinterProtocol.LPD) ann.lpdQueue else existingEntry?.lpdQueue ?: ann.lpdQueue
        val isFirst = printerMap.isEmpty() && existingEntry == null

        val supportsScan = existingEntry?.supportsScanning == true || ann.isScannerService ||
            mergedTxt["Scan"]?.equals("T", ignoreCase = true) == true ||
            mergedTxt["scan"]?.equals("T", ignoreCase = true) == true
        val scannerUrl = ann.scannerEndpointUrl ?: existingEntry?.scannerEndpointUrl

        val merged = DiscoveredPrinter(
            id = id,
            displayName = existingEntry?.displayName?.takeIf { !it.startsWith("Printer (") } ?: ann.serviceName,
            customAlias = existingEntry?.customAlias,
            manufacturer = if (ann.manufacturer != "Generic") ann.manufacturer else existingEntry?.manufacturer ?: ann.manufacturer,
            model = ann.model.ifBlank { existingEntry?.model ?: ann.serviceName },
            host = ann.host,
            protocolPorts = mergedPorts,
            resourcePath = rp,
            lpdQueue = queue,
            tlsTrustedSha256 = existingEntry?.tlsTrustedSha256,
            supportsScanning = supportsScan,
            scannerEndpointUrl = scannerUrl,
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
                .thenBy { it.effectiveName.lowercase() }
        )
        _printers.update { sorted }
    }
}
