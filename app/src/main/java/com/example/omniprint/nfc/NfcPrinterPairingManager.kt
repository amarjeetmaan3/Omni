package com.example.omniprint.nfc

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.os.Build
import java.nio.charset.StandardCharsets

sealed class NfcParsedPrinterTarget {
    data class NetworkPrinter(val hostOrUrl: String, val port: Int?, val resourcePath: String) : NfcParsedPrinterTarget()
    data class BluetoothPrinter(val macAddress: String, val deviceName: String?) : NfcParsedPrinterTarget()
    data class WifiDirectPrinter(val ssidOrAddress: String) : NfcParsedPrinterTarget()
}

data class NfcHardwareStatus(
    val isSupported: Boolean,
    val isEnabled: Boolean
)

/**
 * Handles NFC printer tap-to-pair discovery (IPP/IPPS URIs, RAW socket URLs, Bluetooth OOB tags,
 * and plain-text printer endpoints) with clean fallback reporting when NFC hardware is absent.
 */
object NfcPrinterPairingManager {

    private val URI_PREFIXES = arrayOf(
        "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
        "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://",
        "nfs://", "ftp://", "dav://", "news:", "telnet://", "imap:", "rtsp://", "urn:",
        "pop:", "sip:", "sips:", "tftp:", "btspp://", "btl2cap://", "btgoep://",
        "tcpobex://", "irdaobex://", "file://", "urn:epc:id:", "urn:epc:tag:",
        "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:"
    )

    fun hardwareStatus(context: Context): NfcHardwareStatus {
        val adapter = NfcAdapter.getDefaultAdapter(context)
        return NfcHardwareStatus(
            isSupported = adapter != null,
            isEnabled = adapter?.isEnabled == true
        )
    }

    fun enableForegroundDispatch(activity: Activity) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        if (!adapter.isEnabled) return
        val intent = Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getActivity(activity, 0, intent, flags)
        runCatching { adapter.enableForegroundDispatch(activity, pendingIntent, null, null) }
    }

    fun disableForegroundDispatch(activity: Activity) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        runCatching { adapter.disableForegroundDispatch(activity) }
    }

    fun parseIntent(intent: Intent?): NfcParsedPrinterTarget? {
        if (intent == null) return null
        val action = intent.action
        if (action != NfcAdapter.ACTION_NDEF_DISCOVERED &&
            action != NfcAdapter.ACTION_TECH_DISCOVERED &&
            action != NfcAdapter.ACTION_TAG_DISCOVERED &&
            action != Intent.ACTION_VIEW
        ) {
            return null
        }

        // Handle direct URI launch (e.g., ipp:// or ipps:// NDEF Android intent)
        intent.dataString?.let { uriStr ->
            parsePayloadString(uriStr)?.let { return it }
        }

        val rawMsgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
        } ?: return null

        for (raw in rawMsgs) {
            val msg = raw as? NdefMessage ?: continue
            for (record in msg.records) {
                parseNdefRecord(record)?.let { return it }
            }
        }
        return null
    }

    private fun parseNdefRecord(record: NdefRecord): NfcParsedPrinterTarget? {
        val payload = record.payload
        // Check Bluetooth Easy Pairing OOB MIME record
        if (record.tnf == NdefRecord.TNF_MIME_MEDIA) {
            val mime = String(record.type, StandardCharsets.US_ASCII).lowercase()
            if (mime.contains("bluetooth.ep.oob") && payload.size >= 8) {
                // Bytes 2..7 contain 6-byte BD_ADDR in little-endian order
                val mac = (7 downTo 2).joinToString(":") { "%02X".format(payload[it].toInt() and 0xFF) }
                return NfcParsedPrinterTarget.BluetoothPrinter(mac, null)
            }
        }

        if (record.tnf == NdefRecord.TNF_WELL_KNOWN && record.type.contentEquals(NdefRecord.RTD_URI) && payload.isNotEmpty()) {
            val prefixCode = payload[0].toInt() and 0xFF
            val prefix = if (prefixCode in URI_PREFIXES.indices) URI_PREFIXES[prefixCode] else ""
            val body = String(payload, 1, payload.size - 1, StandardCharsets.UTF_8)
            return parsePayloadString(prefix + body)
        }

        if (record.tnf == NdefRecord.TNF_WELL_KNOWN && record.type.contentEquals(NdefRecord.RTD_TEXT) && payload.size > 1) {
            val langLen = payload[0].toInt() and 0x3F
            val textStart = (1 + langLen).coerceAtMost(payload.size)
            val text = String(payload, textStart, payload.size - textStart, StandardCharsets.UTF_8)
            return parsePayloadString(text)
        }

        if (record.tnf == NdefRecord.TNF_ABSOLUTE_URI) {
            val uriStr = String(record.type, StandardCharsets.UTF_8)
            return parsePayloadString(uriStr)
        }

        val fallback = String(payload, StandardCharsets.UTF_8)
        return parsePayloadString(fallback)
    }

    /**
     * Pure-Kotlin NDEF string parser (JVM-testable).
     * Supports ipp://, ipps://, http://, https://, socket://, bt://, btspp://, wifi-p2p://, or bare IP/host.
     */
    fun parsePayloadString(raw: String): NfcParsedPrinterTarget? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null

        val lower = trimmed.lowercase()
        if (lower.startsWith("bt://") || lower.startsWith("btspp://")) {
            val addr = trimmed.substringAfter("://").substringBefore(";").substringBefore("/").trim()
            val mac = normalizeMac(addr) ?: return null
            return NfcParsedPrinterTarget.BluetoothPrinter(mac, null)
        }
        if (lower.startsWith("wifi-p2p://") || lower.startsWith("direct-")) {
            return NfcParsedPrinterTarget.WifiDirectPrinter(trimmed.removePrefix("wifi-p2p://"))
        }

        // Check if string contains a MAC address cleanly
        val macRegex = Regex("""([0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}""")
        if (lower.contains("mac=") || lower.contains("bt")) {
            val match = macRegex.find(trimmed)
            if (match != null) {
                return NfcParsedPrinterTarget.BluetoothPrinter(match.value.replace("-", ":").uppercase(), null)
            }
        }

        val normalized = trimmed
            .removePrefix("ipp://")
            .removePrefix("ipps://")
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("socket://")

        val hostPort = normalized.substringBefore("/")
        val path = normalized.substringAfter("/", "ipp/print").ifBlank { "ipp/print" }
        val host = hostPort.substringBefore(":").trim()
        val port = hostPort.substringAfter(":", "").toIntOrNull()
        if (host.isBlank() || (!host.contains(".") && !host.equals("localhost", ignoreCase = true))) {
            return null
        }
        return NfcParsedPrinterTarget.NetworkPrinter(hostOrUrl = host, port = port, resourcePath = path)
    }

    private fun normalizeMac(input: String): String? {
        val clean = input.replace(":", "").replace("-", "").uppercase()
        if (clean.length != 12 || !clean.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return clean.chunked(2).joinToString(":")
    }
}
