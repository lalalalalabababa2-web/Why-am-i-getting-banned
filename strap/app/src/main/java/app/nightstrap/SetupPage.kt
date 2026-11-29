package app.nightstrap

import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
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
    private lateinit var adbState: TextView
    private lateinit var adbHelp: TextView
    private lateinit var adbButtons: android.widget.LinearLayout
    private lateinit var shizukuState: TextView
    private lateinit var shizukuHelp: TextView
    private lateinit var shizukuButton: TextView
    private lateinit var rootState: TextView
    private lateinit var methodNote: TextView
    private lateinit var output: TextView
    private lateinit var checkBox: android.widget.LinearLayout

    init {
        build()
    }

    private fun build() {
        val ac = ui.card(
            list, "Built-in access", "No Shizuku, no root", icon = R.drawable.ic_key,
            info = "Android only lets one app change another through Wireless debugging, Shizuku or root. Nightstrap talks to Wireless debugging itself: switch it on and pair once with the code it shows. It stays paired. After a reboot or a Wi-Fi change, switch Wireless debugging on again and Nightstrap reconnects by itself. Wireless debugging needs Wi-Fi.",
        )
        adbState = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(12), 0, 0) }
        adbHelp = ui.caption("").apply { setPadding(0, ui.dp(4), 0, 0) }
        adbButtons = ui.vbox()
        ac.addView(adbState)
        ac.addView(adbHelp)
        ac.addView(adbButtons)

        val rc = ui.card(list, "Roblox", icon = R.drawable.ic_tab_roblox)
        robloxLine = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        rc.addView(robloxLine)

        val sc = ui.card(list, "Shizuku", "The other way in, if you use it", icon = R.drawable.ic_layers, info = "Shizuku lets Nightstrap run commands as the adb shell user, straight from the phone. No root, no computer. Start it with Wireless debugging; after a reboot it has to be started again.")
        shizukuState = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) }
        shizukuHelp = ui.caption("").apply { setPadding(0, ui.dp(4), 0, 0) }
        shizukuButton = ui.button("", Ui.Kind.Secondary) { shizukuAction() }
        sc.addView(shizukuState)
        sc.addView(shizukuHelp)
        sc.addView(ui.row(shizukuButton))

        val root = ui.card(list, "Root", "Magisk or KernelSU", icon = R.drawable.ic_shield, info = "On a rooted phone, root works instead of Shizuku and also writes the flags into Roblox's own folder.")
        rootState = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(10), 0, 0) }
        root.addView(rootState)
        root.addView(ui.row(ui.button("Check for root", Ui.Kind.Secondary) { checkRoot() }))

        val mc = ui.card(list, "Write method", icon = R.drawable.ic_tab_setup)
        mc.addView(ui.space(8))
        mc.addView(ui.segmented(Method.entries.map { it.label }, a.prefs.method.ordinal) { i ->
            a.prefs.method = Method.entries[i]
            a.refreshAll()
        })
        methodNote = ui.caption("").apply { setPadding(0, ui.dp(8), 0, 0) }
        mc.addView(methodNote)
        mc.addView(ui.space(4))
        mc.addView(ui.toggle(
            "Keep flags applied",
            "Put back after updates or if removed",
            a.prefs.keepApplied,
        ) { a.prefs.keepApplied = it })

        val cc = ui.card(list, "Checkup", "Finds and fixes problems", icon = R.drawable.ic_check)
        checkBox = ui.vbox()
        cc.addView(checkBox)
        cc.addView(ui.row(ui.button("Run checkup", Ui.Kind.Primary) { runCheckup() }))

        val dc = ui.card(
            list, "Verify", "Read the file or Roblox's log", icon = R.drawable.ic_eye,
            info = "Roblox reads the file when it starts. Apply, restart Roblox, play for a moment, then look for its settings lines in the log.",
        )
        dc.addView(ui.row(
            ui.button("Read file back", Ui.Kind.Secondary) { run("Reading the file…") { Writer.readBack(it) } },
            ui.button("Roblox log", Ui.Kind.Secondary) { run("Reading the log…") { m -> Writer.log(m).let { e -> if (e.ok && e.out.isBlank()) e.copy(out = "No settings lines from Roblox in the log yet. Open Roblox, then try again.") else e } } },
        ))
        output = ui.output().apply { visibility = View.GONE }
        dc.addView(ui.space(10))
        dc.addView(output)

        val bc = ui.card(list, "Backup", "Everything, in one file", icon = R.drawable.ic_cloud)
        bc.addView(ui.row(
            ui.button("Export", Ui.Kind.Secondary) { a.exportBackup() },
            ui.button("Restore", Ui.Kind.Secondary) { a.importBackup() },
        ))

        val tc = ui.card(list, "Theme", icon = R.drawable.ic_moon)
        tc.addView(ui.space(10))
        tc.addView(ui.segmented(listOf("Dark", "Black", "Light", "System"), listOf(0, 3, 1, 2).indexOf(a.prefs.theme).coerceAtLeast(0)) { i ->
            val theme = listOf(0, 3, 1, 2)[i]
            val before = AppCompatDelegate.getDefaultNightMode()
            a.prefs.theme = theme
            App.applyTheme(theme)
            // Dark and Black share a night mode, so Android won't redraw on its own.
            if (AppCompatDelegate.getDefaultNightMode() == before) a.recreate()
        })

        val kc = ui.card(list, "Good to know", icon = R.drawable.ic_info)
        listOf(
            "Roblox only uses ${Allowlist.names.size} flags since Sept 2025. Others are written but ignored.",
            "No flag lowers ping: it depends on the server. Use Servers → Lowest ping.",
            "No FPS unlock flag any more. Use Roblox's Settings → Maximum Frame Rate.",
            "Nightstrap never modifies Roblox itself, so nothing here risks your account.",
            "Remove (Flags tab) deletes the file; Roblox is stock on its next start.",
        ).forEach { kc.addView(ui.body("•  $it").apply { setPadding(0, ui.dp(8), 0, 0) }) }
    }

    private fun renderAdb() {
        adbButtons.removeAllViews()
        when {
            !Adb.supported() -> {
                adbState.text = "Needs Android 11 or newer"; adbState.setTextColor(C.warn)
                adbHelp.text = "Use Shizuku or root below instead."
            }
            Adb.connected() -> {
                adbState.text = "Connected"; adbState.setTextColor(C.good)
                adbHelp.text = "Paired with Wireless debugging. Everything works without Shizuku or root."
                adbButtons.addView(ui.row(
                    ui.button("Test", Ui.Kind.Secondary) { show("Testing…") { Adb.exec(a, "id; getprop ro.build.version.release") } },
                    ui.button("Forget", Ui.Kind.Danger) {
                        a.dialog("Forget the pairing?", "Nightstrap loses its access until you pair again. You can also remove it from Wireless debugging's paired devices.")
                            .setPositiveButton("Forget") { _, _ -> Adb.forget(a); a.refreshAll() }
                            .setNegativeButton("Cancel", null).show()
                    },
                ))
            }
            Adb.paired(a) -> {
                adbState.text = "Paired, not connected"; adbState.setTextColor(C.warn)
                adbHelp.text = "Switch Wireless debugging on (it turns off after a reboot or a new Wi-Fi). Nightstrap reconnects by itself."
                adbButtons.addView(ui.row(
                    ui.button("Reconnect", Ui.Kind.Primary) { reconnect() },
                    ui.button("Developer options", Ui.Kind.Secondary) { PairingService.openDeveloperOptions(a) },
                ))
                adbButtons.addView(ui.row(ui.button("Pair again", Ui.Kind.Ghost) { startPairing() }, topGap = 4))
            }
            else -> {
                adbState.text = "Not set up yet"; adbState.setTextColor(C.warn)
                adbHelp.text = "1. Developer options on (Settings → About phone → tap Build number 7 times).\n" +
                    "2. Developer options → Wireless debugging → on.\n" +
                    "3. Tap Pair here, then \"Pair device with pairing code\" there, and type the code into Nightstrap's notification."
                adbButtons.addView(ui.row(
                    ui.button("Pair", Ui.Kind.Primary) { startPairing() },
                    ui.button("Type code here", Ui.Kind.Secondary) { codeDialog() },
                ))
            }
        }
    }

    private fun startPairing() {
        a.requestNotifications()
        runCatching { PairingService.start(a) }
        PairingService.openDeveloperOptions(a)
        a.toast("Open \"Pair device with pairing code\", then use the notification")
    }

    private fun reconnect() {
        adbState.text = "Connecting…"
        a.background({ Adb.connect(a, 7000) }) { r ->
            a.toast(if (r.getOrDefault(false)) "Connected" else "Not connected. Is Wireless debugging on, and are you on Wi-Fi?")
            a.refreshAll()
        }
    }

    /** For split screen, or when the notification isn't an option: code (and port) typed in here. */
    private fun codeDialog() {
        val box = ui.vbox(20, 8)
        val code = ui.input("6-digit pairing code", type = android.text.InputType.TYPE_CLASS_NUMBER)
        val port = ui.input("Port (after the IP, e.g. 37123)", type = android.text.InputType.TYPE_CLASS_NUMBER).apply {
            if (PairingService.port > 0) setText(PairingService.port.toString())
        }
        val hint = ui.caption("Both are in the \"Pair device with pairing code\" dialog. Keep it open, e.g. in split screen.").apply {
            setPadding(0, ui.dp(8), 0, 0)
        }
        box.addView(code); box.addView(ui.space(8)); box.addView(port); box.addView(hint)
        val d = a.dialog("Pair with a code", view = box).setPositiveButton("Pair", null).setNegativeButton("Cancel", null).create()
        d.setOnShowListener {
            d.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val c = code.text.toString().trim()
                val p = port.text.toString().trim().toIntOrNull()
                if (c.length < 6) { hint.text = "The code has 6 digits."; hint.setTextColor(C.bad); return@setOnClickListener }
                hint.text = "Pairing…"; hint.setTextColor(C.text3)
                a.background({ PairingService.pairNow(a, p, c) }) { r ->
                    val err = r.getOrElse { it.message }
                    if (err == null) { d.dismiss(); a.toast("Paired"); a.refreshAll() }
                    else { hint.text = err; hint.setTextColor(C.bad) }
                }
            }
        }
        d.show()
    }

    override fun refresh() {
        if (!::robloxLine.isInitialized) return
        renderAdb()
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
            Method.AUTO -> "Auto picks whatever is connected: Shizuku, then built-in, then root. Right now: ${resolved.label}."
            Method.ADB -> "Always the built-in Wireless debugging connection." + if (!Adb.connected()) " It isn't connected yet." else ""
            Method.SHIZUKU -> "Always Shizuku." + if (!granted) " It isn't connected yet, so Apply will fail until it is." else ""
            Method.ROOT -> "Always root (su)." + if (!a.prefs.rootOk) " Root hasn't passed the check yet." else ""
            Method.MANUAL -> "Apply saves the file and gives you an adb command to run from a computer."
        }
    }

    private fun runCheckup() {
        checkBox.removeAllViews()
        checkBox.addView(ui.caption("Checking…").apply { setPadding(0, ui.dp(8), 0, 0) })
        a.background({ Checkup.run(a, a.prefs, a.store) }) { r ->
            checkBox.removeAllViews()
            val items = r.getOrElse {
                checkBox.addView(ui.text("Checkup failed: ${it.message}", 13f, C.bad))
                return@background
            }
            val problems = items.count { it.ok == false }
            checkBox.addView(ui.text(
                if (problems == 0) "All good" else "$problems thing${if (problems == 1) "" else "s"} to fix",
                15f, if (problems == 0) C.good else C.warn, bold = true,
            ).apply { setPadding(0, ui.dp(10), 0, ui.dp(4)) })
            for (item in items) {
                val (mark, color) = when (item.ok) {
                    true -> "✓" to C.good
                    false -> "✗" to C.bad
                    null -> "•" to C.text3
                }
                val row = ui.hbox().apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) }
                row.addView(ui.text(mark, 16f, color, bold = true), android.widget.LinearLayout.LayoutParams(ui.dp(24), WRAP))
                val t = ui.vbox()
                t.addView(ui.text(item.title, 14.5f, C.text, bold = true))
                t.addView(ui.caption(item.detail).apply { setPadding(0, ui.dp(2), ui.dp(8), 0) })
                row.addView(t, android.widget.LinearLayout.LayoutParams(0, WRAP, 1f))
                item.fix?.let { f -> row.addView(ui.button("Fix", Ui.Kind.Ghost) { fix(f) }) }
                checkBox.addView(row)
            }
        }
    }

    private fun fix(f: Checkup.Fix) {
        when (f) {
            Checkup.Fix.INSTALL_ROBLOX -> openStore(Roblox.PKG)
            Checkup.Fix.SETUP_SHIZUKU -> if (Adb.supported()) startPairing() else shizukuAction()
            Checkup.Fix.REAPPLY -> a.applyFlags(restart = false)
            Checkup.Fix.OVERLAY_PERMISSION -> a.requestOverlayPermission()
            Checkup.Fix.NOTIFICATIONS -> a.requestNotifications()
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
            output.text = "Needs access. Pair Wireless debugging above."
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
