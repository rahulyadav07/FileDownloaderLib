package com.rahul.downloaderlib

/** Metrics hook (like OkHttp's EventListener). Implementations must be fast and must not throw. */
public interface DownloadEventListener {
    public fun onEvent(event: DownloadEvent) {}

    public companion object {
        public val NONE: DownloadEventListener = object : DownloadEventListener {}
    }
}

public sealed interface DownloadEvent {
    public val id: DownloadId

    public class Enqueued(override val id: DownloadId, public val url: String) : DownloadEvent
    public class Started(override val id: DownloadId, public val offset: Long) : DownloadEvent
    public class Restarted(override val id: DownloadId, public val reason: String) : DownloadEvent
    public class RetryScheduled(override val id: DownloadId, public val attempt: Int, public val delayMs: Long) : DownloadEvent
    public class Paused(override val id: DownloadId, public val reason: PauseReason) : DownloadEvent
    public class Completed(override val id: DownloadId, public val sizeBytes: Long, public val durationMs: Long) : DownloadEvent
    public class Failed(override val id: DownloadId, public val error: DownloadError) : DownloadEvent
    public class Cancelled(override val id: DownloadId) : DownloadEvent
}
