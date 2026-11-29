package app.nightstrap

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

interface Page {
    val view: View
    fun refresh()
}

class MainActivity : AppCompatActivity() {
    lateinit var ui: Ui
    lateinit var store: FlagStore
    lateinit var prefs: Prefs
    lateinit var favorites: Favorites

    private lateinit var content: FrameLayout
    private lateinit var modePill: TextView
    private lateinit var tabBar: LinearLayout
    private val tabs = ArrayList<Pair<ImageView, TextView>>()
    private lateinit var pages: List<Page>
    private var current = 0

    private val binderReceived = Shizuku.OnBinderReceivedListener { runOnUiThread { refreshAll() } }
    private val binderDead = Shizuku.OnBinderDeadListener { runOnUiThread { refreshAll() } }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refreshAll() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ui = Ui(this)
        store = FlagStore(this)
        prefs = Prefs(this)
        favorites = Favorites(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.bg)
        }

        val header = ui.hbox().apply { setPadding(ui.dp(20), ui.dp(14), ui.dp(16), ui.dp(8)) }
        val titles = ui.vbox()
        titles.addView(ui.text("Nightstrap", 22f, C.text, bold = true))
        titles.addView(ui.caption("Roblox flags and launcher for Android"))
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        modePill = ui.badge("", C.text3)
        modePill.setOnClickListener { showTab(2) }
        header.addView(modePill)
        root.addView(header)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))

        tabBar = ui.hbox().apply {
            setBackgroundColor(C.surface)
            setPadding(0, ui.dp(6), 0, ui.dp(6))
        }
        listOf(
            Triple("Flags", R.drawable.ic_tab_flags, 0),
            Triple("Launch", R.drawable.ic_tab_launch, 1),
            Triple("Setup", R.drawable.ic_tab_setup, 2),
        ).forEach { (label, icon, index) ->
            val tab = ui.vbox().apply {
                gravity = Gravity.CENTER
                background = ui.pressable(0x00000000, 14f)
                setPadding(0, ui.dp(4), 0, ui.dp(4))
                setOnClickListener { showTab(index) }
            }
            val img = ImageView(this).apply { setImageResource(icon) }
            val txt = ui.text(label, 12f, C.text3, bold = true).apply { gravity = Gravity.CENTER }
            tab.addView(img, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
            tab.addView(txt)
            tabs += img to txt
            tabBar.addView(tab, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        root.addView(tabBar)
        setContentView(root)

        // Edge to edge: pad for the bars, and hide the tabs while the keyboard is up.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeUp = ime.bottom > bars.bottom
            v.setPadding(bars.left, bars.top, bars.right, if (imeUp) ime.bottom else 0)
            tabBar.visibility = if (imeUp) View.GONE else View.VISIBLE
            tabBar.setPadding(0, ui.dp(6), 0, ui.dp(6) + bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        pages = listOf(FlagsPage(this), LaunchPage(this), SetupPage(this))

        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)

        showTab(savedInstanceState?.getInt("tab") ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", current)
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        super.onDestroy()
    }

    fun showTab(i: Int) {
        current = i
        content.removeAllViews()
        val page = pages[i]
        (page.view.parent as? FrameLayout)?.removeView(page.view)
        content.addView(page.view, FrameLayout.LayoutParams(MATCH, MATCH))
        tabs.forEachIndexed { n, (img, txt) ->
            val c = if (n == i) C.accent else C.text3
            img.imageTintList = ColorStateList.valueOf(c)
            txt.setTextColor(c)
        }
        page.refresh()
        updatePill()
    }

    fun refreshAll() {
        if (!::pages.isInitialized) return
        updatePill()
        pages[current].refresh()
    }

    fun method(): Method = Writer.resolve(prefs)

    private fun updatePill() {
        val m = method()
        val (label, color) = when (m) {
            Method.SHIZUKU -> (if (Shiz.uid() == 0) "Shizuku · root" else "Shizuku") to C.good
            Method.ROOT -> "Root" to C.good
            else -> "Manual" to C.warn
        }
        modePill.text = label
        modePill.setTextColor(color)
        modePill.background = ui.shape((color and 0x00FFFFFF) or 0x22000000, 999f)
    }

    // ---- shared helpers

    fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        thread(name = "nightstrap-work") {
            val r = runCatching(work)
            runOnUiThread { if (!isFinishing && !isDestroyed) done(r) }
        }
    }

    fun dialog(title: String, message: CharSequence? = null, view: View? = null): AlertDialog.Builder =
        AlertDialog.Builder(this, R.style.Theme_Nightstrap_Dialog).setTitle(title).apply {
            if (message != null) setMessage(message)
            if (view != null) setView(view)
        }

    fun toast(s: CharSequence) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    fun copy(label: String, text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        toast("Copied")
    }

    fun clipboardText(): String? = runCatching {
        getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
    }.getOrNull()

    fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "ClientAppSettings.json"))
    }

    // ---- actions used by more than one page

    /** Writes the flags; with [restart], closes Roblox and opens it again so they load. */
    fun applyFlags(restart: Boolean) {
        val m = method()
        val json = store.toJson()
        if (m == Method.MANUAL) {
            showManual(json)
            return
        }
        background({
            val w = Writer.write(m, json)
            if (w.ok && restart) Writer.forceStop(m)
            w
        }) { r ->
            val w = r.getOrElse { Exec.fail(it.message ?: it.javaClass.simpleName) }
            if (w.ok) {
                prefs.markApplied(store.fingerprint(), Roblox.versionCode(this))
                if (restart) {
                    if (!Roblox.launch(this)) toast("Flags written, but Roblox isn't installed")
                } else {
                    toast("Flags written. Restart Roblox to load them.")
                }
            } else {
                dialog("Couldn't write the flags", w.text.ifBlank { "Exit code ${w.code}" })
                    .setPositiveButton("OK", null).show()
            }
            refreshAll()
        }
    }

    fun restartRoblox() {
        val m = method()
        if (m == Method.MANUAL) {
            dialog(
                "Close Roblox first",
                "Without Shizuku or root, Nightstrap can't close Roblox for you. Swipe it away in recent apps, then open it again.",
            ).setPositiveButton("Open Roblox") { _, _ -> Roblox.launch(this) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        background({ Writer.forceStop(m).also { Thread.sleep(400) } }) { r ->
            val e = r.getOrNull()
            if (e?.ok != true) toast(e?.text?.ifBlank { null } ?: "Couldn't close Roblox")
            if (!Roblox.launch(this)) toast("Roblox isn't installed")
        }
    }

    fun showManual(json: String) {
        val file = runCatching { Writer.manualFile(this, json) }.getOrNull()
        val cmd = file?.let { Writer.adbCommand(it) }
        val box = ui.vbox(20, 4)
        box.addView(ui.body(
            "No Shizuku or root, so Nightstrap saved the file in its own folder. From a computer with adb, " +
                "run this to put it where Roblox looks, then restart Roblox:",
        ))
        box.addView(ui.space(10))
        box.addView(ui.output(cmd ?: "Couldn't save the file: storage unavailable"))
        box.addView(ui.space(10))
        box.addView(ui.caption("Shizuku does the same from the phone itself, without a computer. See the Setup tab."))
        dialog("Apply with adb", view = box)
            .setPositiveButton("Copy command") { _, _ -> if (cmd != null) copy("adb command", cmd) }
            .setNeutralButton("Share JSON") { _, _ -> share(json) }
            .setNegativeButton("Close", null)
            .show()
    }
}
