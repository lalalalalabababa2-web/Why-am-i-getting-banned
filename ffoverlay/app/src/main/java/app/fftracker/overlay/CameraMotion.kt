package app.fftracker.overlay

import android.graphics.PointF
import java.nio.Buffer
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
 * the three patches' answers is used, so a running enemy in one patch can't fool it; flat patches
 * (sky, fog) and scene changes give no answer, and then the slide counts as zero.
 *
 * HUD buttons don't move when the camera turns and would pull the answer toward zero. So it learns
 * which spots never change while the picture moves (your HUD, wherever you put its buttons) and
 * leaves them out. On a recording from a Galaxy S24 FE this cut the miss while turning from 3.9 to
 * 2.5 pixels, against 10.4 with no correction (measured on standing bots, which slide exactly as
 * far as the camera turns).
 *
 * [onFrame] runs on the capture thread, on every frame the model takes and often enough between
 * them, up to every frame the screen sends (120 a second).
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
    private var prevGray = IntArray(0)
    private var rowPixels = IntArray(0)
    private var activity = FloatArray(0)  // how much each sampled spot changes while the picture moves
    private var keep = BooleanArray(0)    // false for spots that never change: the HUD
    private var haveActivity = false
    private var sinceMask = 0
    private var sampled = FloatArray(0)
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
        var remask = false
        if (havePrev) {
            learnStill()
            if (haveActivity && ++sinceMask >= MASK_EVERY) {
                sinceMask = 0
                updateMask()
                remask = true
            }
        }
        profiles(gray, cols, rows, colOk, rowOk)
        // Both frames must leave out the same spots to compare: redo the last one's profiles.
        if (remask) profiles(prevGray, prevCols, prevRows, prevColOk, prevRowOk)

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
        val g = prevGray; prevGray = gray; gray = g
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
        prevGray = IntArray(gw * gh)
        rowPixels = IntArray((gw - 1) * GRID + 1)
        activity = FloatArray(gw * gh)
        keep = BooleanArray(gw * gh) { true }
        haveActivity = false
        sinceMask = 0
        sampled = FloatArray((gw * gh + SAMPLE_EVERY - 1) / SAMPLE_EVERY)
        cols = Array(PATCHES) { FloatArray(bw) }
        rows = Array(PATCHES) { FloatArray(gh) }
        prevCols = Array(PATCHES) { FloatArray(bw) }
        prevRows = Array(PATCHES) { FloatArray(gh) }
        costs = FloatArray(2 * max(maxShift(bw), maxShift(gh)) + 1)
    }

    private fun sample(buf: ByteBuffer, rowStride: Int) {
        val d = buf.duplicate()
        rewind(d)
        val ib = d.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()  // bytes R,G,B,A -> one int a pixel
        val strideInts = rowStride / 4
        val span = (gw - 1) * GRID + 1
        var k = 0
        for (gy in 0 until gh) {
            // One bulk copy of the row's measured stretch, then plain array reads.
            (ib as Buffer).position((y0 + gy * GRID) * strideInts + x0)
            ib.get(rowPixels, 0, span)
            var at = 0
            for (gx in 0 until gw) {
                val v = rowPixels[at]
                gray[k++] = (v and 0xff) + ((v shr 7) and 0x1fe) + ((v shr 16) and 0xff)  // R + 2G + B
                at += GRID
            }
        }
    }

    /** Remembers how much each spot changed, over frames where the picture moved at all. */
    private fun learnStill() {
        val n = gray.size
        var total = 0L
        for (k in 0 until n) total += abs(gray[k] - prevGray[k])
        if (total.toFloat() / n <= MOVED) return
        if (!haveActivity) {
            for (k in 0 until n) activity[k] = abs(gray[k] - prevGray[k]).toFloat()
            haveActivity = true
            return
        }
        for (k in 0 until n) activity[k] += (abs(gray[k] - prevGray[k]) - activity[k]) * ACTIVITY_FOLLOW
    }

    /** Spots that change far less than the typical spot are HUD: leave them out. */
    private fun updateMask() {
        var m = 0
        var k = 0
        while (k < activity.size) {
            sampled[m++] = activity[k]
            k += SAMPLE_EVERY
        }
        java.util.Arrays.sort(sampled, 0, m)
        val still = sampled[m / 2] * STILL_SHARE
        for (i in activity.indices) keep[i] = activity[i] >= still
    }

    /** Column and row profiles of each patch of [g]; left-out spots count as the patch's average. */
    private fun profiles(
        g: IntArray, cols: Array<FloatArray>, rows: Array<FloatArray>, colOk: BooleanArray, rowOk: BooleanArray,
    ) {
        for (p in 0 until PATCHES) {
            val c = cols[p]
            val r = rows[p]
            val gx0 = p * bw
            var sum = 0L
            var cnt = 0
            for (gy in 0 until gh) {
                val base = gy * gw + gx0
                for (j in 0 until bw) if (keep[base + j]) { sum += g[base + j]; cnt++ }
            }
            val fill = if (cnt > 0) sum.toFloat() / cnt else 0f
            c.fill(0f)
            for (gy in 0 until gh) {
                var rowSum = 0f
                val base = gy * gw + gx0
                for (j in 0 until bw) {
                    val v = if (keep[base + j]) g[base + j].toFloat() else fill
                    c[j] += v
                    rowSum += v
                }
                r[gy] = rowSum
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
        const val GRID = 4           // sample every 4th pixel each way (as accurate as every 2nd)
        const val X0 = 0.15f         // the measured area, as screen shares: clear of the minimap,
        const val X1 = 0.85f         // the side buttons and your own character below it
        const val Y0 = 0.08f
        const val Y1 = 0.45f
        const val MIN_CONTRAST = 1.5f  // average brightness wiggle (R+2G+B scale) a patch needs
        const val GOOD = 0.5f        // a patch's answer counts if its best fit is twice the average
        const val SURE = 0.3f        // a lone patch's answer counts only if it's this clear
        const val AGREE = 2f         // two patches agree within this many grid steps
        const val MOVED = 2f         // average change per spot that means the picture moved
        const val ACTIVITY_FOLLOW = 0.125f
        const val STILL_SHARE = 0.25f  // a spot changing under a quarter as much as most is HUD
        const val MASK_EVERY = 5     // frames between HUD map updates
        const val SAMPLE_EVERY = 7   // the typical change is taken from every 7th spot
    }
}
