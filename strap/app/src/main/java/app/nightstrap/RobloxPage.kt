package app.nightstrap

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The Roblox app itself: status, screen time, storage, permissions, battery, compilation, cleanup, log. */
class RobloxPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }

    private lateinit var statusLine: TextView
    private lateinit var usageBox: LinearLayout
    private lateinit var permBox: LinearLayout
    private lateinit var batteryBox: LinearLayout
    private lateinit var speedOut: TextView
    private lateinit var cleanOut: TextView
    private lateinit var logOut: TextView
    /** Bumped on each refresh, so answers from an older one are dropped. */
    private var gen = 0

    init {
        build()
    }

    private fun needsShell(): Method? {
        val m = a.method()
        if (m == Method.MANUAL) {
            a.toast("Needs Shizuku or root (Setup tab)")
            return null
        }
        return m
    }

    /** Runs a shell action, shows its answer in [out] (or a toast), then refreshes. */
    private fun act(out: TextView?, busy: String, work: (Method) -> Exec) {
        val m = needsShell() ?: return
        out?.apply { visibility = View.VISIBLE; text = busy }
        a.background({ work(m) }) { r ->
            val e = r.getOrElse { Exec.fail(it.message ?: "failed") }
            if (out != null) out.text = e.text.ifBlank { if (e.ok) "Done." else "Failed (exit ${e.code})." }
            else a.toast(e.text.lines().firstOrNull()?.ifBlank { null } ?: if (e.ok) "Done" else "Failed")
            refresh()
        }
    }

    private fun build() {
        list.removeAllViews()

        val sc = ui.card(list, "Roblox app")
        statusLine = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        sc.addView(statusLine)
        sc.addView(ui.row(
            ui.button("Open", Ui.Kind.Primary) { if (!Roblox.launch(a)) a.toast("Roblox isn't installed") },
            ui.button("Force stop", Ui.Kind.Secondary) { act(null, "") { m -> Writer.forceStop(m) } },
            ui.button("App info", Ui.Kind.Secondary) {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${Roblox.PKG}")))
            },
        ))

        val uc = ui.card(list, "Screen time and storage", "How long Roblox was on screen each day, from Android's own records, and what it takes up.")
        usageBox = ui.vbox()
        uc.addView(usageBox)

        val pc = ui.card(list, "Permissions", "What Roblox may use. Turning one off is the same as in Android's settings; Roblox asks again when it needs it.")
        permBox = ui.vbox()
        pc.addView(permBox)

        val bc = ui.card(list, "Battery and background")
        batteryBox = ui.vbox()
        bc.addView(batteryBox)

        val cc = ui.card(
            list, "Speed up Roblox's app",
            "Compiles Roblox's Java and Kotlin code ahead of time in full (\"speed\"), so its menus, chat and loading screens start faster. The game engine itself is native code and runs the same. Takes a minute or two; Android may slim it back down later.",
        )
        speedOut = ui.output().apply { visibility = View.GONE }
        cc.addView(ui.row(
            ui.button("Compile", Ui.Kind.Primary) { act(speedOut, "Compiling… this takes a while") { m -> RobloxControl.compileSpeed(m) } },
            ui.button("Status", Ui.Kind.Secondary) { act(speedOut, "Asking ART…") { m -> RobloxControl.compileStatus(m) } },
            ui.button("Reset", Ui.Kind.Secondary) { act(speedOut, "Resetting…") { m -> RobloxControl.compileReset(m) } },
        ))
        cc.addView(ui.space(8))
        cc.addView(speedOut)

        val kc = ui.card(list, "Clean up")
        cleanOut = ui.output().apply { visibility = View.GONE }
        kc.addView(ui.row(
            ui.button("Clear cache", Ui.Kind.Secondary) { act(cleanOut, "Clearing the cache…") { m -> RobloxControl.clearCache(m) } },
            ui.button("Clear all data", Ui.Kind.Danger) {
                a.dialog(
                    "Clear all of Roblox's data?",
                    "Signs you out of Roblox and resets its settings on this phone, like a fresh install. Your account and everything on it stays.",
                ).setPositiveButton("Clear everything") { _, _ ->
                    act(cleanOut, "Clearing…") { m -> RobloxControl.clearData(m) }
                }.setNegativeButton("Cancel", null).show()
            },
        ))
        kc.addView(ui.space(8))
        kc.addView(cleanOut)

        val lc = ui.card(list, "Roblox's log", "Its own lines in the system log while it runs: errors, joins, what it loaded.")
        logOut = ui.output().apply { visibility = View.GONE; maxLines = 400 }
        lc.addView(ui.row(
            ui.button("Show log", Ui.Kind.Secondary) { act(logOut, "Reading…") { m -> RobloxControl.log(m) } },
            ui.button("Copy", Ui.Kind.Ghost) {
                if (logOut.visibility == View.VISIBLE) a.copy("Roblox log", logOut.text.toString()) else a.toast("Show the log first")
            },
        ))
        lc.addView(ui.space(8))
        lc.addView(logOut)
    }

    override fun refresh() {
        if (!::statusLine.isInitialized) return
        gen++
        val pi = RobloxControl.info(a)
        if (pi == null) {
            statusLine.text = "Roblox isn't installed."
            statusLine.setTextColor(C.bad)
        } else {
            val updated = DateUtils.getRelativeTimeSpanString(pi.lastUpdateTime, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS)
            statusLine.text = "Version ${pi.versionName}, updated $updated."
            statusLine.setTextColor(C.text2)
            val m = a.method()
            if (m != Method.MANUAL) a.background({ RobloxControl.pid(m) }) { r ->
                val pid = r.getOrNull()
                statusLine.text = "Version ${pi.versionName}, updated $updated. " + if (pid != null) "Running (pid $pid)." else "Not running."
            }
        }
        renderUsage()
        renderPermissions()
        renderBattery()
    }

    private fun renderUsage() {
        usageBox.removeAllViews()
        if (!RobloxControl.usageAllowed(a)) {
            usageBox.addView(ui.body("Needs usage access. With Shizuku, Nightstrap can turn it on for itself.").apply { setPadding(0, ui.dp(6), 0, 0) })
            usageBox.addView(ui.row(
                ui.button("Allow with Shizuku", Ui.Kind.Primary) { act(null, "") { m -> RobloxControl.allowUsage(m, a) } },
                ui.button("Open settings", Ui.Kind.Secondary) { a.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
            ))
            return
        }
        val g = gen
        a.background({ RobloxControl.screenMinutes(a) to RobloxControl.storage(a) }) { r ->
            if (g != gen) return@background
            usageBox.removeAllViews()
            val (minutes, storage) = r.getOrNull() ?: (null to null)
            if (minutes != null) {
                val today = minutes.last()
                val week = minutes.sum()
                fun hm(m: Int) = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
                usageBox.addView(ui.text("Today ${hm(today)} · this week ${hm(week)}", 15f, C.text, bold = true).apply {
                    setPadding(0, ui.dp(8), 0, ui.dp(4))
                })
                usageBox.addView(PlayChart(a, minutes), LinearLayout.LayoutParams(MATCH, WRAP))
            }
            if (storage != null) {
                fun f(b: Long) = Formatter.formatShortFileSize(a, b)
                usageBox.addView(ui.listRow(
                    "Storage ${f(storage.app + storage.data + storage.cache)}",
                    "App ${f(storage.app)} · data ${f(storage.data)} · cache ${f(storage.cache)}",
                ))
            }
        }
    }

    private fun renderPermissions() {
        permBox.removeAllViews()
        val perms = RobloxControl.permissions(a)
        if (perms.isEmpty()) {
            permBox.addView(ui.body("Roblox isn't installed, or asks for none of these.").apply { setPadding(0, ui.dp(6), 0, 0) })
            return
        }
        for ((p, granted) in perms) {
            permBox.addView(ui.toggle(p.label, p.about, granted) { on ->
                val m = needsShell()
                if (m == null) {
                    renderPermissions()
                    return@toggle
                }
                a.background({ RobloxControl.setPermission(m, p.name, on) }) { r ->
                    val e = r.getOrNull()
                    if (e?.ok != true) a.toast(e?.text?.ifBlank { null } ?: "Android didn't allow that")
                    renderPermissions()
                }
            })
        }
    }

    private fun renderBattery() {
        batteryBox.removeAllViews()
        val unrestricted = RobloxControl.batteryUnrestricted(a)
        batteryBox.addView(ui.toggle(
            "Unrestricted battery",
            "Battery saving leaves Roblox alone, so a game in the background isn't cut off as quickly.",
            unrestricted,
        ) { on -> act(null, "") { m -> RobloxControl.setBatteryUnrestricted(m, on) } })

        val m = a.method()
        if (m == Method.MANUAL) {
            batteryBox.addView(ui.caption("Background running and standby bucket need Shizuku or root.").apply { setPadding(0, ui.dp(6), 0, 0) })
            return
        }
        val g = gen
        a.background({ RobloxControl.background(m) to RobloxControl.bucket(m) }) { r ->
            if (g != gen) return@background
            val (bg, bucket) = r.getOrNull() ?: (null to null)
            if (bg != null) {
                batteryBox.addView(ui.toggle(
                    "Run in the background",
                    "Off stops Roblox doing anything once you leave it, like Android's \"Restricted\" battery setting.",
                    bg,
                ) { on -> act(null, "") { mm -> RobloxControl.setBackground(mm, on) } })
            }
            batteryBox.addView(ui.label("Standby bucket", "How often Android lets Roblox run in the background. Active is the most; Android moves it around as you use it."))
            val idx = RobloxControl.BUCKETS.indexOfFirst { it.first == bucket }
            batteryBox.addView(ui.segmented(RobloxControl.BUCKETS.map { it.second }, idx) { i ->
                act(null, "") { mm -> RobloxControl.setBucket(mm, RobloxControl.BUCKETS[i].first) }
            })
        }
    }
}
