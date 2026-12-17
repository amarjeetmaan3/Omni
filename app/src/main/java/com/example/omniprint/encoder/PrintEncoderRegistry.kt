package com.example.omniprint.encoder

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.example.omniprint.conversion.PreparedDocument
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import java.io.FileInputStream
import java.io.OutputStream

/**
 * Contract for all registered Printer Description Language (PDL) encoders.
 * Adding a new printer language only requires implementing PrintEncoder and registering it.
 */
interface PrintEncoder {
    val language: PrinterLanguage
    val mimeType: String
    val priority: Int

    /**
     * Returns true when this encoder can stream the document without rasterizing/re-encoding.
     */
    fun supportsDirectPassthrough(
        document: PreparedDocument,
        selectedPages: List<Int>
    ): Boolean = false

    fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    )
}

/**
 * PDF Direct Encoder:
 * - Zero-conversion passthrough when source is already a PDF and all pages are selected.
 * - Clean native Android PdfDocument generation when subsetting pages or converting images to PDF.
 */
class PdfDirectEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.PDF
    override val mimeType: String = PrinterLanguage.PDF.primaryMimeType
    override val priority: Int = 1

    override fun supportsDirectPassthrough(
        document: PreparedDocument,
        selectedPages: List<Int>
    ): Boolean {
        return document.isNativePdf &&
            document.rawPdfFile != null &&
            selectedPages.size == document.pageCount &&
            selectedPages.indices.all { selectedPages[it] == it }
    }

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        if (supportsDirectPassthrough(document, selectedPages) && document.rawPdfFile != null) {
            val file = document.rawPdfFile
            val total = file.length().coerceAtLeast(1L)
            var copied = 0L
            val buffer = ByteArray(16 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    if (isCancelled()) return
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
            }
            output.flush()
            onProgress(1f)
            return
        }

        // Convert image or selected page range to a valid PDF document
        val pdf = PdfDocument()
        val paper = config.effectivePaperSize
        val widthPt = if (config.orientation == PageOrientation.LANDSCAPE) {
            paper.heightPoints.toInt()
        } else {
            paper.widthPoints.toInt()
        }
        val heightPt = if (config.orientation == PageOrientation.LANDSCAPE) {
            paper.widthPoints.toInt()
        } else {
            paper.heightPoints.toInt()
        }
        val renderDpi = config.resolution.effectiveDpi.coerceIn(150, 300)
        val bmpW = paper.pixelWidth(renderDpi, config.orientation)
        val bmpH = paper.pixelHeight(renderDpi, config.orientation)

        try {
            selectedPages.forEachIndexed { idx, pageIndex ->
                if (isCancelled()) return
                val pageInfo = PdfDocument.PageInfo.Builder(widthPt, heightPt, idx + 1).create()
                val page = pdf.startPage(pageInfo)
                val bmp = document.renderPageBitmap(pageIndex, bmpW, bmpH, config.colorMode)
                try {
                    val canvas: Canvas = page.canvas
                    canvas.drawColor(Color.WHITE)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    canvas.drawBitmap(bmp, null, RectF(0f, 0f, widthPt.toFloat(), heightPt.toFloat()), paint)
                } finally {
                    bmp.recycle()
                }
                pdf.finishPage(page)
                onProgress(((idx + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 0.95f))
            }
            pdf.writeTo(output)
            output.flush()
            onProgress(1f)
        } finally {
            pdf.close()
        }
    }
}

/**
 * Centralized registry of all standard office & thermal PDL encoders.
 * Selects the optimal encoder strictly from verified printer capabilities — never sends an unsupported PDL.
 */
class PrintEncoderRegistry(
    encoders: List<PrintEncoder> = defaultEncoders()
) {
    private val encodersByLanguage: Map<PrinterLanguage, PrintEncoder> =
        encoders.associateBy { it.language }

    fun registeredLanguages(): List<PrinterLanguage> =
        encodersByLanguage.values.sortedBy { it.priority }.map { it.language }

    fun getEncoder(language: PrinterLanguage): PrintEncoder? = encodersByLanguage[language]

    /**
     * Automatically chooses the highest-ranked registered encoder that is BOTH verified
     * as supported by the target printer AND appropriate for the chosen transport protocol.
     */
    fun selectBestEncoder(
        capabilities: PrinterCapabilities,
        protocol: PrinterProtocol
    ): PrintEncoder? {
        if (capabilities.supportedLanguages.isEmpty()) return null

        val protocolOrder: List<PrinterLanguage> = when (protocol) {
            PrinterProtocol.IPPS,
            PrinterProtocol.IPP,
            PrinterProtocol.WIFI_DIRECT,
            PrinterProtocol.CLOUD_HTTPS -> listOf(
                PrinterLanguage.PDF,
                PrinterLanguage.PWG_RASTER,
                PrinterLanguage.APPLE_URF,
                PrinterLanguage.PCLM,
                PrinterLanguage.POSTSCRIPT,
                PrinterLanguage.PCL_XL,
                PrinterLanguage.PCL_5,
                PrinterLanguage.ESC_P,
                PrinterLanguage.ESC_POS,
                PrinterLanguage.ZPL
            )
            PrinterProtocol.RAW_9100,
            PrinterProtocol.LPD,
            PrinterProtocol.USB -> listOf(
                PrinterLanguage.PDF,
                PrinterLanguage.PCL_XL,
                PrinterLanguage.POSTSCRIPT,
                PrinterLanguage.PCL_5,
                PrinterLanguage.ESC_P,
                PrinterLanguage.ESC_POS,
                PrinterLanguage.ZPL,
                PrinterLanguage.PWG_RASTER,
                PrinterLanguage.PCLM,
                PrinterLanguage.APPLE_URF
            )
            PrinterProtocol.BLUETOOTH -> listOf(
                PrinterLanguage.ESC_POS,
                PrinterLanguage.ZPL,
                PrinterLanguage.ESC_P,
                PrinterLanguage.PCL_5,
                PrinterLanguage.PDF,
                PrinterLanguage.PWG_RASTER
            )
        }

        for (lang in protocolOrder) {
            if (lang in capabilities.supportedLanguages) {
                val encoder = encodersByLanguage[lang]
                if (encoder != null) return encoder
            }
        }
        return null
    }

    companion object {
        fun defaultEncoders(): List<PrintEncoder> = listOf(
            PdfDirectEncoder(),
            PwgRasterEncoder(),
            AppleUrfEncoder(),
            PclmEncoder(),
            PclXlEncoder(),
            PostScriptEncoder(),
            Pcl5Encoder(),
            EscPEncoder(),
            EscPosEncoder(),
            ZplEncoder()
        )
    }
}
