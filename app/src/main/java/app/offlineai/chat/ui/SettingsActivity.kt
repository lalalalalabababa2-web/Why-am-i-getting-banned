package app.offlineai.chat.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import app.offlineai.chat.data.Gemini
import app.offlineai.chat.data.Disguise
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import app.offlineai.chat.App
import app.offlineai.chat.R
import app.offlineai.chat.BuildConfig
import app.offlineai.chat.data.Accent
import app.offlineai.chat.data.BackgroundSpeed
import app.offlineai.chat.data.Device
import app.offlineai.chat.data.MemoryMode
import app.offlineai.chat.data.ModelStore
import app.offlineai.chat.data.PerfMode
import app.offlineai.chat.data.PictureDetail
import app.offlineai.chat.data.Settings
import app.offlineai.chat.data.ThemeMode
import app.offlineai.chat.data.recommended
import app.offlineai.chat.engine.BenchRow
import app.offlineai.chat.engine.ChatOutcome
import app.offlineai.chat.engine.ReplyListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import app.offlineai.chat.engine.Runtime as EngineRuntime

class SettingsActivity : AppCompatActivity() {
    private lateinit var app: App
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = App.of(this)
        Palette.apply(this, app.settings)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }
        root.addView(topBar("Settings"), lp(MATCH, WRAP))
        scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(32))
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        setContentView(root)
        edgeToEdge(root)
        build()
    }

    override fun onPause() {
        super.onPause()
        app.reloadIfNeeded()
    }

    /** Rebuilds the list, keeping the scroll position. */
    private fun rebuild() {
        val y = scroll.scrollY
        build()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun build() {
        content.removeAllViews()
        val s = app.settings
        val reloadNote = if (app.engine.loaded != null) " Applies when the model reloads (on leaving Settings)." else ""

        section("Engine")
        val runtimes = listOf<EngineRuntime?>(null) + EngineRuntime.entries
        choice("Inference engine",
            "What runs the model. Each engine reads its own kind of model file, so picking one shows only its models in " +
                "the model lists; Automatic shows them all and runs each on the engine made for it.\n\n" +
                EngineRuntime.entries.joinToString("\n\n") { "${it.label}: ${it.blurb}" } +
                "\n\nNow running: " + (app.engine.loaded?.runtime?.label ?: "nothing loaded") + ".",
            runtimes.map { it?.label ?: "Automatic" }, runtimes.indexOf(s.engineFilter).coerceAtLeast(0)) {
            s.engine = runtimes[it]?.id ?: "auto"
            rebuild()
        }
        if (s.engineFilter == null || s.engineFilter == EngineRuntime.LITERT) {
            choice("LiteRT-LM runs on",
                "The graphics chip is often faster at writing; if it cannot take a model, LiteRT-LM uses the processor " +
                    "instead.$reloadNote",
                listOf("Processor (CPU)", "Graphics chip (GPU)"), if (s.litertGpu) 1 else 0) {
                s.litertGpu = it == 1
            }
        }
        if (s.engineFilter == null || s.engineFilter == EngineRuntime.MNN) {
            choice("MNN runs on",
                "The graphics chip (OpenCL) can be faster on phones with a strong one; the processor works on every phone. " +
                    "Qwen3.5-style models (Bit 4B) always run on the processor: on the graphics chip they never get past " +
                    "reading the prompt.$reloadNote",
                listOf("Processor (CPU)", "Graphics chip (GPU)"), if (s.mnnGpu) 1 else 0) {
                s.mnnGpu = it == 1
            }
        }

        section("Model and memory")
        choice("Context size",
            "How much of the conversation the model holds at once. Larger uses more memory: when the phone's free " +
                "memory cannot hold this much, the model gets as much as fits instead of crawling or being closed.$reloadNote",
            Settings.CONTEXT_SIZES.map { "$it tokens" }, Settings.CONTEXT_SIZES.indexOf(s.contextSize)) {
            s.contextSize = Settings.CONTEXT_SIZES[it]
        }
        choice("Memory mode", s.memoryMode.help + reloadNote, MemoryMode.values().map { it.label }, s.memoryMode.ordinal) {
            s.memoryMode = MemoryMode.values()[it]
        }
        // how long the model stays in memory while you are in another app or the game
        val aways = listOf(2, 10, 30)
        choice("Keep the model loaded while away",
            "In another app or in the game, the model leaves memory after this, so the phone stays quick and Android does not " +
                "close Nyx for it; it loads again when you come back (a few seconds). Always: no reloading, but on an 8 GB " +
                "phone Android may close Nyx while you are away. A reply being written always finishes first.",
            aways.map { "$it minutes" } + "Always",
            if (!s.freeWhileAway) aways.size else aways.indexOf(s.freeAwayMinutes).let { if (it < 0) 0 else it }) {
            if (it >= aways.size) {
                s.freeWhileAway = false
            } else {
                s.freeWhileAway = true
                s.freeAwayMinutes = aways[it]
            }
        }
        switch("Compact conversation memory",
            "Stores the conversation memory at 8 bits: half the memory for long chats, very slightly less exact.$reloadNote",
            s.kvQ8) { s.kvQ8 = it }
        choice("Prompt batch size",
            "Tokens read per step when reading a message. Larger reads long prompts faster and needs a little more memory.$reloadNote",
            Settings.PROMPT_BATCHES.map { "$it" }, Settings.PROMPT_BATCHES.indexOf(s.promptBatch)) {
            s.promptBatch = Settings.PROMPT_BATCHES[it]
        }
        val paired = app.phones.saved().count { it.enabled }
        row("Phones together", when {
            s.lending -> "Lending this phone to another one. Run bigger models across your phones on the same Wi-Fi."
            paired > 0 -> "$paired other phone${if (paired > 1) "s" else ""} paired: models too big for this phone share their memory."
            else -> "Run models bigger than this phone's memory across two phones on the same Wi-Fi."
        }) { startActivity(Intent(this, PhonesActivity::class.java)) }

        section("Performance")
        choice("Mode", s.perfMode.help, PerfMode.values().map { it.label }, s.perfMode.ordinal) {
            s.perfMode = PerfMode.values()[it]
            applyThreadsNow()
        }
        val auto = s.baseThreads()
        val threadOptions = listOf("From the mode ($auto)") + (1..Device.cores().coerceAtMost(12)).map { "$it" }
        choice("CPU threads",
            "More is not always faster: slow cores make the fast ones wait. The speed test finds the best count for this phone.",
            threadOptions, if (s.threads <= 0) 0 else s.threads) {
            s.threads = if (it == 0) 0 else it
            applyThreadsNow()
        }
        row("Speed test", if (s.measuredSummary.isBlank()) "Measure reading and writing speed at different thread counts with the loaded model."
        else s.measuredSummary) { runSpeedTest() }
        switch("Read ahead",
            "After a reply, and when you start typing, the model already reads the part of the chat your next message " +
                "needs (mostly its own last reply), so the next reply starts sooner. A few seconds of work after each reply.",
            s.readAhead) { s.readAhead = it }
        switch("Keep writing in the background",
            "Lets a reply finish when you switch apps or the screen turns off, with a notification showing how far it " +
                "has got.",
            s.backgroundWriting) { s.backgroundWriting = it; rebuild() }
        if (s.backgroundWriting) {
            choice("Speed in the background", s.backgroundSpeed.help, BackgroundSpeed.values().map { it.label },
                s.backgroundSpeed.ordinal) {
                s.backgroundSpeed = BackgroundSpeed.values()[it]
                app.applyBackground()
                rebuild()
            }
            switch("Tell me when a reply is ready", "A notification when a reply finishes while you are in another app.",
                s.replyNotifications) { s.replyNotifications = it }
            val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
            val free = pm.isIgnoringBatteryOptimizations(packageName)
            row("Let Android keep it running",
                if (free) "Allowed: battery saving will not pause a reply." else
                    "Android may pause long replies to save battery (some phones close apps in the background). Tap to allow.") {
                if (!free) {
                    val asked = runCatching {
                        startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(android.net.Uri.parse("package:$packageName")))
                    }.isSuccess
                    if (!asked) runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
            }
        }
        choice("Screen updates while writing",
            "How often new text is drawn. Less often uses a little less battery.",
            Settings.STREAM_INTERVALS.map { if (it <= 16) "Every frame" else "Every $it ms" },
            Settings.STREAM_INTERVALS.indexOf(s.streamIntervalMs).coerceAtLeast(0)) {
            s.streamIntervalMs = Settings.STREAM_INTERVALS[it]
        }
        val heat = app.currentThermal()
        group.addView(note("The phone is ${Device.thermalLabel(heat)} right now. Balanced and Eco use fewer threads as it warms, " +
            "so it can keep a steady speed instead of overheating and slowing down hard."))

        section("Writing speed")
        switch("Copy from the conversation",
            "When a reply repeats text that is already in the chat (rewriting a note, editing code, quoting you), the " +
                "repeated part is checked many words at a time instead of one by one. It costs nothing when nothing " +
                "repeats, and the words are the same either way. Qwen3.5-style models copy 3 words at a time (those " +
                "under 10B, not in low-memory mode).$reloadNote",
            s.copyDrafts) { s.copyDrafts = it }
        switch("Draft ahead with a helper",
            "Models with an MTP head (the Qwen3.5 files here) or a drafter (Gemma 4) can guess the next few words and " +
                "check them in one step. Replies read the same; only the speed changes. On a phone's CPU checking extra " +
                "words is not free, so it is used for a model only once the drafting test below finds it faster on " +
                "this phone, or with a number set here.$reloadNote",
            s.speculative) { s.speculative = it; rebuild() }
        if (s.speculative) {
            val file = app.engine.loaded?.key
            val measured = file?.let { s.measuredDrafts(it) } ?: -1
            val autoLabel = when {
                measured > 0 -> "Automatic (test: $measured)"
                measured == 0 -> "Automatic (test: off for this model)"
                else -> "Automatic (off until tested)"
            }
            choice("Words drafted per step",
                "The drafting test picks this for each model. 3 is usually best when drafting helps at all: the CPU " +
                    "checks words in groups of 4 most efficiently. 7 (groups of 8) is for block drafters such as " +
                    "DSpark; helper heads draft at most 4.$reloadNote",
                listOf(autoLabel) + Settings.DRAFT_TOKENS.drop(1).map { "$it" }, Settings.DRAFT_TOKENS.indexOf(s.draftTokens).coerceAtLeast(0)) {
                s.draftTokens = Settings.DRAFT_TOKENS[it]
            }
        }
        val current = app.engine.loaded
        if (current != null) {
            val how = current.info.speculative
            val desc = when {
                how.isEmpty() -> "${current.displayName} is not drafting with these settings."
                else -> "${current.displayName} drafts by " + how.split("+").joinToString(" and ") {
                    when (it) {
                        "mtp" -> "its own MTP head"
                        "drafter" -> "its drafter"
                        "dspark" -> "its DSpark block drafter"
                        "dflash" -> "its DFlash block drafter"
                        else -> "copying from the conversation"
                    }
                } + (if (current.info.specNMax > 0) ", up to ${current.info.specNMax} words per step." else ".")
            }
            group.addView(note(desc))
        }
        row("Drafting test", s.draftSummary.ifBlank {
            "Writes the same short text with drafting off and with 1, 2 and 3 drafted words, and keeps the fastest for this model."
        }) { runDraftTest() }

        section("Pictures, video and sound")
        choice("Picture detail", s.pictureDetail.help + reloadNote, PictureDetail.values().map { it.label }, s.pictureDetail.ordinal) {
            s.pictureDetail = PictureDetail.values()[it]
        }
        choice("Frames per video",
            "A video is sent as this many pictures spread over its length. More frames see more, and take longer to read.",
            Settings.VIDEO_FRAMES.map { "$it frames" }, Settings.VIDEO_FRAMES.indexOf(s.videoFrames).coerceAtLeast(0)) {
            s.videoFrames = Settings.VIDEO_FRAMES[it]
        }
        group.addView(note("Pictures and sound need a model that can take them (Gemma 4, Qwen3.5, Qwen3-VL, LFM2.5-VL, " +
            "Ministral 3, Bonsai) and its picture support, downloaded from the Models screen (a model imported from the " +
            "phone: its mmproj file, added there too). Sound: up to ${Settings.MAX_SOUND_SECONDS} " +
            "seconds, Gemma 4 models only."))

        section("Replies")
        switch("Change code instead of rewriting it",
            "When you ask for a change to code in the chat (\"fix the crash\", \"add a score\"), the model writes only the " +
                "changed lines and Nyx puts them into the code: seconds instead of minutes for a long file. If they cannot " +
                "be placed, Write again writes it all. Off: it always writes the whole code again.",
            s.editCode) { s.editCode = it }
        switch("Thinking", "Models that can think work through the problem before answering. Slower, often better.",
            s.thinking) { s.thinking = it; rebuild() }
        switch("Show thinking open", "Keep the thinking unfolded after the answer starts.", s.expandThinking) {
            s.expandThinking = it
        }
        if (s.thinking) {
            choice("Thinking budget",
                "How long a model may think before it has to answer. On a phone long thinking takes minutes; when the " +
                    "budget runs out the model is told to answer, and does. Higher helps with hard problems.",
                Settings.THINKING_BUDGETS.map { if (it < 0) "No limit" else "$it tokens" },
                Settings.THINKING_BUDGETS.indexOf(s.thinkingBudget).coerceAtLeast(0)) {
                s.thinkingBudget = Settings.THINKING_BUDGETS[it]
            }
        }
        val team = TeamDialog.summary(app)
        row("Work together", if (team.isEmpty()) "Off: each message is answered once. Turn on to have two or three " +
            "answers checked against each other before the reply." else "On: $team.") {
            TeamDialog.show(this, app) { rebuild() }
        }
        choice("Longest reply", "Thinking counts towards this.",
            Settings.MAX_TOKENS.map { "$it tokens" }, Settings.MAX_TOKENS.indexOf(s.maxTokens)) {
            s.maxTokens = Settings.MAX_TOKENS[it]
        }
        val style = Settings.PROMPT_STYLES.indexOfFirst { it.second == s.systemPrompt }
        choice("Style",
            "A ready-made system prompt for the kind of help you want. Picking one replaces the system prompt below, " +
                "which you can then change.",
            Settings.PROMPT_STYLES.map { it.first } + (if (style < 0) listOf("Your own") else emptyList()),
            if (style >= 0) style else Settings.PROMPT_STYLES.size) {
            if (it < Settings.PROMPT_STYLES.size) s.systemPrompt = Settings.PROMPT_STYLES[it].second
        }
        val notes = app.memory.list()
        row("Memory", when {
            notes.isEmpty() -> "Nothing yet. Long-press a message and pick Remember this, or add something here."
            !app.memory.enabled -> "Off · ${notes.size} kept"
            else -> "${notes.size} thing${if (notes.size > 1) "s" else ""} Nyx keeps in mind in every chat"
        }) { memorySheet() }
        row("System prompt", s.systemPrompt.ifBlank { "None" }) {
            editText("System prompt", s.systemPrompt, multiLine = true) { s.systemPrompt = it.trim(); rebuild() }
        }

        section("Sampling")
        switch("Use each model's recommended settings", "Turn off to set them yourself.", s.useRecommendedSampling) {
            s.useRecommendedSampling = it
            rebuild()
        }
        if (!s.useRecommendedSampling) {
            number("Temperature", s.temperature, "Higher is more varied, lower more predictable (0–2).") { s.temperature = it.coerceIn(0f, 2f) }
            number("Top-p", s.topP, "Keeps the likeliest words that add up to this share (0–1).") { s.topP = it.coerceIn(0f, 1f) }
            number("Top-k", s.topK.toFloat(), "Keeps only this many of the likeliest words (0 = all).") { s.topK = it.toInt().coerceIn(0, 500) }
            number("Min-p", s.minP, "Drops words much less likely than the best one (0–1).") { s.minP = it.coerceIn(0f, 1f) }
            number("Repeat penalty", s.repeatPenalty, "Above 1 discourages repeating (1 = off).") { s.repeatPenalty = it.coerceIn(0.5f, 2f) }
        }

        section("Chat")
        switch("Follow new text", "While you are at the bottom, the chat follows the reply. Scrolling up always stops it.",
            s.autoFollow) { s.autoFollow = it }
        switch("Jump-to-bottom button", "Shown while you are reading further up.", s.jumpButton) { s.jumpButton = it }
        switch("Enter sends", "The keyboard's Enter key sends the message; off, it starts a new line.", s.enterSends) {
            s.enterSends = it
        }
        switch("Format replies", "Headings, lists, bold and code blocks. Off shows the raw text.", s.markdown) { s.markdown = it }
        switch("Colour code", "Syntax colours in code blocks.", s.syntaxHighlight) { s.syntaxHighlight = it }
        switch("Wrap long code lines", "Off scrolls code sideways instead.", s.codeWrap) { s.codeWrap = it }

        section("Appearance")
        choice("Theme", null, ThemeMode.values().map { it.label }, s.theme.ordinal) {
            s.theme = ThemeMode.values()[it]
            restyle()
        }
        choice("Accent colour", null, Accent.values().map { it.label }, s.accent.ordinal) {
            s.accent = Accent.values()[it]
            restyle()
        }
        choice("Text size", null, Settings.FONT_SCALES.map { "${(it * 100).toInt()}%" },
            Settings.FONT_SCALES.indexOfFirst { it == s.fontScale }.coerceAtLeast(1)) {
            s.fontScale = Settings.FONT_SCALES[it]
            restyle()
        }
        switch("Keep the screen on while it writes", null, s.keepScreenOn) { s.keepScreenOn = it }

        section("Web search")
        switch("Search the web",
            if (s.offlineOnly) "Off while Offline only is on (below)."
            else "Your messages go to the search engine below as searches, and the top pages it finds are read here on the " +
                "phone; the model answers from them and lists them under your message. Off: nothing leaves the phone. " +
                "Also the globe in the message box.", s.webSearch) { on ->
            if (on && s.offlineOnly) {
                Toast.makeText(this, "Offline only is on, so Nyx does not go online.", Toast.LENGTH_SHORT).show()
            } else {
                s.webSearch = on
                if (on) s.webConsent = true
            }
            rebuild()
        }
        sitesSlider()
        choice("How much it reads into the chat", "What the pages say, cut down to the passages that answer you. " +
            "Less is quicker: the model reads it all before it writes.",
            listOf("Short (about 200 tokens)", "Normal (about 400 tokens)", "Long (about 800 tokens)"), s.webSize) { s.webSize = it }
        val engines = listOf("ddg", "brave", "searx")
        choice("Search engine",
            when (s.webEngine) {
                "brave" -> "Brave Search, with your own API key (free for 2,000 searches a month at brave.com/search/api)."
                "searx" -> "Your own SearXNG server (with its JSON results turned on)."
                else -> "Both at once, no account or key: more sites, and one still answers when the other is busy. Wikipedia when neither does."
            },
            listOf("DuckDuckGo and Bing", "Brave Search (your API key)", "Your SearXNG server"),
            engines.indexOf(s.webEngine).coerceAtLeast(0)) { which ->
            s.webEngine = engines[which]
            when {
                which == 1 && s.braveKey.isBlank() -> editText("Brave Search API key", "", multiLine = false) { s.braveKey = it; rebuild() }
                which == 2 && s.searxUrl.isBlank() -> editText("SearXNG server address", "https://", multiLine = false) { s.searxUrl = it; rebuild() }
            }
        }
        if (s.webEngine == "brave") {
            row("Brave Search API key", if (s.braveKey.isBlank()) "Not set: DuckDuckGo is used until it is." else "Set (ending ${s.braveKey.takeLast(4)}).") {
                editText("Brave Search API key", s.braveKey, multiLine = false) { s.braveKey = it; rebuild() }
            }
        }
        if (s.webEngine == "searx") {
            row("SearXNG server", s.searxUrl.ifBlank { "Not set: DuckDuckGo is used until it is." }) {
                editText("SearXNG server address", s.searxUrl.ifBlank { "https://" }, multiLine = false) { s.searxUrl = it; rebuild() }
            }
        }

        section("Gemini, online (free)")
        group.addView(note("When the model on this phone is not enough, Google's Gemini can write a reply instead: tap ⋯ " +
            "under a reply, then Ask Gemini, or let it write every reply. It needs your own API key, free at " +
            "aistudio.google.com (Get API key): the free tier has a daily limit, and Google may use what is sent on " +
            "it to improve its products. Only then does the chat leave the phone: the messages, and the pictures in " +
            "your last one, go to Google. With Search on, Gemini searches with Google itself (the pages it used show " +
            "under your message); if Google will not, the pages are read here as usual."))
        val key = app.geminiKey
        row("API key", when {
            s.offlineOnly -> "Off while Offline only is on (below)."
            key.isEmpty() -> "Not set: tap to paste it."
            else -> "Set (ending ${key.takeLast(4)}), kept encrypted on this phone."
        }) {
            editText("Gemini API key", "", multiLine = false) { v ->
                if (v.isNotBlank()) app.geminiKey = v
                rebuild()
            }
        }
        if (key.isNotEmpty()) {
            row("Forget the API key", "Gemini can no longer be asked until a key is set again.") {
                app.geminiKey = ""
                s.geminiAlways = false
                rebuild()
            }
        }
        row("Gemini model", Gemini.label(s.geminiModel) + (if (s.geminiModel == Gemini.DEFAULT_MODEL) " (Google's newest Flash)" else "")) {
            pickGeminiModel(key)
        }
        switch("Gemini writes every reply",
            if (key.isEmpty()) "Set an API key first." else "Every message goes to Gemini instead of the model on this phone " +
                "(Think in the message box makes it think longer). Off: only when you tap Ask Gemini.",
            s.geminiAlways && key.isNotEmpty()) { on ->
            if (on && (key.isEmpty() || s.offlineOnly)) {
                Toast.makeText(this, if (s.offlineOnly) "Offline only is on, so Nyx does not go online." else "Set an API key first.",
                    Toast.LENGTH_SHORT).show()
            } else {
                s.geminiAlways = on
            }
            rebuild()
        }

        section("Privacy and data")
        group.addView(note("Chats and models never leave this phone (with web search on, the searches and page downloads go online; " +
            "with Gemini, the chats you ask it about go to Google; nothing else). Chats, Memory, characters and paired phones are " +
            "encrypted by the app (AES-256) with a key kept in this phone's Keystore, on top of Android's own encryption" +
            (if (app.crypto.enabled) "." else ": this phone's Keystore could not be used, so they are kept as before.")))
        switch("Offline only", "Turns off model downloads and web search too, so the app never goes online.", s.offlineOnly) {
            s.offlineOnly = it
            rebuild()
        }
        row("Chats", "Search, rename, export, import or delete chats.") {
            startActivity(Intent(this, ChatsActivity::class.java))
        }
        row("Hide as a game", if (s.disguised) "On: the launcher shows Ping Pong Pro. Your code, typed as the player name in its settings, opens Nyx."
            else "The launcher shows a ping pong game instead of Nyx; a secret code you choose opens it.") { hideAsGame() }
        row("Delete all downloaded models", ModelStore.formatBytes(app.models.local().sumOf { it.sizeBytes }) + " on this phone") {
            AlertDialog.Builder(this)
                .setTitle("Delete all models?")
                .setMessage("They can be downloaded again later.")
                .setPositiveButton("Delete") { _, _ ->
                    app.engine.unload()
                    window.decorView.postDelayed({
                        app.models.local().forEach { app.models.delete(it) }
                        rebuild()
                    }, 300)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        section("About")
        row("About Nyx", "What it promises, what it is made with, credits and open-source licenses.") {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        val loaded = app.engine.loaded
        group.addView(note(
            "Nyx ${BuildConfig.VERSION_NAME}, running llama.cpp ${BuildConfig.LLAMA_CPP_VERSION} on the CPU." +
                (loaded?.let { m ->
                    "\n\nLoaded: ${m.displayName} (${m.info.desc}), ${m.nCtx} context" +
                        (if (m.ctxFitted) " (${m.config.nCtx} did not fit)" else "") +
                        ", ${if (m.config.lowMemory) "low-memory" else "fast"} mode, " +
                        "loaded in ${String.format(Locale.US, "%.1f", m.loadMs / 1000.0)}s."
                } ?: "") +
                "\n\nThe phone: ${Device.cores()} cores (${Device.fastCores()} fast), ${ModelStore.formatBytes(app.totalRam)} of memory, " +
                "${ModelStore.formatBytes(app.availableRam())} free now.",
        ))
        val report = getSharedPreferences("exits", MODE_PRIVATE).getString("last_report", null)
        if (report != null) {
            row("Last problem report", "Copy the details of the last time the app closed unexpectedly.") { copyText("report", report) }
        }
        val sys = text("", 12f, Palette.text3, mono = true).apply { setPadding(dp(20), dp(12), dp(20), 0) }
        content.addView(sys)
        app.engine.systemInfo { sys.text = it.trim().replace(" | ", "\n") }
    }

    private fun restyle() {
        Palette.apply(this, app.settings)
        recreate()
    }

    private fun applyThreadsNow() {
        if (app.engine.loaded != null) app.engine.setThreads(app.threadsNow())
    }

    private fun runSpeedTest() {
        val m = app.engine.loaded
        if (m == null || app.chat.generating || app.engine.isBusy) {
            Toast.makeText(this, if (m == null) "Load a model first." else "Wait until the model is free.", Toast.LENGTH_LONG).show()
            return
        }
        val candidates = Device.benchCandidates()
        val out = text("Measuring ${candidates.joinToString(", ")} threads with ${m.displayName}. " +
            "Keep the app open; this takes about a minute.\n", 14f, Palette.text2).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Speed test")
            .setView(out)
            .setNegativeButton("Stop") { _, _ -> app.engine.stop() }
            .setCancelable(false)
            .show()
        app.engine.bench(candidates, 128, 32, onRow = { r: BenchRow ->
            out.append(String.format(Locale.US, "\n%2d threads: read %5.1f, write %5.1f tok/s", r.threads, r.readTps, r.writeTps))
        }) { rows, error ->
            dialog.dismiss()
            if (rows.isEmpty()) {
                Toast.makeText(this, error ?: "Stopped.", Toast.LENGTH_LONG).show()
                return@bench
            }
            val best = rows.maxByOrNull { it.writeTps }!!
            val summary = rows.joinToString(", ") { String.format(Locale.US, "%d: %.1f", it.threads, it.writeTps) }
            AlertDialog.Builder(this)
                .setTitle("Fastest: ${best.threads} threads")
                .setMessage(String.format(Locale.US,
                    "Writing speed by thread count (tokens per second):\n%s\n\nUse %d threads from now on? (Eco uses half.)",
                    summary, best.threads))
                .setPositiveButton("Use ${best.threads}") { _, _ ->
                    app.settings.measuredThreads = best.threads
                    app.settings.threads = 0
                    app.settings.measuredSummary = String.format(Locale.US, "Fastest here: %d threads, %.1f tok/s writing with %s. Measured: %s.",
                        best.threads, best.writeTps, m.displayName, summary)
                    applyThreadsNow()
                    rebuild()
                }
                .setNegativeButton("Keep as is", null)
                .show()
        }
    }

    // ---- drafting test

    private fun runDraftTest(reloaded: Boolean = false) {
        val m = app.engine.loaded
        if (m == null || app.chat.generating || app.engine.isBusy) {
            Toast.makeText(this, if (m == null) "Load a model first." else "Wait until the model is free.", Toast.LENGTH_LONG).show()
            return
        }
        val local = app.models.find(m.key) ?: return
        val how = m.info.speculative
        // a block drafter (DSpark, DFlash) writes a whole block per pass; a head one word at a time
        val block = "dspark" in how || "dflash" in how
        val head = "mtp" in how || "drafter" in how || block
        if (!head) {
            val canHead = m.info.hasMtp || local.hasDrafter
            val drafter = local.catalog?.drafter
            if (!canHead) {
                AlertDialog.Builder(this)
                    .setTitle("Drafting test")
                    .setMessage(if (drafter != null) {
                        "${m.displayName} drafts with a separate drafter file (${ModelStore.formatBytes(drafter.sizeBytes)}). " +
                            "Add it on the Models screen first, then run the test."
                    } else {
                        "${m.displayName} has no MTP head or drafter, so there is nothing to test. Copying from the " +
                            "conversation still works for it when a reply repeats text."
                    })
                    .setPositiveButton("OK", null)
                    .show()
                return
            }
        }
        if ((!head || m.info.specNMax < (if (block) 7 else 3)) && !reloaded) {
            // load once with the helper and room for the longest draft, so every length can be tried
            // (a head drafter gets at most 4 whatever is asked, a block drafter 7)
            val keepTokens = app.settings.draftTokens
            val keepSpec = app.settings.speculative
            app.settings.draftTokens = 7
            app.settings.speculative = true
            Toast.makeText(this, "Loading the model with its drafting helper…", Toast.LENGTH_SHORT).show()
            app.loadModel(local) { err ->
                app.settings.draftTokens = keepTokens
                app.settings.speculative = keepSpec
                if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show() else if (!isFinishing) runDraftTest(reloaded = true)
            }
            return
        }
        if (!head) {
            Toast.makeText(this, "The drafting helper could not be loaded (not enough memory, or low-memory mode).", Toast.LENGTH_LONG).show()
            app.reloadIfNeeded()
            return
        }
        // drafting off, then each length: 1-3 for a head, and steps of 4 and 8 tokens for a block drafter
        val candidates = (if (block) listOf(0, 1, 3, 7) else listOf(0, 1, 2, 3)).filter { it <= m.info.specNMax }
        val out = text("Writing a short text ${candidates.size} times with ${m.displayName}. Keep the app open.\n", 14f, Palette.text2).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        var stopped = false
        val dialog = AlertDialog.Builder(this)
            .setTitle("Drafting test")
            .setView(out)
            .setNegativeButton("Stop") { _, _ -> stopped = true; app.engine.stop() }
            .setCancelable(false)
            .show()
        val fam = local.family.recommended()
        val results = mutableListOf<Pair<Int, Double>>()
        fun label(n: Int) = when (n) { 0 -> "off"; -1 -> "on"; else -> "$n" }
        fun next(i: Int) {
            if (stopped || i >= candidates.size || isFinishing) {
                dialog.dismiss()
                if (!stopped && results.size == candidates.size) offerDraftResult(m.key, m.displayName, results)
                else app.reloadIfNeeded()
                return
            }
            val n = candidates[i]
            val req = JSONObject()
                .put("messages", JSONArray().put(JSONObject().put("role", "user")
                    .put("content", "Explain in one paragraph how a lighthouse helps ships at night, then list three facts about lighthouses.")))
                .put("thinking", false)
                .put("now_ms", 1_760_000_000_000L)
                .put("spec_n_max", n)
                .put("sampling", JSONObject().put("temp", fam.temp.toDouble()).put("top_p", fam.topP.toDouble())
                    .put("top_k", fam.topK).put("min_p", fam.minP.toDouble()).put("repeat_penalty", fam.repeat.toDouble())
                    .put("max_tokens", 120).put("seed", 1234))
            app.engine.setThreads(app.threadsNow())
            app.engine.reply(req, object : ReplyListener {
                override fun onPromptProgress(done: Int, total: Int) {}
                override fun onUpdate(reasoning: String, content: String, generated: Int) {}
                override fun onDone(outcome: ChatOutcome) {
                    if (!outcome.ok || outcome.nGenerated < 8 || outcome.tGenMs <= 0) {
                        dialog.dismiss()
                        if (!stopped) Toast.makeText(this@SettingsActivity, outcome.error.ifBlank { "The test stopped." }, Toast.LENGTH_LONG).show()
                        app.reloadIfNeeded()
                        return
                    }
                    val tps = (outcome.nGenerated - 1) * 1000.0 / outcome.tGenMs
                    results += n to tps
                    val kept = if (outcome.nDrafted > 0) String.format(Locale.US, ", %d%% of drafts kept", outcome.nAccepted * 100 / outcome.nDrafted) else ""
                    out.append(String.format(Locale.US, "\ndrafts %-3s %5.1f tok/s%s", label(n), tps, kept))
                    next(i + 1)
                }
            })
        }
        next(0)
    }

    private fun offerDraftResult(file: String, name: String, results: List<Pair<Int, Double>>) {
        val best = results.maxByOrNull { it.second } ?: return
        val off = results.firstOrNull { it.first == 0 }?.second ?: 0.0
        val summary = results.joinToString(", ") {
            String.format(Locale.US, "%s: %.1f", if (it.first == 0) "off" else "${it.first}", it.second)
        }
        val gain = if (off > 0) String.format(Locale.US, " (%.0f%% faster than without)", (best.second / off - 1) * 100) else ""
        val msg = String.format(Locale.US, "Tokens per second with %s:\n%s\n\n", name, summary) + when {
            best.first == 0 -> "Drafting does not make this model faster on this phone. Keep it off for this model?"
            else -> "Fastest: ${best.first} drafted words per step$gain. Use that for this model?"
        }
        AlertDialog.Builder(this)
            .setTitle("Drafting test")
            .setMessage(msg)
            .setPositiveButton("Yes") { _, _ ->
                app.settings.setMeasuredDrafts(file, best.first)
                app.settings.draftTokens = 0
                if (best.first > 0) app.settings.speculative = true
                app.settings.draftSummary = String.format(Locale.US, "%s: %s tok/s. Using %s.", name, summary,
                    if (best.first == 0) "no drafting" else "${best.first} per step")
                app.reloadIfNeeded()
                rebuild()
            }
            .setNegativeButton("No") { _, _ -> app.reloadIfNeeded() }
            .setOnCancelListener { app.reloadIfNeeded() }
            .show()
    }

    // ---- rows

    /** The card the rows being built go into: one per section. */
    private lateinit var group: LinearLayout

    /** The Gemini models the key can use, asked of Google; Google's newest Flash first. */
    private fun pickGeminiModel(key: String) {
        val s = app.settings
        fun show(models: List<Gemini.Model>) {
            if (isFinishing || isDestroyed) return
            val sheet = Sheet(this, "Gemini model",
                if (models.isEmpty()) "Set an API key to see every model it can use." else "Flash models are free; some others are not.")
            sheet.item("Newest Flash (recommended)", detail = "Whichever Flash is Google's newest: quick, good and free",
                checked = s.geminiModel == Gemini.DEFAULT_MODEL) { s.geminiModel = Gemini.DEFAULT_MODEL; rebuild() }
            for (m in models) {
                sheet.item(m.name, detail = m.id, checked = s.geminiModel == m.id) { s.geminiModel = m.id; rebuild() }
            }
            sheet.show()
        }
        if (key.isEmpty() || s.offlineOnly) return show(emptyList())
        Toast.makeText(this, "Asking Google for the models…", Toast.LENGTH_SHORT).show()
        Thread({
            val models = Gemini.models(key)
            runOnUiThread { show(models) }
        }, "gemini-models").start()
    }

    private fun section(title: String) {
        content.addView(sectionTitle(title))
        group = card().apply {
            setPadding(0, dp(4), 0, dp(4))
            clipToOutline = true
            // a thin line between the settings, starting where their names do
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = android.graphics.drawable.InsetDrawable(
                android.graphics.drawable.GradientDrawable().apply { setColor(Palette.border); setSize(1, 1) }, dp(20), 0, 0, 0)
        }
        content.addView(group)
    }

    /** What Nyx remembers about you: on or off, each note (tap to forget it), add one, forget all. */
    private fun memorySheet() {
        val mem = app.memory
        val notes = mem.list()
        val sheet = Sheet(this, "Memory", "What Nyx keeps in mind in every chat, with any model. It stays on this phone.")
        sheet.item(if (mem.enabled) "On: every chat knows these" else "Off: chats do not see these", checked = mem.enabled) {
            mem.enabled = !mem.enabled
            rebuild()
        }
        sheet.item("Add something to remember", R.drawable.ic_add) {
            editText("Remember", "", multiLine = true) {
                if (!mem.add(it)) Toast.makeText(this, "Already remembered, or empty.", Toast.LENGTH_SHORT).show()
                rebuild()
            }
        }
        if (notes.isNotEmpty()) sheet.divider()
        notes.forEachIndexed { i, n ->
            sheet.item(n, detail = "Tap to forget") {
                mem.remove(i)
                rebuild()
            }
        }
        if (notes.isNotEmpty()) {
            sheet.divider().item("Forget everything", R.drawable.ic_close, danger = true) {
                AlertDialog.Builder(this)
                    .setTitle("Forget everything?")
                    .setMessage("Nyx forgets all ${notes.size} notes.")
                    .setPositiveButton("Forget") { _, _ -> mem.clear(); rebuild() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        sheet.show()
    }

    private fun note(s: String): TextView = text(s, 13f, Palette.text2).apply { setPadding(dp(20), dp(4), dp(20), dp(8)) }

    private fun hideAsGame() {
        val s = app.settings
        if (s.disguised) {
            Sheet(this, "Hidden as a game", "The launcher shows Ping Pong Pro. In the game, tap the gear and type your code as the player name, then Save.")
                .button("Show Nyx again", primary = false) {
                    Disguise.disable(this, s)
                    Toast.makeText(this, "Nyx is back in the launcher (it can take a few seconds).", Toast.LENGTH_LONG).show()
                    rebuild()
                }
                .show()
            return
        }
        val code = EditText(this).apply {
            hint = "Your secret code"
            setHintTextColor(Palette.text3)
            setTextColor(Palette.text)
            textSize = 16f * Palette.fontScale
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            background = rounded(Palette.surface2, dp(14).toFloat(), dp(1), Palette.border)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isSingleLine = true
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(text("Nyx leaves the launcher and a ping pong game called Ping Pong Pro takes its place. It is a real " +
            "game. To open Nyx: in the game, tap the gear, type your code as the player name, then Save.\n\n" +
            "Nyx locks again a minute after you leave it, or when the screen turns off. Replies being written carry on. " +
            "Notifications and the recent apps say Ping Pong Pro. Write the code down somewhere safe: without it, the " +
            "only way back in is to reinstall, which deletes your chats and models.", 14f, Palette.text2))
        box.addView(code, lp(MATCH, WRAP).apply { topMargin = dp(16) })
        Sheet(this, "Hide as a game")
            .view(box)
            .button("Hide Nyx") {
                val c = code.text.toString().trim()
                if (c.length < 4) {
                    Toast.makeText(this, "Use a code of at least 4 characters.", Toast.LENGTH_LONG).show()
                    return@button
                }
                Disguise.enable(this, s, c)
                Toast.makeText(this, "Hidden. Ping Pong Pro is in the launcher now (it can take a few seconds).", Toast.LENGTH_LONG).show()
                rebuild()
            }
            .show()
    }

    /** Websites read for each search, 2 to 100, on a slider. */
    private fun sitesSlider() {
        group.addView(websitesSlider(app.settings).apply { setPadding(dp(20), dp(12), dp(20), dp(12)) }, lp(MATCH, WRAP))
    }

    private fun row(title: String, value: String, onClick: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = ripple(null, 0f)
            setOnClickListener { onClick() }
        }
        r.addView(text(title, 15f))
        // the whole help text: at four lines Context size's was cut off mid-word
        r.addView(text(value, 13f, Palette.text2).apply { maxLines = 12; ellipsize = android.text.TextUtils.TruncateAt.END })
        group.addView(r, lp(MATCH, WRAP))
    }

    /**
     * A setting with a value: its name on the left, what it is set to on the right, and a short
     * line of help under them (two lines at most here; the whole of it where it is changed).
     */
    private fun valueRow(title: String, value: String, help: String?, onClick: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(13), dp(14), dp(13))
            background = ripple(null, 0f)
            setOnClickListener { onClick() }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(text(title, 15f), lp(0, WRAP, 1f))
        top.addView(text(value, 15f, Palette.text2).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.42f).toInt()
        }, lp(WRAP, WRAP).apply { marginStart = dp(12) })
        top.addView(text("\u203A", 20f, Palette.text3), lp(WRAP, WRAP).apply { marginStart = dp(8) })
        r.addView(top, lp(MATCH, WRAP))
        if (!help.isNullOrBlank()) {
            r.addView(text(help, 13f, Palette.text2).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), dp(20), 0)
            }, lp(MATCH, WRAP))
        }
        r.contentDescription = "$title, $value"
        group.addView(r, lp(MATCH, WRAP))
    }

    private fun choice(title: String, help: String?, options: List<String>, current: Int, onPick: (Int) -> Unit) {
        val idx = current.coerceIn(0, options.size - 1)
        valueRow(title, options[idx], help) {
            val sheet = Sheet(this, title)
            if (!help.isNullOrBlank()) {
                sheet.view(text(help, 14f, Palette.text2).apply { setPadding(0, 0, 0, dp(8)) })
                sheet.divider()
            }
            options.forEachIndexed { i, o ->
                sheet.item(o, checked = i == idx) {
                    onPick(i)
                    if (!isFinishing) rebuild()
                }
            }
            sheet.show()
        }
    }

    private fun switch(title: String, help: String?, value: Boolean, onChange: (Boolean) -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(12))
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(title, 15f))
        if (help != null) texts.addView(text(help, 13f, Palette.text2))
        r.addView(texts, lp(0, WRAP, 1f))
        val sw = SwitchCompat(this).apply {
            isChecked = value
            thumbTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Palette.switchOn, Palette.surface3),
            )
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        r.addView(sw)
        r.setOnClickListener { sw.toggle() }
        group.addView(r, lp(MATCH, WRAP))
    }

    private fun number(title: String, value: Float, help: String, onSave: (Float) -> Unit) {
        val shown = if (value == value.toInt().toFloat()) value.toInt().toString() else String.format(Locale.US, "%.2f", value)
        valueRow(title, shown, help) {
            editText(title, shown, multiLine = false, numeric = true) { t ->
                t.trim().toFloatOrNull()?.let { onSave(it) }
                rebuild()
            }
        }
    }

    private fun editText(title: String, value: String, multiLine: Boolean, numeric: Boolean = false, onSave: (String) -> Unit) {
        val field = EditText(this).apply {
            setText(value)
            setTextColor(Palette.text)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            else if (multiLine) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = 3
                maxLines = 10
                gravity = Gravity.TOP or Gravity.START
            }
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field, lp(MATCH, WRAP))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Save") { _, _ -> onSave(field.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
