package com.rahul.downloader.data

import com.rahul.downloaderlib.Destination
import com.rahul.downloaderlib.DownloadId
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloadRequest
import com.rahul.downloaderlib.Downloader
import com.rahul.downloaderlib.NetworkPolicy
import com.rahul.downloaderlib.Priority
import com.rahul.downloaderlib.Visibility
import kotlinx.coroutines.flow.Flow

/**
 * App-side boundary over the downloader library. The ViewModel depends on this
 * interface only, so it can be unit-tested with a fake and the library can be swapped.
 */
interface DownloadRepository {
    fun observeDownloads(): Flow<List<DownloadInfo>>
    suspend fun startDownload(url: String, fileName: String, wifiOnly: Boolean): DownloadId
    suspend fun pause(id: String)
    suspend fun resume(id: String)
    suspend fun cancel(id: String)
    suspend fun retry(id: String)
    suspend fun delete(id: String)
}

class DefaultDownloadRepository(
    private val downloader: Downloader,
) : DownloadRepository {

    // The library exposes observation by tag, so every download started from this
    // screen shares one tag. Per-feature tags ("lecture:42") would work the same way.
    override fun observeDownloads(): Flow<List<DownloadInfo>> =
        downloader.observeByTag(TAG_USER_DOWNLOADS)

    override suspend fun startDownload(url: String, fileName: String, wifiOnly: Boolean): DownloadId {
        val request = DownloadRequest.Builder(
            url = url,
            destination = Destination.AppFiles(relativePath = "downloads/$fileName"),
        )
            .tag(TAG_USER_DOWNLOADS)
            .dedupeKey(url)                       // two taps on the same URL → one download
            .priority(Priority.NORMAL)
            .networkPolicy(if (wifiOnly) NetworkPolicy.UNMETERED else NetworkPolicy.ANY)
            .visibility(Visibility.USER_VISIBLE)  // user-initiated → notification / UIDT path
            .build()
        return downloader.enqueue(request)
    }

    override suspend fun pause(id: String) = downloader.pause(DownloadId(id))
    override suspend fun resume(id: String) = downloader.resume(DownloadId(id))
    override suspend fun cancel(id: String) = downloader.cancel(DownloadId(id), deletePartial = true)
    override suspend fun retry(id: String) = downloader.retry(DownloadId(id))
    override suspend fun delete(id: String) = downloader.delete(DownloadId(id), deleteFile = true)

    companion object {
        const val TAG_USER_DOWNLOADS = "app:user-downloads"
    }
}
