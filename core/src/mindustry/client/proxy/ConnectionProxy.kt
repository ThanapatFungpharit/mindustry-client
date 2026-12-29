package mindustry.client.proxy

import arc.*
import arc.net.Client
import arc.util.*
import java.io.*
import java.net.*
import java.nio.*

/**
 * Sends the connections to game servers through the player's own SOCKS5 proxy: joining, pings, CLaJ rooms and helper bots.
 * If the proxy fails, so does the connection. It never falls back to a direct one, which would reveal the player's address.
 */
object ConnectionProxy {
    const val DEFAULT_PORT = 1080

    /** Whether connections to [host] have to use the proxy. Local ones never do, the proxy couldn't reach them. */
    @JvmStatic
    fun handles(host: String): Boolean {
        if (!Core.settings.getBool("proxy-enabled")) return false
        ProxyDns.literal(host)?.let { return !it.isPrivate() }
        val name = host.trimEnd('.').lowercase()
        return '.' in name && !name.endsWith(".local") && !name.endsWith(".lan") && !name.endsWith(".localhost")
    }

    private fun setting(name: String) = Core.settings.getString(name).trim()

    private fun configured(): Socks5 {
        val host = setting("proxy-address")
        val port = setting("proxy-port").let { if (it.isEmpty()) DEFAULT_PORT else it.toIntOrNull() ?: 0 }
        if (host.isEmpty() || port !in 1..65535) throw ProxyException("The connection proxy is turned on, but its address or port is not valid")
        return Socks5(host, port, setting("proxy-user"), Core.settings.getString("proxy-password"))
    }

    /** @return a tunnel to connect to in place of the server, or null if the connection should be direct */
    @JvmStatic
    fun open(host: String, port: Int): ProxyTunnel? =
        if (handles(host)) ProxyTunnel(configured()) { InetSocketAddress(ProxyDns.resolve(it, host), port) } else null

    /** Connects [client] to [tunnel], or directly to the server if that is null. */
    @JvmStatic
    fun connect(client: Client, tunnel: ProxyTunnel?, host: String, port: Int) {
        if (tunnel == null) {
            client.connect(5000, host, port, port)
            return
        }
        try {
            client.connect(5000, InetAddress.getLoopbackAddress(), tunnel.port, tunnel.port)
        } catch (e: Throwable) {
            tunnel.close()
            throw e
        }
    }

    @JvmStatic
    fun connect(client: Client, host: String, port: Int) = connect(client, open(host, port), host, port)

    /** Receives the answer to a ping: its delay in ms, the server's address and port, and the data. */
    fun interface PingResult<T> { fun get(ping: Int, address: InetAddress, port: Int, data: ByteBuffer): T }

    /** Pings a server through the proxy. @param findService whether to look for the server's real address in the DNS if it doesn't answer at this one */
    @JvmStatic
    fun <T> ping(host: String, port: Int, timeout: Int, findService: Boolean, result: PingResult<T>): T = configured().associate().use { udp ->
        fun ping(host: String, port: Int): T {
            val target = InetSocketAddress(ProxyDns.resolve(udp, host), port)
            val start = Time.millis()
            udp.send(target, byteArrayOf(-2, 1))
            val data = udp.receive(timeout)
            return result.get(Time.timeSinceMillis(start).toInt(), target.address, port, data)
        }

        try {
            ping(host, port)
        } catch (e: ProxyException) {
            throw e
        } catch (e: IOException) {
            if (findService && ProxyDns.literal(host) == null) for (service in ProxyDns.services(udp, "_mindustry._tcp.$host")) {
                try { return@use ping(service.target, service.port) } catch (_: IOException) {}
            }
            throw e
        }
    }

    /** Checks that both protocols get through, whether or not the proxy is turned on. @return the ping to the proxy in ms, which it adds to that of servers */
    fun test(): Int {
        val socks = configured()
        val start = Time.millis()
        val udp = socks.associate()
        // Connecting, greeting (and login) and the request each take one round trip
        val trips = if (setting("proxy-user").isEmpty()) 3 else 4
        val ping = (Time.timeSinceMillis(start) / trips).toInt()
        udp.use {
            ProxyDns.clearCache()
            ProxyDns.resolve(it, "one.one.one.one")
        }
        socks.connect(InetSocketAddress(InetAddress.getByName("1.1.1.1"), 443)).close()
        return ping
    }
}
