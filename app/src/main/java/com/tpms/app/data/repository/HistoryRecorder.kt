package com.tpms.app.data.repository

import com.tpms.app.data.db.SensorDao
import com.tpms.app.data.db.SensorReading
import com.tpms.app.data.usb.UsbDebugLog
import com.tpms.app.domain.HistoryThrottle
import com.tpms.app.domain.model.TireSensor
import kotlinx.coroutines.CancellationException

/**
 * Wheel readings → the history database (write-only): which readings are written ([HistoryThrottle]:
 * value or alert changed, else ≤ 1 / min) and the bound on its size (readings older than
 * [RETENTION_MS] deleted, at most once per [PRUNE_INTERVAL_MS]).
 *
 * [shouldRecord] and [retain] are not thread-safe: the repository calls them under its wheels lock.
 * [record] suspends on the database and is called off that lock.
 */
class HistoryRecorder(
    private val dao: SensorDao,
    private val log: UsbDebugLog
) {
    private val throttle = HistoryThrottle()

    /** Wall time of the last prune; 0 = not yet in this process, so the first insert prunes. */
    @Volatile
    private var lastPruneAtMs: Long = 0L

    /** True when [sensor] (a wheel's reading, alert applied) is to be written; it then counts as written. */
    fun shouldRecord(sensor: TireSensor): Boolean = throttle.shouldWrite(sensor)

    /** Forgets the sensors not in [ids] (no longer seen). */
    fun retain(ids: Set<String>) = throttle.retain(ids)

    /** Writes [sensor] and prunes old readings when due. A failed write is logged; a cancellation is rethrown. */
    suspend fun record(sensor: TireSensor) {
        try {
            dao.insert(sensor.toReading())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Repository", "DB insert failed: ${e.message}")
        }
        pruneIfDue()
    }

    /** Keeps [SensorDao] bounded: drops readings older than [RETENTION_MS], at most once per [PRUNE_INTERVAL_MS]. */
    private suspend fun pruneIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastPruneAtMs in 0 until PRUNE_INTERVAL_MS) return
        lastPruneAtMs = now
        try {
            dao.deleteOlderThan(now - RETENTION_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Repository", "DB prune failed: ${e.message}")
        }
    }

    private fun TireSensor.toReading() = SensorReading(
        sensorId = id,
        pressureKpa = pressureKpa,
        temperatureCelsius = temperatureCelsius,
        batteryPercent = batteryPercent,
        alertType = alertType?.name,
        timestamp = timestamp
    )

    companion object {
        /** Sensor history kept in the database; older readings are deleted. */
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        const val PRUNE_INTERVAL_MS = 60L * 60 * 1000
    }
}
