package com.autowork.voice.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.autowork.voice.data.model.RecordingEntity

@Database(
    entities = [RecordingEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "autowork_voice.db",
            )
                .fallbackToDestructiveMigration()
                .build()
    }
}
