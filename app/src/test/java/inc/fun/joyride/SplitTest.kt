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
}
