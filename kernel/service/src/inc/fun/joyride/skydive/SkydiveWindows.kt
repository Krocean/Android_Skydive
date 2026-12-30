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
import inc.`fun`.joyride.R
import inc.`fun`.joyride.StartWidget
import java.util.concurrent.Executor

class SkydiveWindows : AccessibilityService() {
    companion object {
        var instance: SkydiveWindows? = null
            private set
        /** For tests: a phone that does not show services the bar of its split screen. */
        @Volatile internal var blindToBar = false
        private const val BURST_MS = 40L
        private const val LEAVING_MS = 1_000L
        private const val SETTLES_MS = 150L
        private const val TYPING_MS = 250L
        private const val TORN_MS = 3_000L
        private const val TURN_MS = 16L
        private const val LATE_MS = 1_000L
        // Android's file list and picker, Samsung's and Google's.
        private val ASKED = setOf("com.android.documentsui", "com.google.android.documentsui", "com.sec.android.app.myfiles",
            "com.google.android.apps.nbu.files")
    }
    override fun onServiceConnected() {
        instance = this
        lists // Read it now, not at the first press.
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
    /** When Android said what the main thread hears now. That thread may have been busy since. Null when this is no news of Android,
     * and always on Android 13. */
    var heardAt: Long? = null
        private set
    private val timed by lazy {
        val main = super.getMainExecutor()
        Executor { news ->
            val at = android.os.SystemClock.uptimeMillis()
            main.execute { heardAt = at; clearCache(); try { news.run() } finally { heardAt = null } }
        }
    }
    /** Android remembers every view that it was asked about, and up to fifty around it. When an app then reports a press, the focus or other
     * words in one of them, Android asks the app for that view again and waits, on the thread that hears the news: the main thread, for as
     * long as the app is busy with what the press has led to. So nothing is remembered any more when news comes. Android 13 lets nobody in
     * between. There nothing stays remembered after a question. */
    private fun <T> T.forgotten(): T { if (android.os.Build.VERSION.SDK_INT < 34) clearCache(); return this }
    // From Android 14 on, everything that a service is told goes this way.
    override fun getMainExecutor(): Executor = timed
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> note(event)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> if (event.isFullScreen) pages[event.windowId] = true
        }
        val active = SkydiveForeground.active ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED && event.windowId != park) {
            val added = event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0
            val came = added && windows.none { it.id == event.windowId && it.home != it.id }
            if (added) since[event.windowId] = heardAt ?: android.os.SystemClock.uptimeMillis()
            if (came) {
                arrivals++
                arrivedAt = android.os.SystemClock.uptimeMillis()
                main.removeCallbacks(settle)
                main.postDelayed(settle, SETTLES_MS + 1)
            }
            if (added || event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_FOCUSED != 0) active.arrived(event.windowId, came)
        }
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> news++
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED && event.className == "android.widget.EditText") active.focused(event.windowId) { event.source }
        when (event.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> active.interruptInput()
            // A password field must stop the pictures at once. A page says only where the cursor is now.
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> if (event.isPassword) {
                active.blind()
                look(0)
            } else look(if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) BURST_MS else TYPING_MS)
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

    private fun root(x: Int, y: Int): AccessibilityNodeInfo? {
        val all = windows
        val box = android.graphics.Rect()
        val focused = all.firstOrNull { it.isFocused }
        if (bar(all) == null) return focused?.root?.takeIf { box.also(it::getBoundsInScreen).contains(x, y) }
        // On a split screen the other half has no focus until it is touched. Only the app at this place is asked. The other
        // one may be busy.
        fun here(window: AccessibilityWindowInfo) = box.also(window::getBoundsInScreen).contains(x, y)
        return (focused?.takeIf(::here) ?: all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && here(it) })?.root
    }

    /** Whether a finger here lands in a text field. */
    fun editable(x: Int, y: Int) = under(x, y).lastOrNull()?.isEditable == true

    /** One half of a split screen, and the window in front there. */
    data class Pane(val id: Int, val app: String, val box: android.graphics.Rect) {
        /** The field that has the keys as soon as the window has the focus. */
        var editor: AccessibilityNodeInfo? = null
            internal set
    }

    private fun handle(all: List<AccessibilityWindowInfo>) =
        if (blindToBar) null else all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER }
    private val gaps = SplitGap()
    private fun android.graphics.Rect.box() = InkMarks.Box(left, top, right, bottom)
    /** The bar between the halves of a split screen. Null when the screen is whole. */
    private fun bar(all: List<AccessibilityWindowInfo>): android.graphics.Rect? {
        val screen = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds.box()
        val gap = gaps.find(screen, all.filter { it.isApp }.map { window -> android.graphics.Rect().also(window::getBoundsInScreen).box() },
            resources.displayMetrics.density, android.os.SystemClock.uptimeMillis(), keyboardTop(all) ?: screen.bottom)
            ?: handle(all)?.let { SplitGap.along(screen, android.graphics.Rect().also(it::getBoundsInScreen).box()) }
        return gap?.let { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
    }
    /** Whether the bar offers services to move it. */
    val movesBar get() = handle(windows) != null

    /** The windows by kind and place, for the record of a call. Nothing of what is in them. */
    fun layout() = windows.filter { it.displayId == 0 }.joinToString(" ") { window ->
        val box = android.graphics.Rect().also(window::getBoundsInScreen)
        "${window.type}${if (window.isFocused) "*" else ""}${if (window.isInPictureInPictureMode) "p" else ""}[${box.left},${box.top},${box.right},${box.bottom}]"
    }

    /** The halves themselves. Null when the screen is whole. */
    private fun boxes(all: List<AccessibilityWindowInfo>): List<android.graphics.Rect>? {
        // Windows slide and grow while an app goes from page to page. The bar between the halves stays where it is.
        val bar = bar(all) ?: return null
        val screen = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val gap = (5 * resources.displayMetrics.density).toInt()
        return (if (bar.width() > bar.height())
            listOf(android.graphics.Rect(screen).apply { bottom = bar.centerY() - gap }, android.graphics.Rect(screen).apply { top = bar.centerY() + gap })
        else listOf(android.graphics.Rect(screen).apply { right = bar.centerX() - gap }, android.graphics.Rect(screen).apply { left = bar.centerX() + gap }))
            .takeIf { it.none { half -> half.isEmpty } }
    }
    private val AccessibilityWindowInfo.isApp get() = type == AccessibilityWindowInfo.TYPE_APPLICATION && displayId == 0 && !isInPictureInPictureMode
    /** The window that this one belongs to, or itself. The handle below a cursor or a list of suggestions only lies over it, and leaves
     * it the focus and all fingers beside. Behind a menu, which wants both, Android does not list it, and so does not name it here. */
    private val AccessibilityWindowInfo.home get() = parent?.id ?: id
    /** The keyboard pushes both halves up, one of them half way out of the screen. What is left of it counts. */
    private fun AccessibilityWindowInfo.inside(half: android.graphics.Rect) = android.graphics.Rect().also(::getBoundsInScreen).let {
        it.intersect(getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds) && half.contains(it.centerX(), it.centerY()) }

    /** The window in front in one half. */
    private fun foremost(all: List<AccessibilityWindowInfo>, half: android.graphics.Rect) = all.firstOrNull { it.isApp && it.home == it.id && it.inside(half) }

    /** The app in front, or both on a split screen, with "" for a half that has none yet. Empty while they come and go. */
    fun apps(): List<String> {
        val all = windows
        val halves = boxes(all) ?: return listOfNotNull(app())
        return halves.map { half -> foremost(all, half)?.root?.packageName?.toString().orEmpty() }
    }
    fun app() = windows.firstOrNull { it.isApp && it.isFocused }?.root?.packageName?.toString()

    /** The bar between two halves lets services move it. Give the half with this app the whole screen. */
    fun widen(app: String, turn: Int): Boolean {
        val half = apps().takeIf { it.size == 2 }?.indexOf(app)?.takeIf { it >= 0 } ?: return false
        val root = handle(windows)?.root ?: return false
        val handle = root.first(12) { node -> node.actionList.any { it.label != null } } ?: return false
        val offers = handle.actionList.filter { it.label != null }
        val names = runCatching { packageManager.getResourcesForApplication(root.packageName.toString()) }.getOrNull()
        val name = if (half == 0) "action_move_tl_full" else "action_move_rb_full"
        val own = offers.firstOrNull { runCatching { names?.getResourceEntryName(it.id) }.getOrNull() == name }
        // The first one always was for the first half. What else there is, and in which order, depends on the phone.
        val offer = own ?: (if (half == 0) offers else offers.drop(1).reversed()).getOrNull(turn) ?: return false
        return handle.performAction(offer.id)
    }

    /** Where a finger takes the bar, and where it lets go of it, to give the half with this app the whole screen. */
    fun pull(app: String): Pair<android.graphics.PointF, android.graphics.PointF>? {
        val all = windows
        val half = apps().takeIf { it.size == 2 }?.indexOf(app)?.takeIf { it >= 0 } ?: return null
        val bar = bar(all) ?: return null
        val screen = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val from = android.graphics.PointF(bar.exactCenterX(), bar.exactCenterY())
        val share = if (half == 0) .96f else .04f
        return from to if (bar.width() > bar.height()) android.graphics.PointF(from.x, screen.top + screen.height() * share)
            else android.graphics.PointF(screen.left + screen.width() * share, from.y)
    }

    /** @return what gives a window the focus without touching it. Android does so before it asks the window for anything, and
     * what this asks for is done already. */
    fun turn(id: Int): (() -> Unit)? {
        val root = windows.firstOrNull { it.id == id }?.root ?: return null
        return { root.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) }
    }

    /** The view with the focus in one window. */
    fun focus(window: Int) = windows.firstOrNull { it.id == window }?.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    /** Whether a finger here still lands in the half with this number. The other one may have brought up the keyboard, or a
     * window over both. When the keyboard comes or goes both halves move, and the place may be in the other one by now.
     * Only the system answers, never a busy app, unless there is a new window. @param side -1 for the bar between them
     * @param typing whether the keyboard was there before
     * @param message whether a message of the system may be there, for a finger that is meant for whatever is seen at this place
     * @param led whether the model's own input may have brought up another app there */
    fun reaches(target: Target, side: Int, x: Int, y: Int, typing: Boolean, message: Boolean = true, led: Boolean = false): Boolean {
        val all = windows
        val area = android.graphics.Region()
        val top = all.firstOrNull { (it.isApp || it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || !message && it.isAbove()) &&
            area.also { box -> box.setEmpty(); it.getRegionInScreen(box) }.contains(x, y) }
            // A menu or a question gets every finger in its half, and most of them close then. Android does not list what lies behind.
            ?: return side < 0 || boxes(all)?.getOrNull(side)?.let { it.contains(x, y) && foremost(all, it)?.id == target.panes.getOrNull(side)?.id } == true
        if (top.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return typing
        if (!top.isApp) return false
        val known = target.panes.indexOfFirst { it.id == top.home }
        if (known >= 0) return known == side
        // The app has opened another window since. Or somebody else has, and whoever looks may not have come to it yet.
        val half = boxes(all)?.getOrNull(side) ?: return false
        return half.contains(x, y) && top.inside(half) && into(top)?.let { !it.barred && (led || it.app == target.panes.getOrNull(side)?.app) } == true
    }

    /** Something that lies over the apps and belongs to none of them: a message, a question, the shade, a bubble. The bars along the
     * edges of the screen are always there. */
    private fun AccessibilityWindowInfo.isAbove(): Boolean {
        if (type != AccessibilityWindowInfo.TYPE_SYSTEM || displayId != 0) return false
        val box = android.graphics.Region().also(::getRegionInScreen).bounds
        val screen = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        return minOf(box.width(), box.height()) > 64 * resources.displayMetrics.density || box.width() < screen.width() && box.height() < screen.height()
    }
    /** Whether such a window lies over a half of the screen. The shade would have the focus if that were not in its park. */
    private fun covered(all: List<AccessibilityWindowInfo>): Boolean {
        val area = android.graphics.Region()
        return boxes(all).orEmpty().any { half -> all.firstOrNull { (it.isApp || it.isAbove()) &&
            area.also { box -> box.setEmpty(); it.getRegionInScreen(box) }.contains(half.centerX(), half.centerY()) }?.isApp == false }
    }

    private val AccessibilityWindowInfo.place get() = android.graphics.Rect().also(::getBoundsInScreen)
    private val android.graphics.Rect.size get() = width() * height()
    /** Whether this is a page, and not a menu or a question. */
    private fun AccessibilityWindowInfo.fills(half: android.graphics.Rect) = place.size >= half.size / 10 * 9
    /** Whether nothing of what was at this place shows beside this window. A page can have black bars there, and says of itself that it
     * is one. */
    private fun AccessibilityWindowInfo.hides(half: android.graphics.Rect, other: android.graphics.Rect?): Boolean {
        val open = android.graphics.Rect(half).apply { if (other != null) intersect(other) }
        return id in pages || place.run { intersect(open) && size >= open.size / 10 * 9 }
    }
    /** The last windows that have said that they are as large as Android lets them be. Dialogs and menus do not. */
    private val pages = lately<Boolean>()
    /** When Android has told that each of the last windows is there. */
    private val since = lately<Long>()
    private fun <T> lately(): MutableMap<Int, T> = java.util.Collections.synchronizedMap(object : LinkedHashMap<Int, T>() {
        override fun removeEldestEntry(eldest: Map.Entry<Int, T>) = size > 64
    })
    /** Whether Android had told of this window by then. */
    fun knew(id: Int, by: Long) = since[id].let { it != null && it < by }
    /** Whether a page with the focus in a password field is in sight although Android does not list it. A menu or a question takes every
     * finger, so nothing counts as open behind it, and yet it leaves most of that free. The page has gone as soon as another one is in its
     * place, until Android lists it again. Only the system answers. */
    private fun veiled(all: List<AccessibilityWindowInfo>): Boolean {
        if (locked.isEmpty()) return false
        val screen = getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
        val halves = boxes(all) ?: listOf(screen)
        return locked.count { (id, lock) ->
            val window = all.firstOrNull { it.id == id }
            if (window != null) { lock.place = window.place; lock.gone = false }
            else if (!lock.gone) lock.gone = halves.filter { android.graphics.Rect.intersects(it, lock.place ?: screen) }
                .all { half -> foremost(all, half)?.hides(half, lock.place) == true }
            window == null && !lock.gone
        } > 0
    }
    /** Whether something smaller than an app is up in this half: a menu, a list, a question. Some of these close when a finger comes down
     * elsewhere. Only the system answers. */
    fun menu(half: android.graphics.Rect) = windows.any { it.isApp && it.inside(half) && (it.home != it.id || !it.fills(half)) }

    /** Whether a finger here lands in this window, or in one that belongs to it. Only the system answers. */
    fun shows(id: Int, x: Int, y: Int): Boolean {
        val area = android.graphics.Region()
        // Fingers go through Joyride's own windows.
        return windows.firstOrNull { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
            area.also { box -> box.setEmpty(); it.getRegionInScreen(box) }.contains(x, y) }?.home == id
    }

    /** The window at a place on a screen that is whole. Only the system answers, unless that is not the one in front.
     * @param front what is to be scrolled. It can be the system's own. @param led see [reaches]
     * @return the page there, also when something that belongs to it lies above: the handle of a cursor comes and goes as it scrolls. Null
     * when the keyboard or a message of the system lies there, or something that is not for the model. A notification that has just come
     * never has the focus. */
    fun top(front: Target, x: Int, y: Int, led: Boolean): Int? {
        val area = android.graphics.Region()
        val top = windows.firstOrNull { (it.isApp || it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || it.isAbove()) &&
            area.also { box -> box.setEmpty(); it.getRegionInScreen(box) }.contains(x, y) } ?: return front.id
        return top.home.takeIf { it == front.id || top.isApp && into(top)?.let { inside -> !inside.barred && (led || inside.app == front.app) } == true }
    }

    /** The two halves, first the upper or left one. Empty on a screen that is not split, and while something lies
     * over both. Null while one of them has no window yet, or shows what the model may not see. */
    private fun panes(all: List<AccessibilityWindowInfo>, focused: AccessibilityWindowInfo, app: String, beside: java.util.concurrent.Future<Inside?>?): List<Pane>? {
        val boxes = boxes(all) ?: run { tornAt = 0; return emptyList() }
        if (focused.type != AccessibilityWindowInfo.TYPE_APPLICATION) return emptyList()
        val own = android.graphics.Rect().also(focused::getBoundsInScreen)
        val edge = (40 * resources.displayMetrics.density).toInt()
        if (boxes.all { android.graphics.Rect.intersects(it, android.graphics.Rect(own).apply { inset(edge, edge) }) }) return emptyList()
        if (boxes.all { half -> focused.inside(half) || far(all, focused, half) != null }) tornAt = 0
        return boxes.map { half ->
            if (focused.inside(half)) return@map Pane(focused.id, app, half)
            val window = far(all, focused, half) ?: return if (torn()) emptyList() else null
            val other = (if (beside == null) into(window) else runCatching { beside.get() }.getOrNull()) ?: return null
            if (other.barred) { hidden = true; return null }
            Pane(window.id, other.app, half).apply { editor = other.editor }
        }
    }

    /** Both halves of a split screen while the focus waits in neither of them. */
    private fun both(all: List<AccessibilityWindowInfo>): Target? {
        // It cannot take the focus from there, and nobody knows whether it wants to.
        val new = all.filter { it.id != park && it.id !in familiar }
        if (covered(all) || veiled(all) || all.any { locked(it.id) } || new.any { it.isApp && into(it)?.barred == true }) { hidden = true; return null }
        val halves = boxes(all) ?: return null
        val windows = halves.map { half -> foremost(all, half) ?: return null }
        if (new.any { it.home == it.id } || windows[0].id == windows[1].id) return null
        val other = aside.submit<Inside?> { into(windows[1]) }
        val insides = listOf(into(windows[0]), runCatching { other.get() }.getOrNull())
        if (insides.any { it?.barred == true }) { hidden = true; return null }
        val panes = insides.mapIndexed { i, inside -> Pane(windows[i].id, inside?.app ?: return null, halves[i]).apply { editor = inside.editor } }
        alone = true
        val last = panes.firstOrNull { it.id == latest } ?: panes[0]
        return Target(last.id, last.app, all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id, null, null, panes)
    }

    private var tornAt = 0L
    /** A busy phone sometimes forgets to put the halves back when the keyboard goes, and says that both apps are in one
     * of them. That can last. Then the screen counts as whole, so that the model sees it and can leave. */
    private fun torn(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (tornAt == 0L) tornAt = now
        return now - tornAt > TORN_MS
    }

    private fun far(all: List<AccessibilityWindowInfo>, focused: AccessibilityWindowInfo, half: android.graphics.Rect) =
        foremost(all, half).takeIf { it?.id != focused.id }

    /** What a window beside the focused one shows. @param barred it is not for the model
     * @param editor the field that has the keys as soon as the window has the focus */
    private class Inside(val app: String, val barred: Boolean, val editor: AccessibilityNodeInfo?)
    private fun into(window: AccessibilityWindowInfo): Inside? {
        val root = window.root ?: return null
        val app = root.packageName?.toString() ?: return null
        val asked = android.os.SystemClock.uptimeMillis()
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val secret = field != null && (field.isPassword || SkydiveEditor.sensitive(field.inputType))
        if (secret) lock(window.id, field) else if (field?.isEditable == true && !bare(window.id)) unlock(window.id, asked)
        return Inside(app, !allowed(window.type, app, root) || secret, field?.takeIf { it.isEditable }).forgotten()
    }

    /** Whoever asks the user for a permission or an installation in the name of Android. Every maker can have a package of its own for that, and
     * Android finds it like this too (PackageManager.buildRequestPermissionsIntent). */
    private val askers by lazy { listOf("android.content.pm.action.REQUEST_PERMISSIONS", "android.content.pm.action.CONFIRM_INSTALL").flatMapTo(HashSet()) { asks ->
        packageManager.queryIntentActivities(android.content.Intent(asks), android.content.pm.PackageManager.ResolveInfoFlags.of(0)).map { it.activityInfo.packageName } } }
    private fun allowed(type: Int, app: String, root: AccessibilityNodeInfo?) = app != packageName && app !in askers && navigationAllowed(type, app, root)

    /** Whether a window that has just come up is not for the model. Nobody else is asked. */
    fun foreign(id: Int) = windows.firstOrNull { it.id == id && (it.isApp || it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isFocused) }?.let(::into)?.barred == true

    /** Windows that were in a password field when the focus went elsewhere, and that field where Android names it.
     * A browser says nothing of the focus in its page while the other half of a split screen has it. */
    private val locked = java.util.concurrent.ConcurrentHashMap<Int, Lock>()
    private class Lock(val field: AccessibilityNodeInfo?, /** Where the window was when Android last listed it. */ @Volatile var place: android.graphics.Rect?,
        /** Whether it has hidden what is typed into it. */ val dots: Boolean) {
        val at = android.os.SystemClock.uptimeMillis()
        /** Another page has been in its place since. */
        @Volatile var gone = false
    }
    private fun lock(window: Int, field: AccessibilityNodeInfo?) {
        val all = windows
        if (locked.size > 8) locked.entries.filter { (id, _) -> all.none { it.id == id } }.minByOrNull { it.value.at }?.let { locked.remove(it.key) }
        val old = locked[window]
        locked[window] = Lock(field, all.firstOrNull { it.id == window }?.place ?: old?.place, field != null && (field.isPassword || old?.dots == true && old.field == field))
    }
    /** Whether a field that has hidden its letters shows them now: somebody has pressed the eye beside it. Many apps and pages make a plain
     * field of it then, which says nothing of a password. It still holds one, wherever the focus goes. */
    private fun bare(window: Int) = locked[window]?.takeIf { it.dots }?.field?.let {
        it.refresh() && !it.isPassword && it.isVisibleToUser && (it.isFocused || !it.text.isNullOrEmpty() && !it.isShowingHintText) } == true
    /** Unless the field has taken the focus since [asked], when the window was asked. */
    private fun unlock(window: Int, asked: Long) { locked[window]?.let { if (it.at < asked) locked.remove(window, it) } }
    /** Also between two sessions. The next one may begin while another window has the focus. */
    private fun note(event: AccessibilityEvent) {
        val window = event.windowId
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            // Of a field in its page a browser says no more than this. But an app may only have written something into one.
            if (event.isPassword || locked.containsKey(window)) noted = aside.submit { event.source?.let {
                if (it.isFocused) { if (it.isPassword) lock(window, it) else if (!bare(window)) locked.remove(window) } } }
        } else if (event.isPassword) noted = aside.submit { lock(window, event.source) }
        else if (event.className == "android.widget.EditText" && locked.containsKey(window)) noted = aside.submit { if (!bare(window)) locked.remove(window) }
    }
    /** The last of these that somebody had to be asked about. */
    @Volatile private var noted: java.util.concurrent.Future<*>? = null
    private fun locked(window: Int): Boolean {
        val lock = locked[window] ?: return false
        val asked = android.os.SystemClock.uptimeMillis()
        // The page has gone, and the field with it. An app that takes too long to answer has said nothing. And nobody hears anything of a
        // window that a menu has just come up over.
        if (lock.field == null || lock.field.refresh() || android.os.SystemClock.uptimeMillis() - asked > 1_000 ||
            windows.firstOrNull { it.id == window }?.root == null) return true
        locked.remove(window, lock)
        return false
    }
    /** Whether the focus is in a password field of the window that has it. The keyboard may not have come there yet, and a browser names no
     * field at all. */
    private fun shut(window: Int) = locked[window]?.field?.let { it.refresh() && it.isFocused && it.isPassword } == true
    /** The window that has the focus, and since when. */
    private var front = -1
    private var frontAt = 0L
    /** The one that had it before it was parked. */
    private var latest = -1
    /** All windows that were there when it was last in one of two halves and nothing else was in sight. */
    private var familiar = emptySet<Int>()

    // Each of the two apps answers when it has time. Ask both at once. The thread goes when nobody needs it.
    private val aside = java.util.concurrent.ThreadPoolExecutor(1, 1, 10, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue()) { Thread(it, "window beside") }.apply { allowCoreThreadTimeOut(true) }

    private val AccessibilityNodeInfo.isPage get() = className == "android.webkit.WebView"
    /** Android's own old lists drop a scroll too when their window loses the focus, once they have been thrown. */
    private val AccessibilityNodeInfo.forgets get() = isPage || className?.toString() in setOf("android.widget.ListView", "android.widget.GridView",
        "android.widget.ExpandableListView", "android.widget.AbsListView")
    /** The deepest nodes under a point, outermost first. @param pages whether to look into a web page too. Else that comes last. */
    private fun under(x: Int, y: Int, pages: Boolean = true): List<AccessibilityNodeInfo> {
        val path = mutableListOf<AccessibilityNodeInfo>()
        val box = android.graphics.Rect()
        var node = root(x, y)
        while (node != null && path.size < 60) {
            path.add(node)
            if (!pages && node.isPage) break
            val from: AccessibilityNodeInfo = node
            node = (from.childCount - 1 downTo 0).firstNotNullOfOrNull { i ->
                from.getChild(i)?.takeIf { it.isVisibleToUser && box.also(it::getBoundsInScreen).contains(x, y) }
            }
        }
        return path.forgotten()
    }

    /** What a finger at this point would scroll. @param area the list or page itself
     * @param page whether a browser has it. True also when nobody says. */
    class Scroll(val area: android.graphics.Rect?, val page: Boolean)
    fun scrollable(x: Int, y: Int) = under(x, y).let { path -> Scroll(path.lastOrNull { it.isScrollable }
        ?.let { android.graphics.Rect().also(it::getBoundsInScreen) }, path.isEmpty() || path.any { it.forgets }) }

    /** Whether a finger here lands on a web page. Null when nobody says. */
    fun page(x: Int, y: Int) = under(x, y, false).lastOrNull()?.isPage

    /** Whether an app keeps every finger that comes down beside one of its own, wherever that is. It says so in the look of a screen, often to
     * let nobody press two buttons at once. Nobody tells which look the screen in front has, so one is enough. Up to Android 15. */
    fun greedy(app: String): Boolean = greedy.getOrPut(app) {
        runCatching {
            val info = packageManager.getPackageInfo(app, android.content.pm.PackageManager.GET_ACTIVITIES)
            val looks = info.activities.orEmpty().mapTo(HashSet()) { it.themeResource } + (info.applicationInfo?.theme ?: 0)
            val resources = createPackageContext(app, 0).resources
            (looks - 0).any { look ->
                val shares = resources.newTheme().apply { applyStyle(look, true) }.obtainStyledAttributes(intArrayOf(android.R.attr.windowEnableSplitTouch))
                !shares.getBoolean(0, true).also { shares.recycle() }
            }
        }.getOrDefault(false)
    }
    private val greedy = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Where the keyboard begins, if it is up. A scroll that starts on it types or does nothing. */
    fun keyboardTop(all: List<AccessibilityWindowInfo> = windows) = all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let {
        android.graphics.Region().also(it::getRegionInScreen).bounds.takeIf { box -> box.height() > 80 * resources.displayMetrics.density }?.top
    }

    /** Whether a field takes words from a keyboard now, shown or not. */
    val listening get() = inputMethod?.currentInputStarted == true

    /** Whether the keyboard stays away. Words go straight into their field. The keyboard would cover half the screen,
     * take its time to come and go, and push the halves of a split screen about. */
    @Volatile var quiet = false
        private set
    /** Keep the keyboard away while the model works. One that is up stays until it goes: nothing on the screen may move
     * between a picture and the touch it led to. */
    @Synchronized fun hush(still: () -> Boolean) {
        if (!quiet && SkydiveForeground.active != null && keyboardTop() == null && still())
            quiet = softKeyboardController.setShowMode(SHOW_MODE_HIDDEN)
    }
    /** The keyboard comes again when a field next asks for it. An app that has asked in vain still believes that it has
     * the keyboard, and would not ask. It learns the truth when the keyboard is sent away, so that happens once more.
     * @param again even if it may come already, as long as it has not
     * @param last the work is over, and nobody watches the user's finger any more */
    @Synchronized fun unhush(again: Boolean = false, last: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        spare = if (last) 2 else 0
        if (!quiet && !(again && keyboardTop() == null)) {
            // A finger may have brought the keyboard back just before the end.
            if (last && now - loudAt < 2 * LATE_MS) main.postDelayed(late, LATE_MS)
            return
        }
        loudAt = now
        quiet = false
        turn = 0
        louder.run()
    }
    private var turn = 0
    private val louder: Runnable = object : Runnable {
        override fun run(): Unit = synchronized(this@SkydiveWindows) {
            main.removeCallbacks(this)
            if (quiet) return
            softKeyboardController.setShowMode(if (turn == 1) SHOW_MODE_HIDDEN else SHOW_MODE_AUTO)
            if (++turn < 3) main.postDelayed(this, TURN_MS)
            else if (spare > 0) { spare--; main.postDelayed(late, LATE_MS) }
        }
    }
    private var spare = 0
    private var loudAt = 0L
    /** A finger may have come to a field while the keyboard was sent away once more. It asked in vain too. */
    private val late: Runnable = Runnable {
        if (!quiet && SkydiveForeground.active == null && listening && keyboardTop() == null) { turn = 1; louder.run() }
    }

    /** An item of a list that sorts its touches by what made them, and throws away those of a service.
     * Android's own file list and file picker do. Such a list offers services a long press that the view
     * itself does not have, so the press can be asked for instead. */
    private fun item(path: List<AccessibilityNodeInfo>, x: Int, y: Int): AccessibilityNodeInfo? {
        // The list may have moved since Android last told us where things are.
        return askable(path)?.takeIf {
            it.refresh() && it.isVisibleToUser && android.graphics.Rect().also(it::getBoundsInScreen).contains(x, y) }
    }

    private val lists by lazy { getSharedPreferences("lists", MODE_PRIVATE) }
    /** Whether an app is known to have such a list. */
    fun asks(app: String?) = app != null && (app in ASKED || lists.contains(app))
    /** Look for such a list under a press that is going out. If there is one, this press is lost, and the model sees
     * that. The next ones will not be. */
    fun learn(app: String, x: Int, y: Int) {
        if (runCatching { place(x, y, false).item }.getOrNull() != null) lists.edit().putBoolean(app, true).apply()
    }

    /** What a finger here would press. @param item to be asked for the press instead of touching it
     * @param page whether it is on a web page. Null when nobody says. */
    class Place(val item: AccessibilityNodeInfo?, val editable: Boolean, val page: Boolean?)
    /** @param fields whether it matters if there is a field. Nothing in a web page is ever asked, and every step into
     * one waits for the browser. */
    fun place(x: Int, y: Int, fields: Boolean) = under(x, y, fields).let { path ->
        val page = if (path.isEmpty()) null else path.any { it.isPage }
        Place(if (page == true) null else item(path, x, y), path.lastOrNull()?.isEditable == true, page)
    }

    /** The app's own notification or tile. Only the user may press those. */
    fun own(x: Int, y: Int): Boolean {
        if (windows.firstOrNull { it.isFocused }?.root?.packageName != "com.android.systemui") return false
        val name = getString(R.string.brand) // In the name of the app, its tile and the title of its notification.
        // The whole shade contains the notification too. Look only at pieces the size of one.
        val limit = resources.displayMetrics.heightPixels / 2
        return under(x, y).any { node ->
            android.graphics.Rect().also(node::getBoundsInScreen).height() < limit &&
                (node.contentDescription?.contains(name) == true || node.findAccessibilityNodeInfosByText(name).isNotEmpty())
        }
    }

    /** The browser's address field. Only a touch on it reliably brings the keyboard. */
    fun addressBar(window: Int): android.graphics.Rect? {
        val root = windows.firstOrNull { it.id == window }?.root ?: return null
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
    /** Whether the last look found the two apps of a split screen and nothing over them, and nothing has come up since. */
    val pair get() = settled == arrivals
    @Volatile private var settled = -1
    /** Whether the last look found the focus in the window where it waits, and the number of that. See [SkydivePark] */
    @Volatile var parked = false
        private set
    @Volatile var park = -1
    /** Counts the windows that have come up. A look that began before one says nothing of it. */
    @Volatile private var arrivals = 0
    /** When the last one did. It takes a moment to get the focus. Until then it looks like something that is always there. */
    @Volatile private var arrivedAt = -SETTLES_MS
    private val settle = Runnable { SkydiveForeground.active?.observe() }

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
            // While the focus waits elsewhere nobody knows which window this is about.
            binding = if (window != null && window.isActive && window.id != park && attribute.packageName != null)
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
                      val input: Binding? = null, val panes: List<Pane> = emptyList(), val torn: Boolean = false) {
        /** The half under a point. Null beside both, and on a screen that is not split. */
        fun pane(x: Float, y: Float) = panes.getOrNull(side(x, y))
        /** Its number. -1 beside both. */
        fun side(x: Float, y: Float) = panes.indexOfFirst { it.box.contains(x.toInt(), y.toInt()) }
        /** The apps in front, each in its place. */
        val apps get() = if (panes.isEmpty()) listOf(app) else panes.map { it.app }
        /** Whether the same windows are in front. In a split screen the focus goes back and forth between two of them. */
        fun beside(other: Target) = if (panes.isEmpty() || other.panes.isEmpty()) id == other.id && app == other.app
            else panes.map { it.id to it.app } == other.panes.map { it.id to it.app }
        /** The half that still has the window it had then. -1 for none. */
        fun stays(then: Target) = panes.indices.firstOrNull { i -> then.panes.getOrNull(i)?.let { it.id == panes[i].id && it.app == panes[i].app } == true } ?: -1
    }
    /** Asks other processes, some of which are slow to answer. Not for the main thread. */
    fun target(): Target? {
        hidden = false
        waits = false
        alone = false
        val before = arrivals
        val calm = android.os.SystemClock.uptimeMillis() - arrivedAt > SETTLES_MS
        runCatching { noted?.get() }
        // Said once, at the end. Someone may ask in the meantime whether the model may press.
        return find(calm).forgotten().also { barred = hidden; parked = waits; settled = if (alone && calm) before else -1 }
    }
    /** What [target] says, as far as words for one half need it, while that still has the window that was last seen there. Only this one is asked.
     * The other half may be on its way to another page, when nobody has the focus and nobody can say anything of it, or busy with that.
     * @return null when everybody has to be asked: a password or a question may be there, or a window that nobody knows yet. */
    fun half(last: Target, side: Int): Target? {
        if (away() || secret?.let { android.os.SystemClock.uptimeMillis() < it.second } == true) return null
        val all = windows
        val pane = last.panes.getOrNull(side) ?: return null
        val window = all.firstOrNull { it.id == pane.id } ?: return null
        val focused = all.firstOrNull { it.isFocused }
        if (focused != null && last.panes.none { it.id == focused.id } || boxes(all)?.getOrNull(side)?.let { foremost(all, it)?.id } != pane.id ||
            covered(all) || veiled(all) || all.any { locked.containsKey(it.id) }) return null
        val typed = inputMethod?.takeIf { it.currentInputStarted }?.currentInputEditorInfo
        if (typed != null && SkydiveEditor.sensitive(typed.inputType)) return null
        val inside = into(window)?.takeIf { !it.barred && it.app == pane.app } ?: return null
        return Target(focused?.id ?: -1, focused?.let { one -> last.panes.first { it.id == one.id }.app } ?: "", last.keyboard, inside.editor.takeIf { focused?.id == pane.id }, null,
            last.panes.map { if (it === pane) Pane(it.id, it.app, it.box).apply { editor = inside.editor } else it })
    }
    private fun away() = instance !== this || getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
        !getSystemService(PowerManager::class.java)!!.isInteractive
    private var hidden = false
    private var waits = false
    private var alone = false
    /** @param calm whether everything that is there had the time to take the focus */
    private fun find(calm: Boolean): Target? {
        if (away()) return null
        val all = windows
        val focused = all.firstOrNull { it.isFocused } ?: return null
        if (focused.displayId != 0) return null
        if (focused.id == park) {
            waits = true
            front = -1
            return both(all)
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (focused.id != front) { front = focused.id; frontAt = now }
        // Whatever comes of this look: a page that has gone from sight is only seen to do so while the next one is there.
        // And a panel of the system leaves a part of it in sight, or lets it shine through.
        val veiled = veiled(all)
        latest = focused.id
        val beside = boxes(all)?.firstOrNull { !focused.inside(it) }?.let { far(all, focused, it) }?.let { window -> aside.submit<Inside?> { into(window) } }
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
        if (!allowed(focused.type, pkg, root)) { hidden = true; return null }
        // On the way out of the app its page is still in front, with whatever stands in that field.
        secret?.let { (app, until) -> if (app == pkg && android.os.SystemClock.uptimeMillis() < until) { hidden = true; return null } }
        val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field != null && (field.isPassword || SkydiveEditor.sensitive(field.inputType))) { lock(focused.id, field); hidden = true; return null }
        // A browser may show its page as one box, without the field inside. The keyboard still knows what it serves.
        // Elsewhere the tree is right: the keyboard is not told when a field goes away and nothing takes its place.
        val typed = inputMethod?.takeIf { it.currentInputStarted }?.currentInputEditorInfo
        if (typed != null && typed.packageName == pkg && SkydiveEditor.sensitive(typed.inputType) && (field ?: root)?.isUnclear() != false) {
            lock(focused.id, field)
            hidden = true
            return null
        }
        if (bare(focused.id)) { hidden = true; return null }
        // The focus has just come back to this window. Its page takes a moment to say where it is now.
        if (field?.isEditable != true && (shut(focused.id) || now - frontAt < LEAVING_MS && locked(focused.id))) { hidden = true; return null }
        // No field is an answer only while Android still lets anybody ask. A menu may have come up over the page just now.
        if (field == null && input == null && locked.containsKey(focused.id) && root?.refresh() != true) { hidden = true; return null }
        unlock(focused.id, now)
        // Whatever has the focus now: half of a split screen, a floating window or a box of the same app leaves
        // the page beside or behind it in sight, and what stands in its field.
        if (veiled || all.any { it.id != focused.id && locked(it.id) }) { hidden = true; return null }
        // The picture shows both halves. What the model may not see in one of them hides the whole screen.
        val panes = panes(all, focused, pkg, beside) ?: return null
        alone = panes.isNotEmpty() && all.count { it.isApp && it.home == it.id } == panes.size && !covered(all)
        if (alone && calm) familiar = all.mapTo(HashSet()) { it.id }
        panes.firstOrNull { it.id == focused.id }?.editor = field?.takeIf { it.isEditable }
        return Target(focused.id, pkg, all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.id,
            field?.takeIf { it.isEditable }, input, panes, tornAt > 0)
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

private fun AccessibilityNodeInfo.first(limit: Int, wanted: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    val pending = ArrayDeque(listOf(this))
    repeat(limit) {
        val node = pending.removeFirstOrNull() ?: return null
        if (wanted(node)) return node
        for (i in 0 until minOf(node.childCount, limit)) node.getChild(i)?.let(pending::addLast)
    }
    return null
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
