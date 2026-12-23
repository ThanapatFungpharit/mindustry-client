// Restarting the game and starting other jars.
@file:JvmMultifileClass
@file:JvmName("ClientUtils")

package mindustry.client.utils

import arc.*
import arc.files.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.ui.dialogs.*
import java.io.*
import java.net.*
import java.nio.*

fun restartGame(){
    if(!Core.settings.getBool("autorestart")){
        return
    }
    if(!Core.settings.getBool("realautorestart")){
        Log.info("Exiting to reload game.")
        Core.app.exit()
        return
    }
    openJar(
        // JVM args
        *try { java.lang.management.ManagementFactory.getRuntimeMXBean().inputArguments.toTypedArray() }
            catch (e: Exception) { arrayOf() }
            catch (e: NoClassDefFoundError) { arrayOf() },
        "-jar", Fi.get(ClientVars::class.java.protectionDomain.codeSource.location.toURI().path).absolutePath(),
        // Game args
        *try { Reflect.get(Core.app.listeners[0], "args") } catch (e: Exception) { arrayOf() } // Gets the DesktopLauncher instance which has the launch args
    )
}

fun openJar(vararg extraArgs: String) {
    try {
        val args = mutableListOf(javaPath)
        args.addAll(System.getProperties().entries.map { "-D$it" }.toTypedArray())
        if (OS.isMac) args.add("-XstartOnFirstThread")
        args.addAll(extraArgs)
        Runtime.getRuntime().exec(args.toTypedArray())
        Core.app.exit()
    } catch (e: Exception) {
        when (e) {
            is IOException, is URISyntaxException -> { // Kotlin is strange and doesn't allow multi-catch
                Core.app.post {
                    val dialog = BaseDialog("@client.installjava")
                    dialog.cont.clearChildren()
                    dialog.cont.add("@client.nojava").row()
                    dialog.cont.button("@client.installjava") { Core.app.openURI("https://adoptium.net/index.html?variant=openjdk17&jvmVariant=hotspot") }.size(210f, 64f)
                    dialog.show()
                    dialog.addCloseButton()
                    dialog.hidden(Core.app::exit)
                }
            }
            else -> throw ArcRuntimeException(e)
        }
    }
}
