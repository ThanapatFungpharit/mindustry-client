package mindustry.client.utils

import arc.*
import arc.input.*

/**
 * Releases keys whose release the window never sees because it happened while another window had the focus.
 * After alt+tab the window system can also report alt as held when the focus returns, although it is already up.
 */
object FocusKeys {
    /** The keys used by the system to switch windows. */
    private val switchKeys = arrayOf(KeyCode.altLeft, KeyCode.altRight, KeyCode.tab, KeyCode.sym)
    private var focusReturned = false

    @JvmStatic
    fun focusLost(input: Input) {
        focusReturned = false
        release(input, KeyCode.all)
    }

    @JvmStatic
    fun focusGained() {
        focusReturned = true
    }

    /** Must run after the frame's input events were handled: the false key press arrives right after the focus event. */
    @JvmStatic
    fun update(input: Input) {
        if (!focusReturned) return
        focusReturned = false
        release(input, switchKeys)
    }

    private fun release(input: Input, keys: Array<KeyCode>) {
        for (key in keys) {
            // anyKey counts as held whenever some other key is
            if (key.type != KeyCode.KeyType.key || key == KeyCode.anyKey) continue
            if (input.keyDown(key)) input.inputMultiplexer.keyUp(key)
        }
    }
}
