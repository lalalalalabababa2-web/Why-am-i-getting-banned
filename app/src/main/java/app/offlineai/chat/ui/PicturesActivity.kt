package app.offlineai.chat.ui

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.util.LruCache
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.offlineai.chat.App
import app.offlineai.chat.R
import app.offlineai.chat.data.Disguise
import app.offlineai.chat.data.ModelStore
import app.offlineai.chat.data.MyPictures
import app.offlineai.chat.data.PhotoMode
import app.offlineai.chat.data.Picture
import app.offlineai.chat.data.PictureCatalog
import app.offlineai.chat.data.PictureModel
import app.offlineai.chat.data.PictureStyles
import app.offlineai.chat.data.LocalModel
import app.offlineai.chat.data.PromptHelp
import app.offlineai.chat.data.recommended
import app.offlineai.chat.engine.ChatOutcome
import app.offlineai.chat.engine.ReplyListener
import app.offlineai.chat.engine.PictureEngine
import app.offlineai.chat.engine.PictureJobs
import java.io.File
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Making pictures on the phone: a prompt, a style and a shape go in; the picture comes together
 * step by step in the big card at the top (each step's rough picture is shown as it is made), then
 * joins the grid of everything made so far. Tapping a picture opens it, to share, save to the
 * phone's photos, make again or delete.
 */
class PicturesActivity : AppCompatActivity(), PictureJobs.Listener {
    private lateinit var app: App
    private lateinit var grid: RecyclerView
    private lateinit var adapter: Grid
    private lateinit var prompt: EditText
    private lateinit var make: ImageView
    private lateinit var helpButton: ImageView
    /** The words before the chat model rewrote them, to put back. */
    private var wordsBefore: String? = null
    private var improving = false
    private lateinit var modelChip: TextView
    private lateinit var styleChip: TextView
    private lateinit var shapeChip: TextView

    // the studio card at the top of the grid
    private lateinit var studio: LinearLayout
    private lateinit var canvas: ImageView
    private lateinit var canvasFrame: FrameLayout
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var setup: LinearLayout

    private val main = Handler(Looper.getMainLooper())
    private var pictures: List<Picture> = emptyList()
    private val jobs get() = app.pictureJobs
    private val making get() = jobs.current != null
    /** The finished picture last shown in the studio card. */
    private var shownResult: Picture? = null
    private lateinit var stopPill: TextView
    private lateinit var stepsChip: TextView
    /** A video's length (only for video models). */
    private lateinit var lengthChip: TextView
    private var lastSeed = 0L
    /** Start from a photo, and the composer's other options. */
    private lateinit var photoChip: TextView
    private lateinit var moreChip: TextView
    /** The photo to start from (its long side at most 1024 px), or null. */
    private var photo: Bitmap? = null
    /** A file being copied in, as shown in the studio card ("Copying … 40%"). */
    private var importing: String? = null
    /** The user's models and LoRAs whose files are being read right now. */
    private val checking = mutableSetOf<String>()
    /** Reading files and pictures off the main thread. */
    private val background = Executors.newSingleThreadExecutor { r -> Thread(r, "pictures-ui").apply { priority = Thread.NORM_PRIORITY - 1 } }

    private val pickModelFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) importFile(uri, lora = false)
    }
    private val pickLoraFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) importFile(uri, lora = true)
    }
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) loadPhoto(uri)
    }
    private val poll = object : Runnable {
        override fun run() {
            refreshSetup()
            showUpscaleProgress()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = App.of(this)
        Palette.apply(this, app.settings)

        val root = FrameLayout(this).apply { setBackgroundColor(Palette.bg) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar0 = topBar("Pictures")
        modelChip = chip("") { pickModel() }.apply {
            // never more than about half the bar, however long the model's name and big the font
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = resources.displayMetrics.widthPixels * 55 / 100
        }
        bar0.addView(modelChip, lp(WRAP, WRAP))
        column.addView(bar0, lp(MATCH, WRAP))

        buildStudio()
        adapter = Grid()
        grid = RecyclerView(this).apply {
            clipToPadding = false
            setPadding(dp(10), 0, dp(10), dp(180))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            // the studio card is one view, kept: never cross-faded into a second copy of itself
            (itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
        }
        val glm = GridLayoutManager(this, 2)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (position == 0) 2 else 1
        }
        grid.layoutManager = glm
        grid.adapter = adapter
        column.addView(grid, lp(MATCH, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
        val composer = buildComposer()
        root.addView(composer, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        // the last pictures scroll clear of the composer however tall it is (two rows of chips
        // with a big font, the keyboard's inset): a fixed 180 dp hid the end of the list there
        composer.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                val want = v.height + dp(12)
                if (grid.paddingBottom != want) grid.setPadding(grid.paddingLeft, grid.paddingTop, grid.paddingRight, want)
            }
        }
        setContentView(root)
        edgeToEdge(root)

        intent.getStringExtra(EXTRA_PROMPT)?.takeIf { it.isNotBlank() }?.let { prompt.setText(it) }
        reload()
        refreshChips()
        refreshSetup()
    }

    override fun onResume() {
        super.onResume()
        main.post(poll)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(poll)
    }

    override fun onStart() {
        super.onStart()
        jobs.addListener(this)
        // in sight: a finished picture shows here instead of in a notification
        jobs.screenVisible = true
        onPicturesChanged()
    }

    override fun onDestroy() {
        super.onDestroy()
        background.shutdown()
    }

    override fun onStop() {
        super.onStop()
        jobs.removeListener(this)
        // out of sight: pictures carry on in the background (with a notification); with none
        // being made, the picture model's memory goes back to the chat model
        jobs.screenVisible = false
    }

    // ------------------------------------------------------------------ the studio card

    private fun buildStudio() {
        studio = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(12))
        }
        canvasFrame = FrameLayout(this).apply {
            background = rounded(Palette.surface1, dp(28).toFloat(), dp(1), Palette.border)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(28).toFloat())
            }
        }
        canvas = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        canvasFrame.addView(canvas, FrameLayout.LayoutParams(MATCH, MATCH))
        val mark = Moon(this) { Palette.borderStrong }
        mark.tag = "orb"
        canvasFrame.addView(mark, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        studio.addView(canvasFrame, LinearLayout.LayoutParams(MATCH, 0).apply { height = squareSide() })

        status = text("", 14f, Palette.text2).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        studio.addView(status, lp(MATCH, WRAP))
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Palette.surface3)
            visibility = View.GONE
        }
        studio.addView(bar, lp(MATCH, dp(4)).apply { setMargins(dp(40), dp(6), dp(40), dp(4)) })
        stopPill = pill("Stop") { jobs.cancelAll() }.apply { visibility = View.GONE }
        studio.addView(stopPill, lp(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8) })

        // shown while no picture model is on the phone yet
        setup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        studio.addView(setup, lp(MATCH, WRAP))
    }

    private fun squareSide(): Int = resources.displayMetrics.widthPixels - dp(28)

    private fun showIdle() {
        val m = currentModel()
        canvas.visibility = if (canvas.drawable != null) View.VISIBLE else View.GONE
        canvasFrame.findViewWithTag<View>("orb")?.visibility = if (canvas.drawable == null) View.VISIBLE else View.GONE
        bar.visibility = View.GONE
        status.text = when {
            m == null -> "Pick a picture model to start. Everything is made here on the phone."
            !ready(m) -> "${m.name} is not downloaded yet."
            pictures.isEmpty() && canvas.drawable == null -> "Describe a picture below. ${m.name} makes it here, offline."
            else -> status.text.takeIf { it.isNotEmpty() && !making } ?: ""
        }
    }

    // ------------------------------------------------------------------ the composer

    private fun buildComposer(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // the page fades into the composer over the 28 dp above the chips and is solid behind the
            // chips and the box, however many rows the chips take (a fade by fraction of the height
            // left the top of the chips over half-faded text)
            val fade = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(androidx.core.graphics.ColorUtils.setAlphaComponent(Palette.bg, 0), Palette.bg),
            )
            background = android.graphics.drawable.LayerDrawable(arrayOf(fade, android.graphics.drawable.ColorDrawable(Palette.bg))).apply {
                setLayerHeight(0, dp(28))
                setLayerGravity(0, Gravity.TOP or Gravity.FILL_HORIZONTAL)
                setLayerInsetTop(1, dp(28))
            }
            setPadding(dp(10), dp(28), dp(10), dp(10))
        }
        val chips = FlowLayout(this).apply { setPadding(dp(4), 0, dp(4), dp(8)) }
        styleChip = chip("") { pickStyle() }
        shapeChip = chip("") { pickShape() }
        stepsChip = chip("") { pickSteps() }
        lengthChip = chip("") { pickLength() }
        photoChip = chip("") { photoSheet() }
        moreChip = chip("") { options() }
        chips.addView(photoChip)
        chips.addView(styleChip)
        chips.addView(shapeChip)
        chips.addView(lengthChip)
        chips.addView(stepsChip)
        chips.addView(moreChip)
        wrap.addView(chips, lp(MATCH, WRAP))

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // like the chat's box: a 56 dp pill with the button's circle 8 dp from its edge all round
            setPadding(dp(20), dp(6), dp(6), dp(6))
            background = rounded(Palette.surface1, dp(28).toFloat(), dp(1), Palette.border)
            // depth from the surface step and its hairline on dark, a soft shadow only on light
            elevation = if (Palette.dark) 0f else dp(2).toFloat()
        }
        prompt = EditText(this).apply {
            hint = "Describe a picture"
            setHintTextColor(Palette.text3)
            setTextColor(Palette.text)
            textSize = 16f * Palette.fontScale
            background = null
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(0, dp(12), dp(8), dp(12))
        }
        box.addView(prompt, lp(0, WRAP, 1f))
        helpButton = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(ContextCompat.getDrawable(this@PicturesActivity, R.drawable.ic_sparkle)?.mutate()?.apply { setTint(Palette.accent) })
            background = ripple(null, dp(20).toFloat())
            contentDescription = "Help with the words"
            setOnClickListener { wordsSheet() }
        }.pressable(0.9f)
        box.addView(helpButton, lp(dp(40), dp(44)).apply { marginEnd = dp(4) })
        make = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            background = android.graphics.drawable.InsetDrawable(rounded(Palette.accent, dp(20).toFloat()), dp(2))
            contentDescription = "Make the picture"
            setOnClickListener { start(null) }
        }.pressable(0.92f)
        box.addView(make, lp(dp(44), dp(44)))
        wrap.addView(box, lp(MATCH, WRAP))
        setMakeIcon()
        return wrap
    }

    private fun setMakeIcon() {
        make.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.ic_send)?.mutate()?.apply { setTint(Palette.onAccent) })
        // while one is being made, another waits its turn
        make.contentDescription = if (making) "Make this one next" else "Make the picture"
    }

    private fun chip(label: String, onClick: () -> Unit): TextView = text(label, 13f, Palette.text, bold = true).apply {
        gravity = Gravity.CENTER
        background = ripple(rounded(Palette.surface2, dp(16).toFloat(), dp(1), Palette.border), dp(16).toFloat())
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { onClick() }
        pressable()
    }

    private fun refreshChips() {
        modelChip.text = (currentModel()?.name ?: "Choose a model") + "  ▾"
        styleChip.text = "Style: " + PictureStyles.byName(app.settings.pictureStyle).name
        val m = currentModel()
        shapeChip.text = SHAPES[app.settings.pictureShape.coerceIn(0, 2)].first
        stepsChip.text = if (m == null) "Steps" else "Steps: ${stepsFor(m)}"
        lengthChip.visibility = if (m?.video == true) View.VISIBLE else View.GONE
        lengthChip.text = "Length: ${lengthName(app.settings.wanFrames)}"
        val mode = m?.photoMode ?: PhotoMode.NONE
        photoChip.visibility = if (mode == PhotoMode.NONE) View.GONE else View.VISIBLE
        photoChip.text = when {
            photo == null -> "+ Photo"
            mode == PhotoMode.REFERENCE -> "Photo: edit"
            else -> "Photo: " + STRENGTHS[app.settings.photoStrength].first
        }
        val lorasOn = if (m != null) MyPictures.activeLoras(m, app.models.dir).size else 0
        moreChip.text = listOfNotNull(
            "More",
            "×${app.settings.pictureCount}".takeIf { app.settings.pictureCount > 1 && m?.video != true },
            "$lorasOn LoRA${if (lorasOn > 1) "s" else ""}".takeIf { lorasOn > 0 },
        ).joinToString(" · ")
        prompt.hint = when {
            m?.video == true -> "Describe a video"
            photo != null && mode == PhotoMode.REFERENCE -> "Say what to change in the photo"
            photo != null && mode == PhotoMode.REDRAW -> "Describe the new picture"
            else -> "Describe a picture"
        }
    }

    // ------------------------------------------------------------------ models

    private fun currentModel(): PictureModel? =
        PictureCatalog.byId(app.settings.pictureModel) ?: PictureCatalog.all.firstOrNull { ready(it) }

    private fun modelFile(m: PictureModel) = jobs.modelFile(m)

    private fun ready(m: PictureModel): Boolean = jobs.ready(m)

    /** What this phone leaves a picture model: Android and the apps behind it keep the rest. */
    private fun memoryBudget(): Long = (app.totalRam * 0.75).toLong()

    /** Memory [m] needs at its own size even when the picture is decoded in tiles, when that is more than the phone can give. */
    private fun tooBigBy(m: PictureModel): Long? =
        m.memoryFor(m.native, m.native, tiled = true, weights = m.loadedBytes(m.sizeBytes)).takeIf { it > memoryBudget() }

    /** A line on how [m] fits this phone's memory; null when it fits with room to spare. */
    private fun memoryNote(m: PictureModel): String? {
        val need = tooBigBy(m)
        return when {
            need != null -> "Too big for this phone: needs about ${ModelStore.formatBytes(need)} of memory, " +
                "it has ${ModelStore.formatBytes(app.totalRam)} in all"
            m.memoryFor(m.native, m.native, weights = m.loadedBytes(m.sizeBytes)) > memoryBudget() -> "Tight on this phone: the picture is decoded in parts, a little slower"
            else -> null
        }
    }

    private fun download(m: PictureModel, sure: Boolean = false) {
        if (app.settings.offlineOnly) {
            toast("Offline only is on (Settings), so downloads are off.")
            return
        }
        // a 5 GB download that Android closes the app over is worse than none: ask first
        val need = tooBigBy(m)
        if (need != null && !sure) {
            AlertDialog.Builder(this)
                .setTitle("${m.name} is too big for this phone")
                .setMessage("While it works it needs about ${ModelStore.formatBytes(need)} of memory, and this phone has " +
                    "${ModelStore.formatBytes(app.totalRam)} in all, part of it kept by Android. It would most likely be " +
                    "closed before the picture is done. A smaller model here makes pictures on this phone.")
                .setPositiveButton("Download anyway") { _, _ -> download(m, sure = true) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val free = app.models.freeBytes()
        val needed = m.sizeBytes + m.parts.filter { !jobs.partFile(it).isFile }.sumOf { it.sizeBytes }
        if (free in 0 until needed + 200_000_000L) {
            toast("Not enough free space: ${m.name} needs ${ModelStore.formatBytes(needed)}.")
            return
        }
        if (!modelFile(m).isFile && !app.models.isDownloading(m.key)) {
            if (m.custom && m.customUrl == null) {
                toast("${m.name}'s file is gone. Remove it and add it again.")
                return
            }
            app.models.download(m.url, m.key, m.name)?.let { toast(it); return }
        }
        fetchHelpers(m)
        app.settings.pictureModel = m.id
        refreshChips()
        refreshSetup()
    }

    /** The decoder and the shared parts [m] needs that are not on the phone yet. */
    private fun fetchHelpers(m: PictureModel) {
        if (app.settings.offlineOnly) return
        val d = m.decoder
        if (d != null && !File(app.models.dir, d.key).isFile && !app.models.isDownloading(d.key)) {
            app.models.download(d.url, d.key, "Picture decoder")
        }
        for (p in m.parts) {
            if (!jobs.partFile(p).isFile && !app.models.isDownloading(p.key)) app.models.download(p.url, p.key, p.label)
        }
    }

    private fun modelState(m: PictureModel): String = when {
        ready(m) -> "${stepsFor(m)} step${if (stepsFor(m) > 1) "s" else ""} · on this phone"
        app.models.isDownloading(m.key) || m.parts.any { app.models.isDownloading(it.key) } ||
            m.decoder?.let { app.models.isDownloading(it.key) } == true -> "Downloading…"
        m.custom && modelFile(m).isFile -> "${ModelStore.formatBytes(m.parts.filter { !jobs.partFile(it).isFile }.sumOf { it.sizeBytes })} of helper files to download"
        else -> "${ModelStore.formatBytes(m.sizeBytes + m.parts.filter { !jobs.partFile(it).isFile }.sumOf { it.sizeBytes })} download"
    }

    private fun pickModel() {
        val sheet = Sheet(this, "Picture or video model", "Each runs here on the phone, offline.")
        val current = currentModel()
        fun add(m: PictureModel) {
            val note = memoryNote(m)?.let { "\n$it" }.orEmpty()
            val icon = if (m.video) R.drawable.ic_video else R.drawable.ic_image
            sheet.item(if (m.video) "${m.name} (video)" else m.name, icon, "${modelState(m)}$note\n${m.blurb}", checked = m.id == current?.id) {
                // (a download sets it once it starts: one that is too big may be called off)
                if (ready(m)) app.settings.pictureModel = m.id else download(m)
                refreshChips()
                refreshSetup()
            }
        }
        // the user's own models first, where they are easy to find, then a way to add more
        val mine = MyPictures.mine
        if (mine.isNotEmpty()) {
            sheet.view(sheetLabel("Your models"), 0)
            for (my in mine) {
                if (my.ready) add(my.toModel())
                else sheet.item(my.name, R.drawable.ic_file, myState(my), danger = my.problem != null) { mySettings(my.id) }
            }
            sheet.item("Settings for your models", R.drawable.ic_settings, "Kind, guidance, size, memory, rename, remove") { manageMine() }
        }
        sheet.item("Add your own model", R.drawable.ic_add,
            "SD 1.5, SDXL, Pony, Illustrious, FLUX.2 klein, Z-Image or Wan2.1 video, from a link (Hugging Face, Civitai) or a file") { addMine() }
        sheet.item("LoRAs", R.drawable.ic_bookmark, loraSummary()) { pickLoras() }
        sheet.view(sheetLabel("Picture models"), 0)
        PictureCatalog.models.forEach { add(it) }
        sheet.view(sheetLabel("Video models"), 0)
        PictureCatalog.videos.forEach { add(it) }
        sheet.divider()
        if (PictureCatalog.all.any { modelFile(it).isFile }) {
            sheet.item("Remove a model", R.drawable.ic_close, "Frees its space") { removeModel() }
        }
        sheet.show()
    }

    /** A small gray heading inside a sheet. */
    private fun sheetLabel(s: String): TextView = text(s.uppercase(), 12f, Palette.text3).apply {
        letterSpacing = 0.04f
        setPadding(dp(24), dp(14), dp(24), dp(4))
    }

    private fun removeModel() {
        val sheet = Sheet(this, "Remove a picture model")
        for (m in PictureCatalog.all.filter { modelFile(it).isFile }) {
            sheet.item(m.name, R.drawable.ic_close, ModelStore.formatBytes(modelFile(m).length()), danger = true) {
                if (m.custom) removeMine(m.id) else {
                    jobs.dropModel(m.id)
                    PictureEngine.unload()
                    modelFile(m).delete()
                    cleanHelpers()
                }
                refreshChips()
                refreshSetup()
            }
        }
        sheet.show()
    }

    /** Decoders and shared parts that no model on the phone uses any more. */
    private fun cleanHelpers() {
        val here = PictureCatalog.all.filter { modelFile(it).isFile }
        for (d in PictureCatalog.Decoder.entries) {
            if (here.none { it.decoder == d }) File(app.models.dir, d.key).delete()
        }
        for (p in PictureCatalog.Part.entries) {
            if (here.none { p in it.parts }) jobs.partFile(p).delete()
        }
    }

    // ------------------------------------------------------------------ the user's own models

    private fun myState(my: MyPictures.Mine): String = when {
        my.problem != null -> my.problem
        my.id in MyPictures.copying -> "Copying to the app…"
        app.models.isDownloading(my.key) -> "Downloading…"
        my.id in checking -> "Reading what kind of model it is…"
        my.kind == null -> "Waiting for its file"
        else -> my.kind.label
    }

    private fun addMine() {
        if (app.settings.offlineOnly) {
            Sheet(this, "Add your own model")
                .item("From a file on this phone", R.drawable.ic_file, "A .safetensors or .gguf file") { pickModelFile.launch(arrayOf("*/*")) }
                .show()
            return
        }
        Sheet(this, "Add your own model",
            "The app reads what kind of model it is and downloads the helper files it needs (text encoder, decoder).")
            .item("From a link", R.drawable.ic_download, "Hugging Face, Civitai or any link to a .safetensors or .gguf file") { askLink(lora = false) }
            .item("From a file on this phone", R.drawable.ic_file, "A .safetensors or .gguf file you downloaded") { pickModelFile.launch(arrayOf("*/*")) }
            .show()
    }

    private fun askLink(lora: Boolean) {
        val field = EditText(this).apply {
            hint = if (lora) "https://civitai.com/models/… or huggingface.co/…" else "https://huggingface.co/…/model.safetensors"
            setTextColor(Palette.text)
            setHintTextColor(Palette.text3)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val nameField = EditText(this).apply {
            hint = "Name (optional)"
            setTextColor(Palette.text)
            setHintTextColor(Palette.text3)
            isSingleLine = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field, lp(MATCH, WRAP))
            addView(nameField, lp(MATCH, WRAP))
        }
        AlertDialog.Builder(this)
            .setTitle(if (lora) "Add a LoRA from a link" else "Add a model from a link")
            .setMessage("Paste the link to the file. On Hugging Face, open the file and copy its link; on Civitai, the model page's link works.")
            .setView(box)
            .setPositiveButton("Download") { _, _ ->
                val url = MyPictures.directLink(field.text.toString())
                if (url == null) {
                    AlertDialog.Builder(this).setTitle("That link won't work")
                        .setMessage("It has to start with https://.").setPositiveButton("OK", null).show()
                    return@setPositiveButton
                }
                val fromUrl = Uri.parse(url).lastPathSegment.orEmpty()
                val fileName = when {
                    url.contains("civitai.com/api/download/models/") -> "civitai-${fromUrl}.safetensors"
                    fromUrl.isBlank() -> "model.safetensors"
                    else -> fromUrl
                }
                val name = nameField.text.toString().trim().ifEmpty { MyPictures.niceName(fileName) }
                val (id, key) = MyPictures.newKey(if (lora) "loras" else "custom", fileName, app.models.dir)
                val error = app.models.download(url, key, name)
                if (error != null) {
                    toast(error)
                    return@setPositiveButton
                }
                if (lora) MyPictures.putLora(MyPictures.Lora(id, name, key, url))
                else MyPictures.put(MyPictures.Mine(id, name, key, url))
                toast("Downloading $name. The app reads what it is once it is here.")
                refreshSetup()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Copies a picked model or LoRA file into the app; it is read once it is in place. */
    private fun importFile(uri: Uri, lora: Boolean) {
        if (importing != null) {
            toast("Wait for the file being copied to finish.")
            return
        }
        val (picked, size) = app.models.nameAndSize(uri)
        val fileName = picked ?: if (lora) "lora.safetensors" else "model.safetensors"
        val name = MyPictures.niceName(fileName)
        val (id, key) = MyPictures.newKey(if (lora) "loras" else "custom", fileName, app.models.dir)
        if (lora) MyPictures.putLora(MyPictures.Lora(id, name, key, null)) else MyPictures.put(MyPictures.Mine(id, name, key, null))
        MyPictures.copying += id
        importing = "Copying $name… 0%"
        refreshSetup()
        app.models.importAs(uri, key, size, { done, total ->
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            importing = "Copying $name… $pct%"
            if (!isDestroyed) refreshSetup()
        }) { error ->
            MyPictures.copying -= id
            importing = null
            if (error != null) {
                if (lora) MyPictures.removeLora(id) else MyPictures.remove(id)
            }
            if (isDestroyed) return@importAs
            if (error != null) {
                AlertDialog.Builder(this).setTitle("Could not add it").setMessage(error).setPositiveButton("OK", null).show()
            }
            refreshSetup()
        }
    }

    /**
     * The user's models and LoRAs whose files have arrived but not been read yet: what kind each
     * is, read off the main thread; then its settings, and its helper files downloaded.
     */
    private fun checkMine() {
        val dir = app.models.dir
        for (my in MyPictures.mine) {
            if (my.kind != null || my.problem != null || my.id in checking || my.id in MyPictures.copying) continue
            val f = File(dir, my.key)
            if (!f.isFile) {
                if (!app.models.isDownloading(my.key)) {
                    val why = app.models.failures.remove(my.key) ?: "The file did not arrive. Remove it and add it again."
                    MyPictures.put(my.copy(problem = why))
                }
                continue
            }
            checking += my.id
            background.execute {
                val found = runCatching { MyPictures.detect(f) }.getOrElse { MyPictures.Found(problem = "The file could not be read.") }
                val len = f.length()
                main.post {
                    checking -= my.id
                    val now = MyPictures.byId(my.id) ?: return@post
                    found(now, found, len)
                }
            }
        }
        for (l in MyPictures.loras) {
            if (l.sizeBytes > 0 || l.problem != null || l.id in checking || l.id in MyPictures.copying) continue
            val f = File(dir, l.key)
            if (!f.isFile) {
                if (!app.models.isDownloading(l.key)) {
                    val why = app.models.failures.remove(l.key) ?: "The file did not arrive. Remove it and add it again."
                    MyPictures.putLora(l.copy(problem = why))
                }
                continue
            }
            checking += l.id
            background.execute {
                val found = runCatching { MyPictures.detect(f) }.getOrElse { MyPictures.Found(problem = "The file could not be read.") }
                val len = f.length()
                main.post {
                    checking -= l.id
                    val now = MyPictures.loraById(l.id) ?: return@post
                    MyPictures.putLora(
                        if (found.lora) now.copy(sizeBytes = len, kind = found.loraKind, on = true)
                        else now.copy(sizeBytes = len, problem = "This is not a LoRA" + (if (found.kind != null) " but a whole model: add it with Add your own model." else "."))
                    )
                    if (found.lora && !isDestroyed) toast("${now.name} is ready and switched on.")
                    if (!isDestroyed) refreshChips()
                }
            }
        }
    }

    /** What reading a model's file found: its kind and settings, or why it cannot be used. */
    private fun found(my: MyPictures.Mine, f: MyPictures.Found, len: Long) {
        if (f.lora) {
            MyPictures.remove(my.id)
            MyPictures.putLora(MyPictures.Lora("lora-" + my.id, my.name, my.key, my.url, sizeBytes = len, kind = f.loraKind, on = true))
            if (!isDestroyed) toast("${my.name} is a LoRA, not a whole model: it is now with your LoRAs, switched on.")
            return
        }
        val kind = f.kind
        if (kind == null) {
            MyPictures.put(my.copy(problem = f.problem, sizeBytes = len))
            if (!isDestroyed) refreshSetup()
            return
        }
        val done = MyPictures.defaults(my.copy(sizeBytes = len), kind, f)
        MyPictures.put(done)
        val pm = done.toModel()
        fetchHelpers(pm)
        app.settings.pictureModel = pm.id
        if (!isDestroyed) {
            toast("${done.name}: ${kind.label}." + if (ready(pm)) " Ready to use." else " Downloading the helper files it needs.")
            refreshChips()
            refreshSetup()
        }
    }

    private fun manageMine() {
        val sheet = Sheet(this, "Your models")
        for (my in MyPictures.mine) sheet.item(my.name, if (my.kind?.video == true) R.drawable.ic_video else R.drawable.ic_image, myState(my)) { mySettings(my.id) }
        sheet.item("Add your own model", R.drawable.ic_add) { addMine() }
        sheet.show()
    }

    /** One of the user's models: what it is and how it makes pictures, all changeable. */
    private fun mySettings(id: String) {
        val my = MyPictures.byId(id) ?: return
        val sheet = Sheet(this, my.name, listOfNotNull(
            my.kind?.label,
            ModelStore.formatBytes(my.sizeBytes).takeIf { my.sizeBytes > 0 },
            if (my.url != null) "from a link" else "from a file",
        ).joinToString(" · "))
        my.problem?.let { sheet.view(text(it, 14f, Palette.danger).apply { setPadding(0, 0, 0, dp(8)) }) }
        val k = my.kind
        val canPickKind = File(app.models.dir, my.key).isFile && my.id !in checking
        if (canPickKind) {
            sheet.item("What kind of model it is", R.drawable.ic_chip, k?.label ?: "Not known: pick one to try it") { pickKind(id) }
        }
        if (my.ready && k != null) {
            val pm = my.toModel()
            sheet.item("Steps", R.drawable.ic_refresh, "${stepsFor(pm)} (it starts at ${my.steps})") {
                app.settings.pictureModel = id
                refreshChips()
                pickSteps()
            }
            sheet.item("Guidance", R.drawable.ic_think, "%.1f · how closely it follows your words; 1 for fast models".format(my.cfg)) {
                choose("Guidance", listOf(1f, 1.5f, 2f, 3f, 4f, 5f, 5.5f, 6f, 7f, 8f).map { "%.1f".format(it) to null }, -1) { i ->
                    val v = listOf(1f, 1.5f, 2f, 3f, 4f, 5f, 5.5f, 6f, 7f, 8f)[i]
                    MyPictures.byId(id)?.let { MyPictures.put(it.copy(cfg = v)) }
                    mySettings(id)
                }
            }
            sheet.item("Sampler", R.drawable.ic_more, my.sampler + (my.scheduler.takeIf { it.isNotEmpty() }?.let { ", $it" } ?: "")) {
                val opts = listOf("euler_a" to "", "euler" to "", "dpm++2m" to "karras", "dpm++2m" to "", "lcm" to "", "euler_a" to "karras")
                choose("Sampler", opts.map { (a, b) -> (if (b.isEmpty()) a else "$a, $b") to null }, -1) { i ->
                    MyPictures.byId(id)?.let { MyPictures.put(it.copy(sampler = opts[i].first, scheduler = opts[i].second)) }
                    mySettings(id)
                }
            }
            if (!k.video) {
                sheet.item("Picture size", R.drawable.ic_image, "${my.native} × ${my.native} for a square") {
                    val sizes = listOf(512, 640, 768, 896, 1024)
                    choose("Picture size", sizes.map { "$it × $it" to (if (it > 768) "Slow, needs much more memory" else null) }, sizes.indexOf(my.native)) { i ->
                        MyPictures.byId(id)?.let { MyPictures.put(it.copy(native = sizes[i])) }
                        mySettings(id)
                    }
                }
            }
            if (k == MyPictures.Kind.SD1 || k == MyPictures.Kind.SD2 || k == MyPictures.Kind.SDXL) {
                sheet.item("Tiny decoder", R.drawable.ic_chip, when {
                    my.needsDecoder -> "On: the file has no decoder of its own"
                    my.fast -> "On: faster, nearly the same to the eye"
                    else -> "Off: the model's own decoder, slower"
                }, enabled = !my.needsDecoder) {
                    MyPictures.byId(id)?.let { MyPictures.put(it.copy(fast = !it.fast)) }
                    MyPictures.byId(id)?.let { fetchHelpers(it.toModel()) }
                    mySettings(id)
                }
                sheet.item("Skip the last CLIP layer", R.drawable.ic_think,
                    if (my.clipSkip >= 2) "On (what Pony, Illustrious and anime models want)" else "Off") {
                    MyPictures.byId(id)?.let { MyPictures.put(it.copy(clipSkip = if (it.clipSkip >= 2) 0 else 2)) }
                    mySettings(id)
                }
            }
            sheet.item("Make it smaller as it loads", R.drawable.ic_download, when (my.wtype) {
                "" -> "Off: the weights as they are in the file"
                "q8_0" -> "8-bit: about half the memory of 16-bit, the same to the eye"
                "q4_0" -> "4-bit: about a quarter, a little softer"
                else -> my.wtype
            }) {
                val opts = listOf("" to "As in the file", "q8_0" to "8-bit", "q5_0" to "5-bit", "q4_0" to "4-bit")
                choose("Make it smaller as it loads", opts.map { it.second to null }, opts.indexOfFirst { it.first == my.wtype }) { i ->
                    MyPictures.byId(id)?.let { MyPictures.put(it.copy(wtype = opts[i].first)) }
                    PictureEngine.unload()
                    mySettings(id)
                }
            }
            sheet.item("Words it keeps out", R.drawable.ic_close, my.negative.ifEmpty { "None" }) {
                askText("Words it keeps out", "Things to keep out of every picture this model makes (only used when guidance is above 1).", my.negative) { v ->
                    MyPictures.byId(id)?.let { MyPictures.put(it.copy(negative = v)) }
                    mySettings(id)
                }
            }
        }
        sheet.item("Rename", R.drawable.ic_bookmark) {
            askText("Rename", null, my.name) { v ->
                if (v.isNotBlank()) MyPictures.byId(id)?.let { MyPictures.put(it.copy(name = v.take(48))) }
                refreshChips()
                mySettings(id)
            }
        }
        sheet.item("Remove", R.drawable.ic_close, "Deletes its file (${ModelStore.formatBytes(File(app.models.dir, my.key).length())})", danger = true) {
            removeMine(id)
        }
        sheet.show()
    }

    private fun pickKind(id: String) {
        val kinds = MyPictures.Kind.entries
        val my = MyPictures.byId(id) ?: return
        choose("What kind of model is it?", kinds.map { it.label to null }, kinds.indexOf(my.kind)) { i ->
            val now = MyPictures.byId(id) ?: return@choose
            val f = MyPictures.Found(kind = kinds[i], srcBits = now.srcBits, needsDecoder = now.needsDecoder,
                gguf = File(app.models.dir, now.key).let { ModelStore.checkGguf(it, null) == null })
            val done = MyPictures.defaults(now.copy(problem = null), kinds[i], f)
            MyPictures.put(done)
            fetchHelpers(done.toModel())
            app.settings.pictureModel = id
            refreshChips()
            refreshSetup()
            mySettings(id)
        }
    }

    private fun removeMine(id: String) {
        val my = MyPictures.byId(id) ?: return
        jobs.dropModel(id)
        PictureEngine.unload()
        if (app.models.isDownloading(my.key)) app.models.cancel(my.key)
        File(app.models.dir, my.key).delete()
        File(app.models.dir, "${my.key}.part").delete()
        MyPictures.remove(id)
        if (app.settings.pictureModel == id) app.settings.pictureModel = ""
        cleanHelpers()
        refreshChips()
        refreshSetup()
    }

    // ------------------------------------------------------------------ LoRAs

    private fun loraSummary(): String {
        val all = MyPictures.loras
        val on = all.count { it.on && it.problem == null }
        return when {
            all.isEmpty() -> "Add-ons that teach a model a style, a face or a thing"
            else -> "${all.size} added, $on on"
        }
    }

    private fun pickLoras() {
        val sheet = Sheet(this, "LoRAs", "Small add-ons that teach a model a style, a face or a thing. Each one works with the kind of model it was made for.")
        for (l in MyPictures.loras) {
            val f = File(app.models.dir, l.key)
            val state = when {
                l.problem != null -> l.problem
                l.id in MyPictures.copying -> "Copying to the app…"
                app.models.isDownloading(l.key) -> "Downloading…"
                !f.isFile -> "Waiting for its file"
                else -> (if (l.on) "On" else "Off") + " · strength %.2f".format(l.weight) + (l.kind?.let { " · for ${it.label}" } ?: "")
            }
            sheet.item(l.name, R.drawable.ic_bookmark, state, checked = l.on && l.problem == null) { loraSettings(l.id) }
        }
        if (!app.settings.offlineOnly) sheet.item("Add a LoRA from a link", R.drawable.ic_download, "Civitai or Hugging Face") { askLink(lora = true) }
        sheet.item("Add a LoRA from a file", R.drawable.ic_file, "A .safetensors file") { pickLoraFile.launch(arrayOf("*/*")) }
        sheet.show()
    }

    private fun loraSettings(id: String) {
        val l = MyPictures.loraById(id) ?: return
        val sheet = Sheet(this, l.name, l.kind?.let { "For ${it.label}" } ?: "For a model of the kind it was made for")
        l.problem?.let { sheet.view(text(it, 14f, Palette.danger).apply { setPadding(0, 0, 0, dp(8)) }) }
        if (l.problem == null) {
            sheet.item(if (l.on) "Switch off" else "Switch on", R.drawable.ic_bookmark, if (l.on) "Used in every picture now" else "Not used now") {
                MyPictures.loraById(id)?.let { MyPictures.putLora(it.copy(on = !it.on)) }
                refreshChips()
                pickLoras()
            }
            sheet.item("Strength", R.drawable.ic_think, "%.2f".format(l.weight)) {
                val ws = listOf(0.25f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1f, 1.2f, 1.5f)
                choose("Strength", ws.map { "%.2f".format(it) to (if (it == 1f) "As it was made" else null) }, ws.indexOf(l.weight)) { i ->
                    MyPictures.loraById(id)?.let { MyPictures.putLora(it.copy(weight = ws[i])) }
                    loraSettings(id)
                }
            }
        }
        sheet.item("Remove", R.drawable.ic_close, danger = true) {
            if (app.models.isDownloading(l.key)) app.models.cancel(l.key)
            File(app.models.dir, l.key).delete()
            MyPictures.removeLora(id)
            refreshChips()
            pickLoras()
        }
        sheet.show()
    }

    // ------------------------------------------------------------------ small pickers

    /** A list to pick one from; [onPick] gets its index. */
    private fun choose(title: String, options: List<Pair<String, String?>>, selected: Int, onPick: (Int) -> Unit) {
        val sheet = Sheet(this, title)
        options.forEachIndexed { i, (label, detail) -> sheet.item(label, detail = detail, checked = i == selected) { onPick(i) } }
        sheet.show()
    }

    private fun askText(title: String, message: String?, initial: String, onOk: (String) -> Unit) {
        val field = EditText(this).apply {
            setText(initial)
            setTextColor(Palette.text)
            setHintTextColor(Palette.text3)
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field, lp(MATCH, WRAP))
        }
        AlertDialog.Builder(this).setTitle(title).apply { if (message != null) setMessage(message) }
            .setView(box)
            .setPositiveButton("OK") { _, _ -> onOk(field.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ starting from a photo

    private fun photoSheet() {
        val m = currentModel() ?: run { pickModel(); return }
        if (photo == null) {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            return
        }
        val preview = ImageView(this).apply {
            setImageBitmap(photo)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(Palette.surface2, dp(16).toFloat())
            clipToOutline = true
            maxHeight = dp(220)
        }
        val sheet = Sheet(this, "Start from a photo",
            if (m.photoMode == PhotoMode.REFERENCE) "${m.name} looks at the photo and changes what your words ask: \"make it night\", \"add a hat\", \"as a watercolour\"."
            else "${m.name} redraws the photo with your words. The more it changes, the less of the photo is left.")
        sheet.view(preview)
        if (m.photoMode == PhotoMode.REDRAW) {
            STRENGTHS.forEachIndexed { i, (name, detail) ->
                sheet.item("Change it: $name", detail = detail, checked = i == app.settings.photoStrength) {
                    app.settings.photoStrength = i
                    refreshChips()
                }
            }
        }
        sheet.item("Pick another photo", R.drawable.ic_image) {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        sheet.item("Start from words alone", R.drawable.ic_close) {
            photo = null
            refreshChips()
        }
        sheet.show()
    }

    private fun loadPhoto(uri: Uri) {
        background.execute {
            val b = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val scale = minOf(1f, 1024f / maxOf(w, h))
                    decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()?.let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it }
            main.post {
                if (isDestroyed) return@post
                if (b == null) toast("That photo could not be opened.")
                else {
                    photo = b
                    // the shape nearest the photo's
                    val r = b.width.toFloat() / b.height
                    app.settings.pictureShape = when {
                        r < 0.85f -> 1
                        r > 1.18f -> 2
                        else -> 0
                    }
                    refreshChips()
                    toast(if (currentModel()?.photoMode == PhotoMode.REFERENCE) "Now say what to change." else "Now describe the new picture.")
                }
            }
        }
    }

    private fun shrink(b: Bitmap, side: Int): Bitmap {
        val k = side.toFloat() / maxOf(b.width, b.height)
        return Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
    }

    // ------------------------------------------------------------------ making a picture bigger

    private fun upscale(p: Picture) {
        val model = File(app.models.dir, PictureCatalog.UPSCALER_KEY)
        if (!model.isFile) {
            if (app.settings.offlineOnly) {
                toast("Making pictures bigger needs a one-time download, and the app is set to stay offline.")
                return
            }
            if (!app.models.isDownloading(PictureCatalog.UPSCALER_KEY)) {
                app.models.download(PictureCatalog.UPSCALER_URL, PictureCatalog.UPSCALER_KEY, "Real-ESRGAN")?.let { toast(it); return }
            }
            toast("Downloading the helper first. It makes the picture bigger once it is here.")
            waitForUpscaler(p, 0)
            refreshSetup()
            return
        }
        if (upscaling) {
            toast("One picture is already being made bigger.")
            return
        }
        if (jobs.current != null || PictureEngine.busy) {
            toast("Wait for the picture being made to finish.")
            return
        }
        val src = BitmapFactory.decodeFile(p.file.path) ?: run { toast("It could not be opened."); return }
        upscaling = true
        upscaleStarted = System.currentTimeMillis()
        status.text = "Making it 4 times bigger…"
        val store = app.pictures
        val appContext = applicationContext
        PictureEngine.upscale(model, src, app.threadsNow(), app.cacheDir) { big, error ->
            upscaling = false
            // kept even when this screen was closed meanwhile: it can take many minutes
            val ms = System.currentTimeMillis() - upscaleStarted
            if (big != null) store.save(big, p.prompt, p.style, p.model + " · 4×", p.seed, ms, p.steps)
            if (isDestroyed) {
                android.widget.Toast.makeText(appContext, if (big == null) "The picture could not be made bigger." else
                    "The picture made 4 times bigger is in Pictures.", android.widget.Toast.LENGTH_LONG).show()
                return@upscale
            }
            if (big == null) {
                status.text = ""
                AlertDialog.Builder(this).setTitle("It could not be made bigger").setMessage(error).setPositiveButton("OK", null).show()
                return@upscale
            }
            status.text = "Made 4 times bigger: ${big.width} × ${big.height} in ${minutesText(ms / 1000)}"
            onPicturesChanged()
        }
    }

    /** While a picture is being made bigger: how far, in the status line (called every second). */
    private fun showUpscaleProgress() {
        if (!upscaling) return
        val (done, total) = PictureEngine.upscaleProgress()
        val gone = (System.currentTimeMillis() - upscaleStarted) / 1000
        status.text = if (total <= 0 || done <= 0) "Making it 4 times bigger…" else {
            val left = gone * (total - done) / done
            "Making it 4 times bigger: part $done of $total, about ${minutesText(left)} left"
        }
    }

    private fun minutesText(seconds: Long): String = when {
        seconds < 90 -> "${maxOf(1L, seconds)} s"
        else -> "${(seconds + 30) / 60} minutes"
    }

    /** Starts [upscale] once the helper has downloaded (checks every 2 s for up to 10 minutes). */
    private fun waitForUpscaler(p: Picture, tries: Int) {
        main.postDelayed({
            if (isDestroyed) return@postDelayed
            when {
                File(app.models.dir, PictureCatalog.UPSCALER_KEY).isFile -> upscale(p)
                app.models.isDownloading(PictureCatalog.UPSCALER_KEY) && tries < 300 -> waitForUpscaler(p, tries + 1)
                else -> app.models.failures.remove(PictureCatalog.UPSCALER_KEY)?.let { toast(it) }
            }
        }, 2000)
    }

    // ------------------------------------------------------------------ more options

    private fun options() {
        val m = currentModel()
        val sheet = Sheet(this, "More")
        if (m?.video != true) {
            sheet.item("How many at a time", R.drawable.ic_image,
                "${app.settings.pictureCount} · each with its own seed, one after another") {
                choose("How many at a time", (1..4).map { "$it" to (if (it == 1) null else "About $it times as long") }, app.settings.pictureCount - 1) { i ->
                    app.settings.pictureCount = i + 1
                    refreshChips()
                }
            }
        }
        if (m != null && !m.custom) {
            val now = app.settings.pictureCfg(m.id)
            sheet.item("Guidance", R.drawable.ic_think,
                (now?.let { "%.1f".format(it) } ?: "%.1f (its own)".format(m.cfg)) + " · above 1 follows your words more closely and takes twice as long") {
                val vs = listOf(m.cfg) + listOf(1f, 1.5f, 2f, 3f, 4f, 5f, 6f, 7f).filter { it != m.cfg }
                choose("Guidance for ${m.name}", vs.mapIndexed { i, v -> "%.1f".format(v) to (if (i == 0) "What it was made for" else null) },
                    if (now == null) 0 else vs.indexOf(now)) { i ->
                    app.settings.setPictureCfg(m.id, if (i == 0) null else vs[i])
                    refreshChips()
                }
            }
        }
        sheet.item("Words to keep out", R.drawable.ic_close, app.settings.pictureAvoid.ifEmpty { "None · used when guidance is above 1" }) {
            askText("Words to keep out", "Kept out of every picture, for models with guidance above 1. For example: text, blurry, extra fingers.",
                app.settings.pictureAvoid) { app.settings.pictureAvoid = it }
        }
        sheet.item("Skip similar steps", R.drawable.ic_refresh,
            (if (app.settings.pictureSkipSteps) "On" else "Off") + " · with 10 steps or more, faster; a little less fine detail",
            checked = app.settings.pictureSkipSteps) {
            app.settings.pictureSkipSteps = !app.settings.pictureSkipSteps
            options()
        }
        sheet.item("LoRAs", R.drawable.ic_bookmark, loraSummary()) { pickLoras() }
        sheet.item("Add your own model", R.drawable.ic_add, "From a link or a file") { addMine() }
        sheet.show()
    }

    /** The cards to download a model, while there is none; download progress while it comes. */
    private fun refreshSetup() {
        val downloads = runCatching { app.models.poll() }.getOrDefault(emptyList())
        setup.removeAllViews()
        val m = currentModel()
        val active = downloads.filter { it.fileName.startsWith("pictures/") }
        importing?.let {
            setup.addView(text(it, 13f, Palette.text2).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(2), dp(16), dp(2))
            })
        }
        for (d in active) {
            val name = PictureCatalog.all.firstOrNull { it.key == d.fileName }?.name
                ?: MyPictures.mine.firstOrNull { it.key == d.fileName }?.name
                ?: MyPictures.loras.firstOrNull { it.key == d.fileName }?.let { "LoRA ${it.name}" }
                ?: "the helper that makes pictures bigger".takeIf { d.fileName == PictureCatalog.UPSCALER_KEY }
                ?: PictureCatalog.Part.entries.firstOrNull { it.key == d.fileName }?.label ?: "Picture decoder"
            val pct = if (d.total > 0) (d.done * 100 / d.total).toInt() else 0
            setup.addView(text("Downloading $name… $pct% (${ModelStore.formatBytes(d.done)} of ${ModelStore.formatBytes(d.total)})",
                13f, Palette.text2).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(2), dp(16), dp(2))
            })
        }
        checkMine()
        // (the user's own files show their failure in their own entry)
        app.models.failures.entries.filter { it.key.startsWith("pictures/") && !it.key.startsWith("pictures/custom/") && !it.key.startsWith("pictures/loras/") }.forEach { (k, why) ->
            setup.addView(text("${k.substringAfter('/')}: $why", 13f, Palette.danger).apply { gravity = Gravity.CENTER })
        }
        if ((m == null || !ready(m)) && active.isEmpty()) {
            setup.addView(sectionTitle("Picture models"))
            for (pm in PictureCatalog.models) setup.addView(modelCard(pm))
            setup.addView(sectionTitle("Video models"))
            for (pm in PictureCatalog.videos) setup.addView(modelCard(pm))
        }
        if (!making) showIdle()
        refreshChips()
    }

    private fun modelCard(m: PictureModel): View = card().apply {
        val head = LinearLayout(this@PicturesActivity).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(text(m.name, 17f, bold = true), lp(0, WRAP, 1f))
        head.addView(text(ModelStore.formatBytes(m.totalBytes), 13f, Palette.text3))
        addView(head)
        addView(text(m.maker, 13f, Palette.accent).apply { setPadding(0, dp(2), 0, dp(6)) })
        addView(text(m.blurb, 14f, Palette.text2))
        memoryNote(m)?.let { addView(text(it, 13f, Palette.caution).apply { setPadding(0, dp(6), 0, 0) }) }
        addView(text("License: ${m.license}", 12f, Palette.text3).apply { setPadding(0, dp(6), 0, dp(10)) })
        addView(pill(if (ready(m)) "Use" else "Download", primary = true) {
            if (!ready(m)) download(m) else { app.settings.pictureModel = m.id; refreshChips(); refreshSetup() }
        }, lp(WRAP, WRAP))
    }

    // ------------------------------------------------------------------ styles and shapes

    private fun pickStyle() {
        val sheet = Sheet(this, "Style")
        val now = PictureStyles.byName(app.settings.pictureStyle)
        for (st in PictureStyles.all) {
            sheet.item(st.name, detail = st.suffix.removePrefix(", ").ifEmpty { "Just your words" }, checked = st == now) {
                app.settings.pictureStyle = st.name
                refreshChips()
            }
        }
        sheet.show()
    }

    private fun pickShape() {
        val sheet = Sheet(this, "Shape")
        val m = currentModel()
        SHAPES.forEachIndexed { i, (name, _) ->
            val size = if (m != null) sizeFor(m, i) else SHAPES[i].second
            sheet.item(name, detail = "${size.first} × ${size.second}", checked = i == app.settings.pictureShape) {
                app.settings.pictureShape = i
                refreshChips()
            }
        }
        sheet.show()
    }

    /** Steps for [m]: what was picked for it, or the steps it was made for. */
    private fun stepsFor(m: PictureModel): Int = app.settings.pictureSteps(m.id, m.steps).coerceIn(1, PictureCatalog.MAX_STEPS)

    /** The picture's size for [shape], around the model's own size, sides in steps of 64. */
    private fun sizeFor(m: PictureModel, shape: Int): Pair<Int, Int> {
        // Wan: small enough for a phone, sides in steps of 16 (what its encoder and decoder need)
        if (m.video) return when (shape.coerceIn(0, 2)) {
            1 -> 272 to 480
            2 -> 480 to 272
            else -> 368 to 368
        }
        val n = m.native
        val long = (n * 5 / 4 + 32) / 64 * 64
        val short = (n * n / long + 32) / 64 * 64
        return when (shape.coerceIn(0, 2)) {
            1 -> short to long
            2 -> long to short
            else -> n to n
        }
    }

    private fun lengthName(frames: Int): String = when {
        frames <= 17 -> "1 s"
        frames <= 33 -> "2 s"
        else -> "3 s"
    }

    private fun pickLength() {
        val sheet = Sheet(this, "Video length", "16 frames a second. Each second adds about as much time again.")
        for ((frames, detail) in listOf(17 to "Quickest", 33 to "About twice as long to make", 49 to "About three times as long")) {
            sheet.item(lengthName(frames), detail = "$frames frames · $detail", checked = app.settings.wanFrames == frames) {
                app.settings.wanFrames = frames
                refreshChips()
            }
        }
        sheet.show()
    }

    private fun pickSteps() {
        val m = currentModel() ?: run { pickModel(); return }
        var n = stepsFor(m)
        val label = text("", 28f, bold = true).apply { gravity = Gravity.CENTER }
        val hint = text("", 13f, Palette.text2).apply { gravity = Gravity.CENTER }
        fun show() {
            label.text = "$n step${if (n == 1) "" else "s"}"
            hint.text = when {
                n == m.steps -> "What ${m.name} was made for."
                n < m.steps -> "Faster, rougher. ${m.name} was made for ${m.steps}."
                else -> "Slower, often more detail (about ${n * 100 / m.steps - 100}% longer). ${m.name} was made for ${m.steps}."
            }
        }
        val bar = android.widget.SeekBar(this).apply {
            max = PictureCatalog.MAX_STEPS - 1
            progress = n - 1
            progressTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) {
                    n = v + 1
                    show()
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        show()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label, lp(MATCH, WRAP))
        box.addView(bar, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, dp(8)) })
        box.addView(hint, lp(MATCH, WRAP))
        Sheet(this, "Steps", "How many times ${m.name} goes over the picture: 1 to ${PictureCatalog.MAX_STEPS}.")
            .view(box)
            .button("Done") {
                app.settings.setPictureSteps(m.id, n)
                refreshChips()
            }
            .button("Back to ${m.steps}", primary = false) {
                app.settings.setPictureSteps(m.id, m.steps)
                refreshChips()
            }
            .show()
    }

    // ------------------------------------------------------------------ making a picture

    private fun start(seed: Long?) {
        val words = prompt.text.toString().trim()
        app.nativeError?.let {
            toast(it)
            return
        }
        if (words.isEmpty()) {
            toast(if (currentModel()?.video == true) "Describe the video first." else "Describe the picture first.")
            return
        }
        val m = currentModel()
        if (m == null || !ready(m)) {
            toast(if (m == null) "Pick a picture model first." else "${m.name} is still downloading.")
            pickModel()
            return
        }
        val style = PictureStyles.byName(app.settings.pictureStyle)
        val (w, h) = sizeFor(m, app.settings.pictureShape)
        val s = seed ?: Random.nextLong(1, Int.MAX_VALUE.toLong())
        lastSeed = s
        val queued = making
        val count = if (m.video) 1 else app.settings.pictureCount.coerceIn(1, 4)
        val usePhoto = photo.takeIf { m.photoMode != PhotoMode.NONE }
        val strength = STRENGTH_VALUES[app.settings.photoStrength.coerceIn(0, 2)]
        val cfg = if (m.custom) null else app.settings.pictureCfg(m.id)
        for (i in 0 until count) {
            if (jobs.add(words, style.name, m, w, h, stepsFor(m), s + i, app.settings.wanFrames,
                    photo = usePhoto, strength = strength, cfg = cfg, avoid = app.settings.pictureAvoid) == null) {
                toast("Not making that: nothing sexual with children.")
                return
            }
        }
        hideKeyboard()
        grid.smoothScrollToPosition(0)
        if (queued) toast("Next up: it starts when the one being made is done.")
        onPicturesChanged()
    }

    /** Shows what the queue is doing: the picture coming together, or the last one finished. */
    override fun onPicturesChanged() {
        if (isDestroyed) return
        val j = jobs.current
        setMakeIcon()
        if (j != null) {
            val h = squareSide() * j.height / j.width
            val lpc = canvasFrame.layoutParams as LinearLayout.LayoutParams
            if (lpc.height != h) {
                lpc.height = h
                canvasFrame.layoutParams = lpc
            }
            canvasFrame.setOnClickListener(null)
            val pv = jobs.preview
            if (pv != null) {
                val first = canvas.visibility != View.VISIBLE || shownResult != null
                canvas.setImageBitmap(pv)
                canvas.visibility = View.VISIBLE
                canvasFrame.findViewWithTag<View>("orb")?.visibility = View.GONE
                if (first) Motion.enter(canvas, 0, 1.03f)
            } else {
                canvas.setImageDrawable(null)
                canvas.visibility = View.GONE
                canvasFrame.findViewWithTag<View>("orb")?.visibility = View.VISIBLE
            }
            shownResult = null
            val st = jobs.stage
            val waiting = if (jobs.waiting > 0) " · ${jobs.waiting} more waiting" else ""
            bar.visibility = View.VISIBLE
            if (st.contains("sampl") && jobs.total > 0) {
                bar.isIndeterminate = false
                bar.max = 1000
                bar.setProgress((jobs.done * 1000 / jobs.total).toInt(), true)
                val verb = if (j.model.video) "Filming ${j.frames} frames" else "Painting"
                status.text = "$verb · step ${jobs.done.coerceAtMost(jobs.total)} of ${jobs.total}$waiting"
            } else {
                bar.isIndeterminate = true
                status.text = when {
                    st.contains("decod") -> if (j.model.video) "Finishing the frames…" else "Finishing the picture…"
                    st.contains("cond") -> "Reading your words…"
                    st.isEmpty() && !PictureEngine.loadedKey.startsWith(modelFile(j.model).path) -> "Loading ${j.model.name}…"
                    else -> "Getting ready…"
                } + waiting
            }
            stopPill.visibility = View.VISIBLE
            stopPill.text = if (jobs.waiting > 0) "Stop all" else "Stop"
            return
        }
        stopPill.visibility = View.GONE
        bar.visibility = View.GONE
        val last = jobs.lastPicture
        val failed = jobs.lastError != null || jobs.lastStopped
        if (!failed && last != null && last.file.isFile) {
            if (last !== shownResult) {
                shownResult = last
                canvas.setImageBitmap(BitmapFactory.decodeFile(last.file.path))
                canvas.visibility = View.VISIBLE
                canvasFrame.findViewWithTag<View>("orb")?.visibility = View.GONE
                Motion.pop(canvasFrame, 0.97f)
                status.text = "${last.model} · ${"%.1f".format(jobs.lastMillis / 1000.0)} s · ${last.steps} steps · seed ${last.seed}"
                canvasFrame.setOnClickListener { if (last.file.isFile) open(last) }
                reload()
            }
        } else if (shownResult == null) {
            // stopped, failed, or nothing made yet: no half-made picture or old step count left behind
            canvas.setImageDrawable(null)
            canvasFrame.setOnClickListener(null)
            status.text = ""
            showIdle()
            jobs.lastError?.let { status.text = it }
            if (jobs.lastError == null && jobs.lastStopped) status.text = "Stopped."
        }
    }

    private fun reload() {
        pictures = app.pictures.all()
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------------ one picture

    /** The picture full screen, with the other pictures (not videos) a swipe away. */
    var viewer: PhotoViewer? = null
        private set

    internal fun viewFull(p: Picture) {
        val stills = (if (pictures.any { it.id == p.id }) pictures else app.pictures.all()).filter { it.video == null }
        val at = stills.indexOfFirst { it.id == p.id }.coerceAtLeast(0)
        viewer?.dismiss()
        viewer = PhotoViewer(this, stills, at,
            onMore = { pic -> viewer?.dismiss(); open(pic) },
            onShare = { pic -> share(pic) },
            onSave = { pic -> saveToPhotos(pic) },
        ).also {
            it.setOnDismissListener { _ -> viewer = null }
            it.show()
        }
    }

    private fun open(p: Picture) {
        val view = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val clip = p.video
        if (clip != null) {
            // plays on a loop, like a photo that moves
            val player = android.widget.VideoView(this).apply {
                setVideoPath(clip.path)
                setOnPreparedListener { it.isLooping = true; it.start() }
                background = null
            }
            val frame = FrameLayout(this).apply {
                background = rounded(Palette.surface2, dp(20).toFloat())
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) =
                        outline.setRoundRect(0, 0, view.width, view.height, dp(20).toFloat())
                }
            }
            frame.addView(player, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
            val side = resources.displayMetrics.widthPixels - dp(40)
            val hgt = if (p.width > 0) side * p.height / p.width else side
            view.addView(frame, lp(MATCH, hgt.coerceAtMost(resources.displayMetrics.heightPixels / 2)))
        } else {
            val image = ImageView(this).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                // a 4 times bigger picture is 3000 px: read at the screen's width, off the main thread
                val side = resources.displayMetrics.widthPixels
                if (p.width > 0) minimumHeight = (side - dp(48)) * p.height / p.width
                this@PicturesActivity.background.execute {
                    val b = PhotoViewer.decode(p, side)
                    main.post { if (!isDestroyed) setImageBitmap(b) }
                }
                background = rounded(Palette.surface2, dp(20).toFloat())
                clipToOutline = true
                contentDescription = "See it full screen"
                setOnClickListener { viewFull(p) }
            }
            view.addView(image, lp(MATCH, WRAP))
        }
        if (p.prompt.isNotEmpty()) view.addView(text(p.prompt, 15f).apply { setPadding(0, dp(12), 0, dp(4)) })
        val facts = listOfNotNull(
            p.model.ifEmpty { null },
            p.style.takeIf { it.isNotEmpty() && it != "None" },
            "${p.width} × ${p.height}",
            if (p.millis > 0) "%.1f s".format(p.millis / 1000.0) else null,
            "seed ${p.seed}",
        ).joinToString(" · ")
        view.addView(text(facts, 12f, Palette.text3))
        val sheet = Sheet(this)
        sheet.view(view)
        sheet.item("Share", R.drawable.ic_arrow_down, "To another app") { share(p) }
        sheet.item("Save to photos", R.drawable.ic_image,
            if (clip != null) "Movies/${photosFolder()} on this phone" else "Pictures/${photosFolder()} on this phone") { saveToPhotos(p) }
        sheet.item("Make it again, differently", R.drawable.ic_refresh, "Same words, a new seed") {
            prompt.setText(p.prompt)
            start(null)
        }
        sheet.item("Make it again, the same way", R.drawable.ic_refresh, "Same words and seed (seed ${p.seed})") {
            prompt.setText(p.prompt)
            start(p.seed)
        }
        if (clip == null) {
            if ((currentModel()?.photoMode ?: PhotoMode.NONE) != PhotoMode.NONE) {
                sheet.item("Start a new one from this", R.drawable.ic_image, "Uses it as the photo to start from") {
                    background.execute {
                        val b = BitmapFactory.decodeFile(p.file.path)
                        main.post {
                            if (isDestroyed) return@post
                            if (b == null) toast("It could not be opened.") else {
                                photo = b.let { if (maxOf(it.width, it.height) > 1024) shrink(it, 1024) else it }
                                refreshChips()
                                prompt.requestFocus()
                            }
                        }
                    }
                }
            }
            if (p.width.toLong() * p.height <= UPSCALE_MAX_PIXELS) {
                val have = File(app.models.dir, PictureCatalog.UPSCALER_KEY).isFile
                // measured: 512 x 512 in 580 s on four ARM cores (CI), in proportion to the pixels
                val est = (UPSCALE_SECONDS_512 * p.width * p.height / (512.0 * 512.0) * 4 / maxOf(1, app.threadsNow())).toLong()
                sheet.item("Make it 4 times bigger", R.drawable.ic_add,
                    "${p.width * 4} × ${p.height * 4}, sharper; about ${minutesText(est)}" + if (have) "" else
                        ", after a ${ModelStore.formatBytes(PictureCatalog.UPSCALER_BYTES)} download once (Real-ESRGAN)") { upscale(p) }
            }
        }
        sheet.item("Delete", R.drawable.ic_close, danger = true) {
            app.pictures.delete(p)
            if (status.text.contains("seed ${p.seed}")) {
                // the picture in the studio card is the one deleted
                canvas.setImageDrawable(null)
                canvasFrame.setOnClickListener(null)
                status.text = ""
                showIdle()
            }
            reload()
        }
        sheet.show()
    }

    private fun share(p: Picture) {
        val clip = p.video
        val uri = runCatching { FileProvider.getUriForFile(this, "$packageName.files", clip ?: p.file) }.getOrNull()
        if (uri == null) {
            toast("It could not be shared.")
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType(if (clip != null) "video/mp4" else "image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(send, if (clip != null) "Share the video" else "Share the picture")) }
    }

    private fun photosFolder(): String = if (app.settings.disguised) Disguise.GAME_NAME else getString(R.string.app_name)

    private fun saveToPhotos(p: Picture) {
        val clip = p.video
        if (clip != null) {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, clip.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/${photosFolder()}")
            }
            val ok = runCatching {
                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: error("no uri")
                contentResolver.openOutputStream(uri)?.use { out -> clip.inputStream().use { it.copyTo(out) } }
            }.isSuccess
            toast(if (ok) "Saved to your videos." else "It could not be saved.")
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, p.file.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            // hidden as a game, the folder does not give the app away either
            val folder = photosFolder()
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$folder")
        }
        val ok = runCatching {
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no uri")
            contentResolver.openOutputStream(uri)?.use { out -> p.file.inputStream().use { it.copyTo(out) } }
        }.isSuccess
        toast(if (ok) "Saved to your photos." else "It could not be saved.")
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(prompt.windowToken, 0)
        prompt.clearFocus()
    }

    // ------------------------------------------------------------------ help with the words

    /** Better words from the chat model, an idea to start from, or words used before. */
    private fun wordsSheet() {
        if (improving) {
            // a second tap stops the writing; what it wrote so far stays, and can be put back
            app.engine.stop()
            return
        }
        val words = prompt.text.toString().trim()
        val chat = chatModelForWords()
        // a change to a photo ("add a hat") is best said short; a long description would redraw it all
        val editing = photo != null && currentModel()?.photoMode == PhotoMode.REFERENCE
        val sheet = Sheet(this, "Help with the words")
        sheet.item("Make my words better", R.drawable.ic_sparkle,
            when {
                editing -> "Not while changing a photo: a few words of what to change work best"
                chat == null -> "Needs a chat model: download one in Models"
                words.isEmpty() -> "Write a few words first, then ${chat.displayName} adds the light, the place and the style"
                else -> "${chat.displayName} adds the light, the place and the style; your idea stays"
            }, enabled = chat != null && words.isNotEmpty() && !editing) { improveWords() }
        val before = wordsBefore
        if (before != null && before != words) {
            sheet.item("Put my words back", R.drawable.ic_refresh, before) {
                prompt.setText(before)
                prompt.setSelection(prompt.text.length)
                wordsBefore = null
            }
        }
        sheet.item("Surprise me", R.drawable.ic_think, "An idea to start from") {
            if (words.isNotEmpty()) wordsBefore = words
            prompt.setText(PromptHelp.surprise(words))
            prompt.setSelection(prompt.text.length)
        }
        val recent = PromptHelp.recent(pictures).filter { it != words }
        if (recent.isNotEmpty()) {
            sheet.view(sheetLabel("Used before"), 0)
            for (r in recent) {
                sheet.item(r.take(140)) {
                    if (words.isNotEmpty()) wordsBefore = words
                    prompt.setText(r)
                    prompt.setSelection(prompt.text.length)
                }
            }
        }
        sheet.show()
    }

    /** The chat model that would write: the one loaded, else the one used last, else any. */
    private fun chatModelForWords(): LocalModel? {
        fun chat(m: LocalModel?) = m?.takeIf { it.catalog?.tool == null && it.file.isFile }
        return chat(app.engine.loaded?.key?.let { app.models.find(it) })
            ?: chat(app.settings.lastModelFile?.let { app.models.find(it) })
            ?: app.models.local().firstOrNull { it.catalog?.tool == null && !it.legacy }
    }

    /** Whether the chat model is writing the words now (for tests). */
    internal val isImproving get() = improving

    internal fun improveWords() {
        val words = prompt.text.toString().trim()
        if (words.isEmpty()) return
        if (jobs.current != null) {
            toast("You can do this when the picture is done.")
            return
        }
        if (app.engine.isBusy || app.chat.generating) {
            toast("The chat model is busy. Try again in a moment.")
            return
        }
        val m = chatModelForWords() ?: run {
            toast("This needs a chat model. Download one in Models first.")
            return
        }
        wordsBefore = words
        setImproving(true)
        if (app.engine.loaded?.key == m.file.name) {
            askForWords(m, words)
            return
        }
        // the picture model gives its memory back first; it loads again for the next picture
        PictureEngine.unload()
        toast("Loading ${m.displayName}…")
        app.loadModel(m) { err ->
            if (isDestroyed) return@loadModel
            if (err != null) {
                setImproving(false)
                toast("${m.displayName} could not be loaded: $err")
            } else {
                askForWords(m, words)
            }
        }
    }

    private fun askForWords(m: LocalModel, words: String) {
        val video = currentModel()?.video == true
        val request = PromptHelp.request(words, video, m.catalog?.sampling ?: m.family.recommended())
        app.engine.reply(request, object : ReplyListener {
            override fun onPromptProgress(done: Int, total: Int) {}

            override fun onUpdate(reasoning: String, content: String, generated: Int) {
                if (isDestroyed) return
                // the words appear as they are written
                PromptHelp.clean(content)?.let {
                    prompt.setText(it)
                    prompt.setSelection(prompt.text.length)
                }
            }

            override fun onDone(outcome: ChatOutcome) {
                if (isDestroyed) return
                setImproving(false)
                val better = if (outcome.ok) PromptHelp.clean(outcome.content) else null
                if (better == null) {
                    prompt.setText(words)
                    toast(if (outcome.ok) "${m.displayName} did not find better words. Yours are kept." else outcome.error.ifBlank { "Something went wrong." })
                    wordsBefore = null
                } else {
                    prompt.setText(better)
                    toast("Tap ✦ to put your words back.")
                }
                prompt.setSelection(prompt.text.length)
            }
        })
    }

    private fun setImproving(on: Boolean) {
        improving = on
        prompt.isEnabled = !on
        make.isEnabled = !on
        make.alpha = if (on) 0.4f else 1f
        helpButton.contentDescription = if (on) "Stop writing" else "Help with the words"
        helpButton.setImageDrawable(ContextCompat.getDrawable(this, if (on) R.drawable.ic_stop else R.drawable.ic_sparkle)
            ?.mutate()?.apply { setTint(Palette.accent) })
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ the grid

    private inner class Grid : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        /** Small pictures for the grid, made off the main thread and kept while they fit in 1/8 of the app's memory. */
        private val thumbs = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
        }
        private val loading = HashSet<String>()

        override fun getItemCount() = 1 + pictures.size
        override fun getItemViewType(position: Int) = if (position == 0) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) {
                (studio.parent as? ViewGroup)?.removeView(studio)
                studio.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
                return object : RecyclerView.ViewHolder(studio) {}
            }
            val iv = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Palette.surface1, dp(20).toFloat())
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) =
                        outline.setRoundRect(0, 0, view.width, view.height, dp(20).toFloat())
                }
            }.pressable(0.97f)
            val side = (resources.displayMetrics.widthPixels - dp(20)) / 2 - dp(8)
            iv.layoutParams = RecyclerView.LayoutParams(MATCH, side).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            return object : RecyclerView.ViewHolder(iv) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (position == 0) return
            val p = pictures[position - 1]
            val iv = holder.itemView as ImageView
            iv.contentDescription = p.prompt.ifEmpty { "Picture" }
            iv.setOnClickListener { if (p.video != null) open(p) else viewFull(p) }
            val side = (resources.displayMetrics.widthPixels / 2).coerceAtMost(512)
            iv.tag = p.id
            val have = thumbs.get(p.id)
            iv.setImageBitmap(have)
            if (have != null || !loading.add(p.id)) return
            background.execute {
                val b = runCatching { app.pictures.thumb(p, side) }.getOrNull()
                main.post {
                    loading.remove(p.id)
                    if (b != null) thumbs.put(p.id, b)
                    if (isDestroyed || b == null) return@post
                    // the same view may show another picture by now
                    if (iv.tag == p.id) iv.setImageBitmap(b) else {
                        val at = pictures.indexOfFirst { it.id == p.id }
                        if (at >= 0) notifyItemChanged(at + 1)
                    }
                }
            }
        }
    }

    companion object {
        /** One picture made bigger at a time, kept across this screen being closed and opened. */
        @Volatile private var upscaling = false
        @Volatile private var upscaleStarted = 0L
        /** Up to 768 x 768: about 20 minutes on four cores, already long. */
        private const val UPSCALE_MAX_PIXELS = 768L * 768
        private const val UPSCALE_SECONDS_512 = 580.0
        const val EXTRA_PROMPT = "prompt"

        /** How much a picture made from a photo may change it: name, what it means. */
        val STRENGTHS = listOf(
            "a little" to "Keeps the photo's colours and shapes; changes the look",
            "some" to "Keeps the layout; redraws the rest",
            "a lot" to "Uses the photo as a rough guide",
        )
        val STRENGTH_VALUES = floatArrayOf(0.35f, 0.55f, 0.75f)

        /** Shapes near the models' own 512 × 512 (sides in steps of 64, about as many pixels). */
        val SHAPES = listOf(
            "Square" to (512 to 512),
            "Portrait" to (448 to 640),
            "Landscape" to (640 to 448),
        )
    }
}
