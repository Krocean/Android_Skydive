package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.Color
import android.graphics.text.LineBreakConfig
import android.graphics.text.LineBreaker
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView

/** The model's words. Replacing the text starts a fresh reading interval. */
internal class SkydiveAnnouncement(context: Context, private val durationMs: Long) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val words = TextView(context).apply {
        maxLines = 9
        // Korean breaks between words, not in the middle of one.
        breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
        lineBreakWordStyle = LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
        ellipsize = TextUtils.TruncateAt.END
        textSize = SkydiveBubble.TEXT_SIZE
        typeface = SkydiveBubble.typeface
        setTextColor(Color.WHITE)
        includeFontPadding = false
    }
    private val bubble = SkydiveBubble(density, words.paint)
    private var leaving = false
    private val expiry = Runnable { leave() }

    init {
        visibility = INVISIBLE
        background = bubble
        words.setLineSpacing(bubble.lineGap.toFloat(), 1f)
        addView(words, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        bubble.fit(words.lineCount, height)
    }

    fun show(value: String): Boolean {
        if (!isAttachedToWindow || value.isBlank() || value.length > 8192) return false
        words.text = value.trim()
        removeCallbacks(expiry)
        animate().cancel()
        if (visibility != VISIBLE || leaving) {
            leaving = false
            visibility = VISIBLE
            alpha = 0f
            translationX = 0f
            translationY = 4 * density
        }
        animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
        // Long answers stay until they can be read, at about twelve Korean syllables a second.
        postDelayed(expiry, (value.trim().length * 80L + 2_000).coerceIn(durationMs, maxOf(durationMs, 24_000L)))
        return true
    }

    /** @return the size the words need, no wider than their longest line. */
    fun fit(most: Int, tall: Int): Pair<Int, Int> {
        val limit = MeasureSpec.makeMeasureSpec(tall, MeasureSpec.AT_MOST)
        measure(MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST), limit)
        val lines = words.layout
        if (lines != null && lines.lineCount > 1) {
            val longest = (0 until lines.lineCount).maxOf { lines.getLineWidth(it) }
            measure(MeasureSpec.makeMeasureSpec((longest + 1).toInt() + 1 + 2 * bubble.side, MeasureSpec.AT_MOST), limit)
        }
        return measuredWidth to measuredHeight
    }

    /** Whether there are words on it that somebody may be reading. */
    val reading get() = visibility == VISIBLE && !leaving

    /** It has a new place [dx] and [dy] from here. The eye must be able to follow. */
    fun glide(dx: Float, dy: Float) {
        translationX += dx
        translationY += dy
        animate().alpha(1f).translationX(0f).translationY(0f).setDuration(140).setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
    }

    /** Read, or in the user's way. */
    fun leave() {
        if (visibility != VISIBLE || leaving) return
        leaving = true
        removeCallbacks(expiry)
        animate().alpha(0f).setDuration(160).withEndAction { dismiss() }.start()
    }

    fun dismiss() {
        if (visibility != VISIBLE) return
        removeCallbacks(expiry)
        animate().cancel()
        visibility = INVISIBLE
        leaving = false
        alpha = 1f
        translationX = 0f
        translationY = 0f
        words.text = null
    }

    override fun onDetachedFromWindow() {
        dismiss()
        super.onDetachedFromWindow()
    }
}
