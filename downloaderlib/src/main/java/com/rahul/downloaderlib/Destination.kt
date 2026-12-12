package com.rahul.downloaderlib

public sealed interface Destination {
    /** filesDir/<relativePath>. No permission needed. */
    public class AppFiles(public val relativePath: String) : Destination
    /** cacheDir/<relativePath>. Evictable by the OS. */
    public class AppCache(public val relativePath: String) : Destination
    /** MediaStore.Downloads on API 29+ (app-specific external Downloads dir below 29). */
    public class PublicDownloads(public val displayName: String, public val mimeType: String) : Destination
}
