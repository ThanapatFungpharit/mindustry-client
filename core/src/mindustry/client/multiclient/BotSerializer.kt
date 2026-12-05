package mindustry.client.multiclient

import arc.struct.*
import mindustry.gen.*
import mindustry.net.*
import mindustry.net.ArcNetProvider.*
import mindustry.net.Packets.*
import java.nio.*

/**
 * Packet reader for bot sessions. The server sends every bot the same world state the main client already gets (entity,
 * block and state snapshots for the whole map), and the vanilla reader decompresses and copies all of it, once per bot.
 * That allocation churn makes the main client stutter. This reader decodes only the packets [BotConnection] uses and skips
 * the rest without touching their bytes. Skipped packets come back as [Skipped].
 */
class BotSerializer : PacketSerializer() {
    /** Stands for a packet that was skipped. Never null: the TCP read loop treats null as "wait for more data". */
    object Skipped

    override fun read(byteBuffer: ByteBuffer): Any? {
        if (byteBuffer.limit() == 0) return null
        val id = byteBuffer.get(byteBuffer.position())
        if (id.toInt() == -2 || wanted.contains(id.toInt())) return super.read(byteBuffer)
        // A packet always takes up the rest of the buffer it is given (TCP limits it to the packet's length), so skip to the end
        byteBuffer.position(byteBuffer.limit())
        return Skipped
    }

    private companion object {
        val wanted = IntSet().apply {
            add(Net.getPacketId(StreamBegin()).toInt())
            add(Net.getPacketId(StreamChunk()).toInt())
            add(Net.getPacketId(KickCallPacket()).toInt())
            add(Net.getPacketId(KickCallPacket2()).toInt())
            add(Net.getPacketId(SetPositionCallPacket()).toInt())
        }
    }
}
