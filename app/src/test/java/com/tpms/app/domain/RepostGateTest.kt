package com.tpms.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepostGateTest {

    private val gate = RepostGate<String>(maxIntervalMs = 60_000L)

    @Test
    fun theFirstContentIsPosted() {
        assertTrue(gate.shouldPost("a", 0L))
    }

    @Test
    fun unchangedContentWaitsForTheInterval() {
        gate.posted("a", 1_000L)
        assertFalse(gate.shouldPost("a", 2_000L))
        assertFalse(gate.shouldPost("a", 60_999L))
        assertTrue(gate.shouldPost("a", 61_000L))
    }

    @Test
    fun changedContentIsPostedAtOnce() {
        gate.posted("a", 1_000L)
        assertTrue(gate.shouldPost("b", 1_001L))
    }

    @Test
    fun onlyAPostedContentCounts() {
        gate.posted("a", 1_000L)
        // "b" was due but its post failed (posted() not called): still due.
        assertTrue(gate.shouldPost("b", 2_000L))
        assertTrue(gate.shouldPost("b", 3_000L))
    }

    @Test
    fun forgetMakesTheSameContentDue() {
        gate.posted("a", 1_000L)
        gate.forget()
        assertTrue(gate.shouldPost("a", 2_000L))
    }

    @Test
    fun aClockGoingBackMakesTheContentDue() {
        gate.posted("a", 10_000L)
        assertTrue(gate.shouldPost("a", 5_000L))
    }
}
