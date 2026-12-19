package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.math.*
import arc.scene.ui.layout.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.ctype.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.power.*
import mindustry.world.blocks.production.*
import mindustry.world.blocks.sandbox.*
import mindustry.world.blocks.storage.*
import mindustry.world.consumers.*

/** Looks over a schematic before it's placed: what the core can't pay for, its power balance, banned blocks, and the inputs it doesn't make itself. */
object SchematicCheck {
    class Result(
        /** How many of each item the core is short of */
        @JvmField val missing: Seq<ItemStack>,
        /** Power made minus power used, per second */
        @JvmField val power: Float,
        @JvmField val usesPower: Boolean,
        @JvmField val banned: Seq<Block>,
        /** Items and liquids the factories need that nothing in the schematic provides */
        @JvmField val inputs: Seq<UnlockableContent>
    ) {
        fun lines(): Seq<String> {
            val out = Seq<String>()
            if (banned.any()) out.add(Core.bundle.format("client.schematiccheck.banned", banned.joinToString { name(it) }))
            if (missing.any()) out.add(Core.bundle.format("client.schematiccheck.missing", missing.joinToString(" ") { "${it.amount} ${name(it.item)}" }))
            if (usesPower && power < -0.01f) out.add(Core.bundle.format("client.schematiccheck.power", Strings.autoFixed(-power, 1)))
            if (inputs.any()) out.add(Core.bundle.format("client.schematiccheck.inputs", inputs.joinToString { name(it) }))
            return out
        }
    }

    private fun name(c: UnlockableContent) = if (c.hasEmoji()) c.emoji() else c.localizedName

    private fun <T> Seq<T>.joinToString(separator: String = ", ", transform: (T) -> String) = this.toList().joinToString(separator, transform = transform)

    fun analyze(blocks: Iterable<Pair<Block, Any?>>, core: Building?): Result {
        val cost = ItemSeq()
        val banned = Seq<Block>()
        val needs = OrderedSet<UnlockableContent>()
        val made = ObjectSet<UnlockableContent>()
        var power = 0f
        var usesPower = false
        var drills = false
        var pumps = false
        for ((block, config) in blocks) {
            for (stack in block.requirements) cost.add(stack.item, Mathf.round(stack.amount * state.rules.buildCostMultiplier))
            if (!block.isPlaceable && !banned.contains(block)) banned.add(block)
            if (block is PowerGenerator) power += block.displayedPowerProduction * 60f
            block.consPower?.let { if (!it.buffered) { power -= it.usage * 60f; usesPower = true } }
            when (block) {
                is GenericCrafter -> {
                    block.outputItems?.forEach { made.add(it.item) }
                    block.outputLiquids?.forEach { made.add(it.liquid) }
                }
                is Separator -> block.results.forEach { made.add(it.item) }
                is Unloader, is ItemSource, is LiquidSource -> (config as? UnlockableContent)?.let { made.add(it) }
                is Pump -> pumps = true
                is Drill, is BeamDrill, is WallCrafter -> drills = true
            }
            // Turrets and boosters aside: those work (or wait) without a supply of their own
            if (block is GenericCrafter || block is Separator || block is PowerGenerator) for (cons in block.nonOptionalConsumers) when (cons) {
                is ConsumeItems -> cons.items.forEach { needs.add(it.item) }
                is ConsumeLiquid -> needs.add(cons.liquid)
                is ConsumeLiquids -> cons.liquids.forEach { needs.add(it.liquid) }
            }
        }
        val inputs = Seq<UnlockableContent>()
        for (c in needs) {
            if (made.contains(c)) continue
            // What a drill or pump yields depends on where it's placed: give it the benefit of the doubt
            if (drills && c is Item && c in RatioCalculator.minable) continue
            if (pumps && c is Liquid) continue
            inputs.add(c)
        }
        val missing = Seq<ItemStack>()
        if (core != null && !state.rules.infiniteResources && !core.team.rules().infiniteResources)
            for (stack in cost) if (core.items[stack.item] < stack.amount) missing.add(ItemStack(stack.item, stack.amount - core.items[stack.item]))
        return Result(missing, power, usesPower, banned, inputs)
    }

    fun analyze(schematic: Schematic) = analyze(schematic.tiles.map { Pair(it.block, it.config) }, if (state.isGame) player.core() else null)

    /** For the HUD while a schematic is about to be placed; empty when there is nothing to warn about. */
    fun heldLines(): Seq<String> {
        val input = control.input
        if (!Core.settings.getBool("schematiccheck") || input.lastSchematic == null || input.selectPlans.isEmpty) return Seq()
        return analyze(input.selectPlans.map { Pair(it.block, it.config) }, player.core()).lines()
    }

    /** Adds the findings to the schematic info dialog, which shows the cost and power itself. */
    @JvmStatic
    fun build(table: Table, schematic: Schematic) {
        val result = analyze(schematic)
        if (result.banned.any() && state.isGame) table.add(Core.bundle.format("client.schematiccheck.banned", result.banned.joinToString { name(it) })).pad(4f).row()
        if (result.inputs.any()) table.add(Core.bundle.format("client.schematiccheck.inputs", result.inputs.joinToString { name(it) })).color(Color.lightGray).pad(4f).row()
    }
}
