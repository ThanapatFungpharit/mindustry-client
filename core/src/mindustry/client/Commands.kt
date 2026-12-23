package mindustry.client

import arc.func.*
import arc.struct.*
import arc.util.*
import arc.util.CommandHandler.*
import mindustry.client.ClientVars.*
import mindustry.client.commands.*
import mindustry.gen.*

/** Registers the client's chat commands, one group per file in [mindustry.client.commands]. `!help` lists them in this order. */
fun setupCommands() {
    registerGeneralCommands()
    registerUnitCommands()
    registerNavigationCommands()
    registerBaseCommands()
    registerLogicCommands()
    registerChatCommands()
    registerModerationCommands()
    registerBotCommands()
    if (ClientSettings.experimental()) registerExperimentalCommands()
}

/** Registers a command.
 *
 * @param format The format of the command, basically name and parameters together. Example:
 *      "help [page]"
 * @param description The description of the command.
 * @param runner A lambda to run when the command is invoked.
 */
fun register(format: String, description: String = "", runner: CommandRunner<Player>) {
    val args = if (format.contains(' ')) format.substringAfter(' ') else ""
    clientCommandHandler.register(format.substringBefore(' '), args, description, runner)
}

fun registerReplace(symbol: Char = '%', vararg cmds: String, runner: Prov<String>) = cmds.forEach { cmd ->
    val seq = containsCommandHandler.get(symbol) { Seq() }
    seq.add(Pair(cmd, runner))
    seq.sort(Structs.comparingInt { -it.first.length })
}
