package inc.`fun`.joyride.skydive

/** Gets the focus for a window that should have it only for a moment, and lets it go again. What Android tells of it comes a
 * little later, and can still be about the time before. One thread only. Nothing here knows Android.
 * @param set lets the window have the focus, or keeps it from that again. False when there is no window.
 * @param later does something after some milliseconds.
 * @param told whether the focus is in the window now.
 * @param stays the window still has it, long after it should have let it go. */
internal class Parking(private val set: (Boolean) -> Boolean, private val later: (ms: Long, what: () -> Unit) -> Unit, private val now: () -> Long,
    private val told: (Boolean) -> Unit, private val stays: () -> Unit) {
    private var wanted = false
    private var has = false
    /** Somebody was told that it is there. */
    private var said = false
    private var turn = 0
    private var since = 0L
    private var asked = 0
    private var came = 0
    private var sum = 0L
    private var most = 0L
    /** How well the phone does it. Null when nobody has asked for it. */
    val record get() = if (asked == 0) null else "The focus was parked $came of $asked times, after ${sum / maxOf(came, 1)} ms, at most $most"

    fun take(on: Boolean) {
        val mine = ++turn
        if (on) { asked++; since = now(); said = false }
        wanted = set(on) && on
        if (on) return
        // If it has never come, nobody says that it has gone.
        if (!said) later(GONE_MS) { if (turn == mine && !has) told(false) }
        // A thread that was busy until now runs this before it hears of the focus. What it hears is already in line.
        later(STAYS_MS) { if (turn == mine && has) later(0) { if (turn == mine && has) stays() } }
    }

    /** What the window hears. */
    fun heard(on: Boolean) {
        has = on
        if (on && wanted) {
            val ms = now() - since
            came++
            sum += ms
            most = maxOf(most, ms)
            said = true
            told(true)
        }
        // While it is asked for again, this can still be about the time before.
        if (on || wanted && !said) return
        // Somebody else has taken it. It must not come back when that one goes.
        if (wanted) { wanted = false; set(false) }
        said = false
        told(false)
    }

    private companion object {
        const val GONE_MS = 100L
        const val STAYS_MS = 400L
    }
}
