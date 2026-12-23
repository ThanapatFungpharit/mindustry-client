package mindustry.client.ui

import arc.*
import arc.graphics.*
import arc.math.*
import arc.scene.ui.layout.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.type.*
import mindustry.ui.*
import mindustry.ui.dialogs.*
import mindustry.world.*

/** Pick an item and a rate, and see the factories, drills and power it takes, with the player's own schematics for it. */
object RatioDialog : BaseDialog("@client.ratio") {
    private const val MAX_SCHEMATICS = 8
    private var item: Item? = null
    private var rate = 1f
    /** Blocks picked by the player over the default, cleared when the dialog opens as maps ban different blocks. */
    private val choices = ObjectMap<Item, Block>()
    private val result = Table()

    init {
        addCloseButton()
        shown { choices.clear(); setup() }
        onResize { setup() }
    }

    fun show(item: Item?, rate: Float?) {
        if (item != null) this.item = item
        if (rate != null) this.rate = rate
        show()
    }

    private fun setup() {
        cont.clear()
        cont.top()
        val columns = ClientTheme.fitColumns(48f, 6, 16)
        cont.table { t ->
            var i = 0
            for (option in content.items()) {
                if (RatioCalculator.sources(option).isEmpty()) continue
                if (item == null) item = option
                t.button(Icon.none, Styles.clearNoneTogglei, 32f) { item = option; rebuild() }.size(44f).checked { item == option }.tooltip(option.localizedName)
                    .get().style.imageUp = arc.scene.style.TextureRegionDrawable(option.uiIcon)
                if (++i % columns == 0) t.row()
            }
        }.row()
        cont.table { t ->
            t.add("@client.ratio.rate").padRight(8f)
            t.field(Strings.autoFixed(rate, 2)) { rate = Strings.parseFloat(it, rate); rebuild() }.valid { Strings.parseFloat(it, -1f) > 0f }.width(120f)
        }.pad(8f).row()
        cont.pane(result).grow().get().setScrollingDisabled(true, false)
        rebuild()
    }

    private fun rebuild() {
        result.clear()
        result.top()
        val target = item
        if (target == null || rate <= 0f) return
        val plan = RatioCalculator.solve(target, rate) { choices.get(it) ?: RatioCalculator.defaultSource(it) }
        result.table { t ->
            t.defaults().pad(5f).left()
            for (step in plan.steps) {
                t.image(step.item.uiIcon).size(32f)
                t.add(step.item.localizedName)
                t.add(Core.bundle.format("client.ratio.persecond", Strings.autoFixed(step.rate, 2))).color(Color.lightGray)
                val block = step.block
                if (block == null) {
                    t.add("@client.ratio.elsewhere").color(Color.scarlet).colspan(3).row()
                    continue
                }
                t.image(block.uiIcon).size(32f)
                t.add("[accent]${Mathf.ceil(step.count - 0.001f)}[]x ${block.localizedName} [lightgray](${Strings.autoFixed(step.count, 2)})")
                val options = RatioCalculator.sources(step.item)
                if (options.size > 1) t.button(Icon.refreshSmall, Styles.clearNonei) {
                    choices.put(step.item, options[(options.indexOf(block) + 1) % options.size])
                    rebuild()
                }.size(40f).tooltip("@client.ratio.change") else t.add()
                t.row()
            }
        }.row()
        result.table { t ->
            t.defaults().pad(6f)
            if (plan.power > 0f) t.add(Core.bundle.format("client.ratio.power", Strings.autoFixed(plan.power, 1))).color(Pal.powerLight)
            if (plan.heat > 0f) t.add(Core.bundle.format("client.ratio.heat", Strings.autoFixed(plan.heat, 1))).color(Color.orange)
            for ((liquid, amount) in plan.liquids) {
                t.image(liquid.uiIcon).size(28f)
                t.add(liquid.localizedName + " " + Core.bundle.format("client.ratio.persecond", Strings.autoFixed(amount, 1)))
            }
        }.row()
        plan.steps.first().block?.let { buildSchematics(it) }
    }

    private fun buildSchematics(block: Block) {
        val matches = schematics.all().map { s -> s to s.tiles.count { it.block == block } }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<mindustry.game.Schematic, Int>> { it.second }.thenBy { it.first.tiles.size }).take(MAX_SCHEMATICS)
        result.image().color(Pal.gray).height(3f).growX().pad(8f).row()
        result.add(Core.bundle.format(if (matches.isEmpty()) "client.ratio.noschematics" else "client.ratio.schematics", block.localizedName)).pad(4f).row()
        for ((schematic, count) in matches) {
            result.button("${schematic.name()} [lightgray](${count}x, ${schematic.width}x${schematic.height})", Styles.flatt) {
                if (state.isMenu) ui.schematics.showInfo(schematic)
                else if (!(state.rules.schematicsAllowed || Core.settings.getBool("forceallowschematics"))) ui.showInfo("@schematic.disabled")
                else {
                    control.input.useSchematic(schematic)
                    hide()
                }
            }.height(42f).minWidth(320f).pad(2f).wrap(false)
            result.row()
        }
    }
}
