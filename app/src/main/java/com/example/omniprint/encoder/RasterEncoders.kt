package com.example.omniprint.encoder

import android.graphics.Bitmap
import com.example.omniprint.conversion.PreparedDocument
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Shared PWG / Apple URF PackBits-style scanline RLE compression utility.
 * Format:
 *  - Repeat count byte (0..127) followed by 1 pixel tuple (repeated count+1 times)
 *  - Literal count byte (128..255) representing (257 - byte) literal pixel tuples
 */
internal object RasterCompression {
    fun encodePackBitsPixels(
        pixelRow: ByteArray,
        bytesPerPixel: Int,
        out: OutputStream
    ) {
        val pixelCount = pixelRow.size / bytesPerPixel
        var i = 0
        while (i < pixelCount) {
            // Check for run of identical pixels
            var runLen = 1
            while (i + runLen < pixelCount && runLen < 128 &&
                pixelsEqual(pixelRow, i * bytesPerPixel, (i + runLen) * bytesPerPixel, bytesPerPixel)
            ) {
                runLen++
            }
            if (runLen >= 2) {
                out.write(runLen - 1)
                out.write(pixelRow, i * bytesPerPixel, bytesPerPixel)
                i += runLen
            } else {
                val literalStart = i
                var litLen = 1
                i++
                while (i < pixelCount && litLen < 128) {
                    if (i + 1 < pixelCount &&
                        pixelsEqual(pixelRow, i * bytesPerPixel, (i + 1) * bytesPerPixel, bytesPerPixel)
                    ) {
                        break
                    }
                    litLen++
                    i++
                }
                // 257 - litLen encodes literal count in PWG/URF PackBits
                out.write(257 - litLen)
                out.write(pixelRow, literalStart * bytesPerPixel, litLen * bytesPerPixel)
            }
        }
    }

    private fun pixelsEqual(buf: ByteArray, a: Int, b: Int, len: Int): Boolean {
        for (k in 0 until len) {
            if (buf[a + k] != buf[b + k]) return false
        }
        return true
    }

    fun extractScanline(
        rowArgb: IntArray,
        isColor: Boolean,
        dest: ByteArray
    ) {
        if (isColor) {
            var p = 0
            for (argb in rowArgb) {
                dest[p++] = ((argb shr 16) and 0xFF).toByte()
                dest[p++] = ((argb shr 8) and 0xFF).toByte()
                dest[p++] = (argb and 0xFF).toByte()
            }
        } else {
            for (i in rowArgb.indices) {
                val argb = rowArgb[i]
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                dest[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
            }
        }
    }
}

/**
 * PWG 5102.4 PWG Raster Encoder (image/pwg-raster) — Core IPP Everywhere & Mopria format.
 * Produces big-endian 'RaS2' sync word + 1796-byte page headers + PackBits compressed scanlines.
 */
class PwgRasterEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.PWG_RASTER
    override val mimeType: String = PrinterLanguage.PWG_RASTER.primaryMimeType
    override val priority: Int = 2

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        // 4-byte Big-Endian PWG Raster Sync Word "RaS2"
        output.write(byteArrayOf('R'.code.toByte(), 'a'.code.toByte(), 'S'.code.toByte(), '2'.code.toByte()))

        val dpi = config.resolution.effectiveDpi.coerceIn(150, 600)
        val widthPx = config.paperSize.pixelWidth(dpi, config.orientation)
        val heightPx = config.paperSize.pixelHeight(dpi, config.orientation)
        val isColor = config.colorMode == PrintColorMode.COLOR && capabilities.supportsColor
        val bpp = if (isColor) 3 else 1

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, config.colorMode)
            try {
                val header = buildPwgPageHeader(
                    widthPx = bmp.width,
                    heightPx = bmp.height,
                    dpi = dpi,
                    isColor = isColor,
                    duplexMode = config.duplexMode,
                    copies = config.copies.coerceAtLeast(1),
                    pageWidthPt = config.paperSize.widthPoints.toInt(),
                    pageHeightPt = config.paperSize.heightPoints.toInt()
                )
                output.write(header)

                val rowArgb = IntArray(bmp.width)
                var prevRow: ByteArray? = null
                var currRow = ByteArray(bmp.width * bpp)
                var repeatCount = 0

                fun flushPrevRow() {
                    val row = prevRow ?: return
                    output.write(repeatCount) // repeat line count (0 = 1 line)
                    RasterCompression.encodePackBitsPixels(row, bpp, output)
                }

                for (y in 0 until bmp.height) {
                    if (isCancelled()) return
                    bmp.getPixels(rowArgb, 0, bmp.width, 0, y, bmp.width, 1)
                    RasterCompression.extractScanline(rowArgb, isColor, currRow)
                    if (prevRow != null && currRow.contentEquals(prevRow) && repeatCount < 255) {
                        repeatCount++
                    } else {
                        flushPrevRow()
                        prevRow = currRow.copyOf()
                        repeatCount = 0
                    }
                }
                flushPrevRow()
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }
        output.flush()
    }

    internal fun buildPwgPageHeader(
        widthPx: Int,
        heightPx: Int,
        dpi: Int,
        isColor: Boolean,
        duplexMode: DuplexMode,
        copies: Int,
        pageWidthPt: Int,
        pageHeightPt: Int
    ): ByteArray {
        val header = ByteArray(1796)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)

        // Offset 0: PwgRaster magic string
        val magic = "PwgRaster".toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(magic, 0, header, 0, magic.size)

        // Offset 272: Duplex (uint32)
        buf.putInt(272, if (duplexMode != DuplexMode.NONE) 1 else 0)
        // Offset 276: HWResolution[2] (crossFeed, feed DPI)
        buf.putInt(276, dpi)
        buf.putInt(280, dpi)
        // Offset 320: NumCopies
        buf.putInt(320, copies)
        // Offset 352: PageSize[2] in points
        buf.putInt(352, pageWidthPt)
        buf.putInt(356, pageHeightPt)
        // Offset 368: Tumble (1 for short-edge duplex)
        buf.putInt(368, if (duplexMode == DuplexMode.SHORT_EDGE) 1 else 0)
        // Offset 372: Width in pixels
        buf.putInt(372, widthPx)
        // Offset 376: Height in pixels
        buf.putInt(376, heightPx)
        // Offset 384: BitsPerColor (8)
        buf.putInt(384, 8)
        // Offset 388: BitsPerPixel (24 for sRGB, 8 for sGray)
        val bppBits = if (isColor) 24 else 8
        buf.putInt(388, bppBits)
        // Offset 392: BytesPerLine
        buf.putInt(392, widthPx * (bppBits / 8))
        // Offset 396: ColorOrder (0 = chunky)
        buf.putInt(396, 0)
        // Offset 400: ColorSpace (19 = sRGB, 18 = sGray per PWG 5102.4)
        buf.putInt(400, if (isColor) 19 else 18)
        // Offset 420: NumColors (3 for sRGB, 1 for sGray)
        buf.putInt(420, if (isColor) 3 else 1)

        return header
    }
}

/**
 * Apple Universal Raster Format (image/urf) — Used by AirPrint & Mopria-certified printers.
 * Header: "UNIRAST\0" + uint32 pageCount, followed by 32-byte per-page header + PackBits RLE lines.
 */
class AppleUrfEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.APPLE_URF
    override val mimeType: String = PrinterLanguage.APPLE_URF.primaryMimeType
    override val priority: Int = 3

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val dataOut = DataOutputStream(output)
        // 8-byte URF file header + 4-byte page count
        dataOut.write("UNIRAST\u0000".toByteArray(StandardCharsets.US_ASCII))
        dataOut.writeInt(selectedPages.size)

        val dpi = config.resolution.effectiveDpi.coerceIn(150, 600)
        val widthPx = config.paperSize.pixelWidth(dpi, config.orientation)
        val heightPx = config.paperSize.pixelHeight(dpi, config.orientation)
        val isColor = config.colorMode == PrintColorMode.COLOR && capabilities.supportsColor
        val bpp = if (isColor) 3 else 1

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, config.colorMode)
            try {
                // 32-byte URF page header
                dataOut.writeByte(if (isColor) 24 else 8) // bits per pixel
                dataOut.writeByte(if (isColor) 1 else 0)  // colorspace: 1=sRGB, 0=sGray
                dataOut.writeByte(
                    when (config.duplexMode) {
                        DuplexMode.NONE -> 1
                        DuplexMode.LONG_EDGE -> 2
                        DuplexMode.SHORT_EDGE -> 3
                    }
                )
                dataOut.writeByte(config.quality.ippValue) // print quality
                dataOut.writeInt(0) // unknown/media type
                dataOut.writeInt(0) // input slot / output bin
                dataOut.writeInt(bmp.width)
                dataOut.writeInt(bmp.height)
                dataOut.writeInt(dpi)
                dataOut.writeInt(0) // reserved
                dataOut.writeInt(0) // reserved

                val rowArgb = IntArray(bmp.width)
                var prevRow: ByteArray? = null
                val currRow = ByteArray(bmp.width * bpp)
                var repeatCount = 0

                fun flushLine() {
                    val row = prevRow ?: return
                    dataOut.writeByte(repeatCount)
                    RasterCompression.encodePackBitsPixels(row, bpp, dataOut)
                }

                for (y in 0 until bmp.height) {
                    if (isCancelled()) return
                    bmp.getPixels(rowArgb, 0, bmp.width, 0, y, bmp.width, 1)
                    RasterCompression.extractScanline(rowArgb, isColor, currRow)
                    if (prevRow != null && currRow.contentEquals(prevRow) && repeatCount < 255) {
                        repeatCount++
                    } else {
                        flushLine()
                        prevRow = currRow.copyOf()
                        repeatCount = 0
                    }
                }
                flushLine()
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }
        dataOut.flush()
    }
}

/**
 * Wi-Fi Direct / Mopria PCLm Encoder (application/PCLm).
 * Generates a compliant stripped-JPEG PDF-1.7 PCLm 1.0 stream with exact MediaBox, XObject strips,
 * and cross-reference table.
 */
class PclmEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.PCLM
    override val mimeType: String = PrinterLanguage.PCLM.primaryMimeType
    override val priority: Int = 4

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val dpi = config.resolution.effectiveDpi.coerceIn(150, 300)
        val widthPx = config.paperSize.pixelWidth(dpi, config.orientation)
        val heightPx = config.paperSize.pixelHeight(dpi, config.orientation)
        val widthPt = (widthPx * 72.0 / dpi).toInt()
        val heightPt = (heightPx * 72.0 / dpi).toInt()
        val stripHeightPx = 128

        val byteOut = CountingOutputStream(output)
        val offsets = mutableMapOf<Int, Long>()

        fun writeAscii(text: String) {
            byteOut.write(text.toByteArray(StandardCharsets.US_ASCII))
        }

        writeAscii("%PDF-1.7\n%PCLm 1.0\n")

        // Object 1 = Catalog, Object 2 = Pages
        var nextObjId = 3
        val pageObjectIds = mutableListOf<Int>()

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, config.colorMode)
            try {
                val stripObjIds = mutableListOf<Int>()
                val contentCmds = StringBuilder()
                contentCmds.append("${72.0 / dpi} 0 0 ${72.0 / dpi} 0 0 cm\n")

                var y = 0
                var stripIndex = 0
                while (y < bmp.height) {
                    if (isCancelled()) return
                    val h = minOf(stripHeightPx, bmp.height - y)
                    val stripBmp = Bitmap.createBitmap(bmp, 0, y, bmp.width, h)
                    val jpegBytes = ByteArrayOutputStream().use { jOut ->
                        stripBmp.compress(Bitmap.CompressFormat.JPEG, 92, jOut)
                        jOut.toByteArray()
                    }
                    stripBmp.recycle()

                    val imgObjId = nextObjId++
                    stripObjIds.add(imgObjId)
                    offsets[imgObjId] = byteOut.count
                    writeAscii(
                        "$imgObjId 0 obj\n" +
                            "<< /Type /XObject /Subtype /Image /Width ${bmp.width} /Height $h " +
                            "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpegBytes.size} >>\n" +
                            "stream\n"
                    )
                    byteOut.write(jpegBytes)
                    writeAscii("\nendstream\nendobj\n")

                    val pdfY = bmp.height - y - h
                    contentCmds.append("q ${bmp.width} 0 0 $h 0 $pdfY cm /Im$stripIndex Do Q\n")
                    y += h
                    stripIndex++
                }

                val contentBytes = contentCmds.toString().toByteArray(StandardCharsets.US_ASCII)
                val contentObjId = nextObjId++
                offsets[contentObjId] = byteOut.count
                writeAscii("$contentObjId 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
                byteOut.write(contentBytes)
                writeAscii("\nendstream\nendobj\n")

                val pageObjId = nextObjId++
                pageObjectIds.add(pageObjId)
                val xObjRefs = stripObjIds.mapIndexed { idx, id -> "/Im$idx $id 0 R" }.joinToString(" ")
                offsets[pageObjId] = byteOut.count
                writeAscii(
                    "$pageObjId 0 obj\n" +
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $widthPt $heightPt] " +
                        "/Resources << /XObject << $xObjRefs >> >> /Contents $contentObjId 0 R >>\nendobj\n"
                )
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 0.95f))
        }

        // Write Pages object (2) and Catalog object (1)
        offsets[2] = byteOut.count
        val kids = pageObjectIds.joinToString(" ") { "$it 0 R" }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [ $kids ] /Count ${pageObjectIds.size} >>\nendobj\n")

        offsets[1] = byteOut.count
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        // Cross-reference table
        val xrefPos = byteOut.count
        writeAscii("xref\n0 $nextObjId\n0000000000 65535 f \n")
        for (id in 1 until nextObjId) {
            val pos = offsets[id] ?: 0L
            writeAscii("${pos.toString().padStart(10, '0')} 00000 n \n")
        }
        writeAscii("trailer\n<< /Size $nextObjId /Root 1 0 R >>\nstartxref\n$xrefPos\n%%EOF\n")
        byteOut.flush()
        onProgress(1f)
    }

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() = delegate.flush()
    }
}
