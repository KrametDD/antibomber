package com.defense.antibomber.ui.theme

import android.app.Application
import android.content.Context
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SenderListsActivity
import com.defense.antibomber.data.AntiBomberRepository
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import org.fossify.messages.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AntiBomberThemeTest {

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
    fun fromStorageValueMapsKnownValuesAndFallsBackToSystem() {
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberThemeMode.fromStorageValue("system"))
        assertEquals(AntiBomberThemeMode.LIGHT, AntiBomberThemeMode.fromStorageValue("light"))
        assertEquals(AntiBomberThemeMode.DARK, AntiBomberThemeMode.fromStorageValue("dark"))
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberThemeMode.fromStorageValue(null))
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberThemeMode.fromStorageValue("unknown"))
        assertEquals(AntiBomberThemeMode.DARK, AntiBomberTheme.fromStorageValue("dark"))
    }

    @Test
    fun applySavedReadsStoredModeAndUpdatesAppCompatNightMode() {
        val prefs = context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(AntiBomberThemeMode.SYSTEM, AntiBomberTheme.readMode(context))

        prefs.edit().putString(AntiBomberRepository.KEY_THEME_MODE, AntiBomberRepository.THEME_MODE_DARK).commit()
        AntiBomberTheme.applySaved(context)
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())

        AntiBomberTheme.apply(AntiBomberThemeMode.LIGHT)
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.getDefaultNightMode())

        AntiBomberTheme.apply(AntiBomberThemeMode.SYSTEM)
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.getDefaultNightMode())
    }

    @Test
    fun applyAllInsetsDoesNotAccumulatePaddingAcrossRepeatedDispatches() {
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

        assertEquals(INITIAL_LEFT + INSET_LEFT, view.paddingLeft)
        assertEquals(INITIAL_TOP + INSET_TOP, view.paddingTop)
        assertEquals(INITIAL_RIGHT + INSET_RIGHT, view.paddingRight)
        assertEquals(INITIAL_BOTTOM + INSET_IME_BOTTOM, view.paddingBottom)
    }

    @Test
    fun applyTopBarInsetsIgnoresBottomAndImeInsets() {
        val view = View(context).apply {
            setPadding(INITIAL_LEFT, INITIAL_TOP, INITIAL_RIGHT, INITIAL_BOTTOM)
        }
        AntiBomberInsets.applyTopBarInsets(view)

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

        assertEquals(INITIAL_LEFT + INSET_LEFT, view.paddingLeft)
        assertEquals(INITIAL_TOP + INSET_TOP, view.paddingTop)
        assertEquals(INITIAL_RIGHT + INSET_RIGHT, view.paddingRight)
        assertEquals(INITIAL_BOTTOM, view.paddingBottom)
    }

    @Test
    fun material3ComponentsAndIconsWorkInLightTheme() {
        assertMaterial3ComponentsInflate(context)
        assertNotEquals(
            ContextCompat.getColor(context, R.color.ab_background),
            ContextCompat.getColor(context, R.color.ab_on_surface),
        )
    }

    @Test
    @Config(qualifiers = "night")
    fun material3ComponentsAndIconsWorkInDarkTheme() {
        assertMaterial3ComponentsInflate(context)
        assertEquals(DARK_BG_COLOR, ContextCompat.getColor(context, R.color.ab_background))
    }

    @Test
    fun senderListsActivityLaunchesUnderMaterial3Theme() {
        val controller = Robolectric.buildActivity(SenderListsActivity::class.java).setup()
        assertNotNull(controller.get().findViewById(R.id.senderListsRoot))
        controller.destroy()
    }

    private fun assertMaterial3ComponentsInflate(baseContext: Context) {
        val themed = ContextThemeWrapper(baseContext, R.style.Theme_AntiBomber)
        assertNotNull(MaterialCardView(themed))
        assertNotNull(Chip(themed))
        assertNotNull(MaterialSwitch(themed))
        assertNotNull(TextInputLayout(themed))
        assertNotNull(MaterialAlertDialogBuilder(themed).setTitle("Check").create())
        assertNotNull(BottomSheetDialog(themed))

        val drawables = listOf(
            R.drawable.ab_bg_card,
            R.drawable.ab_ic_shield_active,
            R.drawable.ab_ic_shield_inactive,
            R.drawable.ab_ic_shield_warning,
            R.drawable.ab_ic_event_intercepted,
            R.drawable.ab_ic_event_silenced,
            R.drawable.ab_ic_event_discarded,
            R.drawable.ab_ic_event_restored,
            R.drawable.ab_ic_check_circle,
            R.drawable.ab_ic_radio_unchecked,
            R.drawable.ab_ic_delete,
            R.drawable.ab_ic_visibility,
            R.drawable.ab_ic_visibility_off,
            R.drawable.ab_ic_lists,
            R.drawable.ab_ic_sender_check,
            R.drawable.ab_ic_update,
            R.drawable.ab_ic_diagnostics,
            R.drawable.ab_ic_theme,
            R.drawable.ab_ic_default_sms,
            R.drawable.ab_ic_copy,
            R.drawable.ab_ic_restore_inbox,
            R.drawable.ab_ic_allow_sender,
            R.drawable.ab_ic_search,
        )
        drawables.forEach { resId ->
            assertNotNull("Drawable $resId must load", ContextCompat.getDrawable(themed, resId))
        }
    }

    companion object {
        private const val INITIAL_LEFT = 8
        private const val INITIAL_TOP = 12
        private const val INITIAL_RIGHT = 16
        private const val INITIAL_BOTTOM = 20
        private const val INSET_LEFT = 4
        private const val INSET_TOP = 24
        private const val INSET_RIGHT = 6
        private const val INSET_BOTTOM = 32
        private const val INSET_IME_BOTTOM = 120
        private const val DARK_BG_COLOR = 0xFF121824.toInt()
    }
}
