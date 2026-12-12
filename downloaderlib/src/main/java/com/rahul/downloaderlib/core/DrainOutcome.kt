package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.NetworkPolicy

/** What a drain pass needs before it can make more progress. */
internal data class DrainRequirement(
    val policy: NetworkPolicy,
    val delayMs: Long = 0,
    val storageNotLow: Boolean = false,
)

internal sealed interface DrainOutcome {
    /** Nothing left to do. */
    data object Empty : DrainOutcome
    /** Work remains but needs a network, a retry timer or free storage. */
    data class Blocked(val requirements: List<DrainRequirement>) : DrainOutcome
}

internal sealed interface TaskOutcome {
    data object BytesComplete : TaskOutcome
    data class Restart(val reason: String) : TaskOutcome
    /** 408/429/5xx (code set) or an I/O error while online (code null). */
    data class Transient(val httpCode: Int?, val retryAfterMs: Long?) : TaskOutcome
    data object WaitingForNetwork : TaskOutcome
    data object CredentialsExpired : TaskOutcome
    data object InsufficientStorage : TaskOutcome
    data class Fatal(val error: com.rahul.downloaderlib.DownloadError) : TaskOutcome
}
