package app.fftracker.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/** Draws tracked boxes; shared by the live overlay and the recording. */
class BoxPainter(density: Float) {
    private val stroke = 2.5f * density
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 40, 40); style = Paint.Style.STROKE; strokeWidth = stroke
    }
    private val headDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 40, 40) }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(60, 220, 60); style = Paint.Style.STROKE; strokeWidth = stroke * 0.7f
    }
    private val labelBg = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11f * density
    }
    private val status = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW; textSize = 12f * density; setShadowLayer(3f, 0f, 0f, Color.BLACK)
    }
    private val r = RectF()

    /** [sx], [sy] scale capture coordinates to the canvas. */
    fun draw(canvas: Canvas, tracks: List<Track>, sx: Float, sy: Float, showBodies: Boolean) {
        for (t in tracks) {
            r.set(t.box.left * sx, t.box.top * sy, t.box.right * sx, t.box.bottom * sy)
            if (t.cls == Detector.BODY) {
                if (showBodies) canvas.drawRect(r, body)
                continue
            }
            canvas.drawRect(r, head)
            canvas.drawCircle(r.centerX(), r.centerY(), stroke * 1.2f, headDot)
            val text = "#${t.id}"
            val w = label.measureText(text) + 8f
            val h = label.textSize + 6f
            canvas.drawRect(r.left, r.top - h, r.left + w, r.top, labelBg)
            canvas.drawText(text, r.left + 4f, r.top - 5f, label)
        }
    }

    fun drawStatus(canvas: Canvas, text: String, x: Float, y: Float) {
        canvas.drawText(text, x, y, status)
    }
}
