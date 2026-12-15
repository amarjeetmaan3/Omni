package com.example.omniprint.discovery

import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

sealed class ManualProbeResult {
    data class Success(val printer: DiscoveredPrinter) : ManualProbeResult()
    data class Failure(val message: String) : ManualProbeResult()
}

/**
 * Actively probes a manually entered IP address or hostname for standard office printing protocols
 * (IPPS 443/631, IPP 631, RAW JetDirect 9100, LPD 515) and queries real printer capabilities.
 */
class ManualPrinterProbe(
    private val capabilityDetector: PrinterCapabilityDetector
) {
    suspend fun probePrinter(
        hostInput: String,
        customPort: Int? = null,
        resourcePath: String = "ipp/print",
        lpdQueue: String = "lp"
    ): ManualProbeResult = withContext(Dispatchers.IO) {
        val host = hostInput.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("ipp://")
            .removePrefix("ipps://")
            .removePrefix("socket://")
            .removePrefix("lpd://")
            .substringBefore("/")
            .substringBefore(":")
            .trim()

        if (host.isBlank()) {
            return@withContext ManualProbeResult.Failure("Please enter a valid IP address or hostname.")
        }

        val detectedPorts = linkedMapOf<PrinterProtocol, Int>()

        if (customPort != null && customPort in 1..65535) {
            if (!isTcpPortOpen(host, customPort, 2500)) {
                return@withContext ManualProbeResult.Failure("Could not connect to $host:$customPort. Check printer power and network.")
            }
            when (customPort) {
                443 -> detectedPorts[PrinterProtocol.IPPS] = 443
                631 -> {
                    detectedPorts[PrinterProtocol.IPP] = 631
                    detectedPorts[PrinterProtocol.IPPS] = 631
                }
                515 -> detectedPorts[PrinterProtocol.LPD] = 515
                else -> detectedPorts[PrinterProtocol.RAW_9100] = customPort
            }
        } else {
            if (isTcpPortOpen(host, 631, 1800)) {
                detectedPorts[PrinterProtocol.IPP] = 631
            }
            if (isTcpPortOpen(host, 443, 1800)) {
                detectedPorts[PrinterProtocol.IPPS] = 443
            }
            if (isTcpPortOpen(host, 9100, 1800)) {
                detectedPorts[PrinterProtocol.RAW_9100] = 9100
            }
            if (isTcpPortOpen(host, 515, 1800)) {
                detectedPorts[PrinterProtocol.LPD] = 515
            }
        }

        if (detectedPorts.isEmpty()) {
            return@withContext ManualProbeResult.Failure(
                "No standard print ports (631 IPP, 443 IPPS, 9100 RAW, 515 LPD) responded at $host."
            )
        }

        val cleanPath = resourcePath.trim().trimStart('/').ifBlank { "ipp/print" }
        val cleanQueue = lpdQueue.trim().ifBlank { "lp" }
        val preliminary = DiscoveredPrinter(
            id = "manual_${host.lowercase()}",
            displayName = "Printer ($host)",
            manufacturer = "Network Printer",
            model = host,
            host = host,
            protocolPorts = detectedPorts,
            resourcePath = cleanPath,
            lpdQueue = cleanQueue,
            discoverySources = setOf(DiscoverySource.MANUAL),
            isManual = true,
            isOnline = true,
            lastSeenMs = System.currentTimeMillis()
        )

        val verifiedCaps = capabilityDetector.detectCapabilities(preliminary)
        val detectedModel = verifiedCaps.makeAndModel?.takeIf { it.isNotBlank() } ?: host
        val detectedBrand = ManufacturerNormalizer.detectManufacturer(verifiedCaps.makeAndModel, verifiedCaps.deviceIdRaw)
        val finalName = if (verifiedCaps.makeAndModel != null) verifiedCaps.makeAndModel else "Office Printer ($host)"

        ManualProbeResult.Success(
            preliminary.copy(
                displayName = finalName,
                manufacturer = detectedBrand,
                model = detectedModel,
                capabilities = verifiedCaps
            )
        )
    }

    private fun isTcpPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}
