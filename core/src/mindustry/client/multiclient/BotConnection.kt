package mindustry.client.multiclient

import arc.*
import arc.net.*
import arc.net.Client
import arc.struct.*
import arc.util.*
import mindustry.*
import mindustry.client.*
import mindustry.client.proxy.*
import mindustry.core.*
import mindustry.gen.*
import mindustry.net.*
import mindustry.net.ArcNetProvider.*
import mindustry.net.Packets.*
import java.util.*

/**
 * A raw network session for one bot. It connects as a separate player, does the handshake by hand and drops nearly all
 * incoming traffic. The bot reads the world from the main client's copy, so it never loads its own.
 * Outgoing packets are generated `*CallPacket`s sent directly, because `Call.*` always goes through [Vars.net].
 */
class BotConnection(private val identity: BotIdentity, private val ip: String, private val port: Int) : BotLink {
    enum class State { CONNECTING, LOADING, CONFIRMED, CLOSED }

    @Volatile override var state = State.CONNECTING
        private set
    /** Called on the main thread when the session ends, with a reason. */
    override var onClose: ((String) -> Unit)? = null
    /** Called on the main thread when the server corrects the bot's position. */
    override var onSetPosition: ((Float, Float) -> Unit)? = null

    private val client = Client(16384, 32768, BotSerializer())
    private val assetStreamId = Net.getPacketId(AssetRequirementStream())
    // Network-thread only
    private var streamTotal = 0
    private var streamRead = 0
    private var streamType: Byte = 0

    override fun connect() {
        Threads.daemon("MultiClient ${identity.name}", client)
        client.addListener(object : NetListener {
            override fun connected(connection: Connection) {
                Core.app.post(::sendConnect) // Serialize on the main thread: ConnectPacket.write touches ClientVars
            }

            override fun disconnected(connection: Connection, reason: DcReason) {
                Core.app.post { close("disconnected ($reason)") }
            }

            override fun received(connection: Connection, obj: Any?) {
                when (obj) {
                    is StreamBegin -> {
                        streamTotal = obj.total; streamRead = 0; streamType = obj.type
                        if (streamTotal == 0) streamDone()
                    }
                    is StreamChunk -> {
                        streamRead += obj.data.size
                        if (streamRead >= streamTotal) streamDone()
                    }
                    // Decoding uses the static Packet.READ, so do it on the main thread. Never call handleClient: that would act on the main client.
                    is KickCallPacket -> Core.app.post { obj.handled(); close("kicked: ${obj.reason}") }
                    is KickCallPacket2 -> Core.app.post { obj.handled(); close("kicked: ${obj.reason}") }
                    is SetPositionCallPacket -> Core.app.post { obj.handled(); onSetPosition?.invoke(obj.x, obj.y) }
                    else -> {} // Dropped: the main client already receives the same world state
                }
            }
        })
        Threads.daemon("MultiClient ${identity.name} connect") {
            try {
                ConnectionProxy.connect(client, ip, port)
            } catch (e: Exception) {
                Core.app.post { close("connect failed: ${e.message}") }
            }
        }
    }

    private fun streamDone() {
        val type = streamType
        Core.app.post {
            if (state == State.CLOSED) return@post
            if (type == assetStreamId) send(RequestAssetsCallPacket().apply { ids = ShortArray(0) }, true) // Pretend every asset is cached
            else {
                send(ConnectConfirmCallPacket(), true)
                state = State.CONFIRMED
            }
        }
    }

    private fun sendConnect() {
        if (state == State.CLOSED) return
        val locale = Core.settings.getString("locale").let { if (it == "default") Locale.getDefault().toString() else it }
        val packet = ConnectPacket().apply {
            name = identity.name
            this.locale = locale
            mods = Vars.mods.getModStrings()
            mobile = Vars.mobile
            versionType = Version.type
            color = Vars.player.color.rgba()
            usid = identity.usid
            uuid = identity.uuid
        }
        val spoofed = ClientVars.spoofedBuild // ConnectPacket.write consumes this, keep it for the main client
        try {
            send(packet, true)
        } finally {
            ClientVars.spoofedBuild = spoofed
        }
        state = State.LOADING
    }

    /** Main thread only. */
    override fun send(packet: Packet, reliable: Boolean) {
        if (state == State.CLOSED || !client.isConnected) return
        try {
            if (reliable) client.sendTCP(packet) else client.sendUDP(packet)
        } catch (e: Exception) {
            Log.err("MultiClient: send failed for ${identity.name}", e)
        }
    }

    /** Main thread only. */
    override fun close(reason: String) {
        if (state == State.CLOSED) return
        state = State.CLOSED
        Threads.daemon { try { client.close() } catch (_: Exception) {} }
        onClose?.invoke(reason)
    }
}
