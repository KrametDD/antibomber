package com.defense.antibomber.ui.dashboard

import android.os.Build
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.data.FilterLogEntity
import com.defense.antibomber.data.FilterStats
import com.defense.antibomber.data.LogFilter
import com.defense.antibomber.ui.theme.AntiBomberThemeMode

data class SystemEnvironment(
    val isDefaultSmsApp: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val hasPostNotificationsPermission: Boolean = false,
    val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    val canNotify: Boolean
        get() = notificationsEnabled && (sdkInt < Build.VERSION_CODES.TIRAMISU || hasPostNotificationsPermission)
}

enum class HeroStatusTone {
    ACTIVE,
    INACTIVE,
    ATTENTION,
}

enum class HeroDescriptionKind {
    ROLE_REQUIRED,
    SHIELD_INACTIVE,
    CONTACTS_UNAVAILABLE_HISTORY,
    CONTACTS_UNAVAILABLE,
    NOTIFICATIONS_DISABLED,
    EMPTY_ALLOW_LIST,
    ACTIVE_WITH_CONTACTS,
    ACTIVE_ALLOW_LIST_ONLY,
}

data class HeroShieldState(
    val statusTone: HeroStatusTone = HeroStatusTone.ATTENTION,
    val isShieldEnabled: Boolean = false,
    val isDefaultSmsApp: Boolean = false,
    val descriptionKind: HeroDescriptionKind = HeroDescriptionKind.ROLE_REQUIRED,
    val showChangeDefaultSmsAction: Boolean = false,
)

enum class OnboardingStepId {
    DEFAULT_SMS_APP,
    CONTACTS_PERMISSION,
    NOTIFICATIONS,
    ENABLE_SHIELD,
}

data class OnboardingStepState(
    val id: OnboardingStepId,
    val isDone: Boolean,
)

data class OnboardingChecklistState(
    val steps: List<OnboardingStepState> = emptyList(),
    val completedCount: Int = steps.count { it.isDone },
    val totalCount: Int = steps.size,
    val isVisible: Boolean = completedCount < totalCount,
)

enum class LogEntryStatus {
    INTERCEPTED,
    SILENCED,
    DISCARDED,
    RESTORED,
}

data class LogItemUiModel(
    val entity: FilterLogEntity,
    val status: LogEntryStatus,
    val displaySender: String,
    val isUnknownSender: Boolean,
    val previewText: String?,
    val hasBody: Boolean,
    val canRestore: Boolean,
)

data class DashboardUiState(
    val hero: HeroShieldState = HeroShieldState(),
    val checklist: OnboardingChecklistState = OnboardingChecklistState(),
    val deliveryMode: DeliveryModeOption = DeliveryModeOption.SILENT,
    val keepIntercepted: Boolean = false,
    val showKeepIntercepted: Boolean = false,
    val stats: FilterStats = FilterStats(todayCount = 0, totalCount = 0, interceptedCount = 0),
    val selectedFilter: LogFilter = LogFilter.ALL,
    val searchQuery: String = "",
    val maskSendersInLog: Boolean = true,
    val hasAnyLogEntries: Boolean = false,
    val logItems: List<LogItemUiModel> = emptyList(),
    val themeMode: AntiBomberThemeMode = AntiBomberThemeMode.SYSTEM,
    val canClearLog: Boolean = false,
    val isRestoringSms: Boolean = false,
)

sealed interface DashboardEvent {
    data class ShowUndoDelete(val deleted: FilterLogEntity) : DashboardEvent

    data class SmsRestoreResult(
        val restored: Boolean,
        val missingSmsRole: Boolean = false,
    ) : DashboardEvent

    data class SenderAllowResult(val added: Boolean) : DashboardEvent

    data object LogCleared : DashboardEvent

    data object RequestTileSync : DashboardEvent
}

internal data class DashboardSettingsSnapshot(
    val isShieldEnabled: Boolean,
    val deliveryMode: SmsDeliveryPolicy.Mode,
    val keepIntercepted: Boolean,
    val allowPhonebook: Boolean,
    val maskSendersInLog: Boolean,
    val themeMode: AntiBomberThemeMode,
)

internal data class DashboardInputSnapshot(
    val environment: SystemEnvironment,
    val settings: DashboardSettingsSnapshot,
    val selectedFilter: LogFilter,
    val searchQuery: String,
    val isRestoringSms: Boolean,
)

internal data class DashboardRepoSnapshot(
    val logEntries: List<FilterLogEntity> = emptyList(),
    val hasAnyLogEntries: Boolean = false,
    val stats: FilterStats = FilterStats(todayCount = 0, totalCount = 0, interceptedCount = 0),
    val hasAllowListEntries: Boolean = false,
)

internal object DashboardStateReducer {
    fun reduce(
        inputs: DashboardInputSnapshot,
        repo: DashboardRepoSnapshot,
    ): DashboardUiState {
        val settings = inputs.settings
        val environment = inputs.environment
        val deliveryOption = DeliveryModeOption.forMode(settings.deliveryMode)
        val hero = buildHeroState(
            environment = environment,
            settings = settings,
            deliveryOption = deliveryOption,
            hasAllowListEntries = repo.hasAllowListEntries,
        )
        val checklist = buildChecklist(
            environment = environment,
            allowPhonebook = settings.allowPhonebook,
            isShieldEnabled = settings.isShieldEnabled,
        )
        val logItems = repo.logEntries.map { entry ->
            toLogItemUiModel(entry = entry, maskSendersInLog = settings.maskSendersInLog)
        }
        return DashboardUiState(
            hero = hero,
            checklist = checklist,
            deliveryMode = deliveryOption,
            keepIntercepted = settings.keepIntercepted,
            showKeepIntercepted = deliveryOption.supportsKeepIntercepted,
            stats = repo.stats,
            selectedFilter = inputs.selectedFilter,
            searchQuery = inputs.searchQuery,
            maskSendersInLog = settings.maskSendersInLog,
            hasAnyLogEntries = repo.hasAnyLogEntries,
            logItems = logItems,
            themeMode = settings.themeMode,
            canClearLog = repo.hasAnyLogEntries || repo.stats.totalCount > 0,
            isRestoringSms = inputs.isRestoringSms,
        )
    }

    fun resolveLogEntryStatus(entry: FilterLogEntity): LogEntryStatus = when {
        entry.isRestored -> LogEntryStatus.RESTORED
        entry.body != null -> LogEntryStatus.INTERCEPTED
        entry.decision == SmsDeliveryPolicy.Delivery.DISCARD.name -> LogEntryStatus.DISCARDED
        else -> LogEntryStatus.SILENCED
    }

    fun toLogItemUiModel(
        entry: FilterLogEntity,
        maskSendersInLog: Boolean,
    ): LogItemUiModel {
        val displaySender = (if (maskSendersInLog) entry.senderDisplay else entry.senderRaw).trim()
        val hasBody = entry.body != null
        return LogItemUiModel(
            entity = entry,
            status = resolveLogEntryStatus(entry),
            displaySender = displaySender,
            isUnknownSender = displaySender.isEmpty(),
            previewText = entry.body?.trim()?.takeIf { it.isNotEmpty() },
            hasBody = hasBody,
            canRestore = hasBody && !entry.isRestored && entry.senderRaw.isNotBlank(),
        )
    }

    private fun buildHeroState(
        environment: SystemEnvironment,
        settings: DashboardSettingsSnapshot,
        deliveryOption: DeliveryModeOption,
        hasAllowListEntries: Boolean,
    ): HeroShieldState {
        val isDefaultSmsApp = environment.isDefaultSmsApp
        val isShieldEnabled = settings.isShieldEnabled
        val contactsUnavailable = settings.allowPhonebook && !environment.hasContactsPermission

        val statusTone: HeroStatusTone
        val descriptionKind: HeroDescriptionKind
        when {
            !isDefaultSmsApp -> {
                statusTone = HeroStatusTone.ATTENTION
                descriptionKind = HeroDescriptionKind.ROLE_REQUIRED
            }
            !isShieldEnabled -> {
                statusTone = HeroStatusTone.INACTIVE
                descriptionKind = HeroDescriptionKind.SHIELD_INACTIVE
            }
            else -> {
                statusTone = HeroStatusTone.ACTIVE
                descriptionKind = resolveActiveDescription(
                    contactsUnavailable = contactsUnavailable,
                    keepInterceptedHistory = deliveryOption.supportsKeepIntercepted && settings.keepIntercepted,
                    canNotify = environment.canNotify,
                    allowPhonebook = settings.allowPhonebook,
                    hasAllowListEntries = hasAllowListEntries,
                )
            }
        }
        return HeroShieldState(
            statusTone = statusTone,
            isShieldEnabled = isShieldEnabled,
            isDefaultSmsApp = isDefaultSmsApp,
            descriptionKind = descriptionKind,
            showChangeDefaultSmsAction = isDefaultSmsApp,
        )
    }

    private fun resolveActiveDescription(
        contactsUnavailable: Boolean,
        keepInterceptedHistory: Boolean,
        canNotify: Boolean,
        allowPhonebook: Boolean,
        hasAllowListEntries: Boolean,
    ): HeroDescriptionKind = when {
        contactsUnavailable && keepInterceptedHistory -> HeroDescriptionKind.CONTACTS_UNAVAILABLE_HISTORY
        contactsUnavailable -> HeroDescriptionKind.CONTACTS_UNAVAILABLE
        !canNotify -> HeroDescriptionKind.NOTIFICATIONS_DISABLED
        !allowPhonebook && !hasAllowListEntries -> HeroDescriptionKind.EMPTY_ALLOW_LIST
        allowPhonebook -> HeroDescriptionKind.ACTIVE_WITH_CONTACTS
        else -> HeroDescriptionKind.ACTIVE_ALLOW_LIST_ONLY
    }

    private fun buildChecklist(
        environment: SystemEnvironment,
        allowPhonebook: Boolean,
        isShieldEnabled: Boolean,
    ): OnboardingChecklistState {
        val steps = listOf(
            OnboardingStepState(
                id = OnboardingStepId.DEFAULT_SMS_APP,
                isDone = environment.isDefaultSmsApp,
            ),
            OnboardingStepState(
                id = OnboardingStepId.CONTACTS_PERMISSION,
                isDone = !allowPhonebook || environment.hasContactsPermission,
            ),
            OnboardingStepState(
                id = OnboardingStepId.NOTIFICATIONS,
                isDone = environment.canNotify,
            ),
            OnboardingStepState(
                id = OnboardingStepId.ENABLE_SHIELD,
                isDone = isShieldEnabled,
            ),
        )
        val completedCount = steps.count { it.isDone }
        return OnboardingChecklistState(
            steps = steps,
            completedCount = completedCount,
            totalCount = steps.size,
            isVisible = completedCount < steps.size,
        )
    }
}
