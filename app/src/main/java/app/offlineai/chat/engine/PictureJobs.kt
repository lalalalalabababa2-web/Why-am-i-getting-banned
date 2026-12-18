package app.offlineai.chat.engine

import android.graphics.Bitmap
import app.offlineai.chat.App
import app.offlineai.chat.PictureService
import app.offlineai.chat.data.MyPictures
import app.offlineai.chat.data.PhotoMode
import app.offlineai.chat.data.Picture
import app.offlineai.chat.data.PictureCatalog
import app.offlineai.chat.data.PictureLine
import app.offlineai.chat.data.PictureModel
import app.offlineai.chat.data.PictureStyles
import java.io.File

/**
 * The pictures being made, for the whole app: a queue that carries on when the Pictures screen is
 * closed or another app is in front (a foreground service with a notification keeps Android from
 * stopping it; see [PictureService]). The screen only watches. Main thread only.
 */
class PictureJobs(private val app: App) {
    data class Job(
        val id: Long,
        val prompt: String,
        val style: String,
        val model: PictureModel,
        val width: Int,
        val height: Int,
        val steps: Int,
        val seed: Long,
        /** Video frames (0 for a picture). */
        val frames: Int = 0,
        /** The photo it starts from, cut to [width] x [height] (null: from words alone), and how much of it changes. */
        val photo: Bitmap? = null,
        val strength: Float = 0.6f,
        /** Guidance chosen by the user (null: the model's own). */
        val cfg: Float? = null,
        /** The user's own words to keep out. */
        val avoid: String = "",
    )

    fun interface Listener {
        fun onPicturesChanged()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val queue = ArrayDeque<Job>()
    private val listeners = mutableSetOf<Listener>()

    var current: Job? = null
        private set
    /** Where the current picture is: the library's stage name, and its steps. */
    var stage = ""
        private set
    var done = 0L
        private set
    var total = 0L
        private set
    /** The current picture so far (soft and small), after each step. */
    var preview: Bitmap? = null
        private set
    /** The last picture finished, and the last error (null after a success or a stop). */
    var lastPicture: Picture? = null
        private set
    var lastError: String? = null
        private set
    var lastMillis = 0L
        private set
    /** The last picture was stopped before it was done. */
    var lastStopped = false
        private set
    /** How many are waiting after the current one. */
    val waiting: Int get() = queue.size
    /** Set by the Pictures screen while it is in sight (so finished pictures need no notification). */
    var screenVisible = false
        set(v) {
            field = v
            if (!v && current == null) PictureEngine.unload()
        }

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    private fun changed() {
        listeners.toList().forEach { it.onPicturesChanged() }
        PictureService.update(app)
    }

    fun modelFile(m: PictureModel): File {
        val file = File(app.models.dir, m.key)
        if (file.isFile) return file
        return m.legacyFiles.map { File(app.models.dir, "pictures/$it") }.firstOrNull { it.isFile } ?: file
    }
    fun decoderFile(m: PictureModel): File? = m.decoder?.let { File(app.models.dir, it.key) } ?: m.tae?.let { partFile(it) }
    fun partFile(p: app.offlineai.chat.data.PictureCatalog.Part): File = File(app.models.dir, p.key)

    fun ready(m: PictureModel): Boolean =
        modelFile(m).isFile && (decoderFile(m)?.isFile ?: true) && m.parts.all { partFile(it).isFile }

    /** The files the engine loads for [m]. */
    fun files(m: PictureModel) = PictureEngine.Files(
        model = modelFile(m).path, decoder = decoderFile(m)?.path,
        llm = m.llm?.let { partFile(it).path }, vae = m.vae?.let { partFile(it).path },
        t5 = m.t5?.let { partFile(it).path }, wtype = m.wtype,
    )

    /** Queues a picture; refused (null) when the prompt crosses [PictureLine]. */
    fun add(
        prompt: String, style: String, model: PictureModel, width: Int, height: Int, steps: Int, seed: Long, frames: Int = 0,
        photo: Bitmap? = null, strength: Float = 0.6f, cfg: Float? = null, avoid: String = "",
    ): Job? {
        if (PictureLine.refuses(prompt)) return null
        val cut = if (photo != null && model.photoMode != PhotoMode.NONE) cover(photo, width, height) else null
        val j = Job(System.nanoTime(), prompt, style, model, width, height, steps.coerceIn(1, PictureCatalog.MAX_STEPS), seed,
            if (model.video) frames.coerceAtLeast(1) else 0, cut, strength.coerceIn(0.05f, 1f), cfg, avoid.trim())
        queue.addLast(j)
        if (current == null) next() else changed()
        return j
    }

    /** [src] scaled to fill [w] x [h] and cut to it from the middle. */
    private fun cover(src: Bitmap, w: Int, h: Int): Bitmap {
        if (src.width == w && src.height == h) return src
        val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = (w / scale).toInt().coerceIn(1, src.width)
        val sh = (h / scale).toInt().coerceIn(1, src.height)
        val x = (src.width - sw) / 2
        val y = (src.height - sh) / 2
        val part = Bitmap.createBitmap(src, x, y, sw, sh)
        return Bitmap.createScaledBitmap(part, w, h, true)
    }

    /** Stops the picture being made, and drops the ones waiting. */
    fun cancelAll() {
        queue.clear()
        if (current != null) PictureEngine.cancel()
        changed()
    }

    /**
     * A picture model is being removed: its pictures waiting in the queue go (they would fail on
     * a missing file), and its picture being made stops. Pictures by other models carry on.
     */
    fun dropModel(id: String) {
        queue.removeAll { it.model.id == id }
        if (current?.model?.id == id) PictureEngine.cancel()
        changed()
    }

    /** The chat model was put away to make room for a picture model; it comes back after. */
    private var chatPutAway = false

    /**
     * A picture model next to a big chat model can be more than the phone has: Android then ends
     * the app. With too little free memory for the picture model and its working memory, the chat
     * model (when it is not writing) is unloaded first and loaded again when the pictures are done.
     * Returns true when memory is still short: the picture is then decoded in tiles.
     */
    private fun makeRoom(j: Job): Boolean {
        val m = j.model
        val need = m.memoryFor(j.width, j.height, weights = m.loadedBytes(modelFile(m).length()), frames = j.frames) +
            (if (j.photo != null) j.width.toLong() * j.height * 16 else 0L)
        if (app.availableRam() >= need) return false
        val chat = app.engine.loaded
        if (chat != null && !app.engine.isBusy && !app.chat.generating) {
            // the chat model's memory comes back as it unloads
            val freed = app.models.find(chat.key)?.let { app.estimatedRam(it) } ?: 0L
            app.engine.unload()
            chatPutAway = true
            return app.availableRam() + freed < need
        }
        return true
    }

    private fun next() {
        val j = queue.removeFirstOrNull()
        current = j
        stage = ""
        done = 0
        total = 0
        preview = null
        if (j == null) {
            PictureService.stop(app)
            if (!screenVisible) PictureEngine.unload()
            if (chatPutAway) {
                chatPutAway = false
                PictureEngine.unload()
                // after the picture model has let go (and the chat engine has finished unloading)
                main.postDelayed({ if (current == null) app.bringModelBack() }, 800)
            }
            changed()
            return
        }
        val short = makeRoom(j)
        PictureService.start(app)
        changed()
        val st = PictureStyles.byName(j.style)
        val request = PictureEngine.Request(
            prompt = j.prompt + st.suffix,
            negative = listOfNotNull(
                j.model.negative, st.negative, j.avoid,
                PictureLine.KEEP_OUT.takeIf { PictureLine.isSexual(j.prompt) },
            ).filter { it.isNotEmpty() }.joinToString(", "),
            width = j.width, height = j.height,
            steps = j.steps, cfg = j.cfg ?: j.model.cfg, seed = j.seed, sampler = j.model.sampler, scheduler = j.model.scheduler,
            tiled = short,
            frames = j.frames, shift = j.model.shift,
            videoOut = if (j.frames > 0) File(app.cacheDir, "video-${j.id}.mp4") else null,
            photo = j.photo, strength = j.strength,
            photoAsReference = j.model.photoMode == PhotoMode.REFERENCE,
            loras = MyPictures.activeLoras(j.model, app.models.dir),
            clipSkip = j.model.clipSkip,
            skipSteps = app.settings.pictureSkipSteps,
            scratch = app.cacheDir,
        )
        PictureEngine.make(files(j.model), app.threadsNow(), request, object : PictureEngine.Events {
            override fun onProgress(stage: String, done: Long, total: Long) {
                if (current !== j) return
                this@PictureJobs.stage = stage
                this@PictureJobs.done = done
                this@PictureJobs.total = total
                changed()
            }

            override fun onPreview(preview: Bitmap) {
                if (current !== j) return
                this@PictureJobs.preview = preview
                changed()
            }

            override fun onDone(picture: Bitmap?, error: String?, millis: Long) {
                lastMillis = millis
                lastError = error
                lastStopped = picture == null && error == null
                if (picture != null) {
                    val clip = if (j.frames > 0) File(app.cacheDir, "video-${j.id}.mp4") else null
                    val saved = app.pictures.save(picture, j.prompt, j.style, j.model.name, j.seed, millis, j.steps, clip)
                    lastPicture = saved
                    if (!screenVisible) PictureService.ready(app, saved)
                } else if (error != null && !screenVisible) {
                    PictureService.failed(app, error)
                }
                next()
            }
        })
    }
}
