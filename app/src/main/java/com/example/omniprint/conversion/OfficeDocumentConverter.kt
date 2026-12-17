package com.example.omniprint.conversion

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.example.omniprint.model.PageOrientation
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintError
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

data class OfficeParagraph(
    val text: String,
    val isHeading: Boolean = false,
    val isTableRow: Boolean = false
)

/**
 * Pure-Kotlin Office Open XML (.docx, .xlsx, .pptx) and Plaintext/CSV parser & PDF renderer.
 * Avoids bloated dependencies and safely rejects legacy binary OLE2 (.doc/.xls/.ppt) files
 * with an explicit actionable error message.
 */
object OfficeDocumentConverter {

    fun convertStreamToPdf(
        context: Context,
        inputStream: InputStream,
        extension: String,
        displayName: String,
        paperSize: PaperSizeSpec,
        orientation: PageOrientation
    ): File {
        val rawBytes = inputStream.readBytes()
        if (rawBytes.isEmpty()) {
            throw PrintError.DocumentReadError("Selected document '$displayName' is empty.")
        }

        // Detect legacy OLE2 Compound File Binary Format (D0 CF 11 E0 A1 B1 1A E1)
        if (rawBytes.size >= 8 &&
            rawBytes[0] == 0xD0.toByte() &&
            rawBytes[1] == 0xCF.toByte() &&
            rawBytes[2] == 0x11.toByte() &&
            rawBytes[3] == 0xE0.toByte()
        ) {
            throw PrintError.DocumentReadError(
                "Legacy binary '.${extension.lowercase()}' format is not supported on-device without a desktop filter. " +
                    "Please save or export the file as modern .docx / .xlsx / .pptx or PDF."
            )
        }

        val cleanExt = extension.trimStart('.').lowercase()
        val paragraphs = when (cleanExt) {
            "docx" -> parseDocxParagraphs(ByteArrayInputStream(rawBytes))
            "xlsx" -> parseXlsxParagraphs(ByteArrayInputStream(rawBytes))
            "pptx" -> parsePptxParagraphs(ByteArrayInputStream(rawBytes))
            "txt", "csv", "log", "md" -> parsePlainText(rawBytes, displayName, isCsv = cleanExt == "csv")
            "doc", "xls", "ppt" -> throw PrintError.DocumentReadError(
                "Legacy binary '.$cleanExt' is unsupported; please convert to .${cleanExt}x or PDF."
            )
            else -> throw PrintError.DocumentReadError("Unsupported office file extension '.$cleanExt'.")
        }

        if (paragraphs.isEmpty()) {
            throw PrintError.DocumentReadError("No printable text or table content was found inside '$displayName'.")
        }

        val tempFile = File.createTempFile("omniprint_office_", ".pdf", context.cacheDir)
        try {
            renderParagraphsToPdf(
                paragraphs = paragraphs,
                title = displayName,
                paperSize = paperSize,
                orientation = orientation,
                outFile = tempFile
            )
            return tempFile
        } catch (e: Exception) {
            tempFile.delete()
            throw PrintError.DocumentReadError(e.message ?: "Failed to render office document.")
        }
    }

    internal fun parseDocxParagraphs(input: InputStream): List<OfficeParagraph> {
        val entries = readZipXmlEntries(input, setOf("word/document.xml"))
        val docXml = entries["word/document.xml"]
            ?: throw PrintError.DocumentReadError("Invalid .docx archive (missing word/document.xml).")

        val doc = parseSecureXml(docXml)
        val result = mutableListOf<OfficeParagraph>()
        val body = findFirstChildLocalName(doc.documentElement, "body") ?: doc.documentElement

        var child = body.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val local = child.localName ?: child.nodeName.substringAfter(':')
                when (local) {
                    "p" -> {
                        val pStyle = findDescendantAttr(child as Element, "pStyle", "val")
                        val isHeading = pStyle?.contains("Heading", ignoreCase = true) == true ||
                            pStyle?.equals("Title", ignoreCase = true) == true
                        val text = collectDescendantText(child, "t").trim()
                        if (text.isNotEmpty()) {
                            result.add(OfficeParagraph(text = text, isHeading = isHeading))
                        }
                    }
                    "tbl" -> {
                        val rows = findChildElementsLocalName(child as Element, "tr")
                        for (tr in rows) {
                            val cells = findChildElementsLocalName(tr, "tc").map { tc ->
                                collectDescendantText(tc, "t").trim()
                            }
                            if (cells.any { it.isNotEmpty() }) {
                                result.add(OfficeParagraph(text = cells.joinToString("  |  "), isTableRow = true))
                            }
                        }
                    }
                }
            }
            child = child.nextSibling
        }
        return result
    }

    internal fun parseXlsxParagraphs(input: InputStream): List<OfficeParagraph> {
        val entries = readAllZipEntries(input)
        val sharedStringsXml = entries["xl/sharedStrings.xml"]
        val sharedStrings = if (sharedStringsXml != null) {
            val sDoc = parseSecureXml(sharedStringsXml)
            findChildElementsLocalName(sDoc.documentElement, "si").map { si ->
                collectDescendantText(si, "t")
            }
        } else {
            emptyList()
        }

        val sheetKeys = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sorted()

        if (sheetKeys.isEmpty()) {
            throw PrintError.DocumentReadError("Invalid .xlsx archive (no worksheets found).")
        }

        val result = mutableListOf<OfficeParagraph>()
        sheetKeys.forEachIndexed { idx, key ->
            val xml = entries[key] ?: return@forEachIndexed
            result.add(OfficeParagraph(text = "Sheet ${idx + 1}", isHeading = true))
            val doc = parseSecureXml(xml)
            val sheetData = findFirstChildLocalName(doc.documentElement, "sheetData") ?: return@forEachIndexed
            val rows = findChildElementsLocalName(sheetData, "row")
            for (row in rows) {
                val cells = findChildElementsLocalName(row, "c")
                val rowVals = cells.map { cell ->
                    val cellType = cell.getAttribute("t")
                    val vElem = findFirstChildLocalName(cell, "v")
                    val rawVal = vElem?.textContent ?: ""
                    when (cellType) {
                        "s" -> {
                            val sIdx = rawVal.toIntOrNull()
                            if (sIdx != null && sIdx in sharedStrings.indices) sharedStrings[sIdx] else ""
                        }
                        "inlineStr" -> collectDescendantText(cell, "t")
                        else -> rawVal
                    }.trim()
                }
                if (rowVals.any { it.isNotEmpty() }) {
                    result.add(OfficeParagraph(text = rowVals.joinToString("  |  "), isTableRow = true))
                }
            }
        }
        return result
    }

    internal fun parsePptxParagraphs(input: InputStream): List<OfficeParagraph> {
        val entries = readAllZipEntries(input)
        val slideKeys = entries.keys
            .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedWith(compareBy { key ->
                Regex("""slide(\d+)\.xml""").find(key)?.groupValues?.get(1)?.toIntOrNull() ?: 999
            })

        if (slideKeys.isEmpty()) {
            throw PrintError.DocumentReadError("Invalid .pptx archive (no slides found).")
        }

        val result = mutableListOf<OfficeParagraph>()
        slideKeys.forEachIndexed { idx, key ->
            val xml = entries[key] ?: return@forEachIndexed
            result.add(OfficeParagraph(text = "Slide ${idx + 1}", isHeading = true))
            val doc = parseSecureXml(xml)
            val pElements = collectElementsByLocalName(doc.documentElement, "p")
            for (p in pElements) {
                val text = collectDescendantText(p, "t").trim()
                if (text.isNotEmpty()) {
                    result.add(OfficeParagraph(text = text))
                }
            }
        }
        return result
    }

    private fun parsePlainText(rawBytes: ByteArray, title: String, isCsv: Boolean): List<OfficeParagraph> {
        val content = String(rawBytes, StandardCharsets.UTF_8)
        val lines = content.lines()
        val out = mutableListOf(OfficeParagraph(title, isHeading = true))
        lines.forEach { line ->
            if (isCsv && line.isNotBlank()) {
                out.add(OfficeParagraph(line.split(",").joinToString("  |  ") { it.trim().trim('"') }, isTableRow = true))
            } else {
                out.add(OfficeParagraph(line))
            }
        }
        return out
    }

    private fun renderParagraphsToPdf(
        paragraphs: List<OfficeParagraph>,
        title: String,
        paperSize: PaperSizeSpec,
        orientation: PageOrientation,
        outFile: File
    ) {
        val widthPt = if (orientation == PageOrientation.LANDSCAPE) paperSize.heightPoints.toInt() else paperSize.widthPoints.toInt()
        val heightPt = if (orientation == PageOrientation.LANDSCAPE) paperSize.widthPoints.toInt() else paperSize.heightPoints.toInt()
        val margin = 44f
        val maxLineW = (widthPt - margin * 2f).coerceAtLeast(100f)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = 10.5f
            typeface = Typeface.SANS_SERIF
        }
        val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            textSize = 9.2f
            typeface = Typeface.MONOSPACE
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(100, 116, 139)
            textSize = 8.5f
            typeface = Typeface.SANS_SERIF
        }

        val pdf = PdfDocument()
        var pageNum = 1
        var page = pdf.startPage(PdfDocument.PageInfo.Builder(widthPt, heightPt, pageNum).create())
        var canvas = page.canvas
        canvas.drawColor(Color.WHITE)

        var y = margin + 16f
        canvas.drawText(title.take(72), margin, y, titlePaint)
        y += 22f

        fun newPage() {
            canvas.drawText("Page $pageNum", widthPt - margin - 40f, heightPt - 20f, footerPaint)
            pdf.finishPage(page)
            pageNum++
            page = pdf.startPage(PdfDocument.PageInfo.Builder(widthPt, heightPt, pageNum).create())
            canvas = page.canvas
            canvas.drawColor(Color.WHITE)
            y = margin + 10f
        }

        for (para in paragraphs) {
            val paint = when {
                para.isHeading -> titlePaint
                para.isTableRow -> tablePaint
                else -> bodyPaint
            }
            val lineHeight = when {
                para.isHeading -> 19f
                para.isTableRow -> 13.5f
                else -> 14.5f
            }
            if (para.isHeading) y += 4f
            val wrapped = wrapText(para.text, paint, maxLineW)
            if (wrapped.isEmpty()) {
                y += lineHeight * 0.6f
                if (y > heightPt - margin - 18f) newPage()
                continue
            }
            for (line in wrapped) {
                if (y + lineHeight > heightPt - margin - 18f) {
                    newPage()
                }
                canvas.drawText(line, margin, y, paint)
                y += lineHeight
            }
            y += if (para.isHeading) 5f else 3f
        }

        canvas.drawText("Page $pageNum", widthPt - margin - 40f, heightPt - 20f, footerPaint)
        pdf.finishPage(page)
        FileOutputStream(outFile).use { pdf.writeTo(it) }
        pdf.close()
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isBlank()) return emptyList()
        val lines = mutableListOf<String>()
        val words = text.split(Regex("\\s+"))
        val current = StringBuilder()
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current.clear()
                current.append(candidate)
            } else {
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    current.clear()
                }
                if (paint.measureText(word) <= maxWidth) {
                    current.append(word)
                } else {
                    // Break long token
                    var start = 0
                    while (start < word.length) {
                        val count = paint.breakText(word, start, word.length, true, maxWidth, null)
                            .coerceAtLeast(1)
                        lines.add(word.substring(start, start + count))
                        start += count
                    }
                }
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines
    }

    private fun readZipXmlEntries(input: InputStream, targetNames: Set<String>): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory && entry.name in targetNames) {
                    out[entry.name] = zis.readBytes()
                }
                zis.closeEntry()
            }
        }
        return out
    }

    private fun readAllZipEntries(input: InputStream): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        var totalSize = 0L
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".xml", ignoreCase = true)) {
                    val bytes = zis.readBytes()
                    totalSize += bytes.size
                    if (totalSize > 32 * 1024 * 1024) {
                        throw PrintError.DocumentReadError("Office archive exceeds safe 32 MB XML memory budget.")
                    }
                    out[entry.name] = bytes
                }
                zis.closeEntry()
            }
        }
        return out
    }

    private fun parseSecureXml(xmlBytes: ByteArray): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
    }

    private fun findFirstChildLocalName(parent: Element, name: String): Element? {
        var child = parent.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val local = child.localName ?: child.nodeName.substringAfter(':')
                if (local == name) return child as Element
            }
            child = child.nextSibling
        }
        return null
    }

    private fun findChildElementsLocalName(parent: Element, name: String): List<Element> {
        val out = mutableListOf<Element>()
        var child = parent.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val local = child.localName ?: child.nodeName.substringAfter(':')
                if (local == name) out.add(child as Element)
            }
            child = child.nextSibling
        }
        return out
    }

    private fun collectElementsByLocalName(root: Element, name: String): List<Element> {
        val out = mutableListOf<Element>()
        fun walk(el: Element) {
            val local = el.localName ?: el.nodeName.substringAfter(':')
            if (local == name) out.add(el)
            var child = el.firstChild
            while (child != null) {
                if (child.nodeType == Node.ELEMENT_NODE) walk(child as Element)
                child = child.nextSibling
            }
        }
        walk(root)
        return out
    }

    private fun collectDescendantText(root: Element, targetLocalName: String): String {
        val sb = StringBuilder()
        fun walk(node: Node) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val local = el.localName ?: el.nodeName.substringAfter(':')
                when (local) {
                    targetLocalName -> sb.append(el.textContent)
                    "tab" -> sb.append("\t")
                    "br" -> sb.append("\n")
                    else -> {
                        var c = el.firstChild
                        while (c != null) {
                            walk(c)
                            c = c.nextSibling
                        }
                    }
                }
            }
        }
        walk(root)
        return sb.toString()
    }

    private fun findDescendantAttr(root: Element, localName: String, attrLocalName: String): String? {
        val matches = collectElementsByLocalName(root, localName)
        for (m in matches) {
            val attrs = m.attributes
            for (i in 0 until attrs.length) {
                val a = attrs.item(i)
                val aLocal = a.localName ?: a.nodeName.substringAfter(':')
                if (aLocal == attrLocalName) return a.nodeValue
            }
        }
        return null
    }
}
