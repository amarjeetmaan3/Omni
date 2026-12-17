package com.example.omniprint.model

import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File

enum class PrinterProtocol(
    val displayName: String,
    val defaultPort: Int,
    val preferenceRank: Int
) {
    IPPS("IPPS (TLS)", 443, 1),
    IPP("IPP / Mopria", 631, 2),
    USB("USB Direct", 0, 3),
    WIFI_DIRECT("Wi-Fi Direct", 631, 4),
    RAW_9100("RAW TCP 9100", 9100, 5),
    LPD("LPD / LPR", 515, 6),
    BLUETOOTH("Bluetooth SPP", 0, 7),
    CLOUD_HTTPS("Cloud HTTPS Relay", 443, 8)
}

enum class PrinterLanguage(
    val displayName: String,
    val primaryMimeType: String,
    val acceptedMimeTypes: Set<String>,
    val preferenceRank: Int
) {
    PDF(
        displayName = "PDF Direct",
        primaryMimeType = "application/pdf",
        acceptedMimeTypes = setOf("application/pdf", "application/x-pdf"),
        preferenceRank = 1
    ),
    PWG_RASTER(
        displayName = "PWG Raster",
        primaryMimeType = "image/pwg-raster",
        acceptedMimeTypes = setOf("image/pwg-raster"),
        preferenceRank = 2
    ),
    APPLE_URF(
        displayName = "Apple URF",
        primaryMimeType = "image/urf",
        acceptedMimeTypes = setOf("image/urf"),
        preferenceRank = 3
    ),
    PCLM(
        displayName = "PCLm",
        primaryMimeType = "application/PCLm",
        acceptedMimeTypes = setOf("application/pclm", "application/PCLm"),
        preferenceRank = 4
    ),
    PCL_XL(
        displayName = "PCL XL / PCL 6",
        primaryMimeType = "application/vnd.hp-PCLXL",
        acceptedMimeTypes = setOf(
            "application/vnd.hp-pclxl",
            "application/vnd.hp-PCLXL",
            "application/pclxl",
            "application/vnd.hp-pcl6"
        ),
        preferenceRank = 5
    ),
    POSTSCRIPT(
        displayName = "PostScript",
        primaryMimeType = "application/postscript",
        acceptedMimeTypes = setOf("application/postscript", "application/ps"),
        preferenceRank = 6
    ),
    PCL_5(
        displayName = "PCL 5 / 5e / 5c",
        primaryMimeType = "application/vnd.hp-PCL",
        acceptedMimeTypes = setOf(
            "application/vnd.hp-pcl",
            "application/vnd.hp-PCL",
            "application/pcl"
        ),
        preferenceRank = 7
    ),
    ESC_P(
        displayName = "Epson ESC/P",
        primaryMimeType = "application/vnd.epson.escp",
        acceptedMimeTypes = setOf(
            "application/vnd.epson.escp",
            "application/vnd.epson.escpr",
            "application/x-escp"
        ),
        preferenceRank = 8
    ),
    ESC_POS(
        displayName = "Thermal ESC/POS",
        primaryMimeType = "application/vnd.escpos",
        acceptedMimeTypes = setOf(
            "application/vnd.escpos",
            "application/x-escpos"
        ),
        preferenceRank = 9
    ),
    ZPL(
        displayName = "Zebra ZPL",
        primaryMimeType = "application/zpl",
        acceptedMimeTypes = setOf(
            "application/zpl",
            "application/x-zpl"
        ),
        preferenceRank = 10
    );

    companion object {
        fun fromMimeType(mime: String): PrinterLanguage? {
            val normalized = mime.trim().lowercase()
            return entries.firstOrNull { lang ->
                lang.acceptedMimeTypes.any { it.lowercase() == normalized }
            }
        }

        fun fromCommandSetToken(token: String): PrinterLanguage? {
            val upper = token.trim().uppercase()
            return when {
                upper == "PDF" || upper.startsWith("PDF") -> PDF
                upper.contains("PWG") -> PWG_RASTER
                upper.contains("URF") -> APPLE_URF
                upper.contains("PCLM") -> PCLM
                upper.contains("PCLXL") || upper.contains("PCL6") || upper.contains("PCL 6") || upper.contains("PCL-XL") -> PCL_XL
                upper == "PS" || upper.startsWith("PS ") || upper.contains("POSTSCRIPT") || upper.contains("BR-SCRIPT") || upper.contains("KPDL") -> POSTSCRIPT
                upper.contains("PCL5") || upper.contains("PCL 5") || upper == "PCL" || upper == "PJL,PCL" -> PCL_5
                upper.contains("ESCPOS") || upper.contains("ESC/POS") -> ESC_POS
                upper.contains("ESC/P") || upper.contains("ESCP") || upper.contains("ESCPL") || upper.contains("ESCPR") -> ESC_P
                upper.contains("ZPL") || upper.contains("ZEBRA") -> ZPL
                else -> null
            }
        }
    }
}

enum class PrinterCategory(val label: String) {
    OFFICE_LASER("Office Laser"),
    INKJET("Inkjet"),
    MULTIFUNCTION("Multifunction (MFP)"),
    THERMAL("Thermal / Receipt"),
    PHOTO("Photo Printer"),
    CLOUD("Cloud Printer"),
    UNKNOWN("General Printer")
}

enum class DiscoverySource(val label: String) {
    MDNS_IPPS("mDNS IPPS"),
    MDNS_IPP("mDNS IPP"),
    MDNS_PDL("mDNS RAW 9100"),
    MDNS_LPD("mDNS LPD"),
    USB("USB Host"),
    MANUAL("Manual IP"),
    WIFI_DIRECT("Wi-Fi Direct"),
    BLUETOOTH("Bluetooth"),
    NFC("NFC Pairing"),
    CLOUD("Cloud Gateway")
}

enum class CapabilityVerificationState(val label: String) {
    UNVERIFIED("Unverified"),
    QUERYING("Querying…"),
    VERIFIED("Verified"),
    PARTIAL("Partial"),
    FAILED("Verification Failed")
}

enum class CapabilityVerificationMethod(val label: String) {
    IPP_GET_PRINTER_ATTRIBUTES("IPP Get-Printer-Attributes"),
    IEEE_1284_USB("USB IEEE 1284 Device ID"),
    PJL_INFO_QUERY("PJL INFO ID / CONFIG"),
    MDNS_TXT_RECORDS("mDNS DNS-SD TXT Records"),
    BLUETOOTH_SDP("Bluetooth SDP / Device Query"),
    CLOUD_GATEWAY_API("Cloud Gateway Capabilities"),
    PORT_PROBE_ONLY("TCP Port Probe")
}

data class PaperSizeSpec(
    val pwgName: String,
    val displayName: String,
    val widthMils: Int,
    val heightMils: Int,
    val pcl5Code: Int = 26,
    val pclXlMediaSize: Int = 2
) {
    val widthPoints: Double get() = widthMils * 72.0 / 1000.0
    val heightPoints: Double get() = heightMils * 72.0 / 1000.0

    fun pixelWidth(dpi: Int, orientation: PageOrientation): Int {
        val mils = if (orientation == PageOrientation.LANDSCAPE) heightMils else widthMils
        return ((mils.toLong() * dpi) / 1000L).toInt().coerceAtLeast(64)
    }

    fun pixelHeight(dpi: Int, orientation: PageOrientation): Int {
        val mils = if (orientation == PageOrientation.LANDSCAPE) widthMils else heightMils
        return ((mils.toLong() * dpi) / 1000L).toInt().coerceAtLeast(64)
    }

    companion object {
        val A4 = PaperSizeSpec("iso_a4_210x297mm", "A4 (210 × 297 mm)", 8268, 11693, pcl5Code = 26, pclXlMediaSize = 2)
        val LETTER = PaperSizeSpec("na_letter_8.5x11in", "Letter (8.5 × 11 in)", 8500, 11000, pcl5Code = 2, pclXlMediaSize = 0)
        val LEGAL = PaperSizeSpec("na_legal_8.5x14in", "Legal (8.5 × 14 in)", 8500, 14000, pcl5Code = 3, pclXlMediaSize = 1)
        val A3 = PaperSizeSpec("iso_a3_297x420mm", "A3 (297 × 420 mm)", 11693, 16535, pcl5Code = 27, pclXlMediaSize = 5)
        val A5 = PaperSizeSpec("iso_a5_148x210mm", "A5 (148 × 210 mm)", 5827, 8268, pcl5Code = 25, pclXlMediaSize = 16)
        val EXECUTIVE = PaperSizeSpec("na_executive_7.25x10.5in", "Executive", 7250, 10500, pcl5Code = 1, pclXlMediaSize = 3)
        val B5 = PaperSizeSpec("jis_b5_182x257mm", "JIS B5", 7165, 10118, pcl5Code = 45, pclXlMediaSize = 13)
        val PHOTO_4X6 = PaperSizeSpec("na_index-4x6_4x6in", "4 × 6 in Photo", 4000, 6000, pcl5Code = 74, pclXlMediaSize = 0)
        val PHOTO_5X7 = PaperSizeSpec("na_5x7_5x7in", "5 × 7 in Photo", 5000, 7000, pcl5Code = 75, pclXlMediaSize = 0)
        val PHOTO_8X10 = PaperSizeSpec("na_govt-letter_8x10in", "8 × 10 in Photo", 8000, 10000, pcl5Code = 76, pclXlMediaSize = 0)
        val ENVELOPE_10 = PaperSizeSpec("na_number-10_4.125x9.5in", "#10 Envelope", 4125, 9500, pcl5Code = 81, pclXlMediaSize = 6)
        val THERMAL_80MM = PaperSizeSpec("roll_80x297mm", "80mm Thermal Roll", 3150, 11693, pcl5Code = 26, pclXlMediaSize = 2)
        val THERMAL_58MM = PaperSizeSpec("roll_58x297mm", "58mm Thermal Roll", 2283, 11693, pcl5Code = 26, pclXlMediaSize = 2)

        val STANDARD_SIZES = listOf(A4, LETTER, LEGAL, A3, A5, EXECUTIVE, B5, PHOTO_4X6, PHOTO_5X7, PHOTO_8X10, ENVELOPE_10)
        val PHOTO_SIZES = listOf(PHOTO_4X6, PHOTO_5X7, PHOTO_8X10, A4, LETTER)

        fun customMm(widthMm: Float, heightMm: Float): PaperSizeSpec {
            val w = widthMm.coerceIn(30f, 450f)
            val h = heightMm.coerceIn(30f, 650f)
            val wMils = (w / 25.4f * 1000f).toInt()
            val hMils = (h / 25.4f * 1000f).toInt()
            return PaperSizeSpec(
                pwgName = "custom_${w.toInt()}x${h.toInt()}mm",
                displayName = "Custom (${w.toInt()} × ${h.toInt()} mm)",
                widthMils = wMils,
                heightMils = hMils
            )
        }

        fun fromPwgKeyword(keyword: String): PaperSizeSpec? {
            val k = keyword.trim().lowercase()
            return when {
                k.contains("iso_a4") || k == "a4" -> A4
                k.contains("na_letter") || k == "letter" -> LETTER
                k.contains("na_legal") || k == "legal" -> LEGAL
                k.contains("iso_a3") || k == "a3" -> A3
                k.contains("iso_a5") || k == "a5" -> A5
                k.contains("executive") -> EXECUTIVE
                k.contains("b5") -> B5
                k.contains("4x6") -> PHOTO_4X6
                k.contains("5x7") -> PHOTO_5X7
                k.contains("8x10") -> PHOTO_8X10
                k.contains("number-10") || k.contains("env10") -> ENVELOPE_10
                k.contains("80x") -> THERMAL_80MM
                k.contains("58x") -> THERMAL_58MM
                else -> parseCustomPwgDimensions(k)
            }
        }

        private fun parseCustomPwgDimensions(keyword: String): PaperSizeSpec? {
            val mmMatch = Regex("""(\d+(?:\.\d+)?)x(\d+(?:\.\d+)?)mm""").find(keyword)
            if (mmMatch != null) {
                val wMm = mmMatch.groupValues[1].toDoubleOrNull() ?: return null
                val hMm = mmMatch.groupValues[2].toDoubleOrNull() ?: return null
                val wMils = (wMm / 25.4 * 1000.0).toInt()
                val hMils = (hMm / 25.4 * 1000.0).toInt()
                if (wMils in 1100..25000 && hMils in 1100..35000) {
                    val label = keyword.substringBefore('_').uppercase() + " (${wMm.toInt()}×${hMm.toInt()} mm)"
                    return PaperSizeSpec(keyword, label, wMils, hMils)
                }
            }
            val inMatch = Regex("""(\d+(?:\.\d+)?)x(\d+(?:\.\d+)?)in""").find(keyword)
            if (inMatch != null) {
                val wIn = inMatch.groupValues[1].toDoubleOrNull() ?: return null
                val hIn = inMatch.groupValues[2].toDoubleOrNull() ?: return null
                val wMils = (wIn * 1000.0).toInt()
                val hMils = (hIn * 1000.0).toInt()
                if (wMils in 1100..25000 && hMils in 1100..35000) {
                    return PaperSizeSpec(keyword, "${wIn}×${hIn} in", wMils, hMils)
                }
            }
            return null
        }
    }
}

data class PrintResolutionSpec(
    val horizontalDpi: Int,
    val verticalDpi: Int,
    val label: String = "${horizontalDpi} × ${verticalDpi} DPI"
) {
    val effectiveDpi: Int get() = minOf(horizontalDpi, verticalDpi)

    companion object {
        val DPI_203 = PrintResolutionSpec(203, 203, "203 DPI (Thermal)")
        val DPI_300 = PrintResolutionSpec(300, 300, "300 DPI (Standard)")
        val DPI_600 = PrintResolutionSpec(600, 600, "600 DPI (High)")
        val DPI_150 = PrintResolutionSpec(150, 150, "150 DPI (Draft)")
        val DPI_1200 = PrintResolutionSpec(1200, 1200, "1200 DPI (Ultra)")
    }
}

enum class PageOrientation(val label: String, val ippValue: Int) {
    PORTRAIT("Portrait", 3),
    LANDSCAPE("Landscape", 4)
}

enum class PrintColorMode(val label: String, val ippKeyword: String) {
    COLOR("Color", "color"),
    MONOCHROME("Monochrome", "monochrome")
}

enum class DuplexMode(val label: String, val ippKeyword: String) {
    NONE("Single-Sided", "one-sided"),
    LONG_EDGE("Duplex (Long Edge)", "two-sided-long-edge"),
    SHORT_EDGE("Duplex (Short Edge)", "two-sided-short-edge")
}

enum class PrintQuality(val label: String, val ippValue: Int) {
    DRAFT("Draft", 3),
    NORMAL("Normal", 4),
    HIGH("High", 5)
}

enum class PrinterAlertSeverity { INFO, WARNING, ERROR }

data class PrinterAlert(
    val code: String,
    val severity: PrinterAlertSeverity,
    val title: String,
    val detail: String
)

data class PrinterSupplyLevel(
    val name: String,
    val type: String,
    val colorHex: String?,
    val levelPercent: Int, // 0..100, or -1 if unknown/unreported
    val lowThreshold: Int = 15,
    val highLevel: Int = 100
) {
    val isKnown: Boolean get() = levelPercent in 0..100
    val isLow: Boolean get() = isKnown && levelPercent <= lowThreshold
}

data class PrinterCapabilities(
    val verificationState: CapabilityVerificationState = CapabilityVerificationState.UNVERIFIED,
    val verificationMethod: CapabilityVerificationMethod? = null,
    val category: PrinterCategory = PrinterCategory.UNKNOWN,
    val supportedLanguages: Set<PrinterLanguage> = emptySet(),
    val supportedMimeTypes: Set<String> = emptySet(),
    val paperSizes: List<PaperSizeSpec> = emptyList(),
    val defaultPaperSize: PaperSizeSpec? = null,
    val mediaSourcesSupported: List<String> = emptyList(),
    val mediaTypesSupported: List<String> = emptyList(),
    val borderlessSupported: Boolean = false,
    val resolutions: List<PrintResolutionSpec> = emptyList(),
    val defaultResolution: PrintResolutionSpec? = null,
    val supportsColor: Boolean = false,
    val supportsMonochrome: Boolean = true,
    val supportsDuplexLongEdge: Boolean = false,
    val supportsDuplexShortEdge: Boolean = false,
    val maxCopies: Int = 1,
    val supportedQualities: List<PrintQuality> = listOf(PrintQuality.NORMAL),
    val makeAndModel: String? = null,
    val printerState: String? = null,
    val printerStateReasons: List<String> = emptyList(),
    val alerts: List<PrinterAlert> = emptyList(),
    val supplyLevels: List<PrinterSupplyLevel> = emptyList(),
    val deviceIdRaw: String? = null,
    val mopriaCertified: Boolean = false,
    val verifiedAtEpochMs: Long = 0L,
    val diagnosticNotes: List<String> = emptyList()
) {
    val supportsDuplex: Boolean get() = supportsDuplexLongEdge || supportsDuplexShortEdge

    fun availableColorModes(): List<PrintColorMode> = buildList {
        if (supportsColor) add(PrintColorMode.COLOR)
        if (supportsMonochrome || !supportsColor) add(PrintColorMode.MONOCHROME)
    }

    fun availableDuplexModes(): List<DuplexMode> = buildList {
        add(DuplexMode.NONE)
        if (supportsDuplexLongEdge) add(DuplexMode.LONG_EDGE)
        if (supportsDuplexShortEdge) add(DuplexMode.SHORT_EDGE)
    }
}

data class DiscoveredPrinter(
    val id: String,
    val displayName: String,
    val customAlias: String? = null,
    val manufacturer: String,
    val model: String,
    val host: String,
    val protocolPorts: Map<PrinterProtocol, Int> = emptyMap(),
    val resourcePath: String = "ipp/print",
    val lpdQueue: String = "lp",
    val usbDeviceName: String? = null,
    val usbVendorId: Int? = null,
    val usbProductId: Int? = null,
    val bluetoothAddress: String? = null,
    val wifiDirectDeviceAddress: String? = null,
    val cloudEndpointUrl: String? = null,
    val cloudRemotePrinterId: String? = null,
    val cloudEndpointId: String? = null,
    val tlsTrustedSha256: String? = null,
    val supportsScanning: Boolean = false,
    val scannerEndpointUrl: String? = null,
    val discoverySources: Set<DiscoverySource> = emptySet(),
    val txtRecords: Map<String, String> = emptyMap(),
    val capabilities: PrinterCapabilities = PrinterCapabilities(),
    val isPreferred: Boolean = false,
    val isManual: Boolean = false,
    val isOnline: Boolean = true,
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val supportedProtocols: Set<PrinterProtocol> get() = protocolPorts.keys
    val effectiveName: String get() = customAlias?.takeIf { it.isNotBlank() } ?: displayName
    val isCloudPrinter: Boolean get() = PrinterProtocol.CLOUD_HTTPS in protocolPorts || !cloudEndpointUrl.isNullOrBlank()

    fun primaryAddressLabel(): String = when {
        isCloudPrinter -> cloudEndpointUrl ?: "cloud://$host"
        usbDeviceName != null && host.isBlank() -> "USB • $usbDeviceName"
        !bluetoothAddress.isNullOrBlank() && host.isBlank() -> "BT • $bluetoothAddress"
        !wifiDirectDeviceAddress.isNullOrBlank() && host.isBlank() -> "Wi-Fi Direct • $wifiDirectDeviceAddress"
        protocolPorts.containsKey(PrinterProtocol.IPPS) -> "ipps://$host:${protocolPorts[PrinterProtocol.IPPS]}/$resourcePath"
        protocolPorts.containsKey(PrinterProtocol.WIFI_DIRECT) -> "wifi-p2p://$host:${protocolPorts[PrinterProtocol.WIFI_DIRECT]}/$resourcePath"
        protocolPorts.containsKey(PrinterProtocol.IPP) -> "ipp://$host:${protocolPorts[PrinterProtocol.IPP]}/$resourcePath"
        protocolPorts.containsKey(PrinterProtocol.RAW_9100) -> "socket://$host:${protocolPorts[PrinterProtocol.RAW_9100]}"
        protocolPorts.containsKey(PrinterProtocol.LPD) -> "lpd://$host:${protocolPorts[PrinterProtocol.LPD]}/$lpdQueue"
        else -> host
    }
}

data class PrintJobConfig(
    val paperSize: PaperSizeSpec = PaperSizeSpec.A4,
    val customWidthMm: Float? = null,
    val customHeightMm: Float? = null,
    val paperTray: String? = null,
    val paperType: String? = null,
    val orientation: PageOrientation = PageOrientation.PORTRAIT,
    val colorMode: PrintColorMode = PrintColorMode.MONOCHROME,
    val duplexMode: DuplexMode = DuplexMode.NONE,
    val resolution: PrintResolutionSpec = PrintResolutionSpec.DPI_300,
    val quality: PrintQuality = PrintQuality.NORMAL,
    val copies: Int = 1,
    val pageRangeInput: String = "",
    val scalingMode: PageScalingMode = PageScalingMode.FIT_TO_PAGE,
    val customScalePercent: Int = 100,
    val layoutMode: PrintLayoutMode = PrintLayoutMode.STANDARD,
    val borderless: Boolean = false,
    val photoConfig: PhotoPrintConfig = PhotoPrintConfig(),
    val idCardConfig: IdCardPrintConfig = IdCardPrintConfig(),
    val bookletConfig: BookletPrintConfig = BookletPrintConfig(),
    val watermark: WatermarkConfig = WatermarkConfig()
) {
    val effectivePaperSize: PaperSizeSpec
        get() = if (customWidthMm != null && customHeightMm != null) {
            PaperSizeSpec.customMm(customWidthMm, customHeightMm)
        } else {
            paperSize
        }

    val requiresLayoutRasterization: Boolean
        get() = watermark.isActive ||
            layoutMode != PrintLayoutMode.STANDARD ||
            scalingMode != PageScalingMode.FIT_TO_PAGE ||
            borderless ||
            customWidthMm != null
}

enum class PrintJobOrigin(val label: String) {
    STANDALONE_APP("Standalone App"),
    SYSTEM_PRINT_SERVICE("System Print Service"),
    SHARED_NETWORK_CLIENT("Shared LAN Client"),
    CLOUD_RELAY("Cloud Print")
}

enum class PrintJobStatus(val label: String, val isTerminal: Boolean) {
    QUEUED("Queued", false),
    PAUSED("Paused", false),
    DETECTING_CAPABILITIES("Verifying Printer", false),
    ENCODING("Encoding Document", false),
    SENDING("Transmitting", false),
    COMPLETED("Completed", true),
    CANCELLED("Cancelled", true),
    FAILED("Failed", true)
}

data class PrintJobRecord(
    val id: String,
    val documentName: String,
    val printerId: String,
    val printerName: String,
    val origin: PrintJobOrigin,
    val status: PrintJobStatus,
    val selectedProtocol: PrinterProtocol? = null,
    val selectedLanguage: PrinterLanguage? = null,
    val remoteJobId: Int? = null,
    val remoteJobState: String? = null,
    val totalPages: Int = 0,
    val copies: Int = 1,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val retryCount: Int = 0,
    val priority: Int = 0,
    val isPaused: Boolean = false,
    val savedDocPath: String? = null,
    val savedDocType: String? = null,
    val savedConfigSerialized: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

sealed class PrintDocumentSource {
    abstract val displayName: String

    data class PdfUri(
        val uri: Uri,
        override val displayName: String
    ) : PrintDocumentSource()

    data class ImageUri(
        val uri: Uri,
        override val displayName: String
    ) : PrintDocumentSource()

    data class OfficeUri(
        val uri: Uri,
        override val displayName: String,
        val extension: String
    ) : PrintDocumentSource()

    data class IdCardPair(
        val frontUri: Uri,
        val backUri: Uri?,
        override val displayName: String = "ID Card Sheet.pdf"
    ) : PrintDocumentSource()

    data class LocalFile(
        val file: File,
        val isPdf: Boolean,
        override val displayName: String
    ) : PrintDocumentSource()

    data class PdfFileDescriptor(
        val pfd: ParcelFileDescriptor,
        override val displayName: String
    ) : PrintDocumentSource()

    data class CalibrationTestSheet(
        val printerLabel: String,
        val protocolSummary: String,
        val languageSummary: String,
        override val displayName: String = "OmniPrint Calibration Sheet.pdf"
    ) : PrintDocumentSource()
}

data class ExecutionPlan(
    val protocol: PrinterProtocol,
    val language: PrinterLanguage,
    val mimeType: String,
    val conversionRequired: Boolean,
    val reason: String
)

sealed class PrintError(val userMessage: String, val technicalDetail: String = "") : Exception(userMessage) {
    class ConnectionFailed(host: String, detail: String) :
        PrintError("Could not connect to printer at $host.", detail)

    class CapabilitiesUnavailable(printerName: String, detail: String) :
        PrintError("Could not verify real capabilities for $printerName.", detail)

    class UnsupportedFormat(printerName: String, detectedFormats: String) :
        PrintError(
            "No compatible printer language is supported by $printerName ($detectedFormats).",
            detectedFormats
        )

    class ProtocolNegotiationFailed(printerName: String, detail: String) :
        PrintError("No working print protocol found for $printerName.", detail)

    class TransportInterrupted(protocol: PrinterProtocol, detail: String) :
        PrintError("Print stream interrupted over ${protocol.displayName}.", detail)

    class UsbPermissionDenied(deviceName: String) :
        PrintError("USB host permission was denied for $deviceName.")

    class DocumentReadError(detail: String) :
        PrintError("Unable to read or render the selected document.", detail)

    class PrinterRejectedJob(statusCode: String, detail: String) :
        PrintError("Printer rejected the job ($statusCode).", detail)

    class TlsUntrustedCertificate(
        val host: String,
        val port: Int,
        val sha256Fingerprint: String,
        val subjectDn: String,
        val issuerDn: String
    ) : PrintError(
        "TLS certificate for $host:$port is not trusted by system CAs (SHA-256: ${sha256Fingerprint.take(19)}…).",
        "Subject=$subjectDn, Issuer=$issuerDn, SHA256=$sha256Fingerprint"
    )

    class Cancelled : PrintError("Print job was cancelled.")
}

object PageRangeParser {
    fun parseZeroBased(input: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            return (0 until totalPages).toList()
        }
        val result = linkedSetOf<Int>()
        val segments = trimmed.split(",")
        for (segment in segments) {
            val part = segment.trim()
            if (part.isEmpty()) continue
            if (part.contains("-")) {
                val bounds = part.split("-")
                require(bounds.size == 2) { "Invalid page range: $part" }
                val start = bounds[0].trim().toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid page number in $part")
                val end = bounds[1].trim().toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid page number in $part")
                require(start in 1..totalPages && end in 1..totalPages && start <= end) {
                    "Page range $part out of bounds (1..$totalPages)"
                }
                for (p in start..end) result.add(p - 1)
            } else {
                val page = part.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid page number: $part")
                require(page in 1..totalPages) {
                    "Page $page out of bounds (1..$totalPages)"
                }
                result.add(page - 1)
            }
        }
        return result.sorted()
    }
}

object ManufacturerNormalizer {
    private val knownBrands = listOf(
        "HP" to listOf("hewlett-packard", "hewlett packard", "hp ", "deskjet", "officejet", "laserjet", "envy", "pagewide", "neverstop", "smart tank"),
        "Canon" to listOf("canon", "pixma", "imageclass", "imagerunner", "maxify", "selphy", "i-sensys"),
        "Epson" to listOf("epson", "seiko epson", "ecotank", "workforce", "expression", "surecolor", "stylus", "tm-"),
        "Brother" to listOf("brother", "hl-", "mfc-", "dcp-", "ql-", "pj-"),
        "Samsung" to listOf("samsung", "xpress", "proxpress", "clx-", "ml-", "scx-"),
        "Xerox" to listOf("xerox", "versalink", "altalink", "phaser", "workcentre", "b210", "c230"),
        "Ricoh" to listOf("ricoh", "aficio", "sav", "lanier", "gestetner", "sp ", "im c", "mp "),
        "Kyocera" to listOf("kyocera", "ecosys", "taskalfa"),
        "Pantum" to listOf("pantum"),
        "Lexmark" to listOf("lexmark", "cs", "cx", "ms", "mx"),
        "Konica Minolta" to listOf("konica", "minolta", "bizhub"),
        "Sharp" to listOf("sharp"),
        "Toshiba" to listOf("toshiba", "e-studio"),
        "OKI" to listOf("oki", "okidata"),
        "Zebra" to listOf("zebra", "zd", "zt", "zq", "gk420", "lp2844"),
        "Star" to listOf("star micronics", "tsp100", "tsp650", "mcp"),
        "Bixolon" to listOf("bixolon", "srp-", "spp-")
    )

    fun detectManufacturer(vararg hints: String?): String {
        val combined = hints.filterNotNull().joinToString(" ").lowercase()
        for ((brand, patterns) in knownBrands) {
            if (patterns.any { combined.contains(it) }) {
                return brand
            }
        }
        val firstNonBlank = hints.firstOrNull { !it.isNullOrBlank() }?.trim()
        return firstNonBlank?.substringBefore(" ")?.take(24) ?: "Generic"
    }

    fun inferCategory(
        makeModel: String?,
        languages: Set<PrinterLanguage>,
        supportsScanning: Boolean = false,
        supportsColor: Boolean = false,
        mediaSizes: List<PaperSizeSpec> = emptyList()
    ): PrinterCategory {
        val lower = (makeModel ?: "").lowercase()
        return when {
            PrinterLanguage.ESC_POS in languages || PrinterLanguage.ZPL in languages ||
                lower.contains("thermal") || lower.contains("receipt") ||
                lower.contains("tsp") || lower.contains("zd4") || lower.contains("srp-") -> PrinterCategory.THERMAL
            supportsScanning || lower.contains("mfc") || lower.contains("mfp") ||
                lower.contains("officejet") || lower.contains("workforce") ||
                lower.contains("ecotank") || lower.contains("imageclass mf") ||
                lower.contains("imagerunner") || lower.contains("versalink") -> PrinterCategory.MULTIFUNCTION
            lower.contains("selphy") || lower.contains("photo") ||
                (mediaSizes.isNotEmpty() && mediaSizes.all { it.widthMils <= 5500 }) -> PrinterCategory.PHOTO
            lower.contains("laser") || lower.contains("hl-") || lower.contains("ecosys") ||
                PrinterLanguage.PCL_XL in languages || PrinterLanguage.PCL_5 in languages -> PrinterCategory.OFFICE_LASER
            lower.contains("deskjet") || lower.contains("pixma") || lower.contains("envy") ||
                PrinterLanguage.ESC_P in languages || supportsColor -> PrinterCategory.INKJET
            else -> PrinterCategory.UNKNOWN
        }
    }
}
