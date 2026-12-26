package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.skydive.CursorStyle.Press
import inc.`fun`.joyride.skydive.CursorStyle.Shape

/** Reads what the user wants the cursor to look like, in the words the model passes on. */
internal object CursorWords {
    private val shapes = table("joy,조이,얼굴=JOY arrow,화살표,화살=ARROW hand,finger,손,손가락,손모양=HAND drop,droplet,teardrop,water,물방울,방울=DROP " +
        "heart,하트,심장=HEART star,별,별모양=STAR photo,picture,사진=OWN") { Shape.valueOf(it) }
    private val colors = table("white,하양,하얀,하얀색,흰,흰색,화이트=ffffff black,ink,검정,검정색,검은,검은색,까만,까만색,블랙=22242e " +
        "sky,skyblue,lightblue,하늘,하늘색=8ccbff blue,파랑,파란,파란색,파랑색,블루=4b8bff navy,남색,네이비=2b3a8c green,초록,초록색,녹색,그린=35d07f " +
        "lime,연두,연두색,라임=a6e22e mint,민트,민트색=6fe3c1 teal,turquoise,cyan,청록,청록색=22b8c7 yellow,노랑,노란,노란색,노랑색,옐로=ffd60a " +
        "gold,금색,골드=e6b325 orange,주황,주황색,오렌지,오렌지색=ff7a2e red,빨강,빨간,빨간색,빨강색,레드=ff5a5a " +
        "pink,분홍,분홍색,핑크,핑크색=ff8ac4 magenta,자홍,자홍색=ff4fd8 purple,violet,보라,보라색,퍼플=a684ff lavender,연보라,연보라색=cbb8ff " +
        "brown,갈색,브라운=a5714b beige,베이지,베이지색=ead9b8 gray,grey,silver,회색,은색,그레이=a9adb8") { it.toInt(16) or (255 shl 24) }
    private val second = setOf("second", "other", "two", "둘째", "두번째", "다른", "나머지")
    private val off = setOf("no", "without", "hide", "없이", "없애", "없애고", "빼고", "빼", "off")

    private fun <T> table(text: String, value: (String) -> T) = text.split(' ').flatMap { group ->
        val (names, meaning) = group.split('=')
        names.split(',').map { it to value(meaning) }
    }.toMap()

    /** @return the new look, or null when these words name none, or one there is no picture for. */
    fun read(text: String, now: CursorStyle, photo: Boolean): CursorStyle? {
        val words = Regex("#[0-9a-f]{6}\\b|[\\p{L}]+|[0-9]+%?").findAll(text.lowercase()).map { it.value }.toList()
        var next = now
        var known = false
        var mate = false
        words.forEachIndexed { i, raw ->
            // Korean hangs its particles on the word: 하트로, 빨간색으로, 별을.
            val word = if (raw in shapes || raw in colors) raw else listOf("모양으로", "으로", "로", "모양", "을", "를", "은", "는")
                .firstNotNullOfOrNull { end -> raw.removeSuffix(end).takeIf { it != raw && (it in shapes || it in colors) } } ?: raw
            val around = listOfNotNull(words.getOrNull(i - 1), words.getOrNull(i + 1))
            val color = if (word.startsWith("#")) word.drop(1).toInt(16) or (255 shl 24) else colors[word]
            val shape = shapes[word]
            when {
                word in second -> { mate = true; return@forEachIndexed }
                color != null -> next = if (mate) next.copy(mate = color) else next.copy(tint = color)
                shape == Shape.OWN && !photo -> return null
                shape != null -> next = next.copy(shape = shape)
                word == "default" || word == "reset" || word == "기본" || word == "원래대로" || word == "처음처럼" -> next = next.plain()
                word == "bigger" || word == "larger" -> next = next.sized(next.size * 4 / 3)
                word == "smaller" -> next = next.sized(next.size * 3 / 4)
                word == "크게" || word == "작게" -> next = next.sized(if ("더" in around || "좀" in around || "조금" in around)
                    next.size * (if (word == "크게") 4 else 3) / (if (word == "크게") 3 else 4) else if (word == "크게") 44 else CursorStyle.SMALL)
                word == "large" || word == "big" || word == "큰" -> next = next.sized(44)
                word == "small" || word == "작은" -> next = next.sized(CursorStyle.SMALL)
                word == "medium" || word == "normal" || word == "보통" -> next = next.sized(CursorStyle.SIZE)
                word.endsWith("%") -> next = next.sized(CursorStyle.SIZE * (word.dropLast(1).toIntOrNull() ?: return@forEachIndexed).coerceIn(1, 1000) / 100)
                word == "eyes" || word == "eye" || word == "눈" -> next = next.copy(eyes = around.none { it in off })
                word == "ring" || word == "고리" -> next = next.copy(press = if (around.any { it in off }) Press.NONE else Press.RING)
                word == "dot" || word == "점" -> next = next.copy(press = if (around.any { it in off }) Press.NONE else Press.DOT)
                else -> return@forEachIndexed
            }
            // Asking for what is there already is no mistake.
            known = true
        }
        return next.takeIf { known }
    }

    private fun CursorStyle.sized(px: Int) = copy(size = px.coerceIn(CursorStyle.SMALL, CursorStyle.LARGE))

    /** A search that is really a wish for the cursor, such as "커서 빨간 하트". */
    fun wish(query: String): String? = Regex("^\\s*(?:my |내 )?(?:mouse cursor|cursor|pointer|마우스 커서|마우스|커서|포인터)(?:를|을|는|은)?[\\s:]+(.+)", RegexOption.IGNORE_CASE)
        .find(query)?.groupValues?.get(1)
}
