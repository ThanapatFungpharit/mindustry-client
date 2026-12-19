package mindustry.client.ui

import arc.*
import arc.graphics.*
import arc.math.geom.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.*
import mindustry.client.*
import mindustry.client.antigrief.*
import mindustry.client.utils.*
import mindustry.core.*
import mindustry.gen.*
import mindustry.ui.*
import mindustry.ui.dialogs.*
import java.time.*

/** Lists the players Seer has seen, highest score first. Clicking one shows what they did. */
object SeerDialog : BaseDialog("@client.seer.title") {
    private val list = Table().top()
    private var query = ""

    init {
        val search = cont.searchBar { query = it; rebuild() }
        cont.add("@client.seer.copyhint").color(ClientTheme.muted).padBottom(8f).row()
        cont.pane(list).grow().maxWidth(CONTENT_WIDTH).scrollX(false)

        addCloseButton()
        buttons.button("@settings", Icon.settings) {
            // FINISHME: Separate UI
            hide()
            Vars.ui.settings.show()
            Vars.ui.settings.visible(4) // Activate client settings
        }

        shown {
            search.clearText()
            query = ""
            rebuild()
        }
    }

    private fun ago(time: Instant) = Core.bundle.format("client.seer.ago", UI.formatTime(Time.timeSinceMillis(time.toEpochMilli()) / 1000f * 60f))

    private fun rebuild() {
        list.clear()
        val matches = Seer.players
            .select { query.isBlank() || it.lastInstance.name.contains(query, true) || it.id.toString().contains(query) || biasedLevenshtein(query, it.lastInstance.name) < 3 }
            .sort { a, b -> b.score.compareTo(a.score) } // Highest score first
        if (matches.isEmpty) list.emptyState("@client.seer.noplayers")
        for (data in matches) {
            list.button({ b ->
                b.left().margin(8f, 12f, 8f, 12f)
                b.table { info ->
                    info.left().defaults().left()
                    info.add(data.lastInstance.name).growX().ellipsis(true).row()
                    info.add(Core.bundle.format("client.seer.seen", data.id, ago(data.firstJoined))).color(ClientTheme.muted)
                }.growX()
                b.add(Strings.autoFixed(data.score, 1)).color(if (data.score > 0f) ClientTheme.accent else ClientTheme.muted).padLeft(12f)
            }, Styles.grayt) { showTimeline(data) }.growX().pad(3f).row()
        }
    }

    /** What [data]'s player did to earn their score, newest first, with buttons to look at each spot and to undo it all. */
    fun showTimeline(data: Seer.PlayerData) {
        dialog(Core.bundle.format("client.seer.timeline", data.lastInstance.name)) {
            cont.add(Core.bundle.format("client.seer.summary", data.id, Strings.autoFixed(data.score, 1))).color(ClientTheme.muted).padBottom(8f).row()
            cont.pane { t ->
                t.top()
                if (data.events.isEmpty) t.emptyState("@client.seer.noevents")
                for (i in data.events.size - 1 downTo 0) {
                    val event = data.events[i]
                    t.card { c ->
                        c.table { info ->
                            info.left().defaults().left()
                            info.add(event.describe()).growX().wrap().row()
                            info.label { ago(event.time) }.color(ClientTheme.muted)
                        }.growX()
                        c.add("+${Strings.autoFixed(event.points, 1)}").color(ClientTheme.danger).pad(0f, 12f, 0f, 12f)
                        c.button("(${event.x}, ${event.y})", Icon.eyeSmall, Styles.cleart) { jump(event.x, event.y); hide() }.size(160f, 40f)
                    }.row()
                }
            }.grow().maxWidth(CONTENT_WIDTH).scrollX(false).row()
            addCloseButton()
            buttons.button("@client.seer.copyid", Icon.copy) { Core.app.clipboardText = data.id.toString() }
            buttons.button("@client.seer.undo", Icon.undo) {
                if (undoAll(data.id)) hide()
            }.disabled { Vars.player.dead() }
        }.show()
    }

    fun jump(x: Int, y: Int) {
        this.hide()
        Spectate.spectate(Vec2(x * Vars.tilesizeF, y * Vars.tilesizeF))
    }

    /** Queues plans that put back everything the player with [id] changed. @return false without a unit to build them */
    fun undoAll(id: Int): Boolean {
        if (Vars.player.dead()) {
            Vars.player.sendMessage(Core.bundle.get("client.seer.undo.dead"))
            return false
        }
        undoPlayer(Vars.world.tiles, id)
        return true
    }
}
