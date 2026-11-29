package app.nightstrap

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Roblox {
    const val PKG = "com.roblox.client"

    fun info(ctx: Context): PackageInfo? = runCatching { ctx.packageManager.getPackageInfo(PKG, 0) }.getOrNull()

    fun versionCode(ctx: Context): Long = info(ctx)?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0

    fun launch(ctx: Context): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(PKG) ?: return false
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    /** Hands a roblox:// or roblox.com link straight to the Roblox app. */
    fun open(ctx: Context, uri: Uri): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(PKG).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    /** Roblox's documented deep link; gameInstanceId picks one server (a job ID). */
    fun placeUri(placeId: Long, jobId: String?): Uri = Uri.Builder()
        .scheme("roblox").authority("experiences").path("start")
        .appendQueryParameter("placeId", placeId.toString())
        .apply { if (!jobId.isNullOrBlank()) appendQueryParameter("gameInstanceId", jobId.trim()) }
        .build()

    sealed interface Target {
        data class Place(val placeId: Long, val jobId: String?) : Target
        /** Private-server, share and invite links: Roblox reads those itself. */
        data class Link(val uri: Uri) : Target
    }

    /** A place ID, a game page, a share or private-server link, or a roblox:// link. */
    fun parse(raw: String): Target? = runCatching {
        val s = raw.trim()
        if (s.isEmpty()) return null
        s.toLongOrNull()?.let { return if (it > 0) Target.Place(it, null) else null }
        val uri = Uri.parse(if ("://" in s) s else "https://$s")
        when (uri.scheme?.lowercase()) {
            "roblox", "robloxmobile" -> return Target.Link(uri)
            "http", "https" -> {}
            else -> return null
        }
        val host = uri.host?.lowercase() ?: return null
        if (host != "roblox.com" && !host.endsWith(".roblox.com") && host != "ro.blox.com") return null
        val path = uri.path ?: ""
        if (uri.getQueryParameter("privateServerLinkCode") != null || path.startsWith("/share") || host == "ro.blox.com") {
            return Target.Link(uri)
        }
        val placeId = Regex("/games/(\\d+)").find(path)?.groupValues?.get(1)?.toLongOrNull()
            ?: uri.getQueryParameter("placeId")?.toLongOrNull()
        val job = uri.getQueryParameter("gameInstanceId") ?: uri.getQueryParameter("jobId")
        if (placeId != null) Target.Place(placeId, job) else Target.Link(uri)
    }.getOrNull()

    data class Game(
        val placeId: Long,
        val universeId: Long,
        val name: String,
        val creator: String,
        val playing: Long,
        val iconUrl: String?,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("placeId", placeId).put("universeId", universeId).put("name", name)
            .put("creator", creator).put("playing", playing).put("iconUrl", iconUrl ?: "")

        companion object {
            fun from(o: JSONObject) = Game(
                o.optLong("placeId"), o.optLong("universeId"), o.optString("name"),
                o.optString("creator"), o.optLong("playing"), o.optString("iconUrl").ifBlank { null },
            )
        }
    }

    /** Name, creator, player count and icon from Roblox's public web APIs. Blocking. */
    fun lookup(placeId: Long): Game {
        val universe = JSONObject(http("https://apis.roblox.com/universes/v1/places/$placeId/universe")).optLong("universeId", 0)
        if (universe == 0L) throw IOException("No game found for place $placeId")
        val data = JSONObject(http("https://games.roblox.com/v1/games?universeIds=$universe")).optJSONArray("data")
        val g = data?.optJSONObject(0) ?: throw IOException("Roblox returned nothing for place $placeId")
        val icon = runCatching {
            JSONObject(http("https://thumbnails.roblox.com/v1/games/icons?universeIds=$universe&returnPolicy=PlaceHolder&size=150x150&format=Png&isCircular=false"))
                .getJSONArray("data").getJSONObject(0).optString("imageUrl").ifBlank { null }
        }.getOrNull()
        return Game(placeId, universe, g.optString("name"), g.optJSONObject("creator")?.optString("name") ?: "", g.optLong("playing"), icon)
    }

    /** The game's icon, cached in the app's files. Blocking. */
    fun icon(ctx: Context, g: Game): Bitmap? {
        val f = File(ctx.filesDir, "icons/${g.universeId}.png")
        if (!f.exists()) {
            val url = g.iconUrl ?: return null
            val bytes = runCatching { download(url) }.getOrNull() ?: return null
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        return BitmapFactory.decodeFile(f.absolutePath)
    }

    private fun connect(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 15_000
        setRequestProperty("User-Agent", "Nightstrap/1.0 (Android)")
        setRequestProperty("Accept", "application/json, image/png, */*")
    }

    private fun http(url: String): String {
        val c = connect(url)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} from ${URL(url).host}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String): ByteArray {
        val c = connect(url)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}

/** Saved games, newest first. */
class Favorites(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("favorites", Context.MODE_PRIVATE)

    fun all(): List<Roblox.Game> = runCatching {
        val a = JSONArray(prefs.getString("list", "[]"))
        (0 until a.length()).map { Roblox.Game.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun contains(placeId: Long) = all().any { it.placeId == placeId }

    fun add(g: Roblox.Game) = save(listOf(g) + all().filter { it.placeId != g.placeId })

    fun remove(placeId: Long) = save(all().filter { it.placeId != placeId })

    private fun save(list: List<Roblox.Game>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        prefs.edit().putString("list", a.toString()).apply()
    }
}
