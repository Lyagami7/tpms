package com.tpms.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchBackoffTest {

    private val backoff = SearchBackoff()

    @Test
    fun startsAtTheMinimum() {
        assertEquals(1_000L, backoff.currentMs)
    }

    @Test
    fun doublesAfterEachMissUpToTheMaximum() {
        val waits = (1..5).map { backoff.afterMiss(resetRequested = false); backoff.currentMs }
        assertEquals(listOf(2_000L, 4_000L, 5_000L, 5_000L, 5_000L), waits)
    }

    @Test
    fun aWakeDropsTheNextWaitToTheMinimum() {
        repeat(3) { backoff.afterMiss(resetRequested = false) }
        backoff.afterMiss(resetRequested = true)
        assertEquals(1_000L, backoff.currentMs)
        backoff.afterMiss(resetRequested = false)
        assertEquals(2_000L, backoff.currentMs)
    }

    @Test
    fun anOpenedDongleResetsToTheMinimum() {
        repeat(4) { backoff.afterMiss(resetRequested = false) }
        backoff.reset()
        assertEquals(1_000L, backoff.currentMs)
    }
}
