package com.tthayer.printpal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minimal IPP (Internet Printing Protocol) client: just enough to probe a
 * Wi-Fi printer and submit a PDF job. No third-party IPP library is on the
 * Light SDK allow-list, so the wire format is built by hand here.
 *
 * IPP requests are HTTP POSTs with Content-Type application/ipp to
 * http://printer:631/<queue-path>, using cleartext-http to a LAN address.
 */
class IppException(message: String) : Exception(message)

data class PrinterInfo(
    val makeAndModel: String?,
    val state: Int?,
    val stateMessage: String?,
    val uriSupported: String?,
    val mediaSupported: List<String>,
)

data class IppResponse(
    /** IPP status code, e.g. 0x0000 successful-ok, 0x040B attributes-or-values-not-supported. */
    val statusCode: Int,
    /** Attribute name -> textual values (ints/enums rendered as decimal strings). */
    val attributes: Map<String, List<String>>,
) {
    fun first(name: String): String? = attributes[name]?.firstOrNull()
    fun firstInt(name: String): Int? = first(name)?.toIntOrNull()

    /** Successful class (0x00xx): includes 0x0001 ignored-or-substituted, which Brother returns. */
    val ok: Boolean get() = statusCode in 0x0000..0x00FF
}

object Ipp {
    // Delimiter tags
    const val TAG_END = 0x03.toByte()
    const val TAG_OPERATION = 0x01.toByte()
    const val TAG_JOB = 0x02.toByte()
    const val TAG_PRINTER = 0x04.toByte()

    // Value tags
    const val VT_INTEGER = 0x21.toByte()
    const val VT_BOOLEAN = 0x22.toByte()
    const val VT_ENUM = 0x23.toByte()
    const val VT_TEXT = 0x41.toByte()
    const val VT_NAME = 0x42.toByte()
    const val VT_KEYWORD = 0x44.toByte()
    const val VT_URI = 0x45.toByte()
    const val VT_CHARSET = 0x47.toByte()
    const val VT_LANGUAGE = 0x48.toByte()
    const val VT_MIME = 0x49.toByte()
    const val VT_UNSPECIFIED = 0x00.toByte()

    const val OP_PRINT_JOB = 0x0002
    const val OP_GET_PRINTER_ATTRIBUTES = 0x000B

    const val STATUS_OK = 0x0000
    const val STATUS_NOT_SUPPORTED = 0x040B

    private fun header(operationId: Int, requestId: Int): ByteArrayOutputStream =
        ByteArrayOutputStream().apply {
            write(0x01) // version 1.1
            write(0x01)
            write((operationId shr 8) and 0xFF)
            write(operationId and 0xFF)
            write((requestId shr 24) and 0xFF)
            write((requestId shr 16) and 0xFF)
            write((requestId shr 8) and 0xFF)
            write(requestId and 0xFF)
        }

    private fun ByteArrayOutputStream.attr(valueTag: Byte, name: String, value: ByteArray) {
        write(valueTag.toInt())
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        write((nameBytes.size shr 8) and 0xFF)
        write(nameBytes.size and 0xFF)
        write(nameBytes)
        write((value.size shr 8) and 0xFF)
        write(value.size and 0xFF)
        write(value)
    }

    private fun ByteArrayOutputStream.textAttr(valueTag: Byte, name: String, value: String) =
        attr(valueTag, name, value.toByteArray(Charsets.UTF_8))

    private fun ByteArrayOutputStream.intAttr(valueTag: Byte, name: String, value: Int) =
        attr(
            valueTag, name,
            byteArrayOf(
                ((value shr 24) and 0xFF).toByte(),
                ((value shr 16) and 0xFF).toByte(),
                ((value shr 8) and 0xFF).toByte(),
                (value and 0xFF).toByte(),
            ),
        )

    // Additional values of a multi-valued attribute repeat the attribute's
    // value-tag with an empty name (as CUPS does). Tag 0x00 here makes some
    // printers (Brother) hang waiting for more input.

    fun getPrinterAttributesRequest(printerUri: String, requestId: Int = 1): ByteArray =
        header(OP_GET_PRINTER_ATTRIBUTES, requestId).apply {
            write(TAG_OPERATION.toInt())
            textAttr(VT_CHARSET, "attributes-charset", "utf-8")
            textAttr(VT_LANGUAGE, "attributes-natural-language", "en")
            textAttr(VT_URI, "printer-uri", printerUri)
            // Multi-valued requested-attributes: subsequent values repeat the
            // keyword tag with an empty name.
            textAttr(VT_KEYWORD, "requested-attributes", "printer-state")
            listOf(
                "printer-state-message", "printer-make-and-model",
                "printer-uri-supported", "media-supported", "document-format-supported",
            ).forEach { textAttr(VT_KEYWORD, "", it) }
            write(TAG_END.toInt())
        }.toByteArray()

    /**
     * Print-Job header (everything before the PDF bytes). [mediaKeyword] is
     * nullable: some printers reject media keywords they do not list in
     * media-supported, in which case the caller retries without it.
     */
    fun printJobHeader(
        printerUri: String,
        jobName: String,
        userName: String,
        mediaKeyword: String?,
        copies: Int,
        requestId: Int = 2,
    ): ByteArray =
        header(OP_PRINT_JOB, requestId).apply {
            write(TAG_OPERATION.toInt())
            textAttr(VT_CHARSET, "attributes-charset", "utf-8")
            textAttr(VT_LANGUAGE, "attributes-natural-language", "en")
            textAttr(VT_URI, "printer-uri", printerUri)
            textAttr(VT_NAME, "requesting-user-name", userName)
            textAttr(VT_NAME, "job-name", jobName)
            write(TAG_JOB.toInt())
            intAttr(VT_INTEGER, "copies", copies.coerceIn(1, 99))
            if (mediaKeyword != null) {
                textAttr(VT_KEYWORD, "media", mediaKeyword)
            }
            textAttr(VT_MIME, "document-format", "application/pdf")
            write(TAG_END.toInt())
        }.toByteArray()

    fun parseResponse(bytes: ByteArray): IppResponse {
        require(bytes.size >= 8) { "IPP response too short (${bytes.size} bytes)" }
        val status = ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        val attributes = linkedMapOf<String, MutableList<String>>()
        var offset = 8
        var currentName: String? = null
        fun u16(at: Int): Int = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
        while (offset < bytes.size) {
            val tag = bytes[offset]
            if (tag == TAG_END) break
            if (tag == TAG_OPERATION || tag == TAG_JOB || tag == TAG_PRINTER ||
                tag == 0x05.toByte() || tag == 0x06.toByte() || tag == 0x07.toByte() || tag == 0x08.toByte()
            ) {
                offset += 1
                currentName = null
                continue
            }
            if (offset + 3 > bytes.size) break
            val nameLen = u16(offset + 1)
            var p = offset + 3
            if (p + nameLen + 2 > bytes.size) break
            val name = if (nameLen == 0) {
                currentName ?: ""
            } else {
                String(bytes, p, nameLen, Charsets.UTF_8).also { currentName = it }
            }
            p += nameLen
            val valueLen = u16(p)
            p += 2
            if (p + valueLen > bytes.size) break
            val raw = bytes.copyOfRange(p, p + valueLen)
            val value = when (tag) {
                VT_INTEGER, VT_ENUM -> raw.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }.toString()
                VT_BOOLEAN -> if (raw.isNotEmpty() && raw[0].toInt() != 0) "true" else "false"
                else -> String(raw, Charsets.UTF_8)
            }
            if (name.isNotEmpty()) {
                attributes.getOrPut(name) { mutableListOf() }.add(value)
            }
            offset = p + valueLen
        }
        return IppResponse(status, attributes)
    }

    /** Decode an HTTP chunked body. Input is the raw bytes after the headers. */
    fun decodeChunked(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var offset = 0
        while (offset < bytes.size) {
            var lineEnd = offset
            while (lineEnd + 1 < bytes.size && !(bytes[lineEnd] == '\r'.code.toByte() && bytes[lineEnd + 1] == '\n'.code.toByte())) {
                lineEnd++
            }
            if (lineEnd + 1 >= bytes.size) break
            val sizeText = String(bytes, offset, lineEnd - offset, Charsets.US_ASCII).trim()
            val size = sizeText.substringBefore(';').toIntOrNull(16) ?: break
            if (size == 0) break
            val start = lineEnd + 2
            if (start + size > bytes.size) {
                out.write(bytes, start, bytes.size - start)
                break
            }
            out.write(bytes, start, size)
            offset = start + size + 2 // skip chunk + CRLF
        }
        return out.toByteArray()
    }
}

/** Builds the printer-uri the IPP attributes carry, e.g. http://192.168.1.50:631/print */
fun printerUri(host: String, port: Int, path: String): String {
    val cleanPath = if (path.startsWith("/")) path else "/$path"
    return "http://$host:$port$cleanPath"
}

/**
 * Parses something a user typed/pasted as a printer address:
 * "192.168.1.50", "192.168.1.50:631", "http://printer.local/print", ...
 * Returns (host, port?, path?). Path is null when none was given.
 */
fun parsePrinterAddress(raw: String): Triple<String, Int?, String?> {
    var text = raw.trim()
    text = text.removePrefix("http://").removePrefix("https://")
    val slash = text.indexOf('/')
    val authority = if (slash >= 0) text.substring(0, slash) else text
    val path = if (slash >= 0) text.substring(slash).substringBefore('?') else null
    val colon = authority.lastIndexOf(':')
    return if (colon > 0) {
        val port = authority.substring(colon + 1).toIntOrNull()
        if (port != null) Triple(authority.substring(0, colon), port, path)
        else Triple(authority, null, path)
    } else {
        Triple(authority, null, path)
    }
}

/** Connection + HTTP plumbing. All calls are blocking; invoke on Dispatchers.IO. */
class IppPrinterClient(private val connectTimeoutMs: Int = 5_000, private val readTimeoutMs: Int = 30_000) {

    suspend fun probe(settings: PrinterSettings, path: String): PrinterInfo? =
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = printerUri(settings.host, settings.port, path)
                val response = exchange(settings.host, settings.port, path, Ipp.getPrinterAttributesRequest(uri))
                if (!response.ok) {
                    android.util.Log.d("PrintPalIpp", "probe $path -> IPP status 0x${response.statusCode.toString(16)}")
                    return@withContext null
                }
                PrinterInfo(
                    makeAndModel = response.first("printer-make-and-model"),
                    state = response.firstInt("printer-state"),
                    stateMessage = response.first("printer-state-message"),
                    uriSupported = response.first("printer-uri-supported"),
                    mediaSupported = response.attributes["media-supported"] ?: emptyList(),
                )
            }.onFailure {
                android.util.Log.d("PrintPalIpp", "probe $path failed: $it")
            }.getOrNull()
        }

    /** Returns the printer-job-uri (or a short status) on success. */
    suspend fun printPdf(
        settings: PrinterSettings,
        pdfBytes: ByteArray,
        jobName: String,
    ): String = withContext(Dispatchers.IO) {
        val uri = printerUri(settings.host, settings.port, settings.path)
        val attempt = { media: String? ->
            val header = Ipp.printJobHeader(
                printerUri = uri,
                jobName = jobName,
                userName = "printpal",
                mediaKeyword = media,
                copies = settings.copies,
            )
            exchange(settings.host, settings.port, settings.path, header + pdfBytes)
        }
        var response = attempt(settings.paper.mediaKeyword)
        if (response.statusCode == Ipp.STATUS_NOT_SUPPORTED && settings.paper.mediaKeyword != null) {
            // Printer rejected the media keyword; the PDF page size still
            // carries the intent, so retry with the printer default tray.
            response = attempt(null)
        }
        if (!response.ok) {
            throw IppException("Printer rejected the job (IPP status 0x${response.statusCode.toString(16)})")
        }
        response.first("job-uri") ?: response.first("job-id")?.let { "Job $it sent" } ?: "Sent to printer"
    }

    private fun exchange(host: String, port: Int, path: String, ippBody: ByteArray): IppResponse {
        val response = Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            val out = socket.getOutputStream()
            val head = buildString {
                append("POST $path HTTP/1.1\r\n")
                append("Host: $host:$port\r\n")
                append("Content-Type: application/ipp\r\n")
                append("Content-Length: ${ippBody.size}\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.US_ASCII)
            out.write(head)
            out.write(ippBody)
            out.flush()
            readHttpResponse(socket.getInputStream())
        }
        val (statusLine, headers, decoded) = response
        val httpStatus = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw IppException("Bad printer response: $statusLine")
        if (httpStatus !in 200..299) {
            throw IppException("Printer returned HTTP $httpStatus")
        }
        if (decoded.size < 8) throw IppException("Printer returned no IPP data")
        return Ipp.parseResponse(decoded)
    }

    /**
     * Reads one HTTP response, bounded by Content-Length / chunked framing
     * when present — some printers keep the connection open despite
     * "Connection: close", so reading to EOF would stall until timeout.
     * Returns (status line, header block, decoded body).
     */
    private fun readHttpResponse(input: java.io.InputStream): Triple<String, String, ByteArray> {
        val headerBytes = java.io.ByteArrayOutputStream()
        var matched = 0
        val terminator = byteArrayOf(
            '\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte(),
        )
        while (matched < 4) {
            val b = input.read()
            if (b < 0) break
            headerBytes.write(b)
            matched = if (b.toByte() == terminator[matched]) matched + 1 else 0
            if (headerBytes.size() > 64 * 1024) throw IppException("Printer response headers too large")
        }
        if (matched < 4) throw IppException("No HTTP response from printer")
        val headers = String(headerBytes.toByteArray(), 0, headerBytes.size() - 4, Charsets.US_ASCII)
        val statusLine = headers.lineSequence().firstOrNull() ?: throw IppException("Empty printer response")
        val contentLength = headers.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull()
        val body: ByteArray = when {
            headers.contains("Transfer-Encoding: chunked", ignoreCase = true) ->
                Ipp.decodeChunked(readChunkedBody(input))
            contentLength != null -> readExact(input, contentLength)
            else -> input.readBytes()
        }
        return Triple(statusLine, headers, body)
    }

    private fun readExact(input: java.io.InputStream, count: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(minOf(count, 8192))
        var remaining = count
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size, remaining))
            if (read < 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    /** Reads a chunked body verbatim (still chunk-encoded) so [Ipp.decodeChunked] can decode it. */
    private fun readChunkedBody(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val line = StringBuilder()
        fun readLine(): String {
            line.setLength(0)
            while (true) {
                val b = input.read()
                if (b < 0) return line.toString()
                if (b == '\n'.code) return line.toString()
                if (b != '\r'.code) line.append(b.toChar())
            }
        }
        while (true) {
            val sizeLine = readLine()
            out.write(sizeLine.toByteArray(Charsets.US_ASCII))
            out.write('\r'.code); out.write('\n'.code)
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) {
                // Trailer lines until empty line (usually just CRLF).
                while (readLine().isNotEmpty()) { /* discard */ }
                break
            }
            out.write(readExact(input, size))
            out.write('\r'.code); out.write('\n'.code)
            readExact(input, 2) // trailing CRLF after chunk data
        }
        return out.toByteArray()
    }
}

/** IPP queue paths to try, in order, when discovering a printer. Brother lasers commonly use /print. */
val IPP_QUEUE_CANDIDATES = listOf("/print", "/ipp/print", "/ipp", "/")
