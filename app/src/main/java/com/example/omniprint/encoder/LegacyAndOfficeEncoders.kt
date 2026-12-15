package com.example.omniprint.encoder

import com.example.omniprint.conversion.PreparedDocument
import com.example.omniprint.model.DuplexMode
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PrintColorMode
import com.example.omniprint.model.PrintJobConfig
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * HP PCL XL / PCL 6 Binary Protocol Encoder (application/vnd.hp-PCLXL).
 * Used widely by HP LaserJet, Brother, Xerox, Ricoh, Kyocera, Lexmark, and Samsung office printers.
 */
class PclXlEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.PCL_XL
    override val mimeType: String = PrinterLanguage.PCL_XL.primaryMimeType
    override val priority: Int = 5

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val dpi = config.resolution.effectiveDpi.coerceIn(150, 600)
        val widthPx = config.paperSize.pixelWidth(dpi, config.orientation)
        val heightPx = config.paperSize.pixelHeight(dpi, config.orientation)
        val isColor = config.colorMode == PrintColorMode.COLOR && capabilities.supportsColor

        // PJL Envelope + PCL XL Binary Header (Little-Endian)
        val pjl = buildString {
            append("\u001B%-12345X@PJL JOB NAME=\"${document.displayName.take(40)}\"\r\n")
            if (config.copies > 1) append("@PJL SET COPIES=${config.copies}\r\n")
            when (config.duplexMode) {
                DuplexMode.NONE -> append("@PJL SET DUPLEX=OFF\r\n")
                DuplexMode.LONG_EDGE -> {
                    append("@PJL SET DUPLEX=ON\r\n")
                    append("@PJL SET BINDING=LONGEDGE\r\n")
                }
                DuplexMode.SHORT_EDGE -> {
                    append("@PJL SET DUPLEX=ON\r\n")
                    append("@PJL SET BINDING=SHORTEDGE\r\n")
                }
            }
            append("@PJL ENTER LANGUAGE=PCLXL\r\n")
            append(") HP-PCL XL;2;0;Comment OmniPrint Universal Engine\n")
        }
        output.write(pjl.toByteArray(StandardCharsets.US_ASCII))

        // BeginSession (UnitsPerMeasure=dpi, Measure=eInch(0), ErrorReport=eBackChAndErrPage(3))
        writeUInt16XY(output, dpi, dpi)
        writeAttrByte(output, 0x89) // UnitsPerMeasure
        writeUByte(output, 0)       // eInch
        writeAttrByte(output, 0x86) // Measure
        writeUByte(output, 3)       // ErrorReport
        writeAttrByte(output, 0x8F)
        output.write(0x41)          // BeginSession

        // OpenDataSource (SourceType=0 eDefault, DataOrg=0 eBinaryHighByteFirst / 1 eBinaryLowByteFirst)
        writeUByte(output, 0)
        writeAttrByte(output, 0x88) // SourceType
        writeUByte(output, 1)       // eBinaryLowByteFirst
        writeAttrByte(output, 0x82) // DataOrg
        output.write(0x48)          // OpenDataSource

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, config.colorMode)
            try {
                // BeginPage (Orientation, MediaSize, optionally DuplexPageMode)
                writeUByte(output, if (config.orientation == PageOrientation.LANDSCAPE) 1 else 0)
                writeAttrByte(output, 0x28) // Orientation
                writeUByte(output, config.paperSize.pclXlMediaSize)
                writeAttrByte(output, 0x25) // MediaSize
                if (config.duplexMode != DuplexMode.NONE) {
                    writeUByte(output, if (config.duplexMode == DuplexMode.SHORT_EDGE) 1 else 0)
                    writeAttrByte(output, 0x35) // DuplexPageMode
                }
                output.write(0x43) // BeginPage

                // SetColorSpace (eRGB=2 or eGray=1)
                writeUByte(output, if (isColor) 2 else 1)
                writeAttrByte(output, 0x03) // ColorSpace
                output.write(0x6A)          // SetColorSpace

                // SetCursor (0, 0)
                writeUInt16XY(output, 0, 0)
                writeAttrByte(output, 0x4C) // Point
                output.write(0x6B)          // SetCursor

                // BeginImage
                writeUByte(output, 1) // eDirectPixel
                writeAttrByte(output, 0x62) // ColorMapping
                writeUByte(output, 2) // e8Bit
                writeAttrByte(output, 0x61) // ColorDepth
                writeUInt16(output, bmp.width)
                writeAttrByte(output, 0x6C) // SourceWidth
                writeUInt16(output, bmp.height)
                writeAttrByte(output, 0x6B) // SourceHeight
                writeUInt16XY(output, bmp.width, bmp.height)
                writeAttrByte(output, 0x67) // DestinationSize
                output.write(0xB0) // BeginImage

                val bpp = if (isColor) 3 else 1
                val stripHeight = 32
                val rowArgb = IntArray(bmp.width)
                val rowBytes = ByteArray(bmp.width * bpp)
                val stripBuf = ByteArrayOutputStream(bmp.width * bpp * stripHeight)

                var y = 0
                while (y < bmp.height) {
                    if (isCancelled()) return
                    val h = minOf(stripHeight, bmp.height - y)
                    stripBuf.reset()
                    for (dy in 0 until h) {
                        bmp.getPixels(rowArgb, 0, bmp.width, 0, y + dy, bmp.width, 1)
                        RasterCompression.extractScanline(rowArgb, isColor, rowBytes)
                        stripBuf.write(rowBytes)
                    }
                    val rawStrip = stripBuf.toByteArray()

                    // ReadImage (StartLine, BlockHeight, CompressMode=0 NoCompression)
                    writeUInt16(output, y)
                    writeAttrByte(output, 0x6D) // StartLine
                    writeUInt16(output, h)
                    writeAttrByte(output, 0x63) // BlockHeight
                    writeUByte(output, 0)       // eNoCompression
                    writeAttrByte(output, 0x65) // CompressMode
                    output.write(0xB1)          // ReadImage
                    // Embedded data length (0xFA = dataLength uint32 LE)
                    output.write(0xFA)
                    writeInt32LE(output, rawStrip.size)
                    output.write(rawStrip)

                    y += h
                }

                output.write(0xB2) // EndImage
                output.write(0x44) // EndPage
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }

        output.write(0x49) // CloseDataSource
        output.write(0x42) // EndSession
        output.write("\u001B%-12345X@PJL EOJ\r\n\u001B%-12345X".toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun writeUByte(out: OutputStream, v: Int) {
        out.write(0xC0) // ubyte tag
        out.write(v and 0xFF)
    }

    private fun writeUInt16(out: OutputStream, v: Int) {
        out.write(0xC1) // uint16 tag
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }

    private fun writeUInt16XY(out: OutputStream, x: Int, y: Int) {
        out.write(0xD1) // uint16_xy tag
        out.write(x and 0xFF)
        out.write((x shr 8) and 0xFF)
        out.write(y and 0xFF)
        out.write((y shr 8) and 0xFF)
    }

    private fun writeAttrByte(out: OutputStream, attrId: Int) {
        out.write(0xF8) // attr_ubyte
        out.write(attrId and 0xFF)
    }

    private fun writeInt32LE(out: OutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
        out.write((v shr 16) and 0xFF)
        out.write((v shr 24) and 0xFF)
    }
}

/**
 * PostScript Level 2/3 Encoder (application/postscript).
 * Compatible with Xerox, Ricoh, Kyocera (KPDL), Brother (BR-Script), Canon, HP, and Lexmark PostScript printers.
 */
class PostScriptEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.POSTSCRIPT
    override val mimeType: String = PrinterLanguage.POSTSCRIPT.primaryMimeType
    override val priority: Int = 6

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
        val widthPt = if (config.orientation == PageOrientation.LANDSCAPE) {
            config.paperSize.heightPoints.toInt()
        } else {
            config.paperSize.widthPoints.toInt()
        }
        val heightPt = if (config.orientation == PageOrientation.LANDSCAPE) {
            config.paperSize.widthPoints.toInt()
        } else {
            config.paperSize.heightPoints.toInt()
        }
        val isColor = config.colorMode == PrintColorMode.COLOR && capabilities.supportsColor

        fun writeStr(s: String) = output.write(s.toByteArray(StandardCharsets.US_ASCII))

        writeStr("%!PS-Adobe-3.0\n")
        writeStr("%%Creator: OmniPrint Universal Engine\n")
        writeStr("%%Title: ${document.displayName.take(64)}\n")
        writeStr("%%Pages: ${selectedPages.size}\n")
        writeStr("%%LanguageLevel: 2\n")
        writeStr("%%EndComments\n")
        writeStr("%%BeginSetup\n")
        val duplexStr = when (config.duplexMode) {
            DuplexMode.NONE -> "/Duplex false"
            DuplexMode.LONG_EDGE -> "/Duplex true /Tumble false"
            DuplexMode.SHORT_EDGE -> "/Duplex true /Tumble true"
        }
        writeStr("<< /PageSize [$widthPt $heightPt] $duplexStr /NumCopies ${config.copies.coerceAtLeast(1)} >> setpagedevice\n")
        writeStr("%%EndSetup\n")

        val hexDigits = "0123456789ABCDEF".toCharArray()
        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, config.colorMode)
            try {
                writeStr("%%Page: ${pagePos + 1} ${pagePos + 1}\n")
                writeStr("gsave\n")
                writeStr("$widthPt $heightPt scale\n")
                if (isColor) {
                    writeStr("/picstr ${bmp.width * 3} string def\n")
                    writeStr("${bmp.width} ${bmp.height} 8 [${bmp.width} 0 0 -${bmp.height} 0 ${bmp.height}]\n")
                    writeStr("{ currentfile picstr readhexstring pop } false 3 colorimage\n")
                } else {
                    writeStr("/picstr ${bmp.width} string def\n")
                    writeStr("${bmp.width} ${bmp.height} 8 [${bmp.width} 0 0 -${bmp.height} 0 ${bmp.height}]\n")
                    writeStr("{ currentfile picstr readhexstring pop } image\n")
                }

                val rowArgb = IntArray(bmp.width)
                val bpp = if (isColor) 3 else 1
                val rowBytes = ByteArray(bmp.width * bpp)
                val hexBuf = ByteArray(rowBytes.size * 2 + 1)

                for (y in 0 until bmp.height) {
                    if (isCancelled()) return
                    bmp.getPixels(rowArgb, 0, bmp.width, 0, y, bmp.width, 1)
                    RasterCompression.extractScanline(rowArgb, isColor, rowBytes)
                    var outIdx = 0
                    for (b in rowBytes) {
                        val v = b.toInt() and 0xFF
                        hexBuf[outIdx++] = hexDigits[v ushr 4].code.toByte()
                        hexBuf[outIdx++] = hexDigits[v and 0x0F].code.toByte()
                    }
                    hexBuf[outIdx] = '\n'.code.toByte()
                    output.write(hexBuf, 0, outIdx + 1)
                }

                writeStr("grestore\nshowpage\n")
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }

        writeStr("%%Trailer\n%%EOF\n\u0004")
        output.flush()
    }
}

/**
 * HP PCL 5 / PCL 5e Monochrome Raster Encoder (application/vnd.hp-PCL).
 * Uses Floyd-Steinberg 1-bit halftoning + TIFF PackBits Method 2 compression (\u001B*b2M).
 */
class Pcl5Encoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.PCL_5
    override val mimeType: String = PrinterLanguage.PCL_5.primaryMimeType
    override val priority: Int = 7

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val dpi = when {
            config.resolution.effectiveDpi >= 600 -> 600
            config.resolution.effectiveDpi >= 300 -> 300
            else -> 150
        }
        val widthPx = config.paperSize.pixelWidth(dpi, config.orientation)
        val heightPx = config.paperSize.pixelHeight(dpi, config.orientation)

        fun writeAscii(s: String) = output.write(s.toByteArray(StandardCharsets.US_ASCII))

        // UEL + PJL + PCL 5 Reset
        writeAscii("\u001B%-12345X@PJL ENTER LANGUAGE=PCL\r\n")
        writeAscii("\u001BE") // Reset
        writeAscii("\u001B&l${config.paperSize.pcl5Code}A") // Page size
        writeAscii("\u001B&l${if (config.orientation == PageOrientation.LANDSCAPE) 1 else 0}O") // Orientation
        writeAscii("\u001B&l${config.copies.coerceIn(1, 99)}X") // Copies
        when (config.duplexMode) {
            DuplexMode.NONE -> writeAscii("\u001B&l0S")
            DuplexMode.LONG_EDGE -> writeAscii("\u001B&l1S")
            DuplexMode.SHORT_EDGE -> writeAscii("\u001B&l2S")
        }

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, PrintColorMode.MONOCHROME)
            try {
                writeAscii("\u001B*t${dpi}R") // Raster resolution
                writeAscii("\u001B*p0x0Y")    // Cursor top-left
                writeAscii("\u001B*r1A")      // Start raster graphics at current cursor
                writeAscii("\u001B*b2M")      // TIFF PackBits compression (Method 2)

                val rowBytesLen = (bmp.width + 7) / 8
                val rowArgb = IntArray(bmp.width)
                val rowBits = ByteArray(rowBytesLen)
                val compressed = ByteArrayOutputStream(rowBytesLen + 32)
                var currErr = FloatArray(bmp.width + 2)
                var nextErr = FloatArray(bmp.width + 2)

                for (y in 0 until bmp.height) {
                    if (isCancelled()) return
                    bmp.getPixels(rowArgb, 0, bmp.width, 0, y, bmp.width, 1)
                    rowBits.fill(0)
                    nextErr.fill(0f)

                    for (x in 0 until bmp.width) {
                        val argb = rowArgb[x]
                        val lum = (((argb shr 16) and 0xFF) * 0.299f +
                            ((argb shr 8) and 0xFF) * 0.587f +
                            (argb and 0xFF) * 0.114f) + currErr[x + 1]
                        val black = lum < 128f
                        val newVal = if (black) 0f else 255f
                        val err = lum - newVal

                        if (black) {
                            rowBits[x ushr 3] = (rowBits[x ushr 3].toInt() or (0x80 ushr (x and 7))).toByte()
                        }
                        currErr[x + 2] += err * (7f / 16f)
                        nextErr[x] += err * (3f / 16f)
                        nextErr[x + 1] += err * (5f / 16f)
                        nextErr[x + 2] += err * (1f / 16f)
                    }

                    val swap = currErr
                    currErr = nextErr
                    nextErr = swap

                    compressed.reset()
                    encodeTiffPackBits(rowBits, compressed)
                    val data = compressed.toByteArray()
                    writeAscii("\u001B*b${data.size}W")
                    output.write(data)
                }

                writeAscii("\u001B*rC") // End raster graphics
                writeAscii("\u000C")    // Form feed
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }

        writeAscii("\u001BE\u001B%-12345X")
        output.flush()
    }

    private fun encodeTiffPackBits(src: ByteArray, out: ByteArrayOutputStream) {
        var i = 0
        val n = src.size
        while (i < n) {
            var run = 1
            while (i + run < n && run < 128 && src[i] == src[i + run]) run++
            if (run >= 3) {
                out.write((257 - run) and 0xFF)
                out.write(src[i].toInt() and 0xFF)
                i += run
            } else {
                val start = i
                var lit = 0
                while (i < n && lit < 128) {
                    if (i + 2 < n && src[i] == src[i + 1] && src[i] == src[i + 2]) break
                    lit++
                    i++
                }
                if (lit > 0) {
                    out.write((lit - 1) and 0xFF)
                    out.write(src, start, lit)
                }
            }
        }
    }
}

/**
 * Epson ESC/P2 Raster Graphics Encoder (application/vnd.epson.escp).
 * Generates ESC/P2 graphics mode (\u001B(G), unit setup (\u001B(U), and uncompressed/RLE raster bands (\u001B.).
 */
class EscPEncoder : PrintEncoder {
    override val language: PrinterLanguage = PrinterLanguage.ESC_P
    override val mimeType: String = PrinterLanguage.ESC_P.primaryMimeType
    override val priority: Int = 8

    override fun encode(
        document: PreparedDocument,
        selectedPages: List<Int>,
        config: PrintJobConfig,
        capabilities: PrinterCapabilities,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) {
        val dpi = 360
        val widthPx = config.paperSize.pixelWidth(dpi, config.orientation)
        val heightPx = config.paperSize.pixelHeight(dpi, config.orientation)

        // ESC @ (Reset), ESC ( G 1 0 1 (Enter Graphics Mode), ESC ( U 1 0 10 (360 DPI unit = 3600/10)
        output.write(byteArrayOf(0x1B, '@'.code.toByte()))
        output.write(byteArrayOf(0x1B, '('.code.toByte(), 'G'.code.toByte(), 0x01, 0x00, 0x01))
        output.write(byteArrayOf(0x1B, '('.code.toByte(), 'U'.code.toByte(), 0x01, 0x00, 10))

        selectedPages.forEachIndexed { pagePos, pageIndex ->
            if (isCancelled()) return
            val bmp = document.renderPageBitmap(pageIndex, widthPx, heightPx, PrintColorMode.MONOCHROME)
            try {
                val rowBytesLen = (bmp.width + 7) / 8
                val rowArgb = IntArray(bmp.width)
                val rowBits = ByteArray(rowBytesLen)

                for (y in 0 until bmp.height) {
                    if (isCancelled()) return
                    bmp.getPixels(rowArgb, 0, bmp.width, 0, y, bmp.width, 1)
                    rowBits.fill(0)
                    for (x in 0 until bmp.width) {
                        val argb = rowArgb[x]
                        val lum = ((argb shr 16) and 0xFF) * 77 + ((argb shr 8) and 0xFF) * 150 + (argb and 0xFF) * 29
                        if ((lum shr 8) < 128) {
                            rowBits[x ushr 3] = (rowBits[x ushr 3].toInt() or (0x80 ushr (x and 7))).toByte()
                        }
                    }

                    // ESC . c v h m nL nH [data] (c=0 uncompressed, v=10 (360dpi), h=10 (360dpi), m=1 line)
                    output.write(
                        byteArrayOf(
                            0x1B, '.'.code.toByte(),
                            0x00, // uncompressed
                            10,   // vertical 360 DPI
                            10,   // horizontal 360 DPI
                            1,    // 1 raster line
                            (bmp.width and 0xFF).toByte(),
                            ((bmp.width shr 8) and 0xFF).toByte()
                        )
                    )
                    output.write(rowBits)
                    // Advance 1 vertical dot: ESC ( v 2 0 1 0
                    output.write(byteArrayOf(0x1B, '('.code.toByte(), 'v'.code.toByte(), 0x02, 0x00, 0x01, 0x00))
                }
                output.write(0x0C) // Form Feed
            } finally {
                bmp.recycle()
            }
            onProgress(((pagePos + 1).toFloat() / selectedPages.size.coerceAtLeast(1)).coerceIn(0f, 1f))
        }

        output.write(byteArrayOf(0x1B, '@'.code.toByte()))
        output.flush()
    }
}
