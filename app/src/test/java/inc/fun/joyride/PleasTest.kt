package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class PleasTest {
    private fun first(times: List<Long>, wanted: (Int) -> Boolean): Long? {
        val pleas = Pleas()
        return times.filterIndexed { i, at -> pleas.hopeless(at, wanted(i)) }.firstOrNull()
    }
    // A still screen: four pictures at once, then one a second.
    private val still = listOf(0L, 100, 300, 700) + (1..30).map { 700L + it * 1000 }
    private val moving = (0..900).map { it * 33L }

    @Test fun aStillPictureNobodyCanDecodeIsNoticedWithinFiveSeconds() {
        assertTrue(first(still) { true }!! <= 5_000)
    }

    @Test fun aMovingPictureNobodyCanDecodeIsNoticedWithinFiveSeconds() {
        // WebRTC passes on a request every 300 ms.
        assertTrue(first(moving) { it % 9 == 0 }!! <= 5_000)
    }

    @Test fun aStartAndALossNowAndThenAreNotEnough() {
        assertNull(first(still) { it == 0 })
        assertNull(first(still) { it == 0 || it % 4 == 1 })
        assertNull(first(moving) { it % 60 == 0 })
        // A burst of loss right at the start, over within a second.
        assertNull(first(still) { it < 4 })
    }
}
