package mindustry.client.utils

import arc.*
import arc.scene.*
import arc.scene.ui.*
import arc.struct.*

/**
 * Caps how many server-sent popups can be on screen at once. When a new one would exceed the cap, the oldest is closed
 * (and the server is told it was dismissed, as if the player closed it), so spam always leaves the newest visible.
 */
object PopupLimiter {
    /** Slider value meaning "no limit". */
    const val UNLIMITED = 21

    private class Tracked(val element: Element, val onEvict: Runnable?)

    private val dialogs = Seq<Tracked>()
    private val popups = Seq<Tracked>()

    /** Runs [show], then tracks every [Dialog] it added to the scene as a server dialog (menus, info messages, text input). */
    @JvmStatic @JvmOverloads
    fun dialog(onEvict: Runnable? = null, show: Runnable) = track(dialogs, "serverdialoglimit", 3, onEvict, show) { it is Dialog }

    /** Runs [show], then tracks the HUD info popup it added to the scene. */
    @JvmStatic
    fun popup(show: Runnable) = track(popups, "serverpopuplimit", 10, null, show) { it !is Dialog }

    private fun track(list: Seq<Tracked>, setting: String, default: Int, onEvict: Runnable?, show: Runnable, filter: (Element) -> Boolean) {
        val root = Core.scene.root.children
        val before = ObjectSet<Element>(root.size)
        root.each { before.add(it) }
        show.run()
        // Only elements this call added, never the player's own dialogs that were already open
        root.each { if (!before.contains(it) && filter(it)) list.add(Tracked(it, onEvict)) }

        list.remove { it.element.scene == null || (it.element is Dialog && !(it.element as Dialog).isShown) }
        val limit = Core.settings.getInt(setting, default)
        if (limit >= UNLIMITED) return
        while (list.size > limit) {
            val old = list.remove(0)
            old.onEvict?.run()
            if (old.element is Dialog) old.element.hide(null) else old.element.remove()
        }
    }
}
