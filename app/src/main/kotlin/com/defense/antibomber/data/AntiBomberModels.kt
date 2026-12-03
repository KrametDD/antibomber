package com.defense.antibomber.data

import androidx.room.ColumnInfo
import kotlinx.serialization.Serializable

enum class SenderListType {
    ALLOW,
    BLOCK,
}

enum class LogFilter {
    ALL,
    INTERCEPTED,
    SILENCED,
    DISCARDED,
    RESTORED,
}

data class FilterStats(
    val todayCount: Int,
    val totalCount: Int,
    val interceptedCount: Int,
)

data class SenderCounts(
    val allowCount: Int,
    val blockCount: Int,
)

data class SenderImportResult(
    val added: Int,
    val duplicates: Int,
    val invalid: Int,
    val formatError: Boolean = false,
)

enum class UpdateSenderResult {
    UPDATED,
    DUPLICATE,
    INVALID,
    NOT_FOUND,
}

@Serializable
data class SenderBackupEntry(
    val key: String,
    val label: String,
)

@Serializable
data class SenderListsBackup(
    val version: Int = 1,
    val allow: List<SenderBackupEntry> = emptyList(),
    val block: List<SenderBackupEntry> = emptyList(),
)

data class SenderListTypeCount(
    @ColumnInfo(name = "list_type")
    val listType: SenderListType,
    @ColumnInfo(name = "count")
    val count: Int,
)
