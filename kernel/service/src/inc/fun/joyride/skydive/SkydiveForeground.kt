package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.*
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.R
import inc.`fun`.joyride.StartWidget
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import org.json.JSONObject

/** What the phone answers to one command. */
internal enum class Reply(val wire: Any) {
    DONE(true),
    /** The screen is no longer the one the model looked at. Look again. */
    STALE(false),
    /** The screen is fine, but this phone or this field cannot do that. */
    FAILED("failed")
}

class SkydiveForeground : android.app.Service() {
    companion object {
        private val current = MutableStateFlow<SkydiveForeground?>(null)
        val session = current.asStateFlow()
        val active get() = current.value
        /** A window that opens this soon after an input was opened by it. */
        private const val OWN_MS = 2_500L
        /** A touch lasts about 45 ms. The picture after it shows what it did. */
        private const val SHOW_MS = 70L
        private const val WATCH_MS = 250L
        private const val LATE_MS = 600L
        // The service does not say that the model is thinking. After a step it usually is.
        private const val WORKING_MS = 6_000L
        private const val POINT_MS = 24L
        private const val SAID_MS = 1_500L
        private const val TELL_MS = 400L
        /** Keys that leave the app search for another place. */
        private val SYSTEM = setOf("spotlight", "launcher", "recents", "notifications", "quick_settings")
        private const val SEEN_MS = 150L
        private const val PAUSED_MS = 2_500L
    }
    private val main = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private val timing by lazy { JSONObject(assets.open("skydive/timing.json").bufferedReader()
        .use { it.readText() }) }
    private val transport get() = timing.getJSONObject("transport")
    val handshake get() = transport.getInt("skydiveHandshakeMs")
    private val deadline = Runnable { end(getString(R.string.end_slow)) }
    private val start = SystemClock.elapsedRealtime()
    private lateinit var ax: SkydiveWindows
    private lateinit var screen: Rect
    private var controls: SkydiveOverlays? = null
    private var gesture: SkydiveGesture? = null
    private var peer: SkydivePeer? = null
    private var microphone: SessionMicrophone? = null
    internal val muted get() = microphone?.muted

    // A scene is one state of the focused window. Pictures name the scene they show.
    // Scenes that follow from the model's own input share a chain, so a batch can go
    // on typing into the field its click opened. Anything else starts a new chain.
    private class Scene(val id: Long, val target: SkydiveWindows.Target, val chain: Long)
    private var scene: Scene? = null
    private val scenes = object : LinkedHashMap<Long, Scene>() {
        override fun removeEldestEntry(eldest: Map.Entry<Long, Scene>) = size > 80
    }
    private var chain = 0L
    private var lostAt = 0L
    private val lookAgain = Runnable { observe() }
    private var serial = 0L

    // The model's last input, on the same clock as the pictures.
    private var inputAt = 0L
    private var inputEnd = 0L
    private var tapped: PointF? = null
    private var leaving: android.view.accessibility.AccessibilityNodeInfo? = null
    private var mayMoveFocus = false
    /** Whether the keyboard is known to be on the focused field. */
    private var keyboard = true
    private var action: Job? = null
    private var spot: Spot? = null
    /** The model has copied something itself. Until then the clipboard is the user's own. */
    private var copied = false
    /** Counts the times a password field took the focus. A look that began before one is worth nothing. */
    private var blinded = 0
    // The last answer, for whoever missed it. Kept in memory only.
    private var said = ""

    private var shots = Shots()
    private var plain = false
    private var expected = 0 to 0
    private var odd = 0
    private var w = 0
    private var h = 0
    private var count = 0
    // Use the encoder clock. Main-thread delivery can batch several callbacks.
    private var secondStart = 0L
    private var inSecond = 0
    private var peak = 0
    private var kinds = 0
    @Volatile var generation = -1L
        private set
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = end(getString(R.string.end_locked))
    }
    // A busy phone delivers that broadcast up to two seconds late. Asking costs nothing: the answer is kept in this process.
    private val watch = object : Runnable {
        private val power by lazy { getSystemService(android.os.PowerManager::class.java)!! }
        override fun run() { when {
            !power.isInteractive -> end(getString(R.string.end_locked))
            now() - usedAt > transport.getLong("skydiveIdleMs") -> end(getString(R.string.end_idle))
            else -> main.postDelayed(this, WATCH_MS)
        } }
    }
    /** The last time the model did something or the user touched the phone. The microphone and the screen
     * are not left on for nobody. */
    private var usedAt = SystemClock.uptimeMillis()
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "stop" -> { end(); stopSelf(); return START_NOT_STICKY }
            "mute" -> { muted?.let { setMicrophoneMuted(!it) }; return START_NOT_STICKY }
        }
        if (active != null) return START_NOT_STICKY
        val projection = intent?.getParcelableExtra("projection", Intent::class.java)
        val task = intent?.getStringExtra("task")
        val access = SkydiveWindows.instance
        if (access == null || task == null || projection == null) { stopSelf(); return START_NOT_STICKY }
        ax = access
        ax.dismissEndAlert()
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel("session", getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        val audio = if (task.isEmpty()) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        kinds = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or audio
        startForeground(1, note(task.isEmpty(), false), kinds)
        microphone = if (task.isEmpty()) SessionMicrophone(
            record = { enabled, applied -> peer?.setRecording(enabled, applied) },
            status = { if (active === this) { MainActivity.update(getString(it)); settleState() } }
        ) else null
        current.value = this
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        main.postDelayed(watch, WATCH_MS)
        val next = SkydivePeer.take(this, task)
        shots = next.shots
        try {
            screen = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
            controls = SkydiveOverlays(ax, timing.getJSONObject("overlay").getLong("announcementMs"), ::interruptInput, object : SessionKeys {
                override val muted get() = this@SkydiveForeground.muted
                override fun mute(value: Boolean) = setMicrophoneMuted(value)
                override fun stop() = end()
            })
            gesture = SkydiveGesture(ax, screen, controls!!, timing.getJSONObject("input").getLong("skydiveHoldMs"))
                .also { it.lost = { interruptInput() } }
            MainActivity.update(getString(R.string.connecting))
            StartWidget.refresh(this)
            // The model starts from the screen the user was on, not from Home.
            MainActivity.leave()
            scope.launch(Dispatchers.Default) { controls?.finder?.prepare() }
            expected = captureSize()
            peer = next.also { it.start(this, projection, expected, SkydiveOffer.wanted(this)) }
            main.postDelayed(deadline, handshake.toLong())
            main.postDelayed({ end(getString(R.string.pill_timeout), timedOut = true) },
                transport.getLong("skydiveCallMs"))
        } catch (e: Exception) {
            if (peer == null) next.close()
            Log.w("Joyride", "Could not start: " + e.javaClass.simpleName)
            end(getString(R.string.end_start))
        }
        return START_NOT_STICKY
    }

    private fun note(voice: Boolean, muted: Boolean): Notification {
        fun command(name: String, code: Int) = PendingIntent.getService(this, code,
            Intent(this, javaClass).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "session").setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active)).setContentText(getString(R.string.session_note))
            .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null as Icon?, getString(R.string.stop_session), command("stop", 0)).build())
            .apply { if (voice) addAction(Notification.Action.Builder(null as Icon?,
                getString(if (muted) R.string.unmute_microphone else R.string.mute_microphone), command("mute", 1)).build()) }
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).setOngoing(true).build()
    }

    /** The service did not take the fuller offer. Start over with the plain one, which it always took.
     * The offer does not mention the size of the pictures. [struggling] looks after that. */
    internal fun plainer(task: String, projection: Intent) {
        if (active !== this) return
        Log.i("Joyride", "Starting again with the plain offer")
        SkydiveOffer.refused(this)
        peer?.close()
        main.removeCallbacks(deadline)
        main.postDelayed(deadline, handshake.toLong())
        peer = SkydivePeer(this, task, shots).also { it.start(this, projection, expected, null) }
    }

    fun connected(voice: Boolean) {
        if (active !== this) return
        main.removeCallbacks(deadline)
        controls?.connected()
        if (voice) microphone?.connect() else MainActivity.update(getString(R.string.working))
        observe()
        settleState()
        Log.i("Joyride", "Connected in ${SystemClock.elapsedRealtime()-start} ms")
    }

    internal fun setMicrophoneMuted(value: Boolean) {
        if (active !== this) return
        microphone?.mute(value)
        startForeground(1, note(microphone != null, value), kinds)
    }

    private fun captureSize() = SkydiveVideo.captureSize(screen.width(), screen.height(), plain)

    internal fun cover(columns: Int, rows: Int, shown: Long) =
        controls?.also { shots.bar = it.bar }?.cover(columns, rows, shown) ?: IntArray(0)

    /** The other side keeps asking for a new start. It may not be able to decode this many pixels. */
    internal fun struggling() {
        if (active !== this || plain) return
        Log.i("Joyride", "Sending a smaller picture")
        plain = true
        resize()
        renew()
    }

    private fun resize() {
        w = 0
        h = 0
        expected = captureSize()
        peer?.resize(expected)
    }

    // The state in the status bar
    private val settle = Runnable { settleState() }
    private var offline = false
    private fun settleState() {
        controls?.show(when {
            controls?.asking == true -> SkydiveOverlays.State.ASKING
            peer?.connected != true -> SkydiveOverlays.State.CONNECTING
            offline -> SkydiveOverlays.State.OFFLINE
            muted == true -> SkydiveOverlays.State.MUTED
            microphone == null -> SkydiveOverlays.State.WORKING
            else -> SkydiveOverlays.State.LISTENING
        })
    }
    private val begun = Runnable { show(SkydiveOverlays.State.WORKING, WORKING_MS) }
    private fun show(state: SkydiveOverlays.State, ms: Long) {
        main.removeCallbacks(settle)
        main.removeCallbacks(begun)
        controls?.show(state)
        main.postDelayed(settle, ms)
    }
    internal fun link(up: Boolean) {
        if (active !== this) return
        offline = !up
        if (!up) stopInput()
        settleState()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::screen.isInitialized) observe()
    }

    private fun now() = SystemClock.uptimeMillis()
    private val density get() = resources.displayMetrics.density

    // Another app answers these questions on its own main thread, and may be busy.
    // Joyride's cursor and its messages must not wait for that.
    private val eyes = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "windows") }.asCoroutineDispatcher()
    private var looking = false
    private var lookTwice = false

    /** Something may have changed on the screen. */
    fun observe() {
        if (active !== this) return
        if (looking) { lookTwice = true; return }
        looking = true
        scope.launch {
            try { look() } finally { looking = false }
            if (lookTwice) { lookTwice = false; observe() }
        }
    }

    private var known = -1L
    private suspend fun look() {
        val news = ax.news
        val before = blinded
        val got = withContext(eyes) {
            val target = runCatching { ax.target() }.getOrNull()
            Sight(target, ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds, target != null || ax.awake)
        }
        saw(if (before == blinded) got else got.copy(target = null))
        known = news
    }
    private data class Sight(val target: SkydiveWindows.Target?, val bounds: android.graphics.Rect, val awake: Boolean)

    /** For a touch: look again unless nothing has been reported since the last look and the window is still
     * in front. System UI changes what it asks within one window, so that is always read anew. */
    private suspend fun check() {
        val target = scene?.target
        if (target == null || known != ax.news || target.app == "com.android.systemui" || !ax.steady(target)) look()
    }

    /** A password field has the focus. Stop the pictures now and ask questions later. */
    fun blind() {
        blinded++
        scene = null
        generation = -1
    }

    private fun saw(sight: Sight) {
        if (active !== this) return
        val next = sight.target
        val bounds = sight.bounds
        if (bounds != screen) {
            // The gesture mapper shares this Rect. Invalidate old coordinates even
            // when the same app and focused view survive rotation.
            screen.set(bounds)
            resize()
            scene = next?.let { Scene(++serial, it, chain) }
            renew()
            return
        }
        val last = scene
        if (last?.target == next && next != null) return
        if (next == null) {
            // The focus is between two windows, or on something the model may not see.
            // Nothing is sent or pressed until it comes back.
            if (scene != null || lostAt == 0L) lostAt = now()
            scene = null
            generation = -1
            controls?.targetChanged(false)
            // Android announces a dark screen only after it has faded out.
            if (!sight.awake) return end(getString(R.string.end_locked))
            // The event that ends this can come before the new window has a tree. Do not wait for another.
            main.removeCallbacks(lookAgain)
            main.postDelayed(lookAgain, if (now() - lostAt < 3_000) 60L else 500L)
            return
        }
        lostAt = 0
        // Within one window the focus and the keyboard come and go without anybody leaving it.
        val before = last?.target ?: scenes.values.lastOrNull()?.target
        val moved = before?.id != next.id || before.app != next.app
        val own = now() - inputEnd < OWN_MS || action?.isActive == true
        if (moved && !own) {
            chain++
            gesture?.cancel()
            controls?.finder?.close()
        }
        enter(next, moved)
    }

    private fun enter(target: SkydiveWindows.Target, moved: Boolean) {
        val next = Scene(++serial, target, chain)
        scene = next
        scenes[next.id] = next
        generation = next.id
        controls?.targetChanged(true, moved)
        peer?.refresh()
    }

    // Every earlier picture stops counting.
    private fun renew(touched: Boolean = false) {
        chain++
        if (touched) gesture?.drop() else gesture?.cancel()
        action?.cancel()
        peer?.interrupt()
        val target = scene?.target
        if (target == null) generation = -1 else enter(target, true)
    }

    private fun stopInput() {
        gesture?.cancel()
        action?.cancel()
    }

    /** A real finger is on the screen. Everything the model was doing ends here. */
    fun interruptInput(search: Boolean = false) {
        if (active !== this) return
        if (!search) controls?.finder?.close() // The user may be choosing an app in it.
        controls?.withdraw() // A finger beside a question is a no.
        controls?.hush()
        copied = false
        usedAt = now()
        renew(touched = true)
        if (peer?.connected == true) show(SkydiveOverlays.State.PAUSED, PAUSED_MS)
    }

    fun frame(id: Long, stamp: Long, width: Int, height: Int): Boolean {
        if (active !== this || generation < 0 || scenes[id]?.chain != chain) return false
        // The encoder can still have a picture from before a turn of the screen.
        if (width != expected.first || height != expected.second) {
            if (++odd > 90) end(getString(R.string.end_video))
            return false
        }
        odd = 0
        w = width
        h = height
        if (stamp - secondStart >= 1000) {
            secondStart = stamp
            inSecond = 0
        }
        peak = maxOf(peak, ++inSecond)
        if (++count == 1) {
            peer?.steps?.reached("picture")
            Log.i("Joyride", "First picture ${w}x$h in ${SystemClock.elapsedRealtime()-start} ms. After agreeing: ${peer?.steps}")
        }
        return true
    }

    fun dispatch(method: String, p: JSONObject, done: (Any) -> Unit) {
        if (active !== this) return done(false)
        if (method == "drag" && p.optString("phase") == "cancel") {
            gesture?.cancel(p.optLong("gesture_id", -1))
            return done(true)
        }
        usedAt = now()
        when (method) {
            "skydive_look" -> { peer?.refresh(); return }
            "skydive_blocked" -> { controls?.announce(getString(R.string.step_blocked), null, null); return }
            "skydive_confirm" -> {
                if (p.optBoolean("cancel")) { controls?.withdraw(); return }
                val asked = controls?.ask(p.optString("text").ifBlank { getString(R.string.ask_unnamed) }) { yes ->
                    usedAt = now()
                    settleState()
                    done(yes)
                } ?: return done(false)
                if (asked) { main.removeCallbacks(settle); main.removeCallbacks(begun); controls?.show(SkydiveOverlays.State.ASKING) }
                return
            }
        }
        // A safety check, a stop or a new instruction. What still waits for the screen must not go out after it.
        if (method == "skydive_interrupt") {
            if (action?.isActive == true) stopInput()
            return done(true)
        }
        val input = method != "skydive_label" && method != "skydive_ink" && method != "skydive_cursor"
        if (input) {
            controls?.stepping(method == "skydive_scroll" || method == "press_key")
            main.removeCallbacks(telling)
            main.removeCallbacks(begun)
            main.postDelayed(begun, POINT_MS)
        }
        val job = scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) {
            val reply = try { perform(method, p) }
                catch (_: CancellationException) { Reply.STALE }
                catch (e: Exception) {
                    Log.w("Joyride", "$method failed: " + e.javaClass.simpleName)
                    Reply.FAILED
                }
            if (reply != Reply.DONE) Log.i("Joyride", "$method ${reply.name.lowercase()}, spot ${spot?.name?.lowercase()}, ${now() - inputEnd} ms after input")
            done(reply.wire)
        }
        if (input) action = job
    }

    // The picture may be scaled into a slightly different shape. Map its pixels back to the middle of the screen's.
    private fun onScreen(px: Double, py: Double): PointF {
        val scale = minOf(w.toFloat() / screen.width(), h.toFloat() / screen.height())
        return PointF(((px + .5) - (w - screen.width() * scale) / 2).toFloat() / scale,
            ((py + .5) - (h - screen.height() * scale) / 2).toFloat() / scale)
    }

    // Drawing holds this thread. A touch must not wait for the cursor or the state text, so they come after it.
    private var aim: PointF? = null
    private val pointing = Runnable { aim?.let { controls?.point(it.x, it.y, false) } }

    private var floor: Int? = null
    private val telling = Runnable { controls?.announce(said, shots.latest?.grid, floor) }

    private suspend fun perform(method: String, p: JSONObject): Reply {
        spot = null
        if (p.has("x")) main.removeCallbacks(pointing)
        // A finger that is already down, and what Joyride draws itself, do not depend on the focus.
        if (method != "skydive_label" && method != "skydive_cursor" && method != "skydive_ink" &&
            !(method == "drag" && p.optString("phase") != "down")) { if (method == "type_text" || method == "press_key") look() else check() }
        val seen = scenes[p.optLong("input_window", -1)] ?: return Reply.STALE
        if (w == 0) return Reply.STALE
        if (method == "skydive_label") {
            val words = p.getString("text")
            if (controls == null || words.isBlank()) return Reply.STALE
            said = words.trim()
            // Words that a step follows only describe it, and the user can see that for themselves.
            main.removeCallbacks(telling)
            // A move just before them says what they are about. Let it come first.
            main.postDelayed(telling, if (p.optBoolean("question")) 2 * POINT_MS else TELL_MS)
            floor = withContext(eyes) { ax.keyboardTop() }
            main.removeCallbacks(settle)
            main.postDelayed(settle, SAID_MS) // An answer usually ends the work.
            return Reply.DONE
        }
        val at = if (p.has("x")) onScreen(p.getDouble("x"), p.getDouble("y")) else null
        val shot = shots[p.optLong("picture", -1)]
        val hand = gesture!!
        when (method) {
            "skydive_ink" -> { if (p.optBoolean("clear")) main.removeCallbacks(telling); return if (scene?.target?.id == seen.target.id && controls?.draw(p, w, h) == true) Reply.DONE else Reply.STALE }
            "skydive_cursor" -> {
                aim = at
                main.removeCallbacks(pointing)
                main.postDelayed(pointing, POINT_MS)
                return if (scene != null) Reply.DONE else Reply.STALE
            }
            "drag" -> {
                val id = p.optLong("gesture_id", -1)
                return when (p.optString("phase")) {
                    // The clock and the time shared change all the time. A pull from there does not depend on them.
                    "down" -> (if (controls?.edge(at!!) == true) { back() ?: return away(); null } else standing(seen, shot, at!!)) ?:
                        mine(seen, at!!) ?: input(at) { hand.down(id, at.x, at.y) }
                    "move" -> input(null) { hand.move(id, at!!.x, at.y) }
                    "up" -> input(null) { hand.up(id) }
                    else -> Reply.FAILED
                }
            }
            "click" -> {
                val again = p.optBoolean("again") && tapped != null
                (if (again) twice(seen, shot, at!!) else standing(seen, shot, at!!))?.let { return it }
                mine(seen, at)?.let { return it }
                // As on a desktop, a click beside the search closes it.
                controls!!.finder.let { if (it.open && !it.contains(at!!)) it.close() }
                mayMoveFocus = true
                leaving = scene?.target?.editor
                val long = p.optString("mouse_button") == "right"
                val item = if (hand.holding) null else withContext(eyes) { ax.item(at!!.x.toInt(), at.y.toInt()) }
                if (seen.chain != chain) return Reply.STALE
                var late = false
                val reply = input(at) {
                    val asked = item?.let { ask(it, at!!, long) }
                    late = asked == false
                    asked ?: hand.tap(at!!.x, at.y, long, p.optBoolean("twice"))
                }
                return if (late) Reply.FAILED else reply
            }
        }
        // Keys and wheel turns go to whatever the model's own input has led to.
        if (seen.chain != chain) return Reply.STALE
        back() ?: return away()
        if (seen.chain != chain) return Reply.STALE
        if (method == "skydive_scroll") {
            val sx = screen.width() / w.toDouble()
            val dx = p.optDouble("dx", 0.0) * sx
            val dy = p.optDouble("dy", 0.0) * sx
            controls?.point(at!!.x, at.y, false)
            val top = withContext(eyes) { ax.keyboardTop() }
            if (top != null && at!!.y >= top) at.y = maxOf(top - 60 * density, screen.top + 120 * density)
            var area = scrollable(at!!.x, at.y)
            if (top != null) area = Rect(area ?: screen).apply { bottom = minOf(bottom, top) }.takeIf { it.height() > 0 } ?: area
            if (seen.chain != chain) return Reply.STALE
            return input(null) { hand.scroll(at.x, at.y, dx.toFloat(), dy.toFloat(), area) }
        }
        val text = if (method == "type_text") p.getString("text") else null
        val key = if (method == "press_key") p.getString("key").lowercase() else null
        val finder = controls!!.finder
        if (finder.open && key !in SYSTEM) {
            val reply = if (text != null) (if (finder.type(text)) Reply.DONE else Reply.FAILED) else finder.key(key!!)
            noted(true)
            peer?.refresh()
            return reply
        }
        when (key) {
            "back" -> return global(AccessibilityService.GLOBAL_ACTION_BACK)
            "launcher" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_HOME) }
            "recents" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_RECENTS) }
            "notifications" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }
            "quick_settings" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) }
            "spotlight" -> { finder.show(); noted(false); peer?.refresh(); return Reply.DONE }
            "address" -> {
                val bar = withContext(eyes) { ax.addressBar() } ?: return Reply.FAILED
                mayMoveFocus = true
                leaving = scene?.target?.editor
                val at = PointF(bar.exactCenterX(), bar.exactCenterY())
                return input(at) { hand.tap(at.x, at.y, false) }
            }
            "page_up", "page_down" -> return page(key == "page_down")
            // Whatever the user copied before is theirs, and may be a password.
            "ctrl+v" -> if (!copied) return Reply.FAILED
        }
        // The app moved on to another field by itself since the picture was taken.
        val field = seen.target.editor
        if (field != null && shot != null && inputAt < shot.at && scene?.target?.editor.let { it != null && it != field }) return Reply.STALE
        val target = editor(shot)
        if (seen.chain != chain) return Reply.STALE
        if (target == null) return when {
            scene == null -> Reply.FAILED // The focus is on something the model may not type into.
            key == "space" -> page(true)
            key == "up" || key == "down" -> wheel(if (key == "down") .12f else -.12f)
            key == "home" || key == "end" || key == "ctrl+home" || key == "ctrl+end" -> edge(key.endsWith("end"))
            else -> Reply.FAILED
        }
        val reply = withContext(eyes) { SkydiveEditor.apply(ax, target, p, text, keyboard) }
        if (key != null && key.substringAfterLast('+') in setOf("tab", "enter")) { mayMoveFocus = true; leaving = target.editor; tapped = null }
        if (reply == Reply.DONE) {
            noted(false)
            if (key == "ctrl+c" || key == "ctrl+x") copied = SkydiveEditor.copied
        }
        return reply
    }

    private fun noted(focus: Boolean) {
        inputAt = now()
        shots.touched(inputAt)
        inputEnd = inputAt
        if (focus) { mayMoveFocus = true; tapped = null }
    }

    private suspend fun input(at: PointF?, act: suspend () -> Boolean): Reply {
        inputAt = now()
        shots.touched(inputAt)
        inputEnd = inputAt
        if (at != null) tapped = at
        // Android may report the end of a touch late. Show what it did without waiting for that.
        peer?.refresh(SHOW_MS)
        val ok = act()
        inputEnd = now()
        // An input that changes nothing still gets a picture that shows so.
        peer?.refresh()
        return if (ok) Reply.DONE else if (gesture?.refused == true) Reply.FAILED else Reply.STALE
    }

    /** Press an item that does not listen to our touches.
     * @return null when it did not take this either, and a touch can do no harm. */
    private suspend fun ask(item: AccessibilityNodeInfo, at: PointF, long: Boolean): Boolean? {
        controls?.point(at.x, at.y, true)
        val since = now()
        val done = withContext(eyes) { item.performAction(
            if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK) }
        // An app that answers late may still press it.
        return if (done) true else if (now() - since > 500) false else null
    }

    private fun global(what: Int): Reply {
        val ok = ax.performGlobalAction(what)
        noted(true)
        leaving = scene?.target?.editor
        peer?.refresh()
        return if (ok) Reply.DONE else Reply.FAILED
    }

    // Between two windows nothing has the focus. Give the next one a moment.
    private suspend fun back(ms: Long = 1_200): Scene? {
        val end = now() + ms
        while (scene == null && now() < end) { delay(25); look() }
        return scene
    }

    /** No window to act on: one the model may not use, or none yet. */
    private fun away() = if (ax.barred) Reply.FAILED else Reply.STALE

    /** Joyride's own notification is only for the user. Whatever was asked, nobody may have touched the screen since. */
    private suspend fun mine(seen: Scene, at: PointF) = when {
        controls?.holds(at) == true -> Reply.FAILED
        scene?.target?.app == "com.android.systemui" && withContext(eyes) { ax.own(at.x.toInt(), at.y.toInt()) } -> Reply.FAILED
        seen.chain != chain -> Reply.STALE
        else -> null
    }

    private fun cells() = minOf(w.toFloat() / screen.width(), h.toFloat() / screen.height()) / Grid.SIZE
    private fun around(scale: Float) = maxOf(2, (20 * resources.displayMetrics.density * scale).toInt())

    /** The second of two quick taps does not wait for the first to show, but never lands on something new. */
    private fun twice(seen: Scene, shot: Shot?, at: PointF): Reply? {
        val scale = cells()
        return if (seen.chain == chain && scene?.target?.id == seen.target.id && (shot == null ||
                shots.lit(shot, (at.x * scale).toInt(), (at.y * scale).toInt(), around(scale)))) null else Reply.STALE
    }

    /** @return null when the place still looks as it did in the picture, otherwise the refusal. */
    private suspend fun standing(seen: Scene, shot: Shot?, at: PointF): Reply? {
        if (seen.chain != chain) return Reply.STALE
        controls?.unveil(at)
        // Taken before the model's own last input showed. Its next picture may already be another page.
        val mine = shot == null || shot.at < inputEnd || now() - inputEnd < shots.patience + 400 && !shots.answered(shot)
        if (mine) {
            // The model's own last input may still be changing the screen. Once it has, and the screen
            // rests, go on. An app that shows nothing yet may only be slow, so give it longer.
            var last = now()
            var lost = 0L
            while (true) {
                // A phone too busy to come back here in time keeps the app waiting too. That time does not count.
                lost = minOf(2_000L, lost + maxOf(0L, now() - last - 40))
                last = now()
                val since = last - inputEnd - lost
                if (since >= shots.patience + 400 || since >= (if (shots.answered()) 280 else shots.patience) && now() - shots.changedAt >= 90) break
                delay(20)
            }
        }
        if (mine) check()
        val here = back() ?: return away()
        if (here.target.id != seen.target.id || here.target.app != seen.target.app) return Reply.STALE
        val scale = cells()
        // Only the control that was pressed lights up.
        val pressed = tapped?.let { abs(it.x - at.x) < 40 * density && abs(it.y - at.y) < 40 * density } == true
        fun look() = if (shot == null) Spot.UNKNOWN else
            shots.compare(shot, (at.x * scale).toInt(), (at.y * scale).toInt(), around(scale), if (pressed) inputAt else 0)
        spot = look()
        val strict = mine || here.id != seen.id
        // Joyride's own cursor is on its way out of the picture.
        val end = now() + 300
        while (strict && shot != null && spot == Spot.UNKNOWN && now() < end) { delay(20); spot = look() }
        if (seen.chain != chain) return Reply.STALE
        return when (spot!!) {
            Spot.SAME -> null
            Spot.CHANGED -> Reply.STALE
            Spot.MOVING, Spot.UNKNOWN -> if (strict) Reply.STALE else null
        }
    }

    /** The field to type into. A click or Tab that came before may still be moving the focus. */
    private suspend fun editor(shot: Shot?): SkydiveWindows.Target? {
        val began = now()
        // The model has seen what its click did, and still wants to type.
        val shown = shot != null && shot.at > inputEnd + SEEN_MS
        while (true) {
            val target = scene?.target
            val since = now() - inputEnd
            // The keyboard joins a new field a few times over. Wait until it stays.
            val fresh = ax.inputStartedAt >= inputAt && now() - ax.inputStartedAt > 60
            if (target != null && (target.editor != null || target.input != null)) {
                val there = tapped?.let { point -> target.editor?.let { node ->
                    Rect().also(node::getBoundsInScreen).apply { inset(-(24 * density).toInt(), -(24 * density).toInt()) }
                        .contains(point.x.toInt(), point.y.toInt()) } } == true
                // The keyboard must have moved to the new field too, or the text goes to the old one.
                val joined = target.editor == leaving || fresh
                val moved = there || target.editor != leaving
                // The click did not land on a field. The text was not meant for the one before.
                if (mayMoveFocus && !moved && !shown && tapped != null && since > 700) return null
                if (!mayMoveFocus || moved && joined || since > 700) {
                    if (mayMoveFocus) keyboard = joined
                    mayMoveFocus = false
                    return target
                }
            } else {
                val typing = target?.let { withContext(eyes) { ax.typing(it) } }
                // A key follows a field the user or an earlier step opened. Its node may still be on the way.
                if (typing != null && now() - began > 150 && (!mayMoveFocus || fresh || since > 600)) {
                    keyboard = true
                    mayMoveFocus = false
                    return typing
                }
                if (typing == null && (!mayMoveFocus || since > 1_500)) return null
                if (now() - began > 2_500) return null
            }
            delay(25)
            look()
        }
    }

    private suspend fun scrollable(x: Float, y: Float) = withContext(eyes) { ax.scrollable(x.toInt(), y.toInt()) }

    private suspend fun wheel(share: Float): Reply {
        back() ?: return Reply.STALE
        val area = scrollable(screen.exactCenterX(), screen.exactCenterY())
        val height = (area ?: screen).height()
        return input(null) { gesture!!.scroll(screen.exactCenterX(), (area ?: screen).exactCenterY(), 0f, -share * height, area) }
    }
    private suspend fun page(down: Boolean) = wheel(if (down) .8f else -.8f)

    /** Until the app has stopped moving. The slower its pictures come, the longer one must look. */
    private suspend fun settle(since: Long, end: Long) {
        var last = shots.changedAt
        var gap = 150L
        while (now() < end && now() - last < (gap * 2).coerceAtMost(600)) {
            delay(20)
            val at = shots.changedAt
            if (at != last && last > since) gap = maxOf(gap, at - last)
            last = at
        }
    }

    private suspend fun edge(down: Boolean): Reply {
        back() ?: return Reply.STALE
        val end = now() + 5_000
        val area = scrollable(screen.exactCenterX(), screen.exactCenterY())
        return input(null) {
            var flings = 1
            var quiet = 0
            do {
                val before = shots.latest?.grid
                val began = now()
                repeat(flings) {
                    if (it > 0) delay(120)
                    if (!gesture!!.fling(down, area)) return@input false
                }
                // A busy phone shows the first movement late.
                while (shots.changedAt <= began + 90 && now() < began + LATE_MS) delay(20)
                settle(began, end)
                // At its end a page only stretches, and comes back to the same picture. One that
                // did not even stretch is asked again.
                if (shots.still(before) && (shots.changedAt > began + 90 || ++quiet == 2)) break
                // A movement that ran its full length has a long way to go. Several strokes add up.
                flings = if (shots.changedAt > began + 900) 3 else 1
            } while (now() < end)
            true
        }
    }

    fun end(reason: String? = null, timedOut: Boolean = false, accessDenied: Boolean = false) {
        if (active !== this) return
        current.value = null
        val last = scene?.target
        ax.clearBinding()
        generation = -1
        main.removeCallbacksAndMessages(null)
        gesture?.cancel()
        scope.cancel()
        eyes.close()
        unregisterReceiver(locked)
        peer?.close()
        val pillShown = try {
            reason != null && !accessDenied && controls?.showEndPill(reason) == true
        } catch (e: RuntimeException) {
            Log.w("Joyride", "Could not show the closing message", e)
            false
        }
        if (!pillShown) controls?.close()
        StartWidget.refresh(this)
        if (reason == null && count > 0) StartWidget.sessionCompleted(this)
        if (accessDenied) {
            MainActivity.skydiveDenied()
            // Don't interrupt another app if the user moved on while waiting for the server.
            runCatching {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val launcher = packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
                if (launcher != null && last?.app == launcher) {
                    ax.startActivity(Intent(ax, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.onFailure { Log.w("Joyride", "Could not return to Joyride") }
        } else MainActivity.update(reason ?: said)
        if (reason != null && !pillShown && !accessDenied) Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
        Log.i("Joyride", "Session ended${if (timedOut) " at its time limit" else ""} · $count usable frames · peak $peak in one second")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() { end(); super.onDestroy() }
}
