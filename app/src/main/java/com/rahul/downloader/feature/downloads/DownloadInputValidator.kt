package com.rahul.downloader.feature.downloads

import java.net.URI

/** Validates the URL and derives a safe file name. Pure Kotlin. */
object DownloadInputValidator {

    sealed interface Result {
        data class Valid(val url: String, val fileName: String) : Result
        data class Invalid(val message: String) : Result
    }

    fun validate(rawUrl: String, rawFileName: String): Result {
        val url = rawUrl.trim()
        val uri = runCatching { URI(url) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || (scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
            return Result.Invalid("Enter a valid http(s) URL")
        }
        val fromUrl = uri.path.orEmpty().substringAfterLast('/')
        val name = rawFileName.trim().ifBlank { fromUrl }.ifBlank { "download_${System.currentTimeMillis()}" }
        return Result.Valid(url = url, fileName = sanitize(name))
    }

    // No path traversal ("../"), no characters that break file systems.
    private fun sanitize(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(120).ifBlank { "download" }
}
