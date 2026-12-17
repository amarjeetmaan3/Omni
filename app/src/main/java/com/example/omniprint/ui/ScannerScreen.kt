package com.example.omniprint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Scanner
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.scanner.ScanColorMode
import com.example.omniprint.scanner.ScanInputSource
import com.example.omniprint.scanner.ScanOutputFormat
import com.example.ui.theme.MonoLabelStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScannerScreen(
    printers: List<DiscoveredPrinter>,
    scannerState: ScannerUiState,
    onSelectPrinter: (DiscoveredPrinter) -> Unit,
    onDetectScanner: () -> Unit,
    onSelectDpi: (Int) -> Unit,
    onSelectColor: (ScanColorMode) -> Unit,
    onSelectSource: (ScanInputSource) -> Unit,
    onSelectFormat: (ScanOutputFormat) -> Unit,
    onStartScan: () -> Unit,
    onSaveScan: (suggestedName: String, mimeType: String) -> Unit,
    onSendToPrintStudio: () -> Unit
) {
    val networkPrinters = remember(printers) {
        printers.filter { it.host.isNotBlank() && !it.isCloudPrinter }
            .sortedByDescending { it.supportsScanning }
    }
    val selectedPrinter = networkPrinters.firstOrNull { it.id == scannerState.selectedPrinterId }
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "scanner_header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.scanner_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text(
                        text = stringResource(R.string.scanner_subtitle),
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (scannerState.statusMessage != null) {
                item(key = "scanner_banner") {
                    Surface(
                        color = if (scannerState.isError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = scannerState.statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (scannerState.isError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            item(key = "scanner_device_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Target Multifunction Printer",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = selectedPrinter?.effectiveName ?: "No network MFP available",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selectedPrinter != null) {
                                    Text(
                                        text = "${selectedPrinter.host} • ${if (selectedPrinter.supportsScanning) "eSCL Advertised" else "Probe eSCL"}",
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (networkPrinters.isNotEmpty()) {
                                Box {
                                    OutlinedButton(
                                        onClick = { menuExpanded = true },
                                        modifier = Modifier.testTag("scanner_select_mfp_button")
                                    ) {
                                        Text("Choose MFP")
                                    }
                                    DropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false }
                                    ) {
                                        networkPrinters.forEach { p ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text("${p.effectiveName} (${p.host})${if (p.supportsScanning) " ★" else ""}")
                                                },
                                                onClick = {
                                                    menuExpanded = false
                                                    onSelectPrinter(p)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        FilledTonalButton(
                            onClick = onDetectScanner,
                            enabled = selectedPrinter != null && !scannerState.isDetecting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("detect_scanner_button")
                        ) {
                            if (scannerState.isDetecting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Probing eSCL Capabilities…")
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.scanner_detect))
                            }
                        }
                    }
                }
            }

            if (scannerState.capabilities != null) {
                val caps = scannerState.capabilities
                item(key = "scanner_options_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("Scan Configuration", style = MaterialTheme.typography.titleMedium)

                            Text("Resolution (DPI)", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                caps.supportedResolutions.forEach { dpi ->
                                    FilterChip(
                                        selected = scannerState.selectedDpi == dpi,
                                        onClick = { onSelectDpi(dpi) },
                                        label = { Text("$dpi DPI") }
                                    )
                                }
                            }

                            Text("Color Mode", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                caps.supportedColorModes.forEach { color ->
                                    FilterChip(
                                        selected = scannerState.selectedColor == color,
                                        onClick = { onSelectColor(color) },
                                        label = { Text(color.label) }
                                    )
                                }
                            }

                            Text("Input Source", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val sources = if (caps.supportsAdf) {
                                    ScanInputSource.entries
                                } else {
                                    listOf(ScanInputSource.PLATEN)
                                }
                                sources.forEach { src ->
                                    FilterChip(
                                        selected = scannerState.selectedSource == src,
                                        onClick = { onSelectSource(src) },
                                        label = { Text(src.label) }
                                    )
                                }
                            }

                            Text("Output Format", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                caps.supportedFormats.forEach { fmt ->
                                    FilterChip(
                                        selected = scannerState.selectedFormat == fmt,
                                        onClick = { onSelectFormat(fmt) },
                                        label = { Text(fmt.label) }
                                    )
                                }
                            }

                            Button(
                                onClick = onStartScan,
                                enabled = !scannerState.isScanning,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("start_scan_button")
                            ) {
                                if (scannerState.isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.scanner_scanning))
                                } else {
                                    Icon(Icons.Default.Scanner, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.scanner_scan_now))
                                }
                            }
                        }
                    }
                }
            }

            if (scannerState.lastResult != null) {
                val res = scannerState.lastResult
                item(key = "scanner_result_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Scanned Document Ready (${res.resolutionDpi} DPI · ${res.colorMode.label})",
                                style = MaterialTheme.typography.titleSmall
                            )
                            scannerState.previewBitmap?.let { bmp ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    shadowElevation = 3.dp,
                                    modifier = Modifier
                                        .widthIn(max = 280.dp)
                                        .fillMaxWidth(0.78f)
                                        .aspectRatio(0.72f)
                                ) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = stringResource(R.string.cd_scan_preview),
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Fit
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val ext = if (res.isPdf) "pdf" else "jpg"
                                        onSaveScan("OmniPrint_Scan_${System.currentTimeMillis()}.$ext", res.mimeType)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("save_scan_button")
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.scanner_save_device))
                                }
                                Button(
                                    onClick = onSendToPrintStudio,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("print_scan_copy_button")
                                ) {
                                    Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.scanner_print_copy))
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}
