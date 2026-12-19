package mindustry.client.ui

import arc.*
import arc.input.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.client.*
import mindustry.ui.dialogs.*

object FeaturesDialog : BaseDialog("@client.features") {
    private var query = ""
    private lateinit var list: Table

    private fun rebuild(raw: String) {
        list.clear()
        val text = FeatureFilter.filter(raw, query.trim())
        if (text.isBlank()) list.emptyState("@client.features.empty")
        else list.add(StupidMarkupParser.format(text)).growX()
    }

    override fun show(): Dialog {
        cont.clear()
        buttons.clear()
        clearListeners()
        query = ""

        var str = Core.files.internal("features").readString("UTF-8")
        str = str.replace("\\{\\w+}".toRegex()) { res ->
            val value = res.value.removeSurrounding("{", "}")
            if (value == "p") return@replace ClientVars.clientCommandHandler.prefix // {p} becomes the client command prefix
            KeyBind.all.find { it.name == value }?.value?.key?.toString() ?: res.value // Keybind if it exists, keep as is otherwise
        }
        val raw = str

        cont.searchBar { query = it; rebuild(raw) }

        list = Table().top()
        rebuild(raw)
        cont.pane(list).grow().maxWidth(CONTENT_WIDTH).scrollX(false)
        addCloseButton()

        return super.show()
    }
}
