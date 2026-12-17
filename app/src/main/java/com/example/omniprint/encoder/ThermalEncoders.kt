package com.example.omniprint.encoder

import com.example.omniprint.conversion.PreparedDocument
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin 1-bit monochrome thermal packing helpers (JVM testable).
 */
internal object ThermalRasterCodec {

    fun ditherRowTo1BitMsb(
        pixelsArgb: IntArray,
        width: Int,
        rowOffset: Int,
        currErr: FloatArray,
        nextErr: FloatArray,
        destRowBytes: ByteArray
    ) {
        destRowBytes.fill(0)
        nextErr.fill(0f)
        for (x in 0 until width) {
            val argb = pixelsArgb[rowOffset + x]
            val lum = (((argb shr 16) and 0xFF) * 0.299f +
                ((argb shr 8) and 0xFF) * 0.587f +
                (argb and 0xFF) * 0.114f) + currErr[x + 1]
            val isBlack = lum < 128f
            val quantized = if (isBlack) 0f else 255f
            val err = lum - quantized
            if (isBlack) {
                destRowBytes[x ushr 3] = (destRowBytes[x ushr 3].toInt() or (0x80 ushr (x and 7))).toByte()
            }
            currErr[x + 2] += err * (7f / 16f)
            nextErr[x] += err * (3f / 16f)
            nextErr[x + 1] += err * (5f / 16f)
            nextErr[x + 2] += err * (1f / 16f)
        }
    }

    /**
     * Generates ESC/POS GS v 0 binary raster command for a 1-bit monochrome image.
     */
    fun buildEscPosRasterCommand(widthPx: Int, heightPx: Int, pixelsArgb: IntArray): ByteArray {
        val bytesPerRow = (widthPx + 7) / 8
        val out = ByteArray(8 + bytesPerRow * heightPx)
        out[0] = 0x1D // GS
        out[1] = 0x76 // 'v'
        out[2] = 0x30 // '0'
        out[3] = 0x00 // normal mode
        out[4] = (bytesPerRow and 0xFF).toByte()
        out[5] = ((bytesPerRow shr 8) and 0xFF).toByte()
        out[6] = (heightPx and 0xFF).toByte()
        out[7] = ((heightPx shr 8) and 0xFF).toByte()

        var currErr = FloatArray(widthPx + 2)
        var nextErr = FloatArray(widthPx + 2)
        val rowBytes = ByteArray(bytesPerRow)
        var cursor = 8
        for (y in 0 until heightPx) {
            ditherRowTo1BitMsb(pixelsArgb, widthPx, y * widthPx, currErr, nextErr, rowBytes)
            System.arraycopy(rowBytes, 0, out, cursor, bytesPerRow)
            cursor += bytesPerRow
            val swap = currErr
            currErr = nextErr
            nextErr = swap
        }
        return out
    }

    /**
     * Generates Zebra ZPL ^XA^GFA ASCII-hex graphic field command.
     */
    fun buildZplGfaCommand(widthPx: Int, heightPx: Int, pixelsArgb: IntArray, copies: Int = 1): String {
        val bytesPerRow = (widthPx + 7) / 8
        val totalBytes = bytesPerRow * heightPx
        val hexChars = "0123456789ABCDEF"
        val sb = StringBuilder(totalBytes * 2 + 64)
        sb.append("^XA^LH0,0^FO0,0^GFA,$totalBytes,$totalBytes,$bytesPerRow,")

        var currErr = FloatArray(widthPx + 2)
        var nextErr = FloatArray(widthPx + 2)
        val rowBytes = ByteArray(bytesPerRow)
        for (y in 0 until heightPx) {
            ditherRowTo1BitMsb(pixelsArgb, widthPx, y * widthPx, currErr, nextErr, rowBytes)
            for (b in rowBytes) {
                val v = b.toInt() and 0xFF
                sb.append(hexChars[v ushr 4])
                sb.append(hexChars[v and 0x0F])
            }
            val swap = currErr
            currErr = nextErr
            nextErr = swap
        }
        sb.append("^FS^PQ${copies.coerceIn(1, 999)}^XZ\r\n")
        return sb.toString()
    }
}

/**
 * Thermal Receipt / POS ESC/POS Encoder (application/vnd.escpos).
 * Works with Epson TM, Star Micronics, Bixolon, and generic Bluetooth/USB/TCP 9100 thermal printers.
 */
class EscPosEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.ESC_POS
    override val mimeType: String = PrinterLanguage.ESC_POS.primaryMimeType
    override val priority: Int = 9

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val paper = config.effectivePaperSize
        val targetWidthPx = if (paper.widthMils <= 2400) 384 else 576
        val aspect = paper.heightMils.toFloat() / paper.widthMils.toFloat().coerceAtLeast(1000f)
        val targetHeightPx = (targetWidthPx * aspect).toInt().coerceIn(256, 2400)

        // ESC @ (Reset printer)
        output.write(byteArrayOf(0x1B, 0x40))

        val copies = config.copies.coerceIn(1, capabilities.maxCopies.coerceAtLeast(1))
        for (copyIdx in 0 until copies) {
            selectedPages.forEachIndexed { pagePos, pageIndex ->
                if (isCancelled()) return
                val bmp = document.renderPageBitmap(pageIndex, targetWidthPx, targetHeightPx, PrintColorMode.MONOCHROME)
                try {
                    val pixels = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)

                    // Stream in 256-pixel bands to keep thermal printer buffers responsive
                    val bandHeight = 256
                    var y = 0
                    while (y < bmp.height) {
                        if (isCancelled()) return
                        val h = minOf(bandHeight, bmp.height - y)
                        val slice = IntArray(bmp.width * h)
                        System.arraycopy(pixels, y * bmp.width, slice, 0, slice.size)
                        val cmd = ThermalRasterCodec.buildEscPosRasterCommand(bmp.width, h, slice)
                        output.write(cmd)
                        y += h
                    }
                    // Feed 4 lines & partial cut: ESC d 4 + GS V 66 3
                    output.write(byteArrayOf(0x1B, 0x64, 0x04))
                } finally {
                    bmp.recycle()
                }
                val done = copyIdx * selectedPages.size + pagePos + 1
                val total = copies * selectedPages.size
                onProgress((done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f))
            }
            // Cut at end of copy
            output.write(byteArrayOf(0x1D, 0x56, 0x42, 0x03))
        }
        output.flush()
        onProgress(1f)
    }
}

/**
 * Zebra ZPL II Thermal Label Encoder (application/zpl).
 */
class ZplEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.ZPL
    override val mimeType: String = PrinterLanguage.ZPL.primaryMimeType
    override val priority: Int = 10

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val dpi = 203
        val paper = config.effectivePaperSize
        val widthPx = paper.pixelWidth(dpi, config.orientation).coerceIn(200, 1200)
        val heightPx = paper.pixelHeight(dpi, config.orientation).coerceIn(200, 1800)
        val copies = config.copies.coerceIn(1, capabilities.maxCopies.coerceAtLeast(1))

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, PrintColorMode.MONOCHROME)
            try {
                val pixels = IntArray(bmp.width * bmp.height)
                bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                val zpl = ThermalRasterCodec.buildZplGfaCommand(bmp.width, bmp.height, pixels, copies)
                output.write(zpl.toByteArray(StandardCharsets.US_ASCII))
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }
        output.flush()
        onProgress(1f)
    }
}
