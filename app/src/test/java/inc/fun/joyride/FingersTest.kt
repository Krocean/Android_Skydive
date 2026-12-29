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

    fun add(lane: Int, x: Int, y: Int, vararg legs: Leg, binds: Long = 0, whole: Boolean = false, twice: Boolean = false, open: Boolean = false, keeps: Boolean = false,
        ask: (() -> Unit)? = null, still: () -> Boolean = { true }): Finger {
        lateinit var finger: Finger
        finger = Finger(lane, x, y, legs.toList(), binds, if (y < 1160) 0 else 1, whole, twice, open, keeps, ask, still) { assertNull("told once", replies.put(finger, it)) }
        fingers.add(finger)
        return finger
    }
    /** @param page the app has a web page there */
    fun tap(lane: Int, y: Int, twice: Boolean = false, keeps: Boolean = false, page: Boolean = false, ask: (() -> Unit)? = null) =
        add(lane, 500, y, Leg(500, y, 45), binds = if (page) Fingers.PAGE_MS else Fingers.HELD, whole = true, twice = twice, keeps = keeps, ask = ask)
    fun press(lane: Int, y: Int) = add(lane, 300, y, Leg(300, y, 600), binds = 480)
    fun swipe(lane: Int, y: Int, page: Boolean = false) = add(lane, 700, y, Leg(700, y - 792, 280), Leg(700, y - 800, 100), binds = if (page) Fingers.HELD else 0)
    /** A touch whose answer comes after so many milliseconds. */
    fun later(ms: Long, make: (() -> Unit) -> Finger): Finger {
        lateinit var finger: Finger
        finger = make { after(ms) { fingers.answer(finger, now) } }
        return finger
    }
    fun touch(finger: Finger) = touches.single { it.finger === finger }
    /** Every finger moves the focus to its half within a tenth of a second. An app forgets what is done in it when it goes at
     * the wrong time. */
    fun checkFocus(why: String = "") {
        for (one in touches) for (other in touches) if (other.finger.half != one.finger.half && one.finger.binds > 0 && !one.finger.taken) {
            val moved = one.points.indexOfFirst { abs(it.first - one.finger.startX) > 24 || abs(it.second - one.finger.startY) > 24 }
            // The time counts from the first of two quick ones.
            val from = touches.first { it.finger === one.finger }.at
            val until = if (one.finger.binds == Fingers.HELD || one.finger.twice) one.up else if (moved >= 0) one.times[moved] else from + one.finger.binds
            assertFalse("$why: ${other.at} beside ${one.at}..$until", other.at > one.at - 100 && other.at < until)
        }
    }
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
        for (urgent in listOf(false, true)) {
            val phone = Phone(checks = true)
            phone.swipe(0, 1000); phone.swipe(1, 2200)
            phone.run(150)
            phone.cancel()
            val sent = phone.gestures
            phone.run(200)
            assertEquals("a finger of the user may be on its way to Home", sent, phone.gestures)
            val tap = if (urgent) phone.tap(0, 600) else null
            phone.run(2_500)
            if (tap == null) assertEquals(sent, phone.gestures) else assertEquals("the model's next touch does not wait", Reply.DONE, phone.replies[tap])
            phone.run(5_000)
            assertTrue(phone.fingers.through && phone.counted.isEmpty())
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
        assertEquals(300 to 700, phone.touch(drag).points.last())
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
            assertEquals("$rest", 600 to 900, phone.touch(drag).points.last())
            assertTrue("it never goes back", phone.touch(drag).points.zipWithNext().all { (a, b) -> b.first >= a.first && b.second >= a.second })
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
            // What is left is only taken away once the user's own swipe is over.
            phone.run(5_000)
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
                val page = seed % 4 / 2 == 1 && y > 1160 || seed % 4 == 3
                all += when (random.nextInt(4)) { 0 -> phone.tap(lane, y, page = page); 1 -> phone.tap(lane, y, twice = true, page = page); 2 -> phone.press(lane, y); else -> phone.swipe(lane, y, page) }
                if (random.nextInt(9) == 0) phone.fingers.take(all.random(random))
                phone.run(random.nextLong(0, 250))
            }
            phone.run(25_000)
            phone.checkFocus("$seed")
            assertTrue("$seed", phone.fingers.idle && all.all { it in phone.replies } && phone.counted.isEmpty())
            assertEquals("$seed", 0, phone.losses)
            // In one half there is never more than one.
            for (lane in 0..1) phone.touches.filter { it.finger.lane == lane }.zipWithNext { a, b -> assertTrue("$seed", b.at >= a.up) }
        }
    }
}
