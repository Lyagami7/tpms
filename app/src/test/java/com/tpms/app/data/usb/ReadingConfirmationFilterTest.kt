package com.tpms.app.data.usb

import com.tpms.app.domain.model.SensorFlags
import com.tpms.app.domain.model.TireSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ReadingConfirmationFilterTest {

    private lateinit var filter: ReadingConfirmationFilter

    @Before
    fun setUp() {
        filter = ReadingConfirmationFilter(windowMs = 5_000L)
    }

    @Test
    fun firstReading_isHeldUntilRepeated() {
        assertNull(filter.offer(reading(240f, at = 0L)))

        val confirmed = filter.offer(reading(240f, at = 500L))

        assertEquals(240f, confirmed!!.pressureKpa, 0.01f)
        assertEquals(500L, confirmed.timestamp)
    }

    @Test
    fun confirmedValue_passesThroughOnEveryRepeat() {
        filter.offer(reading(240f, at = 0L))
        filter.offer(reading(240f, at = 500L))

        assertEquals(60_000L, filter.offer(reading(240f, at = 60_000L))!!.timestamp)
    }

    @Test
    fun singleGarbageFrame_neverReachesCaller() {
        filter.offer(reading(240f, at = 0L))
        filter.offer(reading(240f, at = 500L))

        assertNull(filter.offer(reading(17f, at = 1_000L)))
        assertEquals(240f, filter.offer(reading(240f, at = 1_500L))!!.pressureKpa, 0.01f)
        assertNull(filter.offer(reading(240f, flags = SensorFlags(noSignal = true), at = 2_000L)))
    }

    @Test
    fun newValue_isAcceptedOnceRepeatedWithinWindow() {
        filter.offer(reading(240f, at = 0L))
        filter.offer(reading(240f, at = 500L))

        assertNull(filter.offer(reading(200f, at = 1_000L)))
        assertEquals(200f, filter.offer(reading(200f, at = 1_500L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun repeatOutsideWindow_startsConfirmationAgain() {
        assertNull(filter.offer(reading(200f, at = 0L)))
        assertNull(filter.offer(reading(200f, at = 5_001L)))

        assertEquals(200f, filter.offer(reading(200f, at = 5_500L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun sensorsAreConfirmedIndependently() {
        filter.offer(reading(240f, id = "FL", at = 0L))
        assertNull(filter.offer(reading(240f, id = "FR", at = 100L)))

        assertEquals("FL", filter.offer(reading(240f, id = "FL", at = 200L))!!.id)
    }

    @Test
    fun hid_singleTransmissionsOfAFallingPressureStillConfirm() {
        val hid = ReadingConfirmationFilter.forHid()
        assertNull(hid.offer(reading(230f, at = 0L)))
        // One transmission a minute, each a few kPa lower: never the same value twice.
        assertEquals(226f, hid.offer(reading(226f, at = 60_000L))!!.pressureKpa, 0.01f)
        assertEquals(221f, hid.offer(reading(221f, at = 120_000L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun hid_bigJumpStillNeedsASecondCloseReading() {
        val hid = ReadingConfirmationFilter.forHid()
        hid.offer(reading(230f, at = 0L))
        hid.offer(reading(230f, at = 60_000L))
        assertNull(hid.offer(reading(30f, at = 120_000L)))
        assertEquals(31f, hid.offer(reading(31f, at = 180_000L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun hid_secondReadingOutsideTheWindowIsNotConfirmed() {
        val hid = ReadingConfirmationFilter.forHid()
        assertNull(hid.offer(reading(230f, at = 0L)))
        assertNull(hid.offer(reading(230f, at = ReadingConfirmationFilter.HID_WINDOW_MS + 1)))
    }

    @Test
    fun hid_fastLeakIsConfirmedWhileStillFalling() {
        val hid = ReadingConfirmationFilter.forHid()
        hid.offer(reading(230f, at = 0L))
        hid.offer(reading(230f, at = 60_000L))
        // A puncture: 30 kPa between transmissions 10 s apart, never twice the same value.
        val passed = listOf(200f, 170f, 140f, 110f, 80f, 50f).mapIndexedNotNull { i, kpa ->
            hid.offer(reading(kpa, at = 70_000L + i * 10_000L))?.pressureKpa
        }
        assertEquals(listOf(170f, 110f, 50f), passed)
    }

    @Test
    fun hid_fallWithoutConfirmedBaselineIsConfirmed() {
        val hid = ReadingConfirmationFilter.forHid()
        assertNull(hid.offer(reading(150f, at = 0L)))
        assertEquals(120f, hid.offer(reading(120f, at = 10_000L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun hid_singleLowFrameBetweenNormalOnesIsDropped() {
        val hid = ReadingConfirmationFilter.forHid()
        hid.offer(reading(230f, at = 0L))
        hid.offer(reading(230f, at = 60_000L))
        assertNull(hid.offer(reading(40f, at = 120_000L)))
        // The next real transmission is back near the confirmed value: the low frame never passes.
        assertEquals(229f, hid.offer(reading(229f, at = 180_000L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun hid_risingJumpStillNeedsASecondCloseReading() {
        val hid = ReadingConfirmationFilter.forHid()
        hid.offer(reading(200f, at = 0L))
        hid.offer(reading(200f, at = 60_000L))
        assertNull(hid.offer(reading(260f, at = 120_000L)))
        assertNull(hid.offer(reading(300f, at = 130_000L)))
    }

    @Test
    fun hid_twoLeakFlaggedTransmissionsConfirm() {
        val hid = ReadingConfirmationFilter.forHid()
        hid.offer(reading(230f, at = 0L))
        hid.offer(reading(230f, at = 60_000L))
        val leak = SensorFlags(leak = true)
        assertNull(hid.offer(reading(215f, flags = leak, at = 70_000L)))
        // Not a fall and 10 kPa apart: only the leak flag confirms it.
        assertEquals(225f, hid.offer(reading(225f, flags = leak, at = 75_000L))!!.pressureKpa, 0.01f)
    }

    @Test
    fun aa55_flappingBetweenTwoValuesNeverConfirmsEither() {
        // Two values in turn, a second apart: neither ever arrives twice in a row.
        val passed = (0 until 20).mapNotNull { i ->
            filter.offer(reading(if (i % 2 == 0) 240f else 17f, at = i * 1_000L))
        }
        assertEquals(emptyList<TireSensor>(), passed)
    }

    @Test
    fun aa55_flappingAwayFromTheConfirmedValueOnlyPassesTheConfirmedOne() {
        filter.offer(reading(240f, at = 0L))
        filter.offer(reading(240f, at = 500L))

        val passed = (1..20).mapNotNull { i ->
            filter.offer(reading(if (i % 2 == 0) 240f else 17f, at = i * 1_000L))?.pressureKpa
        }
        assertEquals(List(10) { 240f }, passed)
    }

    @Test
    fun hid_flappingToALowValueNeverConfirmsIt() {
        val hid = ReadingConfirmationFilter.forHid()
        hid.offer(reading(230f, at = 0L))
        hid.offer(reading(230f, at = 60_000L))

        // A bad low frame between each two good transmissions, 10 s apart.
        val passed = (1..20).mapNotNull { i ->
            hid.offer(reading(if (i % 2 == 0) 230f else 40f, at = 60_000L + i * 10_000L))?.pressureKpa
        }
        assertEquals(List(10) { 230f }, passed)
    }

    @Test
    fun aa55_doesNotConfirmFalls() {
        // The AA55 receiver repeats its cache: a real change confirms by repetition, so no fall rule.
        assertNull(filter.offer(reading(200f, at = 0L)))
        assertNull(filter.offer(reading(180f, at = 1_000L)))
    }

    private fun reading(
        pressureKpa: Float,
        id: String = "FL",
        flags: SensorFlags = SensorFlags.NONE,
        at: Long
    ) = TireSensor(
        id = id,
        label = id,
        pressureKpa = pressureKpa,
        temperatureCelsius = 20f,
        batteryPercent = null,
        alertType = null,
        timestamp = at,
        flags = flags
    )
}
