package app.nightstrap

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android's own Game Mode (Android 13+), set through the shell: `cmd game`. It can render a game
 * at a fraction of the screen's resolution and cap its frame rate, from outside the game. Only for
 * apps Android counts as games, on phones that support the interventions; Roblox must restart.
 */
object GameMode {
    val SCALES = listOf(0, 90, 80, 70, 60, 50, 40, 30)
    val FPS = listOf(0, 30, 45, 60, 90, 120)
    val MODES = listOf("Standard", "Performance", "Battery")

    class Settings(ctx: Context) {
        private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

        /** Render resolution in percent; 0 = untouched. */
        var scale: Int
            get() = p.getInt("gmScale", 0)
            set(v) = p.edit().putInt("gmScale", v).apply()

        /** Frame rate cap; 0 = none. */
        var fps: Int
            get() = p.getInt("gmFps", 0)
            set(v) = p.edit().putInt("gmFps", v).apply()

        /** 0 standard, 1 performance, 2 battery. */
        var mode: Int
            get() = p.getInt("gmMode", 0)
            set(v) = p.edit().putInt("gmMode", v).apply()
    }

    /** The shell script for a setting; prints what Android answered, then the resulting config. */
    fun script(scale: Int, fps: Int, mode: Int): String {
        val pkg = Roblox.PKG
        val d = if (scale in 1..99) "%.2f".format(java.util.Locale.US, scale / 100f) else "disable"
        val f = if (fps > 0) fps.toString() else "disable"
        val m = mode + 1
        val m2 = if (m == 1) 2 else m
        return if (d == "disable" && f == "disable") {
            "cmd game reset $pkg >/dev/null 2>&1; cmd game mode $m $pkg 2>&1; echo '--- now'; cmd game list-configs $pkg 2>&1 | head -n 20"
        } else {
            // Custom mode (4) carries interventions from Android 14; Android 13 puts them on performance or battery.
            "out=\$(cmd game set --mode 4 --downscale $d --fps $f $pkg 2>&1); " +
                "if [ -n \"\$out\" ]; then echo \"\$out\"; cmd game set --mode $m2 --downscale $d --fps $f $pkg 2>&1; cmd game mode $m2 $pkg 2>&1; " +
                "else cmd game mode 4 $pkg 2>&1; fi; " +
                "echo '--- now'; cmd game list-configs $pkg 2>&1 | head -n 20"
        }
    }

    fun apply(m: Method, s: Settings): Exec = Writer.exec(m, script(s.scale, s.fps, s.mode))

    fun reset(m: Method): Exec = Writer.exec(m, "cmd game reset ${Roblox.PKG} 2>&1; cmd game mode 1 ${Roblox.PKG} 2>&1; echo reset")

    fun status(m: Method): Exec = Writer.exec(m, "cmd game list-modes ${Roblox.PKG} 2>&1; cmd game list-configs ${Roblox.PKG} 2>&1 | head -n 20")
}

/** Things done for you while Roblox is in front, undone when it leaves. Needs Shizuku or root. */
class PlayAutomations(private val ctx: Context) {
    private val o = OverlaySettings(ctx)
    private var restore = ArrayList<String>()

    /** Blocking. */
    fun begin(m: Method): String? {
        if (m == Method.MANUAL) return null
        val done = ArrayList<String>()
        restore.clear()
        if (o.killBackground) {
            val before = freeMb()
            Writer.exec(m, "am kill-all")
            Thread.sleep(400)
            val gained = freeMb() - before
            done += if (gained > 50) "freed $gained MB" else "cleared background apps"
        }
        if (o.dnd) {
            val zen = Writer.exec(m, "settings get global zen_mode").out.trim()
            if (zen == "0" || zen == "null" || zen.isEmpty()) {
                if (Writer.exec(m, "cmd notification set_dnd priority").ok) {
                    restore += "cmd notification set_dnd off"
                    done += "Do Not Disturb on"
                }
            }
        }
        if (o.maxRefresh) {
            val max = maxRefresh()
            if (max > 60f) {
                val peak = Writer.exec(m, "settings get system peak_refresh_rate").out.trim()
                val min = Writer.exec(m, "settings get system min_refresh_rate").out.trim()
                val v = "%.1f".format(java.util.Locale.US, max)
                if (Writer.exec(m, "settings put system peak_refresh_rate $v && settings put system min_refresh_rate $v").ok) {
                    restore += back("peak_refresh_rate", peak)
                    restore += back("min_refresh_rate", min)
                    done += "${max.toInt()} Hz locked"
                }
            }
        }
        if (o.disableAnimations) {
            val wa = Writer.exec(m, "settings get global window_animation_scale").out.trim()
            val ta = Writer.exec(m, "settings get global transition_animation_scale").out.trim()
            val aa = Writer.exec(m, "settings get global animator_duration_scale").out.trim()
            if (Writer.exec(m, "settings put global window_animation_scale 0 && settings put global transition_animation_scale 0 && settings put global animator_duration_scale 0").ok) {
                restore += backGlobal("window_animation_scale", wa)
                restore += backGlobal("transition_animation_scale", ta)
                restore += backGlobal("animator_duration_scale", aa)
                done += "animations off"
            }
        }
        if (o.boostPriority) {
            Perf.boostProcess(m).let { if (it.ok) done += "process boosted" }
        }
        if (o.performanceMode) {
            val low = Writer.exec(m, "settings get global low_power").out.trim()
            if (low != "0") {
                if (Writer.exec(m, "settings put global low_power 0").ok) {
                    restore += backGlobal("low_power", low)
                    done += "performance mode"
                }
            }
        }
        if (o.lowerResolution in 30..90) {
            val phys = Perf.physicalResolution(m)
            if (phys != null) {
                val scale = o.lowerResolution / 100f
                val newW = (phys.width * scale).toInt()
                val newH = (phys.height * scale).toInt()
                if (Perf.setResolution(m, newW, newH).ok) {
                    restore += "wm size reset"
                    done += "${o.lowerResolution}% resolution"
                }
            }
        }
        if (o.keepScreenOn) {
            val old = Writer.exec(m, "settings get system screen_off_timeout").out.trim()
            if (Writer.exec(m, "settings put system screen_off_timeout 2147483647").ok) {
                restore += backSystem("screen_off_timeout", old)
                done += "screen stays on"
            }
        }
        return done.takeIf { it.isNotEmpty() }?.joinToString(", ")?.replaceFirstChar { it.uppercase() }
    }

    /** Blocking. */
    fun end(m: Method) {
        if (m == Method.MANUAL || restore.isEmpty()) return
        Writer.exec(m, restore.joinToString("; "))
        restore.clear()
    }

    private fun back(key: String, old: String) =
        if (old.isEmpty() || old == "null") "settings delete system $key" else "settings put system $key $old"

    private fun backGlobal(key: String, old: String) =
        if (old.isEmpty() || old == "null") "settings delete global $key" else "settings put global $key $old"

    private fun backSystem(key: String, old: String) =
        if (old.isEmpty() || old == "null") "settings delete system $key" else "settings put system $key $old"

    private fun freeMb(): Int {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return (mi.availMem / 1048576).toInt()
    }

    private fun maxRefresh(): Float = runCatching {
        ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).supportedModes.maxOf { it.refreshRate }
    }.getOrDefault(60f)
}

/** One automatic comparison: each setup applied in turn, Roblox relaunched into a game, FPS measured. */
object Bench {
    data class Setup(val label: String, val json: String)

    data class Plan(val placeId: Long, val game: String, val seconds: Int, val setups: List<Setup>) {
        fun toJson(): String = JSONObject().put("placeId", placeId).put("game", game).put("seconds", seconds)
            .put("setups", JSONArray().apply { setups.forEach { put(JSONObject().put("label", it.label).put("json", it.json)) } })
            .toString()

        companion object {
            fun from(s: String): Plan {
                val o = JSONObject(s)
                val a = o.getJSONArray("setups")
                return Plan(
                    o.getLong("placeId"), o.optString("game"), o.optInt("seconds", 60),
                    (0 until a.length()).map { Setup(a.getJSONObject(it).getString("label"), a.getJSONObject(it).getString("json")) },
                )
            }
        }
    }

    data class Result(val label: String, val json: String, val avgFps: Float?, val low1: Float?, val maxTemp: Float?, val avgCpu: Float?, val note: String?) {
        fun toJson(): JSONObject = JSONObject().put("label", label).put("json", json)
            .put("avgFps", avgFps?.toDouble() ?: -1.0).put("low1", low1?.toDouble() ?: -1.0)
            .put("maxTemp", maxTemp?.toDouble() ?: -999.0).put("avgCpu", avgCpu?.toDouble() ?: -1.0).put("note", note ?: "")

        companion object {
            fun from(o: JSONObject) = Result(
                o.optString("label"), o.optString("json"),
                o.optDouble("avgFps", -1.0).takeIf { it >= 0 }?.toFloat(),
                o.optDouble("low1", -1.0).takeIf { it >= 0 }?.toFloat(),
                o.optDouble("maxTemp", -999.0).takeIf { it > -999 }?.toFloat(),
                o.optDouble("avgCpu", -1.0).takeIf { it >= 0 }?.toFloat(),
                o.optString("note").ifBlank { null },
            )
        }
    }

    data class Run(val at: Long, val game: String, val seconds: Int, val results: List<Result>) {
        /** Highest average FPS; ties go to the better 1% low. */
        val winner: Result? get() = results.filter { it.avgFps != null }
            .maxWithOrNull(compareBy<Result> { it.avgFps!! }.thenBy { it.low1 ?: 0f })
    }

    fun save(ctx: Context, r: Run) {
        val o = JSONObject().put("at", r.at).put("game", r.game).put("seconds", r.seconds)
            .put("results", JSONArray().apply { r.results.forEach { put(it.toJson()) } })
        ctx.getSharedPreferences("sessions", Context.MODE_PRIVATE).edit().putString("bench", o.toString()).apply()
    }

    fun last(ctx: Context): Run? = runCatching {
        val o = JSONObject(ctx.getSharedPreferences("sessions", Context.MODE_PRIVATE).getString("bench", null)!!)
        val a = o.getJSONArray("results")
        Run(o.getLong("at"), o.optString("game"), o.optInt("seconds"), (0 until a.length()).map { Result.from(a.getJSONObject(it)) })
    }.getOrNull()
}
