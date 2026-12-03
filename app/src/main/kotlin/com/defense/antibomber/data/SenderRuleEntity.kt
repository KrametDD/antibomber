package com.defense.antibomber.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.defense.antibomber.domain.SenderKind

@Entity(
    tableName = "sender_rules",
    indices = [
        Index(value = ["list_type", "normalized_key"], unique = true),
    ],
)
data class SenderRuleEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "list_type")
    val listType: SenderListType,
    @ColumnInfo(name = "normalized_key")
    val normalizedKey: String,
    @ColumnInfo(name = "display_label")
    val displayLabel: String,
    @ColumnInfo(name = "kind")
    val kind: SenderKind,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = 0L,
)
