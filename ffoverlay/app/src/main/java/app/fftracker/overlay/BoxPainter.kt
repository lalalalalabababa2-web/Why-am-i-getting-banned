package app.fftracker.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max

/** Draws tracked boxes; shared by the live overlay and the recording. */
class BoxPainter(density: Float) {
    private val stroke = 2.5f * density
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 40, 40); style = Paint.Style.STROKE; strokeWidth = stroke
    }
    private val headDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 40, 40) }
    private val headGuess = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 40, 40); style = Paint.Style.STROKE; strokeWidth = stroke * 0.8f
        pathEffect = DashPathEffect(floatArrayOf(stroke * 2f, stroke * 1.5f), 0f)
    }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(60, 220, 60); style = Paint.Style.STROKE; strokeWidth = stroke * 0.7f
    }
    private val labelBg = Paint()
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11f * density
    }
    private val status = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW; textSize = 12f * density; setShadowLayer(3f, 0f, 0f, Color.BLACK)
    }
    private val r = RectF()

    /** [sx], [sy] scale capture coordinates to the canvas. */
    fun draw(canvas: Canvas, tracks: List<Track>, sx: Float, sy: Float, showBodies: Boolean) {
        val heads = tracks.filter { it.cls == Detector.HEAD }
        for (t in tracks) {
            r.set(t.box.left * sx, t.box.top * sy, t.box.right * sx, t.box.bottom * sy)
            if (t.cls == Detector.BODY) {
                if (showBodies) canvas.drawRect(r, body)
                // The model finds far more bodies than heads (far away, facing away). When a
                // standing body has no head box in its top third, mark where the head should be.
                val standing = r.height() > r.width() * 1.2f
                val hasHead = heads.any { h ->
                    val hx = h.box.centerX() * sx
                    val hy = h.box.centerY() * sy
                    hx in r.left..r.right && hy in r.top..(r.top + r.height() / 3f)
                }
                if (standing && !hasHead) {
                    val radius = max(stroke * 2f, r.width() * 0.22f)
                    canvas.drawCircle(r.centerX(), r.top + radius * 1.1f, radius, headGuess)
                    drawLabel(canvas, t.player, r.centerX() - radius, r.top)
                }
                continue
            }
            canvas.drawRect(r, head)
            canvas.drawCircle(r.centerX(), r.centerY(), stroke * 1.2f, headDot)
            drawLabel(canvas, t.player, r.left, r.top)
        }
    }

    /** The enemy's number on a chip in that enemy's own color, so several enemies are easy to
     *  tell apart at a glance. */
    private fun drawLabel(canvas: Canvas, player: Int, x: Float, y: Float) {
        val text = "#$player"
        labelBg.color = PLAYER_COLORS[player % PLAYER_COLORS.size]
        val w = label.measureText(text) + 8f
        val h = label.textSize + 6f
        canvas.drawRect(x, y - h, x + w, y, labelBg)
        canvas.drawText(text, x + 4f, y - 5f, label)
    }

    fun drawStatus(canvas: Canvas, text: String, x: Float, y: Float) {
        canvas.drawText(text, x, y, status)
    }

    private companion object {
        val PLAYER_COLORS = intArrayOf(
            Color.argb(210, 229, 57, 53),   // red
            Color.argb(210, 30, 136, 229),  // blue
            Color.argb(210, 67, 160, 71),   // green
            Color.argb(210, 245, 124, 0),   // orange
            Color.argb(210, 142, 36, 170),  // purple
            Color.argb(210, 0, 151, 167),   // teal
            Color.argb(210, 216, 27, 96),   // pink
            Color.argb(210, 93, 64, 55),    // brown
        )
    }
}
