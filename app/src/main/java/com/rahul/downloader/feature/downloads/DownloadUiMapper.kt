package com.rahul.downloader.feature.downloads

import com.rahul.downloaderlib.DownloadError
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloadState
import com.rahul.downloaderlib.NetworkPolicy
import com.rahul.downloaderlib.PauseReason
import java.util.Locale

/**
 * Maps the library's public model (DownloadInfo / DownloadState) to the screen model.
 * This is the only app class that knows about DownloadState, so library changes stay local.
 */
class DownloadUiMapper {

    fun map(info: DownloadInfo): DownloadItemUi {
        val id = info.id.value
        val title = info.url.substringBefore('?').substringAfterLast('/').ifBlank { info.url }

        return when (val s = info.state) {
            DownloadState.Queued -> DownloadItemUi(
                id, title, DownloadStatusUi.QUEUED, progress = null,
                statusText = "Queued", detailText = null,
                actions = setOf(DownloadAction.CANCEL),
            )

            is DownloadState.WaitingForNetwork -> DownloadItemUi(
                id, title, DownloadStatusUi.WAITING, progress = null,
                statusText = if (s.policy == NetworkPolicy.UNMETERED) "Waiting for Wi-Fi" else "Waiting for network",
                detailText = null,
                actions = setOf(DownloadAction.CANCEL),
            )

            is DownloadState.Running -> DownloadItemUi(
                id, title, DownloadStatusUi.RUNNING, progress = fraction(s.bytes, s.total),
                statusText = "Downloading · ${formatBytes(s.bytesPerSecond)}/s",
                detailText = progressText(s.bytes, s.total),
                actions = setOf(DownloadAction.PAUSE, DownloadAction.CANCEL),
            )

            is DownloadState.Paused -> DownloadItemUi(
                id, title, DownloadStatusUi.PAUSED, progress = fraction(s.bytes, s.total) ?: 0f,
                statusText = when (s.reason) {
                    PauseReason.INSUFFICIENT_STORAGE -> "Paused · not enough storage"
                    else -> "Paused"
                },
                detailText = progressText(s.bytes, s.total),
                actions = setOf(DownloadAction.RESUME, DownloadAction.CANCEL),
            )

            is DownloadState.RetryScheduled -> DownloadItemUi(
                id, title, DownloadStatusUi.RETRYING, progress = null,
                statusText = "Retrying (attempt ${s.attempt})",
                detailText = errorText(s.cause),
                actions = setOf(DownloadAction.CANCEL),
            )

            DownloadState.Verifying -> DownloadItemUi(
                id, title, DownloadStatusUi.VERIFYING, progress = null,
                statusText = "Verifying…", detailText = null,
                actions = emptySet(),
            )

            is DownloadState.Completed -> DownloadItemUi(
                id, title, DownloadStatusUi.COMPLETED, progress = 1f,
                statusText = "Completed", detailText = formatBytes(s.sizeBytes),
                actions = setOf(DownloadAction.OPEN, DownloadAction.DELETE),
                fileUri = s.uri.toString(),
            )

            is DownloadState.Failed -> DownloadItemUi(
                id, title, DownloadStatusUi.FAILED, progress = null,
                statusText = "Failed", detailText = errorText(s.error),
                actions = setOf(DownloadAction.RETRY, DownloadAction.DELETE),
            )

            DownloadState.Cancelled -> DownloadItemUi(
                id, title, DownloadStatusUi.CANCELLED, progress = null,
                statusText = "Cancelled", detailText = null,
                actions = setOf(DownloadAction.DELETE),
            )
        }
    }

    private fun errorText(error: DownloadError): String = when (error) {
        is DownloadError.NotFound -> "File not found on server"
        is DownloadError.Http -> "Server error"
        else -> "Something went wrong"
    }

    private fun fraction(bytes: Long, total: Long?): Float? =
        if (total == null || total <= 0L) null else (bytes.toDouble() / total).toFloat().coerceIn(0f, 1f)

    private fun progressText(bytes: Long, total: Long?): String =
        if (total == null || total <= 0L) formatBytes(bytes) else "${formatBytes(bytes)} / ${formatBytes(total)}"

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val units = arrayOf("KB", "MB", "GB", "TB")
            var value = bytes / 1024.0
            var i = 0
            while (value >= 1024 && i < units.lastIndex) { value /= 1024; i++ }
            return String.format(Locale.US, "%.1f %s", value, units[i])
        }
    }
}
