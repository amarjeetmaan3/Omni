package com.example.omniprint.scanner

import android.content.Context
import android.net.Uri
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.security.TlsSecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

enum class ScanInputSource(val label: String, val esclValue: String) {
    PLATEN("Flatbed (Platen)", "Platen"),
    ADF("Auto Document Feeder (ADF)", "Feeder")
}

enum class ScanColorMode(val label: String, val esclValue: String) {
    COLOR("Color (24-bit RGB)", "RGB24"),
    GRAYSCALE("Grayscale (8-bit)", "Grayscale8"),
    BLACK_AND_WHITE("Black & White", "BlackAndWhite1")
}

enum class ScanOutputFormat(val label: String, val mimeType: String, val extension: String) {
    JPEG("JPEG Image", "image/jpeg", "jpg"),
    PDF("PDF Document", "application/pdf", "pdf")
}

data class ScannerCapabilitiesInfo(
    val endpointUrl: String,
    val makeAndModel: String,
    val supportedResolutions: List<Int>,
    val supportedColorModes: List<ScanColorMode>,
    val supportedFormats: List<ScanOutputFormat>,
    val supportsAdf: Boolean,
    val maxWidthPx: Int = 2550,
    val maxHeightPx: Int = 3508
)

data class ScannedDocumentResult(
    val file: File,
    val mimeType: String,
    val isPdf: Boolean,
    val resolutionDpi: Int,
    val colorMode: ScanColorMode
)

/**
 * Standard eSCL (AirScan / Mopria Scan) client for multifunction printers (MFPs).
 * Supports capability probing (/eSCL/ScannerCapabilities), job submission (/eSCL/ScanJobs),
 * and document retrieval (/NextDocument) over HTTP/HTTPS.
 */
class EsclScannerClient(
    private val context: Context
) {
    suspend fun detectScannerCapabilities(printer: DiscoveredPrinter): ScannerCapabilitiesInfo? =
        withContext(Dispatchers.IO) {
            val candidates = linkedSetOf<String>()
            printer.scannerEndpointUrl?.let { candidates.add(it.trimEnd('/')) }
            if (printer.host.isNotBlank()) {
                candidates.add("https://${printer.host}:443/eSCL")
                candidates.add("http://${printer.host}:80/eSCL")
                candidates.add("http://${printer.host}:8080/eSCL")
                candidates.add("https://${printer.host}:631/eSCL")
                candidates.add("http://${printer.host}:631/eSCL")
            }

            for (baseUrl in candidates) {
                val client = TlsSecurityManager.buildClient(
                    pinnedSha256 = if (baseUrl.startsWith("https")) printer.tlsTrustedSha256 else null,
                    expectedHost = printer.host
                )
                try {
                    val req = Request.Builder()
                        .url("$baseUrl/ScannerCapabilities")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val bytes = resp.body?.bytes() ?: return@use
                        if (bytes.isEmpty()) return@use
                        return@withContext parseScannerCapabilitiesXml(
                            endpointUrl = baseUrl,
                            fallbackName = printer.effectiveName,
                            xmlBytes = bytes
                        )
                    }
                } catch (_: Exception) {
                }
            }
            null
        }

    suspend fun performScan(
        printer: DiscoveredPrinter,
        capabilities: ScannerCapabilitiesInfo,
        resolutionDpi: Int,
        colorMode: ScanColorMode,
        outputFormat: ScanOutputFormat,
        inputSource: ScanInputSource
    ): ScannedDocumentResult = withContext(Dispatchers.IO) {
        val baseUrl = capabilities.endpointUrl.trimEnd('/')
        val client = TlsSecurityManager.buildClient(
            pinnedSha256 = if (baseUrl.startsWith("https")) printer.tlsTrustedSha256 else null,
            expectedHost = printer.host
        )

        val scanXml = buildScanSettingsXml(
            resolutionDpi = resolutionDpi,
            colorMode = colorMode,
            mimeType = outputFormat.mimeType,
            inputSource = inputSource,
            width300ths = 2550,
            height300ths = 3300
        )

        val postReq = Request.Builder()
            .url("$baseUrl/ScanJobs")
            .post(scanXml.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()

        val jobLocation = client.newCall(postReq).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 201) {
                throw IllegalStateException("Scanner rejected scan job (HTTP ${resp.code} ${resp.message}).")
            }
            resp.header("Location")
                ?: throw IllegalStateException("Scanner accepted scan job without returning a Location URI.")
        }

        val docUrl = if (jobLocation.startsWith("http")) {
            "${jobLocation.trimEnd('/')}/NextDocument"
        } else {
            val hostRoot = Regex("""^https?://[^/]+""").find(baseUrl)?.value ?: baseUrl
            "$hostRoot/${jobLocation.trimStart('/').trimEnd('/')}/NextDocument"
        }

        // Poll /NextDocument briefly while scanner warms up and feeds sheet
        var downloadedBytes: ByteArray? = null
        repeat(15) { attempt ->
            val getReq = Request.Builder().url(docUrl).get().build()
            client.newCall(getReq).execute().use { resp ->
                when {
                    resp.isSuccessful -> {
                        downloadedBytes = resp.body?.bytes()
                        return@repeat
                    }
                    resp.code == 503 || resp.code == 202 -> {
                        delay(800L)
                    }
                    resp.code == 404 && attempt > 1 -> {
                        throw IllegalStateException("Scanner returned no document (HTTP 404 — check paper in platen/ADF).")
                    }
                    else -> {
                        throw IllegalStateException("Failed to fetch scanned page (HTTP ${resp.code}).")
                    }
                }
            }
            if (downloadedBytes != null) return@repeat
        }

        val bytes = downloadedBytes
            ?: throw IllegalStateException("Timed out waiting for scanned document from ${printer.effectiveName}.")

        val outFile = File.createTempFile("omniprint_scan_", ".${outputFormat.extension}", context.cacheDir)
        FileOutputStream(outFile).use { it.write(bytes) }

        ScannedDocumentResult(
            file = outFile,
            mimeType = outputFormat.mimeType,
            isPdf = outputFormat == ScanOutputFormat.PDF,
            resolutionDpi = resolutionDpi,
            colorMode = colorMode
        )
    }

    suspend fun saveToSafUri(sourceFile: File, destUri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            } != null
        } catch (_: Exception) {
            false
        }
    }

    internal fun buildScanSettingsXml(
        resolutionDpi: Int,
        colorMode: ScanColorMode,
        mimeType: String,
        inputSource: ScanInputSource,
        width300ths: Int,
        height300ths: Int
    ): String {
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <scan:ScanSettings xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03"
                               xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm">
              <pwg:Version>2.5</pwg:Version>
              <scan:Intent>Document</scan:Intent>
              <pwg:ScanRegions>
                <pwg:ScanRegion>
                  <pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>
                  <pwg:XOffset>0</pwg:XOffset>
                  <pwg:YOffset>0</pwg:YOffset>
                  <pwg:Width>$width300ths</pwg:Width>
                  <pwg:Height>$height300ths</pwg:Height>
                </pwg:ScanRegion>
              </pwg:ScanRegions>
              <pwg:InputSource>${inputSource.esclValue}</pwg:InputSource>
              <scan:DocumentFormatExt>$mimeType</scan:DocumentFormatExt>
              <scan:XResolution>$resolutionDpi</scan:XResolution>
              <scan:YResolution>$resolutionDpi</scan:YResolution>
              <scan:ColorMode>${colorMode.esclValue}</scan:ColorMode>
            </scan:ScanSettings>
        """.trimIndent()
    }

    internal fun parseScannerCapabilitiesXml(
        endpointUrl: String,
        fallbackName: String,
        xmlBytes: ByteArray
    ): ScannerCapabilitiesInfo {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        val root = doc.documentElement

        val model = collectTexts(root, "MakeAndModel").firstOrNull()?.takeIf { it.isNotBlank() } ?: fallbackName
        val xResolutions = collectTexts(root, "XResolution").mapNotNull { it.toIntOrNull() }
            .filter { it in 75..2400 }.distinct().sorted()
            .ifEmpty { listOf(150, 300, 600) }

        val rawColorModes = collectTexts(root, "ColorMode").map { it.lowercase() }
        val colors = buildList {
            if (rawColorModes.any { it.contains("rgb") || it.contains("color") } || rawColorModes.isEmpty()) add(ScanColorMode.COLOR)
            if (rawColorModes.any { it.contains("gray") } || rawColorModes.isEmpty()) add(ScanColorMode.GRAYSCALE)
            if (rawColorModes.any { it.contains("black") || it.contains("binary") }) add(ScanColorMode.BLACK_AND_WHITE)
        }

        val rawFormats = (collectTexts(root, "DocumentFormat") + collectTexts(root, "DocumentFormatExt"))
            .map { it.lowercase() }
        val formats = buildList {
            if (rawFormats.any { it.contains("pdf") } || rawFormats.isEmpty()) add(ScanOutputFormat.PDF)
            if (rawFormats.any { it.contains("jpeg") || it.contains("jpg") } || rawFormats.isEmpty()) add(ScanOutputFormat.JPEG)
        }

        val supportsAdf = hasElement(root, "Adf")

        return ScannerCapabilitiesInfo(
            endpointUrl = endpointUrl,
            makeAndModel = model,
            supportedResolutions = xResolutions,
            supportedColorModes = colors,
            supportedFormats = formats,
            supportsAdf = supportsAdf
        )
    }

    private fun collectTexts(root: Element, localName: String): List<String> {
        val out = mutableListOf<String>()
        fun walk(el: Element) {
            val local = el.localName ?: el.nodeName.substringAfter(':')
            if (local == localName) {
                el.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
            }
            var c = el.firstChild
            while (c != null) {
                if (c.nodeType == Node.ELEMENT_NODE) walk(c as Element)
                c = c.nextSibling
            }
        }
        walk(root)
        return out
    }

    private fun hasElement(root: Element, localName: String): Boolean {
        val local = root.localName ?: root.nodeName.substringAfter(':')
        if (local == localName) return true
        var c = root.firstChild
        while (c != null) {
            if (c.nodeType == Node.ELEMENT_NODE && hasElement(c as Element, localName)) return true
            c = c.nextSibling
        }
        return false
    }
}
