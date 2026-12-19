package mindustry.client.multiclient

import mindustry.Vars.*
import mindustry.content.*
import mindustry.gen.*
import mindustry.net.*
import java.nio.*

/**
 * A bot in a single player game, where there is no server to connect to: its player is added straight to the world, and
 * the packets the bot would send are carried out here, the way the server would.
 */
class LocalBotLink(private val identity: BotIdentity) : BotLink {
    override var state = BotConnection.State.CONNECTING
        private set
    override var onClose: ((String) -> Unit)? = null
    override var onSetPosition: ((Float, Float) -> Unit)? = null

    /** The bot's player, once [connect] has run. */
    var botPlayer: Player? = null
        private set
    private val buffer = FloatBuffer.allocate(4)

    override fun connect() {
        botPlayer = Player.create().also {
            it.name = identity.name
            it.color.set(player.color)
            it.team(player.team())
            it.add()
        }
        state = BotConnection.State.CONFIRMED
    }

    override fun send(packet: Packet, reliable: Boolean) {
        val p = botPlayer ?: return
        if (state == BotConnection.State.CLOSED) return
        when (packet) {
            is ClientSnapshotCallPacket -> apply(p, packet)
            is TransferInventoryCallPacket -> Call.transferInventory(p, packet.build)
            is RequestItemCallPacket -> Call.requestItem(p, packet.build, packet.item, packet.amount)
            is UnitControlCallPacket -> Call.unitControl(p, packet.unit)
            is UnitClearCallPacket -> Call.unitClear(p)
        }
    }

    /** The part of [mindustry.core.NetServer.clientSnapshot] that matters without a network, so without its checks. */
    private fun apply(p: Player, packet: ClientSnapshotCallPacket) {
        val unit = p.unit()
        val alive = !p.dead()
        val shooting = packet.shooting && !(alive && unit.isFlying && unit is Mechc)

        p.mouseX = packet.pointerX
        p.mouseY = packet.pointerY
        p.shooting = shooting
        p.boosting = packet.boosting && !(alive && (unit.type.flying || !unit.type.canBoost))
        if (!alive) return

        if (p.isBuilder) {
            unit.clearBuilding()
            unit.updateBuilding(packet.building)
            packet.plans?.forEach {
                val tile = world.tile(it.x, it.y) ?: return@forEach
                // Skip the ones already done
                val done = if (it.breaking) tile.block() === Blocks.air
                    else tile.block() === it.block && (!it.block.rotate || tile.build?.rotation == it.rotation)
                if (!done) unit.plans().addLast(it)
            }
        }

        unit.controlWeapons(shooting, shooting)
        unit.aim(packet.pointerX, packet.pointerY, true)
        unit.mineTile = packet.mining

        if (packet.dead || unit.id != packet.unitID) return
        unit.vel.set(packet.xVelocity, packet.yVelocity).limit(unit.speed())
        // Another player's unit is interpolated, so its position must arrive as sync data
        buffer.clear()
        if (unit is Mechc) buffer.put(packet.baseRotation)
        buffer.put(packet.rotation).put(packet.x).put(packet.y)
        buffer.flip()
        unit.readSyncManual(buffer)
    }

    override fun close(reason: String) {
        if (state == BotConnection.State.CLOSED) return
        state = BotConnection.State.CLOSED
        botPlayer?.remove()
        onClose?.invoke(reason)
    }
}
