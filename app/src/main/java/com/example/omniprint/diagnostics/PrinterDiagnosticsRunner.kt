package com.example.omniprint.diagnostics

import android.content.Context
import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.cloud.CloudPrintManager
import com.example.omniprint.discovery.BluetoothPrinterManager
import com.example.omniprint.discovery.UsbPrinterDiscoverer
import com.example.omniprint.encoder.PrintEncoderRegistry
import com.example.omniprint.engine.UniversalPrintEngine
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiagnosticCheckItem
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.PrinterAlertSeverity
import com.example.omniprint.model.PrinterDiagnosticReport
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.security.CertificateInspection
import com.example.omniprint.security.CryptoHelper
import com.example.omniprint.security.TlsSecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.text.DateFormat
import java.util.Date

data class DiagnosticsExecutionResult(
    val report: PrinterDiagnosticReport,
    val untrustedCertificate: CertificateInspection? = null
)

/**
 * Runs real end-to-end network, TLS, protocol, capability, hardware-alert,
 * and PDL encoder diagnostics for a printer and generates an exportable report.
 */
class PrinterDiagnosticsRunner(
    private val context: Context,
    private val capabilityDetector: PrinterCapabilityDetector,
    private val encoderRegistry: PrintEncoderRegistry,
    private val usbDiscoverer: UsbPrinterDiscoverer,
    private val bluetoothManager: BluetoothPrinterManager
) {
    suspend fun runDiagnostics(printer: DiscoveredPrinter): DiagnosticsExecutionResult =
        withContext(Dispatchers.IO) {
            val checks = mutableListOf<DiagnosticCheckItem>()
            var untrustedCert: CertificateInspection? = null

            // 1. Connectivity / Hardware Interface Check
            when {
                printer.isCloudPrinter -> {
                    val hasToken = printer.cloudEndpointId?.let {
                        !CryptoHelper.loadSecretToken(context, CloudPrintManager.tokenKey(it)).isNullOrBlank()
                    } ?: false
                    checks.add(
                        DiagnosticCheckItem(
                            name = "Cloud Relay Credentials",
                            passed = hasToken,
                            detail = if (hasToken) "Encrypted Android KeyStore token present for ${printer.cloudEndpointUrl}" else "Missing authentication token",
                            recommendation = if (!hasToken) "Open Cloud tab and re-save your endpoint API token." else null
                        )
                    )
                }
                PrinterProtocol.USB in printer.protocolPorts -> {
                    val dev = printer.usbDeviceName
                    val hasPerm = dev != null && usbDiscoverer.hasPermission(dev)
                    checks.add(
                        DiagnosticCheckItem(
                            name = "USB Host Interface",
                            passed = printer.isOnline && hasPerm,
                            detail = when {
                                !printer.isOnline -> "USB printer is currently detached."
                                !hasPerm -> "USB device attached ($dev) but permission is not granted."
                                else -> "USB OTG attached with active permission ($dev)."
                            },
                            recommendation = if (!hasPerm) "Tap 'Grant USB Permission' on the printer card." else null
                        )
                    )
                }
                PrinterProtocol.BLUETOOTH in printer.protocolPorts -> {
                    val btReady = bluetoothManager.isBluetoothAvailable() &&
                        bluetoothManager.isBluetoothEnabled() &&
                        bluetoothManager.hasConnectPermission()
                    checks.add(
                        DiagnosticCheckItem(
                            name = "Bluetooth SPP Radio & Permission",
                            passed = btReady,
                            detail = when {
                                !bluetoothManager.isBluetoothAvailable() -> "Bluetooth adapter unavailable."
                                !bluetoothManager.isBluetoothEnabled() -> "Bluetooth is turned off."
                                !bluetoothManager.hasConnectPermission() -> "Missing BLUETOOTH_CONNECT permission."
                                else -> "Bluetooth ready (${printer.bluetoothAddress})."
                            },
                            recommendation = if (!btReady) "Enable Bluetooth and grant Bluetooth Connect permission." else null
                        )
                    )
                }
                else -> {
                    val portResults = printer.protocolPorts.entries.map { (proto, port) ->
                        val start = System.currentTimeMillis()
                        val open = isTcpPortReachable(printer.host, port, 2500)
                        val rtt = System.currentTimeMillis() - start
                        Triple(proto, port, open to rtt)
                    }
                    val anyOpen = portResults.any { it.third.first }
                    val detail = portResults.joinToString("; ") { (proto, port, res) ->
                        if (res.first) "${proto.displayName}:$port reachable (${res.second}ms)"
                        else "${proto.displayName}:$port unreachable"
                    }.ifBlank { "No network ports configured." }
                    checks.add(
                        DiagnosticCheckItem(
                            name = "Network Port Reachability",
                            passed = anyOpen,
                            detail = detail,
                            recommendation = if (!anyOpen) "Verify printer power, same Wi-Fi/subnet, and firewall ports (631/443/9100/515)." else null
                        )
                    )
                }
            }

            // 2. TLS Inspection for IPPS or Cloud HTTPS
            val tlsPort = printer.protocolPorts[PrinterProtocol.IPPS] ?: printer.protocolPorts[PrinterProtocol.CLOUD_HTTPS]
            if (tlsPort != null && printer.host.isNotBlank()) {
                val cert = TlsSecurityManager.inspectServerCertificate(printer.host, tlsPort)
                if (cert == null) {
                    checks.add(
                        DiagnosticCheckItem(
                            name = "TLS Handshake ($tlsPort)",
                            passed = false,
                            detail = "Could not complete TLS handshake with ${printer.host}:$tlsPort.",
                            recommendation = "Ensure IPPS/HTTPS is enabled on the printer or use IPP (port 631) on private LAN."
                        )
                    )
                } else {
                    val pinnedMatch = !printer.tlsTrustedSha256.isNullOrBlank() &&
                        TlsSecurityManager.normalizeFingerprint(printer.tlsTrustedSha256) ==
                        TlsSecurityManager.normalizeFingerprint(cert.sha256Fingerprint)
                    val trusted = (cert.trustedBySystemCa && cert.hostnameMatches) || pinnedMatch
                    if (!trusted) {
                        untrustedCert = cert
                    }
                    checks.add(
                        DiagnosticCheckItem(
                            name = "TLS Certificate & Hostname",
                            passed = trusted,
                            detail = buildString {
                                append("SHA-256: ${cert.sha256Fingerprint.take(23)}… | ")
                                when {
                                    cert.trustedBySystemCa && cert.hostnameMatches -> append("Trusted by Android system CAs")
                                    pinnedMatch -> append("Explicitly pinned by user")
                                    !cert.trustedBySystemCa -> append("Self-signed / untrusted issuer (${cert.issuerDn})")
                                    else -> append("Hostname mismatch (${cert.subjectDn})")
                                }
                            },
                            recommendation = if (!trusted) "If this is your trusted local printer, tap 'Trust Self-Signed Cert' below." else null
                        )
                    )
                }
            }

            // 3. Live Capability Verification
            val freshCaps = capabilityDetector.detectCapabilities(printer)
            val capsOk = freshCaps.verificationState == CapabilityVerificationState.VERIFIED ||
                (freshCaps.verificationState == CapabilityVerificationState.PARTIAL && freshCaps.supportedLanguages.isNotEmpty())
            checks.add(
                DiagnosticCheckItem(
                    name = "Capability & Format Negotiation",
                    passed = capsOk,
                    detail = if (capsOk) {
                        "Verified via ${freshCaps.verificationMethod?.label}: ${freshCaps.supportedLanguages.joinToString { it.displayName }}"
                    } else {
                        freshCaps.diagnosticNotes.lastOrNull() ?: "Printer returned no supported PDL formats."
                    },
                    recommendation = if (!capsOk) "Check IPP/PJL settings on printer web console." else null
                )
            )

            // 4. Universal Engine Execution Plan Check
            val availableProtocols = printer.protocolPorts.keys
            val plan = UniversalPrintEngine.planExecutionFor(
                printer = printer.copy(capabilities = freshCaps),
                encoderRegistry = encoderRegistry,
                availableProtocols = availableProtocols
            )
            checks.add(
                DiagnosticCheckItem(
                    name = "Universal Print Path",
                    passed = plan != null,
                    detail = plan?.reason ?: "No compatible transport + registered PDL encoder matched.",
                    recommendation = if (plan == null) "Verify printer supports PDF, PWG Raster, URF, PCLm, PCL XL, PostScript, PCL 5, ESC/P, ESC/POS, or ZPL." else null
                )
            )

            // 5. Hardware Alerts & Consumables Health
            val errorAlerts = freshCaps.alerts.filter { it.severity == PrinterAlertSeverity.ERROR }
            checks.add(
                DiagnosticCheckItem(
                    name = "Hardware & Media Status",
                    passed = errorAlerts.isEmpty(),
                    detail = if (freshCaps.alerts.isEmpty()) {
                        "State: ${freshCaps.printerState ?: "Ready"} — No active hardware errors reported."
                    } else {
                        freshCaps.alerts.joinToString(" • ") { "${it.title}: ${it.detail}" }
                    },
                    recommendation = errorAlerts.firstOrNull()?.detail
                )
            )

            val healthy = checks.all { it.passed }
            val timestampStr = DateFormat.getDateTimeInstance().format(Date())
            val summaryText = buildString {
                appendLine("=== OmniPrint Diagnostic Report ===")
                appendLine("Generated: $timestampStr")
                appendLine("Printer: ${printer.effectiveName}")
                appendLine("Manufacturer / Model: ${printer.manufacturer} / ${freshCaps.makeAndModel ?: printer.model}")
                appendLine("Category: ${freshCaps.category.label}")
                appendLine("Endpoint: ${printer.primaryAddressLabel()}")
                appendLine("Overall Health: ${if (healthy) "HEALTHY" else "ATTENTION REQUIRED"}")
                appendLine()
                checks.forEach { c ->
                    appendLine("[${if (c.passed) "PASS" else "FAIL"}] ${c.name}")
                    appendLine("  Detail: ${c.detail}")
                    if (!c.recommendation.isNullOrBlank()) {
                        appendLine("  Action: ${c.recommendation}")
                    }
                }
                if (freshCaps.supplyLevels.isNotEmpty()) {
                    appendLine()
                    appendLine("Consumables:")
                    freshCaps.supplyLevels.forEach { s ->
                        val lvl = if (s.isKnown) "${s.levelPercent}%" else "Unknown"
                        appendLine("  - ${s.name} (${s.type}): $lvl")
                    }
                }
                if (freshCaps.diagnosticNotes.isNotEmpty()) {
                    appendLine()
                    appendLine("Protocol Trace:")
                    freshCaps.diagnosticNotes.forEach { appendLine("  * $it") }
                }
            }

            DiagnosticsExecutionResult(
                report = PrinterDiagnosticReport(
                    printerId = printer.id,
                    printerName = printer.effectiveName,
                    overallHealthy = healthy,
                    checks = checks,
                    summaryText = summaryText
                ),
                untrustedCertificate = untrustedCert
            )
        }

    private fun isTcpPortReachable(host: String, port: Int, timeoutMs: Int): Boolean {
        if (host.isBlank() || port <= 0) return false
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }
}
