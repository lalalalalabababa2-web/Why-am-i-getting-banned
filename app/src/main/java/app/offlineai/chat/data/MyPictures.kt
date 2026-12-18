package app.offlineai.chat.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * The picture and video models people bring themselves: from a link (Hugging Face, Civitai or any
 * direct file link) or a file on the phone, kept in the models folder under pictures/custom/.
 * What kind of model a file is (Stable Diffusion 1.5 or 2, SDXL, a FLUX.2 klein or Z-Image
 * fine-tune, Wan2.1 video) is read from its own table of tensors, so the right helper files (text
 * encoder, decoder) come with it and it gets the settings its kind was made for. The user can
 * change those settings afterwards.
 *
 * Also the LoRAs (small add-ons that teach a model a style, a person or a thing), kept under
 * pictures/loras/, each with a weight and on or off.
 *
 * Changed from the main thread only.
 */
object MyPictures {
    /** The kinds of model the picture engine can run, and what each needs. */
    enum class Kind(val label: String, val video: Boolean = false) {
        SD1("Stable Diffusion 1.5"),
        SD2("Stable Diffusion 2"),
        SDXL("Stable Diffusion XL (also Pony, Illustrious)"),
        FLUX2("FLUX.2 klein 4B"),
        ZIMAGE("Z-Image"),
        WAN("Wan2.1 1.3B video", video = true);

        companion object {
            fun of(name: String?): Kind? = entries.firstOrNull { it.name == name }
        }
    }

    /** One model of the user's. [kind] null: not known yet (still downloading, or the file did not say). */
    data class Mine(
        val id: String,
        val name: String,
        /** Its file in the models folder ("pictures/custom/…"). */
        val key: String,
        val url: String? = null,
        val kind: Kind? = null,
        val steps: Int = 20,
        val cfg: Float = 7f,
        val sampler: String = "euler_a",
        val scheduler: String = "",
        val native: Int = 512,
        /** Decode with the tiny decoder (SD and SDXL): about twice as fast to decode, nearly the same to the eye. */
        val fast: Boolean = true,
        /** Weights converted as they load ("q8_0", "q4_0"; "" as in the file). */
        val wtype: String = "",
        /** Bits per weight in the file when it is not GGUF (32, 16, 8; 0 unknown), to plan memory. */
        val srcBits: Int = 0,
        val negative: String = "",
        val clipSkip: Int = 0,
        val shift: Float = 0f,
        val sizeBytes: Long = 0,
        /** Why it cannot be used, when the file is not a model the engine can run. */
        val problem: String? = null,
        /** The file has no picture decoder of its own: only the tiny one can decode. */
        val needsDecoder: Boolean = false,
        val addedAt: Long = System.currentTimeMillis(),
    ) {
        val ready: Boolean get() = kind != null && problem == null

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id); put("name", name); put("key", key); put("url", url ?: "")
            put("kind", kind?.name ?: ""); put("steps", steps); put("cfg", cfg.toDouble()); put("sampler", sampler)
            put("scheduler", scheduler); put("native", native); put("fast", fast); put("wtype", wtype)
            put("srcBits", srcBits); put("negative", negative); put("clipSkip", clipSkip); put("shift", shift.toDouble())
            put("sizeBytes", sizeBytes); put("problem", problem ?: ""); put("needsDecoder", needsDecoder); put("addedAt", addedAt)
        }

        /** As a model the Pictures screen can use (only when [ready]). */
        fun toModel(): PictureModel {
            val k = kind ?: Kind.SD1
            return PictureModel(
                id = id, name = name, maker = "Your model · ${k.label}",
                blurb = "Added by you" + (url?.let { " from a link" } ?: " from a file") + ". " + when (k) {
                    Kind.FLUX2, Kind.ZIMAGE -> "Reads the prompt with Qwen3 4B, shared with the built-in ${if (k == Kind.FLUX2) "FLUX.2 klein" else "Z-Image"}."
                    Kind.WAN -> "Reads the prompt with UMT5-XXL, shared with the built-in Wan2.1 models."
                    else -> if (wtype.isNotEmpty()) "Its weights are made smaller as it loads (${wtype.uppercase()}), so it fits in memory." else ""
                },
                repo = "", file = key.removePrefix("pictures/"), sizeBytes = sizeBytes, steps = steps.coerceIn(1, PictureCatalog.MAX_STEPS),
                sampler = sampler,
                decoder = when {
                    k == Kind.SD1 || k == Kind.SD2 -> PictureCatalog.Decoder.SD.takeIf { fast || needsDecoder }
                    k == Kind.SDXL -> PictureCatalog.Decoder.SDXL.takeIf { fast || needsDecoder }
                    else -> null
                },
                native = native, cfg = cfg, negative = negative, license = "Its own (check where you got it)",
                xl = k == Kind.SDXL || k == Kind.FLUX2 || k == Kind.ZIMAGE, scheduler = scheduler,
                llm = if (k == Kind.FLUX2 || k == Kind.ZIMAGE) PictureCatalog.Part.QWEN3_4B else null,
                vae = when (k) {
                    Kind.FLUX2 -> PictureCatalog.Part.FLUX2_VAE
                    Kind.ZIMAGE -> PictureCatalog.Part.FLUX1_VAE
                    else -> null
                },
                t5 = if (k == Kind.WAN) PictureCatalog.Part.UMT5 else null,
                tae = if (k == Kind.WAN) PictureCatalog.Part.WAN_TAE else null,
                frames = if (k == Kind.WAN) 17 else 0,
                shift = if (k == Kind.WAN) (if (shift > 0) shift else 3f) else 0f,
                customKey = key, customUrl = url, wtype = wtype, srcBits = srcBits, clipSkip = clipSkip,
            )
        }

        companion object {
            fun fromJson(j: JSONObject): Mine = Mine(
                id = j.optString("id"), name = j.optString("name"), key = j.optString("key"),
                url = j.optString("url").ifEmpty { null }, kind = Kind.of(j.optString("kind")),
                steps = j.optInt("steps", 20), cfg = j.optDouble("cfg", 7.0).toFloat(), sampler = j.optString("sampler", "euler_a"),
                scheduler = j.optString("scheduler"), native = j.optInt("native", 512), fast = j.optBoolean("fast", true),
                wtype = j.optString("wtype"), srcBits = j.optInt("srcBits"), negative = j.optString("negative"),
                clipSkip = j.optInt("clipSkip"), shift = j.optDouble("shift", 0.0).toFloat(), sizeBytes = j.optLong("sizeBytes"),
                problem = j.optString("problem").ifEmpty { null }, needsDecoder = j.optBoolean("needsDecoder"),
                addedAt = j.optLong("addedAt"),
            )
        }
    }

    /** A LoRA: a small add-on file for one kind of model. */
    data class Lora(
        val id: String,
        val name: String,
        val key: String,
        val url: String? = null,
        val weight: Float = 0.8f,
        val on: Boolean = false,
        val sizeBytes: Long = 0,
        /** The kind of model it was made for, when its file says. */
        val kind: Kind? = null,
        val problem: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("key", key).put("url", url ?: "")
            .put("weight", weight.toDouble()).put("on", on).put("sizeBytes", sizeBytes).put("kind", kind?.name ?: "")
            .put("problem", problem ?: "")

        companion object {
            fun fromJson(j: JSONObject) = Lora(
                j.optString("id"), j.optString("name"), j.optString("key"), j.optString("url").ifEmpty { null },
                j.optDouble("weight", 0.8).toFloat(), j.optBoolean("on"), j.optLong("sizeBytes"), Kind.of(j.optString("kind")),
                j.optString("problem").ifEmpty { null },
            )
        }
    }

    private const val PREFS = "my_pictures"
    private var prefs: android.content.SharedPreferences? = null
    private val list = mutableListOf<Mine>()
    private val loraList = mutableListOf<Lora>()

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        list.clear()
        loraList.clear()
        runCatching {
            val a = JSONArray(p.getString("models", "[]"))
            for (i in 0 until a.length()) list += Mine.fromJson(a.getJSONObject(i))
        }
        runCatching {
            val a = JSONArray(p.getString("loras", "[]"))
            for (i in 0 until a.length()) loraList += Lora.fromJson(a.getJSONObject(i))
        }
    }

    private fun save() {
        val p = prefs ?: return
        p.edit()
            .putString("models", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString())
            .putString("loras", JSONArray().apply { loraList.forEach { put(it.toJson()) } }.toString())
            .apply()
    }

    /** Every model the user added, ready or not, newest last. */
    val mine: List<Mine> get() = list.toList()

    /** Ids of models and LoRAs whose files are still being copied in from the phone's storage. */
    val copying: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    val loras: List<Lora> get() = loraList.toList()

    /** The user's models that can be used, as picture models (pictures first, then videos). */
    val models: List<PictureModel> get() = list.filter { it.ready }.map { it.toModel() }.sortedBy { it.frames > 0 }

    fun byId(id: String): Mine? = list.firstOrNull { it.id == id }
    fun loraById(id: String): Lora? = loraList.firstOrNull { it.id == id }

    fun put(m: Mine) {
        val i = list.indexOfFirst { it.id == m.id }
        if (i >= 0) list[i] = m else list += m
        save()
    }

    fun remove(id: String) {
        list.removeAll { it.id == id }
        save()
    }

    fun putLora(l: Lora) {
        val i = loraList.indexOfFirst { it.id == l.id }
        if (i >= 0) loraList[i] = l else loraList += l
        save()
    }

    fun removeLora(id: String) {
        loraList.removeAll { it.id == id }
        save()
    }

    /** The LoRAs switched on that fit [m] (or whose kind is not known), with their files. */
    fun activeLoras(m: PictureModel, dir: File): List<Pair<String, Float>> = loraList
        .filter { it.on && it.problem == null && (it.kind == null || it.kind == kindOf(m)) }
        .mapNotNull { l -> File(dir, l.key).takeIf { it.isFile }?.let { it.path to l.weight } }

    /** The kind of a model, built-in or the user's. */
    fun kindOf(m: PictureModel): Kind? = when {
        m.customKey != null -> byId(m.id)?.kind
        m.t5 != null -> Kind.WAN
        m.vae == PictureCatalog.Part.FLUX2_VAE -> Kind.FLUX2
        m.vae == PictureCatalog.Part.FLUX1_VAE -> Kind.ZIMAGE
        m.decoder == PictureCatalog.Decoder.SDXL || m.xl -> Kind.SDXL
        else -> Kind.SD1
    }

    /** A new id and file key for something called [rawName]: "pictures/custom/<name>", never one in use. */
    fun newKey(folder: String, rawName: String, dir: File): Pair<String, String> {
        val base = ModelStore.safeFileName(rawName).replace(' ', '_').take(80).ifBlank { "model" }
        var key = "pictures/$folder/$base"
        var n = 2
        while (File(dir, key).exists() || File(dir, "$key.part").exists() || list.any { it.key == key } || loraList.any { it.key == key }) {
            val dot = base.lastIndexOf('.')
            key = "pictures/$folder/" + (if (dot > 0) base.substring(0, dot) + "-$n" + base.substring(dot) else "$base-$n")
            n++
        }
        val id = (if (folder == "loras") "lora-" else "my-") + key.substringAfterLast('/').lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40) + "-" + (System.currentTimeMillis() % 100000)
        return id to key
    }

    /** A name to show for a file or link ("my_model-v2.safetensors" → "my model v2"). */
    fun niceName(raw: String): String {
        val n = raw.substringAfterLast('/').substringBefore('?').substringBeforeLast('.')
            .replace(Regex("[_]+"), " ").replace(Regex("\\s+"), " ").trim()
        return n.ifBlank { "My model" }.take(48)
    }

    /**
     * A pasted link as a direct file link: a Hugging Face page link (…/blob/…) becomes its file
     * link, a Civitai model page becomes its download link. Null when it is not a web link.
     */
    fun directLink(raw: String): String? {
        val url = raw.trim()
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        if (url.contains("huggingface.co/") && url.contains("/blob/")) return url.replace("/blob/", "/resolve/")
        // civitai.com/models/123?modelVersionId=456 → its download link
        Regex("civitai\\.com/models/\\d+.*[?&]modelVersionId=(\\d+)").find(url)?.let {
            return "https://civitai.com/api/download/models/${it.groupValues[1]}"
        }
        return url
    }

    // ---- what is in a file ----

    /** What a file turned out to be. */
    data class Found(
        val kind: Kind? = null,
        val lora: Boolean = false,
        val loraKind: Kind? = null,
        val problem: String? = null,
        val srcBits: Int = 0,
        val needsDecoder: Boolean = false,
        val gguf: Boolean = false,
    )

    /** The tensors of a GGUF or safetensors file, names with their dimensions; null when it is neither. */
    fun tensors(file: File): Pair<List<Pair<String, LongArray>>, Int>? {
        if (!file.isFile) return null
        val magic = ByteArray(4)
        RandomAccessFile(file, "r").use { it.readFully(magic) }
        if (String(magic, Charsets.US_ASCII) == "GGUF") return runCatching { GgufScan.tensors(file) to 0 }.getOrNull()
        return runCatching { safetensors(file) }.getOrNull()
    }

    /** A safetensors file's header: 8 bytes of length, then JSON naming every tensor with its shape and type. */
    private fun safetensors(file: File): Pair<List<Pair<String, LongArray>>, Int> {
        RandomAccessFile(file, "r").use { f ->
            val lenBytes = ByteArray(8)
            f.readFully(lenBytes)
            var len = 0L
            for (i in 7 downTo 0) len = (len shl 8) or (lenBytes[i].toLong() and 0xff)
            require(len in 2..(200L shl 20) && len < f.length()) { "not a safetensors file" }
            val head = ByteArray(len.toInt())
            f.readFully(head)
            require(head[0] == '{'.code.toByte()) { "not a safetensors file" }
            val j = JSONObject(String(head, Charsets.UTF_8))
            val out = ArrayList<Pair<String, LongArray>>(j.length())
            val bits = HashMap<Int, Int>()
            for (k in j.keys()) {
                if (k == "__metadata__") continue
                val t = j.optJSONObject(k) ?: continue
                val shape = t.optJSONArray("shape")
                val dims = LongArray(shape?.length() ?: 0) { shape!!.getLong(it) }
                out += k to dims
                val b = when (t.optString("dtype").uppercase()) {
                    "F64" -> 64
                    "F32" -> 32
                    "F16", "BF16" -> 16
                    "F8_E4M3", "F8_E5M2", "I8", "U8" -> 8
                    else -> 0
                }
                val n = dims.fold(1L) { a, d -> a * d }
                if (b > 0 && n > 1_000_000) bits[b] = (bits[b] ?: 0) + 1
            }
            return out to (bits.maxByOrNull { it.value }?.key ?: 0)
        }
    }

    /** Reads what kind of model [file] is. */
    fun detect(file: File): Found {
        val read = tensors(file) ?: return Found(problem = "This is not a model file the app can read. It has to be a " +
            ".safetensors or .gguf file (a link must lead to the file itself, not to a web page about it).")
        val (tensors, bits) = read
        val gguf = bits == 0 && runCatching {
            val m = ByteArray(4); RandomAccessFile(file, "r").use { it.readFully(m) }; String(m, Charsets.US_ASCII) == "GGUF"
        }.getOrDefault(false)
        val names = tensors.map { it.first }
        fun has(s: String) = names.any { it.contains(s) }
        fun dims(suffix: String) = tensors.firstOrNull { it.first.endsWith(suffix) }?.second

        // a LoRA, not a model
        if (names.isNotEmpty() && names.count { it.contains("lora_") || it.contains(".lora.") || it.contains("lora_A") || it.contains("lora_B") } > names.size / 3) {
            val k = when {
                has("lora_te2_") || has("lora_unet_input_blocks_4_1_transformer_blocks_1") || has("lora_unet_label_emb") -> Kind.SDXL
                has("double_stream_modulation") -> Kind.FLUX2
                has("lora_unet_") || has("lora_te_") -> Kind.SD1
                has("blocks.0.cross_attn") || has("blocks_0_cross_attn") -> Kind.WAN
                has("noise_refiner") || has("cap_embedder") -> Kind.ZIMAGE
                else -> null
            }
            return Found(lora = true, loraKind = k, srcBits = bits, gguf = gguf)
        }
        if (has("token_embd.weight") && has("blk.0.")) {
            return Found(problem = "This is a chat model, not a picture model. Add it in Models instead.")
        }
        val found = when {
            has("patch_embedding") && has("cross_attn") -> {
                when {
                    has("img_emb") -> Found(problem = "This is a Wan picture-to-video model; only Wan2.1 1.3B text-to-video models work here.")
                    has("vace_") -> Found(problem = "This is a Wan VACE model; only Wan2.1 1.3B text-to-video models work here.")
                    else -> {
                        val d = dims("blocks.0.self_attn.q.weight")
                        if (d != null && d.isNotEmpty() && d.minOrNull() != 1536L) {
                            Found(problem = "This Wan model is bigger than Wan2.1 1.3B (the 14B or 5B ones are too big for a phone, or need parts the app does not have).")
                        } else Found(kind = Kind.WAN)
                    }
                }
            }
            has("double_stream_modulation_img") || has("double_stream_modulation") -> {
                val d = dims("double_blocks.0.img_attn.qkv.weight")
                if (d != null && d.isNotEmpty() && d.minOrNull() != 3072L) {
                    Found(problem = "This is a FLUX.2 model bigger than klein 4B (it needs another text encoder and more memory than a phone has).")
                } else Found(kind = Kind.FLUX2)
            }
            has("noise_refiner") || has("cap_embedder") || has("context_refiner") -> Found(kind = Kind.ZIMAGE)
            has("double_blocks") || has("single_blocks") -> Found(problem = "This is a FLUX.1 model. FLUX.1 needs two more big text encoders and does not fit on a phone; FLUX.2 klein 4B fine-tunes work.")
            has("joint_blocks") -> Found(problem = "This is a Stable Diffusion 3 model, which the app does not run.")
            has("label_emb") || has("conditioner.embedders.1") -> Found(kind = Kind.SDXL)
            has("cond_stage_model.model.") -> Found(kind = Kind.SD2)
            has("cond_stage_model.transformer") || has("input_blocks.") || has("down_blocks.") -> Found(kind = Kind.SD1)
            has("decoder.conv_in") && has("encoder.conv_in") && names.size < 400 -> Found(problem = "This is only a picture decoder (VAE), not a model.")
            else -> Found(problem = "The app could not tell what kind of model this is. You can still say what it is and try it.")
        }
        // a Stable Diffusion file with no text encoder is only the UNet: it cannot be used alone
        if (found.kind == Kind.SD1 || found.kind == Kind.SD2 || found.kind == Kind.SDXL) {
            val te = has("cond_stage_model") || has("conditioner.embedders") || has("text_encoder") || has("te.") ||
                has("clip_l") || has("clip_g")
            if (!te) return found.copy(kind = null, problem = "This file is only part of a model (it has no text encoder). " +
                "Look for the full checkpoint, usually 2 GB or more for SD 1.5 and 6 GB or more for SDXL.")
            return found.copy(srcBits = bits, gguf = gguf, needsDecoder = !has("first_stage_model") && !has("vae."))
        }
        return found.copy(srcBits = bits, gguf = gguf)
    }

    /** The settings a [kind] was made for, given its name (Lightning, Turbo, LCM and the like take few steps). */
    fun defaults(base: Mine, kind: Kind, f: Found): Mine {
        val n = (base.name + " " + base.key).lowercase()
        val fast = Regex("lightning|turbo|lcm|hyper|dmd|schnell|fast|distill|4.?step|8.?step").containsMatchIn(n)
        val lcm = n.contains("lcm") || n.contains("dmd")
        val anime = Regex("pony|illustrious|noob|animagine|anything|counterfeit").containsMatchIn(n)
        val neg = "blurry, low quality, deformed, bad anatomy, extra fingers, watermark, text"
        var m = base.copy(kind = kind, problem = null, srcBits = f.srcBits, needsDecoder = f.needsDecoder)
        m = when (kind) {
            Kind.SD1, Kind.SD2 -> m.copy(
                steps = if (fast) 6 else 20, cfg = if (fast) 1.5f else 7f, sampler = if (lcm) "lcm" else "euler_a",
                scheduler = if (fast && !lcm) "karras" else "", native = 512, fast = true, negative = neg,
                clipSkip = if (anime) 2 else 0,
            )
            Kind.SDXL -> m.copy(
                steps = if (fast) 6 else 20, cfg = if (fast) 1.5f else 5.5f, sampler = if (lcm) "lcm" else "euler_a",
                scheduler = if (fast && !lcm) "karras" else "", native = 768, fast = true, negative = neg,
                clipSkip = if (anime) 2 else 0,
            )
            Kind.FLUX2 -> m.copy(steps = 4, cfg = 1f, sampler = "euler", scheduler = "", native = 512, fast = false, negative = "")
            Kind.ZIMAGE -> m.copy(steps = 8, cfg = 1f, sampler = "euler", scheduler = "", native = 512, fast = false, negative = "")
            Kind.WAN -> if (fast) m.copy(steps = 4, cfg = 1f, sampler = "lcm", scheduler = "", native = 480, shift = 5f, fast = false, negative = "")
            else m.copy(steps = 20, cfg = 5f, sampler = "euler", scheduler = "", native = 480, shift = 3f, fast = false,
                negative = "static, still, blurry, low quality, worst quality, deformed, distorted, watermark, text, subtitles")
        }
        // a big file in full precision: its weights are made smaller as they load, or it would not fit
        if (!f.gguf && (kind == Kind.SD1 || kind == Kind.SD2 || kind == Kind.SDXL) && base.sizeBytes > 2_500_000_000L) {
            m = m.copy(wtype = "q8_0")
        }
        if (!f.gguf && (kind == Kind.FLUX2 || kind == Kind.ZIMAGE) && f.srcBits >= 16) m = m.copy(wtype = "q4_0")
        if (!f.gguf && kind == Kind.WAN && f.srcBits >= 16) m = m.copy(wtype = "q8_0")
        return m
    }
}
