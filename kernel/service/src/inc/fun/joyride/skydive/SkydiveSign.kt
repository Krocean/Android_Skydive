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

/** Says in the status bar what Joyride is doing. A tap opens the two things a user may want at once:
 * the microphone and the end. Only a real finger or a screen reader can press them, never the model. */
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
    private abstract inner class Finger(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.deviceId <= 0) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touched()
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
            addView(key(R.string.stop, 0xffff9a8f.toInt()) { keys.stop() })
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

    private fun key(text: Int, color: Int, pressed: () -> Unit) = TextView(ax).apply {
        setText(text)
        textSize = 17f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(color)
        gravity = Gravity.CENTER
        minWidth = dp(120)
        minHeight = dp(56)
        setPadding(dp(18), dp(8), dp(18), dp(8))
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
    fun boxes() = places(words, panel)

    /** Where these windows take a touch. */
    fun reach() = places(sign, panel)

    private fun places(vararg views: View?) = views.filterNotNull().filter { it.isAttachedToWindow && it.width > 0 }.map {
        val at = IntArray(2).also(it::getLocationOnScreen)
        RectF(at[0].toFloat(), at[1].toFloat(), at[0] + it.width.toFloat(), at[1] + it.height.toFloat())
    }

    override fun close() {
        shut()
        if (sign.isAttachedToWindow) wm.removeViewImmediate(sign)
    }

    private companion object {
        const val PANEL = 0xff101014.toInt()
        const val OPEN_MS = 8_000L
    }
}
