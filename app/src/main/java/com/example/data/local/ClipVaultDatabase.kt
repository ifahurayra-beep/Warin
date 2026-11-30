package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DownloadedVideoEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class ClipVaultDatabase : RoomDatabase() {
    abstract fun videoDao(): VideoDao

    companion object {
        @Volatile
        private var instance: ClipVaultDatabase? = null

        fun getInstance(context: Context): ClipVaultDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ClipVaultDatabase::class.java,
                    "clipvault_database",
                ).build().also { instance = it }
            }
        }
    }
}
