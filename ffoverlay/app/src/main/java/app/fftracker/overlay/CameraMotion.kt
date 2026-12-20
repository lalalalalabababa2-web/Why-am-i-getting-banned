package app.fftracker.overlay

import android.graphics.PointF
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Measures how far the picture slid between captured frames. When you turn the camera, the whole
 * world slides across the screen by about the same amount, and the AI only sees a new frame every
 * 50-70 ms. The overlay moves each box by this measured slide in between, so a box stays on its
 * enemy while you look around instead of trailing behind and snapping forward (the shake).
 *
 * How: three patches of the upper-middle screen (above your character, clear of most of the HUD)
 * are each boiled down to two brightness profiles, one value per pixel column and one per row. The
 * shift that best lines up this frame's profiles with the last frame's is the slide. The middle of
 * the three patches' answers is used, so a HUD button or a running enemy in one patch can't fool
 * it; flat patches (sky, fog) and scene changes give no answer, and then the slide counts as zero.
 *
 * [onFrame] runs on the capture thread for every captured frame and takes about a millisecond.
 * [shiftAt], [latest] and [reset] can be called from any thread.
 */
class CameraMotion {
    private val lock = Any()
    private val times = LongArray(RING)
    private val xs = FloatArray(RING)
    private val ys = FloatArray(RING)
    private var count = 0
    private var head = 0  // next slot to write

    @Volatile private var resetAsked = false
    private var cumX = 0f
    private var cumY = 0f

    private var lastW = 0
    private var lastH = 0
    private var x0 = 0
    private var y0 = 0
    private var gw = 0    // sampled grid size
    private var gh = 0
    private var bw = 0    // grid columns per patch
    private var gray = IntArray(0)
    private var cols = Array(PATCHES) { FloatArray(0) }
    private var rows = Array(PATCHES) { FloatArray(0) }
    private var prevCols = Array(PATCHES) { FloatArray(0) }
    private var prevRows = Array(PATCHES) { FloatArray(0) }
    private val colOk = BooleanArray(PATCHES)
    private val rowOk = BooleanArray(PATCHES)
    private val prevColOk = BooleanArray(PATCHES)
    private val prevRowOk = BooleanArray(PATCHES)
    private var havePrev = false
    private var costs = FloatArray(0)
    private var quality = 1f
    private val dx = FloatArray(PATCHES)
    private val qx = FloatArray(PATCHES)
    private val dy = FloatArray(PATCHES)
    private val qy = FloatArray(PATCHES)
    private val pick = FloatArray(PATCHES)
    private val pickQ = FloatArray(PATCHES)

    /** Forget all motion, e.g. after the screen rotated. */
    fun reset() {
        resetAsked = true
    }

    /**
     * One captured frame: RGBA pixels in [buf] (as an ImageReader plane gives them; its position
     * is not changed), [timeMs] the uptime used as that frame's capture time everywhere else.
     */
    fun onFrame(buf: ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int, timeMs: Long) {
        if (pixelStride != 4 || w < 64 || h < 64) return
        if (resetAsked) {
            resetAsked = false
            havePrev = false
            cumX = 0f
            cumY = 0f
            synchronized(lock) { count = 0; head = 0 }
        }
        if (w != lastW || h != lastH) {
            resize(w, h)
            havePrev = false
        }
        sample(buf, rowStride)

        var sx = 0f
        var sy = 0f
        if (havePrev) {
            for (p in 0 until PATCHES) {
                dx[p] = match(prevCols[p], cols[p], prevColOk[p] && colOk[p])
                qx[p] = quality
                dy[p] = match(prevRows[p], rows[p], prevRowOk[p] && rowOk[p])
                qy[p] = quality
            }
            sx = combine(dx, qx) * GRID
            sy = combine(dy, qy) * GRID
        }
        var t = prevCols; prevCols = cols; cols = t
        t = prevRows; prevRows = rows; rows = t
        colOk.copyInto(prevColOk)
        rowOk.copyInto(prevRowOk)
        havePrev = true

        cumX += sx
        cumY += sy
        synchronized(lock) {
            times[head] = timeMs
            xs[head] = cumX
            ys[head] = cumY
            head = (head + 1) % RING
            if (count < RING) count++
        }
    }

    /** Total slide (capture pixels) at the newest frame captured at or before [timeMs]. */
    fun shiftAt(timeMs: Long, out: PointF) {
        synchronized(lock) {
            if (count == 0) { out.set(0f, 0f); return }
            var i = (head - 1 + RING) % RING
            var n = 1
            while (times[i] > timeMs && n < count) {
                i = (i - 1 + RING) % RING
                n++
            }
            out.set(xs[i], ys[i])  // older than all kept frames: the oldest is the best guess
        }
    }

    /** Total slide at the newest measured frame. */
    fun latest(out: PointF) {
        synchronized(lock) {
            if (count == 0) { out.set(0f, 0f); return }
            val i = (head - 1 + RING) % RING
            out.set(xs[i], ys[i])
        }
    }

    private fun resize(w: Int, h: Int) {
        lastW = w
        lastH = h
        x0 = (w * X0).toInt()
        y0 = (h * Y0).toInt()
        gw = ((w * X1).toInt() - x0) / GRID / PATCHES * PATCHES
        gh = ((h * Y1).toInt() - y0) / GRID
        bw = gw / PATCHES
        gray = IntArray(gw * gh)
        cols = Array(PATCHES) { FloatArray(bw) }
        rows = Array(PATCHES) { FloatArray(gh) }
        prevCols = Array(PATCHES) { FloatArray(bw) }
        prevRows = Array(PATCHES) { FloatArray(gh) }
        costs = FloatArray(2 * max(maxShift(bw), maxShift(gh)) + 1)
    }

    private fun sample(buf: ByteBuffer, rowStride: Int) {
        val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)  // bytes R,G,B,A
        var k = 0
        for (gy in 0 until gh) {
            var at = (y0 + gy * GRID) * rowStride + x0 * 4
            for (gx in 0 until gw) {
                val v = b.getInt(at)
                gray[k++] = (v and 0xff) + ((v shr 7) and 0x1fe) + ((v shr 16) and 0xff)  // R + 2G + B
                at += GRID * 4
            }
        }
        for (p in 0 until PATCHES) {
            val c = cols[p]
            val r = rows[p]
            c.fill(0f)
            val gx0 = p * bw
            for (gy in 0 until gh) {
                var rowSum = 0
                val base = gy * gw + gx0
                for (j in 0 until bw) {
                    val g = gray[base + j]
                    c[j] += g.toFloat()
                    rowSum += g
                }
                r[gy] = rowSum.toFloat()
            }
            colOk[p] = flatten(c, gh)
            rowOk[p] = flatten(r, bw)
        }
    }

    /** Turns sums of [n] samples into mean-free averages; false if the patch is too flat to use. */
    private fun flatten(a: FloatArray, n: Int): Boolean {
        var mean = 0f
        for (v in a) mean += v
        mean /= a.size
        var dev = 0f
        val inv = 1f / n
        for (i in a.indices) {
            a[i] = (a[i] - mean) * inv
            dev += abs(a[i])
        }
        return dev / a.size >= MIN_CONTRAST
    }

    /**
     * Shift in grid steps that best maps [prev] onto [cur] (cur[i] = prev[i - s]), refined between
     * steps. Leaves in [quality] the best mismatch over the average one: small means sure.
     */
    private fun match(prev: FloatArray, cur: FloatArray, usable: Boolean): Float {
        quality = 1f
        if (!usable) return 0f
        val n = cur.size
        val m = maxShift(n)
        var best = Float.MAX_VALUE
        var bestS = 0
        var sum = 0f
        for (s in -m..m) {
            val i0 = max(0, s)
            val i1 = min(n, n + s)
            var c = 0f
            for (i in i0 until i1) c += abs(cur[i] - prev[i - s])
            c /= (i1 - i0)
            costs[s + m] = c
            sum += c
            if (c < best) { best = c; bestS = s }
        }
        if (bestS == -m || bestS == m) return 0f  // moved further than we search: no answer
        val mean = sum / (2 * m + 1)
        if (mean <= 0f) return 0f
        quality = best / mean
        val a = costs[bestS + m - 1]
        val c = costs[bestS + m + 1]
        val den = a - 2 * best + c
        val sub = if (den > 1e-6f) (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) else 0f
        return bestS + sub
    }

    /** The patches' agreed shift: the middle of three, the mean of two that agree, else zero. */
    private fun combine(d: FloatArray, q: FloatArray): Float {
        var n = 0
        for (p in 0 until PATCHES) if (q[p] < GOOD) { pick[n] = d[p]; pickQ[n] = q[p]; n++ }
        return when (n) {
            3 -> {
                val a = pick[0]; val b = pick[1]; val c = pick[2]
                max(min(a, b), min(max(a, b), c))
            }
            2 -> if (abs(pick[0] - pick[1]) <= AGREE) (pick[0] + pick[1]) / 2f else 0f
            1 -> if (pickQ[0] < SURE) pick[0] else 0f
            else -> 0f
        }
    }

    private fun maxShift(n: Int) = n / 4

    private companion object {
        const val RING = 128         // about 1-2 s of frames
        const val PATCHES = 3
        const val GRID = 2           // sample every 2nd pixel each way
        const val X0 = 0.15f         // the measured area, as screen shares: clear of the minimap,
        const val X1 = 0.85f         // the side buttons and your own character below it
        const val Y0 = 0.08f
        const val Y1 = 0.45f
        const val MIN_CONTRAST = 1.5f  // average brightness wiggle (R+2G+B scale) a patch needs
        const val GOOD = 0.5f        // a patch's answer counts if its best fit is twice the average
        const val SURE = 0.3f        // a lone patch's answer counts only if it's this clear
        const val AGREE = 2f         // two patches agree within this many grid steps
    }
}
