package com.defense.antibomber.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "filter_log",
    indices = [
        Index(value = ["received_at"]),
        Index(value = ["decision"]),
        Index(value = ["entry_uuid"], unique = true),
    ],
)
data class FilterLogEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "entry_uuid")
    val entryUuid: String,
    @ColumnInfo(name = "sender_display")
    val senderDisplay: String,
    @ColumnInfo(name = "sender_raw")
    val senderRaw: String,
    @ColumnInfo(name = "decision")
    val decision: String,
    @ColumnInfo(name = "reason")
    val reason: String = "",
    @ColumnInfo(name = "body")
    val body: String? = null,
    @ColumnInfo(name = "subject")
    val subject: String = "",
    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int = -1,
    @ColumnInfo(name = "restored_sms_id")
    val restoredSmsId: Long? = null,
    @ColumnInfo(name = "is_restored")
    val isRestored: Boolean = false,
    @ColumnInfo(name = "restore_after_sms_id")
    val restoreAfterSmsId: Long? = null,
)
