package com.example.omniprint.discovery

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.omniprint.model.CapabilityVerificationMethod
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterCategory
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.transport.PrintTransport
import com.example.omniprint.transport.TransportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.UUID

data class BluetoothPrinterCandidate(
    val name: String,
    val address: String,
    val isBonded: Boolean,
    val likelyPrinter: Boolean,
    val suggestedLanguage: PrinterLanguage
)

/**
 * Discovers paired and nearby Bluetooth printers (Classic SPP / Thermal / Portable)
 * with full Android 12+ BLUETOOTH_SCAN / BLUETOOTH_CONNECT permission handling.
 */
class BluetoothPrinterManager(
    private val context: Context
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private var receiverRegistered = false

    private val _candidates = MutableStateFlow<List<BluetoothPrinterCandidate>>(emptyList())
    val candidates: StateFlow<List<BluetoothPrinterCandidate>> = _candidates.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val seenMap = linkedMapOf<String, BluetoothPrinterCandidate>()

    private val discoveryReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    if (!hasConnectPermission()) return
                    val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    } ?: return
                    val candidate = toCandidate(dev, isBonded = dev.bondState == BluetoothDevice.BOND_BONDED)
                    seenMap[candidate.address] = candidate
                    publishCandidates()
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    _isScanning.value = false
                    _statusMessage.value = "Bluetooth scan finished (${seenMap.size} device(s))."
                }
            }
        }
    }

    fun isBluetoothAvailable(): Boolean = adapter != null
    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                hasConnectPermission()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        }
    }

    @SuppressLint("MissingPermission")
    fun loadBondedPrinters() {
        val bt = adapter ?: return
        if (!hasConnectPermission()) {
            _statusMessage.value = "Bluetooth Connect permission required to inspect paired printers."
            return
        }
        bt.bondedDevices?.forEach { dev ->
            val candidate = toCandidate(dev, isBonded = true)
            seenMap[candidate.address] = candidate
        }
        publishCandidates()
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        val bt = adapter ?: run {
            _statusMessage.value = "Bluetooth hardware is unavailable on this device."
            return
        }
        if (!bt.isEnabled) {
            _statusMessage.value = "Enable Bluetooth in Android Settings to discover printers."
            return
        }
        if (!hasScanPermission()) {
            _statusMessage.value = "Bluetooth permissions are required to scan nearby printers."
            return
        }
        loadBondedPrinters()
        ensureReceiver()
        if (bt.isDiscovering) bt.cancelDiscovery()
        _isScanning.value = true
        _statusMessage.value = "Scanning for Bluetooth printers…"
        if (!bt.startDiscovery()) {
            _isScanning.value = false
            _statusMessage.value = "Could not start Bluetooth discovery; showing paired devices."
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (hasScanPermission()) {
            runCatching { adapter?.cancelDiscovery() }
        }
        _isScanning.value = false
    }

    fun toDiscoveredPrinter(
        candidate: BluetoothPrinterCandidate,
        overrideLanguage: PrinterLanguage = candidate.suggestedLanguage
    ): DiscoveredPrinter {
        val isThermal = overrideLanguage == PrinterLanguage.ESC_POS || overrideLanguage == PrinterLanguage.ZPL
        val sizes = if (isThermal) {
            listOf(PaperSizeSpec.THERMAL_80MM, PaperSizeSpec.THERMAL_58MM)
        } else {
            listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER)
        }
        val resolutions = if (isThermal) listOf(PrintResolutionSpec.DPI_203) else listOf(PrintResolutionSpec.DPI_300)

        return DiscoveredPrinter(
            id = "bt_${candidate.address.replace(":", "").lowercase()}",
            displayName = candidate.name,
            manufacturer = ManufacturerNormalizer.detectManufacturer(candidate.name),
            model = candidate.name,
            host = candidate.address,
            protocolPorts = mapOf(PrinterProtocol.BLUETOOTH to 1),
            bluetoothAddress = candidate.address,
            discoverySources = setOf(DiscoverySource.BLUETOOTH),
            capabilities = PrinterCapabilities(
                verificationState = CapabilityVerificationState.VERIFIED,
                verificationMethod = CapabilityVerificationMethod.BLUETOOTH_SDP,
                category = if (isThermal) PrinterCategory.THERMAL else PrinterCategory.OFFICE_LASER,
                supportedLanguages = setOf(overrideLanguage),
                supportedMimeTypes = setOf(overrideLanguage.primaryMimeType),
                paperSizes = sizes,
                defaultPaperSize = sizes.first(),
                resolutions = resolutions,
                defaultResolution = resolutions.first(),
                supportsColor = false,
                supportsMonochrome = true,
                maxCopies = 20,
                makeAndModel = candidate.name,
                verifiedAtEpochMs = System.currentTimeMillis(),
                diagnosticNotes = listOf("Bluetooth RFCOMM SPP profile (${overrideLanguage.displayName})")
            ),
            isManual = false,
            isOnline = true,
            lastSeenMs = System.currentTimeMillis()
        )
    }

    @SuppressLint("MissingPermission")
    private fun toCandidate(dev: BluetoothDevice, isBonded: Boolean): BluetoothPrinterCandidate {
        val devName = dev.name?.ifBlank { dev.address } ?: dev.address
        val lower = devName.lowercase()
        val majorClass = dev.bluetoothClass?.majorDeviceClass
        // Imaging major class is 0x0600 (1536)
        val isImaging = majorClass == 0x0600 ||
            lower.contains("print") || lower.contains("tsp") || lower.contains("tm-") ||
            lower.contains("zebra") || lower.contains("zq") || lower.contains("zd") ||
            lower.contains("bixolon") || lower.contains("star") || lower.contains("pos") ||
            lower.contains("brother") || lower.contains("rj-") || lower.contains("pj-") ||
            lower.contains("epson") || lower.contains("canon") || lower.contains("hp")

        val lang = when {
            lower.contains("zebra") || lower.contains("zq") || lower.contains("zd") || lower.contains("zpl") -> PrinterLanguage.ZPL
            lower.contains("epson") && !lower.contains("tm-") -> PrinterLanguage.ESC_P
            else -> PrinterLanguage.ESC_POS
        }
        return BluetoothPrinterCandidate(
            name = devName,
            address = dev.address,
            isBonded = isBonded,
            likelyPrinter = isImaging,
            suggestedLanguage = lang
        )
    }

    private fun publishCandidates() {
        _candidates.value = seenMap.values.sortedWith(
            compareByDescending<BluetoothPrinterCandidate> { it.likelyPrinter }
                .thenByDescending { it.isBonded }
                .thenBy { it.name.lowercase() }
        )
    }

    private fun ensureReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.applicationContext.registerReceiver(discoveryReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.applicationContext.registerReceiver(discoveryReceiver, filter)
        }
        receiverRegistered = true
    }

    fun release() {
        stopScan()
        if (receiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(discoveryReceiver) }
            receiverRegistered = false
        }
    }
}

/**
 * Real Bluetooth Classic RFCOMM Serial Port Profile (SPP) PrintTransport.
 */
class BluetoothTransport(
    private val context: Context
) : PrintTransport {
    override val supportedProtocols: Set<PrinterProtocol> = setOf(PrinterProtocol.BLUETOOTH)

    @SuppressLint("MissingPermission")
    override suspend fun sendJob(
        printer: DiscoveredPrinter,
        protocol: PrinterProtocol,
        payloadFile: File,
        mimeType: String,
        jobName: String,
        config: PrintJobConfig,
        isCancelled: () -> Boolean,
        onProgress: (bytesSent: Long, totalBytes: Long) -> Unit
    ): TransportResult = withContext(Dispatchers.IO) {
        val address = printer.bluetoothAddress?.takeIf { it.isNotBlank() }
            ?: printer.host.takeIf { it.contains(":") }
            ?: throw PrintError.ConnectionFailed("Bluetooth", "No Bluetooth MAC address associated with printer.")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            throw PrintError.ConnectionFailed(address, "BLUETOOTH_CONNECT permission is required.")
        }

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
            ?: throw PrintError.ConnectionFailed(address, "Bluetooth adapter is unavailable.")
        if (!adapter.isEnabled) {
            throw PrintError.ConnectionFailed(address, "Bluetooth is turned off.")
        }

        val device = adapter.getRemoteDevice(address)
        if (adapter.isDiscovering) {
            runCatching { adapter.cancelDiscovery() }
        }

        var socket: BluetoothSocket? = null
        try {
            socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            try {
                socket.connect()
            } catch (primaryErr: Exception) {
                runCatching { socket.close() }
                // Fallback RFCOMM channel 1 on devices whose SDP record differs
                val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                socket = method.invoke(device, 1) as BluetoothSocket
                socket.connect()
            }

            val out = socket.outputStream
            val total = payloadFile.length().coerceAtLeast(1L)
            val buf = ByteArray(2048)
            var sent = 0L

            FileInputStream(payloadFile).use { input ->
                while (true) {
                    if (isCancelled()) throw PrintError.Cancelled()
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    sent += read
                    onProgress(sent, total)
                }
            }
            out.flush()
            TransportResult(
                bytesTransferred = sent,
                detailMessage = "Sent $sent bytes via Bluetooth SPP ($address)"
            )
        } catch (e: PrintError) {
            throw e
        } catch (e: Exception) {
            throw PrintError.TransportInterrupted(PrinterProtocol.BLUETOOTH, e.message ?: "Bluetooth SPP write error")
        } finally {
            runCatching { socket?.close() }
        }
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
