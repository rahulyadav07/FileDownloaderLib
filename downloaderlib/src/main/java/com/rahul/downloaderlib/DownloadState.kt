package com.rahul.downloaderlib

import android.net.Uri

public sealed interface DownloadState {
    public object Queued : DownloadState
    public class WaitingForNetwork(public val policy: NetworkPolicy) : DownloadState
    public class Running(public val bytes: Long, public val total: Long?, public val bytesPerSecond: Long) : DownloadState
    public class Paused(public val bytes: Long, public val total: Long?, public val reason: PauseReason) : DownloadState
    public class RetryScheduled(public val attempt: Int, public val atEpochMs: Long, public val cause: DownloadError) : DownloadState
    public object Verifying : DownloadState
    public class Completed(public val uri: Uri, public val sizeBytes: Long) : DownloadState
    public class Failed(public val error: DownloadError) : DownloadState
    public object Cancelled : DownloadState
}
