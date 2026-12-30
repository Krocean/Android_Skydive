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
 * So after anything that can lead there, a touch on Autofriend's own pixel in the corner comes first. If it comes and goes there,
 * no finger is left. If not, gestures follow that do no harm whatever Android counts, each with that touch after it:
 * - Some are cancelled long before their second finger comes. The event that ends them has the number that finger would
 *   have had. That takes a single one away.
 * - Now two are left, if any. Android refuses everything until the same two do something together.
 *
 * What is left presses on, and soon that is a long press. When it is clear enough what that is, it is put right at once, and
 * the touch comes later.
 *
 * Something may lie over the pixel. Then there is no telling, and only what may have been left by these fingers is put
 * right.
 * @param always whether Android is known to do so. Otherwise that has to show first. */
internal class Mender(private val checks: Boolean, always: Boolean) {
    /** A finger that Android may still count, and where it can be without doing anything.
     * @param rest it lifts there after this time. Null when it is cancelled. That is possible for one of two.
     * @param by where it goes before that. */
    class Left(val id: Int, val x: Int, val y: Int, val rest: Long? = null, val by: Pair<Int, Int> = x to y)

    /** The next touch has to wait. */
    var doubt = checks
        private set
    /** Nothing has helped. */
    var failed = false
        private set
    /** It has begun to put something right, and may have left a finger itself. */
    var midway = false
        private set
    /** When to look again. */
    var wake = Long.MAX_VALUE
        private set
    private var known = emptyList<List<Left>>()
    private var found = emptyList<Left>()
    private var alone = emptySet<Int>()
    private val rounds = ArrayDeque<List<Slice>>()
    private val todo = ArrayDeque<Slice>()
    private var probe: Slice? = null
    private var last: Slice? = null
    /** Sent together with the one after it, and not reported yet. And when. */
    private var leader: Slice? = null
    private var led = 0L
    private var answered = false
    private var asked = 0L
    private var until = 0L
    /** The pixel has felt a touch before. */
    private var proven = false
    /** When it feels one come down that is no question, nothing was left, and that finger has to go again. */
    private var tidy = false
    private var came = false
    /** Android has kept fingers that were cut short. */
    var keeps = always
        private set
    private var mended = false
    /** The pixel has felt nothing, whatever was tried. */
    var blind = false
        private set
    /** It is clear enough what is left, and nobody has put it right yet. */
    val likely get() = doubt && keeps && found.isNotEmpty()

    init { begin() }

    /** @param left fingers that may be left: one alone, or two in the order they came. */
    fun ask(left: List<List<Left>> = emptyList()) {
        if (!checks || blind && left.isEmpty()) return
        if (!doubt || left.isNotEmpty()) { known = left; found = emptyList() }
        doubt = true
        begin()
    }

    /** @param likely what is left most likely, if Android keeps it at all.
     * @param alone the numbers of those that may be left alone instead. */
    fun guess(likely: List<Left>, alone: Set<Int>) {
        found = likely
        this.alone = alone
        begin()
    }

    /** Nothing can be felt, and it is quiet now. What was put right beside the user's finger may have left another one. */
    fun again() { doubt = true; begin() }

    private fun begin() {
        rounds.clear()
        todo.clear()
        probe = null
        leader = null
        mended = false
        // The first gesture beside a finger of the user gets other numbers than it should. So that is one that does nothing.
        // And two may only come when it is certain that nobody is there alone.
        tidy = likely && found.size == 1
        came = false
        if (likely) todo += single(0) + if (tidy) single(found[0].id) else (alone - 0).flatMap { single(it, SURE_MS) } + pair(found[0], found[1])
        // For the same reason all numbers may be one higher.
        val pairs = (0..1).flatMap { more -> known.map { all -> all.map { Left(minOf(it.id + more, LAST), it.x, it.y, it.rest, it.by) } } }
            .filter { it.size > 1 && it[0].id < it[1].id }
        // The usual numbers come first. When nothing is left, each but 0 puts down a finger itself, and 0 takes that away.
        val singles = (listOf(1, 0) + (2..LAST) + 0).flatMap { single(it, SURE_MS) }
        rounds += singles
        // Without the pixel nothing tells whether the user came in between. Once more, then.
        if (blind) { rounds += singles; rounds += pairs.map { it[0].id }.distinct().map(::any) }
        else { rounds += pairs.map { (a, b) -> pair(a, b) }; rounds += (0 until LAST).map(::any) }
    }

    /** The pixel has felt a finger. Only the touch that asks lifts there. One that just comes down may be there to take another
     * one away, and be left itself.
     * @param from when it came down. The news of one that was there before may be late. */
    fun felt(gone: Boolean, from: Long) {
        if (!gone) came = true else if (from >= asked) { answered = true; proven = true; blind = false }
    }

    /** @param idle everything that was sent has been reported.
     * @param asks whether it may put down a finger to find out.
     * @return what to send now, or null. */
    fun next(now: Long, idle: Boolean, asks: Boolean): Slice? {
        wake = Long.MAX_VALUE
        failed = false
        if (!doubt) return null
        if (!idle && last !== leader) {
            val sent = last?.takeIf { it.never } ?: return null
            leader?.let {
                val wait = it.pieces[0].start
                // It was too late. Two fingers beside one that is still there can stop the phone, so this one is done again.
                if (led > 0 && now - led >= wait) todo.addAll(1, single(sent.pieces.size - 1, 4 * wait))
                led = 0
                return null
            }
        }
        if (todo.isEmpty()) {
            found = emptyList()
            if (tidy && came) todo += single(0)
            else if (!asks) return null
            tidy = false
        }
        if (todo.isEmpty()) {
            val question = probe
            if (question == null && !blind) { answered = false; asked = now; todo += tap().also { probe = it } }
            else if (question != null && answered) { doubt = false; midway = false; keeps = keeps || mended; return null }
            else if (question != null && now < until) { wake = until; return null }
            else {
                val round = rounds.removeFirstOrNull()
                if (round == null) {
                    if (proven) { proven = false; failed = true; begin() } else { doubt = false; midway = false; blind = true }
                    return null
                }
                probe = null
                mended = true
                todo += round
            }
        }
        return todo.removeFirst().also { last = it; if (it !== probe) midway = true; if (it.leads) { leader = it; led = now } }
    }

    /** @return false when somebody else came in between. */
    fun report(slice: Slice, ok: Boolean, now: Long): Boolean {
        if (slice === probe) until = now + ARRIVES_MS
        if (slice === leader) leader = null
        return (ok || slice.ends || slice.never).also { if (!it) begin() }
    }

    private companion object {
        /** From Android to the app's window. When it takes longer, there is one round more than it needs. */
        const val ARRIVES_MS = 50L
        const val LATER_MS = 2_000L
        const val BACK_MS = 8L
        /** Two calls to Android take less. On a busy phone they may not. */
        const val SURE_MS = 4L
        /** Android has no more numbers. */
        const val LAST = 10

        // All of these come down on the pixel.
        fun finger() = Finger(Fingers.MENDER, 0, 0, emptyList(), binds = 0)
        /** One that comes and goes. */
        fun short(start: Long, end: Long) = Piece(finger(), 0, 0, start, listOf(Stop(0, 0, end)), lands = true, lifts = true)
        fun comes(one: Finger, start: Long, end: Long) = Piece(one, 0, 0, start, listOf(Stop(0, 0, end)), lands = true, lifts = false)
        fun goes(one: Finger, end: Long) = Piece(one, 0, 0, 0, listOf(Stop(0, 0, end)), lands = false, lifts = true)
        fun tap() = Slice(listOf(short(0, 1)))
        fun end() = Slice(listOf(goes(finger(), 1)), ends = true)

        /** The event that ends this is about a finger with this number.
         * @param wait until the first finger comes. If Android has the second gesture by then, and does the first one, nobody has come
         * in between. Without that nobody knows. */
        fun single(id: Int, wait: Long = 0): List<Slice> {
            val first = finger()
            val end = LATER_MS + id + 2
            return if (id == 0) listOf(Slice(listOf(comes(first, 0, 1))), end()) else listOf(Slice(listOf(comes(first, wait, wait + 1)), leads = wait > 0), Slice(listOf(goes(first, end)) +
                (1 until id).map { short(LATER_MS + it, end) } + comes(finger(), LATER_MS + id, end), never = true), end())
        }

        /** Two come down, and Android refuses that because they are down already. But it takes what they do from there: they go to
         * where they are meant to be, and one lifts. The event that ends this is about the other one. */
        fun pair(a: Left, b: Left): List<Slice> {
            val both = listOf(finger() to a, finger() to b)
            val (one, two) = both.map { it.first }
            val between = b.id - a.id - 1
            val at = 2L * between + 1
            val rest = a.rest ?: b.rest ?: 1
            val go = both.map { (who, it) -> (if (who === one) 0 else at).let { start ->
                Piece(who, 0, 0, start, listOf(Stop(it.by.first, it.by.second, at + 1)), lands = start > 0, lifts = false) } }
            val back = both.map { (who, it) -> Piece(who, it.by.first, it.by.second, 0, listOf(Stop(it.x, it.y, BACK_MS)), lands = false, lifts = false) }
            val lie = both.map { (who, it) -> Piece(who, it.x, it.y, 0, listOf(Stop(it.x, it.y, it.rest ?: (rest + 1))), lands = false, lifts = it.rest != null) }
            return until(one, a.id) + Slice(listOf(go[0]) + (0 until between).map { short(2L * it + 1, 2L * it + 2) } + go[1]) +
                listOfNotNull(if (back.any { it.way[0].x != it.way[1].x || it.way[0].y != it.way[1].y }) Slice(back) else null) + Slice(lie) + end()
        }

        /** As above, with any number that the second can have. */
        fun any(id: Int): List<Slice> {
            val one = finger()
            val end = 4L * (LAST - id) + 1
            // It has to move, or Android would not mention either of them.
            return until(one, id) + Slice(listOf(Piece(one, 0, 0, 0, listOf(Stop(end.toInt(), 0, end)), lands = false, lifts = false)) +
                (0 until LAST - id).map { short(4L * it + 1, 4L * it + 3) }) + end()
        }

        /** A finger gets the first number that none had since all were up. So others come before it. One is there all the
         * time: if somebody cancels this while two are down, the event is about one of them. Android 15 stops otherwise. */
        fun until(one: Finger, id: Int): List<Slice> {
            if (id == 0) return listOf(Slice(listOf(comes(one, 0, 1))))
            val first = finger()
            return listOf(Slice(listOf(comes(first, 0, 2L * id)) + (1 until id).map { short(2L * it - 1, 2L * it) }),
                Slice(listOf(goes(first, 2), comes(one, 1, 3))))
        }
    }
}
