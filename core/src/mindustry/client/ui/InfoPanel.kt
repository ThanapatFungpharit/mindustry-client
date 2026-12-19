package mindustry.client.ui

import arc.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.ui.*

/** A small panel on the right of the HUD that the client's helpers write to; it's hidden while none has anything to say. */
object InfoPanel {
    private val timer = Interval()
    private var text = ""

    fun init() {
        Events.on(ClientLoadEvent::class.java) { build() }
    }

    private fun build() {
        ui.hudGroup.fill { t ->
            t.right() // Chat grows up the left side
            t.visible { ui.hudfrag.shown && (text.isNotEmpty() || AmmoOverlay.lowCount > 0) }
            t.table(Styles.black6) { p ->
                p.margin(6f).defaults().left()
                p.collapser({ c -> c.left().label { text }.style(Styles.outlineLabel).left().wrap().width(340f) }, { text.isNotEmpty() }).row()
                p.collapser({ c ->
                    c.button("", Icon.refreshSmall, Styles.flatt) { AmmoOverlay.refill() }.size(260f, 36f).update { it.setText(Core.bundle.format("client.refill.button", AmmoOverlay.lowCount)) }
                }, { AmmoOverlay.lowCount > 0 })
            }
        }
    }

    fun update() {
        if (!timer.get(20f)) return
        text = buildString {
            fun line(s: String?) { if (!s.isNullOrEmpty()) { if (isNotEmpty()) append('\n'); append(s) } }
            SchematicCheck.heldLines().each(::line)
            line(CoreRates.queueForecast())
            line(WaveReadiness.hudLine())
        }
    }
}
