package mindustry.client.ui

import arc.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.ui.dialogs.*

object ChangelogDialog : BaseDialog("@client.changelog") {
    private var init = false
    private lateinit var list: Table
    private lateinit var raw: String

    private fun rebuild(query: String) {
        list.clear()
        val text = FeatureFilter.filter(raw, query.trim())
        if (text.isBlank()) list.emptyState("@client.features.empty")
        else list.add(StupidMarkupParser.format(text)).growX()
    }

    override fun show(): Dialog {
        if (!init) {
            init = true
            raw = Core.files.internal("changelog").readString("UTF-8")
            cont.searchBar { rebuild(it) }
            list = Table().top()
            rebuild("")
            cont.pane(list).grow().maxWidth(CONTENT_WIDTH).scrollX(false)
            addCloseButton()
        }
        return super.show()
    }
}
