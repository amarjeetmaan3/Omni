package com.example.omniprint.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class RawMdnsPrinterAnnouncement(
    val serviceName: String,
    val host: String,
    val port: Int,
    val protocol: PrinterProtocol,
    val source: DiscoverySource,
    val resourcePath: String,
    val lpdQueue: String,
    val manufacturer: String,
    val model: String,
    val uuid: String?,
    val txtRecords: Map<String, String>,
    val isScannerService: Boolean = false,
    val scannerEndpointUrl: String? = null
)

/**
 * Discovers network printers & eSCL scanners via Android NsdManager (mDNS / DNS-SD) across
 * IPP (_ipp._tcp), IPPS (_ipps._tcp), RAW JetDirect (_pdl-datastream._tcp), LPD (_printer._tcp),
 * and eSCL AirScan (_uscan._tcp, _uscans._tcp).
 */
class MdnsPrinterDiscoverer(
    private val context: Context
) {
    private val serviceTypes = listOf(
        Triple("_ipps._tcp.", PrinterProtocol.IPPS, DiscoverySource.MDNS_IPPS),
        Triple("_ipp._tcp.", PrinterProtocol.IPP, DiscoverySource.MDNS_IPP),
        Triple("_pdl-datastream._tcp.", PrinterProtocol.RAW_9100, DiscoverySource.MDNS_PDL),
        Triple("_printer._tcp.", PrinterProtocol.LPD, DiscoverySource.MDNS_LPD),
        Triple("_uscans._tcp.", PrinterProtocol.IPPS, DiscoverySource.MDNS_IPPS),
        Triple("_uscan._tcp.", PrinterProtocol.IPP, DiscoverySource.MDNS_IPP)
    )

    fun discoverPrinters(): Flow<RawMdnsPrinterAnnouncement> = callbackFlow {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsdManager == null) {
            close()
            return@callbackFlow
        }

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = try {
            wifiManager?.createMulticastLock("omniprint_mdns_lock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            null
        }

        val resolveExecutor = Executors.newSingleThreadExecutor()
        val pendingResolves = ConcurrentLinkedQueue<Pair<NsdServiceInfo, Triple<String, PrinterProtocol, DiscoverySource>>>()
        val isResolving = AtomicBoolean(false)
        val activeDiscoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()
        val activeCallbacks = mutableListOf<Any>()

        fun emitResolved(info: NsdServiceInfo, serviceType: String, protocol: PrinterProtocol, source: DiscoverySource) {
            val hostAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                info.hostAddresses.firstOrNull { !it.isLoopbackAddress }?.hostAddress
            } else {
                @Suppress("DEPRECATION")
                info.host?.hostAddress
            } ?: return

            val isScan = serviceType.startsWith("_uscan")
            val port = info.port.takeIf { it > 0 } ?: protocol.defaultPort
            val txt = info.attributes.mapValues { (_, bytes) ->
                if (bytes == null) "" else String(bytes, StandardCharsets.UTF_8)
            }
            val rs = txt["rs"]?.trimStart('/')?.ifBlank { "eSCL" } ?: "eSCL"
            val scannerUrl = if (isScan) {
                val scheme = if (serviceType.contains("uscans")) "https" else "http"
                "$scheme://$hostAddress:$port/$rs"
            } else null
            val rp = txt["rp"]?.trimStart('/')?.ifBlank { "ipp/print" } ?: "ipp/print"
            val queue = txt["rp"]?.trimStart('/')?.ifBlank { "lp" } ?: "lp"
            val model = txt["ty"] ?: txt["usb_MDL"] ?: txt["product"]?.trim('(', ')') ?: info.serviceName
            val manufacturer = ManufacturerNormalizer.detectManufacturer(
                txt["usb_MFG"],
                txt["ty"],
                txt["product"],
                info.serviceName
            )
            val uuid = txt["UUID"] ?: txt["uuid"]

            trySend(
                RawMdnsPrinterAnnouncement(
                    serviceName = info.serviceName,
                    host = hostAddress,
                    port = port,
                    protocol = protocol,
                    source = source,
                    resourcePath = rp,
                    lpdQueue = queue,
                    manufacturer = manufacturer,
                    model = model,
                    uuid = uuid,
                    txtRecords = txt,
                    isScannerService = isScan,
                    scannerEndpointUrl = scannerUrl
                )
            )
        }

        fun drainLegacyResolveQueue() {
            if (!isResolving.compareAndSet(false, true)) return
            val next = pendingResolves.poll()
            if (next == null) {
                isResolving.set(false)
                return
            }
            val (serviceInfo, meta) = next
            val (serviceType, protocol, source) = meta
            try {
                @Suppress("DEPRECATION")
                nsdManager.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            isResolving.set(false)
                            drainLegacyResolveQueue()
                        }

                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            emitResolved(resolved, serviceType, protocol, source)
                            isResolving.set(false)
                            drainLegacyResolveQueue()
                        }
                    }
                )
            } catch (_: Exception) {
                isResolving.set(false)
                drainLegacyResolveQueue()
            }
        }

        for ((serviceType, protocol, source) in serviceTypes) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(type: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(type: String, errorCode: Int) {}
                override fun onDiscoveryStarted(type: String) {}
                override fun onDiscoveryStopped(type: String) {}
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        try {
                            val cb = object : NsdManager.ServiceInfoCallback {
                                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                                override fun onServiceUpdated(updated: NsdServiceInfo) {
                                    emitResolved(updated, serviceType, protocol, source)
                                }
                                override fun onServiceLost() {}
                                override fun onServiceInfoCallbackUnregistered() {}
                            }
                            activeCallbacks.add(cb)
                            nsdManager.registerServiceInfoCallback(serviceInfo, resolveExecutor, cb)
                        } catch (_: Exception) {
                        }
                    } else {
                        pendingResolves.offer(serviceInfo to Triple(serviceType, protocol, source))
                        drainLegacyResolveQueue()
                    }
                }
            }
            activeDiscoveryListeners.add(listener)
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Exception) {
            }
        }

        awaitClose {
            activeDiscoveryListeners.forEach { listener ->
                try {
                    nsdManager.stopServiceDiscovery(listener)
                } catch (_: Exception) {
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activeCallbacks.forEach { cb ->
                    try {
                        nsdManager.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
                    } catch (_: Exception) {
                    }
                }
            }
            resolveExecutor.shutdownNow()
            try {
                if (multicastLock?.isHeld == true) multicastLock.release()
            } catch (_: Exception) {
            }
        }
    }
}
