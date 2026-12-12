package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.DownloadEvent
import com.rahul.downloaderlib.DownloadEventListener
import com.rahul.downloaderlib.DownloadId
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloadRequest
import com.rahul.downloaderlib.Downloader
import com.rahul.downloaderlib.NetworkPolicy
import com.rahul.downloaderlib.PauseReason
import com.rahul.downloaderlib.Visibility
import com.rahul.downloaderlib.io.FilePublisher
import com.rahul.downloaderlib.io.FileSink
import com.rahul.downloaderlib.io.IntegrityVerifier
import com.rahul.downloaderlib.network.InterceptingTransport
import com.rahul.downloaderlib.network.NetworkMonitor
import com.rahul.downloaderlib.network.OkHttpTransport
import com.rahul.downloaderlib.notification.DefaultNotificationProvider
import com.rahul.downloaderlib.store.DownloadStore
import com.rahul.downloaderlib.store.DownloaderDatabase
import com.rahul.downloaderlib.work.ExecutionHost
import com.rahul.downloaderlib.work.UserInitiatedJobs
import com.rahul.downloaderlib.work.WorkManagerHost
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.UUID

/** Public facade implementation: validates input, writes intent rows, wakes the engine. */
internal class DownloaderImpl(
    private val context: Context,
    internal val engine: DownloadEngine,
    private val store: DownloadStore,
    private val aggregator: StateAggregator,
    private val fileSink: FileSink,
    private val publisher: FilePublisher,
    private val host: ExecutionHost,
    private val listener: DownloadEventListener,
    private val useUserInitiatedJobs: Boolean,
    private val io: kotlinx.coroutines.CoroutineDispatcher,
) : Downloader {

    override suspend fun enqueue(request: DownloadRequest): DownloadId = withContext(io) {
        validate(request)
        request.dedupeKey?.let { key ->
            store.getByDedupeKey(key)?.let { existing -> return@withContext reuse(existing.id) }
        }
        val entity = Mappers.newEntity(request, UUID.randomUUID().toString(), System.currentTimeMillis())
        if (!store.insert(entity)) {
            // Lost a dedupe race with a concurrent enqueue: both callers observe the same id.
            val winner = checkNotNull(store.getByDedupeKey(checkNotNull(request.dedupeKey)))
            return@withContext reuse(winner.id)
        }
        emit(DownloadEvent.Enqueued(DownloadId(entity.id), request.url))
        kick(request.networkPolicy, request.visibility)
        DownloadId(entity.id)
    }

    /** Same dedupe key again: completed-and-present → no network; failed/cancelled/file gone → requeue. */
    private suspend fun reuse(id: String): DownloadId {
        val existing = store.get(id) ?: return DownloadId(id)
        val requeue = when (existing.status) {
            Status.COMPLETED -> !publisher.isPublishedPresent(existing).also { present ->
                if (!present) store.resetForRestart(id)
            }
            Status.FAILED, Status.CANCELLED -> true
            else -> false
        }
        if (requeue && store.requeue(id, listOf(Status.COMPLETED, Status.FAILED, Status.CANCELLED))) {
            kick(Mappers.policyOf(existing.networkPolicy), visibilityOf(existing.visibility))
        }
        return DownloadId(id)
    }

    override fun observe(id: DownloadId): Flow<DownloadInfo?> = aggregator.observe(id.value)

    override fun observeByTag(tag: String): Flow<List<DownloadInfo>> = aggregator.observeByTag(tag)

    override suspend fun get(id: DownloadId): DownloadInfo? = withContext(io) {
        store.get(id.value)?.let { Mappers.toInfo(it) }
    }

    /** Write PAUSED to the DB first, then cancel the job (its finally writes the last checkpoint). */
    override suspend fun pause(id: DownloadId) = withContext(io) {
        if (store.markPaused(id.value, PauseReason.USER)) {
            engine.stopRunning(id.value)
            emit(DownloadEvent.Paused(id, PauseReason.USER))
        }
    }

    override suspend fun resume(id: DownloadId) = withContext(io) {
        val row = store.get(id.value) ?: return@withContext
        if (store.requeue(id.value, listOf(Status.PAUSED))) {
            kick(Mappers.policyOf(row.networkPolicy), visibilityOf(row.visibility))
        }
    }

    override suspend fun cancel(id: DownloadId, deletePartial: Boolean) = withContext(io) {
        if (store.cas(id.value, StateMachine.NON_TERMINAL, Status.CANCELLED)) {
            engine.stopRunning(id.value)
            if (deletePartial) {
                fileSink.delete(id.value)
                store.clearProgress(id.value)
            }
            emit(DownloadEvent.Cancelled(id))
        }
    }

    override suspend fun retry(id: DownloadId) = withContext(io) {
        val row = store.get(id.value) ?: return@withContext
        if (store.requeue(id.value, StateMachine.RETRYABLE)) {
            kick(Mappers.policyOf(row.networkPolicy), visibilityOf(row.visibility))
        }
    }

    override suspend fun delete(id: DownloadId, deleteFile: Boolean) = withContext(io) {
        val row = store.get(id.value) ?: return@withContext
        store.cas(id.value, StateMachine.NON_TERMINAL, Status.CANCELLED)
        engine.stopRunning(id.value)
        fileSink.delete(id.value)
        if (deleteFile && row.status == Status.COMPLETED) publisher.deletePublished(row)
        store.delete(id.value)
    }

    /** Wake the in-process loop and make sure the work survives if the process dies right now. */
    private fun kick(policy: NetworkPolicy, visibility: Visibility) {
        engine.wake()
        val viaUidt = useUserInitiatedJobs && visibility == Visibility.USER_VISIBLE &&
            UserInitiatedJobs.schedule(context, policy)
        if (!viaUidt) host.scheduleDrain(DrainRequirement(policy))
    }

    private fun validate(request: DownloadRequest) {
        val scheme = runCatching { URI(request.url).scheme?.lowercase() }.getOrNull()
        require(scheme == "http" || scheme == "https") { "Only http(s) URLs are supported: ${request.url}" }
    }

    private fun visibilityOf(code: Int): Visibility =
        Visibility.entries.firstOrNull { it.code == code } ?: Visibility.USER_VISIBLE

    private fun emit(event: DownloadEvent) {
        try {
            listener.onEvent(event)
        } catch (t: Throwable) {
            // never throws to callers
        }
    }

    companion object {
        private const val TAG = "Downloader"

        @OptIn(ExperimentalCoroutinesApi::class)
        fun create(builder: Downloader.Builder): DownloaderImpl {
            val context = builder.context
            val io = Dispatchers.IO.limitedParallelism(builder.maxConcurrent * 2 + 2)
            val scope = CoroutineScope(
                SupervisorJob() + io + CoroutineExceptionHandler { _, t -> Log.e(TAG, "Engine error", t) }
            )

            val store = DownloadStore(DownloaderDatabase.create(context).downloadDao())
            val network = NetworkMonitor(context)
            val progress = ProgressTracker()
            val fileSink = FileSink(context)
            val publisher = FilePublisher(context)
            val transport = InterceptingTransport(builder.interceptors.toList(), builder.transport ?: OkHttpTransport())
            val host = WorkManagerHost(context)
            val notifications = builder.notificationProvider ?: DefaultNotificationProvider()
            val aggregator = StateAggregator(store, progress)

            // Recovery runs off the main thread right away; every drain awaits it first.
            val reconciled = scope.async {
                try {
                    Reconciler(store, fileSink).run()
                } catch (e: Exception) {
                    Log.e(TAG, "Reconcile failed", e) // never block draining on a repair step
                }
                if (store.countPending() > 0) host.scheduleDrain(DrainRequirement(NetworkPolicy.ANY))
            }

            val engine = DownloadEngine(
                store = store,
                taskFactory = { entity -> DownloadTask(entity, transport, store, fileSink, publisher, progress, network) },
                network = network,
                progress = progress,
                verifier = IntegrityVerifier(),
                publisher = publisher,
                fileSink = fileSink,
                aggregator = aggregator,
                config = EngineConfig(
                    maxConcurrent = builder.maxConcurrent,
                    retryPolicy = builder.retryPolicy,
                    urlResolver = builder.urlResolver,
                    postProcessors = builder.postProcessors.toList(),
                    listener = builder.eventListener,
                ),
                io = io,
                scope = scope,
                reconciled = reconciled,
                host = host,
                notifications = notifications,
            )

            return DownloaderImpl(
                context = context,
                engine = engine,
                store = store,
                aggregator = aggregator,
                fileSink = fileSink,
                publisher = publisher,
                host = host,
                listener = builder.eventListener,
                useUserInitiatedJobs = builder.useUserInitiatedJobs,
                io = io,
            )
        }
    }
}
