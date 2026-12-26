package inc.`fun`.joyride.skydive

import org.webrtc.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

/** STIME v3 user_data_unregistered SEI, inserted before the first coded slice.
 * The peer echoes this NTP millisecond to identify the picture it acted on. */
internal object SkydiveFrames {
    private val header = "0528768bb58b6d65473fa68d5354494d4503".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    // Start code, NAL header, escaped 42-byte payload and trailing bits.
    const val HEADROOM = 72

    fun timedSample(input: ByteBuffer, ms: Long, elapsedUs: Long,
                    out: ByteBuffer = ByteBuffer.allocateDirect(input.remaining() + HEADROOM)): ByteBuffer {
        val sample = input.slice()
        val cut = (0 until sample.limit() - 3).firstOrNull { i ->
            sample.get(i).toInt() == 0 && sample.get(i+1).toInt() == 0 && sample.get(i+2).toInt() == 1 &&
                (sample.get(i+3).toInt() and 31) in 1..5
        } ?: error("Missing H.264 slice")
        val at = if (cut > 0 && sample.get(cut-1).toInt() == 0) cut-1 else cut
        val fraction = (((ms % 1000) shl 32) + 999) / 1000
        val payload = ByteBuffer.allocate(42).put(header).putInt((ms / 1000).toInt())
            .putInt(fraction.toInt()).putLong(elapsedUs).putLong(Long.MIN_VALUE).array()
        out.clear()
        out.put(sample.duplicate().apply { limit(at) }).putInt(1).put(6)
        var zeros = 0
        for (b in payload) {
            if (zeros == 2 && (b.toInt() and 255) <= 3) { out.put(3); zeros = 0 }
            out.put(b)
            zeros = if (b.toInt() == 0) zeros + 1 else 0
        }
        out.put(0x80.toByte()).put(sample.apply { position(at) })
        // JNI sees the entire buffer capacity, so never expose a larger frame's tail.
        out.flip()
        return out.slice()
    }
}

// The picture ID and the H.264 timing payload share an NTP millisecond.
// Codec callbacks can arrive in the same millisecond even at 30 fps.
internal class PictureClock(
    private val now: () -> Long = System::nanoTime,
    private val waitNanos: (Long) -> Unit = { java.util.concurrent.locks.LockSupport.parkNanos(it) },
    private val origin: Long = System.currentTimeMillis() + 2_208_988_800_000L
) {
    private val start = now()
    private var earliest = 0L

    /** The clock the pictures carry, in milliseconds. A command that names a moment means this one. */
    fun elapsedMs() = (now() - start) / 1e6

    // Wait for real time to catch up, including after an early wake.
    fun next(): Pair<Long, Long> {
        var elapsed = now() - start
        while (elapsed < earliest) {
            check(!Thread.currentThread().isInterrupted)
            waitNanos(earliest - elapsed)
            elapsed = now() - start
        }
        val millis = elapsed / 1_000_000
        earliest = (millis + 1) * 1_000_000
        return (origin + millis) to (elapsed / 1000)
    }
}

/** A peer that cannot decode the pictures asks for a fresh start again and again. */
internal class Pleas {
    private val asked = ArrayDeque<Long>()
    private var row = 0
    private var since = 0L

    /** Told of every picture, and whether the peer wanted it to be a fresh start. */
    @Synchronized fun hopeless(now: Long, wanted: Boolean): Boolean {
        if (!wanted) { row = 0; return false }
        if (row++ == 0) since = now
        asked.addLast(now)
        while (asked.first() < now - 5_000) asked.removeFirst()
        // A moving screen sends pictures between two requests. A still one sends so few that every one is asked for.
        val hopeless = asked.size >= 10 || row >= 5 && now - since >= 2_000
        if (hopeless) { asked.clear(); row = 0 }
        return hopeless
    }
}

internal class SkydiveVideo(context: EglBase.Context, private val shots: Shots,
    val frame: (Shot, Long, Int, Int) -> Unit, private val struggling: () -> Unit,
    val failed: () -> Unit, private val clock: PictureClock = PictureClock()) : VideoEncoderFactory {
    companion object {
        const val MAX_FPS = 30
        const val START_BPS = 2_500_000
        const val MAX_BPS = 6_000_000
        /** Debug builds run on an emulator without a hardware encoder. Never set in a release. */
        @Volatile internal var encoders: ((EglBase.Context) -> VideoEncoderFactory)? = null

        // The model reads a picture in 32-pixel squares, at most 2,048 of them. The
        // desktop app fills that budget. A smaller picture blurs text for nothing.
        private const val PATCH = 32
        private const val PATCHES = 2048

        /** The largest picture within the model's budget, never above the display. [plain]
         * keeps to the decoding level the service promises, for one that cannot do more. */
        fun captureSize(width: Int, height: Int, plain: Boolean = false): Pair<Int, Int> {
            val long = maxOf(width, height)
            val short = minOf(width, height)
            var edge = if (plain) minOf(640, short / 16 * 16) else short / PATCH * PATCH
            fun other(edge: Int) = (edge.toLong() * long / short / 2 * 2).toInt()
            fun fits(edge: Int): Boolean {
                val far = other(edge)
                return if (plain) (edge + 15) / 16 * ((far + 15) / 16) <= 3600
                    else (edge + PATCH - 1) / PATCH * ((far + PATCH - 1) / PATCH) <= PATCHES
            }
            val step = if (plain) 16 else PATCH
            while (edge > step && !fits(edge)) edge -= step
            return if (width > height) other(edge) to edge else edge to other(edge)
        }

        // Desktop commands use picture coordinates. On a slow connection
        // WebRTC should shed frames before changing the screen geometry.
        fun configure(sender: RtpSender) {
            val params = sender.parameters
            params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            params.encodings.forEach { it.maxBitrateBps = MAX_BPS }
            if (!sender.setParameters(params)) android.util.Log.w("Joyride", "Using WebRTC default rate control")
        }
    }

    private val factory = encoders?.invoke(context) ?: HardwareVideoEncoderFactory(context, false, false)
    private val captured = java.util.concurrent.ConcurrentHashMap<Long, Shot>()
    private val wantKey = java.util.concurrent.atomic.AtomicBoolean()
    private val pleas = Pleas()

    /** What was on the display when a frame was taken, by its time in milliseconds. */
    fun captured(ms: Long, shot: Shot) {
        if (captured.size > 64) captured.clear()
        captured[ms] = shot
    }

    /** The next picture will not depend on an earlier one. */
    fun keyFrame() = wantKey.set(true)

    override fun getSupportedCodecs() = factory.supportedCodecs.filter { it.name == "H264" }.toTypedArray()
    override fun createEncoder(codec: VideoCodecInfo): VideoEncoder? {
        if (codec.name != "H264") return null
        val encoder = factory.createEncoder(codec) ?: return null
        return object : VideoEncoder by encoder {
            // Reuse one allocation only after WebRTC releases its last reference.
            // Never block the codec if the previous frame is still in flight.
            private val spare = AtomicReference<ByteBuffer>()
            private val inputs = java.util.concurrent.ConcurrentHashMap<Long, Shot>()
            override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
                if (inputs.size > 64) inputs.clear()
                val ms = frame.timestampNs / 1_000_000
                captured.remove(ms)?.let { inputs[ms] = it }
                val asked = info.frameTypes.any { it == EncodedImage.FrameType.VideoFrameKey }
                if (pleas.hopeless(ms, asked)) struggling()
                if (!asked && wantKey.getAndSet(false))
                    return encoder.encode(frame, VideoEncoder.EncodeInfo(arrayOf(EncodedImage.FrameType.VideoFrameKey)))
                return encoder.encode(frame, info)
            }
            override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback) =
                encoder.initEncode(settings) { image, info ->
                    try {
                        val needed = image.buffer.remaining() + SkydiveFrames.HEADROOM
                        val storage = spare.getAndSet(null)?.takeIf { it.capacity() >= needed }
                            ?: ByteBuffer.allocateDirect(needed)
                        val timed = synchronized(clock) {
                            val (stamp, elapsed) = clock.next()
                            val data = SkydiveFrames.timedSample(image.buffer, stamp, elapsed, storage)
                            val timed = EncodedImage.builder().setBuffer(data) { spare.compareAndSet(null, storage) }
                                .setEncodedWidth(image.encodedWidth).setEncodedHeight(image.encodedHeight)
                                .setCaptureTimeNs(image.captureTimeNs).setRotation(image.rotation)
                                .setFrameType(image.frameType).setQp(image.qp).createEncodedImage()
                            try {
                                inputs.remove(image.captureTimeNs / 1_000_000)?.let { shot ->
                                    shots.sent(stamp, shot)
                                    frame(shot, stamp, image.encodedWidth, image.encodedHeight)
                                }
                                timed
                            } catch (failure: Throwable) {
                                timed.release()
                                throw failure
                            }
                        }
                        try {
                            callback.onEncodedFrame(timed, info)
                        } finally { timed.release() }
                    } catch (_: Exception) { failed() }
                }
        }
    }
}
