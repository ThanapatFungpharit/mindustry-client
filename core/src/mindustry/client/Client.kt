package mindustry.client

import arc.util.*
import mindustry.Vars.*
import mindustry.client.ClientVars.*
import mindustry.client.antigrief.*
import mindustry.client.claj.*
import mindustry.client.crypto.*
import mindustry.client.navigation.*
import mindustry.client.utils.*
import org.bouncycastle.jce.provider.*
import org.bouncycastle.jsse.provider.*
import java.security.*

object Client {
    var leaves: Moderation? = Moderation()
    val timer = Interval(4)
    val autoTransfer by lazy(::AutoTransfer) // FINISHME: Awful

    fun initialize() {
        mainExecutor.execute(::setupCommands)
        AutoTransfer.init()
        BuildingScanner.init()
        DeathRecall.init()
        FindMarker.init()
        CoreRates.init()
        DeathReport.init()
        WaveReadiness.init()
        Seer.init()
        GriefAlerts.init()
        mindustry.client.ui.InfoPanel.init()
        CombatOverlays.init()
        mindustry.client.autodrill.AutoDrill.init()
        mindustry.client.scheme.SchemeVars.init()
        mindustry.client.multiclient.MultiClient.init()
        SpawnOverlay.init()
        ClientLogic()
        Server // Force the init block to be run
        CustomMode // Force the init block to be run

        installCryptoProviders()

        ClajSupport.init()
        NetworkChatButtons.init()
    }

    private fun installCryptoProviders() {
        val bc = BouncyCastleProvider()
        // append bouncycastle to the list
        val n = Security.getProviders().contentToString().length
        Security.insertProviderAt(bc, n)
        Security.insertProviderAt(BouncyCastleJsseProvider(bc), n + 1)
        provider.setProvider(bc)
        // FINISHME is this secure?  what exactly does this mean?  test without this every so often with new bouncycastle versions
        System.setProperty("jdk.tls.namedGroups", "secp256r1")
    }

    fun update() {
        autoTransfer.update()
        Seer.update()
        Navigation.update()
        PowerInfo.update()
        BuildingScanner.update()
        BoulderBreaker.update()
        DeathRecall.update()
        CoreRates.update()
        DeathReport.update()
        WaveReadiness.update()
        mindustry.client.ui.InfoPanel.update()
        mindustry.client.multiclient.MultiClient.update()

        runQueuedConfigs()
        if (state?.rules?.editor == true) ui.editor.autoSave()
    }

    /** Runs the next of the queued block configs, if the server's rate limit allows. */
    private fun runQueuedConfigs() {
        // Ratelimit reset handling
        if (ratelimitRemaining != ratelimitMax && (!net.client() || timer.get(3, ratelimitSeconds * 60F))) ratelimitRemaining = ratelimitMax

        if (!configs.isEmpty()) {
            try {
                if (ratelimitRemaining > 1) configs.poll().run() // Run the config (leave 1 free config just in case)
            } catch (e: Exception) {
                Log.err(e)
            }
        }
    }

    fun draw() {
        Navigation.draw()
        Spectate.draw()
        autoTransfer.draw()
        OverloadAlarm.draw()
        StarvationFinder.draw()
        AmmoOverlay.draw()
        DeathRecall.draw()
        FindMarker.draw()
        mindustry.client.autodrill.AutoDrill.draw()
        mindustry.client.multiclient.MultiClient.draw()

        // The order matters: later ones draw on top
        SpawnOverlay.drawPaths()
        RangeOverlay.draw()
        SpawnOverlay.drawDropZones()
        DriverLinkOverlay.draw()
    }
}
