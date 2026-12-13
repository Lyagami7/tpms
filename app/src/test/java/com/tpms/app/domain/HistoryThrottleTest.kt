package com.tpms.app.domain

import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryThrottleTest {

    private val throttle = HistoryThrottle(minIntervalMs = 60_000L)

    private fun reading(
        pressure: Float = 230f,
        temp: Float = 20f,
        at: Long,
        id: String = "FL",
        alert: AlertType? = null,
        level: AlertLevel? = null
    ) = TireSensor(
        id = id, label = id, pressureKpa = pressure, temperatureCelsius = temp, batteryPercent = null,
        alertType = alert, timestamp = at, alertLevel = level
    )

    @Test
    fun repeatsOfTheSameValueAreWrittenOncePerInterval() {
        // An AA55 receiver repeats the cached value every 2 s for ten minutes.
        val written = (0L until 600_000L step 2_000L).count { throttle.shouldWrite(reading(at = it)) }
        assertEquals(10, written)
    }

    @Test
    fun aChangedValueIsWrittenAtOnce() {
        assertTrue(throttle.shouldWrite(reading(at = 0L)))
        assertTrue(throttle.shouldWrite(reading(pressure = 228f, at = 2_000L)))
        assertTrue(throttle.shouldWrite(reading(pressure = 228f, temp = 21f, at = 4_000L)))
        assertFalse(throttle.shouldWrite(reading(pressure = 228f, temp = 21f, at = 6_000L)))
    }

    @Test
    fun aChangedAlertIsWrittenAtOnce() {
        assertTrue(throttle.shouldWrite(reading(at = 0L)))
        assertTrue(throttle.shouldWrite(reading(at = 2_000L, alert = AlertType.SENSOR_LOST, level = AlertLevel.ATTENTION)))
        assertTrue(throttle.shouldWrite(reading(at = 4_000L, alert = AlertType.SENSOR_LOST, level = AlertLevel.FAULT)))
    }

    @Test
    fun sensorsAreThrottledIndependently() {
        assertTrue(throttle.shouldWrite(reading(at = 0L, id = "FL")))
        assertTrue(throttle.shouldWrite(reading(at = 1_000L, id = "FR")))
        assertFalse(throttle.shouldWrite(reading(at = 2_000L, id = "FL")))
    }

    @Test
    fun aClockStepBackWritesAgain() {
        assertTrue(throttle.shouldWrite(reading(at = 100_000L)))
        assertTrue(throttle.shouldWrite(reading(at = 50_000L)))
    }

    @Test
    fun retainForgetsOtherSensors() {
        throttle.shouldWrite(reading(at = 0L, id = "FL"))
        throttle.shouldWrite(reading(at = 0L, id = "FR"))
        throttle.retain(setOf("FR"))
        assertTrue(throttle.shouldWrite(reading(at = 1_000L, id = "FL")))
        assertFalse(throttle.shouldWrite(reading(at = 1_000L, id = "FR")))
    }
}
