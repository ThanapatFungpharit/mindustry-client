package mindustry.client.navigation

import arc.*
import arc.math.geom.*
import arc.struct.*
import mindustry.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*

/**
 * The entities of [source] that [includes] accepts, as a list and as a tree to search by area. It is only kept up to date
 * while something asks for it: the client thread then rebuilds it once per frame. [source] belongs to the client thread.
 */
internal class ThreatIndex(private val source: ObjectSet<TurretPathfindingEntity>, private val includes: (TurretPathfindingEntity) -> Boolean) {
    private var tree = EntityTree(Rect(0f, 0f, 0f, 0f))
    /** The next [tree], filled while the current one can still be read */
    private var spare = EntityTree(Rect(0f, 0f, 0f, 0f))
    private var entities = Seq<TurretPathfindingEntity>()
    private var job = CompletableFuture.completedFuture<Seq<TurretPathfindingEntity>>(null)
    /** Frames this will still be updated for. Refilled by every read from the main thread */
    private var framesWanted = AtomicInteger(0)
    private var lastFrame = 0L

    /** Fits the trees to the loaded world. */
    fun resize() {
        tree = EntityTree(Vars.world.getQuadBounds(Rect()))
        spare = EntityTree(Vars.world.getQuadBounds(Rect()))
    }

    /** Thread safe */
    fun all(): Seq<TurretPathfindingEntity> {
        refresh()
        return entities
    }

    /** Thread safe */
    fun tree(): EntityTree {
        refresh()
        return tree
    }

    /** Called every frame from the main thread. */
    fun update() {
        if (!job.isDone || framesWanted.get() <= 0) return
        if (framesWanted.get() == 1) entities.set(job.get())
        job = clientThread.submit { rebuild(true) }
        framesWanted.decrementAndGet()
    }

    private fun refresh() {
        if (Thread.currentThread().name == "main") {
            if (framesWanted.get() <= 0) clientThread.submit { rebuild() }.get()
            framesWanted.set(2)
        } else rebuild()
    }

    /** Client thread only */
    private fun rebuild(force: Boolean = false): Seq<TurretPathfindingEntity> {
        if ((force || framesWanted.get() <= 0) && Core.graphics.frameId > lastFrame) { // Once per frame
            lastFrame = Core.graphics.frameId
            val next = spare
            entities = Seq()
            next.use {
                clear()
                for (ent in source) {
                    if (includes(ent)) {
                        insert(ent)
                        entities.add(ent)
                    }
                }
            }
            spare = tree
            tree = next
        }
        return entities
    }
}
