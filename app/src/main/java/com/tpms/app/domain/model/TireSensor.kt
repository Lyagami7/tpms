package com.tpms.app.domain.model

data class TireSensor(
    val id: String,
    val label: String = "",
    val pressureKpa: Float,
    val temperatureCelsius: Float,
    /** Battery level when the protocol reports one; null when it only reports [SensorFlags.lowBattery]. */
    val batteryPercent: Int?,
    val alertType: AlertType?,
    val timestamp: Long,
    val flags: SensorFlags = SensorFlags.NONE,
    /** Calibration offset already included in [pressureKpa] ([com.tpms.app.domain.PressureCalibration]). */
    val pressureOffsetKpa: Float = 0f,
    /**
     * Since when the reported value (pressure, temperature, flags) is unchanged; 0 = unknown (then
     * [timestamp] stands in). Set by the repository; a frozen value betrays a dead AA55 sensor
     * ([com.tpms.app.domain.WheelCrossCheck]).
     */
    val valueSinceMs: Long = 0L,
    /** Level of [alertType] ([com.tpms.app.domain.AlertEvaluator]); null when there is no alert. */
    val alertLevel: AlertLevel? = null,
    /** How far the pressure fell against the highest of the last 10 min, when it fell; for the alert window. */
    val recentDropKpa: Float? = null,
    /**
     * Low battery latched by [com.tpms.app.domain.AlertEvaluator] (flag or level, held 10 min after it
     * looks healthy again). Shown as a quiet icon on the wheel, never as an alert.
     */
    val batteryLow: Boolean = false,
    /**
     * Typical gap between this sensor's transmissions (HID) or value changes (AA55/Deelife), median of
     * the last few; 0 = not known yet. Set by the repository; [com.tpms.app.domain.WheelCrossCheck]
     * scales "not responding" by the other wheels' gaps.
     */
    val intervalMs: Long = 0L,
    /** Since when the wheel runs much hotter than the others; null = it does not ([com.tpms.app.domain.WheelCrossCheck]). */
    val hotSinceMs: Long? = null
) {
    /** The pressure as the sensor reported it, before the calibration offset. */
    val rawPressureKpa: Float get() = pressureKpa - pressureOffsetKpa
    val isAlert: Boolean get() = alertType != null
    val isFault: Boolean get() = alertLevel == AlertLevel.FAULT
    val isLowBattery: Boolean get() = flags.lowBattery || batteryLow || alertType == AlertType.BATTERY_LOW
}

/** Hardware status reported by the receiver itself, independent of alert thresholds. */
data class SensorFlags(
    val noSignal: Boolean = false,
    val leak: Boolean = false,
    val lowBattery: Boolean = false
) {
    companion object {
        val NONE = SensorFlags()
    }
}

enum class AlertType {
    LOW_PRESSURE, HIGH_PRESSURE, HIGH_TEMP,

    /** No longer produced (the battery is a quiet icon, [TireSensor.batteryLow]); kept for stored data. */
    BATTERY_LOW,

    /** The sensor stopped responding (silent, or its value frozen on an AA55 receiver): often a dead battery. */
    SENSOR_LOST,

    /** Fast pressure loss: a fall of 30 kPa in 10 min (temperature-corrected), or the receiver's leak flag with low pressure. */
    PRESSURE_DROP,

    /** Clearly lower than the other wheel of its axle (temperature-corrected). */
    AXLE_GAP,

    /** Lost clearly more pressure over days than the other wheels. */
    SLOW_LEAK,

    /** Runs much hotter than the other wheels: a dragging brake or a bearing. */
    HOT_WHEEL,

    /** The sensor keeps sending values that jump away and back. */
    SENSOR_FAULTY
}

/**
 * How bad an alert is: [ATTENTION] — a deviation, driving on is fine;
 * [FAULT] — do not drive on (red window, repeating signal).
 */
enum class AlertLevel { ATTENTION, FAULT }
