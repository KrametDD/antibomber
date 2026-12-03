package com.defense.antibomber.ui.lists

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberBottomSheetSenderEditBinding

enum class SenderEditMode {
    ADD,
    EDIT,
}

enum class SenderEditAction {
    ADD,
    EDIT,
    DELETE,
}

data class SenderEditResult(
    val action: SenderEditAction,
    val listType: SenderListType,
    val ruleId: Long,
    val rawInput: String,
)

class SenderEditBottomSheet : BottomSheetDialogFragment() {

    private var _binding: AntibomberBottomSheetSenderEditBinding? = null
    private val binding: AntibomberBottomSheetSenderEditBinding
        get() = checkNotNull(_binding) { "Binding is only valid between onCreateView and onDestroyView." }

    internal var regionResolver: (Context) -> String = { context -> PhoneNormalizer.resolveRegion(context) }

    val editMode: SenderEditMode
        get() = resolveMode(arguments?.getString(ARG_MODE))

    val listType: SenderListType
        get() = resolveListType(arguments?.getString(ARG_LIST_TYPE))

    val ruleId: Long
        get() = arguments?.getLong(ARG_RULE_ID, 0L) ?: 0L

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = AntibomberBottomSheetSenderEditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        AntiBomberInsets.applyBottomContentInsets(binding.senderEditContent, includeIme = true)

        configureForMode(savedInstanceState)

        binding.senderEditInput.doAfterTextChanged { editable ->
            val currentBinding = _binding ?: return@doAfterTextChanged
            currentBinding.senderEditInputLayout.error = null
            updatePreview(editable?.toString().orEmpty())
        }
        binding.btnSenderEditCancel.setOnClickListener {
            dismissAllowingStateLoss()
        }
        binding.btnSenderEditSave.setOnClickListener {
            submitInput()
        }
        binding.btnSenderEditDelete.setOnClickListener {
            dispatchResult(action = SenderEditAction.DELETE, rawInput = "")
            dismissAllowingStateLoss()
        }
        binding.senderEditInput.setOnEditorActionListener { _, actionId, event ->
            if (editMode != SenderEditMode.EDIT) return@setOnEditorActionListener false
            val isSubmitAction = actionId == EditorInfo.IME_ACTION_DONE ||
                (actionId == EditorInfo.IME_NULL &&
                    event?.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER)
            if (isSubmitAction) {
                submitInput()
                true
            } else {
                false
            }
        }

        updatePreview(binding.senderEditInput.text?.toString().orEmpty())
    }

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? BottomSheetDialog ?: return
        sheetDialog.behavior.skipCollapsed = true
        sheetDialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    fun showValidationError(@StringRes messageRes: Int) {
        val currentBinding = _binding ?: return
        currentBinding.senderEditInputLayout.error = getString(messageRes)
    }

    private fun configureForMode(savedInstanceState: Bundle?) {
        val input = binding.senderEditInput
        when (editMode) {
            SenderEditMode.ADD -> {
                binding.tvSenderEditTitle.setText(R.string.ab_sender_add_title)
                binding.senderEditInputLayout.hint = getString(R.string.ab_sender_hint)
                input.isSingleLine = false
                input.inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                input.minLines = ADD_MIN_LINES
                input.maxLines = ADD_MAX_LINES
                input.gravity = Gravity.TOP or Gravity.START
                input.imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
                binding.btnSenderEditSave.setText(R.string.ab_add_sender)
                binding.btnSenderEditDelete.isVisible = false
            }
            SenderEditMode.EDIT -> {
                binding.tvSenderEditTitle.setText(R.string.ab_edit_sender)
                binding.senderEditInputLayout.hint = getString(R.string.ab_sender_single_hint)
                input.isSingleLine = true
                input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                input.maxLines = 1
                input.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                input.imeOptions = EditorInfo.IME_ACTION_DONE
                binding.btnSenderEditSave.setText(R.string.ab_save_lists)
                binding.btnSenderEditDelete.isVisible = true

                if (savedInstanceState == null) {
                    val initialValue = arguments?.getString(ARG_INITIAL_DISPLAY).orEmpty()
                    input.setText(initialValue)
                    input.setSelection(initialValue.length)
                }
            }
        }
    }

    private fun updatePreview(rawInput: String) {
        val currentBinding = _binding ?: return
        if (rawInput.isBlank()) {
            currentBinding.senderPreviewCard.isVisible = false
            return
        }

        val preview = SenderInputPreviewParser.parse(rawInput, regionResolver(requireContext()))
        currentBinding.senderPreviewCard.isVisible = true

        val formattedLines = preview.items.joinToString(separator = "\n") { item ->
            if (item.isTransformed) {
                getString(R.string.ab_sender_check_normalized_arrow, item.rawDisplay, item.normalizedKey)
            } else {
                item.normalizedKey
            }
        }
        currentBinding.tvSenderPreviewItems.isVisible = preview.items.isNotEmpty()
        currentBinding.tvSenderPreviewItems.text = formattedLines

        currentBinding.tvSenderPreviewMore.isVisible = preview.overflowCount > 0
        if (preview.overflowCount > 0) {
            currentBinding.tvSenderPreviewMore.text = getString(R.string.ab_sender_preview_more, preview.overflowCount)
        }

        currentBinding.tvSenderPreviewInvalid.isVisible = preview.invalidCount > 0
        if (preview.invalidCount > 0) {
            currentBinding.tvSenderPreviewInvalid.text =
                getString(R.string.ab_sender_preview_invalid_count, preview.invalidCount)
        }
    }

    private fun submitInput() {
        val currentBinding = _binding ?: return
        val rawInput = currentBinding.senderEditInput.text?.toString().orEmpty()
        val preview = SenderInputPreviewParser.parse(rawInput, regionResolver(requireContext()))
        val nonBlankLines = LINE_BREAK_REGEX.split(rawInput).count { it.isNotBlank() }

        when {
            preview.totalValidCount == 0 -> {
                currentBinding.senderEditInputLayout.error = getString(R.string.ab_sender_missing)
            }
            editMode == SenderEditMode.EDIT && (nonBlankLines > 1 || preview.totalValidCount > 1) -> {
                currentBinding.senderEditInputLayout.error = getString(R.string.ab_sender_one_entry)
            }
            editMode == SenderEditMode.ADD -> {
                currentBinding.senderEditInputLayout.error = null
                dispatchResult(action = SenderEditAction.ADD, rawInput = rawInput)
                dismissAllowingStateLoss()
            }
            else -> {
                currentBinding.senderEditInputLayout.error = null
                dispatchResult(action = SenderEditAction.EDIT, rawInput = rawInput.trim())
            }
        }
    }

    private fun dispatchResult(action: SenderEditAction, rawInput: String) {
        val result = Bundle().apply {
            putString(RESULT_ACTION, action.name)
            putString(RESULT_LIST_TYPE, listType.name)
            putLong(RESULT_RULE_ID, ruleId)
            putString(RESULT_RAW_INPUT, rawInput)
        }
        parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
    }

    companion object {
        const val TAG: String = "SenderEditBottomSheet"
        const val REQUEST_KEY: String = "ab_sender_edit_action"
        const val RESULT_ACTION: String = "ab_sender_edit_action_type"
        const val RESULT_LIST_TYPE: String = "ab_sender_edit_list_type"
        const val RESULT_RULE_ID: String = "ab_sender_edit_rule_id"
        const val RESULT_RAW_INPUT: String = "ab_sender_edit_raw_input"

        private const val ARG_MODE: String = "arg_mode"
        private const val ARG_LIST_TYPE: String = "arg_list_type"
        private const val ARG_RULE_ID: String = "arg_rule_id"
        private const val ARG_INITIAL_DISPLAY: String = "arg_initial_display"

        private const val ADD_MIN_LINES: Int = 3
        private const val ADD_MAX_LINES: Int = 6
        private val LINE_BREAK_REGEX = Regex("\\R")

        fun newAddInstance(listType: SenderListType): SenderEditBottomSheet {
            return SenderEditBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, SenderEditMode.ADD.name)
                    putString(ARG_LIST_TYPE, listType.name)
                }
            }
        }

        fun newEditInstance(
            listType: SenderListType,
            rule: SenderRuleEntity,
        ): SenderEditBottomSheet {
            return SenderEditBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, SenderEditMode.EDIT.name)
                    putString(ARG_LIST_TYPE, listType.name)
                    putLong(ARG_RULE_ID, rule.id)
                    putString(ARG_INITIAL_DISPLAY, rule.displayLabel)
                }
            }
        }

        fun showAdd(fragmentManager: FragmentManager, listType: SenderListType) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            newAddInstance(listType).show(fragmentManager, TAG)
        }

        fun showEdit(
            fragmentManager: FragmentManager,
            listType: SenderListType,
            rule: SenderRuleEntity,
        ) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            newEditInstance(listType, rule).show(fragmentManager, TAG)
        }

        fun parseResult(bundle: Bundle): SenderEditResult? {
            val action = when (bundle.getString(RESULT_ACTION)) {
                SenderEditAction.ADD.name -> SenderEditAction.ADD
                SenderEditAction.EDIT.name -> SenderEditAction.EDIT
                SenderEditAction.DELETE.name -> SenderEditAction.DELETE
                else -> return null
            }
            return SenderEditResult(
                action = action,
                listType = resolveListType(bundle.getString(RESULT_LIST_TYPE)),
                ruleId = bundle.getLong(RESULT_RULE_ID, 0L),
                rawInput = bundle.getString(RESULT_RAW_INPUT).orEmpty(),
            )
        }

        private fun resolveMode(raw: String?): SenderEditMode = when (raw) {
            SenderEditMode.EDIT.name -> SenderEditMode.EDIT
            else -> SenderEditMode.ADD
        }

        private fun resolveListType(raw: String?): SenderListType = when (raw) {
            SenderListType.BLOCK.name -> SenderListType.BLOCK
            else -> SenderListType.ALLOW
        }
    }
}
