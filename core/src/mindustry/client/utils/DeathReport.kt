package mindustry.client.utils

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.core.*
import mindustry.game.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.world.blocks.defense.turrets.BaseTurret.*

/**
 * Keeps track of what damaged the player's unit, and explains the death in chat: the killer, the damage of the last seconds
 * by source, and the enemy turrets in range. Servers don't say who dealt damage, so it comes from the bullets seen here.
 */
object DeathReport {
    private const val WINDOW_MS = 10_000L
    private const val MAX_SOURCES = 4
    private const val MAX_TURRETS = 3

    class Hit(@JvmField val time: Long, @JvmField val source: String, @JvmField val amount: Float)

    private val hits = Seq<Hit>()
    private var unitId = -1
    private var lastHealth = 0f
    @JvmStatic var last: String? = null
        private set

    fun init() {
        Events.on(UnitDamageEvent::class.java) { e ->
            if (e.unit == null || !e.unit.isLocal) return@on
            track(e.unit)
            val now = e.unit.health + e.unit.shield
            val lost = lastHealth - now
            lastHealth = now
            if (lost > 0.01f) add(sourceName(e.bullet), lost)
        }
        Events.on(WorldLoadEvent::class.java) { hits.clear(); unitId = -1; last = null }
    }

    private fun track(unit: Unit) {
        if (unit.id == unitId) return
        unitId = unit.id
        lastHealth = unit.health + unit.shield
        hits.clear()
    }

    private fun add(source: String, amount: Float) {
        val now = Time.millis()
        hits.removeAll { now - it.time > WINDOW_MS }
        hits.add(Hit(now, source, amount))
    }

    private fun sourceName(bullet: Bullet?): String = when (val owner = bullet?.owner) {
        is Unit -> if (owner.isPlayer) "${owner.player.coloredName()}[white] (${owner.type.localizedName})" else owner.type.localizedName
        is Building -> "${owner.block.localizedName} (${owner.tileX()}, ${owner.tileY()})"
        else -> Core.bundle.get("client.deathreport.unknown")
    }

    fun update() {
        val unit = player.unit()
        if (unit == null || player.dead()) return
        if (unit.id != unitId) return track(unit)
        val now = unit.health + unit.shield
        // Health lost without a bullet that did it: fire, status effects, explosions, or a correction from the server
        if (lastHealth - now > 0.5f) add(Core.bundle.get("client.deathreport.other"), lastHealth - now)
        lastHealth = now
    }

    /** Called when the player's unit dies, while its position and the enemies around it are still known. */
    fun died(unit: Unit) {
        val now = Time.millis()
        hits.removeAll { now - it.time > WINDOW_MS }
        last = describe(unit.type.localizedName, World.toTile(unit.x), World.toTile(unit.y), hits, turretsInRange(unit))
        hits.clear()
        unitId = -1
        if (Core.settings.getBool("deathreport")) ui.chatfrag.addMsg(last).findCoords()
    }

    fun describe(unit: String, x: Int, y: Int, hits: Seq<Hit>, turrets: List<String>): String = buildString {
        append(Core.bundle.format("client.deathreport.title", unit, x, y))
        if (hits.isEmpty) append('\n').append(Core.bundle.get("client.deathreport.nohits"))
        else {
            append('\n').append(Core.bundle.format("client.deathreport.killer", hits.peek().source))
            val total = hits.sumf { it.amount }
            val sources = LinkedHashMap<String, Float>()
            hits.each { sources[it.source] = (sources[it.source] ?: 0f) + it.amount }
            for ((source, amount) in sources.entries.sortedByDescending { it.value }.take(MAX_SOURCES))
                append("\n  [white]").append(source).append("[lightgray]: ").append(Strings.autoFixed(amount, 0)).append(" (").append(Strings.autoFixed(amount / total * 100f, 0)).append("%)")
        }
        if (turrets.isNotEmpty()) append('\n').append(Core.bundle.format("client.deathreport.turrets", turrets.joinToString()))
    }

    private fun turretsInRange(unit: Unit): List<String> {
        val out = Seq<Building>()
        for (data in state.teams.present) {
            if (data.team === unit.team || data.team === Team.derelict) continue
            data.buildings.each { b ->
                if (b is BaseTurretBuild && !b.inFogTo(unit.team) && (if (unit.isFlying) b.targetAir() else b.targetGround()) && b.canShoot() && b.within(unit, b.range() + unit.hitSize / 2f)) out.add(b)
            }
        }
        out.sort { b -> b.dst2(unit) }
        val names = (0 until minOf(out.size, MAX_TURRETS)).map { out[it].let { b -> "${b.block.localizedName} (${b.tileX()}, ${b.tileY()})" } }
        return if (out.size > MAX_TURRETS) names + "+${out.size - MAX_TURRETS}" else names
    }
}
