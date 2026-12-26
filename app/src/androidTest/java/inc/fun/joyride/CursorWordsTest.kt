package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.CursorStyle
import inc.`fun`.joyride.skydive.CursorStyle.Press
import inc.`fun`.joyride.skydive.CursorStyle.Shape
import inc.`fun`.joyride.skydive.CursorWords
import org.junit.Assert.*
import org.junit.Test

class CursorWordsTest {
    private val now = CursorStyle()
    private fun read(words: String, from: CursorStyle = now, photo: Boolean = false) = CursorWords.read(words, from, photo)

    @Test fun shapesAndColorsInTwoLanguages() {
        for (words in listOf("heart #ff5a5a", "red heart", "빨간 하트", "하트 빨강", "빨간색 하트로", "하트 모양으로 빨갛게 말고 빨간색으로")) {
            val style = read(words)!!
            assertEquals(words, Shape.HEART, style.shape)
            assertEquals(words, 0xffff5a5a.toInt(), style.tint)
        }
        assertEquals(Shape.ARROW, read("화살표")!!.shape)
        assertEquals("only what was asked for", CursorStyle.SIZE, read("화살표")!!.size)
        assertEquals(0xff12ab9f.toInt(), read("#12AB9F")!!.tint)
        assertEquals(Shape.STAR, read("별을")!!.shape)
    }

    @Test fun sizesEyesAndTouches() {
        assertTrue(read("bigger")!!.size > now.size)
        assertTrue(read("더 작게")!!.size < now.size)
        assertEquals(CursorStyle.LARGE, read("bigger", now.copy(size = CursorStyle.LARGE))!!.size)
        assertFalse(read("no eyes")!!.eyes)
        assertFalse(read("눈 없이")!!.eyes)
        assertTrue(read("눈", now.copy(eyes = false))!!.eyes)
        assertEquals(Press.DOT, read("dot")!!.press)
        assertEquals(Press.NONE, read("no ring")!!.press)
        assertEquals(now, read("기본", now.copy(shape = Shape.DROP, tint = 1, size = 50, mate = 7)))
    }

    @Test fun theSecondPointerHasItsOwnColor() {
        val style = read("second green", now.copy(tint = 5))!!
        assertEquals(5, style.tint)
        assertEquals(0xff35d07f.toInt(), style.other().tint)
        assertEquals(0xffff8ac4.toInt(), read("둘째 분홍")!!.mate)
    }

    @Test fun whatNobodyUnderstandsChangesNothing() {
        assertNull(read("hippopotamus"))
        assertNull(read(""))
        assertNull("there is no photo", read("photo"))
        assertEquals(Shape.OWN, read("사진", photo = true)!!.shape)
        // It already looks like this. That is no mistake.
        assertEquals(now, read("joy white"))
    }

    @Test fun aSearchThatIsAWish() {
        assertEquals("빨간 하트", CursorWords.wish("커서 빨간 하트"))
        assertEquals("heart red", CursorWords.wish("cursor heart red"))
        assertNull(CursorWords.wish("Cursor"))
        assertNull(CursorWords.wish("지도"))
    }
}
