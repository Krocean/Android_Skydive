package inc.`fun`.joyride

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource
import java.util.Locale

/** Some tests read the English texts. The app speaks the phone's language, so ask for English while they run. */
class English : ExternalResource() {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun speak(locales: LocaleList) {
        app.getSystemService(LocaleManager::class.java).applicationLocales = locales
        // Activities and services hear of it a moment later.
        SystemClock.sleep(1000)
    }
    override fun before() = speak(LocaleList(Locale.US))
    override fun after() = speak(LocaleList.getEmptyLocaleList())

    companion object {
        val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext.let {
            it.createConfigurationContext(Configuration(it.resources.configuration).apply { setLocale(Locale.US) })
        }
    }
}
