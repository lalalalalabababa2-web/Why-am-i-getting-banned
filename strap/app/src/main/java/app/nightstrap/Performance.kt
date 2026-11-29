package app.nightstrap

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.provider.Settings
import android.view.Display
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Android-level controls, through the shell (built-in ADB, Shizuku or root). They change the
 * phone, not Roblox's flags, so the flag allowlist doesn't apply to them. Some need root; those
 * say so instead of pretending.
 */
object Perf {
    private const val PKG = Roblox.PKG
    private const val D = "$"

    data class Resolution(val width: Int, val height: Int)

    /** Everything the Roblox tab shows, read in one shell call. */
    class Snapshot(val values: Map<String, String>) {
        operator fun get(key: String): String? = values[key]?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        fun int(key: String) = get(key)?.toIntOrNull()
        fun float(key: String) = get(key)?.toFloatOrNull()

        val physicalSize get() = res(get("wm.size.physical"))
        val overrideSize get() = res(get("wm.size.override"))
        val physicalDensity get() = int("wm.density.physical")
        val overrideDensity get() = int("wm.density.override")
        val root get() = get("id") == "0"

        /** Render resolution in percent of the physical one; 100 when untouched. */
        val scale: Int get() {
            val p = physicalSize ?: return 100
            val o = overrideSize ?: return 100
            return (o.width * 100f / p.width).roundToInt()
        }

        /** Density relative to what the render resolution alone would give, in percent. */
        val zoom: Int get() {
            val pd = physicalDensity ?: return 100
            val od = overrideDensity ?: return 100
            return (od * 10000f / (pd * scale)).roundToInt()
        }

        val animationsOff get() = listOf("window", "transition", "animator").all {
            float("global.${it}_${if (it == "animator") "duration" else "animation"}_scale") == 0f
        }
        val batterySaver get() = get("global.low_power") == "1"
        val headsUp get() = get("global.heads_up_notifications_enabled") != "0"
        val wifiScans get() = get("global.wifi_scan_always_enabled") == "1"
        val bleScans get() = get("global.ble_scan_always_enabled") == "1"
        val freezer get() = get("global.cached_apps_freezer") != "disabled"
        val msaa get() = get("prop.msaa") == "true"
        val thermalOverride get() = get("thermal.override")?.contains("true", ignoreCase = true) == true

        /** -1 off, else the daltonizer mode. */
        val daltonizer get() = if (get("secure.accessibility_display_daltonizer_enabled") == "1") int("secure.accessibility_display_daltonizer") ?: 12 else -1

        val governor get() = get("cpu.gov")
        val governors get() = get("cpu.govs")?.split(Regex("\\s+"))?.filter { GOV.matches(it) } ?: emptyList()

        companion object {
            fun parse(text: String): Snapshot {
                val map = HashMap<String, String>()
                for (l in text.lines()) {
                    val i = l.indexOf('=')
                    if (i > 0) map[l.substring(0, i).trim()] = l.substring(i + 1)
                }
                return Snapshot(map)
            }

            fun res(s: String?): Resolution? = s?.let { Regex("(\\d+)x(\\d+)").find(it) }
                ?.let { Resolution(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        }
    }

    private val GOV = Regex("[a-z0-9_]+")

    /** `settings list` is three calls for every key there is, instead of one call per key. */
    val SNAPSHOT = """
        settings list system 2>/dev/null | sed 's/^/system./'
        settings list global 2>/dev/null | sed 's/^/global./'
        settings list secure 2>/dev/null | sed 's/^/secure./'
        wm size 2>/dev/null | sed -e 's/^Physical size: */wm.size.physical=/' -e 's/^Override size: */wm.size.override=/'
        wm density 2>/dev/null | sed -e 's/^Physical density: */wm.density.physical=/' -e 's/^Override density: */wm.density.override=/'
        echo "prop.msaa=$D(getprop debug.egl.force_msaa)"
        echo "thermal.override=$D(dumpsys thermalservice 2>/dev/null | grep -m 1 -i 'IsStatusOverride')"
        echo "id=$D(id -u)"
        G=$D(ls -d /sys/devices/system/cpu/cpufreq/policy* 2>/dev/null | head -n 1)
        [ -z "${D}G" ] && G=/sys/devices/system/cpu/cpu0/cpufreq
        echo "cpu.gov=$D(cat ${D}G/scaling_governor 2>/dev/null)"
        echo "cpu.govs=$D(cat ${D}G/scaling_available_governors 2>/dev/null)"
        true
    """.trimIndent()

    /** Blocking. null when the shell gave nothing back. */
    fun snapshot(m: Method): Snapshot? {
        val r = Writer.exec(m, SNAPSHOT, timeoutSec = 30)
        if (r.code == -1 && r.out.isBlank()) return null
        return Snapshot.parse(r.out).takeIf { it.values.isNotEmpty() }
    }

    private fun put(ns: String, key: String, value: String?) =
        if (value == null) "settings delete $ns $key" else "settings put $ns $key $value"

    /** Ran, plus a plain answer: the shell's own text, or [okText] when it printed nothing. */
    private fun run(m: Method, cmd: String, okText: String = "Done"): Exec {
        val r = Writer.exec(m, cmd)
        return if (r.ok && r.text.isBlank()) r.copy(out = okText) else r
    }

    // ---- display: render resolution, zoom, refresh rate

    private fun even(v: Int) = v - v % 2

    /**
     * Render resolution: the screen size and density shrink together, so every app (Roblox too)
     * keeps its layout and just draws fewer pixels. 100 resets both.
     */
    fun scaleCommand(s: Snapshot, pct: Int): String? {
        if (pct >= 100 || pct <= 0) return "wm size reset; wm density reset"
        val p = s.physicalSize ?: return null
        val pd = s.physicalDensity ?: return null
        return "wm size ${even(p.width * pct / 100)}x${even(p.height * pct / 100)} && wm density ${maxOf(120, pd * pct / 100)}"
    }

    /** Puts the size and density back the way [s] had them, overrides included. */
    fun undoScaleCommand(s: Snapshot): String =
        (s.overrideSize?.let { "wm size ${it.width}x${it.height}" } ?: "wm size reset") + "; " +
            (s.overrideDensity?.let { "wm density $it" } ?: "wm density reset")

    fun setScale(m: Method, s: Snapshot, pct: Int): Exec =
        scaleCommand(s, pct)?.let { run(m, it, if (pct >= 100) "Back to full resolution" else "Rendering at $pct%") }
            ?: Exec.fail("Android didn't report the screen size")

    /** Zoom: density only, on top of the render resolution. Below 100 fits more on screen. */
    fun zoomCommand(s: Snapshot, pct: Int): String? {
        val pd = s.physicalDensity ?: return null
        if (pct == 100 && s.scale == 100) return "wm density reset"
        return "wm density ${maxOf(120, pd * s.scale * pct / 10000)}"
    }

    fun setZoom(m: Method, s: Snapshot, pct: Int): Exec =
        zoomCommand(s, pct)?.let { run(m, it, "Zoom $pct%") } ?: Exec.fail("Android didn't report the density")

    /** The refresh rates the screen offers, whole Hz, lowest first. */
    fun refreshRates(ctx: Context): List<Int> = runCatching {
        ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            .supportedModes.map { it.refreshRate.roundToInt() }.distinct().sorted()
    }.getOrDefault(listOf(60))

    fun maxRefreshRate(ctx: Context): Float = runCatching {
        ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).supportedModes.maxOf { it.refreshRate }
    }.getOrDefault(60f)

    /** The pinned rate, or null when Android picks by itself. */
    fun pinnedRate(s: Snapshot): Int? {
        val peak = s.float("system.peak_refresh_rate") ?: return null
        val min = s.float("system.min_refresh_rate") ?: return null
        return if (peak.isFinite() && abs(peak - min) < 1f) peak.roundToInt() else null
    }

    fun setRefreshRate(m: Method, hz: Int?): Exec = if (hz == null) {
        run(m, "settings delete system peak_refresh_rate; settings delete system min_refresh_rate", "Android picks the rate again")
    } else {
        val v = "$hz.0"
        run(m, "settings put system peak_refresh_rate $v && settings put system min_refresh_rate $v", "Pinned to $hz Hz")
    }

    // ---- SurfaceFlinger debug calls: not readable back, and gone after a reboot, so remembered per boot

    /** Values set through calls Android can't be asked about, valid until the next reboot. */
    class Remembered(private val ctx: Context) {
        private val p = ctx.getSharedPreferences("perf", Context.MODE_PRIVATE)
        private val boot get() = runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)

        operator fun get(key: String): String? = if (p.getInt("$key.boot", -2) == boot) p.getString(key, null) else null

        operator fun set(key: String, v: String?) {
            p.edit().putString(key, v).putInt("$key.boot", boot).apply()
        }
    }

    /** `service call` answers "Result: Parcel(NULL)" or a status; anything negative is a refusal. */
    internal fun sfOk(out: String) = out.contains("Parcel(") && !out.contains("ffffff") && !out.contains("Error", ignoreCase = true)

    private fun sf(m: Method, code: Int, arg: String, okText: String): Exec {
        val r = Writer.exec(m, "service call SurfaceFlinger $code $arg 2>&1")
        return if (sfOk(r.out)) Exec(0, okText, "") else Exec(1, "", "SurfaceFlinger refused: ${r.text.ifBlank { "no answer" }}")
    }

    /** Colour saturation, like a PC's digital vibrance. 1.0 is stock. */
    fun setVibrance(m: Method, ctx: Context, v: Float): Exec {
        val f = "%.2f".format(Locale.US, v)
        return sf(m, 1022, "f $f", if (v == 1f) "Colours back to normal" else "Vibrance ${f}x").also { if (it.ok) Remembered(ctx)["vibrance"] = f }
    }

    fun setRefreshOverlay(m: Method, ctx: Context, on: Boolean): Exec =
        sf(m, 1034, "i32 ${if (on) 1 else 0}", if (on) "Refresh rate shown in the corner" else "Hidden").also { if (it.ok) Remembered(ctx)["refreshOverlay"] = on.toString() }

    /** Forces GPU composition. Can fix flicker; usually costs a little battery, not FPS. */
    fun setHwOverlaysOff(m: Method, ctx: Context, on: Boolean): Exec =
        sf(m, 1008, "i32 ${if (on) 1 else 0}", "Done").also { if (it.ok) Remembered(ctx)["hwOverlaysOff"] = on.toString() }

    // ---- rendering

    fun setAnimations(m: Method, scale: Float): Exec {
        val v = "%.1f".format(Locale.US, scale)
        return run(
            m,
            "settings put global window_animation_scale $v && settings put global transition_animation_scale $v && settings put global animator_duration_scale $v",
            if (scale == 0f) "Animations off" else "Animations back on",
        )
    }

    /** Developer options' "Force 4x MSAA" is this property; apps read it when they start. */
    fun setMsaa(m: Method, on: Boolean): Exec =
        run(m, "setprop debug.egl.force_msaa ${if (on) "true" else "false"}", if (on) "4x MSAA on. Restart Roblox for it to count." else "4x MSAA off")

    // ---- power and heat

    fun setBatterySaver(m: Method, on: Boolean): Exec =
        run(m, "cmd power set-mode ${if (on) 1 else 0} 2>/dev/null || settings put global low_power ${if (on) 1 else 0}", if (on) "Battery saver on" else "Battery saver off")

    /** Android 12+: clocks held at a level the phone can keep up, no boost-then-throttle. Few phones have it. */
    fun setFixedPerformance(m: Method, ctx: Context, on: Boolean): Exec {
        val r = Writer.exec(m, "cmd power set-fixed-performance-mode-enabled $on 2>&1")
        val refused = !r.ok || Regex("fail|unknown|error|not supported", RegexOption.IGNORE_CASE).containsMatchIn(r.text)
        if (refused) return Exec(1, "", r.text.ifBlank { "This phone has no fixed performance mode" })
        Remembered(ctx)["fixedPerf"] = on.toString()
        return Exec(0, if (on) "Fixed performance mode on" else "Fixed performance mode off", "")
    }

    /**
     * Android tells apps the phone is cool, so they don't lower their own quality for heat. The
     * kernel's own throttling, the part that protects the phone, still works.
     */
    fun setHideHeat(m: Method, on: Boolean): Exec =
        run(m, if (on) "cmd thermalservice override-status 0" else "cmd thermalservice reset", if (on) "Apps now see the phone as cool" else "Real thermal status again")

    /** Android 11+ freezes cached apps, which drops Roblox's connection soon after you switch away. */
    fun setFreezer(m: Method, on: Boolean): Exec =
        run(m, put("global", "cached_apps_freezer", if (on) null else "disabled"), "Saved. Takes effect after a reboot.")

    // ---- process and memory

    /** Every Roblox thread to nice -20 and a lower OOM score. Root only: Android refuses it to ADB. */
    fun boostScript(): String = """
        P=$D(pidof $PKG 2>/dev/null | cut -d' ' -f1)
        if [ -z "${D}P" ]; then
          echo "@none"
        else
          n=0
          for t in /proc/${D}P/task/*; do renice -n -20 -p "$D{t##*/}" >/dev/null 2>&1 && n=$D((n + 1)); done
          echo -800 > /proc/${D}P/oom_score_adj 2>/dev/null
          echo "@nice=$D(cut -d' ' -f19 /proc/${D}P/stat 2>/dev/null) @threads=${D}n @oom=$D(cat /proc/${D}P/oom_score_adj 2>/dev/null)"
        fi
    """.trimIndent()

    fun boost(m: Method): Exec {
        val r = Writer.exec(m, boostScript())
        if (r.out.contains("@none")) return Exec(1, "", "Roblox isn't running. Open it first.")
        val nice = Regex("@nice=(-?\\d+)").find(r.out)?.groupValues?.get(1)?.toIntOrNull()
        val threads = Regex("@threads=(\\d+)").find(r.out)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return if (nice != null && nice <= -20) Exec(0, "Boosted: $threads threads at top priority", "")
        else Exec(1, "", "Android refused: changing another app's priority needs root.")
    }

    fun freeRamScript(): String = """
        B=$D(grep MemAvailable /proc/meminfo | tr -s ' ' | cut -d' ' -f2)
        am kill-all >/dev/null 2>&1
        sleep 1
        A=$D(grep MemAvailable /proc/meminfo | tr -s ' ' | cut -d' ' -f2)
        echo "@before=${D}B @after=${D}A"
    """.trimIndent()

    fun freeRam(m: Method): Exec {
        val r = Writer.exec(m, freeRamScript(), timeoutSec = 20)
        val b = Regex("@before=(\\d+)").find(r.out)?.groupValues?.get(1)?.toLongOrNull()
        val a = Regex("@after=(\\d+)").find(r.out)?.groupValues?.get(1)?.toLongOrNull()
        if (b == null || a == null) return Exec(1, "", r.text.ifBlank { "No answer" })
        val freed = ((a - b) / 1024).coerceAtLeast(0)
        return Exec(0, "Cleared background apps: ${if (freed > 0) "$freed MB freed, " else ""}${a / 1024} MB free now", "")
    }

    fun dropCaches(m: Method): Exec =
        run(m, "sync && echo 3 > /proc/sys/vm/drop_caches", "Kernel caches dropped")

    fun setGovernor(m: Method, gov: String): Exec {
        if (!GOV.matches(gov)) return Exec.fail("Not a governor name")
        return run(
            m,
            "n=0; for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor /sys/devices/system/cpu/cpu[0-9]*/cpufreq/scaling_governor; do " +
                "[ -f \"${D}f\" ] && echo $gov > \"${D}f\" 2>/dev/null && n=${D}((n + 1)); done; " +
                "[ ${D}n -gt 0 ] && echo \"CPU governor: $gov\" || { echo 'The kernel refused'; false; }",
        )
    }

    // ---- network

    val DNS_OPTIONS = listOf(
        "Off" to ("off" to ""),
        "Auto" to ("opportunistic" to ""),
        "Cloudflare" to ("hostname" to "one.one.one.one"),
        "Google" to ("hostname" to "dns.google"),
        "AdGuard" to ("hostname" to "dns.adguard-dns.com"),
    )

    fun dnsIndex(s: Snapshot): Int {
        val mode = s["global.private_dns_mode"]
        val host = s["global.private_dns_specifier"] ?: ""
        return when (mode) {
            "off" -> 0
            "hostname" -> DNS_OPTIONS.indexOfFirst { it.second.second == host }.takeIf { it >= 0 } ?: -1
            else -> 1
        }
    }

    fun setPrivateDns(m: Method, index: Int): Exec {
        val (label, v) = DNS_OPTIONS[index]
        val (mode, host) = v
        return run(
            m,
            "settings put global private_dns_mode $mode" + if (host.isNotEmpty()) " && settings put global private_dns_specifier $host" else "",
            "Private DNS: $label",
        )
    }

    /** Wi-Fi and Bluetooth scanning for location in the background, a known cause of ping spikes. */
    fun setBackgroundScans(m: Method, on: Boolean): Exec = run(
        m,
        "settings put global wifi_scan_always_enabled ${if (on) 1 else 0} && settings put global ble_scan_always_enabled ${if (on) 1 else 0}",
        if (on) "Background scanning on" else "Background scanning off",
    )

    /** Wi-Fi power saving off, for steadier ping. Root only on most phones. */
    fun setWifiLowLatency(m: Method, ctx: Context, on: Boolean): Exec {
        val v = if (on) "enabled" else "disabled"
        val r = Writer.exec(m, "cmd wifi force-low-latency-mode $v 2>&1; cmd wifi force-hi-perf-mode $v 2>&1")
        if (Regex("does not have access|not allowed|unknown command|exception", RegexOption.IGNORE_CASE).containsMatchIn(r.text)) {
            return Exec(1, "", "Android refused: ${r.text.lines().first()}")
        }
        Remembered(ctx)["wifiLowLatency"] = on.toString()
        return Exec(0, if (on) "Wi-Fi low-latency mode on" else "Wi-Fi back to normal", "")
    }

    // ---- notifications, screen

    fun setHeadsUp(m: Method, on: Boolean): Exec =
        run(m, "settings put global heads_up_notifications_enabled ${if (on) 1 else 0}", if (on) "Pop-up notifications on" else "Pop-up notifications off")

    val TIMEOUTS = listOf("30 s" to 30_000, "1 min" to 60_000, "5 min" to 300_000, "10 min" to 600_000, "Never" to Int.MAX_VALUE)

    fun setScreenTimeout(m: Method, ms: Int): Exec = run(m, "settings put system screen_off_timeout $ms", "Screen timeout saved")

    fun setBrightness(m: Method, value: Int): Exec =
        run(m, "settings put system screen_brightness_mode 0 && settings put system screen_brightness ${value.coerceIn(1, 255)}", "Brightness set")

    fun setAutoBrightness(m: Method, on: Boolean): Exec =
        run(m, "settings put system screen_brightness_mode ${if (on) 1 else 0}", if (on) "Auto brightness on" else "Auto brightness off")

    fun setAutoRotation(m: Method, on: Boolean): Exec =
        run(m, "settings put system accelerometer_rotation ${if (on) 1 else 0}", if (on) "Auto-rotate on" else "Rotation locked")

    /** Android's colour correction: off, then the modes it offers. */
    val COLOR_MODES = listOf("Off" to -1, "Red-green" to 12, "Red" to 11, "Blue-yellow" to 13, "Grayscale" to 0)

    fun setColorCorrection(m: Method, mode: Int): Exec = run(
        m,
        if (mode < 0) "settings put secure accessibility_display_daltonizer_enabled 0"
        else "settings put secure accessibility_display_daltonizer $mode && settings put secure accessibility_display_daltonizer_enabled 1",
        if (mode < 0) "Colour correction off" else "Colour correction on",
    )

    // ---- read-only: device, data, heat, crashes

    data class DeviceInfo(
        val model: String, val soc: String, val cpuCores: Int, val ram: String,
        val gpu: String, val kernel: String, val selinux: String, val android: String,
    )

    fun deviceInfo(m: Method): DeviceInfo {
        val r = Writer.exec(m, """
            echo "@M $D(getprop ro.product.manufacturer) $D(getprop ro.product.model)"
            echo "@S $D(getprop ro.soc.model) $D(getprop ro.board.platform)"
            echo "@C $D(nproc 2>/dev/null)"
            echo "@R $D(grep MemTotal /proc/meminfo | tr -s ' ' | cut -d' ' -f2)"
            echo "@G $D(dumpsys SurfaceFlinger 2>/dev/null | grep -m 1 'GLES:' | sed 's/.*GLES: *//')"
            echo "@g $D(getprop ro.hardware.egl)"
            echo "@K $D(uname -r)"
            echo "@E $D(getenforce 2>/dev/null)"
            echo "@A $D(getprop ro.build.version.release) (SDK $D(getprop ro.build.version.sdk))"
        """.trimIndent())
        fun tag(t: String) = r.out.lines().firstOrNull { it.startsWith("$t ") }?.substring(t.length + 1)?.trim() ?: ""
        val ram = tag("@R").toLongOrNull()?.let { "%.1f GB".format(Locale.US, it / 1048576.0) } ?: ""
        val gles = tag("@G").split(",").take(2).joinToString(",").trim()
        return DeviceInfo(
            tag("@M"), tag("@S").split(" ").distinct().joinToString(" ").trim(),
            tag("@C").toIntOrNull() ?: Runtime.getRuntime().availableProcessors(),
            ram, gles.ifBlank { tag("@g") }, tag("@K"), tag("@E"), tag("@A"),
        )
    }

    /** Roblox's Wi-Fi and mobile bytes over the last [days], from Android's records (needs usage access). */
    fun dataUsage(ctx: Context, days: Int = 7): Pair<Long, Long>? = runCatching {
        val nsm = ctx.getSystemService(NetworkStatsManager::class.java)
        val uid = ctx.packageManager.getApplicationInfo(PKG, 0).uid
        val end = System.currentTimeMillis()
        val start = end - days * 86_400_000L
        fun total(type: Int): Long {
            var sum = 0L
            nsm.querySummary(type, null, start, end).use { st ->
                val b = NetworkStats.Bucket()
                while (st.hasNextBucket()) {
                    st.getNextBucket(b)
                    if (b.uid == uid) sum += b.rxBytes + b.txBytes
                }
            }
            return sum
        }
        @Suppress("DEPRECATION")
        total(ConnectivityManager.TYPE_WIFI) to runCatching { total(ConnectivityManager.TYPE_MOBILE) }.getOrDefault(0L)
    }.getOrNull()

    val THERMAL = """
        for z in /sys/class/thermal/thermal_zone*; do echo "@Z $D(cat ${D}z/type 2>/dev/null) $D(cat ${D}z/temp 2>/dev/null)"; done
        dumpsys thermalservice 2>/dev/null | grep -E 'Thermal Status|Temperature\{' | sed 's/^ */@H /' | head -n 40
        true
    """.trimIndent()

    /** Readable lines from [THERMAL]'s output: Android's own sensors first, then the kernel's zones. */
    fun formatThermal(out: String): String {
        val hal = ArrayList<String>()
        val zones = ArrayList<String>()
        var status: String? = null
        for (l in out.lines()) {
            when {
                l.startsWith("@H ") && l.contains("Thermal Status") -> status = l.substringAfter(":").trim()
                l.startsWith("@H ") -> {
                    val v = Regex("mValue=(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toFloatOrNull() ?: continue
                    val name = Regex("mName=([^,}]+)").find(l)?.groupValues?.get(1)?.trim() ?: continue
                    hal += "%-18s %5.1f °C".format(Locale.US, name, v)
                }
                l.startsWith("@Z ") -> {
                    val p = l.substring(3).trim().split(Regex("\\s+"))
                    if (p.size < 2) continue
                    val raw = p.last().toFloatOrNull() ?: continue
                    val c = if (abs(raw) > 1000) raw / 1000 else raw
                    if (c <= 0f || c > 150f) continue
                    zones += "%-18s %5.1f °C".format(Locale.US, p.dropLast(1).joinToString(" ").take(18), c)
                }
            }
        }
        val names = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
        return buildString {
            status?.toIntOrNull()?.let { appendLine("Android's thermal status: ${names.getOrElse(it) { "$it" }}") ; appendLine() }
            if (hal.isNotEmpty()) { appendLine("Sensors"); hal.distinct().forEach { appendLine(it) }; appendLine() }
            if (zones.isNotEmpty()) { appendLine("Kernel zones"); zones.distinct().forEach { appendLine(it) } }
            if (hal.isEmpty() && zones.isEmpty()) append("This phone doesn't share its temperatures with the shell.")
        }.trimEnd()
    }

    fun thermal(m: Method): Exec {
        val r = Writer.exec(m, THERMAL)
        return if (r.code == -1 && r.out.isBlank()) r else Exec(0, formatThermal(r.out), "")
    }

    /**
     * Why Roblox closed: Android's own events (crashes, ANRs, kills with their reason) and the crash
     * log, which holds whole Java and native traces. Always exits 0: "nothing found" is an answer.
     */
    val CRASHES = """
        E=$D(logcat -d -b events -v time 2>/dev/null | grep -E 'am_(crash|anr|proc_died|kill|low_mem)' | grep -F $PKG | tail -n 15)
        C=$D(logcat -d -b crash -v time 2>/dev/null | grep -F -A 14 $PKG | tail -n 60)
        if [ -z "${D}E${D}C" ]; then echo "No crashes, freezes or kills of Roblox in the system log."; else
          echo "== What Android did"; echo "$D{E:-nothing}"; echo; echo "== Crash traces"; echo "$D{C:-none}"; fi
        true
    """.trimIndent()

    fun crashes(m: Method): Exec = Writer.exec(m, CRASHES, timeoutSec = 30)
}
