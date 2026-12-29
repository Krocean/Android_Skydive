package inc.`fun`.joyride.skydive

import android.opengl.GLES20
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import org.webrtc.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sits between the screen and the encoder, on the capture thread. The display may
 * draw 120 times a second or not at all. The model gets at most 30 pictures a
 * second, always including the last one. A still screen turns sharp, then sends one a second. */
internal class SkydiveCapture(private val helper: SurfaceTextureHelper, private val sink: CapturerObserver,
    private val shots: Shots, private val scene: () -> Long, private val cover: (Int, Int, Long) -> IntArray,
    private val live: () -> Boolean, private val pending: (Long, Shot) -> Unit) : CapturerObserver by sink {
    private val handler = helper.handler
    private val drawer = GlRectDrawer()
    private val small = GlTextureFrameBuffer(GLES20.GL_RGBA)
    private var pixels = ByteBuffer.allocateDirect(0)
    private var rgba = ByteArray(0)
    private var grey = ByteArray(0)
    private var last: ByteArray? = null
    private var looked = 0L
    private var due = 0L
    private var still = 0
    private var sent = 0L
    private var blank: GlTextureFrameBuffer? = null
    private var yuv: YuvConverter? = null
    @Volatile private var closed = false
    private val again = Runnable { if (!closed) helper.forceFrame() }
    /** The display has shown something that was not looked at yet. */
    @Volatile private var unseen = false
    private val waiting = ArrayList<CancellableContinuation<Unit>>()

    init {
        // WebRTC lends one picture at a time and says nothing of the next while the encoder still has the last.
        helper.surfaceTexture.setOnFrameAvailableListener({
            unseen = true
            // A fast display draws four times as often as pictures are taken. WebRTC would fetch every one of them.
            val early = SPACING_NS - (System.nanoTime() - looked)
            if (early > 0 && waiting.isEmpty()) next(early / 1_000_000 + 1) else helper.forceFrame()
        }, handler)
        handler.post { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
    }

    /** Whether everything the display has shown up to now has been looked at. Its news come through this queue. */
    val current get() = !unseen && handler.looper.queue.isIdle

    /** Waits until that is so. */
    suspend fun catchUp() = suspendCancellableCoroutine { next ->
        handler.post {
            if (closed || !unseen) next.resume(Unit)
            else { waiting += next; helper.forceFrame() }
        }
    }
    private fun caughtUp() {
        unseen = false
        if (waiting.isEmpty()) return
        waiting.filter { it.isActive }.forEach { it.resume(Unit) }
        waiting.clear()
    }

    override fun onFrameCaptured(frame: VideoFrame) {
        val id = scene()
        if (closed) return
        val now = System.nanoTime()
        val early = SPACING_NS - (now - looked)
        if (early > 0 && waiting.isEmpty()) return next(early / 1_000_000 + 1)
        looked = now
        val shot = Shot(now / 1_000_000, id, runCatching { sample(frame) }.getOrNull())
        val changed = shots.captured(shot, android.os.SystemClock.uptimeMillis())
        caughtUp()
        // Nothing of a window the model may not see leaves the phone. What the app knows of the screen stays up to date.
        if (id < 0) return hidden(frame, now)
        if (changed) still = 0
        else if (now < due) return next((due - now) / 1_000_000 + 1)
        pending(now / 1_000_000, shot)
        // A repeated frame keeps its old display time, which WebRTC would drop.
        sink.onFrameCaptured(VideoFrame(frame.buffer, frame.rotation, now))
        sent = now
        plan(REFRESH_MS[still.coerceAtMost(REFRESH_MS.lastIndex)])
        still++
    }

    /** The service hangs up after about a minute without a picture. While the phone shows something the
     * model may not see, send it a plain dark one now and then. No command can refer to it. */
    private fun hidden(frame: VideoFrame, now: Long) {
        if (!live() || sent == 0L) return
        val left = HIDDEN_MS - (now - sent) / 1_000_000
        if (left > 0) return next(left)
        val from = frame.buffer as? VideoFrame.TextureBuffer ?: return
        val dark = blank ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also {
            blank = it
            it.setSize(16, 16)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, it.frameBufferId)
            GLES20.glClearColor(.08f, .08f, .1f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }
        // The same size and kind as the others, so the encoder goes on as it is.
        val picture = VideoFrame(TextureBufferImpl(from.width, from.height, VideoFrame.TextureBuffer.Type.RGB, dark.textureId,
            android.graphics.Matrix(), handler, yuv ?: YuvConverter().also { yuv = it }, null), 0, now)
        sink.onFrameCaptured(picture)
        picture.release()
        sent = now
        next(HIDDEN_MS)
    }

    private fun plan(ms: Long) {
        due = System.nanoTime() + ms * 1_000_000
        next(ms)
    }

    private fun next(ms: Long) {
        handler.removeCallbacks(again)
        handler.postDelayed(again, ms)
    }

    /** Send the screen again soon, whether or not it changed. Both halves of a split screen ask for that all the time, and
     * the later one must not put off what the earlier one waits for. */
    fun refresh(ms: Long = 0) { if (!closed) handler.post { if (!closed) {
        still = 0
        val left = (due - System.nanoTime()) / 1_000_000
        if (left in 0 until ms) next(left + 1) else plan(ms)
    } } }

    private fun sample(frame: VideoFrame): Grid? {
        val buffer = frame.buffer as? VideoFrame.TextureBuffer ?: return null
        val w = buffer.width / Grid.SIZE
        val h = buffer.height / Grid.SIZE
        if (w == 0 || h == 0) return null
        if (rgba.size != w * h * 4) {
            pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            rgba = ByteArray(w * h * 4)
            grey = ByteArray(w * h)
        }
        small.setSize(w, h)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, small.frameBufferId)
        val matrix = RendererCommon.convertMatrixFromAndroidGraphicsMatrix(buffer.transformMatrix)
        if (buffer.type == VideoFrame.TextureBuffer.Type.OES) drawer.drawOes(buffer.textureId, matrix, w, h, 0, 0, w, h)
        else drawer.drawRgb(buffer.textureId, matrix, w, h, 0, 0, w, h)
        pixels.clear()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        pixels.get(rgba)
        var from = 0
        // GL reads from the bottom up.
        for (row in h - 1 downTo 0) for (at in row * w until row * w + w) {
            grey[at] = (((rgba[from].toInt() and 255) * 77 + (rgba[from+1].toInt() and 255) * 150 +
                (rgba[from+2].toInt() and 255) * 29) shr 8).toByte()
            from += 4
        }
        // Hundreds of these are kept. While the screen rests they are all one.
        val cells = last?.takeIf { it.contentEquals(grey) } ?: grey.copyOf().also { last = it }
        // The time the display showed it. This may be well before now.
        return Grid(w, h, cells, cover(w, h, frame.timestampNs / 1_000_000))
    }

    fun close() {
        closed = true
        runCatching {
            ThreadUtils.invokeAtFrontUninterruptibly(handler) {
                handler.removeCallbacks(again)
                caughtUp()
                drawer.release()
                small.release()
                blank?.release()
                yuv?.release()
            }
        }
    }

    private companion object {
        const val SPACING_NS = 33_000_000L
        const val HIDDEN_MS = 15_000L
        val REFRESH_MS = longArrayOf(100, 200, 400, 1000)
    }
}
