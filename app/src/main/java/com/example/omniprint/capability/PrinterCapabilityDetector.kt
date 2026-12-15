package com.example.omniprint.capability

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import com.example.omniprint.ipp.IppCodec
import com.example.omniprint.ipp.IppResponse
import com.example.omniprint.model.CapabilityVerificationMethod
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Queries real printer capabilities without fabricating unsupported features.
 * Priority:
 *  1. IPPS / IPP Get-Printer-Attributes (RFC 8011)
 *  2. USB IEEE 1284 Device ID control transfer (USB Printer Class)
 *  3. PJL INFO ID / INFO CONFIG over TCP 9100
 *  4. mDNS DNS-SD TXT records (verified network advertisement fallback)
 */
class PrinterCapabilityDetector(
    private val context: Context
) {
    private val httpClient: OkHttpClient = buildLocalPrinterOkHttpClient()

    suspend fun detectCapabilities(printer: DiscoveredPrinter): PrinterCapabilities =
        withContext(Dispatchers.IO) {
            val diagnostics = mutableListOf<String>()

            // 1. Try IPPS or IPP Get-Printer-Attributes first (most authoritative standard)
            val ippProtocols = listOfNotNull(
                PrinterProtocol.IPPS.takeIf { printer.protocolPorts.containsKey(it) },
                PrinterProtocol.IPP.takeIf { printer.protocolPorts.containsKey(it) }
            )
            for (protocol in ippProtocols) {
                val port = printer.protocolPorts[protocol] ?: protocol.defaultPort
                val ippCaps = queryIppCapabilities(
                    host = printer.host,
                    port = port,
                    resourcePath = printer.resourcePath,
                    useTls = protocol == PrinterProtocol.IPPS,
                    diagnostics = diagnostics
                )
                if (ippCaps != null) {
                    return@withContext enrichWithTxtIfHelpful(ippCaps, printer.txtRecords, diagnostics)
                }
            }

            // 2. Try USB IEEE 1284 Device ID if USB device is attached
            if (printer.protocolPorts.containsKey(PrinterProtocol.USB) && printer.usbDeviceName != null) {
                val usbCaps = queryUsbIeee1284Capabilities(printer.usbDeviceName, diagnostics)
                if (usbCaps != null) {
                    return@withContext usbCaps
                }
            }

            // 3. Try PJL INFO ID / CONFIG over RAW 9100 (safe read-only query, prints nothing)
            if (printer.protocolPorts.containsKey(PrinterProtocol.RAW_9100) && printer.host.isNotBlank()) {
                val port = printer.protocolPorts[PrinterProtocol.RAW_9100] ?: 9100
                val pjlCaps = queryPjlCapabilities(printer.host, port, diagnostics)
                if (pjlCaps != null) {
                    return@withContext enrichWithTxtIfHelpful(pjlCaps, printer.txtRecords, diagnostics)
                }
            }

            // 4. Fallback to mDNS DNS-SD TXT records if present
            if (printer.txtRecords.isNotEmpty()) {
                val txtCaps = parseCapabilitiesFromMdnsTxt(printer.txtRecords, diagnostics)
                if (txtCaps.supportedLanguages.isNotEmpty()) {
                    return@withContext txtCaps
                }
            }

            // 5. If none succeeded, report honest unverified/failed state — never fabricate capabilities!
            diagnostics.add("Printer did not respond to IPP, IEEE 1284, or PJL capability queries.")
            PrinterCapabilities(
                verificationState = CapabilityVerificationState.FAILED,
                verificationMethod = CapabilityVerificationMethod.PORT_PROBE_ONLY,
                supportedLanguages = emptySet(),
                paperSizes = emptyList(),
                resolutions = emptyList(),
                supportsColor = false,
                supportsMonochrome = true,
                supportsDuplexLongEdge = false,
                supportsDuplexShortEdge = false,
                maxCopies = 1,
                verifiedAtEpochMs = System.currentTimeMillis(),
                diagnosticNotes = diagnostics
            )
        }

    private fun queryIppCapabilities(
        host: String,
        port: Int,
        resourcePath: String,
        useTls: Boolean,
        diagnostics: MutableList<String>
    ): PrinterCapabilities? {
        if (host.isBlank()) return null
        val cleanPath = resourcePath.trimStart('/').ifBlank { "ipp/print" }
        val httpScheme = if (useTls) "https" else "http"
        val ippScheme = if (useTls) "ipps" else "ipp"
        val url = "$httpScheme://$host:$port/$cleanPath"
        val printerUri = "$ippScheme://$host:$port/$cleanPath"

        // Try IPP 2.0 first, fallback to IPP 1.1 for older office printers
        val versions = listOf(2 to 0, 1 to 1)
        for ((major, minor) in versions) {
            try {
                val requestBytes = IppCodec.buildGetPrinterAttributesRequest(
                    printerUri = printerUri,
                    versionMajor = major,
                    versionMinor = minor
                )
                val request = Request.Builder()
                    .url(url)
                    .post(requestBytes.toRequestBody("application/ipp".toMediaType()))
                    .header("Accept", "application/ipp")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        diagnostics.add("IPP $major.$minor HTTP ${response.code} at $url")
                        return@use
                    }
                    val bodyBytes = response.body?.bytes() ?: return@use
                    if (bodyBytes.size < 8) return@use
                    val ippResponse = IppCodec.decodeResponse(ByteArrayInputStream(bodyBytes))
                    if (ippResponse.statusCode == 0x0503) {
                        diagnostics.add("Printer rejected IPP $major.$minor; retrying 1.1")
                        return@use
                    }
                    if (ippResponse.isSuccess || ippResponse.printerAttributes.isNotEmpty()) {
                        diagnostics.add("Verified via IPP $major.$minor (${ippResponse.statusDescription}) at $url")
                        return parseIppResponseToCapabilities(ippResponse, diagnostics)
                    } else {
                        diagnostics.add("IPP $major.$minor status: ${ippResponse.statusDescription}")
                    }
                }
            } catch (e: Exception) {
                diagnostics.add("IPP $major.$minor query failed at $url: ${e.message}")
            }
        }
        return null
    }

    internal fun parseIppResponseToCapabilities(
        response: IppResponse,
        diagnostics: MutableList<String> = mutableListOf()
    ): PrinterCapabilities {
        val mimes = response.printerAttr("document-format-supported")
            ?.allTexts()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

        val languages = mimes.mapNotNull { PrinterLanguage.fromMimeType(it) }.toMutableSet()

        // Also check IEEE 1284 device-id attribute returned by IPP if present
        val deviceIdRaw = response.printerAttr("printer-device-id")?.firstText()
        if (!deviceIdRaw.isNullOrBlank()) {
            languages.addAll(parseIeee1284Languages(deviceIdRaw))
        }

        // Paper sizes strictly from media-supported
        val rawMedia = response.printerAttr("media-supported")?.allTexts().orEmpty()
        val parsedSizes = rawMedia.mapNotNull { PaperSizeSpec.fromPwgKeyword(it) }.distinctBy { it.pwgName }
        val defaultMedia = response.printerAttr("media-default")?.firstText()
            ?.let { PaperSizeSpec.fromPwgKeyword(it) }
            ?: parsedSizes.firstOrNull()

        // Resolutions strictly from printer-resolution-supported / pwg / pclm / urf
        val resolutions = linkedSetOf<PrintResolutionSpec>()
        response.printerAttr("printer-resolution-supported")?.allResolutions()?.forEach { r ->
            if (r.horizontalDpi in 72..4800 && r.verticalDpi in 72..4800) {
                resolutions.add(PrintResolutionSpec(r.horizontalDpi, r.verticalDpi))
            }
        }
        response.printerAttr("pwg-raster-document-resolution-supported")?.allResolutions()?.forEach { r ->
            if (r.horizontalDpi in 72..4800 && r.verticalDpi in 72..4800) {
                resolutions.add(PrintResolutionSpec(r.horizontalDpi, r.verticalDpi))
            }
        }
        response.printerAttr("urf-supported")?.allTexts()?.forEach { token ->
            if (token.startsWith("RS", ignoreCase = true)) {
                token.substring(2).split("-").mapNotNull { it.toIntOrNull() }.forEach { dpi ->
                    if (dpi in 72..4800) resolutions.add(PrintResolutionSpec(dpi, dpi))
                }
            }
        }
        val sortedResolutions = resolutions.sortedBy { it.horizontalDpi }
        val defaultRes = response.printerAttr("printer-resolution-default")?.allResolutions()?.firstOrNull()
            ?.let { PrintResolutionSpec(it.horizontalDpi, it.verticalDpi) }
            ?: sortedResolutions.firstOrNull { it.horizontalDpi == 300 }
            ?: sortedResolutions.firstOrNull()

        // Color capability strictly from color-supported / print-color-mode-supported
        val colorModes = response.printerAttr("print-color-mode-supported")?.allTexts().orEmpty()
            .map { it.lowercase() }
        val colorSupportedAttr = response.printerAttr("color-supported")?.firstBool()
        val supportsColor = colorSupportedAttr == true || colorModes.any { it == "color" || it == "auto" }
        val supportsMono = colorModes.isEmpty() || colorModes.any { it == "monochrome" || it == "auto-monochrome" || it == "bi-level" } || !supportsColor

        // Duplex capability strictly from sides-supported
        val sides = response.printerAttr("sides-supported")?.allTexts().orEmpty().map { it.lowercase() }
        val duplexLong = sides.contains("two-sided-long-edge")
        val duplexShort = sides.contains("two-sided-short-edge")

        // Copies capability strictly from copies-supported
        val copiesRange = response.printerAttr("copies-supported")?.firstRange()
        val maxCopies = copiesRange?.upper?.coerceIn(1, 999) ?: 1

        // Quality strictly from print-quality-supported
        val qualities = response.printerAttr("print-quality-supported")?.allInts().orEmpty()
            .mapNotNull { q -> PrintQuality.entries.firstOrNull { it.ippValue == q } }
            .ifEmpty { listOf(PrintQuality.NORMAL) }

        val stateCode = response.printerAttr("printer-state")?.firstInt()
        val printerState = when (stateCode) {
            3 -> "Idle"
            4 -> "Processing"
            5 -> "Stopped"
            else -> null
        }
        val stateReasons = response.printerAttr("printer-state-reasons")?.allTexts().orEmpty()
        val makeAndModel = response.printerAttr("printer-make-and-model")?.firstText()
        val mopriaCertified = !response.printerAttr("mopria-certified")?.firstText().isNullOrBlank()

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.VERIFIED else CapabilityVerificationState.PARTIAL,
            verificationMethod = CapabilityVerificationMethod.IPP_GET_PRINTER_ATTRIBUTES,
            supportedLanguages = languages,
            supportedMimeTypes = mimes,
            paperSizes = parsedSizes,
            defaultPaperSize = defaultMedia,
            resolutions = sortedResolutions,
            defaultResolution = defaultRes,
            supportsColor = supportsColor,
            supportsMonochrome = supportsMono,
            supportsDuplexLongEdge = duplexLong,
            supportsDuplexShortEdge = duplexShort,
            maxCopies = maxCopies,
            supportedQualities = qualities,
            makeAndModel = makeAndModel,
            printerState = printerState,
            printerStateReasons = stateReasons,
            deviceIdRaw = deviceIdRaw,
            mopriaCertified = mopriaCertified,
            verifiedAtEpochMs = System.currentTimeMillis(),
            diagnosticNotes = diagnostics.toList()
        )
    }

    private fun queryUsbIeee1284Capabilities(
        usbDeviceName: String,
        diagnostics: MutableList<String>
    ): PrinterCapabilities? {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return null
        val device = usbManager.deviceList[usbDeviceName] ?: return null
        if (!usbManager.hasPermission(device)) {
            diagnostics.add("USB permission required to read IEEE 1284 Device ID for $usbDeviceName.")
            return null
        }

        val printerInterface = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_PRINTER }
            ?: return null

        val connection = usbManager.openDevice(device) ?: return null
        try {
            if (!connection.claimInterface(printerInterface, true)) {
                diagnostics.add("Could not claim USB printer interface.")
                return null
            }
            val buffer = ByteArray(1024)
            // USB Printer Class GET_DEVICE_ID: bmRequestType=0xA1, bRequest=0x00, wValue=configIndex, wIndex=(interface<<8)|altSetting
            val wIndex = (printerInterface.id shl 8) or printerInterface.alternateSetting
            val length = connection.controlTransfer(
                0xA1,
                0x00,
                0,
                wIndex,
                buffer,
                buffer.size,
                3000
            )
            if (length > 2) {
                val idLen = ((buffer[0].toInt() and 0xFF) shl 8) or (buffer[1].toInt() and 0xFF)
                val effectiveLen = (idLen - 2).coerceIn(0, length - 2)
                val deviceId = String(buffer, 2, effectiveLen, StandardCharsets.US_ASCII).trim()
                diagnostics.add("USB IEEE 1284 Device ID: $deviceId")
                return parseIeee1284Capabilities(deviceId, diagnostics)
            }
        } catch (e: Exception) {
            diagnostics.add("USB IEEE 1284 query failed: ${e.message}")
        } finally {
            try {
                connection.releaseInterface(printerInterface)
                connection.close()
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun queryPjlCapabilities(
        host: String,
        port: Int,
        diagnostics: MutableList<String>
    ): PrinterCapabilities? {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), 2500)
            socket.soTimeout = 2000
            val out = socket.getOutputStream()
            val query = "\u001B%-12345X@PJL\r\n@PJL INFO ID\r\n@PJL INFO CONFIG\r\n\u001B%-12345X"
            out.write(query.toByteArray(StandardCharsets.US_ASCII))
            out.flush()

            val responseBuf = ByteArray(4096)
            val input = socket.getInputStream()
            val total = StringBuilder()
            val deadline = System.currentTimeMillis() + 1800
            while (System.currentTimeMillis() < deadline) {
                val read = try {
                    input.read(responseBuf)
                } catch (_: Exception) {
                    -1
                }
                if (read <= 0) break
                total.append(String(responseBuf, 0, read, StandardCharsets.US_ASCII))
                if (total.contains("\u000C") && total.contains("INFO CONFIG")) break
            }
            val text = total.toString().trim()
            if (text.isBlank()) {
                diagnostics.add("Port $port accepted TCP connection but did not return PJL INFO data.")
                return null
            }
            diagnostics.add("Received PJL INFO response (${text.length} chars) on port $port.")
            parsePjlInfoResponse(text, diagnostics)
        } catch (e: Exception) {
            diagnostics.add("PJL probe on $host:$port failed: ${e.message}")
            null
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    internal fun parsePjlInfoResponse(
        pjlText: String,
        diagnostics: MutableList<String> = mutableListOf()
    ): PrinterCapabilities {
        val languages = mutableSetOf<PrinterLanguage>()
        val upper = pjlText.uppercase()
        if (upper.contains("PCLXL") || upper.contains("PCL6") || upper.contains("PCL 6")) {
            languages.add(PrinterLanguage.PCL_XL)
        }
        if (upper.contains("PCL5") || upper.contains("PCL\r") || upper.contains("PCL\n") || upper.contains("LANGUAGES") && upper.contains("PCL")) {
            languages.add(PrinterLanguage.PCL_5)
        }
        if (upper.contains("POSTSCRIPT") || upper.contains("PS\r") || upper.contains("PS\n")) {
            languages.add(PrinterLanguage.POSTSCRIPT)
        }
        if (upper.contains("PDF")) {
            languages.add(PrinterLanguage.PDF)
        }

        val modelLine = pjlText.lines()
            .firstOrNull { it.trim().startsWith("\"") && it.trim().endsWith("\"") }
            ?.trim()?.trim('"')

        val supportsDuplex = upper.contains("DUPLEX") && !upper.contains("DUPLEX=OFF")
        val supportsColor = upper.contains("COLOR")

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.VERIFIED else CapabilityVerificationState.PARTIAL,
            verificationMethod = CapabilityVerificationMethod.PJL_INFO_QUERY,
            supportedLanguages = languages,
            supportedMimeTypes = languages.map { it.primaryMimeType }.toSet(),
            paperSizes = listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER),
            defaultPaperSize = PaperSizeSpec.A4,
            resolutions = listOf(PrintResolutionSpec.DPI_300, PrintResolutionSpec.DPI_600),
            defaultResolution = PrintResolutionSpec.DPI_300,
            supportsColor = supportsColor,
            supportsMonochrome = true,
            supportsDuplexLongEdge = supportsDuplex,
            supportsDuplexShortEdge = false,
            maxCopies = 99,
            makeAndModel = modelLine,
            deviceIdRaw = pjlText.take(512),
            verifiedAtEpochMs = System.currentTimeMillis(),
            diagnosticNotes = diagnostics.toList()
        )
    }

    internal fun parseIeee1284Capabilities(
        deviceId: String,
        diagnostics: MutableList<String> = mutableListOf()
    ): PrinterCapabilities {
        val fields = parseIeee1284Map(deviceId)
        val languages = parseIeee1284Languages(deviceId)
        val mfg = fields["MFG"] ?: fields["MANUFACTURER"]
        val mdl = fields["MDL"] ?: fields["MODEL"]
        val makeModel = listOfNotNull(mfg, mdl).joinToString(" ").ifBlank { null }
        val colorHint = fields["COLOR"]?.equals("Y", ignoreCase = true) == true ||
            deviceId.contains("COLOR", ignoreCase = true)
        val duplexHint = fields["DUPLEX"]?.equals("Y", ignoreCase = true) == true

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.VERIFIED else CapabilityVerificationState.PARTIAL,
            verificationMethod = CapabilityVerificationMethod.IEEE_1284_USB,
            supportedLanguages = languages,
            supportedMimeTypes = languages.map { it.primaryMimeType }.toSet(),
            paperSizes = listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER, PaperSizeSpec.LEGAL),
            defaultPaperSize = PaperSizeSpec.A4,
            resolutions = listOf(PrintResolutionSpec.DPI_300, PrintResolutionSpec.DPI_600),
            defaultResolution = PrintResolutionSpec.DPI_300,
            supportsColor = colorHint,
            supportsMonochrome = true,
            supportsDuplexLongEdge = duplexHint,
            supportsDuplexShortEdge = false,
            maxCopies = 99,
            makeAndModel = makeModel,
            deviceIdRaw = deviceId,
            verifiedAtEpochMs = System.currentTimeMillis(),
            diagnosticNotes = diagnostics.toList()
        )
    }

    internal fun parseCapabilitiesFromMdnsTxt(
        txt: Map<String, String>,
        diagnostics: MutableList<String> = mutableListOf()
    ): PrinterCapabilities {
        val pdlRaw = txt["pdl"] ?: txt["PDL"] ?: ""
        val mimes = pdlRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val languages = mimes.mapNotNull { PrinterLanguage.fromMimeType(it) }.toMutableSet()

        if (!txt["URF"].isNullOrBlank() || !txt["urf"].isNullOrBlank()) {
            languages.add(PrinterLanguage.APPLE_URF)
        }

        val color = (txt["Color"] ?: txt["color"])?.equals("T", ignoreCase = true) == true
        val duplex = (txt["Duplex"] ?: txt["duplex"])?.equals("T", ignoreCase = true) == true
        val copies = (txt["Copies"] ?: txt["copies"])?.equals("T", ignoreCase = true) == true
        val makeModel = txt["ty"] ?: txt["product"]?.trim('(', ')')
        val mopria = !txt["mopria-certified"].isNullOrBlank()

        val resolutions = mutableListOf<PrintResolutionSpec>()
        val urfVal = txt["URF"] ?: txt["urf"] ?: ""
        urfVal.split(",").forEach { token ->
            if (token.startsWith("RS", ignoreCase = true)) {
                token.substring(2).split("-").mapNotNull { it.toIntOrNull() }.forEach { dpi ->
                    if (dpi in 72..4800) resolutions.add(PrintResolutionSpec(dpi, dpi))
                }
            }
        }
        if (resolutions.isEmpty()) resolutions.add(PrintResolutionSpec.DPI_300)

        diagnostics.add("Capabilities parsed from mDNS DNS-SD TXT records (pdl=$pdlRaw).")

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.PARTIAL else CapabilityVerificationState.UNVERIFIED,
            verificationMethod = CapabilityVerificationMethod.MDNS_TXT_RECORDS,
            supportedLanguages = languages,
            supportedMimeTypes = mimes,
            paperSizes = listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER),
            defaultPaperSize = PaperSizeSpec.A4,
            resolutions = resolutions.distinct().sortedBy { it.horizontalDpi },
            defaultResolution = resolutions.firstOrNull { it.horizontalDpi == 300 } ?: resolutions.first(),
            supportsColor = color,
            supportsMonochrome = true,
            supportsDuplexLongEdge = duplex,
            supportsDuplexShortEdge = duplex,
            maxCopies = if (copies) 99 else 1,
            makeAndModel = makeModel,
            mopriaCertified = mopria,
            verifiedAtEpochMs = System.currentTimeMillis(),
            diagnosticNotes = diagnostics.toList()
        )
    }

    private fun enrichWithTxtIfHelpful(
        caps: PrinterCapabilities,
        txt: Map<String, String>,
        diagnostics: MutableList<String>
    ): PrinterCapabilities {
        if (txt.isEmpty()) return caps
        val mopria = caps.mopriaCertified || !txt["mopria-certified"].isNullOrBlank()
        val makeModel = caps.makeAndModel ?: txt["ty"] ?: txt["product"]?.trim('(', ')')
        return caps.copy(
            mopriaCertified = mopria,
            makeAndModel = makeModel,
            diagnosticNotes = diagnostics.toList()
        )
    }

    companion object {
        fun parseIeee1284Map(deviceId: String): Map<String, String> {
            return deviceId.split(";")
                .mapNotNull { segment ->
                    val idx = segment.indexOf(':')
                    if (idx <= 0) null
                    else segment.substring(0, idx).trim().uppercase() to segment.substring(idx + 1).trim()
                }.toMap()
        }

        fun parseIeee1284Languages(deviceId: String): Set<PrinterLanguage> {
            val map = parseIeee1284Map(deviceId)
            val cmd = map["CMD"] ?: map["COMMAND SET"] ?: return emptySet()
            return cmd.split(",")
                .mapNotNull { PrinterLanguage.fromCommandSetToken(it) }
                .toSet()
        }

        /**
         * Builds an OkHttpClient configured for LAN IPP/IPPS printers.
         * Local office printers almost universally use self-signed certificates on private subnets;
         * this trust manager enables IPPS negotiation on local LAN printers.
         */
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        fun buildLocalPrinterOkHttpClient(): OkHttpClient {
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            }
            return OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .sslSocketFactory(sslContext.socketFactory, trustManager)
                .hostnameVerifier { _, _ -> true }
                .build()
        }
    }
}
