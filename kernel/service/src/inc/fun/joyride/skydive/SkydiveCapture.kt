package inc.`fun`.joyride.skydive

import android.opengl.GLES20
import org.webrtc.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sits between the screen and the encoder, on the capture thread. The display may
 * draw 120 times a second or not at all. The model gets at most 30 pictures a
 * second, always including the last one. A still screen turns sharp, then sends one a second. */
internal class SkydiveCapture(private val helper: SurfaceTextureHelper, private val sink: CapturerObserver,
    private val shots: Shots, private val scene: () -> Long, private val cover: (Int, Int, Long) -> IntArray,
    private val pending: (Long, Shot) -> Unit) : CapturerObserver by sink {
    private val handler = helper.handler
    private val drawer = GlRectDrawer()
    private val small = GlTextureFrameBuffer(GLES20.GL_RGBA)
    private var pixels = ByteBuffer.allocateDirect(0)
    private var looked = 0L
    private var due = 0L
    private var still = 0
    @Volatile private var closed = false
    private val again = Runnable { if (!closed) helper.forceFrame() }

    override fun onFrameCaptured(frame: VideoFrame) {
        val id = scene()
        if (closed || id < 0) return
        val now = System.nanoTime()
        val early = SPACING_NS - (now - looked)
        if (early > 0) return next(early / 1_000_000 + 1)
        looked = now
        val shot = Shot(now / 1_000_000, id, runCatching { sample(frame) }.getOrNull())
        if (shots.captured(shot)) still = 0
        else if (now < due) return next((due - now) / 1_000_000 + 1)
        pending(now / 1_000_000, shot)
        // A repeated frame keeps its old display time, which WebRTC would drop.
        sink.onFrameCaptured(VideoFrame(frame.buffer, frame.rotation, now))
        plan(REFRESH_MS[still.coerceAtMost(REFRESH_MS.lastIndex)])
        still++
    }

    private fun plan(ms: Long) {
        due = System.nanoTime() + ms * 1_000_000
        next(ms)
    }

    private fun next(ms: Long) {
        handler.removeCallbacks(again)
        handler.postDelayed(again, ms)
    }

    /** Send the screen again soon, whether or not it changed. */
    fun refresh(ms: Long = 0) { if (!closed) handler.post { if (!closed) { still = 0; plan(ms) } } }

    private fun sample(frame: VideoFrame): Grid? {
        val buffer = frame.buffer as? VideoFrame.TextureBuffer ?: return null
        val w = buffer.width / Grid.SIZE
        val h = buffer.height / Grid.SIZE
        if (w == 0 || h == 0) return null
        if (pixels.capacity() != w * h * 4) pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        small.setSize(w, h)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, small.frameBufferId)
        val matrix = RendererCommon.convertMatrixFromAndroidGraphicsMatrix(buffer.transformMatrix)
        if (buffer.type == VideoFrame.TextureBuffer.Type.OES) drawer.drawOes(buffer.textureId, matrix, w, h, 0, 0, w, h)
        else drawer.drawRgb(buffer.textureId, matrix, w, h, 0, 0, w, h)
        pixels.clear()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val cells = ByteArray(w * h)
        val rgba = ByteArray(w * h * 4)
        pixels.get(rgba)
        var from = 0
        // GL reads from the bottom up.
        for (row in h - 1 downTo 0) for (at in row * w until row * w + w) {
            cells[at] = (((rgba[from].toInt() and 255) * 77 + (rgba[from+1].toInt() and 255) * 150 +
                (rgba[from+2].toInt() and 255) * 29) shr 8).toByte()
            from += 4
        }
        // The time the display showed it. This may be well before now.
        return Grid(w, h, cells, cover(w, h, frame.timestampNs / 1_000_000))
    }

    fun close() {
        closed = true
        runCatching {
            ThreadUtils.invokeAtFrontUninterruptibly(handler) {
                handler.removeCallbacks(again)
                drawer.release()
                small.release()
            }
        }
    }

    private companion object {
        const val SPACING_NS = 33_000_000L
        val REFRESH_MS = longArrayOf(100, 200, 400, 1000)
    }
}
