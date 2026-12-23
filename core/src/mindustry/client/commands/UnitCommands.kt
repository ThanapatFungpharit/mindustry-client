package mindustry.client.commands

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.entities.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.logic.*
import kotlin.math.*

/** Picking, counting and spawning units. */
internal fun registerUnitCommands() {
    register("unit-old <unit-type>", Core.bundle.get("client.command.unit.description")) { args, _ ->
        ui.unitPicker.pickUnit(content.units().min { b -> biasedLevenshtein(args[0], b.name) })
    }

    register("unit <unit-type>", Core.bundle.get("client.command.unit.description")) { args, _ ->
        ui.unitPicker.pickUnit(findUnit(args[0]))
    }

    register("uc <unit-type>", Core.bundle.get("client.command.unitcursor.description")) { args, _ ->
        ui.unitPicker.pickUnit(findUnit(args[0]), Core.input.mouseWorldX(), Core.input.mouseWorldY(), true)
    }

    register("count <unit-type>", Core.bundle.get("client.command.count.description")) { args, player ->
        val type = findUnit(args[0])
        val cap = Units.getStringCap(player.team()); var total = 0; var free = 0; var flagged = 0; var unflagged = 0; var players = 0; var command = 0; var logic = 0; var freeFlagged = 0; var logicFlagged = 0

        (player.team().data().unitCache(type) ?: Seq.with()).withEach {
            total++
            val ctrl = sense(LAccess.controlled).toInt()
            if (flag == 0.0) unflagged++
            else {
                flagged++
                if (ctrl == 0) freeFlagged++
            }
            when (ctrl) {
                GlobalVars.ctrlPlayer -> players++
                GlobalVars.ctrlCommand -> command++
                GlobalVars.ctrlProcessor -> {
                    if (flag != 0.0) logicFlagged++
                    logic++
                }
                else -> free++
            }
        }

        player.sendMessage("client.command.count.success".bundle(type.localizedName, total, cap, free, freeFlagged, flagged, unflagged, players, command, logic, logicFlagged))
    }

    // FINISHME: Add unit control/select command(s)

    register("spawn <type> [team|me] [count] [x|c] [y|c]", Core.bundle.get("client.command.spawn.description")) { args, player ->
        val type = findUnit(args[0])
        val team = if (args.size < 2) player.team() else if (args[1].lowercase() == "me") player.team() else findTeam(args[1])
        val count = if (args.size < 3 || !Strings.canParsePositiveInt(args[2])) 1 else args[2].toInt() // FINISHME: When exactly two numbers given after team, treat them as x and y instead of count and x
        val x = if (args.size >= 4 && args[3].lowercase() == "c") Core.input.mouseWorldX() else if (args.size >= 4 && Strings.canParsePositiveFloat(args[3])) args[3].toFloat() * tilesizeF else player.x
        val y = if (args.size >= 5 && args[4].lowercase() == "c") Core.input.mouseWorldY() else if (args.size >= 5 && Strings.canParsePositiveFloat(args[4])) args[4].toFloat() * tilesizeF else player.y

        if (net.client()) Call.sendChatMessage("/js for(let i = 0; i < $count; i++) UnitTypes.$type.spawn(Team.all[${team.id}], $x, $y)")
        else repeat(count) {
            type.spawn(team, x, y)
        }
    }
}
