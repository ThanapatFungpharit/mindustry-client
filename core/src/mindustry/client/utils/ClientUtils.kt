@file:Suppress("UNUSED", "PLATFORM_CLASS_MAPPED_TO_KOTLIN")
@file:JvmMultifileClass
@file:JvmName("ClientUtils")

package mindustry.client.utils

import arc.*
import arc.math.geom.*
import arc.scene.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.struct.*
import arc.util.*
import mindustry.*
import mindustry.Vars.*
import mindustry.ai.types.*
import mindustry.client.*
import mindustry.core.*
import mindustry.ctype.*
import mindustry.gen.*
import mindustry.ui.*
import mindustry.ui.dialogs.*
import mindustry.ui.fragments.ChatFragment.*
import mindustry.world.*
import java.net.*
import java.nio.*
import java.security.cert.*
import java.time.*
import java.time.temporal.*
import kotlin.contracts.*
import kotlin.math.*

/** Performs the given [block] with each element as its receiver. */
@OptIn(ExperimentalContracts::class)
inline fun <T, R>Iterable<T>.withEach(block: T.() -> R) {
    contract {
        callsInPlace(block, InvocationKind.UNKNOWN)
    }
    forEach { it.block() }
}

fun Table.label(text: String): Cell<Label> {
    return add(Label(text))
}

/** Converts a [Long] representing unix time in seconds to [Instant] */
fun Long.toInstant(): Instant = try { Instant.ofEpochSecond(this) } catch (e: DateTimeException) { Instant.EPOCH }

fun Temporal.timeSince(other: Temporal, unit: TemporalUnit) = unit.between(this, other)

/** The age of this temporal in the given unit (by default seconds). Always positive. Based on the NTP clock. */
fun Temporal.ageNTP(unit: TemporalUnit = ChronoUnit.SECONDS) = abs(this.timeSince(Main.ntp.instant(), unit))

/** Adds an element to the table followed by a row. */
fun <T : Element> Table.row(element: T): Cell<T> = add(element).also { row() }

inline fun dialog(name: String, style: Dialog.DialogStyle = Styles.defaultDialog, dialog: BaseDialog.() -> Unit): Dialog {
    return BaseDialog(name, style).apply(dialog)
}

fun Cell<TextButton>.wrap(value: Boolean) { get().label.setWrap(value) }

fun Double.floor() = floor(this).toInt()

fun Float.floor() = floor(this).toInt()

fun Double.ceil() = ceil(this).toInt()

fun Float.ceil() = ceil(this).toInt()

fun String.capLength(length: Int): String {
    if (this.length <= length) return this
    if (length <= 3) return substring(0 until length)
    return substring(0 until length - 3) + "..."
}

fun String.stripColors(): String = Strings.stripColors(this)

inline fun <T> Iterable<T>.sortedThreshold(threshold: Double, predicate: (T) -> Double): List<T> {
    return zip(map(predicate))  // Compute the predicate for each value and put it in pairs with the original item
        .filter { it.second >= threshold }  // Filter by threshold
        .sortedBy(Pair<T, Double>::second)  // Sort
        .unzip().first  // Go from a list of pairs back to a list
}

fun String.replaceLast(deliminator: String, replacement: String): String {
    val index = lastIndexOf(deliminator)
    if (index == -1) return this
    return replaceRange(index, index + deliminator.length, replacement)
}

fun String.removeLast(deliminator: String) = replaceLast(deliminator, "")

operator fun World.contains(tile: Point2) = tile.x in 0 until width() && tile.y in 0 until height()

/** Clamped */
operator fun World.get(position: Point2): Tile = tiles.getc(position.x, position.y)

/** Clamped */
operator fun World.get(x: Int, y: Int): Tile = tiles.getc(x, y)

// x^2 + y^2 = r^2
// x^2 + y^2 - r^2 = 0
// x^2 - r^2 = -y^2
inline fun circle(x: Int, y: Int, radius: Float, block: (x: Int, y: Int) -> Unit) {
    val r2 = radius * radius
//    for (x1 in (x - radius)..(x + radius)) {
//        val n = r2 - sq(x1 - x)
//        for (y1 in (y - n)..(y + n)) {
//            block(x1, y1)
//        }
//    }
    for (x1 in floor(x - radius).toInt()..ceil(x + radius).toInt()) {
        for (y1 in floor(y - radius).toInt()..ceil(y + radius).toInt()) {
            if (sq(x1 - x) + sq(y1 - y) < r2) block(x1, y1)
        }
    }
}

fun sq(inp: Int) = inp * inp

/** Flips the two values in a [Pair] */
fun <A, B> Pair<A, B>.flip() = Pair(second, first)

/** Checks equality between two [Pair] instances, ignores value order. */
infix fun <A, B> Pair<A, B>.eqFlip(other: Pair<A, B>) = this == other || this.flip() == other

/** Checks equality between a [Pair] and two other values. */
fun <A, B> Pair<A, B>.eqFlip(a: A, b: B) = this.first == a && this.second == b || this.first == b && this.second == a

fun String.bundle(): String = Core.bundle[removePrefix("@")]
fun String.bundle(vararg args: Any?): String = Core.bundle.formatKt(removePrefix("@"), args)

val X509Certificate.readableName: String
    get() = subjectX500Principal.name.removePrefix("CN=")

fun String.ascii() = filter { it in ' '..'~' }

fun String.asciiNoSpaces() = filter { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '_' }

fun <T> next(event: Class<T>, repetitions: Int = 1, lambda: (T) -> Unit) {
    var i = 0
    var id = -1
    id = Events.onid(event) {
        lambda(it)
        if (i++ >= repetitions) Events.remove(event, id) // FINISHME: Is there an off by one here? I'm too tired for this right now
    }
}

inline fun <T : Disposable, V> T.use(lambda: T.() -> V) = lambda().also { this.dispose() }

inline fun circle(x: Int, y: Int, radius: Float, cons: (Tile?) -> Unit) {
    // x^2 + y^2 = r^2
    // x = sqrt(r^2 - y^2)
    val tr = radius / tilesize
    val r2 = tr * tr
    val h = 0 until world.height()
    val w = 0 until world.width()
    for (yo in -tr.floor()..tr.ceil()) {
        val ty = yo + y
        if (ty !in h) continue
        val diff = sqrt(r2 - (yo * yo)).ceil()
        for (tx in (x - diff)..(x + diff)) {
            if (tx !in w) continue
            cons(world.tiles[tx, ty])
        }
    }
}

/** Send a signed message to chat. */
fun sendMessage(msg: String) = Call.sendChatMessage(Main.sign(msg).also { checkPing(it) })

fun getName(builder:mindustry.gen.Unit?):String {
    return if(builder == null){
        "null unit"
    } else if (builder.isPlayer) {
        Strings.stripColors(builder.player.name)
//    } else if (builder.controller() is FormationAI) {
//        Strings.stripColors((builder.controller() as FormationAI).leader.player.name)
    } else if (builder.controller() is LogicAI){
        val controller = (builder.controller() as LogicAI).controller
        Strings.format(
            "@ controlled by @ last configured by @ at (@, @)",
            builder.type.toString(), controller.displayName,
            if(controller.lastAccessed == null) "[unknown]" else Strings.stripColors(controller.lastAccessed),
            controller.tileX(), controller.tileY()
        )
    } else if (builder.controller() != null){
        builder.type.toString()
    } else "unknown"
}

fun getPlayer(unit: mindustry.gen.Unit?): Player? {
    return if (unit == null) null
    else if (unit.isPlayer) {
        unit.player
//    } else if ((unit.controller() as? FormationAI)?.leader?.isPlayer == true) {
//        (unit.controller() as FormationAI).leader.playerNonNull()
    } else if ((unit.controller() as? LogicAI)?.controller != null) {
        Groups.player.find{ p -> p.name.equals((unit.controller() as LogicAI).controller.lastAccessed)}
    } else null
}

fun toggleMutePlayer(player: Player) {
    val match = ClientVars.mutedPlayers.firstOrNull { p -> p.second == player.id || (p.first != null && p.first == player) }
    if (match == null) {
        ClientVars.mutedPlayers.add(Pair(player, player.id))
        ui.chatfrag.addMessage(Core.bundle.format("client.command.mute.success", player.coloredName(), player.id))
    } else {
        ClientVars.mutedPlayers.remove(match)
        Vars.player.sendMessage(Core.bundle.format("client.command.unmute.success", player.coloredName(), player.id))
    }
}

fun isDeveloper() = Main.keyStorage.cert() in Main.keyStorage.builtInCerts

//inline fun <T> Seq<out T>.forEach(consumer: (T?) -> Unit) {
//    for (i in 0 until size) consumer(items[i])
//}
//
//inline fun <T> Seq<out T>.forEach(pred: (T?) -> Boolean, consumer: (T?) -> Unit) {
//    for (i in 0 until size) {
//        if (pred(items[i])) consumer(items[i])
//    }
//}

/** Finds the newest chat message received within the last [withinMs] ms (default 10s) matching [predicate]. Searches newest first, stopping once messages are too old to match. */
fun findRecentMessage(withinMs: Long = 10_000, predicate: (ChatMessage) -> Boolean): ChatMessage? {
    val cutoff = Time.millis() - withinMs
    val msgs = ui.chatfrag.messages
    @Suppress("ReplaceManualRangeWithIndicesCalls") // Breaking out of a seq while iterating clogs the iterator
    for (i in 0..<msgs.size) {
        val msg = msgs[i]
        if (msg.receivedAt < cutoff) break
        if (predicate(msg)) return msg
    }
    return null
}

fun ChatMessage.findCoords(): ChatMessage = NetClient.findCoords(this)

fun ChatMessage.findLinks(start: Int = 0): ChatMessage = NetClient.findLinks(this, start)

fun ChatMessage.findPlayerName(playerSender: Player): ChatMessage = NetClient.findPlayerName(this, playerSender)

/** Its icon, or its name if it has none. */
val UnlockableContent.icon: String get() = if (hasEmoji()) emoji() else localizedName

/** Its icon, if it has one, and its name. */
val UnlockableContent.iconName: String get() = if (hasEmoji()) emoji() + " " + localizedName else localizedName

fun parseBool(arg: String) = arg.lowercase().startsWith("y") || arg.lowercase().startsWith("t") // FINISHME: This should probably just spit out an error on non y/n input

/** Returns true if right, false if left. */
fun rotationDirection(old: Int, new: Int) = old < new && (old != 0 || new != 3) || old == 3 && new == 0

operator fun <K, V> ObjectMap.Entry<K, V>.component1(): K = this.key
operator fun <K, V> ObjectMap.Entry<K, V>.component2(): V = this.value
