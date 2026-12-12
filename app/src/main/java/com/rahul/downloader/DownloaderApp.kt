package com.rahul.downloader

import android.app.Application
import com.rahul.downloader.di.AppContainer

class DownloaderApp : Application() {
    // Lazy: nothing heavy in onCreate (cold-start budget). Room/engine open on first use.
    val container: AppContainer by lazy { AppContainer(this) }
}
