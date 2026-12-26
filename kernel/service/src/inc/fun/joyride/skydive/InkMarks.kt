package inc.`fun`.joyride.skydive

/** What the model has drawn. Marks belong together: each new one keeps them all, and they leave together. */
internal class InkMarks<T>(private val maxCaptions: Int = 8, private val maxMarks: Int = 64) {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun intersects(other: Box) =
            left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    private data class Entry<T>(val value: T, val box: Box?)

    private val entries = ArrayDeque<Entry<T>>()
    /** When they leave. */
    var until = Long.MAX_VALUE
        private set

    val size get() = entries.size

    fun forEach(action: (T) -> Unit) {
        for (entry in entries) action(entry.value)
    }

    fun items(): List<T> = entries.map { it.value }

    fun clear(): Boolean {
        until = Long.MAX_VALUE
        if (entries.isEmpty()) return false
        entries.clear()
        return true
    }

    fun over(now: Long) = entries.isNotEmpty() && now >= until

    /** Something else goes on now. */
    fun leaveBy(time: Long) { until = minOf(until, time) }

    fun addStroke(value: T, keepUntil: Long) = add(Entry(value, null), keepUntil)

    /** New words take the place of what they would cover. */
    fun addCaption(value: T, box: Box, keepUntil: Long) {
        entries.removeAll { it.box != null && it.box.intersects(box) }
        while (entries.count { it.box != null } >= maxCaptions) entries.removeAt(entries.indexOfFirst { it.box != null })
        add(Entry(value, box), keepUntil)
    }

    private fun add(entry: Entry<T>, keepUntil: Long) {
        until = if (entries.isEmpty() || until == Long.MAX_VALUE) keepUntil else maxOf(until, keepUntil)
        while (entries.size >= maxMarks) entries.removeFirst()
        entries.addLast(entry)
    }
}

/** The way a hand would draw the points a model names. */
internal object InkStroke {
    /** Round between the points, but keep real corners. x, y, x, y … */
    fun smooth(xy: FloatArray, close: Float): FloatArray {
        val n = xy.size / 2
        if (n < 3) return xy
        fun x(i: Int) = xy[2 * i]
        fun y(i: Int) = xy[2 * i + 1]
        val out = ArrayList<Float>(n * 8)
        fun to(px: Float, py: Float) { out += px; out += py }
        fun corner(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Boolean {
            val (ux, uy) = bx - ax to by - ay
            val (vx, vy) = cx - bx to cy - by
            val size = kotlin.math.hypot(ux, uy) * kotlin.math.hypot(vx, vy)
            return size > 0 && (ux * vx + uy * vy) / size < CORNER
        }
        fun bend(fromX: Float, fromY: Float, atX: Float, atY: Float, toX: Float, toY: Float) {
            for (step in 1..STEPS) {
                val t = step / STEPS.toFloat()
                val s = 1 - t
                to(s * s * fromX + 2 * s * t * atX + t * t * toX, s * s * fromY + 2 * s * t * atY + t * t * toY)
            }
        }
        // A ring that ends where it began has no corner there either.
        val ring = n > 4 && kotlin.math.hypot(x(0) - x(n-1), y(0) - y(n-1)) <= close &&
            !corner(x(n-2), y(n-2), x(0), y(0), x(1), y(1))
        var fromX = if (ring) (x(0) + x(1)) / 2 else x(0)
        var fromY = if (ring) (y(0) + y(1)) / 2 else y(0)
        to(fromX, fromY)
        for (i in 1..n - 2) {
            val midX = (x(i) + x(i+1)) / 2
            val midY = (y(i) + y(i+1)) / 2
            if (corner(x(i-1), y(i-1), x(i), y(i), x(i+1), y(i+1))) { to(x(i), y(i)); to(midX, midY) }
            else bend(fromX, fromY, x(i), y(i), midX, midY)
            fromX = midX
            fromY = midY
        }
        if (ring) bend(fromX, fromY, x(n-1), y(n-1), out[0], out[1]) else to(x(n-1), y(n-1))
        return out.toFloatArray()
    }

    /** How long a hand takes, for a line this long in dp. A long queue is drawn faster. */
    fun time(length: Float, waiting: Long) = ((120 + length * .9f).coerceAtMost(650f) / (1 + waiting / 800f)).toLong()

    private const val STEPS = 6
    /** The cosine of 65 degrees. Eight points around a circle turn by 45, a box by 90. */
    private const val CORNER = .42f
}
