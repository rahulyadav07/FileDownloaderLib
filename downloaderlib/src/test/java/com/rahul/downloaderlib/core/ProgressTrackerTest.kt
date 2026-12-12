package com.rahul.downloaderlib.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTrackerTest {
    private var now = 0L
    private val mb = 1024L * 1024
    private val tracker = ProgressTracker(clock = { now })

    @Test fun `checkpoint needs both 4 MB and 2 s`() {
        tracker.start("a", 0)
        now = 3_000
        assertFalse(tracker.shouldCheckpoint("a", 1 * mb))   // time ok, bytes not
        now = 3_500
        assertTrue(tracker.shouldCheckpoint("a", 5 * mb))    // both ok
        now = 4_000
        assertFalse(tracker.shouldCheckpoint("a", 10 * mb))  // bytes ok, time not (0.5 s)
    }

    @Test fun `emissions are throttled and cleared on finish`() {
        tracker.start("a", 100)
        now = 100
        tracker.onBytes("a", 200)          // < 250 ms since start slot → still emitted? lastEmitAt=0 so yes
        val first = tracker.live.value["a"]?.bytes
        now = 150
        tracker.onBytes("a", 300)          // throttled
        assertEquals(first, tracker.live.value["a"]?.bytes)
        now = 600
        tracker.onBytes("a", 400)
        assertEquals(400L, tracker.live.value["a"]?.bytes)
        tracker.finish("a")
        assertNull(tracker.live.value["a"])
    }
}
