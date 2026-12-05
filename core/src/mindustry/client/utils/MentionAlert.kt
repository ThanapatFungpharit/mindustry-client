package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.communication.*
import mindustry.gen.*
import mindustry.ui.fragments.*

/**
 * Highlights chat messages from other players that mention your name or one of your custom keywords,
 * and plays a notification sound (at most once every few seconds so spam can't flood it).
 */
object MentionAlert {
    private const val SOUND_COOLDOWN = 3000L // ms
    private const val SETTING_KEYWORDS = "mentionkeywords"

    private val background = Color(1f, 0.83f, 0.5f, 0.3f)
    private var lastSound = 0L

    fun keywords(): Seq<String> {
        val raw = Core.settings.getString(SETTING_KEYWORDS, "")
        return Seq.with(raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() })
    }

    private fun saveKeywords(words: Seq<String>) = Core.settings.put(SETTING_KEYWORDS, words.toString("\n"))

    /** @return false if [word] was already a keyword */
    fun addKeyword(word: String): Boolean {
        val words = keywords()
        if (words.contains { it.equals(word, true) }) return false
        words.add(word)
        saveKeywords(words)
        return true
    }

    /** @return false if [word] was not a keyword */
    fun removeKeyword(word: String): Boolean {
        val words = keywords()
        if (!words.remove { it.equals(word, true) }) return false
        saveKeywords(words)
        return true
    }

    fun clearKeywords() = Core.settings.remove(SETTING_KEYWORDS)

    /** Whether [needle] appears in [text] (both lowercase) without a letter or digit directly on either side. */
    private fun containsWord(text: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        var i = text.indexOf(needle)
        while (i >= 0) {
            val end = i + needle.length
            val before = i == 0 || !text[i - 1].isLetterOrDigit()
            val after = end >= text.length || !text[end].isLetterOrDigit()
            if (before && after) return true
            i = text.indexOf(needle, i + 1)
        }
        return false
    }

    fun matches(message: String): Boolean {
        val text = Strings.stripColors(InvisibleCharCoder.strip(message)).lowercase()
        val name = Strings.stripColors(player.name).trim().lowercase()
        if (name.length >= 3 && containsWord(text, name)) return true // Very short names would match too often
        return keywords().contains { containsWord(text, it.lowercase()) }
    }

    /** Called from NetClient.sendMessage for every player chat message once it has been added to the chat. */
    @JvmStatic
    fun handle(output: ChatFragment.ChatMessage?, sender: Player?, unformatted: String?) {
        if (output == null || sender == null || unformatted == null || sender == player) return
        if (!Core.settings.getBool("mentionalert") || !matches(unformatted)) return

        output.backgroundColor = background
        if (Time.timeSinceMillis(lastSound) > SOUND_COOLDOWN) {
            lastSound = Time.millis()
            Sounds.uiNotify.play(Core.settings.getInt("sfxvol") / 100f)
        }
    }
}
