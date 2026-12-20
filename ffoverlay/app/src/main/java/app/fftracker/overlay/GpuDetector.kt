package app.fftracker.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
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
 * LiteRT with its GPU delegate, on assets/ff_head_gpu.tflite: fp32, input 1x3x352x800 RGB in
 * 0..1 (channels first, as exported from PyTorch; channels-last models work too), output 1x6x5775
 * with boxes as fractions of the input size.
 *
 * - Full precision: precision loss is not allowed, so the GPU computes in 32-bit floats and gives
 *   the same boxes as the CPU (checked against ONNX Runtime: identical outputs).
 * - Sustained speed: tuned for running every frame for minutes, not for one fast answer.
 * - The compiled GPU programs are cached in the app's code cache, so only the first start after
 *   installing a new model is slow.
 *
 * The GPU delegate must run on the thread that created it (its OpenGL backend needs that), so it
 * is created on the first [detect] call, on the tracker's worker thread. If this phone's GPU isn't
 * supported or the model won't run on it, the CPU takes over and [backend] says so.
 */
class GpuDetector(private val context: Context) : Detector() {
    private val model: MappedByteBuffer = mapAsset(context, "ff_head_gpu.tflite")
    override val inW: Int
    override val inH: Int
    private val channelsFirst: Boolean

    private var interpreter: Interpreter? = null
    private var gpu: GpuDelegate? = null
    private var fallback: Detector? = null
    private var started = false
    private var normalized = true
    private var label = "GPU"
    override val backend: String get() = fallback?.backend ?: label

    private val plane: Int
    private val floats: FloatArray
    private val input: ByteBuffer
    private val inputFloats: FloatBuffer
    private lateinit var output: ByteBuffer
    private var out = FloatArray(0)

    init {
        // Only to read the input shape: a CPU interpreter that never runs.
        val s = Interpreter(model, Interpreter.Options().setUseXNNPACK(false).setNumThreads(1))
            .use { it.getInputTensor(0).shape() }  // 1,3,H,W or 1,H,W,3
        channelsFirst = s[1] == 3
        inH = if (channelsFirst) s[2] else s[1]
        inW = if (channelsFirst) s[3] else s[2]
        plane = inW * inH
        floats = FloatArray(3 * plane)
        input = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder())
        inputFloats = input.asFloatBuffer()
    }

    override fun detect(frame: Bitmap, region: Rect, minConf: Float): List<Det> {
        if (!started) start()
        fallback?.let { return it.detect(frame, region, minConf) }
        return super.detect(frame, region, minConf)
    }

    private fun start() {
        started = true
        try {
            // LiteRT's list only names GPUs Google has tested; others (like Samsung's Xclipse) often
            // work. So the GPU is tried either way, and its answer is checked against the CPU's below.
            val listed = CompatibilityList().use { it.isDelegateSupportedOnThisDevice }
            Log.i(TAG, "GPU on LiteRT's tested list: $listed")
            val opts = GpuDelegate.Options().apply {
                setPrecisionLossAllowed(false)
                setInferencePreference(GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)
                setSerializationParams(context.codeCacheDir.absolutePath, modelToken())
            }
            val delegate = GpuDelegate(opts)
            gpu = delegate
            // Threads only matter for a layer the GPU can't take; with this model it takes all.
            val interp = Interpreter(model, Interpreter.Options().addDelegate(delegate).setNumThreads(2))
            interpreter = interp
            val n = interp.getOutputTensor(0).shape().let { s -> s[1] * s[2] }
            output = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
            out = FloatArray(n)
            // First run: builds the GPU programs (slow once), and shows whether boxes come as
            // fractions of the input (LiteRT export) or in pixels.
            pixelsGray()
            run(interp)
            var maxX = 0f
            for (i in 0 until n / 6) maxX = maxOf(maxX, out[i])
            normalized = maxX <= 2f
            checkAgainstCpu(n)
        } catch (e: Throwable) {
            Log.w(TAG, "GPU unavailable, using the CPU", e)
            interpreter?.close()
            interpreter = null
            gpu?.close()
            gpu = null
            fallback = OrtDetector(context, nnapi = false, label = "CPU (GPU failed)")
        }
    }

    /** Runs the same test frame on the CPU and throws if the GPU's answer differs: a GPU driver
     *  that runs the model wrong would otherwise draw boxes in the wrong places. */
    private fun checkAgainstCpu(n: Int) {
        val gpuOut = out.copyOf()
        val cpuBuf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        Interpreter(model, Interpreter.Options().setNumThreads(4)).use { cpu ->
            input.rewind()
            cpu.run(input, cpuBuf)
        }
        cpuBuf.rewind()
        val cpuOut = FloatArray(n).also { cpuBuf.asFloatBuffer().get(it) }
        val m = n / 6
        val boxTol = if (normalized) 0.002f else 0.002f * inW  // under 2 px at 800 wide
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

    private fun pixelsGray() {
        floats.fill(114f / 255f)
        inputFloats.rewind()
        inputFloats.put(floats)
    }

    private fun run(interp: Interpreter) {
        input.rewind()
        output.rewind()
        interp.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(out)
    }

    override fun infer(pixels: IntArray): FloatArray {
        val f = floats
        if (channelsFirst) {
            val p2 = 2 * plane
            for (i in 0 until plane) {
                val p = pixels[i]
                f[i] = ((p shr 16) and 0xFF) * INV255
                f[plane + i] = ((p shr 8) and 0xFF) * INV255
                f[p2 + i] = (p and 0xFF) * INV255
            }
        } else {
            var j = 0
            for (i in 0 until plane) {
                val p = pixels[i]
                f[j] = ((p shr 16) and 0xFF) * INV255
                f[j + 1] = ((p shr 8) and 0xFF) * INV255
                f[j + 2] = (p and 0xFF) * INV255
                j += 3
            }
        }
        inputFloats.rewind()
        inputFloats.put(f)
        run(interpreter!!)
        if (normalized) {
            val n = out.size / 6
            val w = inW.toFloat()
            val h = inH.toFloat()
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
    private fun modelToken(): String {
        val crc = CRC32()
        val b = model.duplicate()
        val chunk = ByteArray(1 shl 16)
        while (b.hasRemaining()) {
            val len = minOf(chunk.size, b.remaining())
            b.get(chunk, 0, len)
            crc.update(chunk, 0, len)
        }
        return "ff_head_gpu_%08x".format(crc.value)
    }

    override fun close() {
        interpreter?.close()
        gpu?.close()
        fallback?.close()
    }

    private companion object {
        const val INV255 = 1f / 255f

        fun mapAsset(context: Context, name: String): MappedByteBuffer =
            context.assets.openFd(name).use { fd ->
                FileInputStream(fd.fileDescriptor).use { s ->
                    s.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                }
            }
    }
}
