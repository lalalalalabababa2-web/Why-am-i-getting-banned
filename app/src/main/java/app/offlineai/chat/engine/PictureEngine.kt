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
    @JvmStatic private external fun nativeUpscale(spec: ByteArray, threads: Int): IntArray?
    @JvmStatic private external fun nativeUpscaleProgress(): Long

    /** Parts (tiles) done and in all while a picture is being made bigger; (0, 0) before the first. */
    fun upscaleProgress(): Pair<Int, Int> {
        val v = try { nativeUpscaleProgress() } catch (_: Throwable) { 0L }
        return (v ushr 32).toInt() to (v and 0xFFFFFFFFL).toInt()
    }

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
        /**
         * A photo to start from, already at [width] x [height]: redrawn from (img2img, [strength]
         * of it changes, 0 to 1), or looked at by an editing model ([photoAsReference], FLUX.2 klein).
         */
        val photo: Bitmap? = null,
        val strength: Float = 0.6f,
        val photoAsReference: Boolean = false,
        /** LoRAs: file path to weight. */
        val loras: List<Pair<String, Float>> = emptyList(),
        /** CLIP layers skipped (0: the model's own). */
        val clipSkip: Int = 0,
        /** With 10 steps or more: forecast the steps that change little instead of running them (faster). */
        val skipSteps: Boolean = false,
        /** Where the photo is handed over as raw RGB (the engine's own cache folder). */
        val scratch: java.io.File? = null,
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
        /** Weights converted as they load ("q8_0", "q4_0"; "" as in the file): for big full-precision files. */
        val wtype: String = "",
    ) {
        fun spec(): String = JSONObject().apply {
            if (wtype.isNotEmpty()) put("wtype", wtype)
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
            val key = "${files.model}|${files.decoder.orEmpty()}|${files.llm.orEmpty()}|${files.vae.orEmpty()}|${files.t5.orEmpty()}|${files.wtype}|$threads"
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
                if (request.clipSkip > 0) json.put("clip_skip", request.clipSkip)
                if (request.skipSteps) json.put("skip", true)
                if (request.loras.isNotEmpty()) {
                    json.put("loras", org.json.JSONArray().apply {
                        request.loras.forEach { (path, w) -> put(JSONObject().put("path", path).put("weight", w.toDouble())) }
                    })
                }
                val photo = request.photo
                var raw: java.io.File? = null
                if (photo != null && request.scratch != null) {
                    raw = java.io.File(request.scratch, "photo-${System.nanoTime()}.rgb")
                    val ok = runCatching { writeRgb(photo, raw) }.isSuccess
                    if (!ok) error = "The photo to start from could not be prepared."
                    val im = JSONObject().put("path", raw.path).put("width", photo.width).put("height", photo.height)
                    if (request.photoAsReference) json.put("refs", org.json.JSONArray().put(im))
                    else json.put("init", im).put("strength", request.strength.toDouble())
                }
                val listener = object : PictureListener {
                    override fun onProgress(stage: String, done: Long, total: Long) {
                        main.post { events.onProgress(stage, done, total) }
                    }

                    override fun onPreview(width: Int, height: Int, pixels: IntArray) {
                        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                        main.post { events.onPreview(bmp) }
                    }
                }
                val out = if (error == null) nativeGenerate(json.toString().toByteArray(), listener) else null
                raw?.delete()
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
                } else if (error == null) {
                    // empty when it was cancelled
                    error = String(nativeLastError()).ifBlank { null }
                }
            }
            val ms = System.currentTimeMillis() - t0
            busy = false
            main.post { events.onDone(picture, error, ms) }
        }
    }

    /**
     * [picture] made bigger by the ESRGAN [model] (4 times for Real-ESRGAN), on the picture thread
     * after anything being made; [onDone] on the main thread with the picture or why not.
     */
    fun upscale(model: java.io.File, picture: Bitmap, threads: Int, scratch: java.io.File, onDone: (Bitmap?, String?) -> Unit) {
        busy = true
        worker.execute {
            val raw = java.io.File(scratch, "upscale-${System.nanoTime()}.rgb")
            var out: Bitmap? = null
            var error: String? = null
            try {
                writeRgb(picture, raw)
                val spec = JSONObject().put("model", model.path).put("path", raw.path)
                    .put("width", picture.width).put("height", picture.height)
                val px = nativeUpscale(spec.toString().toByteArray(), threads)
                if (px != null && px.size > 2) out = Bitmap.createBitmap(px, 2, px[0], px[0], px[1], Bitmap.Config.ARGB_8888)
                else error = String(nativeLastError()).ifBlank { "The picture could not be made bigger." }
            } catch (e: Throwable) {
                error = if (e is OutOfMemoryError) "Not enough memory to make it bigger." else (e.message ?: "The picture could not be made bigger.")
            } finally {
                raw.delete()
            }
            busy = false
            main.post { onDone(out, error) }
        }
    }

    /** A bitmap as raw RGB bytes, row by row (what pictures.cpp reads). */
    private fun writeRgb(b: Bitmap, to: java.io.File) {
        to.parentFile?.mkdirs()
        val w = b.width
        val h = b.height
        val row = IntArray(w)
        val out = ByteArray(w * 3)
        java.io.BufferedOutputStream(to.outputStream(), 1 shl 16).use { o ->
            for (y in 0 until h) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val c = row[x]
                    out[x * 3] = (c shr 16 and 255).toByte()
                    out[x * 3 + 1] = (c shr 8 and 255).toByte()
                    out[x * 3 + 2] = (c and 255).toByte()
                }
                o.write(out)
            }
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
