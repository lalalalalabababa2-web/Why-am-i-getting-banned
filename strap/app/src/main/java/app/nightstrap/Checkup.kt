package app.nightstrap

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Walks through everything that has to be right for flags to reach Roblox, and says what isn't. */
object Checkup {
    enum class Fix { INSTALL_ROBLOX, SETUP_SHIZUKU, REAPPLY, OVERLAY_PERMISSION, NOTIFICATIONS }

    /** ok: true pass, false problem, null just information. */
    data class Item(val title: String, val ok: Boolean?, val detail: String, val fix: Fix? = null)

    /** Blocking: runs shell commands. */
    fun run(ctx: Context, prefs: Prefs, store: FlagStore): List<Item> {
        val out = ArrayList<Item>()
        val info = Roblox.info(ctx)
        out += if (info == null) Item("Roblox installed", false, "Roblox isn't installed.", Fix.INSTALL_ROBLOX)
        else Item("Roblox installed", true, "Version ${info.versionName}.")

        val m = Writer.resolve(prefs)
        out += when (m) {
            Method.SHIZUKU -> Item("Access", true, "Shizuku, running as uid ${Shiz.uid()}.")
            Method.ADB -> Item("Access", true, "Built-in, through Wireless debugging.")
            Method.ROOT -> Item("Access", true, "Root.")
            else -> Item(
                "Access", false,
                if (Shiz.running()) "Shizuku is running but hasn't allowed Nightstrap yet."
                else "No access yet, so Nightstrap can't write the file itself. Pair Wireless debugging on the Setup tab.",
                Fix.SETUP_SHIZUKU,
            )
        }

        if (m != Method.MANUAL) {
            val t = Writer.exec(m, "echo ok > /data/local/tmp/.nightstrap-test && cat /data/local/tmp/.nightstrap-test && rm -f /data/local/tmp/.nightstrap-test")
            out += if (t.ok && t.out.trim() == "ok") Item("Can write to /data/local/tmp", true, "A test file went in and came back.")
            else Item("Can write to /data/local/tmp", false, t.text.ifBlank { "The test write failed." })

            val ls = Writer.exec(m, "ls -lZ ${Writer.TMP} 2>&1")
            val present = ls.ok && !ls.out.contains("No such file")
            if (!present) {
                out += Item(
                    "Flag file on the phone", false,
                    if (prefs.appliedJson == null) "Nothing applied yet." else "The file is missing.",
                    Fix.REAPPLY,
                )
            } else {
                val l = ls.out.trim()
                val readable = l.startsWith("-rw-r--r--") || l.startsWith("-rw-rw-r--") || l.startsWith("-rwxr-xr-x")
                out += Item(
                    "Flag file readable by Roblox", readable,
                    if (readable) "Permissions ${l.take(10)}." else "Permissions are ${l.take(10)}; Roblox needs read access.",
                    if (readable) null else Fix.REAPPLY,
                )
                val label = l.contains("shell_data_file")
                out += Item(
                    "SELinux label", if (label) true else null,
                    if (label) "shell_data_file, which apps may read." else "Not the usual shell_data_file label: ${l.substringAfter(" u:", "").substringBefore(" ").ifBlank { "unknown" }}.",
                )
                val cat = Writer.exec(m, "cat ${Writer.TMP}")
                val applied = prefs.appliedJson
                out += when {
                    applied == null -> Item("Matches what you applied", null, "This phone has a file Nightstrap didn't write (or its record was cleared).")
                    cat.out.trim() == applied.trim() -> Item("Matches what you applied", true, "Byte for byte.")
                    else -> Item("Matches what you applied", false, "Something changed the file since you applied.", Fix.REAPPLY)
                }
            }

            if (Writer.privileged(m)) {
                val d = Writer.exec(m, "ls -lZ ${Writer.DATA} 2>&1")
                out += if (d.ok && !d.out.contains("No such file")) Item("Copy in Roblox's folder", true, "Present.")
                else Item("Copy in Roblox's folder", false, "Missing; Roblox clears it when it updates.", Fix.REAPPLY)
            }
        }

        if (info != null && prefs.appliedAt > 0) {
            val v = Roblox.versionCode(ctx)
            out += if (v == prefs.appliedRobloxVersion) Item("Roblox version since applying", true, "Unchanged.")
            else Item("Roblox version since applying", null, "Roblox updated after you applied." + if (prefs.keepApplied) " Keep applied will check the file." else "", Fix.REAPPLY)
        }

        val bad = store.entries.mapNotNull { (k, v) -> FlagNames.problem(k, v)?.let { k } }
        out += if (bad.isEmpty()) Item("Flag names and values", true, "All ${store.size} look right.")
        else Item("Flag names and values", false, "Check: ${bad.joinToString(", ")}.")
        val allowed = store.entries.count { it.first in Allowlist }
        out += Item("Flags Roblox listens to", if (store.size == 0) null else allowed > 0, "$allowed of ${store.size} are on Roblox's allowlist.")

        val overlayOk = Settings.canDrawOverlays(ctx)
        out += Item(
            "Overlay permission", if (overlayOk) true else null,
            if (overlayOk) "Allowed." else "Needed only for the performance overlay.",
            if (overlayOk) null else Fix.OVERLAY_PERMISSION,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            val n = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            out += Item(
                "Notifications", if (n) true else null,
                if (n) "Allowed." else "The overlay's notification (with Stop) stays hidden without it.",
                if (n) null else Fix.NOTIFICATIONS,
            )
        }

        if (m != Method.MANUAL) {
            if (Build.VERSION.SDK_INT >= 33) {
                val gm = GameMode.status(m)
                val t = gm.text
                val ok = Regex("standard|performance|battery|custom", RegexOption.IGNORE_CASE).containsMatchIn(t) &&
                    !Regex("not (a )?game|error|exception|unknown", RegexOption.IGNORE_CASE).containsMatchIn(t)
                out += Item(
                    "Android Game Mode", if (ok) true else null,
                    if (ok) "Available for Roblox. ${t.lines().firstOrNull()?.trim()?.take(90) ?: ""}"
                    else "Android didn't offer it for Roblox: ${t.take(140).ifBlank { "no answer" }}",
                )
            } else {
                out += Item("Android Game Mode", null, "Needs Android 13 or newer.")
            }
            val log = Writer.exec(m, "logcat -d -v raw -t 50000 2>/dev/null | grep -c -F 'Connecting to UDMUX'")
            val n = log.out.trim().toIntOrNull() ?: 0
            out += Item(
                "Server location", if (n > 0) true else null,
                if (n > 0) "Roblox's join lines are in the system log, so the server's city can be shown."
                else "No join lines in the log yet. Join a game with the overlay on, then check again.",
            )

            val running = Writer.exec(m, "pidof ${Roblox.PKG}").out.isNotBlank()
            val best = Writer.exec(m, StatsSampler.BEST_LAYER).out.trim()
            val frames = best.substringBefore(' ').toIntOrNull() ?: 0
            out += Item(
                "FPS for the overlay", if (frames > 0) true else null,
                when {
                    frames > 0 -> "Reading Roblox's frames from ${best.substringAfter(' ').take(60)}."
                    running -> "Roblox is running but no layer of it has frames right now. Run this while a game is on screen, or use Diagnostics on the Overlay tab."
                    else -> "Open a game and run this again to check Roblox's frames."
                },
            )
        }
        return out
    }
}
