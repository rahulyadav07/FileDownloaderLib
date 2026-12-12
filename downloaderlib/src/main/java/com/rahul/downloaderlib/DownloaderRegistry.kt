package com.rahul.downloaderlib

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.rahul.downloaderlib.core.DownloaderImpl

/**
 * Process-wide owner of the single engine. Workers and job services started in a fresh
 * process get the engine from here, never from an Activity or a DI graph.
 */
public object DownloaderRegistry {

    @Volatile
    private var instance: DownloaderImpl? = null

    public fun getOrInit(context: Context, factory: () -> Downloader): Downloader {
        instance?.let { return it }
        synchronized(this) {
            instance?.let { return it }
            val created = factory()
            // If the factory built through Downloader.Builder, install() already stored it.
            return instance ?: created
        }
    }

    internal fun install(builder: Downloader.Builder): Downloader = synchronized(this) {
        instance ?: DownloaderImpl.create(builder).also { instance = it }
    }

    /** Engine for workers/services: builds from the Application's ConfigProvider, or defaults. */
    internal fun impl(context: Context): DownloaderImpl {
        instance?.let { return it }
        val app = context.applicationContext
        val builder = (app as? Downloader.ConfigProvider)?.downloaderConfig(app) ?: Downloader.Builder(app)
        install(builder)
        return checkNotNull(instance)
    }

    @VisibleForTesting
    internal fun resetForTests() {
        synchronized(this) { instance = null }
    }
}
