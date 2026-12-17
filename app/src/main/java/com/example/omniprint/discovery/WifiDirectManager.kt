package com.example.omniprint.discovery

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Socket

data class WifiDirectPeerInfo(
    val deviceName: String,
    val deviceAddress: String,
    val primaryDeviceType: String,
    val status: Int
) {
    val statusLabel: String
        get() = when (status) {
            WifiP2pDevice.CONNECTED -> "Connected"
            WifiP2pDevice.INVITED -> "Invited"
            WifiP2pDevice.FAILED -> "Failed"
            WifiP2pDevice.AVAILABLE -> "Available"
            else -> "Unavailable"
        }

    val likelyPrinter: Boolean
        get() {
            val lower = deviceName.lowercase()
            return primaryDeviceType.startsWith("10-") || // WSC Print/Fax/Scan category
                lower.contains("print") || lower.contains("hp") || lower.contains("canon") ||
                lower.contains("epson") || lower.contains("brother") || lower.contains("xerox") ||
                lower.contains("ricoh") || lower.contains("kyocera") || lower.contains("direct-")
        }
}

/**
 * Manages router-less Wi-Fi Direct (P2P) printer discovery, connection, and Group Owner IP probing.
 */
class WifiDirectManager(
    private val context: Context,
    private val capabilityDetector: PrinterCapabilityDetector,
    private val onPrinterConnected: (DiscoveredPrinter) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _peers = MutableStateFlow<List<WifiDirectPeerInfo>>(emptyList())
    val peers: StateFlow<List<WifiDirectPeerInfo>> = _peers.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _connectedGroupOwnerIp = MutableStateFlow<String?>(null)
    val connectedGroupOwnerIp: StateFlow<String?> = _connectedGroupOwnerIp.asStateFlow()

    private var lastConnectedPeer: WifiDirectPeerInfo? = null

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> refreshPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> inspectConnectionInfo()
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        _statusMessage.value = "Wi-Fi Direct is disabled in device settings."
                    }
                }
            }
        }
    }

    fun isSupported(): Boolean = manager != null

    fun hasRequiredPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredPermissionName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }

    @SuppressLint("MissingPermission")
    fun startDiscovery() {
        val mgr = manager ?: run {
            _statusMessage.value = "Wi-Fi Direct hardware is not available on this device."
            return
        }
        if (!hasRequiredPermission()) {
            _statusMessage.value = "Nearby Wi-Fi permission is required to scan Wi-Fi Direct printers."
            return
        }
        ensureChannelAndReceiver()
        val ch = channel ?: return
        _isDiscovering.value = true
        _statusMessage.value = "Scanning for Wi-Fi Direct printers…"
        mgr.discoverPeers(
            ch,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    refreshPeers()
                }

                override fun onFailure(reason: Int) {
                    _isDiscovering.value = false
                    _statusMessage.value = "Wi-Fi Direct scan failed (code $reason). Ensure Wi-Fi is enabled."
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(peer: WifiDirectPeerInfo) {
        val mgr = manager ?: return
        val ch = channel ?: run {
            ensureChannelAndReceiver()
            channel
        } ?: return
        if (!hasRequiredPermission()) {
            _statusMessage.value = "Nearby Wi-Fi permission required before connecting."
            return
        }
        lastConnectedPeer = peer
        val config = WifiP2pConfig().apply {
            deviceAddress = peer.deviceAddress
        }
        _statusMessage.value = "Connecting to ${peer.deviceName} via Wi-Fi Direct…"
        mgr.connect(
            ch,
            config,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _statusMessage.value = "Negotiating Wi-Fi Direct link with ${peer.deviceName}…"
                    inspectConnectionInfo()
                }

                override fun onFailure(reason: Int) {
                    _statusMessage.value = "Wi-Fi Direct connection failed (code $reason)."
                }
            }
        )
    }

    fun disconnect() {
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.removeGroup(ch, null)
        _connectedGroupOwnerIp.value = null
        _statusMessage.value = "Disconnected from Wi-Fi Direct group."
    }

    @SuppressLint("MissingPermission")
    private fun refreshPeers() {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!hasRequiredPermission()) return
        mgr.requestPeers(ch) { peerList ->
            val mapped = peerList.deviceList.map { dev ->
                WifiDirectPeerInfo(
                    deviceName = dev.deviceName?.ifBlank { dev.deviceAddress } ?: dev.deviceAddress,
                    deviceAddress = dev.deviceAddress,
                    primaryDeviceType = dev.primaryDeviceType ?: "",
                    status = dev.status
                )
            }.sortedByDescending { it.likelyPrinter }
            _peers.value = mapped
            _isDiscovering.value = false
            _statusMessage.value = if (mapped.isEmpty()) {
                "No nearby Wi-Fi Direct printers detected yet."
            } else {
                "Found ${mapped.size} Wi-Fi Direct peer(s)."
            }
        }
    }

    private fun inspectConnectionInfo() {
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.requestConnectionInfo(ch) { info ->
            val goIp = info?.groupOwnerAddress?.hostAddress
            if (info?.groupFormed == true && !goIp.isNullOrBlank()) {
                _connectedGroupOwnerIp.value = goIp
                _statusMessage.value = "Wi-Fi Direct active (Printer IP: $goIp). Probing capabilities…"
                probeGroupOwnerPrinter(goIp, lastConnectedPeer)
            }
        }
    }

    private fun probeGroupOwnerPrinter(goIp: String, peer: WifiDirectPeerInfo?) {
        scope.launch {
            val ports = linkedMapOf<PrinterProtocol, Int>()
            if (isPortOpen(goIp, 631)) ports[PrinterProtocol.WIFI_DIRECT] = 631
            if (isPortOpen(goIp, 9100)) ports[PrinterProtocol.RAW_9100] = 9100
            if (isPortOpen(goIp, 515)) ports[PrinterProtocol.LPD] = 515
            if (ports.isEmpty()) ports[PrinterProtocol.WIFI_DIRECT] = 631

            val rawName = peer?.deviceName ?: "Wi-Fi Direct Printer ($goIp)"
            val base = DiscoveredPrinter(
                id = "wfd_${peer?.deviceAddress ?: goIp}",
                displayName = rawName,
                manufacturer = ManufacturerNormalizer.detectManufacturer(rawName),
                model = rawName,
                host = goIp,
                protocolPorts = ports,
                wifiDirectDeviceAddress = peer?.deviceAddress,
                discoverySources = setOf(DiscoverySource.WIFI_DIRECT),
                isOnline = true,
                lastSeenMs = System.currentTimeMillis()
            )
            val caps = capabilityDetector.detectCapabilities(base)
            val finalPrinter = base.copy(
                displayName = caps.makeAndModel ?: rawName,
                manufacturer = ManufacturerNormalizer.detectManufacturer(caps.makeAndModel, rawName),
                model = caps.makeAndModel ?: rawName,
                capabilities = caps
            )
            _statusMessage.value = "Wi-Fi Direct printer ready: ${finalPrinter.effectiveName} ($goIp)"
            onPrinterConnected(finalPrinter)
        }
    }

    private fun isPortOpen(host: String, port: Int): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), 1800)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun ensureChannelAndReceiver() {
        val mgr = manager ?: return
        if (channel == null) {
            channel = mgr.initialize(context.applicationContext, Looper.getMainLooper(), null)
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.applicationContext.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.applicationContext.registerReceiver(p2pReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    fun release() {
        if (receiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(p2pReceiver) }
            receiverRegistered = false
        }
    }
}
