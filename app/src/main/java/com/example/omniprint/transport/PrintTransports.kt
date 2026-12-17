package com.example.omniprint.transport

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import com.example.omniprint.capability.PrinterCapabilityDetector
import com.example.omniprint.ipp.IppCodec
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

data class TransportResult(
    val bytesTransferred: Long,
    val remoteJobId: Int? = null,
    val detailMessage: String = "Accepted by printer"
)

interface PrintTransport {
    val supportedProtocols: Set<PrinterProtocol>

    suspend fun sendJob(
        printer: DiscoveredPrinter,
        protocol: PrinterProtocol,
        payloadFile: File,
        mimeType: String,
        jobName: String,
        config: PrintJobConfig,
        isCancelled: () -> Boolean,
        onProgress: (bytesSent: Long, totalBytes: Long) -> Unit
    ): TransportResult
}

/**
 * IPP / IPPS (RFC 8010 / 8011) Print-Job, Cancel-Job, Hold-Job, and Release-Job Transport over OkHttp.
 */
class IppTransport : PrintTransport {
    override val supportedProtocols: Set<PrinterProtocol> = setOf(
        PrinterProtocol.IPP,
        PrinterProtocol.IPPS,
        PrinterProtocol.WIFI_DIRECT
    )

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
        val useTls = protocol == PrinterProtocol.IPPS
        val port = printer.protocolPorts[protocol] ?: protocol.defaultPort
        val path = printer.resourcePath.trimStart('/').ifBlank { "ipp/print" }
        val httpScheme = if (useTls) "https" else "http"
        val ippScheme = if (useTls) "ipps" else "ipp"
        val url = "$httpScheme://${printer.host}:$port/$path"
        val printerUri = "$ippScheme://${printer.host}:$port/$path"
        val client = PrinterCapabilityDetector.buildOkHttpClient(
            useTls = useTls,
            pinnedSha256 = printer.tlsTrustedSha256,
            expectedHost = printer.host
        )

        val caps = printer.capabilities
        val effectiveCopies = config.copies.coerceIn(1, caps.maxCopies.coerceAtLeast(1))
        val targetPaper = config.effectivePaperSize
        val effectiveMedia = targetPaper.pwgName.takeIf { pwg ->
            caps.paperSizes.isEmpty() || caps.paperSizes.any { it.pwgName == pwg }
        }
        val effectiveSides = config.duplexMode.ippKeyword.takeIf {
            config.duplexMode == com.example.omniprint.model.DuplexMode.NONE ||
                (config.duplexMode == com.example.omniprint.model.DuplexMode.LONG_EDGE && caps.supportsDuplexLongEdge) ||
                (config.duplexMode == com.example.omniprint.model.DuplexMode.SHORT_EDGE && caps.supportsDuplexShortEdge)
        }
        val effectiveColor = if (caps.supportsColor) config.colorMode.ippKeyword else "monochrome"
        val effectiveTray = config.paperTray?.takeIf { tray ->
            caps.mediaSourcesSupported.isEmpty() || tray in caps.mediaSourcesSupported
        }
        val effectiveMediaType = (config.paperType ?: if (config.layoutMode == com.example.omniprint.model.PrintLayoutMode.PHOTO) config.photoConfig.paperType else null)
            ?.takeIf { mt -> caps.mediaTypesSupported.isEmpty() || mt in caps.mediaTypesSupported }
        val printScaling = when {
            config.borderless || config.scalingMode == com.example.omniprint.model.PageScalingMode.FILL_PAGE -> "fill"
            config.scalingMode == com.example.omniprint.model.PageScalingMode.ACTUAL_SIZE -> "none"
            config.scalingMode == com.example.omniprint.model.PageScalingMode.FIT_TO_PAGE -> "fit"
            else -> "auto"
        }

        val ippHeader = IppCodec.buildPrintJobHeader(
            printerUri = printerUri,
            jobName = jobName,
            documentFormat = mimeType,
            copies = effectiveCopies,
            mediaKeyword = effectiveMedia,
            sidesKeyword = effectiveSides,
            colorModeKeyword = effectiveColor,
            printQuality = config.quality.ippValue,
            resolutionDpi = config.resolution.horizontalDpi to config.resolution.verticalDpi,
            orientationRequested = config.orientation.ippValue,
            mediaSource = effectiveTray,
            mediaType = effectiveMediaType,
            printScaling = printScaling
        )

        val payloadLen = payloadFile.length()
        val totalLen = ippHeader.size.toLong() + payloadLen
        var transferred = 0L

        val streamingBody = object : RequestBody() {
            override fun contentType(): MediaType = "application/ipp".toMediaType()
            override fun contentLength(): Long = totalLen

            override fun writeTo(sink: BufferedSink) {
                sink.write(ippHeader)
                transferred = ippHeader.size.toLong()
                onProgress(transferred, totalLen)

                val buf = ByteArray(16 * 1024)
                FileInputStream(payloadFile).use { input ->
                    while (true) {
                        if (isCancelled()) throw PrintError.Cancelled()
                        val read = input.read(buf)
                        if (read <= 0) break
                        sink.write(buf, 0, read)
                        transferred += read
                        onProgress(transferred, totalLen)
                    }
                }
                sink.flush()
            }
        }

        val request = Request.Builder()
            .url(url)
            .post(streamingBody)
            .header("Accept", "application/ipp")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw PrintError.PrinterRejectedJob(
                        "HTTP ${response.code}",
                        "Printer HTTP endpoint $url returned ${response.code} ${response.message}"
                    )
                }
                val body = response.body?.bytes() ?: ByteArray(0)
                if (body.size >= 8) {
                    val ippResp = IppCodec.decodeResponse(ByteArrayInputStream(body))
                    if (!ippResp.isSuccess) {
                        throw PrintError.PrinterRejectedJob(
                            ippResp.statusDescription,
                            "IPP Print-Job failed with ${ippResp.statusDescription}"
                        )
                    }
                    val remoteJobId = ippResp.jobAttr("job-id")?.firstInt()
                    return@withContext TransportResult(
                        bytesTransferred = payloadLen,
                        remoteJobId = remoteJobId,
                        detailMessage = "IPP Print-Job accepted (${ippResp.statusDescription})"
                    )
                }
                return@withContext TransportResult(
                    bytesTransferred = payloadLen,
                    detailMessage = "IPP Print-Job accepted (HTTP ${response.code})"
                )
            }
        } catch (e: PrintError) {
            throw e
        } catch (e: javax.net.ssl.SSLException) {
            val inspected = com.example.omniprint.security.TlsSecurityManager.inspectServerCertificate(printer.host, port)
            if (inspected != null) {
                throw PrintError.TlsUntrustedCertificate(
                    host = printer.host,
                    port = port,
                    sha256Fingerprint = inspected.sha256Fingerprint,
                    subjectDn = inspected.subjectDn,
                    issuerDn = inspected.issuerDn
                )
            }
            throw PrintError.TransportInterrupted(protocol, e.message ?: "TLS handshake error")
        } catch (e: Exception) {
            throw PrintError.TransportInterrupted(protocol, e.message ?: "IPP network error")
        }
    }

    suspend fun cancelRemoteJob(printer: DiscoveredPrinter, protocol: PrinterProtocol, remoteJobId: Int): Boolean =
        sendJobControlOp(printer, protocol) { uri -> IppCodec.buildCancelJobRequest(uri, remoteJobId) }

    suspend fun holdRemoteJob(printer: DiscoveredPrinter, protocol: PrinterProtocol, remoteJobId: Int): Boolean =
        sendJobControlOp(printer, protocol) { uri -> IppCodec.buildHoldJobRequest(uri, remoteJobId) }

    suspend fun releaseRemoteJob(printer: DiscoveredPrinter, protocol: PrinterProtocol, remoteJobId: Int): Boolean =
        sendJobControlOp(printer, protocol) { uri -> IppCodec.buildReleaseJobRequest(uri, remoteJobId) }

    private suspend fun sendJobControlOp(
        printer: DiscoveredPrinter,
        protocol: PrinterProtocol,
        buildRequestBytes: (printerUri: String) -> ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val useTls = protocol == PrinterProtocol.IPPS
            val port = printer.protocolPorts[protocol] ?: protocol.defaultPort
            val path = printer.resourcePath.trimStart('/').ifBlank { "ipp/print" }
            val httpScheme = if (useTls) "https" else "http"
            val ippScheme = if (useTls) "ipps" else "ipp"
            val url = "$httpScheme://${printer.host}:$port/$path"
            val printerUri = "$ippScheme://${printer.host}:$port/$path"
            val client = PrinterCapabilityDetector.buildOkHttpClient(useTls, printer.tlsTrustedSha256, printer.host)
            val payload = buildRequestBytes(printerUri)
            val req = Request.Builder()
                .url(url)
                .post(with(okhttp3.RequestBody) { payload.toRequestBody("application/ipp".toMediaType()) })
                .build()
            client.newCall(req).execute().use { resp -> resp.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * RAW TCP / JetDirect (Port 9100) Transport.
 */
class RawTcpTransport : PrintTransport {
    override val supportedProtocols: Set<PrinterProtocol> = setOf(PrinterProtocol.RAW_9100)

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
        val port = printer.protocolPorts[PrinterProtocol.RAW_9100] ?: 9100
        val total = payloadFile.length().coerceAtLeast(1L)
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(printer.host, port), 5000)
            socket.soTimeout = 30_000
            val out = socket.getOutputStream()
            val buf = ByteArray(16 * 1024)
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
            try {
                socket.shutdownOutput()
            } catch (_: Exception) {
            }
            TransportResult(
                bytesTransferred = sent,
                detailMessage = "Streamed $sent bytes via RAW TCP ${printer.host}:$port"
            )
        } catch (e: PrintError) {
            throw e
        } catch (e: Exception) {
            throw PrintError.TransportInterrupted(PrinterProtocol.RAW_9100, e.message ?: "TCP 9100 error")
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * RFC 1179 LPD / LPR (Port 515) Transport.
 */
class LpdTransport : PrintTransport {
    override val supportedProtocols: Set<PrinterProtocol> = setOf(PrinterProtocol.LPD)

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
        val port = printer.protocolPorts[PrinterProtocol.LPD] ?: 515
        val queue = printer.lpdQueue.ifBlank { "lp" }
        val jobSeq = ((System.currentTimeMillis() / 1000) % 999).toInt().toString().padStart(3, '0')
        val hostTag = "omniprint"
        val controlName = "cfA$jobSeq$hostTag"
        val dataName = "dfA$jobSeq$hostTag"
        val cleanTitle = jobName.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(64)

        val controlContent = buildString {
            append("H$hostTag\n")
            append("Pandroid\n")
            append("J$cleanTitle\n")
            append("l$dataName\n")
            append("U$dataName\n")
            append("N$cleanTitle\n")
        }.toByteArray(StandardCharsets.US_ASCII)

        val dataLen = payloadFile.length()
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(printer.host, port), 5000)
            socket.soTimeout = 30_000
            val out = socket.getOutputStream()
            val input = socket.getInputStream()

            fun expectAck(stage: String) {
                val ack = input.read()
                if (ack != 0) {
                    throw PrintError.PrinterRejectedJob("LPD NAK ($ack)", "LPD server rejected stage: $stage")
                }
            }

            // 1. Receive a printer job: \x02<queue>\n
            out.write("\u0002$queue\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            expectAck("receive-job")

            // 2. Send control file: \x02<len> <controlName>\n
            out.write("\u0002${controlContent.size} $controlName\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            expectAck("control-header")

            out.write(controlContent)
            out.write(0)
            out.flush()
            expectAck("control-body")

            // 3. Send data file: \x03<len> <dataName>\n
            out.write("\u0003$dataLen $dataName\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            expectAck("data-header")

            val buf = ByteArray(16 * 1024)
            var sent = 0L
            FileInputStream(payloadFile).use { fileIn ->
                while (true) {
                    if (isCancelled()) throw PrintError.Cancelled()
                    val read = fileIn.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    sent += read
                    onProgress(sent, dataLen.coerceAtLeast(1L))
                }
            }
            out.write(0)
            out.flush()
            expectAck("data-body")

            TransportResult(
                bytesTransferred = sent,
                detailMessage = "Accepted by LPD queue '$queue' on ${printer.host}:$port"
            )
        } catch (e: PrintError) {
            throw e
        } catch (e: Exception) {
            throw PrintError.TransportInterrupted(PrinterProtocol.LPD, e.message ?: "LPD protocol error")
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * USB Printer Class (Base Class 7) Bulk OUT Transfer Transport.
 */
class UsbTransport(
    private val context: Context
) : PrintTransport {
    override val supportedProtocols: Set<PrinterProtocol> = setOf(PrinterProtocol.USB)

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
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: throw PrintError.ConnectionFailed("USB", "USB Host service is unavailable on this device.")
        val deviceName = printer.usbDeviceName
            ?: throw PrintError.ConnectionFailed("USB", "No USB device path associated with printer.")
        val device = usbManager.deviceList[deviceName]
            ?: throw PrintError.ConnectionFailed(deviceName, "USB printer is disconnected.")

        if (!usbManager.hasPermission(device)) {
            throw PrintError.UsbPermissionDenied(printer.displayName)
        }

        val printerInterface = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_PRINTER }
            ?: throw PrintError.ConnectionFailed(deviceName, "No USB Printer Class (7) interface found.")

        var bulkOut: UsbEndpoint? = null
        for (i in 0 until printerInterface.endpointCount) {
            val ep = printerInterface.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT) {
                bulkOut = ep
                break
            }
        }
        val endpoint = bulkOut
            ?: throw PrintError.ConnectionFailed(deviceName, "USB printer has no Bulk OUT endpoint.")

        val connection = usbManager.openDevice(device)
            ?: throw PrintError.ConnectionFailed(deviceName, "Could not open USB device connection.")

        try {
            if (!connection.claimInterface(printerInterface, true)) {
                throw PrintError.ConnectionFailed(deviceName, "Failed to claim USB printer interface.")
            }

            val total = payloadFile.length().coerceAtLeast(1L)
            val chunkSize = endpoint.maxPacketSize.coerceIn(512, 16384)
            val buffer = ByteArray(chunkSize)
            var sent = 0L

            FileInputStream(payloadFile).use { input ->
                while (true) {
                    if (isCancelled()) throw PrintError.Cancelled()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val transferred = connection.bulkTransfer(endpoint, buffer, read, 15_000)
                    if (transferred < 0) {
                        throw PrintError.TransportInterrupted(
                            PrinterProtocol.USB,
                            "USB bulkTransfer failed at byte $sent."
                        )
                    }
                    sent += transferred
                    onProgress(sent, total)
                }
            }

            TransportResult(
                bytesTransferred = sent,
                detailMessage = "Transferred $sent bytes over USB Bulk OUT"
            )
        } finally {
            try {
                connection.releaseInterface(printerInterface)
                connection.close()
            } catch (_: Exception) {
            }
        }
    }
}
