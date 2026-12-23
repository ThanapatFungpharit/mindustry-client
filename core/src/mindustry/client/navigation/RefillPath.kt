package mindustry.client.navigation

import arc.*
import arc.math.geom.*
import arc.struct.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.world.blocks.defense.turrets.*

/** Flies the main player between the core and [turrets] until all of them have ammo again (see [TurretFeeder]). */
class RefillPath(private val turrets: Seq<ItemTurret.ItemTurretBuild>) : Path() {
    private val feeder = TurretFeeder(AutoTransfer.Actor.Local)
    private var done = false

    init {
        addListener { feeder.reset() }
    }

    override fun setShow(show: Boolean) = Unit
    override fun getShow() = false

    override fun follow() {
        if (player.dead()) return // Continue after respawning
        val to = feeder.update(turrets)
        if (to == null) {
            if (!done) {
                val left = turrets.count { it.isValid && TurretFeeder.fill(it) < TurretFeeder.REFILL_BELOW }
                player.sendMessage(if (left == 0) Core.bundle.get("client.refill.done") else Core.bundle.format("client.refill.short", left))
            }
            done = true
            return
        }
        if (!player.within(to, itemTransferRange - tilesize * 3f)) goTo(to, itemTransferRange - tilesize * 4f)
    }

    override fun progress() = if (done) 1f else 0f
    override fun reset() { done = false }
    override fun next(): Position? = null
}
