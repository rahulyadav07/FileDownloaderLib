package com.rahul.downloaderlib.core

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * High-frequency progress stays in memory (the DB is kept out of the hot path):
 * - UI emissions are throttled to one per [emitIntervalMs] per download.
 * - Checkpoints happen every max([checkpointBytes], [checkpointMs]) — bounded loss on a crash.
 * - Speed is an exponentially weighted moving average, ignoring the first second (TCP slow start).
 */
internal class ProgressTracker(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val emitIntervalMs: Long = 250,
    private val checkpointBytes: Long = 4L * 1024 * 1024,
    private val checkpointMs: Long = 2_000,
) {
    data class Live(val bytes: Long, val bytesPerSecond: Long)

    private class Slot(
        val startedAt: Long,
        var lastEmitAt: Long,
        var lastCheckpointBytes: Long,
        var lastCheckpointAt: Long,
        var windowBytes: Long,
        var windowAt: Long,
        var bps: Double,
    )

    private val slots = ConcurrentHashMap<String, Slot>()
    private val _live = MutableStateFlow<Map<String, Live>>(emptyMap())
    val live: StateFlow<Map<String, Live>> = _live.asStateFlow()

    fun start(id: String, offset: Long) {
        val now = clock()
        slots[id] = Slot(now, 0, offset, now, offset, now, 0.0)
        _live.update { it + (id to Live(offset, 0)) }
    }

    fun onBytes(id: String, bytes: Long) {
        val slot = slots[id] ?: return
        val now = clock()
        val dt = now - slot.windowAt
        if (dt >= SPEED_WINDOW_MS) {
            val instant = (bytes - slot.windowBytes) * 1000.0 / dt
            if (now - slot.startedAt > WARMUP_MS) {
                slot.bps = if (slot.bps == 0.0) instant else slot.bps * (1 - ALPHA) + instant * ALPHA
            }
            slot.windowBytes = bytes
            slot.windowAt = now
        }
        if (now - slot.lastEmitAt >= emitIntervalMs) {
            slot.lastEmitAt = now
            _live.update { it + (id to Live(bytes, slot.bps.toLong())) }
        }
    }

    /** True at most every max(4 MB, 2 s); records the checkpoint when it returns true. */
    fun shouldCheckpoint(id: String, bytes: Long): Boolean {
        val slot = slots[id] ?: return false
        val now = clock()
        val due = bytes - slot.lastCheckpointBytes >= checkpointBytes && now - slot.lastCheckpointAt >= checkpointMs
        if (due) {
            slot.lastCheckpointBytes = bytes
            slot.lastCheckpointAt = now
        }
        return due
    }

    fun finish(id: String) {
        slots.remove(id)
        _live.update { it - id }
    }

    private companion object {
        const val SPEED_WINDOW_MS = 500L
        const val WARMUP_MS = 1_000L
        const val ALPHA = 0.3
    }
}
