package com.rahul.downloaderlib

public sealed class DownloadError(public val retryable: Boolean) {
    public object Network : DownloadError(retryable = true) {
        override fun toString(): String = "Network"
    }
    public class Http(public val code: Int) : DownloadError(retryable = code == 408 || code == 429 || code >= 500) {
        override fun toString(): String = "Http($code)"
    }
    public class NotFound(public val code: Int) : DownloadError(retryable = false) {
        override fun toString(): String = "NotFound($code)"
    }
    public object Unauthorized : DownloadError(retryable = false) {
        override fun toString(): String = "Unauthorized"
    }
    /** Size or checksum mismatch after one automatic restart. */
    public object Corrupt : DownloadError(retryable = true) {
        override fun toString(): String = "Corrupt"
    }
    public object InsufficientStorage : DownloadError(retryable = true) {
        override fun toString(): String = "InsufficientStorage"
    }
    /** TLS / certificate pinning failure. Never retried automatically. */
    public object Security : DownloadError(retryable = false) {
        override fun toString(): String = "Security"
    }
    public class Unknown(public val message: String?) : DownloadError(retryable = true) {
        override fun toString(): String = "Unknown($message)"
    }
}
