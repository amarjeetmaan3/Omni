package com.example.omniprint.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.omniprint.discovery.BluetoothPrinterCandidate
import com.example.omniprint.discovery.WifiDirectPeerInfo
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.nfc.NfcHardwareStatus
import com.example.omniprint.sharing.PrinterSharingState
import com.example.ui.theme.MonoLabelStyle

@Composable
fun PrinterSharingCard(
    printers: List<DiscoveredPrinter>,
    sharingState: PrinterSharingState,
    onToggleSharing: (DiscoveredPrinter, Boolean) -> Unit,
    onRegeneratePin: () -> Unit,
    onSetRequirePin: (Boolean) -> Unit
) {
    val shareablePrinter = remember(printers) {
        printers.firstOrNull { it.isPreferred && !it.isCloudPrinter }
            ?: printers.firstOrNull { !it.isCloudPrinter }
    }
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (sharingState.isRunning) 1.5.dp else 1.dp,
            color = if (sharingState.isRunning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.sharing_card_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (sharingState.isRunning) {
                            "Sharing ${sharingState.sharedPrinterName} at ipp://${sharingState.localIpAddress}:${sharingState.listenPort}/ipp/print"
                        } else {
                            stringResource(R.string.sharing_card_desc)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = sharingState.isRunning,
                    enabled = shareablePrinter != null || sharingState.isRunning,
                    onCheckedChange = { enable ->
                        val target = shareablePrinter ?: return@Switch
                        onToggleSharing(target, enable)
                        if (enable) expanded = true
                    },
                    modifier = Modifier.testTag("printer_sharing_switch")
                )
            }

            if (sharingState.isRunning || expanded) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (sharingState.isRunning) {
                            Text(
                                text = "LAN URL: ipp://${sharingState.localIpAddress}:${sharingState.listenPort}/ipp/print",
                                style = MonoLabelStyle,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.sharing_require_pin), style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = sharingState.requirePin,
                                onCheckedChange = onSetRequirePin
                            )
                        }
                        if (sharingState.requirePin) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Access PIN: ${sharingState.accessPin}",
                                    style = MonoLabelStyle.copy(fontWeight = FontWeight.Bold)
                                )
                                TextButton(onClick = onRegeneratePin) {
                                    Text(stringResource(R.string.sharing_regenerate_pin))
                                }
                            }
                        }
                        sharingState.lastClientInfo?.let { info ->
                            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                TextButton(onClick = { expanded = true }) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Configure Sharing Access Controls")
                }
            }
        }
    }
}

@Composable
fun RenamePrinterDialog(
    printer: DiscoveredPrinter,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var alias by remember(printer.id) { mutableStateOf(printer.customAlias ?: printer.displayName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Model: ${printer.manufacturer} ${printer.model}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text(stringResource(R.string.rename_label)) },
                    placeholder = { Text(stringResource(R.string.rename_placeholder)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_printer_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(alias) },
                modifier = Modifier.testTag("rename_printer_save_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsModalSheet(
    state: DiagnosticsDialogState,
    onDismiss: () -> Unit,
    onTrustCertificate: (printerId: String, sha256: String) -> Unit
) {
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "${stringResource(R.string.diagnostics_title)}: ${state.printerName}",
                style = MaterialTheme.typography.headlineSmall
            )

            if (state.isRunning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 16.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text(stringResource(R.string.diagnostics_running), style = MaterialTheme.typography.bodyMedium)
                }
            }

            state.trustFeedback?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                }
            }

            state.result?.let { res ->
                val report = res.report
                Surface(
                    color = if (report.overallHealthy) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (report.overallHealthy) "All Diagnostic Checks Passed" else "Issues Detected — See Checks Below",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (report.overallHealthy) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        },
                        modifier = Modifier.padding(12.dp)
                    )
                }

                report.checks.forEach { check ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = if (check.passed) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = if (check.passed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(check.name, style = MaterialTheme.typography.titleSmall)
                                Text(check.detail, style = MaterialTheme.typography.bodySmall)
                                if (!check.recommendation.isNullOrBlank()) {
                                    Text(
                                        text = "Fix: ${check.recommendation}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                res.untrustedCertificate?.let { cert ->
                    val pid = state.printerId
                    if (pid != null) {
                        FilledTonalButton(
                            onClick = { onTrustCertificate(pid, cert.sha256Fingerprint) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("trust_tls_cert_button")
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.diagnostics_trust_cert))
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "OmniPrint Diagnostics: ${report.printerName}")
                                putExtra(Intent.EXTRA_TEXT, report.summaryText)
                            }
                            runCatching { context.startActivity(Intent.createChooser(share, "Share Diagnostic Report")) }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_diagnostics_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.diagnostics_share))
                    }
                    OutlinedButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WirelessAndNfcSheet(
    wifiDirectSupported: Boolean,
    wifiDirectPeers: List<WifiDirectPeerInfo>,
    wifiDirectDiscovering: Boolean,
    wifiDirectStatus: String?,
    bluetoothAvailable: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothCandidates: List<BluetoothPrinterCandidate>,
    bluetoothScanning: Boolean,
    bluetoothStatus: String?,
    nfcStatus: NfcHardwareStatus,
    nfcStatusMessage: String?,
    onScanWifiDirect: () -> Unit,
    onConnectWifiDirectPeer: (WifiDirectPeerInfo) -> Unit,
    onScanBluetooth: () -> Unit,
    onAddBluetoothPrinter: (BluetoothPrinterCandidate, PrinterLanguage) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(stringResource(R.string.wireless_sheet_title), style = MaterialTheme.typography.headlineSmall)

            // 1. NFC Tap-to-Pair
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Nfc, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.nfc_section), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = when {
                            !nfcStatus.isSupported -> "NFC hardware is not present on this device. Use mDNS, Wi-Fi Direct, Bluetooth, or Add by IP."
                            !nfcStatus.isEnabled -> "NFC is turned off in Android Settings. Enable NFC and hold your phone near an NFC-tagged printer."
                            else -> "NFC Ready — Hold the back of your device against an NFC printer tag (IPP/URI/Bluetooth OOB) to auto-pair."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    nfcStatusMessage?.let { msg ->
                        Text(msg, style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // 2. Wi-Fi Direct
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.wifi_direct_section), style = MaterialTheme.typography.titleMedium)
                        }
                        FilledTonalButton(
                            onClick = onScanWifiDirect,
                            enabled = wifiDirectSupported && !wifiDirectDiscovering,
                            modifier = Modifier.testTag("wifi_direct_scan_button")
                        ) {
                            if (wifiDirectDiscovering) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Discover")
                        }
                    }
                    wifiDirectStatus?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    wifiDirectPeers.forEach { peer ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(peer.deviceName, style = MaterialTheme.typography.titleSmall)
                                    Text("${peer.deviceAddress} · ${peer.statusLabel}", style = MonoLabelStyle)
                                }
                                Button(onClick = { onConnectWifiDirectPeer(peer) }) {
                                    Text("Connect")
                                }
                            }
                        }
                    }
                }
            }

            // 3. Bluetooth Classic SPP
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(stringResource(R.string.bluetooth_section), style = MaterialTheme.typography.titleMedium)
                        }
                        FilledTonalButton(
                            onClick = onScanBluetooth,
                            enabled = bluetoothAvailable && !bluetoothScanning,
                            modifier = Modifier.testTag("bluetooth_scan_button")
                        ) {
                            if (bluetoothScanning) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan BT")
                        }
                    }
                    if (!bluetoothEnabled && bluetoothAvailable) {
                        Text(
                            "Bluetooth is currently turned off.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    bluetoothStatus?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    bluetoothCandidates.forEach { candidate ->
                        var selectedLang by remember(candidate.address) { mutableStateOf(candidate.suggestedLanguage) }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(candidate.name, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "${candidate.address} · ${if (candidate.isBonded) "Paired" else "Nearby"}",
                                            style = MonoLabelStyle
                                        )
                                    }
                                    Button(onClick = { onAddBluetoothPrinter(candidate, selectedLang) }) {
                                        Text("Add")
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(PrinterLanguage.ESC_POS, PrinterLanguage.ZPL, PrinterLanguage.ESC_P).forEach { lang ->
                                        FilterChip(
                                            selected = selectedLang == lang,
                                            onClick = { selectedLang = lang },
                                            label = { Text(lang.displayName) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_close))
            }
        }
    }
}
