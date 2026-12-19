package mindustry.client.ui

import arc.*
import arc.input.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.*
import mindustry.client.*
import mindustry.client.crypto.*
import mindustry.client.utils.*
import mindustry.gen.*
import mindustry.ui.*
import mindustry.ui.dialogs.*
import java.security.cert.*

class TLSKeyDialog : BaseDialog("@client.certs.manage.title") {
    private val keys = Table().top()
    private lateinit var importDialog: Dialog
    private lateinit var aliasDialog: Dialog
    private var built = false

    init {
        shown(::build)
    }

    private fun regenerate() {
        keys.clear()
        val store = Main.keyStorage
        for (cert in store.trusted()) {
            val builtIn = store.builtInCerts.contains(cert)
            keys.card { t ->
                t.table { info ->
                    info.left().defaults().left()
                    info.add(cert.readableName).growX().ellipsis(true).row()
                    info.add(store.alias(cert) ?: "client.cert.noalias".bundle()).color(ClientTheme.muted)
                }.growX()
                t.iconButton(Icon.edit, "@client.cert.alias") { editAlias(cert) }
                t.iconButton(Icon.trash, if (builtIn) "@client.cert.cantdelete" else "@save.delete") {
                    Vars.ui.showConfirm("@confirm", "client.cert.delete.confirm".bundle(cert.readableName)) {
                        store.untrust(cert)
                        regenerate()
                    }
                }.disabled(builtIn)
            }.row()
        }
        if (!keys.hasChildren()) keys.emptyState("@client.certs.empty")
    }

    private fun editAlias(cert: X509Certificate) {
        val store = Main.keyStorage
        aliasDialog = dialog("@client.cert.alias") {
            addCloseListener()
            val aliasInput = TextField(store.alias(cert) ?: "")
            aliasInput.setFilter { _, c -> c.isLetterOrDigit() }
            aliasInput.messageText = "@client.cert.noalias"
            cont.add(cert.readableName).color(ClientTheme.muted).padBottom(8f).row()
            cont.add(aliasInput).width(minOf(400f, ClientTheme.availableWidth(60f)))

            buttons.defaults().size(210f, 64f)
            buttons.button("@cancel", Icon.cancel, ::hide)
            buttons.button("@ok", Icon.ok) {
                val alias = aliasInput.text
                if (alias.isBlank()) store.removeAlias(cert)
                else if (!alias.equals(store.alias(cert), true)) {
                    if (store.trusted().any { it.readableName.equals(alias, true) } || store.aliases().any { it.second.equals(alias, true) }) {
                        Toast(3f).label("@client.cert.aliastaken")
                        return@button
                    }
                    store.alias(cert, alias)
                }
                regenerate()
                hide()
            }
        }.show()
    }

    private fun importKey() {
        importDialog = dialog("@client.importkey") {
            addCloseListener()
            val keyInput = TextField("")
            keyInput.messageText = "@client.cert.word"
            keyInput.setValidator { k -> k.isNotEmpty() }
            cont.add(keyInput).width(minOf(400f, ClientTheme.availableWidth(60f)))

            buttons.defaults().size(210f, 64f)
            buttons.button("@cancel", Icon.cancel, ::hide)
            buttons.button("@client.importkey", Icon.download) {
                val cert = try {
                    keyInput.text.replace(" ", "").base64()?.inputStream()?.let { CertificateFactory.getInstance("X509").generateCertificate(it) } as? X509Certificate
                } catch (e: CertificateException) { null }
                if (cert == null) {
                    Vars.ui.showInfoFade("@client.cert.invalid")
                    return@button
                }
                if (cert.readableName.asciiNoSpaces() != cert.readableName) {
                    Vars.ui.showInfoFade("@client.keyprincipalspaces")  // spaces break the commands
                    return@button
                }

                Vars.ui.showConfirm("@client.importkey", cert.readableName) {
                    Main.keyStorage.trust(cert)
                    regenerate()
                }
                hide()
            }.disabled { !keyInput.isValid }
        }.show()
    }

    private fun build() {
        if (built) return
        val store = Main.keyStorage

        if (!store.loaded()) {
            Core.app.post(::hide)
            Vars.ui.showText("@client.certs.loading.title", "@client.certs.loading.text")
            return
        }

        if (store.cert() == null || store.key() == null || store.chain() == null) { // Create cert
            Core.app.post { // Post is needed otherwise this will show up behind the key dialog
                Vars.ui.showTextInput("@client.cert.name.title", "@client.cert.name.text", 32, Core.settings.getString("name", ""), false, { text -> // On submission
                    if (text.length < 2) {
                        hide()
                        return@showTextInput
                    }
                    if (text.asciiNoSpaces() != text) {
                        hide()
                        Vars.ui.showInfoFade("@client.keyprincipalspaces")
                        return@showTextInput
                    }

                    val key = genKey()
                    val cert = genCert(key, null, text)

                    store.cert(cert)
                    store.key(key, listOf(cert))

                    build()
                }, ::hide) // Hide on close
            }
            return
        }

        built = true
        addCloseButton()
        regenerate()

        cont.pane(keys).grow().maxWidth(CONTENT_WIDTH).scrollX(false)
        buttons.button("@client.importkey", Icon.download) { importKey() }
        buttons.button("@client.exportkey", Icon.copy) {
            Core.app.clipboardText = store.cert()?.encoded?.base64() ?: return@button
            Toast(3f).add("@copied")
        }

        keyDown {
            if(it == KeyCode.escape || it == KeyCode.back){
                if (this::importDialog.isInitialized && importDialog.isShown) Core.app.post(importDialog::hide) // This game hates being not dumb so this is needed
                else if (this::aliasDialog.isInitialized && aliasDialog.isShown) Core.app.post(aliasDialog::hide) // Same as above
                else Core.app.post(this::hide)
            }
        }
    }
}
