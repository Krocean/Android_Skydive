package inc.`fun`.joyride.skydive

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A straight piece of a finger's way, in whole pixels. One that leads nowhere is a rest.
 * @param marks an app has to hear when the finger is there. Android tells it where a finger is only now and then, and at the end of
 * whatever it was sent in one piece.
 * @param timed an app reckons with the time that this takes. So a finger that was held up on it goes at once where it would be by then.
 * @param reached told whether the finger got there. */
internal class Leg(val x: Int, val y: Int, val ms: Long, val marks: Boolean = false, val timed: Boolean = false, val reached: (Boolean) -> Unit = {})

/** One touch, from the place where it goes down. One without a way only asks for the focus: as soon as this is over somebody
 * moves it to its half without a finger, and says so with [Fingers.turned].
 * @param lane the half of a split screen it has to itself. -1 when nobody else may touch meanwhile.
 * @param half the half it goes down in, also when it has the whole screen. -1 for neither.
 * @param binds how long its window has to keep the focus from then on, or the app forgets what the finger does.
 * [Fingers.HELD] when that is for as long as it is down.
 * @param whole Android gets its one leg in one piece, so that nothing can stretch it.
 * @param twice it goes down once more, [Fingers.GAP_MS] later.
 * @param open it stays down until somebody lifts it.
 * @param keeps nobody else goes down after it until it is taken.
 * @param keys something for its half comes right after it and cannot wait, mostly words, and those go to whatever has the focus. Until they are
 * in nobody comes down in the other half. One without a way is for the words themselves: they can go in as soon as it is over, and
 * [Fingers.typed] says when they are.
 * @param out a place outside of its window, where it presses nothing any more. Null when nobody can be down beside it.
 * @param ask whether its place is still the right one. It is called when the finger can soon go down, and
 * [Fingers.answer] says yes. Null when that does not matter.
 * @param still a last look right before it goes down. It takes next to no time.
 * @param wonder what it goes down on, and so how long it [binds], is not known yet, and matters now because the other half
 * is at work too. Called once. [Fingers.know] says it.
 * @param over told once how it ended. */
internal class Finger(val lane: Int, val startX: Int, val startY: Int, legs: List<Leg>, internal var binds: Long, val half: Int = lane,
    val whole: Boolean = false, val twice: Boolean = false, internal var open: Boolean = false, val keeps: Boolean = false, val keys: Boolean = false,
    val out: Pair<Int, Int>? = null, val ask: (() -> Unit)? = null, val still: () -> Boolean = { true }, internal var wonder: (() -> Unit)? = null,
    val landed: () -> Unit = {}, val over: (Reply) -> Unit = {}) {
    internal val legs = ArrayDeque(legs)
    /** Nobody has said yet what it is on, and [binds] is what would be right on a page. */
    internal var strange = wonder != null
    internal val silent = legs.isEmpty() && !open
    /** Where it is meant to lift. */
    internal val endX = legs.lastOrNull()?.x ?: startX
    internal val endY = legs.lastOrNull()?.y ?: startY
    /** What happens when it lifts before that: next to nothing to what goes up or down, but something that goes sideways could be
     * thrown away, a button clicks, and what is held would be dropped. */
    internal val harm = if (lane == Fingers.GUARD) -1 else if (open) 3 else if (endX == startX && endY == startY) 2 else if (abs(endX - startX) > abs(endY - startY)) 1 else 0
    /** It scrolls. That works without the focus too, as long as nobody takes that from its window meanwhile. */
    internal val glides = harm in 0..1
    /** Where Android has it when everything that was sent is over. */
    internal var x = startX
    internal var y = startY
    /** Where its leg began, and how much of that is done. */
    internal var fromX = startX
    internal var fromY = startY
    internal var gone = 0L
    /** When what it was sent is over, and how long it lies still after that. */
    internal var free = 0L
    internal var rest = 0L
    /** The same moment by the times that Android writes on what it does. See [Fingers.early]. */
    internal var lies = 0L
    /** The last slice in which it did something. */
    internal var slice: Fingers.Slice? = null
    /** What whoever brings the slices to Android has made of the last one. */
    var stroke: Any? = null
    /** The number Android gives it. The first finger has 0, and every later one the next until all are up. */
    internal var id = -1
    /** Until when the last yes counts. */
    internal var sure = if (ask == null) Long.MAX_VALUE else 0L
    internal var asked = false
    internal var since = 0L
    /** When it goes down, and when it is up again. */
    internal var from = 0L
    internal var until = Long.MAX_VALUE
    /** Somebody who came later has gone down before it. */
    internal var passed = false
    internal var taken = false
    /** It lies still until it is forgotten how fast it was. */
    internal var stopped = false
    /** Whether it is on the part of its way that is [Leg.timed]: 1 when that begins in what is being sent. */
    internal var timed = 0
    /** How long it was held up there. */
    internal var behind = 0L
    /** It goes at once to where it should be. */
    internal var jumps = false
    /** What Android was sent when it had had nothing to do in the meantime. Its report says for how long. */
    internal var gap: Fingers.Slice? = null
    /** Nobody knows for sure when it was where. */
    internal var vague = false
    /** It could lift, but a report is still to come that says whether it may. */
    internal var waits = false
    /** What an app has heard of its way. */
    internal val track = ArrayList<Pair<Fingers.Slice, Fingers.Piece>>()
    /** It was not alone then, and whether it was to lift all the same. */
    internal var backing = false
    internal var lifts = false
    internal var done = false
    internal val left get() = if (open) Long.MAX_VALUE else legs.sumOf { it.ms } - gone
}

/** Plans the touches of several fingers, so that each half of a split screen has one of its own.
 *
 * Android takes the touches of a service as one gesture after another, and a gesture can go on with the fingers of
 * the last one. So everything that is down is moved on in short slices, and another finger comes in with the next.
 * Nothing here waits or knows Android. Whoever calls says what time it is, in milliseconds.
 *
 * Android has rules that it does not check, or answers by taking every finger away:
 * - A gesture goes on with all fingers that are still down, from exactly where they are. One that joins them comes
 *   a moment later.
 * - A gesture that is cancelled ends in an event about one finger only: the first of those that are down when
 *   everything it was sent is over. While two are down, that leaves Android with fingers that nobody lifts. So two are
 *   never cancelled on purpose. [Mender] puts right what others did.
 * - That finger has to be down already, or some versions stop. So the first one leaves only when the next one is.
 *
 * Every finger that goes down also takes the focus to its half, a little later. An app whose window loses it under a finger
 * forgets that one: a view neither clicks nor opens its menu, and a browser stops to scroll. Nobody reports that. So
 * nobody comes down in the other half as long as a finger binds the focus, and one that will bind it comes only when the
 * focus has settled.
 *
 * Two halves that are both at work would keep each other waiting all the time then. But the focus can be parked, in a window that
 * is in neither of them. No finger takes it from there, so nobody loses it, and to press or scroll something nobody needs it.
 * Only keys go where the focus is. It goes back for them, and when one half has nothing more to do.
 *
 * A menu closes when a finger comes down outside of it. Android tells it so only of a finger that comes when nobody else is down, and
 * never of one on a window above it. So that the menu of one half stays while the other half works, a finger that does nothing comes
 * right before the one that works there: a guard, on our own pixel in the corner. It leaves as soon as it may.
 *
 * @param slop how far a finger moves before Android takes it for more than a press, in pixels.
 * @param pace pixels in a millisecond for a finger that goes back to where it came from.
 * @param joinBy how long after the first finger another one may join it.
 * @param checks whether Android can be left with fingers that nobody lifts.
 * @param keeps whether it is known to do so.
 * @param apart whether two that Android gets in one piece may not be down together. The last one would leave before Android
 * has reported the other one gone.
 * @param step how often Android looks where the fingers are.
 * @param park where the focus can be kept from both halves. Null when there is no such place.
 * @param menu whether something is up in a half that may close when a finger comes down outside of it.
 * @param lost told when somebody else took the fingers away, and whether two were at work. */
internal class Fingers(private val slop: Int, private val pace: Float, private val joinBy: Long, private val checks: Boolean, keeps: Boolean,
    private val apart: Boolean, private val step: () -> Long, private val park: Park? = null, private val menu: (half: Int) -> Boolean = { false },
    private val lost: (together: Boolean) -> Unit = {}) {

    /** A window in neither half that can have the focus. */
    interface Park {
        /** Whether nothing speaks against it now. */
        val open: Boolean
        /** Take the focus there, or let it go again. [parked] says when that is done. */
        fun take(on: Boolean)
    }

    /** Where a finger is at a time. */
    class Stop(val x: Int, val y: Int, val at: Long)
    /** What a finger does in a slice. The times count from its beginning.
     * @param stops what it comes by, each at its own pace. The last one is the end.
     * @param lands it goes down here, or is still down from the slice before.
     * @param again for the second time. */
    class Piece(val finger: Finger, x: Int, y: Int, start: Long, stops: List<Stop>, val lands: Boolean, val lifts: Boolean,
        internal val legs: List<Leg> = emptyList(), internal val again: Boolean = false) {
        val way = listOf(Stop(x, y, start)) + stops
        internal val id get() = finger.id + if (again) 1 else 0
        val start get() = way.first().at
        val end get() = way.last().at
        internal fun place(at: Long): Pair<Int, Int> {
            val i = way.indexOfFirst { it.at >= at }.coerceAtLeast(1)
            val (from, to) = way[i - 1] to way[i]
            val share = (at - from.at).toFloat() / (to.at - from.at)
            return Math.round(from.x + (to.x - from.x) * share) to Math.round(from.y + (to.y - from.y) * share)
        }
    }
    /** One gesture for Android.
     * @param ends it takes the last finger away. It goes on with one that Android has never seen, and Android answers
     * that by cancelling those it knows. It leaves the user's own finger alone.
     * @param never the next one ends it before anything happens.
     * @param leads the next one is sent at once. */
    class Slice(val pieces: List<Piece>, val ends: Boolean = false, internal val never: Boolean = false, internal val leads: Boolean = false, internal var begin: Long = 0) {
        /** When Android is through with it, and when it should have said so. */
        internal var end = 0L
        internal var by = 0L
        /** The time that Android writes on its beginning. An app knows no other. */
        internal var stamp = 0L
        /** The earliest end of what came before it, and how much later that could have been. */
        internal var early = 0L
        internal var blur = 0L
        /** Android had had nothing to do when it got this. */
        internal var fresh = false
        /** When apps hear of it, from its beginning on. */
        internal var told = emptyList<Long>()
        internal val fingers get() = pieces.map { it.finger }.distinct()
        internal val mends get() = pieces[0].finger.lane == MENDER
    }

    private val waiting = ArrayList<Finger>()
    /** The next one of each half, or one that wants to be alone. Nobody overtakes that one. */
    private val turn get() = if (keeper != null) emptyList() else waiting.takeWhile { it.lane >= 0 }.distinctBy { it.lane }.ifEmpty { waiting.take(1) }
    private var keeper: Finger? = null
    /** In the order they went down, as Android has them. */
    private val down = ArrayList<Finger>()
    private val sent = ArrayDeque<Slice>()
    private val all get() = (down + sent.filter { !it.mends }.flatMap { it.fingers }).distinct()
    private var numbers = 0
    private var began = 0L
    /** When Android is through with everything it was sent. And how much later than that it is, as far as its reports tell. */
    private var tail = 0L
    private var late = CALL_MS
    /** The same by the times that Android writes on it. It does that when it takes something in, and what is late later keeps them. */
    private var stamp = 0L
    /** The same if it had something to do all the time. Nobody knows that when a slice comes too late and Android has not told of the last
     * one: it may only be late itself. */
    private var early = 0L
    /** How much of the time for which it has had nothing to do the fingers have made up for already, before a slice says so. */
    private var hurried = 0L
    /** How much later than that its reports come. */
    private var usual = 0L
    /** When it was seen that it should be through with everything. */
    private var empty = NEVER
    private var ending = false
    /** When a finger last went down in each half, which one was the last of all, and those that are up again and may still bind the focus. */
    private val came = longArrayOf(0, 0)
    private var latest = 0
    private val gone = ArrayList<Finger>()
    /** When a press in each half was last over, or words went in. They may have opened a menu that nobody knows of yet. */
    private val pressed = longArrayOf(-OPENS_MS, -OPENS_MS)
    /** Whether the window of a half may have the focus. One that has lost it to the park cannot lose it again before it has it back. */
    private val has = booleanArrayOf(true, true)
    /** How long it took to the park the last few times, and so how long a finger must wait for it on this phone. */
    private val times = ArrayDeque<Long>()
    private var focusMs = FOCUS_MS
    /** Whether the last finger in each half was on a web page, as far as anybody has said. */
    private val pages = booleanArrayOf(false, false)
    /** Those who may move it without a finger, and have not done so yet. */
    private val turning = ArrayList<Finger>()
    /** Where the focus is: with an app, on its way to the park, there, or on its way back. And since when. */
    private enum class Focus { HOME, GOES, PARKED, LEAVES }
    private var focus = Focus.HOME
    /** When it last came back from the park. */
    private var freed = 0L
    private var focusAt = 0L
    /** When an app last lost it to the park. 0 while nobody knows. */
    private var blurred = 0L
    /** How often in a row it did not come, or too late, and when it is worth another try. Then a scroll may have lost it. */
    private var vain = 0
    private var again = 0L
    /** Something has come up that may need it. */
    private var called = false
    /** Until when words may go into each half, since when they do without a pause, and what has let in those that are on their way. */
    private val words = longArrayOf(0, 0)
    private val typing = longArrayOf(0, 0)
    private val typist = arrayOfNulls<Finger>(2)
    /** When Android last said that something was done. */
    private var doneAt = 0L
    /** Fingers that are on their way to each half, and those that still have to wait there. */
    private val coming = intArrayOf(0, 0)
    private val expected = intArrayOf(0, 0)
    /** When each half was last at work or about to be, and when somebody last had to wait because the other one needs the focus. */
    private val used = longArrayOf(-ACTIVE_MS, -ACTIVE_MS)
    private var crowded = -ACTIVE_MS
    private val mender = Mender(checks, always = keeps)
    /** When to put right what somebody else did, if no touch does it sooner. */
    private var heal = Long.MAX_VALUE
    private var tries = 0
    /** How often it may still try at once, from when on, and when it may ask whether that has worked. */
    private var quick = 0
    private var pause = 0L
    private var quiet = 0L
    /** When a finger of the user that came in is gone, as far as anybody can tell. */
    private var calm = 0L
    /** When one of the user came down, if these may have met it. */
    private var met = 0L
    /** What was under way when it was all cut short, when that was, and the number of the finger that Android named then. Null is
     * for nobody. They were all to be up at the end, and it named number 0. */
    private var cut: Slice? = null
    private var cutAt = 0L
    private var named: Int? = null
    /** Whether the pixel hears it when a finger comes down elsewhere, whether it has not heard of the last one, and when it
     * should have. */
    private var hears = false
    private var unheard = false
    private var deaf = Long.MAX_VALUE

    /** When to ask for the next slice again. A report of the last one may make it sooner. */
    var wake = Long.MAX_VALUE
        private set
    val idle get() = waiting.isEmpty() && down.isEmpty() && sent.isEmpty()
    /** Nothing more to do, and Android is left as it should be. */
    val through get() = idle && heal == Long.MAX_VALUE && !(last && mender.doubt) && !(mender.blind && calm > 0)
    private var last = false
    /** Nothing is worth a second try. */
    val finished get() = last

    /** @param page whether it is on a web page, if anybody knows that */
    fun add(finger: Finger, page: Boolean? = null) { waiting += finger; saw(finger, page ?: return) }

    /** What a finger is on. @param binds as in [Finger] */
    fun know(finger: Finger, binds: Long, page: Boolean) { finger.binds = binds; finger.wonder = null; finger.strange = false; saw(finger, page) }
    private fun saw(finger: Finger, page: Boolean) { if (finger.half >= 0) pages[finger.half] = page }

    /** The focus goes to its half now without a finger, or not at all. */
    fun turned(finger: Finger, now: Long) {
        if (waiting.remove(finger)) over(finger, Reply.STALE)
        else if (turning.remove(finger)) { comes(finger.half, maxOf(came[finger.half], now)); pressed[finger.half] = now }
    }
    /** When something last called the focus to this half, or it left the park for whichever was touched last. On a phone that takes its time
     * that counts as later. */
    fun calledTo(half: Int) = maxOf(came[half] + focusMs - FOCUS_MS, freed)
    /** Android takes the focus to this half, a little later than this. */
    private fun comes(half: Int, at: Long) { came[half] = at; has[half] = true; latest = half }
    /** The focus has come to the park after so long. Nobody tells how long it takes to a half that is touched, but it is about the same. */
    private fun took(ms: Long) {
        times += ms
        if (times.size > 5) times.removeFirst()
        focusMs = (times.sorted()[times.size / 2] * 3 / 2).coerceIn(FOCUS_MS, SLOW_MS)
    }

    /** Fingers are about to come in this half. The other one may go down in a way that lets them join it, and the focus stays in its park.
     * @param more one more of those who say so, or one less.
     * @param soon false when that can take a while. Nobody makes room for one like that. */
    fun expect(half: Int, more: Int, soon: Boolean = true) { (if (soon) coming else expected).let { it[half] = maxOf(0, it[half] + more) } }
    /** The focus has come to the park, or has left it. */
    fun parked(on: Boolean, now: Long) {
        if (on && focus == Focus.GOES) { took(now - focusAt); focus = Focus.PARKED; focusAt = now; blurred = now; vain = 0 }
        else if (!on && focus != Focus.GOES) home(now)
    }
    /** Let the focus go: something has come up that may need it. */
    fun release() { called = focus == Focus.GOES || focus == Focus.PARKED }
    /** The words that a finger has let in are only about to come, and that has taken a while.
     * @return whether nobody has come down in the other half since. They have as long as at the beginning then. */
    fun types(finger: Finger, now: Long): Boolean {
        val half = finger.half
        if (typist[half] !== finger || came[1 - half] >= finger.from || turning.any { it.half != half }) return false
        words[half] = now + TYPES_MS
        return true
    }
    /** The words that a finger has let in are all there, or will not come.
     * @param done they are there. Then the app has long had the press that they came after.
     * @param more others follow at once. */
    fun typed(finger: Finger, done: Boolean, more: Boolean, now: Long) {
        if (waiting.remove(finger)) return over(finger, Reply.STALE)
        val half = finger.half
        if (typist[half] !== finger) return
        typist[half] = null
        if (done) { gone.removeAll { it.half == half && it.keys && it.until <= finger.from && !lifting(it) }; pressed[half] = now }
        words[half] = if (more && now < typing[half] + TYPES_MS) minOf(words[half], now + MORE_MS) else 0
    }
    /** Nobody expects any more words. Those that are on their way still come. */
    private fun silence() { for (half in 0..1) if (typist[half] == null) words[half] = 0 }
    /** Words may go into this half from now on, or soon. */
    private fun types(half: Int, now: Long, until: Long) {
        if (now >= words[half]) typing[half] = now
        words[half] = maxOf(words[half], until)
    }
    private fun home(now: Long) {
        if (focus != Focus.HOME) freed = now
        focus = Focus.HOME
        // It may have been there all the same, until now.
        if (blurred == 0L) blurred = now
    }

    /** The place of a finger is still the right one. */
    fun answer(finger: Finger, now: Long) { finger.asked = false; finger.sure = now + SURE_MS }

    fun move(finger: Finger, leg: Leg, now: Long) {
        if (finger !in down || !finger.open || finger.taken) return leg.reached(false)
        follow(finger, listOf(leg), now)
    }

    /** @param rest how long it lies still first, where it is going. */
    fun lift(finger: Finger, rest: Long, now: Long) {
        if (finger !in down || !finger.open || finger.taken) return
        finger.open = false
        // It may still be on its way.
        val (x, y) = finger.legs.lastOrNull()?.let { it.x to it.y } ?: (finger.x to finger.y)
        finger.stopped = true
        follow(finger, if (x == finger.startX && y == finger.startY) listOf(Leg(x, y, rest))
            else stop(x, y, maxOf(rest, if (finger.legs.isEmpty()) finger.free + forgets(finger) - now else forgets(finger))), now)
    }

    /** Android says nothing of a finger that lies still. Some lists only know then how fast it went before, and would be thrown. One more
     * pixel at the end tells them. */
    private fun stop(x: Int, y: Int, ms: Long) = listOf(Leg(x, y, ms), Leg(if (x > 0) x - 1 else 1, y, 1))
    /** How long that takes. As long as another finger moves, an app still hears of one that lies still. That other one may have been sent to
     * its end already. */
    private fun forgets(one: Finger) = if (beside(one) || tail > one.free) FORGET_MS else STOP_MS
    /** Whether another finger is down that does something. */
    private fun beside(one: Finger) = down.any { it !== one && it.lane != GUARD }

    /** Take a finger away without pressing or dropping anything. */
    fun take(finger: Finger) {
        if (keeper === finger) keeper = null
        if (waiting.remove(finger)) return over(finger, Reply.STALE)
        // A guard goes by itself.
        if (finger.done || finger.taken || finger.lane == GUARD) return
        finger.taken = true
        if (finger !in down) return
        finger.open = false
        finger.legs.forEach { it.reached(false) }
        finger.legs.clear()
        finger.gone = 0
        finger.rest = 0
        finger.waits = false
    }

    /** All of them, and nobody else is to be expected. */
    fun takeAll() { coming.fill(0); expected.fill(0); used.fill(-ACTIVE_MS); silence(); (waiting + all).forEach(::take) }

    /** Nobody touches anything after this. */
    fun finish() { takeAll(); last = true }

    /** The user has touched the screen, or anything else that Android may have mixed up with these fingers.
     * @param at when that was. The news of it may be slow. */
    fun doubt(now: Long, at: Long) { calm = now + CALM_MS; if (!idle || cut != null) met = at; mender.ask() }
    /** The pixel in the corner has felt a finger of a service. @param gone it is up again. @param from when it came down. */
    fun felt(gone: Boolean, from: Long) { if (!gone && from >= began) unheard = false; mender.felt(gone, from) }
    /** It has heard that one came down elsewhere. It does so for every finger that comes when nobody is down. Android reports touches as
     * done even when it refuses them all, and what another service has left makes it do so. */
    fun heard() { hears = true; unheard = false }

    /** What to send now, or null. */
    fun next(now: Long): Slice? {
        wake = Long.MAX_VALUE
        sent.firstOrNull()?.let {
            // Android can forget to report. Nothing it was sent can be trusted then.
            if (now >= it.by) lose(Reply.STALE, now) else wake = it.by
        }
        if (now >= deaf) {
            deaf = Long.MAX_VALUE
            // Once only. Something else may be the matter.
            if (unheard) { hears = false; mender.ask() }
        } else wake = minOf(wake, deaf)
        tend(now)
        if (ending) return null
        while (true) {
            val one = turn.firstOrNull { it.silent && soonest(it, now) <= now } ?: break
            waiting -= one
            one.from = now
            // Words fetch the focus themselves when it is not there.
            if (one.keys) { types(one.half, now, now + TYPES_MS); typist[one.half] = one; has[one.half] = true } else turning += one
            over(one, Reply.DONE)
        }
        for (one in turn) if (one.silent) soonest(one, now).let { if (it < NEVER) wake = minOf(wake, it) }
        val slice = end(now) ?: if (down.isEmpty()) first(now) else more(now)
        if (slice != null) {
            slice.end = maxOf(now, tail)
            slice.by = slice.end + LATE_MS
            sent += slice
        }
        return slice
    }

    /** Android has a slice by now. If it had nothing else to do, this is the time that it writes on it. */
    fun took(slice: Slice, now: Long) {
        if (slice.stamp == 0L) return
        val late = now - slice.stamp
        if (late > 0) {
            slice.stamp = now
            stamp += late
            slice.fresh = true
        }
        for (one in down) if (travels(one, slice)) {
            if (late > 0) { one.behind += late; one.gap = slice }
            // Or it has had it for as long as that. Or nobody knows since when it has had nothing to do.
            if (late > DOUBT_MS || slice.blur > DOUBT_MS && now > slice.early + DOUBT_MS) one.vague = true
        }
        for (one in down) if (one.timed == 1) one.timed = 2
    }

    /** Android reports slices in the order they were sent.
     * @param ok whether all of it was done. Null when Android did not take it at all.
     * @param at when the report reached the app. Since then it may have waited for the main thread. */
    fun report(slice: Slice, ok: Boolean?, now: Long, at: Long = now) {
        if (slice !in sent) return
        if (slice.mends) {
            sent -= slice
            if (!mender.report(slice, ok == true, now)) interrupted(ok, now, at)
        } else if (slice.ends) {
            mender.ask(left())
            val lost = all; val legs = under()
            down.clear()
            sent.clear()
            ending = false
            legs.forEach { it.reached(false) }
            for (finger in lost) over(finger, Reply.STALE)
        } else if (ok == true) done(slice, now, at)
        else if (!ending) interrupted(ok, now, at)
    }

    private fun interrupted(ok: Boolean?, now: Long, at: Long) {
        val together = all.size > 1
        // Nobody has to know when there was only something to put right.
        val any = !idle
        lose(if (ok == null) Reply.FAILED else Reply.STALE, now, at)
        if (ok != null && any) lost(together)
    }

    private fun done(slice: Slice, now: Long, at: Long) {
        // No report comes before the end. So its times are later than was thought by no more than this. What it gets while it is still busy
        // follows at once, however late it is, and says only that it may be less.
        val lag = at - slice.stamp - (slice.end - slice.begin)
        // Perhaps it had nothing to do for longer than was thought, because it was late to take this in.
        if (lag > usual + ODD_MS) for (one in down) if (one.gap === slice) one.vague = true
        usual = if (slice.fresh) lag else minOf(usual, lag)
        if (usual > ODD_MS || usual < 0) {
            val more = if (usual < 0) usual else usual - CALL_MS
            stamp += more
            for (one in sent) one.stamp += more
            usual -= more
        }
        // Android was busy, and everything after this is late too. Or it was thought to be, and is not.
        val off = at - slice.end
        val shift = if (off > BUSY_MS) off - BUSY_MS else minOf(off, 0)
        late = if (shift == 0L) minOf(late, off) else off - shift
        tail += shift
        for (one in sent) { one.begin += shift; one.end += shift }
        for (one in down) if (one.slice in sent) one.free += shift
        sent -= slice
        if (hears && unheard && deaf == Long.MAX_VALUE) deaf = now + HEARD_MS
        // What Android does later than planned is not over yet. The plan has moved by most of that already.
        val more = maxOf(0, off - maxOf(0, shift))
        for (one in slice.fingers) if (one.slice === slice) one.free += more
        for (piece in slice.pieces) if (piece.lands) piece.finger.let {
            // Android catches up on what is late all at once. Nothing came before it was done with what it had been sent before.
            val came = maxOf(slice.begin + piece.start + more, doneAt)
            if (it.half >= 0) this.came[it.half] = maxOf(this.came[it.half], came)
            if (!piece.again) it.from = maxOf(it.from, came)
        }
        for (piece in slice.pieces) {
            if (piece.lands) piece.finger.landed()
            for (leg in piece.legs) leg.reached(true)
        }
        for (piece in slice.pieces) if (piece.lifts && piece === slice.pieces.last { it.finger === piece.finger })
            over(piece.finger, if (piece.finger.backing) Reply.STALE else Reply.DONE)
        doneAt = at
    }

    private fun lose(reply: Reply, now: Long, at: Long = now) {
        if (checks && all.isNotEmpty()) {
            mender.ask(left())
            cut = sent.firstOrNull()
            named = down.firstOrNull()?.id
            cutAt = at
            quick = QUICK
        }
        calm = now + CALM_MS
        // What is left presses on, and soon that is a long press. Android refuses to put anybody down beside it, so to take it
        // away hurts no finger of the user. But each of its movements interrupts that. When it is not clear, that can wait.
        if (mender.keeps && (cut != null || mender.likely) && quick-- > 0) { pause = now + PAUSE_MS; heal = pause; quiet = now + HEAL_MS }
        else if (checks) later(now)
        val lost = (all + waiting).distinct(); val legs = under()
        unheard = false
        silence()
        waiting.clear()
        down.clear()
        sent.clear()
        ending = false
        legs.forEach { it.reached(false) }
        for (finger in lost) over(finger, reply)
    }

    private fun later(now: Long) {
        cut = null
        heal = now + (HEAL_MS shl minOf(tries, 2))
        if (tries++ >= TRIES) { heal = Long.MAX_VALUE; tries = 0 }
        quiet = heal
    }

    /** Legs that Android was still to finish. */
    private fun under() = sent.flatMap { it.pieces }.flatMap { it.legs }

    /** Those that Android may still count if all this was cut short. The second press of a double tap has a number of its own. */
    private fun left() = (sent.filter { !it.mends }.map { it.fingers } + listOf(down)).filter { it.isNotEmpty() }.distinct().flatMap { all ->
        (0..if (all.any { it.twice }) 1 else 0).map { more -> left(all) { if (it.twice) it.id + more else it.id } }
    }

    /** What it counts most likely: two that were down, or one with another number than the event that should have ended it.
     * Empty when that is nothing. And the numbers of all that could be left alone if that is wrong.
     * @param slice all before it was done, and nothing after it. When in it that was is a guess. */
    private fun likely(slice: Slice): Pair<List<Mender.Left>, Set<Int>> {
        fun there(at: Long) = slice.pieces.filter { (at >= it.start || !it.lands) && (at < it.end || !it.lifts) }
        // Fingers that come when one of the user is already there have numbers that are one higher.
        fun alone(all: List<Piece>, more: Int) = all.singleOrNull()?.let { it.id + more }?.takeIf { it != (named?.plus(more) ?: 0) }
        // Where the user's finger cuts others short, it does that when it comes. If it did not, it was there before them.
        val more = if (met > 0 && met < began + MEETS_MS && cutAt - met > MEETS_MS) 1 else 0
        // It was not over yet, or it would have been reported as done. And on the edge, to look for one that is gone does no harm.
        val at = minOf(cutAt - slice.begin - late, slice.end - slice.begin - 1)
        val then = (-1L..1L).map { there(at + it) }.maxBy { it.size }
        val left = if (then.size == 2 || alone(then, more) != null) left(then.map { it.finger }) { one -> then.first { it.finger === one }.id + more } else emptyList()
        return left to slice.pieces.flatMap { listOf(there(it.start), there(it.end)) }.flatMap { all -> (0..1).mapNotNull { alone(all, it) } }.toSet()
    }

    /** Only one of two can be cancelled. The other one has to lift. */
    private fun left(all: List<Finger>, number: (Finger) -> Int): List<Mender.Left> {
        val lifts = if (all.size < 2) null else all.minBy { it.harm }
        return all.map { one ->
            if (one !== lifts) Mender.Left(number(one), one.x, one.y)
            else if (one.lane == GUARD) Mender.Left(number(one), one.x, one.y, 1)
            else home(one, true).let { way -> way.last().let { Mender.Left(number(one), it.x, it.y, if (it.ms == 0L) 1 else LIES_MS, way.first().x to way.first().y) } }
        }
    }

    private fun over(finger: Finger, reply: Reply) {
        if (finger.done) return
        finger.done = true
        // Nobody would take one again that was taken before this.
        if (finger.keeps && reply == Reply.DONE && !finger.taken) keeper = finger
        // Nobody types into what was not pressed.
        if (finger.keys && reply != Reply.DONE) silence()
        finger.legs.forEach { it.reached(false) }
        finger.legs.clear()
        finger.over(reply)
    }

    /** The last finger can be cancelled. Android still knows its number, or gives it 0. */
    private fun end(now: Long): Slice? {
        val last = all.singleOrNull()?.takeIf { it.taken && it.legs.isEmpty() && (it.id == 0 || it in down) } ?: return null
        ending = true
        tail = maxOf(tail, now)
        return Slice(listOf(Piece(last, last.x, last.y, 0, listOf(Stop(last.x, last.y, 1)), lands = false, lifts = true)), ends = true)
    }

    /** Nobody is down. */
    private fun first(now: Long): Slice? {
        if (now < pause) { wake = minOf(wake, pause); return null }
        // By now it is known whether that was the user.
        cut?.let { slice ->
            cut = null
            val (left, alone) = likely(slice)
            mender.guess(left, alone)
            if (left.isEmpty()) later(now)
        }
        // Nothing would tell whether it worked, and beside the user's finger it does not.
        if (mender.blind && calm > 0 && !mender.likely) {
            if (now < calm) { wake = minOf(wake, calm); return null }
            calm = 0
            mender.again()
        }
        if (waiting.isNotEmpty() || now >= heal || last || sent.lastOrNull()?.mends == true) {
            // To ask puts a finger down, and that would end one of the user's where both are watched.
            val asks = waiting.isNotEmpty() || now >= quiet || last
            mender.next(now, sent.isEmpty(), asks)?.let { tail = now + it.pieces.maxOf(Piece::end); return it }
            if (mender.doubt && !asks) { wake = minOf(wake, quiet); return null }
            if (mender.failed) { lose(Reply.FAILED, now); heal = Long.MAX_VALUE; return null }
            if (mender.doubt) { wake = minOf(wake, mender.wake); return null }
            if (sent.isEmpty()) { heal = Long.MAX_VALUE; tries = 0 }
        } else {
            // Whoever had to wait for this has been called off.
            if (heal == Long.MAX_VALUE && mender.midway) { heal = now + HEAL_MS; quiet = heal }
            wake = minOf(wake, heal)
        }
        if (waiting.isEmpty()) return null
        // A new gesture takes away what is still under way.
        if (sent.isNotEmpty()) { call(now) { tail }; return null }
        call(now) { now }
        val group = guarded(chosen(now), now)
        if (group.isEmpty()) return null
        group.firstOrNull { !it.still() }?.let { take(it); return first(now) }
        numbers = 0
        began = now
        tail = now
        late = CALL_MS
        stamp = now
        early = now
        met = 0
        unheard = true
        deaf = Long.MAX_VALUE
        return slice(now, group)
    }

    /** Nobody comes down first who would close a menu in the other half. Two that come at once and are gone together can come the other way
     * round. Else one of them has a guard, and nobody joins these two. */
    private fun guarded(all: List<Finger>, now: Long): List<Finger> {
        val first = all.firstOrNull()?.takeIf { it.lane >= 0 && !mender.blind } ?: return all
        // What has only just come up in a half that is touched at the same moment was not there for whoever wanted that.
        fun closes(one: Finger) = menu(1 - one.half) || all.size == 1 && now < pressed[1 - one.half] + OPENS_MS
        if (!closes(first)) return all
        val other = all.getOrNull(1)?.takeIf { !closes(it) }
        if (other != null && !other.twice && other.left == first.left) return listOf(other, first)
        val one = all.minBy(waiting::indexOf)
        return if (one === other) listOf(one) else listOf(Finger(GUARD, 0, 0, emptyList(), 0, -1), one)
    }

    /** Who goes down now: the one after which the other has to wait less, or both when they do not disturb each other. The one
     * that stays longest is the first, and leaves last.
     * @return empty when it is better to wait. [wake] says until when. */
    private fun chosen(now: Long): List<Finger> {
        // The answer of one that has been asked comes any moment. A slow one is not waited for.
        fun start(one: Finger): Long {
            val ready = when {
                one.sure > now -> now
                !one.asked -> now
                now < one.since + (if (one.passed) PATIENT_MS else LATE_ANSWER_MS) -> maxOf(one.since + MEET_MS, now + 1)
                else -> return NEVER
            }
            return minOf(maxOf(ready, soonest(one, now)), NEVER)
        }
        val all = turn.filter { !it.silent }.map { it to start(it) }.filter { it.second < NEVER }
            // Android names the wrong finger when one goes down again that is before another in a gesture. And the focus goes to the last one.
            .sortedWith(compareBy({ it.first.twice }, { -it.first.left }, { it.first.keys }))
        val (one, at) = all.firstOrNull() ?: return emptyList()
        var plan = listOf(one); var begin = at; var sum = Long.MAX_VALUE
        all.getOrNull(1)?.let { (other, then) ->
            fun consider(who: List<Finger>, first: Long, second: Long) { if (first + second < sum) { sum = first + second; plan = who; begin = first } }
            // Android says nothing of a short touch before the second one of the other finger is over too.
            val hides = other.twice && one.whole && !one.twice
            if (binds(one) == 0L && binds(other) == 0L && !(apart && one.whole) && !hides && !mender.blind) maxOf(at, then).let { consider(listOf(one, other), it, it) }
            val early = if (waiting.indexOf(one) < waiting.indexOf(other)) one else other
            for (first in listOf(early, if (early === one) other else one)) {
                if (early.passed && first !== early) continue
                val (mine, its) = if (first === one) at to then else then to at
                consider(listOf(first), mine, maxOf(its, mine + delay(first, if (first === one) other else one)))
            }
            if (begin <= now && early !in plan) early.passed = true
        }
        if (begin <= now) return plan
        for ((it, _) in all) if (it.asked) wake = minOf(wake, it.since + if (it.passed) PATIENT_MS else LATE_ANSWER_MS)
        return emptyList()
    }

    /** How long the second one has to wait when the first one has gone down. */
    private fun delay(first: Finger, second: Finger) = maxOf(if (binds(second) > 0) focusMs else 0, opening(first),
        if (binds(first) == HELD) minOf(first.left, NEVER) else binds(first))

    /** For how long a finger binds the focus. Nobody can take it from the park. */
    private fun binds(one: Finger): Long = if (!one.silent && (focus == Focus.GOES || focus == Focus.PARKED)) 0 else one.binds

    /** Until when a finger binds the focus to its half. */
    private fun bound(one: Finger, now: Long) = if (binds(one) == 0L || one.half >= 0 && !has[one.half]) 0 else needs(one, now)

    /** Until when it would have to stay there if it was in that half. */
    private fun needs(one: Finger, now: Long) = when {
        one.taken || one.binds == 0L -> 0
        // As long as it is down, nobody knows for sure when it leaves.
        one.binds == HELD -> if (one !in down) one.until else if (one.open) NEVER else
            (maxOf(one.free + one.rest, tail) + one.left).let { if (it > maxOf(now, tail)) it else NEVER }
        // What has moved is no press any more.
        !one.whole && moved(one) -> 0
        else -> one.from + one.binds
    }

    /** When a finger can go down without taking the focus from one in the other half, or losing its own.
     * @param wanted see [wanted] */
    private fun soonest(one: Finger, now: Long, wanted: Boolean = wanted(now)): Long {
        // Words of one half go in one after the other.
        if (one.silent && one.keys && (typist[one.half] != null || yields(one, now))) return NEVER
        // Nothing can be sent for a time before this.
        val soon = maxOf(now, tail, focusAt + TAKES_MS)
        // Its app had better have heard that it has lost it.
        var at = if (one.glides && one.binds == 0L) 0L else maxOf(blurred + HEARS_MS, when (focus) {
            Focus.HOME -> 0L
            Focus.GOES -> if (wanted) NEVER else soon + HEARS_MS
            Focus.PARKED -> if (wanted) NEVER else 0L
            Focus.LEAVES -> soon + 1
        })
        for (half in 0..1) if (half != one.half) {
            // Whoever comes for words has its turn before those who came after it, but not in the middle of others.
            at = if ((one.half < 0 || words[one.half] <= now) && turn.any { it.half == half && it.keys && waiting.indexOf(it) < waiting.indexOf(one) }) NEVER
                else maxOf(at, words[half])
            if (one.half >= 0 && (binds(one) > 0 || one.silent)) at = if (turning.any { it.half == half }) NEVER else maxOf(at, came[half] + focusMs)
            // What moves it without a finger is not in Android's row of touches, and could overtake a lift that is late.
            for (other in down + gone) if (other.half == half) at = maxOf(at, if (one.silent && lifting(other)) NEVER else bound(other, now))
        }
        return at
    }

    /** Whether somebody in the other half has waited for longer than these words, and can go down before them. A half that types on and on
     * would never let that one in. One whose app does not answer has to wait. */
    private fun yields(one: Finger, now: Long): Boolean {
        if (words[one.half] > now) return false
        val other = turn.firstOrNull { !it.silent && it.half == 1 - one.half && waiting.indexOf(it) < waiting.indexOf(one) && soonest(it, now, false) < NEVER } ?: return false
        if (other.sure > now || !other.asked) return true
        val until = other.since + PATIENT_MS
        if (now < until) wake = minOf(wake, until)
        return now < until
    }

    /** Take the focus to the park as long as both halves are at work and one of them would have to wait for the other. */
    private fun tend(now: Long) {
        if (park == null) return
        val next = turn
        for (half in 0..1) if (coming[half] > 0 || expected[half] > 0 || (down + next).any { it.half == half && !it.taken }) used[half] = now
        if (focus == Focus.HOME && next.any { waits(it, next, now) }) crowded = now
        fun go(to: Focus) {
            // It goes to the half that was touched last. When that was only just now, the other one may have it for a moment first.
            if (to == Focus.LEAVES) for (half in 0..1) has[half] = focus == Focus.GOES || half == latest || now < came[latest] + focusMs
            focus = to; focusAt = now; called = false; if (to == Focus.GOES) blurred = 0; park.take(to == Focus.GOES)
        }
        // After a try that has failed the next one gets more time. The phone may only be slow.
        fun limit() = focusAt + maxOf(focusMs * 3 / 2, if (focus == Focus.GOES) LOST_MS * minOf(1 + vain, 3) else 0)
        val late = now >= limit()
        when (focus) {
            Focus.HOME -> if (pays(now)) go(Focus.GOES)
            Focus.GOES -> if (late || wanted(now) || next.none { it.binds > 0 }) { if (late) again = now + (VAIN_MS shl minOf(vain++, 9)); go(Focus.LEAVES) }
            Focus.PARKED -> if (called || !needed(now)) go(Focus.LEAVES)
            Focus.LEAVES -> if (late) home(now)
        }
        wake = minOf(wake, when (focus) {
            Focus.HOME -> Long.MAX_VALUE
            // Everything else that ends this is known at once.
            Focus.PARKED -> settled(now).let { if (it > now) it else minOf(used[0], used[1]) + ACTIVE_MS }
            else -> limit()
        }.let { if (it > now) it else Long.MAX_VALUE })
    }

    /** Somebody has to wait for the focus in the other half, or would keep that waiting for long. Words need it in any case. So beside words, and
     * beside a press for them, that counts only for whoever keeps it for long. */
    private fun waits(one: Finger, next: List<Finger>, now: Long): Boolean {
        val other = 1 - one.half
        val long = !one.keys && long(one)
        fun counts(it: Finger) = !one.keys && !it.keys || long || !it.keys && long(it)
        return one.lane >= 0 && !one.silent && ((down + gone).any { it.half == other && bound(it, now) > now && counts(it) } || words[other] > now && long ||
            one.binds >= WORTH_MS && (coming[other] > 0 || next.any { it.half == other && !it.silent && counts(it) }))
    }

    /** Whether it keeps the focus for long. When nobody has said yet what it is on, that is most likely the same as for the last one in its half. */
    private fun long(one: Finger) = (if (one.binds != HELD && (!one.strange || pages[one.half])) one.binds else if (one.whole) opening(one) else one.left) >= WORTH_MS

    /** Whether to take it there now. Both halves go on working, as far as anybody can tell. A press for words would have to fetch it back. */
    private fun pays(now: Long): Boolean = now >= again && now < crowded + ACTIVE_MS && used.all { now < it + ACTIVE_MS / 2 } &&
        !mender.blind && !wanted(now) && turning.isEmpty() && turn.any { it.binds >= WORTH_MS && !it.keys } &&
        // Whoever binds it now would lose it.
        (down + gone).none { bound(it, now) > now || lifting(it) } &&
        // A short press that can go at once is over before the focus is there.
        (turn.count { !it.silent } > 1 || turn.none { !long(it) && soonest(it, now) <= maxOf(now, tail) }) && park!!.open

    /** Somebody needs it in an app. */
    private fun wanted(now: Long) = called || words.any { it > now } || turn.any { if (it.silent) !it.keys || !yields(it, now) else it.lane < 0 }

    /** It should be up by now, but Android has not said so yet. */
    private fun lifting(one: Finger) = one !in down && one.slice in sent && one.binds > 0

    /** Whether the focus has to stay in the park. */
    private fun needed(now: Long) = now < settled(now) || !wanted(now) && used.all { now < it + ACTIVE_MS }

    /** Android takes it to the half where the last finger came down. By then it has done so. Before that a half could get it first and lose it
     * to the other one, and a page forgets a press then as long as a second one could follow. Where nobody would lose it that way, whoever
     * needs it does not have to wait for that. */
    private fun settled(now: Long) = if (!wanted(now)) came[latest] + focusMs * 3 / 2
        else maxOf(came[latest] + TAKES_MS, (0..1).maxOf { half -> if ((down + gone).any { it.half == half && needs(it, now) > now }) came[1 - half] + focusMs else 0 })

    /** Some are down. */
    private fun more(now: Long): Slice? {
        // A press that was to be cancelled has gone back to its button. When the other one is called off too, it may have to lift.
        for (one in down) if (one.taken && beside(one) && (!one.backing || one.harm == 2 && !one.lifts && leaves(one))) back(one, now)
        // The way of a scroll ends so that nothing is thrown when the finger lifts there and then. If it may have been held up on its way, it
        // has to be forgotten how fast it was. The same goes for one that lies still there while another one moves, because then an app
        // hears that it does.
        var lead = LEAD_MS
        for (one in down) if (one.glides && !one.taken && !one.stopped && one.legs.isEmpty() && one.rest == 0L) {
            val alone = down.none { it !== one && it.legs.isNotEmpty() }
            val until = if (!alone) one.free - SHORT_MS else if (one.gap in sent) one.free + HOLD_MS else NEVER
            one.waits = !free(one) || one.gap in sent
            if (one.waits && now < until) { if (until < NEVER) wake = minOf(wake, until); lead = SHORT_MS }
            else if (one.waits || unsure(one) || throws(one)) {
                one.waits = false
                one.stopped = true
                follow(one, stop(one.x, one.y, maxOf(1, one.free + forgets(one) - now)), now)
            }
        }
        val fit = turn.firstOrNull { !it.silent && joins(it, now, maxOf(now, tail, soonest(it, now))) }
        call(now) { if (it === fit) tail else down.maxOf { one -> if (one.open || one.taken) NEVER else maxOf(one.free + one.rest, tail) + one.left } }
        val another = fit?.takeIf { it.sure > now && soonest(it, now) <= maxOf(now, tail) }
        var at = if (another != null) tail else Long.MAX_VALUE
        for (one in down) if (one.legs.isNotEmpty() || ready(one)) at = minOf(at, if (moves(one)) tail else maxOf(due(one), tail))
        if (at == Long.MAX_VALUE) return null
        // What follows at once is sent before the last one is over. Android puts it behind that.
        if (at <= tail) at = tail - lead
        if (now < at) { wake = minOf(wake, at); return null }
        if (sent.size >= MOST) return null
        // Android should be through with everything. Its reports may be waiting already, also when nobody has looked for a while, and then it
        // is known for how long.
        if (now + CALL_MS > stamp && sent.isNotEmpty() && down.any { it.timed == 2 && !it.stopped && it.legs.isNotEmpty() }) {
            empty = minOf(empty, now)
            if (now <= maxOf(stamp + ODD_MS + usual, empty)) { wake = minOf(wake, now + 1); return null }
        }
        empty = NEVER
        // Up to the first 15 nothing keeps the order when Android is held up while it takes in a slice. The end of that then comes after the
        // start of the next one, and the app of whoever joins is told of a finger that it does not have.
        if (another != null && !mender.keeps && sent.isNotEmpty()) return null
        if (another?.still() == false) { take(another); return more(now) }
        return slice(now, listOfNotNull(another)) ?: more(now)
    }

    /** Let those know who can soon go down. @param at when the others are out of the way */
    private fun call(now: Long, at: (Finger) -> Long) {
        val next = turn
        for (one in next) {
            // It takes the app a while to say what a finger is on. While the focus is parked nobody has to know.
            for (other in down + gone + next) if (one.half >= 0 && other.half == 1 - one.half && binds(other) > 0) other.wonder?.let { other.wonder = null; it() }
            if (one.silent) continue
            val then = maxOf(at(one), soonest(one, now))
            if (then >= NEVER) continue
            if (one.sure > now) { if (then > now) wake = minOf(wake, then, one.sure) }
            else if (one.asked) continue
            else if (then - now <= NEAR_MS) { one.asked = true; one.since = now; one.ask?.invoke() }
            else wake = minOf(wake, then - NEAR_MS)
        }
    }

    /** It is on its way, without a rest before the next piece. */
    private fun moves(one: Finger) = one.legs.isNotEmpty() && one.rest == 0L

    /** When a finger can go on. A rest begins when Android says that what came before it is over. */
    private fun due(one: Finger) = if (one.rest == 0L) one.free else if (one.slice in sent) Long.MAX_VALUE else one.free + one.rest

    /** Whether a finger can join those that are down, at a time to come. */
    private fun joins(one: Finger, now: Long, at: Long) = down.size == 1 && !down[0].taken && !down[0].stopped && one.lane >= 0 && down[0].lane >= 0 && down[0].lane != one.lane && at < NEVER &&
        sent.none { slice -> slice.pieces.any { it.finger.lane == one.lane && it.finger !in down } } &&
        at + opening(one) - began <= joinBy &&
        // Two with the last number at once would be one to Android. And if it cannot be made sure that nobody else has
        // left a finger, two at once could stop the phone.
        down[0].id < LAST && (!one.open || numbers < LAST) && !mender.blind &&
        (down[0].open || maxOf(down[0].free + down[0].rest, tail, now) + down[0].left - at >= patience(one))

    /** How long one that could join had better wait for a moment without others. The one that is there cannot leave while a
     * short touch is, and before it is known that somebody has come. One that scrolls had better leave in time. And Android begins
     * with the numbers again only when nobody is down: once they are all gone, whoever comes waits for all of the touch that has the
     * last one. So the fewer there are, the more it is worth to wait. */
    private fun patience(one: Finger) = maxOf(if (down[0].glides) opening(one) + KNOWN_MS else if (one.whole) opening(one) / 2 else 0, if (numbers < FEW) 0 else 2 * LONG_MS / (LAST - minOf(numbers, LAST) + 4))

    /** Whether a finger is through and may leave. */
    private fun ready(one: Finger) = one.legs.isEmpty() && !one.waits && free(one)
    /** The first one waits until Android has seen the next one come, or all others go. */
    private fun free(one: Finger) = !one.open && (!one.taken || one.backing && leaves(one)) && (one !== down[0] ||
        sent.none { slice -> slice.pieces.any { it.finger !== one && (it.lands || down.size == 1) } })

    /** The least that has to go in one piece: all of a short touch, and enough of a longer one to make clear what it is. */
    private fun opening(one: Finger): Long {
        val leg = one.legs.firstOrNull() ?: return 1
        if (one.whole) return if (one.twice) 2 * one.left + GAP_MS else one.left
        val way = hypot((leg.x - one.startX).toFloat(), (leg.y - one.startY).toFloat())
        return if (way == 0f) 1 else ceil(leg.ms * minOf(1f, (slop + 1) / way)).toLong().coerceIn(minOf(SLICE_MS, leg.ms), leg.ms)
    }

    /** Everybody goes on along its way for as long as the slice lasts, each part at its own pace.
     * @return null when the way of one has turned out to be over. It has to be seen first whether that one may lift. */
    private fun slice(now: Long, next: List<Finger>): Slice? {
        val begin = maxOf(now, tail)
        // For so long it has had nothing to do.
        val idle = if (sent.isEmpty()) maxOf(0, now + CALL_MS - stamp) else 0
        val before = early
        if (sent.isEmpty()) early = maxOf(early, now)
        val over = down.count { it.legs.isEmpty() }
        for (one in down) hurry(one, begin, idle)
        hurried = idle
        if (down.count { it.legs.isEmpty() } > over) { early = before; return null }
        hurried = 0
        val blur = stamp - before
        if (begin > tail) late = maxOf(tail + late - begin, CALL_MS)
        if (idle > 0) stamp = now + CALL_MS
        // Who jumps does so alone. A long way in one piece with it would be a very long one, because Android goes along all of a piece at one
        // pace. Where nothing keeps the order there would be the next jump by the time that somebody can come. And beside another one it
        // would have to lie still for longer.
        val comers = if (down.any { it.stopped || it.jumps && mender.keeps }) emptyList() else next
        // When somebody moves, all apps hear where their fingers are. So nobody does until one is up that is at the end of such a way.
        val hold = if (comers.isEmpty() && down.any { it.timed == 2 && !it.stopped && !it.taken && it.rest == 0L && ready(it) }) 1L else 0L
        if (hold > 0) for (one in down) if (one.timed == 2 && !one.stopped && moves(one)) skip(one, hold, begin)
        fun still(one: Finger) = still(one, now, begin) + if (one.legs.isEmpty()) 0 else hold
        val at = if (down.isEmpty()) 0L else 1L
        // Everybody has to be there when somebody comes. Android counts them.
        val until = comers.maxOfOrNull { at + if (it.twice) it.left + GAP_MS else 0 } ?: 0
        for (one in comers) {
            one.id = minOf(numbers++, LAST)
            one.from = begin + at
            one.free = one.from
            one.lies = early + at
            if (one.half >= 0) comes(one.half, one.from + if (one.twice) one.left + GAP_MS else 0)
            if (one.half >= 0) if (one.keys) types(one.half, now, begin + at + opening(one) + KEYS_MS)
                // Something else came than the words that were to come.
                else if (typist[one.half] == null) words[one.half] = 0
        }
        numbers += comers.count { it.twice }
        // The focus may come back from the park before that.
        gone.removeAll { needs(it, now) <= now && !lifting(it) }
        waiting -= comers.toSet()
        down += comers
        // Android would say nothing of a slice in which it sees nothing. One that is alone can have all it needs. But not the
        // end of a press: once Android has that, it calls the finger by another number, and stops if an app drags with it.
        val soon = if (comers.isEmpty()) down.minOf { seen(it, still(it)) } else 1
        val most = if (comers.isEmpty() && down.any { it.jumps }) soon
            else if (down[0].lane < 0 && down[0].legs.any { it.x != down[0].x || it.y != down[0].y }) ALL_MS
            else if (comers.isNotEmpty()) maxOf(SLICE_MS, comers.maxOf { at + opening(it) })
            // It ends when somebody leaves, so that this is known at once.
            else if (soon < SLICE_MS && down.none { shows(it, still(it)) }) soon
            else maxOf(soon, minOf(SLICE_MS, down.filter(::free).minOfOrNull { maxOf(1, still(it) + it.left) } ?: SLICE_MS))
        // It also ends where an app has to hear of a finger. But what Android gets in one piece cannot be any shorter.
        val room = if (comers.any { it.whole }) most else maxOf(soon, minOf(most, down.minOf { mark(it, if (it in comers) at else still(it)) }))
        val pieces = ArrayList<Piece>()
        val busy = ArrayList<Finger>()
        for (one in down.toList()) {
            val lands = one in comers
            val start = if (lands) at else 0
            val fromX = one.x; val fromY = one.y
            if (one.whole) {
                val leg = one.legs.first()
                for (from in listOfNotNull(start, if (one.twice) start + leg.ms + GAP_MS else null))
                    pieces += Piece(one, fromX, fromY, from, listOf(Stop(leg.x, leg.y, from + leg.ms)), lands = true, lifts = true, again = from > start)
                one.x = leg.x
                one.y = leg.y
                one.legs.clear()
                up(one, begin + pieces.last().end)
                continue
            }
            if (lands) rest(one)
            val stops = ArrayList<Stop>()
            val legs = ArrayList<Leg>()
            var t = start + if (lands) one.rest else still(one)
            val acts = t < room || t == room && one.legs.isEmpty()
            if (acts) {
                if (one.rest > 0 && t > start) stops += Stop(fromX, fromY, t)
                one.rest = 0
                while (one.legs.isNotEmpty() && one.rest == 0L && t < room) {
                    val leg = one.legs.first()
                    // Android rounds what is on the way. So a single pixel at the end of it has to come in the last moment.
                    val ms = minOf(leg.ms - one.gone - if (leg.marks && leg.ms - one.gone in 2..room - t) 1 else 0, room - t, if (one.jumps) 1 else NEVER)
                    one.gone += ms
                    one.jumps = false
                    if (leg.timed && one.timed == 0) one.timed = 1
                    t += ms
                    val (x, y) = place(one, leg, one.gone)
                    one.x = x
                    one.y = y
                    stops += Stop(x, y, t)
                    if (x != leg.x || y != leg.y || leg.timed && one.gone < leg.ms && one.legs.any { it.x != x || it.y != y }) continue
                    // Nothing can be seen of what is left of it.
                    one.rest = if (leg.timed) 0 else leg.ms - one.gone
                    legs += one.legs.removeFirst()
                    one.fromX = x
                    one.fromY = y
                    one.gone = 0
                    rest(one)
                    val more = minOf(one.rest, room - t)
                    if (more > 0) { t += more; one.rest -= more; stops += Stop(x, y, t) }
                }
                one.free = begin + t
                one.lies = early + t
                busy += one
            }
            // One that is on a way that takes its time does not lift before it is known that Android has the last piece of that in time.
            val lifts = acts && one.legs.isEmpty() && one.rest == 0L && ready(one) && (comers.isEmpty() || one !== down[0] || down.size == 1) &&
                (one.timed != 2 || legs.none { it.timed })
            val end = maxOf(if (acts) t else 0, start + 1, if (lifts && comers.isNotEmpty()) until + 1 else until)
            if (stops.isEmpty() || end > stops.last().at) stops += Stop(one.x, one.y, end)
            pieces += Piece(one, fromX, fromY, start, stops, lands, lifts, legs)
            if (lifts) up(one, begin + end)
        }
        val told = told(pieces)
        // What comes next follows right behind the last thing that Android says.
        val length = told.lastOrNull() ?: 0
        tail = begin + length
        stamp += length
        early += length
        return Slice(pieces, begin = begin).also { slice ->
            slice.stamp = stamp - length
            slice.early = before
            slice.blur = blur
            slice.fresh = idle > 0
            slice.told = told
            for (one in busy + comers) one.slice = slice
            for (piece in pieces) if (piece.finger.glides && !piece.finger.taken) piece.finger.track += slice to piece
            if (idle > 0) for (one in down) if (travels(one, slice)) one.gap = slice
        }
    }

    /** Whether a finger is held up when Android gets this slice too late. */
    private fun travels(one: Finger, slice: Slice) = one.timed == 2 && (one.slice === slice || moves(one))

    /** An app takes the speed of a finger from where it was at what time. When Android has had nothing to do for a moment, the finger has to
     * go at once where it would be by then.
     * @param idle for how long */
    private fun hurry(one: Finger, begin: Long, idle: Long) {
        if (one.taken || one.stopped || one.timed == 0 || one.legs.firstOrNull()?.timed != true) return
        one.behind += idle - hurried
        // It forgets all that was before such a gap, and what is left is too short to tell.
        if (idle > BLANK_MS) one.vague = true
        if (one.behind > 1) {
            one.behind -= skip(one, one.behind, begin)
            one.jumps = one.legs.isNotEmpty() && place(one, one.legs.first(), one.gone + 1) != one.x to one.y
        }
        // It has to lie still before it lifts.
        if (unsure(one)) { one.stopped = true; follow(one, stop(one.endX, one.endY, forgets(one)), begin) }
    }

    /** The way of a finger goes on without it for so long.
     * @return how much of that there was */
    private fun skip(one: Finger, ms: Long, begin: Long): Long {
        val all = minOf(ms, one.left - 1)
        one.gone += all
        while (one.gone >= one.legs.first().ms) one.legs.removeFirst().let { one.gone -= it.ms; one.fromX = it.x; one.fromY = it.y }
        // It is there already, and Android would say nothing of what is left.
        if (one.legs.all { it.x == one.x && it.y == one.y }) {
            one.free = begin
            one.lies = early
            one.legs.forEach { it.reached(true) }
            one.legs.clear()
            one.gone = 0
        }
        return all
    }

    /** Whether an app could take it for faster than it was. */
    private fun unsure(one: Finger) = one.vague || one.behind >= ODD_MS

    /** Whether what it scrolls would go on by itself if it lifted now. It comes to rest at the end of its way, but it may have been a little
     * late on a part of that, and apps look at all of it. */
    private fun throws(one: Finger): Boolean {
        val all = one.track.flatMap { (slice, piece) ->
            slice.told.filter { it in piece.start..piece.end }.map { at -> piece.place(at).let { (x, y) -> Stop(x, y, slice.stamp + at) } } }
        return hypot(pace(all) { it.x }, pace(all) { it.y }) > slop * THROWS
    }

    /** When a finger gets to the next place that its app has to hear of. @param start when it goes on */
    private fun mark(one: Finger, start: Long): Long {
        var at = start - one.gone
        for (leg in one.legs) { at += leg.ms; if (leg.marks) return at }
        return Long.MAX_VALUE
    }

    private fun up(one: Finger, at: Long) {
        one.until = at
        down -= one
        if (one.half < 0) return
        gone += one
        if (one.harm > 1) pressed[one.half] = at
    }

    /** How long a finger still lies where it is when the next slice begins. Android is through with a slice when there is
     * nothing more to see, and that can be before its time is over. It can also be ahead of what is known here, and no rest
     * gets shorter by that. Or it is late, and what it gets follows on the last thing that it had, however long ago that was. */
    private fun still(one: Finger, now: Long, begin: Long) =
        maxOf(0, one.free + one.rest - (one.slice?.takeIf { it in sent }?.let { minOf(it.end, begin) } ?: now), one.lies + one.rest - early)

    /** When something is to be seen of a finger in the next slice. */
    private fun seen(one: Finger, still: Long): Long {
        var ms = 0L
        var from = one.fromX to one.fromY
        var gone = one.gone
        for (leg in one.legs) {
            while (gone < leg.ms) { gone++; ms++; if (place(from, leg, gone) != one.x to one.y) return still + ms }
            gone = 0
            from = leg.x to leg.y
        }
        return if (free(one) && !one.waits) still + ms else Long.MAX_VALUE
    }

    /** Whether a finger is somewhere else at the end of a slice, or leaves in it. One that turns round can be back where it
     * was, and Android need not have looked in between. */
    private fun shows(one: Finger, still: Long): Boolean {
        if (one.legs.isEmpty()) return ready(one) && still <= SLICE_MS
        var left = SLICE_MS - still
        var from = one.fromX to one.fromY
        var gone = one.gone
        for (leg in one.legs) {
            if (left <= 0) break
            val ms = minOf(left, leg.ms - gone)
            if (gone + ms < leg.ms) return place(from, leg, gone + ms) != one.x to one.y
            left -= ms
            gone = 0
            from = leg.x to leg.y
        }
        return left < SLICE_MS - still && from != one.x to one.y
    }

    private fun place(one: Finger, leg: Leg, ms: Long) = place(one.fromX to one.fromY, leg, ms)
    private fun place(from: Pair<Int, Int>, leg: Leg, ms: Long): Pair<Int, Int> {
        // Android says nothing at the end of a way when the finger is there already. So a single pixel comes only then.
        fun go(from: Int, to: Int) = if (leg.marks && ms < leg.ms && abs(to - from) == 1) from else Math.round(from + (to - from) * (ms.toFloat() / leg.ms))
        return go(from.first, leg.x) to go(from.second, leg.y)
    }

    private fun follow(one: Finger, legs: List<Leg>, now: Long) {
        if (one.legs.isEmpty()) maxOf(0, now - one.free).let { one.free += it; one.lies += it }
        one.legs += legs
        if (one.legs.size == legs.size) rest(one)
    }

    /** A finger that lies still needs nothing sent. It only goes on later. */
    private fun rest(one: Finger) {
        while (true) {
            val leg = one.legs.firstOrNull()?.takeIf { it.x == one.x && it.y == one.y } ?: return
            one.rest += leg.ms
            one.legs.removeFirst()
            leg.reached(true)
            // At the end of a way that takes its time nobody has to wait for that. Whether it may lift is another matter.
            if (leg.timed && one.legs.isEmpty()) one.rest = 0
        }
    }

    /** What has moved is no press any more. */
    private fun moved(one: Finger) = abs(one.x - one.startX) > slop || abs(one.y - one.startY) > slop
    /** But a button is let go of only when the finger is outside of it, and [slop] more. */
    private val away = maxOf(3 * slop, (OUT_MS * pace).toInt())
    private fun far(one: Finger) = abs(one.x - one.startX) > away || abs(one.y - one.startY) > away

    /** Whether one that was called off lifts. If it can, it waits until it is alone, and is cancelled. But two never are, and nobody
     * waits for one that is held. */
    private fun leaves(one: Finger) = one.harm == 0 || down.any { it !== one && (it.open || it.taken && (one.harm < it.harm || one.harm == it.harm && one !== down[0])) }

    /** Where one that is called off goes. It lets go of what it presses, and what it has moved goes back to where it was. But some
     * apps click when a finger comes back to a button and lifts there. */
    private fun home(one: Finger, lifts: Boolean): List<Leg> {
        val (outX, outY) = one.out ?: (one.startX to if (one.startY > 2 * away) one.startY - away else one.startY + away)
        val out = Leg(outX, outY, OUT_MS)
        fun back(x: Int, y: Int) = Leg(one.startX, one.startY, (hypot((x - one.startX).toFloat(), (y - one.startY).toFloat()) / pace).toLong().coerceIn(OUT_MS, 250))
        if (one.harm == 2 && lifts) return listOf(out)
        if (one.harm > 0) return if (far(one)) listOf(back(one.x, one.y)) else listOf(out, back(outX, outY))
        if (far(one)) return listOf(Leg(one.x, one.y, 0))
        // A scroll goes on until it is no press for sure.
        val share = minOf(1f, (away + 1f) / abs(one.endY - one.startY))
        return listOf(Leg(one.startX + ((one.endX - one.startX) * share).roundToInt(), one.startY + ((one.endY - one.startY) * share).roundToInt(), OUT_MS))
    }

    /** One that is not alone cannot be cancelled. */
    private fun back(one: Finger, now: Long) {
        one.backing = true
        one.lifts = leaves(one)
        one.legs.clear()
        one.gone = 0
        one.rest = 0
        one.fromX = one.x
        one.fromY = one.y
        val way = home(one, one.lifts)
        follow(one, way + way.last().let { stop(it.x, it.y, forgets(one)) }, now)
    }

    /** When Android says something of these. It looks at its own pace and at every start and end, and says where they all are when one
     * of them has moved, comes or goes. */
    private fun told(pieces: List<Piece>): List<Long> {
        val step = step().coerceAtLeast(1)
        val keys = pieces.flatMapTo(java.util.TreeSet()) { listOf(it.start, it.end) }
        val seen = HashMap<Piece, Pair<Int, Int>>()
        val told = ArrayList<Long>()
        var at = keys.first()
        while (true) {
            var news = false
            for (piece in pieces) if (at in piece.start..piece.end) {
                val place = piece.place(at)
                val before = seen.put(piece, place)
                if (at == piece.start && piece.lands || at == piece.end && piece.lifts || before != null && before != place) news = true
            }
            if (news) told += at
            val key = keys.higher(at) ?: return told
            at = if (pieces.any { at in it.start..it.end }) minOf(key, at + step) else key
        }
    }

    companion object {
        /** A shorter slice lets another finger in sooner. Each one is a call to Android. */
        const val SLICE_MS = 16L
        /** Longer than anybody stays. */
        private const val ALL_MS = 3_600_000L
        private const val LEAD_MS = 8L
        /** The least that it takes. */
        private const val SHORT_MS = 2L
        /** Slices that Android has not reported. A report comes by way of the app's main thread, and a finger must not stop
         * while that is busy. */
        private const val MOST = 32
        /** For the same reason a late report alone does not mean that Android is late. */
        private const val BUSY_MS = 24L
        private const val LATE_MS = 5_000L
        /** To ask an app what is at a place takes about as long. */
        private const val NEAR_MS = 40L
        private const val SURE_MS = 60L
        /** What an answer takes, and how long it is worth waiting for one, also for a finger that has let another one pass. */
        private const val MEET_MS = 16L
        private const val LATE_ANSWER_MS = 60L
        private const val PATIENT_MS = 150L
        const val GAP_MS = 80L
        /** As long as the finger is down. */
        const val HELD = Long.MAX_VALUE
        /** For a press on a web page. Some wait this long for a second one before they click, and forget it when the focus goes. */
        const val PAGE_MS = 330L
        /** From a finger that goes down until its window has the focus and the other one knows that it has lost it. At least, and on the
         * slowest phone. */
        private const val FOCUS_MS = 100L
        private const val SLOW_MS = 300L
        /** What it takes until the focus is in the park. The windows hear that they have lost it before they hear of any touch after that. */
        private const val TAKES_MS = 35L
        private const val HEARS_MS = 4L
        /** It has not come by then, and most likely will not. */
        private const val LOST_MS = 150L
        /** Until it is tried again, and twice as long each time after that. */
        private const val VAIN_MS = 2_000L
        /** Whoever needs it for less is over before it is there. */
        private const val WORTH_MS = 100L
        /** From a press until the words for what it presses come. */
        private const val KEYS_MS = 300L
        /** Until the next words come. */
        private const val MORE_MS = 100L
        /** So long at most the other half has to wait for them. */
        private const val TYPES_MS = 1_000L
        /** For how long after its last step a half still counts as at work. */
        private const val ACTIVE_MS = 1_000L
        private const val NEVER = Long.MAX_VALUE / 4
        /** Lists hardly go on by themselves at this speed: 125 dp in a second. In parts of the slop, which is 8 dp, and milliseconds. */
        private const val THROWS = 1 / 64.0
        /** Android and Chrome both forget a finger's speed after 40 ms without movement. */
        const val STILL_MS = 60L
        /** The least that takes, for an app that reckons a little ahead. */
        private const val STOP_MS = 50L
        /** All that is remembered, for one that hears of the finger meanwhile. */
        private const val FORGET_MS = 110L
        /** Nobody knows better what Android writes on something, or how long it had nothing to do. A finger that is less late than this at
         * the end of its way throws next to nothing. */
        private const val ODD_MS = 4L
        /** A call to Android may have reached it at its start or only at its end. On the way itself that matters more. */
        private const val DOUBT_MS = 2L
        private const val BLANK_MS = 35L
        /** So long a report that tells is worth waiting for. */
        private const val HOLD_MS = 8L
        /** From the end of what brings somebody until Android has said so, with a little to spare. */
        private const val KNOWN_MS = 16L
        /** The user's finger may still be on the screen. */
        private const val CALM_MS = 1_000L
        /** A touch of ours would end that finger where both are watched, as Android's own swipes for Home, Back and the last apps
         * are. The next touch of the model does not wait for this. */
        private const val HEAL_MS = 3_000L
        /** Until an app has forgotten the speed of a finger that nobody moves any more. */
        private const val PAUSE_MS = 45L
        /** That often, until it is a long press anyway. */
        private const val QUICK = 8
        /** What a call to Android takes, until its first report shows that. */
        private const val CALL_MS = 1L
        /** Until the user's finger has cut others short. */
        private const val MEETS_MS = 8L
        /** Until one that comes from somewhere else lifts. A browser takes a finger for still after 80 ms, and lists do so after 40. */
        private const val LIES_MS = 82L
        /** From the report until the pixel has heard of it for sure. */
        private const val HEARD_MS = 150L
        private const val OUT_MS = 32L
        private const val TRIES = 7
        /** Android has no more numbers. Only one finger at a time gets to this one. */
        private const val LAST = 10
        private const val FEW = 6
        /** What a scroll takes. */
        private const val LONG_MS = 120L
        const val MENDER = -2
        const val GUARD = -3
        /** From a press until a menu that it opens is known to be there. A busy phone took more than 200 ms. */
        private const val OPENS_MS = 500L
    }
}

/** How fast apps think a finger is, in pixels a millisecond: they put a parabola through where it was in the last 100 ms, and take how steep
 * that is at its end. What was before a gap of 40 ms does not count. Android, Chrome and Compose all do the same. */
internal fun pace(all: List<Fingers.Stop>, where: (Fingers.Stop) -> Int): Double {
    val last = all.lastOrNull() ?: return 0.0
    val some = ArrayList<Fingers.Stop>()
    for (stop in all.asReversed()) {
        if (last.at - stop.at > 100 || (some.lastOrNull()?.at ?: stop.at) - stop.at > 40) break
        some += stop
    }
    val n = some.size
    val t = some.map { (it.at - last.at).toDouble() }
    val s = some.map { (where(it) - where(last)).toDouble() }
    fun sum(what: (Int) -> Double) = (0 until n).sumOf(what)
    val t1 = sum { t[it] }; val t2 = sum { t[it] * t[it] }
    val a = t2 - t1 * t1 / n
    val b = sum { t[it] * s[it] } - t1 * sum { s[it] } / n
    val c = sum { t[it] * t[it] * t[it] } - t1 * t2 / n
    val d = sum { t[it] * t[it] * s[it] } - t2 * sum { s[it] } / n
    val e = sum { t[it] * t[it] * t[it] * t[it] } - t2 * t2 / n
    val much = a * e - c * c
    // Two places make a line.
    return if (much > 1e-6) (b * e - d * c) / much else if (a > 0) b / a else 0.0
}
