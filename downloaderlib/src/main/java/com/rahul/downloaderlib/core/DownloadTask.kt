package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.DownloadError
import com.rahul.downloaderlib.HttpTransport
import com.rahul.downloaderlib.TransportRequest
import com.rahul.downloaderlib.TransportResponse
import com.rahul.downloaderlib.io.FilePublisher
import com.rahul.downloaderlib.io.FileSink
import com.rahul.downloaderlib.io.InsufficientStorageException
import com.rahul.downloaderlib.network.HttpHeaders
import com.rahul.downloaderlib.network.NetworkMonitor
import com.rahul.downloaderlib.store.DownloadEntity
import com.rahul.downloaderlib.store.DownloadStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Executes one download attempt: HTTP, resume, write, checkpoint. Status changes are the engine's job. */
internal class DownloadTask(
    private val entity: DownloadEntity,
    private val transport: HttpTransport,
    private val store: DownloadStore,
    private val fileSink: FileSink,
    private val publisher: FilePublisher,
    private val progress: ProgressTracker,
    private val network: NetworkMonitor,
) {
    suspend fun run(): TaskOutcome = try {
        runInternal()
    } catch (e: InsufficientStorageException) {
        TaskOutcome.InsufficientStorage
    } catch (e: SSLPeerUnverifiedException) {
        TaskOutcome.Fatal(DownloadError.Security)
    } catch (e: SSLHandshakeException) {
        TaskOutcome.Fatal(DownloadError.Security)
    } catch (e: IOException) {
        when {
            e.message?.contains("ENOSPC") == true || e.message?.contains("No space left") == true ->
                TaskOutcome.InsufficientStorage
            !network.current().connected -> TaskOutcome.WaitingForNetwork
            else -> TaskOutcome.Transient(httpCode = null, retryAfterMs = null)
        }
    }

    private suspend fun runInternal(): TaskOutcome {
        val id = entity.id
        val temp = fileSink.tempFile(id)

        // Crash after the atomic rename but before COMPLETED was written: nothing to download.
        if (!temp.exists() && publisher.existingPublished(entity) != null) return TaskOutcome.BytesComplete

        var offset = fileSink.truncateTo(temp, minOf(entity.downloadedBytes, if (temp.exists()) temp.length() else 0L))
        var expectedTotal = entity.totalBytes
        if (expectedTotal != null && expectedTotal > 0 && offset == expectedTotal) return TaskOutcome.BytesComplete

        progress.start(id, offset)
        val request = TransportRequest(
            url = entity.resolvedUrl ?: entity.url,
            // identity: OkHttp adds transparent gzip only without Range, so offset-0 requests could get a
            // different representation (no Content-Length, weak/variant ETag) and later resumes would fail.
            headers = entity.headers + mapOf("Accept-Encoding" to "identity") + rangeHeaders(offset),
        )

        val response = transport.open(request)
        response.use {
            when (response.code) {
                206 -> {
                    val contentRange = response.header("Content-Range")
                    if (HttpHeaders.contentRangeStart(contentRange) != offset) {
                        return TaskOutcome.Restart("Content-Range mismatch")
                    }
                    HttpHeaders.contentRangeTotal(contentRange)?.let { total ->
                        if (expectedTotal == null) {
                            expectedTotal = total
                            store.saveValidators(id, entity.strongEtag, entity.lastModified, total)
                        }
                    }
                }
                200 -> {
                    // Server ignored Range, or the If-Range validator changed: start over from this response.
                    if (offset > 0) offset = fileSink.truncateTo(temp, 0)
                    store.clearProgress(id)
                    expectedTotal = response.contentLength.takeIf { it >= 0 }
                    store.saveValidators(
                        id,
                        HttpHeaders.strongEtag(response.header("ETag")),
                        response.header("Last-Modified"),
                        expectedTotal,
                    )
                    progress.start(id, 0)
                }
                416 -> return if (expectedTotal != null && offset == expectedTotal) {
                    TaskOutcome.BytesComplete
                } else {
                    TaskOutcome.Restart("416 Range Not Satisfiable")
                }
                401, 403 -> return TaskOutcome.CredentialsExpired
                404, 410 -> return TaskOutcome.Fatal(DownloadError.NotFound(response.code))
                408, 429, in 500..599 -> return TaskOutcome.Transient(
                    httpCode = response.code,
                    retryAfterMs = HttpHeaders.retryAfterMs(response.header("Retry-After")),
                )
                else -> return TaskOutcome.Fatal(DownloadError.Http(response.code))
            }

            fileSink.ensureSpace(temp, remaining = response.contentLength)
            offset = stream(response, temp, offset)
        }

        val total = expectedTotal
        // Body ended early without an exception (server closed the connection): retry from the checkpoint.
        if (total != null && offset < total) return TaskOutcome.Transient(httpCode = null, retryAfterMs = null)
        return TaskOutcome.BytesComplete
    }

    /** Streams the body into the .part file. fsync FIRST, then record the offset. */
    private suspend fun stream(response: TransportResponse, temp: File, start: Long): Long = coroutineScope {
        // body.read() is a blocking socket read; cancellation must close the socket to unblock it.
        val canceller = launch {
            try {
                awaitCancellation()
            } finally {
                response.cancel()
            }
        }
        var offset = start
        try {
            fileSink.openForAppend(temp).use { out ->
                try {
                    val buffer = ByteArray(BUFFER_SIZE)
                    val body = response.body
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = body.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        offset += read
                        progress.onBytes(entity.id, offset)
                        if (progress.shouldCheckpoint(entity.id, offset)) {
                            out.sync()
                            store.checkpoint(entity.id, offset)
                        }
                    }
                } finally {
                    // Pause/cancel/network loss: persist the last durable byte without touching status.
                    val last = offset
                    withContext(NonCancellable) {
                        runCatching { out.sync() }
                            .onSuccess { store.checkpoint(entity.id, last) }
                    }
                }
            }
        } finally {
            canceller.cancel()
        }
        offset
    }

    private fun rangeHeaders(offset: Long): Map<String, String> =
        if (offset == 0L) {
            emptyMap()
        } else {
            buildMap {
                put("Range", "bytes=$offset-")
                (entity.strongEtag ?: entity.lastModified)?.let { put("If-Range", it) }
            }
        }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
