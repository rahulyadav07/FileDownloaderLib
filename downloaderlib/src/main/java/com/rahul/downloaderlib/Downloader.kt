package com.rahul.downloaderlib

import android.content.Context
import kotlinx.coroutines.flow.Flow

/**
 * Public facade of the library. Small, stable, Kotlin-first.
 *
 * Obtain an instance with [Downloader.Builder] (or [DownloaderRegistry.getOrInit]).
 * Only one engine exists per process; building twice returns the same instance.
 */
public interface Downloader {
    /** Idempotent when [DownloadRequest.dedupeKey] is set. Returns a durable id (row is persisted). */
    public suspend fun enqueue(request: DownloadRequest): DownloadId
    public fun observe(id: DownloadId): Flow<DownloadInfo?>
    public fun observeByTag(tag: String): Flow<List<DownloadInfo>>
    public suspend fun get(id: DownloadId): DownloadInfo?
    public suspend fun pause(id: DownloadId)
    public suspend fun resume(id: DownloadId)
    public suspend fun cancel(id: DownloadId, deletePartial: Boolean = true)
    public suspend fun retry(id: DownloadId)
    /** Removes the record and, by default, the downloaded file. */
    public suspend fun delete(id: DownloadId, deleteFile: Boolean = true)

    /**
     * Implement on your Application (same pattern as WorkManager's Configuration.Provider).
     * A worker started in a fresh process (after a kill or reboot) builds the engine from this,
     * so URL resolvers / transports are available before any UI or DI graph exists.
     */
    public interface ConfigProvider {
        public fun downloaderConfig(context: Context): Builder
    }

    public class Builder(context: Context) {
        internal val context: Context = context.applicationContext
        internal var transport: HttpTransport? = null
        internal var urlResolver: UrlResolver? = null
        internal var maxConcurrent: Int = 3
        internal var retryPolicy: RetryPolicy = ExponentialBackoff()
        internal var eventListener: DownloadEventListener = DownloadEventListener.NONE
        internal val interceptors: MutableList<DownloadInterceptor> = mutableListOf()
        internal val postProcessors: MutableList<PostProcessor> = mutableListOf()
        internal var notificationProvider: NotificationProvider? = null
        internal var useUserInitiatedJobs: Boolean = true

        public fun transport(transport: HttpTransport): Builder = apply { this.transport = transport }
        public fun urlResolver(resolver: UrlResolver): Builder = apply { this.urlResolver = resolver }
        public fun maxConcurrent(n: Int): Builder = apply {
            require(n in 1..8) { "maxConcurrent must be in 1..8" }
            maxConcurrent = n
        }
        public fun retryPolicy(policy: RetryPolicy): Builder = apply { retryPolicy = policy }
        public fun eventListener(listener: DownloadEventListener): Builder = apply { eventListener = listener }
        public fun addInterceptor(interceptor: DownloadInterceptor): Builder = apply { interceptors += interceptor }
        public fun addPostProcessor(processor: PostProcessor): Builder = apply { postProcessors += processor }
        public fun notificationProvider(provider: NotificationProvider): Builder = apply { notificationProvider = provider }
        /** API 34+: run user-visible downloads as user-initiated data transfer jobs. Default true. */
        public fun useUserInitiatedJobs(enabled: Boolean): Builder = apply { useUserInitiatedJobs = enabled }

        public fun build(): Downloader = DownloaderRegistry.install(this)
    }
}
