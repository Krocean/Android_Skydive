package inc.`fun`.joyride.skydive

import android.content.*
import android.media.projection.MediaProjection
import android.os.*
import android.util.Log
import inc.`fun`.joyride.ChatLogin
import inc.`fun`.joyride.R
import kotlinx.coroutines.*
import org.webrtc.audio.JavaAudioDeviceModule
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.PeerConnection.*
import org.webrtc.RtpTransceiver.RtpTransceiverDirection.*
import java.nio.ByteBuffer
import java.util.concurrent.Executors

internal open class PeerEvents : Observer {
    val gathered = CompletableDeferred<Unit>()
    override fun onIceGatheringChange(state: IceGatheringState) {
        if (state == IceGatheringState.COMPLETE) gathered.complete(Unit)
    }
    override fun onIceConnectionChange(state: IceConnectionState) {}
    override fun onIceConnectionReceivingChange(value: Boolean) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) {}
    override fun onSignalingChange(state: SignalingState) {}
    override fun onAddStream(stream: MediaStream) {}
    override fun onRemoveStream(stream: MediaStream) {}
    override fun onDataChannel(channel: DataChannel) {}
    override fun onRenegotiationNeeded() {}
}

internal class Description : SdpObserver {
    private val result = CompletableDeferred<SessionDescription?>()
    override fun onCreateSuccess(value: SessionDescription) { result.complete(value) }
    override fun onSetSuccess() { result.complete(null) }
    override fun onCreateFailure(message: String) { result.completeExceptionally(IllegalStateException()) }
    override fun onSetFailure(message: String) = onCreateFailure(message)
    suspend fun await() = withTimeout(10_000) { result.await() }
}

/** When each step of a start was reached. Only times, for the log. */
internal class Steps {
    private val at = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Long>>()
    /** Set when the user agreed to share the screen. Work done before that costs no waiting. */
    @Volatile var agreed = SystemClock.elapsedRealtime()
    fun reached(step: String) { at.add(step to SystemClock.elapsedRealtime()) }
    override fun toString() = at.joinToString { (step, ms) -> "$step ${ms - agreed}" }
}

/** One call to the service. What needs neither the user's consent nor the network can be done ahead, see [prepare]. */
internal class SkydivePeer(context: Context, private val task: String, val shots: Shots) : AutoCloseable {
    private val context = context.applicationContext
    // Set on the main thread by start, before anything can come from the other side.
    private var owner: SkydiveForeground? = null
    private lateinit var permission: Intent
    private var size = 0 to 0
    private var wanted: SkydiveOffer? = null
    val steps = Steps()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Skydive-WebRTC") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(worker + SupervisorJob())
    private val login = ChatLogin(this.context)
    private var built: Deferred<String>? = null
    /** Nothing may follow it on the channel. The service sends the same when the model ends the call. */
    @Volatile private var farewell = false
    private val voice = task.isEmpty()
    private val ink = true
    private var egl: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var video: VideoSource? = null
    private var track: VideoTrack? = null
    private var audio: AudioSource? = null
    private var mic: AudioTrack? = null
    private var texture: SurfaceTextureHelper? = null
    private var capture: ScreenCapturerAndroid? = null
    @Volatile private var pictures: SkydiveCapture? = null
    private var encoder: SkydiveVideo? = null
    private val clock = PictureClock()
    @Volatile private var channel: DataChannel? = null
    @Volatile private var exchange: SkydiveSignaling? = null
    @Volatile private var closed = false
    @Volatile private var live = false
    val connected get() = live && !closed
    private val calls = SkydiveCalls(this.context, clock, ::send, ::activate, { outcome ->
        when (outcome) {
            SkydiveCalls.Outcome.FINISHED -> finish(null)
            SkydiveCalls.Outcome.FAILED -> finish(R.string.end_failed)
            SkydiveCalls.Outcome.ACCESS_DENIED -> finish(R.string.skydive_access_title, denied = true)
            SkydiveCalls.Outcome.LIMITED -> finish(R.string.end_limit)
            SkydiveCalls.Outcome.OFFER_REFUSED -> refused(R.string.end_failed)
            SkydiveCalls.Outcome.LINK_LOST -> finish(R.string.end_link)
            SkydiveCalls.Outcome.TIMED_OUT -> finish(R.string.end_slow)
            SkydiveCalls.Outcome.CLOSED -> finish(R.string.end_closed)
            SkydiveCalls.Outcome.BLOCKED -> finish(R.string.end_blocked)
        }
    }, { method, params, reply -> owner?.dispatch(method, params, reply) })
    // The projection grant is still unused before the session exists, so the plain offer can take it over.
    private fun refused(message: Int) {
        main.post {
            if (closed) return@post
            if (wanted != null && !live) owner?.plainer(task, permission) else owner?.end(context.getString(message))
        }
    }
    private fun finish(reason: Int?, denied: Boolean = false) {
        main.post {
            if (closed) return@post
            // Prepared for a start that has not come. The start will find it closed and make a new one.
            val owner = owner ?: return@post close()
            owner.end(reason?.let(context::getString), accessDenied = denied)
        }
    }
    private fun send(text: String) {
        if (closed) return
        scope.launch {
            if (closed) return@launch
            if ("\"session.close\"" in text) farewell = true
            if (channel?.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)) != true) finish(R.string.end_link)
        }
    }

    /** Send the screen again, even if nothing on it moved. */
    fun refresh(ms: Long = 40) { pictures?.refresh(ms) }

    /** Whether what is known of the screen is what it shows now. A busy phone can fall behind. */
    suspend fun caughtUp() = pictures?.let { it.current || withTimeoutOrNull(1_500) { it.catchUp() } != null } != false

    fun interrupt() = calls.post("interrupt")

    fun setRecording(enabled: Boolean, applied: () -> Unit) {
        scope.launch {
            if (closed || !voice || (enabled && owner?.muted != false)) return@launch
            try {
                if (enabled) pc!!.setAudioRecording(true)
                check(mic!!.setEnabled(enabled))
                if (!enabled) pc!!.setAudioRecording(false)
                main.post { if (!closed) applied() }
            } catch (_: Exception) { finish(R.string.end_microphone) }
        }
    }

    private val events = object : PeerEvents() {
        override fun onConnectionChange(state: PeerConnectionState) {
            when (state) {
                // Phones change networks. WebRTC finds the way back by itself if it is given a moment.
                PeerConnectionState.DISCONNECTED, PeerConnectionState.CONNECTED -> {
                    val up = state == PeerConnectionState.CONNECTED
                    calls.post("connection", if (up) "connected" else "disconnected")
                    main.post { if (!closed && live) owner?.link(up) }
                    if (up && live) scope.launch { encoder?.keyFrame(); pictures?.refresh() }
                }
                PeerConnectionState.FAILED, PeerConnectionState.CLOSED -> finish(R.string.end_link)
                else -> {}
            }
        }
    }
    private val listener = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) {}
        override fun onStateChange() {
            scope.launch { if (!closed && channel?.state() == DataChannel.State.CLOSED) finish(R.string.end_link) }
        }
        override fun onMessage(buffer: DataChannel.Buffer) {
            // Attachments of a memory this app does not keep. They ask for nothing.
            if (buffer.binary || buffer.data.remaining() > 1 shl 20) return
            val data = Charsets.UTF_8.decode(buffer.data).toString()
            calls.post("event", data)
        }
    }

    /** Everything up to the finished offer. It needs no consent, opens no connection and starts no recording. */
    private fun build() = scope.async {
        var stage = "WebRTC"
        try {
            initialize(context)
            steps.reached("library")
            val gl = EglBase.create().also { egl = it }.eglBaseContext
            val encoder = SkydiveVideo(gl, shots, { shot, stamp, w, h ->
                if (live && !closed) main.post {
                    if (!closed && owner?.frame(shot.scene, stamp, w, h) == true) calls.post("frame", JSONObject()
                        .put("input_window", shot.scene).put("frame_id", stamp).put("input_video_capture_ntp_ms", stamp)
                        .put("width", w).put("height", h).apply { owner?.halves(shot.scene)?.let { put("panes", it) } })
                }
            }, { main.post { if (!closed) owner?.struggling() } }, { finish(R.string.end_video) }, clock)
                .also { encoder = it }
            stage = "H.264"
            check(encoder.supportedCodecs.isNotEmpty())
            val builder = PeerConnectionFactory.builder().setVideoEncoderFactory(encoder)
                .setVideoDecoderFactory(HardwareVideoDecoderFactory(gl))
            // Nothing is played back, so there is no echo to cancel. The phone's own noise
            // filters are tuned for calls and cut speech that a recognizer still hears.
            val device = if (voice) JavaAudioDeviceModule.builder(context)
                .setAudioSource(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
                .createAudioDeviceModule() else null
            val f = try {
                if (device != null) builder.setAudioDeviceModule(device)
                builder.createPeerConnectionFactory()
            } finally {
                device?.release()
            }
            factory = f
            steps.reached("factory")
            val peer = checkNotNull(f.createPeerConnection(RTCConfiguration(emptyList()).apply {
                sdpSemantics = SdpSemantics.UNIFIED_PLAN
                bundlePolicy = BundlePolicy.MAXBUNDLE
                tcpCandidatePolicy = TcpCandidatePolicy.DISABLED
            }, events))
            pc = peer
            // Start near the rate a sharp picture needs instead of climbing to it for seconds.
            peer.setBitrate(null, SkydiveVideo.START_BPS, SkydiveVideo.MAX_BPS)
            peer.setAudioPlayout(false)
            peer.setAudioRecording(false)
            if (voice) {
                val source = f.createAudioSource(MediaConstraints()).also { audio = it }
                mic = f.createAudioTrack("mic", source).apply { check(setEnabled(false)) }
                peer.addTransceiver(mic, RtpTransceiver.RtpTransceiverInit(SEND_RECV))
            } else peer.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                RtpTransceiver.RtpTransceiverInit(SEND_ONLY))
            // Keep the capture time as it is. It links a picture to what the phone knew then.
            val source = f.createVideoSource(true, false).also { video = it }
            track = f.createVideoTrack("screen", source)
            val sender = peer.addTransceiver(track, RtpTransceiver.RtpTransceiverInit(SEND_ONLY)).sender
            SkydiveVideo.configure(sender)
            channel = peer.createDataChannel("", DataChannel.Init().apply { negotiated = true; id = 0 })
            channel!!.registerObserver(listener)
            stage = "Offer"
            val offer = Description().also { peer.createOffer(it, MediaConstraints()) }.await()!!
            Description().also { peer.setLocalDescription(it, offer) }.await()
            withTimeout(5000) { events.gathered.await() }
            val sdp = peer.localDescription.description
            check(sdp.contains("H264/"))
            steps.reached("offer")
            sdp
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw Unready(stage, e) }
    }
    private class Unready(val stage: String, cause: Exception) : Exception(cause)

    /** The parts of a start that would only make the user wait after agreeing. */
    private fun prepare() {
        if (built == null) built = build()
        // A sign-in about to run out is renewed now, and the address looked up. The request finds both done.
        if (loopback == null) CoroutineScope(Dispatchers.IO).launch {
            runCatching { login.access(false) }
            runCatching { java.net.InetAddress.getAllByName("chatgpt.com") }
        }
    }

    fun start(owner: SkydiveForeground, permission: Intent, size: Pair<Int, Int>, wanted: SkydiveOffer?) {
        this.owner = owner
        this.permission = permission
        this.wanted = wanted
        prepare()
        val offer = built!!
        scope.launch {
            this@SkydivePeer.size = size
            var stage = "Sign-in or signaling"
            try {
                val sdp = offer.await()
                video!!.adaptOutputFormat(size.first, size.second, SOURCE_FPS)
                if (closed) return@launch
                val effort = wanted?.effort ?: "low"
                val about = wanted?.let { SkydiveOffer.guidance(size.first, size.second) }
                val answer = loopback?.invoke(sdp, SkydiveSignaling.offer("", SkydiveSignaling.PROTOTYPE_PLATFORM, ink, effort, about)) ?: withContext(Dispatchers.IO) {
                    var refresh = false
                    val signal = SkydiveSignaling({ login.access(refresh) }, SystemClock::elapsedRealtime,
                        owner.handshake, Dispatchers.IO.asExecutor()).also { exchange = it }
                    if (closed) error("Stopped")
                    try { signal.answer(sdp, ink, effort, about) }
                    catch (e: SkydiveSignaling.Status) {
                        if (e.code != 401 || closed) throw e
                        refresh = true
                        signal.answer(sdp, ink, effort, about)
                    }
                }
                if (closed) return@launch
                steps.reached("answer")
                stage = "Answer"
                calls.post("start", JSONObject().put("id", answer.id()).put("task", task).put("ink", ink))
                val linking = Description().also { pc!!.setRemoteDescription(it,
                    SessionDescription(SessionDescription.Type.ANSWER, answer.sdp())) }
                // Android takes as long to begin showing the screen as the two sides take to find each other.
                // Nothing leaves the phone before the service has opened the session. An offer that has never
                // been taken may have to be made again, and the user's consent works only once.
                if (wanted == null || SkydiveOffer.proven(context)) {
                    film(owner)
                    main.post { if (!closed) owner.observe() }
                }
                linking.await()
            } catch (e: SkydiveSignaling.Status) {
                Log.w("Joyride", "Skydive HTTP ${e.code} ${e.category}".trimEnd())
                when {
                    e.usageLimited() -> finish(R.string.end_limit)
                    e.accessDenied() -> finish(R.string.skydive_access_title, true)
                    e.refusesOffer() -> refused(R.string.end_server)
                    e.code == 401 -> finish(R.string.end_sign_in)
                    else -> finish(R.string.end_server)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val fault = (e as? Unready)?.cause ?: e
                if (e is Unready) stage = e.stage
                Log.w("Joyride", "$stage failed: " + fault.javaClass.simpleName)
                finish(when {
                    fault is ChatLogin.Lost -> R.string.end_sign_in
                    fault is ChatLogin.ExchangeFailed -> R.string.end_server
                    stage == "Sign-in or signaling" -> R.string.end_reach
                    stage == "H.264" -> R.string.end_video
                    else -> R.string.end_failed
                })
            }
        }
    }

    // Serialize with activation and shutdown. Resize the existing projection
    // rather than consuming the single-use screen sharing grant again.
    fun resize(next: Pair<Int, Int>) {
        scope.launch {
            if (closed || next == size) return@launch
            size = next
            try {
                video?.adaptOutputFormat(next.first, next.second, SOURCE_FPS)
                capture?.changeCaptureFormat(next.first, next.second, SkydiveVideo.MAX_FPS)
                encoder?.keyFrame()
                pictures?.refresh(60)
            } catch (_: Exception) { finish(R.string.end_video) }
        }
    }

    private fun activate() {
        val owner = owner ?: return
        if (closed) return
        steps.reached("session")
        scope.launch {
            try {
                if (closed) return@launch
                live = true
                if (pictures == null) film(owner) else pictures?.refresh()
                if (wanted != null) SkydiveOffer.taken(context)
                main.post { if (!closed) owner.connected(voice) }
            } catch (_: Exception) { finish(R.string.end_start) }
        }
    }

    private var seen = false
    /** Have Android show this app the screen. The pictures stop here until the session is open. */
    private fun film(owner: SkydiveForeground) {
        val capturer = ScreenCapturerAndroid(permission, object : MediaProjection.Callback() {
            override fun onStop() = finish(null)
            override fun onCapturedContentResize(width: Int, height: Int) {
                main.post { if (!closed) owner.observe() }
            }
        })
        val helper = SurfaceTextureHelper.create("Skydive-screen", egl!!.eglBaseContext)
        texture = helper
        val watch = SkydiveCapture(helper, video!!.capturerObserver, shots, { if (live && !closed) owner.generation else -1 },
            owner::cover, { live && !closed }) { ms, shot ->
            if (!seen) { seen = true; steps.reached("seen") }
            encoder?.captured(ms, shot)
        }
        pictures = watch
        capturer.initialize(helper, owner, watch)
        capture = capturer
        capturer.startCapture(size.first, size.second, SkydiveVideo.MAX_FPS)
        steps.reached("screen")
    }

    override fun close() {
        if (closed) return
        val leaving = live
        closed = true
        live = false
        exchange?.close()
        calls.close()
        scope.launch {
            mic?.setEnabled(false)
            pc?.setAudioRecording(false)
            pictures?.close()
            runCatching { capture?.stopCapture() }
            capture?.dispose()
            // The microphone and the screen are off by now. Tell the service instead of leaving it to notice.
            if (leaving && !farewell) goodbye()
            channel?.unregisterObserver()
            channel?.dispose()
            channel = null
            pc?.dispose()
            track?.dispose()
            mic?.dispose()
            audio?.dispose()
            video?.dispose()
            texture?.dispose()
            factory?.dispose()
            egl?.release()
            worker.close()
        }
    }

    private suspend fun goodbye() {
        val line = channel?.takeIf { it.state() == DataChannel.State.OPEN } ?: return
        val text = JSONObject().put("type", "session.close").put("event_id", java.util.UUID.randomUUID().toString()).toString()
        if (!line.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false))) return
        // Closing the connection drops what has not left yet.
        withTimeoutOrNull(GOODBYE_MS) { do delay(20) while (line.bufferedAmount() > 0); delay(80) }
    }

    companion object {
        private const val GOODBYE_MS = 300L
        private const val READY_MS = 60_000L
        private var ready: SkydivePeer? = null
        private val stale = Runnable { discard() }
        private val timer = Handler(Looper.getMainLooper())

        /** Android is asking the user whether to share the screen. Get ready meanwhile. Main thread only. */
        fun prepare(context: Context) {
            discard()
            ready = SkydivePeer(context, "", Shots()).also { it.prepare() }
            timer.postDelayed(stale, READY_MS)
        }
        fun discard() {
            timer.removeCallbacks(stale)
            ready?.close()
            ready = null
        }
        /** The one made ready, or a new one. */
        fun take(context: Context, task: String): SkydivePeer {
            timer.removeCallbacks(stale)
            val made = ready
            ready = null
            if (made != null && !made.closed && task == made.task) return made.also { it.steps.agreed = SystemClock.elapsedRealtime() }
            made?.close()
            return SkydivePeer(context, task, Shots())
        }

        /** Debug builds answer the offer on the phone itself. Never set in a release. */
        @Volatile internal var loopback: (suspend (String, JSONObject) -> SkydiveSignaling.Answer)? = null
        // The capture already spaces its frames. A second limit at the same rate would drop every other one.
        private const val SOURCE_FPS = 60
        private var initialized = false
        @Synchronized private fun initialize(context: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .setEnableInternalTracer(false).createInitializationOptions())
            initialized = true
        }
    }
}
