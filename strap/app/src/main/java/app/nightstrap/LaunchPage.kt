package app.nightstrap

import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.text.NumberFormat

/** Opening Roblox, joining games and servers, the server browser, saved and recent games. */
class LaunchPage(private val a: MainActivity) : Page {
    private val ui = a.ui
    private val list = ui.vbox(16, 8)
    override val view: View = ScrollView(a).apply { clipToPadding = false; addView(list) }
    private val recents = Recents(a)

    private lateinit var robloxLine: TextView
    private lateinit var input: EditText
    private lateinit var job: EditText
    private lateinit var result: LinearLayout
    private lateinit var favBox: LinearLayout
    private lateinit var recentBox: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchBox: LinearLayout
    private val naming = HashSet<Long>()

    init {
        build()
    }

    private fun build() {
        list.removeAllViews()

        val rc = ui.card(list, "Roblox", icon = R.drawable.ic_tab_roblox)
        robloxLine = ui.body("").apply { setPadding(0, ui.dp(4), 0, 0) }
        rc.addView(robloxLine)
        rc.addView(ui.row(
            ui.button("Play…", Ui.Kind.Primary) {
                a.startActivity(android.content.Intent(a, PlayActivity::class.java).putExtra("edit", true))
            },
            ui.button("Open Roblox", Ui.Kind.Secondary) { openRoblox() },
            ui.button("Restart", Ui.Kind.Secondary) { a.restartRoblox() },
        ))
        rc.addView(ui.caption("Play… is the startup screen. It's also an icon of its own: \"Play Roblox\".").apply { setPadding(0, ui.dp(8), 0, 0) })
        rc.addView(ui.space(4))
        rc.addView(ui.toggle(
            "Restart before joining",
            "Fresh start, so new flags load",
            a.prefs.restartBeforeJoin,
        ) { a.prefs.restartBeforeJoin = it })

        val jc = ui.card(list, "Join a game", "Place ID or any Roblox link", icon = R.drawable.ic_join)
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

        val sc = ui.card(list, "Search games", icon = R.drawable.ic_search)
        searchInput = ui.input("e.g. tower defense", type = InputType.TYPE_CLASS_TEXT).apply {
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ -> search(); true }
        }
        sc.addView(ui.space(8))
        sc.addView(searchInput)
        sc.addView(ui.row(ui.button("Search", Ui.Kind.Primary) { search() }))
        searchBox = ui.vbox()
        sc.addView(searchBox)

        val fc = ui.card(list, "Saved games", "Tap to join · hold for more", icon = R.drawable.ic_star)
        favBox = ui.vbox()
        fc.addView(favBox)

        val rcn = ui.card(list, "Recent", icon = R.drawable.ic_history)
        recentBox = ui.vbox()
        rcn.addView(recentBox)
        rcn.addView(ui.row(ui.button("Clear recent", Ui.Kind.Ghost) { recents.clear(); renderRecents() }, topGap = 4))

        renderFavorites()
        renderRecents()
    }

    override fun refresh() {
        if (!::robloxLine.isInitialized) return
        val info = Roblox.info(a)
        robloxLine.text = if (info == null) "Not installed. Get it from the Play Store first."
        else "Version ${info.versionName}"
        robloxLine.setTextColor(if (info == null) C.bad else C.text2)
        renderRecents()
    }

    private fun parsed(): Roblox.Target? {
        val t = Roblox.parse(input.text.toString())
        if (t == null) a.toast("That isn't a place ID or a Roblox link")
        return t
    }

    private fun joinInput() {
        when (val t = parsed() ?: return) {
            is Roblox.Target.Place -> join(t.placeId, job.text.toString().trim().ifBlank { t.jobId }, null)
            is Roblox.Target.Link -> prepared { if (!Roblox.open(a, t.uri)) a.toast("Roblox didn't take that link. Is Roblox installed?") }
        }
    }

    private fun openRoblox() = prepared { if (!Roblox.launch(a)) a.toast("Roblox isn't installed") }

    fun join(placeId: Long, jobId: String?, name: String?) = prepared {
        if (!Joiner.open(a, placeId, jobId, name)) a.toast("Roblox didn't take the link. Is Roblox installed?")
        else if (name.isNullOrBlank()) fillName(placeId)
    }

    /** Flags checked (and put back if needed), Roblox closed first if asked, then [go]. */
    private fun prepared(go: () -> Unit) {
        a.background({ Joiner.prepare(a) }) { r ->
            r.getOrNull()?.let { a.toast(it) }
            go()
            renderRecents()
        }
    }

    /** Recents joined by bare place ID get their name once the lookup answers. */
    private fun fillName(placeId: Long) {
        a.background({ Roblox.lookup(placeId) }) { r ->
            r.getOrNull()?.let { recents.setName(placeId, it.name); renderRecents() }
        }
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
                result.addView(gameCard(g))
            }.onFailure {
                result.addView(ui.text("Couldn't look it up: ${it.message}", 13f, C.bad).apply { setPadding(0, ui.dp(12), 0, 0) })
            }
        }
    }

    private fun iconView(g: Roblox.Game, sizeDp: Int): ImageView {
        val icon = ImageView(a).apply {
            background = ui.shape(C.surface2, 12f)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp))
        }
        a.background({ Roblox.icon(a, g) }) { b -> b.getOrNull()?.let { icon.setImageBitmap(it) } }
        return icon
    }

    private fun gameHeader(g: Roblox.Game, compact: Boolean): LinearLayout {
        val r = ui.hbox().apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
        r.addView(iconView(g, if (compact) 48 else 60))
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
        return r
    }

    private fun search() {
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        searchBox.removeAllViews()
        searchBox.addView(ui.caption("Searching…").apply { setPadding(0, ui.dp(10), 0, 0) })
        a.background({ Roblox.search(q) }) { r ->
            searchBox.removeAllViews()
            val hits = r.getOrElse {
                searchBox.addView(ui.text("Search failed: ${it.message}", 13f, C.bad).apply { setPadding(0, ui.dp(10), 0, 0) })
                return@background
            }
            if (hits.isEmpty()) {
                searchBox.addView(ui.body("Nothing found for \"$q\".").apply { setPadding(0, ui.dp(10), 0, 0) })
                return@background
            }
            searchBox.addView(ui.space(6))
            hits.forEachIndexed { i, h ->
                if (i > 0) searchBox.addView(ui.divider())
                val row = ui.hbox().apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) }
                row.addView(iconView(h.game, 44))
                val t = ui.vbox().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
                t.addView(ui.text(h.game.name, 14.5f, C.text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                val sub = listOfNotNull(
                    "${compact(h.game.playing)} playing",
                    h.likePct?.let { "$it% likes" },
                    h.game.creator.ifBlank { null },
                ).joinToString(" · ")
                t.addView(ui.caption(sub).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                row.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
                row.addView(ui.text("Open", 14f, C.accent, bold = true))
                row.background = ui.pressable(0x00000000, 12f)
                row.setOnClickListener { gameDialog(h.game) }
                searchBox.addView(row)
            }
        }
    }

    private fun gameDialog(g: Roblox.Game) {
        val box = ui.vbox(20, 4)
        box.addView(gameCard(g))
        a.dialog(g.name, view = ScrollView(a).apply { addView(box) }).setNegativeButton("Close", null).show()
    }

    private fun compact(n: Long): String = when {
        n >= 1_000_000_000 -> "%.1fB".format(n / 1e9)
        n >= 1_000_000 -> "%.1fM".format(n / 1e6)
        n >= 10_000 -> "%.0fK".format(n / 1e3)
        n >= 1_000 -> "%.1fK".format(n / 1e3)
        else -> n.toString()
    }

    private fun gameCard(g: Roblox.Game): View {
        val box = ui.vbox()
        box.addView(gameHeader(g, compact = false))
        val details = ui.caption("").apply { visibility = View.GONE; setPadding(0, 0, 0, ui.dp(4)) }
        box.addView(details)
        if (g.universeId > 0) {
            a.background({ Roblox.details(g.universeId) }) { r ->
                r.getOrNull()?.let { d ->
                    details.text = listOfNotNull(
                        d.likePct?.let { "$it% likes" },
                        "${compact(d.visits)} visits",
                        if (d.maxPlayers > 0) "${d.maxPlayers} per server" else null,
                        if (d.updated.isNotBlank()) "updated ${d.updated}" else null,
                    ).joinToString(" · ")
                    details.visibility = View.VISIBLE
                }
            }
        }
        val saved = a.favorites.contains(g.placeId)
        box.addView(ui.row(
            ui.button("Join", Ui.Kind.Primary) { join(g.placeId, job.text.toString().trim().ifBlank { null }, g.name) },
            ui.button("Best ping", Ui.Kind.Secondary) { joinBestPing(g) },
            topGap = 4,
        ))
        box.addView(ui.row(
            ui.button("Servers", Ui.Kind.Secondary) { servers(g) },
            ui.button(if (saved) "Saved" else "Save", Ui.Kind.Secondary) { v ->
                a.favorites.add(g)
                Shortcuts.update(a)
                (v as TextView).text = "Saved"
                renderFavorites()
            },
            topGap = 8,
        ))
        box.addView(ui.row(
            ui.button("Copy link", Ui.Kind.Ghost) { a.copy("Game link", Roblox.webUrl(g.placeId)) },
            ui.button("Share", Ui.Kind.Ghost) {
                a.startActivity(android.content.Intent.createChooser(
                    android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, "${g.name} ${Roblox.webUrl(g.placeId)}"),
                    g.name,
                ))
            },
            topGap = 4,
        ))
        return box
    }

    private fun gameMenu(g: Roblox.Game) {
        val items = arrayOf("Join", "Join lowest-ping server", "Servers", "Add to home screen", "Remove from saved")
        a.dialog(g.name.ifBlank { "Place ${g.placeId}" }).setItems(items) { _, i ->
            when (i) {
                0 -> join(g.placeId, null, g.name)
                1 -> joinBestPing(g)
                2 -> servers(g)
                3 -> if (!Shortcuts.pin(a, g)) a.toast("Your launcher doesn't take pinned shortcuts")
                4 -> {
                    a.favorites.remove(g.placeId)
                    Shortcuts.update(a)
                    renderFavorites()
                }
            }
        }.show()
    }

    /** Public servers, fullest or emptiest first, with ping and server FPS. */
    /** Public servers: fullest, emptiest, or lowest ping first. */
    private fun servers(g: Roblox.Game, startMode: Int = 0) {
        val box = ui.vbox(20, 4)
        val rows = ui.vbox()
        val status = ui.caption("Loading…").apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
        var mode = startMode
        var cursor: String? = null
        lateinit var more: TextView
        lateinit var d: AlertDialog

        fun row(s: Roblox.Server, best: Boolean): View {
            val sub = buildList {
                s.fps?.let { add("server %.0f fps".format(it)) }
                add(s.id.take(8))
            }.joinToString(" · ")
            val ping = s.ping
            val pingColor = when {
                ping == null -> C.text3
                ping < 80 -> C.good
                ping < 160 -> C.warn
                else -> C.bad
            }
            val trailing = ui.hbox()
            trailing.addView(ui.text(ping?.let { "$it ms" } ?: "–", 13.5f, pingColor, bold = true).apply { setPadding(0, 0, ui.dp(12), 0) })
            trailing.addView(ui.text("Join", 14f, C.accent, bold = true))
            return ui.listRow(
                (if (best) "★ " else "") + "${s.playing} / ${s.maxPlayers} players", sub, trailing,
                onClick = { d.dismiss(); join(g.placeId, s.id, g.name) },
                onLongClick = { a.copy("Server ID", s.id) },
            )
        }

        fun load(reset: Boolean) {
            if (reset) {
                rows.removeAllViews(); cursor = null
            }
            status.text = if (mode == 2) "Checking up to 100 servers…" else "Loading…"
            status.visibility = View.VISIBLE
            more.visibility = View.GONE
            if (mode == 2) {
                a.background({ Roblox.lowestPing(g.placeId) }) { r ->
                    r.onSuccess { list ->
                        status.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                        status.text = "No open public servers right now."
                        list.take(25).forEachIndexed { n, s -> rows.addView(row(s, n == 0)) }
                    }.onFailure {
                        status.text = "Couldn't load servers: ${it.message}"
                    }
                }
                return
            }
            a.background({ Roblox.servers(g.placeId, mode == 0, cursor) }) { r ->
                r.onSuccess { page ->
                    cursor = page.next
                    status.visibility = if (page.servers.isEmpty() && rows.childCount == 0) View.VISIBLE else View.GONE
                    status.text = "No open public servers right now."
                    for (s in page.servers) rows.addView(row(s, false))
                    more.visibility = if (cursor != null) View.VISIBLE else View.GONE
                }.onFailure {
                    status.text = "Couldn't load servers: ${it.message}"
                    status.visibility = View.VISIBLE
                }
            }
        }

        box.addView(ui.segmented(listOf("Fullest", "Emptiest", "Lowest ping"), mode) { i ->
            mode = i
            load(true)
        })
        box.addView(status)
        Motion.smooth(rows)
        box.addView(rows)
        more = ui.button("Load more", Ui.Kind.Ghost) { load(false) }
        box.addView(more)
        box.addView(ui.caption("Ping is each server's average for its players: a good guide to how close it is. Hold a server to copy its ID.").apply {
            setPadding(0, ui.dp(8), 0, 0)
        })
        d = a.dialog(g.name.ifBlank { "Place ${g.placeId}" }, view = ScrollView(a).apply { addView(box) })
            .setNegativeButton("Close", null).create()
        d.show()
        load(true)
    }

    /** Straight into the open server with the lowest ping. */
    private fun joinBestPing(g: Roblox.Game) {
        a.toast("Finding the lowest-ping server…")
        a.background({ Roblox.lowestPing(g.placeId).firstOrNull() }) { r ->
            val s = r.getOrNull()
            if (s == null) {
                a.toast(r.exceptionOrNull()?.message?.let { "Couldn't load servers: $it" } ?: "No open public servers right now")
            } else {
                a.toast("Joining a server at ${s.ping ?: "?"} ms")
                join(g.placeId, s.id, g.name)
            }
        }
    }

    private fun renderFavorites() {
        favBox.removeAllViews()
        val all = a.favorites.all()
        if (all.isEmpty()) {
            favBox.addView(ui.body("Look a game up and tap Save.").apply { setPadding(0, ui.dp(6), 0, 0) })
            return
        }
        all.forEachIndexed { i, g ->
            if (i > 0) favBox.addView(ui.divider())
            val r = gameHeader(g, compact = true)
            r.background = ui.pressable(0x00000000, 12f)
            r.setOnClickListener { join(g.placeId, null, g.name) }
            r.setOnLongClickListener { gameMenu(g); true }
            r.addView(ui.text("Join", 14f, C.accent, bold = true))
            favBox.addView(r)
        }
    }

    private fun renderRecents() {
        if (!::recentBox.isInitialized) return
        recentBox.removeAllViews()
        val all = recents.all()
        if (all.isEmpty()) {
            recentBox.addView(ui.body("Games you join from here show up here.").apply { setPadding(0, ui.dp(6), 0, 0) })
            return
        }
        all.take(8).forEachIndexed { i, r ->
            if (i > 0) recentBox.addView(ui.divider())
            val now = System.currentTimeMillis()
            val ago = if (now - r.at < 60_000) "Just now" else DateUtils.getRelativeTimeSpanString(r.at, now, DateUtils.MINUTE_IN_MILLIS)
            val sub = listOfNotNull(
                ago.toString(),
                r.where.ifBlank { null },
                if (r.jobId != null) "server ${r.jobId.take(8)}" else "place ${r.placeId}",
            ).joinToString(" · ")
            if (r.name.isBlank() && naming.add(r.placeId)) fillName(r.placeId)
            recentBox.addView(ui.listRow(
                r.name.ifBlank { "Place ${r.placeId}" }, sub,
                ui.text(if (r.jobId != null) "Rejoin server" else "Join", 14f, C.accent, bold = true),
                onClick = { join(r.placeId, r.jobId, r.name) },
                onLongClick = {
                    a.dialog(r.name.ifBlank { "Place ${r.placeId}" }).setItems(arrayOf("Join a new server", "Copy place ID")) { _, i ->
                        when (i) {
                            0 -> join(r.placeId, null, r.name)
                            1 -> a.copy("Place ID", r.placeId.toString())
                        }
                    }.show()
                },
            ))
        }
    }
}
