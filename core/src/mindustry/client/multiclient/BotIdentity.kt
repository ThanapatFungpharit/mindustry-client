package mindustry.client.multiclient

import arc.*
import mindustry.client.utils.*

/** Identity a bot connects with, taken from its [IdentityProfile] (see [IdentityManager.botProfile]). */
class BotIdentity(@JvmField val slot: Int, @JvmField val name: String, @JvmField val uuid: String, @JvmField val usid: String)

object BotIdentityStore {
    fun get(slot: Int): BotIdentity {
        val profile = IdentityManager.botProfile(slot)
        val prefix = Core.settings.getString("multiclient-prefix", "Helper").ifBlank { "Helper" }
        return BotIdentity(slot, "$prefix${slot + 1}", profile.uuid, profile.usids.get(IdentityManager.BOT_USID))
    }
}
