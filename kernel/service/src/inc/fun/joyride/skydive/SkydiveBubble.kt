package inc.`fun`.joyride.skydive

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.graphics.drawable.shapes.Shape
import kotlin.math.roundToInt

/** The one look of words on the screen: small and quiet, on dark glass that lets the app show through. */
internal class SkydiveBubble(density: Float, text: Paint) : ShapeDrawable(RectShape()) {
    companion object {
        const val TEXT_SIZE = 13f
        /** A third of the app shows through. White words keep a contrast of 5.9 to 1 on it, even over a white page. */
        const val GLASS = 0xa6101012.toInt()
        /** Colored words need more of it. */
        const val DARK = 0xd8101012.toInt()
        const val PAPER = 0xc0ffffff.toInt()
        val typeface: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    // Keep the 10 x 6 dp inset as a minimum and scale it with larger rendered type.
    private val unit = maxOf(density, text.textSize / TEXT_SIZE)
    val side = (10 * unit).roundToInt()
    // Android adds line spacing only between baselines. Split the remaining leading
    // between the top and bottom to keep the same line height for one line too.
    val lineGap = (text.textSize * 18 / TEXT_SIZE).roundToInt() - text.getFontMetricsInt(null)
    private val vertical = (6 * unit).roundToInt()
    val top = vertical + Math.floorDiv(lineGap, 2)
    val bottom = 2 * vertical + lineGap - top
    var cornerRadius = 0f
        private set

    init {
        paint.color = GLASS
        setPadding(side, top, side, bottom)
    }

    fun fit(lines: Int, height: Int) {
        cornerRadius = if (lines == 1) height / 2f else minOf(14 * unit, height / 3f)
    }

    override fun onDraw(shape: Shape, canvas: Canvas, paint: Paint) {
        canvas.drawRoundRect(0f, 0f, shape.width, shape.height, cornerRadius, cornerRadius, paint)
    }
}
