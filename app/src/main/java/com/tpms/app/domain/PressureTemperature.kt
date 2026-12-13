package com.tpms.app.domain

/**
 * Tyre pressure against temperature: the air in a tyre is a gas in a (nearly) fixed volume, so its
 * absolute pressure follows its absolute temperature. Comparing two readings taken at different
 * temperatures — a wheel now and an hour ago, a wheel and its axle mate, a cold morning and a warm
 * garage — needs both brought to one temperature first. Pure.
 */
object PressureTemperature {

    /** Temperature the rate-of-loss and slow-leak histories are kept at. */
    const val REFERENCE_C = 20f

    private const val KELVIN = 273.15f
    private const val ATMOSPHERE_KPA = 101.325f

    /** Gauge [kpa] measured at [fromC] as it would read at [toC]; [kpa] unchanged for a temperature it cannot use. */
    fun atTemperature(kpa: Float, fromC: Float, toC: Float): Float {
        val fromK = fromC + KELVIN
        val toK = toC + KELVIN
        if (!kpa.isFinite() || !fromK.isFinite() || !toK.isFinite() || fromK <= 0f || toK <= 0f) return kpa
        return (kpa + ATMOSPHERE_KPA) * toK / fromK - ATMOSPHERE_KPA
    }

    /** Gauge [kpa] measured at [celsius] brought to [REFERENCE_C]. */
    fun atReference(kpa: Float, celsius: Float): Float = atTemperature(kpa, celsius, REFERENCE_C)
}
