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
    /** How tall the status bar is. It is as tall as a camera in it, so it changes when the screen turns or unfolds. */
    @Volatile private var topInset = barred()
    private fun barred() = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    /** What is said about one half of a split screen. The other half has words of its own, and neither takes the place or the time
     * of the other. A whole screen has the first. */
    private class Words(val banner: SkydiveAnnouncement) {
        /** Where the model pointed last in this window. Its words belong there. */
        var about: PointF? = null
        var picture: Grid? = null
        var keyboard: Int? = null
        var length = 0
        var seat: InkMarks.Box? = null
        /** Where somebody may be reading. */
        val read get() = seat?.takeIf { banner.reading }
    }
    private val words = List(2) { Words(SkydiveAnnouncement(ax, announcementMs)) }
    private val pointer = SkydivePointer(ax, moved = ::covered)
    /** On a split screen each half has its own. */
    private val other = SkydivePointer(ax, true, ::covered)
    private val pointers = listOf(pointer, other)
    private var halves = emptyList<Rect>()
    private val second get() = halves.getOrNull(1)
    /** The last picture, to find calm places in. */
    var sight: () -> Grid? = { null }
    private fun side(x: Float, y: Float) = if (second?.contains(x.toInt(), y.toInt()) == true) 1 else 0
    private fun hand(x: Float, y: Float) = pointers[side(x, y)]
    /** Each hand draws with a pen of its own, at the same time as the other one. A line is of the hand that begins it. */
    private val inks = pointers.map { one -> SkydiveInk(ax, bar = { topInset }) { x, y -> one.trace(x, y); aside(one) } }
    private fun marks() = inks.flatMap { it.boxes() }
    // The watcher is below these two, and hears nothing of a finger on them.
    private val sign = SkydiveSign(ax, topInset, keys, { at -> met(at); touched(false) }) { covered() }
    val finder = SkydiveFinder(ax, { at -> met(at); touched(true) }, ::restyle) { view ->
        if (view != null) wm.addView(view, layout(minOf(wm.maximumWindowMetrics.bounds.width() - dp(24), dp(280)), WRAP_CONTENT,
            FLAG_NOT_TOUCH_MODAL).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(4)
            title = "Autofriend app search"
        }) else sheet?.let { if (it.isAttachedToWindow) wm.removeViewImmediate(it) }
        sheet = view
    }
    private var sheet: View? = null
    /** Told about each finger of the user that lands anywhere, and when it did. */
    var met: (at: Long) -> Unit = {}
    /** Told about a finger of a service on the pixel in the corner. It has come down, or it is up again. And when it came down. */
    var felt: (gone: Boolean, from: Long) -> Unit = { _, _ -> }
    /** Told about one that comes down anywhere else. */
    var heard: () -> Unit = {}
    /** That pixel stays when the rest goes, until [unwatch]. */
    var lingers = false
    /** Where the focus can wait while both halves scroll. */
    val park = SkydivePark(ax)
    // Android reports it when a finger lands anywhere below this, without saying where. It does not tell of a second one.
    // Injected touches carry no device.
    private val watcher = View(ax).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setOnTouchListener { _, event ->
            val action = event.actionMasked
            if (event.deviceId > 0) {
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_OUTSIDE) {
                    met(event.eventTime)
                    if (!sign.answers(event.rawX, event.rawY)) touched(false)
                }
            } else when (action) {
                MotionEvent.ACTION_DOWN -> felt(false, event.downTime)
                MotionEvent.ACTION_UP -> felt(true, event.downTime)
                MotionEvent.ACTION_OUTSIDE -> heard()
            }
            true
        }
    }
    private val layer = FrameLayout(ax).apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        for (one in inks) addView(one, MATCH_PARENT, MATCH_PARENT)
        for (one in pointers) addView(one, MATCH_PARENT, MATCH_PARENT)
        for (one in words) addView(one.banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START))
        addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (oldR > oldL && r - l != oldR - oldL) post { topInset = barred(); sign.place(topInset, halves); for (one in words) one.banner.dismiss(); inks.forEach(SkydiveInk::clear) }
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
        // Up to Android 15 a window that does not say so gets every finger that comes down after one of its own.
        wm.addView(watcher, layout(1, 1, FLAG_NOT_TOUCH_MODAL or FLAG_WATCH_OUTSIDE_TOUCH or FLAG_SPLIT_TOUCH))
        sign.attach()
    }

    /** @param change what moves without the layer being drawn again. */
    private fun covered(change: SurfaceControl.Transaction? = null) {
        val now = android.os.SystemClock.uptimeMillis()
        val boxes = pointers.flatMap { it.boxes() } + words.map { it.banner }.filter { it.visibility == View.VISIBLE && it.width > 0 }
            .map { RectF(it.x, it.y, it.x + it.width, it.y + it.height) } + sign.boxes() + marks()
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
        val same = halves == this.halves
        this.halves = halves
        for (one in pointers) one.waits = if (second == null) null else ::calm
        if (second == null) { other.hide(); if (pointer.waiting) pointer.hide() }
        other.targetChanged(second != null, !same)
        if (!same) sign.place(topInset, halves)
        if (same || second == null) return
        park.place()
        for ((one, half) in pointers.zip(halves)) if (one.waiting || one.tip.let { !half.contains(it.x.toInt(), it.y.toInt()) }) one.hide()
    }

    /** The field of each half that is written in. A pointer does not wait on it. */
    private val fields = arrayOfNulls<Rect>(2)
    private fun Rect.box() = InkMarks.Box(left, top, right, bottom)

    /** Where a pointer waits on a split screen: in its own half, off everything there is to read. */
    private fun calm(one: SkydivePointer): PointF? {
        val half = halves.getOrNull(pointers.indexOf(one)) ?: return null
        val grid = sight()
        if (layer.width == 0) return null
        val sx = (grid?.width ?: 0) / layer.width.toFloat()
        val sy = (grid?.height ?: 0) / layer.height.toFloat()
        val room = InkMarks.Box(half.left + dp(8), maxOf(half.top, topInset) + dp(8), half.right - dp(8), minOf(half.bottom, layer.height - dp(24)) - dp(8))
        val near = dp(20).toFloat()
        val off = (marks() + sign.boxes()).map { it.box() } + listOfNotNull(fields[pointers.indexOf(one)]?.box(),
            one.clear?.let { RectF(it.x - near, it.y - near, it.x + near, it.y + near).box() }) + words.mapNotNull { it.read }
        return Placing.rest(one.room, room, one.aim?.takeIf { half.contains(it.x.toInt(), it.y.toInt()) }?.let { it.x to it.y }, off) {
            grid?.busy((it.left * sx).toInt(), (it.top * sy).toInt(), (it.right * sx).toInt() + 1, (it.bottom * sy).toInt() + 1) ?: 0f
        }?.let(one::within)
    }

    /** The screen shows something else. A moment later, a pointer that waits may lie on words. Do not wait for the
     * whole screen to rest: a film in one half would leave the other pointer where it is. */
    fun changed() {
        if (second == null || tidying) return
        tidying = true
        layer.postDelayed(tidy, TIDY_MS)
    }
    private var tidying = false
    private val tidy = Runnable {
        tidying = false
        for (one in pointers) if (one.waiting && one.shifts < 2 && crowded(one)) { one.shifts++; one.hide() }
    }
    /** What a pointer lies on cannot be seen. A line of words that begins on one side of it goes on under it. */
    private fun crowded(one: SkydivePointer): Boolean {
        val grid = sight() ?: return false
        val box = one.boxes().firstOrNull() ?: return false
        val sx = grid.width / layer.width.coerceAtLeast(1).toFloat()
        val sy = grid.height / layer.height.coerceAtLeast(1).toFloat()
        val left = (box.left * sx).toInt() - 1; val right = (box.right * sx).toInt() + 2
        val top = (box.top * sy).toInt() - 1; val bottom = (box.bottom * sy).toInt() + 2
        // At the edge of the screen there is nothing beside it.
        return maxOf(if (left > 0) grid.busy(left - BESIDE, top, left, bottom) else 0f,
            if (right < grid.width) grid.busy(right, top, right + BESIDE, bottom) else 0f) > CROWDED
    }

    /** @param grid the last picture, to keep the words off what the app shows. @param floor where the keyboard begins.
     * @param place what they are about. Without it, where the model pointed last. */
    fun announce(value: String, grid: Grid?, floor: Int?, place: PointF? = null): Boolean {
        val one = words[if (place == null) 0 else side(place.x, place.y)]
        if (layer.width == 0 || !one.banner.show(value)) return false
        if (place != null) one.about = place
        one.picture = grid
        one.keyboard = floor
        one.length = value.length
        seat(one)
        tell(value)
        return true
    }
    /** For a screen reader. Android does not show it these windows, because no finger can touch them, nor tells it what changes in them.
     * An announcement gets through. */
    @Suppress("DEPRECATION")
    private fun tell(words: String) = layer.announceForAccessibility(words)

    private fun InkMarks.Box.frame() = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    private fun RectF.box() = InkMarks.Box(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())

    /** Find a place for the words, beside what they are about and clear of the pointers and the marks. On a split screen that is in the half
     * they are about: in the other one they would hide what is being done there, and go with its next step. */
    private fun seat(one: Words) {
        val grid = one.picture
        val about = one.about
        fun room(of: Rect?) = InkMarks.Box((of?.left ?: 0) + dp(12), maxOf(of?.top ?: 0, topInset) + dp(8), (of?.right ?: layer.width) - dp(12),
            minOf(of?.bottom ?: layer.height, one.keyboard ?: layer.height, layer.height - dp(24)) - dp(8))
        val screen = room(null)
        // One wide shape and one that fits beside something.
        fun sizes(room: InkMarks.Box) = (if (one.length > 120) listOf(340, 264) else listOf(264, 156))
            .map { one.banner.fit(minOf(room.right - room.left, dp(it)).coerceAtLeast(1), (screen.bottom - screen.top).coerceAtLeast(1)) }
        var room = halves.getOrNull(words.indexOf(one))?.takeIf { half -> about != null && half.contains(about.x.toInt(), about.y.toInt()) }?.let(::room) ?: screen
        var sizes = sizes(room).filter { room === screen || it.second <= room.bottom - room.top }
        // The keyboard may leave too little of a half.
        if (sizes.isEmpty()) { room = screen; sizes = sizes(room) }
        val sx = (grid?.width ?: 0) / layer.width.toFloat()
        val sy = (grid?.height ?: 0) / layer.height.toFloat()
        val place = Placing.find(sizes, room, about?.let { it.x to it.y }, about?.let { hand(it.x, it.y).reach(it) },
            marks().map { it.box() } + pointers.mapNotNull { it.spot } + words.filter { it !== one }.mapNotNull { it.read }, dp(8)) {
            grid?.busy((it.left * sx).toInt(), (it.top * sy).toInt(), (it.right * sx).toInt() + 1, (it.bottom * sy).toInt() + 1) ?: 0f
        }
        one.banner.layoutParams = (one.banner.layoutParams as FrameLayout.LayoutParams).apply {
            width = place.right - place.left
            leftMargin = place.left
            topMargin = place.top
        }
        one.seat = place
        // There was no free place. Words are worth more than the pointer.
        for (pointer in pointers) if (pointer.spot?.intersects(place) == true) pointer.hide()
    }

    /** The words give way to a pointer or a mark that comes to where they are. */
    private fun giveWay(one: Words) {
        val from = one.read ?: return
        seat(one)
        one.seat?.let { if (it != from) one.banner.glide((from.left - it.left).toFloat(), (from.top - it.top).toFloat()) }
    }

    /** A pointer never lies on words. */
    private fun aside(one: SkydivePointer) {
        val spot = one.spot ?: return
        if (words.any { it.read?.intersects(spot) == true } || inks.any { ink -> ink.words().any { RectF.intersects(it, spot.frame()) } }) one.hide()
    }

    /** The user wished for another cursor. False when nobody can tell what they want. */
    fun restyle(words: String): Boolean {
        val next = CursorWords.read(words, CursorStyle.of(ax), CursorStyle.hasOwn(ax)) ?: return false
        next.save(ax)
        pointers.forEach(SkydivePointer::present)
        return true
    }

    /** Text goes into a field. As on a desktop, the pointer is away until it moves again.
     * @param half where that is, for a field that does not say so. -1 when nobody knows. */
    fun typing(field: Rect?, half: Int = -1) {
        val side = if (field != null) side(field.exactCenterX(), field.exactCenterY()) else half
        if (side >= 0) fields[side] = field
        for ((i, one) in pointers.withIndex()) if (side < 0 || i == side) {
            if (!one.waiting || field != null && one.spot?.intersects(field.box()) == true) one.hide()
        }
    }

    /** The user took over. Whatever Joyride shows goes at once. */
    fun hush() { for (one in words) one.banner.leave(); for (one in inks) one.leave(true) }

    /** Words beside the last place may lie on the next one, and so may a pointer that waits. */
    fun unveil(at: PointF) {
        for (one in pointers) if (one.waiting && one.spot?.let { spot -> spot.frame().apply { inset(-dp(20).toFloat(), -dp(20).toFloat()) }.contains(at.x, at.y) } == true) one.yield(at)
        val near = dp(20)
        for (banner in words.map { it.banner })
            if (RectF(banner.x - near, banner.y - near, banner.x + banner.width + near, banner.y + banner.height + near).contains(at.x, at.y)) banner.leave()
    }

    /** The model goes on. Its marks were about the screen as it was.
     * @param at where it does. What lies in the other half of a split screen is still true. */
    fun stepping(moves: Boolean, at: PointF?) {
        val half = at?.let { halves.firstOrNull { half -> half.contains(it.x.toInt(), it.y.toInt()) } }?.let(::RectF)
        fun here(box: RectF) = half == null || RectF.intersects(box, half)
        for (one in inks) if (one.boxes().any(::here)) one.leave(moves)
        for (one in words) if (moves && one.seat?.frame()?.let(::here) != false) one.banner.leave()
    }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (!layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            inks.forEach(SkydiveInk::clear)
            for (one in words) one.banner.dismiss()
            return true
        }
        val from = params.optJSONArray("xy")
        val x = (from?.optDouble(0) ?: 0.0) / width * layer.width; val y = (from?.optDouble(1) ?: 0.0) / height * layer.height
        val ink = inks[side(x.toFloat(), y.toFloat())]
        if (!ink.add(params, width, height)) return false
        val marks = ink.boxes()
        for (one in words) if (one.seat?.frame()?.let { seat -> marks.any { RectF.intersects(it, seat) } } == true) giveWay(one)
        pointers.forEach(::aside)
        return true
    }

    /** @param held the pointer that put down the finger which is moving. It keeps it, wherever it goes.
     * @param stays something is about to be pressed there, so it does not give way to words.
     * @return the pointer that went there */
    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100, held: SkydivePointer? = null, stays: Boolean = press || held != null): SkydivePointer {
        val at = PointF(x, y)
        val one = if (held == null) hand(x, y) else if (second == null) pointer else held
        val side = pointers.indexOf(one)
        inks[side].letGo()
        fields[side] = null
        words[side].about = at
        one.point(x, y, press, travelMs, along = held != null && !press)
        for (near in words) if (near.read?.intersects(one.reach(at)) == true) giveWay(near)
        if (!stays) aside(one)
        return one
    }

    /** Marks belong to the window they were drawn on. A message stays for its reading time.
     * @param stays the half of a split screen that still has its window when another one has come in the other half */
    fun targetChanged(available: Boolean, moved: Boolean = true, stays: Int = -1) {
        for (i in 0..1) if (moved && i != stays) { inks[i].clear(); words[i].about = null }
        pointer.targetChanged(available, moved && stays != 0)
        other.targetChanged(available && second != null, moved && stays != 1)
    }

    fun showEndPill(message: String): Boolean {
        if (SkydiveWindows.instance !== ax || layer.parent == null ||
            ax.getSystemService(android.app.KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(android.os.PowerManager::class.java)!!.isInteractive) return false
        tell(message)
        close()
        val icon = android.graphics.drawable.BitmapDrawable(ax.resources, CursorStyle.of(ax).picture(ax, dp(18))).apply { setBounds(0, 0, dp(18), dp(18)) }
        val notice = TextView(ax).apply {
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
        for (one in words) one.banner.dismiss()
        finder.close()
        sign.close()
        park.close()
        if (!lingers) unwatch()
        if (layer.parent != null) wm.removeViewImmediate(layer)
    }

    fun unwatch() { if (watcher.parent != null) wm.removeViewImmediate(watcher) }

    private companion object {
        const val KEEP_MS = 1_000L
        const val SLOW_MS = 500L
        const val TIDY_MS = 600L
        /** Cells to look at on each side, and how much there may be to see in them. */
        const val BESIDE = 4
        const val CROWDED = .1f
        // From there to the display is two or three refreshes.
        const val LATE_MS = 60L
    }
}
