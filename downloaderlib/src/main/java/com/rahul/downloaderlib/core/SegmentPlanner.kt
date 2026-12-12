package com.rahul.downloaderlib.core

/**
 * Plans byte ranges for segmented (multi-connection) downloads. Opt-in only: over HTTP/2 the
 * segments share one TCP connection, so gains appear only with per-connection-throttled CDNs.
 * The engine currently runs every download as a single segment (N = 1, the documented default).
 */
internal class SegmentPlanner(
    private val minSegmentBytes: Long = 50L * 1024 * 1024,
    private val maxSegments: Int = 4,
) {
    data class Segment(val index: Int, val start: Long, val endInclusive: Long) {
        val length: Long get() = endInclusive - start + 1
    }

    fun plan(totalBytes: Long?, acceptsRanges: Boolean, requested: Int = 1): List<Segment> {
        if (totalBytes == null || totalBytes <= 0) return emptyList()
        val n = if (!acceptsRanges) 1 else requested
            .coerceIn(1, maxSegments)
            .coerceAtMost((totalBytes / minSegmentBytes).toInt().coerceAtLeast(1))
        val size = totalBytes / n
        return (0 until n).map { i ->
            val start = i * size
            val end = if (i == n - 1) totalBytes - 1 else start + size - 1
            Segment(i, start, end)
        }
    }
}
