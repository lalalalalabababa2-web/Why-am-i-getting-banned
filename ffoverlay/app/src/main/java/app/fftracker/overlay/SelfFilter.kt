package app.fftracker.overlay

import android.graphics.RectF

/**
 * Drops your own character. Free Fire's third-person camera keeps it in the same spot: centered a
 * little left of the middle, standing on the lower half of the screen, about half the screen tall
 * (on a Galaxy S24 FE: x 0.40-0.49, y 0.46-0.95). An enemy that big in exactly that spot would be
 * behind your character anyway.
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
        val standing = cx in 0.34f..0.54f && cy in 0.45f..0.88f && bh >= 0.25f
        val lowDown = cx in 0.30f..0.58f && cy in 0.60f..0.92f && bh >= 0.12f && bw >= 0.12f  // crouched or prone
        return standing || lowDown
    }

    /** The head of your character, when the model finds the head but not the body. */
    private fun isSelfHead(b: RectF, w: Int, h: Int): Boolean {
        val cx = b.centerX() / w
        val cy = b.centerY() / h
        return cx in 0.37f..0.52f && cy in 0.38f..0.62f && b.height() / h >= 0.045f
    }
}
