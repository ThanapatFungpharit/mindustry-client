package mindustry.client.commands

import arc.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.ui.*
import mindustry.client.utils.*
import mindustry.gen.*

/** Seer and muted players. */
internal fun registerModerationCommands() {
    register("mute <player>", Core.bundle.get("client.command.mute.description")) { args, player ->
        val id = args[0].toIntOrNull()
        val target = if (id != null && Groups.player.getByID(id) != null) Groups.player.getByID(id)
        else Groups.player.minBy { p -> biasedLevenshtein(p.name, args[0]) }

        player.sendMessage(Core.bundle.format("client.command.mute.success", target.coloredName(), target.id))
        val previous = mutedPlayers.firstOrNull { pair -> pair.first.name == target.name || pair.second == target.id }
        if (previous != null) mutedPlayers.remove(previous)
        mutedPlayers.add(Pair(target, target.id))
    }

    register("unmute <player>", Core.bundle.get("client.command.unmute.description")) { args, player ->
        val id = args[0].toIntOrNull()
        val target = Groups.player.minBy { p -> biasedLevenshtein(p.name, args[0]) }
        val match = mutedPlayers.firstOrNull { p -> (id != null && p.second == id) || (p.first != null && p.first.name == target.name) }
        if (match != null) {
            if (target != null) player.sendMessage(Core.bundle.format("client.command.unmute.success", target.coloredName(), target.id))
            else player.sendMessage(Core.bundle.format("client.command.unmute.byid", match.second))
            mutedPlayers.remove(match)
        }
        else player.sendMessage(Core.bundle.get("client.command.unmute.notmuted"))
    }

    register("clearmutes", Core.bundle.get("client.command.clearmutes.description")) { _, player ->
        player.sendMessage(Core.bundle.get("client.command.clearmutes.success"))
        mutedPlayers.clear()
    }

    register("seer", "client.command.seer.description".bundle()) { _, player ->
        if (!Core.settings.getBool("seer-enabled")) {
            player.sendMessage(Core.bundle.get("client.command.seer.disabled"))
            return@register
        }
        SeerDialog.show()
    }
}
