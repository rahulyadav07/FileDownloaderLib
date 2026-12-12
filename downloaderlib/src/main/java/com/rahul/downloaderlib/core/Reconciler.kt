package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.io.FileSink
import com.rahul.downloaderlib.store.DownloadStore

/**
 * Runs once on engine init (after a kill, reboot or cleared storage):
 * - RUNNING/VERIFYING rows are orphans (single-process engine) → QUEUED.
 * - offset = min(checkpoint, .part length); a missing .part means the bytes are gone.
 * - .part files without a row are deleted.
 */
internal class Reconciler(
    private val store: DownloadStore,
    private val fileSink: FileSink,
) {
    suspend fun run() {
        store.requeueOrphans()
        for (row in store.nonTerminal()) {
            val part = fileSink.tempFile(row.id)
            val onDisk = if (part.exists()) part.length() else 0L
            val safe = minOf(row.downloadedBytes, onDisk)
            if (safe != row.downloadedBytes) store.checkpoint(row.id, safe)
            if (part.exists() && onDisk != safe) fileSink.truncateTo(part, safe)
        }
        val known = store.allIds().toHashSet()
        fileSink.partIds().filterNot { it in known }.forEach(fileSink::delete)
    }
}
