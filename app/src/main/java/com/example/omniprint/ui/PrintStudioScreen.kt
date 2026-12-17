package com.example.omniprint.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.omniprint.model.BookletPrintConfig
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ExecutionPlan
import com.example.omniprint.model.IdCardPrintConfig
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PageRangeParser
import com.example.omniprint.model.PageScalingMode
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PhotoPrintConfig
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintLayoutMode
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.WatermarkConfig
import com.example.ui.theme.MonoLabelStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrintStudioScreen(
    printers: List<DiscoveredPrinter>,
    selectedPrinter: DiscoveredPrinter?,
    studioState: PrintStudioState,
    executionPlan: ExecutionPlan?,
    onSelectPrinter: (DiscoveredPrinter) -> Unit,
    onPickPdf: () -> Unit,
    onPickOffice: () -> Unit,
    onPickImage: () -> Unit,
    onPickIdFront: () -> Unit,
    onPickIdBack: () -> Unit,
    onPickWatermarkImage: () -> Unit,
    onGenerateTestSheet: () -> Unit,
    onNavigateToPrinters: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleThumbnailPage: (Int) -> Unit,
    onLayoutModeChange: (PrintLayoutMode) -> Unit,
    onPaperSizeChange: (PaperSizeSpec) -> Unit,
    onCustomPaperSizeChange: (Float?, Float?) -> Unit,
    onPaperTrayChange: (String?) -> Unit,
    onPaperTypeChange: (String?) -> Unit,
    onOrientationChange: (PageOrientation) -> Unit,
    onColorModeChange: (PrintColorMode) -> Unit,
    onDuplexChange: (DuplexMode) -> Unit,
    onResolutionChange: (PrintResolutionSpec) -> Unit,
    onQualityChange: (PrintQuality) -> Unit,
    onScalingModeChange: (PageScalingMode) -> Unit,
    onCustomScalePercentChange: (Int) -> Unit,
    onBorderlessChange: (Boolean) -> Unit,
    onPhotoConfigChange: ((PhotoPrintConfig) -> PhotoPrintConfig) -> Unit,
    onIdCardConfigChange: ((IdCardPrintConfig) -> IdCardPrintConfig) -> Unit,
    onBookletConfigChange: ((BookletPrintConfig) -> BookletPrintConfig) -> Unit,
    onWatermarkConfigChange: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
    onCopiesChange: (Int) -> Unit,
    onPageRangeChange: (String) -> Unit,
    onSubmitPrint: () -> Unit,
    onDismissBanner: () -> Unit
) {
    var printerMenuExpanded by remember { mutableStateOf(false) }
    var useCustomPaper by remember { mutableStateOf(studioState.config.customWidthMm != null) }
    var customWText by remember { mutableStateOf(studioState.config.customWidthMm?.toInt()?.toString() ?: "100") }
    var customHText by remember { mutableStateOf(studioState.config.customHeightMm?.toInt()?.toString() ?: "150") }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (studioState.feedbackBanner != null) {
                item(key = "feedback_banner") {
                    Surface(
                        color = if (studioState.isErrorBanner) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = studioState.feedbackBanner,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (studioState.isErrorBanner) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }
            }

            // Target Printer Selector + Engine Execution Plan Card
            item(key = "printer_plan_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Target Printer",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = selectedPrinter?.effectiveName ?: stringResource(R.string.studio_no_printer_selected),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selectedPrinter != null) {
                                    Text(
                                        text = "${selectedPrinter.primaryAddressLabel()} • ${selectedPrinter.capabilities.category.label}",
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (printers.size > 1) {
                                Box {
                                    OutlinedButton(
                                        onClick = { printerMenuExpanded = true },
                                        modifier = Modifier.testTag("switch_printer_button")
                                    ) { Text("Switch") }
                                    DropdownMenu(
                                        expanded = printerMenuExpanded,
                                        onDismissRequest = { printerMenuExpanded = false }
                                    ) {
                                        printers.forEach { p ->
                                            DropdownMenuItem(
                                                text = { Text("${p.effectiveName} (${p.manufacturer})") },
                                                onClick = {
                                                    printerMenuExpanded = false
                                                    onSelectPrinter(p)
                                                }
                                            )
                                        }
                                    }
                                }
                            } else if (selectedPrinter == null) {
                                FilledTonalButton(
                                    onClick = onNavigateToPrinters,
                                    modifier = Modifier.testTag("find_printer_cta")
                                ) { Text("Find Printer") }
                            }
                        }

                        if (selectedPrinter != null) {
                            Surface(
                                color = if (executionPlan != null) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                                },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = if (executionPlan != null) Icons.Default.Verified else Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = if (executionPlan != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
                                    )
                                    Column {
                                        Text(
                                            text = if (executionPlan != null) {
                                                "${executionPlan.language.displayName} via ${executionPlan.protocol.displayName}"
                                            } else {
                                                "Capabilities Verification Pending"
                                            },
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = executionPlan?.reason
                                                ?: "OmniPrint will verify real printer capabilities before selecting a compatible protocol and language.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Document Source Picker + Print Mode Card
            item(key = "document_picker_card") {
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
                        Text(
                            text = studioState.selectedDocument?.displayName ?: stringResource(R.string.studio_no_document_title),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (studioState.selectedDocument == null) {
                            Text(
                                text = stringResource(R.string.studio_no_document_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onPickPdf, modifier = Modifier.testTag("select_pdf_button")) {
                                Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_select_pdf))
                            }
                            FilledTonalButton(onClick = onPickOffice, modifier = Modifier.testTag("select_office_button")) {
                                Icon(Icons.Default.InsertDriveFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_select_office))
                            }
                            FilledTonalButton(onClick = onPickImage, modifier = Modifier.testTag("select_image_button")) {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_select_image))
                            }
                            FilledTonalButton(onClick = onPickIdFront, modifier = Modifier.testTag("select_id_card_button")) {
                                Icon(Icons.Default.Badge, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_select_id_card))
                            }
                            OutlinedButton(
                                onClick = onGenerateTestSheet,
                                modifier = Modifier.testTag("generate_calibration_sheet_button")
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_generate_test_sheet))
                            }
                        }

                        if (studioState.config.layoutMode == PrintLayoutMode.ID_CARD) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(onClick = onPickIdFront, modifier = Modifier.weight(1f)) {
                                    Text(if (studioState.idCardFrontUri != null) "Front Loaded ✓" else "Pick ID Front")
                                }
                                OutlinedButton(onClick = onPickIdBack, modifier = Modifier.weight(1f)) {
                                    Text(if (studioState.idCardBackUri != null) "Back Loaded ✓" else "Pick ID Back")
                                }
                            }
                        }

                        Text(stringResource(R.string.opt_layout_mode), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            PrintLayoutMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = studioState.config.layoutMode == mode,
                                    onClick = { onLayoutModeChange(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                    }
                }
            }

            // Live Rendered Document Preview + Page Thumbnails Selector
            if (studioState.selectedDocument != null) {
                item(key = "document_preview") {
                    val effectivePaper = studioState.config.effectivePaperSize
                    val effectiveOrient = if (studioState.config.layoutMode == PrintLayoutMode.BOOKLET) {
                        PageOrientation.LANDSCAPE
                    } else {
                        studioState.config.orientation
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            val ratio = if (effectiveOrient == PageOrientation.LANDSCAPE) {
                                effectivePaper.heightMils.toFloat() / effectivePaper.widthMils.toFloat()
                            } else {
                                effectivePaper.widthMils.toFloat() / effectivePaper.heightMils.toFloat()
                            }
                            Surface(
                                color = Color.White,
                                shadowElevation = 4.dp,
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .widthIn(max = 320.dp)
                                    .fillMaxWidth(0.82f)
                                    .aspectRatio(ratio.coerceIn(0.45f, 1.8f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    studioState.previewBitmap?.let { bmp ->
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = stringResource(R.string.cd_document_preview),
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Fit
                                        )
                                    }
                                    if (studioState.isRenderingPreview) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.White.copy(alpha = 0.6f)),
                                            contentAlignment = Alignment.Center
                                        ) { CircularProgressIndicator(modifier = Modifier.size(28.dp)) }
                                    }
                                }
                            }

                            if (studioState.previewTotalPages > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    IconButton(
                                        onClick = onPrevPage,
                                        enabled = studioState.previewPageIndex > 0,
                                        modifier = Modifier.testTag("preview_prev_page")
                                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page") }
                                    Text(
                                        text = "Page ${studioState.previewPageIndex + 1} of ${studioState.previewTotalPages}",
                                        style = MonoLabelStyle
                                    )
                                    IconButton(
                                        onClick = onNextPage,
                                        enabled = studioState.previewPageIndex + 1 < studioState.previewTotalPages,
                                        modifier = Modifier.testTag("preview_next_page")
                                    ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page") }
                                }
                            }

                            if (studioState.pageThumbnails.size > 1) {
                                val selectedSet = remember(studioState.config.pageRangeInput, studioState.previewTotalPages) {
                                    runCatching {
                                        PageRangeParser.parseZeroBased(
                                            studioState.config.pageRangeInput,
                                            studioState.previewTotalPages.coerceAtLeast(1)
                                        ).toSet()
                                    }.getOrElse { studioState.pageThumbnails.map { it.first }.toSet() }
                                }
                                Text(
                                    "Tap page thumbnails to include/exclude from print",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(studioState.pageThumbnails, key = { it.first }) { (idx, bmp) ->
                                        val isIncluded = idx in selectedSet
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable { onToggleThumbnailPage(idx) }
                                                .border(
                                                    width = if (isIncluded) 2.dp else 1.dp,
                                                    color = if (isIncluded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .padding(4.dp)
                                        ) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = "Page ${idx + 1}",
                                                modifier = Modifier
                                                    .width(56.dp)
                                                    .height(78.dp),
                                                alpha = if (isIncluded) 1f else 0.35f,
                                                contentScale = ContentScale.Fit
                                            )
                                            Text("P${idx + 1}", style = MonoLabelStyle)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Full Print Options Card
            item(key = "print_options_card") {
                val caps = selectedPrinter?.capabilities
                val availablePaperSizes = caps?.paperSizes?.takeIf { it.isNotEmpty() }
                    ?: if (studioState.config.layoutMode == PrintLayoutMode.PHOTO) PaperSizeSpec.PHOTO_SIZES else PaperSizeSpec.STANDARD_SIZES.take(5)
                val availableColors = caps?.availableColorModes() ?: listOf(PrintColorMode.MONOCHROME, PrintColorMode.COLOR)
                val availableDuplex = caps?.availableDuplexModes() ?: listOf(DuplexMode.NONE)
                val availableResolutions = caps?.resolutions?.takeIf { it.isNotEmpty() }
                    ?: listOf(PrintResolutionSpec.DPI_300, PrintResolutionSpec.DPI_600)
                val availableQualities = caps?.supportedQualities?.takeIf { it.isNotEmpty() } ?: PrintQuality.entries
                val availableTrays = caps?.mediaSourcesSupported.orEmpty()
                val availableMediaTypes = caps?.mediaTypesSupported.orEmpty()
                val maxCopies = caps?.maxCopies?.coerceAtLeast(1) ?: 99

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("Advanced Print Settings", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(R.string.studio_capabilities_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Paper Size + Custom Size
                        OptionSection(stringResource(R.string.opt_paper_size)) {
                            availablePaperSizes.forEach { size ->
                                FilterChip(
                                    selected = !useCustomPaper && studioState.config.paperSize.pwgName == size.pwgName,
                                    onClick = {
                                        useCustomPaper = false
                                        onPaperSizeChange(size)
                                    },
                                    label = { Text(size.displayName) }
                                )
                            }
                            FilterChip(
                                selected = useCustomPaper,
                                onClick = {
                                    useCustomPaper = !useCustomPaper
                                    if (useCustomPaper) {
                                        val w = customWText.toFloatOrNull() ?: 100f
                                        val h = customHText.toFloatOrNull() ?: 150f
                                        onCustomPaperSizeChange(w, h)
                                    } else {
                                        onCustomPaperSizeChange(null, null)
                                    }
                                },
                                label = { Text("Custom (mm)") }
                            )
                        }

                        if (useCustomPaper) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = customWText,
                                    onValueChange = { txt ->
                                        customWText = txt.filter { ch -> ch.isDigit() }
                                        customWText.toFloatOrNull()?.let { w ->
                                            customHText.toFloatOrNull()?.let { h -> onCustomPaperSizeChange(w, h) }
                                        }
                                    },
                                    label = { Text("Width (mm)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = customHText,
                                    onValueChange = { txt ->
                                        customHText = txt.filter { ch -> ch.isDigit() }
                                        customWText.toFloatOrNull()?.let { w ->
                                            customHText.toFloatOrNull()?.let { h -> onCustomPaperSizeChange(w, h) }
                                        }
                                    },
                                    label = { Text("Height (mm)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        // Paper Tray & Paper Type (when supported or user-configurable)
                        if (availableTrays.isNotEmpty()) {
                            OptionSection(stringResource(R.string.opt_paper_tray)) {
                                FilterChip(
                                    selected = studioState.config.paperTray == null,
                                    onClick = { onPaperTrayChange(null) },
                                    label = { Text("Auto") }
                                )
                                availableTrays.forEach { tray ->
                                    FilterChip(
                                        selected = studioState.config.paperTray == tray,
                                        onClick = { onPaperTrayChange(tray) },
                                        label = { Text(tray) }
                                    )
                                }
                            }
                        }

                        if (availableMediaTypes.isNotEmpty()) {
                            OptionSection(stringResource(R.string.opt_paper_type)) {
                                FilterChip(
                                    selected = studioState.config.paperType == null,
                                    onClick = { onPaperTypeChange(null) },
                                    label = { Text("Auto") }
                                )
                                availableMediaTypes.take(8).forEach { mType ->
                                    FilterChip(
                                        selected = studioState.config.paperType == mType,
                                        onClick = { onPaperTypeChange(mType) },
                                        label = { Text(mType) }
                                    )
                                }
                            }
                        }

                        OptionSection(stringResource(R.string.opt_orientation)) {
                            PageOrientation.entries.forEach { orient ->
                                FilterChip(
                                    selected = studioState.config.orientation == orient,
                                    onClick = { onOrientationChange(orient) },
                                    label = { Text(orient.label) }
                                )
                            }
                        }

                        OptionSection(stringResource(R.string.opt_color_mode)) {
                            availableColors.forEach { mode ->
                                FilterChip(
                                    selected = studioState.config.colorMode == mode,
                                    onClick = { onColorModeChange(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }

                        OptionSection(stringResource(R.string.opt_duplex)) {
                            availableDuplex.forEach { duplex ->
                                FilterChip(
                                    selected = studioState.config.duplexMode == duplex,
                                    onClick = { onDuplexChange(duplex) },
                                    label = { Text(duplex.label) }
                                )
                            }
                        }

                        OptionSection(stringResource(R.string.opt_resolution)) {
                            availableResolutions.forEach { res ->
                                FilterChip(
                                    selected = studioState.config.resolution.horizontalDpi == res.horizontalDpi,
                                    onClick = { onResolutionChange(res) },
                                    label = { Text(res.label) }
                                )
                            }
                        }

                        OptionSection("Print Quality") {
                            availableQualities.forEach { q ->
                                FilterChip(
                                    selected = studioState.config.quality == q,
                                    onClick = { onQualityChange(q) },
                                    label = { Text(q.label) }
                                )
                            }
                        }

                        HorizontalDivider()

                        AdvancedLayoutAndWatermarkSections(
                            config = studioState.config,
                            borderlessSupportedByPrinter = caps?.borderlessSupported == true,
                            onScalingModeChange = onScalingModeChange,
                            onCustomScalePercentChange = onCustomScalePercentChange,
                            onBorderlessChange = onBorderlessChange,
                            onPhotoConfigChange = onPhotoConfigChange,
                            onIdCardConfigChange = onIdCardConfigChange,
                            onBookletConfigChange = onBookletConfigChange,
                            onWatermarkConfigChange = onWatermarkConfigChange,
                            onPickWatermarkImage = onPickWatermarkImage
                        )

                        HorizontalDivider()

                        // Copies + Page Range
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(0.45f)) {
                                Text("${stringResource(R.string.opt_copies)} (max $maxCopies)", style = MaterialTheme.typography.titleSmall)
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { onCopiesChange(studioState.config.copies - 1) },
                                        enabled = studioState.config.copies > 1,
                                        modifier = Modifier.testTag("copies_decrease_button")
                                    ) { Icon(Icons.Default.Remove, contentDescription = "Decrease copies") }
                                    Text(
                                        text = "${studioState.config.copies}",
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.padding(horizontal = 8.dp)
                                    )
                                    IconButton(
                                        onClick = { onCopiesChange(studioState.config.copies + 1) },
                                        enabled = studioState.config.copies < maxCopies,
                                        modifier = Modifier.testTag("copies_increase_button")
                                    ) { Icon(Icons.Default.Add, contentDescription = "Increase copies") }
                                }
                            }
                            OutlinedTextField(
                                value = studioState.config.pageRangeInput,
                                onValueChange = onPageRangeChange,
                                label = { Text(stringResource(R.string.opt_page_range)) },
                                placeholder = { Text(stringResource(R.string.opt_page_range_hint)) },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(0.55f)
                                    .testTag("page_range_input")
                            )
                        }
                    }
                }
            }

            item(key = "submit_bar") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AnimatedVisibility(visible = studioState.isSubmitting && studioState.activeSubmissionRecord != null) {
                        studioState.activeSubmissionRecord?.let { rec ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(rec.status.label, style = MaterialTheme.typography.titleSmall)
                                    Text(rec.statusMessage, style = MonoLabelStyle)
                                    LinearProgressIndicator(
                                        progress = { rec.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(999.dp))
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = onSubmitPrint,
                        enabled = !studioState.isSubmitting &&
                            studioState.selectedDocument != null &&
                            selectedPrinter != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .testTag("send_print_job_button")
                    ) {
                        if (studioState.isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(stringResource(R.string.studio_printing))
                        } else {
                            Icon(Icons.Default.Print, contentDescription = null)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(stringResource(R.string.studio_print_now), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            content()
        }
    }
}
