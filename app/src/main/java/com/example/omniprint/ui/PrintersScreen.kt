package com.example.omniprint.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.PrinterProtocol
import com.example.ui.theme.InkMidnight
import com.example.ui.theme.MonoLabelStyle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PrintersScreen(
    printers: List<DiscoveredPrinter>,
    isScanning: Boolean,
    manualDialog: ManualAddDialogState,
    inspectedPrinter: DiscoveredPrinter?,
    hasUsbPermission: (DiscoveredPrinter) -> Boolean,
    onRefreshScan: () -> Unit,
    onOpenManualDialog: () -> Unit,
    onDismissManualDialog: () -> Unit,
    onUpdateManualHost: (String) -> Unit,
    onUpdateManualPort: (String) -> Unit,
    onUpdateManualResourcePath: (String) -> Unit,
    onUpdateManualLpdQueue: (String) -> Unit,
    onProbeManualPrinter: () -> Unit,
    onInspectPrinter: (String?) -> Unit,
    onVerifyPrinter: (String) -> Unit,
    onSetPreferred: (String) -> Unit,
    onRemovePrinter: (String) -> Unit,
    onRequestUsbPermission: (DiscoveredPrinter) -> Unit,
    onOpenPrintTestSheet: (DiscoveredPrinter) -> Unit
) {
    val context = LocalContext.current

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Precision Print Studio Hero Banner
            item(key = "hero_header") {
                PrinterStudioHeroCard(
                    printerCount = printers.size,
                    isScanning = isScanning,
                    onRefreshScan = onRefreshScan,
                    onOpenManualDialog = onOpenManualDialog
                )
            }

            // System Print Service Integration Card
            item(key = "system_service_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = stringResource(R.string.action_system_print_settings),
                                    tint = MaterialTheme.colorScheme.onSecondary
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.system_service_card_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.system_service_card_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                val intent = Intent(Settings.ACTION_PRINT_SETTINGS)
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.testTag("open_system_print_settings_button")
                        ) {
                            Text(stringResource(R.string.system_service_open_settings))
                        }
                    }
                }
            }

            // Empty State vs Discovered Printers
            if (printers.isEmpty()) {
                item(key = "empty_printers") {
                    EmptyPrintersCard(
                        isScanning = isScanning,
                        onScanAgain = onRefreshScan,
                        onAddManual = onOpenManualDialog
                    )
                }
            } else {
                item(key = "section_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${printers.size} Printer${if (printers.size == 1) "" else "s"} Available",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "Tap to inspect capabilities",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                items(printers, key = { it.id }) { printer ->
                    PrinterCard(
                        printer = printer,
                        onClick = { onInspectPrinter(printer.id) },
                        onTogglePreferred = { onSetPreferred(printer.id) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    // Manual Add Printer Dialog
    if (manualDialog.isOpen) {
        ManualAddPrinterDialog(
            state = manualDialog,
            onDismiss = onDismissManualDialog,
            onHostChange = onUpdateManualHost,
            onPortChange = onUpdateManualPort,
            onResourcePathChange = onUpdateManualResourcePath,
            onLpdQueueChange = onUpdateManualLpdQueue,
            onSubmit = onProbeManualPrinter
        )
    }

    // Printer Capabilities Inspector Sheet
    if (inspectedPrinter != null) {
        ModalBottomSheet(
            onDismissRequest = { onInspectPrinter(null) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            PrinterCapabilitiesSheetContent(
                printer = inspectedPrinter,
                hasUsbPermission = hasUsbPermission(inspectedPrinter),
                onVerify = { onVerifyPrinter(inspectedPrinter.id) },
                onSetPreferred = { onSetPreferred(inspectedPrinter.id) },
                onRequestUsbPermission = { onRequestUsbPermission(inspectedPrinter) },
                onPrintTestSheet = {
                    onInspectPrinter(null)
                    onOpenPrintTestSheet(inspectedPrinter)
                },
                onRemove = { onRemovePrinter(inspectedPrinter.id) }
            )
        }
    }
}

@Composable
private fun PrinterStudioHeroCard(
    printerCount: Int,
    isScanning: Boolean,
    onRefreshScan: () -> Unit,
    onOpenManualDialog: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(216.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_hero_print_studio_1797353090178),
                contentDescription = stringResource(R.string.cd_hero_banner),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                InkMidnight.copy(alpha = 0.50f),
                                InkMidnight.copy(alpha = 0.88f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF38BDF8)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF2DD4BF))
                                )
                            }
                            Text(
                                text = if (isScanning) "mDNS + USB Active" else "$printerCount Discovered",
                                style = MonoLabelStyle,
                                color = Color.White
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.printers_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White
                    )
                    Text(
                        text = stringResource(R.string.printers_subtitle),
                        style = MonoLabelStyle,
                        color = Color(0xFFCBD5E1)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onRefreshScan,
                            modifier = Modifier.testTag("scan_network_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_scan_now))
                        }
                        OutlinedButton(
                            onClick = onOpenManualDialog,
                            modifier = Modifier.testTag("add_manual_printer_button"),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.55f))
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.action_add_manual), color = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyPrintersCard(
    isScanning: Boolean,
    onScanAgain: () -> Unit,
    onAddManual: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_empty_printers_1797353089551),
                contentDescription = stringResource(R.string.cd_empty_printers),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp)
                    .clip(MaterialTheme.shapes.medium),
                contentScale = ContentScale.Crop
            )
            Text(
                text = stringResource(R.string.empty_printers_title),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = stringResource(R.string.empty_printers_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(
                    onClick = onScanAgain,
                    modifier = Modifier.testTag("empty_scan_button")
                ) {
                    Text(if (isScanning) stringResource(R.string.action_scanning) else stringResource(R.string.action_scan_now))
                }
                Button(
                    onClick = onAddManual,
                    modifier = Modifier.testTag("empty_add_manual_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_add_manual))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterCard(
    printer: DiscoveredPrinter,
    onClick: () -> Unit,
    onTogglePreferred: () -> Unit
) {
    val isUsb = printer.protocolPorts.containsKey(PrinterProtocol.USB) && printer.host.isBlank()
    val caps = printer.capabilities

    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("printer_card_${printer.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (printer.isPreferred) 1.5.dp else 1.dp,
            color = if (printer.isPreferred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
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
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isUsb) Icons.Default.Usb else Icons.Default.Print,
                            contentDescription = stringResource(R.string.cd_printer_icon),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = printer.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        VerificationPill(caps.verificationState)
                    }
                    Text(
                        text = "${printer.manufacturer} • ${printer.model}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = printer.primaryAddressLabel(),
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onTogglePreferred,
                    modifier = Modifier.testTag("preferred_button_${printer.id}")
                ) {
                    Icon(
                        imageVector = if (printer.isPreferred) Icons.Default.Star else Icons.Outlined.StarBorder,
                        contentDescription = stringResource(R.string.action_set_preferred),
                        tint = if (printer.isPreferred) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                printer.supportedProtocols.sortedBy { it.preferenceRank }.forEach { proto ->
                    MiniTagChip(
                        label = proto.displayName,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                caps.supportedLanguages.sortedBy { it.preferenceRank }.take(4).forEach { lang ->
                    MiniTagChip(
                        label = lang.displayName,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                if (caps.supportsColor) {
                    MiniTagChip("Color", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                }
                if (caps.supportsDuplex) {
                    MiniTagChip("Duplex", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
        }
    }
}

@Composable
private fun VerificationPill(state: CapabilityVerificationState) {
    val (bg, fg, icon) = when (state) {
        CapabilityVerificationState.VERIFIED -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            Icons.Default.Verified
        )
        CapabilityVerificationState.QUERYING -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            Icons.Outlined.Info
        )
        CapabilityVerificationState.FAILED -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            Icons.Default.ErrorOutline
        )
        else -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            Icons.Outlined.Info
        )
    }
    Surface(color = bg, shape = RoundedCornerShape(999.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (state == CapabilityVerificationState.QUERYING) {
                CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp, color = fg)
            } else {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(12.dp))
            }
            Text(state.label, style = MaterialTheme.typography.labelSmall, color = fg)
        }
    }
}

@Composable
private fun MiniTagChip(
    label: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrinterCapabilitiesSheetContent(
    printer: DiscoveredPrinter,
    hasUsbPermission: Boolean,
    onVerify: () -> Unit,
    onSetPreferred: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onPrintTestSheet: () -> Unit,
    onRemove: () -> Unit
) {
    val caps = printer.capabilities
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(printer.displayName, style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${printer.manufacturer} • ${printer.model}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(printer.primaryAddressLabel(), style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
            }
            VerificationPill(caps.verificationState)
        }

        if (printer.usbDeviceName != null && !hasUsbPermission) {
            Button(
                onClick = onRequestUsbPermission,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("grant_usb_permission_button")
            ) {
                Icon(Icons.Default.Usb, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Grant USB Host Permission to Verify & Print")
            }
        }

        HorizontalDivider()

        // Verification Details
        CapabilityRow("Verification Method", caps.verificationMethod?.label ?: "Not yet verified")
        CapabilityRow("Protocols", printer.protocolPorts.entries.joinToString(", ") { "${it.key.displayName} (${it.value})" })
        CapabilityRow(
            "Verified Languages (PDL)",
            caps.supportedLanguages.joinToString(", ") { it.displayName }.ifBlank { "None detected" }
        )
        CapabilityRow(
            "Color Support",
            buildList {
                if (caps.supportsColor) add("Color")
                if (caps.supportsMonochrome) add("Monochrome")
            }.joinToString(" / ")
        )
        CapabilityRow(
            "Duplex Support",
            buildList {
                if (caps.supportsDuplexLongEdge) add("Long-Edge")
                if (caps.supportsDuplexShortEdge) add("Short-Edge")
            }.ifEmpty { listOf("Single-Sided Only") }.joinToString(", ")
        )
        CapabilityRow("Max Copies", "${caps.maxCopies}")

        if (caps.paperSizes.isNotEmpty()) {
            Text("Verified Paper Sizes", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                caps.paperSizes.forEach { size ->
                    AssistChip(onClick = {}, label = { Text(size.displayName) })
                }
            }
        }

        if (caps.resolutions.isNotEmpty()) {
            Text("Verified Resolutions", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                caps.resolutions.forEach { res ->
                    MiniTagChip(
                        res.label,
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (caps.diagnosticNotes.isNotEmpty()) {
            Text("Capability Probe Diagnostics", style = MaterialTheme.typography.titleSmall)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    caps.diagnosticNotes.takeLast(5).forEach { note ->
                        Text(note, style = MonoLabelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        HorizontalDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = onVerify,
                modifier = Modifier
                    .weight(1f)
                    .testTag("reverify_capabilities_button")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_verify_capabilities))
            }
            Button(
                onClick = onPrintTestSheet,
                modifier = Modifier
                    .weight(1f)
                    .testTag("print_test_sheet_button")
            ) {
                Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_print_test_page))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onSetPreferred,
                modifier = Modifier
                    .weight(1f)
                    .testTag("sheet_set_preferred_button")
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (printer.isPreferred) "Preferred Printer" else stringResource(R.string.action_set_preferred))
            }
            OutlinedButton(
                onClick = onRemove,
                modifier = Modifier.testTag("remove_printer_button")
            ) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = stringResource(R.string.action_remove_printer),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun CapabilityRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(0.58f)
        )
    }
}

@Composable
private fun ManualAddPrinterDialog(
    state: ManualAddDialogState,
    onDismiss: () -> Unit,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onResourcePathChange: (String) -> Unit,
    onLpdQueueChange: (String) -> Unit,
    onSubmit: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!state.isProbing) onDismiss() },
        icon = { Icon(Icons.Default.Lan, contentDescription = null) },
        title = { Text(stringResource(R.string.manual_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = state.host,
                    onValueChange = onHostChange,
                    label = { Text(stringResource(R.string.manual_host_label)) },
                    placeholder = { Text(stringResource(R.string.manual_host_placeholder)) },
                    singleLine = true,
                    enabled = !state.isProbing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_host_input")
                )
                OutlinedTextField(
                    value = state.portText,
                    onValueChange = onPortChange,
                    label = { Text(stringResource(R.string.manual_port_label)) },
                    placeholder = { Text(stringResource(R.string.manual_port_placeholder)) },
                    singleLine = true,
                    enabled = !state.isProbing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_port_input")
                )
                OutlinedTextField(
                    value = state.resourcePath,
                    onValueChange = onResourcePathChange,
                    label = { Text(stringResource(R.string.manual_queue_label)) },
                    placeholder = { Text(stringResource(R.string.manual_queue_placeholder)) },
                    singleLine = true,
                    enabled = !state.isProbing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_path_input")
                )
                AnimatedVisibility(visible = state.errorMessage != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                if (state.isProbing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.manual_probing),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !state.isProbing && state.host.isNotBlank(),
                modifier = Modifier.testTag("manual_probe_submit_button")
            ) {
                Text(stringResource(R.string.manual_probe_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isProbing
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
