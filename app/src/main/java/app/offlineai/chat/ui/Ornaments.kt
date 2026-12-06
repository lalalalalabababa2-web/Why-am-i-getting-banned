package app.offlineai.chat.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.sin

/**
 * Animations that run on their own while they are on screen and stop when they are not. They are
 * driven by an animator (never by drawing asking for another draw), so the screen can go idle
 * between frames and nothing runs with animations turned off.
 */
abstract class Animated(context: Context, private val periodMs: Long) : View(context) {
    protected var phase = 0f
    private var animator: ValueAnimator? = null

    private fun sync() {
        val want = isAttachedToWindow && isShown && Motion.enabled()
        if (want && animator == null) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = periodMs
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else if (!want && animator != null) {
            animator?.cancel()
            animator = null
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sync()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        sync()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        sync()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        sync()
    }
}

/**
 * The app's mark: a flat crescent moon in one colour, still. Nyx is the night, so the moon is
 * the one detail that is only hers: on the empty chat and the empty picture.
 */
class Moon(context: Context, private val color: () -> Int = { Palette.accent }) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val r = minOf(w, h) * 0.42f
        // a little right of centre: the crescent's weight sits to the left
        val cx = w / 2f + r * 0.08f
        val cy = h / 2f
        shape.reset()
        shape.addCircle(cx, cy, r, Path.Direction.CW)
        val cut = Path().apply { addCircle(cx + r * 0.42f, cy - r * 0.3f, r * 0.84f, Path.Direction.CW) }
        shape.op(cut, Path.Op.DIFFERENCE)
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = color()
        canvas.drawPath(shape, paint)
    }
}

/** Three dots rising and falling one after another: a reply is on its way. */
class TypingDots(context: Context) : Animated(context, 1100) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        contentDescription = "Writing"
    }

    override fun onDraw(canvas: Canvas) {
        val d = dp(7).toFloat()
        val gap = dp(6).toFloat()
        val cy = height / 2f
        for (i in 0..2) {
            val t = ((phase - i * 0.16f) % 1f + 1f) % 1f
            val up = if (t < 0.5f) sin(t * 2 * PI.toFloat()).coerceAtLeast(0f) else 0f
            paint.color = ColorUtils.setAlphaComponent(Palette.text2, (110 + 145 * up).toInt())
            canvas.drawCircle(d / 2 + i * (d + gap), cy - up * dp(4), d / 2 * (0.85f + 0.15f * up), paint)
        }
    }
}

