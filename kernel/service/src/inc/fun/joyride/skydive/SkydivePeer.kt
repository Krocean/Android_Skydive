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

internal class SkydivePeer(private val owner: SkydiveForeground, private val task: String,
    private val permission: Intent, private var size: Pair<Int, Int>, private val shots: Shots,
    private val wanted: SkydiveOffer?) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Skydive-WebRTC") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(worker + SupervisorJob())
    private val login = ChatLogin(owner)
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
    private val calls = SkydiveCalls(owner, clock, ::send, ::activate, { outcome ->
        when (outcome) {
            SkydiveCalls.Outcome.FINISHED -> finish(null)
            SkydiveCalls.Outcome.FAILED -> finish(owner.getString(R.string.end_failed))
            SkydiveCalls.Outcome.ACCESS_DENIED -> finish(owner.getString(R.string.skydive_access_title), denied = true)
            SkydiveCalls.Outcome.LIMITED -> finish(owner.getString(R.string.end_limit))
            SkydiveCalls.Outcome.OFFER_REFUSED -> refused(R.string.end_failed)
            SkydiveCalls.Outcome.LINK_LOST -> finish(owner.getString(R.string.end_link))
            SkydiveCalls.Outcome.TIMED_OUT -> finish(owner.getString(R.string.end_slow))
        }
    }, owner::dispatch)
    // The projection grant is still unused before the session exists, so the plain offer can take it over.
    private fun refused(message: Int) {
        main.post {
            if (closed) return@post
            if (wanted != null && !live) owner.plainer(task, permission) else owner.end(owner.getString(message))
        }
    }
    private fun finish(reason: String?, denied: Boolean = false) {
        main.post { if (!closed) owner.end(reason, accessDenied = denied) }
    }
    private fun send(text: String) {
        if (closed) return
        scope.launch {
            if (!closed && channel?.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)) != true)
                finish(owner.getString(R.string.end_link))
        }
    }

    /** Send the screen again, even if nothing on it moved. */
    fun refresh(ms: Long = 40) { pictures?.refresh(ms) }

    fun interrupt() = calls.post("interrupt")

    fun setRecording(enabled: Boolean, applied: () -> Unit) {
        scope.launch {
            if (closed || !voice || (enabled && owner.muted != false)) return@launch
            try {
                if (enabled) pc!!.setAudioRecording(true)
                check(mic!!.setEnabled(enabled))
                if (!enabled) pc!!.setAudioRecording(false)
                main.post { if (!closed) applied() }
            } catch (_: Exception) { finish(owner.getString(R.string.end_microphone)) }
        }
    }

    private val events = object : PeerEvents() {
        override fun onConnectionChange(state: PeerConnectionState) {
            when (state) {
                // Phones change networks. WebRTC finds the way back by itself if it is given a moment.
                PeerConnectionState.DISCONNECTED, PeerConnectionState.CONNECTED -> {
                    val up = state == PeerConnectionState.CONNECTED
                    calls.post("connection", if (up) "connected" else "disconnected")
                    main.post { if (!closed && live) owner.link(up) }
                    if (up && live) scope.launch { encoder?.keyFrame(); pictures?.refresh() }
                }
                PeerConnectionState.FAILED, PeerConnectionState.CLOSED -> finish(owner.getString(R.string.end_link))
                else -> {}
            }
        }
    }
    private val listener = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) {}
        override fun onStateChange() {
            scope.launch { if (!closed && channel?.state() == DataChannel.State.CLOSED) finish(owner.getString(R.string.end_link)) }
        }
        override fun onMessage(buffer: DataChannel.Buffer) {
            if (buffer.binary || buffer.data.remaining() > 65536) return finish(owner.getString(R.string.end_failed))
            val data = Charsets.UTF_8.decode(buffer.data).toString()
            calls.post("event", data)
        }
    }

    fun start() {
        scope.launch {
            var stage = "WebRTC"
            try {
                initialize(owner)
                val context = EglBase.create().also { egl = it }.eglBaseContext
                val encoder = SkydiveVideo(context, shots, { shot, stamp, w, h ->
                    if (live && !closed) main.post {
                        if (!closed && owner.frame(shot.scene, stamp, w, h)) calls.post("frame", JSONObject()
                            .put("input_window", shot.scene).put("frame_id", stamp).put("input_video_capture_ntp_ms", stamp)
                            .put("width", w).put("height", h))
                    }
                }, { main.post { if (!closed) owner.struggling() } }, { finish(owner.getString(R.string.end_video)) }, clock)
                    .also { encoder = it }
                stage = "H.264"
                check(encoder.supportedCodecs.isNotEmpty())
                val builder = PeerConnectionFactory.builder().setVideoEncoderFactory(encoder)
                    .setVideoDecoderFactory(HardwareVideoDecoderFactory(context))
                // Nothing is played back, so there is no echo to cancel. The phone's own noise
                // filters are tuned for calls and cut speech that a recognizer still hears.
                val device = if (voice) JavaAudioDeviceModule.builder(owner.applicationContext)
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
                source.adaptOutputFormat(size.first, size.second, SOURCE_FPS)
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
                if (closed) return@launch
                stage = "Sign-in or signaling"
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
                stage = "Answer"
                calls.post("start", JSONObject().put("id", answer.id()).put("task", task).put("ink", ink))
                Description().also { peer.setRemoteDescription(it,
                    SessionDescription(SessionDescription.Type.ANSWER, answer.sdp())) }.await()
            } catch (e: SkydiveSignaling.Status) {
                Log.w("Joyride", "Skydive HTTP ${e.code} ${e.category}".trimEnd())
                when {
                    e.usageLimited() -> finish(owner.getString(R.string.end_limit))
                    e.accessDenied() -> finish(owner.getString(R.string.skydive_access_title), true)
                    e.refusesOffer() -> refused(R.string.end_server)
                    e.code == 401 -> finish(owner.getString(R.string.end_sign_in))
                    else -> finish(owner.getString(R.string.end_server))
                }
            } catch (e: Exception) {
                Log.w("Joyride", "$stage failed: " + e.javaClass.simpleName)
                finish(owner.getString(when {
                    e is ChatLogin.Lost -> R.string.end_sign_in
                    e is ChatLogin.ExchangeFailed -> R.string.end_server
                    stage == "Sign-in or signaling" -> R.string.end_reach
                    stage == "H.264" -> R.string.end_video
                    else -> R.string.end_failed
                }))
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
            } catch (_: Exception) { finish(owner.getString(R.string.end_video)) }
        }
    }

    private fun activate() {
        if (closed) return
        scope.launch {
            try {
                if (closed) return@launch
                val capturer = ScreenCapturerAndroid(permission, object : MediaProjection.Callback() {
                    override fun onStop() = finish(null)
                    override fun onCapturedContentResize(width: Int, height: Int) {
                        main.post { if (!closed) owner.observe() }
                    }
                })
                val helper = SurfaceTextureHelper.create("Skydive-screen", egl!!.eglBaseContext)
                texture = helper
                val sink = video!!.capturerObserver
                val watch = SkydiveCapture(helper, sink, shots, { if (live && !closed) owner.generation else -1 },
                    owner::cover) { ms, shot -> encoder?.captured(ms, shot) }
                pictures = watch
                capturer.initialize(helper, owner, watch)
                capture = capturer
                live = true
                capturer.startCapture(size.first, size.second, SkydiveVideo.MAX_FPS)
                main.post { if (!closed) owner.connected(voice) }
            } catch (_: Exception) { finish(owner.getString(R.string.end_start)) }
        }
    }

    override fun close() {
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

    companion object {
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
