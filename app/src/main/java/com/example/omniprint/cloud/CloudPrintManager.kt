package com.example.omniprint.cloud

import android.content.Context
import android.util.Base64
import com.example.omniprint.data.CloudEndpointEntity
import com.example.omniprint.data.CloudEndpointRepository
import com.example.omniprint.discovery.PrinterDiscoveryManager
import com.example.omniprint.model.CapabilityVerificationMethod
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.CloudEndpointConfig
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterCategory
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import com.example.omniprint.security.CryptoHelper
import com.example.omniprint.security.TlsSecurityManager
import com.example.omniprint.transport.PrintTransport
import com.example.omniprint.transport.TransportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Encrypted Cloud Print Gateway & Remote Relay manager.
 * Stores endpoint tokens inside Android KeyStore AES-256-GCM (never plaintext in Room),
 * requires HTTPS transport, and optionally encrypts document payloads end-to-end with AES-256-GCM.
 */
class CloudPrintManager(
    private val context: Context,
    private val repository: CloudEndpointRepository,
    private val discoveryManager: PrinterDiscoveryManager
) {
    val endpoints: Flow<List<CloudEndpointConfig>> = repository.observeAll().map { entities ->
        entities.map { entity ->
            CloudEndpointConfig(
                id = entity.id,
                name = entity.name,
                baseUrl = entity.baseUrl,
                authScheme = entity.authScheme,
                username = entity.username,
                hasToken = !CryptoHelper.loadSecretToken(context, tokenKey(entity.id)).isNullOrBlank(),
                encryptPayloads = entity.encryptPayloads,
                isConnected = entity.isConnected,
                lastSyncMs = entity.lastSyncMs,
                lastError = entity.lastError
            )
        }
    }

    suspend fun addOrUpdateEndpoint(
        name: String,
        rawUrl: String,
        authScheme: String,
        username: String,
        secretToken: String,
        encryptPayloads: Boolean,
        existingId: String? = null
    ): Result<CloudEndpointConfig> = withContext(Dispatchers.IO) {
        val cleanUrl = rawUrl.trim().trimEnd('/')
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalArgumentException("Cloud Print Relay requires an encrypted https:// endpoint URL.")
            )
        }
        val id = existingId ?: "cloud_${UUID.randomUUID().toString().take(8)}"
        if (secretToken.isNotBlank()) {
            CryptoHelper.saveSecretToken(context, tokenKey(id), secretToken.trim())
        }
        val entity = CloudEndpointEntity(
            id = id,
            name = name.ifBlank { URI(cleanUrl).host ?: "Cloud Relay" },
            baseUrl = cleanUrl,
            authScheme = authScheme,
            username = username.trim(),
            encryptPayloads = encryptPayloads,
            isConnected = false,
            lastSyncMs = 0L,
            lastError = null
        )
        repository.upsert(entity)
        syncEndpointPrinters(id)
    }

    suspend fun deleteEndpoint(endpointId: String) = withContext(Dispatchers.IO) {
        CryptoHelper.deleteSecretToken(context, tokenKey(endpointId))
        repository.delete(endpointId)
        discoveryManager.printers.value
            .filter { it.cloudEndpointId == endpointId }
            .forEach { discoveryManager.removePrinter(it.id) }
    }

    suspend fun registerManualCloudPrinter(
        endpointId: String,
        remotePrinterId: String,
        printerName: String,
        supportsColor: Boolean,
        supportsDuplex: Boolean
    ) {
        val ep = repository.getOnce(endpointId) ?: return
        val host = runCatching { URI(ep.baseUrl).host }.getOrNull() ?: "cloud"
        val printer = DiscoveredPrinter(
            id = "cloud_${endpointId}_${remotePrinterId.replace(Regex("[^A-Za-z0-9_-]"), "_")}",
            displayName = printerName.ifBlank { remotePrinterId },
            manufacturer = ManufacturerNormalizer.detectManufacturer(printerName),
            model = printerName,
            host = host,
            protocolPorts = mapOf(PrinterProtocol.CLOUD_HTTPS to 443),
            cloudEndpointUrl = ep.baseUrl,
            cloudRemotePrinterId = remotePrinterId,
            cloudEndpointId = endpointId,
            discoverySources = setOf(DiscoverySource.CLOUD),
            capabilities = PrinterCapabilities(
                verificationState = CapabilityVerificationState.VERIFIED,
                verificationMethod = CapabilityVerificationMethod.CLOUD_GATEWAY_API,
                category = PrinterCategory.CLOUD,
                supportedLanguages = setOf(PrinterLanguage.PDF, PrinterLanguage.PWG_RASTER),
                supportedMimeTypes = setOf("application/pdf", "image/pwg-raster"),
                paperSizes = listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER, PaperSizeSpec.LEGAL),
                defaultPaperSize = PaperSizeSpec.A4,
                resolutions = listOf(PrintResolutionSpec.DPI_300, PrintResolutionSpec.DPI_600),
                defaultResolution = PrintResolutionSpec.DPI_300,
                supportsColor = supportsColor,
                supportsMonochrome = true,
                supportsDuplexLongEdge = supportsDuplex,
                maxCopies = 99,
                makeAndModel = printerName,
                verifiedAtEpochMs = System.currentTimeMillis(),
                diagnosticNotes = listOf("Registered via encrypted Cloud Relay ${ep.baseUrl}")
            ),
            isOnline = true
        )
        discoveryManager.registerExternalPrinter(printer)
        repository.upsert(ep.copy(isConnected = true, lastSyncMs = System.currentTimeMillis(), lastError = null))
    }

    suspend fun syncEndpointPrinters(endpointId: String): Result<CloudEndpointConfig> = withContext(Dispatchers.IO) {
        val ep = repository.getOnce(endpointId)
            ?: return@withContext Result.failure(IllegalStateException("Cloud endpoint not found."))
        val secret = CryptoHelper.loadSecretToken(context, tokenKey(endpointId))
        val client = TlsSecurityManager.buildClient()
        val reqBuilder = Request.Builder().url("${ep.baseUrl}/api/v1/printers").get()
        applyAuthHeader(reqBuilder, ep.authScheme, ep.username, secret)

        try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = "Relay HTTP ${resp.code} ${resp.message}"
                    repository.upsert(ep.copy(isConnected = false, lastError = err))
                    return@withContext Result.failure(IllegalStateException(err))
                }
                val body = resp.body?.string().orEmpty()
                val arr = parsePrinterListJson(body)
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val remoteId = item.optString("id").ifBlank { "remote_$i" }
                    val pName = item.optString("name", remoteId)
                    registerManualCloudPrinter(
                        endpointId = ep.id,
                        remotePrinterId = remoteId,
                        printerName = pName,
                        supportsColor = item.optBoolean("color", true),
                        supportsDuplex = item.optBoolean("duplex", false)
                    )
                }
                val updated = ep.copy(isConnected = true, lastSyncMs = System.currentTimeMillis(), lastError = null)
                repository.upsert(updated)
                Result.success(
                    CloudEndpointConfig(
                        id = updated.id,
                        name = updated.name,
                        baseUrl = updated.baseUrl,
                        authScheme = updated.authScheme,
                        username = updated.username,
                        hasToken = !secret.isNullOrBlank(),
                        encryptPayloads = updated.encryptPayloads,
                        isConnected = true,
                        lastSyncMs = updated.lastSyncMs,
                        lastError = null
                    )
                )
            }
        } catch (e: Exception) {
            val err = e.message ?: "Cloud connection error"
            repository.upsert(ep.copy(isConnected = false, lastError = err))
            Result.failure(e)
        }
    }

    private fun parsePrinterListJson(raw: String): JSONArray {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) return JSONArray(trimmed)
        if (trimmed.startsWith("{")) {
            val obj = JSONObject(trimmed)
            return obj.optJSONArray("printers") ?: JSONArray()
        }
        return JSONArray()
    }

    companion object {
        fun tokenKey(endpointId: String): String = "cloud_token_$endpointId"

        fun applyAuthHeader(builder: Request.Builder, scheme: String, username: String, secret: String?) {
            if (secret.isNullOrBlank()) return
            if (scheme.equals("Basic", ignoreCase = true)) {
                val raw = "$username:$secret".toByteArray(StandardCharsets.UTF_8)
                builder.header("Authorization", "Basic ${Base64.encodeToString(raw, Base64.NO_WRAP)}")
            } else {
                builder.header("Authorization", "Bearer $secret")
            }
        }
    }
}

/**
 * Authenticated, TLS + optional AES-256-GCM encrypted remote print job submission transport.
 */
class CloudPrintTransport(
    private val context: Context,
    private val repository: CloudEndpointRepository
) : PrintTransport {
    override val supportedProtocols: Set<PrinterProtocol> = setOf(PrinterProtocol.CLOUD_HTTPS)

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
        val endpointId = printer.cloudEndpointId
            ?: throw PrintError.ConnectionFailed("Cloud", "Printer is missing cloud endpoint configuration.")
        val baseUrl = (printer.cloudEndpointUrl ?: repository.getOnce(endpointId)?.baseUrl)?.trimEnd('/')
            ?: throw PrintError.ConnectionFailed("Cloud", "Cloud relay URL unavailable.")
        if (!baseUrl.startsWith("https://", ignoreCase = true)) {
            throw PrintError.ConnectionFailed("Cloud", "Cloud printing requires HTTPS TLS encryption.")
        }
        val ep = repository.getOnce(endpointId)
        val secret = CryptoHelper.loadSecretToken(context, CloudPrintManager.tokenKey(endpointId))
            ?.takeIf { it.isNotBlank() }
            ?: throw PrintError.ConnectionFailed("Cloud", "Cloud authentication token is missing. Re-enter credentials.")

        if (isCancelled()) throw PrintError.Cancelled()
        val rawBytes = payloadFile.readBytes()
        val shouldEncrypt = ep?.encryptPayloads ?: true
        val wireBytes = if (shouldEncrypt) {
            CryptoHelper.encryptPayloadAesGcm(rawBytes, secret)
        } else {
            rawBytes
        }
        onProgress(wireBytes.size / 2L, wireBytes.size.toLong())

        val remoteId = printer.cloudRemotePrinterId ?: printer.id
        val url = "$baseUrl/api/v1/printers/$remoteId/jobs"
        val client = TlsSecurityManager.buildClient(pinnedSha256 = printer.tlsTrustedSha256, expectedHost = printer.host)
        val reqBuilder = Request.Builder()
            .url(url)
            .post(wireBytes.toRequestBody((if (shouldEncrypt) "application/octet-stream" else mimeType).toMediaType()))
            .header("X-OmniPrint-Job-Name", jobName.take(120))
            .header("X-OmniPrint-Document-Format", mimeType)
            .header("X-OmniPrint-Copies", config.copies.toString())
            .header("X-OmniPrint-Color-Mode", config.colorMode.ippKeyword)
            .header("X-OmniPrint-Duplex", config.duplexMode.ippKeyword)
            .header("X-OmniPrint-Encryption", if (shouldEncrypt) "AES-256-GCM" else "TLS-ONLY")
        CloudPrintManager.applyAuthHeader(reqBuilder, ep?.authScheme ?: "Bearer", ep?.username.orEmpty(), secret)

        try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw PrintError.PrinterRejectedJob("HTTP ${resp.code}", "Cloud relay $url returned ${resp.code} ${resp.message}")
                }
                onProgress(wireBytes.size.toLong(), wireBytes.size.toLong())
                TransportResult(
                    bytesTransferred = wireBytes.size.toLong(),
                    detailMessage = "Submitted ${if (shouldEncrypt) "AES-256-GCM encrypted " else ""}job to Cloud Relay"
                )
            }
        } catch (e: PrintError) {
            throw e
        } catch (e: Exception) {
            throw PrintError.TransportInterrupted(PrinterProtocol.CLOUD_HTTPS, e.message ?: "Cloud relay error")
        }
    }
}
