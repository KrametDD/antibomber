package com.defense.antibomber.ui.dashboard

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentManager
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.radiobutton.MaterialRadioButton
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberBottomSheetDeliveryModeBinding
import kotlin.math.roundToInt

class DeliveryModeBottomSheet : BottomSheetDialogFragment() {

    private var _binding: AntibomberBottomSheetDeliveryModeBinding? = null
    private val binding: AntibomberBottomSheetDeliveryModeBinding
        get() = checkNotNull(_binding) { "Binding is only valid between onCreateView and onDestroyView." }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = AntibomberBottomSheetDeliveryModeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        AntiBomberInsets.applyBottomContentInsets(binding.deliveryModeContent, includeIme = false)

        val selectedOption = DeliveryModeOption.fromModeName(arguments?.getString(ARG_SELECTED_MODE))
        DeliveryModeOption.ALL.forEach { option ->
            bindOption(option = option, isSelected = option.mode == selectedOption.mode)
        }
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

    private fun bindOption(option: DeliveryModeOption, isSelected: Boolean) {
        val context = requireContext()
        val row = rowViewsFor(option.mode)
        row.title.setText(option.titleRes)
        row.description.setText(option.descriptionRes)
        row.radio.isChecked = isSelected
        row.card.isSelected = isSelected

        val density = resources.displayMetrics.density
        val strokeColorRes = if (isSelected) R.color.ab_primary else R.color.ab_outline_variant
        val bgColorRes = if (isSelected) {
            R.color.ab_surface_container_high
        } else {
            R.color.ab_surface_container_low
        }
        val strokeDp = if (isSelected) SELECTED_STROKE_DP else DEFAULT_STROKE_DP
        row.card.strokeColor = ContextCompat.getColor(context, strokeColorRes)
        row.card.strokeWidth = (strokeDp * density).roundToInt()
        row.card.setCardBackgroundColor(ContextCompat.getColor(context, bgColorRes))

        row.card.setOnClickListener {
            val result = Bundle().apply {
                putString(RESULT_MODE_NAME, option.mode.name)
            }
            parentFragmentManager.setFragmentResult(REQUEST_KEY, result)
            dismissAllowingStateLoss()
        }
    }

    private fun rowViewsFor(mode: SmsDeliveryPolicy.Mode): OptionRowViews = when (mode) {
        SmsDeliveryPolicy.Mode.SILENT -> OptionRowViews(
            card = binding.optionSilentCard,
            radio = binding.optionSilentRadio,
            title = binding.optionSilentTitle,
            description = binding.optionSilentDesc,
        )
        SmsDeliveryPolicy.Mode.DISCARD_BLOCKED -> OptionRowViews(
            card = binding.optionDiscardBlockedCard,
            radio = binding.optionDiscardBlockedRadio,
            title = binding.optionDiscardBlockedTitle,
            description = binding.optionDiscardBlockedDesc,
        )
        SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST -> OptionRowViews(
            card = binding.optionDiscardOutsideCard,
            radio = binding.optionDiscardOutsideRadio,
            title = binding.optionDiscardOutsideTitle,
            description = binding.optionDiscardOutsideDesc,
        )
    }

    private data class OptionRowViews(
        val card: MaterialCardView,
        val radio: MaterialRadioButton,
        val title: TextView,
        val description: TextView,
    )

    companion object {
        const val TAG: String = "DeliveryModeBottomSheet"
        const val REQUEST_KEY: String = "ab_delivery_mode_request"
        const val RESULT_MODE_NAME: String = "ab_delivery_mode_name"

        private const val ARG_SELECTED_MODE: String = "arg_selected_mode"
        private const val DEFAULT_STROKE_DP: Float = 1f
        private const val SELECTED_STROKE_DP: Float = 2f

        fun newInstance(selectedMode: SmsDeliveryPolicy.Mode): DeliveryModeBottomSheet {
            return DeliveryModeBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_SELECTED_MODE, selectedMode.name)
                }
            }
        }

        fun show(fragmentManager: FragmentManager, selectedMode: SmsDeliveryPolicy.Mode) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            newInstance(selectedMode).show(fragmentManager, TAG)
        }

        fun parseResultMode(bundle: Bundle): SmsDeliveryPolicy.Mode? {
            val modeName = bundle.getString(RESULT_MODE_NAME) ?: return null
            return DeliveryModeOption.fromModeName(modeName).mode
        }
    }
}
