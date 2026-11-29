package app.nightstrap

import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.NumberFormat

/** Opening Roblox, joining a game or a specific server, and saved games. */
class LaunchPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }

    private lateinit var robloxLine: TextView
    private lateinit var input: EditText
    private lateinit var job: EditText
    private lateinit var result: LinearLayout
    private lateinit var favBox: LinearLayout

    init {
        build()
    }

    private fun build() {
        list.removeAllViews()

        val rc = ui.card(list, "Roblox")
        robloxLine = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        rc.addView(robloxLine)
        rc.addView(ui.row(
            ui.button("Open Roblox", Ui.Kind.Primary) { if (!Roblox.launch(a)) a.toast("Roblox isn't installed") },
            ui.button("Restart Roblox", Ui.Kind.Secondary) { a.restartRoblox() },
        ))
        rc.addView(ui.space(4))
        rc.addView(ui.toggle(
            "Restart Roblox before joining",
            "Closes a running Roblox first, so it starts fresh with your flags. Needs Shizuku or root.",
            a.prefs.restartBeforeJoin,
        ) { a.prefs.restartBeforeJoin = it })

        val jc = ui.card(list, "Join a game", "A place ID, a game link, or a private server or share link.")
        input = ui.input("e.g. 920587237 or a roblox.com link", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        job = ui.input("Server (job) ID, optional", type = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        jc.addView(ui.space(8))
        jc.addView(input)
        jc.addView(ui.space(8))
        jc.addView(job)
        jc.addView(ui.row(
            ui.button("Join", Ui.Kind.Primary) { joinInput() },
            ui.button("Look up", Ui.Kind.Secondary) { lookUp() },
            ui.button("Paste", Ui.Kind.Ghost) {
                a.clipboardText()?.trim()?.let { input.setText(it); input.setSelection(it.length) }
            },
        ))
        result = ui.vbox()
        jc.addView(result)

        val fc = ui.card(list, "Saved games")
        favBox = ui.vbox()
        fc.addView(favBox)
        renderFavorites()
    }

    override fun refresh() {
        if (!::robloxLine.isInitialized) return
        val info = Roblox.info(a)
        robloxLine.text = if (info == null) "Not installed. Get it from the Play Store first."
        else "Version ${info.versionName}"
        robloxLine.setTextColor(if (info == null) C.bad else C.text2)
    }

    private fun parsed(): Roblox.Target? {
        val t = Roblox.parse(input.text.toString())
        if (t == null) a.toast("That isn't a place ID or a Roblox link")
        return t
    }

    private fun joinInput() {
        when (val t = parsed() ?: return) {
            is Roblox.Target.Place -> join(t.placeId, job.text.toString().trim().ifBlank { t.jobId })
            is Roblox.Target.Link -> openLink(t)
        }
    }

    private fun openLink(t: Roblox.Target.Link) = beforeJoin {
        if (!Roblox.open(a, t.uri)) a.toast("Roblox didn't take that link. Is Roblox installed?")
    }

    fun join(placeId: Long, jobId: String?) = beforeJoin {
        if (!Roblox.open(a, Roblox.placeUri(placeId, jobId))) a.toast("Roblox didn't take the link. Is Roblox installed?")
    }

    /** Closes Roblox first when that option is on and there is a way to do it. */
    private fun beforeJoin(go: () -> Unit) {
        val m = a.method()
        if (!a.prefs.restartBeforeJoin || m == Method.MANUAL) {
            go()
            return
        }
        a.background({ Writer.forceStop(m).also { Thread.sleep(500) } }) { go() }
    }

    private fun lookUp() {
        val t = parsed() ?: return
        if (t !is Roblox.Target.Place) {
            a.toast("Private server and share links open straight in Roblox: tap Join")
            return
        }
        result.removeAllViews()
        result.addView(ui.caption("Looking up place ${t.placeId}…").apply { setPadding(0, ui.dp(12), 0, 0) })
        a.background({ Roblox.lookup(t.placeId) }) { r ->
            result.removeAllViews()
            r.onSuccess { g ->
                result.addView(ui.space(12))
                result.addView(gameRow(g, compact = false))
            }.onFailure {
                result.addView(ui.text("Couldn't look it up: ${it.message}", 13f, C.bad).apply { setPadding(0, ui.dp(12), 0, 0) })
            }
        }
    }

    private fun gameRow(g: Roblox.Game, compact: Boolean): View {
        val r = ui.hbox().apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
        val icon = ImageView(a).apply {
            background = ui.shape(C.surface2, 12f)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val size = ui.dp(if (compact) 48 else 60)
        r.addView(icon, LinearLayout.LayoutParams(size, size))
        a.background({ Roblox.icon(a, g) }) { b -> b.getOrNull()?.let { icon.setImageBitmap(it) } }

        val t = ui.vbox().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        t.addView(ui.text(g.name.ifBlank { "Place ${g.placeId}" }, 15f, C.text, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        val sub = buildList {
            if (g.creator.isNotBlank()) add("by ${g.creator}")
            if (!compact) add("${NumberFormat.getIntegerInstance().format(g.playing)} playing")
            add("place ${g.placeId}")
        }.joinToString(" · ")
        t.addView(ui.caption(sub).apply { setPadding(0, ui.dp(2), 0, 0) })
        r.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))

        if (compact) {
            r.background = ui.pressable(0x00000000, 12f)
            r.setOnClickListener { join(g.placeId, null) }
            r.setOnLongClickListener {
                a.dialog("Remove ${g.name}?", "Takes it off your saved games.")
                    .setPositiveButton("Remove") { _, _ -> a.favorites.remove(g.placeId); renderFavorites() }
                    .setNegativeButton("Cancel", null).show()
                true
            }
            r.addView(ui.text("Join", 14f, C.accent, bold = true))
            return r
        }

        val box = ui.vbox()
        box.addView(r)
        val saved = a.favorites.contains(g.placeId)
        box.addView(ui.row(
            ui.button("Join", Ui.Kind.Primary) { join(g.placeId, job.text.toString().trim().ifBlank { null }) },
            ui.button(if (saved) "Saved" else "Save", Ui.Kind.Secondary) { v ->
                a.favorites.add(g)
                (v as TextView).text = "Saved"
                renderFavorites()
            },
            topGap = 4,
        ))
        return box
    }

    private fun renderFavorites() {
        favBox.removeAllViews()
        val all = a.favorites.all()
        if (all.isEmpty()) {
            favBox.addView(ui.body("Look a game up and tap Save. Tap a saved game to join it, hold it to remove it.").apply {
                setPadding(0, ui.dp(6), 0, 0)
            })
            return
        }
        all.forEachIndexed { i, g ->
            if (i > 0) favBox.addView(ui.divider())
            favBox.addView(gameRow(g, compact = true))
        }
    }
}
