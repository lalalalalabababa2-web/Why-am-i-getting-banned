package app.nightstrap

import android.content.Context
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

/**
 * Things done for you while Roblox is in front, undone when it leaves. Each change's undo is saved
 * before the change is made, so if Nightstrap is killed mid-game the phone is put back the next
 * time it starts ([recover]), instead of staying on "screen never off" or a lowered resolution.
 */
class PlayAutomations(private val ctx: Context) {
    private val o = OverlaySettings(ctx)
    private val store = ctx.getSharedPreferences("automations", Context.MODE_PRIVATE)

    companion object {
        private val LOCK = Any()

        private fun quote(v: String) = "'" + v.replace("'", "'\\''") + "'"

        private fun restoreSetting(ns: String, key: String, old: String?) =
            if (old.isNullOrEmpty() || old == "null") "settings delete $ns $key" else "settings put $ns $key ${quote(old)}"

        /** The changes for [o] against the phone as [s] has it: (what's done, apply, undo). */
        internal fun plan(o: OverlaySettings, s: Perf.Snapshot, maxHz: Float, root: Boolean): List<Triple<String, String, String>> {
            val out = ArrayList<Triple<String, String, String>>()
            if (o.dnd) {
                val zen = s["global.zen_mode"]
                if (zen == null || zen == "0") out += Triple("Do Not Disturb on", "cmd notification set_dnd priority", "cmd notification set_dnd off")
            }
            if (o.maxRefresh && maxHz > 60f) {
                val v = "%.1f".format(java.util.Locale.US, maxHz)
                out += Triple(
                    "${maxHz.toInt()} Hz locked",
                    "settings put system peak_refresh_rate $v && settings put system min_refresh_rate $v",
                    restoreSetting("system", "peak_refresh_rate", s["system.peak_refresh_rate"]) + "; " +
                        restoreSetting("system", "min_refresh_rate", s["system.min_refresh_rate"]),
                )
            }
            if (o.disableAnimations && !s.animationsOff) {
                val keys = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
                out += Triple(
                    "animations off",
                    keys.joinToString(" && ") { "settings put global $it 0" },
                    keys.joinToString("; ") { restoreSetting("global", it, s["global.$it"]) },
                )
            }
            if (o.performanceMode && s.batterySaver) {
                out += Triple("battery saver off", "cmd power set-mode 0 2>/dev/null || settings put global low_power 0", "cmd power set-mode 1 2>/dev/null || settings put global low_power 1")
            }
            if (o.lowerResolution in 30..95 && s.scale == 100) {
                Perf.scaleCommand(s, o.lowerResolution)?.let { out += Triple("${o.lowerResolution}% resolution", it, Perf.undoScaleCommand(s)) }
            }
            if (o.keepScreenOn && s.int("system.screen_off_timeout") != Int.MAX_VALUE) {
                out += Triple("screen stays on", "settings put system screen_off_timeout ${Int.MAX_VALUE}", restoreSetting("system", "screen_off_timeout", s["system.screen_off_timeout"]))
            }
            if (o.blockHeadsUp && s.headsUp) {
                out += Triple("pop-ups off", "settings put global heads_up_notifications_enabled 0", restoreSetting("global", "heads_up_notifications_enabled", s["global.heads_up_notifications_enabled"]))
            }
            if (o.noScans && (s.wifiScans || s.bleScans)) {
                out += Triple(
                    "background scans off",
                    "settings put global wifi_scan_always_enabled 0 && settings put global ble_scan_always_enabled 0",
                    restoreSetting("global", "wifi_scan_always_enabled", s["global.wifi_scan_always_enabled"]) + "; " +
                        restoreSetting("global", "ble_scan_always_enabled", s["global.ble_scan_always_enabled"]),
                )
            }
            if (o.boostPriority && root) out += Triple("priority boosted", Perf.boostScript(), "true")
            return out
        }
    }

    private var pending: List<String>
        get() = store.getString("restore", "")!!.split("\n@@\n").filter { it.isNotBlank() }
        set(v) {
            store.edit().putString("restore", v.joinToString("\n@@\n")).commit()
        }

    /** Undoes what a run that never ended left behind. Blocking. */
    fun recover(m: Method) = synchronized(LOCK) { if (m != Method.MANUAL) runRestore(m) }

    private fun runRestore(m: Method) {
        val p = pending
        if (p.isEmpty()) return
        // Newest change first, so the oldest saved value is the one that sticks.
        val r = Writer.exec(m, p.reversed().joinToString("; ") + "; echo @restored")
        if (r.out.contains("@restored")) pending = emptyList()
    }

    /** Blocking. */
    fun begin(m: Method): String? = synchronized(LOCK) {
        if (m == Method.MANUAL) return null
        runRestore(m)
        val done = ArrayList<String>()
        if (o.killBackground) {
            val before = freeMb()
            Writer.exec(m, "am kill-all")
            Thread.sleep(400)
            val gained = freeMb() - before
            done += if (gained > 50) "freed $gained MB" else "cleared background apps"
        }
        val s = Perf.snapshot(m) ?: return done.summary()
        for ((what, apply, undo) in plan(o, s, Perf.maxRefreshRate(ctx), Writer.privileged(m))) {
            pending = pending + undo
            if (Writer.exec(m, apply).ok) done += what else pending = pending.dropLast(1)
        }
        done.summary()
    }

    /** Blocking. */
    fun end(m: Method) = synchronized(LOCK) { if (m != Method.MANUAL) runRestore(m) }

    private fun List<String>.summary() = takeIf { it.isNotEmpty() }?.joinToString(", ")?.replaceFirstChar { it.uppercase() }

    private fun freeMb(): Int {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return (mi.availMem / 1048576).toInt()
    }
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
