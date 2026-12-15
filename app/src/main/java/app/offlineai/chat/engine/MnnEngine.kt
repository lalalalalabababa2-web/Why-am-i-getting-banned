package app.offlineai.chat.engine

import org.json.JSONObject
import java.io.File

/** MNN-LLM's native library (libmnn_jni.so, with Alibaba's libMNN.so). */
object MnnEngine {
    /** Null when the library is in this build and loads, else why not. */
    val unavailable: String? by lazy {
        try {
            System.loadLibrary("mnn_jni")
            null
        } catch (t: Throwable) {
            "MNN is not in this build of the app."
        }
    }

    @JvmStatic external fun nativeLoad(config: ByteArray, nCtx: Int, threads: Int, gpu: Boolean, cacheDir: ByteArray): ByteArray?
    @JvmStatic external fun nativeChat(
        roles: Array<ByteArray>, contents: Array<ByteArray>, temp: Float, topP: Float, topK: Int, minP: Float,
        repeat: Float, maxTokens: Int, thinking: Boolean, listener: BitnetListener?,
    ): ByteArray
    @JvmStatic external fun nativeStop()
    @JvmStatic external fun nativeReset()
    @JvmStatic external fun nativeUnload()
}

/**
 * Alibaba's MNN-LLM, for models exported to MNN: a folder (config.json, llm.mnn, llm.mnn.weight and
 * the tokenizer) that the app keeps as one "model" ending in .mnn. Processor, or the graphics chip
 * through OpenCL.
 */
class MnnBackend(private val cacheDir: String) : AltBackend {
    override val runtime = Runtime.MNN
    private var dir = File("")
    private var config: LoadConfig? = null
    private var onGpu = false
    private var gpuSkipped = false

    override fun load(path: String, config: LoadConfig, onProgress: (Float) -> Boolean): String? {
        MnnEngine.unavailable?.let { return it }
        dir = File(path)
        this.config = config
        val json = File(dir, "config.json")
        if (!json.isFile) return "This MNN model has no config.json: download it again."
        textOnly(File(dir, "llm_config.json"))
        gpuSkipped = config.gpu && deltaRule(json)
        onGpu = config.gpu && !gpuSkipped
        onProgress(0.1f)
        val cache = File(cacheDir, "mnn").apply { mkdirs() }
        return MnnEngine.nativeLoad(json.path.toByteArray(), config.nCtx, config.nThreads, onGpu, cache.path.toByteArray())
            ?.toString(Charsets.UTF_8)
            .also { if (it == null) onProgress(1f) }
    }

    /**
     * This build's MNN has no picture or sound side (MNN_BUILD_LLM_OMNI is off, and this engine sends
     * only text), and MNN refuses to load a model exported with one at all. Such a model (Qwen3.5,
     * Qwen3-VL, ...) is switched to text only in its llm_config.json, so it opens as a plain LLM.
     */
    private fun textOnly(f: File) {
        if (!f.isFile) return
        val s = f.readText()
        val t = s.replace(Regex("\"(is_visual|is_audio)\"\\s*:\\s*true"), "\"\$1\": false")
        if (t != s) f.writeText(t)
    }

    /**
     * Whether the model has gated delta-rule layers (Qwen3.5, Qwen3-Next: linear attention): on the graphics
     * chip MNN never got past reading the prompt with one (Bit 4B on a Galaxy S24 FE, minutes at 0%), while
     * the processor answers in seconds. Its graph file names that layer type, so a scan of it tells.
     */
    private fun deltaRule(config: File): Boolean = try {
        val graph = File(dir, JSONObject(config.readText()).optString("llm_model", "llm.mnn"))
        graph.isFile && graph.length() < 64L * 1024 * 1024 &&
            String(graph.readBytes(), Charsets.ISO_8859_1).contains("gated_delta_rule")
    } catch (e: Exception) {
        false
    }

    override fun info(): ModelInfo {
        val c = config
        return ModelInfo(
            name = dir.name.removeSuffix(".mnn"),
            arch = "mnn",
            desc = "MNN-LLM on the " + when {
                onGpu -> "graphics chip (OpenCL)"
                gpuSkipped -> "processor (this model's linear-attention layers stall on the graphics chip)"
                else -> "processor"
            },
            sizeBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            nParams = 0,
            nCtxTrain = c?.nCtx ?: 0,
            nCtx = c?.nCtx ?: 0,
            nThreads = c?.nThreads ?: 0,
            supportsThinking = true,
            hasTemplate = true,
            memory = "",
            speculative = "",
            specNMax = 0,
            vision = false,
            audio = false,
            computeBytes = 0,
        )
    }

    override fun chat(request: JSONObject, onPrompt: (Int, Int) -> Unit, onUpdate: (String, String, Int) -> Unit): ChatOutcome {
        val (system, turns) = AltChat.turns(request)
        if (turns.lastOrNull()?.role != "user") return ChatOutcome.failure("There is no message to answer.")
        val msgs = (if (system.isNotBlank()) listOf(AltChat.Turn("system", system)) else emptyList()) + turns
        val s = AltChat.sampling(request)
        val written = StringBuilder()
        val out = MnnEngine.nativeChat(
            msgs.map { it.role.toByteArray() }.toTypedArray(), msgs.map { it.text.toByteArray() }.toTypedArray(),
            s.temp, s.topP, s.topK, s.minP, s.repeat, s.maxTokens, request.optBoolean("thinking"),
            object : BitnetListener {
                override fun onPrompt(done: Int, total: Int) = onPrompt(done, total)

                override fun onText(text: ByteArray, generated: Int) {
                    written.append(text.toString(Charsets.UTF_8))
                    val (r, a) = AltChat.split(written.toString())
                    onUpdate(r, a, generated)
                }
            },
        )
        // the reply still holds its thinking: split it off as the other engines do
        val o = JSONObject(out.toString(Charsets.UTF_8))
        val st = o.optJSONObject("stats") ?: JSONObject()
        val (reasoning, answer) = AltChat.split(o.optString("content"))
        return AltChat.outcome(
            o.optBoolean("ok"), answer, reasoning, o.optString("error"), st.optInt("n_prompt"), st.optInt("n_reused"),
            st.optInt("n_generated"), st.optDouble("t_prompt_ms", 0.0), st.optDouble("t_gen_ms", 0.0),
            st.optDouble("t_first_ms", 0.0), st.optString("stop_reason", "eos"),
        )
    }

    override fun stop() {
        if (MnnEngine.unavailable == null) MnnEngine.nativeStop()
    }

    override fun reset() {
        if (MnnEngine.unavailable == null) MnnEngine.nativeReset()
    }

    override fun unload() {
        if (MnnEngine.unavailable == null) MnnEngine.nativeUnload()
    }
}
