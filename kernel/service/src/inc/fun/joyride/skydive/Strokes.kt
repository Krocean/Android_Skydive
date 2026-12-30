package inc.`fun`.joyride.skydive

import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import inc.`fun`.joyride.skydive.Fingers.Stop
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** Brings what [Fingers] plans to Android, slice by slice. One thread only: Android builds gestures in a place they share.
 * @param send gives Android a gesture. The answer comes later, with the time when it reached the app. If this is false there will
 * be none.
 * @param now the time in milliseconds, on the clock that touches have.
 * @param wake calls [go] at a time. A later call replaces the one before. */
internal class Strokes(private val fingers: Fingers, private val send: (GestureDescription, (ok: Boolean, at: Long) -> Unit) -> Boolean,
    private val now: () -> Long, private val wake: (Long) -> Unit) {

    /** Send what is due. To be called after every change. */
    fun go() {
        while (true) {
            val slice = fingers.next(now()) ?: break
            // Android throws for a place outside the screen, and nobody would catch that on this thread.
            val gesture = runCatching { gesture(slice) }.getOrNull()
            if (gesture != null && send(gesture) { ok, at -> fingers.report(slice, ok, now(), at); go() }) { fingers.took(slice, now()); continue }
            fingers.report(slice, null, now())
            if (fingers.finished) break
        }
        if (fingers.wake != Long.MAX_VALUE) wake(fingers.wake)
    }

    private fun gesture(slice: Fingers.Slice) = GestureDescription.Builder().apply {
        for (piece in slice.pieces) {
            val path = path(piece.way)
            val ms = piece.end - piece.start
            val stroke = if (piece.lands) StrokeDescription(path, piece.start, ms, !piece.lifts)
                // Nobody has ever sent the stroke that the last one goes on with.
                else (if (slice.ends) StrokeDescription(path, 0, 1, true) else piece.finger.stroke as StrokeDescription)
                    .continueStroke(path, piece.start, ms, !piece.lifts)
            piece.finger.stroke = stroke
            addStroke(stroke)
        }
    }.build()

    /** Android goes along a path at one pace. Where a finger should be slower, or rest, its path goes to and fro until it is
     * long enough. That is less than half a pixel aside, and nothing of it is left when Android makes whole pixels of it. */
    private fun path(way: List<Stop>) = Path().apply {
        moveTo(way[0].x.toFloat(), way[0].y.toFloat())
        val parts = way.zipWithNext().filter { (a, b) -> b.at > a.at }
        fun length(a: Stop, b: Stop) = hypot((b.x - a.x).toFloat(), (b.y - a.y).toFloat())
        val pace = parts.maxOf { (a, b) -> length(a, b) / (b.at - a.at) }
        if (pace > 0) for ((a, b) in parts) {
            val own = length(a, b)
            val all = pace * (b.at - a.at)
            val more = sqrt(maxOf(0f, all * all - own * own))
            val turns = if (more < 1) 1 else 2 * ceil(more / (2 * ASIDE_PX)).toInt()
            for (i in 1..turns) {
                val along = i.toFloat() / turns
                val aside = if (i % 2 == 0 || turns == 1) 0f else more / turns
                val x = a.x + (b.x - a.x) * along + if (own == 0f) aside else aside * (a.y - b.y) / own
                val y = a.y + (b.y - a.y) * along + if (own == 0f) 0f else aside * (b.x - a.x) / own
                // Android takes no path that leaves the screen there.
                lineTo(maxOf(0f, x), maxOf(0f, y))
            }
        }
    }

    private companion object { const val ASIDE_PX = .4f }
}
