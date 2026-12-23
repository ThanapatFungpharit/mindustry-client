package mindustry.client.commands

import arc.*
import arc.struct.*
import arc.util.*
import arc.util.serialization.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.antigrief.*
import mindustry.client.ui.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.core.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.net.*
import mindustry.world.*
import java.time.*
import java.time.temporal.*
import java.util.concurrent.*

/** Experimental (and funny) commands, only there when experimentals are on. */
internal fun registerExperimentalCommands() {
    register("poli", "Spelling is hard. This will make sure you never forget how to spell the plural of poly, you're welcome.") { _, _ ->
        sendMessage("Unlike a roly-poly whose plural is roly-polies, the plural form of poly is polys. Please remember this, thanks! :)")
    }

    register("silicone", "Spelling is hard. This will make sure you never forget how to spell silicon, you're welcome.") { _, _ ->
        sendMessage("Silicon is a naturally occurring chemical element, whereas silicone is a synthetic substance. They are not the same, please get it right!")
    }

    register("hh [h]", "!") { args, player ->
        if (!net.client()) return@register
        val u = if (args.any()) findUnit(args[0]) else player.unit().type
        val current = ui.join.lastHost ?: return@register
        if (current.group == null) current.group = ui.join.communityHosts.find { it == current } ?.group ?: return@register
        switchTo = ui.join.communityHosts.filterTo(arrayListOf<Any>()) { it.group == current.group && it != current && (it.version == Version.build || Version.build == -1) }.apply { add(current); add(u) }
        val first = switchTo!!.removeAt(0) as Host
        NetClient.connect(first.address, first.port)
    }

    register("rollback <time> <buildrange>", """
        Retrieves blocks from tile logs and places them into buildplan.
            [white]time[] How long ago to rollback to, in minutes before now
            [white]buildrange[] Radius within which buildings are rebuilt
    """.trimIndent()) { args, player ->
        var time: Instant
        val range: Float
        try {
            time = Instant.now().minus(args[0].toLong(), ChronoUnit.MINUTES)
            range = args[1].toFloat() * tilesize
        } catch (_: Exception) {
            player.sendMessage("[scarlet]Invalid arguments! Please specify 2 numbers (time and range)!")
            return@register
        }
        rollbackTiles(tilesAround(player, range), time)
    }

    register("rebuild <start> <end> <buildrange>", """
        Rebuilds the last building for each tile over a time range, by using tile logs and placing them into buildplan.
            [white]start[] Start of time interval to rebuild, in minutes before now
            [white]end[] End of time interval to rebuild, in minutes before now
            [white]buildrange[] Radius within which buildings are rebuilt
    """.trimIndent()) { args, player ->
        val timeStart: Instant
        val timeEnd: Instant
        val range: Float
        try {
            timeStart = Instant.now().minus(args[0].toLong(), ChronoUnit.MINUTES)
            timeEnd = Instant.now().minus(args[1].toLong(), ChronoUnit.MINUTES)
            range = args[2].toFloat() * tilesize
        }
        catch (_: Exception) {
            player.sendMessage("[scarlet]Invalid arguments!")
            return@register
        }
        if (timeStart >= timeEnd) { // I hate dealing with people
            player.sendMessage("[scarlet]Invalid time interval! Start must be before end.")
            return@register
        }

        // FINISHME: Add some filter for team. And optionally omit the collision code
        rebuildBroken(tilesAround(player, range).filter { it.block() === Blocks.air },
            timeStart, timeEnd, range)
    }

    register("undo <player> [range]", "Undo Configs from a specific player (get rekt griefers)") { args, player ->
        val range: Float
        val id: Int
        try { // FINISHME: Strings.parseInt/Float
            id = args[0].toInt()
            range = if (args.size >= 2) args[1].toFloat() * tilesize else Float.MAX_VALUE
        }
        catch (_: Exception) {
            player.sendMessage("[scarlet]Invalid args! Please specify a player id number and (optionally) a range number")
            return@register
        }

        undoPlayer(tilesAround(player, range), id)
    }

    register("upload", "This is a terrible idea") { _, player -> // FINISHME: This is a super lazy implementation
        val results = ConcurrentLinkedQueue<String>() // Results of the http requests
        val pool = Threads.unboundedExecutor("Schematic Upload", 1)
        val sb = StringBuilder()

        fun uploadSchematics() { // FINISHME: We really need to handle failed uploads
            val str = sb.substring(0, sb.length - 1) // Drop the trailing \n
            Log.debug("Uploading schematic list of length ${str.length}")
            pool.execute { Http.post("https://cancer-co.de/upload", "text=" + Strings.encode(str)).timeout(60_000).block { results.add(it.resultAsString) } }
            sb.clear()
        }

        Threads.daemon { // Writing base64 is slow (plus we block to wait for requests)
            schematics.all().each {
                val b = schematics.writeBase64(it)
                if (b.length + 1 > 8_000_000) { // Who in their right mind has a schematic that's over 8 million characters
                    Core.app.post { player.sendMessage("[scarlet]You have an insanely large schematic (${it.name()}) which will not be uploaded.") }
                    return@each
                }
                if (sb.length + b.length > 8_000_000) uploadSchematics()

                sb.append(b).append('\n')
            }

            if (sb.isNotEmpty()) uploadSchematics() // Upload any leftovers
            Threads.await(pool) // Wait for all requests to finish before continuing

            sb.append("[accent]Your schematics have been uploaded: ")
            results.forEach {
                val json = Jval.read(it)
                sb.append(json.getString("url").substringAfterLast('/')).append(' ')
            }
            sb.setLength(sb.length - 1) // Remove extra appended space
            val ids = sb.toString().substringAfter(": ")
            Core.app.post { ui.chatfrag.addMsg(sb.toString()).addButton(0, sb.length) { Notify.copy(ids) } }
        }
    }

    register("view <name> <ids...>", "This is an equally terrible idea") { args, player -> // FINISHME: Why did I think this was a good idea?
        val browser = ui.schematicBrowser
        val dest = browser.repositories.loaded.get(args[0]) { Seq() }.clear()
        val split = args[1].split(' ')

        split.forEach { id ->
            Http.get("https://cancer-co.de/raw/$id").timeout(60_000).submit { r ->  // FINISHME: Add handling for failed http requests
                val str = r.resultAsString
                if (str == "Paste not found!") { // FINISHME: Improve messaging for failed loads
                    player.sendMessage("[scarlet]Failed to load https://cancer-co.de/raw/$id as it was not found.")
                    return@submit
                }
                val out = Seq<Schematic>()
                for (s in str.split('\n')) out.add(Schematics.readBase64(s))

                Core.app.post { // Do this on the main thread
                    player.sendMessage("[accent]Finished loading $id")
                    dest.add(out)
                    browser.rebuildResults()
                }
            }
        }
    }
}

private fun tilesAround(player: Player, range: Float): List<Tile> {
    Tmp.r1.set(player.x - range, player.y - range, range * 2, range * 2)
    return world.tiles.filter { it.getBounds(Tmp.r2).overlaps(Tmp.r1) && it.within(player.x, player.y, range) }
}
