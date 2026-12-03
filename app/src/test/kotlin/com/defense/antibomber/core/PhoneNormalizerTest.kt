package com.defense.antibomber.core

import android.app.Application
import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.domain.SenderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PhoneNormalizerTest {

    @Test
    fun normalizesRussianFormatsWithRuAndUsDefaultRegions() {
        val inputs = listOf(
            "8 (999) 123-45-67",
            "79991234567",
            "+79991234567",
            "8\u00A0(999)\u00A0123–45—67",
            "8.999.123.45.67",
            "+7 (999) 123−45−67",
            "  8 (999)  123—45–67  ",
        )

        for (region in listOf("RU", "US")) {
            for (input in inputs) {
                val normalized = PhoneNormalizer.normalize(input, region)
                assertEquals("Failed for '$input' in region $region", "+79991234567", normalized.key)
                assertEquals("Kind mismatch for '$input' in region $region", SenderKind.PHONE, normalized.kind)
                assertEquals("+79991234567", PhoneNormalizer.normalizeKey(input, region))
            }
        }
    }

    @Test
    fun normalizesInternationalE164AndLocalNumbers() {
        val usInternational = PhoneNormalizer.normalize("+1 (415) 555-2671", "RU")
        assertEquals("+14155552671", usInternational.key)
        assertEquals(SenderKind.PHONE, usInternational.kind)

        val ukInternational = PhoneNormalizer.normalize("+44 20 7946 0958", "RU")
        assertEquals("+442079460958", ukInternational.key)
        assertEquals(SenderKind.PHONE, ukInternational.kind)

        val usLocal = PhoneNormalizer.normalize("(415) 555-2671", "US")
        assertEquals("+14155552671", usLocal.key)
        assertEquals(SenderKind.PHONE, usLocal.kind)
    }

    @Test
    fun normalizesAlphanumericSendersAndShortCodes() {
        val sber = PhoneNormalizer.normalize("  Sber  ")
        assertEquals("sber", sber.key)
        assertEquals("Sber", sber.displayLabel)
        assertEquals(SenderKind.ALPHANUMERIC, sber.kind)

        val alfa = PhoneNormalizer.normalize("Alfa-Bank")
        assertEquals("alfa-bank", alfa.key)
        assertEquals("Alfa-Bank", alfa.displayLabel)
        assertEquals(SenderKind.ALPHANUMERIC, alfa.kind)

        val tbank = PhoneNormalizer.normalize("T-Bank")
        assertEquals("t-bank", tbank.key)
        assertEquals(SenderKind.ALPHANUMERIC, tbank.kind)

        val multiSpace = PhoneNormalizer.normalize("My   Bank")
        assertEquals("my bank", multiSpace.key)
        assertEquals("My Bank", multiSpace.displayLabel)
        assertEquals(SenderKind.ALPHANUMERIC, multiSpace.kind)

        for (shortCode in listOf("900", "1000", "0500")) {
            val normalized = PhoneNormalizer.normalize(shortCode)
            assertEquals(shortCode, normalized.key)
            assertEquals(shortCode, normalized.displayLabel)
            assertEquals(SenderKind.ALPHANUMERIC, normalized.kind)
        }
    }

    @Test
    fun returnsEmptyKeyForBlankAndSeparatorOnlyInputs() {
        val invalidInputs = listOf(null, "", "   ", "\u00A0\t\n", "---", "()", "–—−", " . . ", "+")
        for (input in invalidInputs) {
            val normalized = PhoneNormalizer.normalize(input)
            assertEquals("Expected empty key for '$input'", "", normalized.key)
            assertEquals("", PhoneNormalizer.normalizeKey(input))
        }
    }

    @Test
    fun masksPhonesLongNumbersAlphanumericAndShortCodes() {
        assertEquals("+7 ••• •• 67", PhoneNormalizer.maskSender("+79991234567"))
        assertEquals("+7 ••• •• 67", PhoneNormalizer.maskSender("8 (999) 123-45-67"))
        assertEquals("+1 ••• •• 71", PhoneNormalizer.maskSender("+14155552671"))
        assertEquals("+44 ••• •• 58", PhoneNormalizer.maskSender("+44 20 7946 0958"))

        assertEquals("Sber", PhoneNormalizer.maskSender("  Sber  "))
        assertEquals("Ozon", PhoneNormalizer.maskSender("Ozon"))
        assertEquals("900", PhoneNormalizer.maskSender("900"))
        assertEquals("0500", PhoneNormalizer.maskSender("0500"))
        assertEquals("", PhoneNormalizer.maskSender("   "))
        assertEquals("", PhoneNormalizer.maskSender(null))

        val maskedUnrecognized = PhoneNormalizer.maskSender("12345678")
        assertTrue(maskedUnrecognized.contains("•••"))
        assertTrue(maskedUnrecognized.endsWith("78"))
        assertFalse(maskedUnrecognized.contains("23456"))
    }

    @Test
    fun matchesSearchAcrossFormatsAndPrefixes() {
        assertTrue(PhoneNormalizer.matchesSearch("8999", "+79991234567"))
        assertTrue(PhoneNormalizer.matchesSearch("8 (999) 123-45-67", "+79991234567"))
        assertTrue(PhoneNormalizer.matchesSearch("+7999", "+79991234567"))
        assertTrue(PhoneNormalizer.matchesSearch("+7999", "8 (999) 123-45-67"))
        assertTrue(PhoneNormalizer.matchesSearch("sber", "Sber"))
        assertTrue(PhoneNormalizer.matchesSearch("alfa-bank", "Alfa-Bank"))
        assertTrue(PhoneNormalizer.matchesSearch("   ", "+79991234567"))
        assertTrue(PhoneNormalizer.matchesSearch(null, null))

        assertFalse(PhoneNormalizer.matchesSearch("8999", "Sber", "900"))
        assertFalse(PhoneNormalizer.matchesSearch("ozon", "+79991234567", null, ""))
    }

    @Test
    fun resolvesRegionFromSimNetworkLocaleAndFallsBackToRu() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val shadowTelephony = Shadows.shadowOf(telephony)
        val originalLocale = Locale.getDefault()

        try {
            shadowTelephony.setSimCountryIso("de")
            shadowTelephony.setNetworkCountryIso("us")
            assertEquals("DE", PhoneNormalizer.resolveRegion(context))

            shadowTelephony.setSimCountryIso("")
            shadowTelephony.setNetworkCountryIso("gb")
            assertEquals("GB", PhoneNormalizer.resolveRegion(context))

            shadowTelephony.setNetworkCountryIso("invalid")
            Locale.setDefault(Locale.US)
            assertEquals("US", PhoneNormalizer.resolveRegion(context))

            Locale.setDefault(Locale.ROOT)
            assertEquals("RU", PhoneNormalizer.resolveRegion(context))
            assertEquals("RU", PhoneNormalizer.resolveRegion(null))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
