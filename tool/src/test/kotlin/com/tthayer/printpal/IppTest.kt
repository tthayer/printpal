package com.tthayer.printpal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IppTest {

    @Test
    fun `print-job header carries uri, job name, media and end tag`() {
        val header = Ipp.printJobHeader(
            printerUri = "http://192.168.1.50:631/print",
            jobName = "photo.jpg",
            userName = "printpal",
            mediaKeyword = PaperSize.LETTER.mediaKeyword,
            copies = 2,
        )
        // Version 1.1, operation Print-Job (0x0002), request id 2.
        assertEquals(0x01.toByte(), header[0])
        assertEquals(0x01.toByte(), header[1])
        assertEquals(0x00.toByte(), header[2])
        assertEquals(0x02.toByte(), header[3])
        assertEquals(0x02.toByte(), header[7])
        val text = String(header, Charsets.UTF_8)
        assertTrue(text.contains("printer-uri"))
        assertTrue(text.contains("http://192.168.1.50:631/print"))
        assertTrue(text.contains("job-name"))
        assertTrue(text.contains("photo.jpg"))
        assertTrue(text.contains("na_letter_8.5x11in"))
        assertTrue(text.contains("application/pdf"))
        assertEquals(Ipp.TAG_END, header.last())
        // copies=2 as a 4-byte integer 0x21 tag value.
        val copiesIndex = text.indexOf("copies")
        assertEquals(Ipp.VT_INTEGER, header[copiesIndex - 3])
        assertEquals(2, header[copiesIndex + 11].toInt())
    }

    @Test
    fun `print-job accepts more than 99 copies by clamping`() {
        val header = Ipp.printJobHeader("http://h:631/print", "n", "u", null, 500)
        val text = String(header, Charsets.UTF_8)
        val idx = text.indexOf("copies")
        assertEquals(99, header[idx + 11].toInt())
    }

    @Test
    fun `get-printer-attributes asks for multi-valued attributes`() {
        val req = Ipp.getPrinterAttributesRequest("http://192.168.1.50:631/print")
        assertEquals(0x0B.toByte(), req[3])
        val text = String(req, Charsets.UTF_8)
        listOf(
            "printer-state", "printer-state-message", "printer-make-and-model",
            "printer-uri-supported", "media-supported", "document-format-supported",
        ).forEach { assertTrue(text.contains(it), "missing $it") }
        assertEquals(Ipp.TAG_END, req.last())
        // Additional values repeat the keyword tag (0x44) with an empty name —
        // tag 0x00 here makes Brother printers hang (verified on device).
        val secondValueAt = text.indexOf("printer-state-message")
        assertEquals(Ipp.VT_KEYWORD, req[secondValueAt - 5])
        assertEquals(0.toByte(), req[secondValueAt - 4])
        assertEquals(0.toByte(), req[secondValueAt - 3])
    }

    /** Builds a minimal IPP response: ok + printer group with state enum and model text. */
    private fun sampleResponse(): ByteArray {
        fun attr(tag: Int, name: String, value: ByteArray): ByteArray {
            val n = name.toByteArray(Charsets.UTF_8)
            return byteArrayOf(tag.toByte()) +
                byteArrayOf(((n.size shr 8) and 0xFF).toByte(), (n.size and 0xFF).toByte()) + n +
                byteArrayOf(((value.size shr 8) and 0xFF).toByte(), (value.size and 0xFF).toByte()) + value
        }
        val header = byteArrayOf(1, 1, 0, 0, 0, 0, 0, 1)
        val body = byteArrayOf(Ipp.TAG_PRINTER) +
            attr(0x23, "printer-state", byteArrayOf(0, 0, 0, 3)) +
            attr(0x41, "printer-state-message", "idle".toByteArray()) +
            attr(0x41, "printer-make-and-model", "Brother HL-L2370DW series".toByteArray()) +
            attr(0x44, "media-supported", "na_letter_8.5x11in".toByteArray()) +
            // Additional value: tag 0x00, empty name.
            attr(0x00, "", "iso_a4_210x297mm".toByteArray()) +
            byteArrayOf(Ipp.TAG_END)
        return header + body
    }

    @Test
    fun `parseResponse reads attributes and additional values`() {
        val response = Ipp.parseResponse(sampleResponse())
        assertTrue(response.ok)
        assertEquals(3, response.firstInt("printer-state"))
        assertEquals("idle", response.first("printer-state-message"))
        assertEquals("Brother HL-L2370DW series", response.first("printer-make-and-model"))
        assertEquals(
            listOf("na_letter_8.5x11in", "iso_a4_210x297mm"),
            response.attributes["media-supported"],
        )
    }

    @Test
    fun `parseResponse treats 0x0001 ignored-or-substituted as ok`() {
        val bytes = sampleResponse().also { it[3] = 0x01 }
        assertTrue(Ipp.parseResponse(bytes).ok)
    }

    @Test
    fun `parseResponse reports non-ok status`() {
        val bytes = sampleResponse().also { it[2] = 0x04; it[3] = 0x0B }
        val response = Ipp.parseResponse(bytes)
        assertEquals(Ipp.STATUS_NOT_SUPPORTED, response.statusCode)
    }

    @Test
    fun `decodeChunked rejoins chunks`() {
        val body = "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals("hello world", String(Ipp.decodeChunked(body), Charsets.UTF_8))
    }

    @Test
    fun `printerUri joins host port and path`() {
        assertEquals("http://192.168.1.50:631/print", printerUri("192.168.1.50", 631, "/print"))
        assertEquals("http://h:631/ipp/print", printerUri("h", 631, "ipp/print"))
    }

    @Test
    fun `parsePrinterAddress handles bare ip, port and url forms`() {
        assertEquals(Triple("192.168.1.50", null, null), parsePrinterAddress("192.168.1.50"))
        assertEquals(Triple("192.168.1.50", 631, "/print"), parsePrinterAddress("192.168.1.50:631/print"))
        assertEquals(Triple("printer.local", null, "/ipp/print"), parsePrinterAddress("http://printer.local/ipp/print"))
        assertEquals(Triple("192.168.1.50", null, null), parsePrinterAddress("  192.168.1.50  "))
    }
}
