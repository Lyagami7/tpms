package com.tpms.app.data.settings

import com.tpms.app.domain.ConnectionHealthPolicy
import com.tpms.app.domain.model.AlertThresholds
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLimitsTest {

    @Test
    fun highTempOutsideTheRangeIsClamped() {
        assertEquals(SettingsLimits.HIGH_TEMP_MAX_C, SettingsLimits.highTempCelsius(500f), 0f)
        assertEquals(SettingsLimits.HIGH_TEMP_MIN_C, SettingsLimits.highTempCelsius(-10f), 0f)
        assertEquals(85f, SettingsLimits.highTempCelsius(85f), 0f)
    }

    @Test
    fun missingOrNotANumberGivesTheDefault() {
        assertEquals(AlertThresholds().highTempCelsius, SettingsLimits.highTempCelsius(Float.NaN), 0f)
        assertEquals(AlertThresholds().highTempCelsius, SettingsLimits.highTempCelsius(null), 0f)
        assertEquals(SensorValidatorDefaults.MIN_LIVE_WHEEL_PRESSURE_KPA, SettingsLimits.minLiveWheelPressureKpa(Float.NaN), 0f)
        assertEquals(ConnectionHealthPolicy.DEFAULT_STALE_FRAME_MS, SettingsLimits.staleFrameTimeoutMs(null))
        assertEquals(ConnectionHealthPolicy.DEFAULT_SILENCE_MS, SettingsLimits.silenceTimeoutMs(null))
    }

    @Test
    fun timeoutsCannotMakeTheSessionReconnectInALoop() {
        assertEquals(SettingsLimits.STALE_FRAME_MIN_MS, SettingsLimits.staleFrameTimeoutMs(0L))
        assertEquals(SettingsLimits.SILENCE_MIN_MS, SettingsLimits.silenceTimeoutMs(-1L))
        assertEquals(SettingsLimits.STALE_FRAME_MAX_MS, SettingsLimits.staleFrameTimeoutMs(Long.MAX_VALUE))
    }

    @Test
    fun minLiveWheelPressureIsClamped() {
        assertEquals(SettingsLimits.MIN_LIVE_WHEEL_MAX_KPA, SettingsLimits.minLiveWheelPressureKpa(5000f), 0f)
        assertEquals(0f, SettingsLimits.minLiveWheelPressureKpa(-5f), 0f)
    }

    @Test
    fun importClampsAHandEditedFile() {
        val imported = SettingsExporter.import(
            """{"version":7,"target_pressure_kpa":230,"high_temp_celsius":500,""" +
                """"stale_frame_timeout_ms":0,"min_live_wheel_pressure_kpa":9999}"""
        )
        assertEquals(SettingsLimits.HIGH_TEMP_MAX_C, imported.highTempCelsius, 0f)
        assertEquals(SettingsLimits.STALE_FRAME_MIN_MS, imported.staleFrameTimeoutMs)
        assertEquals(SettingsLimits.MIN_LIVE_WHEEL_MAX_KPA, imported.minLiveWheelPressureKpa, 0f)
    }
}
