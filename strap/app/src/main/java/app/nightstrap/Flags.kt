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
            if (name in Allowlist) "$t On Roblox's allowlist." else "$t Not on the known allowlist. May still work; Roblox can change the list."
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
            "Everything at minimum. Max FPS, looks rough.",
            mapOf(
                F.MSAA to "1", F.QUALITY to "1", F.TEX_ON to "True", F.TEX to "0",
                F.GRASS_MIN to "0", F.GRASS_MAX to "0", F.GRASS_MOTION to "0",
                F.VOXEL to "True", F.SKY to "True",
            ) + lowLod,
        ),
        Preset(
            "Smooth",
            "Low settings that still look fine.",
            mapOf(
                F.MSAA to "1", F.QUALITY to "5", F.TEX_ON to "True", F.TEX to "1",
                F.GRASS_MIN to "0", F.GRASS_MAX to "0",
            ),
        ),
        Preset(
            "Pretty",
            "High detail, 4x anti-aliasing.",
            mapOf(F.MSAA to "4", F.QUALITY to "21", F.TEX_ON to "True", F.TEX to "3"),
        ),
        Preset(
            "Highest possible",
            "Everything maxed. Expect heat.",
            mapOf(
                F.MSAA to "8", F.QUALITY to "21", F.TEX_ON to "True", F.TEX to "3", F.DPI to "True",
            ) + highLod,
        ),
        Preset("Defaults", "Roblox decides.", emptyMap()),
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

/**
 * Known flags with a value for performance and/or for looks. The 18 on Roblox's known allowlist
 * are confirmed; the rest exist in current Roblox builds and may or may not be read — Roblox
 * can widen the list at any time without announcing it. All are written to the file regardless.
 * Network and physics flags are left out on purpose: they don't lower ping, and the ones that
 * changed anything were desync tricks Roblox blocked.
 */
object FlagLibrary {
    class Entry(val name: String, val category: String, val about: String, val perf: String?, val quality: String?)

    val CATEGORIES = listOf("All", "Graphics", "Detail", "Lighting", "Textures", "Frame rate", "Interface", "API")

    val all = listOf(
        // Graphics
        Entry("DFIntDebugFRMQualityLevelOverride", "Graphics", "Graphics level, 1 lowest to 21 highest.", "1", "21"),
        Entry("FIntDebugForceMSAASamples", "Graphics", "Anti-aliasing samples. 1 is off.", "1", "8"),
        Entry("DFFlagDisableDPIScale", "Graphics", "Render at the screen's full resolution.", null, "True"),
        Entry("FFlagDebugSkyGray", "Graphics", "Flat gray sky instead of the skybox.", "True", null),
        Entry("DFIntDebugDynamicRenderKiloPixels", "Graphics", "Pixel budget for the 3D view, in thousands.", "800", null),
        // Detail
        Entry("FIntFRMMinGrassDistance", "Detail", "Where grass starts to fade. 0 with max 0 removes it.", "0", null),
        Entry("FIntFRMMaxGrassDistance", "Detail", "Where grass is gone. 0 removes grass.", "0", null),
        Entry("FIntGrassMovementReducedMotionFactor", "Detail", "Grass sway with reduced motion. 0 is still.", "0", null),
        Entry("DFIntCSGLevelOfDetailSwitchingDistance", "Detail", "First mesh detail step, in studs.", "0", "2500"),
        Entry("DFIntCSGLevelOfDetailSwitchingDistanceL12", "Detail", "Second mesh detail step.", "0", "5000"),
        Entry("DFIntCSGLevelOfDetailSwitchingDistanceL23", "Detail", "Third mesh detail step.", "0", "7500"),
        Entry("DFIntCSGLevelOfDetailSwitchingDistanceL34", "Detail", "Last mesh detail step.", "0", "10000"),
        Entry("FFlagUserHideCharacterParticlesInFirstPerson", "Detail", "Hide your own particles in first person.", "True", null),
        // Lighting
        Entry("DFFlagDebugPauseVoxelizer", "Lighting", "Freeze voxel lighting updates.", "True", null),
        Entry("FIntRenderLocalLightUpdatesMax", "Lighting", "Most local lights updated per frame.", "1", null),
        Entry("FIntRenderLocalLightUpdatesMin", "Lighting", "Fewest local lights updated per frame.", "1", null),
        Entry("FIntRenderLocalLightFadeInMs", "Lighting", "Light fade-in time. 0 pops them in.", "0", null),
        Entry("FFlagDebugForceFSMCPULightCulling", "Lighting", "Cull lights on the CPU, easing the GPU.", "True", null),
        // Textures
        Entry("DFFlagTextureQualityOverrideEnabled", "Textures", "Turns on the texture quality override.", "True", "True"),
        Entry("DFIntTextureQualityOverride", "Textures", "Texture quality, 0 lowest to 3 highest.", "0", "3"),
        Entry("FIntDebugTextureManagerSkipMips", "Textures", "Skip texture detail levels. Higher is blurrier.", "8", "0"),
        Entry("FIntTerrainArraySliceSize", "Textures", "Terrain texture size. Lower is lighter.", "4", null),
        Entry("DFIntTextureCompositorActiveJobs", "Textures", "Avatar texture jobs. 0 frees the CPU.", "0", null),
        // Frame rate
        Entry("DFIntTaskSchedulerTargetFps", "Frame rate", "Old FPS cap flag. Use Roblox's Max Frame Rate setting.", "240", null),
        Entry("DFIntMaxFrameBufferSize", "Frame rate", "Frames queued ahead of the screen.", "1", null),
        Entry("FFlagEnableQuickGameLaunch", "Frame rate", "Start games a little sooner.", "True", null),
        // Interface
        Entry("FFlagDebugDisplayFPS", "Interface", "Roblox's own FPS counter.", "True", null),
        Entry("FIntRobloxGuiBlurIntensity", "Interface", "Menu background blur. 0 turns it off.", "0", null),
        Entry("FFlagHandleAltEnterFullscreenManually", "Interface", "PC only: Alt+Enter fullscreen.", null, null),
        // API
        Entry("FFlagDebugGraphicsPreferVulkan", "API", "Render with Vulkan.", "True", null),
        Entry("FFlagDebugGraphicsPreferOpenGL", "API", "Render with OpenGL ES.", null, null),
        Entry("FFlagDebugGraphicsPreferD3D11", "API", "PC only: Direct3D 11.", null, null),
    )

    /** Every entry with a value for [quality] (looks) or not (performance); allowlisted ones only unless [ignoredToo]. */
    fun bundle(quality: Boolean, ignoredToo: Boolean): Map<String, String> =
        all.filter { ignoredToo || it.name in Allowlist }
            .mapNotNull { e -> (if (quality) e.quality else e.perf)?.let { e.name to it } }
            .toMap()
}
