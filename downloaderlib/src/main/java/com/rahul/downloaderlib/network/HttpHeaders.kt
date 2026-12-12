package com.rahul.downloaderlib.network

/** Pure header parsing, unit-tested. */
internal object HttpHeaders {

    /** "bytes 100-199/200" → 100. */
    fun contentRangeStart(value: String?): Long? =
        value?.trim()?.removePrefix("bytes")?.trim()?.substringBefore('-')?.toLongOrNull()

    /** "bytes 100-199/200" → 200 ("*" → null). */
    fun contentRangeTotal(value: String?): Long? =
        value?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

    /** If-Range requires a STRONG validator: weak ETags (W/"…") must not be sent. */
    fun strongEtag(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/") }

    /** Retry-After in seconds (HTTP-date form is ignored → backoff policy decides). */
    fun retryAfterMs(value: String?): Long? =
        value?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1000)
}
