package app.fftracker.overlay

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/** A frame to follow enemies on: gray value (0..255) of pixel [x], [y]. */
abstract class Pixels {
    abstract val w: Int
    abstract val h: Int
    abstract fun gray(x: Int, y: Int): Float
}

/**
 * Follows one enemy from screen frame to screen frame by how they look (a MOSSE correlation
 * filter, Bolme et al. 2010). Between AI results, which come 3 to 15 times a second and late,
 * this measures where a running enemy actually went on every screen frame.
 *
 * The enemy's surroundings, [PAD] times their box, are sampled onto a small [pw] x [ph] grid. A
 * filter learned from it is matched against the same window in the next frame (moved first by the
 * camera turn), all in the frequency domain, so one match costs three small FFTs. The best match
 * is how far the enemy moved. The match is only trusted when its peak stands out clearly from the
 * rest ([PSR_MIN]); otherwise the window only moves with the camera.
 *
 * The filter adapts slowly ([ETA]) as the enemy turns and changes pose, and is learned afresh
 * whenever an AI result corrects the position ([relearn]).
 */
class Follower(private val pw: Int = 32, private val ph: Int = 64) {
    var cx = 0f
        private set
    var cy = 0f
        private set
    /** The last match's peak strength: high means sure. */
    var psr = 0f
        private set
    private var winW = 0f
    private var winH = 0f

    private val n = pw * ph
    private val fftW = Fft(pw)
    private val fftH = Fft(ph)
    private val window = FloatArray(n)
    private val gRe = FloatArray(n)
    private val gIm = FloatArray(n)
    private val aRe = FloatArray(n)
    private val aIm = FloatArray(n)
    private val b = FloatArray(n)
    private val fRe = FloatArray(n)
    private val fIm = FloatArray(n)
    private val xs = IntArray(pw)
    private val ys = IntArray(ph)

    init {
        for (y in 0 until ph) for (x in 0 until pw) window[y * pw + x] = hann(y, ph) * hann(x, pw)
        val mx = pw / 2
        val my = ph / 2
        for (y in 0 until ph) for (x in 0 until pw) {
            val dx = (x - mx).toFloat()
            val dy = (y - my).toFloat()
            gRe[y * pw + x] = exp(-(dx * dx + dy * dy) / (2f * SIGMA * SIGMA))
        }
        fft2(gRe, gIm, inverse = false)
    }

    /** Starts on [frame] with the enemy's box centered at [x], [y], [boxW] x [boxH] in size. */
    fun start(frame: Pixels, x: Float, y: Float, boxW: Float, boxH: Float) {
        cx = x
        cy = y
        winW = boxW * PAD
        winH = boxH * PAD
        relearn(frame)
    }

    /** Learns the enemy's look afresh where they are now on [frame]. */
    fun relearn(frame: Pixels) {
        sample(frame, cx, cy)
        for (i in 0 until n) {
            // A = G * conj(F), B = |F|^2 + lambda
            aRe[i] = gRe[i] * fRe[i] + gIm[i] * fIm[i]
            aIm[i] = gIm[i] * fRe[i] - gRe[i] * fIm[i]
            b[i] = fRe[i] * fRe[i] + fIm[i] * fIm[i] + LAMBDA
        }
        psr = 99f
    }

    /** Moves the position by [dx], [dy] without looking (an AI result's correction). */
    fun shift(dx: Float, dy: Float) {
        cx += dx
        cy += dy
    }

    /** Finds the enemy on [frame], first moved by the camera turn [guessX], [guessY] since the
     *  last frame. Returns whether the match was trusted. */
    fun step(frame: Pixels, guessX: Float, guessY: Float): Boolean {
        val x0 = cx + guessX
        val y0 = cy + guessY
        sample(frame, x0, y0)
        // Response = IFFT(A / B * F)
        for (i in 0 until n) {
            val hr = aRe[i] / b[i]
            val hi = aIm[i] / b[i]
            val r = hr * fRe[i] - hi * fIm[i]
            val m = hr * fIm[i] + hi * fRe[i]
            fRe[i] = r
            fIm[i] = m
        }
        fft2(fRe, fIm, inverse = true)
        val r = fRe
        var best = 0
        for (i in 1 until n) if (r[i] > r[best]) best = i
        val py = best / pw
        val px = best % pw
        val peak = r[best]
        // Peak to sidelobe ratio: the peak against everything outside 11 x 11 around it.
        val ya = maxOf(0, py - 5)
        val yb = minOf(ph, py + 6)
        val xa = maxOf(0, px - 5)
        val xb = minOf(pw, px + 6)
        var sum = 0.0
        var sum2 = 0.0
        var count = 0
        for (y in 0 until ph) for (x in 0 until pw) {
            if (y in ya until yb && x in xa until xb) continue
            val v = r[y * pw + x].toDouble()
            sum += v
            sum2 += v * v
            count++
        }
        val mean = sum / count
        val sd = sqrt(maxOf(0.0, sum2 / count - mean * mean))
        psr = ((peak - mean) / (sd + 1e-6)).toFloat()
        val sx = if (px in 1 until pw - 1) sub(r[best - 1], peak, r[best + 1]) else 0f
        val sy = if (py in 1 until ph - 1) sub(r[best - pw], peak, r[best + pw]) else 0f
        val moveX = (px + sx - pw / 2) * winW / pw
        val moveY = (py + sy - ph / 2) * winH / ph
        if (psr >= PSR_MIN) {
            cx = x0 + moveX
            cy = y0 + moveY
            // Adapt to the enemy's look at the new spot.
            sample(frame, cx, cy)
            for (i in 0 until n) {
                val ar = gRe[i] * fRe[i] + gIm[i] * fIm[i]
                val ai = gIm[i] * fRe[i] - gRe[i] * fIm[i]
                aRe[i] = ETA * ar + (1f - ETA) * aRe[i]
                aIm[i] = ETA * ai + (1f - ETA) * aIm[i]
                b[i] = ETA * (fRe[i] * fRe[i] + fIm[i] * fIm[i] + LAMBDA) + (1f - ETA) * b[i]
            }
            return true
        }
        cx = x0
        cy = y0
        return false
    }

    /** Samples the window around [x], [y] into [fRe] (log, zero mean, unit spread, tapered to
     *  the edges) and transforms it; [fIm] gets the imaginary part. */
    private fun sample(frame: Pixels, x: Float, y: Float) {
        val left = x - winW / 2
        val top = y - winH / 2
        for (i in 0 until pw) xs[i] = floor(left + (i + 0.5f) * winW / pw).toInt().coerceIn(0, frame.w - 1)
        for (j in 0 until ph) ys[j] = floor(top + (j + 0.5f) * winH / ph).toInt().coerceIn(0, frame.h - 1)
        var sum = 0.0
        for (j in 0 until ph) {
            val row = j * pw
            val sy = ys[j]
            for (i in 0 until pw) {
                val v = ln(1f + frame.gray(xs[i], sy))
                fRe[row + i] = v
                sum += v
            }
        }
        val mean = (sum / n).toFloat()
        var sum2 = 0.0
        for (i in 0 until n) {
            val d = fRe[i] - mean
            sum2 += d * d
        }
        val inv = 1f / (sqrt((sum2 / n).toFloat()) + 1e-5f)
        for (i in 0 until n) {
            fRe[i] = (fRe[i] - mean) * inv * window[i]
            fIm[i] = 0f
        }
        fft2(fRe, fIm, inverse = false)
    }

    /** 2D FFT in place, rows then columns (unscaled; the scale doesn't matter here). */
    private fun fft2(re: FloatArray, im: FloatArray, inverse: Boolean) {
        for (y in 0 until ph) fftW.run(re, im, y * pw, 1, inverse)
        for (x in 0 until pw) fftH.run(re, im, x, pw, inverse)
    }

    private companion object {
        const val PAD = 2f        // the window is this many times the enemy's box
        const val SIGMA = 2f      // width of the learned peak, in grid cells
        const val LAMBDA = 1e-2f
        const val ETA = 0.15f     // how fast the filter adapts to a new look
        const val PSR_MIN = 6f

        fun hann(i: Int, m: Int) = (0.5 - 0.5 * cos(2.0 * PI * i / (m - 1))).toFloat()

        /** Sub-cell offset of a peak from its two neighbors (a parabola through the three). */
        fun sub(a: Float, b: Float, c: Float): Float {
            val d = a - 2f * b + c
            return if (kotlin.math.abs(d) > 1e-9f) 0.5f * (a - c) / d else 0f
        }
    }
}

/** Radix-2 complex FFT of size [n] (a power of two), in place, over [n] elements [stride] apart. */
internal class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2.0 * PI * it / n).toFloat() }
    private val rev = IntArray(n)

    init {
        require(n >= 2 && n and (n - 1) == 0) { "FFT size must be a power of two" }
        var bits = 0
        while (1 shl bits < n) bits++
        for (i in 0 until n) {
            var r = 0
            for (k in 0 until bits) if (i and (1 shl k) != 0) r = r or (1 shl (bits - 1 - k))
            rev[i] = r
        }
    }

    fun run(re: FloatArray, im: FloatArray, off: Int, stride: Int, inverse: Boolean) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val a = off + i * stride
                val b = off + j * stride
                val tr = re[a]; re[a] = re[b]; re[b] = tr
                val ti = im[a]; im[a] = im[b]; im[b] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]
                    val wi = if (inverse) sinT[k * step] else -sinT[k * step]
                    val a = off + (start + k) * stride
                    val b = off + (start + k + half) * stride
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += size
            }
            size *= 2
        }
    }
}
