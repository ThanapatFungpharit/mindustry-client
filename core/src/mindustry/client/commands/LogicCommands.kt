package mindustry.client.commands

import arc.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.antigrief.*
import mindustry.client.navigation.*
import mindustry.client.ui.*
import mindustry.client.utils.*
import mindustry.world.blocks.logic.*
import java.util.regex.*

/** Finding and fixing processors, and editing messages blocks in bulk. */
internal fun registerLogicCommands() {
    register("scanprocs [showslightlysus]", Core.bundle.get("client.command.scanprocs.description")) { args, player ->
        val showslightlysus = args.size == 1
        player.sendMessage("[yellow]Scanning all processors...")
        //Getting the list of processors must be done on the main thread
        val procs = player.team().data().buildings.filterIsInstance<LogicBlock.LogicBuild>()
        //The scanning is expensive so we run it on the client thread
        clientThread.post {
            val results:MutableMap<LogicBlock.LogicBuild, LogicDetectionLevel> = mutableMapOf()
            for(proc in procs){
                results[proc] = isMalicious(proc)
            }
            Core.app.post {
                var noDetections = true
                for((block, result) in results){
                    if(result != LogicDetectionLevel.Safe && (showslightlysus || result != LogicDetectionLevel.SlightlySus)){
                        val color = when(result){
                            LogicDetectionLevel.Safe -> "white"
                            LogicDetectionLevel.SlightlySus -> "white"
                            LogicDetectionLevel.Sus -> "yellow"
                            LogicDetectionLevel.Malicious -> "scarlet"
                        }
                        Notify.chat("[$color]Processor at (${block.tileX()}, ${block.tileY()}): $result")
                        noDetections = false
                    }
                }
                if(noDetections) player.sendMessage("[green]No suspicious processors found.")
                else player.sendMessage("Scan complete.")
            }
        }
    }

    register("fixcode [c/r/l]", Core.bundle.get("client.command.fixcode.description")) { args, _ ->
        ProcessorPatcher.fixCode(args.firstOrNull())
    }

    register("replacemessage <from> <to> [useRegex=t]", Core.bundle.get("client.command.replacemessage.description")) { args, player ->
        if (args[0].length < 3) {
            player.sendMessage("[scarlet]That might not be a good idea...")
            return@register
        }
        val useRegex = args.size > 2 && args[2] == "t"
        replaceMsg(args[0], useRegex, args[0], useRegex, args[1])
    }

    register(
        "replacemsgif <matches> <from> <to> [useMatchRegex=t] [useFromRegex=t]",
        Core.bundle.get("client.command.replacemsgif.description")
    ) { args, player ->
        if (args[0].length < 3) {
            player.sendMessage("[scarlet]That might not be a good idea...")
            return@register
        }
        replaceMsg(args[0], args.size > 3 && args[3] == "t", args[1], args.size > 4 && args[4] == "t", args[2])
    }

    register("procfind [option] [argument...]", Core.bundle.get("client.command.procfind.description")) { args, player ->
        if(args.isEmpty()) player.sendMessage(Core.bundle.get("client.command.procfind.help")) // This one looks long and cursed on the bundle
        else when (args[0]) {
            "query" -> {
                if (args.size < 2) {
                    player.sendMessage(Core.bundle.get("client.command.procfind.query.empty"))
                    return@register
                }
                try {
                    ProcessorFinder.search((if (args[1] == "*") ".*" else args[1]).toRegex())
                } catch(e:PatternSyntaxException){
                    player.sendMessage(Core.bundle.format("client.command.procfind.query.invalid", args[1]))
                }
            }
            "queries" -> {
                val sb = StringBuilder(Core.bundle.get("client.command.procfind.queries")).append("\n")
                ProcessorFinder.queries.forEach { r -> sb.append("\n").append(r.toPattern().pattern()) }
                player.sendMessage(sb.toString())
            }
            "searchall" -> ProcessorFinder.searchAll()
            "clear" -> {
                player.sendMessage(Core.bundle.format("client.command.procfind.clear", ProcessorFinder.getCount()))
                ProcessorFinder.clear()
            }
            "list" -> ProcessorFinder.list()
        }
    }
}

fun replaceMsg(match: String, matchRegex: Boolean, from: String, fromRegex: Boolean, to: String){
    clientThread.post {
        var matchReg = Regex("No. Something went wrong.")
        var fromReg = Regex("No. Something went wrong.")
        if(matchRegex) matchReg = match.toRegex()
        if(fromRegex) fromReg = from.toRegex()
        var num = 0
        val seq = player.team().data().buildings.filterIsInstance<MessageBlock.MessageBuild>()
        seq.forEach {
            val msg = it.message.toString()
            if((!matchRegex && !msg.contains(match)) || (matchRegex && !matchReg.matches(msg))) return@forEach
            val msg2 = if(fromRegex) msg.replace(fromReg, to)
            else msg.replace(from, to)
            configs.add(ConfigRequest(it.tileX(), it.tileY(), msg2))
            num++
        }
        player.sendMessage("[accent]Queued $num messages for editing")
    }
}
