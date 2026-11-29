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
        )
        val DEFAULT = setOf("fps", "low", "graph", "cpu", "rram", "ctemp", "batt")
    }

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
    private var graph: FrameGraph? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())

    init {
        orientation = VERTICAL
        val pad = (8 * d).roundToInt()
        setPadding(pad, (6 * d).roundToInt(), pad, (6 * d).roundToInt())
        background = GradientDrawable().apply { setColor(OC.bg); cornerRadius = 12 * d }
        val shown = settings.shown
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
            "gtemp" to "GPU temp", "btemp" to "Batt temp", "batt" to "Battery", "clock" to "Time", "session" to "Session",
        )
    }

    fun render(s: Stats, sessionStart: Long) {
        val shown = settings.shown
        val f = s.fps
        val head = StringBuilder()
        if ("fps" in shown) head.append(if (f != null) "${f.roundToInt()} FPS" else "– FPS")
        if ("low" in shown && s.low1 != null) head.append(if (head.isEmpty()) "" else "  ").append("1%: ${s.low1.roundToInt()}")
        if (s.fpsSource == "display" && "fps" in shown) head.append(" ·scr")
        fpsText.text = head
        fpsText.setTextColor(if (f != null) OC.fps(f) else OC.dim)
        graph?.set(s.frameTimes)

        line("cpu", s.cpu?.let { "${it.roundToInt()}%" })
        line("rcpu", s.robloxCpu?.let { "${it.roundToInt()}%" })
        line("rram", s.robloxRamMb?.let { "$it MB" })
        line("ram", if (s.ramTotalMb > 0) "%.1f / %.1f GB".format(s.ramFreeMb / 1024f, s.ramTotalMb / 1024f) else null)
        line("ctemp", s.cpuTemp?.let { "%.1f °C".format(it) }, s.cpuTemp?.let { OC.temp(it) } ?: OC.text)
        line("gtemp", s.gpuTemp?.let { "%.1f °C".format(it) }, s.gpuTemp?.let { OC.temp(it) } ?: OC.text)
        line("btemp", s.batteryTemp?.let { "%.1f °C".format(it) }, s.batteryTemp?.let { OC.temp(it) } ?: OC.text)
        line("batt", s.batteryPct?.let { "$it%" + if (s.charging) " ⚡" else "" })
        line("clock", DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()))
        line("session", if (sessionStart > 0) elapsed(System.currentTimeMillis() - sessionStart) else null)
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
 * from [StatsSampler]. It also saves play sessions, and puts the flags back after a Roblox update.
 */
class OverlayService : Service() {
    companion object {
        const val CHANNEL = "overlay"
        private const val NOTIFICATION = 7
        const val ACTION_STOP = "app.nightstrap.overlay.STOP"
        const val ACTION_REFRESH = "app.nightstrap.overlay.REFRESH"
        const val ACTION_RESTART_ROBLOX = "app.nightstrap.overlay.RESTART_ROBLOX"

        @Volatile
        var running = false
            private set

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, OverlayService::class.java))

        /** Rebuild the panel after a settings change. Only from the foreground (the app's own screens). */
        fun refresh(ctx: Context) {
            if (running) ctx.startService(Intent(ctx, OverlayService::class.java).setAction(ACTION_REFRESH))
        }

        fun createChannel(ctx: Context) {
            val ch = NotificationChannel(CHANNEL, "Performance overlay", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the overlay is on"
                setShowBadge(false)
            }
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var settings: OverlaySettings
    private val main = Handler(Looper.getMainLooper())
    private var panel: Panel? = null
    private var params: WindowManager.LayoutParams? = null
    private var sampler: StatsSampler? = null
    private lateinit var tracker: SessionTracker
    private var last = Stats()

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
        tracker = SessionTracker(this)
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
        sampler = StatsSampler(this) { s -> main.post { onStats(s) } }.also { it.start() }
        thread { Writer.ensureApplied(this, Prefs(this)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_REFRESH -> if (panel != null) {
                removePanel(); showPanel(); panel?.render(last, tracker.startedAt)
            }
            ACTION_RESTART_ROBLOX -> thread {
                val m = Writer.resolve(Prefs(this))
                if (m != Method.MANUAL) Writer.forceStop(m)
                Thread.sleep(400)
                main.post { Roblox.launch(this) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        sampler?.stop()
        tracker.finish()
        removePanel()
        runCatching { unregisterReceiver(packageReceiver) }
        super.onDestroy()
    }

    private fun onStats(s: Stats) {
        last = s
        tracker.onStats(s)
        val p = panel ?: return
        // Hide while Roblox isn't in front, when we can tell.
        val hide = settings.hideOutsideRoblox && s.robloxOnScreen == false
        p.visibility = if (hide) View.GONE else View.VISIBLE
        if (!hide) p.render(s, tracker.startedAt)
    }

    private fun showPanel() {
        val locked = settings.locked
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
            alpha = (settings.opacity / 100f).coerceIn(0.3f, if (locked) 0.8f else 1f)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val p = Panel(
            this, settings,
            onTap = {
                settings.compact = !settings.compact
                removePanel(); showPanel(); panel?.render(last, tracker.startedAt)
            },
            onHold = {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("tab", 2))
            },
            onMove = { dx, dy ->
                params?.let { lpp ->
                    lpp.x += dx; lpp.y += dy
                    panel?.let { runCatching { wm.updateViewLayout(it, lpp) } }
                }
            },
            onMoveEnd = { params?.let { settings.x = it.x; settings.y = it.y } },
        )
        runCatching { wm.addView(p, lp) }.onSuccess {
            panel = p
            params = lp
        }
    }

    private fun removePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        params = null
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("tab", 2), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), flags)
        val restart = PendingIntent.getService(this, 2, Intent(this, OverlayService::class.java).setAction(ACTION_RESTART_ROBLOX), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tab_overlay)
            .setContentTitle("Nightstrap overlay is on")
            .setContentText("Drag it to move, tap to fold, hold to open Nightstrap")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Stop", stop)
            .addAction(0, "Restart Roblox", restart)
            .build()
    }
}
