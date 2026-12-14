package com.tpms.app.data.settings

import com.tpms.app.domain.ConnectionHealthPolicy
import com.tpms.app.domain.model.AlertThresholds

/**
 * Allowed ranges of the service-menu values (and their stepper steps). Applied by the steppers, on
 * every write, on load and on import: a hand-edited or damaged settings file must not switch an
 * alert off unnoticed (a high-temperature limit of 500 °C) or make the session reconnect in a loop
 * (a 0 s timeout). Not a number → the default.
 */
object SettingsLimits {
    const val HIGH_TEMP_MIN_C = 60f
    const val HIGH_TEMP_MAX_C = 120f
    const val HIGH_TEMP_STEP_C = 5f
    const val STALE_FRAME_MIN_MS = 30_000L
    const val STALE_FRAME_MAX_MS = 300_000L
    const val STALE_FRAME_STEP_MS = 10_000L
    const val SILENCE_MIN_MS = 5_000L
    const val SILENCE_MAX_MS = 120_000L
    const val MIN_LIVE_WHEEL_MIN_KPA = 0f
    const val MIN_LIVE_WHEEL_MAX_KPA = 500f
    const val MIN_LIVE_WHEEL_STEP_KPA = 10f

    fun highTempCelsius(value: Float?): Float =
        value?.takeIf { it.isFinite() }?.coerceIn(HIGH_TEMP_MIN_C, HIGH_TEMP_MAX_C)
            ?: AlertThresholds().highTempCelsius

    fun staleFrameTimeoutMs(value: Long?): Long =
        value?.coerceIn(STALE_FRAME_MIN_MS, STALE_FRAME_MAX_MS) ?: ConnectionHealthPolicy.DEFAULT_STALE_FRAME_MS

    fun silenceTimeoutMs(value: Long?): Long =
        value?.coerceIn(SILENCE_MIN_MS, SILENCE_MAX_MS) ?: ConnectionHealthPolicy.DEFAULT_SILENCE_MS

    fun minLiveWheelPressureKpa(value: Float?): Float =
        value?.takeIf { it.isFinite() }?.coerceIn(MIN_LIVE_WHEEL_MIN_KPA, MIN_LIVE_WHEEL_MAX_KPA)
            ?: SensorValidatorDefaults.MIN_LIVE_WHEEL_PRESSURE_KPA
}
