package com.defense.antibomber.ui.dashboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberBottomSheetLogDetailBinding

enum class LogDetailAction {
    RESTORE,
    ALLOW_SENDER,
    DELETE,
}

data class LogDetailResult(
    val action: LogDetailAction,
    val entityId: Long,
    val entryUuid: String,
    val senderRaw: String,
)

private data class LogDetailArgs(
    val senderDisplay: String,
    val senderRaw: String,
    val decision: String,
    val body: String?,
    val subject: String,
    val receivedAt: Long,
    val maskSenders: Boolean,
) {
    val hasBody: Boolean get() = body != null

    val canToggleSender: Boolean
        get() = maskSenders &&
            senderRaw.isNotEmpty() &&
            senderDisplay.isNotEmpty() &&
            senderRaw != senderDisplay

    fun resolveStatus(isRestored: Boolean): LogEntryStatus = when {
        isRestored -> LogEntryStatus.RESTORED
        hasBody -> LogEntryStatus.INTERCEPTED
        decision == SmsDeliveryPolicy.Delivery.DISCARD.name -> LogEntryStatus.DISCARDED
        else -> LogEntryStatus.SILENCED
    }

    fun resolveSenderText(isRevealed: Boolean, unknownLabel: String): String = when {
        senderDisplay.isEmpty() && senderRaw.isEmpty() -> unknownLabel
        isRevealed || !maskSenders -> senderRaw.ifEmpty { senderDisplay }
        else -> senderDisplay.ifEmpty { senderRaw }
    }
}

class LogItemDetailBottomSheet : BottomSheetDialogFragment() {

    private var _binding: AntibomberBottomSheetLogDetailBinding? = null
    private val binding: AntibomberBottomSheetLogDetailBinding
        get() = checkNotNull(_binding) { "Binding is only valid between onCreateView and onDestroyView." }

    private var isRestoredState: Boolean = false
    private var isRestoringState: Boolean = false
    private var isSenderRevealed: Boolean = false

    val entityId: Long
        get() = arguments?.getLong(ARG_ENTITY_ID, 0L) ?: 0L

    val entryUuid: String
        get() = arguments?.getString(ARG_ENTRY_UUID).orEmpty()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = AntibomberBottomSheetLogDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        AntiBomberInsets.applyBottomContentInsets(binding.logDetailContent, includeIme = false)

        val args = requireArguments()
        isRestoredState = savedInstanceState?.getBoolean(STATE_IS_RESTORED)
            ?: args.getBoolean(ARG_IS_RESTORED, false)
        isRestoringState = savedInstanceState?.getBoolean(STATE_IS_RESTORING)
            ?: args.getBoolean(ARG_IS_RESTORING_SMS, false)
        isSenderRevealed = savedInstanceState?.getBoolean(STATE_SENDER_REVEALED)
            ?: !args.getBoolean(ARG_MASK_SENDERS, true)

        binding.btnLogDetailToggleSender.setOnClickListener {
            isSenderRevealed = !isSenderRevealed
            renderUi()
        }
        binding.btnLogDetailRestore.setOnClickListener {
            if (isRestoringState) return@setOnClickListener
            isRestoringState = true
            renderUi()
            dispatchAction(LogDetailAction.RESTORE)
        }
        binding.btnLogDetailAllowSender.setOnClickListener {
            dispatchAction(LogDetailAction.ALLOW_SENDER)
        }
        binding.btnLogDetailCopy.setOnClickListener {
            val bodyText = requireArguments().getString(ARG_BODY).orEmpty()
            if (bodyText.isNotEmpty()) {
                val context = requireContext()
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText(getString(R.string.ab_intercepted_sms), bodyText),
                )
                Toast.makeText(context, R.string.ab_log_detail_text_copied, Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnLogDetailDelete.setOnClickListener {
            dispatchAction(LogDetailAction.DELETE)
            dismissAllowingStateLoss()
        }

        renderUi()
    }

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? BottomSheetDialog ?: return
        sheetDialog.behavior.skipCollapsed = true
        sheetDialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_IS_RESTORED, isRestoredState)
        outState.putBoolean(STATE_IS_RESTORING, isRestoringState)
        outState.putBoolean(STATE_SENDER_REVEALED, isSenderRevealed)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    fun updateRestoreState(isRestoring: Boolean, isRestored: Boolean = isRestoredState) {
        isRestoringState = isRestoring
        isRestoredState = isRestored
        if (_binding != null) {
            renderUi()
        }
    }

    private fun renderUi() {
        val currentBinding = _binding ?: return
        val context = requireContext()
        val rawArgs = requireArguments()
        val detail = LogDetailArgs(
            senderDisplay = rawArgs.getString(ARG_SENDER_DISPLAY).orEmpty().trim(),
            senderRaw = rawArgs.getString(ARG_SENDER_RAW).orEmpty().trim(),
            decision = rawArgs.getString(ARG_DECISION).orEmpty(),
            body = rawArgs.getString(ARG_BODY),
            subject = rawArgs.getString(ARG_SUBJECT).orEmpty().trim(),
            receivedAt = rawArgs.getLong(ARG_RECEIVED_AT, 0L),
            maskSenders = rawArgs.getBoolean(ARG_MASK_SENDERS, true),
        )

        val visuals = LogEntryPresentation.visualsFor(detail.resolveStatus(isRestoredState))
        val foregroundColor = ContextCompat.getColor(context, visuals.foregroundColorRes)
        val containerColor = ContextCompat.getColor(context, visuals.containerColorRes)
        currentBinding.logDetailStatusBadgeContainer.setCardBackgroundColor(containerColor)
        currentBinding.ivLogDetailStatusIcon.setImageResource(visuals.iconRes)
        currentBinding.ivLogDetailStatusIcon.imageTintList = ColorStateList.valueOf(foregroundColor)
        currentBinding.tvLogDetailStatusBadge.setText(visuals.labelRes)
        currentBinding.tvLogDetailStatusBadge.setTextColor(foregroundColor)

        currentBinding.tvLogDetailSender.text = detail.resolveSenderText(
            isRevealed = isSenderRevealed,
            unknownLabel = getString(R.string.ab_unknown_sender),
        )
        currentBinding.btnLogDetailToggleSender.isVisible = detail.canToggleSender
        if (detail.canToggleSender) {
            currentBinding.btnLogDetailToggleSender.setImageResource(
                if (isSenderRevealed) R.drawable.ab_ic_visibility_off else R.drawable.ab_ic_visibility,
            )
            currentBinding.btnLogDetailToggleSender.contentDescription = getString(
                if (isSenderRevealed) R.string.ab_log_hide_numbers else R.string.ab_log_show_full_numbers,
            )
        }

        currentBinding.logDetailSubjectGroup.isVisible = detail.subject.isNotEmpty()
        currentBinding.tvLogDetailSubject.text = detail.subject

        val formattedTime = LogTimeFormatter.formatFull(context, detail.receivedAt)
        currentBinding.logDetailTimeGroup.isVisible = formattedTime.isNotEmpty()
        currentBinding.tvLogDetailTime.text = formattedTime

        currentBinding.tvLogDetailBody.text = LogEntryPresentation.resolveDetailBodyText(
            context = context,
            body = detail.body,
            decision = detail.decision,
            isRestored = isRestoredState,
        )

        currentBinding.btnLogDetailRestore.isVisible =
            detail.hasBody && !isRestoredState && detail.senderRaw.isNotEmpty()
        currentBinding.btnLogDetailRestore.isEnabled = !isRestoringState
        currentBinding.btnLogDetailAllowSender.isVisible = detail.senderRaw.isNotEmpty()
        currentBinding.btnLogDetailCopy.isVisible = !detail.body.isNullOrEmpty()
        currentBinding.btnLogDetailDelete.isVisible = true
    }

    private fun dispatchAction(action: LogDetailAction) {
        val args = requireArguments()
        val result = Bundle().apply {
            putString(RESULT_ACTION, action.name)
            putLong(RESULT_ENTITY_ID, args.getLong(ARG_ENTITY_ID, 0L))
            putString(RESULT_ENTRY_UUID, args.getString(ARG_ENTRY_UUID).orEmpty())
            putString(RESULT_SENDER_RAW, args.getString(ARG_SENDER_RAW).orEmpty())
        }
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
    }

    companion object {
        const val TAG: String = "LogItemDetailBottomSheet"
        const val REQUEST_KEY: String = "ab_log_detail_action"
        const val RESULT_ACTION: String = "ab_log_detail_action_type"
        const val RESULT_ENTITY_ID: String = "ab_log_detail_entity_id"
        const val RESULT_ENTRY_UUID: String = "ab_log_detail_entry_uuid"
        const val RESULT_SENDER_RAW: String = "ab_log_detail_sender_raw"

        private const val ARG_ENTITY_ID: String = "arg_entity_id"
        private const val ARG_ENTRY_UUID: String = "arg_entry_uuid"
        private const val ARG_SENDER_DISPLAY: String = "arg_sender_display"
        private const val ARG_SENDER_RAW: String = "arg_sender_raw"
        private const val ARG_DECISION: String = "arg_decision"
        private const val ARG_BODY: String = "arg_body"
        private const val ARG_SUBJECT: String = "arg_subject"
        private const val ARG_RECEIVED_AT: String = "arg_received_at"
        private const val ARG_IS_RESTORED: String = "arg_is_restored"
        private const val ARG_MASK_SENDERS: String = "arg_mask_senders"
        private const val ARG_IS_RESTORING_SMS: String = "arg_is_restoring_sms"

        private const val STATE_IS_RESTORED: String = "state_is_restored"
        private const val STATE_IS_RESTORING: String = "state_is_restoring"
        private const val STATE_SENDER_REVEALED: String = "state_sender_revealed"

        fun newInstance(
            item: LogItemUiModel,
            maskSendersInLog: Boolean,
            isRestoringSms: Boolean = false,
        ): LogItemDetailBottomSheet {
            val entity = item.entity
            return LogItemDetailBottomSheet().apply {
                arguments = Bundle().apply {
                    putLong(ARG_ENTITY_ID, entity.id)
                    putString(ARG_ENTRY_UUID, entity.entryUuid)
                    putString(ARG_SENDER_DISPLAY, entity.senderDisplay)
                    putString(ARG_SENDER_RAW, entity.senderRaw)
                    putString(ARG_DECISION, entity.decision)
                    putString(ARG_BODY, entity.body)
                    putString(ARG_SUBJECT, entity.subject)
                    putLong(ARG_RECEIVED_AT, entity.receivedAt)
                    putBoolean(ARG_IS_RESTORED, entity.isRestored)
                    putBoolean(ARG_MASK_SENDERS, maskSendersInLog)
                    putBoolean(ARG_IS_RESTORING_SMS, isRestoringSms)
                }
            }
        }

        fun show(
            fragmentManager: FragmentManager,
            item: LogItemUiModel,
            maskSendersInLog: Boolean,
            isRestoringSms: Boolean = false,
        ) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            newInstance(
                item = item,
                maskSendersInLog = maskSendersInLog,
                isRestoringSms = isRestoringSms,
            ).show(fragmentManager, TAG)
        }

        fun parseResult(bundle: Bundle): LogDetailResult? {
            val actionName = bundle.getString(RESULT_ACTION) ?: return null
            val action = when (actionName) {
                LogDetailAction.RESTORE.name -> LogDetailAction.RESTORE
                LogDetailAction.ALLOW_SENDER.name -> LogDetailAction.ALLOW_SENDER
                LogDetailAction.DELETE.name -> LogDetailAction.DELETE
                else -> return null
            }
            return LogDetailResult(
                action = action,
                entityId = bundle.getLong(RESULT_ENTITY_ID, 0L),
                entryUuid = bundle.getString(RESULT_ENTRY_UUID).orEmpty(),
                senderRaw = bundle.getString(RESULT_SENDER_RAW).orEmpty(),
            )
        }
    }
}
