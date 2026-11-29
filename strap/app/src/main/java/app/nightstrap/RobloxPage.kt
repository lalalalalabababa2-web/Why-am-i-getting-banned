package app.nightstrap

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

/**
 * Everything about the Roblox app and the phone it runs on: the app itself and its own in-game
 * settings, graphics and display, performance, network and screen, Android's per-app rules, and
 * what's going on (device, heat, crashes, log). The phone's state comes from one shell read
 * ([Perf.snapshot]) per refresh; cards are swapped only once the answer is in, so nothing jumps.
 */
class RobloxPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }
    private val remembered = Perf.Remembered(a)

    private lateinit var statusLine: TextView
    private lateinit var usageBox: LinearLayout
    private lateinit var permBox: LinearLayout
    private lateinit var batteryBox: LinearLayout
    private lateinit var gfxBox: LinearLayout
    private lateinit var gsBox: LinearLayout
    private lateinit var deviceBox: LinearLayout
    private lateinit var speedOut: TextView
    private lateinit var cleanOut: TextView
    private lateinit var memOut: TextView
    private lateinit var thermalOut: TextView
    private lateinit var crashOut: TextView
    private lateinit var logOut: TextView

    /** Cards drawn from the snapshot: their box, and how to fill it. */
    private val snapCards = ArrayList<Pair<LinearLayout, (LinearLayout, Method, Perf.Snapshot) -> Unit>>()
    private var device: Perf.DeviceInfo? = null

    // In-game settings: the file, its text being edited, and the text as last read or saved.
    private var gsPath: String? = null
    private var gsXml: String? = null
    private var gsSaved: String? = null
    private var gsMissing: String? = null

    /** Bumped on each refresh, so answers from an older one are dropped. */
    private var gen = 0

    init {
        build()
    }

    private fun needsShell(): Method? {
        val m = a.method()
        if (m == Method.MANUAL) {
            a.toast("Needs access: pair Wireless debugging on the Setup tab")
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

    private fun section(name: String) {
        list.addView(ui.text(name.uppercase(), 12f, C.text3, bold = true).apply {
            letterSpacing = 0.08f
            setPadding(ui.dp(6), ui.dp(18), 0, ui.dp(2))
        })
    }

    private fun snapCard(
        title: String, subtitle: String?, icon: Int, info: String? = null,
        render: (LinearLayout, Method, Perf.Snapshot) -> Unit,
    ) {
        val c = ui.card(list, title, subtitle, icon = icon, info = info)
        val box = ui.vbox()
        c.addView(box)
        snapCards += box to render
    }

    private fun <T : View> pad(v: T, top: Int = 8): T = v.apply { setPadding(0, ui.dp(top), 0, 0) }

    private fun rootOnly(box: LinearLayout, what: String) {
        box.addView(ui.listRow(what, "Needs root (Magisk or KernelSU): Android doesn't let ADB or Shizuku do this.", ui.badge("root", C.text3)))
    }

    private fun build() {
        list.removeAllViews()
        snapCards.clear()

        // ================= Roblox
        section("Roblox")
        val sc = ui.card(list, "Roblox app", icon = R.drawable.ic_tab_roblox)
        statusLine = pad(ui.body(""), 4)
        sc.addView(statusLine)
        sc.addView(ui.row(
            ui.button("Open", Ui.Kind.Primary) { if (!Roblox.launch(a)) a.toast("Roblox isn't installed") },
            ui.button("Force stop", Ui.Kind.Secondary) { act(null, "") { m -> Writer.forceStop(m) } },
            ui.button("App info", Ui.Kind.Secondary) {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${Roblox.PKG}")))
            },
        ))
        // These open Android's own pages for Roblox: no access needed.
        sc.addView(ui.row(
            ui.button("Update", Ui.Kind.Ghost) {
                runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Roblox.PKG}"))) }
                    .onFailure { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${Roblox.PKG}"))) }
            },
            ui.button("Language", Ui.Kind.Ghost) {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    runCatching { a.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:${Roblox.PKG}"))) }
                        .onFailure { a.toast("This phone has no per-app language page") }
                } else a.toast("Per-app language needs Android 13")
            },
            ui.button("Notifications", Ui.Kind.Ghost) {
                a.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, Roblox.PKG))
            },
            topGap = 4,
        ))

        val gc = ui.card(
            list, "In-game settings", "Roblox's own settings file", icon = R.drawable.ic_list,
            info = "The file Roblox's Settings menu saves to (GlobalBasicSettings): graphics quality, frame rate cap, volume, camera sensitivity and every other value in it, edited directly. Saving closes Roblox first, because Roblox writes the file back from memory, and keeps a copy of the old one.",
        )
        gsBox = ui.vbox()
        gc.addView(gsBox)
        renderGameSettings()

        val oc = ui.card(list, "Open in Roblox", "Items, bundles, communities", icon = R.drawable.ic_join)
        val target = ui.input("ID or roblox.com link", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        oc.addView(ui.space(10))
        oc.addView(target)
        fun openIn(kind: String) {
            val t = target.text.toString().trim()
            val uri = when {
                t.contains("roblox.com") || t.startsWith("roblox://") -> Uri.parse(if ("://" in t) t else "https://$t")
                t.toLongOrNull() != null -> Uri.parse("https://www.roblox.com/$kind/$t")
                else -> { a.toast("Paste an ID or a roblox.com link"); return }
            }
            if (!Roblox.open(a, uri)) a.toast("Roblox didn't take that link")
        }
        oc.addView(ui.row(
            ui.button("Item", Ui.Kind.Secondary) { openIn("catalog") },
            ui.button("Bundle", Ui.Kind.Secondary) { openIn("bundles") },
            ui.button("Community", Ui.Kind.Secondary) { openIn("communities") },
        ))

        val cc = ui.card(
            list, "Speed up the app", "Faster menus and loading", icon = R.drawable.ic_bolt,
            info = "Compiles Roblox's Java and Kotlin code ahead of time in full (\"speed\"), so its menus, chat and loading screens start faster. The game engine is native code and runs the same. Takes a minute or two; Android may slim it back down later.",
        )
        speedOut = ui.output().apply { visibility = View.GONE }
        cc.addView(ui.row(
            ui.button("Compile", Ui.Kind.Primary) { act(speedOut, "Compiling… this takes a while") { m -> RobloxControl.compileSpeed(m) } },
            ui.button("Status", Ui.Kind.Secondary) { act(speedOut, "Asking ART…") { m -> RobloxControl.compileStatus(m) } },
            ui.button("Reset", Ui.Kind.Secondary) { act(speedOut, "Resetting…") { m -> RobloxControl.compileReset(m) } },
        ))
        cc.addView(ui.space(8))
        cc.addView(speedOut)

        val kc = ui.card(list, "Clean up", icon = R.drawable.ic_trash)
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

        // ================= Graphics and display
        section("Graphics and display")
        val dc = ui.card(
            list, "Graphics driver", "Which GPU driver Roblox uses", icon = R.drawable.ic_palette,
            info = "Android's Graphics Driver Preferences, for Roblox only. \"Game driver\" uses the phone's updatable GPU driver where it has one; \"System\" forces the built-in one. ANGLE runs Roblox's OpenGL on top of Vulkan, which can fix glitches with OpenGL on some GPUs. Roblox restarts to pick these up.",
        )
        gfxBox = ui.vbox()
        dc.addView(gfxBox)

        snapCard(
            "Display", "Resolution, zoom, refresh rate", R.drawable.ic_layers,
            info = "Render resolution shrinks the screen's size and density together, so Roblox keeps its layout and just draws fewer pixels: often the biggest FPS gain there is, on any game. Zoom changes how big everything looks. These apply to the whole phone and stay until you reset them; a reboot keeps them too.",
        ) { box, _, s -> renderDisplay(box, s) }

        snapCard(
            "Colour", "Vibrance and colour correction", R.drawable.ic_eye,
            info = "Vibrance boosts colour saturation for the whole screen, like digital vibrance on a PC. It resets when the phone restarts. Colour correction is Android's accessibility setting for colour blindness.",
        ) { box, _, s -> renderColour(box, s) }

        snapCard(
            "Rendering", "Animations, anti-aliasing, composition", R.drawable.ic_code,
            info = "Animations off makes switching in and out of Roblox instant. 4x MSAA is Developer options' \"Force 4x MSAA\": smoother edges in OpenGL apps, costs GPU; Roblox picks it up when it starts. Hardware overlays off forces the GPU to compose the screen, which can fix flicker but usually costs a little battery.",
        ) { box, _, s -> renderRendering(box, s) }

        // ================= Performance
        section("Performance")
        snapCard(
            "Power and heat", "Battery saver, clocks, thermal status", R.drawable.ic_battery,
            info = "Battery saver lowers clocks and frame rates. Fixed performance mode (Android 12+, few phones) holds the CPU and GPU at a level they can keep, so FPS doesn't drop once the phone warms up. Hiding heat makes apps think the phone is cool, so they don't lower their own quality; the kernel still throttles to protect the hardware. The background freezer (Android 11+) freezes apps you switch away from, which is why Roblox drops you from the server when you check another app.",
        ) { box, _, s -> renderPower(box, s) }

        snapCard(
            "Process and memory", "RAM, priority, CPU", R.drawable.ic_leaf,
            info = "Free RAM closes background apps and shows what it gained. With root, Boost puts every Roblox thread at the top CPU priority and makes it the last thing Android kills; the CPU governor picks how the kernel scales clocks (\"performance\" holds them high).",
        ) { box, m, s -> renderMemory(box, m, s) }
        memOut = ui.output().apply { visibility = View.GONE }

        // ================= Network and screen
        section("Network and screen")
        snapCard(
            "Network", "DNS, scans, Wi-Fi", R.drawable.ic_wifi,
            info = "Private DNS encrypts lookups; it doesn't change your ping to a game server, but a fast resolver makes joining quicker. Background scanning is Android looking for Wi-Fi and Bluetooth for location even when they're off; each scan can spike your ping. Low-latency Wi-Fi turns the radio's power saving off.",
        ) { box, _, s -> renderNetwork(box, s) }

        snapCard("Notifications and screen", "Pop-ups, timeout, brightness, rotation", R.drawable.ic_phone) { box, _, s -> renderScreen(box, s) }

        // ================= App rules
        section("Android's rules for Roblox")
        val pc = ui.card(list, "Permissions", "What Roblox may use", icon = R.drawable.ic_shield, info = "The same switches as in Android's settings. Roblox asks again when it needs one you turned off.")
        permBox = ui.vbox()
        pc.addView(permBox)

        val bc = ui.card(list, "Battery and background", icon = R.drawable.ic_battery)
        batteryBox = ui.vbox()
        bc.addView(batteryBox)

        val uc = ui.card(list, "Screen time, storage and data", "From Android's own records", icon = R.drawable.ic_chart)
        usageBox = ui.vbox()
        uc.addView(usageBox)

        // ================= What's going on
        section("What's going on")
        val ic = ui.card(list, "Device", "This phone's hardware", icon = R.drawable.ic_info)
        deviceBox = ui.vbox()
        ic.addView(deviceBox)

        val tc = ui.card(list, "Temperatures", "Sensors and kernel zones", icon = R.drawable.ic_timer)
        thermalOut = ui.output().apply { visibility = View.GONE }
        tc.addView(ui.row(
            ui.button("Read now", Ui.Kind.Secondary) { act(thermalOut, "Reading…") { m -> Perf.thermal(m) } },
            ui.button("Copy", Ui.Kind.Ghost) { copyOut("Temperatures", thermalOut) },
        ))
        tc.addView(ui.space(8))
        tc.addView(thermalOut)

        val crc = ui.card(
            list, "Crashes", "Why Roblox closed", icon = R.drawable.ic_shield,
            info = "Android's own records: crashes, freezes (ANR) and kills, with the reason Android gives (low memory, background limits, too much CPU), and the crash traces. Turn on \"Rejoin after a crash\" on the Overlay tab to get back into the same server by itself.",
        )
        crashOut = ui.output().apply { visibility = View.GONE; maxLines = 120 }
        crc.addView(ui.row(
            ui.button("Check", Ui.Kind.Secondary) { act(crashOut, "Reading the system log…") { m -> Perf.crashes(m) } },
            ui.button("Rejoin last", Ui.Kind.Secondary) { rejoinLast() },
            ui.button("Copy", Ui.Kind.Ghost) { copyOut("Roblox crashes", crashOut) },
        ))
        crc.addView(ui.space(8))
        crc.addView(crashOut)

        val lc = ui.card(list, "Roblox's log", "Its own lines, live", icon = R.drawable.ic_code)
        logOut = ui.output().apply { visibility = View.GONE; maxLines = 400 }
        lc.addView(ui.row(
            ui.button("Show log", Ui.Kind.Secondary) { act(logOut, "Reading…") { m -> RobloxControl.log(m) } },
            ui.button("Copy", Ui.Kind.Ghost) { copyOut("Roblox log", logOut) },
        ))
        lc.addView(ui.space(8))
        lc.addView(logOut)
    }

    private fun copyOut(label: String, out: TextView) {
        if (out.visibility == View.VISIBLE) a.copy(label, out.text.toString()) else a.toast("Run it first")
    }

    private fun rejoinLast() {
        val r = Recents(a).all().firstOrNull()
        when {
            r == null -> a.toast("No game joined yet")
            !Roblox.open(a, Roblox.placeUri(r.placeId, r.jobId)) -> a.toast("Roblox isn't installed")
            else -> a.toast("Rejoining ${r.name.ifBlank { "place ${r.placeId}" }}")
        }
    }

    override fun refresh() {
        if (!::statusLine.isInitialized) return
        gen++
        val g = gen
        val pi = RobloxControl.info(a)
        val m = a.method()
        if (pi == null) {
            statusLine.text = "Roblox isn't installed."
            statusLine.setTextColor(C.bad)
        } else {
            val updated = DateUtils.getRelativeTimeSpanString(pi.lastUpdateTime, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS)
            statusLine.text = "Version ${pi.versionName}, updated $updated."
            statusLine.setTextColor(C.text2)
            if (m != Method.MANUAL) a.background({ RobloxControl.pid(m) }) { r ->
                if (g != gen) return@background
                val pid = r.getOrNull()
                statusLine.text = "Version ${pi.versionName}, updated $updated. " + if (pid != null) "Running (pid $pid)." else "Not running."
            }
        }
        renderUsage()
        renderPermissions()
        renderBattery()
        renderGraphics()
        renderDevice()

        if (m == Method.MANUAL) {
            for ((box, _) in snapCards) {
                box.removeAllViews()
                box.addView(pad(ui.caption("Needs access: pair Wireless debugging on the Setup tab.")))
            }
            return
        }
        for ((box, _) in snapCards) if (box.childCount == 0) box.addView(pad(ui.caption("Reading…")))
        a.background({ Perf.snapshot(m) }) { r ->
            if (g != gen) return@background
            showSnapshot(m, r.getOrNull(), r.exceptionOrNull()?.message)
        }
    }

    internal fun showSnapshot(m: Method, s: Perf.Snapshot?, error: String? = null) {
        for ((box, render) in snapCards) {
            box.removeAllViews()
            if (s == null) box.addView(pad(ui.caption("Couldn't read the phone's settings: ${error ?: "no answer from the shell"}")))
            else runCatching { render(box, m, s) }.onFailure { box.addView(pad(ui.caption("Couldn't show this: ${it.message}"))) }
        }
    }

    // ---- snapshot cards

    private fun renderDisplay(box: LinearLayout, s: Perf.Snapshot) {
        val phys = s.physicalSize
        val cur = s.overrideSize ?: phys
        if (cur != null) {
            val dpi = s.overrideDensity ?: s.physicalDensity
            box.addView(ui.listRow(
                "Screen ${cur.width} × ${cur.height}",
                listOfNotNull(dpi?.let { "$it dpi" }, if (s.scale != 100 && phys != null) "physical ${phys.width} × ${phys.height}" else null).joinToString(" · "),
            ))
        }
        box.addView(ui.label("Render resolution", "Fewer pixels for every app, same layout"))
        val scales = listOf(100, 90, 80, 70, 60, 50)
        box.addView(ui.segmented(scales.map { if (it == 100) "Full" else "$it%" }, scales.indexOf(s.scale)) { i ->
            act(null, "") { mm -> Perf.setScale(mm, s, scales[i]) }
        })
        box.addView(ui.label("Zoom", "Below 100% fits more on screen"))
        val zooms = listOf(70, 80, 90, 100, 115)
        box.addView(ui.segmented(zooms.map { if (it == 100) "Normal" else "$it%" }, zooms.indexOfFirst { abs(it - s.zoom) <= 3 }) { i ->
            act(null, "") { mm -> Perf.setZoom(mm, s, zooms[i]) }
        })
        val rates = Perf.refreshRates(a)
        if (rates.size > 1) {
            box.addView(ui.label("Refresh rate", "Pin one, or let Android choose"))
            val opts = listOf<Int?>(null) + rates
            box.addView(ui.segmented(opts.map { it?.let { hz -> "$hz Hz" } ?: "Auto" }, opts.indexOf(Perf.pinnedRate(s))) { i ->
                act(null, "") { mm -> Perf.setRefreshRate(mm, opts[i]) }
            })
        }
        box.addView(ui.toggle("Show refresh rate", "Android's own counter in the corner", remembered["refreshOverlay"] == "true") { on ->
            act(null, "") { mm -> Perf.setRefreshOverlay(mm, a, on) }
        })
    }

    private fun renderColour(box: LinearLayout, s: Perf.Snapshot) {
        box.addView(ui.label("Vibrance", "Colour saturation for the whole screen"))
        val levels = listOf(1.0f, 1.2f, 1.4f, 1.6f, 1.8f, 2.0f)
        val cur = remembered["vibrance"]?.toFloatOrNull() ?: 1f
        box.addView(ui.segmented(levels.map { if (it == 1f) "Normal" else "%.1f×".format(it) }, levels.indexOfFirst { abs(it - cur) < 0.05f }) { i ->
            act(null, "") { mm -> Perf.setVibrance(mm, a, levels[i]) }
        })
        box.addView(ui.label("Colour correction", "For colour blindness, or grayscale"))
        box.addView(ui.segmented(Perf.COLOR_MODES.map { it.first }, Perf.COLOR_MODES.indexOfFirst { it.second == s.daltonizer }) { i ->
            act(null, "") { mm -> Perf.setColorCorrection(mm, Perf.COLOR_MODES[i].second) }
        })
    }

    private fun renderRendering(box: LinearLayout, s: Perf.Snapshot) {
        box.addView(ui.toggle("Animations off", "Window, transition and animator scales to 0", s.animationsOff) { on ->
            act(null, "") { mm -> Perf.setAnimations(mm, if (on) 0f else 1f) }
        })
        box.addView(ui.toggle("Force 4x MSAA", "Smoother edges in OpenGL, costs GPU", s.msaa) { on ->
            act(null, "") { mm -> Perf.setMsaa(mm, on) }
        })
        box.addView(ui.toggle("Hardware overlays off", "GPU composes the screen; can fix flicker", remembered["hwOverlaysOff"] == "true") { on ->
            act(null, "") { mm -> Perf.setHwOverlaysOff(mm, a, on) }
        })
    }

    private fun renderPower(box: LinearLayout, s: Perf.Snapshot) {
        box.addView(ui.toggle("Battery saver", "Lower clocks and frame rates", s.batterySaver) { on ->
            act(null, "") { mm -> Perf.setBatterySaver(mm, on) }
        })
        box.addView(ui.toggle("Fixed performance mode", "Steady clocks, no heat drop-off (few phones)", remembered["fixedPerf"] == "true") { on ->
            act(null, "") { mm -> Perf.setFixedPerformance(mm, a, on) }
        })
        box.addView(ui.toggle("Hide heat from apps", "Roblox won't lower quality for heat", s.thermalOverride) { on ->
            act(null, "") { mm -> Perf.setHideHeat(mm, on) }
        })
        box.addView(ui.toggle("Freeze apps in the background", "Off keeps Roblox connected while you switch apps. After a reboot.", s.freezer) { on ->
            act(null, "") { mm -> Perf.setFreezer(mm, on) }
        })
    }

    private fun renderMemory(box: LinearLayout, m: Method, s: Perf.Snapshot) {
        val root = s.root || Writer.privileged(m)
        box.addView(ui.row(
            ui.button("Free RAM", Ui.Kind.Primary) { act(memOut, "Closing background apps…") { mm -> Perf.freeRam(mm) } },
            *(if (root) arrayOf(
                ui.button("Boost Roblox", Ui.Kind.Secondary) { act(memOut, "Boosting…") { mm -> Perf.boost(mm) } },
                ui.button("Drop caches", Ui.Kind.Secondary) { act(memOut, "Dropping…") { mm -> Perf.dropCaches(mm) } },
            ) else emptyArray()),
        ))
        if (root) {
            val govs = s.governors
            if (govs.isNotEmpty()) {
                box.addView(ui.label("CPU governor", "How the kernel scales clocks"))
                box.addView(ui.choiceChips(govs, s.governor?.let { govs.indexOf(it) } ?: -1) { i -> act(memOut, "Setting…") { mm -> Perf.setGovernor(mm, govs[i]) } })
            }
        } else {
            rootOnly(box, "Priority boost, kernel caches, CPU governor")
        }
        (memOut.parent as? LinearLayout)?.removeView(memOut)
        box.addView(ui.space(8))
        box.addView(memOut)
    }

    private fun renderNetwork(box: LinearLayout, s: Perf.Snapshot) {
        box.addView(ui.label("Private DNS", s["global.private_dns_specifier"]?.takeIf { s["global.private_dns_mode"] == "hostname" }))
        box.addView(ui.segmented(Perf.DNS_OPTIONS.map { it.first }, Perf.dnsIndex(s)) { i ->
            act(null, "") { mm -> Perf.setPrivateDns(mm, i) }
        })
        box.addView(ui.toggle("Background scanning", "Wi-Fi and Bluetooth scans for location", s.wifiScans || s.bleScans) { on ->
            act(null, "") { mm -> Perf.setBackgroundScans(mm, on) }
        })
        box.addView(ui.toggle("Low-latency Wi-Fi", "Radio power saving off. May need root.", remembered["wifiLowLatency"] == "true") { on ->
            act(null, "") { mm -> Perf.setWifiLowLatency(mm, a, on) }
        })
    }

    private fun renderScreen(box: LinearLayout, s: Perf.Snapshot) {
        box.addView(ui.toggle("Pop-up notifications", "Banners that slide over the game", s.headsUp) { on ->
            act(null, "") { mm -> Perf.setHeadsUp(mm, on) }
        })
        box.addView(ui.toggle("Auto-rotate", "Off locks the screen's rotation", s.get("system.accelerometer_rotation") == "1") { on ->
            act(null, "") { mm -> Perf.setAutoRotation(mm, on) }
        })
        box.addView(ui.label("Screen timeout"))
        val t = s.int("system.screen_off_timeout")
        box.addView(ui.segmented(Perf.TIMEOUTS.map { it.first }, Perf.TIMEOUTS.indexOfFirst { it.second == t }) { i ->
            act(null, "") { mm -> Perf.setScreenTimeout(mm, Perf.TIMEOUTS[i].second) }
        })
        val auto = s.int("system.screen_brightness_mode") == 1
        box.addView(ui.toggle("Auto brightness", null, auto) { on -> act(null, "") { mm -> Perf.setAutoBrightness(mm, on) } })
        box.addView(ui.label("Brightness", if (auto) "Moving it turns auto brightness off" else null))
        val bar = ui.slider(255, (s.int("system.screen_brightness") ?: 128).coerceIn(0, 255)) {}
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                act(null, "") { mm -> Perf.setBrightness(mm, sb.progress) }
            }
        })
        box.addView(bar)
    }

    // ---- in-game settings

    private fun renderGameSettings() {
        gsBox.removeAllViews()
        val xml = gsXml
        val path = gsPath
        if (xml == null || path == null) {
            gsBox.addView(pad(ui.body(gsMissing ?: "Graphics quality, frame rate cap, volume, camera sensitivity and the rest, straight from Roblox's settings file.")))
            gsBox.addView(ui.row(ui.button(if (gsMissing != null) "Look again" else "Load", Ui.Kind.Primary) { loadGameSettings() }))
            return
        }
        val props = GameSettings.parse(xml)
        val byName = props.associateBy { it.name }
        gsBox.addView(pad(ui.caption(path), 6))
        fun same(x: String, y: String) = x == y || (x.toDoubleOrNull() != null && x.toDoubleOrNull() == y.toDoubleOrNull())
        for (k in GameSettings.KNOWN) {
            val p = byName[k.name] ?: continue
            val opts = k.options.toMutableList()
            var idx = opts.indexOfFirst { same(it.second, p.value) }
            if (idx < 0) {
                opts.add(0, "Current: ${p.value}" to p.value)
                idx = 0
            }
            gsBox.addView(ui.label(k.label))
            val pick: (Int) -> Unit = { i -> editGame(p, opts[i].second) }
            gsBox.addView(if (opts.size > 6) ui.choiceChips(opts.map { it.first }, idx, pick) else ui.segmented(opts.map { it.first }, idx, pick))
        }
        gsBox.addView(ui.listRow("All settings", "${props.size} values in the file", ui.text("Edit", 14f, C.accent, bold = true), onClick = { allGameSettings() }))
        val dirty = xml != gsSaved
        gsBox.addView(ui.row(
            ui.button(if (dirty) "Save and play" else "Play", Ui.Kind.Primary) { saveGameSettings() },
            ui.button("Reload", Ui.Kind.Secondary) { loadGameSettings() },
            ui.button("Undo save", Ui.Kind.Ghost) {
                act(null, "") { m -> GameSettings.restoreBackup(m, path).also { if (it.ok) a.runOnUiThread { loadGameSettings() } } }
            },
        ))
        if (dirty) gsBox.addView(pad(ui.caption("Not saved yet. Saving closes Roblox first.").apply { setTextColor(C.warn) }, 6))
    }

    private fun loadGameSettings() {
        val m = needsShell() ?: return
        gsBox.removeAllViews()
        gsBox.addView(pad(ui.caption("Looking in Roblox's folders…")))
        a.background({
            val p = GameSettings.locate(m)
            p to p?.let { GameSettings.read(m, it) }
        }) { r ->
            val (p, xml) = r.getOrNull() ?: (null to null)
            if (p != null && xml != null) {
                showGameSettings(p, xml)
                return@background
            }
            gsPath = null; gsXml = null; gsSaved = null
            gsMissing = when {
                p != null -> "Found $p but couldn't read it."
                !Writer.privileged(m) -> "Not in a folder the shell can read. On most phones Roblox keeps this file in its private folder, which needs root (Magisk or KernelSU). Flags and the controls below work without it."
                else -> "Roblox hasn't saved one yet. Open Roblox, change any setting in its menu, close it, then look again."
            }
            renderGameSettings()
        }
    }

    internal fun showGameSettings(path: String, xml: String) {
        gsPath = path; gsXml = xml; gsSaved = xml; gsMissing = null
        renderGameSettings()
    }

    private fun editGame(p: GameSettings.Prop, value: String) {
        val xml = gsXml ?: return
        if (!GameSettings.valid(p.type, value)) {
            a.toast("${p.name} needs ${if (p.type == "bool") "true or false" else "a number"}")
            return
        }
        gsXml = GameSettings.set(xml, p.name, value)
        renderGameSettings()
    }

    private fun allGameSettings() {
        val props = GameSettings.parse(gsXml ?: return)
        a.dialog("All settings").setItems(props.map { "${it.name} = ${it.value}" }.toTypedArray()) { _, i ->
            val p = props[i]
            if (p.type == "bool") {
                a.dialog(p.name).setItems(arrayOf("true", "false")) { _, j -> editGame(p, if (j == 0) "true" else "false") }.show()
            } else {
                val input = ui.input(p.type, type = if (p.type == "string") InputType.TYPE_CLASS_TEXT
                else InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply { setText(p.value) }
                val wrap = ui.vbox(20, 8).apply { addView(input) }
                a.dialog(p.name, view = wrap).setPositiveButton("Set") { _, _ -> editGame(p, input.text.toString().trim()) }
                    .setNegativeButton("Cancel", null).show()
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun saveGameSettings() {
        val xml = gsXml ?: return
        val path = gsPath ?: return
        if (xml == gsSaved) {
            if (!Roblox.launch(a)) a.toast("Roblox isn't installed")
            return
        }
        val m = needsShell() ?: return
        a.background({ GameSettings.save(m, path, xml) }) { r ->
            val e = r.getOrElse { Exec.fail(it.message ?: "failed") }
            if (e.ok) {
                gsSaved = xml
                renderGameSettings()
                Roblox.launch(a)
            }
            a.toast(e.text.lines().firstOrNull()?.ifBlank { null } ?: if (e.ok) "Saved" else "Couldn't save")
        }
    }

    // ---- the rest

    private fun renderUsage() {
        if (!RobloxControl.usageAllowed(a)) {
            usageBox.removeAllViews()
            usageBox.addView(pad(ui.body("Needs usage access. Nightstrap can turn it on for itself."), 6))
            usageBox.addView(ui.row(
                ui.button("Allow", Ui.Kind.Primary) { act(null, "") { m -> RobloxControl.allowUsage(m, a) } },
                ui.button("Open settings", Ui.Kind.Secondary) { a.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
            ))
            return
        }
        val g = gen
        a.background({ Triple(RobloxControl.screenMinutes(a), RobloxControl.storage(a), Perf.dataUsage(a)) }) { r ->
            if (g != gen) return@background
            usageBox.removeAllViews()
            val (minutes, storage, data) = r.getOrNull() ?: Triple(null, null, null)
            fun f(b: Long) = Formatter.formatShortFileSize(a, b)
            if (minutes != null) {
                fun hm(m: Int) = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
                usageBox.addView(ui.text("Today ${hm(minutes.last())} · this week ${hm(minutes.sum())}", 15f, C.text, bold = true).apply {
                    setPadding(0, ui.dp(8), 0, ui.dp(4))
                })
                usageBox.addView(PlayChart(a, minutes), LinearLayout.LayoutParams(MATCH, WRAP))
            }
            if (storage != null) {
                usageBox.addView(ui.listRow(
                    "Storage ${f(storage.app + storage.data + storage.cache)}",
                    "App ${f(storage.app)} · data ${f(storage.data)} · cache ${f(storage.cache)}",
                ))
            }
            if (data != null) {
                usageBox.addView(ui.listRow("Data this week ${f(data.first + data.second)}", "Wi-Fi ${f(data.first)} · mobile ${f(data.second)}"))
            }
        }
    }

    private fun renderPermissions() {
        permBox.removeAllViews()
        val perms = RobloxControl.permissions(a)
        if (perms.isEmpty()) {
            permBox.addView(pad(ui.body("Roblox isn't installed, or asks for none of these."), 6))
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
        val unrestricted = RobloxControl.batteryUnrestricted(a)
        fun batteryToggle() = ui.toggle("Unrestricted battery", "Not cut off in the background", unrestricted) { on ->
            act(null, "") { m -> RobloxControl.setBatteryUnrestricted(m, on) }
        }
        val m = a.method()
        if (m == Method.MANUAL) {
            batteryBox.removeAllViews()
            batteryBox.addView(batteryToggle())
            batteryBox.addView(pad(ui.caption("Background running and standby bucket need access (Setup tab)."), 6))
            return
        }
        val g = gen
        a.background({ Triple(RobloxSystem.dataSaverExempt(m, a), RobloxControl.background(m), RobloxControl.bucket(m)) }) { r ->
            if (g != gen) return@background
            batteryBox.removeAllViews()
            batteryBox.addView(batteryToggle())
            val (dataSaver, bg, bucket) = r.getOrNull() ?: Triple(null, null, null)
            if (bg != null) batteryBox.addView(ui.toggle("Run in the background", "Off is Android's \"Restricted\"", bg) { on ->
                act(null, "") { mm -> RobloxControl.setBackground(mm, on) }
            })
            dataSaver?.let { ex ->
                batteryBox.addView(ui.toggle("Ignore Data Saver", "Roblox keeps its data with Data Saver on", ex) { on ->
                    act(null, "") { mm -> RobloxSystem.setDataSaverExempt(mm, a, on) }
                })
            }
            batteryBox.addView(ui.label("Standby bucket", "How often it may run in the background"))
            batteryBox.addView(ui.segmented(RobloxControl.BUCKETS.map { it.second }, RobloxControl.BUCKETS.indexOfFirst { it.first == bucket }) { i ->
                act(null, "") { mm -> RobloxControl.setBucket(mm, RobloxControl.BUCKETS[i].first) }
            })
        }
    }

    private fun renderGraphics() {
        val m = a.method()
        if (m == Method.MANUAL) {
            gfxBox.removeAllViews()
            gfxBox.addView(pad(ui.caption("Needs access (Setup tab).")))
            return
        }
        val g = gen
        a.background({ RobloxSystem.driver(m) to RobloxSystem.angle(m) }) { r ->
            if (g != gen) return@background
            gfxBox.removeAllViews()
            val (driver, angle) = r.getOrNull() ?: (0 to false)
            gfxBox.addView(ui.space(10))
            gfxBox.addView(ui.segmented(RobloxSystem.DRIVERS, driver) { i -> act(null, "") { mm -> RobloxSystem.setDriver(mm, i) } })
            gfxBox.addView(ui.toggle("ANGLE for OpenGL", "OpenGL on top of Vulkan", angle) { on -> act(null, "") { mm -> RobloxSystem.setAngle(mm, on) } })
        }
    }

    private fun renderDevice() {
        device?.let { showDevice(it); return }
        val m = a.method()
        if (m == Method.MANUAL) {
            deviceBox.removeAllViews()
            deviceBox.addView(pad(ui.caption("Needs access (Setup tab).")))
            return
        }
        a.background({ Perf.deviceInfo(m) }) { r ->
            r.getOrNull()?.takeIf { it.model.isNotBlank() }?.let { device = it; showDevice(it) }
        }
    }

    private fun showDevice(d: Perf.DeviceInfo) {
        deviceBox.removeAllViews()
        deviceBox.addView(ui.space(6))
        listOf(
            "Model" to d.model, "Android" to d.android, "Chip" to d.soc, "CPU cores" to d.cpuCores.toString(),
            "RAM" to d.ram, "GPU" to d.gpu, "Kernel" to d.kernel, "SELinux" to d.selinux,
        ).filter { it.second.isNotBlank() }.forEach { (k, v) ->
            val row = ui.hbox().apply { setPadding(0, ui.dp(5), 0, ui.dp(5)) }
            row.addView(ui.text(k, 14f, C.text3), LinearLayout.LayoutParams(ui.dp(92), WRAP))
            row.addView(ui.text(v, 14f, C.text), LinearLayout.LayoutParams(0, WRAP, 1f))
            deviceBox.addView(row)
        }
    }
}
