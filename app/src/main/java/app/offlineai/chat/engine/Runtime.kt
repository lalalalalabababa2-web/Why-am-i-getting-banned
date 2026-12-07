package app.offlineai.chat.engine

import org.json.JSONObject

/**
 * The inference engines a model can run on. Each reads its own kind of model file, so a model
 * belongs to one of them: llama.cpp reads GGUF, bitnet.cpp reads GGUF with ternary (1.58-bit)
 * weights in its own I2_S layout, LiteRT-LM reads Google's .litertlm files and MNN reads a folder
 * of MNN files (kept as one model ending in .mnn).
 */
enum class Runtime(val id: String, val label: String, val blurb: String) {
    LLAMA(
        "llama", "llama.cpp",
        "The main engine: every GGUF model, pictures, sound, drafting ahead and phones working together.",
    ),
    BITNET(
        "bitnet", "bitnet.cpp",
        "Microsoft's engine for 1.58-bit models (weights of -1, 0 or +1): tiny files that write fast on the processor.",
    ),
    LITERT(
        "litert", "LiteRT-LM",
        "Google's phone engine, the one in Google AI Edge Gallery. Runs .litertlm models on the processor or the graphics chip.",
    ),
    MNN(
        "mnn", "MNN",
        "Alibaba's phone engine (the one in MNN Chat): models exported to MNN, fast on ARM, on the processor or the graphics chip.",
    );

    companion object {
        fun of(id: String?): Runtime? = entries.firstOrNull { it.id == id }
    }
}

/**
 * An engine other than llama.cpp. Text in, text out: the extras of the main engine (pictures,
 * drafting ahead, other phones, reading ahead) are llama.cpp's own. Every call comes from the
 * engine thread, one at a time, except [stop], which can come from any thread.
 */
interface AltBackend {
    val runtime: Runtime

    /** Loads the model; null when it worked, else why not. [onProgress] returns false to cancel. */
    fun load(path: String, config: LoadConfig, onProgress: (Float) -> Boolean): String?

    fun info(): ModelInfo

    /** Writes a reply to [request] (the same JSON llama.cpp reads), streaming through [onUpdate]. */
    fun chat(request: JSONObject, onPrompt: (Int, Int) -> Unit, onUpdate: (String, String, Int) -> Unit): ChatOutcome

    fun stop()

    /** Forgets the conversation it keeps in memory. */
    fun reset()

    fun unload()
}

/** What the engines other than llama.cpp share: reading the request and splitting out thinking. */
object AltChat {
    data class Turn(val role: String, val text: String)

    /** The system prompt and the turns of [request], with a reply's thinking left out. */
    fun turns(request: JSONObject): Pair<String, List<Turn>> {
        val arr = request.optJSONArray("messages") ?: return "" to emptyList()
        var system = ""
        val out = mutableListOf<Turn>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val role = m.optString("role")
            val text = m.optString("content")
            when (role) {
                "system" -> system = if (system.isEmpty()) text else "$system\n\n$text"
                "user", "assistant" -> {
                    // two in a row from one side: joined, the templates expect them to alternate
                    val last = out.lastOrNull()
                    if (last != null && last.role == role) out[out.size - 1] = Turn(role, last.text + "\n\n" + text)
                    else out += Turn(role, text)
                }
            }
        }
        return system to out
    }

    data class Sampling(
        val temp: Float, val topP: Float, val topK: Int, val minP: Float, val repeat: Float,
        val maxTokens: Int, val seed: Int,
    )

    fun sampling(request: JSONObject): Sampling {
        val s = request.optJSONObject("sampling") ?: JSONObject()
        return Sampling(
            temp = s.optDouble("temp", 0.7).toFloat(),
            topP = s.optDouble("top_p", 0.95).toFloat(),
            topK = s.optInt("top_k", 40).coerceAtLeast(1),
            minP = s.optDouble("min_p", 0.05).toFloat(),
            repeat = s.optDouble("repeat_penalty", 1.0).toFloat(),
            maxTokens = s.optInt("max_tokens", 2048).let { if (it <= 0) 4096 else it },
            seed = s.optInt("seed", -1),
        )
    }

    /**
     * Splits written text into thinking and answer: what is inside <think>...</think> (a reply
     * may start inside it when the template opened the tag) is thinking.
     */
    fun split(text: String, startsThinking: Boolean = false): Pair<String, String> {
        val open = text.indexOf("<think>")
        val close = text.indexOf("</think>")
        return when {
            open >= 0 && close > open -> text.substring(open + 7, close).trim() to (text.substring(0, open) + text.substring(close + 8)).trim()
            // still thinking
            open >= 0 -> text.substring(open + 7).trim() to text.substring(0, open).trim()
            // the template opened the tag before the reply began
            close >= 0 -> text.substring(0, close).trim() to text.substring(close + 8).trim()
            startsThinking -> text.trim() to ""
            else -> "" to text
        }
    }

    fun outcome(
        ok: Boolean, content: String, reasoning: String, error: String, nPrompt: Int, nReused: Int,
        nGenerated: Int, tPromptMs: Double, tGenMs: Double, tFirstMs: Double, stop: String,
    ) = ChatOutcome(
        ok = ok, content = content, reasoning = reasoning, error = error, nPrompt = nPrompt, nReused = nReused,
        nEvaluated = (nPrompt - nReused).coerceAtLeast(0), nGenerated = nGenerated, tPromptMs = tPromptMs,
        tGenMs = tGenMs, tFirstMs = tFirstMs, nDropped = 0, stopReason = stop,
    )
}
