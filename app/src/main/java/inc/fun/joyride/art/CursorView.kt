package inc.`fun`.joyride.art

import android.content.Context
import android.graphics.*
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import inc.`fun`.joyride.R
import inc.`fun`.joyride.skydive.CursorStyle
import inc.`fun`.joyride.skydive.SkydivePointer
import kotlin.math.roundToInt

/** Half light and half dark, as apps are. Under a finger the cursor takes its real size. */
private class CursorStage(context: Context) : FrameLayout(context) {
    private val big = ImageView(context)
    private val real = SkydivePointer(context)
    private val pen = Paint()
    private val side = context.dp(148)
    private val rest = Runnable { big.animate().alpha(1f).setDuration(160).start() }

    init {
        setWillNotDraw(false)
        clipToOutline = true
        background = context.shape(Look.PANEL, 28)
        contentDescription = context.getString(R.string.cursor_stage)
        addView(big, LayoutParams(side, side, Gravity.CENTER))
        addView(real, MATCH_PARENT, MATCH_PARENT)
    }

    override fun onDraw(canvas: Canvas) {
        pen.color = 0xfff1f2f5.toInt()
        canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), pen)
    }

    fun dress(style: CursorStyle) {
        big.setImageBitmap(style.picture(context, side))
        real.restyle(style)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        removeCallbacks(rest)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                big.animate().cancel()
                big.alpha = 0f
                real.targetChanged(true)
                real.point(event.x, event.y, false, 0)
            }
            MotionEvent.ACTION_MOVE -> real.point(event.x, event.y, false, 0)
            else -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) real.point(event.x, event.y, true, 0)
                postDelayed(rest, 1_500)
            }
        }
        return true
    }
}

internal class CursorView(context: Context, back: () -> Unit, private val changed: () -> Unit, private val choosePicture: () -> Unit) :
    LinearLayout(context) {
    private var style = CursorStyle.of(context)
    /** A finger is on a slider. Only the preview follows it: the rest takes too long to draw at every step. */
    private var sliding = false
    private var reading = false
    private val stage = CursorStage(context)
    private val shapes = LinearLayout(context)
    private val tints = List(2) { LinearLayout(context) }
    private val hue = slider(360)
    private val size = slider(CursorStyle.LARGE - CursorStyle.SMALL)
    private val sizeNow = context.words("", 15)
    private val press = Choice(context, context.getString(R.string.cursor_press), CursorStyle.Press.entries.map { context.getString(it.label) },
        style.press.ordinal) { change(style.copy(press = CursorStyle.Press.entries[it])) }
    private val eyes = Switch(context).apply {
        text = context.getString(R.string.cursor_eyes)
        textSize = 17f
        setTextColor(Look.PAPER)
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        minimumHeight = context.dp(60)
        setOnCheckedChangeListener { _, on -> if (on != style.eyes) change(style.copy(eyes = on)) }
    }
    private val dyes = mutableListOf<View>()

    init {
        orientation = VERTICAL
        val reset = context.quiet(context.getString(R.string.cursor_reset)) { change(style.plain()) }.apply { textSize = 15f; minimumHeight = context.dp(48); minWidth = 0; minimumWidth = 0 }
        addView(context.topBar(back, reset), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(6) })
        val edge = context.dp(Look.SIDE)
        addView(context.headline(context.getString(R.string.cursor)), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(10), edge, context.dp(18)) })
        addView(stage, LayoutParams(MATCH_PARENT, context.dp(228)).apply { setMargins(context.dp(16), 0, context.dp(16), 0) })
        addView(context.words(context.getString(R.string.cursor_try), 14), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(12), edge, 0) })

        title(R.string.cursor_shape)
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(context.dp(16), 0, context.dp(16), 0)
            addView(shapes)
        }, MATCH_PARENT, WRAP_CONTENT)

        dye(title(R.string.cursor_color))
        for (row in tints) { dye(row); addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(context.dp(14), 0, context.dp(14), 0) }) }
        hue.contentDescription = context.getString(R.string.cursor_hue)
        hue.progressDrawable = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            IntArray(13) { Color.HSVToColor(floatArrayOf(it * 30f % 360, .72f, 1f)) }).apply { cornerRadius = context.dp(8).toFloat() }
        hue.setOnSeekBarChangeListener(moved { style.copy(tint = Color.HSVToColor(floatArrayOf(it % 360f, .72f, 1f))) })
        dye(hue)
        addView(hue, LayoutParams(MATCH_PARENT, context.dp(48)).apply { setMargins(context.dp(8), context.dp(6), context.dp(8), 0) })

        addView(LinearLayout(context).apply {
            gravity = Gravity.BOTTOM
            addView(heading(R.string.cursor_size), LayoutParams(0, WRAP_CONTENT, 1f))
            addView(sizeNow)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(28), edge, context.dp(4)) })
        size.contentDescription = context.getString(R.string.cursor_size)
        size.progressDrawable = LayerDrawable(arrayOf(context.shape(Look.RAISED, 8), ClipDrawable(context.shape(Color.WHITE, 8), Gravity.START, ClipDrawable.HORIZONTAL)))
            .apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
        size.setOnSeekBarChangeListener(moved { style.copy(size = CursorStyle.SMALL + it) })
        addView(size, LayoutParams(MATCH_PARENT, context.dp(48)).apply { setMargins(context.dp(8), 0, context.dp(8), 0) })

        title(R.string.cursor_press)
        addView(press, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(context.dp(16), 0, context.dp(16), 0) })
        addView(eyes, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(20), edge, context.dp(28)) })
    }

    private fun dye(view: View) { dyes += view }
    private fun heading(text: Int) = context.words(context.getString(text), 17, Look.PAPER, 600).apply { isAccessibilityHeading = true }
    private fun title(text: Int) = heading(text).also {
        addView(it, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(context.dp(Look.SIDE), context.dp(28), context.dp(Look.SIDE), context.dp(12)) })
    }

    private fun slider(most: Int) = SeekBar(context).apply {
        max = most
        splitTrack = false
        minHeight = context.dp(12)
        maxHeight = context.dp(12)
        thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(context.dp(28), context.dp(28))
            setColor(Look.PAPER)
            setStroke(context.dp(4), Color.BLACK)
        }
        thumbOffset = context.dp(14)
        setPadding(context.dp(16), 0, context.dp(16), 0)
        background = null
    }

    private fun moved(next: (Int) -> CursorStyle) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, value: Int, byUser: Boolean) {
            if (!byUser) return
            // A key or a screen reader moves it a step at a time, without holding on.
            if (!sliding) return change(next(value))
            style = next(value)
            preview()
        }
        override fun onStartTrackingTouch(bar: SeekBar) { sliding = true; bar.parent.requestDisallowInterceptTouchEvent(true) }
        override fun onStopTrackingTouch(bar: SeekBar) { sliding = false; keep() }
    }

    private fun change(next: CursorStyle) {
        if (next == style) return
        style = next
        keep()
    }

    private fun keep() {
        style.save(context)
        show()
        changed()
    }

    /** A picture may have been chosen elsewhere, or is still being read. */
    fun reload(reading: Boolean) {
        val now = CursorStyle.of(context)
        if (sliding || now == style && reading == this.reading) return
        style = now
        this.reading = reading
        show()
    }

    /** One choice of several. It stays in place when chosen, so that a screen reader does not lose it. */
    private inner class Tile(name: String, private val round: Int, tap: () -> Unit) : ImageView(context) {
        var chosen = false
            private set

        init {
            scaleType = ScaleType.CENTER
            contentDescription = name
            isFocusable = true
            gives()
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); tap() }
        }

        fun choose(on: Boolean, edge: Int) {
            chosen = on
            background = context.pressable(Look.PANEL, round, if (on) edge else 0)
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = RadioButton::class.java.name
            info.isCheckable = true
            @Suppress("DEPRECATION")
            info.isChecked = chosen
        }
    }

    private val forms = CursorStyle.Shape.entries.map { shape ->
        val tile = Tile(context.getString(shape.label), 22) {
            // The photo kept from before comes back first. Another tap changes it.
            if (shape == CursorStyle.Shape.OWN && (style.shape == shape || !CursorStyle.hasOwn(context))) choosePicture()
            else change(style.copy(shape = shape))
        }
        val label = context.words(context.getString(shape.label), 14).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        shapes.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(tile, context.dp(80), context.dp(80))
            addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
        }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = context.dp(10) })
        Triple(shape, tile, label)
    }
    private val colors = context.resources.getStringArray(R.array.tints).let { names ->
        CursorStyle.TINTS.mapIndexed { i, tint ->
            val tile = Tile(names[i], 26) { change(style.copy(tint = tint)) }
            tints[i / 5].addView(tile, LayoutParams(0, context.dp(60), 1f))
            tint to tile
        }
    }

    init { show() }

    private fun preview() {
        stage.dress(style)
        sizeNow.text = context.getString(R.string.cursor_size_now, (style.size * 100f / CursorStyle.SIZE).roundToInt())
    }

    private fun show() {
        val accent = style.accent
        preview()
        for ((shape, tile, label) in forms) {
            val own = shape == CursorStyle.Shape.OWN
            val chosen = shape == style.shape
            tile.choose(chosen, accent)
            if (own && !CursorStyle.hasOwn(context)) tile.setImageResource(R.drawable.add)
            else tile.setImageBitmap(style.copy(shape = shape).picture(context, context.dp(44)))
            if (own) label.text = context.getString(if (reading) R.string.shape_own_reading else if (chosen) R.string.shape_own_change else shape.label)
            if (own) tile.contentDescription = label.text
            label.setTextColor(if (chosen) Look.PAPER else Look.QUIET)
            label.typeface = Typeface.create(Typeface.DEFAULT, if (chosen) 600 else 400, false)
        }
        for ((tint, tile) in colors) {
            tile.choose(tint == style.tint, accent)
            tile.background = null
            tile.setImageDrawable(Swatch(tint, tint == style.tint, context.dp(52), context.resources.displayMetrics.density))
        }
        // A picture keeps its own colors and face.
        val drawn = style.shape != CursorStyle.Shape.OWN
        for (view in dyes + eyes) view.visibility = if (drawn) VISIBLE else GONE
        val hsv = FloatArray(3).also { Color.colorToHSV(style.tint, it) }
        hue.progress = hsv[0].roundToInt()
        size.progress = style.size - CursorStyle.SMALL
        size.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        press.select(style.press.ordinal)
        eyes.isChecked = style.eyes
        eyes.thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, Look.QUIET))
        eyes.trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accent and 0xffffff or (0x66 shl 24), Look.RAISED))
    }

    private class Swatch(private val tint: Int, private val chosen: Boolean, private val side: Int, private val d: Float) : android.graphics.drawable.Drawable() {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun getIntrinsicWidth() = side
        override fun getIntrinsicHeight() = side
        override fun draw(canvas: Canvas) {
            val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
            pen.style = Paint.Style.FILL
            pen.color = tint
            canvas.drawCircle(x, y, if (chosen) 16 * d else 20 * d, pen)
            pen.style = Paint.Style.STROKE
            if (chosen) { pen.strokeWidth = 2.5f * d; pen.color = Look.PAPER; canvas.drawCircle(x, y, 22 * d, pen) }
            else if (Color.luminance(tint) < .1f) { pen.strokeWidth = d; pen.color = Look.DIM; canvas.drawCircle(x, y, 20 * d, pen) }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(filter: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
