package com.tpms.app.domain

import com.tpms.app.domain.model.SensorFlags
import com.tpms.app.domain.model.TireSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceptionStatsTest {

    private val stats = ReceptionStats()

    @Test
    fun heardIntervalIsZeroUntilTwoGapsAreKnown() {
        assertEquals(0L, stats.heardInterval("A", 0L, heard = true))
        assertEquals(0L, stats.heardInterval("A", 1_000L, heard = true))
        assertEquals(1_000L, stats.heardInterval("A", 2_000L, heard = true))
    }

    @Test
    fun heardIntervalIsTheLowerMedianGap() {
        listOf(0L, 1_000L, 3_000L).forEach { stats.heardInterval("A", it, heard = true) }
        // Gaps 1000, 2000, 3000.
        assertEquals(2_000L, stats.heardInterval("A", 6_000L, heard = true))
        // Gaps 1000, 2000, 3000, 4000: the lower of the two middle ones.
        assertEquals(2_000L, stats.heardInterval("A", 10_000L, heard = true))
    }

    @Test
    fun aReadingNotHeardOrAtTheSameTimeAddsNoTime() {
        listOf(0L, 1_000L).forEach { stats.heardInterval("A", it, heard = true) }
        assertEquals(0L, stats.heardInterval("A", 5_000L, heard = false))
        assertEquals(0L, stats.heardInterval("A", 1_000L, heard = true))
        assertEquals(1_000L, stats.heardInterval("A", 2_000L, heard = true))
    }

    @Test
    fun heardIntervalUsesOnlyTheLastNineTimes() {
        (0L..8_000L step 1_000L).forEach { stats.heardInterval("A", it, heard = true) }
        var interval = 0L
        (13_000L..33_000L step 5_000L).forEach { interval = stats.heardInterval("A", it, heard = true) }
        // Kept 5000..8000 and 13000..33000: three 1 s gaps, five 5 s gaps (all fourteen times would give 1 s).
        assertEquals(5_000L, interval)
    }

    @Test
    fun heardTimesAreKeptPerSensorAndForgotten() {
        listOf(0L, 1_000L, 2_000L).forEach { stats.heardInterval("A", it, heard = true) }
        listOf(0L, 3_000L, 6_000L).forEach { stats.heardInterval("B", it, heard = true) }
        assertEquals(1_000L, stats.heardInterval("A", 3_000L, heard = true))
        assertEquals(3_000L, stats.heardInterval("B", 9_000L, heard = true))

        stats.retainSensors(setOf("B"))
        assertEquals(0L, stats.heardInterval("A", 4_000L, heard = true))
        assertEquals(3_000L, stats.heardInterval("B", 12_000L, heard = true))

        stats.forgetSensors()
        assertEquals(0L, stats.heardInterval("B", 15_000L, heard = true))
    }

    @Test
    fun heardTimesSurviveANewSession() {
        listOf(0L, 1_000L).forEach { stats.heardInterval("A", it, heard = true) }
        stats.startSession(openedAtMs = 1_500L)
        assertEquals(1_000L, stats.heardInterval("A", 2_000L, heard = true))
    }

    @Test
    fun framesStopRepeatingOnceEightGapsHaveAMedianOfFiveSeconds() {
        stats.startSession(openedAtMs = 0L)
        // A repeating receiver: every slot every 2 s.
        (0L..20_000L step 2_000L).forEach { stats.recordArrival("A", it) }
        assertFalse(stats.framesStoppedRepeating())

        stats.startSession(openedAtMs = 30_000L)
        // Eight arrivals of A give seven gaps; B's single arrival gives none (a sensor's first arrival has no gap).
        (30_000L until 30_000L + 8 * 5_000L step 5_000L).forEach { stats.recordArrival("A", it) }
        stats.recordArrival("B", 31_000L)
        assertFalse("seven gaps are not enough", stats.framesStoppedRepeating())
        stats.recordArrival("A", 30_000L + 8 * 5_000L)
        assertTrue(stats.framesStoppedRepeating())
    }

    @Test
    fun aNewSessionForgetsArrivalGaps() {
        stats.startSession(openedAtMs = 0L)
        (0L..60_000L step 6_000L).forEach { stats.recordArrival("A", it) }
        assertTrue(stats.framesStoppedRepeating())
        stats.startSession(openedAtMs = 70_000L)
        assertFalse(stats.framesStoppedRepeating())
        // The last arrival was forgotten too: eight arrivals give seven gaps, none across sessions.
        (76_000L until 76_000L + 8 * 6_000L step 6_000L).forEach { stats.recordArrival("A", it) }
        assertFalse(stats.framesStoppedRepeating())
    }

    @Test
    fun arrivalGapsKeepTheLastForty() {
        stats.startSession(openedAtMs = 0L)
        var at = 0L
        stats.recordArrival("A", at)
        repeat(40) { at += 6_000L; stats.recordArrival("A", at) }
        assertTrue(stats.framesStoppedRepeating())
        // 21 short gaps push the median of the last forty below 5 s.
        repeat(21) { at += 1_000L; stats.recordArrival("A", at) }
        assertFalse(stats.framesStoppedRepeating())
    }

    @Test
    fun frameStatsAreTakenOncePerMinuteAndStartOver() {
        stats.startSession(openedAtMs = 0L)
        stats.countFrame("FR", changed = true)
        stats.countFrame("FL", changed = false)
        stats.countFrame("FL", changed = true)
        assertNull(stats.takeStatsIfDue(59_999L))
        assertEquals("FL 2/1, FR 1/1", stats.takeStatsIfDue(60_000L))
        assertNull(stats.takeStatsIfDue(119_999L))
        assertEquals("", stats.takeStatsIfDue(120_000L))
    }

    @Test
    fun aNewSessionRestartsTheStatsMinute() {
        stats.startSession(openedAtMs = 0L)
        stats.countFrame("FL", changed = true)
        stats.startSession(openedAtMs = 100_000L)
        assertNull(stats.takeStatsIfDue(159_999L))
        assertEquals("", stats.takeStatsIfDue(160_000L))
    }

    private fun reading(
        at: Long,
        pressure: Float = 230f,
        temp: Float = 20f,
        offset: Float = 0f,
        flags: SensorFlags = SensorFlags.NONE,
        valueSince: Long = 0L
    ) = TireSensor(
        id = "A", pressureKpa = pressure + offset, temperatureCelsius = temp, batteryPercent = null,
        alertType = null, timestamp = at, flags = flags, pressureOffsetKpa = offset, valueSinceMs = valueSince
    )

    @Test
    fun valueSinceIsTheReadingsTimeWithoutAPreviousOne() {
        assertEquals(5_000L, ReceptionStats.valueSince(reading(at = 5_000L), null))
    }

    @Test
    fun anUnchangedValueKeepsThePreviousSince() {
        assertEquals(1_000L, ReceptionStats.valueSince(reading(at = 5_000L), reading(at = 3_000L, valueSince = 1_000L)))
        // Previous without a since yet: its own time stands in.
        assertEquals(3_000L, ReceptionStats.valueSince(reading(at = 5_000L), reading(at = 3_000L)))
    }

    @Test
    fun aChangedPressureTemperatureOrFlagsStartsOver() {
        val previous = reading(at = 3_000L, valueSince = 1_000L)
        assertEquals(5_000L, ReceptionStats.valueSince(reading(at = 5_000L, pressure = 229f), previous))
        assertEquals(5_000L, ReceptionStats.valueSince(reading(at = 5_000L, temp = 21f), previous))
        assertEquals(5_000L, ReceptionStats.valueSince(reading(at = 5_000L, flags = SensorFlags(leak = true)), previous))
    }

    @Test
    fun valueSinceComparesThePressureAsReported() {
        // A changed calibration offset is no new value from the sensor.
        val previous = reading(at = 3_000L, valueSince = 1_000L)
        assertEquals(1_000L, ReceptionStats.valueSince(reading(at = 5_000L, offset = 10f), previous))
    }
}
