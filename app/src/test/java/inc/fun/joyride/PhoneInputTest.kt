package inc.`fun`.joyride.skydive

import android.view.inputmethod.EditorInfo.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

class PhoneInputTest {
    private fun moved(strokes: List<Pair<Float, Float>>, slop: Float) =
        strokes.sumOf { (a, b) -> ((abs(b - a) - slop) * if (b > a) 1 else -1).toDouble() }

    @Test fun aWheelTurnMovesTheContentByItsOwnDistance() {
        for (distance in listOf(-100f, -300f, 700f, -1500f, 24f)) {
            val strokes = WheelPath.strokes(1200f, distance, 150f, 2200f, 24f)
            assertEquals(distance.toDouble(), moved(strokes, 24f), .5)
            for ((from, to) in strokes) assertTrue(from in 150f..2200f && to in 150f..2200f)
        }
    }

    @Test fun aFingerStartsWhereThePointerIsIfThereIsRoom() {
        assertEquals(1200f, WheelPath.strokes(1200f, -300f, 150f, 2200f, 24f).single().first, 0f)
        // Near the top edge it has to begin lower down.
        assertEquals(474f, WheelPath.strokes(200f, -300f, 150f, 2200f, 24f).single().first, 0f)
    }

    @Test fun aLongTurnTakesSeveralStrokesAndANarrowPlaceNone() {
        assertTrue(WheelPath.strokes(500f, -2500f, 300f, 1500f, 24f).size in 3..4)
        assertTrue(WheelPath.strokes(500f, -300f, 480f, 520f, 24f).isEmpty())
        assertTrue(WheelPath.strokes(500f, 0f, 0f, 2000f, 24f).isEmpty())
    }

    @Test fun returnMeansWhatTheFieldAsksFor() {
        assertEquals(IME_ACTION_SEARCH, SkydiveEditor.enter(IME_ACTION_SEARCH, false, false))
        assertEquals(IME_ACTION_SEND, SkydiveEditor.enter(IME_ACTION_SEND, false, false))
        assertNull("a message box breaks the line", SkydiveEditor.enter(IME_ACTION_SEND or IME_FLAG_NO_ENTER_ACTION, true, false))
        assertNull("a web page handles the key", SkydiveEditor.enter(IME_ACTION_GO, false, true))
        assertNull(SkydiveEditor.enter(IME_ACTION_NONE, false, false))
    }

    private fun app(label: String, english: String = label) = AppNames.App(label, english, null)
    private val apps = listOf(app("설정", "Settings"), app("크롬", "Chrome"), app("카카오톡", "KakaoTalk"), app("카카오맵", "KakaoMap"),
        app("삼성 노트", "Samsung Notes"), app("유튜브", "YouTube"), app("유튜브 뮤직", "YouTube Music"), app("시계", "Clock"))
    private fun first(query: String) = AppNames.find(apps, query).firstOrNull()?.english

    @Test fun findsAnAppByEitherNameAndByInitials() {
        assertEquals("Settings", first("설정"))
        assertEquals("Settings", first("settings"))
        assertEquals("YouTube", first("You Tube"))
        assertEquals("YouTube Music", first("유튜브 뮤직"))
        assertEquals("Samsung Notes", first("notes"))
        assertEquals("KakaoTalk", first("ㅋㅋㅇㅌ"))
        assertEquals("Chrome", first("크롬 앱"))
        assertNull(first("없는 앱"))
        assertNull(first("  "))
    }

    @Test fun onlyRealAddressesOpenAsOne() {
        assertEquals("https://example.com", AppNames.address("example.com"))
        assertEquals("https://example.com/a?b=1", AppNames.address("example.com/a?b=1"))
        assertEquals("http://example.com", AppNames.address("http://example.com"))
        for (words in listOf("v1.2", "삼성 노트.", "3.14", "hello world.com", "javascript:alert(1).com")) assertNull(words, AppNames.address(words))
    }

    @Test fun theModelIsToldTheRealPictureSizeAndTheUsersLanguage() {
        val text = SkydiveOffer.guidance(960, 2080, Locale.KOREAN)
        assertTrue(text.startsWith("Screen: 960x2080. Coordinates are pixels in the image."))
        assertTrue("Write every label to the user in Korean" in text)
        assertTrue(text.toByteArray().size < 32_768)
        assertFalse('$' in text)
    }
}
