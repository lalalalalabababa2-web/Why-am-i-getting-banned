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
import java.net.URLEncoder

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

    /** The rest of a game's page: likes, visits, size, last update. */
    data class Details(val visits: Long, val maxPlayers: Int, val favorites: Long, val updated: String, val up: Long, val down: Long) {
        val likePct: Int? get() = if (up + down > 0) (100 * up / (up + down)).toInt() else null
    }

    /** Blocking. */
    fun details(universeId: Long): Details {
        val g = JSONObject(http("https://games.roblox.com/v1/games?universeIds=$universeId")).getJSONArray("data").getJSONObject(0)
        val v = runCatching {
            JSONObject(http("https://games.roblox.com/v1/games/votes?universeIds=$universeId")).getJSONArray("data").getJSONObject(0)
        }.getOrNull()
        return Details(
            g.optLong("visits"), g.optInt("maxPlayers"), g.optLong("favoritedCount"), g.optString("updated").take(10),
            v?.optLong("upVotes") ?: 0, v?.optLong("downVotes") ?: 0,
        )
    }

    data class Hit(val game: Game, val up: Long, val down: Long) {
        val likePct: Int? get() = if (up + down > 0) (100 * up / (up + down)).toInt() else null
    }

    /** Roblox's own search, the one its app uses. Blocking. */
    fun search(query: String): List<Hit> {
        val url = "https://apis.roblox.com/search-api/omni-search?searchQuery=" + URLEncoder.encode(query, "UTF-8") +
            "&pageToken=&sessionId=" + java.util.UUID.randomUUID() + "&pageType=all"
        val hits = parseSearch(http(url)).take(20)
        if (hits.isEmpty()) return hits
        // Icons for all of them in one request.
        val icons = runCatching {
            val ids = hits.joinToString(",") { it.game.universeId.toString() }
            val a = JSONObject(http("https://thumbnails.roblox.com/v1/games/icons?universeIds=$ids&returnPolicy=PlaceHolder&size=150x150&format=Png&isCircular=false"))
                .getJSONArray("data")
            (0 until a.length()).associate { a.getJSONObject(it).optLong("targetId") to a.getJSONObject(it).optString("imageUrl") }
        }.getOrDefault(emptyMap())
        return hits.map { h -> h.copy(game = h.game.copy(iconUrl = icons[h.game.universeId]?.ifBlank { null })) }
    }

    fun parseSearch(json: String): List<Hit> {
        val out = ArrayList<Hit>()
        val groups = JSONObject(json).optJSONArray("searchResults") ?: return out
        for (i in 0 until groups.length()) {
            val g = groups.optJSONObject(i) ?: continue
            if (g.optString("contentGroupType") != "Game") continue
            val contents = g.optJSONArray("contents") ?: continue
            for (j in 0 until contents.length()) {
                val c = contents.optJSONObject(j) ?: continue
                if (c.optBoolean("isSponsored")) continue
                val place = c.optLong("rootPlaceId")
                if (place <= 0 || out.any { it.game.placeId == place }) continue
                out += Hit(
                    Game(place, c.optLong("universeId"), c.optString("name"), c.optString("creatorName"), c.optLong("playerCount"), null),
                    c.optLong("totalUpVotes"), c.optLong("totalDownVotes"),
                )
            }
        }
        return out
    }

    fun webUrl(placeId: Long) = "https://www.roblox.com/games/$placeId"

    /** A server Roblox said it joined, from its log. */
    data class Join(val jobId: String?, val placeId: Long?, val ip: String)

    private val joinRe = Regex("Joining game '([0-9a-fA-F-]{8,})' place (\\d+) at ([0-9a-fA-F.:]+)")
    private val udmuxRe = Regex("Connecting to UDMUX server ([0-9a-fA-F.:]+?):(\\d+)")
    /** The PC client's wording: "UDMUX Address = <ip>, Port = <port> | RCC Server Address = <ip>, Port = …". */
    private val udmuxAddrRe = Regex("UDMUX Address = ([0-9a-fA-F.:]+?),")
    private val rccRe = Regex("RCC Server Address = ([0-9a-fA-F.:]+?),")

    /** Reads the lines Roblox logs when it joins a server, in the Android and PC client's wordings. */
    fun parseJoin(line: String): Join? {
        joinRe.find(line)?.let { return Join(it.groupValues[1], it.groupValues[2].toLongOrNull(), it.groupValues[3]) }
        udmuxRe.find(line)?.let { return Join(null, null, it.groupValues[1]) }
        udmuxAddrRe.find(line)?.let { return Join(null, null, it.groupValues[1]) }
        rccRe.find(line)?.let { return Join(null, null, it.groupValues[1]) }
        return null
    }

    private val geoCache = HashMap<String, String>()

    /** "City, Region, CC" for an IP, from ipinfo.io (what the PC bootstrappers use). Blocking, cached. */
    fun geo(ip: String): String? {
        synchronized(geoCache) { geoCache[ip]?.let { return it } }
        val o = runCatching { JSONObject(http("https://ipinfo.io/$ip/json")) }.getOrNull() ?: return null
        val parts = listOf(o.optString("city"), o.optString("region"), o.optString("country"))
            .filter { it.isNotBlank() }.distinct()
        if (parts.isEmpty()) return null
        val s = parts.joinToString(", ")
        synchronized(geoCache) { geoCache[ip] = s }
        return s
    }

    data class Server(val id: String, val playing: Int, val maxPlayers: Int, val ping: Int?, val fps: Double?)
    class ServerPage(val servers: List<Server>, val next: String?)

    /** Public servers of a place, fullest or emptiest first, 25 at a time. Blocking. */
    fun servers(placeId: Long, fullestFirst: Boolean, cursor: String?): ServerPage {
        val url = "https://games.roblox.com/v1/games/$placeId/servers/Public" +
            "?sortOrder=${if (fullestFirst) "Desc" else "Asc"}&excludeFullGames=true&limit=25" +
            (cursor?.let { "&cursor=" + URLEncoder.encode(it, "UTF-8") } ?: "")
        val o = JSONObject(http(url))
        val a = o.optJSONArray("data") ?: JSONArray()
        val list = (0 until a.length()).mapNotNull { i ->
            val s = a.optJSONObject(i) ?: return@mapNotNull null
            Server(
                s.optString("id"), s.optInt("playing"), s.optInt("maxPlayers"),
                if (s.has("ping")) s.optInt("ping") else null,
                if (s.has("fps")) s.optDouble("fps") else null,
            )
        }.filter { it.id.isNotBlank() }
        return ServerPage(list, o.optString("nextPageCursor").takeIf { it.isNotBlank() && it != "null" })
    }

    /**
     * Up to [pages] × 25 open servers (fullest first, where ping averages mean the most), sorted by
     * the servers' average ping. Blocking.
     */
    fun lowestPing(placeId: Long, pages: Int = 4): List<Server> {
        val all = ArrayList<Server>()
        var cursor: String? = null
        for (n in 0 until pages) {
            val page = servers(placeId, true, cursor)
            all += page.servers
            cursor = page.next ?: break
        }
        return all.distinctBy { it.id }.sortedWith(compareBy<Server> { it.ping ?: Int.MAX_VALUE }.thenByDescending { it.playing })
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

/** The last games and servers joined through Nightstrap, newest first. */
class Recents(ctx: Context) {
    data class Recent(val placeId: Long, val jobId: String?, val name: String, val at: Long, val where: String = "")

    private val prefs = ctx.getSharedPreferences("recents", Context.MODE_PRIVATE)

    fun all(): List<Recent> = runCatching {
        val a = JSONArray(prefs.getString("list", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Recent(o.optLong("placeId"), o.optString("jobId").ifBlank { null }, o.optString("name"), o.optLong("at"), o.optString("where"))
        }
    }.getOrDefault(emptyList())

    fun add(placeId: Long, jobId: String?, name: String?, where: String = "") {
        val known = name?.ifBlank { null } ?: all().firstOrNull { it.placeId == placeId && it.name.isNotBlank() }?.name ?: ""
        val r = Recent(placeId, jobId?.ifBlank { null }, known, System.currentTimeMillis(), where)
        save((listOf(r) + all().filter { it.placeId != placeId || it.jobId != r.jobId }).take(15))
    }

    /** A server joined inside Roblox, seen in its log: recorded once, with where it is. */
    fun noteJoin(j: Roblox.Join, where: String?) {
        val place = j.placeId ?: return
        val list = all()
        if (j.jobId != null && list.any { it.jobId == j.jobId }) {
            if (where != null) save(list.map { if (it.jobId == j.jobId) it.copy(where = where) else it })
            return
        }
        add(place, j.jobId, null, where ?: "")
    }

    fun setName(placeId: Long, name: String) = save(all().map { if (it.placeId == placeId) it.copy(name = name) else it })

    fun clear() = save(emptyList())

    private fun save(list: List<Recent>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("placeId", it.placeId).put("jobId", it.jobId ?: "").put("name", it.name).put("at", it.at).put("where", it.where))
        }
        prefs.edit().putString("list", a.toString()).apply()
    }
}
