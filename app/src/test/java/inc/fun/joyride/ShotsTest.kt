package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class ShotsTest {
    private val wide = 60
    private val high = 120
    private fun picture(paint: (Int, Int) -> Int) = ByteArray(wide * high) { paint(it % wide, it / wide).toByte() }
    // Rows of a list. Each has a short label on the left and an empty middle.
    private fun list(offset: Int) = picture { x, y ->
        val row = (y + offset) / 12
        if (x in 4..20 && (y + offset) % 12 in 4..7) (row * 37 + x * 11) % 160 else 240
    }
    private fun shots(vararg pictures: Pair<Long, Grid>) = Shots().apply {
        for ((at, grid) in pictures) Shot(at, 1, grid).let { captured(it); sent(at, it) }
    }
    private fun grid(cells: ByteArray, cover: IntArray = IntArray(0)) = Grid(wide, high, cells, cover)

    @Test fun aStillPlaceStaysTheSame() {
        val s = shots(0L to grid(list(0)), 1000L to grid(list(0)))
        assertEquals(Spot.SAME, s.compare(s[0]!!, 10, 50, 3))
    }

    @Test fun aPageThatOnlyStretchedAtItsEndIsStill() {
        val before = grid(list(0))
        val clock = list(0).also { for (x in 0 until wide) it[x] = 0 }
        val s = shots(0L to before, 500L to grid(list(5))).apply { bar = .02f }
        assertFalse("stretched", s.still(before))
        Shot(1000, 1, grid(clock)).let { s.captured(it) }
        assertTrue("back again, and the clock does not count", s.still(before))
        assertFalse("nothing to compare with", s.still(null))
    }

    @Test fun aPictureStaysAsLongAsStepsWaitWithIt() {
        val s = Shots(3)
        fun sent(at: Long) = s.sent(at, Shot(at, 1, grid(list(0))))
        (1L..3L).forEach(::sent)
        s.kept = setOf(2)
        (4L..9L).forEach(::sent)
        assertEquals(listOf(2L, 7L, 8L, 9L), (1L..9L).filter { s[it] != null })
        // They take no room from the new ones.
        s.kept = setOf(2, 7, 8, 9)
        (10L..15L).forEach(::sent)
        assertEquals(listOf(2L, 7L, 8L, 9L, 13L, 14L, 15L), (1L..15L).filter { s[it] != null })
        s.kept = emptySet()
        sent(16)
        assertEquals(listOf(14L, 15L, 16L), (1L..16L).filter { s[it] != null })
    }

    @Test fun whatLiesAroundAPointerTellsWhetherThePlaceIsTheSame() {
        // It waits for its turn on the place, and leaves two columns of it in sight.
        val pointer = intArrayOf(8, 40, 60, 62)
        val before = grid(list(0))
        val s = shots(0L to before, 1000L to grid(list(0), pointer))
        assertEquals(Spot.UNKNOWN, s.compare(s[0]!!, 12, 50, 3))
        assertFalse(s.stirred(before, 12, 50, 6))
        Shot(1100, 1, grid(list(6), pointer)).let { s.captured(it) }
        assertTrue("the list has moved on", s.stirred(before, 12, 50, 6))
        assertTrue("nothing to compare with", s.stirred(null, 12, 50, 6))
    }

    @Test fun aRowThatScrolledAwayUnderItsEmptyPartIsNoticed() {
        val s = shots(0L to grid(list(0)), 1000L to grid(list(6)))
        // The middle of the row is blank in both pictures. Its label is not.
        assertEquals(Spot.CHANGED, s.compare(s[0]!!, 45, 53, 3))
    }

    @Test fun aBusyPhoneGetsMorePatience() {
        val s = shots(0L to grid(list(0)))
        assertEquals(1_100L, s.patience)
        var page = 0
        fun press(at: Long, answer: Long) { s.touched(at); s.captured(Shot(at + 5, 1, s.latest!!.grid), at + 20); s.captured(Shot(at + 10, 1, grid(list(++page % 2 * 6))), at + answer) }
        press(1_000, 150)
        assertEquals("a quick phone", 1_100L, s.patience)
        press(2_100, 700)
        assertEquals("three times its slowest answer", 2_100L, s.patience)
        press(4_300, 1_900)
        assertEquals("but not for ever", 2_500L, s.patience)
        repeat(6) { press(10_100L + it * 1_100, 100) }
        assertEquals("quick again", 1_100L, s.patience)
        // Something that moves long after the press is not its answer.
        press(30_200, 3_400)
        assertEquals(1_100L, s.patience)
    }

    @Test fun changesElsewhereDoNotSpoilAnUntouchedPlace() {
        val clock = list(0).also { for (x in 0 until wide) it[x] = 0 }
        val s = shots(0L to grid(list(0)), 1000L to grid(clock))
        assertEquals(Spot.SAME, s.compare(s[0]!!, 10, 80, 3))
        assertEquals(Spot.CHANGED, s.compare(s[0]!!, 10, 1, 3))
    }

    @Test fun oneDigitIsAChangeButTheTextCursorIsNot() {
        fun mark(xs: IntRange, ys: IntRange) = grid(list(0).also { for (y in ys) for (x in xs) it[y * wide + x] = 0 })
        val digit = shots(0L to grid(list(0)), 1000L to mark(43..45, 49..50))
        assertEquals(Spot.CHANGED, digit.compare(digit[0]!!, 45, 50, 6))
        val caret = shots(0L to grid(list(0)), 1000L to mark(43..44, 47..52))
        assertEquals(Spot.SAME, caret.compare(caret[0]!!, 45, 50, 6))
    }

    @Test fun joyridesOwnCursorIsNotAChange() {
        val marked = list(0).also { for (y in 48..52) for (x in 8..12) it[y * wide + x] = 0 }
        val cover = intArrayOf(8, 48, 13, 53)
        val s = shots(0L to grid(list(0)), 1000L to grid(marked, cover))
        assertEquals(Spot.SAME, s.compare(s[0]!!, 10, 50, 6))
        assertEquals("only the cursor moved", 0L, s.changedAt)
    }

    @Test fun aButtonThatLitUpWhilePressedIsStillTheSameButton() {
        fun lit(shade: Int) = list(0).also { for (y in 44..56) for (x in 30 until wide) it[y * wide + x] = shade.toByte() }
        val s = shots(0L to grid(list(0)), 1000L to grid(lit(190)), 1400L to grid(list(0)))
        assertEquals(Spot.SAME, s.compare(s[1000]!!, 45, 50, 3, touchedAt = 900))
        assertEquals("the picture is not from that press", Spot.CHANGED, s.compare(s[1000]!!, 45, 50, 3, touchedAt = 100))
        // A dark box that came and went was something else, not a highlight.
        val other = shots(0L to grid(list(0)), 1000L to grid(lit(40)), 1400L to grid(list(0)))
        assertEquals(Spot.CHANGED, other.compare(other[1000]!!, 45, 50, 3, touchedAt = 900))
    }

    @Test fun aVideoWasAlreadyMovingWhenItWasSeen() {
        fun film(t: Int) = grid(picture { x, y -> if (y in 40..80) (x * 7 + y * 3 + t * 50) % 256 else 200 })
        val s = shots(*(0..9).map { it * 100L to film(it) }.toTypedArray())
        assertEquals(Spot.MOVING, s.compare(s[800]!!, 30, 60, 3))
        assertEquals(Spot.SAME, s.compare(s[800]!!, 30, 100, 3))
    }

    @Test fun aPageThatWasLoadingAndHasSettledIsAnotherPage() {
        fun loading(t: Int) = grid(picture { x, y -> (x * 7 + y * 3 + t * 50) % 256 })
        val still = grid(list(0))
        val s = shots(*((0..9).map { it * 100L to loading(it) } + (10..20).map { it * 100L to still }).toTypedArray())
        assertEquals(Spot.CHANGED, s.compare(s[800]!!, 30, 60, 3))
    }

    @Test fun aPageThatJumpedOnceIsNoVideo() {
        // It jumped just before the model looked, and again just now.
        val s = shots(*(0..20).map { it * 100L to grid(list(if (it in 7..17) 6 else 0)) }.toTypedArray())
        assertEquals(Spot.SAME, shots(0L to grid(list(6)), 100L to grid(list(6))).let { it.compare(it[0]!!, 10, 50, 3) })
        assertEquals(Spot.CHANGED, s.compare(s[1000]!!, 10, 50, 3))
    }

    @Test fun aHighlightIsNoAnswerToATap() {
        fun lit(shade: Int) = list(0).also { for (y in 44..56) for (x in 30 until wide) it[y * wide + x] = shade.toByte() }
        val s = shots(0L to grid(list(0))).apply { touched() }
        s.captured(Shot(100, 1, grid(lit(190))))
        assertFalse("only a highlight", s.answered())
        s.captured(Shot(300, 1, grid(list(0))))
        assertFalse(s.answered())
        s.captured(Shot(400, 1, grid(list(6))))
        assertTrue(s.answered())
    }

    @Test fun aSecondQuickTapToleratesAHighlightOnly() {
        fun shade(value: Int) = list(0).also { for (y in 44..56) for (x in 30 until wide) it[y * wide + x] = value.toByte() }
        assertTrue(shots(0L to grid(list(0)), 80L to grid(shade(190))).let { it.lit(it[0]!!, 45, 50, 3) })
        assertFalse(shots(0L to grid(list(0)), 80L to grid(shade(40))).let { it.lit(it[0]!!, 45, 50, 3) })
    }

    @Test fun aTurnedScreenNeverMatches() {
        val s = shots(0L to grid(list(0)), 1000L to Grid(high, wide, list(0)))
        assertEquals(Spot.CHANGED, s.compare(s[0]!!, 10, 50, 3))
    }

    // As large as on a phone. Every row has a short name on the left and the same button on the right.
    private fun people(first: Int, down: Int = 0, cover: IntArray = IntArray(0), over: (Int, Int) -> Int? = { _, _ -> null }) =
        Grid(120, 260, ByteArray(120 * 260) { i ->
            val x = i % 120; val y = i / 120
            val row = Math.floorDiv(y - 20 - down, 22); val into = Math.floorMod(y - 20 - down, 22)
            (over(x, y) ?: when {
                y < 20 + down || y >= 236 -> 240
                x in 6..11 && into in 8..12 -> 60 + ((first + row) * 7961 + x * 104729 + into * 1299709).mod(180)
                x in 96..112 && into in 6..15 -> if (into == 6 || into == 15 || x == 96 || x == 112) 150 else if (into in 9..12 && x in 100..108) 70 + x * into % 90 else 225
                else -> 240
            }).toByte()
        }, cover)
    private fun look(before: Grid, now: Grid, column: Int, row: Int): Spot {
        val s = Shots().apply { for ((at, grid) in listOf(0L to before, 1000L to now)) Shot(at, 1, grid).let { captured(it); sent(at, it) } }
        return s.compare(s[0]!!, column, row, 6)
    }
    private val button = 20 + 5 * 22 + 11 // The one in the sixth row.

    @Test fun theSameButtonInAnotherRowIsAnotherButton() {
        assertEquals(Spot.SAME, look(people(0), people(0), 104, button))
        assertEquals("one row further", Spot.CHANGED, look(people(0), people(1), 104, button))
        assertEquals("three rows back", Spot.CHANGED, look(people(3), people(0), 104, button))
        val cursor = intArrayOf(102, button - 2, 118, button + 15)
        assertEquals("with the cursor on it", Spot.CHANGED, look(people(0), people(1, cover = cursor), 104, button))
        assertEquals("the cursor alone is nothing", Spot.SAME, look(people(0), people(0, cover = cursor), 104, button))
    }

    @Test fun aPlaceWithNothingOnItIsWhereTheThingsAroundItAre() {
        // Between two rows, in the empty middle. A banner came in above.
        val gap = 20 + 5 * 22
        assertEquals(Spot.SAME, look(people(0), people(0), 60, gap))
        assertEquals(Spot.CHANGED, look(people(0), people(0, down = 22), 60, gap))
        assertEquals(Spot.CHANGED, look(people(0), people(0, down = 60), 60, gap))
    }

    @Test fun aScrollBarComesAndGoes() {
        val bar = people(0, over = { x, y -> if (x >= 118 && y in 60..160) 120 else null })
        for (column in listOf(20, 60, 104, 114)) {
            assertEquals("gone, at $column", Spot.SAME, look(bar, people(0), column, button))
            assertEquals("there, at $column", Spot.SAME, look(people(0), bar, column, button))
            assertEquals("the list moved with it, at $column", Spot.CHANGED, look(bar, people(1), column, button))
        }
    }

    @Test fun whatChangesAroundAPlaceMayStayThere() {
        val row = 20 + 4 * 22
        fun with(over: (Int, Int) -> Int?) = look(people(0), people(0, over = over), 104, button)
        assertEquals("the row above was ticked", Spot.SAME, with { x, y -> if (x in 86..92 && y - row in 7..14 && (x + y) % 3 > 0) 40 else null })
        assertEquals("a picture came in above", Spot.SAME, with { x, y -> if (y in button - 40..button - 9) (x * 31 + y * 17) % 200 else null })
        assertEquals("a message below", Spot.SAME, with { x, y -> if (x in 10..110 && y in button + 9..button + 17) 50 else null })
        assertEquals("a digit of a clock in the same row", Spot.SAME, with { x, y -> if (x in 40..41 && y in button - 2..button + 1) 60 else null })
    }

    @Test fun aBarThatStaysIsNotTheListThatMovesAboveIt() {
        fun bar(x: Int, y: Int) = if (y < 236) null else if (x % 40 in 14..26 && y in 240..252) 40 + (x * 13 + y * 29) % 150 else 250
        assertEquals(Spot.SAME, look(people(0, over = ::bar), people(0, down = 9, over = ::bar), 60, 246))
    }

    @Test fun aFilmDoesNotPushOutThePictureThatTheModelStillThinksAbout() {
        val s = Shots()
        val first = grid(list(0))
        for (at in 0L until 29L * 30) s.sent(at, Shot(at, 1, first))
        assertNotNull(s[0])
    }

    @Test fun oldPicturesAreForgotten() {
        val s = Shots(3)
        for (at in 1L..5L) s.sent(at, Shot(at, 1, null))
        assertNull(s[2])
        assertNotNull(s[3])
    }

    @Test fun aPlaceUnderTheCursorIsJudgedByTheLastPictureThatShowedIt() {
        val cursor = intArrayOf(4, 44, 18, 58)
        val same = shots(0L to grid(list(0)), 1000L to grid(list(0), cursor), 2000L to grid(list(0)))
        assertEquals(Spot.SAME, same.compare(same[1000]!!, 10, 50, 3))
        // It has become something else meanwhile. What the model saw of it cannot be known.
        val other = shots(0L to grid(list(0)), 1000L to grid(list(0), cursor), 2000L to grid(list(6)))
        assertEquals(Spot.UNKNOWN, other.compare(other[1000]!!, 10, 50, 3))
    }

    @Test fun aPictureTakenBeforeTheAppAnsweredIsNotAnAnswer() {
        val s = shots(0L to grid(list(0)))
        s.touched()
        val early = Shot(100, 1, grid(list(0))); s.captured(early)
        assertFalse(s.answered(early))
        val late = Shot(400, 1, grid(list(6))); s.captured(late)
        assertTrue(s.answered(late))
        assertFalse(s.answered(early))
    }

    @Test fun whatLiesAroundAWaitingPointerTellsAboutThePlaceUnderIt() {
        // The pointer has waited over an empty stretch of a row since before the page opened.
        val pointer = intArrayOf(28, 80, 38, 90)
        fun on(then: Grid, now: Grid, halves: Boolean) = shots(0L to then, 1000L to now).run {
            if (halves) split(listOf(floatArrayOf(0f, 0f, 1f, .5f), floatArrayOf(0f, .5f, 1f, 1f)))
            compare(this[0]!!, 32, 85, 4, part = if (halves) this.halves[1] else whole)
        }
        assertEquals(Spot.SAME, on(grid(list(0), pointer), grid(list(0)), true))
        assertEquals(Spot.UNKNOWN, on(grid(list(0), pointer), grid(list(0)), false))
        val other = picture { x, y -> if ((x + y) % 3 == 0) 20 else 200 }
        assertEquals(Spot.CHANGED, on(grid(list(0), pointer), grid(other), true))
    }
}
