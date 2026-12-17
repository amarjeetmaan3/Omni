package com.example.omniprint.sharing

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.example.omniprint.engine.PrintSubmissionRequest
import com.example.omniprint.engine.UniversalPrintEngine
import com.example.omniprint.ipp.IppCodec
import com.example.omniprint.ipp.IppOperation
import com.example.omniprint.ipp.IppRequestBuilder
import com.example.omniprint.ipp.IppTags
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintJobOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

data class PrinterSharingState(
    val isRunning: Boolean = false,
    val sharedPrinterId: String? = null,
    val sharedPrinterName: String = "",
    val listenPort: Int = 8631,
    val localIpAddress: String = "",
    val accessPin: String = "",
    val requirePin: Boolean = true,
    val acceptedRequestsCount: Int = 0,
    val lastClientInfo: String? = null
)

/**
 * Local Network Printer Sharing HTTP/IPP relay server with PIN/Bearer access control
 * and mDNS (_ipp._tcp) service registration.
 */
class PrinterSharingServer(
    private val context: Context,
    private val printEngine: UniversalPrintEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var nsdListener: NsdManager.RegistrationListener? = null

    private val _state = MutableStateFlow(
        PrinterSharingState(accessPin = generatePin())
    )
    val state: StateFlow<PrinterSharingState> = _state.asStateFlow()

    fun regeneratePin() {
        _state.value = _state.value.copy(accessPin = generatePin())
    }

    fun setRequirePin(require: Boolean) {
        _state.value = _state.value.copy(requirePin = require)
    }

    fun startSharing(printer: DiscoveredPrinter) {
        stopSharing()
        val socket = try {
            ServerSocket(8631)
        } catch (_: Exception) {
            ServerSocket(0)
        }
        serverSocket = socket
        val port = socket.localPort
        val localIp = resolveLanIpv4Address() ?: "127.0.0.1"
        val pin = _state.value.accessPin.ifBlank { generatePin() }

        _state.value = _state.value.copy(
            isRunning = true,
            sharedPrinterId = printer.id,
            sharedPrinterName = printer.effectiveName,
            listenPort = port,
            localIpAddress = localIp,
            accessPin = pin,
            lastClientInfo = "Listening on $localIp:$port"
        )

        registerNsdService(printer.effectiveName, port)

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    launch { handleClient(client, printer) }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }
    }

    fun stopSharing() {
        unregisterNsdService()
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.value = _state.value.copy(
            isRunning = false,
            lastClientInfo = "Sharing stopped"
        )
    }

    private fun handleClient(socket: Socket, sharedPrinter: DiscoveredPrinter) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val input = sock.getInputStream()
            val out = sock.getOutputStream()

            val headers = readHttpHeaders(input) ?: return
            val firstLineParts = headers.requestLine.split(" ")
            if (firstLineParts.size < 2) {
                writeHttpResponse(out, 400, "Bad Request", "text/plain", "Malformed request".toByteArray())
                return
            }
            val method = firstLineParts[0].uppercase()
            val path = firstLineParts[1]

            val currentState = _state.value
            if (method == "GET" && path.startsWith("/status")) {
                val json = """{"printer":"${sharedPrinter.effectiveName.replace("\"", "")}","requirePin":${currentState.requirePin},"port":${currentState.listenPort}}"""
                writeHttpResponse(out, 200, "OK", "application/json", json.toByteArray(StandardCharsets.UTF_8))
                return
            }

            if (currentState.requirePin && !isAuthorized(headers.headers, path, currentState.accessPin)) {
                writeHttpResponse(
                    out,
                    401,
                    "Unauthorized",
                    "text/plain",
                    "Missing or invalid OmniPrint sharing PIN (Authorization: Bearer <PIN> or X-OmniPrint-Pin header).".toByteArray()
                )
                return
            }

            val contentLength = headers.headers["content-length"]?.toIntOrNull()?.coerceIn(0, 64 * 1024 * 1024) ?: 0
            val bodyBytes = ByteArray(contentLength)
            var totalRead = 0
            while (totalRead < contentLength) {
                val r = input.read(bodyBytes, totalRead, contentLength - totalRead)
                if (r <= 0) break
                totalRead += r
            }
            val payload = if (totalRead == contentLength) bodyBytes else bodyBytes.copyOf(totalRead)
            val contentType = headers.headers["content-type"]?.lowercase() ?: ""

            if (contentType.contains("application/ipp")) {
                handleIppPayload(out, sock.inetAddress.hostAddress ?: "client", sharedPrinter, payload)
            } else if (method == "POST" && (contentType.contains("pdf") || path.startsWith("/print"))) {
                val isPdf = payload.size >= 4 && String(payload, 0, 4, StandardCharsets.US_ASCII) == "%PDF"
                val tmp = File.createTempFile("omniprint_shared_", if (isPdf) ".pdf" else ".png", context.cacheDir)
                FileOutputStream(tmp).use { it.write(payload) }
                enqueueSharedDocument(sharedPrinter, tmp, isPdf, "Shared Job (${sock.inetAddress.hostAddress})")
                writeHttpResponse(out, 202, "Accepted", "application/json", """{"accepted":true}""".toByteArray())
            } else {
                writeHttpResponse(out, 405, "Method Not Allowed", "text/plain", "Send application/ipp or application/pdf POST.".toByteArray())
            }
        }
    }

    private fun handleIppPayload(
        out: java.io.OutputStream,
        clientIp: String,
        sharedPrinter: DiscoveredPrinter,
        ippBytes: ByteArray
    ) {
        if (ippBytes.size < 8) {
            writeHttpResponse(out, 400, "Bad Request", "text/plain", "Invalid IPP packet".toByteArray())
            return
        }
        val opId = ((ippBytes[2].toInt() and 0xFF) shl 8) or (ippBytes[3].toInt() and 0xFF)
        val reqId = ((ippBytes[4].toInt() and 0xFF) shl 24) or
            ((ippBytes[5].toInt() and 0xFF) shl 16) or
            ((ippBytes[6].toInt() and 0xFF) shl 8) or
            (ippBytes[7].toInt() and 0xFF)

        if (opId == IppOperation.GET_PRINTER_ATTRIBUTES) {
            val resp = buildSimpleIppAttributesResponse(reqId, sharedPrinter)
            writeHttpResponse(out, 200, "OK", "application/ipp", resp)
            return
        }

        if (opId == IppOperation.PRINT_JOB) {
            val docOffset = findIppDocumentStartOffset(ippBytes)
            val docBytes = if (docOffset in 8 until ippBytes.size) {
                ippBytes.copyOfRange(docOffset, ippBytes.size)
            } else ByteArray(0)
            if (docBytes.isEmpty()) {
                writeHttpResponse(out, 400, "Bad Request", "text/plain", "Empty IPP print payload".toByteArray())
                return
            }
            val isPdf = docBytes.size >= 4 && String(docBytes, 0, 4, StandardCharsets.US_ASCII) == "%PDF"
            val tmp = File.createTempFile("omniprint_shared_", if (isPdf) ".pdf" else ".bin", context.cacheDir)
            FileOutputStream(tmp).use { it.write(docBytes) }
            enqueueSharedDocument(sharedPrinter, tmp, isPdf, "LAN Print from $clientIp")
            val resp = IppRequestBuilder(0x0000, reqId)
                .beginGroup(IppTags.OPERATION_ATTRIBUTES)
                .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
                .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
                .beginGroup(IppTags.JOB_ATTRIBUTES)
                .addIntAttr(IppTags.INTEGER, "job-id", (_state.value.acceptedRequestsCount + 1))
                .addIntAttr(IppTags.ENUM, "job-state", 5)
                .build()
            writeHttpResponse(out, 200, "OK", "application/ipp", resp)
            return
        }

        val okResp = IppRequestBuilder(0x0000, reqId)
            .beginGroup(IppTags.OPERATION_ATTRIBUTES)
            .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
            .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
            .build()
        writeHttpResponse(out, 200, "OK", "application/ipp", okResp)
    }

    private fun enqueueSharedDocument(
        printer: DiscoveredPrinter,
        file: File,
        isPdf: Boolean,
        title: String
    ) {
        val nextCount = _state.value.acceptedRequestsCount + 1
        _state.value = _state.value.copy(
            acceptedRequestsCount = nextCount,
            lastClientInfo = "Received $title (${file.length() / 1024} KB)"
        )
        scope.launch {
            try {
                printEngine.submitJob(
                    PrintSubmissionRequest(
                        document = PrintDocumentSource.LocalFile(file, isPdf = isPdf, displayName = title),
                        printerId = printer.id,
                        config = PrintJobConfig(),
                        origin = PrintJobOrigin.SHARED_NETWORK_CLIENT
                    )
                )
            } finally {
                runCatching { file.delete() }
            }
        }
    }

    private fun findIppDocumentStartOffset(ippBytes: ByteArray): Int {
        var idx = 8
        val data = DataInputStream(ByteArrayInputStream(ippBytes, 8, ippBytes.size - 8))
        try {
            while (idx < ippBytes.size) {
                val tag = data.readUnsignedByte()
                idx++
                if (tag == IppTags.END_OF_ATTRIBUTES) return idx
                if (tag in 0x00..0x0F) continue
                val nameLen = data.readUnsignedShort()
                idx += 2
                data.skipBytes(nameLen)
                idx += nameLen
                val valLen = data.readUnsignedShort()
                idx += 2
                data.skipBytes(valLen)
                idx += valLen
            }
        } catch (_: EOFException) {
        }
        return -1
    }

    private fun buildSimpleIppAttributesResponse(requestId: Int, printer: DiscoveredPrinter): ByteArray {
        return IppRequestBuilder(0x0000, requestId)
            .beginGroup(IppTags.OPERATION_ATTRIBUTES)
            .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
            .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
            .beginGroup(IppTags.PRINTER_ATTRIBUTES)
            .addStringAttr(IppTags.NAME_WITHOUT_LANGUAGE, "printer-name", printer.effectiveName)
            .addStringAttr(IppTags.TEXT_WITHOUT_LANGUAGE, "printer-make-and-model", "${printer.manufacturer} ${printer.model}")
            .addIntAttr(IppTags.ENUM, "printer-state", if (printer.isOnline) 3 else 5)
            .addMultiStringAttr(IppTags.MIME_MEDIA_TYPE, "document-format-supported", listOf("application/pdf", "image/pwg-raster"))
            .build()
    }

    private fun isAuthorized(headers: Map<String, String>, path: String, expectedPin: String): Boolean {
        val bearer = headers["authorization"]?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
        val pinHeader = headers["x-omniprint-pin"]?.trim()
        val queryPin = Regex("""[?&]pin=([^&]+)""").find(path)?.groupValues?.get(1)
        val candidate = bearer ?: pinHeader ?: queryPin ?: return false
        return MessageDigest.isEqual(
            expectedPin.toByteArray(StandardCharsets.UTF_8),
            candidate.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private data class HttpHeaderBlock(val requestLine: String, val headers: Map<String, String>)

    private fun readHttpHeaders(input: InputStream): HttpHeaderBlock? {
        val buf = java.io.ByteArrayOutputStream()
        var prev4 = 0
        while (buf.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            prev4 = (prev4 shl 8) or (b and 0xFF)
            if (prev4 == 0x0D0A0D0A) break
        }
        val lines = String(buf.toByteArray(), StandardCharsets.US_ASCII).split("\r\n")
        if (lines.isEmpty() || lines[0].isBlank()) return null
        val headersMap = linkedMapOf<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                headersMap[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        return HttpHeaderBlock(lines[0], headersMap)
    }

    private fun writeHttpResponse(
        out: java.io.OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray
    ) {
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun registerNsdService(printerName: String, port: Int) {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "OmniPrint ${printerName.take(24)}"
            serviceType = "_ipp._tcp."
            setPort(port)
            setAttribute("rp", "ipp/print")
            setAttribute("ty", printerName)
            setAttribute("pdl", "application/pdf,image/pwg-raster")
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        nsdListener = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun unregisterNsdService() {
        val listener = nsdListener ?: return
        nsdListener = null
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        runCatching { nsd.unregisterService(listener) }
    }

    private fun resolveLanIpv4Address(): String? {
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { addr -> addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull()
    }

    private fun generatePin(): String {
        val num = 100000 + SecureRandom().nextInt(900000)
        return num.toString()
    }
}
