package app.bottrain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/** One detection, in the coordinates of the frame that was passed in. */
class Det(val cls: Int, val conf: Float, val box: RectF)

/** What the model takes: [w] x [h] RGB in 0..1, as 1x3xHxW ([channelsFirst]) or 1xHxWx3. */
class InputSpec(val w: Int, val h: Int, val channelsFirst: Boolean) {
    val size get() = 3 * w * h
}

/** One model input, filled on the capture thread and read on the model thread: [spec]'s floats in
 *  a direct, native-order buffer, so the backends copy it straight into the model. [floats] is a
 *  view of [bytes]. */
class InputBuffer(val spec: InputSpec) {
    val bytes: ByteBuffer = ByteBuffer.allocateDirect(spec.size * 4).order(ByteOrder.nativeOrder())
    val floats: FloatBuffer = bytes.asFloatBuffer()
}

/**
 * Where [region] of a frame lands in the model's input: scaled to fit keeping its shape, centered,
 * the rest gray like training. Worked out once per frame size; don't change [region].
 */
class Letterbox(val region: Rect, spec: InputSpec) {
    val scale = min(spec.w.toFloat() / region.width(), spec.h.toFloat() / region.height())
    val padX = (spec.w - region.width() * scale) / 2f
    val padY = (spec.h - region.height() * scale) / 2f
    val dst = RectF(padX, padY, padX + region.width() * scale, padY + region.height() * scale)
}

/**
 * Finds enemies with the detection model, full 32-bit floats, on one of three backends:
 *
 * - "gpu": LiteRT with its GPU delegate, on assets/bot_head_gpu.tflite (576x256 input). See
 *   [GpuDetector].
 * - "nnapi": ONNX Runtime handing the model to Android's NNAPI, which runs it on the phone's AI
 *   chip where the chip's driver supports it, on assets/bot_head.onnx (512x224). See [OrtDetector].
 *
 * Input sizes are read from the model files. They match the scale the models score best at
 * (players about as big as in training): bigger inputs showed players larger than the model
 * learned them and gave more small false boxes. Far-away enemies get the zoom pass.
 * - "cpu": ONNX Runtime on the CPU, same model.
 *
 * Every backend falls back to the CPU if it can't load, and [backend] says what really runs.
 *
 * Both models output 1x6xN: per candidate (cx, cy, w, h), then the enemy_body and enemy_head
 * scores (already sigmoid). [infer] hands back the boxes in input pixels; [decode] turns them into
 * detections in frame coordinates.
 *
 * Threads: [start], [infer] and [close] run on one thread, the model thread (the GPU delegate
 * needs that). The input is prepared elsewhere, with [FramePrep], into an [InputBuffer] of [input].
 */
abstract class Detector : AutoCloseable {
    companion object {
        const val BODY = 0
        const val HEAD = 1
        const val TAG = "BotTrain"
        private const val NMS_IOU = 0.45f
        private val BY_CONF_DESC = Comparator<Det> { a, b -> b.conf.compareTo(a.conf) }

        /** [choice] is "gpu", "nnapi" or "cpu" (the "backend" setting). */
        /** [choice]: "gpu", "nnapi" or "cpu". [model]: the models' file name, "bot_head" (Fast,
         *  YOLO11 nano) or "bot_head_s" (Accurate, YOLO11 small: about 3x the work per frame). */
        fun create(context: Context, choice: String, model: String = FAST): Detector = when (choice) {
            "gpu" -> GpuDetector(context, model)
            "nnapi" -> runCatching { OrtDetector(context, nnapi = true, model = model) }.getOrElse {
                Log.w(TAG, "NNAPI unavailable, using the CPU", it)
                OrtDetector(context, nnapi = false, label = "CPU (AI chip failed)", model = model)
            }
            else -> OrtDetector(context, nnapi = false, model = model)
        }

        const val FAST = "bot_head"
        const val ACCURATE = "bot_head_s"

        /** The model's output [out] (boxes in input pixels) for an input made with [lb]: the
         *  candidates scoring at least [minConf], in frame coordinates, after per-class NMS. */
        fun decode(out: FloatArray, lb: Letterbox, minConf: Float): List<Det> {
            val n = out.size / 6
            val region = lb.region
            val left = region.left.toFloat()
            val top = region.top.toFloat()
            val right = region.right.toFloat()
            val bottom = region.bottom.toFloat()
            val scale = lb.scale
            val padX = lb.padX
            val padY = lb.padY
            val found = ArrayList<Det>()
            for (i in 0 until n) {
                val body = out[4 * n + i]
                val head = out[5 * n + i]
                val conf = max(head, body)
                if (conf < minConf) continue
                val cx = out[i]
                val cy = out[n + i]
                val bw = out[2 * n + i]
                val bh = out[3 * n + i]
                val box = RectF(
                    (left + (cx - bw / 2 - padX) / scale).coerceIn(left, right),
                    (top + (cy - bh / 2 - padY) / scale).coerceIn(top, bottom),
                    (left + (cx + bw / 2 - padX) / scale).coerceIn(left, right),
                    (top + (cy + bh / 2 - padY) / scale).coerceIn(top, bottom),
                )
                found.add(Det(if (head >= body) HEAD else BODY, conf, box))
            }
            return nms(found)
        }

        private fun nms(dets: ArrayList<Det>): List<Det> {
            dets.sortWith(BY_CONF_DESC)  // stable, like sortedByDescending, without boxing
            val kept = ArrayList<Det>()
            for (i in dets.indices) {
                val d = dets[i]
                var overlaps = false
                for (j in kept.indices) {
                    val k = kept[j]
                    if (k.cls == d.cls && iou(k.box, d.box) > NMS_IOU) { overlaps = true; break }
                }
                if (!overlaps) kept.add(d)
            }
            return kept
        }
    }

    /** The model's input. Final once [start] has returned. */
    abstract val input: InputSpec

    /** What runs the model, for the status line: "GPU OpenCL", "AI chip", "CPU", "CPU (GPU failed)". */
    abstract val backend: String

    /** Sets up what must live on the model thread and warms up. Called once, before [infer]. */
    open fun start() {}

    /** Runs the model on [src] (made for [input]). Returns the 1x6xN output flattened, with boxes
     *  in input pixels. The array is reused by the next call. */
    abstract fun infer(src: InputBuffer): FloatArray
}

/**
 * Turns a frame into model input: [Letterbox.region] scaled to fit, padded with gray, as 0..1 RGB
 * floats in the model's layout. Used on one thread (the capture thread); its scratch memory is
 * kept from frame to frame, so preparing a frame allocates nothing.
 */
class FramePrep {
    private var letterbox: Bitmap? = null
    private var canvas: Canvas? = null
    private var pixels = IntArray(0)
    private var floats = FloatArray(0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val gray = Color.rgb(114, 114, 114)

    fun prepare(frame: Bitmap, lb: Letterbox, dst: InputBuffer) {
        val spec = dst.spec
        val w = spec.w
        val h = spec.h
        var bmp = letterbox
        var c = canvas
        if (bmp == null || c == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            c = Canvas(bmp)
            letterbox = bmp
            canvas = c
            pixels = IntArray(w * h)
            floats = FloatArray(spec.size)
        }
        c.drawColor(gray)
        c.drawBitmap(frame, lb.region, lb.dst, paint)
        val px = pixels
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val f = floats
        val plane = w * h
        if (spec.channelsFirst) {
            val p2 = 2 * plane
            for (i in 0 until plane) {
                val p = px[i]
                f[i] = ((p shr 16) and 0xFF) * INV255
                f[plane + i] = ((p shr 8) and 0xFF) * INV255
                f[p2 + i] = (p and 0xFF) * INV255
            }
        } else {
            var j = 0
            for (i in 0 until plane) {
                val p = px[i]
                f[j] = ((p shr 16) and 0xFF) * INV255
                f[j + 1] = ((p shr 8) and 0xFF) * INV255
                f[j + 2] = (p and 0xFF) * INV255
                j += 3
            }
        }
        val out = dst.floats
        rewind(out)
        out.put(f)
    }

    private companion object {
        const val INV255 = 1f / 255f
    }
}

/** Buffer.rewind() through the base class: the FloatBuffer/ByteBuffer versions that return their
 *  own type only exist on newer Android, and minSdk is 30. */
internal fun rewind(b: Buffer) {
    b.rewind()
}

fun iou(a: RectF, b: RectF): Float {
    val iw = min(a.right, b.right) - max(a.left, b.left)
    val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
    if (iw <= 0f || ih <= 0f) return 0f
    val inter = iw * ih
    return inter / (a.width() * a.height() + b.width() * b.height() - inter)
}
