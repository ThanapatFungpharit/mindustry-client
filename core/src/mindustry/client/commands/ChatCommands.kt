package mindustry.client.commands

import arc.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.ClientVars.*
import mindustry.client.communication.*
import mindustry.client.communication.Packets
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.net.*
import java.math.*
import java.security.cert.*

/** Sending messages, encrypted chat and talking to other clients, and the `%` replacements. */
internal fun registerChatCommands() {
    register("mentions [add/remove/list/clear] [word...]", Core.bundle.get("client.command.mentions.description")) { args, player ->
        val action = args.getOrElse(0) { "list" }.lowercase()
        val word = args.getOrNull(1)?.trim()
        when {
            action == "list" -> {
                val words = MentionAlert.keywords()
                player.sendMessage(if (words.isEmpty) Core.bundle.get("client.command.mentions.empty") else Core.bundle.format("client.command.mentions.list", words.toString(", ")))
            }
            action == "clear" -> {
                MentionAlert.clearKeywords()
                player.sendMessage(Core.bundle.get("client.command.mentions.cleared"))
            }
            (action == "add" || action == "remove") && !word.isNullOrEmpty() -> {
                val changed = if (action == "add") MentionAlert.addKeyword(word) else MentionAlert.removeKeyword(word)
                player.sendMessage(Core.bundle.format(if (changed) "client.command.mentions.$action" else "client.command.mentions.${action}fail", word))
            }
            else -> player.sendMessage(Core.bundle.format("client.command.mentions.usage", clientCommandHandler.prefix))
        }
    }

    register(" [message...]", Core.bundle.get("client.command.!.description").replace("!", clientCommandHandler.prefix)) { args, _ ->
        sendMessage(clientCommandHandler.prefix + if (args.size == 1) args[0] else "")
    }

    register("shrug [message...]", Core.bundle.get("client.command.shrug.description")) { args, _ ->
        sendMessage("¯\\_(ツ)_/¯ " + if (args.size == 1) args[0] else "")
    }

    register("networking", Core.bundle.get("client.command.networking.description")) { _, player ->
        ui.chatfrag.addMsg(
            if (pluginVersion != -1F) (Core.bundle.get("client.networking.plugin") as String) else
                BlockCommunicationSystem.findProcessor()?.run { Core.bundle.format("client.networking.logicblock", tileX(), tileY()) } ?:
                BlockCommunicationSystem.findMessage()?.run { Core.bundle.format("client.networking.messageblock", tileX(), tileY()) } ?:
                Core.bundle.get("client.networking.buildplan")
        ).findCoords()
    }

    register("e <certname> <message...>", Core.bundle.get("client.command.e.description")) { args, _ ->
        val certname = args[0]
        val msg = args[1]

        connectTls(certname) { comms, cert ->
            comms.send(MessageTransmission(msg))
            ui.chatfrag.addMessage(
                msg,
                Main.keyStorage.cert()?.readableName ?: "you",
                encrypted,
                "[coral][[[white]${Main.keyStorage.cert()?.readableName ?: "you"} [accent]-> [white]${Main.keyStorage.aliasOrName(cert)}[coral]][white]: ",
                msg
            )
            lastCertName = cert.readableName
        }
    }

    register("stoppathing <name/id...>", Core.bundle.get("client.command.stoppathing.description")) { args, _ ->
        val name = args.joinToString(" ")
        val player = Groups.player.find { it.id == Strings.parseInt(name) } ?:
            Groups.player.minByOrNull { biasedLevenshtein(Strings.stripColors(it.name), name, false, true) }!!
        Main.send(CommandTransmission(CommandTransmission.Commands.STOP_PATH, Main.keyStorage.cert() ?: run {
            player.sendMessage("Failed to send transmission: invalid certificate!")
            return@register
        }, player))
        ui.chatfrag.addMsg("Stopped pathing of player ${player.name}[white].")
    }

    register("c <message...>", Core.bundle.get("client.command.c.description")) { args, _ ->
        Main.send(ClientMessageTransmission(args[0]).apply { addToChatfrag() })
    }

    register("blank", Core.bundle.get("client.command.blank.description")) { _, _ ->
        sendMessage("\u200B")
    }

    // FINISHME: Server specific commands would be nice.
    register("ohno", "client.command.autoohno.description".bundle()) { _, player ->
        if (!Fish()) return@register
        player.sendMessage("client.command.autoohno.running".bundle())
        Fish.ohno(true)
    }

    // Symbol replacements

    registerReplace('%', "c", "cursor") {
        "(${control.input.rawTileX()}, ${control.input.rawTileY()})"
    }

    registerReplace('%', "s", "shrug") {
        "¯\\_(ツ)_/¯"
    }

    registerReplace('%', "h", "here") {
        "(${player.tileX()}, ${player.tileY()})"
    }

    //FINISHME: add various % for gamerules
}

private fun connectTls(certname: String, onFinish: (Packets.CommunicationClient, X509Certificate) -> Unit) {
    val cert = Main.keyStorage.aliases().firstOrNull { it.second.equals(certname, true) }
        ?.run { Main.keyStorage.findTrusted(BigInteger(first)) }
        ?: Main.keyStorage.trusted().firstOrNull { it.readableName.equals(certname, true) }

    cert ?: run {
        player.sendMessage(Core.bundle.format("client.tls.foundnocert", certname))
        return
    }

    if (cert == Main.keyStorage.cert()) {
        player.sendMessage(Core.bundle.get("client.tls.connectself"))
        return
    }

    val preexistingConnection = Main.tlsPeers.firstOrNull { it.second.peer.expectedCert.encoded.contentEquals(cert.encoded) }

    if (preexistingConnection != null) {
        if (preexistingConnection.second.peer.handshakeDone) {
            onFinish(preexistingConnection.first, cert)
        } else {
            player.sendMessage(Core.bundle.get("client.tls.incompletehandshake"))
        }
    } else {
        player.sendMessage(Core.bundle.get("client.tls.sendingrequest"))
        Main.connectTls(cert, {
            player.sendMessage(Core.bundle.get("client.tls.connected"))
            // delayed to make sure receiving end is ready
            Timer.schedule({ onFinish(it, cert) }, .1F)
        }, { player.sendMessage(Core.bundle.get("client.tls.setupcommunication")) })
    }
}
