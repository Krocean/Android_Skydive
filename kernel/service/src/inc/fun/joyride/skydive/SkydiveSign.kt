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
    /** Tell the model something without speaking. */
    fun write(text: String)
}

/** Says in the status bar what Joyride is doing. A tap opens what a user may want at once: the microphone,
 * a line to write and the end. It also puts the model's questions to the user. Only a real finger or a screen reader can press them, never the model. */
internal class SkydiveSign(private val ax: AccessibilityService, private val topInset: Int, private val keys: SessionKeys?,
    private val touched: () -> Unit, private val moved: () -> Unit) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private val density = ax.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private val tall = maxOf(topInset, dp(24))
    private val words = TextView(ax).apply {
        // Grows with the user's text size as far as the status bar has room.
        val wanted = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, ax.resources.displayMetrics)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, minOf(wanted, (tall - dp(6)) / 1.5f))
        maxLines = 1
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(2), dp(8), dp(2))
        background = GradientDrawable().apply { setColor(PANEL); cornerRadius = dp(6).toFloat() }
    }
    private var panel: View? = null
    private var closedAt = 0L

    // Injected touches carry no device. These windows are above the one that watches for real fingers,
    // so they must say themselves that one has landed.
    private abstract inner class Finger(context: Context, private val stops: Boolean = true) : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.deviceId <= 0) return true
            if (stops && event.actionMasked == MotionEvent.ACTION_DOWN) touched()
            return super.dispatchTouchEvent(event)
        }
    }

    private val sign = object : Finger(ax) {
        private val down = PointF()
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down.set(event.rawX, event.rawY)
                // The status bar is under this sign. Pulling it down still works from here.
                // Android takes a pull from the edge away from the window half way.
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when {
                    event.rawY - down.y > dp(24) -> ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    event.actionMasked == MotionEvent.ACTION_UP && abs(event.rawX - down.x) < dp(24) -> performClick()
                }
            }
            return true
        }
        override fun performClick(): Boolean {
            super.performClick()
            if (panel != null) shut()
            // The same touch has just closed it.
            else if (android.os.SystemClock.uptimeMillis() - closedAt > 300) open()
            return true
        }
    }.apply {
        // The words stay inside the status bar. The place to press is as large as a finger needs.
        addView(FrameLayout(ax).apply { addView(words, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)) },
            FrameLayout.LayoutParams(WRAP_CONTENT, tall, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        minimumWidth = dp(56)
        words.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (keys == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO else isClickable = true
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moved() }
    }
    private val expiry = Runnable { shut() }

    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    fun attach() = wm.addView(sign, layout(WRAP_CONTENT, maxOf(tall, dp(48)), if (keys == null) FLAG_NOT_TOUCHABLE else 0).apply {
        x = beside()
        title = "Joyride state"
    })

    /** Right of the camera. Android keeps the clock and its own sharing sign left of it, and no app draws there. */
    private fun beside(): Int {
        val metrics = wm.maximumWindowMetrics
        val width = metrics.bounds.width()
        val hole = metrics.windowInsets.displayCutout?.boundingRectTop
        return if (hole != null && hole.centerX() in width * 3 / 10..width * 7 / 10) hole.right + dp(4) else width / 2
    }

    /** The screen turned. */
    fun place() {
        shut()
        if (sign.isAttachedToWindow) wm.updateViewLayout(sign, (sign.layoutParams as WindowManager.LayoutParams).apply { x = beside() })
    }

    private var shown = 0
    fun show(text: Int, color: Int) {
        if (shown == text) return
        shown = text
        words.setText(text)
        words.setTextColor(color)
        sign.contentDescription = ax.getString(R.string.sign_about, ax.getString(text))
    }

    private fun open() {
        val keys = keys ?: return
        val row = LinearLayout(ax).apply {
            background = GradientDrawable().apply {
                setColor(PANEL)
                cornerRadius = dp(14).toFloat()
                setStroke(maxOf(1, dp(1)), 0x55ffffff)
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
            keys.muted?.let { muted ->
                addView(key(if (muted) R.string.unmute_microphone else R.string.mute_microphone, Color.WHITE) { keys.mute(!muted) })
            }
            if (keys.muted != null) addView(key(R.string.write, Color.WHITE) { write() })
            addView(key(R.string.stop, 0xffff9a8f.toInt()) { keys.stop() })
            // With large text the keys do not fit next to each other, and the last one ends the session.
            measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            if (measuredWidth > wm.maximumWindowMetrics.bounds.width() - dp(24)) {
                orientation = LinearLayout.VERTICAL
                for (i in 0 until childCount) getChildAt(i).layoutParams.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
        val view = object : Finger(ax) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) shut()
                return true
            }
        }.apply {
            addView(row)
            accessibilityPaneTitle = ax.getString(R.string.app_name)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moved() }
        }
        panel = view
        wm.addView(view, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_WATCH_OUTSIDE_TOUCH).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(8)
            title = "Joyride keys"
        })
        view.postDelayed(expiry, OPEN_MS)
    }

    private fun pane() = GradientDrawable().apply {
        setColor(PANEL)
        cornerRadius = dp(14).toFloat()
        setStroke(maxOf(1, dp(1)), 0x55ffffff)
    }
    /** Two keys side by side. The second one goes on. */
    private fun LinearLayout.pair(no: TextView, yes: TextView) = listOf(no to 0xff2a2a33.toInt(), yes to 0xff7ee2a8.toInt()).forEach { (key, color) ->
        key.background = GradientDrawable().apply { setColor(color); cornerRadius = dp(10).toFloat() }
        addView(key, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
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
        shut()
        // The model waits for this very finger. Its plan goes on from there.
        val view = object : Finger(ax, stops = false) {}.apply {
            addView(LinearLayout(ax).apply {
                orientation = LinearLayout.VERTICAL
                background = pane()
                setPadding(dp(8), dp(16), dp(8), dp(8))
                addView(TextView(ax).apply {
                    setText(R.string.ask_title)
                    textSize = 14f
                    setTextColor(0xffa6a6b0.toInt())
                    setPadding(dp(12), 0, dp(12), dp(4))
                })
                // Nobody should allow something without being able to read all of it.
                addView(object : ScrollView(ax) {
                    override fun onMeasure(width: Int, height: Int) = super.onMeasure(width,
                        View.MeasureSpec.makeMeasureSpec(wm.maximumWindowMetrics.bounds.height() * 2 / 5, View.MeasureSpec.AT_MOST))
                }.apply {
                    isScrollbarFadingEnabled = false
                    addView(TextView(ax).apply {
                        this.text = text
                        textSize = 18f
                        setTextColor(Color.WHITE)
                        setPadding(dp(12), 0, dp(12), dp(12))
                    })
                })
                addView(LinearLayout(ax).apply {
                    pair(key(R.string.ask_no, Color.WHITE) { settle(false) }, key(R.string.ask_yes, PANEL) { settle(true) })
                })
            })
            accessibilityPaneTitle = ax.getString(R.string.ask_title)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> moved() }
        }
        question = view
        this.answer = answer
        wm.addView(view, layout(wide(), WRAP_CONTENT, FLAG_KEEP_SCREEN_ON).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(8)
            title = "Joyride question"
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

    private var letter: View? = null
    /** A line for the model. It takes the focus, so the model sees and presses nothing meanwhile. */
    private fun write() {
        if (letter != null) return
        val field = android.widget.EditText(ax).apply {
            setHint(R.string.write_hint)
            textSize = 18f
            setTextColor(Color.WHITE)
            setHintTextColor(0xffa6a6b0.toInt())
            background = null
            maxLines = 5
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minHeight = dp(56)
            filters = arrayOf(android.text.InputFilter.LengthFilter(4000))
        }
        val view = object : Finger(ax) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                    if (event.action == android.view.KeyEvent.ACTION_UP) fold()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && field.text.isBlank()) fold()
                return true
            }
        }.apply {
            addView(LinearLayout(ax).apply {
                orientation = LinearLayout.VERTICAL
                background = pane()
                setPadding(dp(8), dp(8), dp(8), dp(8))
                addView(field, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, WRAP_CONTENT))
                addView(LinearLayout(ax).apply {
                    pair(key(R.string.write_cancel, Color.WHITE) { fold() }, key(R.string.write_send, PANEL) {
                        val text = field.text.toString().trim()
                        if (text.isNotEmpty()) { fold(); keys?.write(text) }
                    })
                })
            })
            accessibilityPaneTitle = ax.getString(R.string.write)
        }
        letter = view
        wm.addView(view, layout(wide(), WRAP_CONTENT, FLAG_WATCH_OUTSIDE_TOUCH).apply {
            flags = flags and FLAG_NOT_FOCUSABLE.inv()
            softInputMode = SOFT_INPUT_STATE_ALWAYS_VISIBLE
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(8)
            title = "Joyride note"
        })
        field.requestFocus()
        field.post { ax.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(field, 0) }
    }

    private fun fold() {
        val view = letter ?: return
        letter = null
        if (view.isAttachedToWindow) wm.removeViewImmediate(view)
    }

    private fun key(text: Int, color: Int, pressed: () -> Unit) = TextView(ax).apply {
        setText(text)
        textSize = 17f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(color)
        gravity = Gravity.CENTER
        minWidth = dp(104)
        minHeight = dp(56)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
        setOnClickListener { shut(); pressed() }
    }

    private fun shut() {
        val view = panel ?: return
        view.removeCallbacks(expiry)
        panel = null
        closedAt = android.os.SystemClock.uptimeMillis()
        if (view.isAttachedToWindow) wm.removeViewImmediate(view)
        moved()
    }

    /** What these windows hide of the app, in screen pixels. */
    fun boxes() = places(words, panel, question)

    /** Where these windows take a touch. */
    fun reach() = places(sign, panel, question, letter)

    private fun places(vararg views: View?) = views.filterNotNull().filter { it.isAttachedToWindow && it.width > 0 }.map {
        val at = IntArray(2).also(it::getLocationOnScreen)
        RectF(at[0].toFloat(), at[1].toFloat(), at[0] + it.width.toFloat(), at[1] + it.height.toFloat())
    }

    override fun close() {
        shut()
        fold()
        settle(false, always = true)
        if (sign.isAttachedToWindow) wm.removeViewImmediate(sign)
    }

    private companion object {
        const val PANEL = 0xff101014.toInt()
        const val OPEN_MS = 8_000L
        const val ASK_MS = 90_000L
        const val EARLY_MS = 500L
    }
}
