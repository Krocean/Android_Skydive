package inc.`fun`.joyride.skydive

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** What happened in the last calls, to find out later why something did not work: times, counts and where windows were.
 * No words, no pictures and no names of apps. It stays on the phone, and only its owner can read it, over a cable. */
internal object CallRecord {
    private const val LINES = 600
    private const val BYTES = 96 * 1024
    private val lines = ArrayDeque<String>()
    private var began = 0L

    @Synchronized fun begin(context: Context) {
        val name = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val screen = context.resources.displayMetrics
        lines.clear()
        began = SystemClock.uptimeMillis()
        lines += "== ${LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)} version $name, Android ${Build.VERSION.SDK_INT}, ${Build.MODEL}, ${screen.widthPixels}x${screen.heightPixels} at ${screen.densityDpi}"
    }

    /** Goes to Android's own log too. */
    fun add(line: String) {
        Log.i("Joyride", line)
        synchronized(this) {
            if (began == 0L) return
            // The beginning tells the most.
            if (lines.size == LINES) lines.removeAt(LINES / 3)
            lines += "${SystemClock.uptimeMillis() - began} $line"
        }
    }

    fun end(context: Context) {
        val text = synchronized(this) {
            if (began == 0L) return
            began = 0
            lines.joinToString("\n", postfix = "\n")
        }
        Thread({ runCatching {
            val file = File(context.getExternalFilesDir(null) ?: return@Thread, "calls.txt")
            val all = (if (file.exists()) file.readText() else "") + text
            // Whole calls only.
            file.writeText(if (all.length <= BYTES) all else all.takeLast(BYTES).let { it.substring(it.indexOf("\n== ").coerceAtLeast(0)).trimStart() })
        } }, "call record").start()
    }
}
