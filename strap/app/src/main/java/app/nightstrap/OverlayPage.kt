package app.nightstrap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Minutes played per day, as bars, with the day under each. */
internal class PlayChart(ctx: Context, private val minutes: List<Int>) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.accent }
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.surface3 }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.text3; textSize = 11 * d; textAlign = Paint.Align.CENTER }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.text2; textSize = 10.5f * d; textAlign = Paint.Align.CENTER }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (130 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val n = minutes.size
        val slot = width / n.toFloat()
        val top = 16 * d
        val bottom = height - 20 * d
        val max = (minutes.maxOrNull() ?: 0).coerceAtLeast(1)
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -(n - 1))
        for (i in 0 until n) {
            val cx = slot * i + slot / 2
            val bw = slot * 0.5f
            val h = (bottom - top) * minutes[i] / max
            val r = RectF(cx - bw / 2, bottom - h.coerceAtLeast(3 * d), cx + bw / 2, bottom)
            c.drawRoundRect(r, 4 * d, 4 * d, if (minutes[i] > 0) bar else empty)
            if (minutes[i] > 0) c.drawText(if (minutes[i] >= 60) "${minutes[i] / 60}h" else "${minutes[i]}m", cx, r.top - 4 * d, value)
            val day = cal.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.SHORT, Locale.getDefault()) ?: ""
            c.drawText(if (i == n - 1) "Today" else day, cx, height - 4 * d, label)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
    }
}

/** The overlay and session tracker: on/off, what it shows, what it does while you play, benchmarks, history. */
class OverlayPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }
    private val settings = OverlaySettings(a)

    private lateinit var state: TextView
    private lateinit var note: TextView
    private lateinit var toggleButton: TextView
    private lateinit var benchBox: LinearLayout
    private lateinit var apiBox: LinearLayout
    private lateinit var historyBox: LinearLayout

    // benchmark choices
    private var benchGame: Roblox.Game? = null
    private val benchPicks = linkedSetOf("preset:Defaults", "current")
    private var benchSeconds = 60

    init {
        build()
    }

    private fun build() {
        list.removeAllViews()

        val c = ui.card(list, "Performance overlay", "FPS, temps and more over the game", icon = R.drawable.ic_tab_overlay, info = "A small panel over Roblox with FPS, frame times, CPU, RAM, temperatures and the server's location. Drag it to move, tap to fold, hold to come back here.")
        state = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) }
        note = ui.caption("").apply { setPadding(0, ui.dp(4), 0, 0) }
        toggleButton = ui.button("", Ui.Kind.Primary) { a.toggleOverlay() }
        c.addView(state)
        c.addView(note)
        c.addView(ui.row(toggleButton))
        c.addView(ui.toggle("Show the panel", "Off: tracking only, nothing on screen", settings.showPanel) {
            settings.showPanel = it; OverlayService.refresh(a)
        })
        c.addView(ui.caption("Also a Quick Settings tile").apply { setPadding(0, ui.dp(4), 0, 0) })

        val dc = ui.card(list, "Diagnostics", "FPS or server missing? Copy this", icon = R.drawable.ic_code, info = "Collects what your phone reports: Roblox's layers and their frames, TimeStats, its network sockets and log lines. Run it while a game is on screen, then copy it and send it.")
        val diag = ui.output().apply { visibility = View.GONE }
        dc.addView(ui.row(
            ui.button("Run diagnostics", Ui.Kind.Secondary) {
                val m = a.method()
                diag.visibility = View.VISIBLE
                if (m == Method.MANUAL) {
                    diag.text = "Needs access: pair Wireless debugging on the Setup tab."
                    return@button
                }
                diag.text = "Collecting…"
                val uid = runCatching { a.packageManager.getApplicationInfo(Roblox.PKG, 0).uid }.getOrDefault(-1)
                a.background({ Writer.exec(m, StatsSampler.diagnostics(uid), timeoutSec = 60) }) { r ->
                    diag.text = r.getOrNull()?.text?.ifBlank { null } ?: "No answer: ${r.exceptionOrNull()?.message}"
                }
            },
            ui.button("Copy", Ui.Kind.Ghost) {
                if (diag.visibility == View.VISIBLE) a.copy("Nightstrap diagnostics", diag.text.toString()) else a.toast("Run it first")
            },
        ))
        dc.addView(ui.space(8))
        dc.addView(diag)

        val sc = ui.card(list, "Show", icon = R.drawable.ic_eye)
        sc.addView(ui.space(8))
        sc.addView(ui.multiChips(OverlaySettings.STATS, settings.shown) { key, on ->
            settings.shown = if (on) settings.shown + key else settings.shown - key
            OverlayService.refresh(a)
        })

        val lc = ui.card(list, "Look", icon = R.drawable.ic_palette)
        lc.addView(ui.label("Size"))
        lc.addView(ui.segmented(listOf("Small", "Medium", "Large"), settings.size) { settings.size = it; OverlayService.refresh(a) })
        lc.addView(ui.label("Background", "The numbers always stay solid"))
        val opValue = ui.text("${settings.opacity}%", 14f, C.accent, bold = true)
        val opRow = ui.hbox()
        opRow.addView(ui.slider(100, settings.opacity.coerceIn(0, 100)) { p ->
            settings.opacity = p
            opValue.text = "$p%"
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
        lc.addView(ui.toggle("Click-through", "Touches pass to the game", settings.locked) {
            settings.locked = it; OverlayService.refresh(a)
        })
        lc.addView(ui.toggle("Only over Roblox", "Hidden in other apps", settings.hideOutsideRoblox) {
            settings.hideOutsideRoblox = it
        })
        lc.addView(ui.toggle("Folded", "Just the FPS line", settings.compact) {
            settings.compact = it; OverlayService.refresh(a)
        })

        val pc = ui.card(list, "While playing", "On when Roblox is in front, off after", icon = R.drawable.ic_bolt, info = "Done when Roblox comes to the front and undone 5 s after it leaves. Each change is saved before it's made, so if Nightstrap is closed mid-game the phone is put back the next time it starts. Needs the overlay (or its tracker) running, and access from the Setup tab.")
        pc.addView(ui.toggle("Clear background apps", "More free RAM", settings.killBackground) { settings.killBackground = it })
        pc.addView(ui.toggle("Do Not Disturb", "Priority only while you play", settings.dnd) { settings.dnd = it })
        pc.addView(ui.toggle("Block pop-up notifications", "No banners over the game; they still arrive", settings.blockHeadsUp) { settings.blockHeadsUp = it })
        pc.addView(ui.toggle("Max refresh rate", "Some phones ignore this", settings.maxRefresh) { settings.maxRefresh = it })
        pc.addView(ui.toggle("Stop background scans", "Wi-Fi and Bluetooth scanning, for steadier ping", settings.noScans) { settings.noScans = it })
        pc.addView(ui.toggle("Disable animations", "System animations to 0", settings.disableAnimations) { settings.disableAnimations = it })
        pc.addView(ui.toggle("Battery saver off", "Turned back on after, if it was on", settings.performanceMode) { settings.performanceMode = it })
        pc.addView(ui.toggle("Keep screen on", "No timeout while you play", settings.keepScreenOn) { settings.keepScreenOn = it })
        pc.addView(ui.toggle("Boost Roblox's priority", "Root only: every thread at top CPU priority", settings.boostPriority) { settings.boostPriority = it })
        pc.addView(ui.toggle("Rejoin after a crash", "Reopens the same server if Roblox dies mid-game", settings.rejoinAfterCrash) { settings.rejoinAfterCrash = it })
        pc.addView(ui.label("Lower the resolution", "The whole screen, layout kept. Roblox may reload once when it changes."))
        val resOpts = listOf("Off" to 0, "90%" to 90, "80%" to 80, "70%" to 70, "60%" to 60, "50%" to 50)
        pc.addView(ui.segmented(resOpts.map { it.first }, resOpts.indexOfFirst { it.second == settings.lowerResolution }.coerceAtLeast(0)) {
            settings.lowerResolution = resOpts[it].second
        })
        pc.addView(ui.toggle("Server notice", "Which city you joined", settings.serverNotice) { settings.serverNotice = it })
        pc.addView(ui.toggle("Session summary", "Time, FPS and heat after", settings.summaryNotice) { settings.summaryNotice = it })
        pc.addView(ui.label("Heat warning", "After 15 s at this temperature"))
        pc.addView(ui.segmented(OverlaySettings.HEAT.map { if (it == 0) "Off" else "$it °C" }, OverlaySettings.HEAT.indexOf(settings.heatLimit).coerceAtLeast(0)) {
            settings.heatLimit = OverlaySettings.HEAT[it]
        })

        val bc = ui.card(list, "Benchmark", "Finds your fastest setup", icon = R.drawable.ic_timer, info = "Each setup is applied in turn, Roblox reopens the game, and FPS is measured once it has loaded. Your own flags go back afterwards.")
        benchBox = ui.vbox()
        bc.addView(benchBox)

        val ac = ui.card(list, "Vulkan or OpenGL?", "Your measured average FPS", icon = R.drawable.ic_chart)
        apiBox = ui.vbox()
        ac.addView(apiBox)

        val hc = ui.card(list, "Play time", icon = R.drawable.ic_history)
        historyBox = ui.vbox()
        hc.addView(historyBox)
        hc.addView(ui.row(ui.button("Clear history", Ui.Kind.Danger) {
            a.dialog("Clear session history?").setPositiveButton("Clear") { _, _ -> Sessions(a).clear(); refresh() }
                .setNegativeButton("Cancel", null).show()
        }))
    }

    private fun snap(corner: Int) {
        val dm = a.resources.displayMetrics
        val margin = ui.dp(12)
        val w = ui.dp(170)
        val h = ui.dp(190)
        settings.x = if (corner % 2 == 0) margin else dm.widthPixels - w - margin
        settings.y = if (corner < 2) ui.dp(40) else dm.heightPixels - h - ui.dp(60)
        OverlayService.refresh(a)
        a.toast("Moved. Drag the panel to fine-tune.")
    }

    // ---- benchmark

    /** Everything that can be benchmarked: stock, the flags being edited, saved profiles, presets. */
    private fun setups(): List<Pair<String, Bench.Setup>> {
        val out = ArrayList<Pair<String, Bench.Setup>>()
        out += "preset:Defaults" to Bench.Setup("Stock", "{}\n")
        out += "current" to Bench.Setup("Your flags", a.store.toJson())
        val profiles = Profiles(a)
        for (n in profiles.names()) profiles.get(n)?.let { out += "p:$n" to Bench.Setup(n, it) }
        for (p in Presets.all) if (p.name != "Defaults") out += "preset:${p.name}" to Bench.Setup(p.name, FlagStore.json(p.flags))
        return out
    }

    private fun games(): List<Roblox.Game> {
        val fav = a.favorites.all()
        val rec = Recents(a).all().filter { it.name.isNotBlank() && fav.none { f -> f.placeId == it.placeId } }
            .distinctBy { it.placeId }.map { Roblox.Game(it.placeId, 0, it.name, "", 0, null) }
        return fav + rec
    }

    private fun renderBench() {
        benchBox.removeAllViews()
        val games = games()
        if (benchGame == null || games.none { it.placeId == benchGame?.placeId }) benchGame = games.firstOrNull()
        val g = benchGame
        if (g == null) {
            benchBox.addView(ui.body("Save a game on the Launch tab first; the benchmark plays it.").apply { setPadding(0, ui.dp(8), 0, 0) })
        } else {
            benchBox.addView(ui.label("Game"))
            benchBox.addView(ui.listRow(g.name, "place ${g.placeId}", ui.text("Change", 14f, C.accent, bold = true), onClick = {
                a.dialog("Benchmark game").setItems(games.map { it.name }.toTypedArray()) { _, i ->
                    benchGame = games[i]; renderBench()
                }.show()
            }))
            val all = setups()
            benchPicks.retainAll(all.map { it.first }.toSet())
            benchBox.addView(ui.label("Compare", "Pick two to four."))
            benchBox.addView(ui.multiChips(all.map { it.first to it.second.label }, benchPicks) { key, on ->
                if (on) benchPicks += key else benchPicks -= key
            })
            benchBox.addView(ui.label("Measure each for"))
            val lengths = listOf(30, 60, 90)
            benchBox.addView(ui.segmented(lengths.map { "$it s" }, lengths.indexOf(benchSeconds).coerceAtLeast(1)) { benchSeconds = lengths[it] })
            benchBox.addView(ui.row(ui.button("Start benchmark", Ui.Kind.Primary) { startBench(g, all) }))
            benchBox.addView(ui.caption("Takes about a minute and a half per setup. Later runs start hotter, so a few FPS either way is noise.").apply {
                setPadding(0, ui.dp(8), 0, 0)
            })
        }

        val last = Bench.last(a) ?: return
        benchBox.addView(ui.divider())
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        benchBox.addView(ui.text("Last run: ${last.game}", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(8), 0, 0) })
        benchBox.addView(ui.caption("${fmt.format(Date(last.at))} · ${last.seconds} s each"))
        val w = last.winner
        for (r in last.results) {
            val sub = r.note ?: listOfNotNull(
                r.low1?.let { "1% low ${it.roundToInt()}" },
                r.avgCpu?.let { "CPU ${it.roundToInt()}%" },
                r.maxTemp?.let { "max %.0f °C".format(it) },
            ).joinToString(" · ")
            benchBox.addView(ui.listRow(
                (if (r === w) "★ " else "") + r.label, sub,
                ui.text(r.avgFps?.let { "${it.roundToInt()} fps" } ?: "–", 15f, if (r === w) C.good else C.accent, bold = true),
            ))
        }
        if (w != null) {
            benchBox.addView(ui.row(ui.button("Apply ${w.label}", Ui.Kind.Secondary) {
                a.store.importJson(w.json, replace = true)
                a.applyFlags(restart = false)
            }))
        }
    }

    private fun startBench(g: Roblox.Game, all: List<Pair<String, Bench.Setup>>) {
        val chosen = all.filter { it.first in benchPicks }.map { it.second }
        when {
            chosen.size < 2 -> { a.toast("Pick at least two setups"); return }
            chosen.size > 4 -> { a.toast("Four at most"); return }
            a.method() == Method.MANUAL -> { a.toast("A benchmark needs access (Setup tab)"); return }
            !android.provider.Settings.canDrawOverlays(a) -> { a.requestOverlayPermission(); return }
            Roblox.info(a) == null -> { a.toast("Roblox isn't installed"); return }
        }
        val minutes = (chosen.size * (benchSeconds + 50) + 59) / 60
        a.dialog(
            "Start the benchmark?",
            "${chosen.joinToString(", ") { it.label }} on ${g.name}, about $minutes minutes. Roblox will close and reopen for each; don't touch the phone until the notification says it's done.",
        ).setPositiveButton("Start") { _, _ ->
            OverlayService.benchmark(a, Bench.Plan(g.placeId, g.name, benchSeconds, chosen))
            a.toast("Benchmark running")
        }.setNegativeButton("Cancel", null).show()
    }

    // ---- refresh

    override fun refresh() {
        if (!::state.isInitialized) return
        val on = OverlayService.running
        state.text = when {
            OverlayService.benchmarking -> "Benchmark running"
            on -> "On"
            else -> "Off"
        }
        state.setTextColor(if (on) C.good else C.text3)
        toggleButton.text = if (on) "Stop overlay" else "Start overlay"
        note.text = when {
            !android.provider.Settings.canDrawOverlays(a) -> "Starting it asks to let Nightstrap display over other apps."
            a.method() == Method.MANUAL -> "Without access it can show battery, RAM, clock and thermal status, but not FPS, CPU, Roblox's own numbers or the server."
            else -> "FPS comes from Roblox's frames on screen, through ${a.method().label}."
        }

        renderBench()

        apiBox.removeAllViews()
        val sessions = Sessions(a)
        val by = sessions.byApi()
        if (by.isEmpty()) {
            apiBox.addView(ui.body("No measured sessions yet.").apply { setPadding(0, ui.dp(6), 0, 0) })
        } else {
            for ((api, v) in by.entries.sortedByDescending { it.value.first }) {
                apiBox.addView(ui.listRow(api, "${v.second / 60} min measured", ui.text("${v.first.roundToInt()} fps", 15f, C.accent, bold = true)))
            }
        }

        historyBox.removeAllViews()
        val all = sessions.all()
        if (all.isEmpty()) {
            historyBox.addView(ui.body("Play with the overlay on and each session of 30 seconds or more shows up here.").apply { setPadding(0, ui.dp(6), 0, 0) })
            return
        }
        val week = sessions.minutesPerDay(7)
        val total = week.sum()
        val weekAvg = all.filter { it.start > System.currentTimeMillis() - 7 * 86_400_000L && it.avgFps != null }
            .let { l -> if (l.isEmpty()) null else l.sumOf { it.avgFps!!.toDouble() * it.seconds } / l.sumOf { it.seconds } }
        historyBox.addView(ui.text(
            "This week: " + (if (total >= 60) "${total / 60} h ${total % 60} min" else "$total min") +
                (weekAvg?.let { " · ${it.roundToInt()} fps average" } ?: ""),
            15f, C.text, bold = true,
        ).apply { setPadding(0, ui.dp(8), 0, ui.dp(4)) })
        historyBox.addView(PlayChart(a, week), LinearLayout.LayoutParams(MATCH, WRAP))
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        all.take(12).forEach { s ->
            historyBox.addView(ui.divider())
            val parts = buildList {
                add(if (s.seconds >= 3600) "${s.seconds / 3600} h ${s.seconds / 60 % 60} min" else "${(s.seconds + 30) / 60} min")
                s.low1?.let { add("1% ${it.roundToInt()}") }
                s.maxCpuTemp?.let { add("CPU max %.0f°C".format(it)) }
                s.batteryUsed?.let { add("-$it% battery") }
                add(s.api)
                if (s.label.isNotBlank() && s.label != "Custom") add(s.label)
                if (s.where.isNotBlank()) add(s.where)
            }
            historyBox.addView(ui.listRow(
                fmt.format(Date(s.start)), parts.joinToString(" · "),
                ui.text(s.avgFps?.let { "${it.roundToInt()} fps" } ?: "–", 15f, C.accent, bold = true),
            ))
        }
    }
}
