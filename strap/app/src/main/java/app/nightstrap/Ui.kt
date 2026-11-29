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

/** The palette, dark or light. Set once per activity (MainActivity) before any view is built. */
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
    var accentTrack = 0; private set
    var onAccent = 0; private set
    var good = 0; private set
    var warn = 0; private set
    var bad = 0; private set
    var ripple = 0; private set

    init {
        apply(true)
    }

    fun apply(dark: Boolean) {
        this.dark = dark
        if (dark) {
            bg = 0xFF0D0E12.toInt(); surface = 0xFF15171D.toInt(); surface2 = 0xFF1D2029.toInt()
            surface3 = 0xFF2A2E3A.toInt(); border = 0xFF2A2E3A.toInt()
            text = 0xFFECEEF4.toInt(); text2 = 0xFFA3A8B7.toInt(); text3 = 0xFF6D7384.toInt()
            accent = 0xFF9B8CFF.toInt(); accentTrack = 0x669B8CFF; onAccent = 0xFF0D0E12.toInt()
            good = 0xFF5EE0A0.toInt(); warn = 0xFFF5C451.toInt(); bad = 0xFFFF7A7A.toInt()
            ripple = 0x26FFFFFF
        } else {
            bg = 0xFFF2F3F7.toInt(); surface = 0xFFFFFFFF.toInt(); surface2 = 0xFFF3F4F8.toInt()
            surface3 = 0xFFD9DCE5.toInt(); border = 0xFFE1E3EA.toInt()
            text = 0xFF15171D.toInt(); text2 = 0xFF4A4F5C.toInt(); text3 = 0xFF7C8293.toInt()
            accent = 0xFF6A57F0.toInt(); accentTrack = 0x666A57F0; onAccent = 0xFFFFFFFF.toInt()
            good = 0xFF12A867.toInt(); warn = 0xFFB7791F.toInt(); bad = 0xFFD64545.toInt()
            ripple = 0x1F000000
        }
    }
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

    fun title(s: CharSequence) = text(s, 17f, C.text, bold = true)
    fun body(s: CharSequence) = text(s, 14.5f, C.text2)
    fun caption(s: CharSequence) = text(s, 12.5f, C.text3)

    /** A rounded card appended to [parent], with an optional heading. */
    fun card(parent: LinearLayout, title: String? = null, subtitle: String? = null): LinearLayout {
        val c = vbox(16, 16)
        c.background = shape(C.surface, 18f, C.border)
        parent.addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        if (title != null) c.addView(title(title))
        if (subtitle != null) c.addView(body(subtitle).apply { setPadding(0, dp(4), 0, dp(4)) })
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
            Kind.Primary -> { setTextColor(C.onAccent); background = pressable(C.accent, 14f) }
            Kind.Secondary -> { setTextColor(C.text); background = pressable(C.surface2, 14f, C.border) }
            Kind.Ghost -> { setTextColor(C.accent); background = pressable(0x00000000, 14f) }
            Kind.Danger -> { setTextColor(C.bad); background = pressable(C.surface2, 14f, C.border) }
        }
        isClickable = true
        isFocusable = true
        setOnClickListener(onClick)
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
            t.setTextColor(C.onAccent); t.background = pressable(C.accent, 12f)
        } else {
            t.setTextColor(C.text2); t.background = pressable(C.surface2, 12f, C.border)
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
            val t = chipView(o).apply { setOnClickListener { paint(i); onSelect(i) } }
            chips += t
            box.addView(t, LinearLayout.LayoutParams(WRAP, dp(36), 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
        paint(selected)
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))
        return scroll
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
        if (onClick != null || onLongClick != null) r.background = pressable(0x00000000, 12f)
        onClick?.let { f -> r.setOnClickListener { f() } }
        onLongClick?.let { f -> r.setOnLongClickListener { f(); true } }
        return r
    }
}
