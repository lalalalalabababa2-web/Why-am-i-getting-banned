package app.bottrain

import android.graphics.PointF
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraMotionTest {
    private val w = 1280
    private val h = 576
    private val stride = w * 4 + 64  // ImageReader rows are often padded

    /** A wide world with blotches at three sizes (walls, crates, floor marks), not pixel noise. */
    private fun world(ww: Int, wh: Int, seed: Int): IntArray {
        val rnd = Random(seed)
        val out = IntArray(ww * wh)
        for (cell in intArrayOf(96, 24, 6)) {
            val cw = ww / cell + 2
            val ch = wh / cell + 2
            val v = IntArray(cw * ch) { rnd.nextInt(cell / 2 + 20) }
            for (y in 0 until wh) for (x in 0 until ww) out[y * ww + x] += v[(y / cell) * cw + x / cell]
        }
        return out
    }

    /** The screen at camera position [cx], [cy] in the world, with a HUD that never moves. */
    private fun frame(world: IntArray, ww: Int, cx: Int, cy: Int, buf: ByteBuffer) {
        for (y in 0 until h) for (x in 0 until w) {
            var g = world[(cy + y) * ww + cx + x].coerceIn(0, 255)
            val hud = (x in 330..400 && y in 150..220) || (x in 900..1000 && y in 60..90) || (y in 52..60 && x < 900)
            if (hud) g = 250
            val at = y * stride + x * 4
            buf.put(at, g.toByte()); buf.put(at + 1, g.toByte()); buf.put(at + 2, g.toByte()); buf.put(at + 3, -1)
        }
    }

    /**
     * A flick: the camera speeds up to 300 px a frame sideways (at 120 frames a second, a half
     * turn in a quarter second), holds, and stops, while drifting up and down. The measured slide
     * must follow it the whole way. Before the wider search, anything over 74 px a frame read as
     * no slide at all.
     */
    @Test
    fun followsAFastFlick() {
        val ww = 16000
        val wh = h + 400
        val world = world(ww, wh, 3)
        val buf = ByteBuffer.allocate(stride * h)
        val cam = CameraMotion()
        val out = PointF()
        var x = 200f
        var y = 200f
        var t = 1000L
        // First a slow look around, as in any match: it learns where the HUD is.
        repeat(40) {
            x += 6f
            y += if (it % 10 < 5) 2f else -2f
            t += 8
            frame(world, ww, x.toInt(), y.toInt(), buf)
            cam.onFrame(buf, stride, 4, w, h, t)
        }
        cam.latest(out)
        assertEquals("slow look (the first frames, before the HUD is learned, may miss)", -240f, out.x, 24f)
        val base = PointF().apply { this.x = out.x; this.y = out.y }
        val startX = x.toInt()
        val startY = y.toInt()
        var worst = 0f
        val speeds = FloatArray(60) { i ->
            when {
                i < 15 -> 20f * (i + 1)   // speeding up to 300
                i < 30 -> 300f
                i < 45 -> 300f - 20f * (i - 29)  // slowing down
                else -> 0f
            }
        }
        for ((i, v) in speeds.withIndex()) {
            x += v
            y += 12f * sin(i * 0.3f)
            t += 8
            frame(world, ww, x.toInt(), y.toInt(), buf)
            cam.onFrame(buf, stride, 4, w, h, t)
            cam.latest(out)
            out.x -= base.x
            out.y -= base.y
            // The picture slides the other way from the camera.
            val ex = abs(out.x + (x.toInt() - startX))
            val ey = abs(out.y + (y.toInt() - startY))
            worst = maxOf(worst, ex, ey)
        }
        cam.latest(out)
        out.x -= base.x
        out.y -= base.y
        assertEquals("sideways", -(x.toInt() - startX).toFloat(), out.x, 8f)
        assertEquals("up and down", -(y.toInt() - startY).toFloat(), out.y, 8f)
        assertTrue("worst miss on the way: $worst px", worst < 12f)
    }

    /** Standing still with the HUD on screen: no slide. */
    @Test
    fun stillMeansStill() {
        val ww = 2000
        val world = world(ww, h + 10, 5)
        val buf = ByteBuffer.allocate(stride * h)
        val cam = CameraMotion()
        val out = PointF()
        var t = 1000L
        repeat(20) {
            frame(world, ww, 100, 5, buf)
            cam.onFrame(buf, stride, 4, w, h, t)
            t += 8
        }
        cam.latest(out)
        assertEquals(0f, out.x, 0.5f)
        assertEquals(0f, out.y, 0.5f)
    }
}
