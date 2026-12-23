package mindustry.client.commands

import arc.*
import arc.files.*
import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.ai.types.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.core.*
import mindustry.gen.*
import mindustry.ui.fragments.*
import mindustry.world.blocks.distribution.*
import kotlin.math.*

/** Help, saved texts, scripting and client options. */
internal fun registerGeneralCommands() {
    register("help [page/command]", Core.bundle.get("client.command.help.description")) { args, player ->
        if (args.isNotEmpty() && !Strings.canParseInt(args[0])) {
            val command = clientCommandHandler.commandList.find { it.text == args[0] }
            if (command != null) {
                player.sendMessage("[orange] ${clientCommandHandler.prefix}${command.text}[white] ${command.paramText}[lightgray] - ${command.description}")
                return@register
            }
            player.sendMessage("[scarlet]input must be a number or command.")
            return@register
        }
        val commandsPerPage = 6
        var page = if (args.isNotEmpty()) Strings.parseInt(args[0]) else 1
        val pages = Mathf.ceil(clientCommandHandler.commandList.size.toFloat() / commandsPerPage)
        page--
        if (page >= pages || page < 0) {
            player.sendMessage("[scarlet]'page' must be a number between[orange] 1[] and[orange] $pages[scarlet].")
            return@register
        }
        val result = buildString {
            append(Strings.format("[orange]-- Client Commands Page[lightgray] @[gray]/[lightgray]@[orange] --\n\n", page + 1, pages))
            for (i in commandsPerPage * page until (commandsPerPage * (page + 1)).coerceAtMost(clientCommandHandler.commandList.size)) {
                val command = clientCommandHandler.commandList[i]
                append("[orange] !").append(command.text).append("[white] ").append(command.paramText).append("[lightgray] - ").append(command.description).append("\n")
            }
        }
        player.sendMessage(result)
    }

    register("js <code...>", Core.bundle.get("client.command.js.description")) { args, player: Player ->
        val out = mods.scripts.runConsole(ui.consolefrag.injectConsoleVariables() + args[0])
        player.sendMessage("[accent]$out")
        Log.debug(out)
    }

    var installingKt = false
    // This command doesn't work unless the supporting jar file is on the class path
    register("kt <code...>", Core.bundle.get("client.command.kt.description")) { args, player: Player ->
        val version = 1 // The kotlin version needs bumping every so often to support new java versions. Easiest way is to redownload the file.
        val dir = Fi(ScriptEngineHolder::class.java.protectionDomain.codeSource.location.toURI().path)
        val file = dir.sibling("fooKotlinScriptSupport.jar")
        val versionFile = dir.sibling("fooKotlinScriptSupport.version") // We can't just store a value in settings because some people sync settings across computers which can cause a crash if the kotlin script support is out of date. This kind of sucks but whatever

        try { ScriptEngineHolder } catch (_: Throwable) { player.sendMessage("client.command.kt.unsupported".bundle()); return@register }

        if (installingKt) player.sendMessage("client.command.kt.installing".bundle())
        else if (!versionFile.exists() || versionFile.readString().toIntOrNull() != version || ScriptEngineHolder.kts == null) ui.showConfirm("client.command.kt.install".bundle()) {
            Log.debug("Downloading kotlin scripting support")
            installingKt = true
            becontrol.downloadJar(
                "https://github.com/mindustry-antigrief/kotlinScriptSupport/releases/latest/download/fooKotlinScriptSupport.jar",
                file,
                { versionFile.writeString(version.toString()); ui.showConfirm("client.command.kt.finished".bundle()) { restartGame() } },
                { player.sendMessage("client.command.kt.error".bundle(Strings.neatError(it))) }
            )
        }
        else player.sendMessage("[accent]${try { ScriptEngineHolder.kts!!.eval(args[0]) } catch (e: Throwable /* ScriptException */) { e.message }}")
    }

    register("/js <code...>", Core.bundle.get("client.command.serverjs.description")) { args, player ->
        player.sendMessage("[accent]${mods.scripts.runConsole(args[0])}")
        sendMessage("/js ${args[0]}")
    }

    register("binds <type>", Core.bundle.get("client.command.binds.description")) { args, player -> // FINISHME: Pagination
        val type = findUnit(args[0])

        player.team().data().unitCache(type)
            ?.retainAll { it.controller() is LogicAI }
            ?.groupBy { (it.controller() as LogicAI).controller }
            ?.forEach { (build, units) ->
                val msg = ui.chatfrag.addMsg("x${units.size} [accent](${build.tileX()}, ${build.tileY()})")
                NetClient.findCoords(msg)
            }
    }

    register("phasei <interval>", Core.bundle.get("client.command.phasei.description")) { args, player ->
        try{
            val interval = Integer.parseInt(args[0])
            val maxInterval = (Blocks.phaseConveyor as ItemBridge).range
            if(interval < 1 || interval > maxInterval){
                player.sendMessage(Core.bundle.format("client.command.phasei.invalidargs", maxInterval))
                return@register
            }
            Core.settings.put("phaseweaveinterval", interval)
            Core.settings.remove("weaveEndInterval")
            player.sendMessage(Core.bundle.format("client.command.phasei.success", interval))
        } catch (e : Exception){
            player.sendMessage(Core.bundle.format("client.command.phasei.error"))
        }
   }

    register("pic [quality]", Core.bundle.get("client.command.pic.description")) { args, player ->
        fun invalidArgs() = player.sendMessage(Core.bundle.format("client.command.pic.invalidargs", jpegQuality, if (jpegQuality == 0f) " (png)" else ""))
        if (args.isEmpty()) {
            invalidArgs()
            return@register
        }
        try {
            val quality = args[0].toFloat()
            if (quality !in 0f .. 1f) {
                invalidArgs()
                return@register
            }
            jpegQuality = quality
            Core.settings.put("commpicquality", quality)
            player.sendMessage(Core.bundle.format("client.command.pic.success", if (quality == 0f) "png" else quality))
        } catch (e: Exception) {
            Log.err(e)
            if (e is NumberFormatException)
                invalidArgs()
            else player.sendMessage(Core.bundle.get("client.command.pic.error"))
        }
    }

    // Sent automatically when joining, winning and losing. Without text, they get cleared
    for (name in arrayOf("gamejointext", "gamewintext", "gamelosetext")) {
        register("$name [text...]", Core.bundle.get("client.command.$name.description")) { args, player ->
            val text = args.getOrElse(0) { "" }
            Core.settings.put(name, text)
            player.sendMessage(if (text.isEmpty()) Core.bundle.get("client.command.$name.clear") else Core.bundle.format("client.command.$name.success", text))
        }
    }

    register("text <option> [name] [text...]", Core.bundle.get("client.command.text.description")) { args, player ->
        when (args[0]) {
            "edit", "e" -> {
                if (args.size <= 1) {
                    player.sendMessage(Core.bundle.get("client.command.text.edit.noselected"))
                    return@register
                }
                if (args.size <= 2) {
                    player.sendMessage(Core.bundle.format("client.command.text.edit.clear", args[1]))
                    if (Core.settings.get("text-${args[1]}", "").toString().isNotEmpty()) Core.settings.remove("text-${args[1]}")
                }
                else {
                    val text = args.drop(2).joinToString(" ")
                    Core.settings.put("text-${args[1]}", text)
                    player.sendMessage(Core.bundle.format("client.command.text.edit.success", args[1], text))
                }
            }
            "say", "s" -> {
                if (args.size <= 1) {
                    player.sendMessage(Core.bundle.get("client.command.text.say.noselected"))
                    return@register
                }
                val text = Core.settings.get("text-${args[1]}", "").toString()
                if (text.isEmpty()) player.sendMessage(Core.bundle.format("client.command.text.notext", args[1]))
                else Call.sendChatMessage(text)
            }
            "run", "r" -> {
                if (args.size <= 1) {
                    player.sendMessage(Core.bundle.get("client.command.text.run.noselected"))
                    return@register
                }
                val text = Core.settings.get("text-${args[1]}", "").toString()
                if (text.isEmpty()) player.sendMessage(Core.bundle.format("client.command.text.notext", args[1]))
                else ChatFragment.handleClientCommand(text)
            }
            "list", "l" -> {
                var exists = false
                val texts = Seq<String>()
                for (setting in Core.settings.keys()) {
                    if (setting.startsWith("text-")) {
                        exists = true
                        texts.add(setting)
                    }
                }
                if (!exists) player.sendMessage(Core.bundle.get("client.command.text.notexts"))
                else {
                    val sb = StringBuilder(Core.bundle.get("client.command.text.list"))
                    texts.forEach { sb.append("\n${it.drop(5)} [gray]-[] ${Core.settings.getString(it)}") }
                    player.sendMessage(sb.toString())
                }
            }
            else -> player.sendMessage(Core.bundle.get("client.command.text.invalidargs"))
        }
    }

    register("admin [option]", Core.bundle.get("client.command.admin.description")) { args, player ->
        val arg = if (args.isEmpty()) "" else args[0]
        when (arg.lowercase()) {
            "s", "settings" -> {
                ui.settings.show()
                ui.settings.visible(4)
            }
            "l", "leaves" -> Client.leaves?.leftList() ?: player.sendMessage("[scarlet]Leave logs are disabled")
            else -> player.sendMessage("[scarlet]Invalid option specified, options are:\nSettings, Leaves")
        }
    }
}
