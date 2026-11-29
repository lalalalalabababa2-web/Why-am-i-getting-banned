package app.nightstrap

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        applyTheme(Prefs(this).theme)
        OverlayService.createChannel(this)
        Writer.appContext = this
        // Built-in access: reconnect to Wireless debugging in the background if it was paired.
        if (Adb.paired(this)) kotlin.concurrent.thread(isDaemon = true) { Adb.connect(this) }
    }

    companion object {
        fun applyTheme(theme: Int) = AppCompatDelegate.setDefaultNightMode(
            when (theme) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES // 0 dark, 3 black
            },
        )
    }
}

/** Everything that has to happen before Roblox opens a game, wherever the join came from. */
object Joiner {
    /** Blocking: flags put back if needed, Roblox closed first if that option is on. */
    fun prepare(ctx: Context): String? {
        val prefs = Prefs(ctx)
        Shiz.awaitBinder(ctx)
        if (!Shiz.granted() && Adb.paired(ctx)) Adb.connect(ctx)
        val msg = runCatching { Writer.ensureApplied(ctx, prefs) }.getOrNull()
        val m = Writer.resolve(prefs)
        if (prefs.restartBeforeJoin && m != Method.MANUAL) {
            Writer.forceStop(m)
            Thread.sleep(500)
        }
        return msg
    }

    fun open(ctx: Context, placeId: Long, jobId: String?, name: String?): Boolean {
        Recents(ctx).add(placeId, jobId, name)
        return Roblox.open(ctx, Roblox.placeUri(placeId, jobId))
    }
}

/**
 * Where home-screen and long-press shortcuts land: joins a game with no screen of its own,
 * then gets out of the way.
 */
class JoinActivity : Activity() {
    companion object {
        const val ACTION = "app.nightstrap.JOIN"

        fun intent(ctx: Context, placeId: Long, name: String?) = Intent(ctx, JoinActivity::class.java)
            .setAction(ACTION).putExtra("placeId", placeId).putExtra("name", name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val placeId = intent.getLongExtra("placeId", 0)
        val jobId = intent.getStringExtra("jobId")
        val name = intent.getStringExtra("name")
        if (placeId <= 0) {
            finish()
            return
        }
        Toast.makeText(this, "Joining ${name ?: "place $placeId"}…", Toast.LENGTH_SHORT).show()
        thread {
            val msg = Joiner.prepare(this)
            runOnUiThread {
                msg?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
                if (!Joiner.open(this, placeId, jobId, name)) Toast.makeText(this, "Roblox isn't installed", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }
}

/** Turns the overlay on or off from the tile or a shortcut. An activity can start the service from anywhere. */
class ToggleOverlayActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            OverlayService.running -> OverlayService.stop(this)
            Settings.canDrawOverlays(this) -> OverlayService.start(this)
            else -> {
                Toast.makeText(this, "Allow Nightstrap to display over other apps", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        TileService.requestListeningState(this, android.content.ComponentName(this, OverlayTile::class.java))
        finish()
    }
}

/** Quick Settings tile for the overlay. */
class OverlayTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (OverlayService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val i = Intent(this, ToggleOverlayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}

object Shortcuts {
    private fun icon(ctx: Context, g: Roblox.Game): IconCompat {
        val f = File(ctx.filesDir, "icons/${g.universeId}.png")
        val b = if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        return if (b != null) IconCompat.createWithBitmap(b) else IconCompat.createWithResource(ctx, R.mipmap.ic_launcher)
    }

    private fun gameShortcut(ctx: Context, g: Roblox.Game) =
        ShortcutInfoCompat.Builder(ctx, "game-${g.placeId}")
            .setShortLabel(g.name.ifBlank { "Place ${g.placeId}" }.take(24))
            .setLongLabel("Join ${g.name.ifBlank { "place ${g.placeId}" }}".take(40))
            .setIcon(icon(ctx, g))
            .setIntent(JoinActivity.intent(ctx, g.placeId, g.name))
            .build()

    /** Asks the launcher to pin a game to the home screen. */
    fun pin(ctx: Context, g: Roblox.Game): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) return false
        return ShortcutManagerCompat.requestPinShortcut(ctx, gameShortcut(ctx, g), null)
    }

    /** Long-press menu on the app icon: the overlay switch and the first saved games. */
    fun update(ctx: Context) = runCatching {
        val overlay = ShortcutInfoCompat.Builder(ctx, "overlay")
            .setShortLabel("Overlay on/off")
            .setIcon(IconCompat.createWithResource(ctx, R.drawable.ic_shortcut_overlay))
            .setIntent(Intent(ctx, ToggleOverlayActivity::class.java).setAction(Intent.ACTION_VIEW))
            .build()
        val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(ctx).coerceAtMost(4)
        val games = Favorites(ctx).all().take((max - 1).coerceAtLeast(0)).map { gameShortcut(ctx, it) }
        ShortcutManagerCompat.setDynamicShortcuts(ctx, listOf(overlay) + games)
    }
}

/** Everything Nightstrap keeps, as one JSON file, and back. */
object Backup {
    private val FILES = listOf("flags", "settings", "favorites", "profiles", "recents", "sessions", "overlay")

    fun export(ctx: Context): String {
        val files = JSONObject()
        for (name in FILES) {
            val o = JSONObject()
            for ((k, v) in ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                val e = when (v) {
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is Set<*> -> JSONObject().put("t", "set").put("v", org.json.JSONArray(v.map { it.toString() }))
                    else -> null
                } ?: continue
                o.put(k, e)
            }
            files.put(name, o)
        }
        return JSONObject().put("app", "nightstrap").put("version", 1).put("files", files).toString(2)
    }

    /** Replaces each saved part found in the backup. Throws on a file that isn't a Nightstrap backup. */
    fun import(ctx: Context, text: String): Int {
        val root = JSONObject(text)
        require(root.optString("app") == "nightstrap") { "This isn't a Nightstrap backup" }
        val files = root.getJSONObject("files")
        var n = 0
        for (name in FILES) {
            val o = files.optJSONObject(name) ?: continue
            val e = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            for (k in o.keys()) {
                val item = o.getJSONObject(k)
                when (item.optString("t")) {
                    "s" -> e.putString(k, item.getString("v"))
                    "b" -> e.putBoolean(k, item.getBoolean("v"))
                    "i" -> e.putInt(k, item.getInt("v"))
                    "l" -> e.putLong(k, item.getLong("v"))
                    "f" -> e.putFloat(k, item.getDouble("v").toFloat())
                    "set" -> {
                        val a = item.getJSONArray("v")
                        e.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet())
                    }
                    else -> continue
                }
                n++
            }
            e.commit()
        }
        return n
    }
}
