package app.fftracker.overlay

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.EnumSet

/**
 * ONNX Runtime on assets/ff_head.onnx (fp32, 1x3x288x640 RGB in 0..1, boxes in input pixels),
 * on the CPU or through NNAPI.
 *
 * NNAPI gets the model in full 32-bit floats (no USE_FP16) and CPU_DISABLED, so only a real
 * accelerator (the AI chip or GPU driver) takes layers: Android's own CPU fallback inside NNAPI is
 * far slower than ONNX Runtime's, so layers no accelerator supports stay with ONNX Runtime here.
 */
class OrtDetector(
    context: Context,
    nnapi: Boolean,
    label: String? = null,
) : Detector() {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    override val inW: Int
    override val inH: Int
    override val backend = label ?: if (nnapi) "AI chip" else "CPU"

    private val plane: Int
    private val floats: FloatArray
    private val input: FloatBuffer
    private val shape: LongArray
    private var out = FloatArray(0)

    init {
        val model = context.assets.open("ff_head.onnx").use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            // 4 threads, not 6: the S24 FE's Exynos 2400e has 6 fast cores (1 X4 + 5 A720), but
            // Free Fire's game and render threads need some of them. Taking 6 would make the game
            // and the model fight over cores and stutter both; 4 leaves the game room.
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (nnapi) addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
        }
        session = env.createSession(model, opts)
        inputName = session.inputNames.first()
        val s = (session.inputInfo.getValue(inputName).info as TensorInfo).shape  // 1, 3, H, W
        inH = s[2].toInt()
        inW = s[3].toInt()
        shape = longArrayOf(1, 3, inH.toLong(), inW.toLong())
        plane = inW * inH
        floats = FloatArray(3 * plane)
        input = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    override fun infer(pixels: IntArray): FloatArray {
        val f = floats
        val p2 = 2 * plane
        for (i in 0 until plane) {
            val p = pixels[i]
            f[i] = ((p shr 16) and 0xFF) * INV255
            f[plane + i] = ((p shr 8) and 0xFF) * INV255
            f[p2 + i] = (p and 0xFF) * INV255
        }
        input.rewind()
        input.put(f)
        input.rewind()
        OnnxTensor.createTensor(env, input, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val buf = (result.get(0) as OnnxTensor).floatBuffer
                if (out.size != buf.remaining()) out = FloatArray(buf.remaining())
                buf.get(out)
            }
        }
        return out
    }

    override fun close() {
        session.close()
    }

    private companion object {
        const val INV255 = 1f / 255f
    }
}
