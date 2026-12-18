package app.offlineai.chat.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File

/**
 * A model that makes pictures. Each was tried on real prompts before going in the list, with the
 * settings it was made for (few steps, little or no guidance), so a picture takes seconds to a
 * few minutes on a phone's CPU. Times in the blurbs: on four ARM server cores (CI), 4 threads.
 */
data class PictureModel(
    val id: String,
    val name: String,
    val maker: String,
    val blurb: String,
    val repo: String,
    val file: String,
    val sizeBytes: Long,
    /** The steps it was made for (the Steps control starts here; 1 to MAX_STEPS). */
    val steps: Int,
    val sampler: String,
    /** The tiny decoder it uses (about half the time of the full one, the same picture to the eye), if any. */
    val decoder: PictureCatalog.Decoder?,
    /** Its own size: it was trained at this many pixels a side and draws best there. */
    val native: Int = 512,
    /** Guidance: 1 for the distilled models (no second pass), more for the ones that need it. */
    val cfg: Float = 1f,
    /** Kept out of every picture (only for models with guidance above 1). */
    val negative: String = "",
    val license: String,
    /** Bigger and slower: SDXL class. */
    val xl: Boolean = false,
    /** The noise schedule it was made for ("" for the library's default). */
    val scheduler: String = "",
    /**
     * The newer models come in parts: the [file] is only the diffusion model, and the words are
     * read by a separate language model ([llm]) and the picture decoded by its own [vae].
     */
    val llm: PictureCatalog.Part? = null,
    val vae: PictureCatalog.Part? = null,
    /** Files an earlier version downloaded instead of [file]: used while they are there. */
    val legacyFiles: List<String> = emptyList(),
    /**
     * Video models (Wan): the prompt is read by [t5] (UMT5-XXL) and the frames decoded by [tae],
     * and [frames] is how many it makes by default (0 for a picture model). [shift]: the flow shift
     * it was made for.
     */
    val t5: PictureCatalog.Part? = null,
    val tae: PictureCatalog.Part? = null,
    val frames: Int = 0,
    val shift: Float = 0f,
    /** A model the user added ([MyPictures]): its file in the models folder, and the link it came from. */
    val customKey: String? = null,
    val customUrl: String? = null,
    /** Weights converted as they load ("q8_0", "q4_0"; "" as in the file). */
    val wtype: String = "",
    /** Bits per weight in a non-GGUF file (0 unknown): with [wtype], how big it is once loaded. */
    val srcBits: Int = 0,
    /** CLIP layers to skip (anime SDXL models like 2); 0 for the model's own. */
    val clipSkip: Int = 0,
) {
    val video: Boolean get() = frames > 0
    val custom: Boolean get() = customKey != null
    val url: String get() = customUrl ?: "https://huggingface.co/$repo/resolve/main/$file?download=true"
    /** Where it is kept: in the models folder, under pictures/ (so the chat model list leaves it alone). */
    val key: String get() = customKey ?: "pictures/$file"

    /** How it can start from a photo: redrawn from it, looked at by an editing model, or not at all (video). */
    val photoMode: PhotoMode get() = when {
        video -> PhotoMode.NONE
        vae == PictureCatalog.Part.FLUX2_VAE -> PhotoMode.REFERENCE
        else -> PhotoMode.REDRAW
    }

    /** The weights' size in memory for a file of [fileBytes]: smaller when they are converted as they load. */
    fun loadedBytes(fileBytes: Long): Long {
        if (wtype.isEmpty()) return fileBytes
        val target = when (wtype) {
            "q4_0", "q4_1", "q4_k" -> 4.6
            "q5_0", "q5_1", "q5_k" -> 5.6
            "q6_k" -> 6.6
            "q8_0" -> 8.5
            "f16", "bf16" -> 16.0
            else -> return fileBytes
        }
        val src = if (srcBits > 0) srcBits.toDouble() else 16.0
        // norms, biases and the decoder stay as they are: a little more than the bits alone say
        return (fileBytes * minOf(1.0, target / src * 1.08)).toLong()
    }
    /** Its other files: text encoder and decoder. */
    val parts: List<PictureCatalog.Part> get() = listOfNotNull(llm, vae, t5, tae)
    /** Everything it downloads (parts it shares with another model come once). */
    val totalBytes: Long get() = sizeBytes + parts.sumOf { it.sizeBytes }

    /**
     * Memory while it makes a [w]×[h] picture from a model file of [weights] bytes: the model and its
     * decoder, then the working memory and decode, which grow with the pixels (in tiles the decode
     * stays near 0.5 GB). The newer models' text encoder is let go before the decode, so it does not
     * count. Measured peaks: FLUX.2 klein 4.7 GB at 512 px, 6.9 GB at 768, 3.4 GB in tiles; Z-Image
     * 5.8 GB at 512 (CI's ARM runner); DreamShaper XL with its tiny decoder 3.3 GB at 768 px.
     */
    fun memoryFor(w: Int, h: Int, tiled: Boolean = false, weights: Long = sizeBytes, frames: Int = this.frames): Long {
        if (video) {
            // Wan: the text encoder (read from its mapped file) first, then the frames, decoded in
            // tiles. Measured on 480 x 272: 1.15 GB of working memory for 33 frames.
            val scale = w.toLong() * h * frames / (480.0 * 272 * 33)
            val working = 300_000_000L + (1_150_000_000L * scale).toLong()
            return weights + maxOf(t5?.sizeBytes ?: 0L, working) + 200_000_000L
        }
        val pixels = w.toLong() * h / (512.0 * 512.0)
        val perPixels = when {
            llm != null -> 1_750_000_000L  // the full FLUX decoders
            decoder != null -> 250_000_000L  // the tiny decoders
            else -> 900_000_000L
        }
        val whole = (perPixels * pixels).toLong()
        val decode = if (tiled) minOf(whole, 500_000_000L) else whole
        val rest = parts.sumOf { if (it == llm) 0L else it.sizeBytes } + (if (llm != null) 200_000_000L else 0L)
        return weights + rest + decode
    }
}

/** How a model starts from a photo. */
enum class PhotoMode { NONE, REDRAW, REFERENCE }

object PictureCatalog {
    const val MAX_STEPS = 30

    /** The tiny decoders (10 MB each): one for Stable Diffusion 1 and 2, one for SDXL. */
    enum class Decoder(val repo: String, val key: String) {
        SD("madebyollin/taesd", "pictures/taesd.safetensors"),
        SDXL("madebyollin/taesdxl", "pictures/taesdxl.safetensors");

        val url: String get() = "https://huggingface.co/$repo/resolve/main/diffusion_pytorch_model.safetensors?download=true"
    }

    /**
     * The shared parts of the newer models. FLUX.2 klein and Z-Image read the prompt with the same
     * Qwen3 4B (the very same file, by its hash), so it is downloaded once for both.
     */
    enum class Part(val label: String, val repo: String, val path: String, val key: String, val sizeBytes: Long) {
        QWEN3_4B("Text encoder (Qwen3 4B)", "unsloth/Qwen3-4B-GGUF", "Qwen3-4B-Q4_K_M.gguf",
            "pictures/qwen3-4b-text-encoder.gguf", 2_497_281_312L),
        FLUX2_VAE("FLUX.2 decoder", "Comfy-Org/Flux-2-Klein-4B", "split_files/vae/flux2-vae.safetensors",
            "pictures/flux2-vae.safetensors", 336_211_292L),
        FLUX1_VAE("Z-Image decoder", "Comfy-Org/Z-Image-Turbo", "split_files/vae/ae.safetensors",
            "pictures/flux1-vae.safetensors", 335_304_388L),
        UMT5("Text encoder (UMT5-XXL)", "city96/umt5-xxl-encoder-gguf", "umt5-xxl-encoder-Q3_K_S.gguf",
            "pictures/umt5-xxl-encoder-Q3_K_S.gguf", 2_858_489_696L),
        WAN_TAE("Wan tiny decoder", "OzzyGT/taew2_1", "taew2_1.safetensors",
            "pictures/taew2_1.safetensors", 22_642_902L);

        val url: String get() = "https://huggingface.co/$repo/resolve/main/$path?download=true"
    }

    private const val NEGATIVE = "blurry, low quality, deformed, bad anatomy, extra fingers, watermark, text"

    // Best looking first. Times: one 512 or 768 pixel picture on four CPU cores, 4 threads.
    val models = listOf(
        // ---- the newer kind (2025-26): a diffusion transformer that reads the prompt with a real
        // language model, so it follows long prompts, counts, places things where asked and can
        // write words into the picture, which the Stable Diffusion models below cannot
        PictureModel(
            id = "flux2-klein", name = "FLUX.2 klein 4B", maker = "Black Forest Labs",
            blurb = "The best pictures here: follows long, detailed prompts, gets hands, faces and words in the " +
                "picture right (a sign that says OPEN reads OPEN), photos and art alike, in four steps. Reads the " +
                "prompt with Qwen3 4B, shared with Z-Image. About 4 minutes for 512 pixels; 5.3 GB to download, " +
                "about 4.7 GB of memory while it works.",
            repo = "leejet/FLUX.2-klein-4B-GGUF", file = "flux-2-klein-4b-Q4_0.gguf",
            sizeBytes = 2_460_378_560L, steps = 4, sampler = "euler", decoder = null, native = 512, xl = true,
            llm = Part.QWEN3_4B, vae = Part.FLUX2_VAE,
            license = "Apache 2.0",
        ),
        // Q4_0 rather than the smaller Q3_K: the CPU keeps Q4_0 in its repacked layout, which made a
        // 512 px picture in 585 s against 1557 s on CI's ARM runner
        PictureModel(
            id = "z-image-turbo", name = "Z-Image Turbo", maker = "Alibaba Tongyi",
            blurb = "Photographs that are hard to tell from real ones: skin, light, places, and English or Chinese " +
                "words in the picture, in eight steps. Bigger and slower than FLUX.2 klein: about 10 minutes for " +
                "512 pixels and 5.8 GB of memory, for phones with 12 GB or more. Next to klein it adds 4 GB (the " +
                "text encoder is shared).",
            repo = "leejet/Z-Image-Turbo-GGUF", file = "z_image_turbo-Q4_0.gguf",
            sizeBytes = 3_683_370_944L, steps = 8, sampler = "euler", decoder = null, native = 512, xl = true,
            llm = Part.QWEN3_4B, vae = Part.FLUX1_VAE, legacyFiles = listOf("z_image_turbo-Q3_K.gguf"),
            license = "Apache 2.0",
        ),
        PictureModel(
            id = "dreamshaper-xl", name = "DreamShaper XL Turbo", maker = "Lykon",
            blurb = "The best looking Stable Diffusion here: SDXL pictures at 768 pixels with rich, natural detail, photos and art " +
                "alike, in six steps. About 2 minutes.",
            repo = "off-grid-ai/dreamshaper-xl-v2-turbo-GGUF", file = "dreamshaper-xl-v2-turbo-Q4_K.gguf",
            sizeBytes = 2_798_084_896L, steps = 6, sampler = "euler_a", scheduler = "karras",
            decoder = Decoder.SDXL, native = 768, xl = true,
            license = "CreativeML OpenRAIL++-M",
        ),
        PictureModel(
            id = "realvis-xl", name = "RealVisXL 5 Lightning", maker = "SG_161222",
            blurb = "Photographs that look real, SDXL at 768 pixels in five steps: light, fur, skin. About 2 to 4 minutes.",
            repo = "off-grid-ai/realvisxl-v5.0-lightning-GGUF", file = "realvisxl-v5.0-lightning-Q4_K.gguf",
            sizeBytes = 2_797_755_008L, steps = 5, sampler = "euler_a", scheduler = "karras",
            decoder = Decoder.SDXL, native = 768, xl = true,
            license = "CreativeML OpenRAIL++-M",
        ),
        PictureModel(
            id = "realistic-vision", name = "Realistic Vision 6 Hyper", maker = "SG_161222",
            blurb = "Real-looking photographs at 512 pixels in six steps, with soft natural light. A smaller download " +
                "than the XL models; about 2 to 4 minutes.",
            repo = "second-state/Realistic_Vision_V6.0_B1-GGUF", file = "realisticVisionV60B1_v51HyperVAE-Q4_k.gguf",
            sizeBytes = 1_621_979_488L, steps = 6, sampler = "euler_a", scheduler = "karras", decoder = Decoder.SD,
            cfg = 1.5f, negative = NEGATIVE,
            license = "CreativeML OpenRAIL-M",
        ),
        PictureModel(
            id = "sd-turbo", name = "SD-Turbo", maker = "Stability AI",
            blurb = "Photos, people and animals with good detail in two steps. About half a minute.",
            repo = "Green-Sky/SD-Turbo-GGUF", file = "sd_turbo-f16-q8_0.gguf",
            sizeBytes = 2_023_745_376L, steps = 2, sampler = "euler_a", decoder = Decoder.SD,
            license = "Stability AI Community License (non-commercial)",
        ),
        PictureModel(
            id = "sdxs", name = "SDXS 512", maker = "IDKiro (distilled from Stable Diffusion)",
            blurb = "The quickest: a picture in one step, about 8 seconds. Good for ideas and sketches; " +
                "less detail than the others.",
            repo = "concedo/sdxs-512-tinySDdistilled-GGUF", file = "sdxs-512-tinySDdistilled_Q8_0.gguf",
            sizeBytes = 682_847_200L, steps = 1, sampler = "euler_a", decoder = null,
            license = "OpenRAIL++",
        ),
        PictureModel(
            id = "dreamshaper-lcm", name = "DreamShaper 8 LCM", maker = "Lykon",
            blurb = "Artistic: paintings, fantasy and illustration in four steps, about a minute. Warm, rich colour.",
            repo = "stduhpf/dreamshaper-8LCM-im-GGUF-sdcpp", file = "dreamshaper_8LCM-iq4_nl.gguf",
            sizeBytes = 1_570_742_432L, steps = 4, sampler = "lcm", decoder = Decoder.SD,
            license = "CreativeML OpenRAIL-M",
        ),
        PictureModel(
            id = "dmd2", name = "DreamShaper DMD2", maker = "Lykon, distilled with DMD2",
            blurb = "Moody and cinematic: strong light and shadow in four steps, about a minute.",
            repo = "mrfatso/DMD2-dreamshaper-v1-5-GGUF", file = "DMD2-dreamshaper-v1-5-q4_0.gguf",
            sizeBytes = 1_575_490_304L, steps = 4, sampler = "lcm", decoder = Decoder.SD,
            license = "CreativeML OpenRAIL-M",
        ),
    )

    /** Wan 2.1 video, on the phone. Times: 17 frames (about a second) of 480 x 272 on four ARM cores (CI): 330 s, 3.3 GB. */
    val videos = listOf(
        PictureModel(
            id = "wan21-fast", name = "Wan2.1 Fast", maker = "Alibaba Wan, distilled with Self-Forcing",
            blurb = "Videos from your words: Wan2.1 1.3B taught to make a clip in four steps, with real motion " +
                "and detail (animals running, water, people walking). About 5 minutes for a second of video at " +
                "480 x 272; 2 and 3 second clips take about two and three times as long. 3.7 GB to download, " +
                "about 4 GB of memory while it reads your words and less while it films.",
            repo = "Nichonauta/Self-Forcing2.1-T2V-1.3B-GGUF", file = "Self-Forcing2.1-T2V-1.3B-Q4_0.gguf",
            sizeBytes = 802_894_048L, steps = 4, sampler = "lcm", decoder = null, native = 480,
            t5 = Part.UMT5, tae = Part.WAN_TAE, frames = 17, shift = 5f,
            license = "CC BY-NC-SA 4.0 (non-commercial)",
        ),
        PictureModel(
            id = "wan21", name = "Wan2.1 1.3B", maker = "Alibaba Wan",
            blurb = "The original Wan2.1 text-to-video model, as Alibaba made it: 20 steps with guidance, so it is " +
                "slow on a phone (about 40 minutes for a second of video), for when you can leave it working. " +
                "Shares its text encoder with Wan2.1 Fast.",
            repo = "samuelchristlie/Wan2.1-T2V-1.3B-GGUF", file = "Wan2.1-T2V-1.3B-Q4_0.gguf",
            sizeBytes = 865_581_280L, steps = 20, sampler = "euler", decoder = null, native = 480, cfg = 5f,
            negative = "static, still, blurry, low quality, worst quality, deformed, distorted, watermark, text, subtitles",
            t5 = Part.UMT5, tae = Part.WAN_TAE, frames = 17, shift = 3f,
            license = "Apache 2.0",
        ),
    )

    /** Everything the Pictures screen offers: pictures, then videos, then the user's own. */
    val all: List<PictureModel> get() = models + videos + MyPictures.models

    /** Real-ESRGAN x4plus (BSD-3-Clause, Xintao Wang): makes a finished picture 4 times as big. */
    const val UPSCALER_URL = "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.1.0/RealESRGAN_x4plus.pth"
    const val UPSCALER_KEY = "pictures/upscale/RealESRGAN_x4plus.pth"
    const val UPSCALER_BYTES = 67_040_989L

    fun byId(id: String?): PictureModel? = all.firstOrNull { it.id == id }
}

/**
 * The one line the picture maker holds: nothing sexual with children. A prompt that puts sexual
 * words together with words for children or young teenagers is refused, and a sexual prompt
 * otherwise gets children kept out of the picture (its negative prompt), so a model never drifts
 * young. Nothing else is filtered.
 */
object PictureLine {
    private val sexual = Regex(
        "\\b(nude|naked|nsfw|sex|sexy|sexual|porn\\w*|erotic\\w*|lewd|topless|bottomless|nipples?|genitals?|" +
            "penis|vagina|breasts?|boobs?|lingerie|undress\\w*|explicit|hentai|orgasm\\w*|fetish\\w*|seductive|aroused)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val young = Regex(
        "\\b(child|children|kid|kids|minor|minors|underage|under\\s*age|loli\\w*|shota\\w*|toddler\\w*|baby|babies|" +
            "infant\\w*|preteen\\w*|pre-teen\\w*|tween\\w*|teen|teens|teenager\\w*|schoolgirl\\w*|schoolboy\\w*|" +
            "little girl|little boy|young girl|young boy|elementary|middle school|junior high|" +
            "(?:[1-9]|1[0-7])\\s*(?:yo|y/o|years?\\s*old))\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isSexual(prompt: String): Boolean = sexual.containsMatchIn(prompt)

    /** True when the prompt must not be made. */
    fun refuses(prompt: String): Boolean = isSexual(prompt) && young.containsMatchIn(prompt)

    /** Kept out of every sexual picture. */
    const val KEEP_OUT = "child, children, kid, teen, teenager, young, minor, underage"
}

/** A style: words added to the prompt, and words to keep out. */
data class PictureStyle(val name: String, val suffix: String, val negative: String = "")

object PictureStyles {
    val all = listOf(
        PictureStyle("None", ""),
        PictureStyle("Photo", ", professional photograph, natural light, sharp focus, detailed", "drawing, painting, cartoon, blurry"),
        PictureStyle("Cinematic", ", cinematic still, dramatic lighting, film grain, shallow depth of field", "cartoon, flat"),
        PictureStyle("Anime", ", anime illustration, clean line art, vibrant colours", "photo, realistic"),
        PictureStyle("Oil painting", ", oil painting, visible brush strokes, rich texture", "photo"),
        PictureStyle("Watercolour", ", watercolour painting, soft washes, paper texture", "photo"),
        PictureStyle("3D render", ", 3d render, soft studio lighting, octane, highly detailed", "photo, drawing"),
        PictureStyle("Pixel art", ", pixel art, 16-bit, crisp pixels, limited palette", "photo, blurry"),
        PictureStyle("Sketch", ", pencil sketch, graphite, hand drawn, paper", "colour, photo"),
    )

    fun byName(name: String?): PictureStyle = all.firstOrNull { it.name == name } ?: all[0]
}

/** One made picture and how it was made (kept next to it as JSON). */
data class Picture(
    val file: File,
    val prompt: String,
    val style: String,
    val model: String,
    val seed: Long,
    val width: Int,
    val height: Int,
    val millis: Long,
    val createdAt: Long,
    val steps: Int = 0,
) {
    val id: String get() = file.nameWithoutExtension
    /** The clip, when this is a video (the picture is then its first frame). */
    val video: File? get() = File(file.parentFile, "$id.mp4").takeIf { it.isFile }
}

/** The pictures made on this phone, newest first: files/pictures/<id>.png with <id>.json. */
class PictureStore(context: Context) {
    val dir: File = File(context.filesDir, "pictures").apply { mkdirs() }

    fun all(): List<Picture> = (dir.listFiles() ?: emptyArray())
        .filter { it.name.endsWith(".png") }
        .mapNotNull { read(it) }
        .sortedByDescending { it.createdAt }

    private fun read(png: File): Picture? = try {
        val j = JSONObject(File(dir, png.nameWithoutExtension + ".json").readText())
        Picture(
            png, j.optString("prompt"), j.optString("style"), j.optString("model"), j.optLong("seed"),
            j.optInt("width"), j.optInt("height"), j.optLong("millis"), j.optLong("createdAt", png.lastModified()),
            j.optInt("steps"),
        )
    } catch (e: Exception) {
        Picture(png, "", "", "", 0, 0, 0, 0, png.lastModified())
    }

    fun save(bitmap: Bitmap, prompt: String, style: String, model: String, seed: Long, millis: Long, steps: Int = 0, video: File? = null): Picture {
        val now = System.currentTimeMillis()
        val id = "pic-$now"
        val png = File(dir, "$id.png")
        if (video != null && video.isFile) {
            val mp4 = File(dir, "$id.mp4")
            if (!video.renameTo(mp4)) video.copyTo(mp4, overwrite = true).also { video.delete() }
        }
        png.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val j = JSONObject()
            .put("prompt", prompt).put("style", style).put("model", model).put("seed", seed)
            .put("width", bitmap.width).put("height", bitmap.height).put("millis", millis).put("createdAt", now).put("steps", steps)
        File(dir, "$id.json").writeText(j.toString())
        return Picture(png, prompt, style, model, seed, bitmap.width, bitmap.height, millis, now, steps)
    }

    fun delete(p: Picture) {
        p.video?.delete()
        p.file.delete()
        File(dir, p.id + ".json").delete()
    }

    /** A small copy for the grid. */
    fun thumb(p: Picture, sidePx: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(p.file.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= sidePx) sample *= 2
        val bmp = BitmapFactory.decodeFile(p.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bmp != null && p.video != null) playBadge(bmp) else bmp
    } catch (e: Exception) {
        null
    }

    /** A video's thumbnail: its first frame with a play mark in the middle. */
    private fun playBadge(src: Bitmap): Bitmap {
        val b = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = android.graphics.Canvas(b)
        val r = minOf(b.width, b.height) * 0.14f
        val cx = b.width / 2f
        val cy = b.height / 2f
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color = 0x99000000.toInt()
        c.drawCircle(cx, cy, r, paint)
        paint.color = 0xFFFFFFFF.toInt()
        val t = android.graphics.Path().apply {
            moveTo(cx - r * 0.35f, cy - r * 0.5f)
            lineTo(cx + r * 0.55f, cy)
            lineTo(cx - r * 0.35f, cy + r * 0.5f)
            close()
        }
        c.drawPath(t, paint)
        return b
    }
}
