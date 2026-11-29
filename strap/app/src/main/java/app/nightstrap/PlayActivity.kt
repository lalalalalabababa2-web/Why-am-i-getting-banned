package app.nightstrap

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

/**
 * The startup screen, like a PC bootstrapper's: choose flags, resolution, overlay and where to go,
 * press Play, watch each step tick off, and Roblox opens. Reached from the "Play Roblox" icon.
 */
class PlayActivity : AppCompatActivity() {
    private lateinit var ui: Ui
    private lateinit var prefs: Prefs
    private lateinit var store: FlagStore
    private lateinit var choice: Choices
    private lateinit var content: FrameLayout
    private var cancelled = false

    /** The last choices, so the screen opens the way it was left. */
    private class Choices(ctx: Context) {
        private val p = ctx.getSharedPreferences("play", Context.MODE_PRIVATE)
        var flags: String
            get() = p.getString("flags", "keep")!!
            set(v) = p.edit().putString("flags", v).apply()
        var scale: Int
            get() = p.getInt("scale", -1)
            set(v) = p.edit().putInt("scale", v).apply()
        var dest: String
            get() = p.getString("dest", "home")!!
            set(v) = p.edit().putString("dest", v).apply()
        var skip: Boolean
            get() = p.getBoolean("skip", false)
            set(v) = p.edit().putBoolean("skip", v).apply()
        var overlay: Boolean
            get() = p.getBoolean("overlay", false)
            set(v) = p.edit().putBoolean("overlay", v).apply()
    }

    private class Option(val key: String, val label: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        C.apply((resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO, prefs.theme == 3)
        enableEdgeToEdge()
        ui = Ui(this)
        store = FlagStore(this)
        choice = Choices(this)
        content = FrameLayout(this).apply { setBackgroundColor(C.bg) }
        setContentView(content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        // Reconnect built-in access while the screen is up, so Play doesn't wait for it.
        if (!Shiz.granted() && Adb.paired(this)) thread(isDaemon = true) { Adb.connect(this) }
        if (choice.skip && !intent.getBooleanExtra("edit", false)) showCountdown() else showOptions()
    }

    private fun robloxIcon(): Drawable? = runCatching { packageManager.getApplicationIcon(Roblox.PKG) }.getOrNull()

    private fun header(parent: LinearLayout, subtitle: String) {
        val h = ui.hbox().apply { setPadding(ui.dp(4), ui.dp(8), 0, ui.dp(16)) }
        val icon = ImageView(this).apply {
            setImageDrawable(robloxIcon() ?: getDrawable(R.mipmap.ic_launcher))
            background = ui.shape(C.surface2, 16f)
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        h.addView(icon, LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)))
        val t = ui.vbox().apply { setPadding(ui.dp(14), 0, 0, 0) }
        t.addView(ui.text("Play Roblox", 24f, C.text, bold = true))
        t.addView(ui.caption(subtitle))
        h.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(h)
    }

    private fun accessLabel(): String = when (Writer.resolve(prefs)) {
        Method.ADB -> "built-in access"
        Method.SHIZUKU -> "Shizuku"
        Method.ROOT -> "root"
        else -> "no access yet: flags can't be written"
    }

    // ---- options

    private fun flagOptions(): List<Option> {
        val out = arrayListOf(Option("keep", "Keep current"))
        Profiles(this).names().forEach { out += Option("p:$it", it) }
        Presets.all.forEach { out += Option("preset:${it.name}", it.name) }
        return out
    }

    private fun destOptions(): List<Option> {
        val out = arrayListOf(Option("home", "Roblox home"))
        Recents(this).all().firstOrNull()?.let { r ->
            out += Option("last", "Last: ${r.name.ifBlank { "place ${r.placeId}" }}".take(30))
        }
        Favorites(this).all().forEach { g -> out += Option("g:${g.placeId}", g.name.take(26)) }
        return out
    }

    private fun showOptions() {
        cancelled = true
        content.removeAllViews()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { clipToPadding = false }
        val list = ui.vbox(16, 12)
        scroll.addView(list)
        val info = Roblox.info(this)
        header(list, if (info == null) "Roblox isn't installed" else "Version ${info.versionName} · ${accessLabel()}")

        val f = ui.card(list, "Flags", icon = R.drawable.ic_tab_flags)
        f.addView(ui.space(10))
        val fo = flagOptions()
        f.addView(ui.choiceChips(fo.map { it.label }, fo.indexOfFirst { it.key == choice.flags }.coerceAtLeast(0)) { choice.flags = fo[it].key })

        val o = OverlaySettings(this)
        val b = ui.card(list, "Boost", icon = R.drawable.ic_bolt)
        b.addView(ui.label("Render resolution"))
        val scales = listOf(-1, 0, 80, 70, 60, 50)
        val scaleLabels = listOf("As set", "100%", "80%", "70%", "60%", "50%")
        b.addView(ui.segmented(scaleLabels, scales.indexOf(choice.scale).coerceAtLeast(0)) { choice.scale = scales[it] })
        b.addView(ui.space(4))
        b.addView(ui.toggle("Overlay", "FPS and temps over the game", choice.overlay) { choice.overlay = it })
        b.addView(ui.toggle("Free RAM first", "Close background apps", o.killBackground) { o.killBackground = it })
        b.addView(ui.toggle("Do Not Disturb", "While you play", o.dnd) { o.dnd = it })

        val d = ui.card(list, "Open", icon = R.drawable.ic_join)
        d.addView(ui.space(10))
        val dests = destOptions()
        d.addView(ui.choiceChips(dests.map { it.label }, dests.indexOfFirst { it.key == choice.dest }.coerceAtLeast(0)) { choice.dest = dests[it].key })

        list.addView(ui.toggle("Skip this screen next time", "Starts right away with these choices", choice.skip) { choice.skip = it })

        val bar = ui.vbox(16, 10)
        bar.addView(ui.button("Play", Ui.Kind.Primary) { play() }.apply { minHeight = ui.dp(54); textSize = 17f })
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bar)
        content.addView(root)
        Motion.enter((0 until list.childCount).map { list.getChildAt(it) })
    }

    /** "Skip this screen": a short countdown that can still be stopped. */
    private fun showCountdown() {
        cancelled = false
        content.removeAllViews()
        val box = ui.vbox(24, 24).apply { gravity = Gravity.CENTER_VERTICAL }
        header(box, "Starting with your last choices")
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(C.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(C.surface3)
        }
        box.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(6)))
        box.addView(ui.row(ui.button("Change", Ui.Kind.Secondary) { showOptions() }, ui.button("Play now", Ui.Kind.Primary) { play() }, topGap = 20))
        content.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        android.animation.ValueAnimator.ofInt(0, 100).apply {
            duration = 2000
            addUpdateListener { bar.progress = it.animatedValue as Int }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled && !isFinishing) play()
                }
            })
            start()
        }
    }

    // ---- running

    private class StepRow(val icon: FrameLayout, val spinner: ProgressBar, val mark: TextView, val detail: TextView)

    private fun play() {
        if (isFinishing) return
        cancelled = true
        content.removeAllViews()
        val box = ui.vbox(20, 16)
        header(box, "Getting Roblox ready")
        val steps = listOf("Access", "Flags", "Render resolution", "Free RAM, Do Not Disturb, overlay", "Opening Roblox")
        val rows = steps.map { label ->
            val r = ui.hbox().apply { setPadding(0, ui.dp(12), 0, ui.dp(12)) }
            val icon = FrameLayout(this)
            val spinner = ProgressBar(this).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(C.accent)
                visibility = View.INVISIBLE
            }
            val mark = ui.text("•", 18f, C.text3, bold = true).apply { gravity = Gravity.CENTER }
            icon.addView(spinner, FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER))
            icon.addView(mark, FrameLayout.LayoutParams(ui.dp(28), ui.dp(28), Gravity.CENTER))
            r.addView(icon, LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)))
            val t = ui.vbox().apply { setPadding(ui.dp(12), 0, 0, 0) }
            t.addView(ui.text(label, 15.5f, C.text, bold = true))
            val detail = ui.caption("")
            t.addView(detail)
            r.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(r)
            StepRow(icon, spinner, mark, detail)
        }
        content.addView(ScrollView(this).apply { addView(box) })
        Motion.enter(rows.map { it.icon.parent as View })

        fun start(i: Int) = runOnUiThread {
            rows[i].spinner.visibility = View.VISIBLE
            rows[i].mark.visibility = View.INVISIBLE
        }
        fun end(i: Int, ok: Boolean?, detail: String) = runOnUiThread {
            val r = rows[i]
            r.spinner.visibility = View.INVISIBLE
            r.mark.visibility = View.VISIBLE
            r.mark.text = when (ok) { true -> "✓"; false -> "✗"; null -> "–" }
            r.mark.setTextColor(when (ok) { true -> C.good; false -> C.bad; null -> C.text3 })
            r.detail.text = detail
            Motion.pop(r.mark)
        }

        thread {
            // 1. access
            start(0)
            if (!Shiz.granted() && Adb.paired(this) && !Adb.connected()) Adb.connect(this, 6000)
            val m = Writer.resolve(prefs)
            end(0, if (m == Method.MANUAL) null else true, accessLabel().replaceFirstChar { it.uppercase() })
            var restartNeeded = false

            // 2. flags
            start(1)
            if (m == Method.MANUAL) {
                end(1, null, "Skipped: pair Wireless debugging in Nightstrap → Setup")
            } else {
                val key = choice.flags
                val json: String? = when {
                    key.startsWith("p:") -> Profiles(this).get(key.removePrefix("p:"))?.also {
                        store.importJson(it, replace = true)
                        Profiles(this).active = key.removePrefix("p:")
                    }
                    key.startsWith("preset:") -> Presets.all.firstOrNull { it.name == key.removePrefix("preset:") }?.let {
                        Presets.apply(store, it); store.toJson()
                    }
                    else -> null
                }
                if (json != null) {
                    val w = Writer.write(m, json)
                    if (w.ok) {
                        prefs.markApplied(store.fingerprint(), Roblox.versionCode(this), json, key.substringAfter(':'))
                        restartNeeded = true
                        end(1, true, "${key.substringAfter(':')} written")
                    } else end(1, false, w.text.lines().firstOrNull() ?: "Couldn't write")
                } else {
                    val msg = Writer.ensureApplied(this, prefs)
                    if (msg != null) restartNeeded = true
                    end(1, true, msg ?: if (prefs.appliedJson != null) "Your flags are in place" else "None applied yet")
                }
            }

            // 3. render resolution (Android Game Mode)
            start(2)
            val scale = choice.scale
            if (scale < 0) {
                end(2, null, "As set in Nightstrap")
            } else if (m == Method.MANUAL) {
                end(2, null, "Needs access")
            } else {
                val gm = GameMode.Settings(this)
                gm.scale = scale
                val r = GameMode.apply(m, gm)
                restartNeeded = true
                end(2, r.ok, if (scale == 0) "Full resolution" else "$scale% of the screen")
            }

            // 4. the service: RAM, Do Not Disturb, overlay (all done when Roblox comes to the front)
            start(3)
            val o = OverlaySettings(this)
            val want = choice.overlay || o.dnd || o.killBackground
            // The panel shows only if asked; RAM and Do Not Disturb run from the same service.
            if (want) o.showPanel = choice.overlay
            val note = when {
                !want -> { end(3, null, "Off"); null }
                !Settings.canDrawOverlays(this) -> { end(3, false, "Allow display over other apps in Nightstrap first"); null }
                else -> {
                    runOnUiThread { if (OverlayService.running) OverlayService.refresh(this) else OverlayService.start(this) }
                    listOfNotNull(
                        if (o.killBackground) "RAM" else null,
                        if (o.dnd) "Do Not Disturb" else null,
                        if (choice.overlay) "overlay" else null,
                    ).joinToString(", ")
                }
            }
            if (note != null) end(3, true, "$note when Roblox opens")

            // 5. open Roblox
            start(4)
            if (restartNeeded && m != Method.MANUAL) {
                Writer.forceStop(m)
                Thread.sleep(500)
            }
            runOnUiThread {
                val dest = choice.dest
                val opened = when {
                    dest == "last" -> Recents(this).all().firstOrNull()?.let { Joiner.open(this, it.placeId, null, it.name) } ?: Roblox.launch(this)
                    dest.startsWith("g:") -> dest.removePrefix("g:").toLongOrNull()?.let { id ->
                        Joiner.open(this, id, null, Favorites(this).all().firstOrNull { it.placeId == id }?.name)
                    } ?: Roblox.launch(this)
                    else -> Roblox.launch(this)
                }
                end(4, opened, if (opened) "Have fun" else "Roblox isn't installed")
                if (opened) content.postDelayed({ finish() }, 600)
            }
        }
    }
}
