package app.nightstrap

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.Process
import android.os.storage.StorageManager
import java.util.Calendar

/**
 * Control over the Roblox app itself, the way Android's own settings and adb have it: its
 * permissions, battery and background rules, compilation, cache and data, its log. The shell
 * parts go through Shizuku or root; the rest Android lets an app read directly.
 */
object RobloxControl {
    private const val PKG = Roblox.PKG

    class Perm(val name: String, val label: String, val about: String)

    /** Runtime permissions Roblox may ask for, in the order shown. Only those it requests appear. */
    val PERMS = listOf(
        Perm("android.permission.RECORD_AUDIO", "Microphone", "Voice chat."),
        Perm("android.permission.CAMERA", "Camera", "Face tracking on your avatar, and photos."),
        Perm("android.permission.POST_NOTIFICATIONS", "Notifications", "Messages, friend requests and game updates."),
        Perm("android.permission.BLUETOOTH_CONNECT", "Nearby devices", "Bluetooth controllers and headsets."),
        Perm("android.permission.READ_CONTACTS", "Contacts", "Finding friends from your contacts."),
        Perm("android.permission.ACCESS_FINE_LOCATION", "Location", "Location-based features."),
        Perm("android.permission.READ_MEDIA_IMAGES", "Photos", "Picking pictures to upload."),
        Perm("android.permission.READ_MEDIA_VIDEO", "Videos", "Picking videos to upload."),
    )

    /** Standby buckets: how often Android lets Roblox run jobs and alarms in the background. */
    val BUCKETS = listOf(10 to "Active", 20 to "Working set", 30 to "Frequent", 40 to "Rare", 45 to "Restricted")
    private val BUCKET_NAMES = mapOf(10 to "active", 20 to "working_set", 30 to "frequent", 40 to "rare", 45 to "restricted")

    fun info(ctx: Context): PackageInfo? = runCatching {
        ctx.packageManager.getPackageInfo(PKG, PackageManager.GET_PERMISSIONS)
    }.getOrNull()

    /** permission -> granted, for the permissions in [PERMS] that Roblox requests. */
    fun permissions(ctx: Context): Map<Perm, Boolean> {
        val pi = info(ctx) ?: return emptyMap()
        val names = pi.requestedPermissions ?: return emptyMap()
        val flags = pi.requestedPermissionsFlags ?: IntArray(names.size)
        val out = LinkedHashMap<Perm, Boolean>()
        for (p in PERMS) {
            val i = names.indexOf(p.name)
            if (i >= 0) out[p] = (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
        }
        return out
    }

    fun setPermission(m: Method, perm: String, on: Boolean): Exec =
        Writer.exec(m, "pm ${if (on) "grant" else "revoke"} $PKG $perm 2>&1")

    fun batteryUnrestricted(ctx: Context): Boolean =
        runCatching { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(PKG) }.getOrDefault(false)

    fun setBatteryUnrestricted(m: Method, on: Boolean): Exec =
        Writer.exec(m, "dumpsys deviceidle whitelist ${if (on) "+" else "-"}$PKG 2>&1")

    /** Blocking. null when it couldn't be read. */
    fun background(m: Method): Boolean? {
        val r = Writer.exec(m, "cmd appops get $PKG RUN_ANY_IN_BACKGROUND 2>&1").out
        return when {
            r.contains("ignore") || r.contains("deny") -> false
            r.contains("allow") || r.contains("default") || r.contains("No operations") -> true
            else -> null
        }
    }

    fun setBackground(m: Method, on: Boolean): Exec =
        Writer.exec(m, "cmd appops set $PKG RUN_ANY_IN_BACKGROUND ${if (on) "allow" else "ignore"} 2>&1")

    /** Blocking. */
    fun bucket(m: Method): Int? = Writer.exec(m, "am get-standby-bucket $PKG 2>&1").out.trim()
        .let { s -> s.toIntOrNull() ?: BUCKET_NAMES.entries.firstOrNull { it.value.equals(s, true) }?.key }

    fun setBucket(m: Method, bucket: Int): Exec =
        Writer.exec(m, "am set-standby-bucket $PKG ${BUCKET_NAMES[bucket] ?: "active"} 2>&1")

    /** Ahead-of-time compiles Roblox's Java/Kotlin code fully ("speed"), as Android does overnight. Slow. */
    fun compileSpeed(m: Method): Exec = Writer.exec(m, "cmd package compile -m speed -f $PKG 2>&1", timeoutSec = 600)

    fun compileReset(m: Method): Exec = Writer.exec(m, "cmd package compile --reset $PKG 2>&1", timeoutSec = 300)

    /** How Roblox's code is compiled now, from ART (Android 14+) or the package dump. */
    fun compileStatus(m: Method): Exec = Writer.exec(
        m,
        "s=\$(pm art dump $PKG 2>/dev/null | grep -m 4 -E 'status=|\\[location'); " +
            "[ -n \"\$s\" ] && echo \"\$s\" || dumpsys package dexopt 2>/dev/null | grep -A 4 -F '[$PKG]' | head -n 6",
    )

    /** Android 14+ clears only the cache; older ones get the external cache emptied instead. */
    fun clearCache(m: Method): Exec = Writer.exec(
        m,
        "out=\$(pm clear --cache-only $PKG 2>&1); echo \"\$out\"; case \"\$out\" in *Success*) ;; " +
            "*) rm -rf /sdcard/Android/data/$PKG/cache/* 2>&1 && echo 'Emptied the cache on shared storage instead.' ;; esac",
    )

    /** Everything Roblox keeps on the phone: logs you out, resets its settings. */
    fun clearData(m: Method): Exec = Writer.exec(m, "pm clear $PKG 2>&1")

    /** Roblox's own lines in the system log while it runs. */
    fun log(m: Method): Exec = Writer.exec(
        m,
        "R=\$(pidof $PKG 2>/dev/null | cut -d' ' -f1); if [ -n \"\$R\" ]; then logcat -d -v time --pid=\$R -t 600 2>&1 | tail -n 250; " +
            "else echo \"Roblox isn't running. Open it, then show the log again.\"; fi",
        timeoutSec = 45,
    )

    fun pid(m: Method): String? = Writer.exec(m, "pidof $PKG 2>/dev/null").out.trim().ifBlank { null }

    // ---- usage access: screen time and storage

    fun usageAllowed(ctx: Context): Boolean = runCatching {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Nightstrap gives itself usage access through the shell, no trip to Settings needed. */
    fun allowUsage(m: Method, ctx: Context): Exec = Writer.exec(m, "cmd appops set ${ctx.packageName} GET_USAGE_STATS allow 2>&1")

    data class Storage(val app: Long, val data: Long, val cache: Long)

    fun storage(ctx: Context): Storage? = runCatching {
        val s = ctx.getSystemService(StorageStatsManager::class.java)
            .queryStatsForPackage(StorageManager.UUID_DEFAULT, PKG, Process.myUserHandle())
        Storage(s.appBytes, s.dataBytes - s.cacheBytes, s.cacheBytes)
    }.getOrNull()

    /** Minutes Roblox was on screen on each of the last [days] days (today last), from Android's usage events. */
    fun screenMinutes(ctx: Context, days: Int = 7): List<Int>? = runCatching {
        val um = ctx.getSystemService(UsageStatsManager::class.java)
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -(days - 1))
        }
        val start = cal.timeInMillis
        val now = System.currentTimeMillis()
        val ms = LongArray(days)
        fun add(from: Long, to: Long) {
            var t = maxOf(from, start)
            while (t < to) {
                val day = ((t - start) / 86_400_000L).toInt().coerceIn(0, days - 1)
                val dayEnd = start + (day + 1) * 86_400_000L
                val end = minOf(to, dayEnd)
                ms[day] += end - t
                t = end
            }
        }
        val events = um.queryEvents(start, now)
        val e = UsageEvents.Event()
        var resumedAt = -1L
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName != PKG) continue
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> if (resumedAt < 0) resumedAt = e.timeStamp
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> if (resumedAt >= 0) {
                    add(resumedAt, e.timeStamp); resumedAt = -1
                }
            }
        }
        if (resumedAt >= 0) add(resumedAt, now)
        ms.map { (it / 60_000).toInt() }
    }.getOrNull()
}

/** Per-app graphics and network settings Android keeps in `settings global` and netpolicy. */
object RobloxSystem {
    private const val PKG = Roblox.PKG

    val DRIVERS = listOf("Default", "Game driver", "Prerelease", "System")

    /** opt-in (updated driver), prerelease opt-in, opt-out, by Android version. */
    private val driverKeys: Triple<String, String, String>
        get() = if (android.os.Build.VERSION.SDK_INT >= 31) {
            Triple("updatable_driver_production_opt_in_apps", "updatable_driver_prerelease_opt_in_apps", "updatable_driver_production_opt_out_apps")
        } else {
            Triple("game_driver_opt_in_apps", "game_driver_prerelease_opt_in_apps", "game_driver_opt_out_apps")
        }

    private fun list(m: Method, key: String): List<String> =
        Writer.exec(m, "settings get global $key").out.trim().let { v ->
            if (v.isEmpty() || v == "null") emptyList() else v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }

    private fun put(key: String, values: List<String>) =
        if (values.isEmpty()) "settings delete global $key" else "settings put global $key '${values.joinToString(",")}'"

    /** Blocking. 0 default, 1 updated game driver, 2 prerelease driver, 3 the system driver. */
    fun driver(m: Method): Int {
        val (a, b, c) = driverKeys
        return when {
            PKG in list(m, a) -> 1
            PKG in list(m, b) -> 2
            PKG in list(m, c) -> 3
            else -> 0
        }
    }

    fun setDriver(m: Method, choice: Int): Exec {
        val keys = driverKeys.toList()
        val cmds = keys.mapIndexed { i, k ->
            val now = list(m, k).filter { it != PKG }
            put(k, if (i + 1 == choice) now + PKG else now)
        }
        return Writer.exec(m, cmds.joinToString(" && "))
    }

    /** The ANGLE lists are two aligned lists, packages and values; Roblox's entry is swapped in or out. */
    fun angleLists(pkgs: List<String>, values: List<String>, on: Boolean): Pair<List<String>, List<String>> {
        val p = ArrayList<String>()
        val v = ArrayList<String>()
        pkgs.forEachIndexed { i, pkg ->
            if (pkg != PKG) { p += pkg; v += values.getOrElse(i) { "default" } }
        }
        if (on) { p += PKG; v += "angle" }
        return p to v
    }

    /** Blocking: whether Roblox's OpenGL runs through ANGLE (on top of Vulkan). */
    fun angle(m: Method): Boolean {
        val pkgs = list(m, "angle_gl_driver_selection_pkgs")
        val i = pkgs.indexOf(PKG)
        return i >= 0 && list(m, "angle_gl_driver_selection_values").getOrNull(i) == "angle"
    }

    fun setAngle(m: Method, on: Boolean): Exec {
        val (p, v) = angleLists(list(m, "angle_gl_driver_selection_pkgs"), list(m, "angle_gl_driver_selection_values"), on)
        return Writer.exec(m, put("angle_gl_driver_selection_pkgs", p) + " && " + put("angle_gl_driver_selection_values", v))
    }

    private fun uid(ctx: android.content.Context) = runCatching { ctx.packageManager.getApplicationInfo(PKG, 0).uid }.getOrDefault(-1)

    /** Blocking: whether Data Saver leaves Roblox's background data alone. */
    fun dataSaverExempt(m: Method, ctx: android.content.Context): Boolean? {
        val u = uid(ctx).takeIf { it > 0 } ?: return null
        val out = Writer.exec(m, "cmd netpolicy list restrict-background-whitelist 2>&1").out
        return Regex("\\b$u\\b").containsMatchIn(out)
    }

    fun setDataSaverExempt(m: Method, ctx: android.content.Context, on: Boolean): Exec =
        Writer.exec(m, "cmd netpolicy ${if (on) "add" else "remove"} restrict-background-whitelist ${uid(ctx)} 2>&1")
}
