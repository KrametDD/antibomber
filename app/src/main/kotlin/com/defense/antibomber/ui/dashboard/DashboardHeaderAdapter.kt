package com.defense.antibomber.ui.dashboard

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.defense.antibomber.data.LogFilter
import com.defense.antibomber.ui.theme.AntiBomberThemeMode
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberDashboardHeaderBinding
import java.util.Locale

data class DashboardHeaderCallbacks(
    val onShieldToggled: (Boolean) -> Unit,
    val onPrimarySmsAction: () -> Unit,
    val onOnboardingStepClick: (OnboardingStepId) -> Unit,
    val onDeliveryModeClick: () -> Unit,
    val onKeepInterceptedToggled: (Boolean) -> Unit,
    val onSenderListsClick: () -> Unit,
    val onSenderCheckClick: () -> Unit,
    val onCheckUpdatesClick: () -> Unit,
    val onDiagnosticsClick: () -> Unit,
    val onThemeModeClick: () -> Unit,
    val onChangeDefaultSmsClick: () -> Unit,
    val onToggleMaskSendersClick: () -> Unit,
    val onClearLogClick: () -> Unit,
    val onFilterSelected: (LogFilter) -> Unit,
    val onSearchQueryChanged: (String) -> Unit,
)

class DashboardHeaderAdapter(
    private val appVersionName: String,
    private val callbacks: DashboardHeaderCallbacks,
) : RecyclerView.Adapter<DashboardHeaderAdapter.HeaderViewHolder>() {

    private var currentState: DashboardUiState = DashboardUiState()

    fun submitState(state: DashboardUiState) {
        if (currentState == state) return
        currentState = state
        notifyItemChanged(0, PAYLOAD_STATE)
    }

    override fun getItemCount(): Int = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = AntibomberDashboardHeaderBinding.inflate(inflater, parent, false)
        return HeaderViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HeaderViewHolder, position: Int) {
        holder.bind(currentState)
    }

    override fun onBindViewHolder(
        holder: HeaderViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        holder.bind(currentState)
    }

    inner class HeaderViewHolder(
        private val binding: AntibomberDashboardHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var isBinding: Boolean = false

        init {
            binding.switchShield.setOnCheckedChangeListener { _, isChecked ->
                if (!isBinding) callbacks.onShieldToggled(isChecked)
            }
            binding.btnSmsRole.setOnClickListener { callbacks.onPrimarySmsAction() }
            binding.stepDefaultSms.setOnClickListener {
                callbacks.onOnboardingStepClick(OnboardingStepId.DEFAULT_SMS_APP)
            }
            binding.stepContacts.setOnClickListener {
                callbacks.onOnboardingStepClick(OnboardingStepId.CONTACTS_PERMISSION)
            }
            binding.stepNotifications.setOnClickListener {
                callbacks.onOnboardingStepClick(OnboardingStepId.NOTIFICATIONS)
            }
            binding.stepEnableShield.setOnClickListener {
                callbacks.onOnboardingStepClick(OnboardingStepId.ENABLE_SHIELD)
            }
            binding.rowDeliveryMode.setOnClickListener { callbacks.onDeliveryModeClick() }
            binding.rowKeepIntercepted.setOnClickListener {
                if (!isBinding) binding.switchKeepIntercepted.toggle()
            }
            binding.switchKeepIntercepted.setOnCheckedChangeListener { _, isChecked ->
                if (!isBinding) callbacks.onKeepInterceptedToggled(isChecked)
            }
            binding.btnSenderLists.setOnClickListener { callbacks.onSenderListsClick() }
            binding.btnSenderCheck.setOnClickListener { callbacks.onSenderCheckClick() }
            binding.btnCheckUpdates.setOnClickListener { callbacks.onCheckUpdatesClick() }
            binding.btnDiagnostics.setOnClickListener { callbacks.onDiagnosticsClick() }
            binding.rowThemeMode.setOnClickListener { callbacks.onThemeModeClick() }
            binding.btnDefaultApps.setOnClickListener { callbacks.onChangeDefaultSmsClick() }
            binding.btnToggleMaskSenders.setOnClickListener { callbacks.onToggleMaskSendersClick() }
            binding.btnClearLog.setOnClickListener { callbacks.onClearLogClick() }
            binding.chipGroupLogFilter.setOnCheckedStateChangeListener { _, checkedIds ->
                if (isBinding) return@setOnCheckedStateChangeListener
                val selected = when (checkedIds.firstOrNull()) {
                    R.id.chipFilterIntercepted -> LogFilter.INTERCEPTED
                    R.id.chipFilterSilenced -> LogFilter.SILENCED
                    R.id.chipFilterDiscarded -> LogFilter.DISCARDED
                    R.id.chipFilterRestored -> LogFilter.RESTORED
                    else -> LogFilter.ALL
                }
                callbacks.onFilterSelected(selected)
            }
            binding.historySearchInput.doAfterTextChanged { editable ->
                if (!isBinding) callbacks.onSearchQueryChanged(editable?.toString().orEmpty())
            }
            binding.historySearchInput.setOnEditorActionListener { view, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    view.clearFocus()
                    true
                } else {
                    false
                }
            }
        }

        fun bind(state: DashboardUiState) {
            isBinding = true
            try {
                bindHero(state.hero)
                bindChecklist(state.checklist)
                bindControls(state)
                bindHistoryHeader(state)
            } finally {
                isBinding = false
            }
        }

        private fun bindHero(hero: HeroShieldState) {
            val context = binding.root.context
            val (iconRes, fgRes, bgRes) = HERO_TONE_VISUALS.getValue(hero.statusTone)
            val fgColor = ContextCompat.getColor(context, fgRes)
            val bgColor = ContextCompat.getColor(context, bgRes)
            binding.heroStatusIconContainer.setCardBackgroundColor(bgColor)
            binding.ivHeroStatusIcon.setImageResource(iconRes)
            binding.ivHeroStatusIcon.imageTintList = ColorStateList.valueOf(fgColor)

            val titleRes = when {
                !hero.isDefaultSmsApp && hero.isShieldEnabled -> R.string.ab_role_required
                hero.isDefaultSmsApp && hero.isShieldEnabled -> R.string.ab_shield_active
                else -> R.string.ab_shield_inactive
            }
            binding.tvShieldStatus.setText(titleRes)
            binding.tvShieldStatus.setTextColor(fgColor)
            binding.tvShieldDesc.setText(HERO_DESCRIPTION_RES.getValue(hero.descriptionKind))

            if (binding.switchShield.isChecked != hero.isShieldEnabled) {
                binding.switchShield.isChecked = hero.isShieldEnabled
            }
            binding.btnSmsRole.setText(
                if (hero.isDefaultSmsApp) R.string.ab_open_inbox else R.string.ab_set_sms_default,
            )
        }

        private fun bindChecklist(checklist: OnboardingChecklistState) {
            val context = binding.root.context
            binding.onboardingCard.isVisible = checklist.isVisible
            if (!checklist.isVisible) return

            binding.tvOnboardingProgress.text = context.getString(
                R.string.ab_onboarding_progress,
                checklist.completedCount,
                checklist.totalCount,
            )
            val doneColor = ContextCompat.getColor(context, R.color.ab_status_active)
            val pendingColor = ContextCompat.getColor(context, R.color.ab_on_surface_variant)
            val stepMap = checklist.steps.associate { it.id to it.isDone }

            val stepIcons: List<Pair<OnboardingStepId, ImageView>> = listOf(
                OnboardingStepId.DEFAULT_SMS_APP to binding.ivStepDefaultSms,
                OnboardingStepId.CONTACTS_PERMISSION to binding.ivStepContacts,
                OnboardingStepId.NOTIFICATIONS to binding.ivStepNotifications,
                OnboardingStepId.ENABLE_SHIELD to binding.ivStepEnableShield,
            )
            stepIcons.forEach { (stepId, iconView) ->
                val isDone = stepMap[stepId] == true
                iconView.setImageResource(
                    if (isDone) R.drawable.ab_ic_check_circle else R.drawable.ab_ic_radio_unchecked,
                )
                iconView.imageTintList = ColorStateList.valueOf(if (isDone) doneColor else pendingColor)
            }
        }

        private fun bindControls(state: DashboardUiState) {
            val context = binding.root.context
            val locale = Locale.getDefault()
            binding.tvStatTodayValue.text = String.format(locale, "%d", state.stats.todayCount)
            binding.tvStatTotalValue.text = String.format(locale, "%d", state.stats.totalCount)
            binding.tvStatQuarantinedValue.text = String.format(locale, "%d", state.stats.interceptedCount)

            binding.tvDeliveryModeTitle.setText(state.deliveryMode.titleRes)
            binding.tvDeliveryModeDesc.setText(state.deliveryMode.descriptionRes)

            binding.rowKeepIntercepted.isVisible = state.showKeepIntercepted
            if (binding.switchKeepIntercepted.isChecked != state.keepIntercepted) {
                binding.switchKeepIntercepted.isChecked = state.keepIntercepted
            }

            binding.btnCheckUpdates.text = context.getString(R.string.ab_check_updates, appVersionName)
            val themeLabelRes = when (state.themeMode) {
                AntiBomberThemeMode.SYSTEM -> R.string.ab_theme_system
                AntiBomberThemeMode.LIGHT -> R.string.ab_theme_light
                AntiBomberThemeMode.DARK -> R.string.ab_theme_dark
            }
            binding.tvThemeModeValue.setText(themeLabelRes)
            binding.btnDefaultApps.isVisible = state.hero.showChangeDefaultSmsAction
        }

        private fun bindHistoryHeader(state: DashboardUiState) {
            val context = binding.root.context
            binding.btnToggleMaskSenders.setImageResource(
                if (state.maskSendersInLog) R.drawable.ab_ic_visibility else R.drawable.ab_ic_visibility_off,
            )
            binding.btnToggleMaskSenders.contentDescription = context.getString(
                if (state.maskSendersInLog) R.string.ab_log_show_full_numbers else R.string.ab_log_hide_numbers,
            )
            binding.btnClearLog.isVisible = state.canClearLog

            val expectedChipId = when (state.selectedFilter) {
                LogFilter.ALL -> R.id.chipFilterAll
                LogFilter.INTERCEPTED -> R.id.chipFilterIntercepted
                LogFilter.SILENCED -> R.id.chipFilterSilenced
                LogFilter.DISCARDED -> R.id.chipFilterDiscarded
                LogFilter.RESTORED -> R.id.chipFilterRestored
            }
            if (binding.chipGroupLogFilter.checkedChipId != expectedChipId) {
                binding.chipGroupLogFilter.check(expectedChipId)
            }

            val currentText = binding.historySearchInput.text?.toString().orEmpty()
            if (currentText != state.searchQuery) {
                binding.historySearchInput.setText(state.searchQuery)
                binding.historySearchInput.setSelection(state.searchQuery.length)
            }
        }
    }

    companion object {
        private const val PAYLOAD_STATE: String = "payload_state"

        private val HERO_TONE_VISUALS: Map<HeroStatusTone, Triple<Int, Int, Int>> = mapOf(
            HeroStatusTone.ACTIVE to Triple(
                R.drawable.ab_ic_shield_active,
                R.color.ab_status_active,
                R.color.ab_status_active_container,
            ),
            HeroStatusTone.INACTIVE to Triple(
                R.drawable.ab_ic_shield_inactive,
                R.color.ab_status_inactive,
                R.color.ab_status_inactive_container,
            ),
            HeroStatusTone.ATTENTION to Triple(
                R.drawable.ab_ic_shield_warning,
                R.color.ab_status_attention,
                R.color.ab_status_attention_container,
            ),
        )

        private val HERO_DESCRIPTION_RES: Map<HeroDescriptionKind, Int> = mapOf(
            HeroDescriptionKind.ROLE_REQUIRED to R.string.ab_role_description,
            HeroDescriptionKind.SHIELD_INACTIVE to R.string.ab_shield_desc_inactive,
            HeroDescriptionKind.CONTACTS_UNAVAILABLE_HISTORY to R.string.ab_contacts_unavailable_history,
            HeroDescriptionKind.CONTACTS_UNAVAILABLE to R.string.ab_contacts_unavailable_description,
            HeroDescriptionKind.NOTIFICATIONS_DISABLED to R.string.ab_notify_disabled_description,
            HeroDescriptionKind.EMPTY_ALLOW_LIST to R.string.ab_empty_allow_list_description,
            HeroDescriptionKind.ACTIVE_WITH_CONTACTS to R.string.ab_shield_desc_active_contacts,
            HeroDescriptionKind.ACTIVE_ALLOW_LIST_ONLY to R.string.ab_shield_desc_active,
        )
    }
}
