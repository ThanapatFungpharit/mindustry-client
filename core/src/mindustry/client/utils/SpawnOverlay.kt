package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.ai.*
import mindustry.client.ClientVars.*
import mindustry.content.*
import mindustry.game.*
import mindustry.graphics.*
import mindustry.world.*
import mindustry.world.meta.*

/** Where waves come from: the paths to the core from each spawn, and our buildings inside the enemy drop zones. */
object SpawnOverlay {
    private val timer = Interval(2)
    private val groundTiles = Seq<Tile>()
    private val navalTiles = Seq<Tile>()
    /** World x/y pairs */
    private val flyerSpawns = FloatSeq()
    /** Cached ground spawn path polylines: world x/y pairs, with [groundPathEnds] marking where each path ends */
    private val groundPathPoints = FloatSeq()
    private val groundPathEnds = IntSeq()

    fun init() {
        Events.on(EventType.WorldLoadEvent::class.java) {
            groundTiles.clear()
            navalTiles.clear()
            flyerSpawns.clear()
            groundPathPoints.clear()
            groundPathEnds.clear()
        }
    }

    fun drawPaths() {
        if (spawnTime < 0 && spawner.spawns.size < 50) { // FINISHME: Repetitive code, squash down
            Draw.color(state.rules.waveTeam.color)
            if (timer.get(1, 1 * 60F)) { // Cache the start points and the paths as walking the flow field every frame is expensive. FINISHME: Should this actually use spawnTime?
                groundTiles.clear()
                flyerSpawns.clear()
                spawner.eachGroundSpawn { x, y -> groundTiles.add(world.tile(x, y) ?: return@eachGroundSpawn) }
                spawner.eachFlyerSpawn(flyerSpawns::add) // FINISHME: Add a path for each unit type? Also add this to the non line based path drawing
                groundPathPoints.clear()
                groundPathEnds.clear()
                val field = pathfinder.getField(state.rules.waveTeam, Pathfinder.costGround, Pathfinder.fieldCore)
                for (t in groundTiles) {
                    var target = t
                    groundPathPoints.add(target.drawx(), target.drawy())
                    while(target != pathfinder.getTargetTile(target, field).also { target = it }) {
                        groundPathPoints.add(target.drawx(), target.drawy())
                    }
                    groundPathEnds.add(groundPathPoints.size)
                }
            }
            var start = 0
            for (i in 0..<groundPathEnds.size) {
                val end = groundPathEnds.get(i)
                Lines.beginLine()
                for (j in start..<end step 2) Lines.linePoint(groundPathPoints.get(j), groundPathPoints.get(j + 1))
                Lines.endLine()
                start = end
            }

            Draw.alpha(.5F)
            for (i in 0..<flyerSpawns.size step 2) { // Draw air paths FINISHME: Instead of direct path to core, we should check the types of all existing and upcoming units and draw a path for each of their main targets. See FlyingAI.findMainTarget
                val target = Geometry.findClosest(flyerSpawns.get(i), flyerSpawns.get(i+1), indexer.getEnemy(state.rules.waveTeam, BlockFlag.core))
                if (target != null) Lines.line(flyerSpawns.get(i), flyerSpawns.get(i+1), target.x, target.y)
            }
        } else if (spawnTime != 0f && travelTime != 0f && spawner.spawns.size < 50 && timer.get(0, travelTime)) {
            if (timer.get(1, spawnTime)) {
                spawner.eachGroundSpawn { x, y -> groundTiles.add(world.tile(x, y) ?: run { Log.debug("Invalid ground tile at $x $y"); return@eachGroundSpawn }) }
                spawner.eachGroundSpawn { x, y -> navalTiles.add(world.tile(x, y) ?: run { Log.debug("Invalid naval tile at $x $y"); return@eachGroundSpawn }) }
            }
//            if (timer.get(1, spawnTime)) groundTiles.addAll(spawner.spawns)
            val groundField = pathfinder.getField(state.rules.waveTeam, Pathfinder.costGround, Pathfinder.fieldCore)
            val navalField = pathfinder.getField(state.rules.waveTeam, Pathfinder.costNaval, Pathfinder.fieldCore)
            for (i in groundTiles.size - 1 downTo 0) {
                val t = groundTiles.get(i)
                val target = pathfinder.getTargetTile(t, groundField)
                if (target != t) groundTiles.set(i, target) else groundTiles.remove(i)
                Fx.healBlock.at(t.worldx(), t.worldy(), 1f, Team.crux.color)
            }

            for (i in navalTiles.size - 1 downTo 0) {
                val t = navalTiles.get(i)
                val target = pathfinder.getTargetTile(t, navalField)
                if (target != t) navalTiles.set(i, target) else navalTiles.remove(i)
                Fx.healBlock.at(t.worldx(), t.worldy(), 1f, Team.blue.color)
            }
        }
    }

    /** Highlights our buildings that stand in an enemy drop zone, where they get destroyed. */
    fun drawDropZones() {
        val bounds = Core.camera.bounds(Tmp.r3).grow(tilesizeF)
        if (state.hasSpawns() && !CustomMode.defense()) {
            val intRad = Mathf.floor(state.rules.dropZoneRadius / tilesize)
            val rad2 = intRad * intRad
            val worldRad = tilesize * intRad.toFloat()
            val cull = worldRad + tilesize * 8f // Leave room for large buildings poking out of the drop zone
            val team = player.team()
            val color = Tmp.c1.set(Color.red).a(Mathf.absin(4f, 1f))
            spawner.spawns.forEach { s ->
                val sx = s.x.toInt()
                val sy = s.y.toInt()
                if (!bounds.overlaps(s.worldx() - cull, s.worldy() - cull, cull * 2, cull * 2)) return@forEach
                indexer.eachBlock(team, s.worldx(), s.worldy(), worldRad, { true }) {
                    // Distance from the spawn to the nearest tile of the building's footprint, no per-tile iteration needed
                    val size = it.block.size
                    val x0 = it.tile.x + it.block.sizeOffset
                    val y0 = it.tile.y + it.block.sizeOffset
                    val dx = sx.coerceIn(x0, x0 + size - 1) - sx
                    val dy = sy.coerceIn(y0, y0 + size - 1) - sy
                    if (dx * dx + dy * dy < rad2) Drawf.selected(it, color)
                }
            }
        }
    }
}
