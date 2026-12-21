package app.bottrain

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import java.util.EnumSet

/**
 * ONNX Runtime on assets/bot_head.onnx (fp32, 1x3x224x512 RGB in 0..1, boxes in input pixels),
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
    model: String = FAST,
) : Detector() {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    override val input: InputSpec
    override val backend = label ?: if (nnapi) "AI chip" else "CPU"

    private val shape: LongArray
    private var out = FloatArray(0)

    init {
        val bytes = context.assets.open("$model.onnx").use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            // 4 threads, not 6: the S24 FE's Exynos 2400e has 6 fast cores (1 X4 + 5 A720), but
            // The game's own game and render threads need some of them. Taking 6 would make the game
            // and the model fight over cores and stutter both; 4 leaves the game room.
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (nnapi) addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
        }
        session = env.createSession(bytes, opts)
        inputName = session.inputNames.first()
        val s = (session.inputInfo.getValue(inputName).info as TensorInfo).shape  // 1, 3, H, W
        input = InputSpec(w = s[3].toInt(), h = s[2].toInt(), channelsFirst = true)
        shape = longArrayOf(1, 3, input.h.toLong(), input.w.toLong())
    }

    override fun infer(src: InputBuffer): FloatArray {
        // A direct buffer: ONNX Runtime reads it in place, without a copy.
        val data = src.floats
        rewind(data)
        OnnxTensor.createTensor(env, data, shape).use { tensor ->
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
}
