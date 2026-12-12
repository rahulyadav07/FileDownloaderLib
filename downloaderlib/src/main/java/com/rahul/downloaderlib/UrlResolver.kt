package com.rahul.downloaderlib

/** Refreshes expiring signed URLs or tokens. Called before the first attempt and on 401/403. */
public interface UrlResolver {
    public suspend fun resolve(original: String, reason: ResolveReason): ResolvedUrl
}

public enum class ResolveReason { INITIAL, EXPIRED }

public class ResolvedUrl(
    public val url: String,
    public val headers: Map<String, String> = emptyMap(),
)
