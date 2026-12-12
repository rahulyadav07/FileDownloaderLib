package com.rahul.downloaderlib.store

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.rahul.downloaderlib.core.Status
import com.rahul.downloaderlib.core.StateMachine
import kotlinx.coroutines.flow.Flow

/** Every status change is a compare-and-set: `UPDATE … WHERE id = ? AND status IN (…)`. */
@Dao
internal abstract class DownloadDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(entity: DownloadEntity): Long

    @Query("SELECT * FROM downloads WHERE id = :id")
    abstract suspend fun get(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE dedupe_key = :key")
    abstract suspend fun getByDedupeKey(key: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE id = :id")
    abstract fun observe(id: String): Flow<DownloadEntity?>

    @Query("SELECT * FROM downloads WHERE tag = :tag ORDER BY created_at DESC")
    abstract fun observeByTag(tag: String): Flow<List<DownloadEntity>>

    @Query(
        "SELECT * FROM downloads WHERE status IN (${Status.QUEUED}, ${Status.WAITING_NETWORK}, " +
            "${Status.RUNNING}, ${Status.RETRY_SCHEDULED}, ${Status.VERIFYING}) ORDER BY priority DESC, created_at ASC"
    )
    abstract fun observeActive(): Flow<List<DownloadEntity>>

    @Query(
        "SELECT * FROM downloads WHERE status IN (${Status.QUEUED}, ${Status.WAITING_NETWORK}, ${Status.RETRY_SCHEDULED}) " +
            "AND (next_retry_at IS NULL OR next_retry_at <= :now) AND network_policy <= :maxPolicy " +
            "ORDER BY priority DESC, created_at ASC LIMIT 1"
    )
    abstract suspend fun nextRunnable(now: Long, maxPolicy: Int): DownloadEntity?

    @Query("UPDATE downloads SET status = :to, updated_at = :now WHERE id = :id AND status IN (:from)")
    abstract suspend fun cas(id: String, from: List<Int>, to: Int, now: Long): Int

    /** Atomic claim: SELECT best candidate, then CAS it to RUNNING. Two drainers can never claim one row. */
    @Transaction
    open suspend fun claimNext(now: Long, maxPolicy: Int): DownloadEntity? {
        val candidate = nextRunnable(now, maxPolicy) ?: return null
        return if (cas(candidate.id, StateMachine.RUNNABLE, Status.RUNNING, now) == 1) {
            candidate.copy(status = Status.RUNNING, updatedAt = now)
        } else {
            null
        }
    }

    /** Progress is written without touching status (pause/cancel may have changed it). */
    @Query("UPDATE downloads SET downloaded_bytes = :bytes, updated_at = :now WHERE id = :id AND status != ${Status.CANCELLED}")
    abstract suspend fun checkpoint(id: String, bytes: Long, now: Long): Int

    @Query("UPDATE downloads SET downloaded_bytes = 0, updated_at = :now WHERE id = :id")
    abstract suspend fun clearProgress(id: String, now: Long): Int

    @Query(
        "UPDATE downloads SET strong_etag = :etag, last_modified = :lastModified, " +
            "total_bytes = COALESCE(:total, total_bytes), updated_at = :now WHERE id = :id"
    )
    abstract suspend fun saveValidators(id: String, etag: String?, lastModified: String?, total: Long?, now: Long): Int

    @Query("UPDATE downloads SET resolved_url = :url, headers = :headersJson, updated_at = :now WHERE id = :id")
    abstract suspend fun setResolvedUrl(id: String, url: String, headersJson: String, now: Long): Int

    @Query(
        "UPDATE downloads SET status = ${Status.RETRY_SCHEDULED}, attempt = :attempt, next_retry_at = :nextRetryAt, " +
            "error_code = :errorCode, http_code = :httpCode, error_message = NULL, updated_at = :now " +
            "WHERE id = :id AND status = ${Status.RUNNING}"
    )
    abstract suspend fun markRetry(id: String, attempt: Int, nextRetryAt: Long, errorCode: Int, httpCode: Int?, now: Long): Int

    @Query(
        "UPDATE downloads SET status = ${Status.FAILED}, error_code = :errorCode, http_code = :httpCode, " +
            "error_message = :message, next_retry_at = NULL, updated_at = :now " +
            "WHERE id = :id AND status IN (${Status.RUNNING}, ${Status.VERIFYING})"
    )
    abstract suspend fun markFailed(id: String, errorCode: Int, httpCode: Int?, message: String?, now: Long): Int

    @Query(
        "UPDATE downloads SET status = ${Status.PAUSED}, pause_reason = :reason, updated_at = :now " +
            "WHERE id = :id AND status IN (:from)"
    )
    abstract suspend fun markPaused(id: String, reason: Int, from: List<Int>, now: Long): Int

    @Query(
        "UPDATE downloads SET status = ${Status.COMPLETED}, final_uri = :finalUri, total_bytes = :size, " +
            "downloaded_bytes = :size, error_code = NULL, updated_at = :now WHERE id = :id AND status = ${Status.VERIFYING}"
    )
    abstract suspend fun markCompleted(id: String, finalUri: String, size: Long, now: Long): Int

    /** Back to QUEUED with a fresh attempt budget (resume, retry, re-enqueue). */
    @Query(
        "UPDATE downloads SET status = ${Status.QUEUED}, attempt = 0, integrity_retries = 0, next_retry_at = NULL, " +
            "pause_reason = NULL, error_code = NULL, http_code = NULL, error_message = NULL, updated_at = :now " +
            "WHERE id = :id AND status IN (:from)"
    )
    abstract suspend fun requeue(id: String, from: List<Int>, now: Long): Int

    /** Discard bytes (server ignored Range, validator changed, corrupt file). */
    @Query(
        "UPDATE downloads SET downloaded_bytes = 0, strong_etag = NULL, last_modified = NULL, " +
            "restart_count = restart_count + 1, updated_at = :now WHERE id = :id"
    )
    abstract suspend fun resetForRestart(id: String, now: Long): Int

    @Query("UPDATE downloads SET integrity_retries = integrity_retries + 1, updated_at = :now WHERE id = :id")
    abstract suspend fun incrementIntegrityRetries(id: String, now: Long): Int

    /** Queued rows that the current network can't serve become WAITING_NETWORK (visible to the UI). */
    @Query(
        "UPDATE downloads SET status = ${Status.WAITING_NETWORK}, updated_at = :now " +
            "WHERE status = ${Status.QUEUED} AND network_policy > :maxPolicy"
    )
    abstract suspend fun parkUnmetNetwork(maxPolicy: Int, now: Long): Int

    /** Reconciler: the engine is single-process, so RUNNING/VERIFYING at startup means orphaned. */
    @Query(
        "UPDATE downloads SET status = ${Status.QUEUED}, updated_at = :now " +
            "WHERE status IN (${Status.RUNNING}, ${Status.VERIFYING})"
    )
    abstract suspend fun requeueOrphans(now: Long): Int

    @Query(
        "UPDATE downloads SET status = ${Status.QUEUED}, pause_reason = NULL, updated_at = :now " +
            "WHERE status = ${Status.PAUSED} AND pause_reason = :reason"
    )
    abstract suspend fun requeuePausedFor(reason: Int, now: Long): Int

    @Query(
        "SELECT * FROM downloads WHERE status IN (${Status.QUEUED}, ${Status.WAITING_NETWORK}, ${Status.RUNNING}, " +
            "${Status.PAUSED}, ${Status.RETRY_SCHEDULED}, ${Status.VERIFYING})"
    )
    abstract suspend fun nonTerminal(): List<DownloadEntity>

    @Query("SELECT id FROM downloads")
    abstract suspend fun allIds(): List<String>

    @Query(
        "SELECT MIN(network_policy) FROM downloads WHERE status IN (${Status.QUEUED}, ${Status.WAITING_NETWORK}) " +
            "AND network_policy > :maxPolicy"
    )
    abstract suspend fun minBlockedPolicy(maxPolicy: Int): Int?

    @Query("SELECT MIN(next_retry_at) FROM downloads WHERE status = ${Status.RETRY_SCHEDULED}")
    abstract suspend fun nextRetryAt(): Long?

    @Query("SELECT COUNT(*) FROM downloads WHERE status = ${Status.PAUSED} AND pause_reason = :reason")
    abstract suspend fun countPausedFor(reason: Int): Int

    @Query(
        "SELECT COUNT(*) FROM downloads WHERE status IN (${Status.QUEUED}, ${Status.WAITING_NETWORK}, " +
            "${Status.RETRY_SCHEDULED})"
    )
    abstract suspend fun countPending(): Int

    @Query(
        "SELECT COUNT(*) FROM downloads WHERE visibility = :visibility AND status IN (${Status.QUEUED}, " +
            "${Status.WAITING_NETWORK}, ${Status.RUNNING}, ${Status.RETRY_SCHEDULED}, ${Status.VERIFYING})"
    )
    abstract suspend fun countActiveWithVisibility(visibility: Int): Int

    @Query("DELETE FROM downloads WHERE id = :id")
    abstract suspend fun delete(id: String): Int
}
