package com.example.omniprint.ipp

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * RFC 8010 / RFC 8011 Binary IPP (1.1 & 2.0) Protocol Encoder and Decoder.
 */
object IppTags {
    // Delimiter Tags
    const val OPERATION_ATTRIBUTES: Int = 0x01
    const val JOB_ATTRIBUTES: Int = 0x02
    const val END_OF_ATTRIBUTES: Int = 0x03
    const val PRINTER_ATTRIBUTES: Int = 0x04
    const val UNSUPPORTED_ATTRIBUTES: Int = 0x05

    // Out-of-Band Value Tags
    const val UNSUPPORTED: Int = 0x10
    const val UNKNOWN: Int = 0x12
    const val NO_VALUE: Int = 0x13

    // Integer Value Tags
    const val INTEGER: Int = 0x21
    const val BOOLEAN: Int = 0x22
    const val ENUM: Int = 0x23

    // Octet String Value Tags
    const val OCTET_STRING: Int = 0x30
    const val DATE_TIME: Int = 0x31
    const val RESOLUTION: Int = 0x32
    const val RANGE_OF_INTEGER: Int = 0x33
    const val BEG_COLLECTION: Int = 0x34
    const val TEXT_WITH_LANGUAGE: Int = 0x35
    const val NAME_WITH_LANGUAGE: Int = 0x36
    const val END_COLLECTION: Int = 0x37

    // Character String Value Tags
    const val TEXT_WITHOUT_LANGUAGE: Int = 0x41
    const val NAME_WITHOUT_LANGUAGE: Int = 0x42
    const val KEYWORD: Int = 0x44
    const val URI: Int = 0x45
    const val URI_SCHEME: Int = 0x46
    const val CHARSET: Int = 0x47
    const val NATURAL_LANGUAGE: Int = 0x48
    const val MIME_MEDIA_TYPE: Int = 0x49
    const val MEMBER_ATTR_NAME: Int = 0x4A
}

object IppOperation {
    const val PRINT_JOB: Int = 0x0002
    const val VALIDATE_JOB: Int = 0x0004
    const val CREATE_JOB: Int = 0x0005
    const val SEND_DOCUMENT: Int = 0x0006
    const val CANCEL_JOB: Int = 0x0008
    const val GET_JOB_ATTRIBUTES: Int = 0x0009
    const val GET_JOBS: Int = 0x000A
    const val GET_PRINTER_ATTRIBUTES: Int = 0x000B
    const val HOLD_JOB: Int = 0x000C
    const val RELEASE_JOB: Int = 0x000D
}

object IppStatusCode {
    const val SUCCESSFUL_OK: Int = 0x0000
    const val SUCCESSFUL_OK_IGNORED_OR_SUBSTITUTED: Int = 0x0001
    const val SUCCESSFUL_OK_CONFLICTING_ATTRIBUTES: Int = 0x0002

    fun isSuccess(code: Int): Boolean = code in 0x0000..0x00FF

    fun describe(code: Int): String = when (code) {
        0x0000 -> "successful-ok"
        0x0001 -> "successful-ok-ignored-or-substituted-attributes"
        0x0002 -> "successful-ok-conflicting-attributes"
        0x0400 -> "client-error-bad-request"
        0x0401 -> "client-error-forbidden"
        0x0402 -> "client-error-not-authenticated"
        0x0403 -> "client-error-not-authorized"
        0x0404 -> "client-error-not-possible"
        0x0405 -> "client-error-timeout"
        0x0406 -> "client-error-not-found"
        0x040A -> "client-error-document-format-not-supported"
        0x040B -> "client-error-attributes-or-values-not-supported"
        0x040E -> "client-error-charset-not-supported"
        0x0500 -> "server-error-internal-error"
        0x0501 -> "server-error-operation-not-supported"
        0x0502 -> "server-error-service-unavailable"
        0x0503 -> "server-error-version-not-supported"
        0x0504 -> "server-error-device-error"
        0x0505 -> "server-error-temporary-error"
        0x0506 -> "server-error-not-accepting-jobs"
        0x0507 -> "server-error-busy"
        else -> "ipp-status-0x${code.toString(16).padStart(4, '0')}"
    }
}

sealed class IppValue {
    data class Text(val value: String) : IppValue()
    data class IntVal(val value: Int) : IppValue()
    data class BoolVal(val value: Boolean) : IppValue()
    data class Resolution(val crossFeed: Int, val feed: Int, val units: Int) : IppValue() {
        val horizontalDpi: Int get() = if (units == 4) (crossFeed * 2.54).toInt() else crossFeed
        val verticalDpi: Int get() = if (units == 4) (feed * 2.54).toInt() else feed
    }
    data class IntRange(val lower: Int, val upper: Int) : IppValue()
    data class RawBytes(val bytes: ByteArray) : IppValue() {
        override fun equals(other: Any?): Boolean =
            other is RawBytes && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }
}

data class IppAttribute(
    val tag: Int,
    val name: String,
    val values: List<IppValue>
) {
    fun firstText(): String? = (values.firstOrNull() as? IppValue.Text)?.value
    fun allTexts(): List<String> = values.mapNotNull { (it as? IppValue.Text)?.value }
    fun firstInt(): Int? = (values.firstOrNull() as? IppValue.IntVal)?.value
    fun allInts(): List<Int> = values.mapNotNull { (it as? IppValue.IntVal)?.value }
    fun firstBool(): Boolean? = (values.firstOrNull() as? IppValue.BoolVal)?.value
    fun allResolutions(): List<IppValue.Resolution> = values.filterIsInstance<IppValue.Resolution>()
    fun firstRange(): IppValue.IntRange? = values.firstOrNull() as? IppValue.IntRange
}

data class IppResponse(
    val versionMajor: Int,
    val versionMinor: Int,
    val statusCode: Int,
    val requestId: Int,
    val operationAttributes: Map<String, IppAttribute>,
    val printerAttributes: Map<String, IppAttribute>,
    val jobAttributes: Map<String, IppAttribute>,
    val unsupportedAttributes: Map<String, IppAttribute>
) {
    val isSuccess: Boolean get() = IppStatusCode.isSuccess(statusCode)
    val statusDescription: String get() = IppStatusCode.describe(statusCode)

    fun printerAttr(name: String): IppAttribute? = printerAttributes[name]
    fun jobAttr(name: String): IppAttribute? = jobAttributes[name]
    fun opAttr(name: String): IppAttribute? = operationAttributes[name]
}

class IppRequestBuilder(
    private val operationId: Int,
    private val requestId: Int = 1,
    private val versionMajor: Int = 2,
    private val versionMinor: Int = 0
) {
    private val buffer = ByteArrayOutputStream()
    private val out = DataOutputStream(buffer)
    private var currentGroup: Int = -1

    init {
        out.writeByte(versionMajor)
        out.writeByte(versionMinor)
        out.writeShort(operationId)
        out.writeInt(requestId)
    }

    fun beginGroup(groupTag: Int): IppRequestBuilder {
        currentGroup = groupTag
        out.writeByte(groupTag)
        return this
    }

    fun addStringAttr(valueTag: Int, name: String, value: String): IppRequestBuilder {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        val valBytes = value.toByteArray(StandardCharsets.UTF_8)
        out.writeByte(valueTag)
        out.writeShort(nameBytes.size)
        out.write(nameBytes)
        out.writeShort(valBytes.size)
        out.write(valBytes)
        return this
    }

    fun addMultiStringAttr(valueTag: Int, name: String, values: List<String>): IppRequestBuilder {
        values.forEachIndexed { index, value ->
            val attrName = if (index == 0) name else ""
            addStringAttr(valueTag, attrName, value)
        }
        return this
    }

    fun addIntAttr(valueTag: Int, name: String, value: Int): IppRequestBuilder {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        out.writeByte(valueTag)
        out.writeShort(nameBytes.size)
        out.write(nameBytes)
        out.writeShort(4)
        out.writeInt(value)
        return this
    }

    fun addBoolAttr(name: String, value: Boolean): IppRequestBuilder {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        out.writeByte(IppTags.BOOLEAN)
        out.writeShort(nameBytes.size)
        out.write(nameBytes)
        out.writeShort(1)
        out.writeByte(if (value) 1 else 0)
        return this
    }

    fun addResolutionAttr(name: String, crossFeedDpi: Int, feedDpi: Int): IppRequestBuilder {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        out.writeByte(IppTags.RESOLUTION)
        out.writeShort(nameBytes.size)
        out.write(nameBytes)
        out.writeShort(9)
        out.writeInt(crossFeedDpi)
        out.writeInt(feedDpi)
        out.writeByte(3)
        return this
    }

    fun build(): ByteArray {
        out.writeByte(IppTags.END_OF_ATTRIBUTES)
        out.flush()
        return buffer.toByteArray()
    }
}

object IppCodec {

    fun buildGetPrinterAttributesRequest(
        printerUri: String,
        versionMajor: Int = 2,
        versionMinor: Int = 0,
        requestId: Int = 1
    ): ByteArray {
        return IppRequestBuilder(
            operationId = IppOperation.GET_PRINTER_ATTRIBUTES,
            requestId = requestId,
            versionMajor = versionMajor,
            versionMinor = versionMinor
        )
            .beginGroup(IppTags.OPERATION_ATTRIBUTES)
            .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
            .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
            .addStringAttr(IppTags.URI, "printer-uri", printerUri)
            .addStringAttr(IppTags.NAME_WITHOUT_LANGUAGE, "requesting-user-name", "omniprint")
            .addMultiStringAttr(
                IppTags.KEYWORD,
                "requested-attributes",
                listOf(
                    "printer-name",
                    "printer-make-and-model",
                    "printer-info",
                    "printer-state",
                    "printer-state-reasons",
                    "printer-device-id",
                    "document-format-supported",
                    "document-format-default",
                    "media-supported",
                    "media-default",
                    "media-source-supported",
                    "media-type-supported",
                    "media-bottom-margin-supported",
                    "media-top-margin-supported",
                    "media-left-margin-supported",
                    "media-right-margin-supported",
                    "print-scaling-supported",
                    "printer-resolution-supported",
                    "printer-resolution-default",
                    "color-supported",
                    "print-color-mode-supported",
                    "sides-supported",
                    "copies-supported",
                    "print-quality-supported",
                    "urf-supported",
                    "pwg-raster-document-type-supported",
                    "pwg-raster-document-resolution-supported",
                    "pclm-source-resolution-supported",
                    "mopria-certified",
                    "marker-names",
                    "marker-levels",
                    "marker-low-levels",
                    "marker-high-levels",
                    "marker-colors",
                    "marker-types"
                )
            )
            .build()
    }

    fun buildPrintJobHeader(
        printerUri: String,
        jobName: String,
        documentFormat: String,
        copies: Int?,
        mediaKeyword: String?,
        sidesKeyword: String?,
        colorModeKeyword: String?,
        printQuality: Int?,
        resolutionDpi: Pair<Int, Int>?,
        orientationRequested: Int?,
        mediaSource: String? = null,
        mediaType: String? = null,
        printScaling: String? = null,
        versionMajor: Int = 2,
        versionMinor: Int = 0,
        requestId: Int = 2
    ): ByteArray {
        val builder = IppRequestBuilder(
            operationId = IppOperation.PRINT_JOB,
            requestId = requestId,
            versionMajor = versionMajor,
            versionMinor = versionMinor
        )
            .beginGroup(IppTags.OPERATION_ATTRIBUTES)
            .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
            .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
            .addStringAttr(IppTags.URI, "printer-uri", printerUri)
            .addStringAttr(IppTags.NAME_WITHOUT_LANGUAGE, "requesting-user-name", "omniprint")
            .addStringAttr(IppTags.NAME_WITHOUT_LANGUAGE, "job-name", jobName.take(127))
            .addStringAttr(IppTags.MIME_MEDIA_TYPE, "document-format", documentFormat)

        val hasJobAttrs = copies != null || mediaKeyword != null || sidesKeyword != null ||
            colorModeKeyword != null || printQuality != null || resolutionDpi != null ||
            orientationRequested != null || !mediaSource.isNullOrBlank() ||
            !mediaType.isNullOrBlank() || !printScaling.isNullOrBlank()

        if (hasJobAttrs) {
            builder.beginGroup(IppTags.JOB_ATTRIBUTES)
            if (copies != null && copies > 1) {
                builder.addIntAttr(IppTags.INTEGER, "copies", copies)
            }
            if (!mediaKeyword.isNullOrBlank()) {
                builder.addStringAttr(IppTags.KEYWORD, "media", mediaKeyword)
            }
            if (!mediaSource.isNullOrBlank()) {
                builder.addStringAttr(IppTags.KEYWORD, "media-source", mediaSource)
            }
            if (!mediaType.isNullOrBlank()) {
                builder.addStringAttr(IppTags.KEYWORD, "media-type", mediaType)
            }
            if (!sidesKeyword.isNullOrBlank()) {
                builder.addStringAttr(IppTags.KEYWORD, "sides", sidesKeyword)
            }
            if (!colorModeKeyword.isNullOrBlank()) {
                builder.addStringAttr(IppTags.KEYWORD, "print-color-mode", colorModeKeyword)
            }
            if (printQuality != null) {
                builder.addIntAttr(IppTags.ENUM, "print-quality", printQuality)
            }
            if (resolutionDpi != null) {
                builder.addResolutionAttr("printer-resolution", resolutionDpi.first, resolutionDpi.second)
            }
            if (orientationRequested != null) {
                builder.addIntAttr(IppTags.ENUM, "orientation-requested", orientationRequested)
            }
            if (!printScaling.isNullOrBlank()) {
                builder.addStringAttr(IppTags.KEYWORD, "print-scaling", printScaling)
            }
        }
        return builder.build()
    }

    fun buildGetJobAttributesRequest(
        printerUri: String,
        jobId: Int,
        versionMajor: Int = 2,
        versionMinor: Int = 0,
        requestId: Int = 4
    ): ByteArray {
        return IppRequestBuilder(
            operationId = IppOperation.GET_JOB_ATTRIBUTES,
            requestId = requestId,
            versionMajor = versionMajor,
            versionMinor = versionMinor
        )
            .beginGroup(IppTags.OPERATION_ATTRIBUTES)
            .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
            .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
            .addStringAttr(IppTags.URI, "printer-uri", printerUri)
            .addIntAttr(IppTags.INTEGER, "job-id", jobId)
            .addStringAttr(IppTags.NAME_WITHOUT_LANGUAGE, "requesting-user-name", "omniprint")
            .addMultiStringAttr(
                IppTags.KEYWORD,
                "requested-attributes",
                listOf("job-id", "job-state", "job-state-reasons", "job-impressions-completed")
            )
            .build()
    }

    fun buildCancelJobRequest(
        printerUri: String,
        jobId: Int,
        versionMajor: Int = 2,
        versionMinor: Int = 0,
        requestId: Int = 3
    ): ByteArray = buildJobControlRequest(IppOperation.CANCEL_JOB, printerUri, jobId, versionMajor, versionMinor, requestId)

    fun buildHoldJobRequest(
        printerUri: String,
        jobId: Int,
        versionMajor: Int = 2,
        versionMinor: Int = 0,
        requestId: Int = 5
    ): ByteArray = buildJobControlRequest(IppOperation.HOLD_JOB, printerUri, jobId, versionMajor, versionMinor, requestId)

    fun buildReleaseJobRequest(
        printerUri: String,
        jobId: Int,
        versionMajor: Int = 2,
        versionMinor: Int = 0,
        requestId: Int = 6
    ): ByteArray = buildJobControlRequest(IppOperation.RELEASE_JOB, printerUri, jobId, versionMajor, versionMinor, requestId)

    private fun buildJobControlRequest(
        opId: Int,
        printerUri: String,
        jobId: Int,
        versionMajor: Int,
        versionMinor: Int,
        requestId: Int
    ): ByteArray {
        return IppRequestBuilder(
            operationId = opId,
            requestId = requestId,
            versionMajor = versionMajor,
            versionMinor = versionMinor
        )
            .beginGroup(IppTags.OPERATION_ATTRIBUTES)
            .addStringAttr(IppTags.CHARSET, "attributes-charset", "utf-8")
            .addStringAttr(IppTags.NATURAL_LANGUAGE, "attributes-natural-language", "en")
            .addStringAttr(IppTags.URI, "printer-uri", printerUri)
            .addIntAttr(IppTags.INTEGER, "job-id", jobId)
            .addStringAttr(IppTags.NAME_WITHOUT_LANGUAGE, "requesting-user-name", "omniprint")
            .build()
    }

    fun decodeResponse(inputStream: InputStream): IppResponse {
        val data = DataInputStream(inputStream)
        val versionMajor = data.readUnsignedByte()
        val versionMinor = data.readUnsignedByte()
        val statusCode = data.readUnsignedShort()
        val requestId = data.readInt()

        val opAttrs = linkedMapOf<String, MutableList<Pair<Int, IppValue>>>()
        val printerAttrs = linkedMapOf<String, MutableList<Pair<Int, IppValue>>>()
        val jobAttrs = linkedMapOf<String, MutableList<Pair<Int, IppValue>>>()
        val unsupportedAttrs = linkedMapOf<String, MutableList<Pair<Int, IppValue>>>()

        var currentGroupMap: MutableMap<String, MutableList<Pair<Int, IppValue>>>? = null
        var lastAttrName: String? = null
        var collectionDepth = 0

        try {
            while (true) {
                val tag = data.readUnsignedByte()
                if (tag == IppTags.END_OF_ATTRIBUTES) break

                if (tag in 0x00..0x0F) {
                    lastAttrName = null
                    currentGroupMap = when (tag) {
                        IppTags.OPERATION_ATTRIBUTES -> opAttrs
                        IppTags.PRINTER_ATTRIBUTES -> printerAttrs
                        IppTags.JOB_ATTRIBUTES -> jobAttrs
                        IppTags.UNSUPPORTED_ATTRIBUTES -> unsupportedAttrs
                        else -> null
                    }
                    continue
                }

                val nameLength = data.readUnsignedShort()
                val nameBytes = ByteArray(nameLength)
                data.readFully(nameBytes)
                val rawName = String(nameBytes, StandardCharsets.UTF_8)

                val valueLength = data.readUnsignedShort()
                val valueBytes = ByteArray(valueLength)
                data.readFully(valueBytes)

                if (tag == IppTags.BEG_COLLECTION) {
                    if (collectionDepth == 0 && rawName.isNotEmpty()) {
                        lastAttrName = rawName
                    }
                    collectionDepth++
                    continue
                }
                if (tag == IppTags.END_COLLECTION) {
                    collectionDepth = (collectionDepth - 1).coerceAtLeast(0)
                    continue
                }
                if (collectionDepth > 0) {
                    continue
                }

                val effectiveName = if (rawName.isNotEmpty()) {
                    lastAttrName = rawName
                    rawName
                } else {
                    lastAttrName ?: continue
                }

                val parsedValue = parseValue(tag, valueBytes) ?: continue
                currentGroupMap
                    ?.getOrPut(effectiveName) { mutableListOf() }
                    ?.add(tag to parsedValue)
            }
        } catch (_: EOFException) {
        }

        fun freeze(src: Map<String, List<Pair<Int, IppValue>>>): Map<String, IppAttribute> =
            src.mapValues { (name, list) ->
                IppAttribute(
                    tag = list.firstOrNull()?.first ?: IppTags.UNKNOWN,
                    name = name,
                    values = list.map { it.second }
                )
            }

        return IppResponse(
            versionMajor = versionMajor,
            versionMinor = versionMinor,
            statusCode = statusCode,
            requestId = requestId,
            operationAttributes = freeze(opAttrs),
            printerAttributes = freeze(printerAttrs),
            jobAttributes = freeze(jobAttrs),
            unsupportedAttributes = freeze(unsupportedAttrs)
        )
    }

    private fun parseValue(tag: Int, bytes: ByteArray): IppValue? {
        return when (tag) {
            IppTags.INTEGER, IppTags.ENUM -> {
                if (bytes.size >= 4) {
                    val v = ((bytes[0].toInt() and 0xFF) shl 24) or
                        ((bytes[1].toInt() and 0xFF) shl 16) or
                        ((bytes[2].toInt() and 0xFF) shl 8) or
                        (bytes[3].toInt() and 0xFF)
                    IppValue.IntVal(v)
                } else null
            }
            IppTags.BOOLEAN -> {
                if (bytes.isNotEmpty()) IppValue.BoolVal(bytes[0].toInt() != 0) else null
            }
            IppTags.RESOLUTION -> {
                if (bytes.size >= 9) {
                    val x = readInt32(bytes, 0)
                    val y = readInt32(bytes, 4)
                    val units = bytes[8].toInt() and 0xFF
                    IppValue.Resolution(x, y, units)
                } else null
            }
            IppTags.RANGE_OF_INTEGER -> {
                if (bytes.size >= 8) {
                    IppValue.IntRange(readInt32(bytes, 0), readInt32(bytes, 4))
                } else null
            }
            IppTags.TEXT_WITH_LANGUAGE, IppTags.NAME_WITH_LANGUAGE -> {
                if (bytes.size >= 4) {
                    val langLen = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
                    val textLenOffset = 2 + langLen
                    if (textLenOffset + 2 <= bytes.size) {
                        val textLen = ((bytes[textLenOffset].toInt() and 0xFF) shl 8) or
                            (bytes[textLenOffset + 1].toInt() and 0xFF)
                        val start = textLenOffset + 2
                        val end = (start + textLen).coerceAtMost(bytes.size)
                        IppValue.Text(String(bytes, start, end - start, StandardCharsets.UTF_8))
                    } else null
                } else null
            }
            IppTags.TEXT_WITHOUT_LANGUAGE,
            IppTags.NAME_WITHOUT_LANGUAGE,
            IppTags.KEYWORD,
            IppTags.URI,
            IppTags.URI_SCHEME,
            IppTags.CHARSET,
            IppTags.NATURAL_LANGUAGE,
            IppTags.MIME_MEDIA_TYPE -> IppValue.Text(String(bytes, StandardCharsets.UTF_8))
            IppTags.UNSUPPORTED, IppTags.UNKNOWN, IppTags.NO_VALUE -> null
            else -> IppValue.RawBytes(bytes)
        }
    }

    private fun readInt32(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }
}
