package app.nightstrap

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Method as JMethod
import kotlin.concurrent.thread

data class Exec(val code: Int, val out: String, val err: String) {
    val ok get() = code == 0
    val text get() = listOf(out.trim(), err.trim()).filter { it.isNotEmpty() }.joinToString("\n")

    companion object {
        fun fail(msg: String) = Exec(-1, "", msg)
    }
}

/** Feeds [stdin], collects both output streams, and gives up after [timeoutSec]. */
fun runProcess(p: Process, stdin: ByteArray?, timeoutSec: Long = 30): Exec {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val readers = listOf(
        thread { runCatching { p.inputStream.copyTo(out) } },
        thread { runCatching { p.errorStream.copyTo(err) } },
    )
    runCatching { p.outputStream.use { if (stdin != null) it.write(stdin) } }
    // Process.waitFor(timeout) polls exitValue(), which a Shizuku process answers over binder
    // with a different exception type; a plain waitFor() on a thread works for both kinds.
    var code = -1
    val waiter = thread { code = runCatching { p.waitFor() }.getOrDefault(-1) }
    waiter.join(timeoutSec * 1000)
    if (waiter.isAlive) {
        runCatching { p.destroy() }
        return Exec(-1, out.toString(), "Timed out after ${timeoutSec}s")
    }
    readers.forEach { it.join(2000) }
    return Exec(code, out.toString(Charsets.UTF_8.name()), err.toString(Charsets.UTF_8.name()))
}

/** Shizuku: shell commands as the adb shell user (uid 2000), or as root if Shizuku runs as root. */
object Shiz {
    const val PKG = "moe.shizuku.privileged.api"
    const val REQUEST = 4127

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    fun running() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun granted() = running() && runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** True after "Deny and don't ask again"; the user then has to allow it inside Shizuku. */
    fun deniedForGood() = running() && runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    fun uid() = runCatching { Shizuku.getUid() }.getOrDefault(-1)

    fun request() = runCatching { Shizuku.requestPermission(REQUEST) }.isSuccess

    // Shizuku 13 made newProcess private in favour of bound "user services". For a handful of
    // one-shot shell commands the process API is all this needs, so it is called reflectively.
    private val newProcess: JMethod by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        ).apply { isAccessible = true }
    }

    /** A long-running shell process (the overlay's sampler). Throws when Shizuku can't start it. */
    fun spawn(cmd: String): Process {
        check(granted()) { "Shizuku isn't connected" }
        try {
            return newProcess.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }
    }

    fun exec(cmd: String, stdin: ByteArray? = null, timeoutSec: Long = 30): Exec {
        if (!granted()) return Exec.fail("Shizuku isn't running, or Nightstrap isn't allowed in it yet (Setup tab).")
        return try {
            runProcess(spawn(cmd), stdin, timeoutSec)
        } catch (e: Throwable) {
            Exec.fail("Shizuku: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Shizuku hands its binder over shortly after the process starts. Something launched cold (a
     * home-screen shortcut, the tile) waits for it here, at most [timeoutMs]. Blocking.
     */
    fun awaitBinder(ctx: Context, timeoutMs: Long = 1500): Boolean {
        if (running() || !installed(ctx)) return running()
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (running()) return true
            Thread.sleep(50)
        }
        return running()
    }
}

object Root {
    fun spawn(cmd: String): Process = ProcessBuilder("su", "-c", cmd).start()

    fun exec(cmd: String, stdin: ByteArray? = null, timeoutSec: Long = 30): Exec = try {
        runProcess(ProcessBuilder("su", "-c", cmd).start(), stdin, timeoutSec)
    } catch (e: Exception) {
        Exec.fail("No su on this phone (${e.message})")
    }

    fun check(): Boolean {
        val r = exec("id")
        return r.ok && r.out.contains("uid=0")
    }
}

enum class Method(val label: String) {
    AUTO("Auto"), ADB("Built-in"), SHIZUKU("Shizuku"), ROOT("Root"), MANUAL("Manual");
}

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var method: Method
        get() = runCatching { Method.valueOf(p.getString("method", "AUTO")!!) }.getOrDefault(Method.AUTO)
        set(v) = p.edit().putString("method", v.name).apply()

    /** Set once a root check passes, so Auto can pick root without a su prompt every launch. */
    var rootOk: Boolean
        get() = p.getBoolean("rootOk", false)
        set(v) = p.edit().putBoolean("rootOk", v).apply()

    var restartBeforeJoin: Boolean
        get() = p.getBoolean("restartBeforeJoin", false)
        set(v) = p.edit().putBoolean("restartBeforeJoin", v).apply()

    /** 0 dark, 1 light, 2 follow the system, 3 black (AMOLED). */
    var theme: Int
        get() = p.getInt("theme", 0)
        set(v) = p.edit().putInt("theme", v).apply()

    /** Re-write the last applied flags when the file goes missing or Roblox updates. */
    var keepApplied: Boolean
        get() = p.getBoolean("keepApplied", true)
        set(v) = p.edit().putBoolean("keepApplied", v).apply()

    val appliedAt: Long get() = p.getLong("appliedAt", 0)
    val appliedFingerprint: String? get() = p.getString("appliedFingerprint", null)
    val appliedRobloxVersion: Long get() = p.getLong("appliedRobloxVersion", 0)
    /** The exact file last written, so it can be put back as it was. */
    val appliedJson: String? get() = p.getString("appliedJson", null)
    /** The profile that was applied, or "Custom". */
    val appliedLabel: String get() = p.getString("appliedLabel", null) ?: "Custom"

    /** The graphics API the applied flags ask for, for comparing FPS between them. */
    val appliedApi: String
        get() {
            val o = appliedJson?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return "Default"
            return when {
                o.optString(F.VULKAN).equals("True", true) -> "Vulkan"
                o.optString(F.OPENGL).equals("True", true) -> "OpenGL"
                else -> "Default"
            }
        }

    fun markApplied(fingerprint: String, robloxVersion: Long, json: String, label: String = appliedLabel) = p.edit()
        .putString("appliedLabel", label)
        .putLong("appliedAt", System.currentTimeMillis())
        .putString("appliedFingerprint", fingerprint)
        .putLong("appliedRobloxVersion", robloxVersion)
        .putString("appliedJson", json)
        .apply()

    fun noteRobloxVersion(v: Long) = p.edit().putLong("appliedRobloxVersion", v).apply()

    fun clearApplied() = p.edit().remove("appliedAt").remove("appliedFingerprint")
        .remove("appliedRobloxVersion").remove("appliedJson").apply()
}

/**
 * Where the flags go.
 *
 * Roblox's Android app carries the path /data/local/tmp/ClientAppSettings.json in its own code.
 * That folder belongs to the shell user, so Shizuku (or adb) can write there without root, and a
 * world-readable file in it can be read by apps. With root, the file is also copied into Roblox's
 * own settings folder, the location the DevForum documents for rooted Android.
 */
object Writer {
    const val TMP = "/data/local/tmp/ClientAppSettings.json"
    const val APP_DATA = "/data/data/${Roblox.PKG}"
    const val DATA = "$APP_DATA/files/exe/ClientSettings/ClientAppSettings.json"

    /** Set by the app at start, so the built-in connection can reconnect from anywhere. */
    @Volatile var appContext: Context? = null

    fun resolve(prefs: Prefs): Method = when (prefs.method) {
        Method.AUTO -> when {
            Shiz.granted() -> Method.SHIZUKU
            Adb.connected() -> Method.ADB
            prefs.rootOk -> Method.ROOT
            else -> Method.MANUAL
        }
        else -> prefs.method
    }

    fun exec(m: Method, cmd: String, stdin: ByteArray? = null, timeoutSec: Long = 30): Exec = when (m) {
        Method.SHIZUKU -> Shiz.exec(cmd, stdin, timeoutSec)
        Method.ADB -> Adb.exec(appContext, cmd, stdin, timeoutSec)
        Method.ROOT -> Root.exec(cmd, stdin, timeoutSec)
        else -> Exec.fail("Needs access: pair the built-in Wireless debugging on the Setup tab (or Shizuku, or root).")
    }

    /** Root, or Shizuku started with root, can also reach Roblox's private folder. */
    fun privileged(m: Method) = m == Method.ROOT || (m == Method.SHIZUKU && Shiz.uid() == 0)

    fun write(m: Method, json: String): Exec {
        val cmd = buildString {
            // Written next to the target and renamed, so Roblox never reads half a file.
            append("cat > $TMP.new && chmod 644 $TMP.new && mv -f $TMP.new $TMP")
            if (privileged(m)) {
                append(" && (chcon u:object_r:shell_data_file:s0 $TMP 2>/dev/null; true)")
                // Only into a files folder Roblox already made; creating it as root would leave
                // Roblox unable to write its own data.
                append(" && if [ -d $APP_DATA/files ]; then")
                append(" mkdir -p $APP_DATA/files/exe/ClientSettings && cp -f $TMP $DATA")
                append(" && chown -R `stat -c %u $APP_DATA`:`stat -c %g $APP_DATA` $APP_DATA/files/exe")
                append(" && chmod 644 $DATA && (restorecon -R $APP_DATA/files/exe 2>/dev/null; true)")
                append(" && echo \"also copied to $DATA\"; fi")
            }
            append(" && echo \"written to $TMP\"")
        }
        return exec(m, cmd, json.toByteArray())
    }

    fun remove(m: Method): Exec =
        exec(m, "rm -f $TMP" + (if (privileged(m)) " $DATA" else "") + " && echo removed")

    fun readBack(m: Method): Exec = exec(
        m,
        "ls -lZ $TMP 2>&1; echo; cat $TMP 2>&1" +
            if (privileged(m)) "; echo; echo '--- Roblox folder'; ls -lZ $DATA 2>&1" else "",
    )

    /** When Nightstrap last closed Roblox itself, so that isn't taken for a crash. */
    @Volatile var lastForceStop = 0L
        private set

    fun noteForceStop() {
        lastForceStop = System.currentTimeMillis()
    }

    fun forceStop(m: Method): Exec {
        noteForceStop()
        return exec(m, "am force-stop ${Roblox.PKG}")
    }

    /**
     * Puts the last applied flags back if the file is gone or different, or (with root) Roblox
     * updated and cleared its own folder. Blocking; returns what it did, or null if nothing.
     */
    fun ensureApplied(ctx: Context, prefs: Prefs): String? {
        // A benchmark writes its own flags for a while; don't fight it.
        if (!prefs.keepApplied || OverlayService.benchmarking) return null
        val json = prefs.appliedJson ?: return null
        val m = resolve(prefs)
        if (m == Method.MANUAL) return null
        val version = Roblox.versionCode(ctx)
        if (version == 0L) return null
        val updated = version != prefs.appliedRobloxVersion
        val priv = privileged(m)
        val r = exec(m, "cat $TMP 2>/dev/null; echo @@; " + (if (priv) "cat $DATA 2>/dev/null" else "true"))
        if (!r.out.contains("@@")) return null
        val (tmp, data) = r.out.split("@@").let { it[0] to it.getOrElse(1) { "" } }
        val needs = tmp.trim() != json.trim() || (priv && updated && data.trim() != json.trim())
        if (!needs) {
            if (updated) prefs.noteRobloxVersion(version)
            return null
        }
        val w = write(m, json)
        if (!w.ok) return null
        prefs.markApplied(prefs.appliedFingerprint ?: "", version, json)
        return if (updated) "Flags re-applied after the Roblox update" else "Flags re-applied"
    }

    /** Roblox's settings lines from the system log, to see whether it picked the file up. */
    fun log(m: Method): Exec = exec(
        m,
        "logcat -d -v time -t 20000 2>/dev/null | grep -iE 'ClientAppSettings|ClientSettings|LocalSettings|overrides' | tail -n 60",
        timeoutSec = 45,
    )

    /** For phones with neither: a copy in this app's folder, plus the adb line that moves it. */
    fun manualFile(ctx: Context, json: String): File {
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(dir, "ClientAppSettings.json").apply { writeText(json) }
    }

    fun adbCommand(file: File) =
        "adb shell \"cp '${file.absolutePath}' $TMP && chmod 644 $TMP\""
}
