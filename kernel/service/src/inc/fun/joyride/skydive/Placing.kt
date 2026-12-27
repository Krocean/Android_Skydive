package inc.`fun`.joyride.skydive

import kotlin.math.hypot
import kotlin.math.sqrt

/** Finds the place for words: beside what they are about, and where they hide the least. In screen pixels. */
internal object Placing {
    /**
     * @param about where the cursor points, with [cursor] as the space it takes. Null when nothing was pointed at.
     * @param busy how much there is to see in a box, from 0 for an empty place to 1.
     * @param sizes the shapes the words can take, the best one first.
     * @param gap the distance to keep. */
    fun find(sizes: List<Pair<Int, Int>>, area: InkMarks.Box, about: Pair<Float, Float>?, cursor: InkMarks.Box?,
        avoid: List<InkMarks.Box>, gap: Int, busy: (InkMarks.Box) -> Float): InkMarks.Box {
        val places = ArrayList<Pair<InkMarks.Box, Float>>()
        sizes.distinct().forEachIndexed { i, (width, height) ->
            around(width, height, area, about, cursor, gap).mapTo(places) { (at, far) -> at to far + i * .08f }
        }
        return places.minBy { (at, far) ->
            val hides = (avoid + listOfNotNull(cursor)).count { it.intersects(at) }
            // The root makes one small button under the words count for much more than its share of the area.
            far + 1.8f * sqrt(busy(at)) + 4f * hides
        }.first
    }

    /** Where a pointer waits: near the place it was at, but not on it, and where there is nothing to read.
     * @param from the last place it pointed at. Null when it has not been anywhere yet.
     * @return null when it has no room there. */
    fun rest(side: Int, area: InkMarks.Box, from: Pair<Float, Float>?, avoid: List<InkMarks.Box>, busy: (InkMarks.Box) -> Float): InkMarks.Box? {
        if (area.right - area.left < side || area.bottom - area.top < side) return null
        fun steps(first: Int, last: Int) = (first..last step maxOf(1, side / 2)) + last
        val (x, y) = from ?: ((area.left + area.right) / 2f to (area.top + area.bottom) / 2f)
        val far = hypot((area.right - area.left).toFloat(), (area.bottom - area.top).toFloat())
        val own = from?.let { InkMarks.Box((x - side / 2).toInt(), (y - side / 2).toInt(), (x + side / 2).toInt(), (y + side / 2).toInt()) }
        val off = avoid + listOfNotNull(own)
        return steps(area.top, area.bottom - side).flatMap { top -> steps(area.left, area.right - side).map { left -> InkMarks.Box(left, top, left + side, top + side) } }
            .minBy { at -> hypot((at.left + at.right) / 2 - x, (at.top + at.bottom) / 2 - y) / far + 3f * sqrt(busy(at)) + 4f * off.count { it.intersects(at) } }
    }

    private fun around(width: Int, height: Int, area: InkMarks.Box, about: Pair<Float, Float>?, cursor: InkMarks.Box?, gap: Int):
        List<Pair<InkMarks.Box, Float>> {
        val right = maxOf(area.left, area.right - width)
        val bottom = maxOf(area.top, area.bottom - height)
        fun box(left: Float, top: Float): InkMarks.Box {
            val l = left.toInt().coerceIn(area.left, right)
            val t = top.toInt().coerceIn(area.top, bottom)
            return InkMarks.Box(l, t, l + width, t + height)
        }
        val tall = (area.bottom - area.top).coerceAtLeast(1)
        val places = ArrayList<Pair<InkMarks.Box, Float>>()
        if (about != null && cursor != null) {
            val (x, y) = about
            fun near(left: Float, top: Float) = box(left, top).let {
                places += it to hypot((it.left + it.right) / 2 - x, (it.top + it.bottom) / 2 - y) / (tall * .5f)
            }
            // A third of its height at a time, so that it can slip in between two lines of the app.
            for (step in 0..5) for (left in listOf(x - width / 2, x - gap, x - width + gap)) {
                near(left, (cursor.bottom + gap + step * height / 3).toFloat())
                near(left, (cursor.top - gap - height - step * height / 3).toFloat())
            }
            for (top in listOf(y - height / 2, y - height, y)) {
                near((cursor.right + gap).toFloat(), top)
                near((cursor.left - gap - width).toFloat(), top)
            }
        } else for (step in 0..6) // Low on the screen, where a hand and an eye expect a word.
            places += box((area.left + area.right - width) / 2f, bottom - step * tall / 12f) to step * .06f
        return places
    }
}
