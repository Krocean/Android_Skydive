// Adapted for Skydroid from nOS setup. Copyright 2026 Fun Limited Liability Company.
// SPDX-License-Identifier: Apache-2.0
package inc.`fun`.joyride.art

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.text.LineBreaker
import android.media.AudioManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.CharacterStyle
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import androidx.core.net.toUri
import inc.`fun`.joyride.AccessGuide
import inc.`fun`.joyride.R
import inc.`fun`.joyride.skydive.CursorStyle

// MainActivity already accounts for the system bars and display cutout.
private fun View.setPagePadding(top: Int = 0) {
    val side = context.dp(16)
    setPadding(side, top, side, context.dp(16))
}

private fun Context.label(text: CharSequence, size: Int = 15) = words(text, size).apply { gravity = Gravity.CENTER }

private fun Context.title(words: CharSequence) = headline(words, 28).apply {
    gravity = Gravity.CENTER
    minimumHeight = lineHeight
    breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
}

private fun Context.supportsArt() =
    getSystemService(ActivityManager::class.java)!!.deviceConfigurationInfo.reqGlEsVersion >= 0x30000

private fun Context.still() = ImageView(this).apply {
    setImageBitmap(CursorStyle().picture(context, context.dp(150)))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Keep the pouch, floor and landing point fixed while Joy's introduction fades in. */
internal class WelcomeView(context: Context, opened: Boolean, private val next: () -> Unit) :
    LinearLayout(context), SkyView.Listener {
    private fun introLine(text: CharSequence) = context.title(text).apply {
        visibility = INVISIBLE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    // The nOS “Take me home.” highlight breathes from the tear dot's blue toward white.
    private val glow = object : CharacterStyle() {
        var light = 1f

        override fun updateDrawState(paint: TextPaint) {
            val blue = SetupTokens.COLOR_TEAR_DOT
            fun tint(channel: Int) = (channel + (255 - channel) * .38f * light).toInt()
            paint.color = Color.rgb(tint(Color.red(blue)), tint(Color.green(blue)), tint(Color.blue(blue)))
            val shadow = Color.argb((145 * light).toInt(), Color.red(blue), Color.green(blue), Color.blue(blue))
            paint.setShadowLayer(.16f * paint.textSize, 0f, 0f, shadow)
        }
    }
    private val greeting = introLine(context.getString(R.string.greeting))
    private val description = introLine(SpannableStringBuilder()
        .append(context.getString(R.string.intro_do))
        .append(context.getString(R.string.intro_fast), glow, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE))
    private val pulse = ValueAnimator.ofFloat(1f, 0f).apply {
        duration = 1600L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            glow.light = it.animatedValue as Float
            description.invalidate()
        }
    }
    private val copy = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(context.dp(20), 0, context.dp(20), 0)
        addView(greeting, MATCH_PARENT, WRAP_CONTENT)
        addView(description, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(24) })
    }
    private val words = ScrollView(context).apply {
        visibility = INVISIBLE
        addView(copy)
    }
    private val hint = context.label(context.getString(R.string.open_package)).apply {
        minimumHeight = context.dp(48)
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
    }
    private val action = context.slab(context.getString(R.string.next), tap = next).apply { visibility = INVISIBLE }
    private var still: ImageView? = null
    private var art: SkyView? = null
    private var ready = false
    var unwrapped = opened
        private set

    private val stage = object : FrameLayout(context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val gap = minOf(height / 10, context.dp(37))
            val y = maxOf(height / 4 + gap, minOf((this@WelcomeView.height - greeting.lineHeight) / 2,
                height - copy.height - gap))
            words.layout(0, y, width, minOf(height - context.dp(10), y + copy.height))
            val size = minOf(context.dp(179), width / 2, y - gap)
            val bottom = y - gap
            art?.position(bottom - size * .5f, size.toFloat())
            val x = (width - size) / 2
            still?.layout(x, bottom - size, x + size, bottom)
        }
    }

    init {
        orientation = VERTICAL
        addView(stage, LayoutParams(MATCH_PARENT, context.dp(180), 1f))
        val foot = FrameLayout(context)
        foot.setPagePadding()
        foot.addView(hint, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        foot.addView(action, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        addView(foot, MATCH_PARENT, WRAP_CONTENT)
        stage.addView(words, MATCH_PARENT, MATCH_PARENT)
        if (context.supportsArt()) {
            val surface = SkyView(context, SkyView.Scene.WELCOME, this)
            art = surface
            stage.addView(surface, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            hint.setOnClickListener { surface.performClick() }
            if (opened) surface.rest()
        } else failed()
        for (target in listOf(stage, copy)) {
            target.setOnClickListener { if (ready) next() else art?.advanceIntro() }
            target.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    override fun failed() {
        art?.let(stage::removeView)
        art = null
        stage.addView(context.still().also { still = it }, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        unwrapped = true
        reveal(UnwrapMotion.READ)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) startGlow() else pulse.cancel()
    }

    private fun startGlow() {
        if (description.isShown && !pulse.isStarted && ValueAnimator.areAnimatorsEnabled()) pulse.start()
    }

    override fun progress(motion: UnwrapMotion) {
        if (!unwrapped) {
            unwrapped = true
            hint.animate().alpha(0f).setDuration(210).start()
        }
        if (motion.introTime() >= 0) reveal(motion.introTime())
    }

    private fun reveal(ms: Float) {
        fun fade(v: View, cue: Float) {
            v.alpha = UnwrapMotion.ease(cue, cue + SetupTokens.REVEAL_MS, ms)
            if (v.alpha > 0) v.visibility = VISIBLE
        }
        hint.visibility = INVISIBLE
        words.visibility = VISIBLE
        fade(greeting, UnwrapMotion.HI)
        fade(description, UnwrapMotion.DESCRIPTION)
        startGlow()
        fade(action, UnwrapMotion.BUTTON)
        ready = ms >= UnwrapMotion.BUTTON
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }
}

private fun Context.illustration(scene: SkyView.Scene) = FrameLayout(this).apply {
    fun fallback() {
        removeAllViews()
        addView(still(), FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER))
    }
    if (supportsArt()) {
        addView(SkyView(context, scene, object : SkyView.Listener {
            override fun progress(motion: UnwrapMotion) {}
            override fun failed() = fallback()
        }), MATCH_PARENT, MATCH_PARENT)
    } else fallback()
}

/** The two account and access steps share nOS's title, interactive stage and footer. */
internal class SetupView(
    context: Context, access: Boolean, back: () -> Unit, private val primary: () -> Unit, skip: () -> Unit
) : LinearLayout(context) {
    private val heading = context.headline("", 32)
    private val detail = context.words("", 17).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val action = context.slab("", tap = primary)
    private val later = context.quiet(context.getString(R.string.skip), skip)
    private val center: FrameLayout

    init {
        orientation = VERTICAL
        setPadding(0, context.dp(6), 0, context.dp(16))
        addView(context.topBar(back), MATCH_PARENT, WRAP_CONTENT)
        val edge = context.dp(Look.SIDE)
        addView(heading, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(10), edge, 0) })
        addView(detail, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(14), edge, 0) })
        val kind = if (access) SkyView.Scene.ACCESS else SkyView.Scene.SIGN_IN
        center = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                if (getChildAt(0) is VideoView || getChildAt(0) is GalaxyGuideView) return
                val side = minOf(context.dp(if (access) 344 else 280), measuredWidth, measuredHeight)
                val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                getChildAt(0).measure(exact, exact)
            }
        }
        center.addView(context.illustration(kind), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        addView(center, LayoutParams(MATCH_PARENT, context.dp(180), 1f).apply { setMargins(edge, context.dp(16), edge, context.dp(16)) })
        val side = context.dp(16)
        addView(action, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(side, 0, side, 0) })
        addView(later, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(side, context.dp(8), side, 0) })
    }

    fun showAccessHelp(retrying: Boolean, appInfo: () -> Unit, guide: () -> Unit,
                       profile: AccessGuide = AccessGuide.ANDROID) {
        detail.setTextColor(0xffc9cbd3.toInt())
        val galaxy = profile != AccessGuide.ANDROID
        val artwork = center.getChildAt(0)
        val controls = context.getString(R.string.controls_name)
        if (retrying) {
            if (artwork is VideoView || artwork is GalaxyGuideView) {
                center.removeAllViews()
                center.addView(context.illustration(SkyView.Scene.ACCESS),
                    FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            }
            val retry = if (galaxy) context.getString(R.string.galaxy_retry, controls)
                else TextUtils.expandTemplate(context.getText(R.string.retry_help), controls)
            show(context.getString(R.string.retry_title), retry,
                context.getString(R.string.open_accessibility), canSkip = true)
            action.setOnClickListener { primary() }
            later.setText(R.string.still_blocked)
            later.setOnClickListener { guide() }
        } else if (galaxy) {
            if (artwork !is GalaxyGuideView) {
                center.removeAllViews()
                center.addView(GalaxyGuideView(context, profile), MATCH_PARENT, MATCH_PARENT)
            }
            show(context.getString(R.string.access_help_title), context.getString(R.string.galaxy_help, controls),
                context.getString(R.string.open_app_info), canSkip = true)
            action.setOnClickListener { appInfo() }
            later.setText(R.string.open_accessibility)
            later.setOnClickListener { primary() }
        } else {
            if (artwork !is VideoView) addGuideVideo()
            show(context.getString(R.string.access_help_title), context.getText(R.string.access_help),
                context.getString(R.string.open_app_info))
            action.setOnClickListener { appInfo() }
        }
    }

    private fun addGuideVideo() {
        center.removeAllViews()
        center.addView(object : VideoView(context) {
            override fun onVisibilityAggregated(isVisible: Boolean) {
                super.onVisibilityAggregated(isVisible)
                if (isVisible) start() else pause()
            }
        }.apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dp(20).toFloat())
                }
            }
            clipToOutline = true
            setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
            setOnPreparedListener { it.isLooping = true }
            setOnErrorListener { _, _, _ ->
                // Keep the written instructions and Settings shortcut usable.
                visibility = GONE
                true
            }
            setVideoURI("android.resource://${context.packageName}/${R.raw.allow_restricted_settings}".toUri())
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }

    fun show(title: String, body: CharSequence, button: String, canSkip: Boolean = false, busy: Boolean = false) {
        heading.text = title
        detail.text = body
        action.text = button
        action.isEnabled = !busy
        action.alpha = if (busy) .5f else 1f
        later.visibility = if (canSkip) VISIBLE else GONE
    }
}

/** This account cannot use Skydive. Say so in place of the sayings, with the way out within reach. */
internal class SkydiveAccessView(context: Context, switch: () -> Unit) : LinearLayout(context) {
    private val title = context.headline("", 32)
    private val detail = context.words("", 17).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setLinkTextColor(Look.accent(context))
        movementMethod = LinkMovementMethod.getInstance()
    }
    private val action = context.slab(context.getString(R.string.switch_account), tap = switch)

    init {
        orientation = VERTICAL
        gravity = Gravity.BOTTOM
        val style = CursorStyle.of(context)
        addView(ImageView(context).apply {
            setImageBitmap(style.copy(tint = 0xff22242e.toInt()).picture(context, context.dp(96)))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, context.dp(96), context.dp(96))
        addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(28) })
        addView(detail, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(14) })
        addView(action, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(32); marginStart = -context.dp(8); marginEnd = -context.dp(8) })
    }

    fun show(signing: Boolean, finishing: Boolean, canResume: Boolean, error: String?) {
        title.setText(if (signing) R.string.switch_account else R.string.skydive_access_title)
        detail.text = when {
            signing && !finishing -> context.getString(R.string.sign_in_browser)
            signing || !error.isNullOrEmpty() -> error
            else -> context.getText(R.string.skydive_access_detail)
        }
        detail.visibility = if (detail.text.isNullOrEmpty()) GONE else VISIBLE
        action.text = when {
            finishing -> context.getString(R.string.sign_in_finishing)
            !signing -> context.getString(R.string.switch_account)
            canResume -> context.getString(R.string.sign_in_resume)
            else -> context.getString(R.string.sign_in_opening)
        }
        action.isEnabled = !signing || canResume
        action.alpha = if (action.isEnabled) 1f else .5f
    }
}
