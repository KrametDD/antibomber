package com.defense.antibomber.ui.dashboard

import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.defense.antibomber.SmsAppRole
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.domain.NormalizedSender
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.domain.SenderKind
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberSenderCheckBinding
import org.fossify.messages.helpers.AntiBomberSettings

enum class SenderCheckTone(
    @ColorRes val foregroundColorRes: Int,
    @ColorRes val containerColorRes: Int,
    @DrawableRes val iconRes: Int,
) {
    ACTIVE(
        foregroundColorRes = R.color.ab_status_active,
        containerColorRes = R.color.ab_status_active_container,
        iconRes = R.drawable.ab_ic_shield_active,
    ),
    INACTIVE(
        foregroundColorRes = R.color.ab_status_inactive,
        containerColorRes = R.color.ab_status_inactive_container,
        iconRes = R.drawable.ab_ic_shield_inactive,
    ),
    SILENCED(
        foregroundColorRes = R.color.ab_status_silenced,
        containerColorRes = R.color.ab_status_silenced_container,
        iconRes = R.drawable.ab_ic_event_silenced,
    ),
    INTERCEPTED(
        foregroundColorRes = R.color.ab_status_intercepted,
        containerColorRes = R.color.ab_status_intercepted_container,
        iconRes = R.drawable.ab_ic_event_intercepted,
    ),
    DISCARDED(
        foregroundColorRes = R.color.ab_status_discarded,
        containerColorRes = R.color.ab_status_discarded_container,
        iconRes = R.drawable.ab_ic_event_discarded,
    ),
    ATTENTION(
        foregroundColorRes = R.color.ab_status_attention,
        containerColorRes = R.color.ab_status_attention_container,
        iconRes = R.drawable.ab_ic_shield_warning,
    ),
}

data class SenderCheckResult(
    val sourceDisplay: String,
    val normalizedKey: String,
    val normalizedDisplay: String,
    val isTransformed: Boolean,
    val senderKind: SenderKind,
    @StringRes val senderKindRes: Int,
    @StringRes val deliveryRes: Int,
    @StringRes val reasonRes: Int,
    val tone: SenderCheckTone,
)

object SenderCheckFormatter {
    private const val ARROW_SEPARATOR = " → "

    private data class DeliveryPresentation(
        @StringRes val deliveryRes: Int,
        val tone: SenderCheckTone,
    )

    fun formatNormalized(rawInput: String, normalized: NormalizedSender): String {
        val key = normalized.key
        if (key.isEmpty()) return ""
        val source = normalized.displayLabel.ifBlank { rawInput.trim() }
        return if (source.isNotEmpty() && source != key) {
            "$source$ARROW_SEPARATOR$key"
        } else {
            key
        }
    }

    fun format(
        rawInput: String,
        normalized: NormalizedSender,
        decision: SmsDeliveryPolicy.Decision,
    ): SenderCheckResult {
        val key = normalized.key
        val source = normalized.displayLabel.ifBlank { rawInput.trim() }
        val isTransformed = key.isNotEmpty() && source.isNotEmpty() && source != key
        val senderKindRes = when (normalized.kind) {
            SenderKind.PHONE -> R.string.ab_sender_kind_phone
            SenderKind.ALPHANUMERIC -> R.string.ab_sender_kind_alphanumeric
        }
        val presentation = mapDelivery(decision.delivery())
        return SenderCheckResult(
            sourceDisplay = source,
            normalizedKey = key,
            normalizedDisplay = formatNormalized(rawInput, normalized),
            isTransformed = isTransformed,
            senderKind = normalized.kind,
            senderKindRes = senderKindRes,
            deliveryRes = presentation.deliveryRes,
            reasonRes = mapReason(decision.reason()),
            tone = presentation.tone,
        )
    }

    private fun mapDelivery(delivery: SmsDeliveryPolicy.Delivery): DeliveryPresentation = when (delivery) {
        SmsDeliveryPolicy.Delivery.NORMAL ->
            DeliveryPresentation(R.string.ab_check_normal, SenderCheckTone.INACTIVE)
        SmsDeliveryPolicy.Delivery.ALWAYS_ALLOW ->
            DeliveryPresentation(R.string.ab_check_allow, SenderCheckTone.ACTIVE)
        SmsDeliveryPolicy.Delivery.STORE_WITHOUT_ALERT ->
            DeliveryPresentation(R.string.ab_check_silent, SenderCheckTone.SILENCED)
        SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY ->
            DeliveryPresentation(R.string.ab_check_history, SenderCheckTone.INTERCEPTED)
        SmsDeliveryPolicy.Delivery.DISCARD ->
            DeliveryPresentation(R.string.ab_check_discard, SenderCheckTone.DISCARDED)
    }

    @StringRes
    private fun mapReason(reason: SmsDeliveryPolicy.Reason): Int = when (reason) {
        SmsDeliveryPolicy.Reason.SHIELD_OFF -> R.string.ab_shield_inactive
        SmsDeliveryPolicy.Reason.ALLOW_LIST -> R.string.ab_check_allow_list
        SmsDeliveryPolicy.Reason.CONTACT -> R.string.ab_check_contact
        SmsDeliveryPolicy.Reason.CONTACTS_UNAVAILABLE -> R.string.ab_check_no_contacts
        SmsDeliveryPolicy.Reason.BLOCK_LIST -> R.string.ab_check_block_list
        SmsDeliveryPolicy.Reason.OUTSIDE_ALLOW_LIST -> R.string.ab_check_outside_allow_list
    }
}

class SenderCheckDialog : BottomSheetDialogFragment() {
    private var _binding: AntibomberSenderCheckBinding? = null
    private val binding: AntibomberSenderCheckBinding
        get() = checkNotNull(_binding) { "Binding is only valid between onCreateView and onDestroyView." }

    private var activeCheckJob: Job? = null

    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    internal var roleChecker: (Context) -> Boolean = { context -> SmsAppRole.isHeld(context) }
    internal var regionResolver: (Context) -> String = { context -> PhoneNormalizer.resolveRegion(context) }
    internal var senderInspector: (Context, String) -> SmsDeliveryPolicy.Decision = { appContext, sender ->
        AntiBomberSettings.inspectSender(appContext, sender)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = AntibomberSenderCheckBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        AntiBomberInsets.applyBottomContentInsets(binding.senderCheckContent, includeIme = false)

        binding.senderCheckInput.doAfterTextChanged {
            _binding?.senderCheckInputLayout?.error = null
        }
        binding.senderCheckCancelButton.setOnClickListener {
            dismissAllowingStateLoss()
        }
        binding.senderCheckRunButton.setOnClickListener {
            performCheck()
        }
        binding.senderCheckInput.setOnEditorActionListener { _, actionId, event ->
            val isSubmitAction = actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (actionId == EditorInfo.IME_NULL &&
                    event?.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER)
            if (isSubmitAction) {
                performCheck()
                true
            } else {
                false
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? BottomSheetDialog ?: return
        sheetDialog.behavior.skipCollapsed = true
        sheetDialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onDestroyView() {
        activeCheckJob?.cancel()
        activeCheckJob = null
        _binding = null
        super.onDestroyView()
    }

    private fun performCheck() {
        val currentBinding = _binding ?: return
        val context = requireContext()
        val rawInput = currentBinding.senderCheckInput.text?.toString().orEmpty()
        val normalized = PhoneNormalizer.normalize(rawInput, regionResolver(context))

        if (normalized.key.isEmpty()) {
            currentBinding.senderCheckInputLayout.error = getString(R.string.ab_sender_missing)
            return
        }

        currentBinding.senderCheckInputLayout.error = null
        activeCheckJob?.cancel()

        if (!roleChecker(context)) {
            val source = normalized.displayLabel.ifBlank { rawInput.trim() }
            val kindRes = when (normalized.kind) {
                SenderKind.PHONE -> R.string.ab_sender_kind_phone
                SenderKind.ALPHANUMERIC -> R.string.ab_sender_kind_alphanumeric
            }
            renderCard(
                sourceDisplay = source,
                normalizedKey = normalized.key,
                isTransformed = source.isNotEmpty() && source != normalized.key,
                senderKindRes = kindRes,
                deliveryRes = R.string.ab_role_description,
                reasonRes = null,
                tone = SenderCheckTone.ATTENTION,
            )
            return
        }

        currentBinding.senderCheckInput.isEnabled = false
        currentBinding.senderCheckRunButton.isEnabled = false
        currentBinding.senderCheckProgressGroup.isVisible = true
        currentBinding.senderCheckResultCard.isVisible = false

        val appContext = context.applicationContext
        val trimmedSender = rawInput.trim()
        activeCheckJob = viewLifecycleOwner.lifecycleScope.launch {
            val decision = withContext(ioDispatcher) {
                senderInspector(appContext, trimmedSender)
            }
            if (_binding == null) return@launch
            val formatted = SenderCheckFormatter.format(rawInput, normalized, decision)
            renderCard(
                sourceDisplay = formatted.sourceDisplay,
                normalizedKey = formatted.normalizedKey,
                isTransformed = formatted.isTransformed,
                senderKindRes = formatted.senderKindRes,
                deliveryRes = formatted.deliveryRes,
                reasonRes = formatted.reasonRes,
                tone = formatted.tone,
            )
        }
    }

    private fun renderCard(
        sourceDisplay: String,
        normalizedKey: String,
        isTransformed: Boolean,
        @StringRes senderKindRes: Int,
        @StringRes deliveryRes: Int,
        @StringRes reasonRes: Int?,
        tone: SenderCheckTone,
    ) {
        val currentBinding = _binding ?: return
        val context = requireContext()
        val foregroundColor = ContextCompat.getColor(context, tone.foregroundColorRes)
        val containerColor = ContextCompat.getColor(context, tone.containerColorRes)

        currentBinding.senderCheckInput.isEnabled = true
        currentBinding.senderCheckRunButton.isEnabled = true
        currentBinding.senderCheckProgressGroup.isVisible = false
        currentBinding.senderCheckResultCard.isVisible = true
        currentBinding.senderCheckResultCard.strokeColor = foregroundColor
        currentBinding.senderCheckToneContainer.setCardBackgroundColor(containerColor)
        currentBinding.senderCheckToneIcon.setImageResource(tone.iconRes)
        currentBinding.senderCheckToneIcon.imageTintList = ColorStateList.valueOf(foregroundColor)

        currentBinding.senderCheckResult.setText(deliveryRes)
        currentBinding.senderCheckKindBadge.setText(senderKindRes)
        currentBinding.senderCheckNormalizedValue.text = if (isTransformed) {
            getString(R.string.ab_sender_check_normalized_arrow, sourceDisplay, normalizedKey)
        } else {
            normalizedKey
        }
        currentBinding.senderCheckNormalizedGroup.isVisible = normalizedKey.isNotEmpty()
        currentBinding.senderCheckReasonGroup.isVisible = reasonRes != null
        if (reasonRes != null) {
            currentBinding.senderCheckReason.setText(reasonRes)
        }
    }

    companion object {
        const val TAG: String = "SenderCheckDialog"

        @JvmStatic
        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            SenderCheckDialog().show(fragmentManager, TAG)
        }
    }
}
