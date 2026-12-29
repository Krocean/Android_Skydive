package inc.`fun`.joyride.skydive

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

/** A straight piece of a finger's way, in whole pixels. One that leads nowhere is a rest. */
internal class Leg(val x: Int, val y: Int, val ms: Long, /** Told whether the finger got there. */ val reached: (Boolean) -> Unit = {})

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
 * @param ask whether its place is still the right one. It is called when the finger can soon go down, and
 * [Fingers.answer] says yes. Null when that does not matter.
 * @param still a last look right before it goes down. It takes next to no time.
 * @param wonder what it goes down on, and so how long it [binds], is not known yet, and matters now because the other half
 * is at work too. Called once. [Fingers.know] says it.
 * @param over told once how it ended. */
internal class Finger(val lane: Int, val startX: Int, val startY: Int, legs: List<Leg>, internal var binds: Long, val half: Int = lane,
    val whole: Boolean = false, val twice: Boolean = false, internal var open: Boolean = false, val keeps: Boolean = false,
    val ask: (() -> Unit)? = null, val still: () -> Boolean = { true }, internal var wonder: (() -> Unit)? = null,
    val landed: () -> Unit = {}, val over: (Reply) -> Unit = {}) {
    internal val legs = ArrayDeque(legs)
    internal val silent = legs.isEmpty() && !open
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
    internal var backing = false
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
 * @param slop how far a finger moves before Android takes it for more than a press, in pixels.
 * @param pace pixels in a millisecond for a finger that goes back to where it came from.
 * @param joinBy how long after the first finger another one may join it.
 * @param checks whether Android can be left with fingers that nobody lifts.
 * @param apart whether two that Android gets in one piece may not be down together. The last one would leave before Android
 * has reported the other one gone.
 * @param step how often Android looks where the fingers are.
 * @param lost told when somebody else took the fingers away, and whether two were at work. */
internal class Fingers(private val slop: Int, private val pace: Float, private val joinBy: Long, private val checks: Boolean,
    private val apart: Boolean, private val step: () -> Long, private val lost: (together: Boolean) -> Unit = {}) {

    /** Where a finger is at a time. */
    class Stop(val x: Int, val y: Int, val at: Long)
    /** What a finger does in a slice. The times count from its beginning.
     * @param stops what it comes by, each at its own pace. The last one is the end.
     * @param lands it goes down here, or is still down from the slice before. */
    class Piece(val finger: Finger, x: Int, y: Int, start: Long, stops: List<Stop>, val lands: Boolean, val lifts: Boolean,
        internal val legs: List<Leg> = emptyList()) {
        val way = listOf(Stop(x, y, start)) + stops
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
     * @param never the next one ends it before anything happens. */
    class Slice(val pieces: List<Piece>, val ends: Boolean = false, internal val never: Boolean = false, internal val begin: Long = 0) {
        /** When Android is through with it, and when it should have said so. */
        internal var end = 0L
        internal var by = 0L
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
    /** When Android is through with everything it was sent. */
    private var tail = 0L
    private var ending = false
    /** When a finger last went down in each half, and those that are up again and may still bind the focus. */
    private val came = longArrayOf(0, 0)
    private val gone = ArrayList<Finger>()
    /** Those who may move it without a finger, and have not done so yet. */
    private val turning = ArrayList<Finger>()
    private val mender = Mender(checks)
    /** When to put right what somebody else did, if no touch does it sooner. */
    private var heal = Long.MAX_VALUE
    private var tries = 0
    /** When a finger of the user that came in is gone, as far as anybody can tell. */
    private var calm = 0L

    /** When to ask for the next slice again. A report of the last one may make it sooner. */
    var wake = Long.MAX_VALUE
        private set
    val idle get() = waiting.isEmpty() && down.isEmpty() && sent.isEmpty()
    /** Nothing more to do, and Android is left as it should be. */
    val through get() = idle && heal == Long.MAX_VALUE && !(last && mender.doubt) && !(mender.blind && calm > 0)
    private var last = false
    /** Nothing is worth a second try. */
    val finished get() = last

    fun add(finger: Finger) { waiting += finger }

    /** What a finger is on. @param binds as in [Finger] */
    fun know(finger: Finger, binds: Long) { finger.binds = binds; finger.wonder = null }

    /** The focus goes to its half now without a finger, or not at all. */
    fun turned(finger: Finger, now: Long) {
        if (waiting.remove(finger)) over(finger, Reply.STALE)
        else if (turning.remove(finger)) came[finger.half] = maxOf(came[finger.half], now)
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
        follow(finger, listOf(Leg(x, y, rest)), now)
    }

    /** Take a finger away without pressing or dropping anything. */
    fun take(finger: Finger) {
        if (keeper === finger) keeper = null
        if (waiting.remove(finger)) return over(finger, Reply.STALE)
        if (finger.done || finger.taken) return
        finger.taken = true
        if (finger !in down) return
        finger.open = false
        finger.legs.forEach { it.reached(false) }
        finger.legs.clear()
        finger.gone = 0
        finger.rest = 0
    }

    fun takeAll() = (waiting + all).forEach(::take)

    /** Nobody touches anything after this. */
    fun finish() { takeAll(); last = true }

    /** The user has touched the screen, or anything else that Android may have mixed up with these fingers. */
    fun doubt(now: Long) { calm = now + CALM_MS; mender.ask() }
    /** The pixel in the corner has felt a touch of a service. */
    fun arrived() = mender.arrived()

    /** What to send now, or null. */
    fun next(now: Long): Slice? {
        wake = Long.MAX_VALUE
        sent.firstOrNull()?.let {
            // Android can forget to report. Nothing it was sent can be trusted then.
            if (now >= it.by) lose(Reply.STALE, now) else wake = it.by
        }
        if (ending) return null
        while (true) {
            val one = turn.firstOrNull { it.silent && soonest(it, now) <= now } ?: break
            waiting -= one
            turning += one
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

    /** Android reports slices in the order they were sent.
     * @param ok whether all of it was done. Null when Android did not take it at all. */
    fun report(slice: Slice, ok: Boolean?, now: Long) {
        if (slice !in sent) return
        if (slice.mends) {
            sent -= slice
            if (!mender.report(slice, ok == true, now)) interrupted(ok, now)
        } else if (slice.ends) {
            mender.ask(left())
            for (finger in all) over(finger, Reply.STALE)
            down.clear()
            sent.clear()
            ending = false
        } else if (ok == true) done(slice, now)
        else if (!ending) interrupted(ok, now)
    }

    private fun interrupted(ok: Boolean?, now: Long) {
        val together = all.size > 1
        lose(if (ok == null) Reply.FAILED else Reply.STALE, now)
        if (ok != null) lost(together)
    }

    private fun done(slice: Slice, now: Long) {
        // Android was busy, and everything after this is late too. Or it was thought to be, and is not.
        val off = now - slice.end
        val shift = if (off > BUSY_MS) off - BUSY_MS else minOf(off, 0)
        tail += shift
        for (one in sent) one.end += shift
        for (one in down) if (one.slice in sent) one.free += shift
        sent -= slice
        // What Android does later than planned is not over yet.
        for (one in slice.fingers) if (one.slice === slice) one.free += maxOf(0, off)
        for (piece in slice.pieces) if (piece.lands && off > 0) piece.finger.let {
            if (it.half >= 0) came[it.half] = maxOf(came[it.half], slice.begin + piece.start + off)
            if (it.from == slice.begin + piece.start) it.from += off
        }
        for (piece in slice.pieces) {
            if (piece.lands) piece.finger.landed()
            for (leg in piece.legs) leg.reached(true)
        }
        for (piece in slice.pieces) if (piece.lifts && piece === slice.pieces.last { it.finger === piece.finger })
            over(piece.finger, if (piece.finger.backing) Reply.STALE else Reply.DONE)
    }

    private fun lose(reply: Reply, now: Long) {
        if (all.isNotEmpty()) mender.ask(left())
        calm = now + CALM_MS
        if (checks) { heal = now + (HEAL_MS shl minOf(tries, 2)); if (tries++ >= TRIES) { heal = Long.MAX_VALUE; tries = 0 } }
        val lost = (all + waiting).distinct()
        waiting.clear()
        down.clear()
        sent.clear()
        ending = false
        for (finger in lost) over(finger, reply)
    }

    /** Those that Android may still count if all this was cut short. */
    private fun left() = (sent.filter { !it.mends }.map { it.fingers } + listOf(down)).filter { it.isNotEmpty() }.distinct().map { all ->
        all.mapIndexed { i, it -> if (i == 0) Mender.Left(it.id, it.x, it.y) else Mender.Left(it.id, it.startX, if (moved(it)) it.startY else off(it)) }
    }

    private fun over(finger: Finger, reply: Reply) {
        if (finger.done) return
        finger.done = true
        // Nobody would take one again that was taken before this.
        if (finger.keeps && reply == Reply.DONE && !finger.taken) keeper = finger
        finger.legs.forEach { it.reached(false) }
        finger.legs.clear()
        finger.over(reply)
    }

    /** The last finger can be cancelled. Android still knows its number, or gives it 0. */
    private fun end(now: Long): Slice? {
        val last = all.singleOrNull()?.takeIf { it.taken && (it.id == 0 || it in down) } ?: return null
        ending = true
        tail = maxOf(tail, now)
        return Slice(listOf(Piece(last, last.x, last.y, 0, listOf(Stop(last.x, last.y, 1)), lands = false, lifts = true)), ends = true)
    }

    /** Nobody is down. */
    private fun first(now: Long): Slice? {
        // Nothing would tell whether it worked, and beside the user's finger it does not.
        if (mender.blind && calm > 0) {
            if (now < calm) { wake = minOf(wake, calm); return null }
            calm = 0
            mender.again()
        }
        if (waiting.isNotEmpty() || now >= heal || last || sent.lastOrNull()?.mends == true) {
            mender.next(now, sent.isEmpty())?.let { tail = now + it.pieces.maxOf(Piece::end); return it }
            if (mender.failed) { lose(Reply.FAILED, now); heal = Long.MAX_VALUE; return null }
            if (mender.doubt) { wake = minOf(wake, mender.wake); return null }
            if (sent.isEmpty()) { heal = Long.MAX_VALUE; tries = 0 }
        } else if (heal != Long.MAX_VALUE) wake = minOf(wake, heal)
        if (waiting.isEmpty()) return null
        // A new gesture takes away what is still under way.
        if (sent.isNotEmpty()) { call(now) { tail }; return null }
        call(now) { now }
        val group = chosen(now)
        if (group.isEmpty()) return null
        group.firstOrNull { !it.still() }?.let { take(it); return first(now) }
        numbers = 0
        began = now
        tail = now
        return slice(now, group)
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
        val all = turn.filter { !it.silent }.map { it to start(it) }.filter { it.second < NEVER }.sortedByDescending { it.first.left }
        val (one, at) = all.firstOrNull() ?: return emptyList()
        var plan = listOf(one); var begin = at; var sum = Long.MAX_VALUE
        all.getOrNull(1)?.let { (other, then) ->
            fun consider(who: List<Finger>, first: Long, second: Long) { if (first + second < sum) { sum = first + second; plan = who; begin = first } }
            if (one.binds == 0L && other.binds == 0L && !(apart && one.whole) && !mender.blind) maxOf(at, then).let { consider(listOf(one, other), it, it) }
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
    private fun delay(first: Finger, second: Finger) = maxOf(if (second.binds > 0) FOCUS_MS else 0, opening(first),
        if (first.binds == HELD) minOf(first.left, NEVER) else first.binds)

    /** Until when a finger binds the focus to its half. */
    private fun bound(one: Finger, now: Long) = when {
        one.taken -> 0
        // As long as it is down, nobody knows for sure when it leaves.
        one.binds == HELD -> if (one !in down) one.until else if (one.open) NEVER else
            (maxOf(one.free + one.rest, tail) + one.left).let { if (it > maxOf(now, tail)) it else NEVER }
        // What has moved is no press any more.
        !one.whole && moved(one) -> 0
        else -> one.from + one.binds
    }

    /** When a finger can go down without taking the focus from one in the other half, or losing its own. */
    private fun soonest(one: Finger, now: Long): Long {
        var at = 0L
        for (half in 0..1) if (half != one.half) {
            if (one.half >= 0 && one.binds > 0) at = if (turning.any { it.half == half }) NEVER else maxOf(at, came[half] + FOCUS_MS)
            for (other in down + gone) if (other.half == half) at = maxOf(at, bound(other, now))
        }
        return at
    }

    /** Some are down. */
    private fun more(now: Long): Slice? {
        for (one in down) if (one.taken && !one.backing && down.size > 1 && (one !== down[0] || down.any { !it.taken })) back(one, now)
        val fit = turn.firstOrNull { !it.silent && joins(it, now, maxOf(now, tail, soonest(it, now))) }
        call(now) { if (it === fit) tail else down.maxOf { one -> if (one.open || one.taken) NEVER else maxOf(one.free + one.rest, tail) + one.left } }
        val another = fit?.takeIf { it.sure > now && soonest(it, now) <= maxOf(now, tail) }
        var at = if (another != null) tail else Long.MAX_VALUE
        for (one in down) if (one.legs.isNotEmpty() || ready(one)) at = minOf(at, if (moves(one)) tail else maxOf(due(one), tail))
        if (at == Long.MAX_VALUE) return null
        // What follows at once is sent before the last one is over. Android puts it behind that.
        if (at <= tail) at = tail - LEAD_MS
        if (now < at) { wake = minOf(wake, at); return null }
        if (sent.size >= MOST) return null
        if (another?.still() == false) { take(another); return more(now) }
        return slice(now, listOfNotNull(another))
    }

    /** Let those know who can soon go down. @param at when the others are out of the way */
    private fun call(now: Long, at: (Finger) -> Long) {
        val next = turn
        for (one in next) {
            for (other in down + gone + next) if (one.half >= 0 && other.half == 1 - one.half) other.wonder?.let { other.wonder = null; it() }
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
    private fun joins(one: Finger, now: Long, at: Long) = down.size == 1 && one.lane >= 0 && down[0].lane >= 0 && down[0].lane != one.lane && at < NEVER &&
        sent.none { slice -> slice.pieces.any { it.finger.lane == one.lane && it.finger !in down } } &&
        at + opening(one) - began <= joinBy &&
        // Two with the last number at once would be one to Android. And if it cannot be made sure that nobody else has
        // left a finger, two at once could stop the phone.
        down[0].id < LAST && (!one.open || numbers < LAST) && !mender.blind &&
        (down[0].open || maxOf(down[0].free + down[0].rest, tail, now) + down[0].left - at >= patience(one))

    /** How long one that could join had better wait for a moment without others. The one that is there cannot leave while a
     * short touch is. And Android begins with the numbers again only when nobody is down: once they are all gone, whoever comes
     * waits for all of the touch that has the last one. So the fewer there are, the more it is worth to wait. */
    private fun patience(one: Finger) = maxOf(if (one.whole) opening(one) / 2 else 0, if (numbers < FEW) 0 else 2 * LONG_MS / (LAST - minOf(numbers, LAST) + 4))

    /** Whether a finger is through and may leave. The first one waits until Android has seen the next one come, or all others go. */
    private fun ready(one: Finger) = one.legs.isEmpty() && !one.open && (!one.taken || one.backing) && (one !== down[0] ||
        sent.none { slice -> slice.pieces.any { it.finger !== one && (it.lands || down.size == 1) } })

    /** The least that has to go in one piece: all of a short touch, and enough of a longer one to make clear what it is. */
    private fun opening(one: Finger): Long {
        val leg = one.legs.firstOrNull() ?: return 1
        if (one.whole) return if (one.twice) 2 * one.left + GAP_MS else one.left
        val way = hypot((leg.x - one.startX).toFloat(), (leg.y - one.startY).toFloat())
        return if (way == 0f) 1 else ceil(leg.ms * minOf(1f, (slop + 1) / way)).toLong().coerceIn(minOf(SLICE_MS, leg.ms), leg.ms)
    }

    /** Everybody goes on along its way for as long as the slice lasts, each part at its own pace. */
    private fun slice(now: Long, comers: List<Finger>): Slice {
        val begin = maxOf(now, tail)
        val at = if (down.isEmpty()) 0L else 1L
        // Everybody has to be there when somebody comes. Android counts them.
        val until = comers.maxOfOrNull { at + if (it.twice) it.left + GAP_MS else 0 } ?: 0
        for (one in comers) {
            one.id = minOf(numbers, LAST)
            numbers += if (one.twice) 2 else 1
            one.from = begin + at
            one.free = one.from
            if (one.half >= 0) came[one.half] = one.from + if (one.twice) one.left + GAP_MS else 0
        }
        gone.removeAll { bound(it, now) <= now }
        waiting -= comers.toSet()
        down += comers
        // Android would say nothing of a slice in which it sees nothing. One that is alone can have all it needs.
        val room = if (down[0].lane < 0) ALL_MS else maxOf(SLICE_MS, comers.maxOfOrNull { at + opening(it) } ?: down.minOf { seen(it, still(it, now, begin)) })
        val pieces = ArrayList<Piece>()
        val busy = ArrayList<Finger>()
        for (one in down.toList()) {
            val lands = one in comers
            val start = if (lands) at else 0
            val fromX = one.x; val fromY = one.y
            if (one.whole) {
                val leg = one.legs.first()
                for (from in listOfNotNull(start, if (one.twice) start + leg.ms + GAP_MS else null))
                    pieces += Piece(one, fromX, fromY, from, listOf(Stop(leg.x, leg.y, from + leg.ms)), lands = true, lifts = true)
                one.x = leg.x
                one.y = leg.y
                one.legs.clear()
                up(one, begin + pieces.last().end)
                continue
            }
            if (lands) rest(one)
            val stops = ArrayList<Stop>()
            val legs = ArrayList<Leg>()
            var t = start + if (lands) one.rest else still(one, now, begin)
            val acts = t < room || t == room && one.legs.isEmpty()
            if (acts) {
                if (one.rest > 0 && t > start) stops += Stop(fromX, fromY, t)
                one.rest = 0
                while (one.legs.isNotEmpty() && one.rest == 0L && t < room) {
                    val leg = one.legs.first()
                    val ms = minOf(leg.ms - one.gone, room - t)
                    one.gone += ms
                    t += ms
                    val (x, y) = place(one, leg, one.gone)
                    one.x = x
                    one.y = y
                    stops += Stop(x, y, t)
                    if (x != leg.x || y != leg.y) break
                    // Nothing can be seen of what is left of it.
                    one.rest = leg.ms - one.gone
                    legs += one.legs.removeFirst()
                    one.fromX = x
                    one.fromY = y
                    one.gone = 0
                    rest(one)
                    val more = minOf(one.rest, room - t)
                    if (more > 0) { t += more; one.rest -= more; stops += Stop(x, y, t) }
                }
                one.free = begin + t
                busy += one
            }
            val lifts = acts && one.legs.isEmpty() && one.rest == 0L && ready(one) && (comers.isEmpty() || one !== down[0] || down.size == 1)
            val end = maxOf(if (acts) t else 0, start + 1, if (lifts && comers.isNotEmpty()) until + 1 else until)
            if (stops.isEmpty() || end > stops.last().at) stops += Stop(one.x, one.y, end)
            pieces += Piece(one, fromX, fromY, start, stops, lands, lifts, legs)
            if (lifts) up(one, begin + end)
        }
        tail = begin + last(pieces)
        return Slice(pieces, begin = begin).also { slice -> for (one in busy + comers) one.slice = slice }
    }

    private fun up(one: Finger, at: Long) { one.until = at; down -= one; if (one.half >= 0) gone += one }

    /** How long a finger still lies where it is when the next slice begins. Android is through with a slice when there is
     * nothing more to see, and that can be before its time is over. It can also be ahead of what is known here, and no rest
     * gets shorter by that. */
    private fun still(one: Finger, now: Long, begin: Long) =
        maxOf(0, one.free + one.rest - (one.slice?.takeIf { it in sent }?.let { minOf(it.end, begin) } ?: now))

    /** When something is to be seen of a finger in the next slice. */
    private fun seen(one: Finger, still: Long): Long {
        val leg = one.legs.firstOrNull() ?: return if (ready(one)) still else Long.MAX_VALUE
        var ms = 1L
        while (one.gone + ms < leg.ms && place(one, leg, one.gone + ms) == one.x to one.y) ms++
        return still + ms
    }

    private fun place(one: Finger, leg: Leg, ms: Long) = Math.round(one.fromX + (leg.x - one.fromX) * (ms.toFloat() / leg.ms)) to
        Math.round(one.fromY + (leg.y - one.fromY) * (ms.toFloat() / leg.ms))

    private fun follow(one: Finger, legs: List<Leg>, now: Long) {
        if (one.legs.isEmpty()) one.free = maxOf(one.free, now)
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
        }
    }

    private fun moved(one: Finger) = abs(one.x - one.startX) > slop || abs(one.y - one.startY) > slop
    /** A press is over when the finger leaves what it holds. */
    private fun off(one: Finger) = (3 * slop).let { if (one.startY > 2 * it) one.startY - it else one.startY + it }

    /** One that is not alone cannot be cancelled. What it has moved goes back to where it was. */
    private fun back(one: Finger, now: Long) {
        one.backing = true
        one.fromX = one.x
        one.fromY = one.y
        fun leg(way: Float, y: Int) = Leg(one.startX, y, (way / pace).toLong().coerceIn(32, 250))
        val off = off(one)
        follow(one, (if (moved(one)) listOf(leg(hypot((one.x - one.startX).toFloat(), (one.y - one.startY).toFloat()), one.startY))
            else listOf(leg(3f * slop, off), leg(3f * slop, one.startY))) + Leg(one.startX, one.startY, STILL_MS), now)
    }

    /** When Android sends the last event of these. It looks at its own pace and at every start and end, and says
     * nothing of a finger that has not moved. What comes next follows right behind that event. */
    private fun last(pieces: List<Piece>): Long {
        val step = step().coerceAtLeast(1)
        val keys = pieces.flatMapTo(java.util.TreeSet()) { listOf(it.start, it.end) }
        val seen = HashMap<Piece, Pair<Int, Int>>()
        var last = 0L
        var at = keys.first()
        while (true) {
            for (piece in pieces) if (at in piece.start..piece.end) {
                val place = piece.place(at)
                val before = seen.put(piece, place)
                if (at == piece.start && piece.lands || at == piece.end && piece.lifts || before != null && before != place) last = at
            }
            val key = keys.higher(at) ?: return last
            at = if (pieces.any { at in it.start..it.end }) minOf(key, at + step) else key
        }
    }

    companion object {
        /** A shorter slice lets another finger in sooner. Each one is a call to Android. */
        const val SLICE_MS = 16L
        /** Longer than anybody stays. */
        private const val ALL_MS = 3_600_000L
        private const val LEAD_MS = 8L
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
        /** From a finger that goes down until its window has the focus and the other one knows that it has lost it. */
        private const val FOCUS_MS = 100L
        private const val NEVER = Long.MAX_VALUE / 4
        /** Android and Chrome both forget a finger's speed after 40 ms without movement. */
        const val STILL_MS = 60L
        /** The user's finger may still be on the screen. */
        private const val CALM_MS = 1_000L
        /** A touch of ours would end that finger where both are watched, as Android's own swipes for Home, Back and the last apps
         * are. The next touch of the model does not wait for this. */
        private const val HEAL_MS = 3_000L
        private const val TRIES = 7
        /** Android has no more numbers. Only one finger at a time gets to this one. */
        private const val LAST = 10
        private const val FEW = 6
        /** What a scroll takes. */
        private const val LONG_MS = 380L
        const val MENDER = -2
    }
}
