package com.defense.antibomber.ui.dashboard

import android.app.Application
import android.content.Context
import android.os.Build
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.defense.antibomber.ui.theme.AntiBomberTheme
import com.defense.antibomber.ui.theme.AntiBomberThemeMode
import org.fossify.messages.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThemeAndLocalizationTest {

    private lateinit var context: Context
    private var previousNightMode: Int = AppCompatDelegate.MODE_NIGHT_UNSPECIFIED

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        previousNightMode = AppCompatDelegate.getDefaultNightMode()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(previousNightMode)
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    @Config(qualifiers = "en")
    fun defaultStringsHaveNoCyrillicAndReturnEnglishResources() {
        val defaultXml = resolveResFile("values/antibomber_strings.xml")
        val rawContent = defaultXml.readText(Charsets.UTF_8)
        assertFalse(
            "Default values/antibomber_strings.xml must not contain Cyrillic characters",
            CYRILLIC_REGEX.containsMatchIn(rawContent),
        )

        val res = context.resources
        assertEquals("AntiBomber", res.getString(R.string.ab_app_name))
        assertEquals("Quick setup", res.getString(R.string.ab_onboarding_title))
        assertEquals("2 of 4", res.getString(R.string.ab_onboarding_progress, COUNT_FEW, COUNT_TOTAL))
        assertEquals("Today", res.getString(R.string.ab_stats_today))
        assertEquals("Total", res.getString(R.string.ab_stats_total))
        assertEquals("In quarantine", res.getString(R.string.ab_stats_quarantined))
        assertEquals("Diagnostic report", res.getString(R.string.ab_diagnostics_report))
        assertEquals("Theme", res.getString(R.string.ab_theme_title))
        assertEquals("All", res.getString(R.string.ab_log_filter_all))
        assertEquals("Undo", res.getString(R.string.ab_action_undo))
        assertEquals("Normalized", res.getString(R.string.ab_sender_check_normalized_label))
        assertEquals(
            "8 (999) → +7999",
            res.getString(R.string.ab_sender_check_normalized_arrow, "8 (999)", "+7999"),
        )
        assertEquals("1 event", res.getQuantityString(R.plurals.ab_filter_count, 1, 1))
        assertEquals("5 events", res.getQuantityString(R.plurals.ab_filter_count, COUNT_MANY, COUNT_MANY))
    }

    @Test
    fun russianStringsMirrorDefaultKeysAndPlaceholders() {
        val defaultParsed = parseResourceFile(resolveResFile("values/antibomber_strings.xml"))
        val russianParsed = parseResourceFile(resolveResFile("values-ru/antibomber_strings.xml"))

        assertEquals(
            "values-ru must define the exact same <string> keys as default values",
            defaultParsed.strings.keys,
            russianParsed.strings.keys,
        )
        assertEquals(
            "values-ru must define the exact same <plurals> keys as default values",
            defaultParsed.plurals,
            russianParsed.plurals,
        )
        assertEquals(
            "values-ru must define the exact same <string-array> keys as default values",
            defaultParsed.stringArrays,
            russianParsed.stringArrays,
        )

        defaultParsed.strings.forEach { (key, enValue) ->
            val ruValue = russianParsed.strings.getValue(key)
            assertEquals(
                "Format specifiers mismatch for string '$key'",
                extractPlaceholders(enValue),
                extractPlaceholders(ruValue),
            )
        }
    }

    @Test
    @Config(qualifiers = "ru")
    fun russianLocaleReturnsRussianStringsAndPlurals() {
        val res = context.resources
        assertEquals("Антибомбер", res.getString(R.string.ab_app_name))
        assertEquals("Первичная настройка", res.getString(R.string.ab_onboarding_title))
        assertEquals("2 из 4", res.getString(R.string.ab_onboarding_progress, COUNT_FEW, COUNT_TOTAL))
        assertEquals("Сегодня", res.getString(R.string.ab_stats_today))
        assertEquals("Всего", res.getString(R.string.ab_stats_total))
        assertEquals("В карантине", res.getString(R.string.ab_stats_quarantined))
        assertEquals("Диагностический отчёт", res.getString(R.string.ab_diagnostics_report))
        assertEquals("Тема оформления", res.getString(R.string.ab_theme_title))
        assertEquals("Все", res.getString(R.string.ab_log_filter_all))
        assertEquals("Перехвачено", res.getString(R.string.ab_log_filter_intercepted))
        assertEquals("Тихо", res.getString(R.string.ab_log_filter_silenced))
        assertEquals("Удалено", res.getString(R.string.ab_log_filter_discarded))
        assertEquals("Восстановлено", res.getString(R.string.ab_log_filter_restored))
        assertEquals("Отменить", res.getString(R.string.ab_action_undo))
        assertEquals("Нормализованный вид", res.getString(R.string.ab_sender_check_normalized_label))
        assertEquals("1 срабатывание", res.getQuantityString(R.plurals.ab_filter_count, 1, 1))
        assertEquals("2 срабатывания", res.getQuantityString(R.plurals.ab_filter_count, COUNT_FEW, COUNT_FEW))
        assertEquals("5 срабатываний", res.getQuantityString(R.plurals.ab_filter_count, COUNT_MANY, COUNT_MANY))
    }

    @Test
    fun themeModeMappingAndApplyUpdateNightModeSafely() {
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberThemeMode.fromStorageValue("system"))
        assertEquals(AntiBomberThemeMode.LIGHT, AntiBomberThemeMode.fromStorageValue("light"))
        assertEquals(AntiBomberThemeMode.DARK, AntiBomberThemeMode.fromStorageValue("dark"))
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberThemeMode.fromStorageValue(null))
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberThemeMode.fromStorageValue("unexpected"))

        AntiBomberTheme.apply(AntiBomberThemeMode.LIGHT)
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode())
        // Re-applying the active mode is a safe no-op.
        AntiBomberTheme.apply(AntiBomberThemeMode.LIGHT)
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode())

        AntiBomberTheme.apply(AntiBomberThemeMode.DARK)
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())

        AntiBomberTheme.apply(AntiBomberThemeMode.SYSTEM)
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.getDefaultNightMode())

        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(AntiBomberRepository.KEY_THEME_MODE, AntiBomberRepository.THEME_MODE_DARK)
            .commit()
        AntiBomberTheme.applySaved(context)
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
    }

    @Test
    fun insetsApplyPaddingWithoutAccumulatingOnRepeatedDispatch() {
        val view = View(context).apply {
            setPadding(INITIAL_LEFT, INITIAL_TOP, INITIAL_RIGHT, INITIAL_BOTTOM)
        }
        AntiBomberInsets.applyAllInsets(view)

        val insets = WindowInsetsCompat.Builder()
            .setInsets(
                WindowInsetsCompat.Type.systemBars(),
                Insets.of(INSET_LEFT, INSET_TOP, INSET_RIGHT, INSET_BOTTOM),
            )
            .setInsets(
                WindowInsetsCompat.Type.ime(),
                Insets.of(0, 0, 0, INSET_IME_BOTTOM),
            )
            .build()

        ViewCompat.dispatchApplyWindowInsets(view, insets)
        ViewCompat.dispatchApplyWindowInsets(view, insets)
        ViewCompat.dispatchApplyWindowInsets(view, insets)

        assertEquals(INITIAL_LEFT + INSET_LEFT, view.paddingLeft)
        assertEquals(INITIAL_TOP + INSET_TOP, view.paddingTop)
        assertEquals(INITIAL_RIGHT + INSET_RIGHT, view.paddingRight)
        assertEquals(INITIAL_BOTTOM + INSET_IME_BOTTOM, view.paddingBottom)
    }

    private fun resolveResFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativePath"),
            File("app/src/main/res/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Resource file not found: $relativePath (cwd=${File(".").absolutePath})")
    }

    private fun parseResourceFile(file: File): ParsedStringResources {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val strings = LinkedHashMap<String, String>()
        val plurals = LinkedHashSet<String>()
        val arrays = LinkedHashSet<String>()

        val stringNodes = doc.getElementsByTagName("string")
        for (index in 0 until stringNodes.length) {
            val element = stringNodes.item(index) as Element
            strings[element.getAttribute("name")] = element.textContent
        }
        val pluralNodes = doc.getElementsByTagName("plurals")
        for (index in 0 until pluralNodes.length) {
            val element = pluralNodes.item(index) as Element
            plurals.add(element.getAttribute("name"))
        }
        val arrayNodes = doc.getElementsByTagName("string-array")
        for (index in 0 until arrayNodes.length) {
            val element = arrayNodes.item(index) as Element
            arrays.add(element.getAttribute("name"))
        }
        return ParsedStringResources(strings = strings, plurals = plurals, stringArrays = arrays)
    }

    private fun extractPlaceholders(value: String): List<String> {
        return FORMAT_PLACEHOLDER_REGEX.findAll(value)
            .map { it.value }
            .filter { it != "%%" }
            .sorted()
            .toList()
    }

    private data class ParsedStringResources(
        val strings: Map<String, String>,
        val plurals: Set<String>,
        val stringArrays: Set<String>,
    )

    companion object {
        private val CYRILLIC_REGEX = Regex("[А-Яа-яЁё]")
        private val FORMAT_PLACEHOLDER_REGEX = Regex("%(?:\\d+\\$)?[a-zA-Z%]")
        private const val COUNT_FEW = 2
        private const val COUNT_TOTAL = 4
        private const val COUNT_MANY = 5
        private const val INITIAL_LEFT = 6
        private const val INITIAL_TOP = 10
        private const val INITIAL_RIGHT = 14
        private const val INITIAL_BOTTOM = 18
        private const val INSET_LEFT = 4
        private const val INSET_TOP = 24
        private const val INSET_RIGHT = 8
        private const val INSET_BOTTOM = 32
        private const val INSET_IME_BOTTOM = 120
    }
}
