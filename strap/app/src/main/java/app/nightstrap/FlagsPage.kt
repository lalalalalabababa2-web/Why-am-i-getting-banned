package app.nightstrap

import android.content.DialogInterface
import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONException

/** The flag editor: presets, the allowlisted settings as controls, and the raw list. */
class FlagsPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val store = a.store
    private val list = ui.vbox(16, 8)
    private val scroll = ScrollView(a).apply { clipToPadding = false; addView(list) }
    override val view: View

    private lateinit var statusTitle: TextView
    private lateinit var statusBody: TextView
    private lateinit var allTitle: TextView
    private lateinit var allBox: LinearLayout
    private lateinit var profileLine: TextView
    private val profiles = Profiles(a)
    private var query = ""

    init {
        val bar = ui.hbox().apply {
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            setBackgroundColor(C.bg)
        }
        bar.addView(ui.button("Apply", Ui.Kind.Primary) { a.applyFlags(restart = false) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(
            ui.button("Apply + restart Roblox", Ui.Kind.Secondary) { a.applyFlags(restart = true) },
            LinearLayout.LayoutParams(0, WRAP, 1.4f).apply { leftMargin = ui.dp(8) },
        )
        view = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, 0, 0) })
            addView(bar)
        }
        build()
    }

    /** Rebuilds every control from the store, for presets, imports and raw edits. */
    private fun build() {
        val y = scroll.scrollY
        list.removeAllViews()
        statusCard()
        profilesCard()
        presetsCard()
        libraryCard()
        renderingCard()
        detailCard()
        gameModeCard()
        allFlagsCard()
        renderAll()
        refresh()
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** After a control changes one flag: the list and status follow; the controls are already right. */
    private fun changed() {
        renderAll()
        refresh()
    }

    override fun refresh() {
        if (!::statusTitle.isInitialized) return
        val m = a.method()
        val p = a.prefs
        val installed = Roblox.info(a) != null
        val (title, color) = when {
            !installed -> "Roblox isn't installed" to C.bad
            p.appliedAt == 0L -> "Not applied yet" to C.warn
            p.appliedFingerprint != store.fingerprint() -> "Changed since you last applied" to C.warn
            p.appliedRobloxVersion != Roblox.versionCode(a) -> "Roblox updated since you applied" to C.warn
            else -> "Applied " + DateUtils.getRelativeTimeSpanString(p.appliedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) to C.good
        }
        statusTitle.text = title
        statusTitle.setTextColor(color)
        val active = profiles.active
        profileLine.text = when {
            active == null -> "No profile saved yet"
            profiles.get(active)?.trim() == store.toJson().trim() -> "Using \"$active\""
            else -> "Using \"$active\" (changed, not saved)"
        }
        val how = when (m) {
            Method.SHIZUKU -> "via Shizuku"
            Method.ADB -> "built-in"
            Method.ROOT -> "via root"
            else -> "manual (adb)"
        }
        val n = store.size
        val ignored = store.entries.count { it.first !in Allowlist }
        statusBody.text = buildString {
            append("$n flag${if (n == 1) "" else "s"}")
            if (ignored > 0) append(" · $ignored ignored")
            append(" · ").append(how)
            if (p.appliedAt > 0L) {
                val (add, rem, chg) = store.diff(p.appliedJson)
                if (add + rem + chg > 0) {
                    append("\nSince applying: ")
                    append(listOfNotNull(
                        if (add > 0) "+$add" else null,
                        if (rem > 0) "−$rem" else null,
                        if (chg > 0) "~$chg" else null,
                    ).joinToString(" "))
                }
            }
        }
    }

    // ---- cards

    private fun statusCard() {
        val c = ui.card(list)
        statusTitle = ui.title("")
        statusBody = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        c.addView(statusTitle)
        c.addView(statusBody)
        c.addView(ui.row(
            ui.button("Check file", Ui.Kind.Secondary) { checkFile() },
            ui.button("Undo", Ui.Kind.Secondary) {
                if (store.undo()) {
                    build(); a.toast("Undone")
                } else a.toast("Nothing to undo")
            },
            ui.button("Remove", Ui.Kind.Danger) { confirmRemove() },
        ))
    }

    private fun profilesCard() {
        val c = ui.card(list, "Profiles", "Named sets to switch between", icon = R.drawable.ic_person)
        profileLine = ui.text("", 15f, C.text, bold = true).apply { setPadding(0, ui.dp(6), 0, 0) }
        c.addView(profileLine)
        c.addView(ui.row(
            ui.button("Save as…", Ui.Kind.Secondary) { saveProfile() },
            ui.button("Switch…", Ui.Kind.Secondary) { switchProfile() },
        ))
    }

    private fun saveProfile() {
        val box = ui.vbox(20, 8)
        val name = ui.input("Profile name, e.g. Ranked").apply { setText(profiles.active ?: "") }
        box.addView(name)
        val d = a.dialog("Save profile", view = box).setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        d.setOnShowListener {
            d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim()
                if (n.isEmpty()) return@setOnClickListener
                profiles.save(n, store.toJson())
                d.dismiss()
                refresh()
                a.toast("Saved \"$n\"")
            }
        }
        d.show()
    }

    private fun switchProfile() {
        val names = profiles.names()
        if (names.isEmpty()) {
            a.toast("No profiles yet. Save one first.")
            return
        }
        val box = ui.vbox(20, 4)
        lateinit var d: androidx.appcompat.app.AlertDialog
        for (n in names) {
            val count = runCatching { org.json.JSONObject(profiles.get(n)!!).length() }.getOrDefault(0)
            box.addView(ui.listRow(
                n, "$count flag${if (count == 1) "" else "s"}" + if (n == profiles.active) " · in use" else "",
                ui.button("Share", Ui.Kind.Ghost) { profiles.get(n)?.let { a.share(it) } },
                onClick = {
                    profiles.get(n)?.let { store.importJson(it, replace = true) }
                    profiles.active = n
                    d.dismiss()
                    build()
                    a.toast("Switched to \"$n\". Tap Apply to write it.")
                },
                onLongClick = {
                    a.dialog("Delete \"$n\"?").setPositiveButton("Delete") { _, _ ->
                        profiles.delete(n); d.dismiss(); refresh()
                    }.setNegativeButton("Cancel", null).show()
                },
            ))
        }
        box.addView(ui.caption("Tap to switch, hold to delete. Share sends the profile as JSON; Import JSON takes it back.").apply {
            setPadding(0, ui.dp(8), 0, 0)
        })
        d = a.dialog("Switch profile", view = ScrollView(a).apply { addView(box) }).setNegativeButton("Close", null).create()
        d.show()
    }

    private fun presetsCard() {
        val c = ui.card(list, "Presets", "From potato to max, in one tap", icon = R.drawable.ic_bolt, info = "Each preset resets the flags Roblox listens to. Flags you added yourself stay.")
        Presets.all.forEachIndexed { i, p ->
            if (i > 0) c.addView(ui.divider())
            val r = ui.hbox().apply {
                setPadding(0, ui.dp(8), 0, ui.dp(8))
                background = ui.pressable(0x00000000, 12f)
                setOnClickListener {
                    Presets.apply(store, p)
                    build()
                    a.toast("${p.name} loaded. Tap Apply to write it.")
                }
            }
            val t = ui.vbox()
            t.addView(ui.text(p.name, 15f, C.text, bold = true))
            t.addView(ui.caption(p.about).apply { setPadding(0, ui.dp(2), ui.dp(8), 0) })
            r.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
            r.addView(ui.text("Use", 14f, C.accent, bold = true))
            c.addView(r)
        }
    }

    private fun libraryCard() {
        val total = FlagLibrary.all.size
        val works = FlagLibrary.all.count { it.name in Allowlist }
        val c = ui.card(
            list, "Flag library", "$total flags · $works that Roblox uses", icon = R.drawable.ic_library,
            info = "Every flag Roblox still listens to, plus well-known ones that exist in current Roblox but are ignored since the September 2025 allowlist (marked \"ignored\"). They're there for when Roblox widens the list.\n\nNo flag lowers ping: that depends on the server you're in, so use Servers → Lowest ping on the Launch tab. Network flags are left out; the ones that ever changed anything were desync tricks Roblox blocked.",
        )
        c.addView(ui.row(
            ui.button("Browse", Ui.Kind.Primary) { openLibrary() },
            ui.button("Max FPS", Ui.Kind.Secondary) { addBundle(quality = false) },
            ui.button("Max looks", Ui.Kind.Secondary) { addBundle(quality = true) },
        ))
    }

    private fun addBundle(quality: Boolean) {
        val working = FlagLibrary.bundle(quality, ignoredToo = false)
        val all = FlagLibrary.bundle(quality, ignoredToo = true)
        val extra = all.size - working.size
        val b = a.dialog(
            if (quality) "Best-looking flags" else "Best-performance flags",
            "Adds ${working.size} flags Roblox uses." + if (extra > 0) "\n\n$extra more exist but are ignored by Roblox for now; add those too if you like." else "",
        ).setPositiveButton("Add ${working.size}") { _, _ ->
            store.setAll(working); build(); a.toast("Added. Tap Apply to write them.")
        }.setNegativeButton("Cancel", null)
        if (extra > 0) b.setNeutralButton("Add all ${all.size}") { _, _ ->
            store.setAll(all); build(); a.toast("Added. Tap Apply to write them.")
        }
        b.show()
    }

    /** A compact tappable pill, for the library's per-flag actions. */
    private fun pill(label: String, strong: Boolean, onClick: () -> Unit) = ui.text(label, 12.5f, if (strong) C.accent else C.text2, bold = true).apply {
        setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5))
        background = ui.pressable(if (strong) blend(C.surface, C.accent, if (C.dark) 0.18f else 0.10f) else C.surface2, 999f)
        setOnClickListener { onClick() }
        Motion.press(this)
    }

    private fun openLibrary() {
        val box = ui.vbox(18, 6)
        var cat = "All"
        var onlyWorking = false
        val rows = ui.vbox()
        val search = ui.input("Search flags")

        fun render() {
            rows.removeAllViews()
            val q = search.text.toString().trim()
            val shown = FlagLibrary.all.filter { e ->
                (cat == "All" || e.category == cat) && (!onlyWorking || e.name in Allowlist) &&
                    (q.isEmpty() || e.name.contains(q, true) || e.about.contains(q, true))
            }
            if (shown.isEmpty()) {
                rows.addView(ui.body("Nothing matches.").apply { setPadding(0, ui.dp(12), 0, 0) })
                return
            }
            shown.forEachIndexed { i, e ->
                if (i > 0) rows.addView(ui.divider())
                val r = ui.vbox().apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
                val head = ui.hbox()
                head.addView(ui.text(e.name, 12.5f, C.text, mono = true).apply {
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = ui.dp(8) })
                head.addView(if (e.name in Allowlist) ui.badge("works", C.good) else ui.badge("ignored", C.text3))
                r.addView(head)
                r.addView(ui.caption(e.about).apply { setPadding(0, ui.dp(3), 0, ui.dp(6)) })
                val actions = FlowLayout(a, ui.dp(6), ui.dp(6))
                val now = store[e.name]
                e.perf?.let { v -> actions.addView(pill("FPS: $v", now == v) { store.set(e.name, v); render() }) }
                e.quality?.let { v -> actions.addView(pill("Looks: $v", now == v) { store.set(e.name, v); render() }) }
                if (now != null) {
                    if (now != e.perf && now != e.quality) actions.addView(pill("Now: $now", true) {})
                    actions.addView(pill("Remove", false) { store.set(e.name, null); render() })
                }
                if (actions.childCount > 0) r.addView(actions)
                rows.addView(r)
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = render()
        })
        box.addView(search)
        box.addView(ui.space(10))
        box.addView(ui.segmented(FlagLibrary.CATEGORIES, 0) { cat = FlagLibrary.CATEGORIES[it]; render() })
        box.addView(ui.toggle("Only flags Roblox uses", null, false) { onlyWorking = it; render() })
        box.addView(rows)
        render()
        val d = a.dialog("Flag library", view = ScrollView(a).apply { addView(box) })
            .setPositiveButton("Done", null).create()
        d.setOnDismissListener { build() }
        d.show()
    }

    private fun on(name: String) = store[name].equals("True", ignoreCase = true)

    private fun renderingCard() {
        val c = ui.card(list, "Rendering", "API, anti-aliasing, textures, level", icon = R.drawable.ic_palette)

        c.addView(ui.label("Graphics API", "Vulkan is usually smoother; OpenGL fixes glitches"))
        val api = when {
            on(F.VULKAN) -> 1
            on(F.OPENGL) -> 2
            else -> 0
        }
        c.addView(ui.segmented(listOf("Default", "Vulkan", "OpenGL"), api) { i ->
            store.setAll(mapOf(F.VULKAN to if (i == 1) "True" else null, F.OPENGL to if (i == 2) "True" else null))
            changed()
        })

        c.addView(ui.label("Anti-aliasing", "Smoother edges, heavier above 2x"))
        val msaaValues = listOf(null, "1", "2", "4", "8")
        c.addView(ui.segmented(listOf("Default", "Off", "2x", "4x", "8x"), msaaValues.indexOf(store[F.MSAA]).coerceAtLeast(0)) { i ->
            store.set(F.MSAA, msaaValues[i])
            changed()
        })

        c.addView(ui.label("Texture quality"))
        val tex = if (on(F.TEX_ON)) (store[F.TEX]?.toIntOrNull()?.coerceIn(0, 3)?.plus(1) ?: 0) else 0
        c.addView(ui.segmented(listOf("Default", "Lowest", "Low", "Medium", "High"), tex) { i ->
            if (i == 0) store.setAll(mapOf(F.TEX_ON to null, F.TEX to null))
            else store.setAll(mapOf(F.TEX_ON to "True", F.TEX to (i - 1).toString()))
            changed()
        })

        // Graphics level: a switch to take over from Roblox's own slider, then 1-21.
        val level = store[F.QUALITY]?.toIntOrNull()?.coerceIn(1, 21)
        val value = ui.text(level?.toString() ?: "Off", 15f, if (level != null) C.accent else C.text3, bold = true)
        val slider = ui.slider(20, (level ?: 10) - 1) { p ->
            value.text = (p + 1).toString()
            store.set(F.QUALITY, (p + 1).toString())
            changed()
        }.apply { isEnabled = level != null; alpha = if (level != null) 1f else 0.4f }
        val head = ui.hbox()
        head.addView(ui.toggle("Force graphics level", "1 lowest, 21 highest", level != null) { enabled ->
            slider.isEnabled = enabled
            slider.alpha = if (enabled) 1f else 0.4f
            store.set(F.QUALITY, if (enabled) (slider.progress + 1).toString() else null)
            value.text = if (enabled) (slider.progress + 1).toString() else "Off"
            value.setTextColor(if (enabled) C.accent else C.text3)
            changed()
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        c.addView(ui.space(6))
        c.addView(head)
        val sliderRow = ui.hbox()
        sliderRow.addView(slider, LinearLayout.LayoutParams(0, WRAP, 1f))
        sliderRow.addView(value, LinearLayout.LayoutParams(ui.dp(40), WRAP).apply { leftMargin = ui.dp(4) })
        value.textAlignment = View.TEXT_ALIGNMENT_VIEW_END
        c.addView(sliderRow)

        c.addView(ui.divider())
        c.addView(boolToggle(F.VOXEL, "Freeze lighting", "Lighter on the GPU; shadows may go stale"))
        c.addView(boolToggle(F.SKY, "Gray sky", "Flat sky, a small saving"))
        c.addView(boolToggle(F.DPI, "Full resolution", "Ignore display scaling (sharper, heavier)"))
    }

    /** Android's Game Mode: resolution and frame rate set by the system, outside Roblox's flags. */
    private fun gameModeCard() {
        val gm = GameMode.Settings(a)
        val c = ui.card(
            list, "Android Game Mode", "Resolution and FPS cap, set by Android", icon = R.drawable.ic_phone,
            info = "Set by Android itself, not by flags, so it works whatever Roblox's allowlist says. A lower render resolution is the biggest FPS gain there is. Needs Android 13+ and Shizuku or root; Roblox restarts to pick it up.",
        )
        c.addView(ui.label("Render resolution"))
        val scaleValue = ui.text(if (gm.scale == 0) "100%" else "${gm.scale}%", 15f, C.accent, bold = true)
        val scaleRow = ui.hbox()
        scaleRow.addView(ui.slider(GameMode.SCALES.size - 1, GameMode.SCALES.indexOf(gm.scale).coerceAtLeast(0)) { i ->
            gm.scale = GameMode.SCALES[i]
            scaleValue.text = if (gm.scale == 0) "100%" else "${gm.scale}%"
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        scaleRow.addView(scaleValue, LinearLayout.LayoutParams(ui.dp(52), WRAP))
        scaleValue.textAlignment = View.TEXT_ALIGNMENT_VIEW_END
        c.addView(scaleRow)
        c.addView(ui.label("Frame rate cap"))
        c.addView(ui.segmented(GameMode.FPS.map { if (it == 0) "Off" else "$it" }, GameMode.FPS.indexOf(gm.fps).coerceAtLeast(0)) {
            gm.fps = GameMode.FPS[it]
        })
        c.addView(ui.label("Mode"))
        c.addView(ui.segmented(GameMode.MODES, gm.mode) { gm.mode = it })
        val out = ui.output().apply { visibility = View.GONE }
        fun run(work: (Method) -> Exec) {
            val m = a.method()
            out.visibility = View.VISIBLE
            if (m == Method.MANUAL) {
                out.text = "Needs access: pair Wireless debugging on the Setup tab."
                return
            }
            out.text = "Asking Android…"
            a.background({ work(m) }) { r ->
                val e = r.getOrElse { Exec.fail(it.message ?: "failed") }
                out.text = e.text.ifBlank { "Done (exit ${e.code})." } + "\n\nRestart Roblox to see it."
            }
        }
        c.addView(ui.row(
            ui.button("Apply to Roblox", Ui.Kind.Primary) { run { m -> GameMode.apply(m, gm) } },
            ui.button("Reset", Ui.Kind.Secondary) {
                gm.scale = 0; gm.fps = 0; gm.mode = 0
                val m = a.method()
                if (m == Method.MANUAL) {
                    build()
                    return@button
                }
                a.background({ GameMode.reset(m) }) { r ->
                    a.toast(if (r.getOrNull()?.ok == true) "Game Mode reset. Restart Roblox." else "Android didn't take the reset")
                    build()
                }
            },
        ))
        c.addView(ui.space(8))
        c.addView(out)
    }

    private fun detailCard() {
        val c = ui.card(list, "Grass and detail", icon = R.drawable.ic_leaf)
        val noGrass = store[F.GRASS_MIN] == "0" && store[F.GRASS_MAX] == "0"
        c.addView(ui.toggle("No grass", "Removes terrain grass", noGrass) { v ->
            store.setAll(mapOf(F.GRASS_MIN to if (v) "0" else null, F.GRASS_MAX to if (v) "0" else null))
            changed()
        })
        c.addView(ui.toggle("Still grass", "Grass stops swaying", store[F.GRASS_MOTION] == "0") { v ->
            store.set(F.GRASS_MOTION, if (v) "0" else null)
            changed()
        })
        val lowLod = F.LOD.all { store[it] == "0" }
        c.addView(ui.toggle("Lowest mesh detail", "Big win on busy maps", lowLod) { v ->
            store.setAll(F.LOD.associateWith { if (v) "0" else null })
            changed()
        })
    }

    private fun boolToggle(name: String, title: String, about: String) =
        ui.toggle(title, about, on(name)) { v ->
            store.set(name, if (v) "True" else null)
            changed()
        }

    private fun allFlagsCard() {
        val c = ui.card(list)
        allTitle = ui.title("")
        c.addView(allTitle)
        c.addView(ui.caption(
            "Everything that goes into ClientAppSettings.json. Since September 2025 Roblox only listens to the " +
                "${Allowlist.names.size} allowlisted flags and skips the rest, though extras are still written.",
        ).apply { setPadding(0, ui.dp(4), 0, ui.dp(6)) })
        val search = ui.input("Search flags").apply {
            setText(query)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s.toString().trim()
                    renderAll()
                }
            })
        }
        c.addView(search)
        allBox = ui.vbox()
        c.addView(allBox)
        c.addView(ui.row(
            ui.button("Add flag", Ui.Kind.Secondary) { editFlag(null) },
            ui.button("Import JSON", Ui.Kind.Secondary) { importJson() },
        ))
        c.addView(ui.row(
            ui.button("Copy JSON", Ui.Kind.Secondary) { a.copy("ClientAppSettings.json", store.toJson()) },
            ui.button("Clear all", Ui.Kind.Danger) {
                if (store.size == 0) return@button
                a.dialog("Clear every flag?", "This only empties the list here. The file on the phone changes when you tap Apply.")
                    .setPositiveButton("Clear") { _, _ -> store.clear(); build() }
                    .setNegativeButton("Cancel", null).show()
            },
            topGap = 8,
        ))
    }

    private fun renderAll() {
        val all = store.entries
        val entries = if (query.isEmpty()) all else all.filter { it.first.contains(query, true) || it.second.contains(query, true) }
        allTitle.text = if (all.isEmpty()) "All flags" else "All flags · ${all.size}"
        allBox.removeAllViews()
        if (all.isNotEmpty() && entries.isEmpty()) {
            allBox.addView(ui.body("No flag matches \"$query\".").apply { setPadding(0, ui.dp(8), 0, ui.dp(2)) })
            return
        }
        if (entries.isEmpty()) {
            allBox.addView(ui.body("None yet. Pick a preset, flip a setting above, or add your own.").apply {
                setPadding(0, ui.dp(6), 0, ui.dp(2))
            })
            return
        }
        for ((name, value) in entries) {
            val r = ui.hbox().apply {
                setPadding(0, ui.dp(8), 0, ui.dp(8))
                background = ui.pressable(0x00000000, 10f)
                setOnClickListener { editFlag(name) }
            }
            val t = ui.vbox()
            t.addView(ui.text(name, 13.5f, C.text, mono = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            t.addView(ui.text(value, 13f, C.accent, mono = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, ui.dp(2), 0, 0)
            })
            r.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = ui.dp(8) })
            r.addView(if (name in Allowlist) ui.badge("allowlisted", C.good) else ui.badge("ignored", C.text3))
            allBox.addView(r)
        }
    }

    // ---- dialogs

    private fun editFlag(existing: String?) {
        val box = ui.vbox(20, 8)
        val name = ui.input("Flag name, e.g. FIntDebugForceMSAASamples").apply {
            typeface = Typeface.MONOSPACE
            setText(existing ?: "")
        }
        val value = ui.input("Value").apply {
            typeface = Typeface.MONOSPACE
            setText(existing?.let { store[it] } ?: "")
        }
        val hint = ui.caption(FlagNames.hint(existing ?: "")).apply { setPadding(0, ui.dp(8), 0, 0) }
        val about = ui.body(existing?.let { Allowlist.about[it] } ?: "").apply {
            setPadding(0, ui.dp(8), 0, 0)
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
        name.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                hint.text = FlagNames.hint(s.toString().trim())
                hint.setTextColor(C.text3)
                about.text = Allowlist.about[s.toString().trim()] ?: ""
                about.visibility = if (about.text.isEmpty()) View.GONE else View.VISIBLE
            }
        })
        box.addView(name)
        box.addView(ui.space(8))
        box.addView(value)
        box.addView(hint)
        box.addView(about)

        val b = a.dialog(if (existing == null) "Add flag" else "Edit flag", view = box)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
        if (existing != null) b.setNeutralButton("Delete") { _, _ -> store.set(existing, null); build() }
        val d = b.create()
        d.setOnShowListener {
            d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim()
                val v = FlagNames.normalize(n, value.text.toString()) ?: ""
                val problem = FlagNames.problem(n, v)
                if (problem != null) {
                    hint.text = problem
                    hint.setTextColor(C.bad)
                    return@setOnClickListener
                }
                if (existing != null && existing != n) store.set(existing, null)
                store.set(n, v)
                d.dismiss()
                build()
            }
        }
        d.show()
    }

    private fun importJson() {
        val box = ui.vbox(20, 8)
        val input = ui.input("Paste a ClientAppSettings.json here", singleLine = false).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12.5f
            minLines = 6
            maxLines = 12
            a.clipboardText()?.trim()?.takeIf { it.startsWith("{") }?.let { setText(it) }
        }
        val error = ui.caption("Merge adds to your flags. Replace swaps them all out.").apply { setPadding(0, ui.dp(8), 0, 0) }
        box.addView(input)
        box.addView(error)
        val d = a.dialog("Import flags", view = box)
            .setPositiveButton("Merge", null)
            .setNeutralButton("Replace", null)
            .setNegativeButton("Cancel", null)
            .create()
        d.setOnShowListener {
            fun go(replace: Boolean) {
                try {
                    val n = store.importJson(input.text.toString(), replace)
                    d.dismiss()
                    build()
                    a.toast("Imported $n flag${if (n == 1) "" else "s"}")
                } catch (e: JSONException) {
                    error.text = "That isn't a JSON object: ${e.message}"
                    error.setTextColor(C.bad)
                }
            }
            d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { go(false) }
            d.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener { go(true) }
        }
        d.show()
    }

    private fun checkFile() {
        val m = a.method()
        if (m == Method.MANUAL) {
            a.dialog("Needs access", "Reading the file back needs the same access as writing it. Pair Wireless debugging on the Setup tab.")
                .setPositiveButton("OK", null).show()
            return
        }
        a.background({ Writer.readBack(m) }) { r ->
            val e = r.getOrElse { Exec.fail(it.message ?: "failed") }
            val box = ui.vbox(20, 4)
            box.addView(ui.output(e.text.ifBlank { "(empty)" }))
            a.dialog("On the phone now", view = ScrollView(a).apply { addView(box) })
                .setPositiveButton("OK", null).show()
        }
    }

    private fun confirmRemove() {
        val m = a.method()
        if (m == Method.MANUAL) {
            val cmd = "adb shell rm -f ${Writer.TMP}"
            a.dialog("Remove with adb", "Without access, remove the file from a computer:\n\n$cmd")
                .setPositiveButton("Copy command") { _, _ -> a.copy("adb command", cmd) }
                .setNegativeButton("Close", null).show()
            return
        }
        a.dialog("Remove the flags from the phone?", "Deletes ClientAppSettings.json, so Roblox goes back to its defaults on its next start. Your list here stays.")
            .setPositiveButton("Remove") { _, _ ->
                a.background({ Writer.remove(m) }) { r ->
                    val e = r.getOrElse { Exec.fail(it.message ?: "failed") }
                    if (e.ok) {
                        a.prefs.clearApplied()
                        a.toast("Removed. Restart Roblox to drop them.")
                    } else {
                        a.dialog("Couldn't remove it", e.text).setPositiveButton("OK", null).show()
                    }
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }
}
