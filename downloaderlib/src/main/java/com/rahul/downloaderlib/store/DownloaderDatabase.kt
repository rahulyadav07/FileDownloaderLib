package com.rahul.downloaderlib.store

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * Library-private DB file. The library owns its schema and migrations, separate from the host's DB.
 * Hosts should exclude "downloader.db" from Auto Backup: restored rows would point to files that don't exist.
 */
@Database(entities = [DownloadEntity::class], version = 1, exportSchema = true)
@TypeConverters(Converters::class)
internal abstract class DownloaderDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        const val NAME: String = "downloader.db"

        fun create(context: Context): DownloaderDatabase =
            Room.databaseBuilder(context.applicationContext, DownloaderDatabase::class.java, NAME)
                .enableMultiInstanceInvalidation()
                .build()
    }
}
