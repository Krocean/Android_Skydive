package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.Color
import android.graphics.text.LineBreakConfig
import android.graphics.text.LineBreaker
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** A transient message. Replacing the text starts a fresh reading interval. */
internal class SkydiveAnnouncement(context: Context, private val durationMs: Long) : LinearLayout(context) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private val words = TextView(context).apply {
        maxLines = 9
        // Korean breaks between words, not in the middle of one.
        breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
        lineBreakWordStyle = LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
        ellipsize = TextUtils.TruncateAt.END
        textSize = 15f
        typeface = SkydiveBubble.typeface
        setTextColor(Color.WHITE)
        includeFontPadding = false
    }
    private val bubble = SkydiveBubble(resources.displayMetrics.density, words.paint)
    private val expiry = Runnable { dismiss() }

    init {
        visibility = INVISIBLE
        gravity = Gravity.CENTER_VERTICAL
        background = bubble
        words.setLineSpacing(bubble.lineGap.toFloat(), 1f)
        addView(words, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        bubble.fit(words.lineCount, height)
    }

    fun show(value: String): Boolean {
        if (!isAttachedToWindow || value.isBlank() || value.length > 8192) return false
        words.text = value.trim()
        removeCallbacks(expiry)
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            alpha = 0f
            translationY = -dp(8).toFloat()
            animate().alpha(1f).translationY(0f).setDuration(140).start()
        }
        // Long answers stay until they can be read, at about twelve Korean syllables a second.
        postDelayed(expiry, (value.trim().length * 80L + 2_000).coerceIn(durationMs, maxOf(durationMs, 24_000L)))
        return true
    }

    fun dismiss() {
        if (visibility != VISIBLE) return
        removeCallbacks(expiry)
        animate().cancel()
        visibility = INVISIBLE
        alpha = 1f
        words.text = null
    }

    override fun onDetachedFromWindow() {
        dismiss()
        super.onDetachedFromWindow()
    }
}
