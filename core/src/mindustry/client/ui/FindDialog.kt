package mindustry.client.ui

import arc.*
import arc.func.*
import arc.graphics.*
import arc.input.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.ai.*
import mindustry.client.*
import mindustry.client.utils.*
import mindustry.core.*
import mindustry.ctype.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.ui.*
import mindustry.ui.dialogs.*
import mindustry.world.*
import mindustry.world.blocks.*
import mindustry.world.blocks.units.*

/** Finds buildings on the map, optionally filtered by their configuration (sorter item, unloader item, message text...). */
object FindDialog : BaseDialog("@client.find") {
    private const val rows = 2
    private const val cellSize = 60f
    private const val minColumns = 4
    private const val maxColumns = 8

    /** Responsive: recomputed from the window width on resize so the grid fits narrow and wide screens. */
    private var columns = maxColumns
    private val gridSize get() = columns * rows
    private val contentWidth get() = columns * (cellSize + 4f)
    /** Cells whose width tracks [contentWidth]; kept so they can be resized in place. */
    private val widthCells = mutableListOf<Cell<*>>()

    private val searchField = TextField()
    private val allyOnly = CheckBox("@client.find.allyonly")
    private val grid = Table()
    private val header = Table()
    private val configTable = Table()
    private val configTextField = TextField()

    /** Every block that can exist as a building. */
    private val buildable by lazy {
        content.blocks().select { it.hasBuilding() && it !is ConstructBlock }.toList()
    }
    private var guesses: List<Block> = emptyList()
    private var selected: Block? = null
    /** How many of each block are currently on the map (respecting [allyOnly]). */
    private val counts = ObjectIntMap<Block>()

    /** Sentinel for "don't filter by config". A null filter means "only unconfigured buildings". */
    private object AnyConfig
    private var configFilter: Any? = AnyConfig

    init {
        cont.top()
        widthCells.add(cont.table { top ->
            top.image(Icon.zoom).padRight(8f)
            top.add(searchField).growX()
            top.add(allyOnly).padLeft(12f)
        }.padBottom(8f))
        cont.row()
        searchField.setMessageText("@client.find.search")
        widthCells.add(cont.add(grid))
        cont.row()
        widthCells.add(cont.image().color(Pal.gray).height(3f).pad(8f, 0f, 8f, 0f))
        cont.row()
        widthCells.add(cont.add(header).left())
        cont.row()
        widthCells.add(cont.add(configTable).padTop(6f))
        cont.row()

        columns = computeColumns()
        applyWidths()
        onResize {
            val newColumns = computeColumns()
            if (newColumns != columns) {
                columns = newColumns
                applyWidths()
                updateGuesses()
            }
        }

        searchField.typed { updateGuesses() }
        allyOnly.changed { refresh() }
        keyDown(KeyCode.enter) { search() }

        configTextField.setMessageText("@client.find.config.text")

        addCloseButton()
        buttons.button("@client.find.go", Icon.zoom) { search() }.size(210f, 64f).disabled { selected == null }

        shown(::setup)
    }

    private fun setup() {
        searchField.clearText()
        refresh()
        Core.app.post { Core.app.post { searchField.requestKeyboard() } }
    }

    /** Recounts the buildings on the map, then rebuilds everything. */
    private fun refresh() {
        counts.clear()
        if (state.isGame) Groups.build.each { if (candidate(it)) counts.increment(it.block) }
        updateGuesses()
    }

    /** Enemy buildings only count once they have been seen: the dialog must not reveal what the fog hides. */
    private fun candidate(build: Building) = build.team == player.team() ||
        (!allyOnly.isChecked && (build.wasVisible || !build.inFogTo(player.team())))

    private fun updateGuesses() {
        val query = searchField.text.trim()
        guesses = if (query.isEmpty()) { // Nothing typed: show the most common buildings on the map
            buildable.filter { counts[it] > 0 }.sortedByDescending { counts[it] }
        } else {
            val spaced = " " in query
            buildable.sortedWith(compareBy<Block> {
                biasedLevenshtein(if (spaced) it.localizedName else it.localizedName.replace(" ", ""), query, false, true)
            }.thenByDescending { counts[it] })
        }.take(gridSize)
        select(guesses.firstOrNull())
    }

    /** How many grid columns fit in the current window, clamped to a readable range. */
    private fun computeColumns(): Int = ClientTheme.fitColumns(cellSize + 4f, minColumns, maxColumns)

    private fun applyWidths() {
        widthCells.forEach { it.width(contentWidth) }
        cont.invalidateHierarchy()
    }

    private fun select(block: Block?) {
        if (block != selected) {
            selected = block
            configFilter = AnyConfig
            configTextField.clearText()
        }
        rebuildGrid()
        rebuildHeader()
        rebuildConfigs()
    }

    private fun rebuildGrid() {
        grid.clear()
        grid.left()
        if (guesses.isEmpty()) {
            grid.add("@client.find.empty").color(Color.lightGray).height(cellSize * 2 + 8f)
            return
        }
        for ((i, block) in guesses.withIndex()) {
            val count = counts[block]
            grid.button({ b ->
                b.stack(
                    Image(block.uiIcon).apply { if (count == 0) setColor(Color.gray) },
                    Table { t -> t.bottom().right(); if (count > 0) t.add(count.toString(), Styles.outlineLabel).fontScale(0.75f) }
                ).size(iconLarge)
            }, Styles.clearTogglei) { select(block) }
                .checked { block == selected }
                .tooltip(block.localizedName)
                .size(cellSize).pad(2f)
            if ((i + 1) % columns == 0) grid.row()
        }
    }

    private fun rebuildHeader() {
        header.clear()
        val block = selected ?: return
        header.left()
        header.image(block.uiIcon).size(iconMed).padRight(8f)
        header.add(block.localizedName).color(Pal.accent).padRight(8f)
        val count = counts[block]
        header.add(if (count > 0) Core.bundle.format("client.find.onmap", count) else Core.bundle.get("client.find.noneonmap")).color(Color.lightGray)
    }

    /** The building's config, mapped to something comparable and displayable (e.g. unit factory plan index -> unit type). */
    private fun configOf(build: Building): Any? {
        val config = build.config()
        if (build is UnitFactory.UnitFactoryBuild) {
            val plans = (build.block as UnitFactory).plans
            return if (config is Int && config >= 0 && config < plans.size) plans[config].unit else null
        }
        return config
    }

    /** Whether config values of this kind can be grouped into a set of filter buttons. */
    private fun groupable(value: Any?) = value == null || value is UnlockableContent || value is Boolean ||
        value is UnitCommand || value is UnitStance || value is Enum<*>

    private fun label(value: Any?): String = when (value) {
        null -> Core.bundle.get("client.find.config.none")
        is UnitCommand -> value.localized()
        is UnitStance -> value.localized()
        is UnlockableContent -> value.localizedName
        is Boolean -> Core.bundle.get(if (value) "on" else "off")
        is Enum<*> -> value.name
        else -> value.toString()
    }

    private fun icon(value: Any?): Drawable? = when (value) {
        null -> Icon.cancel
        is UnitCommand -> value.getIcon()
        is UnitStance -> value.getIcon()
        is UnlockableContent -> TextureRegionDrawable(value.uiIcon)
        else -> null
    }

    /** Rebuilds the config filter from the configs that the selected block's buildings currently have. */
    private fun rebuildConfigs() {
        configTable.clear()
        val block = selected ?: return
        if (counts[block] == 0) return

        val options = LinkedHashMap<Any?, Int>()
        var hasText = false
        Groups.build.each { build ->
            if (build.block != block || !candidate(build)) return@each
            val config = configOf(build)
            if (config is String) hasText = true
            else if (groupable(config)) options[config] = (options[config] ?: 0) + 1
        }

        val showOptions = options.keys.any { it != null }
        if (configFilter !== AnyConfig && (!showOptions || configFilter !in options)) configFilter = AnyConfig
        if (!showOptions && !hasText) return

        configTable.left()
        configTable.add("@client.find.config").color(Color.lightGray).left().padBottom(4f).row()
        if (showOptions) {
            val buttons = Table().left()
            val entries = listOf<Pair<Any?, Int>>(AnyConfig to counts[block]) +
                options.entries.sortedWith(compareBy<Map.Entry<Any?, Int>> { it.key == null }.thenByDescending { it.value }).map { it.key to it.value }
            for ((i, entry) in entries.withIndex()) {
                val (value, count) = entry
                val icon = if (value === AnyConfig) null else icon(value)
                buttons.button({ b ->
                    when {
                        value === AnyConfig -> b.add("@client.find.config.any").padRight(6f)
                        icon != null -> b.image(icon).size(iconMed).padRight(6f)
                        else -> b.add(label(value)).padRight(6f)
                    }
                    b.add(count.toString()).color(Color.lightGray)
                }, Styles.clearTogglet) { configFilter = value }
                    .checked { value === configFilter || (value != null && value !== AnyConfig && value == configFilter) }
                    .tooltip(if (value === AnyConfig) Core.bundle.get("client.find.config.any") else label(value))
                    .minWidth(cellSize * 1.5f).height(48f).pad(2f)
                if ((i + 1) % 5 == 0) buttons.row()
            }
            configTable.pane(Styles.noBarPane, buttons).scrollX(false).maxHeight(220f).growX().row()
        }
        if (hasText) configTable.add(configTextField).growX().padTop(6f)
    }

    private fun matchesConfig(build: Building): Boolean {
        val text = configTextField.text
        if (configFilter === AnyConfig && text.isEmpty()) return true
        val config = configOf(build)
        if (configFilter !== AnyConfig && config != configFilter) return false
        if (text.isNotEmpty() && (config !is String || !Strings.stripColors(config).contains(text, true))) return false
        return true
    }

    private fun filterDescription(): String {
        val parts = mutableListOf<String>()
        if (configFilter !== AnyConfig) parts += label(configFilter)
        if (configTextField.text.isNotEmpty()) parts += "\"${configTextField.text}\""
        return if (parts.isEmpty()) "" else " [lightgray](${parts.joinToString(", ")})[]"
    }

    private fun search() {
        val block = selected ?: return
        val results = Seq<Building>()
        Groups.build.each { if (it.block == block && candidate(it) && matchesConfig(it)) results.add(it) }

        val name = block.localizedName + filterDescription()
        if (results.isEmpty) {
            ui.chatfrag.addMessage(Core.bundle.format("client.find.notfound", name))
        } else {
            val closest = results.min(Floatf { it.dst2(player) })
            ClientVars.lastSentPos.set(closest.tileX().toFloat(), closest.tileY().toFloat())
            val msg = ui.chatfrag.addMsg(Core.bundle.format("client.find.found", name, closest.tileX().toString(), closest.tileY().toString(), results.size))
            NetClient.findCoords(msg)
            FindMarker.show(closest, results)
        }
        Core.app.post(::hide)
    }
}
