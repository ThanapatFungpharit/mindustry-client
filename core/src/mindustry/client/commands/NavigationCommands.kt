package mindustry.client.commands

import arc.*
import arc.graphics.*
import arc.math.geom.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.navigation.*
import mindustry.client.navigation.Navigation.follow
import mindustry.client.navigation.Navigation.navigator
import mindustry.client.ui.*
import mindustry.client.utils.*
import mindustry.core.*
import mindustry.gen.*
import mindustry.input.*
import java.io.*
import kotlin.math.*
import kotlin.random.*

/** Moving the camera and the unit, positions, markers, and the build/mine paths. */
internal fun registerNavigationCommands() {
    register("go [x] [y]", Core.bundle.get("client.command.go.description")) { args, player ->
        try {
            if (args.size == 2) lastSentPos.set(args[0].toFloat(), args[1].toFloat())
            else throw IOException()
            Navigation.navigateTo(lastSentPos.cpy().scl(tilesizeF))
        } catch (e: Exception) {
            coordsInvalid("go")
        }
    }

    register("lookat [x] [y]", Core.bundle.get("client.command.lookat.description")) { args, player ->
        try {
            (control.input as? DesktopInput)?.panning = true
            if (args.size == 2) lastSentPos.set(args[0].toFloat(), args[1].toFloat())
            Spectate.spectate(lastSentPos.cpy().scl(tilesizeF))
        } catch (e: Exception) {
            coordsInvalid("lookat")
        }
    }

    register("tp [x] [y]", Core.bundle.get("client.command.tp.description")) { args, player ->
        try {
            if (args.size == 2) lastSentPos.set(args[0].toFloat(), args[1].toFloat())
            NetClient.setPosition(
                lastSentPos.cpy().scl(tilesizeF).x, lastSentPos.cpy().scl(tilesizeF).y)
        } catch (e: Exception) {
            coordsInvalid("tp")
        }
    }

    register("here [message...]", Core.bundle.get("client.command.here.description")) { args, player ->
        sendMessage(Strings.format("@(@, @)", if (args.isEmpty()) "" else args[0] + " ", player.tileX(), player.tileY()))
    }

    register("cursor [message...]", Core.bundle.get("client.command.cursor.description")) { args, _ ->
        sendMessage(Strings.format("@(@, @)", if (args.isEmpty()) "" else args[0] + " ", control.input.rawTileX(), control.input.rawTileY()))
    }

    register("copypos [c]", Core.bundle.get("client.command.copypos.description")) { args, player ->
        val (x, y) = if (args.isNotEmpty() && args[0] == "c") control.input.rawTileX() to control.input.rawTileY() else player.tileX() to player.tileY()
        Notify.copy("$x $y")
        player.sendMessage(Core.bundle.format("client.command.copypos.success", x, y))
    }

    register("back", Core.bundle.get("client.command.back.description")) { _, player ->
        val pos = DeathRecall.deathPos
        if (pos == null) {
            player.sendMessage(Core.bundle.get("client.command.back.none"))
            return@register
        }
        player.sendMessage(DeathRecall.describe())
        Navigation.navigateTo(pos)
    }

    register("builder [options...]", Core.bundle.get("client.command.builder.description")) { args, _: Player ->
        follow(BuildPath(if (args.isEmpty()) "" else args[0]))
    } // FINISHME: This is so scuffed lol

    register("miner [options...]", Core.bundle.get("client.command.miner.description")) { arguments, _: Player ->
        follow(MinePath(args = if (arguments.isEmpty()) "" else arguments[0]))
    } // FINISHME: This is so scuffed lol

    register("buildmine", Core.bundle.get("client.command.buildmine.description")) {_, _ -> // FINISHME: Hrnghrng properly word the bundle
        follow(BuildMinePath())
    }

    register("marker <name> [x] [y]", Core.bundle.get("client.command.marker.description")) { args, player ->
        val x = if (args.size == 3) args[1].toIntOrNull() ?: player.tileX() else player.tileX()
        val y = if (args.size == 3) args[2].toIntOrNull() ?: player.tileY() else player.tileY()
        val color = Color.HSVtoRGB(Random.nextFloat() * 360, 75f, 75f)
        Markers.add(Markers.Marker(x, y, args[0], color))
        player.sendMessage(Core.bundle.format("client.command.marker.added", x, y))
    }

    register("distance [distance]", Core.bundle.get("client.command.distance.description")) { args, player ->
        if (args.size != 1) player.sendMessage("[accent]The distance multiplier is ${Core.settings.getFloat("assistdistance")} (default is 5)")
        else {
            Core.settings.put("assistdistance", abs(Strings.parseFloat(args[0], 5f)))
            player.sendMessage("[accent]The distance multiplier is now ${Core.settings.getFloat("assistdistance")} (default is 5)")
        }
    }

    register("circleassist [speed]", Core.bundle.get("client.command.circleassist.description")) { args, player ->
        val defaultSpeed = Core.settings.getDefault("circleassistspeed") as Float
        if (args.size != 1) player.sendMessage(Core.bundle.format("client.command.circleassist.lookup", Core.settings.getFloat("circleassistspeed"), defaultSpeed))
        else {
            val circling = args[0] != "0"
            Core.settings.put("circleassist", circling)
            val assistPath = Navigation.currentlyFollowing as? AssistPath
            if (assistPath != null) assistPath.circling = circling
            if(circling){
                Core.settings.put("circleassistspeed", args[0].toFloatOrNull() ?: defaultSpeed)
                player.sendMessage(Core.bundle.format("client.command.circleassist.success", Core.settings.getFloat("circleassistspeed"), defaultSpeed))
            }
            else player.sendMessage(Core.bundle.get("client.command.circleassist.disabled"))
        }
    }

    register("clearghosts [c]", Core.bundle.get("client.command.clearghosts.description")) { args, player ->
        val confirmed = args.any() && args[0].startsWith("c") // Don't clear by default
        val all = confirmed && isDeveloper() && args[0] == "clear"
        val plans = mutableListOf<Int>()

        for (plan in player.team().data().plans) {
            if (!(all || Navigation.getTree().use { any(plan.x * tilesizeF, plan.y * tilesizeF, plan.block.size * tilesizeF, plan.block.size * tilesizeF) })) continue

            plans.add(Point2.pack(plan.x.toInt(), plan.y.toInt()))
        }

        if (confirmed) {
            plans.chunked(200) { configs.add { Call.deletePlans(player, it.toIntArray()) } }
            player.sendMessage("[accent]Removed ${plans.size} plans, ${player.team().data().plans.size - plans.size} remain")
        } else player.sendMessage("[accent]Found ${plans.size} (out of ${player.team().data().plans.size}) block ghosts within turret range, run [coral]${clientCommandHandler.prefix}clearghosts c[] to remove them")
    }

    register("pathing", Core.bundle.get("client.command.pathing.description")) { _, player ->
        if (navigator is AStarNavigator) {
            navigator = AStarNavigatorOptimised
            player.sendMessage("[accent]Using [green]improved[] algorithm")
        } else if (navigator is AStarNavigatorOptimised) {
            navigator = AStarNavigator
            player.sendMessage("[accent]Using [gray]classic[] algorithm")
        }
    }
}

private fun coordsInvalid(command: String) = player.sendMessage(Core.bundle.format("client.command.coordsinvalid", clientCommandHandler.prefix + command))
