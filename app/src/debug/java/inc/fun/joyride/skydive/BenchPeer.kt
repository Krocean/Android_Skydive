package inc.`fun`.joyride.skydive

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Receives the app's own H.264 stream, decodes it and answers like the service. */
internal class BenchPeer(context: Context, config: JSONObject) : AutoCloseable {
    private val measuring = config.optBoolean("measure")
    // What the far end says it can take: H.264 level in hex (1f = 3.1, 32 = 5.0) and kbps.
    private val level = config.optString("level", "1f")
    private val kbps = config.optInt("kbps")
    // The most 16-pixel blocks in a picture that the far end can decode. 0 for no limit.
    private val most = config.optInt("most")
    private val egl = EglBase.create()
    private val opened = CompletableDeferred<Unit>()
    private val stamps = ConcurrentHashMap<Long, Long>()
    private val results = LinkedBlockingQueue<JSONObject>()
    /** What the phone has written to the model. */
    private val texts = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val events = LinkedBlockingQueue<JSONObject>()
    private var batch = 0
    private var serial = 0
    @Volatile private var offer: String = ""
    @Volatile private var answered = ""
    @Volatile private var last: Pair<Long, VideoFrame.I420Buffer>? = null
    @Volatile private var lastAt = 0L
    @Volatile private var bytes = 0L
    @Volatile private var frames = 0
    @Volatile private var first = 0L
    private val gaps = java.util.Collections.synchronizedList(ArrayList<Long>())
    private val began = SystemClock.elapsedRealtime()
    private val gathering = PeerEvents()
    private val factory: PeerConnectionFactory
    private val pc: PeerConnection
    private val channel: DataChannel

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        val hard = HardwareVideoDecoderFactory(egl.eglBaseContext)
        val soft = PlatformSoftwareVideoDecoderFactory(egl.eglBaseContext)
        factory = PeerConnectionFactory.builder().setVideoDecoderFactory(object : VideoDecoderFactory {
            override fun getSupportedCodecs() = (hard.supportedCodecs + soft.supportedCodecs).filter { it.name == "H264" }
                .map { VideoCodecInfo("H264", it.params + ("profile-level-id" to it.params["profile-level-id"]!!.take(4) + level), it.scalabilityModes) }
                .distinct().toTypedArray()
            override fun createDecoder(info: VideoCodecInfo) = (hard.createDecoder(info) ?: soft.createDecoder(info))?.let(::Reader)
        }).createPeerConnectionFactory()
        pc = factory.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        }, gathering)!!
        pc.setAudioPlayout(false)
        pc.setAudioRecording(false)
        channel = pc.createDataChannel("", DataChannel.Init().apply { negotiated = true; id = 0 })
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) {}
            override fun onStateChange() { if (channel.state() == DataChannel.State.OPEN) opened.complete(Unit) }
            override fun onMessage(buffer: DataChannel.Buffer) = heard(JSONObject(Charsets.UTF_8.decode(buffer.data).toString()))
        })
    }

    // Pull the picture time out of the bitstream, the way the service identifies a picture.
    // Later stages replace the decoder's timestamp, so pair the two right here.
    private inner class Reader(private val inner: VideoDecoder) : VideoDecoder by inner {
        private var blocks = 0
        override fun initDecode(settings: VideoDecoder.Settings, callback: VideoDecoder.Callback) =
            inner.initDecode(settings) { frame, ms, qp -> shown(frame); callback.onDecodedFrame(frame, ms, qp) }
        override fun decode(image: EncodedImage, info: VideoDecoder.DecodeInfo?): VideoCodecStatus {
            try {
                bytes += image.buffer.remaining()
                if (image.encodedWidth > 0) blocks = (image.encodedWidth + 15) / 16 * ((image.encodedHeight + 15) / 16)
                if (most in 1 until blocks) return VideoCodecStatus.ERROR
                time(image.buffer)?.let { stamps[image.captureTimeNs / 1000] = it }
                if (stamps.size > 600) stamps.keys.sorted().take(300).forEach { stamps.remove(it) }
                return inner.decode(image, info)
            } catch (e: Exception) {
                android.util.Log.e("Joyride", "Bench decode", e)
                return VideoCodecStatus.ERROR
            }
        }
    }

    private fun time(buffer: ByteBuffer): Long? {
        val size = minOf(buffer.remaining(), 600)
        val data = ByteArray(size).also { buffer.duplicate().get(it) }
        val mark = byteArrayOf(0x53, 0x54, 0x49, 0x4d)
        val at = (0 until size - 40).firstOrNull { i -> mark.indices.all { data[i + it] == mark[it] } } ?: return null
        val plain = ArrayList<Int>()
        var zeros = 0
        for (i in at + 6 until size) {
            val b = data[i].toInt() and 255
            if (zeros == 2 && b == 3) { zeros = 0; continue }
            plain += b
            zeros = if (b == 0) zeros + 1 else 0
            if (plain.size == 8) break
        }
        if (plain.size < 8) return null
        fun int(from: Int) = (0..3).fold(0L) { sum, k -> sum shl 8 or plain[from + k].toLong() }
        return int(0) * 1000 + (int(4) * 1000 shr 32)
    }

    private fun shown(frame: VideoFrame) {
        val now = SystemClock.elapsedRealtime()
        if (first == 0L) first = now - began
        if (lastAt != 0L) gaps += now - lastAt
        lastAt = now
        frames++
        if (measuring) return
        val stamp = stamps[frame.timestampNs / 1000] ?: return
        val next = frame.buffer.toI420() ?: return
        synchronized(this) {
            last?.second?.release()
            last = stamp to next
        }
    }

    private fun heard(event: JSONObject) {
        if (event.optString("type") == "computer.command.results") {
            val list = event.getJSONArray("results")
            for (i in 0 until list.length()) results += list.getJSONObject(i).put("heard", SystemClock.elapsedRealtime())
            text(JSONObject().put("type", "input.accepted").put("delivery", "inference_transport")
                .put("client_event_id", event.getString("event_id")).toString())
        } else {
            events += event
            if (event.optString("type") == "input.text.append") texts += event.getString("text")
            if (event.optString("type") == "input.text.append") text(JSONObject().put("type", "input.accepted")
                .put("delivery", "inference_transport").put("client_event_id", event.getString("event_id"))
                .put("submission_id", event.opt("submission_id")).toString())
        }
    }

    fun text(value: String) { check(channel.send(DataChannel.Buffer(ByteBuffer.wrap(value.toByteArray()), false))) }

    suspend fun answer(sdp: String, body: JSONObject): SkydiveSignaling.Answer = withTimeout(10_000) {
        offer = body.toString()
        Description().also { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, sdp)) }.await()
        val reply = Description().also { pc.createAnswer(it, MediaConstraints()) }.await()!!
        Description().also { pc.setLocalDescription(it, reply) }.await()
        gathering.gathered.await()
        thread {
            kotlinx.coroutines.runBlocking { opened.await() }
            text("""{"type":"session.created","session":{"id":"bench"}}""")
        }
        var sdp = pc.localDescription.description
        if (kbps > 0) sdp = sdp.replace(Regex("(m=video[^\r]*\r\nc=[^\r]*\r\n)"), "$1b=AS:$kbps\r\n")
        answered = sdp
        SkydiveSignaling.Answer("bench", sdp, "skydive")
    }

    /** body: {commands:[…], stamp?, split?, timeout?}. Every command refers to one picture, like a model's reply to it. */
    fun commands(body: JSONObject): JSONObject {
        val list = body.getJSONArray("commands")
        val stamp = if (body.has("stamp")) body.getLong("stamp") else last!!.first
        results.clear()
        val ids = ArrayList<String>()
        val updates = (0 until list.length()).map { i ->
            val id = "c${++serial}".also { ids += it }
            JSONObject().put("op", "ready").put("command_id", id).put("input_video_capture_ntp_ms", stamp).put("command", list.getJSONObject(i))
        }
        val start = SystemClock.elapsedRealtime()
        val groups = if (body.optBoolean("split")) updates.map(::listOf) else listOf(updates)
        for (group in groups) text(JSONObject().put("type", "computer.commands").put("batch_seq", batch++).put("updates", JSONArray(group)).toString())
        val got = LinkedHashMap<String, JSONObject>()
        val limit = start + body.optLong("timeout", 15_000)
        while (got.size < ids.size) {
            val left = limit - SystemClock.elapsedRealtime()
            val next = if (left > 0) results.poll(left, TimeUnit.MILLISECONDS) else null
            next ?: break
            got[next.getString("command_id")] = next.put("ms", SystemClock.elapsedRealtime() - start)
        }
        return JSONObject().put("stamp", stamp).put("results", JSONArray(ids.map { got[it] ?: JSONObject().put("command_id", it).put("status", "none") }))
            .put("ms", SystemClock.elapsedRealtime() - start)
    }

    /** Raw wire events with real gaps: [{"send":{…}},{"wait":60},…]. "STAMP" and "SEQ" are filled in here. */
    fun script(body: JSONObject): JSONObject {
        results.clear()
        val steps = body.getJSONArray("steps")
        val start = SystemClock.elapsedRealtime()
        val stamp = if (body.has("stamp")) body.getLong("stamp") else last!!.first
        val sent = JSONArray()
        val taken = JSONArray()
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            if (step.has("wait")) Thread.sleep(step.getLong("wait"))
            // Wait for so many results, then for the first picture after them.
            if (step.has("fresh")) {
                val from = SystemClock.elapsedRealtime()
                while (results.size < step.getInt("fresh") && SystemClock.elapsedRealtime() - from < 5_000) Thread.sleep(2)
                val old = last!!.first
                while (last!!.first == old && SystemClock.elapsedRealtime() - from < 8_000) Thread.sleep(2)
                val now = SystemClock.elapsedRealtime()
                sent.put(now - start)
                taken.put(read(last!!.first)?.let { now - (SystemClock.uptimeMillis() - it) - start } ?: -1)
            }
            step.optJSONArray("pixel")?.let { sent.put(luma(it.getInt(0), it.getInt(1))) }
            step.optJSONObject("send")?.let {
                var raw = it.toString().replace("\"STAMP\"", "$stamp").replace("\"NOW\"", "${last?.first}")
                if ("\"SEQ\"" in raw) raw = raw.replace("\"SEQ\"", "${batch++}")
                sent.put(SystemClock.elapsedRealtime() - start)
                text(raw)
            }
        }
        val got = JSONArray()
        val limit = SystemClock.elapsedRealtime() + body.optLong("linger", 3000)
        while (got.length() < body.optInt("expect", 999)) {
            val next = results.poll(maxOf(0, limit - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS) ?: break
            got.put(next.put("at", next.getLong("heard") - start))
        }
        // The wall clock at the start, to compare with a page's own event times.
        return JSONObject().put("stamp", stamp).put("sent", sent).put("taken", taken).put("results", got)
            .put("wall", System.currentTimeMillis() - SystemClock.elapsedRealtime() + start)
    }

    /** When the display was read for a picture. The rest of its delay is the encoder and the decoder, which are
     * software on an emulator. The original app keeps no such time, so ask without depending on it. */
    private fun read(stamp: Long): Long? = runCatching {
        val shots = SkydiveForeground::class.java.getDeclaredField("shots").apply { isAccessible = true }.get(SkydiveForeground.active)
        val shot = shots.javaClass.getDeclaredMethod("get", Long::class.java).apply { isAccessible = true }.invoke(shots, stamp)
        shot.javaClass.getDeclaredMethod("getAt").apply { isAccessible = true }.invoke(shot) as Long
    }.getOrNull()

    private fun luma(x: Int, y: Int) = synchronized(this) { last?.second?.let { it.dataY.get(y * it.strideY + x).toInt() and 255 } ?: -1 }

    /** When a spot in the decoded picture turned light or dark, on the wall clock. */
    fun watch(body: JSONObject): JSONObject {
        val x = body.getInt("x"); val y = body.getInt("y")
        val seen = JSONArray()
        val end = SystemClock.elapsedRealtime() + body.optLong("ms", 5000)
        var before = luma(x, y)
        while (SystemClock.elapsedRealtime() < end && seen.length() < body.optInt("most", 99)) {
            val (now, at) = synchronized(this) { luma(x, y) to lastAt }
            if (kotlin.math.abs(now - before) > 60) {
                seen.put(JSONObject().put("at", System.currentTimeMillis() - SystemClock.elapsedRealtime() + at).put("luma", now))
                before = now
            }
            Thread.sleep(2)
        }
        return JSONObject().put("seen", seen)
    }

    // How long each piece of work held the main thread.
    private val held = java.util.Collections.synchronizedList(ArrayList<Long>())
    fun watchMain(on: Boolean): JSONObject {
        val looper = android.os.Looper.getMainLooper()
        if (on) {
            held.clear(); busy.clear()
            var from = 0L; var cpu = 0L; var what = ""
            looper.setMessageLogging { line ->
                if (line.startsWith(">")) { what = line; from = System.nanoTime(); cpu = android.os.Debug.threadCpuTimeNanos() }
                else if (from != 0L) {
                    val took = System.nanoTime() - from
                    held += took
                    synchronized(busy) { busy += Triple(what, took, android.os.Debug.threadCpuTimeNanos() - cpu) }
                }
            }
            return JSONObject()
        }
        looper.setMessageLogging(null)
        val sorted = synchronized(held) { held.sorted() }
        val own = synchronized(busy) { busy.map { it.third }.sorted() }
        // What held it longest, by the kind of message.
        val top = synchronized(busy) { busy.groupBy { it.first.replace(Regex("[0-9a-f]{5,}|[{][^}]*[}]|: \\d+$|>+ Dispatching to "), "").trim().take(110) } }
            .map { (name, all) -> JSONArray().put(name).put(all.size).put(all.sumOf { it.second } / 1_000_000).put(all.sumOf { it.third } / 1_000_000).put(all.maxOf { it.second } / 1_000_000) }
            .sortedByDescending { it.getLong(2) }.take(12)
        // Looking at the windows, on whichever message it runs. The original does so inside every event.
        val looks = synchronized(busy) { busy.filter { b -> listOf("IAccessibilityServic", "SkydiveForeground", "SkydiveWindows").any { it in b.first } }.map { it.second }.sorted() }
        return JSONObject().put("look_count", looks.size).put("look_ms", looks.sum() / 1e6).put("look_p95_ms", (looks.getOrNull(looks.size * 95 / 100) ?: 0) / 1e6)
            .put("count", sorted.size).put("total_ms", sorted.sum() / 1e6).put("over8", sorted.count { it > 8_000_000 })
            .put("p95_ms", (sorted.getOrNull(sorted.size * 95 / 100) ?: 0) / 1e6).put("max_ms", (sorted.lastOrNull() ?: 0) / 1e6)
            .put("cpu_ms", own.sum() / 1e6).put("cpu_p95_ms", (own.getOrNull(own.size * 95 / 100) ?: 0) / 1e6).put("top", JSONArray(top))
    }
    private val busy = ArrayList<Triple<String, Long, Long>>()

    /** Keep every decoded picture for a while, with its picture time and arrival. */
    fun burst(directory: java.io.File, ms: Long): JSONObject {
        directory.deleteRecursively(); directory.mkdirs()
        val seen = JSONArray(); val kept = ArrayList<Triple<Long, Long, VideoFrame.I420Buffer>>()
        val start = SystemClock.elapsedRealtime(); var before = -1L
        while (SystemClock.elapsedRealtime() - start < ms) {
            synchronized(this) { last?.takeIf { it.first != before }?.let { it.second.retain(); before = it.first; kept += Triple(it.first, lastAt - start, it.second) } }
            if (kept.size > 90) break
            Thread.sleep(8)
        }
        for ((stamp, at, image) in kept) {
            java.io.File(directory, "$stamp.png").outputStream().use { bitmap(image).compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.release()
            seen.put(JSONObject().put("stamp", stamp).put("at", at).put("file", "$directory/$stamp.png"))
        }
        return JSONObject().put("frames", seen)
    }

    fun state(): JSONObject = synchronized(this) {
        JSONObject().put("texts", JSONArray(texts)).put("stamp", last?.first ?: 0).put("width", last?.second?.width ?: 0).put("height", last?.second?.height ?: 0)
            .put("quiet_ms", if (lastAt == 0L) -1 else SystemClock.elapsedRealtime() - lastAt).put("frames", frames)
            .put("window", SkydiveForeground.active?.generation ?: -1)
            .put("video", Regex("profile-level-id=\\w+").findAll(answered).map { it.value }.distinct().joinToString())
            .put("offer", offer).put("events", JSONArray(events.toList()))
    }

    fun stats(): JSONObject {
        val sorted = synchronized(gaps) { gaps.sorted() }
        val out = JSONObject().put("frames", frames).put("bytes", bytes).put("first_ms", first)
            .put("gap_p50", sorted.getOrNull(sorted.size / 2) ?: -1).put("gap_p95", sorted.getOrNull(sorted.size * 95 / 100) ?: -1)
            .put("elapsed_ms", SystemClock.elapsedRealtime() - began)
        frames = 0; bytes = 0; gaps.clear()
        return out
    }

    /** The last picture's name, and its colours (Y, U, V) at these points: [[x, y], …]. */
    fun colours(at: JSONArray): JSONObject = synchronized(this) {
        val (stamp, image) = last!!
        JSONObject().put("stamp", stamp).put("yuv", JSONArray((0 until at.length()).map { i ->
            val x = at.getJSONArray(i).getInt(0).coerceIn(0, image.width - 1); val y = at.getJSONArray(i).getInt(1).coerceIn(0, image.height - 1)
            JSONArray(listOf(image.dataY.get(y * image.strideY + x).toInt() and 255, image.dataU.get(y / 2 * image.strideU + x / 2).toInt() and 255,
                image.dataV.get(y / 2 * image.strideV + x / 2).toInt() and 255))
        }))
    }

    fun picture(): Bitmap {
        val image = synchronized(this) { last!!.second.also { it.retain() } }
        try { return bitmap(image) } finally { image.release() }
    }

    private fun bitmap(image: VideoFrame.I420Buffer): Bitmap {
            val w = image.width; val h = image.height
            val pixels = IntArray(w * h)
            val y = image.dataY; val u = image.dataU; val v = image.dataV
            for (row in 0 until h) for (col in 0 until w) {
                val c = 1.164f * ((y.get(row * image.strideY + col).toInt() and 255) - 16)
                val d = (u.get(row / 2 * image.strideU + col / 2).toInt() and 255) - 128
                val e = (v.get(row / 2 * image.strideV + col / 2).toInt() and 255) - 128
                val r = (c + 1.596f * e).toInt().coerceIn(0, 255)
                val g = (c - 0.392f * d - 0.813f * e).toInt().coerceIn(0, 255)
                val b = (c + 2.017f * d).toInt().coerceIn(0, 255)
                pixels[row * w + col] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    override fun close() {
        SkydivePeer.loopback = null
        runCatching { channel.unregisterObserver(); channel.dispose(); pc.dispose(); factory.dispose() }
        synchronized(this) { last?.second?.release(); last = null }
        egl.release()
    }
}
