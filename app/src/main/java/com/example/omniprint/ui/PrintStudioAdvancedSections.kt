package com.example.omniprint.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.omniprint.model.BookletPrintConfig
import com.example.omniprint.model.IdCardLayoutOrientation
import com.example.omniprint.model.IdCardPrintConfig
import com.example.omniprint.model.PageScalingMode
import com.example.omniprint.model.PhotoPrintConfig
import com.example.omniprint.model.PhotoScaleOption
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintLayoutMode
import com.example.omniprint.model.WatermarkConfig
import com.example.omniprint.model.WatermarkPosition
import com.example.omniprint.model.WatermarkType
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdvancedLayoutAndWatermarkSections(
    config: PrintJobConfig,
    borderlessSupportedByPrinter: Boolean,
    onScalingModeChange: (PageScalingMode) -> Unit,
    onCustomScalePercentChange: (Int) -> Unit,
    onBorderlessChange: (Boolean) -> Unit,
    onPhotoConfigChange: ((PhotoPrintConfig) -> PhotoPrintConfig) -> Unit,
    onIdCardConfigChange: ((IdCardPrintConfig) -> IdCardPrintConfig) -> Unit,
    onBookletConfigChange: ((BookletPrintConfig) -> BookletPrintConfig) -> Unit,
    onWatermarkConfigChange: ((WatermarkConfig) -> WatermarkConfig) -> Unit,
    onPickWatermarkImage: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Page Scaling Mode
        Text("Page Scaling & Fit", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PageScalingMode.entries.forEach { mode ->
                FilterChip(
                    selected = config.scalingMode == mode,
                    onClick = { onScalingModeChange(mode) },
                    label = { Text(mode.label) }
                )
            }
        }
        if (config.scalingMode == PageScalingMode.CUSTOM_SCALE) {
            Column {
                Text("Scale: ${config.customScalePercent}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = config.customScalePercent.toFloat(),
                    onValueChange = { onCustomScalePercentChange(it.roundToInt()) },
                    valueRange = 25f..200f
                )
            }
        }

        // Photo Options
        if (config.layoutMode == PrintLayoutMode.PHOTO) {
            Text("Photo Print Options", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PhotoScaleOption.entries.forEach { opt ->
                    FilterChip(
                        selected = config.photoConfig.scaleOption == opt,
                        onClick = { onPhotoConfigChange { it.copy(scaleOption = opt) } },
                        label = { Text(opt.label) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Borderless Photo Printing", style = MaterialTheme.typography.bodyMedium)
                    if (!borderlessSupportedByPrinter) {
                        Text(
                            "Note: Printer did not advertise borderless; minimum margin fallback applied.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = config.borderless,
                    onCheckedChange = onBorderlessChange,
                    modifier = Modifier.testTag("photo_borderless_switch")
                )
            }
        }

        // ID Card Options
        if (config.layoutMode == PrintLayoutMode.ID_CARD) {
            Text("ID Card Layout (ISO ID-1 85.6 × 54 mm)", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                IdCardLayoutOrientation.entries.forEach { layout ->
                    FilterChip(
                        selected = config.idCardConfig.layout == layout,
                        onClick = { onIdCardConfigChange { it.copy(layout = layout) } },
                        label = { Text(layout.label) }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Print Corner Cut Guides", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = config.idCardConfig.drawCutGuides,
                    onCheckedChange = { checked -> onIdCardConfigChange { it.copy(drawCutGuides = checked) } }
                )
            }
            Column {
                Text("Card Scale: ${config.idCardConfig.scalePercent}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = config.idCardConfig.scalePercent.toFloat(),
                    onValueChange = { pct -> onIdCardConfigChange { it.copy(scalePercent = pct.roundToInt()) } },
                    valueRange = 80f..140f
                )
            }
        }

        // Booklet Options
        if (config.layoutMode == PrintLayoutMode.BOOKLET) {
            Text("Booklet Imposition (2-Up Saddle Stitch)", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Draw Center Fold Guide", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = config.bookletConfig.drawFoldLine,
                    onCheckedChange = { checked -> onBookletConfigChange { it.copy(drawFoldLine = checked) } }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Duplex Short-Edge Binding", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = config.bookletConfig.duplexFlipShortEdge,
                    onCheckedChange = { checked -> onBookletConfigChange { it.copy(duplexFlipShortEdge = checked) } }
                )
            }
        }

        // Watermark Overlay Controls
        Text("Watermark Overlay", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WatermarkType.entries.forEach { wt ->
                FilterChip(
                    selected = config.watermark.type == wt,
                    onClick = { onWatermarkConfigChange { it.copy(type = wt) } },
                    label = { Text(wt.label) }
                )
            }
        }

        if (config.watermark.type == WatermarkType.TEXT) {
            OutlinedTextField(
                value = config.watermark.text,
                onValueChange = { txt -> onWatermarkConfigChange { it.copy(text = txt) } },
                label = { Text("Watermark Text") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("watermark_text_input")
            )
        } else if (config.watermark.type == WatermarkType.IMAGE) {
            OutlinedButton(
                onClick = onPickWatermarkImage,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pick_watermark_image_button")
            ) {
                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (config.watermark.imageUri != null) "Change Watermark Logo" else "Select Watermark Image")
            }
        }

        if (config.watermark.type != WatermarkType.NONE) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                WatermarkPosition.entries.forEach { pos ->
                    FilterChip(
                        selected = config.watermark.position == pos,
                        onClick = { onWatermarkConfigChange { it.copy(position = pos) } },
                        label = { Text(pos.label) }
                    )
                }
            }
            Column {
                Text(
                    "Opacity: ${(config.watermark.opacity * 100).roundToInt()}% · Scale: ${(config.watermark.sizeScale * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = config.watermark.opacity,
                    onValueChange = { a -> onWatermarkConfigChange { it.copy(opacity = a) } },
                    valueRange = 0.08f..0.75f
                )
                Slider(
                    value = config.watermark.sizeScale,
                    onValueChange = { s -> onWatermarkConfigChange { it.copy(sizeScale = s) } },
                    valueRange = 0.5f..1.8f
                )
            }
        }
    }
}
