package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToInt

// Desktop Skydive's light palette in sRGB. Ink is opaque, so translucent
// label and fill colors use their appearance over white, independent of theme.
private val inkBlue = 0xff0088ff.toInt()

private fun inkColor(name: String): Int = when (name.lowercase()) {
    "red" -> 0xffff383c.toInt()
    "orange" -> 0xffff8d28.toInt()
    "yellow" -> 0xffffcc00.toInt()
    "green" -> 0xff34c759.toInt()
    "cyan" -> 0xff00c0e8.toInt()
    "blue" -> inkBlue
    "purple" -> 0xffcb30e0.toInt()
    "pink" -> 0xffff2d55.toInt()
    "white" -> Color.WHITE
    "black" -> Color.BLACK
    "gray", "grey" -> 0xff8e8e93.toInt()
    "primary" -> 0xff272727.toInt()
    "secondary", "placeholder" -> 0xff808080.toInt()
    "tertiary" -> 0xffbdbdbd.toInt()
    "quaternary", "primaryfill", "separator" -> 0xffe6e6e6.toInt()
    "secondaryfill" -> 0xffebebeb.toInt()
    "tertiaryfill" -> 0xfff3f3f3.toInt()
    "quaternaryfill" -> 0xfff8f8f8.toInt()
    "accent" -> 0xff007aff.toInt()
    "link" -> 0xff0068da.toInt()
    else -> runCatching { Color.parseColor(name) or Color.BLACK }.getOrDefault(inkBlue)
}

/** What the model draws for the user, over one window of an app. Lines appear the way a hand draws them, with the
 * cursor at the tip of the pen. All marks leave together once there was time to look at them.
 * No bitmap of the app is kept. */
internal class SkydiveInk @JvmOverloads constructor(
    context: Context,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    /** How tall the status bar is. No app draws there. */
    private val bar: () -> Int = { 0 },
    /** Where the tip of the pen is now. */
    private val pen: (Float, Float) -> Unit = { _, _ -> },
) : View(context) {
    /** [boxes] is where it hides the app. */
    private class Mark(val from: Long, val ms: Long, val boxes: List<RectF>, val tip: ((Float) -> PointF)?, val draw: (Canvas, Float) -> Unit) {
        fun done(now: Long) = when {
            now < from -> 0f
            ms <= 0 || now >= from + ms -> 1f
            // A hand starts and stops slowly.
            else -> ((now - from).toFloat() / ms).let { it * it * (3 - 2 * it) }
        }
    }
    private val marks = InkMarks<Mark>()
    private val d = resources.displayMetrics.density
    private val safeTop get() = bar().toFloat()
    /** When the hand is free for the next line. */
    private var free = 0L
    private var guided = false
    private val moves get() = android.animation.ValueAnimator.areAnimatorsEnabled()
    private val frame: Runnable = object : Runnable {
        override fun run() {
            val now = clock()
            invalidate()
            if (guided) marks.items().lastOrNull { it.tip != null && now >= it.from && now < it.from + it.ms + 32 }
                ?.let { val at = it.tip!!(it.done(now)); pen(at.x, at.y) }
            if (marks.items().any { now < it.from + it.ms }) postOnAnimation(this)
        }
    }
    private val expiry = Runnable { prune() }

    /** The cursor is needed elsewhere. The line goes on without it. */
    fun letGo() { guided = false }

    fun clear() {
        removeCallbacks(expiry)
        removeCallbacks(frame)
        animate().cancel()
        alpha = 1f
        free = 0
        if (marks.clear()) invalidate()
    }

    /** The app is about to look different, or the user has seen enough. */
    fun leave(soon: Boolean) {
        if (marks.size == 0) return
        val now = clock()
        marks.leaveBy(if (soon) now else maxOf(now, free) + GLANCE_MS)
        schedule()
    }

    internal fun prune() {
        if (marks.over(clock())) {
            if (moves && isAttachedToWindow) animate().alpha(0f).setDuration(FADE_MS).withEndAction { clear() }.start() else clear()
        } else schedule()
    }

    private fun schedule() {
        removeCallbacks(expiry)
        if (marks.until != Long.MAX_VALUE) postDelayed(expiry, (marks.until - clock()).coerceAtLeast(1L))
    }

    /** Where the marks hide the app now, or will in a moment. */
    fun boxes(): List<RectF> = marks.items().flatMap { it.boxes }
    /** Where there are words to read. */
    fun words(): List<RectF> = marks.items().filter { it.tip == null }.flatMap { it.boxes }

    fun add(params: JSONObject, pictureWidth: Int, pictureHeight: Int): Boolean {
        if (width <= 0 || height <= safeTop || pictureWidth <= 0 || pictureHeight <= 0) return false
        val points = params.getJSONArray("xy")
        if (points.length() !in 2..8192 || points.length() % 2 != 0) return false
        val pixels = FloatArray(points.length()) { index ->
            val horizontal = index % 2 == 0
            val bound = if (horizontal) pictureWidth else pictureHeight
            val position = points.getInt(index)
            if (position !in 0 until bound) return false
            position.toFloat() / bound * (if (horizontal) width else height)
        }
        val size = params.getDouble("size").toFloat()
        if (!size.isFinite() || size <= 0f) return false
        val thickness = size.coerceIn(1f, 64f) * width / pictureWidth
        val text = params.optString("text")
        val name = params.optString("color", if (text.isEmpty()) "blue" else "white")
        val color = inkColor(name)
        val now = clock()
        if (text.isEmpty()) {
            if ((1 until pixels.size step 2).all { pixels[it] + thickness/2 <= safeTop }) return false
            fresh(now)
            val from = maxOf(now, free)
            val mark = line(pixels, color, maxOf(thickness, 2.5f * d), from)
            free = from + mark.ms + if (mark.ms > 0) LIFT_MS else 0
            guided = true
            marks.addStroke(mark, free + HOLD_MS)
        } else {
            if (pixels.size != 2 || text.isBlank() || text.length > 8192) return false
            fresh(now)
            val from = maxOf(now, free)
            val (box, mark) = caption(text, pixels[0], pixels[1], color, thickness, from)
            free = from + mark.ms
            marks.addCaption(mark, box, free + HOLD_MS + text.length * 60L)
        }
        schedule()
        removeCallbacks(frame)
        if (isAttachedToWindow) postOnAnimation(frame)
        invalidate()
        return true
    }

    /** Marks that are already fading are not brought back by a new one. */
    private fun fresh(now: Long) { if (alpha < 1f || marks.over(now)) clear() }

    private fun line(points: FloatArray, tint: Int, thickness: Float, from: Long): Mark {
        val xy = InkStroke.smooth(points, thickness * 2 + 6 * d)
        val path = Path().apply {
            moveTo(xy[0], xy[1])
            for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i+1])
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            style = Paint.Style.STROKE
            color = tint
            strokeWidth = thickness
        }
        // A thin edge keeps the line apart from an app of the same color.
        val rim = Paint(paint).apply {
            color = if (Color.luminance(tint) > .55f) 0x66000000 else 0xa0ffffff.toInt()
            strokeWidth += 1.5f * d
        }
        val measure = PathMeasure(path, false)
        val length = measure.length
        val part = Path()
        val at = FloatArray(2)
        val wide = (thickness + 1.5f * d) / 2 + d
        val ms = if (moves && length > 0) InkStroke.time(length / d, (from - clock()).coerceAtLeast(0)) else 0
        val step = maxOf(24 * d, length / 40)
        val boxes = ArrayList<RectF>()
        var gone = 0f
        do {
            val box = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -1f, -1f)
            for (i in 0..4) {
                if (length > 0) measure.getPosTan((gone + step * i / 4).coerceAtMost(length), at, null) else { at[0] = xy[0]; at[1] = xy[1] }
                box.set(minOf(box.left, at[0] - wide), minOf(box.top, at[1] - wide), maxOf(box.right, at[0] + wide), maxOf(box.bottom, at[1] + wide))
            }
            boxes += box
            gone += step
        } while (gone < length)
        return Mark(from, ms, boxes, { done ->
            if (length > 0) measure.getPosTan(length * done, at, null)
            PointF(if (length > 0) at[0] else xy[0], if (length > 0) at[1] else xy[1])
        }) { canvas, done ->
            when {
                length == 0f -> if (done > 0) { canvas.drawPoint(xy[0], xy[1], rim); canvas.drawPoint(xy[0], xy[1], paint) }
                done >= 1f -> { canvas.drawPath(path, rim); canvas.drawPath(path, paint) }
                done > 0f -> {
                    part.rewind()
                    measure.getSegment(0f, length * done, part, true)
                    canvas.drawPath(part, rim)
                    canvas.drawPath(part, paint)
                }
            }
        }
    }

    private fun caption(text: String, x: Float, y: Float, tint: Int, size: Float, from: Long): Pair<InkMarks.Box, Mark> {
        val sp = resources.displayMetrics.density * resources.configuration.fontScale
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size.coerceIn(SkydiveBubble.TEXT_SIZE * sp, 28 * d * maxOf(1f, resources.configuration.fontScale))
            typeface = SkydiveBubble.typeface
            color = tint
        }
        val bubble = SkydiveBubble(d, paint)
        // Keep explicitly requested dark lettering legible.
        if (Color.luminance(tint) < .18f) bubble.paint.color = SkydiveBubble.PAPER
        else if (Color.luminance(tint) < .9f) bubble.paint.color = SkydiveBubble.DARK
        val margin = (8*d).roundToInt()
        val maxWidth = minOf(width - 2*(bubble.side + margin), (280 * d).roundToInt()).coerceAtLeast(1)
        val wrap = ceil(Layout.getDesiredWidth(text, paint)).toInt().coerceIn(1, maxWidth)
        val lines = StaticLayout.Builder.obtain(text, 0, text.length, paint, wrap)
            .setIncludePad(false).setLineSpacing(bubble.lineGap.toFloat(), 1f)
            .setMaxLines(8).setEllipsize(TextUtils.TruncateAt.END).build()
        val w = wrap + 2*bubble.side
        val h = lines.height + bubble.top + bubble.bottom
        val left = (x.roundToInt() - bubble.side).coerceAtMost(width - w - margin).coerceAtLeast(margin)
        val top = (y.roundToInt() - bubble.top).coerceAtMost(height - h - margin).coerceAtLeast(ceil(safeTop).toInt())
        bubble.fit(lines.lineCount, h)
        bubble.setBounds(left, top, left + w, top + h)
        val area = RectF(left.toFloat(), top.toFloat(), left + w.toFloat(), top + h.toFloat())
        return InkMarks.Box(left, top, left + w, top + h) to Mark(from, if (moves) WORDS_MS else 0, listOf(area), null) { canvas, done ->
            if (done > 0f) {
                val layer = if (done < 1f) canvas.saveLayerAlpha(area, (done * 255).toInt()) else canvas.save()
                bubble.draw(canvas)
                canvas.translate((left + bubble.side).toFloat(), (top + bubble.top).toFloat())
                lines.draw(canvas)
                canvas.restoreToCount(layer)
            }
        }
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.clipRect(0f, safeTop, width.toFloat(), height.toFloat())
        val now = clock()
        marks.forEach { it.draw(canvas, it.done(now)) }
    }

    private companion object {
        const val HOLD_MS = 8_000L
        /** After the model's next step. What was drawn should at least be seen. */
        const val GLANCE_MS = 1_200L
        const val FADE_MS = 280L
        const val LIFT_MS = 60L
        const val WORDS_MS = 180L
    }
}
