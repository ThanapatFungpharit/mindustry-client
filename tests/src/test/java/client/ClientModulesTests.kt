package client

import arc.*
import arc.files.*
import arc.mock.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.navigation.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.logic.*
import mindustry.world.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import test.ApplicationTests
import java.util.zip.*

/** Command registration, consumption rates, the enemy and ally index, and the schematic repositories. */
class ClientModulesTests {
    companion object {
        @BeforeAll @JvmStatic fun launch() {
            ApplicationTests.launchApplication(false)
            ClientSettings.registerDefaults()
            Navigation // Has to exist before the world loads, as it does in the game
        }
    }

    @BeforeEach fun setup() {
        logic.reset()
        world.beginMapLoad()
        world.resize(80, 80).fill()
        world.endMapLoad()
        state.rules = Rules()
    }

    private fun place(block: Block, x: Int, y: Int, team: Team = Team.sharded): Building {
        world.tile(x, y).setBlock(block, team, 0)
        return world.build(x, y)
    }

    @Test fun everyCommandIsRegisteredOnce() {
        val handler = ClientVars.clientCommandHandler
        val old = Core.settings.getBool("client-experimentals")
        ClientVars.clientCommandHandler = CommandHandler("!")
        try {
            Core.settings.put("client-experimentals", true)
            setupCommands()
            val expected = listOf(
                "help", "unit-old", "unit", "uc", "count", "spawn", "go", "lookat", "tp", "here", "cursor", "copypos", "back", "rates", "starving",
                "waves", "refill", "deathreport", "ratio", "mentions", "builder", "miner", "buildmine", "", "shrug", "marker", "js", "kt", "/js",
                "scanprocs", "networking", "fixpower", "fixcode", "distance", "circleassist", "clearghosts", "e", "stoppathing", "c", "mapinfo",
                "binds", "unloaders", "blank", "replacemessage", "replacemsgif", "phasei", "pathing", "pic", "procfind", "voids", "gamejointext",
                "gamewintext", "gamelosetext", "text", "bannedcontent", "mute", "unmute", "clearmutes", "ohno", "bots", "zone", "seer", "admin",
                "poli", "silicone", "hh", "rollback", "rebuild", "undo", "upload", "view")
            assertEquals(expected.sorted(), ClientVars.clientCommandHandler.commandList.map { it.text }.toList().sorted())
        } finally {
            Core.settings.put("client-experimentals", old)
            ClientVars.clientCommandHandler = handler
        }
    }

    @Test fun gameTextsAreSetAndCleared() {
        val handler = ClientVars.clientCommandHandler
        val bundle = Core.bundle
        val names = listOf("gamejointext", "gamewintext", "gamelosetext")
        val old = names.map { Core.settings.getString(it) }
        val messages = ArrayList<String>()
        val sender = object : Player() {
            override fun sendMessage(text: String) { messages.add(text) }
        }
        ClientVars.clientCommandHandler = CommandHandler("!")
        Core.bundle = I18NBundle.createBundle(Fi("bundles/bundle"), java.util.Locale.ENGLISH) // To check the real texts
        try {
            setupCommands()
            for (name in names) {
                ClientVars.clientCommandHandler.handleMessage("!$name good game", sender)
                assertEquals("good game", Core.settings.getString(name))
                assertEquals("[accent]$name text set to \"good game\"", messages.last())
                ClientVars.clientCommandHandler.handleMessage("!$name", sender)
                assertEquals("", Core.settings.getString(name))
                assertEquals("[accent]Cleared $name because no text was provided.", messages.last())
            }
        } finally {
            names.forEachIndexed { i, n -> Core.settings.put(n, old[i]) }
            Core.bundle = bundle
            ClientVars.clientCommandHandler = handler
        }
    }

    @Test fun consumptionIsMeasuredFromStock() {
        val build = place(Blocks.siliconSmelter, 10, 10)
        val coal = Items.coal.id.toInt()
        val tracker = ConsumptionTracker()
        val start = Time.time
        try {
            assertEquals(0.5f, tracker.rate(build, coal, 100, 0.5f)) // Nothing observed yet: the fallback
            for (i in 1..3) {
                Time.time = start + i * 60f
                tracker.rate(build, coal, 100 - i * 6, 0.5f)
            }
            assertEquals(0.1f, tracker.rate(build, coal, 82, 0.5f), 0.001f) // 6 items per second
            tracker.forget(build, coal) // A deposit of 20 isn't negative consumption
            Time.time = start + 240f
            assertEquals(0.1f, tracker.rate(build, coal, 102, 0.5f), 0.001f)
            assertEquals(0f, tracker.rate(build, tracker.wholeStock, 10, Float.NaN)) // Unknown
        } finally {
            Time.time = start
        }
    }

    @Test fun enemiesAndAlliesAreIndexedApart() {
        val oldPlayer = player
        player = Player.create().apply { team(Team.sharded) }
        val ally = place(Blocks.duo, 10, 10)
        val enemy = place(Blocks.duo, 40, 40, Team.crux)
        fun ent(b: Building) = TurretPathfindingEntity(b as Ranged, { 80f }, true, true, { true })
        val ents = arrayOf(ent(ally), ent(enemy))
        ents.forEach(Navigation::addEnt)
        try {
            clientThread.submit { }.get() // The entities are added there
            // The index updates once per frame, and headless frames don't advance on their own
            do (Core.graphics as MockGraphics).incrementFrameId() while (Core.graphics.frameId < 1)
            fun has(list: Seq<TurretPathfindingEntity>, e: TurretPathfindingEntity) = list.contains(e)
            assertTrue(has(Navigation.getEnts(), ents[1]))
            assertTrue(has(Navigation.getAllyEnts(), ents[0]))
            assertFalse(has(Navigation.getEnts(), ents[0]))
            assertFalse(has(Navigation.getAllyEnts(), ents[1]))
            assertTrue(Navigation.getTree().use { any(enemy.x, enemy.y, 8f, 8f) })
            assertFalse(Navigation.getTree().use { any(ally.x, ally.y, 8f, 8f) })
            assertTrue(Navigation.getAllyTree().use { any(ally.x, ally.y, 8f, 8f) })
        } finally {
            Navigation.removeEnts(ents)
            player = oldPlayer
        }
    }

    @Test fun repositoriesLoadTheirZips() {
        val keys = listOf("schematicrepositories", "hiddenschematicrepositories")
        val old = keys.map { Core.settings.getString(it) }
        val oldDir = schematicRepoDirectory
        val oldSchematics = schematics
        schematics = Schematics()
        schematicRepoDirectory = Fi.tempDirectory("repos")
        try {
            Core.settings.put(keys[0], "a/shown;b/hidden")
            Core.settings.put(keys[1], "b/hidden")
            val schem = Schematic(Seq.with(Schematic.Stile(Blocks.duo, 0, 0, null, 0)), StringMap.of("name", "test"), 1, 1)
            for (name in listOf("ashown", "bhidden")) ZipOutputStream(schematicRepoDirectory.child("$name.zip").write(false)).use {
                it.putNextEntry(ZipEntry("test.msch"))
                Schematics.write(schem, it)
            }
            var count = 0
            val repos = SchematicRepositories({ count++ }, {})
            repos.readSettings()
            repos.unloaded.addAll(repos.links)
            repos.load()
            assertEquals(1, count)
            assertEquals("test", repos.loaded.get("a/shown").first().name())
            assertFalse(repos.loaded.containsKey("b/hidden"))
            repos.hidden.clear()
            repos.saveSettings()
            assertEquals("a/shown;b/hidden", Core.settings.getString(keys[0]))
            assertEquals("", Core.settings.getString(keys[1]))
        } finally {
            schematicRepoDirectory.deleteDirectory()
            schematicRepoDirectory = oldDir
            schematics = oldSchematics
            keys.forEachIndexed { i, k -> Core.settings.put(k, old[i]) }
        }
    }
}
