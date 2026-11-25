package com.example.stepcounterdemo.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [StepWindowEntity::class, SensorAnchorEntity::class],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun stepDao(): StepDao

    companion object {
        const val NAME = "steps_v2.db"

        @Volatile
        private var instance: AppDatabase? = null

        /** Schema changes must add a Migration; destructive fallback is deliberately not enabled. */
        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext, AppDatabase::class.java, NAME
                ).build().also { instance = it }
            }
    }
}
