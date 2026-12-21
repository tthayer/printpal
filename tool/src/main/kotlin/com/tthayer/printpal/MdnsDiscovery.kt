package com.tthayer.printpal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * Minimal DNS-SD (mDNS) printer discovery over raw UDP — the "normal" way
 * AirPrint/Mopria finds printers, without Android's NsdManager (unreachable
 * from SDK tools: it needs a Context).
 *
 * Strategy: send PTR/SRV/A queries for `_ipp._tcp.local` to the mDNS group
 * (224.0.0.251:5353) with the QU bit set, which asks responders to answer
 * with unicast packets to our ephemeral port — that works without a Wi-Fi
 * multicast lock. If nothing answers, fall back to joining the multicast
 * group on port 5353 and listening for multicast answers.
 */
data class DiscoveredPrinter(
    /** Service instance name, e.g. "Brother HL-L2370DW". */
    val name: String,
    /** SRV target hostname, e.g. "BRW1234.local". */
    val host: String,
    /** Resolved IPv4 address, when known. */
    val address: String?,
    /** SRV port — 631 for plain IPP. */
    val port: Int,
    /** TXT ty=/product= value, when advertised. */
    val model: String?,
)

data class DnsRecord(
    val name: String,
    val type: Int,
    val ttl: Long,
    /** PTR target, or SRV target. */
    val target: String? = null,
    val srvPort: Int? = null,
    /** TXT strings, decoded. */
    val txt: List<String> = emptyList(),
    /** A/AAAA address, dotted/colon text form. */
    val address: String? = null,
)

object DnsSd {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_TXT = 16
    const val TYPE_PTR = 12
    const val TYPE_SRV = 33

    const val IPP_SERVICE = "_ipp._tcp.local"

    /** Builds a single-question DNS query. QU bit set asks for a unicast response. */
    fun buildQuery(name: String, qtype: Int, txId: Int, unicastResponse: Boolean = true): ByteArray {
        val out = mutableListOf<Byte>()
        fun u16(v: Int) {
            out.add(((v shr 8) and 0xFF).toByte())
            out.add((v and 0xFF).toByte())
        }
        u16(txId)
        u16(0) // flags: standard query
        u16(1) // QDCOUNT
        u16(0); u16(0); u16(0) // AN/NS/AR counts
        for (label in name.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..63) { "bad DNS label: $label" }
            out.add(bytes.size.toByte())
            bytes.forEach { out.add(it) }
        }
        out.add(0)
        u16(qtype)
        u16(if (unicastResponse) 0x8001 else 0x0001)
        return out.toByteArray()
    }

    /** Reads a (possibly compressed) domain name at [offset]; returns name + next offset. */
    fun readName(bytes: ByteArray, offset: Int): Pair<String, Int> {
        val labels = mutableListOf<String>()
        var pos = offset
        var next: Int? = null
        var jumped = false
        var guard = 0
        while (pos < bytes.size && guard++ < 128) {
            val len = bytes[pos].toInt() and 0xFF
            when {
                len == 0 -> {
                    if (!jumped) next = pos + 1
                    break
                }
                len and 0xC0 == 0xC0 -> {
                    if (pos + 1 >= bytes.size) break
                    val ptr = ((len and 0x3F) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                    if (!jumped) next = pos + 2
                    pos = ptr
                    jumped = true
                }
                else -> {
                    if (pos + 1 + len > bytes.size) break
                    labels.add(String(bytes, pos + 1, len, Charsets.UTF_8))
                    pos += 1 + len
                }
            }
        }
        return labels.joinToString(".") to (next ?: pos)
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    private fun u32(bytes: ByteArray, at: Int): Long =
        ((bytes[at].toLong() and 0xFF) shl 24) or
            ((bytes[at + 1].toLong() and 0xFF) shl 16) or
            ((bytes[at + 2].toLong() and 0xFF) shl 8) or
            (bytes[at + 3].toLong() and 0xFF)

    /** Parses all answer/authority/additional records of a DNS message; questions are skipped. */
    fun parseMessage(bytes: ByteArray): List<DnsRecord> {
        if (bytes.size < 12) return emptyList()
        val records = mutableListOf<DnsRecord>()
        var pos = 12
        val qdCount = u16(bytes, 4)
        repeat(qdCount) {
            if (pos >= bytes.size) return records
            val (_, next) = readName(bytes, pos)
            pos = next + 4
        }
        val total = u16(bytes, 6) + u16(bytes, 8) + u16(bytes, 10)
        repeat(total) {
            if (pos + 10 > bytes.size) return records
            val (name, afterName) = readName(bytes, pos)
            pos = afterName
            if (pos + 10 > bytes.size) return records
            val type = u16(bytes, pos)
            // class at pos+2 (cache-flush bit masked off, not needed here)
            val ttl = u32(bytes, pos + 4)
            val rdLen = u16(bytes, pos + 8)
            val rdata = pos + 10
            if (rdata + rdLen > bytes.size) return records
            val record = when (type) {
                TYPE_PTR -> DnsRecord(name, type, ttl, target = readName(bytes, rdata).first)
                TYPE_SRV -> {
                    if (rdLen < 6) return records
                    DnsRecord(
                        name, type, ttl,
                        target = readName(bytes, rdata + 6).first,
                        srvPort = u16(bytes, rdata + 4),
                    )
                }
                TYPE_TXT -> {
                    val strings = mutableListOf<String>()
                    var p = rdata
                    val end = rdata + rdLen
                    while (p < end) {
                        val len = bytes[p].toInt() and 0xFF
                        if (len == 0) break
                        strings.add(String(bytes, p + 1, minOf(len, end - p - 1), Charsets.UTF_8))
                        p += 1 + len
                    }
                    DnsRecord(name, type, ttl, txt = strings)
                }
                TYPE_A -> DnsRecord(
                    name, type, ttl,
                    address = (0 until 4).joinToString(".") { (bytes[rdata + it].toInt() and 0xFF).toString() },
                )
                TYPE_AAAA -> DnsRecord(
                    name, type, ttl,
                    address = runCatching {
                        InetAddress.getByAddress(bytes.copyOfRange(rdata, rdata + 16)).hostAddress
                    }.getOrNull(),
                )
                else -> DnsRecord(name, type, ttl)
            }
            records.add(record)
            pos = rdata + rdLen
        }
        return records
    }

    /**
     * Assembles browsable printers from collected records: every PTR target
     * of the IPP service that has an SRV (port/target) — and, when known, a
     * resolved address and TXT model. Pure function, unit-tested.
     */
    fun assemblePrinters(records: List<DnsRecord>, service: String = IPP_SERVICE): List<DiscoveredPrinter> {
        val instances = records
            .filter { it.type == TYPE_PTR && it.name.equals(service, ignoreCase = true) }
            .mapNotNull { it.target }
            .distinct()
        val srvByInstance = records
            .filter { it.type == TYPE_SRV }
            .associateBy { it.name.lowercase() }
        val txtByInstance = records
            .filter { it.type == TYPE_TXT }
            .associateBy { it.name.lowercase() }
        val addressByHost = records
            .filter { it.type == TYPE_A && it.address != null }
            .associate { it.name.lowercase() to it.address!! }

        return instances.mapNotNull { instance ->
            val srv = srvByInstance[instance.lowercase()] ?: return@mapNotNull null
            val host = srv.target ?: return@mapNotNull null
            val displayName = instance
                .removeSuffix(".$service")
                .removeSuffix(service)
                .ifBlank { instance }
            val txt = txtByInstance[instance.lowercase()]?.txt ?: emptyList()
            val model = txt.firstOrNull { it.startsWith("ty=", ignoreCase = true) }?.substringAfter('=')
                ?: txt.firstOrNull { it.startsWith("product=", ignoreCase = true) }?.substringAfter('=')
            DiscoveredPrinter(
                name = displayName,
                host = host,
                address = addressByHost[host.lowercase()],
                port = srv.srvPort ?: 631,
                model = model,
            )
        }.sortedBy { it.name.lowercase() }
    }
}

class MdnsDiscovery(
    private val browseTimeoutMs: Long = 2_500,
    private val resolveTimeoutMs: Long = 2_000,
) {
    suspend fun discoverIppPrinters(): List<DiscoveredPrinter> = withContext(Dispatchers.IO) {
        val group = InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte()))
        val multicastPort = 5353

        // Phase 1: unicast (QU) queries from an ephemeral port.
        val records = mutableListOf<DnsRecord>()
        DatagramSocket().use { socket ->
            socket.soTimeout = 300
            browse(socket, group, multicastPort, records)
        }
        var printers = DnsSd.assemblePrinters(records)
        if (printers.none { it.address != null }) {
            // Phase 2: join the multicast group and listen for multicast answers
            // (some stacks ignore the QU bit). Best-effort: binding 5353 or
            // joining may fail (port busy / Wi-Fi filtering) — then we just
            // keep whatever phase 1 found.
            runCatching {
                MulticastSocket(multicastPort).use { socket ->
                    socket.soTimeout = 300
                    wifiInterface()?.let { socket.networkInterface = it }
                    @Suppress("DEPRECATION")
                    socket.joinGroup(group)
                    browse(socket, group, multicastPort, records)
                    @Suppress("DEPRECATION")
                    socket.leaveGroup(group)
                }
            }
            printers = DnsSd.assemblePrinters(records)
        }
        printers
    }

    /** PTR browse, then SRV/TXT and A follow-ups for anything unresolved. */
    private fun browse(
        socket: DatagramSocket,
        group: InetAddress,
        port: Int,
        records: MutableList<DnsRecord>,
    ) {
        fun send(name: String, type: Int) {
            val query = DnsSd.buildQuery(name, type, Random.nextInt(0x10000))
            runCatching { socket.send(DatagramPacket(query, query.size, group, port)) }
        }
        fun collect(ms: Long) {
            val deadline = System.currentTimeMillis() + ms
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                    records.addAll(DnsSd.parseMessage(packet.data.copyOf(packet.length)))
                } catch (_: SocketTimeoutException) {
                    // loop until deadline
                } catch (_: Exception) {
                    return
                }
            }
        }

        send(DnsSd.IPP_SERVICE, DnsSd.TYPE_PTR)
        collect(browseTimeoutMs)

        val instances = records
            .filter { it.type == DnsSd.TYPE_PTR && it.name.equals(DnsSd.IPP_SERVICE, ignoreCase = true) }
            .mapNotNull { it.target }
            .distinct()
        val knownSrv = records.filter { it.type == DnsSd.TYPE_SRV }.map { it.name.lowercase() }.toSet()
        val knownTxt = records.filter { it.type == DnsSd.TYPE_TXT }.map { it.name.lowercase() }.toSet()
        instances.filter { it.lowercase() !in knownSrv || it.lowercase() !in knownTxt }.forEach { instance ->
            send(instance, DnsSd.TYPE_SRV)
            send(instance, DnsSd.TYPE_TXT)
        }
        if (instances.isNotEmpty()) collect(resolveTimeoutMs)

        val knownHosts = records.filter { it.type == DnsSd.TYPE_A }.map { it.name.lowercase() }.toSet()
        records.filter { it.type == DnsSd.TYPE_SRV }
            .mapNotNull { it.target }
            .filter { it.lowercase() !in knownHosts }
            .distinct()
            .forEach { send(it, DnsSd.TYPE_A) }
        if (records.any { it.type == DnsSd.TYPE_SRV }) collect(resolveTimeoutMs)
    }

    private fun wifiInterface(): NetworkInterface? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
        fun usable(iface: NetworkInterface): Boolean = runCatching {
            iface.isUp && iface.supportsMulticast() &&
                iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
        }.getOrDefault(false)
        return interfaces.firstOrNull { it.name.startsWith("wlan") && usable(it) }
            ?: interfaces.firstOrNull { usable(it) }
    }
}
