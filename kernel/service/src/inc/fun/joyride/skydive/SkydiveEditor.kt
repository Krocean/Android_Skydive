package inc.`fun`.joyride.skydive

import android.accessibilityservice.InputMethod
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Commit one edit to the focused editor. Never use the clipboard or retry an uncertain edit. */
internal object SkydiveEditor {
    fun sensitive(type: Int) = when (type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
        0x81, 0x91, 0xe1, 0x12 -> true // password, visible password, web password, numeric password
        else -> false
    }

    // A Tab may advance the form, but must never activate Send, Go, or Done.
    fun navigation(key: String, options: Int): Int? {
        val action = options and EditorInfo.IME_MASK_ACTION
        return when (key.lowercase()) {
            "tab" -> EditorInfo.IME_ACTION_NEXT.takeIf {
                action == it || options and EditorInfo.IME_FLAG_NAVIGATE_NEXT != 0
            }
            "enter", "return" -> action.takeIf {
                options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
                    (it == EditorInfo.IME_ACTION_NEXT || it == EditorInfo.IME_ACTION_PREVIOUS)
            }
            else -> null
        }
    }

    /** What Return means in this field: a keyboard action, a new line, or a plain key. */
    fun enter(options: Int, multiline: Boolean, web: Boolean): Int? {
        val action = options and EditorInfo.IME_MASK_ACTION
        // An app that asks for no action on Return wants a line break, whatever its button says.
        if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 && multiline) return null
        // A web form is submitted by the key itself. Its Next action only moves the focus.
        if (web) return null
        return action.takeIf { it in EditorInfo.IME_ACTION_GO..EditorInfo.IME_ACTION_PREVIOUS }
    }

    /** Whether the last copy or cut had something to take. */
    @Volatile var copied = false
        private set

    // The reason only, never what was typed.
    private fun no(why: String): Reply { android.util.Log.i("Joyride", "Not typed: $why"); return Reply.FAILED }
    private fun AccessibilityNodeInfo.web() = extras?.containsKey("AccessibilityNodeInfo.chromeRole") == true ||
        className == "android.webkit.WebView"
    private fun EditorInfo.web() = when (inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
        0xa1, 0xd1 -> true // web text, web e-mail address
        else -> false
    }
    private fun AccessibilityNodeInfo.words() = if (isShowingHintText) "" else text?.toString().orEmpty()

    private fun usable(node: AccessibilityNodeInfo, target: SkydiveWindows.Target) =
        node.refresh() && node.windowId == target.id && node.isEnabled && node.isFocused &&
            node.isEditable && !node.isPassword && !sensitive(node.inputType)

    /** What a field holds and what is selected in it. */
    private class Words(val text: String, val start: Int, val end: Int, val whole: Boolean) {
        val all get() = whole && start == 0 && end >= text.length
    }

    // The keyboard's view of a field is current. A browser's tree can trail it by a quarter of a second.
    private fun read(node: AccessibilityNodeInfo?, connection: InputMethod.AccessibilityInputConnection?): Words? {
        connection?.getSurroundingText(LONG, LONG, 0)?.let {
            return Words(it.text.toString(), minOf(it.selectionStart, it.selectionEnd), maxOf(it.selectionStart, it.selectionEnd),
                it.offset <= 0 && it.text.length < LONG)
        }
        if (node == null || !node.refresh()) return null
        return Words(node.words(), minOf(node.textSelectionStart, node.textSelectionEnd),
            maxOf(node.textSelectionStart, node.textSelectionEnd), true)
    }

    // The keyboard connects a moment after the field takes the focus.
    private suspend fun connect(ax: SkydiveWindows, app: String): Pair<InputMethod.AccessibilityInputConnection, EditorInfo>? {
        repeat(8) {
            val ime = ax.inputMethod ?: return null
            val info = ime.currentInputEditorInfo
            if (info != null && ime.currentInputStarted && info.packageName == app && info.inputType != InputType.TYPE_NULL) {
                if (sensitive(info.inputType)) return null
                ime.currentInputConnection?.let { return it to info }
            }
            delay(40)
        }
        return null
    }

    private suspend fun until(ms: Long, check: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (!check()) {
            if (SystemClock.uptimeMillis() >= end) return false
            delay(20)
        }
        return true
    }

    suspend fun apply(ax: SkydiveWindows, target: SkydiveWindows.Target, params: JSONObject, text: String?,
                      keyboard: Boolean = true): Reply {
        if (text != null && (text.isEmpty() || text.length > 8192)) return no("length")
        // dispatch() just rechecked the window and binding against the picture. Some editors
        // offer only a keyboard connection. Its own view of the text can still verify an edit.
        val node = if (target.input != null) null else {
            // On a split screen each half keeps a focus of its own, and Android names either of them.
            val focus = (if (target.panes.isEmpty()) ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) else ax.focus(target.id)) ?: return no("no focus")
            if (!usable(focus, target)) return no("not editable")
            focus
        }
        // The keyboard writes where the focus is. On a split screen both halves can show the same app.
        val here = target.panes.isEmpty() || ax.windows.any { it.id == target.id && it.isFocused }
        var (connection, info) = (if (keyboard && here) connect(ax, target.app) else null) ?: (null to null)
        if (node != null && !usable(node, target)) return Reply.STALE
        // Android can lose track of a field that empties itself as it opens, as an address bar does.
        // The connection then swallows everything. The field itself still takes text.
        if (node != null && !node.web() && connection?.getSurroundingText(1, 1, 0) == null) connection = null
        if (node == null && connection == null) return no("no connection")
        // Replacing a draft needs proof that all of it is selected. An empty field has nothing to lose.
        if (params.optBoolean("require_selection") && !until(300) {
                read(node, connection)?.let { it.whole && it.text.isEmpty() || !params.optBoolean("after_delete") && it.all } == true
            }) return no("not selected")
        if (text != null) return insert(node, connection, text)
        val chord = params.getString("key")
        if (chord == "ctrl+a") return selectAll(node, connection)
        if (connection == null && node != null && chord == "enter" && !node.isMultiLine)
            return if (node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) Reply.DONE else no("ime enter")
        if (connection == null || info == null) return no("no connection")
        val key = chord.substringAfterLast('+').lowercase()
        val multiline = node?.isMultiLine == true || info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        when (key) {
            "space" -> return insert(node, connection, " ")
            "newline" -> return if (multiline) insert(node, connection, "\n") else no("one line")
            "tab" -> return tab(ax, node, connection, info)
            "enter", "return" -> enter(info.imeOptions, multiline, node?.web() == true || info.web())?.let {
                connection.performEditorAction(it)
                return Reply.DONE
            }
        }
        val code = when (key) {
            "backspace" -> KeyEvent.KEYCODE_DEL
            "delete" -> KeyEvent.KEYCODE_FORWARD_DEL
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "home" -> KeyEvent.KEYCODE_MOVE_HOME
            "end" -> KeyEvent.KEYCODE_MOVE_END
            "enter", "return" -> KeyEvent.KEYCODE_ENTER
            "c" -> KeyEvent.KEYCODE_C
            "x" -> KeyEvent.KEYCODE_X
            "v" -> KeyEvent.KEYCODE_V
            "z" -> KeyEvent.KEYCODE_Z
            else -> return no("key")
        }
        val meta = (if ("ctrl+" in chord) KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else 0) or
            (if ("shift+" in chord) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
        if (chord == "ctrl+c" || chord == "ctrl+x") {
            // Without a selection the clipboard keeps what the user put there.
            var words: Words? = null
            if (!until(200) { words = read(node, connection); words?.let { it.start != it.end } != false }) return no("nothing selected")
            copied = words.let { it != null && it.start >= 0 }
        }
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            connection.sendKeyEvent(KeyEvent(now, now, action, code, 0, meta))
        return Reply.DONE
    }

    private suspend fun insert(node: AccessibilityNodeInfo?, connection: InputMethod.AccessibilityInputConnection?,
                               text: String): Reply {
        val before = read(node, connection)
        if (connection == null) {
            // Editors without an IME can still implement ACTION_SET_TEXT. Never
            // replace unknown or truncated content when selection isn't available.
            if (node == null || before == null) return no("selection unknown")
            val empty = before.text.isEmpty() && (node.isShowingHintText || node.text != null || before.end <= 0)
            if (!empty && (before.start < 0 || before.end > before.text.length)) return no("selection unknown")
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, if (empty) text else before.text.replaceRange(before.start, before.end, text))
            })
            if (ok && !empty && before.end < before.text.length) node.select(before.start + text.length, before.start + text.length)
            return if (ok) Reply.DONE else no("set text")
        }
        connection.commitText(text, 1, null)
        // An editor that never tells its text cannot be checked.
        if (before == null) return Reply.DONE
        val took = until(450) {
            val now = read(node, connection)
            now == null || now.text != before.text || now.start != before.start || now.end != before.end
        }
        return if (took || before.text.isEmpty() && node?.web() != false) Reply.DONE else no("text unchanged")
    }

    private fun AccessibilityNodeInfo.select(from: Int, to: Int) =
        performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, to)
        })

    private suspend fun selectAll(node: AccessibilityNodeInfo?, connection: InputMethod.AccessibilityInputConnection?): Reply {
        val existing = read(node, connection)
        if (existing != null && existing.whole && existing.text.isEmpty()) return Reply.DONE
        fun selected() = read(node, connection)?.all == true
        if (connection != null) {
            connection.performContextMenuAction(android.R.id.selectAll)
            if (until(300, ::selected)) return Reply.DONE
        }
        // Asking again for the same selection is harmless.
        return if (node != null && existing != null && node.select(0, existing.text.length) && until(300, ::selected)) Reply.DONE
            else no("select all")
    }

    private suspend fun tab(ax: SkydiveWindows, node: AccessibilityNodeInfo?, connection: InputMethod.AccessibilityInputConnection, info: EditorInfo): Reply {
        // One way only. A second try after a slow first one would skip a field.
        if (node?.web() == true || info.web()) {
            // A page knows its own order. Android's focus search only sees the browser around it.
            val now = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
                connection.sendKeyEvent(KeyEvent(now, now, action, KeyEvent.KEYCODE_TAB, 0))
            return if (until(400) { ax.inputChangedAt >= now || node != null && (!node.refresh() || !node.isFocused) }) Reply.DONE
                else no("focus stayed")
        }
        navigation("tab", info.imeOptions)?.let {
            connection.performEditorAction(it)
            return if (node == null || until(700) { !node.refresh() || !node.isFocused }) Reply.DONE else no("focus stayed")
        }
        val next = node?.focusSearch(View.FOCUS_FORWARD) ?: return no("no next field")
        if (!next.isEditable || next.isPassword) return no("next is not a field")
        return if (next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) Reply.DONE else no("next focus")
    }

    private const val LONG = 8192
}
