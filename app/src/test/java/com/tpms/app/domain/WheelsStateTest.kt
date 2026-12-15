package com.tpms.app.domain

import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import com.tpms.app.domain.model.TpmsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class WheelsStateTest {

    private fun wheel(id: String, alert: AlertType? = null, level: AlertLevel? = null) = TireSensor(
        id = id, label = id, pressureKpa = 230f, temperatureCelsius = 20f, batteryPercent = null,
        alertType = alert, timestamp = 1_000L, alertLevel = level
    )

    @Test
    fun noAlertIsConnectedWithTheWheelsInSlotOrder() {
        val wheels = linkedMapOf("FL" to wheel("a"), "FR" to wheel("b"), "RL" to wheel("c"))
        assertEquals(TpmsState.Connected(wheels.values.toList(), 5_000L), WheelsState.of(wheels, 5_000L))
    }

    @Test
    fun noWheelIsConnectedWithoutSensors() {
        assertEquals(TpmsState.Connected(emptyList(), 7L), WheelsState.of(emptyMap(), 7L))
    }

    @Test
    fun theHigherLevelWinsOverTheHigherType() {
        val lost = wheel("a", AlertType.SENSOR_LOST, AlertLevel.ATTENTION)
        val hot = wheel("b", AlertType.HIGH_TEMP, AlertLevel.FAULT)
        val wheels = linkedMapOf("FL" to lost, "FR" to hot)
        val state = WheelsState.of(wheels, 5_000L) as TpmsState.Alert
        assertSame(hot, state.sensor)
        assertEquals(AlertType.HIGH_TEMP, state.type)
        assertEquals(TpmsState.Connected(listOf(lost, hot), 5_000L), state.previousState)
    }

    @Test
    fun withinALevelTheRankDecides() {
        val low = wheel("a", AlertType.LOW_PRESSURE, AlertLevel.ATTENTION)
        val high = wheel("b", AlertType.HIGH_PRESSURE, AlertLevel.ATTENTION)
        val state = WheelsState.of(linkedMapOf("FL" to high, "RR" to low), 0L) as TpmsState.Alert
        assertSame(low, state.sensor)
    }

    @Test
    fun tiesKeepSlotOrder() {
        val first = wheel("a", AlertType.LOW_PRESSURE, AlertLevel.FAULT)
        val second = wheel("b", AlertType.LOW_PRESSURE, AlertLevel.FAULT)
        val state = WheelsState.of(linkedMapOf("FL" to first, "FR" to second), 0L) as TpmsState.Alert
        assertSame(first, state.sensor)
    }

    @Test
    fun aMissingLevelCountsAsAttention() {
        val unleveled = wheel("a", AlertType.SENSOR_LOST, null)
        val fault = wheel("b", AlertType.BATTERY_LOW, AlertLevel.FAULT)
        val attention = wheel("c", AlertType.LOW_PRESSURE, AlertLevel.ATTENTION)
        assertSame(fault, (WheelsState.of(linkedMapOf("FL" to unleveled, "FR" to fault), 0L) as TpmsState.Alert).sensor)
        // Same level as ATTENTION: SENSOR_LOST outranks LOW_PRESSURE.
        assertSame(unleveled, (WheelsState.of(linkedMapOf("FL" to attention, "FR" to unleveled), 0L) as TpmsState.Alert).sensor)
    }
}
