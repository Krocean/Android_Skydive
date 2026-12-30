package inc.`fun`.joyride.skydive

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A small picture that Android carries over the screen by itself. Moving it draws nothing again: not on a layer as
 * large as the screen, and not while the main thread waits, which every touch needs. */
private class Sprite(private val name: String, private val order: Int) {
    private var control: SurfaceControl? = null
    private var surface: Surface? = null
    private var side = 0
    private var shown = false
    /** What it shows. The same is not drawn twice. */
    private var face: Any? = null

    fun draw(side: Int, face: Any, paint: (Canvas) -> Unit) {
        if (face == this.face && surface != null) return
        if (side != this.side) close()
        val surface = surface ?: SurfaceControl.Builder().setName(name).setBufferSize(side, side).setFormat(PixelFormat.RGBA_8888)
            .setHidden(true).build().let { control = it; this.side = side; Surface(it).also { made -> surface = made } }
        val canvas = surface.lockCanvas(null)
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        paint(canvas)
        surface.unlockCanvasAndPost(canvas)
        this.face = face
    }

    /** @return false when the window it belongs to is not on the screen yet. */
    fun place(change: SurfaceControl.Transaction, window: View, x: Float, y: Float, wide: Float, tall: Float, alpha: Float): Boolean {
        val control = control ?: return true
        if (alpha <= 0f) {
            if (shown) change.setVisibility(control, false)
            shown = false
            return true
        }
        if (!shown) {
            // Android may have given the window another surface in the meantime.
            change.merge(window.rootSurfaceControl?.buildReparentTransaction(control) ?: return false)
            change.setLayer(control, order).setVisibility(control, true)
            shown = true
        }
        change.setPosition(control, x, y).setScale(control, wide, tall).setAlpha(control, alpha)
        return true
    }

    fun close() {
        control?.let { SurfaceControl.Transaction().reparent(it, null).apply() }
        surface?.release()
        control?.release()
        surface = null
        control = null
        face = null
        shown = false
        side = 0
    }
}

/** The cursor tip, pulse and injected touch all share the same screen coordinate.
 * Only pictures move. Gesture delivery never waits for an animation.
 * @param moved given for a cursor over other apps, which is made of [Sprite]s. It is told about every change before
 * Android gets it. Without it this view draws the cursor itself. */
internal class SkydivePointer(context: Context, private val second: Boolean = false,
    private val moved: ((SurfaceControl.Transaction) -> Unit)? = null) : View(context) {
    /** A way from 0 to 1. */
    private class Course(private val curve: TimeInterpolator) {
        private var since = 0L
        private var ms = 0f
        private var even = false
        var on = false
            private set
        /** @param even as a finger goes: at one speed, however fast the user wants animations to be. */
        fun start(ms: Long, even: Boolean = false) {
            since = SystemClock.uptimeMillis()
            this.ms = if (even) ms.toFloat() else ms * ValueAnimator.getDurationScale()
            this.even = even
            on = this.ms > 0
        }
        fun stop() { on = false }
        fun at(now: Long): Float {
            if (!on) return 1f
            val share = ((now - since) / ms).coerceAtLeast(0f)
            if (share >= 1f) on = false
            return if (!on) 1f else if (even) share else curve.getInterpolation(share)
        }
    }
    private val d = resources.displayMetrics.density
    private val ink = 0xff161522.toInt()
    // A visual position only. Input authorization and gesture coordinates belong to the current window.
    private var destination: PointF? = null
    private var available = false
    private var connecting = false
    private var style = look()
    private fun look() = CursorStyle.of(context).let { if (second) it.other() else it }
    private val side get() = (style.size * d).toInt()
    private val tipX get() = style.tip.x * side
    private val tipY get() = style.tip.y * side

    /** Where it goes when there is nothing to do. Without a place it leaves the screen. On a split screen both pointers
     * have one, so that the user and the model always see that there are two. */
    var waits: ((SkydivePointer) -> PointF?)? = null
    /** It points at nothing now. */
    var waiting = false
        private set
    /** How often it had to make way since it last pointed at something. */
    var shifts = 0
    /** What it made way for. It stays away until the press, and does not wait there again. */
    var clear: PointF? = null
        private set
    private var aside = false
    /** A finger is down where it points. It stays there with it. */
    var held = false
    /** The last place it went to. */
    val aim get() = destination
    /** The place to go to for the picture to fill a box. */
    fun within(box: InkMarks.Box) = PointF(box.left + tipX, box.top + tipY)
    /** How much room it takes. */
    val room get() = side + (5 * d).toInt()

    /** Where the tip is now. */
    val tip = PointF()
    var seen = false
        private set
    /** Near the right and the lower edge the picture lies on the other side of its tip. */
    var flippedX = false
        private set
    var flippedY = false
        private set
    /** Around the tip, only while connecting. Gliding and pressing go on beside it. */
    var angle = 0f
        private set
    private var wide = 1f
    private var tall = 1f
    private val start = PointF()
    private val trip = Course(PathInterpolator(.2f, 0f, .15f, 1f))
    private val dent = PointF()
    private val spring = Course(OvershootInterpolator(2f))
    private val ring = PointF()
    private var ringScale = 1f
    private var ringAlpha = 0f
    private val pulse = Course(AccelerateDecelerateInterpolator())
    private var still = false
    private val idle = CursorIdle()
    private var rockingSince = 0L
    private val rocking get() = rockingSince > 0

    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plain = Paint(Paint.FILTER_BITMAP_FLAG)
    private val body = Sprite("Autofriend cursor", 2)
    private val halo = Sprite("Autofriend touch", 1)
    /** Room around the picture in its sprite, for the shadow and for rocking. */
    private val rim = (6 * d).toInt()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Touch coordinates and the parked cursor are measured from the left edge.
        layoutDirection = LAYOUT_DIRECTION_LTR
        setWillNotDraw(moved != null)
    }

    private fun drawRing(canvas: Canvas, x: Float, y: Float, scale: Float, alpha: Float) {
        val dot = style.press == CursorStyle.Press.DOT
        val radius = (if (dot) DOT else RING) * d * scale
        pen.style = if (dot) Paint.Style.FILL else Paint.Style.STROKE
        pen.color = ink
        pen.alpha = (alpha * 255).toInt()
        pen.strokeWidth = 5 * d * scale
        canvas.drawCircle(x, y, if (dot) radius + d * scale else radius, pen)
        pen.color = style.mark
        pen.alpha = (alpha * 255).toInt()
        pen.strokeWidth = 3 * d * scale
        canvas.drawCircle(x, y, radius, pen)
    }

    override fun onDraw(canvas: Canvas) {
        if (ringAlpha > 0f) drawRing(canvas, ring.x, ring.y, ringScale, ringAlpha)
        if (!seen) return
        canvas.save()
        canvas.translate(tip.x, tip.y)
        canvas.scale(if (flippedX) -wide else wide, if (flippedY) -tall else tall)
        canvas.rotate(angle)
        canvas.drawBitmap(style.picture(context, side, rim), -tipX - rim, -tipY - rim, plain)
        canvas.restore()
    }

    // Everything that moves takes its next step when the display does.
    private var due = false
    private val frame = Choreographer.FrameCallback { now -> due = false; if (isAttachedToWindow) step(now / 1_000_000) }
    private fun go() {
        if (!due) { due = true; Choreographer.getInstance().postFrameCallback(frame) }
    }

    private fun step(now: Long) {
        trip.at(now).let { tip.set(start.x + ((destination?.x ?: tip.x) - start.x) * it, start.y + ((destination?.y ?: tip.y) - start.y) * it) }
        spring.at(now).let { wide = 1 - dent.x * (1 - it); tall = 1 - dent.y * (1 - it) }
        if (ringAlpha > 0f) pulse.at(now).let {
            // Whoever wants no animations still has to see that something is pressed. The ring stands still for as long.
            if (still) { ringScale = 1f; if (!pulse.on) ringAlpha = 0f } else { ringScale = .75f + .25f * it; ringAlpha = 1 - it }
        }
        angle = if (rocking) idle.angle(now - rockingSince) else 0f
        if (show() || trip.on || spring.on || pulse.on || rocking) go()
    }

    private val round = (62 * d).toInt()
    private fun paint(cursor: Boolean, touch: Boolean) {
        val n = side + 2 * rim
        if (cursor) body.draw(n, listOf(style, flippedX, flippedY, angle)) {
            it.scale(if (flippedX) -1f else 1f, if (flippedY) -1f else 1f, n / 2f, n / 2f)
            it.rotate(angle, rim + tipX, rim + tipY)
            it.drawBitmap(style.picture(context, side, rim), 0f, 0f, plain)
        }
        if (touch) halo.draw(round, listOf(style.press, style.mark)) { drawRing(it, round / 2f, round / 2f, 1f, 1f) }
    }

    /** The first drawing of all takes a while. Do it when there is nothing else to do, not under the first touch. */
    private fun prepare() {
        if (moved != null) android.os.Looper.myQueue().addIdleHandler { if (isAttachedToWindow && available) paint(true, true); false }
    }

    /** @return whether it has to be tried again. */
    private fun show(): Boolean {
        if (moved == null) { invalidate(); return false }
        if (!isAttachedToWindow || width == 0) return false
        val change = SurfaceControl.Transaction()
        val n = side + 2 * rim
        paint(seen, ringAlpha > 0f)
        val inX = if (flippedX) n - rim - tipX else rim + tipX
        val inY = if (flippedY) n - rim - tipY else rim + tipY
        val ready = body.place(change, this, tip.x - inX * wide, tip.y - inY * tall, wide, tall, if (seen) 1f else 0f) and
            halo.place(change, this, ring.x - round / 2f * ringScale, ring.y - round / 2f * ringScale, ringScale, ringScale, ringAlpha)
        moved(change)
        change.apply()
        return !ready
    }

    // The user can change the cursor while it is on the screen.
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> restyle(look()) }
    fun restyle(next: CursorStyle) {
        if (next == style) return
        style = next
        destination?.let { if (width > 0) face(it) }
        go()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        CursorStyle.store(context).registerOnSharedPreferenceChangeListener(changed)
        restyle(look())
        go()
    }

    override fun onDetachedFromWindow() {
        CursorStyle.store(context).unregisterOnSharedPreferenceChangeListener(changed)
        stopIdle()
        body.close()
        halo.close()
        super.onDetachedFromWindow()
    }

    /** The cursor rocks until the session is open. */
    fun connecting() {
        connecting = true
        showIfReady()
    }

    /** It comes to rest where it is once the user can speak, and steps aside like after any move. */
    fun ready() {
        connecting = false
        if (!available) targetChanged(false) else { showIfReady(); stepAside() }
    }

    /** @param moved another window has come. Otherwise only the focus has gone from one half of a split screen to the other, as
     * after most presses. */
    fun targetChanged(available: Boolean, moved: Boolean = true) {
        if (available && !this.available) prepare()
        this.available = available
        if (moved || !available) { ringAlpha = 0f; pulse.stop() }
        if (available || connecting) showIfReady() else { stopIdle(); vanish() }
    }

    private fun stopIdle() {
        rockingSince = 0
        angle = 0f
        idle.reset()
    }

    private fun leave() {
        val place = waits?.invoke(this)
        if (place == null || !available || width == 0) return vanish()
        val new = !seen
        waiting = true
        move(place.x, place.y, false, WALK_MS)
        if (new) pop()
    }

    /** Catches the eye for a moment. */
    private fun pop() {
        dent.set(.4f, .4f)
        spring.start(PRESS_MS)
        go()
    }

    private fun vanish() {
        waiting = false
        trip.stop()
        spring.stop()
        seen = false
        // At once. Whatever is under it may be what the model wants to read next.
        show()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0) { vanish(); destination = null }
        showIfReady()
    }

    private fun showIfReady() {
        if ((!available && !connecting) || width == 0 || height == 0) return
        // Show connection status before Home is ready without enabling input.
        if (!seen && waits != null) { if (!aside) leave() }
        else if (!seen && !second) {
            val last = destination
            // Park Joy just left of center, with the eyes one-third down the screen.
            move(last?.x ?: (width * .38f - side / 2f + tipX), last?.y ?: (height / 3f - EYES * side + tipY), false, 0)
            stepAside()
        }
        // Only the wait for a connection moves by itself. Later, a still screen must stay still.
        if (connecting && !rocking && ValueAnimator.areAnimatorsEnabled()) { rockingSince = SystemClock.uptimeMillis(); go() }
        else if (!connecting && rocking) { stopIdle(); go() }
    }

    // The pointer steps aside once nothing has happened for a while, so the model can read under it.
    // At once: every step of a fade is one more picture to send, and holds up a touch that comes just then.
    private val rest = Runnable { aside = false; if (held) stepAside() else if (!connecting) leave() }
    private fun stepAside() {
        removeCallbacks(rest)
        postDelayed(rest, REST_MS)
    }

    /** It has a new look. Let the user see it where it is. */
    fun present() {
        if (!available || width == 0) return
        restyle(look())
        val at = destination
        if (at == null) { if (!second) showIfReady() } else if (!waiting) point(at.x, at.y)
        pop()
    }

    /** It would lie on words. It goes to where it waits, or away until the next move. */
    fun hide() {
        removeCallbacks(rest)
        aside = false
        destination?.let { if (waits == null) { tip.set(it); start.set(it) } }
        leave()
    }

    /** Something under it is about to be pressed. It comes back with the press, or a little later. */
    fun yield(at: PointF) {
        clear = at
        aside = true
        vanish()
        stepAside()
    }

    /** The space the cursor takes, or will once it has arrived. Null while it is hidden. */
    val spot get() = if (seen) destination?.let(::reach) else null

    /** The parts of the screen this view covers now. */
    fun boxes() = buildList {
        if (seen) {
            val l = tip.x - if (flippedX) side - tipX else tipX
            val t = tip.y - if (flippedY) side - tipY else tipY
            add(RectF(l - 2*d, t - 2*d, l + side + 3*d, t + side + 5*d))
        }
        if (ringAlpha > 0f) {
            // Only the ring hides anything. What was pressed can be seen inside it.
            val (x, y) = ring.x to ring.y
            if (style.press == CursorStyle.Press.DOT) {
                val r = (DOT + 2) * d * ringScale
                add(RectF(x - r, y - r, x + r, y + r))
            } else for (i in 0 until 20) {
                val turn = i * PI.toFloat() / 10
                val at = PointF(x + cos(turn) * RING*d * ringScale, y + sin(turn) * RING*d * ringScale)
                add(RectF(at.x - 5*d, at.y - 5*d, at.x + 5*d, at.y + 5*d))
            }
        }
    }

    /** @param along a finger that is down goes there in this time, and the cursor with it. */
    fun point(x: Float, y: Float, press: Boolean = false, travelMs: Long = 100, along: Boolean = false) {
        if (!available) return
        stepAside()
        waiting = false
        aside = false
        clear = null
        shifts = 0
        if (destination != null) seen = true
        move(x, y, press, travelMs, along)
    }

    /** The cursor holds the pen: it is where the line is, without a trip of its own. */
    fun trace(x: Float, y: Float) {
        if (!available || width == 0) return
        stepAside()
        waiting = false
        shifts = 0
        trip.stop()
        destination = PointF(x, y)
        face(PointF(x, y))
        tip.set(x, y)
        seen = true
        go()
    }

    /** The space the cursor takes when it points at a place. */
    fun reach(at: PointF): InkMarks.Box {
        fun span(at: Float, pivot: Float, flipped: Boolean) = if (flipped) at + pivot - side to at + pivot else at - pivot to at - pivot + side
        val (l, r) = span(at.x, tipX, at.x + side - tipX > width)
        val (t, b) = span(at.y, tipY, at.y + side - tipY > height)
        return InkMarks.Box(l.toInt(), t.toInt(), r.toInt(), b.toInt())
    }

    private fun face(at: PointF) {
        flippedX = at.x + side - tipX > width
        flippedY = at.y + side - tipY > height
    }

    private fun move(x: Float, y: Float, press: Boolean, travelMs: Long, along: Boolean = false) {
        val new = destination?.equals(x, y) != true
        if (new) destination = PointF(x, y)
        if (width == 0 || height == 0) return
        if (rocking && (new || press))
            idle.move(SystemClock.uptimeMillis() - rockingSince, if (press) maxOf(travelMs, PRESS_MS) else travelMs)
        // A move and its click often arrive before the same display frame. The press has a course of its own,
        // so the click never cancels the trip to the point or delays the injected gesture.
        if (new || !seen) {
            face(PointF(x, y))
            start.set(tip)
            if (seen) trip.start(travelMs, along) else trip.stop()
            if (!trip.on) { start.set(x, y); tip.set(x, y) }
            seen = true
        }
        if (press) {
            if (style.press != CursorStyle.Press.NONE) {
                ring.set(x, y)
                // Start around the target, not on it.
                ringScale = .75f
                ringAlpha = 1f
                still = !ValueAnimator.areAnimatorsEnabled()
                pulse.start(220, even = still)
            }
            dent.set(.18f, .26f)
            spring.start(PRESS_MS)
        }
        go()
    }

    private companion object {
        const val PRESS_MS = 190L
        const val REST_MS = 1_600L
        const val WALK_MS = 180L
        const val RING = 27f
        const val DOT = 13f
        const val EYES = 17f / 44f
    }
}
