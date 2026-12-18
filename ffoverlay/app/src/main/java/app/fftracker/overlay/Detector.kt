package app.fftracker.overlay

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** One detection, in the coordinates of the frame that was passed in. */
class Det(val cls: Int, val conf: Float, val box: RectF)

/**
 * YOLO11n exported to ONNX (assets/ff_head.onnx): input 1x3x416x416 RGB in 0..1, output
 * 1x6x3549 = per candidate (cx, cy, w, h) in input pixels, then the enemy_body and
 * enemy_head scores (already sigmoid).
 */
class Detector(context: Context) : AutoCloseable {
    companion object {
        const val BODY = 0
        const val HEAD = 1
        private const val SIZE = 416
        private const val NMS_IOU = 0.45f
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String

    private val plane = SIZE * SIZE
    private val input = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val pixels = IntArray(plane)
    private val letterbox = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(letterbox)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()

    init {
        val model = context.assets.open("ff_head.onnx").use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(model, opts)
        inputName = session.inputNames.first()
    }

    /** Detects enemies in the top-left [width] x [height] pixels of [frame]. */
    fun detect(frame: Bitmap, width: Int, height: Int, minConf: Float): List<Det> {
        // Letterbox: scale to fit 416x416 keeping the aspect ratio, pad with gray like training.
        val scale = min(SIZE.toFloat() / width, SIZE.toFloat() / height)
        val padX = (SIZE - width * scale) / 2f
        val padY = (SIZE - height * scale) / 2f
        canvas.drawColor(Color.rgb(114, 114, 114))
        src.set(0, 0, width, height)
        dst.set(padX, padY, padX + width * scale, padY + height * scale)
        canvas.drawBitmap(frame, src, dst, paint)
        letterbox.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)

        for (i in 0 until plane) {
            val p = pixels[i]
            input.put(i, ((p shr 16) and 0xFF) / 255f)
            input.put(plane + i, ((p shr 8) and 0xFF) / 255f)
            input.put(2 * plane + i, (p and 0xFF) / 255f)
        }

        val found = ArrayList<Det>()
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = (result.get(0) as OnnxTensor).floatBuffer
                val n = out.capacity() / 6
                for (i in 0 until n) {
                    val body = out.get(4 * n + i)
                    val head = out.get(5 * n + i)
                    val cls = if (head >= body) HEAD else BODY
                    val conf = max(head, body)
                    if (conf < minConf) continue
                    val cx = out.get(i)
                    val cy = out.get(n + i)
                    val w = out.get(2 * n + i)
                    val h = out.get(3 * n + i)
                    val box = RectF(
                        ((cx - w / 2 - padX) / scale).coerceIn(0f, width.toFloat()),
                        ((cy - h / 2 - padY) / scale).coerceIn(0f, height.toFloat()),
                        ((cx + w / 2 - padX) / scale).coerceIn(0f, width.toFloat()),
                        ((cy + h / 2 - padY) / scale).coerceIn(0f, height.toFloat()),
                    )
                    found.add(Det(cls, conf, box))
                }
            }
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

    override fun close() {
        session.close()
    }
}

fun iou(a: RectF, b: RectF): Float {
    val iw = min(a.right, b.right) - max(a.left, b.left)
    val ih = min(a.bottom, b.bottom) - max(a.top, b.top)
    if (iw <= 0f || ih <= 0f) return 0f
    val inter = iw * ih
    return inter / (a.width() * a.height() + b.width() * b.height() - inter)
}
