package mindustry.client.multiclient

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.entities.units.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.type.*
import mindustry.world.*

enum class BotTask { FOLLOW, BUILD, FIGHT, MINE, /** Its own job, see [BotZones] */ ZONE, /** Badly hurt: getting repaired, see [BotRepair] */ REPAIR }

/** An item transfer the main player just did, for a bot to copy once it gets in range: deposit, or take [item]. */
class Errand(@JvmField val build: Building, @JvmField val item: Item?, @JvmField val expires: Long)

/**
 * One simulated player: its own [BotLink] (a server session, or a local stand-in in single player), its own player entity, and a detached
 * "shadow" unit that [AssistantAI] drives locally. The shadow is never added to the world. Its state is sent to the
 * server in client snapshots, the same way [mindustry.core.NetClient.sync] sends the real player's unit.
 */
class BotPlayer(val identity: BotIdentity, val connection: BotLink) {
    val ai = AssistantAI(this)
    val transferActor = BotTransferActor(this)
    /** The bot's own auto transfer, on while the main player has theirs on; planned together with the main player's and the other bots'. */
    private val autoTransfer = AutoTransfer(transferActor)

    /** Position in [MultiClient.bots], used for formation slots. */
    var index = 0
    var playerId = -1
        private set
    var shadow: Unit? = null
        private set

    // Set by the coordinator
    var task = BotTask.FOLLOW
    val assigned = Seq<BuildPlan>()
    /** [assigned] holds one plan someone else is building, which this bot helps with to speed it up (see BotCoordinator.helpBuild). */
    var helping = false
    /** Notices when this bot's building gets nowhere (see [BuildReadiness]). */
    val buildWatch = BuildReadiness.Watch()
    var target: Teamc? = null
    /** The damaged building this bot repairs, so that other healing bots pick different ones. Set by [AssistantAI]. */
    var healTarget: Building? = null
    var mineItem: Item? = null
    var ore: Tile? = null
    /** A transfer to copy, done by [AssistantAI] when it reaches [Errand.build]. */
    var errand: Errand? = null

    /** The repair point this bot is getting repaired at, if it is. Managed by [BotRepair], like the two below. */
    var repairAt: Building? = null
    val repairWatch = BuildReadiness.Watch()
    var repairRetryAt = 0L

    private val packet = ClientSnapshotCallPacket()
    private var shadowUnitId = -1
    private var snapshotId = 0
    private val timer = Interval(4)
    private var confirmedAt = -1L

    val player: Player? get() = if (playerId == -1) null else Groups.player.getByID(playerId)
    /** The id of the bot's unit on the server, which [shadow] stands in for; -1 without one. */
    val realUnitId get() = shadowUnitId
    val active get() = shadow != null && connection.state == BotConnection.State.CONFIRMED

    init {
        connection.onSetPosition = { x, y -> shadow?.set(x, y); shadow?.vel?.setZero() }
    }

    /** Main thread, every frame while in game. */
    fun update() {
        if (connection.state != BotConnection.State.CONFIRMED) return
        if (confirmedAt == -1L) confirmedAt = Time.millis()
        // A local bot knows its player, and no server assigns it a team
        (connection as? LocalBotLink)?.botPlayer?.let {
            playerId = it.id
            if (it.team() != mindustry.Vars.player.team()) it.team(mindustry.Vars.player.team())
        }

        val p = player ?: return resolvePlayer()
        val real = p.unit()

        if (p.dead() || real == null || real.dead) {
            clearShadow()
            if (timer.get(0, 30f)) sendSnapshot(p, null)
            return
        }

        var s = shadow
        if (s == null || real.id != shadowUnitId || real.type != s.type) {
            s = real.type.create(p.team())
            s.set(real)
            s.rotation = real.rotation
            if (s.type.canBoost) s.elevation = real.elevation
            if (s is Mechc && real is Mechc) s.baseRotation(real.baseRotation())
            s.controller(ai)
            shadow = s
            shadowUnitId = real.id
        }

        // The server is authoritative: copy what it tells us and snap back on large drift
        s.team = p.team()
        s.health = real.health
        s.stack.set(real.stack.item, real.stack.amount)
        if (!s.within(real, 12f * tilesize)) {
            s.set(real)
            s.vel.setZero()
        }

        ai.updateUnit()
        // Not in MINE mode (the miner manages its own load) or while copying a transfer of the main player's
        if (AutoTransfer.enabled && task != BotTask.MINE && task != BotTask.ZONE && task != BotTask.REPAIR && errand == null) autoTransfer.update()

        // Integrate velocity like VelComp does on the server
        if (s.type.canBoost) s.elevation = arc.math.Mathf.approachDelta(s.elevation, if (ai.wantsBoost) 1f else 0f, s.type.riseSpeed)
        s.move(s.vel.x * Time.delta, s.vel.y * Time.delta)
        s.vel.scl(Math.max(1f - s.drag * Time.delta, 0f))
        // The shadow isn't in the world, so MechComp.update never turns its legs: do it here, or every bot walks sideways
        if (s is Mechc && s.vel.len() > 0.05f) {
            s.baseRotation(arc.math.Angles.moveToward(s.baseRotation(), s.vel.angle(), s.type.baseRotateSpeed * Time.delta))
        }

        if (timer.get(0, 4f)) sendSnapshot(p, s) // About the same rate as the vanilla client (66 ms)
    }

    private fun resolvePlayer() {
        fun free(p: Player) = p != mindustry.Vars.player && !MultiClient.bots.contains { it.playerId == p.id }
        val found = Groups.player.find { free(it) && Strings.stripColors(it.name).trim() == identity.name }
            ?: Groups.player.find { free(it) && Strings.stripColors(it.name).contains(identity.name) } // Servers may add rank prefixes
        if (found != null) playerId = found.id
        else if (Time.timeSinceMillis(confirmedAt) > 20_000) connection.close("couldn't find its player after joining")
    }

    private fun sendSnapshot(p: Player, s: Unit?) {
        // Reused: the connection serializes it before send() returns
        packet.apply {
            snapshotID = snapshotId++
            dead = s == null
            unitID = if (s == null) -1 else shadowUnitId
            x = s?.x ?: p.x
            y = s?.y ?: p.y
            // When not shooting, point ahead instead of at the last target, or the bot's weapons stay aimed at nothing
            val aiming = s != null && s.isShooting
            pointerX = if (aiming) s!!.aimX else (s?.let { it.x + arc.math.Angles.trnsx(it.rotation, 40f) } ?: p.x)
            pointerY = if (aiming) s!!.aimY else (s?.let { it.y + arc.math.Angles.trnsy(it.rotation, 40f) } ?: p.y)
            rotation = s?.rotation ?: 0f
            baseRotation = (s as? Mechc)?.baseRotation() ?: 0f
            xVelocity = s?.vel?.x ?: 0f
            yVelocity = s?.vel?.y ?: 0f
            mining = s?.mineTile
            boosting = s != null && s.type.canBoost && ai.wantsBoost
            shooting = s != null && s.isShooting
            chatting = false
            building = s != null && s.updateBuilding && !s.plans.isEmpty
            selectedBlock = null
            selectedRotation = 0
            plans = if (s != null && s.canBuild()) s.plans else null
            viewX = x
            viewY = y
            viewWidth = Core.camera.width
            viewHeight = Core.camera.height
        }
        connection.send(packet, false)
    }

    /** Hand the carried items to [core]; the server checks range and fills in the player. */
    fun deposit(core: Building) {
        if (!transferActor.deposits.ready() || !timer.get(1, 60f)) return
        depositInto(core)
    }

    /**
     * Put the carried items into [build] (AssistPath mirrors the main player's deposits this way).
     * @return false while the server's deposit limit doesn't allow it yet, true once sent (or when there's nothing to send)
     */
    fun depositInto(build: Building): Boolean {
        val s = shadow ?: return true
        if (s.stack.amount <= 0 || !s.within(build, itemTransferRange)) return true
        if (!transferActor.deposits.ready()) return false
        connection.send(TransferInventoryCallPacket().apply { this.build = build }, true)
        transferActor.deposits.record()
        return true
    }

    /** Take [item] from [build], like the main player just did. */
    fun requestItem(build: Building, item: Item, amount: Int) {
        val s = shadow ?: return
        if (!s.within(build, itemTransferRange) || (s.stack.amount > 0 && s.stack.item != item)) return
        connection.send(RequestItemCallPacket().apply { this.build = build; this.item = item; this.amount = amount }, true)
    }

    private fun clearShadow() {
        shadow = null
        shadowUnitId = -1
        assigned.clear()
        helping = false
        target = null
        ore = null
        errand = null
        repairAt = null
    }

    fun remove(reason: String = "removed") {
        clearShadow()
        connection.close(reason)
    }
}
