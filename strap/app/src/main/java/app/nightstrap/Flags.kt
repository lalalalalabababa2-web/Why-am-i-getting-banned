package app.nightstrap

import android.content.Context
import org.json.JSONObject

/**
 * Roblox's allowlist for local flags, from its DevForum announcement of 29 September 2025
 * ("Allowlist for local client configuration via Fast Flags"). The client ignores every other
 * flag in ClientAppSettings.json. Roblox can change the list at any time; update it here.
 */
object Allowlist {
    val names: Set<String> = linkedSetOf(
        // Geometry
        "DFIntCSGLevelOfDetailSwitchingDistance",
        "DFIntCSGLevelOfDetailSwitchingDistanceL12",
        "DFIntCSGLevelOfDetailSwitchingDistanceL23",
        "DFIntCSGLevelOfDetailSwitchingDistanceL34",
        // Rendering
        "FFlagHandleAltEnterFullscreenManually",
        "DFFlagTextureQualityOverrideEnabled",
        "DFIntTextureQualityOverride",
        "FIntDebugForceMSAASamples",
        "DFFlagDisableDPIScale",
        "FFlagDebugGraphicsPreferD3D11",
        "FFlagDebugSkyGray",
        "DFFlagDebugPauseVoxelizer",
        "DFIntDebugFRMQualityLevelOverride",
        "FIntFRMMaxGrassDistance",
        "FIntFRMMinGrassDistance",
        "FFlagDebugGraphicsPreferVulkan",
        "FFlagDebugGraphicsPreferOpenGL",
        // User interface
        "FIntGrassMovementReducedMotionFactor",
    )

    operator fun contains(name: String) = name in names

    /** What each allowlisted flag does, shown when you open it in the list. */
    val about: Map<String, String> = mapOf(
        "DFIntCSGLevelOfDetailSwitchingDistance" to "Distance (studs) at which meshes and unions drop from full detail to the next level. 0 drops them straight away; bigger keeps full detail further out.",
        "DFIntCSGLevelOfDetailSwitchingDistanceL12" to "Distance for the second level-of-detail step. 0 = lowest detail at once.",
        "DFIntCSGLevelOfDetailSwitchingDistanceL23" to "Distance for the third level-of-detail step. 0 = lowest detail at once.",
        "DFIntCSGLevelOfDetailSwitchingDistanceL34" to "Distance for the last level-of-detail step. 0 = lowest detail at once.",
        "FFlagHandleAltEnterFullscreenManually" to "PC only: how Alt+Enter switches fullscreen. Does nothing on a phone.",
        "DFFlagTextureQualityOverrideEnabled" to "Turns on the texture quality override (DFIntTextureQualityOverride).",
        "DFIntTextureQualityOverride" to "Texture quality from 0 (lowest) to 3 (highest). Needs DFFlagTextureQualityOverrideEnabled = True.",
        "FIntDebugForceMSAASamples" to "Anti-aliasing samples: 1 is off, then 2, 4 or 8. More smooths edges and costs GPU time.",
        "DFFlagDisableDPIScale" to "Renders without display scaling. On PC that means native resolution: sharper and heavier.",
        "FFlagDebugGraphicsPreferD3D11" to "PC only: prefer Direct3D 11.",
        "FFlagDebugSkyGray" to "Replaces the skybox with flat gray.",
        "DFFlagDebugPauseVoxelizer" to "Stops the voxel lighting from updating. Saves GPU work; lighting stays as it was.",
        "DFIntDebugFRMQualityLevelOverride" to "Forces the graphics level from 1 (lowest) to 21 (highest), over the in-game slider.",
        "FIntFRMMaxGrassDistance" to "Distance (studs) where terrain grass fades out. 0 with the minimum at 0 removes grass.",
        "FIntFRMMinGrassDistance" to "Distance (studs) where terrain grass starts fading.",
        "FFlagDebugGraphicsPreferVulkan" to "Prefer Vulkan for rendering. Often smoother on recent phones.",
        "FFlagDebugGraphicsPreferOpenGL" to "Prefer OpenGL ES for rendering. Can fix flicker or crashes on older GPUs.",
        "FIntGrassMovementReducedMotionFactor" to "How much grass sways under reduced motion. 0 keeps it still.",
    )
}

/** The flags the curated controls on the Flags tab drive. */
object F {
    const val VULKAN = "FFlagDebugGraphicsPreferVulkan"
    const val OPENGL = "FFlagDebugGraphicsPreferOpenGL"
    const val MSAA = "FIntDebugForceMSAASamples"
    const val QUALITY = "DFIntDebugFRMQualityLevelOverride"
    const val TEX_ON = "DFFlagTextureQualityOverrideEnabled"
    const val TEX = "DFIntTextureQualityOverride"
    const val DPI = "DFFlagDisableDPIScale"
    const val SKY = "FFlagDebugSkyGray"
    const val VOXEL = "DFFlagDebugPauseVoxelizer"
    const val GRASS_MIN = "FIntFRMMinGrassDistance"
    const val GRASS_MAX = "FIntFRMMaxGrassDistance"
    const val GRASS_MOTION = "FIntGrassMovementReducedMotionFactor"
    val LOD = listOf(
        "DFIntCSGLevelOfDetailSwitchingDistance",
        "DFIntCSGLevelOfDetailSwitchingDistanceL12",
        "DFIntCSGLevelOfDetailSwitchingDistanceL23",
        "DFIntCSGLevelOfDetailSwitchingDistanceL34",
    )
}

enum class FlagType { Bool, Int, Str }

object FlagNames {
    private val valid = Regex("^D?F(Flag|Int|String|Log)[A-Za-z0-9_]+$")

    fun isValid(name: String) = valid.matches(name)

    /** Roblox flag names say their type: FFlag is true/false, FInt a number, FString text. */
    fun type(name: String) = when {
        name.startsWith("FFlag") || name.startsWith("DFFlag") -> FlagType.Bool
        name.startsWith("FInt") || name.startsWith("DFInt") || name.startsWith("FLog") || name.startsWith("DFLog") -> FlagType.Int
        else -> FlagType.Str
    }

    /**
     * Every value is stored and written as a string, true/false as "True"/"False": the spelling
     * Roblox's own settings files use, and what Bloxstrap-style JSON people paste in carries.
     */
    fun normalize(name: String, v: Any?): String? = when (v) {
        null, JSONObject.NULL -> null
        is Boolean -> if (v) "True" else "False"
        is Int, is Long -> v.toString()
        is Number -> {
            val d = v.toDouble()
            if (!d.isInfinite() && d == Math.floor(d)) d.toLong().toString() else d.toString()
        }
        else -> {
            val s = v.toString().trim()
            if (type(name) == FlagType.Bool) when (s.lowercase()) {
                "true", "1", "yes", "on" -> "True"
                "false", "0", "no", "off" -> "False"
                else -> s
            } else s
        }
    }

    /** Why a name/value pair would not work, or null when it is fine. */
    fun problem(name: String, value: String): String? {
        if (!isValid(name)) return "Flag names start with FFlag, DFFlag, FInt, DFInt, FString, DFString, FLog or DFLog, then letters and digits."
        return when (type(name)) {
            FlagType.Bool -> if (value != "True" && value != "False") "This is an on/off flag: True or False." else null
            FlagType.Int -> if (value.toLongOrNull() == null) "This flag takes a whole number." else null
            FlagType.Str -> null
        }
    }

    fun hint(name: String): String = when {
        name.isBlank() -> "The name sets the type: FFlag/DFFlag on or off, FInt/DFInt a number, FString text."
        !isValid(name) -> "Not a flag name yet."
        else -> {
            val t = when (type(name)) {
                FlagType.Bool -> "On/off flag: True or False."
                FlagType.Int -> "Number flag."
                FlagType.Str -> "Text flag."
            }
            if (name in Allowlist) "$t On Roblox's allowlist." else "$t Not on Roblox's allowlist, so Roblox will ignore it."
        }
    }
}

/** The flag set being edited, kept in order and saved on every change. */
class FlagStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("flags", Context.MODE_PRIVATE)
    private val map = LinkedHashMap<String, String>()
    private val history = ArrayDeque<String>()
    private var lastSnapshot = 0L

    init {
        prefs.getString("json", null)?.let { s ->
            runCatching {
                val o = JSONObject(s)
                for (k in o.keys()) map[k] = o.optString(k)
            }
        }
    }

    val entries: List<Pair<String, String>> get() = map.entries.map { it.key to it.value }
    val size: Int get() = map.size

    operator fun get(name: String): String? = map[name]

    fun set(name: String, value: String?) {
        if (map[name] == value) return
        snapshot()
        if (value == null) map.remove(name) else map[name] = value
        save()
    }

    fun setAll(values: Map<String, String?>) {
        snapshot()
        for ((k, v) in values) if (v == null) map.remove(k) else map[k] = v
        save()
    }

    fun clear() {
        snapshot()
        map.clear()
        save()
    }

    /** Remembers the list before a change. Quick runs (a slider being dragged) count as one change. */
    private fun snapshot() {
        val now = System.currentTimeMillis()
        if (now - lastSnapshot > 800 || history.isEmpty()) {
            val json = toJson()
            if (history.lastOrNull() != json) {
                history.addLast(json)
                if (history.size > 30) history.removeFirst()
            }
        }
        lastSnapshot = now
    }

    val canUndo: Boolean get() = history.isNotEmpty()

    /** Back to the list as it was before the last change. */
    fun undo(): Boolean {
        val prev = history.removeLastOrNull() ?: return false
        map.clear()
        runCatching {
            val o = JSONObject(prev)
            for (k in o.keys()) map[k] = o.optString(k)
        }
        lastSnapshot = 0
        save()
        return true
    }

    /** What changed against a written file: added, removed, changed. */
    fun diff(json: String?): Triple<Int, Int, Int> {
        val old = LinkedHashMap<String, String>()
        json?.let { runCatching { val o = JSONObject(it); for (k in o.keys()) old[k] = o.optString(k) } }
        val added = map.keys.count { it !in old }
        val removed = old.keys.count { it !in map }
        val changed = map.count { (k, v) -> old[k] != null && old[k] != v }
        return Triple(added, removed, changed)
    }

    /** ClientAppSettings.json as it is written to the phone. */
    fun toJson(): String = json(map)

    companion object {
        fun json(map: Map<String, String>): String {
            if (map.isEmpty()) return "{}\n"
            val sb = StringBuilder("{\n")
            map.entries.forEachIndexed { i, (k, v) ->
                sb.append("  ").append(JSONObject.quote(k)).append(": ").append(JSONObject.quote(v))
                if (i < map.size - 1) sb.append(',')
                sb.append('\n')
            }
            return sb.append("}\n").toString()
        }
    }

    /** Reads pasted JSON. Throws [org.json.JSONException] when it is not a JSON object. */
    fun importJson(text: String, replace: Boolean): Int {
        val o = JSONObject(text.trim())
        val incoming = LinkedHashMap<String, String>()
        for (k in o.keys()) FlagNames.normalize(k, o.opt(k))?.let { incoming[k.trim()] = it }
        snapshot()
        lastSnapshot = 0
        if (replace) map.clear()
        map.putAll(incoming)
        save()
        return incoming.size
    }

    fun fingerprint(): String = toJson().hashCode().toString(16)

    private fun save() = prefs.edit().putString("json", toJson()).apply()
}

/** One-tap starting points. Each resets the allowlisted flags and leaves custom ones alone. */
object Presets {
    class Preset(val name: String, val about: String, val flags: Map<String, String>)

    private val lowLod = F.LOD.associateWith { "0" }
    // Full detail out to 10,000 studs, in rising steps so each level still comes after the last.
    private val highLod = F.LOD.zip(listOf("2500", "5000", "7500", "10000")).toMap()

    val all = listOf(
        Preset(
            "Lowest possible",
            "Every allowlisted flag at its cheapest: graphics level 1, lowest textures, no MSAA, no grass, meshes at their lowest detail from the first stud, frozen lighting, gray sky.",
            mapOf(
                F.MSAA to "1", F.QUALITY to "1", F.TEX_ON to "True", F.TEX to "0",
                F.GRASS_MIN to "0", F.GRASS_MAX to "0", F.GRASS_MOTION to "0",
                F.VOXEL to "True", F.SKY to "True",
            ) + lowLod,
        ),
        Preset(
            "Smooth",
            "Low settings that still look like Roblox: graphics level 5, low textures, no MSAA, no grass.",
            mapOf(
                F.MSAA to "1", F.QUALITY to "5", F.TEX_ON to "True", F.TEX to "1",
                F.GRASS_MIN to "0", F.GRASS_MAX to "0",
            ),
        ),
        Preset(
            "Pretty",
            "For a phone with headroom: graphics level 21, highest textures, 4x MSAA.",
            mapOf(F.MSAA to "4", F.QUALITY to "21", F.TEX_ON to "True", F.TEX to "3"),
        ),
        Preset(
            "Highest possible",
            "Every allowlisted flag at its best: graphics level 21, highest textures, 8x MSAA, no display scaling (full resolution), full mesh detail out to 10,000 studs. Expect heat.",
            mapOf(
                F.MSAA to "8", F.QUALITY to "21", F.TEX_ON to "True", F.TEX to "3", F.DPI to "True",
            ) + highLod,
        ),
        Preset("Defaults", "Clears every allowlisted flag, so Roblox decides.", emptyMap()),
    )

    fun apply(store: FlagStore, p: Preset) =
        store.setAll(Allowlist.names.associateWith<String, String?> { null } + p.flags)
}

/** Named flag sets you can switch between. */
class Profiles(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    private fun map(): JSONObject = runCatching { JSONObject(prefs.getString("map", "{}")!!) }.getOrDefault(JSONObject())

    fun names(): List<String> = map().keys().asSequence().toList().sortedBy { it.lowercase() }

    fun get(name: String): String? = map().optString(name).ifBlank { null }

    fun save(name: String, json: String) {
        val m = map().put(name, json)
        prefs.edit().putString("map", m.toString()).putString("active", name).apply()
    }

    fun delete(name: String) {
        val m = map().apply { remove(name) }
        val e = prefs.edit().putString("map", m.toString())
        if (active == name) e.remove("active")
        e.apply()
    }

    var active: String?
        get() = prefs.getString("active", null)?.takeIf { get(it) != null }
        set(v) = prefs.edit().putString("active", v).apply()
}
