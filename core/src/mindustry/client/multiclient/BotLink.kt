package mindustry.client.multiclient

import mindustry.net.*

/** How a bot's actions reach the game: [BotConnection] to a server, or [LocalBotLink] in single player. */
interface BotLink {
    val state: BotConnection.State
    /** Called on the main thread when the session ends, with a reason. */
    var onClose: ((String) -> Unit)?
    /** Called on the main thread when the server corrects the bot's position. */
    var onSetPosition: ((Float, Float) -> Unit)?

    fun connect()
    /** Main thread only. */
    fun send(packet: Packet, reliable: Boolean)
    /** Main thread only. */
    fun close(reason: String = "removed")
}
