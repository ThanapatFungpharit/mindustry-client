package mindustry.client.multiclient

import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.type.*
import mindustry.world.*

/**
 * What MINE mode mines, and where. Items are ranked by the core stock they are heading for: the current amount plus the
 * net change over the next [HORIZON_MIN] minutes (from [CoreRates]), so an item that is low or falling fast comes first.
 * The ore for an item is the tile closest to a core that is outside every threat for the bot's unit type.
 */
object MinePlanner {
    private const val HORIZON_MIN = 2f
    /** Seconds of [CoreRates] history used for the trend. */
    private const val TREND_SECONDS = 60
    private const val CANDIDATES_REFRESH = 10f * 60f

    /** Item id * 4 + floor/wall mask -> ore positions, nearest to a core first. Rebuilt every [CANDIDATES_REFRESH] ticks. */
    private val candidates = IntMap<IntSeq>()
    private val candidateTimer = Interval()
    /** (unit type, item) -> chosen ore for this re-plan; [none] when there's no safe one. */
    private val picked = IntMap<Tile>()
    private val none = Tile(0, 0)

    /** Called on every re-plan. */
    fun refresh() {
        picked.clear()
        if (candidateTimer.get(CANDIDATES_REFRESH)) candidates.clear()
    }

    fun clear() {
        picked.clear()
        candidates.clear()
    }

    /** Items the core takes that have ore on the map, most needed first: the ones build plans are waiting for, then by stock. */
    fun rankedItems(): Seq<Item> {
        val core = player.closestCore() ?: return Seq()
        return content.items().select { (indexer.hasOre(it) || indexer.hasWallOre(it)) && core.acceptStack(it, 1, null) > 0 }
            .sort { i -> core.items.get(i) + CoreRates.rate(i, TREND_SECONDS) * HORIZON_MIN }
            .let { ranked -> ranked.select { BuildReadiness.shortages.contains(it) }.addAll(ranked.select { !BuildReadiness.shortages.contains(it) }) }
    }

    /** The ore of [item] a [type] bot should mine: safe from enemies, as close to a core as possible. */
    fun ore(item: Item, type: UnitType): Tile? {
        val key = type.id * 1024 + item.id
        picked.get(key)?.let { return it.takeIf { t -> t !== none } }
        val threats = BotThreats.get(type)
        var found: Tile? = null
        val list = sortedOres(item, type.mineFloor, type.mineWalls)
        for (i in 0 until list.size) {
            val tile = world.tile(list.items[i]) ?: continue
            if (!stillOre(tile, item) || BotThreats.at(threats, tile.worldx(), tile.worldy()) != null) continue
            found = tile
            break
        }
        picked.put(key, found ?: none)
        return found
    }

    /** The indexer drops ore under buildings and mined-out walls, but our candidate list is a few seconds old. */
    private fun stillOre(tile: Tile, item: Item) =
        if (tile.block() === Blocks.air) tile.drop() === item else tile.wallDrop() === item

    private fun sortedOres(item: Item, floor: Boolean, walls: Boolean): IntSeq {
        val key = item.id * 4 + (if (floor) 1 else 0) + (if (walls) 2 else 0)
        candidates.get(key)?.let { return it }
        val cores = player.team().cores()
        val positions = IntSeq()
        indexer.eachOre(item, floor, walls) { positions.add(it) }
        // Sort by distance to the nearest core, so trips are short
        val dst = FloatArray(positions.size)
        for (i in 0 until positions.size) {
            val p = positions.items[i]
            val x = Point2.x(p) * tilesize.toFloat()
            val y = Point2.y(p) * tilesize.toFloat()
            var best = Float.MAX_VALUE
            for (c in cores) best = Math.min(best, c.dst2(x, y))
            dst[i] = best
        }
        val order = (0 until positions.size).sortedBy { dst[it] }
        val sorted = IntSeq(positions.size)
        for (i in order) sorted.add(positions.items[i])
        candidates.put(key, sorted)
        return sorted
    }
}
