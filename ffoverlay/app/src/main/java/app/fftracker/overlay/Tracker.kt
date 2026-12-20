package app.fftracker.overlay

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * A tracked enemy part. [box] is in capture coordinates. [player] is the enemy's number: a
 * body's own ID, and for a head, the number of the body it sits on, so one enemy shows one number.
 */
class Track(val id: Int, val cls: Int, val box: RectF, var conf: Float, var player: Int = id) {
    var hits = 1
    var misses = 0
    var vx = 0f  // the enemy's own center movement per model frame, in capture pixels (camera
    var vy = 0f  // turns are measured apart, see [Tracker.update])
    internal var lastX = 0f  // box center before this frame's prediction
    internal var lastY = 0f

    fun copy() = Track(id, cls, RectF(box), conf, player).also {
        it.hits = hits; it.misses = misses; it.vx = vx; it.vy = vy
    }
}

/**
 * Follows every enemy on screen at once, each with its own number.
 *
 * - When you turn the camera, every track first slides by the measured camera turn, so it is
 *   looked for where the enemy now is on screen, and its speed is the enemy's own running.
 * - Each track remembers how fast it moves and is matched where it should be next, so a running
 *   enemy keeps their number.
 * - Matching is global: all track-detection pairs are ranked and the best are taken first, so
 *   two enemies that pass close to each other don't swap numbers.
 * - A small or fast box that no longer overlaps its last spot is still matched if it is close
 *   and about the same size.
 * - A track that isn't seen keeps moving for a few frames (behind a car, a tree, a wall) and gets
 *   its number back when it reappears. It is drawn for at most [SHOW_COAST] frames meanwhile.
 * - A box shows once it has been seen twice, which removes most one-frame false alarms; or at
 *   once, on the first frame, if the AI is sure of it, or if a head and a body were found
 *   together (two parts agreeing), so an enemy stepping out from behind a wall gets a box on the
 *   first AI frame that sees them, not the second.
 */
class Tracker {
    private val tracks = ArrayList<Track>()
    private var nextId = 1

    /**
     * [camDx], [camDy]: how far the picture slid since the last model frame (capture pixels).
     * [followed] gives how far the follower of the enemy with this track number saw them move
     * since the last model frame (camera turn included), if one did; a head on a body is asked
     * for with the body's number.
     */
    fun update(
        dets: List<Det>,
        camDx: Float = 0f,
        camDy: Float = 0f,
        followed: ((Int, PointF) -> Boolean)? = null,
    ): List<Track> {
        for (t in tracks) {  // where each enemy should be now
            t.lastX = t.box.centerX()
            t.lastY = t.box.centerY()
            val id = if (t.cls == Detector.HEAD) bodyOf(t)?.id ?: t.id else t.id
            if (followed != null && followed(id, moved)) t.box.offset(moved.x, moved.y)
            else t.box.offset(t.vx + camDx, t.vy + camDy)
        }

        val pairs = ArrayList<Triple<Track, Det, Float>>()
        for (t in tracks) for (d in dets) {
            if (t.cls != d.cls) continue
            val s = score(t.box, d.box)
            if (s > 0f) pairs.add(Triple(t, d, s))
        }
        pairs.sortByDescending { it.third }

        val usedT = HashSet<Track>()
        val usedD = HashSet<Det>()
        for ((t, d, _) in pairs) {
            if (t in usedT || d in usedD) continue
            usedT.add(t); usedD.add(d)
            // The enemy's own movement: the camera turn taken out.
            val mx = d.box.centerX() - t.lastX - camDx
            val my = d.box.centerY() - t.lastY - camDy
            t.vx = if (t.hits == 1) mx else t.vx + (mx - t.vx) * velFollow(t.vx, mx)
            t.vy = if (t.hits == 1) my else t.vy + (my - t.vy) * velFollow(t.vy, my)
            smooth(t.box, d.box)
            t.conf = d.conf
            t.hits++
            t.misses = 0
        }
        for (t in tracks) if (t !in usedT) {
            t.misses++
            t.vx *= COAST_DECAY
            t.vy *= COAST_DECAY
        }
        tracks.removeAll { it.misses > MAX_MISSES }
        for (d in dets) if (d !in usedD) {
            val id = nextId++
            tracks.add(Track(id, d.cls, RectF(d.box), d.conf))
        }

        linkHeadsToBodies()
        return tracks.filter { it.misses <= SHOW_COAST && (it.hits >= 2 || firstSure(it)) }
    }

    fun clear() = tracks.clear()

    private val moved = PointF()

    private fun bodyOf(head: Track): Track? =
        if (head.player == head.id) null
        else tracks.firstOrNull { it.cls == Detector.BODY && it.player == head.player }

    /** Whether a track seen only once may already show. */
    private fun firstSure(t: Track): Boolean {
        if (t.conf >= FIRST_SURE) return true
        if (t.conf < FIRST_PAIRED) return false
        return if (t.cls == Detector.HEAD) t.player != t.id
        else tracks.any { it.cls == Detector.HEAD && it.misses == 0 && it.player == t.player }
    }

    /** Gives each head its body's number. A body that was just found again takes back the
     *  number its head kept, so the enemy's number survives the body being lost for a moment. */
    private fun linkHeadsToBodies() {
        val bodies = tracks.filter { it.cls == Detector.BODY }
        for (h in tracks) {
            if (h.cls != Detector.HEAD) continue
            val hx = h.box.centerX()
            val hy = h.box.centerY()
            val body = bodies
                .filter { b -> hx in b.box.left..b.box.right && hy in b.box.top..(b.box.top + b.box.height() * 0.45f) }
                .minByOrNull { it.box.width() * it.box.height() } ?: continue
            val headNumberFree = bodies.none { it !== body && it.player == h.player }
            if (body.hits <= 2 && h.player != h.id && headNumberFree) {
                body.player = h.player
            }
            h.player = body.player
        }
    }

    /** How well detection box [d] continues track box [t]: overlap first, else closeness. */
    private fun score(t: RectF, d: RectF): Float {
        val overlap = iou(t, d)
        if (overlap >= MIN_IOU) return overlap
        val ta = t.width() * t.height()
        val da = d.width() * d.height()
        if (ta <= 0f || da <= 0f) return 0f
        val ratio = da / ta
        if (ratio < 0.4f || ratio > 2.5f) return 0f
        val reach = max(max(t.width(), t.height()), max(d.width(), d.height())) * 0.8f
        val dist = hypot(d.centerX() - t.centerX(), d.centerY() - t.centerY())
        // Always below MIN_IOU, so a real overlap wins over closeness.
        return if (dist < reach) MIN_IOU * (1f - dist / reach) else 0f
    }

    /** Speeding up is followed gently, since one noisy frame shouldn't fling the box ahead;
     *  slowing down or turning back is followed fast, so the box doesn't overshoot a stop. */
    private fun velFollow(v: Float, m: Float) =
        if (m * v < 0f || abs(m) < abs(v)) VEL_FOLLOW_SLOWING else VEL_FOLLOW

    private fun smooth(old: RectF, new: RectF) {
        old.left += (new.left - old.left) * FOLLOW
        old.top += (new.top - old.top) * FOLLOW
        old.right += (new.right - old.right) * FOLLOW
        old.bottom += (new.bottom - old.bottom) * FOLLOW
    }

    private companion object {
        const val MIN_IOU = 0.15f
        const val MAX_MISSES = 10    // frames a lost enemy keeps its number
        const val SHOW_COAST = 2     // frames a lost enemy is still drawn where it's heading
        const val FOLLOW = 0.7f      // how far a box moves toward the new detection each frame
        const val VEL_FOLLOW = 0.35f
        const val VEL_FOLLOW_SLOWING = 0.8f
        const val COAST_DECAY = 0.7f
        const val FIRST_SURE = 0.55f    // shown on the first frame alone
        const val FIRST_PAIRED = 0.4f   // shown on the first frame when head and body agree
    }
}
