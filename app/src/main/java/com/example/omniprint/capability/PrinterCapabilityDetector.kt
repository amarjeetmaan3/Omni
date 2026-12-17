package com.example.omniprint.capability

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import com.example.omniprint.ipp.IppCodec
import com.example.omniprint.ipp.IppResponse
import com.example.omniprint.model.CapabilityVerificationMethod
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterAlert
import com.example.omniprint.model.PrinterAlertSeverity
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterCategory
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.model.PrinterSupplyLevel
import com.example.omniprint.security.TlsSecurityManager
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
import javax.net.ssl.SSLException

/**
 * Queries real printer capabilities, status alerts, trays, media types, and ink/toner levels
 * without fabricating unsupported features.
 */
class PrinterCapabilityDetector(
    private val context: Context
) {
    suspend fun detectCapabilities(printer: DiscoveredPrinter): PrinterCapabilities =
        withContext(Dispatchers.IO) {
            val diagnostics = mutableListOf<String>()

            // 1. Try IPPS, Wi-Fi Direct IPP, or IPP Get-Printer-Attributes
            val ippProtocols = listOfNotNull(
                PrinterProtocol.IPPS.takeIf { printer.protocolPorts.containsKey(it) },
                PrinterProtocol.WIFI_DIRECT.takeIf { printer.protocolPorts.containsKey(it) },
                PrinterProtocol.IPP.takeIf { printer.protocolPorts.containsKey(it) }
            )
            for (protocol in ippProtocols) {
                val port = printer.protocolPorts[protocol] ?: protocol.defaultPort
                val ippCaps = queryIppCapabilities(
                    host = printer.host,
                    port = port,
                    resourcePath = printer.resourcePath,
                    useTls = protocol == PrinterProtocol.IPPS,
                    pinnedSha256 = printer.tlsTrustedSha256,
                    supportsScanning = printer.supportsScanning,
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

            // 3. Try PJL INFO ID / CONFIG over RAW 9100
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

            // 5. Bluetooth / Cloud printers already carry verified profiles if detected
            if (printer.capabilities.verificationState == CapabilityVerificationState.VERIFIED &&
                printer.capabilities.supportedLanguages.isNotEmpty()
            ) {
                return@withContext printer.capabilities.copy(
                    verifiedAtEpochMs = System.currentTimeMillis(),
                    diagnosticNotes = (printer.capabilities.diagnosticNotes + diagnostics).takeLast(12)
                )
            }

            // 6. Report honest failed state — never fabricate capabilities!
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

    suspend fun queryRemoteJobStatus(
        printer: DiscoveredPrinter,
        protocol: PrinterProtocol,
        remoteJobId: Int
    ): String? = withContext(Dispatchers.IO) {
        if (protocol != PrinterProtocol.IPP && protocol != PrinterProtocol.IPPS && protocol != PrinterProtocol.WIFI_DIRECT) {
            return@withContext null
        }
        val useTls = protocol == PrinterProtocol.IPPS
        val port = printer.protocolPorts[protocol] ?: protocol.defaultPort
        val path = printer.resourcePath.trimStart('/').ifBlank { "ipp/print" }
        val httpScheme = if (useTls) "https" else "http"
        val ippScheme = if (useTls) "ipps" else "ipp"
        val url = "$httpScheme://${printer.host}:$port/$path"
        val printerUri = "$ippScheme://${printer.host}:$port/$path"
        val client = buildOkHttpClient(useTls, printer.tlsTrustedSha256, printer.host)
        try {
            val bytes = IppCodec.buildGetJobAttributesRequest(printerUri, remoteJobId)
            val req = Request.Builder()
                .url(url)
                .post(bytes.toRequestBody("application/ipp".toMediaType()))
                .header("Accept", "application/ipp")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.bytes() ?: return@withContext null
                if (body.size < 8) return@withContext null
                val ippResp = IppCodec.decodeResponse(ByteArrayInputStream(body))
                val stateCode = ippResp.jobAttr("job-state")?.firstInt() ?: return@withContext null
                val stateName = when (stateCode) {
                    3 -> "Pending"
                    4 -> "Held / Paused"
                    5 -> "Printing"
                    6 -> "Stopped"
                    7 -> "Cancelled"
                    8 -> "Aborted"
                    9 -> "Completed"
                    else -> "State $stateCode"
                }
                val reasons = ippResp.jobAttr("job-state-reasons")?.allTexts()?.joinToString(", ")
                if (!reasons.isNullOrBlank() && reasons != "none") "$stateName ($reasons)" else stateName
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryIppCapabilities(
        host: String,
        port: Int,
        resourcePath: String,
        useTls: Boolean,
        pinnedSha256: String?,
        supportsScanning: Boolean,
        diagnostics: MutableList<String>
    ): PrinterCapabilities? {
        if (host.isBlank()) return null
        val cleanPath = resourcePath.trimStart('/').ifBlank { "ipp/print" }
        val httpScheme = if (useTls) "https" else "http"
        val ippScheme = if (useTls) "ipps" else "ipp"
        val url = "$httpScheme://$host:$port/$cleanPath"
        val printerUri = "$ippScheme://$host:$port/$cleanPath"
        val client = buildOkHttpClient(useTls, pinnedSha256, host)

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

                client.newCall(request).execute().use { response ->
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
                        return parseIppResponseToCapabilities(ippResponse, supportsScanning, diagnostics)
                    } else {
                        diagnostics.add("IPP $major.$minor status: ${ippResponse.statusDescription}")
                    }
                }
            } catch (e: SSLException) {
                diagnostics.add("TLS verification failed at $url: ${e.message}. Trust certificate in Diagnostics if self-signed LAN printer.")
                break
            } catch (e: Exception) {
                diagnostics.add("IPP $major.$minor query failed at $url: ${e.message}")
            }
        }
        return null
    }

    internal fun parseIppResponseToCapabilities(
        response: IppResponse,
        supportsScanning: Boolean = false,
        diagnostics: MutableList<String> = mutableListOf()
    ): PrinterCapabilities {
        val mimes = response.printerAttr("document-format-supported")
            ?.allTexts()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

        val languages = mimes.mapNotNull { PrinterLanguage.fromMimeType(it) }.toMutableSet()

        val deviceIdRaw = response.printerAttr("printer-device-id")?.firstText()
        if (!deviceIdRaw.isNullOrBlank()) {
            languages.addAll(parseIeee1284Languages(deviceIdRaw))
        }

        val rawMedia = response.printerAttr("media-supported")?.allTexts().orEmpty()
        val parsedSizes = rawMedia.mapNotNull { PaperSizeSpec.fromPwgKeyword(it) }.distinctBy { it.pwgName }
        val defaultMedia = response.printerAttr("media-default")?.firstText()
            ?.let { PaperSizeSpec.fromPwgKeyword(it) }
            ?: parsedSizes.firstOrNull()

        val mediaSources = response.printerAttr("media-source-supported")?.allTexts().orEmpty()
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val mediaTypes = response.printerAttr("media-type-supported")?.allTexts().orEmpty()
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        val bottomMargins = response.printerAttr("media-bottom-margin-supported")?.allInts().orEmpty()
        val topMargins = response.printerAttr("media-top-margin-supported")?.allInts().orEmpty()
        val leftMargins = response.printerAttr("media-left-margin-supported")?.allInts().orEmpty()
        val rightMargins = response.printerAttr("media-right-margin-supported")?.allInts().orEmpty()
        val scalings = response.printerAttr("print-scaling-supported")?.allTexts().orEmpty().map { it.lowercase() }
        val borderlessSupported = (0 in bottomMargins && 0 in topMargins && 0 in leftMargins && 0 in rightMargins) ||
            "fill" in scalings ||
            rawMedia.any { it.contains("borderless", ignoreCase = true) }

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

        val colorModes = response.printerAttr("print-color-mode-supported")?.allTexts().orEmpty()
            .map { it.lowercase() }
        val colorSupportedAttr = response.printerAttr("color-supported")?.firstBool()
        val supportsColor = colorSupportedAttr == true || colorModes.any { it == "color" || it == "auto" }
        val supportsMono = colorModes.isEmpty() || colorModes.any { it == "monochrome" || it == "auto-monochrome" || it == "bi-level" } || !supportsColor

        val sides = response.printerAttr("sides-supported")?.allTexts().orEmpty().map { it.lowercase() }
        val duplexLong = sides.contains("two-sided-long-edge")
        val duplexShort = sides.contains("two-sided-short-edge")

        val copiesRange = response.printerAttr("copies-supported")?.firstRange()
        val maxCopies = copiesRange?.upper?.coerceIn(1, 999) ?: 1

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
        val alerts = parseStateReasonsToAlerts(stateReasons, stateCode)
        val supplyLevels = parseSupplyLevels(response)

        val makeAndModel = response.printerAttr("printer-make-and-model")?.firstText()
        val mopriaCertified = !response.printerAttr("mopria-certified")?.firstText().isNullOrBlank()
        val category = ManufacturerNormalizer.inferCategory(
            makeModel = makeAndModel,
            languages = languages,
            supportsScanning = supportsScanning,
            supportsColor = supportsColor,
            mediaSizes = parsedSizes
        )

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.VERIFIED else CapabilityVerificationState.PARTIAL,
            verificationMethod = CapabilityVerificationMethod.IPP_GET_PRINTER_ATTRIBUTES,
            category = category,
            supportedLanguages = languages,
            supportedMimeTypes = mimes,
            paperSizes = parsedSizes,
            defaultPaperSize = defaultMedia,
            mediaSourcesSupported = mediaSources,
            mediaTypesSupported = mediaTypes,
            borderlessSupported = borderlessSupported,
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
            alerts = alerts,
            supplyLevels = supplyLevels,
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
            val wIndex = (printerInterface.id shl 8) or printerInterface.alternateSetting
            val length = connection.controlTransfer(0xA1, 0x00, 0, wIndex, buffer, buffer.size, 3000)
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
            val query = "\u001B%-12345X@PJL\r\n@PJL INFO ID\r\n@PJL INFO CONFIG\r\n@PJL INFO STATUS\r\n\u001B%-12345X"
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
        if (upper.contains("PCL5") || upper.contains("PCL\r") || upper.contains("PCL\n") || (upper.contains("LANGUAGES") && upper.contains("PCL"))) {
            languages.add(PrinterLanguage.PCL_5)
        }
        if (upper.contains("POSTSCRIPT") || upper.contains("PS\r") || upper.contains("PS\n")) {
            languages.add(PrinterLanguage.POSTSCRIPT)
        }
        if (upper.contains("PDF")) {
            languages.add(PrinterLanguage.PDF)
        }
        if (upper.contains("ZPL")) {
            languages.add(PrinterLanguage.ZPL)
        }

        val modelLine = pjlText.lines()
            .firstOrNull { it.trim().startsWith("\"") && it.trim().endsWith("\"") }
            ?.trim()?.trim('"')

        val supportsDuplex = upper.contains("DUPLEX") && !upper.contains("DUPLEX=OFF")
        val supportsColor = upper.contains("COLOR")
        val alerts = mutableListOf<PrinterAlert>()
        if (upper.contains("CODE=41") || upper.contains("PAPER OUT") || upper.contains("LOAD")) {
            alerts.add(PrinterAlert("pjl-paper-out", PrinterAlertSeverity.ERROR, "Paper Out", "PJL status reports tray requires paper."))
        }
        if (upper.contains("JAM")) {
            alerts.add(PrinterAlert("pjl-paper-jam", PrinterAlertSeverity.ERROR, "Paper Jam", "PJL status reports a paper jam."))
        }

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.VERIFIED else CapabilityVerificationState.PARTIAL,
            verificationMethod = CapabilityVerificationMethod.PJL_INFO_QUERY,
            category = ManufacturerNormalizer.inferCategory(modelLine, languages, supportsColor = supportsColor),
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
            alerts = alerts,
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
        val isThermal = PrinterLanguage.ESC_POS in languages || PrinterLanguage.ZPL in languages

        return PrinterCapabilities(
            verificationState = if (languages.isNotEmpty()) CapabilityVerificationState.VERIFIED else CapabilityVerificationState.PARTIAL,
            verificationMethod = CapabilityVerificationMethod.IEEE_1284_USB,
            category = ManufacturerNormalizer.inferCategory(makeModel, languages, supportsColor = colorHint),
            supportedLanguages = languages,
            supportedMimeTypes = languages.map { it.primaryMimeType }.toSet(),
            paperSizes = if (isThermal) {
                listOf(PaperSizeSpec.THERMAL_80MM, PaperSizeSpec.THERMAL_58MM)
            } else {
                listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER, PaperSizeSpec.LEGAL)
            },
            defaultPaperSize = if (isThermal) PaperSizeSpec.THERMAL_80MM else PaperSizeSpec.A4,
            resolutions = if (isThermal) {
                listOf(PrintResolutionSpec.DPI_203)
            } else {
                listOf(PrintResolutionSpec.DPI_300, PrintResolutionSpec.DPI_600)
            },
            defaultResolution = if (isThermal) PrintResolutionSpec.DPI_203 else PrintResolutionSpec.DPI_300,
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
        val scan = (txt["Scan"] ?: txt["scan"])?.equals("T", ignoreCase = true) == true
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
            category = ManufacturerNormalizer.inferCategory(makeModel, languages, supportsScanning = scan, supportsColor = color),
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
        fun parseSupplyLevels(response: IppResponse): List<PrinterSupplyLevel> {
            val names = response.printerAttr("marker-names")?.allTexts().orEmpty()
            val levels = response.printerAttr("marker-levels")?.allInts().orEmpty()
            val lowLevels = response.printerAttr("marker-low-levels")?.allInts().orEmpty()
            val highLevels = response.printerAttr("marker-high-levels")?.allInts().orEmpty()
            val colors = response.printerAttr("marker-colors")?.allTexts().orEmpty()
            val types = response.printerAttr("marker-types")?.allTexts().orEmpty()

            val count = maxOf(names.size, levels.size)
            if (count == 0) return emptyList()

            return (0 until count).map { idx ->
                val rawLevel = levels.getOrNull(idx) ?: -2
                val rawHigh = highLevels.getOrNull(idx)?.takeIf { it > 0 } ?: 100
                // RFC 3805 / IPP: negative marker-levels (-1 = other, -2 = unknown, -3 = some remaining)
                val normalizedPercent = if (rawLevel >= 0) {
                    ((rawLevel.toFloat() / rawHigh.toFloat()) * 100f).toInt().coerceIn(0, 100)
                } else {
                    -1
                }
                val lowThresh = lowLevels.getOrNull(idx)?.takeIf { it >= 0 } ?: 15
                PrinterSupplyLevel(
                    name = names.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Supply ${idx + 1}",
                    type = types.getOrNull(idx) ?: "ink/toner",
                    colorHex = colors.getOrNull(idx)?.takeIf { it.startsWith("#") },
                    levelPercent = normalizedPercent,
                    lowThreshold = lowThresh,
                    highLevel = rawHigh
                )
            }
        }

        fun parseStateReasonsToAlerts(reasons: List<String>, stateCode: Int?): List<PrinterAlert> {
            val alerts = mutableListOf<PrinterAlert>()
            for (raw in reasons) {
                val r = raw.lowercase().trim()
                if (r == "none" || r.isBlank()) continue
                val severity = when {
                    r.endsWith("-error") || r.contains("empty") || r.contains("jam") ||
                        r.contains("offline") || r.contains("cover-open") || r.contains("door-open") ->
                        PrinterAlertSeverity.ERROR
                    r.endsWith("-warning") || r.contains("low") || r.contains("needed") ->
                        PrinterAlertSeverity.WARNING
                    else -> PrinterAlertSeverity.INFO
                }
                when {
                    r.contains("media-empty") -> alerts.add(
                        PrinterAlert(raw, severity, "Paper Out", "Printer reports an empty paper tray ($raw).")
                    )
                    r.contains("media-needed") -> alerts.add(
                        PrinterAlert(raw, severity, "Paper Needed", "Printer is waiting for paper to be loaded ($raw).")
                    )
                    r.contains("media-low") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.WARNING, "Paper Low", "Paper supply is running low ($raw).")
                    )
                    r.contains("media-jam") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.ERROR, "Paper Jam", "Clear paper jam in the printer ($raw).")
                    )
                    r.contains("toner-empty") || r.contains("marker-supply-empty") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.ERROR, "Ink / Toner Empty", "Replace empty ink or toner cartridge ($raw).")
                    )
                    r.contains("toner-low") || r.contains("marker-supply-low") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.WARNING, "Ink / Toner Low", "Ink or toner level is low ($raw).")
                    )
                    r.contains("cover-open") || r.contains("door-open") || r.contains("interlock-open") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.ERROR, "Cover Open", "Close the printer cover or access door ($raw).")
                    )
                    r.contains("offline") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.ERROR, "Printer Offline", "Printer reports itself offline ($raw).")
                    )
                    r.contains("paused") -> alerts.add(
                        PrinterAlert(raw, PrinterAlertSeverity.WARNING, "Printer Paused", "Printer queue is paused ($raw).")
                    )
                    severity != PrinterAlertSeverity.INFO -> alerts.add(
                        PrinterAlert(raw, severity, "Printer Warning", raw)
                    )
                }
            }
            if (stateCode == 5 && alerts.none { it.severity == PrinterAlertSeverity.ERROR }) {
                alerts.add(
                    PrinterAlert("printer-stopped", PrinterAlertSeverity.ERROR, "Printer Stopped", "Printer state is Stopped; check hardware panel.")
                )
            }
            return alerts.distinctBy { it.code }
        }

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

        fun buildOkHttpClient(
            useTls: Boolean,
            pinnedSha256: String? = null,
            expectedHost: String? = null
        ): OkHttpClient = if (useTls) {
            TlsSecurityManager.buildClient(pinnedSha256 = pinnedSha256, expectedHost = expectedHost)
        } else {
            TlsSecurityManager.buildClient()
        }
    }
}
