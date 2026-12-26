package inc.`fun`.joyride.skydive

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The cursor tip, pulse and injected touch all share the same screen coordinate.
 * Only the images move. Gesture delivery never waits for an animation. */
internal class SkydivePointer(context: Context) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val glide = PathInterpolator(.2f, 0f, .15f, 1f)
    private val ink = 0xff161522.toInt()
    // A visual position only. Input authorization and gesture coordinates belong to the current window.
    private var destination: PointF? = null
    private var available = false
    private var connecting = false
    private var style = CursorStyle.of(context)
    private val side get() = (style.size * d).toInt()
    private val cursor = ImageView(context).apply {
        setLayerType(LAYER_TYPE_SOFTWARE, Paint().apply {
            setShadowLayer(2.5f*d, 0f, 1f*d, 0xbd10142c.toInt())
        })
    }
    // Animate only rotation, around the tip. Gliding and pressing own translation and scale.
    private val idle = CursorIdle()
    private val rocking = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = CursorIdle.PERIOD_MS
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { cursor.rotation = idle.angle(it.currentPlayTime) }
    }
    private val pulse = object : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val dot = style.press == CursorStyle.Press.DOT
            val radius = if (dot) DOT*d else 27*d
            pen.style = if (dot) Paint.Style.FILL else Paint.Style.STROKE
            pen.color = ink
            pen.strokeWidth = 5 * d
            canvas.drawCircle(width/2f, height/2f, if (dot) radius + d else radius, pen)
            pen.color = style.mark
            pen.strokeWidth = 3 * d
            canvas.drawCircle(width/2f, height/2f, radius, pen)
        }
    }
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        clipChildren = false
        // Touch coordinates and the parked cursor are measured from the left edge.
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(pulse, (62*d).toInt(), (62*d).toInt())
        addView(cursor, side, side)
        dress()
        targetChanged(false)
    }

    private fun dress() {
        cursor.setImageBitmap(style.picture(context, side))
        cursor.layoutParams = cursor.layoutParams.apply { width = side; height = side }
        cursor.pivotX = style.tip.x * side
        cursor.pivotY = style.tip.y * side
        pulse.invalidate()
    }

    // The user can change the cursor while it is on the screen.
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> restyle(CursorStyle.of(context)) }
    fun restyle(next: CursorStyle) {
        if (next == style) return
        style = next
        dress()
        destination?.let { cursor.translationX = it.x - cursor.pivotX; cursor.translationY = it.y - cursor.pivotY }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        CursorStyle.store(context).registerOnSharedPreferenceChangeListener(changed)
        restyle(CursorStyle.of(context))
    }

    /** The cursor rocks until the session is open. */
    fun connecting() {
        connecting = true
        showIfReady()
    }

    /** It comes to rest where it is once the user can speak, and steps aside like after any move. */
    fun ready() {
        connecting = false
        if (!available) targetChanged(false) else { showIfReady(); stepAside() }
    }

    fun targetChanged(available: Boolean) {
        this.available = available
        pulse.animate().cancel()
        pulse.alpha = 0f
        if (available || connecting) {
            showIfReady()
        } else {
            cursor.animate().cancel()
            cursor.alpha = 0f
            stopIdle()
        }
    }

    private fun stopIdle() {
        rocking.cancel()
        cursor.rotation = 0f
        idle.reset()
    }

    override fun onDetachedFromWindow() {
        CursorStyle.store(context).unregisterOnSharedPreferenceChangeListener(changed)
        stopIdle()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0) {
            cursor.animate().cancel()
            cursor.alpha = 0f
            destination = null
        }
        showIfReady()
    }

    private fun showIfReady() {
        if ((!available && !connecting) || width == 0 || height == 0) return
        // Show connection status before Home is ready without enabling input.
        if (cursor.alpha == 0f) {
            val last = destination
            // Park Joy just left of center, with the eyes one-third down the screen.
            val startX = width * .38f - cursor.measuredWidth / 2f + cursor.pivotX
            val startY = height / 3f - EYES*side + cursor.pivotY
            move(last?.x ?: startX, last?.y ?: startY, false, 0)
            stepAside()
        }
        if (!isAttachedToWindow) return
        // Only the wait for a connection moves by itself. Later, a still screen must stay still.
        if (connecting && !rocking.isStarted && ValueAnimator.areAnimatorsEnabled()) rocking.start()
        else if (!connecting && rocking.isStarted) stopIdle()
    }

    // The pointer steps aside once nothing has happened for a while, so the model can read under it.
    // At once: every step of a fade is one more picture to send, and holds up a touch that comes just then.
    private val rest = Runnable { if (!connecting) { cursor.animate().cancel(); cursor.alpha = 0f } }
    private fun stepAside() {
        removeCallbacks(rest)
        postDelayed(rest, REST_MS)
    }

    /** The parts of the screen this view covers now. */
    fun boxes() = buildList {
        if (cursor.alpha > 0f && cursor.width > 0) {
            val l = cursor.translationX + if (cursor.scaleX < 0) -(cursor.width - 2*cursor.pivotX) else 0f
            val t = cursor.translationY + if (cursor.scaleY < 0) -(cursor.height - 2*cursor.pivotY) else 0f
            add(RectF(l - 2*d, t - 2*d, l + cursor.width + 3*d, t + cursor.height + 5*d))
        }
        if (pulse.alpha > 0f) {
            // Only the ring hides anything. What was pressed can be seen inside it.
            val x = pulse.translationX + pulse.width / 2f
            val y = pulse.translationY + pulse.height / 2f
            if (style.press == CursorStyle.Press.DOT) {
                val r = (DOT + 2) * d * pulse.scaleX
                add(RectF(x - r, y - r, x + r, y + r))
            } else for (i in 0 until 20) {
                val turn = i * PI.toFloat() / 10
                val at = PointF(x + cos(turn) * 27*d * pulse.scaleX, y + sin(turn) * 27*d * pulse.scaleY)
                add(RectF(at.x - 5*d, at.y - 5*d, at.x + 5*d, at.y + 5*d))
            }
        }
    }

    fun point(x: Float, y: Float, press: Boolean = false, travelMs: Long = 100) {
        if (!available) return
        stepAside()
        if (cursor.alpha < 1f && destination != null) { cursor.animate().cancel(); cursor.alpha = 1f }
        move(x, y, press, travelMs)
    }

    /** The cursor holds the pen: it is where the line is, without a trip of its own. */
    fun trace(x: Float, y: Float) {
        if (!available || width == 0) return
        stepAside()
        cursor.animate().cancel()
        destination = PointF(x, y)
        turn(x, y)
        cursor.translationX = x - cursor.pivotX
        cursor.translationY = y - cursor.pivotY
        cursor.alpha = 1f
    }

    /** The space the cursor takes when it points at a place. */
    fun reach(at: PointF): InkMarks.Box {
        fun span(at: Float, pivot: Float, flipped: Boolean) = if (flipped) at + pivot - side to at + pivot else at - pivot to at - pivot + side
        val (l, r) = span(at.x, cursor.pivotX, at.x + side - cursor.pivotX > width)
        val (t, b) = span(at.y, cursor.pivotY, at.y + side - cursor.pivotY > height)
        return InkMarks.Box(l.toInt(), t.toInt(), r.toInt(), b.toInt())
    }

    private fun turn(x: Float, y: Float) {
        cursor.scaleX = if (x + side - cursor.pivotX > width) -1f else 1f
        cursor.scaleY = if (y + side - cursor.pivotY > height) -1f else 1f
    }

    private fun move(x: Float, y: Float, press: Boolean, travelMs: Long) {
        val moved = destination?.equals(x, y) != true
        if (moved) destination = PointF(x, y)
        if (width == 0 || height == 0) return
        if (rocking.isStarted && (moved || press)) {
            idle.move(rocking.currentPlayTime, if (press) maxOf(travelMs, PRESS_MS) else travelMs)
        }
        val left = x - cursor.pivotX
        val top = y - cursor.pivotY
        val sx = if (x + side - cursor.pivotX > width) -1f else 1f
        val sy = if (y + side - cursor.pivotY > height) -1f else 1f
        // A move and its click often arrive before the same display frame. Scale independently
        // so the click never cancels the trip to the point or delays the injected gesture.
        if (moved || cursor.alpha == 0f) {
            cursor.animate().cancel()
            cursor.scaleX = sx
            cursor.scaleY = sy
            if (cursor.alpha == 0f) {
                cursor.translationX = left
                cursor.translationY = top
                cursor.alpha = 1f
            } else {
                cursor.animate().translationX(left).translationY(top)
                    .setDuration(travelMs).setInterpolator(glide).start()
            }
        }
        if (!press) return
        pulse.animate().cancel()
        if (style.press != CursorStyle.Press.NONE) {
            pulse.translationX = x - 31*d
            pulse.translationY = y - 31*d
            pulse.alpha = 1f
            // Start around the target, not on it.
            pulse.scaleX = .75f
            pulse.scaleY = .75f
            pulse.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(220).start()
        }
        cursor.scaleX = sx * .82f
        cursor.scaleY = sy * .74f
        cursor.animate().scaleX(sx).scaleY(sy).setDuration(PRESS_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
    }

    private companion object {
        const val PRESS_MS = 190L
        const val REST_MS = 1_600L
        const val DOT = 13f
        const val EYES = 17f / 44f
    }
}
