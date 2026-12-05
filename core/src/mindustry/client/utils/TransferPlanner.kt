package mindustry.client.utils

import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.*

/**
 * Mirrors the server's deposit limit for one player, so deposits are sent as soon as the server will take them and never
 * rejected. The server allows 2 deposits per window of 2 * [itemDepositCooldown][mindustry.game.Rules.itemDepositCooldown],
 * a window starting with the first deposit after the previous one ended (see [arc.util.Ratekeeper] and
 * [InputHandler.transferInventory][mindustry.input.InputHandler.transferInventory]). Two deposits can therefore go out back
 * to back, followed by a wait for the next window.
 */
class DepositLimiter {
    private var windowStart = 0L
    private var count = 0

    private fun window() = (state.rules.itemDepositCooldown * 2000).toLong()

    /** Whether a deposit sent now will be accepted, allowing [MARGIN_MS] of network jitter either way. */
    fun ready(): Boolean {
        if (!net.client() || state.rules.itemDepositCooldown <= 0f) return true
        val elapsed = Time.timeSinceMillis(windowStart)
        val window = window()
        // A second deposit near the end of a window might reach the server after it ended and open a new one there, which
        // would put the server a deposit ahead of us: only send it while it surely lands in the same window
        return elapsed > window + MARGIN_MS || (count < 2 && elapsed < window - MARGIN_MS)
    }

    /** Count a deposit that was just sent, whether or not it was checked with [ready] first (e.g. a manual one). */
    fun record() {
        val elapsed = Time.timeSinceMillis(windowStart)
        val window = window()
        when {
            elapsed > window + MARGIN_MS -> { windowStart = Time.millis(); count = 1 }
            elapsed < window - MARGIN_MS -> count++
            else -> { windowStart = Time.millis(); count = 2 } // Unclear which window the server counts it in: assume the worst of both
        }
    }

    companion object {
        const val MARGIN_MS = 90L
    }
}

/**
 * Coordinates every [AutoTransfer] running in this client (the main player's and the helper bots'), so they don't all carry
 * the same item to the same building, where only the first deposit is accepted and the rest are wasted.
 * - A *plan* says that an actor carries (or is about to carry) items for a building. Other actors count that building as
 *   that much fuller, so they pick other buildings, or other items. Plans expire unless renewed.
 * - An *in-flight* entry is a deposit or a withdrawal sent to the server but not answered yet: everyone, the sender
 *   included, counts it as done until the building's stock changes, so nobody acts twice on the same stale stock.
 * Everything runs on the main thread.
 */
object TransferPlanner {
    private const val PLAN_TTL_MS = 4000L
    private const val INFLIGHT_TTL_MS = 1500L

    private class Entry {
        var owner: Any? = null
        var pos = 0
        var item: Item? = null
        var amount = 0
        var expires = 0L
        var inflight = false
        var withdraw = false
        /** For in-flight entries: the stock the building had when it was sent, -1 for plans */
        var stock = -1
    }

    private val entries = Seq<Entry>(false, 16)
    private val pool = Seq<Entry>(false, 16)

    /** The building's stock of [item] as far as transfers can tell: turrets keep ammo, not items. */
    private fun stockOf(build: Building, item: Item) = (build as? ItemTurret.ItemTurretBuild)?.totalAmmo ?: build.items?.get(item) ?: 0

    private fun add(owner: Any, build: Building, item: Item, amount: Int, inflight: Boolean, withdraw: Boolean) {
        if (amount <= 0) return
        val e = if (pool.isEmpty) Entry() else pool.pop()
        e.owner = owner
        e.pos = build.pos()
        e.item = item
        e.amount = amount
        e.inflight = inflight
        e.withdraw = withdraw
        e.stock = if (inflight) stockOf(build, item) else -1
        e.expires = Time.millis() + if (inflight) INFLIGHT_TTL_MS else PLAN_TTL_MS
        entries.add(e)
    }

    private fun free(i: Int) {
        val e = entries.remove(i)
        e.owner = null
        e.item = null
        pool.add(e)
    }

    /**
     * Drops expired entries, and in-flight ones the server has answered: a deposit once the building's stock rises above
     * the lowest it has been since (it keeps consuming meanwhile), a withdrawal once it falls below the highest.
     */
    fun prune() {
        val now = Time.millis()
        for (i in entries.size - 1 downTo 0) {
            val e = entries[i]
            val build = world.build(e.pos)
            if (now >= e.expires || build == null) { free(i); continue }
            if (!e.inflight) continue
            val stock = stockOf(build, e.item!!)
            if (if (e.withdraw) stock < e.stock else stock > e.stock) free(i)
            else e.stock = if (e.withdraw) maxOf(e.stock, stock) else minOf(e.stock, stock)
        }
    }

    /** [owner] means to carry [amount] of [item] to [build]. */
    fun plan(owner: Any, build: Building, item: Item, amount: Int) = add(owner, build, item, amount, false, false)

    /** [owner] just sent a deposit of [amount] [item] into [build]; replaces its plan for that building. */
    fun deposited(owner: Any, build: Building, item: Item, amount: Int) {
        release(owner, build, item)
        add(owner, build, item, amount, true, false)
    }

    /** [owner] just asked [build] for [amount] of [item]. */
    fun withdrew(owner: Any, build: Building, item: Item, amount: Int) = add(owner, build, item, amount, true, true)

    /** Renew [owner]'s plans, while it still carries what they are for. */
    fun renew(owner: Any) {
        val expires = Time.millis() + PLAN_TTL_MS
        entries.each { if (it.owner === owner && !it.inflight) it.expires = expires }
    }

    /** Drop [owner]'s plan for [item] in [build]. */
    fun release(owner: Any, build: Building, item: Item) {
        val pos = build.pos()
        for (i in entries.size - 1 downTo 0) {
            val e = entries[i]
            if (e.owner === owner && !e.inflight && e.pos == pos && e.item == item) free(i)
        }
    }

    /** Drop all of [owner]'s plans (in-flight entries stay until answered). */
    fun releaseAll(owner: Any) {
        for (i in entries.size - 1 downTo 0) {
            val e = entries[i]
            if (e.owner === owner && !e.inflight) free(i)
        }
    }

    /**
     * How many more items [build] should be counted as receiving: everyone's deposits in flight, and with [plans], other
     * actors' plans. With [shared], all items count, for buildings whose capacity is shared by every item they take (e.g.
     * turret ammo).
     */
    fun incoming(build: Building, item: Item, owner: Any, shared: Boolean, plans: Boolean): Int {
        val pos = build.pos()
        var sum = 0
        for (i in 0 until entries.size) {
            val e = entries[i]
            if (e.pos != pos || e.withdraw || (!shared && e.item != item) || (!e.inflight && (!plans || e.owner === owner))) continue
            sum += e.amount
        }
        return sum
    }

    /** How many [item] are being taken out of [build] by withdrawals in flight, from anyone. */
    fun outgoing(build: Building, item: Item): Int {
        val pos = build.pos()
        var sum = 0
        for (i in 0 until entries.size) {
            val e = entries[i]
            if (e.pos == pos && e.withdraw && e.item == item) sum += e.amount
        }
        return sum
    }

    fun clear() {
        while (entries.any()) free(entries.size - 1)
    }
}
