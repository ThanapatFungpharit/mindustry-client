package mindustry.client.ui

import arc.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.ui.fragments.*

/**
 * The one way for client features to tell the player something outside of a dialog:
 * [toast] for feedback on what they just did, [alert] for something that needs attention, [chat] for what should stay readable.
 * Texts may be bundle keys starting with `@`, except for [chat].
 */
object Notify {
    /** Shows [text] at the top of the screen. */
    @JvmStatic @JvmOverloads
    fun toast(text: String, seconds: Float = 3f): Toast = Toast(seconds).apply { add(text) }

    /** A [toast] with a sound, for something happening in the game: it's hidden along with the HUD. */
    @JvmStatic @JvmOverloads
    fun alert(text: String, seconds: Float = 4f): Toast {
        sound()
        return toast(text, seconds).hudOnly()
    }

    /** Adds [text] to the chat, only for this player. Coordinates in it can be clicked. */
    @JvmStatic
    fun chat(text: String): ChatFragment.ChatMessage = ui.chatfrag.addMsg(text).findCoords()

    /** The notification sound, at the player's volume. */
    @JvmStatic
    fun sound() {
        Sounds.uiNotify.play(Core.settings.getInt("sfxvol") / 100f)
    }

    /** Copies [text] to the clipboard and says so. */
    @JvmStatic
    fun copy(text: String) {
        Core.app.clipboardText = text
        toast("@copied")
    }
}
