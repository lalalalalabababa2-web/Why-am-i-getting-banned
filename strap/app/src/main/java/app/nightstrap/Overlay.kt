package app.nightstrap

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the overlay shows and how it looks. */
class OverlaySettings(ctx: Context) {
    private val p = ctx.getSharedPreferences("overlay", Context.MODE_PRIVATE)

    companion object {
        /** key to label, in the order they appear on the panel. */
        val STATS = listOf(
            "fps" to "FPS", "low" to "1% low", "graph" to "Frame graph", "cpu" to "CPU", "rcpu" to "Roblox CPU",
            "rram" to "Roblox RAM", "ram" to "Free RAM", "ctemp" to "CPU temp", "gtemp" to "GPU temp",
            "btemp" to "Battery temp", "batt" to "Battery", "clock" to "Clock", "session" to "Session time",
            "server" to "Server location",
        )
        val DEFAULT = setOf("fps", "low", "graph", "cpu", "rram", "ctemp", "batt", "server")
        val HEAT = listOf(0, 42, 45, 48)
    }

    /** Off: the service still tracks sessions, server location and automations, with no panel. */
    var showPanel: Boolean
        get() = p.getBoolean("showPanel", true)
        set(v) = p.edit().putBoolean("showPanel", v).apply()

    var dnd: Boolean
        get() = p.getBoolean("dnd", false)
        set(v) = p.edit().putBoolean("dnd", v).apply()

    var maxRefresh: Boolean
        get() = p.getBoolean("maxRefresh", false)
        set(v) = p.edit().putBoolean("maxRefresh", v).apply()

    var killBackground: Boolean
        get() = p.getBoolean("killBackground", false)
        set(v) = p.edit().putBoolean("killBackground", v).apply()

    /** CPU °C that triggers a heat warning; 0 = off. */
    var heatLimit: Int
        get() = p.getInt("heatLimit", 0)
        set(v) = p.edit().putInt("heatLimit", v).apply()

    var summaryNotice: Boolean
        get() = p.getBoolean("summaryNotice", true)
        set(v) = p.edit().putBoolean("summaryNotice", v).apply()

    var serverNotice: Boolean
        get() = p.getBoolean("serverNotice", true)
        set(v) = p.edit().putBoolean("serverNotice", v).apply()

    var shown: Set<String>
        get() = p.getStringSet("shown", DEFAULT)!!.toSet()
        set(v) = p.edit().putStringSet("shown", v).apply()

    /** 0 small, 1 medium, 2 large. */
    var size: Int
        get() = p.getInt("size", 1)
        set(v) = p.edit().putInt("size", v).apply()

    /** 30..100 percent. */
    var opacity: Int
        get() = p.getInt("opacity", 90)
        set(v) = p.edit().putInt("opacity", v).apply()

    /** Touches go through to the game; the panel can't be moved or tapped. */
    var locked: Boolean
        get() = p.getBoolean("locked", false)
        set(v) = p.edit().putBoolean("locked", v).apply()

    var hideOutsideRoblox: Boolean
        get() = p.getBoolean("hideOutsideRoblox", true)
        set(v) = p.edit().putBoolean("hideOutsideRoblox", v).apply()

    var disableAnimations: Boolean
        get() = p.getBoolean("disableAnimations", false)
        set(v) = p.edit().putBoolean("disableAnimations", v).apply()

    var boostPriority: Boolean
        get() = p.getBoolean("boostPriority", false)
        set(v) = p.edit().putBoolean("boostPriority", v).apply()

    var performanceMode: Boolean
        get() = p.getBoolean("performanceMode", false)
        set(v) = p.edit().putBoolean("performanceMode", v).apply()

    /** Percentage to lower resolution to while playing; 0 = don't touch. */
    var lowerResolution: Int
        get() = p.getInt("lowerResolution", 0)
        set(v) = p.edit().putInt("lowerResolution", v).apply()

    var keepScreenOn: Boolean
        get() = p.getBoolean("keepScreenOn", false)
        set(v) = p.edit().putBoolean("keepScreenOn", v).apply()

    /** Heads-up notifications sliding over the game. */
    var blockHeadsUp: Boolean
        get() = p.getBoolean("blockHeadsUp", false)
        set(v) = p.edit().putBoolean("blockHeadsUp", v).apply()

    /** Background Wi-Fi and Bluetooth scanning, a source of ping spikes. */
    var noScans: Boolean
        get() = p.getBoolean("noScans", false)
        set(v) = p.edit().putBoolean("noScans", v).apply()

    /** Reopens the last server when Roblox's process vanishes while it was on screen. */
    var rejoinAfterCrash: Boolean
        get() = p.getBoolean("rejoinAfterCrash", false)
        set(v) = p.edit().putBoolean("rejoinAfterCrash", v).apply()

    var compact: Boolean
        get() = p.getBoolean("compact", false)
        set(v) = p.edit().putBoolean("compact", v).apply()

    var x: Int
        get() = p.getInt("x", 24)
        set(v) = p.edit().putInt("x", v).apply()

    var y: Int
        get() = p.getInt("y", 120)
        set(v) = p.edit().putInt("y", v).apply()
}

/** Fixed colours for the panel: it sits over a game, so it is always dark and doesn't follow the theme. */
private object OC {
    const val bg = 0xE60D0E12.toInt()
    const val text = 0xFFECEEF4.toInt()
    const val dim = 0xFF8D93A3.toInt()
    const val good = 0xFF5EE0A0.toInt()
    const val warn = 0xFFF5C451.toInt()
    const val bad = 0xFFFF7A7A.toInt()
    const val graph = 0xFF9B8CFF.toInt()

    fun fps(v: Float) = when {
        v >= 55 -> good
        v >= 30 -> warn
        else -> bad
    }

    fun temp(v: Float) = when {
        v < 40 -> good
        v < 46 -> warn
        else -> bad
    }
}

/** Frame times as bars; the dashed lines mark 60 and 30 fps. */
private class FrameGraph(ctx: Context) : View(ctx) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OC.graph }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF; strokeWidth = 1.5f }
    private var ms: List<Float> = emptyList()

    fun set(v: List<Float>) {
        ms = v; invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = 50f // ms at the top of the graph
        for (mark in listOf(16.7f, 33.3f)) {
            val y = h - h * mark / top
            c.drawLine(0f, y, w, y, line)
        }
        if (ms.isEmpty()) return
        val bw = w / 90f
        ms.forEachIndexed { i, v ->
            val bh = (h * (v / top)).coerceIn(1f, h)
            bar.color = when {
                v <= 18.2f -> OC.good
                v <= 34f -> OC.warn
                else -> OC.bad
            }
            val x = w - (ms.size - i) * bw
            c.drawRect(x, h - bh, x + bw * 0.8f, h, bar)
        }
    }
}

/** The floating panel. Drag to move, tap to fold, hold to open Nightstrap. */
@SuppressLint("ViewConstructor")
internal class Panel(
    ctx: Context,
    private val settings: OverlaySettings,
    private val onTap: () -> Unit,
    private val onHold: () -> Unit,
    private val onMove: (dx: Int, dy: Int) -> Unit,
    private val onMoveEnd: () -> Unit,
) : LinearLayout(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val sp = when (settings.size) { 0 -> 11f; 2 -> 15f; else -> 13f }
    private val rows = HashMap<String, Pair<TextView, TextView>>()
    private val fpsText: TextView
    private val banner: TextView
    private var graph: FrameGraph? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())

    init {
        orientation = VERTICAL
        val pad = (8 * d).roundToInt()
        setPadding(pad, (6 * d).roundToInt(), pad, (6 * d).roundToInt())
        // Opacity is the background's only: the numbers stay solid and readable over any game.
        val bgAlpha = (settings.opacity.coerceIn(0, 100) * 255 / 100)
        background = GradientDrawable().apply { setColor((OC.bg and 0x00FFFFFF) or (bgAlpha shl 24)); cornerRadius = 12 * d }
        val shown = settings.shown
        banner = tv(sp * 0.9f, bold = true).apply { setTextColor(OC.graph); visibility = GONE }
        addView(banner, LayoutParams(WRAP, WRAP))
        fpsText = tv(sp * 1.25f, bold = true).apply { text = "– FPS" }
        // WRAP_CONTENT children: a MATCH_PARENT one wouldn't count toward the panel's width.
        if ("fps" in shown || "low" in shown) addView(fpsText, LayoutParams(WRAP, WRAP))
        if (!settings.compact) {
            if ("graph" in shown) {
                graph = FrameGraph(ctx).also {
                    addView(it, LayoutParams((120 * d * sp / 13f).roundToInt(), (28 * d * sp / 13f).roundToInt()).apply {
                        topMargin = (3 * d).roundToInt(); bottomMargin = (3 * d).roundToInt()
                    })
                }
            }
            for ((key, _) in OverlaySettings.STATS) {
                if (key in setOf("fps", "low", "graph") || key !in shown) continue
                val row = LinearLayout(ctx).apply { orientation = HORIZONTAL }
                val label = tv(sp * 0.92f).apply {
                    setTextColor(OC.dim)
                    minWidth = (76 * d * sp / 13f).roundToInt()
                    text = LABELS[key]
                }
                val value = tv(sp, bold = true)
                row.addView(label)
                row.addView(value)
                rows[key] = label to value
                addView(row, LayoutParams(WRAP, WRAP))
            }
        }
    }

    private fun tv(size: Float, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(OC.text)
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        isSingleLine = true
        setShadowLayer(2f, 0f, 1f, 0xAA000000.toInt())
    }

    private fun line(key: String, value: String?, color: Int = OC.text) {
        val t = rows[key]?.second ?: return
        t.text = value ?: "–"
        t.setTextColor(if (value == null) OC.dim else color)
    }

    private companion object {
        val LABELS = mapOf(
            "cpu" to "CPU", "rcpu" to "Roblox", "rram" to "Rbx RAM", "ram" to "Free RAM", "ctemp" to "CPU temp",
            "gtemp" to "GPU temp", "btemp" to "Batt temp", "batt" to "Battery", "clock" to "Time", "session" to "Session", "server" to "Server",
        )
    }

    fun render(s: Stats, sessionStart: Long, status: String? = null, hot: Boolean = false) {
        banner.text = status ?: ""
        banner.visibility = if (status == null) GONE else VISIBLE
        val shown = settings.shown
        val f = s.fps
        val head = StringBuilder()
        if ("fps" in shown) head.append(if (f != null) "${f.roundToInt()} FPS" else "– FPS")
        if ("low" in shown && s.low1 != null) head.append(if (head.isEmpty()) "" else "  ").append("1%: ${s.low1.roundToInt()}")
        fpsText.text = head
        fpsText.setTextColor(if (f != null) OC.fps(f) else OC.dim)
        graph?.set(s.frameTimes)

        line("cpu", s.cpu?.let { "${it.roundToInt()}%" })
        line("rcpu", s.robloxCpu?.let { "${it.roundToInt()}%" })
        line("rram", s.robloxRamMb?.let { "$it MB" })
        line("ram", if (s.ramTotalMb > 0) "%.1f / %.1f GB".format(s.ramFreeMb / 1024f, s.ramTotalMb / 1024f) else null)
        line("ctemp", s.cpuTemp?.let { "%.1f °C".format(it) + if (hot) " !" else "" }, s.cpuTemp?.let { OC.temp(it) } ?: OC.text)
        line("gtemp", s.gpuTemp?.let { "%.1f °C".format(it) }, s.gpuTemp?.let { OC.temp(it) } ?: OC.text)
        line("btemp", s.batteryTemp?.let { "%.1f °C".format(it) }, s.batteryTemp?.let { OC.temp(it) } ?: OC.text)
        line("batt", s.batteryPct?.let { "$it%" + if (s.charging) " ⚡" else "" })
        line("clock", DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()))
        line("session", if (sessionStart > 0) elapsed(System.currentTimeMillis() - sessionStart) else null)
        val where = s.serverWhere
        line("server", where ?: if (s.robloxRunning == true) "looking…" else null, if (where == null) OC.dim else OC.text)
    }

    private fun elapsed(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    // ---- touch: drag, tap, hold
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var held = false
    private val hold = Runnable { held = true; onHold() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY
                dragging = false; held = false
                handler.postDelayed(hold, 600)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) {
                    dragging = true
                    handler.removeCallbacks(hold)
                }
                if (dragging) {
                    onMove((e.rawX - lastX).roundToInt(), (e.rawY - lastY).roundToInt())
                    lastX = e.rawX; lastY = e.rawY
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(hold)
                if (dragging) onMoveEnd() else if (!held) onTap()
            }
            MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(hold)
        }
        return true
    }
}

/**
 * The performance overlay: a foreground service that keeps a panel over other apps and feeds it
 * from [StatsSampler]. It also saves play sessions, runs the while-playing automations and
 * benchmarks, says which server you joined, and puts the flags back after a Roblox update.
 */
class OverlayService : Service() {
    companion object {
        const val CHANNEL = "overlay"
        const val CHANNEL_INFO = "info"
        private const val NOTIFICATION = 7
        private const val NOTE_SERVER = 8
        private const val NOTE_SUMMARY = 9
        private const val NOTE_HEAT = 10
        private const val NOTE_BENCH = 11
        private const val NOTE_CRASH = 12
        const val ACTION_STOP = "app.nightstrap.overlay.STOP"
        const val ACTION_REFRESH = "app.nightstrap.overlay.REFRESH"
        const val ACTION_RESTART_ROBLOX = "app.nightstrap.overlay.RESTART_ROBLOX"
        const val ACTION_BENCHMARK = "app.nightstrap.overlay.BENCHMARK"

        @Volatile
        var running = false
            private set

        /** A benchmark is writing its own flags; keep-applied stays out of the way. */
        @Volatile
        var benchmarking = false
            private set

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, OverlayService::class.java))

        /** Rebuild the panel after a settings change. Only from the foreground (the app's own screens). */
        fun refresh(ctx: Context) {
            if (running) ctx.startService(Intent(ctx, OverlayService::class.java).setAction(ACTION_REFRESH))
        }

        fun benchmark(ctx: Context, plan: Bench.Plan) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, OverlayService::class.java).setAction(ACTION_BENCHMARK).putExtra("plan", plan.toJson()),
        )

        fun createChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Performance overlay", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the overlay is on"
                setShowBadge(false)
            })
            nm.createNotificationChannel(NotificationChannel(CHANNEL_INFO, "Sessions and servers", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Which server you joined, session summaries, heat warnings, benchmark results"
                setShowBadge(false)
            })
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var settings: OverlaySettings
    private val main = Handler(Looper.getMainLooper())
    private var panel: Panel? = null
    private var params: WindowManager.LayoutParams? = null
    private var sampler: StatsSampler? = null
    private lateinit var tracker: SessionTracker
    private lateinit var automations: PlayAutomations
    private var last = Stats()
    private var hotTicks = 0
    private var heatWarned = false
    private var bench: BenchRunner? = null
    private var notedServer: String? = null
    /** Automations run here one at a time, in order, so an end can't overtake its begin. */
    private val autoThread = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var wasPlaying = false
    private var lastRejoin = 0L

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.data?.schemeSpecificPart != Roblox.PKG) return
            thread {
                val msg = Writer.ensureApplied(this@OverlayService, Prefs(this@OverlayService))
                if (msg != null) main.post { Toast.makeText(this@OverlayService, msg, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        settings = OverlaySettings(this)
        automations = PlayAutomations(this)
        tracker = SessionTracker(this, onBegin = ::sessionBegan, onEnd = ::sessionEnded)
        wm = getSystemService(WindowManager::class.java)
        createChannel(this)
        ServiceCompat.startForeground(
            this, NOTIFICATION, notification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Nightstrap to display over other apps first", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        showPanel()
        ContextCompat.registerReceiver(
            this, packageReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        if (!Shiz.granted() && Adb.paired(this)) thread(isDaemon = true) { Adb.connect(this) }
        sampler = StatsSampler(this, onJoin = { j, where -> main.post { joined(j, where) } }) { s -> main.post { onStats(s) } }
            .also { it.start() }
        thread { Writer.ensureApplied(this, Prefs(this)) }
        // A previous run killed mid-game leaves its changes; put them back before anything else.
        autoThread.execute { automations.recover(Writer.resolve(Prefs(this))) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_REFRESH -> rebuildPanel()
            ACTION_RESTART_ROBLOX -> thread {
                val m = Writer.resolve(Prefs(this))
                if (m != Method.MANUAL) Writer.forceStop(m)
                Thread.sleep(400)
                main.post { Roblox.launch(this) }
            }
            ACTION_BENCHMARK -> intent.getStringExtra("plan")?.let { s ->
                if (bench == null) runCatching { Bench.Plan.from(s) }.getOrNull()?.let { startBench(it) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        bench?.cancel()
        sampler?.stop()
        tracker.finish()
        autoThread.shutdown()
        removePanel()
        runCatching { unregisterReceiver(packageReceiver) }
        super.onDestroy()
    }

    private fun onStats(s: Stats) {
        last = s
        tracker.onStats(s)
        bench?.tick(s)
        watchForCrash(s)

        // Heat: one warning per session after 15 s at or over the limit.
        val limit = settings.heatLimit
        val t = s.cpuTemp
        hotTicks = if (limit > 0 && t != null && t >= limit) hotTicks + 1 else 0
        if (hotTicks == 15 && !heatWarned) {
            heatWarned = true
            notify(NOTE_HEAT, "Your phone is running hot", "CPU at %.0f °C. A lighter preset (Smooth) or a lower render resolution cools it down.".format(t))
        }

        val p = panel ?: return
        val hide = bench == null && (!settings.showPanel || (settings.hideOutsideRoblox && s.robloxOnScreen == false))
        p.visibility = if (hide) View.GONE else View.VISIBLE
        if (!hide) p.render(s, tracker.startedAt, bench?.status(), hotTicks >= 15)
    }

    private fun joined(j: Roblox.Join, where: String?) {
        if (j.jobId != null && where == null) lastJoinAt = System.currentTimeMillis()
        Recents(this).noteJoin(j, where)
        if (where != null && where != notedServer && settings.serverNotice && bench == null) {
            notedServer = where
            notify(NOTE_SERVER, "Server in $where", "Roblox joined a server in $where.")
        }
    }

    private fun sessionBegan() {
        heatWarned = false
        hotTicks = 0
        notedServer = null
        if (bench != null) return
        val m = Writer.resolve(Prefs(this))
        autoThread.execute {
            val msg = automations.begin(m)
            if (msg != null) main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun sessionEnded(s: Session?) {
        val m = Writer.resolve(Prefs(this))
        runCatching { autoThread.execute { automations.end(m) } }.onFailure { thread { automations.end(m) } }
        if (s == null || !settings.summaryNotice || bench != null) return
        val parts = buildList {
            add(if (s.seconds >= 3600) "${s.seconds / 3600} h ${s.seconds / 60 % 60} min" else "${(s.seconds + 30) / 60} min")
            s.avgFps?.let { add("${it.roundToInt()} fps avg") }
            s.low1?.let { add("1% low ${it.roundToInt()}") }
            s.maxCpuTemp?.let { add("CPU max %.0f °C".format(it)) }
            s.batteryUsed?.let { add("-$it% battery") }
        }
        notify(NOTE_SUMMARY, "Session over" + if (s.where.isNotBlank()) " · ${s.where}" else "", parts.joinToString(" · "))
    }

    /**
     * Roblox's process gone while it was on screen is a crash: leaving it goes through the home
     * screen or recents first, and Nightstrap's own force-stops are noted. Rejoins the last server.
     */
    private fun watchForCrash(s: Stats) {
        val running = s.robloxRunning ?: return
        val playing = running && s.robloxOnScreen == true
        val now = System.currentTimeMillis()
        if (wasPlaying && !running && bench == null && settings.rejoinAfterCrash &&
            now - Writer.lastForceStop > 15_000 && now - lastRejoin > 90_000
        ) {
            lastRejoin = now
            val r = Recents(this).all().firstOrNull()?.takeIf { now - it.at < 3 * 3_600_000L }
            notify(NOTE_CRASH, "Roblox closed unexpectedly", if (r != null) "Rejoining ${r.name.ifBlank { "your last game" }}…" else "Opening Roblox again…")
            main.postDelayed({
                if (r == null || !Roblox.open(this, Roblox.placeUri(r.placeId, r.jobId))) Roblox.launch(this)
            }, 2500)
        }
        wasPlaying = playing
    }

    private fun notify(id: Int, title: String, text: String) {
        val open = PendingIntent.getActivity(
            this, id, Intent(this, MainActivity::class.java).putExtra("tab", MainActivity.TAB_OVERLAY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            getSystemService(NotificationManager::class.java).notify(
                id,
                NotificationCompat.Builder(this, CHANNEL_INFO)
                    .setSmallIcon(R.drawable.ic_tab_overlay)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    // ---- benchmark

    private fun startBench(plan: Bench.Plan) {
        val m = Writer.resolve(Prefs(this))
        if (m == Method.MANUAL) {
            Toast.makeText(this, "A benchmark needs access (Setup tab)", Toast.LENGTH_LONG).show()
            return
        }
        benchmarking = true
        bench = BenchRunner(plan, m)
        rebuildPanel()
        Toast.makeText(this, "Benchmark started. Leave the phone alone until it's done.", Toast.LENGTH_LONG).show()
    }

    /**
     * Per setup: write its flags, close Roblox, open the game by deep link, wait until Roblox says it
     * joined (or the game has been on screen 20 s), let it settle 10 s, then measure.
     */
    private inner class BenchRunner(private val plan: Bench.Plan, private val m: Method) {
        private var i = 0
        private var phase = "start"
        private var since = System.currentTimeMillis()
        private var launchedAt = 0L
        private var joinedAt = 0L
        private var onScreenTicks = 0
        private var fpsSum = 0.0
        private var fpsN = 0
        private var cpuSum = 0.0
        private var cpuN = 0
        private var maxTemp: Float? = null
        private var low: Float? = null
        private val results = ArrayList<Bench.Result>()
        private val joinSeenAt get() = lastJoinAt

        fun status(): String {
            val n = "${i + 1}/${plan.setups.size} ${plan.setups.getOrNull(i)?.label ?: ""}"
            val secs = ((System.currentTimeMillis() - since) / 1000).toInt()
            return when (phase) {
                "busy", "start" -> "BENCH $n · launching"
                "wait" -> "BENCH $n · loading ${secs}s"
                "warm" -> "BENCH $n · settling ${10 - secs}s"
                "measure" -> "BENCH $n · measuring ${plan.seconds - secs}s"
                else -> "BENCH $n"
            }
        }

        fun tick(s: Stats) {
            val now = System.currentTimeMillis()
            when (phase) {
                "start" -> {
                    phase = "busy"
                    val setup = plan.setups[i]
                    thread {
                        Writer.write(m, setup.json)
                        Writer.forceStop(m)
                        Thread.sleep(1500)
                        main.post {
                            launchedAt = System.currentTimeMillis()
                            Roblox.open(this@OverlayService, Roblox.placeUri(plan.placeId, null))
                            phase = "wait"; since = launchedAt; onScreenTicks = 0
                        }
                    }
                }
                "wait" -> {
                    val inGame = s.robloxOnScreen == true && s.fpsSource != null && (s.fps ?: 0f) > 1f
                    onScreenTicks = if (inGame) onScreenTicks + 1 else 0
                    val joined = joinSeenAt > launchedAt
                    if ((joined && inGame) || onScreenTicks >= 20) {
                        phase = "warm"; since = now
                    } else if (now - since > 120_000) {
                        record("Didn't get into the game within 2 minutes")
                    }
                }
                "warm" -> if (now - since >= 10_000) {
                    phase = "measure"; since = now
                    fpsSum = 0.0; fpsN = 0; cpuSum = 0.0; cpuN = 0; maxTemp = null; low = null
                }
                "measure" -> {
                    if (s.robloxOnScreen == false) {
                        record("Roblox left the screen during the test")
                        return
                    }
                    if (s.fpsSource != null) s.fps?.let { fpsSum += it; fpsN++ }
                    s.low1?.let { low = it }
                    s.cpu?.let { cpuSum += it; cpuN++ }
                    s.cpuTemp?.let { t -> if (t > (maxTemp ?: Float.NEGATIVE_INFINITY)) maxTemp = t }
                    if (now - since >= plan.seconds * 1000L) record(null)
                }
            }
        }

        private fun record(note: String?) {
            val setup = plan.setups[i]
            results += Bench.Result(
                setup.label, setup.json,
                if (fpsN > 0 && note == null) (fpsSum / fpsN).toFloat() else null,
                if (note == null) low else null,
                maxTemp, if (cpuN > 0) (cpuSum / cpuN).toFloat() else null, note,
            )
            i++
            if (i < plan.setups.size) {
                phase = "start"; since = System.currentTimeMillis()
            } else {
                finish()
            }
        }

        private fun finish() {
            val run = Bench.Run(System.currentTimeMillis(), plan.game, plan.seconds, results)
            Bench.save(this@OverlayService, run)
            end()
            val w = run.winner
            val text = results.joinToString(" · ") { r -> "${r.label} " + (r.avgFps?.let { "${it.roundToInt()} fps" } ?: "failed") }
            notify(NOTE_BENCH, if (w != null) "Benchmark: ${w.label} wins" else "Benchmark finished", text)
        }

        fun cancel() {
            if (bench === this) end()
        }

        /** Puts back the flags that were applied before the benchmark. */
        private fun end() {
            bench = null
            benchmarking = false
            val prefs = Prefs(this@OverlayService)
            thread {
                val json = prefs.appliedJson
                if (json != null) Writer.write(m, json) else Writer.remove(m)
            }
            main.post { rebuildPanel() }
        }
    }

    @Volatile private var lastJoinAt = 0L

    // ---- panel

    private fun rebuildPanel() {
        if (!running) return
        removePanel()
        showPanel()
        panel?.render(last, tracker.startedAt, bench?.status())
    }

    private fun showPanel() {
        val locked = settings.locked && bench == null
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                (if (locked) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.x
            y = settings.y
            // Android blocks touches through an overlay more opaque than 80%, so a click-through
            // panel is capped there.
            alpha = if (locked) 0.8f else 1f
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val p = Panel(
            this, settings,
            onTap = {
                settings.compact = !settings.compact
                rebuildPanel()
            },
            onHold = {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("tab", MainActivity.TAB_OVERLAY))
            },
            onMove = { dx, dy ->
                params?.let { lpp ->
                    lpp.x += dx; lpp.y += dy
                    panel?.let { runCatching { wm.updateViewLayout(it, lpp) } }
                }
            },
            onMoveEnd = { params?.let { settings.x = it.x; settings.y = it.y } },
        )
        if (!settings.showPanel && bench == null) p.visibility = View.GONE
        runCatching { wm.addView(p, lp) }.onSuccess {
            panel = p
            params = lp
            p.alpha = 0f
            p.animate().alpha(1f).setDuration(220).start()
        }
    }

    private fun removePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        params = null
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("tab", MainActivity.TAB_OVERLAY), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), flags)
        val restart = PendingIntent.getService(this, 2, Intent(this, OverlayService::class.java).setAction(ACTION_RESTART_ROBLOX), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tab_overlay)
            .setContentTitle("Nightstrap is watching for Roblox")
            .setContentText("Overlay, sessions and server location. Drag the panel to move it, hold it to open Nightstrap.")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stop)
            .addAction(0, "Restart Roblox", restart)
            .build()
    }
}
