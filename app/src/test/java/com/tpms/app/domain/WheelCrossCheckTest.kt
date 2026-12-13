package com.tpms.app.domain

import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.SensorFlags
import com.tpms.app.domain.model.TireSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WheelCrossCheckTest {

    private val now = 100_000_000L
    private val minute = 60_000L
    private val second = 1_000L

    private fun sensor(
        slot: String,
        pressure: Float = 230f,
        temp: Float = 20f,
        at: Long = now,
        valueSince: Long = 0L,
        alert: AlertType? = null,
        flags: SensorFlags = SensorFlags.NONE,
        level: AlertLevel? = alert?.let { AlertLevel.FAULT },
        interval: Long = 0L,
        hotSince: Long? = null,
        drop: Float? = null
    ) = TireSensor(
        id = "S_$slot",
        label = slot,
        pressureKpa = pressure,
        temperatureCelsius = temp,
        batteryPercent = null,
        alertType = alert,
        timestamp = at,
        flags = flags,
        valueSinceMs = valueSince,
        alertLevel = level,
        recentDropKpa = drop,
        intervalMs = interval,
        hotSinceMs = hotSince
    )

    private fun checked(
        target: TireSensor,
        others: List<TireSensor>,
        streaming: Boolean,
        previous: TireSensor? = target
    ): TireSensor {
        val wheels = (others + target).associateBy { it.label }
        return WheelCrossCheck.apply(target, target.label, wheels, previous, streaming, now)
    }

    private fun check(target: TireSensor, others: List<TireSensor>, streaming: Boolean, previous: TireSensor? = target): AlertType? =
        checked(target, others, streaming, previous).alertType

    // --- HID: silent sensor ---

    @Test
    fun `hid sensor silent past the upper bound while others transmit is lost, as attention`() {
        val silent = sensor("FL", at = now - WheelCrossCheck.HID_LOST_MAX_MS)
        val others = listOf(sensor("FR", at = now - minute), sensor("RL", at = now - minute), sensor("RR", at = now - 40 * minute))
        val result = checked(silent, others, streaming = false)
        assertEquals(AlertType.SENSOR_LOST, result.alertType)
        assertEquals(AlertLevel.ATTENTION, result.alertLevel)
    }

    @Test
    fun `hid limit is ten of the others' intervals`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, at = now - 10 * second, interval = 30 * second) }
        assertEquals(AlertType.SENSOR_LOST, check(sensor("FL", at = now - 5 * minute), others, streaming = false))
        assertNull(check(sensor("FL", at = now - 5 * minute + second), others, streaming = false))
    }

    @Test
    fun `hid limit never drops below the lower bound`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, at = now - second, interval = 3 * second) }
        assertNull(check(sensor("FL", at = now - WheelCrossCheck.HID_LOST_MIN_MS + second), others, streaming = false))
        assertEquals(AlertType.SENSOR_LOST, check(sensor("FL", at = now - WheelCrossCheck.HID_LOST_MIN_MS), others, streaming = false))
    }

    @Test
    fun `hid limit never exceeds the upper bound`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, at = now - minute, interval = 10 * minute) }
        assertEquals(AlertType.SENSOR_LOST, check(sensor("FL", at = now - WheelCrossCheck.HID_LOST_MAX_MS), others, streaming = false))
    }

    @Test
    fun `hid sensors all quiet on a parked car are not lost`() {
        val old = now - 40 * minute
        val silent = sensor("FL", at = old)
        val others = listOf(sensor("FR", at = old), sensor("RL", at = old), sensor("RR", at = now - minute))
        assertNull(check(silent, others, streaming = false))
    }

    @Test
    fun `lost stays lost when the other sensors fall quiet`() {
        val old = now - 40 * minute
        val silent = sensor("FL", at = old, alert = AlertType.SENSOR_LOST, level = AlertLevel.ATTENTION)
        val others = listOf(sensor("FR", at = old), sensor("RL", at = old), sensor("RR", at = old))
        assertEquals(AlertType.SENSOR_LOST, check(silent, others, streaming = false))
    }

    @Test
    fun `a fresh reading of a lost sensor clears it`() {
        val previous = sensor("FL", at = now - 40 * minute, alert = AlertType.SENSOR_LOST)
        val fresh = sensor("FL", at = now)
        assertNull(check(fresh, listOf(sensor("FR"), sensor("RL"), sensor("RR")), streaming = false, previous = previous))
    }

    @Test
    fun `a sensor lost while its pressure was falling is a fault`() {
        val silent = sensor("FL", at = now - WheelCrossCheck.HID_LOST_MAX_MS, drop = AlertEvaluator.LOST_FALL_KPA)
        val others = listOf("FR", "RL", "RR").map { sensor(it, at = now - minute) }
        assertEquals(AlertLevel.FAULT, checked(silent, others, streaming = false).alertLevel)
    }

    @Test
    fun `a sensor lost while its pressure was low is a fault`() {
        val silent = sensor("FL", at = now - WheelCrossCheck.HID_LOST_MAX_MS, alert = AlertType.LOW_PRESSURE, level = AlertLevel.ATTENTION)
        val others = listOf("FR", "RL", "RR").map { sensor(it, at = now - minute) }
        val result = checked(silent, others, streaming = false)
        assertEquals(AlertType.SENSOR_LOST, result.alertType)
        assertEquals(AlertLevel.FAULT, result.alertLevel)
    }

    // --- AA55: frozen value ---

    @Test
    fun `aa55 value frozen past the upper bound while the others change is lost`() {
        val frozen = sensor("FL", valueSince = now - WheelCrossCheck.FROZEN_LOST_MAX_MS)
        val others = listOf("FR", "RL", "RR").map { sensor(it, valueSince = now - minute) }
        assertEquals(AlertType.SENSOR_LOST, check(frozen, others, streaming = true))
    }

    @Test
    fun `aa55 limit is ten of the others' change intervals, at least the lower bound`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, valueSince = now - 30 * second, interval = 2 * minute) }
        assertEquals(AlertType.SENSOR_LOST, check(sensor("FL", valueSince = now - 20 * minute), others, streaming = true))
        assertNull(check(sensor("FL", valueSince = now - 19 * minute), others, streaming = true))
        val quick = listOf("FR", "RL", "RR").map { sensor(it, valueSince = now - 30 * second, interval = 10 * second) }
        assertNull(check(sensor("FL", valueSince = now - WheelCrossCheck.FROZEN_LOST_MIN_MS + second), quick, streaming = true))
    }

    @Test
    fun `two aa55 sensors with dead batteries do not hide each other`() {
        val frozenFl = sensor("FL", valueSince = now - WheelCrossCheck.FROZEN_LOST_MAX_MS)
        val frozenRr = sensor("RR", valueSince = now - 60 * minute)
        val live = listOf(sensor("FR", valueSince = now - minute), sensor("RL", valueSince = now - minute))
        assertEquals(AlertType.SENSOR_LOST, check(frozenFl, live + frozenRr, streaming = true))
        assertEquals(AlertType.SENSOR_LOST, check(frozenRr, live + frozenFl, streaming = true))
    }

    @Test
    fun `aa55 frozen value is fine while only one other wheel changes`() {
        val frozen = sensor("FL", valueSince = now - WheelCrossCheck.FROZEN_LOST_MAX_MS)
        val others = listOf(sensor("FR", valueSince = now - minute), sensor("RL", valueSince = now - 60 * minute), sensor("RR", valueSince = now - 60 * minute))
        assertNull(check(frozen, others, streaming = true))
    }

    @Test
    fun `aa55 values all frozen on a parked car are not lost`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, valueSince = now - 60 * minute) }
        assertNull(check(sensor("FL", valueSince = now - 60 * minute), others, streaming = true))
    }

    @Test
    fun `aa55 frame arrival time alone never makes a sensor look alive`() {
        // Repeated cache frames: timestamp is now, but the value has been the same for an hour.
        val frozen = sensor("FL", at = now, valueSince = now - 60 * minute)
        val others = listOf("FR", "RL", "RR").map { sensor(it, valueSince = now - minute) }
        assertEquals(AlertType.SENSOR_LOST, check(frozen, others, streaming = true))
    }

    // --- Axle gap ---

    @Test
    fun `wheel well below its axle mate is an axle gap, as attention`() {
        val low = sensor("RL", pressure = 230f - WheelCrossCheck.AXLE_GAP_RAISE_KPA)
        val result = checked(low, listOf(sensor("RR", pressure = 230f)), streaming = false)
        assertEquals(AlertType.AXLE_GAP, result.alertType)
        assertEquals(AlertLevel.ATTENTION, result.alertLevel)
    }

    @Test
    fun `small axle gap is fine`() {
        val wheel = sensor("RL", pressure = 230f - WheelCrossCheck.AXLE_GAP_RAISE_KPA + 1f)
        assertNull(check(wheel, listOf(sensor("RR", pressure = 230f)), streaming = false))
    }

    @Test
    fun `axle gap clears with hysteresis`() {
        val previous = sensor("RL", alert = AlertType.AXLE_GAP, level = AlertLevel.ATTENTION)
        val stillLow = sensor("RL", pressure = 230f - WheelCrossCheck.AXLE_GAP_CLEAR_KPA)
        assertEquals(AlertType.AXLE_GAP, check(stillLow, listOf(sensor("RR")), streaming = false, previous = previous))
        val recovered = sensor("RL", pressure = 230f - WheelCrossCheck.AXLE_GAP_CLEAR_KPA + 1f)
        assertNull(check(recovered, listOf(sensor("RR")), streaming = false, previous = previous))
    }

    @Test
    fun `a warm axle mate reading is brought to this wheel's temperature`() {
        // The mate read 255 kPa at +17 °C; at −5 °C that is about 228 kPa, level with this wheel.
        val wheel = sensor("RL", pressure = 220f, temp = -5f)
        assertNull(check(wheel, listOf(sensor("RR", pressure = 255f, temp = 17f)), streaming = false))
    }

    @Test
    fun `a really low wheel still has an axle gap against a warmer mate`() {
        val wheel = sensor("RL", pressure = 170f, temp = -5f)
        assertEquals(AlertType.AXLE_GAP, check(wheel, listOf(sensor("RR", pressure = 255f, temp = 17f)), streaming = false))
    }

    @Test
    fun `an aa55 axle mate frozen long before this wheel changed is not compared`() {
        // Dead battery: the receiver repeats the mate's old reading; this wheel was just inflated.
        val wheel = sensor("RL", pressure = 220f, valueSince = now - minute)
        val frozenMate = sensor("RR", pressure = 280f, valueSince = now - minute - WheelCrossCheck.FROZEN_LOST_MAX_MS)
        assertNull(check(wheel, listOf(frozenMate), streaming = true))
    }

    @Test
    fun `aa55 axle mates both steady on a parked car are compared`() {
        val wheel = sensor("RL", pressure = 180f, valueSince = now - 90 * minute)
        val mate = sensor("RR", pressure = 230f, valueSince = now - 120 * minute)
        assertEquals(AlertType.AXLE_GAP, check(wheel, listOf(mate), streaming = true))
    }

    @Test
    fun `a hid axle mate silent past the lost limit is not compared`() {
        val wheel = sensor("RL", pressure = 180f, at = now)
        val silentMate = sensor("RR", pressure = 230f, at = now - WheelCrossCheck.HID_LOST_MAX_MS)
        assertNull(check(wheel, listOf(silentMate), streaming = false))
    }

    @Test
    fun `a lost axle mate is not compared`() {
        val wheel = sensor("RL", pressure = 150f)
        assertNull(check(wheel, listOf(sensor("RR", pressure = 230f, alert = AlertType.SENSOR_LOST)), streaming = false))
    }

    // --- Hot wheel ---

    @Test
    fun `a wheel much hotter than the others for five minutes is a hot wheel`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, temp = 30f, at = now - minute) }
        val started = checked(sensor("FL", temp = 55f), others, streaming = false, previous = null)
        assertNull(started.alertType)
        assertEquals(now, started.hotSinceMs)
        val held = sensor("FL", temp = 55f, hotSince = now - WheelCrossCheck.HOT_HOLD_MS)
        val result = checked(sensor("FL", temp = 55f), others, streaming = false, previous = held)
        assertEquals(AlertType.HOT_WHEEL, result.alertType)
        assertEquals(AlertLevel.ATTENTION, result.alertLevel)
    }

    @Test
    fun `a hot wheel clears with hysteresis`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, temp = 30f, at = now - minute) }
        val held = sensor("FL", temp = 55f, hotSince = now - WheelCrossCheck.HOT_HOLD_MS)
        assertNotNull(checked(sensor("FL", temp = 30f + WheelCrossCheck.HOT_CLEAR_C), others, false, held).hotSinceMs)
        assertNull(checked(sensor("FL", temp = 30f + WheelCrossCheck.HOT_CLEAR_C - 1f), others, false, held).hotSinceMs)
    }

    @Test
    fun `no hot wheel without other wheels heard recently`() {
        val others = listOf("FR", "RL", "RR").map { sensor(it, temp = 10f, at = now - 60 * minute) }
        assertNull(checked(sensor("FL", temp = 55f), others, streaming = false, previous = null).hotSinceMs)
    }

    // --- Ranking, the spare ---

    @Test
    fun `own fault wins over an attention cross alert`() {
        val wheel = sensor("RL", pressure = 150f, alert = AlertType.LOW_PRESSURE, level = AlertLevel.FAULT)
        assertEquals(AlertType.LOW_PRESSURE, check(wheel, listOf(sensor("RR")), streaming = false))
    }

    @Test
    fun `a lower attention alert is replaced by the axle gap`() {
        val wheel = sensor("RL", pressure = 150f, alert = AlertType.HIGH_TEMP, level = AlertLevel.ATTENTION)
        val result = WheelCrossCheck.apply(wheel, "RL", mapOf("RL" to wheel, "RR" to sensor("RR")), wheel, false, now)
        assertEquals(AlertType.AXLE_GAP, result.alertType)
        assertEquals(AlertLevel.ATTENTION, result.alertLevel)
    }

    @Test
    fun `the spare is never checked`() {
        val spare = sensor("SP", at = now - 60 * minute)
        val others = listOf("FL", "FR", "RL", "RR").map { sensor(it) }
        assertNull(check(spare, others, streaming = false))
    }

    @Test
    fun `pressure is brought to another temperature like a gas in a fixed volume`() {
        assertEquals(228f, PressureTemperature.atTemperature(255f, fromC = 17f, toC = -5f), 1f)
        assertEquals(255f, PressureTemperature.atTemperature(255f, fromC = 17f, toC = 17f), 0.01f)
    }
}
