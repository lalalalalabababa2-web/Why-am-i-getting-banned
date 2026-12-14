package app.offlineai.chat.engine

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Calls from the bitnet.cpp engine; kept by name for the native side (see proguard-rules.pro). */
interface BitnetListener {
    fun onProgress(progress: Float): Boolean = true
    fun onPrompt(done: Int, total: Int) {}
    fun onText(text: ByteArray, generated: Int) {}
}

/** bitnet.cpp's native library (libbitnet_jni.so). */
object BitnetEngine {
    /** Null when the library is in this build and loads, else why not. */
    val unavailable: String? by lazy {
        try {
            System.loadLibrary("bitnet_jni")
            null
        } catch (t: Throwable) {
            "bitnet.cpp is not in this build of the app."
        }
    }

    @JvmStatic external fun nativeLoad(path: ByteArray, nCtx: Int, threads: Int, listener: BitnetListener?): ByteArray?
    @JvmStatic external fun nativeInfo(): ByteArray
    @JvmStatic external fun nativeChat(
        roles: Array<ByteArray>, contents: Array<ByteArray>, temp: Float, topP: Float, topK: Int, minP: Float,
        repeat: Float, maxTokens: Int, seed: Long, listener: BitnetListener?,
    ): ByteArray
    @JvmStatic external fun nativeStop()
    @JvmStatic external fun nativeReset()
    @JvmStatic external fun nativeUnload()
}

/** Microsoft's bitnet.cpp, for 1.58-bit (ternary) models in its I2_S format. */
class BitnetBackend : AltBackend {
    override val runtime = Runtime.BITNET
    private val stopped = AtomicBoolean(false)

    override fun load(path: String, config: LoadConfig, onProgress: (Float) -> Boolean): String? {
        BitnetEngine.unavailable?.let { return it }
        if (!hasDotProduct()) return "bitnet.cpp needs a processor with ARM dot products (most phones from 2019 on); this one has none."
        return BitnetEngine.nativeLoad(path.toByteArray(), config.nCtx, config.nThreads, object : BitnetListener {
            override fun onProgress(progress: Float) = onProgress(progress)
        })?.toString(Charsets.UTF_8)
    }

    /** bitnet.cpp is built for armv8.2 with dot products; older ARM cores would crash on it. */
    private fun hasDotProduct(): Boolean {
        if (android.os.Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a") return true
        val features = runCatching { java.io.File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("Features") } }.getOrNull()
        return features == null || "asimddp" in features
    }

    override fun info(): ModelInfo = ModelInfo.parse(BitnetEngine.nativeInfo().toString(Charsets.UTF_8))

    override fun chat(request: JSONObject, onPrompt: (Int, Int) -> Unit, onUpdate: (String, String, Int) -> Unit): ChatOutcome {
        val (system, turns) = AltChat.turns(request)
        if (turns.lastOrNull()?.role != "user") return ChatOutcome.failure("There is no message to answer.")
        val msgs = (if (system.isNotBlank()) listOf(AltChat.Turn("system", system)) else emptyList()) + turns
        val s = AltChat.sampling(request)
        stopped.set(false)
        val written = StringBuilder()
        val out = BitnetEngine.nativeChat(
            msgs.map { it.role.toByteArray() }.toTypedArray(), msgs.map { it.text.toByteArray() }.toTypedArray(),
            s.temp, s.topP, s.topK, s.minP, s.repeat, s.maxTokens, s.seed.toLong(),
            object : BitnetListener {
                override fun onPrompt(done: Int, total: Int) = onPrompt(done, total)

                override fun onText(text: ByteArray, generated: Int) {
                    written.append(text.toString(Charsets.UTF_8))
                    onUpdate("", written.toString(), generated)
                }
            },
        )
        return ChatOutcome.parse(out.toString(Charsets.UTF_8))
    }

    override fun stop() {
        stopped.set(true)
        if (BitnetEngine.unavailable == null) BitnetEngine.nativeStop()
    }

    override fun reset() {
        if (BitnetEngine.unavailable == null) BitnetEngine.nativeReset()
    }

    override fun unload() {
        if (BitnetEngine.unavailable == null) BitnetEngine.nativeUnload()
    }
}
