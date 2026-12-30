package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.ViewConfiguration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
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

    /** One of these strokes, as a finger has to go so that the content is where it should be when it lifts.
     *
     * Android tells an app once in a frame where a finger is, and many lists begin only there, not at [slop]. So the finger leaves what
     * Android takes for a press at once, and stays there for a frame.
     *
     * Lists and browsers throw what a finger lets go of. How fast it was they take from a parabola through its last 100 ms. So for a little
     * longer than that it goes along one that ends without any speed. It needs no rest then.
     *
     * Android says nothing of a finger that lies still. So this one is a pixel aside every other time.
     * @param frame how long the screen shows a picture, in milliseconds. */
    fun legs(x: Int, y: Int, dx: Float, dy: Float, slop: Float, frame: Long): List<Leg> {
        val out = minOf(1f, (slop + 1) / hypot(dx, dy))
        val legs = ArrayList<Leg>()
        var spare = 0L
        fun to(share: Float, ms: Long, aside: Int = 0, marks: Boolean = true, timed: Boolean = false) {
            val toX = x + (dx * share).roundToInt() + if (dx == 0f) aside else 0
            val toY = y + (dy * share).roundToInt() + if (dx == 0f) 0 else aside
            // One that leads nowhere is a part of the next.
            if (!marks && toX == legs.last().x && toY == legs.last().y) { spare += ms; return }
            legs += Leg(toX, toY, spare + ms, marks, timed)
            spare = 0
        }
        to(out, 1, aside = 1)
        to(out, frame / 2 + 1)
        to(out, frame - frame / 2, aside = 1)
        for (left in STEPS - 1 downTo 0) (left / STEPS.toFloat()).let { to(1 - (1 - out) * it * it, STEP_MS, (left + 1) / 2 % 2, left % 2 == 0, true) }
        return legs
    }
    private const val STEPS = 13
    /** Android looks where a finger is about as often on a fast screen. */
    private const val STEP_MS = 8L
}

/** The model's fingers. Each half of a split screen has its own, and they work at the same time. One that is held stays
 * down across separate commands. Called on the main thread. The fingers move on a thread of their own, so nothing that
 * is drawn or asked there holds them up.
 *
 * A side is the half that a touch is in. -1 is for one that has the whole screen to itself.
 * @param halves where they are, or nothing when the screen is whole.
 * @param share whether both apps let the other one have a finger of its own.
 * @param clear whether only two apps are in sight, each in its half, and nobody types there. Any thread.
 * @param lost called when Android took the touches away. Someone else is using the screen. */
internal class SkydiveGesture(private val ax: SkydiveWindows, private val screen: Rect, private val overlay: SkydiveOverlays,
    private val holdLimitMs: Long, private val halves: () -> List<Rect>, private val share: () -> Boolean, private val clear: () -> Boolean,
    private val lost: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ax).scaledTouchSlop.toFloat()
    private val density = ax.resources.displayMetrics.density
    private val display = ax.getSystemService(DisplayManager::class.java)!!.getDisplay(Display.DEFAULT_DISPLAY)
    private val thread = HandlerThread("fingers", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val hand = Handler(thread.looper)
    private val fingers = Fingers(slop.toInt(), 3 * density,
        // On Android 13 the second window is told that its finger came down when the first one did. Soon that is a long press.
        joinBy = if (Build.VERSION.SDK_INT < 34) 250 else Long.MAX_VALUE,
        // Android 15 has one number for three versions, and only the first one does not do so.
        checks = Build.VERSION.SDK_INT >= 35, keeps = Build.VERSION.SDK_INT > 35 || Build.ID.startsWith("AP4A") || Build.ID.startsWith("BP1A"),
        apart = Build.VERSION.SDK_INT == 35,
        // As Android reckons it.
        step = { (1000 / display.refreshRate).toLong() }, park = object : Fingers.Park {
            override val open get() = overlay.park.open && clear()
            override fun take(on: Boolean) { main.post { overlay.park.take(on) } }
        }, menu = { side -> halves().getOrNull(side)?.let(ax::menu) == true }, lost = { together -> main.post { taken(together) } })
    private val go = Runnable { strokes.go() }
    private val strokes: Strokes = Strokes(fingers, ::send, SystemClock::uptimeMillis) { at -> hand.removeCallbacks(go); hand.postAtTime(go, at) }

    private fun act(what: Fingers.(now: Long) -> Unit) { hand.post { fingers.what(SystemClock.uptimeMillis()); strokes.go() } }

    private fun send(gesture: GestureDescription, done: (ok: Boolean, at: Long) -> Unit) = try {
        // The answer comes on the main thread. There it is known when it reached the app.
        ax.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(description: GestureDescription) = told(true)
            override fun onCancelled(description: GestureDescription) = told(false)
            private fun told(ok: Boolean) { val at = ax.heardAt ?: SystemClock.uptimeMillis(); hand.post { done(ok, at) } }
        }, null)
    } catch (e: RuntimeException) {
        Log.w("Joyride", "Touch dispatch failed", e)
        false
    }

    /** This phone has shown that it does not take two fingers at once. */
    private var alone = false
    private var strikes = 0
    private var userAt = 0L
    /** @param still it may lie still for long enough to become Android's own drag and drop. When that ends in an event about
     * another finger, versions before 16 stop. */
    private fun lane(side: Int, still: Boolean = false) = if (alone || !share() || still && Build.VERSION.SDK_INT < 36) -1 else side

    private fun taken(together: Boolean) {
        val at = SystemClock.uptimeMillis()
        // The news of the user's finger may come a little later than this.
        if (together) main.postDelayed({
            if (userAt < at - NEWS_MS && ++strikes == 2) { alone = true; Log.w("Joyride", "This phone takes one finger at a time") }
        }, NEWS_MS)
        lost()
    }

    /** A finger of the user has come down somewhere. */
    fun met(at: Long) {
        userAt = SystemClock.uptimeMillis()
        // Later versions tell the user's finger from ours.
        if (Build.VERSION.SDK_INT in 35..36) act { now -> doubt(now, at) }
    }
    /** The pixel in the corner has felt a finger of a service come down, or go. @param from when it came down. */
    fun felt(gone: Boolean, from: Long) = act { felt(gone, from) }
    /** It has heard one of a service come down somewhere else. */
    fun heard() = act { heard() }
    /** The focus has come to its park, or has left it. */
    fun parked(on: Boolean) = act { now -> parked(on, now) }
    /** A window has come up that may need it. */
    fun arrived() = act { release() }

    /** Announces a finger in a half as soon as anybody knows of it. It takes a moment to find out where one that scrolls goes down,
     * and the other half can make room for it in the meantime.
     * @param more another scroll follows right after it.
     * @param soon false when it may have to wait. Then the focus only stays where it is. */
    inner class Coming(private val side: Int, private var more: Boolean = false, private val soon: Boolean = true) {
        private var open = side >= 0
        private var over = side < 0
        init { if (open) act { expect(side, 1, soon) } }
        /** Another one does follow, as it turns out. */
        fun goesOn() {
            if (over) return
            more = true
            if (!open) { open = true; act { expect(side, 1, soon) } }
        }
        /** Nobody has to make room for it as long as it does not know itself where it goes down. */
        suspend fun <T> aside(what: suspend () -> T): T {
            if (!open) return what()
            act { expect(side, -1, soon) }
            try { return what() } finally { act { expect(side, 1, soon) } }
        }
        /** @return what to do when the last finger of this one waits for its turn. Nobody has to expect it any longer. */
        fun last(): Fingers.() -> Unit {
            if (more || !open) return {}
            open = false
            return { expect(side, -1, soon) }
        }
        /** @param done whether it scrolled. If not, whatever was to follow may not come either. */
        fun over(done: Boolean) {
            over = true
            if (!open) return
            open = false
            val end = Runnable { act { expect(side, -1, soon) } }
            if (more && done) main.postDelayed(end, SOON_MS) else end.run()
        }
    }

    /** What a finger goes down on. A browser needs the focus for longer than another app, or it drops what the finger does.
     * @param page whether it is a web page. Null when nobody has asked yet.
     * @param find asks. That is only done when the other half is at work too, and until then it counts as a page. */
    class Ground(internal val page: Boolean?, internal val find: ((Boolean) -> Unit) -> Unit = {})

    /** @param on for how long its window needs the focus, on an app and on a page.
     * @param whole Android gets it in one piece. The other finger can only join before or after it.
     * @param after what must happen before anybody else touches.
     * @param keys words for this half come right after it. Nobody touches the other one until they are in.
     * @param sure called once when it only waits for its turn.
     * @param lands called when it goes down.
     * @param then done as soon as it waits for its turn
     * @param still see [tap]
     * @param fits whether the place is still the right one. Asked when it can soon go down, and again if that takes longer. */
    private suspend fun touch(lane: Int, side: Int, x: Float, y: Float, legs: List<Leg>, on: Pair<Long, Long>, ground: Ground, whole: Boolean,
        twice: Boolean = false, after: (suspend () -> Unit)? = null, keys: Boolean = false, sure: () -> Unit = {}, lands: () -> Unit = {}, then: Fingers.() -> Unit = {},
        still: () -> Boolean = { true }, fits: suspend () -> Boolean): Reply = coroutineScope {
        val over = CompletableDeferred<Reply>()
        lateinit var finger: Finger
        finger = Finger(lane, x.toInt(), y.toInt(), legs, binds(on, ground.page), side, whole, twice, keeps = after != null, keys = keys, out = out(side, x, y), over = { over.complete(it) },
            ask = asks({ finger }, sure, fits), still = shows(still, lands), wonder = wonders({ finger }, on, ground))
        try {
            act { add(finger, ground.page); then() }
            over.await().also { if (it == Reply.DONE) after?.invoke() }
        } finally {
            act { take(finger) }
            coroutineContext.cancelChildren()
        }
    }

    /** A little way into the other half. A finger stays with the window it went down in, and presses nothing of it from there. */
    private fun out(side: Int, x: Float, y: Float): Pair<Int, Int>? {
        val all = halves()
        val mine = all.getOrNull(side) ?: return null
        val other = all.getOrNull(1 - side) ?: return null
        val far = (OUT_DP * density).toInt()
        return when {
            mine.bottom <= other.top -> x.toInt() to other.top + far
            mine.top >= other.bottom -> x.toInt() to other.bottom - far
            mine.right <= other.left -> other.left + far to y.toInt()
            else -> other.right - far to y.toInt()
        }
    }

    private fun binds(on: Pair<Long, Long>, page: Boolean?) = if (page == false) on.first else on.second
    private fun wonders(finger: () -> Finger, on: Pair<Long, Long>, ground: Ground): (() -> Unit)? =
        if (ground.page != null) null else ({ ground.find { page -> act { know(finger(), binds(on, page), page) } } })

    /** Do something that moves the focus to this half without a finger. Android does that for every view that is asked to do
     * anything. Nobody in the other half needs the focus then, and whoever will need it there waits until it has settled.
     * @param then does it. What it gets is to be called right before. Until then nobody in the other half can press anything,
     * so it had better not ask a busy app.
     * @return what that returned, or STALE when everything was called off. */
    suspend fun turn(side: Int, then: suspend (now: () -> Unit) -> Reply?): Reply? {
        if (side < 0) return then {}
        val free = CompletableDeferred<Reply>()
        val turn = Finger(side, 0, 0, emptyList(), 0, over = { free.complete(it) })
        fun turned() = act { now -> turned(turn, now) }
        try {
            act { add(turn) }
            return if (free.await() == Reply.DONE) then(::turned) else Reply.STALE
        } finally { turned() }
    }

    /** Keys and words go to whatever has the focus. So nobody touches the other half until these are in, for a second at most.
     * @param side where they go. On a whole screen it does not matter.
     * @param more others follow at once, if these get in
     * @param then gets them in, and says whether that has worked. What it is given says whether the other half has been left alone until now,
     * and will be for one more second. And when the focus was last called there. Not called when everything was called off. */
    suspend fun types(side: Int, more: Boolean, then: suspend (still: suspend () -> Boolean, called: Long) -> Boolean) {
        val free = CompletableDeferred<Reply>()
        var called = 0L
        val turn = Finger(maxOf(side, 0), 0, 0, emptyList(), 0, keys = true, over = { called = fingers.calledTo(1 - maxOf(side, 0)); free.complete(it) })
        var done = false
        try {
            act { add(turn) }
            if (free.await() == Reply.DONE) done = then({ CompletableDeferred<Boolean>().also { act { now -> it.complete(types(turn, now)) } }.await() }, called)
        } finally { act { now -> typed(turn, done, done && more, now) } }
    }

    /** A press may have to wait for the other half. Its pointer goes there at once, but nothing rings before it presses: the
     * ring lies around the place, and then nobody could tell whether that still looks as it did. */
    private fun shows(still: () -> Boolean, lands: () -> Unit) = { still().also { if (it) main.post(lands) } }

    private fun CoroutineScope.asks(finger: () -> Finger, sure: () -> Unit, fits: suspend () -> Boolean): () -> Unit {
        var told = false
        return { launch {
            if (!fits()) return@launch act { take(finger()) }
            act { now -> answer(finger(), now) }
            if (!told) sure()
            told = true
        } }
    }

    /** @param alone nobody may touch the other half meanwhile either.
     * @param fits asked when it can soon go down. @param still asked right before that, on the thread of the fingers.
     * @param after what must happen before anybody else touches. @param keys words for this half come right after it.
     * @param then done as soon as it waits for its turn */
    suspend fun tap(side: Int, x: Float, y: Float, long: Boolean, ground: Ground, twice: Boolean = false, alone: Boolean = false, after: (suspend () -> Unit)? = null,
        keys: Boolean = false, then: Fingers.() -> Unit = {}, still: () -> Boolean = { true }, fits: suspend () -> Boolean): Reply {
        if (holds(if (alone) -1 else side) || !screen.contains(x.toInt(), y.toInt())) return Reply.FAILED
        val leg = Leg(x.toInt(), y.toInt(), if (long) maxOf(ViewConfiguration.getLongPressTimeout() + 200L, LONG_MS) else TAP_MS)
        val lane = if (alone) -1 else lane(side, long)
        val on = if (long) holding else Fingers.HELD to Fingers.PAGE_MS
        return touch(lane, side, x, y, listOf(leg), on, ground, !long, twice, after, keys && !long && side >= 0, { overlay.point(x, y, false, stays = true) },
            { overlay.point(x, y, true) }, then = then, still = still, fits = fits)
    }
    /** Once a view has made a long press of it, it no longer matters where the focus is. */
    private val holding get() = ViewConfiguration.getLongPressTimeout() + 80L to Fingers.HELD

    /** Take the bar between two halves to where it lets go. It follows only a slow finger. */
    suspend fun pull(from: PointF, to: PointF): Reply =
        if (holds(-1)) Reply.FAILED else touch(-1, -1, from.x, from.y, listOf(Leg(to.x.toInt(), to.y.toInt(), 1_500)), 0L to 0L, Ground(false), true) { true }

    /** Scroll the content by a distance, not by a flick. The finger stops before it lifts.
     * @param page whether it is a web page
     * @param coming what has announced it
     * @param fits asked before every stroke, when it is its turn: whether a finger there still lands where it should. */
    suspend fun scroll(side: Int, x: Float, y: Float, dx: Float, dy: Float, bounds: Rect?, page: Boolean, coming: Coming, fits: suspend (Float, Float) -> Boolean): Reply {
        if (holds(side)) return Reply.FAILED
        // Stay out of the strips where Android opens its own panels or goes back.
        val area = RectF(screen).apply { inset(30 * density, 48 * density) }
        if (bounds != null) {
            val inner = RectF(bounds).apply { inset(4 * density, 4 * density) }
            if (inner.width() > 48 * density && inner.height() > 48 * density) area.intersect(inner)
        }
        val across = x.coerceIn(area.left, area.right)
        val down = y.coerceIn(area.top, area.bottom)
        val strokes = WheelPath.strokes(y, dy, area.top, area.bottom, slop).map { (a, b) -> RectF(across, a, across, b) } +
            WheelPath.strokes(x, dx, area.left, area.right, slop).map { (a, b) -> RectF(a, down, b, down) }
        for (it in strokes) swipe(side, it.left, it.top, it.right - it.left, it.bottom - it.top, page, if (it === strokes.last()) coming.last() else ({}), fits)
            .let { reply -> if (reply != Reply.DONE) return reply }
        return if (strokes.isEmpty()) Reply.FAILED else Reply.DONE
    }

    /** How long the screen shows a picture. Some are slower than this as long as nothing moves, but not when somebody touches them. */
    private fun frame() = minOf(34L, ceil(1000 / display.refreshRate).toLong())

    private suspend fun swipe(side: Int, x: Float, y: Float, dx: Float, dy: Float, page: Boolean, then: Fingers.() -> Unit, fits: suspend (Float, Float) -> Boolean) =
        touch(lane(side), side, x, y, WheelPath.legs(x.toInt(), y.toInt(), dx, dy, slop, frame()), 0L to Fingers.HELD, Ground(page), false,
            then = then) { fits(x, y) }

    /** Throw the content as far as it goes. @param page and @param fits as in [scroll] */
    suspend fun fling(side: Int, down: Boolean, bounds: Rect?, page: Boolean, fits: suspend (Float, Float) -> Boolean): Reply {
        if (holds(side)) return Reply.FAILED
        // A list may say that it goes on beyond the screen.
        val area = RectF(screen).apply { if (bounds != null && !intersect(RectF(bounds))) return Reply.FAILED; inset(0f, maxOf(48 * density, height() * .15f)) }
        val x = area.centerX()
        val (from, to) = if (down) area.bottom to area.top else area.top to area.bottom
        return touch(lane(side), side, x, from, listOf(Leg(x.toInt(), to.toInt(), 70)), 0L to Fingers.HELD, Ground(page), true) { fits(x, from) }
    }

    /** A finger that stays down until its command to lift. */
    private class Held(val side: Int, var x: Float, var y: Float) {
        var pointer: SkydivePointer? = null
        lateinit var finger: Finger
        /** When it was down. */
        @Volatile var since = 0L
        var movedAt = 0L
        val landed = CompletableDeferred<Reply>()
        val over = CompletableDeferred<Reply>()
        lateinit var expiry: Runnable
    }
    private val held = HashMap<Long, Held>()
    /** Each number is for one finger. A cancel may arrive before its down. */
    private val used = HashSet<Long>()

    /** Whether a finger is held in this half, or one that has the whole screen. One that is held in the other half is only
     * waited for. */
    fun holds(side: Int) = held.values.any { it.side < 0 || it.side == side }
    fun has(id: Long) = id in held
    /** The half a held finger is in. */
    fun side(id: Long) = held[id]?.side ?: -1

    /** Where Android opens its own panels or goes back. It takes such a finger from the apps, and the one in the other half too. */
    private fun edge(x: Float, y: Float) = x < 30 * density || x > screen.width() - 30 * density || y < 48 * density || y > screen.height() - 48 * density

    /** @param half the half it is in, also when it may leave that and has the whole screen. The other parameters are as in [tap]. */
    suspend fun down(id: Long, side: Int, half: Int, x: Float, y: Float, ground: Ground, still: () -> Boolean = { true }, fits: suspend () -> Boolean): Reply = coroutineScope {
        if (!used.add(id) || holds(side) || !screen.contains(x.toInt(), y.toInt())) return@coroutineScope Reply.FAILED
        val touch = Held(side, x, y)
        touch.finger = Finger(if (edge(x, y)) -1 else lane(side, true), x.toInt(), y.toInt(), emptyList(), binds(holding, ground.page), half, open = true, out = out(half, x, y),
            landed = { touch.since = SystemClock.uptimeMillis(); touch.landed.complete(Reply.DONE) }, over = { touch.landed.complete(it); touch.over.complete(it) },
            ask = asks({ touch.finger }, { touch.pointer = overlay.point(x, y, false, stays = true).also { it.held = true } }, fits),
            still = shows(still) { if (held[id] === touch) overlay.point(touch.x, touch.y, true, held = touch.pointer) },
            wonder = wonders({ touch.finger }, holding, ground))
        touch.expiry = Runnable { cancel(id) }
        held[id] = touch
        main.postDelayed(touch.expiry, holdLimitMs)
        act { add(touch.finger, ground.page) }
        var reply = Reply.STALE
        try { reply = touch.landed.await() } finally {
            if (reply != Reply.DONE) { forget(id, touch); act { take(touch.finger) } }
            coroutineContext.cancelChildren()
        }
        reply
    }

    suspend fun move(id: Long, x: Float, y: Float): Reply {
        val touch = held[id] ?: return Reply.STALE
        // It may still be on its way down. Nothing would take it away then.
        if (touch.landed.await() != Reply.DONE || !screen.contains(x.toInt(), y.toInt())) return Reply.STALE
        if (x.toInt() == touch.x.toInt() && y.toInt() == touch.y.toInt()) return Reply.DONE
        val ms = (hypot(x - touch.x, y - touch.y) / density / 3f).toLong().coerceIn(32, 250)
        overlay.point(x, y, false, ms, touch.pointer)
        touch.x = x
        touch.y = y
        val there = CompletableDeferred<Boolean>()
        act { now -> move(touch.finger, Leg(x.toInt(), y.toInt(), ms) { there.complete(it) }, now) }
        val ok = there.await()
        touch.movedAt = SystemClock.uptimeMillis()
        if (!ok) { forget(id, touch); act { take(touch.finger) } }
        return if (ok && held[id] === touch) Reply.DONE else Reply.STALE
    }

    suspend fun up(id: Long): Reply {
        val touch = held[id] ?: return Reply.STALE
        if (touch.landed.await() != Reply.DONE) return Reply.STALE
        // A finger that lifts while moving throws what it holds. One that never moved is a press and hold,
        // or the model would have clicked. Lifted at once it would open what it was meant to pick.
        val now = SystemClock.uptimeMillis()
        val rest = if (touch.movedAt == 0L) ViewConfiguration.getLongPressTimeout() + 300L - (now - touch.since)
            else Fingers.STILL_MS - (now - touch.movedAt)
        act { lift(touch.finger, maxOf(0, rest), it) }
        return touch.over.await().also { forget(id, touch) }
    }

    private fun forget(id: Long, touch: Held) {
        touch.pointer?.held = false
        main.removeCallbacks(touch.expiry)
        held.remove(id, touch)
    }

    /** Take a held finger away without pressing or dropping anything. Lifting it would do either. Without a number, take
     * away whatever is down, or was about to be. */
    fun cancel(id: Long? = null) {
        if (id != null) used += id
        for ((one, touch) in held.toList()) if (id == null || one == id) {
            forget(one, touch)
            // Taken one after the other, the first would leave without letting go of what it presses.
            if (id != null) act { take(touch.finger) }
        }
        if (id == null) act { takeAll() }
    }

    /** @param over called when the pixel in the corner is no longer needed. */
    fun close(over: () -> Unit) {
        cancel()
        val end = SystemClock.uptimeMillis() + HEAL_MS
        act { finish() }
        hand.post(object : Runnable {
            override fun run() {
                if (!fingers.through && SystemClock.uptimeMillis() < end) { hand.postDelayed(this, 20); return }
                thread.quitSafely()
                main.post(over)
            }
        })
    }

    companion object {
        /** How long a finger is down for a short press. */
        const val TAP_MS = 45L
        /** Some apps count by themselves, up to half a second. */
        private const val LONG_MS = 600L
        private const val OUT_DP = 24
        private const val NEWS_MS = 300L
        /** For the next command to come after the one before it. */
        private const val SOON_MS = 150L
        /** For Android to get back to normal after the last touch. It is hardly ever needed. */
        private const val HEAL_MS = 3_000L
    }
}
