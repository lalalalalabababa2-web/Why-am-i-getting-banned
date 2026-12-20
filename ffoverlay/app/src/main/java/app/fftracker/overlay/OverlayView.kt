package app.fftracker.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.exp

/**
 * Full-screen, see-through, untouchable view that draws the boxes over the game.
 *
 * It redraws on every screen refresh (60 or 120 times a second), not only when the model
 * finishes a frame, and each box glides instead of jumping:
 *
 * - Its target is where its enemy should be now: the model's box moved on by the enemy's speed
 *   for the time since that frame was captured (at most 1.5 model frames ahead).
 * - The box on screen eases toward that target every refresh, covering most of the gap in about
 *   [TAU_MS] milliseconds, so a new model result bends its path instead of making it snap, and the
 *   model's small frame-to-frame wobble is smoothed out.
 */
class OverlayView(context: Context, private val showBodies: Boolean) : View(context) {
    private val painter = BoxPainter(resources.displayMetrics.density)
    private var tracks: List<Track> = emptyList()
    private val shown = HashMap<Int, RectF>()   // track id -> box on screen, in capture coordinates
    private var drawn: List<Track> = emptyList()
    private var sx = 1f
    private var sy = 1f
    private var status = ""
    private var capturedAt = 0L
    private var frameMs = 100f
    private var drawFps = 0f
    private var lastDrawAt = 0L
    private val target = RectF()

    /** [tracks] are copies in capture coordinates from a frame captured at [capturedAt]
     *  (uptime ms); [frameMs] is the time between model results; [sx], [sy] scale to the screen. */
    fun show(tracks: List<Track>, capturedAt: Long, frameMs: Float, sx: Float, sy: Float, status: String) {
        this.tracks = tracks
        this.drawn = tracks.map { it.copy() }
        this.capturedAt = capturedAt
        this.frameMs = frameMs.coerceAtLeast(5f)
        this.sx = sx
        this.sy = sy
        this.status = status
        val ids = tracks.mapTo(HashSet()) { it.id }
        shown.keys.retainAll(ids)
        postInvalidateOnAnimation()
    }

    /** Overlay redraws per second, for the status line. */
    fun drawRate() = drawFps

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastDrawAt > 0) (now - lastDrawAt).coerceIn(1, 100) else 16
        if (lastDrawAt > 0) {
            val inst = 1000f / dt
            drawFps = if (drawFps == 0f) inst else drawFps * 0.95f + inst * 0.05f
        }
        lastDrawAt = now

        val ahead = ((now - capturedAt) / frameMs).coerceIn(0f, MAX_AHEAD)
        val ease = 1f - exp(-dt / TAU_MS)
        for (i in tracks.indices) {
            val t = tracks[i]
            target.set(t.box)
            target.offset(t.vx * ahead, t.vy * ahead)
            val box = shown[t.id]
            if (box == null) {
                shown[t.id] = RectF(target)
            } else {
                box.left += (target.left - box.left) * ease
                box.top += (target.top - box.top) * ease
                box.right += (target.right - box.right) * ease
                box.bottom += (target.bottom - box.bottom) * ease
            }
            drawn[i].box.set(shown.getValue(t.id))
        }
        painter.draw(canvas, drawn, sx, sy, showBodies)
        val d = resources.displayMetrics.density
        painter.drawStatus(canvas, status, 48f * d, 20f * d)
        postInvalidateOnAnimation()  // keep drawing every refresh while the tracker runs
    }

    private companion object {
        const val MAX_AHEAD = 1.5f
        const val TAU_MS = 45f
    }
}
