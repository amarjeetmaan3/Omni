package com.example.omniprint.model

import android.net.Uri

enum class PageScalingMode(val label: String) {
    FIT_TO_PAGE("Fit to Page"),
    FILL_PAGE("Fill Page (Crop)"),
    ACTUAL_SIZE("Actual Size (100%)"),
    CUSTOM_SCALE("Custom Scale %")
}

enum class PrintLayoutMode(val label: String) {
    STANDARD("Standard"),
    PHOTO("Photo Print"),
    ID_CARD("ID Card (Front + Back)"),
    BOOKLET("Booklet")
}

enum class PhotoScaleOption(val label: String) {
    FIT("Fit Whole Photo"),
    FILL_CROP("Fill & Crop"),
    CENTER("Centered")
}

data class PhotoPrintConfig(
    val borderless: Boolean = false,
    val scaleOption: PhotoScaleOption = PhotoScaleOption.FILL_CROP,
    val paperType: String = "photographic-glossy",
    val enhanceQuality: Boolean = true
)

enum class IdCardLayoutOrientation(val label: String) {
    VERTICAL_STACK("Top & Bottom"),
    SIDE_BY_SIDE("Side by Side")
}

data class IdCardPrintConfig(
    val layout: IdCardLayoutOrientation = IdCardLayoutOrientation.VERTICAL_STACK,
    val scalePercent: Int = 100, // 100% = ISO/IEC 7810 ID-1 (85.6 x 54 mm)
    val marginMm: Int = 12,
    val spacingMm: Int = 10,
    val centerOnPage: Boolean = true,
    val drawCutGuides: Boolean = true
)

data class BookletPrintConfig(
    val gutterMarginPt: Int = 18,
    val drawFoldLine: Boolean = true,
    val duplexFlipShortEdge: Boolean = true
)

enum class WatermarkType(val label: String) {
    NONE("None"),
    TEXT("Text"),
    IMAGE("Image")
}

enum class WatermarkPosition(val label: String) {
    DIAGONAL_CENTER("Diagonal Center"),
    CENTER("Center"),
    TOP_RIGHT("Top Right"),
    BOTTOM_RIGHT("Bottom Right"),
    TILED("Tiled Grid")
}

data class WatermarkConfig(
    val type: WatermarkType = WatermarkType.NONE,
    val text: String = "CONFIDENTIAL",
    val imageUri: Uri? = null,
    val position: WatermarkPosition = WatermarkPosition.DIAGONAL_CENTER,
    val sizeScale: Float = 1.0f, // 0.5f .. 2.0f
    val opacity: Float = 0.25f,  // 0.05f .. 0.85f
    val rotationDeg: Float = -35f,
    val colorArgb: Int = 0xFF1E293B.toInt()
) {
    val isActive: Boolean
        get() = when (type) {
            WatermarkType.NONE -> false
            WatermarkType.TEXT -> text.isNotBlank()
            WatermarkType.IMAGE -> imageUri != null
        }
}

data class CloudEndpointConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val authScheme: String = "Bearer", // Bearer | Basic
    val username: String = "",
    val hasToken: Boolean = false,
    val encryptPayloads: Boolean = true,
    val isConnected: Boolean = false,
    val lastSyncMs: Long = 0L,
    val lastError: String? = null
)

data class DiagnosticCheckItem(
    val name: String,
    val passed: Boolean,
    val detail: String,
    val recommendation: String? = null
)

data class PrinterDiagnosticReport(
    val printerId: String,
    val printerName: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val overallHealthy: Boolean,
    val checks: List<DiagnosticCheckItem>,
    val summaryText: String
)

object PrintJobConfigSerializer {
    fun toJson(config: PrintJobConfig): String {
        val entries = linkedMapOf<String, Any?>(
            "paperPwg" to config.paperSize.pwgName,
            "customW" to config.customWidthMm?.toDouble(),
            "customH" to config.customHeightMm?.toDouble(),
            "tray" to config.paperTray,
            "mediaType" to config.paperType,
            "orientation" to config.orientation.name,
            "colorMode" to config.colorMode.name,
            "duplex" to config.duplexMode.name,
            "dpiX" to config.resolution.horizontalDpi,
            "dpiY" to config.resolution.verticalDpi,
            "quality" to config.quality.name,
            "copies" to config.copies,
            "pageRange" to config.pageRangeInput,
            "scaling" to config.scalingMode.name,
            "scalePct" to config.customScalePercent,
            "layoutMode" to config.layoutMode.name,
            "borderless" to config.borderless,
            "wmType" to config.watermark.type.name,
            "wmText" to config.watermark.text,
            "wmPos" to config.watermark.position.name,
            "wmScale" to config.watermark.sizeScale.toDouble(),
            "wmAlpha" to config.watermark.opacity.toDouble(),
            "wmRot" to config.watermark.rotationDeg.toDouble()
        )
        return buildString {
            append('{')
            var first = true
            for ((key, value) in entries) {
                if (value == null) continue
                if (!first) append(',')
                first = false
                append('"').append(escapeJson(key)).append("\":")
                when (value) {
                    is String -> append('"').append(escapeJson(value)).append('"')
                    is Number, is Boolean -> append(value.toString())
                    else -> append('"').append(escapeJson(value.toString())).append('"')
                }
            }
            append('}')
        }
    }

    fun fromJson(json: String?): PrintJobConfig? {
        if (json.isNullOrBlank()) return null
        return try {
            val map = parseFlatJsonObject(json)
            if (map.isEmpty()) return null

            val paper = PaperSizeSpec.fromPwgKeyword(map["paperPwg"] ?: PaperSizeSpec.A4.pwgName)
                ?: PaperSizeSpec.A4
            val customW = map["customW"]?.toFloatOrNull()
            val customH = map["customH"]?.toFloatOrNull()
            val tray = map["tray"]?.takeIf { it.isNotBlank() }
            val mediaType = map["mediaType"]?.takeIf { it.isNotBlank() }
            val orientation = enumValueOr(map["orientation"].orEmpty(), PageOrientation.PORTRAIT)
            val colorMode = enumValueOr(map["colorMode"].orEmpty(), PrintColorMode.MONOCHROME)
            val duplex = enumValueOr(map["duplex"].orEmpty(), DuplexMode.NONE)
            val dpiX = map["dpiX"]?.toIntOrNull() ?: 300
            val dpiY = map["dpiY"]?.toIntOrNull() ?: 300
            val quality = enumValueOr(map["quality"].orEmpty(), PrintQuality.NORMAL)
            val copies = (map["copies"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
            val pageRange = map["pageRange"].orEmpty()
            val scaling = enumValueOr(map["scaling"].orEmpty(), PageScalingMode.FIT_TO_PAGE)
            val scalePct = map["scalePct"]?.toIntOrNull() ?: 100
            val layout = enumValueOr(map["layoutMode"].orEmpty(), PrintLayoutMode.STANDARD)
            val borderless = map["borderless"]?.toBooleanStrictOrNull() ?: false
            val wmType = enumValueOr(map["wmType"].orEmpty(), WatermarkType.NONE)
            val wmText = map["wmText"] ?: "CONFIDENTIAL"
            val wmPos = enumValueOr(map["wmPos"].orEmpty(), WatermarkPosition.DIAGONAL_CENTER)
            val wmScale = map["wmScale"]?.toFloatOrNull() ?: 1.0f
            val wmAlpha = map["wmAlpha"]?.toFloatOrNull() ?: 0.25f
            val wmRot = map["wmRot"]?.toFloatOrNull() ?: -35f

            PrintJobConfig(
                paperSize = paper,
                customWidthMm = customW,
                customHeightMm = customH,
                paperTray = tray,
                paperType = mediaType,
                orientation = orientation,
                colorMode = colorMode,
                duplexMode = duplex,
                resolution = PrintResolutionSpec(dpiX, dpiY),
                quality = quality,
                copies = copies,
                pageRangeInput = pageRange,
                scalingMode = scaling,
                customScalePercent = scalePct,
                layoutMode = layout,
                borderless = borderless,
                watermark = WatermarkConfig(
                    type = wmType,
                    text = wmText,
                    position = wmPos,
                    sizeScale = wmScale,
                    opacity = wmAlpha,
                    rotationDeg = wmRot
                )
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun escapeJson(value: String): String = buildString(value.length + 4) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun parseFlatJsonObject(json: String): Map<String, String> {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return emptyMap()
        val result = linkedMapOf<String, String>()
        var idx = 1
        val len = trimmed.length - 1

        fun skipWs() {
            while (idx < len && trimmed[idx].isWhitespace()) idx++
        }

        fun readQuoted(): String {
            idx++ // skip opening quote
            val sb = StringBuilder()
            while (idx < len) {
                val ch = trimmed[idx++]
                if (ch == '\\' && idx < len) {
                    when (val esc = trimmed[idx++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> sb.append(esc)
                    }
                } else if (ch == '"') {
                    break
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        while (idx < len) {
            skipWs()
            if (idx >= len) break
            if (trimmed[idx] == ',') {
                idx++
                continue
            }
            if (trimmed[idx] != '"') break
            val key = readQuoted()
            skipWs()
            if (idx >= len || trimmed[idx] != ':') break
            idx++
            skipWs()
            if (idx >= len) break
            val value = if (trimmed[idx] == '"') {
                readQuoted()
            } else {
                val start = idx
                while (idx < len && trimmed[idx] != ',' && !trimmed[idx].isWhitespace()) idx++
                trimmed.substring(start, idx)
            }
            if (value != "null") {
                result[key] = value
            }
        }
        return result
    }

    private inline fun <reified T : Enum<T>> enumValueOr(raw: String, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == raw } ?: fallback
}
