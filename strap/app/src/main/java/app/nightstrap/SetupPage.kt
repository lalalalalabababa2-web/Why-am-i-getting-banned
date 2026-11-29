package app.nightstrap

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.ScrollView
import android.widget.TextView

/** Getting access set up (Shizuku or root), choosing how to write, and checking it worked. */
class SetupPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }

    private lateinit var robloxLine: TextView
    private lateinit var shizukuState: TextView
    private lateinit var shizukuHelp: TextView
    private lateinit var shizukuButton: TextView
    private lateinit var rootState: TextView
    private lateinit var methodNote: TextView
    private lateinit var output: TextView

    init {
        build()
    }

    private fun build() {
        val rc = ui.card(list, "Roblox")
        robloxLine = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        rc.addView(robloxLine)

        val sc = ui.card(list, "Shizuku", "Lets Nightstrap run commands as the adb shell user, straight from the phone. No root, no computer.")
        shizukuState = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) }
        shizukuHelp = ui.caption("").apply { setPadding(0, ui.dp(4), 0, 0) }
        shizukuButton = ui.button("", Ui.Kind.Primary) { shizukuAction() }
        sc.addView(shizukuState)
        sc.addView(shizukuHelp)
        sc.addView(ui.row(shizukuButton))

        val root = ui.card(list, "Root", "If the phone is rooted (Magisk, KernelSU), root works too, and also writes into Roblox's own folder.")
        rootState = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) }
        root.addView(rootState)
        root.addView(ui.row(ui.button("Check for root", Ui.Kind.Secondary) { checkRoot() }))

        val mc = ui.card(list, "How to write the flags")
        mc.addView(ui.space(8))
        mc.addView(ui.segmented(Method.entries.map { it.label }, a.prefs.method.ordinal) { i ->
            a.prefs.method = Method.entries[i]
            a.refreshAll()
        })
        methodNote = ui.caption("").apply { setPadding(0, ui.dp(8), 0, 0) }
        mc.addView(methodNote)

        val dc = ui.card(
            list, "Check it worked",
            "Roblox reads the file when it starts. Apply, restart Roblox, play for a moment, then look for its settings lines in the system log.",
        )
        dc.addView(ui.row(
            ui.button("Read file back", Ui.Kind.Secondary) { run("Reading the file…") { Writer.readBack(it) } },
            ui.button("Roblox log", Ui.Kind.Secondary) { run("Reading the log…") { m -> Writer.log(m).let { e -> if (e.ok && e.out.isBlank()) e.copy(out = "No settings lines from Roblox in the log yet. Open Roblox, then try again.") else e } } },
        ))
        output = ui.output().apply { visibility = View.GONE }
        dc.addView(ui.space(10))
        dc.addView(output)

        val kc = ui.card(list, "Good to know")
        listOf(
            "Roblox only listens to ${Allowlist.names.size} allowlisted flags since September 2025. Nightstrap writes anything you add, but Roblox skips the rest.",
            "There is no FPS-unlock flag any more: DFIntTaskSchedulerTargetFps isn't on the allowlist. Roblox's own Settings → Maximum Frame Rate goes up to what the screen can show.",
            "Roblox's Android app has the path ${Writer.TMP} in its code, and Shizuku can write there. Use Roblox log above to check that your Roblox version reads it.",
            "Nightstrap never touches the Roblox app itself. Custom fonts, sounds or cursors would mean repacking and re-signing Roblox, which breaks Play Store updates and is the kind of change that gets an account flagged.",
            "Remove from phone (Flags tab) deletes the file, and Roblox is back to stock on its next start.",
        ).forEach { kc.addView(ui.body("•  $it").apply { setPadding(0, ui.dp(8), 0, 0) }) }
    }

    override fun refresh() {
        if (!::robloxLine.isInitialized) return
        val info = Roblox.info(a)
        robloxLine.text = if (info == null) "Not installed." else "Installed, version ${info.versionName}."
        robloxLine.setTextColor(if (info == null) C.bad else C.text2)

        val installed = Shiz.installed(a)
        val running = Shiz.running()
        val granted = Shiz.granted()
        when {
            !installed -> {
                shizukuState.text = "Not installed"; shizukuState.setTextColor(C.warn)
                shizukuHelp.text = "Install Shizuku from the Play Store, then start it with Wireless debugging (it walks you through pairing once)."
                shizukuButton.text = "Get Shizuku"
            }
            !running -> {
                shizukuState.text = "Installed, not running"; shizukuState.setTextColor(C.warn)
                shizukuHelp.text = "Open Shizuku and tap Start under \"Start via Wireless debugging\". It needs restarting after the phone reboots."
                shizukuButton.text = "Open Shizuku"
            }
            !granted -> {
                shizukuState.text = "Running, not allowed yet"; shizukuState.setTextColor(C.warn)
                shizukuHelp.text = if (Shiz.deniedForGood()) "Permission was denied for good. Allow Nightstrap in Shizuku → Authorized applications."
                else "Shizuku will ask whether Nightstrap may use it."
                shizukuButton.text = "Allow Nightstrap"
            }
            else -> {
                val uid = Shiz.uid()
                shizukuState.text = if (uid == 0) "Connected, running as root" else "Connected"
                shizukuState.setTextColor(C.good)
                shizukuHelp.text = "Running as uid $uid${if (uid == 2000) " (adb shell)" else ""}. Apply writes the flags through it."
                shizukuButton.text = "Test it"
            }
        }

        rootState.text = if (a.prefs.rootOk) "Root works" else "Not checked, or not rooted"
        rootState.setTextColor(if (a.prefs.rootOk) C.good else C.text3)

        val resolved = a.method()
        methodNote.text = when (a.prefs.method) {
            Method.AUTO -> "Auto uses Shizuku when it's connected, then root if the check passed, otherwise an adb command. Right now: ${resolved.label}."
            Method.SHIZUKU -> "Always Shizuku." + if (!granted) " It isn't connected yet, so Apply will fail until it is." else ""
            Method.ROOT -> "Always root (su)." + if (!a.prefs.rootOk) " Root hasn't passed the check yet." else ""
            Method.MANUAL -> "Apply saves the file and gives you an adb command to run from a computer."
        }
    }

    private fun shizukuAction() {
        when {
            !Shiz.installed(a) -> openStore(Shiz.PKG)
            !Shiz.running() -> {
                val i = a.packageManager.getLaunchIntentForPackage(Shiz.PKG)
                if (i != null) a.startActivity(i) else openStore(Shiz.PKG)
            }
            !Shiz.granted() -> {
                if (Shiz.deniedForGood()) {
                    a.packageManager.getLaunchIntentForPackage(Shiz.PKG)?.let { a.startActivity(it) }
                } else if (!Shiz.request()) {
                    a.toast("Shizuku didn't answer. Is it running?")
                }
            }
            else -> show("Testing Shizuku…") { Shiz.exec("id; getenforce 2>/dev/null; ls -ld /data/local/tmp") }
        }
    }

    private fun checkRoot() {
        rootState.text = "Checking… (allow the root prompt)"
        rootState.setTextColor(C.text2)
        a.background({ Root.check() }) { r ->
            val ok = r.getOrDefault(false)
            a.prefs.rootOk = ok
            a.toast(if (ok) "Root works" else "No root on this phone")
            a.refreshAll()
        }
    }

    private fun run(busy: String, work: (Method) -> Exec) {
        val m = a.method()
        output.visibility = View.VISIBLE
        if (m == Method.MANUAL) {
            output.text = "Needs Shizuku or root. Set one up above."
            return
        }
        show(busy) { work(m) }
    }

    private fun show(busy: String, work: () -> Exec) {
        output.visibility = View.VISIBLE
        output.text = busy
        a.background(work) { r ->
            val e = r.getOrElse { Exec.fail(it.message ?: "failed") }
            output.text = e.text.ifBlank { "(no output, exit code ${e.code})" }
        }
    }

    private fun openStore(pkg: String) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
        runCatching { a.startActivity(market) }.onFailure {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
        }
    }
}
