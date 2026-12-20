package app.fftracker.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import kotlin.math.max
import kotlin.math.min

/** One detection, in the coordinates of the frame that was passed in. */
class Det(val cls: Int, val conf: Float, val box: RectF)

/**
 * Finds enemies with the YOLO11n model, full 32-bit floats, on one of three backends:
 *
 * - "gpu": LiteRT with its GPU delegate, on assets/ff_head_gpu.tflite (800x352 input: the GPU
 *   is fast enough for more detail). See [GpuDetector].
 * - "nnapi": ONNX Runtime handing the model to Android's NNAPI, which runs it on the phone's AI
 *   chip where the chip's driver supports it, on assets/ff_head.onnx (640x288). See [OrtDetector].
 * - "cpu": ONNX Runtime on the CPU, same model.
 *
 * Every backend falls back to the CPU if it can't load, and [backend] says what really runs.
 *
 * Both models output 1x6xN: per candidate (cx, cy, w, h), then the enemy_body and enemy_head
 * scores (already sigmoid). The backends hand [detect] the boxes in input pixels.
 */
abstract class Detector : AutoCloseable {
    companion object {
        const val BODY = 0
        const val HEAD = 1
        const val TAG = "FFDetector"
        private const val NMS_IOU = 0.45f

        /** [choice] is "gpu", "nnapi" or "cpu" (the "backend" setting). */
        fun create(context: Context, choice: String): Detector = when (choice) {
            "gpu" -> GpuDetector(context)
            "nnapi" -> runCatching { OrtDetector(context, nnapi = true) }.getOrElse {
                Log.w(TAG, "NNAPI unavailable, using the CPU", it)
                OrtDetector(context, nnapi = false, label = "CPU (AI chip failed)")
            }
            else -> OrtDetector(context, nnapi = false)
        }
    }

    /** The model's input size, in pixels. */
    abstract val inW: Int
    abstract val inH: Int

    /** What runs the model, for the status line: "GPU", "AI chip", "CPU", "CPU (GPU failed)". */
    abstract val backend: String

    /** Runs the model on [pixels], the letterboxed frame as inW x inH ARGB ints. Returns the
     *  1x6xN output flattened, with boxes in input pixels. The array may be reused. */
    protected abstract fun infer(pixels: IntArray): FloatArray

    private var letterbox: Bitmap? = null
    private var canvas: Canvas? = null
    private var pixels = IntArray(0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    /** Detects enemies inside [region] of [frame]; boxes come back in [frame]'s coordinates. */
    open fun detect(frame: Bitmap, region: Rect, minConf: Float): List<Det> {
        val w = inW
        val h = inH
        var lb = letterbox
        if (lb == null || lb.width != w || lb.height != h) {
            lb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            letterbox = lb
            canvas = Canvas(lb)
            pixels = IntArray(w * h)
        }
        // Letterbox: scale the region to fit the input keeping its shape, pad with gray like training.
        val rw = region.width()
        val rh = region.height()
        val scale = min(w.toFloat() / rw, h.toFloat() / rh)
        val padX = (w - rw * scale) / 2f
        val padY = (h - rh * scale) / 2f
        val c = canvas!!
        c.drawColor(Color.rgb(114, 114, 114))
        dst.set(padX, padY, padX + rw * scale, padY + rh * scale)
        c.drawBitmap(frame, region, dst, paint)
        lb.getPixels(pixels, 0, w, 0, 0, w, h)

        val out = infer(pixels)
        val n = out.size / 6
        val left = region.left.toFloat()
        val top = region.top.toFloat()
        val right = region.right.toFloat()
        val bottom = region.bottom.toFloat()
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

    private fun nms(dets: List<Det>): List<Det> {
        val kept = ArrayList<Det>()
        for (d in dets.sortedByDescending { it.conf }) {
            if (kept.none { it.cls == d.cls && iou(it.box, d.box) > NMS_IOU }) kept.add(d)
        }
        return kept
    }
}

fun iou(a: RectF, b: RectF): Float {
    val iw = min(a.right, b.right) - max(a.left, b.left)
    val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
    if (iw <= 0f || ih <= 0f) return 0f
    val inter = iw * ih
    return inter / (a.width() * a.height() + b.width() * b.height() - inter)
}
