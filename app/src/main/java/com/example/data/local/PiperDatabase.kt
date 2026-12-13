package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [PiperVoiceEntity::class, RenderedClipEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PiperDatabase : RoomDatabase() {
    abstract fun voiceDao(): PiperVoiceDao
    abstract fun clipDao(): RenderedClipDao

    companion object {
        @Volatile
        private var INSTANCE: PiperDatabase? = null

        fun getInstance(context: Context): PiperDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PiperDatabase::class.java,
                    "piper_tts_local.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
