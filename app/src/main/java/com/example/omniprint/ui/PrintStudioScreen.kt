package com.example.omniprint.ui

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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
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
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.ExecutionPlan
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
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
    onPickImage: () -> Unit,
    onGenerateTestSheet: () -> Unit,
    onNavigateToPrinters: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onPaperSizeChange: (PaperSizeSpec) -> Unit,
    onOrientationChange: (PageOrientation) -> Unit,
    onColorModeChange: (PrintColorMode) -> Unit,
    onDuplexChange: (DuplexMode) -> Unit,
    onResolutionChange: (PrintResolutionSpec) -> Unit,
    onQualityChange: (PrintQuality) -> Unit,
    onCopiesChange: (Int) -> Unit,
    onPageRangeChange: (String) -> Unit,
    onSubmitPrint: () -> Unit,
    onDismissBanner: () -> Unit
) {
    var printerMenuExpanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Feedback banner (Success / Error)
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
                            TextButton(onClick = onDismissBanner) {
                                Text("Dismiss")
                            }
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
                                Text("Target Printer", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = selectedPrinter?.displayName ?: stringResource(R.string.studio_no_printer_selected),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selectedPrinter != null) {
                                    Text(
                                        text = selectedPrinter.primaryAddressLabel(),
                                        style = MonoLabelStyle,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (printers.size > 1) {
                                Box {
                                    OutlinedButton(
                                        onClick = { printerMenuExpanded = true },
                                        modifier = Modifier.testTag("switch_printer_button")
                                    ) {
                                        Text("Switch")
                                    }
                                    DropdownMenu(
                                        expanded = printerMenuExpanded,
                                        onDismissRequest = { printerMenuExpanded = false }
                                    ) {
                                        printers.forEach { p ->
                                            DropdownMenuItem(
                                                text = { Text("${p.displayName} (${p.manufacturer})") },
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
                                ) {
                                    Text("Find Printer")
                                }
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

            // Document Source Picker Bar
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
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onPickPdf,
                                modifier = Modifier.testTag("select_pdf_button")
                            ) {
                                Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_select_pdf))
                            }
                            FilledTonalButton(
                                onClick = onPickImage,
                                modifier = Modifier.testTag("select_image_button")
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_select_image))
                            }
                            OutlinedButton(
                                onClick = onGenerateTestSheet,
                                modifier = Modifier.testTag("generate_calibration_sheet_button")
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.studio_generate_test_sheet))
                            }
                        }
                    }
                }
            }

            // Live Rendered Document Preview
            if (studioState.selectedDocument != null) {
                item(key = "document_preview") {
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
                            val ratio = if (studioState.config.orientation == PageOrientation.LANDSCAPE) {
                                studioState.config.paperSize.heightMils.toFloat() / studioState.config.paperSize.widthMils.toFloat()
                            } else {
                                studioState.config.paperSize.widthMils.toFloat() / studioState.config.paperSize.heightMils.toFloat()
                            }
                            Surface(
                                color = Color.White,
                                shadowElevation = 4.dp,
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .widthIn(max = 320.dp)
                                    .fillMaxWidth(0.82f)
                                    .aspectRatio(ratio.coerceIn(0.6f, 1.6f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    val bmp = studioState.previewBitmap
                                    if (bmp != null) {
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
                                        ) {
                                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                        }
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
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
                                    }
                                    Text(
                                        text = "Page ${studioState.previewPageIndex + 1} of ${studioState.previewTotalPages}",
                                        style = MonoLabelStyle
                                    )
                                    IconButton(
                                        onClick = onNextPage,
                                        enabled = studioState.previewPageIndex + 1 < studioState.previewTotalPages,
                                        modifier = Modifier.testTag("preview_next_page")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Capability-Locked Print Options Card
            item(key = "print_options_card") {
                val caps = selectedPrinter?.capabilities
                val availablePaperSizes = caps?.paperSizes?.takeIf { it.isNotEmpty() }
                    ?: listOf(PaperSizeSpec.A4, PaperSizeSpec.LETTER, PaperSizeSpec.LEGAL, PaperSizeSpec.A3)
                val availableColors = caps?.availableColorModes() ?: listOf(PrintColorMode.MONOCHROME, PrintColorMode.COLOR)
                val availableDuplex = caps?.availableDuplexModes() ?: listOf(DuplexMode.NONE)
                val availableResolutions = caps?.resolutions?.takeIf { it.isNotEmpty() }
                    ?: listOf(PrintResolutionSpec.DPI_300, PrintResolutionSpec.DPI_600)
                val availableQualities = caps?.supportedQualities?.takeIf { it.isNotEmpty() }
                    ?: PrintQuality.entries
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("Print Options", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(R.string.studio_capabilities_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Paper Size
                        OptionSection(stringResource(R.string.opt_paper_size)) {
                            availablePaperSizes.forEach { size ->
                                FilterChip(
                                    selected = studioState.config.paperSize.pwgName == size.pwgName,
                                    onClick = { onPaperSizeChange(size) },
                                    label = { Text(size.displayName) }
                                )
                            }
                        }

                        // Orientation
                        OptionSection(stringResource(R.string.opt_orientation)) {
                            PageOrientation.entries.forEach { orient ->
                                FilterChip(
                                    selected = studioState.config.orientation == orient,
                                    onClick = { onOrientationChange(orient) },
                                    label = { Text(orient.label) }
                                )
                            }
                        }

                        // Color Mode (strictly capability-gated)
                        OptionSection(stringResource(R.string.opt_color_mode)) {
                            availableColors.forEach { mode ->
                                FilterChip(
                                    selected = studioState.config.colorMode == mode,
                                    onClick = { onColorModeChange(mode) },
                                    label = { Text(mode.label) }
                                )
                            }
                        }

                        // Duplex Mode (strictly capability-gated)
                        OptionSection(stringResource(R.string.opt_duplex)) {
                            availableDuplex.forEach { duplex ->
                                FilterChip(
                                    selected = studioState.config.duplexMode == duplex,
                                    onClick = { onDuplexChange(duplex) },
                                    label = { Text(duplex.label) }
                                )
                            }
                        }

                        // Resolution & Quality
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

                        // Copies + Page Range
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(0.45f)) {
                                Text(
                                    "${stringResource(R.string.opt_copies)} (max $maxCopies)",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { onCopiesChange(studioState.config.copies - 1) },
                                        enabled = studioState.config.copies > 1,
                                        modifier = Modifier.testTag("copies_decrease_button")
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "Decrease copies")
                                    }
                                    Text(
                                        text = "${studioState.config.copies}",
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.padding(horizontal = 8.dp)
                                    )
                                    IconButton(
                                        onClick = { onCopiesChange(studioState.config.copies + 1) },
                                        enabled = studioState.config.copies < maxCopies,
                                        modifier = Modifier.testTag("copies_increase_button")
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = "Increase copies")
                                    }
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

            // Live Transmission Progress + Primary Submit CTA
            item(key = "submit_bar") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AnimatedVisibility(visible = studioState.isSubmitting && studioState.activeSubmissionRecord != null) {
                        val rec = studioState.activeSubmissionRecord
                        if (rec != null) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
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
private fun OptionSection(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            content()
        }
    }
}
