package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import inc.`fun`.joyride.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the user can do about a session from any app. */
internal interface SessionKeys {
    /** Null without a microphone. */
    val muted: Boolean?
    fun mute(value: Boolean)
    fun stop()
}

/** Says in the status bar what Joyride is doing. Besides the cursor nothing else stays on the screen, and there it
 * hides no app. A tap ends the session, a long press turns the microphone off or on. It also puts the model's rare
 * questions to the user. Only a real finger or a screen reader can press any of it, never the model. */
internal class SkydiveSign(private val ax: AccessibilityService, private var topInset: Int, private val keys: SessionKeys?,
    private val touched: (at: Long) -> Unit, private val moved: () -> Unit) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private val density = ax.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private val tall get() = maxOf(topInset, dp(24))
    private val words = TextView(ax).apply {
        maxLines = 1
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(2), dp(8), dp(2))
        background = GradientDrawable().apply { setColor(PANEL); cornerRadius = dp(6).toFloat() }
    }

    // Injected touches carry no device. These windows are above the one that watches for real fingers,
    // so they must say themselves that one has landed.
    private abstract inner class Finger(context: Context, private val stops: Boolean = true) : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.deviceId <= 0) return true
            if (stops && event.actionMasked == MotionEvent.ACTION_DOWN) touched(event.eventTime)
            return super.dispatchTouchEvent(event)
        }
    }

    private val sign = object : Finger(ax) {
        private val down = PointF()
        private var held = false
        private val hold = Runnable { held = performLongClick() }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down.set(event.rawX, event.rawY)
                    held = false
                    postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> if (maxOf(abs(event.rawX - down.x), abs(event.rawY - down.y)) > dp(16)) removeCallbacks(hold)
                // The status bar is under this sign. Pulling it down still works from here.
                // Android takes a pull from the edge away from the window half way.
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    when {
                        held -> {}
                        event.rawY - down.y > dp(24) -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                        event.actionMasked == MotionEvent.ACTION_UP && abs(event.rawX - down.x) < dp(24) -> performClick()
                    }
                }
            }
            return true
        }
        override fun performClick(): Boolean {
            super.performClick()
            // The end takes this window away. Let the touch finish first.
            post { keys?.stop() }
            return true
        }
        override fun performLongClick(): Boolean {
            val muted = keys?.muted ?: return false
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            keys.mute(!muted)
            return true
        }
    }.apply {
        // The words stay inside the status bar. The place to press is as large as a finger needs.
        addView(FrameLayout(ax).apply { addView(words, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)) },
            FrameLayout.LayoutParams(WRAP_CONTENT, tall, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        words.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (keys == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO else {
            isClickable = true
            isLongClickable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    fun name(action: Int, text: Int) = info.addAction(AccessibilityNodeInfo.AccessibilityAction(action, ax.getString(text)))
                    name(AccessibilityNodeInfo.ACTION_CLICK, R.string.stop)
                    keys.muted?.let { name(AccessibilityNodeInfo.ACTION_LONG_CLICK, if (it) R.string.unmute_microphone else R.string.mute_microphone) }
                }
            }
        }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moved() }
    }

    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    /** The words fill the status bar as it is now. */
    private fun fit() {
        // Grows with the user's text size as far as the status bar has room.
        val wanted = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, ax.resources.displayMetrics)
        words.setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(wanted, (tall - dp(6)) / 1.5f))
        // The two words that take turns all the time need the same room. A window of another size is a new one to Android.
        sign.minimumWidth = maxOf(dp(56), listOf(R.string.state_listening, R.string.state_working).maxOf {
            kotlin.math.ceil(words.paint.measureText(ax.getString(it))).toInt() + words.paddingLeft + words.paddingRight })
        (words.parent as View).let { it.layoutParams = it.layoutParams.apply { height = tall } }
    }
    init { fit() }

    fun attach() = wm.addView(sign, layout(WRAP_CONTENT, maxOf(tall, dp(48)), if (keys == null) FLAG_NOT_TOUCHABLE else 0).apply {
        x = beside()
        title = "Autofriend state"
    })

    /** The left one of two apps side by side. */
    private var left: android.graphics.Rect? = null
    /** Right of the camera. Android keeps the clock and its own sharing sign left of it, and no app draws there. Without one it is in the
     * middle. Side by side the right app has its way back there, so it goes over the title of the left one. */
    private fun beside(): Int {
        val metrics = wm.maximumWindowMetrics
        val width = metrics.bounds.width()
        val hole = metrics.windowInsets.displayCutout?.boundingRectTop
        return if (hole != null && hole.centerX() in width * 3 / 10..width * 7 / 10) hole.right + dp(4)
            else left?.let { it.centerX() - sign.minimumWidth / 2 } ?: (width / 2)
    }

    /** The screen has turned, or has been split. @param halves see [SkydiveOverlays.split] */
    fun place(top: Int, halves: List<android.graphics.Rect>) {
        topInset = top
        left = halves.firstOrNull()?.takeIf { halves.size == 2 && halves[1].left >= it.right }
        fit()
        if (sign.isAttachedToWindow) wm.updateViewLayout(sign, (sign.layoutParams as WindowManager.LayoutParams).apply { x = beside(); height = maxOf(tall, dp(48)) })
    }

    private var shown = 0
    fun show(text: Int, color: Int) {
        if (shown == text) return
        shown = text
        words.setText(text)
        words.setTextColor(color)
        sign.contentDescription = ax.getString(R.string.sign_about, ax.getString(text))
    }

    private fun pane() = GradientDrawable().apply {
        setColor(PANEL)
        cornerRadius = dp(20).toFloat()
    }
    private fun wide() = minOf(wm.maximumWindowMetrics.bounds.width() - dp(24), dp(440))

    private var question: View? = null
    private var answer: ((Boolean) -> Unit)? = null
    val asking get() = question != null
    /** Whether a finger there answers the question. Android tells an app where its own windows were touched. */
    fun answers(x: Float, y: Float) = places(question).any { it.contains(x, y) }
    private val silence = Runnable { settle(false) }

    fun ask(text: String, answer: (Boolean) -> Unit): Boolean {
        if (question != null || keys == null) { answer(false); return false }
        // The model waits for this very finger. Its plan goes on from there.
        val view = object : Finger(ax, stops = false) {}.apply {
            val short = text.length <= 60 && ax.resources.configuration.fontScale < 1.3f
            addView(LinearLayout(ax).apply {
                orientation = if (short) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
                background = pane()
                setPadding(dp(14), dp(6), dp(8), dp(6))
                // Nobody should allow something without being able to read all of it.
                addView(object : ScrollView(ax) {
                    override fun onMeasure(width: Int, height: Int) = super.onMeasure(width,
                        View.MeasureSpec.makeMeasureSpec(wm.maximumWindowMetrics.bounds.height() * 2 / 5, View.MeasureSpec.AT_MOST))
                }.apply {
                    isScrollbarFadingEnabled = false
                    addView(TextView(ax).apply {
                        this.text = text
                        textSize = 14f
                        // Korean breaks between words, not in the middle of one.
                        lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
                        setTextColor(Color.WHITE)
                        setPadding(dp(4), dp(6), dp(8), dp(6))
                    })
                }, if (short) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    else LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, WRAP_CONTENT))
                addView(LinearLayout(ax).apply {
                    addView(key(R.string.ask_no, Color.WHITE, 0x24ffffff) { settle(false) })
                    addView(key(R.string.ask_yes, PANEL, Color.WHITE) { settle(true) },
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
            })
            accessibilityPaneTitle = ax.getString(R.string.ask_title)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moved() }
        }
        question = view
        this.answer = answer
        wm.addView(view, layout(wide(), WRAP_CONTENT, FLAG_KEEP_SCREEN_ON).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(4)
            title = "Autofriend question"
        })
        // The user may be looking elsewhere, and what is under a finger just now must not become an answer.
        view.alpha = .6f
        view.animate().alpha(1f).setDuration(EARLY_MS)
        openedAt = android.os.SystemClock.uptimeMillis()
        view.post { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
        view.postDelayed(silence, ASK_MS)
        return true
    }
    private var openedAt = 0L

    fun withdraw() = settle(false, always = true)

    private fun settle(yes: Boolean, always: Boolean = false) {
        val view = question ?: return
        if (yes && !always && android.os.SystemClock.uptimeMillis() - openedAt < EARLY_MS) return
        view.removeCallbacks(silence)
        question = null
        if (view.isAttachedToWindow) wm.removeViewImmediate(view)
        moved()
        answer.also { answer = null }?.invoke(yes)
    }

    private fun key(text: Int, color: Int, back: Int, pressed: () -> Unit) = TextView(ax).apply {
        setText(text)
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(color)
        gravity = Gravity.CENTER
        minWidth = dp(64)
        minHeight = dp(48)
        setPadding(dp(14), 0, dp(14), 0)
        // A finger needs 48 dp. The key itself looks smaller.
        background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { setColor(back); cornerRadius = dp(18).toFloat() }, 0, dp(6), 0, dp(6))
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
        setOnClickListener { pressed() }
    }

    /** What these windows hide of the app, in screen pixels. */
    fun boxes() = places(words, question)

    /** Where these windows take a touch. */
    fun reach() = places(sign, question)

    private fun places(vararg views: View?) = views.filterNotNull().filter { it.isAttachedToWindow && it.width > 0 }.map {
        val at = IntArray(2).also(it::getLocationOnScreen)
        RectF(at[0].toFloat(), at[1].toFloat(), at[0] + it.width.toFloat(), at[1] + it.height.toFloat())
    }

    override fun close() {
        settle(false, always = true)
        if (sign.isAttachedToWindow) wm.removeViewImmediate(sign)
    }

    private companion object {
        const val PANEL = 0xff101014.toInt()
        const val ASK_MS = 90_000L
        const val EARLY_MS = 500L
    }
}
