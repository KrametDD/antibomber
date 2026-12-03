package com.defense.antibomber.core

import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus
import com.defense.antibomber.SmsDeliveryPolicy.Decision
import com.defense.antibomber.SmsDeliveryPolicy.Delivery
import com.defense.antibomber.SmsDeliveryPolicy.Mode
import com.defense.antibomber.SmsDeliveryPolicy.Reason
import com.defense.antibomber.domain.PhoneNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SmsDeliveryPolicyTest {

    @Test
    fun returnsNormalWhenShieldIsDisabled() {
        val lookupCalls = AtomicInteger(0)
        val decision = SmsDeliveryPolicy.evaluate(
            false,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            false,
            "",
            "+79991234567",
            "+79991234567",
        ) {
            lookupCalls.incrementAndGet()
            ContactStatus.NOT_FOUND
        }

        assertEquals(Decision(Delivery.NORMAL, Reason.SHIELD_OFF), decision)
        assertEquals(0, lookupCalls.get())
    }

    @Test
    fun evaluatesAllModesForUnknownAndBlockedSenders() {
        val silent = SmsDeliveryPolicy.evaluate(
            true,
            Mode.SILENT,
            false,
            "",
            "+79991234567",
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.STORE_WITHOUT_ALERT, Reason.OUTSIDE_ALLOW_LIST), silent)

        val discardBlocked = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_BLOCKED,
            false,
            "",
            "8 (999) 123-45-67",
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.DISCARD, Reason.BLOCK_LIST), discardBlocked)

        val unknownInBlockMode = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_BLOCKED,
            false,
            "",
            "+79990000000",
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.STORE_WITHOUT_ALERT, Reason.OUTSIDE_ALLOW_LIST), unknownInBlockMode)

        val discardOutside = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            false,
            "",
            "",
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.DISCARD, Reason.OUTSIDE_ALLOW_LIST), discardOutside)

        val keepInHistory = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            true,
            "",
            "",
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.STORE_IN_HISTORY, Reason.OUTSIDE_ALLOW_LIST), keepInHistory)
    }

    @Test
    fun prioritizesAllowListAndContactsOverBlockList() {
        val lookupCalls = AtomicInteger(0)
        val allowListWins = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_BLOCKED,
            false,
            "8 (999) 123-45-67",
            "+79991234567",
            "79991234567",
        ) {
            lookupCalls.incrementAndGet()
            ContactStatus.NOT_FOUND
        }
        assertEquals(Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST), allowListWins)
        assertEquals(0, lookupCalls.get())

        val contactWins = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_BLOCKED,
            false,
            "",
            "+79991234567",
            "+79991234567",
        ) { ContactStatus.ALLOWED }
        assertEquals(Decision(Delivery.ALWAYS_ALLOW, Reason.CONTACT), contactWins)
    }

    @Test
    fun handlesUnavailableContactsAccordingToQuarantineSetting() {
        val quarantine = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            true,
            "",
            "",
            "+79991234567",
        ) { ContactStatus.UNAVAILABLE }
        assertEquals(Decision(Delivery.STORE_IN_HISTORY, Reason.CONTACTS_UNAVAILABLE), quarantine)

        val discardWithoutHistory = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            false,
            "",
            "",
            "+79991234567",
        ) { ContactStatus.UNAVAILABLE }
        assertEquals(Decision(Delivery.STORE_WITHOUT_ALERT, Reason.CONTACTS_UNAVAILABLE), discardWithoutHistory)

        val silent = SmsDeliveryPolicy.evaluate(
            true,
            Mode.SILENT,
            false,
            "",
            "",
            "+79991234567",
        ) { ContactStatus.UNAVAILABLE }
        assertEquals(Decision(Delivery.STORE_WITHOUT_ALERT, Reason.CONTACTS_UNAVAILABLE), silent)
    }

    @Test
    fun supportsLegacyKeepInHistoryMode() {
        assertTrue(SmsDeliveryPolicy.isLegacyHistoryMode("KEEP_IN_HISTORY"))
        assertFalse(SmsDeliveryPolicy.isLegacyHistoryMode("SILENT"))
        assertFalse(SmsDeliveryPolicy.isLegacyHistoryMode(null))

        assertEquals(Mode.DISCARD_OUTSIDE_ALLOWLIST, SmsDeliveryPolicy.readMode("KEEP_IN_HISTORY"))
        assertEquals(Mode.DISCARD_BLOCKED, SmsDeliveryPolicy.readMode("DISCARD_BLOCKED"))
        assertEquals(Mode.SILENT, SmsDeliveryPolicy.readMode(null))
        assertEquals(Mode.SILENT, SmsDeliveryPolicy.readMode("UNKNOWN_MODE"))
    }

    @Test
    fun handlesEmptyBlankAndNullSenderWithoutContactLookup() {
        val lookupCalls = AtomicInteger(0)
        val allowSet = setOf("", "+79991234567")
        val blockSet = setOf("")

        for (sender in listOf(null, "", "   ", "---")) {
            val shieldOff = SmsDeliveryPolicy.evaluate(
                false,
                Mode.DISCARD_OUTSIDE_ALLOWLIST,
                true,
                allowSet,
                blockSet,
                sender,
            ) {
                lookupCalls.incrementAndGet()
                ContactStatus.ALLOWED
            }
            assertEquals(Decision(Delivery.NORMAL, Reason.SHIELD_OFF), shieldOff)

            val discard = SmsDeliveryPolicy.evaluate(
                true,
                Mode.DISCARD_OUTSIDE_ALLOWLIST,
                false,
                allowSet,
                blockSet,
                sender,
            ) {
                lookupCalls.incrementAndGet()
                ContactStatus.ALLOWED
            }
            assertEquals(Decision(Delivery.DISCARD, Reason.OUTSIDE_ALLOW_LIST), discard)

            val archive = SmsDeliveryPolicy.evaluate(
                true,
                Mode.DISCARD_OUTSIDE_ALLOWLIST,
                true,
                allowSet,
                blockSet,
                sender,
            ) {
                lookupCalls.incrementAndGet()
                ContactStatus.ALLOWED
            }
            assertEquals(Decision(Delivery.STORE_IN_HISTORY, Reason.OUTSIDE_ALLOW_LIST), archive)

            val silent = SmsDeliveryPolicy.evaluate(
                true,
                Mode.DISCARD_BLOCKED,
                false,
                allowSet,
                blockSet,
                sender,
            ) {
                lookupCalls.incrementAndGet()
                ContactStatus.ALLOWED
            }
            assertEquals(Decision(Delivery.STORE_WITHOUT_ALERT, Reason.OUTSIDE_ALLOW_LIST), silent)
        }

        assertEquals(0, lookupCalls.get())
    }

    @Test
    fun invokesContactLookupForPhonesAndShortCodesButNotAlphanumeric() {
        val phoneCalls = AtomicInteger(0)
        val shortCodeCalls = AtomicInteger(0)
        val alphaCalls = AtomicInteger(0)

        SmsDeliveryPolicy.evaluate(true, Mode.SILENT, false, emptySet(), emptySet(), "+79991234567") {
            phoneCalls.incrementAndGet()
            ContactStatus.NOT_FOUND
        }
        SmsDeliveryPolicy.evaluate(true, Mode.SILENT, false, emptySet(), emptySet(), "900") {
            shortCodeCalls.incrementAndGet()
            ContactStatus.ALLOWED
        }
        SmsDeliveryPolicy.evaluate(true, Mode.SILENT, false, emptySet(), emptySet(), "Alfa-Bank") {
            alphaCalls.incrementAndGet()
            ContactStatus.ALLOWED
        }

        assertEquals(1, phoneCalls.get())
        assertEquals(1, shortCodeCalls.get())
        assertEquals(0, alphaCalls.get())
    }

    @Test
    fun matchesFormattedRussianNumbersAcrossStringAndSetOverloads() {
        val stringOverload = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            false,
            "8 (999) 123-45-67\nSber",
            "",
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST), stringOverload)

        val allowSet = setOf(PhoneNormalizer.normalizeKey("8 (999) 123-45-67"))
        val setOverload = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            false,
            allowSet,
            emptySet(),
            "+79991234567",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST), setOverload)

        val setOverloadWithRegion = SmsDeliveryPolicy.evaluate(
            true,
            Mode.DISCARD_OUTSIDE_ALLOWLIST,
            false,
            setOf("+14155552671"),
            emptySet(),
            "(415) 555-2671",
            "US",
        ) { ContactStatus.NOT_FOUND }
        assertEquals(Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST), setOverloadWithRegion)
    }

    @Test
    fun detectsNonEmptyListsIgnoringSeparatorsAndNull() {
        assertFalse(SmsDeliveryPolicy.hasEntries(null))
        assertFalse(SmsDeliveryPolicy.hasEntries(""))
        assertFalse(SmsDeliveryPolicy.hasEntries("   \n---\n()"))
        assertTrue(SmsDeliveryPolicy.hasEntries("8 (999) 123-45-67"))
        assertTrue(SmsDeliveryPolicy.hasEntries("Sber"))
    }
}
