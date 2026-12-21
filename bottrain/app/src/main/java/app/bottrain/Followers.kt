package app.bottrain

import android.graphics.PointF
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An AI box for [Followers]: track [id]'s box center and size in the frame the AI ran on.
 *  [fresh] is false for a track the AI didn't see this time (only kept, not corrected). */
class Anchor(
    val id: Int,
    val cls: Int,
    val cx: Float,
    val cy: Float,
    val w: Float,
    val h: Float,
    val fresh: Boolean,
)

/**
 * Keeps one [Follower] on each enemy the overlay shows, on every frame the screen sends (60 to
 * 70 a second), so a box moves with a running enemy between AI results instead of trailing them.
 *
 * - Runs on the capture thread, right after [camera] measured the frame: each follower first moves
 *   with the camera turn, then finds the enemy.
 * - Each AI result is late (it is for a frame captured earlier). It corrects each follower by how
 *   far off the follower was at that earlier frame, and the follower learns the enemy's look
 *   afresh at the corrected spot.
 * - The overlay and the tracker ask [moved]: how far an enemy went between two frames.
 *
 * Measured on gameplay footage (AI 5 times a second): running enemies are boxed 19 px from their
 * center on the median instead of 32 px with the last AI box moved by the camera and their speed.
 */
class Followers(private val camera: CameraMotion) {
    private class Entry(val f: Follower) {
        val ht = LongArray(HIST)
        val hx = FloatArray(HIST)
        val hy = FloatArray(HIST)
        var count = 0
        var head = 0
        var lost = 0  // frames in a row the match wasn't trusted

        fun add(t: Long, x: Float, y: Float) {
            ht[head] = t
            hx[head] = x
            hy[head] = y
            head = (head + 1) % HIST
            if (count < HIST) count++
        }

        /** Position at the newest frame at or before [t]. */
        fun at(t: Long, out: PointF): Boolean {
            for (k in 0 until count) {
                val i = (head - 1 - k + HIST) % HIST
                if (ht[i] <= t) {
                    out.set(hx[i], hy[i])
                    return true
                }
            }
            return false
        }

        fun latest(out: PointF): Boolean {
            if (count == 0) return false
            val i = (head - 1 + HIST) % HIST
            out.set(hx[i], hy[i])
            return true
        }

        fun shiftAll(dx: Float, dy: Float) {
            for (k in 0 until count) {
                val i = (head - 1 - k + HIST) % HIST
                hx[i] += dx
                hy[i] += dy
            }
        }
    }

    private val lock = Any()
    // Changed only by the capture thread, under [lock]; others read under [lock].
    private val entries = HashMap<Int, Entry>()
    private var pending: List<Anchor>? = null  // under [lock]
    private var pendingAt = 0L
    private val q = PointF()  // under [lock]
    private val q2 = PointF()

    // Capture thread only.
    private val pix = RgbaPixels()
    private val camNow = PointF()
    private val camLast = PointF()
    private val camThen = PointF()
    private val p = PointF()
    private var haveCamLast = false
    private var lastW = 0
    private var lastH = 0
    private val keep = HashSet<Int>()

    /** Model thread: the AI's boxes from the frame captured at [at]; replaces the last set. */
    fun anchor(list: List<Anchor>, at: Long) {
        synchronized(lock) {
            pending = list
            pendingAt = at
        }
    }

    /** Capture thread: follows every enemy on this frame (captured at [t]), right after
     *  [camera] measured it. */
    fun onFrame(buf: ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int, t: Long) {
        if (w != lastW || h != lastH) {
            synchronized(lock) { entries.clear() }
            lastW = w
            lastH = h
            haveCamLast = false
        }
        pix.set(buf, rowStride, pixelStride, w, h)
        camera.latest(camNow)
        val gx = if (haveCamLast) camNow.x - camLast.x else 0f
        val gy = if (haveCamLast) camNow.y - camLast.y else 0f
        camLast.set(camNow)
        haveCamLast = true

        for (e in entries.values) {
            e.lost = if (e.f.step(pix, gx, gy)) 0 else e.lost + 1
        }
        val list: List<Anchor>?
        val at: Long
        synchronized(lock) {
            for (e in entries.values) e.add(t, e.f.cx, e.f.cy)
            list = pending
            at = pendingAt
            pending = null
        }
        if (list != null) apply(list, at, t)
    }

    /** Capture thread: corrects, starts and drops followers for an AI result. */
    private fun apply(list: List<Anchor>, at: Long, t: Long) {
        camera.shiftAt(at, camThen)
        val slideX = camNow.x - camThen.x
        val slideY = camNow.y - camThen.y
        keep.clear()
        for (a in list) {
            val e = entries[a.id]
            if (!a.fresh) {
                if (e != null) keep.add(a.id)
                continue
            }
            val bw = maxOf(a.w, MIN_BOX)
            val bh = maxOf(a.h, MIN_BOX)
            if (e != null && e.at(at, p)) {
                // Off by this much at the frame the AI saw: move there and learn the look afresh.
                val ex = a.cx - p.x
                val ey = a.cy - p.y
                synchronized(lock) { e.shiftAll(ex, ey) }
                e.f.shift(ex, ey)
                e.f.start(pix, e.f.cx, e.f.cy, bw, bh)
                e.lost = 0
                keep.add(a.id)
            } else if (keep.size < MAX) {
                val f = Follower(32, if (a.cls == Detector.HEAD) 32 else 64)
                val x = a.cx + slideX
                val y = a.cy + slideY
                f.start(pix, x, y, bw, bh)
                val ne = Entry(f)
                ne.add(at, a.cx, a.cy)
                ne.add(t, x, y)
                synchronized(lock) { entries[a.id] = ne }
                keep.add(a.id)
            }
        }
        synchronized(lock) { entries.keys.retainAll(keep) }
    }

    /** How far enemy [id] moved on screen (camera turns included) from the frame captured at
     *  [from] to the one at [to] (the newest frame if 0); false if not followed, or lost. */
    fun moved(id: Int, from: Long, to: Long, out: PointF): Boolean = synchronized(lock) {
        val e = entries[id] ?: return false
        if (e.lost >= LOST) return false
        if (!e.at(from, q)) return false
        val ok = if (to == 0L) e.latest(q2) else e.at(to, q2)
        if (!ok) return false
        out.set(q2.x - q.x, q2.y - q.y)
        true
    }

    private class RgbaPixels : Pixels() {
        override var w = 0
        override var h = 0
        private var buf: ByteBuffer = ByteBuffer.allocate(4)
        private var rowStride = 0
        private var pixelStride = 4

        fun set(b: ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int) {
            buf = b.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            this.rowStride = rowStride
            this.pixelStride = pixelStride
            this.w = w
            this.h = h
        }

        /**
         * The screen capture includes this app's own overlay, so the window around an enemy holds
         * the box drawn on them. Left in, a follower partly learns that box, which moves with the
         * follower itself: it holds the follower back when the enemy runs and keeps it on an
         * empty wall after they're gone. A pixel in the boxes' red or green is read from a few
         * pixels beside it instead, off the drawn line.
         */
        override fun gray(x: Int, y: Int): Float {
            var v = buf.getInt(y * rowStride + x * pixelStride)
            if (drawn(v)) {
                for (k in STEP_X.indices) {
                    val xx = (x + STEP_X[k]).coerceIn(0, w - 1)
                    val yy = (y + STEP_Y[k]).coerceIn(0, h - 1)
                    val u = buf.getInt(yy * rowStride + xx * pixelStride)
                    if (!drawn(u)) { v = u; break }
                }
            }
            return 0.299f * (v and 0xff) + 0.587f * (v shr 8 and 0xff) + 0.114f * (v shr 16 and 0xff)
        }

        /** BoxPainter's red (255, 40, 40) or green (60, 220, 60), also half blended at the edges. */
        private fun drawn(v: Int): Boolean {
            val r = v and 0xff
            val g = v shr 8 and 0xff
            val b = v shr 16 and 0xff
            val red = r >= 170 && r - g >= 110 && r - b >= 110 && kotlin.math.abs(g - b) <= 24
            val green = g >= 150 && g - r >= 90 && g - b >= 90 && kotlin.math.abs(r - b) <= 24
            return red || green
        }

        private companion object {
            // Diagonal steps clear a line of either direction (lines are 2 to 4 capture pixels).
            val STEP_X = intArrayOf(5, -5, 5, -5, 9, -9)
            val STEP_Y = intArrayOf(5, 5, -5, -5, 9, -9)
        }
    }

    private companion object {
        const val HIST = 128      // frames of positions kept (about 2 s): AI results are late
        const val MAX = 6         // enemies followed at once
        const val LOST = 3        // frames of untrusted matches before the overlay stops using it
        const val MIN_BOX = 12f   // a tiny far-away box is followed with at least this window/2
    }
}
