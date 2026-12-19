package mindustry.client.utils

import arc.struct.*
import mindustry.Vars.*
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.environment.*
import mindustry.world.blocks.production.*
import mindustry.world.consumers.*

/** Works out how many factories and drills it takes to make an item at a given rate, all the way down to the ores. */
object RatioCalculator {
    /** One item of the production chain, made at [rate] per second by [count] of [block], which is null when it has to come from elsewhere. */
    class Step(@JvmField val item: Item, @JvmField val rate: Float, @JvmField val block: Block?, @JvmField val count: Float)
    /** [power], [liquids] (per second) and [heat] are the totals for exactly the needed counts, before rounding up. */
    class Plan(@JvmField val steps: List<Step>, @JvmField val power: Float, @JvmField val liquids: Map<Liquid, Float>, @JvmField val heat: Float)

    /** Items that some floor, ore or wall drops. */
    val minable: Set<Item> by lazy {
        content.blocks().mapNotNull { b -> (b as? Floor)?.itemDrop ?: b.itemDrop }.toSet()
    }

    private fun usable(block: Block) = block.isPlaceable && (state.isMenu || block.unlockedNow())

    /** The blocks that can make [item], crafters first. */
    fun sources(item: Item): List<Block> {
        val crafters = content.blocks().filter { it is GenericCrafter && usable(it) && it.outputItems?.any { o -> o.item == item } == true }
        val drills = if (item !in minable) emptyList() else content.blocks().filter {
            it is Drill && usable(it) && it.tier >= item.hardness && it.blockedItems?.contains(item) != true
        }
        return crafters + drills
    }

    /** What to use for [item] unless told otherwise: the best drill for ores, else the first crafter. */
    fun defaultSource(item: Item): Block? {
        val all = sources(item)
        val drills = all.filterIsInstance<Drill>()
        // A drill that can't run without a liquid is only the default when no other can mine the item
        val simple = drills.filter { d -> d.nonOptionalConsumers.none { it is ConsumeLiquidBase || it is ConsumeLiquids } }
        return simple.ifEmpty { drills }.maxByOrNull { output(it, item) / (it.size * it.size) } ?: all.firstOrNull()
    }

    /** Items per second one [block] makes of [item]: crafters at full efficiency, drills fully on ore and without water. */
    fun output(block: Block, item: Item): Float = when (block) {
        is GenericCrafter -> (block.outputItems?.find { it.item == item }?.amount ?: 0) * 60f / block.craftTime
        is Drill -> 60f / block.getDrillTime(item) * block.size * block.size
        else -> 0f
    }

    /** @param choose which block makes an item; null means it's delivered from elsewhere */
    fun solve(target: Item, rate: Float, choose: (Item) -> Block? = ::defaultSource): Plan {
        val rates = LinkedHashMap<Item, Float>()
        val blocks = HashMap<Item, Block?>()
        fun add(item: Item, amount: Float, path: List<Item>) {
            // Needing the item to make itself (through a loop of recipes): take it from elsewhere rather than going around forever
            if (item in path) return
            rates[item] = (rates[item] ?: 0f) + amount
            val block = blocks.getOrPut(item) { choose(item)?.takeIf { output(it, item) > 0f } } ?: return
            if (block !is GenericCrafter) return
            val count = amount / output(block, item)
            for (cons in block.nonOptionalConsumers) if (cons is ConsumeItems)
                for (stack in cons.items) add(stack.item, stack.amount * 60f / block.craftTime * count, path + item)
        }
        add(target, rate, emptyList())

        var power = 0f
        var heat = 0f
        val liquids = LinkedHashMap<Liquid, Float>()
        val steps = rates.map { (item, r) ->
            val block = blocks[item] ?: return@map Step(item, r, null, 0f)
            val count = r / output(block, item)
            block.consPower?.let { if (!it.buffered) power += it.usage * 60f * count }
            if (block is HeatCrafter) heat += block.heatRequirement * count
            for (cons in block.nonOptionalConsumers) when (cons) {
                is ConsumeLiquid -> liquids[cons.liquid] = (liquids[cons.liquid] ?: 0f) + cons.amount * 60f * count
                is ConsumeLiquids -> cons.liquids.forEach { liquids[it.liquid] = (liquids[it.liquid] ?: 0f) + it.amount * 60f * count }
            }
            Step(item, r, block, count)
        }
        return Plan(steps, power, liquids, heat)
    }
}
