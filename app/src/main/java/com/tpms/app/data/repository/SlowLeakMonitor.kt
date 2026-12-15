package com.tpms.app.data.repository

import com.tpms.app.data.db.SensorDao
import com.tpms.app.data.usb.DongleSession
import com.tpms.app.data.usb.UsbDebugLog
import com.tpms.app.domain.PressureTemperature
import com.tpms.app.domain.SlowLeak
import com.tpms.app.domain.WheelCrossCheck.raise
import com.tpms.app.domain.WheelLayout
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import com.tpms.app.domain.model.TireSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Slow leaks ([SlowLeak]): once per session, each road wheel's pressure against its readings of a
 * few days ago; a wheel found leaking carries SLOW_LEAK until it is inflated.
 *
 * Every method runs with [lock] (the repository's wheels lock) held by the caller. The check reads
 * the database on [scope], off the lock, and takes [lock] only to store what it found.
 */
class SlowLeakMonitor(
    private val dao: SensorDao,
    private val log: UsbDebugLog,
    private val scope: CoroutineScope,
    private val lock: Any
) {
    /** Slow leaks found by the last check: sensor id → its pressure (reference temperature) then. Under [lock]. */
    private val slowLeaks = HashMap<String, Float>()

    /** The session whose slow-leak check has run (once per session). Under [lock]. */
    private var checkedFor: DongleSession? = null

    /** [sensor] with SLOW_LEAK raised while its leak stands; a leak whose wheel was inflated is forgotten. */
    fun applyLocked(sensor: TireSensor): TireSensor {
        val foundKpa = slowLeaks[sensor.id] ?: return sensor
        val nowKpa = PressureTemperature.atReference(sensor.pressureKpa, sensor.temperatureCelsius)
        if (SlowLeak.refilled(foundKpa, nowKpa)) {
            slowLeaks.remove(sensor.id)
            log.info("Repository", "Slow leak cleared (inflated): ${sensor.id}")
            return sensor
        }
        return sensor.raise(AlertType.SLOW_LEAK, AlertLevel.ATTENTION)
    }

    /**
     * Once per [session], when at least three road wheels of [wheels] (slot → sensor) have been read
     * live in it: compares each wheel's pressure with its readings of a few days ago ([SlowLeak]).
     */
    fun checkOnceLocked(session: DongleSession, wheels: Map<String, TireSensor>) {
        if (checkedFor === session) return
        val road = wheels.filterKeys { it != WheelLayout.SPARE_SLOT }.values
            .filter { it.timestamp >= session.openedAtMs && it.alertType != AlertType.SENSOR_LOST }
        if (road.size < 3) return
        checkedFor = session
        val now = System.currentTimeMillis()
        scope.launch {
            try {
                val spans = road.associate { wheel ->
                    val rows = dao.readingsBetween(wheel.id, now - SlowLeak.LOOKBACK_MS, now - SlowLeak.MIN_AGE_MS, SlowLeak.REFERENCE_READINGS)
                    val then = SlowLeak.reference(rows.map { PressureTemperature.atReference(it.pressureKpa, it.temperatureCelsius) })
                    wheel.id to SlowLeak.Span(then, PressureTemperature.atReference(wheel.pressureKpa, wheel.temperatureCelsius))
                }
                val found = SlowLeak.find(spans)
                synchronized(lock) {
                    slowLeaks.keys.retainAll(found)
                    found.forEach { id -> slowLeaks.getOrPut(id) { spans.getValue(id).nowKpa } }
                }
                val known = spans.count { it.value.thenKpa.isFinite() }
                log.info("Repository", "Slow-leak check: $known wheels with history, leaking: ${found.ifEmpty { setOf("none") }.joinToString()}")
            } catch (e: Exception) {
                log.warn("Repository", "Slow-leak check failed: ${e.message}")
            }
        }
    }

    /** Forgets the leaks of sensors not in [ids] (no longer seen). */
    fun retainLocked(ids: Set<String>) {
        slowLeaks.keys.retainAll(ids)
    }

    /** Forgets every leak (monitoring stopped). */
    fun clearLocked() {
        slowLeaks.clear()
    }
}
