package inc.`fun`.joyride.skydive

import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.net.Uri
import android.util.LruCache
import inc.`fun`.joyride.R
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** How the cursor looks. It never changes where a touch lands: the tip is always on the point. */
internal data class CursorStyle(
    val shape: Shape = Shape.JOY, val tint: Int = Color.WHITE, val size: Int = SIZE,
    val press: Press = Press.RING, val eyes: Boolean = true, private val ownTip: PointF = PointF(), private val ownAt: Long = 0,
    /** The color in the other half of a split screen. 0 for one that goes with this. */
    val mate: Int = 0
) {
    /** The tip and the eyes are parts of the picture's width. Every shape lies below and to the right of its tip. */
    enum class Shape(val label: Int, val art: Int, val tip: PointF, val left: PointF, val right: PointF, val eye: Float) {
        JOY(R.string.shape_joy, R.drawable.cursor_joy, PointF(.086f, .072f), PointF(.304f, .417f), PointF(.512f, .417f), 1f),
        ARROW(R.string.shape_arrow, R.drawable.cursor_arrow, PointF(.066f, .056f), PointF(.212f, .4f), PointF(.371f, .4f), .78f),
        HAND(R.string.shape_hand, R.drawable.cursor_hand, PointF(.342f, .037f), PointF(.483f, .683f), PointF(.658f, .683f), .8f),
        DROP(R.string.shape_drop, R.drawable.cursor_drop, PointF(.072f, .07f), PointF(.458f, .55f), PointF(.667f, .55f), 1f),
        HEART(R.string.shape_heart, R.drawable.cursor_heart, PointF(.097f, .094f), PointF(.317f, .412f), PointF(.508f, .412f), .98f),
        STAR(R.string.shape_star, R.drawable.cursor_star, PointF(.146f, .142f), PointF(.379f, .475f), PointF(.562f, .475f), .9f),
        OWN(R.string.shape_own, 0, PointF(), PointF(), PointF(), 0f)
    }
    enum class Press(val label: Int) { RING(R.string.press_ring), DOT(R.string.press_dot), NONE(R.string.press_none) }

    val tip get() = if (shape == Shape.OWN) ownTip else shape.tip
    private val dark get() = Color.luminance(tint) < .1f
    /** The color of the ring around a touch. */
    val mark get() = if (dark || shape == Shape.OWN) Color.WHITE else tint
    /** The app's own color follows the cursor. White and ink have none, so they stand on the sky of the icon. */
    val accent: Int get() {
        val hsv = FloatArray(3).also { Color.colorToHSV(tint, it) }
        return if (shape == Shape.OWN || dark || hsv[1] < .15f) SKY else tint
    }

    /** The pointer for the other half of a split screen. The same one, but told apart at a glance. */
    fun other(): CursorStyle {
        if (mate != 0) return copy(tint = mate)
        val hsv = FloatArray(3).also { Color.colorToHSV(tint, it) }
        return copy(tint = if (dark || hsv[1] < .15f) SKY else Color.HSVToColor(floatArrayOf((hsv[0] + 150) % 360, hsv[1], hsv[2])))
    }

    /** The first look again, with the photo kept for later. */
    fun plain() = CursorStyle(ownTip = ownTip, ownAt = ownAt)

    /** @param rim room on every side for a softer shadow. */
    fun picture(context: Context, px: Int, rim: Int = 0): Bitmap = synchronized(drawn) {
        val key = Triple(copy(size = 0, press = Press.RING, mate = 0), px, rim)
        drawn.get(key) ?: paint(context, px, rim).also { drawn.put(key, it) }
    }

    private fun paint(context: Context, px: Int, rim: Int): Bitmap {
        val art = if (shape == Shape.OWN) BitmapFactory.decodeFile(own(context).path) ?: return copy(shape = Shape.JOY).paint(context, px, rim)
            else dyed(context)
        // Halve first. A single large step would leave rough edges.
        val half = if (px * 2 <= art.width) Bitmap.createScaledBitmap(art, art.width / 2, art.height / 2, true) else art
        val body = Bitmap.createScaledBitmap(half, px.coerceAtLeast(1), px.coerceAtLeast(1), true)
        // A thin shadow all round, or a white cursor has no edge on a white page.
        val out = Bitmap.createBitmap(body.width + 2 * rim, body.height + 2 * rim, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        fun shade(blur: Float, down: Float, color: Int) {
            val at = IntArray(2)
            val shape = body.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) }, at)
            canvas.drawBitmap(shape, rim + at[0].toFloat(), rim + at[1] + down, Paint().apply { this.color = color })
        }
        if (rim > 0) shade(rim * .45f, rim * .2f, 0x5c101428)
        shade(px * .035f + .5f, px * .012f, 0x99101218.toInt())
        canvas.drawBitmap(body, rim.toFloat(), rim.toFloat(), null)
        return out
    }

    // The art holds the light on a white body in red and its shine in green.
    private fun dyed(context: Context): Bitmap {
        val art = BitmapFactory.decodeResource(context.resources, shape.art, BitmapFactory.Options().apply { inScaled = false })
        val n = art.width
        val cells = IntArray(n * n).also { art.getPixels(it, 0, n, 0, 0, n, n) }
        val r = Color.red(tint); val g = Color.green(tint); val b = Color.blue(tint)
        for (i in cells.indices) {
            val cell = cells[i]
            val light = cell shr 16 and 255
            val shine = cell shr 8 and 255
            fun mix(channel: Int) = (channel * light / 255).let { it + (255 - it) * shine / 255 }
            cells[i] = cell and (255 shl 24) or (mix(r) shl 16) or (mix(g) shl 8) or mix(b)
        }
        val body = Bitmap.createBitmap(cells, n, n, Bitmap.Config.ARGB_8888)
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (dark) {
            // Ink would be lost on a dark app without an edge.
            val edge = body.extractAlpha()
            pen.color = 0xffe9ebf2.toInt()
            for (i in 0 until 16) canvas.drawBitmap(edge, 4.5f * cos(i * PI / 8).toFloat(), 4.5f * sin(i * PI / 8).toFloat(), pen)
        }
        canvas.drawBitmap(body, 0f, 0f, null)
        if (eyes) for (eye in listOf(shape.left, shape.right)) {
            val w = .051f * shape.eye * n; val h = .081f * shape.eye * n
            val x = eye.x * n; val y = eye.y * n
            pen.color = if (dark) Color.WHITE else 0xff131318.toInt()
            canvas.drawOval(x - w, y - h, x + w, y + h, pen)
            if (dark) continue
            pen.color = Color.WHITE
            canvas.drawOval(x - w * .6f, y - h * .64f, x - w * .02f, y - h * .2f, pen)
        }
        return out
    }

    fun save(context: Context) = store(context).edit().putString("shape", shape.name).putInt("tint", tint).putInt("size", size)
        .putString("press", press.name).putBoolean("eyes", eyes).putFloat("tipX", ownTip.x).putFloat("tipY", ownTip.y).putLong("own", ownAt).putInt("mate", mate).apply()

    companion object {
        const val SIZE = 32
        const val SMALL = 24
        const val LARGE = 56
        const val SKY = 0xffb7ddff.toInt()
        val TINTS = longArrayOf(0xffffffff, 0xff22242e, 0xff8ccbff, 0xff4b8bff, 0xff35d07f, 0xffffd60a, 0xffff7a2e, 0xffff5a5a, 0xffff8ac4, 0xffa684ff)
            .map { it.toInt() }
        private val drawn = LruCache<Any, Bitmap>(24)
        private fun own(context: Context) = File(context.filesDir, "cursor.png")
        fun store(context: Context): SharedPreferences = context.getSharedPreferences("cursor", Context.MODE_PRIVATE)
        fun hasOwn(context: Context) = own(context).exists()

        fun of(context: Context): CursorStyle {
            val saved = store(context)
            val shape = Shape.entries.firstOrNull { it.name == saved.getString("shape", null) } ?: Shape.JOY
            return CursorStyle(if (shape == Shape.OWN && !hasOwn(context)) Shape.JOY else shape,
                saved.getInt("tint", Color.WHITE) or (255 shl 24), saved.getInt("size", SIZE).coerceIn(SMALL, LARGE),
                Press.entries.firstOrNull { it.name == saved.getString("press", null) } ?: Press.RING, saved.getBoolean("eyes", true),
                PointF(saved.getFloat("tipX", 0f), saved.getFloat("tipY", 0f)), saved.getLong("own", 0), saved.getInt("mate", 0))
        }

        /** Keep a small copy of a picture the user chose, if it is still [wanted] once read.
         * A photo is cut to a drop, so that it has a tip. */
        fun adopt(context: Context, from: Uri, wanted: () -> Boolean = { true }): CursorStyle? {
            val n = 256
            val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, from)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = 768f / maxOf(info.size.width, info.size.height)
                if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
            val cells = IntArray(photo.width * photo.height).also { photo.getPixels(it, 0, photo.width, 0, 0, photo.width, photo.height) }
            val seen = Rect(photo.width, photo.height, 0, 0)
            for (y in 0 until photo.height) for (x in 0 until photo.width) if (cells[y * photo.width + x] ushr 24 > 40) seen.union(x, y, x + 1, y + 1)
            require(!seen.isEmpty) { "nothing to see" }
            val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val tip: PointF
            if (seen.width() == photo.width && seen.height() == photo.height && cells.count { it ushr 24 < 40 } < cells.size / 50) {
                // Two lines from the tip that just touch a circle.
                val drop = Path().apply { moveTo(10f, 10f); lineTo(169.7f, 48.8f); lineTo(48.8f, 169.7f); close() }
                drop.op(Path().apply { addCircle(146f, 146f, 100f, Path.Direction.CW) }, Path.Op.UNION)
                pen.color = Color.WHITE; pen.strokeJoin = Paint.Join.ROUND; pen.strokeWidth = 16f; pen.style = Paint.Style.FILL_AND_STROKE
                canvas.drawPath(drop, pen)
                val side = minOf(photo.width, photo.height)
                pen.style = Paint.Style.FILL
                pen.shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply {
                        setTranslate(-photo.width / 2f, -photo.height / 2f)
                        // The middle of the photo belongs in the round part.
                        postScale(200f / side, 200f / side); postTranslate(146f, 146f)
                    })
                }
                canvas.drawPath(drop, pen)
                tip = PointF(.03f, .03f)
            } else {
                val scale = (n - 8f) / maxOf(seen.width(), seen.height())
                canvas.drawBitmap(photo, seen, RectF(4f, 4f, 4 + seen.width() * scale, 4 + seen.height() * scale), pen)
                // The part furthest up and to the left does the pointing.
                var best = Int.MAX_VALUE; var at = Point(seen.left, seen.top)
                for (y in seen.top until seen.bottom) for (x in seen.left until seen.right)
                    if (cells[y * photo.width + x] ushr 24 > 128 && x + y < best) { best = x + y; at = Point(x, y) }
                tip = PointF((4 + (at.x - seen.left) * scale) / n, (4 + (at.y - seen.top) * scale) / n)
            }
            return synchronized(this) {
                if (!wanted()) return null
                val file = own(context)
                val next = File(file.path + ".new")
                next.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                check(next.renameTo(file))
                of(context).copy(shape = Shape.OWN, ownTip = tip, ownAt = System.currentTimeMillis()).also { it.save(context) }
            }
        }
    }
}
