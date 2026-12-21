package com.tthayer.printpal

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MdnsTest {

    private fun ByteArrayOutputStream.u16(v: Int) {
        write((v shr 8) and 0xFF); write(v and 0xFF)
    }

    private fun ByteArrayOutputStream.u32(v: Long) {
        write(((v shr 24) and 0xFF).toInt()); write(((v shr 16) and 0xFF).toInt())
        write(((v shr 8) and 0xFF).toInt()); write((v and 0xFF).toInt())
    }

    private fun ByteArrayOutputStream.labels(vararg parts: String) {
        for (part in parts) {
            val bytes = part.toByteArray(Charsets.UTF_8)
            write(bytes.size)
            write(bytes)
        }
        write(0)
    }

    private fun ByteArrayOutputStream.pointer(offset: Int) {
        write(0xC0 or ((offset shr 8) and 0x3F)); write(offset and 0xFF)
    }

    /** One label followed by a compression pointer (no zero terminator). */
    private fun ByteArrayOutputStream.labelPlusPointer(label: String, pointerTo: Int) {
        val bytes = label.toByteArray(Charsets.UTF_8)
        write(bytes.size); write(bytes)
        pointer(pointerTo)
    }

    /** A realistic mDNS answer: PTR + SRV + TXT + A with compression pointers. */
    private fun sampleResponse(): ByteArray {
        val out = ByteArrayOutputStream()
        out.u16(0x1234); out.u16(0x8400)
        out.u16(1); out.u16(4); out.u16(0); out.u16(0)
        // Question at offset 12: _ipp._tcp.local PTR IN
        val questionNameAt = out.size()
        out.labels("_ipp", "_tcp", "local")
        out.u16(DnsSd.TYPE_PTR); out.u16(1)
        val localLabelAt = questionNameAt + 5 + 5 // "_ipp"(4+1) + "_tcp"(4+1)
        // Answer 1: PTR instance -> offset of instance name in rdata
        out.pointer(questionNameAt)
        out.u16(DnsSd.TYPE_PTR); out.u16(0x8001); out.u32(3600)
        val instanceAt = out.size() + 2 // skip rdlen placeholder (2 bytes, patched below via fixed layout)
        // We must write rdlen before rdata: compute rdata first.
        val rdata = ByteArrayOutputStream().apply {
            labelPlusPointer("Brother HL-L2370DW", questionNameAt)
        }.toByteArray()
        out.u16(rdata.size); out.write(rdata)
        val instanceNameAt = instanceAt
        // Answer 2: SRV instance -> BRW1234ABC.local:631
        out.pointer(instanceNameAt)
        out.u16(DnsSd.TYPE_SRV); out.u16(0x8001); out.u32(3600)
        val srvRdata = ByteArrayOutputStream().apply {
            u16(0); u16(0); u16(631)
            labelPlusPointer("BRW1234ABC", localLabelAt)
        }.toByteArray()
        val srvTargetAt = out.size() + 2 + 6
        out.u16(srvRdata.size); out.write(srvRdata)
        // Answer 3: TXT instance
        out.pointer(instanceNameAt)
        out.u16(DnsSd.TYPE_TXT); out.u16(0x8001); out.u32(3600)
        val txtRdata = ByteArrayOutputStream().apply {
            val strings = listOf("ty=Brother HL-L2370DW series", "product=HL-L2370DW", "pdl=application/pdf")
            for (s in strings) {
                val b = s.toByteArray(Charsets.UTF_8)
                write(b.size); write(b)
            }
        }.toByteArray()
        out.u16(txtRdata.size); out.write(txtRdata)
        // Answer 4: A BRW1234ABC.local -> 192.168.1.50
        out.pointer(srvTargetAt)
        out.u16(DnsSd.TYPE_A); out.u16(0x8001); out.u32(3600)
        out.u16(4); out.write(byteArrayOf(192.toByte(), 168.toByte(), 1, 50))
        return out.toByteArray()
    }

    @Test
    fun `buildQuery encodes question with QU bit`() {
        val query = DnsSd.buildQuery("_ipp._tcp.local", DnsSd.TYPE_PTR, txId = 0x1234)
        assertEquals(0x12.toByte(), query[0])
        assertEquals(0x34.toByte(), query[1])
        assertEquals(1, ((query[4].toInt() and 0xFF) shl 8) or (query[5].toInt() and 0xFF)) // QDCOUNT
        val (name, next) = DnsSd.readName(query, 12)
        assertEquals("_ipp._tcp.local", name)
        // QTYPE + QCLASS(QU|IN) remain.
        assertEquals(DnsSd.TYPE_PTR, ((query[next].toInt() and 0xFF) shl 8) or (query[next + 1].toInt() and 0xFF))
        assertEquals(0x8001, ((query[next + 2].toInt() and 0xFF) shl 8) or (query[next + 3].toInt() and 0xFF))
    }

    @Test
    fun `parseMessage decodes PTR SRV TXT A with compression`() {
        val records = DnsSd.parseMessage(sampleResponse())
        assertEquals(4, records.size)
        val ptr = records.first { it.type == DnsSd.TYPE_PTR }
        assertEquals("_ipp._tcp.local", ptr.name)
        assertEquals("Brother HL-L2370DW._ipp._tcp.local", ptr.target)
        val srv = records.first { it.type == DnsSd.TYPE_SRV }
        assertEquals(631, srv.srvPort)
        assertEquals("BRW1234ABC.local", srv.target)
        val txt = records.first { it.type == DnsSd.TYPE_TXT }
        assertTrue(txt.txt.contains("ty=Brother HL-L2370DW series"))
        val a = records.first { it.type == DnsSd.TYPE_A }
        assertEquals("192.168.1.50", a.address)
    }

    @Test
    fun `assemblePrinters joins instance SRV TXT and A`() {
        val printers = DnsSd.assemblePrinters(DnsSd.parseMessage(sampleResponse()))
        assertEquals(1, printers.size)
        val printer = printers.single()
        assertEquals("Brother HL-L2370DW", printer.name)
        assertEquals("BRW1234ABC.local", printer.host)
        assertEquals("192.168.1.50", printer.address)
        assertEquals(631, printer.port)
        assertEquals("Brother HL-L2370DW series", printer.model)
    }

    @Test
    fun `assemblePrinters skips instances without SRV and tolerates missing A`() {
        val records = DnsSd.parseMessage(sampleResponse())
            .filter { it.type != DnsSd.TYPE_A }
        val printers = DnsSd.assemblePrinters(records)
        assertEquals(1, printers.size)
        assertEquals(null, printers.single().address)

        val noSrv = DnsSd.parseMessage(sampleResponse()).filter { it.type != DnsSd.TYPE_SRV }
        assertEquals(emptyList(), DnsSd.assemblePrinters(noSrv))
    }

    @Test
    fun `parseMessage survives truncated input`() {
        assertEquals(emptyList(), DnsSd.parseMessage(byteArrayOf(1, 2, 3)))
        val full = sampleResponse()
        val truncated = full.copyOf(full.size - 5)
        // Must not throw; may return fewer records.
        DnsSd.parseMessage(truncated)
    }
}
