package com.rahul.downloaderlib

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ExponentialBackoffTest {

    @Test fun `jitter stays within the exponential ceiling`() {
        val policy = ExponentialBackoff(base = 2.seconds, cap = 5.minutes, maxAttempts = 8, random = Random(42))
        for (attempt in 1..8) {
            val ceiling = minOf(2_000L shl (attempt - 1), 300_000L)
            repeat(200) {
                val delay = checkNotNull(policy.nextDelay(attempt, null)).inWholeMilliseconds
                assertTrue("attempt $attempt delay $delay > $ceiling", delay in 0..ceiling)
            }
        }
    }

    @Test fun `gives up after max attempts`() {
        assertNull(ExponentialBackoff(maxAttempts = 3).nextDelay(4, null))
    }

    @Test fun `honors retry-after but caps it`() {
        val policy = ExponentialBackoff(cap = 1.minutes)
        assertEquals(10.seconds, policy.nextDelay(1, 10.seconds))
        assertEquals(2.minutes, policy.nextDelay(1, 1_000_000.milliseconds))
    }
}
