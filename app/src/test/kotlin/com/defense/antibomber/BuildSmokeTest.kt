package com.defense.antibomber

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.google.i18n.phonenumbers.PhoneNumberUtil
import org.fossify.messages.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BuildSmokeTest {

    @Test
    fun loadsAppNameFromAndroidResources() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("AntiBomber", context.getString(R.string.app_name))
    }

    @Test
    fun initializesLibPhoneNumberUtil() {
        val phoneNumberUtil = PhoneNumberUtil.getInstance()
        assertNotNull(phoneNumberUtil)
    }

    @Test
    fun mapsLegacyHistoryModeToDiscardOutsideAllowlist() {
        assertEquals(
            SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST,
            SmsDeliveryPolicy.readMode("KEEP_IN_HISTORY")
        )
    }
}
