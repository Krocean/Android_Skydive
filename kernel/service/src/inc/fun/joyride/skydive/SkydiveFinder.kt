package inc.`fun`.joyride.skydive

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import inc.`fun`.joyride.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** Finds apps by the name people say, in the phone's language or in English. */
internal object AppNames {
    class App(val label: String, val english: String, val component: ComponentName?)
    private const val INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"

    // One app has a different name on every phone, and people use yet another. Only asked when no name fits.
    // A line that names one product comes before the line for its kind.
    private val SAME = """
        크롬, 구글 크롬, chrome, google chrome
        구글 포토, 포토, google photos
        구글 지도, 구글 맵, google maps
        구글 캘린더, google calendar
        지메일, gmail
        구글 킵, 킵, keep, google keep, keep notes
        유튜브, youtube
        유튜브 뮤직, youtube music
        오토프렌드, autofriend, auto friend
        카카오톡, 카톡, kakaotalk
        인스타그램, 인스타, instagram
        페이스북, facebook
        넷플릭스, netflix
        네이버, naver
        텔레그램, telegram
        디스코드, discord
        쓰레드, 스레드, threads
        틱톡, tiktok
        파파고, papago
        드라이브, 구글 드라이브, drive, google drive
        번역, 구글 번역, translate, google translate, 파파고, papago
        연락처, 주소록, contacts, address book, people
        전화, 통화, 다이얼, phone, dialer
        메시지, 문자, 문자 메시지, messages, sms, text messages
        설정, 환경설정, 세팅, settings, system settings, preferences
        갤러리, 사진, 사진첩, 앨범, gallery, photos, google photos
        카메라, 사진기, camera
        인터넷, 삼성 인터넷, 브라우저, 웹 브라우저, internet, samsung internet, browser, web browser, chrome
        시계, 알람, 타이머, 스톱워치, 세계 시각, clock, alarm, alarms, timer, stopwatch
        계산기, calculator
        캘린더, 달력, 일정, calendar, google calendar
        메모, 메모장, 노트, 삼성 노트, notes, memo, samsung notes, notepad, google keep, keep notes
        내 파일, 파일, 파일 관리자, 파일 탐색기, 탐색기, my files, files, file manager, files by google, file explorer, finder
        이메일, 메일, 삼성 이메일, email, mail, samsung email, gmail
        지도, 맵, maps, google maps
        플레이스토어, play 스토어, 구글 플레이, 앱 스토어, play store, google play, google play store, app store
        음성 녹음, 녹음기, 녹음, voice recorder, recorder, voice memos
        날씨, weather
        삼성 헬스, 헬스, 건강, samsung health, health
        삼성 월렛, 삼성페이, 월렛, 지갑, samsung wallet, samsung pay, wallet
        리마인더, 미리 알림, 할 일, reminder, reminders, tasks, to do
    """.trimIndent().lines().map { line -> line.split(',').map(::plain) }

    fun plain(value: String) = value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
    fun initials(value: String) = value.map { if (it in '가'..'힣') INITIALS[(it - '가') / 588] else it }.joinToString("")

    private fun rank(query: String, name: String): Int {
        val plain = plain(name)
        return when {
            plain.isEmpty() -> 0
            plain == query -> 5
            plain.startsWith(query) -> 4
            name.lowercase(Locale.ROOT).split(' ', '-', '.').any { plain(it).startsWith(query) } -> 3
            query.length > 1 && query in plain -> 2
            query.length > 1 && query.all { it in INITIALS } && query in plain(initials(name)) -> 1
            // "YouTube app" and "Samsung Notes 앱" still name one app.
            plain.length > 1 && query.startsWith(plain) && query.removePrefix(plain) in setOf("app", "앱") -> 4
            else -> 0
        }
    }

    fun find(apps: List<App>, text: String, most: Int = 5): List<App> {
        val query = plain(text)
        if (query.isEmpty()) return emptyList()
        return apps.map { it to maxOf(rank(query, it.label), rank(query, it.english)) }.filter { it.second > 0 }
            .sortedWith(compareBy({ -it.second }, { it.first.label.length }, { it.first.label })).take(most).map { it.first }
            .ifEmpty { byAnotherName(apps, query).take(most) }
    }

    /** "Maps + Notes" names two apps to open side by side, "+ Notes" one to open beside the app that is there.
     * An app whose own name has a plus in it is still one app. */
    fun pair(apps: List<App>, text: String): Pair<App?, App>? {
        val whole = text.trim()
        if (apps.any { it.label.trim().equals(whole, true) || it.english.trim().equals(whole, true) }) return null
        if (whole.startsWith('+')) return find(apps, whole.drop(1), 1).firstOrNull()?.let { null to it }
        val names = whole.split(Regex("\\s\\+\\s")).takeIf { it.size == 2 } ?: whole.split('+').takeIf { it.size == 2 } ?: return null
        val (first, second) = names.map { find(apps, it, 1).firstOrNull() ?: return null }
        return first to second
    }

    private fun byAnotherName(apps: List<App>, query: String): List<App> {
        val name = query.removeSuffix("앱").removeSuffix("app")
        return SAME.asSequence().filter { query in it || name in it }
            .map { names -> names.flatMap { apps.filter { app -> plain(app.label) == it || plain(app.english) == it } }.distinct() }
            .firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    /** An address typed where a Mac would open it. */
    fun address(text: String): String? {
        val value = text.trim()
        if (value.any { it.isWhitespace() } || '.' !in value) return null
        if (Regex("(?i)https?://.+").matches(value)) return value
        return "https://$value".takeIf { Regex("(?i)[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,}([:/?#].*)?").matches(value) }
    }

    fun load(context: Context): List<App> {
        val english = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val launcher = context.getSystemService(LauncherApps::class.java)
        return launcher.getActivityList(null, Process.myUserHandle()).filter { it.componentName.packageName != context.packageName }.map {
            val label = it.label.toString()
            val other = runCatching {
                val app = context.createPackageContext(it.componentName.packageName, 0).createConfigurationContext(english)
                val id = it.activityInfo.labelRes.takeIf { id -> id != 0 } ?: it.applicationInfo.labelRes
                if (id == 0) label else app.resources.getString(id)
            }.getOrDefault(label)
            App(label, other, it.componentName)
        }
    }
}

/** The model opens apps the way it does on a desktop: the search shortcut, a name, Return. Sent together they
 * open the app and nothing else is seen. The list only appears when the model stops to look at it. */
internal class SkydiveFinder(private val context: Context, private val touched: (at: Long) -> Unit,
    private val restyle: (String) -> Boolean = { false }, private val shown: (View?) -> Unit) {
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()
    @Volatile private var apps: List<AppNames.App> = emptyList()
    private var query = ""
    private var found: List<AppNames.App> = emptyList()
    private var panel: LinearLayout? = null
    val open get() = panel != null
    fun contains(point: android.graphics.PointF): Boolean {
        val view = panel ?: return false
        val at = IntArray(2).also(view::getLocationOnScreen)
        return point.x.toInt() in at[0]..at[0] + view.width && point.y.toInt() in at[1]..at[1] + view.height
    }
    private val timer = android.os.Handler(android.os.Looper.getMainLooper())
    private val expiry = Runnable { close() }
    private var visible = false
    private val appear = Runnable { panel?.let { visible = true; draw(it); shown(it) } }

    /** Read the names ahead of time, away from the main thread. */
    fun prepare() { if (apps.isEmpty()) apps = runCatching { AppNames.load(context) }.getOrDefault(emptyList()) }

    fun show() {
        query = ""
        selected = false
        val view = panel ?: object : LinearLayout(context) {
            // A real finger stops the model, here as anywhere. Injected touches carry no device.
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (event.deviceId > 0 && event.actionMasked == android.view.MotionEvent.ACTION_DOWN) touched(event.eventTime)
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xf5101012.toInt())
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }.also { panel = it }
        draw(view)
    }

    fun close() {
        if (panel == null) return
        timer.removeCallbacksAndMessages(null)
        panel = null
        if (visible) shown(null)
        visible = false
    }

    private var places: SplitScreen? = null
    private var scope: CoroutineScope? = null
    fun opens(scope: CoroutineScope, places: SplitScreen) { this.scope = scope; this.places = places }

    suspend fun type(text: String): Boolean {
        val view = panel ?: return false
        if (selected) query = ""
        selected = false
        if ('\n' in text) { query += text.substringBefore('\n'); draw(view); return enter() }
        query += text
        draw(view)
        return true
    }

    suspend fun key(key: String): Reply {
        val view = panel ?: return Reply.FAILED
        when (key) {
            "back" -> { close(); return Reply.DONE }
            "enter" -> return if (enter()) Reply.DONE else Reply.FAILED
            "space" -> query += " "
            "backspace", "delete" -> { query = if (selected) "" else query.dropLast(1); selected = false }
            "ctrl+a" -> return Reply.DONE.also { selected = true }
            else -> return Reply.FAILED
        }
        draw(view)
        return Reply.DONE
    }
    private var selected = false

    private suspend fun enter(): Boolean {
        CursorWords.wish(query)?.let { if (restyle(it)) { close(); return true } }
        AppNames.pair(apps, query)?.let { (first, second) ->
            close()
            return places?.both(first?.component, second.component ?: return false) == true
        }
        val first = found.firstOrNull()
        return if (first != null) launch(first) else elsewhere()
    }

    private suspend fun launch(app: AppNames.App): Boolean {
        close()
        return places?.alone(app.component ?: return false) == true
    }

    // Nothing on the phone has this name. Open it as an address, or hand it to the phone's own search.
    private fun elsewhere(): Boolean {
        if (query.isBlank()) return false
        val address = AppNames.address(query)
        val intent = if (address != null) Intent(Intent.ACTION_VIEW, Uri.parse(address))
            else Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query.trim())
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            close()
            true
        } catch (_: ActivityNotFoundException) { false }
    }

    private fun draw(view: LinearLayout) {
        found = AppNames.find(apps, query, MOST)
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed(expiry, IDLE_MS)
        if (!visible) { timer.postDelayed(appear, PAUSE_MS); return }
        view.removeAllViews()
        view.addView(TextView(context).apply {
            text = if (query.isEmpty()) context.getString(R.string.finder_hint) else "$query▏"
            textSize = 14f
            setTextColor(if (query.isEmpty()) 0xffa6a6b0.toInt() else Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(36)
            setPadding(dp(8), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // What Return would do, in the order it looks for it.
        val style = CursorWords.wish(query)?.let { CursorWords.read(it, CursorStyle.of(context), CursorStyle.hasOwn(context)) }
        val pair = if (style == null) AppNames.pair(apps, query) else null
        if (style != null) view.addView(row(context.getString(R.string.finder_cursor),
            android.graphics.drawable.BitmapDrawable(context.resources, style.picture(context, dp(24))), true) { scope?.launch { enter() } })
        else if (pair != null) view.addView(row(context.getString(R.string.finder_pair,
            listOfNotNull(pair.first?.label, pair.second.label).joinToString(" + ")), null, true) { scope?.launch { enter() } })
        else found.forEachIndexed { i, app -> view.addView(row(app.label, app.component?.let {
            runCatching { context.packageManager.getActivityIcon(it) }.getOrNull() }, i == 0) { scope?.launch { launch(app) } }) }
        if (style == null && pair == null && found.isEmpty() && query.isNotBlank()) {
            val address = AppNames.address(query)
            view.addView(row(if (address != null) context.getString(R.string.finder_open, query.trim())
                else context.getString(R.string.finder_web, query.trim()), null, true) { elsewhere() })
        }
    }

    private fun row(label: String, icon: android.graphics.drawable.Drawable?, first: Boolean, tapped: () -> Unit) =
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            if (first) background = GradientDrawable().apply { setColor(0xff2a2a33.toInt()); cornerRadius = dp(8).toFloat() }
            if (icon != null) addView(ImageView(context).apply { setImageDrawable(icon) },
                LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) })
            addView(TextView(context).apply {
                text = label
                textSize = 13f
                maxLines = 2
                setTextColor(Color.WHITE)
            })
            setOnClickListener { tapped() }
        }

    private companion object {
        const val IDLE_MS = 20_000L
        /** Longer than the steps of one batch are apart. */
        const val PAUSE_MS = 700L
        const val MOST = 3
    }
}
