package mindustry.client.ui

import arc.func.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.gen.*
import mindustry.ui.*

/** Widest a dialog's column of content gets, so lines and rows stay readable on large screens. */
const val CONTENT_WIDTH = 800f

/** A search field with an icon, as wide as the content below it. */
fun Table.searchBar(onChange: (String) -> Unit): TextField {
    lateinit var field: TextField
    table { t ->
        t.image(Icon.zoom).color(ClientTheme.muted).padRight(8f)
        field = t.field("") { onChange(it) }.growX().get()
        field.messageText = "@players.search"
    }.growX().maxWidth(CONTENT_WIDTH).padBottom(8f).row()
    return field
}

/** A raised row for one entry of a list. */
fun Table.card(build: Cons<Table>): Cell<Table> = table(Styles.grayPanel) { t ->
    t.left().margin(8f, 12f, 8f, 12f)
    build.get(t)
}.growX().pad(3f)

/** A borderless icon button that explains itself in a tooltip. */
fun Table.iconButton(icon: Drawable, tooltip: String, action: () -> Unit): Cell<ImageButton> =
    button(icon, Styles.clearNonei) { action() }.size(44f).tooltip(tooltip)

/** Shown in place of a list that has no entries. */
fun Table.emptyState(text: String) {
    add(text).color(ClientTheme.muted).pad(24f)
}
