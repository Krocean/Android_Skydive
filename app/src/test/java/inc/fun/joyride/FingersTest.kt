package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** Android as far as fingers go. It moves them as it is told, and counts them as versions from 15 on do. */
private class Phone(checks: Boolean = false, joinBy: Long = Long.MAX_VALUE) {
    class Touch(val finger: Finger, val at: Long) {
        val points = arrayListOf(finger.startX to finger.startY)
        val times = arrayListOf(at)
        var up = -1L
        var cancelled = false
        val ms get() = up - at
    }
    private class Event(val at: Long, val slice: Fingers.Slice, val piece: Fingers.Piece, val kind: Int, val stop: Fingers.Stop)
    var now = 1_000L
    val touches = ArrayList<Touch>()
    val replies = HashMap<Finger, Reply>()
    var losses = 0
    /** Fingers that Android counts, and those it was sent. */
    val counted = LinkedHashSet<Int>()
    private val own = LinkedHashMap<Finger, Int>()
    private var numbers = 0
    private val events = ArrayList<Event>()
    private val later = ArrayList<Pair<Long, () -> Unit>>()
    private var free = 0L
    /** Somebody else has taken the fingers away. */
    private var cut = false
    /** Something lies over the pixel in the corner. */
    var covered = false
    var works = true
    var deaf = false
    var gestures = 0
    val fingers = Fingers(24, 9f, joinBy, checks, false, { 8 }) { losses++ }

    fun after(ms: Long, what: () -> Unit) { later += now + ms to what }

    /** Those that are down when everything is over. */
    private fun left() = own.keys.toMutableList().also { for (event in events) if (event.kind == DOWN) it += event.piece.finger else if (event.kind == UP) it -= event.piece.finger }

    private fun accept(slice: Fingers.Slice) {
        gestures++
        if (!works) return fingers.report(slice, null, now)
        if (slice.ends) return cancel(slice)
        val begin = maxOf(now, free)
        // Android takes every finger away when one of these is not so.
        val staying = slice.pieces.filter { !it.lands }
        if (cut && left() != staying.map { it.finger }) return cancel(slice)
        assertEquals("all that are down go on", left(), staying.map { it.finger })
        assertTrue(staying.all { it.start == 0L })
        if (staying.isNotEmpty()) assertTrue("one that joins comes a moment later", slice.pieces.filter { it.lands }.all { it.start > 0 })
        for (a in slice.pieces) if (a.lifts) assertTrue("nobody comes while another one goes", slice.pieces.none { it.lands && it.start == a.end })
        for (piece in slice.pieces) {
            for ((i, stop) in piece.way.withIndex()) {
                assertTrue("time goes on", i == 0 || stop.at > piece.way[i - 1].at)
                if (i > 0 || piece.lands) events += Event(begin + stop.at, slice, piece, if (i == 0) DOWN else if (i == piece.way.lastIndex && piece.lifts) UP else MOVE, stop)
            }
        }
        free = begin + slice.pieces.maxOf { it.end }
        events.sortBy { it.at }
    }

    private fun say(slice: Fingers.Slice, ok: Boolean) { if (!deaf) after(2) { fingers.report(slice, ok, now) } }

    /** The event that ends everything is about the first finger that is down when all is over. */
    fun cancel(last: Fingers.Slice? = null) {
        val number = left().firstOrNull()?.let { own[it] ?: (numbers + events.filter { e -> e.kind == DOWN }.indexOfFirst { e -> e.piece.finger === it }) } ?: 0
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

    private fun run(event: Event) {
        val finger = event.piece.finger
        if (event.kind == DOWN) {
            if (own.isEmpty()) numbers = 0
            val fits = counted.size == own.size && numbers !in counted
            own[finger] = numbers
            if (fits) {
                counted += numbers
                if (finger.lane != Fingers.MENDER) touches += Touch(finger, now)
                else if (own.size == 1 && !covered) after(2) { fingers.arrived() }
            }
            numbers++
            return
        }
        val fits = counted == own.values.toSet()
        val touch = touches.lastOrNull { it.finger === finger && it.up < 0 }
        if (fits) touch?.run { points += event.stop.x to event.stop.y; times += now }
        if (event.kind == UP) {
            if (fits) { counted -= own.getValue(finger); touch?.up = now }
            own -= finger
        }
    }

    private fun go() { while (true) accept(fingers.next(now) ?: return) }

    fun run(ms: Long): Phone {
        repeat(ms.toInt()) {
            go()
            while (events.firstOrNull()?.let { it.at <= now } == true) {
                val event = events.removeAt(0)
                run(event)
                if (events.none { it.slice === event.slice }) say(event.slice, true)
            }
            val due = later.filter { it.first <= now }
            later -= due.toSet()
            due.forEach { it.second() }
            now++
        }
        return this
    }

    fun add(lane: Int, x: Int, y: Int, vararg legs: Leg, whole: Boolean = false, twice: Boolean = false, open: Boolean = false, keeps: Boolean = false, ask: (() -> Unit)? = null): Finger {
        lateinit var finger: Finger
        finger = Finger(lane, x, y, legs.toList(), whole, twice, open, keeps, ask) { assertNull("told once", replies.put(finger, it)) }
        fingers.add(finger)
        return finger
    }
    fun tap(lane: Int, y: Int, twice: Boolean = false, keeps: Boolean = false) = add(lane, 500, y, Leg(500, y, 45), whole = true, twice = twice, keeps = keeps)
    fun press(lane: Int, y: Int) = add(lane, 300, y, Leg(300, y, 600))
    fun swipe(lane: Int, y: Int) = add(lane, 700, y, Leg(700, y - 792, 280), Leg(700, y - 800, 100))
    fun touch(finger: Finger) = touches.single { it.finger === finger }
    /** When it was somewhere else than before. */
    fun moved(finger: Finger) = touch(finger).let { t -> t.points.indices.drop(1).filter { t.points[it] != t.points[it - 1] }.map { t.times[it] } }
    companion object { const val DOWN = 0; const val MOVE = 1; const val UP = 2 }
}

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

    @Test fun twoThatAreAskedForAtAlmostTheSameTimeGoDownTogether() {
        val phone = Phone()
        val asked = phone.now
        fun tap(lane: Int, y: Int, after: Long): Finger {
            lateinit var finger: Finger
            finger = phone.add(lane, 500, y, Leg(500, y, 45), whole = true, ask = { phone.after(after) { phone.fingers.answer(finger, phone.now) } })
            return finger
        }
        val above = tap(0, 600, 4); val below = tap(1, 1700, 11)
        phone.run(100)
        assertEquals(listOf(45L, 45L), listOf(phone.touch(above).ms, phone.touch(below).ms))
        assertEquals("together", phone.touch(above).at, phone.touch(below).at)
        assertTrue(phone.touch(above).at - asked <= 13)
    }

    @Test fun oneThatNeverGetsItsAnswerHardlyHoldsUpTheOther() {
        val phone = Phone()
        val asked = phone.now
        val silent = phone.add(0, 500, 600, Leg(500, 600, 45), whole = true, ask = { })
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
            finger = Finger(lane, 700, 1000 + 1200 * lane, listOf(Leg(700, 208 + 1200 * lane, 280), Leg(700, 200 + 1200 * lane, 100)),
                over = { assertEquals(Reply.DONE, it); phone.after(random.nextLong(5, 25)) { next(lane, left - 1) } })
            phone.fingers.add(finger)
        }
        next(0, 40); next(1, 40)
        phone.run(40 * 480L)
        // 40 scrolls of 380 ms with a pause of 15 ms. Android runs out of numbers for its fingers every now and then.
        for (lane in 0..1) assertTrue("${ended[lane] - began}", ended[lane] - began in 40 * 380L..40 * 440L)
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
        val drag = phone.add(0, 300, 300, open = true)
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
        assertEquals(300 to 700, phone.touch(drag).points.last())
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

    @Test fun oneOfTwoGoesBackAndPressesNothing() {
        val phone = Phone(checks = true)
        val swipe = phone.swipe(0, 1000)
        val press = phone.press(1, 1700)
        phone.run(200)
        phone.fingers.take(swipe); phone.fingers.take(press)
        phone.run(900)
        assertEquals(listOf(Reply.STALE, Reply.STALE), listOf(phone.replies[swipe], phone.replies[press]))
        // What moved is where it was. What did not has left the place it pressed, so nothing happens there.
        for (touch in phone.touches) assertTrue(touch.cancelled || touch.points.last() == touch.points.first() && touch.points.any { abs(it.second - touch.points.first().second) > 24 })
        assertTrue(phone.counted.isEmpty())
    }

    @Test fun oneThatNobodyWantsAnyMoreNeverComes() {
        val phone = Phone()
        val asked = ArrayList<Finger>()
        phone.swipe(0, 1000)
        lateinit var tap: Finger
        tap = phone.add(1, 500, 1500, Leg(500, 1500, 45), whole = true, ask = { asked += tap })
        phone.run(60)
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
        phone.add(-1, 500, 600, Leg(500, 600, 45), whole = true)
        tap = phone.add(-1, 500, 1500, Leg(500, 1500, 45), whole = true, ask = { asked++; phone.after(5) { phone.fingers.answer(tap, phone.now - if (asked == 1) 70 else 0) } })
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

    @Test fun twoFingersThatSomebodyTookAwayLeaveNothing() {
        for (at in 30L..400L step 7) {
            val phone = Phone(checks = true)
            val work = listOf(phone.swipe(0, 1000), phone.swipe(1, 2200))
            phone.run(at)
            phone.cancel()
            phone.run(3_000)
            assertTrue("$at", work.all { it in phone.replies } && phone.counted.isEmpty() && phone.fingers.through)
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
            val phone = Phone(checks = seed % 2 == 0, joinBy = if (seed % 3 == 0) 250 else Long.MAX_VALUE)
            val all = ArrayList<Finger>()
            repeat(40) {
                val lane = if (random.nextInt(8) == 0) -1 else random.nextInt(2)
                val y = (if (lane == 1) 2100 else 900) + random.nextInt(100)
                all += when (random.nextInt(4)) { 0 -> phone.tap(lane, y); 1 -> phone.tap(lane, y, twice = true); 2 -> phone.press(lane, y); else -> phone.swipe(lane, y) }
                if (random.nextInt(9) == 0) phone.fingers.take(all.random(random))
                phone.run(random.nextLong(0, 250))
            }
            phone.run(20_000)
            assertTrue("$seed", phone.fingers.idle && all.all { it in phone.replies } && phone.counted.isEmpty())
            assertEquals("$seed", 0, phone.losses)
            // In one half there is never more than one.
            for (lane in 0..1) phone.touches.filter { it.finger.lane == lane }.zipWithNext { a, b -> assertTrue("$seed", b.at >= a.up) }
        }
    }
}
