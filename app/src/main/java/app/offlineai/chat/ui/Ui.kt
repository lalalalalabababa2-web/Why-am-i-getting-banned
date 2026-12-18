package app.offlineai.chat.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import app.offlineai.chat.R
import app.offlineai.chat.data.Accent
import app.offlineai.chat.data.Settings
import app.offlineai.chat.data.WebSearch
import app.offlineai.chat.data.ThemeMode

/**
 * The interface colours: Apple's system grays (iOS dark mode's raised grays, and light mode's
 * grouped gray and white), with the accent from the settings; set once per screen.
 */
object Palette {
    var dark = true
        private set
    var bg = 0
        private set
    var surface1 = 0
        private set
    var surface2 = 0
        private set
    var surface3 = 0
        private set
    var border = 0
        private set
    var borderStrong = 0
        private set
    var text = 0
        private set
    var text2 = 0
        private set
    var text3 = 0
        private set
    var accent = 0
        private set
    var onAccent = 0
        private set
    var positive = 0
        private set
    var caution = 0
        private set
    var danger = 0
        private set
    var ripple = 0
        private set
    /** A switch that is on: Apple's green. */
    var switchOn = 0
        private set
    var codeBg = 0
        private set
    var inlineCode = 0
        private set
    var fontScale = 1f
        private set

    // syntax colours
    var synKeyword = 0
        private set
    var synString = 0
        private set
    var synComment = 0
        private set
    var synNumber = 0
        private set

    init {
        set(true, Accent.BLUE, 1f)
    }

    /** [system]: the phone's own accent for dark and light, used for [Accent.SYSTEM]. */
    fun set(dark: Boolean, accent: Accent, fontScale: Float, system: Pair<Int, Int>? = null) {
        this.dark = dark
        this.fontScale = fontScale
        if (dark) {
            // systemGray6 to systemGray3 (dark), the grays of an iPhone's sheets and grouped lists
            bg = 0xFF1C1C1E.toInt(); surface1 = 0xFF2C2C2E.toInt(); surface2 = 0xFF3A3A3C.toInt(); surface3 = 0xFF48484A.toInt()
            border = 0xFF38383A.toInt(); borderStrong = 0xFF545458.toInt()
            text = 0xFFFFFFFF.toInt(); text2 = 0xFFAEAEB2.toInt(); text3 = 0xFF8E8E93.toInt()
            this.accent = system?.first ?: accent.dark
            positive = 0xFF30D158.toInt(); caution = 0xFFFF9F0A.toInt(); danger = 0xFFFF453A.toInt()
            ripple = 0x1FFFFFFF; codeBg = 0xFF242426.toInt(); inlineCode = 0xFFE5E5EA.toInt()
            synKeyword = 0xFFFF7AB2.toInt(); synString = 0xFFFC6A5D.toInt(); synComment = 0xFF7F8C98.toInt(); synNumber = 0xFFD9C97C.toInt()
            switchOn = 0xFF30D158.toInt()
        } else {
            // systemGroupedBackground with white cells, systemGray5 and 4 for fills and lines
            bg = 0xFFF2F2F7.toInt(); surface1 = 0xFFFFFFFF.toInt(); surface2 = 0xFFE9E9EE.toInt(); surface3 = 0xFFE5E5EA.toInt()
            border = 0xFFD1D1D6.toInt(); borderStrong = 0xFFC7C7CC.toInt()
            text = 0xFF000000.toInt(); text2 = 0xFF6C6C70.toInt(); text3 = 0xFF7C7C80.toInt()
            this.accent = system?.second ?: accent.light
            // the accessible (darker) tones of Apple's green, orange and red: legible as text on white
            positive = 0xFF248A3D.toInt(); caution = 0xFFC93400.toInt(); danger = 0xFFD70015.toInt()
            ripple = 0x16000000; codeBg = 0xFFF2F2F7.toInt(); inlineCode = 0xFF1C1C1E.toInt()
            synKeyword = 0xFFAD3DA4.toInt(); synString = 0xFFD12F1B.toInt(); synComment = 0xFF707F8C.toInt(); synNumber = 0xFF272AD8.toInt()
            switchOn = 0xFF34C759.toInt()
        }
        // white on a deep accent (Apple's blue), near black on a pale one: whichever reads better
        onAccent = if (androidx.core.graphics.ColorUtils.calculateContrast(0xFFFFFFFF.toInt(), this.accent) >= 3.0) {
            0xFFFFFFFF.toInt()
        } else {
            0xFF101418.toInt()
        }
    }

    /** Applies the theme settings to the app and returns whether this screen should be dark. */
    fun apply(context: Context, settings: Settings) {
        val mode = when (settings.theme) {
            ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
        val night = when (settings.theme) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        // the wallpaper's accent: a light tone on dark, a deep one on light, as the system uses them
        val system = if (settings.accent == Accent.SYSTEM && android.os.Build.VERSION.SDK_INT >= 31) {
            runCatching {
                context.getColor(android.R.color.system_accent1_200) to context.getColor(android.R.color.system_accent1_600)
            }.getOrNull()
        } else {
            null
        }
        set(night, settings.accent, settings.fontScale, system)
    }
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Int): Int = context.dp(v)

fun rounded(color: Int, radiusPx: Float, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

fun ripple(content: Drawable?, radiusPx: Float): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(Palette.ripple), content, rounded(0xFFFFFFFF.toInt(), radiusPx))

/** A text view in the app's style. Sizes follow the font size setting. */
fun Context.text(
    s: CharSequence = "",
    sizeSp: Float = 15f,
    color: Int = Palette.text,
    bold: Boolean = false,
    mono: Boolean = false,
): TextView = TextView(this).apply {
    text = s
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp * Palette.fontScale)
    setTextColor(color)
    typeface = when {
        mono -> Typeface.MONOSPACE
        bold -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        else -> Typeface.DEFAULT
    }
    setLineSpacing(0f, 1.15f)
}

fun Context.iconButton(icon: Int, description: String, tint: Int = Palette.text2, onClick: () -> Unit): ImageButton =
    ImageButton(this).apply {
        setImageDrawable(ContextCompat.getDrawable(context, icon)?.mutate()?.apply { setTint(tint) })
        background = ripple(null, dp(20).toFloat())
        contentDescription = description
        scaleType = android.widget.ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { onClick() }
        pressable(0.92f)
    }

/** A button. Primary ones are filled with the accent. */
fun Context.pill(label: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit): TextView =
    text(label, 14f, when {
        primary -> Palette.onAccent
        danger -> Palette.danger
        else -> Palette.text
    }, bold = true).apply {
        gravity = Gravity.CENTER
        val r = dp(12).toFloat()
        background = ripple(if (primary) rounded(Palette.accent, r) else rounded(Palette.surface2, r), r)
        setPadding(dp(20), dp(8), dp(20), dp(8))
        minHeight = dp(40)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        pressable()
    }

fun Context.divider(): View = View(this).apply {
    setBackgroundColor(Palette.border)
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
}

/** Copies text, guarding against Android's limit on how much one clipboard entry can carry. */
fun Context.copyText(label: String, value: String) {
    val limit = 400_000
    try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, if (value.length > limit) value.substring(0, limit) else value))
        when {
            value.length > limit -> Toast.makeText(this, "Copied the first $limit characters (the clipboard holds no more)", Toast.LENGTH_LONG).show()
            // Android 13 and later show their own confirmation.
            android.os.Build.VERSION.SDK_INT < 33 -> Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
    } catch (e: Exception) {
        Toast.makeText(this, "Could not copy: ${e.message}", Toast.LENGTH_LONG).show()
    }
}

fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight)
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * Draws behind the system bars (required from Android 15) and pads [root] by the bars, the
 * display cutout and the keyboard, so nothing sits under them.
 */
fun Activity.edgeToEdge(root: View) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.setBackgroundDrawable(ColorDrawable(Palette.bg))
    WindowCompat.getInsetsController(window, root).apply {
        isAppearanceLightStatusBars = !Palette.dark
        isAppearanceLightNavigationBars = !Palette.dark
    }
    // While the keyboard slides, the bottom edge of the screen follows it frame by frame, so the
    // message box rides up with the keyboard instead of jumping ahead of it. Only the bottom
    // moves: the top bar stays where it is.
    val all = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
    var imeMoving = false
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(all)
        // mid-slide the bottom is set by the animation below; the end state arrives first
        v.setPadding(bars.left, bars.top, bars.right, if (imeMoving) v.paddingBottom else bars.bottom)
        WindowInsetsCompat.CONSUMED
    }
    ViewCompat.setWindowInsetsAnimationCallback(root, object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
        override fun onPrepare(animation: WindowInsetsAnimationCompat) {
            if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) imeMoving = true
        }

        override fun onProgress(insets: WindowInsetsCompat, running: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat {
            if (imeMoving) {
                val bottom = insets.getInsets(all).bottom
                if (bottom != root.paddingBottom) root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, bottom)
            }
            return insets
        }

        override fun onEnd(animation: WindowInsetsAnimationCompat) {
            if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                imeMoving = false
                // settle exactly where the keyboard ended up
                ViewCompat.requestApplyInsets(root)
            }
        }
    })
}

/** A top bar with a back arrow and a title, for the secondary screens. */
fun Activity.topBar(title: String): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    // the back button's circle 10 dp from the screen's edge (at 6 it looked pressed against it)
    setPadding(dp(8), dp(4), dp(12), dp(4))
    addView(iconButton(R.drawable.ic_back, "Back") { finish() })
    addView(text(title, 22f, bold = true).apply {
        setPadding(dp(4), 0, 0, 0)
        // one line whatever shares the bar with it (squeezed, it would wrap letter by letter)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }, lp(0, WRAP, 1f))
}

/** A section's label, as an iPhone's grouped lists have them: small gray capitals, closer to its own items. */
fun Context.sectionTitle(s: String): TextView = text(s.uppercase(), 13f, Palette.text3).apply {
    letterSpacing = 0.02f
    setPadding(dp(32), dp(24), dp(32), dp(6))
}

fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    // an iPhone's inset grouped cell: rounded 12, no outline, 16 from the screen's edges
    background = rounded(Palette.surface1, dp(12).toFloat())
    setPadding(dp(16), dp(14), dp(16), dp(14))
    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), dp(6), dp(16), dp(6)) }
}

/**
 * Buttons and chips side by side that go on to the next line when they do not fit (a wide font, a
 * big font size, a narrow screen). In a plain row the last one was squeezed to a sliver many
 * lines tall, which stretched its whole card. No child is ever wider than the row.
 */
class FlowLayout(context: Context, gapDp: Int = 8) : ViewGroup(context) {
    private val gap = context.dp(gapDp)

    override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(WRAP, WRAP)
    override fun generateLayoutParams(p: LayoutParams): LayoutParams = LayoutParams(p)
    override fun checkLayoutParams(p: LayoutParams?): Boolean = p != null

    /** Places the children line by line; returns the height used. [place] false only measures. */
    private fun flow(width: Int, place: Boolean): Int {
        val right = width - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var line = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (x > paddingLeft && x + c.measuredWidth > right) {
                x = paddingLeft
                y += line + gap
                line = 0
            }
            if (place) c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            x += c.measuredWidth + gap
            line = maxOf(line, c.measuredHeight)
        }
        return y + line + paddingBottom
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val unlimited = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
        val avail = if (unlimited) Int.MAX_VALUE / 4 else (MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val childW = if (unlimited) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST)
        val childH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var widest = 0
        var total = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            c.measure(childW, childH)
            widest = maxOf(widest, c.measuredWidth)
            total += c.measuredWidth + gap
        }
        val width = when (MeasureSpec.getMode(widthSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthSpec)
            MeasureSpec.AT_MOST -> minOf(MeasureSpec.getSize(widthSpec), (total - gap).coerceAtLeast(widest) + paddingLeft + paddingRight)
            else -> (total - gap).coerceAtLeast(0) + paddingLeft + paddingRight
        }
        setMeasuredDimension(width, resolveSize(flow(width, false), heightSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        flow(r - l, true)
    }
}

/** Websites read for each web search, 2 to 100, on a slider: saved when let go. */
fun Context.websitesSlider(s: Settings): LinearLayout {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val title = text("", 15f)
    val help = text("", 13f, Palette.text2)
    fun show(n: Int) {
        title.text = "Websites to read: $n"
        help.text = "More websites find more and catch a mistake one site makes; up to about ${WebSearch.seconds(n)} s " +
            "and more data. The model still reads only the best passages, so it costs no more tokens."
    }
    val bar = android.widget.SeekBar(this).apply {
        max = WebSearch.MAX_SITES - WebSearch.MIN_SITES
        progress = s.webSites - WebSearch.MIN_SITES
        progressTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
        thumbTintList = android.content.res.ColorStateList.valueOf(Palette.accent)
        contentDescription = "Websites to read"
        setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, fromUser: Boolean) = show(v + WebSearch.MIN_SITES)
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {
                s.webSites = sb.progress + WebSearch.MIN_SITES
            }
        })
    }
    show(s.webSites)
    box.addView(title)
    box.addView(bar, lp(MATCH, WRAP).apply { setMargins(-dp(12), dp(8), -dp(12), dp(4)) })
    box.addView(help)
    return box
}
