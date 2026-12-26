package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.UiAutomation
import org.junit.Assume.assumeFalse
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Run on an unlocked test device using stock Android System UI. */
class NavigationWindowTest {
    private fun node(press: Boolean = false, long: Boolean = false, offers: Boolean = false, list: Boolean = false, name: String = "android.view.View") =
        AccessibilityNodeInfo().apply {
            className = name
            isClickable = press
            isLongClickable = long
            if (offers) addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
            if (list) collectionInfo = AccessibilityNodeInfo.CollectionInfo(4, 1, false)
        }

    @Test fun onlyAListThatSortsItsTouchesIsAskedForAPress() {
        val list = node(list = true)
        val file = node(press = true, offers = true)
        assertSame(file, askable(listOf(node(), list, file)))
        assertSame("the name inside it", file, askable(listOf(node(), list, file, node())))
        assertNull("a button of its own", askable(listOf(list, file, node(press = true))))
        assertNull("an ordinary item with a long press", askable(listOf(list, node(press = true, long = true, offers = true))))
        assertNull("an ordinary item", askable(listOf(list, node(press = true))))
        assertNull("not in a list", askable(listOf(node(), file)))
        assertNull("a web page", askable(listOf(node(name = "android.webkit.WebView"), list, file)))
        assertNull(askable(emptyList()))
    }

    @Test fun settingsShadeAndQuickSettingsAreTargets() {
        val driver = InstrumentationRegistry.getInstrumentation()
        assumeFalse(driver.targetContext.getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked)
        val ui = driver.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        fun command(cmd: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }
        }
        fun expect(app: String) {
            var actual: String? = null
            repeat(50) {
                val window = ui.windows.firstOrNull { it.isFocused }
                val root = window?.root
                actual = root?.packageName?.toString()?.takeIf { navigationAllowed(window.type, it, root) }
                if (actual == app) return
                SystemClock.sleep(100)
            }
            assertEquals(app, actual)
        }
        try {
            command("cmd statusbar collapse")
            command("am start -W -a android.settings.SETTINGS")
            expect("com.android.settings")
            command("cmd statusbar expand-notifications")
            expect("com.android.systemui")
            command("cmd statusbar collapse")
            expect("com.android.settings")
            // Focus returns to Settings before the collapse animation finishes.
            ui.waitForIdle(600, 3000)
            command("cmd statusbar expand-settings")
            expect("com.android.systemui")
        } finally {
            command("cmd statusbar collapse")
            command("input keyevent HOME")
        }
    }
}
