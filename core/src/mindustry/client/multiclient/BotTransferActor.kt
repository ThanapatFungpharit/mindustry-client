package mindustry.client.multiclient

import arc.util.*
import mindustry.client.ClientVars.*
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.type.*

/**
 * Lets a bot run its own [AutoTransfer]: with the bot's unit, through the bot's connection, and against the bot's own
 * server rate limit, counted here the same way the main client counts its own (same window and limit settings), and its
 * own deposit limit, which the bot's other deposits (errands, mining trips) count against too.
 */
class BotTransferActor(private val bot: BotPlayer) : AutoTransfer.Actor {
    private var windowStart = 0L
    private var used = 0

    override val deposits = DepositLimiter()

    override fun unit() = bot.shadow

    // The server's inventory updates are for the bot's real unit, which the shadow copies
    override fun unitId() = bot.realUnitId

    override fun transferInventory(build: Building) {
        use()
        bot.connection.send(TransferInventoryCallPacket().apply { this.build = build }, true)
    }

    override fun requestItem(build: Building, item: Item, amount: Int) {
        use()
        bot.connection.send(RequestItemCallPacket().apply { this.build = build; this.item = item; this.amount = amount }, true)
    }

    // Leave one action spare, like the main client
    override fun canAct(): Boolean {
        roll()
        return used < ratelimitMax - 1
    }

    private fun use() {
        roll()
        used++
    }

    private fun roll() {
        if (Time.timeSinceMillis(windowStart) > (ratelimitSeconds * 1000).toLong()) {
            windowStart = Time.millis()
            used = 0
        }
    }
}
