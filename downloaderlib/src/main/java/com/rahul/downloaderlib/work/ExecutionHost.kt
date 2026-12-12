package com.rahul.downloaderlib.work

import com.rahul.downloaderlib.core.DrainRequirement

/** Keeps the process alive / wakes it for pending work. Abstracts WorkManager vs JobScheduler. */
internal interface ExecutionHost {
    fun scheduleDrain(requirement: DrainRequirement)
}
