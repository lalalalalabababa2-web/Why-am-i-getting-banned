package app.fftracker.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Full-screen, see-through, untouchable view that draws the boxes over the game.
 *
 * It redraws on every screen refresh (60 or 120 times a second), not only when the model
 * finishes a frame, and each box stays on its enemy in between:
 *
 * - Camera turns: the model's box is moved by how far the picture slid since that frame was
 *   captured, measured on every captured frame by [camera]. This is what keeps boxes from
 *   trailing and snapping forward while you look around.
 * - The enemy's own running: the box is moved on by their speed for the time since the frame was
 *   captured, at most one model frame and 100 ms ahead (a guess, so it is kept short).
 * - The box on screen then glides toward that spot: its center within about [TAU_POS_MS], so it
 *   keeps up; its size more slowly, within about [TAU_SIZE_MS], since the model's box size wobbles
 *   a little from frame to frame while an enemy's real size on screen changes slowly. Changes
 *   under half a pixel are ignored, so a box on a standing enemy sits perfectly still.
 */
class OverlayView(
    context: Context,
    private val showBodies: Boolean,
    private val camera: CameraMotion? = null,
) : View(context) {
    private class Shown(var cx: Float, var cy: Float, var w: Float, var h: Float)

    private val painter = BoxPainter(resources.displayMetrics.density)
    private var tracks: List<Track> = emptyList()
    private val shown = HashMap<Int, Shown>()   // track id -> box on screen, in capture coordinates
    private var drawn: List<Track> = emptyList()
    private var sx = 1f
    private var sy = 1f
    private var status = ""
    private var capturedAt = 0L
    private var frameMs = 100f
    private var drawFps = 0f
    private var lastDrawAt = 0L
    private val camNow = PointF()
    private val camThen = PointF()

    /** Called once, on the first draw (the overlay is then really on screen). */
    var onFirstDraw: (() -> Unit)? = null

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

    /** Only the status line, e.g. while the AI starts. */
    fun setStatus(status: String) {
        this.status = status
        postInvalidateOnAnimation()
    }

    /** Overlay redraws per second, for the status line. */
    fun drawRate() = drawFps

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        onFirstDraw?.let { onFirstDraw = null; it() }
        val dt = if (lastDrawAt > 0) (now - lastDrawAt).coerceIn(1, 100) else 16
        if (lastDrawAt > 0) {
            val inst = 1000f / dt
            drawFps = if (drawFps == 0f) inst else drawFps * 0.95f + inst * 0.05f
        }
        lastDrawAt = now

        var slideX = 0f
        var slideY = 0f
        camera?.let {
            it.latest(camNow)
            it.shiftAt(capturedAt, camThen)
            slideX = camNow.x - camThen.x
            slideY = camNow.y - camThen.y
        }
        // The enemy's own running is guessed ahead for at most [MAX_AHEAD_MS]: when the AI is slow,
        // a longer guess drifts the box off the enemy (camera turns are measured, not guessed).
        val ahead = (min(now - capturedAt, MAX_AHEAD_MS) / frameMs).coerceIn(0f, MAX_AHEAD)
        val easePos = 1f - exp(-dt / TAU_POS_MS)
        val easeSize = 1f - exp(-dt / TAU_SIZE_MS)
        for (i in tracks.indices) {
            val t = tracks[i]
            val cx = t.box.centerX() + slideX + t.vx * ahead
            val cy = t.box.centerY() + slideY + t.vy * ahead
            val w = t.box.width()
            val h = t.box.height()
            var s = shown[t.id]
            if (s == null) {
                s = Shown(cx, cy, w, h)
                shown[t.id] = s
            } else {
                s.cx = glide(s.cx, cx, easePos)
                s.cy = glide(s.cy, cy, easePos)
                s.w = glide(s.w, w, easeSize)
                s.h = glide(s.h, h, easeSize)
            }
            drawn[i].box.set(s.cx - s.w / 2, s.cy - s.h / 2, s.cx + s.w / 2, s.cy + s.h / 2)
        }
        painter.draw(canvas, drawn, sx, sy, showBodies)
        val d = resources.displayMetrics.density
        painter.drawStatus(canvas, status, 48f * d, 20f * d)
        postInvalidateOnAnimation()  // keep drawing every refresh while the tracker runs
    }

    private fun glide(from: Float, to: Float, ease: Float): Float {
        val gap = to - from
        return if (abs(gap) < DEAD_PX) from else from + gap * ease
    }

    private companion object {
        const val MAX_AHEAD = 1f
        const val MAX_AHEAD_MS = 100L
        const val TAU_POS_MS = 30f
        const val TAU_SIZE_MS = 90f
        const val DEAD_PX = 0.5f   // capture pixels, about 1 screen pixel
    }
}
