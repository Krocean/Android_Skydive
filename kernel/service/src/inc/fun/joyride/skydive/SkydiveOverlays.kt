package inc.`fun`.joyride.skydive

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import inc.`fun`.joyride.R
import org.json.JSONObject
import kotlin.math.roundToInt

/** The cursor, ink and messages never intercept user touches. */
internal class SkydiveOverlays(private val ax: SkydiveWindows, announcementMs: Long,
    private val touched: (search: Boolean) -> Unit = {}, keys: SessionKeys? = null) : AutoCloseable {
    enum class State(val text: Int, val color: Int) {
        CONNECTING(R.string.state_connecting, 0xffa6a6b0.toInt()), LISTENING(R.string.state_listening, 0xff7ee2a8.toInt()),
        WORKING(R.string.state_working, 0xff8ab8ff.toInt()), PAUSED(R.string.state_paused, 0xffffc66b.toInt()),
        ASKING(R.string.state_asking, 0xffffc66b.toInt()), MUTED(R.string.state_muted, 0xffffc66b.toInt()), OFFLINE(R.string.state_offline, 0xffff9a8f.toInt())
    }
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private fun dp(v: Int) = (v * ax.resources.displayMetrics.density).roundToInt()
    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private val topInset = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    private val banner = SkydiveAnnouncement(ax, announcementMs)
    private val ink = SkydiveInk(ax)
    private val pointer = SkydivePointer(ax)
    private val sign = SkydiveSign(ax, topInset, keys, { touched(false) }) { covered() }
    val finder = SkydiveFinder(ax, { touched(true) }) { view ->
        if (view != null) wm.addView(view, layout(minOf(wm.maximumWindowMetrics.bounds.width() - dp(24), dp(280)), WRAP_CONTENT,
            FLAG_NOT_TOUCH_MODAL).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(4)
            title = "Joyride app search"
        }) else sheet?.let { if (it.isAttachedToWindow) wm.removeViewImmediate(it) }
        sheet = view
    }
    private var sheet: View? = null
    // Android reports every finger that lands anywhere, without saying where. Injected touches carry no device.
    private val watcher = View(ax).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setOnTouchListener { _, event ->
            if (event.deviceId > 0 && (event.actionMasked == MotionEvent.ACTION_OUTSIDE || event.actionMasked == MotionEvent.ACTION_DOWN) &&
                !sign.answers(event.rawX, event.rawY)) touched(false)
            true
        }
    }
    private val layer = FrameLayout(ax).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ink, MATCH_PARENT, MATCH_PARENT)
        addView(pointer, MATCH_PARENT, MATCH_PARENT)
        addView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { setMargins(dp(16), topInset + dp(4), dp(16), dp(48)) })
        addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ -> if (oldR > oldL && r - l != oldR - oldL) post { sign.place() } }
    }
    // Where Joyride itself covers the app, in screen pixels, and since when. Read by the capture thread.
    private class Drawn(val from: Long, val boxes: List<RectF>) {
        /** When Android took the drawing. A busy phone does so well after it was made. */
        @Volatile var taken = from + SLOW_MS
    }
    @Volatile private var drawn = listOf(Drawn(0, emptyList()))
    init {
        show(State.CONNECTING)
        pointer.connecting()
        layer.viewTreeObserver.addOnPreDrawListener { covered(); true }
        wm.addView(layer, layout(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON))
        wm.addView(watcher, layout(1, 1, FLAG_NOT_TOUCH_MODAL or FLAG_WATCH_OUTSIDE_TOUCH))
        sign.attach()
    }

    private fun covered() {
        val now = android.os.SystemClock.uptimeMillis()
        val boxes = pointer.boxes() + listOf(banner).filter { it.visibility == View.VISIBLE && it.width > 0 }
            .map { RectF(it.x, it.y, it.x + it.width, it.y + it.height) } + sign.boxes()
        if (boxes == drawn.last().boxes) return
        val next = Drawn(now, boxes)
        if (layer.isAttachedToWindow)
            layer.viewTreeObserver.registerFrameCommitCallback { next.taken = android.os.SystemClock.uptimeMillis() }
        drawn = drawn.filterIndexed { i, _ -> (drawn.getOrNull(i + 1)?.from ?: now) > now - KEEP_MS } + next
    }

    /** The user's own controls. The model never presses them. */
    fun holds(point: PointF) = sign.reach().any { it.contains(point.x, point.y) }

    /** A pull from the top or bottom edge goes to Android, whatever the app shows there. One that would start on the
     * state sign starts beside it. */
    fun edge(at: PointF): Boolean {
        if (at.y >= layer.height - dp(20)) return layer.height > 0
        if (at.y >= topInset) return false
        sign.reach().firstOrNull { it.contains(at.x, at.y) }?.let { at.x = it.right + dp(8) }
        return true
    }

    val asking get() = sign.asking
    /** Put a question to the user. Only a finger or a screen reader answers it. False if one is open already. */
    fun ask(question: String, answer: (Boolean) -> Unit) = sign.ask(question, answer)
    fun withdraw() = sign.withdraw()

    /** How much of the screen's height is status bar. */
    val bar get() = topInset / layer.height.coerceAtLeast(topInset + 1).toFloat()

    /** The boxes that were covered in a picture the display showed at [shown], on a grid that
     * spans the whole screen: left, top, right, bottom. */
    fun cover(columns: Int, rows: Int, shown: Long): IntArray {
        val drawn = drawn
        val all = drawn.filterIndexed { i, it -> it.from <= shown + 20 && (drawn.getOrNull(i + 1)?.taken ?: shown) + LATE_MS >= shown }
            .flatMap { it.boxes }.distinct()
        val sx = columns / layer.width.coerceAtLeast(1).toFloat()
        val sy = rows / layer.height.coerceAtLeast(1).toFloat()
        val out = IntArray(all.size * 4)
        all.forEachIndexed { i, box ->
            out[i*4] = (box.left * sx).toInt() - 1
            out[i*4+1] = (box.top * sy).toInt() - 1
            out[i*4+2] = (box.right * sx).toInt() + 2
            out[i*4+3] = (box.bottom * sy).toInt() + 2
        }
        return out
    }

    fun show(value: State) {
        sign.show(value.text, value.color)
    }

    fun connected() = pointer.ready()

    fun announce(value: String) = banner.show(value)

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            banner.dismiss()
            return true
        }
        return ink.add(params, width, height)
    }

    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) {
        pointer.point(x, y, press, travelMs)
    }

    /** Marks belong to the window they were drawn on. A message stays for its reading time. */
    fun targetChanged(available: Boolean, moved: Boolean = true) {
        if (moved) ink.clear()
        pointer.targetChanged(available)
    }

    fun showEndPill(message: String): Boolean {
        if (SkydiveWindows.instance !== ax || layer.parent == null ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) return false
        close()
        val icon = android.graphics.drawable.BitmapDrawable(ax.resources, CursorStyle.of(ax).picture(ax, dp(18))).apply { setBounds(0, 0, dp(18), dp(18)) }
        val notice = TextView(ax).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xff101014.toInt())
                cornerRadius = dp(32).toFloat()
                setStroke(maxOf(1, dp(1) - 1), 0x55ffffff)
            }
            text = message
            textSize = 14f
            lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = dp(7)
            setPadding(dp(17), dp(8), dp(17), dp(8))
            minimumHeight = dp(36)
        }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(6)
            title = "Joyride session end"
        })
        ax.keepEndPill(notice, 5_000L)
        return true
    }

    override fun close() {
        targetChanged(false)
        banner.dismiss()
        finder.close()
        sign.close()
        if (watcher.parent != null) wm.removeViewImmediate(watcher)
        if (layer.parent != null) wm.removeViewImmediate(layer)
    }

    private companion object {
        const val KEEP_MS = 1_000L
        const val SLOW_MS = 500L
        // From there to the display is two or three refreshes.
        const val LATE_MS = 60L
    }
}
