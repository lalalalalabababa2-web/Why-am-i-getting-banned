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
    /** "frames" from the frame history of Roblox's layer, "timestats" from SurfaceFlinger's per-layer counts. */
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
    private var prevTsUptime = 0.0
    @Volatile private var udpIp: String? = null
    private val robloxUid: Int = runCatching { ctx.packageManager.getApplicationInfo(Roblox.PKG, 0).uid }.getOrDefault(-1)
    private var prevCpu: Pair<Long, Long>? = null
    private var prevRoblox: Long? = null
    private var temps = Triple<Float?, Float?, Float?>(null, null, null)
    private var onScreen: Boolean? = null
    @Volatile private var join: Roblox.Join? = null
    private val seenJoinLines = HashSet<String>()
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
                    Method.SHIZUKU -> Shiz.spawn(script(android.os.Process.myPid(), robloxUid))
                    Method.ADB -> Adb.spawn(ctx, script(android.os.Process.myPid(), robloxUid))
                    Method.ROOT -> Root.spawn(script(android.os.Process.myPid(), robloxUid))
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
            prevTsUptime = 0.0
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
    internal fun parse(lines: List<String>): Stats {
        var uptime = 0.0
        var layer = ""
        val present = ArrayList<Long>()
        var rss: Int? = null
        var tsLines: MutableList<String>? = null
        var udpLines: MutableList<String>? = null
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
                l.startsWith("@X ") -> (tsLines ?: ArrayList<String>().also { tsLines = it }) += l.substring(3)
                l.startsWith("@U ") -> (udpLines ?: ArrayList<String>().also { udpLines = it }) += l.substring(3)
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

        // Frame rate: Roblox's own frame history first, SurfaceFlinger's TimeStats if that is empty.
        var f: Float? = null
        var source: String? = null
        if (layer.isNotEmpty()) {
            val (v, usable) = fps.update(layer, present, uptime)
            if (usable) {
                f = v; source = "frames"
            }
        } else {
            fps.reset()
        }
        val ts = tsLines
        if (source == null && ts != null) {
            val frames = timeStatsFrames(ts)
            if (prevTsUptime > 0 && uptime > prevTsUptime && frames != null) {
                f = (frames / (uptime - prevTsUptime)).toFloat(); source = "timestats"
            }
            prevTsUptime = uptime
        } else if (ts == null) {
            prevTsUptime = 0.0
        }

        // Server from Roblox's sockets, when its log said nothing.
        udpLines?.let { u ->
            val ip = serverFromUdp(u, robloxUid)
            if (ip != null && ip != udpIp && (join == null || isPrivate(join!!.ip))) {
                udpIp = ip
                thread(isDaemon = true) {
                    val w = Roblox.geo(ip) ?: return@thread
                    if (udpIp == ip && (join == null || isPrivate(join!!.ip))) where = w
                }
            }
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
            join = null; where = null; udpIp = null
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
        // Log files are read again every few seconds; a line counts once. An old line seen again
        // after Roblox restarts is then not taken for a new join.
        if (!seenJoinLines.add(line.trim())) return
        if (seenJoinLines.size > 500) seenJoinLines.clear()
        val j = Roblox.parseJoin(line) ?: return
        val merged = if (j.jobId != null) j else join?.copy(ip = j.ip) ?: j
        if (merged == join) return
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
        /**
         * The candidate layers: every SurfaceFlinger layer of Roblox's, by the name `--latency`
         * takes. Android 15 lists layers as "RequestedLayerState{<name> parentId=… z=…}", so the
         * name is cut out of that (up to its "#id"); older versions list the bare name.
         */
        private const val LAYERS =
            "dumpsys SurfaceFlinger --list 2>/dev/null | grep -F 'com.roblox.client' | sed -e 's/^RequestedLayerState{//' -e 's/\\(#[0-9][0-9]*\\).*${'$'}/\\1/'"

        /** Lines of a `--latency` dump that are real frames: not the refresh line, no zeros, no pending fences. */
        private const val REAL_FRAMES = "grep -c -v -E '^[0-9]+${'$'}|(^|[[:space:]])0([[:space:]]|${'$'})|9223372036854775807'"

        /**
         * The shell loop. It ends by itself when this app's process is gone, so it can't outlive
         * Nightstrap even if Shizuku keeps it. Each tick prints tagged lines and then "@E".
         * FPS: the Roblox layer with the most real frames in its `--latency` history, picked again
         * every 3 s; if none has any, SurfaceFlinger's TimeStats (switched on only then, off at the end).
         * Server: Roblox's join lines from logcat, and its UDP sockets from /proc/net.
         */
        fun script(appPid: Int, robloxUid: Int): String = """
            logcat -d -v raw -t 100000 --regex='$JOIN_RE' 2>/dev/null | tail -n 4 | sed 's/^/@J /'
            ( logcat -v raw -T 1 --regex='$JOIN_RE' 2>/dev/null | while IFS= read -r l; do [ -d /proc/$appPid ] || break; echo "@J ${'$'}l"; done ) &
            n=0; L=""; TS=0; LF=""
            while [ -d /proc/$appPid ]; do
              R=${'$'}(pidof ${Roblox.PKG} 2>/dev/null | cut -d' ' -f1)
              if [ ${'$'}((n % 3)) -eq 0 ]; then
                L=""
                if [ -n "${'$'}R" ]; then
                  B=${'$'}($LAYERS | while IFS= read -r c; do k=${'$'}(dumpsys SurfaceFlinger --latency "${'$'}c" 2>/dev/null | $REAL_FRAMES); echo "${'$'}k ${'$'}c"; done | sort -rn | head -n 1)
                  K=${'$'}{B%% *}
                  [ -n "${'$'}K" ] && [ "${'$'}K" -gt 0 ] 2>/dev/null && L=${'$'}{B#* }
                fi
              fi
              echo "@T ${'$'}(cat /proc/uptime)"
              echo "@L ${'$'}L"
              if [ -n "${'$'}L" ]; then
                dumpsys SurfaceFlinger --latency "${'$'}L" 2>/dev/null | sed 's/^/@F /'
              elif [ -n "${'$'}R" ]; then
                if [ ${'$'}TS -eq 0 ]; then dumpsys SurfaceFlinger --timestats -enable >/dev/null 2>&1; TS=1; fi
                dumpsys SurfaceFlinger --timestats -dump -clear 2>/dev/null | grep -E '^(layerName|packageName|totalFrames) = ' | sed 's/^/@X /'
                echo "@X end"
              fi
              if [ -n "${'$'}R" ]; then
                echo "@M ${'$'}(grep VmRSS /proc/${'$'}R/status 2>/dev/null)"
                echo "@C ${'$'}(cut -d' ' -f14,15 /proc/${'$'}R/stat 2>/dev/null)"
                if [ ${'$'}((n % 3)) -eq 1 ]; then
                  cat /proc/net/udp /proc/net/udp6 2>/dev/null | grep " $robloxUid " | sed 's/^/@U /'
                fi
                if [ ${'$'}((n % 5)) -eq 2 ]; then
                  F=${'$'}($LOG_FILES)
                  if [ -n "${'$'}F" ]; then
                    grep -a -h -E '$JOIN_RE' ${'$'}F 2>/dev/null | tail -n 2 | sed 's/^/@J /'
                  fi
                fi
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
            [ ${'$'}TS -eq 1 ] && dumpsys SurfaceFlinger --timestats -disable >/dev/null 2>&1
            true
        """.trimIndent()

        /** The lines that name the server: Android's and the PC client's wordings. */
        const val JOIN_RE = "Joining game|UDMUX|RCC Server Address"

        /**
         * Roblox's own log files from the last 3 hours, newest first, the way the PC bootstrappers
         * read them: its shared-storage folder (the shell can read it), and its private one with root.
         */
        const val LOG_FILES = "find /sdcard/Android/data/com.roblox.client /storage/emulated/0/Android/data/com.roblox.client /data/data/com.roblox.client -name '*.log' -mmin -180 -exec ls -t {} + 2>/dev/null | head -n 2"

        /** Prints "<real frames> <layer>" for Roblox's busiest layer. */
        const val BEST_LAYER = "$LAYERS | while IFS= read -r c; do k=${'$'}(dumpsys SurfaceFlinger --latency \"${'$'}c\" 2>/dev/null | $REAL_FRAMES); echo \"${'$'}k ${'$'}c\"; done | sort -rn | head -n 1"

        /** One-off report of what the phone gives for FPS and the server, to copy and send. */
        fun diagnostics(robloxUid: Int): String = """
            echo "== Android ${'$'}(getprop ro.build.version.release) (SDK ${'$'}(getprop ro.build.version.sdk)), ${'$'}(getprop ro.product.manufacturer) ${'$'}(getprop ro.product.model)"
            R=${'$'}(pidof ${Roblox.PKG} 2>/dev/null | cut -d' ' -f1)
            echo "== Roblox pid: ${'$'}{R:-not running}, uid $robloxUid"
            echo "== Roblox layers as listed"
            dumpsys SurfaceFlinger --list 2>&1 | grep -F 'com.roblox.client' | head -n 12
            echo "== Real frames per layer (name as passed to --latency)"
            $LAYERS | while IFS= read -r c; do k=${'$'}(dumpsys SurfaceFlinger --latency "${'$'}c" 2>/dev/null | $REAL_FRAMES); echo "${'$'}k  ${'$'}c"; done
            echo "== TimeStats (Roblox layers)"
            dumpsys SurfaceFlinger --timestats -dump -maxlayers 30 2>&1 | grep -E '^(layerName|packageName|totalFrames) = ' | grep -B1 -A1 -F 'com.roblox.client' | head -n 12
            echo "== Roblox UDP sockets"
            cat /proc/net/udp /proc/net/udp6 2>&1 | grep " $robloxUid " | head -n 10
            echo "== Join lines in logcat: ${'$'}(logcat -d -v raw -t 200000 --regex='$JOIN_RE' 2>/dev/null | grep -c .)"
            logcat -d -v raw -t 200000 --regex='$JOIN_RE' 2>/dev/null | tail -n 3
            echo "== Roblox shared storage"
            ls -la /sdcard/Android/data/com.roblox.client 2>&1 | head -n 8
            ls -la /sdcard/Android/data/com.roblox.client/files 2>&1 | head -n 12
            echo "== Roblox log files"
            F=${'$'}($LOG_FILES); echo "${'$'}{F:-none found}"
            [ -n "${'$'}F" ] && grep -a -h -E '$JOIN_RE' ${'$'}F 2>/dev/null | tail -n 3
            echo "== All Roblox sockets (UDP, incl. unconnected): ${'$'}(cat /proc/net/udp /proc/net/udp6 2>/dev/null | grep -c " $robloxUid ")"
            [ -n "${'$'}R" ] && { echo "== Roblox log lines about servers"; logcat -d -v brief --pid=${'$'}R -t 3000 2>/dev/null | grep -i -E 'udmux|joining|server|connect|replicat' | tail -n 8; }
            [ -n "${'$'}R" ] && { echo "== Roblox's last log lines"; logcat -d -v brief --pid=${'$'}R -t 400 2>/dev/null | tail -n 8; }
            echo "== Foreground: ${'$'}(dumpsys activity activities 2>/dev/null | grep -m 1 -E 'topResumedActivity|mResumedActivity')"
        """.trimIndent()

        /** "0301A8C0:E2F1"-style /proc/net address to "192.168.1.3"; IPv6 too (v4-mapped become v4). */
        fun procNetIp(hex: String): String? {
            val h = hex.substringBefore(':')
            fun v4(w: String): String? {
                if (w.length != 8) return null
                val b = (0 until 4).map { w.substring(it * 2, it * 2 + 2).toIntOrNull(16) ?: return null }
                return "${b[3]}.${b[2]}.${b[1]}.${b[0]}"
            }
            return when (h.length) {
                8 -> v4(h)
                32 -> {
                    val words = (0 until 4).map { h.substring(it * 8, it * 8 + 8) }
                    if (words[0] == "00000000" && words[1] == "00000000" && words[2].equals("FFFF0000", true)) v4(words[3])
                    else {
                        // each 32-bit word is little-endian
                        val bytes = words.flatMap { w -> (0 until 4).map { w.substring(it * 2, it * 2 + 2) }.reversed() }
                        bytes.chunked(2).joinToString(":") { (it[0] + it[1]).trimStart('0').ifEmpty { "0" } }.lowercase()
                    }
                }
                else -> null
            }
        }

        /**
         * The game server from Roblox's UDP sockets: connected sockets to a public address on a high
         * port (not DNS, NTP or QUIC on 443). The most common one wins.
         */
        fun serverFromUdp(lines: List<String>, uid: Int): String? {
            val hits = HashMap<String, Int>()
            for (l in lines) {
                val c = l.trim().split(Regex("\\s+"))
                if (c.size < 8 || c[7] != uid.toString()) continue
                val rem = c[2]
                val port = rem.substringAfter(':', "").toIntOrNull(16) ?: continue
                if (port < 1024 || port == 443) continue
                val ip = procNetIp(rem) ?: continue
                if (ip == "0.0.0.0" || ip == "::" || ip == "0:0:0:0:0:0:0:0" || isPrivate(ip)) continue
                hits[ip] = (hits[ip] ?: 0) + 1
            }
            return hits.maxByOrNull { it.value }?.key
        }

        fun isPrivate(ip: String): Boolean {
            if (ip.contains(':')) return ip.startsWith("fd") || ip.startsWith("fe80") || ip == "::1"
            val p = ip.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return true
            return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) ||
                (p[0] == 100 && p[1] in 64..127) || (p[0] == 169 && p[1] == 254)
        }

        /**
         * Frames Roblox's busiest layer presented since the last TimeStats clear. Records are
         * "layerName = …", "packageName = …", "totalFrames = …"; the display's own totalFrames
         * comes before the first layer and is skipped. Null when no Roblox layer is listed.
         */
        fun timeStatsFrames(lines: List<String>): Int? {
            var best: Int? = null
            var name = ""
            var pkg = ""
            for (l in lines) {
                when {
                    l.startsWith("layerName = ") -> { name = l.substringAfter("= "); pkg = "" }
                    l.startsWith("packageName = ") -> pkg = l.substringAfter("= ")
                    l.startsWith("totalFrames = ") && name.isNotEmpty() -> {
                        if (pkg == Roblox.PKG || name.contains(Roblox.PKG)) {
                            val n = l.substringAfter("= ").trim().toIntOrNull() ?: continue
                            if (n > (best ?: -1)) best = n
                        }
                    }
                }
            }
            return best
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
            if (s.fpsSource != null) s.fps?.let { fpsSum += it; fpsN++ }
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
