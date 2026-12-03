package com.defense.antibomber.data

import androidx.room.TypeConverter
import com.defense.antibomber.domain.SenderKind

class AntiBomberTypeConverters {
    @TypeConverter
    fun fromSenderListType(value: SenderListType): String = value.name

    @TypeConverter
    fun toSenderListType(value: String): SenderListType = SenderListType.valueOf(value)

    @TypeConverter
    fun fromSenderKind(value: SenderKind): String = value.name

    @TypeConverter
    fun toSenderKind(value: String): SenderKind = SenderKind.valueOf(value)
}
