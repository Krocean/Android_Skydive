package inc.`fun`.joyride.skydive

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot

/** A straight piece of a finger's way, in whole pixels. One that leads nowhere is a rest. */
internal class Leg(val x: Int, val y: Int, val ms: Long, /** Told whether the finger got there. */ val reached: (Boolean) -> Unit = {})

/** One touch, from the place where it goes down.
 * @param lane the half of a split screen it is in. -1 when nobody else may touch meanwhile.
 * @param whole Android gets its one leg in one piece, so that nothing can stretch it.
 * @param twice it goes down once more, [Fingers.GAP_MS] later.
 * @param open it stays down until somebody lifts it.
 * @param keeps nobody else goes down after it until it is taken.
 * @param ask whether its place is still the right one. It is called when the finger can soon go down, and
 * [Fingers.answer] says yes. Null when that does not matter.
 * @param over told once how it ended. */
internal class Finger(val lane: Int, val startX: Int, val startY: Int, legs: List<Leg>, val whole: Boolean = false,
    val twice: Boolean = false, internal var open: Boolean = false, val keeps: Boolean = false, val ask: (() -> Unit)? = null,
    val landed: () -> Unit = {}, val over: (Reply) -> Unit = {}) {
    internal val legs = ArrayDeque(legs)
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
 * @param slop how far a finger moves before Android takes it for more than a press, in pixels.
 * @param pace pixels in a millisecond for a finger that goes back to where it came from.
 * @param joinBy how long after the first finger another one may join it.
 * @param checks whether Android can be left with fingers that nobody lifts.
 * @param apart whether the last finger may only leave when Android has reported all others gone.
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
    class Slice(val pieces: List<Piece>, val ends: Boolean = false, internal val never: Boolean = false) {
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

    fun add(finger: Finger) { waiting += finger }

    /** The place of a finger is still the right one. */
    fun answer(finger: Finger, now: Long) { finger.asked = false; finger.sure = now + SURE_MS }

    fun move(finger: Finger, leg: Leg, now: Long) {
        if (finger !in down || !finger.open || finger.taken) return leg.reached(false)
        follow(finger, listOf(leg), now)
    }

    /** @param rest how long it lies still first. */
    fun lift(finger: Finger, rest: Long, now: Long) {
        if (finger !in down || !finger.open || finger.taken) return
        finger.open = false
        follow(finger, listOf(Leg(finger.x, finger.y, rest)), now)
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
        if (checks) { heal = now + (PAUSE_MS shl tries); if (tries++ >= TRIES) { heal = Long.MAX_VALUE; tries = 0 } }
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
        if (finger.keeps && reply == Reply.DONE) keeper = finger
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
        if (sent.isNotEmpty()) { call(now, tail); return null }
        call(now, now)
        val group = turn.filterTo(ArrayList()) { it.sure > now }
        val one = group.firstOrNull() ?: return null
        // Both want to go down now, and one only waits for its answer. Then they do so in the same moment.
        turn.firstOrNull { it !in group && it.asked && now < it.since + MEET_MS && !(apart && one.whole && it.whole) && !mender.blind }
            ?.let { wake = minOf(wake, it.since + MEET_MS); return null }
        // The one that stays longest is the first, and leaves last.
        group.sortByDescending { it.left }
        if (group.size > 1 && (apart && group[0].whole || mender.blind)) group.remove(if (group[0] === one) group[1] else group[0])
        numbers = 0
        began = now
        tail = now
        return slice(now, group)
    }

    /** Some are down. */
    private fun more(now: Long): Slice? {
        for (one in down) if (one.taken && !one.backing && down.size > 1 && (one !== down[0] || down.any { !it.taken })) back(one, now)
        val fit = turn.firstOrNull { joins(it, now) }
        call(now, if (fit != null) tail else down.maxOf { if (it.open || it.taken) Long.MAX_VALUE else maxOf(it.free + it.rest, tail) + it.left })
        val another = fit?.takeIf { it.sure > now }
        var at = if (another != null) tail else Long.MAX_VALUE
        for (one in down) if (one.legs.isNotEmpty() || ready(one)) at = minOf(at, if (moves(one)) tail else maxOf(due(one), tail))
        if (at == Long.MAX_VALUE) return null
        // What follows at once is sent before the last one is over. Android puts it behind that.
        if (at <= tail) at = tail - LEAD_MS
        if (now < at) { wake = minOf(wake, at); return null }
        if (sent.size >= MOST) return null
        return slice(now, listOfNotNull(another))
    }

    /** Let those know who can soon go down. @param at when the first of them can */
    private fun call(now: Long, at: Long) {
        if (at != Long.MAX_VALUE) for (one in turn) if (one.sure <= now && !one.asked && one.ask != null) {
            if (at - now <= NEAR_MS) { one.asked = true; one.since = now; one.ask.invoke() } else wake = minOf(wake, at - NEAR_MS)
        }
    }

    /** It is on its way, without a rest before the next piece. */
    private fun moves(one: Finger) = one.legs.isNotEmpty() && one.rest == 0L

    /** When a finger can go on. A rest begins when Android says that what came before it is over. */
    private fun due(one: Finger) = if (one.rest == 0L) one.free else if (one.slice in sent) Long.MAX_VALUE else one.free + one.rest

    /** Whether a finger can join those that are down. */
    private fun joins(one: Finger, now: Long) = down.size == 1 && one.lane >= 0 && down[0].lane >= 0 && down[0].lane != one.lane &&
        sent.none { slice -> slice.pieces.any { it.finger.lane == one.lane && it.finger !in down } } &&
        maxOf(now, tail) + opening(one) - began <= joinBy &&
        // Two with the last number at once would be one to Android. And if it cannot be made sure that nobody else has
        // left a finger, two at once could stop the phone.
        down[0].id < LAST && (!one.open || numbers < LAST) && !mender.blind &&
        (down[0].open || maxOf(0, down[0].free + down[0].rest - maxOf(now, tail)) + down[0].left >= patience(one))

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
        for (one in comers) { one.id = minOf(numbers, LAST); numbers += if (one.twice) 2 else 1; one.free = begin + at }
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
                down -= one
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
            if (lifts) down -= one
        }
        tail = begin + last(pieces)
        return Slice(pieces).also { slice -> for (one in busy + comers) one.slice = slice }
    }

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
        /** Longer than Android takes for an answer, and shorter than the first one's touch would keep the other waiting. */
        private const val MEET_MS = 16L
        const val GAP_MS = 80L
        /** Android and Chrome both forget a finger's speed after 40 ms without movement. */
        const val STILL_MS = 60L
        /** The user's finger may still be on the screen. */
        private const val PAUSE_MS = 30L
        private const val CALM_MS = 1_000L
        private const val TRIES = 7
        /** Android has no more numbers. Only one finger at a time gets to this one. */
        private const val LAST = 10
        private const val FEW = 6
        /** What a scroll takes. */
        private const val LONG_MS = 380L
        const val MENDER = -2
    }
}
