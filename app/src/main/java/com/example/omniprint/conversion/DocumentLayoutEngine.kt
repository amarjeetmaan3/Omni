package com.example.omniprint.conversion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.example.omniprint.model.IdCardLayoutOrientation
import com.example.omniprint.model.IdCardPrintConfig
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PageScalingMode
import com.example.omniprint.model.PhotoScaleOption
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrintLayoutMode
import com.example.omniprint.model.WatermarkConfig
import com.example.omniprint.model.WatermarkPosition
import com.example.omniprint.model.WatermarkType
import java.io.File
import java.io.FileOutputStream

data class SimpleRectF(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun toAndroidRectF(): RectF = RectF(left, top, right, bottom)
}

/**
 * Pure-Kotlin geometry and booklet imposition helpers (JVM-testable without Android dependencies).
 */
object LayoutPlanner {

    /**
     * Saddle-stitch 2-up booklet imposition for N pages padded to multiple of 4.
     * For 4 pages [0,1,2,3], returns:
     *  Sheet 0 Front (Left=page 4(3), Right=page 1(0))
     *  Sheet 0 Back  (Left=page 2(1), Right=page 3(2))
     * Null entries denote blank padding pages.
     */
    fun computeBookletSheetPairs(selectedPages: List<Int>): List<Pair<Int?, Int?>> {
        if (selectedPages.isEmpty()) return emptyList()
        val n = selectedPages.size
        val paddedCount = ((n + 3) / 4) * 4
        fun pageAt(slot: Int): Int? = if (slot in selectedPages.indices) selectedPages[slot] else null

        val sheets = mutableListOf<Pair<Int?, Int?>>()
        val sheetCount = paddedCount / 4
        for (s in 0 until sheetCount) {
            val frontLeft = pageAt(paddedCount - 1 - 2 * s)
            val frontRight = pageAt(2 * s)
            val backLeft = pageAt(2 * s + 1)
            val backRight = pageAt(paddedCount - 2 - 2 * s)
            sheets.add(frontLeft to frontRight)
            sheets.add(backLeft to backRight)
        }
        return sheets
    }

    /**
     * Computes destination rectangle on target canvas honoring FIT_TO_PAGE, FILL_PAGE,
     * ACTUAL_SIZE, CUSTOM_SCALE, and borderless margins.
     */
    fun computeScaledDestRect(
        srcW: Float,
        srcH: Float,
        dstW: Float,
        dstH: Float,
        scalingMode: PageScalingMode,
        customScalePercent: Int,
        borderless: Boolean
    ): SimpleRectF {
        val marginRatio = if (borderless) 0f else 0.025f
        val availW = (dstW * (1f - marginRatio * 2f)).coerceAtLeast(1f)
        val availH = (dstH * (1f - marginRatio * 2f)).coerceAtLeast(1f)
        val safeSrcW = srcW.coerceAtLeast(1f)
        val safeSrcH = srcH.coerceAtLeast(1f)

        val scale = when (scalingMode) {
            PageScalingMode.FIT_TO_PAGE -> minOf(availW / safeSrcW, availH / safeSrcH)
            PageScalingMode.FILL_PAGE -> maxOf(dstW / safeSrcW, dstH / safeSrcH)
            PageScalingMode.ACTUAL_SIZE -> minOf(availW / safeSrcW, availH / safeSrcH) * 1.0f
            PageScalingMode.CUSTOM_SCALE -> {
                val fit = minOf(availW / safeSrcW, availH / safeSrcH)
                fit * (customScalePercent.coerceIn(25, 200) / 100f)
            }
        }
        val drawW = safeSrcW * scale
        val drawH = safeSrcH * scale
        val left = (dstW - drawW) / 2f
        val top = (dstH - drawH) / 2f
        return SimpleRectF(left, top, left + drawW, top + drawH)
    }

    /**
     * ISO/IEC 7810 ID-1 standard physical size: 85.60 mm × 53.98 mm.
     * Computes normalized positions within [0..pageWidthPt, 0..pageHeightPt].
     */
    fun computeIdCardBoxes(
        pageWidthPt: Float,
        pageHeightPt: Float,
        config: IdCardPrintConfig
    ): Pair<SimpleRectF, SimpleRectF> {
        val mmToPt = 72f / 25.4f
        val scale = config.scalePercent.coerceIn(60, 150) / 100f
        val cardW = 85.60f * mmToPt * scale
        val cardH = 53.98f * mmToPt * scale
        val spacing = config.spacingMm * mmToPt
        val margin = config.marginMm * mmToPt

        return if (config.layout == IdCardLayoutOrientation.SIDE_BY_SIDE && cardW * 2f + spacing < pageWidthPt) {
            val totalW = cardW * 2f + spacing
            val startX = if (config.centerOnPage) (pageWidthPt - totalW) / 2f else margin
            val startY = if (config.centerOnPage) (pageHeightPt - cardH) / 2f else margin
            val front = SimpleRectF(startX, startY, startX + cardW, startY + cardH)
            val back = SimpleRectF(startX + cardW + spacing, startY, startX + totalW, startY + cardH)
            front to back
        } else {
            val totalH = cardH * 2f + spacing
            val startX = if (config.centerOnPage) (pageWidthPt - cardW) / 2f else margin
            val startY = if (config.centerOnPage) (pageHeightPt - totalH) / 2f else margin
            val front = SimpleRectF(startX, startY, startX + cardW, startY + cardH)
            val back = SimpleRectF(startX, startY + cardH + spacing, startX + cardW, startY + totalH)
            front to back
        }
    }
}

/**
 * Composites advanced print layouts (Booklet imposition, ID Card double-sided sheet,
 * Photo crop/borderless, Custom scaling, and Text/Image Watermarks) into a unified PDF
 * so every PDL encoder and PDF passthrough honors all print studio settings identically.
 */
object DocumentLayoutEngine {

    fun buildCompositedPdf(
        context: Context,
        sourceDoc: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig
    ): File {
        val paper = config.effectivePaperSize
        val effectiveOrientation = if (config.layoutMode == PrintLayoutMode.BOOKLET) {
            PageOrientation.LANDSCAPE
        } else {
            config.orientation
        }
        val widthPt = if (effectiveOrientation == PageOrientation.LANDSCAPE) paper.heightPoints.toInt() else paper.widthPoints.toInt()
        val heightPt = if (effectiveOrientation == PageOrientation.LANDSCAPE) paper.widthPoints.toInt() else paper.heightPoints.toInt()

        val renderDpi = config.resolution.effectiveDpi.coerceIn(150, 300)
        val pageBmpW = paper.pixelWidth(renderDpi, effectiveOrientation)
        val pageBmpH = paper.pixelHeight(renderDpi, effectiveOrientation)

        val watermarkBitmap = loadWatermarkBitmap(context, config.watermark)
        val tempPdf = File.createTempFile("omniprint_layout_", ".pdf", context.cacheDir)
        val pdf = PdfDocument()

        try {
            when (config.layoutMode) {
                PrintLayoutMode.BOOKLET -> {
                    val sheets = LayoutPlanner.computeBookletSheetPairs(selectedPages)
                    val halfW = pageBmpW / 2
                    val gutterPt = config.bookletConfig.gutterMarginPt.toFloat()
                    sheets.forEachIndexed { sheetIdx, (leftIdx, rightIdx) ->
                        val pageInfo = PdfDocument.PageInfo.Builder(widthPt, heightPt, sheetIdx + 1).create()
                        val page = pdf.startPage(pageInfo)
                        val canvas = page.canvas
                        canvas.drawColor(Color.WHITE)

                        val halfWidthPt = widthPt / 2f
                        if (leftIdx != null) {
                            val bmp = sourceDoc.renderPageBitmap(leftIdx, halfW, pageBmpH, config.colorMode)
                            try {
                                val dest = RectF(gutterPt, 12f, halfWidthPt - gutterPt / 2f, heightPt - 12f)
                                canvas.drawBitmap(bmp, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                            } finally {
                                bmp.recycle()
                            }
                        }
                        if (rightIdx != null) {
                            val bmp = sourceDoc.renderPageBitmap(rightIdx, halfW, pageBmpH, config.colorMode)
                            try {
                                val dest = RectF(halfWidthPt + gutterPt / 2f, 12f, widthPt - gutterPt, heightPt - 12f)
                                canvas.drawBitmap(bmp, null, dest, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                            } finally {
                                bmp.recycle()
                            }
                        }
                        if (config.bookletConfig.drawFoldLine) {
                            val foldPaint = Paint().apply {
                                color = Color.argb(110, 100, 116, 139)
                                strokeWidth = 0.8f
                                pathEffect = DashPathEffect(floatArrayOf(5f, 5f), 0f)
                            }
                            canvas.drawLine(halfWidthPt, 12f, halfWidthPt, heightPt - 12f, foldPaint)
                        }
                        drawWatermarkOverlay(canvas, widthPt.toFloat(), heightPt.toFloat(), config.watermark, watermarkBitmap)
                        pdf.finishPage(page)
                    }
                }

                else -> {
                    selectedPages.forEachIndexed { outIdx, pageIndex ->
                        val pageInfo = PdfDocument.PageInfo.Builder(widthPt, heightPt, outIdx + 1).create()
                        val page = pdf.startPage(pageInfo)
                        val canvas = page.canvas
                        canvas.drawColor(Color.WHITE)

                        val bmp = sourceDoc.renderPageBitmap(pageIndex, pageBmpW, pageBmpH, config.colorMode)
                        try {
                            val scaling = if (config.layoutMode == PrintLayoutMode.PHOTO) {
                                when (config.photoConfig.scaleOption) {
                                    PhotoScaleOption.FILL_CROP -> PageScalingMode.FILL_PAGE
                                    PhotoScaleOption.FIT, PhotoScaleOption.CENTER -> PageScalingMode.FIT_TO_PAGE
                                }
                            } else {
                                config.scalingMode
                            }
                            val borderless = config.borderless ||
                                (config.layoutMode == PrintLayoutMode.PHOTO && config.photoConfig.borderless)
                            val dest = LayoutPlanner.computeScaledDestRect(
                                srcW = bmp.width.toFloat(),
                                srcH = bmp.height.toFloat(),
                                dstW = widthPt.toFloat(),
                                dstH = heightPt.toFloat(),
                                scalingMode = scaling,
                                customScalePercent = config.customScalePercent,
                                borderless = borderless
                            ).toAndroidRectF()
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                            canvas.save()
                            canvas.clipRect(0f, 0f, widthPt.toFloat(), heightPt.toFloat())
                            canvas.drawBitmap(bmp, null, dest, paint)
                            canvas.restore()
                        } finally {
                            bmp.recycle()
                        }

                        drawWatermarkOverlay(canvas, widthPt.toFloat(), heightPt.toFloat(), config.watermark, watermarkBitmap)
                        pdf.finishPage(page)
                    }
                }
            }

            FileOutputStream(tempPdf).use { pdf.writeTo(it) }
            return tempPdf
        } catch (e: Exception) {
            tempPdf.delete()
            throw e
        } finally {
            pdf.close()
            watermarkBitmap?.recycle()
        }
    }

    fun buildIdCardPdf(
        context: Context,
        frontUri: Uri,
        backUri: Uri?,
        config: PrintJobConfig
    ): File {
        val paper = config.effectivePaperSize
        val widthPt = if (config.orientation == PageOrientation.LANDSCAPE) paper.heightPoints.toInt() else paper.widthPoints.toInt()
        val heightPt = if (config.orientation == PageOrientation.LANDSCAPE) paper.widthPoints.toInt() else paper.heightPoints.toInt()
        val frontBmp = decodeScaledUriBitmap(context, frontUri, 1600)
        val backBmp = backUri?.let { decodeScaledUriBitmap(context, it, 1600) }
        val watermarkBmp = loadWatermarkBitmap(context, config.watermark)

        val tempPdf = File.createTempFile("omniprint_idcard_", ".pdf", context.cacheDir)
        val pdf = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(widthPt, heightPt, 1).create()
            val page = pdf.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            val (frontBox, backBox) = LayoutPlanner.computeIdCardBoxes(
                pageWidthPt = widthPt.toFloat(),
                pageHeightPt = heightPt.toFloat(),
                config = config.idCardConfig
            )
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (frontBmp != null) {
                canvas.drawBitmap(frontBmp, null, frontBox.toAndroidRectF(), imgPaint)
            }
            if (backBmp != null) {
                canvas.drawBitmap(backBmp, null, backBox.toAndroidRectF(), imgPaint)
            }

            if (config.idCardConfig.drawCutGuides) {
                val guidePaint = Paint().apply {
                    color = Color.argb(150, 71, 85, 105)
                    style = Paint.Style.STROKE
                    strokeWidth = 0.8f
                    pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
                }
                val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(180, 71, 85, 105)
                    textSize = 8f
                    typeface = Typeface.MONOSPACE
                }
                canvas.drawRect(frontBox.toAndroidRectF(), guidePaint)
                canvas.drawText("FRONT (ISO ID-1)", frontBox.left, frontBox.top - 4f, labelPaint)
                if (backBmp != null) {
                    canvas.drawRect(backBox.toAndroidRectF(), guidePaint)
                    canvas.drawText("BACK (ISO ID-1)", backBox.left, backBox.top - 4f, labelPaint)
                }
            }

            drawWatermarkOverlay(canvas, widthPt.toFloat(), heightPt.toFloat(), config.watermark, watermarkBmp)
            pdf.finishPage(page)
            FileOutputStream(tempPdf).use { pdf.writeTo(it) }
            return tempPdf
        } finally {
            pdf.close()
            frontBmp?.recycle()
            backBmp?.recycle()
            watermarkBmp?.recycle()
        }
    }

    fun drawWatermarkOverlay(
        canvas: Canvas,
        width: Float,
        height: Float,
        watermark: WatermarkConfig,
        imageBitmap: Bitmap? = null
    ) {
        if (!watermark.isActive) return
        val alphaInt = (watermark.opacity.coerceIn(0.05f, 0.9f) * 255).toInt()

        when (watermark.type) {
            WatermarkType.NONE -> return
            WatermarkType.TEXT -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = watermark.colorArgb
                    alpha = alphaInt
                    textSize = (minOf(width, height) * 0.085f * watermark.sizeScale.coerceIn(0.4f, 2.2f))
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                when (watermark.position) {
                    WatermarkPosition.DIAGONAL_CENTER -> {
                        canvas.save()
                        canvas.translate(width / 2f, height / 2f)
                        canvas.rotate(watermark.rotationDeg)
                        canvas.drawText(watermark.text, 0f, paint.textSize / 3f, paint)
                        canvas.restore()
                    }
                    WatermarkPosition.CENTER -> {
                        canvas.save()
                        canvas.translate(width / 2f, height / 2f)
                        canvas.rotate(0f)
                        canvas.drawText(watermark.text, 0f, paint.textSize / 3f, paint)
                        canvas.restore()
                    }
                    WatermarkPosition.TOP_RIGHT -> {
                        paint.textAlign = Paint.Align.RIGHT
                        paint.textSize *= 0.45f
                        canvas.drawText(watermark.text, width - 28f, 36f + paint.textSize, paint)
                    }
                    WatermarkPosition.BOTTOM_RIGHT -> {
                        paint.textAlign = Paint.Align.RIGHT
                        paint.textSize *= 0.45f
                        canvas.drawText(watermark.text, width - 28f, height - 24f, paint)
                    }
                    WatermarkPosition.TILED -> {
                        paint.textSize *= 0.6f
                        val stepX = width / 2.2f
                        val stepY = height / 3.5f
                        var cy = stepY * 0.5f
                        while (cy < height) {
                            var cx = stepX * 0.5f
                            while (cx < width) {
                                canvas.save()
                                canvas.translate(cx, cy)
                                canvas.rotate(watermark.rotationDeg)
                                canvas.drawText(watermark.text, 0f, 0f, paint)
                                canvas.restore()
                                cx += stepX
                            }
                            cy += stepY
                        }
                    }
                }
            }
            WatermarkType.IMAGE -> {
                val bmp = imageBitmap ?: return
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = alphaInt
                }
                val baseW = minOf(width, height) * 0.35f * watermark.sizeScale.coerceIn(0.3f, 2f)
                val aspect = bmp.height.toFloat() / bmp.width.toFloat().coerceAtLeast(1f)
                val drawW = baseW
                val drawH = baseW * aspect
                val cx = when (watermark.position) {
                    WatermarkPosition.TOP_RIGHT, WatermarkPosition.BOTTOM_RIGHT -> width - drawW / 2f - 28f
                    else -> width / 2f
                }
                val cy = when (watermark.position) {
                    WatermarkPosition.TOP_RIGHT -> drawH / 2f + 28f
                    WatermarkPosition.BOTTOM_RIGHT -> height - drawH / 2f - 28f
                    else -> height / 2f
                }
                canvas.save()
                canvas.translate(cx, cy)
                if (watermark.position == WatermarkPosition.DIAGONAL_CENTER) {
                    canvas.rotate(watermark.rotationDeg)
                }
                canvas.drawBitmap(bmp, null, RectF(-drawW / 2f, -drawH / 2f, drawW / 2f, drawH / 2f), paint)
                canvas.restore()
            }
        }
    }

    private fun loadWatermarkBitmap(context: Context, watermark: WatermarkConfig): Bitmap? {
        if (watermark.type != WatermarkType.IMAGE || watermark.imageUri == null) return null
        return decodeScaledUriBitmap(context, watermark.imageUri, 800)
    }

    private fun decodeScaledUriBitmap(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        } catch (_: Exception) {
            null
        }
    }
}
