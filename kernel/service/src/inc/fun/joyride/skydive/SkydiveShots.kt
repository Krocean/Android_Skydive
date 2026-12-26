package inc.`fun`.joyride.skydive

import kotlin.math.abs

/** A small grey copy of one captured picture. [cover] lists the boxes, in cells,
 * where Joyride's own cursor or messages hid the app: left, top, right, bottom. */
internal class Grid(val width: Int, val height: Int, val cells: ByteArray, val cover: IntArray = IntArray(0)) {
    // Drawings cover many small boxes. Look each cell up instead of going through all of them.
    private val hidden by lazy(LazyThreadSafetyMode.PUBLICATION) {
        java.util.BitSet(width * height).apply {
            for (i in cover.indices step 4) {
                val l = cover[i].coerceIn(0, width); val r = cover[i+2].coerceIn(l, width)
                for (row in cover[i+1].coerceAtLeast(0) until cover[i+3].coerceAtMost(height)) set(row * width + l, row * width + r)
            }
        }
    }
    fun covered(column: Int, row: Int) = cover.isNotEmpty() && column in 0 until width && row in 0 until height && hidden.get(row * width + column)

    /** The cells hidden here, for loops over a whole picture. Null when there are none. */
    private fun veil() = if (cover.isEmpty()) null else hidden

    /** How much there is to see in a box: 0 for a plain area, 1 for a page full of small print. What is hidden counts as half. */
    fun busy(left: Int, top: Int, right: Int, bottom: Int): Float {
        val l = left.coerceIn(0, width); val r = right.coerceIn(l, width)
        val t = top.coerceIn(0, height); val b = bottom.coerceIn(t, height)
        if (r == l || b == t) return .5f
        var sum = 0f
        fun shade(column: Int, row: Int) = cells[row.coerceAtMost(height - 1) * width + column.coerceAtMost(width - 1)].toInt() and 255
        for (row in t until b) for (column in l until r)
            sum += if (covered(column, row)) .5f else {
                val here = shade(column, row)
                minOf(1f, (abs(here - shade(column + 1, row)) + abs(here - shade(column, row + 1))) / 64f)
            }
        return sum / ((r - l) * (b - t))
    }

    /** The share of cells that changed in a box, or null when too little of it can be seen in both. */
    fun changed(other: Grid, left: Int, top: Int, right: Int, bottom: Int, spread: IntArray? = null): Float? {
        if (width != other.width || height != other.height) return 1f
        val l = left.coerceIn(0, width); val r = right.coerceIn(l, width)
        val t = top.coerceIn(0, height); val b = bottom.coerceIn(t, height)
        var seen = 0
        var different = 0
        val mine = veil(); val theirs = other.veil(); val old = other.cells
        for (row in t until b) for (column in l until r) {
            val at = row * width + column
            if (mine != null && mine.get(at) || theirs != null && theirs.get(at)) continue
            seen++
            if (abs((cells[at].toInt() and 255) - (old[at].toInt() and 255)) <= SHADE) continue
            different++
            if (spread != null) {
                spread[0] = minOf(spread[0], column); spread[1] = minOf(spread[1], row)
                spread[2] = maxOf(spread[2], column); spread[3] = maxOf(spread[3], row)
                spread[4]++
            }
        }
        return if (seen == 0 || seen * 5 < (r - l) * (b - t)) null else different.toFloat() / seen
    }

    /** The largest difference in shade in a box. */
    fun contrast(other: Grid, left: Int, top: Int, right: Int, bottom: Int): Int {
        if (width != other.width || height != other.height) return 255
        var most = 0
        val mine = veil(); val theirs = other.veil(); val old = other.cells
        for (row in top.coerceAtLeast(0) until bottom.coerceAtMost(height)) for (column in left.coerceAtLeast(0) until right.coerceAtMost(width)) {
            val at = row * width + column
            if (mine != null && mine.get(at) || theirs != null && theirs.get(at)) continue
            most = maxOf(most, abs((cells[at].toInt() and 255) - (old[at].toInt() and 255)))
        }
        return most
    }

    companion object {
        const val SHADE = 14
        /** One cell stands for this many pixels of the picture in each direction. */
        const val SIZE = 8
    }
}

/** One picture the model may answer. [at] is when the display was read, not when it was sent. */
internal class Shot(val at: Long, val scene: Long, val grid: Grid?)

internal enum class Spot { SAME, CHANGED, MOVING, UNKNOWN }

/** The last ten seconds of pictures, by the timestamp the model names them with. */
internal class Shots(private val limit: Int = 300) {
    private val sent = LinkedHashMap<Long, Shot>()
    @Volatile var latest: Shot? = null
        private set
    /** When the app last drew something, leaving out Joyride's own cursor. */
    @Volatile var changedAt = 0L
        private set

    /** The part of the height that is status bar. Its clocks tick, and are not the app. */
    @Volatile var bar = 0f

    /** @return whether the app's own pixels differ from the picture before. */
    fun captured(shot: Shot, now: Long = shot.at): Boolean {
        val before = latest
        latest = shot
        val since = waiting
        if (since > 0 && now > since) {
            if (now - since > FORGOTTEN_MS) waiting = 0
            else if (answered(shot)) { lag = maxOf(now - since, lag * 3 / 4); waiting = 0 }
        }
        return moved(before?.grid, shot.grid).also { if (it) changedAt = shot.at }
    }

    fun sent(stamp: Long, shot: Shot) = synchronized(sent) {
        sent[stamp] = shot
        if (sent.size > limit) sent.remove(sent.keys.first())
    }

    operator fun get(stamp: Long): Shot? = synchronized(sent) { sent[stamp] }

    private fun top(grid: Grid) = kotlin.math.ceil(bar * grid.height).toInt()

    // Three cells of noise are nothing. The clocks in the status bar are not the app.
    private fun moved(before: Grid?, now: Grid?) = before == null || now == null ||
        (now.changed(before, 0, top(now), now.width, now.height) ?: 1f) * now.width * (now.height - top(now)) > 3f

    /** Whether the app looks now as it did in an earlier picture. */
    fun still(before: Grid?) = !moved(before, latest?.grid)

    // The screen as it was when the model last touched it.
    @Volatile private var start: Grid? = null
    fun touched(now: Long = 0) { start = latest?.grid; waiting = now }

    /** When an input went in that nothing has answered yet. */
    @Volatile private var waiting = 0L
    /** How long the slowest of the last answers took to arrive here. */
    @Volatile private var lag = 0L
    /** After this long, an app that shows nothing has nothing to show. A busy phone brings its pictures late,
     * and a press on the old one could land on something new. */
    val patience get() = (3 * lag).coerceIn(PATIENCE_MS, 2_500L)

    /** Whether a picture, or the screen now, shows something else than before the last input. A control
     * that only lights up has felt the finger. The app has not answered yet. */
    fun answered(shot: Shot? = latest): Boolean {
        val before = start ?: return false
        val now = shot?.grid ?: return false
        return moved(before, now) && before.contrast(now, 0, top(now), now.width, now.height) > FAINT
    }

    /** Does the place the model pointed at still look as it did in its picture? */
    fun compare(shot: Shot, column: Int, row: Int, radius: Int, touchedAt: Long = 0): Spot {
        val then = shot.grid ?: return Spot.UNKNOWN
        val now = latest?.grid ?: return Spot.UNKNOWN
        fun differs(a: Grid, b: Grid): Boolean? {
            val spread = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1, 0)
            val near = a.changed(b, column - radius, row - radius, column + radius + 1, row + radius + 1, spread) ?: return null
            // One digit of a label is only a few cells. A thin upright line is the blinking text cursor.
            val caret = spread[2] - spread[0] < 2 && spread[3] - spread[1] > 2
            if (spread[4] >= FEW && !caret) return true
            // A row can scroll under an empty part of itself. Its label shows further along the line.
            val line = a.changed(b, 0, row - radius, a.width, row + radius + 1) ?: 0f
            return near > NEAR || line > LINE
        }
        val changed = differs(then, now)
        if (changed == null) {
            // Joyride's own cursor lay on the place in one of the two. If it was in the model's picture, the
            // place may still look as it did in the last one where it could be seen.
            val clear = synchronized(sent) { sent.values.lastOrNull { it.at <= shot.at && it.grid != null && differs(it.grid, now) != null } }
            return if (clear != null && differs(clear.grid!!, now) == false) Spot.SAME else Spot.UNKNOWN
        }
        if (!changed) return Spot.SAME
        // A control lights up for a moment when it is pressed. A picture taken just then differs from
        // now, but the place looks as it did before the press.
        if (shot.at - touchedAt in 0..FLASH_MS && then.contrast(now, 0, row - radius, then.width, row + radius + 1) <= FAINT) {
            val old = synchronized(sent) { sent.values.lastOrNull { it.at < touchedAt } }?.grid
            if (old != null && differs(old, now) == false) return Spot.SAME
        }
        // A video was already moving when the model looked at it, and still is. A page that was
        // loading then and has settled since is another page.
        fun moving(until: Long, last: Grid) = synchronized(sent) { sent.values.filter { it.at < until - 100 && it.at > until - 800 } }
            .count { it.grid != null && differs(it.grid, last) == true } >= 2
        return if (moving(shot.at, then) && moving(latest!!.at, now)) Spot.MOVING else Spot.CHANGED
    }

    /** Between two quick taps on one place only a highlight may appear there, not something new. */
    fun lit(shot: Shot, column: Int, row: Int, radius: Int): Boolean {
        val now = latest?.grid ?: return true
        return (shot.grid ?: return true).contrast(now, column - radius, row - radius, column + radius + 1, row + radius + 1) <= FAINT
    }

    private companion object {
        const val NEAR = .08f
        const val LINE = .03f
        const val FEW = 4
        const val FLASH_MS = 300L
        const val FAINT = 80
        const val PATIENCE_MS = 1_100L
        const val FORGOTTEN_MS = 3_000L
    }
}
