package app.fftracker.overlay

import android.graphics.RectF

/** A tracked enemy part. [box] is in capture coordinates. */
class Track(val id: Int, val cls: Int, val box: RectF, var conf: Float) {
    var hits = 1
    var misses = 0
}

/**
 * Keeps an ID on each enemy across frames: each new detection is matched to the track of the
 * same class it overlaps most. Boxes are smoothed so they don't jitter, a track survives a few
 * missed frames, and a box only shows once it has been seen twice (or once with high confidence),
 * which removes most one-frame false alarms.
 */
class Tracker {
    private val tracks = ArrayList<Track>()
    private var nextId = 1

    fun update(dets: List<Det>): List<Track> {
        val unmatched = dets.sortedByDescending { it.conf }.toMutableList()
        val updated = HashSet<Track>()

        for (det in unmatched.toList()) {
            val best = tracks
                .filter { it.cls == det.cls && it !in updated }
                .maxByOrNull { iou(it.box, det.box) }
            if (best != null && iou(best.box, det.box) > 0.2f) {
                smooth(best.box, det.box)
                best.conf = det.conf
                best.hits++
                best.misses = 0
                updated.add(best)
                unmatched.remove(det)
            }
        }
        for (t in tracks) if (t !in updated) t.misses++
        tracks.removeAll { it.misses > MAX_MISSES }
        for (det in unmatched) tracks.add(Track(nextId++, det.cls, RectF(det.box), det.conf))

        return tracks.filter { it.misses == 0 && (it.hits >= 2 || it.conf >= 0.6f) }
    }

    fun clear() = tracks.clear()

    private fun smooth(old: RectF, new: RectF) {
        old.left += (new.left - old.left) * FOLLOW
        old.top += (new.top - old.top) * FOLLOW
        old.right += (new.right - old.right) * FOLLOW
        old.bottom += (new.bottom - old.bottom) * FOLLOW
    }

    private companion object {
        const val MAX_MISSES = 4
        const val FOLLOW = 0.7f  // how far a box moves toward the new detection each frame
    }
}
