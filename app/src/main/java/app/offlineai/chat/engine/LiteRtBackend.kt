package app.offlineai.chat.engine

import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Google's LiteRT-LM: .litertlm models on the processor or, with [LoadConfig.gpu], the graphics chip (it
 * falls back to the processor when the graphics chip cannot take the model). The conversation
 * stays in memory between replies: a reply that follows on from the last one reads only the new
 * message instead of the whole chat again.
 */
@OptIn(ExperimentalApi::class)
class LiteRtBackend(private val cacheDir: String) : AltBackend {
    override val runtime = Runtime.LITERT

    private var engine: Engine? = null
    private var path = ""
    private var config: LoadConfig? = null
    private var onGpu = false
    private var note = ""

    /** The conversation kept between replies, and what it holds. */
    private var conv: Conversation? = null
    private var convKey: String = ""
    private var convTurns: List<AltChat.Turn> = emptyList()
    private var convTokens = 0

    @Volatile private var current: Conversation? = null
    private val stopped = AtomicBoolean(false)

    override fun load(path: String, config: LoadConfig, onProgress: (Float) -> Boolean): String? {
        unload()
        this.path = path
        this.config = config
        onProgress(0.05f)
        fun start(onGraphics: Boolean): Engine {
            val e = Engine(
                EngineConfig(
                    modelPath = path,
                    backend = if (onGraphics) Backend.GPU() else Backend.CPU(threadCount = config.nThreads),
                    maxNumTokens = config.nCtx,
                    cacheDir = cacheDir,
                ),
            )
            try {
                e.initialize()
            } catch (t: Throwable) {
                runCatching { e.close() }
                throw t
            }
            return e
        }
        return try {
            engine = if (config.gpu) {
                try {
                    start(true).also { onGpu = true }
                } catch (t: Throwable) {
                    note = "the graphics chip could not take it (${t.message ?: t.javaClass.simpleName}), so it runs on the processor"
                    start(false)
                }
            } else start(false)
            onProgress(1f)
            null
        } catch (t: Throwable) {
            engine = null
            "LiteRT-LM could not load the model: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    override fun info(): ModelInfo {
        val c = config
        return ModelInfo(
            name = File(path).name.removeSuffix(".litertlm"),
            arch = "litert-lm",
            desc = "LiteRT-LM on the " + (if (onGpu) "graphics chip" else "processor") + if (note.isNotEmpty()) " ($note)" else "",
            sizeBytes = File(path).length(),
            nParams = 0,
            nCtxTrain = c?.nCtx ?: 0,
            nCtx = c?.nCtx ?: 0,
            nThreads = if (onGpu) 0 else c?.nThreads ?: 0,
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
        val e = engine ?: return ChatOutcome.failure("No model is loaded.")
        val (system, turns) = AltChat.turns(request)
        val last = turns.lastOrNull()
        if (last == null || last.role != "user") return ChatOutcome.failure("There is no message to answer.")
        val history = turns.dropLast(1)
        val s = AltChat.sampling(request)
        val thinking = request.optBoolean("thinking")
        stopped.set(false)

        // the same chat as last time, one message on: the model already holds the rest
        val key = "$system|${s.temp}|${s.topP}|${s.topK}"
        var reused = 0
        val c = conv?.takeIf { key == convKey && history == convTurns } ?: run {
            closeConversation()
            e.createConversation(
                ConversationConfig(
                    systemInstruction = system.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                    initialMessages = history.map { if (it.role == "user") Message.user(it.text) else Message.model(it.text) },
                    samplerConfig = SamplerConfig(
                        topK = s.topK,
                        topP = s.topP.toDouble().coerceIn(0.0, 1.0),
                        temperature = s.temp.toDouble().coerceAtLeast(0.0),
                        seed = if (s.seed >= 0) s.seed else (System.nanoTime() and 0x7fffffff).toInt(),
                    ),
                ),
            ).also { conv = it; convKey = key; convTokens = 0 }
        }
        if (c === conv && convTokens > 0) reused = convTokens
        current = c

        val content = StringBuilder()
        val thought = StringBuilder()
        var pieces = 0
        var error: Throwable? = null
        val done = CountDownLatch(1)
        val t0 = SystemClock.elapsedRealtime()
        var tFirst = 0L
        onPrompt(0, 1)
        try {
            c.sendMessageAsync(
                Message.user(last.text),
                object : MessageCallback {
                    override fun onMessage(message: Message) {
                        if (tFirst == 0L) {
                            tFirst = SystemClock.elapsedRealtime()
                            onPrompt(1, 1)
                        }
                        content.append(message.toString())
                        message.channels["thought"]?.let { thought.append(it) }
                        pieces++
                        val (r, a) = AltChat.split(content.toString())
                        onUpdate(if (thought.isNotEmpty()) thought.toString() else r, a, pieces)
                    }

                    override fun onDone() = done.countDown()

                    override fun onError(throwable: Throwable) {
                        error = throwable
                        done.countDown()
                    }
                },
                maxOutputToken = s.maxTokens,
                thinkingConfig = if (thinking) ThinkingConfig(enableThinking = true) else null,
            )
            // the model writes on its own thread: wait, and pass a stop on
            while (!done.await(100, TimeUnit.MILLISECONDS)) {
                if (stopped.get()) runCatching { c.cancelProcess() }
            }
        } catch (t: Throwable) {
            error = t
        } finally {
            current = null
        }
        val t1 = SystemClock.elapsedRealtime()
        val bench = runCatching { c.getBenchmarkInfo() }.getOrNull()
        val (r0, answer) = AltChat.split(content.toString())
        val reasoning = if (thought.isNotEmpty()) thought.toString().trim() else r0
        val nPrompt = bench?.lastPrefillTokenCount?.takeIf { it > 0 } ?: 0
        val nGen = bench?.lastDecodeTokenCount?.takeIf { it > 0 } ?: pieces
        val firstMs = if (tFirst > 0) (tFirst - t0).toDouble() else (t1 - t0).toDouble()
        val wasStopped = stopped.get()
        if (wasStopped || error != null) {
            // a reply cut off or failed leaves the conversation half written: start clean next time
            closeConversation()
        } else {
            convTurns = turns + AltChat.Turn("assistant", answer)
            convTokens = runCatching { c.getTokenCount() }.getOrDefault(0)
        }
        val err = error
        if (err != null && !wasStopped) {
            return AltChat.outcome(
                false, answer, reasoning, "LiteRT-LM: ${err.message ?: err.javaClass.simpleName}",
                nPrompt + reused, reused, nGen, firstMs, (t1 - t0) - firstMs, firstMs, "error",
            )
        }
        return AltChat.outcome(
            true, answer, reasoning, "", nPrompt + reused, reused, nGen, firstMs, (t1 - t0) - firstMs, firstMs,
            if (wasStopped) "stopped" else if (nGen >= s.maxTokens) "length" else "eos",
        )
    }

    override fun stop() {
        stopped.set(true)
        current?.let { runCatching { it.cancelProcess() } }
    }

    override fun reset() = closeConversation()

    private fun closeConversation() {
        conv?.let { runCatching { it.close() } }
        conv = null
        convKey = ""
        convTurns = emptyList()
        convTokens = 0
    }

    override fun unload() {
        closeConversation()
        engine?.let { runCatching { it.close() } }
        engine = null
        onGpu = false
        note = ""
    }
}
