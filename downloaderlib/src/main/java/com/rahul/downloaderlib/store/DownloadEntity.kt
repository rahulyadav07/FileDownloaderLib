package com.rahul.downloaderlib.store

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One row = durable command + durable state of a download. The DB is the single source of truth. */
@Entity(
    tableName = "downloads",
    indices = [
        Index(value = ["dedupe_key"], unique = true),
        Index(value = ["status", "priority", "created_at"]),
        Index(value = ["tag"]),
    ],
)
internal data class DownloadEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "dedupe_key") val dedupeKey: String?,
    val url: String,
    @ColumnInfo(name = "resolved_url") val resolvedUrl: String?,
    val headers: Map<String, String>,
    @ColumnInfo(name = "dest_type") val destType: Int,
    @ColumnInfo(name = "dest_path") val destPath: String,
    @ColumnInfo(name = "mime_type") val mimeType: String?,
    @ColumnInfo(name = "final_uri") val finalUri: String?,
    val status: Int,
    @ColumnInfo(name = "pause_reason") val pauseReason: Int?,
    @ColumnInfo(name = "total_bytes") val totalBytes: Long?,
    @ColumnInfo(name = "downloaded_bytes") val downloadedBytes: Long,
    @ColumnInfo(name = "strong_etag") val strongEtag: String?,
    @ColumnInfo(name = "last_modified") val lastModified: String?,
    @ColumnInfo(name = "checksum_algo") val checksumAlgo: String?,
    @ColumnInfo(name = "checksum_value") val checksumValue: String?,
    val priority: Int,
    @ColumnInfo(name = "network_policy") val networkPolicy: Int,
    val visibility: Int,
    val attempt: Int,
    @ColumnInfo(name = "next_retry_at") val nextRetryAt: Long?,
    @ColumnInfo(name = "restart_count") val restartCount: Int,
    @ColumnInfo(name = "integrity_retries") val integrityRetries: Int,
    @ColumnInfo(name = "error_code") val errorCode: Int?,
    @ColumnInfo(name = "http_code") val httpCode: Int?,
    @ColumnInfo(name = "error_message") val errorMessage: String?,
    val tag: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
