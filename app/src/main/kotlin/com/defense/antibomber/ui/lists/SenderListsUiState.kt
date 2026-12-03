package com.defense.antibomber.ui.lists

import com.defense.antibomber.data.SenderCounts
import com.defense.antibomber.data.SenderImportResult
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.data.UpdateSenderResult
import com.defense.antibomber.domain.SenderKind

enum class SenderBackupFormat {
    JSON_ALL,
    TXT_ACTIVE,
}

enum class ImportFailureReason {
    FORMAT_ERROR,
    FILE_TOO_LARGE,
    READ_ERROR,
}

data class SenderListsUiState(
    val selectedTab: SenderListType = SenderListType.ALLOW,
    val allowCount: Int = 0,
    val blockCount: Int = 0,
    val searchQuery: String = "",
    val allowPhonebook: Boolean = true,
    val hasContactsPermission: Boolean = true,
    val entries: List<SenderRuleEntity> = emptyList(),
    val hasAnyEntriesInActiveTab: Boolean = false,
    val isBusy: Boolean = false,
)

sealed interface SenderListsEvent {
    data class ShowUndoDelete(val deleted: SenderRuleEntity) : SenderListsEvent

    data class AddCompleted(
        val result: SenderImportResult,
        val isFromContact: Boolean = false,
    ) : SenderListsEvent

    data object EditSucceeded : SenderListsEvent

    data class EditFailed(val reason: UpdateSenderResult) : SenderListsEvent

    data class ExportCompleted(
        val format: SenderBackupFormat,
        val listType: SenderListType,
    ) : SenderListsEvent

    data object ExportFailed : SenderListsEvent

    data class ImportCompleted(
        val result: SenderImportResult,
        val wasEmptyFile: Boolean,
    ) : SenderListsEvent

    data class ImportFailed(val reason: ImportFailureReason) : SenderListsEvent
}

data class SenderPreviewItem(
    val rawDisplay: String,
    val normalizedKey: String,
    val kind: SenderKind,
    val isTransformed: Boolean,
)

data class SenderInputPreview(
    val items: List<SenderPreviewItem> = emptyList(),
    val totalValidCount: Int = 0,
    val duplicateInInputCount: Int = 0,
    val invalidCount: Int = 0,
    val overflowCount: Int = 0,
)

internal data class SenderListsInputSnapshot(
    val selectedTab: SenderListType,
    val searchQuery: String,
    val allowPhonebook: Boolean,
    val hasContactsPermission: Boolean,
    val isBusy: Boolean,
)

internal data class SenderListsRepoSnapshot(
    val counts: SenderCounts = SenderCounts(allowCount = 0, blockCount = 0),
    val entries: List<SenderRuleEntity> = emptyList(),
)
