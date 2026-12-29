package client

import arc.*
import arc.net.*
import arc.net.Client
import arc.util.*
import mindustry.client.*
import mindustry.client.proxy.*
import mindustry.net.ArcNetProvider.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import test.ApplicationTests
import java.io.*
import java.net.*
import java.nio.*
import java.util.concurrent.*

/** Connections through a SOCKS5 proxy, against a small proxy that also plays the DNS server. */
class ProxyTests {
    companion object {
        @BeforeAll @JvmStatic fun launch() {
            ApplicationTests.launchApplication(false)
            ClientSettings.registerDefaults()
        }
    }

    private var proxy: FakeProxy? = null

    private fun use(proxy: FakeProxy, user: String = "", password: String = "") {
        this.proxy = proxy
        ProxyDns.clearCache()
        Core.settings.put("proxy-enabled", true)
        Core.settings.put("proxy-address", "127.0.0.1")
        Core.settings.put("proxy-port", proxy.port.toString())
        Core.settings.put("proxy-user", user)
        Core.settings.put("proxy-password", password)
    }

    @AfterEach fun reset() {
        proxy?.close()
        for (name in arrayOf("enabled", "address", "port", "user", "password")) Core.settings.remove("proxy-$name")
    }

    @Test fun localConnectionsStayDirect() {
        assertFalse(ConnectionProxy.handles("example.com")) // Off by default
        Core.settings.put("proxy-enabled", true)
        for (host in arrayOf("localhost", "127.0.0.1", "192.168.1.5", "10.0.0.1", "::1", "fd00::1", "mypc", "mypc.local")) assertFalse(ConnectionProxy.handles(host), host)
        for (host in arrayOf("example.com", "8.8.8.8", "2606:4700::1111")) assertTrue(ConnectionProxy.handles(host), host)
    }

    @Test fun joinsWithTcpAndUdp() {
        use(FakeProxy(login = "me" to "secret"), "me", "secret")
        val received = LinkedBlockingQueue<String>()
        val disconnected = CountDownLatch(1)
        val server = Server(16384, 16384, ClajSerializerForTest())
        val port = freePort()
        server.addListener(object : NetListener {
            override fun received(connection: Connection, obj: Any?) {
                if (obj !is String) return
                received.add(obj)
                if (obj == "udp") connection.sendUDP("udp back") else connection.sendTCP("$obj back")
            }
            override fun disconnected(connection: Connection, reason: DcReason) = disconnected.countDown()
        })
        server.bind(port, port)
        Threads.daemon("Test server", server)

        val client = Client(16384, 16384, ClajSerializerForTest())
        val answers = LinkedBlockingQueue<String>()
        client.addListener(object : NetListener {
            override fun received(connection: Connection, obj: Any?) { if (obj is String) answers.add(obj) }
        })
        Threads.daemon("Test client", client)
        try {
            val tunnel = ConnectionProxy.open("play.example.com", port)!!
            assertEquals("play.example.com/127.0.0.1:$port", tunnel.target.toString()) // Same as for a direct connection, the usid depends on it
            ConnectionProxy.connect(client, tunnel, "play.example.com", port) // Only succeeds with working UDP
            client.sendTCP("tcp")
            assertEquals("tcp back", answers.poll(5, TimeUnit.SECONDS))
            client.sendUDP("udp")
            assertEquals("udp back", answers.poll(5, TimeUnit.SECONDS))
            assertEquals(listOf("tcp", "udp"), received.toList())
            client.close()
            assertTrue(disconnected.await(5, TimeUnit.SECONDS), "Leaving has to reach the server")
        } finally {
            client.stop()
            server.stop()
        }
    }

    @Test fun pingFindsService() {
        use(FakeProxy())
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            proxy!!.servicePort = server.localPort
            Threads.daemon {
                val packet = DatagramPacket(ByteArray(16), 16)
                server.receive(packet)
                server.send(DatagramPacket(byteArrayOf(42), 1, packet.socketAddress))
            }
            val port = freePort()
            val found = ConnectionProxy.ping("example.com", port, 500, true) { _, address, realPort, data -> Triple(address.hostAddress, realPort, data.get()) }
            assertEquals(Triple("127.0.0.1", server.localPort, 42.toByte()), found)
        }
    }

    @Test fun failuresAreExplained() {
        use(FakeProxy(udp = false))
        assertTrue(assertThrows<ProxyException> { ConnectionProxy.open("play.example.com", 6567) }.message!!.contains("UDP"))
        proxy!!.close()
        assertThrows<ProxyException> { ConnectionProxy.open("play.example.com", 6567) } // Gone: must not connect directly

        use(FakeProxy(login = "me" to "secret"), "me", "wrong")
        assertTrue(assertThrows<ProxyException> { ConnectionProxy.open("play.example.com", 6567) }.message!!.contains("login"))

        Core.settings.put("proxy-address", "")
        assertThrows<ProxyException> { ConnectionProxy.open("play.example.com", 6567) }
    }

    @Test fun unknownNames() {
        use(FakeProxy())
        assertThrows<UnknownHostException> { ConnectionProxy.open("missing.example.com", 6567) }
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }
}

private class ClajSerializerForTest : PacketSerializer() {
    override fun write(buffer: ByteBuffer, obj: Any) {
        if (obj is String) { buffer.put(-3); val b = obj.toByteArray(); buffer.putShort(b.size.toShort()); buffer.put(b) } else super.write(buffer, obj)
    }

    override fun read(buffer: ByteBuffer): Any {
        if (buffer.get(buffer.position()) != (-3).toByte()) return super.read(buffer)
        buffer.get()
        return String(ByteArray(buffer.short.toInt()).also(buffer::get))
    }
}

/** Every name leads to 127.0.0.1, except for ones starting with "missing". */
private class FakeProxy(val udp: Boolean = true, val login: Pair<String, String>? = null) : Closeable {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port = listener.localPort
    @Volatile var servicePort = 0

    init {
        Threads.daemon("Fake proxy") {
            try { while (true) listener.accept().let { Threads.daemon { try { serve(it) } catch (_: IOException) {} finally { it.close() } } } } catch (_: IOException) {}
        }
    }

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        input.readByte()
        val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
        val method: Byte = if (login == null) 0 else 2
        if (method !in methods) { output.write(byteArrayOf(5, -1)); return }
        output.write(byteArrayOf(5, method))
        if (login != null) {
            input.readByte()
            val user = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
            val password = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
            val valid = user to password == login
            output.write(byteArrayOf(1, if (valid) 0 else 1))
            if (!valid) return
        }
        input.readByte()
        val command = input.readByte().toInt()
        input.readByte()
        val target = readAddress(input)
        if (command == 1) {
            Socket(target.address, target.port).use { remote ->
                output.write(byteArrayOf(5, 0, 0) + Socks5.encode(InetSocketAddress("0.0.0.0", 0)))
                Threads.daemon { try { remote.getInputStream().copyTo(output) } catch (_: IOException) {}; socket.close() }
                input.copyTo(remote.getOutputStream())
            }
        } else if (!udp) output.write(byteArrayOf(5, 7, 0) + Socks5.encode(InetSocketAddress("0.0.0.0", 0)))
        else DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { relay ->
            output.write(byteArrayOf(5, 0, 0) + Socks5.encode(InetSocketAddress("0.0.0.0", relay.localPort)))
            Threads.daemon { try { relay(relay) } catch (_: IOException) {} }
            input.read() // Until the client ends it
        }
    }

    private fun relay(socket: DatagramSocket) {
        var client: SocketAddress? = null
        val packet = DatagramPacket(ByteArray(65535), 65535)
        while (true) {
            packet.length = 65535
            socket.receive(packet)
            if (client == null) client = packet.socketAddress
            val data = packet.data.copyOf(packet.length)
            fun answer(from: InetSocketAddress, content: ByteArray) = (byteArrayOf(0, 0, 0) + Socks5.encode(from) + content).let { socket.send(DatagramPacket(it, it.size, client)) }
            if (packet.socketAddress != client) answer(packet.socketAddress as InetSocketAddress, data)
            else {
                val target = readAddress(DataInputStream(ByteArrayInputStream(data, 3, data.size - 3)))
                val content = data.copyOfRange(Socks5.headerLength(data, data.size), data.size)
                if (target.port == 53) answer(target, dns(content)) else socket.send(DatagramPacket(content, content.size, target))
            }
        }
    }

    private fun readAddress(input: DataInputStream): InetSocketAddress {
        val ip = ByteArray(if (input.readByte() == 1.toByte()) 4 else 16).also(input::readFully)
        return InetSocketAddress(InetAddress.getByAddress(ip), input.readUnsignedShort())
    }

    private fun dns(query: ByteArray): ByteArray {
        val type = query[query.size - 3].toInt()
        val missing = String(query, 13, 7) == "missing"
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun record(type: Int, data: ByteArray) {
            out.writeShort(0xC00C) // The name in the question
            out.writeShort(type); out.writeShort(1); out.writeInt(60); out.writeShort(data.size); out.write(data)
        }
        out.write(query, 0, 2)
        out.writeShort(0x8180); out.writeShort(1); out.writeShort(if (missing || type == 28) 0 else 2); out.writeInt(0)
        out.write(query, 12, query.size - 12)
        if (!missing && type != 28) {
            record(5, byteArrayOf(0xC0.toByte(), 0x0C)) // An alias comes first
            if (type == 1) record(1, byteArrayOf(127, 0, 0, 1))
            else record(33, byteArrayOf(0, 1, 0, 1, (servicePort shr 8).toByte(), servicePort.toByte(), 4, *"real".toByteArray(), 0xC0.toByte(), 0x0C))
        }
        return bytes.toByteArray()
    }

    override fun close() = listener.close()
}
