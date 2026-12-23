package client

import mindustry.client.ui.FeatureFilter
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FeatureFilterTests {
    private val text = "/** c */\n\n# Keybinds\n * R - reset camera\n * Z - navigate\n\n# Commands\n * !help - shows help"

    @Test fun blankKeepsEverything() = assertEquals(text, FeatureFilter.filter(text, " "))

    @Test fun matchesItemAndKeepsItsHeading() {
        val out = FeatureFilter.filter(text, "NAVIGATE")
        assertTrue("# Keybinds" in out && "navigate" in out)
        assertFalse("reset camera" in out || "# Commands" in out)
    }

    @Test fun headingMatchKeepsAllItems() {
        val out = FeatureFilter.filter(text, "commands")
        assertTrue("# Commands" in out && "!help" in out && "# Keybinds" !in out)
    }

    @Test fun noMatchIsEmpty() = assertTrue(FeatureFilter.filter(text, "zzz").isBlank())
}
