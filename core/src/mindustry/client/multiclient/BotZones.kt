package mindustry.client.multiclient

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.entities.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.ui.*
import mindustry.world.blocks.defense.turrets.*

/** What a helper bot does in its [BotZone]. */
enum class ZoneRole {
    /** Keep the item turrets supplied with ammo from the core. */
    FEED,
    /** Rebuild whatever gets destroyed. */
    REBUILD,
    /** Shoot enemies that come in. */
    GUARD
}

/** A job for one bot: do [role] within [radius] tiles of tile [x], [y], instead of helping the main player. */
data class BotZone(val role: ZoneRole, val x: Int, val y: Int, val radius: Int) {
    val center get() = Vec2(x * tilesize.toFloat(), y * tilesize.toFloat())
    val worldRadius get() = radius * tilesize.toFloat()
    fun contains(wx: Float, wy: Float) = arc.math.Mathf.within(x * tilesize.toFloat(), y * tilesize.toFloat(), wx, wy, worldRadius)
}

/** The zones given to bots, by bot slot, and the presets saved for each map. The preset named [DEFAULT] loads by itself with its map. */
object BotZones {
    const val DEFAULT = "default"
    const val MAX_RADIUS = 100
    private val zones = IntMap<BotZone>()

    fun init() {
        Events.on(WorldLoadEvent::class.java) {
            if (ClientVars.syncing || !state.isGame) return@on
            zones.clear()
            load(DEFAULT)
        }
    }

    fun get(bot: BotPlayer): BotZone? = zones.get(bot.identity.slot)
    fun set(slot: Int, zone: BotZone?) { if (zone == null) zones.remove(slot) else zones.put(slot, zone) }
    fun clear() = zones.clear()

    fun describe(): String = if (zones.isEmpty) Core.bundle.get("client.zone.none") else
        zones.map { it.key }.sorted().joinToString("\n") { slot ->
            val z = zones.get(slot)
            Core.bundle.format("client.zone.entry", slot + 1, z.role.name.lowercase(), z.x, z.y, z.radius)
        }

    /** The item turrets in [zone]. */
    fun turrets(zone: BotZone): Seq<ItemTurret.ItemTurretBuild> {
        val out = Seq<ItemTurret.ItemTurretBuild>()
        for (b in player.team().data().buildings) if (b is ItemTurret.ItemTurretBuild && zone.contains(b.x, b.y)) out.add(b)
        return out
    }

    /** The enemy in [zone] closest to [unit] that it can shoot, units first. */
    fun enemy(zone: BotZone, unit: mindustry.gen.Unit): Teamc? {
        var best: Teamc? = null
        Units.nearbyEnemies(unit.team, zone.center.x, zone.center.y, zone.worldRadius) {
            if (it.isValid && it.checkTarget(unit.type.targetAir, unit.type.targetGround) && it.targetable(unit.team) && !it.inFogTo(unit.team) && (best == null || it.dst2(unit) < best!!.dst2(unit))) best = it
        }
        if (best != null || !unit.type.targetGround) return best
        return Units.findEnemyTile(unit.team, zone.center.x, zone.center.y, zone.worldRadius) { !it.inFogTo(unit.team) }
    }

    // Presets: one setting per map, one line per preset: name=slot,role,x,y,radius;...
    private fun key() = "botzones-" + state.map.plainName() + "-" + world.width() + "x" + world.height()

    private fun presets(): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in Core.settings.getString(key(), "").lines()) if ('=' in line) out[line.substringBefore('=')] = line.substringAfter('=')
        return out
    }

    private fun store(presets: Map<String, String>) = Core.settings.put(key(), presets.entries.joinToString("\n") { "${it.key}=${it.value}" })

    fun names(): Set<String> = presets().keys

    /** Names end up in the setting's own format. */
    private fun clean(name: String) = name.lowercase().filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { DEFAULT }

    fun save(name: String): String {
        val n = clean(name)
        store(presets().also { it[n] = encode() })
        return n
    }

    fun delete(name: String): Boolean {
        val all = presets()
        if (all.remove(clean(name)) == null) return false
        store(all)
        return true
    }

    fun load(name: String): Boolean {
        decode(presets()[clean(name)] ?: return false)
        return true
    }

    fun encode(): String = zones.joinToString(";") { "${it.key},${it.value.role.name.lowercase()},${it.value.x},${it.value.y},${it.value.radius}" }

    /** Replaces the zones; entries that make no sense are skipped. */
    fun decode(text: String) {
        zones.clear()
        for (entry in text.split(';')) {
            val p = entry.split(',')
            if (p.size != 5) continue
            val role = ZoneRole.entries.find { it.name.equals(p[1], true) } ?: continue
            val n = listOf(p[0], p[2], p[3], p[4]).map { it.toIntOrNull() ?: -1 }
            if (n.any { it < 0 } || n[0] >= MultiClient.MAX_BOTS) continue
            zones.put(n[0], BotZone(role, n[1], n[2], n[3].coerceIn(1, MAX_RADIUS)))
        }
    }

    fun draw() {
        if (zones.isEmpty || MultiClient.bots.isEmpty) return
        Draw.z(Layer.overlayUI)
        for (e in zones) {
            val c = e.value.center
            val color = when (e.value.role) { ZoneRole.FEED -> Pal.ammo; ZoneRole.REBUILD -> Pal.heal; ZoneRole.GUARD -> Color.scarlet }
            Drawf.dashCircle(c.x, c.y, e.value.worldRadius, color)
            Fonts.outline.draw("#${e.key + 1} ${e.value.role.name.lowercase()}", c.x, c.y + e.value.worldRadius + 6f, color, 0.25f, false, Align.center)
        }
        Draw.reset()
    }
}
