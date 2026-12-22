package app.offlineai.chat.ui

import android.app.DownloadManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import app.offlineai.chat.App
import app.offlineai.chat.R
import app.offlineai.chat.data.Catalog
import app.offlineai.chat.data.CatalogModel
import app.offlineai.chat.data.DownloadState
import app.offlineai.chat.data.ExtraFile
import app.offlineai.chat.data.HfRepo
import app.offlineai.chat.data.LocalModel
import app.offlineai.chat.data.ModelStore
import app.offlineai.chat.data.PictureCatalog
import app.offlineai.chat.engine.EngineController
import java.io.File
import app.offlineai.chat.engine.Runtime as EngineRuntime

class ModelsActivity : AppCompatActivity(), EngineController.StateListener {
    private lateinit var app: App
    private lateinit var content: LinearLayout
    private lateinit var info: TextView
    private val main = Handler(Looper.getMainLooper())
    private val rows = mutableListOf<Row>()
    private var importing: Pair<String, Int>? = null  // file name, percent
    private var importRow: TextView? = null
    private var knownLocal = emptySet<String>()
    private lateinit var search: EditText
    private lateinit var noMatch: TextView

    /** A group of rows and the title and note above it, hidden together when a search leaves none. */
    private class Section(val header: List<View>, val rows: List<Row>)
    private val sections = mutableListOf<Section>()

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        // a picture file given to the model in use takes effect straight away (reloaded with it)
        if (uri != null) startImport { p, d -> app.models.import(uri, p) { e -> if (e == null) app.reloadIfNeeded(); d(e) } }
    }

    // a model imported from the phone gets its picture support the same way: its mmproj .gguf, picked by hand
    private var picturesFor: String? = null
    private val pickPictures = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val model = picturesFor?.let { app.models.find(it) }
        picturesFor = null
        if (uri != null && model != null) {
            startImport("Picture support added: photos and videos now work with ${model.displayName}.") { p, d ->
                app.models.importPictures(uri, model, p) { e ->
                    if (e == null && app.engine.loaded?.key == model.file.name) app.reloadIfNeeded()
                    d(e)
                }
            }
        }
    }

    // an MNN model is a folder (config.json, llm.mnn, llm.mnn.weight, the tokenizer): picked whole
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) startImport { p, d -> app.models.importMnnFolder(uri, p, d) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        picturesFor?.let { outState.putString("pictures_for", it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        picturesFor = savedInstanceState?.getString("pictures_for")
        app = App.of(this)
        Palette.apply(this, app.settings)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }
        root.addView(topBar("Models"), lp(MATCH, WRAP))
        search = EditText(this).apply {
            hint = "Search models"
            isSingleLine = true
            setHintTextColor(Palette.text3)
            setTextColor(Palette.text)
            textSize = 15f * Palette.fontScale
            isSingleLine = true
            background = rounded(Palette.surface2, dp(20).toFloat(), dp(1), Palette.border)
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                ContextCompat.getDrawable(context, R.drawable.ic_search)
                    ?.mutate()?.apply { setTint(Palette.text3) }, null, null, null,
            )
            compoundDrawablePadding = dp(8)
            setPaddingRelative(dp(12), dp(8), dp(16), dp(8))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) = applyFilter()
            })
        }
        root.addView(search, lp(MATCH, WRAP).apply { setMargins(dp(16), dp(4), dp(16), dp(8)) })
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        setContentView(root)
        edgeToEdge(root)
        info = text("", 13f, Palette.text2).apply { setPadding(dp(20), dp(4), dp(20), dp(4)) }
        build()
        app.engine.addListener(this)
    }

    override fun onDestroy() {
        app.engine.removeListener(this)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        main.post(ticker)
    }

    override fun onPause() {
        main.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onEngineState() = refresh()

    /** Lays the screen out again; used when the set of files changes. */
    private fun build() {
        content.removeAllViews()
        rows.clear()
        sections.clear()
        importRow = null
        content.addView(info)
        noMatch = text("No model matches that.", 14f, Palette.text2).apply {
            setPadding(dp(20), dp(16), dp(20), dp(8))
            visibility = View.GONE
        }
        content.addView(noMatch)

        // the models that make pictures live on the Pictures screen; they are found from here too
        content.addView(sectionTitle("Picture models"))
        val here = PictureCatalog.all.count { java.io.File(app.models.dir, it.key).isFile }
        content.addView(card().apply {
            addView(text("Make pictures from words", 17f, bold = true))
            addView(text(
                "New: FLUX.2 klein 4B and Z-Image Turbo, which follow long prompts and can write words into the " +
                    "picture. Also DreamShaper XL Turbo and RealVisXL Lightning (SDXL, 2.8 GB), Realistic Vision 6, " +
                    "SD-Turbo, SDXS 512 (683 MB, about 8 s a picture) and more. They run here on the phone, like the " +
                    "chat models, and carry on in the background." +
                    if (here > 0) " $here on this phone." else "",
                14f, Palette.text2,
            ).apply { setPadding(0, dp(4), 0, dp(12)) })
            addView(pill(if (here > 0) "Open Pictures" else "Choose a picture model", primary = true) {
                startActivity(android.content.Intent(this@ModelsActivity, PicturesActivity::class.java))
            }, lp(WRAP, WRAP))
        })

        // the catalog, grouped by what you would pick it for
        val byId = Catalog.models.associateBy { it.id }
        val placed = mutableSetOf<String>()
        // one engine picked in Settings: only its models
        val only = app.settings.engineFilter
        if (only != null) {
            content.addView(text("Showing ${only.label} models only. Settings, Engine, to see them all.", 13f, Palette.text2).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
            })
        }
        fun group(title: String, note: String?, ids: List<String>) {
            val ms = ids.mapNotNull { byId[it] }.filter { only == null || it.runtime == only }
            placed += ids
            if (ms.isEmpty()) return
            val header = mutableListOf<View>(sectionTitle(title))
            if (note != null) header += text(note, 13f, Palette.text2).apply { setPadding(dp(20), 0, dp(20), dp(6)) }
            header.forEach { content.addView(it) }
            sections += Section(header, ms.map { m -> Row(m.file, m, m.name, m.maker, m.blurb).also { addRow(it) } })
        }
        group("Best for this phone", null, listOf("gemma4-e4b", "nemotron35-bolt-e4b", "qwen35-4b", "bonsai2-9b", "gemma4-e2b"))
        group("New: Spark-X2.6",
            "iFlytek's on-device models from October 2026, made for agent-style work: planning, tools, long instructions " +
                "and code. They think before answering.",
            listOf("spark-x26-4b", "spark-x26-1.7b"))
        group("Pictures and video",
            "From 2B to 8B. They look at photos, screenshots and documents, and at videos as a few frames with their " +
                "times. Add picture support on a model's row once it is here.",
            listOf("lfm3-vl-2b", "qwen3vl-2b", "lfm25-vl-3b", "qwen3vl-4b", "qwen3vl-8b"))
        group("Translate and rewrite",
            "Made for one job each. Tools (on the chat screen's menu) uses them when they are on the phone, and any " +
                "chat model otherwise.",
            listOf("index-translate-2b", "humanizer-12b"))
        group("Small and fast", "Under 2 GB. Quick replies, light on memory and battery; they know less.",
            listOf("lfm3-1.7b", "qwen35-2b", "lfm25-vl-1.6b", "lfm25-1.2b", "llama32-1b", "qwen35-0.8b", "gemma3-270m"))
        group("More 3-4B models", null, listOf("llama32-3b", "ministral3-3b", "granite41-3b", "phi4-mini"))
        group("Community", "Qwen3.5 4B tuned by people outside Alibaba.",
            listOf("qwopus35-4b-v3", "qwopus35-4b-coder", "qwen38-4b", "teichai-qwen35-4b", "adi-qwen35-4b-glm"))
        group("Uncensored (abliterated)",
            "Community copies of the models above with their refusals removed. They answer what the originals decline; " +
                "what they say is up to you to judge.",
            listOf("abl-gemma4-e4b", "abl-qwen35-4b", "abl-spark-x26-4b", "abl-gemma4-e2b", "abl-qwen35-2b", "abl-llama32-3b",
                "abl-lfm3-1.7b", "abl-lfm25-1.2b", "abl-qwen35-9b", "abl-qwen3vl-8b"))
        group("Bigger models",
            "8B to 27B, squeezed to 1-3 bits. Smarter on hard questions, but they need almost all of an 8 GB phone's " +
                "free memory and write more slowly. Close other apps before loading one.",
            listOf("ornith15-9b", "lfm25-8b-a1b", "qwen35-9b-iq3", "qwen35-9b-q3km", "gemma4-12b", "bonsai-27b"))
        group("For two or more phones",
            "Too big for one phone: they run across your phones on the same Wi-Fi, each holding part of the model " +
                "(Settings, Phones together). Every word waits for the Wi-Fi, so they write slowly, but they know far more.",
            listOf("bonsai2-27b", "qwen35-27b", "gemma4-31b", "gemma4-26b-a4b", "qwen35-35b-a3b"))
        group("bitnet.cpp: 1.58-bit models",
            "Trained from the start with weights of -1, 0 or +1, so they are tiny and quick on the processor. They run " +
                "on Microsoft's bitnet.cpp engine; text only.",
            listOf("bitnet-2b", "falcon-e-3b", "falcon-e-1b"))
        group("LiteRT-LM: Google's phone engine",
            "Google's own .litertlm builds, run by LiteRT-LM on the processor or the graphics chip (Settings, Engine). " +
                "Text only here.",
            listOf("litert-gemma4-e2b", "litert-gemma4-e4b", "litert-qwen35-4b-coder", "litert-lfm25-2.6b", "litert-lfm3-1.7b",
                "litert-qwen35-0.8b", "litert-qwen3-0.6b"))
        group("MNN: Alibaba's phone engine",
            "Models exported to MNN, the engine in Alibaba's MNN Chat: fast on ARM, on the processor or the graphics " +
                "chip (Settings, Engine). Each is a folder of files, downloaded together. Text only here.",
            listOf("mnn-qwen3-4b-2507", "mnn-qwen3-1.7b", "mnn-qwen25-coder-1.5b", "mnn-lfm25-1.2b", "mnn-minicpm5-1b"))
        // anything in the catalog not placed above still shows
        group("Other", null, Catalog.models.map { it.id }.filter { it !in placed })

        val local = app.models.local()
        knownLocal = local.map { it.file.name }.toSet()
        val others = local.filter { (it.catalog == null || it.legacy) && (only == null || it.runtime == only) }
        if (others.isNotEmpty() || importing != null) {
            val header = sectionTitle("Your files")
            content.addView(header)
            sections += Section(listOf(header), others.map { f ->
                val c = f.catalog
                if (f.legacy && c != null) {
                    Row(f.file.name, null, f.displayName, c.maker,
                        "An older, heavier copy of ${c.name}. The ${c.name} above needs ${ModelStore.formatBytes(c.residentBytes)} " +
                            "of memory instead of ${ModelStore.formatBytes(f.memBytes)} and writes faster: download it, then delete this one.",
                    ).also { addRow(it) }
                } else {
                    Row(f.file.name, null, f.displayName, "Added by you", null).also { addRow(it) }
                }
            })
        }
        importing?.let { (name, pct) ->
            importRow = text("Copying $name… $pct%", 14f, Palette.text2).apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
            content.addView(importRow)
        }

        content.addView(sectionTitle("Add another"))
        val add = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }
        add.addView(pill("Import a model file from this phone") { pickFile.launch(arrayOf("*/*")) }, lp(MATCH, WRAP))
        add.addView(pill("Import an MNN model folder") { pickFolder.launch(null) }, lp(MATCH, WRAP).apply { topMargin = dp(10) })
        add.addView(pill("Download from Hugging Face or a link") { askLink() }, lp(MATCH, WRAP).apply { topMargin = dp(10) })
        add.addView(text(
            "Any GGUF or LiteRT-LM (.litertlm) model works if it fits in memory. Q4_K_M files of 4B models or smaller run well on an 8 GB phone. " +
                "An MNN model is a folder (config.json, llm.mnn, llm.mnn.weight and the tokenizer): pick the folder, or its zip. " +
                "Paste a Hugging Face model page to pick one of its files; its picture support comes with it.",
            12f, Palette.text3,
        ).apply { setPadding(0, dp(12), 0, 0) }, lp(MATCH, WRAP))
        content.addView(add, lp(MATCH, WRAP))
        applyFilter()
        refresh()
    }

    /** Shows the rows whose name, maker, description or abilities hold every word searched for. */
    private fun applyFilter() {
        if (!::noMatch.isInitialized) return
        val words = search.text.toString().lowercase().split(' ').filter { it.isNotBlank() }
        var shown = 0
        for (sec in sections) {
            var any = false
            for (r in sec.rows) {
                val show = words.all { it in r.searchText }
                r.view.visibility = if (show) View.VISIBLE else View.GONE
                if (show) {
                    any = true
                    shown++
                }
            }
            sec.header.forEach { it.visibility = if (any) View.VISIBLE else View.GONE }
        }
        noMatch.visibility = if (words.isNotEmpty() && shown == 0) View.VISIBLE else View.GONE
    }

    private fun addRow(r: Row) {
        rows.add(r)
        content.addView(r.view)
    }

    private fun refresh() {
        val downloads = try {
            app.models.poll().associateBy { it.fileName }
        } catch (e: Exception) {
            emptyMap()
        }
        // the folder is listed once per refresh (every second), not once for every row
        val local = app.models.local().associateBy { it.file.name }
        if (local.keys != knownLocal) {
            build()
            return
        }
        val free = app.models.freeBytes()
        val freeRam = app.availableRam()
        info.text = "Models are kept in this app's own folder and never leave the phone. " +
            (if (free >= 0) "${ModelStore.formatBytes(free)} of storage free. " else "") +
            "Memory: ${ModelStore.formatBytes(freeRam)} free of ${ModelStore.formatBytes(app.totalRam)}." +
            (if (app.settings.offlineOnly) "\nOffline only is on (Settings), so downloads are off." else "")
        rows.forEach { it.update(downloads, local, freeRam) }
        importing?.let { (name, pct) -> importRow?.text = "Copying $name… $pct%" }
    }

    private inner class Row(
        val fileName: String,
        val catalog: CatalogModel?,
        title: String,
        tag: String,
        blurb: String?,
    ) {
        val view = card()
        private val abilities = buildList {
            val c = catalog
            if (c != null) {
                if (c.runtime != EngineRuntime.LLAMA) add(c.runtime.label)
                if (c.thinks) add("Thinks")
                if (c.pictures != null) add("Pictures & video")
                if (c.hears) add("Sound")
                if (c.mtp || c.drafter != null) add("Drafting")
                if (c.uncensored) add("Uncensored")
                if (c.large) add("Big")
            }
        }
        /** What a search looks through, in lower case. */
        val searchText = listOf(title, tag, blurb ?: "", fileName, catalog?.family?.name ?: "", abilities.joinToString(" "))
            .joinToString(" ").lowercase()
        private val status = text("", 13f, Palette.text2)
        private val extra = text("", 12f, Palette.text3)
        private val bar = ProgressBar(this@ModelsActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Palette.surface3)
        }
        // the row's buttons, going on to the next line when they do not fit side by side
        private val actions = FlowLayout(this@ModelsActivity)
        private var actionsKey = ""

        // download speed: bytes per millisecond, smoothed over the last few refreshes
        private var lastDone = -1L
        private var lastAt = 0L
        private var rate = 0.0

        init {
            val head = LinearLayout(this@ModelsActivity).apply { orientation = LinearLayout.HORIZONTAL }
            head.addView(text(title, 16f, bold = true), lp(0, WRAP, 1f))
            val size = catalog?.sizeBytes ?: File(app.models.dir, fileName).length()
            head.addView(text(ModelStore.formatBytes(size), 13f, Palette.text3))
            view.addView(head)
            view.addView(text(tag, 12f, if (catalog?.official == true) Palette.accent else Palette.text3).apply {
                setPadding(0, dp(2), 0, 0)
            })
            if (blurb != null) {
                // three lines, and the rest a tap away, so the list reads at a glance
                view.addView(text(blurb, 14f, Palette.text2).apply {
                    setPadding(0, dp(8), 0, 0)
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setOnClickListener {
                        val open = maxLines == 3
                        maxLines = if (open) Int.MAX_VALUE else 3
                        ellipsize = if (open) null else android.text.TextUtils.TruncateAt.END
                    }
                })
            }
            if (abilities.isNotEmpty()) {
                val chips = FlowLayout(this@ModelsActivity, 6)
                for (a in abilities) {
                    chips.addView(text(a, 12f, Palette.text2).apply {
                        background = rounded(Palette.surface2, dp(6).toFloat(), dp(1), Palette.border)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                    })
                }
                view.addView(chips, lp(MATCH, WRAP).apply { topMargin = dp(8) })
            }
            view.addView(bar, lp(MATCH, dp(4)).apply { topMargin = dp(10) })
            view.addView(status, lp(MATCH, WRAP).apply { topMargin = dp(6) })
            view.addView(extra, lp(MATCH, WRAP).apply { topMargin = dp(4) })
            view.addView(actions, lp(MATCH, WRAP).apply { topMargin = dp(10) })
        }

        /** Picture support and the drafter: what is there, what is downloading. */
        private fun extras(local: LocalModel?, downloads: Map<String, DownloadState>): Pair<String, String> {
            val c = catalog ?: return if (local != null && importedGguf(local)) {
                (if (local.hasPictures) "Picture support: on this phone (${ModelStore.formatBytes(local.picturesFile.length())})" else "") to
                    "mmproj:${local.hasPictures}"
            } else {
                "" to ""
            }
            val lines = mutableListOf<String>()
            val keyParts = mutableListOf<String>()
            fun one(kind: String, file: ExtraFile?, have: Boolean, what: String) {
                if (file == null) return
                val d = downloads[app.models.companionKey(fileName, kind)]
                val failed = app.models.failures[app.models.companionKey(fileName, kind)]
                val state = when {
                    have -> "have"
                    d != null -> "dl"
                    else -> "none"
                }
                keyParts += "$kind:$state"
                when {
                    have -> lines += "$what: on this phone (${ModelStore.formatBytes(file.sizeBytes)})"
                    d != null -> {
                        val total = if (d.total > 0) d.total else file.sizeBytes
                        lines += "$what: downloading ${ModelStore.formatBytes(d.done)} of ${ModelStore.formatBytes(total)}"
                    }
                    failed != null -> lines += "$what: $failed"
                    local != null -> lines += "$what: not downloaded (${ModelStore.formatBytes(file.sizeBytes)})"
                }
            }
            one("mmproj", c.pictures, local?.hasPictures == true, if (c.hears) "Picture and sound support" else "Picture support")
            one("drafter", c.drafter, local?.hasDrafter == true, "Drafter")
            if (local?.isOlderCopy == true) lines += "This copy was downloaded before the faster MTP version. Delete it and download it again to write faster."
            return lines.joinToString("\n") to keyParts.joinToString(",")
        }

        fun update(downloads: Map<String, DownloadState>, localByName: Map<String, LocalModel>, freeRam: Long) {
            val d = downloads[fileName]
            val e = app.engine
            val local = localByName[fileName]
            val loadedNow = e.loaded
            val isLoaded = loadedNow?.key == fileName
            val isLoading = e.isLoading && e.loadingKey == fileName
            val failure = app.models.failures[fileName]
            bar.visibility = View.GONE
            bar.isIndeterminate = false
            status.setTextColor(Palette.text2)
            val key: String
            when {
                isLoaded && loadedNow != null -> {
                    key = "loaded"
                    val i = loadedNow.info
                    status.setTextColor(Palette.positive)
                    status.text = "In use · ${i.desc.ifBlank { i.arch }} · ${i.nCtx} context" +
                        (if (loadedNow.ctxFitted) " (fit to memory)" else "") + " · " +
                        (if (loadedNow.config.lowMemory) "low-memory mode" else "fast mode")
                }
                isLoading -> {
                    key = "loading"
                    bar.visibility = View.VISIBLE
                    if (e.phase == EngineController.Phase.WARMING) {
                        bar.isIndeterminate = true
                        status.text = "Getting ready…"
                    } else {
                        bar.progress = (e.loadProgress * 1000).toInt()
                        status.text = "Loading… ${(e.loadProgress * 100).toInt()}%"
                    }
                }
                local != null -> {
                    key = "local"
                    val need = app.estimatedRam(local)
                    val low = app.lowMemoryFor(local)
                    if (need > app.totalRam * 0.8 && !low) {
                        status.setTextColor(Palette.caution)
                        status.text = "On this phone · needs about ${ModelStore.formatBytes(need)} of memory, more than this phone has free"
                    } else {
                        status.text = "On this phone · needs about ${ModelStore.formatBytes(need)} of memory" +
                            (if (low) " · loads in low-memory mode" else "")
                    }
                }
                d != null -> {
                    key = "downloading"
                    bar.visibility = View.VISIBLE
                    val total: Long = if (d.total > 0) d.total else catalog?.sizeBytes ?: 0L
                    bar.isIndeterminate = total <= 0
                    if (total > 0) bar.progress = (d.done * 1000 / total).toInt()
                    status.text = when (d.status) {
                        DownloadManager.STATUS_PAUSED -> when (d.reason) {
                            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for a connection…"
                            DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi…"
                            DownloadManager.PAUSED_WAITING_TO_RETRY -> "Connection dropped, retrying…"
                            else -> "Paused"
                        }
                        DownloadManager.STATUS_PENDING -> "Starting…"
                        else -> {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (lastDone in 0..d.done && now - lastAt >= 500) {
                                val recent = (d.done - lastDone).toDouble() / (now - lastAt)
                                rate = if (rate <= 0.0) recent else rate * 0.7 + recent * 0.3
                            }
                            if (lastDone < 0 || now - lastAt >= 500) {
                                lastDone = d.done
                                lastAt = now
                            }
                            val speed = if (rate > 0.0) " · ${ModelStore.formatBytes((rate * 1000).toLong())}/s" else ""
                            val left = if (rate > 0.0 && total > d.done) " · ${timeLeft(((total - d.done) / rate / 1000).toLong())} left" else ""
                            "Downloading ${ModelStore.formatBytes(d.done)} of ${if (total > 0) ModelStore.formatBytes(total) else "?"}$speed$left"
                        }
                    }
                    if (d.status != DownloadManager.STATUS_RUNNING) {
                        // paused or starting: the next speed is measured afresh
                        lastDone = -1L
                        rate = 0.0
                    }
                }
                else -> {
                    key = "remote"
                    if (failure != null) {
                        status.setTextColor(Palette.danger)
                        status.text = failure
                    } else if (catalog != null) {
                        // whether it would fit before it is downloaded, from the memory free right now
                        val need = app.estimatedRam(catalog)
                        val fits = need <= freeRam
                        val shared = app.phonesFreeRam()
                        val fitsShared = !fits && shared > 0 && need <= freeRam + shared
                        status.setTextColor(if (fits || fitsShared) Palette.text2 else Palette.caution)
                        status.text = "Not downloaded · needs about ${ModelStore.formatBytes(need)} of memory, " + when {
                            fits -> "fits in what is free now"
                            fitsShared -> "fits with your other phones (Phones together)"
                            catalog.phones > 1 -> "needs ${catalog.phones - 1} more phone${if (catalog.phones > 2) "s" else ""} on the same Wi-Fi (Settings, Phones together)"
                            else -> "more than is free now (close other apps first)"
                        }
                    } else {
                        status.text = "Not downloaded"
                    }
                }
            }
            val (extraText, extraKey) = extras(local, downloads)
            extra.text = extraText
            extra.visibility = if (extraText.isEmpty()) View.GONE else View.VISIBLE
            val fullKey = "$key|$extraKey"
            if (fullKey != actionsKey) {
                actionsKey = fullKey
                actions.removeAllViews()
                @Suppress("UNUSED_PARAMETER")
                fun add(v: View, second: Boolean = false) = actions.addView(v)
                when (key) {
                    "loaded" -> add(pill("Unload") { app.engine.unload() })
                    "loading" -> add(pill("Cancel") { app.engine.cancelLoading() })
                    "local" -> {
                        add(pill("Use", primary = true) { app.models.find(fileName)?.let { use(it) } })
                        add(pill("Delete", danger = true) { app.models.find(fileName)?.let { confirmDelete(it) } })
                    }
                    "downloading" -> add(pill("Cancel") { app.models.cancel(fileName); refresh() })
                    "remote" -> if (catalog != null) add(pill("Download", primary = true) { download(catalog) })
                }
                // picture support and the drafter, once the model itself is here
                val c = catalog
                if (c != null && (key == "local" || key == "loaded")) {
                    val lm = local
                    val pics = c.pictures
                    if (pics != null && lm != null) {
                        val k = app.models.companionKey(fileName, "mmproj")
                        when {
                            downloads.containsKey(k) -> add(pill("Stop picture download") { app.models.cancel(k); refresh() }, true)
                            lm.hasPictures -> add(pill("Remove picture support") { removeExtra(lm, "mmproj") }, true)
                            else -> add(pill("Add picture support (${ModelStore.formatBytes(pics.sizeBytes)})") {
                                downloadExtra(c, "mmproj", pics, "${c.name} picture support")
                            }, true)
                        }
                    }
                    val dr = c.drafter
                    if (dr != null && lm != null && !lm.hasDrafter && !downloads.containsKey(app.models.companionKey(fileName, "drafter"))) {
                        add(pill("Add drafter (${ModelStore.formatBytes(dr.sizeBytes)})") {
                            downloadExtra(c, "drafter", dr, "${c.name} drafter")
                        }, true)
                    }
                }
                // a GGUF imported from the phone: its picture support is its mmproj file, picked from the phone too
                val im = local
                if (c == null && im != null && importedGguf(im) && (key == "local" || key == "loaded")) {
                    if (im.hasPictures) {
                        add(pill("Remove picture support") { removeExtra(im, "mmproj") }, true)
                    } else {
                        add(pill("Add picture support (its mmproj file)") {
                            picturesFor = im.file.name
                            pickPictures.launch(arrayOf("*/*"))
                        }, true)
                    }
                }
            }
        }
    }

    /** "about 40 s", "12 min", "1 h 5 min". */
    private fun timeLeft(seconds: Long): String = when {
        seconds < 60 -> "under a minute"
        seconds < 3600 -> "${(seconds + 30) / 60} min"
        else -> "${seconds / 3600} h ${(seconds % 3600 + 30) / 60} min"
    }

    private fun downloadExtra(m: CatalogModel, kind: String, f: ExtraFile, title: String) {
        if (offlineBlocked()) return
        val free = app.models.freeBytes()
        if (free in 0 until f.sizeBytes + 100_000_000L) {
            Toast.makeText(this, "Not enough free space (${ModelStore.formatBytes(f.sizeBytes)} needed).", Toast.LENGTH_LONG).show()
            return
        }
        val error = app.models.downloadCompanion(m.file, kind, f, title)
        Toast.makeText(this, error ?: "Downloading. The model reloads with it when you go back to the chat.", Toast.LENGTH_LONG).show()
        refresh()
    }

    private fun removeExtra(model: LocalModel, kind: String) {
        val loadedNow = app.engine.loaded?.key == model.file.name
        app.models.deleteCompanion(model, kind)
        if (loadedNow) app.reloadIfNeeded()
        refresh()
    }

    private fun use(model: LocalModel) {
        if (app.chat.generating) {
            Toast.makeText(this, "Wait for the reply to finish, or stop it, first.", Toast.LENGTH_LONG).show()
            return
        }
        val need = app.estimatedRam(model)
        val free = app.availableRam()
        val go = {
            app.loadModel(model)
            finish()
        }
        // other phones taking part of it make room the free memory here does not show
        if (need > free && !app.lowMemoryFor(model) && app.configFor(model).rpc.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("This may not fit right now")
                .setMessage("${model.displayName} needs about ${ModelStore.formatBytes(need)} of memory and " +
                    "${ModelStore.formatBytes(free)} is free. If it does not fit, it still loads, but it has to read itself " +
                    "from storage again for every step, and a single message can take minutes. Close other apps first, " +
                    "lower the context size, or pick a smaller model (Ternary Bonsai 2 9B is 2.6 GB).")
                .setPositiveButton("Load anyway") { _, _ -> go() }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            go()
        }
    }

    private fun confirmDelete(model: LocalModel) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${model.displayName}?")
            .setMessage("This frees ${ModelStore.formatBytes(model.sizeBytes)}. You can download it again later.")
            .setPositiveButton("Delete") { _, _ ->
                if (app.engine.loaded?.key == model.file.name) app.engine.unload()
                // a team partner goes too, and the team answers with the model alone from then on
                if (app.settings.teamPartner == model.file.name) {
                    app.settings.teamPartner = null
                    app.applyTeamPartner()
                }
                // let the engine let go of the file first
                main.postDelayed({
                    app.models.delete(model)
                    build()
                }, 300)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun offlineBlocked(): Boolean {
        if (!app.settings.offlineOnly) return false
        AlertDialog.Builder(this)
            .setTitle("Offline only is on")
            .setMessage("Downloads are turned off. Turn off Offline only in Settings to download models.")
            .setPositiveButton("OK", null)
            .show()
        return true
    }

    private fun download(m: CatalogModel, phonesChecked: Boolean = false) {
        if (offlineBlocked()) return
        // a model for several phones, and no phone to share it with yet: say so before 8 GB come down
        if (!phonesChecked && m.phones > 1 && app.phones.saved().none { it.enabled }) {
            AlertDialog.Builder(this)
                .setTitle("${m.name} needs ${m.phones} phones")
                .setMessage("It is too big for one phone: it runs across ${m.phones} phones on the same Wi-Fi, each holding " +
                    "part of it. Pair your other phone first (Phones together), then download it here.")
                .setPositiveButton("Pair a phone") { _, _ -> startActivity(android.content.Intent(this, PhonesActivity::class.java)) }
                .setNeutralButton("Download anyway") { _, _ -> download(m, phonesChecked = true) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val free = app.models.freeBytes()
        if (free in 0 until m.sizeBytes + 200_000_000L) {
            AlertDialog.Builder(this)
                .setTitle("Not enough space")
                .setMessage("${m.name} needs ${ModelStore.formatBytes(m.sizeBytes)} and ${ModelStore.formatBytes(free)} is free.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        // the drafter is not downloaded with it: on phone-class CPUs it rarely pays off (see Settings,
        // drafting test), so it is a separate button on the model's row
        val error = app.models.download(m.url, m.file, m.name)
        Toast.makeText(this, error ?: "Downloading ${m.name}. It carries on if you leave the app.", Toast.LENGTH_LONG).show()
        refresh()
    }

    private fun askLink() {
        if (offlineBlocked()) return
        val field = EditText(this).apply {
            hint = "huggingface.co/owner/model, or a .gguf link"
            setTextColor(Palette.text)
            setHintTextColor(Palette.text3)
            isSingleLine = true
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field, lp(MATCH, WRAP))
        }
        AlertDialog.Builder(this)
            .setTitle("Download from a link")
            .setMessage("Paste a Hugging Face model page to pick one of its files, or a link to a .gguf or .litertlm file.")
            .setView(box)
            .setPositiveButton("Next") { _, _ -> openLink(field.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A pasted link: a model file starts downloading; a Hugging Face model page shows its files to pick from. */
    internal fun openLink(raw: String) {
        val parsed = ModelStore.parseLink(raw)
        if (parsed != null) {
            val (url, name) = parsed
            if (app.models.find(name) != null) {
                Toast.makeText(this, "$name is already on this phone.", Toast.LENGTH_LONG).show()
            } else {
                val error = app.models.download(url, name, name)
                Toast.makeText(this, error ?: "Downloading $name.", Toast.LENGTH_LONG).show()
                build()
            }
            return
        }
        val repo = HfRepo.repoOf(raw)
        if (repo == null) {
            AlertDialog.Builder(this)
                .setTitle("That link won't work")
                .setMessage("Paste a Hugging Face model page (huggingface.co/owner/model) or a link that ends in a .gguf or .litertlm file.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        browseRepo(repo)
    }

    /** Reads [repo]'s file list (only that is asked of Hugging Face) and offers the files this phone can run. */
    private fun browseRepo(repo: String) {
        val wait = Sheet(this, repo, "Reading the model's files…")
        wait.view(ProgressBar(this).apply { isIndeterminate = true }.also { it.setPadding(0, dp(8), 0, dp(24)) })
        wait.show()
        Thread {
            val result = runCatching {
                val c = java.net.URL(HfRepo.listingUrl(repo)).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", "OfflineAI/0.1 (Android)")
                c.setRequestProperty("Accept", "application/json")
                try {
                    when (val code = c.responseCode) {
                        200 -> HfRepo.parse(c.inputStream.bufferedReader().use { it.readText() })
                        401, 403 -> throw IllegalStateException("That model needs a sign-in on Hugging Face, so its files can't be listed here.")
                        404 -> throw IllegalStateException("There is no model at huggingface.co/$repo. Check the link.")
                        else -> throw IllegalStateException("Hugging Face answered with an error ($code). Try again in a moment.")
                    }
                } finally {
                    c.disconnect()
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // closed by hand while it read: that was a cancel
                if (!wait.isShowing) return@runOnUiThread
                wait.dismiss {
                    if (isFinishing || isDestroyed) return@dismiss
                    result.onSuccess { showRepo(repo, it) }.onFailure { e ->
                        val msg = if (e is IllegalStateException) e.message else "Hugging Face could not be reached. Check the internet connection and try again."
                        AlertDialog.Builder(this).setTitle("Could not read the model").setMessage(msg).setPositiveButton("OK", null).show()
                    }
                }
            }
        }.start()
    }

    internal fun showRepo(repo: String, l: HfRepo.Listing) {
        val skipped = buildList {
            if (l.split > 0) add("${l.split} split into parts (not supported yet)")
            if (l.otherChips > 0) add("${l.otherChips} made for another chip or a browser")
        }.joinToString("; ")
        if (l.models.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Nothing to run here")
                .setMessage("huggingface.co/$repo has no .gguf or .litertlm file this app can run" +
                    (if (skipped.isEmpty()) "." else " ($skipped).") + " Look for a page whose name ends in GGUF.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val best = HfRepo.suggested(l.models, app.totalRam)
        val pictures = l.pictures
        val sub = buildString {
            append("Smaller files are faster and need less memory.")
            if (pictures != null) append(" Picture support (${ModelStore.formatBytes(pictures.size)}) comes with any .gguf you pick.")
        }
        val sheet = Sheet(this, repo.substringAfter('/'), sub)
        for (f in l.models) {
            val have = app.models.find(f.name) != null
            val detail = buildList {
                add(ModelStore.formatBytes(f.size))
                if (f.litert) add("LiteRT-LM")
                if (f === best) add("a good fit for this phone")
                if (have) add("on this phone")
            }.joinToString(" · ")
            sheet.item(f.name, if (have) R.drawable.ic_chip else R.drawable.ic_download, detail, checked = f === best && !have, enabled = !have) {
                fetchFromRepo(repo, f, pictures.takeIf { !f.litert })
            }
        }
        if (skipped.isNotEmpty()) sheet.view(text("Left out: $skipped.", 12f, Palette.text3).apply { setPadding(0, dp(8), 0, dp(8)) })
        sheet.show()
    }

    private fun fetchFromRepo(repo: String, f: HfRepo.Entry, pictures: HfRepo.Entry?) {
        if (offlineBlocked()) return
        val free = app.models.freeBytes()
        val need = f.size + (pictures?.size ?: 0L)
        if (free in 0 until need + 200_000_000L) {
            AlertDialog.Builder(this)
                .setTitle("Not enough space")
                .setMessage("${f.name} needs ${ModelStore.formatBytes(need)} and ${ModelStore.formatBytes(free)} is free.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val error = app.models.download(HfRepo.fileUrl(repo, f.path), f.name, f.name)
        if (error == null && pictures != null) {
            File(app.models.dir, "extras/${f.name}").mkdirs()
            app.models.download(HfRepo.fileUrl(repo, pictures.path), app.models.companionKey(f.name, "mmproj"), "Picture support for ${f.name}")
        }
        Toast.makeText(this, error ?: ("Downloading ${f.name}" + (if (pictures != null) " with its picture support." else ".")), Toast.LENGTH_LONG).show()
        build()
    }

    /** Runs one import ([run] gets the progress and done callbacks), showing its progress and how it ended. */
    private fun importedGguf(m: LocalModel) = m.catalog == null && m.file.isFile && m.file.name.endsWith(".gguf", ignoreCase = true)

    private fun startImport(
        okText: String = "Added. Tap Use to load it.",
        run: (onProgress: (Long, Long) -> Unit, onDone: (String?) -> Unit) -> Unit,
    ) {
        if (importing != null) return
        importing = "the file" to 0
        build()
        run({ done, total ->
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            importing = (importing?.first ?: "the file") to pct
            importRow?.text = "Copying… $pct%"
        }) { error ->
            importing = null
            if (!isFinishing && !isDestroyed) {
                build()
                if (error != null) {
                    AlertDialog.Builder(this)
                        .setTitle("Could not import")
                        .setMessage(error)
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    Toast.makeText(this, app.models.takeImportNote() ?: okText, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
