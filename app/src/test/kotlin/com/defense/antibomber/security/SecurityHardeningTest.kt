package com.defense.antibomber.security

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import org.fossify.commons.activities.AppLockActivity
import org.fossify.commons.extensions.appLockManager
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.helpers.AppLockManager
import org.fossify.commons.helpers.REQUEST_APP_UNLOCK
import org.fossify.messages.R
import org.fossify.messages.activities.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SecurityHardeningTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resetAppLockState()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        resetAppLockState()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun internalManifestComponentsAreNotExportedAndLauncherAliasPreserved() {
        val packageManager = context.packageManager
        val packageName = context.packageName
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_PERMISSIONS or
            PackageManager.MATCH_DISABLED_COMPONENTS
        val packageInfo = packageManager.getPackageInfo(packageName, flags)

        val internalActivities = listOf(
            "com.defense.antibomber.MainActivity",
            "org.fossify.messages.activities.MainActivity",
            "org.fossify.messages.activities.RecycleBinConversationsActivity",
            "org.fossify.messages.activities.ArchivedConversationsActivity"
        )
        for (activityName in internalActivities) {
            val info = packageManager.getActivityInfo(ComponentName(packageName, activityName), 0)
            assertFalse("$activityName must not be exported", info.exported)
        }

        val mmsReceiverInfo = packageManager.getReceiverInfo(
            ComponentName(packageName, "org.fossify.messages.receivers.MmsReceiver"),
            0
        )
        assertFalse("MmsReceiver must not be exported", mmsReceiverInfo.exported)

        val launcherAliasName = "org.fossify.messages.activities.SplashActivity.Green"
        val launcherAlias = packageManager.getActivityInfo(
            ComponentName(packageName, launcherAliasName),
            PackageManager.MATCH_DISABLED_COMPONENTS
        )
        assertTrue("Launcher alias $launcherAliasName must remain enabled", launcherAlias.enabled)
        assertTrue("Launcher alias $launcherAliasName must remain exported", launcherAlias.exported)

        val permissions = packageInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(
            "Invalid SMS_RECEIVED broadcast action must not be declared as a permission",
            permissions.contains("android.provider.Telephony.SMS_RECEIVED")
        )
        assertFalse(
            "USE_BIOMETRIC must remain absent from merged manifest",
            permissions.contains("android.permission.USE_BIOMETRIC")
        )
    }

    @Test
    fun antiBomberActivityLaunchesAppLockWhenProtectionEnabledAndLocked() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.baseConfig.lastUnlockTimestampMs = 0L
        context.appLockManager.lock()

        assertTrue(AppLockHelper.isLocked(context))

        val activity = Robolectric.buildActivity(TestLockedAntiBomberActivity::class.java)
            .create()
            .start()
            .resume()
            .get()

        val startedForResult = Shadows.shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Expected AppLockActivity launch when locked", startedForResult)
        assertEquals(
            AppLockActivity::class.java.name,
            startedForResult.intent.component?.className
        )
        assertEquals(REQUEST_APP_UNLOCK, startedForResult.requestCode)
    }

    @Test
    fun antiBomberActivityDoesNotLaunchAppLockWhenUnlocked() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.appLockManager.unlock()

        assertFalse(AppLockHelper.isLocked(context))

        val activity = Robolectric.buildActivity(TestLockedAntiBomberActivity::class.java)
            .create()
            .start()
            .resume()
            .get()

        assertNull(Shadows.shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun antiBomberActivityDoesNotLaunchAppLockWhenProtectionDisabled() {
        context.baseConfig.isAppPasswordProtectionOn = false
        context.baseConfig.lastUnlockTimestampMs = 0L

        assertFalse(AppLockHelper.isLocked(context))

        val activity = Robolectric.buildActivity(TestLockedAntiBomberActivity::class.java)
            .create()
            .start()
            .resume()
            .get()

        assertNull(Shadows.shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun antiBomberActivityRespectsRequiresAppLockOverride() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.baseConfig.lastUnlockTimestampMs = 0L
        context.appLockManager.lock()

        val activity = Robolectric.buildActivity(TestOptOutAntiBomberActivity::class.java)
            .create()
            .start()
            .resume()
            .get()

        assertNull(Shadows.shadowOf(activity).nextStartedActivityForResult)
    }

    @Test
    fun formatBlockedSettingTitleAddsStyledHintOnlyWhenShieldEnabled() {
        val title = "Blocked numbers"
        val hint = context.getString(R.string.antibomber_shield_priority_hint)
        val baseColor = Color.WHITE

        val enabledResult = SettingsActivity.formatBlockedSettingTitle(
            title = title,
            hint = hint,
            shieldEnabled = true,
            baseTextColor = baseColor
        )
        assertEquals("$title\n$hint", enabledResult.toString())
        assertTrue(enabledResult is Spanned)
        val spanned = enabledResult as Spanned
        val hintStart = title.length + 1
        val sizeSpans = spanned.getSpans(hintStart, spanned.length, RelativeSizeSpan::class.java)
        assertEquals(1, sizeSpans.size)
        assertEquals(EXPECTED_HINT_SCALE, sizeSpans.first().sizeChange, SCALE_EPSILON)
        val colorSpans = spanned.getSpans(hintStart, spanned.length, ForegroundColorSpan::class.java)
        assertEquals(1, colorSpans.size)
        assertEquals(
            ColorUtils.setAlphaComponent(baseColor, EXPECTED_HINT_ALPHA),
            colorSpans.first().foregroundColor
        )

        val disabledResult = SettingsActivity.formatBlockedSettingTitle(
            title = title,
            hint = hint,
            shieldEnabled = false,
            baseTextColor = baseColor
        )
        assertEquals(title, disabledResult.toString())
        assertFalse(disabledResult.toString().contains(hint))
    }

    @Test
    fun settingsActivityShowsPriorityHintBasedOnShieldPreference() {
        val hint = context.getString(R.string.antibomber_shield_priority_hint)
        val prefs = context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)

        prefs.edit().putBoolean(FilterLog.KEY_SHIELD_ENABLED, true).commit()
        val activeController = Robolectric.buildActivity(SettingsActivity::class.java)
            .create()
            .start()
            .resume()
        val activeActivity = activeController.get()
        val numbersActive = activeActivity.findViewById<TextView>(R.id.settings_manage_blocked_numbers)
        val keywordsActive = activeActivity.findViewById<TextView>(R.id.settings_manage_blocked_keywords)
        assertTrue(numbersActive.text.toString().contains(hint))
        assertTrue(keywordsActive.text.toString().contains(hint))
        activeController.pause().stop().destroy()

        prefs.edit().putBoolean(FilterLog.KEY_SHIELD_ENABLED, false).commit()
        val inactiveController = Robolectric.buildActivity(SettingsActivity::class.java)
            .create()
            .start()
            .resume()
        val inactiveActivity = inactiveController.get()
        val numbersInactive = inactiveActivity.findViewById<TextView>(R.id.settings_manage_blocked_numbers)
        val keywordsInactive = inactiveActivity.findViewById<TextView>(R.id.settings_manage_blocked_keywords)
        assertFalse(numbersInactive.text.toString().contains(hint))
        assertFalse(keywordsInactive.text.toString().contains(hint))
        inactiveController.pause().stop().destroy()
    }

    private fun resetAppLockState() {
        context.baseConfig.isAppPasswordProtectionOn = false
        context.baseConfig.lastUnlockTimestampMs = 0L
        context.baseConfig.appPasswordHash = ""
        context.appLockManager.unlock()
        val instanceField = AppLockManager::class.java.getDeclaredField("instance")
        instanceField.isAccessible = true
        instanceField.set(null, null)
    }

    class TestLockedAntiBomberActivity : AntiBomberActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            super.onCreate(savedInstanceState)
        }
    }

    class TestOptOutAntiBomberActivity : AntiBomberActivity() {
        override val requiresAppLock: Boolean = false

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            super.onCreate(savedInstanceState)
        }
    }

    companion object {
        private const val EXPECTED_HINT_SCALE = 0.85f
        private const val SCALE_EPSILON = 0.001f
        private const val EXPECTED_HINT_ALPHA = 153
    }
}
