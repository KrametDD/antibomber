package com.defense.antibomber.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        FilterLogEntity::class,
        SenderRuleEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(AntiBomberTypeConverters::class)
abstract class AntiBomberDatabase : RoomDatabase() {
    abstract fun filterLogDao(): FilterLogDao

    abstract fun senderRuleDao(): SenderRuleDao

    companion object {
        const val DATABASE_NAME: String = "antibomber.db"

        @Volatile
        private var instance: AntiBomberDatabase? = null

        @JvmStatic
        fun getInstance(context: Context): AntiBomberDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context = context.applicationContext,
                    klass = AntiBomberDatabase::class.java,
                    name = DATABASE_NAME,
                ).build().also { instance = it }
            }
        }
    }
}
