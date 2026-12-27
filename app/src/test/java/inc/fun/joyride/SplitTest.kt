package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class SplitTest {
    private fun app(label: String, english: String = label) = AppNames.App(label, english, null)
    private val apps = listOf(app("지도", "Maps"), app("삼성 노트", "Samsung Notes"), app("Disney+"), app("시계", "Clock"), app("Chrome"))
    private fun pair(text: String) = AppNames.pair(apps, text)?.let { (first, second) -> first?.english to second.english }

    @Test fun twoNamesOpenSideBySide() {
        assertEquals("Maps" to "Samsung Notes", pair("지도 + 메모"))
        assertEquals("Maps" to "Clock", pair("maps+clock"))
        assertEquals("Chrome" to "Maps", pair(" 크롬 +  지도 "))
        // The same app twice is not two apps. It is refused later, and not looked up on the web.
        assertEquals("Clock" to "Clock", pair("시계 + 시계"))
    }

    @Test fun oneNameAfterAPlusGoesBesideTheOpenApp() {
        assertEquals(null to "Samsung Notes", pair("+ 메모"))
        assertEquals(null to "Clock", pair("+시계"))
        assertNull(pair("+ 없는 앱"))
        assertNull(pair("+"))
    }

    @Test fun aPlusInANameIsNoSecondApp() {
        assertNull(pair("Disney+"))
        assertEquals("Disney+" to "Clock", pair("Disney+ + 시계"))
        assertEquals("Clock" to "Disney+", pair("시계 + Disney+"))
        assertEquals(null to "Disney+", pair("+ Disney+"))
        assertNull(pair("5 + 3"))
        assertNull(pair("c++ 강의"))
    }

    // Two halves of a screen, 40 cells wide. Each has rows of its own, which move when its app answers.
    private val wide = 40
    private val high = 80
    private fun screen(above: Int, below: Int) = Grid(wide, high, ByteArray(wide * high) {
        val x = it % wide; val y = it / wide
        val shift = if (y < 40) above else below
        (if (x in 4..30 && (y + shift) % 10 in 3..6) ((y + shift) / 10 * 37 + x * 11) % 160 else 240).toByte()
    })
    private val boxes = listOf(floatArrayOf(0f, 0f, 1f, .49f), floatArrayOf(0f, .51f, 1f, 1f))

    @Test fun eachHalfWaitsForItsOwnApp() {
        val s = Shots()
        s.captured(Shot(0, 1, screen(0, 0)))
        s.split(boxes)
        val (above, below) = s.halves
        above.touched(1_000)
        below.touched(1_000)
        s.captured(Shot(1_200, 1, screen(0, 5)))
        assertFalse("the app above has not answered", above.answered())
        assertTrue(below.answered())
        assertEquals(1_200, below.changedAt)
        assertTrue(above.changedAt < 1_000)
        s.captured(Shot(1_500, 1, screen(5, 5)))
        assertTrue(above.answered())
        assertEquals("nothing new below", 1_200, below.changedAt)
        assertEquals("the screen as a whole", 1_500, s.changedAt)
    }

    @Test fun aSlowAppMakesOnlyItsOwnHalfPatient() {
        val s = Shots()
        s.captured(Shot(0, 1, screen(0, 0)))
        s.split(boxes)
        val (above, below) = s.halves
        s.touched(1_000)
        s.captured(Shot(1_100, 1, screen(0, 5)))
        s.captured(Shot(1_700, 1, screen(5, 5)))
        assertEquals(2_100, above.patience)
        assertEquals(1_100, below.patience)
    }

    @Test fun movementInOneHalfDoesNotSpoilAPlaceInTheOther() {
        val s = Shots()
        for (at in 0..9) Shot(at * 100L, 1, screen(at % 5, 0)).let { s.captured(it); s.sent(it.at, it) }
        s.split(boxes)
        assertEquals(Spot.SAME, s.compare(s[0]!!, 10, 54, 3, part = s.halves[1]))
        assertNotEquals(Spot.SAME, s.compare(s[0]!!, 10, 14, 3, part = s.halves[0]))
    }

    @Test fun theSameHalvesKeepWhatIsKnownAboutThem() {
        val s = Shots()
        s.captured(Shot(0, 1, screen(0, 0)))
        s.split(boxes)
        val before = s.halves
        s.split(boxes.map { it.clone() })
        assertSame(before, s.halves)
        s.split(emptyList())
        assertTrue(s.halves.isEmpty())
    }

    private val screen = InkMarks.Box(0, 0, 1080, 2340)
    private fun box(top: Int, bottom: Int) = InkMarks.Box(0, top, 1080, bottom)
    private fun SplitGap.at(now: Long, vararg windows: InkMarks.Box) = find(screen, windows.toList(), 2.8f, now)

    @Test fun twoWindowsThatFillTheScreenLeaveAGap() {
        assertEquals(box(1150, 1180), SplitGap().at(0, box(0, 1150), box(1180, 2340)))
        // In any order, and with the system's bars left out.
        assertEquals(box(1150, 1180), SplitGap().at(0, box(1180, 2205), box(90, 1150)))
        // Uneven halves, and windows that touch or overlap a little.
        assertEquals(box(700, 712), SplitGap().at(0, box(0, 700), box(712, 2340)))
        assertEquals(box(1160, 1170), SplitGap().at(0, box(0, 1170), box(1160, 2340)))
        assertEquals(InkMarks.Box(530, 0, 550, 2340), SplitGap().at(0, InkMarks.Box(0, 0, 530, 2340), InkMarks.Box(550, 0, 1080, 2340)))
    }

    @Test fun aWholeScreenHasNoGap() {
        for (windows in listOf(listOf(screen), listOf(screen, box(1400, 2340)), listOf(box(0, 1150)), emptyList(),
            listOf(screen, InkMarks.Box(200, 600, 900, 1500)), // a floating window
            listOf(box(0, 1150), InkMarks.Box(100, 1180, 980, 2340)), // not as wide as the screen
            listOf(box(0, 200), box(220, 2340)), // hardly anything is left of the first
            listOf(box(0, 900), box(1300, 2340)))) assertNull("$windows", SplitGap().find(screen, windows, 2.8f, 0))
    }

    @Test fun theHalvesStayWhereTheyAreWhileWindowsMove() {
        val gaps = SplitGap()
        val gap = box(1150, 1180)
        assertEquals(gap, gaps.at(0, box(0, 1150), box(1180, 2340)))
        // The next page of the lower app slides in.
        assertEquals(gap, gaps.at(100, box(0, 1150), InkMarks.Box(300, 1180, 1380, 2340)))
        // The keyboard has pushed both up.
        assertEquals(gap, gaps.at(200, box(-700, 450), box(1200, 1600)))
        // One of them has no window for a moment, but not for ever.
        assertEquals(gap, gaps.at(300, box(0, 1150)))
        assertEquals(gap, gaps.at(1_700, box(0, 1150)))
        assertNull(gaps.at(1_900, box(0, 1150)))
        // One app has taken the whole screen.
        assertEquals(gap, gaps.at(2_000, box(0, 1150), box(1180, 2340)))
        assertNull(gaps.at(2_100, box(0, 1150), screen))
        assertNull(gaps.at(2_200, box(0, 1150)))
        // The bar was moved.
        assertEquals(gap, gaps.at(3_000, box(0, 1150), box(1180, 2340)))
        assertEquals(box(800, 830), gaps.at(3_100, box(0, 800), box(830, 2340)))
    }

    @Test fun aPageThatPushesAnotherAsideIsNoSplit() {
        for (x in listOf(-900, -540, -300)) assertNull(SplitGap().find(screen, listOf(InkMarks.Box(x, 0, x + 1080, 2340), InkMarks.Box(x + 1080, 0, x + 2160, 2340)), 2.8125f, 0))
        for (y in listOf(-1700, -1170, -600)) assertNull(SplitGap().find(screen, listOf(box(y, y + 2340), box(y + 2340, y + 4680)), 2.8125f, 0))
    }

    @Test fun theKeyboardPushesBothHalvesUp() {
        val gaps = SplitGap()
        assertEquals(box(1156, 1184), gaps.find(screen, listOf(box(0, 1156), box(1184, 2340)), 2.8125f, 0))
        // Android says where the windows would be, or only what is left of them.
        assertEquals(box(756, 784), gaps.find(screen, listOf(box(-400, 756), box(784, 1940)), 2.8125f, 10, 1500))
        assertEquals(box(756, 784), SplitGap().find(screen, listOf(box(0, 756), box(784, 1500)), 2.8125f, 10, 1500))
        // The upper one is almost gone. The halves are still there.
        assertEquals(box(756, 784), gaps.find(screen, listOf(box(0, 200), box(228, 1500)), 2.8125f, 20, 1500))
        assertEquals(box(1156, 1184), gaps.find(screen, listOf(box(0, 1156), box(1184, 2340)), 2.8125f, 30))
        assertNull(gaps.find(screen, listOf(screen), 2.8125f, 40))
    }

    @Test fun aHandleTellsWhereTheBarIs() {
        val lying = InkMarks.Box(0, 0, 2340, 1080)
        assertEquals(box(1103, 1237), SplitGap.along(screen, InkMarks.Box(427, 1103, 652, 1237)))
        assertEquals(box(1100, 1240), SplitGap.along(screen, InkMarks.Box(470, 1100, 610, 1240)))
        assertEquals(InkMarks.Box(1100, 0, 1240, 1080), SplitGap.along(lying, InkMarks.Box(1100, 470, 1240, 610)))
        assertEquals(InkMarks.Box(1160, 0, 1180, 1080), SplitGap.along(lying, InkMarks.Box(1160, 0, 1180, 1080)))
        assertNull(SplitGap.along(screen, screen))
    }

    @Test fun aPointerWaitsWhereThereIsNothingToRead() {
        val half = InkMarks.Box(20, 1200, 1060, 2260)
        val place = Placing.rest(120, half, 500f to 1700f, emptyList()) { 0f }!!
        // Near the last place, but off it.
        assertFalse(place.intersects(InkMarks.Box(440, 1640, 560, 1760)))
        assertTrue(kotlin.math.hypot((place.left + place.right) / 2f - 500, (place.top + place.bottom) / 2f - 1700) < 250)
        // Words everywhere but in the lower right corner.
        val calm = Placing.rest(120, half, 500f to 1700f, emptyList()) { if (it.left > 850 && it.top > 2000) 0f else .4f }!!
        assertTrue(calm.left > 850 && calm.top > 2000)
        // It never leaves its half, and keeps off what Joyride shows itself.
        val note = InkMarks.Box(20, 1200, 1060, 2100)
        assertTrue(Placing.rest(120, half, 500f to 1700f, listOf(note)) { 0f }!!.let { it.top >= 2100 && it.bottom <= 2260 && it.left >= 20 && it.right <= 1060 })
        assertNull(Placing.rest(120, InkMarks.Box(20, 1200, 1060, 1300), null, emptyList()) { 0f })
        assertEquals(540, Placing.rest(120, half, null, emptyList()) { 0f }!!.let { (it.left + it.right) / 2 }, 60)
    }
    private fun assertEquals(expected: Int, actual: Int, off: Int) = assertTrue("$actual", kotlin.math.abs(expected - actual) <= off)
}
