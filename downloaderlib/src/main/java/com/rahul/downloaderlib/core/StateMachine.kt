package com.rahul.downloaderlib.core

/** Persisted status codes. Never renumber: they are stored in the DB. */
internal object Status {
    const val QUEUED: Int = 0
    const val WAITING_NETWORK: Int = 1
    const val RUNNING: Int = 2
    const val PAUSED: Int = 3
    const val RETRY_SCHEDULED: Int = 4
    const val VERIFYING: Int = 5
    const val COMPLETED: Int = 6
    const val FAILED: Int = 7
    const val CANCELLED: Int = 8
}

/**
 * Owns the legal transitions. Every transition in the DAO is a conditional UPDATE
 * (`WHERE status IN (from)`), i.e. a compare-and-set, built from these sets.
 *
 *  enqueue ─► QUEUED ──claim──► RUNNING ──all bytes──► VERIFYING ──ok──► COMPLETED
 *               ▲ ▲ ▲              │  │  │                  └─ mismatch ─► (restart once) ─► FAILED
 *               │ │ └── WAITING_NETWORK ◄┘  │
 *               │ └──── RETRY_SCHEDULED ◄───┘
 *               └─ resume ── PAUSED ◄── pause
 *  any non-terminal ─cancel─► CANCELLED        FAILED/CANCELLED ─retry()─► QUEUED
 */
internal object StateMachine {
    val RUNNABLE: List<Int> = listOf(Status.QUEUED, Status.WAITING_NETWORK, Status.RETRY_SCHEDULED)
    val PAUSABLE: List<Int> = listOf(Status.QUEUED, Status.WAITING_NETWORK, Status.RUNNING, Status.RETRY_SCHEDULED)
    val NON_TERMINAL: List<Int> = listOf(
        Status.QUEUED, Status.WAITING_NETWORK, Status.RUNNING, Status.PAUSED, Status.RETRY_SCHEDULED, Status.VERIFYING,
    )
    val RETRYABLE: List<Int> = listOf(Status.FAILED, Status.CANCELLED)

    private val legal: Map<Int, Set<Int>> = mapOf(
        Status.QUEUED to setOf(Status.RUNNING, Status.WAITING_NETWORK, Status.PAUSED, Status.CANCELLED),
        Status.WAITING_NETWORK to setOf(Status.RUNNING, Status.QUEUED, Status.PAUSED, Status.CANCELLED),
        Status.RETRY_SCHEDULED to setOf(Status.RUNNING, Status.QUEUED, Status.PAUSED, Status.CANCELLED),
        Status.RUNNING to setOf(
            Status.VERIFYING, Status.QUEUED, Status.WAITING_NETWORK, Status.RETRY_SCHEDULED,
            Status.PAUSED, Status.FAILED, Status.CANCELLED,
        ),
        Status.PAUSED to setOf(Status.QUEUED, Status.CANCELLED),
        Status.VERIFYING to setOf(Status.COMPLETED, Status.QUEUED, Status.FAILED, Status.CANCELLED),
        Status.FAILED to setOf(Status.QUEUED),
        Status.CANCELLED to setOf(Status.QUEUED),
        Status.COMPLETED to setOf(Status.QUEUED), // only when the published file disappeared
    )

    fun canTransition(from: Int, to: Int): Boolean = legal[from]?.contains(to) == true

    fun isTerminal(status: Int): Boolean =
        status == Status.COMPLETED || status == Status.FAILED || status == Status.CANCELLED
}
