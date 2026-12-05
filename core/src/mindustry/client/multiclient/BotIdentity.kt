package mindustry.client.multiclient

import arc.*
import mindustry.client.utils.*

/** Identity a bot connects with. Persisted per slot so servers see the same few UUIDs each session (vanilla bans IPs that churn through UUIDs). */
class BotIdentity(@JvmField val slot: Int, @JvmField val name: String, @JvmField val uuid: String, @JvmField val usid: String)

object BotIdentityStore {
    // Keys contain "uuid" so "Clear Data" keeps them, like the vanilla ids
    private fun key(slot: Int, field: String) = "multiclient-uuid-bot$slot-$field"

    fun get(slot: Int): BotIdentity {
        val uuid = Core.settings.getString(key(slot, "uuid"), null)?.takeIf(IdentityManager::isValidId)
            ?: IdentityManager.randomId().also { Core.settings.put(key(slot, "uuid"), it) }
        val usid = Core.settings.getString(key(slot, "usid"), null)
            ?: IdentityManager.randomId().also { Core.settings.put(key(slot, "usid"), it) }
        val prefix = Core.settings.getString("multiclient-prefix", "Helper").ifBlank { "Helper" }
        return BotIdentity(slot, "$prefix${slot + 1}", uuid, usid)
    }
}
