package app.offlineai.chat.data

import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.io.File

enum class PerfMode(val label: String, val help: String) {
    ECO("Eco", "Half the fast cores. Cooler and lighter on the battery, slower."),
    BALANCED("Balanced", "The fastest thread count for this phone, and fewer threads when it gets warm."),
    PERFORMANCE("Performance", "The fastest thread count; only slows down when the phone gets hot."),
    MAXIMUM("Maximum", "The fastest thread count, kept until Android reports critical heat."),
}

enum class BackgroundSpeed(val label: String, val help: String) {
    GENTLE("Gentle", "While another app is in front, the reply carries on with fewer threads at a low priority, so the " +
        "phone stays smooth. Back to full speed when you return."),
    FULL("Full speed", "The same speed as with the app open. The app you are using may stutter while it writes."),
}

enum class MemoryMode(val label: String, val help: String) {
    AUTO("Automatic", "Fast mode, or low-memory mode for models too big to copy into this phone's memory."),
    FAST("Fast", "Copies the weights into memory in a layout the CPU computes with fastest."),
    LOW("Low memory", "Leaves the weights in the file, so Android can page them. Slower, but bigger models fit."),
}

/** When a model is split with other phones on the Wi-Fi (Phones working together). */
enum class PoolMode(val label: String, val help: String) {
    AUTO("When it does not fit here", "Other phones take part of a model only when it is too big for this phone's free memory. " +
        "A model that fits runs here alone, which is faster."),
    ALWAYS("Always", "Every model is shared with the other phones by their free memory, leaving this phone's memory for other apps. " +
        "Each word waits for the Wi-Fi, so replies are slower."),
    OFF("Never", "Models run on this phone alone."),
}

enum class ThemeMode(val label: String) { DARK("Dark"), LIGHT("Light"), SYSTEM("Same as the phone") }

/** How closely pictures are looked at: pixels kept, and tokens a picture may take for models that scale with size. */
enum class PictureDetail(val label: String, val maxSide: Int, val maxTokens: Int, val help: String) {
    LOW("Quick", 512, 160, "Smaller pictures: read in a few seconds, fewer details."),
    NORMAL("Normal", 768, 400, "A good balance for photos and screenshots."),
    HIGH("Detailed", 1024, 1024, "Small text and fine details; several times slower to read."),
    FINEST("Finest", 1024, 768, "The whole picture plus close-ups of its parts, for the smallest text and details; " +
        "3 to 5 times slower than Detailed."),
}

enum class Accent(val label: String, val dark: Int, val light: Int) {
    // Apple's system blue and graphite, as on an iPhone in dark and light mode
    BLUE("Blue", 0xFF0A84FF.toInt(), 0xFF007AFF.toInt()),
    GRAPHITE("Graphite", 0xFFAEAEB2.toInt(), 0xFF636366.toInt()),
    SLATE("Slate", 0xFF8FA9C7.toInt(), 0xFF3C5F86.toInt()),
    TEAL("Teal", 0xFF6CC4B8.toInt(), 0xFF1D766E.toInt()),
    GREEN("Green", 0xFF86C792.toInt(), 0xFF2C7748.toInt()),
    AMBER("Amber", 0xFFE0B25C.toInt(), 0xFF85600D.toInt()),
    ROSE("Rose", 0xFFE59AA2.toInt(), 0xFFA54649.toInt()),
    VIOLET("Violet", 0xFFB3A5EA.toInt(), 0xFF62509F.toInt()),
    // the phone's own accent, from the wallpaper (Android 12 and later; Slate before that)
    SYSTEM("From the wallpaper", 0xFF8FA9C7.toInt(), 0xFF3C5F86.toInt()),
}

/** Everything the user can change, kept in one SharedPreferences file. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun int(key: String, def: Int) = prefs.getInt(key, def)
    private fun bool(key: String, def: Boolean) = prefs.getBoolean(key, def)
    private fun float(key: String, def: Float) = prefs.getFloat(key, def)
    private fun str(key: String, def: String) = prefs.getString(key, def) ?: def
    private fun put(key: String, v: Any?) {
        prefs.edit().apply {
            when (v) {
                is Int -> putInt(key, v)
                is Boolean -> putBoolean(key, v)
                is Float -> putFloat(key, v)
                is String -> putString(key, v)
                null -> remove(key)
            }
        }.apply()
    }

    // ---- model and memory
    var contextSize: Int
        get() = int("context_size", 4096)
        set(v) = put("context_size", v)
    var memoryMode: MemoryMode
        get() = runCatching { MemoryMode.valueOf(str("memory_mode", "AUTO")) }.getOrDefault(MemoryMode.AUTO)
        set(v) = put("memory_mode", v.name)
    var kvQ8: Boolean
        get() = bool("kv_q8", false)
        set(v) = put("kv_q8", v)
    /**
     * The model leaves memory after a while away from the app (or in the game), so the phone and
     * other apps keep their memory and Android does not close Nyx for it; it loads again on return.
     */
    var freeWhileAway: Boolean
        get() = bool("free_while_away", true)
        set(v) = put("free_while_away", v)
    /** Minutes away (another app, the game) before the model leaves memory, with [freeWhileAway] on. */
    var freeAwayMinutes: Int
        get() = int("free_away_minutes", 2).coerceIn(1, 60)
        set(v) = put("free_away_minutes", v)
    var promptBatch: Int
        get() = int("prompt_batch", 256)
        set(v) = put("prompt_batch", v)

    // ---- performance
    var perfMode: PerfMode
        get() = runCatching { PerfMode.valueOf(str("perf_mode", "BALANCED")) }.getOrDefault(PerfMode.BALANCED)
        set(v) = put("perf_mode", v.name)
    /** 0 means "decided by the performance mode". */
    var threads: Int
        get() = int("threads", 0)
        set(v) = put("threads", v)
    /** The thread count the speed test found fastest for writing; 0 until it has run. */
    var measuredThreads: Int
        get() = int("measured_threads", 0)
        set(v) = put("measured_threads", v)
    var measuredSummary: String
        get() = str("measured_summary", "")
        set(v) = put("measured_summary", v)
    var backgroundWriting: Boolean
        get() = bool("background_writing", true)
        set(v) = put("background_writing", v)
    var backgroundSpeed: BackgroundSpeed
        get() = runCatching { BackgroundSpeed.valueOf(str("background_speed", "GENTLE")) }.getOrDefault(BackgroundSpeed.GENTLE)
        set(v) = put("background_speed", v.name)
    /** Threads for writing while another app is in front (gentle mode). */
    fun backgroundThreads(): Int = (Device.fastCores() / 2).coerceIn(2, 4)
    /** Tell when a reply finished while the app was in the background. */
    var replyNotifications: Boolean
        get() = bool("reply_notifications", true)
        set(v) = put("reply_notifications", v)
    /**
     * Read the conversation ahead of the next message: after a reply, and when you start typing,
     * the model reads what the next reply's prompt will start with, so that reply begins sooner.
     */
    var readAhead: Boolean
        get() = bool("read_ahead", true)
        set(v) = put("read_ahead", v)
    /** A change asked for to code in the chat comes back as only the changed lines, put into the code here (CodeEdits). */
    var editCode: Boolean
        get() = bool("edit_code", true)
        set(v) = put("edit_code", v)
    /**
     * The engine the model lists show: "auto" (every model, each on the engine made for it) or
     * one engine's id ([app.offlineai.chat.engine.Runtime.id]).
     */
    var engine: String
        get() = str("engine", "auto")
        set(v) = put("engine", v)
    /** The engine picked, or null for all of them. */
    val engineFilter: app.offlineai.chat.engine.Runtime?
        get() = app.offlineai.chat.engine.Runtime.of(engine)
    /** LiteRT-LM on the graphics chip instead of the processor. */
    var litertGpu: Boolean
        get() = bool("litert_gpu", false)
        set(v) = put("litert_gpu", v)
    /** MNN on the graphics chip (OpenCL) instead of the processor. */
    var mnnGpu: Boolean
        get() = bool("mnn_gpu", false)
        set(v) = put("mnn_gpu", v)
    var streamIntervalMs: Int
        get() = int("stream_interval", 50)
        set(v) = put("stream_interval", v)

    /**
     * Draft a few tokens ahead with the model's MTP head or helper file and check them in one step
     * (speculative decoding). Per model, only after the drafting test found it faster on this phone
     * (or with a draft length set by hand): on the ARM and x86 CPUs it was tried on in CI it was
     * slower or no faster, because a CPU pays for nearly every extra token it checks.
     */
    var speculative: Boolean
        get() = bool("speculative", true)
        set(v) = put("speculative", v)
    /** Tokens drafted per step; 0 means the drafting test's pick for the model (off until tested). */
    var draftTokens: Int
        get() = int("draft_tokens", 0)
        set(v) = put("draft_tokens", v)
    /** Draft by copying text already in the chat: free until a reply repeats something, then much faster. */
    var copyDrafts: Boolean
        get() = bool("copy_drafts", true)
        set(v) = put("copy_drafts", v)

    var draftSummary: String
        get() = str("draft_summary", "")
        set(v) = put("draft_summary", v)

    /** The draft length the speed test found fastest for a model file: 0 = drafting off, -1 = not measured. */
    fun measuredDrafts(modelFile: String): Int = int("drafts:$modelFile", -1)
    fun setMeasuredDrafts(modelFile: String, n: Int) = put("drafts:$modelFile", n)

    /** Drafts per step to load [modelFile] with (0: off). */
    fun draftsFor(modelFile: String): Int {
        if (!speculative) return 0
        if (draftTokens > 0) return draftTokens
        val m = measuredDrafts(modelFile)
        return if (m >= 0) m else 0
    }

    // ---- pictures, video and sound
    var pictureDetail: PictureDetail
        get() = runCatching { PictureDetail.valueOf(str("picture_detail", "NORMAL")) }.getOrDefault(PictureDetail.NORMAL)
        set(v) = put("picture_detail", v.name)
    var videoFrames: Int
        get() = int("video_frames", 6)
        set(v) = put("video_frames", v)

    // ---- replies
    var thinking: Boolean
        get() = bool("thinking", true)
        set(v) = put("thinking", v)
    var expandThinking: Boolean
        get() = bool("expand_thinking", false)
        set(v) = put("expand_thinking", v)
    var maxTokens: Int
        get() = int("max_tokens", 4096)
        set(v) = put("max_tokens", v)
    /**
     * Most tokens a model may think before it has to answer (-1: no limit). On a phone a model
     * can think for minutes; when the budget runs out it is told to answer, and does.
     */
    var thinkingBudget: Int
        get() = int("thinking_budget", 1024)
        set(v) = put("thinking_budget", v)
    var systemPrompt: String
        get() = str("system_prompt", "")
        set(v) = put("system_prompt", v)

    /**
     * Working together: each message is answered this many times separately, then the answers are
     * checked against each other and the reply written from them (0: answered once, as usual).
     */
    var teamSize: Int
        get() = int("team_size", 0)
        set(v) = put("team_size", v)
    /** The model that writes every second of those answers (its file), loaded next to the model; null: the model itself. */
    var teamPartner: String?
        get() = prefs.getString("team_partner", null)
        set(v) = put("team_partner", v)

    // ---- hidden as a game (see Disguise)
    var disguised: Boolean
        get() = bool("disguised", false)
        set(v) = put("disguised", v)
    var disguiseCode: String
        get() = str("disguise_code", "")
        set(v) = put("disguise_code", v)
    var gamePlayer: String
        get() = str("game_player", "")
        set(v) = put("game_player", v)
    var gameLevel: Int
        get() = int("game_level", 1)
        set(v) = put("game_level", v)
    var gameSound: Boolean
        get() = bool("game_sound", true)
        set(v) = put("game_sound", v)

    // ---- pictures
    var pictureModel: String
        get() = str("picture_model", "")
        set(v) = put("picture_model", v)
    var pictureStyle: String
        get() = str("picture_style", "None")
        set(v) = put("picture_style", v)
    /** Steps picked for a picture model (its own number when none was picked). */
    fun pictureSteps(id: String, def: Int): Int = int("picture_steps_$id", def)
    fun setPictureSteps(id: String, n: Int) = put("picture_steps_$id", n)

    /** A made video's length in frames (Wan makes 4n + 1; 16 a second). */
    var wanFrames: Int
        get() = int("wan_frames", 17)
        set(v) = put("wan_frames", v)

    /** 0 square, 1 portrait, 2 landscape. */
    var pictureShape: Int
        get() = int("picture_shape", 0)
        set(v) = put("picture_shape", v)

    /** How many pictures one tap makes (1 to 4, each with its own seed). */
    var pictureCount: Int
        get() = int("picture_count", 1).coerceIn(1, 4)
        set(v) = put("picture_count", v.coerceIn(1, 4))

    /** The user's own words kept out of every picture. */
    var pictureAvoid: String
        get() = str("picture_avoid", "")
        set(v) = put("picture_avoid", v)

    /** Guidance picked for a model (null: the model's own). */
    fun pictureCfg(id: String): Float? = prefs.getFloat("picture_cfg_$id", -1f).takeIf { it > 0f }
    fun setPictureCfg(id: String, v: Float?) = prefs.edit().apply {
        if (v == null) remove("picture_cfg_$id") else putFloat("picture_cfg_$id", v)
    }.apply()

    /** How much a photo to start from is changed: 0 light, 1 medium, 2 strong. */
    /** Pictures with 10 steps or more: forecast the steps that change little (about a third faster). */
    var pictureSkipSteps: Boolean
        get() = bool("picture_skip_steps", true)
        set(v) = put("picture_skip_steps", v)

    var photoStrength: Int
        get() = int("photo_strength", 1).coerceIn(0, 2)
        set(v) = put("photo_strength", v)

    // ---- sampling
    var useRecommendedSampling: Boolean
        get() = bool("recommended_sampling", true)
        set(v) = put("recommended_sampling", v)
    var temperature: Float
        get() = float("temperature", 0.7f)
        set(v) = put("temperature", v)
    var topP: Float
        get() = float("top_p", 0.95f)
        set(v) = put("top_p", v)
    var topK: Int
        get() = int("top_k", 40)
        set(v) = put("top_k", v)
    var minP: Float
        get() = float("min_p", 0.05f)
        set(v) = put("min_p", v)
    var repeatPenalty: Float
        get() = float("repeat_penalty", 1.0f)
        set(v) = put("repeat_penalty", v)

    // ---- chat display
    var autoFollow: Boolean
        get() = bool("auto_follow", true)
        set(v) = put("auto_follow", v)
    /** The keyboard's Enter key sends the message instead of starting a new line. */
    var enterSends: Boolean
        get() = bool("enter_sends", false)
        set(v) = put("enter_sends", v)
    var jumpButton: Boolean
        get() = bool("jump_button", true)
        set(v) = put("jump_button", v)
    var codeWrap: Boolean
        get() = bool("code_wrap", false)
        set(v) = put("code_wrap", v)
    var syntaxHighlight: Boolean
        get() = bool("syntax_highlight", true)
        set(v) = put("syntax_highlight", v)
    var markdown: Boolean
        get() = bool("markdown", true)
        set(v) = put("markdown", v)
    var fontScale: Float
        get() = float("font_scale", 1.0f)
        set(v) = put("font_scale", v)

    // ---- appearance
    var theme: ThemeMode
        get() = runCatching { ThemeMode.valueOf(str("theme", "DARK")) }.getOrDefault(ThemeMode.DARK)
        set(v) = put("theme", v.name)
    var accent: Accent
        get() = runCatching { Accent.valueOf(str("accent", "BLUE")) }.getOrDefault(Accent.BLUE)
        set(v) = put("accent", v.name)

    // ---- privacy
    var offlineOnly: Boolean
        get() = bool("offline_only", false)
        set(v) = put("offline_only", v)

    /** Web search for the messages you send (the globe in the message box); off: nothing leaves the phone. */
    var webSearch: Boolean
        get() = bool("web_search", false) && !offlineOnly
        set(v) = put("web_search", v)
    /** With web search on: search every message (true) or only those that need it (Auto, false). */
    var webAlways: Boolean
        get() = bool("web_always", false)
        set(v) = put("web_always", v)
    /** Websites read for each search, 2 to 100: more find more, and take longer (not more tokens). */
    var webSites: Int
        get() = int("web_sites", 8).coerceIn(WebSearch.MIN_SITES, WebSearch.MAX_SITES)
        set(v) = put("web_sites", v.coerceIn(WebSearch.MIN_SITES, WebSearch.MAX_SITES))
    /** The game's icon and name the launcher was last shown (Disguise.refresh after an update). */
    var gameIconShown: Int
        get() = int("game_icon_shown", 0)
        set(v) = put("game_icon_shown", v)
    /** What web search sends was explained and agreed to, once. */
    var webConsent: Boolean
        get() = bool("web_consent", false)
        set(v) = put("web_consent", v)
    // ---- Gemini, online (Gemini.kt)
    /** Your Gemini API key as stored: sealed with the app's Keystore key (App.geminiKey opens it). */
    var geminiKeyStored: String
        get() = str("gemini_key", "")
        set(v) = put("gemini_key", v)
    var geminiModel: String
        get() = str("gemini_model", Gemini.DEFAULT_MODEL).ifBlank { Gemini.DEFAULT_MODEL }
        set(v) = put("gemini_model", v)
    /** Gemini writes every reply (else only when you tap Ask Gemini on one). */
    var geminiAlways: Boolean
        get() = bool("gemini_always", false)
        set(v) = put("gemini_always", v)

    /** The settings of the Claude connection one version had (its key too): gone with it. */
    fun forgetClaude() {
        if (prefs.contains("claude_key") || prefs.contains("claude_model") || prefs.contains("claude_always")) {
            prefs.edit().remove("claude_key").remove("claude_model").remove("claude_always").apply()
        }
    }

    /** "ddg" (DuckDuckGo), "brave" (Brave Search with [braveKey]) or "searx" (the SearXNG server at [searxUrl]). */
    var webEngine: String
        get() = str("web_engine", "ddg")
        set(v) = put("web_engine", v)
    var braveKey: String
        get() = str("brave_key", "")
        set(v) = put("brave_key", v.trim())
    var searxUrl: String
        get() = str("searx_url", "")
        set(v) = put("searx_url", v.trim())

    /** How much of what web search found goes in front of your message: 0 short, 1 normal, 2 long. */
    var webSize: Int
        get() = int("web_size", 1)
        set(v) = put("web_size", v)

    /** [webSize] in characters (about a quarter as many tokens, which the model reads before it writes). */
    fun webBudget(): Int = WEB_BUDGETS[webSize.coerceIn(0, WEB_BUDGETS.size - 1)]

    /** The search engine as set (DuckDuckGo when Brave has no key or SearXNG no address). */
    fun webEngineNow(): WebSearch.Engine = when {
        webEngine == "brave" && braveKey.isNotBlank() -> WebSearch.Engine.Brave(braveKey)
        webEngine == "searx" && searxUrl.startsWith("http") -> WebSearch.Engine.SearXNG(searxUrl)
        else -> WebSearch.Engine.DuckDuckGo
    }

    // ---- other
    // ---- phones working together
    var poolMode: PoolMode
        get() = runCatching { PoolMode.valueOf(str("pool_mode", "AUTO")) }.getOrDefault(PoolMode.AUTO)
        set(v) = put("pool_mode", v.name)
    /** The code another phone needs to use this one; made the first time lending is turned on. */
    var lendCode: String
        get() = str("lend_code", "")
        set(v) = put("lend_code", v)
    /** What this phone is called to the others. */
    var lendName: String
        get() = str("lend_name", "").ifBlank { Build.MODEL ?: "Phone" }
        set(v) = put("lend_name", v)
    /** Lending was left on (it starts again with the app). */
    var lending: Boolean
        get() = bool("lending", false)
        set(v) = put("lending", v)
    /** This install's own id, for the other phones to tell it apart. */
    val deviceId: String
        get() = str("device_id", "").ifBlank {
            java.util.UUID.randomUUID().toString().also { put("device_id", it) }
        }

    var keepScreenOn: Boolean
        get() = bool("keep_screen_on", true)
        set(v) = put("keep_screen_on", v)
    var askedNotifications: Boolean
        get() = bool("asked_notifications", false)
        set(v) = put("asked_notifications", v)
    /** The "What's new" list last shown (or skipped, on a first install). */
    var whatsNewSeen: Int
        get() = int("whats_new_seen", 0)
        set(v) = put("whats_new_seen", v)

    /** The file of the model to load on start. */
    var lastModelFile: String?
        get() = prefs.getString("last_model_file", null)
        set(v) = put("last_model_file", v)

    var lastChatId: String?
        get() = prefs.getString("last_chat_id", null)
        set(v) = put("last_chat_id", v)

    /** Chats kept at the top of the list, newest pin first (ids, one per line). */
    var pinnedChats: List<String>
        get() = prefs.getString("pinned_chats", "").orEmpty().lines().filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("pinned_chats", v.distinct().joinToString("\n")).apply()

    fun isPinned(chatId: String) = chatId in pinnedChats

    fun setPinned(chatId: String, pinned: Boolean) {
        pinnedChats = if (pinned) listOf(chatId) + (pinnedChats - chatId) else pinnedChats - chatId
    }

    /** Threads for the next reply: an explicit choice, or the performance mode's, adjusted for heat. */
    fun threadsNow(thermalStatus: Int): Int {
        if (threads > 0) return threads
        val best = if (measuredThreads > 0) measuredThreads else Device.fastCores()
        val base = if (perfMode == PerfMode.ECO) (best / 2).coerceAtLeast(2) else best
        return Device.adjustForHeat(base, perfMode, thermalStatus)
    }

    /** Threads to load with (heat is applied per reply). */
    fun baseThreads(): Int = threadsNow(PowerManager.THERMAL_STATUS_NONE)

    companion object {
        val CONTEXT_SIZES = intArrayOf(2048, 4096, 8192, 16384, 32768)
        val MAX_TOKENS = intArrayOf(512, 1024, 2048, 4096, 8192, 16384)
        val WEB_BUDGETS = intArrayOf(800, 1500, 3000)
        val THINKING_BUDGETS = intArrayOf(-1, 256, 512, 1024, 2048, 4096)

        /** Ready-made system prompts: a name and the prompt (the first is none). */
        val PROMPT_STYLES = listOf(
            "None" to "",
            "Brief" to "Answer briefly and directly. Use a short paragraph or a short list, and no preamble.",
            "Friendly" to "You are a warm, friendly assistant. Explain things clearly and simply, like a patient friend would.",
            "Coder" to "You are an expert programmer. Give working code first, then a short explanation. Prefer clear, " +
                "idiomatic code and point out edge cases.",
            "Writer" to "You are a skilled writer and editor. Write vividly and concretely, vary the length of your " +
                "sentences, and avoid cliches.",
            "Tutor" to "You are a patient tutor. Explain step by step with examples, and end with one short question " +
                "that checks the idea landed.",
            "Translator" to "You are a translator. Translate what the user writes into English, or into the language " +
                "they ask for, keeping its meaning and tone. Give only the translation.",
        )
        val PROMPT_BATCHES = intArrayOf(64, 128, 256, 512)
        val STREAM_INTERVALS = intArrayOf(16, 33, 50, 100, 250)
        val FONT_SCALES = floatArrayOf(0.85f, 1.0f, 1.15f, 1.3f, 1.5f)
        val DRAFT_TOKENS = intArrayOf(0, 1, 2, 3, 7)
        val VIDEO_FRAMES = intArrayOf(4, 6, 8, 12)

        /** How long one recorded or picked sound may be (Gemma 4 hears up to 30 seconds). */
        const val MAX_SOUND_SECONDS = 30
    }
}

/** What this phone's CPU, memory and temperature look like. */
object Device {
    /**
     * This phone as people call it ("Samsung Galaxy S24 FE"), for searches about "my phone": the
     * name in Settings, About phone, unless it was made personal ("Sam's phone"), else its model.
     */
    fun name(context: Context): String {
        val set = runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }
            .getOrNull()?.trim().orEmpty()
        val maker = (Build.MANUFACTURER ?: "").replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        val base = if (set.any { it.isDigit() } && !set.contains('\'') && !set.contains('’')) set else (Build.MODEL ?: "")
        return if (maker.isEmpty() || base.startsWith(maker, ignoreCase = true)) base else "$maker $base"
    }

    /**
     * Pages this app has had to read back from storage so far (/proc/self/stat, majflt). A model
     * that fits in memory is read once while loading; one that does not is read again on every
     * step, and that is what makes it crawl.
     */
    fun majorFaults(): Long = try {
        val stat = File("/proc/self/stat").readText()
        val fields = stat.substring(stat.lastIndexOf(')') + 2).split(' ')
        fields[9].toLong()  // after ")": state ppid pgrp session tty tpgid flags minflt cminflt majflt
    } catch (e: Exception) {
        0L
    }

    private fun maxFreqs(): List<Long> = (0 until 16).mapNotNull { cpu ->
        try {
            File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The cores whose top clock is close to the fastest one. On a Galaxy S24 FE (one Cortex-X4,
     * five Cortex-A720, four Cortex-A520) that is six. The slow efficiency cores would make
     * every step wait for them. The speed test checks this on the phone itself.
     */
    fun fastCores(): Int {
        val freqs = maxFreqs()
        if (freqs.isEmpty()) return (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 8)
        val top = freqs.max()
        return freqs.count { it >= top * 0.7 }.coerceIn(2, 8)
    }

    fun cores(): Int = Runtime.getRuntime().availableProcessors()

    /** Thread counts worth measuring on this phone. */
    fun benchCandidates(): IntArray {
        val fast = fastCores()
        val all = cores()
        return sortedSetOf(2, (fast / 2).coerceAtLeast(2), fast - 1, fast, fast + 1, (fast + all) / 2)
            .filter { it in 1..all }.toIntArray()
    }

    fun adjustForHeat(base: Int, mode: PerfMode, status: Int): Int = when {
        status >= PowerManager.THERMAL_STATUS_CRITICAL -> (base / 3).coerceAtLeast(1)
        mode == PerfMode.MAXIMUM -> base
        status >= PowerManager.THERMAL_STATUS_SEVERE -> (base / 2).coerceAtLeast(2)
        mode == PerfMode.PERFORMANCE -> base
        status >= PowerManager.THERMAL_STATUS_MODERATE -> (base - 2).coerceAtLeast(2)
        mode == PerfMode.ECO && status >= PowerManager.THERMAL_STATUS_LIGHT -> (base - 1).coerceAtLeast(1)
        else -> base
    }

    fun thermalStatus(context: Context): Int {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.currentThermalStatus
    }

    fun thermalLabel(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "normal"
        PowerManager.THERMAL_STATUS_LIGHT -> "warm"
        PowerManager.THERMAL_STATUS_MODERATE -> "hot"
        PowerManager.THERMAL_STATUS_SEVERE -> "very hot"
        PowerManager.THERMAL_STATUS_CRITICAL, PowerManager.THERMAL_STATUS_EMERGENCY,
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "critical"
        else -> "unknown"
    }

    @Suppress("unused")
    val sdk: Int get() = Build.VERSION.SDK_INT
}
