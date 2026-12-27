package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewConfiguration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/** Where a wheel turn puts the finger down and lifts it. Pure arithmetic, in screen pixels. */
internal object WheelPath {
    /** @return start and end of each stroke along one axis. A view starts to move only after
     * [slop], so every stroke travels that much further than the content does. */
    fun strokes(from: Float, distance: Float, low: Float, high: Float, slop: Float, most: Int = 6): List<Pair<Float, Float>> {
        val room = high - low - slop
        if (abs(distance) < 1f || room < 24f) return emptyList()
        var left = abs(distance)
        val way = sign(distance)
        return buildList {
            while (left >= 1f && size < most) {
                val part = minOf(left, room)
                val travel = (part + slop) * way
                // Begin at the pointer when the stroke fits, otherwise as near to it as it can.
                val start = from.coerceIn(low + maxOf(0f, -travel), high - maxOf(0f, travel))
                add(start to start + travel)
                left -= part
            }
        }
    }
}

/** A continued stroke keeps one Android pointer down across separate commands. Main thread only. */
internal class SkydiveGesture(private val ax: SkydiveWindows, private val screen: Rect,
    private val overlay: SkydiveOverlays, private val holdLimitMs: Long) {
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ax).scaledTouchSlop.toFloat()
    private val density = ax.resources.displayMetrics.density
    private var held: Touch? = null
    private var lastId = 0L
    private var dispatched = 0L
    /** Touches Android has not reported the end of. */
    private var flying = 0
    /** A swipe is between its two halves, with the finger still down. */
    private var open = false
    /** Android turned the last touch down, or there was no room for it. Nobody else touched the screen. */
    var refused = false
        private set
    /** Set when Android took a touch away. Someone else is using the screen. */
    var lost: () -> Unit = {}

    private inner class Touch(val id: Long, var x: Float, var y: Float) {
        var stroke = StrokeDescription(at(x, y), 0, 16, true)
        var movedAt = 0L
        val since = SystemClock.uptimeMillis()
        val expiry = Runnable { if (held === this) cancel() }
    }

    val holding get() = held != null
    /** One touch at a time. On a split screen the other half may be in the middle of one. */
    private val finger = Mutex()
    private suspend fun turn(touch: suspend () -> Boolean) = finger.withLock { touch() }

    private fun at(x: Float, y: Float) = Path().apply { moveTo(x, y) }
    private fun line(x: Float, y: Float, toX: Float, toY: Float) = at(x, y).apply { lineTo(toX, toY) }

    /** @param fits asked last, when it is this touch's turn. @param after what must happen before anybody else touches. */
    suspend fun tap(x: Float, y: Float, long: Boolean, twice: Boolean = false, after: suspend () -> Unit = {}, fits: suspend () -> Boolean = { true }) =
        turn { if (!fits()) { refused = false; false } else press(x, y, long, twice).also { if (it) after() } }

    private suspend fun press(x: Float, y: Float, long: Boolean, twice: Boolean): Boolean {
        refused = false
        if (held != null || !screen.contains(x.toInt(), y.toInt())) return no()
        overlay.point(x, y, true)
        if (long) return stroke(StrokeDescription(at(x, y), 0, ViewConfiguration.getLongPressTimeout() + 200L))
        // Both taps in one gesture. Android keeps the time between them, however busy the phone is.
        val second = if (twice) StrokeDescription(at(x, y), TAP_MS + GAP_MS, TAP_MS) else null
        return stroke(StrokeDescription(at(x, y), 0, TAP_MS), second)
    }

    /** Take the bar between two halves to where it lets go. It follows only a slow finger. */
    suspend fun pull(from: PointF, to: PointF): Boolean {
        refused = false
        return held == null && turn { stroke(StrokeDescription(line(from.x, from.y, to.x, to.y), 0, 1_500)) }
    }

    /** Scroll the content by a distance, not by a flick. The finger stops before it lifts.
     * @param fits asked before every stroke, when it is its turn: whether a finger there still lands where it should. */
    suspend fun scroll(x: Float, y: Float, dx: Float, dy: Float, bounds: Rect?, fits: suspend (Float, Float) -> Boolean = { _, _ -> true }): Boolean {
        refused = false
        if (held != null) return no()
        // Stay out of the strips where Android opens its own panels or goes back.
        val area = RectF(screen).apply { inset(30 * density, 48 * density) }
        if (bounds != null) {
            val inner = RectF(bounds).apply { inset(4 * density, 4 * density) }
            if (inner.width() > 48 * density && inner.height() > 48 * density) area.intersect(inner)
        }
        val across = x.coerceIn(area.left, area.right)
        val down = y.coerceIn(area.top, area.bottom)
        var sent = false
        for ((a, b) in WheelPath.strokes(y, dy, area.top, area.bottom, slop)) {
            if (!swipe(across, a, across, b, fits)) return false
            sent = true
        }
        for ((a, b) in WheelPath.strokes(x, dx, area.left, area.right, slop)) {
            if (!swipe(a, down, b, down, fits)) return false
            sent = true
        }
        return sent || no()
    }

    private fun no(): Boolean { refused = true; return false }

    /** Browsers draw ahead of a fast finger and throw what it lets go of. Covering the last few pixels
     * slowly leaves the content where the finger is. */
    private suspend fun swipe(x: Float, y: Float, toX: Float, toY: Float, fits: suspend (Float, Float) -> Boolean): Boolean = turn {
        if (!fits(x, y)) { refused = false; return@turn false }
        val way = hypot(toX - x, toY - y)
        val near = 1 - minOf(EASE_PX, way / 2) / way
        val midX = x + (toX - x) * near
        val midY = y + (toY - y) * near
        val moving = StrokeDescription(line(x, y, midX, midY), 0, (way / density / 2.4f).toLong().coerceIn(120, 280), true)
        open = true
        try {
            // Between the halves a cancel may already have taken the finger away.
            stroke(moving) && open &&
                withContext(NonCancellable) { stroke(moving.continueStroke(line(midX, midY, toX, toY), 0, EASE_MS, false)) }
        } finally { open = false }
    }

    /** Throw the content as far as it goes. @param fits as in [scroll] */
    suspend fun fling(down: Boolean, bounds: Rect?, fits: suspend (Float, Float) -> Boolean = { _, _ -> true }): Boolean {
        refused = false
        val area = RectF(bounds ?: screen).apply { inset(0f, maxOf(48 * density, height() * .15f)) }
        val x = area.centerX()
        val (from, to) = if (down) area.bottom to area.top else area.top to area.bottom
        return turn { if (fits(x, from)) stroke(StrokeDescription(line(x, from, x, to), 0, 70)) else { refused = false; false } }
    }

    suspend fun down(id: Long, x: Float, y: Float): Boolean {
        refused = false
        if (held != null || id <= lastId || !screen.contains(x.toInt(), y.toInt())) return no()
        lastId = id
        overlay.point(x, y, true)
        val touch = Touch(id, x, y)
        held = touch
        main.postDelayed(touch.expiry, holdLimitMs)
        return sent(touch, touch.stroke)
    }

    suspend fun move(id: Long, x: Float, y: Float): Boolean {
        val touch = held?.takeIf { it.id == id } ?: return false
        if (!screen.contains(x.toInt(), y.toInt())) return false
        // Android rejects an empty continuation. Keep the existing pointer instead.
        if (x == touch.x && y == touch.y) return true
        val ms = (hypot(x - touch.x, y - touch.y) / density / 3f).toLong().coerceIn(32, 250)
        overlay.point(x, y, false, ms, held = true)
        touch.stroke = touch.stroke.continueStroke(line(touch.x, touch.y, x, y), 0, ms, true)
        touch.x = x
        touch.y = y
        return sent(touch, touch.stroke).also { touch.movedAt = SystemClock.uptimeMillis() }
    }

    suspend fun up(id: Long): Boolean {
        val touch = held?.takeIf { it.id == id } ?: return false
        // A finger that lifts while moving throws what it holds. One that never moved is a press and hold,
        // or the model would have clicked. Lifted at once it would open what it was meant to pick.
        val now = SystemClock.uptimeMillis()
        val rest = if (touch.movedAt == 0L) ViewConfiguration.getLongPressTimeout() + 300L - (now - touch.since)
            else STILL_MS - (now - touch.movedAt)
        if (rest > 0) delay(rest)
        if (held !== touch) return false
        clear(touch)
        return withContext(NonCancellable) { stroke(touch.stroke.continueStroke(at(touch.x, touch.y), 0, 1, false)) }
    }

    private suspend fun sent(touch: Touch, stroke: StrokeDescription): Boolean {
        val ok = stroke(stroke)
        if (!ok) clear(touch)
        return ok && held === touch
    }

    private fun clear(touch: Touch) {
        main.removeCallbacks(touch.expiry)
        if (held === touch) held = null
    }

    /** Take the finger away without pressing or dropping anything. Lifting it would do either,
     * so start another touch on Joyride's own corner pixel, which makes Android cancel this one. */
    fun cancel(id: Long? = null) {
        // A cancel may arrive before its down, or after a later gesture has begun.
        if (id != null) {
            if (id < lastId) return
            lastId = id
            if (held == null) return
        }
        if (drop()) send(StrokeDescription(at(.5f, .5f), 0, 1)) {}
    }

    /** Forget the touch without sending another. A real finger has taken its place, and Android has
     * cancelled ours. A new one would cancel theirs.
     * @return whether there was one. */
    fun drop(): Boolean {
        val touching = held != null || open || flying > 0
        held?.let(::clear)
        open = false
        return touching
    }

    private suspend fun stroke(stroke: StrokeDescription, second: StrokeDescription? = null) = suspendCancellableCoroutine { next ->
        val mine = dispatched + 1
        flying++
        send(stroke, second) { ok ->
            flying--
            if (ok == null) refused = true
            // A later touch of our own replaces this one too. That is not the user.
            else if (!ok && dispatched == mine) lost()
            if (next.isActive) next.resume(ok == true)
        }
    }

    private fun send(stroke: StrokeDescription, second: StrokeDescription? = null, done: (Boolean?) -> Unit) {
        val gesture = GestureDescription.Builder().addStroke(stroke).apply { if (second != null) addStroke(second) }.build()
        dispatched++
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(description: GestureDescription) = done(true)
            override fun onCancelled(description: GestureDescription) = done(false)
        }
        val accepted = try { ax.dispatchGesture(gesture, callback, main) }
        catch (e: RuntimeException) {
            Log.w("Joyride", "Touch dispatch failed", e)
            false
        }
        if (!accepted) done(null)
    }

    private companion object {
        /** Android and Chrome both forget a finger's speed after 40 ms without movement. */
        const val STILL_MS = 60L
        const val EASE_PX = 8f
        const val EASE_MS = 100L
        const val TAP_MS = 45L
        const val GAP_MS = 80L
    }
}
