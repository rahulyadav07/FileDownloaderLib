package com.rahul.downloaderlib

import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

public interface RetryPolicy {
    /** Delay before attempt number [attempt] (1-based), or null to give up. */
    public fun nextDelay(attempt: Int, serverHint: Duration?): Duration?
}

/** Exponential backoff with "full jitter"; honors Retry-After (capped). */
public class ExponentialBackoff(
    private val base: Duration = 2.seconds,
    private val cap: Duration = 5.minutes,
    private val maxAttempts: Int = 8,
    private val random: Random = Random.Default,
) : RetryPolicy {
    override fun nextDelay(attempt: Int, serverHint: Duration?): Duration? {
        if (attempt > maxAttempts) return null
        serverHint?.let { return it.coerceAtMost(cap * 2) }
        val shift = (attempt - 1).coerceIn(0, 20)
        val ceiling = (base.inWholeMilliseconds shl shift).coerceAtMost(cap.inWholeMilliseconds)
        return random.nextLong(0, ceiling + 1).milliseconds
    }
}
