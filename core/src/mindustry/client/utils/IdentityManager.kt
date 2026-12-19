package mindustry.client.utils

import arc.*
import arc.math.*
import arc.struct.*
import mindustry.Vars.*

/** A saved identity: the UUID sent to every server, plus the per-server USIDs (keyed like the vanilla `usid-<ip>` settings). */
class IdentityProfile() {
    var id = ""
    var label = ""
    /** Player name applied when switching to this profile, blank to leave the current name untouched. */
    var playerName = ""
    var uuid = ""
    var usids = ObjectMap<String, String>()

    constructor(label: String, uuid: String) : this() {
        id = IdentityManager.randomId()
        this.label = label
        this.uuid = uuid
    }

    fun copy() = IdentityProfile().also {
        it.id = id
        it.label = label
        it.playerName = playerName
        it.uuid = uuid
        it.usids = ObjectMap(usids)
    }
}

/**
 * Manages UUID/USID profiles. The vanilla `uuid` and `usid-*` settings always hold the active profile's values, so the rest of
 * the game needs no changes; switching profiles saves the current values into the active profile before loading the new ones.
 * Keys contain "uuid" so that "Clear Data" in the settings keeps them, like it keeps the vanilla ids.
 */
object IdentityManager {
    private const val PROFILES_KEY = "client-uuid-profiles"
    private const val ACTIVE_KEY = "client-uuid-profile-active"
    private const val USID_PREFIX = "usid-"
    private const val BOT_PROFILES_KEY = "client-uuid-bot-profiles" // Keys contain "uuid" so "Clear Data" keeps them
    /** The USID helper bots use on every server (vanilla USIDs are per server, bots reuse one). */
    const val BOT_USID = "bot"

    /** Settings key suffix (`ip:port`) of the server most recently connected to, null if none this session. */
    @JvmStatic var lastServerKey: String? = null

    val profiles = Seq<IdentityProfile>()
    /** Helper bot identities, one per slot. Kept apart from [profiles] so they can't be switched to as the player. */
    private val botProfiles = Seq<IdentityProfile>()
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        @Suppress("UNCHECKED_CAST")
        val saved = Core.settings.getJson(PROFILES_KEY, Seq::class.java, IdentityProfile::class.java) { null } as? Seq<IdentityProfile>
        if (saved != null) profiles.set(saved)
        @Suppress("UNCHECKED_CAST")
        val savedBots = Core.settings.getJson(BOT_PROFILES_KEY, Seq::class.java, IdentityProfile::class.java) { null } as? Seq<IdentityProfile>
        if (savedBots != null) botProfiles.set(savedBots)
    }

    private fun saveBots() = Core.settings.putJson(BOT_PROFILES_KEY, IdentityProfile::class.java, botProfiles)

    /**
     * The identity helper bot [slot] connects with, created on first use. Ids that older versions saved per slot in the
     * settings carry over, so servers keep seeing the same accounts. Invalid ids are replaced.
     */
    fun botProfile(slot: Int): IdentityProfile {
        load()
        val id = "bot$slot"
        var changed = false
        val profile = botProfiles.find { it.id == id } ?: IdentityProfile("Helper bot ${slot + 1}", randomId()).also {
            it.id = id
            botProfiles.add(it)
            Core.settings.getString("multiclient-uuid-bot$slot-uuid", null)?.let { old -> it.uuid = old }
            Core.settings.getString("multiclient-uuid-bot$slot-usid", null)?.let { old -> it.usids.put(BOT_USID, old) }
            Core.settings.remove("multiclient-uuid-bot$slot-uuid")
            Core.settings.remove("multiclient-uuid-bot$slot-usid")
            changed = true // Always save a new profile: the old settings it came from are gone now
        }
        if (!isValidId(profile.uuid)) { profile.uuid = randomId(); changed = true }
        if (!isValidId(profile.usids[BOT_USID] ?: "")) { profile.usids.put(BOT_USID, randomId()); changed = true }
        if (changed) saveBots()
        return profile
    }

    /** Stores an edited bot profile. */
    fun putBot(profile: IdentityProfile) {
        load()
        val index = botProfiles.indexOf { it.id == profile.id }
        if (index == -1) botProfiles.add(profile) else botProfiles.set(index, profile)
        saveBots()
    }

    private fun save() = Core.settings.putJson(PROFILES_KEY, IdentityProfile::class.java, profiles)

    /** True once the user has started using profiles; desktop then uses the stored UUID even on Steam. */
    @JvmStatic fun enabled() = Core.settings.getString(ACTIVE_KEY, null) != null

    fun active(): IdentityProfile? {
        load()
        val id = Core.settings.getString(ACTIVE_KEY, null) ?: return null
        return profiles.find { it.id == id }
    }

    /** Creates a "Default" profile from the current identity the first time profiles are used, and syncs the active profile. */
    fun init() {
        load()
        if (active() == null) {
            val default = profiles.firstOpt() ?: IdentityProfile("Default", platform.getUUID()).also { profiles.add(it) }
            if (default.uuid.isEmpty()) default.uuid = platform.getUUID()
            Core.settings.put(ACTIVE_KEY, default.id)
            Core.settings.put("uuid", default.uuid) // Steam derives its uuid, store it so it survives enabling profiles
        }
        capture()
    }

    /** Copies the live uuid/usid settings into the active profile (picks up USIDs the game generated for new servers). */
    fun capture() {
        val active = active() ?: return
        active.uuid = Core.settings.getString("uuid", active.uuid)
        active.usids.clear()
        for (key in Core.settings.keys()) {
            if (key.startsWith(USID_PREFIX)) Core.settings.getString(key, null)?.let { active.usids.put(key.removePrefix(USID_PREFIX), it) }
        }
        save()
    }

    /** Writes a profile's ids into the live settings. */
    private fun apply(profile: IdentityProfile) {
        Core.settings.keys().filter { it.startsWith(USID_PREFIX) }.forEach { Core.settings.remove(it) }
        Core.settings.put("uuid", profile.uuid)
        for (e in profile.usids) Core.settings.put(USID_PREFIX + e.key, e.value)
        if (profile.playerName.isNotBlank()) {
            Core.settings.put("name", profile.playerName)
            player.name(profile.playerName)
        }
    }

    fun switchTo(profile: IdentityProfile) {
        capture()
        Core.settings.put(ACTIVE_KEY, profile.id)
        apply(profile)
        save()
    }

    /** Adds a new profile or replaces the one with the same id; reapplies it if it is the active one. */
    fun put(profile: IdentityProfile) {
        load()
        val index = profiles.indexOf { it.id == profile.id }
        if (index == -1) profiles.add(profile) else profiles.set(index, profile)
        if (active()?.id == profile.id) apply(profile)
        save()
    }

    fun remove(profile: IdentityProfile) {
        if (active()?.id == profile.id) return
        profiles.remove { it.id == profile.id }
        save()
    }

    fun randomId(): String = ByteArray(8).also { Rand().nextBytes(it) }.base64()

    /** UUIDs and USIDs must be base64 of exactly 8 bytes or servers reject the connection. */
    fun isValidId(id: String) = id.length == 12 && id.base64()?.size == 8
}
