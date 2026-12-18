package app.offlineai.chat.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import app.offlineai.chat.R
import app.offlineai.chat.data.Picture
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A picture that fills the screen: pinch or double-tap to zoom in, drag to look around, double-tap
 * again to see all of it. At its normal size a drag down hands the gesture to [onPull].
 */
class ZoomImageView(context: Context) : ImageView(context) {
    private val shown = Matrix()
    private val values = FloatArray(9)
    /** How far it is zoomed past fitting the screen (1 = fits). */
    var zoom = 1f
        private set
    var onTap: (() -> Unit)? = null
    /** Dragged [dy] pixels down at normal size; [done] when the finger lifts. */
    var onPull: ((dy: Float, done: Boolean) -> Unit)? = null
    private var pulling = false
    private var pullY = 0f
    private var animator: ValueAnimator? = null

    init {
        scaleType = ScaleType.MATRIX
    }

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomBy(d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            animateZoom(if (zoom > 1.05f) 1f else 2.5f, e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaler.isInProgress) return false
            if (zoom > 1.01f) {
                shown.postTranslate(-dx, -dy)
                keepInside()
                imageMatrix = shown
                return true
            }
            if (onPull != null && (pulling || (abs(dy) > abs(dx) && e2.pointerCount == 1))) {
                pulling = true
                pullY -= dy
                onPull?.invoke(pullY, false)
                return true
            }
            return false
        }
    })

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    /** Back to the whole picture, centred. */
    fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0) return
        val s = min(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        shown.setScale(s, s)
        shown.postTranslate((width - d.intrinsicWidth * s) / 2f, (height - d.intrinsicHeight * s) / 2f)
        zoom = 1f
        imageMatrix = shown
    }

    private fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val target = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val f = target / zoom
        if (f == 1f) return
        shown.postScale(f, f, fx, fy)
        zoom = target
        keepInside()
        imageMatrix = shown
    }

    /** Zooms to [target] around ([fx], [fy]) in a quarter of a second. */
    fun animateZoom(target: Float, fx: Float = width / 2f, fy: Float = height / 2f) {
        animator?.cancel()
        val from = zoom
        animator = ValueAnimator.ofFloat(from, target).apply {
            duration = 250
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val z = it.animatedValue as Float
                zoomBy(z / zoom, fx, fy)
                if (z == 1f) fit()
            }
            start()
        }
    }

    /** No empty space past the picture's edges once it is bigger than the screen; centred where smaller. */
    private fun keepInside() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        shown.mapRect(r)
        val dx = when {
            r.width() <= width -> (width - r.width()) / 2f - r.left
            r.left > 0 -> -r.left
            r.right < width -> width - r.right
            else -> 0f
        }
        val dy = when {
            r.height() <= height -> (height - r.height()) / 2f - r.top
            r.top > 0 -> -r.top
            r.bottom < height -> height - r.bottom
            else -> 0f
        }
        shown.postTranslate(dx, dy)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        gestures.onTouchEvent(event)
        // zoomed in (or two fingers down), the drags are for looking around, not for the next picture
        parent?.requestDisallowInterceptTouchEvent(zoom > 1.01f || event.pointerCount > 1 || pulling)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (pulling) onPull?.invoke(pullY, true)
            pulling = false
            pullY = 0f
        }
        return true
    }

    companion object {
        const val MAX_ZOOM = 6f
    }
}

/**
 * The pictures one at a time on black, the whole screen: swipe for the next, pinch to zoom, drag
 * down to close, tap to hide or show the bar and the words.
 */
class PhotoViewer(
    private val activity: Activity,
    private val pictures: List<Picture>,
    start: Int,
    /** "More" on the bottom bar: what to do with the picture shown. */
    private val onMore: (Picture) -> Unit,
    private val onShare: (Picture) -> Unit,
    private val onSave: (Picture) -> Unit,
) : Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {

    private val background = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val root = FrameLayout(activity)
    private val pager = RecyclerView(activity)
    private val counter: TextView
    private val words: TextView
    private val top: LinearLayout
    private val bottom: LinearLayout
    private val black = ColorDrawable(Color.BLACK)
    private var chrome = true
    var position = start.coerceIn(0, max(0, pictures.size - 1))
        private set

    init {
        root.background = black
        val snap = PagerSnapHelper()
        pager.layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        pager.adapter = Pages()
        pager.setHasFixedSize(true)
        snap.attachToRecyclerView(pager)
        pager.scrollToPosition(position)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state != RecyclerView.SCROLL_STATE_IDLE) return
                val v = snap.findSnapView(rv.layoutManager) ?: return
                val p = rv.getChildAdapterPosition(v)
                if (p != RecyclerView.NO_POSITION && p != position) {
                    position = p
                    // the one left behind is shown whole again when it comes back
                    for (i in 0 until rv.childCount) ((rv.getChildAt(i) as? FrameLayout)?.getChildAt(0) as? ZoomImageView)?.fit()
                    showInfo()
                }
            }
        })
        root.addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))

        top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(8), activity.dp(8), activity.dp(16), activity.dp(8))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0)
            )
        }
        top.addView(activity.iconButton(R.drawable.ic_close, "Close", Color.WHITE) { dismiss() }, lp(activity.dp(48), activity.dp(48)))
        counter = activity.text("", 15f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        top.addView(counter, lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(View(activity), lp(activity.dp(48), activity.dp(48)))
        root.addView(top, FrameLayout.LayoutParams(MATCH, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        bottom = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(24), activity.dp(20), activity.dp(12))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0)
            )
        }
        words = activity.text("", 14f, 0xE6FFFFFF.toInt()).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }
        bottom.addView(words, lp(MATCH, LinearLayout.LayoutParams.WRAP_CONTENT))
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(8), 0, 0)
        }
        fun button(icon: Int, label: String, onClick: () -> Unit) {
            buttons.addView(activity.iconButton(icon, label, Color.WHITE) { if (position in pictures.indices) onClick() },
                lp(0, activity.dp(52), 1f))
        }
        button(R.drawable.ic_arrow_down, "Share") { onShare(pictures[position]) }
        button(R.drawable.ic_image, "Save to photos") { onSave(pictures[position]) }
        button(R.drawable.ic_more, "More") { onMore(pictures[position]) }
        bottom.addView(buttons, lp(MATCH, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(bottom, FrameLayout.LayoutParams(MATCH, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            top.setPadding(activity.dp(8) + bars.left, activity.dp(8) + bars.top, activity.dp(16) + bars.right, activity.dp(8))
            bottom.setPadding(activity.dp(20) + bars.left, activity.dp(24), activity.dp(20) + bars.right, activity.dp(12) + bars.bottom)
            insets
        }
        setContentView(root)
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addFlags(WindowManager.LayoutParams.FLAG_DRAW_SYSTEM_BAR_BACKGROUNDS)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            setWindowAnimations(android.R.style.Animation_Dialog)
        }
        showInfo()
    }

    override fun onStop() {
        super.onStop()
        background.shutdownNow()
    }

    private fun showInfo() {
        val p = pictures.getOrNull(position) ?: return
        counter.text = if (pictures.size > 1) "${position + 1} of ${pictures.size}" else ""
        words.text = p.prompt
        words.visibility = if (p.prompt.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun toggleChrome() {
        chrome = !chrome
        for (v in listOf(top, bottom)) v.animate().alpha(if (chrome) 1f else 0f).setDuration(180).start()
        top.isClickable = chrome
        for (i in 0 until bottom.childCount) bottom.getChildAt(i).isEnabled = chrome
    }

    /** The picture shown, for tests. */
    fun shownImage(): ZoomImageView? = (0 until pager.childCount)
        .map { pager.getChildAt(it) }
        .firstOrNull { pager.getChildAdapterPosition(it) == position }
        ?.let { (it as FrameLayout).getChildAt(0) as ZoomImageView }

    private inner class Holder(val frame: FrameLayout, val image: ZoomImageView) : RecyclerView.ViewHolder(frame) {
        var bound = -1
    }

    private inner class Pages : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = pictures.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val frame = FrameLayout(activity).apply { layoutParams = RecyclerView.LayoutParams(MATCH, MATCH) }
            val image = ZoomImageView(activity).apply { contentDescription = "Picture" }
            frame.addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
            return Holder(frame, image)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            h.bound = position
            h.image.setImageBitmap(null)
            h.image.onTap = { toggleChrome() }
            h.image.onPull = { dy, done -> pull(h.frame, dy, done) }
            val p = pictures[position]
            val side = max(activity.resources.displayMetrics.widthPixels, activity.resources.displayMetrics.heightPixels) * 2
            runCatching {
                background.execute {
                    val b = decode(p, side)
                    main.post { if (h.bound == position) h.image.setImageBitmap(b) }
                }
            }
        }
    }

    /** Dragging down moves the picture with the finger and lets the black go; far enough closes. */
    private fun pull(page: View, dy: Float, done: Boolean) {
        val far = activity.dp(120)
        if (!done) {
            page.translationY = max(0f, dy)
            val f = (page.translationY / (far * 3)).coerceIn(0f, 1f)
            black.alpha = (255 * (1 - f)).toInt()
            page.scaleX = 1 - f * 0.15f
            page.scaleY = 1 - f * 0.15f
            if (chrome && dy > activity.dp(12)) for (v in listOf(top, bottom)) v.alpha = 1 - f * 3
            return
        }
        if (dy > far) {
            dismiss()
        } else {
            page.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(200).start()
            black.alpha = 255
            if (chrome) for (v in listOf(top, bottom)) v.animate().alpha(1f).setDuration(200).start()
        }
    }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

        /** The picture at most [side] pixels on its longer side (a 4 times bigger one can be 3000 px). */
        fun decode(p: Picture, side: Int): Bitmap? = try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(p.file.path, o)
            var sample = 1
            while (max(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2
            BitmapFactory.decodeFile(p.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: Throwable) {
            null
        }
    }
}
