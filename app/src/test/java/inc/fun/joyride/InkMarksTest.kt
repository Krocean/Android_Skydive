package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class InkMarksTest {
    private val top = InkMarks.Box(10, 100, 200, 160)
    private val middle = InkMarks.Box(10, 300, 200, 360)
    private val overlappingTop = InkMarks.Box(50, 120, 250, 180)

    @Test fun marksStayTogetherAndLeaveTogether() {
        val marks = InkMarks<String>()
        assertFalse(marks.over(1_000_000))
        marks.addStroke("arrow", 8_000)
        marks.addCaption("words", top, 9_000)
        assertFalse(marks.over(8_999))
        // A short new mark does not take the others away early.
        marks.addStroke("dot", 8_500)
        assertEquals(9_000L, marks.until)
        assertTrue(marks.over(9_000))
        assertEquals(listOf("arrow", "words", "dot"), marks.items())
        assertTrue(marks.clear())
        assertFalse(marks.clear())
        assertFalse(marks.over(1_000_000))
        // The time of what is gone does not count for what comes next.
        marks.addStroke("next", 3_000)
        assertEquals(3_000L, marks.until)
    }

    @Test fun theNextStepShortensTheStayButNeverLengthensIt() {
        val marks = InkMarks<String>()
        marks.addStroke("ring", 8_000)
        marks.leaveBy(2_000)
        assertEquals(2_000L, marks.until)
        marks.leaveBy(5_000)
        assertEquals(2_000L, marks.until)
    }

    @Test fun newWordsTakeThePlaceOfWhatTheyWouldCoverWhileStrokesStay() {
        val marks = InkMarks<String>(maxCaptions = 2)
        marks.addStroke("pen", 100)
        marks.addCaption("a", top, 100)
        marks.addCaption("a again", overlappingTop, 100)
        marks.addCaption("b", middle, 100)
        assertEquals(listOf("pen", "a again", "b"), marks.items())
        marks.addCaption("c", InkMarks.Box(10, 500, 200, 560), 100)
        assertEquals(listOf("pen", "b", "c"), marks.items())
    }

    @Test fun aFewPointsBecomeARoundRingAndABoxKeepsItsCorners() {
        fun around(points: Int) = FloatArray(2 * points + 2) { i ->
            val turn = 2 * PI * (i / 2) / points
            (500 + 200 * if (i % 2 == 0) cos(turn) else sin(turn)).toFloat()
        }
        val ring = InkStroke.smooth(around(10), 20f)
        val far = (0 until ring.size / 2).map { hypot(ring[2*it] - 500, ring[2*it+1] - 500) }
        assertTrue("$far", far.all { it in 188f..200.5f })
        assertEquals("It closes", 0f, hypot(ring[0] - ring[ring.size-2], ring[1] - ring[ring.size-1]), .01f)
        val box = floatArrayOf(100f, 100f, 300f, 100f, 300f, 200f, 100f, 200f, 100f, 100f)
        val drawn = InkStroke.smooth(box, 20f)
        for (i in box.indices step 2)
            assertTrue((0 until drawn.size / 2).any { abs(drawn[2*it] - box[i]) < .01f && abs(drawn[2*it+1] - box[i+1]) < .01f })
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), InkStroke.smooth(floatArrayOf(1f, 2f, 3f, 4f), 20f), 0f)
    }

    @Test fun aLongDrawingIsDrawnFaster() {
        assertTrue(InkStroke.time(100f, 0) in 150..300)
        assertTrue(InkStroke.time(3_000f, 0) <= 650)
        assertTrue(InkStroke.time(100f, 4_000) < InkStroke.time(100f, 0) / 4)
    }

    @Test fun wordsStandBesideThePointerWhereTheyHideTheLeast() {
        val area = InkMarks.Box(30, 100, 1050, 2300)
        val cursor = InkMarks.Box(490, 990, 620, 1120)
        fun find(avoid: List<InkMarks.Box> = emptyList(), about: Pair<Float, Float>? = 500f to 1000f, room: InkMarks.Box = area, busy: (InkMarks.Box) -> Float) =
            Placing.find(listOf(400 to 100), room, about, cursor.takeIf { about != null }, avoid, 20, busy)
        val plain = find { 0f }
        assertFalse(plain.intersects(cursor))
        assertTrue(hypot((plain.left + plain.right) / 2f - 500, (plain.top + plain.bottom) / 2f - 1000) < 330)
        // Small print everywhere above the pointer and beside it.
        assertTrue(find { if (it.top < 1120) 1f else 0f }.top >= 1120)
        assertTrue(find { if (it.bottom > 990) 1f else 0f }.bottom <= 990)
        val ring = InkMarks.Box(300, 1130, 800, 1400)
        assertFalse(find(listOf(ring)) { 0f }.intersects(ring))
        // The keyboard takes the lower half, and the pointer is just above it.
        assertTrue(find(room = InkMarks.Box(30, 100, 1050, 1130)) { 0f }.bottom <= 1130)
        // Nothing was pointed at: low in the middle, unless that is where the app has something to show.
        val low = find(about = null) { 0f }
        assertEquals(2300, low.bottom)
        assertEquals(540, (low.left + low.right) / 2)
        assertTrue(find(about = null) { if (it.bottom > 2000) 1f else 0f }.bottom <= 2000)
        // Too wide to stand beside the pointer without hiding a small button, so it takes two lines.
        val button = InkMarks.Box(100, 650, 1000, 900)
        val shapes = listOf(700 to 100, 400 to 150)
        fun over(at: InkMarks.Box) = if (at.intersects(button) || at.top > 1090) .1f else 0f
        assertEquals(150, Placing.find(shapes, area, 500f to 1000f, cursor, emptyList(), 20, ::over).let { it.bottom - it.top })
        assertEquals(100, Placing.find(shapes, area, 500f to 1000f, cursor, emptyList(), 20) { 0f }.let { it.bottom - it.top })
    }

    @Test fun aGridKnowsWhereThereIsSomethingToSee() {
        val cells = ByteArray(40 * 40) { i -> (if (i / 40 < 20 && (i % 40 + i / 40) % 2 == 0) 0 else 250).toByte() }
        val grid = Grid(40, 40, cells)
        assertTrue(grid.busy(2, 2, 20, 15) > .9f)
        assertEquals(0f, grid.busy(2, 25, 20, 35), 0f)
        assertEquals(.5f, Grid(40, 40, cells, intArrayOf(0, 0, 40, 40)).busy(2, 2, 20, 15), .001f)
        assertEquals(.5f, grid.busy(50, 50, 60, 60), 0f)
        val hidden = Grid(40, 40, cells, intArrayOf(-3, 5, 4, 9, 38, 38, 60, 60))
        assertTrue(hidden.covered(0, 5) && hidden.covered(3, 8) && hidden.covered(39, 39))
        assertFalse(hidden.covered(4, 5) || hidden.covered(0, 9) || hidden.covered(37, 38) || hidden.covered(60, 60))
    }
}
