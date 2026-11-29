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

/** The palette. One dark look; the XML theme only covers what the framework draws itself. */
object C {
    const val bg = 0xFF0D0E12.toInt()
    const val surface = 0xFF15171D.toInt()
    const val surface2 = 0xFF1D2029.toInt()
    const val surface3 = 0xFF2A2E3A.toInt()
    const val border = 0xFF2A2E3A.toInt()
    const val text = 0xFFECEEF4.toInt()
    const val text2 = 0xFFA3A8B7.toInt()
    const val text3 = 0xFF6D7384.toInt()
    const val accent = 0xFF9B8CFF.toInt()
    const val accentTrack = 0x669B8CFF
    const val onAccent = 0xFF0D0E12.toInt()
    const val good = 0xFF5EE0A0.toInt()
    const val warn = 0xFFF5C451.toInt()
    const val bad = 0xFFFF7A7A.toInt()
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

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
        RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), shape(color, radiusDp, strokeColor), shape(Color.WHITE, radiusDp))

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
        setPadding(dp(16), dp(10), dp(16), dp(10))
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
        fun paint(sel: Int) = chips.forEachIndexed { i, t ->
            if (i == sel) {
                t.setTextColor(C.onAccent); t.background = pressable(C.accent, 12f)
            } else {
                t.setTextColor(C.text2); t.background = pressable(C.surface2, 12f, C.border)
            }
        }
        options.forEachIndexed { i, o ->
            val t = TextView(ctx).apply {
                text = o
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = medium
                setPadding(dp(12), 0, dp(12), 0)
                maxLines = 1
                setOnClickListener { paint(i); onSelect(i) }
            }
            chips += t
            box.addView(t, LinearLayout.LayoutParams(WRAP, dp(36), 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
        paint(selected)
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))
        return scroll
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
}
