package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.navigation.*
import mindustry.game.EventType.*
import mindustry.graphics.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.*

/** Marks the team's item turrets that are low on ammo, or that fire something much weaker than what the core has in stock. */
object AmmoOverlay {
    /** Ammo is poor when the core has another type that does more than this many times its damage. */
    private const val POOR_FACTOR = 1.6f
    /** The core needs this much of a better ammo for it to count. */
    private const val BETTER_STOCK = 200

    private val low = Seq<ItemTurret.ItemTurretBuild>(false)
    private val poor = ObjectMap<ItemTurret.ItemTurretBuild, Item>()
    private val timer = Interval()
    val lowCount get() = low.size

    fun init() {
        Events.on(WorldLoadEvent::class.java) { low.clear(); poor.clear() }
    }

    private fun active() = Core.settings.getBool("ammooverlay") && state.isGame && player != null

    fun update() {
        if (!active()) {
            low.clear()
            poor.clear()
            return
        }
        if (timer.get(30f)) scan(Core.settings.getInt("ammooverlay-threshold", 25) / 100f)
    }

    fun scan(threshold: Float) {
        low.clear()
        poor.clear()
        val core = player.team().core()
        for (b in player.team().data().buildings) {
            if (b !is ItemTurret.ItemTurretBuild || b.cheating()) continue
            if (TurretFeeder.fill(b) < threshold) low.add(b)
            else if (core != null) betterAmmo(b) { core.items[it] >= BETTER_STOCK }?.let { poor.put(b, it) }
        }
    }

    /** An ammo [available] allows that is much stronger than what [t] is firing, or null. */
    fun betterAmmo(t: ItemTurret.ItemTurretBuild, available: (Item) -> Boolean): Item? {
        val current = t.peekAmmo() ?: return null
        val item = TurretFeeder.bestAmmo(t, available) ?: return null
        val best = (t.block as ItemTurret).ammoTypes[item]
        return item.takeIf { best !== current && best.estimateDPS() * best.reloadMultiplier > current.estimateDPS() * current.reloadMultiplier * POOR_FACTOR }
    }

    /** Starts carrying ammo to every turret that is low now. */
    fun refill() {
        if (low.isEmpty) player.sendMessage(Core.bundle.get("client.refill.none"))
        else Navigation.follow(RefillPath(low.copy()))
    }

    fun draw() {
        if (low.isEmpty && poor.isEmpty) return
        val bounds = Core.camera.bounds(Tmp.r3).grow(tilesize * 4f)
        for (t in low) {
            if (!t.isValid || !bounds.contains(t.x, t.y)) continue
            val half = t.hitSize() / 2f
            val fill = Mathf.clamp(TurretFeeder.fill(t))
            Draw.color(if (t.hasAmmo()) Color.orange else Color.scarlet, 0.6f + Mathf.absin(4f, 0.4f))
            Lines.stroke(1f)
            Lines.square(t.x, t.y, half + 1f)
            Draw.color(Pal.darkerGray, 0.8f)
            Fill.rect(t.x, t.y - half, half * 1.8f, 2f)
            Draw.color(Pal.ammo)
            Fill.rect(t.x - half * 0.9f * (1f - fill), t.y - half, half * 1.8f * fill, 2f)
        }
        for (e in poor) { // The ammo it should be using instead
            val t = e.key
            if (!t.isValid || !bounds.contains(t.x, t.y)) continue
            val corner = t.hitSize() / 2f - 2f
            Draw.color(Color.yellow)
            Fill.circle(t.x + corner, t.y + corner, 3.6f)
        }
        Draw.color()
        for (e in poor) { // Separate pass: the icons are on another texture, and every switch flushes the batch
            val t = e.key
            if (!t.isValid || !bounds.contains(t.x, t.y)) continue
            val corner = t.hitSize() / 2f - 2f
            Draw.rect(e.value.uiIcon, t.x + corner, t.y + corner, 5f, 5f)
        }
        Draw.reset()
    }
}
