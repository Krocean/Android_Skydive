package inc.`fun`.joyride.skydive

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import inc.`fun`.joyride.R
import org.json.JSONObject
import kotlin.math.roundToInt

/** The cursor, ink and messages never intercept user touches. */
internal class SkydiveOverlays(private val ax: SkydiveWindows, announcementMs: Long,
    private val touched: (search: Boolean) -> Unit = {}, keys: SessionKeys? = null) : AutoCloseable {
    enum class State(val text: Int, val color: Int) {
        CONNECTING(R.string.state_connecting, 0xffa6a6b0.toInt()), LISTENING(R.string.state_listening, 0xff7ee2a8.toInt()),
        WORKING(R.string.state_working, 0xff8ab8ff.toInt()), PAUSED(R.string.state_paused, 0xffffc66b.toInt()),
        ASKING(R.string.state_asking, 0xffffc66b.toInt()), MUTED(R.string.state_muted, 0xffffc66b.toInt()), OFFLINE(R.string.state_offline, 0xffff9a8f.toInt())
    }
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private fun dp(v: Int) = (v * ax.resources.displayMetrics.density).roundToInt()
    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private val topInset = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    private val banner = SkydiveAnnouncement(ax, announcementMs)
    private val pointer = SkydivePointer(ax, moved = ::covered)
    /** On a split screen each half has its own. */
    private val other = SkydivePointer(ax, true, ::covered)
    private val pointers = listOf(pointer, other)
    private var last = pointer
    private var second: Rect? = null
    private fun hand(x: Float, y: Float) = if (second?.contains(x.toInt(), y.toInt()) == true) other else pointer
    private val ink = SkydiveInk(ax) { x, y -> hand(x, y).let { it.trace(x, y); aside(it) } }
    private val sign = SkydiveSign(ax, topInset, keys, { touched(false) }) { covered() }
    val finder = SkydiveFinder(ax, { touched(true) }, ::restyle) { view ->
        if (view != null) wm.addView(view, layout(minOf(wm.maximumWindowMetrics.bounds.width() - dp(24), dp(280)), WRAP_CONTENT,
            FLAG_NOT_TOUCH_MODAL).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(4)
            title = "Autofriend app search"
        }) else sheet?.let { if (it.isAttachedToWindow) wm.removeViewImmediate(it) }
        sheet = view
    }
    private var sheet: View? = null
    // Android reports every finger that lands anywhere, without saying where. Injected touches carry no device.
    private val watcher = View(ax).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setOnTouchListener { _, event ->
            if (event.deviceId > 0 && (event.actionMasked == MotionEvent.ACTION_OUTSIDE || event.actionMasked == MotionEvent.ACTION_DOWN) &&
                !sign.answers(event.rawX, event.rawY)) touched(false)
            true
        }
    }
    private val layer = FrameLayout(ax).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ink, MATCH_PARENT, MATCH_PARENT)
        for (one in pointers) addView(one, MATCH_PARENT, MATCH_PARENT)
        addView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START))
        addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (oldR > oldL && r - l != oldR - oldL) post { sign.place(); banner.dismiss(); ink.clear() }
        }
    }
    // Where Joyride itself covers the app, in screen pixels, and since when. Read by the capture thread.
    private class Drawn(val from: Long, val boxes: List<RectF>) {
        /** When Android took the drawing. A busy phone does so well after it was made. */
        @Volatile var taken = from + SLOW_MS
    }
    @Volatile private var drawn = listOf(Drawn(0, emptyList()))
    init {
        show(State.CONNECTING)
        pointer.connecting()
        layer.viewTreeObserver.addOnPreDrawListener { covered(); true }
        wm.addView(layer, layout(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON))
        wm.addView(watcher, layout(1, 1, FLAG_NOT_TOUCH_MODAL or FLAG_WATCH_OUTSIDE_TOUCH))
        sign.attach()
    }

    /** @param change what moves without the layer being drawn again. */
    private fun covered(change: SurfaceControl.Transaction? = null) {
        val now = android.os.SystemClock.uptimeMillis()
        val boxes = pointers.flatMap { it.boxes() } + listOf(banner).filter { it.visibility == View.VISIBLE && it.width > 0 }
            .map { RectF(it.x, it.y, it.x + it.width, it.y + it.height) } + sign.boxes() + ink.boxes()
        if (boxes == drawn.last().boxes) return
        val next = Drawn(now, boxes)
        if (change != null) change.addTransactionCommittedListener(Runnable::run) { next.taken = android.os.SystemClock.uptimeMillis() }
        else if (layer.isAttachedToWindow)
            layer.viewTreeObserver.registerFrameCommitCallback { next.taken = android.os.SystemClock.uptimeMillis() }
        drawn = drawn.filterIndexed { i, _ -> (drawn.getOrNull(i + 1)?.from ?: now) > now - KEEP_MS } + next
    }

    /** The user's own controls. The model never presses them. */
    fun holds(point: PointF) = sign.reach().any { it.contains(point.x, point.y) }

    /** A pull from the top or bottom edge goes to Android, whatever the app shows there. One that would start on the
     * state sign starts beside it. */
    fun edge(at: PointF): Boolean {
        if (at.y >= layer.height - dp(20)) return layer.height > 0
        if (at.y >= topInset) return false
        sign.reach().firstOrNull { it.contains(at.x, at.y) }?.let { at.x = it.right + dp(8) }
        return true
    }

    val asking get() = sign.asking
    /** Put a question to the user. Only a finger or a screen reader answers it. False if one is open already. */
    fun ask(question: String, answer: (Boolean) -> Unit) = sign.ask(question, answer)
    fun withdraw() = sign.withdraw()

    /** How much of the screen's height is status bar. */
    val bar get() = topInset / layer.height.coerceAtLeast(topInset + 1).toFloat()

    /** The boxes that were covered in a picture the display showed at [shown], on a grid that
     * spans the whole screen: left, top, right, bottom. */
    fun cover(columns: Int, rows: Int, shown: Long): IntArray {
        val drawn = drawn
        val all = drawn.filterIndexed { i, it -> it.from <= shown + 20 && (drawn.getOrNull(i + 1)?.taken ?: shown) + LATE_MS >= shown }
            .flatMap { it.boxes }.distinct()
        val sx = columns / layer.width.coerceAtLeast(1).toFloat()
        val sy = rows / layer.height.coerceAtLeast(1).toFloat()
        val out = IntArray(all.size * 4)
        all.forEachIndexed { i, box ->
            out[i*4] = (box.left * sx).toInt() - 1
            out[i*4+1] = (box.top * sy).toInt() - 1
            out[i*4+2] = (box.right * sx).toInt() + 2
            out[i*4+3] = (box.bottom * sy).toInt() + 2
        }
        return out
    }

    fun show(value: State) {
        sign.show(value.text, value.color)
    }

    fun connected() = pointer.ready()

    /** The halves of a split screen, or none. */
    fun split(halves: List<Rect>) {
        second = halves.getOrNull(1)
        if (second == null) { other.hide(); last = pointer }
        other.targetChanged(second != null)
    }

    /** Where the model pointed last in this window. Its words belong there. */
    private var about: PointF? = null
    fun about(place: PointF) { about = place }
    private var picture: Grid? = null
    private var keyboard: Int? = null

    /** @param grid the last picture, to keep the words off what the app shows. @param floor where the keyboard begins. */
    fun announce(value: String, grid: Grid?, floor: Int?): Boolean {
        if (layer.width == 0 || !banner.show(value)) return false
        picture = grid
        keyboard = floor
        seat(value.length)
        return true
    }

    private var wordy = 0
    private fun InkMarks.Box.frame() = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    private fun RectF.box() = InkMarks.Box(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
    private var seat: InkMarks.Box? = null

    /** Find a place for the words, beside what they are about and clear of the pointers and the marks. */
    private fun seat(length: Int) {
        wordy = length
        val grid = picture
        val floor = keyboard
        val room = InkMarks.Box(dp(12), topInset + dp(8), layer.width - dp(12), minOf(floor ?: layer.height, layer.height - dp(24)) - dp(8))
        // One wide shape and one that fits beside something.
        val sizes = (if (length > 120) listOf(340, 264) else listOf(264, 156))
            .map { banner.fit(minOf(room.right - room.left, dp(it)), (room.bottom - room.top).coerceAtLeast(1)) }
        val sx = (grid?.width ?: 0) / layer.width.toFloat()
        val sy = (grid?.height ?: 0) / layer.height.toFloat()
        val place = Placing.find(sizes, room, about?.let { it.x to it.y }, about?.let { hand(it.x, it.y).reach(it) },
            ink.boxes().map { it.box() } + pointers.mapNotNull { it.spot }, dp(8)) {
            grid?.busy((it.left * sx).toInt(), (it.top * sy).toInt(), (it.right * sx).toInt() + 1, (it.bottom * sy).toInt() + 1) ?: 0f
        }
        banner.layoutParams = (banner.layoutParams as FrameLayout.LayoutParams).apply {
            width = place.right - place.left
            leftMargin = place.left
            topMargin = place.top
        }
        seat = place
        // There was no free place. Words are worth more than the pointer.
        for (one in pointers) if (one.spot?.intersects(place) == true) one.hide()
    }

    /** The words give way to a pointer or a mark that comes to where they are. */
    private fun giveWay() {
        val from = seat ?: return
        if (!banner.reading) return
        seat(wordy)
        seat?.let { if (it != from) banner.glide((from.left - it.left).toFloat(), (from.top - it.top).toFloat()) }
    }

    /** A pointer never lies on words. */
    private fun aside(one: SkydivePointer) {
        val spot = one.spot ?: return
        if (banner.reading && seat?.intersects(spot) == true || ink.words().any { RectF.intersects(it, spot.frame()) }) one.hide()
    }

    /** The user wished for another cursor. False when nobody can tell what they want. */
    fun restyle(words: String): Boolean {
        val next = CursorWords.read(words, CursorStyle.of(ax), CursorStyle.hasOwn(ax)) ?: return false
        next.save(ax)
        pointer.present()
        if (last === other) other.present()
        return true
    }

    /** Text goes into a field. As on a desktop, the pointer is away until it moves again. */
    fun typing(field: Rect?) {
        for (one in pointers) if (field == null || one === hand(field.exactCenterX(), field.exactCenterY())) one.hide()
    }

    /** The user took over. Whatever Joyride shows goes at once. */
    fun hush() { banner.leave(); ink.leave(true) }

    /** Words beside the last place may lie on the next one. */
    fun unveil(at: PointF) {
        val near = dp(20)
        if (RectF(banner.x - near, banner.y - near, banner.x + banner.width + near, banner.y + banner.height + near).contains(at.x, at.y)) banner.leave()
    }

    /** The model goes on. Its marks were about the screen as it was. */
    fun stepping(moves: Boolean) {
        ink.leave(moves)
        if (moves) banner.leave()
    }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            banner.dismiss()
            return true
        }
        if (!ink.add(params, width, height)) return false
        val marks = ink.boxes()
        if (seat?.frame()?.let { seat -> marks.any { RectF.intersects(it, seat) } } == true) giveWay()
        pointers.forEach(::aside)
        return true
    }

    /** @param held the finger is down. The pointer that put it there keeps it, wherever it goes. */
    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100, held: Boolean = false) {
        ink.letGo()
        val at = PointF(x, y)
        val one = if (held) last else hand(x, y)
        last = one
        about = at
        one.point(x, y, press, travelMs)
        if (banner.reading && seat?.intersects(one.reach(at)) == true) giveWay()
        if (!press && !held) aside(one)
    }

    /** Marks belong to the window they were drawn on. A message stays for its reading time. */
    fun targetChanged(available: Boolean, moved: Boolean = true) {
        if (moved) { ink.clear(); about = null }
        pointer.targetChanged(available)
        other.targetChanged(available && second != null)
    }

    fun showEndPill(message: String): Boolean {
        if (SkydiveWindows.instance !== ax || layer.parent == null ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) return false
        close()
        val icon = android.graphics.drawable.BitmapDrawable(ax.resources, CursorStyle.of(ax).picture(ax, dp(18))).apply { setBounds(0, 0, dp(18), dp(18)) }
        val notice = TextView(ax).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xf5101012.toInt())
                cornerRadius = dp(32).toFloat()
            }
            text = message
            textSize = 13f
            lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = dp(7)
            setPadding(dp(17), dp(8), dp(17), dp(8))
            minimumHeight = dp(36)
        }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(6)
            title = "Autofriend session end"
        })
        ax.keepEndPill(notice, 5_000L)
        return true
    }

    override fun close() {
        targetChanged(false)
        banner.dismiss()
        finder.close()
        sign.close()
        if (watcher.parent != null) wm.removeViewImmediate(watcher)
        if (layer.parent != null) wm.removeViewImmediate(layer)
    }

    private companion object {
        const val KEEP_MS = 1_000L
        const val SLOW_MS = 500L
        // From there to the display is two or three refreshes.
        const val LATE_MS = 60L
    }
}
