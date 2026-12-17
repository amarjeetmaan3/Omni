package com.example.omniprint.conversion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PageRangeParser
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintDocumentSource
import com.example.omniprint.model.PrintError
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintLayoutMode
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

/**
 * Provides access to a normalized document (PDF, Office-converted PDF, ID Card sheet, or Image)
 * for both zero-conversion PDF passthrough and high-precision page rasterization.
 */
class PreparedDocument(
    val displayName: String,
    val pageCount: Int,
    val isNativePdf: Boolean,
    val rawPdfFile: File?,
    private val imageBitmap: Bitmap?,
    private val ownedTempFiles: List<File>
) : Closeable {

    private var cachedPfd: ParcelFileDescriptor? = null
    private var cachedRenderer: PdfRenderer? = null

    private fun getOrOpenRenderer(): PdfRenderer? {
        if (!isNativePdf || rawPdfFile == null) return null
        if (cachedRenderer == null) {
            cachedPfd = ParcelFileDescriptor.open(rawPdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            cachedRenderer = PdfRenderer(cachedPfd!!)
        }
        return cachedRenderer
    }

    /**
     * Renders a single 0-based page to a crisp ARGB_8888 bitmap at exact target dimensions,
     * applying orientation fit and monochrome conversion when requested.
     */
    fun renderPageBitmap(
        pageIndex: Int,
        targetWidthPx: Int,
        targetHeightPx: Int,
        colorMode: PrintColorMode
    ): Bitmap {
        val safeW = targetWidthPx.coerceIn(64, 4960)
        val safeH = targetHeightPx.coerceIn(64, 7016)
        val output = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)

        if (isNativePdf) {
            val renderer = getOrOpenRenderer()
                ?: throw PrintError.DocumentReadError("PDF renderer could not be initialized.")
            if (pageIndex !in 0 until renderer.pageCount) {
                throw PrintError.DocumentReadError("Page index $pageIndex out of bounds (${renderer.pageCount}).")
            }
            renderer.openPage(pageIndex).use { page ->
                val srcW = page.width.toFloat().coerceAtLeast(1f)
                val srcH = page.height.toFloat().coerceAtLeast(1f)
                val scale = minOf(safeW / srcW, safeH / srcH)
                val dx = (safeW - srcW * scale) / 2f
                val dy = (safeH - srcH * scale) / 2f
                val matrix = Matrix().apply {
                    postScale(scale, scale)
                    postTranslate(dx, dy)
                }
                page.render(output, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            }
        } else if (imageBitmap != null) {
            val srcW = imageBitmap.width.toFloat().coerceAtLeast(1f)
            val srcH = imageBitmap.height.toFloat().coerceAtLeast(1f)
            val marginX = safeW * 0.03f
            val marginY = safeH * 0.03f
            val availW = safeW - marginX * 2f
            val availH = safeH - marginY * 2f
            val scale = minOf(availW / srcW, availH / srcH)
            val drawW = srcW * scale
            val drawH = srcH * scale
            val left = (safeW - drawW) / 2f
            val top = (safeH - drawH) / 2f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(imageBitmap, null, RectF(left, top, left + drawW, top + drawH), paint)
        }

        if (colorMode == PrintColorMode.MONOCHROME) {
            val gray = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
            val grayCanvas = Canvas(gray)
            val cm = ColorMatrix().apply { setSaturation(0f) }
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
            grayCanvas.drawBitmap(output, 0f, 0f, paint)
            output.recycle()
            return gray
        }

        return output
    }

    fun saveArchiveCopy(destFile: File): Boolean {
        destFile.parentFile?.mkdirs()
        return try {
            if (rawPdfFile != null && rawPdfFile.exists()) {
                rawPdfFile.copyTo(destFile, overwrite = true)
                true
            } else if (imageBitmap != null && !imageBitmap.isRecycled) {
                FileOutputStream(destFile).use { out ->
                    imageBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun close() {
        try {
            cachedRenderer?.close()
        } catch (_: Exception) {
        }
        try {
            cachedPfd?.close()
        } catch (_: Exception) {
        }
        try {
            imageBitmap?.recycle()
        } catch (_: Exception) {
        }
        ownedTempFiles.forEach { file ->
            try {
                file.delete()
            } catch (_: Exception) {
            }
        }
    }
}

class DocumentPageRenderer(
    private val context: Context
) {
    fun prepareDocument(source: PrintDocumentSource, config: PrintJobConfig): PreparedDocument {
        val paper = config.effectivePaperSize
        return when (source) {
            is PrintDocumentSource.PdfUri -> preparePdfFromUri(source)
            is PrintDocumentSource.PdfFileDescriptor -> preparePdfFromPfd(source)
            is PrintDocumentSource.ImageUri -> prepareImageFromUri(source)
            is PrintDocumentSource.OfficeUri -> prepareOfficeFromUri(source, paper, config.orientation)
            is PrintDocumentSource.IdCardPair -> prepareIdCardSheet(source, config)
            is PrintDocumentSource.LocalFile -> prepareFromLocalFile(source)
            is PrintDocumentSource.CalibrationTestSheet -> prepareCalibrationPdf(source, paper, config.orientation)
        }
    }

    /**
     * Applies Booklet imposition, Photo crop/borderless, Custom paper size, Page scaling,
     * and Text/Image watermarks when required, returning a composited PreparedDocument and
     * updated 0-based page list.
     */
    fun applyLayoutCompositionIfNeeded(
        source: PrintDocumentSource,
        prepared: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig
    ): Pair<PreparedDocument, List<Int>> {
        if (!config.requiresLayoutRasterization || source is PrintDocumentSource.IdCardPair) {
            return prepared to selectedPages
        }
        val compositedPdf = DocumentLayoutEngine.buildCompositedPdf(
            context = context,
            sourceDoc = prepared,
            selectedPages = selectedPages,
            config = config
        )
        val count = countPdfPages(compositedPdf)
        val newDoc = PreparedDocument(
            displayName = prepared.displayName,
            pageCount = count,
            isNativePdf = true,
            rawPdfFile = compositedPdf,
            imageBitmap = null,
            ownedTempFiles = listOf(compositedPdf)
        )
        prepared.close()
        return newDoc to (0 until count).toList()
    }

    fun renderPreviewPage(
        source: PrintDocumentSource,
        pageIndex: Int,
        maxWidthPx: Int = 720,
        config: PrintJobConfig = PrintJobConfig()
    ): Pair<Bitmap, Int> {
        val paper = config.effectivePaperSize
        val effectiveOrientation = if (config.layoutMode == PrintLayoutMode.BOOKLET) {
            PageOrientation.LANDSCAPE
        } else {
            config.orientation
        }
        val ratio = if (effectiveOrientation == PageOrientation.LANDSCAPE) {
            paper.widthMils.toFloat() / paper.heightMils.toFloat()
        } else {
            paper.heightMils.toFloat() / paper.widthMils.toFloat()
        }
        val heightPx = (maxWidthPx * ratio).toInt().coerceIn(220, 1280)

        prepareDocument(source, config).use { baseDoc ->
            val rawPageCount = baseDoc.pageCount
            val selected = runCatching {
                PageRangeParser.parseZeroBased(config.pageRangeInput, rawPageCount)
            }.getOrElse { (0 until rawPageCount).toList() }

            if (!config.requiresLayoutRasterization || source is PrintDocumentSource.IdCardPair) {
                val safeIdx = pageIndex.coerceIn(0, (rawPageCount - 1).coerceAtLeast(0))
                val bmp = baseDoc.renderPageBitmap(safeIdx, maxWidthPx, heightPx, config.colorMode)
                return bmp to rawPageCount
            }

            val previewPages = if (config.layoutMode == PrintLayoutMode.BOOKLET) {
                selected
            } else {
                listOf(pageIndex.coerceIn(0, (rawPageCount - 1).coerceAtLeast(0)))
            }
            val compositedPdf = DocumentLayoutEngine.buildCompositedPdf(
                context = context,
                sourceDoc = baseDoc,
                selectedPages = previewPages,
                config = config
            )
            PreparedDocument(
                displayName = baseDoc.displayName,
                pageCount = countPdfPages(compositedPdf),
                isNativePdf = true,
                rawPdfFile = compositedPdf,
                imageBitmap = null,
                ownedTempFiles = listOf(compositedPdf)
            ).use { composited ->
                val targetIdx = if (config.layoutMode == PrintLayoutMode.BOOKLET) {
                    pageIndex.coerceIn(0, (composited.pageCount - 1).coerceAtLeast(0))
                } else {
                    0
                }
                val bmp = composited.renderPageBitmap(targetIdx, maxWidthPx, heightPx, config.colorMode)
                val reportedTotal = if (config.layoutMode == PrintLayoutMode.BOOKLET) composited.pageCount else rawPageCount
                return bmp to reportedTotal
            }
        }
    }

    fun renderPageThumbnails(
        source: PrintDocumentSource,
        maxThumbnails: Int = 16,
        thumbWidthPx: Int = 160,
        config: PrintJobConfig = PrintJobConfig()
    ): List<Pair<Int, Bitmap>> {
        prepareDocument(source, config).use { doc ->
            val limit = doc.pageCount.coerceAtMost(maxThumbnails)
            val thumbHeight = (thumbWidthPx * 1.41f).toInt()
            return (0 until limit).map { idx ->
                idx to doc.renderPageBitmap(idx, thumbWidthPx, thumbHeight, config.colorMode)
            }
        }
    }

    fun selectedPageIndices(doc: PreparedDocument, config: PrintJobConfig): List<Int> {
        return PageRangeParser.parseZeroBased(config.pageRangeInput, doc.pageCount)
    }

    private fun preparePdfFromUri(source: PrintDocumentSource.PdfUri): PreparedDocument {
        val tempFile = File.createTempFile("omniprint_src_", ".pdf", context.cacheDir)
        try {
            context.contentResolver.openInputStream(source.uri)?.use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            } ?: throw PrintError.DocumentReadError("Could not open PDF stream from selected file.")

            val pageCount = countPdfPages(tempFile)
            return PreparedDocument(
                displayName = source.displayName,
                pageCount = pageCount,
                isNativePdf = true,
                rawPdfFile = tempFile,
                imageBitmap = null,
                ownedTempFiles = listOf(tempFile)
            )
        } catch (e: PrintError) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            throw PrintError.DocumentReadError(e.message ?: "Failed to read PDF document.")
        }
    }

    private fun prepareOfficeFromUri(
        source: PrintDocumentSource.OfficeUri,
        paper: PaperSizeSpec,
        orientation: PageOrientation
    ): PreparedDocument {
        val pdfFile = context.contentResolver.openInputStream(source.uri)?.use { stream ->
            OfficeDocumentConverter.convertStreamToPdf(
                context = context,
                inputStream = stream,
                extension = source.extension,
                displayName = source.displayName,
                paperSize = paper,
                orientation = orientation
            )
        } ?: throw PrintError.DocumentReadError("Could not open office document stream.")

        val pageCount = countPdfPages(pdfFile)
        return PreparedDocument(
            displayName = source.displayName,
            pageCount = pageCount,
            isNativePdf = true,
            rawPdfFile = pdfFile,
            imageBitmap = null,
            ownedTempFiles = listOf(pdfFile)
        )
    }

    private fun prepareIdCardSheet(
        source: PrintDocumentSource.IdCardPair,
        config: PrintJobConfig
    ): PreparedDocument {
        val pdfFile = DocumentLayoutEngine.buildIdCardPdf(
            context = context,
            frontUri = source.frontUri,
            backUri = source.backUri,
            config = config
        )
        val count = countPdfPages(pdfFile)
        return PreparedDocument(
            displayName = source.displayName,
            pageCount = count,
            isNativePdf = true,
            rawPdfFile = pdfFile,
            imageBitmap = null,
            ownedTempFiles = listOf(pdfFile)
        )
    }

    private fun prepareFromLocalFile(source: PrintDocumentSource.LocalFile): PreparedDocument {
        if (!source.file.exists()) {
            throw PrintError.DocumentReadError("Archived file '${source.displayName}' no longer exists.")
        }
        return if (source.isPdf) {
            val count = countPdfPages(source.file)
            PreparedDocument(
                displayName = source.displayName,
                pageCount = count,
                isNativePdf = true,
                rawPdfFile = source.file,
                imageBitmap = null,
                ownedTempFiles = emptyList()
            )
        } else {
            val bmp = BitmapFactory.decodeFile(source.file.absolutePath)
                ?: throw PrintError.DocumentReadError("Could not decode archived image '${source.displayName}'.")
            PreparedDocument(
                displayName = source.displayName,
                pageCount = 1,
                isNativePdf = false,
                rawPdfFile = null,
                imageBitmap = bmp,
                ownedTempFiles = emptyList()
            )
        }
    }

    private fun preparePdfFromPfd(source: PrintDocumentSource.PdfFileDescriptor): PreparedDocument {
        val tempFile = File.createTempFile("omniprint_svc_", ".pdf", context.cacheDir)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(source.pfd).use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            }
            val pageCount = countPdfPages(tempFile)
            return PreparedDocument(
                displayName = source.displayName,
                pageCount = pageCount,
                isNativePdf = true,
                rawPdfFile = tempFile,
                imageBitmap = null,
                ownedTempFiles = listOf(tempFile)
            )
        } catch (e: PrintError) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            throw PrintError.DocumentReadError(e.message ?: "Failed to copy system print PDF.")
        }
    }

    private fun prepareImageFromUri(source: PrintDocumentSource.ImageUri): PreparedDocument {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(source.uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            val maxDim = 2600
            var sampleSize = 1
            while ((options.outWidth / sampleSize) > maxDim || (options.outHeight / sampleSize) > maxDim) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = context.contentResolver.openInputStream(source.uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: throw PrintError.DocumentReadError("Selected image could not be decoded.")

            PreparedDocument(
                displayName = source.displayName,
                pageCount = 1,
                isNativePdf = false,
                rawPdfFile = null,
                imageBitmap = bmp,
                ownedTempFiles = emptyList()
            )
        } catch (e: PrintError) {
            throw e
        } catch (e: Exception) {
            throw PrintError.DocumentReadError(e.message ?: "Failed to decode image.")
        }
    }

    private fun prepareCalibrationPdf(
        source: PrintDocumentSource.CalibrationTestSheet,
        paperSize: PaperSizeSpec,
        orientation: PageOrientation
    ): PreparedDocument {
        val tempFile = File.createTempFile("omniprint_test_", ".pdf", context.cacheDir)
        val widthPt = if (orientation == PageOrientation.LANDSCAPE) paperSize.heightPoints.toInt() else paperSize.widthPoints.toInt()
        val heightPt = if (orientation == PageOrientation.LANDSCAPE) paperSize.widthPoints.toInt() else paperSize.heightPoints.toInt()

        val pdf = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(widthPt, heightPt, 1).create()
        val page = pdf.startPage(pageInfo)
        val c = page.canvas

        val bgPaint = Paint().apply { color = Color.WHITE }
        c.drawRect(0f, 0f, widthPt.toFloat(), heightPt.toFloat(), bgPaint)

        val borderPaint = Paint().apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        val margin = 36f
        c.drawRect(margin, margin, widthPt - margin, heightPt - margin, borderPaint)

        val headerBg = Paint().apply { color = Color.rgb(15, 23, 42) }
        c.drawRect(margin, margin, widthPt - margin, margin + 76f, headerBg)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(148, 163, 184)
            textSize = 10f
            typeface = Typeface.MONOSPACE
        }
        c.drawText("OMNIPRINT UNIVERSAL CALIBRATION SHEET", margin + 16f, margin + 34f, titlePaint)
        c.drawText("Standards-Based Android Print Engine & System Print Service", margin + 16f, margin + 54f, subPaint)

        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            textSize = 11f
            typeface = Typeface.SANS_SERIF
        }
        val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
        }
        var y = margin + 104f
        c.drawText("Target Printer: ${source.printerLabel}", margin + 16f, y, bodyPaint)
        y += 18f
        c.drawText("Detected Protocols: ${source.protocolSummary}", margin + 16f, y, monoPaint)
        y += 16f
        c.drawText("Verified Languages: ${source.languageSummary}", margin + 16f, y, monoPaint)
        y += 16f
        c.drawText("Media: ${paperSize.displayName} (${widthPt}x${heightPt} pt) • ${orientation.label}", margin + 16f, y, monoPaint)

        y += 28f
        val barColors = listOf(
            Color.rgb(0, 174, 239) to "CYAN",
            Color.rgb(236, 0, 140) to "MAGENTA",
            Color.rgb(255, 242, 0) to "YELLOW",
            Color.rgb(15, 23, 42) to "BLACK",
            Color.rgb(29, 78, 216) to "COBALT",
            Color.rgb(13, 148, 136) to "TEAL"
        )
        val usableW = widthPt - margin * 2 - 32f
        val barW = usableW / barColors.size
        barColors.forEachIndexed { idx, (col, label) ->
            val left = margin + 16f + idx * barW
            val p = Paint().apply { color = col }
            c.drawRect(left, y, left + barW - 6f, y + 36f, p)
            c.drawText(label, left + 2f, y + 48f, monoPaint)
        }

        y += 72f
        c.drawText("Grayscale Density Wedge (0% – 100%)", margin + 16f, y - 6f, bodyPaint)
        val stepW = usableW / 10f
        for (i in 0 until 10) {
            val gray = 255 - (i * 28).coerceAtMost(255)
            val p = Paint().apply { color = Color.rgb(gray, gray, gray) }
            val left = margin + 16f + i * stepW
            c.drawRect(left, y, left + stepW - 2f, y + 26f, p)
            c.drawRect(left, y, left + stepW - 2f, y + 26f, borderPaint)
        }

        y += 56f
        c.drawText("Line Weight & Alignment Grid", margin + 16f, y, bodyPaint)
        y += 14f
        val lineWidths = listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.5f)
        lineWidths.forEach { lw ->
            val lp = Paint().apply {
                color = Color.BLACK
                strokeWidth = lw
            }
            c.drawLine(margin + 16f, y, widthPt - margin - 16f, y, lp)
            c.drawText("${lw}pt", widthPt - margin - 48f, y - 2f, monoPaint)
            y += 16f
        }

        fun drawCrosshair(cx: Float, cy: Float) {
            val cp = Paint().apply {
                color = Color.BLACK
                strokeWidth = 0.75f
                style = Paint.Style.STROKE
            }
            c.drawCircle(cx, cy, 8f, cp)
            c.drawLine(cx - 12f, cy, cx + 12f, cy, cp)
            c.drawLine(cx, cy - 12f, cx, cy + 12f, cp)
        }
        drawCrosshair(margin + 20f, heightPt - margin - 20f)
        drawCrosshair(widthPt - margin - 20f, heightPt - margin - 20f)

        c.drawText("OmniPrint Calibration Verified", margin + 44f, heightPt - margin - 16f, monoPaint)

        pdf.finishPage(page)
        FileOutputStream(tempFile).use { pdf.writeTo(it) }
        pdf.close()

        return PreparedDocument(
            displayName = source.displayName,
            pageCount = 1,
            isNativePdf = true,
            rawPdfFile = tempFile,
            imageBitmap = null,
            ownedTempFiles = listOf(tempFile)
        )
    }

    private fun countPdfPages(file: File): Int {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount <= 0) {
                    throw PrintError.DocumentReadError("PDF document contains 0 pages.")
                }
                return renderer.pageCount
            }
        }
    }
}
