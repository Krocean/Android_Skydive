package inc.`fun`.joyride.skydive

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.delay

/** Gives one app the whole screen, or two a half each, and waits until Android has done so. What it finds
 * afterwards counts, not what it asked for: phones and apps differ in how they split. Main thread. */
internal class SplitScreen(private val context: Context, private val eyes: Eyes) {
    interface Eyes {
        /** The app in front, or both on a split screen, with "" for a half that has none yet. Empty while they come and go. */
        suspend fun apps(): List<String>
        /** Which of them has the focus. */
        suspend fun app(): String?
        /** Move the bar so that the half with this app gets the screen. [turn] counts the tries, and the later ones may be cruder. */
        suspend fun widen(app: String, turn: Int): Boolean
        /** Where the windows are, for the record. */
        suspend fun layout(): String
    }
    /** Android keeps apps together that shared the screen. Opening one of them later brings back a split screen.
     * These may do so, the last two first. Empty once one app has had the whole screen. */
    private var pair = emptyList<String>()
    fun seen(apps: List<String>) { if (apps.size == 2 && pair.take(2).toSet() != apps.toSet()) pair = (apps + pair).distinct() }

    private var deadline = 0L
    private fun now() = SystemClock.uptimeMillis()
    /** Until the screen shows what it should, and still does a moment later. */
    private suspend fun until(ms: Long, rest: Long = REST_MS, right: (List<String>) -> Boolean): Boolean {
        val end = minOf(now() + ms, deadline)
        var since = 0L
        while (true) {
            if (right(eyes.apps())) { if (since == 0L) since = now(); if (now() - since >= rest) return true } else since = 0
            if (now() > end) return false
            delay(40)
        }
    }
    private fun start(intent: Intent) = runCatching { context.startActivity(intent) }.isSuccess
    private fun main(app: String) = context.packageManager.getLaunchIntentForPackage(app)?.component

    /** One app on the whole screen. The other one stays open behind it. */
    suspend fun alone(app: ComponentName): Boolean {
        deadline = now() + ALL_MS
        val name = app.packageName
        val before = eyes.apps()
        // Nearly every app comes alone. The model sees when it is there.
        if (before.size < 2 && pair.isEmpty()) return start(SplitStart.launch(app))
        // A split screen that is only covered would come back later, with one half too many.
        if (before.size == 2) { val kept = keep(name, before); if (name in before) return kept }
        return bring(app)
    }

    /** Open an app and see to it that it has the screen. What was split before may come back with it. */
    private suspend fun bring(app: ComponentName): Boolean {
        val name = app.packageName
        repeat(2) {
            val before = eyes.apps()
            if (!start(SplitStart.launch(app))) return false
            // Another app may answer for it, for example to sign in.
            if (until(OPEN_MS) { apps -> name in apps || apps.isNotEmpty() && "" !in apps && apps != before }) {
                val apps = eyes.apps()
                return apps.size < 2 || keep(name, apps)
            }
            if (before == listOf(name)) return true
        }
        return false
    }

    /** Give the screen to this app, or if it is in neither half, to one of the two. */
    private suspend fun keep(name: String, apps: List<String>): Boolean {
        val app = if (name in apps) name else apps.firstOrNull { it.isNotEmpty() } ?: return false
        repeat(4) { turn ->
            // While the bar moves, it offers nothing. Nor does a screen that is whole already, only that the app was slow to say so.
            val whole = if (eyes.widen(app, turn)) until(MOVE_MS) { it.size == 1 } else until(REST_MS, SHORT_MS) { it.size == 1 }
            if (whole) { pair = emptyList(); return true }
        }
        CallRecord.add("The screen stays split. ${eyes.layout()}")
        return false
    }

    /** Two apps side by side.
     * @param first null for the one that is open, on the page it is on */
    suspend fun both(first: ComponentName?, second: ComponentName): Boolean {
        val since = now()
        deadline = since + ALL_MS
        val way = StringBuilder()
        return share(first, second) { way.append(", ").append(now() - since).append(' ').append(it) }
            .also { CallRecord.add("Side by side: $it in ${now() - since} ms$way. ${eyes.layout()}") }
    }

    private suspend fun share(first: ComponentName?, second: ComponentName, way: (String) -> Unit): Boolean {
        var before = eyes.apps()
        val one = first?.packageName ?: eyes.app() ?: return false
        val two = second.packageName
        if (one == two || one == context.packageName) return false
        if (before.size == 2 && one in before && two in before) return true
        val home = first ?: main(one)
        if (before.size < 2 && pair.take(2).toSet() == setOf(one, two)) {
            way("again")
            if (start(SplitStart.launch(second)) && until(OPEN_MS) { it.size == 2 && one in it && two in it }) return true
            before = eyes.apps()
        }
        repeat(2) { turn ->
            // Begin with one app on the whole screen. What is left of an earlier split screen gets in the way.
            if (before.size == 2) { way("apart"); keep(one, before) }
            else if (two in pair) { way("second apart"); bring(second) }
            if (eyes.app() != one) { way("first alone"); if (!bring(home ?: return false)) return false }
            way(if (turn == 0) "beside" else "in front")
            val was = eyes.apps().toSet()
            if (turn == 0) {
                if (SplitStart.here == null && !start(SplitStart.of(context))) return false
                val end = now() + OPEN_MS
                while (SplitStart.here?.behind != true && now() < end) delay(20)
                until(OPEN_MS, 0) { it.size == 1 && it[0] != context.packageName }
                way("ask")
                if (SplitStart.here?.beside(second) != true) return false
            } else if (!start(SplitStart.of(context, home ?: return false, second))) return false
            // The one that was there has a half, and whatever the second app shows first has the other.
            // Two that were there before are not what was asked for.
            val right = { apps: List<String> -> apps.size == 2 && "" !in apps && context.packageName !in apps && (two in apps || one in apps && apps.toSet() != was) }
            if (until(SPLIT_MS, SHORT_MS, right)) return true
            before = eyes.apps()
            if (right(before)) return true
            way("${before.size} there")
            // A busy phone is still at it. To begin again would break up what is about to come.
            if ((before.isEmpty() || "" in before) && until(SPLIT_MS, SHORT_MS, right)) return true
        }
        return false
    }

    fun close() { SplitStart.here?.finishAndRemoveTask() }

    private companion object {
        /** An app that has not come by then may still do so. The model goes on without waiting. */
        const val ALL_MS = 14_000L
        const val OPEN_MS = 3_000L
        const val MOVE_MS = 2_500L
        const val SPLIT_MS = 7_000L
        /** Android is still busy with a change for a moment after it shows. What is asked of it then gets lost. */
        const val REST_MS = 350L
        const val SHORT_MS = 120L
    }
}
