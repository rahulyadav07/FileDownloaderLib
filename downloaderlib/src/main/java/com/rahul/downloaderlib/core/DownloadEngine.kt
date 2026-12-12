package com.rahul.downloaderlib.core

import android.os.SystemClock
import com.rahul.downloaderlib.DownloadError
import com.rahul.downloaderlib.DownloadEvent
import com.rahul.downloaderlib.DownloadEventListener
import com.rahul.downloaderlib.DownloadId
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.NotificationProvider
import com.rahul.downloaderlib.PauseReason
import com.rahul.downloaderlib.PostProcessor
import com.rahul.downloaderlib.ResolveReason
import com.rahul.downloaderlib.RetryPolicy
import com.rahul.downloaderlib.UrlResolver
import com.rahul.downloaderlib.Visibility
import com.rahul.downloaderlib.io.FilePublisher
import com.rahul.downloaderlib.io.FileSink
import com.rahul.downloaderlib.io.IntegrityVerifier
import com.rahul.downloaderlib.network.NetworkMonitor
import com.rahul.downloaderlib.store.DownloadEntity
import com.rahul.downloaderlib.store.DownloadStore
import com.rahul.downloaderlib.work.ExecutionHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

internal class EngineConfig(
    val maxConcurrent: Int,
    val retryPolicy: RetryPolicy,
    val urlResolver: UrlResolver?,
    val postProcessors: List<PostProcessor>,
    val listener: DownloadEventListener,
)

/**
 * Claims runnable rows, enforces concurrency, runs tasks, schedules retries.
 * The DB row is the durable command; this class is a disposable cache of "what runs right now".
 */
internal class DownloadEngine(
    private val store: DownloadStore,
    private val taskFactory: (DownloadEntity) -> DownloadTask,
    private val network: NetworkMonitor,
    private val progress: ProgressTracker,
    private val verifier: IntegrityVerifier,
    private val publisher: FilePublisher,
    private val fileSink: FileSink,
    private val aggregator: StateAggregator,
    private val config: EngineConfig,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val reconciled: Deferred<Unit>,
    val host: ExecutionHost,
    val notifications: NotificationProvider,
) {
    private class RunningTask(val job: Job, val networkPolicy: Int)

    // Acquired BEFORE claiming a row, so we never claim work we can't run.
    private val permits = Semaphore(config.maxConcurrent)
    private val running = ConcurrentHashMap<String, RunningTask>()
    private val wakeups = Channel<Unit>(Channel.CONFLATED) // enqueue, task finished, network change
    private val drainLock = Any()
    private var activeDrain: Deferred<DrainOutcome>? = null

    init {
        scope.launch {
            network.changes.collect { status ->
                // A running task whose policy no longer fits (Wi-Fi → cellular with UNMETERED) is parked.
                for ((id, task) in running.entries) {
                    if (task.networkPolicy > status.maxPolicyAllowed && store.markWaitingNetwork(id)) task.job.cancel()
                }
                wake()
            }
        }
    }

    fun wake() {
        wakeups.trySend(Unit)
    }

    fun observeActive(): Flow<List<DownloadInfo>> = aggregator.observeActive()

    suspend fun hasUserVisibleWork(): Boolean = store.hasUserVisibleWork(Visibility.USER_VISIBLE.code)

    /** Cancels the in-memory job; the caller has already written the new status (pause/cancel/delete). */
    suspend fun stopRunning(id: String) {
        running[id]?.job?.cancelAndJoin()
    }

    /**
     * Suspends until the queue is empty or blocked. Runs inside the caller's scope (worker / job),
     * so the system stopping the worker cancels every task. One drain loop per process: a second
     * caller just wakes the active loop and waits for it.
     */
    suspend fun drain(resumeStoragePaused: Boolean = false): DrainOutcome {
        reconciled.await()
        if (resumeStoragePaused) store.requeueStoragePaused()

        val existing = synchronized(drainLock) { activeDrain?.takeIf { it.isActive } }
        if (existing != null) {
            wake()
            try {
                existing.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // rethrow only if WE were cancelled
            }
            return DrainOutcome.Empty
        }

        return coroutineScope {
            val loop = async(io, start = CoroutineStart.LAZY) { drainLoop(this) }
            synchronized(drainLock) { activeDrain = loop }
            try {
                loop.await()
            } finally {
                synchronized(drainLock) { if (activeDrain === loop) activeDrain = null }
            }
        }
    }

    private suspend fun drainLoop(loopScope: CoroutineScope): DrainOutcome {
        while (true) {
            permits.acquire()
            val maxPolicy = network.current().maxPolicyAllowed
            store.parkUnmetNetwork(maxPolicy)
            val next = if (maxPolicy < 0) null else store.claimNext(maxPolicy)

            if (next == null) {
                permits.release()
                val untilRetry = store.millisUntilNextRetry()
                if (running.isEmpty()) {
                    // Short retry timers are waited for in-process; longer ones go to the scheduler.
                    if (untilRetry == null || untilRetry > IN_PROCESS_RETRY_WAIT_MS) {
                        val requirements = store.blockedRequirements(maxPolicy)
                        return if (requirements.isEmpty()) DrainOutcome.Empty else DrainOutcome.Blocked(requirements)
                    }
                }
                withTimeoutOrNull((untilRetry ?: IDLE_WAIT_MS).coerceAtLeast(1)) { wakeups.receive() }
                continue
            }

            val job = loopScope.launch(start = CoroutineStart.LAZY) { execute(next) }
            running[next.id] = RunningTask(job, next.networkPolicy)
            job.invokeOnCompletion {
                running.remove(next.id)
                permits.release()
                wake()
            }
            job.start()
        }
    }

    private suspend fun execute(claimed: DownloadEntity) {
        val id = claimed.id
        val startedAt = SystemClock.elapsedRealtime()
        emit(DownloadEvent.Started(DownloadId(id), claimed.downloadedBytes))
        try {
            var entity = claimed
            val resolver = config.urlResolver
            if (resolver != null && entity.resolvedUrl == null) {
                entity = resolve(entity, resolver, ResolveReason.INITIAL) ?: return
            }
            var outcome = taskFactory(entity).run()
            if (outcome == TaskOutcome.CredentialsExpired) {
                outcome = if (resolver == null) {
                    TaskOutcome.Fatal(DownloadError.Unauthorized)
                } else {
                    // Refresh once (signed URL expired after a long pause), then give up.
                    val refreshed = resolve(store.get(id) ?: return, resolver, ResolveReason.EXPIRED) ?: return
                    taskFactory(refreshed).run().let {
                        if (it == TaskOutcome.CredentialsExpired) TaskOutcome.Fatal(DownloadError.Unauthorized) else it
                    }
                }
            }
            currentCoroutineContext().ensureActive() // a cancelled task must not report an outcome
            handle(id, entity, outcome, startedAt)
        } catch (e: CancellationException) {
            // Stopped by the system/host. Pause/cancel already moved the status, so this CAS is a no-op then.
            withContext(NonCancellable) { store.cas(id, listOf(Status.RUNNING), Status.QUEUED) }
            throw e
        } catch (e: Exception) {
            fail(id, DownloadError.Unknown(e.message))
        } finally {
            progress.finish(id)
        }
    }

    /** Returns the updated entity, or null if the row was moved to a retry/failure. */
    private suspend fun resolve(entity: DownloadEntity, resolver: UrlResolver, reason: ResolveReason): DownloadEntity? =
        try {
            val resolved = resolver.resolve(entity.url, reason)
            val headers = entity.headers + resolved.headers
            store.setResolvedUrl(entity.id, resolved.url, headers)
            entity.copy(resolvedUrl = resolved.url, headers = headers)
        } catch (e: IOException) {
            handle(entity.id, entity, TaskOutcome.Transient(null, null), SystemClock.elapsedRealtime())
            null
        }

    private suspend fun handle(id: String, entity: DownloadEntity, outcome: TaskOutcome, startedAt: Long) {
        when (outcome) {
            TaskOutcome.BytesComplete -> finish(id, startedAt)

            is TaskOutcome.Restart -> {
                val current = store.get(id) ?: return
                if (current.restartCount >= MAX_RESTARTS) {
                    fail(id, DownloadError.Unknown("Too many restarts: ${outcome.reason}"))
                    return
                }
                fileSink.truncateTo(fileSink.tempFile(id), 0)
                store.resetForRestart(id)
                store.cas(id, listOf(Status.RUNNING), Status.QUEUED)
                emit(DownloadEvent.Restarted(DownloadId(id), outcome.reason))
            }

            is TaskOutcome.Transient -> {
                val attempt = entity.attempt + 1
                val cause: DownloadError = outcome.httpCode?.let { DownloadError.Http(it) } ?: DownloadError.Network
                val delay = config.retryPolicy.nextDelay(attempt, outcome.retryAfterMs?.milliseconds)
                if (delay == null) {
                    fail(id, cause)
                } else if (store.markRetry(id, attempt, delay.inWholeMilliseconds, cause)) {
                    emit(DownloadEvent.RetryScheduled(DownloadId(id), attempt, delay.inWholeMilliseconds))
                }
            }

            // Connectivity loss does not consume an attempt.
            TaskOutcome.WaitingForNetwork -> store.markWaitingNetwork(id)

            TaskOutcome.InsufficientStorage -> {
                if (store.markPaused(id, PauseReason.INSUFFICIENT_STORAGE, listOf(Status.RUNNING))) {
                    emit(DownloadEvent.Paused(DownloadId(id), PauseReason.INSUFFICIENT_STORAGE))
                }
            }

            TaskOutcome.CredentialsExpired -> fail(id, DownloadError.Unauthorized)
            is TaskOutcome.Fatal -> fail(id, outcome.error)
        }
    }

    /** Verify → post-process → publish → CAS VERIFYING→COMPLETED. Only the CAS winner emits completion. */
    private suspend fun finish(id: String, startedAt: Long) {
        if (!store.cas(id, listOf(Status.RUNNING), Status.VERIFYING)) return
        val entity = store.get(id) ?: return
        val temp = fileSink.tempFile(id)

        if (!temp.exists()) {
            val published = publisher.existingPublished(entity)
            if (published != null) {
                complete(entity, published.first, published.second, startedAt)
            } else {
                store.resetForRestart(id)
                store.cas(id, listOf(Status.VERIFYING), Status.QUEUED)
            }
            return
        }

        when (verifier.verify(temp, entity.totalBytes, entity.checksumAlgo, entity.checksumValue)) {
            IntegrityVerifier.Result.Ok -> {
                var file = temp
                for (processor in config.postProcessors) file = processor.process(file, Mappers.toInfo(entity))
                val size = file.length()
                val uri = publisher.publish(entity, file)
                complete(entity, uri, size, startedAt)
            }
            is IntegrityVerifier.Result.SizeMismatch, is IntegrityVerifier.Result.ChecksumMismatch -> {
                if (entity.integrityRetries < 1) {
                    // Could be an edge glitch: restart from zero once.
                    fileSink.truncateTo(temp, 0)
                    store.resetForRestart(id)
                    store.incrementIntegrityRetries(id)
                    store.cas(id, listOf(Status.VERIFYING), Status.QUEUED)
                    emit(DownloadEvent.Restarted(DownloadId(id), "integrity check failed"))
                } else {
                    fileSink.delete(id)
                    fail(id, DownloadError.Corrupt)
                }
            }
        }
    }

    private suspend fun complete(entity: DownloadEntity, uri: String, size: Long, startedAt: Long) {
        if (store.markCompleted(entity.id, uri, size)) {
            emit(DownloadEvent.Completed(DownloadId(entity.id), size, SystemClock.elapsedRealtime() - startedAt))
        } else {
            // Lost the race to cancel(): the loser cleans up.
            publisher.deletePublished(entity.copy(finalUri = uri))
        }
    }

    private suspend fun fail(id: String, error: DownloadError) {
        if (store.markFailed(id, error)) emit(DownloadEvent.Failed(DownloadId(id), error))
    }

    private fun emit(event: DownloadEvent) {
        try {
            config.listener.onEvent(event)
        } catch (t: Throwable) {
            // Listeners must never break downloads.
        }
    }

    private companion object {
        const val MAX_RESTARTS = 5
        const val IN_PROCESS_RETRY_WAIT_MS = 30_000L
        const val IDLE_WAIT_MS = 60_000L
    }
}
