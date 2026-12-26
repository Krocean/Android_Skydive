package inc.`fun`.joyride.skydive

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Android puts an app beside another only when an activity asks for it. This one shows nothing. It asks from
 * behind the open app, which stays on the page it is on, and waits there for the next time. */
class SplitStart : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var begun = false
    private var done = false
    /** Behind the app that was open, which is in front again. */
    var behind = false
        private set

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) return finishAndRemoveTask()
        if (component(SECOND) == null) here = this
        main.postDelayed(begin, WAIT_MS)
    }

    // Android must be done with bringing this one to the front, or it takes both for one change and does not split.
    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        main.removeCallbacks(begin)
        main.post(begin)
    }
    private val begin = Runnable {
        if (begun || isFinishing) return@Runnable
        begun = true
        val second = component(SECOND)
        if (second == null) {
            moveTaskToBack(true)
            main.postDelayed({ behind = true }, GAP_MS)
        } else {
            open(second, Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            if (isInMultiWindowMode) follow() else main.postDelayed(late, WAIT_MS)
        }
    }
    /** Not every phone listens to an activity that nobody sees. This way it is in front, and the first app takes its half. */
    private fun follow() {
        val first = component(FIRST) ?: return
        if (!begun || done) return
        done = true
        main.removeCallbacks(late)
        open(first, 0)
        finishAndRemoveTask()
    }
    private val late = Runnable { follow() }

    override fun onMultiWindowModeChanged(split: Boolean, config: Configuration) {
        super.onMultiWindowModeChanged(split, config)
        if (split) follow()
    }

    fun beside(app: ComponentName) = open(app, Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)

    private fun component(name: String) = intent.getParcelableExtra(name, ComponentName::class.java)
    private fun open(app: ComponentName, flags: Int) = runCatching { startActivity(launch(app).addFlags(flags)) }
        .onFailure { Log.w("Joyride", "Could not open an app: " + it.javaClass.simpleName) }.isSuccess

    // Whatever was before it is gone. Nobody can work with an app that shows nothing in front.
    override fun onResume() {
        super.onResume()
        if (behind) finishAndRemoveTask()
    }

    override fun onDestroy() {
        if (here === this) here = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        /** The one that waits behind the others. */
        var here: SplitStart? = null
            private set
        private const val FIRST = "first"
        private const val SECOND = "second"
        private const val WAIT_MS = 2_000L
        private const val GAP_MS = 60L
        fun launch(app: ComponentName): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        fun of(context: Context, first: ComponentName? = null, second: ComponentName? = null): Intent = Intent(context, SplitStart::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION).putExtra(FIRST, first).putExtra(SECOND, second)
    }
}
