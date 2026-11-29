package app.nightstrap

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/** One reading for the overlay. Anything the phone wouldn't tell us is null. */
data class Stats(
    val fps: Float? = null,
    /** "frames" from Roblox's own surface, "display" from the screen's refresh counter. */
    val fpsSource: String? = null,
    val low1: Float? = null,
    /** Recent frame times in ms, oldest first, for the graph. */
    val frameTimes: List<Float> = emptyList(),
    /** null when there is no shell access to tell. */
    val robloxOnScreen: Boolean? = null,
    val robloxRunning: Boolean? = null,
    val cpu: Float? = null,
    val robloxCpu: Float? = null,
    val robloxRamMb: Int? = null,
    val ramFreeMb: Int = 0,
    val ramTotalMb: Int = 0,
    val cpuTemp: Float? = null,
    val gpuTemp: Float? = null,
    val skinTemp: Float? = null,
    val batteryTemp: Float? = null,
    val batteryPct: Int? = null,
    val charging: Boolean = false,
    /** PowerManager thermal status: 0 none … 6 shutdown. */
    val thermal: Int? = null,
    /** Where the game server is ("Singapore, SG"), from Roblox's log and the server's IP. */
    val serverWhere: String? = null,
)

/**
 * FPS from SurfaceFlinger's frame history for Roblox's surface. `dumpsys SurfaceFlinger --latency`
 * lists the present time of the last 127 frames; frames newer than the previous reading, over the
 * time between readings, is the frame rate, and the gaps between them are the frame times.
 */
class FpsMath {
    private var layer = ""
    private var lastTs = 0L
    private var lastUptime = 0.0
    private val intervals = ArrayDeque<Long>()

    /** Returns fps (null on the first reading of a surface) and whether the data was usable at all. */
    fun update(layerName: String, presentNs: List<Long>, uptime: Double): Pair<Float?, Boolean> {
        val valid = presentNs.filter { it > 0 && it != Long.MAX_VALUE }.sorted()
        if (valid.isEmpty()) return null to false
        if (layerName != layer || lastUptime == 0.0 || uptime <= lastUptime) {
            layer = layerName
            lastTs = valid.last()
            lastUptime = uptime
            intervals.clear()
            return null to true
        }
        val dt = uptime - lastUptime
        lastUptime = uptime
        val fresh = valid.filter { it > lastTs }
        var prev = lastTs
        for (t in fresh) {
            val gap = t - prev
            // A gap over a second is a pause (menus, loading), not a slow frame.
            if (gap in 1..1_000_000_000L) {
                intervals.addLast(gap)
                if (intervals.size > 600) intervals.removeFirst()
            }
            prev = t
        }
        if (fresh.isNotEmpty()) lastTs = fresh.last()
        return (if (dt > 0.2) (fresh.size / dt).toFloat() else null) to true
    }

    /** The frame rate the slowest 1% of recent frames ran at (from the 99th-percentile frame time). */
    fun onePercentLow(): Float? {
        if (intervals.size < 30) return null
        val s = intervals.sorted()
        val p99 = s[((s.size - 1) * 0.99).toInt()]
        return 1e9f / p99
    }

    fun recentFrameMs(n: Int): List<Float> = intervals.toList().takeLast(n).map { it / 1e6f }

    fun reset() {
        layer = ""; lastTs = 0; lastUptime = 0.0; intervals.clear()
    }
}

/**
 * Collects [Stats] once a second. With Shizuku or root it runs one shell loop for the whole time
 * (the shell user can read SurfaceFlinger, /proc and the thermal service, which apps can't); with
 * neither it reports what an app may read itself: memory, battery and thermal status.
 */
class StatsSampler(
    private val ctx: Context,
    private val onJoin: (Roblox.Join, String?) -> Unit = { _, _ -> },
    private val onStats: (Stats) -> Unit,
) {
    @Volatile private var stopped = false
    @Volatile private var proc: Process? = null
    private val fps = FpsMath()
    private var prevFlip = -1L
    private var prevFlipUptime = 0.0
    private var prevCpu: Pair<Long, Long>? = null
    private var prevRoblox: Long? = null
    private var temps = Triple<Float?, Float?, Float?>(null, null, null)
    private var onScreen: Boolean? = null
    @Volatile private var join: Roblox.Join? = null
    @Volatile private var where: String? = null

    fun start() {
        thread(name = "nightstrap-stats", isDaemon = true) { loop() }
    }

    fun stop() {
        stopped = true
        runCatching { proc?.destroy() }
    }

    private fun loop() {
        while (!stopped) {
            val m = Writer.resolve(Prefs(ctx))
            val p = runCatching {
                when (m) {
                    Method.SHIZUKU -> Shiz.spawn(script(android.os.Process.myPid()))
                    Method.ROOT -> Root.spawn(script(android.os.Process.myPid()))
                    else -> null
                }
            }.getOrNull()
            if (p == null) {
                // App-level readings only; look for shell access again every ten seconds.
                repeat(10) {
                    if (stopped) return
                    onStats(appStats(Stats()))
                    Thread.sleep(1000)
                }
                continue
            }
            proc = p
            readBlocks(p)
            runCatching { p.destroy() }
            fps.reset()
            prevFlip = -1
            if (!stopped) Thread.sleep(1000)
        }
    }

    private fun readBlocks(p: Process) {
        val block = ArrayList<String>()
        runCatching {
            p.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (stopped) break
                    if (line == "@E") {
                        onStats(appStats(parse(block)))
                        block.clear()
                    } else {
                        block += line
                    }
                }
            }
        }
    }

    /** One tick of the shell loop, everything between two "@E" lines. */
    private fun parse(lines: List<String>): Stats {
        var uptime = 0.0
        var layer = ""
        val present = ArrayList<Long>()
        var flip: Long? = null
        var rss: Int? = null
        var robloxTicks: Long? = null
        var cpuLine: String? = null
        var thermalLines: MutableList<String>? = null
        var running: Boolean? = false
        for (l in lines) {
            when {
                l.startsWith("@T ") -> uptime = l.substring(3).trim().split(" ").firstOrNull()?.toDoubleOrNull() ?: 0.0
                l.startsWith("@L ") -> layer = l.substring(3).trim()
                l.startsWith("@F ") -> {
                    val parts = l.substring(3).trim().split(Regex("\\s+"))
                    if (parts.size >= 3) parts[1].toLongOrNull()?.let { present += it }
                }
                l.startsWith("@P ") -> flip = Regex("Parcel\\(([0-9a-fA-F]+)").find(l)?.groupValues?.get(1)?.toLongOrNull(16)
                l.startsWith("@M ") -> rss = Regex("(\\d+)").find(l.substring(3))?.groupValues?.get(1)?.toIntOrNull()?.div(1024)
                l.startsWith("@C ") -> {
                    running = true
                    val p = l.substring(3).trim().split(" ")
                    robloxTicks = (p.getOrNull(0)?.toLongOrNull() ?: 0) + (p.getOrNull(1)?.toLongOrNull() ?: 0)
                }
                l.startsWith("@S ") -> cpuLine = l.substring(3)
                l.startsWith("@A ") -> onScreen = l.contains(Roblox.PKG)
                l.startsWith("@H ") -> (thermalLines ?: ArrayList<String>().also { thermalLines = it }) += l
                l.startsWith("@J ") -> handleJoin(l.substring(3))
            }
        }
        thermalLines?.let { temps = parseThermal(it) }

        // Frame rate: Roblox's own surface first, the display's flip counter if that says nothing.
        var f: Float? = null
        var source: String? = null
        if (layer.isNotEmpty()) {
            val (v, usable) = fps.update(layer, present, uptime)
            if (usable) {
                f = v; source = "frames"
            }
        }
        val fl = flip
        if (source == null && fl != null) {
            if (prevFlip >= 0 && uptime > prevFlipUptime) f = ((fl - prevFlip) / (uptime - prevFlipUptime)).toFloat()
            source = "display"
        }
        if (fl != null) {
            prevFlip = fl; prevFlipUptime = uptime
        }

        // CPU: /proc/stat totals across all cores, Roblox's own ticks against the same total.
        var cpu: Float? = null
        var rcpu: Float? = null
        cpuLine?.let { cl ->
            val n = cl.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (n.size >= 4) {
                val idle = n[3] + (n.getOrNull(4) ?: 0)
                val total = n.sum()
                prevCpu?.let { (pt, pi) ->
                    val dt = total - pt
                    if (dt > 0) {
                        cpu = (100f * (1f - (idle - pi).toFloat() / dt)).coerceIn(0f, 100f)
                        val rt = robloxTicks
                        val pr = prevRoblox
                        if (rt != null && pr != null) rcpu = (100f * (rt - pr) / dt).coerceIn(0f, 100f)
                    }
                }
                prevCpu = total to idle
            }
        }
        prevRoblox = robloxTicks
        if (running == false) {
            join = null; where = null
        }

        return Stats(
            fps = f, fpsSource = source, low1 = if (source == "frames") fps.onePercentLow() else null,
            frameTimes = if (source == "frames") fps.recentFrameMs(90) else emptyList(),
            robloxOnScreen = onScreen, robloxRunning = running,
            cpu = cpu, robloxCpu = rcpu, robloxRamMb = rss,
            cpuTemp = temps.first, gpuTemp = temps.second, skinTemp = temps.third,
            serverWhere = where,
        )
    }

    /**
     * Roblox logs "! Joining game '<job>' place <id> at <ip>" and then "Connecting to UDMUX server
     * <ip>:<port>". The UDMUX address is the public one, so that is the one located.
     */
    private fun handleJoin(line: String) {
        val j = Roblox.parseJoin(line) ?: return
        val merged = if (j.jobId != null) j else join?.copy(ip = j.ip) ?: j
        join = merged
        where = null
        onJoin(merged, null)
        if (isPrivate(merged.ip)) return
        thread(isDaemon = true) {
            val w = Roblox.geo(merged.ip) ?: return@thread
            if (join == merged) {
                where = w
                onJoin(merged, w)
            }
        }
    }

    /** Adds what any app may read: memory, battery, thermal status. */
    private fun appStats(s: Stats): Stats {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val b = ContextCompat.registerReceiver(ctx, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val thermal = if (Build.VERSION.SDK_INT >= 29) {
            runCatching { ctx.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrNull()
        } else null
        return s.copy(
            ramFreeMb = (mi.availMem / 1048576).toInt(),
            ramTotalMb = (mi.totalMem / 1048576).toInt(),
            batteryTemp = if (temp != Int.MIN_VALUE) temp / 10f else null,
            batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = plugged,
            thermal = thermal,
        )
    }

    companion object {
        /**
         * The shell loop. It ends by itself when this app's process is gone, so it can't outlive
         * Nightstrap even if Shizuku keeps it. Each tick prints tagged lines and then "@E".
         */
        fun script(appPid: Int): String = """
            ( logcat -v raw -T 1 2>/dev/null | grep --line-buffered -F -e 'Joining game' -e 'Connecting to UDMUX' | while IFS= read -r l; do [ -d /proc/$appPid ] || break; echo "@J ${'$'}l"; done ) &
            n=0; L=""
            while [ -d /proc/$appPid ]; do
              if [ ${'$'}((n % 3)) -eq 0 ]; then
                L=${'$'}(dumpsys SurfaceFlinger --list 2>/dev/null | grep -F 'SurfaceView[${Roblox.PKG}' | grep -F 'BLAST' | head -n 1)
                [ -z "${'$'}L" ] && L=${'$'}(dumpsys SurfaceFlinger --list 2>/dev/null | grep -F 'SurfaceView[${Roblox.PKG}' | head -n 1)
              fi
              echo "@T ${'$'}(cat /proc/uptime)"
              echo "@L ${'$'}L"
              [ -n "${'$'}L" ] && dumpsys SurfaceFlinger --latency "${'$'}L" 2>/dev/null | sed 's/^/@F /'
              echo "@P ${'$'}(service call SurfaceFlinger 1013 2>/dev/null | tr '\n' ' ')"
              R=${'$'}(pidof ${Roblox.PKG} 2>/dev/null | cut -d' ' -f1)
              if [ -n "${'$'}R" ]; then
                echo "@M ${'$'}(grep VmRSS /proc/${'$'}R/status 2>/dev/null)"
                echo "@C ${'$'}(cut -d' ' -f14,15 /proc/${'$'}R/stat 2>/dev/null)"
              fi
              echo "@S ${'$'}(head -n 1 /proc/stat)"
              if [ ${'$'}((n % 2)) -eq 0 ]; then
                echo "@A ${'$'}(dumpsys activity activities 2>/dev/null | grep -m 1 -E 'topResumedActivity|mResumedActivity')"
              fi
              if [ ${'$'}((n % 5)) -eq 0 ]; then
                dumpsys thermalservice 2>/dev/null | grep -F 'Temperature{' | sed 's/^/@H /'
              fi
              echo "@E"
              n=${'$'}((n + 1))
              sleep 1
            done
        """.trimIndent()

        fun isPrivate(ip: String): Boolean {
            if (ip.contains(':')) return ip.startsWith("fd") || ip.startsWith("fe80") || ip == "::1"
            val p = ip.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return true
            return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) ||
                (p[0] == 100 && p[1] in 64..127) || (p[0] == 169 && p[1] == 254)
        }

        /** Hottest CPU, GPU and skin sensor from the thermal HAL (types 0, 1 and 3). */
        fun parseThermal(lines: List<String>): Triple<Float?, Float?, Float?> {
            val max = HashMap<Int, Float>()
            val re = Regex("mValue=(-?[0-9.]+), mType=(-?\\d+)")
            for (l in lines) {
                val m = re.find(l) ?: continue
                val v = m.groupValues[1].toFloatOrNull() ?: continue
                val t = m.groupValues[2].toIntOrNull() ?: continue
                if (v < -40 || v > 150) continue
                if (v > (max[t] ?: Float.NEGATIVE_INFINITY)) max[t] = v
            }
            return Triple(max[0], max[1], max[3])
        }
    }
}

/** A finished play session, as the overlay saw it. */
data class Session(
    val start: Long,
    val seconds: Int,
    val avgFps: Float?,
    val low1: Float?,
    val maxCpuTemp: Float?,
    val batteryUsed: Int?,
    val api: String,
    val label: String = "",
    val where: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("start", start).put("seconds", seconds)
        .put("avgFps", avgFps?.toDouble() ?: -1.0).put("low1", low1?.toDouble() ?: -1.0)
        .put("maxCpuTemp", maxCpuTemp?.toDouble() ?: -999.0).put("batteryUsed", batteryUsed ?: -1).put("api", api)
        .put("label", label).put("where", where)

    companion object {
        fun from(o: JSONObject) = Session(
            o.optLong("start"), o.optInt("seconds"),
            o.optDouble("avgFps", -1.0).takeIf { it >= 0 }?.toFloat(),
            o.optDouble("low1", -1.0).takeIf { it >= 0 }?.toFloat(),
            o.optDouble("maxCpuTemp", -999.0).takeIf { it > -999 }?.toFloat(),
            o.optInt("batteryUsed", -1).takeIf { it >= 0 },
            o.optString("api", "Default"),
            o.optString("label"),
            o.optString("where"),
        )
    }
}

class Sessions(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("sessions", Context.MODE_PRIVATE)

    fun all(): List<Session> = runCatching {
        val a = JSONArray(prefs.getString("list", "[]"))
        (0 until a.length()).map { Session.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun add(s: Session) = save((listOf(s) + all()).take(50))

    fun clear() = save(emptyList())

    /** Time-weighted average FPS per graphics API, over sessions that measured FPS. */
    fun byApi(): Map<String, Pair<Float, Int>> = all().filter { it.avgFps != null && it.seconds > 0 }
        .groupBy { it.api }
        .mapValues { (_, list) ->
            val secs = list.sumOf { it.seconds }
            (list.sumOf { it.avgFps!!.toDouble() * it.seconds } / secs).toFloat() to secs
        }

    /** Minutes played on each of the last [days] days, oldest first (today last). */
    fun minutesPerDay(days: Int = 7, now: Long = System.currentTimeMillis()): List<Int> {
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        val out = IntArray(days)
        for (s in all()) {
            val dayIndex = Math.floorDiv(s.start - todayStart, 86_400_000L).toInt() + days - 1
            if (dayIndex in 0 until days) out[dayIndex] += (s.seconds + 30) / 60
        }
        return out.toList()
    }

    private fun save(list: List<Session>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        prefs.edit().putString("list", a.toString()).apply()
    }
}

/** Starts a session when Roblox comes on screen and saves it once Roblox has been gone 5 s. */
class SessionTracker(
    private val ctx: Context,
    private val onBegin: () -> Unit = {},
    private val onEnd: (Session?) -> Unit = {},
) {
    private var start = 0L
    private var lastSeen = 0L
    private var fpsSum = 0.0
    private var fpsN = 0
    private var lowSum = 0.0
    private var lowN = 0
    private var maxTemp: Float? = null
    private var batteryStart: Int? = null
    private var batteryLast: Int? = null
    private var api = "Default"
    private var label = ""
    private var where = ""

    val active get() = start != 0L
    val startedAt get() = start

    fun onStats(s: Stats) {
        val inGame = s.robloxOnScreen ?: s.robloxRunning ?: return
        val now = System.currentTimeMillis()
        if (inGame) {
            if (!active) {
                start = now; fpsSum = 0.0; fpsN = 0; lowSum = 0.0; lowN = 0; maxTemp = null
                batteryStart = s.batteryPct
                Prefs(ctx).let { api = it.appliedApi; label = it.appliedLabel }
                where = ""
                onBegin()
            }
            s.serverWhere?.let { where = it }
            lastSeen = now
            if (s.fpsSource == "frames") s.fps?.let { fpsSum += it; fpsN++ }
            s.low1?.let { lowSum += it; lowN++ }
            s.cpuTemp?.let { t -> if (t > (maxTemp ?: Float.NEGATIVE_INFINITY)) maxTemp = t }
            batteryLast = s.batteryPct
        } else if (active && now - lastSeen > 5000) {
            finish()
        }
    }

    fun finish() {
        if (!active) return
        val secs = ((lastSeen - start) / 1000).toInt()
        var saved: Session? = null
        if (secs >= 30) {
            val used = batteryStart?.let { b -> batteryLast?.let { (b - it).coerceAtLeast(0) } }
            saved = Session(
                start, secs,
                if (fpsN > 0) (fpsSum / fpsN).toFloat() else null,
                if (lowN > 0) (lowSum / lowN).toFloat() else null,
                maxTemp, used, api, label, where,
            )
            Sessions(ctx).add(saved)
        }
        start = 0
        onEnd(saved)
    }
}
