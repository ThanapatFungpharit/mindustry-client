package mindustry.client.commands

import arc.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.utils.*

/** The helper bots and their zones. */
internal fun registerBotCommands() {
    // Special commands

    register("bots [action] [arg]", "client.command.bots.description".bundle()) { args, player ->
        val action = args.getOrNull(0)?.lowercase() ?: "list"
        val arg = args.getOrNull(1)
        when (action) {
            "spawn", "add" -> mindustry.client.multiclient.MultiClient.spawn(arg?.toIntOrNull() ?: 1)?.let { player.sendMessage(it) }
            "remove" -> if (arg == null || arg == "all") mindustry.client.multiclient.MultiClient.removeAll() else mindustry.client.multiclient.MultiClient.remove(arg.toIntOrNull() ?: 1)
            "mode" -> {
                val mode = mindustry.client.multiclient.MultiClient.Mode.entries.find { it.name.equals(arg, true) }
                if (mode == null) player.sendMessage(Core.bundle.format("client.multiclient.modes", mindustry.client.multiclient.MultiClient.Mode.entries.joinToString { it.name.lowercase() }))
                else {
                    mindustry.client.multiclient.MultiClient.mode = mode
                    player.sendMessage(Core.bundle.format("client.multiclient.mode", mode.name.lowercase()))
                }
            }
            "unit" -> {
                val switcher = mindustry.client.multiclient.UnitSwitcher
                val choice = when (arg?.lowercase()) {
                    null -> null
                    "keep", "off" -> mindustry.client.multiclient.UnitSwitcher.Choice.Keep
                    "core" -> mindustry.client.multiclient.UnitSwitcher.Choice.Core
                    "copy" -> mindustry.client.multiclient.UnitSwitcher.Choice.Copy
                    else -> switcher.parseType(arg)?.let { mindustry.client.multiclient.UnitSwitcher.Choice.Type(it) }
                }
                if (arg != null && choice == null) player.sendMessage(Core.bundle.format("client.multiclient.unit.unknown", arg))
                else {
                    if (choice != null) switcher.choice = choice
                    if (!state.rules.possessionAllowed && switcher.choice is mindustry.client.multiclient.UnitSwitcher.Choice.Type)
                        player.sendMessage(Core.bundle.get("client.multiclient.unit.nopossession"))
                    player.sendMessage(switcher.describe())
                }
            }
            "prefix" -> if (arg.isNullOrBlank()) player.sendMessage(Core.settings.getString("multiclient-prefix")) else Core.settings.put("multiclient-prefix", arg)
            else -> player.sendMessage(mindustry.client.multiclient.MultiClient.describe())
        }
    }

    register("zone [bot/action] [role/name] [radius] [c]", "client.command.zone.description".bundle()) { args, player ->
        val zones = mindustry.client.multiclient.BotZones
        val name = args.getOrNull(1) ?: zones.DEFAULT
        val slot = args.getOrNull(0)?.removePrefix("#")?.toIntOrNull()
        if (slot == null) {
            player.sendMessage(when (args.getOrNull(0)?.lowercase()) {
                null, "list" -> zones.describe() + zones.names().let { if (it.isEmpty()) "" else "\n" + Core.bundle.format("client.zone.presets", it.joinToString()) }
                "clear" -> { zones.clear(); Core.bundle.get("client.zone.cleared") }
                "save" -> Core.bundle.format("client.zone.saved", zones.save(name))
                "load" -> if (zones.load(name)) zones.describe() else Core.bundle.format("client.zone.nopreset", name)
                "delete" -> Core.bundle.format(if (zones.delete(name)) "client.zone.deleted" else "client.zone.nopreset", name)
                else -> Core.bundle.get("client.zone.usage")
            })
            return@register
        }
        val off = args.getOrNull(1).equals("off", true)
        val role = mindustry.client.multiclient.ZoneRole.entries.find { it.name.equals(args.getOrNull(1), true) }
        val atCursor = args.drop(2).any { it.equals("c", true) }
        val size = args.drop(2).firstOrNull { !it.equals("c", true) }
        val radius = if (size == null) 15 else Strings.parseInt(size, -1)
        if (slot !in 1..mindustry.client.multiclient.MultiClient.MAX_BOTS || (role == null && !off) || radius !in 1..zones.MAX_RADIUS) {
            player.sendMessage(Core.bundle.get("client.zone.usage"))
            return@register
        }
        zones.set(slot - 1, role?.let {
            mindustry.client.multiclient.BotZone(it, if (atCursor) control.input.rawTileX() else player.tileX(), if (atCursor) control.input.rawTileY() else player.tileY(), radius)
        })
        player.sendMessage(zones.describe())
    }
}
