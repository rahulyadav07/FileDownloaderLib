package com.rahul.downloader.di

import android.content.Context
import com.rahul.downloader.data.DefaultDownloadRepository
import com.rahul.downloader.data.DownloadRepository
import com.rahul.downloaderlib.Downloader
import com.rahul.downloaderlib.DownloaderRegistry

/**
 * Manual DI (no Hilt). The library must have ONE engine per process, so the
 * Downloader is obtained through the library's process-wide registry: the same
 * instance a WorkManager worker gets after process death or reboot.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val downloader: Downloader by lazy {
        DownloaderRegistry.getOrInit(appContext) {
            Downloader.Builder(appContext)
                .maxConcurrent(3)
                .build()
        }
    }

    val downloadRepository: DownloadRepository by lazy {
        DefaultDownloadRepository(downloader)
    }
}
