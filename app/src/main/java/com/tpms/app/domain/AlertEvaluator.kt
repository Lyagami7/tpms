package com.tpms.app.domain

import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertThresholds
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor

object AlertEvaluator {
    private const val LOW_BATTERY_PERCENT = 10
    private const val BATTERY_OK_PERCENT = 15
    private const val BATTERY_OK_HOLD_MS = 10 * 60_000L
    private const val LEAK_HOLD_MS = 15_000L
    private const val PRESSURE_MARGIN_KPA = 10f
    private const val TEMP_MARGIN_CELSIUS = 3f
    private const val DROP_NOISE_KPA = 0.05f

    /** Fast loss: a fall of at least [DROP_KPA] against any pressure of the last [DROP_WINDOW_MS]. */
    const val DROP_KPA = 30f
    const val DROP_WINDOW_MS = 10 * 60_000L
    const val SAMPLE_EVERY_MS = 30_000L

    /** A lost sensor whose pressure fell by this much in the last 10 min may be a burst tyre: FAULT. */
    const val LOST_FALL_KPA = 15f

    /**
     * Decides the shown alert and its level for a confirmed reading and updates [memory].
     *
     * FAULT ("Опасно"):
     * - PRESSURE_DROP: a fall of [DROP_KPA] within [DROP_WINDOW_MS], counted at one temperature
     *   ([PressureTemperature.REFERENCE_C]) so a tyre cooling down is no loss (clears once the
     *   pressure held for that window); or the receiver's leak flag held 15 s while the pressure is
     *   below the low limit (the flag alone also shows up when a sensor is screwed on or off).
     * - LOW_PRESSURE below the critical limit (cleared 10 kPa above it, then ATTENTION).
     * - HIGH_TEMP at or over the critical limit (cleared 3 °C below it).
     * - SENSOR_LOST (the receiver's no-signal flag) when the pressure was falling or low before.
     *
     * ATTENTION ("Внимание"): LOW_PRESSURE / HIGH_PRESSURE past the limits and HIGH_TEMP (hysteresis
     * 10 kPa / 3 °C); SENSOR_LOST (no-signal flag) otherwise — usually a dead battery.
     *
     * Low battery is no alert: latched into [AlertDecision.batteryLow] (clears only after the flag is
     * off and the level is >= 15 % or unknown for 10 min straight) and shown as a quiet icon.
     *
     * The spare only gets LOW_PRESSURE (ATTENTION, presented without a signal); without a fifth
     * sensor the receiver fills its slot with a dummy, which never reaches a wheel. Several
     * conditions: the highest level wins, then [AlertRank]. Every reading updates each condition's
     * memory, whichever alert ends up shown.
     */
    fun evaluate(
        sensor: TireSensor,
        thresholds: AlertThresholds,
        memory: AlertMemory,
        now: Long
    ): AlertDecision {
        // A no-signal frame carries no measurement, so it must not move any remembered state.
        if (sensor.flags.noSignal) {
            return AlertDecision(AlertType.SENSOR_LOST, lostLevel(memory, now), memory, batteryLow = memory.batteryLatched)
        }

        val spare = WheelLayout.isSpare(sensor)
        val leakSinceMs = if (sensor.flags.leak) memory.leakSinceMs ?: now else null
        val pressure = if (spare) spareAlert(sensor.pressureKpa, thresholds, memory) else pressureAlert(sensor.pressureKpa, thresholds, memory)
        val temp = if (spare) null else tempAlert(sensor.temperatureCelsius, thresholds, memory)
        val reference = PressureTemperature.atReference(sensor.pressureKpa, sensor.temperatureCelsius)
        val samples = if (spare) emptyList() else recordSample(memory.pressureSamples, reference, now)
        val drop = if (spare) null else recentDrop(samples, sensor.pressureKpa, sensor.temperatureCelsius, now)
        val dropping = drop != null && drop >= DROP_KPA
        val leakHeld = leakSinceMs != null && now - leakSinceMs >= LEAK_HOLD_MS
        val leakConfirmed = leakHeld && !spare && (dropping || sensor.pressureKpa < thresholds.lowPressureKpa)
        val battery = batteryLatch(sensor, memory, now)
        val next = AlertMemory(
            pressureAlert = pressure?.first,
            pressureFault = pressure?.second == AlertLevel.FAULT,
            tempAlert = temp != null,
            tempFault = temp == AlertLevel.FAULT,
            leakSinceMs = leakSinceMs,
            batteryLatched = battery.latched,
            batteryOkSinceMs = battery.okSinceMs,
            pressureSamples = samples
        )
        val candidates = buildList {
            if (dropping || leakConfirmed) add(AlertType.PRESSURE_DROP to AlertLevel.FAULT)
            pressure?.let { add(it) }
            temp?.let { add(AlertType.HIGH_TEMP to it) }
        }
        val chosen = candidates.maxWithOrNull(AlertRank)
        return AlertDecision(chosen?.first, chosen?.second, next, drop, battery.latched)
    }

    /**
     * Level of a sensor that stopped responding, from what it said before: FAULT when the pressure
     * was low or falling (a burst tyre can destroy the sensor), else ATTENTION.
     */
    fun lostLevel(memory: AlertMemory, now: Long): AlertLevel {
        if (memory.pressureAlert == AlertType.LOW_PRESSURE) return AlertLevel.FAULT
        val last = memory.pressureSamples.lastOrNull() ?: return AlertLevel.ATTENTION
        val fall = recentDrop(memory.pressureSamples, last.kpa, PressureTemperature.REFERENCE_C, now) ?: 0f
        return if (fall >= LOST_FALL_KPA) AlertLevel.FAULT else AlertLevel.ATTENTION
    }

    /** The spare: LOW_PRESSURE (ATTENTION) below the low limit, with the same hysteresis; nothing else. */
    private fun spareAlert(kpa: Float, t: AlertThresholds, memory: AlertMemory): Pair<AlertType, AlertLevel>? {
        val low = kpa < t.lowPressureKpa ||
            (memory.pressureAlert == AlertType.LOW_PRESSURE && kpa < t.lowPressureKpa + PRESSURE_MARGIN_KPA)
        return if (low) AlertType.LOW_PRESSURE to AlertLevel.ATTENTION else null
    }

    /** LOW / HIGH pressure with its level, hysteresis on clear for both the alert and the FAULT. */
    private fun pressureAlert(kpa: Float, t: AlertThresholds, memory: AlertMemory): Pair<AlertType, AlertLevel>? {
        val heldLowFault = memory.pressureAlert == AlertType.LOW_PRESSURE && memory.pressureFault
        val critical = kpa < t.criticalLowPressureKpa ||
            (heldLowFault && kpa < t.criticalLowPressureKpa + PRESSURE_MARGIN_KPA)
        val type = when {
            critical || kpa < t.lowPressureKpa -> AlertType.LOW_PRESSURE
            kpa > t.highPressureKpa -> AlertType.HIGH_PRESSURE
            memory.pressureAlert == AlertType.LOW_PRESSURE && kpa < t.lowPressureKpa + PRESSURE_MARGIN_KPA -> AlertType.LOW_PRESSURE
            memory.pressureAlert == AlertType.HIGH_PRESSURE && kpa > t.highPressureKpa - PRESSURE_MARGIN_KPA -> AlertType.HIGH_PRESSURE
            else -> return null
        }
        return type to if (type == AlertType.LOW_PRESSURE && critical) AlertLevel.FAULT else AlertLevel.ATTENTION
    }

    /** HIGH_TEMP level, or null; hysteresis on clear for both the alert and the FAULT. */
    private fun tempAlert(celsius: Float, t: AlertThresholds, memory: AlertMemory): AlertLevel? {
        val critical = celsius >= t.criticalTempCelsius ||
            (memory.tempFault && celsius > t.criticalTempCelsius - TEMP_MARGIN_CELSIUS)
        return when {
            critical -> AlertLevel.FAULT
            celsius > t.highTempCelsius -> AlertLevel.ATTENTION
            memory.tempAlert && celsius > t.highTempCelsius - TEMP_MARGIN_CELSIUS -> AlertLevel.ATTENTION
            else -> null
        }
    }

    /** Keeps the samples of the last window; adds [kpa] (at the reference temperature) when the newest is [SAMPLE_EVERY_MS] old. */
    private fun recordSample(samples: List<PressureSample>, kpa: Float, now: Long): List<PressureSample> {
        if (!kpa.isFinite()) return samples
        // A clock that went back drops the history rather than mixing two timelines.
        val kept = samples.filter { it.atMs in (now - DROP_WINDOW_MS)..now }
        val newest = kept.lastOrNull()
        return if (newest == null || now - newest.atMs >= SAMPLE_EVERY_MS) kept + PressureSample(now, kpa) else kept
    }

    /**
     * Fall of [kpa] (measured at [celsius]) against the highest sample of the window brought to
     * [celsius]; null when it did not fall.
     */
    private fun recentDrop(samples: List<PressureSample>, kpa: Float, celsius: Float, now: Long): Float? {
        if (!kpa.isFinite()) return null
        val highest = samples.filter { now - it.atMs <= DROP_WINDOW_MS }.maxOfOrNull { it.kpa } ?: return null
        val highestNow = PressureTemperature.atTemperature(highest, PressureTemperature.REFERENCE_C, celsius)
        // Converting through the reference temperature leaves float noise: not a fall.
        return (highestNow - kpa).takeIf { it > DROP_NOISE_KPA }
    }

    private data class BatteryLatch(val latched: Boolean, val okSinceMs: Long? = null)

    private fun batteryLatch(sensor: TireSensor, memory: AlertMemory, now: Long): BatteryLatch {
        val percent = sensor.batteryPercent
        val lowNow = sensor.flags.lowBattery || (percent != null && percent < LOW_BATTERY_PERCENT)
        if (lowNow) return BatteryLatch(latched = true)
        if (!memory.batteryLatched) return BatteryLatch(latched = false)
        // Not low-now, so the flag is off; 10..14 % is neither low nor healthy and restarts the clock.
        val okNow = percent == null || percent >= BATTERY_OK_PERCENT
        if (!okNow) return BatteryLatch(latched = true)
        val okSince = memory.batteryOkSinceMs ?: now
        return if (now - okSince >= BATTERY_OK_HOLD_MS) {
            BatteryLatch(latched = false)
        } else {
            BatteryLatch(latched = true, okSinceMs = okSince)
        }
    }
}
