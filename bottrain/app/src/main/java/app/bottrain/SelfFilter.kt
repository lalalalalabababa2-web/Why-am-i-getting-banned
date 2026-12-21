package app.bottrain

import android.graphics.RectF
import kotlin.math.abs

/**
 * Drops your own character. The game's third-person camera keeps it in the same spot: centered at
 * 44.5% across, on the lower half of the screen. Measured on a Galaxy S24 FE: standing it is about
 * half the screen tall (center 70% down), crouched about 37%. So only a box that big, centered
 * within 5.5% of that line, counts as you; an enemy standing right next to you is smaller (a bot
 * beside you measured 28% tall) and is kept. Lying down or knocked, you are short and wide, low on
 * the screen. Looking up, the camera drops behind you: you get bigger, move left (to about 35%
 * across) and the screen's bottom edge cuts you off; nobody else is that close and that low.
 */
object SelfFilter {
    fun keep(dets: List<Det>, w: Int, h: Int): List<Det> {
        val self = dets.filter { it.cls == Detector.BODY && isSelfBody(it.box, w, h) }
        val selfBoxes = self.map { it.box }
        return dets.filter { d ->
            if (d.cls == Detector.BODY) return@filter d !in self
            val cx = d.box.centerX()
            val cy = d.box.centerY()
            val onSelf = selfBoxes.any { b ->
                cx in b.left..b.right && cy in b.top..(b.top + b.height() * 0.3f)
            }
            !onSelf && !isSelfHead(d.box, w, h)
        }
    }

    private fun isSelfBody(b: RectF, w: Int, h: Int): Boolean {
        val cx = b.centerX() / w
        val cy = b.centerY() / h
        val bw = b.width() / w
        val bh = b.height() / h
        val off = abs(cx - SELF_X)
        val upright = off <= 0.055f && cy in 0.52f..0.85f && bh >= 0.30f  // standing or crouched
        val lying = off <= 0.12f && cy >= 0.70f && bw >= 0.12f && bh in 0.08f..0.30f  // prone or knocked
        val lookingUp = b.bottom / h >= 0.93f && bh >= 0.40f && cx in 0.22f..0.56f  // cut off at the bottom
        return upright || lying || lookingUp
    }

    /** The head of your character, when the model finds the head but not the body. */
    private fun isSelfHead(b: RectF, w: Int, h: Int): Boolean {
        val cx = b.centerX() / w
        val cy = b.centerY() / h
        return abs(cx - SELF_X) <= 0.035f && cy in 0.40f..0.58f && b.height() / h >= 0.05f
    }

    private const val SELF_X = 0.445f  // your character's center, as a share of the screen width
}
