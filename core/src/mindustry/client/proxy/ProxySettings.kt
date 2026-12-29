package mindustry.client.proxy

import arc.*
import arc.scene.ui.*
import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import mindustry.ui.dialogs.SettingsMenuDialog.*
import mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable.*

/** Settings menu entries for [ConnectionProxy] that need more than a text field. */
object ProxySettings {
    @JvmStatic
    fun password(table: SettingsTable) = table.pref(object : Setting("proxy-password") {
        override fun add(table: SettingsTable) {
            val row = table.table().left().padTop(3f).get()
            row.add(title)
            row.field(Core.settings.getString(name)) { Core.settings.put(name, it) }.width(450f).with { field: TextField ->
                field.setPasswordMode(true)
                field.setPasswordCharacter('*')
            }
            addDesc(row)
            table.row()
        }
    })

    @JvmStatic
    fun test(table: SettingsTable) = table.pref(object : Setting("proxy-test") {
        override fun add(table: SettingsTable) {
            addDesc(table.button(title, Icon.refresh) { runTest() }.size(300f, 50f).left().padTop(7f).get())
            table.row()
        }
    })

    private fun runTest() {
        ui.loadfrag.show("@client.proxy.testing")
        Threads.daemon("Proxy test") {
            val message = try {
                Core.bundle.format("client.proxy.works", ConnectionProxy.test())
            } catch (e: Exception) {
                Core.bundle.format("client.proxy.failed", e.message ?: e.javaClass.simpleName)
            }
            Core.app.post {
                ui.loadfrag.hide()
                ui.showInfo(message)
            }
        }
    }
}
