package app.nightstrap

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display

/**
 * System-level performance controls that work through ADB shell / Shizuku / root. These affect
 * Android itself, not Roblox's flags, so they always work regardless of the flag allowlist.
 */
object Perf {
    private const val PKG = Roblox.PKG

    // ---- display resolution

    data class Resolution(val width: Int, val height: Int)

    fun resolution(m: Method): Resolution? {
        val r = Writer.exec(m, "wm size 2>&1")
        val line = r.out.lines().lastOrNull { it.contains("Override") } ?: r.out.lines().lastOrNull { it.contains("Physical") }
        val match = Regex("(\\d+)x(\\d+)").find(line ?: "")
        return match?.let { Resolution(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
    }

    fun physicalResolution(m: Method): Resolution? {
        val r = Writer.exec(m, "wm size 2>&1")
        val line = r.out.lines().firstOrNull { it.contains("Physical") }
        val match = Regex("(\\d+)x(\\d+)").find(line ?: "")
        return match?.let { Resolution(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
    }

    fun setResolution(m: Method, w: Int, h: Int): Exec = Writer.exec(m, "wm size ${w}x${h} 2>&1 && echo set")

    fun resetResolution(m: Method): Exec = Writer.exec(m, "wm size reset 2>&1 && echo reset")

    fun density(m: Method): Int? {
        val r = Writer.exec(m, "wm density 2>&1")
        val line = r.out.lines().lastOrNull { it.contains("Override") } ?: r.out.lines().lastOrNull { it.contains("Physical") }
        return Regex("(\\d+)").find(line ?: "")?.groupValues?.get(1)?.toIntOrNull()
    }

    fun physicalDensity(m: Method): Int? {
        val r = Writer.exec(m, "wm density 2>&1")
        val line = r.out.lines().firstOrNull { it.contains("Physical") }
        return Regex("(\\d+)").find(line ?: "")?.groupValues?.get(1)?.toIntOrNull()
    }

    fun setDensity(m: Method, dpi: Int): Exec = Writer.exec(m, "wm density $dpi 2>&1 && echo set")

    fun resetDensity(m: Method): Exec = Writer.exec(m, "wm density reset 2>&1 && echo reset")

    // ---- refresh rate

    fun maxRefreshRate(ctx: Context): Float = runCatching {
        ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            .supportedModes.maxOf { it.refreshRate }
    }.getOrDefault(60f)

    fun refreshRate(m: Method): Pair<Float?, Float?> {
        val peak = Writer.exec(m, "settings get system peak_refresh_rate").out.trim().toFloatOrNull()
        val min = Writer.exec(m, "settings get system min_refresh_rate").out.trim().toFloatOrNull()
        return peak to min
    }

    fun setRefreshRate(m: Method, rate: Float): Exec {
        val v = "%.1f".format(java.util.Locale.US, rate)
        return Writer.exec(m, "settings put system peak_refresh_rate $v && settings put system min_refresh_rate $v 2>&1 && echo set")
    }

    fun resetRefreshRate(m: Method): Exec =
        Writer.exec(m, "settings delete system peak_refresh_rate; settings delete system min_refresh_rate 2>&1 && echo reset")

    // ---- system animations

    data class AnimationScales(val window: Float, val transition: Float, val animator: Float)

    fun animations(m: Method): AnimationScales {
        val w = Writer.exec(m, "settings get global window_animation_scale").out.trim().toFloatOrNull() ?: 1f
        val t = Writer.exec(m, "settings get global transition_animation_scale").out.trim().toFloatOrNull() ?: 1f
        val a = Writer.exec(m, "settings get global animator_duration_scale").out.trim().toFloatOrNull() ?: 1f
        return AnimationScales(w, t, a)
    }

    fun setAnimations(m: Method, scale: Float): Exec {
        val v = "%.1f".format(java.util.Locale.US, scale)
        return Writer.exec(m, "settings put global window_animation_scale $v && settings put global transition_animation_scale $v && settings put global animator_duration_scale $v 2>&1 && echo set")
    }

    fun resetAnimations(m: Method): Exec = setAnimations(m, 1f)

    // ---- GPU rendering

    fun forceGpuRendering(m: Method): Boolean? {
        val r = Writer.exec(m, "settings get global force_gpu_rendering").out.trim()
        return when (r) { "1" -> true; "0", "null", "" -> false; else -> null }
    }

    fun setForceGpuRendering(m: Method, on: Boolean): Exec =
        Writer.exec(m, "settings put global force_gpu_rendering ${if (on) 1 else 0} 2>&1 && echo set")

    fun forceMsaa(m: Method): Boolean? {
        val r = Writer.exec(m, "settings get global force_msaa").out.trim()
        return when (r) { "1" -> true; "0", "null", "" -> false; else -> null }
    }

    fun setForceMsaa(m: Method, on: Boolean): Exec =
        Writer.exec(m, "settings put global force_msaa ${if (on) 1 else 0} 2>&1 && echo set")

    fun disableHwOverlays(m: Method): Boolean? {
        val r = Writer.exec(m, "settings get global disable_overlays").out.trim()
        return when (r) { "1" -> true; "0", "null", "" -> false; else -> null }
    }

    fun setDisableHwOverlays(m: Method, on: Boolean): Exec =
        Writer.exec(m, "settings put global disable_overlays ${if (on) 1 else 0} 2>&1 && echo set")

    // ---- process priority

    fun setPriority(m: Method): Exec {
        return Writer.exec(m, "P=\$(pidof $PKG 2>/dev/null | cut -d' ' -f1); " +
            "if [ -n \"\$P\" ]; then renice -n -20 -p \$P 2>&1 && echo priority_set; " +
            "else echo 'Roblox is not running'; fi")
    }

    fun setOomAdj(m: Method): Exec {
        return Writer.exec(m, "P=\$(pidof $PKG 2>/dev/null | cut -d' ' -f1); " +
            "if [ -n \"\$P\" ]; then echo -17 > /proc/\$P/oom_score_adj 2>&1 && echo oom_set; " +
            "else echo 'Roblox is not running'; fi")
    }

    fun setCpuAffinity(m: Method): Exec {
        val cores = Runtime.getRuntime().availableProcessors()
        val mask = (1L shl cores) - 1
        val hex = java.lang.Long.toHexString(mask)
        return Writer.exec(m, "P=\$(pidof $PKG 2>/dev/null | cut -d' ' -f1); " +
            "if [ -n \"\$P\" ]; then taskset -p $hex \$P 2>&1 && echo affinity_set; " +
            "else echo 'Roblox is not running'; fi")
    }

    fun boostProcess(m: Method): Exec = Writer.exec(m, buildString {
        append("P=\$(pidof $PKG 2>/dev/null | cut -d' ' -f1); ")
        append("if [ -n \"\$P\" ]; then ")
        append("renice -n -20 -p \$P 2>/dev/null; ")
        append("echo -17 > /proc/\$P/oom_score_adj 2>/dev/null; ")
        append("echo boosted; ")
        append("else echo 'Roblox is not running'; fi")
    })

    // ---- memory management

    fun freeRam(m: Method): Exec = Writer.exec(m, buildString {
        append("B=\$(cat /proc/meminfo | grep MemAvailable | awk '{print int(\$2/1024)}'); ")
        append("am kill-all 2>/dev/null; ")
        // Trim memory from non-essential apps
        append("for p in \$(cmd activity list-processes 2>/dev/null | grep -v $PKG | grep -v nightstrap | head -n 20); do ")
        append("am send-trim-memory \$p RUNNING_CRITICAL 2>/dev/null; done; ")
        append("sync; ")
        append("A=\$(cat /proc/meminfo | grep MemAvailable | awk '{print int(\$2/1024)}'); ")
        append("echo \"Freed \$((A - B)) MB (now \${A} MB free)\"")
    }, timeoutSec = 15)

    fun dropCaches(m: Method): Exec =
        Writer.exec(m, "echo 3 > /proc/sys/vm/drop_caches 2>&1 && echo 'Page cache dropped' || echo 'Needs root'")

    // ---- performance mode

    fun performanceMode(m: Method): Boolean? {
        val r = Writer.exec(m, "settings get global low_power 2>&1").out.trim()
        return when (r) { "0" -> true; "1" -> false; else -> null }
    }

    fun setPerformanceMode(m: Method, on: Boolean): Exec =
        Writer.exec(m, "settings put global low_power ${if (on) 0 else 1} 2>&1 && echo set")

    fun fixedPerformanceMode(m: Method, on: Boolean): Exec =
        Writer.exec(m, "cmd power set-fixed-performance-mode-enabled $on 2>&1")

    // ---- private DNS

    val DNS_OPTIONS = listOf(
        "Off" to ("off" to ""),
        "Auto" to ("opportunistic" to ""),
        "Cloudflare" to ("hostname" to "one.one.one.one"),
        "Google" to ("hostname" to "dns.google"),
        "AdGuard" to ("hostname" to "dns.adguard-dns.com"),
    )

    fun privateDns(m: Method): Pair<String, String> {
        val mode = Writer.exec(m, "settings get global private_dns_mode").out.trim()
        val host = Writer.exec(m, "settings get global private_dns_specifier").out.trim()
        return mode to host
    }

    fun setPrivateDns(m: Method, mode: String, specifier: String): Exec =
        Writer.exec(m, buildString {
            append("settings put global private_dns_mode $mode")
            if (specifier.isNotEmpty()) append(" && settings put global private_dns_specifier $specifier")
            append(" 2>&1 && echo set")
        })

    // ---- screen controls

    fun screenTimeout(m: Method): Int? =
        Writer.exec(m, "settings get system screen_off_timeout").out.trim().toIntOrNull()

    fun setScreenTimeout(m: Method, ms: Int): Exec =
        Writer.exec(m, "settings put system screen_off_timeout $ms 2>&1 && echo set")

    fun brightness(m: Method): Pair<Int?, Boolean?> {
        val mode = Writer.exec(m, "settings get system screen_brightness_mode").out.trim().toIntOrNull()
        val value = Writer.exec(m, "settings get system screen_brightness").out.trim().toIntOrNull()
        return value to (mode == 1)
    }

    fun setBrightness(m: Method, value: Int, auto: Boolean): Exec =
        Writer.exec(m, "settings put system screen_brightness_mode ${if (auto) 1 else 0} && settings put system screen_brightness $value 2>&1 && echo set")

    fun autoRotation(m: Method): Boolean? {
        val r = Writer.exec(m, "settings get system accelerometer_rotation").out.trim()
        return when (r) { "1" -> true; "0" -> false; else -> null }
    }

    fun setAutoRotation(m: Method, on: Boolean): Exec =
        Writer.exec(m, "settings put system accelerometer_rotation ${if (on) 1 else 0} 2>&1 && echo set")

    // ---- touch

    fun touchSensitivity(m: Method): Boolean? {
        val r = Writer.exec(m, "settings get system high_touch_sensitivity_enabled 2>&1").out.trim()
        return when (r) { "1" -> true; "0" -> false; else -> null }
    }

    fun setTouchSensitivity(m: Method, on: Boolean): Exec =
        Writer.exec(m, "settings put system high_touch_sensitivity_enabled ${if (on) 1 else 0} 2>&1 && echo set")

    // ---- device info (read only)

    data class DeviceInfo(
        val model: String, val soc: String, val cpuCores: Int, val ram: String,
        val gpu: String, val kernel: String, val selinux: String, val thermal: String,
    )

    fun deviceInfo(m: Method): DeviceInfo {
        val r = Writer.exec(m, buildString {
            append("echo \"@M\$(getprop ro.product.model)\"; ")
            append("echo \"@S\$(getprop ro.board.platform)\$(getprop ro.hardware.chipname | xargs -I{} echo ' ({})')\"; ")
            append("echo \"@C\$(nproc)\"; ")
            append("T=\$(cat /proc/meminfo | grep MemTotal | awk '{printf \"%.1f GB\", \$2/1048576}'); echo \"@R\$T\"; ")
            append("echo \"@G\$(getprop ro.hardware.egl 2>/dev/null)\$(dumpsys SurfaceFlinger 2>/dev/null | grep -m1 'GLES:' | sed 's/.*GLES: //')\"; ")
            append("echo \"@K\$(uname -r)\"; ")
            append("echo \"@E\$(getenforce 2>/dev/null || echo unknown)\"; ")
            append("echo \"@T\$(cat /sys/class/thermal/thermal_zone0/type 2>/dev/null) \$(cat /sys/class/thermal/thermal_zone0/temp 2>/dev/null | awk '{if(\$1>1000) printf \"%.1f°C\", \$1/1000; else if(\$1>0) printf \"%.1f°C\", \$1}')\"")
        })
        fun tag(t: String) = Regex("$t(.*)").find(r.out)?.groupValues?.get(1)?.trim() ?: ""
        return DeviceInfo(
            tag("@M"), tag("@S"), tag("@C").toIntOrNull() ?: Runtime.getRuntime().availableProcessors(),
            tag("@R"), tag("@G"), tag("@K"), tag("@E"), tag("@T"),
        )
    }

    // ---- network stats

    fun robloxDataUsage(m: Method): String? {
        val r = Writer.exec(m, "cat /proc/net/xt_qtaguid/stats 2>/dev/null | grep $(dumpsys package $PKG 2>/dev/null | grep userId= | head -1 | sed 's/.*userId=//;s/ .*//')")
        if (!r.ok || r.out.isBlank()) return null
        var rx = 0L; var tx = 0L
        r.out.lines().forEach { line ->
            val p = line.trim().split(Regex("\\s+"))
            if (p.size >= 8) { rx += p[5].toLongOrNull() ?: 0; tx += p[7].toLongOrNull() ?: 0 }
        }
        return "↓ ${fmt(rx)} ↑ ${fmt(tx)}"
    }

    private fun fmt(bytes: Long): String = when {
        bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

    // ---- thermal

    fun thermalStatus(m: Method): String {
        val r = Writer.exec(m, buildString {
            append("echo \"Thermal zones:\"; ")
            append("for z in /sys/class/thermal/thermal_zone*/; do ")
            append("t=\$(cat \$z/type 2>/dev/null); T=\$(cat \$z/temp 2>/dev/null); ")
            append("if [ -n \"\$T\" ] && [ \"\$T\" != \"0\" ]; then ")
            append("if [ \"\$T\" -gt 1000 ]; then T=\$(awk \"BEGIN{printf \\\"%.1f\\\", \$T/1000}\"); fi; ")
            append("echo \"  \$t: \${T}°C\"; fi; done; ")
            append("echo; dumpsys thermalservice 2>/dev/null | head -n 15 || echo 'No thermal service'")
        })
        return r.out.take(2000)
    }

    // ---- crash monitor & auto-restart

    fun watchForCrash(m: Method): Exec = Writer.exec(m,
        "logcat -d -v time -t 5000 2>/dev/null | grep -E '(FATAL|ANR|crash|died|lowmemory).*$PKG' | tail -n 10",
        timeoutSec = 15,
    )

    fun autoRestart(m: Method): Exec = Writer.exec(m, buildString {
        append("P=\$(pidof $PKG 2>/dev/null); ")
        append("if [ -z \"\$P\" ]; then am start -n $PKG/com.roblox.client.startup.ActivitySplash 2>&1 && echo restarted; ")
        append("else echo 'Roblox is running (pid '\$P')'; fi")
    })
}

/** Saved performance preferences for the while-playing automations. */
class PerfPrefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("perf", Context.MODE_PRIVATE)

    var disableAnimations: Boolean
        get() = p.getBoolean("disableAnimations", false)
        set(v) = p.edit().putBoolean("disableAnimations", v).apply()

    var boostPriority: Boolean
        get() = p.getBoolean("boostPriority", false)
        set(v) = p.edit().putBoolean("boostPriority", v).apply()

    var performanceMode: Boolean
        get() = p.getBoolean("performanceMode", false)
        set(v) = p.edit().putBoolean("performanceMode", v).apply()

    var lowerResolution: Int
        get() = p.getInt("lowerResolution", 0)
        set(v) = p.edit().putInt("lowerResolution", v).apply()

    var keepScreenOn: Boolean
        get() = p.getBoolean("keepScreenOn", false)
        set(v) = p.edit().putBoolean("keepScreenOn", v).apply()
}
