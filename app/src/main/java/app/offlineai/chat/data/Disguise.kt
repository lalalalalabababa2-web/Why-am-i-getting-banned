package app.offlineai.chat.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/**
 * Hidden as a game: the launcher shows "Ping Pong" with a game's icon instead of the app, and
 * opens a real ping pong game. The secret code, typed as the player name in the game's settings,
 * opens the app. Only a hash of the code is kept.
 */
object Disguise {
    private const val APP = "app.offlineai.chat.Launcher"
    private const val GAME = "app.offlineai.chat.GameLauncher"
    /** Sharing to the app from others (and Ask Nyx over picked words): it would give the app away. */
    private const val SHARE = "app.offlineai.chat.ui.ShareActivity"
    /** The home screen widget: it would give the app away too. */
    private const val WIDGET = "app.offlineai.chat.ui.AskWidget"

    private fun hash(code: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(("nyx:" + code.trim().lowercase()).toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }

    fun matches(s: Settings, typed: String): Boolean =
        s.disguised && s.disguiseCode.isNotEmpty() && typed.isNotBlank() && hash(typed) == s.disguiseCode

    /** Hides the app behind the game, with [code] as the way back in. */
    fun enable(context: Context, s: Settings, code: String) {
        s.disguiseCode = hash(code)
        s.disguised = true
        apply(context, true)
    }

    fun disable(context: Context, s: Settings) {
        s.disguised = false
        s.disguiseCode = ""
        apply(context, false)
    }

    /** Puts the launcher entry that matches the setting in place (also after an update). */
    fun apply(context: Context, hidden: Boolean) {
        val pm = context.packageManager
        fun set(name: String, on: Boolean) {
            val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            val c = ComponentName(context.packageName, name)
            val now = pm.getComponentEnabledSetting(c)
            // never touched yet: it is as the manifest has it (the app on, the game off); changing
            // that to the same thing would only make launchers redo their icons
            val isOn = now == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (now == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && name != GAME)
            if (isOn != on) pm.setComponentEnabledSetting(c, state, PackageManager.DONT_KILL_APP)
        }
        // the new entry first, so the app never has no entry at all
        if (hidden) {
            set(GAME, true)
            set(APP, false)
        } else {
            set(APP, true)
            set(GAME, false)
        }
        set(SHARE, !hidden)
        set(WIDGET, !hidden)
    }

    /** Raised when the game's icon or name changes, so the launcher is made to show the new ones. */
    const val GAME_ICON = 3

    /**
     * Launchers keep an entry's icon and name as they first saw them: after an update that changed
     * the game's, its entry is taken away and put back, so they show the new ones.
     */
    fun refresh(context: Context) {
        val pm = context.packageManager
        val c = ComponentName(context.packageName, GAME)
        pm.setComponentEnabledSetting(c, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(c, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
    }

    /** The name shown in the recent apps and notifications while hidden. */
    const val GAME_NAME = "Ping Pong Pro"
}
