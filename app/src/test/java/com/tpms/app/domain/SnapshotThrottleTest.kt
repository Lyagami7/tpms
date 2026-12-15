package com.tpms.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotThrottleTest {

    private val throttle = SnapshotThrottle<String>(minIntervalMs = 15_000L)

    @Test
    fun nothingIsHeldBeforeTheFirstWrite() {
        assertEquals(0L, throttle.holdMs(0L))
        assertTrue(throttle.breaksHold("FL ok"))
        assertTrue(throttle.breaksHold(null))
    }

    @Test
    fun steadyRepeatsWaitAfterASuccessfulWrite() {
        throttle.written("FL ok", success = true, nowMs = 1_000L)
        assertEquals(15_000L, throttle.holdMs(1_000L))
        assertEquals(5_000L, throttle.holdMs(11_000L))
        assertEquals(0L, throttle.holdMs(16_000L))
        assertFalse(throttle.breaksHold("FL ok"))
    }

    @Test
    fun aChangedKeyOrAClearIsWrittenAtOnce() {
        throttle.written("FL ok", success = true, nowMs = 0L)
        assertTrue(throttle.breaksHold("FL low"))
        assertTrue(throttle.breaksHold(null))
    }

    @Test
    fun noHoldAfterAFailedWrite() {
        throttle.written("FL ok", success = true, nowMs = 0L)
        throttle.written("FL ok", success = false, nowMs = 20_000L)
        assertEquals(0L, throttle.holdMs(20_000L))
        assertTrue(throttle.breaksHold("FL ok"))
    }

    @Test
    fun noHoldAfterAClear() {
        throttle.written("FL ok", success = true, nowMs = 0L)
        throttle.written(null, success = true, nowMs = 1_000L)
        assertEquals(0L, throttle.holdMs(1_000L))
        assertTrue(throttle.breaksHold("FL ok"))
    }

    @Test
    fun aClockStepBackHoldsNoLongerThanTheInterval() {
        throttle.written("FL ok", success = true, nowMs = 100_000L)
        assertEquals(15_000L, throttle.holdMs(50_000L))
    }
}
