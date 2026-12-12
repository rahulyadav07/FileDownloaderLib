package com.rahul.downloaderlib.store

import com.rahul.downloaderlib.DownloadError
import com.rahul.downloaderlib.NetworkPolicy
import com.rahul.downloaderlib.PauseReason
import com.rahul.downloaderlib.core.DrainRequirement
import com.rahul.downloaderlib.core.ErrorCodes
import com.rahul.downloaderlib.core.Status
import com.rahul.downloaderlib.core.StateMachine
import kotlinx.coroutines.flow.Flow

/** Single source of truth for intent and durable progress. Thin, clock-aware wrapper over the DAO. */
internal class DownloadStore(
    private val dao: DownloadDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val converters = Converters()

    suspend fun insert(entity: DownloadEntity): Boolean = dao.insert(entity) != -1L
    suspend fun get(id: String): DownloadEntity? = dao.get(id)
    suspend fun getByDedupeKey(key: String): DownloadEntity? = dao.getByDedupeKey(key)
    fun observe(id: String): Flow<DownloadEntity?> = dao.observe(id)
    fun observeByTag(tag: String): Flow<List<DownloadEntity>> = dao.observeByTag(tag)
    fun observeActive(): Flow<List<DownloadEntity>> = dao.observeActive()

    suspend fun claimNext(maxPolicy: Int): DownloadEntity? = dao.claimNext(clock(), maxPolicy)
    suspend fun cas(id: String, from: List<Int>, to: Int): Boolean = dao.cas(id, from, to, clock()) == 1

    suspend fun checkpoint(id: String, bytes: Long) { dao.checkpoint(id, bytes, clock()) }
    suspend fun clearProgress(id: String) { dao.clearProgress(id, clock()) }
    suspend fun saveValidators(id: String, etag: String?, lastModified: String?, total: Long?) {
        dao.saveValidators(id, etag, lastModified, total, clock())
    }
    suspend fun setResolvedUrl(id: String, url: String, headers: Map<String, String>) {
        dao.setResolvedUrl(id, url, converters.headersToJson(headers), clock())
    }

    suspend fun markRetry(id: String, attempt: Int, delayMs: Long, cause: DownloadError): Boolean {
        val now = clock()
        return dao.markRetry(id, attempt, now + delayMs, ErrorCodes.code(cause), ErrorCodes.http(cause), now) == 1
    }

    suspend fun markFailed(id: String, error: DownloadError): Boolean =
        dao.markFailed(id, ErrorCodes.code(error), ErrorCodes.http(error), ErrorCodes.message(error), clock()) == 1

    suspend fun markPaused(id: String, reason: PauseReason, from: List<Int> = StateMachine.PAUSABLE): Boolean =
        dao.markPaused(id, reason.code, from, clock()) == 1

    suspend fun markWaitingNetwork(id: String): Boolean = cas(id, listOf(Status.RUNNING), Status.WAITING_NETWORK)

    suspend fun markCompleted(id: String, finalUri: String, size: Long): Boolean =
        dao.markCompleted(id, finalUri, size, clock()) == 1

    suspend fun requeue(id: String, from: List<Int>): Boolean = dao.requeue(id, from, clock()) == 1
    suspend fun resetForRestart(id: String) { dao.resetForRestart(id, clock()) }
    suspend fun incrementIntegrityRetries(id: String) { dao.incrementIntegrityRetries(id, clock()) }

    suspend fun parkUnmetNetwork(maxPolicy: Int) { dao.parkUnmetNetwork(maxPolicy, clock()) }
    suspend fun requeueOrphans(): Int = dao.requeueOrphans(clock())
    suspend fun requeueStoragePaused(): Int = dao.requeuePausedFor(PauseReason.INSUFFICIENT_STORAGE.code, clock())
    suspend fun nonTerminal(): List<DownloadEntity> = dao.nonTerminal()
    suspend fun allIds(): List<String> = dao.allIds()
    suspend fun countPending(): Int = dao.countPending()
    suspend fun hasUserVisibleWork(visibilityCode: Int): Boolean = dao.countActiveWithVisibility(visibilityCode) > 0
    suspend fun delete(id: String) { dao.delete(id) }

    /** ms until the earliest scheduled retry, or null if none. */
    suspend fun millisUntilNextRetry(): Long? = dao.nextRetryAt()?.let { (it - clock()).coerceAtLeast(0) }

    /** Why the queue can't make progress right now, so the host can schedule the right wake-up. */
    suspend fun blockedRequirements(maxPolicy: Int): List<DrainRequirement> = buildList {
        dao.minBlockedPolicy(maxPolicy)?.let { code ->
            add(DrainRequirement(NetworkPolicy.entries.first { it.code == code }, delayMs = 0, storageNotLow = false))
        }
        millisUntilNextRetry()?.let { delay ->
            add(DrainRequirement(NetworkPolicy.ANY, delayMs = delay, storageNotLow = false))
        }
        if (dao.countPausedFor(PauseReason.INSUFFICIENT_STORAGE.code) > 0) {
            add(DrainRequirement(NetworkPolicy.ANY, delayMs = STORAGE_RECHECK_MS, storageNotLow = true))
        }
    }

    private companion object {
        const val STORAGE_RECHECK_MS = 15 * 60 * 1000L
    }
}
