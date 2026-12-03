package com.defense.antibomber.ui.dashboard

import android.app.Application
import android.os.Build
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.defense.antibomber.SmsDeliveryPolicy.Decision
import com.defense.antibomber.SmsDeliveryPolicy.Delivery
import com.defense.antibomber.SmsDeliveryPolicy.Reason
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.domain.SenderKind
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.fossify.messages.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "en")
class SenderCheckDialogTest {

    @Test
    fun formatShowsArrowTransitionForFormattedRuPhoneNumber() {
        val raw = "8 (999) 123-45-67"
        val normalized = PhoneNormalizer.normalize(raw, PhoneNormalizer.DEFAULT_REGION)
        val result = SenderCheckFormatter.format(
            rawInput = raw,
            normalized = normalized,
            decision = Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST),
        )

        assertEquals("+79991234567", result.normalizedKey)
        assertEquals("8 (999) 123-45-67 → +79991234567", result.normalizedDisplay)
        assertTrue(result.isTransformed)
        assertEquals(SenderKind.PHONE, result.senderKind)
        assertEquals(R.string.ab_sender_kind_phone, result.senderKindRes)
        assertEquals(R.string.ab_check_allow, result.deliveryRes)
        assertEquals(R.string.ab_check_allow_list, result.reasonRes)
        assertEquals(SenderCheckTone.ACTIVE, result.tone)
    }

    @Test
    fun formatOmitsArrowWhenPhoneIsAlreadyE164() {
        val raw = "+79991234567"
        val normalized = PhoneNormalizer.normalize(raw, PhoneNormalizer.DEFAULT_REGION)
        val result = SenderCheckFormatter.format(
            rawInput = raw,
            normalized = normalized,
            decision = Decision(Delivery.STORE_WITHOUT_ALERT, Reason.OUTSIDE_ALLOW_LIST),
        )

        assertEquals("+79991234567", result.normalizedKey)
        assertEquals("+79991234567", result.normalizedDisplay)
        assertFalse(result.normalizedDisplay.contains("→"))
        assertFalse(result.isTransformed)
        assertEquals(SenderKind.PHONE, result.senderKind)
        assertEquals(R.string.ab_sender_kind_phone, result.senderKindRes)
    }

    @Test
    fun formatNormalizesAlphanumericSender() {
        val mixedRaw = "  Sber  "
        val mixedNormalized = PhoneNormalizer.normalize(mixedRaw, PhoneNormalizer.DEFAULT_REGION)
        val mixedResult = SenderCheckFormatter.format(
            rawInput = mixedRaw,
            normalized = mixedNormalized,
            decision = Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST),
        )

        assertEquals("sber", mixedResult.normalizedKey)
        assertEquals("Sber → sber", mixedResult.normalizedDisplay)
        assertTrue(mixedResult.isTransformed)
        assertEquals(SenderKind.ALPHANUMERIC, mixedResult.senderKind)
        assertEquals(R.string.ab_sender_kind_alphanumeric, mixedResult.senderKindRes)

        val lowerRaw = "  sber  "
        val lowerNormalized = PhoneNormalizer.normalize(lowerRaw, PhoneNormalizer.DEFAULT_REGION)
        val lowerResult = SenderCheckFormatter.format(
            rawInput = lowerRaw,
            normalized = lowerNormalized,
            decision = Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST),
        )

        assertEquals("sber", lowerResult.normalizedKey)
        assertEquals("sber", lowerResult.normalizedDisplay)
        assertFalse(lowerResult.isTransformed)
        assertEquals(SenderKind.ALPHANUMERIC, lowerResult.senderKind)
    }

    @Test
    fun emptyAndSeparatorOnlyInputsAreInvalid() {
        val invalidInputs = listOf("", "   ", "---", " ( - ) ", " + ", "\t\n")
        invalidInputs.forEach { raw ->
            val normalized = PhoneNormalizer.normalize(raw, PhoneNormalizer.DEFAULT_REGION)
            assertTrue("Expected empty normalized key for '$raw'", normalized.key.isEmpty())
            assertEquals("", SenderCheckFormatter.formatNormalized(raw, normalized))
        }
    }

    @Test
    fun allDeliveryValuesMapExplicitlyToStringsAndTones() {
        val expected = mapOf(
            Delivery.NORMAL to (R.string.ab_check_normal to SenderCheckTone.INACTIVE),
            Delivery.ALWAYS_ALLOW to (R.string.ab_check_allow to SenderCheckTone.ACTIVE),
            Delivery.STORE_WITHOUT_ALERT to (R.string.ab_check_silent to SenderCheckTone.SILENCED),
            Delivery.STORE_IN_HISTORY to (R.string.ab_check_history to SenderCheckTone.INTERCEPTED),
            Delivery.DISCARD to (R.string.ab_check_discard to SenderCheckTone.DISCARDED),
        )
        assertEquals(Delivery.values().toSet(), expected.keys)

        val normalized = PhoneNormalizer.normalize("+79991234567", PhoneNormalizer.DEFAULT_REGION)
        Delivery.values().forEach { delivery ->
            val formatted = SenderCheckFormatter.format(
                rawInput = "+79991234567",
                normalized = normalized,
                decision = Decision(delivery, Reason.OUTSIDE_ALLOW_LIST),
            )
            val (expectedRes, expectedTone) = expected.getValue(delivery)
            assertEquals("Delivery string mismatch for $delivery", expectedRes, formatted.deliveryRes)
            assertEquals("Tone mismatch for $delivery", expectedTone, formatted.tone)
        }
    }

    @Test
    fun allReasonValuesMapExplicitlyToStrings() {
        val expected = mapOf(
            Reason.SHIELD_OFF to R.string.ab_shield_inactive,
            Reason.ALLOW_LIST to R.string.ab_check_allow_list,
            Reason.CONTACT to R.string.ab_check_contact,
            Reason.CONTACTS_UNAVAILABLE to R.string.ab_check_no_contacts,
            Reason.BLOCK_LIST to R.string.ab_check_block_list,
            Reason.OUTSIDE_ALLOW_LIST to R.string.ab_check_outside_allow_list,
        )
        assertEquals(Reason.values().toSet(), expected.keys)

        val normalized = PhoneNormalizer.normalize("+79991234567", PhoneNormalizer.DEFAULT_REGION)
        Reason.values().forEach { reason ->
            val formatted = SenderCheckFormatter.format(
                rawInput = "+79991234567",
                normalized = normalized,
                decision = Decision(Delivery.NORMAL, reason),
            )
            assertEquals("Reason string mismatch for $reason", expected.getValue(reason), formatted.reasonRes)
        }
    }

    @Test
    fun dialogGuardsDuplicateShowValidatesInputAndClearsErrorOnEdit() {
        val activity = createHostActivity()
        val fm = activity.supportFragmentManager

        SenderCheckDialog.show(fm)
        fm.executePendingTransactions()
        SenderCheckDialog.show(fm)
        fm.executePendingTransactions()

        val dialogs = fm.fragments.filterIsInstance<SenderCheckDialog>()
        assertEquals(1, dialogs.size)
        val dialog = dialogs.single()
        var inspectorCalls = 0
        dialog.senderInspector = { _, _ ->
            inspectorCalls++
            Decision(Delivery.NORMAL, Reason.SHIELD_OFF)
        }
        dialog.regionResolver = { PhoneNormalizer.DEFAULT_REGION }

        val root = requireNotNull(dialog.view)
        val inputLayout = root.findViewById<TextInputLayout>(R.id.senderCheckInputLayout)
        val input = root.findViewById<TextInputEditText>(R.id.senderCheckInput)
        val runButton = root.findViewById<View>(R.id.senderCheckRunButton)
        val resultCard = root.findViewById<View>(R.id.senderCheckResultCard)

        assertEquals(View.GONE, resultCard.visibility)

        input.setText(" --- ")
        runButton.performClick()

        assertEquals(activity.getString(R.string.ab_sender_missing), inputLayout.error?.toString())
        assertEquals(View.GONE, resultCard.visibility)
        assertEquals(0, inspectorCalls)

        input.setText("+79991234567")
        assertNull(inputLayout.error)
    }

    @Test
    fun dialogShowsRoleWarningWithoutInspectingWhenDefaultRoleMissing() {
        val activity = createHostActivity()
        val dialog = showDialog(activity)
        var inspectorCalls = 0
        dialog.roleChecker = { false }
        dialog.regionResolver = { PhoneNormalizer.DEFAULT_REGION }
        dialog.senderInspector = { _, _ ->
            inspectorCalls++
            Decision(Delivery.ALWAYS_ALLOW, Reason.ALLOW_LIST)
        }

        val root = requireNotNull(dialog.view)
        val input = root.findViewById<TextInputEditText>(R.id.senderCheckInput)
        val runButton = root.findViewById<View>(R.id.senderCheckRunButton)
        val resultCard = root.findViewById<View>(R.id.senderCheckResultCard)
        val resultView = root.findViewById<TextView>(R.id.senderCheckResult)
        val normalizedView = root.findViewById<TextView>(R.id.senderCheckNormalizedValue)
        val reasonGroup = root.findViewById<View>(R.id.senderCheckReasonGroup)

        input.setText("8 (999) 123-45-67")
        runButton.performClick()

        assertEquals(0, inspectorCalls)
        assertEquals(View.VISIBLE, resultCard.visibility)
        assertEquals(activity.getString(R.string.ab_role_description), resultView.text.toString())
        assertEquals("8 (999) 123-45-67 → +79991234567", normalizedView.text.toString())
        assertEquals(View.GONE, reasonGroup.visibility)
    }

    @Test
    fun dialogRunsAsyncCheckViaImeActionAndDisplaysNormalizedResult() {
        val activity = createHostActivity()
        val dialog = showDialog(activity)
        val testDispatcher = UnconfinedTestDispatcher()
        var inspectedSender: String? = null
        dialog.ioDispatcher = testDispatcher
        dialog.roleChecker = { true }
        dialog.regionResolver = { PhoneNormalizer.DEFAULT_REGION }
        dialog.senderInspector = { _, sender ->
            inspectedSender = sender
            Decision(Delivery.DISCARD, Reason.BLOCK_LIST)
        }

        val root = requireNotNull(dialog.view)
        val input = root.findViewById<TextInputEditText>(R.id.senderCheckInput)
        val resultCard = root.findViewById<View>(R.id.senderCheckResultCard)
        val progressGroup = root.findViewById<View>(R.id.senderCheckProgressGroup)
        val resultView = root.findViewById<TextView>(R.id.senderCheckResult)
        val normalizedView = root.findViewById<TextView>(R.id.senderCheckNormalizedValue)
        val kindBadge = root.findViewById<TextView>(R.id.senderCheckKindBadge)
        val reasonView = root.findViewById<TextView>(R.id.senderCheckReason)
        val reasonGroup = root.findViewById<View>(R.id.senderCheckReasonGroup)

        input.setText("8 (999) 123-45-67")
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        shadowOf(activity.mainLooper).idle()

        assertEquals("8 (999) 123-45-67", inspectedSender)
        assertEquals(View.GONE, progressGroup.visibility)
        assertEquals(View.VISIBLE, resultCard.visibility)
        assertEquals(View.VISIBLE, reasonGroup.visibility)
        assertEquals("8 (999) 123-45-67 → +79991234567", normalizedView.text.toString())
        assertEquals(activity.getString(R.string.ab_sender_kind_phone), kindBadge.text.toString())
        assertEquals(activity.getString(R.string.ab_check_discard), resultView.text.toString())
        assertEquals(activity.getString(R.string.ab_check_block_list), reasonView.text.toString())
        assertTrue(input.isEnabled)

        // Verify IME_ACTION_SEARCH also triggers a new check.
        dialog.senderInspector = { _, sender ->
            inspectedSender = sender
            Decision(Delivery.STORE_IN_HISTORY, Reason.OUTSIDE_ALLOW_LIST)
        }
        input.setText("+79991234567")
        input.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        shadowOf(activity.mainLooper).idle()

        assertEquals("+79991234567", inspectedSender)
        assertEquals("+79991234567", normalizedView.text.toString())
        assertEquals(activity.getString(R.string.ab_check_history), resultView.text.toString())
        assertEquals(activity.getString(R.string.ab_check_outside_allow_list), reasonView.text.toString())
    }

    private fun createHostActivity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_AntiBomber)
        return controller.setup().get()
    }

    private fun showDialog(activity: AppCompatActivity): SenderCheckDialog {
        SenderCheckDialog.show(activity.supportFragmentManager)
        activity.supportFragmentManager.executePendingTransactions()
        val dialog = activity.supportFragmentManager.findFragmentByTag(SenderCheckDialog.TAG) as? SenderCheckDialog
        assertNotNull(dialog)
        return requireNotNull(dialog)
    }
}
