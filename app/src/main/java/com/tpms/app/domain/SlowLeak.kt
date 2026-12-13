package com.tpms.app.domain

/**
 * Slow leak: a wheel that lost clearly more air over days than the other wheels (a nail). Pure;
 * the repository reads the history and checks once per session. Every pressure here is brought to
 * [PressureTemperature.REFERENCE_C], and each wheel is compared with the mean loss of the others, so
 * weather and seasons cancel out.
 */
object SlowLeak {

    /** A wheel is leaking when it lost this much more than the others did on average. */
    const val EXCESS_LOSS_KPA = 20f

    /** The comparison point: the first readings between [LOOKBACK_MS] and [MIN_AGE_MS] ago. */
    const val LOOKBACK_MS = 7L * 24 * 60 * 60_000L
    const val MIN_AGE_MS = 3L * 24 * 60 * 60_000L

    /** Readings of that day used for the comparison point (their median). */
    const val REFERENCE_READINGS = 20

    /** Inflated again: the pressure rose this much above the one at detection. */
    const val REFILL_KPA = 15f

    /** Then and now of one road wheel, both at the reference temperature. */
    data class Span(val thenKpa: Float, val nowKpa: Float) {
        val loss: Float get() = thenKpa - nowKpa
    }

    /**
     * Wheel ids that lost at least [EXCESS_LOSS_KPA] more than the mean of the others; at least three
     * wheels with a history are needed (two others to compare with).
     */
    fun find(spans: Map<String, Span>): Set<String> {
        val known = spans.filterValues { it.thenKpa.isFinite() && it.nowKpa.isFinite() }
        if (known.size < 3) return emptySet()
        return known.filter { (id, span) ->
            val others = known.filterKeys { it != id }.values.map { it.loss }
            span.loss - others.average().toFloat() >= EXCESS_LOSS_KPA
        }.keys
    }

    /** Median of [kpa] (at the reference temperature); NaN when empty. */
    fun reference(kpa: List<Float>): Float {
        val sorted = kpa.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return Float.NaN
        return sorted[(sorted.size - 1) / 2]
    }

    /** The wheel was inflated after the leak was found at [detectedKpa]. */
    fun refilled(detectedKpa: Float, nowKpa: Float): Boolean = nowKpa - detectedKpa >= REFILL_KPA
}
