package mindustry.client.navigation

import arc.*
import arc.math.geom.*
import arc.struct.*
import mindustry.*
import mindustry.client.navigation.waypoints.*
import mindustry.game.EventType.*
import mindustry.gen.Unit
import mindustry.type.*
import kotlin.math.*

object Navigation {
    @JvmField var currentlyFollowing: Path? = null
    @JvmField var isPaused = false
    @JvmField var state = NavigationState.NONE

    @JvmField var recordedPath: WaypointPath<Waypoint>? = null

    private val ents = ObjectSet<TurretPathfindingEntity>()
    private val enemyThreats = ThreatIndex(ents) { it.entity.team() !== Vars.player.team() }
    private val allyThreats = ThreatIndex(ents) { it.entity.team() === Vars.player.team() }
    lateinit var navigator: Navigator
    // Used to setup unit pathfinding ents
    private val weaponSet: IntSet = IntSet(4)
    private val numWeapons: ObjectIntMap<UnitType> = ObjectIntMap()

    init {
        Events.on(WorldLoadEvent::class.java) {
            enemyThreats.resize()
            allyThreats.resize()
            ents.shrink(51)
        }
    }

    @JvmStatic fun addEnt(ent: TurretPathfindingEntity) = clientThread.post { ents.add(ent) }
    @JvmStatic fun removeEnt(ent: TurretPathfindingEntity) = clientThread.post { ents.remove(ent) }
    @JvmStatic fun removeEnts(ent: Array<TurretPathfindingEntity>) = clientThread.post { ents.removeAll(ent) }
    @JvmStatic fun setupEnts(u: Unit): Array<TurretPathfindingEntity?>? {
        var n = numWeapons.get(u.type, -1)
        if (n == 0) return null
        if (n == -1) { // Add missing unit type to the map. This allows us to create arrays that are exactly the right size to reduce garbage
            val s = IntSet()
            u.type.weapons.forEach { s.add(it.bullet.hashCode()) } // Yes, this is duplicated code. No, I do not care
            numWeapons.put(u.type, s.size)
            n = s.size
            if (n == 0) return null // Check again since this could have become 0
        }
        val ret = arrayOfNulls<TurretPathfindingEntity>(n)
        clientThread.post { // The entities will get added by the client thread at a later point
            var i = 0
            u.type.weapons.forEach { w -> // FINISHME: Cache the result of this loop for each UnitType instead of computing hashes every time
                if (weaponSet.add(w.bullet.hashCode())) ret[i++] = TurretPathfindingEntity(u, { max(24f, w.bullet.range) }, w.bullet.collidesGround, w.bullet.collidesAir, { u.canShoot() })
            }
            ents.addAll(ret, 0, ret.size) // Avoid using spread operator as it creates a copy of the array
            weaponSet.clear() // We reuse one set for efficiency
        }
        return ret
    }

    @JvmOverloads @JvmStatic
    fun follow(path: Path?, repeat: Boolean = false) {
        if (path is AssistPath && Vars.ui.listfrag.shown()) Core.app.post { Vars.ui.listfrag.rebuild() }
        stopFollowing()
        currentlyFollowing = path ?: return
        path.init()
        state = NavigationState.FOLLOWING
        Path.repeat = repeat
    }

    /** Enemies that can hurt us. Thread safe */
    @JvmStatic fun getEnts() = enemyThreats.all()
    /** Same as [getEnts], to search by area. Thread safe */
    @JvmStatic fun getTree() = enemyThreats.tree()
    /** Our team's turrets and units. Thread safe */
    @JvmStatic fun getAllyEnts() = allyThreats.all()
    /** Same as [getAllyEnts], to search by area. Thread safe */
    @JvmStatic fun getAllyTree() = allyThreats.tree()

    fun update() {
        enemyThreats.update()
        allyThreats.update()

        if (!isPaused && !Vars.state.isPaused) {
            currentlyFollowing?.run {
                follow()
                if (isDone()) stopFollowing()
            }
        }
    }

    @JvmStatic
    fun draw() {
        if (isFollowing && Core.settings.getBool("drawpath")) currentlyFollowing?.draw()
        if (state == NavigationState.RECORDING) recordedPath?.draw()
    }

    @JvmStatic
    fun stopFollowing() {
        if (currentlyFollowing is AssistPath && Vars.ui.listfrag.shown()) Core.app.post { Vars.ui.listfrag.rebuild() }
        val lastPath = currentlyFollowing
        currentlyFollowing = null
        state = NavigationState.NONE
        lastPath?.onFinish()
    }

    @JvmStatic val isFollowing get() = currentlyFollowing != null && !isPaused

    @JvmStatic @JvmOverloads
    fun navigateTo(pos: Position?, ignoreObstacles: Boolean = false) = pos?.apply { navigateTo(x, y, ignoreObstacles) }

    @JvmStatic @JvmOverloads
    fun navigateTo(drawX: Float, drawY: Float, ignoreObstacles: Boolean = false) {
        Path.goTo(drawX, drawY, 0f, 0f, ignoreObstacles) {
            Core.app.post {
                if (Core.settings.getBool("assumeunstrict")) return@post
                follow(it)
                navigateToInternal(drawX, drawY, ignoreObstacles)
            }
        }
    }

    private fun navigateToInternal(drawX: Float, drawY: Float, ignoreObstacles: Boolean = false) {
        Path.goTo(drawX, drawY, 0f, 0f, ignoreObstacles) {
            if (currentlyFollowing == it && Core.settings.getBool("pathnav")) clientThread.post { navigateToInternal(drawX, drawY, ignoreObstacles) }
        }
    }

    @JvmStatic
    fun startRecording() {
        state = NavigationState.RECORDING
        recordedPath = WaypointPath()
    }

    @JvmStatic
    fun stopRecording() {
        state = NavigationState.NONE
    }

    @JvmStatic
    fun addWaypointRecording(waypoint: Waypoint) {
        if (state != NavigationState.RECORDING) return
        recordedPath?.run {
            add(waypoint)
            setShow(true)
        }
    }
}
