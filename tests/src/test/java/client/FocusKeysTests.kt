package client

import arc.input.*
import arc.mock.*
import mindustry.client.utils.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*

class FocusKeysTests {
    private val input = MockInput()
    private fun press(key: KeyCode) = input.inputMultiplexer.keyDown(key)

    @Test
    fun losingFocusReleasesHeldKeys() {
        press(KeyCode.altLeft)
        press(KeyCode.w)
        FocusKeys.focusLost(input)
        assertFalse(input.alt())
        assertFalse(input.keyDown(KeyCode.w))
        assertTrue(input.keyRelease(KeyCode.altLeft))
    }

    @Test
    fun altReportedWhenFocusReturnsIsReleased() {
        FocusKeys.focusLost(input)
        FocusKeys.focusGained()
        press(KeyCode.altLeft)
        press(KeyCode.w)
        FocusKeys.update(input)
        assertFalse(input.alt())
        assertTrue(input.keyDown(KeyCode.w))
    }

    @Test
    fun altPressedLaterStaysHeld() {
        FocusKeys.focusGained()
        FocusKeys.update(input)
        press(KeyCode.altLeft)
        FocusKeys.update(input)
        assertTrue(input.alt())
    }
}
