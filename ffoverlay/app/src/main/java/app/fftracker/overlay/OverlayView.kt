package app.fftracker.overlay

import android.content.Context
import android.graphics.Canvas
import android.view.View

/** Full-screen, see-through, untouchable view that draws the boxes over the game. */
class OverlayView(context: Context, private val showBodies: Boolean) : View(context) {
    private val painter = BoxPainter(resources.displayMetrics.density)
    private var tracks: List<Track> = emptyList()
    private var sx = 1f
    private var sy = 1f
    private var status = ""

    /** [tracks] are copies in capture coordinates; [sx], [sy] scale them to the screen. */
    fun show(tracks: List<Track>, sx: Float, sy: Float, status: String) {
        this.tracks = tracks
        this.sx = sx
        this.sy = sy
        this.status = status
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        painter.draw(canvas, tracks, sx, sy, showBodies)
        val d = resources.displayMetrics.density
        painter.drawStatus(canvas, status, 48f * d, 20f * d)
    }
}
