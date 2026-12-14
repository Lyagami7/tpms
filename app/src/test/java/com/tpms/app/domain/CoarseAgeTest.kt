package com.tpms.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class CoarseAgeTest {

    @Test
    fun agesAreRoundedDownToAGrowingStep() {
        assertEquals("<10s", CoarseAge.format(0L))
        assertEquals("<10s", CoarseAge.format(9L))
        assertEquals("10s", CoarseAge.format(10L))
        assertEquals("50s", CoarseAge.format(59L))
        assertEquals("1m", CoarseAge.format(60L))
        assertEquals("59m", CoarseAge.format(3_599L))
        assertEquals("1h00m", CoarseAge.format(3_600L))
        assertEquals("2h05m", CoarseAge.format(2 * 3_600L + 5 * 60 + 59))
    }

    @Test
    fun aNegativeAgeCountsAsNow() {
        assertEquals("<10s", CoarseAge.format(-5L))
    }

    @Test
    fun theTextChangesAtMostEveryTenSeconds() {
        val changes = (0L until 600L).zipWithNext { a, b -> CoarseAge.format(a) != CoarseAge.format(b) }.count { it }
        // 10, 20, 30, 40, 50 s, then 1..9 min.
        assertEquals(14, changes)
    }
}
