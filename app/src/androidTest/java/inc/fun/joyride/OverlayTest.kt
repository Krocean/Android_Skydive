package inc.`fun`.joyride.skydive

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.MainActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class OverlayTest {
    companion object { @JvmStatic @get:org.junit.ClassRule val english = inc.`fun`.joyride.English() }

    @Test fun onlyTheCursorShowsWhileConnectingAndItStepsAsideOnceReady() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val driver = InstrumentationRegistry.getInstrumentation()
            val laid = CountDownLatch(1)
            lateinit var pointer: SkydivePointer
            scenario.onActivity { activity ->
                pointer = SkydivePointer(activity)
                pointer.connecting()
                pointer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laid.countDown() }
                activity.addContentView(pointer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            assertTrue(laid.await(3, TimeUnit.SECONDS))
            val angles = mutableSetOf<Float>()
            // Joy keeps animating, so don't wait for ActivityScenario's idle check.
            repeat(8) {
                driver.runOnMainSync {
                    val cursor = pointer.getChildAt(1)
                    assertEquals("No words beside the cursor", 2, pointer.childCount)
                    assertEquals(1f, cursor.alpha, 0f)
                    assertEquals(pointer.width * .38f, cursor.x + cursor.width / 2f, 1f)
                    angles.add(cursor.rotation)
                }
                Thread.sleep(145)
            }
            if (ValueAnimator.areAnimatorsEnabled()) assertTrue(angles.size > 1)
            driver.runOnMainSync {
                pointer.targetChanged(true)
                pointer.ready()
                assertEquals("A still screen stays still", 0f, pointer.getChildAt(1).rotation, 0f)
                assertEquals(1f, pointer.getChildAt(1).alpha, 0f)
            }
            Thread.sleep(2_000)
            driver.runOnMainSync {
                assertEquals(0f, pointer.getChildAt(1).alpha, 0f)
                pointer.point(100f, 200f, press = true)
                assertEquals(1f, pointer.getChildAt(1).alpha, 0f)
                pointer.targetChanged(false)
                assertEquals(0f, pointer.getChildAt(1).alpha, 0f)
            }
        }
    }

    @Test fun wordsAreSmallOnGlassAndTheirPaddingGrowsWithThem() {
        val text = Paint().apply { typeface = SkydiveBubble.typeface }
        for ((size, side) in listOf(11 to 10, 13 to 10, 26 to 20)) {
            text.textSize = size.toFloat()
            val bubble = SkydiveBubble(1f, text)
            assertEquals(side, bubble.side)
            val height = text.getFontMetricsInt(null) + bubble.top + bubble.bottom
            assertEquals(size * 18 / 13f + 1.2f * side, height.toFloat(), 1.5f)
            bubble.fit(1, height)
            assertEquals(height / 2f, bubble.cornerRadius, .01f)
            bubble.fit(2, height + 36)
            assertTrue(bubble.cornerRadius < (height + 36) / 2f)
            // The app shows through, and white words can still be read over a white page.
            val alpha = Color.alpha(bubble.paint.color) / 255f
            assertTrue(alpha in .55f..  .8f)
            val behind = Color.luminance(Color.rgb((255 - 239 * alpha).toInt(), (255 - 239 * alpha).toInt(), (255 - 239 * alpha).toInt()))
            assertTrue(1.05f / (behind + .05f) > 4.5f)
        }
    }

    @Test fun cursorPivotsOnTheTouchAndFlipsAtScreenEdges() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val size = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
                for (x in listOf(10f, 790f)) for (y in listOf(10f, 790f)) {
                    val pointer = SkydivePointer(activity)
                    val cursor = pointer.getChildAt(1)
                    // A first move can arrive before WindowManager has laid out the overlay.
                    pointer.targetChanged(true)
                    pointer.point(x, y)
                    pointer.measure(size, size)
                    pointer.layout(0, 0, 800, 800)
                    assertEquals(x, cursor.x + cursor.pivotX, .001f)
                    assertEquals(y, cursor.y + cursor.pivotY, .001f)
                    assertEquals(x > 400, cursor.scaleX < 0)
                    assertEquals(y > 400, cursor.scaleY < 0)
                    assertEquals(1f, cursor.alpha, 0f)
                    pointer.targetChanged(false)
                    assertEquals(0f, cursor.alpha, 0f)
                }
            }
        }
    }

    @Test fun cursorGlidesThroughAnImmediateTapAndOnlyShowsOnEligibleWindows() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val laidOut = CountDownLatch(1)
            val arrived = CountDownLatch(1)
            lateinit var pointer: SkydivePointer
            scenario.onActivity { activity ->
                pointer = SkydivePointer(activity)
                assertEquals(0f, pointer.getChildAt(1).alpha, 0f)
                pointer.targetChanged(true)
                pointer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laidOut.countDown() }
                activity.addContentView(pointer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            assertTrue(laidOut.await(3, TimeUnit.SECONDS))
            val x = 80f
            val y = 210f
            scenario.onActivity {
                val cursor = pointer.getChildAt(1)
                assertEquals(1f, cursor.alpha, 0f)
                pointer.point(x, y)
                pointer.point(x, y, press = true)
                if (ValueAnimator.areAnimatorsEnabled()) assertTrue(cursor.x + cursor.pivotX > x)
                cursor.postOnAnimation(object : Runnable {
                    override fun run() {
                        if (abs(cursor.x + cursor.pivotX - x) < .001f &&
                            abs(cursor.y + cursor.pivotY - y) < .001f) arrived.countDown()
                        else if (cursor.isAttachedToWindow) cursor.postOnAnimation(this)
                    }
                })
            }
            assertTrue(arrived.await(3, TimeUnit.SECONDS))
            scenario.onActivity {
                val cursor = pointer.getChildAt(1)
                pointer.targetChanged(true)
                assertEquals(1f, cursor.alpha, 0f)
                pointer.targetChanged(false)
                pointer.point(25f, 30f)
                assertEquals(0f, cursor.alpha, 0f)
                pointer.targetChanged(true)
                assertEquals(1f, cursor.alpha, 0f)
                assertEquals(x, cursor.x + cursor.pivotX, .001f)
                assertEquals(y, cursor.y + cursor.pivotY, .001f)
            }
        }
    }

    @Test fun penAndCaptionShareDesktopColorsAndPreserveHex() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                var now = 1_000L
                val ink = SkydiveInk(activity, { now })
                ink.layout(0, 0, 540, 960)
                val bitmap = Bitmap.createBitmap(540, 960, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val pixels = IntArray(bitmap.width * bitmap.height)
                for ((name, hex) in listOf("OrAnGe" to "#FF8D28", "PINK" to "#FF2D55",
                        "primaryFill" to "#E6E6E6", "#FFA500" to "#FFA500")) {
                    val expected = Color.parseColor(hex)
                    val mark = JSONObject("""{"xy":[200,480],"size":32}""").put("color", name)
                    assertTrue(ink.add(mark, bitmap.width, bitmap.height))
                    ink.draw(canvas)
                    assertEquals(name, expected, bitmap.getPixel(200, 480))
                    ink.clear()
                    bitmap.eraseColor(Color.TRANSPARENT)

                    assertTrue(ink.add(mark.put("text", "Hello"), bitmap.width, bitmap.height))
                    now += 1_000 // Words fade in.
                    ink.draw(canvas)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    assertTrue("Caption color $name", expected in pixels)
                    ink.clear()
                    bitmap.eraseColor(Color.TRANSPARENT)
                }
                bitmap.recycle()
            }
        }
    }

    @Test fun inkUsesTheEntireCapturedFrameIncludingSystemBars() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val bounds = activity.windowManager.maximumWindowMetrics.bounds
                val w = bounds.width()
                val h = bounds.height()
                val pictureHeight = (540.0 * h / w / 2).toInt() * 2
                val ink = SkydiveInk(activity)
                ink.layout(0, 0, w, h)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val points = listOf(25 to pictureHeight/4, 270 to pictureHeight/2, 514 to pictureHeight-16)
                for ((x, y) in points) {
                    assertTrue(ink.add(JSONObject("""{"xy":[$x,$y],"size":4,"color":"blue"}"""), 540, pictureHeight))
                }
                ink.draw(canvas)
                for ((x, y) in points) {
                    assertEquals(0xff0088ff.toInt(), bitmap.getPixel(x * w / 540, y * h / pictureHeight))
                }
                ink.clear()
                bitmap.recycle()
            }
        }
    }

    @Test fun aLineGrowsLikeADrawnOneAndAllMarksLeaveTogether() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                var now = 1_000L
                val tips = mutableListOf<Float>()
                val ink = SkydiveInk(activity, { now }) { x, _ -> tips += x }
                ink.layout(0, 0, 540, 1200)
                val bitmap = Bitmap.createBitmap(540, 1200, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                fun at(time: Long, x: Int, y: Int): Boolean {
                    now = time
                    bitmap.eraseColor(Color.TRANSPARENT)
                    ink.draw(canvas)
                    return Color.alpha(bitmap.getPixel(x, y)) > 0
                }
                assertTrue(ink.add(JSONObject("""{"xy":[100,600,440,600],"size":8,"color":"red"}"""), 540, 1200))
                if (ValueAnimator.areAnimatorsEnabled()) {
                    assertTrue(at(1_060, 100, 600))
                    assertFalse("The far end comes last", at(1_060, 436, 600))
                }
                assertTrue(at(1_700, 436, 600))
                assertTrue(ink.add(JSONObject("""{"xy":[120,800],"size":24,"color":"white","text":"Here"}"""), 540, 1200))
                assertTrue(at(2_000, 122, 804))
                // Everything it hides is known, so a press beside it is not taken for a change of the app.
                assertTrue(ink.boxes().any { it.contains(270f, 600f) } && ink.boxes().any { it.contains(122f, 804f) })
                assertFalse(ink.boxes().any { it.contains(270f, 700f) })
                ink.leave(soon = false)
                assertTrue("Seen for a moment after the next step", at(2_900, 436, 600))
                now = 3_300
                ink.prune()
                assertFalse(at(3_300, 436, 600) || at(3_300, 122, 804))
                assertTrue(ink.boxes().isEmpty())
                bitmap.recycle()
            }
        }
    }

    @Test fun announcementWrapsUpdatesAndClears() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val laidOut = CountDownLatch(1)
            lateinit var banner: SkydiveAnnouncement
            scenario.onActivity { activity ->
                banner = SkydiveAnnouncement(activity, 6500)
                activity.addContentView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                banner.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laidOut.countDown() }
                assertFalse(banner.show(" "))
                assertTrue(banner.show("Stopwatch ready"))
                assertTrue(banner.show("Tap Start to begin. ".repeat(25)))
            }
            assertTrue(laidOut.await(3, TimeUnit.SECONDS))
            scenario.onActivity { activity ->
                val words = banner.getChildAt(0) as TextView
                assertTrue(banner.isShown)
                assertTrue(banner.width in 1..activity.window.decorView.width)
                // An answer may take nine lines now. Five cut off longer ones.
                assertTrue(words.lineCount in 2..9)
                assertTrue(words.text.startsWith("Tap Start"))
                assertTrue((banner.background as SkydiveBubble).cornerRadius < banner.height / 2f)
                assertFalse(banner.isFocusable)
                assertFalse(banner.isClickable)
                banner.dismiss()
                assertEquals(View.INVISIBLE, banner.visibility)
                assertEquals("", words.text.toString())
            }
        }
    }
}
