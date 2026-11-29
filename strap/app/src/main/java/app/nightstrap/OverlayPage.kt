package app.nightstrap

import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** The performance overlay: on/off, what it shows, how it looks, and past sessions. */
class OverlayPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }
    private val settings = OverlaySettings(a)

    private lateinit var state: TextView
    private lateinit var note: TextView
    private lateinit var toggleButton: TextView
    private lateinit var apiBox: LinearLayout
    private lateinit var sessionBox: LinearLayout

    init {
        build()
    }

    private fun build() {
        list.removeAllViews()

        val c = ui.card(list, "Performance overlay", "A small panel over Roblox with FPS, frame times, CPU, RAM and temperatures. Drag it to move, tap it to fold, hold it to come back here.")
        state = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) }
        note = ui.caption("").apply { setPadding(0, ui.dp(4), 0, 0) }
        toggleButton = ui.button("", Ui.Kind.Primary) { a.toggleOverlay() }
        c.addView(state)
        c.addView(note)
        c.addView(ui.row(toggleButton))
        c.addView(ui.caption("Also in Quick Settings: edit your tiles and add \"Nightstrap overlay\".").apply { setPadding(0, ui.dp(10), 0, 0) })

        val sc = ui.card(list, "Show")
        sc.addView(ui.space(8))
        sc.addView(ui.multiChips(OverlaySettings.STATS, settings.shown) { key, on ->
            settings.shown = if (on) settings.shown + key else settings.shown - key
            OverlayService.refresh(a)
        })

        val lc = ui.card(list, "Look")
        lc.addView(ui.label("Size"))
        lc.addView(ui.segmented(listOf("Small", "Medium", "Large"), settings.size) { settings.size = it; OverlayService.refresh(a) })
        lc.addView(ui.label("Opacity"))
        val opValue = ui.text("${settings.opacity}%", 14f, C.accent, bold = true)
        val opRow = ui.hbox()
        opRow.addView(ui.slider(70, settings.opacity - 30) { p ->
            settings.opacity = p + 30
            opValue.text = "${p + 30}%"
            OverlayService.refresh(a)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        opRow.addView(opValue, LinearLayout.LayoutParams(ui.dp(48), WRAP))
        opValue.textAlignment = View.TEXT_ALIGNMENT_VIEW_END
        lc.addView(opRow)
        lc.addView(ui.label("Move to a corner"))
        lc.addView(ui.row(
            ui.button("Top left", Ui.Kind.Secondary) { snap(0) },
            ui.button("Top right", Ui.Kind.Secondary) { snap(1) },
            topGap = 0,
        ))
        lc.addView(ui.row(
            ui.button("Bottom left", Ui.Kind.Secondary) { snap(2) },
            ui.button("Bottom right", Ui.Kind.Secondary) { snap(3) },
            topGap = 8,
        ))
        lc.addView(ui.space(6))
        lc.addView(ui.toggle("Click-through", "Touches pass to the game; the panel can't be moved or tapped. Android caps it at 80% opacity.", settings.locked) {
            settings.locked = it; OverlayService.refresh(a)
        })
        lc.addView(ui.toggle("Only over Roblox", "Hides the panel while Roblox isn't in front. Needs Shizuku or root to tell.", settings.hideOutsideRoblox) {
            settings.hideOutsideRoblox = it
        })
        lc.addView(ui.toggle("Folded", "Just the FPS line. Tapping the panel switches too.", settings.compact) {
            settings.compact = it; OverlayService.refresh(a)
        })

        val ac = ui.card(list, "Vulkan or OpenGL?", "Average FPS the overlay measured with each graphics API you applied. Play a few minutes with each to compare.")
        apiBox = ui.vbox()
        ac.addView(apiBox)

        val hc = ui.card(list, "Sessions")
        sessionBox = ui.vbox()
        hc.addView(sessionBox)
        hc.addView(ui.row(ui.button("Clear history", Ui.Kind.Danger) {
            a.dialog("Clear session history?").setPositiveButton("Clear") { _, _ -> Sessions(a).clear(); refresh() }
                .setNegativeButton("Cancel", null).show()
        }))
    }

    private fun snap(corner: Int) {
        val dm = a.resources.displayMetrics
        val margin = ui.dp(12)
        val w = ui.dp(170)
        val h = ui.dp(170)
        settings.x = if (corner % 2 == 0) margin else dm.widthPixels - w - margin
        settings.y = if (corner < 2) ui.dp(40) else dm.heightPixels - h - ui.dp(60)
        OverlayService.refresh(a)
        a.toast("Moved. Drag the panel to fine-tune.")
    }

    override fun refresh() {
        if (!::state.isInitialized) return
        val on = OverlayService.running
        state.text = if (on) "On" else "Off"
        state.setTextColor(if (on) C.good else C.text3)
        toggleButton.text = if (on) "Stop overlay" else "Start overlay"
        note.text = when {
            !android.provider.Settings.canDrawOverlays(a) -> "Starting it asks to let Nightstrap display over other apps."
            a.method() == Method.MANUAL -> "Without Shizuku or root it can show battery, RAM, clock and thermal status, but not FPS, CPU or Roblox's own numbers."
            else -> "FPS comes from Roblox's frames on screen, through ${a.method().label}."
        }

        apiBox.removeAllViews()
        val by = Sessions(a).byApi()
        if (by.isEmpty()) {
            apiBox.addView(ui.body("No measured sessions yet.").apply { setPadding(0, ui.dp(6), 0, 0) })
        } else {
            for ((api, v) in by.entries.sortedByDescending { it.value.first }) {
                apiBox.addView(ui.listRow(api, "${v.second / 60} min measured", ui.text("${v.first.roundToInt()} fps", 15f, C.accent, bold = true)))
            }
        }

        sessionBox.removeAllViews()
        val all = Sessions(a).all()
        if (all.isEmpty()) {
            sessionBox.addView(ui.body("Play with the overlay on and each session of 30 seconds or more shows up here.").apply { setPadding(0, ui.dp(6), 0, 0) })
        } else {
            val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            all.take(15).forEachIndexed { i, s ->
                if (i > 0) sessionBox.addView(ui.divider())
                val parts = buildList {
                    add(if (s.seconds >= 3600) "${s.seconds / 3600} h ${s.seconds / 60 % 60} min" else "${(s.seconds + 30) / 60} min")
                    s.low1?.let { add("1% ${it.roundToInt()}") }
                    s.maxCpuTemp?.let { add("CPU max %.0f°C".format(it)) }
                    s.batteryUsed?.let { add("-$it% battery") }
                    add(s.api)
                }
                sessionBox.addView(ui.listRow(
                    fmt.format(Date(s.start)), parts.joinToString(" · "),
                    ui.text(s.avgFps?.let { "${it.roundToInt()} fps" } ?: "–", 15f, C.accent, bold = true),
                ))
            }
        }
    }
}
