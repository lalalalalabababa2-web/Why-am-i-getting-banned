package app.bottrain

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
 * How: the upper-middle screen (above your character, clear of most of the HUD) is boiled down to
 * brightness profiles, one value per pixel column and one per row. Each of three side-by-side
 * patches of this frame's column profile is looked for in the last frame's whole profile; the
 * middle of the three answers is the sideways slide, so a running enemy in one patch can't fool
 * it. The up-down slide is measured the same way on the rows, over the columns both frames show.
 * Flat patches (sky, fog) and scene changes give no answer, and then the slide counts as zero.
 *
 * Fast swipes: the search reaches a quarter of the measured width either way (about 220 pixels
 * of a 1280-wide capture) from no slide, and as far again around the slide the last frames'
 * speed predicts, up to 530 pixels a frame sideways. Before, each patch only searched itself, a
 * quarter of its own width (74 pixels): a quick flick slid further than that between two frames,
 * the slide counted as zero, and the boxes stayed behind on the walls.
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
    private var curCols = FloatArray(0)   // column profiles of this frame and the last
    private var prevCols = FloatArray(0)
    private var curRows = FloatArray(0)
    private var prevRows = FloatArray(0)
    private var havePrev = false
    private var lastTime = 0L
    private var vx = 0f   // last measured slide speed, grid steps per ms
    private var vy = 0f
    private var costs = FloatArray(0)
    private var quality = 1f
    private val dx = FloatArray(PATCHES + 1)  // the patches' answers, then the whole stretch's
    private val qx = FloatArray(PATCHES + 1)
    private val dy = FloatArray(PATCHES + 1)
    private val qy = FloatArray(PATCHES + 1)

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
            vx = 0f
            vy = 0f
            cumX = 0f
            cumY = 0f
            synchronized(lock) { count = 0; head = 0 }
        }
        if (w != lastW || h != lastH) {
            resize(w, h)
            havePrev = false
        }
        sample(buf, rowStride)
        if (havePrev) {
            learnStill()
            if (haveActivity && ++sinceMask >= MASK_EVERY) {
                sinceMask = 0
                updateMask()
            }
        }

        var sx = 0f
        var sy = 0f
        if (havePrev) {
            val dt = (timeMs - lastTime).coerceIn(1L, 100L).toFloat()
            val mx = measureX(vx * dt)
            val my = if (mx.isNaN()) Float.NaN else measureY(Math.round(mx), vy * dt)
            if (mx.isNaN()) vx *= 0.5f else { sx = mx * GRID; vx = mx / dt }
            if (my.isNaN()) vy *= 0.5f else { sy = my * GRID; vy = my / dt }
        }
        val g = prevGray; prevGray = gray; gray = g
        havePrev = true
        lastTime = timeMs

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
            if (count == 0) { out.x = 0f; out.y = 0f; return }
            var i = (head - 1 + RING) % RING
            var n = 1
            while (times[i] > timeMs && n < count) {
                i = (i - 1 + RING) % RING
                n++
            }
            out.x = xs[i]  // older than all kept frames: the oldest is the best guess
            out.y = ys[i]
        }
    }

    /** Total slide at the newest measured frame. */
    fun latest(out: PointF) {
        synchronized(lock) {
            if (count == 0) { out.x = 0f; out.y = 0f; return }
            val i = (head - 1 + RING) % RING
            out.x = xs[i]
            out.y = ys[i]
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
        curCols = FloatArray(gw)
        prevCols = FloatArray(gw)
        curRows = FloatArray(gh)
        prevRows = FloatArray(gh)
        costs = FloatArray(2 * gw + 3)
        vx = 0f
        vy = 0f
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

    /** Mean brightness of the kept spots of [g]: left-out spots count as this. */
    private fun fillOf(g: IntArray): Float {
        var sum = 0L
        var cnt = 0
        for (k in g.indices) if (keep[k]) { sum += g[k]; cnt++ }
        return if (cnt > 0) sum.toFloat() / cnt else 0f
    }

    /** Average of each grid column of [g] (all rows) into [out]. */
    private fun columns(g: IntArray, out: FloatArray) {
        val fill = fillOf(g)
        out.fill(0f)
        for (gy in 0 until gh) {
            val base = gy * gw
            for (x in 0 until gw) out[x] += if (keep[base + x]) g[base + x].toFloat() else fill
        }
        val inv = 1f / gh
        for (x in 0 until gw) out[x] *= inv
    }

    /** Average of each grid row of [g] over columns [x0] until [x1] into [out]. */
    private fun rowsOf(g: IntArray, x0: Int, x1: Int, out: FloatArray) {
        val fill = fillOf(g)
        val inv = 1f / (x1 - x0)
        for (gy in 0 until gh) {
            val base = gy * gw
            var sum = 0f
            for (x in x0 until x1) sum += if (keep[base + x]) g[base + x].toFloat() else fill
            out[gy] = sum * inv
        }
    }

    /**
     * The sideways slide in grid steps (NaN: no answer). Each patch of this frame's columns is
     * looked for in the whole of the last frame's, around no slide and around [predicted].
     */
    private fun measureX(predicted: Float): Float {
        columns(gray, curCols)
        columns(prevGray, prevCols)
        val m = gw / 4
        val limit = (gw * 0.6f).toInt()
        val p = Math.round(predicted)
        val s0 = max(-limit, min(-m, p - m))
        val s1 = min(limit, max(m, p + m))
        for (k in 0 until PATCHES) {
            dx[k] = match(prevCols, curCols, k * bw, (k + 1) * bw, s0, s1, (bw * 0.6f).toInt())
            qx[k] = quality
        }
        dx[PATCHES] = match(prevCols, curCols, 0, gw, s0, s1, (gw * 0.35f).toInt())
        qx[PATCHES] = quality
        return combine(dx, qx)
    }

    /**
     * The up-down slide in grid steps (NaN: no answer), on the columns both frames show once
     * slid sideways by [sx] steps, cut into three strips. Searched around no slide and [predicted].
     */
    private fun measureY(sx: Int, predicted: Float): Float {
        val a = max(0, sx)
        val b = min(gw, gw + sx)
        val len = (b - a) / PATCHES
        if (len < 8) return Float.NaN
        val m = gh / 4
        val limit = gh / 2
        val p = Math.round(predicted)
        val s0 = max(-limit, min(-m, p - m))
        val s1 = min(limit, max(m, p + m))
        for (k in 0 until PATCHES) {
            val c0 = a + k * len
            rowsOf(gray, c0, c0 + len, curRows)
            rowsOf(prevGray, c0 - sx, c0 + len - sx, prevRows)
            dy[k] = match(prevRows, curRows, 0, gh, s0, s1, (gh * 0.5f).toInt())
            qy[k] = quality
        }
        rowsOf(gray, a, b, curRows)
        rowsOf(prevGray, a - sx, b - sx, prevRows)
        dy[PATCHES] = match(prevRows, curRows, 0, gh, s0, s1, (gh * 0.5f).toInt())
        qy[PATCHES] = quality
        return combine(dy, qy)
    }

    /**
     * Shift s in [s0]..[s1] that best maps the last frame's profile [prev] onto [cur]'s stretch
     * [i0] until [i1] (cur[i] = prev[i - s]), refined between steps; NaN if the stretch is flat,
     * the best fit is at the edge of the search (it moved further) or no shift overlaps enough.
     * Each compared stretch has its own average taken off, so a brightness change doesn't count.
     * Leaves in [quality] the best mismatch over the average one: small means sure.
     */
    private fun match(prev: FloatArray, cur: FloatArray, i0: Int, i1: Int, s0: Int, s1: Int, minOverlap: Int): Float {
        quality = 1f
        var mean = 0f
        for (i in i0 until i1) mean += cur[i]
        mean /= (i1 - i0)
        var dev = 0f
        for (i in i0 until i1) dev += abs(cur[i] - mean)
        if (dev / (i1 - i0) < MIN_CONTRAST) return Float.NaN
        var best = Float.MAX_VALUE
        var bestS = Int.MIN_VALUE
        var sum = 0f
        var counted = 0
        for (s in s0..s1) {
            val a = max(i0, s)              // prev[i - s] needs 0 <= i - s < prev.size
            val b = min(i1, prev.size + s)
            if (b - a < minOverlap) { costs[s - s0] = Float.NaN; continue }
            var mc = 0f
            var mp = 0f
            for (i in a until b) { mc += cur[i]; mp += prev[i - s] }
            val off = (mc - mp) / (b - a)
            var c = 0f
            for (i in a until b) c += abs(cur[i] - prev[i - s] - off)
            c /= (b - a)
            costs[s - s0] = c
            sum += c
            counted++
            if (c < best) { best = c; bestS = s }
        }
        if (bestS == Int.MIN_VALUE || counted < 3) return Float.NaN
        val left = if (bestS > s0) costs[bestS - 1 - s0] else Float.NaN
        val right = if (bestS < s1) costs[bestS + 1 - s0] else Float.NaN
        if (left.isNaN() || right.isNaN()) return Float.NaN  // at the edge: moved further than searched
        val avg = sum / counted
        if (avg <= 0f) return Float.NaN
        quality = best / avg
        val den = left - 2 * best + right
        val sub = if (den > 1e-6f) (0.5f * (left - right) / den).coerceIn(-0.5f, 0.5f) else 0f
        return bestS + sub
    }

    /**
     * The agreed shift of the three patches and the whole stretch (last in [d]): the middle of
     * the largest group of sure answers within [AGREE] of each other, if two or more agree; a
     * lone answer only if it is very clear. A fast flick pushes one edge patch out of view, and a
     * running enemy can pull one patch off, so it takes two that agree, not all.
     */
    private fun combine(d: FloatArray, q: FloatArray): Float {
        var bestN = 0
        var bestMid = Float.NaN
        for (i in d.indices) {
            if (d[i].isNaN() || q[i] >= GOOD) continue
            var n = 0
            var sum = 0f
            for (j in d.indices) {
                if (d[j].isNaN() || q[j] >= GOOD || abs(d[j] - d[i]) > AGREE) continue
                n++
                sum += d[j]
            }
            if (n > bestN) { bestN = n; bestMid = sum / n }
        }
        if (bestN >= 2) return bestMid
        var lone = Float.NaN
        var loneQ = SURE
        for (i in d.indices) if (!d[i].isNaN() && q[i] < loneQ) { lone = d[i]; loneQ = q[i] }
        return lone
    }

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
