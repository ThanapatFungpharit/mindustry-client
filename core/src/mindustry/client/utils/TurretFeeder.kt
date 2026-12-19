package mindustry.client.utils

import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.*

/**
 * Carries ammo from the core to a given set of turrets, however far apart they are ([AutoTransfer] only reaches what is
 * around the unit). It decides what to take and where to go; whoever uses it moves the unit there. Used by helper bots with
 * a feed zone and by the main player's refill run. Shares [TransferPlanner] with the auto transfers, so they split the work.
 */
class TurretFeeder(private val actor: AutoTransfer.Actor) {
    private var target: ItemTurret.ItemTurretBuild? = null
    private var lastAction = 0L

    companion object {
        /** Turrets with less ammo than this get a delivery. */
        const val REFILL_BELOW = 0.7f
        private const val TOP_UP_BELOW = 0.95f
        /** Time for the server to answer an action before the next one is decided on the resulting inventory. */
        private const val ACTION_MS = 600L
        private const val CORE_RESERVE = 20

        fun fill(t: ItemTurret.ItemTurretBuild) = t.totalAmmo.toFloat() / (t.block as ItemTurret).maxAmmo

        /** The strongest ammo for [t] that [available] allows. */
        fun bestAmmo(t: ItemTurret.ItemTurretBuild, available: (Item) -> Boolean): Item? {
            var best: Item? = null
            var bestDps = -1f
            for (e in (t.block as ItemTurret).ammoTypes) {
                val dps = e.value.estimateDPS() * e.value.reloadMultiplier
                if (dps > bestDps && available(e.key)) { best = e.key; bestDps = dps }
            }
            return best
        }

        /** Whether the core can spare [item] beyond the reserve auto transfer keeps. */
        fun spare(core: Building, item: Item) = core.items[item] - AutoTransfer.minCoreItems.coerceAtLeast(0) >= CORE_RESERVE
    }

    /** How much of [item] to bring to [t], not counting what others are bringing. */
    private fun room(t: ItemTurret.ItemTurretBuild, item: Item, unit: mindustry.gen.Unit) =
        if (!t.isValid) 0 else t.acceptStack(item, Int.MAX_VALUE, unit) - TransferPlanner.incoming(t, item, this, true, true)

    /** @return the building the unit should go to (within [itemTransferRange]), or null when there is nothing to do. */
    fun update(turrets: Seq<ItemTurret.ItemTurretBuild>): Building? {
        val unit = actor.unit()?.takeIf { !it.dead } ?: return null
        val core = unit.closestCore() ?: return null
        if (state.rules.onlyDepositCore) return null
        TransferPlanner.prune()
        TransferPlanner.renew(this)
        val ready = Time.timeSinceMillis(lastAction) > ACTION_MS && actor.canAct()
        val held = unit.stack.item
        val amount = unit.stack.amount

        if (amount > 0) {
            if (target?.let { room(it, held, unit) > 0 && fill(it) < TOP_UP_BELOW } != true) {
                // Emptiest first, but not across the map for a small difference
                target = turrets.select { room(it, held, unit) > 0 && fill(it) < TOP_UP_BELOW }.min { t -> fill(t) * 40f + t.dst(unit) / tilesize }
                TransferPlanner.releaseAll(this)
                target?.let { TransferPlanner.plan(this, it, held, minOf(amount, room(it, held, unit))) }
            }
            val to = target ?: core // Nobody wants the rest: bring it back
            if (ready && unit.within(to, itemTransferRange) && actor.deposits.ready() && to.acceptStack(held, amount, unit) > 0) {
                val accepted = to.acceptStack(held, amount, unit)
                actor.transferInventory(to)
                actor.deposits.record()
                TransferPlanner.deposited(this, to, held, accepted)
                lastAction = Time.millis()
                target = null
            }
            return to
        }

        target = null
        TransferPlanner.releaseAll(this)
        val needy = turrets.select { it.isValid && !it.cheating() && fill(it) < REFILL_BELOW }.sort { t -> fill(t) }
        for (t in needy) {
            val item = bestAmmo(t) { spare(core, it) && room(t, it, unit) > 0 } ?: continue
            if (ready && unit.within(core, itemTransferRange)) {
                var wanted = 0
                for (other in needy) if ((other.block as ItemTurret).ammoTypes.containsKey(item)) wanted += room(other, item, unit).coerceAtLeast(0)
                val take = minOf(wanted, unit.maxAccepted(item), core.items[item] - AutoTransfer.minCoreItems.coerceAtLeast(0))
                if (take <= 0) continue
                actor.requestItem(core, item, take)
                lastAction = Time.millis()
            }
            return core
        }
        return null
    }

    fun reset() {
        target = null
        TransferPlanner.releaseAll(this)
    }
}
