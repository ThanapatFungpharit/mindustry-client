package mindustry.client.ui

import arc.*
import arc.graphics.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.Vars.*
import mindustry.client.multiclient.MultiClient
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.ui.*
import mindustry.ui.dialogs.*

/** Lists UUID/USID profiles and lets the player switch between them like accounts. */
object IdentityDialog : BaseDialog("@client.identity.title") {
    private val list = Table()

    init {
        addCloseButton()
        buttons.button("@client.identity.new", Icon.add) {
            val count = IdentityManager.profiles.size + 1
            edit(IdentityProfile("Profile $count", IdentityManager.randomId()))
        }.size(210f, 64f)

        cont.add("@client.identity.info").color(Pal.lightishGray).wrap().width(minOf(620f, ClientTheme.availableWidth(60f))).labelAlign(arc.util.Align.center).row()
        cont.pane(list).grow().padTop(10f)

        shown {
            IdentityManager.init()
            rebuild()
        }
    }

    private fun rebuild() {
        list.clear()
        list.defaults().pad(4f)
        val active = IdentityManager.active()

        for (profile in IdentityManager.profiles) {
            val isActive = profile.id == active?.id
            list.table(Tex.button) { t ->
                t.left().margin(10f)
                t.table { info ->
                    info.left()
                    info.add(profile.label + if (isActive) " [accent](${"client.identity.active".bundle()})" else "").left().row()
                    info.add("UUID: " + profile.uuid).color(Color.lightGray).left().row()
                    info.add("client.identity.usidcount".bundle(profile.usids.size) + if (profile.playerName.isNotBlank()) "  •  " + profile.playerName else "")
                        .color(Color.lightGray).left()
                }.growX().left()

                t.button(Icon.ok, Styles.clearNonei) {
                    IdentityManager.switchTo(profile)
                    rebuild()
                    if (net.client()) ui.showConfirm("@client.identity.title", "@client.identity.reconnect") {
                        hide()
                        netClient.disconnectQuietly()
                        logic.reset()
                        ui.join.reconnect()
                    }
                }.size(48f).disabled(isActive).tooltip("@client.identity.use")
                t.button(Icon.edit, Styles.clearNonei) { edit(profile.copy()) }.size(48f).tooltip("@edit")
                t.button(Icon.copy, Styles.clearNonei) {
                    edit(profile.copy().also { it.id = IdentityManager.randomId(); it.label += " (copy)" })
                }.size(48f).tooltip("@client.identity.duplicate")
                t.button(Icon.trash, Styles.clearNonei) {
                    ui.showConfirm("@confirm", "client.identity.delete.confirm".bundle(profile.label)) {
                        IdentityManager.remove(profile)
                        rebuild()
                    }
                }.size(48f).disabled(isActive).tooltip("@save.delete")
            }.width(minOf(640f, ClientTheme.availableWidth(60f))).row()
        }

        list.add("@client.identity.bots").color(Pal.lightishGray).padTop(20f).row()
        list.add("@client.identity.bots.info").color(Color.lightGray).width(minOf(620f, ClientTheme.availableWidth(60f))).wrap().padBottom(4f).row()
        for (slot in 0 until MultiClient.MAX_BOTS) {
            val profile = IdentityManager.botProfile(slot)
            list.table(Tex.button) { t ->
                t.left().margin(10f)
                t.table { info ->
                    info.left()
                    info.add(profile.label).left().row()
                    info.add("UUID: " + profile.uuid).color(Color.lightGray).left()
                }.growX().left()
                t.button(Icon.edit, Styles.clearNonei) { edit(profile.copy(), true) }.size(48f).tooltip("@edit")
            }.width(minOf(640f, ClientTheme.availableWidth(60f))).row()
        }
    }

    /**
     * Opens an editor on [profile] (a copy); changes are only stored when the player presses save.
     * [bot]: a helper bot identity, which has a UUID and one USID, no player name and no server list.
     */
    private fun edit(profile: IdentityProfile, bot: Boolean = false) {
        val usidTable = Table()

        fun idField(value: String, onChange: (String) -> Unit) = TextField(value).apply {
            maxLength = 12
            setValidator { IdentityManager.isValidId(it) }
            changed { onChange(text) }
        }

        fun rebuildUsids() {
            usidTable.clear()
            usidTable.defaults().pad(2f)
            if (profile.usids.isEmpty) usidTable.add("@client.identity.nousids").color(Color.lightGray)
            for (key in profile.usids.keys().toSeq().sort()) {
                usidTable.add(key + if (key == IdentityManager.lastServerKey) " [accent]*" else "").left().width(240f).ellipsis(true)
                val field = idField(profile.usids[key]) { profile.usids.put(key, it) }
                usidTable.add(field).width(200f)
                usidTable.button(Icon.refresh, Styles.clearNonei) { field.text = IdentityManager.randomId(); profile.usids.put(key, field.text) }.size(40f).tooltip("@client.identity.randomize")
                usidTable.button(Icon.trash, Styles.clearNonei) { profile.usids.remove(key); rebuildUsids() }.size(40f).tooltip("@save.delete")
                usidTable.row()
            }
        }

        dialog("@client.identity.edit") {
            cont.defaults().pad(4f).left()

            cont.add("@client.identity.label")
            cont.field(profile.label) { profile.label = it }.width(300f).row()

            if (!bot) {
                cont.add("@client.identity.playername")
                cont.field(profile.playerName) { profile.playerName = it }.width(300f).get().messageText = "@client.identity.playername.hint"
                cont.row()
            }

            cont.add("UUID")
            cont.table { t ->
                val field = idField(profile.uuid) { profile.uuid = it }
                t.add(field).width(200f)
                t.button(Icon.refresh, Styles.clearNonei) { field.text = IdentityManager.randomId(); profile.uuid = field.text }.size(40f).tooltip("@client.identity.randomize")
                t.button(Icon.copy, Styles.clearNonei) { Core.app.clipboardText = field.text; ui.showInfoFade("@copied") }.size(40f).tooltip("@copy")
            }.row()

            if (!bot) {
                cont.add("@client.identity.usids").colspan(2).padTop(10f).row()
                cont.pane(usidTable).colspan(2).maxHeight(300f).width(minOf(560f, ClientTheme.availableWidth(60f))).row()
                rebuildUsids()

                cont.table { t ->
                    t.defaults().pad(2f)
                    val server = TextField(IdentityManager.lastServerKey ?: "").apply { messageText = "ip:port" }
                    t.add(server).width(240f)
                    t.button("@client.identity.addusid", Icon.add, Styles.flatt) {
                        val key = server.text.trim().substringAfter('/')
                        if (key.isEmpty()) return@button
                        profile.usids.put(key, profile.usids[key] ?: IdentityManager.randomId())
                        rebuildUsids()
                    }.size(180f, 40f)
                    t.button("@client.identity.randomizeall", Icon.refresh, Styles.flatt) {
                        for (key in profile.usids.keys().toSeq()) profile.usids.put(key, IdentityManager.randomId())
                        rebuildUsids()
                    }.size(180f, 40f)
                }.colspan(2).row()

            }

            buttons.defaults().size(210f, 64f)
            buttons.button("@cancel", Icon.cancel, ::hide)
            buttons.button("@save", Icon.save) {
                val invalid = !IdentityManager.isValidId(profile.uuid) || profile.usids.values().any { !IdentityManager.isValidId(it) }
                if (invalid) {
                    ui.showInfo("@client.identity.invalid")
                    return@button
                }
                if (profile.label.isBlank()) profile.label = "Profile"
                if (bot) IdentityManager.putBot(profile) else IdentityManager.put(profile)
                hide()
                rebuild()
            }
            closeOnBack()
        }.show()
    }
}
