package app.fftracker.overlay

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the reason the app last stopped by itself, so the main screen can show it.
 *
 * - A Java crash: the stack trace is written to a file just before the app goes down.
 * - A crash in native code (a GPU driver, the model runtime): Android keeps its own record
 *   (ApplicationExitInfo). On Android 12 and later that record holds the crash report, and the
 *   readable lines from it (signal, crashing library, abort message) are shown.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"
    private const val SEEN = "crash_seen_at"

    /** Writes any uncaught Java crash to a file, then lets Android handle it as usual. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, previous))
    }

    private class Handler(
        private val app: Context,
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                File(app.filesDir, FILE).writeText(
                    "${System.currentTimeMillis()}\nthread ${t.name}\n" + sw.toString().take(6000)
                )
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** The last crash or freeze not shown yet, as text for the main screen, or null. Shown once. */
    fun takeNew(context: Context): String? {
        val prefs = context.getSharedPreferences(TrackerService.PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val am = context.getSystemService(ActivityManager::class.java)
        val exits = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 5) }
            .getOrDefault(emptyList())
        val bad = exits.firstOrNull {
            it.timestamp > seen && it.reason in setOf(
                ApplicationExitInfo.REASON_CRASH,
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_ANR,
                ApplicationExitInfo.REASON_LOW_MEMORY,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            )
        } ?: return null
        prefs.edit().putLong(SEEN, bad.timestamp).apply()

        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(bad.timestamp))
        val sb = StringBuilder("Last time the app stopped at $time: ${reasonName(bad.reason)}")
        bad.description?.takeIf { it.isNotBlank() }?.let { sb.append("\n").append(it.take(300)) }
        when (bad.reason) {
            ApplicationExitInfo.REASON_CRASH -> javaTrace(context, bad.timestamp)?.let { sb.append("\n").append(it) }
            ApplicationExitInfo.REASON_CRASH_NATIVE -> nativeLines(bad)?.let { sb.append("\n").append(it) }
            ApplicationExitInfo.REASON_ANR -> sb.append("\n(the app froze for several seconds)")
        }
        Log.w(Detector.TAG, sb.toString())
        return sb.toString()
    }

    private fun javaTrace(context: Context, exitAt: Long): String? {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return null
        val lines = f.readLines()
        val at = lines.firstOrNull()?.toLongOrNull() ?: return null
        if (at < exitAt - 60_000) return null  // from an older crash
        return lines.drop(1).take(14).joinToString("\n")
    }

    /** Readable lines from a native crash report: what went wrong and in which libraries. */
    private fun nativeLines(info: ApplicationExitInfo): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val bytes = runCatching { info.traceInputStream?.use { it.readBytes() } }.getOrNull() ?: return null
        // The report is a protobuf; its text fields come out as runs of printable characters.
        val runs = ArrayList<String>()
        val cur = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) cur.append(c.toChar()) else {
                if (cur.length >= 6) runs.add(cur.toString())
                cur.setLength(0)
            }
        }
        if (cur.length >= 6) runs.add(cur.toString())
        val keep = LinkedHashSet<String>()
        for (r in runs) {
            val l = r.lowercase(Locale.US)
            if ("sig" in l || "abort" in l || "fault" in l || ".so" in l || "assert" in l ||
                "fatal" in l || "error" in l || "fail" in l || "thread" in l || "bot-" in l
            ) keep.add(r.take(160))
            if (keep.size >= 18) break
        }
        return keep.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "crash (Java)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in native code (GPU driver or model runtime)"
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android for memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed by Android for using too much"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        else -> "reason $r"
    }
}
