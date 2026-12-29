package inc.`fun`.joyride.skydive

import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*

/** A window in neither half of a split screen, for the focus to wait in while both halves scroll. Android gives the focus to a
 * window that belongs to no app before it gives it to an app, and no finger on an app takes it from there. When this one lets
 * go of it, it goes to the half that was touched last.
 *
 * One pixel that shows nothing and lets every finger through. Main thread. */
internal class SkydivePark(private val ax: SkydiveWindows) {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private val main = Handler(Looper.getMainLooper())
    private val parking: Parking = Parking(::set, { ms, what -> main.postDelayed(what, ms) }, SystemClock::uptimeMillis, { told(it) }) {
        // This phone does something else. Nobody could type any more.
        CallRecord.add("The focus stayed where it was parked")
        close()
    }
    private val view: View = object : View(ax) {
        override fun onAttachedToWindow() { super.onAttachedToWindow(); open = true }
        override fun onDetachedFromWindow() { super.onDetachedFromWindow(); open = false }
        override fun onWindowFocusChanged(on: Boolean) { super.onWindowFocusChanged(on); parking.heard(on) }
    }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    /** Told whether the focus is here now. */
    var told: (Boolean) -> Unit = {}
    /** Whether it can have the focus at all. Any thread. */
    @Volatile var open = false
        private set
    private var placed = false
    val record get() = parking.record

    /** To be there when it is needed. Nobody notices it until then. */
    fun place() {
        if (placed) return
        placed = true
        runCatching { wm.addView(view, layout(false)) }
    }

    private fun layout(on: Boolean) = WindowManager.LayoutParams(1, 1, TYPE_ACCESSIBILITY_OVERLAY,
        // There is nothing to type into. With both of the first two at once Android would keep the keyboard behind it.
        (if (on) FLAG_ALT_FOCUSABLE_IM else FLAG_NOT_FOCUSABLE) or FLAG_NOT_TOUCHABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private fun set(on: Boolean) = open && runCatching { wm.updateViewLayout(view, layout(on)) }.isSuccess

    /** Get the focus, or let it go. */
    fun take(on: Boolean) {
        if (on) {
            // Whoever looks for the window with the focus must know this one, or takes it for one that is not for the model.
            val id = if (open) view.createAccessibilityNodeInfo()?.windowId ?: -1 else -1
            if (id < 0) return
            ax.park = id
        }
        parking.take(on)
    }

    fun close() {
        placed = true
        if (view.parent != null) runCatching { wm.removeViewImmediate(view) }
        told(false)
    }
}
