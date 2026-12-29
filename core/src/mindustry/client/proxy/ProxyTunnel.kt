package mindustry.client.proxy

import arc.util.*
import java.io.*
import java.net.*

/**
 * A port on this computer that leads to [target] through the proxy, for a single connection.
 * The network library can only connect directly, so it connects to this instead. TCP and UDP use the same [port], as on a server.
 */
class ProxyTunnel(socks: Socks5, resolve: (UdpAssociation) -> InetSocketAddress) : Closeable {
    private val udp = socks.associate()
    /** The real address of the server. */
    val target: InetSocketAddress
    private val remote: Socket
    private val listener: ServerSocket
    private val localUdp: DatagramSocket
    @Volatile private var local: Socket? = null
    /** Where the game's UDP packets come from, known once it sent one. */
    @Volatile private var game: SocketAddress? = null
    @Volatile private var closed = false
    val port get() = listener.localPort

    init {
        var tcp: Socket? = null
        try {
            target = resolve(udp)
            tcp = socks.connect(target)
            remote = tcp
            val (l, u) = bind()
            listener = l
            localUdp = u
        } catch (e: Throwable) {
            tcp?.close()
            udp.close()
            throw e
        }
        Threads.daemon("Proxy TCP out", ::tcpOut)
        Threads.daemon("Proxy UDP out", ::udpOut)
        Threads.daemon("Proxy UDP in", ::udpIn)
        Threads.daemon("Proxy control") { udp.awaitEnd(); close() }
    }

    /** Finds a port that is free for both protocols. */
    private fun bind(): Pair<ServerSocket, DatagramSocket> {
        val loopback = InetAddress.getLoopbackAddress()
        repeat(20) {
            val tcp = ServerSocket(0, 1, loopback)
            try {
                return tcp to DatagramSocket(tcp.localPort, loopback)
            } catch (_: SocketException) {
                tcp.close()
            }
        }
        throw IOException("No free port for the proxy tunnel")
    }

    private fun tcpOut() {
        try {
            listener.soTimeout = Socks5.TIMEOUT
            val socket = listener.accept()
            local = socket
            listener.close()
            socket.tcpNoDelay = true
            if (closed) return
            Threads.daemon("Proxy TCP in") { tcpIn(socket) }

            val buffer = ByteArray(16384)
            var writable = true
            while (true) {
                val read = socket.getInputStream().read(buffer)
                if (read == -1) break
                // Keep reading once the server is gone: closing now could discard its last message, such as the reason for a kick
                if (writable) try { remote.getOutputStream().write(buffer, 0, read) } catch (_: IOException) { writable = false }
            }
        } catch (_: IOException) {
        } finally {
            close()
        }
    }

    private fun tcpIn(socket: Socket) {
        try {
            val buffer = ByteArray(16384)
            while (true) {
                val read = remote.getInputStream().read(buffer)
                if (read == -1) break
                socket.getOutputStream().write(buffer, 0, read)
            }
        } catch (_: IOException) {}
        try { socket.shutdownOutput() } catch (_: IOException) {} // The game closes its side in response, which ends tcpOut
    }

    private fun udpOut() {
        val packet = DatagramPacket(ByteArray(65535), 65535)
        while (!closed) try {
            packet.length = packet.data.size
            localUdp.receive(packet)
            if (game == null) game = packet.socketAddress
            if (packet.socketAddress == game) udp.send(target, packet.data, packet.length)
        } catch (_: IOException) { pause() }
    }

    private fun udpIn() {
        while (!closed) try {
            val data = udp.receive()
            game?.let { localUdp.send(DatagramPacket(data.array(), data.arrayOffset() + data.position(), data.remaining(), it)) }
        } catch (_: IOException) { pause() }
    }

    /** Single UDP errors are harmless, such as a packet that is too large. This keeps lasting ones from using up a core. */
    private fun pause() {
        if (!closed) Threads.sleep(10)
    }

    override fun close() {
        closed = true
        listener.close()
        localUdp.close()
        udp.close()
        remote.close()
        local?.close()
    }
}
