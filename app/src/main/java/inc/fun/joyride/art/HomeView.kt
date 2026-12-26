package inc.`fun`.joyride.art

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.OvershootInterpolator
import android.widget.*
import inc.`fun`.joyride.R
import inc.`fun`.joyride.skydive.CursorStyle
import inc.`fun`.joyride.skydive.SkydiveOffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Things one can say. The user's own cursor goes from one to the next, or wherever a finger leads it. */
internal class SayingsView(context: Context) : FrameLayout(context) {
    private val hint = context.words(context.getString(R.string.say_this), 15)
    private val rows = context.resources.getStringArray(R.array.sayings).map { context.words(it, 29, Look.DIM, 700) }
    private val cursor = ImageView(context)
    private var tip = CursorStyle.of(context).tip
    private val side = context.dp(52)
    private var shown = 0
    private var active = -1
    private val moving get() = ValueAnimator.areAnimatorsEnabled()
    private val next = Runnable { visit((active + 1) % shown.coerceAtLeast(1)) }

    init {
        clipChildren = false
        clipToPadding = false
        contentDescription = context.getString(R.string.say_this) + "\n" + rows.joinToString("\n") { it.text }
        addView(hint, WRAP_CONTENT, WRAP_CONTENT)
        for (row in rows) addView(row, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = side })
        addView(cursor, side, side)
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun dress() {
        val style = CursorStyle.of(context)
        tip = style.tip
        cursor.setImageBitmap(style.picture(context, side))
        cursor.pivotX = tip.x * side
        cursor.pivotY = tip.y * side
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val top = hint.height + context.dp(22)
        val tall = rows.maxOf { it.height } + context.dp(18)
        shown = ((height - top + context.dp(18)) / tall).coerceIn(0, rows.size)
        val step = if (shown > 0) minOf((height - top) / shown, tall * 5 / 4).coerceAtLeast(tall) else tall
        rows.forEachIndexed { i, row ->
            row.offsetTopAndBottom(top + i * step - row.top)
            row.visibility = if (i < shown) VISIBLE else INVISIBLE
        }
        hint.visibility = if (shown > 0) VISIBLE else INVISIBLE
        cursor.visibility = hint.visibility
        if (shown > 0 && active < 0) arrive()
        if (shown > 0 && (changed || active < 0)) post { visit(active.coerceIn(0, shown - 1), jump = true) }
    }

    /** Come up one after another, once, when the page opens. */
    private fun arrive() {
        if (!moving) return
        (listOf(hint) + rows).forEachIndexed { i, row ->
            row.alpha = 0f
            row.translationY = context.dp(22).toFloat()
            row.animate().alpha(1f).translationY(0f).setStartDelay(40L * i).setDuration(360).setInterpolator(Look.glide).start()
        }
        cursor.alpha = 0f
        cursor.animate().alpha(1f).setStartDelay(260).setDuration(160).start()
    }

    private fun mark(index: Int) {
        if (index == active) return
        rows.getOrNull(active)?.setTextColor(Look.DIM)
        active = index
        rows.getOrNull(index)?.setTextColor(Look.PAPER)
    }

    private fun place(x: Float, y: Float, ms: Long, then: () -> Unit = {}) {
        cursor.animate().cancel()
        val left = x - tip.x * side
        val top = y - tip.y * side
        if (ms == 0L || !moving) { cursor.translationX = left; cursor.translationY = top; then() }
        else cursor.animate().translationX(left).translationY(top).setDuration(ms).setInterpolator(Look.glide).withEndAction(then).start()
    }

    private fun press() {
        if (!moving) return
        cursor.scaleX = .8f
        cursor.scaleY = .8f
        cursor.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2.4f)).start()
    }

    private fun visit(index: Int, jump: Boolean = false) {
        removeCallbacks(next)
        val row = rows.getOrNull(index) ?: return
        if (jump) mark(index)
        val end = row.layout?.let { row.left + it.getLineWidth(it.lineCount - 1) } ?: row.right.toFloat()
        place(end + context.dp(5), row.top + row.height * .62f, if (jump) 0 else 620) { mark(index); press() }
        if (isShown && moving && shown > 1) postDelayed(next, STAY_MS)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (shown == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                removeCallbacks(next)
                parent.requestDisallowInterceptTouchEvent(true)
                place(event.x, event.y, if (event.actionMasked == MotionEvent.ACTION_DOWN) 160 else 0)
                val near = rows.take(shown).indices.minBy { abs(rows[it].y + rows[it].height / 2f - event.y) }
                if (near != active) { mark(near); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            }
            else -> { press(); postDelayed(next, STAY_MS) }
        }
        return true
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(next)
        if (isVisible) { dress(); if (moving && shown > 1) postDelayed(next, STAY_MS) } else cursor.animate().cancel()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(next)
        cursor.animate().cancel()
        super.onDetachedFromWindow()
    }

    private companion object { const val STAY_MS = 2_600L }
}

internal class HomeView(context: Context, start: () -> Unit, settings: () -> Unit, cursor: () -> Unit, mute: () -> Unit) : LinearLayout(context) {
    private var live = false
    private val low = resources.configuration.screenHeightDp < 480
    private val name = context.words(context.getString(R.string.brand), 19, Look.PAPER, 700)
    private val gear = context.icon(R.drawable.settings, R.string.settings) { settings() }
    private val sayings = SayingsView(context)
    private val self = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val state = context.headline("", 40)
    private val stateNote = context.words(context.getString(R.string.session_note), 16)
    private val now = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        addView(self, context.dp(88), context.dp(88))
        addView(state.apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(20) })
        addView(stateNote, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
    }
    private val stage = FrameLayout(context).apply {
        clipChildren = false
        addView(sayings, MATCH_PARENT, MATCH_PARENT)
        addView(now, MATCH_PARENT, MATCH_PARENT)
    }
    private var access: SkydiveAccessView? = null
    private val status = context.words("", 15, 0xffc9cbd3.toInt()).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        gravity = Gravity.CENTER_VERTICAL
    }
    private val levels = SkydiveOffer.Depth.entries
    private val depth = Choice(context, context.getString(R.string.depth), levels.map { context.getString(it.label) },
        levels.indexOf(SkydiveOffer.depth(context))) { SkydiveOffer.choose(context, levels[it]); explain() }
    private val depthNote = context.words("", 14)
    private val depthRow = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.BOTTOM
            addView(context.words(context.getString(R.string.depth), 15, Look.PAPER, 600))
            addView(depthNote, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = context.dp(10) })
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(depth, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(10) })
    }
    private val button = context.slab("") { start() }.apply {
        textSize = 28f
        letterSpacing = -.03f
        typeface = Typeface.create(Typeface.DEFAULT, 800, false)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        minimumHeight = context.dp(96)
        setPadding(context.dp(24), context.dp(12), context.dp(22), context.dp(12))
    }
    private val mic = requireNotNull(context.getDrawable(R.drawable.microphone)).mutate().apply { setBounds(0, 0, context.dp(30), context.dp(30)) }
    private val sign = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val signName = context.words("", 13).apply { gravity = Gravity.CENTER; isSingleLine = true }
    private val corner = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        filterTouchesWhenObscured = true
        background = context.pressable(Look.PANEL, 28)
        isFocusable = true
        gives()
        addView(sign, context.dp(46), context.dp(40))
        addView(signName, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(7) })
        for (part in listOf(sign, signName)) part.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener { if (live) mute() else cursor() }
    }
    private val dock = LinearLayout(context).apply {
        addView(button, LayoutParams(0, MATCH_PARENT, 1f))
        addView(corner, LayoutParams(context.dp(96), MATCH_PARENT).apply { marginStart = context.dp(10) })
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        val side = context.dp(Look.SIDE)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(side, 0, side - context.dp(12), 0)
            addView(name, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(gear, context.dp(48), context.dp(48))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(6) })
        addView(stage, LayoutParams(MATCH_PARENT, 0, 1f).apply { setMargins(side, context.dp(if (low) 0 else 22), side, context.dp(if (low) 4 else 16)) })
        addView(status, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(side, 0, side, context.dp(18)) })
        addView(depthRow, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(side, 0, side, context.dp(14)) })
        addView(dock, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(context.dp(16), 0, context.dp(16), context.dp(16)) })
        explain()
    }

    private fun explain() { depthNote.text = context.getString(SkydiveOffer.depth(context).detail) }

    fun showAccount(signing: Boolean, finishing: Boolean, canResume: Boolean, error: String?, switch: () -> Unit) {
        sayings.visibility = GONE
        now.visibility = GONE
        status.visibility = GONE
        depthRow.visibility = GONE
        dock.visibility = GONE
        gear.visibility = if (signing) INVISIBLE else VISIBLE
        val panel = access ?: SkydiveAccessView(context, switch).also { access = it; stage.addView(it, MATCH_PARENT, MATCH_PARENT) }
        panel.show(signing, finishing, canResume, error)
    }

    fun show(live: Boolean, pending: Boolean, message: String, muted: Boolean? = null, addWidget: (() -> Unit)? = null) {
        access?.let { stage.removeView(it); access = null }
        this.live = live
        dock.visibility = VISIBLE
        sayings.visibility = if (live) GONE else VISIBLE
        now.visibility = if (live) VISIBLE else GONE
        if (live) self.setImageBitmap(CursorStyle.of(context).picture(context, context.dp(88)))
        state.text = when { !live -> ""; muted == true -> context.getString(R.string.state_muted); else -> message.ifEmpty { context.getString(R.string.session_active) } }
        stateNote.setText(if (muted == true) R.string.muted_note else R.string.session_note)
        gear.visibility = if (live || pending) INVISIBLE else VISIBLE

        val color = if (live) Look.STOP else Look.accent(context)
        button.background = context.pressable(color, 28)
        button.setTextColor(Look.on(color))
        mic.setTint(Look.on(color))
        button.setCompoundDrawables(null, null, if (live) null else mic, null)
        button.text = context.getString(if (live) R.string.stop else R.string.start)
        button.contentDescription = context.getString(if (live) R.string.stop_session else R.string.start_voice)
        button.isEnabled = live || !pending
        // Another window over the page may hide what Start asks for. Stopping is safe whatever lies on top.
        button.filterTouchesWhenObscured = !live
        button.alpha = if (button.isEnabled) 1f else .5f

        // What stands beside Start: the cursor to change, or during a session the microphone.
        corner.visibility = if (live && muted == null) GONE else VISIBLE
        corner.isEnabled = live || !pending
        corner.filterTouchesWhenObscured = muted != false || !live
        val pad = context.dp(if (live) 5 else 0)
        sign.setPadding(pad, pad, pad, pad)
        if (live) {
            sign.setImageResource(if (muted == true) R.drawable.microphone_off else R.drawable.microphone)
            signName.setText(if (muted == true) R.string.microphone_off else R.string.microphone_on)
            corner.contentDescription = context.getString(if (muted == true) R.string.unmute_microphone else R.string.mute_microphone)
        } else {
            sign.setImageBitmap(CursorStyle.of(context).picture(context, context.dp(40)))
            signName.setText(R.string.cursor)
            corner.contentDescription = context.getString(R.string.cursor_change)
        }
        signName.setTextColor(if (live && muted == true) Look.STOP else Look.QUIET)
        depth.select(levels.indexOf(SkydiveOffer.depth(context)))
        explain()
        // It takes effect with the next session.
        depthRow.visibility = if (live || pending) GONE else VISIBLE
        // A phone on its side has room for the button or the offer, not both.
        val offer = addWidget != null && !low && !live && !pending && message.isEmpty()
        status.text = when { offer -> context.getString(R.string.add_widget); live -> ""; else -> message }
        status.setTextColor(if (offer) Look.accent(context) else 0xffc9cbd3.toInt())
        status.minimumHeight = if (offer) context.dp(48) else 0
        status.setOnClickListener(if (offer) OnClickListener { addWidget!!() } else null)
        status.isClickable = offer
        status.isFocusable = offer
        status.visibility = if (status.text.isEmpty()) GONE else VISIBLE
    }

    // On a short screen the sayings give way first, and then the page scrolls.
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        super.onMeasure(widthSpec, heightSpec)
        fun edges(view: View) = (view.layoutParams as LayoutParams).run { topMargin + bottomMargin }
        val used = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE && it !== stage }.sumOf { it.measuredHeight + edges(it) } + edges(stage)
        val least = access?.run { measure(MeasureSpec.makeMeasureSpec(stage.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); measuredHeight } ?: 0
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxOf(measuredHeight, used + least), MeasureSpec.EXACTLY))
    }
}
