package com.tpms.app.domain

import com.tpms.app.domain.model.TireSensor

/**
 * Which confirmed readings go into the history database. A repeating AA55 receiver confirms every
 * repeat of a wheel's cached value (about every 2 s): writing each one would grow the history by
 * ~170 000 rows a day and wear the head unit's flash. A reading is written when its value or alert
 * changed, or when [minIntervalMs] passed since the sensor's last written reading.
 * Not thread-safe: the repository calls it under its wheels lock.
 */
class HistoryThrottle(private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS) {

    private data class Written(
        val atMs: Long,
        val pressureKpa: Float,
        val temperatureCelsius: Float,
        val alert: Pair<Any?, Any?>
    )

    private val written = HashMap<String, Written>()

    /** True when [sensor] should be written; it is then remembered as the sensor's last written reading. */
    fun shouldWrite(sensor: TireSensor): Boolean {
        val last = written[sensor.id]
        val current = Written(
            sensor.timestamp,
            sensor.pressureKpa,
            sensor.temperatureCelsius,
            sensor.alertType to sensor.alertLevel
        )
        val due = last == null ||
            last.pressureKpa != current.pressureKpa ||
            last.temperatureCelsius != current.temperatureCelsius ||
            last.alert != current.alert ||
            sensor.timestamp - last.atMs !in 0 until minIntervalMs
        if (due) written[sensor.id] = current
        return due
    }

    /** Forgets sensors no longer seen. */
    fun retain(ids: Set<String>) {
        written.keys.retainAll(ids)
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 60_000L
    }
}
