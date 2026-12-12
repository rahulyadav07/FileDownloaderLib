package com.rahul.downloaderlib

/** Snapshot of one download: durable DB state merged with live in-memory progress. */
public class DownloadInfo internal constructor(
    public val id: DownloadId,
    public val url: String,
    public val tag: String?,
    public val destination: Destination,
    public val state: DownloadState,
    public val createdAtEpochMs: Long,
    public val updatedAtEpochMs: Long,
)
