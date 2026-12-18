package app.offlineai.chat.engine

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The calls into the picture maker (app/src/main/cpp/pictures.cpp: stable-diffusion.cpp on the
 * chat engine's ggml). Load, make and unload run on this object's own thread, one at a time;
 * [cancel] works from anywhere.
 */
object PictureEngine {
    @JvmStatic private external fun nativeLoad(spec: ByteArray, threads: Int): ByteArray?
    @JvmStatic private external fun nativeUnload()
    @JvmStatic private external fun nativeCancel()
    @JvmStatic private external fun nativeLastError(): ByteArray
    @JvmStatic private external fun nativeGenerate(request: ByteArray, listener: PictureListener?): IntArray?

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pictures").apply { priority = Thread.MAX_PRIORITY } }
    private val main = Handler(Looper.getMainLooper())

    /** The model loaded now ("" for none), as path|parts|threads. */
    @Volatile var loadedKey: String = ""
        private set

    @Volatile var busy = false
        private set

    data class Request(
        val prompt: String,
        val negative: String,
        val width: Int,
        val height: Int,
        val steps: Int,
        val cfg: Float,
        val seed: Long,
        val sampler: String,
        /** The noise schedule ("" for the model's own). */
        val scheduler: String = "",
        /** Decode the picture in tiles: about 1.2 GB less memory at 512 px, a little slower. */
        val tiled: Boolean = false,
        /** A video of this many frames (0: a picture), written as an MP4 to [videoOut]. */
        val frames: Int = 0,
        /** The flow shift (video models; 0 for the library's default). */
        val shift: Float = 0f,
        val videoOut: java.io.File? = null,
    )

    interface Events {
        /** [stage] as the library names it ("sampling", "decode", …); [total] 0 when unknown. */
        fun onProgress(stage: String, done: Long, total: Long)
        /** The picture so far, small and soft, after each step. */
        fun onPreview(preview: Bitmap)
        /** The picture, or null with why (null reason when it was cancelled). */
        fun onDone(picture: Bitmap?, error: String?, millis: Long)
    }

    /** Asked to stop: also skips a picture whose model is still loading. Cleared by the next [make]. */
    @Volatile private var stopped = false

    /**
     * The files of one picture model: [model] alone for Stable Diffusion files, which hold
     * everything; with [llm] (its text encoder) and [vae] for the newer ones, whose diffusion
     * model is the [model] file. [decoder]: the tiny decoder, if it uses one.
     */
    data class Files(
        val model: String, val decoder: String? = null, val llm: String? = null, val vae: String? = null,
        /** Wan's text encoder (UMT5-XXL). */
        val t5: String? = null,
    ) {
        fun spec(): String = JSONObject().apply {
            if (llm != null || t5 != null) put("diffusion", model) else put("model", model)
            if (llm != null) put("llm", llm)
            if (t5 != null) put("t5xxl", t5)
            if (vae != null) put("vae", vae)
            if (decoder != null) put("taesd", decoder)
        }.toString()
    }

    fun make(files: Files, threads: Int, request: Request, events: Events) {
        busy = true
        stopped = false
        worker.execute {
            val t0 = System.currentTimeMillis()
            val key = "${files.model}|${files.decoder.orEmpty()}|${files.llm.orEmpty()}|${files.vae.orEmpty()}|${files.t5.orEmpty()}|$threads"
            var error: String? = null
            if (loadedKey != key) {
                loadedKey = ""
                error = nativeLoad(files.spec().toByteArray(), threads)?.let { String(it) }
                if (error == null) loadedKey = key
            }
            var picture: Bitmap? = null
            if (error == null && !stopped) {
                val json = JSONObject()
                    .put("prompt", request.prompt)
                    .put("negative", request.negative)
                    .put("width", request.width)
                    .put("height", request.height)
                    .put("steps", request.steps)
                    .put("cfg", request.cfg.toDouble())
                    .put("seed", request.seed)
                    .put("sampler", request.sampler)
                    .put("scheduler", request.scheduler)
                    .put("tiled", request.tiled)
                    .put("frames", request.frames)
                    .put("shift", request.shift.toDouble())
                val listener = object : PictureListener {
                    override fun onProgress(stage: String, done: Long, total: Long) {
                        main.post { events.onProgress(stage, done, total) }
                    }

                    override fun onPreview(width: Int, height: Int, pixels: IntArray) {
                        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                        main.post { events.onPreview(bmp) }
                    }
                }
                val out = nativeGenerate(json.toString().toByteArray(), listener)
                if (out != null && request.frames > 0 && out.size > 4) {
                    // [width, height, frames, fps, pixels of every frame...]
                    val w = out[0]
                    val h = out[1]
                    val n = out[2]
                    val fps = out[3].coerceAtLeast(1)
                    val frames = (0 until n).map { k -> Bitmap.createBitmap(out, 4 + k * w * h, w, w, h, Bitmap.Config.ARGB_8888) }
                    val file = request.videoOut
                    if (file != null) {
                        error = runCatching { VideoEncoder.encode(frames, fps, file) }.exceptionOrNull()
                            ?.let { "The video could not be saved: ${it.message ?: it.javaClass.simpleName}" }
                    }
                    if (error == null) picture = frames[0]
                } else if (out != null && out.size > 2) {
                    val w = out[0]
                    val h = out[1]
                    picture = Bitmap.createBitmap(out, 2, w, w, h, Bitmap.Config.ARGB_8888)
                } else {
                    // empty when it was cancelled
                    error = String(nativeLastError()).ifBlank { null }
                }
            }
            val ms = System.currentTimeMillis() - t0
            busy = false
            main.post { events.onDone(picture, error, ms) }
        }
    }

    fun cancel() {
        stopped = true
        nativeCancel()
    }

    /** Frees the picture model's memory (after the queued work). */
    fun unload() {
        worker.execute {
            nativeUnload()
            loadedKey = ""
        }
    }
}

/** Called from the native side, on the picture thread. */
interface PictureListener {
    fun onProgress(stage: String, done: Long, total: Long)
    fun onPreview(width: Int, height: Int, pixels: IntArray)
}
