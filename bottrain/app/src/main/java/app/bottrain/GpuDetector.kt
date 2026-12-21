package app.bottrain

import android.content.Context
import android.util.Log
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory

/**
 * LiteRT with its GPU delegate, on assets/bot_head_gpu.tflite: fp32, input 1x3x256x576 RGB in
 * 0..1 (channels first, as exported from PyTorch; channels-last models work too; the size is read
 * from the file), output 1x6xN with boxes as fractions of the input size.
 *
 * - Full precision: precision loss is not allowed, so the GPU computes in 32-bit floats and gives
 *   the same boxes as the CPU (checked against ONNX Runtime: identical outputs).
 * - Sustained speed: tuned for running every frame for minutes, not for one fast answer (this
 *   also lets the delegate pick its fastest kernels; it never changes the precision).
 * - The delegate picks OpenCL or OpenGL by itself. (Forcing one of them made the GPU start fail on
 *   a Galaxy S24 FE, where the delegate's own choice runs at 15 frames a second.)
 * - The compiled GPU programs are cached in the app's code cache, so only the first start after
 *   installing a new model is slow.
 *
 * The GPU delegate must run on the thread that created it (its OpenGL backend needs that), so it
 * is created in [start], on the model thread, which then calls [infer] and [close]. If this
 * phone's GPU isn't supported or the model won't run on it, the CPU takes over and [backend]
 * says so.
 */
class GpuDetector(private val context: Context, private val name: String = FAST) : Detector() {
    private val model: MappedByteBuffer = mapAsset(context, "${name}_gpu.tflite")
    private val own: InputSpec
    override val input: InputSpec get() = fallback?.input ?: own

    private var interpreter: Interpreter? = null
    private var gpu: GpuDelegate? = null
    private var fallback: Detector? = null
    private var normalized = true
    override val backend: String get() = fallback?.backend ?: "GPU"

    /** Told each start-up step, on the model thread, so the status line can show it. */
    var step: ((String) -> Unit)? = null

    private var output: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var outputFloats: FloatBuffer = output.asFloatBuffer()
    private var out = FloatArray(0)
    // Interpreter.run() makes these two for every call; they are made once here instead.
    private val inputs = arrayOfNulls<Any>(1)
    private val outputs = HashMap<Int, Any>(2)

    init {
        // Only to read the input shape: a CPU interpreter that never runs.
        val s = Interpreter(model, Interpreter.Options().setUseXNNPACK(false).setNumThreads(1))
            .use { it.getInputTensor(0).shape() }  // 1,3,H,W or 1,H,W,3
        val channelsFirst = s[1] == 3
        own = InputSpec(
            w = if (channelsFirst) s[3] else s[2],
            h = if (channelsFirst) s[2] else s[1],
            channelsFirst = channelsFirst,
        )
    }

    /** Why the GPU isn't used, for the status line; null while it is. */
    var failure: String? = null
        private set

    override fun start() {
        // LiteRT's list only names GPUs Google has tested; others (like Samsung's Xclipse) often
        // work. So the GPU is tried either way, and its answer is checked against the CPU's below.
        val listed = runCatching { CompatibilityList().use { it.isDelegateSupportedOnThisDevice } }
        Log.i(TAG, "GPU on LiteRT's tested list: ${listed.getOrNull()}")
        try {
            open()
            Log.i(TAG, "running on the GPU")
        } catch (e: Throwable) {
            Log.w(TAG, "GPU unavailable", e)
            release()
            useCpu(e)
        }
    }

    /** The GPU failed (at start or while running): the CPU takes over from the next frame. Its
     *  input is smaller, so frames already prepared for the GPU must be dropped. */
    fun useCpu(why: Throwable) {
        if (fallback != null) return
        release()
        failure = (why.message ?: why.javaClass.simpleName).take(80)
        fallback = OrtDetector(context, nnapi = false, label = "CPU (GPU failed)", model = name)
    }

    private fun open() {
        step?.invoke("loading the GPU")
        val opts = GpuDelegateFactory.Options().apply {
            setPrecisionLossAllowed(false)
            setInferencePreference(GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)
            setSerializationParams(context.codeCacheDir.absolutePath, modelToken)
        }
        val delegate = GpuDelegate(opts)
        gpu = delegate
        // Threads only matter for a layer the GPU can't take; with this model it takes all.
        val interp = Interpreter(model, Interpreter.Options().addDelegate(delegate).setNumThreads(2))
        interpreter = interp
        val n = interp.getOutputTensor(0).shape().let { s -> s[1] * s[2] }
        output = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        outputFloats = output.asFloatBuffer()
        out = FloatArray(n)
        outputs.clear()
        outputs[0] = output
        // First run: builds the GPU programs (slow once), and shows whether boxes come as
        // fractions of the input (LiteRT export) or in pixels.
        step?.invoke("first GPU run (after an install it builds its programs, up to a minute)")
        val test = InputBuffer(own)
        test.floats.put(FloatArray(own.size) { 114f / 255f })
        run(interp, test)
        var maxX = 0f
        for (i in 0 until n / 6) maxX = maxOf(maxX, out[i])
        normalized = maxX <= 2f
        step?.invoke("checking the GPU's answer against the CPU's")
        checkAgainstCpu(test, n)
    }

    private fun release() {
        interpreter?.close()
        interpreter = null
        gpu?.close()
        gpu = null
    }

    /** Runs the same test frame on the CPU and throws if the GPU's answer differs: a GPU driver
     *  that runs the model wrong would otherwise draw boxes in the wrong places. */
    private fun checkAgainstCpu(test: InputBuffer, n: Int) {
        val gpuOut = out.copyOf()
        val cpuBuf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        // XNNPACK is LiteRT's fast fp32 CPU path; it only makes this one-off check quicker.
        Interpreter(model, Interpreter.Options().setUseXNNPACK(true).setNumThreads(4)).use { cpu ->
            rewind(test.bytes)
            cpu.run(test.bytes, cpuBuf)
        }
        rewind(cpuBuf)
        val cpuOut = FloatArray(n).also { cpuBuf.asFloatBuffer().get(it) }
        val m = n / 6
        val boxTol = if (normalized) 0.002f else 0.002f * own.w  // about a pixel at 576 wide
        var worstBox = 0f
        var worstScore = 0f
        for (i in 0 until n) {
            val d = kotlin.math.abs(gpuOut[i] - cpuOut[i])
            if (i < 4 * m) worstBox = maxOf(worstBox, d) else worstScore = maxOf(worstScore, d)
        }
        Log.i(TAG, "GPU vs CPU on a test frame: boxes differ by $worstBox, scores by $worstScore")
        if (worstBox > boxTol || worstScore > 0.01f) {
            throw IllegalStateException("the GPU's answer differs from the CPU's (box $worstBox, score $worstScore)")
        }
    }

    /** One model run: [src] is copied straight into the model (direct, native order), and the
     *  output comes back into [out] with one bulk copy. */
    private fun run(interp: Interpreter, src: InputBuffer) {
        rewind(src.bytes)
        rewind(output)
        inputs[0] = src.bytes
        try {
            interp.runForMultipleInputsOutputs(inputs, outputs)
        } finally {
            inputs[0] = null
        }
        rewind(outputFloats)
        outputFloats.get(out)
    }

    override fun infer(src: InputBuffer): FloatArray {
        fallback?.let { return it.infer(src) }
        run(interpreter!!, src)
        if (normalized) {
            val n = out.size / 6
            val w = own.w.toFloat()
            val h = own.h.toFloat()
            for (i in 0 until n) {
                out[i] *= w
                out[n + i] *= h
                out[2 * n + i] *= w
                out[3 * n + i] *= h
            }
        }
        return out
    }

    /** Names the GPU program cache after the model's bytes, so a new model never loads old programs. */
    private val modelToken: String by lazy {
        val crc = CRC32()
        val b = model.duplicate()
        val chunk = ByteArray(1 shl 16)
        while (b.hasRemaining()) {
            val len = minOf(chunk.size, b.remaining())
            b.get(chunk, 0, len)
            crc.update(chunk, 0, len)
        }
        "${name}_gpu_%08x".format(crc.value)
    }

    override fun close() {
        release()
        fallback?.close()
    }

    private companion object {
        fun mapAsset(context: Context, name: String): MappedByteBuffer =
            context.assets.openFd(name).use { fd ->
                FileInputStream(fd.fileDescriptor).use { s ->
                    s.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                }
            }
    }
}
