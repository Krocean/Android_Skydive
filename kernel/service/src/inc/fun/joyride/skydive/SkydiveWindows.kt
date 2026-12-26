package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.accessibility.*
import android.view.inputmethod.EditorInfo
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.StartWidget

class SkydiveWindows : AccessibilityService() {
    companion object {
        var instance: SkydiveWindows? = null
            private set
        private const val BURST_MS = 40L
        private const val LEAVING_MS = 1_000L
        private const val TYPING_MS = 250L
    }
    override fun onServiceConnected() {
        instance = this
        // Restore Joy if Android killed the previous process before the session could end.
        StartWidget.refresh(this)
        MainActivity.update()
    }
    override fun onUnbind(intent: Intent): Boolean {
        dismissEndAlert()
        binding = null
        instance = null
        SkydiveForeground.active?.end()
        MainActivity.update()
        return super.onUnbind(intent)
    }
    override fun onInterrupt() { SkydiveForeground.active?.end() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val active = SkydiveForeground.active ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> news++
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> active.interruptInput()
            // A password field must stop the pictures at once.
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> if (event.isPassword) { active.blind(); look(0) } else look(BURST_MS)
            AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> look(BURST_MS)
            // Typing cannot move the focus. Look now and then in case an app does.
            else -> look(TYPING_MS)
        }
    }

    // One window change sends a burst of events, and every look asks several other processes.
    // Look at the first event at once, then once more after the burst.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var looked = 0L
    private var due = 0L
    private val again = Runnable { due = 0; looked = android.os.SystemClock.uptimeMillis(); SkydiveForeground.active?.observe() }
    private fun look(gap: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        val at = maxOf(now, looked + gap)
        if (at == now) { main.removeCallbacks(again); again.run() }
        else if (due == 0L || at < due) { main.removeCallbacks(again); due = at; main.postAtTime(again, at) }
    }

    private fun root(x: Int, y: Int) = windows.firstOrNull { it.isFocused }?.root?.takeIf {
        android.graphics.Rect().also(it::getBoundsInScreen).contains(x, y) }

    // The deepest nodes under a point, outermost first.
    private fun under(x: Int, y: Int): List<AccessibilityNodeInfo> {
        val path = mutableListOf<AccessibilityNodeInfo>()
        val box = android.graphics.Rect()
        var node = root(x, y)
        while (node != null && path.size < 60) {
            path.add(node)
            val from: AccessibilityNodeInfo = node
            node = (from.childCount - 1 downTo 0).firstNotNullOfOrNull { i ->
                from.getChild(i)?.takeIf { it.isVisibleToUser && box.also(it::getBoundsInScreen).contains(x, y) }
            }
        }
        return path
    }

    /** The list or page that a finger at this point would scroll. */
    fun scrollable(x: Int, y: Int) = under(x, y).lastOrNull { it.isScrollable }
        ?.let { android.graphics.Rect().also(it::getBoundsInScreen) }

    /** Where the keyboard begins, if it is up. A scroll that starts on it types or does nothing. */
    fun keyboardTop() = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let {
        android.graphics.Region().also(it::getRegionInScreen).bounds.takeIf { box -> box.height() > 80 * resources.displayMetrics.density }?.top
    }

    /** An item of a list that sorts its touches by what made them, and throws away those of a service.
     * Android's own file list and file picker do. Such a list offers services a long press that the view
     * itself does not have, so the press can be asked for instead. */
    fun item(x: Int, y: Int): AccessibilityNodeInfo? {
        // The list may have moved since Android last told us where things are.
        return askable(under(x, y))?.takeIf {
            it.refresh() && it.isVisibleToUser && android.graphics.Rect().also(it::getBoundsInScreen).contains(x, y) }
    }

    /** Joyride's own notification or tile. Only the user may press those. */
    fun own(x: Int, y: Int): Boolean {
        if (windows.firstOrNull { it.isFocused }?.root?.packageName != "com.android.systemui") return false
        val name = "Joyride" // In the name of the app, its tile and the title of its notification.
        // The whole shade contains the notification too. Look only at pieces the size of one.
        val limit = resources.displayMetrics.heightPixels / 2
        return under(x, y).any { node ->
            android.graphics.Rect().also(node::getBoundsInScreen).height() < limit &&
                (node.contentDescription?.contains(name) == true || node.findAccessibilityNodeInfosByText(name).isNotEmpty())
        }
    }

    /** The browser's address field. Only a touch on it reliably brings the keyboard. */
    fun addressBar(): android.graphics.Rect? {
        val root = windows.firstOrNull { it.isFocused }?.root ?: return null
        val pkg = root.packageName ?: return null
        return listOf("url_bar", "location_bar_edit_text", "mozac_browser_toolbar_url_view", "url_field", "omnibarTextInput")
            .firstNotNullOfOrNull { root.findAccessibilityNodeInfosByViewId("$pkg:id/$it").firstOrNull { node -> node.isVisibleToUser } }
            ?.let { android.graphics.Rect().also(it::getBoundsInScreen) }
    }

    // The non-interactive pill outlives the foreground session.
    private var endAlert: View? = null

    internal fun dismissEndAlert() {
        val banner = endAlert ?: return
        endAlert = null
        if (banner.parent != null) getSystemService(WindowManager::class.java)?.removeViewImmediate(banner)
    }

    internal fun keepEndPill(pill: View, durationMs: Long) {
        dismissEndAlert()
        endAlert = pill
        pill.postDelayed({ if (endAlert === pill) dismissEndAlert() }, durationMs)
    }

    // Some editors offer an Android input connection without exposing a view tree.
    // A new input session retires old pictures, even for two fields in the same window.
    class Binding(val window: Int, val app: String) {
        fun matches(id: Int, pkg: String?, type: Int) =
            window == id && app.isNotBlank() && app == pkg &&
                type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !SkydiveEditor.sensitive(type)
    }
    @Volatile private var binding: Binding? = null
    /** The app whose password field the keyboard has just left, and until when to look away. */
    @Volatile private var secret: Pair<String?, Long>? = null
    /** Counts the reports that a window, the focus or the keyboard has moved. Main thread. */
    var news = 0L
        private set

    /** Whether the last look found a window the model may not use, rather than none. */
    @Volatile var barred = false
        private set

    /** Whether the user can see the screen and it is not locked. */
    val awake get() = !getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked &&
        getSystemService(PowerManager::class.java)!!.isInteractive

    /** Whether this window still has the focus. Only the system answers, never a busy app. */
    fun steady(target: Target): Boolean {
        val focused = windows.firstOrNull { it.isFocused }
        return instance === this && focused?.id == target.id && focused.displayId == 0 && awake
    }
    /** When the keyboard last joined or left a field. */
    var inputChangedAt = 0L
        private set
    /** When a field last connected to the keyboard. */
    var inputStartedAt = 0L
        private set

    internal fun clearBinding() { binding = null }

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            inputChangedAt = android.os.SystemClock.uptimeMillis()
            if (attribute.packageName == secret?.first && attribute.inputType != InputType.TYPE_NULL) secret = null
            news++
            if (attribute.inputType != InputType.TYPE_NULL) inputStartedAt = inputChangedAt
            val active = SkydiveForeground.active ?: return
            // A password the app shows is not one to accessibility. Stop the pictures before looking closer.
            if (SkydiveEditor.sensitive(attribute.inputType)) active.blind()
            val window = windows.firstOrNull { it.isFocused }
            binding = if (window != null && window.isActive && attribute.packageName != null)
                Binding(window.id, attribute.packageName) else null
            active.observe()
        }
        override fun onFinishInput() {
            super.onFinishInput()
            inputChangedAt = android.os.SystemClock.uptimeMillis()
            currentInputEditorInfo?.let { if (SkydiveEditor.sensitive(it.inputType)) secret = it.packageName to inputChangedAt + LEAVING_MS }
            news++
            binding = null
            SkydiveForeground.active?.observe()
        }
    }

    /** The keyboard may know the focused field before, or instead of, the window's tree. */
    fun typing(target: Target): Target? {
        val ime = inputMethod ?: return null
        val info = ime.currentInputEditorInfo ?: return null
        if (!ime.currentInputStarted || ime.currentInputConnection == null || info.packageName != target.app ||
            info.inputType == InputType.TYPE_NULL || SkydiveEditor.sensitive(info.inputType)) return null
        return target.copy(editor = null, input = Binding(target.id, target.app))
    }

    data class Target(val id: Int, val app: String, val keyboard: Int?, val editor: AccessibilityNodeInfo?,
                      val input: Binding? = null)
    /** Asks other processes, some of which are slow to answer. Not for the main thread. */
    fun target(): Target? {
        barred = false
        if (instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !getSystemService(PowerManager::class.java)!!.isInteractive) return null
        val all = windows
        val focused = all.firstOrNull { it.isFocused } ?: return null
        if (focused.displayId != 0) return null
        val bound = binding?.let {
            if (it.window == focused.id) it else {
                main.post { if (binding === it) binding = null }
                null
            }
        }
        val root = focused.root
        // A system window must identify itself through its tree, never a stale editor binding.
        if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION && root == null) return null
        val input = if (root == null) {
            if (bound == null) return null
            val ime = inputMethod ?: return null
            val info = ime.currentInputEditorInfo ?: return null
            if (!focused.isActive || !ime.currentInputStarted || ime.currentInputConnection == null ||
                !bound.matches(focused.id, info.packageName, info.inputType)) return null
            bound
        } else null
        val pkg = root?.packageName?.toString() ?: input?.app ?: return null
        if (pkg == packageName || !navigationAllowed(focused.type, pkg, root)) { barred = true; return null }
        // On the way out of the app its page is still in front, with whatever stands in that field.
        secret?.let { (app, until) -> if (app == pkg && android.os.SystemClock.uptimeMillis() < until) { barred = true; return null } }
        val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field != null && (field.isPassword || SkydiveEditor.sensitive(field.inputType))) { barred = true; return null }
        // A browser may show its page as one box, without the field inside. The keyboard still knows what it serves.
        // Elsewhere the tree is right: the keyboard is not told when a field goes away and nothing takes its place.
        val typed = inputMethod?.takeIf { it.currentInputStarted }?.currentInputEditorInfo
        if (typed != null && typed.packageName == pkg && SkydiveEditor.sensitive(typed.inputType) && (field ?: root)?.isUnclear() != false) {
            barred = true
            return null
        }
        return Target(focused.id, pkg, all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id,
            field?.takeIf { it.isEditable }, input)
    }
}

// Match specific panel contents because System UI also owns confirmation dialogs.
private val systemPanelIds = listOf(
    "notification_stack_scroller", "qs_panel", "quick_settings_panel",
    "volume_panel_expand_view_contents"
)

private fun AccessibilityNodeInfo.isNavigationPanel(): Boolean {
    if (systemPanelIds.any { findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty() })
        return true

    // Compose exposes VolumePanel on a virtual node that Android's ID search can miss.
    // Look only near the root so unrelated dialogs never require a full tree walk.
    val pending = ArrayDeque<AccessibilityNodeInfo>()
    pending.add(this)
    var remaining = 24
    while (pending.isNotEmpty()) {
        val node = pending.removeFirst()
        if (node.viewIdResourceName == "com.android.systemui:id/VolumePanel") return true
        for (i in 0 until minOf(node.childCount, remaining)) {
            remaining--
            node.getChild(i)?.let(pending::addLast)
        }
    }
    return false
}

/** Whether the focus may be in a field that this part of the tree does not show. */
private fun AccessibilityNodeInfo.isUnclear(): Boolean {
    if (isEditable || childCount == 0) return true
    val pending = ArrayDeque(listOf(this))
    var remaining = 40
    while (pending.isNotEmpty()) {
        val node = pending.removeFirst()
        if (node.className?.contains("WebView") == true) return true
        for (i in 0 until minOf(node.childCount, remaining)) {
            remaining--
            node.getChild(i)?.let(pending::addLast)
        }
    }
    return false
}

private fun AccessibilityNodeInfo.offersLongPress() = AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK in actionList

/** @param path the nodes under a finger, outermost first
 * @return the one to ask for a press instead of touching it */
internal fun askable(path: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
    val at = path.indexOfLast { it.isClickable || it.isLongClickable || it.offersLongPress() }
    if (at < 0) return null
    val node = path[at]
    // A view that hears a long press by itself says so. These get a touch like everything else.
    if (node.isLongClickable || node.isEditable || !node.offersLongPress()) return null
    val around = path.subList(0, at)
    return node.takeIf { around.any { it.collectionInfo != null } && around.none { it.className == "android.webkit.WebView" } }
}

internal fun navigationAllowed(type: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
    if (type != AccessibilityWindowInfo.TYPE_APPLICATION && type != AccessibilityWindowInfo.TYPE_SYSTEM) return false
    return when (pkg) {
        "com.android.systemui" -> root?.isNavigationPanel() == true
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller" -> false
        else -> type == AccessibilityWindowInfo.TYPE_APPLICATION
    }
}
