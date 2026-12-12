package com.rahul.downloaderlib.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StateMachineTest {

    @Test fun `legal transitions`() {
        assertTrue(StateMachine.canTransition(Status.QUEUED, Status.RUNNING))
        assertTrue(StateMachine.canTransition(Status.RUNNING, Status.VERIFYING))
        assertTrue(StateMachine.canTransition(Status.VERIFYING, Status.COMPLETED))
        assertTrue(StateMachine.canTransition(Status.PAUSED, Status.QUEUED))
        assertTrue(StateMachine.canTransition(Status.FAILED, Status.QUEUED))
    }

    @Test fun `illegal transitions`() {
        assertFalse(StateMachine.canTransition(Status.QUEUED, Status.COMPLETED))
        assertFalse(StateMachine.canTransition(Status.RUNNING, Status.COMPLETED)) // must verify first
        assertFalse(StateMachine.canTransition(Status.COMPLETED, Status.RUNNING))
        assertFalse(StateMachine.canTransition(Status.CANCELLED, Status.RUNNING))
        assertFalse(StateMachine.canTransition(Status.PAUSED, Status.RUNNING))
    }

    @Test fun `every CAS source set only contains legal sources`() {
        StateMachine.RUNNABLE.forEach { assertTrue(StateMachine.canTransition(it, Status.RUNNING)) }
        StateMachine.PAUSABLE.forEach { assertTrue(StateMachine.canTransition(it, Status.PAUSED)) }
        StateMachine.NON_TERMINAL.forEach { assertTrue(StateMachine.canTransition(it, Status.CANCELLED)) }
        StateMachine.RETRYABLE.forEach { assertTrue(StateMachine.canTransition(it, Status.QUEUED)) }
    }
}
