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
        if (value == null) map.remove(name) else map[name] = value
        save()
    }

    fun setAll(values: Map<String, String?>) {
        for ((k, v) in values) if (v == null) map.remove(k) else map[k] = v
        save()
    }

    fun clear() {
        map.clear()
        save()
    }

    /** ClientAppSettings.json as it is written to the phone. */
    fun toJson(): String {
        if (map.isEmpty()) return "{}\n"
        val sb = StringBuilder("{\n")
        map.entries.forEachIndexed { i, (k, v) ->
            sb.append("  ").append(JSONObject.quote(k)).append(": ").append(JSONObject.quote(v))
            if (i < map.size - 1) sb.append(',')
            sb.append('\n')
        }
        return sb.append("}\n").toString()
    }

    /** Reads pasted JSON. Throws [org.json.JSONException] when it is not a JSON object. */
    fun importJson(text: String, replace: Boolean): Int {
        val o = JSONObject(text.trim())
        val incoming = LinkedHashMap<String, String>()
        for (k in o.keys()) FlagNames.normalize(k, o.opt(k))?.let { incoming[k.trim()] = it }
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

    val all = listOf(
        Preset(
            "Potato",
            "Everything at the bottom: lowest graphics level and textures, no MSAA, no grass, meshes at their lowest detail, frozen lighting, gray sky.",
            mapOf(
                F.MSAA to "1", F.QUALITY to "1", F.TEX_ON to "True", F.TEX to "0",
                F.GRASS_MIN to "0", F.GRASS_MAX to "0", F.GRASS_MOTION to "0",
                F.VOXEL to "True", F.SKY to "True",
            ) + F.LOD.associateWith { "0" },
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
        Preset("Defaults", "Clears every allowlisted flag, so Roblox decides.", emptyMap()),
    )

    fun apply(store: FlagStore, p: Preset) =
        store.setAll(Allowlist.names.associateWith<String, String?> { null } + p.flags)
}
