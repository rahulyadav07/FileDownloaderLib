package com.rahul.downloaderlib

import kotlin.time.Duration

public interface RetryPolicy {
    /** Delay before attempt number [attempt] (1-based), or null to give up. */
    public fun nextDelay(attempt: Int, serverHint: Duration?): Duration?
}
