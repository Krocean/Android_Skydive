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
        private const val PARKED_MS = 250L
        private const val LATE_MS = 600L
        // The service does not say that the model is thinking. After a step it usually is.
        private const val WORKING_MS = 6_000L
        private const val POINT_MS = 24L
        private const val SAID_MS = 1_500L
        private const val TELL_MS = 400L
        /** Without a field these move the page. */
        private val SCROLLING = setOf("space", "up", "down", "home", "end", "ctrl+home", "ctrl+end")
        private val ROLLING = SCROLLING + setOf("page_up", "page_down")
        /** Keys that leave the app search for another place. */
        private val SYSTEM = setOf("spotlight", "launcher", "recents", "notifications", "quick_settings")
        private const val SEEN_MS = 150L
        private const val PAUSED_MS = 2_500L
        /** Android's own keys were seen to follow the focus after up to 77 ms. */
        private const val FOLLOW_MS = 200L
        /** So often the keys come back to the half they are for. */
        private const val TURNS = 3
        /** How soon the second of two quick presses has to come. */
        private const val AGAIN_MS = 300L
        /** What was seen this long ago still counts. */
        private const val SOON_MS = 8L
        private const val LEARN_MS = 400L
        private const val REST_MS = 1_500L
        private const val CALM_MS = 600L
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
    private class Scene(val id: Long, val target: SkydiveWindows.Target, val chain: Long, val blinded: Int)
    // The fingers have a thread of their own, and take a last look at these.
    @Volatile private var scene: Scene? = null
    /** The last one there was. While there is none, one half of a split screen may be between two pages. The other one is
     * what it was. */
    @Volatile private var recent: Scene? = null
    private val lately get() = (scene ?: recent)?.target
    private val scenes = object : LinkedHashMap<Long, Scene>() {
        override fun removeEldestEntry(eldest: Map.Entry<Long, Scene>) = size > 80
    }
    @Volatile private var chain = 0L
    private var lostAt = 0L
    private val lookAgain = Runnable { observe() }
    private var serial = 0L

    // The model's last input, on the same clock as the pictures.
    private class Area(@Volatile var part: Shots.Part) {
        var inputAt = 0L
        var inputEnd = 0L
        /** When something other than a scroll was last done here. A scroll does not bring up another app. */
        @Volatile var ledAt = 0L
        var tapped: PointF? = null
        /** The place of the field that the next words are for, if a press has shown it. */
        var aim: PointF? = null
        /** The window it was in, whether the press has put the focus into a field there, and that field if the finger was on it. */
        var on = -1
        var field = false
        var got: AccessibilityNodeInfo? = null
        /** Whether the keys may be on their way to another field, since when, and which one had the keyboard before. */
        var moves = false
        var movedAt = 0L
        var leaving: AccessibilityNodeInfo? = null
        /** When the focus was last brought here without a finger. */
        var turnedAt = 0L
        /** Whether the keyboard is known to be on the field with the focus. And the last one where it was, with the last that was heard
         * of it by then. */
        var keyboard = true
        var served: Pair<AccessibilityNodeInfo?, Long>? = null
    }
    private var whole = Area(Shots().whole)
    /** On a split screen the two halves are worked in at the same time. Each waits only for its own app. */
    @Volatile private var halves = emptyList<Area>()
    private val inputEnd get() = whole.inputEnd
    private fun half(target: SkydiveWindows.Target?, at: PointF?) = if (target == null || at == null) null else halves.getOrNull(target.side(at.x, at.y))
    /** The half that was pressed at this place. The keyboard may have come or gone since, and moved both. */
    private fun pressed(at: PointF) = halves.indices.filter { halves[it].tapped == at }.maxByOrNull { halves[it].inputAt }
        ?: lately?.side(at.x, at.y)?.takeIf { halves.getOrNull(it)?.tapped != null } ?: -1
    private fun areas(side: Int) = halves.getOrNull(side)?.let { listOf(it, whole) } ?: (halves + whole)
    /** The keys may go to another field of this half. @param at since when @param from the one that had the keyboard until then */
    private fun moves(side: Int, at: Long = now(), from: AccessibilityNodeInfo? = scene?.target?.editor) =
        areas(side).forEach { it.moves = true; it.movedAt = at; it.leaving = from }
    /** When Android last told that the focus is in another window. */
    private var focusAt = 0L
    /** When some window had it again after none had. */
    private var backAt = 0L
    private val actions = HashSet<Job>()
    private val acting get() = actions.any { it.isActive }
    /** The model has copied something itself. Until then the clipboard is the user's own. */
    private var copied = false
    /** Counts the times a password field took the focus. A look that began before one is worth nothing. */
    @Volatile private var blinded = 0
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
        CallRecord.begin(this)
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        main.postDelayed(watch, WATCH_MS)
        val next = SkydivePeer.take(this, task)
        shots = next.shots
        whole = Area(shots.whole)
        try {
            screen = ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds
            controls = SkydiveOverlays(ax, timing.getJSONObject("overlay").getLong("announcementMs"), ::interruptInput, object : SessionKeys {
                override val muted get() = this@SkydiveForeground.muted
                override fun mute(value: Boolean) = setMicrophoneMuted(value)
                override fun stop() = end()
            })
            gesture = SkydiveGesture(ax, screen, controls!!, timing.getJSONObject("input").getLong("skydiveHoldMs"), { divided }, { share },
                { ax.pair && scene?.target?.let { it.keyboard == null && !it.torn } == true }) { interruptInput() }
                .also { controls!!.met = it::met; controls!!.felt = it::felt; controls!!.heard = it::heard; controls!!.park.told = it::parked; controls!!.lingers = true }
            controls!!.finder.opens(scope, places)
            controls!!.sight = { shots.latest?.grid }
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
        CallRecord.add("Connected in ${SystemClock.elapsedRealtime()-start} ms")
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
    private val places = SplitScreen(this, object : SplitScreen.Eyes {
        override suspend fun apps() = withContext(eyes) { ax.apps() }
        override suspend fun app() = withContext(eyes) { ax.app() }
        override suspend fun layout() = withContext(eyes) { ax.layout() }
        override suspend fun widen(app: String, turn: Int): Boolean {
            if (withContext(eyes) { ax.widen(app, turn) }) return true
            // A bar that offers services nothing can still be pulled.
            val (from, to) = withContext(eyes) { if (turn < 2 && ax.movesBar) null else ax.pull(app) } ?: return false
            return gesture?.pull(from, to) == Reply.DONE
        }
    })
    private val eyes = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "windows").apply { priority = Thread.MAX_PRIORITY } }.asCoroutineDispatcher()
    /** Asks about the place to press. Any app may be busy, so no question waits for the answer to another one. */
    private val hands = java.util.concurrent.Executors.newCachedThreadPool { Thread(it, "place").apply { priority = Thread.MAX_PRIORITY } }.asCoroutineDispatcher()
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
    /** A look on its way, and the last report it can know of. */
    private class Look(val news: Long) { val over = CompletableDeferred<Unit>() }
    private var under: Look? = null
    private suspend fun look() {
        val mine = Look(ax.news)
        val before = blinded
        under = mine
        try {
            val got = withContext(eyes) {
                val target = runCatching { ax.target() }.getOrNull()
                Seen(target, ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds, target != null || ax.awake)
            }
            saw(if (before == blinded) got else got.copy(target = null))
            known = mine.news
        } finally {
            if (under === mine) under = null
            mine.over.complete(Unit)
        }
    }
    private data class Seen(val target: SkydiveWindows.Target?, val bounds: android.graphics.Rect, val awake: Boolean)

    /** For a touch: look again unless nothing has been reported since the last look and the window is still
     * in front. System UI changes what it asks within one window, so that is always read anew. */
    private suspend fun check(seen: Scene, at: PointF?, follows: Boolean = false) {
        fun sure() = scene?.target?.let { known == ax.news && it.app != "com.android.systemui" && ax.steady(it) } == true
        if (sure() || at != null && beside(seen, at, follows) != null) return
        // The look that the last report has set off tells the same. Another one would only stand in line behind it.
        under?.takeIf { it.news == ax.news }?.let { it.over.await(); if (sure()) return }
        look()
    }

    /** What is in front, for a touch in one half of a split screen. While the other half goes to another page its app may be
     * too busy to say anything. That is nothing to wait for, as long as this half still has the window that was looked at.
     * @param follows it goes to whatever the model's own input has led to
     * @return null when that is not certain, or the screen is whole. */
    private suspend fun beside(seen: Scene, at: PointF, follows: Boolean = false): Scene? {
        val front = scene ?: recent ?: return null
        val side = front.target.side(at.x, at.y)
        val pane = front.target.panes.getOrNull(side) ?: return null
        // A password anywhere stops everything, and so does a window that is not for the model.
        fun sure() = seen.chain == chain && front.chain == chain && front.blinded == blinded && !ax.barred && !front.target.torn
        return front.takeIf { (follows || seen.target.panes.getOrNull(side) == pane) && sure() &&
            withContext(hands) { ax.shows(pane.id, at.x.toInt(), at.y.toInt()) } && sure() }
    }
    /** What words see of the screen: only the half that they are for, as long as that says enough, or else everything.
     * @param side the half. -1 when they go to whatever has the focus */
    private inner class Sight(private val seen: Scene, private val side: Int) {
        var front: SkydiveWindows.Target? = null
            private set
        /** @return null when nothing is known, or nobody may type there. */
        suspend fun look(everything: suspend () -> Scene? = { this@SkydiveForeground.look(); scene.takeUnless { ax.parked } }): SkydiveWindows.Target? {
            val last = scene ?: recent
            fun sure() = last != null && side in last.target.panes.indices && seen.chain == chain && last.chain == chain && last.blinded == blinded && !ax.barred && !last.target.torn
            front = (if (sure()) withContext(hands) { runCatching { ax.half(last!!.target, side) }.getOrNull() }.takeIf { sure() } else null) ?: everything()?.target
            return front
        }
    }
    /** @param follows see [beside] */
    private suspend fun front(seen: Scene, at: PointF, glance: Glance, follows: Boolean = false) = beside(seen, at, follows) ?: back(glance)
    /** The focus must not stay parked for one that waits for it. */
    private suspend fun back(glance: Glance): Scene? = glance.coming.let { if (it == null || scene != null) back() else it.aside { back() } }

    /** A window has come up, or has taken the focus. It cannot take that from the park, and nobody would know whose it is. And
     * whoever looks may be waiting for a busy app, so this one is asked by itself. */
    fun arrived(id: Int, new: Boolean) {
        if (new) gesture?.arrived()
        if (lately?.let { it.id == id || it.panes.any { pane -> pane.id == id } } == true) return
        scope.launch { if (withContext(hands) { runCatching { ax.foreign(id) }.getOrDefault(false) }) { blind(); observe() } }
    }

    /** A field in this window has taken the focus. @param which asks the app for it */
    fun focused(window: Int, which: () -> AccessibilityNodeInfo?) {
        val pressed = (halves + whole).filter { it.on == window && now() - it.inputEnd < OWN_MS }.onEach { it.field = true }
        if (pressed.any { it.aim != null }) scope.launch {
            val field = withContext(hands) { runCatching(which).getOrNull() } ?: return@launch
            for (area in pressed) if (area.on == window && area.aim?.let { field.covers(it) } == true) area.got = field
        }
    }
    private fun AccessibilityNodeInfo.covers(at: PointF) = Rect().also(::getBoundsInScreen).contains(at.x.toInt(), at.y.toInt())

    /** A password field has the focus. Stop the pictures now and ask questions later. */
    fun blind() {
        blinded++
        scene = null
        generation = -1
    }

    private fun saw(sight: Seen) {
        if (active !== this) return
        val next = sight.target
        val bounds = sight.bounds
        if (bounds != screen) {
            // The gesture mapper shares this Rect. Invalidate old coordinates even
            // when the same app and focused view survive rotation.
            screen.set(bounds)
            resize()
            next?.let { divide(it.panes) }
            scene = next?.let { Scene(++serial, it, chain, blinded) }
            renew()
            // No window may be there yet. Then somebody has to look again.
            if (next != null) return
        }
        val last = scene
        if (last != null && last.target == next && next.panes.indices.all { next.panes[it].editor == last.target.panes[it].editor }) return
        if (next != null) { divide(next.panes); places.seen(next.panes.map { it.app }) }
        if (next == null) {
            // The focus is between two windows, or on something the model may not see.
            // Nothing is sent or pressed until it comes back.
            if (scene != null || lostAt == 0L) lostAt = now()
            scene = null
            generation = -1
            if (halves.isEmpty() || ax.barred) controls?.targetChanged(false)
            if (ax.barred) { ax.unhush(); gesture?.arrived() } // A password is for the user to type.
            // Android announces a dark screen only after it has faded out.
            if (!sight.awake) return end(getString(R.string.end_locked))
            // The event that ends this can come before the new window has a tree. Do not wait for another. Where the focus was
            // only parked both have one.
            main.removeCallbacks(lookAgain)
            main.postDelayed(lookAgain, if (ax.parked) PARKED_MS else if (now() - lostAt < 3_000) 60L else 500L)
            return
        }
        lostAt = 0
        // Within one window the focus and the keyboard come and go without anybody leaving it.
        val before = last?.target ?: scenes.values.lastOrNull()?.target
        val moved = before == null || !next.beside(before)
        if (before?.id != next.id) focusAt = now()
        if (last == null) backAt = now()
        val own = now() - inputEnd < OWN_MS || acting
        if (moved && !own) {
            chain++
            gesture?.cancel()
            controls?.finder?.close()
        }
        enter(next, moved, if (before == null) -1 else next.stays(before))
    }

    private var divided = emptyList<Rect>()
    private fun divide(panes: List<SkydiveWindows.Pane>) {
        if (panes.isEmpty() && halves.isEmpty()) return
        val width = screen.width().toFloat(); val height = screen.height().toFloat()
        shots.split(panes.map { floatArrayOf(it.box.left / width, it.box.top / height, it.box.right / width, it.box.bottom / height) })
        if (halves.map { it.part } != shots.halves) halves = shots.halves.mapIndexed { i, part ->
            // The keyboard makes a half smaller. What was done in it stays done, and what is being done goes on.
            halves.getOrNull(i)?.also { it.part = part } ?: Area(part).apply { inputAt = whole.inputAt; inputEnd = whole.inputEnd; ledAt = whole.ledAt }
        }
        if (panes.map { it.box } != divided) {
            divided = panes.map { it.box }
            CallRecord.add(if (divided.isEmpty()) "The screen is whole" else "Two halves ${divided.joinToString(" ") { it.toShortString() }}, bar ${if (ax.movesBar) "seen" else "guessed"}")
        }
        controls?.split(divided)
        val apps = panes.map { it.app }.sorted()
        if (apps == pair || Build.VERSION.SDK_INT > 35) return
        pair = apps
        share = true
        scope.launch { if (withContext(hands) { apps.any(ax::greedy) } && apps == pair) { share = false; CallRecord.add("One of these apps keeps every finger") } }
    }

    /** The apps in both halves, and whether each lets the other one have a finger of its own. */
    private var pair = emptyList<String>()
    private var share = true

    /** The halves of a split screen in the picture that shows them. */
    fun halves(id: Long): org.json.JSONArray? {
        val panes = scenes[id]?.target?.panes?.takeIf { it.isNotEmpty() } ?: return null
        val scale = minOf(w.toFloat() / screen.width(), h.toFloat() / screen.height())
        fun x(at: Int) = (at * scale + (w - screen.width() * scale) / 2).toInt()
        fun y(at: Int) = (at * scale + (h - screen.height() * scale) / 2).toInt()
        return org.json.JSONArray(panes.map { org.json.JSONArray(listOf(x(it.box.left), y(it.box.top), x(it.box.right), y(it.box.bottom))) })
    }

    /** @param stays see [SkydiveOverlays.targetChanged] */
    private fun enter(target: SkydiveWindows.Target, moved: Boolean, stays: Int = -1) {
        val next = Scene(++serial, target, chain, blinded)
        scene = next
        recent = next
        scenes[next.id] = next
        generation = next.id
        controls?.targetChanged(true, moved, stays)
        peer?.refresh()
    }

    private var void = -1L
    // Every earlier picture stops counting.
    private fun renew() {
        chain++
        void = serial
        gesture?.cancel()
        actions.forEach { it.cancel() }
        peer?.interrupt()
        val target = scene?.target
        if (target == null) generation = -1 else enter(target, true)
    }

    private fun stopInput() {
        gesture?.cancel()
        actions.forEach { it.cancel() }
    }

    @Volatile private var fingerAt = 0L
    private var hush: Job? = null
    /** The keyboard stays away only while the model works. */
    private val rest = object : Runnable {
        override fun run() { if (actions.any { it.isActive }) main.postDelayed(this, REST_MS) else ax.unhush() }
    }
    private val calm = Runnable { ax.unhush(again = true) }

    /** A real finger is on the screen. Everything the model was doing ends here. */
    fun interruptInput(search: Boolean = false) {
        if (active !== this) return
        if (!search) controls?.finder?.close() // The user may be choosing an app in it.
        controls?.withdraw() // A finger beside a question is a no.
        controls?.hush()
        copied = false
        usedAt = now()
        fingerAt = usedAt
        // It may be on its way to a field, which asks for the keyboard as the finger goes up. A very short tap can be too early.
        if (ax.quiet || hush?.isActive == true) { ax.unhush(); main.postDelayed(calm, CALM_MS) }
        renew()
        if (peer?.connected == true) show(SkydiveOverlays.State.PAUSED, PAUSED_MS)
    }

    /** Whether the model may name this picture. One of a window that has gone by now still counts: a press on it
     * is refused, but not a key that leaves the window. */
    fun frame(id: Long, stamp: Long, width: Int, height: Int): Boolean {
        if (active !== this || id <= void || id !in scenes) return false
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
        if (halves.isNotEmpty()) controls?.changed()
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
        // A phone that is busy with the app it has just opened must not keep the next press waiting. Android takes
        // this back when Autofriend's own window goes, so it is said each time.
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        when (method) {
            "skydive_look" -> { peer?.refresh(); return }
            "skydive_keep" -> {
                val named = p.optJSONArray("pictures") ?: return
                shots.kept = (0 until named.length()).mapTo(HashSet()) { named.optLong(it) }
                return
            }
            "skydive_more" -> { rolling.getOrNull(p.optInt("half", -1))?.goesOn(); return done(true) }
            "skydive_restyle" -> return done(if (controls?.restyle(p.optString("text")) == true) true else Reply.FAILED.wire)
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
            if (acting) stopInput()
            return done(true)
        }
        val input = method != "skydive_label" && method != "skydive_ink" && method != "skydive_cursor"
        if (input) {
            fun at(x: String, y: String) = if (p.has(x) && w > 0 && p.optString("key").lowercase() !in SYSTEM) onScreen(p.getDouble(x), p.getDouble(y)) else null
            val place = at("x", "y") ?: at("px", "py")
            controls?.stepping(method == "skydive_scroll" || method == "press_key", place)
            // What waits to be said about the other half has nothing to do with this step.
            for ((i, one) in telling.withIndex())
                if (place == null || divided.getOrNull(1 - i)?.contains(place.x.toInt(), place.y.toInt()) != true) main.removeCallbacks(one)
            main.removeCallbacks(begun)
            main.postDelayed(begun, POINT_MS)
        }
        val glance = Glance()
        val job = scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) {
            val reply = try { perform(method, p, glance) }
                catch (_: CancellationException) { Reply.STALE }
                catch (e: Exception) {
                    Log.w("Joyride", "$method failed: " + e.javaClass.simpleName)
                    Reply.FAILED
                }
            glance.coming?.over(reply == Reply.DONE)
            // The pointer stays where the last move has put it.
            if (reply != Reply.DONE) glance.moving?.run()
            if (reply != Reply.DONE) CallRecord.add("$method ${reply.name.lowercase()}, spot ${glance.spot?.name?.lowercase()}, ${now() - inputEnd} ms after input")
            done(reply.wire)
        }
        actions.removeAll { !it.isActive }
        if (input) actions += job
    }

    // The picture may be scaled into a slightly different shape. Map its pixels back to the middle of the screen's.
    private fun onScreen(px: Double, py: Double): PointF {
        val scale = minOf(w.toFloat() / screen.width(), h.toFloat() / screen.height())
        return PointF(((px + .5) - (w - screen.width() * scale) / 2).toFloat() / scale,
            ((py + .5) - (h - screen.height() * scale) / 2).toFloat() / scale)
    }

    // Drawing holds this thread. A touch must not wait for the cursor or the state text, so they come after it.
    private val aims = arrayOfNulls<PointF>(2)
    private val pointing = Array(2) { i -> Runnable { aims[i]?.let { controls?.point(it.x, it.y, false) } } }
    private fun hand(at: PointF?) = if (at != null && divided.getOrNull(1)?.contains(at.x.toInt(), at.y.toInt()) == true) 1 else 0

    /** What is about to be said about each half, or about a whole screen. @param floor where the keyboard begins */
    private class Saying(val text: String, val about: PointF?, var floor: Int? = null)
    private val sayings = arrayOfNulls<Saying>(2)
    private val telling = Array(2) { i -> Runnable { sayings[i]?.let { controls?.announce(it.text, shots.latest?.grid, it.floor, it.about) } } }

    /** The last scroll of each half. */
    private val rolling = arrayOfNulls<SkydiveGesture.Coming>(2)
    /** What the place looked like when one step came to it, in which picture, and what has announced its finger. */
    private class Glance {
        var spot: Spot? = null
        var grid: Grid? = null
        var coming: SkydiveGesture.Coming? = null
        /** The move before it, if that has not been shown. */
        var moving: Runnable? = null
    }

    private suspend fun perform(method: String, p: JSONObject, glance: Glance): Reply {
        if (w == 0) return Reply.STALE
        val at = if (p.has("x")) onScreen(p.getDouble("x"), p.getDouble("y")) else null
        if (at != null) pointing[hand(at)].let { if (main.hasCallbacks(it)) { glance.moving = it; main.removeCallbacks(it) } }
        val seen = scenes[p.optLong("input_window", -1)] ?: return Reply.STALE
        // The other half can make room for a scroll. One that presses may have to wait until the app has answered the last press, and words need
        // the focus anyway.
        val scrolls = method == "skydive_scroll"
        val presses = method == "click" && !p.optBoolean("more") || method == "drag" && p.optString("phase") == "down"
        // The half that was pressed last. Without a press the keys go to the one with the focus. Back is for the page under the pointer,
        // whether anything was pressed there or not.
        val back = method == "press_key" && p.optString("key").lowercase() == "back"
        val meant = if (!p.has("px")) -1 else onScreen(p.getDouble("px"), p.getDouble("py")).let { if (back) seen.target.side(it.x, it.y) else pressed(it) }
        val sight = Sight(seen, meant)
        if (at != null && (scrolls || presses)) glance.coming = seen.target.side(at.x, at.y).let { side ->
            gesture!!.Coming(side, scrolls && p.optBoolean("more"), soon = scrolls).also { if (scrolls && side >= 0) rolling[side] = it }
        }
        // A finger that is already down, and what Joyride draws itself, do not depend on the focus.
        if (method != "skydive_label" && method != "skydive_cursor" && method != "skydive_ink" &&
            !(method == "drag" && p.optString("phase") != "down")) {
            // Which field has the keys nobody reports for certain. Going back needs none.
            if (method == "type_text" || method == "press_key" && !back) sight.look { look(); scene } else check(seen, at, scrolls)
            if (w == 0) return Reply.STALE
        }
        // The keyboard comes long after the touch that calls it. Neither waits for the other.
        var hushing: Job? = null
        if (method != "skydive_label" && method != "skydive_cursor" && method != "skydive_ink") {
            if (!ax.quiet && now() - fingerAt > PAUSED_MS) {
                val last = fingerAt
                hushing = scope.launch(hands) { runCatching { ax.hush { fingerAt == last } } }.also { hush = it }
            }
            main.removeCallbacks(rest)
            main.postDelayed(rest, REST_MS)
        }
        if (method == "skydive_label") {
            val words = p.getString("text")
            if (controls == null || words.isBlank()) return Reply.STALE
            said = words.trim()
            val saying = Saying(said, if (p.has("px")) onScreen(p.getDouble("px"), p.getDouble("py")) else null)
            val side = hand(saying.about)
            sayings[side] = saying
            // Words that a step follows only describe it, and the user can see that for themselves.
            main.removeCallbacks(telling[side])
            // A move just before them says what they are about. Let it come first.
            main.postDelayed(telling[side], if (p.optBoolean("question")) 2 * POINT_MS else TELL_MS)
            saying.floor = withContext(hands) { ax.keyboardTop() }
            main.removeCallbacks(settle)
            main.postDelayed(settle, SAID_MS) // An answer usually ends the work.
            return Reply.DONE
        }
        val shot = shots[p.optLong("picture", -1)]
        val hand = gesture!!
        when (method) {
            "skydive_ink" -> {
                val clear = p.optBoolean("clear")
                if (clear) telling.forEach(main::removeCallbacks)
                // On a split screen it matters what is in this half, not where the focus is or what the other one shows.
                val here = if (halves.isEmpty() || ax.barred) scene?.target else lately
                val from = p.optJSONArray("xy")?.takeIf { it.length() > 1 }?.let { onScreen(it.optDouble(0), it.optDouble(1)) }
                return if ((clear || here != null && from != null && same(seen.target, here, from)) && controls?.draw(p, w, h) == true) Reply.DONE else Reply.STALE
            }
            "skydive_cursor" -> {
                hand(at).let { aims[it] = at; main.removeCallbacks(pointing[it]); main.postDelayed(pointing[it], POINT_MS) }
                // One half of a split screen may be between two pages while the other goes on.
                return if (scene != null || halves.isNotEmpty() && !ax.barred) Reply.DONE else Reply.STALE
            }
            "drag" -> {
                val id = p.optLong("gesture_id", -1)
                return when (p.optString("phase")) {
                    "down" -> {
                        // The clock and the time shared change all the time. A pull from there does not depend on them.
                        val bar = controls?.edge(at!!) == true
                        if (bar) back(glance) ?: return away() else standing(seen, shot, at!!, owed(seen, shot, at), glance, again = true)?.let { return it }
                        mine(seen, at!!)?.let { return it }
                        val front = ((if (bar) scene else front(seen, at, glance)) ?: return away()).target
                        val side = seen.target.side(at.x, at.y)
                        val fits = fits(seen, shot, front, side, at, glance)
                        // A drag that stays in one half leaves the other free. One that is for Android has the whole screen.
                        input(at, side = side) { hand.down(id, if (p.optBoolean("half") && !bar) side else -1, side, at.x, at.y, ground(at, side),
                            { bar || fits.still() }) { bar || fits.ask() } }
                    }
                    // Without its finger this is no input in either half.
                    "move" -> if (!hand.has(id)) Reply.STALE else input(null, side = hand.side(id)) { hand.move(id, at!!.x, at.y) }
                    "up" -> if (!hand.has(id)) Reply.STALE else input(null, side = hand.side(id)) { hand.up(id) }
                    else -> Reply.FAILED
                }
            }
            "click" -> {
                val again = p.optBoolean("again") && (half(seen.target, at) ?: whole).tapped != null
                val owed = !again && owed(seen, shot, at!!)
                // Where the windows are not where Android says, only a touch lands on what the model has seen.
                suspend fun place(fields: Boolean) = if (hand.holds(lately?.side(at!!.x, at.y) ?: -1) || lately?.torn == true) null else withContext(hands) { ax.place(at!!.x.toInt(), at.y.toInt(), fields) }
                // What is there matters in an app with a list that throws our touches away, and on a split screen while the
                // keyboard may come. The app takes as long to say it as all the checks together. Unless it is still busy
                // with the last press, both go on at once. No other app is asked before the press.
                fun owner(pane: SkydiveWindows.Pane?) = pane?.app ?: scene?.target?.app
                fun plain(pane: SkydiveWindows.Pane?) = lately?.torn != true && owner(pane).let { it != null && !ax.asks(it) } && (pane == null || ax.quiet)
                val first = lately?.pane(at!!.x, at.y)
                val ahead = if (owed || plain(first)) null else scope.async(start = CoroutineStart.UNDISPATCHED) { place(first != null) }
                (if (again) twice(seen, shot, at!!) else standing(seen, shot, at!!, owed, glance, again = true))?.let { return it }
                mine(seen, at)?.let { return it }
                // As on a desktop, a click beside the search closes it.
                controls!!.finder.let { if (it.open && !it.contains(at!!)) it.close() }
                val long = p.optString("mouse_button") == "right"
                // While one half goes from page to page nothing has the focus for a moment.
                val front = (front(seen, at!!, glance) ?: return away()).target
                val side = front.side(at.x, at.y)
                val split = front.panes.getOrNull(side)
                // Both halves have moved, and the place is in the other one now.
                if (front.panes.isNotEmpty() && seen.target.panes.isNotEmpty() && seen.target.side(at.x, at.y) != side) return Reply.STALE
                val fits = fits(seen, shot, front, side, at, glance, again)
                val app = if (plain(split)) owner(split) else null
                val found = if (app != null) null else if (ahead != null && (first != null) == (split != null)) ahead.await() else place(split != null)
                val item = found?.item?.takeIf { node -> front.panes.withIndex().none { (i, pane) -> i != side && pane.id == node.windowId } }
                val field = split != null && found?.editable == true
                if (seen.chain != chain) return Reply.STALE
                var began = 0L
                var from: AccessibilityNodeInfo? = null
                fun begins() { began = now(); from = scene?.target?.editor }
                return input(at, side = side) {
                    // The keyboard is there for the other half, and goes with the focus.
                    val crosses = split != null && (scene?.target ?: front).let { it.keyboard != null && it.id != split.id }
                    if (item != null) {
                        // A list may have moved on since it was asked what lies here.
                        if (!withContext(hands) { item.refresh() && Rect().also(item::getBoundsInScreen).contains(at.x.toInt(), at.y.toInt()) }) return@input Reply.STALE
                        hand.turn(side) { now -> if (fits.ask()) { begins(); now(); ask(item, at, long) } else Reply.STALE }?.let { return@input it }
                    }
                    // The keyboard moves both halves, so nobody touches either until that is over.
                    val moves = (field || crosses) && !ax.quiet
                    hand.tap(side, at.x, at.y, long, ground(at, side, found?.page), p.optBoolean("twice"), moves,
                        after = if (moves) ({ hushing?.join(); if (!ax.quiet) keys(side, field, crosses, began) }) else null,
                        // Words for what this presses, or the second of two quick presses.
                        keys = p.optBoolean("more"), then = glance.coming?.last() ?: {}, still = { fits.still().also { if (it) begins() } }) {
                        // The other half may have changed something in the meantime.
                        fits.ask()
                    }.also {
                        // Not while the app is busy with the press. Another one may be there by then.
                        if (it == Reply.DONE && app != null) scope.launch {
                            delay(LEARN_MS)
                            if (owner(scene?.target?.pane(at.x, at.y)) == app) withContext(hands) { ax.learn(app, at.x.toInt(), at.y.toInt()) }
                        }
                    }
                }.also { if (began > 0) moves(side, began, from) }
            }
            "skydive_scroll" -> {
                // A wheel turn goes to whatever the model's own input has led to.
                if (seen.chain != chain) return Reply.STALE
                val front = (front(seen, at!!, glance, follows = true) ?: return away()).target
                if (seen.chain != chain) return Reply.STALE
                // One app may have the whole screen by now, or another one this half. Or the keyboard has moved both.
                var side = seen.target.side(at.x, at.y)
                if (seen.target.panes.isEmpty() != halves.isEmpty() || side != front.side(at.x, at.y) || strange(seen, shot, front, side)) return Reply.STALE
                // Between the halves of a split screen there is nothing to scroll.
                if (halves.isNotEmpty() && side < 0) {
                    home(-1, front).let { at.set(it.exactCenterX(), it.exactCenterY()) }
                    side = front.side(at.x, at.y)
                }
                val sx = screen.width() / w.toDouble()
                val dx = p.optDouble("dx", 0.0) * sx
                val dy = p.optDouble("dy", 0.0) * sx
                controls?.point(at.x, at.y, false)
                val top = withContext(hands) { ax.keyboardTop() }
                if (top != null && at.y >= top) at.y = maxOf(top - 60 * density, screen.top + 120 * density)
                val under = scrollable(at.x, at.y)
                var area = under.area
                if (top != null) area = Rect(area ?: screen).apply { bottom = minOf(bottom, top) }.takeIf { it.height() > 0 } ?: area
                // The keyboard may cover this half to its edge. What is above that is the other one.
                if (seen.chain != chain || (scene?.target ?: front).side(at.x, at.y) != side) return Reply.STALE
                area = within(area, home(side, front))
                return input(null, at, side, leads = false) { hand.scroll(side, at.x, at.y, dx.toFloat(), dy.toFloat(), area, under.page, glance.coming!!, lands(side, front)) }
            }
        }
        val text = if (method == "type_text") p.getString("text") else null
        val key = if (method == "press_key") p.getString("key").lowercase() else null
        val finder = controls!!.finder
        // Some keys leave whatever is there, and the search is Joyride's own. They need no window in front, and
        // it does not matter what has come up since the picture.
        if (key in SYSTEM || finder.open && (text != null || key != null)) { if (scene == null && ax.barred) return Reply.FAILED }
        else {
            // Other keys go to whatever the model's own input has led to.
            if (seen.chain != chain) return Reply.STALE
            sight.front ?: back() ?: return away()
            if (seen.chain != chain) return Reply.STALE
        }
        if (finder.open && key !in SYSTEM) {
            if (text != null) controls?.typing(null)
            noted(true)
            val reply = if (text != null) (if (finder.type(text)) Reply.DONE else Reply.FAILED) else finder.key(key!!)
            noted(true)
            peer?.refresh()
            return reply
        }
        if (key in ROLLING && sight.front?.let { strange(seen, shot, it, own(meant)) } == true) return Reply.STALE
        when (key) {
            "launcher" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_HOME) }
            "recents" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_RECENTS) }
            "notifications" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }
            "quick_settings" -> { finder.close(); return global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) }
            "spotlight" -> { finder.show(); noted(false); peer?.refresh(); return Reply.DONE }
            "page_up", "page_down" -> return page(key == "page_down", meant, sight)
            // Whatever the user copied before is theirs, and may be a password.
            "ctrl+v" -> if (!copied) return Reply.FAILED
        }
        var reply: Reply? = Reply.STALE
        val asked = now()
        // These two look at both halves.
        val wide = if (key == "back" || key == "address") Sight(seen, -1) else sight
        hand.types(own(meant), p.optBoolean("more")) { still, called ->
            // It has waited for the other half.
            if (now() - asked > SOON_MS) wide.look { look(); scene }
            reply = type(seen, shot, p, text, key, meant, wide, called, still)
            reply == Reply.DONE
        }
        return reply ?: when (key) {
            "space" -> page(true, meant, sight)
            "up", "down" -> wheel(if (key == "down") .12f else -.12f, meant, sight)
            else -> edge(key!!.endsWith("end"), meant, sight)
        }
    }

    /** Words, and keys that go to whatever has the focus.
     * @param meant the half they are for. -1 when that is the one with the focus.
     * @param sight what they see of the screen
     * @param called and [still] see [SkydiveGesture.types]
     * @return null for a key that moves the page, because no field has the focus. */
    private suspend fun type(seen: Scene, shot: Shot?, p: JSONObject, text: String?, key: String?, meant: Int, sight: Sight, called: Long, still: suspend () -> Boolean): Reply? {
        sight.look { back(keys = true) } ?: return away()
        if (seen.chain != chain) return Reply.STALE
        if (key == "address") {
            // The finger brings the focus there.
            val side = own(meant)
            val front = scene?.target ?: return Reply.STALE
            val bar = withContext(hands) { ax.addressBar(front.panes.getOrNull(side)?.id ?: front.id) } ?: return Reply.FAILED
            // A notification comes down right over it.
            val lands = lands(side, front)
            moves(side)
            val at = PointF(bar.exactCenterX(), bar.exactCenterY())
            return input(at, side = side) { gesture!!.tap(side, at.x, at.y, false, SkydiveGesture.Ground(false)) { lands(at.x, at.y) } }
        }
        if (key == "back" && gone(seen, shot, meant)) return Reply.STALE
        val turned = turnTo(meant, sight)
        if (turned != null && turned != Reply.DONE && key !in SCROLLING) return turned
        if (key == "back") {
            repeat(TURNS) {
                back(keys = true) ?: return away()
                followed(seen, own(meant), called)
                // It sends the user's keyboard away first, and with that both halves move.
                val side = if (withContext(hands) { ax.keyboardTop() } == null) own(meant) else -1
                // It took a while, and the other half may have had its turn.
                if (!still() || seen.chain != chain || gone(seen, shot, meant)) return Reply.STALE
                val front = scene?.target?.takeUnless { ax.parked } ?: return@repeat
                if (elsewhere(front, meant)) { sight.look { scene }; turnTo(meant, sight).let { if (it != null && it != Reply.DONE) return it } }
                // Whoever looked may have waited for a busy app, and that was long ago.
                else if (ax.steady(front)) return global(AccessibilityService.GLOBAL_ACTION_BACK, side)
            }
            return Reply.STALE
        }
        val side = own(meant)
        val area = halves.getOrNull(side) ?: whole
        // The app moved on to another field by itself since the picture was taken.
        fun SkydiveWindows.Target.field() = if (panes.isEmpty()) editor else panes.getOrNull(side)?.editor
        val field = seen.target.field()
        if (field != null && shot != null && area.inputAt < shot.at && sight.front?.field().let { it != null && it != field }) return Reply.STALE
        val target = if (turned == Reply.STALE) null else editor(shot, area, meant, sight)
        if (seen.chain != chain) return Reply.STALE
        // Android may have told only now that the focus went to the other half after all.
        if (target != null && elsewhere(target, meant)) return Reply.STALE
        // The press had already put it into a field. What has taken it since came up by itself, and the model has not seen it. So did what
        // was there before the finger was up again.
        if (target != null && area.aim != null && target.id != (seen.target.panes.getOrNull(side)?.id ?: seen.target.id) &&
            (area.field && target.id != area.on || ax.knew(target.id, area.movedAt + SkydiveGesture.TAP_MS))) return Reply.STALE
        // The app itself has taken the focus from the field that was pressed. The model may have seen that, and mean the one that has it now.
        if (target?.editor != null && area.got.let { it != null && it != target.editor } && !shown(shot, area) && area.aim?.let { !target.editor.covers(it) } == true) return Reply.STALE
        // Or the focus is on something the model may not type into.
        if (target == null) return if (sight.front != null && key in SCROLLING) null else Reply.FAILED
        if (text != null) controls?.typing(target.editor?.let { node -> Rect().also(node::getBoundsInScreen) }, side)
        if (text != null && ax.quiet && target.editor != null) heard()
        // It took a while to find the field, and the other half has had its turn.
        if (!still()) return Reply.STALE
        val began = now()
        val reply = withContext(hands) { SkydiveEditor.apply(ax, target, p, text, area.keyboard) }
        if (key != null && key.substringAfterLast('+') in setOf("tab", "enter")) { moves(side, began, target.editor); areas(side).forEach { it.aim = null }; whole.tapped = null }
        if (reply == Reply.DONE) {
            // Whoever types in one half changes nothing in the other one, and nobody has to wait for that.
            noted(false, side)
            // An app may go on to its next field once this one is full.
            area.got = null
            if (key == "ctrl+c" || key == "ctrl+x") copied = SkydiveEditor.copied
        }
        return reply
    }

    /** Some apps open their line to the keyboard only when it comes up. */
    private suspend fun heard() {
        repeat(10) { if (ax.listening) return; delay(30) }
        withContext(hands) { ax.unhush() }
        repeat(20) { if (ax.listening) return; delay(30) }
    }

    /** @param side the half it was done in. -1 when that could be both. */
    private fun noted(focus: Boolean, side: Int = -1) {
        begin(null, side).forEach { it.ledAt = it.inputAt }
        if (focus) { moves(side); areas(side).forEach { it.aim = null }; whole.tapped = null }
    }

    /** An input goes in at a place, or anywhere. @param side the half it is in, if that is known */
    private fun begin(at: PointF?, side: Int = -1): List<Area> {
        val time = now()
        return ((halves.getOrNull(side) ?: half(scene?.target, at))?.let { listOf(it, whole) } ?: (halves + whole)).onEach {
            it.inputAt = time
            it.inputEnd = time
            it.part.touched(time)
        }
    }

    /** Whether another app is in this half than in the picture, and nothing that was done here since can have led to it. The model has to see it first. */
    private fun strange(seen: Scene, shot: Shot?, front: SkydiveWindows.Target, side: Int) =
        seen.target.app(side) != front.app(side) && (halves.getOrNull(side) ?: whole).ledAt <= (shot?.at ?: 0)

    /** @param at where a finger presses. @param where the part of the screen it changes. @param leads whether it can bring up another app */
    private suspend fun input(at: PointF?, where: PointF? = at, side: Int = -1, leads: Boolean = true, act: suspend () -> Reply): Reply {
        val areas = begin(where, side)
        if (leads) areas.forEach { it.ledAt = it.inputAt }
        // A press on the bar between two halves is in neither. The keys after it go to the one with the focus.
        if (at != null) for (area in if (areas.size == 2) areas else listOf(whole)) {
            area.tapped = at; area.aim = at
            val pane = lately?.pane(at.x, at.y)
            area.on = pane?.id ?: lately?.id ?: -1
            // It may have it already. Then nobody says so again.
            area.got = (if (pane == null) lately?.editor else pane.editor)?.takeIf { it.covers(at) }
            area.field = area.got != null
        }
        // Android may report the end of a touch late. Show what it did without waiting for that.
        peer?.refresh(SHOW_MS)
        val reply = act()
        val end = now()
        areas.forEach { it.inputEnd = end; if (leads) it.ledAt = end }
        // An input that changes nothing still gets a picture that shows so.
        peer?.refresh()
        return reply
    }

    /** Press an item that does not listen to our touches.
     * @return null when it did not take this either, and a touch can do no harm. */
    private suspend fun ask(item: AccessibilityNodeInfo, at: PointF, long: Boolean): Reply? {
        controls?.point(at.x, at.y, true)
        val since = now()
        val done = withContext(hands) { item.performAction(
            if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK) }
        // An app that answers late may still press it.
        return if (done) Reply.DONE else if (now() - since > 500) Reply.FAILED else null
    }

    /** @param side the half it is for. -1 when it is for the whole phone. */
    private fun global(what: Int, side: Int = -1): Reply {
        val ok = ax.performGlobalAction(what)
        noted(true, side)
        peer?.refresh()
        return if (ok) Reply.DONE else Reply.FAILED
    }

    /** Between two windows nothing has the focus. Give the next one a moment.
     * @param keys something goes to whatever has it. So that has to be a window of an app. */
    private suspend fun back(ms: Long = if (halves.isEmpty()) 1_200 else 2_500, keys: Boolean = false): Scene? {
        val end = now() + ms
        while ((scene == null || keys && ax.parked) && now() < end) { delay(if (keys) 10 else 25); look() }
        return scene.takeUnless { keys && ax.parked }
    }

    /** No window to act on: one the model may not use, or none yet. */
    private fun away() = if (ax.barred) Reply.FAILED else Reply.STALE

    /** Joyride's own notification is only for the user. Whatever was asked, nobody may have touched the screen since. */
    private suspend fun mine(seen: Scene, at: PointF) = when {
        controls?.holds(at) == true -> Reply.FAILED
        scene?.target?.app == "com.android.systemui" && withContext(hands) { ax.own(at.x.toInt(), at.y.toInt()) } -> Reply.FAILED
        seen.chain != chain -> Reply.STALE
        else -> null
    }

    private fun cells() = minOf(w.toFloat() / screen.width(), h.toFloat() / screen.height()) / Grid.SIZE
    private fun around(scale: Float) = maxOf(2, (20 * resources.displayMetrics.density * scale).toInt())

    /** Whether the window under a point is still the one in the picture. */
    private fun same(seen: SkydiveWindows.Target, here: SkydiveWindows.Target, at: PointF): Boolean {
        fun SkydiveWindows.Target.at() = if (panes.isEmpty()) id to app else pane(at.x, at.y)?.let { it.id to it.app }
        val then = seen.at()
        return then == here.at() && (then != null || seen.beside(here)) // Neither half has the bar between them.
    }

    /** How the place looks now, against the picture. @param lit see [lit] */
    private fun like(shot: Shot?, at: PointF, lit: Long = lit(at), scale: Float = cells()) = if (shot == null) Spot.UNKNOWN else
        shots.compare(shot, (at.x * scale).toInt(), (at.y * scale).toInt(), around(scale), lit, (half(lately, at) ?: whole).part)
    /** When the control at this place was pressed, or 0. Only that one lights up. */
    private fun lit(at: PointF) = (half(lately, at) ?: whole).let { area ->
        if (area.tapped?.let { abs(it.x - at.x) < 40 * density && abs(it.y - at.y) < 40 * density } == true) area.inputAt else 0 }

    /** The half of the screen the keys are meant for: the one the model points at, or else the one with the focus. */
    private fun own(side: Int) = lately?.let { target -> if (side in target.panes.indices) side else target.panes.indexOfFirst { it.id == target.id } } ?: -1

    /** Whether a press still lands on what the picture shows.
     * @param ask when it can soon go down. Asking Android takes a while.
     * @param still right before it does, on the thread of the fingers. A look at the picture takes next to no time. */
    private class Fit(val ask: suspend () -> Boolean, val still: () -> Boolean)

    /** @param front what was in front when it was decided. @param looked how the place looked then
     * @param again it is the second of two quick ones, and the first may have changed the look */
    private fun fits(seen: Scene, shot: Shot?, front: SkydiveWindows.Target, side: Int, at: PointF, looked: Glance, again: Boolean = false): Fit {
        // When this is asked, the press that is about to come has been noted already.
        val lit = lit(at)
        val scale = cells()
        val since = now()
        val split = front.panes.getOrNull(side) != null
        // It has waited for the other half, and its own pointer lies on the place by now. What lies around it tells.
        fun same() = looked.spot == Spot.SAME && !shots.stirred(looked.grid, (at.x * scale).toInt(), (at.y * scale).toInt(), 2 * around(scale), (half(lately, at) ?: whole).part)
        val blinded = blinded
        val still = {
            seen.chain == chain && this.blinded == blinded && (scene != null || halves.isNotEmpty() && !ax.barred) &&
                // The second one is no longer quick when it had to wait for the other half.
                if (again && (!split || now() - since < AGAIN_MS)) twice(seen, shot, at, scale) == null
                else like(shot, at, lit, scale).let { it == looked.spot || if (split) it == Spot.SAME || it == Spot.UNKNOWN && same() else it != Spot.CHANGED }
        }
        return Fit({ (front.panes.isEmpty() || withContext(hands) { ax.reaches(front, side, at.x.toInt(), at.y.toInt(), seen.target.keyboard != null) }) &&
            (again || peer?.caughtUp() != false) && still() }, still)
    }

    /** What a finger goes down on. @param page whether it is a web page, if anybody has asked yet */
    private fun ground(at: PointF, side: Int, page: Boolean? = null) = SkydiveGesture.Ground(if (side < 0) false else page) { tell ->
        scope.launch(hands) { runCatching { ax.page(at.x.toInt(), at.y.toInt()) }.getOrNull()?.let(tell) }
    }

    /** Asked when a stroke has its turn: whether the finger still lands in this half. The other one may have changed that in
     * the meantime, or the app sends the keyboard away as it scrolls, and both halves move.
     * @param front what was in front when it was decided */
    private fun lands(side: Int, front: SkydiveWindows.Target): suspend (Float, Float) -> Boolean {
        val chain = chain
        val blinded = blinded
        // On a whole screen it goes to whatever is there, but not on to what comes up in the meantime.
        var first: Int? = null
        fun stays(top: Int?) = top != null && top == (first ?: top).also { first = it }
        return { x, y -> val led = now() - (halves.getOrNull(side) ?: whole).ledAt < OWN_MS
            withContext(hands) { if (front.panes.isEmpty()) stays(ax.top(front, x.toInt(), y.toInt(), led)) else ax.reaches(front, side, x.toInt(), y.toInt(), false, message = false, led = led) } &&
            this.chain == chain && this.blinded == blinded && (scene != null || halves.isNotEmpty() && !ax.barred) }
    }

    /** What scrolls around a place, without what the keyboard covers. */
    private suspend fun free(x: Float, y: Float, side: Int, front: SkydiveWindows.Target): SkydiveWindows.Scroll {
        val top = withContext(hands) { ax.keyboardTop() }
        val under = scrollable(x, y)
        val area = under.area
        return SkydiveWindows.Scroll(within(if (top == null) area else Rect(area ?: screen).apply { bottom = minOf(bottom, top) }.takeIf { it.height() > 0 } ?: area,
            home(side, front)), under.page)
    }

    private fun home(side: Int, front: SkydiveWindows.Target) =
        (front.panes.getOrNull(side) ?: front.panes.firstOrNull { it.id == front.id })?.box ?: screen

    /** Keep a finger off the bar between two halves. */
    private fun within(area: Rect?, home: Rect): Rect? {
        if (home === screen) return area
        val bar = (28 * density).toInt()
        val free = Rect(if (home.left > screen.left) home.left + bar else home.left, if (home.top > screen.top) home.top + bar else home.top,
            if (home.right < screen.right) home.right - bar else home.right, if (home.bottom < screen.bottom) home.bottom - bar else home.bottom)
        if (area != null) free.intersect(area)
        return free
    }

    /** A field that is pressed brings up the keyboard, and a press in the other half sends it away. Either moves both
     * halves, and a busy phone loses track of them when a touch comes in between. Nobody touches them until it is over.
     * @param side the half that was pressed. The other one may show a film. @param began when the press began */
    private suspend fun keys(side: Int, come: Boolean, cross: Boolean, began: Long) {
        val since = now()
        var over = false
        while (now() - since < 2_000) {
            delay(30)
            val started = come && ax.inputStartedAt >= began
            // The keyboard of the other half is still there when its field in this half is pressed.
            over = over || (withContext(hands) { ax.keyboardTop() } != null) == come && (started || !come || !cross)
            // Some fields bring no keyboard. One that Android has connected to its field is on its way, and one whose
            // window has lost the focus is about to go.
            val most = if (started || !come && focusAt >= began) 1_500 else 600
            val waited = now() - since
            if (now() - maxOf(since, (halves.getOrNull(side) ?: whole).part.changedAt) >= 120 && (over && (waited >= 300 || !cross) || waited > most)) return
        }
    }

    /** Both halves were touched, and the keys are for the one that did not keep the focus. Give it back.
     * @return null when the focus is where it should be, DONE once it is, STALE when it cannot go there. */
    private suspend fun turnTo(side: Int, sight: Sight): Reply? {
        val target = sight.front ?: return null
        val meant = target.panes.getOrNull(side) ?: return null
        val area = halves.getOrNull(side)
        // Nobody has it while the other half goes from page to page.
        if (meant.id == target.id || target.id >= 0 && target.panes.none { it.id == target.id }) return null
        // The keyboard comes with it.
        area?.moves = true
        area?.turnedAt = now()
        suspend fun there(): Boolean {
            val end = now() + 1_000
            while (sight.front?.let { it.panes.getOrNull(side)?.id == it.id } != true) { if (now() > end) return false; delay(10); sight.look() }
            return true
        }
        withContext(hands) { ax.turn(meant.id) }?.let { turn ->
            if (gesture!!.turn(side) { now -> now(); withContext(hands) { turn() }; Reply.DONE } != Reply.DONE) return Reply.STALE
            if (there()) return Reply.DONE
        }
        // Another touch on the same field does no harm. Anywhere else it might.
        val field = area?.tapped ?: return Reply.STALE
        // Both may have moved since, and what is there now is in the other half.
        val front = sight.front?.takeIf { it.side(field.x, field.y) == side } ?: return Reply.STALE
        if (!withContext(hands) { ax.editable(field.x.toInt(), field.y.toInt()) }) return Reply.STALE
        val lands = lands(side, front)
        input(field, side = side) { gesture!!.tap(side, field.x, field.y, false, ground(field, side)) { lands(field.x, field.y) } }.let { if (it != Reply.DONE) return it }
        return if (there()) Reply.DONE else Reply.STALE
    }

    /** Android tells of a new focus some pictures before its own keys follow it. Until they do, Back closes what is in
     * the window before, on a split screen the other app.
     * @param side the half it is for. @param called when the focus was last called to the other one. */
    private suspend fun followed(seen: Scene, side: Int, called: Long) {
        var last = now()
        var lost = 0L
        while (true) {
            lost = minOf(1_000L, lost + maxOf(0L, now() - last - 40))
            last = now()
            if (last - maxOf(focusAt, backAt, if (halves.isEmpty()) 0 else (halves.getOrNull(side) ?: whole).let { maxOf(called, it.inputEnd, it.turnedAt) }) - lost >= FOLLOW_MS) break
            delay(20)
        }
        check(seen, null)
    }

    /** The second of two quick taps does not wait for the first to show, but never lands on something new. */
    private fun twice(seen: Scene, shot: Shot?, at: PointF, scale: Float = cells()): Reply? {
        val here = if (halves.isEmpty() || ax.barred) scene?.target else lately
        return if (seen.chain == chain && here != null && same(seen.target, here, at) && (shot == null ||
                shots.lit(shot, (at.x * scale).toInt(), (at.y * scale).toInt(), around(scale)))) null else Reply.STALE
    }

    /** @return null when the place still looks as it did in the picture, otherwise the refusal. */
    // Taken before the model's own last input showed. Its next picture may already be another page.
    private fun owed(seen: Scene, shot: Shot?, at: PointF): Boolean {
        val area = half(seen.target, at) ?: whole
        return shot == null || shot.at < area.inputEnd || now() - area.inputEnd < area.part.patience + 400 && !area.part.answered(shot)
    }

    /** @param mine see [owed]
     * @param again whether the place is looked at once more right before the touch */
    private suspend fun standing(seen: Scene, shot: Shot?, at: PointF, mine: Boolean, glance: Glance, again: Boolean = false): Reply? {
        if (seen.chain != chain) return Reply.STALE
        controls?.unveil(at)
        val area = half(seen.target, at) ?: whole
        val part = area.part
        if (mine) {
            // The model's own last input may still be changing the screen. Once it has, and the screen
            // rests, go on. An app that shows nothing yet may only be slow, so give it longer.
            var last = now()
            var lost = 0L
            while (true) {
                // A phone too busy to come back here in time keeps the app waiting too. That time does not count.
                lost = minOf(2_000L, lost + maxOf(0L, now() - last - 40))
                // Whether the app has answered shows only in what the display shows now.
                if (peer?.caughtUp() == false) return Reply.STALE
                last = now()
                val since = last - area.inputEnd - lost
                if (since >= part.patience + 400 || since >= (if (part.answered()) 280 else part.patience) && now() - part.changedAt >= 90) break
                delay(20)
            }
        }
        if (mine) check(seen, at)
        val here = front(seen, at, glance) ?: return away()
        if (!same(seen.target, here.target, at)) return Reply.STALE
        fun glimpse(): Spot { glance.grid = shots.latest?.grid; return like(shot, at) }
        var spot = glimpse()
        // What has changed may have changed back by now.
        if (!again || spot != Spot.SAME) { if (peer?.caughtUp() == false) return Reply.STALE; spot = glimpse() }
        // The focus going to the other half of a split screen changes nothing here.
        val strict = mine || here.id != seen.id && (area === whole || here.target.pane(at.x, at.y) != seen.target.pane(at.x, at.y))
        // Joyride's own cursor is on its way out of the picture.
        val end = now() + 300
        while (strict && shot != null && spot == Spot.UNKNOWN && now() < end) { delay(20); spot = glimpse() }
        glance.spot = spot
        if (seen.chain != chain) return Reply.STALE
        return when (spot) {
            Spot.SAME -> null
            Spot.CHANGED -> Reply.STALE
            Spot.MOVING, Spot.UNKNOWN -> if (strict) Reply.STALE else null
        }
    }

    /** Whether the keyboard has come to the field with the focus. If it has not, the text goes to the one before. */
    private fun joined(target: SkydiveWindows.Target, area: Area): Boolean {
        if (area.served.let { it != null && it.first == target.editor && it.second == ax.inputChangedAt }) return true
        // On a split screen it goes back and forth between the halves. It says which app it is in, but both can show the same one.
        val split = target.panes.isNotEmpty()
        val twins = target.panes.count { it.app == target.app } > 1
        if (split && ax.inputMethod?.currentInputEditorInfo?.packageName != target.app) return false
        if (target.editor == area.leaving && (!split || !twins && ax.inputChangedAt < area.movedAt)) return true
        // It joins a new field a few times over. Wait until it stays.
        return ax.inputStartedAt >= (if (twins) maxOf(area.movedAt, area.turnedAt) else area.movedAt) && now() - ax.inputStartedAt > 60
    }

    /** Whether the page that the model wants to leave has gone from this half by itself. Its last one may have closed the app, and then the
     * other one has the whole screen. */
    private fun gone(seen: Scene, shot: Shot?, meant: Int): Boolean {
        val then = seen.target.panes.getOrNull(meant) ?: return false
        val front = scene?.target ?: return false
        if (front.panes.isEmpty()) return seen.target.panes.getOrNull(1 - meant)?.let { it.id == front.id || it.app == front.app && it.app != then.app } == true
        return front.panes.getOrNull(meant)?.app != then.app && (halves.getOrNull(meant)?.inputAt ?: 0) <= (shot?.at ?: 0)
    }

    /** Whether the keys would go to the other half. Android gives them to whatever opens there, at any time. */
    private fun elsewhere(front: SkydiveWindows.Target, meant: Int) = front.panes.getOrNull(meant).let { it != null && it.id != front.id }

    /** Whether the model has seen what its click did, and still wants to type. */
    private fun shown(shot: Shot?, area: Area) = shot != null && shot.at > area.inputEnd + SEEN_MS

    /** The field to type into. A click or Tab that came before may still be moving the focus. */
    private suspend fun editor(shot: Shot?, area: Area, meant: Int, sight: Sight): SkydiveWindows.Target? {
        val began = now()
        var turns = 0
        val shown = shown(shot, area)
        while (true) {
            val target = sight.front
            if (target != null && elsewhere(target, meant)) {
                if (++turns > TURNS) return target
                if (turnTo(meant, sight).let { it == null || it == Reply.DONE }) continue
                return target
            }
            val since = now() - maxOf(area.inputEnd, area.turnedAt)
            val joined = target != null && joined(target, area)
            if (target != null && (target.editor != null || target.input != null)) {
                val there = area.aim?.let { point -> target.editor?.let { node ->
                    Rect().also(node::getBoundsInScreen).apply { inset(-(24 * density).toInt(), -(24 * density).toInt()) }
                        .contains(point.x.toInt(), point.y.toInt()) } } == true
                val moved = there || target.editor != area.leaving
                // The click did not land on a field. The text was not meant for the one before.
                if (area.moves && !moved && !shown && area.aim != null && since > 700) return null
                if (!area.moves || moved && joined || since > 700) {
                    if (area.moves) area.keyboard = joined
                    if (area.keyboard) area.served = target.editor to ax.inputChangedAt
                    area.moves = false
                    return target
                }
            } else {
                val typing = target?.let { withContext(hands) { ax.typing(it) } }
                // A key follows a field the user or an earlier step opened. Its node may still be on the way.
                if (typing != null && now() - began > 150 && (!area.moves || joined || since > 600)) {
                    area.keyboard = true
                    area.moves = false
                    return typing
                }
                if (typing == null && (!area.moves || since > 1_500)) return null
                if (now() - began > 2_500) return null
            }
            delay(25)
            sight.look()
        }
    }

    private suspend fun scrollable(x: Float, y: Float) = withContext(hands) { ax.scrollable(x.toInt(), y.toInt()) }

    private suspend fun wheel(share: Float, side: Int, sight: Sight): Reply {
        val front = sight.front ?: (back() ?: return Reply.STALE).target
        val own = own(side)
        val home = home(own, front)
        val free = free(home.exactCenterX(), home.exactCenterY(), own, front)
        val area = free.area
        val middle = PointF(home.exactCenterX(), (area ?: home).exactCenterY())
        val height = (area ?: home).height()
        return input(null, middle, own, leads = false) { gesture!!.scroll(own, middle.x, middle.y, 0f, -share * height, area, free.page, gesture!!.Coming(-1), lands(own, front)) }
    }
    private suspend fun page(down: Boolean, side: Int, sight: Sight) = wheel(if (down) .8f else -.8f, side, sight)

    /** Until the app has stopped moving. The slower its pictures come, the longer one must look. */
    private suspend fun settle(since: Long, end: Long, part: Shots.Part) {
        var last = part.changedAt
        var gap = 150L
        while (now() < end && now() - last < (gap * 2).coerceAtMost(600)) {
            delay(20)
            val at = part.changedAt
            if (at != last && last > since) gap = maxOf(gap, at - last)
            last = at
        }
    }

    private suspend fun edge(down: Boolean, side: Int, sight: Sight): Reply {
        val front = sight.front ?: (back() ?: return Reply.STALE).target
        val end = now() + 5_000
        val own = own(side)
        val home = home(own, front)
        val middle = PointF(home.exactCenterX(), home.exactCenterY())
        val free = free(middle.x, middle.y, own, front)
        val part = (halves.getOrNull(own) ?: whole).part
        val lands = lands(own, front)
        return input(null, middle, own, leads = false) {
            var flings = 1
            var quiet = 0
            do {
                val before = shots.latest?.grid
                val began = now()
                repeat(flings) {
                    if (it > 0) delay(120)
                    gesture!!.fling(own, down, free.area, free.page, lands).let { if (it != Reply.DONE) return@input it }
                }
                // A busy phone shows the first movement late.
                while (part.changedAt <= began + 90 && now() < began + LATE_MS) delay(20)
                settle(began, end, part)
                // At its end a page only stretches, and comes back to the same picture. One that
                // did not even stretch is asked again.
                if (part.still(before) && (part.changedAt > began + 90 || ++quiet == 2)) break
                // A movement that ran its full length has a long way to go. Several strokes add up.
                flings = if (part.changedAt > began + 900) 3 else 1
            } while (now() < end)
            Reply.DONE
        }
    }

    fun end(reason: String? = null, timedOut: Boolean = false, accessDenied: Boolean = false) {
        if (active !== this) return
        current.value = null
        controls?.park?.record?.let(CallRecord::add)
        CallRecord.add("Ended${if (reason == null) "" else ": $reason"}. $count pictures, at most $peak in a second")
        CallRecord.end(this)
        val last = scene?.target
        ax.clearBinding()
        ax.unhush(last = true)
        generation = -1
        main.removeCallbacksAndMessages(null)
        val left = controls
        if (gesture == null) left?.lingers = false else gesture?.close { left?.unwatch() }
        scope.cancel()
        if (android.os.Process.getThreadPriority(android.os.Process.myTid()) == android.os.Process.THREAD_PRIORITY_DISPLAY)
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
        eyes.close()
        hands.close()
        places.close()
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
