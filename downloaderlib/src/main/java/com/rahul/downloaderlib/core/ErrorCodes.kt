package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.DownloadError

/** Encodes [DownloadError] into (error_code, http_code, message) columns and back. */
internal object ErrorCodes {
    private const val NETWORK = 1
    private const val HTTP = 2
    private const val NOT_FOUND = 3
    private const val UNAUTHORIZED = 4
    private const val CORRUPT = 5
    private const val STORAGE = 6
    private const val SECURITY = 7
    private const val UNKNOWN = 8

    fun code(error: DownloadError): Int = when (error) {
        DownloadError.Network -> NETWORK
        is DownloadError.Http -> HTTP
        is DownloadError.NotFound -> NOT_FOUND
        DownloadError.Unauthorized -> UNAUTHORIZED
        DownloadError.Corrupt -> CORRUPT
        DownloadError.InsufficientStorage -> STORAGE
        DownloadError.Security -> SECURITY
        is DownloadError.Unknown -> UNKNOWN
    }

    fun http(error: DownloadError): Int? = when (error) {
        is DownloadError.Http -> error.code
        is DownloadError.NotFound -> error.code
        else -> null
    }

    fun message(error: DownloadError): String? = (error as? DownloadError.Unknown)?.message

    fun decode(code: Int?, http: Int?, message: String?): DownloadError = when (code) {
        NETWORK -> DownloadError.Network
        HTTP -> DownloadError.Http(http ?: 0)
        NOT_FOUND -> DownloadError.NotFound(http ?: 404)
        UNAUTHORIZED -> DownloadError.Unauthorized
        CORRUPT -> DownloadError.Corrupt
        STORAGE -> DownloadError.InsufficientStorage
        SECURITY -> DownloadError.Security
        else -> DownloadError.Unknown(message)
    }
}
