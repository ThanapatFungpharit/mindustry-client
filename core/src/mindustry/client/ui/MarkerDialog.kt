package mindustry.client.ui

import arc.graphics.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.navigation.*
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.ui.dialogs.*
import kotlin.random.*

/** Lists the minimap markers and lets the player add, edit and remove them. */
object MarkerDialog : BaseDialog("@client.markers") {
    private val list = Table().top()

    init {
        cont.pane(list).grow().maxWidth(CONTENT_WIDTH).scrollX(false)
        addCloseButton()
        buttons.button("@client.markers.add", Icon.add) { edit(null) }
        shown(::rebuild)
    }

    private fun rebuild() {
        list.clear()
        if (Markers.isEmpty()) list.emptyState("@client.markers.empty")

        for (marker in Markers) {
            list.card { t ->
                t.image(marker.shape).color(marker.color).size(32f).padRight(12f)
                t.add(marker.name).growX().ellipsis(true)
                t.add("(${marker.x}, ${marker.y})").color(ClientTheme.muted).pad(0f, 12f, 0f, 12f)
                t.iconButton(Icon.edit, "@edit") { edit(marker) }
                t.iconButton(Icon.trash, "@save.delete") {
                    Markers.remove(marker)
                    rebuild()
                }
            }.row()
        }
    }

    /** Opens an editor for [marker], or for a new one if it's null. Changes are only stored when the player presses save. */
    private fun edit(marker: Markers.Marker?) {
        var color = marker?.color ?: Color.HSVtoRGB(Random.nextFloat() * 360, 75f, 75f)
        val name = TextField(marker?.name ?: "").apply { setValidator { it.isNotBlank() } }
        val x = TextField(marker?.x?.toString() ?: "").apply { setValidator(Strings::canParsePositiveInt) }
        val y = TextField(marker?.y?.toString() ?: "").apply { setValidator(Strings::canParsePositiveInt) }

        dialog(if (marker == null) "@client.markers.add" else "@client.markers.edit") {
            cont.defaults().pad(6f).left()
            cont.add("@client.markers.name")
            cont.add(name).width(300f).row()
            cont.add("@position")
            cont.table { t ->
                t.add("X").color(ClientTheme.muted).padRight(6f)
                t.add(x).width(120f).padRight(12f)
                t.add("Y").color(ClientTheme.muted).padRight(6f)
                t.add(y).width(120f)
            }.row()
            cont.add("@color")
            cont.stack(Image(Tex.alphaBg), Image(Tex.whiteui).apply { update { setColor(color) } }).size(44f).get().clicked {
                ui.picker.show(color) { color = it.cpy() }
            }

            buttons.defaults().size(210f, 64f)
            buttons.button("@cancel", Icon.cancel, ::hide)
            buttons.button("@save", Icon.save) {
                val newX = x.text.toInt()
                val newY = y.text.toInt()
                if (marker == null) Markers.add(Markers.Marker(newX, newY, name.text, color, Icon.star))
                else {
                    marker.x = newX
                    marker.y = newY
                    marker.name = name.text
                    marker.color = color
                }
                hide()
                rebuild()
            }.disabled { !name.isValid || !x.isValid || !y.isValid }
            closeOnBack()
        }.show()
    }
}
