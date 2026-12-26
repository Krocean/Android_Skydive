package inc.`fun`.joyride.art

import android.content.Context
import android.graphics.Color
import android.text.method.LinkMovementMethod
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import inc.`fun`.joyride.R

/** One line of the settings page: what it is, what it does, a mark for what a tap leads to or how it stands, and what the tap runs. */
internal class Setting(val name: Int, val note: Int = 0, val mark: Int = 0, val state: Int = 0, val color: Int = Look.PAPER, val tap: () -> Unit)

internal class SettingsView(context: Context, back: () -> Unit, groups: List<Pair<Int, List<Setting>>>, version: String,
    val notices: Boolean = false) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        val edge = context.dp(Look.SIDE)
        addView(context.topBar(back), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(6) })
        addView(context.headline(context.getString(R.string.settings)), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(10), edge, 0) })
        for ((title, settings) in groups) {
            addView(context.words(context.getString(title), 15).apply { isAccessibilityHeading = true },
                LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(28), edge, context.dp(10)) })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                background = context.shape(Look.PANEL, 24)
                clipToOutline = true
                for (setting in settings) addView(row(setting), MATCH_PARENT, WRAP_CONTENT)
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(context.dp(16), 0, context.dp(16), 0) })
        }
        addView(context.words(context.getText(R.string.home_credit), 14).apply {
            setLinkTextColor(Look.PAPER)
            movementMethod = LinkMovementMethod.getInstance()
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, context.dp(28), edge, context.dp(6)) })
        addView(context.words(version, 14), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(edge, 0, edge, context.dp(28)) })
    }

    private fun row(setting: Setting) = LinearLayout(context).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(60)
        setPadding(context.dp(20), context.dp(14), context.dp(20), context.dp(14))
        background = context.pressable(Look.PANEL, 0)
        isFocusable = true
        filterTouchesWhenObscured = true
        val name = context.getString(setting.name)
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.words(name, 17, setting.color, 600))
            if (setting.note != 0) addView(context.words(context.getString(setting.note), 14), LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = context.dp(5) })
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        if (setting.state != 0) addView(context.words(context.getString(setting.state), 15), LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = context.dp(12) })
        if (setting.mark != 0) addView(ImageView(context).apply {
            setImageResource(setting.mark)
            imageTintList = android.content.res.ColorStateList.valueOf(Look.DIM)
        }, LayoutParams(context.dp(22), context.dp(22)).apply { marginStart = context.dp(if (setting.state != 0) 4 else 12) })
        contentDescription = listOf(name, setting.state.takeIf { it != 0 }?.let(context::getString), setting.note.takeIf { it != 0 }?.let(context::getString))
            .filterNotNull().joinToString("\n")
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: android.view.View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener { setting.tap() }
    }
}
