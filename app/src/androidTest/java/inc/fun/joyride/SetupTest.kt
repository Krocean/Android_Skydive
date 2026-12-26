package inc.`fun`.joyride

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.CharacterStyle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.VideoView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.art.Choice
import inc.`fun`.joyride.art.CursorView
import inc.`fun`.joyride.art.HomeView
import inc.`fun`.joyride.art.GalaxyGuideView
import inc.`fun`.joyride.art.SettingsView
import inc.`fun`.joyride.art.SetupView
import inc.`fun`.joyride.art.WelcomeView
import inc.`fun`.joyride.art.dp
import inc.`fun`.joyride.skydive.CursorStyle
import inc.`fun`.joyride.skydive.SkydiveOffer
import inc.`fun`.joyride.skydive.SkydiveWindows
import java.util.Locale
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test

class SetupTest {
    private val context = English.context
    private val setup = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private val account = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    companion object { @JvmStatic @get:org.junit.ClassRule val english = English() }

    // Simulate only the presence of an account. No browser, network, access grant or projection.
    private fun withSetup(welcomed: Boolean, signedIn: Boolean, finished: Boolean = false, body: () -> Unit) {
        assumeFalse(account.contains("session"))
        val saved = setup.all
        try {
            setup.edit().putBoolean("welcomed", welcomed).putBoolean("finished", finished).commit()
            if (signedIn) account.edit().putString("session", "test-only").commit()
            body()
        } finally {
            if (account.getString("session", null) == "test-only") account.edit().remove("session").commit()
            val editor = setup.edit()
            for (key in listOf("welcomed", "finished", "widget_offer")) {
                editor.remove(key)
                (saved[key] as? Boolean)?.let { editor.putBoolean(key, it) }
            }
            editor.commit()
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun MainActivity.controls() = window.decorView.descendants().filter { it.isShown }
    private fun MainActivity.button(name: String) = controls().filterIsInstance<Button>().single { it.text == name }
    private fun ActivityScenario<MainActivity>.awaitText(text: String) {
        val deadline = SystemClock.uptimeMillis() + 4000
        while (SystemClock.uptimeMillis() < deadline) {
            var found = false
            onActivity { a -> found = a.controls().filterIsInstance<TextView>().any { it.text.toString() == text } }
            if (found) return
            SystemClock.sleep(40)
        }
        fail("Never saw $text")
    }

    @Test fun theLastButtonEndsAtTheSameHeightOnEveryPage() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val width = context.dp(412)
            val height = context.dp(860)
            fun ViewGroup.footer(label: String): Rect {
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layout(0, 0, width, height)
                val view = descendants().filterIsInstance<TextView>().single { it.text.toString() == label }
                val lastBaseline = view.baseline + view.layout.getLineBaseline(view.lineCount - 1) -
                    view.layout.getLineBaseline(0)
                return Rect(0, lastBaseline, view.width, view.height).also { offsetDescendantRectToMyCoords(view, it) }
            }
            val welcome = WelcomeView(context, false) {}
            val signIn = SetupView(context, false, {}, {}, {}).apply { show("ChatGPT", "", "Sign in with ChatGPT") }
            val access = SetupView(context, true, {}, {}, {}).apply { show("Apps", "", "Enable app access", true) }
            val home = HomeView(context, {}, {}, {}, {}).apply { show(false, false, "") }
            val next = welcome.footer("Next")
            assertEquals(height - context.dp(16), next.bottom)
            assertEquals(next, signIn.footer("Sign in with ChatGPT"))
            assertEquals(next.bottom, access.footer("Skip for now").bottom)
            assertEquals(next.bottom, home.footer("Start").bottom)
        }
    }

    @Test fun galaxyGuideKeepsSettingsAndRetryActionsDistinct() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (profile in AccessGuide.entries.filter { it != AccessGuide.ANDROID }) {
                val config = Configuration(context.resources.configuration).apply { setLocale(Locale.KOREA) }
                val korean = context.createConfigurationContext(config)
                val taps = mutableListOf<String>()
                val view = SetupView(korean, true, {}, { taps.add("access") }, { taps.add("skip") })
                fun press(label: String) {
                    val button = view.descendants().filterIsInstance<Button>().single { it.text == label }
                    assertEquals(View.VISIBLE, button.visibility)
                    assertTrue(button.performClick())
                }
                fun help(retry: Boolean) = view.showAccessHelp(retry, { taps.add("info") }, { taps.add("guide") }, profile)
                view.show("제목", "", "앱 조작 허용", canSkip = true)
                assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
                press(korean.getString(R.string.skip))
                press("앱 조작 허용")
                help(false)
                val animation = view.descendants().filterIsInstance<GalaxyGuideView>().single()
                help(false)
                assertSame(animation, view.descendants().filterIsInstance<GalaxyGuideView>().single())
                assertTrue(view.descendants().none { it is VideoView })
                press(korean.getString(R.string.open_accessibility))
                press(korean.getString(R.string.open_app_info))
                help(true)
                assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
                assertTrue(view.descendants().filterIsInstance<TextView>().any { korean.getString(R.string.galaxy_installed_apps) in it.text })
                press(korean.getString(R.string.open_accessibility))
                press(korean.getString(R.string.still_blocked))
                help(false)
                press(korean.getString(R.string.open_app_info))
                assertEquals(1, view.descendants().count { it is GalaxyGuideView })
                assertEquals(listOf("skip", "access", "access", "info", "access", "guide", "info"), taps)
            }
        }
    }

    @Test fun stockGuideStillUsesVideoOnlyForRestrictedSettings() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = SetupView(context, true, {}, {}, {})
            assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
            view.showAccessHelp(false, {}, {})
            assertEquals(1, view.descendants().count { it is VideoView })
            view.showAccessHelp(true, {}, {})
            assertTrue(view.descendants().none { it is VideoView })
        }
    }

    @Test fun settingsCreditLinksOnlyFunIncToItsProfile() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var opened: Intent? = null
            val host = object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) { opened = intent }
            }
            val credit = SettingsView(host, {}, emptyList(), "").descendants().filterIsInstance<TextView>()
                .single { it.text.toString() == "Based on Joyride by fun.inc\nNot affiliated with OpenAI" }
            val text = credit.text as Spanned
            val link = credit.urls.single()
            assertEquals("fun.inc", text.toString().substring(text.getSpanStart(link), text.getSpanEnd(link)))
            assertTrue(credit.movementMethod is LinkMovementMethod)
            link.onClick(credit)
            assertEquals(Intent.ACTION_VIEW, opened?.action)
            assertEquals("https://x.com/fundotinc", opened?.dataString)
        }
    }

    @Test fun openingThePackageSurvivesRecreationAndRequiresSignIn() = withSetup(false, false) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val pouch = a.controls().single { it.contentDescription == "Open the foil pouch to meet Joy" }
                assertTrue(pouch.performClick())
            }
            scenario.recreate()
            scenario.awaitText("Hi, I'm Joy.")
            val sentence = "You can ask me to do anything on your phone and I can do it really, really fast."
            scenario.awaitText(sentence)
            scenario.onActivity { a ->
                val text = a.controls().filterIsInstance<TextView>().single { it.text.toString() == sentence }.text as Spanned
                val glow = text.getSpans(0, text.length, CharacterStyle::class.java).single()
                assertEquals(sentence.indexOf("really"), text.getSpanStart(glow))
                assertEquals(sentence.length, text.getSpanEnd(glow))
                a.button("Next").performClick()
                // The sign-in page enters immediately instead of waiting for another GL animation.
                assertTrue(a.button("Sign in with ChatGPT").isShown)
            }
            scenario.awaitText("I'm powered by ChatGPT")
            scenario.awaitText("While in use, Autofriend shares microphone and screen input with ChatGPT.")
            scenario.awaitText("Sign in with ChatGPT")
            scenario.onActivity { a ->
                val signIn = a.controls().filterIsInstance<SetupView>().single()
                assertEquals(1, signIn.descendants().filterIsInstance<Button>().count { it.isShown })
                a.controls().single { it.contentDescription == "Back" }.performClick()
                assertTrue(a.button("Next").isShown)
            }
        }
    }

    @Test fun deniedSessionReplacesStartOnHomeAcrossRotation() = withSetup(true, true, true) {
        // Session startup has already sent the activity to the background.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { MainActivity.skydiveDenied() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun checkHome() = scenario.onActivity { activity ->
                val home = activity.window.decorView.descendants().filterIsInstance<HomeView>().single()
                val texts = home.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertTrue(context.getString(R.string.skydive_access_title) in texts)
                val eligibility = home.descendants().filterIsInstance<TextView>().single {
                    it.text.toString() == context.getString(R.string.skydive_access_detail)
                }
                assertTrue(eligibility.isShown)
                assertTrue(eligibility.movementMethod is LinkMovementMethod)
                assertEquals("https://openai.com/index/meet-skydive/", eligibility.urls.single().url)
                assertTrue(context.getString(R.string.switch_account) in texts)
                assertFalse("Back to home" in texts)
                assertTrue(home.descendants().none { it is Button && it.text == "Start" && it.parent is View &&
                    (it.parent as View).visibility == View.VISIBLE })
            }
            checkHome()
            scenario.recreate()
            checkHome()
            assertEquals("test-only", account.getString("session", null))
        }
    }

    @Test fun skipPersistsAndStartCanRecoverAccess() = withSetup(true, true) {
        assumeFalse(SkydiveWindows.instance != null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.awaitText("I can use any app you ask me to")
            scenario.awaitText(context.getString(R.string.enable_controls, context.getString(R.string.controls_name)))
            scenario.onActivity { a ->
                assertTrue(a.controls().none { it is GalaxyGuideView || it is VideoView })
                assertTrue(a.button("Enable app access").isEnabled)
                a.button("Skip for now").performClick()
            }
            scenario.awaitText("Start")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                assertTrue(setup.getBoolean("finished", false))
                assertEquals(1, a.controls().filterIsInstance<Button>().count())
                assertTrue(a.controls().none { it is EditText })
                val start = a.button("Start")
                assertEquals("Start Autofriend with voice", start.contentDescription)
                start.performClick()
                assertTrue(a.button("Enable app access").isEnabled)
                a.button("Skip for now").performClick()
                assertTrue(a.button("Start").isEnabled)
            }
        }
    }

    @Test fun settingsAndTheCursorPageAreOneTapFromHomeAndLeadBack() = withSetup(true, true, true) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                a.controls().single { it.contentDescription == "Settings" }.performClick()
                val rows = a.controls().filter { it.isClickable && it is ViewGroup }.map { it.contentDescription.toString().substringBefore('\n') }.toList()
                assertEquals(listOf("Start with the side key", "Add Widget to Home", "Add to Quick Settings", "Stop from a notification", "Change the cursor",
                    "Switch account or workspace", "Sign out", "Replay setup", "Join our Discord"), rows)
                a.controls().single { it.contentDescription == "Back" }.performClick()
                a.controls().single { it.contentDescription == "Change the cursor" }.performClick()
                assertEquals(1, a.controls().count { it is CursorView })
            }
            scenario.recreate()
            scenario.onActivity { a ->
                assertEquals(1, a.controls().count { it is CursorView })
                a.controls().single { it.contentDescription == "Back" }.performClick()
                assertTrue(a.button("Start").isShown)
            }
        }
    }

    @Test fun theCursorKeepsWhatTheUserChose() {
        val store = CursorStyle.store(context)
        val saved = CursorStyle.of(context)
        try {
            store.edit().clear().commit()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                var told = 0
                val page = CursorView(context, {}, { told++ }) {}
                fun press(name: String) = assertTrue(page.descendants().single { it.contentDescription == name && it.isClickable }.performClick())
                press("Star"); press("Orange"); press("When it taps: Dot")
                assertEquals(3, told)
                val style = CursorStyle.of(context)
                assertEquals(CursorStyle.Shape.STAR, style.shape)
                assertEquals(0xffff7a2e.toInt(), style.tint)
                assertEquals(CursorStyle.Press.DOT, style.press)
                // The app takes the color of the cursor, and white leaves it the color of the icon.
                assertEquals(style.tint, style.accent)
                press("White")
                assertEquals(CursorStyle.SKY, CursorStyle.of(context).accent)
                for (shape in CursorStyle.Shape.entries.filter { it != CursorStyle.Shape.OWN }) for (tint in CursorStyle.TINTS) {
                    val picture = CursorStyle(shape, tint).picture(context, 96)
                    // There is something of it right below and beside the tip, and nothing much above.
                    assertTrue("$shape", picture.getPixel((shape.tip.x * 96 + 4).toInt(), (shape.tip.y * 96 + 6).toInt()) ushr 24 > 100)
                    assertTrue("$shape", picture.getPixel(94, 1) ushr 24 < 20)
                }
            }
        } finally { saved.save(context) }
    }

    @Test fun aPhotoStaysReadyAfterAnotherShapeIsChosen() {
        val saved = CursorStyle.of(context)
        val photo = java.io.File(context.cacheDir, "photo.png")
        val kept = java.io.File(context.filesDir, "cursor.png")
        org.junit.Assume.assumeFalse("A real photo is in use", kept.exists())
        try {
            val picture = android.graphics.Bitmap.createBitmap(300, 900, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
            photo.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            assertNull(CursorStyle.adopt(context, android.net.Uri.fromFile(photo)) { false })
            assertFalse(kept.exists())
            val own = requireNotNull(CursorStyle.adopt(context, android.net.Uri.fromFile(photo)))
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                var asked = 0
                val page = CursorView(context, {}, {}) { asked++ }
                fun press(name: String) = assertTrue(page.descendants().single { it.contentDescription == name && it.isClickable }.performClick())
                press("Star"); press("My photo")
                assertEquals(own, CursorStyle.of(context))
                assertTrue(page.descendants().filterIsInstance<Button>().single { it.text == context.getString(R.string.cursor_reset) }.performClick())
                assertEquals(CursorStyle.Shape.JOY, CursorStyle.of(context).shape)
                press("My photo")
                assertEquals(CursorStyle.Shape.OWN to own.tip, CursorStyle.of(context).let { it.shape to it.tip })
                assertEquals(0, asked)
                press("Change photo")
                assertEquals(1, asked)
            }
        } finally { photo.delete(); kept.delete(); saved.save(context) }
    }

    @Test fun thinkingDepthIsChosenOnHomeWithOneTap() {
        val saved = SkydiveOffer.depth(context)
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val choice = HomeView(context, {}, {}, {}, {}).descendants().filterIsInstance<Choice>().single()
                assertTrue(choice.descendants().single { it.contentDescription == "Thinking: Quick" }.performClick())
                assertEquals(SkydiveOffer.Depth.QUICK, SkydiveOffer.depth(context))
            }
        } finally { SkydiveOffer.choose(context, saved) }
    }

    @Test fun widgetOfferAppearsAtMostOnceAndSkipsExistingWidgets() = withSetup(true, true, true) {
        setup.edit().remove("widget_offer").commit()
        val manager = AppWidgetManager.getInstance(context)
        val provider = android.content.ComponentName(context, StartWidget::class.java)
        assertFalse(StartWidget.takeOffer(context, setup))
        StartWidget.sessionCompleted(context)
        assertEquals(manager.isRequestPinAppWidgetSupported && manager.getAppWidgetIds(provider).isEmpty(),
            StartWidget.takeOffer(context, setup))
        StartWidget.sessionCompleted(context)
        assertFalse(StartWidget.takeOffer(context, setup))
    }

    /** The model must not press the app's own tile or notification. They are known by this name. */
    @Test fun theTileAndTheNotificationCarryTheNameTheyAreKnownBy() {
        for (tag in listOf("en", "ko")) {
            val words = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
            val name = words.getString(R.string.brand)
            for (id in listOf(R.string.app_name, R.string.session_active)) assertTrue("$tag: ${words.getString(id)}", name in words.getString(id))
        }
    }

    @Test fun theAssistantKeyOpensTheAppAndAsksForNothingElse() {
        val query = Intent(Intent.ACTION_ASSIST).setPackage(context.packageName)
        val key = context.packageManager.queryIntentActivities(query, 0).single().activityInfo
        assertEquals("${context.packageName}.AssistStart", key.name)
        assertTrue(key.exported)
        // The widget's own entrance stays closed to other apps.
        val widget = context.packageManager.getActivityInfo(
            android.content.ComponentName(context, "${context.packageName}.WidgetStart"), 0)
        assertFalse(widget.exported)
    }

    @Test fun quickSettingsTileIsDiscoverableAndSystemProtected() {
        val query = Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName)
        val service = context.packageManager.queryIntentServices(query, PackageManager.GET_META_DATA).single().serviceInfo
        assertTrue(service.metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE))
        assertEquals(StartTile::class.java.name, service.name)
        assertTrue(service.exported)
        assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, service.permission)
        val start = StartWidget.startIntent(context)
        assertTrue(start.isActivity)
        assertTrue(start.isImmutable)
    }

    @Test fun liveWidgetIsInvisibleAndInertUntilJoyReturns() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val idle = StartWidget.views(context, live = false)
            val live = StartWidget.views(context, live = true)
            val widget = idle.apply(context, FrameLayout(context))
            fun checkIdle() {
                assertEquals(View.VISIBLE, widget.visibility)
                assertEquals("Start Autofriend", widget.contentDescription)
                assertTrue(widget.hasOnClickListeners())
            }
            checkIdle()
            live.reapply(context, widget)
            assertEquals(View.INVISIBLE, widget.visibility)
            assertNull(widget.contentDescription)
            assertFalse(widget.hasOnClickListeners())
            assertFalse(widget.performClick())
            idle.reapply(context, widget)
            checkIdle()
        }
    }

    @Test fun widgetRequestsOneCellAndUsesTheSameAccessGate() = withSetup(true, true, true) {
        assumeFalse(SkydiveWindows.instance != null)
        val provider = AppWidgetManager.getInstance(context).installedProviders
            .single { it.provider.packageName == context.packageName }
        assertEquals(context.getString(R.string.app_name), context.applicationInfo.loadLabel(context.packageManager).toString())
        // The launcher reads these in the phone's own language.
        fun told(text: Int) = context.packageManager.getText(context.packageName, text, null).toString()
        assertEquals(told(R.string.widget_name), provider.loadLabel(context.packageManager))
        assertEquals(told(R.string.widget_description), provider.loadDescription(context).toString())
        assertEquals(1, provider.targetCellWidth)
        assertEquals(1, provider.targetCellHeight)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val widget = StartWidget.views(a, live = true).apply(a, FrameLayout(a))
                assertFalse(widget.performClick())
                StartWidget.views(a).reapply(a, widget)
                assertTrue(widget.performClick())
            }
            scenario.awaitText("Enable app access")
            scenario.onActivity { it.button("Skip for now").performClick() }
            scenario.recreate()
            scenario.onActivity { assertTrue(it.button("Start").isEnabled) }
        }
    }
}
