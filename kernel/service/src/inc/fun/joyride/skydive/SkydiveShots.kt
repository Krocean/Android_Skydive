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

    /** Whether the things around a place lie further up or down than before: something came in above them, or they
     * scrolled. Every row of a list may have the same button, and then the place itself looks as it did.
     * @param box the part of the screen they can move in: left, top, right, bottom. */
    fun slid(before: Grid, box: IntArray, column: Int, row: Int, radius: Int): Boolean {
        if (width != before.width || height != before.height) return true
        val (l, t, r, b) = box
        val old = before.cells; val mine = veil(); val theirs = before.veil()
        fun shade(cells: ByteArray, at: Int) = cells[at].toInt() and 255
        // Only what stands out can be found again. Those at the place itself come first.
        val marks = IntArray((r - l).coerceAtLeast(0) * (AROUND * 2 * radius + 1))
        var count = 0
        var own = 0
        fun gather(y: Int, x: Int): Boolean {
            val at = y * width + x
            if (theirs != null && theirs.get(at)) return false
            if (abs(shade(old, at) - shade(old, if (x + 1 < width) at + 1 else at)) <= SHADE &&
                abs(shade(old, at) - shade(old, if (y + 1 < height) at + width else at)) <= SHADE) return false
            marks[count++] = at
            return true
        }
        val rows = maxOf(t, row - AROUND * radius, 0)..minOf(b - 1, row + AROUND * radius, height - 1)
        val columns = maxOf(l, 0) until minOf(r, width)
        fun near(y: Int, x: Int) = abs(y - row) <= radius && abs(x - column) <= radius
        for (y in rows) for (x in columns) if (near(y, x) && gather(y, x)) own++
        for (y in rows) for (x in columns) if (!near(y, x)) gather(y, x)
        /** How many of them are not there when everything lies this much lower. Stops counting at [most]. */
        fun missing(by: Int, first: Int, last: Int, most: Int): Int {
            var n = 0
            for (i in first until last) {
                val at = marks[i] + by * width
                if (at < t * width || at >= b * width) n++
                else if ((mine == null || !mine.get(at)) && abs(shade(old, marks[i]) - shade(cells, at)) > SHADE) n++
                if (n > most) return n
            }
            return n
        }
        val here = missing(0, 0, count, count)
        if (here < MOVED || here * 6 < count) return false
        val most = here * 2 / 5
        fun fits(by: Int) = missing(by, 0, own, own * 2 / 5) <= own * 2 / 5 && missing(by, 0, count, most) <= most
        return (3..FAR).any { fits(it) || fits(-it) }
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
        private const val AROUND = 3
        private const val MOVED = 16
        private const val FAR = 100
        /** One cell stands for this many pixels of the picture in each direction. */
        const val SIZE = 8
    }
}

/** One picture the model may answer. [at] is when the display was read, not when it was sent. */
internal class Shot(val at: Long, val scene: Long, val grid: Grid?)

internal enum class Spot { SAME, CHANGED, MOVING, UNKNOWN }

/** The last pictures, by the timestamp the model names them with.
 * @param limit thirty seconds of a film. A model that thinks deeply answers by the one it saw when it began, and the script
 * keeps as many. Each takes about 31 KB. */
internal class Shots(private val limit: Int = 900) {
    private val sent = LinkedHashMap<Long, Shot>()
    @Volatile var latest: Shot? = null
        private set
    /** A part of the screen that the model works in by itself: all of it, or one half of a split screen.
     * In shares of the width and the height. */
    inner class Part(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
        /** When the app last drew something here, leaving out Joyride's own cursor. */
        @Volatile var changedAt = 0L
            private set
        // This part as it was when the model last touched it.
        @Volatile private var start: Grid? = null
        /** When an input went in that nothing has answered yet. */
        @Volatile private var waiting = 0L
        /** How long the slowest of the last answers took to arrive here. */
        @Volatile private var lag = 0L

        internal fun box(grid: Grid) = intArrayOf((left * grid.width).toInt(), maxOf(top(grid), (top * grid.height).toInt()),
            (right * grid.width).toInt(), (bottom * grid.height).toInt())
        // Three cells of noise are nothing. The clocks in the status bar are not the app.
        private fun moved(before: Grid?, now: Grid?): Boolean {
            if (before == null || now == null) return true
            val (l, t, r, b) = box(now)
            return (now.changed(before, l, t, r, b) ?: 1f) * (r - l) * (b - t) > 3f
        }

        fun captured(before: Grid?, shot: Shot, now: Long): Boolean {
            val since = waiting
            if (since > 0 && now > since) {
                if (now - since > FORGOTTEN_MS) waiting = 0
                else if (answered(shot)) { lag = maxOf(now - since, lag * 3 / 4); waiting = 0 }
            }
            return moved(before, shot.grid).also { if (it) changedAt = shot.at }
        }

        fun touched(now: Long = 0) { start = latest?.grid; waiting = now }

        /** Whether this part looks now as it did in an earlier picture. */
        fun still(before: Grid?) = !moved(before, latest?.grid)

        /** After this long, an app that shows nothing has nothing to show. A busy phone brings its pictures late,
         * and a press on the old one could land on something new. */
        val patience get() = (3 * lag).coerceIn(PATIENCE_MS, 2_500L)

        /** Whether a picture, or the screen now, shows something else than before the last input. A control
         * that only lights up has felt the finger. The app has not answered yet. */
        fun answered(shot: Shot? = latest): Boolean {
            val before = start ?: return false
            val now = shot?.grid ?: return false
            val (l, t, r, b) = box(now)
            return moved(before, now) && before.contrast(now, l, t, r, b) > FAINT
        }
    }
    val whole = Part()
    /** The halves of a split screen. */
    @Volatile var halves: List<Part> = emptyList()
        private set

    /** @param boxes left, top, right and bottom of each half as shares of the screen. */
    fun split(boxes: List<FloatArray>) {
        if (boxes.size != halves.size || boxes.indices.any { i -> val (l, t, r, b) = boxes[i]; halves[i].let { it.left != l || it.top != t || it.right != r || it.bottom != b } })
            halves = boxes.map { (l, t, r, b) -> Part(l, t, r, b) }
    }

    val changedAt get() = whole.changedAt
    val patience get() = whole.patience
    fun touched(now: Long = 0) { whole.touched(now); for (half in halves) half.touched(now) }
    fun still(before: Grid?) = whole.still(before)
    fun answered(shot: Shot? = latest) = whole.answered(shot)

    /** The part of the height that is status bar. Its clocks tick, and are not the app. */
    @Volatile var bar = 0f

    /** @return whether the app's own pixels differ from the picture before. */
    fun captured(shot: Shot, now: Long = shot.at): Boolean {
        val before = latest
        latest = shot
        for (half in halves) half.captured(before?.grid, shot, now)
        return whole.captured(before?.grid, shot, now)
    }

    /** Pictures that steps still wait with. They stay, however many come after them. */
    @Volatile var kept: Set<Long> = emptySet()

    fun sent(stamp: Long, shot: Shot) = synchronized(sent) {
        sent[stamp] = shot
        while (sent.size > limit + kept.size) sent.remove(sent.keys.firstOrNull { it !in kept } ?: break)
    }

    operator fun get(stamp: Long): Shot? = synchronized(sent) { sent[stamp] }

    private fun top(grid: Grid) = kotlin.math.ceil(bar * grid.height).toInt()

    /** Does the place the model pointed at still look as it did in its picture? */
    fun compare(shot: Shot, column: Int, row: Int, radius: Int, touchedAt: Long = 0, part: Part = whole): Spot {
        val then = shot.grid ?: return Spot.UNKNOWN
        val now = latest?.grid ?: return Spot.UNKNOWN
        fun differs(a: Grid, b: Grid): Boolean? {
            // A scroll bar at the edge comes and goes by itself. What is beyond the half belongs to somebody else.
            val left = (part.left * a.width).toInt() + EDGE; val right = (part.right * a.width).toInt() - EDGE
            val top = (part.top * a.height).toInt(); val bottom = (part.bottom * a.height).toInt()
            var spread = IntArray(0)
            fun around(by: Int): Float? {
                spread = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1, 0)
                return a.changed(b, maxOf(left, column - by), maxOf(top, row - by), minOf(right, column + by + 1), minOf(bottom, row + by + 1), spread)
            }
            // On a split screen a pointer waits in each half, and it may have waited here. What lies around it tells.
            val near = around(radius) ?: (if (part === whole) null else around(2 * radius)) ?: return null
            // One digit of a label is only a few cells. A thin upright line is the blinking text cursor.
            val caret = spread[2] - spread[0] < 2 && spread[3] - spread[1] > 2
            if (spread[4] >= FEW && !caret) return true
            // A row can scroll under an empty part of itself. Its label shows further along the line. A name of
            // two or three letters is some twenty cells, and one digit of a clock less than ten.
            val along = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1, 0)
            a.changed(b, left, maxOf(top, row - radius), right, minOf(bottom, row + radius + 1), along)
            return near > NEAR || along[4] > LINE || b.slid(a, part.box(b), column, row, radius)
        }
        val changed = differs(then, now)
        if (changed == null) {
            // Joyride's own cursor lay on the place in one of the two. If it was in the model's picture, the
            // place may still look as it did in the last one where it could be seen.
            // It is among the newest, so begin there. The encoder needs the lock meanwhile.
            val clear = synchronized(sent) { sent.values.toList() }.asReversed().firstOrNull { it.at <= shot.at && it.grid != null && differs(it.grid, now) != null }
            return if (clear != null && differs(clear.grid!!, now) == false) Spot.SAME else Spot.UNKNOWN
        }
        if (!changed) return Spot.SAME
        // A control lights up for a moment when it is pressed. A picture taken just then differs from
        // now, but the place looks as it did before the press.
        if (shot.at - touchedAt in 0..FLASH_MS && then.contrast(now, (part.left * then.width).toInt(), maxOf((part.top * then.height).toInt(), row - radius),
                (part.right * then.width).toInt(), minOf((part.bottom * then.height).toInt(), row + radius + 1)) <= FAINT) {
            val old = synchronized(sent) { sent.values.lastOrNull { it.at < touchedAt } }?.grid
            if (old != null && differs(old, now) == false) return Spot.SAME
        }
        // A video was already moving when the model looked at it, and still is. A page that was
        // loading then and has settled since is another page. So is one that jumped once.
        fun moving(until: Long, last: Grid): Boolean {
            val film = synchronized(sent) { sent.values.filter { it.at < until && it.at > until - 800 } }.mapNotNull { it.grid } + last
            val steps = film.zipWithNext().count { (a, b) -> differs(a, b) == true }
            return steps >= 2 && steps * 2 > film.size - 1
        }
        return if (moving(shot.at, then) && moving(latest!!.at, now)) Spot.MOVING else Spot.CHANGED
    }

    /** Whether anything has changed around a place, as far as it can be seen. Joyride's own cursor may lie on most of it by now. */
    fun stirred(before: Grid?, column: Int, row: Int, radius: Int, part: Part = whole): Boolean {
        val now = latest?.grid
        if (before == null || now == null) return true
        val (l, t, r, b) = part.box(now)
        val spread = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1, 0)
        now.changed(before, maxOf(l + EDGE, column - radius), maxOf(t, row - radius), minOf(r - EDGE, column + radius + 1), minOf(b, row + radius + 1), spread)
        return spread[4] >= FEW
    }

    /** Between two quick taps on one place only a highlight may appear there, not something new. */
    fun lit(shot: Shot, column: Int, row: Int, radius: Int): Boolean {
        val now = latest?.grid ?: return true
        return (shot.grid ?: return true).contrast(now, column - radius, row - radius, column + radius + 1, row + radius + 1) <= FAINT
    }

    private companion object {
        const val NEAR = .08f
        const val LINE = 18
        const val EDGE = 2
        const val FEW = 4
        const val FLASH_MS = 300L
        const val FAINT = 80
        const val PATIENCE_MS = 1_100L
        const val FORGOTTEN_MS = 3_000L
    }
}
