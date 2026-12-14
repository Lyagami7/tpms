package com.tpms.app.domain

import com.tpms.app.domain.model.SensorFlags
import com.tpms.app.domain.model.TireSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpikeGuardAndSlowLeakTest {

    private fun reading(kpa: Float, at: Long, temp: Float = 20f, flags: SensorFlags = SensorFlags.NONE) = TireSensor(
        id = "FL", label = "FL", pressureKpa = kpa, temperatureCelsius = temp,
        batteryPercent = null, alertType = null, timestamp = at, flags = flags
    )

    // --- SpikeGuard ---

    @Test
    fun `small changes pass at once`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        assertEquals(225f, guard.offer(reading(225f, 2_000), accepted)!!.pressureKpa)
    }

    @Test
    fun `a jump that comes back is a dropped spike`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        assertNull(guard.offer(reading(0f, 2_000), accepted))
        assertNull(guard.offer(reading(0f, 4_000), accepted))
        assertEquals(230f, guard.offer(reading(230f, 40_000), accepted)!!.pressureKpa)
        assertEquals(1, guard.spikeCount("FL"))
        assertFalse(guard.isFaulty("FL"))
    }

    @Test
    fun `a jump that holds is accepted after the confirmation time`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        assertNull(guard.offer(reading(150f, 1_000), accepted))
        assertNull(guard.offer(reading(150f, 1_000 + SpikeGuard.CONFIRM_MS - 1), accepted))
        assertEquals(150f, guard.offer(reading(150f, 1_000 + SpikeGuard.CONFIRM_MS), accepted)!!.pressureKpa)
        assertEquals(0, guard.spikeCount("FL"))
    }

    @Test
    fun `a pressure that keeps falling is accepted at once`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        assertNull(guard.offer(reading(160f, 1_000), accepted))
        assertEquals(90f, guard.offer(reading(90f, 20_000), accepted)!!.pressureKpa)
    }

    @Test
    fun `the leak flag passes at once`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        assertEquals(40f, guard.offer(reading(40f, 1_000, flags = SensorFlags(leak = true)), accepted)!!.pressureKpa)
    }

    @Test
    fun `a temperature jump is held too`() {
        val guard = SpikeGuard()
        assertNull(guard.offer(reading(230f, 1_000, temp = 60f), reading(230f, 0, temp = 20f)))
    }

    @Test
    fun `a puncture to zero repeated every second is accepted within the confirmation time and is no spike`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        val first = 1_000L
        // The receiver repeats the slot's cached value every second.
        val acceptedAt = (0..60).map { first + it * 1_000L }.firstOrNull { at ->
            guard.offer(reading(0f, at), accepted) != null
        }
        assertEquals(first + SpikeGuard.CONFIRM_MS, acceptedAt)
        assertEquals(0, guard.spikeCount("FL"))
        assertFalse(guard.isFaulty("FL"))
    }

    @Test
    fun `three spikes make the sensor faulty until the session ends`() {
        val guard = SpikeGuard()
        val accepted = reading(230f, 0)
        repeat(SpikeGuard.FAULTY_SPIKES) { i ->
            guard.offer(reading(0f, i * 100_000L + 1_000), accepted)
            guard.offer(reading(230f, i * 100_000L + 2_000), accepted)
        }
        assertTrue(guard.isFaulty("FL"))
        guard.reset()
        assertFalse(guard.isFaulty("FL"))
    }

    // --- SlowLeak ---

    @Test
    fun `a wheel losing more than the others is a slow leak`() {
        val spans = mapOf(
            "FL" to SlowLeak.Span(230f, 205f),
            "FR" to SlowLeak.Span(230f, 226f),
            "RL" to SlowLeak.Span(230f, 225f),
            "RR" to SlowLeak.Span(230f, 227f)
        )
        assertEquals(setOf("FL"), SlowLeak.find(spans))
    }

    @Test
    fun `all wheels losing alike is no slow leak`() {
        val spans = listOf("FL", "FR", "RL", "RR").associateWith { SlowLeak.Span(230f, 200f) }
        assertTrue(SlowLeak.find(spans).isEmpty())
    }

    @Test
    fun `fewer than three wheels with a history tell nothing`() {
        val spans = mapOf("FL" to SlowLeak.Span(230f, 150f), "FR" to SlowLeak.Span(230f, 230f))
        assertTrue(SlowLeak.find(spans).isEmpty())
    }

    @Test
    fun `reference is the median and refilling clears`() {
        assertEquals(230f, SlowLeak.reference(listOf(240f, 230f, 220f)), 0.01f)
        assertTrue(SlowLeak.reference(emptyList()).isNaN())
        assertTrue(SlowLeak.refilled(205f, 205f + SlowLeak.REFILL_KPA))
        assertFalse(SlowLeak.refilled(205f, 210f))
    }
}
