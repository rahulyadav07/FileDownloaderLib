package com.rahul.downloaderlib.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentPlannerTest {
    private val mb = 1024L * 1024

    @Test fun `segments cover the file exactly with no gaps`() {
        val total = 734_003_200L
        val plan = SegmentPlanner().plan(total, acceptsRanges = true, requested = 4)
        assertEquals(4, plan.size)
        assertEquals(0L, plan.first().start)
        assertEquals(total - 1, plan.last().endInclusive)
        plan.zipWithNext().forEach { (a, b) -> assertEquals(a.endInclusive + 1, b.start) }
        assertEquals(total, plan.sumOf { it.length })
    }

    @Test fun `small or non-resumable files use one segment`() {
        assertEquals(1, SegmentPlanner().plan(10 * mb, acceptsRanges = true, requested = 4).size)
        assertEquals(1, SegmentPlanner().plan(900 * mb, acceptsRanges = false, requested = 4).size)
        assertTrue(SegmentPlanner().plan(null, acceptsRanges = true).isEmpty())
    }
}
