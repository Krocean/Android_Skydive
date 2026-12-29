package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.skydive.Fingers.Piece
import inc.`fun`.joyride.skydive.Fingers.Slice
import inc.`fun`.joyride.skydive.Fingers.Stop

/** Finds out whether Android still takes touches, and puts it right when it does not.
 *
 * Android 15 and later count the fingers of all services together. A gesture that is cancelled ends in an event about
 * one finger. If two are down, or one with another number, Android refuses that event, and then every touch of any app
 * that does not fit the fingers it still counts, until the phone starts again. A second finger that joins one it does
 * not count can even stop the whole system.
 *
 * So after anything that can lead there, a touch on Autofriend's own pixel in the corner comes first. If it arrives, no
 * finger is left. If not, gestures follow that do no harm whatever Android counts, each with that touch after it:
 * - Some are cancelled long before their second finger comes. The event that ends them has the number that finger would
 *   have had. That takes a single one away.
 * - Now two are left, if any. Android refuses everything until the same two do something together.
 *
 * Something may lie over the pixel. Then there is no telling, and only what may have been left by these fingers is put
 * right. */
internal class Mender(private val checks: Boolean) {
    /** A finger that Android may still count, and where it can go without doing anything. */
    class Left(val id: Int, val x: Int, val y: Int)

    /** The next touch has to wait. */
    var doubt = checks
        private set
    /** Nothing has helped. */
    var failed = false
        private set
    /** When to look again. */
    var wake = Long.MAX_VALUE
        private set
    private var known = emptyList<List<Left>>()
    private val rounds = ArrayDeque<List<Slice>>()
    private val todo = ArrayDeque<Slice>()
    private var probe: Slice? = null
    private var last: Slice? = null
    private var arrived = false
    private var until = 0L
    /** The pixel has felt a touch before. */
    private var proven = false
    /** It has felt nothing, whatever was tried. */
    var blind = false
        private set

    init { begin() }

    /** @param left fingers that may be left: one alone, or two of which the first stays longer. */
    fun ask(left: List<List<Left>> = emptyList()) {
        if (!checks || blind && left.isEmpty()) return
        if (!doubt || left.isNotEmpty()) known = left
        doubt = true
        begin()
    }

    /** Nothing can be felt, and it is quiet now. What was put right beside the user's finger may have left another one. */
    fun again() {
        known = known + listOf(listOf(Left(0, 0, 0)))
        doubt = true
        begin()
    }

    private fun begin() {
        rounds.clear()
        todo.clear()
        probe = null
        // On some versions, a finger of the user that is down makes all numbers one higher.
        val left = (0..1).flatMap { more -> known.map { all -> all.map { Left(minOf(it.id + more, LAST), it.x, it.y) } } }
        // The first of these puts down a finger itself. The last one takes that away.
        rounds += (if (blind) (left.flatten().map { it.id } + 0).distinct().sortedDescending() else LAST downTo 0).flatMap(::single)
        val pairs = left.filter { it.size > 1 && it[0].id < it[1].id }
        if (blind) rounds += pairs.map { it[0].id }.distinct().map(::any)
        else { rounds += pairs.map { (a, b) -> pair(a, b) }; rounds += (0 until LAST).map(::any) }
    }

    /** The pixel has felt a touch. */
    fun arrived() { arrived = true; proven = true; blind = false }

    /** @param idle everything that was sent has been reported.
     * @return what to send now, or null. */
    fun next(now: Long, idle: Boolean): Slice? {
        wake = Long.MAX_VALUE
        failed = false
        if (!doubt || !idle && last?.never != true) return null
        if (todo.isEmpty()) {
            val asked = probe
            if (asked == null && !blind) { arrived = false; todo += tap().also { probe = it } }
            else if (asked != null && arrived) { doubt = false; return null }
            else if (asked != null && now < until) { wake = until; return null }
            else {
                val round = rounds.removeFirstOrNull()
                if (round == null) {
                    if (proven) { proven = false; failed = true; begin() } else { doubt = false; blind = true }
                    return null
                }
                probe = null
                todo += round
            }
        }
        return todo.removeFirst().also { last = it }
    }

    /** @return false when somebody else came in between. */
    fun report(slice: Slice, ok: Boolean, now: Long): Boolean {
        if (slice === probe) until = now + ARRIVES_MS
        return (ok || slice.ends || slice.never).also { if (!it) begin() }
    }

    private companion object {
        /** From Android to the app's window. */
        const val ARRIVES_MS = 150L
        const val LATER_MS = 2_000L
        /** Android has no more numbers. */
        const val LAST = 10

        fun finger() = Finger(Fingers.MENDER, 0, 0, emptyList(), binds = 0)
        /** One that comes and goes. */
        fun short(start: Long, end: Long, x: Int = 0, y: Int = 0) = Piece(finger(), x, y, start, listOf(Stop(x, y, end)), lands = true, lifts = true)
        fun comes(one: Finger, start: Long, end: Long, x: Int = 0, y: Int = 0) = Piece(one, x, y, start, listOf(Stop(x, y, end)), lands = true, lifts = false)
        fun stays(one: Finger, end: Long, x: Int = 0, y: Int = 0, way: Int = 0) = Piece(one, x, y, 0, listOf(Stop(x + way, y, end)), lands = false, lifts = false)
        fun goes(one: Finger, end: Long) = Piece(one, 0, 0, 0, listOf(Stop(0, 0, end)), lands = false, lifts = true)
        fun tap() = Slice(listOf(short(0, 1)))
        fun end() = Slice(listOf(goes(finger(), 1)), ends = true)

        /** The event that ends this is about a finger with this number. */
        fun single(id: Int): List<Slice> {
            val first = finger()
            val end = LATER_MS + id + 2
            return listOfNotNull(Slice(listOf(comes(first, 0, 1))), if (id == 0) null else Slice(listOf(goes(first, end)) +
                (1 until id).map { short(LATER_MS + it, end) } + comes(finger(), LATER_MS + id, end), never = true), end())
        }

        /** The second one leaves, and the first is cancelled. This would press something if they were not left. */
        fun pair(a: Left, b: Left): List<Slice> {
            val one = finger()
            val between = b.id - a.id - 1
            val at = 2L * between + 1
            // It has to move, or Android would not mention either of them. The other lies still for longer than an app
            // remembers its speed.
            return until(one, a.id, a.x, a.y) + Slice(listOf(stays(one, at + 76, a.x, a.y, way = 3)) +
                (0 until between).map { short(2L * it + 1, 2L * it + 2) } + short(at, at + 74, b.x, b.y)) + end()
        }

        /** As above, with any number that the second can have. */
        fun any(id: Int): List<Slice> {
            val one = finger()
            val end = 4L * (LAST - id) + 1
            return until(one, id) + Slice(listOf(stays(one, end, way = end.toInt())) +
                (0 until LAST - id).map { short(4L * it + 1, 4L * it + 3) }) + end()
        }

        /** A finger gets the first number that none had since all were up. So others come before it. One is there all the
         * time: if somebody cancels this while two are down, the event is about one of them. Android 15 stops otherwise. */
        fun until(one: Finger, id: Int, x: Int = 0, y: Int = 0): List<Slice> {
            if (id == 0) return listOf(Slice(listOf(comes(one, 0, 1, x, y))))
            val first = finger()
            return listOf(Slice(listOf(comes(first, 0, 2L * id)) + (1 until id).map { short(2L * it - 1, 2L * it) }),
                Slice(listOf(goes(first, 2), comes(one, 1, 3, x, y))))
        }
    }
}
