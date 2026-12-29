package mindustry.client.proxy

import java.io.*
import java.net.*
import java.nio.*
import java.util.concurrent.*
import java.util.concurrent.ThreadLocalRandom

/** Looks up names through the proxy, so that neither the names nor this computer's address are visible to the usual DNS server. */
object ProxyDns {
    private const val A = 1
    private const val AAAA = 28
    private const val SRV = 33
    private const val CACHE_TIME = 5 * 60 * 1000L
    private const val ATTEMPT_TIMEOUT = 2000
    private val servers = arrayOf("1.1.1.1", "8.8.8.8").map { InetSocketAddress(InetAddress.getByName(it), 53) }
    private val cache = ConcurrentHashMap<String, Cached>()

    private class Cached(val address: InetAddress, val time: Long = System.currentTimeMillis())
    class Service(val priority: Int, val weight: Int, val port: Int, val target: String)

    /** @throws UnknownHostException if there is no such name */
    fun resolve(udp: UdpAssociation, host: String): InetAddress {
        literal(host)?.let { return it }
        cache[host]?.let { if (System.currentTimeMillis() - it.time < CACHE_TIME) return it.address }
        for (type in intArrayOf(A, AAAA)) {
            val size = if (type == A) 4 else 16
            val ip = query(udp, host, type) { data, length -> if (length == size) ByteArray(size).also(data::get) else null }.firstOrNull() ?: continue
            return InetAddress.getByAddress(host, ip).also { cache[host] = Cached(it) }
        }
        throw UnknownHostException(host)
    }

    /** @return the servers behind a name like `_service._protocol.name`, best one first */
    fun services(udp: UdpAssociation, name: String): List<Service> = query(udp, name, SRV) { data, _ ->
        Service(data.short.toInt() and 0xFFFF, data.short.toInt() and 0xFFFF, data.short.toInt() and 0xFFFF, readName(data))
    }.sortedWith(compareBy({ it.priority }, { -it.weight }))

    fun clearCache() = cache.clear()

    /** @return the address if [host] is an IP already. Never looks anything up. */
    fun literal(host: String): InetAddress? =
        if (':' in host || host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) try { InetAddress.getByName(host) } catch (_: UnknownHostException) { null }
        else null

    private fun <T : Any> query(udp: UdpAssociation, name: String, type: Int, read: (ByteBuffer, Int) -> T?): List<T> {
        val id = ThreadLocalRandom.current().nextInt(0x10000).toShort()
        val request = encode(name, type, id)
        for (server in servers) {
            udp.send(server, request)
            val end = System.currentTimeMillis() + ATTEMPT_TIMEOUT
            try {
                while (true) {
                    val left = (end - System.currentTimeMillis()).toInt()
                    if (left <= 0) break
                    val response = udp.receive(left)
                    if (response.remaining() < 12 || response.getShort(0) != id) continue // An answer to an earlier attempt
                    return try { decode(response, type, read) } catch (e: RuntimeException) { throw IOException("Invalid DNS response", e) }
                }
            } catch (_: SocketTimeoutException) {}
        }
        throw ProxyException("Looking up $name through the proxy failed. Does the proxy support UDP?")
    }

    private fun encode(name: String, type: Int, id: Short): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeShort(id.toInt())
        out.writeShort(0x0100) // Recursion wanted
        out.writeShort(1) // Questions
        repeat(3) { out.writeShort(0) }
        for (part in name.trimEnd('.').split('.')) {
            val label = part.toByteArray()
            if (label.isEmpty() || label.size > 63) throw UnknownHostException(name)
            out.writeByte(label.size)
            out.write(label)
        }
        out.writeByte(0)
        out.writeShort(type)
        out.writeShort(1) // Internet
        return bytes.toByteArray()
    }

    private fun <T : Any> decode(data: ByteBuffer, type: Int, read: (ByteBuffer, Int) -> T?): List<T> {
        val questions = data.getShort(4).toInt() and 0xFFFF
        val answers = data.getShort(6).toInt() and 0xFFFF
        data.position(12)
        repeat(questions) { readName(data); data.position(data.position() + 4) }
        val found = ArrayList<T>()
        repeat(answers) {
            readName(data)
            val answerType = data.short.toInt() and 0xFFFF
            data.position(data.position() + 6) // Class and time to live
            val length = data.short.toInt() and 0xFFFF
            val next = data.position() + length
            if (answerType == type) read(data, length)?.let(found::add) // Others are aliases on the way to the wanted record
            data.position(next)
        }
        return found
    }

    /** Reads a name, which may end in a pointer to an earlier part of the message, and leaves the position behind it. */
    private fun readName(data: ByteBuffer): String {
        val name = StringBuilder()
        var after = -1
        var jumps = 0
        while (true) {
            val length = data.get().toInt() and 0xFF
            if (length == 0) break
            if (length and 0xC0 == 0xC0) {
                val target = (length and 0x3F shl 8) or (data.get().toInt() and 0xFF)
                if (after == -1) after = data.position()
                if (++jumps > 20) throw IllegalArgumentException("Endless name")
                data.position(target)
            } else {
                if (name.isNotEmpty()) name.append('.')
                name.append(String(ByteArray(length).also(data::get)))
            }
        }
        if (after != -1) data.position(after)
        return name.toString()
    }
}
