package inc.`fun`.joyride.art

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.*
import inc.`fun`.joyride.R
import inc.`fun`.joyride.skydive.CursorStyle
import kotlin.math.roundToInt

/** The few colors, sizes and controls that every page is made of. */
internal object Look {
    const val PAPER = 0xfff3f4f7.toInt()
    const val QUIET = 0xff9b9da8.toInt()
    const val DIM = 0xff767883.toInt()
    const val PANEL = 0xff15171d.toInt()
    const val RAISED = 0xff262932.toInt()
    const val INK = 0xff0c0d12.toInt()
    /** What ends something. */
    const val STOP = 0xffff7067.toInt()
    const val SIDE = 24
    val glide = PathInterpolator(.2f, 0f, .1f, 1f)

    fun accent(context: Context) = CursorStyle.of(context).accent
    /** Black or white words, whichever can be read better on a color. */
    fun on(color: Int) = if (Color.luminance(color) > .179f) INK else Color.WHITE
}

internal fun Context.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

internal fun Context.words(text: CharSequence, size: Int = 16, color: Int = Look.QUIET, weight: Int = 400) = TextView(this).apply {
    this.text = text
    textSize = size.toFloat()
    includeFontPadding = false
    setTextColor(color)
    setLineSpacing(dp(4).toFloat(), 1f)
    letterSpacing = if (size >= 22) -.025f else -.01f
    typeface = Typeface.create(Typeface.DEFAULT, weight, false)
}

internal fun Context.headline(text: CharSequence, size: Int = 30) = words(text, size, Look.PAPER, 700).apply {
    isAccessibilityHeading = true
    setLineSpacing(dp(2).toFloat(), 1f)
}

internal fun Context.shape(color: Int, radius: Int, edge: Int = 0): GradientDrawable = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
    if (edge != 0) setStroke(dp(2), edge)
}

private fun ripple(color: Int, content: Drawable?, mask: Drawable) = RippleDrawable(ColorStateList.valueOf(color), content, mask)
internal fun Context.pressable(color: Int, radius: Int, edge: Int = 0): Drawable =
    ripple(if (Look.on(color) == Look.INK) 0x22000000 else 0x22ffffff, shape(color, radius, edge), shape(Color.WHITE, radius))

/** Give way under the finger. */
internal fun View.gives() = apply {
    stateListAnimator = android.animation.StateListAnimator().apply {
        fun to(scale: Float, ms: Long) = android.animation.ObjectAnimator.ofPropertyValuesHolder(this@gives,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, scale), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, scale))
            .setDuration(ms).apply { interpolator = Look.glide }
        addState(intArrayOf(android.R.attr.state_pressed), to(.97f, 90))
        addState(intArrayOf(), to(1f, 220))
    }
}

/** The one thing to do on a page. */
internal fun Context.slab(label: CharSequence, color: Int = Look.accent(this), tap: () -> Unit) = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 18f
    letterSpacing = -.01f
    includeFontPadding = false
    gravity = Gravity.CENTER
    typeface = Typeface.create(Typeface.DEFAULT, 700, false)
    minimumHeight = dp(64)
    setPadding(dp(20), dp(14), dp(20), dp(14))
    filterTouchesWhenObscured = true
    setTextColor(Look.on(color))
    background = pressable(color, 22)
    gives()
    setOnClickListener { tap() }
}

/** The other thing to do on a page. */
internal fun Context.quiet(label: CharSequence, tap: () -> Unit) = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 16f
    letterSpacing = -.01f
    includeFontPadding = false
    gravity = Gravity.CENTER
    typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    minimumHeight = dp(52)
    setPadding(dp(16), dp(10), dp(16), dp(10))
    filterTouchesWhenObscured = true
    stateListAnimator = null
    setTextColor(Look.PAPER)
    background = pressable(Color.BLACK, 18)
    setOnClickListener { tap() }
}

internal fun Context.icon(art: Int, name: Int, tap: (View) -> Unit) = ImageButton(this).apply {
    setImageResource(art)
    contentDescription = context.getString(name)
    background = ripple(0x22ffffff, null, shape(Color.WHITE, 24))
    filterTouchesWhenObscured = true
    setOnClickListener { tap(it) }
}

/** The way back, at the left edge of the text. */
internal fun Context.topBar(back: () -> Unit, end: View? = null) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(Look.SIDE - 14), 0, dp(Look.SIDE - 14), 0)
    addView(icon(R.drawable.back, R.string.back) { back() }, dp(48), dp(48))
    addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))
    if (end != null) addView(end, WRAP_CONTENT, WRAP_CONTENT)
}

/** A row of words to choose one from. */
internal class Choice(context: Context, name: CharSequence, labels: List<CharSequence>, private var chosen: Int,
    private val choose: (Int) -> Unit) : LinearLayout(context) {
    private val parts: List<TextView> = labels.mapIndexed { i, label ->
        context.words(label, 16).apply {
            gravity = Gravity.CENTER
            minimumHeight = context.dp(48)
            minimumWidth = context.dp(48)
            setPadding(context.dp(14), 0, context.dp(14), 0)
            contentDescription = "$name: $label"
            setOnClickListener { if (i != chosen) { it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); chosen = i; mark(); choose(i) } }
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    @Suppress("DEPRECATION")
                    info.isChecked = i == chosen
                }
            }
        }
    }

    init {
        background = context.shape(Look.PANEL, 18)
        val rim = context.dp(4)
        setPadding(rim, rim, rim, rim)
        for (part in parts) addView(part, LayoutParams(0, WRAP_CONTENT, 1f))
        mark()
    }

    private fun mark(): Unit = parts.forEachIndexed { i, part ->
        val on = i == chosen
        part.setTextColor(if (on) Look.PAPER else Look.QUIET)
        part.typeface = Typeface.create(Typeface.DEFAULT, if (on) 700 else 500, false)
        part.background = if (on) context.shape(Look.RAISED, 14) else null
    }

    fun select(index: Int) { if (index != chosen) { chosen = index; mark() } }
}

/** A note that rises from the bottom, within reach of the thumb. */
internal fun Context.sheet(title: CharSequence, body: CharSequence, action: CharSequence? = null, act: () -> Unit = {}) =
    Dialog(this, R.style.Sheet).apply {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(Look.PANEL, 28)
            setPadding(dp(24), dp(28), dp(24), dp(16))
            addView(headline(title, 24))
            addView(words(body, 16, 0xffc9cbd3.toInt()).apply { setLineSpacing(dp(6).toFloat(), 1f) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14); bottomMargin = dp(24) })
            if (action != null) addView(slab(action) { dismiss(); act() }, MATCH_PARENT, WRAP_CONTENT)
            addView(quiet(getString(R.string.close)) { dismiss() }.apply { background = null },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        setContentView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(card)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(dp(12) + safe.left, dp(12) + safe.top, dp(12) + safe.right, dp(12) + safe.bottom)
                WindowInsets.CONSUMED
            }
        })
        window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(minOf(context.resources.displayMetrics.widthPixels, dp(520)), WRAP_CONTENT)
        }
    }
