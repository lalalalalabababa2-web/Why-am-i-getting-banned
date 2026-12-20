package app.fftracker.overlay

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowerTest {
    private class Gray(override val w: Int, override val h: Int, val px: ByteArray, val off: Int = 0) : Pixels() {
        override fun gray(x: Int, y: Int) = (px[off + y * w + x].toInt() and 0xff).toFloat()
    }

    /** A figure with blotchy texture (like clothes and skin, not pixel noise) running 4 px a
     *  frame across a blotchy background, 30 frames. */
    @Test
    fun followsARunner() {
        val w = 640
        val h = 360
        val rnd = Random(7)
        val bgCells = Array(h / 8 + 1) { IntArray(w / 8 + 1) { 40 + rnd.nextInt(80) } }
        val bg = ByteArray(w * h) { bgCells[it / w / 8][it % w / 8].toByte() }
        val cells = Array(10) { IntArray(5) { 130 + rnd.nextInt(120) } }
        val figure = Array(80) { y -> IntArray(40) { x -> cells[y / 8][x / 8] } }
        fun frame(fx: Int, fy: Int): Gray {
            val px = bg.copyOf()
            for (y in 0 until 80) for (x in 0 until 40) px[(fy + y) * w + fx + x] = figure[y][x].toByte()
            return Gray(w, h, px)
        }
        val f = Follower()
        var fx = 100
        val fy = 140
        f.start(frame(fx, fy), fx + 20f, fy + 40f, 40f, 80f)
        repeat(30) {
            fx += 4
            assertTrue("lost the runner at frame $it", f.step(frame(fx, fy), 0f, 0f))
        }
        // 120 px of running with no AI result to correct it: within 6 px (the window is sampled
        // every 2.5 px, so it lags a little; in the app each AI result corrects it).
        assertEquals(fx + 20f, f.cx, 6f)
        assertEquals(fy + 40f, f.cy, 2f)
    }

    /** The same answers as the Python version the design was measured with, on real footage
     *  (a file written by the measuring script; skipped when it isn't there). */
    @Test
    fun matchesThePrototype() {
        val path = System.getenv("FOLLOW_PARITY") ?: return
        val bytes = File(path).readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val w = bb.int
        val h = bb.int
        val count = bb.int
        val box = FloatArray(4) { bb.float }
        val framesAt = bb.position()
        bb.position(framesAt + w * h * count)
        val f = Follower()
        f.start(Gray(w, h, bytes, framesAt), (box[0] + box[2]) / 2, (box[1] + box[3]) / 2, box[2] - box[0], box[3] - box[1])
        var worst = 0f
        for (i in 1 until count) {
            f.step(Gray(w, h, bytes, framesAt + i * w * h), 0f, 0f)
            val x = bb.float
            val y = bb.float
            val psr = bb.float
            worst = maxOf(worst, hypot(f.cx - x, f.cy - y))
            println("frame $i  kotlin %.2f %.2f psr %.1f  python %.2f %.2f psr %.1f".format(f.cx, f.cy, f.psr, x, y, psr))
            assertEquals("psr at frame $i", psr, f.psr, maxOf(0.5f, psr * 0.02f))
        }
        println("worst position difference %.3f px".format(worst))
        // Speed once the JIT has warmed up, as on the phone after a few seconds.
        val g = Gray(w, h, bytes, framesAt)
        repeat(300) { f.step(g, 0f, 0f) }
        val t1 = System.nanoTime()
        repeat(500) { f.step(g, 0f, 0f) }
        println("%.3f ms a step (warmed up, this machine)".format((System.nanoTime() - t1) / 1e6 / 500))
        assertTrue("positions differ by $worst px", worst < 0.5f)
    }
}
