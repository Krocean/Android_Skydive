package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/** Android as far as fingers go. It moves them as it is told, and counts them as versions from 15 on do. */
private class Phone(checks: Boolean = false, joinBy: Long = Long.MAX_VALUE, private val keeps: Boolean = true, parks: Boolean = false, private val exact: Boolean = true) {
    class Touch(val finger: Finger, val at: Long) {
        val points = arrayListOf(finger.startX to finger.startY)
        val times = arrayListOf(at)
        /** What its app hears of: Android says where everybody is when one of them moves, and its own times. */
        val heard = arrayListOf(at to points[0])
        var up = -1L
        var cancelled = false
        val ms get() = up - at
    }
    private class Event(val at: Long, val slice: Fingers.Slice, val piece: Fingers.Piece, val kind: Int, val stop: Fingers.Stop)
    var now = 1_000L
    val touches = ArrayList<Touch>()
    val replies = HashMap<Finger, Reply>()
    /** When they were given. */
    val told = HashMap<Finger, Long>()
    var losses = 0
    /** Fingers that Android counts, and those it was sent. */
    val counted = LinkedHashSet<Int>()
    private val own = LinkedHashMap<Finger, Int>()
    private val whose = HashMap<Int, Finger>()
    private var numbers = 0
    private var more = 0
    private val events = ArrayList<Event>()
    private val later = ArrayList<Pair<Long, () -> Unit>>()
    private var free = 0L
    /** Somebody else has taken the fingers away. */
    private var cut = false
    /** Something lies over the pixel in the corner. */
    var covered = false
    var works = true
    var deaf = false
    /** The pixel is told when a finger comes down elsewhere. */
    var hears = false
    var gestures = 0
    /** How much it has not told of yet, and how often somebody joined before it had. */
    private var untold = 0
    var eager = 0
    /** When something was sent to put things right. */
    val mends = ArrayList<Long>()
    /** Fingers that Android has let come down. The others hurt nobody. */
    var landed = 0
    /** Android is busy until then, and does all of it late. And from when on, if that is not at once. */
    var hangs = 0L
    var stuck = 0L
    /** When it is through with everything that it was sent. */
    val through get() = free
    /** How long the main thread of the app holds up what it is told. */
    var busy = 0L
    /** The thread that moves the fingers sleeps until then. */
    var asleep = 0L
    /** How long a call to Android takes, and how much of that Android has it already. */
    var calls = 0L
    var sooner = 0L
    private var spoken = 0L
    /** How long the focus takes to its park and back. Null when it never gets there. */
    var parking: Long? = 20
    /** Something speaks against it. */
    var open = true
    /** When it was asked to come and to go, and from when to when it was there. */
    val takes = ArrayList<Long>()
    val leaves = ArrayList<Long>()
    val parked = ArrayList<LongArray>()
    private val park = object : Fingers.Park {
        override val open get() = this@Phone.open
        override fun take(on: Boolean) {
            if (on) takes += now else leaves += now
            tell(parking ?: return) { if (on) parked += longArrayOf(now, Long.MAX_VALUE) else parked.last()[1] = now; fingers.parked(on, now) }
        }
    }
    val fingers: Fingers = Fingers(24, 9f, joinBy, checks, keeps, false, { STEP }, if (parks) park else null) { losses++ }

    fun after(ms: Long, what: () -> Unit) { later += now + ms to what }
    /** It hears one thing after the other. */
    private fun tell(ms: Long, what: () -> Unit) { spoken = maxOf(spoken, now + ms + busy); later += spoken to what }

    /** Those that are down when everything is over. */
    private fun left() = own.keys.toMutableList().also { for (event in events) if (event.kind == DOWN) it += event.piece.finger else if (event.kind == UP) it -= event.piece.finger }

    private fun accept(slice: Fingers.Slice) {
        gestures++
        if (!works) return fingers.report(slice, null, now)
        if (slice.pieces[0].finger.lane == Fingers.MENDER) mends += now
        if (slice.ends) return cancel(slice)
        // Android takes every finger away when one of these is not so.
        val staying = slice.pieces.filter { !it.lands }
        if (untold++ > 0 && staying.isNotEmpty() && staying.size < slice.pieces.size) eager++
        // One that goes on with nobody does that too, and is done then. What puts things right may begin anew that way.
        if (slice.pieces[0].finger.lane == Fingers.MENDER && staying.isEmpty() && left().isNotEmpty()) cancel()
        // It puts this behind what it still has to do, however late it is with that. Else it begins when it gets round to it.
        val then = now + calls - sooner
        val until = if (then >= stuck) hangs else 0
        val begin = if (events.isNotEmpty() && (free >= then || then < until && stuck <= free)) free else maxOf(then, until, free)
        if (cut && left() != staying.map { it.finger }) return cancel(slice)
        assertEquals("all that are down go on", left(), staying.map { it.finger })
        assertTrue(staying.all { it.start == 0L })
        if (staying.isNotEmpty()) assertTrue("one that joins comes a moment later", slice.pieces.filter { it.lands }.all { it.start > 0 })
        for (a in slice.pieces) if (a.lifts) assertTrue("nobody comes while another one goes", slice.pieces.none { it.lands && it.start == a.end })
        for (piece in slice.pieces) {
            // Where these come down they must do no harm.
            if (piece.finger.lane == Fingers.MENDER && piece.lands) assertEquals(0 to 0, piece.way[0].x to piece.way[0].y)
            assertTrue("time goes on", piece.way.zipWithNext().all { (a, b) -> b.at > a.at })
            // All of a piece has one pace. So what Android gets is as long as if the finger were always as fast as at its fastest, to and fro.
            fun long(a: Fingers.Stop, b: Fingers.Stop) = hypot((b.x - a.x).toFloat(), (b.y - a.y).toFloat())
            val all = piece.way.zipWithNext()
            val pace = all.maxOfOrNull { (a, b) -> long(a, b) / (b.at - a.at) } ?: 0f
            // Up to the first 15 one may have to jump while another one comes.
            assertTrue("a way that nobody has to go", pace * (piece.end - piece.start) < (if (keeps) 3_000 else 30_000) + all.map { (a, b) -> long(a, b) }.sum())
        }
        // Android looks where they are at every start and end, and at its own pace in between. It says nothing when nobody has
        // moved, and what comes next follows right behind the last thing it said.
        val keys = slice.pieces.flatMapTo(java.util.TreeSet()) { listOf(it.start, it.end) }
        val places = HashMap<Fingers.Piece, Pair<Int, Int>>()
        var at = keys.first()
        var last = -1L
        while (true) {
            val all = ArrayList<Event>()
            for (piece in slice.pieces) if (at in piece.start..piece.end) {
                val (x, y) = piece.place(at)
                val before = places.put(piece, x to y)
                val kind = if (at == piece.start && piece.lands) DOWN else if (at == piece.end && piece.lifts) UP else MOVE
                if (kind == MOVE && (before == null || before == x to y)) continue
                // Before it lifts, Android says where it is.
                if (kind == UP && before != x to y) all += Event(begin + at, slice, piece, MOVE, Fingers.Stop(x, y, at))
                all += Event(begin + at, slice, piece, kind, Fingers.Stop(x, y, at))
                last = begin + at
            }
            // First it says where they are, then who leaves, and then who comes.
            events += all.sortedBy { when (it.kind) { MOVE -> 0; UP -> 1; else -> 2 } }
            val key = keys.higher(at) ?: break
            at = if (slice.pieces.any { at in it.start..it.end }) minOf(key, at + STEP) else key
        }
        assertTrue("Android calls off what shows nothing", last >= 0)
        free = last
    }

    private fun say(slice: Fingers.Slice, ok: Boolean) { val at = now; if (!deaf) tell(2) { untold--; fingers.report(slice, ok, now, if (exact) at else now) } }
    /** What is still to happen of what Android was sent. */
    val planned get() = events.size
    /** Fingers that press on although nobody knows of them any more. One in the corner presses nothing. */
    val strays get() = (counted - own.values.toSet()).filter { whose[it]?.lane != Fingers.MENDER }

    /** The event that ends everything is about the first finger that is down when all is over. */
    fun cancel(last: Fingers.Slice? = null) {
        val number = left().firstOrNull()?.let { own[it] ?: minOf(LAST, numbers + events.filter { e -> e.kind == DOWN }.indexOfFirst { e -> e.piece.finger === it }) } ?: 0
        if (own.isNotEmpty()) {
            if (own.size > 1 && last?.ends == true) fail("two are never cancelled on purpose")
            if (last == null) cut = true
            if (counted == setOf(number)) counted.clear()
            for (touch in touches) if (touch.up < 0) { touch.up = now; touch.cancelled = true }
        }
        events.map { it.slice }.distinct().forEach { say(it, false) }
        own.clear(); events.clear(); free = now
        last?.let { say(it, false) }
    }

    /** The user puts a finger down. That ends what is under way, and the first of ours after it has a number that is one higher. */
    fun user() {
        val at = now
        if (own.isNotEmpty() || events.isNotEmpty()) cancel()
        more = 1
        tell(3) { fingers.doubt(now, at) }
    }

    private fun run(event: Event) {
        val finger = event.piece.finger
        if (event.kind == DOWN) {
            if (own.isEmpty()) { numbers = more; more = 0 }
            val number = minOf(numbers, LAST)
            assertFalse("two with one number are one to Android", number in own.values)
            val fits = counted.size == own.size && number !in counted
            own[finger] = number
            if (fits) {
                landed++
                counted += number
                whose[number] = finger
                assertEquals("one that joins a finger which nobody knows of can stop the phone", own.values.toSet(), counted)
                if (finger.lane != Fingers.MENDER) touches += Touch(finger, now)
                else if (own.size == 1 && !covered) tell(2) { fingers.felt(false) }
                if (finger.lane != Fingers.MENDER && own.size == 1 && hears) tell(2) { fingers.heard() }
            }
            numbers++
            return
        }
        val fits = counted == own.values.toSet()
        val touch = touches.lastOrNull { it.finger === finger && it.up < 0 }
        if (fits) touch?.run { points += event.stop.x to event.stop.y; times += now }
        if (fits && event.kind == MOVE) for (one in touches) if (one.up < 0) { one.heard.removeAll { it.first == event.at }; one.heard += event.at to one.points.last() }
        if (event.kind == UP) {
            if (fits) {
                counted -= own.getValue(finger)
                touch?.up = now
                if (finger.lane == Fingers.MENDER && counted.isEmpty() && !covered) tell(2) { fingers.felt(true) }
            }
            own -= finger
        }
    }

    private fun go() {
        while (now >= asleep) {
            val slice = fingers.next(now) ?: return
            accept(slice)
            fingers.took(slice, now + calls)
            if (calls > 0) asleep = now + calls
        }
    }

    fun run(ms: Long): Phone {
        repeat(ms.toInt()) {
            go()
            while ((now >= hangs || now < stuck) && events.firstOrNull()?.let { it.at <= now } == true) {
                val event = events.removeAt(0)
                run(event)
                if (events.none { it.slice === event.slice }) say(event.slice, true)
            }
            val due = if (now < asleep) emptyList() else later.filter { it.first <= now }
            later -= due.toSet()
            due.forEach { it.second() }
            // Somebody can end it all at any time, and Android names the first of those that will be there last. Some versions stop
            // when that one has not come yet.
            if (own.keys.any { it.lane != Fingers.MENDER }) left().firstOrNull()?.let { assertTrue("the one that Android would name is there", it in own) }
            now++
        }
        return this
    }

    fun add(lane: Int, x: Int, y: Int, vararg legs: Leg, binds: Long = 0, whole: Boolean = false, twice: Boolean = false, open: Boolean = false, keeps: Boolean = false,
        out: Pair<Int, Int>? = null, ask: (() -> Unit)? = null, still: () -> Boolean = { true }): Finger {
        lateinit var finger: Finger
        finger = Finger(lane, x, y, legs.toList(), binds, if (y < 1160) 0 else 1, whole, twice, open, keeps, out, ask, still) { assertNull("told once", replies.put(finger, it)); told[finger] = now }
        fingers.add(finger)
        return finger
    }
    /** @param page the app has a web page there */
    fun tap(lane: Int, y: Int, twice: Boolean = false, keeps: Boolean = false, page: Boolean = false, ask: (() -> Unit)? = null) =
        add(lane, 500, y, Leg(500, y, 45), binds = if (page) Fingers.PAGE_MS else Fingers.HELD, whole = true, twice = twice, keeps = keeps, out = out(500, y), ask = ask)
    /** One on a web page that is over soon, or late. */
    fun page(lane: Int, y: Int, ms: Long) = add(lane, 700, y, Leg(700, y - 200, ms), binds = Fingers.HELD, out = out(700, y))
    fun press(lane: Int, y: Int) = add(lane, 300, y, Leg(300, y, 600), binds = 480, out = out(300, y))
    fun swipe(lane: Int, y: Int, page: Boolean = false) = add(lane, 700, y, Leg(700, y - 792, 280), Leg(700, y - 800, 100), binds = if (page) Fingers.HELD else 0, out = out(700, y))
    /** One as the app makes them. */
    fun scroll(lane: Int, y: Int, way: Int = -800, page: Boolean = false) =
        add(lane, 700, y, *WheelPath.legs(700, y, 0f, way.toFloat(), 24f, STEP + 1).toTypedArray(), binds = if (page) Fingers.HELD else 0, out = out(700, y))
    /** How fast it was when it lifted, in pixels a second. Lists and browsers lay a parabola through all that they have heard of in
     * the last 100 ms, but forget it when they hear nothing for 40. Where it lifts does not count. */
    fun speed(finger: Finger) = touch(finger).let { t ->
        val all = t.heard.reversed()
        val known = (all.take(1) + all.zipWithNext().takeWhile { (a, b) -> a.first - b.first <= 40 && all[0].first - b.first <= 100 }.map { it.second })
            .map { (at, place) -> Pair((at - all[0].first) / 1000.0, (place.second - all[0].second.second).toDouble()) }
        fun sum(what: (Double, Double) -> Double) = known.sumOf { what(it.first, it.second) }
        val n = known.size.toDouble(); val x = sum { x, _ -> x }; val x2 = sum { x, _ -> x * x }; val y = sum { _, y -> y }
        val a = x2 - x * x / n; val b = sum { x, y -> x * y } - x * y / n; val c = sum { x, _ -> x * x * x } - x * x2 / n
        val d = sum { x, y -> x * x * y } - x2 * y / n; val e = sum { x, _ -> x * x * x * x } - x2 * x2 / n
        if (known.size < 3) 0.0 else abs((b * e - d * c) / (a * e - c * c))
    }
    /** A little way into the other half. A finger stays with the window it went down in, and presses nothing from there. */
    fun out(x: Int, y: Int) = x to if (y < 1160) 1243 else 1097
    /** A touch whose answer comes after so many milliseconds. */
    fun later(ms: Long, make: (() -> Unit) -> Finger): Finger {
        lateinit var finger: Finger
        finger = make { after(ms) { fingers.answer(finger, now) } }
        return finger
    }
    fun touch(finger: Finger) = touches.single { it.finger === finger }
    /** Every finger moves the focus to its half within a tenth of a second, unless it is parked. An app forgets what is done in it
     * when it goes at the wrong time. */
    fun checkFocus(why: String = "") {
        for (one in touches) if (one.finger.binds > 0 && !one.finger.taken) {
            val moved = one.points.indexOfFirst { abs(it.first - one.finger.startX) > 24 || abs(it.second - one.finger.startY) > 24 }
            // The time counts from the first of two quick ones.
            val from = touches.first { it.finger === one.finger }.at
            val until = if (one.finger.binds == Fingers.HELD || one.finger.twice) one.up else if (moved >= 0) one.times[moved] else from + one.finger.binds
            for (other in touches) if (other.finger.half != one.finger.half)
                assertTrue("$why: ${other.at} beside ${one.at}..$until", (maxOf(other.at, one.at)..minOf(other.at + 99, until - 1)).all { at -> parked.any { at >= it[0] && at < it[1] } })
            // The one that loses it to the park hears of that a little later.
            for ((at) in parked) assertFalse("$why: the focus was parked at $at beside ${one.at}..$until", at < until && one.at < at + 32)
            if (!one.finger.glides) assertTrue("$why: nobody has the focus at ${one.at}", parked.none { one.at >= it[0] && one.at < it[1] })
        }
    }
    /** What was called off has pressed nothing and thrown nothing. */
    fun checkCalledOff(why: String = "") {
        // The first press of a double tap has been done by then, and nothing takes that back.
        for (touch in touches) if (replies[touch.finger] == Reply.STALE && !touch.cancelled && !touch.finger.twice) {
            val (x, y) = touch.points.last()
            if (touch.finger.harm == 0) {
                assertTrue("$why: a list stays where it is", touch.times.indices.none { touch.times[it] > touch.up - 40 && touch.points[it] != x to y })
                assertTrue("$why: that is no press of any button", abs(y - touch.finger.startY) > 200)
            } else assertTrue("$why: it lifts outside of its window", (y < 1160) != (touch.finger.startY < 1160))
        }
    }
    /** When it was somewhere else than before. */
    fun moved(finger: Finger) = touch(finger).let { t -> t.points.indices.drop(1).filter { t.points[it] != t.points[it - 1] }.map { t.times[it] } }
    companion object { const val DOWN = 0; const val MOVE = 1; const val UP = 2; const val STEP = 8L; const val LAST = 10 }
}
private const val STEP = Phone.STEP

class FingersTest {
    @Test fun bothHalvesScrollAtTheSameTime() {
        val phone = Phone()
        val above = phone.swipe(0, 1000); val below = phone.swipe(1, 2200)
        phone.run(900)
        assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[above], phone.replies[below]))
        val (a, b) = phone.touch(above) to phone.touch(below)
        assertEquals(700 to 200, a.points.last())
        assertEquals(700 to 1400, b.points.last())
        assertTrue("${a.ms} ${b.ms}", a.ms in 380..430 && b.ms in 380..430)
        assertTrue("the second one does not wait", b.at - a.at < 40)
        // Neither stands still while the other one moves.
        assertTrue(a.points.zipWithNext().all { (p, q) -> q.second < p.second || p == a.points.first() || q == a.points.last() })
    }

    @Test fun aScrollLeavesTheContentWhereItIs() {
        for (way in listOf(-25, -30, -64, 124, 324, -900)) for (later in listOf(-1, 0, 1, 7, 20, 53, 70, 85, 100, 113)) {
            val phone = Phone()
            val one = phone.scroll(1, if (way < 0) 2200 else 1300, way)
            if (later >= 0) phone.run(later.toLong())
            val all = listOfNotNull(one, if (later < 0) null else phone.scroll(0, if (way < 0) 1000 else 100, way))
            phone.run(600)
            for (it in all) {
                val touch = phone.touch(it)
                val why = "$way, $later ms later: ${touch.times.map { t -> t - touch.at }.zip(touch.points.map { p -> p.second - it.startY })}"
                assertEquals(why, Reply.DONE, phone.replies[it])
                assertEquals(why, 700 to it.startY + way, touch.points.last())
                assertTrue(why, touch.times[1] - touch.at <= 2 && touch.times.indices.all { i -> i == 0 || touch.times[i] > touch.at + STEP || abs(touch.points[i].second - it.startY) == 25 })
                // Below that nothing is thrown, on a screen with 450 pixels an inch.
                assertTrue("${phone.speed(it)} $why", phone.speed(it) < 140)
                assertTrue(why, touch.ms in 115..124)
                // Its app does not hear that it lies still at the end.
                assertEquals(why, touch.times[touch.times.size - 2], touch.heard.last().first)
                // And it goes on when the other one has left.
                assertTrue(why, touch.times.zipWithNext().all { (a, b) -> b - a <= 17 })
            }
        }
    }

    @Test fun aTapDoesNotHoldBackAScrollThatIsAboutToEnd() {
        val phone = Phone()
        val scroll = phone.scroll(0, 1000)
        phone.run(60)
        val tap = phone.tap(1, 1700)
        phone.run(400)
        assertEquals(116, phone.touch(scroll).ms)
        assertTrue("${phone.touch(tap).at - phone.touch(scroll).up}", phone.touch(tap).at - phone.touch(scroll).up in 1..6)
        assertEquals(45, phone.touch(tap).ms)
    }

    /** How long a scroll takes on this phone when nothing holds it up. */
    private val scrolls = 116L

    @Test fun aScrollThatWasHeldUpIsWhereItShouldBeAfterwards() {
        for (late in listOf(9L, 20L, 35L, 60L)) for (at in 15L..125L step 5) for (two in listOf(false, true)) {
            val phone = Phone()
            val all = listOfNotNull(phone.scroll(0, 1000), if (two) phone.scroll(1, 2200) else null)
            phone.run(at)
            phone.asleep = phone.now + late
            phone.run(600)
            for (one in all) {
                val touch = phone.touch(one)
                val why = "asleep from $at for $late, $two: ${touch.ms} ms, ${phone.speed(one)}, ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}"
                assertEquals(why, Reply.DONE, phone.replies[one])
                assertEquals(why, one.startY - 800, touch.points.last().second)
                // It is not known better than by some milliseconds. That moves a list by next to nothing.
                assertTrue(why, phone.speed(one) < 350)
                // What it has lost is made up for. When there is no time left for that it has to lie still for a moment, and also when an app
                // has forgotten how it came.
                assertTrue(why, touch.ms <= if (late < 40 && at + late < scrolls - 20) scrolls + 10 else maxOf(scrolls, at + late) + 130)
            }
        }
    }

    @Test fun whatAndroidDoesLaterThanPlannedIsNoReasonToHurry() {
        // It is late from the start. Then it has everything it needs, and nobody is where they should not be.
        for (hangs in listOf(10L, 30L, 60L, 90L)) {
            val phone = Phone()
            phone.hangs = phone.now + hangs
            val one = phone.scroll(0, 1000)
            phone.run(700)
            assertEquals(Reply.DONE, phone.replies[one])
            assertTrue("$hangs: ${phone.speed(one)} ${phone.touch(one).heard}", phone.speed(one) < 140)
        }
    }

    @Test fun whenNobodyKnowsWhatAndroidHasDoneAScrollLiesStillFirst() {
        // A call takes long, and Android can have had it from its start or only at its end.
        for (at in listOf(20L, 40L, 60L, 80L, 100L)) for (sooner in listOf(0L, 15L, 30L)) {
            val phone = Phone()
            val one = phone.scroll(0, 1000)
            phone.run(at)
            phone.calls = 30; phone.sooner = sooner
            phone.run(1)
            while (phone.now >= phone.asleep) phone.run(1)
            phone.calls = 0; phone.sooner = 0
            phone.run(600)
            val touch = phone.touch(one)
            assertEquals(Reply.DONE, phone.replies[one])
            assertTrue("$at $sooner: ${phone.speed(one)} ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}", phone.speed(one) < 140)
        }
    }

    @Test fun aReportThatWaitedForTheMainThreadDoesNotMakeAndroidLate() {
        // Android 13 does not say when it sent one. It has had nothing to do for longer than anybody knows then.
        for (busy in listOf(12L, 25L, 40L)) for (at in 20L..100L step 5) for (late in listOf(12L, 25L)) {
            val phone = Phone(exact = false)
            val one = phone.scroll(0, 1000)
            phone.run(at)
            phone.busy = busy
            phone.run(10)
            phone.busy = 0
            phone.run(25)
            phone.asleep = phone.now + late
            phone.run(700)
            val touch = phone.touch(one)
            assertEquals(Reply.DONE, phone.replies[one])
            assertTrue("$busy $at $late: ${phone.speed(one)} ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}", phone.speed(one) < 350)
        }
    }

    @Test fun whatAndroidTellsLateItMayHaveDoneInTime() {
        // It writes the times on everything when it takes that in. Then it hangs, and so do the fingers, for a little longer.
        for (at in 20L..100L step 5) for (hangs in listOf(12L, 20L, 30L)) for (more in listOf(1L, 8L, 16L)) {
            val phone = Phone()
            val one = phone.scroll(0, 1000)
            phone.run(at)
            phone.hangs = phone.now + hangs
            phone.asleep = phone.now + hangs + more
            phone.run(700)
            val touch = phone.touch(one)
            assertEquals(Reply.DONE, phone.replies[one])
            assertTrue("$at $hangs $more: ${phone.speed(one)} ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}", phone.speed(one) < 350)
        }
    }

    @Test fun noRestIsShorterForAnAppBecauseAndroidIsLate() {
        // All of it comes at once afterwards, and an app only knows the times that Android wrote on it.
        for (at in listOf(30L, 60L, 90L)) for (hangs in listOf(60L, 200L, 500L)) {
            val phone = Phone()
            val one = phone.scroll(0, 1000); val other = phone.scroll(1, 2200)
            phone.run(at)
            phone.asleep = phone.now + 40
            phone.run(42)
            phone.hangs = phone.now + hangs
            phone.asleep = phone.now + 120
            phone.run(1_500)
            for (it in listOf(one, other)) {
                val touch = phone.touch(it)
                assertEquals(Reply.DONE, phone.replies[it])
                assertTrue("$at $hangs: ${phone.speed(it)} ${touch.heard.map { h -> h.first - touch.at to h.second.second - it.startY }}", phone.speed(it) < 350)
            }
        }
    }

    @Test fun aCallThatWasSlowIsMadeUpFor() {
        // They are sent 8 ms ahead. So Android gets the next piece when the last one has been over for a moment.
        for (calls in 9L..10L) for (at in 25L..85L step 6) {
            val phone = Phone()
            val one = phone.scroll(0, 1000)
            phone.run(at)
            phone.calls = calls
            // Until one has been made.
            repeat(60) { if (phone.now >= phone.asleep) phone.run(1) }
            phone.calls = 0
            phone.run(600)
            val touch = phone.touch(one)
            val why = "$calls at $at: ${touch.ms} ms, ${phone.speed(one)}, ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}"
            assertEquals(why, Reply.DONE, phone.replies[one])
            // Near its end it waits a moment for the report of that.
            assertTrue(why, touch.ms <= scrolls + if (at < 70) 1 else 8)
            assertTrue(why, phone.speed(one) < 350)
        }
    }

    @Test fun androidMayHaveHadNothingToDoForLongerThanItSeems() {
        // The fingers are late, and then Android does not get round to them either. Its report tells.
        for (at in 20L..105L step 5) for (more in listOf(7L, 12L, 18L)) for (slow in listOf(false, true)) {
            val phone = Phone()
            val one = phone.scroll(0, 1000)
            phone.run(at)
            if (!slow) { phone.asleep = phone.now + 18; phone.run(17); phone.hangs = phone.now + 1 + more }
            else {
                // A phone that is busy does both: the call takes long, and Android gets stuck when it has done what it had.
                phone.calls = 10
                repeat(60) { if (phone.now >= phone.asleep) { phone.stuck = phone.through + 1; phone.hangs = phone.stuck + more; phone.run(1) } }
                phone.calls = 0
            }
            phone.run(700)
            val touch = phone.touch(one)
            assertEquals(Reply.DONE, phone.replies[one])
            assertTrue("$at for $more, $slow: ${phone.speed(one)} ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}", phone.speed(one) < 350)
        }
    }

    @Test fun aScrollThrowsNothingWhateverHoldsItUp() {
        // Android hangs, the thread that moves the fingers sleeps, a call takes long, reports wait, and some are called off. Two apps work at once.
        val speeds = ArrayList<Pair<Double, String>>()
        for (seed in 1..1_500) {
            val chance = Random(seed)
            val phone = Phone(exact = chance.nextInt(4) > 0)
            val scrolls = ArrayList<Finger>()
            fun work(half: Int, left: Int) {
                if (left == 0) return
                val one = if (chance.nextInt(5) == 0) phone.tap(half, if (half == 0) 900 else 1700)
                    else phone.scroll(half, if (half == 0) 1000 else 2200).also { scrolls += it }
                fun wait() { phone.after(4) { if (one !in phone.replies) wait() else phone.after(chance.nextLong(60)) { work(half, left - 1) } } }
                wait()
            }
            for (half in 0..1) phone.after(chance.nextLong(80)) { work(half, 3) }
            repeat(12) {
                phone.run(chance.nextLong(70))
                when (chance.nextInt(8)) {
                    0, 1 -> phone.asleep = phone.now + chance.nextLong(50)
                    2 -> phone.hangs = phone.now + chance.nextLong(60)
                    3 -> { phone.hangs = phone.now + chance.nextLong(60); phone.asleep = phone.now + chance.nextLong(70) }
                    4 -> phone.busy = chance.nextLong(30)
                    5 -> { phone.calls = chance.nextLong(14); phone.sooner = if (phone.calls > 0) chance.nextLong(phone.calls) else 0 }
                    6 -> if (chance.nextInt(3) == 0) scrolls.lastOrNull { it !in phone.replies }?.let { phone.fingers.take(it) }
                }
                if (chance.nextInt(3) == 0) { phone.busy = 0; phone.calls = 0; phone.sooner = 0 }
            }
            phone.busy = 0; phone.calls = 0; phone.sooner = 0
            phone.run(3_000)
            assertTrue("$seed", phone.fingers.idle)
            for (one in scrolls) phone.touches.firstOrNull { it.finger === one && !it.cancelled }?.let { touch ->
                speeds += phone.speed(one) to "$seed: ${phone.replies[one]} ${touch.heard.map { it.first - touch.at to it.second.second - one.startY }}"
            }
        }
        // Two things at once can move a list a little further. It never flies away.
        speeds.sortByDescending { it.first }
        assertTrue("${speeds.size}", speeds.size > 6_000)
        assertTrue("${speeds[0]}", speeds[0].first < 1_000)
        assertTrue("${speeds.take(12)}", speeds[speeds.size / 500].first < 350)
    }

    /** Two that scroll, and what each of them would throw. */
    private fun two(later: Long, what: (Phone) -> Unit) {
        val phone = Phone()
        val one = phone.scroll(0, 1000)
        phone.run(later)
        val other = phone.scroll(1, 2200)
        what(phone)
        phone.run(1_500)
        for (it in listOf(one, other)) {
            assertEquals(Reply.DONE, phone.replies[it])
            assertTrue("${phone.speed(it)} ${phone.touch(it).heard.map { h -> h.first - phone.touch(it).at to h.second.second - it.startY }}", phone.speed(it) < 350)
        }
    }

    @Test fun aRestIsNoShorterWhenAndroidIsStuckMeanwhile() {
        // It has to lie still, and for all of that Android does nothing. Then the lift follows at once on what came before.
        for (later in 8L..20L step 4) for (at in 48L..58L step 5) for (hangs in listOf(100L, 130L)) two(later) { phone ->
            phone.run(95 - later)
            phone.asleep = phone.now + 19
            phone.run(at)
            phone.hangs = phone.now + hangs
        }
    }

    @Test fun oneThatHoldsStillForAnotherIsHeldUpToo() {
        // Nobody moves while one lifts. When that comes late, everybody goes on later.
        for (later in 62L..82L step 2) for (at in 20L..44L step 2) two(later) { phone ->
            phone.run(at)
            phone.calls = 11
            repeat(60) { if (phone.now >= phone.asleep) phone.run(1) }
            phone.calls = 0
        }
    }

    @Test fun somebodyMayComeWhenAScrollHasJustBeenHeldUp() {
        // It has to go a long way at once then, and does so alone where it can.
        for (keeps in listOf(true, false)) for (late in 9L..40L step 3) for (at in 20L..70L step 5) for (kind in 0..2) {
            val phone = Phone(keeps = keeps)
            val one = phone.scroll(0, 1000)
            phone.run(at)
            phone.asleep = phone.now + late
            phone.run(late / 2)
            val other = if (kind == 0) phone.tap(1, 1700) else if (kind == 1) phone.tap(1, 1700, twice = true) else phone.scroll(1, 2200)
            phone.run(1_000)
            assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[one], phone.replies[other]))
            assertTrue("$keeps $late $at $kind: ${phone.speed(one)}", phone.speed(one) < 350)
        }
    }

    @Test fun aScrollThatBeganWithAFlingIsNotHeldUpUnseen() {
        // Android gets all of a fling in one piece, and so a good part of the way of whoever comes down with it.
        for (later in 0L..60L step 3) for (at in 0L..60L step 3) {
            val phone = Phone()
            val one = phone.scroll(0, 1000)
            phone.run(later)
            val fling = phone.add(1, 700, 2200, Leg(700, 1400, 70), whole = true, out = phone.out(700, 2200))
            phone.run(at)
            phone.asleep = phone.now + 40
            phone.run(1_500)
            assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[one], phone.replies[fling]))
            assertTrue("$later $at: ${phone.speed(one)} ${phone.touch(one).heard.map { it.first - phone.touch(one).at to it.second.second - one.startY }}", phone.speed(one) < 350)
        }
    }

    @Test fun nobodyComesWhileAScrollHasToLieStill() {
        // Another finger would let its app hear of that, and it would take longer.
        for (later in listOf(-20L, 1L, 10L, 30L, 45L)) {
            val phone = Phone()
            val scroll = phone.scroll(0, 1000)
            phone.run(60)
            phone.asleep = phone.now + 70
            phone.run(70 + later)
            val tap = phone.tap(1, 1700)
            phone.run(500)
            val (a, b) = phone.touch(scroll) to phone.touch(tap)
            assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[scroll], phone.replies[tap]))
            assertTrue("$later: ${b.at - a.at}, it lifts after ${a.ms}", b.at > a.up)
            assertTrue("$later: ${a.ms}", a.ms < 60 + 70 + 60)
            assertTrue("$later: ${phone.speed(scroll)}", phone.speed(scroll) < 140)
        }
    }

    @Test fun oneThatWasSentToItsEndStillMoves() {
        // It is not down any more as far as anybody here knows, and the app of the other one still hears of both.
        for (long in listOf(45L, 70L)) for (later in 60L..120L step 5) for (wait in 0L..20L step 5) {
            val phone = Phone()
            val drag = phone.add(0, 300, 1000, open = true)
            phone.run(60)
            phone.fingers.move(drag, Leg(300, 300, 120), phone.now)
            phone.run(later)
            val fling = phone.add(1, 700, 2200, Leg(700, 1400, long), whole = true, out = phone.out(700, 2200))
            phone.run(120 + wait - later)
            phone.fingers.lift(drag, Fingers.STILL_MS, phone.now)
            phone.run(1_000)
            assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[drag], phone.replies[fling]))
            assertTrue("$long, $later later, lifts after $wait: ${phone.speed(drag)}", phone.speed(drag) < 140)
        }
    }

    @Test fun nothingIsThrownWhileAnotherFingerMoves() {
        // Its app hears of a finger that lies still then, and takes longer to forget how fast it was.
        val phone = Phone()
        val drag = phone.add(0, 300, 1000, open = true)
        phone.run(60)
        val slow = phone.add(1, 700, 2200, Leg(700, 1400, 900), out = phone.out(700, 2200))
        phone.run(30)
        phone.fingers.move(drag, Leg(300, 300, 120), phone.now)
        phone.run(125)
        phone.fingers.lift(drag, Fingers.STILL_MS, phone.now)
        phone.run(1_000)
        assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[drag], phone.replies[slow]))
        assertTrue("${phone.speed(drag)}", phone.speed(drag) < 140)
        assertTrue("${phone.touch(drag).ms}", phone.touch(drag).ms < 60 + 30 + 125 + 145)
    }

    @Test fun aScrollThatCannotLiftThrowsNothing() {
        // The main thread is busy, and nobody knows that the other finger has come.
        for (busy in listOf(10L, 40L, 150L)) for (later in listOf(5L, 30L, 80L)) {
            val phone = Phone()
            val first = phone.scroll(0, 1000)
            phone.run(later)
            phone.busy = busy
            val second = phone.scroll(1, 2200)
            phone.run(300)
            phone.busy = 0
            phone.run(900)
            for (one in listOf(first, second)) {
                assertEquals(Reply.DONE, phone.replies[one])
                assertTrue("$busy $later: ${phone.speed(one)} ${phone.touch(one).times.map { it - phone.touch(one).at }.zip(phone.touch(one).points.map { it.second })}", phone.speed(one) < 140)
            }
        }
    }

    @Test fun aTapInOneHalfIsAsShortAsEverWhileTheOtherHalfScrolls() {
        val phone = Phone()
        val swipe = phone.swipe(0, 1000)
        phone.run(100)
        val taps = List(3) { i -> phone.tap(1, 1500 + 100 * i).also { phone.run(80) } }
        phone.run(400)
        for (tap in taps) { assertEquals(Reply.DONE, phone.replies[tap]); assertEquals(45, phone.touch(tap).ms) }
        assertTrue(phone.touch(taps[0]).up < phone.touch(swipe).up)
        assertEquals(Reply.DONE, phone.replies[swipe])
        assertTrue("${phone.touch(swipe).ms}", phone.touch(swipe).ms < 460)
    }

    @Test fun aDoubleTapKeepsItsTimeBesideAFinger() {
        val phone = Phone()
        phone.press(0, 600)
        phone.run(50)
        val twice = phone.tap(1, 1700, twice = true)
        phone.run(900)
        val (first, second) = phone.touches.filter { it.finger === twice }
        assertEquals(listOf(45L, 80L, 45L), listOf(first.ms, second.at - first.up, second.ms))
    }

    @Test fun twoScrollsGoDownTogether() {
        val phone = Phone()
        val asked = phone.now
        val above = phone.later(4) { ask -> phone.add(0, 700, 1000, Leg(700, 200, 380), ask = ask) }
        val below = phone.later(11) { ask -> phone.add(1, 700, 2200, Leg(700, 1400, 380), ask = ask) }
        phone.run(500)
        assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[above], phone.replies[below]))
        assertTrue("${phone.touch(above).at - asked}", phone.touch(above).at - asked <= 8)
        assertTrue("${phone.touch(below).at - asked}", phone.touch(below).at - asked <= 26)
    }

    @Test fun aPressIsOverBeforeAnybodyTouchesTheOtherHalf() {
        for (first in 0..1) {
            val phone = Phone()
            val asked = phone.now
            fun tap() = phone.later(4) { phone.tap(0, 600, ask = it) }
            var tap = if (first == 0) tap() else null
            val swipe = phone.later(7) { ask -> phone.add(1, 700, 2200, Leg(700, 1400, 380), ask = ask) }
            tap = tap ?: tap()
            phone.run(600)
            phone.checkFocus()
            assertTrue(phone.touch(tap).at - asked <= 10)
            assertTrue("a scroll waits for no longer than that", phone.touch(swipe).at - phone.touch(tap).up <= 5)
        }
    }

    @Test fun aPressBesideAScrollWaitsUntilTheFocusHasSettled() {
        val phone = Phone()
        val swipe = phone.swipe(0, 1000)
        phone.run(10)
        val tap = phone.tap(1, 1700)
        phone.run(600)
        phone.checkFocus()
        assertTrue(phone.touch(tap).at - phone.touch(swipe).at in 100..118)
        assertTrue("and no longer", phone.touch(tap).up < phone.touch(swipe).up)
    }

    @Test fun twoPressesAreNeverTogether() {
        val phone = Phone()
        val asked = phone.now
        val taps = listOf(phone.tap(0, 600), phone.tap(1, 1700), phone.tap(0, 700), phone.tap(1, 1800))
        phone.run(600)
        phone.checkFocus()
        assertTrue(taps.all { phone.replies[it] == Reply.DONE })
        assertTrue("${phone.touches.last().up - asked}", phone.touches.last().up - asked < 400)
    }

    @Test fun aPageScrollsBesideAnAppThatScrolls() {
        val phone = Phone()
        val page = phone.swipe(0, 1000, page = true); val app = phone.swipe(1, 2200)
        phone.run(900)
        phone.checkFocus()
        // The app does not mind. So it goes first, and the page follows while it is still at it.
        assertTrue(phone.touch(page).at - phone.touch(app).at in 100..118)
        assertTrue("${phone.touch(page).ms}", phone.touch(page).ms in 380..400)
    }

    @Test fun twoPagesScrollOneAfterTheOther() {
        val phone = Phone()
        val pages = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
        phone.run(900)
        phone.checkFocus()
        assertTrue(pages.all { phone.replies[it] == Reply.DONE })
        assertTrue(phone.touch(pages[1]).at - phone.touch(pages[0]).up in 0..5)
    }

    @Test fun twoPagesScrollTogetherWhileTheFocusIsParked() {
        val phone = Phone(parks = true)
        val asked = phone.now
        val pages = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
        phone.run(900)
        phone.checkFocus()
        assertTrue(pages.all { phone.replies[it] == Reply.DONE })
        val (first, second) = pages.map(phone::touch)
        assertTrue("both wait until the apps know: ${first.at - asked}", first.at - asked in 52..56)
        assertTrue("the second one does not wait: ${second.at - first.at}", second.at - first.at < 40)
        assertTrue("${first.ms} ${second.ms}", first.ms in 380..430 && second.ms in 380..430)
        // Whoever lifts last does not hold it up.
        val (from, until) = phone.parked.single().let { it[0] to it[1] }
        assertTrue("$from $until", from < first.at && until - maxOf(first.at, second.at) in 170..180)
    }

    @Test fun manyScrollsNeedOneParkingOnly() {
        val phone = Phone(parks = true)
        val asked = phone.now
        val pages = List(6) { phone.swipe(it % 2, if (it % 2 == 0) 1000 else 2200, page = true) }
        phone.run(2_500)
        phone.checkFocus()
        assertTrue(pages.all { phone.replies[it] == Reply.DONE })
        assertEquals(1, phone.parked.size)
        assertTrue("${phone.touches.last().up - asked}", phone.touches.last().up - asked < 1_400)
    }

    @Test fun aScrollThatIsExpectedHasTheFocusParkedForIt() {
        val phone = Phone(parks = true)
        val first = phone.swipe(0, 1000, page = true)
        phone.fingers.expect(1, 1)
        phone.run(90)
        // It has turned out by now where the other one goes down.
        val second = phone.swipe(1, 2200, page = true)
        phone.fingers.expect(1, -1)
        phone.run(900)
        phone.checkFocus()
        assertTrue(phone.replies[first] == Reply.DONE && phone.replies[second] == Reply.DONE)
        assertTrue("it finds the first one at work", phone.touch(second).at < phone.touch(first).at + 60)
    }

    @Test fun oneThatNeverComesHoldsUpNobody() {
        val phone = Phone(parks = true)
        val asked = phone.now
        val page = phone.swipe(0, 1000, page = true)
        phone.fingers.expect(1, 1)
        phone.run(40)
        phone.fingers.expect(1, -1)
        phone.run(600)
        phone.checkFocus()
        assertEquals(Reply.DONE, phone.replies[page])
        assertTrue("${phone.touch(page).at - asked}", phone.touch(page).at - asked <= 75)
        assertTrue("the focus is back", phone.parked.single()[1] < phone.touch(page).at + 200)
    }

    @Test fun aPressWaitsUntilTheFocusIsBack() {
        val phone = Phone(parks = true)
        val pages = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
        val tap = phone.tap(0, 600)
        phone.run(1_200)
        phone.checkFocus()
        assertTrue((pages + tap).all { phone.replies[it] == Reply.DONE })
        val back = phone.parked.single()[1]
        assertTrue("${phone.touch(tap).at} after $back", phone.touch(tap).at >= back)
        // Here the scroll before it is what it waits for.
        assertTrue("${phone.touch(tap).at - phone.touch(pages[0]).up}", phone.touch(tap).at - phone.touch(pages[0]).up < 60)
    }

    @Test fun aPressNeverComesWhileNobodyHasTheFocus() {
        val phone = Phone(parks = true)
        val short = phone.page(0, 1000, 150)
        phone.fingers.expect(1, 1)
        phone.run(110)
        val late = phone.swipe(1, 2200, page = true)
        phone.fingers.expect(1, -1)
        // Its half is free long before the other one can do without the park.
        val tap = phone.tap(0, 600)
        phone.run(1_200)
        phone.checkFocus()
        assertTrue(listOf(short, late, tap).all { phone.replies[it] == Reply.DONE })
        assertTrue(phone.parked.single()[1] > phone.touch(short).up + 20)
    }

    @Test fun whoComesWhileTheFocusGoesBackWaitsForWhoeverNeedsIt() {
        val phone = Phone(parks = true)
        phone.parking = 50
        val long = phone.page(0, 1000, 900)
        phone.page(1, 2200, 150)
        while (phone.leaves.isEmpty()) phone.run(1)
        // The focus is on its way back.
        phone.run(4)
        val next = phone.swipe(1, 2200, page = true)
        phone.run(2_000)
        phone.checkFocus()
        assertTrue(phone.replies.values.all { it == Reply.DONE })
        assertTrue(phone.touch(next).at >= phone.touch(long).up)
    }

    @Test fun oneThatIsCalledOffOnTheWayIsNoFailure() {
        val phone = Phone(parks = true)
        phone.parking = null
        repeat(4) {
            val pages = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
            phone.run(20)
            pages.forEach(phone.fingers::take)
            phone.run(300)
        }
        assertEquals(4, phone.takes.size)
        phone.parking = 20
        val pages = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
        phone.run(900)
        phone.checkFocus()
        assertTrue(pages.all { phone.replies[it] == Reply.DONE } && phone.parked.size == 1)
    }

    @Test fun oldNewsOfTheParkDoNotCount() {
        val phone = Phone(parks = true)
        phone.swipe(0, 1000, page = true); phone.swipe(1, 2200, page = true)
        phone.run(5)
        phone.fingers.parked(false, phone.now)
        phone.run(900)
        phone.checkFocus()
        assertEquals(1, phone.takes.size)
    }

    @Test fun aPressIsNotLostToAFocusThatHasOnlyJustGone() {
        // The park gets the focus although nobody wants it there any more, and gives it back at once.
        for (early in listOf(5L, 15L, 25L)) {
            val phone = Phone(parks = true)
            val pages = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
            phone.run(early)
            pages.forEach(phone.fingers::take)
            val tap = phone.tap(0, 600)
            phone.run(400)
            phone.checkFocus("$early")
            assertEquals(Reply.DONE, phone.replies[tap])
            assertTrue("${phone.touch(tap).at - phone.parked.single()[1]}", phone.touch(tap).at - phone.parked.single()[1] <= 34)
        }
    }

    @Test fun nobodyLosesTheFocusToThePark() {
        val phone = Phone(parks = true)
        val tap = phone.tap(0, 600, page = true)
        phone.run(20)
        val below = phone.swipe(1, 2200, page = true)
        phone.fingers.expect(0, 1)
        phone.run(350)
        val above = phone.swipe(0, 1000, page = true)
        phone.fingers.expect(0, -1)
        phone.run(1_200)
        phone.checkFocus()
        assertTrue(listOf(tap, below, above).all { phone.replies[it] == Reply.DONE })
        // The page still waits for a second press. Then both go together.
        assertTrue("${phone.takes}", phone.takes.single() - phone.touch(tap).at in Fingers.PAGE_MS..Fingers.PAGE_MS + 5)
        assertTrue(abs(phone.touch(below).at - phone.touch(above).at) < 40)
    }

    @Test fun aParkThatNeverGetsTheFocusIsAskedLessAndLess() {
        val phone = Phone(parks = true)
        phone.parking = null
        val pages = List(70) { phone.swipe(it % 2, if (it % 2 == 0) 1000 else 2200, page = true) }
        phone.run(40_000)
        phone.checkFocus()
        assertTrue(pages.all { phone.replies[it] == Reply.DONE })
        assertEquals("${phone.takes}", 4, phone.takes.size)
        assertTrue("${phone.takes}", phone.takes.zipWithNext { a, b -> b - a }.zipWithNext().all { (a, b) -> b >= 1.8 * a })
        // In between nobody waits for it.
        val last = phone.touches.takeLast(4)
        assertTrue(last.zipWithNext().all { (a, b) -> b.at - a.up <= 5 })
    }

    @Test fun theParkIsGivenUpWhenSomethingComesUp() {
        // It may need the focus, and Android says nothing of that while the park has it.
        val phone = Phone(parks = true)
        val pages = List(40) { phone.swipe(it % 2, if (it % 2 == 0) 1000 else 2200, page = true) }
        phone.run(1_500)
        assertEquals(Long.MAX_VALUE, phone.parked.single()[1])
        phone.open = false
        phone.fingers.release()
        val since = phone.now
        phone.run(1_000)
        assertTrue("${phone.parked.map { it.toList() }}", phone.parked.single()[1] <= since + 50)
        phone.open = true
        phone.run(20_000)
        assertTrue(phone.parked.size > 1)
        assertTrue(pages.all { phone.replies[it] == Reply.DONE })
        assertTrue(phone.fingers.idle)
    }

    @Test fun twoPagesScrollTogetherWithTheStrokesOfTheApp() {
        for (frame in listOf(17L, 9L, 7L)) {
            val phone = Phone(parks = true)
            for (half in 0..1) phone.fingers.expect(half, 1)
            for ((half, y) in listOf(0 to 1000, 1 to 2200))
                phone.add(half, 700, y, *WheelPath.legs(700, y, 0f, -800f, 24f, frame).toTypedArray(), binds = Fingers.HELD, out = phone.out(700, y))
            phone.run(1_500)
            assertEquals("a frame of $frame ms", 1, phone.parked.size)
        }
    }

    @Test fun nothingIsParkedWhereThatIsNotWanted() {
        val alone = Phone(parks = true)
        alone.swipe(0, 1000, page = true)
        // One in the other half does not mind.
        val apps = Phone(parks = true)
        apps.swipe(0, 1000); apps.swipe(1, 2200)
        // And one that does can join it.
        val mixed = Phone(parks = true)
        mixed.swipe(0, 1000); mixed.swipe(1, 2200, page = true)
        val typing = Phone(parks = true).apply { open = false }
        typing.swipe(0, 1000, page = true); typing.swipe(1, 2200, page = true)
        val press = Phone(parks = true)
        press.tap(0, 600, page = true); press.tap(1, 1700, page = true)
        for (phone in listOf(alone, apps, mixed, typing, press)) {
            phone.run(1_500)
            phone.checkFocus()
            assertTrue(phone.replies.values.all { it == Reply.DONE } && phone.fingers.idle)
            assertEquals(emptyList<Long>(), phone.takes)
        }
    }

    @Test fun theUserHasTheFocusBackAtOnce() {
        val phone = Phone(parks = true)
        phone.swipe(0, 1000, page = true); phone.swipe(1, 2200, page = true)
        phone.fingers.expect(0, 1)
        phone.fingers.expect(1, 1)
        phone.run(120)
        assertEquals(1, phone.parked.size)
        phone.fingers.takeAll()
        phone.run(23)
        assertTrue("whoever was expected does not count any more", phone.parked.single()[1] < Long.MAX_VALUE)
        // Nobody has to say that again. If somebody does, it does not count for the next one.
        phone.fingers.expect(1, -1)
        phone.fingers.expect(1, 1)
        val page = phone.swipe(0, 1000, page = true)
        phone.run(1_200)
        phone.checkFocus()
        assertEquals(Reply.DONE, phone.replies[page])
        assertEquals(2, phone.parked.size)
    }

    @Test fun nobodyIsPassedTwice() {
        val phone = Phone()
        phone.tap(1, 1700)
        phone.run(5)
        // Whoever is shorter goes first, but not every time.
        val page = phone.swipe(0, 1000, page = true)
        val taps = List(6) { phone.tap(1, 1800) }
        phone.run(1_500)
        phone.checkFocus()
        assertEquals(1, taps.count { phone.touch(it).at < phone.touch(page).at })
        assertTrue(taps.all { phone.replies[it] == Reply.DONE })
    }

    @Test fun whatIsUnderAPressCanTurnOutLater() {
        val waits = listOf(false, true).map { app ->
            val phone = Phone()
            val tap = phone.tap(0, 600, page = true)
            phone.run(20)
            if (app) phone.fingers.know(tap, Fingers.HELD)
            val swipe = phone.swipe(1, 2200)
            phone.run(800)
            assertEquals(Reply.DONE, phone.replies[swipe])
            phone.touch(swipe).at - phone.touch(tap).at
        }
        assertTrue("a page may still wait for a second press: $waits", waits[0] in Fingers.PAGE_MS..Fingers.PAGE_MS + 5)
        assertTrue("an app does not: $waits", waits[1] in 45..52)
    }

    @Test fun theFocusGoesElsewhereOnlyWhenNobodyNeedsIt() {
        val phone = Phone()
        val scrolls = ArrayList<Finger>()
        fun next() { if (scrolls.size < 4) scrolls += phone.swipe(0, 1000, page = true) }
        repeat(4) { next() }
        phone.run(100)
        // Something in the other half is asked to do what a finger would, for example. Whoever does that is told when, and
        // says when it has been done.
        var at = 0L
        lateinit var turn: Finger
        turn = Finger(1, 0, 0, emptyList(), 0, over = { assertEquals(Reply.DONE, it); at = phone.now; phone.after(30) { phone.fingers.turned(turn, phone.now) } })
        phone.fingers.add(turn)
        phone.run(2_500)
        val (first, second) = phone.touches
        assertTrue("$at", at >= first.up)
        assertTrue("the next one waits for the focus", second.at - at in 130..136)
        assertTrue(scrolls.all { phone.replies[it] == Reply.DONE })
    }

    /** Android puts fingers up on one of its threads and moves the focus on another one. When the first is late, only its report tells. */
    @Test fun theFocusGoesElsewhereOnlyWhenTheFingerIsReallyUp() {
        for (page in listOf(false, true)) for (late in listOf(0L, 40L, 80L, 200L)) {
            val phone = Phone()
            val press = if (page) phone.swipe(0, 1000, page = true) else phone.tap(0, 600)
            phone.run(20)
            // It hangs when the finger should lift.
            phone.after((if (page) 380L else 45L) - 30) { phone.hangs = phone.now + 10 + late }
            var at = 0L
            lateinit var turn: Finger
            turn = Finger(1, 0, 0, emptyList(), 0, over = { at = phone.now; phone.fingers.turned(turn, phone.now) })
            phone.fingers.add(turn)
            phone.run(1_500)
            assertEquals(Reply.DONE, phone.replies[press])
            assertTrue("page $page, $late ms late: the focus went at $at, the finger at ${phone.touch(press).up}", at >= phone.touch(press).up)
            assertTrue("and not much later: ${at - phone.touch(press).up}", at - phone.touch(press).up <= 5)
        }
    }

    @Test fun theFocusIsParkedOnlyWhenTheFingerIsReallyUp() {
        for (late in listOf(0L, 40L, 80L, 200L)) {
            val phone = Phone(parks = true)
            val first = phone.swipe(0, 1000, page = true)
            phone.run(350)
            phone.hangs = phone.now + 30 + late
            val next = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
            phone.run(2_500)
            assertTrue((next + first).all { phone.replies[it] == Reply.DONE })
            assertTrue("$late ms late: the park was asked at ${phone.takes}, the finger was up at ${phone.touch(first).up}", phone.takes.all { it >= phone.touch(first).up })
        }
    }

    @Test fun aSlowMomentDoesNotEndTheParkingForGood() {
        val phone = Phone(parks = true)
        phone.parking = 200
        fun pair() = listOf(phone.swipe(0, 1000, page = true), phone.swipe(1, 2200, page = true))
        repeat(4) { pair() }
        phone.run(8_000)
        assertTrue(phone.replies.values.all { it == Reply.DONE })
        // From now on it is as quick as ever.
        phone.parking = 20
        phone.run(20_000)
        val pages = pair()
        phone.run(1_500)
        assertTrue(pages.all { phone.replies[it] == Reply.DONE })
        assertTrue("they scroll together again", abs(phone.touch(pages[1]).at - phone.touch(pages[0]).at) < 40)
    }

    @Test fun whatIsLateIsLateOnlyOnce() {
        for (late in listOf(0L, 40L, 80L, 160L)) {
            val phone = Phone()
            // Its first movement is late, and everything after it by as much.
            phone.hangs = phone.now + late
            val press = phone.press(0, 600)
            val next = phone.tap(0, 700)
            phone.run(2_500)
            assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(press, next).map { phone.replies[it] })
            assertTrue("$late ms late: the press took ${phone.touch(press).ms}", phone.touch(press).ms <= 600 + 24)
        }
    }

    /** What was late comes all at once then, and only the slice before it tells how late that was. */
    @Test fun aPressThatComesDownLateHoldsUpTheOtherHalfFromThenOn() {
        for (late in listOf(0L, 30L, 60L, 120L)) {
            fun go(hang: Long?): Pair<Phone, List<Finger>> {
                val phone = Phone()
                phone.swipe(1, 2200)
                phone.run(320)
                val taps = listOf(phone.tap(0, 600), phone.tap(1, 1700))
                if (hang != null) phone.after(hang - phone.now - 6) { phone.hangs = hang + late }
                phone.run(900)
                return phone to taps
            }
            val down = go(null).let { (phone, taps) -> phone.touch(taps[0]).at }
            val (phone, taps) = go(down)
            assertTrue(taps.all { phone.replies[it] == Reply.DONE })
            phone.checkFocus("$late ms late")
        }
    }

    @Test fun whoGivesUpTheFocusHoldsUpNobody() {
        for (early in listOf(true, false)) {
            val phone = Phone()
            phone.swipe(0, 1000, page = true)
            phone.run(50)
            var told: Reply? = null
            val turn = Finger(1, 0, 0, emptyList(), 0, over = { told = it })
            phone.fingers.add(turn)
            if (!early) phone.run(600)
            phone.fingers.turned(turn, phone.now)
            assertEquals(if (early) Reply.STALE else Reply.DONE, told)
            val next = phone.tap(0, 600)
            phone.run(900)
            assertEquals(Reply.DONE, phone.replies[next])
        }
    }

    @Test fun aLastLookCanStillStopATouch() {
        val phone = Phone()
        val swipe = phone.swipe(0, 1000)
        val looks = ArrayList<Long>()
        val changed = phone.add(1, 500, 1700, Leg(500, 1700, 45), binds = Fingers.HELD, whole = true, still = { looks += phone.now; false })
        val fine = phone.add(1, 500, 1800, Leg(500, 1800, 45), binds = Fingers.HELD, whole = true, still = { looks += phone.now; true })
        phone.run(600)
        assertEquals(listOf(Reply.STALE, Reply.DONE, Reply.DONE), listOf(changed, fine, swipe).map { phone.replies[it] })
        assertTrue(phone.touches.none { it.finger === changed })
        assertTrue("right before it goes down", phone.touch(fine).at - looks.last() in 0..10)
    }

    @Test fun oneThatWasTakenAwayKeepsTheScreenFromNobody() {
        val phone = Phone()
        val tap = phone.tap(-1, 600, keeps = true)
        phone.run(20)
        phone.fingers.take(tap)
        phone.run(100)
        val next = phone.tap(1, 1700)
        phone.run(200)
        assertEquals(Reply.DONE, phone.replies[next])
    }

    @Test fun theUsersFingerIsLeftAlone() {
        for (urgent in listOf(false, true)) for (at in 10L..480L step 5) {
            val phone = Phone(checks = true)
            phone.tap(0, 600)
            phone.run(300)
            phone.swipe(0, 1000)
            var over = false
            phone.after(80) { if (!over) phone.swipe(1, 2200) }
            phone.run(at)
            over = true
            phone.cancel()
            val landed = phone.landed
            phone.run(200)
            assertEquals("$at: a finger of the user may be on its way to Home", landed, phone.landed)
            val tap = if (urgent) phone.tap(0, 600) else null
            phone.run(2_500)
            if (tap == null) assertEquals("$at", landed, phone.landed) else assertEquals("$at: the model's next touch does not wait", Reply.DONE, phone.replies[tap])
            phone.run(5_000)
            assertTrue("$at", phone.fingers.through && phone.counted.isEmpty())
        }
    }

    @Test fun oneThatNeverGetsItsAnswerHardlyHoldsUpTheOther() {
        val phone = Phone()
        val asked = phone.now
        val silent = phone.tap(0, 600, ask = { })
        val tap = phone.tap(1, 1700)
        phone.run(100)
        assertEquals(Reply.DONE, phone.replies[tap])
        assertTrue("${phone.touch(tap).at - asked}", phone.touch(tap).at - asked <= 20)
        assertNull(phone.replies[silent])
    }

    @Test fun aFingerNeverStandsStillForTheOther() {
        for (at in 0L..420L step 3) {
            val phone = Phone()
            val swipe = phone.add(0, 700, 1000, Leg(700, 208, 280), Leg(700, 200, 100))
            phone.run(at)
            val twice = phone.tap(1, 1700, twice = true)
            phone.run(900)
            val touch = phone.touch(swipe)
            assertEquals(listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[swipe], phone.replies[twice]))
            // It can only have to wait at its very end, and then no longer than the other one would have had to.
            val gone = phone.moved(swipe).last() - touch.at
            assertTrue("$at: $gone", gone in 372..384)
            assertTrue("$at: ${touch.ms}", touch.ms < 380 + 95)
        }
    }

    @Test fun aRestIsAsLongAsItShouldBeBesideOthers() {
        for (at in 0L..590L step 7) {
            val phone = Phone()
            val press = phone.press(0, 600)
            phone.run(at)
            phone.tap(1, 1700, twice = true)
            phone.run(1_200)
            assertTrue("$at: ${phone.touch(press).ms}", phone.touch(press).ms in 600..700)
        }
    }

    @Test fun bothHalvesCanGoOnForever() {
        val phone = Phone()
        val random = Random(5)
        val ended = LongArray(2)
        val began = phone.now
        fun next(lane: Int, left: Int) {
            if (left == 0) { ended[lane] = phone.now; return }
            lateinit var finger: Finger
            finger = Finger(lane, 700, 1000 + 1200 * lane, listOf(Leg(700, 208 + 1200 * lane, 280), Leg(700, 200 + 1200 * lane, 100)), 0,
                over = { assertEquals(Reply.DONE, it); phone.after(random.nextLong(5, 25)) { next(lane, left - 1) } })
            phone.fingers.add(finger)
        }
        next(0, 40); next(1, 40)
        phone.run(40 * 480L)
        // 40 scrolls of 380 ms with a pause of 15 ms. Android runs out of numbers for its fingers every now and then.
        for (lane in 0..1) assertTrue("${ended[lane] - began}", ended[lane] - began in 40 * 380L..40 * 440L)
    }

    @Test fun twoNeverHaveTheLastNumber() {
        val phone = Phone()
        val long = phone.add(0, 700, 1000, Leg(700, 200, 4_300))
        val next = phone.swipe(0, 1000)
        val others = List(9) { phone.swipe(1, 2200) }
        // Android has no more numbers after that of this one. Whoever comes beside it would have the same.
        val last = phone.add(1, 700, 2200, Leg(700, 1400, 1_500))
        val after = phone.swipe(1, 2200)
        phone.run(8_000)
        assertTrue((others + long + next + last + after).all { phone.replies[it] == Reply.DONE })
        assertTrue("it has to wait until all are up, and the numbers begin again", phone.touch(next).at > phone.touch(last).up)
        assertTrue(phone.touch(long).up in phone.touch(last).at..phone.touch(last).up)
        assertTrue(phone.touch(after).at - phone.touch(next).at in 0..16)
    }

    @Test fun theFirstOneLeavesOnlyWhenTheNextOneIsThere() {
        for (at in 250L..375L step 3) for (late in listOf(30L, 60L)) {
            val phone = Phone()
            val first = phone.swipe(0, 1000)
            phone.run(at)
            val next = phone.swipe(1, 2200)
            phone.run(4)
            phone.hangs = phone.now + late
            // The phone here says whether Android could be asked for one that has not come yet.
            phone.run(900)
            assertEquals("$at", listOf(Reply.DONE, Reply.DONE), listOf(phone.replies[first], phone.replies[next]))
            assertEquals("$at", 700 to 1400, phone.touch(next).points.last())
        }
    }

    @Test fun aLongPressStaysLongAndEndsOnTime() {
        val phone = Phone()
        val press = phone.press(0, 600)
        repeat(12) { phone.run(20); phone.swipe(1, 2200) }
        phone.run(900)
        assertTrue("${phone.touch(press).ms}", phone.touch(press).ms in 600..660)
    }

    @Test fun oneThatNeedsTheWholeScreenHasItAndIsNotOvertaken() {
        val phone = Phone()
        phone.swipe(0, 1000)
        phone.run(20)
        val whole = phone.tap(-1, 1700)
        val next = phone.tap(1, 1500)
        phone.run(900)
        val touch = phone.touch(whole)
        assertTrue(phone.touches.none { it !== touch && it.at < touch.up && it.up > touch.at })
        assertTrue(phone.touch(next).at > touch.up)
    }

    @Test fun nobodyComesAfterATouchThatKeepsTheScreen() {
        val phone = Phone()
        val tap = phone.tap(-1, 600, keeps = true)
        val next = phone.tap(1, 1700)
        phone.run(500)
        assertEquals(Reply.DONE, phone.replies[tap])
        assertNull(phone.replies[next])
        phone.fingers.take(tap)
        phone.run(100)
        assertEquals(Reply.DONE, phone.replies[next])
    }

    @Test fun aHeldFingerGoesOnWhileTheOtherHalfIsAtWork() {
        val phone = Phone()
        val drag = phone.add(0, 300, 300, binds = 480, open = true)
        phone.run(60)
        var there = false
        phone.fingers.move(drag, Leg(300, 700, 120) { there = it }, phone.now)
        val tap = phone.tap(1, 1700)
        phone.run(220)
        assertTrue(there)
        assertEquals(Reply.DONE, phone.replies[tap])
        assertNull("it stays down", phone.replies[drag])
        phone.fingers.lift(drag, 60, phone.now)
        phone.run(120)
        assertEquals(Reply.DONE, phone.replies[drag])
        assertTrue(300 to 700 in phone.touch(drag).points)
        assertEquals(299 to 700, phone.touch(drag).points.last())
    }

    @Test fun aListIsNotThrownByAFingerThatHasStopped() {
        // Android clears what it knows of the speed when a finger moves for the first time in 40 ms. It hears nothing of one that lies still.
        for (x in listOf(0, 300)) {
            val phone = Phone()
            val drag = phone.add(0, x, 900, open = true)
            phone.run(60)
            phone.fingers.move(drag, Leg(x, 300, 120), phone.now)
            phone.run(130)
            phone.fingers.lift(drag, 50, phone.now)
            phone.run(200)
            assertEquals(Reply.DONE, phone.replies[drag])
            // Android says where a finger is, and then that it lifts.
            val (points, times) = phone.touch(drag).run { points.dropLast(1) to times.dropLast(1) }
            assertEquals(x to 300, points[points.size - 2])
            assertEquals((if (x > 0) x - 1 else 1) to 300, points.last())
            assertTrue("$times", times.last() - times[times.size - 2] >= 50)
        }
        // One that has only pressed lifts where it is.
        val phone = Phone()
        val hold = phone.add(0, 300, 900, open = true)
        phone.run(60)
        phone.fingers.lift(hold, 700, phone.now)
        phone.run(900)
        assertEquals(Reply.DONE, phone.replies[hold])
        assertTrue(phone.touch(hold).points.all { it == 300 to 900 })
    }

    @Test fun oneThatIsLiftedOnItsWayGetsThereFirst() {
        for (rest in listOf(0L, 60L)) {
            val phone = Phone()
            val drag = phone.add(0, 300, 500, open = true)
            phone.run(100)
            phone.fingers.move(drag, Leg(600, 900, 200), phone.now)
            phone.run(80)
            phone.fingers.lift(drag, rest, phone.now)
            phone.run(600)
            assertEquals(Reply.DONE, phone.replies[drag])
            val points = phone.touch(drag).points
            assertTrue("$rest", 600 to 900 in points)
            assertTrue("it never goes back", points.dropLast(2).zipWithNext().all { (a, b) -> b.first >= a.first && b.second >= a.second })
            assertEquals(599 to 900, points.last())
        }
    }

    @Test fun oneThatIsTakenAwayAloneIsCancelled() {
        val phone = Phone(checks = true)
        val swipe = phone.swipe(-1, 1000)
        phone.run(150)
        phone.fingers.take(swipe)
        phone.run(100)
        assertEquals(Reply.STALE, phone.replies[swipe])
        assertTrue(phone.touch(swipe).cancelled)
        assertEquals("that was nobody else", 0, phone.losses)
        assertTrue(phone.counted.isEmpty())
    }

    @Test fun twoThatAreCalledOffPressNothingAndThrowNothing() {
        val phone = Phone(checks = true)
        val swipe = phone.swipe(0, 1000)
        val press = phone.press(1, 1700)
        phone.run(200)
        phone.fingers.take(swipe); phone.fingers.take(press)
        phone.run(900)
        phone.checkCalledOff()
        assertEquals(listOf(Reply.STALE, Reply.STALE), listOf(phone.replies[swipe], phone.replies[press]))
        val (scrolled, pressed) = phone.touch(swipe) to phone.touch(press)
        assertFalse(scrolled.cancelled)
        assertTrue("${phone.speed(swipe)}", phone.speed(swipe) < 140)
        assertTrue("it never goes back", scrolled.points.zipWithNext().all { (a, b) -> b.second <= a.second })
        // Some apps click wherever a finger lifts in a button. When the last one is cancelled, none does.
        assertTrue(pressed.cancelled && pressed.up >= scrolled.up && phone.out(300, 1700) in pressed.points)
        assertTrue(phone.counted.isEmpty())
    }

    @Test fun twoPressesThatAreCalledOffOneAfterTheOtherPressNothing() {
        for (later in 0L..260L step 5) for (order in 0..1) {
            val phone = Phone(checks = true)
            val both = arrayListOf(phone.add(0, 300, 900, Leg(300, 900, 2_000), binds = 480, out = phone.out(300, 900)))
            phone.run(520)
            both += phone.press(1, 1700)
            phone.run(100)
            // The first of these goes out and comes back to be cancelled in the end. That can change on its way.
            phone.fingers.take(both[order])
            phone.run(later)
            phone.fingers.take(both[1 - order])
            phone.run(500)
            assertTrue("$later, $order", both.all { phone.replies[it] == Reply.STALE } && phone.counted.isEmpty())
            phone.checkCalledOff("$later, $order")
            assertEquals("$later, $order", 1, phone.touches.count { it.cancelled })
        }
    }

    @Test fun aScrollThatIsCalledOffIsNoPress() {
        for (at in 1L..120L step 4) {
            val phone = Phone(checks = true)
            val other = phone.swipe(0, 1000)
            phone.run(100)
            val swipe = phone.swipe(1, 2200)
            phone.run(16 + at)
            phone.fingers.take(swipe)
            phone.run(700)
            assertEquals("$at", listOf(Reply.DONE, Reply.STALE), listOf(phone.replies[other], phone.replies[swipe]))
            // It goes on until that is clear, and rests there.
            phone.checkCalledOff("$at")
            assertFalse("$at", phone.touch(swipe).cancelled)
            // As long as the other one moves, its app hears that it lies there, and takes longer to forget how fast it was.
            assertTrue("$at: ${phone.touch(swipe).ms}", phone.touch(swipe).ms < 180 + at)
            assertTrue("$at: ${phone.speed(swipe)}", phone.speed(swipe) < 140)
        }
    }

    @Test fun oneThatIsCalledOffWaitsUntilItIsAlone() {
        val phone = Phone(checks = true)
        val swipe = phone.swipe(0, 1000)
        val press = phone.press(1, 1700)
        phone.run(150)
        phone.fingers.take(press)
        phone.run(600)
        assertEquals(listOf(Reply.DONE, Reply.STALE), listOf(phone.replies[swipe], phone.replies[press]))
        assertTrue("the other one notices nothing", phone.touch(swipe).ms in 380..400)
        assertTrue(phone.touch(press).let { it.cancelled && it.up >= phone.touch(swipe).up && phone.out(300, 1700) in it.points })
    }

    @Test fun besideOneThatIsHeldItLiftsOutside() {
        val phone = Phone(checks = true)
        val held = phone.add(0, 300, 300, binds = 480, open = true)
        phone.run(600)
        val press = phone.press(1, 1700)
        phone.run(100)
        phone.fingers.take(press)
        phone.run(150)
        assertEquals("nobody knows how long that one stays", Reply.STALE, phone.replies[press])
        phone.checkCalledOff()
        assertFalse(phone.touch(press).cancelled)
        assertNull(phone.replies[held])
    }

    @Test fun aMoveThatIsCutShortIsAnswered() {
        for (at in 1L..150L) {
            val phone = Phone()
            val drag = phone.add(0, 300, 300, open = true)
            phone.run(60)
            val there = ArrayList<Boolean>()
            phone.fingers.move(drag, Leg(300, 700, 120) { there += it }, phone.now)
            phone.run(at)
            val done = phone.touch(drag).points.last() == 300 to 700
            phone.cancel()
            phone.run(20)
            assertEquals("$at", listOf(done), there)
            phone.fingers.move(drag, Leg(300, 900, 120) { there += it }, phone.now)
            phone.run(20)
            assertEquals("$at: it is gone", listOf(done, false), there)
        }
    }

    @Test fun whoeverIsThroughIsToldAtOnce() {
        val phone = Phone()
        phone.swipe(0, 1000)
        val tap = phone.tap(1, 1700)
        phone.run(200)
        val scroll = phone.add(1, 700, 2200, Leg(700, 1900, 130))
        phone.run(600)
        // The other half goes on meanwhile, and what it still has to do does not hold up the answer.
        for (one in listOf(tap, scroll)) assertTrue("${phone.told[one]!! - phone.touch(one).up}", phone.told[one]!! - phone.touch(one).up in 0..4)
    }

    @Test fun oneThatTurnsRoundIsNeverLost() {
        // At the end of a slice it can be where it was at the beginning. Android would say nothing of that.
        for (at in 1L..40L) {
            val phone = Phone()
            val finger = phone.add(-1, 500, 600, Leg(500, 600 - at.toInt(), at), Leg(500, 600, at), Leg(500, 640, 40), Leg(500, 600, 40))
            val other = phone.add(0, 500, 600, Leg(500, 620, at), Leg(500, 600, at), Leg(500, 600, 33), Leg(500, 700, 50), open = true)
            phone.run(600)
            assertEquals("$at", Reply.DONE, phone.replies[finger])
            assertEquals("$at", 500 to 700, phone.touch(other).points.last())
            // The same after it has been down for a while.
            phone.fingers.move(other, Leg(500, 720, at), phone.now)
            phone.fingers.move(other, Leg(500, 700, at), phone.now)
            phone.fingers.move(other, Leg(500, 700, 33), phone.now)
            phone.fingers.move(other, Leg(500, 800, 50), phone.now)
            phone.run(300)
            assertEquals("$at", 500 to 800, phone.touch(other).points.last())
            assertFalse("$at", phone.touch(other).cancelled)
        }
    }

    @Test fun theEndOfALonePressIsNotSentAhead() {
        val phone = Phone()
        val press = phone.press(-1, 600)
        phone.run(400)
        // With that, Android would call the finger by another number from then on.
        assertEquals(0, phone.planned)
        phone.run(300)
        assertEquals(Reply.DONE, phone.replies[press])
        assertTrue("${phone.touch(press).ms}", phone.touch(press).ms in 600..612)
    }

    @Test fun oneThatNobodyWantsAnyMoreNeverComes() {
        val phone = Phone()
        val asked = ArrayList<Finger>()
        phone.swipe(0, 1000)
        lateinit var tap: Finger
        tap = phone.tap(1, 1500, ask = { asked += tap })
        phone.run(80)
        assertEquals(listOf(tap), asked)
        phone.fingers.take(tap)
        phone.run(500)
        assertEquals(Reply.STALE, phone.replies[tap])
        assertTrue(phone.touches.none { it.finger === tap })
    }

    @Test fun aYesDoesNotCountForLong() {
        val phone = Phone()
        var asked = 0
        lateinit var tap: Finger
        phone.tap(-1, 600)
        tap = phone.tap(-1, 1500, ask = { asked++; phone.after(5) { phone.fingers.answer(tap, phone.now - if (asked == 1) 70 else 0) } })
        phone.run(300)
        assertEquals(2, asked)
        assertEquals(Reply.DONE, phone.replies[tap])
    }

    @Test fun onAndroid13TheOtherFingerComesSoonOrLater() {
        val phone = Phone(joinBy = 250)
        val press = phone.press(0, 600)
        phone.run(260)
        val tap = phone.tap(1, 1700)
        phone.run(800)
        assertTrue(phone.touch(tap).at > phone.touch(press).up)
        assertEquals(Reply.DONE, phone.replies[tap])
    }

    @Test fun whereTheOrderCanMixNobodyJoinsUntilTheLastSliceIsHeardOf() {
        for (keeps in listOf(true, false)) {
            val phone = Phone(checks = true, keeps = keeps)
            for (i in 0 until 12) phone.after(97L * i) { phone.swipe(i % 2, if (i % 2 == 0) 1000 else 2200) }
            phone.run(6_000)
            assertEquals(12, phone.replies.values.count { it == Reply.DONE })
            assertTrue("they still scroll together", phone.touches.zipWithNext().count { (a, b) -> b.at < a.up } > 6)
            assertEquals("$keeps: ${phone.eager}", keeps, phone.eager > 0)
        }
    }

    @Test fun aServiceThatMayNotTouchSaysSo() {
        val phone = Phone().apply { works = false }
        val taps = listOf(phone.tap(0, 500), phone.tap(1, 1500))
        phone.run(20)
        assertTrue(taps.all { phone.replies[it] == Reply.FAILED })
        assertEquals("nobody took anything away", 0, phone.losses)
    }

    @Test fun aReportThatNeverComesStopsNobody() {
        val phone = Phone().apply { deaf = true }
        val lost = phone.tap(0, 500)
        phone.run(5_200)
        assertEquals(Reply.STALE, phone.replies[lost])
        phone.deaf = false
        val next = phone.tap(0, 500)
        phone.run(100)
        assertEquals(Reply.DONE, phone.replies[next])
    }

    @Test fun whateverWasLeftIsGoneBeforeTheFirstTouch() {
        val states = (0..10).map { setOf(it) } + (0..10).flatMap { a -> (a + 1..10).map { setOf(a, it) } }
        for (state in states) {
            val phone = Phone(checks = true)
            phone.counted += state
            val tap = phone.tap(0, 700)
            phone.run(4_000)
            assertEquals("$state", Reply.DONE, phone.replies[tap])
            assertEquals("$state: only that one", listOf(tap), phone.touches.map { it.finger })
            assertTrue("$state", phone.counted.isEmpty())
        }
    }

    @Test fun aCoveredCornerStopsNobody() {
        val phone = Phone(checks = true).apply { covered = true }
        val taps = List(3) { phone.tap(-1, 700) }
        phone.run(6_000)
        assertTrue(taps.all { phone.replies[it] == Reply.DONE })
    }

    @Test fun whereNothingCanBeFeltNobodyJoinsAnother() {
        val phone = Phone(checks = true).apply { covered = true }
        phone.tap(0, 700)
        phone.run(4_000)
        val all = arrayListOf(phone.swipe(0, 1000), phone.swipe(1, 2200))
        phone.run(1_000)
        all += phone.swipe(0, 1000)
        phone.run(100)
        all += phone.swipe(1, 2200)
        phone.run(1_000)
        assertTrue(all.all { phone.replies[it] == Reply.DONE })
        // Somebody may have left a finger, and two beside it could stop the phone.
        assertTrue(phone.touches.zipWithNext().all { (a, b) -> b.at >= a.up })
    }

    @Test fun whereNothingWasEverLeftNobodyHurries() {
        // The first Android 15 looks like the later ones, and never leaves a finger.
        val phone = Phone(checks = true, keeps = false)
        for (round in 1..2) {
            phone.swipe(0, 1000); phone.swipe(1, 2200)
            phone.run(300)
            phone.cancel()
            val cut = phone.now
            phone.run(2_900)
            val soon = phone.mends.any { it in cut..cut + 1_000 }
            // Once it has shown that it does, there is no time to lose.
            assertEquals(round == 2, soon)
            phone.run(6_000)
            assertTrue(phone.counted.isEmpty() && phone.fingers.through)
        }
    }

    @Test fun twoFingersThatSomebodyTookAwayLeaveNothing() {
        for (at in 30L..400L step 7) {
            val phone = Phone(checks = true)
            val work = listOf(phone.swipe(0, 1000), phone.swipe(1, 2200))
            phone.run(at)
            phone.cancel()
            // What is left is only taken away once the user's own swipe is over.
            phone.run(5_000)
            assertTrue("$at", work.all { it in phone.replies } && phone.counted.isEmpty() && phone.fingers.through)
        }
    }

    @Test fun whatIsLeftIsGoneBeforeItIsALongPress() {
        for (busy in listOf(0L, 40L)) for (long in listOf(false, true)) for (at in 1L..560L step 3) {
            val phone = Phone(checks = true).apply { this.busy = busy }
            phone.tap(0, 600)
            phone.run(400)
            // One is alone, then both are there, then the other one is. Or a second one comes beside the first, with a number that is
            // two higher.
            if (long) phone.add(0, 700, 1000, Leg(700, 200, 900), out = phone.out(700, 1000)) else phone.swipe(0, 1000)
            phone.after(80) { phone.swipe(1, 2200) }
            if (long) phone.after(90) { phone.swipe(1, 2300) }
            phone.run(if (long) at + 400 else at)
            phone.cancel()
            val cut = phone.now
            phone.run(106 + 4 * busy)
            assertTrue("$busy, $at: at first it moves too fast to be lifted", phone.mends.none { it in cut..cut + 45 })
            assertTrue("$busy, $at: ${phone.strays}", phone.strays.isEmpty())
            phone.fingers.takeAll()
            phone.run(500 + 10 * busy)
            assertTrue("$busy, $at: nor is one in the corner", phone.counted.isEmpty())
            phone.run(4_000)
            assertTrue("$busy, $at", phone.fingers.through && phone.counted.isEmpty())
        }
    }

    @Test fun aWrongGuessDoesNoHarm() {
        repeat(1_500) { seed ->
            val random = Random(seed)
            val phone = Phone(checks = true)
            phone.tap(0, 600)
            phone.run(400)
            // The numbers are 0, 1 and 2. In every other run the first one and the last one leave at about the same time.
            val end = if (seed % 2 == 0) random.nextLong(840, 880) else random.nextLong(300, 900)
            val cut = if (seed % 2 == 0) random.nextLong(840, 880) else random.nextLong(150, 900)
            phone.add(0, 700, 1000, Leg(700, 200, end), out = phone.out(700, 1000))
            repeat(2) { phone.after(80) { phone.swipe(1, 2200) } }
            val late = random.nextLong(1, 90)
            phone.run(cut - late)
            // Android is late for a moment, and nobody can know that yet, or that it no longer is. So there may be one where two should
            // be, or the other way round.
            phone.hangs = phone.now + random.nextLong(5, 50)
            phone.run(late)
            phone.cancel()
            phone.run(8_000)
            assertTrue("$seed: ${phone.counted}", phone.counted.isEmpty() && phone.fingers.through)
        }
    }

    @Test fun theUsersFingerChangesTheNumbers() {
        for (late in 9L..43L step 2) {
            val phone = Phone(checks = true)
            phone.tap(0, 600)
            phone.run(300)
            phone.user()
            val tap = phone.tap(0, 700)
            phone.run(late)
            // Now that finger moves. Android names number 0 then, and ours is not that.
            phone.cancel()
            assertEquals(1, phone.touches.count { it.finger === tap })
            assertEquals("$late", listOf(1), phone.strays)
            phone.run(130)
            assertTrue("$late: ${phone.strays}", phone.strays.isEmpty())
            phone.run(4_000)
            assertTrue("$late: ${phone.counted}", phone.counted.isEmpty())
        }
    }

    @Test fun aCoveredCornerAndACutLeaveNothing() {
        for (at in 20L..700L step 17) {
            val phone = Phone(checks = true).apply { covered = true }
            phone.tap(0, 700)
            phone.run(4_000)
            phone.swipe(0, 1000); phone.swipe(1, 2200)
            phone.run(at)
            phone.cancel()
            phone.run(6_000)
            val tap = phone.tap(1, 1700)
            phone.run(6_000)
            assertEquals("$at", Reply.DONE, phone.replies[tap])
            assertEquals("$at", 45, phone.touch(tap).ms)
            assertTrue("$at", phone.counted.isEmpty())
        }
    }

    @Test fun whatWasBegunIsFinished() {
        for (at in 30L..200L step 3) {
            val phone = Phone(checks = true)
            phone.counted += 7
            val tap = phone.tap(0, 700)
            phone.run(at)
            phone.fingers.take(tap)
            phone.run(5_000)
            // To take somebody else's away it puts down one of its own.
            assertTrue("$at: ${phone.counted}", phone.counted.isEmpty() || phone.counted == setOf(7))
        }
    }

    @Test fun aTouchThatNobodyHeardIsLookedInto() {
        for (hears in listOf(true, false)) {
            val phone = Phone(checks = true).apply { this.hears = hears }
            phone.tap(0, 600)
            phone.run(300)
            // Somebody else leaves a finger. Android refuses every touch from then on, and reports it as done.
            phone.counted += 3
            val lost = phone.tap(0, 700)
            phone.run(300)
            assertEquals(Reply.DONE, phone.replies[lost])
            assertTrue(phone.touches.none { it.finger === lost })
            val next = phone.tap(0, 800)
            phone.run(1_000)
            // Where the pixel has never heard anything, that means nothing.
            assertEquals(hears, phone.touches.any { it.finger === next })
        }
    }

    @Test fun onlyTheTouchThatAsksIsAnAnswer() {
        val mender = Mender(checks = true, always = true)
        val asked = mender.next(1_000, idle = true, asks = true)!!
        mender.report(asked, true, 1_002)
        // One of its own that came late. It may be there to stay.
        mender.felt(gone = false)
        assertNull(mender.next(1_003, idle = true, asks = true))
        assertTrue(mender.doubt)
        mender.felt(gone = true)
        assertNull(mender.next(1_004, idle = true, asks = true))
        assertFalse(mender.doubt)
    }

    @Test fun whatTakesOneAwayIsDoneAgainWhenItWasTooSlow() {
        val mender = Mender(checks = true, always = true)
        mender.report(mender.next(1_000, idle = true, asks = true)!!, true, 1_002)
        assertNull(mender.next(1_003, idle = true, asks = true))
        val now = mender.wake
        val first = mender.next(now, idle = true, asks = true)!!
        val wait = first.pieces[0].start
        assertTrue("Android has to have both before the first one begins", first.leads && wait > 0)
        // The call has taken longer than that. Somebody could have come in between.
        val second = mender.next(now + wait, idle = false, asks = true)!!
        assertNull(mender.next(now + wait, idle = false, asks = true))
        assertTrue(mender.report(first, true, now + wait + 2))
        val end = mender.next(now + wait + 2, idle = false, asks = true)!!
        assertTrue(end.ends)
        assertTrue(mender.report(second, false, now + 20) && mender.report(end, false, now + 20))
        val again = mender.next(now + 20, idle = true, asks = true)!!
        assertEquals("the same once more, with more time", 4 * wait, again.pieces[0].start)
        assertEquals(second.pieces.size, mender.next(now + 20, idle = false, asks = true)!!.pieces.size)
        // Now somebody has come in between. Two fingers beside one that is still there could stop the phone, so it starts anew.
        assertFalse(mender.report(again, false, now + 25))
        assertEquals(1, mender.next(now + 25, idle = true, asks = true)!!.pieces.single().way.last().at)
    }

    @Test fun whateverHappensNothingIsLeft() {
        repeat(80) { seed ->
            val random = Random(seed)
            val phone = Phone(checks = true, keeps = seed % 5 > 0).apply { hears = seed % 2 == 0; covered = seed % 7 == 6 }
            val all = ArrayList<Finger>()
            repeat(40) {
                val lane = if (random.nextInt(8) == 0) -1 else random.nextInt(2)
                val y = (if (lane == 1) 2100 else 900) + random.nextInt(100)
                all += when (random.nextInt(4)) { 0 -> phone.tap(lane, y); 1 -> phone.tap(lane, y, twice = true); 2 -> phone.press(lane, y); else -> phone.swipe(lane, y) }
                if (random.nextInt(9) == 0) phone.fingers.take(all.random(random))
                phone.busy = if (random.nextInt(4) == 0) random.nextLong(0, 60) else 0
                phone.run(random.nextLong(0, 250))
                if (random.nextInt(12) == 0) { if (random.nextBoolean()) phone.user() else phone.cancel() }
            }
            phone.busy = 0
            phone.run(30_000)
            phone.checkCalledOff("$seed")
            assertTrue("$seed", phone.fingers.idle && all.all { it in phone.replies })
            assertTrue("$seed: ${phone.counted}", phone.counted.isEmpty())
        }
    }

    @Test fun theLastOneLeavesNothingBehind() {
        val phone = Phone(checks = true)
        phone.press(0, 600)
        phone.run(100)
        phone.fingers.finish()
        phone.run(200)
        assertTrue(phone.fingers.through && phone.counted.isEmpty())
    }

    @Test fun everyTouchIsAnsweredOnceAndNoneIsLost() {
        repeat(60) { seed ->
            val random = Random(seed)
            val phone = Phone(checks = seed % 2 == 0, joinBy = if (seed % 3 == 0) 250 else Long.MAX_VALUE, parks = seed % 5 > 0)
            if (seed % 5 == 4) phone.parking = null
            val all = ArrayList<Finger>()
            repeat(40) {
                val lane = if (random.nextInt(8) == 0) -1 else random.nextInt(2)
                val y = (if (lane == 1) 2100 else 900) + random.nextInt(100)
                val page = seed % 4 / 2 == 1 && y > 1160 || seed % 4 == 3
                all += when (random.nextInt(4)) { 0 -> phone.tap(lane, y, page = page); 1 -> phone.tap(lane, y, twice = true, page = page); 2 -> phone.press(lane, y); else -> phone.swipe(lane, y, page) }
                if (random.nextInt(9) == 0) phone.fingers.take(all.random(random))
                if (random.nextInt(4) == 0) random.nextInt(2).let { half -> phone.fingers.expect(half, 1); phone.after(random.nextLong(1, 400)) { phone.fingers.expect(half, -1) } }
                phone.run(random.nextLong(0, 250))
            }
            phone.run(25_000)
            phone.checkFocus("$seed")
            phone.checkCalledOff("$seed")
            assertTrue("$seed", phone.fingers.idle && all.all { it in phone.replies } && phone.counted.isEmpty())
            assertTrue("$seed: the focus is back", phone.parked.all { it[1] < Long.MAX_VALUE })
            assertEquals("$seed", 0, phone.losses)
            // In one half there is never more than one.
            for (lane in 0..1) phone.touches.filter { it.finger.lane == lane }.zipWithNext { a, b -> assertTrue("$seed", b.at >= a.up) }
        }
    }
}
