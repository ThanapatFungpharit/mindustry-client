package mindustry.client.proxy

import java.io.*
import java.net.*
import java.nio.*

/** A problem with the proxy itself rather than with the server behind it. The message is shown to the player as it is. */
class ProxyException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** A SOCKS5 proxy (RFC 1928) with optional username and password (RFC 1929). All functions block. */
class Socks5(private val host: String, private val port: Int, private val user: String = "", private val password: String = "") {

    /** Opens a TCP connection to [target] through the proxy. */
    fun connect(target: InetSocketAddress): Socket = open { socket ->
        request(socket, CONNECT, target)
        socket.soTimeout = 0
        socket
    }

    /** Opens a way to send UDP packets through the proxy. */
    fun associate(): UdpAssociation = open { control ->
        val bound = request(control, ASSOCIATE, InetSocketAddress(InetAddress.getByAddress(ByteArray(4)), 0))
        control.soTimeout = 0
        // Proxies often answer with a wildcard or with their address inside a private network: the packets go to the proxy we know then
        val unusable = bound.address.isAnyLocalAddress || (bound.address.isPrivate() && !control.inetAddress.isPrivate())
        UdpAssociation(control, InetSocketAddress(if (unusable) control.inetAddress else bound.address, bound.port))
    }

    private fun <T> open(use: (Socket) -> T): T {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            try {
                socket.connect(InetSocketAddress(host, port), TIMEOUT)
            } catch (e: IOException) {
                throw ProxyException("Could not reach the proxy at $host:$port")
            }
            socket.soTimeout = TIMEOUT
            try {
                greet(socket)
                return use(socket)
            } catch (e: SocketTimeoutException) {
                throw ProxyException("The proxy did not answer in time")
            } catch (e: EOFException) {
                throw ProxyException("The proxy closed the connection. Is it a SOCKS5 proxy?")
            } catch (e: SocketException) {
                throw ProxyException("The connection to the proxy was lost")
            }
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
    }

    private fun greet(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val login = user.isNotEmpty()
        socket.getOutputStream().write(if (login) byteArrayOf(VERSION, 2, NO_LOGIN, LOGIN) else byteArrayOf(VERSION, 1, NO_LOGIN))
        if (input.readByte() != VERSION) throw ProxyException("This is not a SOCKS5 proxy")
        when (input.readByte()) {
            NO_LOGIN -> {}
            LOGIN -> {
                if (!login) throw ProxyException("The proxy requires a login")
                val name = user.toByteArray()
                val pass = password.toByteArray()
                if (name.size > 255 || pass.size > 255) throw ProxyException("The proxy login is too long")
                socket.getOutputStream().write(byteArrayOf(1, name.size.toByte(), *name, pass.size.toByte(), *pass))
                input.readByte()
                if (input.readByte() != 0.toByte()) throw ProxyException("The proxy rejected the login")
            }
            else -> throw ProxyException(if (login) "The proxy does not support this kind of login" else "The proxy requires a login")
        }
    }

    /** @return the address the proxy answers with */
    private fun request(socket: Socket, command: Byte, target: InetSocketAddress): InetSocketAddress {
        socket.getOutputStream().write(byteArrayOf(VERSION, command, 0) + encode(target))
        val input = DataInputStream(socket.getInputStream())
        input.readByte()
        val reply = input.readByte().toInt()
        input.readByte()
        if (reply != 0) throw ProxyException(when (reply) {
            2 -> "The proxy does not allow this connection"
            3, 4 -> "The proxy can't reach the server"
            5 -> "The server refused the connection from the proxy"
            7 -> if (command == ASSOCIATE) "The proxy does not support UDP, which the game needs" else "The proxy can't open connections"
            else -> "The proxy failed to connect (code $reply)"
        })
        val address = when (val type = input.readByte()) {
            IPV4 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully))
            IPV6 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully))
            DOMAIN -> { // Only the proxy itself can be meant, so there is no need to look it up
                input.readFully(ByteArray(input.readUnsignedByte()))
                socket.inetAddress
            }
            else -> throw ProxyException("The proxy sent an unknown address type ($type)")
        }
        return InetSocketAddress(address, input.readUnsignedShort())
    }

    companion object {
        const val TIMEOUT = 5000
        private const val VERSION: Byte = 5
        private const val NO_LOGIN: Byte = 0
        private const val LOGIN: Byte = 2
        private const val CONNECT: Byte = 1
        private const val ASSOCIATE: Byte = 3
        private const val IPV4: Byte = 1
        private const val DOMAIN: Byte = 3
        private const val IPV6: Byte = 4

        fun encode(address: InetSocketAddress): ByteArray {
            val ip = address.address.address
            return byteArrayOf(if (ip.size == 4) IPV4 else IPV6, *ip, (address.port shr 8).toByte(), address.port.toByte())
        }

        /** @return how long the header in front of a UDP packet's data is, or -1 if the packet isn't usable */
        fun headerLength(data: ByteArray, length: Int): Int {
            if (length < 5 || data[2] != 0.toByte()) return -1 // Fragments are optional in the protocol and nobody sends them
            val header = 6 + when (data[3]) {
                IPV4 -> 4
                IPV6 -> 16
                DOMAIN -> 1 + (data[4].toInt() and 0xFF)
                else -> return -1
            }
            return if (header <= length) header else -1
        }
    }
}

/** UDP packets through a proxy. It lasts as long as the proxy keeps the [control] connection open. */
class UdpAssociation(private val control: Socket, relay: InetSocketAddress) : Closeable {
    private val socket = DatagramSocket()
    private val received = DatagramPacket(ByteArray(65535), 65535)

    init {
        try {
            socket.connect(relay)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    fun send(target: InetSocketAddress, data: ByteArray, length: Int = data.size) {
        val header = Socks5.encode(target)
        val packet = ByteArray(3 + header.size + length)
        header.copyInto(packet, 3)
        data.copyInto(packet, 3 + header.size, 0, length)
        socket.send(DatagramPacket(packet, packet.size))
    }

    /** Waits for a packet. The buffer is reused by the next call. Only one thread may receive. @param timeout in ms, 0 to wait forever */
    fun receive(timeout: Int = 0): ByteBuffer {
        val end = System.nanoTime() + timeout * 1_000_000L
        while (true) {
            if (timeout > 0) {
                val left = ((end - System.nanoTime()) / 1_000_000L).toInt()
                if (left <= 0) throw SocketTimeoutException("Receive timed out")
                socket.soTimeout = left
            } else socket.soTimeout = 0
            received.length = received.data.size
            socket.receive(received)
            val header = Socks5.headerLength(received.data, received.length)
            if (header != -1) return ByteBuffer.wrap(received.data, header, received.length - header).slice()
        }
    }

    /** Blocks until the proxy ends the association. */
    fun awaitEnd() {
        try {
            while (control.getInputStream().read() != -1) { /* Nothing is supposed to arrive */ }
        } catch (_: IOException) {}
    }

    override fun close() {
        control.close()
        socket.close()
    }
}

/** Whether this is an address on this computer or in the local network, which a proxy elsewhere can't reach. */
fun InetAddress.isPrivate() = isAnyLocalAddress || isLoopbackAddress || isSiteLocalAddress || isLinkLocalAddress || isMulticastAddress ||
    (this is Inet6Address && address[0].toInt() and 0xFE == 0xFC)
