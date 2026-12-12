package com.rahul.downloaderlib.core

import android.net.Uri
import com.rahul.downloaderlib.Destination
import com.rahul.downloaderlib.DownloadId
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloadRequest
import com.rahul.downloaderlib.DownloadState
import com.rahul.downloaderlib.NetworkPolicy
import com.rahul.downloaderlib.PauseReason
import com.rahul.downloaderlib.store.DownloadEntity

/** Row ⇄ public model. Public types never leak Room or internal codes. */
internal object Mappers {
    private const val DEST_APP_FILES = 0
    private const val DEST_APP_CACHE = 1
    private const val DEST_PUBLIC = 2

    fun newEntity(request: DownloadRequest, id: String, now: Long): DownloadEntity {
        val (type, path, mime) = when (val d = request.destination) {
            is Destination.AppFiles -> Triple(DEST_APP_FILES, d.relativePath, null)
            is Destination.AppCache -> Triple(DEST_APP_CACHE, d.relativePath, null)
            is Destination.PublicDownloads -> Triple(DEST_PUBLIC, d.displayName, d.mimeType)
        }
        return DownloadEntity(
            id = id,
            dedupeKey = request.dedupeKey,
            url = request.url,
            resolvedUrl = null,
            headers = request.headers,
            destType = type,
            destPath = path,
            mimeType = mime,
            finalUri = null,
            status = Status.QUEUED,
            pauseReason = null,
            totalBytes = null,
            downloadedBytes = 0,
            strongEtag = null,
            lastModified = null,
            checksumAlgo = request.checksum?.algorithm?.name,
            checksumValue = request.checksum?.value,
            priority = request.priority.value,
            networkPolicy = request.networkPolicy.code,
            visibility = request.visibility.code,
            attempt = 0,
            nextRetryAt = null,
            restartCount = 0,
            integrityRetries = 0,
            errorCode = null,
            httpCode = null,
            errorMessage = null,
            tag = request.tag,
            createdAt = now,
            updatedAt = now,
        )
    }

    fun destinationOf(e: DownloadEntity): Destination = when (e.destType) {
        DEST_APP_CACHE -> Destination.AppCache(e.destPath)
        DEST_PUBLIC -> Destination.PublicDownloads(e.destPath, e.mimeType ?: "application/octet-stream")
        else -> Destination.AppFiles(e.destPath)
    }

    fun policyOf(code: Int): NetworkPolicy = NetworkPolicy.entries.firstOrNull { it.code == code } ?: NetworkPolicy.ANY

    private fun pauseReasonOf(code: Int?): PauseReason =
        PauseReason.entries.firstOrNull { it.code == code } ?: PauseReason.USER

    fun toInfo(e: DownloadEntity, live: ProgressTracker.Live? = null): DownloadInfo {
        val bytes = live?.bytes ?: e.downloadedBytes
        val state: DownloadState = when (e.status) {
            Status.QUEUED -> DownloadState.Queued
            Status.WAITING_NETWORK -> DownloadState.WaitingForNetwork(policyOf(e.networkPolicy))
            Status.RUNNING -> DownloadState.Running(bytes, e.totalBytes, live?.bytesPerSecond ?: 0L)
            Status.PAUSED -> DownloadState.Paused(bytes, e.totalBytes, pauseReasonOf(e.pauseReason))
            Status.RETRY_SCHEDULED -> DownloadState.RetryScheduled(
                attempt = e.attempt,
                atEpochMs = e.nextRetryAt ?: e.updatedAt,
                cause = ErrorCodes.decode(e.errorCode, e.httpCode, e.errorMessage),
            )
            Status.VERIFYING -> DownloadState.Verifying
            Status.COMPLETED -> DownloadState.Completed(
                uri = Uri.parse(e.finalUri.orEmpty()),
                sizeBytes = e.totalBytes ?: e.downloadedBytes,
            )
            Status.FAILED -> DownloadState.Failed(ErrorCodes.decode(e.errorCode, e.httpCode, e.errorMessage))
            else -> DownloadState.Cancelled
        }
        return DownloadInfo(
            id = DownloadId(e.id),
            url = e.url,
            tag = e.tag,
            destination = destinationOf(e),
            state = state,
            createdAtEpochMs = e.createdAt,
            updatedAtEpochMs = e.updatedAt,
        )
    }
}
