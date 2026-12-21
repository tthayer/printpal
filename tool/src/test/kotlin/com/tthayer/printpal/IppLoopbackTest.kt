package com.tthayer.printpal

import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs [IppPrinterClient] against a fake IPP printer on loopback to verify
 * the HTTP exchange, response parsing and the media-rejection retry.
 */
class IppLoopbackTest {

    private fun ippResponse(statusHi: Int, statusLo: Int, extraAttrs: ByteArray): ByteArray {
        fun attr(tag: Int, name: String, value: ByteArray): ByteArray {
            val n = name.toByteArray(Charsets.UTF_8)
            return byteArrayOf(tag.toByte()) +
                byteArrayOf(((n.size shr 8) and 0xFF).toByte(), (n.size and 0xFF).toByte()) + n +
                byteArrayOf(((value.size shr 8) and 0xFF).toByte(), (value.size and 0xFF).toByte()) + value
        }
        val header = byteArrayOf(1, 1, statusHi.toByte(), statusLo.toByte(), 0, 0, 0, 1)
        return header + byteArrayOf(Ipp.TAG_PRINTER) + extraAttrs +
            attr(0x41, "printer-state-message", "idle".toByteArray()) +
            byteArrayOf(Ipp.TAG_END)
    }

    private fun printerAttrs(): ByteArray {
        fun attr(tag: Int, name: String, value: String): ByteArray {
            val n = name.toByteArray(Charsets.UTF_8)
            val v = value.toByteArray(Charsets.UTF_8)
            return byteArrayOf(tag.toByte()) +
                byteArrayOf(((n.size shr 8) and 0xFF).toByte(), (n.size and 0xFF).toByte()) + n +
                byteArrayOf(((v.size shr 8) and 0xFF).toByte(), (v.size and 0xFF).toByte()) + v
        }
        return attr(0x41, "printer-make-and-model", "Brother HL-L2370DW series") +
            attr(0x44, "media-supported", "na_letter_8.5x11in")
    }

    private fun jobUriAttr(): ByteArray {
        fun attr(tag: Int, name: String, value: String): ByteArray {
            val n = name.toByteArray(Charsets.UTF_8)
            val v = value.toByteArray(Charsets.UTF_8)
            return byteArrayOf(tag.toByte()) +
                byteArrayOf(((n.size shr 8) and 0xFF).toByte(), (n.size and 0xFF).toByte()) + n +
                byteArrayOf(((v.size shr 8) and 0xFF).toByte(), (v.size and 0xFF).toByte()) + v
        }
        return attr(0x45, "job-uri", "http://127.0.0.1:631/print/42")
    }

    @Test
    fun `probe and print against loopback printer, retrying without media after rejection`() {
        val requests = mutableListOf<ByteArray>()
        val server = ServerSocket(0)
        val serverThread = thread {
            var handledPrints = 0
            repeat(3) {
                val socket = server.accept()
                socket.use { s ->
                    val headBytes = mutableListOf<Byte>()
                    // Read headers byte-wise until CRLFCRLF (body may be binary).
                    var matched = 0
                    val terminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
                    while (matched < 4) {
                        val b = s.getInputStream().read().toByte()
                        if (b < 0) break
                        headBytes.add(b)
                        matched = if (b == terminator[matched]) matched + 1 else 0
                    }
                    val head = String(headBytes.toByteArray(), Charsets.US_ASCII)
                    val contentLength = head.lineSequence()
                        .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                    val body = s.getInputStream().readNBytes(contentLength)
                    val request = headBytes.toByteArray() + body
                    requests.add(request)
                    val operation = body[3].toInt() and 0xFF
                    val response = when (operation) {
                        0x0B -> ippResponse(0, 0, printerAttrs())
                        0x02 -> {
                            handledPrints++
                            if (handledPrints == 1) {
                                ippResponse(0x04, 0x0B, ByteArray(0)) // attributes-or-values-not-supported
                            } else {
                                ippResponse(0, 0, jobUriAttr())
                            }
                        }
                        else -> ippResponse(0x04, 0x00, ByteArray(0))
                    }
                    val httpHead = "HTTP/1.1 200 OK\r\nContent-Type: application/ipp\r\n" +
                        "Content-Length: ${response.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(httpHead.toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().write(response)
                    s.getOutputStream().flush()
                }
            }
        }

        try {
            val settings = PrinterSettings(
                host = "127.0.0.1",
                port = server.localPort,
                path = "/print",
                paper = PaperSize.LETTER,
                copies = 1,
            )
            val client = IppPrinterClient()
            runBlocking {
                val info = client.probe(settings, "/print")
                assertEquals("Brother HL-L2370DW series", info?.makeAndModel)

                val result = client.printPdf(settings, "%PDF-fake".toByteArray(), "note.txt")
                assertEquals("http://127.0.0.1:631/print/42", result)
            }
            serverThread.join(10_000)
            assertEquals(3, requests.size)
            // Probe request line and print bodies arrived intact.
            val probeText = String(requests[0], Charsets.UTF_8)
            assertTrue(probeText.startsWith("POST /print HTTP/1.1"))
            // First print attempt carried the media keyword; the retry did not.
            assertTrue(String(requests[1], Charsets.UTF_8).contains("na_letter_8.5x11in"))
            assertTrue(!String(requests[2], Charsets.UTF_8).contains("na_letter_8.5x11in"))
            assertTrue(String(requests[2], Charsets.UTF_8).contains("%PDF-fake"))
        } finally {
            server.close()
            serverThread.join(10_000)
        }
    }
}
