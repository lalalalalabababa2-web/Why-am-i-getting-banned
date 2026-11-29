package app.nightstrap

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

interface Page {
    val view: View
    fun refresh()
}

class MainActivity : AppCompatActivity() {
    companion object {
        const val TAB_FLAGS = 0
        const val TAB_LAUNCH = 1
        const val TAB_ROBLOX = 2
        const val TAB_OVERLAY = 3
        const val TAB_SETUP = 4
    }

    lateinit var ui: Ui
    lateinit var store: FlagStore
    lateinit var prefs: Prefs
    lateinit var favorites: Favorites

    private lateinit var content: FrameLayout
    private lateinit var modePill: TextView
    private lateinit var tabBar: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var indicator: View
    private val entered = HashSet<Int>()
    private val tabs = ArrayList<Pair<ImageView, TextView>>()
    private lateinit var pages: List<Page>
    private var current = 0
    private var startOverlayWhenAllowed = false

    private val binderReceived = Shizuku.OnBinderReceivedListener { runOnUiThread { refreshAll() } }
    private val binderDead = Shizuku.OnBinderDeadListener { runOnUiThread { refreshAll() } }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refreshAll() } }

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) writeBackup(uri)
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readBackup(uri)
    }
    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshAll() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        C.apply(
            dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO,
            amoled = prefs.theme == 3,
        )
        enableEdgeToEdge()
        ui = Ui(this)
        store = FlagStore(this)
        favorites = Favorites(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.bg)
        }

        val header = ui.hbox().apply { setPadding(ui.dp(18), ui.dp(12), ui.dp(16), ui.dp(10)) }
        header.addView(ui.iconChip(R.drawable.ic_moon, C.accent, 40))
        val titles = ui.vbox().apply { setPadding(ui.dp(12), 0, 0, 0) }
        titles.addView(ui.text("Nightstrap", 22f, C.text, bold = true).apply { letterSpacing = -0.01f })
        titles.addView(ui.caption("for Roblox"))
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        modePill = ui.badge("", C.text3)
        modePill.setOnClickListener { showTab(TAB_SETUP) }
        Motion.press(modePill)
        header.addView(modePill)
        root.addView(header)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Tab bar: a soft pill slides behind the active tab's icon.
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.surface)
            if (C.shadowCards) elevation = ui.dp(8).toFloat()
        }
        if (!C.shadowCards) tabBar.addView(View(this).apply { setBackgroundColor(C.border) }, LinearLayout.LayoutParams(MATCH, 1))
        val bar = FrameLayout(this)
        indicator = View(this).apply { background = ui.shape(blend(C.surface, C.accent, if (C.dark) 0.20f else 0.12f), 16f) }
        bar.addView(indicator, FrameLayout.LayoutParams(ui.dp(58), ui.dp(32)).apply { topMargin = ui.dp(6) })
        tabRow = ui.hbox()
        bar.addView(tabRow, FrameLayout.LayoutParams(MATCH, WRAP))
        tabBar.addView(bar)
        listOf(
            "Flags" to R.drawable.ic_tab_flags,
            "Launch" to R.drawable.ic_tab_launch,
            "Roblox" to R.drawable.ic_tab_roblox,
            "Overlay" to R.drawable.ic_tab_overlay,
            "Setup" to R.drawable.ic_tab_setup,
        ).forEachIndexed { index, (label, icon) ->
            val tab = ui.vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, ui.dp(10), 0, ui.dp(4))
                setOnClickListener { showTab(index) }
                contentDescription = label
            }
            val img = ImageView(this).apply { setImageResource(icon) }
            val txt = ui.text(label, 11.5f, C.text3, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(6), 0, 0)
            }
            tab.addView(img, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
            tab.addView(txt)
            tabs += img to txt
            tabRow.addView(tab, LinearLayout.LayoutParams(0, WRAP, 1f))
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
            tabBar.setPadding(0, 0, 0, ui.dp(4) + bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        pages = listOf(FlagsPage(this), LaunchPage(this), RobloxPage(this), OverlayPage(this), SetupPage(this))

        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)

        showTab(savedInstanceState?.getInt("tab") ?: intent.getIntExtra("tab", 0))
        Shortcuts.update(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra("tab")) showTab(intent.getIntExtra("tab", 0))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", current)
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        if (startOverlayWhenAllowed && Settings.canDrawOverlays(this)) {
            startOverlayWhenAllowed = false
            startOverlay()
        }
        // Keep flags applied: puts the file back if it went missing or Roblox updated.
        background({
            Shiz.awaitBinder(this, 800)
            if (!Shiz.granted() && Adb.paired(this) && !Adb.connected()) {
                if (Adb.connect(this)) runOnUiThread { refreshAll() }
            }
            // Changes a killed overlay left behind; while it runs, it owns them.
            if (!OverlayService.running) PlayAutomations(this).recover(Writer.resolve(prefs))
            Writer.ensureApplied(this, prefs)
        }) { r ->
            r.getOrNull()?.let { toast(it); refreshAll() }
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        super.onDestroy()
    }

    fun showTab(i: Int) {
        val changed = i.coerceIn(0, pages.size - 1) != current || content.childCount == 0
        current = i.coerceIn(0, pages.size - 1)
        content.removeAllViews()
        val page = pages[current]
        (page.view.parent as? FrameLayout)?.removeView(page.view)
        content.addView(page.view, FrameLayout.LayoutParams(MATCH, MATCH))
        tabs.forEachIndexed { n, (img, txt) ->
            val c = if (n == current) C.accent else C.text3
            img.imageTintList = ColorStateList.valueOf(c)
            txt.setTextColor(c)
        }
        moveIndicator(animate = changed && indicator.width > 0)
        page.refresh()
        updatePill()
        // First visit: cards rise in one by one. Later visits: a quick fade.
        if (entered.add(current)) Motion.enter(cardsOf(page.view)) else if (changed) Motion.pageIn(page.view)
    }

    private fun moveIndicator(animate: Boolean) {
        val tab = tabRow.getChildAt(current) ?: return
        if (tab.width == 0 || indicator.width == 0) {
            tabRow.post { moveIndicator(false) }
            return
        }
        val x = tab.left + (tab.width - indicator.width) / 2f
        if (animate) {
            indicator.animate().translationX(x).setDuration(300)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.0f)).start()
        } else {
            indicator.translationX = x
        }
    }

    /** The cards of a page: the children of the first scrolling list in it. */
    private fun cardsOf(v: View): List<View> {
        fun find(x: View): android.widget.ScrollView? = when (x) {
            is android.widget.ScrollView -> x
            is android.view.ViewGroup -> (0 until x.childCount).firstNotNullOfOrNull { find(x.getChildAt(it)) }
            else -> null
        }
        val list = find(v)?.getChildAt(0) as? android.view.ViewGroup ?: return emptyList()
        return (0 until list.childCount).map { list.getChildAt(it) }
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
            Method.ADB -> "Built-in" to C.good
            Method.ROOT -> "Root" to C.good
            else -> "Manual" to C.warn
        }
        modePill.text = "●  $label"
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
                val profiles = Profiles(this)
                val label = profiles.active?.takeIf { profiles.get(it)?.trim() == json.trim() } ?: "Custom"
                prefs.markApplied(store.fingerprint(), Roblox.versionCode(this), json, label)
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
                "Without access, Nightstrap can't close Roblox for you. Swipe it away in recent apps, then open it again. (Pair Wireless debugging on the Setup tab to fix that.)",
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
            "No access yet, so Nightstrap saved the file in its own folder. Easiest fix: pair Wireless debugging on the Setup tab, no computer needed. Or from a computer with adb, " +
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

    // ---- overlay

    fun toggleOverlay() {
        if (OverlayService.running) {
            OverlayService.stop(this)
            content.postDelayed({ refreshAll() }, 300)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startOverlayWhenAllowed = true
            requestOverlayPermission()
            return
        }
        startOverlay()
    }

    private fun startOverlay() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestNotifications()
        }
        OverlayService.start(this)
        content.postDelayed({ refreshAll() }, 300)
    }

    fun requestOverlayPermission() {
        toast("Allow Nightstrap to display over other apps")
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // ---- backup

    fun exportBackup() {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        exportLauncher.launch("nightstrap-backup-$day.json")
    }

    fun importBackup() = importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))

    private fun writeBackup(uri: Uri) {
        val text = Backup.export(this)
        background({ contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) } }) { r ->
            toast(if (r.isSuccess) "Backup saved" else "Couldn't save: ${r.exceptionOrNull()?.message}")
        }
    }

    private fun readBackup(uri: Uri) {
        background({ contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }) { r ->
            val text = r.getOrElse {
                toast("Couldn't read it: ${it.message}")
                return@background
            }
            dialog("Restore this backup?", "Replaces your flags, profiles, saved games, sessions and settings with the ones in the file.")
                .setPositiveButton("Restore") { _, _ ->
                    runCatching { Backup.import(this, text) }
                        .onSuccess {
                            toast("Restored $it settings")
                            App.applyTheme(Prefs(this).theme)
                            recreate()
                        }
                        .onFailure { toast("Couldn't restore: ${it.message}") }
                }
                .setNegativeButton("Cancel", null).show()
        }
    }
}
