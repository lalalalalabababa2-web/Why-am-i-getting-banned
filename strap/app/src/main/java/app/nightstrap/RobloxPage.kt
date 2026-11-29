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

/**
 * The Roblox tab: status, graphics, display & resolution, system performance, process & memory,
 * network, screen, permissions, battery, compilation, cleanup, device info, thermal, crash log.
 */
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
    private lateinit var gfxBox: LinearLayout
    private lateinit var displayBox: LinearLayout
    private lateinit var perfBox: LinearLayout
    private lateinit var memBox: LinearLayout
    private lateinit var netBox: LinearLayout
    private lateinit var screenBox: LinearLayout
    private lateinit var deviceBox: LinearLayout
    private lateinit var thermalOut: TextView
    private lateinit var crashOut: TextView
    private var gen = 0

    init { build() }

    private fun needsShell(): Method? {
        val m = a.method()
        if (m == Method.MANUAL) {
            a.toast("Needs access: pair Wireless debugging on the Setup tab")
            return null
        }
        return m
    }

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

    @Suppress("LongMethod")
    private fun build() {
        list.removeAllViews()

        // ---- Roblox app
        val sc = ui.card(list, "Roblox app", icon = R.drawable.ic_tab_roblox)
        statusLine = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        sc.addView(statusLine)
        sc.addView(ui.row(
            ui.button("Open", Ui.Kind.Primary) { if (!Roblox.launch(a)) a.toast("Roblox isn't installed") },
            ui.button("Force stop", Ui.Kind.Secondary) { act(null, "") { m -> Writer.forceStop(m) } },
            ui.button("App info", Ui.Kind.Secondary) {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${Roblox.PKG}")))
            },
        ))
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

        // ---- Open in Roblox
        val oc = ui.card(list, "Open in Roblox", "Items, bundles, communities", icon = R.drawable.ic_join)
        val target = ui.input("ID or roblox.com link", type = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI)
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

        // ---- Graphics driver
        val gc = ui.card(
            list, "Graphics driver", "Which GPU driver Roblox uses", icon = R.drawable.ic_palette,
            info = "Android's Graphics Driver Preferences, for Roblox only. \"Game driver\" uses the phone's updatable GPU driver where it has one; \"System\" forces the built-in one. ANGLE runs Roblox's OpenGL on top of Vulkan, which can fix glitches with OpenGL on some GPUs. Roblox restarts to pick these up.",
        )
        gfxBox = ui.vbox()
        gc.addView(gfxBox)

        // ---- Display & Resolution
        val dc = ui.card(
            list, "Display & resolution", "Change the render area or density", icon = R.drawable.ic_layers,
            info = "Lowers or raises what Android tells apps the screen size is. A lower resolution means fewer pixels to push, which can double your FPS on demanding games. The refresh rate pin forces the display to stay at its maximum Hz. Changes survive until you reset them or reboot.",
        )
        displayBox = ui.vbox()
        dc.addView(displayBox)

        // ---- System performance
        val pfc = ui.card(
            list, "System performance", "GPU, animations, rendering", icon = R.drawable.ic_bolt,
            info = "System-wide Android settings that affect every app. Disabling animations makes the phone feel snappier and frees CPU. Force GPU rendering pushes everything through the GPU. 4x MSAA smooths edges at the cost of GPU power. Disable HW overlays forces GPU composition.",
        )
        perfBox = ui.vbox()
        pfc.addView(perfBox)

        // ---- Process & Memory
        val mc = ui.card(
            list, "Process & memory", "Priority, RAM, caches", icon = R.drawable.ic_leaf,
            info = "Boost sets Roblox's Linux process to the highest priority so the kernel gives it more CPU time. Free RAM kills background apps and trims their memory. Drop caches clears the kernel's page cache (needs root).",
        )
        memBox = ui.vbox()
        mc.addView(memBox)

        // ---- Network
        val nc = ui.card(
            list, "Network", "Private DNS", icon = R.drawable.ic_wifi,
            info = "Private DNS encrypts your DNS lookups. Cloudflare (1.1.1.1) and Google (8.8.8.8) are fast general choices; AdGuard blocks ads and trackers system-wide.",
        )
        netBox = ui.vbox()
        nc.addView(netBox)

        // ---- Screen
        val scc = ui.card(list, "Screen", "Timeout, brightness, rotation", icon = R.drawable.ic_phone)
        screenBox = ui.vbox()
        scc.addView(screenBox)

        // ---- Screen time and storage
        val uc = ui.card(list, "Screen time and storage", "From Android's own records", icon = R.drawable.ic_chart)
        usageBox = ui.vbox()
        uc.addView(usageBox)

        // ---- Permissions
        val pc = ui.card(list, "Permissions", "What Roblox may use", icon = R.drawable.ic_shield, info = "The same switches as in Android's settings. Roblox asks again when it needs one you turned off.")
        permBox = ui.vbox()
        pc.addView(permBox)

        // ---- Battery and background
        val bc = ui.card(list, "Battery and background", icon = R.drawable.ic_battery)
        batteryBox = ui.vbox()
        bc.addView(batteryBox)

        // ---- Speed up the app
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

        // ---- Clean up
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

        // ---- Device info
        val dic = ui.card(list, "Device info", "Hardware details", icon = R.drawable.ic_info)
        deviceBox = ui.vbox()
        dic.addView(deviceBox)

        // ---- Thermal
        val tc = ui.card(list, "Thermal status", "CPU, GPU and battery temperatures", icon = R.drawable.ic_timer)
        thermalOut = ui.output().apply { visibility = View.GONE; maxLines = 100 }
        tc.addView(ui.row(
            ui.button("Read temps", Ui.Kind.Secondary) { act(thermalOut, "Reading…") { m -> Exec(0, Perf.thermalStatus(m), "") } },
            ui.button("Copy", Ui.Kind.Ghost) {
                if (thermalOut.visibility == View.VISIBLE) a.copy("Thermal", thermalOut.text.toString()) else a.toast("Read first")
            },
        ))
        tc.addView(ui.space(8))
        tc.addView(thermalOut)

        // ---- Crash log
        val clc = ui.card(list, "Crash monitor", "Recent crashes, ANRs, fatal errors", icon = R.drawable.ic_shield)
        crashOut = ui.output().apply { visibility = View.GONE; maxLines = 100 }
        clc.addView(ui.row(
            ui.button("Check crashes", Ui.Kind.Secondary) { act(crashOut, "Scanning…") { m -> Perf.watchForCrash(m) } },
            ui.button("Auto-restart", Ui.Kind.Secondary) { act(crashOut, "Checking…") { m -> Perf.autoRestart(m) } },
            ui.button("Copy", Ui.Kind.Ghost) {
                if (crashOut.visibility == View.VISIBLE) a.copy("Crash log", crashOut.text.toString()) else a.toast("Check first")
            },
        ))
        clc.addView(ui.space(8))
        clc.addView(crashOut)

        // ---- Roblox log
        val lc = ui.card(list, "Roblox's log", "Its own lines, live", icon = R.drawable.ic_code)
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
        renderGraphics()
        renderDisplay()
        renderPerf()
        renderMemory()
        renderNetwork()
        renderScreen()
        renderDevice()
    }

    // ---- existing renderers (unchanged logic, reformatted for the new file)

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
                if (m == null) { renderPermissions(); return@toggle }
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
        batteryBox.addView(ui.toggle("Unrestricted battery", "Not cut off in the background", RobloxControl.batteryUnrestricted(a)) { on ->
            act(null, "") { m -> RobloxControl.setBatteryUnrestricted(m, on) }
        })
        val m = a.method()
        if (m == Method.MANUAL) {
            batteryBox.addView(ui.caption("Background running and standby bucket need access (Setup tab).").apply { setPadding(0, ui.dp(6), 0, 0) })
            return
        }
        val g = gen
        var dataSaver: Boolean? = null
        a.background({
            dataSaver = RobloxSystem.dataSaverExempt(m, a)
            RobloxControl.background(m) to RobloxControl.bucket(m)
        }) { r ->
            if (g != gen) return@background
            val (bg, bucket) = r.getOrNull() ?: (null to null)
            if (bg != null) batteryBox.addView(ui.toggle("Run in the background", "Off is Android's \"Restricted\"", bg) { on ->
                act(null, "") { mm -> RobloxControl.setBackground(mm, on) }
            })
            dataSaver?.let { ex ->
                batteryBox.addView(ui.toggle("Ignore Data Saver", "Roblox keeps its data with Data Saver on", ex) { on ->
                    act(null, "") { mm -> RobloxSystem.setDataSaverExempt(mm, a, on) }
                })
            }
            batteryBox.addView(ui.label("Standby bucket", "How often it may run in the background"))
            val idx = RobloxControl.BUCKETS.indexOfFirst { it.first == bucket }
            batteryBox.addView(ui.segmented(RobloxControl.BUCKETS.map { it.second }, idx) { i ->
                act(null, "") { mm -> RobloxControl.setBucket(mm, RobloxControl.BUCKETS[i].first) }
            })
        }
    }

    private fun renderGraphics() {
        gfxBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { gfxBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        val g = gen
        a.background({ RobloxSystem.driver(m) to RobloxSystem.angle(m) }) { r ->
            if (g != gen) return@background
            val (driver, angle) = r.getOrNull() ?: (0 to false)
            gfxBox.addView(ui.space(10))
            gfxBox.addView(ui.segmented(RobloxSystem.DRIVERS, driver) { i -> act(null, "") { mm -> RobloxSystem.setDriver(mm, i) } })
            gfxBox.addView(ui.toggle("ANGLE for OpenGL", "OpenGL on top of Vulkan", angle) { on -> act(null, "") { mm -> RobloxSystem.setAngle(mm, on) } })
        }
    }

    // ---- new renderers

    private fun renderDisplay() {
        displayBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { displayBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        val g = gen
        a.background({
            val res = Perf.resolution(m)
            val phys = Perf.physicalResolution(m)
            val den = Perf.density(m)
            val pDen = Perf.physicalDensity(m)
            val rr = Perf.refreshRate(m)
            object { val r = res; val p = phys; val d = den; val pd = pDen; val peak = rr.first; val min = rr.second }
        }) { result ->
            if (g != gen) return@background
            val data = result.getOrNull() ?: return@background
            displayBox.addView(ui.space(8))
            val cur = data.r ?: data.p
            val phys = data.p
            if (cur != null) {
                displayBox.addView(ui.listRow("Resolution", "${cur.width}x${cur.height}" + if (phys != null && (phys.width != cur.width || phys.height != cur.height)) " (physical ${phys.width}x${phys.height})" else ""))
            }
            if (data.d != null) {
                displayBox.addView(ui.listRow("Density", "${data.d} dpi" + if (data.pd != null && data.pd != data.d) " (physical ${data.pd})" else ""))
            }
            val scales = listOf("Reset" to 0, "90%" to 90, "80%" to 80, "70%" to 70, "60%" to 60, "50%" to 50)
            displayBox.addView(ui.label("Render resolution", "Lower = more FPS, blurrier"))
            val curScale = if (phys != null && cur != null && phys.width > 0) {
                val pct = (cur.width * 100 / phys.width)
                scales.indexOfFirst { it.second == pct }.takeIf { it >= 0 } ?: if (cur.width == phys.width) 0 else -1
            } else 0
            displayBox.addView(ui.segmented(scales.map { it.first }, curScale) { i ->
                val s = scales[i].second
                if (s == 0) act(null, "") { mm -> Perf.resetResolution(mm) }
                else {
                    val p = phys ?: return@segmented
                    act(null, "") { mm -> Perf.setResolution(mm, p.width * s / 100, p.height * s / 100) }
                }
            })

            val denScales = listOf("Reset" to 0, "80%" to 80, "60%" to 60)
            displayBox.addView(ui.label("Density (DPI)", "Lower = smaller UI, more screen space"))
            displayBox.addView(ui.segmented(denScales.map { it.first }, 0) { i ->
                val s = denScales[i].second
                if (s == 0) act(null, "") { mm -> Perf.resetDensity(mm) }
                else {
                    val pd = data.pd ?: return@segmented
                    act(null, "") { mm -> Perf.setDensity(mm, pd * s / 100) }
                }
            })

            val maxHz = Perf.maxRefreshRate(a)
            if (maxHz > 60f) {
                displayBox.addView(ui.label("Refresh rate", "Pin to max Hz"))
                val rates = listOf("Reset" to 0f, "60 Hz" to 60f, "${maxHz.toInt()} Hz" to maxHz)
                val curIdx = when {
                    data.peak != null && data.peak >= maxHz - 1f -> 2
                    data.peak != null && data.peak <= 61f -> 1
                    else -> 0
                }
                displayBox.addView(ui.segmented(rates.map { it.first }, curIdx) { i ->
                    val r = rates[i].second
                    if (r == 0f) act(null, "") { mm -> Perf.resetRefreshRate(mm) }
                    else act(null, "") { mm -> Perf.setRefreshRate(mm, r) }
                })
            }
        }
    }

    private fun renderPerf() {
        perfBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { perfBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        val g = gen
        a.background({
            val anim = Perf.animations(m)
            val gpu = Perf.forceGpuRendering(m)
            val msaa = Perf.forceMsaa(m)
            val hw = Perf.disableHwOverlays(m)
            object { val a = anim; val g = gpu; val ms = msaa; val h = hw }
        }) { result ->
            if (g != gen) return@background
            val data = result.getOrNull() ?: return@background
            perfBox.addView(ui.space(8))
            val animOff = data.a.window == 0f && data.a.transition == 0f && data.a.animator == 0f
            perfBox.addView(ui.toggle("Disable animations", "Window, transition and animator to 0", animOff) { on ->
                if (on) act(null, "") { mm -> Perf.setAnimations(mm, 0f) }
                else act(null, "") { mm -> Perf.resetAnimations(mm) }
            })
            val animScale = "%.1fx / %.1fx / %.1fx".format(data.a.window, data.a.transition, data.a.animator)
            perfBox.addView(ui.caption("Current: $animScale").apply { setPadding(0, 0, 0, ui.dp(4)) })

            if (data.g != null) perfBox.addView(ui.toggle("Force GPU rendering", "Push all drawing through the GPU", data.g) { on ->
                act(null, "") { mm -> Perf.setForceGpuRendering(mm, on) }
            })
            if (data.ms != null) perfBox.addView(ui.toggle("Force 4x MSAA", "Smoother edges, costs GPU", data.ms) { on ->
                act(null, "") { mm -> Perf.setForceMsaa(mm, on) }
            })
            if (data.h != null) perfBox.addView(ui.toggle("Disable HW overlays", "Force GPU composition", data.h) { on ->
                act(null, "") { mm -> Perf.setDisableHwOverlays(mm, on) }
            })
        }
    }

    private fun renderMemory() {
        memBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { memBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        memBox.addView(ui.space(8))
        memBox.addView(ui.row(
            ui.button("Boost Roblox", Ui.Kind.Primary) { act(null, "") { mm -> Perf.boostProcess(mm) } },
            ui.button("Free RAM", Ui.Kind.Secondary) { act(null, "") { mm -> Perf.freeRam(mm) } },
            ui.button("Drop caches", Ui.Kind.Secondary) { act(null, "") { mm -> Perf.dropCaches(mm) } },
        ))
        memBox.addView(ui.caption("Boost sets Roblox to max priority and prevents it from being killed.").apply { setPadding(0, ui.dp(4), 0, 0) })

        val g = gen
        a.background({ Perf.robloxDataUsage(m) }) { r ->
            if (g != gen) return@background
            r.getOrNull()?.let { usage ->
                memBox.addView(ui.listRow("Roblox data usage", usage))
            }
        }
    }

    private fun renderNetwork() {
        netBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { netBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        val g = gen
        a.background({ Perf.privateDns(m) }) { r ->
            if (g != gen) return@background
            val (mode, host) = r.getOrNull() ?: return@background
            netBox.addView(ui.space(8))
            val labels = Perf.DNS_OPTIONS.map { it.first }
            val curIdx = when {
                mode == "off" -> 0
                mode == "opportunistic" -> 1
                mode == "hostname" && host.contains("one.one") -> 2
                mode == "hostname" && host.contains("google") -> 3
                mode == "hostname" && host.contains("adguard") -> 4
                else -> 1
            }
            netBox.addView(ui.label("Private DNS", if (mode == "hostname") host else mode))
            netBox.addView(ui.segmented(labels, curIdx) { i ->
                val (newMode, spec) = Perf.DNS_OPTIONS[i].second
                act(null, "") { mm -> Perf.setPrivateDns(mm, newMode, spec) }
            })
        }
    }

    private fun renderScreen() {
        screenBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { screenBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        val g = gen
        a.background({
            val timeout = Perf.screenTimeout(m)
            val (bright, auto) = Perf.brightness(m)
            val rot = Perf.autoRotation(m)
            object { val t = timeout; val b = bright; val a = auto; val r = rot }
        }) { result ->
            if (g != gen) return@background
            val data = result.getOrNull() ?: return@background
            screenBox.addView(ui.space(8))

            if (data.t != null) {
                val secs = data.t / 1000
                val label = when {
                    secs >= 2_000_000 -> "Never"
                    secs >= 600 -> "${secs / 60} min"
                    else -> "${secs}s"
                }
                screenBox.addView(ui.listRow("Screen timeout", label))
                val timeouts = listOf("15s" to 15000, "30s" to 30000, "1 min" to 60000, "5 min" to 300000, "Never" to 2147483647)
                screenBox.addView(ui.segmented(timeouts.map { it.first }, timeouts.indexOfFirst { it.second == data.t }.coerceAtLeast(0)) { i ->
                    act(null, "") { mm -> Perf.setScreenTimeout(mm, timeouts[i].second) }
                })
            }
            if (data.r != null) {
                screenBox.addView(ui.toggle("Auto-rotation", "Rotate the screen with the phone", data.r) { on ->
                    act(null, "") { mm -> Perf.setAutoRotation(mm, on) }
                })
            }
        }
    }

    private fun renderDevice() {
        deviceBox.removeAllViews()
        val m = a.method()
        if (m == Method.MANUAL) { deviceBox.addView(ui.caption("Needs access (Setup tab).").apply { setPadding(0, ui.dp(8), 0, 0) }); return }
        val g = gen
        a.background({ Perf.deviceInfo(m) }) { r ->
            if (g != gen) return@background
            val d = r.getOrNull() ?: return@background
            deviceBox.addView(ui.space(8))
            if (d.model.isNotBlank()) deviceBox.addView(ui.listRow("Model", d.model))
            if (d.soc.isNotBlank()) deviceBox.addView(ui.listRow("SoC", d.soc))
            deviceBox.addView(ui.listRow("CPU cores", d.cpuCores.toString()))
            if (d.ram.isNotBlank()) deviceBox.addView(ui.listRow("RAM", d.ram))
            if (d.gpu.isNotBlank()) deviceBox.addView(ui.listRow("GPU", d.gpu))
            if (d.kernel.isNotBlank()) deviceBox.addView(ui.listRow("Kernel", d.kernel))
            if (d.selinux.isNotBlank()) deviceBox.addView(ui.listRow("SELinux", d.selinux))
            if (d.thermal.isNotBlank()) deviceBox.addView(ui.listRow("Thermal", d.thermal))
        }
    }
}
