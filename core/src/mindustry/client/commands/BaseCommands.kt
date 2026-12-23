package mindustry.client.commands

import arc.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.antigrief.*
import mindustry.client.navigation.*
import mindustry.client.ui.*
import mindustry.client.utils.*
import mindustry.core.*
import mindustry.entities.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.world.blocks.distribution.*
import mindustry.world.blocks.distribution.DirectionalUnloader.*
import mindustry.world.blocks.power.*
import mindustry.world.blocks.power.PowerNode.*
import mindustry.world.blocks.sandbox.*
import mindustry.world.blocks.storage.*
import mindustry.world.blocks.storage.Unloader.*
import kotlin.math.*

/** Information about the team's base and the map, and repairs to its power and supply. */
internal fun registerBaseCommands() {
    register("rates [seconds]", Core.bundle.get("client.command.rates.description")) { args, player ->
        val seconds = if (args.isNotEmpty()) Strings.parseInt(args[0], -1) else 60
        if (seconds !in 1..CoreRates.MAX_SECONDS) {
            player.sendMessage(Core.bundle.format("client.command.rates.invalid", CoreRates.MAX_SECONDS))
            return@register
        }
        val span = min(seconds, CoreRates.available())
        if (span <= 0) {
            player.sendMessage(Core.bundle.get("client.command.rates.nodata"))
            return@register
        }
        val rates = CoreRates.rates(span)
        val result = buildString {
            append(Core.bundle.format("client.command.rates.header", span))
            if (rates.isEmpty) append('\n').append(Core.bundle.get("client.command.rates.nochange"))
            for ((item, rate) in rates) {
                val color = if (rate > 0) "[lime]+" else "[scarlet]"
                append("\n").append(item.emoji()).append(" [white]").append(item.localizedName).append(": ").append(color)
                    .append(Strings.autoFixed(rate, 1)).append("[lightgray]/min")
            }
        }
        player.sendMessage(result)
    }

    register("starving", Core.bundle.get("client.command.starving.description")) { _, player ->
        val causes = StarvationFinder.report()
        player.sendMessage(if (causes.isEmpty()) Core.bundle.get("client.command.starving.none") else buildString {
            append(Core.bundle.format("client.command.starving.header", causes.sumOf { it.second }))
            for ((cause, affected) in causes.take(10))
                append("\n").append(Core.bundle.format("client.command.starving.entry", affected, cause.build.block.localizedName, cause.build.tileX(), cause.build.tileY(), cause.describe()))
            if (causes.size > 10) append("\n[lightgray]+").append(causes.size - 10)
        })
    }

    register("waves [count]", Core.bundle.get("client.command.waves.description")) { args, player ->
        player.sendMessage(WaveReadiness.describe((if (args.isEmpty()) 10 else Strings.parseInt(args[0], 10)).coerceIn(1, 50)))
    }

    register("refill", Core.bundle.get("client.command.refill.description")) { _, _ -> AmmoOverlay.refill() }

    register("deathreport", Core.bundle.get("client.command.deathreport.description")) { _, player ->
        player.sendMessage(DeathReport.last ?: Core.bundle.get("client.command.back.none"))
    }

    register("ratio [item] [rate]", Core.bundle.get("client.command.ratio.description")) { args, player ->
        val rate = args.getOrNull(1)?.let { Strings.parseFloat(it, -1f) }
        if (rate != null && rate <= 0f) player.sendMessage(Core.bundle.get("client.command.ratio.invalid"))
        else RatioDialog.show(args.getOrNull(0)?.let { findItem(it) }, rate)
    }

    register("fixpower [c]", Core.bundle.get("client.command.fixpower.description")) { args, player ->
        val start = Time.nanos()
        val diodeLinks = PowerDiode.connections(player.team()) // Must be run on the main thread
        val grids = Groups.powerGraph.array.select { it.graph().all.first().team == player.team() }.associate { it.graph().getID() to it.graph().all.copy() }
        val confirmed = args.any() && args[0] == "c" // Don't configure by default
        val inProgress = !configs.isEmpty()
        var n = 0
        var confs = 0
        val newLinks = IntMap<IntSet>()
        val configCache = Seq<Point2>(Point2::class.java) // Stores the partial config for this node
        for ((grid, buildings) in grids) { // This is horrible but *mostly* works somehow FINISHME: rewrite this to work in realtime so that its not cursed
            for (nodeBuild in buildings) {
                if (nodeBuild !is PowerNodeBuild) continue
                val nodeBlock = nodeBuild.block as PowerNode
                var links = nodeBuild.power.links.size
                nodeBlock.getPotentialLinks(nodeBuild.tile, player.team()) { link ->
                    val min = min(grid, link.power.graph.getID())
                    val max = max(grid, link.power.graph.getID())
                    if (diodeLinks.any { it[0] == min && it[1] == max }) return@getPotentialLinks // Don't connect across diodes
                    if (++links > nodeBlock.maxNodes) return@getPotentialLinks // Respect max links
                    val t = newLinks.get(grid) { IntSet.with(grid) }
                    val l = newLinks.get(link.power.graph.getID(), IntSet())
                    if (l.add(grid) && t.add(link.power.graph.getID())) {
                        l.addAll(t)
                        newLinks.put(link.power.graph.getID(), l)
                        configCache.add(Point2(link.tileX() - nodeBuild.tileX(), link.tileY() - nodeBuild.tileY()))
                        n++
                    }
                }
                if (!configCache.isEmpty) {
                    confs++
                    if (confirmed && !inProgress) configs.add(ConfigRequest(nodeBuild, nodeBuild.config(configCache).toArray()))
                    configCache.clear()
                }
            }
        }

        val msg = ui.chatfrag.addMsg("")

        msg.message = when {
            confirmed && inProgress -> Core.bundle.format("client.command.fixpower.inprogress", configs.size, n, confs)
            confirmed -> { // Actually fix the connections
                configs.add { // This runs after the connections are made
                    val active = Groups.powerGraph.array.select { it.graph().all.first().team == player.team() && it.graph().all.contains { it !is ItemBridge.ItemBridgeBuild || it.shouldConsume() } }.size // We don't care about unlinked bridge ends
                    msg.message = Core.bundle.format("client.command.fixpower.success", n, active, confs)
                    msg.format()
                }
                Core.bundle.format("client.command.fixpower.confirmed", n, confs)
            }
            else -> Core.bundle.format("client.command.fixpower.confirm", n, grids.size, confs)
        }
        msg.format()

        Log.debug("Ran fixpower in @ms", Time.millisSinceNanos(start))
    }

    register("mapinfo [team]", Core.bundle.get("client.command.mapinfo.description")) { args, player ->
        val team = if (args.isEmpty()) player.team() else findTeam(args[0])
        player.sendMessage(with(state) {
            """
            [accent]Name: ${map.name()}[accent] (by: ${map.author()}[accent])
            Size: ${world.width()}x${world.height()}
            Team: ${team.name}
            Map Time: ${UI.formatTime(tick.toFloat())}
            Build Speed (Unit Factories): ${rules.buildSpeed(team)}x (${rules.unitBuildSpeed(team)}x)
            Build Cost (Refund): ${rules.buildCostMultiplier}x (${rules.deconstructRefundMultiplier}x)
            Block Health (Damage): ${rules.blockHealth(team)}x (${rules.blockDamage(team)}x)
            Unit Damage: ${rules.unitDamage(team)}x
            Unit Health: ${rules.unitHealth(team)}x
            Core Capture: ${rules.coreCapture}
            Core Incinerates: ${rules.coreIncinerates}
            Core Modifies Unit Cap: ${rules.unitCapVariable}
            Only Deposit Core: ${rules.onlyDepositCore}
            """.trimIndent()
        })
    }

    register("unloaders <item> [enabledOnly] [setOnly]", Core.bundle.get("client.command.unloaders.description")) { args, player ->
        val item = findItem(args[0])
        val enabledOnly = args.size < 2 || parseBool(args[1])
        val setOnly = args.size < 3 || parseBool(args[2])

        val linkedCores = ObjectSet<Building>()
        player.team().cores().forEach { core ->  // Add all cores and their adjacent containers/vaults to the list
            linkedCores.add(core)
            core.proximity.forEach {
                if ((it.block as? StorageBlock)?.coreMerge == true) linkedCores.add(it)
            }
        }

        val coords = ObjectSet<Building>()
        for (core in linkedCores) { // Iterate through proximity of all cores & adjacent vaults looking for unloaders of the specified type
            core.proximity.forEach {
                if (it !is UnloaderBuild && !(it is DirectionalUnloaderBuild && (it.block as? DirectionalUnloader)?.allowCoreUnload == true)) return@forEach
                if (!it.enabled && enabledOnly) return@forEach
                if (it.config() != item && (setOnly || it.config() != null)) return@forEach
                if (it is DirectionalUnloaderBuild && !linkedCores.contains(it.back())) return@forEach // Erekir unloaders only unload from the tile behind
                if (!coords.add(it)) return@forEach // We have already printed this tile's coords

                Notify.chat("[accent](${it.tileX()}, ${it.tileY()})")
            }
        }
    }

    register("voids [count]", Core.bundle.get("client.command.voids.description")) { args, player ->
        var count = 1
        if (args.isNotEmpty()) {
            try {
                count = args[0].toInt()
            }
            catch (e: Exception) {
                player.sendMessage(Core.bundle.get("client.command.voids.invalidargs"))
            }
        }
        if (count == 0) count = -1

        clientThread.post {
            val voids = Seq<Building>()
            for (tile in world.tiles) {
                if (tile.block() is PowerVoid) voids.add(tile.build)
            }
            voids.sort { c -> player.dst(c) }

            if (voids.size > 0) {
                val sb = StringBuilder()
                if (count > 0) sb.append(Core.bundle.format("client.command.voids.list", voids.size, count))
                else sb.append(Core.bundle.format("client.command.voids.listall", voids.size))
                for (void in voids) {
                    if (count == 0) break
                    sb.append(String.format("(%d,%d) ", void.tileX(), void.tileY()))
                    if (count > 0) count--
                }
                Core.app.post { player.sendMessage(sb.toString()) }
            }
            else Core.app.post { player.sendMessage(Core.bundle.get("client.command.voids.novoids")) }
        }
    }

    register("bannedcontent", Core.bundle.get("client.command.bannedcontent.description")) { _, player ->
        val sb = StringBuilder(Core.bundle.get("client.command.bannedcontent.text")).append(" ")
        state.rules.bannedUnits.forEach { sb.append(it.localizedName).append(" ") }
        state.rules.bannedBlocks.forEach { sb.append(it.localizedName).append(" ") }
        player.sendMessage(sb.toString())
    }
}
