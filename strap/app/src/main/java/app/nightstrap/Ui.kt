package app.nightstrap

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import kotlin.math.max

/** The palette: dark, light or AMOLED black. Set once per activity (MainActivity) before any view is built. */
object C {
    var dark = true; private set
    var bg = 0; private set
    var surface = 0; private set
    var surface2 = 0; private set
    var surface3 = 0; private set
    var border = 0; private set
    var text = 0; private set
    var text2 = 0; private set
    var text3 = 0; private set
    var accent = 0; private set
    var accent2 = 0; private set
    var accentSoft = 0; private set
    var accentTrack = 0; private set
    var onAccent = 0; private set
    var good = 0; private set
    var warn = 0; private set
    var bad = 0; private set
    var ripple = 0; private set
    /** Cards lift with a shadow on light backgrounds instead of an outline. */
    var shadowCards = false; private set

    init {
        apply(dark = true)
    }

    fun apply(dark: Boolean, amoled: Boolean = false) {
        this.dark = dark
        if (dark) {
            bg = if (amoled) 0xFF000000.toInt() else 0xFF0B0C10.toInt()
            surface = if (amoled) 0xFF0D0E12.toInt() else 0xFF15171E.toInt()
            surface2 = if (amoled) 0xFF17191F.toInt() else 0xFF1E212A.toInt()
            surface3 = 0xFF2C3040.toInt()
            border = if (amoled) 0xFF1A1C23.toInt() else 0xFF232733.toInt()
            text = 0xFFF2F3F7.toInt(); text2 = 0xFFA9AFBF.toInt(); text3 = 0xFF6F7689.toInt()
            accent = 0xFF8F7EFF.toInt(); accent2 = 0xFF54C6FF.toInt()
            accentSoft = 0x268F7EFF; accentTrack = 0x668F7EFF; onAccent = 0xFF0B0C10.toInt()
            good = 0xFF5EE0A0.toInt(); warn = 0xFFF5C451.toInt(); bad = 0xFFFF7A7A.toInt()
            ripple = 0x22FFFFFF
            shadowCards = false
        } else {
            bg = 0xFFF3F4F8.toInt(); surface = 0xFFFFFFFF.toInt(); surface2 = 0xFFF1F2F7.toInt()
            surface3 = 0xFFD6DAE4.toInt(); border = 0xFFE5E7EE.toInt()
            text = 0xFF101218.toInt(); text2 = 0xFF4A5062.toInt(); text3 = 0xFF808798.toInt()
            accent = 0xFF5B46F0.toInt(); accent2 = 0xFF0EA5E9.toInt()
            accentSoft = 0x1A5B46F0; accentTrack = 0x665B46F0; onAccent = 0xFFFFFFFF.toInt()
            good = 0xFF0E9F63.toInt(); warn = 0xFFB7791F.toInt(); bad = 0xFFD64545.toInt()
            ripple = 0x1A000000
            shadowCards = true
        }
    }
}

/** Small motion helpers, all short and interruptible. */
object Motion {
    private val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

    /** Shrinks a little while pressed. Doesn't consume the touch, so clicks still work. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun press(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).setInterpolator(ease).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(ease).start()
            }
            false
        }
    }

    /** Cards rise and fade in one after another. */
    fun enter(views: List<View>) {
        views.forEachIndexed { i, v ->
            v.alpha = 0f
            v.translationY = v.resources.displayMetrics.density * 18
            v.animate().alpha(1f).translationY(0f).setStartDelay(30L * i.coerceAtMost(8))
                .setDuration(320).setInterpolator(ease).start()
        }
    }

    /** A page coming into view after a tab change. */
    fun pageIn(v: View) {
        v.alpha = 0f
        v.translationY = v.resources.displayMetrics.density * 10
        v.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(220).setInterpolator(ease).start()
    }

    /** A short nudge, for a chip that was just picked. */
    fun pop(v: View) {
        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(70).setInterpolator(ease).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
        }.start()
    }

    /** Height and visibility changes inside [g] animate instead of jumping. */
    fun smooth(g: ViewGroup) {
        g.layoutTransition = android.animation.LayoutTransition().apply {
            enableTransitionType(android.animation.LayoutTransition.CHANGING)
            setDuration(200)
        }
    }

    val interpolator: android.view.animation.Interpolator get() = ease
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Lays children out left to right and wraps to a new row when one is full. */
class FlowLayout(ctx: Context, private val hGap: Int, private val vGap: Int) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            measureChild(c, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + c.measuredWidth > maxW) {
                x = 0; y += rowH + vGap; rowH = 0
            }
            x += c.measuredWidth + hGap
            rowH = max(rowH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) {
                x = 0; y += rowH + vGap; rowH = 0
            }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + hGap
            rowH = max(rowH, c.measuredHeight)
        }
    }
}

/** Small view builders, so each page reads as a list of cards rather than layout plumbing. */
/** Mixes two colours, [t] of the way from [a] to [b]. */
fun blend(a: Int, b: Int, t: Float): Int {
    fun ch(s: Int) = ((((a shr s) and 0xFF) * (1 - t)) + (((b shr s) and 0xFF) * t)).toInt() and 0xFF
    return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

class Ui(val ctx: Context) {
    enum class Kind { Primary, Secondary, Ghost, Danger }

    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    private fun dpf(v: Float): Float = v * ctx.resources.displayMetrics.density

    fun shape(color: Int, radiusDp: Float, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp)
        if (strokeColor != 0) setStroke(dp(1), strokeColor)
    }

    fun pressable(color: Int, radiusDp: Float, strokeColor: Int = 0): Drawable =
        RippleDrawable(ColorStateList.valueOf(C.ripple), shape(color, radiusDp, strokeColor), shape(Color.WHITE, radiusDp))

    fun vbox(padH: Int = 0, padV: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    fun hbox() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun text(s: CharSequence, sizeSp: Float = 15f, color: Int = C.text, bold: Boolean = false, mono: Boolean = false) =
        TextView(ctx).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            typeface = when {
                mono -> Typeface.MONOSPACE
                bold -> medium
                else -> Typeface.DEFAULT
            }
            setLineSpacing(0f, 1.15f)
        }

    fun title(s: CharSequence) = text(s, 16.5f, C.text, bold = true)
    fun body(s: CharSequence) = text(s, 14f, C.text2)
    fun caption(s: CharSequence) = text(s, 12.5f, C.text3)

    /** A tinted icon in a soft rounded square, for card headers and rows. */
    fun iconChip(icon: Int, tint: Int = C.accent, sizeDp: Int = 34): View {
        val f = android.widget.FrameLayout(ctx)
        f.background = shape((tint and 0x00FFFFFF) or (if (C.dark) 0x29000000 else 0x1C000000), 10f)
        val img = android.widget.ImageView(ctx).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(tint)
        }
        val inner = dp((sizeDp * 0.56f).toInt())
        f.addView(img, android.widget.FrameLayout.LayoutParams(inner, inner, Gravity.CENTER))
        f.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return f
    }

    /**
     * A rounded card appended to [parent]: an optional icon and title, a one-line subtitle, and an
     * (i) that opens [info] for whoever wants the long version.
     */
    fun card(parent: LinearLayout, title: String? = null, subtitle: String? = null, icon: Int? = null, info: String? = null): LinearLayout {
        val c = vbox(16, 16)
        c.background = shape(C.surface, 20f, if (C.shadowCards) 0 else C.border)
        if (C.shadowCards) {
            c.elevation = dp(2).toFloat()
            c.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                c.outlineSpotShadowColor = 0x33101218
                c.outlineAmbientShadowColor = 0x22101218
            }
        }
        parent.addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            bottomMargin = dp(12)
            if (C.shadowCards) { leftMargin = dp(1); rightMargin = dp(1) }
        })
        if (title != null) {
            val head = hbox()
            if (icon != null) {
                head.addView(iconChip(icon))
                head.addView(space(1).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
            }
            val texts = vbox()
            texts.addView(title(title))
            if (subtitle != null) texts.addView(caption(subtitle).apply { setPadding(0, dp(1), 0, 0) })
            head.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (info != null) {
                val i = android.widget.ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_info)
                    imageTintList = ColorStateList.valueOf(C.text3)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    background = pressable(0x00000000, 999f)
                    contentDescription = "About $title"
                    setOnClickListener {
                        androidx.appcompat.app.AlertDialog.Builder(ctx, R.style.Theme_Nightstrap_Dialog)
                            .setTitle(title).setMessage(info).setPositiveButton("Got it", null).show()
                    }
                }
                head.addView(i, LinearLayout.LayoutParams(dp(38), dp(38)))
            }
            c.addView(head)
        } else if (subtitle != null) {
            c.addView(body(subtitle))
        }
        return c
    }

    /** A sub-heading inside a card. */
    fun label(title: String, subtitle: String? = null): View {
        val box = vbox()
        box.setPadding(0, dp(14), 0, dp(8))
        box.addView(text(title, 15f, C.text, bold = true))
        if (subtitle != null) box.addView(caption(subtitle).apply { setPadding(0, dp(2), 0, 0) })
        return box
    }

    fun button(label: String, kind: Kind = Kind.Secondary, onClick: (View) -> Unit) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = medium
        minHeight = dp(44)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        when (kind) {
            Kind.Primary -> {
                setTextColor(C.onAccent)
                background = RippleDrawable(
                    ColorStateList.valueOf(C.ripple),
                    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(C.accent, blend(C.accent, C.accent2, 0.35f))).apply { cornerRadius = dpf(14f) },
                    shape(Color.WHITE, 14f),
                )
            }
            Kind.Secondary -> { setTextColor(C.text); background = pressable(C.surface2, 14f, C.border) }
            Kind.Ghost -> { setTextColor(C.accent); background = pressable(0x00000000, 14f) }
            Kind.Danger -> { setTextColor(C.bad); background = pressable(C.surface2, 14f, C.border) }
        }
        isClickable = true
        isFocusable = true
        setOnClickListener(onClick)
        Motion.press(this)
    }

    /** Views side by side with equal widths. */
    fun row(vararg views: View, topGap: Int = 12): LinearLayout {
        val r = hbox()
        r.setPadding(0, dp(topGap), 0, 0)
        views.forEachIndexed { i, v ->
            r.addView(v, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
        return r
    }

    private fun chipView(label: String) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = medium
        setPadding(dp(12), 0, dp(12), 0)
        maxLines = 1
    }

    private fun paintChip(t: TextView, on: Boolean) {
        if (on) {
            t.setTextColor(C.accent)
            t.background = pressable(blend(C.surface, C.accent, if (C.dark) 0.18f else 0.10f), 12f, (C.accent and 0x00FFFFFF) or 0x80000000.toInt())
        } else {
            t.setTextColor(C.text2)
            t.background = pressable(C.surface2, 12f, if (C.dark) C.border else 0)
        }
    }

    /** One-of-many chips. Repaints itself; [onSelect] only has to store the choice. */
    fun segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit): View {
        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // Chips share the width when they fit, and scroll when they don't.
            isFillViewport = true
        }
        val box = hbox()
        val chips = ArrayList<TextView>()
        fun paint(sel: Int) = chips.forEachIndexed { i, t -> paintChip(t, i == sel) }
        options.forEachIndexed { i, o ->
            val t = chipView(o).apply { setOnClickListener { paint(i); Motion.pop(this); onSelect(i) } }
            chips += t
            box.addView(t, LinearLayout.LayoutParams(WRAP, dp(36), 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
        paint(selected)
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))
        return scroll
    }

    /** One-of-many chips that wrap onto new rows, for longer lists (profiles, games). */
    fun choiceChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit): View {
        val flow = FlowLayout(ctx, dp(6), dp(6))
        val chips = ArrayList<TextView>()
        fun paint(sel: Int) = chips.forEachIndexed { i, t -> paintChip(t, i == sel) }
        options.forEachIndexed { i, o ->
            val t = chipView(o).apply { setOnClickListener { paint(i); Motion.pop(this); onSelect(i) } }
            chips += t
            flow.addView(t, ViewGroup.LayoutParams(WRAP, dp(36)))
        }
        paint(selected)
        return flow
    }

    /** Any-of-many chips that wrap onto new rows. */
    fun multiChips(options: List<Pair<String, String>>, selected: Set<String>, onChange: (String, Boolean) -> Unit): View {
        val flow = FlowLayout(ctx, dp(6), dp(6))
        val state = selected.toMutableSet()
        for ((key, label) in options) {
            val t = chipView(label)
            paintChip(t, key in state)
            t.setOnClickListener {
                val on = key !in state
                if (on) state += key else state -= key
                paintChip(t, on)
                Motion.pop(t)
                onChange(key, on)
            }
            flow.addView(t, ViewGroup.LayoutParams(WRAP, dp(36)))
        }
        return flow
    }

    fun switch(checked: Boolean, onChange: (Boolean) -> Unit) = SwitchCompat(ctx).apply {
        isChecked = checked
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(C.accent, C.text2))
        trackTintList = ColorStateList(states, intArrayOf(C.accentTrack, C.surface3))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    /** A setting row: title, explanation, switch on the right. The whole row toggles. */
    fun toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val r = hbox()
        r.setPadding(0, dp(10), 0, dp(10))
        val texts = vbox()
        texts.addView(text(title, 15f, C.text))
        if (subtitle != null) texts.addView(caption(subtitle).apply { setPadding(0, dp(2), dp(8), 0) })
        r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        val sw = switch(checked, onChange)
        r.addView(sw)
        r.setOnClickListener { sw.toggle() }
        return r
    }

    fun slider(max: Int, progress: Int, onChange: (Int) -> Unit) = SeekBar(ctx).apply {
        this.max = max
        this.progress = progress
        progressTintList = ColorStateList.valueOf(C.accent)
        thumbTintList = ColorStateList.valueOf(C.accent)
        progressBackgroundTintList = ColorStateList.valueOf(C.surface3)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onChange(p) }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

    fun badge(s: String, color: Int) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = medium
        setTextColor(color)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = shape((color and 0x00FFFFFF) or 0x22000000, 999f)
    }

    fun input(hint: String, singleLine: Boolean = true, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(ctx).apply {
        this.hint = hint
        setTextColor(C.text)
        setHintTextColor(C.text3)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        background = shape(C.surface2, 12f, C.border)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = if (singleLine) type else type or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        isSingleLine = singleLine
        if (!singleLine) gravity = Gravity.TOP or Gravity.START
    }

    /** Monospace, selectable output, for command results and file contents. */
    fun output(s: CharSequence = "") = text(s, 12f, C.text2, mono = true).apply {
        setTextIsSelectable(true)
        background = shape(C.bg, 12f, C.border)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    fun space(h: Int) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    fun divider() = View(ctx).apply {
        setBackgroundColor(C.border)
        layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply { topMargin = dp(4); bottomMargin = dp(4) }
    }

    /** A pressable row: title and caption on the left, an optional trailing view. */
    fun listRow(title: String, sub: String?, trailing: View? = null, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null): LinearLayout {
        val r = hbox().apply { setPadding(0, dp(8), 0, dp(8)) }
        val t = vbox()
        t.addView(text(title, 15f, C.text, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        if (sub != null) t.addView(caption(sub).apply { setPadding(0, dp(2), dp(8), 0) })
        r.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (trailing != null) r.addView(trailing)
        if (onClick != null || onLongClick != null) {
            r.background = pressable(0x00000000, 12f)
            Motion.press(r)
        }
        onClick?.let { f -> r.setOnClickListener { f() } }
        onLongClick?.let { f -> r.setOnLongClickListener { f(); true } }
        return r
    }
}
