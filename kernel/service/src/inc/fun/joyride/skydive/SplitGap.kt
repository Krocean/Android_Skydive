package inc.`fun`.joyride.skydive

/** Finds the bar between two halves of a split screen from the windows of the apps. Android shows the bar itself to
 * services, but a phone maker may not, or only a handle that does not tell which way the bar lies. Two windows that
 * fill the screen together leave a gap, and the bar is in it. In screen pixels. */
internal class SplitGap {
    private var last: InkMarks.Box? = null
    private var lostAt = 0L

    /** @param windows those of apps, without the ones that float.
     * @param dp how many pixels one dp has.
     * @param floor where the keyboard begins, or the lower edge of the screen. The keyboard pushes both halves up.
     * @return the gap, from one side of the screen to the other, or null when the screen is whole. */
    @Synchronized fun find(screen: InkMarks.Box, windows: List<InkMarks.Box>, dp: Float, now: Long, floor: Int = screen.bottom): InkMarks.Box? {
        between(screen, windows, dp, floor)?.let { last = it; lostAt = 0; return it }
        val gap = last ?: return null
        // Windows slide and grow while an app goes from page to page. The halves stay where they are
        // for as long as nothing lies over both of them.
        val edge = (EDGE * dp).toInt()
        val flat = gap.right - gap.left > gap.bottom - gap.top
        fun InkMarks.Box.from() = if (flat) top else left
        fun InkMarks.Box.to() = if (flat) bottom else right
        val seen = windows.filter { it.intersects(screen) }
        if (gap.from() >= screen.from() && gap.to() <= screen.to() && seen.isNotEmpty() &&
            seen.none { it.from() < gap.from() - edge && it.to() > gap.to() + edge && (it.to() - it.from()) * 4 > (screen.to() - screen.from()) * 3 }) {
            fun middle(it: InkMarks.Box) = (maxOf(it.from(), screen.from()) + minOf(it.to(), screen.to())) / 2
            if (seen.any { middle(it) < gap.from() } && seen.any { middle(it) > gap.to() }) { lostAt = 0; return gap }
            // One of them has no window yet.
            if (lostAt == 0L) lostAt = now
            if (now - lostAt < WAIT_MS) return gap
        }
        last = null
        lostAt = 0
        return null
    }

    private fun between(screen: InkMarks.Box, windows: List<InkMarks.Box>, dp: Float, floor: Int): InkMarks.Box? {
        val rim = (RIM * dp).toInt()
        val gap = -(8 * dp).toInt()..(GAP * dp).toInt()
        val least = (LEAST * dp).toInt()
        val side = (SIDE * dp).toInt()
        fun wide(it: InkMarks.Box) = it.left <= screen.left + side && it.right >= screen.right - side
        fun tall(it: InkMarks.Box) = it.top <= screen.top + rim && it.bottom >= floor - rim
        // Together they are as large as the screen. When one page pushes the other aside, the two are larger.
        fun full(a: InkMarks.Box, b: InkMarks.Box) = kotlin.math.abs(b.bottom - a.top - (screen.bottom - screen.top)) <= 2 * rim ||
            a.top >= screen.top - rim && kotlin.math.abs(b.bottom - floor) <= rim
        for (a in windows) for (b in windows) {
            if (wide(a) && wide(b) && a.top <= screen.top + rim && full(a, b) && b.top - a.bottom in gap &&
                minOf(a.bottom - a.top, b.bottom - b.top) >= least)
                return InkMarks.Box(screen.left, minOf(a.bottom, b.top), screen.right, maxOf(a.bottom, b.top))
            if (tall(a) && tall(b) && a.left in screen.left - side..screen.left + rim && b.right in screen.right - rim..screen.right + side &&
                b.left - a.right in gap && minOf(a.right - a.left, b.right - b.left) >= least)
                return InkMarks.Box(minOf(a.right, b.left), screen.top, maxOf(a.right, b.left), screen.bottom)
        }
        return null
    }

    companion object {
        /** The system's bars and rounded corners take this much from a half. */
        private const val RIM = 64f
        private const val SIDE = 24f
        private const val GAP = 48f
        private const val EDGE = 40f
        /** What is left of an app at the edge of the screen is no half to work in. */
        private const val LEAST = 120f
        private const val WAIT_MS = 1_500L

        /** The bar that a handle belongs to, while the windows do not tell. Null for one as large as the screen. */
        fun along(screen: InkMarks.Box, handle: InkMarks.Box): InkMarks.Box? {
            val width = handle.right - handle.left; val height = handle.bottom - handle.top
            val wide = screen.right - screen.left; val tall = screen.bottom - screen.top
            if (width > wide / 2 && height > tall / 2) return null
            // A handle as wide as it is tall says nothing. A phone held upright has one app above the other.
            val flat = if (kotlin.math.abs(width - height) * 4 > maxOf(width, height)) width > height else tall > wide
            return if (flat) InkMarks.Box(screen.left, handle.top, screen.right, handle.bottom) else InkMarks.Box(handle.left, screen.top, handle.right, screen.bottom)
        }
    }
}
