package com.rahul.downloaderlib.core

import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.store.DownloadStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate

/** DB state ⊕ live in-memory progress → public [DownloadInfo]. */
internal class StateAggregator(
    private val store: DownloadStore,
    private val progress: ProgressTracker,
) {
    fun observe(id: String): Flow<DownloadInfo?> =
        combine(store.observe(id), progress.live) { entity, live ->
            entity?.let { Mappers.toInfo(it, live[it.id]) }
        }.conflate()

    fun observeByTag(tag: String): Flow<List<DownloadInfo>> =
        combine(store.observeByTag(tag), progress.live) { rows, live ->
            rows.map { Mappers.toInfo(it, live[it.id]) }
        }.conflate()

    fun observeActive(): Flow<List<DownloadInfo>> =
        combine(store.observeActive(), progress.live) { rows, live ->
            rows.map { Mappers.toInfo(it, live[it.id]) }
        }.conflate()
}
